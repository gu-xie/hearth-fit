package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Single tunable configuration table for automatic workout rating (#93).
 *
 * All effort mapping thresholds, MET defaults, and activity→muscle maps live
 * here so tuning requires editing only one constant.
 */
object WorkoutAutoRatingConfig {
    data class TrimpThreshold(val minTrimp: Double, val effort: Int)
    data class MetThreshold(val minMetMinutes: Double, val effort: Int)

    /**
     * Fixed Edwards TRIMP → effort (1–10) mapping table.
     * Edwards TRIMP = Σ (minutes in HR zone z × z) for z ∈ 1..5.
     */
    val edwardsTrimpEffortTable: List<TrimpThreshold> = listOf(
        TrimpThreshold(0.0, 1),
        TrimpThreshold(15.0, 2),
        TrimpThreshold(35.0, 3),
        TrimpThreshold(60.0, 4),
        TrimpThreshold(90.0, 5),
        TrimpThreshold(125.0, 6),
        TrimpThreshold(160.0, 7),
        TrimpThreshold(200.0, 8),
        TrimpThreshold(250.0, 9),
        TrimpThreshold(310.0, 10),
    )

    /**
     * Fallback MET-minutes (durationMinutes × activity MET) → effort (1–10) table
     * used when no heart rate samples or HR summary are available.
     */
    val metMinutesEffortTable: List<MetThreshold> = listOf(
        MetThreshold(0.0, 1),
        MetThreshold(60.0, 2),
        MetThreshold(120.0, 3),
        MetThreshold(180.0, 4),
        MetThreshold(250.0, 5),
        MetThreshold(330.0, 6),
        MetThreshold(420.0, 7),
        MetThreshold(520.0, 8),
        MetThreshold(640.0, 9),
        MetThreshold(780.0, 10),
    )

    /** Default MET (Metabolic Equivalent of Task) by activity type for no-HR fallback. */
    val activityMetDefaults: Map<HealthWorkout.Activity, Double> = mapOf(
        HealthWorkout.Activity.run to 9.8,
        HealthWorkout.Activity.swim to 8.0,
        HealthWorkout.Activity.row to 7.5,
        HealthWorkout.Activity.ride to 7.5,
        HealthWorkout.Activity.mixed to 7.0,
        HealthWorkout.Activity.legs to 6.5,
        HealthWorkout.Activity.upper to 5.5,
        HealthWorkout.Activity.strength to 5.0,
        HealthWorkout.Activity.core to 4.0,
        HealthWorkout.Activity.walk to 3.5,
        HealthWorkout.Activity.other to 2.8,
    )

    /** Activity-type → muscle map covering 13 canonical workout types. */
    enum class ActivityProfileKey {
        run,
        walk,
        ride,
        row,
        swim,
        hike,
        stairs,
        elliptical,
        upperCardio,
        hiit,
        core,
        strength,
        yoga,
    }

    val activityMuscleMap: Map<ActivityProfileKey, List<Muscle>> = mapOf(
        ActivityProfileKey.run to listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
        ActivityProfileKey.walk to listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
        ActivityProfileKey.ride to listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
        ActivityProfileKey.row to listOf(Muscle.back, Muscle.biceps, Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.core),
        ActivityProfileKey.swim to listOf(Muscle.shoulders, Muscle.back, Muscle.triceps, Muscle.chest, Muscle.core, Muscle.quads),
        ActivityProfileKey.hike to listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
        ActivityProfileKey.stairs to listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
        ActivityProfileKey.elliptical to listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
        ActivityProfileKey.upperCardio to listOf(Muscle.shoulders, Muscle.triceps, Muscle.biceps, Muscle.back, Muscle.core),
        ActivityProfileKey.hiit to Muscle.entries.toList(),
        ActivityProfileKey.core to listOf(Muscle.core),
        ActivityProfileKey.strength to emptyList(),
        ActivityProfileKey.yoga to emptyList(),
    )

    fun profileKey(activity: HealthWorkout.Activity, title: String? = null): ActivityProfileKey {
        val lowerTitle = title?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when (activity) {
            HealthWorkout.Activity.run -> ActivityProfileKey.run
            HealthWorkout.Activity.walk -> ActivityProfileKey.walk
            HealthWorkout.Activity.ride -> ActivityProfileKey.ride
            HealthWorkout.Activity.row -> ActivityProfileKey.row
            HealthWorkout.Activity.swim -> ActivityProfileKey.swim
            HealthWorkout.Activity.legs -> when {
                lowerTitle.contains("stair") || lowerTitle.contains("step") -> ActivityProfileKey.stairs
                lowerTitle.contains("elliptical") -> ActivityProfileKey.elliptical
                else -> ActivityProfileKey.hike
            }
            HealthWorkout.Activity.upper -> ActivityProfileKey.upperCardio
            HealthWorkout.Activity.mixed -> ActivityProfileKey.hiit
            HealthWorkout.Activity.core -> ActivityProfileKey.core
            HealthWorkout.Activity.strength -> ActivityProfileKey.strength
            HealthWorkout.Activity.other -> ActivityProfileKey.yoga
        }
    }

    fun effortForTrimp(trimp: Double): Int {
        if (!trimp.isFiniteDouble() || trimp <= 0.0) return 1
        var matched = 1
        for (entry in edwardsTrimpEffortTable) {
            if (trimp >= entry.minTrimp) matched = entry.effort
        }
        return matched
    }

    fun effortForMetMinutes(metMinutes: Double): Int {
        if (!metMinutes.isFiniteDouble() || metMinutes <= 0.0) return 1
        var matched = 1
        for (entry in metMinutesEffortTable) {
            if (metMinutes >= entry.minMetMinutes) matched = entry.effort
        }
        return matched
    }

    fun defaultMet(activity: HealthWorkout.Activity): Double =
        activityMetDefaults[activity] ?: 3.5
}

@Serializable
enum class WorkoutRatingMethod {
    heartRateTrimp,
    heartRateSummary,
    metFallback,
    loggedStrengthSets,
    manualEdit,
}

/** One-tap post-session feel adjustment for strength sessions (#93 rule 4). */
enum class SessionFeelAdjustment(val label: String, val effortDelta: Int) {
    easier("Easier", -2),
    asRated("As rated", 0),
    harder("Harder", 2);

    fun apply(baseEffort: Int): Int = (baseEffort + effortDelta).coerceIn(1, 10)
}

/** Automatic (or manually overridden) workout effort, §11 strain contribution, and muscle load. */
@Serializable
data class WorkoutAutoRating(
    val effort: Int,
    val method: WorkoutRatingMethod,
    val isEdited: Boolean,
    val trimpScore: Double? = null,
    val metMinutes: Double? = null,
    val strainContribution: Double,
    val muscleLoad: Map<Muscle, Double>,
) {
    val effortFactor: Double
        get() = 1.0 + (effort - 5).toDouble() * 0.08

    val methodLabel: String
        get() = when (method) {
            WorkoutRatingMethod.heartRateTrimp -> "Heart rate zones"
            WorkoutRatingMethod.heartRateSummary -> "Heart rate"
            WorkoutRatingMethod.metFallback -> "Estimated without heart rate"
            WorkoutRatingMethod.loggedStrengthSets -> "Logged sets & RIR"
            WorkoutRatingMethod.manualEdit -> "Edited"
        }

    val rowTitle: String
        get() = if (isEdited) "Edited · Edit" else "Auto-rated · Edit"

    val summaryLine: String
        get() = "Effort $effort/10 · $methodLabel"
}

/** Pure, deterministic workout auto-rater reusing #87 HR zones and §11 strain formulas. */
object WorkoutAutoRater {
    /** Standard §11 strain formula: `activeMinutes × effort / 5.0`. */
    fun strainContribution(durationSeconds: Double, effort: Int): Double {
        if (!durationSeconds.isFiniteDouble() || durationSeconds <= 0.0) return 0.0
        val clampedEffort = effort.coerceIn(1, 10)
        return (durationSeconds / 60.0) * clampedEffort.toDouble() / 5.0
    }

    /** Computes Edwards TRIMP from #87 HR zone buckets: `Σ (zoneMinutes × zoneNumber)`. */
    fun edwardsTrimp(zones: List<HeartRateZoneBucket>): Double =
        zones.sumOf { bucket ->
            if (bucket.durationSeconds.isFiniteDouble() && bucket.durationSeconds > 0.0) {
                (bucket.durationSeconds / 60.0) * bucket.zone.number.toDouble()
            } else {
                0.0
            }
        }

    /**
     * Computes effort, §11 strain, and muscle load for an imported workout.
     * Manual `workout.review?.effort` always takes precedence over automatic estimates
     * and is marked `isEdited = true` so later re-imports never overwrite it.
     */
    fun rate(
        workout: HealthWorkout,
        heartRateSamples: List<HeartRateSample> = emptyList(),
        maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
    ): WorkoutAutoRating {
        val durationSeconds = if (workout.duration.isFiniteDouble() && workout.duration > 0.0) {
            workout.duration
        } else {
            max(0.0, workout.endedAt.secondsSince(workout.startedAt))
        }

        // 1. Respect manual review override if present.
        val editedEffort = workout.review?.effort
        if (editedEffort != null && editedEffort in 1..10) {
            val muscles = muscleLoadForImported(workout, durationSeconds, editedEffort)
            return WorkoutAutoRating(
                effort = editedEffort,
                method = WorkoutRatingMethod.manualEdit,
                isEdited = true,
                strainContribution = strainContribution(durationSeconds, editedEffort),
                muscleLoad = muscles,
            )
        }

        // 2. Full HR sample series -> reuse #87 HR zone buckets for Edwards TRIMP.
        if (heartRateSamples.isNotEmpty()) {
            val detail = CardioWorkoutDetailBuilder.build(
                workout = workout,
                samples = CardioWorkoutSamples(heartRateSamples = heartRateSamples),
                options = CardioWorkoutDetailBuilder.Options(
                    maxHeartRate = maxHeartRate,
                    now = workout.endedAt,
                ),
            )
            val hr = detail.heartRate
            if (hr != null && hr.hasZones) {
                val trimp = edwardsTrimp(hr.zones)
                val effort = WorkoutAutoRatingConfig.effortForTrimp(trimp)
                val muscles = muscleLoadForImported(workout, durationSeconds, effort)
                return WorkoutAutoRating(
                    effort = effort,
                    method = WorkoutRatingMethod.heartRateTrimp,
                    isEdited = false,
                    trimpScore = trimp,
                    strainContribution = strainContribution(durationSeconds, effort),
                    muscleLoad = muscles,
                )
            }
        }

        // 3. Summary HR (averageHeartRate / maximumHeartRate) without full sample series.
        val avgHr = workout.averageHeartRate
        if (avgHr != null && avgHr.isFiniteDouble() && avgHr in 30.0..260.0 && durationSeconds > 0.0) {
            val avgZone = maxHeartRate.zone(avgHr).number.toDouble()
            val peakHr = workout.maximumHeartRate
            val effectiveZone = if (peakHr != null && peakHr.isFiniteDouble() && peakHr >= avgHr && peakHr <= 260.0) {
                val peakZone = maxHeartRate.zone(peakHr).number.toDouble()
                avgZone * 0.8 + peakZone * 0.2
            } else {
                avgZone
            }
            val trimp = (durationSeconds / 60.0) * effectiveZone
            val effort = WorkoutAutoRatingConfig.effortForTrimp(trimp)
            val muscles = muscleLoadForImported(workout, durationSeconds, effort)
            return WorkoutAutoRating(
                effort = effort,
                method = WorkoutRatingMethod.heartRateSummary,
                isEdited = false,
                trimpScore = trimp,
                strainContribution = strainContribution(durationSeconds, effort),
                muscleLoad = muscles,
            )
        }

        // 4. No-HR fallback: durationMinutes × activity-type MET default.
        val met = WorkoutAutoRatingConfig.defaultMet(workout.activity)
        val metMins = max(0.0, (durationSeconds / 60.0) * met)
        val effort = WorkoutAutoRatingConfig.effortForMetMinutes(metMins)
        val muscles = muscleLoadForImported(workout, durationSeconds, effort)
        return WorkoutAutoRating(
            effort = effort,
            method = WorkoutRatingMethod.metFallback,
            isEdited = false,
            metMinutes = metMins,
            strainContribution = strainContribution(durationSeconds, effort),
            muscleLoad = muscles,
        )
    }

    /**
     * Auto-rates a local Hearth Fit strength session from logged sets, reps, load, and RIR/RPE.
     * Manual `session.review?.effort` always wins when present.
     */
    fun rate(session: TrainingSession): WorkoutAutoRating {
        val durationSeconds = session.elapsed
        val working = session.workingSets
        val setsToEvaluate = working.ifEmpty { session.completed }

        val baseAutoEffort = if (setsToEvaluate.isEmpty()) {
            1
        } else {
            val rirs = working.mapNotNull { it.repsInReserve }
            if (rirs.isNotEmpty()) {
                val avgRpe = rirs.sumOf { 10 - it }.toDouble() / rirs.size.toDouble()
                val volumeNudge = when {
                    working.size < 4 -> -1.0
                    working.size >= 16 -> 1.0
                    else -> 0.0
                }
                (avgRpe + volumeNudge).swiftRounded().toInt().coerceIn(1, 10)
            } else {
                val totalReps = setsToEvaluate.sumOf { it.actual.reps }
                val weightedSets = setsToEvaluate.count { it.actual.load > 0.0 }
                val loadBonus = weightedSets.toDouble() * 0.25
                val rawScore = 3.0 + setsToEvaluate.size.toDouble() * 0.3 + totalReps.toDouble() / 120.0 + loadBonus
                rawScore.swiftRounded().toInt().coerceIn(1, 10)
            }
        }

        val isEdited = session.review?.effort != null
        val effort = session.review?.effort ?: baseAutoEffort
        val effortFactor = 1.0 + (effort - 5).toDouble() * 0.08

        val muscleLoad = LinkedHashMap<Muscle, Double>()
        for (set in working) {
            val contribution = (10 - (set.repsInReserve ?: 2)).toDouble() * effortFactor
            muscleLoad[set.exercise.muscle] = (muscleLoad[set.exercise.muscle] ?: 0.0) + contribution
        }

        return WorkoutAutoRating(
            effort = effort,
            method = if (isEdited) WorkoutRatingMethod.manualEdit else WorkoutRatingMethod.loggedStrengthSets,
            isEdited = isEdited,
            strainContribution = strainContribution(durationSeconds, effort),
            muscleLoad = muscleLoad,
        )
    }

    /**
     * Creates a [WorkoutReview] applying the one-tap post-session feel adjustment.
     * Returns `null` for [SessionFeelAdjustment.asRated] so confirming/dismissing keeps the auto value.
     */
    fun reviewForFeelAdjustment(
        adjustment: SessionFeelAdjustment,
        session: TrainingSession,
    ): WorkoutReview? {
        if (adjustment == SessionFeelAdjustment.asRated) return null
        val auto = rate(session)
        val base = session.review ?: WorkoutReview.prefill(session)
        return base.copy(effort = adjustment.apply(auto.effort))
    }

    fun muscleLoadForImported(
        workout: HealthWorkout,
        durationSeconds: Double,
        effort: Int,
    ): Map<Muscle, Double> {
        val focus = workout.review?.muscles.orEmpty()
        val profileKey = WorkoutAutoRatingConfig.profileKey(workout.activity, workout.title)
        val mapped = WorkoutAutoRatingConfig.activityMuscleMap[profileKey] ?: workout.activity.muscles
        val affected = focus.ifEmpty { mapped }
        if (affected.isEmpty() || durationSeconds <= 0.0) return emptyMap()

        val rate = if (workout.review?.focusTitle == null) {
            workout.activity.pointsPerHour
        } else {
            HealthWorkout.Activity.strength.pointsPerHour
        }
        val effortFactor = 1.0 + (effort.coerceIn(1, 10) - 5).toDouble() * 0.08
        val points = min(40.0, rate * (durationSeconds / 3600.0) * effortFactor)
        if (points <= 0.0) return emptyMap()

        val result = LinkedHashMap<Muscle, Double>(affected.size)
        for (muscle in affected) {
            result[muscle] = points
        }
        workout.review?.applyFeelings(result, remaining = 1.0)
        return result
    }
}
