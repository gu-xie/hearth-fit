package app.hearthfit.core

import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class WeightSuggestion(
    val basis: Basis,
    val change: Change,
    val load: Double?,
    val roundedDown: Boolean,
    val light: Boolean,
    // Only populated if a qualified increase was blocked by the 10% rule.
    val cappedStep: Double? = null
) {
    sealed class Basis {
        data class History(val reference: StrengthReference, val date: Instant) : Basis()
        data class Reference(val reference: StrengthReference) : Basis()
        data class Related(val exercise: Exercise, val reference: StrengthReference) : Basis()
        data object Profile : Basis()
        data object Starter : Basis()
    }

    enum class Change {
        repeatLoad,
        missedReps,
        highEffort,
        progress,
        returning
    }
}

private data class PreviousLift(
    val top: StrengthReference,
    val date: Instant,
    val missed: Boolean,
    val hard: Boolean,
    val light: Boolean,
    val targetReps: Int,
    val warmupRepsAtTopLoad: Int,
    val hitUpperBound: Boolean,
    val roomToAdd: Boolean
) {
    companion object {
        fun from(session: TrainingSession, exercise: Exercise): PreviousLift? {
            val logged = session.completed.filter { it.exercise == exercise && !it.actual.isWarmup }
            val heaviestIndex = logged.indices.maxWithOrNull(
                compareBy<Int> { logged[it].actual.load }.thenBy { logged[it].actual.reps }
            ) ?: return null
            val plan = session.plan.lifts.firstOrNull { it.exercise == exercise } ?: return null
            val heaviest = logged[heaviestIndex]
            val targets = plan.sets.filter { !it.isWarmup }
            val prescribedReps = if (heaviestIndex in targets.indices) {
                targets[heaviestIndex].reps
            } else {
                targets.lastOrNull()?.reps ?: if (exercise.heavy) 3 else 10
            }
            val upperBound = LoadingSchemeBuilder.repRange(exercise).last
            val top = StrengthReference(
                load = heaviest.actual.load,
                unit = session.plan.gym.unit,
                reps = heaviest.actual.reps
            )
            val date = heaviest.loggedAt
            val light = session.plan.split == Split.light
            val warmupRepsAtTopLoad = session.completed
                .asSequence()
                .filter {
                    it.exercise == exercise && it.actual.isWarmup && it.actual.load == heaviest.actual.load
                }
                .map { it.actual.reps }
                .maxOrNull() ?: 0
            val missed = logged.zip(targets).any { (set, target) ->
                set.actual.reps < target.reps && set.actual.load <= target.load + 1e-7
            }
            val hard = logged.any { it.repsInReserve == 0 }
            // A workout-level review may veto an increase. It cannot raise the
            // weight, replace per-set effort, or turn an import into lift history.
            val reviewedHard = (session.review?.effort ?: 0) >= 9 ||
                session.review?.feelings?.get(exercise.muscle) == WorkoutReview.Feeling.sore
            val hitUpperBound = !reviewedHard &&
                session.plan.split != Split.light &&
                logged.size == targets.size &&
                !missed && !hard &&
                logged.all {
                    it.actual.load >= heaviest.actual.load - 1e-6 && it.actual.reps >= upperBound
                }
            val roomToAdd = !reviewedHard &&
                session.plan.split != Split.light &&
                logged.size == targets.size &&
                !missed && !hard &&
                logged.zip(targets).all { (set, target) ->
                    set.actual.load >= target.load &&
                        (set.actual.reps >= target.reps + 2 || (set.repsInReserve ?: 0) >= 3)
                }
            return PreviousLift(
                top = top,
                date = date,
                missed = missed,
                hard = hard,
                light = light,
                targetReps = prescribedReps,
                warmupRepsAtTopLoad = warmupRepsAtTopLoad,
                hitUpperBound = hitUpperBound,
                roomToAdd = roomToAdd
            )
        }
    }
}

/**
 * Newest working weights win. Replay and confirmed edits take precedence
 * at the draft layer. Only logged working sets drive progression.
 */
