import Foundation

struct WeightSuggestion: Equatable {
    enum Basis: Equatable {
        case history(StrengthReference, Date)
        case reference(StrengthReference)
        case related(Exercise, StrengthReference)
        case profile
        case starter
    }

    enum Change: Equatable {
        case repeatLoad, missedReps, highEffort, progress, returning
    }

    let basis: Basis
    let change: Change
    let load: Double?
    let roundedDown: Bool
    let light: Bool
    // Only populated if a qualified increase was blocked by the 10% rule.
    var cappedStep: Double? = nil
}

private struct PreviousLift {
    let top: StrengthReference
    let date: Date
    let missed: Bool
    let hard: Bool
    let light: Bool
    let targetReps: Int
    let warmupRepsAtTopLoad: Int
    let hitUpperBound: Bool
    let roomToAdd: Bool

    init?(session: TrainingSession, exercise: Exercise) {
        let logged = session.completed.filter { $0.exercise == exercise && !$0.actual.isWarmup }
        guard let heaviestIndex = logged.indices.max(by: {
                  let lhs = logged[$0].actual, rhs = logged[$1].actual
                  return lhs.load == rhs.load ? lhs.reps < rhs.reps : lhs.load < rhs.load
              }),
              let plan = session.plan.lifts.first(where: { $0.exercise == exercise }) else { return nil }
        let heaviest = logged[heaviestIndex]
        let targets = plan.sets.filter { !$0.isWarmup }
        let prescribedReps = targets.indices.contains(heaviestIndex)
            ? targets[heaviestIndex].reps
            : (targets.last?.reps ?? (exercise.heavy ? 3 : 10))
        let upperBound = LoadingSchemeBuilder.repRange(for: exercise).upperBound
        top = StrengthReference(load: heaviest.actual.load, unit: session.plan.gym.unit, reps: heaviest.actual.reps)
        date = heaviest.loggedAt
        light = session.plan.split == .light
        targetReps = prescribedReps
        warmupRepsAtTopLoad = session.completed.lazy.filter {
            $0.exercise == exercise && $0.actual.isWarmup && $0.actual.load == heaviest.actual.load
        }.map(\.actual.reps).max() ?? 0
        missed = zip(logged, targets).contains { $0.actual.reps < $1.reps && $0.actual.load <= $1.load + 1e-7 }
        hard = logged.contains { $0.repsInReserve == 0 }
        // A workout-level review may veto an increase. It cannot raise the
        // weight, replace per-set effort, or turn an import into lift history.
        let reviewedHard = (session.review?.effort ?? 0) >= 9 || session.review?.feelings[exercise.muscle] == .sore
        hitUpperBound = !reviewedHard && session.plan.split != .light
            && logged.count == targets.count
            && !missed && !hard
            && logged.allSatisfy { $0.actual.load >= heaviest.actual.load - 1e-6 && $0.actual.reps >= upperBound }
        roomToAdd = !reviewedHard && session.plan.split != .light && logged.count == targets.count &&
            !missed && !hard && zip(logged, targets).allSatisfy { set, target in
                set.actual.load >= target.load && (set.actual.reps >= target.reps + 2 || (set.repsInReserve ?? 0) >= 3)
            }
    }
}

extension TrainingLog {
    /// Newest working weights win. Replay and confirmed edits take precedence
    /// at the draft layer. Only logged working sets drive progression.
    func suggestion(
        for lift: Exercise, in gym: Gym, light: Bool = false,
        preserving savedSets: [SetTarget]? = nil, at date: Date = .now
    ) -> WeightSuggestion? {
        guard gym.supports(lift), preferences[lift] != .excluded else { return nil }
        let scheme = loadingScheme(for: lift)
        let records = recentLifts(for: lift, at: date)
        var target = LoadingSchemeBuilder.heaviestSetTargetReps(
            for: lift, scheme: scheme, goal: effectiveGoal, light: light
        )
        if !light, savedSets == nil, scheme == .straight,
           let carried = LoadingSchemeBuilder.carriedStraightReps(for: lift, history: history, before: date) {
            target = carried
        }
        // A sparse rack can collapse a ramp or a back-off onto the top load.
        // A saved routine can ask for more reps than the current training goal.
        // Re-evaluate from the original evidence, never from a rounded estimate.
        // Each pass raises the target to a distinct rep count in the template.
        let reusingAddedWeight = savedSets?.contains { !$0.isWarmup && $0.load > 1e-7 } ?? false
        while let result = suggestedLoad(for: lift, in: gym, light: light, targetReps: target,
                                         reusingSets: savedSets != nil,
                                         reusingAddedWeight: reusingAddedWeight,
                                         records: records, at: date) {
            guard let load = result.load, load > 0 else { return result }
            let sets: [SetTarget]
            if let savedSets {
                sets = PlannedLift.retarget(savedSets, for: lift, to: load, in: gym,
                                            scheme: lift.allowsAddedWeight ? scheme : nil)
            } else {
                // Use the starting target here. Double progression can add a
                // rep at an unchanged weight after completing the prior target.
                guard lift.heavy || scheme == .rampPyramid || scheme == .topSetBackOff,
                      let plan = try? PlannedLift.build(lift, in: gym, topLoad: load, light: light,
                                                       scheme: scheme, history: scheme == .straight ? history : [],
                                                       before: date, goal: effectiveGoal) else { return result }
                sets = plan.sets
            }
            // At the empty bar the warm-up and work sets can share a weight.
            // A completed warm-up covers only that warm-up at the same weight.
            let warmupReps = records.first.map {
                abs($0.top.unit.convert($0.top.load, to: gym.unit) - load) < 1e-7 ? $0.warmupRepsAtTopLoad : 0
            } ?? 0
            let required = sets.filter {
                abs($0.load - load) < 1e-7 && (!$0.isWarmup || $0.reps > warmupReps)
            }.map(\.reps).max() ?? target
            guard required > target else { return result }
            target = required
        }
        return nil
    }

