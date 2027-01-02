package app.hearthfit.core

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Single tunable configuration for Today's three-ring scorecard and notable activity blocks (#91). */
object TodayScorecardConfig {
    /** Minimum duration (seconds) for an unlogged activity block to appear in Today's timeline. */
    const val notableActivityBlockMinSeconds: Double = 600.0

    /** Minimum step count for an unlogged activity block to appear in Today's timeline. */
    const val notableActivityBlockMinSteps: Int = 1_000

    /** Default sleep goal in minutes (8 hours) when none is configured. */
    const val defaultSleepGoalMinutes: Int = 480

    /** §11 readiness weights: 0.4 HRV + 0.3 RHR + 0.3 sleep. */
    const val hrvWeight: Double = 0.4
    const val rhrWeight: Double = 0.3
    const val sleepWeight: Double = 0.3

    /**
     * Derives today's strain target from today's recovery score (0–100).
     * Tunable in one place; falls back to `baselineAverageLoad` or 60.0 when recovery is unavailable.
     */
    fun strainTarget(recovery: Int?, baselineAverageLoad: Double? = null): Double {
        if (recovery == null) {
            return if (baselineAverageLoad != null && baselineAverageLoad.isFiniteDouble() && baselineAverageLoad > 0.0) {
                baselineAverageLoad
            } else {
                60.0
            }
        }
        return when {
            recovery >= 80 -> 85.0
            recovery >= 65 -> 70.0
            recovery >= 40 -> 50.0
            else -> 30.0
        }
    }
}

/** Last night's sleep summary attributed to the morning's local calendar day. */
data class TodaySleepSummary(
    val id: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val asleepMinutes: Int,
    val source: String,
    val rawSource: String? = null,
)

/** Notable non-workout activity block (e.g., an unlogged brisk walk or step burst). */
data class TodayActivityBlock(
    val id: String,
    val title: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val steps: Int? = null,
    val effort: Int? = null,
    val source: String? = null,
) {
    val durationSeconds: Double
        get() = max(0.0, endedAt.secondsSince(startedAt))
}

/** §11 readiness component inputs for Today's Recovery ring. */
data class TodayReadinessInput(
    val hrvScore: Double? = null,
    val restingHeartRateScore: Double? = null,
    val sleepScore: Double? = null,
    val canonicalFinalScore: Double? = null,
    val baselineNights: Int? = null,
    val missingReasons: List<String> = emptyList(),
    val baselineAverageLoad: Double? = null,
)

/** Live ring state: either an available reading against its target, or an explicit missing cause (never 0). */
sealed interface TodayRingState {
    data class Available(
        val value: Double,
        val target: Double,
        val progress: Double,
        val displayValue: String,
        val subtitle: String,
    ) : TodayRingState

    data class Missing(val cause: String) : TodayRingState

    val numericValue: Double?
        get() = (this as? Available)?.value

    val missingCause: String?
        get() = (this as? Missing)?.cause
}

/** Three-ring scorecard for Today (#91): Recovery, Strain, and Sleep. */
data class TodayScorecard(
    val recovery: TodayRingState,
    val strain: TodayRingState,
    val sleep: TodayRingState,
    val accumulatedStrain: Double?,
    val strainTarget: Double,
)

/** Display-only walk details. The original workout still owns strain and calories. */
data class TodayWalkSummary(
    val minutes: Int?,
    val distanceMeters: Double?,
    val averageHeartRate: Double?,
    val unit: DistanceUnit,
) {
    val title = minutes?.let { "Walk · $it min" } ?: "Walk"
    val metrics = listOfNotNull(
        distanceMeters?.takeIf { it.isFinite() && it > 0 }?.let {
            String.format(Locale.US, "%.2f %s", it / unit.metersPerUnit, unit.shortLabel)
        },
        averageHeartRate?.takeIf { it.isFinite() && it > 0 }?.let { "${it.roundToInt()} bpm" },
    ).joinToString(" · ")
}

/** One chronological completed item above "now" in Today's timeline. */
data class TodayTimelineItem(
    val id: String,
    val time: Instant,
    val endTime: Instant?,
    val kind: Kind,
    val title: String,
    val sourceName: String,
    val keyMetric: String,
    val strainContribution: Double,
    val sessionId: UUID? = null,
    val importedWorkoutId: UUID? = null,
    val activity: WeekActivity? = null,
    val walk: TodayWalkSummary? = null,
) {
    enum class Kind {
        sleep,
        hearthFitSession,
        importedWorkout,
        activityBlock,
    }
}

