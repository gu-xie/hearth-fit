package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

@Serializable
data class SetTarget(
    val load: Double,
    val reps: Int,
    val isWarmup: Boolean = false
)

@Serializable
data class PlannedLift(
    val exercise: Exercise,
    val sets: List<SetTarget>,
    @Serializable(with = UuidSerializer::class)
    val supersetID: UUID? = null
) {
    val id: Exercise get() = exercise
    val warmups: Int get() = sets.count { it.isWarmup }
    val workingSets: Int get() = sets.size - warmups

    /**
     * Warm-up sets must form a contiguous prefix before working sets.
     */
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

    companion object {
        fun build(
            exercise: Exercise,
            inGym: Gym,
            topLoad: Double?,
            light: Boolean,
            scheme: LoadingScheme? = null,
            history: List<TrainingSession> = emptyList(),
            before: Instant? = null,
            goal: TrainingGoal = TrainingGoal.balanced,
            heroWarmup: Boolean = false
        ): PlannedLift {
            if (!inGym.supports(exercise) || (light && exercise.heavy)) {
                throw TrainingException(TrainingError.unsupported)
            }
            val range = inGym.range(exercise)
            val load = if (exercise.isCore && topLoad == null) 0.0 else (topLoad ?: 0.0)
            if (!inGym.allowsLoad(load, exercise)) {
                throw TrainingException(TrainingError.invalidLoad)
            }
            val effectiveScheme = scheme ?: exercise.defaultScheme(forGoal = goal)
            val strictPlates = exercise.tier == ExerciseTier.heavyCompound && inGym.barPlates != null
            val working = LoadingSchemeBuilder.workingSets(
                forExercise = exercise,
                topLoad = load,
                inRange = range,
                scheme = effectiveScheme,
                light = light,
                history = history,
                before = before,
                unit = inGym.unit,
                goal = goal,
                plates = if (exercise.tier == ExerciseTier.heavyCompound) inGym.effectiveBarPlates else null,
                pairs = inGym.barPlatePairs,
                strictPlates = strictPlates
            )
            val firstWork = working.firstOrNull()?.load
            val warmups = when {
                exercise.tier == ExerciseTier.heavyCompound && !light && range != null && firstWork != null ->
                    LoadingSchemeBuilder.warmups(
                        forExercise = exercise,
                        firstWorkingLoad = firstWork,
                        inRange = range,
                        plates = inGym.effectiveBarPlates,
                        unit = inGym.unit,
                        pairs = inGym.barPlatePairs,
                        strictPlates = strictPlates
                    )
                heroWarmup && exercise.isDumbbellHero && !light && range != null && firstWork != null ->
                    LoadingSchemeBuilder.dumbbellHeroWarmups(firstWorkingLoad = firstWork, inRange = range)
                else -> emptyList()
            }
            return PlannedLift(exercise = exercise, sets = warmups + working)
        }

        /**
         * Inserts a single dumbbell hero warm-up derived from the first working set
         * without altering any existing working-set loads or reps.
         */
        fun withHeroWarmup(
            sets: List<SetTarget>,
            forExercise: Exercise,
            inGym: Gym
        ): List<SetTarget> {
            if (!forExercise.isDumbbellHero || sets.any { it.isWarmup }) return sets
            val range = inGym.range(forExercise) ?: return sets
            val firstWork = sets.firstOrNull { !it.isWarmup }?.load ?: return sets
            val warmups = LoadingSchemeBuilder.dumbbellHeroWarmups(firstWorkingLoad = firstWork, inRange = range)
            return warmups + sets
        }

        /**
         * Canonical set-retargeting used by RoutineAdapter, WorkoutStore, and ExerciseView.
         * Rebuilds ascending heavy barbell ramps whenever a heavy lift's top load changes,
         * preserves scheme patterns (e.g. top set + back-off) and added bodyweight loads,
         * and preserves custom varied working rep counts (e.g. 12, 10, 8).
         */
        fun retarget(
            sets: List<SetTarget>,
            forExercise: Exercise,
            to: Double,
            inGym: Gym,
            scheme: LoadingScheme? = null,
            heroWarmup: Boolean = false
        ): List<SetTarget> {
            val working = sets.filter { !it.isWarmup }
            val warmups = sets.filter { it.isWarmup }

            val range = inGym.range(forExercise)
            if (range == null) {
                if (forExercise.allowsAddedWeight) {
                    val snapped = if (to <= 0.0) {
                        0.0
                    } else {
                        val step = inGym.addedWeightStep
                        val clamped = min(to, inGym.addedWeightMaximum)
                        (floor(clamped / step) * step * 100.0).roundAwayFromZero() / 100.0
                    }
                    val addedSchemeMatches = when (scheme) {
                        LoadingScheme.topSetBackOff ->
                            snapped <= 0.0 || working.size < 2 ||
                                (working[0].load > working[1].load + 1e-6 &&
                                    working.drop(1).all { abs(it.load - working[1].load) < 1e-6 })
                        LoadingScheme.rampPyramid ->
                            snapped <= 0.0 || working.size < 2 ||
                                working.zipWithNext().all { (a, b) -> a.load < b.load }
                        else -> true
                    }
                    val existingTop = working.maxOfOrNull { it.load } ?: 0.0
                    if (working.isNotEmpty() &&
                        abs(existingTop - snapped) < 1e-6 &&
                        sets.all { inGym.allowsLoad(it.load, forExercise) } &&
                        addedSchemeMatches
                    ) {
                        return sets
                    }
                    val looksLikeAddedBackOff = scheme == LoadingScheme.topSetBackOff ||
                        (working.size >= 2 && working[0].load > working[1].load + 1e-6 &&
                            working.drop(1).all { abs(it.load - working[1].load) < 1e-6 })
                    if (snapped > 0.0 && looksLikeAddedBackOff) {
                        val step = inGym.addedWeightStep
                        val maxStep = (snapped / step).roundAwayFromZero().toInt()
                        val backOffRaw = min(max(0, maxStep - 1), floor((snapped * 0.85) / step).toInt())
                        val backOffLoad = (backOffRaw.toDouble() * step * 100.0).roundAwayFromZero() / 100.0
                        return sets.mapIndexed { idx, set ->
                            if (set.isWarmup) {
                                SetTarget(load = 0.0, reps = set.reps, isWarmup = true)
                            } else {
                                val workIdx = sets.take(idx).count { !it.isWarmup }
                                SetTarget(
                                    load = if (workIdx == 0) snapped else backOffLoad,
                                    reps = set.reps,
                                    isWarmup = false
                                )
                            }
                        }
                    }
                    if (scheme != null && snapped > 0.0 && scheme == LoadingScheme.rampPyramid) {
                        return LoadingSchemeBuilder.workingSets(
                            forExercise = forExercise,
                            topLoad = snapped,
                            inRange = null,
                            scheme = scheme,
                            light = false,
                            history = emptyList(),
                            unit = inGym.unit
                        )
                    }
                    return sets.map {
                        SetTarget(
                            load = if (it.isWarmup) 0.0 else snapped,
                            reps = it.reps,
                            isWarmup = it.isWarmup
                        )
                    }
                }
                return sets.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) }
            }

            val end = range.indexAtOrBelow(to)
            val snappedTop = range.load(at = end)

            val strictPlates = forExercise.tier == ExerciseTier.heavyCompound && inGym.barPlates != null
            val platesOK = !forExercise.heavy || inGym.barPlates == null || sets.all {
                inGym.platesPerSide(it.load) != null
            }
            val schemeMatches = when {
                scheme == LoadingScheme.topSetBackOff ->
                    end == 0 || working.size < 2 ||
                        (working[0].load > working[1].load + 1e-6 &&
                            working.drop(1).all { abs(it.load - working[1].load) < 1e-6 })
                scheme == LoadingScheme.rampPyramid && forExercise.heavy ->
                    end < 5 || working.size < 2 ||
                        working.map { it.reps } != listOf(5, 4, 3) ||
                        working.zipWithNext().all { (a, b) -> a.load < b.load }
                else -> true
            }
            val existingTop = working.maxOfOrNull { it.load } ?: 0.0
            if (working.isNotEmpty() &&
                abs(existingTop - snappedTop) < 1e-6 &&
                sets.all { range.contains(it.load) } &&
                warmups.all { it.load <= snappedTop } &&
                platesOK &&
                schemeMatches
            ) {
                return if (heroWarmup) withHeroWarmup(sets, forExercise, inGym) else sets
            }

            // Preserve top-set + back-off load drop pattern if present in saved sets or requested scheme.
            val looksLikeBackOff = scheme == LoadingScheme.topSetBackOff ||
                (working.size >= 2 && working[0].load > working[1].load + 1e-6 &&
                    working.drop(1).all { abs(it.load - working[1].load) < 1e-6 })
            if (looksLikeBackOff) {
                val backOffLoad = if (forExercise.tier == ExerciseTier.heavyCompound) {
                    LoadingSchemeBuilder.heavyBackOffLoad(
                        end = end,
                        top = snappedTop,
                        inRange = range,
                        plates = inGym.effectiveBarPlates,
                        unit = inGym.unit,
                        pairs = inGym.barPlatePairs,
                        strictPlates = strictPlates
                    )
                } else {
                    val backOffIndex = if (end == 0) 0 else min(end - 1, range.indexAtOrBelow(snappedTop * 0.85))
                    range.load(at = backOffIndex)
                }
                val newWork = working.mapIndexed { idx, set ->
                    SetTarget(
                        load = if (idx == 0) snappedTop else backOffLoad,
                        reps = set.reps,
                        isWarmup = false
                    )
                }
                val newWarmups = if (forExercise.heavy) {
                    LoadingSchemeBuilder.warmups(
                        forExercise = forExercise,
                        firstWorkingLoad = snappedTop,
                        inRange = range,
                        plates = inGym.effectiveBarPlates,
                        unit = inGym.unit,
                        pairs = inGym.barPlatePairs,
                        strictPlates = strictPlates
                    )
                } else {
                    scaledWarmups(warmups, forExercise = forExercise, topLoad = snappedTop, end = end, inRange = range)
                }
                val combined = newWarmups + newWork
                return if (heroWarmup) withHeroWarmup(combined, forExercise, inGym) else combined
            }

            if (forExercise.heavy) {
                val standard = LoadingSchemeBuilder.workingSets(
                    forExercise = forExercise,
                    topLoad = snappedTop,
                    inRange = range,
                    scheme = scheme ?: LoadingScheme.rampPyramid,
                    light = false,
                    history = emptyList(),
                    unit = inGym.unit,
                    plates = inGym.effectiveBarPlates,
                    pairs = inGym.barPlatePairs,
                    strictPlates = strictPlates
                )
                val rampWarmups = LoadingSchemeBuilder.warmups(
                    forExercise = forExercise,
                    firstWorkingLoad = standard.firstOrNull()?.load ?: snappedTop,
                    inRange = range,
                    plates = inGym.effectiveBarPlates,
                    unit = inGym.unit,
                    pairs = inGym.barPlatePairs,
                    strictPlates = strictPlates
                )
                if (working.isEmpty() || working.map { it.reps } == listOf(5, 4, 3)) {
                    return rampWarmups + standard
                }
                val customWork = working.map { SetTarget(load = snappedTop, reps = it.reps, isWarmup = false) }
                return rampWarmups + customWork
            }

            val newWarmups = scaledWarmups(warmups, forExercise = forExercise, topLoad = snappedTop, end = end, inRange = range)
            val newWork = working.map { SetTarget(load = snappedTop, reps = it.reps, isWarmup = false) }
            val combined = newWarmups + newWork
            return if (heroWarmup) withHeroWarmup(combined, forExercise, inGym) else combined
        }

        private fun scaledWarmups(
            warmups: List<SetTarget>,
            forExercise: Exercise,
            topLoad: Double,
            end: Int,
            inRange: LoadRange
        ): List<SetTarget> {
            if (warmups.isEmpty()) return emptyList()
            if (!forExercise.heavy && warmups.size == 1) {
                if (end <= 0) return emptyList()
                val index = min(end - 1, inRange.indexAtOrBelow(topLoad * 0.65))
                return listOf(SetTarget(load = inRange.load(at = index), reps = warmups[0].reps, isWarmup = true))
            }
            val ratios = listOf(0.0, 0.40, 0.60, 0.80)
            var previous = -1
            val cap = max(0, end - 1)
            val result = mutableListOf<SetTarget>()
            for ((idx, set) in warmups.withIndex()) {
                val ratio = if (idx < ratios.size) ratios[idx] else 0.80
                val proposed = inRange.indexAtOrBelow(topLoad * ratio)
                val bounded = min(max(proposed, previous + 1), cap)
                val clamped = min(bounded, end)
                result.add(SetTarget(load = inRange.load(at = clamped), reps = set.reps, isWarmup = true))
                previous = clamped
            }
            return result
        }
    }
}

