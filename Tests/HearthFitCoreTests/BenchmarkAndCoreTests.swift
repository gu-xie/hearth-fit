import Foundation
import Testing
@testable import HearthFitCore

private func makeFullGym(unit: WeightUnit = .lb) -> Gym {
    var gym = Gym(name: "Full \(unit.rawValue)", equipment: Set(Equipment.allCases), unit: unit)
    if unit == .lb {
        gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 600), for: .barbell)
        gym.setInventory(LoadRange(minimum: 5, increment: 5, maximum: 120), for: .dumbbells)
        gym.setInventory(LoadRange(minimum: 20, increment: 10, maximum: 600), for: .legPressMachine)
        gym.setInventory(LoadRange(minimum: 10, increment: 10, maximum: 300), for: .latPulldownMachine)
        gym.setInventory(LoadRange(minimum: 10, increment: 10, maximum: 300), for: .chestPressMachine)
        gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 200), for: .lowCable)
    } else {
        gym.setInventory(LoadRange(minimum: 20, increment: 2.5, maximum: 300), for: .barbell)
        gym.setInventory(LoadRange(minimum: 2, increment: 2, maximum: 60), for: .dumbbells)
    }
    return gym
}

@Test func heavyLoadableLiftsScaleAboveSquatAndAvoidOldTrialCap() throws {
    let gym = makeFullGym(unit: .lb)
    var log = TrainingLog()
    try log.saveGym(gym)
    log.strengthProfile = StrengthProfile(
        experience: .experienced,
        references: [
            .benchPress: StrengthReference(load: 225, unit: .lb, reps: 5),
            .backSquat: StrengthReference(load: 225, unit: .lb, reps: 5),
            .deadlift: StrengthReference(load: 315, unit: .lb, reps: 5)
        ]
    )

    let legPress = try #require(log.suggestion(for: .legPress, in: gym)?.load)
    #expect(legPress > 225)

    // cableCurl trial weight is 10 lb (old 3 * trial cap was 30 lb); blended estimate should exceed 30 lb cleanly.
    let cableCurl = try #require(log.suggestion(for: .cableCurl, in: gym)?.load)
    #expect(cableCurl > 30)

    // latPulldown trial weight is 20 lb (old 3 * trial cap was 60 lb); blended estimate should exceed 60 lb cleanly.
    let latPulldown = try #require(log.suggestion(for: .latPulldown, in: gym)?.load)
    #expect(latPulldown > 60)

    // machineChestPress trial weight is 20 lb (old 3 * trial cap was 60 lb); estimate should exceed 60 lb cleanly.
    let chestPress = try #require(log.suggestion(for: .machineChestPress, in: gym)?.load)
    #expect(chestPress > 60)
}

@Test func multiBenchmarkBlendingAndSingleBenchmarkFallbacks() throws {
    let gym = makeFullGym(unit: .lb)

    func logWithRefs(_ refs: [Exercise: StrengthReference]) throws -> TrainingLog {
        var log = TrainingLog()
        try log.saveGym(gym)
        log.strengthProfile = StrengthProfile(experience: .regular, references: refs)
        return log
    }

    let benchRef = StrengthReference(load: 185, unit: .lb, reps: 5)
    let deadliftRef = StrengthReference(load: 365, unit: .lb, reps: 5)

    let benchOnly = try logWithRefs([.benchPress: benchRef])
    let deadliftOnly = try logWithRefs([.deadlift: deadliftRef])
    let blended = try logWithRefs([.benchPress: benchRef, .deadlift: deadliftRef])

    for lift in [Exercise.cableCurl, .barbellRow, .latPulldown] {
        let b = try #require(benchOnly.suggestion(for: lift, in: gym)?.load)
        let d = try #require(deadliftOnly.suggestion(for: lift, in: gym)?.load)
        let both = try #require(blended.suggestion(for: lift, in: gym)?.load)
        #expect(both >= min(b, d) && both <= max(b, d))
    }

    // Single-benchmark fallback: bench-only still estimates lower-body & cable lifts.
    for lift in [Exercise.backSquat, .deadlift, .legPress, .cableCurl] {
        let suggestion = try #require(benchOnly.suggestion(for: lift, in: gym))
        #expect(suggestion.basis == .related(.benchPress, benchRef))
        #expect((suggestion.load ?? 0) > 0)
    }
}

