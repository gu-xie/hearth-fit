package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class RoutineReloadMode(val rawValue: String) {
    adapt("adapt"),
    updateWeights("updateWeights"),
    exact("exact");

    val label: String
        get() = when (this) {
            adapt -> "Adapt to gym"
            updateWeights -> "Update weights"
            exact -> "Keep saved"
        }

    val subtitle: String
        get() = when (this) {
            adapt -> "Swap unavailable or excluded lifts and adjust weights"
            updateWeights -> "Keep your rep scheme and refresh weights for this gym"
            exact -> "Keep saved exercises, reps and loads where they fit"
        }
}

@Serializable
data class SavedRoutineLift(
    @Serializable(with = UuidSerializer::class) val id: UUID = UUID.randomUUID(),
    val exercise: Exercise,
    val pinned: Boolean = false,
    val sets: List<SetTarget>,
    val weightUnconfirmed: Boolean? = null,
    @Serializable(with = UuidSerializer::class) val supersetID: UUID? = null
) {
    val workingSets: List<SetTarget>
        get() = sets.filter { !it.isWarmup }

    val hasCanonicalWarmups: Boolean
        get() {
            var seenWorking = false
            for (set in sets) {
                if (set.isWarmup) {
                    if (seenWorking) return false
                } else {
                    seenWorking = true
                }
            }
            return true
        }

    val topLoad: Double?
        get() {
            if (weightUnconfirmed == true) return null
            val heaviest = workingSets.maxOfOrNull { it.load } ?: return null
            return if (heaviest > 0.0) heaviest else null
        }

    val isValid: Boolean
        get() = sets.isNotEmpty() && workingSets.isNotEmpty() && sets.all { target ->
            target.reps in 1..999 &&
                target.load.isFiniteDouble() &&
                target.load in 0.0..2000.0 &&
                abs(target.load * 100.0 - (target.load * 100.0).swiftRounded()) < 1e-7
        }
}

@Serializable
data class SavedRoutine(
    @Serializable(with = UuidSerializer::class) val id: UUID = UUID.randomUUID(),
    val name: String,
    val split: Split,
    val minutes: Int,
    val unit: WeightUnit,
    val sourceGymName: String? = null,
    val defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
    val lifts: List<SavedRoutineLift>,
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant = Instant.now()
) {
    companion object {
        const val nameLimit: Int = 60

        private fun normalizeSupersets(lifts: List<SavedRoutineLift>): List<SavedRoutineLift> {
            val result = lifts.toMutableList()
            val seen = HashSet<UUID>()
            var i = 0
            while (i < result.size) {
                val id = result[i].supersetID
                if (id != null) {
                    if (seen.add(id) &&
                        i + 1 < result.size &&
                        result[i + 1].supersetID == id &&
                        result[i].hasCanonicalWarmups &&
                        result[i + 1].hasCanonicalWarmups
                    ) {
                        i += 2
                    } else {
                        for (j in result.indices) {
                            if (result[j].supersetID == id) {
                                result[j] = result[j].copy(supersetID = null)
                            }
                        }
                        i += 1
                    }
                } else {
                    i += 1
                }
            }
            return result
        }

        fun from(
            name: String,
            lifts: List<PlannedLift>,
            gym: Gym,
            split: Split,
            minutes: Int,
            pinned: Set<Exercise>,
            unconfirmedWeights: Set<Exercise> = emptySet(),
            defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
            updatedAt: Instant = Instant.now()
        ): SavedRoutine {
            val trimmed = name.trimSwiftWhitespace().takeGraphemes(nameLimit)
            val savedLifts = normalizeSupersets(
                lifts.map { lift ->
                    val isUnconfirmed = gym.range(lift.exercise) != null && lift.exercise in unconfirmedWeights
                    val savedSets = if (isUnconfirmed) {
                        lift.sets.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) }
                    } else {
                        lift.sets
                    }
                    SavedRoutineLift(
                        exercise = lift.exercise,
                        pinned = lift.exercise in pinned,
                        sets = savedSets,
                        weightUnconfirmed = if (isUnconfirmed) true else null,
                        supersetID = lift.supersetID
                    )
                }
            )
            return SavedRoutine(
                name = trimmed,
                split = split,
                minutes = minutes,
                unit = gym.unit,
                sourceGymName = gym.name,
                defaultMode = defaultMode,
                lifts = savedLifts,
                updatedAt = updatedAt
            )
        }

        fun from(
            name: String,
            session: TrainingSession,
            pinned: Set<Exercise> = emptySet(),
            defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
            updatedAt: Instant = Instant.now()
        ): SavedRoutine {
            val trimmed = name.trimSwiftWhitespace().takeGraphemes(nameLimit)
            val savedLifts = normalizeSupersets(
                session.plan.lifts.mapNotNull { planned ->
                    val performed = session.completed
                        .filter { it.exercise == planned.exercise }
                        .map { it.actual }
                    if (performed.none { !it.isWarmup }) return@mapNotNull null
                    SavedRoutineLift(
                        exercise = planned.exercise,
                        pinned = planned.exercise in pinned,
                        sets = performed,
                        supersetID = planned.supersetID
                    )
                }
            )
            return SavedRoutine(
                name = trimmed,
                split = session.plan.split,
                minutes = session.plan.minutes,
                unit = session.plan.gym.unit,
                sourceGymName = session.plan.gym.name,
                defaultMode = defaultMode,
                lifts = savedLifts,
                updatedAt = updatedAt
            )
        }
    }

    /**
     * Draft snapshots receive new IDs and timestamps on every export.
     */
    fun hasSameLineup(other: SavedRoutine): Boolean {
        if (name != other.name || split != other.split || unit != other.unit || lifts.size != other.lifts.size) {
            return false
        }
        return lifts.zip(other.lifts).all { (lhs, rhs) ->
            lhs.copy(id = rhs.id) == rhs
        }
    }

    val hasValidSupersets: Boolean
        get() {
            val seen = HashSet<UUID>()
            var i = 0
            while (i < lifts.size) {
                val id = lifts[i].supersetID
                if (id != null) {
                    if (!seen.add(id) ||
                        i + 1 >= lifts.size ||
                        lifts[i + 1].supersetID != id ||
                        !lifts[i].hasCanonicalWarmups ||
                        !lifts[i + 1].hasCanonicalWarmups
                    ) {
                        return false
                    }
                    i += 2
                } else {
                    i += 1
                }
            }
            return true
        }

    val isValid: Boolean
        get() {
            val trimmed = name.trimSwiftWhitespace()
            if (trimmed.graphemeCount() !in 1..nameLimit ||
                minutes !in VALID_WORKOUT_MINUTES ||
                lifts.isEmpty() ||
                !hasValidSupersets ||
                lifts.map { it.exercise }.toSet().size != lifts.size ||
                lifts.map { it.id }.toSet().size != lifts.size
            ) {
                return false
            }
            val addedStep = if (unit == WeightUnit.lb) 2.5 else 1.25
            val addedMax = if (unit == WeightUnit.lb) 200.0 else 100.0
            return lifts.all { lift ->
                if (!lift.isValid) return@all false
                if (lift.exercise.gear.any { it.isWeighted }) {
                    return@all true
                }
                if (lift.exercise.allowsAddedWeight) {
                    return@all lift.sets.all { target ->
                        target.load == 0.0 || (
                            target.load.isFiniteDouble() &&
                                target.load >= addedStep - 1e-7 &&
                                target.load <= addedMax + 1e-7 &&
                                abs(target.load / addedStep - (target.load / addedStep).swiftRounded()) < 1e-6
                            )
                    }
                }
                // Resistance bands remain strictly reps-only.
                lift.sets.all { it.load == 0.0 }
            }
        }
}

