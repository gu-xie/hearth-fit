import Foundation
import Testing
@testable import HearthFitCore

private let fullLB = Gym(name: "Full LB", equipment: Set(Equipment.allCases), unit: .lb)
private let fullKG = Gym(name: "Full KG", equipment: Set(Equipment.allCases), unit: .kg)

// MARK: - Feature 2: Plate-Aware Barbell Progression & Gym Plate Inventory

@Test func plateAwareBarbellRampsUsePracticalJumpsInPounds() throws {
    let squat205 = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 205, light: false)
    #expect(squat205.sets.filter(\.isWarmup).map(\.load) == [45, 65, 95, 135])
    #expect(squat205.sets.filter { !$0.isWarmup }.map(\.load) == [165, 185, 205])
    #expect(squat205.sets.filter { !$0.isWarmup }.map(\.reps) == [5, 4, 3])

    let bench185 = try PlannedLift.build(.benchPress, in: fullLB, topLoad: 185, light: false)
    #expect(bench185.sets.filter(\.isWarmup).map(\.load) == [45, 65, 95, 135])
    #expect(bench185.sets.filter { !$0.isWarmup }.map(\.load) == [165, 175, 185])

    let squat225 = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 225, light: false)
    #expect(squat225.sets.filter { !$0.isWarmup }.map(\.load) == [185, 205, 225])
    #expect(squat225.sets.filter(\.isWarmup).map(\.load) == [45, 65, 95, 135])

    let squat315 = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 315, light: false)
    #expect(squat315.sets.filter { !$0.isWarmup }.map(\.load) == [275, 295, 315])
    #expect(squat315.warmups == 4)
    #expect(zip(squat315.sets, squat315.sets.dropFirst()).allSatisfy { $0.load < $1.load })

    let press135 = try PlannedLift.build(.benchPress, in: fullLB, topLoad: 135, light: false)
    #expect(press135.sets.filter { !$0.isWarmup }.map(\.load) == [115, 125, 135])

    let press95 = try PlannedLift.build(.overheadPress, in: fullLB, topLoad: 95, light: false)
    #expect(press95.sets.filter { !$0.isWarmup }.map(\.load) == [75, 85, 95])

    let press65 = try PlannedLift.build(.overheadPress, in: fullLB, topLoad: 65, light: false)
    #expect(press65.sets.filter { !$0.isWarmup }.map(\.load) == [60, 65, 65])
    #expect(press65.warmups == 3)

    let press75 = try PlannedLift.build(.overheadPress, in: fullLB, topLoad: 75, light: false)
    #expect(press75.sets.filter { !$0.isWarmup }.map(\.load) == [65, 70, 75])
}

@Test func plateAwareBarbellRampsWorkInMetricGyms() throws {
    let squat100 = try PlannedLift.build(.backSquat, in: fullKG, topLoad: 100, light: false)
    #expect(squat100.sets.filter { !$0.isWarmup }.map(\.load) == [80, 90, 100])
    #expect(squat100.warmups == 4)
    #expect(zip(squat100.sets, squat100.sets.dropFirst()).allSatisfy { $0.load < $1.load })

    let bench60 = try PlannedLift.build(.benchPress, in: fullKG, topLoad: 60, light: false)
    #expect(bench60.sets.filter { !$0.isWarmup }.map(\.load) == [50, 55, 60])
    #expect(bench60.warmups == 4)
}

@Test func customPlateInventoryWithoutSmallPlatesKeepsLoadsBuildable() throws {
    var gym = Gym(name: "Garage Rack", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.barPlates = Gym.normalizeBarPlates([45, 25, 10])
    #expect(gym.isValid)

    let squat135 = try PlannedLift.build(.backSquat, in: gym, topLoad: 135, light: false)
    #expect(squat135.sets.filter { !$0.isWarmup }.map(\.load) == [95, 115, 135])
    #expect(squat135.sets.filter { !$0.isWarmup }.allSatisfy { gym.platesPerSide(for: $0.load) != nil })

    let squat205 = try PlannedLift.build(.backSquat, in: gym, topLoad: 205, light: false)
    #expect(squat205.sets.filter { !$0.isWarmup }.map(\.load) == [165, 185, 205])
    #expect(squat205.sets.allSatisfy { gym.platesPerSide(for: $0.load) != nil })
}

@Test func plateMathHandlesNonCanonicalSetsAndFormatting() {
    let plates = BarbellPlateMath.platesPerSide(for: 85, barWeight: 45, plates: [25, 15, 10])
    #expect(plates == [10, 10])

    #expect(fullLB.platesPerSide(for: 45) == [])
    #expect(fullLB.plateBreakdownLabel(for: 45) == "Empty bar")
    #expect(fullLB.platesPerSide(for: 205) == [45, 25, 10])
    #expect(fullLB.plateBreakdownLabel(for: 205) == "45 + 25 + 10 lb / side")
    #expect(fullLB.platesPerSide(for: 40) == nil)
    #expect(fullLB.platesPerSide(for: 47.5) == nil)
}

@Test func gymBarPlatesValidationUnitSwitchingAndV1BackwardCompat() throws {
    var gym = Gym(name: "Custom", equipment: [.barbell], unit: .lb)
    #expect(gym.barPlates == nil)
    #expect(gym.effectiveBarPlates == [45, 25, 10, 5, 2.5])

    gym.barPlates = [45, 35, 10]
    #expect(gym.isValid)
    let savedLB = gym

    gym.barPlates = []
    #expect(!gym.isValid)
    gym.barPlates = [10, 45]
    #expect(!gym.isValid)
    gym.barPlates = [45, 45]
    #expect(!gym.isValid)
    gym.barPlates = [45, 0.1]
    #expect(!gym.isValid)
    gym.barPlates = [45, 1.125]
    #expect(!gym.isValid)

    gym = savedLB
    gym.switchUnit(to: .kg)
    #expect(gym.barPlates == nil)
    #expect(gym.effectiveBarPlates == [20, 15, 10, 5, 2.5, 1.25])

    gym.switchUnit(to: .lb)
    gym.restoreRanges(from: savedLB)
    #expect(gym.barPlates == [45, 35, 10])

    var v1GymJSON = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(fullLB)) as? [String: Any])
    v1GymJSON.removeValue(forKey: "barPlates")
    let decoded = try JSONDecoder().decode(Gym.self, from: JSONSerialization.data(withJSONObject: v1GymJSON))
    #expect(decoded.barPlates == nil)
    #expect(decoded.effectiveBarPlates == [45, 25, 10, 5, 2.5])
}

