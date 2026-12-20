import Foundation

struct TrainingLog: Codable, Equatable {
    private(set) var version = 1
    var gyms = Gym.starters
    var selectedGymID: UUID?
    // Keep the original v1 day key. A saved Push or Lower day already
    // identifies the right method. Remember paused rotations independently.
    var defaultSplit: Split = .full
    private(set) var pausedDays: [TrainingMethod: Split]?
    var strengthProfile: StrengthProfile?
    var health: HealthSettings?
    // Optional so earlier v1 snapshots without saved routines still open.
    var routines: [SavedRoutine]?
    var minutes = 30
    var preferences: [Exercise: Preference] = [:]
    // Optional so earlier v1 snapshots without notes still open.
    private(set) var preferenceNotes: [Exercise: String]?
    // Optional per-exercise loading scheme overrides; nil entries fall back to tier default.
    private(set) var loadingSchemes: [Exercise: LoadingScheme]?
    // Optional per-muscle manual recovery overrides and workout variety preference.
    private(set) var recoveryOverrides: [Muscle: ManualRecoveryOverride]?
    var variability: GenerationVariability?
    var goal: TrainingGoal?
    static let noteLimit = 160
    var weeklyGoal: [TrainingGroup: Int] = [.push: 12, .pull: 12, .legs: 12]
    private(set) var active: TrainingSession?
    private(set) var history: [TrainingSession] = []

    var gym: Gym? { gyms.first { $0.id == selectedGymID } }
    var savedRoutines: [SavedRoutine] { routines ?? [] }
    var effectiveGoal: TrainingGoal { goal ?? .balanced }
    var method: TrainingMethod { defaultSplit.method ?? .fullBody }
    var nextDay: Split { defaultSplit.method == nil ? .full : defaultSplit }

    func nextDay(for selection: TrainingMethod) -> Split {
        if selection == method { return nextDay }
        return pausedDays?[selection] ?? selection.days[0]
    }

    mutating func chooseMethod(_ selection: TrainingMethod) {
        let day = nextDay(for: selection)
        var paused = pausedDays ?? [:]
        if method.days.count > 1 { paused[method] = nextDay }
        paused[selection] = nil
        pausedDays = paused.isEmpty ? nil : paused
        defaultSplit = day
    }

    func loadingScheme(for exercise: Exercise) -> LoadingScheme {
        loadingSchemes?[exercise] ?? exercise.defaultScheme(for: effectiveGoal)
    }

    mutating func setLoadingScheme(_ scheme: LoadingScheme, for exercise: Exercise) {
        var map = loadingSchemes ?? [:]
        map[exercise] = scheme == exercise.defaultScheme(for: effectiveGoal) ? nil : scheme
        loadingSchemes = map.isEmpty ? nil : map
    }

    mutating func setGoal(_ value: TrainingGoal) {
        goal = value == .balanced ? nil : value
    }

    mutating func setPreference(_ preference: Preference, for exercise: Exercise, note: String?) throws {
        if let note {
            let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
            guard trimmed.count <= Self.noteLimit else { throw TrainingError.noteTooLong }
            var notes = preferenceNotes ?? [:]
            notes[exercise] = trimmed.isEmpty ? nil : trimmed
            preferenceNotes = notes.isEmpty ? nil : notes
        }
        preferences[exercise] = preference
    }

    mutating func saveGym(_ gym: Gym) throws {
        guard gym.isValid else { throw TrainingError.invalidGym }
        if let index = gyms.firstIndex(where: { $0.id == gym.id }) {
            gyms[index] = gym
        } else {
            gyms.append(gym)
        }
        selectedGymID = gym.id
    }

    mutating func saveRoutine(_ routine: SavedRoutine) throws {
        var cleaned = routine
        cleaned.name = routine.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard cleaned.isValid else { throw TrainingError.invalidRoutine }
        var list = routines ?? []
        if let index = list.firstIndex(where: { $0.id == cleaned.id }) {
            list[index] = cleaned
        } else {
            list.insert(cleaned, at: 0)
        }
        routines = list
    }

