package app.hearthfit.android.ui.health

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.round
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class TrendWindow(val label: String, val days: Int) {
    Days7("7d", 7),
    Days30("30d", 30),
    Days90("90d", 90),
}

internal enum class WhyTopic(val title: String) {
    Readiness("Readiness"),
    Sleep("Sleep"),
    Strain("Strain"),
    Hrv("HRV"),
    Rhr("Resting HR"),
}

internal enum class ReadinessTone {
    High,
    Moderate,
    Low,
    Unavailable,
}

internal enum class TrendMetricKey(val title: String, val unit: String) {
    Readiness("Readiness", "pts"),
    Sleep("Sleep duration", "h"),
    Strain("Strain (linear load)", "load"),
    HrvSdnn("HRV · SDNN", "ms"),
    HrvRmssd("HRV · RMSSD", "ms"),
    RestingHr("Resting heart rate", "bpm"),
}

internal sealed interface HealthV2Route {
    data class Page(val page: HealthPage) : HealthV2Route
    data object Trends : HealthV2Route
}

internal data class CanonicalSleepStagesMeta(
    val deepMinutes: Int,
    val coreMinutes: Int,
    val remMinutes: Int,
    val awakeMinutes: Int,
    val unspecifiedMinutes: Int = 0,
    val efficiencyPercent: Int?,
    val inBedMinutes: Int?,
)

internal data class CanonicalHrvBaselineMeta(
    val key: HrvKey,
    val sourceLabel: String,
    val latestValueMs: Int?,
    val baselineMedianMs: Double?,
    val baselineDays: Int,
)

internal data class CanonicalRhrMeta(
    val latestBpm: Int?,
    val baselineMedianBpm: Double?,
    val baselineDays: Int,
    val sourceLabel: String?,
)

internal data class CanonicalStrainContributorMeta(
    val kind: String,
    val id: String?,
    val label: String,
    val load: Double,
    val activeMinutes: Double?,
    val effortUsed: Double?,
    val usedDefaultEffort: Boolean,
    val steps: Int?,
    val sourceLabel: String?,
)

internal data class CanonicalWorkoutMeta(
    val canonicalId: String,
    val recordingIds: Set<String>,
    val subtype: String,
    val isStrength: Boolean,
    val setsSummary: String?,
    val distanceKm: Double?,
    val activeEnergyKcal: Int?,
    val avgHrBpm: Int?,
    val maxHrBpm: Int?,
    val richnessSummary: String,
    val richnessTotal: Int,
    val plainSourceReason: String,
    val manualPrimary: Boolean,
)

internal data class CanonicalTriageConflictMeta(
    val conflictId: String,
    val targetKey: String,
    val deviceA: String,
    val actionA: String,
    val decidedAtA: String,
    val deviceB: String,
    val actionB: String,
    val decidedAtB: String,
    val status: String,
)

internal data class CanonicalFeedMeta(
    val date: LocalDate,
    val vaultRevision: Long,
    val readOnlyHealth: Boolean,
    val sleepStages: CanonicalSleepStagesMeta?,
    val sleepSources: List<String>,
    val hrvBaselines: Map<HrvKey, CanonicalHrvBaselineMeta>,
    val rhrMeta: CanonicalRhrMeta?,
    val strainContributors: List<CanonicalStrainContributorMeta>,
    val strainSevenDayAverage: Double?,
    val mayIncludeDuplicates: Boolean,
    val workoutMetaByIds: Map<Set<String>, CanonicalWorkoutMeta>,
    val triageConflicts: List<CanonicalTriageConflictMeta>,
)

internal data class HealthV2TrendSeries(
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
    val disclaimer: String = "Local trend summary · Training estimate · Not medical advice",
) {
    val hasData: Boolean get() = points.any { it.value != null }
}

internal data class HealthV2WhyRow(
    val label: String,
    val value: String,
    val detail: String,
)

internal data class HealthV2WhyBreakdown(
    val topic: WhyTopic,
    val title: String,
    val subtitle: String,
    val rows: List<HealthV2WhyRow>,
    val footer: String = "Training estimate · Not medical advice",
)