@Test func topSetBackOffAndRetargetRespectGymPlateSet() throws {
    let lift = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 225, light: false, scheme: .topSetBackOff)
    let work = lift.sets.filter { !$0.isWarmup }
    #expect(work.count == 3)
    #expect(work[0].load == 225)
    #expect(work[1].load < 225 && work[1].load == work[2].load)
    #expect(fullLB.platesPerSide(for: work[1].load) != nil)
    #expect(fullLB.bar.contains(work[1].load))

    var noSmall = Gym(name: "No 5s or 2.5s", equipment: [.barbell, .rack, .bench], unit: .lb)
    noSmall.barPlates = [45, 25, 10]
    let seed = [
        SetTarget(load: 45, reps: 10, isWarmup: true),
        SetTarget(load: 115, reps: 5),
        SetTarget(load: 125, reps: 4),
        SetTarget(load: 135, reps: 3)
    ]
    let retargeted = PlannedLift.retarget(seed, for: .backSquat, to: 205, in: noSmall, scheme: .rampPyramid)
    #expect(retargeted.filter { !$0.isWarmup }.map(\.load) == [165, 185, 205])
    #expect(retargeted.allSatisfy { noSmall.platesPerSide(for: $0.load) != nil })
}

// MARK: - Feature 3: Heavy Barbell Hero Anchor Preference

@Test func anchorHeavyBarbellFirstLeadsEverySplitWhenEligible() {
    let splits: [Split] = [.push, .pull, .legs, .upper, .lower, .full, .fresh]
    for split in splits {
        let planner = Planner(
            gym: fullLB,
            split: split,
            minutes: 30,
            preferences: [.pushUp: .preferred, .curl: .preferred, .lunge: .preferred],
            recovery: [.chest: 30, .back: 30, .quads: 30, .shoulders: 95],
            anchorHeavyBarbellFirst: true
        )
        let first = planner.exercises().first
        #expect(first?.heavy == true, "Expected heavy barbell first on \(split.rawValue), got \(String(describing: first))")
    }
}

@Test func anchorWorksOnBarbellOnlyFullBodyAndStillCoversAllGroups() {
    let barbellOnly = Gym(name: "Barbell Only", equipment: [.barbell], unit: .lb)
    let planner = Planner(
        gym: barbellOnly,
        split: .full,
        minutes: 30,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    let plan = planner.exercises()
    #expect(plan.first == .barbellRow || plan.first == .deadlift)
    let groups = Set(plan.filter { !$0.isCore }.map(\.muscle.group))
    #expect(groups.contains(.pull) && groups.contains(.legs))
}

@Test func anchorOffPinnedLightAndNoBarbellBehaveCleanly() {
    let off = Planner(
        gym: fullLB,
        split: .push,
        minutes: 30,
        preferences: [.pushUp: .preferred],
        recovery: [:],
        anchorHeavyBarbellFirst: false
    )
    #expect(off.exercises().first == .pushUp)

    let pinned = Planner(
        gym: fullLB,
        split: .push,
        minutes: 30,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    #expect(pinned.exercises(keeping: [0: .pushUp]).first == .pushUp)

    let light = Planner(
        gym: fullLB,
        split: .legs,
        minutes: 30,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    #expect(light.exercises().first?.heavy == true)

    let lightDay = Planner(
        gym: fullLB,
        split: .light,
        minutes: 30,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    #expect(lightDay.exercises().allSatisfy { !$0.heavy })

    let dbOnly = Gym(name: "Dumbbells", equipment: [.dumbbells], unit: .lb)
    let noBar = Planner(
        gym: dbOnly,
        split: .full,
        minutes: 30,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    #expect(!noBar.exercises().isEmpty && noBar.exercises().allSatisfy { !$0.heavy })
}

@Test func anchorPreferenceIsBackwardCompatibleWithV1TrainingLog() throws {
    let log = TrainingLog()
    #expect(log.anchorHeavyBarbellFirst == nil)
    #expect(log.effectiveAnchorHeavyBarbellFirst == true)

    var json = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(log)) as? [String: Any])
    json.removeValue(forKey: "anchorHeavyBarbellFirst")
    let decoded = try JSONDecoder().decode(TrainingLog.self, from: JSONSerialization.data(withJSONObject: json))
    #expect(decoded.anchorHeavyBarbellFirst == nil)
    #expect(decoded.effectiveAnchorHeavyBarbellFirst == true)

    var disabled = decoded
    disabled.anchorHeavyBarbellFirst = false
    let roundTripped = try JSONDecoder().decode(TrainingLog.self, from: JSONEncoder().encode(disabled))
    #expect(roundTripped.anchorHeavyBarbellFirst == false)
    #expect(roundTripped.effectiveAnchorHeavyBarbellFirst == false)
}

// MARK: - Feature 4: Pre-Workout + Add, Remove, Reorder & Custom Routine Builder

@MainActor @Test func addOutOfSplitExerciseCreatesCustomPlanAndStillAdvancesRotation() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(fullLB)
    #expect(store.setTrainingDays(3))
    #expect(store.split == .push)

    #expect(store.addDraftExercise(.curl, topLoad: 25))
    #expect(store.exercises.contains(.curl))

    for lift in store.exercises where fullLB.range(for: lift) != nil && store.loads[lift] == nil {
        store.useWeights([lift: fullLB.range(for: lift)!.minimum])
    }

    store.start()
    let active = try #require(store.log.active)
    #expect(active.plan.isCustom == true)
    #expect(active.plan.isReplay == nil)
    #expect(active.plan.lifts.contains { $0.exercise == .curl })

    // Log through warm-ups until at least one working set is recorded so rotation advances.
    while store.log.active?.workingSets.isEmpty == true {
        let next = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(next, load: next.target.load, reps: next.target.reps) })
    }
    store.end()
    #expect(store.log.defaultSplit == .pull)
    #expect(store.split == .pull)
}

