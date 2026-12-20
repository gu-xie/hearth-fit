import Foundation
import Observation

/// Drafts stay in memory. Starting freezes an exact plan, including the gym,
/// so later profile edits cannot reinterpret the weights in a saved session.
@MainActor @Observable
final class WorkoutStore {
    private let file: LocalLog
    var logURL: URL { file.url }
    private(set) var log = TrainingLog()
    private(set) var loadFailed = false
    private(set) var split: Split = .full
    private(set) var isReplay = false
    private(set) var minutes = 30
    private(set) var held: Set<Exercise> = []
    private(set) var exercises: [Exercise] = []
    private(set) var loads: [Exercise: Double] = [:]
    private(set) var suggestions: [Exercise: WeightSuggestion] = [:]
    private var variation = 0
    var message: String?

    init(file: LocalLog = .application) {
        self.file = file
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

    var planner: Planner? {
        guard let gym = log.gym else { return nil }
        return Planner(gym: gym, split: split, minutes: minutes, preferences: log.preferences, recovery: log.recovery(at: .now))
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

    @discardableResult
    func choose(_ gym: Gym) -> Bool {
        guard save({ try $0.saveGym(gym) }) else { return false }
        loads = [:]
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
        split = value
        held = []
        refresh()
    }

    func setDuration(_ minutes: Int) {
        if save({ $0.minutes = minutes }) {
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
        exercises = planner?.exercises(keeping: keptSlots) ?? []
        held.formIntersection(exercises)
        updateSuggestions()
    }

    private func resetDraft() {
        isReplay = false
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
