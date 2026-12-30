package app.hearthfit.core

import java.util.UUID

data class CoachPlanRequest(
    val minutes: Int,
    val keep: List<Exercise> = emptyList(),
    val focus: Muscle? = null,
    val unavailable: Set<Equipment> = emptySet(),
)

data class CoachPlan(
    val request: CoachPlanRequest,
    val gym: Gym,
    val split: Split,
    val original: List<Exercise>,
    val pins: Set<Exercise>,
    val originalMinutes: Int,
    val lifts: List<PlannedLift>,
) {
    val exercises: List<Exercise> get() = lifts.map { it.exercise }
    val timing: WorkoutTiming get() = WorkoutTiming(lifts, request.minutes)
}

data class TravelDraft(
    val home: UUID,
    val planner: Planner,
    val exercises: List<Exercise>,
    val weights: Map<Exercise, Double>,
) {
    fun plan(using: TrainingLog): WorkoutPlan {
        if (using.active != null || home != using.selectedGymID) {
            throw TrainingException(TrainingError.invalidGym)
        }
        return planner.makePlan(
            exercises = exercises,
            loads = weights,
            schemes = using.loadingSchemes ?: emptyMap(),
            history = using.history,
            goal = using.effectiveGoal,
        )
    }
}

/**
 * Restrict the *planning copy* of the gym. Actual inventory, saved
 * routines and future time preferences never change when using this.
 */
fun WorkoutStore.coachPlan(request: CoachPlanRequest): CoachPlan {
    val gym = log.gym
    if (gym == null ||
        log.active != null ||
        isReplay ||
        activeRoutineName != null ||
        draftSupersets.isNotEmpty() ||
        request.minutes !in setOf(20, 30, 45, 60)
    ) {
        throw TrainingException(TrainingError.unsupported)
    }
    val available = gym.copy(equipment = gym.equipment - request.unavailable)
    val planner = log.planner(available, split, request.minutes, coachDate, recoveryActivities)
    val candidates = planner.candidates.toSet()
    val slots = LinkedHashMap<Int, Exercise>()
    exercises.forEachIndexed { index, lift ->
        if (lift in held) slots[index] = lift
    }
    val required = LinkedHashSet<Exercise>().apply {
        addAll(held)
        addAll(request.keep)
    }
    if (!candidates.containsAll(required)) {
        throw TrainingException(TrainingError.unsupported)
    }
    val focus = request.focus
    if (focus != null && required.none { it.muscle == focus }) {
        val options = exercises + planner.exercises() + planner.candidates
        val choice = options.firstOrNull { it in candidates && it.muscle == focus }
            ?: throw TrainingException(TrainingError.unsupported)
        required.add(choice)
    }
    // Preserve pin indices and the order of explicitly requested lifts.
    for (lift in request.keep + Exercise.entries) {
        if (lift in required && lift !in slots.values) {
            val slotIndex = (0 until 11).firstOrNull { slots[it] == null }
                ?: throw TrainingException(TrainingError.unsupported)
            slots[slotIndex] = lift
        }
    }
    val lineup = planner.exercises(keeping = slots).toMutableList()
    if (!lineup.containsAll(required) ||
        !slots.all { (index, lift) -> index in lineup.indices && lineup[index] == lift }
    ) {
        throw TrainingException(TrainingError.unsupported)
    }
    val lastPin = slots.keys.maxOrNull() ?: -1
    val timestamp = coachDate

    fun estimate(currentLineup: List<Exercise>): CoachPlan {
        val lifts = currentLineup.map { exercise ->
            // A placeholder for time estimation never becomes a confirmed weight.
            val estimatedLoad = proposedLoad(exercise)
                ?: log.suggestion(exercise, gym, light = split == Split.light, at = timestamp)?.load
                ?: gym.range(exercise)?.let { it.load(it.lastIndex) }
            PlannedLift.build(
                exercise,
                gym,
                estimatedLoad,
                split == Split.light,
                scheme = log.loadingScheme(exercise),
                history = log.history,
                goal = log.effectiveGoal,
                heroWarmup = Planner.usesDumbbellHeroWarmup(exercise, currentLineup, split),
            )
        }
        return CoachPlan(
            request = request,
            gym = gym,
            split = split,
            original = exercises,
            pins = held,
            originalMinutes = minutes,
            lifts = lifts,
        )
    }

    // The general planner reserves a full minute per warm-up before
    // weights are known. Use the actual ramp and rest schedule here to
    // retain an existing accessory when the tighter budget allows it.
    val limit = WorkoutTiming.capacity(minutes = request.minutes, heavy = 0, light = split == Split.light)
    while (lineup.isNotEmpty()) {
        var plan = estimate(lineup)
        if (plan.timing.seconds <= request.minutes * 60) {
            for (extra in exercises) {
                if (extra in candidates && !extra.heavy && extra !in lineup) {
                    if (lineup.size >= limit) break
                    val expanded = estimate(lineup + extra)
                    if (expanded.timing.seconds <= request.minutes * 60) {
                        plan = expanded
                        lineup.add(extra)
                    }
                }
            }
            return plan
        }
        if (lineup.size - 1 <= lastPin) break
        lineup.removeAt(lineup.lastIndex)
    }
    throw TrainingException(TrainingError.emptyPlan)
}

fun WorkoutStore.travelDraft(rack: TravelRack): TravelDraft {
    val home = log.gym?.id
    if (home == null ||
        log.active != null ||
        isReplay ||
        activeRoutineName != null ||
        draftSupersets.isNotEmpty()
    ) {
        throw TrainingException(TrainingError.unsupported)
    }
    val gym = rack.gym()
    val planner = log.planner(gym, split, minutes, coachDate, recoveryActivities)
    val supported = planner.candidates.toSet()
    if (!supported.containsAll(held)) {
        throw TrainingException(TrainingError.unsupported)
    }
    val kept = supported.intersect(exercises.toSet())
    val chosen = mutableListOf<Exercise>()
    for (lift in exercises) {
        if (lift in kept) {
            chosen.add(lift)
        } else {
            val swap = planner.replacements(lift, chosen + kept.toList()).firstOrNull()
            if (swap != null) chosen.add(swap)
        }
    }
    if (chosen.isEmpty()) throw TrainingException(TrainingError.emptyPlan)
    val weights = LinkedHashMap<Exercise, Double>()
    for (lift in chosen) {
        if (gym.range(lift) != null) {
            val suggested = log.suggestion(lift, gym, light = split == Split.light, at = coachDate)?.load
            if (suggested != null) weights[lift] = suggested
        }
    }
    return TravelDraft(home = home, planner = planner, exercises = chosen, weights = weights)
}
