package app.hearthfit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

/** Single tunable configuration for Week day classification and next-day suggestion (#92). */
object WeekClassifierConfig {
    /** Minimum share of the day's §11 strain required for a pure Strength or Cardio classification. */
    const val dominantShareThreshold: Double = 0.60

    /** Maximum active minutes (with no workout) for a day to classify as Rest. */
    const val restMaxActiveMinutes: Double = 20.0

    /** Minimum strength §11 strain to qualify as a full Strength day (below this -> Light when active). */
    const val minimumStrengthStrain: Double = 15.0

    /** Minimum cardio §11 strain to qualify as a full Cardio day (below this -> Light when active, e.g., walk-only). */
    const val minimumCardioStrain: Double = 25.0

    /** Recovery threshold below which tomorrow's suggestion always recommends Rest. */
    const val lowRecoveryRestThreshold: Int = 40

    /** Number of trailing calendar days inspected for the alternation pattern. */
    const val patternLookbackDays: Int = 14

    /** Approximate active minutes credited per 1,000 steps when no explicit active-minutes reading exists. */
    const val estimatedActiveMinutesPer1000Steps: Double = 10.0
}

enum class WeekDayActivityType(val label: String, val symbol: String) {
    strength("Strength", "dumbbell.fill"),
    cardio("Cardio", "figure.run"),
    mixed("Mixed", "bolt.fill"),
    light("Light", "figure.walk"),
    rest("Rest", "moon.zzz");

    /** Any non-rest day counts as active (including Light days). */
    val isActive: Boolean get() = this != rest
}

enum class NextDaySuggestionKind(val label: String) {
    strength("Strength"),
    cardio("Cardio"),
    rest("Rest"),
}

data class NextDaySuggestion(
    val kind: NextDaySuggestionKind,
    val reason: String,
    val isLowRecoveryOverride: Boolean,
    val suggestedSplit: Split? = null,
)

/** Optional per-day passive metrics (steps, active minutes, recovery) keyed by [LocalDate]. */
data class WeekDayPassiveMetrics(
    val steps: Int? = null,
    val activeMinutes: Double? = null,
    val recoveryScore: Int? = null,
)

/** Classified calendar day with §11 strength vs. cardio strain split and ring fill progress. */
data class WeekDayClassification(
    val date: LocalDate,
    val type: WeekDayActivityType,
    val isFuture: Boolean,
    val strengthStrain: Double,
    val cardioStrain: Double,
    val totalStrain: Double,
    val strainTarget: Double,
    val activeMinutes: Double,
    val workoutCount: Int,
) {
    val isActive: Boolean get() = !isFuture && type.isActive

    val strengthShare: Double
        get() = if (totalStrain > 0.0) (strengthStrain / totalStrain).coerceIn(0.0, 1.0) else 0.0

    val cardioShare: Double
        get() = if (totalStrain > 0.0) (cardioStrain / totalStrain).coerceIn(0.0, 1.0) else 0.0

    val ringProgress: Double
        get() = if (strainTarget > 0.0) (totalStrain / strainTarget).coerceIn(0.0, 1.0) else 0.0
}

/** Summary of a classified multi-day window (e.g., 7-day Week view or 8-week history) plus tomorrow's suggestion. */
data class WeekClassificationSummary(
    val days: List<WeekDayClassification>,
    val activeDaysCount: Int,
    val nextDaySuggestion: NextDaySuggestion,
) {
    val activeDaysLabel: String
        get() = "$activeDaysCount active ${if (activeDaysCount == 1) "day" else "days"}"
}

/**
 * Pure, fast (< 300 ms for 8 weeks) Week day classifier & next-day suggestion engine (#92).
 * Reuses #93 [WorkoutAutoRater] and §11 strain formulas without duplicating them.
 */
