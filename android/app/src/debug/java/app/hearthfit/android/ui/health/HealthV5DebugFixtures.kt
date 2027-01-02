package app.hearthfit.android.ui.health

import java.time.LocalDate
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
 * Debug-only scenarios covering ALL Health v5 screenshots & states:
 * - Core 8 states (`Normal`, `Low`, `Triage`, `Building`, `Permission`, `Offline`, `Empty`, `Conflict`)
 * - First Week (`FirstWeekDay1`, `FirstWeekDay4`, `FirstWeekDay7`, `FirstWeekDay7Ready`)
 * - Edge Days (`EdgeRest`, `EdgeTwoWorkouts`, `EdgeMissed`, `EdgeTravel`, `EdgeAlerts3`)
 * - Moments (`Evening`, `PostWorkout`, `FirstMorningReminder`)
 *
 * Strictly isolated in `src/debug/` — never shipped in release builds.
 */
internal enum class HealthV5DebugScenario(val wireName: String) {
    Normal("normal"),
    Low("low"),
    Triage("triage"),
    Building("building"),
    Permission("permission"),
    Offline("offline"),
    Empty("empty"),
    Conflict("conflict"),
    FirstWeekDay1("day1"),
    FirstWeekDay4("day4"),
    FirstWeekDay7("day7"),
    FirstWeekDay7Ready("day7_ready"),
    EdgeRest("rest"),
    EdgeTwoWorkouts("two_workouts"),
    EdgeMissed("missed"),
    EdgeTravel("travel"),
    EdgeAlerts3("alerts3"),
    Evening("evening"),
    PostWorkout("post_workout"),
    FirstMorningReminder("first_morning_reminder");

    companion object {
        fun fromWireName(raw: String?): HealthV5DebugScenario {
            val normalized = raw?.trim()?.lowercase() ?: return Normal
            return entries.firstOrNull {
                it.wireName == normalized || it.name.equals(normalized, ignoreCase = true)
            } ?: when (normalized) {
                "low_readiness", "lowreadiness" -> Low
                "building_baseline" -> Building
                "missing_permission" -> Permission
                else -> Normal
            }
        }
    }
}

/**
 * Debug-only synthetic v5 fixture states built cleanly on #26's [HealthFixture], [syntheticVault],
 * and an in-process intercepted #24 [VaultConflictInbox] (zero real network, zero "+1 Core tag").
 */
