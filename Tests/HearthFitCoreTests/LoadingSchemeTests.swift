import Foundation
import Testing
@testable import HearthFitCore

@Test func everyExerciseHasTierAndDefaultScheme() {
    #expect(Exercise.allCases.count == 100)
    for exercise in Exercise.allCases {
        let tier = exercise.tier
        #expect((tier == .heavyCompound) == exercise.heavy)
        #expect(exercise.defaultScheme == (exercise.heavy ? .rampPyramid : .straight))
    }
    #expect(Exercise.benchPress.tier == .heavyCompound)
    #expect(Exercise.backSquat.tier == .heavyCompound)
    #expect(Exercise.deadlift.tier == .heavyCompound)
    #expect(Exercise.overheadPress.tier == .heavyCompound)
    #expect(Exercise.barbellRow.tier == .heavyCompound)
    #expect(Exercise.floorPress.tier == .secondaryCompound)
    #expect(Exercise.pullUp.tier == .secondaryCompound)
    #expect(Exercise.curl.tier == .isolation)
    #expect(Exercise.calfRaise.tier == .isolation)
}

@Test func heavyCompoundsGetAscendingWarmupsUnderAllFourSchemes() throws {
    let full = Gym.starters[0]
    let range = full.bar

    for scheme in LoadingScheme.allCases {
        let working = LoadingSchemeBuilder.workingSets(
            for: .benchPress,
            topLoad: 200,
            in: range,
            scheme: scheme,
            light: false,
            history: []
        )
        let firstWork = try #require(working.first?.load)
        let warmups = LoadingSchemeBuilder.warmups(for: .benchPress, firstWorkingLoad: firstWork, in: range)
        #expect(warmups.count >= 3)
        #expect(warmups.allSatisfy { $0.isWarmup })
        #expect(warmups.allSatisfy { range.contains($0.load) && $0.load < firstWork })
        #expect(zip(warmups.map(\.load), warmups.dropFirst().map(\.load)).allSatisfy(<))
        #expect(working.allSatisfy { range.contains($0.load) && $0.load <= 200 })

        // Verify non-flatness for rampPyramid & topSetBackOff
        if scheme == .rampPyramid {
            #expect(Set(working.map(\.load)).count > 1)
            #expect(zip(working.map(\.load), working.dropFirst().map(\.load)).allSatisfy(<=))
        } else if scheme == .topSetBackOff {
            #expect(working[0].load == 200)
            #expect(working[1].load < 200 && working[1].load == working[2].load)
            #expect(working[1].reps > working[0].reps)
        }
    }
}