object WeekClassifier {
    /** Classifies a single calendar day from its §11 strength & cardio strain components. */
    fun classifyDay(
        date: LocalDate,
        sessions: List<TrainingSession> = emptyList(),
        importedWorkouts: List<HealthWorkout> = emptyList(),
        passive: WeekDayPassiveMetrics = WeekDayPassiveMetrics(),
        isFuture: Boolean = false,
        maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): WeekDayClassification {
        val strainTarget = TodayScorecardConfig.strainTarget(passive.recoveryScore)
        if (isFuture) {
            return WeekDayClassification(
                date = date,
                type = WeekDayActivityType.rest,
                isFuture = true,
                strengthStrain = 0.0,
                cardioStrain = 0.0,
                totalStrain = 0.0,
                strainTarget = strainTarget,
                activeMinutes = 0.0,
                workoutCount = 0,
            )
        }

        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val visibleLimit = if (now.isAfter(dayEnd)) now else dayEnd
        val visibleImports = HealthWorkout.visible(importedWorkouts, at = visibleLimit)
        val matches = HealthMatches(sessions = sessions, imports = visibleImports)

        var strengthStrain = 0.0
        var cardioStrain = 0.0
        var workoutMinutes = 0.0
        var workoutCount = 0

        for (session in sessions) {
            if (session.completed.isEmpty()) continue
            val rating = WorkoutAutoRater.rate(session)
            strengthStrain += rating.strainContribution
            workoutMinutes += max(0.0, session.elapsed / 60.0)
            workoutCount += 1
        }

        for (workout in matches.standalone) {
            val rating = workout.autoRating ?: WorkoutAutoRater.rate(workout, maxHeartRate = maxHeartRate)
            val isStrengthImport = workout.activity == HealthWorkout.Activity.strength ||
                workout.activity == HealthWorkout.Activity.core ||
                workout.review?.focusTitle != null
            if (isStrengthImport) {
                strengthStrain += rating.strainContribution
            } else {
                cardioStrain += rating.strainContribution
            }
            workoutMinutes += max(0.0, workout.duration / 60.0)
            workoutCount += 1
        }

        val stepStrain = max(0, passive.steps ?: 0).toDouble() / 1000.0
        cardioStrain += stepStrain

        val totalStrain = strengthStrain + cardioStrain
        val stepMinutes = max(0, passive.steps ?: 0).toDouble() / 1000.0 *
            WeekClassifierConfig.estimatedActiveMinutesPer1000Steps
        val activeMinutes = max(workoutMinutes, passive.activeMinutes ?: max(workoutMinutes, stepMinutes))

        val type = determineType(
            strengthStrain = strengthStrain,
            cardioStrain = cardioStrain,
            totalStrain = totalStrain,
            workoutCount = workoutCount,
            activeMinutes = activeMinutes,
        )

        return WeekDayClassification(
            date = date,
            type = type,
            isFuture = false,
            strengthStrain = strengthStrain,
            cardioStrain = cardioStrain,
            totalStrain = totalStrain,
            strainTarget = strainTarget,
            activeMinutes = activeMinutes,
            workoutCount = workoutCount,
        )
    }