@Test func eliteBenchmarksRespectSmallJointBiomechanicalCeilingsInLbAndKg() throws {
    // Imperial ceilings
    let lbGym = makeFullGym(unit: .lb)
    var lbLog = TrainingLog()
    try lbLog.saveGym(lbGym)
    lbLog.strengthProfile = StrengthProfile(
        experience: .experienced,
        references: [
            .benchPress: StrengthReference(load: 365, unit: .lb, reps: 5),
            .backSquat: StrengthReference(load: 495, unit: .lb, reps: 5),
            .deadlift: StrengthReference(load: 585, unit: .lb, reps: 5)
        ]
    )
    #expect((lbLog.suggestion(for: .lateralRaise, in: lbGym)?.load ?? 999) <= 30)
    #expect((lbLog.suggestion(for: .reverseFly, in: lbGym)?.load ?? 999) <= 25)
    #expect((lbLog.suggestion(for: .tricepsKickback, in: lbGym)?.load ?? 999) <= 30)
    #expect((lbLog.suggestion(for: .chestFly, in: lbGym)?.load ?? 999) <= 45)
    #expect((lbLog.suggestion(for: .curl, in: lbGym)?.load ?? 999) <= 55)
    #expect((lbLog.suggestion(for: .hammerCurl, in: lbGym)?.load ?? 999) <= 65)

    // Metric ceilings
    let kgGym = makeFullGym(unit: .kg)
    var kgLog = TrainingLog()
    try kgLog.saveGym(kgGym)
    kgLog.strengthProfile = StrengthProfile(
        experience: .experienced,
        references: [
            .benchPress: StrengthReference(load: 165, unit: .kg, reps: 5),
            .backSquat: StrengthReference(load: 225, unit: .kg, reps: 5),
            .deadlift: StrengthReference(load: 265, unit: .kg, reps: 5)
        ]
    )
    #expect((kgLog.suggestion(for: .lateralRaise, in: kgGym)?.load ?? 999) <= 14)
    #expect((kgLog.suggestion(for: .reverseFly, in: kgGym)?.load ?? 999) <= 12)
    #expect((kgLog.suggestion(for: .tricepsKickback, in: kgGym)?.load ?? 999) <= 14)
    #expect((kgLog.suggestion(for: .chestFly, in: kgGym)?.load ?? 999) <= 20)
    #expect((kgLog.suggestion(for: .curl, in: kgGym)?.load ?? 999) <= 25)
    #expect((kgLog.suggestion(for: .hammerCurl, in: kgGym)?.load ?? 999) <= 30)
}

@Test func under18GuardAndDirectEvidencePrecedenceOverBenchmarkTransfers() throws {
    let gym = makeFullGym(unit: .lb)
    let benchRef = StrengthReference(load: 225, unit: .lb, reps: 5)

    // Under-18 guard returns nil for benchmark transfers.
    var youthLog = TrainingLog()
    try youthLog.saveGym(gym)
    youthLog.strengthProfile = StrengthProfile(age: .under18, references: [.benchPress: benchRef])
    #expect(youthLog.suggestion(for: .legPress, in: gym) == nil)
    #expect(youthLog.suggestion(for: .floorPress, in: gym) == nil)

    // Direct profile reference wins over benchmark transfer.
    let directRef = StrengthReference(load: 80, unit: .lb, reps: 10)
    var refLog = TrainingLog()
    try refLog.saveGym(gym)
    refLog.strengthProfile = StrengthProfile(references: [.benchPress: benchRef, .floorPress: directRef])
    let refSuggestion = try #require(refLog.suggestion(for: .floorPress, in: gym))
    #expect(refSuggestion.basis == .reference(directRef))
    #expect(refSuggestion.load == 80)

    // Direct logged history wins over both direct profile reference and benchmark transfer.
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let lift = PlannedLift(
        exercise: .floorPress,
        sets: Array(repeating: SetTarget(load: 65, reps: 10, isWarmup: false), count: 3)
    )
    let plan = WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift], isReplay: true)
    try refLog.begin(plan, at: now)
    for _ in 0..<3 {
        let pos = try #require(refLog.active?.next)
        try refLog.record(pos, load: 65, reps: 10, effort: 2, at: now)
    }
    try refLog.end(at: now)
    let histSuggestion = try #require(refLog.suggestion(for: .floorPress, in: gym, at: now.addingTimeInterval(3600)))
    #expect(histSuggestion.basis == .history(StrengthReference(load: 65, unit: .lb, reps: 10), now))
    #expect(histSuggestion.load == 65)
}