@MainActor @Test func removeAndMoveDraftExerciseMaintainCleanState() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[2])
    let initial = store.exercises
    #expect(initial.count >= 2)

    let first = initial[0]
    let second = initial[1]
    store.toggleHold(first)
    #expect(store.moveDraftExercise(from: 0, to: 1))
    #expect(store.exercises[0] == second && store.exercises[1] == first)

    #expect(store.removeDraftExercise(first))
    #expect(!store.exercises.contains(first))
    #expect(!store.held.contains(first))

    while store.exercises.count > 1 {
        #expect(store.removeDraftExercise(store.exercises.last!))
    }
    #expect(!store.removeDraftExercise(store.exercises[0]))
    #expect(store.exercises.count == 1)
}

@MainActor @Test func saveCustomRoutineMarksWeightedLoadsUnconfirmedAndStagesCleanly() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(fullLB)

    let saved = try #require(store.saveCustomRoutine(
        name: "My Express",
        split: .full,
        minutes: 30,
        exercises: [.benchPress, .pushUp],
        pinned: [.benchPress],
        defaultMode: .adapt
    ))
    #expect(saved.name == "My Express")
    let bench = try #require(saved.lifts.first { $0.exercise == .benchPress })
    #expect(bench.pinned)
    #expect(bench.weightUnconfirmed == true)
    #expect(bench.topLoad == nil)
    #expect(bench.sets.allSatisfy { $0.load == 0 })

    let adaptation = try #require(store.adaptRoutine(saved, mode: saved.defaultMode))
    #expect(store.applyRoutine(adaptation))
    #expect(store.activeRoutineName == "My Express")
    #expect(store.isReplay)
    #expect(store.exercises == [.benchPress, .pushUp])
}

@Test func customPlanStillRejectsExcludedUnsupportedAndLightHeavy() throws {
    var log = TrainingLog()
    try log.saveGym(fullLB)
    try log.setPreference(.excluded, for: .curl, note: nil)

    let curlLift = try PlannedLift.build(.curl, in: fullLB, topLoad: 25, light: false)
    let excludedPlan = WorkoutPlan(gym: fullLB, split: .push, minutes: 30, lifts: [curlLift], isCustom: true)
    #expect(throws: TrainingError.unsupported) {
        try log.begin(excludedPlan)
    }

    let squatLift = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 135, light: false)
    let lightHeavyPlan = WorkoutPlan(gym: fullLB, split: .light, minutes: 30, lifts: [squatLift], isCustom: true)
    #expect(throws: TrainingError.unsupported) {
        try log.begin(lightHeavyPlan)
    }

    var bwLog = TrainingLog()
    let bw = Gym(name: "BW", equipment: [])
    try bwLog.saveGym(bw)
    let unsupportedPlan = WorkoutPlan(gym: bw, split: .full, minutes: 30, lifts: [curlLift], isCustom: true)
    #expect(throws: TrainingError.unsupported) {
        try bwLog.begin(unsupportedPlan)
    }
}

// MARK: - Feature 5: Dumbbell Straight-Sets Default + Slot 1 Dumbbell Hero Warm-Up

@Test func dumbbellDefaultsUseStraightSetsAndKeepBackOffOnMachines() throws {
    let dbGym = Gym(name: "Dumbbells", equipment: [.dumbbells, .bench], unit: .lb)

    for lift in [Exercise.floorPress, .shoulderPress, .dumbbellRow, .gobletSquat, .dumbbellHinge] {
        #expect(lift.isDumbbellHero)
        #expect(lift.defaultScheme(for: .balanced) == .straight)
        #expect(lift.defaultScheme(for: .strength) == .straight)
        #expect(lift.defaultScheme(for: .hypertrophy) == .doubleProgression)

        let built = try PlannedLift.build(lift, in: dbGym, topLoad: 40, light: false, goal: .strength)
        let work = built.sets.filter { !$0.isWarmup }
        #expect(work.count == 3)
        #expect(work.allSatisfy { $0.load == 40 && $0.reps == 6 })
    }

    #expect(Exercise.curl.defaultScheme(for: .balanced) == .straight)
    #expect(Exercise.curl.defaultScheme(for: .strength) == .straight)
    #expect(Exercise.curl.defaultScheme(for: .hypertrophy) == .doubleProgression)
    #expect(Exercise.legPress.defaultScheme(for: .strength) == .topSetBackOff)
    #expect(Exercise.machineChestPress.defaultScheme(for: .strength) == .topSetBackOff)
}