@Test func rampAndBackOffRespectExactAndStarterRangesWithZeroViolations() throws {
    var exactDB = Gym(name: "Exact DB", equipment: [.dumbbells, .barbell, .bench, .rack], unit: .lb)
    exactDB.setInventory(try #require(.exact([10, 15, 22.5, 30, 40])), for: .dumbbells)
    exactDB.setInventory(try #require(.exact([45, 75, 115, 135, 185])), for: .barbell)

    for gym in [Gym.starters[0], exactDB] {
        for exercise in [Exercise.benchPress, .floorPress, .curl] {
            let range = try #require(gym.range(for: exercise))
            for idx in 0...range.lastIndex {
                let top = range.load(at: idx)
                for scheme in LoadingScheme.allCases {
                    let work = LoadingSchemeBuilder.workingSets(
                        for: exercise,
                        topLoad: top,
                        in: range,
                        scheme: scheme,
                        light: false,
                        history: []
                    )
                    #expect(!work.isEmpty)
                    #expect(work.allSatisfy { range.contains($0.load) && $0.load <= top + 1e-7 })
                    let minRampIndex = exercise.heavy ? 4 : 1
                    if scheme == .rampPyramid && idx >= minRampIndex {
                        #expect(Set(work.map(\.load)).count > 1)
                    }
                    if scheme == .topSetBackOff && idx >= 1 {
                        #expect(work[0].load == top && work[1].load < top)
                    }
                }
            }
        }
    }
}

@Test func doubleProgressionAddsRepsInsideRangeThenResetsOnLoadIncrease() throws {
    let gym = Gym.starters[0]
    let range = gym.dumbbell

    func session(load: Double, targetReps: Int, completedReps: Int) throws -> TrainingSession {
        let lift = PlannedLift(
            exercise: .curl,
            sets: Array(repeating: SetTarget(load: load, reps: targetReps, isWarmup: false), count: 3)
        )
        let plan = WorkoutPlan(gym: gym, split: .pull, minutes: 30, lifts: [lift], isReplay: true)
        var s = try TrainingSession(plan: plan, startedAt: Date.now.addingTimeInterval(-3600))
        while let pos = s.next {
            try s.record(pos, load: load, reps: completedReps, effort: 2, at: Date.now.addingTimeInterval(-3500))
        }
        try s.finish(at: Date.now.addingTimeInterval(-3000))
        return s
    }

    // No history -> starts at isolation lowerBound (10)
    let start = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 20, in: range, scheme: .doubleProgression, light: false, history: []
    )
    #expect(start.map(\.reps) == [10, 10, 10])

    // Met 10 -> advances to 11
    let stepUp = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 20, in: range, scheme: .doubleProgression, light: false,
        history: [try session(load: 20, targetReps: 10, completedReps: 10)]
    )
    #expect(stepUp.map(\.reps) == [11, 11, 11])

    // Hit upperBound (15) at SAME load -> holds 15 (only resets when topLoad increases)
    let holdAtCap = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 20, in: range, scheme: .doubleProgression, light: false,
        history: [try session(load: 20, targetReps: 15, completedReps: 15)]
    )
    #expect(holdAtCap.map(\.reps) == [15, 15, 15])

    // Load increased (20 -> 25) -> resets to 10
    let heavier = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 25, in: range, scheme: .doubleProgression, light: false,
        history: [try session(load: 20, targetReps: 13, completedReps: 13)]
    )
    #expect(heavier.map(\.reps) == [10, 10, 10])

    // Missed target reps -> holds 12
    let hold = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 20, in: range, scheme: .doubleProgression, light: false,
        history: [try session(load: 20, targetReps: 12, completedReps: 11)]
    )
    #expect(hold.map(\.reps) == [12, 12, 12])
}

@Test func addedWeightValidationAndLoadDisplay() {
    let fullLB = Gym.starters[0]
    let fullKG = Gym(name: "Metric", equipment: Set(Equipment.allCases), unit: .kg)

    #expect(Exercise.pullUp.allowsAddedWeight)
    #expect(Exercise.pushUp.allowsAddedWeight)
    #expect(!Exercise.bandCurl.allowsAddedWeight)
    #expect(!Exercise.benchPress.allowsAddedWeight)

    #expect(fullLB.allowsLoad(0, for: .pushUp))
    #expect(fullLB.allowsLoad(2.5, for: .pushUp))
    #expect(fullLB.allowsLoad(15, for: .pullUp))
    #expect(fullLB.allowsLoad(200, for: .pullUp))
    #expect(!fullLB.allowsLoad(-2.5, for: .pullUp))
    #expect(!fullLB.allowsLoad(3, for: .pullUp))
    #expect(!fullLB.allowsLoad(205, for: .pullUp))

    #expect(fullKG.allowsLoad(0, for: .pullUp))
    #expect(fullKG.allowsLoad(1.25, for: .pullUp))
    #expect(fullKG.allowsLoad(100, for: .pullUp))
    #expect(!fullKG.allowsLoad(101.25, for: .pullUp))

    // Bands remain reps-only
    #expect(fullLB.allowsLoad(0, for: .bandCurl))
    #expect(!fullLB.allowsLoad(5, for: .bandCurl))

    // Load display formatting
    #expect(Exercise.pullUp.loadDisplay(0, unit: .lb) == "Bodyweight")
    #expect(Exercise.pullUp.loadDisplay(15, unit: .lb) == "+15 lb")
    #expect(Exercise.pushUp.loadDisplay(10, unit: .kg) == "+10 kg")
    #expect(Exercise.benchPress.loadDisplay(135, unit: .lb) == "135 lb")
}