@Test func coreFinisherWovenAtEndOfEverySplitWithHighRepNoWeightPrescription() throws {
    let gym = makeFullGym(unit: .lb)
    let log = TrainingLog()

    for split in Split.allCases {
        let planner = Planner(gym: gym, split: split, minutes: 30, preferences: [:], recovery: [:])
        let moves = planner.exercises()
        #expect(moves.count >= 3, "Split \(split.rawValue) should have at least 3 lifts in 30 min")
        let last = try #require(moves.last)
        #expect(last.isCore, "Split \(split.rawValue) should end with a core exercise")
        #expect(moves.filter(\.isCore).count == 1, "Split \(split.rawValue) should include exactly 1 core finisher")
    }

    // Check prescriptions across all goals, light day, and double progression for every core finisher.
    let allCore = Exercise.allCases.filter(\.isCore)
    #expect(allCore.count == 14)
    for core in allCore {
        #expect(core.isCore)
        #expect(!core.gear.contains { $0.isWeighted })
        #expect(core.allowsAddedWeight == (core.gear.isEmpty || core.gear == [.pullUpBar] || core.gear == [.dipBar]))
        #expect(!core.offersAddedWeight)
        #expect(log.suggestion(for: core, in: gym) == nil)
        #expect(LoadingSchemeBuilder.repRange(for: core) == 15...25)
        #expect(core.defaultScheme(for: .balanced) == .straight)
        #expect(core.defaultScheme(for: .strength) == .straight)
        #expect(core.defaultScheme(for: .hypertrophy) == .doubleProgression)

        let manualRamp = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .rampPyramid, light: false, history: [], goal: .balanced
        )
        #expect(manualRamp.map(\.reps) == [22, 18, 15])
        #expect(LoadingSchemeBuilder.heaviestSetTargetReps(for: core, scheme: .rampPyramid, goal: .balanced, light: false) == 15)

        let manualBackOff = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .topSetBackOff, light: false, history: [], goal: .strength
        )
        #expect(manualBackOff.map(\.reps) == [15, 20, 20])
        #expect(LoadingSchemeBuilder.heaviestSetTargetReps(for: core, scheme: .topSetBackOff, goal: .strength, light: false) == 15)

        let balanced = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .straight, light: false, history: [], goal: .balanced
        )
        #expect(balanced.map(\.load) == [0, 0, 0])
        #expect(balanced.map(\.reps) == [20, 20, 20])

        let hyper = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .straight, light: false, history: [], goal: .hypertrophy
        )
        #expect(hyper.map(\.reps) == [20, 20, 20])

        let strength = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .straight, light: false, history: [], goal: .strength
        )
        #expect(strength.map(\.reps) == [15, 15, 15])

        let light = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .straight, light: true, history: [], goal: .balanced
        )
        #expect(light.map(\.load) == [0, 0])
        #expect(light.map(\.reps) == [12, 12])

        let dp = LoadingSchemeBuilder.workingSets(
            for: core, topLoad: 0, in: nil, scheme: .doubleProgression, light: false, history: [], goal: .hypertrophy
        )
        #expect(dp.map(\.reps) == [15, 15, 15])
    }
}