@Test func dumbbellHeroGetsSingleWarmupOnlyWhenLeadingWithoutBarbell() throws {
    let dbGym = Gym(name: "Home DB", equipment: [.dumbbells], unit: .lb)
    let heroPlan = Planner(gym: dbGym, split: .push, minutes: 30, preferences: [:], recovery: [:])
    let heroMoves = heroPlan.exercises()
    #expect(heroMoves.first?.isDumbbellHero == true)
    #expect(Planner.usesDumbbellHeroWarmup(heroMoves[0], in: heroMoves, split: .push))

    let builtHero = try PlannedLift.build(
        heroMoves[0], in: dbGym, topLoad: 40, light: false,
        goal: .strength, heroWarmup: true
    )
    let warmups = builtHero.sets.filter(\.isWarmup)
    let work = builtHero.sets.filter { !$0.isWarmup }
    #expect(warmups.count == 1)
    #expect(warmups[0].reps == 8)
    #expect(warmups[0].load == 25) // 40 * 0.65 = 26 -> rounded down to 25
    #expect(work.allSatisfy { $0.load == 40 && $0.reps == 6 })

    // Supporting dumbbell lift when a barbell is present gets zero warm-ups.
    #expect(!Planner.usesDumbbellHeroWarmup(.floorPress, in: [.benchPress, .floorPress], split: .push))
    // Non-Slot-1 dumbbell lift gets zero warm-ups even without a barbell.
    #expect(!Planner.usesDumbbellHeroWarmup(.shoulderPress, in: [.floorPress, .shoulderPress], split: .push))
    // Light day never gets hero warm-ups.
    #expect(!Planner.usesDumbbellHeroWarmup(.floorPress, in: [.floorPress], split: .light))

    // Lightest dumbbell gets zero warm-ups.
    let minLift = try PlannedLift.build(
        .floorPress, in: dbGym, topLoad: dbGym.dumbbell.minimum, light: false,
        goal: .balanced, heroWarmup: true
    )
    #expect(minLift.warmups == 0)

    // Retargeting a 1-warmup dumbbell hero scales using 0.65 ratio (not empty-bar 0.0) and drops at minimum.
    let retargeted = PlannedLift.retarget(builtHero.sets, for: heroMoves[0], to: 50, in: dbGym)
    #expect(retargeted.filter(\.isWarmup).count == 1)
    #expect(retargeted.filter(\.isWarmup)[0].load == 30) // 50 * 0.65 = 32.5 -> 30
    let retargetedMin = PlannedLift.retarget(builtHero.sets, for: heroMoves[0], to: dbGym.dumbbell.minimum, in: dbGym)
    #expect(retargetedMin.filter(\.isWarmup).isEmpty)
}

// MARK: - Feature 7: Post-Workout Summary Sheet State

@MainActor @Test func endShowSummaryControlsCompletedSummarySession() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[2]) // Bodyweight

    // Empty discard never opens summary.
    store.start()
    store.end(showSummary: true)
    #expect(store.completedSummarySession == nil)

    // showSummary: false does not open summary.
    store.start()
    let pos1 = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(pos1, load: 0, reps: 10) })
    store.end(showSummary: false)
    #expect(store.completedSummarySession == nil)

    // showSummary: true opens summary for the ended session, and dismiss clears it.
    store.start()
    let activeID = try #require(store.log.active?.id)
    let pos2 = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(pos2, load: 0, reps: 10) })
    store.end(showSummary: true)
    #expect(store.completedSummarySession?.id == activeID)

    store.dismissCompletedSummary()
    #expect(store.completedSummarySession == nil)
}

// MARK: - Feature 8: Auto-Populated Workout Review Prefill

@Test func workoutReviewPrefillMatchesTrackedSplitsCustomSessionsAndEffort() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)

    func makeSession(split: Split, lifts: [(Exercise, Double, Int, Int?)]) throws -> TrainingSession {
        let planned = lifts.map { ex, load, reps, _ in
            PlannedLift(exercise: ex, sets: [SetTarget(load: load, reps: reps)])
        }
        let plan = WorkoutPlan(gym: fullLB, split: split, minutes: 30, lifts: planned, isCustom: true)
        var session = try TrainingSession(plan: plan, startedAt: now)
        for (idx, item) in lifts.enumerated() {
            let (ex, load, reps, rir) = item
            let pos = try #require(session.next)
            #expect(pos.exercise == ex)
            try session.record(pos, load: load, reps: reps, effort: rir, at: now.addingTimeInterval(Double(idx * 60)))
        }
        return session
    }

    // Standard splits including early-ended Legs workout.
    for (split, exercise, load) in [
        (Split.legs, Exercise.lunge, 0.0),
        (.push, .pushUp, 0.0),
        (.pull, .pullUp, 0.0),
        (.upper, .pushUp, 0.0),
        (.lower, .lunge, 0.0),
        (.full, .pushUp, 0.0)
    ] {
        let s = try makeSession(split: split, lifts: [(exercise, load, 10, nil)])
        let prefill = WorkoutReview.prefill(for: s)
        #expect(prefill.split == split)
        #expect(prefill.customMuscles.isEmpty)
        #expect(prefill.effort == nil)
        #expect(prefill.feelings.isEmpty)
        #expect(prefill.notes.isEmpty)
    }

    // Fresh / Light inferred from non-core groups.
    let freshLegs = try makeSession(split: .fresh, lifts: [(.lunge, 0, 10, 2)])
    let freshPrefill = WorkoutReview.prefill(for: freshLegs)
    #expect(freshPrefill.split == .legs)
    #expect(freshPrefill.effort == 8)

    let lightUpper = try makeSession(split: .light, lifts: [(.pushUp, 0, 6, 3), (.pullUp, 0, 6, 1)])
    let lightPrefill = WorkoutReview.prefill(for: lightUpper)
    #expect(lightPrefill.split == .upper)
    #expect(lightPrefill.effort == 8) // avg((7 + 9) / 2) = 8

    // Custom out-of-split session hitting Chest + Quads uses customMuscles.
    let customPlan = WorkoutPlan(
        gym: fullLB,
        split: .push,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)]),
            PlannedLift(exercise: .squat, sets: [SetTarget(load: 0, reps: 10)])
        ],
        isCustom: true
    )
    var customSession = try TrainingSession(plan: customPlan, startedAt: now)
    let p0 = try #require(customSession.next)
    try customSession.record(p0, load: 0, reps: 10, effort: 2, at: now)
    let p1 = try #require(customSession.next)
    try customSession.record(p1, load: 0, reps: 10, effort: 4, at: now.addingTimeInterval(60))
    let customPrefill = WorkoutReview.prefill(for: customSession)
    #expect(customPrefill.split == nil)
    #expect(customPrefill.customMuscles == [.chest, .quads])
    #expect(customPrefill.effort == 7) // avg((8 + 6) / 2) = 7
}

