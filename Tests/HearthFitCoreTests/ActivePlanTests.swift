import Foundation
import Testing
@testable import HearthFitCore

@MainActor @Test func reorderUpcomingLiftsProtectsStartedAndClearsBrokenSupersets() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-reorder.json")), now: { now })
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    #expect(store.choose(bw))
    store.start()

    let initial = try #require(store.log.active?.plan.lifts.map(\.exercise))
    #expect(initial.count >= 4)

    // Log 1 set of lift 0 so index 0 is started and locked.
    let firstPos = try #require(store.log.active?.next)
    let startedAt = try #require(store.log.active?.startedAt)
    #expect(store.save { try $0.record(firstPos, load: 0, reps: 10, effort: 2, at: startedAt) })
    #expect(store.log.active?.firstUnstartedLiftIndex == 1)

    // Refuses to move a started lift or move an upcoming lift before firstUnstartedLiftIndex.
    #expect(!store.moveActiveLift(from: 0, to: 1))
    #expect(!store.moveActiveLift(from: 2, to: 0))

    // Pair lifts 1 and 2 into a superset, then move lift 3 between them -> superset cleared!
    #expect(store.toggleActiveSuperset(at: 1))
    #expect(store.log.active?.plan.supersetPartner(of: 1) == 2)
    #expect(store.moveActiveLift(from: 3, to: 2))
    let afterInsert = try #require(store.log.active?.plan)
    #expect(afterInsert.hasValidSupersets)
    #expect(afterInsert.lifts.allSatisfy { $0.supersetID == nil })
    #expect(afterInsert.lifts[2].exercise == initial[3])
}

@MainActor @Test func addActiveLiftValidatesWeightsExclusionsEquipmentDuplicatesAndLightDay() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-add.json")), now: { now })
    var gym = Gym(name: "Full", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)
    #expect(store.choose(gym))
    store.switchTo(.light)
    store.useWeights(Dictionary(uniqueKeysWithValues: store.exercises.compactMap { ex in
        gym.range(for: ex).map { (ex, $0.minimum) }
    }))
    #expect(store.save { $0.preferences[.calfRaise] = .excluded })
    store.start()

    let existing = try #require(store.log.active?.plan.lifts.map(\.exercise))
    let eligible = store.eligibleActiveAdditions
    #expect(!eligible.contains(.calfRaise))
    #expect(!eligible.contains(.benchPress)) // heavy lift forbidden on light day
    #expect(!eligible.contains(.cableCurl))  // missing cable equipment
    #expect(existing.allSatisfy { !eligible.contains($0) })

    // Duplicate refused.
    #expect(!store.addActiveLift(existing[0], topLoad: 45))
    // Excluded refused.
    #expect(!store.addActiveLift(.calfRaise))
    // Unsupported cable lift refused.
    #expect(!store.addActiveLift(.cableCurl, topLoad: 20))
    // Heavy lift on light day refused.
    #expect(!store.addActiveLift(.benchPress, topLoad: 135))

    // Weighted lift with nil topLoad refused (must confirm load explicitly).
    let weightedCandidate = try #require(eligible.first { gym.range(for: $0) != nil })
    #expect(!store.addActiveLift(weightedCandidate, topLoad: nil))
    let confirmed = try #require(gym.range(for: weightedCandidate)?.minimum)
    #expect(store.addActiveLift(weightedCandidate, topLoad: confirmed))
    #expect(store.log.active?.plan.lifts.last?.exercise == weightedCandidate)

    // Eligible bodyweight lift with nil topLoad adds at 0 load.
    let bwCandidate = try #require(eligible.first { gym.range(for: $0) == nil && !$0.allowsAddedWeight || gym.range(for: $0) == nil })
    #expect(store.addActiveLift(bwCandidate))
    let addedBW = try #require(store.log.active?.plan.lifts.last)
    #expect(addedBW.exercise == bwCandidate)
    #expect(addedBW.sets.allSatisfy { $0.load == 0 })
}