data class SetSlot(
    val lift: Int,
    val set: Int
)

@Serializable
data class WorkoutPlan(
    val gym: Gym,
    val split: Split,
    val minutes: Int,
    val lifts: List<PlannedLift>,
    val isReplay: Boolean? = null,
    val isCustom: Boolean? = null
) {
    // Only the first stage of a manually built workout may have no lifts.
    val isEmptyCustom: Boolean get() = lifts.isEmpty() && isCustom == true && isReplay != true

    val totalSets: Int get() = lifts.sumOf { it.sets.size }

    val timing: WorkoutTiming get() = WorkoutTiming(lifts = lifts, minutes = minutes)

    /**
     * Every non-nil supersetID must appear on an exact pair of two adjacent lifts
     * whose warm-up sets form a contiguous prefix before working sets.
     */
    val hasValidSupersets: Boolean
        get() {
            val seen = mutableSetOf<UUID>()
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

    fun orderedSetSlots(): List<SetSlot> {
        val slots = mutableListOf<SetSlot>()
        var i = 0
        while (i < lifts.size) {
            val id = lifts[i].supersetID
            if (i + 1 < lifts.size && id != null && lifts[i + 1].supersetID == id) {
                val firstWarmups = lifts[i].sets.indices.filter { lifts[i].sets[it].isWarmup }
                val secondWarmups = lifts[i + 1].sets.indices.filter { lifts[i + 1].sets[it].isWarmup }
                val firstWork = lifts[i].sets.indices.filter { !lifts[i].sets[it].isWarmup }
                val secondWork = lifts[i + 1].sets.indices.filter { !lifts[i + 1].sets[it].isWarmup }
                for (idx in firstWarmups) slots.add(SetSlot(lift = i, set = idx))
                for (idx in secondWarmups) slots.add(SetSlot(lift = i + 1, set = idx))
                val rounds = max(firstWork.size, secondWork.size)
                for (round in 0 until rounds) {
                    if (round < firstWork.size) slots.add(SetSlot(lift = i, set = firstWork[round]))
                    if (round < secondWork.size) slots.add(SetSlot(lift = i + 1, set = secondWork[round]))
                }
                i += 2
            } else {
                for (setIndex in lifts[i].sets.indices) {
                    slots.add(SetSlot(lift = i, set = setIndex))
                }
                i += 1
            }
        }
        return slots
    }

    fun supersetPartner(of: Int): Int? {
        if (of !in lifts.indices) return null
        val id = lifts[of].supersetID ?: return null
        if (of + 1 < lifts.size && lifts[of + 1].supersetID == id) return of + 1
        if (of > 0 && lifts[of - 1].supersetID == id) return of - 1
        return null
    }

    fun supersetRoundLabel(at: SetPosition): String? {
        val partner = supersetPartner(of = at.lift) ?: return null
        val lift = lifts[at.lift]
        if (at.set !in lift.sets.indices || lift.sets[at.set].isWarmup) return null
        val workIndices = lift.sets.indices.filter { !lift.sets[it].isWarmup }
        val roundIndex = workIndices.indexOf(at.set)
        if (roundIndex < 0) return null
        val totalRounds = max(workIndices.size, lifts[partner].workingSets)
        return "Superset · Round ${roundIndex + 1} of $totalRounds"
    }
}

data class SetPosition(
    val workout: UUID,
    val lift: Int,
    val set: Int,
    val exercise: Exercise,
    val target: SetTarget
)

/**
 * Keep only the fields the lifter changed. Correcting the prior set can
 * change the prescription without displacing a weight or rep choice.
 */
@Serializable
data class SetAdjustment(
    @Serializable(with = UuidSerializer::class)
    val workout: UUID,
    val exercise: Exercise,
    val set: Int,
    val load: Double? = null,
    val reps: Int? = null
) {
    companion object {
        fun create(position: SetPosition, target: SetTarget): SetAdjustment? {
            val load = if (position.target.load == target.load) null else target.load
            val reps = if (position.target.reps == target.reps) null else target.reps
            if (load == null && reps == null) return null
            return SetAdjustment(
                workout = position.workout,
                exercise = position.exercise,
                set = position.set,
                load = load,
                reps = reps
            )
        }
    }

    fun matches(position: SetPosition?): Boolean {
        // The plan contains at most one lift for each exercise.
        if (position == null) return false
        return workout == position.workout && exercise == position.exercise && set == position.set
    }

    fun target(forPosition: SetPosition): SetTarget {
        if (!matches(forPosition)) return forPosition.target
        return forPosition.target.copy(
            load = load ?: forPosition.target.load,
            reps = reps ?: forPosition.target.reps
        )
    }
}

fun MutableList<PlannedLift>.clearInvalidSupersets() {
    val seen = mutableSetOf<UUID>()
    var i = 0
    while (i < size) {
        val id = this[i].supersetID
        if (id != null) {
            if (seen.add(id) &&
                i + 1 < size &&
                this[i + 1].supersetID == id &&
                this[i].hasCanonicalWarmups &&
                this[i + 1].hasCanonicalWarmups
            ) {
                i += 2
            } else {
                for (j in indices) {
                    if (this[j].supersetID == id) {
                        this[j] = this[j].copy(supersetID = null)
                    }
                }
                i += 1
            }
        } else {
            i += 1
        }
    }
}

fun List<PlannedLift>.clearingInvalidSupersets(): List<PlannedLift> =
    toMutableList().apply { clearInvalidSupersets() }

@Serializable
data class LoggedSet(
    @Serializable(with = UuidSerializer::class)
    val id: UUID? = null,
    val exercise: Exercise,
    val actual: SetTarget,
    val repsInReserve: Int? = null,
    @Serializable(with = InstantSerializer::class)
    val loggedAt: Instant
)

@Serializable
data class TrainingSession(
    @Serializable(with = UuidSerializer::class)
    val id: UUID = UUID.randomUUID(),
    val plan: WorkoutPlan,
    @Serializable(with = InstantSerializer::class)
    val startedAt: Instant,
    val completed: List<LoggedSet> = emptyList(),
    val preparedSet: SetAdjustment? = null,
    @Serializable(with = InstantSerializer::class)
    val restStartedAt: Instant? = null,
    @Serializable(with = InstantSerializer::class)
    val restUntil: Instant? = null,
    @Serializable(with = InstantSerializer::class)
    val finishedAt: Instant? = null,
    val review: WorkoutReview? = null
) {
    companion object {
        const val restAdjustmentStep: Int = 15
        const val maximumRestDuration: Double = 15.0 * 60.0
        const val maximumRestDurationSeconds: Long = 15L * 60L

        fun create(plan: WorkoutPlan, startedAt: Instant): TrainingSession {
            if ((plan.lifts.isEmpty() && !plan.isEmptyCustom) ||
                plan.lifts.any { it.sets.isEmpty() } || !plan.hasValidSupersets
            ) {
                throw TrainingException(TrainingError.emptyPlan)
            }
            return TrainingSession(
                id = UUID.randomUUID(),
                plan = plan,
                startedAt = startedAt
            )
        }
    }

    val workingSets: List<LoggedSet>
        get() = completed.filter { !it.actual.isWarmup }

    /**
     * A Core finisher can accompany any split, but can't complete a split by itself.
     */
    val hasSplitWork: Boolean
        get() = completed.any { !it.actual.isWarmup && !it.exercise.isCore }

    /**
     * Deterministic identifier for the active rest period so stale Lock Screen
     * or notification button taps cannot mutate a newer rest or session.
     */
    val currentRestToken: String?
        get() {
            if (restUntil == null) return null
            return completed.lastOrNull()?.id?.toString()?.uppercase() ?: "count-${completed.size}"
        }

    /**
     * Index of the first lift that has zero logged sets (and sits after all started lifts
     * and any already-started superset partner). Mutations at `>= firstUnstartedLiftIndex`
     * never shift completed slots or break an in-progress superset pair.
     */
    val firstUnstartedLiftIndex: Int
        get() {
            if (completed.isEmpty()) return 0
            val startedLifts = plan.orderedSetSlots().take(completed.size).map { it.lift }
            var first = startedLifts.maxOrNull()?.let { it + 1 } ?: 0
            if (first > 0 && first < plan.lifts.size && plan.supersetPartner(of = first - 1) == first) {
                first += 1
            }
            return first
        }

    fun effectiveTarget(lift: Int, set: Int): SetTarget {
        if (lift !in plan.lifts.indices || set !in plan.lifts[lift].sets.indices) {
            return SetTarget(load = 0.0, reps = 1)
        }
        val plannedLift = plan.lifts[lift]
        val planned = plannedLift.sets[set]
        if (planned.isWarmup) return planned
        val completedForLift = completed.filter { it.exercise == plannedLift.exercise }
        val prevIndex = (min(set, completedForLift.size) - 1 downTo 0)
            .firstOrNull { !plannedLift.sets[it].isWarmup && !completedForLift[it].actual.isWarmup }
            ?: return planned
        val prevPrescribed = plannedLift.sets[prevIndex]
        val prevActual = completedForLift[prevIndex].actual

        val load = when {
            abs(prevActual.load - prevPrescribed.load) < 1e-7 -> planned.load
            abs(planned.load - prevPrescribed.load) < 1e-7 -> prevActual.load
            else -> {
                val range = plan.gym.range(plannedLift.exercise)
                if (range != null) {
                    val desired = prevActual.load + (planned.load - prevPrescribed.load)
                    val clamped = min(range.maximum, max(range.minimum, desired))
                    range.load(at = range.indexAtOrBelow(clamped))
                } else if (plannedLift.exercise.allowsAddedWeight) {
                    val step = plan.gym.addedWeightStep
                    val delta = planned.load - prevPrescribed.load
                    val raw = min(plan.gym.addedWeightMaximum, max(0.0, prevActual.load + delta))
                    val snapped = ((raw / step).roundAwayFromZero() * step * 100.0).roundAwayFromZero() / 100.0
                    min(plan.gym.addedWeightMaximum, max(0.0, snapped))
                } else {
                    planned.load
                }
            }
        }

        val reps = when {
            prevActual.reps == prevPrescribed.reps -> planned.reps
            planned.reps == prevPrescribed.reps -> prevActual.reps
            else -> min(999, max(1, prevActual.reps + (planned.reps - prevPrescribed.reps)))
        }
        return SetTarget(load = load, reps = reps, isWarmup = false)
    }

    private val prescribedNext: SetPosition?
        get() {
            if (finishedAt != null) return null
            val slots = plan.orderedSetSlots()
            if (completed.size >= slots.size) return null
            val slot = slots[completed.size]
            val lift = plan.lifts[slot.lift]
            return SetPosition(
                workout = id,
                lift = slot.lift,
                set = slot.set,
                exercise = lift.exercise,
                target = effectiveTarget(lift = slot.lift, set = slot.set)
            )
        }

    val next: SetPosition?
        get() {
            val position = prescribedNext ?: return null
            val prepared = preparedSet ?: return position
            return position.copy(target = prepared.target(position))
        }

    private fun validateSet(forExercise: Exercise, load: Double, reps: Int, effort: Int?) {
        if (!plan.gym.allowsLoad(load, forExercise)) throw TrainingException(TrainingError.invalidLoad)
        if (reps !in 1..999) throw TrainingException(TrainingError.invalidReps)
        if (effort != null && effort !in 0..4) throw TrainingException(TrainingError.invalidEffort)
    }

    private fun discardingDisplacedTarget(): TrainingSession {
        val prepared = preparedSet
        return if (prepared != null && !prepared.matches(prescribedNext)) copy(preparedSet = null) else this
    }

    fun preparingNext(position: SetPosition, load: Double, reps: Int): TrainingSession {
        val base = prescribedNext
        if (position != next || base == null) throw TrainingException(TrainingError.staleSet)
        validateSet(forExercise = position.exercise, load = load, reps = reps, effort = null)
        val target = SetTarget(load = load, reps = reps, isWarmup = base.target.isWarmup)
        return copy(preparedSet = SetAdjustment.create(position = base, target = target))
    }

    fun addingLift(lift: PlannedLift): TrainingSession {
        if (finishedAt != null) throw TrainingException(TrainingError.staleSet)
        if (!plan.gym.supports(lift.exercise) ||
            (plan.split == Split.light && lift.exercise.heavy) ||
            plan.lifts.any { it.exercise == lift.exercise }
        ) {
            throw TrainingException(TrainingError.unsupported)
        }
        if (lift.sets.isEmpty() ||
            !lift.sets.all { it.reps in 1..999 && plan.gym.allowsLoad(it.load, lift.exercise) }
        ) {
            throw TrainingException(TrainingError.invalidLoad)
        }
        val appended = lift.copy(supersetID = null)
        return copy(plan = plan.copy(lifts = plan.lifts + appended))
    }

    fun canSwapLift(index: Int): Boolean =
        finishedAt == null && index in plan.lifts.indices &&
            (index >= firstUnstartedLiftIndex ||
                (next?.lift == index && plan.supersetPartner(index) == null))

    fun swappingLift(original: Exercise, replacement: PlannedLift): TrainingSession {
        val index = plan.lifts.indexOfFirst { it.exercise == original }
        if (!canSwapLift(index)) throw TrainingException(TrainingError.staleSet)
        // Reuse addition validation without committing an intermediate plan.
        val fresh = addingLift(replacement).plan.lifts.last()
        val lifts = plan.lifts.toMutableList()
        val old = lifts[index]
        val logged = completed.count { it.exercise == original }
        if (logged == 0) {
            lifts[index] = fresh.copy(supersetID = old.supersetID)
        } else {
            lifts[index] = old.copy(sets = old.sets.take(logged))
            lifts.add(index + 1, fresh)
        }
        return copy(plan = plan.copy(lifts = lifts)).discardingDisplacedTarget()
    }

    fun removingUpcomingLift(at: Int): TrainingSession {
        if (finishedAt != null) throw TrainingException(TrainingError.staleSet)
        if (at !in plan.lifts.indices || at < firstUnstartedLiftIndex || plan.lifts.size <= 1) {
            throw TrainingException(TrainingError.staleSet)
        }
        val updatedLifts = plan.lifts.toMutableList()
        val partner = plan.supersetPartner(of = at)
        if (partner != null) {
            updatedLifts[partner] = updatedLifts[partner].copy(supersetID = null)
        }
        updatedLifts.removeAt(at)
        val updated = copy(plan = plan.copy(lifts = updatedLifts)).discardingDisplacedTarget()
        return if (updated.next == null) {
            updated.copy(restStartedAt = null, restUntil = null)
        } else {
            updated
        }
    }

    fun movingUpcomingLift(from: Int, to: Int): TrainingSession {
        if (finishedAt != null) throw TrainingException(TrainingError.staleSet)
        if (from !in plan.lifts.indices ||
            to !in plan.lifts.indices ||
            from < firstUnstartedLiftIndex ||
            to < firstUnstartedLiftIndex ||
            from == to
        ) {
            throw TrainingException(TrainingError.staleSet)
        }
        val updatedLifts = plan.lifts.toMutableList()
        val partner = plan.supersetPartner(of = from)
        if (partner != null) {
            updatedLifts[partner] = updatedLifts[partner].copy(supersetID = null)
            updatedLifts[from] = updatedLifts[from].copy(supersetID = null)
        }
        val item = updatedLifts.removeAt(from)
        updatedLifts.add(to, item)
        // Clear any superset whose pair was separated by the insertion.
        updatedLifts.clearInvalidSupersets()
        return copy(plan = plan.copy(lifts = updatedLifts)).discardingDisplacedTarget()
    }

    fun togglingSuperset(at: Int): TrainingSession {
        if (finishedAt != null) throw TrainingException(TrainingError.staleSet)
        if (at < firstUnstartedLiftIndex || at + 1 >= plan.lifts.size) {
            throw TrainingException(TrainingError.staleSet)
        }
        val updatedLifts = plan.lifts.toMutableList()
        val existingId = updatedLifts[at].supersetID
        if (existingId != null && updatedLifts[at + 1].supersetID == existingId) {
            updatedLifts[at] = updatedLifts[at].copy(supersetID = null)
            updatedLifts[at + 1] = updatedLifts[at + 1].copy(supersetID = null)
            return copy(plan = plan.copy(lifts = updatedLifts)).discardingDisplacedTarget()
        }
        if (!updatedLifts[at].hasCanonicalWarmups || !updatedLifts[at + 1].hasCanonicalWarmups) {
            throw TrainingException(TrainingError.staleSet)
        }
        // Unpair any existing partner on either lift before forming the new pair.
        plan.supersetPartner(of = at)?.let { partner ->
            updatedLifts[partner] = updatedLifts[partner].copy(supersetID = null)
            updatedLifts[at] = updatedLifts[at].copy(supersetID = null)
        }
        plan.supersetPartner(of = at + 1)?.let { partner ->
            updatedLifts[partner] = updatedLifts[partner].copy(supersetID = null)
            updatedLifts[at + 1] = updatedLifts[at + 1].copy(supersetID = null)
        }
        val pairID = UUID.randomUUID()
        updatedLifts[at] = updatedLifts[at].copy(supersetID = pairID)
        updatedLifts[at + 1] = updatedLifts[at + 1].copy(supersetID = pairID)
        return copy(plan = plan.copy(lifts = updatedLifts)).discardingDisplacedTarget()
    }

    fun recording(
        position: SetPosition,
        load: Double,
        reps: Int,
        effort: Int?,
        at: Instant
    ): TrainingSession {
        if (position != next) throw TrainingException(TrainingError.staleSet)
        val current = plan.lifts[position.lift]
        validateSet(forExercise = current.exercise, load = load, reps = reps, effort = effort)
        val warmup = current.sets[position.set].isWarmup
        val actual = SetTarget(load = load, reps = reps, isWarmup = warmup)
        val newCompleted = completed + LoggedSet(
            id = UUID.randomUUID(),
            exercise = current.exercise,
            actual = actual,
            repsInReserve = effort,
            loggedAt = at
        )
        val updated = copy(completed = newCompleted, preparedSet = null)
        val seconds = plan.timing.rest(after = position.set, inLift = current)
        return if (updated.next == null) {
            updated.copy(restStartedAt = null, restUntil = null)
        } else {
            updated.copy(restStartedAt = at, restUntil = at.plusSeconds(seconds.toLong()))
        }
    }

    /**
     * Match the full snapshot so a second editor cannot overwrite a correction
     * to the same set. Keeping its identity and time also preserves active rest.
     */
    fun correctingLastSet(
        workout: UUID,
        expected: LoggedSet,
        load: Double,
        reps: Int,
        effort: Int?
    ): TrainingSession {
        if (id != workout || finishedAt != null || completed.isEmpty() || completed.last() != expected) {
            throw TrainingException(TrainingError.staleSet)
        }
        validateSet(forExercise = expected.exercise, load = load, reps = reps, effort = effort)
        val updated = completed.toMutableList()
        updated[updated.lastIndex] = LoggedSet(
            id = expected.id,
            exercise = expected.exercise,
            actual = SetTarget(load = load, reps = reps, isWarmup = expected.actual.isWarmup),
            repsInReserve = effort,
            loggedAt = expected.loggedAt
        )
        return copy(completed = updated)
    }

    fun adjustingRest(byDeltaSeconds: Int, at: Instant = Instant.now()): TrainingSession {
        if (finishedAt != null || next == null) return this
        val currentUntil = restUntil ?: return this
        // A tap can arrive after zero, including on a cold launch from the
        // Lock Screen. Expiration wins even if the UI hasn't cleared yet.
        if (!currentUntil.isAfter(at)) return skippingRest()
        if (byDeltaSeconds == 0) return this
        val proposed = minOf(
            currentUntil.plusSeconds(byDeltaSeconds.toLong()),
            at.plusSeconds(maximumRestDurationSeconds),
            startedAt.plusSeconds(86_400L * 30L - 1L)
        )
        if (!proposed.isAfter(at)) return skippingRest()
        val baseStart = restStartedAt ?: completed.lastOrNull()?.loggedAt ?: at
        return copy(
            restUntil = proposed,
            restStartedAt = minOf(baseStart, at)
        )
    }

    fun skippingRest(): TrainingSession = copy(restUntil = null, restStartedAt = null)

    fun undoing(): TrainingSession {
        if (finishedAt != null || completed.isEmpty()) throw TrainingException(TrainingError.staleSet)
        return copy(
            completed = completed.dropLast(1),
            preparedSet = null,
            restUntil = null,
            restStartedAt = null
        )
    }

    fun finishing(at: Instant): TrainingSession {
        if (finishedAt != null || completed.isEmpty()) throw TrainingException(TrainingError.nothingLogged)
        return copy(
            finishedAt = maxOf(at, startedAt),
            preparedSet = null,
            restUntil = null,
            restStartedAt = null
        )
    }

    fun withReview(review: WorkoutReview?): TrainingSession = copy(review = review)
}

enum class TrainingError(val errorDescription: String) {
    unsupported("This exercise is unavailable for this workout."),
    invalidLoad("Choose a weight available at this gym."),
    invalidReps("Enter between 1 and 999 reps."),
    invalidEffort("Choose between 0 and 4+ reps in reserve."),
    invalidGym("Check your gym name, weight range and increments."),
    invalidRoutine("Check the routine name and exercises."),
    emptyPlan("No exercises fit these settings. Change your split or review your preferences."),
    active("Finish the workout in progress first."),
    staleSet("The current set has changed. Check the next set."),
    nothingLogged("Log at least one set to save this workout."),
    incompatibleFile("This training log uses a different or incomplete format. Your file is unchanged."),
    noteTooLong("Keep the note to 160 characters or fewer.")
}

class TrainingException(val error: TrainingError) : Exception(error.errorDescription)
