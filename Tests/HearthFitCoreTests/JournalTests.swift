import Foundation
import Testing
@testable import HearthFitCore

private func examplePlan(
    in gym: Gym, split: Split = .push, lifts: [Exercise], weights: [Exercise: Double] = [:]
) throws -> WorkoutPlan {
    try Planner(gym: gym, split: split, minutes: 20, preferences: [:], recovery: [:])
        .makePlan(exercises: lifts, loads: weights)
}

@Test func heldSlotsRespectEquipmentExclusionsAndUniqueness() {
    let gym = Gym.starters[0]
    for split in Split.allCases {
        for minutes in [20, 30, 45, 60] {
            let planner = Planner(gym: gym, split: split, minutes: minutes, preferences: [:], recovery: [:])
            let initial = planner.exercises()
            let last = initial.count - 1
            for variation in 1...6 {
                let lifts = planner.exercises(variation: variation, keeping: [0: initial[0], last: initial[last]])
                #expect(lifts.count == initial.count)
                #expect(lifts.first == initial.first && lifts.last == initial.last)
                #expect(Set(lifts).count == lifts.count)
            }
        }
    }
    let limited = Planner(gym: Gym.starters[2], split: .push, minutes: 60, preferences: [.pushUp: .excluded], recovery: [:])
    let result = limited.exercises(keeping: [0: .benchPress, 1: .pushUp, 2: .pikePushUp])
    #expect(Set(result.filter { !$0.isCore }) == Set(limited.candidates.filter { !$0.isCore }))
    #expect(result.filter(\.isCore).count == 1 && result.last?.isCore == true)
    let repeated = limited.exercises(keeping: [0: .pikePushUp, 1: .pikePushUp])
    #expect(repeated.first == .pikePushUp && Set(repeated).count == repeated.count)
}

@MainActor @Test func mixKeepsPinnedLoadsUntilAProfileOrPreferenceDisallowsThem() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = WorkoutStore(file: LocalLog(url: folder.appending(path: "mix.json")))
    store.choose(store.log.gyms[0])
    store.useWeights([.benchPress: 125])
    store.toggleHold(.benchPress)
    for _ in 0..<8 {
        let previous = store.exercises
        store.shuffle()
        #expect(store.exercises != previous)
        #expect(store.exercises.first == .benchPress)
        #expect(store.loads[.benchPress] == 125)
    }
    store.replace(.benchPress, with: .floorPress)
    #expect(store.held == [.floorPress])
    store.setPreference(.excluded, for: .floorPress)
    #expect(store.held.isEmpty)
    let first = try #require(store.exercises.first)
    store.toggleHold(first)
    store.choose(store.log.gyms[2])
    #expect(store.held.isEmpty && store.loads.isEmpty)
    store.exercises.forEach { store.toggleHold($0) }
    let fixed = store.exercises
    store.shuffle()
    #expect(store.exercises == fixed && store.message != nil)
    store.switchTo(.legs)
    #expect(store.held.isEmpty)
}

