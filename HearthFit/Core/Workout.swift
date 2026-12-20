import Foundation

struct SetTarget: Codable, Equatable {
    var load: Double
    var reps: Int
    var isWarmup = false
}

struct PlannedLift: Codable, Equatable, Identifiable {
    let exercise: Exercise
    let sets: [SetTarget]
    var id: Exercise { exercise }
    var warmups: Int { sets.filter(\.isWarmup).count }
    var workingSets: Int { sets.count - warmups }

    static func build(_ exercise: Exercise, in gym: Gym, topLoad: Double?, light: Bool) throws -> Self {
        guard gym.supports(exercise), !light || !exercise.heavy else { throw TrainingError.unsupported }
        let range = gym.range(for: exercise)
        let load = topLoad ?? 0
        guard range?.contains(load) ?? (load == 0) else { throw TrainingError.invalidLoad }
        if exercise.heavy, let range {
            return PlannedLift(exercise: exercise, sets: ramp(to: load, in: range))
        }
        let target = SetTarget(load: load, reps: light ? 6 : 10)
        return PlannedLift(exercise: exercise, sets: Array(repeating: target, count: light ? 2 : 3))
    }

    /// The lifter chooses the heaviest weight. Reserve up to three distinct
    /// warm-ups before allocating the last two increments to the work ramp.
    /// With a very low cap we shorten the ramp instead of increasing the cap.
    private static func ramp(to top: Double, in range: LoadRange) -> [SetTarget] {
        let end = range.index(atOrBelow: top)
        let first = end - min(2, max(0, end - 3))
        let work = range.load(at: first)
        let warmupCount = min(4, first)
        let reps = [10, 6, 4, 2]
        let ratios = [0.0, 0.40, 0.60, 0.80]
        var previous = -1
        var sets: [SetTarget] = []
        for index in 0..<warmupCount {
            let proposed = range.index(atOrBelow: work * ratios[index])
            let next = min(max(proposed, previous + 1), first - (warmupCount - index))
            sets.append(SetTarget(load: range.load(at: next), reps: reps[index], isWarmup: true))
            previous = next
        }
        // A technique set at the empty bar is the only loadable warm-up
        // when the bar itself is the lifter's chosen ceiling.
        if first == 0 {
            sets.append(SetTarget(load: work, reps: 6, isWarmup: true))
        }
        for offset in 0...2 {
            sets.append(SetTarget(load: range.load(at: min(end, first + offset)), reps: 5 - offset))
        }
        return sets
    }

    /// Canonical set-retargeting used by RoutineAdapter, WorkoutStore, and ExerciseView.
    /// Rebuilds ascending heavy barbell ramps whenever a heavy lift's top load changes,
    /// while preserving custom varied working rep counts (e.g. 12, 10, 8).
    static func retarget(_ sets: [SetTarget], for exercise: Exercise, to topLoad: Double, in gym: Gym) -> [SetTarget] {
        guard let range = gym.range(for: exercise) else {
            return sets.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) }
        }
        let end = range.index(atOrBelow: topLoad)
        let snappedTop = range.load(at: end)
        let working = sets.filter { !$0.isWarmup }
        let warmups = sets.filter(\.isWarmup)

        let existingTop = working.map(\.load).max() ?? 0
        if !working.isEmpty
            && abs(existingTop - snappedTop) < 1e-6
            && sets.allSatisfy({ range.contains($0.load) })
            && warmups.allSatisfy({ $0.load <= snappedTop }) {
            return sets
        }

        if exercise.heavy {
            let standard = ramp(to: snappedTop, in: range)
            if working.isEmpty || working.map(\.reps) == [5, 4, 3] {
                return standard
            }
            // Preserve custom varied working reps with valid ascending warm-ups below topLoad.
            let rampWarmups = standard.filter(\.isWarmup)
            let customWork = working.map { SetTarget(load: snappedTop, reps: $0.reps, isWarmup: false) }
            return rampWarmups + customWork
        }

        var result: [SetTarget] = []
        if !warmups.isEmpty {
            let ratios = [0.0, 0.40, 0.60, 0.80]
            var previous = -1
            let cap = max(0, end - 1)
            for (idx, set) in warmups.enumerated() {
                let ratio = idx < ratios.count ? ratios[idx] : 0.80
                let proposed = range.index(atOrBelow: snappedTop * ratio)
                let bounded = min(max(proposed, previous + 1), cap)
                let clamped = min(bounded, end)
                result.append(SetTarget(load: range.load(at: clamped), reps: set.reps, isWarmup: true))
                previous = clamped
            }
        }
        for set in working {
            result.append(SetTarget(load: snappedTop, reps: set.reps, isWarmup: false))
        }
        return result
    }
}