sealed class AdaptationChange {
    abstract val reason: String?

    data object Kept : AdaptationChange() {
        override val reason: String? = null
    }

    data class KeptWeightUpdated(override val reason: String) : AdaptationChange()
    data class Substituted(val replacement: Exercise, override val reason: String) : AdaptationChange()
    data class Omitted(override val reason: String) : AdaptationChange()

    val isChanged: Boolean
        get() = this !is Kept
}

data class AdaptedLift(
    val original: SavedRoutineLift,
    val exercise: Exercise?,
    val sets: List<SetTarget>,
    val topLoad: Double?,
    val change: AdaptationChange,
    val alternatives: List<Exercise>,
    val needsWeightReview: Boolean
) {
    val id: UUID
        get() = original.id
}

private fun clearInvalidPlannedSupersets(lifts: List<PlannedLift>): List<PlannedLift> {
    val result = lifts.toMutableList()
    val seen = HashSet<UUID>()
    var i = 0
    while (i < result.size) {
        val id = result[i].supersetID
        if (id != null) {
            if (seen.add(id) &&
                i + 1 < result.size &&
                result[i + 1].supersetID == id &&
                result[i].hasCanonicalWarmups &&
                result[i + 1].hasCanonicalWarmups
            ) {
                i += 2
            } else {
                for (j in result.indices) {
                    if (result[j].supersetID == id) {
                        result[j] = result[j].copy(supersetID = null)
                    }
                }
                i += 1
            }
        } else {
            i += 1
        }
    }
    return result
}

