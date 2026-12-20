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
    let hitUpperBound: Bool
    let roomToAdd: Bool

    init?(session: TrainingSession, exercise: Exercise) {
        let logged = session.completed.filter { $0.exercise == exercise && !$0.actual.isWarmup }
        guard let heaviest = logged.max(by: { $0.actual.load < $1.actual.load }),
              let plan = session.plan.lifts.first(where: { $0.exercise == exercise }) else { return nil }
        let targets = plan.sets.filter { !$0.isWarmup }
        let heaviestIndex = logged.lastIndex(where: { $0.actual.load == heaviest.actual.load && $0.loggedAt == heaviest.loggedAt }) ?? (logged.count - 1)
        let prescribedReps = targets.indices.contains(heaviestIndex)
            ? targets[heaviestIndex].reps
            : (targets.last?.reps ?? (exercise.heavy ? 3 : 10))
        let upperBound = LoadingSchemeBuilder.repRange(for: exercise).upperBound
        top = StrengthReference(load: heaviest.actual.load, unit: session.plan.gym.unit, reps: heaviest.actual.reps)
        date = heaviest.loggedAt
        light = session.plan.split == .light
        targetReps = prescribedReps
        missed = zip(logged, targets).contains { $0.actual.reps < $1.reps }
        hard = logged.contains { $0.repsInReserve == 0 }
        hitUpperBound = session.plan.split != .light
            && logged.count == targets.count
            && !missed && !hard
            && logged.allSatisfy { $0.actual.load >= heaviest.actual.load - 1e-6 && $0.actual.reps >= upperBound }
        roomToAdd = session.plan.split != .light && logged.count == targets.count &&
            !missed && !hard && zip(logged, targets).allSatisfy { set, target in
                set.actual.load >= target.load && (set.actual.reps >= target.reps + 2 || (set.repsInReserve ?? 0) >= 3)
            }
    }
}

extension TrainingLog {
    /// Newest working weights win. Replay and confirmed edits take precedence
    /// at the draft layer. Keep warm-ups, unlogged targets and active sets out.
    func suggestion(
        for lift: Exercise, in gym: Gym, light: Bool = false, at date: Date = .now
    ) -> WeightSuggestion? {
        guard gym.supports(lift), preferences[lift] != .excluded else { return nil }
        func recent(_ exercise: Exercise) -> [PreviousLift] {
            var matches: [PreviousLift] = []
            for session in history {
                if let item = PreviousLift(session: session, exercise: exercise), item.date <= date {
                    matches.append(item)
                    if matches.count == 2 { break }
                }
            }
            return matches
        }
        let returnInterval: TimeInterval = 56 * 24 * 3600
        let isDoubleProgression = loadingScheme(for: lift) == .doubleProgression

        guard let range = gym.range(for: lift), range.isValid else {
            // H2: Added-weight bodyweight / pull-up history suggestions
            guard lift.allowsAddedWeight, let latest = recent(lift).first, latest.top.load > 0 else {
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
            if latest.missed {
                let ratio = Double(30 + prior.reps) / Double(30 + latest.targetReps)
                return proposeAdded(weight * min(0.90, ratio), change: .missedReps)
            }
            if latest.hard { return proposeAdded(weight * 0.95, change: .highEffort) }
            if date.timeIntervalSince(latest.date) > returnInterval {
                return proposeAdded(weight * 0.9, change: .returning)
            }
            let records = recent(lift)
            let next = weight + step
            let canProgress = !light && strengthProfile?.age != .under18
                && records.count == 2
                && next <= gym.addedWeightMaximum + 1e-7
                && next <= weight * 1.10 + 1e-7
                && records.allSatisfy {
                    $0.top.unit == gym.unit && abs($0.top.load - weight) < 1e-7
                        && date.timeIntervalSince($0.date) <= returnInterval
                        && (isDoubleProgression ? $0.hitUpperBound : $0.roomToAdd)
                }
            if canProgress {
                return proposeAdded(next, change: .progress)
            }
            return proposeAdded(weight)
        }

        let targetReps = LoadingSchemeBuilder.heaviestSetTargetReps(
            for: lift,
            scheme: loadingScheme(for: lift),
            goal: effectiveGoal,
            light: light
        )
        // Invert the Epley relationship only when going to more reps.
        // Do not infer a larger weight from a short or partial workout.
        func reducedWeight(_ weight: Double, reps: Int, target: Int) -> Double {
            let ratio = Double(30 + reps) / Double(30 + target)
            return weight * min(0.90, ratio)
        }
        let records = recent(lift)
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
            if latest.missed {
                return propose(reducedWeight(weight, reps: prior.reps, target: latest.targetReps),
                               from: basis, change: .missedReps)
            }
            if latest.hard { return propose(weight * 0.95, from: basis, change: .highEffort) }
            if date.timeIntervalSince(latest.date) > returnInterval {
                return propose(weight * 0.9, from: basis, change: .returning)
            }
            if !light, strengthProfile?.age != .under18, records.count == 2, records.allSatisfy({
                (isDoubleProgression ? $0.hitUpperBound : $0.roomToAdd)
                    && $0.top.unit == gym.unit && abs($0.top.load - weight) < 1e-7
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
        if let pair = lift.alternativeReference, preferences[pair.lift] != .excluded {
            let prior = recent(pair.lift).first
            if let reference = prior?.top ?? strengthProfile?.references[pair.lift],
               let trial = lift.trialWeight(in: gym.unit) {
                let weight = reference.unit.convert(reference.load, to: gym.unit)
                let reduce = prior.map { $0.hard || $0.missed || date.timeIntervalSince($0.date) > returnInterval } ?? false
                let estimate = weight * pair.scale * (reduce ? 0.9 : 1)
                return propose(min(estimate, 3 * trial), from: .related(pair.lift, reference))
            }
        }
        let profile = strengthProfile ?? StrengthProfile()
        guard let trial = profile.firstTrial(for: lift, unit: gym.unit) else { return nil }
        return propose(trial, from: strengthProfile == nil ? .starter : .profile)
    }
}