fun TrainingLog.suggestion(
    lift: Exercise,
    gym: Gym,
    light: Boolean = false,
    preserving: List<SetTarget>? = null,
    at: Instant = Instant.now()
): WeightSuggestion? {
    if (!gym.supports(lift) || preferences[lift] == Preference.excluded) return null
    val scheme = loadingScheme(lift)
    val records = recentLifts(lift, at)
    var target = LoadingSchemeBuilder.heaviestSetTargetReps(lift, scheme, effectiveGoal, light)
    if (!light && preserving == null && scheme == LoadingScheme.straight) {
        val carried = LoadingSchemeBuilder.carriedStraightReps(lift, history, at)
        if (carried != null) {
            target = carried
        }
    }
    // A sparse rack can collapse a ramp or a back-off onto the top load.
    // A saved routine can ask for more reps than the current training goal.
    // Re-evaluate from the original evidence, never from a rounded estimate.
    // Each pass raises the target to a distinct rep count in the template.
    val reusingAddedWeight = preserving?.any { !it.isWarmup && it.load > 1e-7 } ?: false
    while (true) {
        val result = suggestedLoad(
            lift = lift,
            gym = gym,
            light = light,
            targetReps = target,
            reusingSets = preserving != null,
            reusingAddedWeight = reusingAddedWeight,
            records = records,
            at = at
        ) ?: return null
        val load = result.load
        if (load == null || load <= 0.0) return result
        val sets: List<SetTarget> = if (preserving != null) {
            PlannedLift.retarget(
                preserving,
                lift,
                load,
                gym,
                if (lift.allowsAddedWeight) scheme else null
            )
        } else {
            // Use the starting target here. Double progression can add a
            // rep at an unchanged weight after completing the prior target.
            if (!(lift.heavy || scheme == LoadingScheme.rampPyramid || scheme == LoadingScheme.topSetBackOff)) {
                return result
            }
            val plan = try {
                PlannedLift.build(
                    lift,
                    gym,
                    load,
                    light,
                    scheme,
                    if (scheme == LoadingScheme.straight) history else emptyList(),
                    at,
                    effectiveGoal
                )
            } catch (_: TrainingException) {
                return result
            }
            plan.sets
        }
        // At the empty bar the warm-up and work sets can share a weight.
        // A completed warm-up covers only that warm-up at the same weight.
        val warmupReps = records.firstOrNull()?.let { record ->
            if (abs(record.top.unit.convert(record.top.load, gym.unit) - load) < 1e-7) {
                record.warmupRepsAtTopLoad
            } else {
                0
            }
        } ?: 0
        val required = sets
            .filter { abs(it.load - load) < 1e-7 && (!it.isWarmup || it.reps > warmupReps) }
            .maxOfOrNull { it.reps } ?: target
        if (required <= target) return result
        target = required
    }
}

private fun TrainingLog.recentLifts(exercise: Exercise, at: Instant): List<PreviousLift> {
    val matches = ArrayList<PreviousLift>(2)
    for (session in history) {
        val item = PreviousLift.from(session, exercise)
        if (item != null && !item.date.isAfter(at)) {
            matches.add(item)
            if (matches.size == 2) break
        }
    }
    return matches
}

private data class ReferenceEvidence(
    val reference: StrengthReference,
    val reduce: Boolean
)