@Test func coreRotationExclusionReplacementsAndSearchWorkCleanly() throws {
    let gym = makeFullGym(unit: .lb)
    let allCore = Exercise.allCases.filter(\.isCore)
    #expect(allCore.count == 14)

    // recentCounts rotates across all 14 core movements.
    var recent: [Exercise: Int] = [:]
    var picked: Set<Exercise> = []
    for _ in 0..<allCore.count {
        let planner = Planner(
            gym: gym, split: .push, minutes: 30,
            preferences: [:], recovery: [:], recentCounts: recent
        )
        let last = try #require(planner.exercises().last)
        #expect(last.isCore)
        picked.insert(last)
        recent[last, default: 0] += 1
    }
    #expect(picked == Set(allCore))

    // Excluding all core exercises omits core cleanly without error.
    let noCorePrefs = Dictionary(uniqueKeysWithValues: allCore.map { ($0, Preference.excluded) })
    let noCorePlanner = Planner(gym: gym, split: .push, minutes: 30, preferences: noCorePrefs, recovery: [:])
    let noCoreMoves = noCorePlanner.exercises()
    #expect(!noCoreMoves.isEmpty && noCoreMoves.allSatisfy { !$0.isCore })

    // replacements(for:in:) swaps core with other core exercises.
    let normalPlanner = Planner(gym: gym, split: .legs, minutes: 30, preferences: [:], recovery: [:])
    let draft = normalPlanner.exercises()
    let coreLift = try #require(draft.last)
    #expect(coreLift.isCore)
    let swaps = normalPlanner.replacements(for: coreLift, in: draft)
    #expect(swaps.count == allCore.count - 1 && swaps.allSatisfy { $0.isCore && $0 != coreLift })

    // Library search matches "core" and "abs" for all core exercises.
    for core in allCore {
        #expect(core.matchesLibrarySearch("core"))
        #expect(core.matchesLibrarySearch("abs"))
    }
    #expect(!Exercise.benchPress.matchesLibrarySearch("core"))
}

@Test func routineAdapterKeepsCoreSubstitutionsAndAlternativesIsolatedFromNonCoreLifts() throws {
    let bw = Gym(name: "Bodyweight", equipment: [], unit: .lb)
    let log = TrainingLog()

    // Saved routine using pull-up bar core, resistance band core, and a non-core weighted press.
    let routine = SavedRoutine(
        name: "Equipment Core Mix",
        split: .full,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(exercise: .benchPress, sets: Array(repeating: SetTarget(load: 135, reps: 5), count: 3)),
            SavedRoutineLift(exercise: .hangingKneeRaise, sets: Array(repeating: SetTarget(load: 0, reps: 20), count: 3)),
            SavedRoutineLift(exercise: .bandPallofPress, sets: Array(repeating: SetTarget(load: 0, reps: 20), count: 3))
        ]
    )
    #expect(routine.isValid)

    let adapted = RoutineAdapter.adapt(routine, to: bw, log: log, mode: .adapt)
    #expect(adapted.lifts.count == 3)

    // Non-core press swaps to a non-core push lift, and its alternatives stay strictly non-core.
    let pressSwap = try #require(adapted.lifts[0].exercise)
    #expect(!pressSwap.isCore && pressSwap.muscle.group == .push)
    #expect(!adapted.lifts[0].alternatives.isEmpty)
    #expect(adapted.lifts[0].alternatives.allSatisfy { !$0.isCore && $0.muscle.group == .push })

    // Both equipment-assisted core lifts swap strictly to bodyweight core lifts with core-only alternatives.
    for idx in [1, 2] {
        let replacement = try #require(adapted.lifts[idx].exercise)
        #expect(replacement.isCore, "Expected core replacement for \(routine.lifts[idx].exercise.rawValue), got \(replacement.rawValue)")
        #expect(bw.supports(replacement))
        #expect(adapted.lifts[idx].sets.allSatisfy { $0.load == 0 })
        #expect(!adapted.lifts[idx].alternatives.isEmpty)
        #expect(adapted.lifts[idx].alternatives.allSatisfy { $0.isCore })
    }
    #expect(adapted.lifts[1].exercise != adapted.lifts[2].exercise)
}

