import Foundation
import Testing
@testable import HearthFitCore

struct SetCorrectionTests {
    private let start = Date(timeIntervalSince1970: 1_795_000_000)

    private func workout(_ lifts: [PlannedLift], gym: Gym = Gym.starters[0]) throws -> TrainingLog {
        var log = TrainingLog()
        try log.saveGym(gym)
        try log.begin(WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: lifts), at: start)
        return log
    }

    @discardableResult
    private func recordNext(_ log: inout TrainingLog) throws -> LoggedSet {
        let position = try #require(log.active?.next)
        try log.record(position, load: position.target.load, reps: position.target.reps, at: start)
        return try #require(log.active?.completed.last)
    }

    @Test func preparedLoadSurvivesRelaunchAndPriorCorrectionWithoutChangingThePlan() throws {
        var log = try workout([PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 135, reps: 6), SetTarget(load: 145, reps: 5), SetTarget(load: 155, reps: 4)
        ])])
        let first = try recordNext(&log)
        let original = try #require(log.active)
        let slot = try #require(original.next)
        try log.prepareNext(slot, load: 140, reps: 5)
        log = try LocalLog.decode(JSONEncoder().encode(log))
        #expect(log.active?.next?.target == SetTarget(load: 140, reps: 5))
        #expect(log.active?.plan == original.plan)
        #expect(log.active?.completed == [first])
        #expect(log.active?.restUntil == original.restUntil)
        #expect(log.active?.currentRestToken == original.currentRestToken)
        #expect(throws: TrainingError.staleSet) { try log.prepareNext(slot, load: 130, reps: 7) }
        #expect(throws: TrainingError.staleSet) { try log.record(slot, load: 145, reps: 5) }

        try log.correctLastSet(workout: original.id, expected: first, load: 125, reps: 5, effort: nil)
        #expect(log.active?.next?.target == SetTarget(load: 140, reps: 4))
        log.skipRest()
        #expect(try recordNext(&log).actual == SetTarget(load: 140, reps: 4))
        #expect(log.active?.preparedSet == nil)
        #expect(log.active?.next?.target == SetTarget(load: 150, reps: 3))
    }

    @Test func preparedSetClearsOnUndoFinishOrChangeOfExercise() throws {
        let push = PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])
        let pull = PlannedLift(exercise: .pullUp, sets: [SetTarget(load: 0, reps: 5)])
        let squat = PlannedLift(exercise: .backSquat, sets: [SetTarget(load: 95, reps: 5)])
        var log = try workout([push, pull, squat])
        try recordNext(&log)
        let slot = try #require(log.active?.next)
        try log.prepareNext(slot, load: 0, reps: 8)
        let prepared = log
        try log.moveActiveLift(from: 2, to: 1)
        #expect(log.active?.preparedSet == nil)
        #expect(log.active?.next?.target == squat.sets[0])
        try log.moveActiveLift(from: 1, to: 2)
        #expect(log.active?.next == slot)
        log = prepared
        try log.removeActiveLift(at: 1)
        #expect(log.active?.preparedSet == nil)
        log = prepared
        try log.undo()
        #expect(log.active?.preparedSet == nil)
        #expect(log.active?.next?.target == push.sets[0])
        log = prepared
        try log.end(at: start.addingTimeInterval(60))
        #expect(log.history.first?.preparedSet == nil)
        #expect(log.history.first?.completed.count == 1)
        #expect(log.isValid)
    }

    @Test func preparedSetsEnforceGymRepsAndSlotOnSaveAndImport() throws {
        var log = try workout([PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 45, reps: 6, isWarmup: true), SetTarget(load: 95, reps: 5)
        ])])
        let next = try #require(log.active?.next)
        #expect(throws: TrainingError.invalidLoad) { try log.prepareNext(next, load: 47, reps: 6) }
        #expect(throws: TrainingError.invalidReps) { try log.prepareNext(next, load: 50, reps: 0) }
        try log.prepareNext(next, load: 50, reps: 5)
        let warmup = try #require(log.active?.next)
        #expect(warmup.target == SetTarget(load: 50, reps: 5, isWarmup: true))
        let data = try JSONEncoder().encode(log)
        var object = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        var active = try #require(object["active"] as? [String: Any])
        let pending = try #require(active["preparedSet"] as? [String: Any])
        for (key, value) in [("set", 1), ("load", 47), ("reps", 1000)] {
            var invalid = pending
            invalid[key] = value
            active["preparedSet"] = invalid
            object["active"] = active
            let changed = try JSONSerialization.data(withJSONObject: object)
            #expect(throws: TrainingError.incompatibleFile) { try LocalLog.decode(changed) }
        }
        try log.prepareNext(warmup, load: 45, reps: 6)
        #expect(log.active?.next == next)
        #expect(log.active?.preparedSet == nil)
    }

    @Test func correctionKeepsAdjustedRestAndRecomputesNextRampAcrossRelaunch() throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = LocalLog(url: directory.appending(path: "training.json"))
        var log = try workout([PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 165, reps: 5), SetTarget(load: 175, reps: 4), SetTarget(load: 185, reps: 3)
        ])])
        let original = try recordNext(&log)
        let session = try #require(log.active)
        let oldNext = try #require(session.next)
        // A Lock Screen extension may arrive while the editor is open.
        log.adjustRest(by: 15, at: start.addingTimeInterval(30))
        let rest = try #require(RestActivitySnapshot.make(from: log.active, at: start))
        try file.commit(&log) {
            try $0.correctLastSet(workout: session.id, expected: original, load: 155, reps: 4, effort: 0)
        }
        let restored = try file.load()
        #expect(restored == log)
        let corrected = try #require(restored.active)
        #expect(corrected.plan == session.plan)
        #expect(corrected.completed == [LoggedSet(
            id: original.id, exercise: .benchPress, actual: SetTarget(load: 155, reps: 4),
            repsInReserve: 0, loggedAt: original.loggedAt
        )])
        #expect(corrected.restStartedAt == session.restStartedAt)
        #expect(corrected.restUntil == start.addingTimeInterval(165))
        #expect(RestActivitySnapshot.make(from: corrected, at: start) == rest)
        #expect(corrected.next?.target == SetTarget(load: 165, reps: 3))
        #expect(corrected.changePerSide(to: 165) == 5)
        #expect(throws: TrainingError.staleSet) { try log.record(oldNext, load: 175, reps: 4) }
        try log.undo()
        #expect(log.active?.completed.isEmpty == true)
        #expect(log.active?.next?.target == SetTarget(load: 165, reps: 5))
    }

    @Test func warmupsKeepTheirTypeAndCorrectionsFollowTheRightSupersetPartner() throws {
        let pair = UUID()
        let press = PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 135, reps: 5), SetTarget(load: 135, reps: 5)
        ], supersetID: pair)
        let pull = PlannedLift(exercise: .pullUp, sets: [
            SetTarget(load: 0, reps: 8), SetTarget(load: 0, reps: 8)
        ], supersetID: pair)
        var log = try workout([press, pull])
        let id = try #require(log.active?.id)
        let warmup = try recordNext(&log)
        try log.correctLastSet(workout: id, expected: warmup, load: 55, reps: 8, effort: nil)
        #expect(log.active?.completed.last?.actual == SetTarget(load: 55, reps: 8, isWarmup: true))
        #expect(log.active?.workingSets.isEmpty == true)
        #expect(log.active?.restUntil == start.addingTimeInterval(30))
        #expect(log.active?.next?.target == press.sets[1])
        let a1 = try recordNext(&log)
        log.skipRest()
        try log.correctLastSet(workout: id, expected: a1, load: 140, reps: 6, effort: 4)
        #expect(log.active?.restUntil == nil)
        #expect(log.active?.next?.target == pull.sets[0])
        let b1 = try recordNext(&log)
        try log.correctLastSet(workout: id, expected: b1, load: 2.5, reps: 7, effort: 1)
        #expect(log.active?.next?.target == SetTarget(load: 140, reps: 6))
        try recordNext(&log)
        #expect(log.active?.next?.target == SetTarget(load: 2.5, reps: 7))
        let final = try recordNext(&log)
        try log.correctLastSet(workout: id, expected: final, load: 0, reps: 6, effort: nil)
        #expect(log.active?.next == nil && log.active?.restUntil == nil)
        #expect(log.active?.workingSets.count == 4)
        try log.end(at: start.addingTimeInterval(600))
        var finished = try #require(log.history.first)
        let last = try #require(finished.completed.last)
        #expect(last.actual == SetTarget(load: 0, reps: 6))
        #expect(throws: TrainingError.staleSet) {
            try log.correctLastSet(workout: id, expected: last, load: 0, reps: 8, effort: 2)
        }
        #expect(throws: TrainingError.staleSet) {
            try finished.correctLastSet(workout: id, expected: last, load: 0, reps: 8, effort: 2)
        }
        #expect(finished == log.history.first)
    }

    @Test func invalidOrStaleCorrectionLeavesTheWorkoutUntouched() throws {
        var gym = Gym.starters[0]
        gym.barPlates = [10]
        gym.barPlatePairs = [10: 1]
        let sets = Array(repeating: SetTarget(load: 65, reps: 5), count: 2)
        var log = try workout([PlannedLift(exercise: .benchPress, sets: sets)], gym: gym)
        let id = try #require(log.active?.id)
        let original = try recordNext(&log)
        let before = log
        #expect(throws: TrainingError.staleSet) {
            try log.correctLastSet(workout: UUID(), expected: original, load: 65, reps: 5, effort: 2)
        }
        #expect(throws: TrainingError.invalidLoad) {
            try log.correctLastSet(workout: id, expected: original, load: 85, reps: 5, effort: nil)
        }
        #expect(throws: TrainingError.invalidReps) {
            try log.correctLastSet(workout: id, expected: original, load: 65, reps: 0, effort: nil)
        }
        #expect(throws: TrainingError.invalidEffort) {
            try log.correctLastSet(workout: id, expected: original, load: 65, reps: 5, effort: 5)
        }
        #expect(log == before)
        try log.correctLastSet(workout: id, expected: original, load: 65, reps: 5, effort: 2)
        let corrected = try #require(log.active?.completed.last)
        #expect(throws: TrainingError.staleSet) {
            try log.correctLastSet(workout: id, expected: original, load: 45, reps: 3, effort: nil)
        }
        try log.correctLastSet(workout: id, expected: corrected, load: 65, reps: 5, effort: nil)
        #expect(log == before)
        try recordNext(&log)
        let advanced = log
        #expect(throws: TrainingError.staleSet) {
            try log.correctLastSet(workout: id, expected: original, load: 45, reps: 3, effort: nil)
        }
        #expect(log == advanced)
    }

    @Test func legacySetWithoutIDKeepsItsRestToken() throws {
        var log = try workout([PlannedLift(exercise: .pushUp, sets: [
            SetTarget(load: 0, reps: 10), SetTarget(load: 0, reps: 10)
        ])])
        try recordNext(&log)
        let data = try JSONEncoder().encode(log)
        var object = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        var session = try #require(object["active"] as? [String: Any])
        var completed = try #require(session["completed"] as? [[String: Any]])
        completed[0]["id"] = nil
        session["completed"] = completed
        object["active"] = session
        var legacy = try LocalLog.decode(JSONSerialization.data(withJSONObject: object))
        let active = try #require(legacy.active)
        let expected = try #require(active.completed.last)
        try legacy.correctLastSet(workout: active.id, expected: expected, load: 0, reps: 9, effort: 1)
        #expect(legacy.active?.completed.last?.id == nil)
        #expect(legacy.active?.currentRestToken == "count-1")
        #expect(legacy.active?.next?.target.reps == 9)
        #expect(try LocalLog.decode(JSONEncoder().encode(legacy)) == legacy)
    }
}
