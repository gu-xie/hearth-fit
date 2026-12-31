package app.hearthfit.android.ui.health

import app.hearthfit.core.DayPlanKind
import app.hearthfit.core.DayPlanOverride
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.PlannedLift
import app.hearthfit.core.SetTarget
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WorkoutPlan
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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

class AndroidTrainingSyncControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val today: Instant = Instant.parse("2026-06-15T12:00:00Z")

    private fun seededStore(name: String): Pair<WorkoutStore, File> {
        val file = File(folder.root, "$name.json")
        val store = WorkoutStore(file = LocalLog(file), now = { today })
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
        return store to file
    }

    @Test
    fun launchForegroundConflictSurfaceAndResolutionOverAuthenticatedV2E2ee() = runBlocking {
        val deviceId = "android-emu-1"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        var revision = 1L
        var overrideKind = "rest" // Pre-existing remote value at rev 1
        var conflictStatus = "open"
        var hasConflict = false
        var pushCount = 0
        var pullCount = 0
        var failNetwork = false

        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (failNetwork) {
                throw IOException("Simulated offline server")
            }
            assertEquals("Bearer emu-token", request.header("Authorization"))
            assertEquals("1", request.header("x-pulsebridge-e2ee"))

            val path = request.url.encodedPath
            when {
                request.method == "POST" && path == "/api/v1/sync/training/push" -> {
                    pushCount += 1
                    val buf = Buffer()
                    request.body!!.writeTo(buf)
                    val wireBytes = buf.readByteArray()
                    assertFalse(wireBytes.decodeToString().contains("upsert_day_plan_override"))
                    val plain = vaultCodec.open("POST", path, wireBytes).decodeToString()
                    val obj = Json.parseToJsonElement(plain).jsonObject
                    val batchId = obj["batch_id"]!!.jsonPrimitive.content
                    val mutations = obj["mutations"]!!.jsonArray

                    val outcomes = buildJsonArray {
                        for (el in mutations) {
                            val m = el.jsonObject
                            val mid = m["mutation_id"]!!.jsonPrimitive.content
                            val baseRev = m["base_revision"]!!.jsonPrimitive.long
                            val op = m["op"]!!.jsonObject
                            val kind = op["kind"]!!.jsonPrimitive.content
                            if (kind == "upsert_day_plan_override") {
                                val date = op["date"]!!.jsonPrimitive.content
                                val incomingKind = op["day_plan_kind"]!!.jsonPrimitive.content
                                if (baseRev < revision && incomingKind != overrideKind) {
                                    hasConflict = true
                                    conflictStatus = "open"
                                    add(
                                        buildJsonObject {
                                            put("mutation_id", JsonPrimitive(mid))
                                            put("entity_type", JsonPrimitive("day_plan_override"))
                                            put("entity_id", JsonPrimitive(date))
                                            put("status", JsonPrimitive("conflicted"))
                                            put("entity_revision", JsonPrimitive(revision))
                                        },
                                    )
                                } else {
                                    revision += 1L
                                    overrideKind = incomingKind
                                    add(
                                        buildJsonObject {
                                            put("mutation_id", JsonPrimitive(mid))
                                            put("entity_type", JsonPrimitive("day_plan_override"))
                                            put("entity_id", JsonPrimitive(date))
                                            put("status", JsonPrimitive("applied"))
                                            put("entity_revision", JsonPrimitive(revision))
                                        },
                                    )
                                }
                            } else {
                                revision += 1L
                                add(
                                    buildJsonObject {
                                        put("mutation_id", JsonPrimitive(mid))
                                        put("entity_type", JsonPrimitive(kind))
                                        put("entity_id", JsonPrimitive(op["id"]?.jsonPrimitive?.content ?: "x"))
                                        put("status", JsonPrimitive("applied"))
                                        put("entity_revision", JsonPrimitive(revision))
                                    },
                                )
                            }
                        }
                    }

                    val respPlain = buildJsonObject {
                        put("batch_id", JsonPrimitive(batchId))
                        put("vault_revision", JsonPrimitive(revision))
                        put("idempotent_replay", JsonPrimitive(false))
                        put("outcomes", outcomes)
                        put(
                            "conflicts",
                            buildJsonArray {
                                if (hasConflict && conflictStatus == "open") {
                                    add(
                                        buildJsonObject {
                                            put("conflict_id", JsonPrimitive("conf_ov_1"))
                                            put("entity_type", JsonPrimitive("day_plan_override"))
                                            put("entity_id", JsonPrimitive("2026-06-15"))
                                            put("field_name", JsonPrimitive("kind"))
                                            put("conflict_kind", JsonPrimitive("concurrent_field_edit"))
                                            put("base_revision", JsonPrimitive(0))
                                            put("accepted_revision", JsonPrimitive(1))
                                            put("accepted_value", JsonPrimitive("rest"))
                                            put("accepted_by_device_id", JsonPrimitive("ios-sim-1"))
                                            put("incoming_value", JsonPrimitive("cardio"))
                                            put("incoming_by_device_id", JsonPrimitive(deviceId))
                                            put("incoming_mutation_id", JsonPrimitive("m1"))
                                            put("status", JsonPrimitive("open"))
                                        },
                                    )
                                }
                            },
                        )
                    }.toString()
                    val sealed = vaultCodec.seal("POST", path, respPlain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }

                request.method == "GET" && path == "/api/v1/sync/training/pull" -> {
                    pullCount += 1
                    val since = request.url.queryParameter("since_revision")!!.toLong()
                    val respPlain = buildJsonObject {
                        put("current_revision", JsonPrimitive(revision))
                        put("since_revision", JsonPrimitive(since))
                        put("workouts", JsonArray(emptyList()))
                        put("sets", JsonArray(emptyList()))
                        put("routines", JsonArray(emptyList()))
                        put("gyms", JsonArray(emptyList()))
                        put("preferences", JsonArray(emptyList()))
                        put("reviews", JsonArray(emptyList()))
                        put("triage_decisions", JsonArray(emptyList()))
                        put(
                            "day_plan_overrides",
                            buildJsonArray {
                                if (revision > since) {
                                    add(
                                        buildJsonObject {
                                            put("date", JsonPrimitive("2026-06-15"))
                                            put("kind", JsonPrimitive(overrideKind))
                                            put("revision", JsonPrimitive(revision))
                                        },
                                    )
                                }
                            },
                        )
                        put("tombstones", JsonArray(emptyList()))
                        put("open_conflicts", JsonArray(emptyList()))
                        put("resolved_conflicts", JsonArray(emptyList()))
                    }.toString()
                    val sealed = vaultCodec.seal("GET", path, respPlain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }

                request.method == "GET" && path == "/api/v1/sync/conflicts" -> {
                    val entityTypeFilter = request.url.queryParameter("entity_type")
                    val list = buildJsonArray {
                        if (hasConflict && conflictStatus == "open" && entityTypeFilter != "triage_decision") {
                            add(
                                buildJsonObject {
                                    put("conflict_id", JsonPrimitive("conf_ov_1"))
                                    put("entity_type", JsonPrimitive("day_plan_override"))
                                    put("entity_id", JsonPrimitive("2026-06-15"))
                                    put("field_name", JsonPrimitive("kind"))
                                    put("conflict_kind", JsonPrimitive("concurrent_field_edit"))
                                    put("base_revision", JsonPrimitive(0))
                                    put("accepted_revision", JsonPrimitive(1))
                                    put("accepted_value", JsonPrimitive("rest"))
                                    put("accepted_by_device_id", JsonPrimitive("ios-sim-1"))
                                    put("incoming_value", JsonPrimitive("cardio"))
                                    put("incoming_by_device_id", JsonPrimitive(deviceId))
                                    put("incoming_mutation_id", JsonPrimitive("m1"))
                                    put("status", JsonPrimitive("open"))
                                },
                            )
                        }
                    }
                    val respPlain = buildJsonObject {
                        put("current_revision", JsonPrimitive(revision))
                        put("open_count", JsonPrimitive(list.size))
                        put("conflicts", list)
                    }.toString()
                    val sealed = vaultCodec.seal("GET", path, respPlain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }

                request.method == "POST" && path == "/api/v1/sync/conflicts/conf_ov_1/resolve" -> {
                    val buf = Buffer()
                    request.body!!.writeTo(buf)
                    val plain = vaultCodec.open("POST", path, buf.readByteArray()).decodeToString()
                    val choice = Json.parseToJsonElement(plain).jsonObject["choice"]!!.jsonPrimitive.content
                    conflictStatus = "resolved_$choice"
                    revision += 1L
                    overrideKind = if (choice == "apply_incoming") "cardio" else "rest"
                    val respPlain = buildJsonObject {
                        put("ok", JsonPrimitive(true))
                        put("vault_revision", JsonPrimitive(revision))
                        put(
                            "conflict",
                            buildJsonObject {
                                put("conflict_id", JsonPrimitive("conf_ov_1"))
                                put("entity_type", JsonPrimitive("day_plan_override"))
                                put("entity_id", JsonPrimitive("2026-06-15"))
                                put("field_name", JsonPrimitive("kind"))
                                put("conflict_kind", JsonPrimitive("concurrent_field_edit"))
                                put("base_revision", JsonPrimitive(0))
                                put("accepted_revision", JsonPrimitive(1))
                                put("accepted_value", JsonPrimitive("rest"))
                                put("accepted_by_device_id", JsonPrimitive("ios-sim-1"))
                                put("incoming_value", JsonPrimitive("cardio"))
                                put("incoming_by_device_id", JsonPrimitive(deviceId))
                                put("incoming_mutation_id", JsonPrimitive("m1"))
                                put("status", JsonPrimitive(conflictStatus))
                            },
                        )
                    }.toString()
                    val sealed = vaultCodec.seal("POST", path, respPlain.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }

                else -> error("Unexpected request ${request.method} $path")
            }
        }.build()

        val (store, logFile) = seededStore("app-launch-wire")
        // Local user selected Cardio BEFORE first sync
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))

        val queueFile = File(folder.root, "app-launch.sync-queue.json")
        val scope = CoroutineScope(SupervisorJob())
        try {
            val creds = VaultSyncCredentials(
                baseUrl = "https://vault.invalid/",
                deviceId = deviceId,
                deviceToken = "emu-token",
                vaultPublicKeyHex = vaultKeypair.publicHex(),
                debugPrivateKeyHex = phoneKeypair.copySecretBytes().joinToString("") { "%02x".format(it) },
            )

            // 1. Offline launch -> push fails, queue survives on disk
            failNetwork = true
            val controller1 = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = creds,
                keyStoreProvider = { error("debug keypair used") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
            )
            assertTrue(controller1.isConfigured)
            assertTrue(controller1.syncNow(TrainingSyncTrigger.Launch).isFailure)
            assertTrue(queueFile.exists())
            assertTrue(controller1.pendingMutationCount.value >= 1)
            controller1.close()

            // 2. Simulate kill + relaunch + foreground return when Vault is reachable
            failNetwork = false
            val relaunchedStore = WorkoutStore(file = LocalLog(logFile), now = { today })
            val controller2 = AndroidTrainingSyncController.fromCredentials(
                store = relaunchedStore,
                queueFile = queueFile,
                credentials = creds,
                keyStoreProvider = { error("debug keypair used") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
            )
            val fgResult = controller2.syncNow(TrainingSyncTrigger.ForegroundResume)
            assertTrue("Expected ForegroundResume sync success, got: ${fgResult.exceptionOrNull()}", fgResult.isSuccess)
            assertEquals(TrainingSyncTrigger.ForegroundResume, controller2.lastTrigger.value)
            assertTrue(pushCount >= 1)
            assertTrue(pullCount >= 1)

            // Conflict is surfaced in openVaultConflicts for Health / Today UI
            assertEquals(1, controller2.openVaultConflicts.value.size)
            val surfaced = controller2.openVaultConflicts.value.single()
            assertEquals("conf_ov_1", surfaced.id)
            assertEquals("ios-sim-1", surfaced.acceptedDevice)
            assertEquals(deviceId, surfaced.incomingDevice)

            // Resolve conflict choosing incoming (Cardio) -> Vault updates -> immediately pulled back -> 0 open conflicts
            val resolved = controller2.resolveVaultConflict(surfaced, VaultChoice.ApplyIncoming)
            assertTrue("Expected conflict resolution success, got $resolved", resolved.isSuccess)
            assertTrue(controller2.openVaultConflicts.value.isEmpty())
            assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), relaunchedStore.log.dayPlanOverride)
            controller2.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unpairedControllerIsZeroNetworkNoOpAndHttpsIsEnforcedForNonLoopback() = runBlocking {
        val (store, _) = seededStore("unpaired")
        val queueFile = File(folder.root, "unpaired.sync-queue.json")
        val scope = CoroutineScope(SupervisorJob())
        try {
            val controller = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = null,
                keyStoreProvider = { error("never called when unpaired") },
                scope = scope,
                now = { today },
            )
            assertFalse(controller.isConfigured)
            assertNull(controller.triggerSyncAsync(TrainingSyncTrigger.Launch))
            assertTrue(controller.syncNow(TrainingSyncTrigger.ForegroundStart).isSuccess)
            assertFalse("Unpaired device should not create sync queue file", queueFile.exists())
            controller.close()
        } finally {
            scope.cancel()
        }

        // Security invariant: remote HTTP URL is ALWAYS rejected even if allowDebugLoopbackHttp = true
        val remoteHttpErr = runCatching {
            validateVaultBaseUrl("http://vault.example.com:8787/".toHttpUrl(), allowDebugLoopbackHttp = true)
        }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException for remote HTTP URL", remoteHttpErr is IllegalArgumentException)

        // Loopback HTTP is rejected when allowDebugLoopbackHttp = false (default)
        val loopbackDefaultErr = runCatching {
            validateVaultBaseUrl("http://127.0.0.1:8787/".toHttpUrl(), allowDebugLoopbackHttp = false)
        }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException for loopback HTTP by default", loopbackDefaultErr is IllegalArgumentException)

        // Debug loopback HTTP is permitted when explicitly opted in for debug E2EE tests
        validateVaultBaseUrl("http://127.0.0.1:8787/".toHttpUrl(), allowDebugLoopbackHttp = true)
        validateVaultBaseUrl("http://localhost:8787/".toHttpUrl(), allowDebugLoopbackHttp = true)
    }
}