@MainActor @Test func crossUnitDoubleProgressionSchemePersistenceAddedWeightAndBandGuard() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let file = LocalLog(url: dir.appending(path: "training.json"))
    let store = WorkoutStore(file: file)

    // Legacy v1 JSON without loadingSchemes decodes cleanly
    let legacyJSON = """
    {
      "version": 1,
      "gyms": [
        {
          "id": "11111111-1111-1111-1111-111111111111",
          "name": "Full gym",
          "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
          "unit": "lb",
          "bar": { "minimum": 45, "increment": 5, "maximum": 315 },
          "dumbbell": { "minimum": 5, "increment": 5, "maximum": 50 }
        }
      ],
      "selectedGymID": "11111111-1111-1111-1111-111111111111",
      "defaultSplit": "Full body",
      "minutes": 30,
      "preferences": [],
      "weeklyGoal": ["Push", 12, "Pull", 12, "Legs", 12],
      "history": []
    }
    """
    let legacy = try LocalLog.decode(Data(legacyJSON.utf8))
    #expect(legacy.isValid && legacy.loadingSchemes == nil)
    #expect(legacy.loadingScheme(for: .benchPress) == .rampPyramid)

    // setLoadingScheme persists across LocalLog reload & JSON export/import round-trip
    let full = Gym.starters[0]
    #expect(store.choose(full))
    #expect(store.setLoadingScheme(.topSetBackOff, for: .benchPress))
    #expect(store.setLoadingScheme(.doubleProgression, for: .curl))
    let reloaded = try file.load()
    #expect(reloaded.loadingScheme(for: .benchPress) == .topSetBackOff)
    #expect(reloaded.loadingScheme(for: .curl) == .doubleProgression)

    let exportPreview = try LogImportPreview.inspect(try Data(contentsOf: file.url))
    #expect(exportPreview.log.loadingScheme(for: .benchPress) == .topSetBackOff)

    // Starting a workout with .topSetBackOff on .benchPress produces ascending warm-ups + heaviest first + lighter back-offs
    let benchLift = try PlannedLift.build(
        .benchPress,
        in: full,
        topLoad: 200,
        light: false,
        scheme: .topSetBackOff,
        history: []
    )
    let warmups = benchLift.sets.filter(\.isWarmup)
    let work = benchLift.sets.filter { !$0.isWarmup }
    #expect(warmups.count >= 3)
    #expect(zip(warmups.map(\.load), warmups.dropFirst().map(\.load)).allSatisfy(<))
    #expect(work.count == 3 && work[0].load == 200)
    #expect(work[1].load < 200 && work[1].load == work[2].load && work[1].reps > work[0].reps)

    // Cross-unit Double Progression: 100 kg history is NOT treated as 100 lb
    let kgGym = Gym(name: "KG Gym", equipment: [.barbell, .bench, .rack], unit: .kg)
    let kgLift = try PlannedLift.build(.benchPress, in: kgGym, topLoad: 100, light: false, scheme: .doubleProgression)
    let kgPlan = WorkoutPlan(gym: kgGym, split: .push, minutes: 30, lifts: [kgLift], isReplay: true)
    var kgSession = try TrainingSession(plan: kgPlan, startedAt: Date.now.addingTimeInterval(-3600))
    while let pos = kgSession.next {
        let t = kgPlan.lifts[pos.lift].sets[pos.set]
        try kgSession.record(pos, load: t.load, reps: 7, effort: 2, at: Date.now.addingTimeInterval(-3500))
    }
    try kgSession.finish(at: Date.now.addingTimeInterval(-3000))

    let lbSets = LoadingSchemeBuilder.workingSets(
        for: .benchPress, topLoad: 100, in: full.bar, scheme: .doubleProgression,
        light: false, history: [kgSession], unit: .lb
    )
    // 100 kg = 220.46 lb != 100 lb -> resets to lowerBound (5) instead of advancing from 7 -> 8
    #expect(lbSets.map(\.reps) == [5, 5, 5])

    // Added-weight bodyweight logging (+15 lb push-up, +25 lb pull-up) validates through record, reload, import & CSV
    let pullUpPlan = WorkoutPlan(
        gym: full,
        split: .full,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10), SetTarget(load: 0, reps: 10)]),
            PlannedLift(exercise: .pullUp, sets: [SetTarget(load: 0, reps: 8)])
        ],
        isReplay: true
    )
    let t0 = Date.now.addingTimeInterval(-120)
    #expect(store.save { try $0.begin(pullUpPlan, at: t0) })
    let p0 = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(p0, load: 0, reps: 10, effort: 2, at: t0.addingTimeInterval(10)) })
    let p1 = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(p1, load: 15, reps: 10, effort: 1, at: t0.addingTimeInterval(20)) })
    let p2 = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(p2, load: 25, reps: 8, effort: 1, at: t0.addingTimeInterval(30)) })
    #expect(store.save { try $0.end(at: t0.addingTimeInterval(60)) })

    let reloadedBW = try file.load()
    #expect(reloadedBW.history.first?.completed.map(\.actual.load) == [0, 15, 25])
    let bwImport = try LogImportPreview.inspect(try Data(contentsOf: file.url))
    #expect(bwImport.log.history.first?.completed.map(\.actual.load) == [0, 15, 25])

    let csv = CSVExporter.export(reloadedBW)
    #expect(csv.contains(",Push-up,working,0,lb,10,2"))
    #expect(csv.contains(",Push-up,working,15,lb,10,1"))
    #expect(csv.contains(",Pull-up,working,25,lb,8,1"))

    // Resistance band rejects added weight with TrainingError.invalidLoad
    let bandPlan = WorkoutPlan(
        gym: full,
        split: .pull,
        minutes: 30,
        lifts: [PlannedLift(exercise: .bandCurl, sets: [SetTarget(load: 0, reps: 12)])],
        isReplay: true
    )
    var bandSession = try TrainingSession(plan: bandPlan, startedAt: .now)
    let bandPos = try #require(bandSession.next)
    #expect(throws: TrainingError.invalidLoad) {
        try bandSession.record(bandPos, load: 5, reps: 12, effort: 2, at: .now)
    }
}