@MainActor @Test func removeActiveLiftProtectsStartedSupersetPartnerAndLastLift() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-remove.json")), now: { now })
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    #expect(store.choose(bw))
    store.start()

    // Pair lifts 0 & 1, start lift 0 -> both index 0 and partner index 1 are locked!
    #expect(store.toggleActiveSuperset(at: 0))
    let pos0 = try #require(store.log.active?.next)
    let startedAt = try #require(store.log.active?.startedAt)
    #expect(store.save { try $0.record(pos0, load: 0, reps: 10, effort: 2, at: startedAt) })
    #expect(store.log.active?.firstUnstartedLiftIndex == 2)
    #expect(!store.removeActiveLift(at: 0))
    #expect(!store.removeActiveLift(at: 1))

    // Remove all remaining unstarted lifts until count == 2 (Wait: 0 & 1 remain locked).
    while (store.log.active?.plan.lifts.count ?? 0) > 2 {
        #expect(store.removeActiveLift(at: 2))
    }
    #expect(store.log.active?.plan.lifts.count == 2)

    // Separate single-lift session cannot remove its last remaining lift.
    var singleLog = TrainingLog()
    try singleLog.saveGym(bw)
    let onePlan = WorkoutPlan(
        gym: bw, split: .push, minutes: 20,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])],
        isReplay: true
    )
    try singleLog.begin(onePlan, at: now)
    #expect(throws: TrainingError.staleSet) {
        try singleLog.removeActiveLift(at: 0)
    }
}

@Test func supersetInterleavingWarmupsRoundLabelsUndoAndJSONRoundTrip() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    var gym = Gym(name: "Bar + DB", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)

    let pairID = UUID()
    let liftA = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 135, reps: 5),
            SetTarget(load: 135, reps: 5),
            SetTarget(load: 135, reps: 5),
        ],
        supersetID: pairID
    )
    let liftB = PlannedLift(
        exercise: .dumbbellRow,
        sets: [
            SetTarget(load: 40, reps: 10),
            SetTarget(load: 40, reps: 10),
            SetTarget(load: 40, reps: 10),
        ],
        supersetID: pairID
    )
    let plan = WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: [liftA, liftB], isReplay: true)
    #expect(plan.hasValidSupersets)

    // Warm-up comes first, then interleaved work: A1 -> B1 -> A2 -> B2 -> A3 -> B3.
    let slots = plan.orderedSetSlots()
    #expect(slots.map(\.lift) == [0, 0, 1, 0, 1, 0, 1])
    #expect(slots.map(\.set) == [0, 1, 0, 2, 1, 3, 2])

    var log = TrainingLog()
    try log.saveGym(gym)
    try log.begin(plan, at: now)

    // Warm-up has no superset round label.
    let wu = try #require(log.active?.next)
    #expect(plan.supersetRoundLabel(at: wu) == nil)
    try log.record(wu, load: 45, reps: 10, effort: nil, at: now.addingTimeInterval(30))

    // A1: Round 1 of 3.
    let a1 = try #require(log.active?.next)
    #expect(a1.lift == 0 && a1.set == 1)
    #expect(plan.supersetRoundLabel(at: a1) == "Superset · Round 1 of 3")
    try log.record(a1, load: 135, reps: 5, effort: 2, at: now.addingTimeInterval(90))

    // B1: Round 1 of 3.
    let b1 = try #require(log.active?.next)
    #expect(b1.lift == 1 && b1.set == 0)
    #expect(plan.supersetRoundLabel(at: b1) == "Superset · Round 1 of 3")
    try log.record(b1, load: 40, reps: 10, effort: 2, at: now.addingTimeInterval(150))

    // A2: Round 2 of 3.
    let a2 = try #require(log.active?.next)
    #expect(a2.lift == 0 && a2.set == 2)
    #expect(plan.supersetRoundLabel(at: a2) == "Superset · Round 2 of 3")

    // Undo steps cleanly backwards from A2 -> B1 -> A1!
    try log.undo()
    #expect(log.active?.next == b1)
    try log.undo()
    #expect(log.active?.next == a1)

    // Re-log A1 & B1, persist via LocalLog, and round-trip via LogImportPreview.inspect.
    try log.record(a1, load: 135, reps: 5, effort: 2, at: now.addingTimeInterval(180))
    try log.record(b1, load: 40, reps: 10, effort: 2, at: now.addingTimeInterval(240))

    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let file = LocalLog(url: dir.appending(path: "m6-roundtrip.json"))
    try file.save(log)
    let reloaded = try file.load()
    #expect(reloaded.active?.plan.lifts.map(\.supersetID) == [pairID, pairID])
    #expect(reloaded.active?.completed.count == 3)
    #expect(reloaded.active?.next == a2)

    let encoded = try JSONEncoder().encode(log)
    let preview = try LogImportPreview.inspect(encoded, now: now.addingTimeInterval(600))
    #expect(preview.log.active?.plan.lifts.map(\.supersetID) == [pairID, pairID])
    #expect(preview.log.active?.completed.count == 3)
}

