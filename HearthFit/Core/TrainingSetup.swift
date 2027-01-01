import Foundation

/// The setup screens edit a draft. Only finishing setup changes the saved log.
struct TrainingSetup: Equatable {
    var goal: TrainingGoal
    var days: Int
    var minutes: Int
    var gym: Gym
    var profile: StrengthProfile?
    var startWithSuggestions: Bool

    init(log: TrainingLog) {
        goal = log.effectiveGoal
        days = log.trainingDaysPerWeek ?? log.method.days.count
        minutes = log.minutes
        let prior = log.gyms.first { $0.id == log.setupGymID }
        gym = log.gym ?? prior ?? log.gyms.first ?? Gym(name: "My gym", equipment: [])
        profile = log.strengthProfile
        startWithSuggestions = log.startWithSuggestions ?? true
    }

    static let benchmarks: [Exercise] = [.benchPress, .backSquat, .deadlift]
    static let dayOptions = 1...7

    static func method(for days: Int) -> TrainingMethod {
        switch days {
        case 1: .fullBody
        case 2: .upperLower
        default: .pushPullLegs
        }
    }

    var method: TrainingMethod { Self.method(for: days) }

    var details: StrengthProfile {
        get { profile ?? StrengthProfile() }
        set { profile = newValue }
    }

    // Welcome also edits existing profiles. Only a pristine log and an unchanged
    // draft are defaults. Starter IDs are generated separately for each install.
    private func isUntouchedFirstSetup(in log: TrainingLog) -> Bool {
        guard log.selectedGymID == nil, log.setupGymID == nil, log.history.isEmpty,
              self == TrainingSetup(log: log) else { return false }
        var initial = TrainingLog()
        guard initial.gyms.count == log.gyms.count else { return false }
        for i in initial.gyms.indices { initial.gyms[i].id = log.gyms[i].id }
        return !log.didCustomizeTrainingSettings(from: initial)
    }

    func apply(to log: inout TrainingLog) throws {
        guard log.active == nil else { throw TrainingError.active }
        let profile = details.normalized
        guard Self.dayOptions.contains(days), [20, 30, 45, 60].contains(minutes),
              profile.isValid else { throw TrainingError.incompatibleFile }
        let untouched = isUntouchedFirstSetup(in: log)
        try log.saveGym(gym)
        log.setGoal(goal)
        try log.setTrainingDays(days)
        log.minutes = minutes
        log.strengthProfile = profile == StrengthProfile() ? nil : profile
        log.startWithSuggestions = startWithSuggestions
        if untouched { log.usesUntouchedDefaults = true }
    }
}

extension TrainingLog {
    mutating func setTrainingDays(_ days: Int) throws {
        guard active == nil else { throw TrainingError.active }
        guard TrainingSetup.dayOptions.contains(days) else { throw TrainingError.incompatibleFile }
        trainingDaysPerWeek = days
        chooseMethod(TrainingSetup.method(for: days))
    }

    /// Keep the first-workout preview and Today on the same planner, including
    /// a returning lifter's paused day, preferences, recent work and recovery.
    func planner(for gym: Gym, split: Split, minutes: Int, at date: Date,
                 including activities: [HealthWorkout]) -> Planner {
        var recent: [Exercise: Int] = [:]
        for session in history.prefix(3) {
            for lift in Set(session.workingSets.map(\.exercise)) {
                recent[lift, default: 0] += 1
            }
        }
        return Planner(
            gym: gym, split: split, minutes: minutes, preferences: preferences,
            recovery: recovery(at: date, including: activities),
            variability: variability ?? .balanced, recentCounts: recent,
            anchorHeavyBarbellFirst: effectiveAnchorHeavyBarbellFirst
        )
    }
}

/// No placeholder training weights. A nil prescription means the lifter must
/// pick a load or swap the movement before starting.
struct SetupPlan {
    struct Row: Identifiable {
        let id: Exercise
        let suggestion: WeightSuggestion?
        let lift: PlannedLift?
    }

    let day: Split
    let rows: [Row]
    let gym: Gym
    let minutes: Int

    init?(setup: TrainingSetup, log: TrainingLog, date: Date, activities: [HealthWorkout]) {
        var candidate = log
        guard (try? setup.apply(to: &candidate)) != nil else { return nil }
        let day = candidate.reviewedRotation(for: candidate.method, at: date, including: activities)?.next
            ?? candidate.nextDay
        let gym = setup.gym
        self.day = day
        self.gym = gym
        minutes = setup.minutes
        let planner = candidate.planner(for: gym, split: day, minutes: setup.minutes, at: date, including: activities)
        let plannedExercises = planner.exercises()
        rows = plannedExercises.map { exercise in
            let suggestion = candidate.suggestion(for: exercise, in: gym, at: date)
            let load = gym.range(for: exercise) == nil ? nil : suggestion?.load
            let lift = try? PlannedLift.build(
                exercise, in: gym, topLoad: load, light: false, scheme: candidate.loadingScheme(for: exercise),
                history: candidate.history, goal: candidate.effectiveGoal,
                heroWarmup: Planner.usesDumbbellHeroWarmup(exercise, in: plannedExercises, split: day)
            )
            return Row(id: exercise, suggestion: suggestion, lift: lift)
        }
    }
}
