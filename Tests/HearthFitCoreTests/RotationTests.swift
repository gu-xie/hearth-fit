import Foundation
import Testing
@testable import HearthFitCore

private func finishSet(in log: inout TrainingLog, on day: Split, replay: Bool = false) throws {
    let gym = try #require(log.gym)
    let planner = Planner(gym: gym, split: day, minutes: 30, preferences: [:], recovery: [:])
    var plan = try planner.makePlan(exercises: planner.exercises(), loads: [:])
    plan.isReplay = replay
    try log.begin(plan)
    try log.record(try #require(log.active?.next), load: 0, reps: 10)
    try log.end()
}

@Test func rotationsResumeIndependentlyAndFollowTheDayActuallyTrained() throws {
    var log = TrainingLog()
    try log.saveGym(log.gyms[2])
    log.chooseMethod(.pushPullLegs)
    #expect(log.nextDay == .push)
    try finishSet(in: &log, on: .push)
    #expect(log.nextDay == .pull)
    log.chooseMethod(.upperLower)
    #expect(log.nextDay == .upper)
    try finishSet(in: &log, on: .upper)
    log.chooseMethod(.fullBody)
    try finishSet(in: &log, on: .full)
    #expect(log.nextDay == .full)
    log = try LocalLog.decode(JSONEncoder().encode(log))
    log.chooseMethod(.upperLower)
    #expect(log.nextDay == .lower)
    try finishSet(in: &log, on: .lower)
    #expect(log.nextDay == .upper)
    log.chooseMethod(.pushPullLegs)
    #expect(log.nextDay == .pull)
    try finishSet(in: &log, on: .legs)
    #expect(log.nextDay == .push)
    for day in [Split.push, .pull, .legs] {
        #expect(log.nextDay == day)
        try finishSet(in: &log, on: day)
    }
    #expect(log.nextDay == .push)
    #expect(log.history.count == 8)
}

@Test func aSkippedWarmupOnlyLightFreshOrReplayedDayCannotConsumeARotation() throws {
    var log = TrainingLog()
    try log.saveGym(log.gyms[2])
    log.chooseMethod(.pushPullLegs)
    for day in [Split.light, .fresh, .upper] { try finishSet(in: &log, on: day) }
    try finishSet(in: &log, on: .push, replay: true)
    #expect(log.nextDay == .push)
    let gym = log.gyms[0]
    try log.saveGym(gym)
    let plan = try Planner(gym: gym, split: .push, minutes: 30, preferences: [:], recovery: [:])
        .makePlan(exercises: [.benchPress], loads: [.benchPress: 135])
    try log.begin(plan)
    try log.end()
    try log.begin(plan)
    try log.record(try #require(log.active?.next), load: 45, reps: 10)
    log = try LocalLog.decode(JSONEncoder().encode(log))
    try log.end()
    #expect(log.nextDay == .push && log.history.count == 5)
}

@Test func aLegacyDayMapsToItsTrainingMethod() throws {
    for day in Split.allCases {
        var log = TrainingLog()
        log.defaultSplit = day
        let restored = try LocalLog.decode(JSONEncoder().encode(log))
        #expect(restored.method == (day.method ?? .fullBody))
        #expect(restored.nextDay == (day.method == nil ? .full : day))
    }
}

@Test func allStandardDaysFitTheRequestedWorkingSetCountsAndRestBudget() async throws {
    let pairs = Gym.starters.flatMap { gym in
        TrainingMethod.allCases.flatMap(\.days).map { (gym, $0) }
    }
    try await withThrowingTaskGroup(of: Void.self) { group in
        for (gym, day) in pairs {
            group.addTask {
                for minutes in [20, 30, 45, 60] {
                    let planner = Planner(gym: gym, split: day, minutes: minutes, preferences: [:], recovery: [:])
                    let candidates = planner.candidates
                    let nonCoreCount = candidates.filter { !$0.isCore }.count
                    let maxDistinct = nonCoreCount + (candidates.contains(where: \.isCore) ? 1 : 0)
                    let variantCount = min(12, max(1, nonCoreCount))
                    for variant in 0..<variantCount {
                        let moves = planner.exercises(variation: variant)
                        let weights = Dictionary(uniqueKeysWithValues: moves.compactMap { lift in
                            gym.range(for: lift).map { (lift, $0.load(at: $0.lastIndex)) }
                        })
                        let plan = try planner.makePlan(exercises: moves, loads: weights)
                        #expect(Set(moves).count == moves.count)
                        #expect(Set(moves.filter { !$0.isCore }.map(\.muscle.group)) == Set(day.groups))
                        #expect(plan.timing.seconds <= 60 * minutes)
                        #expect(plan.timing.workSets == 3 * moves.count)
                        #expect(plan.lifts.allSatisfy { $0.workingSets == 3 })
                        if minutes == 30 { #expect((5...6).contains(moves.count)) }
                        if minutes == 45 { #expect(moves.count == min(8, maxDistinct)) }
                    }
                }
            }
        }
        try await group.waitForAll()
    }
}

@Test func onScreenTimeBudgetIncludesEveryTimerAndNoLastRest() throws {
    let gym = Gym.starters[0]
    for minutes in [30, 45] {
        let planner = Planner(gym: gym, split: .full, minutes: minutes, preferences: [:], recovery: [:])
        let moves = planner.exercises()
        #expect(moves.count == (minutes == 30 ? 5 : 8))
        var loads: [Exercise: Double] = [:]
        for lift in moves { loads[lift] = gym.range(for: lift)?.load(at: 20) }
        let plan = try planner.makePlan(exercises: moves, loads: loads)
        let now = Date()
        var session = try TrainingSession(plan: plan, startedAt: now)
        var elapsed = WorkoutTiming.changeover
        while let next = session.next {
            let set = plan.lifts[next.lift].sets[next.set]
            try session.record(next, load: set.load, reps: set.reps, effort: nil, at: now)
            elapsed += set.reps * (plan.lifts[next.lift].exercise.isCore ? WorkoutTiming.coreSecondsPerRep : WorkoutTiming.secondsPerRep)
            elapsed += Int(session.restUntil?.timeIntervalSince(now) ?? 0)
        }
        #expect(session.restUntil == nil && elapsed == plan.timing.seconds)
        #expect(plan.timing.estimatedMinutes == minutes)
    }
}

@MainActor @Test func rotationPreviewMatchesSelectedSessionAndDoesNotDriftOnRetry() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[2])
    store.chooseMethod(.pushPullLegs)
    #expect(store.upcomingDays == [.push, .pull, .legs])
    store.switchTo(.legs)
    #expect(store.upcomingDays == [.legs, .push, .pull])
    store.switchTo(.light)
    #expect(store.upcomingDays == [.light, .push, .pull, .legs])
    store.switchTo(.pull)
    store.start()
    #expect(!store.chooseMethod(.upperLower))
    let position = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(position, load: 0, reps: 10) })
    let resumed = WorkoutStore(file: file)
    #expect(resumed.upcomingDays == [.pull, .legs, .push])
    resumed.end()
    #expect(resumed.upcomingDays == [.legs, .push, .pull])
    let saved = try #require(resumed.log.history.first)
    resumed.setDuration(45)
    #expect(resumed.replay(saved))
    #expect(resumed.minutes == 30)
    #expect(resumed.upcomingDays == [.pull, .legs, .push, .pull])
    resumed.switchTo(resumed.log.nextDay)
    #expect(resumed.minutes == 45 && !resumed.isReplay)
    #expect(resumed.upcomingDays == [.legs, .push, .pull])
}