/** Complete Today data-layer snapshot: scorecard rings + time-ordered completed items. */
data class TodayTimelineSnapshot(
    val dayStart: Instant,
    val dayEnd: Instant,
    val now: Instant,
    val scorecard: TodayScorecard,
    val pastItems: List<TodayTimelineItem>,
    val stepsToday: Int?,
)

/** Pure, deterministic builder for Today's timeline and §11 three-ring scorecard (#91). */
object TodayTimelineBuilder {
    fun build(
        now: Instant = Instant.now(),
        sessions: List<TrainingSession> = emptyList(),
        importedWorkouts: List<HealthWorkout> = emptyList(),
        sleepSessions: List<TodaySleepSummary> = emptyList(),
        activityBlocks: List<TodayActivityBlock> = emptyList(),
        stepsToday: Int? = null,
        readiness: TodayReadinessInput? = null,
        sleepGoalMinutes: Int = TodayScorecardConfig.defaultSleepGoalMinutes,
        unit: DistanceUnit = DistanceUnit.miles,
        maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): TodayTimelineSnapshot {
        val localDay = now.atZone(zone).toLocalDate()
        val dayStart = localDay.atStartOfDay(zone).toInstant()
        val dayEnd = localDay.plusDays(1).atStartOfDay(zone).toInstant()
        val validGoal = if (sleepGoalMinutes in 360..600) sleepGoalMinutes else TodayScorecardConfig.defaultSleepGoalMinutes

        // 1. Last night's sleep belongs to today when wake time (endedAt) falls in [dayStart, dayEnd).
        val todaysSleep = sleepSessions
            .filter { it.asleepMinutes > 0 && !it.endedAt.isBefore(dayStart) && it.endedAt.isBefore(dayEnd) }
            .maxWithOrNull(compareBy<TodaySleepSummary> { it.asleepMinutes }.thenBy { it.endedAt })

        // 2. Deduplicate paired local strength sessions & imported workouts via HealthMatches.
        val visibleLimit = if (now.isAfter(dayEnd)) now else dayEnd
        val visibleImports = HealthWorkout.visible(importedWorkouts, at = visibleLimit)
        val matches = HealthMatches(sessions = sessions, imports = visibleImports)

        val todaysSessions = sessions.filter { session ->
            if (session.completed.isEmpty()) return@filter false
            val anchor = session.finishedAt ?: session.startedAt
            !anchor.isBefore(dayStart) && anchor.isBefore(dayEnd)
        }

        val todaysImports = matches.standalone.filter { workout ->
            !workout.startedAt.isBefore(dayStart) && workout.startedAt.isBefore(dayEnd)
        }

        val todaysBlocks = activityBlocks.filter { block ->
            val notable = block.durationSeconds >= TodayScorecardConfig.notableActivityBlockMinSeconds ||
                (block.steps ?: 0) >= TodayScorecardConfig.notableActivityBlockMinSteps
            notable && !block.startedAt.isBefore(dayStart) && block.startedAt.isBefore(dayEnd)
        }

        // 3. Build timeline items & accumulate §11 strain.
        val daytimeItems = ArrayList<TodayTimelineItem>()
        var totalStrain = 0.0
        var hasStrainSignal = false

        for (session in todaysSessions) {
            val rating = WorkoutAutoRater.rate(session)
            val strain = rating.strainContribution
            totalStrain += strain
            hasStrainSignal = true

            daytimeItems.add(
                TodayTimelineItem(
                    id = "session:${session.id}",
                    time = session.startedAt,
                    endTime = session.finishedAt,
                    kind = TodayTimelineItem.Kind.hearthFitSession,
                    title = session.plan.split.rawValue,
                    sourceName = "Hearth Fit",
                    keyMetric = formatSessionKeyMetric(session),
                    strainContribution = strain,
                    activity = WeekActivity.from(session.plan.split),
                    sessionId = session.id,
                    importedWorkoutId = matches.linked[session.id]?.id,
                ),
            )
        }

        for (workout in todaysImports) {
            val activity = WeekActivity.from(workout)
            val rating = workout.autoRating ?: WorkoutAutoRater.rate(workout, maxHeartRate = maxHeartRate)
            val strain = rating.strainContribution
            totalStrain += strain
            hasStrainSignal = true

            val sourceName = WorkoutSourceName.resolve(
                identifier = workout.rawSource ?: workout.source,
                hkSourceName = if (workout.rawSource != null) workout.source else null,
            )
            daytimeItems.add(
                TodayTimelineItem(
                    id = "import:${workout.id}",
                    time = workout.startedAt,
                    endTime = workout.endedAt,
                    kind = TodayTimelineItem.Kind.importedWorkout,
                    title = workout.title,
                    sourceName = sourceName,
                    keyMetric = formatImportedKeyMetric(workout, unit),
                    strainContribution = strain,
                    activity = activity,
                    walk = if (activity == WeekActivity.Rest && workout.activity != HealthWorkout.Activity.other) {
                        TodayWalkSummary((workout.duration / 60).roundToInt(), workout.distanceMeters, workout.averageHeartRate, unit)
                    } else null,
                    importedWorkoutId = workout.id,
                ),
            )
        }

        for (block in todaysBlocks) {
            val effort = (block.effort ?: 3).coerceIn(1, 10)
            val strain = WorkoutAutoRater.strainContribution(block.durationSeconds, effort)
            totalStrain += strain
            hasStrainSignal = true

            val sourceName = block.source?.let { WorkoutSourceName.resolve(it) } ?: "Activity"
            daytimeItems.add(
                TodayTimelineItem(
                    id = "block:${block.id}",
                    time = block.startedAt,
                    endTime = block.endedAt,
                    kind = TodayTimelineItem.Kind.activityBlock,
                    title = block.title,
                    sourceName = sourceName,
                    keyMetric = formatActivityBlockKeyMetric(block),
                    strainContribution = strain,
                ),
            )
        }

        if (stepsToday != null && stepsToday >= 0) {
            totalStrain += stepsToday.toDouble() / 1000.0
            hasStrainSignal = true
        }

        daytimeItems.sortWith(compareBy<TodayTimelineItem> { it.time }.thenBy { it.id })

        val pastItems = ArrayList<TodayTimelineItem>(daytimeItems.size + 1)
        if (todaysSleep != null) {
            val sourceName = WorkoutSourceName.resolve(
                identifier = todaysSleep.rawSource ?: todaysSleep.source,
                hkSourceName = if (todaysSleep.rawSource != null) todaysSleep.source else null,
            )
            pastItems.add(
                TodayTimelineItem(
                    id = "sleep:${todaysSleep.id}",
                    time = todaysSleep.startedAt,
                    endTime = todaysSleep.endedAt,
                    kind = TodayTimelineItem.Kind.sleep,
                    title = "Sleep",
                    sourceName = sourceName,
                    keyMetric = formatSleepDuration(todaysSleep.asleepMinutes),
                    strainContribution = 0.0,
                ),
            )
        }
        pastItems.addAll(daytimeItems)

        // 4. Compute three §11 scorecard rings (missing input -> Missing(cause), never 0).
        val recoveryRing = buildRecoveryRing(readiness, hasSleep = todaysSleep != null)
        val recoveryScoreInt = recoveryRing.numericValue?.swiftRounded()?.toInt()
        val strainTarget = TodayScorecardConfig.strainTarget(
            recovery = recoveryScoreInt,
            baselineAverageLoad = readiness?.baselineAverageLoad,
        )
        val strainRing = if (hasStrainSignal) {
            TodayRingState.Available(
                value = totalStrain,
                target = strainTarget,
                progress = (totalStrain / max(1.0, strainTarget)).coerceIn(0.0, 1.0),
                displayValue = String.format(Locale.US, "%.1f", totalStrain),
                subtitle = "Target ${strainTarget.swiftRounded().toInt()}",
            )
        } else {
            TodayRingState.Missing("No activity recorded yet today")
        }

        val sleepRing = if (todaysSleep != null) {
            TodayRingState.Available(
                value = todaysSleep.asleepMinutes.toDouble(),
                target = validGoal.toDouble(),
                progress = (todaysSleep.asleepMinutes.toDouble() / validGoal.toDouble()).coerceIn(0.0, 1.0),
                displayValue = formatSleepDuration(todaysSleep.asleepMinutes),
                subtitle = "Goal ${formatSleepDuration(validGoal)}",
            )
        } else {
            TodayRingState.Missing("Missing last night's sleep")
        }

        val scorecard = TodayScorecard(
            recovery = recoveryRing,
            strain = strainRing,
            sleep = sleepRing,
            accumulatedStrain = if (hasStrainSignal) totalStrain else null,
            strainTarget = strainTarget,
        )

        return TodayTimelineSnapshot(
            dayStart = dayStart,
            dayEnd = dayEnd,
            now = now,
            scorecard = scorecard,
            pastItems = pastItems,
            stepsToday = stepsToday,
        )
    }

