import Foundation

/// Reuse the lifts actually trained. Missing equipment or a later exclusion
/// removes a lift. A change of unit or range clears its suggested weight.
struct SessionReplay {
    let exercises: [Exercise]
    let skipped: [Exercise]
    let loads: [Exercise: Double]
    let supersetIDs: [Exercise: UUID]

    init(session: TrainingSession, gym: Gym, preferences: [Exercise: Preference]) {
        let performed = Set(session.completed.map(\.exercise))
        let orderedLifts = session.plan.lifts.filter { performed.contains($0.exercise) }
        func isEligible(_ exercise: Exercise) -> Bool {
            gym.supports(exercise)
                && preferences[exercise] != .excluded
                && !(session.plan.split == .light && exercise.heavy)
        }
        let keptLifts = orderedLifts.filter { isEligible($0.exercise) }
        exercises = keptLifts.map(\.exercise)
        skipped = orderedLifts.map(\.exercise).filter { !isEligible($0) }

        var pairs: [Exercise: UUID] = [:]
        var i = 0
        while i < keptLifts.count {
            if let id = keptLifts[i].supersetID,
               i + 1 < keptLifts.count,
               keptLifts[i + 1].supersetID == id {
                pairs[keptLifts[i].exercise] = id
                pairs[keptLifts[i + 1].exercise] = id
                i += 2
            } else {
                i += 1
            }
        }
        supersetIDs = pairs

        var values: [Exercise: Double] = [:]
        for lift in exercises {
            let work = session.workingSets.filter { $0.exercise == lift }
            guard let top = work.map(\.actual.load).max() else { continue }
            if let range = gym.range(for: lift) {
                if session.plan.gym.unit == gym.unit, range.contains(top) {
                    values[lift] = top
                }
            } else if lift.allowsAddedWeight, top > 0 {
                if session.plan.gym.unit == gym.unit, gym.allowsAddedWeight(top) {
                    values[lift] = top
                } else if session.plan.gym.unit != gym.unit {
                    let converted = session.plan.gym.unit.convert(top, to: gym.unit)
                    let step = gym.addedWeightStep
                    let snapped = min(gym.addedWeightMaximum, (converted / step + 1e-8).rounded(.down) * step)
                    if snapped > 0, gym.allowsAddedWeight(snapped) {
                        values[lift] = snapped
                    }
                }
            }
        }
        loads = values
    }
}

extension TrainingSession {
    /// Use the last actual bar weight for the current exercise, including any edits.
    /// This is a mass difference for each side, independent of the gym's individual plates.
    func changePerSide(to load: Double) -> Double? {
        guard let next else { return nil }
        let lift = plan.lifts[next.lift].exercise
        guard lift.gear.contains(.barbell), plan.gym.range(for: lift)?.contains(load) == true else { return nil }
        let previous = completed.last(where: { $0.exercise == lift })?.actual.load ?? plan.gym.bar.minimum
        return (load - previous) / 2
    }

    /// Use the same plate layout for the target and the next change, even when
    /// more than one combination makes the same total.
    func barbellPreparation(to load: Double) -> (change: String, breakdown: String?)? {
        guard let next, let delta = changePerSide(to: load) else { return nil }
        let gym = plan.gym
        let previous = completed.last { $0.exercise == next.exercise }?.actual.load
        let solver = BarbellPlateMath.Solver(
            barWeight: gym.bar.minimum, plates: gym.effectiveBarPlates,
            maxTotal: max(previous ?? gym.bar.minimum, load), pairs: gym.barPlatePairs
        )
        let target = solver.platesPerSide(for: load)
        let breakdown = target.map(gym.plateBreakdownLabel(plates:))
        if abs(delta) < 1e-7 {
            return (previous == nil ? "Start with the empty bar" : "Keep the same weight", breakdown)
        }
        let unit = gym.unit.rawValue
        guard let before = solver.platesPerSide(for: previous ?? gym.bar.minimum), var add = target else {
            // A legacy custom weight list may have no matching plate inventory.
            let amount = abs(delta).formatted(.number.grouping(.never).precision(.fractionLength(0...3)))
            return ("\(delta > 0 ? "Add" : "Remove") \(amount) \(unit) per side", breakdown)
        }
        var remove: [Double] = []
        for plate in before {
            if let index = add.firstIndex(of: plate) { add.remove(at: index) }
            else { remove.append(plate) }
        }
        let action: String
        if remove.isEmpty {
            action = "Add \(Gym.plateList(add))"
        } else if add.isEmpty {
            action = "Remove \(Gym.plateList(remove))"
        } else {
            action = "Swap \(Gym.plateList(remove)) for \(Gym.plateList(add))"
        }
        return ("\(action) \(unit) per side", breakdown)
    }
}