@Test func malformedSupersetPayloadsRejectedAndLegacyV1WithoutSupersetIDDecodesCleanly() throws {
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    let now = Date(timeIntervalSince1970: 1_765_000_000)

    func encodeWithSupersetIDs(_ lifts: [PlannedLift], _ ids: [String?]) throws -> Data {
        var log = TrainingLog()
        try log.saveGym(bw)
        let plan = WorkoutPlan(gym: bw, split: .full, minutes: 30, lifts: lifts, isReplay: true)
        try log.begin(plan, at: now)
        let baseData = try JSONEncoder().encode(log)
        var obj = try #require(try JSONSerialization.jsonObject(with: baseData) as? [String: Any])
        var active = try #require(obj["active"] as? [String: Any])
        var planObj = try #require(active["plan"] as? [String: Any])
        var liftObjs = try #require(planObj["lifts"] as? [[String: Any]])
        for (idx, value) in ids.enumerated() {
            if let value {
                liftObjs[idx]["supersetID"] = value
            } else {
                liftObjs[idx].removeValue(forKey: "supersetID")
            }
        }
        planObj["lifts"] = liftObjs
        active["plan"] = planObj
        obj["active"] = active
        return try JSONSerialization.data(withJSONObject: obj)
    }

    let id = UUID().uuidString
    let push = PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])
    let squat = PlannedLift(exercise: .squat, sets: [SetTarget(load: 0, reps: 10)])
    let lunge = PlannedLift(exercise: .lunge, sets: [SetTarget(load: 0, reps: 10)])

    // Single orphan supersetID rejected.
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try encodeWithSupersetIDs([push, squat], [id, nil]), now: now)
    }

    // Non-adjacent supersetID rejected.
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try encodeWithSupersetIDs([push, squat, lunge], [id, nil, id]), now: now)
    }

    // Triple supersetID rejected.
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try encodeWithSupersetIDs([push, squat, lunge], [id, id, id]), now: now)
    }

    // Legacy v1 JSON without supersetID field decodes cleanly with supersetID == nil.
    let legacyData = try encodeWithSupersetIDs([push, squat], [nil, nil])
    let decoded = try LocalLog.decode(legacyData)
    #expect(decoded.active?.plan.lifts.allSatisfy { $0.supersetID == nil } == true)
    #expect(decoded.active?.plan.hasValidSupersets == true)
}

@Test func milestoneSixV2RegressionH1StalePositionAfterReorder() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    var log = TrainingLog()
    try log.saveGym(bw)
    let plan = WorkoutPlan(
        gym: bw,
        split: .full,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)]),
            PlannedLift(exercise: .squat, sets: [SetTarget(load: 0, reps: 12)]),
        ],
        isReplay: true
    )
    try log.begin(plan, at: now)
    let stalePos = try #require(log.active?.next)
    #expect(stalePos.exercise == .pushUp)
    #expect(stalePos.target == SetTarget(load: 0, reps: 10))

    try log.moveActiveLift(from: 1, to: 0)
    let updatedPos = try #require(log.active?.next)
    #expect(updatedPos != stalePos)
    #expect(updatedPos.exercise == .squat)

    #expect(throws: TrainingError.staleSet) {
        try log.record(stalePos, load: 0, reps: 10, effort: 2, at: now.addingTimeInterval(30))
    }
}