    private fun buildRecoveryRing(
        readiness: TodayReadinessInput?,
        hasSleep: Boolean,
    ): TodayRingState {
        if (readiness == null) {
            return TodayRingState.Missing(
                if (hasSleep) "Missing HRV and resting heart rate" else "Missing sleep, HRV, and resting heart rate",
            )
        }
        if (readiness.missingReasons.isNotEmpty()) {
            return TodayRingState.Missing(readiness.missingReasons.joinToString(" · "))
        }
        if (readiness.baselineNights != null && readiness.baselineNights < 7) {
            return TodayRingState.Missing("Not enough baseline data (${readiness.baselineNights}/7 nights)")
        }
        val hrv = readiness.hrvScore?.takeIf { it.isFiniteDouble() && it in 0.0..100.0 }
            ?: return TodayRingState.Missing("Missing HRV")
        val rhr = readiness.restingHeartRateScore?.takeIf { it.isFiniteDouble() && it in 0.0..100.0 }
            ?: return TodayRingState.Missing("Missing resting heart rate")
        val sleep = readiness.sleepScore?.takeIf { it.isFiniteDouble() && it in 0.0..100.0 }
            ?: return TodayRingState.Missing("Missing sleep")

        val computed = TodayScorecardConfig.hrvWeight * hrv +
            TodayScorecardConfig.rhrWeight * rhr +
            TodayScorecardConfig.sleepWeight * sleep
        val score = (readiness.canonicalFinalScore ?: computed).coerceIn(0.0, 100.0)
        val rounded = score.swiftRounded().toInt()
        return TodayRingState.Available(
            value = rounded.toDouble(),
            target = 100.0,
            progress = rounded.toDouble() / 100.0,
            displayValue = rounded.toString(),
            subtitle = "Recovery",
        )
    }