internal data class HealthV2MorningBrief(
    val overnightLine: String,
    val trainingCallLine: String,
    val vaultTriageLine: String,
    val timestampLabel: String,
)

/**
 * Transient v2 UI state wrapping #26's persisted [HealthViewState] as single source of truth.
 * Zero hardcoded fixture baselines or fabricated device names live here.
 */
internal data class HealthV2UiState(
    val core: HealthViewState = HealthViewState(),
    val scoreDate: LocalDate = LocalDate.now(),
    val showTrends: Boolean = false,
    val trendWindow: TrendWindow = TrendWindow.Days90,
    val trendPoints: List<TrendPoint> = emptyList(),
    val trendLoading: Boolean = false,
    val trendError: String? = null,
    val vaultConflicts: List<VaultConflict> = emptyList(),
    val resolvingConflictId: String? = null,
    val conflictError: String? = null,
    val feedMeta: CanonicalFeedMeta? = null,
    val activeWhyTopic: WhyTopic? = null,
    val showMorningBrief: Boolean = false,
    val morningBriefDismissed: Boolean = false,
    val effortReviewWorkoutIds: Set<String>? = null,
    val selectedHrvKey: HrvKey? = null,
    val sessionLoadError: String? = null,
    val toastMessage: String? = null,
    val vaultConnected: Boolean = false,
    val lastSyncedLabel: String? = null,
) {
    val currentRoute: HealthV2Route
        get() = if (showTrends) HealthV2Route.Trends else HealthV2Route.Page(core.route.page)

    val readinessScore: Int? get() = core.metrics?.readiness
    val readinessText: String get() = core.readinessText
    val readinessMissingReason: String?
        get() = if (readinessScore == null) core.missingReason(Metric.Readiness) else null

    val readinessTone: ReadinessTone
        get() = when (val score = readinessScore) {
            null -> ReadinessTone.Unavailable
            in 75..100 -> ReadinessTone.High
            in 55..74 -> ReadinessTone.Moderate
            else -> ReadinessTone.Low
        }

    val hasAnyConflict: Boolean get() = vaultConflicts.isNotEmpty() || core.conflicts.isNotEmpty()
    val openConflictCount: Int get() = vaultConflicts.size + core.conflicts.size
    val badgeText: String?
        get() = when {
            hasAnyConflict -> "!"
            core.unresolved > 0 -> core.unresolved.toString()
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
            return (fromDay + fromMeta + fromTrends).sortedWith(
                compareBy<HrvKey> { it.method.ordinal }.thenBy { it.deviceId },
            )
        }

    val activeHrvKey: HrvKey?
        get() = selectedHrvKey?.takeIf { it in hrvKeys }
            ?: core.day?.readinessKey?.takeIf { it in hrvKeys }
            ?: hrvKeys.firstOrNull()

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

    /**
     * Returns `true` only when real data exists for [topic] so screens hide `"Why?"` on empty states.
     */
    fun canExplain(topic: WhyTopic): Boolean {
        val day = core.day ?: return false
        return when (topic) {
            WhyTopic.Readiness -> readinessScore != null ||
                day.mainSleep != null ||
                (!core.missingPermission && day.hrvMs.isNotEmpty()) ||
                day.restingBpm != null ||
                day.components.missingReasons.isNotEmpty()
            WhyTopic.Sleep -> !core.missingPermission && day.mainSleep != null
            WhyTopic.Strain -> core.metrics?.strain != null
            WhyTopic.Hrv -> !core.missingPermission && day.hrvMs.isNotEmpty()
            WhyTopic.Rhr -> day.restingBpm != null
        }
    }

    val morningBrief: HealthV2MorningBrief
        get() {
            val day = core.day
            val sleepStr = if (core.missingPermission) null else day?.mainSleep?.asleepMinutes?.let(::formatDurationMinutes)
            val hrvVal = if (core.missingPermission) null else activeHrvKey?.let { day?.hrvMs?.get(it) }
            val rhrVal = day?.restingBpm
            val overnightParts = buildList {
                sleepStr?.let { add("$it sleep") }
                hrvVal?.let { add("HRV $it ms") }
                rhrVal?.let { add("RHR $it bpm") }
            }
            val overnightLine = when {
                core.missingPermission -> buildString {
                    append("Sleep & HRV read access off in Health Connect")
                    rhrVal?.let { append(" · RHR $it bpm") }
                }
                overnightParts.isEmpty() -> "No overnight sleep or vitals synced yet."
                else -> overnightParts.joinToString(" · ")
            }
            val trainingLine = when {
                core.suggestLighterDay -> "Lighter option suggested — non-binding."
                core.offline && readinessScore != null -> "Full plan (cached) — non-binding."
                readinessScore != null -> "Full plan — non-binding."
                else -> "Plan as scheduled — non-binding."
            }
            val vaultLine = when {
                hasAnyConflict -> "$openConflictCount offline triage conflict waiting — pick one decision."
                core.unresolved > 0 -> "${core.unresolved} possible duplicate workouts waiting in Triage."
                core.offline -> "Vault offline${lastSyncedLabel?.let { " ($it)" }.orEmpty()} · Cached signals shown."
                vaultConnected -> "Vault synced${lastSyncedLabel?.let { " $it" }.orEmpty()} · 0 duplicates open."
                else -> "Vault not connected · Local decisions stay on device."
            }
            val dateLabel = scoreDate.format(DateTimeFormatter.ofPattern("EEE · MMM d", Locale.US))
            return HealthV2MorningBrief(
                overnightLine = overnightLine,
                trainingCallLine = trainingLine,
                vaultTriageLine = vaultLine,
                timestampLabel = "$dateLabel · Local summary",
            )
        }

    fun sourceLabelFor(key: HrvKey): String =
        feedMeta?.hrvBaselines?.get(key)?.sourceLabel?.takeIf { it.isNotBlank() } ?: key.deviceId

    fun sleepSourceLabel(): String? =
        if (core.missingPermission) null
        else core.day?.mainSleep?.source?.takeIf { it.isNotBlank() }
            ?: feedMeta?.sleepSources?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun rhrSourceLabel(): String? =
        if (core.day?.restingBpm == null) null
        else feedMeta?.rhrMeta?.sourceLabel?.takeIf { it.isNotBlank() }

    fun hrvSourceLabel(key: HrvKey? = activeHrvKey): String? =
        if (core.missingPermission || key == null) null
        else sourceLabelFor(key).takeIf { it.isNotBlank() }

    fun workoutMetaFor(workout: UnifiedWorkout): CanonicalWorkoutMeta? =
        feedMeta?.workoutMetaByIds?.get(workout.ids)

    fun isStrengthWorkout(workout: UnifiedWorkout): Boolean {
        workoutMetaFor(workout)?.let { return it.isStrength }
        return workout.sourceFor(RecordedField.CompletedSets) != null
    }

    /**
     * Slices the last [window].days from Vault-backed [trendPoints], preserving every `null`
     * calendar gap as `ChartPoint(label, null)`. Computes IQR/median strictly from the vault
     * trend points — never from phone-only workout logs or hardcoded baselines.
     */
    fun trendChartSeries(
        metric: TrendMetricKey,
        window: TrendWindow,
        hrvKeyOverride: HrvKey? = null,
    ): HealthV2TrendSeries {
        val slice = trendPoints.takeLast(window.days)
        val targetHrvKey = when (metric) {
            TrendMetricKey.HrvSdnn -> hrvKeyOverride?.takeIf { it.method == HrvMethod.SDNN }
                ?: hrvKeys.firstOrNull { it.method == HrvMethod.SDNN }
            TrendMetricKey.HrvRmssd -> hrvKeyOverride?.takeIf { it.method == HrvMethod.RMSSD }
                ?: hrvKeys.firstOrNull { it.method == HrvMethod.RMSSD }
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
        val sorted = nonNullValues.sorted()
        val iqrLow = percentile(sorted, 0.25)?.let(::roundOneDecimal)
        val iqrHigh = percentile(sorted, 0.75)?.let(::roundOneDecimal)
        val median = percentile(sorted, 0.50)?.let(::roundOneDecimal)
        val latest = nonNullValues.lastOrNull()?.let(::roundOneDecimal)

        val sourceLabel = when (metric) {
            TrendMetricKey.HrvSdnn -> targetHrvKey?.let(::sourceLabelFor)
            TrendMetricKey.HrvRmssd -> targetHrvKey?.let(::sourceLabelFor)
            TrendMetricKey.RestingHr -> feedMeta?.rhrMeta?.sourceLabel
            TrendMetricKey.Sleep -> feedMeta?.sleepSources?.firstOrNull() ?: core.day?.mainSleep?.source
            TrendMetricKey.Readiness -> core.day?.readinessKey?.let(::sourceLabelFor)
            TrendMetricKey.Strain -> if (nonNullValues.isNotEmpty()) "Strength + Cardio + Steps" else null
        }

        val readout = buildDirectionalReadout(metric, window, latest, median, nonNullValues.size)

        return HealthV2TrendSeries(
            metric = metric,
            window = window,
            points = points,
            iqrLow = iqrLow,
            iqrHigh = iqrHigh,
            median = median,
            latestValue = latest,
            unit = metric.unit,
            sourceLabel = sourceLabel,
            directionalReadout = readout,
        )
    }

    /**
     * Local transparent breakdown for one-tap `"Why?"` sheets.
     * Uses only real [core] and [feedMeta] values — never fabricates baselines or source names.
     */
    fun whyBreakdown(topic: WhyTopic): HealthV2WhyBreakdown = when (topic) {
        WhyTopic.Readiness -> {
            val day = core.day
            val key = day?.readinessKey
            val hrvMs = if (core.missingPermission) null else key?.let { day?.hrvMs?.get(it) }
            val hrvMed = if (core.missingPermission) null else key?.let {
                feedMeta?.hrvBaselines?.get(it)?.baselineMedianMs ?: day?.hrvMedian(it)
            }
            val rhr = day?.restingBpm
            val rhrMed = feedMeta?.rhrMeta?.baselineMedianBpm
            val sleepLabel = if (core.missingPermission) null else day?.mainSleep?.asleepMinutes?.let(::formatDurationMinutes)
            val hrvSource = key?.let(::sourceLabelFor)
            val rows = listOf(
                HealthV2WhyRow(
                    label = "Overnight HRV (40%)",
                    value = hrvMs?.let { "$it ms" } ?: "—",
                    detail = when {
                        core.missingPermission -> "Health Connect permission required"
                        hrvMs == null -> "Missing HRV"
                        hrvMed != null -> "28d median ${hrvMed.toInt()} ms · ${hrvSource ?: key?.method?.name.orEmpty()}"
                        hrvSource != null -> "$hrvSource · ${key?.method?.name.orEmpty()}"
                        else -> "Baseline collecting"
                    },
                ),
                HealthV2WhyRow(
                    label = "Overnight RHR (30%)",
                    value = rhr?.let { "$it bpm" } ?: "—",
                    detail = when {
                        rhr == null -> "Missing resting heart rate"
                        rhrMed != null -> "28d median ${rhrMed.toInt()} bpm" +
                            (feedMeta?.rhrMeta?.sourceLabel?.let { " · $it" }.orEmpty())
                        feedMeta?.rhrMeta?.sourceLabel != null -> feedMeta.rhrMeta.sourceLabel
                        else -> "Overnight resting measurement"
                    },
                ),
                HealthV2WhyRow(
                    label = "Main Sleep (30%)",
                    value = sleepLabel ?: "—",
                    detail = if (core.missingPermission) {
                        "Health Connect permission required"
                    } else if (sleepLabel == null) {
                        "Missing sleep"
                    } else {
                        "Global goal $sleepGoalHoursLabel"
                    },
                ),
                HealthV2WhyRow(
                    label = "Baseline & Partial Rule",
                    value = if (readinessScore != null) "All 3 signals" else "Unavailable",
                    detail = readinessMissingReason ?: "Requires HRV, RHR, and Sleep with at least 7 baseline nights",
                ),
            )
            HealthV2WhyBreakdown(
                topic = topic,
                title = "Why Readiness is $readinessText",
                subtitle = "Local vault baseline calculation",
                rows = rows,
            )
        }

        WhyTopic.Sleep -> {
            val day = core.day
            val main = if (core.missingPermission) null else day?.mainSleep
            val mainText = main?.asleepMinutes?.let(::formatDurationMinutes) ?: "—"
            val timeline = if (core.missingPermission) emptyList() else day?.sleepTimeline.orEmpty()
            val mainEntry = timeline.maxByOrNull { it.primary.asleepMinutes }
            val collapsedSources = mainEntry?.records?.map { it.source }?.distinct()?.filter { it != main?.source }.orEmpty()
            val naps = timeline.filter { it != mainEntry }
            val efficiency = feedMeta?.sleepStages?.efficiencyPercent
            val inBed = feedMeta?.sleepStages?.inBedMinutes?.let(::formatDurationMinutes)

            val rows = listOf(
                HealthV2WhyRow(
                    label = "Main Sleep",
                    value = mainText,
                    detail = when {
                        core.missingPermission -> "Health Connect permission required"
                        main == null -> core.missingReason(Metric.Sleep)
                        else -> listOfNotNull(
                            efficiency?.let { "$it% efficiency" },
                            inBed?.let { "$it in bed" },
                            main.source.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { "Overnight sleep" }
                    },
                ),
                HealthV2WhyRow(
                    label = "Global Sleep Goal",
                    value = sleepGoalHoursLabel,
                    detail = "Single editable target (6.0h–10.0h)",
                ),
                HealthV2WhyRow(
                    label = "Overlap Handling",
                    value = if (main != null) "1 canonical night" else "—",
                    detail = when {
                        main == null -> "No overnight sleep synced"
                        collapsedSources.isNotEmpty() -> "${main.source} primary · ${collapsedSources.joinToString(", ")} collapsed"
                        else -> "Primary source: ${main.source}"
                    },
                ),
                HealthV2WhyRow(
                    label = "Daytime Naps",
                    value = if (naps.isEmpty()) "—" else naps.joinToString(", ") { formatDurationMinutes(it.primary.asleepMinutes) },
                    detail = "Naps stay separate from main overnight sleep",
                ),
            )
            HealthV2WhyBreakdown(
                topic = topic,
                title = "Why Sleep is $mainText",
                subtitle = "Overnight deduplication & global goal",
                rows = rows,
            )
        }

        WhyTopic.Strain -> {
            val strain = core.metrics?.strain
            val totalText = strain?.let(::formatOneDecimal) ?: "—"
            val avg = core.day?.averageLoad ?: feedMeta?.strainSevenDayAverage
            val stepsCount = core.day?.steps
            val rows = listOf(
                HealthV2WhyRow(
                    label = "Formula",
                    value = "Linear additive",
                    detail = "(Active min × Effort / 5) + (Steps / 1,000)",
                ),
                HealthV2WhyRow(
                    label = "Strength Load",
                    value = if (strain != null) "+${formatOneDecimal(strengthStrainLoad)}" else "—",
                    detail = canonicalWorkouts.filter(::isStrengthWorkout)
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(" · ") { "${it.title} (${it.effort}/10)" }
                        ?: "No strength sessions",
                ),
                HealthV2WhyRow(
                    label = "Cardio Load",
                    value = if (strain != null) "+${formatOneDecimal(cardioStrainLoad)}" else "—",
                    detail = canonicalWorkouts.filterNot(::isStrengthWorkout)
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(" · ") { "${it.title} (${it.effort}/10)" }
                        ?: "No cardio sessions",
                ),
                HealthV2WhyRow(
                    label = "Daily Steps",
                    value = if (stepsCount != null) "+${formatOneDecimal(stepsStrainLoad)}" else "—",
                    detail = stepsCount?.let { "${String.format(Locale.US, "%,d", it)} steps / 1,000" } ?: "No step data",
                ),
                HealthV2WhyRow(
                    label = "7-Day Average",
                    value = avg?.let(::formatOneDecimal) ?: "—",
                    detail = if (strain != null && avg != null) {
                        val delta = roundOneDecimal(strain - avg)
                        val sign = if (delta >= 0) "+" else ""
                        "Delta $sign${formatOneDecimal(delta)}"
                    } else {
                        "Building 7-day baseline"
                    },
                ),
            )
            HealthV2WhyBreakdown(
                topic = topic,
                title = "Why Strain is $totalText",
                subtitle = "Linear additive load · Not rescaled to 0–21",
                rows = rows,
            )
        }

        WhyTopic.Hrv -> {
            val day = core.day
            val key = activeHrvKey
            val valueMs = if (core.missingPermission || key == null) null else day?.hrvMs?.get(key)
            val valueText = valueMs?.let { "$it ms" } ?: "—"
            val meta = key?.let { feedMeta?.hrvBaselines?.get(it) }
            val median = meta?.baselineMedianMs ?: key?.let { day?.hrvMedian(it) }
            val otherKeys = hrvKeys.filter { it != key }
            val rows = buildList {
                add(
                    HealthV2WhyRow(
                        label = key?.let { "Today (${it.method.name})" } ?: "Today HRV",
                        value = valueText,
                        detail = when {
                            core.missingPermission -> "Health Connect permission required"
                            key == null || valueMs == null -> "No HRV data recorded"
                            else -> sourceLabelFor(key)
                        },
                    ),
                )
                add(
                    HealthV2WhyRow(
                        label = "28-Day Median",
                        value = median?.let { "${it.toInt()} ms" } ?: "—",
                        detail = meta?.let { "${it.baselineDays} baseline nights collected" }
                            ?: if (median != null) "Personal 28-day median" else "At least 7 nights required",
                    ),
                )
                for (other in otherKeys) {
                    val otherVal = if (core.missingPermission) null else day?.hrvMs?.get(other)
                    add(
                        HealthV2WhyRow(
                            label = "${sourceLabelFor(other)} (${other.method.name})",
                            value = otherVal?.let { "$it ms (separate)" } ?: "—",
                            detail = "Tracked on its own baseline · Never mixed across methods",
                        ),
                    )
                }
                add(
                    HealthV2WhyRow(
                        label = "Readiness Weight",
                        value = "40%",
                        detail = "SDNN and RMSSD baselines remain strictly separate",
                    ),
                )
            }
            HealthV2WhyBreakdown(
                topic = topic,
                title = "Why HRV is $valueText",
                subtitle = "Strict SDNN vs RMSSD separation",
                rows = rows,
            )
        }

        WhyTopic.Rhr -> {
            val day = core.day
            val rhr = day?.restingBpm
            val rhrText = rhr?.let { "$it bpm" } ?: "—"
            val meta = feedMeta?.rhrMeta
            val median = meta?.baselineMedianBpm
            val deltaText = if (rhr != null && median != null) {
                val delta = rhr - median.toInt()
                "${if (delta >= 0) "+" else ""}$delta bpm"
            } else {
                "—"
            }
            val rows = listOf(
                HealthV2WhyRow(
                    label = "Today Overnight",
                    value = rhrText,
                    detail = meta?.sourceLabel ?: if (rhr != null) "Overnight resting measurement" else "No resting HR recorded",
                ),
                HealthV2WhyRow(
                    label = "28-Day Median",
                    value = median?.let { "${it.toInt()} bpm" } ?: "—",
                    detail = meta?.let { "${it.baselineDays} baseline nights collected" }
                        ?: "Personal 28-day baseline",
                ),
                HealthV2WhyRow(
                    label = "Delta vs Median",
                    value = deltaText,
                    detail = "Lower overnight resting HR trends positively",
                ),
                HealthV2WhyRow(
                    label = "Readiness Weight",
                    value = "30%",
                    detail = "Combined with HRV & Sleep when all 3 signals exist",
                ),
            )
            HealthV2WhyBreakdown(
                topic = topic,
                title = "Why RHR is $rhrText",
                subtitle = "Overnight resting baseline",
                rows = rows,
            )
        }
    }

    fun openTrends(): HealthV2UiState = copy(showTrends = true, activeWhyTopic = null)
    fun closeTrends(): HealthV2UiState = copy(showTrends = false)
    fun selectTrendWindow(window: TrendWindow): HealthV2UiState = copy(trendWindow = window)
    fun openWhy(topic: WhyTopic): HealthV2UiState =
        if (canExplain(topic)) copy(activeWhyTopic = topic) else this
    fun dismissWhy(): HealthV2UiState = copy(activeWhyTopic = null)
    fun toggleMorningBrief(): HealthV2UiState =
        if (showMorningBrief) dismissMorningBrief()
        else copy(showMorningBrief = true, morningBriefDismissed = false)
    fun dismissMorningBrief(): HealthV2UiState =
        copy(showMorningBrief = false, morningBriefDismissed = true)
    fun openEffortReview(workout: UnifiedWorkout): HealthV2UiState =
        if (!workout.needsReview) copy(effortReviewWorkoutIds = workout.ids) else this
    fun dismissEffortReview(): HealthV2UiState = copy(effortReviewWorkoutIds = null)
    fun selectHrvKey(key: HrvKey): HealthV2UiState = copy(selectedHrvKey = key)
    fun dismissToast(): HealthV2UiState = copy(toastMessage = null)
    fun withToast(message: String?): HealthV2UiState = copy(toastMessage = message)
}

/**
 * Turns #24's raw `accepted`/`incoming` conflict strings or JSON into human-readable labels
 * without losing the raw choice semantics.
 */
internal fun formatVaultConflictChoice(rawValue: String): String {
    val trimmed = rawValue.trim()
    if (trimmed.isEmpty()) return "Unspecified decision"
    val lower = trimmed.lowercase(Locale.US)
    when (lower) {
        "pair", "merge" -> return "Merge"
        "keep_separate", "separate", "split" -> return "Keep separate"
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

// ---- Selection-Scoped #26 HealthViewState Reducers (for HealthSession.update { ... }) ----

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
            ?: day.hrv.entries.firstOrNull { it.key.method == HrvMethod.SDNN }?.value?.toDouble()
        TrendMetricKey.HrvRmssd -> hrvKey?.let { day.hrv[it]?.toDouble() }
            ?: day.hrv.entries.firstOrNull { it.key.method == HrvMethod.RMSSD }?.value?.toDouble()
        TrendMetricKey.RestingHr -> day.restingBpm?.toDouble()
    }
}

private fun percentile(sorted: List<Double>, p: Double): Double? {
    if (sorted.isEmpty()) return null
    if (sorted.size == 1) return sorted.first()
    val index = p * (sorted.size - 1)
    val low = floor(index).toInt()
    val high = (low + 1).coerceAtMost(sorted.lastIndex)
    val fraction = index - low
    return sorted[low] + (sorted[high] - sorted[low]) * fraction
}

private fun buildDirectionalReadout(
    metric: TrendMetricKey,
    window: TrendWindow,
    latest: Double?,
    median: Double?,
    count: Int,
): String {
    if (count == 0 || latest == null) return "No vault history recorded in this ${window.label} window."
    if (median == null) return "Showing $count recorded days in this ${window.label} window."
    val delta = roundOneDecimal(latest - median)
    val sign = if (delta >= 0) "+" else ""
    val formattedDelta = if (metric == TrendMetricKey.Sleep || metric == TrendMetricKey.Strain) {
        "$sign${formatOneDecimal(delta)}"
    } else {
        "$sign${delta.toInt()}"
    }
    return "Latest sits $formattedDelta ${metric.unit} vs ${window.label} median across $count recorded days."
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

private fun roundOneDecimal(value: Double): Double = round(value * 10.0) / 10.0
private fun formatOneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)