    mutating func deleteRoutine(id: UUID) {
        guard var list = routines else { return }
        list.removeAll { $0.id == id }
        routines = list.isEmpty ? nil : list
    }

    mutating func begin(_ plan: WorkoutPlan, at date: Date = .now) throws {
        guard active == nil else { throw TrainingError.active }
        guard plan.gym == gym else { throw TrainingError.invalidGym }
        if plan.isReplay == true {
            guard plan.lifts.allSatisfy({
                plan.gym.supports($0.exercise)
                    && preferences[$0.exercise] != .excluded
                    && (plan.split != .light || !$0.exercise.heavy)
            }) else {
                throw TrainingError.unsupported
            }
        } else {
            let planner = Planner(
                gym: plan.gym, split: plan.split, minutes: plan.minutes,
                preferences: preferences, recovery: [:]
            )
            let allowed = Set(planner.candidates)
            guard plan.lifts.allSatisfy({ allowed.contains($0.exercise) }) else {
                throw TrainingError.unsupported
            }
        }
        let session = try TrainingSession(plan: plan, startedAt: date)
        guard session.isValid else { throw TrainingError.invalidLoad }
        active = session
    }

    mutating func record(
        _ position: SetPosition, load: Double, reps: Int,
        effort: Int? = nil, at date: Date = .now
    ) throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.record(position, load: load, reps: reps, effort: effort, at: date)
    }

    mutating func skipRest() { active?.skipRest() }

    mutating func undo() throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.undo()
    }

    mutating func addActiveLift(_ lift: PlannedLift) throws {
        guard active != nil else { throw TrainingError.staleSet }
        guard preferences[lift.exercise] != .excluded else { throw TrainingError.unsupported }
        try active?.addLift(lift)
    }

    mutating func removeActiveLift(at index: Int) throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.removeUpcomingLift(at: index)
    }

    mutating func moveActiveLift(from source: Int, to destination: Int) throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.moveUpcomingLift(from: source, to: destination)
    }

    mutating func toggleActiveSuperset(at index: Int) throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.toggleSuperset(at: index)
    }

    /// Ending early retains every logged set. Only a completely empty plan goes away.
    mutating func end(at date: Date = .now) throws {
        guard var session = active else { throw TrainingError.staleSet }
        if !session.completed.isEmpty {
            try session.finish(at: date)
            history.insert(session, at: 0)
            // The session and its pending write are one atomic local commit.
            if health?.saveWorkouts == true { health?.pending.append(session.id) }
            if session.plan.isReplay != true, session.plan.split.method == method,
               !session.workingSets.isEmpty {
                defaultSplit = method.after(session.plan.split)
            }
        }
        active = nil
    }

    func week(at date: Date, calendar: Calendar = .current) -> [TrainingGroup: Int] {
        TrainingWeek(log: self, at: date, calendar: calendar).totals
    }

    func activeRecoveryOverride(for muscle: Muscle, at date: Date) -> ManualRecoveryOverride? {
        guard let override = recoveryOverrides?[muscle], override.isActive(at: date) else { return nil }
        for session in history + [active].compactMap({ $0 }) {
            if session.workingSets.contains(where: {
                $0.exercise.muscle == muscle && $0.loggedAt > override.setAt && $0.loggedAt <= date
            }) {
                return nil
            }
        }
        return override
    }

    mutating func setRecoveryOverride(_ value: Int?, for muscle: Muscle, at date: Date = .now) {
        var map = recoveryOverrides ?? [:]
        if let value {
            map[muscle] = ManualRecoveryOverride(value: min(100, max(0, value)), setAt: date)
        } else {
            map[muscle] = nil
        }
        recoveryOverrides = map.isEmpty ? nil : map
    }

    /// A first-pass training-volume estimate, not a physiological measurement.
    /// Never-trained muscles have no estimate. Each working set decays over 48h.
    func recovery(at date: Date, including workouts: [HealthWorkout] = []) -> [Muscle: Int] {
        var fatigue: [Muscle: Double] = [:]
        for session in history + [active].compactMap({ $0 }) {
            for set in session.workingSets where set.loggedAt <= date {
                let age = date.timeIntervalSince(set.loggedAt)
                let points = Double(10 - (set.repsInReserve ?? 2))
                fatigue[set.exercise.muscle, default: 0] += points * max(0, 1 - age / (48 * 3600))
            }
        }
        for workout in workouts {
            let impact = workout.impact(at: date)
            guard impact > 0 else { continue }
            for muscle in workout.activity.muscles { fatigue[muscle, default: 0] += impact }
        }
        var result = fatigue.mapValues { Int(max(0, 100 - $0).rounded()) }
        for muscle in Muscle.allCases {
            if let manual = activeRecoveryOverride(for: muscle, at: date) {
                result[muscle] = manual.value
            }
        }
        return result
    }

    var isValid: Bool {
        version == 1 && !gyms.isEmpty && gyms.allSatisfy(\.isValid)
            && (strengthProfile?.isValid ?? true)
            && (health?.isValid(for: history) ?? true)
            && (recoveryOverrides?.values.allSatisfy(\.isValid) ?? true)
            && (routines?.allSatisfy(\.isValid) ?? true)
            && Set((routines ?? []).map(\.id)).count == (routines ?? []).count
            && (pausedDays?.allSatisfy { $0.key.days.contains($0.value) } ?? true)
            && (preferenceNotes?.values.allSatisfy { $0.count <= Self.noteLimit } ?? true)
            && Set(gyms.map(\.id)).count == gyms.count && (selectedGymID == nil || gym != nil)
            && TrainingGroup.allCases.allSatisfy { (1...100).contains(weeklyGoal[$0] ?? 0) }
            && [20, 30, 45, 60].contains(minutes)
            && {
                let allSessions = history + [active].compactMap { $0 }
                guard Set(allSessions.map(\.id)).count == allSessions.count else { return false }
                let setIDs = allSessions.flatMap(\.completed).compactMap(\.id)
                return Set(setIDs).count == setIDs.count
            }()
            && history.allSatisfy { $0.finishedAt != nil && $0.isValid }
            && (active == nil || (active?.finishedAt == nil && active?.isValid == true && gym != nil && active?.plan.gym == gym))
    }
}

