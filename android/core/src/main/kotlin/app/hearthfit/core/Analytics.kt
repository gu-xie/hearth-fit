package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class GenerationVariability(val rawValue: String) {
    low("low"),
    balanced("balanced"),
    high("high");

    val label: String
        get() = when (this) {
            low -> "Consistent"
            balanced -> "Balanced"
            high -> "Varied"
        }

    val summary: String
        get() = when (this) {
            low -> "Stick closely to your highest-ranked staples"
            balanced -> "Keep core lifts steady with light rotation"
            high -> "Rotate across more fitting exercise variations"
        }
}

@Serializable
data class ManualRecoveryOverride(
    val value: Int,
    @Serializable(with = InstantSerializer::class) val setAt: Instant
) {
    val isValid: Boolean
        get() {
            val refSeconds = InstantSerializer.toAppleReferenceSeconds(setAt)
            return value in 0..100 && refSeconds.isFiniteDouble() && abs(refSeconds) < 1e11
        }

    fun isActive(at: Instant): Boolean {
        return isValid && !at.isBefore(setAt) && at.secondsSince(setAt) <= 48.0 * 3600.0
    }
}

data class StrengthTrendPoint(
    val id: UUID,
    val date: Instant,
    val oneRM: Double
)

data class LiftStrengthSummary(
    val exercise: Exercise,
    val unit: WeightUnit,
    val bestOneRM: Double,
    val latestOneRM: Double,
    val bestSetLoad: Double,
    val bestSetReps: Int,
    val bestSetDate: Instant,
    val trendDelta: Double,
    val sessionCount: Int,
    val points: List<StrengthTrendPoint>
) {
    val id: Exercise
        get() = exercise
}

data class StrengthScores(
    val overall: Int,
    val byGroup: Map<TrainingGroup, Int>,
    val lifts: List<LiftStrengthSummary>
) {
    val hasData: Boolean
        get() = lifts.isNotEmpty()
}

object StrengthAnalytics {
    /**
     * Epley estimated 1RM formula with 30-rep upper clamp to keep estimates sane.
     */
    fun estimatedOneRM(load: Double, reps: Int): Double {
        if (!load.isFiniteDouble() || load <= 0.0 || reps < 1) return 0.0
        if (reps == 1) return load
        val result = load * (1.0 + min(reps, 30).toDouble() / 30.0)
        return if (result.isFiniteDouble()) result else 0.0
    }