@Test func legacyV1LogWithAddedWeightOnCoreExercisesRemainsValidAndDecodable() throws {
    let gym = makeFullGym(unit: .lb)
    let start = Date(timeIntervalSince1970: 1_765_000_000)

    func makeAddedCoreLift(_ exercise: Exercise) -> PlannedLift {
        PlannedLift(
            exercise: exercise,
            sets: Array(repeating: SetTarget(load: 2.5, reps: 20, isWarmup: false), count: 3)
        )
    }

    // (a) Finished history session with +2.5 lb on plankUpDown, birdDog, swimmer
    let historyPlan = WorkoutPlan(
        gym: gym,
        split: .full,
        minutes: 30,
        lifts: [makeAddedCoreLift(.plankUpDown), makeAddedCoreLift(.birdDog), makeAddedCoreLift(.swimmer)]
    )
    // (b) Active session with +2.5 lb on plankUpDown and birdDog
    let activePlan = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 20,
        lifts: [makeAddedCoreLift(.plankUpDown), makeAddedCoreLift(.birdDog)]
    )

    // (c) Saved routine with +2.5 lb on all three core exercises
    let routine = SavedRoutine(
        name: "Legacy Core",
        split: .full,
        minutes: 30,
        unit: .lb,
        sourceGymName: gym.name,
        lifts: [
            SavedRoutineLift(exercise: .plankUpDown, sets: Array(repeating: SetTarget(load: 2.5, reps: 20), count: 3)),
            SavedRoutineLift(exercise: .birdDog, sets: Array(repeating: SetTarget(load: 2.5, reps: 20), count: 3)),
            SavedRoutineLift(exercise: .swimmer, sets: Array(repeating: SetTarget(load: 2.5, reps: 20), count: 3))
        ],
        updatedAt: start
    )
    #expect(routine.isValid)

    var log = TrainingLog()
    try log.saveGym(gym)
    try log.begin(historyPlan, at: start)
    for step in 0..<historyPlan.totalSets {
        let pos = try #require(log.active?.next)
        try log.record(pos, load: 2.5, reps: 20, effort: 2, at: start.addingTimeInterval(Double(step) * 30))
    }
    try log.end(at: start.addingTimeInterval(600))
    try log.begin(activePlan, at: start.addingTimeInterval(3600))
    let firstPos = try #require(log.active?.next)
    try log.record(firstPos, load: 2.5, reps: 20, effort: 2, at: start.addingTimeInterval(3660))
    try log.saveRoutine(routine)
    #expect(log.isValid)

    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys]
    let json = try encoder.encode(log)
    let decoded = try LocalLog.decode(json)
    #expect(decoded.isValid)
    #expect(decoded.history.first?.isValid == true)
    #expect(decoded.active?.isValid == true)
    #expect(decoded.routines?.first?.isValid == true)
    #expect(decoded.history.first?.workingSets.allSatisfy { $0.actual.load == 2.5 } == true)
    #expect(decoded.active?.next?.target.load == 2.5)
    #expect(decoded.suggestion(for: .plankUpDown, in: gym, at: start.addingTimeInterval(7200)) == nil)
}

@Test func coreFinisherMatrixAcrossEverySplitDurationAndGoal() throws {
    let gym = makeFullGym(unit: .lb)

    for split in Split.allCases {
        for minutes in [20, 30, 45, 60] {
            for goal in TrainingGoal.allCases {
                let planner = Planner(gym: gym, split: split, minutes: minutes, preferences: [:], recovery: [:])
                let moves = planner.exercises()
                #expect(!moves.isEmpty, "\(split.rawValue) \(minutes)m \(goal.rawValue)")

                let coreMoves = moves.filter(\.isCore)
                let expectsCore = !(split == .upper && minutes == 20 && moves.count == 2)
                if expectsCore {
                    #expect(coreMoves.count == 1, "\(split.rawValue) \(minutes)m \(goal.rawValue) should have 1 core finisher, got \(moves)")
                    #expect(moves.last?.isCore == true, "\(split.rawValue) \(minutes)m \(goal.rawValue) should end with core, got \(moves)")
                } else {
                    #expect(coreMoves.isEmpty, "20m barbell Upper should keep Push+Pull slots")
                }

                var loads: [Exercise: Double] = [:]
                for move in moves {
                    if let range = gym.range(for: move) {
                        loads[move] = range.minimum
                    }
                }
                let plan = try planner.makePlan(exercises: moves, loads: loads, goal: goal)
                for lift in plan.lifts where lift.exercise.isCore {
                    let work = lift.sets.filter { !$0.isWarmup }
                    #expect(work.allSatisfy { $0.load == 0 })
                    let minReps = split == .light ? 12 : 15
                    #expect(work.allSatisfy { $0.reps >= minReps },
                            "\(split.rawValue) \(minutes)m \(goal.rawValue) \(lift.exercise.rawValue) reps \(work.map(\.reps))")
                    #expect(plan.timing.rest(after: 0, in: lift) == WorkoutTiming.coreRest)
                }
                if minutes >= 30 {
                    #expect(plan.timing.seconds <= minutes * 60 + 60,
                            "\(split.rawValue) \(minutes)m \(goal.rawValue) exceeded timing budget: \(plan.timing.seconds)s")
                }
            }
        }
    }
}