@MainActor @Test func milestoneFourRegressionsH1H2H3M1M2M3M4L2AndOnboardingReset() throws {
    let full = Gym.starters[0]
    let bwLB = Gym.starters[2]
    let bwKG = Gym(name: "BW Metric", equipment: [], unit: .kg)
    let now = Date.now

    // L2: Strict zero bounds
    #expect(!bwLB.allowsAddedWeight(-1e-8))
    #expect(!full.allowsLoad(1e-8, for: .bandCurl))
    #expect(full.allowsLoad(0, for: .bandCurl))

    // M2: Added-weight ladder produces real steps for ramp & topSetBackOff, bands stay reps-only
    let bwRamp = LoadingSchemeBuilder.workingSets(
        for: .pushUp, topLoad: 15, in: nil, scheme: .rampPyramid, light: false, history: [], unit: .lb
    )
    #expect(bwRamp.map(\.load) == [10, 12.5, 15])
    #expect(bwRamp.map(\.reps) == [10, 8, 6])

    let bwTopBack = LoadingSchemeBuilder.workingSets(
        for: .pushUp, topLoad: 15, in: nil, scheme: .topSetBackOff, light: false, history: [], unit: .lb
    )
    #expect(bwTopBack.map(\.load) == [15, 12.5, 12.5])
    #expect(bwTopBack.map(\.reps) == [6, 8, 8])

    let bandRamp = LoadingSchemeBuilder.workingSets(
        for: .bandCurl, topLoad: 15, in: nil, scheme: .rampPyramid, light: false, history: [], unit: .lb
    )
    #expect(bandRamp.allSatisfy { $0.load == 0 })

    // M1: Unweighted Double Progression uses repRange(for:) consistently (isolation 10...15, secondary 8...12)
    let bwIsoDP = LoadingSchemeBuilder.workingSets(
        for: .calfRaise, topLoad: 0, in: nil, scheme: .doubleProgression, light: false, history: [], unit: .lb
    )
    #expect(bwIsoDP.map(\.reps) == [10, 10, 10])
    let bwSecDP = LoadingSchemeBuilder.workingSets(
        for: .pushUp, topLoad: 0, in: nil, scheme: .doubleProgression, light: false, history: [], unit: .lb
    )
    #expect(bwSecDP.map(\.reps) == [8, 8, 8])

    // H1: Completing prescribed scheme targets is NEVER treated as missed reps
    func recordScheme(_ ex: Exercise, scheme: LoadingScheme, top: Double) throws -> TrainingLog {
        var log = TrainingLog()
        try log.saveGym(full)
        log.setLoadingScheme(scheme, for: ex)
        let lift = try PlannedLift.build(ex, in: full, topLoad: top, light: false, scheme: scheme)
        let plan = WorkoutPlan(gym: full, split: .push, minutes: 30, lifts: [lift], isReplay: true)
        try log.begin(plan, at: now.addingTimeInterval(-3600))
        while let pos = log.active?.next {
            let t = plan.lifts[pos.lift].sets[pos.set]
            try log.record(pos, load: t.load, reps: t.reps, effort: 2, at: now.addingTimeInterval(-3500))
        }
        try log.end(at: now.addingTimeInterval(-3000))
        return log
    }
    let dpLog = try recordScheme(.floorPress, scheme: .doubleProgression, top: 30)
    #expect(try #require(dpLog.suggestion(for: .floorPress, in: full, at: now)).change == .repeatLoad)
    let rampLog = try recordScheme(.floorPress, scheme: .rampPyramid, top: 20)
    #expect(try #require(rampLog.suggestion(for: .floorPress, in: full, at: now)).change == .repeatLoad)
    let tbLog = try recordScheme(.floorPress, scheme: .topSetBackOff, top: 30)
    #expect(try #require(tbLog.suggestion(for: .floorPress, in: full, at: now)).change == .repeatLoad)

    // M3: PlannedLift.retarget preserves .topSetBackOff drop when updating top load
    let tbLift = try PlannedLift.build(.floorPress, in: full, topLoad: 30, light: false, scheme: .topSetBackOff)
    let retargeted = PlannedLift.retarget(tbLift.sets, for: .floorPress, to: 40, in: full)
    #expect(retargeted[0].load == 40)
    #expect(retargeted[1].load < 40 && retargeted[1].load == retargeted[2].load)

    // H2: Added-weight bodyweight survives replay (same-unit & cross-unit), Match unit guard, and history suggestion
    var bwLog = TrainingLog()
    try bwLog.saveGym(bwLB)
    let pushPlan = WorkoutPlan(
        gym: bwLB,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 15, reps: 10)])],
        isReplay: true
    )
    try bwLog.begin(pushPlan, at: now.addingTimeInterval(-600))
    try bwLog.record(try #require(bwLog.active?.next), load: 15, reps: 10, effort: 2, at: now.addingTimeInterval(-540))
    try bwLog.end(at: now.addingTimeInterval(-300))
    let bwSession = try #require(bwLog.history.first)

    let sameUnitReplay = SessionReplay(session: bwSession, gym: bwLB, preferences: [:])
    #expect(sameUnitReplay.loads[.pushUp] == 15)
    let crossUnitReplay = SessionReplay(session: bwSession, gym: bwKG, preferences: [:])
    let crossLoad = try #require(crossUnitReplay.loads[.pushUp])
    #expect(crossLoad > 0 && crossLoad < 15 && bwKG.allowsAddedWeight(crossLoad))

    let lbNextPlan = WorkoutPlan(gym: bwLB, split: .push, minutes: 30, lifts: pushPlan.lifts, isReplay: true)
    let lbNextSession = try TrainingSession(plan: lbNextPlan, startedAt: now)
    #expect(bwLog.previousWorkSet(for: lbNextSession)?.canMatch == true)

    let kgNextPlan = WorkoutPlan(gym: bwKG, split: .push, minutes: 30, lifts: pushPlan.lifts, isReplay: true)
    let kgNextSession = try TrainingSession(plan: kgNextPlan, startedAt: now)
    #expect(bwLog.previousWorkSet(for: kgNextSession)?.canMatch == false)

    let bwSuggest = try #require(bwLog.suggestion(for: .pushUp, in: bwLB, at: now))
    #expect(bwSuggest.load == 15)

    // H3 & M4: Saved routine preserves +15 lb in all 3 modes & rejects invalid +3 lb push-up / band curl
    let bwRoutine = SavedRoutine(
        name: "Weighted Push",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 15, reps: 10)])]
    )
    #expect(bwRoutine.isValid)
    for mode in RoutineReloadMode.allCases {
        let adapted = RoutineAdapter.adapt(bwRoutine, to: bwLB, log: TrainingLog(), mode: mode)
        #expect(adapted.lifts[0].topLoad == 15)
        #expect(adapted.loads[.pushUp] == 15)
        #expect(adapted.lifts[0].sets.first?.load == 15)
    }

    let badAddedRoutine = SavedRoutine(
        name: "Bad Push",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 3, reps: 10)])]
    )
    #expect(!badAddedRoutine.isValid)

    let badBandRoutine = SavedRoutine(
        name: "Bad Band",
        split: .pull,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .bandCurl, sets: [SetTarget(load: 3, reps: 12)])]
    )
    #expect(!badBandRoutine.isValid)

    // Onboarding reset: replayOnboarding keeps history/routines; resetAllLocalData wipes everything; both blocked when active
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "onboarding.json")))
    #expect(store.choose(bwLB))
    #expect(store.saveCurrentDraftAsRoutine(name: "Keep Routine"))
    store.start()
    let activePos = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(activePos, load: 0, reps: 10, effort: 2, at: .now) })
    // Blocked while active
    #expect(!store.replayOnboarding())
    #expect(!store.resetAllLocalData())
    store.end()
    #expect(store.log.history.count == 1)

    #expect(store.replayOnboarding())
    #expect(store.log.selectedGymID == nil)
    #expect(store.log.history.count == 1)
    #expect(store.savedRoutines.count == 1)

    #expect(store.resetAllLocalData())
    #expect(store.log.selectedGymID == nil)
    #expect(store.log.history.isEmpty)
    #expect(store.savedRoutines.isEmpty)
}