data class RoutineAdaptation(
    val routine: SavedRoutine,
    val targetGym: Gym,
    val mode: RoutineReloadMode,
    val lifts: List<AdaptedLift>
) {
    val plannedLifts: List<PlannedLift>
        get() {
            val raw = lifts.mapNotNull { lift ->
                val exercise = lift.exercise ?: return@mapNotNull null
                if (lift.sets.isEmpty()) return@mapNotNull null
                PlannedLift(exercise = exercise, sets = lift.sets, supersetID = lift.original.supersetID)
            }
            return clearInvalidPlannedSupersets(raw)
        }

    val loads: Map<Exercise, Double>
        get() {
            val result = LinkedHashMap<Exercise, Double>()
            for (lift in lifts) {
                val exercise = lift.exercise
                val load = lift.topLoad
                if (exercise != null && load != null && targetGym.allowsLoad(load, exercise)) {
                    result[exercise] = load
                }
            }
            return result
        }

    val keptPinned: Set<Exercise>
        get() = lifts.mapNotNull { lift ->
            if (lift.original.pinned) lift.exercise else null
        }.toSet()

    val substitutedCount: Int
        get() = lifts.count { it.change is AdaptationChange.Substituted }

    val omittedCount: Int
        get() = lifts.count { it.change is AdaptationChange.Omitted }

    val weightUpdatedCount: Int
        get() = lifts.count { it.change is AdaptationChange.KeptWeightUpdated }

    val hasChanges: Boolean
        get() = substitutedCount > 0 || omittedCount > 0 || weightUpdatedCount > 0

    val canApply: Boolean
        get() = plannedLifts.isNotEmpty()

    val summary: String
        get() {
            if (!canApply) {
                return "No lifts from ${routine.name} fit ${targetGym.name}."
            }
            val parts = mutableListOf<String>()
            if (substitutedCount > 0) {
                parts.add("$substitutedCount swapped")
            }
            if (omittedCount > 0) {
                parts.add("$omittedCount skipped")
            }
            if (weightUpdatedCount > 0) {
                parts.add("$weightUpdatedCount weight${if (weightUpdatedCount == 1) "" else "s"} updated")
            }
            if (parts.isEmpty()) {
                return "Ready as saved for ${targetGym.name}."
            }
            return parts.joinToString(" \u00B7 ")
        }
}

data class GymChange(
    val source: Gym,
    val target: Gym,
    val original: SavedRoutine,
    val draft: SavedRoutine,
    val recovery: Map<Muscle, Int>
) {
    val id: UUID
        get() = draft.id

    fun preview(
        log: TrainingLog,
        replacements: Map<UUID, Exercise> = emptyMap(),
        weights: Map<Exercise, Double> = emptyMap()
    ): RoutineAdaptation {
        return RoutineAdapter.adapt(
            routine = draft,
            to = target,
            log = log,
            mode = RoutineReloadMode.adapt,
            overrides = replacements,
            recovery = recovery,
            preservingLoads = true,
            weights = weights
        )
    }
}