    private fun formatSleepDuration(minutes: Int): String {
        val clamped = max(0, minutes)
        val h = clamped / 60
        val m = clamped % 60
        if (h == 0) return "${m}m"
        return if (m == 0) "${h}h" else "${h}h ${m}m"
    }

    private fun formatDurationMinutes(seconds: Double): String {
        if (!seconds.isFiniteDouble() || seconds < 60.0) return "<1 min"
        val mins = (seconds / 60.0).toInt()
        if (mins < 60) return "$mins min"
        return if (mins % 60 == 0) "${mins / 60} hr" else "${mins / 60}h ${mins % 60}m"
    }

    private fun formatSessionKeyMetric(session: TrainingSession): String {
        val workSets = session.workingSets
        val setCount = if (workSets.isEmpty()) session.completed.size else workSets.size
        val setLabel = "$setCount ${if (setCount == 1) "set" else "sets"}"
        val volume = workSets.sumOf { set ->
            val factor = if (set.exercise.perHand) 2.0 else 1.0
            set.actual.load * set.actual.reps.toDouble() * factor
        }
        val parts = mutableListOf(setLabel)
        if (volume > 0.0) {
            parts.add("${volume.swiftRounded().toInt()} ${session.plan.gym.unit.rawValue}")
        }
        parts.add(formatDurationMinutes(session.elapsed))
        return parts.joinToString(" · ")
    }

    private fun formatImportedKeyMetric(workout: HealthWorkout, unit: DistanceUnit): String {
        val parts = mutableListOf<String>()
        val meters = workout.distanceMeters
        if (meters != null && meters.isFiniteDouble() && meters > 0.0) {
            val converted = meters / unit.metersPerUnit
            parts.add(String.format(Locale.US, "%.2f %s", converted, unit.shortLabel))
        }
        parts.add(formatDurationMinutes(workout.duration))
        return parts.joinToString(" · ")
    }

    private fun formatActivityBlockKeyMetric(block: TodayActivityBlock): String {
        val parts = mutableListOf(formatDurationMinutes(block.durationSeconds))
        if (block.steps != null && block.steps > 0) {
            parts.add("${block.steps} steps")
        }
        return parts.joinToString(" · ")
    }
}
