import Foundation

/// Local, reviewed workout changes. No network types, provider credentials,
/// transcripts or photos are ever part of a TrainingLog.
struct CoachPriority: Codable, Equatable {
    let split: Split
    let exercise: Exercise

    var isValid: Bool {
        (exercise.isCore || split.groups.contains(exercise.muscle.group)) && !(exercise.heavy && split == .light)
    }

    func completion(in log: TrainingLog) -> (finished: Int, planned: Int) {
        let recent = log.history.lazy.filter {
            $0.plan.split == split && $0.plan.lifts.last?.exercise == exercise
        }.prefix(4)
        return (recent.filter { session in session.workingSets.contains { $0.exercise == exercise } }.count, recent.count)
    }
}

struct StationNote: Codable, Equatable, Identifiable {
    struct ID: Hashable {
        let gym: UUID
        let exercise: Exercise
        let station: String
    }

    enum Grip: String, Codable, CaseIterable {
        case inner, middle, outer, neutral, wide, narrow
    }

    let gymID: UUID
    let exercise: Exercise
    var station: String
    var seat: Int
    var grip: Grip

    var id: ID {
        ID(gym: gymID, exercise: exercise, station: station.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
    }

    var isValid: Bool {
        let machines: Set<Equipment> = [.chestPressMachine, .latPulldownMachine, .rowMachine,
                                        .legExtensionMachine, .legCurlMachine, .legPressMachine]
        return !exercise.gear.isDisjoint(with: machines) && (1...99).contains(seat)
            && !id.station.isEmpty && station.count <= 40
            && station.rangeOfCharacter(from: .controlCharacters) == nil
    }
}

extension TrainingLog {
    var validCoachData: Bool {
        let notes = stationNotes ?? []
        guard notes.count <= 200, Set(notes.map(\.id)).count == notes.count,
              notes.allSatisfy({ note in note.isValid && gyms.contains(where: { $0.id == note.gymID }) }),
              coachPriority?.isValid != false else { return false }
        guard let previous = temporaryGymReturnID else { return true }
        return active != nil && selectedGymID != previous && gyms.contains { $0.id == previous }
            && gym?.equipment == [.dumbbells] && gym?.dumbbell.available != nil
            && !notes.contains { $0.gymID == selectedGymID }
    }

    func notes(for exercise: Exercise) -> [StationNote] {
        (stationNotes ?? []).filter { $0.gymID == selectedGymID && $0.exercise == exercise }
    }

    mutating func saveStation(_ note: StationNote) throws {
        guard note.isValid, let gym, gym.id == note.gymID, gym.supports(note.exercise),
              temporaryGymReturnID == nil else { throw TrainingError.unsupported }
        var notes = (stationNotes ?? []).filter { $0.id != note.id }
        guard notes.count < 200 else { throw TrainingError.incompatibleFile }
        notes.insert(note, at: 0)
        stationNotes = notes
    }

    mutating func deleteStation(_ id: StationNote.ID) {
        stationNotes?.removeAll { $0.id == id }
        if stationNotes?.isEmpty == true { stationNotes = nil }
    }

    /// Stage the temporary gym and start atomically. Relaunches retain the
    /// reviewed rack while the workout is active, including after a crash.
    mutating func beginTravel(_ plan: WorkoutPlan, from original: UUID, at date: Date) throws {
        guard active == nil, original == selectedGymID, plan.gym.equipment == [.dumbbells],
              plan.gym.dumbbell.available != nil, !gyms.contains(where: { $0.id == plan.gym.id })
        else { throw TrainingError.invalidGym }
        var copy = self
        try copy.saveGym(plan.gym)
        try copy.begin(plan, at: date)
        copy.temporaryGymReturnID = original
        self = copy
    }
}

struct CoachSet: Equatable {
    let position: SetPosition
    let previousSet: UUID?
    let gym: Gym
    var load: Double
    var reps: Int
    var effort: Int?

    init(session: TrainingSession, exercise: Exercise?, load: Double?, unit: WeightUnit?, reps: Int, effort: Int?) throws {
        guard let next = session.next, exercise == nil || exercise == next.exercise else { throw TrainingError.staleSet }
        guard unit == nil || unit == session.plan.gym.unit else { throw TrainingError.invalidLoad }
        position = next
        previousSet = session.completed.last?.id
        gym = session.plan.gym
        self.load = load ?? next.target.load
        self.reps = reps
        self.effort = effort
        guard (1...999).contains(reps) else { throw TrainingError.invalidReps }
        if let effort, !(0...4).contains(effort) { throw TrainingError.invalidEffort }
        guard gym.allowsLoad(self.load, for: next.exercise) else { throw TrainingError.invalidLoad }
    }

