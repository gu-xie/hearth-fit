import Foundation

enum DayPlanKind: String, Codable, Equatable, Sendable {
    case cardio
    case rest
}

enum TriageDecisionKind: String, Codable, Equatable, Sendable {
    case pair
    case keepSeparate = "keep_separate"
    case undo
}

struct TriageDecisionEntry: Codable, Equatable, Sendable {
    let iosWorkoutId: String
    let androidWorkoutId: String
    let decision: TriageDecisionKind

    var pairKey: String {
        "\(iosWorkoutId)::\(androidWorkoutId)"
    }

    var isValid: Bool {
        !iosWorkoutId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !androidWorkoutId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

enum DayPlanOverrideChange: Equatable, Sendable {
    case upsert(DayPlanOverride)
    case clear(date: String)

    var date: String {
        switch self {
        case .upsert(let override): override.date
        case .clear(let date): date
        }
    }
}

struct DayPlanOverride: Codable, Equatable, Sendable {
    let date: String
    let kind: DayPlanKind

    var isValid: Bool {
        Self.isValidDateKey(date)
    }

    static func dateKey(for date: Date, calendar: Calendar = .current) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: date)
        guard let year = components.year, let month = components.month, let day = components.day else {
            return ""
        }
        return String(format: "%04d-%02d-%02d", year, month, day)
    }

    static func isValidDateKey(_ value: String) -> Bool {
        guard value.count == 10 else { return false }
        let parts = value.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3,
              parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let year = Int(parts[0]), let month = Int(parts[1]), let day = Int(parts[2]),
              (1970...9999).contains(year), (1...12).contains(month), (1...31).contains(day)
        else { return false }
        var components = DateComponents()
        components.calendar = Calendar(identifier: .gregorian)
        components.year = year
        components.month = month
        components.day = day
        return components.isValidDate
    }
}

struct TrainingLog: Codable, Equatable {
    private(set) var version = 1
    var gyms = Gym.starters
    var selectedGymID: UUID?
    private(set) var setupGymID: UUID?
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
    // Missing in older logs. Preserve their manual split and weight review.
    var trainingDaysPerWeek: Int?
    var startWithSuggestions: Bool?
    // Optional so earlier v1 snapshots default to rest completion alerts enabled.
    var restAlertsEnabled: Bool?
    // Optional so earlier v1 snapshots default to anchoring a heavy barbell lift first.
    var anchorHeavyBarbellFirst: Bool?
    // Optional v1 additions. Only explicitly confirmed choices are persisted.
    var coachPriority: CoachPriority?
    var stationNotes: [StationNote]?
    var temporaryGymReturnID: UUID?
    // Optional per-date non-strength day plan override (Cardio / Rest) persisted & synced in TrainingLog.
    var dayPlanOverride: DayPlanOverride?
    // Optional synced duplicate-workout triage decisions keyed by "{ios_workout_id}::{android_workout_id}".
    var triageDecisions: [String: TriageDecisionEntry]?
    // True when onboarding v2 saved fresh-install defaults (Full gym, 30 min, balanced goal)
    // before any user customization or vault sync. Cleared on explicit setting/gym edits or
    // when adopting state from a paired vault so untouched defaults never overwrite vault data.
    var usesUntouchedDefaults: Bool?
    static let noteLimit = 160
    var weeklyGoal: [TrainingGroup: Int] = [.push: 12, .pull: 12, .legs: 12]
    private(set) var active: TrainingSession?
    private(set) var history: [TrainingSession] = []

    var gym: Gym? { gyms.first { $0.id == selectedGymID } }
    var hasUntouchedDefaults: Bool { usesUntouchedDefaults == true }
    var savedRoutines: [SavedRoutine] { routines ?? [] }
    var effectiveGoal: TrainingGoal { goal ?? .balanced }
    var effectiveRestAlertsEnabled: Bool { restAlertsEnabled ?? true }
    var effectiveAnchorHeavyBarbellFirst: Bool { anchorHeavyBarbellFirst ?? true }
    var method: TrainingMethod { defaultSplit.method ?? .fullBody }
    var nextDay: Split { defaultSplit.method == nil ? .full : defaultSplit }

