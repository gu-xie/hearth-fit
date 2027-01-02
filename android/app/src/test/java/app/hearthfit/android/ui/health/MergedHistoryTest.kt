package app.hearthfit.android.ui.health

import androidx.health.connect.client.records.ExerciseSessionRecord
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.HistoryCheckpoint
import app.hearthfit.android.platform.HistoryCursor
import app.hearthfit.android.platform.HistoryProgress
import app.hearthfit.android.platform.RawHrvSampleDto
import app.hearthfit.android.platform.RawWorkoutDto
import java.io.File
import java.io.IOException
import java.time.ZoneOffset.UTC
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MergedHistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val phone = E2eeKeypair.generate()
    private val vault = E2eeKeypair.generate()
    private val peer = PulseBridgeE2eeV2Codec(vault, phone.publicHex(), "phone")
    private val queries = mutableListOf<String>()
    private var status = 200
    private var plaintext = false
    private var pushed = ""
    private var healthAck = ""

    private fun client(prefix: String = "/phone"): VaultHealthUploadClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer synthetic", request.header("Authorization"))
            val path = request.url.encodedPath.removePrefix(prefix)
            val body = Buffer().apply { request.body?.writeTo(this) }.readByteArray()
            val response = when (path) {
                VAULT_WORKOUT_PUSH_PATH, VAULT_CANONICAL_HEALTH_PATH -> {
                    assertFalse(body.decodeToString().contains("synthetic-run"))
                    pushed = peer.open("POST", path, body).decodeToString()
                    val id = Json.parseToJsonElement(pushed).jsonObject.getValue("batch_id")
                    if (path == VAULT_CANONICAL_HEALTH_PATH) healthAck
                    else """{"batch_id":$id,"accepted_workouts":1,"processed_deletions":0}"""
                }
                "/api/v1/sync/canonical/v1/snapshot", "/api/v1/sync/canonical/v1/changes" -> {
                    queries.add(request.url.queryParameter("cursor").orEmpty())
                    "{}"
                }
                else -> error("Unexpected request")
            }
            val encrypted = !plaintext
            val bytes = if (encrypted) peer.seal(request.method, path, response.encodeToByteArray())
                else response.encodeToByteArray()
            val media = if (encrypted) PULSEBRIDGE_E2EE_MEDIA_TYPE else "application/json"
            Response.Builder().request(request).code(status).protocol(Protocol.HTTP_1_1)
                .message("fixture").body(bytes.toResponseBody(media.toMediaType()))
                .header("Content-Type", media).build()
        }.build()
        return VaultHealthUploadClient(
            "https://fixture.invalid$prefix".toHttpUrl(), { "synthetic" }, phone, vault.publicHex(), "phone", http,
            zoneIdProvider = { UTC },
        )
    }

    @Test
    fun ingestCheckpointSurvivesRestartUntilUnlink() = runBlocking {
        val backend = PhoneE2eeKeyStoreTest.InMemoryAesGcmKeystoreBackend()
        val dir = File(folder.root, "history")
        val store = HistoryCache(dir, backend)
        val id = "fixture/key"
        val checkpoint = HistoryCheckpoint(cursors = mapOf(
            "heart_rate" to HistoryCursor(0, 100, 1, 2, "provider-token", "page"),
        ))
        store.save(id, checkpoint)
        val restarted = HistoryCache(dir, backend)
        assertEquals(checkpoint, restarted.checkpoint(id))
        assertEquals(HistoryCheckpoint(), restarted.checkpoint("other/key"))
        dir.listFiles()!!.forEach {
            assertFalse(it.readBytes().decodeToString().contains("synthetic-run"))
            assertFalse(it.readBytes().decodeToString().contains("provider-token"))
        }
        restarted.clear()
        assertFalse(dir.exists())
        assertNull(backend.key)
        assertEquals(HistoryCheckpoint(), store.checkpoint(id))
    }

    @Test
    fun encryptedUploadChecksBalanceBeforeReadingChanges() = runBlocking {
        val client = client()
        val sample = RawHrvSampleDto(originRecordId = "synthetic", deviceId = "watch", deviceKind = "watch",
            originatingApp = "fixture", recordedAtIso = "2026-12-31T07:00:00Z", value = 42.0)
        val batch = HealthConnectVaultSyncBatch(capturedAtIso = sample.recordedAtIso, rawHrvSamples = listOf(sample))
        healthAck = """{"vault_revision":5,"read_only_health":true,"accepted_hrv":0}"""
        assertTrue(client.uploadHealthBatch(batch).isFailure)
        healthAck = """{"vault_revision":5,"read_only_health":true,"accepted_hrv":1}"""
        assertEquals(1, client.uploadHealthBatch(batch).getOrThrow().acceptedHrv)
        val wire = Json.parseToJsonElement(pushed).jsonObject.getValue("hrv_samples").jsonArray.single()
        assertEquals("rmssd", wire.jsonObject.getValue("method").jsonPrimitive.content)
        client.replicaPage(ReplicaPosition(changes = "after-receipt"))
        assertEquals(listOf("after-receipt"), queries)
    }

    @Test
    fun workoutPushUsesReconcileRouteAndHubOnlyLearnsCounts() = runBlocking {
        val client = client()
        val batch = HealthConnectVaultSyncBatch(capturedAtIso = "2026-12-31T12:00:00Z", rawWorkouts = listOf(
            RawWorkoutDto(
                originRecordId = "synthetic-run", deviceId = "watch", deviceKind = "watch",
                originatingApp = "fixture", title = "Jog", exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
                startTimeIso = "2026-12-31T11:00:00Z", endTimeIso = "2026-12-31T11:10:00Z", durationSeconds = 600.0,
            ),
        ))
        client.uploadHealthBatch(batch).getOrThrow()
        val workout = Json.parseToJsonElement(pushed).jsonObject.getValue("workouts").jsonArray.single().jsonObject
        assertEquals("synthetic-run", workout.getValue("origin_record_id").jsonPrimitive.content)
        assertEquals("running", workout.getValue("raw_activity_type").jsonPrimitive.content)
        assertEquals("none", workout.getValue("route_status").jsonPrimitive.content)
        assertNull(client("/legacy").openHistoryStream())
    }

    @Test
    fun progressEndsOnceAfterReceiptOrCancellation() {
        val sent = mutableListOf<String>()
        val socket = object : okhttp3.WebSocket {
            override fun request(): okhttp3.Request = error("unused")
            override fun queueSize() = 0L
            override fun send(text: String) = sent.add(text)
            override fun send(bytes: okio.ByteString): Boolean = error("unexpected binary data")
            override fun close(code: Int, reason: String?) = sent.add("close $code")
            override fun cancel() = error("must drain queued reports")
        }
        val first = HistoryReporter { socket }
        first.report(HistoryProgress(3, 5, false))
        first.end(HistoryEnd.CANCELLED)
        first.report(HistoryProgress(5, 5, true))
        val next = HistoryReporter { socket }
        next.report(HistoryProgress(5, 5, true))
        next.end(HistoryEnd.INCOMPLETE)
        val failed = HistoryReporter { socket }
        failed.report(HistoryProgress(1, 5, false))
        failed.end(HistoryEnd.failure(VaultHttpException(503)))
        assertEquals(4101, HistoryEnd.failure(IOException("private detail")))
        assertEquals(4104, HistoryEnd.failure(SecurityException()))
        assertEquals(4002, HistoryEnd.SUPERSEDED)
        assertEquals(1000, next.outcome)
        assertEquals(SyncCopy.lastImportError("4503"),
            syncStatus(HistoryState(lastImportEnd = failed.outcome), 0).diagnostics)
        assertEquals(listOf(
            """{"completed":3,"total":5,"finished":false}""", "close 4001",
            """{"completed":5,"total":5,"finished":true}""", "close 1000",
            """{"completed":1,"total":5,"finished":false}""", "close 4503",
        ), sent)
    }

    @Test
    fun canonicalEncodingIsLosslessAndRejectsTrailingOrTruncatedInput() {
        val json = """{"records":["café","夜"]}"""
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out).use { it.write(json.encodeToByteArray()) }
        val packed = out.toByteArray()
        assertEquals(json, decodeCanonicalResponse(packed))
        assertEquals(json, decodeCanonicalResponse(json.encodeToByteArray()))
        for (broken in listOf(packed + byteArrayOf(1), packed.copyOf(packed.size - 1))) {
            assertTrue(runCatching { decodeCanonicalResponse(broken) }.isFailure)
        }
    }

    @Test
    fun rejectsPlaintextAndSurfacesRevocation() {
        val cursor = "opaque?+/%=#"
        assertEquals("{}", client().replicaPage(ReplicaPosition(changes = cursor)))
        assertEquals(listOf(cursor), queries)
        plaintext = true
        assertTrue(runCatching { client().replicaPage(ReplicaPosition()) }.exceptionOrNull() is IOException)
        status = 401
        assertTrue(runCatching { client().replicaPage(ReplicaPosition()) }.exceptionOrNull() is VaultSyncRevokedException)
    }
}
