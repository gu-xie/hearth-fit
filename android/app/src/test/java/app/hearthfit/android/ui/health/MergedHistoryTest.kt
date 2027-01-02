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
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import java.time.temporal.ChronoUnit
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
    private val today = LocalDate.parse("2026-12-31")
    private val first = today.minusDays(364)
    private val phone = E2eeKeypair.generate()
    private val vault = E2eeKeypair.generate()
    private val peer = PulseBridgeE2eeV2Codec(vault, phone.publicHex(), "phone")
    private val queries = mutableListOf<String>()
    private var interrupt = false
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
            val from = request.url.queryParameter("from")
            val through = request.url.queryParameter("through")
            val response = when (path) {
                VAULT_WORKOUT_PUSH_PATH, VAULT_CANONICAL_HEALTH_PATH -> {
                    assertFalse(body.decodeToString().contains("synthetic-run"))
                    pushed = peer.open("POST", path, body).decodeToString()
                    val id = Json.parseToJsonElement(pushed).jsonObject.getValue("batch_id")
                    if (path == VAULT_CANONICAL_HEALTH_PATH) healthAck
                    else """{"batch_id":$id,"accepted_workouts":1,"processed_deletions":0}"""
                }
                VAULT_FEED_PATH -> {
                    val time = today.atStartOfDay(UTC).toInstant().toEpochMilli()
                    val winner = """{"id":"joined","title":"synthetic-run","start_ms":$time,"duration_ms":600000,
                        "source_keys":[{"ecosystem":"ios"},{"ecosystem":"android"}]}"""
                    """{"vault_revision":5,"read_only_health":true,"earliest_history_date":"$first",
                        "canonical_workouts":[$winner,$winner]}"""
                }
                VAULT_CANONICAL_TRENDS_PATH -> {
                    queries.add(requireNotNull(through))
                    val date = LocalDate.parse(from)
                    val span = ChronoUnit.DAYS.between(date, LocalDate.parse(through)) + 1
                    assertTrue(span in 1..90L)
                    val days = (0L until span).joinToString(",") {
                        """{"date":"${date.plusDays(it)}","steps":1200,"hrv":[{"device_id":"watch","method":"sdnn","value_ms":60}]}"""
                    }
                    """{"from":"$from","through":"$through","days":[$days]}"""
                }
                VAULT_CANONICAL_HEALTH_SLEEP_PATH -> {
                    if (interrupt && queries.size == 2) throw IOException("offline")
                    val night = """{"date":"$from","start_ms":1000,"end_ms":10000,"asleep_duration_ms":9000}"""
                    """{"from":"$from","through":"$through","days":[{"date":"$from","main_sleep":$night,"naps":[$night]}]}"""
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
    fun encryptedYearSurvivesInterruptionAndOfflineRestartUntilUnlink() = runBlocking {
        val backend = PhoneE2eeKeyStoreTest.InMemoryAesGcmKeystoreBackend()
        val dir = File(folder.root, "history")
        val store = HistoryCache(dir, backend)
        val id = "fixture/key"
        val checkpoint = HistoryCheckpoint(cursors = mapOf(
            "heart_rate" to HistoryCursor(0, 100, 1, 2, "provider-token", "page"),
        ))
        store.save(id, checkpoint)
        suspend fun refresh() = client().readMergedHistory(store.timeline(id), today, 480, UTC) { store.save(id, it) }
        interrupt = true
        assertTrue(runCatching { refresh() }.exceptionOrNull() is IOException)
        assertEquals(90, store.timeline(id).days.size)
        interrupt = false
        refresh()
        assertEquals(6, queries.size)
        assertEquals(queries[1], queries[2])
        refresh()
        assertEquals(6, queries.size)
        val restarted = HistoryCache(dir, backend)
        val days = restarted.timeline(id).days
        assertEquals(365, days.size)
        assertEquals(first.toString(), days.last().date)
        assertEquals(1, days.sumOf { it.workouts.size })
        assertEquals("synthetic-run", days.first().workouts.single().title)
        assertEquals(60, days.last().summary?.hrv?.get(HrvKey("watch", HrvMethod.SDNN)))
        assertEquals(1, days.last().sleep?.naps?.size)
        assertEquals(checkpoint, restarted.checkpoint(id))
        assertTrue(restarted.timeline("other/key").days.isEmpty())
        dir.listFiles()!!.forEach {
            assertFalse(it.readBytes().decodeToString().contains("synthetic-run"))
            assertFalse(it.readBytes().decodeToString().contains("provider-token"))
        }
        restarted.clear()
        assertFalse(dir.exists())
        assertNull(backend.key)
        assertTrue(store.timeline(id).days.isEmpty())
    }

    @Test
    fun encryptedUploadChecksBalanceAndPublishesRecentPageBeforeOlderDownloads() = runBlocking {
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
        var timeline = MergedHistory()
        client.readMergedHistory(timeline, today, 480, UTC, recentOnly = true) { timeline = it }
        assertEquals(1, queries.size)
        assertEquals(90, timeline.days.size)
        assertNotNull(timeline.nextThrough)
        client.readMergedHistory(timeline, today, 480, UTC) { timeline = it }
        assertEquals(365, timeline.days.size)
        assertEquals(1, queries.count { it == today.toString() })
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
    fun rejectsPlaintextAndSurfacesRevocation() {
        plaintext = true
        assertTrue(runCatching { client().historyFeed(today) }.exceptionOrNull() is IOException)
        status = 401
        assertTrue(runCatching { client().historyFeed(today) }.exceptionOrNull() is VaultSyncRevokedException)
    }
}
