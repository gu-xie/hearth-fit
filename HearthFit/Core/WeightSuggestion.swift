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
        missed = zip(logged, targets).contains { $0.actual.reps < $1.reps }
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
        // A sparse rack can collapse a ramp or a back-off onto the top load.
        // A saved routine can ask for more reps than the current training goal.
        // Re-evaluate from the original evidence, never from a rounded estimate.
        // Each pass raises the target to a distinct rep count in the template.
        while let result = suggestedLoad(for: lift, in: gym, light: light, targetReps: target,
                                         reusingSets: savedSets != nil, records: records, at: date) {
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
                                                       scheme: scheme, goal: effectiveGoal) else { return result }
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
        records: [PreviousLift], at date: Date
    ) -> WeightSuggestion? {
        let returnInterval: TimeInterval = 56 * 24 * 3600
        let isDoubleProgression = loadingScheme(for: lift) == .doubleProgression

        guard let range = gym.range(for: lift), range.isValid else {
            // On a saved routine, even zero is evidence. Otherwise an older
            // added plate can silently return after a bodyweight session.
            guard lift.allowsAddedWeight, let latest = records.first, latest.top.load > 0 || reusingSets else {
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
                && next <= weight * 1.10 + 1e-7
                && records.allSatisfy {
                    $0.top.reps >= targetReps && $0.top.unit == gym.unit && abs($0.top.load - weight) < 1e-7
                        && date.timeIntervalSince($0.date) <= returnInterval
                        && (isDoubleProgression ? $0.hitUpperBound : $0.roomToAdd)
                }
            if canProgress {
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
            }), let next = range.next(after: weight), next <= weight * 1.10 + 1e-7 {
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
        for pair in [lift.alternativeReference, lift.benchmarkReference].compactMap({ $0 })
            where preferences[pair.lift] != .excluded {
            let prior = recentLifts(for: pair.lift, at: date).first
            guard let reference = prior?.top ?? strengthProfile?.references[pair.lift],
                  let trial = lift.trialWeight(in: gym.unit) else { continue }
            let weight = reference.unit.convert(reference.load, to: gym.unit)
            let reduce = prior.map { $0.hard || $0.missed || date.timeIntervalSince($0.date) > returnInterval } ?? false
            // Translate a familiar set to the target rep count without projecting
            // loads upward from high-rep sets. Cap transfers before rounding down.
            let adjusted = weight * min(1, Double(30 + reference.reps) / Double(30 + targetReps))
            let estimate = adjusted * pair.scale * (reduce ? 0.9 : 1)
            return propose(min(estimate, 3 * trial), from: .related(pair.lift, reference))
        }
        let profile = strengthProfile ?? StrengthProfile()
        guard let trial = profile.firstTrial(for: lift, unit: gym.unit) else { return nil }
        return propose(trial, from: strengthProfile == nil ? .starter : .profile)
    }
}