object RoutineAdapter {
    fun adapt(
        routine: SavedRoutine,
        to: Gym,
        log: TrainingLog,
        mode: RoutineReloadMode,
        overrides: Map<UUID, Exercise> = emptyMap(),
        recovery: Map<Muscle, Int> = emptyMap(),
        preservingLoads: Boolean = false,
        weights: Map<Exercise, Double> = emptyMap(),
        at: Instant = Instant.now()
    ): RoutineAdaptation {
        val gym = to
        val count = routine.lifts.size
        val resolved = arrayOfNulls<AdaptedLift>(count)
        val used = HashSet<Exercise>()

        fun isEligible(exercise: Exercise): Boolean {
            return gym.supports(exercise) &&
                log.preferences[exercise] != Preference.excluded &&
                !(routine.split == Split.light && exercise.heavy)
        }

        fun sortedIndices(pinned: Boolean): List<Int> {
            return routine.lifts.indices.filter { routine.lifts[it].pinned == pinned }
        }

        val orderedIndices = sortedIndices(true) + sortedIndices(false)

        // Pass 1: Reserve valid explicit overrides and eligible originals (pinned first)
        // so substitutions never steal another lift's own eligible exercise.
        val pendingSubstitution = mutableListOf<Int>()
        for (index in orderedIndices) {
            val item = routine.lifts[index]
            val requested = overrides[item.id]
            if (requested != null && requested != item.exercise &&
                isEligible(requested) && requested !in used
            ) {
                used.add(requested)
                val reason = if (isEligible(item.exercise)) {
                    "Swapped to ${requested.title}."
                } else {
                    unavailabilityReason(item.exercise, gym, routine.split, log)
                }
                resolved[index] = buildSubstituted(
                    original = item,
                    replacement = requested,
                    reason = reason,
                    routine = routine,
                    gym = gym,
                    log = log,
                    at = at
                )
            } else if (isEligible(item.exercise) && item.exercise !in used) {
                used.add(item.exercise)
                resolved[index] = buildKept(
                    original = item,
                    routine = routine,
                    gym = gym,
                    log = log,
                    mode = if (preservingLoads) RoutineReloadMode.exact else mode,
                    at = at
                )
            } else {
                pendingSubstitution.add(index)
            }
        }

        // Pass 2: Handle unavailable, excluded, or override-conflicting lifts (pinned already ordered first).
        for (index in pendingSubstitution) {
            val item = routine.lifts[index]
            val reason = if (isEligible(item.exercise) && item.exercise in used) {
                "${item.exercise.title} is already selected on another slot in this routine."
            } else {
                unavailabilityReason(item.exercise, gym, routine.split, log)
            }
            val replacement = if (mode == RoutineReloadMode.adapt) {
                bestReplacement(item.exercise, gym, routine.split, log, recovery, used)
            } else {
                null
            }
            if (replacement != null) {
                used.add(replacement)
                resolved[index] = buildSubstituted(
                    original = item,
                    replacement = replacement,
                    reason = reason,
                    routine = routine,
                    gym = gym,
                    log = log,
                    at = at
                )
            } else {
                val omittedReason = if (mode == RoutineReloadMode.adapt) {
                    "$reason No replacement fits ${gym.name}."
                } else {
                    reason
                }
                resolved[index] = AdaptedLift(
                    original = item,
                    exercise = null,
                    sets = emptyList(),
                    topLoad = null,
                    change = AdaptationChange.Omitted(omittedReason),
                    alternatives = emptyList(),
                    needsWeightReview = false
                )
            }
        }

        // Pass 3: Populate non-duplicate eligible alternatives for every row.
        val finalized = routine.lifts.indices.mapNotNull { index ->
            val lift = resolved[index] ?: return@mapNotNull null
            val occupied = if (lift.exercise != null) used - lift.exercise else used
            val original = lift.original.exercise
            val candidates = Exercise.entries
                .filter { candidate ->
                    candidate != lift.exercise &&
                        (if (original.isCore) {
                            candidate.isCore
                        } else {
                            !candidate.isCore && candidate.muscle.group == original.muscle.group
                        }) &&
                        isEligible(candidate) &&
                        candidate !in occupied
                }
                .sortedBy { replacementScore(it, original, log, recovery) }
            lift.copy(alternatives = candidates)
        }.toMutableList()

        for (index in finalized.indices) {
            val lift = finalized[index]
            val exercise = lift.exercise ?: continue
            val top = weights[exercise] ?: continue
            if (gym.range(exercise)?.contains(top) != true) continue
            val sets = PlannedLift.retarget(
                lift.sets,
                exercise,
                top,
                gym,
                if (lift.original.weightUnconfirmed == true) log.loadingScheme(exercise) else null
            )
            finalized[index] = lift.copy(
                sets = sets,
                topLoad = top,
                needsWeightReview = false
            )
        }

        // Ensure Slot 1 dumbbell hero warm-up applies across all reload modes
        // without altering any existing working-set loads or reps.
        val finalExercises = finalized.mapNotNull { it.exercise }
        val firstIndex = finalized.indexOfFirst { it.exercise != null }
        if (firstIndex >= 0) {
            val first = finalized[firstIndex]
            val firstExercise = first.exercise
            if (firstExercise != null &&
                Planner.usesDumbbellHeroWarmup(firstExercise, finalExercises, routine.split) &&
                first.topLoad != null
            ) {
                val updatedSets = PlannedLift.withHeroWarmup(first.sets, firstExercise, gym)
                if (updatedSets != first.sets) {
                    val updatedChange = if (first.change == AdaptationChange.Kept) {
                        AdaptationChange.KeptWeightUpdated("Added a warm-up set for the first dumbbell lift.")
                    } else {
                        first.change
                    }
                    finalized[firstIndex] = first.copy(
                        sets = updatedSets,
                        change = updatedChange
                    )
                }
            }
        }

        return RoutineAdaptation(
            routine = routine,
            targetGym = gym,
            mode = mode,
            lifts = finalized
        )
    }

