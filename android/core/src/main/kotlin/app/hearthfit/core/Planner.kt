package app.hearthfit.core

import kotlin.math.max
import kotlin.math.min

data class Planner(
    val gym: Gym,
    val split: Split,
    val minutes: Int,
    val preferences: Map<Exercise, Preference>,
    val recovery: Map<Muscle, Int>,
    val variability: GenerationVariability = GenerationVariability.balanced,
    val recentCounts: Map<Exercise, Int> = emptyMap(),
    val anchorHeavyBarbellFirst: Boolean = false
) {
    val candidates: List<Exercise>
        get() = Exercise.entries.filter { lift ->
            gym.supports(lift) &&
                (lift.muscle.group in split.groups || lift.isCore) &&
                preferences[lift] != Preference.excluded &&
                !(split == Split.light && lift.heavy)
        }

    fun replacements(forExercise: Exercise, inDraft: List<Exercise>): List<Exercise> {
        if (forExercise.isCore) {
            return candidates
                .filter { it.isCore && it !in inDraft }
                .sortedBy { rank(it, replacing = forExercise) }
        }
        return candidates
            .filter { !it.isCore && it.muscle.group == forExercise.muscle.group && it !in inDraft }
            .sortedBy { rank(it, replacing = forExercise) }
    }

    /**
     * A missing load calls for a weight-free alternative. A dip or pull-up
     * still requires lifting the whole body, so leave those to the manual picker.
     */
    fun weightReviewReplacement(forExercise: Exercise, inDraft: List<Exercise>): Exercise? =
        replacements(forExercise = forExercise, inDraft = inDraft).firstOrNull { lift ->
            lift.gear.isEmpty() || lift.gear == setOf(Equipment.resistanceBand)
        }

    /**
     * A stable sort preserves catalog order for equally suitable movements.
     */
    private fun rank(lift: Exercise, replacing: Exercise? = null): Int {
        val preference = (preferences[lift] ?: Preference.neutral).rank
        val pattern = replacing?.let { if (it.muscle == lift.muscle) 0 else 1 } ?: 0
        // With otherwise equal choices, put the equipment the lifter
        // selected to use. Bodyweight movements still fill missing patterns.
        val noEquipment = if (lift.gear.isEmpty()) 1 else 0
        val recencyAdjustment = when (variability) {
            GenerationVariability.balanced -> 0
            GenerationVariability.low -> if ((recentCounts[lift] ?: 0) > 0) -150 else 0
            GenerationVariability.high -> min(3, recentCounts[lift] ?: 0) * 150
        }
        return preference * 1000 +
            pattern * 200 +
            recencyAdjustment +
            (100 - (recovery[lift.muscle] ?: 100)) +
            noEquipment
    }

    fun exercises(variation: Int = 0, keeping: Map<Int, Exercise> = emptyMap()): List<Exercise> {
        fun capacity(heavy: Int): Int =
            WorkoutTiming.capacity(minutes = minutes, heavy = heavy, light = split == Split.light)

        val pool = candidates.toMutableList()
        // Reserve the exact slot before ranking. A reroll must not use a held
        // lift twice, or bring it back after an exclusion or equipment change.
        val fixed = LinkedHashMap<Int, Exercise>()
        val usedFixed = mutableSetOf<Exercise>()
        for (index in keeping.keys.sorted()) {
            if (index < 0) continue
            val lift = keeping[index] ?: continue
            if (lift in usedFixed ||
                !gym.supports(lift) ||
                preferences[lift] == Preference.excluded ||
                (split == Split.light && lift.heavy)
            ) {
                continue
            }
            pool.remove(lift)
            fixed[index] = lift
            usedFixed.add(lift)
        }

        var mainPool = pool.filter { !it.isCore }.toMutableList()
        var corePool = pool.filter { it.isCore }.toMutableList()
        if (mainPool.isNotEmpty()) {
            val start = max(variation, 0) % mainPool.size
            mainPool = (mainPool.subList(start, mainPool.size) + mainPool.subList(0, start)).toMutableList()
        }
        if (corePool.isNotEmpty()) {
            val start = max(variation, 0) % corePool.size
            corePool = (corePool.subList(start, corePool.size) + corePool.subList(0, start)).toMutableList()
        }

        val hasFixedCore = fixed.values.any { it.isCore }
        val result = mutableListOf<Exercise>()
        var bars = fixed.values.count { it.heavy }
        val reserved = (fixed.keys.maxOrNull() ?: -1) + 1
        val totalEligible = pool.size + fixed.size

        fun limit(heavyCount: Int): Int =
            min(totalEligible, max(reserved, capacity(heavyCount)))

        while (result.size < limit(bars)) {
            val currentLimit = limit(bars)
            val minLimitForCore = if (split == Split.light) 2 else max(2, split.groups.size + 1)
            val hasCoreAlready = hasFixedCore || result.any { it.isCore }
            val wantsEndCore = !hasCoreAlready &&
                corePool.isNotEmpty() &&
                currentLimit >= minLimitForCore &&
                fixed[currentLimit - 1] == null

            fun corePriority(lift: Exercise): Int =
                (preferences[lift] ?: Preference.neutral).rank * 1000 +
                    min(3, recentCounts[lift] ?: 0) * 200 +
                    (100 - (recovery[lift.muscle] ?: 100))

            val fixedLift = fixed[result.size]
            if (fixedLift != null) {
                result.add(fixedLift)
                continue
            }

            if (wantsEndCore && result.size == currentLimit - 1) {
                val pick = corePool.minByOrNull(::corePriority) ?: break
                result.add(pick)
                corePool.removeAll { it == pick }
                continue
            }

            val groups = split.groups
            val plannedNonCore = result.filter { !it.isCore } +
                fixed.filter { it.key >= result.size }.values.filter { !it.isCore }
            val nextLimit = limit(bars + 1)
            val reserveCoreOnNext = !hasCoreAlready &&
                corePool.isNotEmpty() &&
                nextLimit >= minLimitForCore &&
                fixed[nextLimit - 1] == null
            val minAfterRamp = result.size + 1 + if (reserveCoreOnNext) 1 else 0
            val canFitRamp = capacity(bars + 1) >= maxOf(minAfterRamp, reserved, groups.size) &&
                (bars + 1) * WorkoutTiming.rampSeconds <= minutes * 60
            val fittingMain = if (canFitRamp) mainPool else mainPool.filter { !it.heavy }
            val feasibleGroups = groups.filter { g -> fittingMain.any { it.muscle.group == g } }
            val desired = (if (feasibleGroups.isEmpty()) groups else feasibleGroups)
                .minByOrNull { group -> plannedNonCore.count { it.muscle.group == group } }
                ?: groups[result.size % groups.size]

            if (fittingMain.isNotEmpty()) {
                val matching = fittingMain.filter { split == Split.fresh || it.muscle.group == desired }
                val available = if (matching.isEmpty()) fittingMain else matching
                val selectionPool = if (anchorHeavyBarbellFirst &&
                    split != Split.light &&
                    result.isEmpty() &&
                    fixed[0] == null &&
                    bars == 0 &&
                    canFitRamp
                ) {
                    val matchingHeavy = available.filter { it.heavy }
                    val anyHeavy = fittingMain.filter { it.heavy }
                    val uncoveredGroups = feasibleGroups.filter { g ->
                        plannedNonCore.none { it.muscle.group == g }
                    }.toSet()
                    val futureFixedNonCore = fixed.count { it.key > result.size && !it.value.isCore }
                    val openNonCoreSlots = max(
                        0,
                        (nextLimit - if (reserveCoreOnNext) 1 else 0) - result.size - futureFixedNonCore
                    )
                    val coveringHeavy = anyHeavy.filter { lift ->
                        val remainingUncovered = (uncoveredGroups - lift.muscle.group).size
                        openNonCoreSlots - 1 >= remainingUncovered
                    }
                    when {
                        matchingHeavy.isNotEmpty() -> matchingHeavy
                        coveringHeavy.isNotEmpty() -> coveringHeavy
                        else -> available
                    }
                } else {
                    available
                }

                fun priority(lift: Exercise): Int {
                    val repetitions = result.count { it.muscle == lift.muscle }
                    val extraHeavy = lift.heavy && bars > 0
                    val repeatPattern = result.any { it.movement == lift.movement }
                    return rank(lift) +
                        min(repetitions, 3) * 110 +
                        (if (repeatPattern) 150 else 0) +
                        (if (extraHeavy) 1_500 else 0)
                }

                val pick = selectionPool.minByOrNull(::priority) ?: break
                result.add(pick)
                if (pick.heavy) bars += 1
                mainPool.removeAll { it == pick }
            } else if (!hasCoreAlready) {
                val pick = corePool.minByOrNull(::corePriority)
                if (pick != null) {
                    result.add(pick)
                    corePool.removeAll { it == pick }
                }
                break
            } else {
                break
            }
        }

        for (index in fixed.keys.sorted()) {
            if (index >= result.size) {
                val lift = fixed[index]
                if (lift != null && lift !in result) {
                    result.add(lift)
                }
            }
        }
        return result
    }

    fun makePlan(
        exercises: List<Exercise>,
        loads: Map<Exercise, Double>,
        schemes: Map<Exercise, LoadingScheme> = emptyMap(),
        history: List<TrainingSession> = emptyList(),
        goal: TrainingGoal = TrainingGoal.balanced
    ): WorkoutPlan {
        if (!gym.isValid) throw TrainingException(TrainingError.invalidGym)
        if (exercises.isEmpty()) throw TrainingException(TrainingError.emptyPlan)
        val permitted = candidates.toSet()
        if (exercises.toSet().size != exercises.size || !permitted.containsAll(exercises)) {
            throw TrainingException(TrainingError.unsupported)
        }
        val lifts = exercises.map { exercise ->
            PlannedLift.build(
                exercise = exercise,
                inGym = gym,
                topLoad = loads[exercise],
                light = split == Split.light,
                scheme = schemes[exercise],
                history = history,
                goal = goal,
                heroWarmup = usesDumbbellHeroWarmup(
                    exercise = exercise,
                    inExercises = exercises,
                    split = split
                )
            )
        }
        return WorkoutPlan(gym = gym, split = split, minutes = minutes, lifts = lifts)
    }

    companion object {
        fun usesDumbbellHeroWarmup(
            exercise: Exercise,
            inExercises: List<Exercise>,
            split: Split
        ): Boolean =
            split != Split.light &&
                inExercises.none { it.heavy } &&
                inExercises.firstOrNull() == exercise &&
                exercise.isDumbbellHero
    }
}