@Test func milestoneSixV2RegressionH2ChangePerSideInMixedEquipmentSuperset() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    var gym = Gym(name: "Bar + BW", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    let pairID = UUID()
    let bench = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 135, reps: 5),
            SetTarget(load: 135, reps: 5),
        ],
        supersetID: pairID
    )
    let pushUp = PlannedLift(
        exercise: .pushUp,
        sets: [
            SetTarget(load: 0, reps: 10),
            SetTarget(load: 0, reps: 10),
        ],
        supersetID: pairID
    )
    var session = try TrainingSession(
        plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [bench, pushUp], isReplay: true),
        startedAt: now
    )

    // Before first bench set: relative to empty bar (45 lb) -> +45 per side to reach 135.
    #expect(session.changePerSide(to: 135) == 45)
    // Log bench set 1 at an edited actual load of 145 lb.
    try session.record(try #require(session.next), load: 145, reps: 5, effort: 2, at: now.addingTimeInterval(30))
    // On push-up set 1: bodyweight lift has nil changePerSide.
    #expect(session.changePerSide(to: 0) == nil)
    try session.record(try #require(session.next), load: 0, reps: 10, effort: 2, at: now.addingTimeInterval(60))

    // Back on bench set 2: compared against bench's own last actual (145), NOT push-up's 0!
    #expect(session.changePerSide(to: 145) == 0)
    #expect(session.changePerSide(to: 135) == -5)

    // Undo push-up, then undo bench -> reverts to comparing against empty bar (45).
    try session.undo()
    try session.undo()
    #expect(session.changePerSide(to: 135) == 45)
}

@MainActor @Test func milestoneSixV2RegressionM1ReplayPreservesCrossSplitAddedLift() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-m1.json")))
    var gym = Gym(name: "Full", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    #expect(store.choose(gym))
    store.switchTo(.push)
    store.useWeights(Dictionary(uniqueKeysWithValues: store.exercises.compactMap { ex in
        gym.range(for: ex).map { (ex, $0.minimum) }
    }))
    store.start()

    // Add Back Squat mid-session during a Push workout, log it, and finish.
    #expect(store.addActiveLift(.backSquat, topLoad: 135))
    let startedAt = try #require(store.log.active?.startedAt)
    while let pos = store.log.active?.next {
        let t = pos.target
        #expect(store.save { try $0.record(pos, load: t.load, reps: t.reps, effort: 2, at: startedAt) })
    }
    store.end()

    let saved = try #require(store.log.history.first)
    let replayData = SessionReplay(session: saved, gym: gym, preferences: [:])
    #expect(replayData.exercises.contains(.backSquat))

    #expect(store.replay(saved))
    #expect(store.exercises.contains(.backSquat))
    store.start()
    #expect(store.log.active?.plan.lifts.contains(where: { $0.exercise == .backSquat }) == true)
    store.end()

    // Excluding Back Squat still filters it out of replay.
    #expect(store.save { $0.preferences[.backSquat] = .excluded })
    let filtered = SessionReplay(session: saved, gym: gym, preferences: store.log.preferences)
    #expect(!filtered.exercises.contains(.backSquat))
}

@MainActor @Test func milestoneSixV2RegressionM2RoutineAndReplaySupersetPreservation() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-m2.json")))
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    #expect(store.choose(bw))
    store.start()

    // Pair lifts 0 & 1 into a superset, log all sets, and save session.
    #expect(store.toggleActiveSuperset(at: 0))
    let startedAt = try #require(store.log.active?.startedAt)
    let firstPair = store.log.active?.plan.lifts[0].supersetID
    #expect(firstPair != nil && store.log.active?.plan.lifts[1].supersetID == firstPair)

    while let pos = store.log.active?.next {
        #expect(store.save { try $0.record(pos, load: 0, reps: pos.target.reps, effort: 2, at: startedAt) })
    }
    store.end()

    let saved = try #require(store.log.history.first)
    // Save as routine directly from completed session.
    let routine = SavedRoutine.from(name: "Paired BW", session: saved)
    #expect(routine.isValid)
    #expect(routine.lifts[0].supersetID != nil)
    #expect(routine.lifts[0].supersetID == routine.lifts[1].supersetID)

    // Reload routine in .exact and .adapt modes -> supersetID preserved and starts cleanly.
    for mode in [RoutineReloadMode.exact, .adapt] {
        let adaptation = try #require(store.adaptRoutine(routine, mode: mode))
        #expect(adaptation.lifts[0].original.supersetID != nil)
        #expect(adaptation.lifts[0].original.supersetID == adaptation.lifts[1].original.supersetID)
        #expect(store.applyRoutine(adaptation))
        store.start()
        let started = try #require(store.log.active?.plan)
        #expect(started.hasValidSupersets)
        #expect(started.lifts[0].supersetID != nil)
        #expect(started.lifts[0].supersetID == started.lifts[1].supersetID)
        store.end()
    }

    // SessionReplay preserves valid adjacent pair...
    #expect(store.replay(saved))
    store.start()
    let replayedPlan = try #require(store.log.active?.plan)
    #expect(replayedPlan.hasValidSupersets)
    #expect(replayedPlan.lifts[0].supersetID != nil)
    #expect(replayedPlan.lifts[0].supersetID == replayedPlan.lifts[1].supersetID)
    store.end()

    // ...and clears broken pair when one partner is excluded.
    let partnerEx = saved.plan.lifts[1].exercise
    let brokenReplay = SessionReplay(session: saved, gym: bw, preferences: [partnerEx: .excluded])
    #expect(brokenReplay.supersetIDs.isEmpty)
}

@MainActor @Test func milestoneSixV2RegressionM3AddActiveLiftPreservesRealError() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-m3.json")))
    var gym = Gym(name: "Full", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    #expect(store.choose(gym))
    store.switchTo(.light)
    store.useWeights(Dictionary(uniqueKeysWithValues: store.exercises.compactMap { ex in
        gym.range(for: ex).map { (ex, $0.minimum) }
    }))
    store.start()

    // Heavy lift on a light day should report TrainingError.unsupported, NOT invalidLoad!
    #expect(!store.addActiveLift(.benchPress, topLoad: 135))
    #expect(store.message == TrainingError.unsupported.errorDescription)

    // Unsupported equipment should also report TrainingError.unsupported!
    #expect(!store.addActiveLift(.cableCurl, topLoad: 20))
    #expect(store.message == TrainingError.unsupported.errorDescription)
}