    private fun buildKept(
        original: SavedRoutineLift,
        routine: SavedRoutine,
        gym: Gym,
        log: TrainingLog,
        mode: RoutineReloadMode,
        at: Instant
    ): AdaptedLift {
        val exercise = original.exercise
        val range = gym.range(exercise)
        if (range == null || !range.isValid) {
            // H3: Preserve & convert added weight for bodyweight / pull-up lifts; keep bands reps-only.
            if (exercise.allowsAddedWeight) {
                return buildAddedWeightKept(original, routine, gym, log, mode, at)
            }
            val sets = original.sets.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) }
            return AdaptedLift(
                original = original,
                exercise = exercise,
                sets = sets,
                topLoad = null,
                change = AdaptationChange.Kept,
                alternatives = emptyList(),
                needsWeightReview = false
            )
        }

        val convertedSavedTop = original.topLoad?.let { routine.unit.convert(it, gym.unit) }

        if (mode == RoutineReloadMode.exact) {
            // H3: Unconfirmed saved weights always require review in Keep saved mode.
            if (original.weightUnconfirmed == true) {
                val sets = PlannedLift.retarget(original.sets, exercise, range.minimum, gym)
                return AdaptedLift(
                    original = original,
                    exercise = exercise,
                    sets = sets,
                    topLoad = null,
                    change = AdaptationChange.KeptWeightUpdated(
                        "Weight was not confirmed when saved \u2014 review before starting."
                    ),
                    alternatives = emptyList(),
                    needsWeightReview = true
                )
            }
            val rawTop = original.topLoad
            if (rawTop == null) {
                val sets = PlannedLift.retarget(original.sets, exercise, range.minimum, gym)
                return AdaptedLift(
                    original = original,
                    exercise = exercise,
                    sets = sets,
                    topLoad = null,
                    change = AdaptationChange.Kept,
                    alternatives = emptyList(),
                    needsWeightReview = true
                )
            }
            // M1: Snap each saved set independently instead of scaling all sets down.
            val independent = snapSetsIndependently(
                original.sets,
                routine.unit,
                gym.unit,
                range
            )
            // H1: Any saved working set below the target gym's minimum requires review — never clamp up silently.
            val lowLoad = independent.belowMinimumLoad
            if (lowLoad != null) {
                val reason = "Saved weight (${lowLoad.formatLoadLabel()} ${routine.unit.rawValue}) is below ${gym.name}\u2019s minimum (${range.minimum.formatLoadLabel()} ${gym.unit.rawValue}) \u2014 review before starting."
                return AdaptedLift(
                    original = original,
                    exercise = exercise,
                    sets = independent.sets,
                    topLoad = null,
                    change = AdaptationChange.KeptWeightUpdated(reason),
                    alternatives = emptyList(),
                    needsWeightReview = true
                )
            }
            val snappedTop = independent.sets.filter { !it.isWarmup }.maxOfOrNull { it.load } ?: range.minimum
            val effectiveMax = range.load(range.lastIndex)
            val change = when {
                independent.cappedAtMax && routine.unit != gym.unit -> AdaptationChange.KeptWeightUpdated(
                    "Converted from ${rawTop.formatLoadLabel()} ${routine.unit.rawValue}; sets above ${gym.name}\u2019s maximum were capped at ${effectiveMax.formatLoadLabel()} ${gym.unit.rawValue}."
                )
                independent.cappedAtMax -> AdaptationChange.KeptWeightUpdated(
                    "Sets above ${gym.name}\u2019s maximum were capped at ${effectiveMax.formatLoadLabel()} ${gym.unit.rawValue}."
                )
                routine.unit != gym.unit -> AdaptationChange.KeptWeightUpdated(
                    "Converted from ${rawTop.formatLoadLabel()} ${routine.unit.rawValue} to ${snappedTop.formatLoadLabel()} ${gym.unit.rawValue}."
                )
                independent.roundedDownAny -> AdaptationChange.KeptWeightUpdated(
                    "Adjusted down to fit ${gym.name}\u2019s available weights."
                )
                else -> AdaptationChange.Kept
            }
            return AdaptedLift(
                original = original,
                exercise = exercise,
                sets = independent.sets,
                topLoad = snappedTop,
                change = change,
                alternatives = emptyList(),
                needsWeightReview = false
            )
        }

        // .updateWeights and .adapt for an eligible original lift:
        // preserve varied rep counts & rebuild ascending heavy barbell ramps via PlannedLift.retarget.
        val suggestion = log.suggestion(
            lift = exercise,
            gym = gym,
            light = routine.split == Split.light,
            preserving = original.sets,
            at = at
        )
        val isHistorySuggestion = suggestion?.basis is WeightSuggestion.Basis.History
        val historyAboveMin = (suggestion?.basis as? WeightSuggestion.Basis.History)?.let { hist ->
            hist.reference.unit.convert(hist.reference.load, gym.unit) + 1e-6 >= range.minimum
        } ?: false

        val targetTop: Double?
        val needsReview: Boolean
        var reason: String? = null

        val rawTop = original.topLoad
        val suggestedLoad = suggestion?.load

        // H3: Unconfirmed saved weights only auto-confirm when backed by real logged history.
        if (original.weightUnconfirmed == true) {
            if (isHistorySuggestion && suggestedLoad != null) {
                targetTop = suggestedLoad
                needsReview = false
                reason = "Updated to ${suggestedLoad.formatLoadLabel()} ${gym.unit.rawValue} from recent training."
            } else {
                targetTop = null
                needsReview = true
                reason = "Weight was not confirmed when saved \u2014 review before starting."
            }
        } else if (rawTop != null && convertedSavedTop != null &&
            convertedSavedTop + 1e-6 < range.minimum && !historyAboveMin
        ) {
            // H1: Saved load converts below gym minimum with no heavier logged history — never jump silently.
            targetTop = null
            needsReview = true
            reason = "Saved weight (${rawTop.formatLoadLabel()} ${routine.unit.rawValue}) is below ${gym.name}\u2019s minimum (${range.minimum.formatLoadLabel()} ${gym.unit.rawValue}) \u2014 review before starting."
        } else if (suggestedLoad != null) {
            targetTop = suggestedLoad
            needsReview = false
            val differsFromSaved = if (convertedSavedTop == null) {
                true
            } else {
                abs(suggestedLoad - convertedSavedTop) > 1e-7
            }
            if (differsFromSaved) {
                reason = if (isHistorySuggestion) {
                    "Updated to ${suggestedLoad.formatLoadLabel()} ${gym.unit.rawValue} from recent training."
                } else if (convertedSavedTop != null && routine.unit != gym.unit &&
                    snapLoad(convertedSavedTop, range).load == suggestedLoad
                ) {
                    "Converted to ${suggestedLoad.formatLoadLabel()} ${gym.unit.rawValue} for ${gym.name}."
                } else {
                    "Updated to ${suggestedLoad.formatLoadLabel()} ${gym.unit.rawValue} for ${gym.name}."
                }
            }
        } else if (suggestion != null) {
            targetTop = null
            needsReview = true
            reason = "Below ${gym.name}\u2019s minimum (${range.minimum.formatLoadLabel()} ${gym.unit.rawValue}). Choose a weight."
        } else if (convertedSavedTop != null) {
            val snapped = snapLoad(convertedSavedTop, range)
            if (snapped.belowMinimum) {
                targetTop = null
                needsReview = true
                reason = "Below ${gym.name}\u2019s minimum (${range.minimum.formatLoadLabel()} ${gym.unit.rawValue}). Choose a weight."
            } else {
                targetTop = snapped.load
                needsReview = false
                if (routine.unit != gym.unit || snapped.roundedDown) {
                    reason = "Adjusted to ${snapped.load.formatLoadLabel()} ${gym.unit.rawValue} for ${gym.name}."
                }
            }
        } else {
            targetTop = null
            needsReview = true
        }

        // H2: Always use canonical PlannedLift.retarget so heavy lifts rebuild ascending barbell ramps.
        val sets = PlannedLift.retarget(
            original.sets,
            exercise,
            targetTop ?: range.minimum,
            gym,
            if (original.weightUnconfirmed == true) log.loadingScheme(exercise) else null
        )
        val setsAdjusted = sets != original.sets || routine.unit != gym.unit
        val change = reason?.let { AdaptationChange.KeptWeightUpdated(it) }
            ?: if (setsAdjusted) {
                AdaptationChange.KeptWeightUpdated("Adjusted to fit ${gym.name}\u2019s available weights.")
            } else {
                AdaptationChange.Kept
            }

        return AdaptedLift(
            original = original,
            exercise = exercise,
            sets = sets,
            topLoad = targetTop,
            change = change,
            alternatives = emptyList(),
            needsWeightReview = needsReview
        )
    }

    private fun buildAddedWeightKept(
        original: SavedRoutineLift,
        routine: SavedRoutine,
        gym: Gym,
        log: TrainingLog,
        mode: RoutineReloadMode,
        at: Instant
    ): AdaptedLift {
        val exercise = original.exercise
        val step = gym.addedWeightStep
        val maxLoad = gym.addedWeightMaximum

        fun snapAdded(raw: Double): Pair<Double, Boolean> {
            if (raw <= 0.0) return 0.0 to false
            val snapped = min(maxLoad, max(0.0, floor((raw + 1e-7) / step) * step))
            return snapped to (abs(snapped - raw) > 1e-7)
        }

        if (mode == RoutineReloadMode.exact) {
            var adjustedAny = false
            var cappedAtMax = false
            val sets = original.sets.map { set ->
                if (set.load <= 0.0) {
                    SetTarget(load = 0.0, reps = set.reps, isWarmup = set.isWarmup)
                } else {
                    val converted = routine.unit.convert(set.load, gym.unit)
                    if (converted > maxLoad + 1e-6) cappedAtMax = true
                    val (snapped, changed) = snapAdded(converted)
                    if (changed || routine.unit != gym.unit) adjustedAny = true
                    SetTarget(load = snapped, reps = set.reps, isWarmup = set.isWarmup)
                }
            }
            val top = sets.filter { !it.isWarmup }.maxOfOrNull { it.load }
            val nonZeroTop = top?.takeIf { it > 0.0 }
            val rawTop = original.topLoad
            val change = when {
                cappedAtMax -> AdaptationChange.KeptWeightUpdated(
                    "Added weight above ${gym.name}\u2019s limit was capped at +${maxLoad.formatLoadLabel()} ${gym.unit.rawValue}."
                )
                routine.unit != gym.unit && rawTop != null -> {
                    val targetLabel = nonZeroTop?.let { "+${it.formatLoadLabel()} ${gym.unit.rawValue}" } ?: "Bodyweight"
                    AdaptationChange.KeptWeightUpdated(
                        "Converted from +${rawTop.formatLoadLabel()} ${routine.unit.rawValue} to $targetLabel."
                    )
                }
                adjustedAny -> AdaptationChange.KeptWeightUpdated(
                    "Adjusted added weight to fit ${gym.name}\u2019s ${step.formatLoadLabel()} ${gym.unit.rawValue} steps."
                )
                else -> AdaptationChange.Kept
            }
            return AdaptedLift(
                original = original,
                exercise = exercise,
                sets = sets,
                topLoad = nonZeroTop,
                change = change,
                alternatives = emptyList(),
                needsWeightReview = false
            )
        }

        // A reduction to zero means bodyweight, even if the saved lift used extra weight.
        val suggestion = log.suggestion(
            lift = exercise,
            gym = gym,
            light = routine.split == Split.light,
            preserving = original.sets,
            at = at
        )
        val savedTop = original.topLoad
        val convertedTop = savedTop?.let { routine.unit.convert(it, gym.unit) }
        val targetTop: Double
        var reason: String? = null

        val suggestedLoad = suggestion?.load
        if (suggestedLoad != null) {
            targetTop = suggestedLoad
            if (abs(suggestedLoad - (convertedTop ?: 0.0)) > 1e-7) {
                val label = if (suggestedLoad > 0.0) {
                    "+${suggestedLoad.formatLoadLabel()} ${gym.unit.rawValue}"
                } else {
                    "bodyweight"
                }
                reason = "Updated to $label from recent training."
            }
        } else if (convertedTop != null && convertedTop > 0.0) {
            val (snappedLoad, changed) = snapAdded(convertedTop)
            targetTop = snappedLoad
            if (routine.unit != gym.unit || changed) {
                val label = if (targetTop > 0.0) {
                    "+${targetTop.formatLoadLabel()} ${gym.unit.rawValue}"
                } else {
                    "Bodyweight"
                }
                reason = "Adjusted added weight to $label for ${gym.name}."
            }
        } else {
            targetTop = 0.0
        }

        val sets = if (targetTop > 0.0) {
            PlannedLift.retarget(
                original.sets,
                exercise,
                targetTop,
                gym,
                log.loadingScheme(exercise)
            )
        } else {
            original.sets.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) }
        }
        return AdaptedLift(
            original = original,
            exercise = exercise,
            sets = sets,
            topLoad = if (targetTop > 0.0) targetTop else null,
            change = reason?.let { AdaptationChange.KeptWeightUpdated(it) } ?: AdaptationChange.Kept,
            alternatives = emptyList(),
            needsWeightReview = false
        )
    }

    private fun buildSubstituted(
        original: SavedRoutineLift,
        replacement: Exercise,
        reason: String,
        routine: SavedRoutine,
        gym: Gym,
        log: TrainingLog,
        at: Instant
    ): AdaptedLift {
        val light = routine.split == Split.light
        val range = gym.range(replacement)
        if (range == null || !range.isValid) {
            val sets = if (!original.exercise.heavy && !light) {
                original.workingSets.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = false) }
            } else {
                try {
                    PlannedLift.build(
                        replacement,
                        gym,
                        null,
                        light,
                        log.loadingScheme(replacement),
                        log.history,
                        null,
                        log.effectiveGoal
                    ).sets
                } catch (_: TrainingException) {
                    listOf(SetTarget(load = 0.0, reps = if (light) 6 else 10))
                }
            }
            return AdaptedLift(
                original = original,
                exercise = replacement,
                sets = sets,
                topLoad = null,
                change = AdaptationChange.Substituted(replacement, reason),
                alternatives = emptyList(),
                needsWeightReview = false
            )
        }

        val preserveReps = !replacement.heavy && !original.exercise.heavy && !light
        val template = if (preserveReps) {
            original.workingSets.map { SetTarget(load = 0.0, reps = it.reps) }
        } else {
            null
        }
        val suggestion = log.suggestion(
            lift = replacement,
            gym = gym,
            light = light,
            preserving = template,
            at = at
        )
        val isHistorySuggestion = suggestion?.basis is WeightSuggestion.Basis.History
        val confirmedTop: Double?
        val finalReason: String
        if (original.weightUnconfirmed == true && !isHistorySuggestion) {
            confirmedTop = null
            finalReason = "$reason Weight was not confirmed when saved \u2014 review before starting."
        } else {
            confirmedTop = suggestion?.load?.takeIf { range.contains(it) }
            finalReason = reason
        }
        val previewTop = confirmedTop ?: range.minimum
        val sets = if (template != null) {
            template.map { SetTarget(load = previewTop, reps = it.reps, isWarmup = false) }
        } else {
            try {
                PlannedLift.build(
                    replacement,
                    gym,
                    previewTop,
                    light,
                    log.loadingScheme(replacement),
                    log.history,
                    null,
                    log.effectiveGoal
                ).sets
            } catch (_: TrainingException) {
                listOf(SetTarget(load = previewTop, reps = if (light) 6 else 10))
            }
        }

        return AdaptedLift(
            original = original,
            exercise = replacement,
            sets = sets,
            topLoad = confirmedTop,
            change = AdaptationChange.Substituted(replacement, finalReason),
            alternatives = emptyList(),
            needsWeightReview = confirmedTop == null
        )
    }

    private data class SnappedSetsResult(
        val sets: List<SetTarget>,
        val cappedAtMax: Boolean,
        val roundedDownAny: Boolean,
        val belowMinimumLoad: Double?
    )

    private data class ProvisionalSet(
        val reps: Int,
        val isWarmup: Boolean,
        val snapped: Double
    )

    private fun snapSetsIndependently(
        originalSets: List<SetTarget>,
        sourceUnit: WeightUnit,
        targetUnit: WeightUnit,
        range: LoadRange
    ): SnappedSetsResult {
        var cappedAtMax = false
        var roundedDownAny = false
        var belowMinimumLoad: Double? = null
        val effectiveMax = range.load(range.lastIndex)

        val provisional = originalSets.map { set ->
            if (set.load <= 0.0) {
                ProvisionalSet(set.reps, set.isWarmup, range.minimum)
            } else {
                val converted = sourceUnit.convert(set.load, targetUnit)
                if (converted + 1e-6 < range.minimum) {
                    if (!set.isWarmup) {
                        belowMinimumLoad = min(belowMinimumLoad ?: set.load, set.load)
                    }
                    ProvisionalSet(set.reps, set.isWarmup, range.minimum)
                } else if (converted > effectiveMax + 1e-6) {
                    cappedAtMax = true
                    ProvisionalSet(set.reps, set.isWarmup, effectiveMax)
                } else {
                    val snapped = range.load(range.indexAtOrBelow(converted))
                    if (snapped < converted - 1e-6) {
                        roundedDownAny = true
                    }
                    ProvisionalSet(set.reps, set.isWarmup, snapped)
                }
            }
        }

        val firstWorkingLoad = provisional.firstOrNull { !it.isWarmup }?.snapped ?: effectiveMax
        val sets = provisional.map { entry ->
            val load = if (entry.isWarmup) min(entry.snapped, firstWorkingLoad) else entry.snapped
            SetTarget(load = load, reps = entry.reps, isWarmup = entry.isWarmup)
        }
        return SnappedSetsResult(sets, cappedAtMax, roundedDownAny, belowMinimumLoad)
    }

    private data class SnappedLoadResult(
        val load: Double,
        val roundedDown: Boolean,
        val belowMinimum: Boolean
    )

    private fun snapLoad(raw: Double, range: LoadRange): SnappedLoadResult {
        if (!raw.isFiniteDouble() || raw + 1e-7 < range.minimum) {
            return SnappedLoadResult(range.minimum, roundedDown = false, belowMinimum = true)
        }
        val snapped = range.load(range.indexAtOrBelow(raw))
        return SnappedLoadResult(snapped, roundedDown = snapped < raw - 1e-7, belowMinimum = false)
    }

    private fun unavailabilityReason(
        exercise: Exercise,
        gym: Gym,
        split: Split,
        log: TrainingLog
    ): String {
        if (log.preferences[exercise] == Preference.excluded) {
            return "${exercise.title} is excluded in your preferences."
        }
        if (split == Split.light && exercise.heavy) {
            return "Heavy barbell lifts are skipped on a light day."
        }
        val missing = exercise.gear - gym.equipment
        if (missing.isEmpty() && gym.singleDumbbell == true && exercise.perHand) {
            return "${exercise.title} needs a pair of dumbbells. ${gym.name} has one dumbbell."
        }
        val labels = missing.map { it.label.lowercase() }.sorted()
        val formatted = when (labels.size) {
            0 -> "different equipment"
            1 -> labels[0]
            2 -> "${labels[0]} and ${labels[1]}"
            else -> labels.dropLast(1).joinToString(", ") + " and " + labels.last()
        }
        return "${gym.name} lacks the $formatted needed for ${exercise.title.lowercase()}."
    }

    private fun bestReplacement(
        exercise: Exercise,
        gym: Gym,
        split: Split,
        log: TrainingLog,
        recovery: Map<Muscle, Int>,
        excluding: Set<Exercise>
    ): Exercise? {
        return Exercise.entries
            .filter { candidate ->
                candidate != exercise &&
                    (if (exercise.isCore) {
                        candidate.isCore
                    } else {
                        !candidate.isCore && candidate.muscle.group == exercise.muscle.group
                    }) &&
                    gym.supports(candidate) &&
                    log.preferences[candidate] != Preference.excluded &&
                    !(split == Split.light && candidate.heavy) &&
                    candidate !in excluding
            }
            .minWithOrNull(compareBy { replacementScore(it, exercise, log, recovery) })
    }

    private fun replacementScore(
        candidate: Exercise,
        original: Exercise,
        log: TrainingLog,
        recovery: Map<Muscle, Int>
    ): Int {
        val preference = (log.preferences[candidate] ?: Preference.neutral).rank
        val muscleTier = when {
            candidate.muscle == original.muscle && candidate.heavy == original.heavy -> 0
            candidate.muscle == original.muscle -> 1
            else -> 2
        }
        val sameMovement = if (candidate.movement == original.movement) 0 else 1
        val noEquipment = if (candidate.gear.isEmpty()) 1 else 0
        val fatigue = 100 - (recovery[candidate.muscle] ?: 100)
        return preference * 1000 + muscleTier * 200 + sameMovement * 60 + fatigue + noEquipment
    }
}
