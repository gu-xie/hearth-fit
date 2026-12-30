package app.hearthfit.android.ui.health

import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/**
 * Debug-only scenarios covering all 8 Health v2 states.
 * Strictly isolated in `src/debug/` — never shipped in release builds.
 */
internal enum class HealthDebugScenario(val label: String) {
    Normal("Normal (28d baseline)"),
    Low("Low Readiness (41)"),
    Triage("Triage Active (2 duplicates)"),
    Building("Building baseline (<7d · 5/7)"),
    Permission("Missing permission"),
    Offline("Offline / Stale (3h)"),
    Empty("Empty (First run)"),
    Conflict("Offline triage conflict"),
}

/**
 * Debug-only synthetic v2 states, #32 canonical feed payloads, #32 -> #26 [CanonicalVaultHealthRepository],
 * and in-process intercepted #24 + #32 [UnifiedConflictInbox] (zero real network!).
 */
internal object HealthDebugFixtures {
    val defaultDate: LocalDate = LocalDate.of(2028, 1, 10)
    private val json = Json { ignoreUnknownKeys = true }

    fun trendRepository(): VaultHealthRepository = syntheticVault

    fun feedSource(scenario: HealthDebugScenario): CanonicalFeedSource =
        CanonicalFeedSource { date, sleepGoalMinutes ->
            if (scenario == HealthDebugScenario.Empty) null
            else canonicalFeedJson(scenario, date, sleepGoalMinutes)
        }

    /**
     * Exercises the real `#32 canonical feed -> #26 VaultHealthRepository.trends90` pipeline
     * with realistic `null` calendar gaps (skipping every 13th day).
     */
    fun canonicalTrendRepository(
        date: LocalDate = defaultDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    ): VaultHealthRepository {
        val start = date.minusDays(89)
        return CanonicalVaultHealthRepository(
            source = CanonicalFeedSource { cursor, goal ->
                val dayIndex = (cursor.toEpochDay() - start.toEpochDay()).toInt()
                if (dayIndex in 0..89 && dayIndex % 13 == 4) {
                    null // genuine calendar gap preserved by trends90
                } else {
                    canonicalFeedJson(HealthDebugScenario.Normal, cursor, goal)
                }
            },
            sleepGoalProvider = { sleepGoalMinutes },
        )
    }

