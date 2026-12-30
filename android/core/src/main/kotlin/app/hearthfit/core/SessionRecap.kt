package app.hearthfit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SessionMilestone(
    val id: String,
    val kind: Kind,
    val title: String,
    val detail: String,
    val exercise: Exercise?,
    val group: TrainingGroup?
) {
    enum class Kind {
        e1rmPR,
        loadPR,
        repPR,
        firstBaseline,
        unlockedProgress,
        weeklyGoalHit,
        streak
    }
}

data class SessionLiftGrowth(
    val exercise: Exercise,
    val headline: String,
    val deltaLabel: String,
    val improved: Boolean
) {
    val id: Exercise
        get() = exercise
}

data class GroupGoalProgress(
    val group: TrainingGroup,
    val beforeSets: Int,
    val afterSets: Int,
    val goalSets: Int
) {
    val id: TrainingGroup
        get() = group

    val hitThisSession: Boolean
        get() = beforeSets < goalSets && afterSets >= goalSets

    val metGoal: Boolean
        get() = afterSets >= goalSets
}

data class SessionRecap(
    val unit: WeightUnit,
    val workoutNumber: Int,
    val weeklyStreak: Int,
    val workingSets: Int,
    val totalReps: Int,
    val totalVolume: Double,
    val volumeDeltaPercent: Double?,
    val strengthScoreBefore: Int,
    val strengthScoreAfter: Int,
    val strengthScoreDelta: Int?,
    val milestones: List<SessionMilestone>,
    val liftGrowth: List<SessionLiftGrowth>,
    val groupProgress: List<GroupGoalProgress>,
    val stimulatedMuscles: List<String>,
    val adaptationNote: String
) {
    val headlineReward: String
        get() {
            val prCount = milestones.count {
                it.kind == SessionMilestone.Kind.e1rmPR ||
                    it.kind == SessionMilestone.Kind.loadPR ||
                    it.kind == SessionMilestone.Kind.repPR
            }
            if (prCount > 0) {
                return "$prCount Personal ${if (prCount == 1) "Record" else "Records"} \u00B7 Workout #$workoutNumber"
            }
            if (milestones.any { it.kind == SessionMilestone.Kind.unlockedProgress }) {
                return "Weight Increase Unlocked \u00B7 Workout #$workoutNumber"
            }
            if (milestones.any { it.kind == SessionMilestone.Kind.weeklyGoalHit }) {
                return "Weekly Target Hit \u00B7 Workout #$workoutNumber"
            }
            if (weeklyStreak >= 2) {
                return "$weeklyStreak-Week Streak \u00B7 Workout #$workoutNumber"
            }
            return "Workout #$workoutNumber complete"
        }

    companion object {
        fun build(
            session: TrainingSession,
            log: TrainingLog,
            at: Instant = Instant.now(),
            zone: ZoneId = ZoneId.systemDefault(),
            weekFields: WeekFields = WeekFields.of(Locale.getDefault())
        ): SessionRecap {
            val unit = session.plan.gym.unit

            // Chronological isolation guarantees Journal recaps never see future sessions.
            // Preserve recorded log.history order (newest-first) when startedAt ties.
            val sessionIndex = log.history.indexOfFirst { it.id == session.id }.takeIf { it >= 0 }
            val orderedPrior = log.history.withIndex()
                .filter { (offset, prior) ->
                    if (prior.id == session.id || prior.finishedAt == null) return@filter false
                    when {
                        prior.startedAt.isBefore(session.startedAt) -> true
                        prior.startedAt == session.startedAt -> sessionIndex?.let { offset > it } ?: true
                        else -> false
                    }
                }
                .sortedWith { lhs, rhs ->
                    val cmp = rhs.value.startedAt.compareTo(lhs.value.startedAt)
                    if (cmp != 0) cmp else lhs.index.compareTo(rhs.index)
                }
            val priorHistory = orderedPrior.map { it.value }

            var evaluatedSession = session
            if (evaluatedSession.finishedAt == null && evaluatedSession.completed.isNotEmpty()) {
                val finishAt = if (at.isAfter(evaluatedSession.startedAt)) at else evaluatedSession.startedAt
                evaluatedSession = try {
                    evaluatedSession.finishing(finishAt)
                } catch (_: TrainingException) {
                    evaluatedSession
                }
            }

            val afterHistory: List<TrainingSession> = if (evaluatedSession.finishedAt != null) {
                val evaluatedEntry = IndexedValue(sessionIndex ?: -1, evaluatedSession)
                (orderedPrior + evaluatedEntry)
                    .sortedWith { lhs, rhs ->
                        val cmp = rhs.value.startedAt.compareTo(lhs.value.startedAt)
                        if (cmp != 0) cmp else lhs.index.compareTo(rhs.index)
                    }
                    .map { it.value }
            } else {
                priorHistory
            }

            val workSets = evaluatedSession.workingSets
            val totalReps = workSets.sumOf { max(0, it.actual.reps) }
            val totalVolume = displayVolume(evaluatedSession)
            val thisCanonicalVolume = canonicalVolume(evaluatedSession)

            val volumeDeltaPercent: Double? = run {
                if (thisCanonicalVolume <= 0.0) return@run null
                for (prior in priorHistory) {
                    if (prior.plan.split != evaluatedSession.plan.split) continue
                    val priorVol = canonicalVolume(prior)
                    if (priorVol > 0.0) {
                        val delta = ((thisCanonicalVolume - priorVol) / priorVol) * 100.0
                        return@run if (delta.isFiniteDouble()) delta else null
                    }
                }
                null
            }

            // Preserve plan order for performed exercises, appending any fallback extras.
            val performedSet = workSets.map { it.exercise }.toSet()
            val orderedExercises = evaluatedSession.plan.lifts
                .map { it.exercise }
                .filter { it in performedSet }
                .toMutableList()
            for (logged in workSets) {
                if (logged.exercise !in orderedExercises) {
                    orderedExercises.add(logged.exercise)
                }
            }

            val prMilestones = mutableListOf<SessionMilestone>()
            val baselineCandidates = mutableListOf<SessionMilestone>()
            val growthEntries = mutableListOf<SessionLiftGrowth>()

            for (exercise in orderedExercises) {
                val thisExerciseSets = workSets.filter { it.exercise == exercise && it.actual.reps >= 1 }
                if (thisExerciseSets.isEmpty()) continue
                val thisWeighted = thisExerciseSets.filter { it.actual.load.isFiniteDouble() && it.actual.load > 0.0 }

                if (thisWeighted.isNotEmpty()) {
                    val thisBestE1RM = thisWeighted.maxOf {
                        StrengthAnalytics.estimatedOneRM(
                            unit.convert(it.actual.load, WeightUnit.lb),
                            it.actual.reps
                        )
                    }
                    val thisMaxLoad = thisWeighted.maxOf { unit.convert(it.actual.load, WeightUnit.lb) }

                    var priorBestE1RM = 0.0
                    var priorMaxLoad = 0.0
                    var hasPriorWeighted = false
                    var mostRecentPriorBestE1RM: Double? = null

                    for (prior in priorHistory) {
                        val priorUnit = prior.plan.gym.unit
                        val priorWeighted = prior.workingSets.filter {
                            it.exercise == exercise &&
                                it.actual.load.isFiniteDouble() &&
                                it.actual.load > 0.0 &&
                                it.actual.reps >= 1
                        }
                        if (priorWeighted.isEmpty()) continue
                        hasPriorWeighted = true
                        var sessionBestE1RM = 0.0
                        for (set in priorWeighted) {
                            val canonicalLoad = priorUnit.convert(set.actual.load, WeightUnit.lb)
                            val est = StrengthAnalytics.estimatedOneRM(canonicalLoad, set.actual.reps)
                            if (canonicalLoad > priorMaxLoad) priorMaxLoad = canonicalLoad
                            if (est > sessionBestE1RM) sessionBestE1RM = est
                            if (est > priorBestE1RM) priorBestE1RM = est
                        }
                        if (mostRecentPriorBestE1RM == null) {
                            mostRecentPriorBestE1RM = sessionBestE1RM
                        }
                    }

                    if (hasPriorWeighted) {
                        if (thisBestE1RM > priorBestE1RM + 1e-6) {
                            val newDisplay = WeightUnit.lb.convert(thisBestE1RM, unit)
                            val oldDisplay = WeightUnit.lb.convert(priorBestE1RM, unit)
                            val deltaDisplay = max(0.0, newDisplay - oldDisplay)
                            prMilestones.add(
                                SessionMilestone(
                                    id = "e1rmPR.${exercise.rawValue}",
                                    kind = SessionMilestone.Kind.e1rmPR,
                                    title = "New e1RM PR \u00B7 ${exercise.title}",
                                    detail = "${formatMeasure(newDisplay)} ${unit.rawValue} e1RM (+${formatDelta(deltaDisplay)} ${unit.rawValue})",
                                    exercise = exercise,
                                    group = exercise.muscle.group
                                )
                            )
                        } else if (thisMaxLoad > priorMaxLoad + 1e-6) {
                            val newDisplay = WeightUnit.lb.convert(thisMaxLoad, unit)
                            val oldDisplay = WeightUnit.lb.convert(priorMaxLoad, unit)
                            val deltaDisplay = max(0.0, newDisplay - oldDisplay)
                            prMilestones.add(
                                SessionMilestone(
                                    id = "loadPR.${exercise.rawValue}",
                                    kind = SessionMilestone.Kind.loadPR,
                                    title = "Heaviest load PR \u00B7 ${exercise.title}",
                                    detail = "${newDisplay.formatLoadLabel()} ${unit.rawValue} (+${formatDelta(deltaDisplay)} ${unit.rawValue})",
                                    exercise = exercise,
                                    group = exercise.muscle.group
                                )
                            )
                        }

                        val prevBest = mostRecentPriorBestE1RM
                        if (prevBest != null && prevBest > 0.0 && abs(thisBestE1RM - prevBest) > 1e-6) {
                            val prevDisplay = WeightUnit.lb.convert(prevBest, unit)
                            val newDisplay = WeightUnit.lb.convert(thisBestE1RM, unit)
                            val diffDisplay = newDisplay - prevDisplay
                            val pct = ((thisBestE1RM - prevBest) / prevBest) * 100.0
                            val sign = if (thisBestE1RM > prevBest) "+" else "-"
                            growthEntries.add(
                                SessionLiftGrowth(
                                    exercise = exercise,
                                    headline = "e1RM ${formatMeasure(prevDisplay)} \u2192 ${formatMeasure(newDisplay)} ${unit.rawValue}",
                                    deltaLabel = "$sign${formatDelta(abs(diffDisplay))} ${unit.rawValue} ($sign${formatPercent(abs(pct))}%)",
                                    improved = thisBestE1RM > prevBest
                                )
                            )
                        }
                    } else {
                        val displayE1RM = WeightUnit.lb.convert(thisBestE1RM, unit)
                        baselineCandidates.add(
                            SessionMilestone(
                                id = "baseline.${exercise.rawValue}",
                                kind = SessionMilestone.Kind.firstBaseline,
                                title = "Baseline set \u00B7 ${exercise.title}",
                                detail = "${formatMeasure(displayE1RM)} ${unit.rawValue} e1RM logged",
                                exercise = exercise,
                                group = exercise.muscle.group
                            )
                        )
                    }
                } else {
                    val thisMaxReps = thisExerciseSets.maxOfOrNull { it.actual.reps } ?: 0
                    val thisTotalReps = thisExerciseSets.sumOf { it.actual.reps }

                    var priorMaxReps = 0
                    var hasPriorBW = false
                    var mostRecentPriorTotalReps: Int? = null

                    for (prior in priorHistory) {
                        val priorBW = prior.workingSets.filter {
                            it.exercise == exercise && it.actual.load == 0.0 && it.actual.reps >= 1
                        }
                        if (priorBW.isEmpty()) continue
                        hasPriorBW = true
                        var sessionTotal = 0
                        for (set in priorBW) {
                            sessionTotal += set.actual.reps
                            if (set.actual.reps > priorMaxReps) {
                                priorMaxReps = set.actual.reps
                            }
                        }
                        if (mostRecentPriorTotalReps == null) {
                            mostRecentPriorTotalReps = sessionTotal
                        }
                    }

                    if (hasPriorBW && thisMaxReps > priorMaxReps) {
                        val delta = thisMaxReps - priorMaxReps
                        prMilestones.add(
                            SessionMilestone(
                                id = "repPR.${exercise.rawValue}",
                                kind = SessionMilestone.Kind.repPR,
                                title = "Rep PR \u00B7 ${exercise.title}",
                                detail = "$thisMaxReps reps (+$delta vs best)",
                                exercise = exercise,
                                group = exercise.muscle.group
                            )
                        )
                    }

                    val prevTotal = mostRecentPriorTotalReps
                    if (prevTotal != null && thisTotalReps != prevTotal) {
                        val diff = thisTotalReps - prevTotal
                        val sign = if (diff > 0) "+" else ""
                        growthEntries.add(
                            SessionLiftGrowth(
                                exercise = exercise,
                                headline = "$prevTotal \u2192 $thisTotalReps reps",
                                deltaLabel = "$sign$diff ${if (abs(diff) == 1) "rep" else "reps"}",
                                improved = diff > 0
                            )
                        )
                    }
                }
            }

            // Keep up to two baselines, preferring heavy barbell lifts first.
            val orderedBaselines = baselineCandidates
                .sortedByDescending { it.exercise?.heavy == true }
                .take(2)

            // Check unlocked next-session weight increases on the post-session history snapshot.
            val beforeLog = log.isolating(priorHistory)
            val afterLog = log.isolating(afterHistory)
            val evalDate = evaluatedSession.finishedAt ?: at
            val unlockedMilestones = mutableListOf<SessionMilestone>()
            if (evaluatedSession.finishedAt != null) {
                for (exercise in orderedExercises) {
                    if (evaluatedSession.plan.gym.range(exercise) == null) continue
                    val hasWeighted = workSets.any {
                        it.exercise == exercise && it.actual.load.isFiniteDouble() && it.actual.load > 0.0
                    }
                    if (!hasWeighted) continue
                    val suggestion = afterLog.suggestion(
                        lift = exercise,
                        gym = evaluatedSession.plan.gym,
                        light = false,
                        at = evalDate
                    )
                    if (suggestion != null && suggestion.change == WeightSuggestion.Change.progress) {
                        val nextLoad = suggestion.load ?: continue
                        unlockedMilestones.add(
                            SessionMilestone(
                                id = "unlock.${exercise.rawValue}",
                                kind = SessionMilestone.Kind.unlockedProgress,
                                title = "Step up unlocked \u00B7 ${exercise.title}",
                                detail = "Next session ready for ${nextLoad.formatLoadLabel()} ${unit.rawValue}",
                                exercise = exercise,
                                group = exercise.muscle.group
                            )
                        )
                    }
                }
            }

            val beforeScores = StrengthAnalytics.scores(priorHistory, unit)
            val afterScores = StrengthAnalytics.scores(afterHistory, unit)

            // Weekly muscle-group target progress using the week of the session.
            val weekBefore = TrainingWeek(beforeLog, evaluatedSession.startedAt, zone, weekFields)
            val weekAfter = TrainingWeek(afterLog, evaluatedSession.startedAt, zone, weekFields)
            val sessionGroups = workSets.map { it.exercise.muscle.group }.toSet()
            val groupProgress = mutableListOf<GroupGoalProgress>()
            val goalMilestones = mutableListOf<SessionMilestone>()
            for (group in TrainingGroup.splitGroups) {
                if (group !in sessionGroups) continue
                val entry = GroupGoalProgress(
                    group = group,
                    beforeSets = weekBefore.totals[group] ?: 0,
                    afterSets = weekAfter.totals[group] ?: 0,
                    goalSets = log.weeklyGoal[group] ?: 12
                )
                groupProgress.add(entry)
                if (entry.hitThisSession) {
                    goalMilestones.add(
                        SessionMilestone(
                            id = "goal.${group.rawValue}",
                            kind = SessionMilestone.Kind.weeklyGoalHit,
                            title = "${group.rawValue} weekly target hit",
                            detail = "${entry.afterSets} of ${entry.goalSets} sets this week",
                            exercise = null,
                            group = group
                        )
                    )
                }
            }

            // Consecutive calendar weeks ending on this session's week with at least one local session.
            val workoutNumber = priorHistory.size + 1
            val weeklyStreak = computeWeeklyStreak(
                anchor = evaluatedSession.startedAt,
                history = afterHistory,
                zone = zone,
                weekFields = weekFields
            )
            val streakMilestones = mutableListOf<SessionMilestone>()
            if (weeklyStreak >= 2) {
                streakMilestones.add(
                    SessionMilestone(
                        id = "streak.$weeklyStreak",
                        kind = SessionMilestone.Kind.streak,
                        title = "$weeklyStreak-week training streak",
                        detail = "Consistent weekly sessions logged",
                        exercise = null,
                        group = null
                    )
                )
            }

            val milestones = prMilestones +
                unlockedMilestones +
                goalMilestones +
                streakMilestones +
                orderedBaselines

            // Unique stimulated muscles, crediting core finishers explicitly as "Core".
            val stimulatedMuscles = mutableListOf<String>()
            val seenMuscles = HashSet<String>()
            for (exercise in orderedExercises) {
                val label = exercise.muscle.rawValue
                if (seenMuscles.add(label)) {
                    stimulatedMuscles.add(label)
                }
            }

            val hitGroupNames = groupProgress.filter { it.hitThisSession }.map { it.group.rawValue }
            val adaptationNote = buildAdaptationNote(
                split = evaluatedSession.plan.split,
                muscles = stimulatedMuscles,
                hitGroups = hitGroupNames,
                workingSets = workSets.size
            )

            return SessionRecap(
                unit = unit,
                workoutNumber = workoutNumber,
                weeklyStreak = weeklyStreak,
                workingSets = workSets.size,
                totalReps = totalReps,
                totalVolume = totalVolume,
                volumeDeltaPercent = volumeDeltaPercent,
                strengthScoreBefore = beforeScores.overall,
                strengthScoreAfter = afterScores.overall,
                strengthScoreDelta = if (beforeScores.hasData) afterScores.overall - beforeScores.overall else null,
                milestones = milestones,
                liftGrowth = growthEntries,
                groupProgress = groupProgress,
                stimulatedMuscles = stimulatedMuscles,
                adaptationNote = adaptationNote
            )
        }

        private fun displayVolume(session: TrainingSession): Double {
            var total = 0.0
            for (set in session.workingSets) {
                if (!set.actual.load.isFiniteDouble() || set.actual.load <= 0.0 || set.actual.reps < 1) continue
                val multiplier = if (set.exercise.perHand) 2.0 else 1.0
                val contribution = set.actual.load * set.actual.reps.toDouble() * multiplier
                if (contribution.isFiniteDouble()) total += contribution
            }
            return max(0.0, if (total.isFiniteDouble()) total else 0.0)
        }

        private fun canonicalVolume(session: TrainingSession): Double {
            val sessionUnit = session.plan.gym.unit
            var total = 0.0
            for (set in session.workingSets) {
                if (!set.actual.load.isFiniteDouble() || set.actual.load <= 0.0 || set.actual.reps < 1) continue
                val canonicalLoad = sessionUnit.convert(set.actual.load, WeightUnit.lb)
                val multiplier = if (set.exercise.perHand) 2.0 else 1.0
                val contribution = canonicalLoad * set.actual.reps.toDouble() * multiplier
                if (contribution.isFiniteDouble()) total += contribution
            }
            return max(0.0, if (total.isFiniteDouble()) total else 0.0)
        }

        private fun computeWeeklyStreak(
            anchor: Instant,
            history: List<TrainingSession>,
            zone: ZoneId,
            weekFields: WeekFields
        ): Int {
            fun weekStart(instant: Instant): LocalDate =
                startOfWeek(instant.atZone(zone).toLocalDate(), weekFields)

            val activeWeeks = history
                .filter { it.finishedAt != null }
                .map { weekStart(it.startedAt) }
                .toSet()
            var cursor = weekStart(anchor)
            if (cursor !in activeWeeks) return 0
            var streak = 0
            while (cursor in activeWeeks && streak < 10_000) {
                streak += 1
                val previous = cursor.minusWeeks(1)
                if (!previous.isBefore(cursor)) break
                cursor = previous
            }
            return streak
        }

        private fun buildAdaptationNote(
            split: Split,
            muscles: List<String>,
            hitGroups: List<String>,
            workingSets: Int
        ): String {
            val muscleList = formattedList(muscles)
            if (split == Split.light) {
                return "Lighter session logged across $muscleList to keep your routine moving."
            }
            if (hitGroups.isNotEmpty()) {
                val groupList = formattedList(hitGroups)
                return "You reached your weekly set target for $groupList while training $muscleList. Hearth Fit\u2019s recovery estimate tracks these muscles over roughly 48 hours."
            }
            return "Logged $workingSets working ${if (workingSets == 1) "set" else "sets"} across $muscleList. Hearth Fit uses your logged sets and optional reviews to estimate recovery over roughly 48 hours."
        }

        private fun formattedList(items: List<String>): String = when (items.size) {
            0 -> "your trained muscles"
            1 -> items[0]
            2 -> "${items[0]} and ${items[1]}"
            else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
        }

        private fun formatMeasure(value: Double): String {
            if (!value.isFiniteDouble()) return "0"
            val clamped = max(0.0, value)
            if (clamped > 999_999_999.0) return ">999999999"
            return clamped.swiftRounded().toLong().toString()
        }

        private fun formatDelta(value: Double): String {
            if (!value.isFiniteDouble()) return "0"
            val clamped = max(0.0, value)
            if (clamped > 999_999_999.0) return ">999999999"
            if (clamped >= 0.95 || abs(clamped - clamped.swiftRounded()) < 0.05) {
                return clamped.swiftRounded().toLong().toString()
            }
            val roundedTenth = (clamped * 10.0).swiftRounded() / 10.0
            return String.format(Locale.US, "%.1f", roundedTenth)
        }

        private fun formatPercent(value: Double): String {
            if (!value.isFiniteDouble()) return "0"
            val magnitude = abs(value)
            if (magnitude > 9_999.0) return ">9999"
            val capped = min(magnitude, 9_999.0)
            if (abs(capped - capped.swiftRounded()) < 0.05) {
                return capped.swiftRounded().toLong().toString()
            }
            val roundedTenth = (capped * 10.0).swiftRounded() / 10.0
            return String.format(Locale.US, "%.1f", roundedTenth)
        }
    }
}
