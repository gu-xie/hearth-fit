package app.hearthfit.android.ui.health

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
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
 * Debug-only synthetic v2 states built directly on #26's [HealthFixture], [syntheticVault],
 * and an in-process intercepted #24 [VaultConflictInbox] (zero real network!).
 */
internal object HealthDebugFixtures {
    val defaultDate: LocalDate = LocalDate.of(2028, 1, 10)

    fun trendRepository(): VaultHealthRepository = syntheticVault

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
     * Synchronous state builder for Compose `@Preview`s (non-suspending; uses empty trendPoints/conflicts
     * unless loaded via [uiState]).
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
        val conflicts = if (scenario == HealthDebugScenario.Conflict) {
            val inbox = interceptedConflictInbox()
            inbox.refresh()
            inbox.conflicts.value
        } else {
            emptyList()
        }

        return base.copy(
            trendPoints = trends,
            vaultConflicts = conflicts,
        )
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
                val median = day?.hrvMedian(key)
                key to CanonicalHrvBaselineMeta(
                    key = key,
                    sourceLabel = sourceLabel,
                    latestValueMs = valueMs,
                    baselineMedianMs = median,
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