// MARK: - Build 11 Review Regression Tests (H1–H3, M1–M4)

@Test func carryForwardUsesLoadUnitsOnUnevenExactInventory() throws {
    var gym = Gym(name: "Uneven Exact", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.bar = try #require(LoadRange.exact([45, 65, 95, 135, 145, 165, 170, 175, 180, 185, 205, 315]))
    let plan = WorkoutPlan(
        gym: gym,
        split: .legs,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .backSquat, sets: [
                SetTarget(load: 165, reps: 5),
                SetTarget(load: 185, reps: 4),
                SetTarget(load: 205, reps: 3)
            ])
        ]
    )
    var session = try TrainingSession(plan: plan, startedAt: .now)
    let p0 = try #require(session.next)
    try session.record(p0, load: 170, reps: 5, effort: 2, at: .now)
    // Desired = 170 + (185 - 165) = 190 -> snaps down to 185 (never jumps to 205/315).
    let p1 = try #require(session.next)
    #expect(p1.target.load == 185)
    try session.record(p1, load: 185, reps: 4, effort: 2, at: .now)
    // Desired = 185 + (205 - 185) = 205 -> snaps to 205 (never jumps to 315).
    let p2 = try #require(session.next)
    #expect(p2.target.load == 205)
}

@Test func plateSolverHandlesLargeNonGreedyTargetsWithoutFalseNegatives() {
    let plates = BarbellPlateMath.platesPerSide(for: 465, barWeight: 45, plates: [45, 35])
    #expect(plates == [35, 35, 35, 35, 35, 35])

    let solver = BarbellPlateMath.Solver(barWeight: 45, plates: [45, 35], maxTotal: 465)
    #expect(solver.canBuild(465))
    #expect(solver.plateCount(for: 465) == 6)
    #expect(solver.platesPerSide(for: 465) == [35, 35, 35, 35, 35, 35])
}

@Test func strictExplicitPlatesExcludeUnbuildableWarmupsAndRamps() throws {
    var gym = Gym(name: "No Small Plates", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.bar = LoadRange(minimum: 45, increment: 5, maximum: 315)
    gym.barPlates = Gym.normalizeBarPlates([45, 25, 10])
    #expect(gym.isValid)

    // 135 lb, 115 lb, and 65 lb must have zero impossible loads across warm-ups AND working sets.
    for top in [135.0, 115.0, 65.0] {
        let built = try PlannedLift.build(.backSquat, in: gym, topLoad: top, light: false)
        for set in built.sets {
            #expect(
                gym.platesPerSide(for: set.load) != nil,
                "Expected buildable load for \(top) lb squat, got unbuildable \(set.load) lb (warmup: \(set.isWarmup))"
            )
        }
    }
    let squat135 = try PlannedLift.build(.backSquat, in: gym, topLoad: 135, light: false)
    #expect(squat135.sets.filter(\.isWarmup).map(\.load) == [45, 65, 85])
    #expect(squat135.sets.filter { !$0.isWarmup }.map(\.load) == [95, 115, 135])

    let squat115 = try PlannedLift.build(.backSquat, in: gym, topLoad: 115, light: false)
    #expect(squat115.sets.filter(\.isWarmup).map(\.load) == [45, 65, 85])
    #expect(squat115.sets.filter { !$0.isWarmup }.map(\.load) == [95, 105, 115])

    let squat65 = try PlannedLift.build(.backSquat, in: gym, topLoad: 65, light: false)
    #expect(squat65.sets.filter(\.isWarmup).map(\.load) == [45])
    #expect(squat65.sets.filter { !$0.isWarmup }.map(\.load) == [65, 65, 65])

    // Same-top retarget must NOT early-return when existing warm-ups are unbuildable for the gym's plates.
    let badSeed = [
        SetTarget(load: 45, reps: 10, isWarmup: true),
        SetTarget(load: 90, reps: 6, isWarmup: true), // 22.5/side is unbuildable with [45, 25, 10]
        SetTarget(load: 95, reps: 5),
        SetTarget(load: 115, reps: 4),
        SetTarget(load: 135, reps: 3)
    ]
    let retargeted = PlannedLift.retarget(badSeed, for: .backSquat, to: 135, in: gym, scheme: .rampPyramid)
    #expect(retargeted.allSatisfy { gym.platesPerSide(for: $0.load) != nil })
    #expect(retargeted.filter(\.isWarmup).map(\.load) == [45, 65, 85])
    #expect(retargeted.filter { !$0.isWarmup }.map(\.load) == [95, 115, 135])

    // Metric gym with 0.5 kg micro-plates still preserves 2.5 kg step and 22.5 kg total.
    var metric = Gym(name: "Metric Micro", equipment: [.barbell, .rack, .bench], unit: .kg)
    metric.bar = LoadRange(minimum: 20, increment: 2.5, maximum: 140)
    metric.barPlates = Gym.normalizeBarPlates([20, 15, 10, 5, 2.5, 1.25, 0.5])
    #expect(metric.allowsLoad(22.5, for: .backSquat))
    #expect(metric.platesPerSide(for: 22.5) == [1.25])
    #expect(gym.allowsLoad(135, for: .backSquat))
}