    /**
     * Pure, deterministic, offline personal strength analytics with zero population comparison.
     * Only completed local working sets (`!isWarmup`, `load > 0`) contribute; imported workouts never do.
     */
    fun scores(history: List<TrainingSession>, unit: WeightUnit): StrengthScores {
        data class SetRecord(
            val sessionID: UUID,
            val sessionDate: Instant,
            val canonicalLoad: Double,
            val canonicalOneRM: Double,
            val displayLoad: Double,
            val displayOneRM: Double,
            val reps: Int,
            val loggedAt: Instant
        )

        data class SessionBest(
            val date: Instant,
            val canonicalOneRM: Double,
            val displayOneRM: Double
        )

        data class RankedSummary(
            val canonicalBest: Double,
            val summary: LiftStrengthSummary
        )

        val byExercise = LinkedHashMap<Exercise, MutableList<SetRecord>>()

        for (session in history) {
            if (session.finishedAt == null) continue
            val sessionUnit = session.plan.gym.unit
            for (logged in session.workingSets) {
                if (!logged.actual.load.isFiniteDouble() || logged.actual.load <= 0.0 || logged.actual.reps < 1) {
                    continue
                }
                val canonicalLoad = sessionUnit.convert(logged.actual.load, WeightUnit.lb)
                val canonicalEst = estimatedOneRM(canonicalLoad, logged.actual.reps)
                val displayLoad = sessionUnit.convert(logged.actual.load, unit)
                val displayEst = estimatedOneRM(displayLoad, logged.actual.reps)
                if (!canonicalEst.isFiniteDouble() || canonicalEst <= 0.0 ||
                    !displayEst.isFiniteDouble() || displayEst <= 0.0
                ) {
                    continue
                }
                byExercise.getOrPut(logged.exercise) { mutableListOf() }.add(
                    SetRecord(
                        sessionID = session.id,
                        sessionDate = session.startedAt,
                        canonicalLoad = canonicalLoad,
                        canonicalOneRM = canonicalEst,
                        displayLoad = displayLoad,
                        displayOneRM = displayEst,
                        reps = logged.actual.reps,
                        loggedAt = logged.loggedAt
                    )
                )
            }
        }

        val rankedSummaries = mutableListOf<RankedSummary>()
        val scoresByGroup = LinkedHashMap<TrainingGroup, MutableList<Int>>()

        for ((exercise, records) in byExercise) {
            if (records.isEmpty()) continue

            // Best single set overall in canonical .lb (tie-break to most recent).
            val bestSet = records.maxWith { lhs, rhs ->
                if (abs(lhs.canonicalOneRM - rhs.canonicalOneRM) > 1e-9) {
                    lhs.canonicalOneRM.compareTo(rhs.canonicalOneRM)
                } else {
                    lhs.loggedAt.compareTo(rhs.loggedAt)
                }
            }

            // Chronological per-session max estimated 1RM (canonical for scoring, display for presentation).
            val sessionBest = LinkedHashMap<UUID, SessionBest>()
            for (record in records) {
                val existing = sessionBest[record.sessionID]
                if (existing != null) {
                    if (record.canonicalOneRM > existing.canonicalOneRM) {
                        sessionBest[record.sessionID] = SessionBest(
                            date = existing.date,
                            canonicalOneRM = record.canonicalOneRM,
                            displayOneRM = record.displayOneRM
                        )
                    }
                } else {
                    sessionBest[record.sessionID] = SessionBest(
                        date = record.sessionDate,
                        canonicalOneRM = record.canonicalOneRM,
                        displayOneRM = record.displayOneRM
                    )
                }
            }

            val orderedSessions = sessionBest.entries.sortedWith { lhs, rhs ->
                val dateCmp = lhs.value.date.compareTo(rhs.value.date)
                if (dateCmp != 0) dateCmp
                else lhs.key.toString().uppercase().compareTo(rhs.key.toString().uppercase())
            }
            val points = orderedSessions.map { (id, best) ->
                StrengthTrendPoint(id = id, date = best.date, oneRM = best.displayOneRM)
            }

            val canonicalBest = bestSet.canonicalOneRM
            val latestSession = orderedSessions.lastOrNull()?.value
            if (!canonicalBest.isFiniteDouble() || canonicalBest <= 0.0 || latestSession == null) continue
            val canonicalLatest = latestSession.canonicalOneRM
            val sessionCount = orderedSessions.size
            val canonicalDelta: Double
            val relDelta: Double
            val displayDelta: Double
            if (sessionCount >= 2) {
                val prevSession = orderedSessions[sessionCount - 2].value
                canonicalDelta = canonicalLatest - prevSession.canonicalOneRM
                relDelta = if (prevSession.canonicalOneRM > 0.0) canonicalDelta / prevSession.canonicalOneRM else 0.0
                displayDelta = latestSession.displayOneRM - prevSession.displayOneRM
            } else {
                canonicalDelta = 0.0
                relDelta = 0.0
                displayDelta = 0.0
            }

            val trendBonus = when {
                relDelta > 1e-4 -> 10.0
                relDelta >= -1e-4 && sessionCount >= 2 -> 5.0
                else -> 0.0
            }

            val rawScore = (70.0 * (canonicalLatest / canonicalBest)) +
                min(20, sessionCount * 4).toDouble() +
                trendBonus
            val liftScore = if (rawScore.isFiniteDouble()) {
                min(100.0, max(0.0, rawScore)).swiftRounded().toInt()
            } else {
                0
            }
            scoresByGroup.getOrPut(exercise.muscle.group) { mutableListOf() }.add(liftScore)

            rankedSummaries.add(
                RankedSummary(
                    canonicalBest = canonicalBest,
                    summary = LiftStrengthSummary(
                        exercise = exercise,
                        unit = unit,
                        bestOneRM = bestSet.displayOneRM,
                        latestOneRM = latestSession.displayOneRM,
                        bestSetLoad = bestSet.displayLoad,
                        bestSetReps = bestSet.reps,
                        bestSetDate = bestSet.loggedAt,
                        trendDelta = displayDelta,
                        sessionCount = sessionCount,
                        points = points
                    )
                )
            )
        }

        val summaries = rankedSummaries
            .sortedWith { lhs, rhs ->
                if (abs(lhs.canonicalBest - rhs.canonicalBest) > 1e-9) {
                    rhs.canonicalBest.compareTo(lhs.canonicalBest)
                } else {
                    lhs.summary.exercise.rawValue.compareTo(rhs.summary.exercise.rawValue)
                }
            }
            .map { it.summary }

        val groupScores = LinkedHashMap<TrainingGroup, Int>()
        val trainedGroupScores = mutableListOf<Int>()
        for (group in TrainingGroup.entries) {
            val values = scoresByGroup[group]
            if (!values.isNullOrEmpty()) {
                val mean = (values.sum().toDouble() / values.size.toDouble()).swiftRounded().toInt()
                val clamped = min(100, max(0, mean))
                groupScores[group] = clamped
                trainedGroupScores.add(clamped)
            } else {
                groupScores[group] = 0
            }
        }

        val overall = if (trainedGroupScores.isEmpty()) {
            0
        } else {
            val mean = (trainedGroupScores.sum().toDouble() / trainedGroupScores.size.toDouble()).swiftRounded().toInt()
            min(100, max(0, mean))
        }

        return StrengthScores(overall = overall, byGroup = groupScores, lifts = summaries)
    }
}