    /**
     * Classifies an arbitrary calendar window (`dayCount`, e.g., 7 days for Week view or 56 days for 8 weeks)
     * in `O(N + D)` time and computes active-days count + next-day suggestion.
     */
    fun classifyRange(
        startDay: LocalDate,
        dayCount: Int,
        today: LocalDate,
        sessions: List<TrainingSession> = emptyList(),
        importedWorkouts: List<HealthWorkout> = emptyList(),
        passiveByDay: Map<LocalDate, WeekDayPassiveMetrics> = emptyMap(),
        todayRecovery: Int? = null,
        preferredNextSplit: Split? = null,
        maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): WeekClassificationSummary {
        val count = max(1, dayCount)
        val lookbackStart = today.minusDays((WeekClassifierConfig.patternLookbackDays - 1).toLong())
        val earliestDay = if (startDay.isBefore(lookbackStart)) startDay else lookbackStart
        val requestedEndDay = startDay.plusDays(count.toLong())
        val latestDay = if (requestedEndDay.isAfter(today.plusDays(1))) requestedEndDay else today.plusDays(1)

        val earliestInstant = earliestDay.atStartOfDay(zone).toInstant()
        val latestInstant = latestDay.atStartOfDay(zone).toInstant()

        val visibleImports = HealthWorkout.visible(importedWorkouts, at = latestInstant)
        val matches = HealthMatches(sessions = sessions, imports = visibleImports)

        val sessionsByDay = HashMap<LocalDate, MutableList<TrainingSession>>()
        for (session in sessions) {
            if (session.completed.isEmpty()) continue
            val anchor = session.finishedAt ?: session.startedAt
            if (anchor.isBefore(earliestInstant) || !anchor.isBefore(latestInstant)) continue
            val day = anchor.atZone(zone).toLocalDate()
            sessionsByDay.getOrPut(day) { mutableListOf() }.add(session)
        }

        val importsByDay = HashMap<LocalDate, MutableList<HealthWorkout>>()
        for (workout in matches.standalone) {
            if (workout.startedAt.isBefore(earliestInstant) || !workout.startedAt.isBefore(latestInstant)) continue
            val day = workout.startedAt.atZone(zone).toLocalDate()
            importsByDay.getOrPut(day) { mutableListOf() }.add(workout)
        }

        fun buildDay(day: LocalDate): WeekDayClassification {
            val isFuture = day.isAfter(today)
            val passive = passiveByDay[day] ?: WeekDayPassiveMetrics()
            val strainTarget = TodayScorecardConfig.strainTarget(passive.recoveryScore)
            if (isFuture) {
                return WeekDayClassification(
                    date = day,
                    type = WeekDayActivityType.rest,
                    isFuture = true,
                    strengthStrain = 0.0,
                    cardioStrain = 0.0,
                    totalStrain = 0.0,
                    strainTarget = strainTarget,
                    activeMinutes = 0.0,
                    workoutCount = 0,
                )
            }
            var strengthStrain = 0.0
            var cardioStrain = 0.0
            var workoutMinutes = 0.0
            var workoutCount = 0

            for (session in sessionsByDay[day].orEmpty()) {
                val rating = WorkoutAutoRater.rate(session)
                strengthStrain += rating.strainContribution
                workoutMinutes += max(0.0, session.elapsed / 60.0)
                workoutCount += 1
            }
            for (workout in importsByDay[day].orEmpty()) {
                val rating = workout.autoRating ?: WorkoutAutoRater.rate(workout, maxHeartRate = maxHeartRate)
                val isStrengthImport = workout.activity == HealthWorkout.Activity.strength ||
                    workout.activity == HealthWorkout.Activity.core ||
                    workout.review?.focusTitle != null
                if (isStrengthImport) {
                    strengthStrain += rating.strainContribution
                } else {
                    cardioStrain += rating.strainContribution
                }
                workoutMinutes += max(0.0, workout.duration / 60.0)
                workoutCount += 1
            }

            val stepStrain = max(0, passive.steps ?: 0).toDouble() / 1000.0
            cardioStrain += stepStrain
            val totalStrain = strengthStrain + cardioStrain
            val stepMinutes = max(0, passive.steps ?: 0).toDouble() / 1000.0 *
                WeekClassifierConfig.estimatedActiveMinutesPer1000Steps
            val activeMinutes = max(workoutMinutes, passive.activeMinutes ?: max(workoutMinutes, stepMinutes))

            val type = determineType(
                strengthStrain = strengthStrain,
                cardioStrain = cardioStrain,
                totalStrain = totalStrain,
                workoutCount = workoutCount,
                activeMinutes = activeMinutes,
            )
            return WeekDayClassification(
                date = day,
                type = type,
                isFuture = false,
                strengthStrain = strengthStrain,
                cardioStrain = cardioStrain,
                totalStrain = totalStrain,
                strainTarget = strainTarget,
                activeMinutes = activeMinutes,
                workoutCount = workoutCount,
            )
        }

        val cache = HashMap<LocalDate, WeekDayClassification>(count + WeekClassifierConfig.patternLookbackDays)
        val requestedDays = List(count) { offset ->
            val day = startDay.plusDays(offset.toLong())
            cache.getOrPut(day) { buildDay(day) }
        }
        val lookbackDays = List(WeekClassifierConfig.patternLookbackDays) { offset ->
            val day = lookbackStart.plusDays(offset.toLong())
            cache.getOrPut(day) { buildDay(day) }
        }

        val effectiveRecovery = todayRecovery ?: passiveByDay[today]?.recoveryScore
        val suggestion = suggestNextDay(
            recentDays = lookbackDays,
            todayRecovery = effectiveRecovery,
            preferredNextSplit = preferredNextSplit,
        )
        val activeCount = requestedDays.count { it.isActive }

        return WeekClassificationSummary(
            days = requestedDays,
            activeDaysCount = activeCount,
            nextDaySuggestion = suggestion,
        )
    }

