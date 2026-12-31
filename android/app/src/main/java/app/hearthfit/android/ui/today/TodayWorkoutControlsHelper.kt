package app.hearthfit.android.ui.today

import app.hearthfit.android.ui.health.TomorrowPreview
import app.hearthfit.core.DayPlanKind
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
import app.hearthfit.core.WorkoutStoreSnapshot
import app.hearthfit.core.WorkoutTiming
import app.hearthfit.core.loadLabel
import app.hearthfit.core.planner
import app.hearthfit.core.suggestion
import app.hearthfit.core.tier
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 8 v5 Workout Type pills: 6 map 1:1 onto core [Split] values; [Cardio] and [Rest]
 * persist & sync via [TrainingLog.dayPlanOverride] (`DayPlanKind.cardio` / `DayPlanKind.rest`).
 */
internal enum class V5WorkoutSplitPill(
    val label: String,
    val coreSplit: Split?,
    val dayPlanKind: DayPlanKind? = null,
) {
    Push("Push", Split.push),
    Pull("Pull", Split.pull),
    Legs("Legs", Split.legs),
    Upper("Upper", Split.upper),
    Lower("Lower", Split.lower),
    FullBody("Full Body", Split.full),
    Cardio("Cardio", null, DayPlanKind.cardio),
    Rest("Rest", null, DayPlanKind.rest),
}

/**
 * 3 v5 Session Pace modes wired directly onto [WorkoutStore] methods.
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
    val minutes: Int?,
    val totalSets: Int?,
    val volumeText: String?,
) {
    val statsLine: String
        get() {
            val parts = buildList {
                minutes?.let { add("$it min") }
                totalSets?.let { add("$it sets") }
                volumeText?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            return if (parts.isEmpty()) "—" else parts.joinToString(" · ")
        }
}

/**
 * Maps all 4 old-Today jobs (Split/Mode/Mix, Pin/Swap/Undo, Like/Avoid + Exclude -> Swap now,
 * and Heavy Compound Ascending Warm-Up Ramps) onto shipped [WorkoutStore] APIs.
 */
internal object TodayWorkoutControlsHelper {
    val preferenceReasons: List<String> = listOf(
        "Joint discomfort",
        "No equipment",
        "Don't enjoy",
    )

    fun activeSplitPill(
        store: WorkoutStore,
        snapshot: WorkoutStoreSnapshot,
    ): V5WorkoutSplitPill {
        when (snapshot.dayPlanOverride) {
            DayPlanKind.cardio -> return V5WorkoutSplitPill.Cardio
            DayPlanKind.rest -> return V5WorkoutSplitPill.Rest
            null -> Unit
        }
        val effectiveSplit = if (snapshot.split == Split.light || snapshot.split == Split.fresh) {
            store.nextDay
        } else {
            snapshot.split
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
     * Persists Cardio/Rest via [WorkoutStore.selectDayPlan] or activates a strength [Split]
     * (which clears any saved [DayPlanOverride] inside [WorkoutStore.switchTo]).
     */
    fun applySplitPill(
        pill: V5WorkoutSplitPill,
        store: WorkoutStore,
    ) {
        pill.dayPlanKind?.let { kind ->
            store.selectDayPlan(kind)
            return
        }
        val target = pill.coreSplit ?: return
        if (target == store.nextDay && !store.isReplay) {
            store.resumeRotation()
        } else {
            store.switchTo(target)
        }
    }

    fun applyMode(
        mode: V5WorkoutMode,
        store: WorkoutStore,
    ) {
        if (store.activeDayPlanOverride != null) {
            store.clearDayPlanOverride()
        }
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
        store.activeDayPlanOverride == null &&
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

    /**
     * Computes real planned workout stats strictly from [store] previews.
     * Never fabricates set counts or durations when unavailable (e.g. Cardio/Rest/empty gym).
     */
    fun computeWorkoutStats(
        store: WorkoutStore,
        snapshot: WorkoutStoreSnapshot,
        gym: Gym,
    ): TodayWorkoutStats {
        if (snapshot.dayPlanOverride != null || snapshot.exercises.isEmpty()) {
            return TodayWorkoutStats(minutes = null, totalSets = null, volumeText = null)
        }
        val previews = snapshot.exercises.mapNotNull { store.preview(it) }
        val workingSets = previews.flatMap { lift -> lift.sets.filterNot { it.isWarmup } }
        val totalSets = workingSets.size.takeIf { it > 0 }
        val totalVolume = workingSets.sumOf { it.load * it.reps }.roundToInt()
        val volumeText = when {
            totalSets == null -> null
            totalVolume > 0 -> "${String.format(Locale.US, "%,d", totalVolume)} ${gym.unit.rawValue}"
            else -> "Bodyweight"
        }
        val estimatedMinutes = store.timing?.estimatedMinutes
        return TodayWorkoutStats(
            minutes = estimatedMinutes,
            totalSets = totalSets,
            volumeText = volumeText,
        )
    }

    /**
     * Derives tomorrow's planned session strictly from [store.log.gym] and rotation.
     * Leaves duration/sets `null` (rendered as `—`) whenever a real plan cannot be computed.
     */
    fun computeTomorrowPreview(
        store: WorkoutStore,
        gym: Gym,
        scoreDate: LocalDate,
    ): TomorrowPreview {
        val nextSplit = store.upcomingDays.drop(1).firstOrNull() ?: store.nextDay
        val dayLabel = scoreDate.plusDays(1)
            .format(DateTimeFormatter.ofPattern("EEEE", Locale.US))
        val plannedExercises = store.log.planner(
            gym = gym,
            split = nextSplit,
            minutes = store.log.minutes,
            at = store.coachDate,
            including = store.recoveryActivities,
        ).exercises()

        val lifts = plannedExercises.mapNotNull { exercise ->
            val range = gym.range(exercise)
            val load = if (range != null) {
                store.log.suggestion(
                    exercise,
                    gym,
                    light = nextSplit == Split.light,
                    at = store.coachDate,
                )?.load ?: range.minimum
            } else {
                null
            }
            runCatching {
                PlannedLift.build(
                    exercise = exercise,
                    inGym = gym,
                    topLoad = load,
                    light = nextSplit == Split.light,
                    scheme = store.log.loadingScheme(exercise),
                    history = store.log.history,
                    goal = store.log.effectiveGoal,
                )
            }.getOrNull()
        }

        val workingSets = lifts.flatMap { lift -> lift.sets.filterNot { it.isWarmup } }
        val totalSets = workingSets.size.takeIf { it > 0 }
        val durationMin = lifts.takeIf { it.isNotEmpty() }
            ?.let { WorkoutTiming(it, store.log.minutes).estimatedMinutes }
        val openingSummary = lifts.firstOrNull()?.let { firstLift ->
            val firstWorking = firstLift.sets.filterNot { it.isWarmup }
            if (firstWorking.isNotEmpty()) {
                "${firstLift.exercise.title} ${firstWorking.size}×${firstWorking.first().reps}"
            } else {
                firstLift.exercise.title
            }
        } ?: ""

        return TomorrowPreview(
            dayLabel = dayLabel,
            title = nextSplit.rawValue,
            durationMinutes = durationMin,
            totalSets = totalSets,
            openingSummary = openingSummary,
        )
    }

    fun splitTitle(
        store: WorkoutStore,
        snapshot: WorkoutStoreSnapshot,
    ): String = when (snapshot.dayPlanOverride) {
        DayPlanKind.cardio -> "Cardio"
        DayPlanKind.rest -> "Rest Day"
        null -> snapshot.activeRoutineName ?: snapshot.split.rawValue
    }
}