@MainActor @Test func milestoneSixV2RegressionL1RemovingLastUpcomingClearsRestUntil() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-l1.json")))
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    #expect(store.choose(bw))
    store.start()

    // Remove down to 2 lifts, then finish lift 0 so lift 1 is upcoming and restUntil is non-nil.
    while (store.log.active?.plan.lifts.count ?? 0) > 2 {
        #expect(store.removeActiveLift(at: 2))
    }
    let startedAt = try #require(store.log.active?.startedAt)
    while let pos = store.log.active?.next, pos.lift == 0 {
        #expect(store.save { try $0.record(pos, load: 0, reps: pos.target.reps, effort: 2, at: startedAt) })
    }
    #expect(store.log.active?.restUntil != nil)
    #expect(store.log.active?.next?.lift == 1)

    #expect(store.removeActiveLift(at: 1))
    #expect(store.log.active?.next == nil)
    #expect(store.log.active?.restUntil == nil)
}

@Test func milestoneSixV2RegressionL2L3UnequalRoundsToggleLockAndNonPrefixWarmups() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    var gym = Gym(name: "Bar + DB", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)

    let pairID = UUID()
    // Unequal working counts (3 vs 2) and BOTH partners have warm-ups.
    let liftA = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 135, reps: 5),
            SetTarget(load: 135, reps: 5),
            SetTarget(load: 135, reps: 5),
        ],
        supersetID: pairID
    )
    let liftB = PlannedLift(
        exercise: .dumbbellRow,
        sets: [
            SetTarget(load: 15, reps: 10, isWarmup: true),
            SetTarget(load: 40, reps: 10),
            SetTarget(load: 40, reps: 10),
        ],
        supersetID: pairID
    )
    let plan = WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: [liftA, liftB], isReplay: true)
    #expect(plan.hasValidSupersets)

    // Warm-ups for A then B, then A1, B1, A2, B2, A3.
    let slots = plan.orderedSetSlots()
    #expect(slots.map(\.lift) == [0, 1, 0, 1, 0, 1, 0])
    #expect(slots.map(\.set) == [0, 0, 1, 1, 2, 2, 3])

    var log = TrainingLog()
    try log.saveGym(gym)
    try log.begin(plan, at: now)
    let firstWarmup = try #require(log.active?.next)
    #expect(plan.supersetRoundLabel(at: firstWarmup) == nil)
    try log.record(firstWarmup, load: 45, reps: 10, effort: nil, at: now.addingTimeInterval(30))

    // Attempting to unpair after partner A starts must throw staleSet.
    #expect(throws: TrainingError.staleSet) {
        try log.toggleActiveSuperset(at: 0)
    }

    // L3: Non-prefix warm-ups [working, warmup] on a paired lift fail hasValidSupersets,
    // TrainingSession.isValid, SavedRoutine.isValid, and LogImportPreview.inspect.
    let badLiftA = PlannedLift(
        exercise: .pushUp,
        sets: [
            SetTarget(load: 0, reps: 10, isWarmup: false),
            SetTarget(load: 0, reps: 10, isWarmup: true),
        ],
        supersetID: pairID
    )
    let goodLiftB = PlannedLift(
        exercise: .squat,
        sets: [SetTarget(load: 0, reps: 10)],
        supersetID: pairID
    )
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    let badPlan = WorkoutPlan(gym: bw, split: .full, minutes: 30, lifts: [badLiftA, goodLiftB], isReplay: true)
    #expect(!badPlan.hasValidSupersets)

    let badRoutine = SavedRoutine(
        name: "Bad Warmup Order",
        split: .full,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(
                exercise: .pushUp,
                sets: [
                    SetTarget(load: 0, reps: 10, isWarmup: false),
                    SetTarget(load: 0, reps: 10, isWarmup: true),
                ],
                supersetID: pairID
            ),
            SavedRoutineLift(
                exercise: .squat,
                sets: [SetTarget(load: 0, reps: 10)],
                supersetID: pairID
            ),
        ]
    )
    #expect(!badRoutine.isValid)

    // Encode a valid active superset session, mutate lift 0 to [working, warmup], inspect -> rejected.
    var validLog = TrainingLog()
    try validLog.saveGym(bw)
    let validPlan = WorkoutPlan(
        gym: bw, split: .full, minutes: 30,
        lifts: [
            PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10, isWarmup: true), SetTarget(load: 0, reps: 10)], supersetID: pairID),
            PlannedLift(exercise: .squat, sets: [SetTarget(load: 0, reps: 10)], supersetID: pairID),
        ],
        isReplay: true
    )
    try validLog.begin(validPlan, at: now)
    let raw = try JSONEncoder().encode(validLog)
    var obj = try #require(try JSONSerialization.jsonObject(with: raw) as? [String: Any])
    var active = try #require(obj["active"] as? [String: Any])
    var planObj = try #require(active["plan"] as? [String: Any])
    var liftObjs = try #require(planObj["lifts"] as? [[String: Any]])
    liftObjs[0]["sets"] = [
        ["load": 0, "reps": 10, "isWarmup": false],
        ["load": 0, "reps": 10, "isWarmup": true],
    ]
    planObj["lifts"] = liftObjs
    active["plan"] = planObj
    obj["active"] = active
    let badData = try JSONSerialization.data(withJSONObject: obj)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(badData, now: now)
    }
}

