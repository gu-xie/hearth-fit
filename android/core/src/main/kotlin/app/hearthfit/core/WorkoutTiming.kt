package app.hearthfit.core

import kotlin.math.max
import kotlin.math.min

/**
 * A time budget, not a deadline. Include a minute to get to the first
 * station and a minute between lifts. There is no rest after the last set.
 */
data class WorkoutTiming(
    val workSeconds: Int,
    val warmupSeconds: Int,
    val setupSeconds: Int,
    val restSeconds: Int,
    val regularRest: Int,
    val warmups: Int,
    val workSets: Int
) {
    val seconds: Int get() = workSeconds + warmupSeconds + setupSeconds + restSeconds
    val estimatedMinutes: Int get() = (seconds + 59) / 60

    fun rest(after: Int, inLift: PlannedLift): Int {
        if (after + 1 == inLift.sets.size) return changeover
        if (inLift.sets[after].isWarmup) return warmupRest
        if (inLift.exercise.isCore) return coreRest
        return if (inLift.exercise.heavy) heavyRest else regularRest
    }

    companion object {
        const val secondsPerRep = 3
        const val coreSecondsPerRep = 2
        const val changeover = 60
        const val warmupRest = 30
        const val coreRest = 45
        const val heavyRest = 150
        const val minimumRest = 60
        const val maximumRest = 90

        // Reserve a minute per warm-up including plate changes when selecting
        // the lineup. The actual timers and Today estimate use warmupRest.
        const val rampSeconds = (10 + 6 + 4 + 2 + 5 + 4 + 3) * secondsPerRep +
            4 * minimumRest + 2 * heavyRest + changeover

        /**
         * Reserve a complete barbell ramp before the user has confirmed a load.
         * Never drop a warm-up or shorten a heavy rest to add another lift.
         */
        fun capacity(minutes: Int, heavy: Int, light: Boolean): Int {
            val cap = when {
                minutes <= 20 -> 4
                minutes <= 30 -> 6
                minutes <= 45 -> 8
                else -> 11
            }
            if (light) return max(2, cap - 2)
            val regular = 3 * 10 * secondsPerRep + 2 * minimumRest + changeover
            return min(cap, heavy + max(0, minutes * 60 - heavy * rampSeconds) / regular)
        }

        operator fun invoke(lifts: List<PlannedLift>, minutes: Int): WorkoutTiming {
            val sets = lifts.flatMap { it.sets }
            val warmups = sets.count { it.isWarmup }
            val workSets = sets.size - warmups
            val workSeconds = lifts.sumOf { lift ->
                val perRep = if (lift.exercise.isCore) coreSecondsPerRep else secondsPerRep
                lift.sets.filter { !it.isWarmup }.sumOf { it.reps * perRep }
            }
            val warmupSeconds = lifts.sumOf { lift ->
                val perRep = if (lift.exercise.isCore) coreSecondsPerRep else secondsPerRep
                lift.sets.filter { it.isWarmup }.sumOf { it.reps * perRep }
            }
            val setupSeconds = lifts.size * changeover
            val heavyBreaks = lifts.filter { it.exercise.heavy }.sumOf { max(0, it.workingSets - 1) }
            val coreBreaks = lifts.filter { it.exercise.isCore }.sumOf { max(0, it.workingSets - 1) }
            val otherBreaks = lifts
                .filter { !it.exercise.heavy && !it.exercise.isCore }
                .sumOf { max(0, it.workingSets - 1) }
            val fixedRest = warmups * warmupRest + heavyBreaks * heavyRest + coreBreaks * coreRest
            val available = minutes * 60 - setupSeconds - warmupSeconds - workSeconds - fixedRest
            // Put spare time into rest in five-second steps. Edited or replayed
            // plans can run over the budget. Surface that instead of cutting rest.
            val perBreak = available / max(1, otherBreaks) / 5 * 5
            val regularRest = min(maximumRest, max(minimumRest, perBreak))
            val restSeconds = fixedRest + otherBreaks * regularRest
            return WorkoutTiming(
                workSeconds = workSeconds,
                warmupSeconds = warmupSeconds,
                setupSeconds = setupSeconds,
                restSeconds = restSeconds,
                regularRest = regularRest,
                warmups = warmups,
                workSets = workSets
            )
        }
    }
}
