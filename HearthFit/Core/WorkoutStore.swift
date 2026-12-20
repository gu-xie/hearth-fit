import Foundation
import Observation

/// Drafts stay in memory. Starting freezes an exact plan, including the gym,
/// so later profile edits cannot reinterpret the weights in a saved session.
@MainActor @Observable
final class WorkoutStore {
    private let file: LocalLog
    private let now: () -> Date
    let health: HealthSync
    var logURL: URL { file.url }
    private(set) var log = TrainingLog()
    private(set) var loadFailed = false
    private(set) var split: Split = .full
    private(set) var isReplay = false
    private var replaySourceID: UUID?
    private(set) var minutes = 30
    private(set) var held: Set<Exercise> = []
    private(set) var exercises: [Exercise] = []
    private(set) var loads: [Exercise: Double] = [:]
    private(set) var suggestions: [Exercise: WeightSuggestion] = [:]
    private var variation = 0
    private var draftCustomized = false
    private var draftSheetCount = 0
    private var pendingHealthReplan = false
    var message: String?

    init(
        file: LocalLog = .application,
        healthClient: (any WorkoutHealthClient)? = nil,
        now: @escaping () -> Date = { .now }
    ) {
        self.file = file
        self.now = now
        health = HealthSync(client: healthClient)
        reload()
    }

    func reload() {
        do {
            log = try file.load()
            loadFailed = false
            message = nil
            resetDraft()
        } catch {
            loadFailed = true
        }
    }

    @discardableResult
    func save(_ update: (inout TrainingLog) throws -> Void) -> Bool {
        guard !loadFailed else { return false }
        do {
            try file.commit(&log, update)
            return true
        } catch {
            message = error.localizedDescription
            return false
        }
    }

    var recoveryActivities: [HealthWorkout] {
        guard let settings = log.health, settings.importWorkouts, settings.useForRecovery else { return [] }
        return health.workouts
    }

    /// A late query must never rewrite a replay, manual swap, confirmed
    /// weight, mixed plan, an in-progress session, or an open editing sheet.
    var canReplanForHealth: Bool {
        log.active == nil && !isReplay && !draftCustomized && draftSheetCount == 0
            && loads.isEmpty && variation == 0
    }

    func beginDraftSheet() {
        draftSheetCount += 1
    }

    func endDraftSheet() {
        draftSheetCount = max(0, draftSheetCount - 1)
        if draftSheetCount == 0 && pendingHealthReplan {
            pendingHealthReplan = false
            replanForHealth()
        }
    }

    func replanForHealth() {
        guard log.active == nil && !isReplay && !draftCustomized && loads.isEmpty && variation == 0 else { return }
        if draftSheetCount > 0 {
            pendingHealthReplan = true
            return
        }
        let target = planner?.exercises(keeping: keptSlots) ?? []
        if target != exercises { refresh() }
    }

    var planner: Planner? {
        guard let gym = log.gym else { return nil }
        return Planner(gym: gym, split: split, minutes: minutes, preferences: log.preferences,
                       recovery: log.recovery(at: now(), including: recoveryActivities))
    }

    /// Show this session and the days that will follow it if it's saved.
    /// A replay or a lighter day sits in front of the regular rotation.
    var upcomingDays: [Split] {
        let current = log.active?.plan.split ?? split
        let extra = (log.active?.plan.isReplay ?? isReplay) || current.method != log.method
        var day = extra ? log.nextDay : current
        var days: [Split] = extra ? [current] : []
        for _ in log.method.days {
            days.append(day)
            day = log.method.after(day)
        }
        return days
    }

    var needsWeights: Bool {
        guard let gym = log.gym else { return false }
        return exercises.contains { gym.range(for: $0) != nil && loads[$0] == nil }
    }

    func preview(_ exercise: Exercise) -> PlannedLift? {
        guard let gym = log.gym else { return nil }
        return try? PlannedLift.build(exercise, in: gym, topLoad: loads[exercise], light: split == .light)
    }

    private var draftLifts: [PlannedLift] {
        guard let gym = log.gym else { return [] }
        return exercises.compactMap { lift -> PlannedLift? in
            if let exact = preview(lift) { return exact }
            guard let range = gym.range(for: lift) else { return nil }
            // Reserve a full ramp while the weight is unknown. This value is
            // used for time only and is never a suggested or confirmed load.
            let estimate = suggestions[lift]?.load ?? range.load(at: range.lastIndex)
            return try? PlannedLift.build(lift, in: gym, topLoad: estimate, light: split == .light)
        }
    }

    var timing: WorkoutTiming? {
        guard log.gym != nil, !exercises.isEmpty else { return nil }
        return WorkoutTiming(lifts: draftLifts, minutes: minutes)
    }

    func movementRoutine(focus: Exercise? = nil) -> MovementRoutine? {
        MovementRoutine(lifts: draftLifts, split: split, minutes: minutes, focus: focus)
    }

    @discardableResult
    func setStrengthProfile(_ profile: StrengthProfile?) -> Bool {
        guard save({ $0.strengthProfile = profile }) else { return false }
        updateSuggestions()
        return true
    }

    private static func hasSameCapabilities(_ lhs: Gym, _ rhs: Gym) -> Bool {
        var normalized = lhs
        normalized.id = rhs.id
        normalized.name = rhs.name
        return normalized == rhs
    }

