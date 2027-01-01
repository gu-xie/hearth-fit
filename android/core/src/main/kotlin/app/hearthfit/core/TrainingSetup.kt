package app.hearthfit.core

import java.time.Instant

/**
 * The setup screens edit a draft. Only finishing setup changes the saved log.
 */
data class TrainingSetup(
    val goal: TrainingGoal,
    val days: Int,
    val minutes: Int,
    val gym: Gym,
    val profile: StrengthProfile? = null,
    val startWithSuggestions: Boolean = true
) {
    constructor(log: TrainingLog) : this(
        goal = log.effectiveGoal,
        days = log.trainingDaysPerWeek ?: log.method.days.size,
        minutes = log.minutes,
        gym = log.gym
            ?: log.gyms.firstOrNull { it.id == log.setupGymID }
            ?: log.gyms.firstOrNull()
            ?: Gym(name = "My gym", equipment = emptySet()),
        profile = log.strengthProfile,
        startWithSuggestions = log.startWithSuggestions ?: true
    )

    companion object {
        val benchmarks: List<Exercise> = listOf(
            Exercise.benchPress,
            Exercise.backSquat,
            Exercise.deadlift
        )
        val dayOptions: IntRange = 1..7

        fun method(days: Int): TrainingMethod = when (days) {
            1 -> TrainingMethod.fullBody
            2 -> TrainingMethod.upperLower
            else -> TrainingMethod.pushPullLegs
        }
    }

    val method: TrainingMethod
        get() = Companion.method(days)

    val details: StrengthProfile
        get() = profile ?: StrengthProfile()

    fun withDetails(details: StrengthProfile): TrainingSetup = copy(profile = details)

    // Welcome also edits existing profiles. Only a pristine log and an unchanged
    // draft are defaults. Starter IDs are generated separately for each install.
    private fun isUntouchedFirstSetup(log: TrainingLog): Boolean {
        if (log.selectedGymID != null || log.setupGymID != null || log.history.isNotEmpty() ||
            this != TrainingSetup(log)
        ) return false
        val starters = Gym.starters
        if (starters.size != log.gyms.size) return false
        val initial = TrainingLog(gyms = starters.mapIndexed { i, gym -> gym.copy(id = log.gyms[i].id) })
        return !log.didCustomizeTrainingSettings(initial)
    }

    fun apply(log: TrainingLog): TrainingLog {
        if (log.active != null) throw TrainingException(TrainingError.active)
        val normalizedProfile = details.normalized
        if (days !in dayOptions || minutes !in VALID_WORKOUT_MINUTES || !normalizedProfile.isValid) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        return log
            .saveGym(gym)
            .setGoal(goal)
            .setTrainingDays(days)
            .copy(
                minutes = minutes,
                strengthProfile = if (normalizedProfile == StrengthProfile()) null else normalizedProfile,
                startWithSuggestions = startWithSuggestions,
                usesUntouchedDefaults = if (isUntouchedFirstSetup(log)) true else null,
            )
    }
}

fun TrainingLog.setTrainingDays(days: Int): TrainingLog {
    if (active != null) throw TrainingException(TrainingError.active)
    if (days !in TrainingSetup.dayOptions) throw TrainingException(TrainingError.incompatibleFile)
    return copy(trainingDaysPerWeek = days).chooseMethod(TrainingSetup.method(days))
}

/**
 * Keep the first-workout preview and Today on the same planner, including
 * a returning lifter's paused day, preferences, recent work and recovery.
 */
fun TrainingLog.planner(
    gym: Gym,
    split: Split,
    minutes: Int,
    at: Instant,
    including: List<HealthWorkout> = emptyList()
): Planner {
    val recent = LinkedHashMap<Exercise, Int>()
    for (session in history.take(3)) {
        for (lift in session.workingSets.map { it.exercise }.toSet()) {
            recent[lift] = (recent[lift] ?: 0) + 1
        }
    }
    return Planner(
        gym,
        split,
        minutes,
        preferences,
        recovery(at, including),
        variability ?: GenerationVariability.balanced,
        recent,
        effectiveAnchorHeavyBarbellFirst
    )
}

/**
 * No placeholder training weights. A nil prescription means the lifter must
 * pick a load or swap the movement before starting.
 */
data class SetupPlan(
    val day: Split,
    val rows: List<Row>,
    val gym: Gym,
    val minutes: Int
) {
    data class Row(
        val id: Exercise,
        val suggestion: WeightSuggestion?,
        val lift: PlannedLift?
    )

    companion object {
        operator fun invoke(
            setup: TrainingSetup,
            log: TrainingLog,
            date: Instant,
            activities: List<HealthWorkout>
        ): SetupPlan? = build(setup, log, date, activities)

        fun create(
            setup: TrainingSetup,
            log: TrainingLog,
            date: Instant,
            activities: List<HealthWorkout>
        ): SetupPlan? = build(setup, log, date, activities)

        fun build(
            setup: TrainingSetup,
            log: TrainingLog,
            date: Instant,
            activities: List<HealthWorkout>
        ): SetupPlan? {
            val candidate = try {
                setup.apply(log)
            } catch (_: TrainingException) {
                return null
            }
            val day = candidate.reviewedRotation(candidate.method, date, activities)?.next
                ?: candidate.nextDay
            val gym = setup.gym
            val planner = candidate.planner(gym, day, setup.minutes, date, activities)
            val plannedExercises = planner.exercises()
            val rows = plannedExercises.map { exercise ->
                val suggestion = candidate.suggestion(exercise, gym, at = date)
                val load = if (gym.range(exercise) == null) null else suggestion?.load
                val lift = try {
                    PlannedLift.build(
                        exercise,
                        gym,
                        load,
                        false,
                        candidate.loadingScheme(exercise),
                        candidate.history,
                        null,
                        candidate.effectiveGoal,
                        Planner.usesDumbbellHeroWarmup(exercise, plannedExercises, day)
                    )
                } catch (_: TrainingException) {
                    null
                }
                Row(id = exercise, suggestion = suggestion, lift = lift)
            }
            return SetupPlan(day = day, rows = rows, gym = gym, minutes = setup.minutes)
        }
    }
}