@Test func preferredNonHeavyLiftOnShortPushDayStillReservesCoreFinisher() throws {
    let gym = makeFullGym(unit: .lb)
    let planner = Planner(
        gym: gym,
        split: .push,
        minutes: 20,
        preferences: [.shoulderPress: .preferred],
        recovery: [:]
    )
    let moves = planner.exercises()
    #expect(moves.first == .shoulderPress)
    #expect(moves.filter(\.isCore).count == 1)
    #expect(moves.last?.isCore == true)
}

@Test func restrictedInventoryAndLongSessionsNeverDuplicateCoreFinishers() throws {
    let bodyweight = Gym(name: "Bodyweight", equipment: [], unit: .lb)
    for split in Split.allCases {
        for minutes in [20, 30, 45, 60] {
            let planner = Planner(gym: bodyweight, split: split, minutes: minutes, preferences: [:], recovery: [:])
            let moves = planner.exercises()
            let coreMoves = moves.filter(\.isCore)
            #expect(coreMoves.count == 1, "\(split.rawValue) \(minutes)m bodyweight got \(coreMoves)")
            #expect(moves.last?.isCore == true, "\(split.rawValue) \(minutes)m bodyweight should end with core, got \(moves)")
        }
    }
}

@Test func legacyWeightedCoreHistoryDoesNotLeakIntoNewBodyweightRoutinesOrPrescriptions() throws {
    let gym = Gym(name: "Bodyweight", equipment: [], unit: .lb)
    var log = TrainingLog()
    try log.saveGym(gym)
    let start = Date(timeIntervalSince1970: 1_760_000_000)

    // Record a legacy weighted Core session (+25 lb × 8) as could exist in v1 backups.
    let legacyPlan = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .plankUpDown, sets: Array(repeating: SetTarget(load: 0, reps: 10), count: 3))],
        isReplay: true
    )
    try log.begin(legacyPlan, at: start)
    while let pos = log.active?.next {
        try log.record(pos, load: 25, reps: 8, effort: 2, at: start.addingTimeInterval(60))
    }
    try log.end(at: start.addingTimeInterval(300))

    // 1. Newly generated Balanced & Strength Core finishers must use high-rep bodyweight targets (not 8, 8, 8).
    let balanced = try PlannedLift.build(.plankUpDown, in: gym, topLoad: nil, light: false, history: log.history, goal: .balanced)
    #expect(balanced.sets.map(\.load) == [0, 0, 0])
    #expect(balanced.sets.map(\.reps) == [20, 20, 20])
    let strength = try PlannedLift.build(.plankUpDown, in: gym, topLoad: nil, light: false, history: log.history, goal: .strength)
    #expect(strength.sets.map(\.load) == [0, 0, 0])
    #expect(strength.sets.map(\.reps) == [15, 15, 15])

    // 2. Adapting a newly saved bodyweight Core routine via .adapt and .updateWeights must stay 0 lb.
    let bwRoutine = SavedRoutine(
        name: "BW Core",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .plankUpDown, sets: Array(repeating: SetTarget(load: 0, reps: 20), count: 3))]
    )
    for mode in [RoutineReloadMode.exact, .adapt, .updateWeights] {
        let adapted = RoutineAdapter.adapt(bwRoutine, to: gym, log: log, mode: mode)
        #expect(adapted.lifts.first?.sets.allSatisfy { $0.load == 0 } == true, "Mode \(mode) leaked load onto bodyweight core routine")
        #expect(adapted.loads[.plankUpDown] == nil || adapted.loads[.plankUpDown] == 0)
    }

    // 3. A legacy weighted Core routine still adapts validly without breaking v1 compatibility.
    let legacyWeightedRoutine = SavedRoutine(
        name: "Legacy Weighted Core",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .plankUpDown, sets: Array(repeating: SetTarget(load: 25, reps: 8), count: 3))]
    )
    #expect(legacyWeightedRoutine.isValid)
    let adaptedLegacy = RoutineAdapter.adapt(legacyWeightedRoutine, to: gym, log: log, mode: .exact)
    #expect(adaptedLegacy.lifts.first?.sets.allSatisfy { $0.load == 25 } == true)
}