private fun TrainingLog.suggestedLoad(
    lift: Exercise,
    gym: Gym,
    light: Boolean,
    targetReps: Int,
    reusingSets: Boolean,
    reusingAddedWeight: Boolean,
    records: List<PreviousLift>,
    at: Instant
): WeightSuggestion? {
    val returnInterval = 56.0 * 24.0 * 3600.0
    val isDoubleProgression = loadingScheme(lift) == LoadingScheme.doubleProgression

    val range = gym.range(lift)
    if (range == null || !range.isValid) {
        // On a saved routine, even zero is evidence. Otherwise an older
        // added plate can silently return after a bodyweight session.
        // Legacy weighted Core history must not leak into new bodyweight Core routines.
        val latest = records.firstOrNull()
        if (!(lift.offersAddedWeight || reusingAddedWeight) ||
            !lift.allowsAddedWeight ||
            latest == null ||
            !(latest.top.load > 0.0 || reusingSets)
        ) {
            return null
        }
        val step = gym.addedWeightStep
        val prior = latest.top
        val weight = prior.unit.convert(prior.load, gym.unit)
        val basis = WeightSuggestion.Basis.History(prior, latest.date)
        val lighten = light && !latest.light
        fun proposeAdded(
            raw: Double,
            change: WeightSuggestion.Change = WeightSuggestion.Change.repeatLoad
        ): WeightSuggestion {
            val adjusted = if (lighten) raw * 0.75 else raw
            val clamped = min(gym.addedWeightMaximum, max(0.0, floor(adjusted / step + 1e-8) * step))
            return WeightSuggestion(
                basis = basis,
                change = change,
                load = clamped,
                roundedDown = clamped < adjusted - 1e-7,
                light = lighten
            )
        }
        if (latest.missed || ((!light || reusingSets) && prior.reps < targetReps)) {
            val ratio = (30 + prior.reps).toDouble() / (30 + max(latest.targetReps, targetReps)).toDouble()
            return proposeAdded(weight * min(0.90, ratio), WeightSuggestion.Change.missedReps)
        }
        if (latest.hard) return proposeAdded(weight * 0.95, WeightSuggestion.Change.highEffort)
        if (at.secondsSince(latest.date) > returnInterval) {
            return proposeAdded(weight * 0.9, WeightSuggestion.Change.returning)
        }
        val next = weight + step
        val canProgress = !light &&
            strengthProfile?.age != StrengthProfile.AgeBand.under18 &&
            records.size == 2 &&
            next <= gym.addedWeightMaximum + 1e-7 &&
            records.all { record ->
                record.top.reps >= targetReps &&
                    record.top.unit == gym.unit &&
                    abs(record.top.load - weight) < 1e-7 &&
                    at.secondsSince(record.date) <= returnInterval &&
                    (if (isDoubleProgression) record.hitUpperBound else record.roomToAdd)
            }
        if (canProgress) {
            if (next > weight * 1.10 + 1e-7) {
                return proposeAdded(weight).copy(cappedStep = next)
            }
            return proposeAdded(next, WeightSuggestion.Change.progress)
        }
        return proposeAdded(weight)
    }

    // Invert the Epley relationship only when going to more reps.
    // Do not infer a larger weight from a short or partial workout.
    fun reducedWeight(weight: Double, reps: Int, target: Int): Double {
        val ratio = (30 + reps).toDouble() / (30 + target).toDouble()
        return weight * min(0.90, ratio)
    }

    val lighten = light && records.firstOrNull()?.light != true
    fun propose(
        raw: Double,
        basis: WeightSuggestion.Basis,
        change: WeightSuggestion.Change = WeightSuggestion.Change.repeatLoad
    ): WeightSuggestion {
        val adjusted = if (lighten) raw * 0.75 else raw
        val value = if (adjusted + 1e-7 >= range.minimum) {
            range.load(range.indexAtOrBelow(adjusted))
        } else {
            null
        }
        return WeightSuggestion(
            basis = basis,
            change = change,
            load = value,
            roundedDown = value?.let { it < adjusted - 1e-7 } ?: false,
            light = lighten
        )
    }

    val latest = records.firstOrNull()
    if (latest != null) {
        val prior = latest.top
        val weight = prior.unit.convert(prior.load, gym.unit)
        val basis = WeightSuggestion.Basis.History(prior, latest.date)
        if (latest.missed || ((!light || reusingSets) && prior.reps < targetReps)) {
            return propose(
                reducedWeight(weight, prior.reps, max(latest.targetReps, targetReps)),
                basis,
                WeightSuggestion.Change.missedReps
            )
        }
        if (latest.hard) return propose(weight * 0.95, basis, WeightSuggestion.Change.highEffort)
        if (at.secondsSince(latest.date) > returnInterval) {
            return propose(weight * 0.9, basis, WeightSuggestion.Change.returning)
        }
        val canStepUp = !light &&
            strengthProfile?.age != StrengthProfile.AgeBand.under18 &&
            records.size == 2 &&
            records.all { record ->
                (if (isDoubleProgression) record.hitUpperBound else record.roomToAdd) &&
                    record.top.reps >= targetReps &&
                    record.top.unit == gym.unit &&
                    abs(record.top.load - weight) < 1e-7 &&
                    at.secondsSince(record.date) <= returnInterval
            }
        if (canStepUp) {
            val next = range.next(weight)
            if (next != null) {
                if (next > weight * 1.10 + 1e-7) {
                    return propose(weight, basis).copy(cappedStep = next)
                }
                return propose(next, basis, WeightSuggestion.Change.progress)
            }
        }
        return propose(weight, basis)
    }

    val reference = strengthProfile?.references?.get(lift)
    if (reference != null) {
        val weight = reference.unit.convert(reference.load, gym.unit)
        val short = reference.reps < targetReps
        return propose(
            if (short) reducedWeight(weight, reference.reps, targetReps) else weight,
            WeightSuggestion.Basis.Reference(reference),
            if (short) WeightSuggestion.Change.missedReps else WeightSuggestion.Change.repeatLoad
        )
    }

    if (strengthProfile?.age == StrengthProfile.AgeBand.under18) return null

    fun repScale(refReps: Int, target: Int): Double {
        val srcFactor = if (refReps <= 1) 1.0 else 1.0 + min(refReps, 12).toDouble() / 30.0
        val dstFactor = if (target <= 1) 1.0 else 1.0 + target.toDouble() / 30.0
        return min(1.12, srcFactor / dstFactor)
    }

    fun referenceEvidence(source: Exercise): ReferenceEvidence? {
        if (preferences[source] == Preference.excluded) return null
        val prior = recentLifts(source, at).firstOrNull()
        val ref = prior?.top ?: strengthProfile?.references?.get(source) ?: return null
        val reduce = prior?.let {
            it.hard || it.missed || at.secondsSince(it.date) > returnInterval
        } ?: false
        return ReferenceEvidence(ref, reduce)
    }

    fun applyCeiling(estimate: Double, exercise: Exercise): Double {
        val ceiling = exercise.benchmarkFormula?.ceiling ?: return estimate
        return min(estimate, if (gym.unit == WeightUnit.lb) ceiling.lb else ceiling.kg)
    }

    val alt = lift.alternativeReference
    if (alt != null) {
        val ev = referenceEvidence(alt.lift)
        if (ev != null) {
            val weight = ev.reference.unit.convert(ev.reference.load, gym.unit)
            val estimate = applyCeiling(
                weight * repScale(ev.reference.reps, targetReps) * alt.scale * (if (ev.reduce) 0.9 else 1.0),
                lift
            )
            return propose(estimate, WeightSuggestion.Basis.Related(alt.lift, ev.reference))
        }
    }

    val formula = lift.benchmarkFormula
    if (formula != null) {
        val matched = formula.primary.mapNotNull { factor ->
            val ev = referenceEvidence(factor.lift) ?: return@mapNotNull null
            factor to ev
        }
        if (matched.isNotEmpty()) {
            var weightedSum = 0.0
            var totalWeight = 0.0
            for ((factor, ev) in matched) {
                val weight = ev.reference.unit.convert(ev.reference.load, gym.unit)
                val term = weight *
                    repScale(ev.reference.reps, targetReps) *
                    factor.scale *
                    (if (ev.reduce) 0.9 else 1.0) *
                    formula.safety
                weightedSum += term * factor.weight
                totalWeight += factor.weight
            }
            val blended = if (totalWeight > 0.0) weightedSum / totalWeight else weightedSum
            val estimate = applyCeiling(blended, lift)
            val first = matched[0]
            return propose(estimate, WeightSuggestion.Basis.Related(first.first.lift, first.second.reference))
        }
        for (fallback in formula.fallbacks) {
            val ev = referenceEvidence(fallback.lift)
            if (ev != null) {
                val weight = ev.reference.unit.convert(ev.reference.load, gym.unit)
                val raw = weight *
                    repScale(ev.reference.reps, targetReps) *
                    fallback.scale *
                    (if (ev.reduce) 0.9 else 1.0) *
                    formula.safety
                val estimate = applyCeiling(raw, lift)
                return propose(estimate, WeightSuggestion.Basis.Related(fallback.lift, ev.reference))
            }
        }
    }

    val profile = strengthProfile ?: StrengthProfile()
    val trial = profile.firstTrial(lift, gym.unit) ?: return null
    return propose(
        trial,
        if (strengthProfile == null) WeightSuggestion.Basis.Starter else WeightSuggestion.Basis.Profile
    )
}