@MainActor @Test func milestoneFourV3MixedLoadBackOffConversionAndPreviewSync() throws {
    let now = Date.now

    // (a) Mixed-load double progression: 100, 75, 75 lb x 8 on heavy bench (repRange 5...8)
    //     for 2 consecutive sessions must NOT progress to 105 lb.
    var barbellGym = Gym(
        name: "Barbell",
        equipment: [.barbell, .rack, .bench],
        unit: .lb
    )
    barbellGym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 225), for: .barbell)
    var dpLog = TrainingLog()
    try dpLog.saveGym(barbellGym)
    dpLog.setLoadingScheme(.doubleProgression, for: .benchPress)
    let mixedSets = [
        SetTarget(load: 100, reps: 8),
        SetTarget(load: 75, reps: 8),
        SetTarget(load: 75, reps: 8),
    ]
    let mixedPlan = WorkoutPlan(
        gym: barbellGym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: mixedSets)],
        isReplay: true
    )
    for offset in [-7200.0, -3600.0] {
        try dpLog.begin(mixedPlan, at: now.addingTimeInterval(offset))
        while let pos = dpLog.active?.next {
            let t = mixedPlan.lifts[pos.lift].sets[pos.set]
            try dpLog.record(pos, load: t.load, reps: t.reps, effort: 2, at: now.addingTimeInterval(offset + 60))
        }
        try dpLog.end(at: now.addingTimeInterval(offset + 300))
    }
    let mixedSuggestion = try #require(dpLog.suggestion(for: .benchPress, in: barbellGym, at: now))
    #expect(mixedSuggestion.change == .repeatLoad)
    #expect(mixedSuggestion.load == 100)

    // (b) Saved +15, +12.5, +12.5 lb push-ups adapt to 6.25, 5, 5 kg across ALL 3 reload modes.
    let bwKG = Gym(name: "BW KG", equipment: [], unit: .kg)
    let addedBackOffRoutine = SavedRoutine(
        name: "Push Back-Off",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(
                exercise: .pushUp,
                sets: [
                    SetTarget(load: 15, reps: 6),
                    SetTarget(load: 12.5, reps: 8),
                    SetTarget(load: 12.5, reps: 8),
                ]
            )
        ]
    )
    #expect(addedBackOffRoutine.isValid)
    for mode in RoutineReloadMode.allCases {
        let adapted = RoutineAdapter.adapt(addedBackOffRoutine, to: bwKG, log: TrainingLog(), mode: mode)
        #expect(adapted.lifts[0].sets.map(\.load) == [6.25, 5.0, 5.0])
    }

    // (c) setLoadingScheme refreshes store.suggestions and preview(_:topLoad:) matches preview(_:).
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "v3-sync.json")))
    #expect(store.choose(barbellGym))
    store.useWeights([.benchPress: 100])
    store.setLoadingScheme(.topSetBackOff, for: .benchPress)
    let committed = try #require(store.preview(.benchPress))
    let overridden = try #require(store.preview(.benchPress, topLoad: 100))
    #expect(overridden == committed)
    // Verify store.suggestions immediately refreshes when switching scheme:
    // 2 sessions of 100 x 7 against 100 x 5 target: roomToAdd is true (.straight -> .progress 105),
    // but hitUpperBound (8 for heavyCompound) is false (.doubleProgression -> .repeatLoad 100).
    var switchLog = TrainingLog()
    try switchLog.saveGym(barbellGym)
    switchLog.setLoadingScheme(.straight, for: .benchPress)
    let fiveRepPlan = WorkoutPlan(
        gym: barbellGym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: Array(repeating: SetTarget(load: 100, reps: 5), count: 3))],
        isReplay: true
    )
    for offset in [-7200.0, -3600.0] {
        try switchLog.begin(fiveRepPlan, at: now.addingTimeInterval(offset))
        while let pos = switchLog.active?.next {
            try switchLog.record(pos, load: 100, reps: 7, effort: 2, at: now.addingTimeInterval(offset + 60))
        }
        try switchLog.end(at: now.addingTimeInterval(offset + 300))
    }
    #expect(store.save { $0 = switchLog; $0.selectedGymID = barbellGym.id })
    store.setLoadingScheme(.straight, for: .benchPress)
    #expect(store.suggestions[.benchPress]?.change == .progress)
    #expect(store.suggestions[.benchPress]?.load == 105)
    store.setLoadingScheme(.doubleProgression, for: .benchPress)
    #expect(store.suggestions[.benchPress]?.change == .repeatLoad)
    #expect(store.suggestions[.benchPress]?.load == 100)
}