    /**
     * Suggests tomorrow's activity type (`strength`, `cardio`, or `rest`) from the
     * last 14 days' alternation pattern and today's recovery (rest if recovery < 40).
     */
    fun suggestNextDay(
        recentDays: List<WeekDayClassification>,
        todayRecovery: Int?,
        preferredNextSplit: Split? = null,
    ): NextDaySuggestion {
        if (todayRecovery != null && todayRecovery < WeekClassifierConfig.lowRecoveryRestThreshold) {
            return NextDaySuggestion(
                kind = NextDaySuggestionKind.rest,
                reason = "Recovery is $todayRecovery (below ${WeekClassifierConfig.lowRecoveryRestThreshold}) — take a rest day.",
                isLowRecoveryOverride = true,
                suggestedSplit = null,
            )
        }

        val history = recentDays.filter { !it.isFuture }.takeLast(WeekClassifierConfig.patternLookbackDays)
        val latest = history.lastOrNull() ?: return NextDaySuggestion(
            kind = NextDaySuggestionKind.strength,
            reason = "Ready for your next strength session.",
            isLowRecoveryOverride = false,
            suggestedSplit = preferredNextSplit,
        )

        fun bucket(type: WeekDayActivityType): NextDaySuggestionKind = when (type) {
            WeekDayActivityType.strength, WeekDayActivityType.mixed -> NextDaySuggestionKind.strength
            WeekDayActivityType.cardio -> NextDaySuggestionKind.cardio
            WeekDayActivityType.rest, WeekDayActivityType.light -> NextDaySuggestionKind.rest
        }

        val seq = history.map { bucket(it.type) }
        val todayBucket = seq.last()

        val transitions = LinkedHashMap<NextDaySuggestionKind, Int>()
        if (seq.size >= 2) {
            for (i in 0 until seq.size - 1) {
                if (seq[i] == todayBucket) {
                    val next = seq[i + 1]
                    transitions[next] = (transitions[next] ?: 0) + 1
                }
            }
        }

        val order = listOf(NextDaySuggestionKind.rest, NextDaySuggestionKind.cardio, NextDaySuggestionKind.strength)
        val bestEntry = transitions.entries.maxWithOrNull(
            compareBy<Map.Entry<NextDaySuggestionKind, Int>> { it.value }
                .thenBy { order.indexOf(it.key) },
        )
        if (bestEntry != null && bestEntry.value > 0) {
            val bestNext = bestEntry.key
            return NextDaySuggestion(
                kind = bestNext,
                reason = "Follows your recent 14-day training rhythm.",
                isLowRecoveryOverride = false,
                suggestedSplit = if (bestNext == NextDaySuggestionKind.strength) preferredNextSplit else null,
            )
        }

        val hasCardioInWindow = NextDaySuggestionKind.cardio in seq
        val activeStreak = history.asReversed().takeWhile { it.type != WeekDayActivityType.rest }.size
        val fallbackKind = when (latest.type) {
            WeekDayActivityType.strength -> when {
                hasCardioInWindow -> NextDaySuggestionKind.cardio
                activeStreak >= 2 -> NextDaySuggestionKind.rest
                else -> NextDaySuggestionKind.strength
            }
            WeekDayActivityType.cardio -> NextDaySuggestionKind.strength
            WeekDayActivityType.mixed -> NextDaySuggestionKind.rest
            WeekDayActivityType.rest, WeekDayActivityType.light -> {
                val lastSubstantive = history.asReversed().firstOrNull {
                    it.type == WeekDayActivityType.strength || it.type == WeekDayActivityType.cardio
                }?.type
                if (lastSubstantive == WeekDayActivityType.strength && hasCardioInWindow) {
                    NextDaySuggestionKind.cardio
                } else {
                    NextDaySuggestionKind.strength
                }
            }
        }

        return NextDaySuggestion(
            kind = fallbackKind,
            reason = "Alternates with your recent training.",
            isLowRecoveryOverride = false,
            suggestedSplit = if (fallbackKind == NextDaySuggestionKind.strength) preferredNextSplit else null,
        )
    }

    private fun determineType(
        strengthStrain: Double,
        cardioStrain: Double,
        totalStrain: Double,
        workoutCount: Int,
        activeMinutes: Double,
    ): WeekDayActivityType {
        if (workoutCount == 0 && activeMinutes < WeekClassifierConfig.restMaxActiveMinutes) {
            return WeekDayActivityType.rest
        }

        val hasStrength = strengthStrain > 0.0
        val hasCardio = cardioStrain > 0.0
        val strengthShare = if (totalStrain > 0.0) strengthStrain / totalStrain else 0.0
        val cardioShare = if (totalStrain > 0.0) cardioStrain / totalStrain else 0.0

        if (strengthShare >= WeekClassifierConfig.dominantShareThreshold &&
            strengthStrain >= WeekClassifierConfig.minimumStrengthStrain
        ) {
            return WeekDayActivityType.strength
        }

        if (cardioShare >= WeekClassifierConfig.dominantShareThreshold &&
            cardioStrain >= WeekClassifierConfig.minimumCardioStrain
        ) {
            return WeekDayActivityType.cardio
        }

        if (hasStrength && hasCardio &&
            strengthShare < WeekClassifierConfig.dominantShareThreshold &&
            cardioShare < WeekClassifierConfig.dominantShareThreshold &&
            totalStrain >= WeekClassifierConfig.minimumStrengthStrain
        ) {
            return WeekDayActivityType.mixed
        }

        return WeekDayActivityType.light
    }
}