@Test func barChangesUseTheLastActualLoadAndResetAtANewLift() throws {
    var gym = Gym.starters[0]
    gym.bar = LoadRange(minimum: 20, increment: 0.25, maximum: 120)
    let plan = try examplePlan(in: gym, lifts: [.benchPress, .overheadPress, .pushUp],
                               weights: [.benchPress: 60, .overheadPress: 40])
    var session = try TrainingSession(plan: plan, startedAt: .now)
    #expect(session.changePerSide(to: 20) == 0)
    #expect(session.changePerSide(to: 20.25) == 0.125)
    #expect(session.changePerSide(to: 20.10) == nil)
    #expect(session.changePerSide(to: 125) == nil)
    try session.record(try #require(session.next), load: 25.25, reps: 8, effort: nil, at: .now)
    #expect(session.changePerSide(to: 25.25) == 0)
    #expect(session.changePerSide(to: 25) == -0.125)
    #expect(session.changePerSide(to: 30.25) == 2.5)
    while let position = session.next {
        if position.lift == 1 && position.set == 0 {
            #expect(session.changePerSide(to: 20) == 0)
        }
        if position.lift == 2 {
            #expect(session.changePerSide(to: 20) == nil)
        }
        let target = plan.lifts[position.lift].sets[position.set]
        try session.record(position, load: target.load, reps: target.reps, effort: nil, at: .now)
    }
    #expect(session.changePerSide(to: 20) == nil)
}

@Test func reuseUsesActualWorkingWeightsAndOnlyLiftsThatStillFit() throws {
    let gym = Gym.starters[0]
    let plan = try examplePlan(in: gym, lifts: [.benchPress, .shoulderPress, .pushUp, .lateralRaise],
                               weights: [.benchPress: 185, .shoulderPress: 25, .lateralRaise: 10])
    var session = try TrainingSession(plan: plan, startedAt: .now)
    for count in 0..<11 {
        let position = try #require(session.next)
        let set = plan.lifts[position.lift].sets[position.set]
        try session.record(position, load: count == 6 ? 175 : set.load, reps: set.reps, effort: nil, at: .now)
        if count == 0 {
            let early = SessionReplay(session: session, gym: gym, preferences: [:])
            #expect(early.exercises == [.benchPress] && early.loads.isEmpty)
        }
    }
    try session.finish(at: .now)
    let all = SessionReplay(session: session, gym: gym, preferences: [:])
    #expect(all.exercises == [.benchPress, .shoulderPress, .pushUp])
    #expect(all.loads == [.benchPress: 175, .shoulderPress: 25])
    let metric = Gym(name: "Hotel", equipment: [.dumbbells], unit: .kg)
    let away = SessionReplay(session: session, gym: metric, preferences: [.pushUp: .excluded])
    #expect(away.exercises == [.shoulderPress] && away.loads.isEmpty)
    #expect(away.skipped == [.benchPress, .pushUp])
    var limited = gym
    limited.bar.maximum = 135
    limited.dumbbell.increment = 15
    let noWeights = SessionReplay(session: session, gym: limited, preferences: [:])
    #expect(noWeights.exercises == all.exercises && noWeights.loads.isEmpty)
}

@MainActor @Test func reuseCreatesAReviewableDraftAndProtectsAnActiveWorkout() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = WorkoutStore(file: LocalLog(url: folder.appending(path: "replay.json")))
    let gym = store.log.gyms[0]
    store.choose(gym)
    let plan = try examplePlan(in: gym, lifts: [.floorPress, .pushUp], weights: [.floorPress: 25])
    #expect(store.save { log in
        try log.begin(plan)
        if let first = log.active?.next, first.target.isWarmup {
            try log.record(first, load: first.target.load, reps: first.target.reps)
        }
        guard let position = log.active?.next else { throw TrainingError.emptyPlan }
        try log.record(position, load: 20, reps: 9)
        try log.end()
    })
    let saved = try #require(store.log.history.first)
    store.choose(store.log.gyms[2])
    let before = store.exercises
    #expect(!store.replay(saved))
    #expect(store.exercises == before)
    store.choose(store.log.gyms[1])
    store.toggleHold(.floorPress)
    #expect(store.replay(saved))
    #expect(store.exercises == [.floorPress] && store.loads == [.floorPress: 20])
    #expect(store.held.isEmpty && store.log.active == nil && store.log.history == [saved])
    #expect(store.log.defaultSplit == .full && store.log.minutes == 30)
    #expect(store.split == .push && store.minutes == 20)
    store.start()
    let active = try #require(store.log.active)
    #expect(!store.replay(saved))
    #expect(store.log.active == active)
    store.end()
    #expect(store.split == .full && store.minutes == 30 && store.log.history == [saved])
}

@Test func weekRespectsFirstWeekdayAndCreditsEachGroupSeparately() throws {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
    calendar.firstWeekday = 2
    let monday = try #require(calendar.date(from: DateComponents(year: 2026, month: 3, day: 9)))
    let sunday = monday.addingTimeInterval(-45)
    var log = TrainingLog()
    let gym = log.gyms[2]
    try log.saveGym(gym)
    log.weeklyGoal = [.push: 1, .pull: 2, .legs: 3]
    let plan = try examplePlan(in: gym, lifts: [.pushUp])
    try log.begin(plan, at: sunday)
    for delta: TimeInterval in [-1, 1, 60] {
        let position = try #require(log.active?.next)
        try log.record(position, load: 0, reps: 10, at: monday.addingTimeInterval(delta))
    }
    let prior = TrainingWeek(log: log, at: sunday, calendar: calendar)
    #expect(prior.days.count == 7 && prior.days.last?.total == 1 && prior.totals == [.push: 1])
    #expect(prior.days.allSatisfy { calendar.component(.hour, from: $0.date) == 0 })
    let current = TrainingWeek(log: log, at: monday, calendar: calendar)
    #expect(current.days.first?.total == 2 && current.totals == [.push: 2])
    #expect(current.credited == 1 && current.target == 6)
    try log.end(at: monday.addingTimeInterval(90))
    #expect(log.week(at: monday, calendar: calendar) == current.totals)
    calendar.firstWeekday = 1
    let combined = TrainingWeek(log: log, at: monday, calendar: calendar)
    #expect(combined.days[0].total == 1 && combined.days[1].total == 2)
    #expect(combined.totals == [.push: 3] && combined.credited == 1)
}