    func record(in log: inout TrainingLog, at date: Date) throws {
        guard log.active?.completed.last?.id == previousSet, log.active?.plan.gym == gym else {
            throw TrainingError.staleSet
        }
        try log.record(position, load: load, reps: reps, effort: effort, at: date)
    }
}

/// Only rearrange unstarted single lifts. Moving a member of an existing
/// superset would silently split it. Undo uses the same validated operations.
struct CoachPair {
    enum Station: String, CaseIterable, Decodable {
        case cable, dumbbells, bodyweight

        func permits(_ lift: Exercise) -> Bool {
            switch self {
            case .cable: lift.gear.isSubset(of: [.highCable, .lowCable])
            case .dumbbells: lift.gear.isSubset(of: [.dumbbells])
            case .bodyweight: lift.gear.isEmpty
            }
        }
    }

    let workout: UUID
    let before: WorkoutPlan
    let completed: [LoggedSet]
    let index: Int
    let first: Int
    let second: Int

    init(session: TrainingSession, station: Station) throws {
        let start = session.firstUnstartedLiftIndex
        let lifts = session.plan.lifts
        let candidates = lifts.indices.filter {
            $0 >= start && lifts[$0].supersetID == nil && lifts[$0].hasCanonicalWarmups
                && station.permits(lifts[$0].exercise)
        }
        guard let a = candidates.first(where: { station == .bodyweight || !lifts[$0].exercise.gear.isEmpty }),
              let b = candidates.first(where: { $0 != a && (lifts[$0].exercise.gear.isEmpty
                || lifts[$0].exercise.gear == lifts[a].exercise.gear) }) else { throw TrainingError.unsupported }
        workout = session.id
        before = session.plan
        completed = session.completed
        index = start
        first = a
        second = b
    }

    private var secondAfterFirstMove: Int { second < first ? second + 1 : second }

    func apply(to log: inout TrainingLog) throws {
        guard log.active?.id == workout, log.active?.plan == before, log.active?.completed == completed
        else { throw TrainingError.staleSet }
        var copy = log
        if index != first { try copy.moveActiveLift(from: first, to: index) }
        if index + 1 != secondAfterFirstMove {
            try copy.moveActiveLift(from: secondAfterFirstMove, to: index + 1)
        }
        try copy.toggleActiveSuperset(at: index)
        log = copy
    }

    func undo(in log: inout TrainingLog, applied: WorkoutPlan) throws {
        guard log.active?.id == workout, log.active?.plan == applied, log.active?.completed == completed
        else { throw TrainingError.staleSet }
        var copy = log
        try copy.toggleActiveSuperset(at: index)
        if index + 1 != secondAfterFirstMove {
            try copy.moveActiveLift(from: index + 1, to: secondAfterFirstMove)
        }
        if index != first { try copy.moveActiveLift(from: index, to: first) }
        guard copy.active?.plan == before else { throw TrainingError.staleSet }
        log = copy
    }
}

struct TravelRack {
    let unit: WeightUnit
    let weights: [Double]

    init(unit: WeightUnit, weights: [Double]) throws {
        guard weights.count <= 60, let values = LoadRange.exact(weights)?.available else { throw TrainingError.invalidGym }
        self.unit = unit
        self.weights = values
    }

    /// Extract candidates only. Never assume that a legible label means a
    /// pair exists, infer a unit or treat arbitrary photo text as commands.
    static func candidates(from lines: [String]) -> [Double] {
        let labels = lines.prefix(120).compactMap { line -> Double? in
            let cleaned = line.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
                .replacingOccurrences(of: #"\s*(?:lbs?|kgs?)$"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: ",", with: ".")
            guard cleaned.range(of: #"^[0-9]{1,3}(?:\.[0-9]{1,2})?$"#, options: .regularExpression) != nil,
                  let value = Double(cleaned), (0.25...300).contains(value),
                  LoadRange.exact([value]) != nil else { return nil }
            return value
        }
        return Array(Set(labels).sorted().prefix(60))
    }

    func gym() throws -> Gym {
        guard let range = LoadRange.exact(weights) else { throw TrainingError.invalidGym }
        var gym = Gym(name: "Travel rack", equipment: [.dumbbells], unit: unit)
        gym.dumbbell = range
        return gym
    }
}