struct WorkoutPlan: Codable, Equatable {
    let gym: Gym
    let split: Split
    let minutes: Int
    let lifts: [PlannedLift]
    var isReplay: Bool?
    var totalSets: Int { lifts.reduce(0) { $0 + $1.sets.count } }
}

struct SetPosition: Equatable, Hashable {
    let workout: UUID
    let lift: Int
    let set: Int
}

struct LoggedSet: Codable, Equatable {
    let exercise: Exercise
    let actual: SetTarget
    let repsInReserve: Int?
    let loggedAt: Date
}

struct TrainingSession: Codable, Equatable, Identifiable {
    let id: UUID
    let plan: WorkoutPlan
    let startedAt: Date
    private(set) var completed: [LoggedSet] = []
    private(set) var restUntil: Date?
    private(set) var finishedAt: Date?

    init(plan: WorkoutPlan, startedAt: Date) throws {
        guard !plan.lifts.isEmpty, plan.lifts.allSatisfy({ !$0.sets.isEmpty }) else {
            throw TrainingError.emptyPlan
        }
        self.id = UUID()
        self.plan = plan
        self.startedAt = startedAt
    }

    var workingSets: [LoggedSet] { completed.filter { !$0.actual.isWarmup } }

    var next: SetPosition? {
        guard finishedAt == nil else { return nil }
        var remaining = completed.count
        for (i, lift) in plan.lifts.enumerated() {
            if remaining < lift.sets.count { return SetPosition(workout: id, lift: i, set: remaining) }
            remaining -= lift.sets.count
        }
        return nil
    }

    mutating func record(
        _ position: SetPosition, load: Double, reps: Int, effort: Int?, at date: Date
    ) throws {
        guard position == next else { throw TrainingError.staleSet }
        let current = plan.lifts[position.lift]
        let range = plan.gym.range(for: current.exercise)
        guard range?.contains(load) ?? (load == 0) else { throw TrainingError.invalidLoad }
        guard (1...999).contains(reps) else { throw TrainingError.invalidReps }
        if let effort, !(0...4).contains(effort) { throw TrainingError.invalidEffort }
        let warmup = current.sets[position.set].isWarmup
        let actual = SetTarget(load: load, reps: reps, isWarmup: warmup)
        completed.append(LoggedSet(exercise: current.exercise, actual: actual, repsInReserve: effort, loggedAt: date))
        let seconds = plan.timing.rest(after: position.set, in: current)
        restUntil = next == nil ? nil : date.addingTimeInterval(TimeInterval(seconds))
    }

    mutating func skipRest() { restUntil = nil }

    mutating func undo() throws {
        guard finishedAt == nil, !completed.isEmpty else { throw TrainingError.staleSet }
        completed.removeLast()
        restUntil = nil
    }

    mutating func finish(at date: Date) throws {
        guard finishedAt == nil, !completed.isEmpty else { throw TrainingError.nothingLogged }
        finishedAt = max(date, startedAt)
        restUntil = nil
    }
}

enum TrainingError: LocalizedError, Equatable {
    case unsupported, invalidLoad, invalidReps, invalidEffort, invalidGym, invalidRoutine, emptyPlan, active, staleSet
    case nothingLogged, incompatibleFile, noteTooLong

    var errorDescription: String? {
        switch self {
        case .unsupported: "This exercise is unavailable for this workout."
        case .invalidLoad: "Choose a weight available at this gym."
        case .invalidReps: "Enter between 1 and 999 reps."
        case .invalidEffort: "Choose between 0 and 4+ reps in reserve."
        case .invalidGym: "Check your gym name, weight range and increments."
        case .invalidRoutine: "Check the routine name and exercises."
        case .noteTooLong: "Keep the note to \(TrainingLog.noteLimit) characters or fewer."
        case .emptyPlan: "No exercises fit these settings. Change your split or review your preferences."
        case .active: "Finish the workout in progress first."
        case .staleSet: "The current set has changed. Check the next set."
        case .nothingLogged: "Log at least one set to save this workout."
        case .incompatibleFile: "This training log uses a different or incomplete format. Your file is unchanged."
        }
    }
}
