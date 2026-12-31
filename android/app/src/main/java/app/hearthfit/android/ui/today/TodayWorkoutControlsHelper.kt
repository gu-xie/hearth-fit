package app.hearthfit.android.ui.today

import app.hearthfit.core.Exercise
import app.hearthfit.core.ExerciseTier
import app.hearthfit.core.Gym
import app.hearthfit.core.PlannedLift
import app.hearthfit.core.Preference
import app.hearthfit.core.SetTarget
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingLog
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.WorkoutStore
import app.hearthfit.core.loadLabel
import app.hearthfit.core.planner
import app.hearthfit.core.tier
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 8 v5 Workout Type pills: 6 map 1:1 onto core [Split] values; [Cardio] and [Rest]
 * stay purely in UI state so `android/core/` requires zero edits.
 */
internal enum class V5WorkoutSplitPill(
    val label: String,
    val coreSplit: Split?,
) {
    Push("Push", Split.push),
    Pull("Pull", Split.pull),
    Legs("Legs", Split.legs),
    Upper("Upper", Split.upper),
    Lower("Lower", Split.lower),
    FullBody("Full Body", Split.full),
    Cardio("Cardio", null),
    Rest("Rest", null),
}

/**
 * 3 v5 Session Pace modes wired directly onto existing [WorkoutStore] methods.
 */
internal enum class V5WorkoutMode(val label: String) {
    Normal("Normal"),
    Quick("Quick"),
    Light("Light"),
}

internal data class ExerciseWarmupSplit(
    val warmups: List<SetTarget>,
    val working: List<SetTarget>,
    val autoExpanded: Boolean,
)

internal data class TodayWorkoutStats(
    val minutes: Int,
    val totalSets: Int,
    val volumeText: String,
)

/**
 * Maps all 4 old-Today jobs (Split/Mode/Mix, Pin/Swap/Undo, Like/Avoid + Exclude -> Swap now,
 * and Heavy Compound Ascending Warm-Up Ramps) onto shipped [WorkoutStore] APIs without touching `core/`.
 */
internal object TodayWorkoutControlsHelper {
    val preferenceReasons: List<String> = listOf(
        "Joint discomfort",
        "No equipment",
        "Don't enjoy",
    )

    fun activeSplitPill(
        store: WorkoutStore,
        uiOnlySplit: V5WorkoutSplitPill?,
    ): V5WorkoutSplitPill {
        if (uiOnlySplit == V5WorkoutSplitPill.Cardio || uiOnlySplit == V5WorkoutSplitPill.Rest) {
            return uiOnlySplit
        }
        val effectiveSplit = if (store.split == Split.light || store.split == Split.fresh) {
            store.nextDay
        } else {
            store.split
        }
        return V5WorkoutSplitPill.entries.firstOrNull { it.coreSplit == effectiveSplit }
            ?: V5WorkoutSplitPill.Push
    }

    fun activeMode(store: WorkoutStore): V5WorkoutMode = when {
        store.split == Split.light -> V5WorkoutMode.Light
        store.minutes <= 20 -> V5WorkoutMode.Quick
        else -> V5WorkoutMode.Normal
    }

    /**
     * Applies a split pill selection. Returns a UI-only override ([Cardio]/[Rest]) or `null`
     * when a core [Split] was activated on [store].
     */
    fun applySplitPill(
        pill: V5WorkoutSplitPill,
        store: WorkoutStore,
    ): V5WorkoutSplitPill? {
        val target = pill.coreSplit ?: return pill
        if (target == store.nextDay && !store.isReplay) {
            store.resumeRotation()
        } else {
            store.switchTo(target)
        }
        return null
    }

    fun applyMode(
        mode: V5WorkoutMode,
        store: WorkoutStore,
    ) {
        when (mode) {
            V5WorkoutMode.Normal -> {
                if (store.split == Split.light) {
                    store.resumeRotation()
                }
                val standardMinutes = store.log.minutes
                if (store.minutes != standardMinutes) {
                    store.setDuration(standardMinutes)
                }
            }

            V5WorkoutMode.Quick -> {
                if (store.split == Split.light) {
                    store.resumeRotation()
                }
                store.setDuration(20)
            }

            V5WorkoutMode.Light -> {
                if (store.split != Split.light) {
                    store.switchTo(Split.light)
                }
            }
        }
    }

    fun canMixUnpinned(
        store: WorkoutStore,
        held: Set<Exercise>,
    ): Boolean = store.log.active == null &&
        store.exercises.isNotEmpty() &&
        held.size < store.exercises.size

    fun parseReasonChips(note: String?): Set<String> {
        if (note.isNullOrBlank()) return emptySet()
        val parts = note.split(" · ").map { it.trim() }.toSet()
        return preferenceReasons.filter { it in parts }.toSet()
    }

    fun encodeReasonChips(reasons: Set<String>): String? {
        val ordered = preferenceReasons.filter { it in reasons }
        if (ordered.isEmpty()) return null
        return ordered.joinToString(" · ").take(TrainingLog.noteLimit)
    }

