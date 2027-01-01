package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.LocalHealthConnectSnapshot
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.formatMissingPermissionReason
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.round
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class DayPhase {
    Morning,
    PostWorkout,
    Evening,
}

internal enum class EdgeDayMode {
    None,
    RestDay,
    TwoWorkouts,
    MissedWorkout,
    Travel,
    Alerts3,
}

internal enum class TrendWindow(val label: String, val days: Int) {
    Days7("7D", 7),
    Days30("30D", 30),
    Days90("90D", 90),
}

internal enum class WhyTopic(val title: String) {
    Readiness("Readiness"),
    Sleep("Sleep"),
    Strain("Daily activity load"),
    Hrv("Heartbeat spacing"),
    Rhr("Resting heart rate"),
}

internal enum class TrendMetricKey(val title: String, val unit: String) {
    Readiness("Readiness", "pts"),
    Sleep("Sleep", "h"),
    Strain("Daily activity load", "load"),
    HrvSdnn("Heartbeat spacing · SDNN", "ms"),
    HrvRmssd("Heartbeat spacing · RMSSD", "ms"),
    RestingHr("Resting heart rate", "bpm"),
}

internal data class SecondWorkoutInfo(
    val timeLabel: String,
    val title: String,
    val durationMinutes: Int,
    val distanceKm: Double?,
)

internal data class TravelNotice(
    val offsetLabel: String,
    val city: String,
    val offsetHours: Int = parseOffsetHours(offsetLabel),
) {
    fun bedtimeLabel(wakeMinuteOfDay: Int?, sleepGoalMinutes: Int): String? =
        HealthV5Copy.computeBedtimeLabel(wakeMinuteOfDay, sleepGoalMinutes, offsetHours)
}

internal data class StaleSourceAlert(
    val id: String,
    val title: String,
    val detail: String,
)

internal data class FirstWeekState(
    val dayNumber: Int,
    val recordedNights: Int,
    val nightSevenJustArrived: Boolean = false,
) {
    val nightsRemaining: Int get() = (7 - recordedNights).coerceAtLeast(0)
    val subtitle: String
        get() = if (nightSevenJustArrived && recordedNights >= 7) {
            HealthV5Copy.FIRST_WEEK_BASELINE_READY
        } else {
            HealthV5Copy.baselineCountdown(recordedNights)
        }
    val progressText: String get() = HealthV5Copy.nightsProgressLabel(recordedNights)
}

internal data class ReminderPromptState(
    val visible: Boolean = false,
    val enabled: Boolean = false,
    val backupTime: String = "7:00 AM",
)

internal data class TomorrowPreview(
    val dayLabel: String,
    val title: String,
    val durationMinutes: Int? = null,
    val totalSets: Int? = null,
    val openingSummary: String = "",
) {
    val statsLabel: String
        get() = listOfNotNull(
            durationMinutes?.let { "$it min" },
            totalSets?.let { "$it sets" },
        ).joinToString(" · ").ifEmpty { "—" }
}

internal data class HealthV5SleepStagesMeta(
    val deepMinutes: Int,
    val coreMinutes: Int,
    val remMinutes: Int,
    val awakeMinutes: Int,
    val efficiencyPercent: Int?,
    val inBedMinutes: Int?,
)

internal data class HealthV5HrvBaselineMeta(
    val key: HrvKey,
    val sourceLabel: String,
    val latestValueMs: Int?,
    val baselineMedianMs: Double?,
    val baselineDays: Int,
    val unavailableReason: String? = null,
)

internal data class HealthV5RhrMeta(
    val latestBpm: Int?,
    val baselineMedianBpm: Double?,
    val baselineDays: Int,
    val sourceLabel: String?,
    val unavailableReason: String? = null,
)

internal data class HealthV5WorkoutMeta(
    val canonicalId: String,
    val recordingIds: Set<String>,
    val isStrength: Boolean,
    val setsSummary: String?,
    val distanceKm: Double?,
    val activeEnergyKcal: Int?,
    val avgHrBpm: Int?,
    val maxHrBpm: Int?,
    val richnessSummary: String,
    val plainSourceReason: String,
)

internal data class HealthV5FeedMeta(
    val date: LocalDate,
    val sleepStages: HealthV5SleepStagesMeta? = null,
    val sleepSources: List<String> = emptyList(),
    val hrvBaselines: Map<HrvKey, HealthV5HrvBaselineMeta> = emptyMap(),
    val hrvUnavailableReason: String? = null,
    val rhrMeta: HealthV5RhrMeta? = null,
    val rhrUnavailableReason: String? = null,
    val usualReadinessLow: Int? = null,
    val usualReadinessHigh: Int? = null,
    val usualReadinessMidpoint: Int? = null,
    val strainSevenDayAverage: Double? = null,
    val workoutMetaByIds: Map<Set<String>, HealthV5WorkoutMeta> = emptyMap(),
)

internal data class HealthV5TrendSeries(
    val metric: TrendMetricKey,
    val window: TrendWindow,
    val points: List<ChartPoint>,
    val iqrLow: Double?,
    val iqrHigh: Double?,
    val median: Double?,
    val latestValue: Double?,
    val unit: String,
    val sourceLabel: String?,
    val directionalReadout: String,
    val baselineDaysCount: Int? = null,
    val baselineDaysNeeded: Int? = null,
    val disclaimer: String = HealthV5Copy.TREND_DISCLAIMER,
) {
    val hasData: Boolean get() = points.any { it.value != null }
    val hasBaseline: Boolean get() = median != null
}

internal data class ResolvedReading<T>(
    val value: T,
    val date: LocalDate,
    val isFallback: Boolean,
)

internal data class HealthV5WhyRow(
    val label: String,
    val value: String,
    val detail: String,
)

internal data class HealthV5WhyBreakdown(
    val topic: WhyTopic,
    val title: String,
    val subtitle: String,
    val rows: List<HealthV5WhyRow>,
    val footer: String = HealthV5Copy.TRAINING_DISCLAIMER,
)

/**
 * Health v5 view-model state composing #26's persisted [HealthViewState] as single source of truth.
 * Zero hardcoded baselines, fabricated device names, or fixture data live in `src/main/`.
 */