@MainActor @Test func milestoneSixV3RegressionM2ReplayGymSwitchRestoresSuperset() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m6-v3-m2.json")))

    var full = Gym(name: "Full", equipment: [.barbell, .rack, .bench], unit: .lb)
    full.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    let bw = Gym(name: "BW", equipment: [], unit: .lb)

    #expect(store.choose(full))

    // Complete a benchPress + pushUp superset at Full gym.
    let pairID = UUID()
    let startedAt = Date.now.addingTimeInterval(-600)
    let supersetPlan = WorkoutPlan(
        gym: full,
        split: .push,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 135, reps: 5)], supersetID: pairID),
            PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)], supersetID: pairID),
        ],
        isReplay: true
    )
    #expect(store.save {
        try $0.begin(supersetPlan, at: startedAt)
        while let pos = $0.active?.next {
            try $0.record(pos, load: pos.target.load, reps: pos.target.reps, effort: 2, at: startedAt.addingTimeInterval(30))
        }
        try $0.end(at: startedAt.addingTimeInterval(300))
    })
    let saved = try #require(store.log.history.first)

    // Switch to Bodyweight gym and replay -> only pushUp kept, superset cleared.
    #expect(store.choose(bw))
    #expect(store.replay(saved))
    #expect(store.exercises == [.pushUp])
    #expect(store.draftSupersets.isEmpty)

    // Switch back to Full gym -> both benchPress and pushUp return with matching non-nil draftSupersets.
    let change = try #require(store.gymChange(to: full))
    try #require(store.applyGymChange(change, adaptation: change.preview(log: store.log)))
    #expect(store.exercises == [.benchPress, .pushUp])
    let benchSS = store.draftSupersets[.benchPress]
    let pushSS = store.draftSupersets[.pushUp]
    #expect(benchSS != nil && benchSS == pushSS)

    // Starting the workout preserves their adjacent supersetIDs.
    store.start()
    let startedPlan = try #require(store.log.active?.plan)
    #expect(startedPlan.hasValidSupersets)
    #expect(startedPlan.lifts.map(\.exercise) == [.benchPress, .pushUp])
    #expect(startedPlan.lifts[0].supersetID != nil)
    #expect(startedPlan.lifts[0].supersetID == startedPlan.lifts[1].supersetID)
}