internal object HealthV5DebugFixtures {
    val defaultDate: LocalDate = LocalDate.of(2028, 1, 10)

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
        val deviceId = "debug-phone"
        val phoneKeypair = E2eeKeypair.generate()
        val vaultKeypair = E2eeKeypair.generate()
        val vaultCodec = PulseBridgeE2eeV2Codec(
            localKeypair = vaultKeypair,
            peerPublicKeyHex = phoneKeypair.publicHex(),
            deviceId = deviceId,
        )
        val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
        var currentStatus = "open"
        var resolveAttempts = 0

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            if (request.header("x-pulsebridge-e2ee") != "1") {
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(400).message("E2EE required")
                    .body("""{"error":"e2ee_required"}""".toResponseBody("application/json".toMediaType())).build()
            }
            when {
                request.method == "GET" && path == "/api/v1/sync/conflicts" -> {
                    val list = if (currentStatus == "open") "[$conflictJson]" else "[]"
                    val body = """{"open_count":${if (currentStatus == "open") 1 else 0},"conflicts":$list}"""
                    val sealed = vaultCodec.seal("GET", path, body.encodeToByteArray())
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                        .body(sealed.toResponseBody(e2eeMediaType)).build()
                }
                request.method == "POST" && path == "/api/v1/sync/conflicts/vc-101/resolve" -> {
                    resolveAttempts++
                    if (failResolveOnce && resolveAttempts == 1) {
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(503).message("Vault unavailable").body("""{"error":"unavailable"}""".toResponseBody()).build()
                    } else {
                        val buffer = Buffer()
                        request.body?.writeTo(buffer)
                        val decrypted = vaultCodec.open("POST", path, buffer.readByteArray()).decodeToString()
                        val parsed = Json.parseToJsonElement(decrypted) as JsonObject
                        val choice = parsed["choice"]?.jsonPrimitive?.content ?: "keep_accepted"
                        currentStatus = "resolved_$choice"
                        val updated = conflictJson.replace("\"status\": \"open\"", "\"status\": \"$currentStatus\"")
                        val responsePlain = """{"ok":true,"conflict":$updated}"""
                        val sealed = vaultCodec.seal("POST", path, responsePlain.encodeToByteArray())
                        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .header("Content-Type", PULSEBRIDGE_E2EE_MEDIA_TYPE)
                            .body(sealed.toResponseBody(e2eeMediaType)).build()
                    }
                }
                else -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(404).message("Not Found").body("{}".toResponseBody()).build()
            }
        }.build()

        return VaultConflictInbox(
            base = "https://vault.invalid/".toHttpUrl(),
            deviceToken = { "debug-device-token" },
            localKeypair = phoneKeypair,
            vaultPublicKeyHex = vaultKeypair.publicHex(),
            deviceId = deviceId,
            client = client,
        )
    }

    fun previewUiState(
        scenario: HealthV5DebugScenario,
        date: LocalDate = defaultDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    ): HealthV5UiState {
        if (scenario == HealthV5DebugScenario.Empty) {
            return HealthV5UiState(
                core = HealthFixture.Empty.state(),
                scoreDate = date,
                wakeTimeLabel = null,
                wakeMinuteOfDay = null,
                bedtimeTimeLabel = null,
                tomorrowPreview = TomorrowPreview("Thursday", "Pull A", 48, 9, "Weighted Pull-Ups 3×6"),
                vaultConnected = false,
            )
        }

        val core = buildCoreState(scenario, sleepGoalMinutes)
        val feedMeta = buildFeedMeta(scenario, core, date)
        val wakeMinute = if (scenario == HealthV5DebugScenario.Permission || scenario == HealthV5DebugScenario.FirstWeekDay1) null else 422 // 7:02 AM
        val wakeLabel = wakeMinute?.let { "7:02 AM" }
        val bedtime = HealthV5Copy.computeBedtimeLabel(wakeMinute, sleepGoalMinutes)
        val defaultTomorrow = when (scenario) {
            HealthV5DebugScenario.EdgeRest -> TomorrowPreview("Thursday", "Push A", 52, 9, "Barbell Bench Press 3×6")
            else -> TomorrowPreview("Thursday", "Pull A", 48, 9, "Weighted Pull-Ups 3×6")
        }

        return HealthV5UiState(
            core = core,
            scoreDate = date,
            dayPhase = when (scenario) {
                HealthV5DebugScenario.Evening -> DayPhase.Evening
                HealthV5DebugScenario.PostWorkout -> DayPhase.PostWorkout
                else -> DayPhase.Morning
            },
            edgeDayMode = when (scenario) {
                HealthV5DebugScenario.EdgeRest -> EdgeDayMode.RestDay
                HealthV5DebugScenario.EdgeTwoWorkouts -> EdgeDayMode.TwoWorkouts
                HealthV5DebugScenario.EdgeMissed -> EdgeDayMode.MissedWorkout
                HealthV5DebugScenario.EdgeTravel -> EdgeDayMode.Travel
                HealthV5DebugScenario.EdgeAlerts3 -> EdgeDayMode.Alerts3
                else -> EdgeDayMode.None
            },
            firstWeek = when (scenario) {
                HealthV5DebugScenario.FirstWeekDay1 -> FirstWeekState(dayNumber = 1, recordedNights = 0)
                HealthV5DebugScenario.FirstWeekDay4 -> FirstWeekState(dayNumber = 4, recordedNights = 3)
                HealthV5DebugScenario.FirstWeekDay7 -> FirstWeekState(dayNumber = 7, recordedNights = 6)
                HealthV5DebugScenario.FirstWeekDay7Ready -> FirstWeekState(dayNumber = 7, recordedNights = 7, nightSevenJustArrived = true)
                else -> null
            },
            wakeTimeLabel = wakeLabel,
            wakeMinuteOfDay = wakeMinute,
            bedtimeTimeLabel = bedtime,
            reminderPrompt = ReminderPromptState(
                visible = scenario == HealthV5DebugScenario.FirstMorningReminder,
                enabled = false,
                backupTime = "7:00 AM",
            ),
            staleAlerts = if (scenario == HealthV5DebugScenario.EdgeAlerts3) {
                listOf(
                    StaleSourceAlert(
                        id = "stale-fitbit",
                        title = "Fitbit Air hasn’t synced in 18h",
                        detail = "Open Health Connect or Fitbit to refresh overnight readings.",
                    ),
                )
            } else {
                emptyList()
            },
            secondWorkout = if (scenario == HealthV5DebugScenario.EdgeTwoWorkouts) {
                SecondWorkoutInfo(
                    timeLabel = "5:30 PM",
                    title = "Evening Tempo Run",
                    durationMinutes = 30,
                    distanceKm = 5.2,
                )
            } else {
                null
            },
            travelNotice = if (scenario == HealthV5DebugScenario.EdgeTravel) {
                TravelNotice(offsetLabel = "+7h", city = "London", offsetHours = 7)
            } else {
                null
            },
            tomorrowPreview = defaultTomorrow,
            showPostWorkoutSummary = scenario == HealthV5DebugScenario.PostWorkout,
            feedMeta = feedMeta,
            vaultConnected = scenario != HealthV5DebugScenario.Offline,
            lastSyncedLabel = if (scenario == HealthV5DebugScenario.Offline) "3h ago" else "2m ago",
        )
    }

    suspend fun uiState(
        scenario: HealthV5DebugScenario,
        date: LocalDate = defaultDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
    ): HealthV5UiState {
        if (scenario == HealthV5DebugScenario.Empty) {
            return previewUiState(scenario, date, sleepGoalMinutes)
        }
        val base = previewUiState(scenario, date, sleepGoalMinutes)
        val trends = when (scenario) {
            HealthV5DebugScenario.FirstWeekDay1 -> emptyList()
            HealthV5DebugScenario.FirstWeekDay4 -> syntheticVault.trends90(date).mapIndexed { i, p -> if (i < 87) p.copy(day = null) else p }
            HealthV5DebugScenario.FirstWeekDay7 -> syntheticVault.trends90(date).mapIndexed { i, p -> if (i < 84) p.copy(day = null) else p }
            HealthV5DebugScenario.Building -> syntheticVault.trends90(date).mapIndexed { i, p -> if (i < 85) p.copy(day = null) else p }
            else -> syntheticVault.trends90(date)
        }
        val conflicts = if (scenario == HealthV5DebugScenario.Conflict || scenario == HealthV5DebugScenario.EdgeAlerts3) {
            val inbox = interceptedConflictInbox()
            inbox.refresh()
            inbox.conflicts.value
        } else {
            emptyList()
        }
        return base.copy(
            // The scenario owns today's score. Synthetic history supplies prior days.
            trendPoints = trends.map { point ->
                if (point.date != date) point
                else point.copy(day = point.day?.copy(readiness = base.core.metrics?.readiness))
            },
            vaultConflicts = conflicts,
        )
    }

    private fun buildCoreState(scenario: HealthV5DebugScenario, sleepGoalMinutes: Int): HealthViewState {
        val raw = when (scenario) {
            HealthV5DebugScenario.Low -> HealthFixture.Low.state()
            HealthV5DebugScenario.Triage -> HealthFixture.Triage.state()
            HealthV5DebugScenario.Building -> HealthFixture.Building.state()
            HealthV5DebugScenario.Permission -> HealthFixture.Permission.state()
            HealthV5DebugScenario.Offline -> HealthFixture.Offline.state()
            HealthV5DebugScenario.Empty -> HealthFixture.Empty.state()
            HealthV5DebugScenario.Conflict -> HealthFixture.Conflict.state()
            HealthV5DebugScenario.EdgeAlerts3 -> {
                // 1 duplicate + 1 conflict (via inbox) + 1 stale source alert = 3 open alerts
                val triage = HealthFixture.Triage.state()
                val firstDup = triage.route.workouts.first { it.needsReview }
                val normalWorkouts = HealthFixture.Normal.state().route.workouts
                HealthFixture.Normal.state().copy(route = WorkoutRoute(normalWorkouts + firstDup))
            }
            HealthV5DebugScenario.FirstWeekDay1 -> {
                val base = HealthFixture.Building.state()
                val day = base.day!!.copy(
                    sleep = emptyList(),
                    hrvMs = emptyMap(),
                    restingBpm = null,
                    history = emptyList(),
                    components = VaultReadinessComponents(),
                )
                base.copy(day = day)
            }
            HealthV5DebugScenario.FirstWeekDay4 -> {
                val base = HealthFixture.Building.state()
                val day = base.day!!.copy(
                    sleep = listOf(SleepRecord("night", "Ultra 3", -94, 380, 455, 4, watch = true)),
                    history = base.day!!.history.take(3),
                )
                base.copy(day = day)
            }
            HealthV5DebugScenario.FirstWeekDay7 -> {
                val base = HealthFixture.Building.state()
                val day = base.day!!.copy(
                    sleep = listOf(SleepRecord("night", "Ultra 3", -94, 390, 464, 4, watch = true)),
                    history = base.day!!.history + base.day!!.history.last(),
                )
                base.copy(day = day)
            }
            HealthV5DebugScenario.FirstWeekDay7Ready -> {
                val base = HealthFixture.Normal.state()
                val key = requireNotNull(base.day?.readinessKey)
                val day = base.day!!.copy(
                    sleep = listOf(SleepRecord("night", "Ultra 3", -94, 390, 448, 4, watch = true)),
                    history = base.day!!.history.take(7),
                    components = VaultReadinessComponents(
                        hrvScores = mapOf(key to 66),
                        restingScore = 68,
                        sleepScore = 70,
                        readiness = 68,
                        goalMinutes = sleepGoalMinutes,
                    ),
                )
                base.copy(day = day)
            }
            else -> HealthFixture.Normal.state()
        }
        return if (raw.goalMinutes == sleepGoalMinutes) raw else raw.setGoal(sleepGoalMinutes)
    }

    private fun buildFeedMeta(
        scenario: HealthV5DebugScenario,
        core: HealthViewState,
        date: LocalDate,
    ): HealthV5FeedMeta {
        val day = core.day
        val isLow = scenario == HealthV5DebugScenario.Low
        val isBuildingLike = scenario in setOf(
            HealthV5DebugScenario.Building,
            HealthV5DebugScenario.FirstWeekDay1,
            HealthV5DebugScenario.FirstWeekDay4,
            HealthV5DebugScenario.FirstWeekDay7,
        )
        val isPermission = scenario == HealthV5DebugScenario.Permission
        val baselineDays = when (scenario) {
            HealthV5DebugScenario.FirstWeekDay1 -> 0
            HealthV5DebugScenario.FirstWeekDay4 -> 3
            HealthV5DebugScenario.Building -> 5
            HealthV5DebugScenario.FirstWeekDay7 -> 6
            HealthV5DebugScenario.FirstWeekDay7Ready -> 7
            else -> 28
        }

        val sleepStages = if (isPermission || day?.mainSleep == null) {
            null
        } else {
            HealthV5SleepStagesMeta(
                deepMinutes = if (isLow) 41 else if (isBuildingLike) 81 else 92,
                coreMinutes = if (isLow) 184 else if (isBuildingLike) 248 else 245,
                remMinutes = if (isLow) 54 else if (isBuildingLike) 95 else 102,
                awakeMinutes = if (isLow) 39 else if (isBuildingLike) 26 else 23,
                efficiencyPercent = if (isLow) 81 else if (isBuildingLike) 90 else 92,
                inBedMinutes = if (isLow) 392 else if (isBuildingLike) 500 else 502,
            )
        }

        val sleepSources = if (isPermission) emptyList() else day?.sleep.orEmpty().map { it.source }.distinct()
        val hrvBaselines = if (isPermission) {
            emptyMap()
        } else {
            day?.hrvMs.orEmpty().entries.associate { (key, valueMs) ->
                val label = when (key.deviceId) {
                    "watch" -> "Ultra 3"
                    "tracker" -> "Fitbit Air"
                    else -> key.deviceId
                }
                key to HealthV5HrvBaselineMeta(
                    key = key,
                    sourceLabel = label,
                    latestValueMs = valueMs,
                    baselineMedianMs = day?.hrvMedian(key),
                    baselineDays = baselineDays,
                )
            }
        }
        val rhrMeta = day?.restingBpm?.let { bpm ->
            HealthV5RhrMeta(
                latestBpm = bpm,
                baselineMedianBpm = if (isBuildingLike) null else 53.0,
                baselineDays = baselineDays,
                sourceLabel = "Ultra 3",
            )
        }
        val workoutMeta = core.route.workouts.associate { workout ->
            val isPush = workout.title.equals("Push A", ignoreCase = true)
            val isStrength = isPush || workout.sourceFor(RecordedField.CompletedSets) != null
            workout.ids to HealthV5WorkoutMeta(
                canonicalId = when {
                    isPush -> "workout-push"
                    workout.title.contains("HIIT", ignoreCase = true) -> "workout-hiit"
                    else -> workout.ids.sorted().joinToString("-")
                },
                recordingIds = workout.ids,
                isStrength = isStrength,
                setsSummary = if (isPush) "9 sets · 14,520 lb" else workout.sourceFor(RecordedField.CompletedSets)?.fields?.get(RecordedField.CompletedSets),
                distanceKm = if (workout.title.contains("HIIT", ignoreCase = true)) 14.8 else null,
                activeEnergyKcal = if (isPush) 312 else if (workout.title.contains("HIIT", ignoreCase = true)) 368 else null,
                avgHrBpm = if (isPush) 124 else if (workout.title.contains("HIIT", ignoreCase = true)) 154 else null,
                maxHrBpm = if (isPush) 156 else if (workout.title.contains("HIIT", ignoreCase = true)) 178 else null,
                richnessSummary = buildRichnessSummary(workout),
                plainSourceReason = when {
                    isPush -> "Has heart rate, energy and pauses; your completed sets stay attached."
                    workout.title.contains("HIIT", ignoreCase = true) -> "Has heart rate, distance and energy from the ride."
                    workout.needsReview -> workout.reason ?: "Overlapping recordings require your review."
                    else -> "Selected from canonical recordings."
                },
            )
        }

        val hasUsualRange = !isBuildingLike && !isPermission && core.metrics?.readiness != null
        return HealthV5FeedMeta(
            date = date,
            sleepStages = sleepStages,
            sleepSources = sleepSources,
            hrvBaselines = hrvBaselines,
            rhrMeta = rhrMeta,
            usualReadinessLow = if (hasUsualRange) 68 else null,
            usualReadinessHigh = if (hasUsualRange) 84 else null,
            usualReadinessMidpoint = if (hasUsualRange) 76 else null,
            strainSevenDayAverage = day?.averageLoad,
            workoutMetaByIds = workoutMeta,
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
            val detail = if (parts.isEmpty()) "recorded signals" else parts.joinToString(", ")
            "${recording.source}: $detail (${recording.richness} pts)"
        }
}