data class CalendarDaySummary(
    val id: LocalDate,
    val dayNumber: Int,
    val inMonth: Boolean,
    val localSessions: Int,
    val importedWorkouts: Int,
    val workingSets: Int
)

object TrainingCalendar {
    /**
     * Returns aligned weekly rows (multiple of 7, respecting `weekFields.firstDayOfWeek`)
     * covering the month containing `month`. Imported Health workouts never inflate `workingSets`.
     */
    fun monthGrid(
        month: LocalDate,
        sessions: List<TrainingSession>,
        imported: List<HealthWorkout>,
        zone: ZoneId = ZoneId.systemDefault(),
        weekFields: WeekFields = WeekFields.of(Locale.getDefault())
    ): List<CalendarDaySummary> {
        val monthStart = month.withDayOfMonth(1)
        val dayCount = monthStart.lengthOfMonth()
        val lastDayOfMonth = monthStart.withDayOfMonth(dayCount)

        val firstWeekday = weekFields.firstDayOfWeek.value
        val leadingDays = ((monthStart.dayOfWeek.value - firstWeekday) + 7) % 7
        val gridStart = monthStart.minusDays(leadingDays.toLong())

        val lastWeekdayOfWeek = ((firstWeekday - 1 + 6) % 7) + 1
        val trailingDays = ((lastWeekdayOfWeek - lastDayOfMonth.dayOfWeek.value) + 7) % 7
        val totalDays = leadingDays + dayCount + trailingDays

        val localSessionCounts = HashMap<LocalDate, Int>()
        val workingSetCounts = HashMap<LocalDate, Int>()
        for (session in sessions) {
            if (session.finishedAt == null) continue
            val sessionDay = session.startedAt.atZone(zone).toLocalDate()
            localSessionCounts[sessionDay] = (localSessionCounts[sessionDay] ?: 0) + 1
            for (set in session.workingSets) {
                val setDay = set.loggedAt.atZone(zone).toLocalDate()
                workingSetCounts[setDay] = (workingSetCounts[setDay] ?: 0) + 1
            }
        }

        val importedCounts = HashMap<LocalDate, Int>()
        for (workout in HealthWorkout.visible(imported, Instant.MAX)) {
            val day = workout.startedAt.atZone(zone).toLocalDate()
            importedCounts[day] = (importedCounts[day] ?: 0) + 1
        }

        val days = ArrayList<CalendarDaySummary>(totalDays)
        for (offset in 0 until totalDays) {
            val day = gridStart.plusDays(offset.toLong())
            val inMonth = day.year == monthStart.year && day.month == monthStart.month
            days.add(
                CalendarDaySummary(
                    id = day,
                    dayNumber = day.dayOfMonth,
                    inMonth = inMonth,
                    localSessions = localSessionCounts[day] ?: 0,
                    importedWorkouts = importedCounts[day] ?: 0,
                    workingSets = workingSetCounts[day] ?: 0
                )
            )
        }
        return days
    }

    fun monthGrid(
        month: Instant,
        sessions: List<TrainingSession>,
        imported: List<HealthWorkout>,
        zone: ZoneId = ZoneId.systemDefault(),
        weekFields: WeekFields = WeekFields.of(Locale.getDefault())
    ): List<CalendarDaySummary> {
        return monthGrid(month.atZone(zone).toLocalDate(), sessions, imported, zone, weekFields)
    }

    fun monthTitle(month: LocalDate, locale: Locale = Locale.getDefault()): String {
        val formatter = DateTimeFormatter.ofPattern("LLLL yyyy", locale)
        return formatter.format(month)
    }

    fun monthTitle(
        month: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        return monthTitle(month.atZone(zone).toLocalDate(), locale)
    }
}