extension TrainingSession {
    private static func isSaneDate(_ date: Date) -> Bool {
        let interval = date.timeIntervalSinceReferenceDate
        return interval.isFinite && abs(interval) < 1e11
    }

    var isValid: Bool {
        guard plan.gym.isValid,
              [20, 30, 45, 60].contains(plan.minutes),
              !plan.lifts.isEmpty,
              plan.hasValidSupersets,
              Set(plan.lifts.map(\.exercise)).count == plan.lifts.count,
              Self.isSaneDate(startedAt),
              completed.count <= plan.totalSets
        else { return false }
        if let finishedAt {
            guard Self.isSaneDate(finishedAt), finishedAt >= startedAt else { return false }
        }
        if let restUntil {
            guard Self.isSaneDate(restUntil),
                  restUntil.timeIntervalSince(startedAt) >= -60,
                  restUntil.timeIntervalSince(startedAt) <= 86_400 * 30
            else { return false }
        }
        for lift in plan.lifts {
            guard !lift.sets.isEmpty, plan.gym.supports(lift.exercise) else { return false }
            for target in lift.sets {
                guard (1...999).contains(target.reps),
                      plan.gym.allowsLoad(target.load, for: lift.exercise)
                else { return false }
            }
        }
        let slots = plan.orderedSetSlots()
        guard slots.count == plan.totalSets else { return false }
        for (index, set) in completed.enumerated() {
            let slot = slots[index]
            let lift = plan.lifts[slot.lift]
            let target = lift.sets[slot.set]
            guard set.exercise == lift.exercise,
                  set.actual.isWarmup == target.isWarmup,
                  Self.isSaneDate(set.loggedAt),
                  (1...999).contains(set.actual.reps),
                  plan.gym.allowsLoad(set.actual.load, for: lift.exercise),
                  (0...4).contains(set.repsInReserve ?? 0)
            else { return false }
        }
        return true
    }
}