@MainActor @Test func swapActiveLiftPreservesCompletedSetsRestTimerOrderAndProtectsStartedSupersets() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let file = LocalLog(url: dir.appending(path: "swap-active.json"))
    let bw = Gym(name: "BW", equipment: [], unit: .lb)

    let push = PlannedLift(exercise: .pushUp, sets: Array(repeating: SetTarget(load: 0, reps: 10), count: 3))
    let squat = PlannedLift(exercise: .squat, sets: Array(repeating: SetTarget(load: 0, reps: 12), count: 3))
    let lunge = PlannedLift(exercise: .lunge, sets: Array(repeating: SetTarget(load: 0, reps: 10), count: 3))
    let wallPush = PlannedLift(exercise: .wallPushUp, sets: Array(repeating: SetTarget(load: 0, reps: 15), count: 3))

    var log = TrainingLog()
    try log.saveGym(bw)
    try log.begin(WorkoutPlan(gym: bw, split: .full, minutes: 30, lifts: [push, squat], isReplay: true), at: now)

    // Swapping an unstarted lift replaces it in place.
    var unstarted = try #require(log.active)
    #expect(unstarted.canSwapLift(at: 0))
    #expect(unstarted.canSwapLift(at: 1))
    try unstarted.swapLift(.pushUp, with: wallPush)
    #expect(unstarted.plan.lifts == [wallPush, squat])
    #expect(unstarted.next?.exercise == .wallPushUp)
    #expect(unstarted.next?.target == SetTarget(load: 0, reps: 15))
    #expect(unstarted.isValid)

    // Log 1 set of pushUp (starting rest timer), prepare an edited next set, then swap pushUp -> wallPushUp.
    let firstPos = try #require(log.active?.next)
    try log.record(firstPos, load: 0, reps: 10, effort: 2, at: now.addingTimeInterval(30))
    let secondPos = try #require(log.active?.next)
    try log.prepareNext(secondPos, load: 0, reps: 8)
    let beforeSwap = try #require(log.active)
    #expect(beforeSwap.restUntil != nil)
    #expect(beforeSwap.canSwapLift(at: 0))

    // Swapping an upcoming lift preserves the current lift's preparedSet and rest timer.
    var upcomingSwapped = beforeSwap
    try upcomingSwapped.swapLift(.squat, with: lunge)
    #expect(upcomingSwapped.next == beforeSwap.next)
    #expect(upcomingSwapped.restUntil == beforeSwap.restUntil)
    #expect(upcomingSwapped.plan.lifts.map(\.exercise) == [.pushUp, .lunge])
    #expect(upcomingSwapped.isValid)

    // Swapping the started current lift keeps completed sets on original, preserves rest & order,
    // and starts the new lift with its own prescription (discarding old preparedSet).
    try log.swapActiveLift(.pushUp, with: wallPush)
    let swapped = try #require(log.active)
    #expect(swapped.completed == beforeSwap.completed)
    #expect(swapped.completed.map(\.exercise) == [.pushUp])
    #expect(swapped.restStartedAt == beforeSwap.restStartedAt)
    #expect(swapped.restUntil == beforeSwap.restUntil)
    #expect(swapped.plan.lifts == [
        PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)]),
        wallPush,
        squat,
    ])
    #expect(swapped.next?.exercise == .wallPushUp)
    #expect(swapped.next?.set == 0)
    #expect(swapped.next?.target == SetTarget(load: 0, reps: 15))
    #expect(!swapped.canSwapLift(at: 0))
    #expect(swapped.canSwapLift(at: 1))
    #expect(swapped.canSwapLift(at: 2))
    #expect(swapped.isValid)

    // Persists cleanly via LocalLog and LogImportPreview.
    try file.save(log)
    let reloaded = try file.load()
    #expect(reloaded.active == swapped)
    let inspected = try LogImportPreview.inspect(JSONEncoder().encode(log), now: now.addingTimeInterval(60))
    #expect(inspected.log.active == swapped)

    // Finished original lift cannot be swapped again, and duplicate replacement is rejected.
    #expect(throws: TrainingError.staleSet) {
        try log.swapActiveLift(.pushUp, with: lunge)
    }
    #expect(throws: TrainingError.unsupported) {
        try log.swapActiveLift(.wallPushUp, with: squat)
    }

    // Undo after mid-lift swap steps cleanly back to pushUp's logged set.
    try log.undo()
    #expect(log.active?.completed.isEmpty == true)
    #expect(log.active?.next?.exercise == .pushUp)
    #expect(log.active?.isValid == true)

    // Started superset protects both partners from swapping; unstarted superset allows swap and keeps pair.
    var pairLog = TrainingLog()
    try pairLog.saveGym(bw)
    try pairLog.begin(WorkoutPlan(gym: bw, split: .full, minutes: 30, lifts: [push, squat], isReplay: true), at: now)
    try pairLog.toggleActiveSuperset(at: 0)
    let pairID = try #require(pairLog.active?.plan.lifts[0].supersetID)
    #expect(pairLog.active?.canSwapLift(at: 0) == true)
    #expect(pairLog.active?.canSwapLift(at: 1) == true)
    try pairLog.swapActiveLift(.pushUp, with: wallPush)
    #expect(pairLog.active?.plan.lifts[0].exercise == .wallPushUp)
    #expect(pairLog.active?.plan.lifts[0].supersetID == pairID)
    #expect(pairLog.active?.plan.lifts[1].supersetID == pairID)
    #expect(pairLog.active?.plan.hasValidSupersets == true)

    let pairFirst = try #require(pairLog.active?.next)
    try pairLog.record(pairFirst, load: 0, reps: 15, effort: 2, at: now.addingTimeInterval(30))
    #expect(pairLog.active?.canSwapLift(at: 0) == false)
    #expect(pairLog.active?.canSwapLift(at: 1) == false)
    #expect(throws: TrainingError.staleSet) {
        try pairLog.swapActiveLift(.wallPushUp, with: lunge)
    }
    #expect(throws: TrainingError.staleSet) {
        try pairLog.swapActiveLift(.squat, with: lunge)
    }
}