    @discardableResult
    func choose(_ gym: Gym) -> Bool {
        let previous = log.gym
        let sameGym = previous?.id == gym.id && previous?.unit == gym.unit
        guard log.active == nil, save({ try $0.saveGym(gym) }) else { return false }
        if let previous, previous.id == gym.id, Self.hasSameCapabilities(previous, gym) {
            return true
        }
        let compatibleReviewed = sameGym
            ? loads.filter { gym.supports($0.key) && gym.range(for: $0.key)?.contains($0.value) == true }
            : [:]
        if isReplay {
            if let sourceID = replaySourceID,
               let source = log.history.first(where: { $0.id == sourceID }) {
                let rebuilt = SessionReplay(session: source, gym: gym, preferences: log.preferences)
                if !rebuilt.exercises.isEmpty {
                    exercises = rebuilt.exercises
                    loads = rebuilt.loads
                    for (exercise, value) in compatibleReviewed where rebuilt.exercises.contains(exercise) {
                        loads[exercise] = value
                    }
                    held.formIntersection(exercises)
                    variation = 0
                    updateSuggestions()
                    return true
                }
            }
            resetDraft()
            return true
        }
        loads = compatibleReviewed
        draftCustomized = !loads.isEmpty
        refresh()
        return true
    }

    @discardableResult
    func chooseMethod(_ value: TrainingMethod) -> Bool {
        guard log.active == nil, save({ $0.chooseMethod(value) }) else { return false }
        switchTo(log.nextDay)
        return true
    }

    func switchTo(_ value: Split) {
        if isReplay { minutes = log.minutes }
        if isReplay || (value == .light) != (split == .light) { loads = [:] }
        isReplay = false
        replaySourceID = nil
        draftCustomized = false
        split = value
        held = []
        refresh()
    }

    func setDuration(_ minutes: Int) {
        if save({ $0.minutes = minutes }) {
            isReplay = false
            replaySourceID = nil
            draftCustomized = false
            self.minutes = minutes
            refresh()
        }
    }

    @discardableResult
    func setPreference(
        _ preference: Preference, for exercise: Exercise, note: String? = nil, keepOrder: Bool = false
    ) -> Bool {
        let previous = log.preferences[exercise] ?? .neutral
        guard save({ try $0.setPreference(preference, for: exercise, note: note) }) else { return false }
        if previous != preference, !keepOrder || preference == .excluded || previous == .excluded { refresh() }
        return true
    }

    func replace(_ old: Exercise, with alternative: Exercise) {
        guard let index = exercises.firstIndex(of: old),
              planner?.replacements(for: old, in: exercises).contains(alternative) == true
        else { return }
        exercises[index] = alternative
        draftCustomized = true
        if held.remove(old) != nil { held.insert(alternative) }
        updateSuggestions()
    }

    func toggleHold(_ lift: Exercise) {
        guard exercises.contains(lift) else { return }
        if !held.insert(lift).inserted { held.remove(lift) }
    }

    private var keptSlots: [Int: Exercise] {
        Dictionary(uniqueKeysWithValues: exercises.enumerated().compactMap { index, lift in
            held.contains(lift) ? (index, lift) : nil
        })
    }

    func shuffle() {
        guard let planner else { return }
        let fixed = keptSlots
        for _ in planner.candidates {
            variation += 1
            let candidates = planner.exercises(variation: variation, keeping: fixed)
            if candidates != exercises {
                exercises = candidates
                draftCustomized = true
                updateSuggestions()
                return
            }
        }
        // A strong preference or recent training can otherwise make every
        // rotation identical. Let the explicit Mix action change an open slot.
        for lift in exercises.reversed() where !held.contains(lift) {
            if let other = planner.replacements(for: lift, in: exercises).first {
                replace(lift, with: other)
                return
            }
        }
        message = held.isEmpty ? "No other combination fits this gym and split." : "Release a held lift to mix in another exercise."
    }

    private func refresh() {
        variation = 0
        pendingHealthReplan = false
        exercises = planner?.exercises(keeping: keptSlots) ?? []
        held.formIntersection(exercises)
        updateSuggestions()
    }

    private func resetDraft() {
        isReplay = false
        replaySourceID = nil
        draftCustomized = false
        pendingHealthReplan = false
        loads = [:]
        held = []
        minutes = log.minutes
        split = log.nextDay
        refresh()
    }

    private func updateSuggestions() {
        suggestions = [:]
        guard let gym = log.gym else { return }
        for lift in exercises {
            suggestions[lift] = log.suggestion(for: lift, in: gym, light: split == .light)
        }
    }

    func useWeights(_ values: [Exercise: Double]) {
        guard let gym = log.gym else { return }
        for (exercise, value) in values where gym.range(for: exercise)?.contains(value) == true {
            loads[exercise] = value
            draftCustomized = true
        }
    }

    /// Only stage a draft. The current gym, saved split, original session and
    /// defaults stay untouched, even when this is a partial workout.
    func replay(_ session: TrainingSession) -> Bool {
        guard log.active == nil, let gym = log.gym,
              log.history.contains(where: { $0.id == session.id }) else { return false }
        let draft = SessionReplay(session: session, gym: gym, preferences: log.preferences)
        guard !draft.exercises.isEmpty else { return false }
        exercises = draft.exercises
        loads = draft.loads
        isReplay = true
        replaySourceID = session.id
        draftCustomized = true
        split = session.plan.split
        minutes = session.plan.minutes
        held = []
        variation = 0
        updateSuggestions()
        return true
    }

    func start() {
        guard let planner else { return }
        do {
            var plan = try planner.makePlan(exercises: exercises, loads: loads)
            if isReplay { plan.isReplay = true }
            save { try $0.begin(plan) }
        } catch {
            message = error.localizedDescription
        }
    }

    func end() {
        if save({ try $0.end() }) { resetDraft() }
    }
}