@MainActor @Test func unconfirmedCustomRoutinePreservesTopSetBackOffScheme() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(fullLB)
    #expect(store.setLoadingScheme(.topSetBackOff, for: .backSquat))

    let started = Date().addingTimeInterval(-3 * 86_400)
    let lift = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 205, light: false, scheme: .topSetBackOff)
    let plan = WorkoutPlan(gym: fullLB, split: .legs, minutes: 30, lifts: [lift])
    #expect(store.save { try $0.begin(plan, at: started) })
    while let pos = store.log.active?.next {
        #expect(store.save { try $0.record(pos, load: pos.target.load, reps: pos.target.reps, effort: 2, at: started) })
    }
    #expect(store.save { try $0.end(at: started.addingTimeInterval(1800)) })

    let routine = try #require(store.saveCustomRoutine(
        name: "Back-Off Squat",
        split: .legs,
        minutes: 30,
        exercises: [.backSquat]
    ))
    let savedLift = try #require(routine.lifts.first)
    #expect(savedLift.weightUnconfirmed == true)

    let adaptation = try #require(store.adaptRoutine(routine, mode: .adapt))
    let adapted = try #require(adaptation.lifts.first)
    let work = adapted.sets.filter { !$0.isWarmup }
    #expect(work.count == 3)
    #expect(work[0].load > work[1].load)
    #expect(work[1].load == work[2].load)
    #expect(work.map(\.reps) == [5, 8, 8])
}

@MainActor @Test func customDumbbellRoutineGetsHeroWarmupAcrossAllReloadModes() throws {
    let dbGym = Gym(name: "Home DB", equipment: [.dumbbells], unit: .lb)
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(dbGym)

    let saved = try #require(store.saveCustomRoutine(
        name: "DB Floor",
        split: .upper,
        minutes: 30,
        exercises: [.floorPress, .curl]
    ))

    for mode in RoutineReloadMode.allCases {
        let adaptation = try #require(store.adaptRoutine(saved, mode: mode))
        #expect(store.applyRoutine(adaptation))
        store.useWeights([.floorPress: 40, .curl: 20])

        let preview = try #require(store.preview(.floorPress))
        let previewWarmups = preview.sets.filter(\.isWarmup)
        let previewWork = preview.sets.filter { !$0.isWarmup }
        #expect(previewWarmups == [SetTarget(load: 25, reps: 8, isWarmup: true)], "Failed preview warmup in mode \(mode)")
        #expect(previewWork.count == 3)
        #expect(previewWork.allSatisfy { $0.load == 40 })

        let routineItems = try #require(store.movementRoutine()?.items)
        let draftFloor = try #require(routineItems.first { $0.id == .floorPress })
        let draftTargets = try #require(draftFloor.targets)
        #expect(draftTargets.filter(\.isWarmup) == [SetTarget(load: 25, reps: 8, isWarmup: true)], "Failed draft warmup in mode \(mode)")

        store.start()
        let activeFloor = try #require(store.log.active?.plan.lifts.first { $0.exercise == .floorPress })
        #expect(activeFloor.sets.filter(\.isWarmup) == [SetTarget(load: 25, reps: 8, isWarmup: true)], "Failed started warmup in mode \(mode)")
        #expect(activeFloor.sets.filter { !$0.isWarmup }.count == 3)
        #expect(activeFloor.sets.filter { !$0.isWarmup }.allSatisfy { $0.load == 40 })
        store.end()
    }
}

@MainActor @Test func mixingPreservesPinnedCustomOutOfSplitExercise() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(fullLB)
    #expect(store.setTrainingDays(3))
    store.setDuration(30)
    #expect(store.split == .push)

    #expect(store.addDraftExercise(.curl))
    store.toggleHold(.curl)
    #expect(store.exercises.contains(.curl))
    #expect(store.held.contains(.curl))

    store.shuffle()
    #expect(store.exercises.contains(.curl))
    #expect(store.held.contains(.curl))
}