    /**
     * Excludes [exercise] and swaps it out of today's draft in place while keeping slot, pin,
     * and one-tap Undo intact (`replace` before `setPreference(excluded)`).
     */
    fun excludeAndSwapNow(
        store: WorkoutStore,
        exercise: Exercise,
        replacement: Exercise?,
        reasons: Set<String>,
    ): Boolean {
        val chosen = replacement ?: store.planner?.replacements(exercise, store.exercises)?.firstOrNull()
        val note = encodeReasonChips(reasons)
        if (chosen != null) {
            store.replace(exercise, chosen)
            store.setPreference(
                preference = Preference.excluded,
                forExercise = exercise,
                note = note,
                keepOrder = true,
            )
            return true
        }
        store.setPreference(
            preference = Preference.excluded,
            forExercise = exercise,
            note = note,
            keepOrder = true,
        )
        return false
    }

    /**
     * Non-mutating lighter-plan exercise preview using shipped [TrainingLog.planner].
     */
    fun lighterPlanPreview(
        store: WorkoutStore,
        gym: Gym,
    ): List<Exercise> = store.log.planner(
        gym = gym,
        split = Split.light,
        minutes = store.minutes,
        at = store.coachDate,
        including = store.recoveryActivities,
    ).exercises()

    fun warmupSplit(
        store: WorkoutStore,
        exercise: Exercise,
    ): ExerciseWarmupSplit {
        val sets = store.preview(exercise)?.sets.orEmpty()
        val warmups = sets.filter { it.isWarmup }
        val working = sets.filterNot { it.isWarmup }
        val autoExpanded = exercise.tier == ExerciseTier.heavyCompound && warmups.isNotEmpty()
        return ExerciseWarmupSplit(
            warmups = warmups,
            working = working,
            autoExpanded = autoExpanded,
        )
    }

    fun formatPlannedSetsSummary(
        lift: PlannedLift?,
        unit: WeightUnit,
    ): String {
        val working = lift?.sets?.filterNot { it.isWarmup }.orEmpty()
        if (working.isEmpty()) return "Planned sets ready"
        val setCount = working.size
        val reps = working.first().reps
        val topLoad = working.maxOfOrNull { it.load } ?: 0.0
        val totalVolume = working.sumOf { it.load * it.reps }.roundToInt()
        return if (topLoad > 0.0) {
            val volSuffix = if (totalVolume > 0) {
                " · ${String.format(Locale.US, "%,d", totalVolume)} ${unit.rawValue}"
            } else {
                ""
            }
            "Planned sets · $setCount×$reps @ ${topLoad.loadLabel} ${unit.rawValue}$volSuffix"
        } else {
            "Planned sets · $setCount×$reps · Bodyweight"
        }
    }

    fun formatWarmupRampSummary(
        warmups: List<SetTarget>,
        unit: WeightUnit,
    ): String {
        if (warmups.isEmpty()) return ""
        return warmups.joinToString(" → ") { set ->
            if (set.load > 0.0) {
                "${set.load.loadLabel} ${unit.rawValue} × ${set.reps}"
            } else {
                "${set.reps} reps"
            }
        }
    }

    fun formatNextLiftSummary(
        store: WorkoutStore,
        gym: Gym,
    ): String? {
        val first = store.exercises.firstOrNull() ?: return null
        val working = store.preview(first)?.sets?.filterNot { it.isWarmup }.orEmpty()
        val firstSet = working.firstOrNull()
        return if (firstSet != null && firstSet.load > 0.0) {
            "Next: ${first.title} · ${firstSet.load.loadLabel} ${gym.unit.rawValue} × ${firstSet.reps}"
        } else if (firstSet != null) {
            "Next: ${first.title} · ${firstSet.reps} reps"
        } else {
            "Next: ${first.title}"
        }
    }

    fun computeWorkoutStats(
        store: WorkoutStore,
        gym: Gym,
    ): TodayWorkoutStats {
        val previews = store.exercises.mapNotNull { store.preview(it) }
        val workingSets = previews.flatMap { lift -> lift.sets.filterNot { it.isWarmup } }
        val totalSets = workingSets.size.coerceAtLeast(store.exercises.size * 3)
        val totalVolume = workingSets.sumOf { it.load * it.reps }.roundToInt()
        val volumeText = if (totalVolume > 0) {
            "${String.format(Locale.US, "%,d", totalVolume)} ${gym.unit.rawValue}"
        } else {
            "Bodyweight"
        }
        val estimatedMinutes = store.timing?.estimatedMinutes ?: store.minutes
        return TodayWorkoutStats(
            minutes = estimatedMinutes,
            totalSets = totalSets,
            volumeText = volumeText,
        )
    }

    fun splitTitle(
        store: WorkoutStore,
        uiOnlySplit: V5WorkoutSplitPill?,
    ): String = when (uiOnlySplit) {
        V5WorkoutSplitPill.Cardio -> "Cardio Session"
        V5WorkoutSplitPill.Rest -> "Rest Day"
        else -> store.activeRoutineName ?: store.split.rawValue
    }
}
