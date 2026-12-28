import Foundation
import Testing
@testable import HearthFitCore

private let start = Date(timeIntervalSince1970: 1_781_762_400)

private func startedWorkout() throws -> TrainingLog {
    var log = TrainingLog()
    let gym = log.gyms[0]
    try log.saveGym(gym)
    let planner = Planner(gym: gym, split: .push, minutes: 20, preferences: [:], recovery: [:])
    let plan = try planner.makePlan(exercises: [.benchPress, .pushUp], loads: [.benchPress: 185])
    try log.begin(plan, at: start)
    return log
}

private func recordNext(_ log: inout TrainingLog, at date: Date) throws {
    let active = try #require(log.active)
    let position = try #require(active.next)
    let target = active.plan.lifts[position.lift].sets[position.set]
    try log.record(position, load: target.load, reps: target.reps, effort: 2, at: date)
}

@Test func interruptionRestoresTheExactNextSetAndRestDeadline() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    #expect(try file.load().gym == nil)
    var log = try startedWorkout()
    for index in 0..<10 {
        let date = start.addingTimeInterval(Double(index * 181))
        try file.commit(&log) { try recordNext(&$0, at: date) }
        let restored = try file.load()
        #expect(restored == log)
        #expect(restored.active?.completed.count == index + 1)
        if index == 0 { #expect(restored.active?.restUntil == start.addingTimeInterval(30)) }
        if index == 4 { #expect(restored.active?.restUntil == date.addingTimeInterval(150)) }
        log = restored
    }
    #expect(log.active?.next == nil && log.active?.restUntil == nil)
    try file.commit(&log) { try $0.end(at: start.addingTimeInterval(1800)) }
    let restored = try file.load()
    #expect(restored.active == nil && restored.history.count == 1)
    #expect(restored.history[0].workingSets.count == 6)
    #expect(restored.defaultSplit == .full)
}

@Test func historicalSetsUseThePlateCountsSavedWithEachSession() throws {
    var log = TrainingLog()
    var gym = log.gyms[0]
    gym.barPlates = [10]
    gym.usePlateIncrements = true
    for pairs in [2, 1] {
        gym.barPlatePairs = [10: pairs]
        try log.saveGym(gym)
        let load = 45 + Double(pairs) * 20
        let lift = PlannedLift(exercise: .benchPress, sets: [SetTarget(load: load, reps: 5)])
        let date = start.addingTimeInterval(Double(2 - pairs) * 3600)
        try log.begin(WorkoutPlan(gym: gym, split: .push, minutes: 20, lifts: [lift]), at: date)
        try recordNext(&log, at: date)
        try log.end(at: date.addingTimeInterval(60))
    }
    let data = try JSONEncoder().encode(log)
    #expect(try LocalLog.decode(data) == log)

    // The older gym allowed 85 lb. A modified entry in the newer session
    // cannot borrow the extra pair from that earlier inventory.
    var object = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
    var history = try #require(object["history"] as? [[String: Any]])
    var completed = try #require(history[0]["completed"] as? [[String: Any]])
    var actual = try #require(completed[0]["actual"] as? [String: Any])
    actual["load"] = 85
    completed[0]["actual"] = actual
    history[0]["completed"] = completed
    object["history"] = history
    let invalid = try JSONSerialization.data(withJSONObject: object)
    #expect(throws: TrainingError.incompatibleFile) { try LocalLog.decode(invalid) }
}

@Test func aFailedSaveCannotAdvanceTheSessionOrOverwriteUnreadableHistory() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let bad = Data("incomplete".utf8)
    let file = LocalLog(url: folder.appending(path: "bad.json"))
    try bad.write(to: file.url)
    #expect(throws: DecodingError.self) { try file.load() }
    #expect(try Data(contentsOf: file.url) == bad)
    let blocked = LocalLog(url: file.url.appending(path: "impossible.json"))
    var log = try startedWorkout()
    let before = log
    #expect(throws: (any Error).self) { try blocked.commit(&log) { try recordNext(&$0, at: start) } }
    #expect(log == before)
    var invalid = log
    invalid.weeklyGoal[.pull] = 0
    #expect(throws: TrainingError.incompatibleFile) { try LocalLog.decode(JSONEncoder().encode(invalid)) }
    try file.save(log)
    #expect(throws: TrainingError.incompatibleFile) {
        try file.commit(&log) { $0.weeklyGoal[.pull] = 0 }
    }
    #expect(log == before)
    #expect(try file.load() == before)
}

@Test func invalidEditsAndStaleTapsAreRejected() throws {
    var log = try startedWorkout()
    let pos = try #require(log.active?.next)
    #expect(throws: TrainingError.invalidLoad) { try log.record(pos, load: 47, reps: 10) }
    #expect(throws: TrainingError.invalidReps) { try log.record(pos, load: 45, reps: 0) }
    #expect(throws: TrainingError.invalidEffort) { try log.record(pos, load: 45, reps: 10, effort: 5) }
    try log.record(pos, load: 45, reps: 8, effort: 4, at: start)
    #expect(throws: TrainingError.staleSet) { try log.record(pos, load: 45, reps: 8) }
    #expect(log.active?.completed.count == 1)
    #expect(log.active?.completed.first?.actual.reps == 8)
    #expect(log.active?.completed.first?.repsInReserve == 4)
    log.skipRest()
    #expect(log.active?.restUntil == nil)
    try log.undo()
    #expect(log.active?.next == pos)
    try log.end()
    #expect(log.active == nil && log.history.isEmpty)
}

@Test func partialSessionsCountOnlyWorkSetsAndKeepTheOriginalUnits() throws {
    var log = try startedWorkout()
    let now = start.addingTimeInterval(15 * 60)
    for _ in 0..<4 { try recordNext(&log, at: start) }
    #expect(log.week(at: start).isEmpty && log.recovery(at: start).isEmpty)
    try recordNext(&log, at: now)
    #expect(log.week(at: now)[.push] == 1)
    #expect(log.recovery(at: now)[.chest] == 92)
    #expect(log.recovery(at: now.addingTimeInterval(86400))[.chest] == 96)
    #expect(log.recovery(at: now.addingTimeInterval(172800))[.chest] == 100)
    try log.end(at: now)
    #expect(log.history[0].completed.count == 5)
    #expect(log.week(at: now)[.push] == 1 && log.week(at: now.addingTimeInterval(604800)).isEmpty)
    var gym = try #require(log.gym)
    #expect(log.suggestion(for: .benchPress, in: gym, at: now)?.load == 165)
    gym.bar.maximum = 165
    #expect(log.suggestion(for: .benchPress, in: gym, at: now)?.load == 165)
    let other = Gym(name: "Other", equipment: gym.equipment, unit: .kg)
    #expect(log.suggestion(for: .benchPress, in: other, at: now)?.load == 72.5)
    #expect(log.history[0].plan.gym.unit == .lb)
}