struct TrainingDay: Identifiable {
    let date: Date
    var sets: [TrainingGroup: Int] = [:]
    var id: Date { date }
    var total: Int { sets.values.reduce(0, +) }
}

/// The grid, detail view and goal counts all use set timestamps. A session
/// crossing midnight or a calendar boundary can contribute to two days.
struct TrainingWeek {
    let days: [TrainingDay]
    let totals: [TrainingGroup: Int]
    let goals: [TrainingGroup: Int]
    var target: Int { goals.values.reduce(0, +) }
    var credited: Int {
        TrainingGroup.allCases.reduce(0) { $0 + min(totals[$1, default: 0], goals[$1, default: 0]) }
    }

    init(log: TrainingLog, at date: Date, calendar: Calendar = .current, rolling: Bool = false) {
        goals = log.weeklyGoal
        let start = rolling ? calendar.date(byAdding: .day, value: -6, to: calendar.startOfDay(for: date))!
            : calendar.dateInterval(of: .weekOfYear, for: date)?.start ?? calendar.startOfDay(for: date)
        var entries = (0..<7).compactMap { calendar.date(byAdding: .day, value: $0, to: start) }
            .map { TrainingDay(date: calendar.startOfDay(for: $0)) }
        let indices = Dictionary(uniqueKeysWithValues: entries.enumerated().map { ($0.element.date, $0.offset) })
        var totals: [TrainingGroup: Int] = [:]
        for session in log.history + [log.active].compactMap({ $0 }) {
            for set in session.completed where !set.actual.isWarmup && set.loggedAt >= start {
                guard let index = indices[calendar.startOfDay(for: set.loggedAt)] else { continue }
                let group = set.exercise.muscle.group
                entries[index].sets[group, default: 0] += 1
                totals[group, default: 0] += 1
            }
        }
        days = entries
        self.totals = totals
    }
}

/// Compare the same working-set number, regardless of how many warm-ups
/// either workout used. Never transfer an effort rating or auto-log a match.
struct PriorSet {
    let target: SetTarget
    let unit: WeightUnit
    let date: Date
    let canMatch: Bool
}

extension TrainingLog {
    func previousWorkSet(for session: TrainingSession) -> PriorSet? {
        guard let position = session.next else { return nil }
        let lift = session.plan.lifts[position.lift]
        guard !lift.sets[position.set].isWarmup else { return nil }
        let number = lift.sets.prefix(position.set).filter { !$0.isWarmup }.count
        for prior in history where prior.id != session.id {
            let recorded = prior.workingSets.filter { $0.exercise == lift.exercise }
            guard !recorded.isEmpty else { continue }
            // A shortened session has no comparison for its missing sets.
            guard recorded.indices.contains(number) else { return nil }
            let old = recorded[number]
            let target = old.actual
            let gym = session.plan.gym
            let compatible: Bool
            if let range = gym.range(for: lift.exercise) {
                compatible = prior.plan.gym.unit == gym.unit && range.contains(target.load)
            } else if lift.exercise.allowsAddedWeight {
                compatible = (prior.plan.gym.unit == gym.unit || target.load == 0) && gym.allowsAddedWeight(target.load)
            } else {
                compatible = target.load == 0
            }
            let withinLimit = target.load <= (lift.sets.map(\.load).max() ?? 0) + 1e-7
            let fitsLightDay = session.plan.split != .light || target.reps <= lift.sets[position.set].reps
            return PriorSet(target: target, unit: prior.plan.gym.unit, date: old.loggedAt,
                            canMatch: compatible && withinLimit && fitsLightDay)
        }
        return nil
    }
}