@MainActor @Test func activeSwapFiltersGymCompatibilityDuplicatesExclusionsLightDayRanksSimilarFirstAndRequiresWeightConfirmation() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "swap-store.json")), now: { now })
    var gym = Gym(name: "Bar + DB", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)
    #expect(store.choose(gym))
    store.switchTo(.push)
    store.useWeights(Dictionary(uniqueKeysWithValues: store.exercises.compactMap { ex in
        gym.range(for: ex).map { (ex, $0.minimum) }
    }))
    #expect(store.save { $0.preferences[.floorPress] = .excluded })
    store.start()

    let existing = try #require(store.log.active?.plan.lifts.map(\.exercise))
    let current = try #require(existing.first)
    #expect(current == .benchPress)

    let alternatives = store.eligibleActiveReplacements(for: .benchPress)
    #expect(!alternatives.isEmpty)
    #expect(!alternatives.contains(.floorPress)) // excluded
    #expect(!alternatives.contains(.cableCurl))  // unsupported equipment
    #expect(existing.allSatisfy { !alternatives.contains($0) }) // nonduplicate

    // Similar movement (same movement pattern) must rank ahead of same-muscle non-press,
    // which must rank ahead of other push muscles, which must rank ahead of other groups.
    let dbBenchIndex = try #require(alternatives.firstIndex(of: .dumbbellBenchPress))
    let chestFlyIndex = try #require(alternatives.firstIndex(of: .chestFly))
    let backSquatIndex = try #require(alternatives.firstIndex(of: .backSquat))
    #expect(dbBenchIndex < chestFlyIndex)
    #expect(chestFlyIndex < backSquatIndex)

    // Weighted replacement requires explicit weight confirmation.
    #expect(!store.swapActiveLift(.benchPress, with: .dumbbellBenchPress, topLoad: nil))
    #expect(store.message == TrainingError.invalidLoad.errorDescription)

    // Excluded and unsupported replacements report unsupported even with nil load.
    #expect(!store.swapActiveLift(.benchPress, with: .floorPress, topLoad: nil))
    #expect(store.message == TrainingError.unsupported.errorDescription)
    #expect(!store.swapActiveLift(.benchPress, with: .cableCurl, topLoad: nil))
    #expect(store.message == TrainingError.unsupported.errorDescription)

    // Confirmed weight swaps cleanly and builds its own prescription.
    #expect(store.swapActiveLift(.benchPress, with: .dumbbellBenchPress, topLoad: 40))
    let swappedLift = try #require(store.log.active?.plan.lifts.first)
    #expect(swappedLift.exercise == .dumbbellBenchPress)
    #expect(swappedLift.sets.contains { !$0.isWarmup && $0.load == 40 })
}

@MainActor @Test func draftSwapRetainsPinRanksSimilarMovementsFirstAndSupportsCrossSplit() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "draft-swap-pin.json")))
    let full = Gym.starters[0]
    #expect(store.choose(full))
    store.switchTo(.push)
    #expect(store.exercises.first == .benchPress)

    // Pin/unpin toggles immediately.
    store.toggleHold(.benchPress)
    #expect(store.held.contains(.benchPress))
    store.toggleHold(.benchPress)
    #expect(!store.held.contains(.benchPress))
    store.toggleHold(.benchPress)
    #expect(store.held.contains(.benchPress))

    // Similar movement ranks ahead of different movement in same muscle.
    let replacements = try #require(store.planner?.replacements(for: .benchPress, in: store.exercises))
    let floorIdx = try #require(replacements.firstIndex(of: .floorPress))
    let flyIdx = try #require(replacements.firstIndex(of: .chestFly))
    #expect(floorIdx < flyIdx)

    // Swapping a pinned draft exercise retains the pin on the replacement, and Undo restores it.
    store.replace(.benchPress, with: .floorPress)
    #expect(store.exercises.first == .floorPress)
    #expect(store.held == [.floorPress])
    store.undoLineupChange()
    #expect(store.exercises.first == .benchPress)
    #expect(store.held == [.benchPress])

    // Adding a cross-split exercise still gets same-group replacements on Today.
    #expect(store.addDraftExercise(.backSquat))
    let squatSwaps = try #require(store.planner?.replacements(for: .backSquat, in: store.exercises))
    #expect(!squatSwaps.isEmpty)
    #expect(squatSwaps.allSatisfy { $0.muscle.group == .legs })
}
