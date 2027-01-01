package app.hearthfit.android.ui.health

import app.hearthfit.core.DayPlanKind
import app.hearthfit.core.DayPlanOverride
import app.hearthfit.core.DayPlanOverrideSyncCoordinator
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultTrainingSyncClientTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val today: Instant = Instant.parse("2026-06-15T12:00:00Z")

    private fun seededStore(name: String): WorkoutStore {
        val store = WorkoutStore(file = LocalLog(File(folder.root, "$name.json")), now = { today })
        assertTrue(
            store.finishSetup(
                TrainingSetup(
                    goal = TrainingGoal.balanced,
                    days = 3,
                    minutes = 45,
                    gym = Gym.starters.first(),
                    startWithSuggestions = true,
                ),
            ),
        )
        return store
    }

    @Test
    fun twoDeviceRoundTripOverAuthenticatedV2E2eeTransport() = runBlocking {
        val deviceId = "android-pixel-1"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        var revision = 0L
        var currentOverride: Pair<String, String>? = null
        var lastTombstone: Triple<String, Long, String>? = null

        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer dev-token", request.header("Authorization"))
            assertEquals("1", request.header("x-pulsebridge-e2ee"))

            when (request.method) {
                "POST" -> {
                    assertEquals("/api/v1/sync/training/push", request.url.encodedPath)
                    assertTrue(
                        request.body!!.contentType().toString()
                            .startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true),
                    )
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val wireBytes = buffer.readByteArray()
                    val wireString = wireBytes.decodeToString()
                    assertFalse("Wire payload must not leak plaintext", wireString.contains("upsert_day_plan_override"))
                    assertFalse("Wire payload must not leak plaintext", wireString.contains("delete_day_plan_override"))

                    val plain = vaultCodec.open("POST", "/api/v1/sync/training/push", wireBytes).decodeToString()
                    val reqObj = Json.parseToJsonElement(plain).jsonObject
                    val batchId = reqObj["batch_id"]!!.jsonPrimitive.content
                    val mutation = reqObj["mutations"]!!.jsonArray.single().jsonObject
                    val mutationId = mutation["mutation_id"]!!.jsonPrimitive.content
                    val op = mutation["op"]!!.jsonObject
                    val kind = op["kind"]!!.jsonPrimitive.content
                    val date = op["date"]!!.jsonPrimitive.content

                    val status: String
                    if (kind == "upsert_day_plan_override") {
                        revision += 1L
                        currentOverride = date to op["day_plan_kind"]!!.jsonPrimitive.content
                        lastTombstone = null
                        status = "applied"
                    } else {
                        revision += 1L
                        val prevKind = currentOverride?.second ?: "cardio"
                        currentOverride = null
                        lastTombstone = Triple(date, revision, prevKind)
                        status = "deleted"
                    }

                    val respPlain = buildJsonObject {
                        put("batch_id", JsonPrimitive(batchId))
                        put("vault_revision", JsonPrimitive(revision))
                        put("idempotent_replay", JsonPrimitive(false))
                        put(
                            "outcomes",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("mutation_id", JsonPrimitive(mutationId))
                                        put("entity_type", JsonPrimitive("day_plan_override"))
                                        put("entity_id", JsonPrimitive(date))
                                        put("status", JsonPrimitive(status))
                                        put("entity_revision", JsonPrimitive(revision))
                                    },
                                )
                            },
                        )
                    }.toString()
                    val sealed = vaultCodec.seal("POST", "/api/v1/sync/training/push", respPlain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }

                "GET" -> {
                    assertEquals("/api/v1/sync/training/pull", request.url.encodedPath)
                    val since = request.url.queryParameter("since_revision")!!.toLong()
                    val respPlain = buildJsonObject {
                        put("current_revision", JsonPrimitive(revision))
                        put("since_revision", JsonPrimitive(since))
                        put(
                            "day_plan_overrides",
                            buildJsonArray {
                                val live = currentOverride
                                if (live != null && revision > since) {
                                    add(
                                        buildJsonObject {
                                            put("date", JsonPrimitive(live.first))
                                            put("kind", JsonPrimitive(live.second))
                                            put("source_platform", JsonPrimitive("android"))
                                            put("source_device_id", JsonPrimitive(deviceId))
                                            put("revision", JsonPrimitive(revision))
                                            put("updated_at", JsonPrimitive("2026-06-15T12:00:00Z"))
                                        },
                                    )
                                }
                            },
                        )
                        put(
                            "tombstones",
                            buildJsonArray {
                                val tomb = lastTombstone
                                if (tomb != null && tomb.second > since) {
                                    add(
                                        buildJsonObject {
                                            put("entity_type", JsonPrimitive("day_plan_override"))
                                            put("entity_id", JsonPrimitive(tomb.first))
                                            put("deleted_revision", JsonPrimitive(tomb.second))
                                            put("deleted_by_device_id", JsonPrimitive(deviceId))
                                            put("deleted_at", JsonPrimitive("2026-06-15T12:05:00Z"))
                                        },
                                    )
                                }
                            },
                        )
                    }.toString()
                    val sealed = vaultCodec.seal("GET", "/api/v1/sync/training/pull", respPlain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }

                else -> error("Unexpected HTTP method ${request.method}")
            }
        }.build()

        val transport = VaultTrainingSyncClient(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "dev-token" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = httpClient,
        )

        val storeA = seededStore("e2ee-a")
        val storeB = seededStore("e2ee-b")
        val coordA = DayPlanOverrideSyncCoordinator(store = storeA, transport = transport, now = { today })
        val coordB = DayPlanOverrideSyncCoordinator(store = storeB, transport = transport, now = { today })

        // Cardio: A -> Vault -> B
        assertTrue(storeA.selectDayPlan(DayPlanKind.cardio))
        assertEquals(1L, coordA.sync())
        assertEquals(1L, coordB.sync())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), storeB.log.dayPlanOverride)

        // Rest: B -> Vault -> A
        assertTrue(storeB.selectDayPlan(DayPlanKind.rest))
        assertEquals(2L, coordB.sync())
        assertEquals(2L, coordA.sync())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.rest), storeA.log.dayPlanOverride)

        // Clear via strength split: A -> Vault -> B
        storeA.switchTo(Split.push)
        assertEquals(3L, coordA.sync())
        assertEquals(3L, coordB.sync())
        assertNull(storeB.log.dayPlanOverride)
        assertNull(storeB.activeDayPlanOverride)
    }

    @Test
    fun relayStatusDistinguishesOfflineRevokeReplaceAndUnlink() = runBlocking {
        val credentials = VaultSyncCredentials(
            deviceId = "test-phone",
            deviceToken = "synthetic",
            vaultPublicKeyHex = E2eeKeypair.generate().publicHex(),
        )
        for (status in listOf(503, 403, 409, 410)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals("/phone/api/v1/sync/training/pull", request.url.encodedPath)
                assertEquals("Bearer 34f3dccb3bbef710cdaac53addb889ea0cc10175ed01316d143dcaf558ab8d01", request.header("Authorization"))
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(status).message("Relay").body("".toResponseBody()).build()
            }.build()
            val transport = VaultTrainingSyncClient(
                base = credentials.baseUrl.toHttpUrl(),
                deviceToken = { credentials.relayBearer },
                localKeypair = E2eeKeypair.generate(),
                vaultPublicKeyHex = credentials.vaultPublicKeyHex,
                deviceId = credentials.deviceId,
                client = client,
            )
            val err = runCatching { transport.pullTraining(0L) }.exceptionOrNull()
            when (status) {
                503 -> assertTrue(err is IOException && err.message.orEmpty().contains("offline"))
                403 -> assertTrue(err is VaultSyncRevokedException)
                else -> assertEquals(status, (err as VaultSyncRoutingException).statusCode)
            }
        }
    }

    @Test
    fun pullFailsClosedOnPlaintextResponse() = runBlocking {
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .header("Content-Type", "application/json")
                .body("""{"current_revision":1,"since_revision":0}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val transport = VaultTrainingSyncClient(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "dev-token" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = "android-pixel-1",
            client = client,
        )

        val err = runCatching { transport.pullTraining(0L) }.exceptionOrNull()
        assertTrue("Expected IOException for plaintext response, got $err", err is IOException)
        assertTrue(err!!.message.orEmpty().contains("Expected v2 E2EE response"))
    }
}