@Test func plannerCoversFeasibleGroupsAndFuturePinnedSlots() {
    // Repro 1: Full body, 30 min, all non-core Push exercises excluded, Pull preferred -> Legs included.
    var prefs: [Exercise: Preference] = [:]
    for lift in Exercise.allCases where !lift.isCore && lift.muscle.group == .push {
        prefs[lift] = .excluded
    }
    for lift in Exercise.allCases where !lift.isCore && lift.muscle.group == .pull {
        prefs[lift] = .preferred
    }
    let fullPlanner = Planner(
        gym: fullLB,
        split: .full,
        minutes: 30,
        preferences: prefs,
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    let fullPlan = fullPlanner.exercises()
    #expect(fullPlan.contains { !$0.isCore && $0.muscle.group == .legs })
    #expect(fullPlan.contains { !$0.isCore && $0.muscle.group == .pull })

    // Repro 2: Upper body, 20 min, pushUp pinned in Slot 2 -> Slot 1 picks barbellRow (Pull), covering both Pull and Push.
    let upperPlanner = Planner(
        gym: fullLB,
        split: .upper,
        minutes: 20,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    let upperPlan = upperPlanner.exercises(keeping: [1: .pushUp])
    #expect(upperPlan.first == .barbellRow)
    #expect(upperPlan.indices.contains(1) && upperPlan[1] == .pushUp)
    let upperGroups = Set(upperPlan.filter { !$0.isCore }.map(\.muscle.group))
    #expect(upperGroups.contains(.pull) && upperGroups.contains(.push))
}

@MainActor @Test func explicitPlatesGovernProgressionAdaptationAndCarryForward() throws {
    var gym = Gym(name: "No Small Plates", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.bar = LoadRange(minimum: 45, increment: 5, maximum: 315)
    gym.barPlates = Gym.normalizeBarPlates([45, 25, 10])
    #expect(!gym.allowsLoad(140, for: .backSquat))
    #expect(!gym.allowsLoad(75, for: .backSquat))
    #expect(gym.allowsLoad(145, for: .backSquat))

    // Two successful 135 lb squat sessions with 3 RIR -> progression suggests buildable 145 lb, never 140 lb.
    var log = TrainingLog()
    try log.saveGym(gym)
    for dayOffset in [-6, -3] {
        let when = Date().addingTimeInterval(Double(dayOffset) * 86_400)
        let squat = try PlannedLift.build(.backSquat, in: gym, topLoad: 135, light: false)
        try log.begin(WorkoutPlan(gym: gym, split: .legs, minutes: 30, lifts: [squat]), at: when)
        while let pos = log.active?.next {
            try log.record(pos, load: pos.target.load, reps: pos.target.reps, effort: 3, at: when)
        }
        try log.end(at: when.addingTimeInterval(1200))
    }
    let suggestion = try #require(log.suggestion(for: .backSquat, in: gym))
    #expect(suggestion.change == .progress)
    #expect(suggestion.load == 145)
    #expect(gym.platesPerSide(for: try #require(suggestion.load)) != nil)

    // Routine adaptation automatically confirms buildable 145 lb (never unbuildable 140 lb).
    let saved = SavedRoutine(
        name: "Legs",
        split: .legs,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .backSquat, sets: try PlannedLift.build(.backSquat, in: gym, topLoad: 135, light: false).sets)]
    )
    let adapted = RoutineAdapter.adapt(saved, to: gym, log: log, mode: .adapt)
    let adaptedSquat = try #require(adapted.lifts.first)
    #expect(adaptedSquat.topLoad == 145)
    #expect(adaptedSquat.sets.allSatisfy { gym.platesPerSide(for: $0.load) != nil })

    // In-session carry-forward on 115 lb squat [95, 105, 115]: logging Set 1 at 65 lb snaps Set 2 to buildable 65 lb (never 75 lb).
    let squat115 = try PlannedLift.build(.backSquat, in: gym, topLoad: 115, light: false)
    let plan115 = WorkoutPlan(gym: gym, split: .legs, minutes: 30, lifts: [squat115])
    var session = try TrainingSession(plan: plan115, startedAt: .now)
    while let pos = session.next, pos.target.isWarmup {
        try session.record(pos, load: pos.target.load, reps: pos.target.reps, effort: nil, at: .now)
    }
    let work1 = try #require(session.next)
    #expect(work1.target.load == 95)
    try session.record(work1, load: 65, reps: 5, effort: 2, at: .now)
    let work2 = try #require(session.next)
    #expect(work2.target.load == 65)
    #expect(gym.platesPerSide(for: work2.target.load) != nil)
}

@MainActor @Test func exactModePreservesConfirmedBarbellRampDespiteBackOffPreference() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(fullLB)

    let ramp = try PlannedLift.build(.backSquat, in: fullLB, topLoad: 205, light: false, scheme: .rampPyramid)
    let saved = SavedRoutine.from(
        name: "205 Squat Ramp",
        lifts: [ramp],
        gym: fullLB,
        split: .legs,
        minutes: 30,
        pinned: [],
        defaultMode: .exact
    )
    #expect(store.save { try $0.saveRoutine(saved) })
    #expect(store.setLoadingScheme(.topSetBackOff, for: .backSquat))

    let adaptation = try #require(store.adaptRoutine(saved, mode: .exact))
    #expect(!adaptation.hasChanges)
    #expect(store.applyRoutine(adaptation))

    let preview = try #require(store.preview(.backSquat))
    #expect(preview.sets.filter { !$0.isWarmup }.map(\.load) == [165, 185, 205])
    #expect(preview.sets.filter { !$0.isWarmup }.map(\.reps) == [5, 4, 3])

    store.start()
    let active = try #require(store.log.active?.plan.lifts.first)
    #expect(active.sets.filter { !$0.isWarmup }.map(\.load) == [165, 185, 205])
    #expect(active.sets.filter { !$0.isWarmup }.map(\.reps) == [5, 4, 3])
}

