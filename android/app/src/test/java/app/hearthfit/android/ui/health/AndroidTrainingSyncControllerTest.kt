package app.hearthfit.android.ui.health

import app.hearthfit.android.live.VaultAiKeysClient
import app.hearthfit.android.ui.refreshTrendsOnResume
import app.hearthfit.android.ui.reloadTrends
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
import app.hearthfit.core.TrainingSyncQueueStore
import app.hearthfit.core.TriageDecisionEntry
import app.hearthfit.core.WorkoutPlan
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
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

    @Test
    fun dnsAndRelayFailuresBackOffQuietlyUntilAutomaticRecovery() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val delays = mutableListOf<Int>()
        val errors = listOf(
            java.net.UnknownHostException(), java.net.ConnectException(), java.net.SocketTimeoutException(),
            javax.net.ssl.SSLHandshakeException("test"), VaultHttpException(502), VaultOfflineException(),
        )
        var attempt = 0
        var time = today
        val transport = object : app.hearthfit.core.TrainingSyncTransport {
            override suspend fun pushTraining(payloadJson: String) = error("No pending changes")
            override suspend fun pullTraining(sinceRevision: Long): String {
                if (attempt < errors.size) {
                    time = time.plusSeconds(300)
                    throw errors[attempt++]
                }
                return """{"current_revision":1,"since_revision":0}"""
            }
        }
        val controller = AndroidTrainingSyncController(
            store = WorkoutStore(LocalLog(File(folder.root, "new.json"))),
            queueFile = File(folder.root, "retry.json"), transport = transport,
            conflictInbox = null, scope = scope, now = { time },
            retryDelayMs = { delays.add(it); 20L },
        )
        try {
            assertTrue(controller.syncNow(TrainingSyncTrigger.Launch).isFailure)
            kotlinx.coroutines.withTimeout(5000) {
                while (controller.lastSyncedAt.value == null) {
                    assertNull(controller.syncError.value)
                    kotlinx.coroutines.delay(5)
                }
            }
            assertEquals(errors.indices.toList(), delays)
            assertNull(controller.syncError.value)
            assertNull(app.hearthfit.android.ui.lastSyncAge(today, today.plusSeconds(899)))
            assertEquals("15 min ago", app.hearthfit.android.ui.lastSyncAge(today, today.plusSeconds(900)))
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun sustainedBlockerReportsOnlyItsReasonAndClearsOnSuccess() = runBlocking {
        var time = today
        var blocked = true
        val transport = object : app.hearthfit.core.TrainingSyncTransport {
            override suspend fun pushTraining(payloadJson: String) = error("No pending changes")
            override suspend fun pullTraining(sinceRevision: Long): String {
                if (blocked) throw VaultHttpException(422)
                return """{"current_revision":1,"since_revision":0}"""
            }
        }
        val controller = AndroidTrainingSyncController(
            store = WorkoutStore(LocalLog(File(folder.root, "new.json"))),
            queueFile = File(folder.root, "retry.json"), transport = transport,
            conflictInbox = null, scope = this, now = { time },
        )
        try {
            assertTrue(controller.syncNow(TrainingSyncTrigger.Launch).isFailure)
            assertNull(controller.syncError.value)
            time = today.plusSeconds(901)
            assertTrue(controller.syncNow(TrainingSyncTrigger.Reconnect).isFailure)
            assertNull(controller.syncError.value)
            assertTrue(controller.failure.value!!.visible(time.toEpochMilli()))
            blocked = false
            controller.syncNow(TrainingSyncTrigger.Reconnect).getOrThrow()
            assertNull(controller.failure.value)
            assertNull(controller.syncError.value)
        } finally {
            controller.close()
        }
    }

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
    fun threePairedResumesReadEachResourceOnceWithUnchangedHistory() = runBlocking {
        val device = "android-test"
        val phone = E2eeKeypair.generate()
        val vault = E2eeKeypair.generate()
        val codec = PulseBridgeE2eeV2Codec(vault, phone.publicHex(), device)
        val creds = VaultSyncCredentials(
            debugBaseUrl = "https://vault.invalid/", deviceId = device, deviceToken = "test",
            vaultPublicKeyHex = vault.publicHex(),
            debugPrivateKeyHex = phone.copySecretBytes().joinToString("") { "%02x".format(it) },
        )
        val pull = "/api/v1/sync/training/pull"
        val keys = "/api/v1/sync/ai-keys"
        val paths = mutableListOf<String>()
        val triage = """{"conflict_id":"match","entity_type":"triage_decision","entity_id":"pair-1",
            "field_name":"decision","conflict_kind":"concurrent_field_edit","status":"open",
            "accepted_value":"pair","accepted_by_device_id":"other","accepted_device_name":"Tablet",
            "incoming_value":"keep_separate","incoming_by_device_id":"$device"}"""
        var open = triage
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths.add(path)
            check(request.method == "GET")
            val body = when (path) {
                VAULT_FEED_PATH -> """{"vault_revision":1,"read_only_health":true,"canonical_workouts":[]}"""
                pull -> {
                    val since = request.url.queryParameter("since_revision")
                    """{"current_revision":1,"since_revision":$since,"open_conflicts":[$open]}"""
                }
                keys -> """{"vault_pubkey_x25519":"${vault.publicHex()}","synced_at":"$today","providers":[]}"""
                VAULT_CANONICAL_TRENDS_PATH -> """{"days":[]}"""
                else -> error("Unexpected request $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                .body(codec.seal("GET", path, body.encodeToByteArray()).toResponseBody(PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()))
                .build()
        }.build()
        val live = VaultAiKeysClient.fromCredentials(creds, { error("test keypair") }, client)
        val history = VaultHealthUploadClient(
            creds.baseUrl.toHttpUrl(), { creds.relayBearer }, phone, vault.publicHex(), device, client,
        )
        val date = today.atZone(ZoneOffset.UTC).toLocalDate()
        val cached = MergedHistory(revision = 1, through = date.toString(), goal = 480, zone = "Z", syncedAtMs = 1)
        var now = today
        val controller = AndroidTrainingSyncController.fromCredentials(
            store = WorkoutStore(LocalLog(folder.root.resolve("unlock.json"))),
            queueFile = folder.root.resolve("unlock-queue.json"), credentials = creds,
            keyStoreProvider = { error("test keypair") }, scope = this, httpClient = client,
            now = { now }, onSyncSucceeded = { live.fetchKeys() },
        )
        try {
            val trends = requireNotNull(controller.trendRepository)
            assertTrue(refreshTrendsOnResume(trends, null))
            repeat(3) {
                paths.clear()
                now = now.plusSeconds(30)
                val previous = controller.lastSyncedAt.value
                if (refreshTrendsOnResume(trends, controller)) reloadTrends(trends, date) {}
                history.readMergedHistory(cached, date, 480, ZoneOffset.UTC) { error("Unchanged feed") }
                controller.syncNow(TrainingSyncTrigger.ForegroundResume).getOrThrow()
                if (controller.lastSyncedAt.value != previous) assertTrue(reloadTrends(trends, date) {})
                assertEquals(listOf(VAULT_FEED_PATH, pull, keys, VAULT_CANONICAL_TRENDS_PATH).sorted(), paths.sorted())
                val choices = controller.openVaultConflicts.value
                if (open.isNotEmpty()) {
                    assertEquals("Tablet", choices.single().acceptedDeviceLabel)
                    assertEquals(SyncCopy.otherDevice, choices.single().incomingDeviceLabel)
                    open = ""
                } else {
                    assertTrue(choices.isEmpty())
                }
            }
        } finally {
            controller.close()
        }
    }

    @Test
    fun offlineReplayAutomaticallyKeepsVaultWinnerOverAuthenticatedV2E2ee() = runBlocking {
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

        fun openConflicts() = buildJsonArray {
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
        }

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
                        put("conflicts", openConflicts())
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
                        put("open_conflicts", openConflicts())
                        put("resolved_conflicts", JsonArray(emptyList()))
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
                debugBaseUrl = "https://vault.invalid/",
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

            assertEquals("resolved_keep_accepted", conflictStatus)
            assertTrue(controller2.openVaultConflicts.value.isEmpty())
            assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.rest), relaunchedStore.log.dayPlanOverride)
            assertTrue(controller2.syncNow(TrainingSyncTrigger.Manual).isSuccess)
            assertTrue(pullCount >= 2)
            assertNull(controller2.syncError.value)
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

    @Test
    fun triageDecisionsRecordLocallyEnqueueUploadAndApplyPulledToHealthViewState() = runBlocking {
        val deviceIdA = "android-a"
        val deviceIdB = "android-b"
        val keyA = E2eeKeypair.generate()
        val keyB = E2eeKeypair.generate()
        val vaultKey = E2eeKeypair.generate()
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
        val codecs = mapOf(
            "tok-a" to PulseBridgeE2eeV2Codec(vaultKey, keyA.publicHex(), deviceIdA),
            "tok-b" to PulseBridgeE2eeV2Codec(vaultKey, keyB.publicHex(), deviceIdB),
        )

        val vaultLock = Any()
        var revision = 0L
        val storedTriage = LinkedHashMap<String, Triple<String, String, Pair<String, Long>>>() // pairKey -> (ios, and, (dec, rev))

        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val token = req.header("Authorization")!!.removePrefix("Bearer ")
            val codec = codecs.getValue(token)
            val path = req.url.encodedPath
            synchronized(vaultLock) {
                when {
                    req.method == "POST" && path == "/api/v1/sync/training/push" -> {
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        val plain = codec.open("POST", path, buf.readByteArray()).decodeToString()
                        val obj = Json.parseToJsonElement(plain).jsonObject
                        val batchId = obj["batch_id"]!!.jsonPrimitive.content
                        val outcomes = buildJsonArray {
                            for (el in obj["mutations"]!!.jsonArray) {
                                val m = el.jsonObject
                                val mid = m["mutation_id"]!!.jsonPrimitive.content
                                val op = m["op"]!!.jsonObject
                                val kind = op["kind"]!!.jsonPrimitive.content
                                revision += 1L
                                if (kind == "triage_decision") {
                                    val iosId = op["ios_workout_id"]!!.jsonPrimitive.content
                                    val andId = op["android_workout_id"]!!.jsonPrimitive.content
                                    val dec = op["decision"]!!.jsonPrimitive.content
                                    val pk = "$iosId::$andId"
                                    storedTriage[pk] = Triple(iosId, andId, dec to revision)
                                    add(buildJsonObject {
                                        put("mutation_id", JsonPrimitive(mid))
                                        put("entity_type", JsonPrimitive("triage_decision"))
                                        put("entity_id", JsonPrimitive(pk))
                                        put("status", JsonPrimitive("applied"))
                                        put("entity_revision", JsonPrimitive(revision))
                                    })
                                } else {
                                    add(buildJsonObject {
                                        put("mutation_id", JsonPrimitive(mid))
                                        put("entity_type", JsonPrimitive(kind))
                                        put("entity_id", JsonPrimitive(op["id"]?.jsonPrimitive?.content ?: "x"))
                                        put("status", JsonPrimitive("applied"))
                                        put("entity_revision", JsonPrimitive(revision))
                                    })
                                }
                            }
                        }
                        val resp = buildJsonObject {
                            put("batch_id", JsonPrimitive(batchId))
                            put("vault_revision", JsonPrimitive(revision))
                            put("idempotent_replay", JsonPrimitive(false))
                            put("outcomes", outcomes)
                            put("conflicts", JsonArray(emptyList()))
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(codec.seal("POST", path, resp.encodeToByteArray()).toResponseBody(e2eeMediaType)).build()
                    }
                    req.method == "GET" && path == "/api/v1/sync/training/pull" -> {
                        val since = req.url.queryParameter("since_revision")!!.toLong()
                        val resp = buildJsonObject {
                            put("current_revision", JsonPrimitive(revision))
                            put("since_revision", JsonPrimitive(since))
                            put("workouts", JsonArray(emptyList()))
                            put("sets", JsonArray(emptyList()))
                            put("routines", JsonArray(emptyList()))
                            put("gyms", JsonArray(emptyList()))
                            put("preferences", JsonArray(emptyList()))
                            put("reviews", JsonArray(emptyList()))
                            put("triage_decisions", buildJsonArray {
                                storedTriage.entries.filter { it.value.third.second > since }.forEach { (pk, triple) ->
                                    add(buildJsonObject {
                                        put("pair_key", JsonPrimitive(pk))
                                        put("ios_workout_id", JsonPrimitive(triple.first))
                                        put("android_workout_id", JsonPrimitive(triple.second))
                                        put("decision", JsonPrimitive(triple.third.first))
                                        put("vault_revision", JsonPrimitive(triple.third.second))
                                        put("decided_by_device_id", JsonPrimitive(deviceIdA))
                                        put("updated_at", JsonPrimitive("2026-06-15T12:00:00Z"))
                                    })
                                }
                            })
                            put("day_plan_overrides", JsonArray(emptyList()))
                            put("tombstones", JsonArray(emptyList()))
                            put("open_conflicts", JsonArray(emptyList()))
                            put("resolved_conflicts", JsonArray(emptyList()))
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(codec.seal("GET", path, resp.encodeToByteArray()).toResponseBody(e2eeMediaType)).build()
                    }
                    req.method == "GET" && path == "/api/v1/sync/conflicts" -> {
                        val resp = """{"current_revision":$revision,"open_count":0,"conflicts":[]}"""
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(codec.seal("GET", path, resp.encodeToByteArray()).toResponseBody(e2eeMediaType)).build()
                    }
                    else -> error("Unexpected ${req.method} $path")
                }
            }
        }.build()

        // Verify pair ID resolution identifies iOS vs Android recordings deterministically
        val iosRec = Recording("ios-watch-1", "Apple Watch Ultra", "08:00–08:45", 5, 45, watch = true)
        val andRec = Recording("and-pixel-2", "Pixel Watch", "08:02–08:46", 4, 44)
        val duplicate = UnifiedWorkout("Morning Ride", listOf(andRec, iosRec), needsReview = true)
        val resolvedPair = resolveTriagePairIds(duplicate)
        assertEquals("ios-watch-1" to "and-pixel-2", resolvedPair)

        val (storeA, _) = seededStore("triage-ctrl-a")
        val (storeB, _) = seededStore("triage-ctrl-b")
        val scope = CoroutineScope(SupervisorJob())
        try {
            val credsA = VaultSyncCredentials(
                debugBaseUrl = "https://vault.invalid/",
                deviceId = deviceIdA,
                deviceToken = "tok-a",
                vaultPublicKeyHex = vaultKey.publicHex(),
                debugPrivateKeyHex = keyA.copySecretBytes().joinToString("") { "%02x".format(it) },
            )
            val credsB = VaultSyncCredentials(
                debugBaseUrl = "https://vault.invalid/",
                deviceId = deviceIdB,
                deviceToken = "tok-b",
                vaultPublicKeyHex = vaultKey.publicHex(),
                debugPrivateKeyHex = keyB.copySecretBytes().joinToString("") { "%02x".format(it) },
            )
            val ctrlA = AndroidTrainingSyncController.fromCredentials(
                store = storeA,
                queueFile = File(folder.root, "triage-ctrl-a.q"),
                credentials = credsA,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
                localChangeDebounceMs = 0L,
            )
            val ctrlB = AndroidTrainingSyncController.fromCredentials(
                store = storeB,
                queueFile = File(folder.root, "triage-ctrl-b.q"),
                credentials = credsB,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
                localChangeDebounceMs = 0L,
            )

            // 1. User taps Merge -> records locally, calls enqueueTriageDecision, uploads
            ctrlA.enqueueTriageDecision(resolvedPair!!.first, resolvedPair.second, "pair")
            val syncA1 = ctrlA.syncNow(TrainingSyncTrigger.LocalChange)
            assertTrue("ctrlA sync1 failed: ${syncA1.exceptionOrNull()}", syncA1.isSuccess)
            assertEquals("pair", synchronized(vaultLock) { storedTriage["ios-watch-1::and-pixel-2"]?.third?.first })

            // 2. Device B pulls -> applies to WorkoutStore AND HealthViewState
            val syncB1 = ctrlB.syncNow(TrainingSyncTrigger.ForegroundResume)
            assertTrue("ctrlB sync1 failed: ${syncB1.exceptionOrNull()}", syncB1.isSuccess)
            assertEquals(
                TriageDecisionEntry("ios-watch-1", "and-pixel-2", "pair"),
                storeB.triageDecisions["ios-watch-1::and-pixel-2"],
            )
            val initialHealth = HealthViewState(route = WorkoutRoute(listOf(duplicate)))
            assertEquals(1, initialHealth.unresolved)
            val afterMerge = initialHealth.applySyncedTriageDecisions(storeB.triageDecisions)
            assertEquals(0, afterMerge.unresolved)
            assertEquals(1, afterMerge.route.workouts.size)
            assertTrue(afterMerge.route.workouts.single().manualPrimary)

            // 3. Device A switches to keep_separate -> Device B pulls & splits into 2 entries
            ctrlA.enqueueTriageDecision(resolvedPair.first, resolvedPair.second, "keep_separate")
            val syncA2 = ctrlA.syncNow(TrainingSyncTrigger.LocalChange)
            assertTrue("ctrlA sync2 failed: ${syncA2.exceptionOrNull()}", syncA2.isSuccess)
            val syncB2 = ctrlB.syncNow(TrainingSyncTrigger.ForegroundResume)
            assertTrue("ctrlB sync2 failed: ${syncB2.exceptionOrNull()}", syncB2.isSuccess)
            val afterSeparate = afterMerge.applySyncedTriageDecisions(storeB.triageDecisions)
            assertEquals(0, afterSeparate.unresolved)
            assertEquals(2, afterSeparate.route.workouts.size)

            // 4. Device A sends undo -> Device B restores duplicate to needsReview = true
            ctrlA.enqueueTriageDecision(resolvedPair.first, resolvedPair.second, "undo")
            val syncA3 = ctrlA.syncNow(TrainingSyncTrigger.LocalChange)
            assertTrue("ctrlA sync3 failed: ${syncA3.exceptionOrNull()}", syncA3.isSuccess)
            val syncB3 = ctrlB.syncNow(TrainingSyncTrigger.ForegroundResume)
            assertTrue("ctrlB sync3 failed: ${syncB3.exceptionOrNull()}", syncB3.isSuccess)
            val afterUndo = afterSeparate.applySyncedTriageDecisions(storeB.triageDecisions)
            assertEquals(1, afterUndo.unresolved)
            assertEquals(1, afterUndo.route.workouts.size)
            assertTrue(afterUndo.route.workouts.single().needsReview)

            ctrlA.close()
            ctrlB.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun corruptWrongSchemaAndWriteFailQueuesNeverCrashControllerAndSurfaceInlineSyncError() = runBlocking {
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val creds = VaultSyncCredentials(
            debugBaseUrl = "https://vault.invalid/",
            deviceId = "android-resilience",
            deviceToken = "tok",
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            debugPrivateKeyHex = phoneKeypair.copySecretBytes().joinToString("") { "%02x".format(it) },
        )
        var networkCalls = 0
        val failingClient = OkHttpClient.Builder().addInterceptor {
            networkCalls += 1
            error("Network must not be called when queue failed closed")
        }.build()

        val scope = CoroutineScope(SupervisorJob())
        try {
            // 1. Corrupt JSON at launch -> does NOT crash, quarantines bad file, surfaces inline syncError
            val (store1, _) = seededStore("launch-corrupt")
            val corruptQueue = File(folder.root, "launch-corrupt.sync-queue.json")
            corruptQueue.writeText("{corrupt")

            val ctrl1 = AndroidTrainingSyncController.fromCredentials(
                store = store1,
                queueFile = corruptQueue,
                credentials = creds,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = failingClient,
                now = { today },
            )
            assertTrue(ctrl1.syncError.value?.isNotBlank() == true)
            assertNull("Never set WorkoutStore.message modal dialog", store1.message)
            assertTrue(ctrl1.syncNow(TrainingSyncTrigger.Launch).isFailure)
            assertEquals(0, networkCalls)
            val quarantined = folder.root.listFiles().orEmpty()
                .firstOrNull { it.name.startsWith("launch-corrupt.sync-queue.json.corrupt-") }
            assertTrue(quarantined != null && quarantined.readText() == "{corrupt")
            ctrl1.close()

            // 2. Wrong schema version at launch -> does NOT crash, quarantines bad file, surfaces inline syncError
            val (store2, _) = seededStore("launch-wrong-schema")
            val wrongSchemaQueue = File(folder.root, "launch-wrong-schema.sync-queue.json")
            wrongSchemaQueue.writeText("""{"schema_version":42,"last_pulled_revision":9}""")

            val ctrl2 = AndroidTrainingSyncController.fromCredentials(
                store = store2,
                queueFile = wrongSchemaQueue,
                credentials = creds,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = failingClient,
                now = { today },
            )
            assertTrue(ctrl2.syncError.value?.contains("schema_version=42") == true)
            assertTrue(ctrl2.syncNow(TrainingSyncTrigger.Launch).isFailure)
            assertEquals(0, networkCalls)
            ctrl2.close()

            // 3. Failed queue write at runtime -> keeps pending upload, surfaces inline syncError, no modal
            val (store3, _) = seededStore("runtime-write-fail")
            val writeFailQueue = File(folder.root, "runtime-write-fail.sync-queue.json")
            val customQueueStore = TrainingSyncQueueStore(
                file = writeFailQueue,
                now = { today },
                atomicWriter = { _, _ -> throw IOException("Disk full") },
            )
            val ctrl3 = AndroidTrainingSyncController.fromCredentials(
                store = store3,
                queueFile = writeFailQueue,
                credentials = creds,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = failingClient,
                now = { today },
                queueStoreOverride = customQueueStore,
            )
            assertTrue(store3.selectDayPlan(DayPlanKind.cardio))
            assertNull(store3.message)
            assertTrue(ctrl3.syncError.value?.contains("Disk full") == true)
            assertTrue(ctrl3.pendingMutationCount.value >= 1)
            assertTrue(ctrl3.syncNow(TrainingSyncTrigger.Manual).isFailure)
            assertEquals(0, networkCalls)
            ctrl3.close()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unpairedEditsAndRepairEditsReseedAndUploadWithoutLosingData() = runBlocking {
        val deviceId = "android-unpaired-flow"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(vaultKeypair, phoneKeypair.publicHex(), deviceId)
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        val vaultLock = Any()
        var revision = 0L
        var lastOverride: String? = null
        val pushedKinds = ArrayList<String>()

        val httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            synchronized(vaultLock) {
                when {
                    req.method == "POST" && path == "/api/v1/sync/training/push" -> {
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        val plain = vaultCodec.open("POST", path, buf.readByteArray()).decodeToString()
                        val obj = Json.parseToJsonElement(plain).jsonObject
                        val batchId = obj["batch_id"]!!.jsonPrimitive.content
                        val outcomes = buildJsonArray {
                            for (el in obj["mutations"]!!.jsonArray) {
                                val m = el.jsonObject
                                val mid = m["mutation_id"]!!.jsonPrimitive.content
                                val op = m["op"]!!.jsonObject
                                val kind = op["kind"]!!.jsonPrimitive.content
                                pushedKinds.add(kind)
                                revision += 1L
                                if (kind == "upsert_day_plan_override") {
                                    lastOverride = op["day_plan_kind"]!!.jsonPrimitive.content
                                }
                                add(buildJsonObject {
                                    put("mutation_id", JsonPrimitive(mid))
                                    put("entity_type", JsonPrimitive(kind))
                                    put("entity_id", JsonPrimitive(op["id"]?.jsonPrimitive?.content ?: op["date"]?.jsonPrimitive?.content ?: "x"))
                                    put("status", JsonPrimitive("applied"))
                                    put("entity_revision", JsonPrimitive(revision))
                                })
                            }
                        }
                        val resp = buildJsonObject {
                            put("batch_id", JsonPrimitive(batchId))
                            put("vault_revision", JsonPrimitive(revision))
                            put("idempotent_replay", JsonPrimitive(false))
                            put("outcomes", outcomes)
                            put("conflicts", JsonArray(emptyList()))
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(vaultCodec.seal("POST", path, resp.encodeToByteArray()).toResponseBody(e2eeMediaType)).build()
                    }
                    req.method == "GET" && path == "/api/v1/sync/training/pull" -> {
                        val since = req.url.queryParameter("since_revision")!!.toLong()
                        val resp = buildJsonObject {
                            put("current_revision", JsonPrimitive(revision))
                            put("since_revision", JsonPrimitive(since))
                            put("workouts", JsonArray(emptyList()))
                            put("sets", JsonArray(emptyList()))
                            put("routines", JsonArray(emptyList()))
                            put("gyms", JsonArray(emptyList()))
                            put("preferences", JsonArray(emptyList()))
                            put("reviews", JsonArray(emptyList()))
                            put("triage_decisions", JsonArray(emptyList()))
                            put("day_plan_overrides", JsonArray(emptyList()))
                            put("tombstones", JsonArray(emptyList()))
                            put("open_conflicts", JsonArray(emptyList()))
                            put("resolved_conflicts", JsonArray(emptyList()))
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(vaultCodec.seal("GET", path, resp.encodeToByteArray()).toResponseBody(e2eeMediaType)).build()
                    }
                    req.method == "GET" && path == "/api/v1/sync/conflicts" -> {
                        val resp = """{"current_revision":$revision,"open_count":0,"conflicts":[]}"""
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(vaultCodec.seal("GET", path, resp.encodeToByteArray()).toResponseBody(e2eeMediaType)).build()
                    }
                    else -> error("Unexpected ${req.method} $path")
                }
            }
        }.build()

        val (store, _) = seededStore("unpaired-reseed")
        val queueFile = File(folder.root, "unpaired-reseed.sync-queue.json")
        val creds = VaultSyncCredentials(
            debugBaseUrl = "https://vault.invalid/",
            deviceId = deviceId,
            deviceToken = "tok",
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            debugPrivateKeyHex = phoneKeypair.copySecretBytes().joinToString("") { "%02x".format(it) },
        )
        val scope = CoroutineScope(SupervisorJob())
        try {
            // 1. Start unpaired -> make edits (override + triage decision) -> no queue file yet
            val unpairedCtrl1 = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = null,
                keyStoreProvider = { error("never called") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
            )
            assertTrue(store.selectDayPlan(DayPlanKind.cardio))
            unpairedCtrl1.enqueueTriageDecision("ios-unp", "and-unp", "pair")
            assertFalse(queueFile.exists())
            unpairedCtrl1.close()

            // 2. Pair -> reseed & upload uploads both unpaired edits!
            val pairedCtrl1 = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = creds,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
            )
            assertTrue(pairedCtrl1.syncNow(TrainingSyncTrigger.Paired).isSuccess)
            assertEquals("cardio", lastOverride)
            assertTrue("triage_decision" in pushedKinds)
            pairedCtrl1.close()

            // 3. Unpair -> make NEW edits while unpaired -> re-pair -> reseed & upload without loss!
            val unpairedCtrl2 = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = null,
                keyStoreProvider = { error("never called") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
            )
            assertTrue(store.selectDayPlan(DayPlanKind.rest))
            unpairedCtrl2.close()

            pushedKinds.clear()
            val pairedCtrl2 = AndroidTrainingSyncController.fromCredentials(
                store = store,
                queueFile = queueFile,
                credentials = creds,
                keyStoreProvider = { error("debug key") },
                scope = scope,
                httpClient = httpClient,
                now = { today },
            )
            assertTrue(pairedCtrl2.syncNow(TrainingSyncTrigger.Paired).isSuccess)
            assertEquals("rest", lastOverride)
            assertTrue("upsert_day_plan_override" in pushedKinds)
            pairedCtrl2.close()
        } finally {
            scope.cancel()
        }
    }
}