    func nextDay(for selection: TrainingMethod) -> Split {
        if selection == method { return nextDay }
        return pausedDays?[selection] ?? selection.days[0]
    }

    mutating func chooseMethod(_ selection: TrainingMethod) {
        let day = nextDay(for: selection)
        // A manual method switch must agree with Settings and replayed setup.
        // Preserve an explicit 4–7 day schedule across changes within P/P/L.
        if let days = trainingDaysPerWeek, TrainingSetup.method(for: days) != selection {
            trainingDaysPerWeek = selection.days.count
        }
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

    mutating func beginSetup() throws {
        guard active == nil else { throw TrainingError.active }
        setupGymID = selectedGymID ?? setupGymID
        selectedGymID = nil
    }

    mutating func saveGym(_ gym: Gym) throws {
        guard gym.isValid else { throw TrainingError.invalidGym }
        if let index = gyms.firstIndex(where: { $0.id == gym.id }) {
            gyms[index] = gym
        } else {
            gyms.append(gym)
        }
        setupGymID = nil
        selectedGymID = gym.id
        usesUntouchedDefaults = nil
    }

    /// Saves onboarding v2 fresh-install defaults (Full gym, 30 minutes, balanced goal)
    /// marked as untouched so enrolling with an existing vault never overwrites vault settings.
    /// No-op if the user already has a saved gym or history.
    mutating func applyFreshInstallDefaults() {
        guard selectedGymID == nil else { return }
        let fullGym: Gym
        if let existing = gyms.first(where: { $0.equipment == Set(Equipment.allCases) }) {
            fullGym = existing
        } else {
            let created = Gym(name: "Full gym", equipment: Set(Equipment.allCases))
            gyms.insert(created, at: 0)
            fullGym = created
        }
        setupGymID = nil
        selectedGymID = fullGym.id
        minutes = 30
        defaultSplit = .full
        goal = nil
        usesUntouchedDefaults = true
    }

    /// Returns true if any gym, routine, or training-setting field changed relative to `previous`
    /// (excluding workout logging, day-plan overrides, triage decisions, and health settings).
    func didCustomizeTrainingSettings(from previous: TrainingLog) -> Bool {
        gyms != previous.gyms
            || selectedGymID != previous.selectedGymID
            || defaultSplit != previous.defaultSplit
            || pausedDays != previous.pausedDays
            || strengthProfile != previous.strengthProfile
            || routines != previous.routines
            || minutes != previous.minutes
            || preferences != previous.preferences
            || preferenceNotes != previous.preferenceNotes
            || loadingSchemes != previous.loadingSchemes
            || recoveryOverrides != previous.recoveryOverrides
            || variability != previous.variability
            || goal != previous.goal
            || trainingDaysPerWeek != previous.trainingDaysPerWeek
            || startWithSuggestions != previous.startWithSuggestions
            || restAlertsEnabled != previous.restAlertsEnabled
            || anchorHeavyBarbellFirst != previous.anchorHeavyBarbellFirst
            || coachPriority != previous.coachPriority
            || weeklyGoal != previous.weeklyGoal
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
        if plan.isReplay == true || plan.isCustom == true {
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

    mutating func prepareNext(_ position: SetPosition, load: Double, reps: Int) throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.prepareNext(position, load: load, reps: reps)
    }

    mutating func correctLastSet(
        workout: UUID, expected: LoggedSet, load: Double, reps: Int, effort: Int?
    ) throws {
        guard active != nil else { throw TrainingError.staleSet }
        try active?.correctLastSet(workout: workout, expected: expected, load: load, reps: reps, effort: effort)
    }

    mutating func adjustRest(by deltaSeconds: Int, at date: Date = .now) {
        active?.adjustRest(by: deltaSeconds, at: date)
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

    mutating func swapActiveLift(_ original: Exercise, with replacement: PlannedLift) throws {
        guard active != nil else { throw TrainingError.staleSet }
        guard preferences[replacement.exercise] != .excluded else { throw TrainingError.unsupported }
        try active?.swapLift(original, with: replacement)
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
            if session.plan.isReplay != true, session.plan.split == coachPriority?.split,
               session.workingSets.contains(where: { $0.exercise == coachPriority?.exercise }) {
                coachPriority = nil
            }
            if session.plan.isReplay != true, session.plan.split.method == method, session.hasSplitWork {
                defaultSplit = method.after(session.plan.split)
            }
        }
        active = nil
        if let previous = temporaryGymReturnID {
            gyms.removeAll { $0.id == session.plan.gym.id }
            selectedGymID = previous
            temporaryGymReturnID = nil
        }
    }

    func week(at date: Date, calendar: Calendar = .current) -> [TrainingGroup: Int] {
        TrainingWeek(log: self, at: date, calendar: calendar).totals
    }

    /// Returns a read-only snapshot with an isolated history and no active session
    /// for chronological recap and progression checks.
    func isolating(history snapshot: [TrainingSession]) -> TrainingLog {
        var copy = self
        copy.history = snapshot
        copy.active = nil
        if let previous = copy.temporaryGymReturnID {
            copy.gyms.removeAll { $0.id == selectedGymID }
            copy.selectedGymID = previous
            copy.temporaryGymReturnID = nil
        }
        return copy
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

    mutating func setReview(_ review: WorkoutReview?, for id: UUID) throws {
        guard let index = history.firstIndex(where: { $0.id == id }), review?.isValid != false else {
            throw TrainingError.incompatibleFile
        }
        history[index].review = review?.isEmpty == true ? nil : review
    }

    mutating func ensureAllLoggedSetsHaveIDs() {
        active?.ensureLoggedSetIDs()
        for index in history.indices {
            history[index].ensureLoggedSetIDs()
        }
    }

    mutating func setTriageDecision(_ entry: TriageDecisionEntry) throws {
        guard entry.isValid else { throw TrainingError.incompatibleFile }
        var map = triageDecisions ?? [:]
        map[entry.pairKey] = entry
        triageDecisions = map
    }

    mutating func removeTriageDecision(pairKey: String) {
        guard var map = triageDecisions else { return }
        map.removeValue(forKey: pairKey)
        triageDecisions = map.isEmpty ? nil : map
    }

    mutating func clearSetupGymIDIfMatching(_ id: UUID) {
        if setupGymID == id {
            setupGymID = nil
        }
    }

    mutating func replaceSyncedSessions(active newActive: TrainingSession?, history newHistory: [TrainingSession]) {
        active = newActive
        history = newHistory
    }

    /// A planning estimate. Matched Health workouts add telemetry to a local
    /// session, never a second load or a second set of muscle penalties.
    func recovery(at date: Date, including workouts: [HealthWorkout] = []) -> [Muscle: Int] {
        var fatigue: [Muscle: Double] = [:]
        let matches = HealthMatches(sessions: history, imports: workouts)
        for session in history + [active].compactMap({ $0 }) {
            let review = session.review ?? matches.linked[session.id]?.review
            var points: [Muscle: Double] = [:]
            for set in session.workingSets where set.loggedAt <= date {
                let remaining = WorkoutReview.remaining(since: set.loggedAt, at: date)
                let contribution = Double(10 - (set.repsInReserve ?? 2)) * (review?.effortFactor ?? 1)
                points[set.exercise.muscle, default: 0] += contribution * remaining
            }
            if let end = session.finishedAt {
                review?.applyFeelings(to: &points, remaining: WorkoutReview.remaining(since: end, at: date))
            }
            fatigue.merge(points, uniquingKeysWith: +)
        }
        for workout in matches.standalone {
            fatigue.merge(workout.recoveryPoints(at: date), uniquingKeysWith: +)
        }
        var result = fatigue.mapValues { Int(max(0, 100 - $0).rounded()) }
        for muscle in Muscle.allCases {
            if let manual = activeRecoveryOverride(for: muscle, at: date) {
                result[muscle] = manual.value
            }
        }
        return result
    }

    /// The newest explicit response for each muscle, independent of the
    /// estimated percentage or a manual planning override.
    func recentFeelings(at date: Date, including workouts: [HealthWorkout]) -> [Muscle: WorkoutReview.Feeling] {
        let matches = HealthMatches(sessions: history, imports: workouts)
        var values: [Muscle: (Date, WorkoutReview.Feeling)] = [:]
        func include(_ review: WorkoutReview?, at end: Date) {
            guard let review, WorkoutReview.remaining(since: end, at: date) > 0 else { return }
            for (muscle, value) in review.feelings where values[muscle]?.0 ?? .distantPast < end {
                values[muscle] = (end, value)
            }
        }
        for session in history {
            if let end = session.finishedAt { include(session.review ?? matches.linked[session.id]?.review, at: end) }
        }
        for workout in matches.standalone { include(workout.review, at: workout.endedAt) }
        return values.mapValues(\.1)
    }

    var isValid: Bool {
        version == 1 && !gyms.isEmpty && gyms.allSatisfy(\.isValid) && validCoachData
            && (trainingDaysPerWeek.map(TrainingSetup.dayOptions.contains) ?? true)
            && (strengthProfile?.isValid ?? true)
            && (recoveryOverrides?.values.allSatisfy(\.isValid) ?? true)
            && (routines?.allSatisfy(\.isValid) ?? true)
            && Set((routines ?? []).map(\.id)).count == (routines ?? []).count
            && (pausedDays?.allSatisfy { $0.key.days.contains($0.value) } ?? true)
            && (preferenceNotes?.values.allSatisfy { $0.count <= Self.noteLimit } ?? true)
            && (dayPlanOverride?.isValid ?? true)
            && (triageDecisions?.allSatisfy { $0.key == $0.value.pairKey && $0.value.isValid } ?? true)
            && Set(gyms.map(\.id)).count == gyms.count && (selectedGymID == nil || gym != nil)
            && (setupGymID == nil || (selectedGymID == nil && gyms.contains { $0.id == setupGymID }))
            && weeklyGoal.count == TrainingGroup.splitGroups.count
            && TrainingGroup.splitGroups.allSatisfy { (1...100).contains(weeklyGoal[$0] ?? 0) }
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
        guard review == nil || (finishedAt != nil && review?.isValid == true),
              plan.gym.isValid,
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
        if let restStartedAt {
            guard Self.isSaneDate(restStartedAt),
                  let restUntil,
                  restStartedAt <= restUntil
            else { return false }
        }
        // Each save validates the full history. Solve the frozen gym's plate
        // inventory once per session across planned and logged barbell sets.
        lazy var barbellRange = plan.gym.barbellRange
        func allowsLoad(_ load: Double, for exercise: Exercise) -> Bool {
            if exercise.gear.contains(.barbell) { return barbellRange.contains(load) }
            return plan.gym.allowsLoad(load, for: exercise)
        }
        for lift in plan.lifts {
            guard !lift.sets.isEmpty, plan.gym.supports(lift.exercise) else { return false }
            for target in lift.sets {
                guard (1...999).contains(target.reps),
                      allowsLoad(target.load, for: lift.exercise)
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
                  allowsLoad(set.actual.load, for: lift.exercise),
                  (0...4).contains(set.repsInReserve ?? 0)
            else { return false }
        }
        if let preparedSet {
            guard let next, preparedSet.matches(next),
                  preparedSet.load != nil || preparedSet.reps != nil,
                  (1...999).contains(next.target.reps),
                  allowsLoad(next.target.load, for: next.exercise)
            else { return false }
        }
        return true
    }
}