@MainActor @Test func exactConfirmedDumbbellPyramidPreservesWorkingWeightsAndReconcilesHeroOnReorder() throws {
    let dbGym = Gym(name: "Home DB", equipment: [.dumbbells], unit: .lb)
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(dbGym)

    // Confirmed floor-press pyramid [30x10, 35x8, 40x6] + shoulder press [25x10x3].
    let pyramidSets = [
        SetTarget(load: 30, reps: 10),
        SetTarget(load: 35, reps: 8),
        SetTarget(load: 40, reps: 6)
    ]
    let shoulderSets = [
        SetTarget(load: 25, reps: 10),
        SetTarget(load: 25, reps: 10),
        SetTarget(load: 25, reps: 10)
    ]
    let routine = SavedRoutine(
        name: "DB Pyramid",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(exercise: .floorPress, sets: pyramidSets),
            SavedRoutineLift(exercise: .shoulderPress, sets: shoulderSets)
        ]
    )
    let adaptation = try #require(store.adaptRoutine(routine, mode: .exact))
    #expect(adaptation.hasChanges)
    let adaptedFloor = try #require(adaptation.lifts.first)
    #expect(adaptedFloor.sets.filter(\.isWarmup) == [SetTarget(load: 15, reps: 8, isWarmup: true)])
    #expect(adaptedFloor.sets.filter { !$0.isWarmup } == pyramidSets)

    #expect(store.applyRoutine(adaptation))
    let previewBefore = try #require(store.preview(.floorPress))
    #expect(previewBefore.sets.filter(\.isWarmup) == [SetTarget(load: 15, reps: 8, isWarmup: true)])
    #expect(previewBefore.sets.filter { !$0.isWarmup } == pyramidSets)
    #expect(store.preview(.shoulderPress)?.sets.filter(\.isWarmup).isEmpty == true)

    // Reordering shoulder press into Slot 1 adds hero warm-up to shoulder press and removes generated warm-up from floor press.
    #expect(store.moveDraftExercise(from: 1, to: 0))
    let shoulderHero = try #require(store.preview(.shoulderPress))
    #expect(shoulderHero.sets.filter(\.isWarmup) == [SetTarget(load: 15, reps: 8, isWarmup: true)])
    let floorDemoted = try #require(store.preview(.floorPress))
    #expect(floorDemoted.sets.filter(\.isWarmup).isEmpty)
    #expect(floorDemoted.sets.filter { !$0.isWarmup } == pyramidSets)

    // Intentionally saved warm-up on floor press is preserved even after saving, reloading, and moving out of Slot 1.
    let savedWarmupSets = [SetTarget(load: 20, reps: 10, isWarmup: true)] + pyramidSets
    let customWarmupRoutine = SavedRoutine(
        name: "DB Custom Warmup",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(exercise: .floorPress, sets: savedWarmupSets),
            SavedRoutineLift(exercise: .shoulderPress, sets: shoulderSets)
        ]
    )
    let customAdapt = try #require(store.adaptRoutine(customWarmupRoutine, mode: .exact))
    #expect(store.applyRoutine(customAdapt))
    #expect(store.saveCurrentDraftAsRoutine(name: "DB Custom Warmup Copy", defaultMode: .exact))
    let customCopy = try #require(store.savedRoutines.first { $0.name == "DB Custom Warmup Copy" })
    let customCopyAdapt = try #require(store.adaptRoutine(customCopy, mode: .exact))
    #expect(store.applyRoutine(customCopyAdapt))
    #expect(store.moveDraftExercise(from: 1, to: 0))
    #expect(store.preview(.floorPress)?.sets.filter(\.isWarmup) == [SetTarget(load: 20, reps: 10, isWarmup: true)])
    store.start()
    #expect(store.log.active?.plan.lifts.first { $0.exercise == .floorPress }?.sets.filter(\.isWarmup) == [SetTarget(load: 20, reps: 10, isWarmup: true)])
    store.end()

    // Save -> reload -> reorder -> start round trip for auto-generated hero warm-up across all three reload modes.
    let roundTripAdapt = try #require(store.adaptRoutine(routine, mode: .exact))
    #expect(store.applyRoutine(roundTripAdapt))
    #expect(store.saveCurrentDraftAsRoutine(name: "Saved DB Draft", defaultMode: .exact))
    let savedDraft = try #require(store.savedRoutines.first { $0.name == "Saved DB Draft" })
    #expect(savedDraft.lifts[0].sets.filter(\.isWarmup).isEmpty)

    for mode in RoutineReloadMode.allCases {
        let reloaded = try #require(store.adaptRoutine(savedDraft, mode: mode))
        #expect(reloaded.lifts[0].sets.filter(\.isWarmup).count == 1, "Expected regenerated warmup on reload in mode \(mode)")
        #expect(store.applyRoutine(reloaded))
        if store.loads[.floorPress] == nil { store.useWeights([.floorPress: 40]) }
        if store.loads[.shoulderPress] == nil { store.useWeights([.shoulderPress: 25]) }
        #expect(store.moveDraftExercise(from: 1, to: 0))
        #expect(store.preview(.shoulderPress)?.sets.filter(\.isWarmup).count == 1, "Expected Slot 1 warmup in mode \(mode)")
        #expect(store.preview(.floorPress)?.sets.filter(\.isWarmup).isEmpty == true, "Expected Slot 2 warmup removed in mode \(mode)")
        store.start()
        let activeShoulder = try #require(store.log.active?.plan.lifts.first { $0.exercise == .shoulderPress })
        let activeFloor = try #require(store.log.active?.plan.lifts.first { $0.exercise == .floorPress })
        #expect(activeShoulder.sets.filter(\.isWarmup).count == 1, "Expected started Slot 1 warmup in mode \(mode)")
        #expect(activeFloor.sets.filter(\.isWarmup).isEmpty, "Expected started Slot 2 warmup absent in mode \(mode)")
        store.end()
    }
}

@Test func barbellOnlyUpperTwentyMinAnchorsBarbellRowFirst() {
    let barbellOnly = Gym(name: "Barbell Only", equipment: [.barbell], unit: .lb)
    let planner = Planner(
        gym: barbellOnly,
        split: .upper,
        minutes: 20,
        preferences: [:],
        recovery: [:],
        anchorHeavyBarbellFirst: true
    )
    let plan = planner.exercises()
    #expect(plan.first == .barbellRow)
    let groups = Set(plan.filter { !$0.isCore }.map(\.muscle.group))
    #expect(groups == [.push, .pull])
}