internal data class HealthV5UiState(
    val core: HealthViewState = HealthViewState(),
    val scoreDate: LocalDate = LocalDate.now(),
    val dayPhase: DayPhase = DayPhase.Morning,
    val edgeDayMode: EdgeDayMode = EdgeDayMode.None,
    val firstWeek: FirstWeekState? = null,
    val wakeTimeLabel: String? = null,
    val wakeMinuteOfDay: Int? = null,
    val bedtimeTimeLabel: String? = null,
    val workoutExpanded: Boolean = false,
    val reminderPrompt: ReminderPromptState = ReminderPromptState(),
    val alertsExpanded: Boolean = false,
    val staleAlerts: List<StaleSourceAlert> = emptyList(),
    val secondWorkout: SecondWorkoutInfo? = null,
    val missedWorkoutMovedToTomorrow: Boolean = false,
    val travelNotice: TravelNotice? = null,
    val tomorrowPreview: TomorrowPreview? = null,
    val showBedtimeSheet: Boolean = false,
    val showPostWorkoutSummary: Boolean = false,
    val postWorkoutUndoMergeDone: Boolean = false,
    val showTrends: Boolean = false,
    val trendWindow: TrendWindow = TrendWindow.Days90,
    val trendPoints: List<TrendPoint> = emptyList(),
    val trendBaselines: VaultTrendBaselines? = null,
    val trendLoading: Boolean = false,
    val trendError: String? = null,
    val vaultConflicts: List<VaultConflict> = emptyList(),
    val resolvingConflictId: String? = null,
    val conflictError: String? = null,
    val syncError: String? = null,
    val activeWhyTopic: WhyTopic? = null,
    val effortReviewWorkoutIds: Set<String>? = null,
    val selectedHrvKey: HrvKey? = null,
    val feedMeta: HealthV5FeedMeta? = null,
    val sessionLoadError: String? = null,
    val toastMessage: String? = null,
    val vaultConnected: Boolean = false,
    val lastSyncedLabel: String? = null,
    val sleepNights: SleepNights? = null,
    val skinTemperatureSupported: Boolean = true,
    val healthConnectDiagnostics: HealthConnectDiagnostics = HealthConnectDiagnostics(),
) {
    val isVaultUnreachable: Boolean
        get() = core.offline || !trendError.isNullOrBlank() || !syncError.isNullOrBlank()

    fun healthConnectInlineReason(): String? =
        healthConnectDiagnostics.inlineReason?.trim()?.takeIf { it.isNotEmpty() }

    fun healthConnectFailureKind(): HealthConnectFailureKind? =
        healthConnectDiagnostics.failureKind

    fun healthConnectDetailReason(metric: Metric): String? {
        val diagnostics = healthConnectDiagnostics
        val kind = diagnostics.failureKind ?: return null
        val inlineReason = healthConnectInlineReason()
        return when (kind) {
            HealthConnectFailureKind.NotInstalled,
            HealthConnectFailureKind.UpdateRequired,
            HealthConnectFailureKind.ReadError,
            HealthConnectFailureKind.HistoryPermissionMissing,
            -> inlineReason

            HealthConnectFailureKind.PermissionMissing -> {
                val missingLabels = diagnostics.missingPermissionLabels
                val granted = diagnostics.grantedPermissions
                val requested = diagnostics.requestedPermissions

                fun isPermissionGranted(rawPermission: String, label: String): Boolean =
                    rawPermission in granted &&
                        missingLabels.none { it.equals(label, ignoreCase = true) }

                fun isPermissionMissing(rawPermission: String, label: String, keyword: String? = null): Boolean {
                    if (isPermissionGranted(rawPermission, label)) return false
                    if (missingLabels.any {
                            it.equals(label, ignoreCase = true) ||
                                (keyword != null && it.contains(keyword, ignoreCase = true))
                        }
                    ) {
                        return true
                    }
                    return rawPermission in requested && rawPermission !in granted
                }

                when (metric) {
                    Metric.Sleep -> when {
                        isPermissionGranted(HC_READ_SLEEP, HC_LABEL_SLEEP) -> null
                        isPermissionMissing(HC_READ_SLEEP, HC_LABEL_SLEEP) ->
                            formatMissingPermissionReason(listOf(HC_LABEL_SLEEP))
                        missingLabels.isEmpty() -> inlineReason
                        else -> null
                    }

                    Metric.Hrv -> when {
                        isPermissionGranted(HC_READ_HRV, HC_LABEL_HRV) -> null
                        isPermissionMissing(HC_READ_HRV, HC_LABEL_HRV, keyword = "HRV") ->
                            formatMissingPermissionReason(listOf(HC_LABEL_HRV))
                        missingLabels.isEmpty() -> inlineReason
                        else -> null
                    }

                    Metric.RestingHr -> when {
                        // Never blank or report RHR as missing if RHR itself is granted
                        // or omitted from a non-empty missing permission list.
                        isPermissionGranted(HC_READ_RHR, HC_LABEL_RHR) -> null
                        isPermissionMissing(HC_READ_RHR, HC_LABEL_RHR) ->
                            formatMissingPermissionReason(listOf(HC_LABEL_RHR))
                        missingLabels.isEmpty() -> inlineReason
                        else -> null
                    }

                    Metric.Readiness -> {
                        val missingForReadiness = buildList {
                            if (isPermissionMissing(HC_READ_SLEEP, HC_LABEL_SLEEP)) add(HC_LABEL_SLEEP)
                            if (isPermissionMissing(HC_READ_HRV, HC_LABEL_HRV, keyword = "HRV")) add(HC_LABEL_HRV)
                            if (isPermissionMissing(HC_READ_RHR, HC_LABEL_RHR)) add(HC_LABEL_RHR)
                        }
                        when {
                            missingForReadiness.isNotEmpty() -> formatMissingPermissionReason(missingForReadiness)
                            missingLabels.isEmpty() -> inlineReason
                            else -> null
                        }
                    }

                    Metric.Strain -> {
                        val missingForStrain = buildList {
                            if (isPermissionMissing(HC_READ_EXERCISE, HC_LABEL_WORKOUTS)) add(HC_LABEL_WORKOUTS)
                            if (isPermissionMissing(HC_READ_STEPS, HC_LABEL_STEPS)) add(HC_LABEL_STEPS)
                        }
                        when {
                            missingForStrain.isNotEmpty() -> formatMissingPermissionReason(missingForStrain)
                            missingLabels.isEmpty() -> inlineReason
                            else -> null
                        }
                    }

                    Metric.Activity -> {
                        val missingForActivity = buildList {
                            if (isPermissionMissing(HC_READ_STEPS, HC_LABEL_STEPS)) add(HC_LABEL_STEPS)
                            if (isPermissionMissing(HC_READ_DISTANCE, HC_LABEL_DISTANCE)) add(HC_LABEL_DISTANCE)
                            if (isPermissionMissing(HC_READ_ACTIVE_CALORIES, HC_LABEL_ACTIVE_CALORIES)) {
                                add(HC_LABEL_ACTIVE_CALORIES)
                            }
                        }
                        when {
                            missingForActivity.isNotEmpty() -> formatMissingPermissionReason(missingForActivity)
                            missingLabels.isEmpty() -> inlineReason
                            else -> null
                        }
                    }
                }
            }
        }
    }

    val readinessScore: Int? get() = core.metrics?.readiness
    val readinessText: String get() = core.readinessText
    val readinessMissingReason: String?
        get() = if (readinessScore == null) emptyReadinessReason() else null

    val effectiveBaselineNights: Int
        get() = firstWeek?.recordedNights ?: core.day?.baselineNights ?: 0

    val readinessBand: ReadinessBand
        get() = HealthV5Copy.readinessBand(
            score = readinessScore,
            baselineNights = effectiveBaselineNights,
            hasDayData = (core.day != null && !core.missingPermission) || firstWeek != null,
        )

    val isScheduledDayOff: Boolean get() = edgeDayMode == EdgeDayMode.RestDay

    val wakeHeadline: String
        get() = HealthV5Copy.wakeVerdictHeadline(
            readinessScore = readinessScore,
            isScheduledDayOff = isScheduledDayOff,
        )

    val whyReadinessLabel: String
        get() = HealthV5Copy.whyTriggerLabel(hasScore = readinessScore != null)

    val resolvedBedtimeLabel: String?
        get() = when {
            core.missingPermission -> null
            bedtimeTimeLabel != null -> bedtimeTimeLabel
            travelNotice != null -> travelNotice.bedtimeLabel(wakeMinuteOfDay, core.goalMinutes)
            else -> HealthV5Copy.computeBedtimeLabel(wakeMinuteOfDay, core.goalMinutes)
        }

    val bedtimeSurfaceSubtitle: String
        get() = HealthV5Copy.bedtimeSurfaceSubtitle(
            missingPermission = core.missingPermission,
            hasWakeTime = wakeTimeLabel != null || resolvedBedtimeLabel != null,
            isTraveling = travelNotice != null || edgeDayMode == EdgeDayMode.Travel,
        )

    /**
     * Derives travel wake rationale strictly from real overnight readings or missing reasons
     * plus the active [travelNotice] — zero fabricated copy or hardcoded numbers.
     */
    fun travelWakeReason(): String {
        val travelPrefix = travelNotice?.let { notice ->
            "Adjusted to local clock (${notice.offsetLabel} · ${notice.city})."
        }
        val score = readinessScore
        val day = core.day
        val driverDetail = when {
            score == null -> readinessMissingReason ?: "No overnight readings yet"
            day == null -> "Based on available overnight readings"
            else -> {
                val parts = buildList {
                    if (!core.missingPermission) {
                        day.mainSleep?.asleepMinutes?.let { add("${formatDurationMinutes(it)} sleep") }
                        effectiveHrvKey()?.let { key ->
                            day.hrvMs[key]?.let { add("HRV $it ms") }
                        }
                    }
                    day.restingBpm?.let { add("RHR $it bpm") }
                }
                if (parts.isEmpty()) "Based on available overnight readings"
                else parts.joinToString(" · ")
            }
        }
        return listOfNotNull(travelPrefix, driverDetail).joinToString(" ")
    }

    val hasAnyConflict: Boolean get() = vaultConflicts.isNotEmpty() || core.conflicts.isNotEmpty()

    val totalOpenAlerts: Int
        get() = vaultConflicts.size + core.conflicts.size + core.unresolved + staleAlerts.size

    val shouldCollapseAlerts: Boolean get() = totalOpenAlerts >= 3

    val badgeText: String?
        get() = when {
            hasAnyConflict -> "!"
            totalOpenAlerts > 0 -> totalOpenAlerts.toString()
            else -> null
        }

    val canGoBack: Boolean get() = showTrends || core.canGoBack
    val canUndo: Boolean get() = core.previous != null
    val sleepGoalHoursLabel: String get() = formatGoalHours(core.goalMinutes)

    val hrvKeys: List<HrvKey>
        get() {
            val fromDay = if (core.missingPermission) emptySet() else core.day?.hrvMs?.keys.orEmpty()
            val fromMeta = if (core.missingPermission) emptySet() else feedMeta?.hrvBaselines?.keys.orEmpty()
            val fromTrends = trendPoints.flatMap { it.day?.hrv?.keys.orEmpty() }.toSet()
            val fromTrendBaselines = trendBaselines?.hrv?.keys.orEmpty()
            val fromHistory = if (core.missingPermission) emptySet() else core.day?.history.orEmpty().flatMap { it.hrvMs.keys }.toSet()
            return (fromDay + fromMeta + fromTrends + fromTrendBaselines + fromHistory).sortedWith(
                compareBy<HrvKey> { it.method.ordinal }.thenBy { it.deviceId },
            )
        }

    val activeHrvKey: HrvKey?
        get() = selectedHrvKey?.takeIf { it in hrvKeys }
            ?: core.day?.readinessKey?.takeIf { it in hrvKeys }
            ?: hrvKeys.firstOrNull()

    fun availableHrvKeys(): List<HrvKey> {
        val fromDay = core.day?.hrvMs?.keys.orEmpty()
        val fromTrends = trendPoints.flatMap { it.day?.hrv?.keys.orEmpty() }
        val fromTrendBaselines = trendBaselines?.hrv?.keys.orEmpty()
        val fromHistory = core.day?.history.orEmpty().flatMap { it.hrvMs.keys }
        return (fromDay + fromTrends + fromTrendBaselines + fromHistory)
            .distinct()
            .sortedWith(compareBy<HrvKey> { it.method.ordinal }.thenBy { it.deviceId })
    }

    /**
     * Picks the single primary HRV device for [method] by **most recently used** calendar day
     * with a valid (`> 0`) reading, with deterministic tie-break by ascending `deviceId`.
     * Matches iOS `VaultTrendsRepository.selectPrimaryHRVDevice` so trends never merge devices
     * or pick an obsolete device purely because its ID sorts first alphabetically.
     */
    fun selectPrimaryHrvKey(method: HrvMethod): HrvKey? {
        val latestDayByDevice = LinkedHashMap<String, LocalDate>()
        for (point in trendPoints) {
            val day = point.day ?: continue
            for ((key, value) in day.hrv) {
                if (key.method != method || key.deviceId.isBlank() || value <= 0) continue
                val existing = latestDayByDevice[key.deviceId]
                if (existing == null || point.date.isAfter(existing)) {
                    latestDayByDevice[key.deviceId] = point.date
                }
            }
        }
        if (!core.missingPermission) {
            core.day?.hrvMs?.forEach { (key, value) ->
                if (key.method == method && key.deviceId.isNotBlank() && value > 0) {
                    val existing = latestDayByDevice[key.deviceId]
                    if (existing == null || scoreDate.isAfter(existing)) {
                        latestDayByDevice[key.deviceId] = scoreDate
                    }
                }
            }
        }
        val bestDeviceId = latestDayByDevice.entries.minWithOrNull(
            compareByDescending<Map.Entry<String, LocalDate>> { it.value }
                .thenBy { it.key },
        )?.key
        if (bestDeviceId != null) {
            return HrvKey(deviceId = bestDeviceId, method = method)
        }
        return hrvKeys.firstOrNull { it.method == method }
    }

    fun effectiveHrvKey(): HrvKey? {
        if (selectedHrvKey != null) return selectedHrvKey
        val keys = availableHrvKeys()
        val withReadings = keys.mapNotNull { key ->
            latestHrvReading(key)?.let { reading -> key to reading.date }
        }
        val newestDate = withReadings.maxOfOrNull { it.second }
        if (newestDate != null) {
            val newestKeys = withReadings.filter { it.second == newestDate }.map { it.first }
            val preferred = core.day?.readinessKey?.takeIf { it in newestKeys }
            return preferred ?: newestKeys.first()
        }
        return activeHrvKey ?: keys.firstOrNull()
    }

    fun emptyReadinessReason(): String {
        healthConnectDetailReason(Metric.Readiness)?.let { return it }
        if (core.missingPermission) return HealthV5Copy.VITALS_PERMISSION_REQUIRED
        if (firstWeek != null && effectiveBaselineNights < 7) return firstWeek.subtitle
        val day = core.day
        if (day != null) {
            if (day.components.missingReasons.isNotEmpty()) {
                return requireNotNull(day.readinessReason)
            }
            val dayIsBlank = day.sleep.isEmpty() &&
                day.hrvMs.isEmpty() &&
                day.restingBpm == null &&
                day.history.isEmpty()
            if (dayIsBlank) {
                if (isVaultUnreachable) return HealthV5Copy.VAULT_UNREACHABLE
                if (!vaultConnected && trendPoints.isEmpty()) return HealthV5Copy.VITALS_NOT_LINKED
                trendBaselines?.readiness?.takeIf { !it.isReady }?.let {
                    return HealthV5Copy.baselineCountdown(it.effectiveDaysCount)
                }
                return HealthV5Copy.baselineCountdown(effectiveBaselineNights)
            }
            if (day.mainSleep != null &&
                (day.hrvMs[day.readinessKey] ?: 0) > 0 &&
                (day.restingBpm ?: 0) > 0 &&
                day.baselineNights < 7
            ) {
                return HealthV5Copy.baselineCountdown(day.baselineNights)
            }
            day.readinessReason?.let { return it }
            if (core.goalMinutes != day.components.goalMinutes) return "Waiting for updated sleep goal"
        }
        if (isVaultUnreachable) return HealthV5Copy.VAULT_UNREACHABLE
        if (!vaultConnected && day == null && trendPoints.isEmpty()) return HealthV5Copy.VITALS_NOT_LINKED
        val effectiveNights = maxOf(
            effectiveBaselineNights,
            trendBaselines?.readiness?.effectiveDaysCount ?: 0,
        )
        if (effectiveNights < 7) return HealthV5Copy.baselineCountdown(effectiveNights)
        return HealthV5Copy.FIRST_WEEK_MISSED_NIGHT
    }

    fun emptySleepReason(): String {
        healthConnectDetailReason(Metric.Sleep)?.let { return it }
        if (core.missingPermission) return HealthV5Copy.VITALS_PERMISSION_REQUIRED
        if (isVaultUnreachable && core.day?.mainSleep == null) return HealthV5Copy.VAULT_UNREACHABLE
        if (!vaultConnected && core.day == null && trendPoints.isEmpty()) return HealthV5Copy.VITALS_NOT_LINKED
        if (firstWeek != null && effectiveBaselineNights == 0) return HealthV5Copy.FIRST_WEEK_WAITING_FIRST_NIGHT
        return HealthV5Copy.FIRST_WEEK_MISSED_NIGHT
    }

    fun emptyHrvReason(key: HrvKey? = effectiveHrvKey()): String {
        healthConnectDetailReason(Metric.Hrv)?.let { return it }
        if (core.missingPermission) return HealthV5Copy.VITALS_PERMISSION_REQUIRED
        val storedReason = key?.let {
            feedMeta?.hrvBaselines?.get(it)?.unavailableReason?.trim()?.takeIf(String::isNotEmpty)
        } ?: feedMeta?.hrvUnavailableReason?.trim()?.takeIf(String::isNotEmpty)
        if (storedReason != null) return storedReason
        if (isVaultUnreachable) return HealthV5Copy.VAULT_UNREACHABLE
        if (!vaultConnected && core.day == null && trendPoints.isEmpty()) return HealthV5Copy.VITALS_NOT_LINKED
        if (firstWeek != null && effectiveBaselineNights < 7) return HealthV5Copy.VITALS_COLLECTING_BASELINE
        return HealthV5Copy.VITALS_NO_READINGS_YET
    }

    fun emptyRhrReason(): String {
        healthConnectDetailReason(Metric.RestingHr)?.let { return it }
        if (core.missingPermission) return HealthV5Copy.VITALS_PERMISSION_REQUIRED
        val storedReason = feedMeta?.rhrMeta?.unavailableReason?.trim()?.takeIf(String::isNotEmpty)
            ?: feedMeta?.rhrUnavailableReason?.trim()?.takeIf(String::isNotEmpty)
        if (storedReason != null) return storedReason
        if (isVaultUnreachable) return HealthV5Copy.VAULT_UNREACHABLE
        if (!vaultConnected && core.day == null && trendPoints.isEmpty()) return HealthV5Copy.VITALS_NOT_LINKED
        if (firstWeek != null && effectiveBaselineNights < 7) return HealthV5Copy.VITALS_COLLECTING_BASELINE
        return HealthV5Copy.VITALS_NO_READINGS_YET
    }

    fun trendBaselineMedianForHrv(key: HrvKey?): Double? =
        key?.let { trendBaselines?.hrvBaselineFor(it)?.effectiveMedian }

    fun trendBaselineMedianForRhr(): Double? =
        trendBaselines?.restingBpm?.effectiveMedian

    fun trendDayFor(date: LocalDate): VaultTrendDay? =
        trendPoints.firstOrNull { it.date == date }?.day

    fun latestReadinessReading(): ResolvedReading<Int>? {
        if (core.missingPermission) return null
        readinessScore?.let { score ->
            return ResolvedReading(value = score, date = scoreDate, isFallback = false)
        }
        val fallback = trendPoints
            .filter { !it.date.isAfter(scoreDate) && it.day?.readiness in 0..100 }
            .maxByOrNull { it.date }
        return fallback?.let { point ->
            ResolvedReading(
                value = requireNotNull(point.day?.readiness),
                date = point.date,
                isFallback = point.date.isBefore(scoreDate),
            )
        }
    }

    fun latestSleepReading(): ResolvedReading<Int>? {
        sleepNights?.let { book ->
            return book.latest?.let { ResolvedReading(it.minutes, it.date, it.date < scoreDate) }
        }
        if (core.missingPermission) return null
        core.day?.mainSleep?.asleepMinutes?.takeIf { it > 0 }?.let { minutes ->
            return ResolvedReading(value = minutes, date = scoreDate, isFallback = false)
        }
        val fromTrends = trendPoints
            .filter { !it.date.isAfter(scoreDate) && (it.day?.sleepMinutes ?: 0) > 0 }
            .maxByOrNull { it.date }
            ?.let { point ->
                ResolvedReading(
                    value = requireNotNull(point.day?.sleepMinutes),
                    date = point.date,
                    isFallback = point.date.isBefore(scoreDate),
                )
            }
        val history = core.day?.history.orEmpty()
        var fromHistory: ResolvedReading<Int>? = null
        for (idx in history.lastIndex downTo 0) {
            val minutes = history[idx].sleepMinutes?.takeIf { it > 0 } ?: continue
            fromHistory = ResolvedReading(
                value = minutes,
                date = scoreDate.minusDays((history.size - idx).toLong()),
                isFallback = true,
            )
            break
        }
        return pickNewerReading(fromTrends, fromHistory)
    }

    fun latestHrvReading(key: HrvKey? = effectiveHrvKey()): ResolvedReading<Int>? {
        if (core.missingPermission || key == null) return null
        core.day?.hrvMs?.get(key)?.takeIf { it > 0 }?.let { ms ->
            return ResolvedReading(value = ms, date = scoreDate, isFallback = false)
        }
        val fromTrends = trendPoints
            .filter { !it.date.isAfter(scoreDate) && (it.day?.hrv?.get(key) ?: 0) > 0 }
            .maxByOrNull { it.date }
            ?.let { point ->
                ResolvedReading(
                    value = requireNotNull(point.day?.hrv?.get(key)),
                    date = point.date,
                    isFallback = point.date.isBefore(scoreDate),
                )
            }
        val history = core.day?.history.orEmpty()
        var fromHistory: ResolvedReading<Int>? = null
        for (idx in history.lastIndex downTo 0) {
            val ms = history[idx].hrvMs[key]?.takeIf { it > 0 } ?: continue
            fromHistory = ResolvedReading(
                value = ms,
                date = scoreDate.minusDays((history.size - idx).toLong()),
                isFallback = true,
            )
            break
        }
        return pickNewerReading(fromTrends, fromHistory)
    }

    fun latestRhrReading(): ResolvedReading<Int>? {
        core.day?.restingBpm?.takeIf { it > 0 }?.let { bpm ->
            return ResolvedReading(value = bpm, date = scoreDate, isFallback = false)
        }
        val fromTrends = trendPoints
            .filter { !it.date.isAfter(scoreDate) && (it.day?.restingBpm ?: 0) > 0 }
            .maxByOrNull { it.date }
            ?.let { point ->
                ResolvedReading(
                    value = requireNotNull(point.day?.restingBpm),
                    date = point.date,
                    isFallback = point.date.isBefore(scoreDate),
                )
            }
        val history = core.day?.history.orEmpty()
        var fromHistory: ResolvedReading<Int>? = null
        for (idx in history.lastIndex downTo 0) {
            val bpm = history[idx].restingBpm?.takeIf { it > 0 } ?: continue
            fromHistory = ResolvedReading(
                value = bpm,
                date = scoreDate.minusDays((history.size - idx).toLong()),
                isFallback = true,
            )
            break
        }
        return pickNewerReading(fromTrends, fromHistory)
    }

    private fun pickNewerReading(
        fromTrends: ResolvedReading<Int>?,
        fromHistory: ResolvedReading<Int>?,
    ): ResolvedReading<Int>? = when {
        fromTrends == null -> fromHistory
        fromHistory == null -> fromTrends
        fromHistory.date.isAfter(fromTrends.date) -> fromHistory
        else -> fromTrends
    }

    val canonicalWorkouts: List<UnifiedWorkout>
        get() = core.route.workouts.filter { !it.needsReview }

    val reviewWorkouts: List<UnifiedWorkout>
        get() = core.route.workouts.filter { it.needsReview }

    val strengthStrainLoad: Double
        get() = roundOneDecimal(
            canonicalWorkouts.filter(::isStrengthWorkout).sumOf { it.load ?: 0.0 },
        )

    val cardioStrainLoad: Double
        get() = roundOneDecimal(
            canonicalWorkouts.filterNot(::isStrengthWorkout).sumOf { it.load ?: 0.0 },
        )

    val stepsStrainLoad: Double
        get() = core.day?.steps?.let { roundOneDecimal(it / 1000.0) } ?: 0.0

    val effortReviewWorkout: UnifiedWorkout?
        get() = effortReviewWorkoutIds?.let { ids -> core.route.workouts.find { it.ids == ids } }

    val mainSleepEntry: SleepEntry?
        get() = if (core.missingPermission) null
        else core.day?.sleepTimeline?.maxByOrNull { it.primary.asleepMinutes }

    val sleepPrimarySelectionNote: String?
        get() = HealthV5Copy.sleepPrimarySelectionNote(mainSleepEntry)

    fun sleepSourceLabel(): String? =
        if (sleepNights != null) sleepNights.latest?.source
        else if (core.missingPermission) null
        else core.day?.mainSleep?.source?.takeIf { it.isNotBlank() }
            ?: feedMeta?.sleepSources?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun rhrSourceLabel(): String? =
        if (core.day?.restingBpm == null) null
        else feedMeta?.rhrMeta?.sourceLabel?.takeIf { it.isNotBlank() }

    fun sourceLabelFor(key: HrvKey): String =
        feedMeta?.hrvBaselines?.get(key)?.sourceLabel?.takeIf { it.isNotBlank() }
            ?: trendPoints.asReversed().firstNotNullOfOrNull {
                it.day?.hrvSourceLabels?.get(key)?.takeIf(String::isNotBlank)
            }
            ?: trendBaselines?.hrv?.get(key)?.sourceLabel?.takeIf { it.isNotBlank() }
            ?: key.deviceId

    fun hrvSourceLabel(key: HrvKey? = effectiveHrvKey()): String? =
        if (core.missingPermission || key == null) null
        else sourceLabelFor(key).takeIf { it.isNotBlank() }

    fun workoutMetaFor(workout: UnifiedWorkout): HealthV5WorkoutMeta? =
        feedMeta?.workoutMetaByIds?.get(workout.ids)

    fun isStrengthWorkout(workout: UnifiedWorkout): Boolean {
        workoutMetaFor(workout)?.let { return it.isStrength }
        return workout.sourceFor(RecordedField.CompletedSets) != null
    }

    /**
     * Returns `true` only when real data exists for [topic] so screens hide `"Why?"` on empty states.
     */
    fun canExplain(topic: WhyTopic): Boolean = when (topic) {
        WhyTopic.Readiness -> latestReadinessReading() != null
        WhyTopic.Sleep -> latestSleepReading() != null
        WhyTopic.Strain -> core.metrics?.strain != null
        WhyTopic.Hrv -> latestHrvReading() != null
        WhyTopic.Rhr -> latestRhrReading() != null
    }

    val hasAnyTrendData: Boolean
        get() = TrendMetricKey.entries.any { metric ->
            trendChartSeries(metric, trendWindow).hasData
        }

    fun trendsSubtitle(): String = when {
        !vaultConnected && !isVaultUnreachable && trendPoints.isEmpty() ->
            HealthV5Copy.TRENDS_SUBTITLE_UNPAIRED
        isVaultUnreachable ->
            if (hasAnyTrendData) HealthV5Copy.TRENDS_SUBTITLE_OFFLINE_SAVED else HealthV5Copy.TRENDS_SUBTITLE_OFFLINE
        trendBaselines?.hasAnyReadyBaseline == true ->
            HealthV5Copy.TRENDS_SUBTITLE_BASELINES_READY
        else ->
            HealthV5Copy.TRENDS_SUBTITLE_BUILDING
    }

    fun emptyTrendsReason(): String = when {
        !trendError.isNullOrBlank() -> trendError
        core.offline -> "${HealthV5Copy.VAULT_UNREACHABLE}. 7D, 30D, and 90D trends will load when your Mac vault is reachable."
        !vaultConnected -> "${HealthV5Copy.VITALS_NOT_LINKED}. Pair your local Vault to load 7D, 30D, and 90D trends — never generated from phone-only workout logs."
        else -> "No health history recorded in your local Vault yet. Missing days stay blank and are never filled with zeros."
    }

    /**
     * Slices the last [window].days from Vault-backed [trendPoints], preserving every `null`
     * calendar gap as `ChartPoint(label, null)`.
     *
     * Baselines come strictly from the Vault's 28-day median (`[through - 28, through - 1]`,
     * excluding today, minimum 7 prior days, per HRV `(device_id, method)`). Never computes a
     * local window median or IQR band from `points` or includes today's reading as "usual".
     */
    fun trendChartSeries(
        metric: TrendMetricKey,
        window: TrendWindow,
        hrvKeyOverride: HrvKey? = null,
    ): HealthV5TrendSeries {
        val slice = trendPoints.takeLast(window.days)
        val targetHrvKey = when (metric) {
            TrendMetricKey.HrvSdnn -> hrvKeyOverride?.takeIf { it.method == HrvMethod.SDNN }
                ?: selectPrimaryHrvKey(HrvMethod.SDNN)
            TrendMetricKey.HrvRmssd -> hrvKeyOverride?.takeIf { it.method == HrvMethod.RMSSD }
                ?: selectPrimaryHrvKey(HrvMethod.RMSSD)
            else -> null
        }

        val labelFormatter = when (window) {
            TrendWindow.Days7 -> DateTimeFormatter.ofPattern("EEE", Locale.US)
            TrendWindow.Days30 -> DateTimeFormatter.ofPattern("M/d", Locale.US)
            TrendWindow.Days90 -> DateTimeFormatter.ofPattern("MMM d", Locale.US)
        }

        val points = slice.map { point ->
            val label = point.date.format(labelFormatter)
            val value = extractTrendValue(point.day, metric, targetHrvKey)
            ChartPoint(label = label, value = value)
        }

        val nonNullValues = points.mapNotNull { it.value }
        val latest = nonNullValues.lastOrNull()?.let(::roundOneDecimal)

        val vaultBaseline: VaultMetricBaseline? = trendBaselines?.let { baselines ->
            when (metric) {
                TrendMetricKey.Readiness -> baselines.readiness
                TrendMetricKey.Sleep -> baselines.sleepMinutes
                TrendMetricKey.Strain -> baselines.strain
                TrendMetricKey.RestingHr -> baselines.restingBpm
                TrendMetricKey.HrvSdnn, TrendMetricKey.HrvRmssd ->
                    targetHrvKey?.let { baselines.hrvBaselineFor(it) }
            }
        }

        val median: Double? = vaultBaseline?.effectiveMedian?.let { raw ->
            if (metric == TrendMetricKey.Sleep) raw / 60.0 else raw
        }
        val baselineDaysCount = vaultBaseline?.effectiveDaysCount
        val baselineDaysNeeded = vaultBaseline?.effectiveDaysNeeded

        val sourceLabel = when (metric) {
            TrendMetricKey.HrvSdnn -> targetHrvKey?.let(::sourceLabelFor)
            TrendMetricKey.HrvRmssd -> targetHrvKey?.let(::sourceLabelFor)
            TrendMetricKey.RestingHr -> rhrSourceLabel()
            TrendMetricKey.Sleep -> sleepSourceLabel()
            TrendMetricKey.Readiness -> core.day?.readinessKey?.let(::sourceLabelFor)
            TrendMetricKey.Strain -> if (nonNullValues.isNotEmpty()) "Lifting + Cardio + Steps" else null
        }

        val readout = buildBaselineReadout(
            metric = metric,
            window = window,
            median = median,
            baselineDaysNeeded = baselineDaysNeeded,
            recordedCount = nonNullValues.size,
        )

        return HealthV5TrendSeries(
            metric = metric,
            window = window,
            points = points,
            iqrLow = null,
            iqrHigh = null,
            median = median,
            latestValue = latest,
            unit = metric.unit,
            sourceLabel = sourceLabel,
            directionalReadout = readout,
            baselineDaysCount = baselineDaysCount,
            baselineDaysNeeded = baselineDaysNeeded,
        )
    }

    /**
     * Local transparent breakdown for one-tap `"Why?"` / `"Why no score yet?"` sheets.
     * Uses only real [core] and [feedMeta] values — zero hardcoded baselines or source names.
     */
    fun whyBreakdown(topic: WhyTopic): HealthV5WhyBreakdown = when (topic) {
        WhyTopic.Readiness -> {
            val resolved = latestReadinessReading()
            val dateLabel = resolved?.let { HealthV5Copy.readinessDateLabel(it.date, scoreDate) }
            val fallbackDay = if (resolved != null && readinessScore == null) trendDayFor(resolved.date) else null
            val day = core.day
            val key = day?.readinessKey
                ?: fallbackDay?.hrv?.keys?.minWithOrNull(compareBy<HrvKey> { it.method.ordinal }.thenBy { it.deviceId })
            val hrvMs = when {
                core.missingPermission -> null
                fallbackDay != null -> key?.let { fallbackDay.hrv[it] }
                else -> key?.let { day?.hrvMs?.get(it) }
            }
            val hrvMed = if (core.missingPermission) null else key?.let {
                feedMeta?.hrvBaselines?.get(it)?.baselineMedianMs
                    ?: day?.hrvMedian(it)
                    ?: trendBaselineMedianForHrv(it)
            }
            val rhr = if (fallbackDay != null) fallbackDay.restingBpm else day?.restingBpm
            val rhrMed = feedMeta?.rhrMeta?.baselineMedianBpm ?: trendBaselineMedianForRhr()
            val sleepLabel = when {
                core.missingPermission -> null
                fallbackDay != null -> fallbackDay.sleepMinutes?.takeIf { it > 0 }?.let(::formatDurationMinutes)
                else -> day?.mainSleep?.asleepMinutes?.let(::formatDurationMinutes)
            }
            val hrvSource = hrvSourceLabel(key)
            val rows = listOf(
                HealthV5WhyRow(
                    label = "Overnight heartbeat spacing (40%)",
                    value = hrvMs?.let { "$it ms" } ?: "—",
                    detail = when {
                        core.missingPermission -> "Health Connect permission required"
                        hrvMs == null -> "Missing heartbeat spacing"
                        hrvMed != null -> "Usual ${hrvMed.toInt()} ms" + (hrvSource?.let { " · $it" }.orEmpty())
                        hrvSource != null -> hrvSource
                        else -> "Baseline collecting"
                    },
                ),
                HealthV5WhyRow(
                    label = "Overnight resting heart rate (30%)",
                    value = rhr?.let { "$it bpm" } ?: "—",
                    detail = when {
                        rhr == null -> "Missing resting heart rate"
                        rhrMed != null -> "Usual ${rhrMed.toInt()} bpm" + (rhrSourceLabel()?.let { " · $it" }.orEmpty())
                        rhrSourceLabel() != null -> requireNotNull(rhrSourceLabel())
                        else -> "Overnight resting measurement"
                    },
                ),
                HealthV5WhyRow(
                    label = "Main sleep (30%)",
                    value = sleepLabel ?: "—",
                    detail = when {
                        core.missingPermission -> "Health Connect permission required"
                        sleepLabel == null -> "Missing sleep"
                        else -> "Sleep goal $sleepGoalHoursLabel"
                    },
                ),
                HealthV5WhyRow(
                    label = "Baseline status",
                    value = if (resolved != null) "All 3 readings" else "No score yet",
                    detail = when {
                        resolved != null && resolved.isFallback && dateLabel != null ->
                            HealthV5Copy.latestCompletedReadingNote(dateLabel)
                        resolved != null -> "Requires all 3 overnight readings with at least 7 recorded nights"
                        else -> readinessMissingReason ?: "Requires all 3 overnight readings with at least 7 recorded nights"
                    },
                ),
            )
            val title = if (resolved != null) {
                "Why Readiness is ${resolved.value}"
            } else {
                "Why there is no score yet"
            }
            val subtitle = if (dateLabel != null) {
                "$dateLabel · Local baseline calculation"
            } else {
                "Local baseline calculation"
            }
            HealthV5WhyBreakdown(
                topic = topic,
                title = title,
                subtitle = subtitle,
                rows = rows,
            )
        }

        WhyTopic.Sleep -> {
            val resolved = latestSleepReading()
            val dateLabel = resolved?.let { HealthV5Copy.readingDateLabel(it.date, scoreDate) }
            val isFallback = resolved?.isFallback == true
            val night = sleepNights?.latest
            val main = if (night != null || core.missingPermission || isFallback) null else core.day?.mainSleep
            val mainText = resolved?.value?.let(::formatDurationMinutes) ?: "—"
            val timeline = if (core.missingPermission || isFallback) emptyList() else core.day?.sleepTimeline.orEmpty()
            val naps = timeline.filter { it != mainSleepEntry }
            val efficiency = if (isFallback) null else feedMeta?.sleepStages?.efficiencyPercent
            val inBed = if (isFallback) null else feedMeta?.sleepStages?.inBedMinutes?.let(::formatDurationMinutes)
            val rows = listOf(
                HealthV5WhyRow(
                    label = if (dateLabel != null) "Main sleep ($dateLabel)" else "Main sleep",
                    value = mainText,
                    detail = when {
                        night != null -> night.report.headline.orEmpty()
                        core.missingPermission -> "Health Connect permission required"
                        resolved == null -> emptySleepReason()
                        isFallback && dateLabel != null -> HealthV5Copy.latestCompletedReadingNote(dateLabel)
                        else -> listOfNotNull(
                            efficiency?.let { "$it% efficiency" },
                            inBed?.let { "$it in bed" },
                            main?.source?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { "Overnight sleep" }
                    },
                ),
                HealthV5WhyRow(
                    label = "Sleep goal",
                    value = sleepGoalHoursLabel,
                    detail = "Single target across all days (6.0h–10.0h)",
                ),
                HealthV5WhyRow(
                    label = "Primary session",
                    value = when {
                        main != null -> main.source
                        resolved != null -> sleepSourceLabel() ?: "—"
                        else -> "—"
                    },
                    detail = when {
                        night != null -> "Only the selected recording counts toward your goal"
                        main != null -> sleepPrimarySelectionNote ?: "No overnight sleep synced"
                        isFallback && dateLabel != null -> HealthV5Copy.latestCompletedReadingNote(dateLabel)
                        else -> "No overnight sleep synced"
                    },
                ),
                HealthV5WhyRow(
                    label = "Other sleep",
                    value = if (night != null) sleepNights.other[night.date].orEmpty()
                        .joinToString(", ") { sleepDuration(it.asleepDurationMs) }.ifEmpty { "—" }
                    else if (naps.isEmpty()) "—" else naps.joinToString(", ") { formatDurationMinutes(it.primary.asleepMinutes) },
                    detail = "Naps stay separate from main overnight sleep",
                ),
            )
            HealthV5WhyBreakdown(
                topic = topic,
                title = "Why Sleep is $mainText",
                subtitle = if (dateLabel != null) "$dateLabel · Overnight sleep & goal" else "Overnight sleep & goal",
                rows = rows,
            )
        }

        WhyTopic.Strain -> {
            val strain = core.metrics?.strain
            val totalText = strain?.let(::formatOneDecimal) ?: "—"
            val avg = core.day?.averageLoad ?: feedMeta?.strainSevenDayAverage
            val stepsCount = core.day?.steps
            val rows = listOf(
                HealthV5WhyRow(
                    label = "Formula",
                    value = "Additive load",
                    detail = "(Active minutes × Effort ÷ 5) + (Steps ÷ 1,000)",
                ),
                HealthV5WhyRow(
                    label = "Lifting load",
                    value = if (strain != null) "+${formatOneDecimal(strengthStrainLoad)}" else "—",
                    detail = canonicalWorkouts.filter(::isStrengthWorkout)
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(" · ") { "${it.title} (${it.effort}/10)" }
                        ?: "No lifting sessions",
                ),
                HealthV5WhyRow(
                    label = "Cardio load",
                    value = if (strain != null) "+${formatOneDecimal(cardioStrainLoad)}" else "—",
                    detail = canonicalWorkouts.filterNot(::isStrengthWorkout)
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(" · ") { "${it.title} (${it.effort}/10)" }
                        ?: "No cardio sessions",
                ),
                HealthV5WhyRow(
                    label = "Daily steps",
                    value = if (stepsCount != null) "+${formatOneDecimal(stepsStrainLoad)}" else "—",
                    detail = stepsCount?.let { "${String.format(Locale.US, "%,d", it)} steps ÷ 1,000" } ?: "No step data",
                ),
                HealthV5WhyRow(
                    label = "7-day average",
                    value = avg?.let(::formatOneDecimal) ?: "—",
                    detail = if (strain != null && avg != null) {
                        val delta = roundOneDecimal(strain - avg)
                        val sign = if (delta >= 0) "+" else ""
                        "Difference $sign${formatOneDecimal(delta)}"
                    } else {
                        "Building 7-day average"
                    },
                ),
            )
            HealthV5WhyBreakdown(
                topic = topic,
                title = "Why Daily activity load is $totalText",
                subtitle = "Raw additive scale",
                rows = rows,
            )
        }

        WhyTopic.Hrv -> {
            val day = core.day
            val key = effectiveHrvKey()
            val resolved = latestHrvReading(key)
            val dateLabel = resolved?.let { HealthV5Copy.readingDateLabel(it.date, scoreDate) }
            val valueMs = resolved?.value
            val valueText = valueMs?.let { "$it ms" } ?: "—"
            val meta = key?.let { feedMeta?.hrvBaselines?.get(it) }
            val median = meta?.baselineMedianMs
                ?: key?.let { day?.hrvMedian(it) ?: trendBaselineMedianForHrv(it) }
            val otherKeys = availableHrvKeys().filter { it != key }
            val readingLabel = dateLabel ?: "Last night"
            val rows = buildList {
                add(
                    HealthV5WhyRow(
                        label = key?.let { "$readingLabel (${it.method.name})" } ?: readingLabel,
                        value = valueText,
                        detail = when {
                            core.missingPermission -> HealthV5Copy.VITALS_PERMISSION_REQUIRED
                            key == null || valueMs == null -> emptyHrvReason(key)
                            resolved.isFallback && dateLabel != null ->
                                listOfNotNull(sourceLabelFor(key).takeIf { it.isNotBlank() }, HealthV5Copy.latestCompletedReadingNote(dateLabel))
                                    .joinToString(" · ")
                            else -> sourceLabelFor(key)
                        },
                    ),
                )
                add(
                    HealthV5WhyRow(
                        label = "Usual (28-day median)",
                        value = median?.let { "${it.toInt()} ms" } ?: "—",
                        detail = meta?.let { "${it.baselineDays} nights recorded" }
                            ?: if (median != null) "Personal 28-day baseline" else "At least 7 nights required",
                    ),
                )
                for (other in otherKeys) {
                    val otherVal = latestHrvReading(other)?.value
                    add(
                        HealthV5WhyRow(
                            label = "${sourceLabelFor(other)} (${other.method.name})",
                            value = otherVal?.let { "$it ms (separate)" } ?: "—",
                            detail = "Tracked on its own baseline · Never combined across methods",
                        ),
                    )
                }
            }
            HealthV5WhyBreakdown(
                topic = topic,
                title = "Why Heartbeat spacing is $valueText",
                subtitle = if (dateLabel != null) "$dateLabel · SDNN and RMSSD tracked separately" else "SDNN and RMSSD tracked separately",
                rows = rows,
            )
        }

        WhyTopic.Rhr -> {
            val resolved = latestRhrReading()
            val dateLabel = resolved?.let { HealthV5Copy.readingDateLabel(it.date, scoreDate) }
            val rhr = resolved?.value
            val rhrText = rhr?.let { "$it bpm" } ?: "—"
            val meta = feedMeta?.rhrMeta
            val median = meta?.baselineMedianBpm ?: trendBaselineMedianForRhr()
            val deltaText = if (rhr != null && median != null) {
                val delta = rhr - median.toInt()
                "${if (delta >= 0) "+" else ""}$delta bpm"
            } else {
                "—"
            }
            val readingLabel = dateLabel ?: "Last night"
            val rows = listOf(
                HealthV5WhyRow(
                    label = readingLabel,
                    value = rhrText,
                    detail = when {
                        rhr == null -> emptyRhrReason()
                        resolved.isFallback && dateLabel != null ->
                            listOfNotNull(meta?.sourceLabel?.takeIf { it.isNotBlank() }, HealthV5Copy.latestCompletedReadingNote(dateLabel))
                                .joinToString(" · ")
                        else -> rhrSourceLabel() ?: "Overnight resting measurement"
                    },
                ),
                HealthV5WhyRow(
                    label = "Usual (28-day median)",
                    value = median?.let { "${it.toInt()} bpm" } ?: "—",
                    detail = meta?.let { "${it.baselineDays} nights recorded" } ?: "Personal 28-day baseline",
                ),
                HealthV5WhyRow(
                    label = "Difference vs usual",
                    value = deltaText,
                    detail = "Lower overnight resting heart rate trends positively",
                ),
            )
            HealthV5WhyBreakdown(
                topic = topic,
                title = "Why Resting heart rate is $rhrText",
                subtitle = if (dateLabel != null) "$dateLabel · Overnight resting baseline" else "Overnight resting baseline",
                rows = rows,
            )
        }
    }

    // ---- Transient UI State Reducers ----

    fun toggleWorkoutExpanded(): HealthV5UiState = copy(workoutExpanded = !workoutExpanded)
    fun setWorkoutExpanded(expanded: Boolean): HealthV5UiState = copy(workoutExpanded = expanded)
    fun selectReminderBackupTime(time: String): HealthV5UiState =
        copy(reminderPrompt = reminderPrompt.copy(backupTime = time))
    fun enableReminder(): HealthV5UiState =
        copy(
            reminderPrompt = reminderPrompt.copy(visible = false, enabled = true),
            toastMessage = "Morning reminder set for ${reminderPrompt.backupTime}",
        )
    fun dismissReminder(): HealthV5UiState =
        copy(reminderPrompt = reminderPrompt.copy(visible = false, enabled = false))
    fun toggleAlertsExpanded(): HealthV5UiState = copy(alertsExpanded = !alertsExpanded)
    fun resolveStaleAlert(alertId: String): HealthV5UiState {
        val next = staleAlerts.filterNot { it.id == alertId }
        return copy(
            staleAlerts = next,
            alertsExpanded = if (next.size + vaultConflicts.size + core.conflicts.size + core.unresolved == 0) false else alertsExpanded,
        )
    }
    fun moveMissedWorkoutToTomorrow(
        planTitle: String = "Push A",
        durationMinutes: Int? = null,
        totalSets: Int? = null,
        openingSummary: String = "",
    ): HealthV5UiState =
        copy(
            missedWorkoutMovedToTomorrow = true,
            tomorrowPreview = tomorrowPreview?.copy(
                title = planTitle,
                durationMinutes = durationMinutes ?: tomorrowPreview.durationMinutes,
                totalSets = totalSets ?: tomorrowPreview.totalSets,
                openingSummary = openingSummary.ifBlank { tomorrowPreview.openingSummary },
            ) ?: TomorrowPreview(
                dayLabel = scoreDate.plusDays(1).dayOfWeek.name.lowercase(Locale.US)
                    .replaceFirstChar { it.titlecase(Locale.US) },
                title = planTitle,
                durationMinutes = durationMinutes,
                totalSets = totalSets,
                openingSummary = openingSummary,
            ),
            toastMessage = "$planTitle moved to tomorrow",
        )
    fun undoMoveMissedWorkout(originalTomorrow: TomorrowPreview? = null): HealthV5UiState =
        copy(
            missedWorkoutMovedToTomorrow = false,
            tomorrowPreview = originalTomorrow ?: tomorrowPreview,
            toastMessage = null,
        )
    fun openBedtimeSheet(): HealthV5UiState = copy(showBedtimeSheet = true)
    fun dismissBedtimeSheet(): HealthV5UiState = copy(showBedtimeSheet = false)
    fun openPostWorkoutSummary(): HealthV5UiState = copy(showPostWorkoutSummary = true, dayPhase = DayPhase.PostWorkout)
    fun dismissPostWorkoutSummary(): HealthV5UiState = copy(showPostWorkoutSummary = false)
    fun openTrends(): HealthV5UiState = copy(showTrends = true, activeWhyTopic = null)
    fun closeTrends(): HealthV5UiState = copy(showTrends = false)
    fun selectTrendWindow(window: TrendWindow): HealthV5UiState = copy(trendWindow = window)
    fun openWhy(topic: WhyTopic): HealthV5UiState =
        if (canExplain(topic) || (topic == WhyTopic.Readiness && (firstWeek != null || core.day != null))) {
            copy(activeWhyTopic = topic)
        } else {
            this
        }
    fun dismissWhy(): HealthV5UiState = copy(activeWhyTopic = null)
    fun openEffortReview(workout: UnifiedWorkout): HealthV5UiState =
        if (!workout.needsReview) copy(effortReviewWorkoutIds = workout.ids) else this
    fun dismissEffortReview(): HealthV5UiState = copy(effortReviewWorkoutIds = null)
    fun selectHrvKey(key: HrvKey): HealthV5UiState = copy(selectedHrvKey = key)
    fun dismissToast(): HealthV5UiState = copy(toastMessage = null)
    fun withToast(message: String?): HealthV5UiState = copy(toastMessage = message)

    /**
     * Night-7 arrival transition (`FIRST_WEEK.md`):
     * Updates immediately to `7 of 7 nights · Baseline ready` and calculated readiness score
     * without altering planned workouts or logged sets.
     */
    fun applyNightSevenArrival(updatedDay: HealthDay): HealthV5UiState =
        copy(
            core = core.copy(day = updatedDay),
            firstWeek = FirstWeekState(
                dayNumber = 7,
                recordedNights = 7,
                nightSevenJustArrived = true,
            ),
        )

    /**
     * Phase B real-device Sleep, HRV (RMSSD), and RHR bridge.
     *
     * Merges local Health Connect readings from [snapshot] into `core.day` and `trendPoints`
     * ONLY where Vault canonical data for a date/field is absent:
     * - Never overwrites authoritative Vault readiness scores, component scores, or baselines.
     * - Never fabricates readiness scores or 28-day baselines.
     * - Keeps Android `HrvMethod.RMSSD` strictly separate from `HrvMethod.SDNN`.
     * - Preserves §14(35) latest-completed-reading resolution across Sleep, HRV, and RHR details.
     */
    fun withLocalHealthConnectSnapshot(snapshot: LocalHealthConnectSnapshot): HealthV5UiState {
        if (snapshot.todayDay == null && snapshot.trendDays.isEmpty()) return this

        val mergedDay = mergeLocalHealthDay(
            existing = core.day,
            local = snapshot.todayDay,
            applyTodayReadings = snapshot.referenceDate == scoreDate || core.day == null,
        )

        val mergedTrendPoints = mergeLocalTrendPoints(
            existingPoints = trendPoints,
            localTrendDays = snapshot.trendDays,
            referenceDate = maxOf(scoreDate, snapshot.referenceDate),
        )

        return copy(
            core = if (mergedDay != core.day) core.copy(day = mergedDay) else core,
            trendPoints = mergedTrendPoints,
        )
    }
}

internal fun formatVaultConflictChoice(rawValue: String): String {
    val trimmed = rawValue.trim()
    if (trimmed.isEmpty()) return "Unspecified decision"
    val lower = trimmed.lowercase(Locale.US)
    when (lower) {
        "pair", "merge" -> return "Merge"
        "keep_separate", "separate", "split" -> return "Keep separate"
        "cardio" -> return "Cardio"
        "rest" -> return "Rest"
    }
    if (lower.startsWith("merge:")) {
        val primary = trimmed.substringAfter(':').trim()
        return if (primary.isNotEmpty()) "Merge (Primary: $primary)" else "Merge"
    }
    if (trimmed.startsWith("{")) {
        val parsed = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        if (parsed != null) {
            val action = parsed["action"]?.jsonPrimitive?.content?.lowercase(Locale.US)
            val primary = parsed["primary"]?.jsonPrimitive?.content
                ?: parsed["primary_source"]?.jsonPrimitive?.content
                ?: parsed["primary_label"]?.jsonPrimitive?.content
            return when {
                action == "merge" || "Merge" in parsed || "merge" in parsed ->
                    if (!primary.isNullOrBlank()) "Merge (Primary: $primary)" else "Merge"
                action == "keep_separate" || action == "separate" || "KeepSeparate" in parsed || "keep_separate" in parsed ->
                    "Keep separate"
                else -> trimmed
            }
        }
    }
    return trimmed
}

// ---- Selection-Scoped #26 HealthViewState Reducers (Preserve Current Page on Undo) ----

private fun HealthViewState.restoreSelectionAfterInlineAction(
    previousSelection: UnifiedWorkout?,
): HealthViewState = if (previousSelection == null) {
    open(null).copy(previous = previous?.copy(selected = null))
} else {
    this
}

internal fun HealthViewState.reviewWorkout(ids: Set<String>, effort: Int): HealthViewState {
    val target = route.workouts.find { it.ids == ids } ?: return this
    if (target.needsReview) return this
    val previousSelection = route.selected
    return open(target).review(effort).restoreSelectionAfterInlineAction(previousSelection)
}

internal fun HealthViewState.mergeWorkout(ids: Set<String>, primary: Recording? = null): HealthViewState {
    val target = route.workouts.find { it.ids == ids } ?: return this
    val previousSelection = route.selected
    return open(target).merge(primary ?: target.primary).restoreSelectionAfterInlineAction(previousSelection)
}

internal fun HealthViewState.separateWorkout(ids: Set<String>): HealthViewState {
    val target = route.workouts.find { it.ids == ids } ?: return this
    val previousSelection = route.selected
    return open(target).separate().restoreSelectionAfterInlineAction(previousSelection)
}

internal fun HealthViewState.pickPrimaryFor(ids: Set<String>, recording: Recording): HealthViewState {
    val target = route.workouts.find { it.ids == ids } ?: return this
    val previousSelection = route.selected
    return open(target).pickPrimary(recording).restoreSelectionAfterInlineAction(previousSelection)
}

internal fun HealthViewState.resolveLocalConflict(ids: Set<String>, choice: DeviceChoice): HealthViewState {
    val target = route.workouts.find { it.ids == ids } ?: return this
    val previousSelection = route.selected
    return open(target).resolve(choice).restoreSelectionAfterInlineAction(previousSelection)
}

private fun parseOffsetHours(offsetLabel: String): Int {
    val cleaned = offsetLabel.trim().removeSuffix("h").removeSuffix("H").trim()
    return cleaned.toIntOrNull() ?: 0
}

private fun extractTrendValue(
    day: VaultTrendDay?,
    metric: TrendMetricKey,
    hrvKey: HrvKey?,
): Double? {
    if (day == null) return null
    return when (metric) {
        TrendMetricKey.Readiness -> day.readiness?.toDouble()
        TrendMetricKey.Sleep -> day.sleepMinutes?.let { roundOneDecimal(it / 60.0) }
        TrendMetricKey.Strain -> day.strain?.let(::roundOneDecimal)
        TrendMetricKey.HrvSdnn -> hrvKey?.let { day.hrv[it]?.toDouble() }
        TrendMetricKey.HrvRmssd -> hrvKey?.let { day.hrv[it]?.toDouble() }
        TrendMetricKey.RestingHr -> day.restingBpm?.toDouble()
    }
}

private fun buildBaselineReadout(
    metric: TrendMetricKey,
    window: TrendWindow,
    median: Double?,
    baselineDaysNeeded: Int?,
    recordedCount: Int,
): String = when {
    median != null -> HealthV5Copy.usualBaselineLabel(metric, median)
    baselineDaysNeeded != null && baselineDaysNeeded > 0 ->
        HealthV5Copy.baselineDaysNeeded(baselineDaysNeeded)
    recordedCount == 0 -> "No history recorded in this ${window.label} window."
    else -> "Showing $recordedCount recorded ${if (recordedCount == 1) "day" else "days"} in this ${window.label} window."
}

private fun formatGoalHours(minutes: Int): String {
    val hours = minutes / 60.0
    return if (minutes % 60 == 0 || minutes % 60 == 30) {
        String.format(Locale.US, "%.1fh", hours)
    } else {
        String.format(Locale.US, "%.2fh", hours)
    }
}

private fun formatDurationMinutes(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

private fun mergeLocalHealthDay(
    existing: HealthDay?,
    local: HealthDay?,
    applyTodayReadings: Boolean,
): HealthDay? {
    if (local == null) return existing
    if (existing == null) {
        return local
    }
    if (!applyTodayReadings) return existing

    // Keep HRV methods strictly separated (RMSSD never merges into SDNN);
    // authoritative Vault values win for any identical (deviceId, method) key.
    val mergedHrv = LinkedHashMap<HrvKey, Int>(local.hrvMs.size + existing.hrvMs.size).apply {
        putAll(local.hrvMs)
        putAll(existing.hrvMs)
    }

    val mergedHistory = mergeLocalNightHistory(existing.history, local.history)

    // Authoritative Vault readiness components ALWAYS win when present;
    // when unpaired (no Vault readiness components supplied), adopt local §11 readiness components.
    val hasVaultComponents = existing.components.readiness != null ||
        existing.components.hrvScores.isNotEmpty() ||
        existing.components.restingScore != null ||
        existing.components.sleepScore != null ||
        existing.components.missingReasons.isNotEmpty()
    val mergedComponents = if (hasVaultComponents) existing.components else local.components

    return existing.copy(
        sleep = if (existing.sleep.isNotEmpty()) existing.sleep else local.sleep,
        hrvMs = mergedHrv,
        restingBpm = existing.restingBpm ?: local.restingBpm,
        components = mergedComponents,
        readinessKey = existing.readinessKey ?: local.readinessKey,
        steps = existing.steps ?: local.steps,
        distanceKm = existing.distanceKm ?: local.distanceKm,
        activeKcal = existing.activeKcal ?: local.activeKcal,
        history = mergedHistory,
        previousLoads = existing.previousLoads,
    )
}

private fun mergeLocalNightHistory(
    existing: List<Night>,
    local: List<Night>,
): List<Night> {
    if (local.isEmpty()) return existing
    if (existing.isEmpty()) return local
    val maxLen = maxOf(existing.size, local.size)
    return List(maxLen) { idx ->
        val existingIdx = idx - (maxLen - existing.size)
        val localIdx = idx - (maxLen - local.size)
        val ex = existing.getOrNull(existingIdx)
        val lo = local.getOrNull(localIdx)
        when {
            ex == null -> requireNotNull(lo)
            lo == null -> ex
            else -> {
                val mergedHrv = LinkedHashMap<HrvKey, Int>(lo.hrvMs.size + ex.hrvMs.size).apply {
                    putAll(lo.hrvMs)
                    putAll(ex.hrvMs)
                }
                Night(
                    sleepMinutes = ex.sleepMinutes ?: lo.sleepMinutes,
                    hrvMs = mergedHrv,
                    restingBpm = ex.restingBpm ?: lo.restingBpm,
                )
            }
        }
    }
}

private fun mergeLocalTrendPoints(
    existingPoints: List<TrendPoint>,
    localTrendDays: Map<LocalDate, VaultTrendDay>,
    referenceDate: LocalDate,
): List<TrendPoint> {
    if (localTrendDays.isEmpty()) return existingPoints

    val existingByDate = existingPoints.associateBy { it.date }
    val baseDates: List<LocalDate> = if (existingPoints.isNotEmpty()) {
        val windowStart = existingPoints.first().date
        val windowEnd = maxOf(existingPoints.last().date, referenceDate)
        val extraDates = localTrendDays.keys.filter { !it.isBefore(windowStart) && !it.isAfter(windowEnd) }
        (existingPoints.map { it.date } + extraDates).distinct().sorted()
    } else {
        val start = referenceDate.minusDays(89)
        List(90) { offset -> start.plusDays(offset.toLong()) }
    }

    return baseDates.map { date ->
        val ex = existingByDate[date]?.day
        val lo = localTrendDays[date]
        val merged = when {
            ex == null && lo == null -> null
            ex == null -> requireNotNull(lo).copy(readiness = null)
            lo == null -> ex
            else -> {
                val mergedHrv = LinkedHashMap<HrvKey, Int>(lo.hrv.size + ex.hrv.size).apply {
                    putAll(lo.hrv)
                    putAll(ex.hrv)
                }
                val mergedLabels = LinkedHashMap<HrvKey, String>(
                    lo.hrvSourceLabels.size + ex.hrvSourceLabels.size,
                ).apply {
                    putAll(lo.hrvSourceLabels)
                    putAll(ex.hrvSourceLabels)
                }
                VaultTrendDay(
                    readiness = ex.readiness, // Authoritative Vault readiness only; never fabricated locally.
                    sleepMinutes = ex.sleepMinutes ?: lo.sleepMinutes,
                    strain = ex.strain ?: lo.strain,
                    hrv = mergedHrv,
                    restingBpm = ex.restingBpm ?: lo.restingBpm,
                    steps = ex.steps ?: lo.steps,
                    distanceKm = ex.distanceKm ?: lo.distanceKm,
                    activeKcal = ex.activeKcal ?: lo.activeKcal,
                    hrvSourceLabels = mergedLabels,
                )
            }
        }
        TrendPoint(date = date, day = merged)
    }
}

private const val HC_READ_EXERCISE = "android.permission.health.READ_EXERCISE"
private const val HC_READ_SLEEP = "android.permission.health.READ_SLEEP"
private const val HC_READ_HRV = "android.permission.health.READ_HEART_RATE_VARIABILITY"
private const val HC_READ_RHR = "android.permission.health.READ_RESTING_HEART_RATE"
private const val HC_READ_STEPS = "android.permission.health.READ_STEPS"
private const val HC_READ_ACTIVE_CALORIES = "android.permission.health.READ_ACTIVE_CALORIES_BURNED"
private const val HC_READ_DISTANCE = "android.permission.health.READ_DISTANCE"

private const val HC_LABEL_WORKOUTS = "Workouts"
private const val HC_LABEL_SLEEP = "Sleep"
private const val HC_LABEL_HRV = "HRV (RMSSD)"
private const val HC_LABEL_RHR = "Resting heart rate"
private const val HC_LABEL_STEPS = "Steps"
private const val HC_LABEL_ACTIVE_CALORIES = "Active calories"
private const val HC_LABEL_DISTANCE = "Distance"

private fun roundOneDecimal(value: Double): Double = round(value * 10.0) / 10.0
private fun formatOneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)