@Test func matchComparesWorkIndicesAndRespectsTodaysWeightLimitAndUnits() throws {
    var log = TrainingLog()
    let gym = log.gyms[0]
    try log.saveGym(gym)
    let full = try examplePlan(in: gym, lifts: [.benchPress], weights: [.benchPress: 185])
    try log.begin(full)
    for index in 0...4 {
        let position = try #require(log.active?.next)
        let target = full.lifts[0].sets[index]
        try log.record(position, load: index == 4 ? 70 : target.load, reps: 8, effort: 3)
    }
    try log.end()
    func draft(_ gym: Gym, top: Double) throws -> TrainingSession {
        let plan = try examplePlan(in: gym, lifts: [.benchPress], weights: [.benchPress: top])
        var draft = try TrainingSession(plan: plan, startedAt: .now)
        #expect(log.previousWorkSet(for: draft) == nil)
        for step in plan.lifts[0].sets where step.isWarmup {
            try draft.record(try #require(draft.next), load: step.load, reps: step.reps, effort: nil, at: .now)
        }
        return draft
    }
    var current = try draft(gym, top: 100)
    let prior = try #require(log.previousWorkSet(for: current))
    #expect(prior.target == SetTarget(load: 70, reps: 8))
    #expect(prior.canMatch)
    try current.record(try #require(current.next), load: 80, reps: 9, effort: nil, at: .now)
    #expect(log.previousWorkSet(for: current) == nil)
    let lighter = try draft(gym, top: 55)
    #expect(log.previousWorkSet(for: lighter)?.canMatch == false)
    let metric = Gym(name: "Other", equipment: gym.equipment, unit: .kg)
    let away = try draft(metric, top: 75)
    #expect(log.previousWorkSet(for: away)?.canMatch == false)
    var sparse = gym
    sparse.bar.increment = 10
    let limited = try draft(sparse, top: 95)
    #expect(log.previousWorkSet(for: limited)?.canMatch == false)
}

@Test("Workout details and accessibility copy omit time-based recovery estimates on both platforms")
func workoutDetailCopyExcludesRecoveryEstimates() throws {
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    let androidUI = "android/app/src/main/java/app/hearthfit/android/ui"
    let androidCore = "android/core/src/main/kotlin/app/hearthfit/core"
    // Include shared copy builders and the embedded report, as well as the
    // native sheets and inline panes. This covers labels that aren't visible.
    let surfaces = [
        "HearthFit/UI/JournalView.swift", "HearthFit/UI/WorkoutReviewView.swift",
        "HearthFit/UI/SessionRecapCard.swift", "HearthFit/UI/WorkoutSummarySheet.swift",
        "HearthFit/UI/HealthV5/PostWorkoutSummaryView.swift",
        "HearthFit/Core/SessionRecap.swift", "HearthFit/Core/CardioReport.swift",
        "HearthFit/UI/CardioReportView.swift", "HearthFit/CardioReport.bundle/index.html",
        "HearthFit/CardioReport.bundle/report.js",
        "\(androidUI)/journal/JournalView.kt", "\(androidUI)/journal/WorkoutReviewView.kt",
        "\(androidUI)/workout/SessionRecapCard.kt", "\(androidUI)/workout/WorkoutSummarySheet.kt",
        "\(androidUI)/today/TodayDayRail.kt", "\(androidUI)/CardioReportView.kt",
        "\(androidCore)/SessionRecap.kt", "\(androidCore)/CardioReport.kt"
    ]
    let forbidden = #"\brecovery\s+estimates?\b|\b(?:24|36|48)[\s-]*(?:hours?|hrs?|h)\b"#
    for path in surfaces {
        let source = try String(contentsOf: root.appendingPathComponent(path), encoding: .utf8)
        #expect(source.range(of: forbidden, options: [.regularExpression, .caseInsensitive]) == nil,
                "Unexpected recovery estimate in \(path)")
    }
}