    private func recentLifts(for exercise: Exercise, at date: Date) -> [PreviousLift] {
        var matches: [PreviousLift] = []
        for session in history {
            if let item = PreviousLift(session: session, exercise: exercise), item.date <= date {
                matches.append(item)
                if matches.count == 2 { break }
            }
        }
        return matches
    }

    private func suggestedLoad(
        for lift: Exercise, in gym: Gym, light: Bool, targetReps: Int, reusingSets: Bool,
        reusingAddedWeight: Bool, records: [PreviousLift], at date: Date
    ) -> WeightSuggestion? {
        let returnInterval: TimeInterval = 56 * 24 * 3600
        let isDoubleProgression = loadingScheme(for: lift) == .doubleProgression

        guard let range = gym.range(for: lift), range.isValid else {
            // On a saved routine, even zero is evidence. Otherwise an older
            // added plate can silently return after a bodyweight session.
            // Legacy weighted Core history must not leak into new bodyweight Core routines.
            guard (lift.offersAddedWeight || reusingAddedWeight), lift.allowsAddedWeight,
                  let latest = records.first, latest.top.load > 0 || reusingSets else {
                return nil
            }
            let step = gym.addedWeightStep
            let prior = latest.top
            let weight = prior.unit.convert(prior.load, to: gym.unit)
            let basis = WeightSuggestion.Basis.history(prior, latest.date)
            let lighten = light && !latest.light
            func proposeAdded(_ raw: Double, change: WeightSuggestion.Change = .repeatLoad) -> WeightSuggestion {
                let adjusted = lighten ? raw * 0.75 : raw
                let clamped = min(gym.addedWeightMaximum, max(0, (adjusted / step + 1e-8).rounded(.down) * step))
                return WeightSuggestion(
                    basis: basis,
                    change: change,
                    load: clamped,
                    roundedDown: clamped < adjusted - 1e-7,
                    light: lighten
                )
            }
            if latest.missed || ((!light || reusingSets) && prior.reps < targetReps) {
                let ratio = Double(30 + prior.reps) / Double(30 + max(latest.targetReps, targetReps))
                return proposeAdded(weight * min(0.90, ratio), change: .missedReps)
            }
            if latest.hard { return proposeAdded(weight * 0.95, change: .highEffort) }
            if date.timeIntervalSince(latest.date) > returnInterval {
                return proposeAdded(weight * 0.9, change: .returning)
            }
            let next = weight + step
            let canProgress = !light && strengthProfile?.age != .under18
                && records.count == 2
                && next <= gym.addedWeightMaximum + 1e-7
                && records.allSatisfy {
                    $0.top.reps >= targetReps && $0.top.unit == gym.unit && abs($0.top.load - weight) < 1e-7
                        && date.timeIntervalSince($0.date) <= returnInterval
                        && (isDoubleProgression ? $0.hitUpperBound : $0.roomToAdd)
                }
            if canProgress {
                if next > weight * 1.10 + 1e-7 {
                    var held = proposeAdded(weight)
                    held.cappedStep = next
                    return held
                }
                return proposeAdded(next, change: .progress)
            }
            return proposeAdded(weight)
        }

        // Invert the Epley relationship only when going to more reps.
        // Do not infer a larger weight from a short or partial workout.
        func reducedWeight(_ weight: Double, reps: Int, target: Int) -> Double {
            let ratio = Double(30 + reps) / Double(30 + target)
            return weight * min(0.90, ratio)
        }
        let lighten = light && records.first?.light != true
        func propose(
            _ raw: Double, from basis: WeightSuggestion.Basis, change: WeightSuggestion.Change = .repeatLoad
        ) -> WeightSuggestion {
            let adjusted = lighten ? raw * 0.75 : raw
            let value = adjusted + 1e-7 >= range.minimum ? range.load(at: range.index(atOrBelow: adjusted)) : nil
            return WeightSuggestion(basis: basis, change: change, load: value,
                                    roundedDown: value.map { $0 < adjusted - 1e-7 } ?? false, light: lighten)
        }
        if let latest = records.first {
            let prior = latest.top
            let weight = prior.unit.convert(prior.load, to: gym.unit)
            let basis = WeightSuggestion.Basis.history(prior, latest.date)
            if latest.missed || ((!light || reusingSets) && prior.reps < targetReps) {
                return propose(reducedWeight(weight, reps: prior.reps, target: max(latest.targetReps, targetReps)),
                               from: basis, change: .missedReps)
            }
            if latest.hard { return propose(weight * 0.95, from: basis, change: .highEffort) }
            if date.timeIntervalSince(latest.date) > returnInterval {
                return propose(weight * 0.9, from: basis, change: .returning)
            }
            if !light, strengthProfile?.age != .under18, records.count == 2, records.allSatisfy({
                (isDoubleProgression ? $0.hitUpperBound : $0.roomToAdd)
                    && $0.top.reps >= targetReps && $0.top.unit == gym.unit && abs($0.top.load - weight) < 1e-7
                    && date.timeIntervalSince($0.date) <= returnInterval
            }), let next = range.next(after: weight) {
                if next > weight * 1.10 + 1e-7 {
                    var held = propose(weight, from: basis)
                    held.cappedStep = next
                    return held
                }
                return propose(next, from: basis, change: .progress)
            }
            return propose(weight, from: basis)
        }
        if let reference = strengthProfile?.references[lift] {
            let weight = reference.unit.convert(reference.load, to: gym.unit)
            let short = reference.reps < targetReps
            return propose(short ? reducedWeight(weight, reps: reference.reps, target: targetReps) : weight,
                           from: .reference(reference),
                           change: short ? .missedReps : .repeatLoad)
        }
        guard strengthProfile?.age != .under18 else { return nil }
        func repScale(from refReps: Int, to targetReps: Int) -> Double {
            let srcFactor = refReps <= 1 ? 1.0 : 1.0 + Double(min(refReps, 12)) / 30.0
            let dstFactor = targetReps <= 1 ? 1.0 : 1.0 + Double(targetReps) / 30.0
            return min(1.12, srcFactor / dstFactor)
        }
        func referenceEvidence(for source: Exercise) -> (reference: StrengthReference, reduce: Bool)? {
            guard preferences[source] != .excluded else { return nil }
            let prior = recentLifts(for: source, at: date).first
            guard let reference = prior?.top ?? strengthProfile?.references[source] else { return nil }
            let reduce = prior.map { $0.hard || $0.missed || date.timeIntervalSince($0.date) > returnInterval } ?? false
            return (reference, reduce)
        }
        func applyCeiling(_ estimate: Double, for lift: Exercise) -> Double {
            if let ceiling = lift.benchmarkFormula?.ceiling {
                return min(estimate, gym.unit == .lb ? ceiling.lb : ceiling.kg)
            }
            return estimate
        }
        if let alt = lift.alternativeReference, let ev = referenceEvidence(for: alt.lift) {
            let weight = ev.reference.unit.convert(ev.reference.load, to: gym.unit)
            let estimate = applyCeiling(
                weight * repScale(from: ev.reference.reps, to: targetReps) * alt.scale * (ev.reduce ? 0.9 : 1),
                for: lift
            )
            return propose(estimate, from: .related(alt.lift, ev.reference))
        }
        if let formula = lift.benchmarkFormula {
            let matched: [(factor: Exercise.BenchmarkFormula.Factor, ev: (reference: StrengthReference, reduce: Bool))] =
                formula.primary.compactMap { factor in
                    guard let ev = referenceEvidence(for: factor.lift) else { return nil }
                    return (factor, ev)
                }
            if !matched.isEmpty {
                var weightedSum = 0.0
                var totalWeight = 0.0
                for entry in matched {
                    let weight = entry.ev.reference.unit.convert(entry.ev.reference.load, to: gym.unit)
                    let term = weight
                        * repScale(from: entry.ev.reference.reps, to: targetReps)
                        * entry.factor.scale
                        * (entry.ev.reduce ? 0.9 : 1)
                        * formula.safety
                    weightedSum += term * entry.factor.weight
                    totalWeight += entry.factor.weight
                }
                let blended = totalWeight > 0 ? weightedSum / totalWeight : weightedSum
                let estimate = applyCeiling(blended, for: lift)
                return propose(estimate, from: .related(matched[0].factor.lift, matched[0].ev.reference))
            }
            for fallback in formula.fallbacks {
                if let ev = referenceEvidence(for: fallback.lift) {
                    let weight = ev.reference.unit.convert(ev.reference.load, to: gym.unit)
                    let raw = weight
                        * repScale(from: ev.reference.reps, to: targetReps)
                        * fallback.scale
                        * (ev.reduce ? 0.9 : 1)
                        * formula.safety
                    let estimate = applyCeiling(raw, for: lift)
                    return propose(estimate, from: .related(fallback.lift, ev.reference))
                }
            }
        }
        let profile = strengthProfile ?? StrengthProfile()
        guard let trial = profile.firstTrial(for: lift, unit: gym.unit) else { return nil }
        return propose(trial, from: strengthProfile == nil ? .starter : .profile)
    }
}