    /**
     * In-process intercepted OkHttp [VaultConflictInbox] (zero real network!) implementing #24's
     * `/api/v1/sync/conflicts` and `/api/v1/sync/conflicts/{id}/resolve` endpoints.
     */
    fun interceptedConflictInbox(failResolveOnce: Boolean = false): VaultConflictInbox {
        val conflictJson = """
            {
              "conflict_id": "vc-101",
              "entity_id": "cycle-bike|cycle-watch",
              "accepted_value": "{\"action\":\"merge\",\"primary\":\"Peloton\"}",
              "incoming_value": "{\"action\":\"keep_separate\"}",
              "accepted_by_device_id": "iPhone",
              "incoming_by_device_id": "Pixel",
              "status": "open"
            }
        """.trimIndent()
        var currentStatus = "open"
        var resolveAttempts = 0

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            if (request.method == "GET" && path == "/api/v1/sync/conflicts") {
                val list = if (currentStatus == "open") "[$conflictJson]" else "[]"
                val body = """{"open_count":${if (currentStatus == "open") 1 else 0},"conflicts":$list}"""
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build()
            } else if (request.method == "POST" && path == "/api/v1/sync/conflicts/vc-101/resolve") {
                resolveAttempts++
                if (failResolveOnce && resolveAttempts == 1) {
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(503)
                        .message("Vault temporarily unavailable")
                        .body("""{"error":"unavailable"}""".toResponseBody())
                        .build()
                } else {
                    val buffer = Buffer()
                    request.body?.writeTo(buffer)
                    val parsed = Json.parseToJsonElement(buffer.readUtf8()) as JsonObject
                    val choice = parsed["choice"]?.jsonPrimitive?.content ?: "keep_accepted"
                    currentStatus = "resolved_$choice"
                    val updated = conflictJson.replace("\"status\": \"open\"", "\"status\": \"$currentStatus\"")
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"ok":true,"conflict":$updated}""".toResponseBody())
                        .build()
                }
            } else {
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("{}".toResponseBody())
                    .build()
            }
        }.build()

        return VaultConflictInbox(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "debug-device-token" },
            client = client,
        )
    }

    /**
     * In-process intercepted [UnifiedConflictInbox] serving BOTH:
     * - Kind 1 (#24): `sync-conflict-24` over `/api/v1/sync/conflicts` + `/api/v1/sync/conflicts/sync-conflict-24/resolve`
     * - Kind 2 (#32): `triage-conflict-32` over `/api/v1/sync/canonical/feed` + `/api/v1/sync/canonical/triage/conflicts/triage-conflict-32/resolve`
     *   using mandatory `application/vnd.pulsebridge.e2ee+json` v2 E2EE envelope framing.
     */
    fun interceptedUnifiedConflictInbox(failResolveOnce: Boolean = false): UnifiedConflictInbox {
        val syncConflictJson = """
            {
              "conflict_id": "sync-conflict-24",
              "entity_id": "cycle-bike|cycle-watch",
              "accepted_value": "{\"action\":\"merge\",\"primary\":\"Peloton\"}",
              "incoming_value": "{\"action\":\"keep_separate\"}",
              "accepted_by_device_id": "iPhone",
              "incoming_by_device_id": "Pixel",
              "status": "open"
            }
        """.trimIndent()
        var syncStatus = "open"
        var syncAttempts = 0

        val syncClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            when {
                request.method == "GET" && path == "/api/v1/sync/conflicts" -> {
                    val list = if (syncStatus == "open") "[$syncConflictJson]" else "[]"
                    val body = """{"open_count":${if (syncStatus == "open") 1 else 0},"conflicts":$list}"""
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body(body.toResponseBody()).build()
                }
                request.method == "POST" && path == "/api/v1/sync/conflicts/sync-conflict-24/resolve" -> {
                    syncAttempts++
                    if (failResolveOnce && syncAttempts == 1) {
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(503).message("Unavailable").body("""{"error":"unavailable"}""".toResponseBody()).build()
                    } else {
                        val buffer = Buffer()
                        request.body?.writeTo(buffer)
                        val choice = (Json.parseToJsonElement(buffer.readUtf8()) as JsonObject)["choice"]?.jsonPrimitive?.content ?: "keep_accepted"
                        syncStatus = "resolved_$choice"
                        val updated = syncConflictJson.replace("\"status\": \"open\"", "\"status\": \"$syncStatus\"")
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK").body("""{"ok":true,"conflict":$updated}""".toResponseBody()).build()
                    }
                }
                else -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(404).message("Not Found").body("{}".toResponseBody()).build()
            }
        }.build()

        val e2eeCodec = object : CanonicalE2eeCodec {
            override fun seal(method: String, path: String, plaintext: ByteArray): ByteArray {
                val env = E2eeEnvelopeWire(
                    version = 2,
                    deviceId = "pixel-debug",
                    ephemeralPubkeyB64 = Base64.getEncoder().encodeToString("$method:$path".encodeToByteArray()),
                    nonceB64 = Base64.getEncoder().encodeToString("debug-nonce".encodeToByteArray()),
                    ciphertextB64 = Base64.getEncoder().encodeToString(plaintext),
                )
                return json.encodeToString(env).encodeToByteArray()
            }

            override fun open(method: String, path: String, envelopeBytes: ByteArray): ByteArray {
                val env = json.decodeFromString<E2eeEnvelopeWire>(envelopeBytes.decodeToString())
                require(env.version == 2) { "Expected E2EE v2 envelope" }
                return Base64.getDecoder().decode(env.ciphertextB64)
            }
        }

        val canonicalConflictJson = """
            {
              "conflict_id": "triage-conflict-32",
              "target_key": "health_connect:c1-peloton|apple_health:c1-ultra3",
              "base_revision": 41,
              "proposal_a": {
                "device_id": "iPhone",
                "mutation_id": "m-iphone-1",
                "action": {"Merge":{"keys":[{"ecosystem":"health_connect","origin_record_id":"c1-peloton"},{"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}],"manual_primary":{"ecosystem":"health_connect","origin_record_id":"c1-peloton"}}},
                "decided_at": "08:14"
              },
              "proposal_b": {
                "device_id": "Pixel",
                "mutation_id": "m-pixel-1",
                "action": {"KeepSeparate":{"keys":[{"ecosystem":"health_connect","origin_record_id":"c1-peloton"},{"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}]}},
                "decided_at": "08:19"
              },
              "status": "open",
              "created_revision": 42,
              "created_at": "2028-01-10T08:20:00Z"
            }
        """.trimIndent()
        var canonicalStatus = "open"
        var canonicalAttempts = 0
        val e2eeMedia = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

        val canonicalClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            when {
                request.method == "GET" && path == "/api/v1/sync/canonical/feed" -> {
                    val list = if (canonicalStatus == "open") "[$canonicalConflictJson]" else "[]"
                    val plain = """{"vault_revision":42,"triage_conflicts":$list}""".encodeToByteArray()
                    val sealed = e2eeCodec.seal("GET", path, plain)
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMedia)).build()
                }
                request.method == "POST" && path == "/api/v1/sync/canonical/triage/conflicts/triage-conflict-32/resolve" -> {
                    canonicalAttempts++
                    if (failResolveOnce && canonicalAttempts == 1) {
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(503).message("Unavailable")
                            .body("""{"error":"unavailable","message":"Vault temporarily offline"}""".toResponseBody()).build()
                    } else {
                        val buffer = Buffer()
                        request.body?.writeTo(buffer)
                        val opened = e2eeCodec.open("POST", path, buffer.readByteArray()).decodeToString()
                        val reqObj = Json.parseToJsonElement(opened) as JsonObject
                        val resolution = reqObj["resolution"]?.jsonPrimitive?.content ?: "apply_first"
                        canonicalStatus = if (resolution == "apply_second") "resolved_second" else "resolved_first"
                        val updated = canonicalConflictJson.replace("\"status\": \"open\"", "\"status\": \"$canonicalStatus\"")
                        val plain = """{"vault_revision":43,"conflict":$updated,"applied_decision_id":"dec-43"}""".encodeToByteArray()
                        val sealed = e2eeCodec.seal("POST", path, plain)
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(sealed.toResponseBody(e2eeMedia)).build()
                    }
                }
                else -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(404).message("Not Found").body("{}".toResponseBody()).build()
            }
        }.build()

        val syncInbox = VaultConflictInbox(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "debug-device-token" },
            client = syncClient,
        )
        val canonicalTransport = HttpCanonicalTriageConflictTransport(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "debug-device-token" },
            e2eeCodec = e2eeCodec,
            client = canonicalClient,
        )
        return UnifiedConflictInbox(
            syncInbox = syncInbox,
            canonicalTransport = canonicalTransport,
        )
    }

    /**
     * Synchronous state builder for Compose `@Preview`s.
     */
    fun previewUiState(
        scenario: HealthDebugScenario,
        date: LocalDate = defaultDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    ): HealthV2UiState {
        if (scenario == HealthDebugScenario.Empty) {
            return HealthV2UiState(
                core = HealthFixture.Empty.state(),
                scoreDate = date,
                vaultConnected = false,
            )
        }
        val baseCore = scenario.toHealthFixture().state()
        val core = if (sleepGoalMinutes == baseCore.goalMinutes) baseCore else baseCore.setGoal(sleepGoalMinutes)
        return HealthV2UiState(
            core = core,
            scoreDate = date,
            feedMeta = buildFeedMeta(scenario, core, date),
            vaultConnected = scenario != HealthDebugScenario.Offline,
            lastSyncedLabel = if (scenario == HealthDebugScenario.Offline) "3h ago" else "2m ago",
        )
    }

    suspend fun uiState(
        scenario: HealthDebugScenario,
        date: LocalDate = defaultDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    ): HealthV2UiState {
        if (scenario == HealthDebugScenario.Empty) {
            return HealthV2UiState(
                core = HealthFixture.Empty.state(),
                scoreDate = date,
                vaultConnected = false,
            )
        }

        val base = previewUiState(scenario, date, sleepGoalMinutes)
        val trends = if (scenario == HealthDebugScenario.Building) {
            syntheticVault.trends90(date).mapIndexed { index, point ->
                if (index < 85) point.copy(day = null) else point
            }
        } else {
            syntheticVault.trends90(date)
        }
        val unified = if (scenario == HealthDebugScenario.Conflict) {
            val inbox = interceptedUnifiedConflictInbox()
            inbox.refresh()
            inbox.conflicts.value
        } else {
            emptyList()
        }
        val legacyConflicts = if (scenario == HealthDebugScenario.Conflict) {
            val inbox = interceptedConflictInbox()
            inbox.refresh()
            inbox.conflicts.value
        } else {
            emptyList()
        }

        return base.copy(
            trendPoints = trends,
            unifiedConflicts = unified,
            vaultConflicts = legacyConflicts,
        )
    }

    fun canonicalFeedJson(
        scenario: HealthDebugScenario,
        date: LocalDate = defaultDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    ): String {
        val dateStr = date.toString()
        val goalHours = String.format(Locale.US, "%.2f", sleepGoalMinutes / 60.0)
        val dayStartMs = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

        val isLow = scenario == HealthDebugScenario.Low
        val isBuilding = scenario == HealthDebugScenario.Building
        val isPermission = scenario == HealthDebugScenario.Permission
        val isTriage = scenario == HealthDebugScenario.Triage
        val isConflict = scenario == HealthDebugScenario.Conflict

        val readinessStatus = if (isBuilding || isPermission) "not_enough_data" else "ready"
        val readinessScore = when {
            isBuilding || isPermission -> "null"
            isLow -> "41.0"
            else -> "82.0"
        }
        val hrvScore = when {
            isBuilding || isPermission -> "null"
            isLow -> "30.0"
            else -> "80.0"
        }
        val rhrScore = when {
            isBuilding -> "null"
            isLow -> "30.0"
            else -> "70.0"
        }
        val sleepScore = when {
            isBuilding || isPermission -> "null"
            isLow -> "67.0"
            else -> "97.0"
        }
        val missingReasonsJson = when {
            isBuilding -> """["hrv_baseline_insufficient"]"""
            isPermission -> """["hrv_missing","sleep_missing"]"""
            else -> "[]"
        }
        val baselineDays = if (isBuilding) 5 else 28
        val sleepAsleepMin = when {
            isLow -> 318
            isBuilding -> 450
            else -> 462
        }
        val sleepInBedMin = when {
            isLow -> 392
            isBuilding -> 500
            else -> 502
        }
        val sleepEfficiency = when {
            isLow -> 0.81
            isBuilding -> 0.90
            else -> 0.92
        }
        val hrvSdnn = when {
            isLow -> 44
            isBuilding -> 61
            else -> 64
        }
        val hrvRmssd = when {
            isLow -> 50
            isBuilding -> 56
            else -> 58
        }
        val rhrBpm = when {
            isLow -> 59
            isBuilding || isPermission -> 52
            else -> 51
        }
        val steps = when {
            isLow -> 5480
            isBuilding -> 8140
            else -> 9420
        }
        val distanceMeters = when {
            isLow -> 4100.0
            isBuilding -> 6100.0
            else -> 7200.0
        }
        val activeKcal = when {
            isLow -> 390.0
            isBuilding -> 540.0
            else -> 680.0
        }
        val pushMinutes = when {
            isLow -> 36
            isBuilding -> 48
            else -> 52
        }
        val includeRide = !isLow && !isBuilding
        val pushLoad = pushMinutes.toDouble()
        val rideLoad = if (includeRide) 30.0 else 0.0
        val stepsLoad = kotlin.math.round((steps / 1000.0) * 10.0) / 10.0
        val totalStrain = kotlin.math.round((pushLoad + rideLoad + stepsLoad) * 10.0) / 10.0

        val historyCount = if (isBuilding) 5 else 7
        val historyDates = (historyCount downTo 1).map { date.minusDays(it.toLong()).toString() }

        val sleepHistoryJson = historyDates.joinToString(",") { d ->
            """{"date":"$d","asleep_duration_ms":${sleepAsleepMin * 60_000L}}"""
        }
        val hrvSdnnHistoryJson = historyDates.joinToString(",") { d ->
            """{"date":"$d","value":${hrvSdnn - 2}.0}"""
        }
        val hrvRmssdHistoryJson = historyDates.joinToString(",") { d ->
            """{"date":"$d","value":${hrvRmssd - 2}.0}"""
        }
        val rhrHistoryJson = historyDates.joinToString(",") { d ->
            """{"date":"$d","value":${rhrBpm + 1}.0}"""
        }
        val strainHistoryJson = if (isBuilding) {
            ""
        } else {
            listOf(80.0, 82.0, 86.0, 88.0, 84.0, 85.0, 83.0).zip(historyDates) { v, d ->
                """{"date":"$d","value":$v}"""
            }.joinToString(",")
        }

        val lastNightJson = if (isPermission) {
            "null"
        } else {
            val deepMs = (if (isLow) 41 else if (isBuilding) 81 else 92) * 60_000L
            val coreMs = (if (isLow) 184 else if (isBuilding) 248 else 245) * 60_000L
            val remMs = (if (isLow) 54 else if (isBuilding) 95 else 102) * 60_000L
            val awakeMs = (if (isLow) 39 else if (isBuilding) 26 else 23) * 60_000L
            """
            {
              "date": "$dateStr",
              "start_ms": ${dayStartMs - 44 * 60_000L},
              "end_ms": ${dayStartMs + (sleepInBedMin - 44) * 60_000L},
              "asleep_duration_ms": ${sleepAsleepMin * 60_000L},
              "in_bed_duration_ms": ${sleepInBedMin * 60_000L},
              "efficiency": $sleepEfficiency,
              "stages": [],
              "stage_totals_ms": {
                "awake_ms": $awakeMs,
                "rem_ms": $remMs,
                "core_ms": $coreMs,
                "deep_ms": $deepMs,
                "unspecified_ms": 0
              },
              "sources": ["Ultra 3", "Fitbit Air"]
            }
            """.trimIndent()
        }

        val napsJson = if (isPermission) {
            "[]"
        } else {
            """
            [
              {
                "date": "$dateStr",
                "start_ms": ${dayStartMs + 852 * 60_000L},
                "end_ms": ${dayStartMs + 880 * 60_000L},
                "asleep_duration_ms": ${28 * 60_000L},
                "stages": [],
                "sources": ["Ultra 3"]
              }
            ]
            """.trimIndent()
        }

        val hrvBaselinesJson = if (isPermission) {
            "[]"
        } else {
            """
            [
              {
                "method": "sdnn",
                "device_id": "watch",
                "source_label": "Ultra 3",
                "latest_value_ms": $hrvSdnn.0,
                "baseline_median_ms": 58.0,
                "baseline_days": $baselineDays,
                "history_7d": [$hrvSdnnHistoryJson]
              },
              {
                "method": "rmssd",
                "device_id": "tracker",
                "source_label": "Fitbit Air",
                "latest_value_ms": $hrvRmssd.0,
                "baseline_median_ms": 54.0,
                "baseline_days": $baselineDays,
                "history_7d": [$hrvRmssdHistoryJson]
              }
            ]
            """.trimIndent()
        }

        val hrvComponentScoresJson = if (isBuilding || isPermission) {
            "[]"
        } else {
            val sdnnScoreInt = if (isLow) 30 else 80
            val rmssdScoreInt = if (isLow) 34 else 78
            """
            [
              {"device_id":"watch","method":"sdnn","score":$sdnnScoreInt},
              {"device_id":"tracker","method":"rmssd","score":$rmssdScoreInt}
            ]
            """.trimIndent()
        }

        val pushSetsJson = (1..9).joinToString(",") { idx ->
            """{"set_id":"set-$idx","exercise":"Barbell Bench Press","reps":9,"weight_kg":81.3}"""
        }

        val pushWorkoutJson = """
            {
              "id": "cw-push-a",
              "primary_key": {"ecosystem":"apple_health","origin_record_id":"push-ultra3"},
              "primary_source_label": "Ultra 3",
              "source_keys": [
                {"ecosystem":"apple_health","origin_record_id":"push-ultra3"},
                {"ecosystem":"hearth_fit","origin_record_id":"push-hearth"}
              ],
              "title": "Push A",
              "subtype": "traditional_strength_training",
              "start_ms": ${dayStartMs + 378 * 60_000L},
              "end_ms": ${dayStartMs + (378 + pushMinutes) * 60_000L},
              "duration_ms": ${pushMinutes * 60_000L},
              "richness_breakdown": {
                "hearth_fit_sets_pts": 0,
                "hr_series_pts": 3,
                "hr_summary_pts": 0,
                "gps_route_pts": 0,
                "distance_pts": 0,
                "active_energy_pts": 1,
                "extras_pts": 1,
                "total": 5
              },
              "avg_hr_bpm": {"value":128.0,"source_key":{"ecosystem":"apple_health","origin_record_id":"push-ultra3"},"source_label":"Ultra 3"},
              "max_hr_bpm": {"value":156.0,"source_key":{"ecosystem":"apple_health","origin_record_id":"push-ultra3"},"source_label":"Ultra 3"},
              "active_energy_kcal": {"value":342.0,"source_key":{"ecosystem":"apple_health","origin_record_id":"push-ultra3"},"source_label":"Ultra 3"},
              "has_pause_intervals": {"value":true,"source_key":{"ecosystem":"apple_health","origin_record_id":"push-ultra3"},"source_label":"Ultra 3"},
              "attached_sets": [$pushSetsJson],
              "attached_reviews": []
            }
        """.trimIndent()

        val rideWorkoutJson = """
            {
              "id": "cw-hiit-ride",
              "primary_key": {"ecosystem":"health_connect","origin_record_id":"ride-peloton"},
              "primary_source_label": "Peloton",
              "source_keys": [
                {"ecosystem":"health_connect","origin_record_id":"ride-peloton"},
                {"ecosystem":"health_connect","origin_record_id":"ride-pixel"}
              ],
              "title": "30 min HIIT Ride",
              "subtype": "cycling",
              "start_ms": ${dayStartMs + 735 * 60_000L},
              "end_ms": ${dayStartMs + 765 * 60_000L},
              "duration_ms": ${30 * 60_000L},
              "richness_breakdown": {
                "hearth_fit_sets_pts": 0,
                "hr_series_pts": 3,
                "hr_summary_pts": 0,
                "gps_route_pts": 0,
                "distance_pts": 2,
                "active_energy_pts": 1,
                "extras_pts": 0,
                "total": 6
              },
              "distance_meters": {"value":14200.0,"source_key":{"ecosystem":"health_connect","origin_record_id":"ride-peloton"},"source_label":"Peloton"},
              "avg_hr_bpm": {"value":154.0,"source_key":{"ecosystem":"health_connect","origin_record_id":"ride-peloton"},"source_label":"Peloton"},
              "max_hr_bpm": {"value":178.0,"source_key":{"ecosystem":"health_connect","origin_record_id":"ride-peloton"},"source_label":"Peloton"},
              "active_energy_kcal": {"value":338.0,"source_key":{"ecosystem":"health_connect","origin_record_id":"ride-peloton"},"source_label":"Peloton"},
              "attached_sets": [],
              "attached_reviews": []
            }
        """.trimIndent()

        val canonicalWorkoutsJson = if (includeRide) "$pushWorkoutJson,$rideWorkoutJson" else pushWorkoutJson

        val contributorsJson = buildList {
            add("""{"kind":"workout","id":"cw-push-a","label":"Push A","load":$pushLoad,"active_minutes":$pushMinutes.0,"effort_used":5.0,"used_default_effort":true,"source_label":"Ultra 3"}""")
            if (includeRide) {
                add("""{"kind":"workout","id":"cw-hiit-ride","label":"30 min HIIT Ride","load":30.0,"active_minutes":30.0,"effort_used":5.0,"used_default_effort":true,"source_label":"Peloton"}""")
            }
            add("""{"kind":"daily_steps","label":"Daily Steps","load":$stepsLoad,"used_default_effort":false,"steps":$steps,"source_label":"Ultra 3"}""")
        }.joinToString(",")

        val triageItemsJson = when {
            isTriage -> """
                [
                  {
                    "id": "tri-1",
                    "kind": "possible_duplicate",
                    "title": "Indoor Cycling",
                    "record_keys": [
                      {"ecosystem":"health_connect","origin_record_id":"t1-peloton"},
                      {"ecosystem":"apple_health","origin_record_id":"t1-ultra3"}
                    ],
                    "source_labels": ["Peloton", "Ultra 3"],
                    "time_ranges": [
                      [${dayStartMs + 432 * 60_000L}, ${dayStartMs + 462 * 60_000L}],
                      [${dayStartMs + 450 * 60_000L}, ${dayStartMs + 478 * 60_000L}]
                    ],
                    "reasons": ["StartDiffExceeded"],
                    "status": "open"
                  },
                  {
                    "id": "tri-2",
                    "kind": "possible_duplicate",
                    "title": "Core & Strength",
                    "record_keys": [
                      {"ecosystem":"hearth_fit","origin_record_id":"t2-hearth"},
                      {"ecosystem":"health_connect","origin_record_id":"t2-pixel"}
                    ],
                    "source_labels": ["Hearth Fit", "Pixel / Health Connect"],
                    "time_ranges": [
                      [${dayStartMs + 1025 * 60_000L}, ${dayStartMs + 1070 * 60_000L}],
                      [${dayStartMs + 1030 * 60_000L}, ${dayStartMs + 1068 * 60_000L}]
                    ],
                    "reasons": ["SubtypeReviewOnly"],
                    "status": "open"
                  }
                ]
            """.trimIndent()

            isConflict -> """
                [
                  {
                    "id": "tri-conflict-1",
                    "kind": "possible_duplicate",
                    "title": "Indoor Cycling",
                    "record_keys": [
                      {"ecosystem":"health_connect","origin_record_id":"c1-peloton"},
                      {"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}
                    ],
                    "source_labels": ["Peloton", "Ultra 3"],
                    "time_ranges": [
                      [${dayStartMs + 432 * 60_000L}, ${dayStartMs + 462 * 60_000L}],
                      [${dayStartMs + 450 * 60_000L}, ${dayStartMs + 478 * 60_000L}]
                    ],
                    "reasons": ["StartDiffExceeded"],
                    "status": "open"
                  }
                ]
            """.trimIndent()

            else -> "[]"
        }

        val triageConflictsJson = if (isConflict) {
            """
            [
              {
                "conflict_id": "triage-conflict-32",
                "target_key": "health_connect:c1-peloton|apple_health:c1-ultra3",
                "proposal_a": {
                  "device_id": "iPhone",
                  "mutation_id": "m-iphone-1",
                  "action": {"Merge":{"keys":[{"ecosystem":"health_connect","origin_record_id":"c1-peloton"},{"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}],"manual_primary":{"ecosystem":"health_connect","origin_record_id":"c1-peloton"}}},
                  "decided_at": "08:14"
                },
                "proposal_b": {
                  "device_id": "Pixel",
                  "mutation_id": "m-pixel-1",
                  "action": {"KeepSeparate":{"keys":[{"ecosystem":"health_connect","origin_record_id":"c1-peloton"},{"ecosystem":"apple_health","origin_record_id":"c1-ultra3"}]}},
                  "decided_at": "08:19"
                },
                "status": "open"
              }
            ]
            """.trimIndent()
        } else {
            "[]"
        }

        return """
        {
          "vault_revision": 42,
          "read_only_health": true,
          "canonical_workouts": [$canonicalWorkoutsJson],
          "health_summary": {
            "date": "$dateStr",
            "readiness": {
              "status": "$readinessStatus",
              "score": $readinessScore,
              "is_estimate": true,
              "components": {
                "hrv_score": $hrvScore,
                "rhr_score": $rhrScore,
                "sleep_score": $sleepScore
              },
              "inputs": {
                "sleep_goal_hours": $goalHours,
                "hrv_device_id": ${if (isPermission) "null" else "\"watch\""},
                "hrv_method": ${if (isPermission) "null" else "\"sdnn\""},
                "hrv_baseline_days": $baselineDays,
                "rhr_baseline_days": $baselineDays,
                "rhr_baseline_bpm": 53.0
              },
              "missing_reasons": $missingReasonsJson
            },
            "readiness_components": {
              "hrv_scores": $hrvComponentScoresJson
            },
            "sleep": {
              "last_night": $lastNightJson,
              "naps": $napsJson,
              "history_7d": [$sleepHistoryJson],
              "seven_day_average_asleep_ms": ${sleepAsleepMin * 60_000L},
              "sources": ${if (isPermission) "[]" else """["Ultra 3","Fitbit Air"]"""}
            },
            "hrv": {
              "selected": ${if (isPermission) "null" else """{"method":"sdnn","device_id":"watch","value_ms":$hrvSdnn.0}"""},
              "baselines": $hrvBaselinesJson
            },
            "resting_hr": {
              "latest_bpm": $rhrBpm.0,
              "baseline_median_bpm": 53.0,
              "baseline_days": $baselineDays,
              "selected_source_label": "Ultra 3",
              "history_7d": [$rhrHistoryJson],
              "sources": ["Ultra 3"]
            },
            "strain": {
              "daily_load": $totalStrain,
              "contributors": [$contributorsJson],
              "seven_day_average": ${if (isBuilding) "null" else "84.0"},
              "history_7d": [$strainHistoryJson]
            },
            "daily_activity": {
              "steps": $steps,
              "distance_meters": $distanceMeters,
              "active_energy_kcal": $activeKcal,
              "may_include_duplicates": ${isTriage || isConflict}
            }
          },
          "triage_items": $triageItemsJson,
          "triage_conflicts": $triageConflictsJson
        }
        """.trimIndent()
    }

    private fun HealthDebugScenario.toHealthFixture(): HealthFixture = when (this) {
        HealthDebugScenario.Normal -> HealthFixture.Normal
        HealthDebugScenario.Low -> HealthFixture.Low
        HealthDebugScenario.Triage -> HealthFixture.Triage
        HealthDebugScenario.Building -> HealthFixture.Building
        HealthDebugScenario.Permission -> HealthFixture.Permission
        HealthDebugScenario.Offline -> HealthFixture.Offline
        HealthDebugScenario.Empty -> HealthFixture.Empty
        HealthDebugScenario.Conflict -> HealthFixture.Conflict
    }

    private fun buildFeedMeta(
        scenario: HealthDebugScenario,
        core: HealthViewState,
        date: LocalDate,
    ): CanonicalFeedMeta {
        val day = core.day
        val isLow = scenario == HealthDebugScenario.Low
        val isBuilding = scenario == HealthDebugScenario.Building
        val isPermission = scenario == HealthDebugScenario.Permission
        val baselineDays = if (isBuilding) 5 else 28

        val sleepStages = if (isPermission || day?.mainSleep == null) {
            null
        } else {
            CanonicalSleepStagesMeta(
                deepMinutes = if (isLow) 41 else if (isBuilding) 81 else 92,
                coreMinutes = if (isLow) 184 else if (isBuilding) 248 else 245,
                remMinutes = if (isLow) 54 else if (isBuilding) 95 else 102,
                awakeMinutes = if (isLow) 39 else if (isBuilding) 26 else 23,
                efficiencyPercent = if (isLow) 81 else if (isBuilding) 90 else 92,
                inBedMinutes = if (isLow) 392 else if (isBuilding) 500 else 502,
            )
        }

        val sleepSources = if (isPermission) {
            emptyList()
        } else {
            day?.sleep.orEmpty().map { it.source }.distinct()
        }

        val hrvBaselines = if (isPermission) {
            emptyMap()
        } else {
            day?.hrvMs.orEmpty().entries.associate { (key, valueMs) ->
                val sourceLabel = when (key.deviceId) {
                    "watch" -> "Ultra 3"
                    "tracker" -> "Fitbit Air"
                    else -> key.deviceId
                }
                key to CanonicalHrvBaselineMeta(
                    key = key,
                    sourceLabel = sourceLabel,
                    latestValueMs = valueMs,
                    baselineMedianMs = day?.hrvMedian(key),
                    baselineDays = baselineDays,
                )
            }
        }

        val rhrMeta = day?.restingBpm?.let { bpm ->
            CanonicalRhrMeta(
                latestBpm = bpm,
                baselineMedianBpm = if (isBuilding) null else 53.0,
                baselineDays = baselineDays,
                sourceLabel = "Ultra 3",
            )
        }

        val workoutMetaByIds = core.route.workouts.associate { workout ->
            val isPush = workout.title.equals("Push A", ignoreCase = true)
            val isStrength = isPush || workout.sourceFor(RecordedField.CompletedSets) != null
            val canonicalId = when {
                isPush -> "workout-push"
                workout.title.contains("HIIT", ignoreCase = true) -> "workout-hiit"
                else -> workout.ids.sorted().joinToString("-")
            }
            val richnessSummary = buildRichnessSummary(workout)
            val plainReason = when {
                isPush -> "Has heart rate, energy and pauses; your completed sets stay attached."
                workout.title.contains("HIIT", ignoreCase = true) ->
                    "Has heart rate, distance and energy from the ride."
                workout.needsReview -> workout.reason ?: "Overlapping recordings require your review."
                else -> "Selected from canonical source recordings."
            }
            workout.ids to CanonicalWorkoutMeta(
                canonicalId = canonicalId,
                recordingIds = workout.ids,
                subtype = if (isStrength) "traditional_strength_training" else "cycling",
                isStrength = isStrength,
                setsSummary = if (isPush) "9 sets · 14,520 lb" else workout.sourceFor(RecordedField.CompletedSets)?.fields?.get(RecordedField.CompletedSets),
                distanceKm = if (workout.title.contains("HIIT", ignoreCase = true)) 14.8 else null,
                activeEnergyKcal = if (isPush) 312 else if (workout.title.contains("HIIT", ignoreCase = true)) 368 else null,
                avgHrBpm = if (isPush) 124 else if (workout.title.contains("HIIT", ignoreCase = true)) 154 else null,
                maxHrBpm = if (isPush) 156 else if (workout.title.contains("HIIT", ignoreCase = true)) 178 else null,
                richnessSummary = richnessSummary,
                richnessTotal = workout.primary.richness,
                plainSourceReason = plainReason,
                manualPrimary = workout.manualPrimary,
            )
        }

        val strainContributors = buildList {
            core.route.workouts.filter { !it.needsReview }.forEach { workout ->
                val load = workout.load ?: return@forEach
                add(
                    CanonicalStrainContributorMeta(
                        kind = "workout",
                        id = workoutMetaByIds[workout.ids]?.canonicalId,
                        label = workout.title,
                        load = load,
                        activeMinutes = workout.minutesSource?.activeMinutes?.toDouble(),
                        effortUsed = workout.effort.toDouble(),
                        usedDefaultEffort = workout.reviewedEffort == null,
                        steps = null,
                        sourceLabel = workout.primary.source,
                    ),
                )
            }
            day?.steps?.let { steps ->
                add(
                    CanonicalStrainContributorMeta(
                        kind = "daily_steps",
                        id = null,
                        label = "Daily Steps",
                        load = kotlin.math.round((steps / 1000.0) * 10.0) / 10.0,
                        activeMinutes = null,
                        effortUsed = null,
                        usedDefaultEffort = false,
                        steps = steps,
                        sourceLabel = "Ultra 3",
                    ),
                )
            }
        }

        return CanonicalFeedMeta(
            date = date,
            vaultRevision = 42L,
            readOnlyHealth = true,
            sleepStages = sleepStages,
            sleepSources = sleepSources,
            hrvBaselines = hrvBaselines,
            rhrMeta = rhrMeta,
            strainContributors = strainContributors,
            strainSevenDayAverage = day?.averageLoad,
            mayIncludeDuplicates = core.unresolved > 0,
            workoutMetaByIds = workoutMetaByIds,
            triageConflicts = emptyList(),
        )
    }

    private fun buildRichnessSummary(workout: UnifiedWorkout): String =
        workout.recordings.joinToString(" · ") { recording ->
            val parts = buildList {
                if (RecordedField.CompletedSets in recording.fields) add("Completed sets +5")
                if (RecordedField.HeartRateSeries in recording.fields) add("Heart rate series +3")
                if (RecordedField.Distance in recording.fields) add("Distance +2")
                if (RecordedField.ActiveEnergy in recording.fields) add("Active energy +1")
                if (RecordedField.Pauses in recording.fields) add("Pauses +1")
            }
            val detail = if (parts.isEmpty()) "telemetry richness" else parts.joinToString(", ")
            "${recording.source}: $detail (${recording.richness} pts)"
        }
}
