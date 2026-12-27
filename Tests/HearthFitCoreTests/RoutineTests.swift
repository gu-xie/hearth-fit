import Foundation
import Testing
@testable import HearthFitCore

@Test func savedRoutineFactoriesValidationAndCodableRoundTrip() throws {
    let full = Gym.starters[0]
    let bench = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 95, reps: 12, isWarmup: false),
            SetTarget(load: 105, reps: 10, isWarmup: false),
            SetTarget(load: 115, reps: 8, isWarmup: false)
        ]
    )
    let curl = PlannedLift(
        exercise: .curl,
        sets: [
            SetTarget(load: 20, reps: 12, isWarmup: false),
            SetTarget(load: 20, reps: 10, isWarmup: false),
            SetTarget(load: 20, reps: 8, isWarmup: false)
        ]
    )
    let routine = SavedRoutine.from(
        name: "  Upper Favorites  ",
        lifts: [bench, curl],
        gym: full,
        split: .upper,
        minutes: 45,
        pinned: [.benchPress],
        defaultMode: .updateWeights
    )
    #expect(routine.isValid)
    #expect(routine.name == "Upper Favorites")
    #expect(routine.lifts[0].pinned && !routine.lifts[1].pinned)
    #expect(routine.lifts[0].topLoad == 115)

    let data = try JSONEncoder().encode(routine)
    let decoded = try JSONDecoder().decode(SavedRoutine.self, from: data)
    #expect(decoded == routine)

    // Validation catches blank name, overlong name, bad duration, duplicate lifts, empty sets
    var bad = routine
    bad.name = "   "
    #expect(!bad.isValid)
    bad = routine
    bad.name = String(repeating: "a", count: SavedRoutine.nameLimit + 1)
    #expect(!bad.isValid)
    bad = routine
    bad.minutes = 37
    #expect(!bad.isValid)
    bad = routine
    bad.lifts.append(SavedRoutineLift(exercise: .benchPress, sets: bench.sets))
    #expect(!bad.isValid)
    bad = routine
    bad.lifts[0].sets = [SetTarget(load: 45, reps: 10, isWarmup: true)]
    #expect(!bad.isValid)
    bad = routine
    bad.lifts[0].sets = [SetTarget(load: -5, reps: 10, isWarmup: false)]
    #expect(!bad.isValid)

    // Factory from completed TrainingSession keeps only performed lifts & exact varied reps
    let plan = WorkoutPlan(gym: full, split: .upper, minutes: 45, lifts: [bench, curl])
    var session = try TrainingSession(plan: plan, startedAt: Date(timeIntervalSince1970: 1_750_000_000))
    for _ in 0..<bench.sets.count {
        let pos = try #require(session.next)
        let target = plan.lifts[pos.lift].sets[pos.set]
        try session.record(pos, load: target.load, reps: target.reps, effort: 2, at: session.startedAt)
    }
    try session.finish(at: session.startedAt.addingTimeInterval(900))
    let fromSession = SavedRoutine.from(name: "From session", session: session, pinned: [.benchPress])
    #expect(fromSession.isValid)
    #expect(fromSession.lifts.count == 1)
    #expect(fromSession.lifts[0].exercise == .benchPress)
    #expect(fromSession.lifts[0].workingSets.map(\.reps) == [12, 10, 8])
}

@Test func reloadModesPreserveVariedRepsAndRespectExactUpdateAndAdaptSemantics() throws {
    let full = Gym.starters[0]
    let varied = SavedRoutineLift(
        exercise: .curl,
        pinned: true,
        sets: [
            SetTarget(load: 20, reps: 12, isWarmup: false),
            SetTarget(load: 20, reps: 10, isWarmup: false),
            SetTarget(load: 20, reps: 8, isWarmup: false)
        ]
    )
    let heavy = SavedRoutineLift(
        exercise: .benchPress,
        pinned: false,
        sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 95, reps: 5, isWarmup: false),
            SetTarget(load: 105, reps: 4, isWarmup: false),
            SetTarget(load: 115, reps: 3, isWarmup: false)
        ]
    )
    let routine = SavedRoutine(
        name: "Push & Arms",
        split: .upper,
        minutes: 45,
        unit: .lb,
        sourceGymName: "Full gym",
        defaultMode: .updateWeights,
        lifts: [heavy, varied]
    )

    // Show 25 lb for the full 12 reps requested at the top of this saved template.
    var log = TrainingLog()
    try log.saveGym(full)
    let when = Date.now.addingTimeInterval(-3600)
    let curlPlan = try Planner(gym: full, split: .pull, minutes: 30, preferences: [:], recovery: [:])
        .makePlan(exercises: [.curl], loads: [.curl: 25])
    try log.begin(curlPlan, at: when)
    while let pos = log.active?.next {
        let target = curlPlan.lifts[pos.lift].sets[pos.set]
        try log.record(pos, load: 25, reps: max(12, target.reps), effort: 2, at: when.addingTimeInterval(30))
    }
    try log.end(at: when.addingTimeInterval(300))

    // .exact keeps saved 20 lb and [12, 10, 8] reps verbatim
    let exact = RoutineAdapter.adapt(routine, to: full, log: log, mode: .exact)
    #expect(!exact.hasChanges)
    #expect(exact.lifts[1].topLoad == 20)
    #expect(exact.lifts[1].sets.map(\.reps) == [12, 10, 8])
    #expect(exact.lifts[0].sets == heavy.sets)
    #expect(exact.lifts[0].topLoad == 115)

    // .updateWeights refreshes curl to 25 lb while preserving [12, 10, 8] varied reps
    let updated = RoutineAdapter.adapt(routine, to: full, log: log, mode: .updateWeights)
    let updatedCurl = updated.lifts[1]
    #expect(updatedCurl.topLoad == 25)
    #expect(updatedCurl.sets.map(\.reps) == [12, 10, 8])
    #expect(updatedCurl.sets.allSatisfy { $0.load == 25 })
    if case .keptWeightUpdated(let reason) = updatedCurl.change {
        #expect(reason.contains("25 lb"))
    } else {
        Issue.record("Expected weight update on curl")
    }

    // Switching to single-dumbbell hotel gym:
    // - .exact omits both lifts with specific reasons & offers alternatives
    // - .adapt substitutes both lifts with single-DB/bodyweight options and keeps routine untouched
    var hotel = Gym(name: "Hotel", equipment: [.dumbbells])
    hotel.singleDumbbell = true
    let snapshot = routine

    let exactHotel = RoutineAdapter.adapt(routine, to: hotel, log: log, mode: .exact)
    #expect(exactHotel.omittedCount == 2)
    #expect(!exactHotel.canApply)
    #expect(exactHotel.lifts[0].change.reason?.contains("barbell") == true)
    #expect(exactHotel.lifts[0].change.reason?.contains("Hotel") == true)
    #expect(exactHotel.lifts[1].change.reason?.contains("one dumbbell") == true)
    #expect(!exactHotel.lifts[0].alternatives.isEmpty)

    let adaptedHotel = RoutineAdapter.adapt(routine, to: hotel, log: log, mode: .adapt)
    #expect(adaptedHotel.canApply)
    #expect(adaptedHotel.substitutedCount == 2)
    #expect(adaptedHotel.omittedCount == 0)
    #expect(adaptedHotel.plannedLifts.allSatisfy { hotel.supports($0.exercise) })
    #expect(adaptedHotel.lifts.allSatisfy { lift in
        lift.sets.allSatisfy { set in
            hotel.range(for: lift.exercise!)?.contains(set.load) ?? (set.load == 0)
        }
    })
    #expect(routine == snapshot) // Byte-for-byte untouched
}

@Test func crossUnitConversionExclusionsPinnedPriorityAndOverrides() throws {
    let fullLB = Gym.starters[0]
    var fullKG = Gym(name: "Metric Gym", equipment: Set(Equipment.allCases), unit: .kg)
    fullKG.setInventory(try #require(.exact([20, 40, 60])), for: .barbell)

    let routine = SavedRoutine(
        name: "Press Day",
        split: .push,
        minutes: 30,
        unit: .lb,
        sourceGymName: "Full gym",
        defaultMode: .exact,
        lifts: [
            SavedRoutineLift(
                exercise: .floorPress,
                pinned: false,
                sets: [SetTarget(load: 30, reps: 10, isWarmup: false)]
            ),
            SavedRoutineLift(
                exercise: .benchPress,
                pinned: true,
                sets: [
                    SetTarget(load: 45, reps: 10, isWarmup: true),
                    SetTarget(load: 100, reps: 5, isWarmup: false)
                ]
            )
        ]
    )

    // Cross-unit exact rounds down to valid kg list without exceeding max or going off-increment
    let converted = RoutineAdapter.adapt(routine, to: fullKG, log: TrainingLog(), mode: .exact)
    let metricBench = converted.lifts[1]
    #expect(metricBench.topLoad == 40) // 100 lb = 45.36 kg -> snaps down to 40 kg
    #expect(metricBench.sets.allSatisfy { fullKG.bar.contains($0.load) && $0.load <= 40 })
    #expect(metricBench.change.reason?.contains("Converted") == true)

    // Exclusion prevents benchPress from appearing even if pinned, and gives exact reason
    var log = TrainingLog()
    try log.setPreference(.excluded, for: .benchPress, note: "Shoulder")
    let adapted = RoutineAdapter.adapt(routine, to: fullLB, log: log, mode: .adapt)
    #expect(adapted.lifts[0].exercise == .floorPress) // Substitution must NOT steal unpinned eligible lift
    #expect(adapted.lifts[1].exercise != .benchPress)
    #expect(adapted.lifts[1].change.reason?.contains("excluded") == true)
    #expect(Set(adapted.plannedLifts.map(\.exercise)).count == adapted.plannedLifts.count)

    // Valid override swaps floorPress -> machineChestPress; invalid override (excluded benchPress) is ignored
    let overridden = RoutineAdapter.adapt(
        routine,
        to: fullLB,
        log: log,
        mode: .exact,
        overrides: [
            routine.lifts[0].id: .machineChestPress,
            routine.lifts[1].id: .benchPress // excluded -> must be ignored!
        ]
    )
    #expect(overridden.lifts[0].exercise == .machineChestPress)
    #expect(overridden.lifts[1].exercise == nil) // omitted safely in .exact mode
}

@Test func belowGymMinimumNeverRoundsUpAndRequiresReview() throws {
    var heavyGym = Gym(name: "Heavy Stacks", equipment: [.legPressMachine], unit: .lb)
    heavyGym.setInventory(try #require(.exact([90, 140, 180])), for: .legPressMachine)

    let routine = SavedRoutine(
        name: "Light Leg Press",
        split: .legs,
        minutes: 20,
        unit: .lb,
        lifts: [
            SavedRoutineLift(
                exercise: .legPress,
                sets: [SetTarget(load: 45, reps: 10, isWarmup: false)]
            )
        ]
    )

    let exact = RoutineAdapter.adapt(routine, to: heavyGym, log: TrainingLog(), mode: .exact)
    let lift = exact.lifts[0]
    #expect(lift.needsWeightReview)
    #expect(lift.topLoad == nil)
    #expect(exact.loads.isEmpty) // never auto-confirm a forced minimum!
    #expect(lift.change.reason?.contains("minimum") == true)
    // Preview set remains strictly on-inventory
    #expect(lift.sets.allSatisfy { heavyGym.range(for: .legPress)?.contains($0.load) == true })
}

@Test func randomizedAdaptationsNeverViolateEquipmentExclusionsOrIncrements() throws {
    struct SeededRNG: RandomNumberGenerator {
        var state: UInt64
        mutating func next() -> UInt64 {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return state
        }
    }

    var singleDB = Gym(name: "One DB", equipment: [.dumbbells, .bench], unit: .lb)
    singleDB.singleDumbbell = true
    singleDB.setInventory(try #require(.exact([15, 22.5, 30])), for: .dumbbells)

    var exactBar = Gym(name: "Garage", equipment: [.barbell, .bench, .rack, .kettlebell], unit: .kg)
    exactBar.setInventory(try #require(.exact([20, 30, 42.5, 60])), for: .barbell)
    exactBar.setInventory(try #require(.exact([12, 20, 24])), for: .kettlebell)

    let bandOnly = Gym(name: "Band", equipment: [.resistanceBand], unit: .lb)
    let machines = Gym(
        name: "Machines",
        equipment: [.lowCable, .highCable, .chestPressMachine, .latPulldownMachine,
                    .rowMachine, .legPressMachine, .legExtensionMachine, .legCurlMachine],
        unit: .lb
    )

    let allGyms = Gym.starters + [singleDB, exactBar, bandOnly, machines]
    var rng = SeededRNG(state: 0xBEEF_2026)

    for sourceGym in allGyms {
        let planner = Planner(gym: sourceGym, split: .full, minutes: 45, preferences: [:], recovery: [:])
        let picks = planner.exercises(variation: Int(rng.next() % 5))
        guard !picks.isEmpty else { continue }
        let planned = picks.map { ex -> PlannedLift in
            let load: Double? = sourceGym.range(for: ex).map { range in
                range.load(at: Int(rng.next() % UInt64(range.lastIndex + 1)))
            }
            return (try? PlannedLift.build(ex, in: sourceGym, topLoad: load, light: false))
                ?? PlannedLift(exercise: ex, sets: [SetTarget(load: load ?? 0, reps: 10)])
        }
        let routine = SavedRoutine.from(
            name: "Seeded \(sourceGym.name)",
            lifts: planned,
            gym: sourceGym,
            split: .full,
            minutes: 45,
            pinned: Set(picks.prefix(1))
        )
        let originalCopy = routine

        for targetGym in allGyms {
            var log = TrainingLog()
            try log.saveGym(targetGym)
            for ex in Exercise.allCases where rng.next() % 8 == 0 {
                log.preferences[ex] = .excluded
            }
            for mode in RoutineReloadMode.allCases {
                let adapted = RoutineAdapter.adapt(routine, to: targetGym, log: log, mode: mode)
                #expect(routine == originalCopy)
                let chosen = adapted.plannedLifts.map(\.exercise)
                #expect(Set(chosen).count == chosen.count)
                for lift in adapted.lifts {
                    if let ex = lift.exercise {
                        #expect(targetGym.supports(ex))
                        #expect(log.preferences[ex] != .excluded)
                        #expect(!lift.sets.isEmpty)
                        for set in lift.sets {
                            if let range = targetGym.range(for: ex) {
                                #expect(range.contains(set.load))
                                #expect(set.load <= range.maximum + 1e-7)
                                #expect(set.load >= range.minimum - 1e-7)
                            } else {
                                #expect(set.load == 0)
                            }
                        }
                        if let confirmed = lift.topLoad {
                            #expect(targetGym.range(for: ex)?.contains(confirmed) == true)
                        }
                    } else {
                        #expect(lift.change.reason != nil)
                    }
                    for alt in lift.alternatives {
                        #expect(targetGym.supports(alt))
                        #expect(log.preferences[alt] != .excluded)
                    }
                }
            }
        }
    }
}

@Test func legacyLogWithoutRoutinesDecodesAndExportExcludesHealthImports() throws {
    let gymID = "11111111-1111-1111-1111-111111111111"
    let legacyJSON = """
    {
      "version": 1,
      "gyms": [
        {
          "id": "\(gymID)",
          "name": "Home",
          "equipment": ["dumbbells"],
          "unit": "lb",
          "bar": { "minimum": 45, "increment": 5, "maximum": 315 },
          "dumbbell": { "minimum": 5, "increment": 5, "maximum": 50 }
        }
      ],
      "selectedGymID": "\(gymID)",
      "defaultSplit": "Full body",
      "minutes": 30,
      "preferences": [],
      "weeklyGoal": ["Push", 12, "Pull", 12, "Legs", 12],
      "history": []
    }
    """
    var log = try LocalLog.decode(Data(legacyJSON.utf8))
    #expect(log.isValid)
    #expect(log.routines == nil)
    #expect(log.savedRoutines.isEmpty)

    let routine = SavedRoutine(
        name: "Export Check",
        split: .pull,
        minutes: 30,
        unit: .lb,
        sourceGymName: "Home",
        lifts: [SavedRoutineLift(exercise: .curl, sets: [SetTarget(load: 20, reps: 10)])]
    )
    try log.saveRoutine(routine)
    #expect(log.isValid)

    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let file = LocalLog(url: dir.appending(path: "training.json"))
    try file.save(log)
    let raw = try Data(contentsOf: file.url)
    let text = String(decoding: raw, as: UTF8.self)
    #expect(text.contains("Export Check"))
    #expect(!text.contains("healthWorkouts"))
    #expect(!text.contains("HealthWorkout"))
    #expect(!text.contains("Running"))
    let reloaded = try file.load()
    #expect(reloaded.savedRoutines == [routine])
}

@MainActor @Test func workoutStoreRoutineCRUDAdaptationAndNonDestructiveLifecycle() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    var clock = Date.now
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "training.json")), now: { clock })

    var full = Gym.starters[0]
    let home = Gym.starters[1]
    #expect(store.choose(full))

    // Configure PPL at Legs with paused Upper/Lower at Lower
    #expect(store.chooseMethod(.upperLower))
    #expect(store.save { $0.defaultSplit = .lower })
    #expect(store.chooseMethod(.pushPullLegs))
    #expect(store.save { $0.defaultSplit = .legs })
    store.switchTo(.legs)
    let initialSplit = store.log.defaultSplit
    let initialPaused = store.log.pausedDays

    // Save current draft as routine, rename/update, and delete
    #expect(store.saveCurrentDraftAsRoutine(name: "Draft Leg Day", pinned: Set(store.exercises.prefix(1))))
    var draftRoutine = try #require(store.savedRoutines.first)
    #expect(draftRoutine.name == "Draft Leg Day")
    draftRoutine.name = "Renamed Draft"
    #expect(store.updateRoutine(draftRoutine))
    #expect(store.savedRoutines.first?.name == "Renamed Draft")
    #expect(store.deleteRoutine(id: draftRoutine.id))
    #expect(store.savedRoutines.isEmpty)

    // Complete a varied-rep [12, 10, 8] push session (isReplay so rotation stays at Legs)
    let variedBench = PlannedLift(
        exercise: .floorPress,
        sets: [
            SetTarget(load: 25, reps: 12, isWarmup: false),
            SetTarget(load: 25, reps: 10, isWarmup: false),
            SetTarget(load: 25, reps: 8, isWarmup: false)
        ]
    )
    let variedPlan = WorkoutPlan(gym: full, split: .push, minutes: 30, lifts: [variedBench], isReplay: true)
    #expect(store.save { try $0.begin(variedPlan, at: clock.addingTimeInterval(-7200)) })
    while let pos = store.log.active?.next {
        let target = variedPlan.lifts[pos.lift].sets[pos.set]
        #expect(store.save { try $0.record(pos, load: 25, reps: target.reps, effort: 2, at: clock.addingTimeInterval(-7100)) })
    }
    store.end()
    let finished = try #require(store.log.history.first)

    // Save from session preserving [12, 10, 8]
    #expect(store.saveSessionAsRoutine(finished, name: "Varied Floor Press", pinned: [.floorPress], defaultMode: .updateWeights))
    let saved = try #require(store.savedRoutines.first)
    #expect(saved.lifts[0].workingSets.map(\.reps) == [12, 10, 8])
    let savedSnapshot = saved

    // Reload in .updateWeights, confirm [12, 10, 8] survives preview, useWeights, start, and record
    let adaptation = try #require(store.adaptRoutine(saved, mode: .updateWeights))
    #expect(store.applyRoutine(adaptation))
    #expect(store.activeRoutineName == "Varied Floor Press")
    #expect(store.isReplay)
    #expect(store.preview(.floorPress)?.sets.filter { !$0.isWarmup }.map(\.reps) == [12, 10, 8])
    #expect(store.preview(.floorPress)?.sets.filter(\.isWarmup).map(\.reps) == [8])

    // Manual weight override keeps [12, 10, 8] working reps and scales the Slot 1 dumbbell hero warm-up.
    store.useWeights([.floorPress: 30])
    #expect(store.preview(.floorPress)?.sets.filter { !$0.isWarmup }.map(\.reps) == [12, 10, 8])
    #expect(store.preview(.floorPress)?.sets.filter { !$0.isWarmup }.allSatisfy { $0.load == 30 } == true)
    #expect(store.preview(.floorPress)?.sets.filter(\.isWarmup) == [SetTarget(load: 15, reps: 8, isWarmup: true)])

    // Renaming active gym preserves staged routine
    full.name = "Main Full Gym"
    #expect(store.choose(full))
    #expect(store.activeRoutineName == "Varied Floor Press")
    #expect(store.preview(.floorPress)?.sets.filter { !$0.isWarmup }.map(\.reps) == [12, 10, 8])

    // Starting and completing does NOT advance defaultSplit or pausedDays, and applyRoutine is refused while active
    store.start()
    #expect(store.log.active != nil)
    #expect(!store.applyRoutine(adaptation))
    let activePlan = try #require(store.log.active?.plan)
    #expect(activePlan.lifts[0].sets.filter { !$0.isWarmup }.map(\.reps) == [12, 10, 8])
    #expect(activePlan.lifts[0].sets.filter(\.isWarmup) == [SetTarget(load: 15, reps: 8, isWarmup: true)])
    while let pos = store.log.active?.next {
        let target = activePlan.lifts[pos.lift].sets[pos.set]
        #expect(store.save { try $0.record(pos, load: target.load, reps: target.reps, effort: 2, at: clock) })
    }
    clock = clock.addingTimeInterval(600)
    store.end()
    #expect(store.log.defaultSplit == initialSplit)
    #expect(store.log.pausedDays == initialPaused)
    #expect(store.savedRoutines.first == savedSnapshot)

    // Changing gyms requires approval, and keeps the staged routine and its rep scheme.
    let reAdapted = try #require(store.adaptRoutine(saved, mode: .updateWeights))
    #expect(store.applyRoutine(reAdapted))
    #expect(store.activeRoutineName == "Varied Floor Press")
    #expect(!store.choose(home))
    let change = try #require(store.gymChange(to: home))
    let proposed = change.preview(log: store.log)
    #expect(store.log.gym == full)
    #expect(store.applyGymChange(change, adaptation: proposed))
    #expect(store.activeRoutineName == "Varied Floor Press")
    #expect(store.isReplay)
    #expect(store.preview(.floorPress)?.sets.filter { !$0.isWarmup }.map(\.reps) == [12, 10, 8])

    // Excluding a lift in a staged routine clears activeRoutineName
    let homeAdapt = try #require(store.adaptRoutine(saved, mode: .adapt))
    #expect(store.applyRoutine(homeAdapt))
    #expect(store.activeRoutineName == "Varied Floor Press")
    #expect(store.setPreference(.excluded, for: .floorPress))
    #expect(store.activeRoutineName == nil)

    // Restore floorPress & verify substituted weighted lift with no history requires weight review
    #expect(store.setPreference(.neutral, for: .floorPress))
    let cableGym = Gym(name: "Cable Room", equipment: [.chestPressMachine], unit: .lb)
    #expect(store.choose(cableGym))
    let subRoutine = SavedRoutine(
        name: "Bench Swap",
        split: .push,
        minutes: 30,
        unit: .lb,
        sourceGymName: "Full gym",
        lifts: [
            SavedRoutineLift(
                exercise: .benchPress,
                sets: [
                    SetTarget(load: 45, reps: 10, isWarmup: true),
                    SetTarget(load: 135, reps: 5, isWarmup: false)
                ]
            )
        ]
    )
    // With under-18 profile, starter trial weight is nil so substituted machineChestPress needs review
    #expect(store.setStrengthProfile(StrengthProfile(experience: .new, age: .under18, sex: nil, references: [:])))
    let reviewAdapt = try #require(store.adaptRoutine(subRoutine, mode: .adapt))
    let subLift = try #require(reviewAdapt.lifts.first)
    #expect(subLift.exercise == .machineChestPress)
    #expect(subLift.needsWeightReview)
    #expect(store.applyRoutine(reviewAdapt))
    #expect(store.loads[.machineChestPress] == nil)
    #expect(store.needsWeights)
    // Confirming a valid weight clears needsWeights
    store.useWeights([.machineChestPress: 50])
    #expect(!store.needsWeights)
}

@Test func routineAdapterFixesH1H2H3M1AndM2() throws {
    let full = Gym.starters[0]

    // H3: Unconfirmed saved weights store load=0 + weightUnconfirmed=true and require review
    let placeholderBench = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 45, reps: 5, isWarmup: false),
            SetTarget(load: 45, reps: 4, isWarmup: false),
            SetTarget(load: 45, reps: 3, isWarmup: false)
        ]
    )
    let unconfirmed = SavedRoutine.from(
        name: "Unconfirmed Bench",
        lifts: [placeholderBench],
        gym: full,
        split: .push,
        minutes: 30,
        pinned: [],
        unconfirmedWeights: [.benchPress]
    )
    #expect(unconfirmed.isValid)
    #expect(unconfirmed.lifts[0].weightUnconfirmed == true)
    #expect(unconfirmed.lifts[0].sets.allSatisfy { $0.load == 0 })
    #expect(unconfirmed.lifts[0].topLoad == nil)

    for mode in RoutineReloadMode.allCases {
        let adapted = RoutineAdapter.adapt(unconfirmed, to: full, log: TrainingLog(), mode: mode)
        #expect(adapted.lifts[0].needsWeightReview)
        #expect(adapted.lifts[0].topLoad == nil)
        #expect(adapted.loads.isEmpty)
        #expect(adapted.lifts[0].change.reason?.contains("not confirmed") == true)
    }

    // With real logged history, .updateWeights / .adapt confirm from history (while .exact still requires review)
    var histLog = TrainingLog()
    try histLog.saveGym(full)
    let benchPlan = try PlannedLift.build(.benchPress, in: full, topLoad: 135, light: false)
    let benchWorkout = WorkoutPlan(gym: full, split: .push, minutes: 30, lifts: [benchPlan])
    let recent = Date.now.addingTimeInterval(-3600)
    try histLog.begin(benchWorkout, at: recent)
    while let pos = histLog.active?.next {
        let t = benchWorkout.lifts[pos.lift].sets[pos.set]
        try histLog.record(pos, load: t.load, reps: t.reps, effort: 2, at: recent.addingTimeInterval(30))
    }
    try histLog.end(at: recent.addingTimeInterval(300))

    let exactUnconfirmedWithHist = RoutineAdapter.adapt(unconfirmed, to: full, log: histLog, mode: .exact)
    #expect(exactUnconfirmedWithHist.lifts[0].needsWeightReview)
    #expect(exactUnconfirmedWithHist.lifts[0].topLoad == nil)

    let updatedUnconfirmedWithHist = RoutineAdapter.adapt(unconfirmed, to: full, log: histLog, mode: .updateWeights)
    #expect(!updatedUnconfirmedWithHist.lifts[0].needsWeightReview)
    #expect(updatedUnconfirmedWithHist.lifts[0].topLoad == 135)
    #expect(updatedUnconfirmedWithHist.lifts[0].sets == benchPlan.sets)

    // H1: Below-minimum saved working load (5 lb at 10–30 lb gym) NEVER silently jumps up in ANY mode
    var tenMinGym = Gym(name: "Hotel Rack", equipment: [.dumbbells], unit: .lb)
    tenMinGym.setInventory(try #require(.exact([10, 15, 20, 25, 30])), for: .dumbbells)
    let lightCurl = SavedRoutine(
        name: "Light Curls",
        split: .pull,
        minutes: 20,
        unit: .lb,
        lifts: [
            SavedRoutineLift(
                exercise: .curl,
                sets: [
                    SetTarget(load: 5, reps: 12, isWarmup: false),
                    SetTarget(load: 5, reps: 10, isWarmup: false),
                    SetTarget(load: 5, reps: 8, isWarmup: false)
                ]
            )
        ]
    )
    for mode in RoutineReloadMode.allCases {
        let adapted = RoutineAdapter.adapt(lightCurl, to: tenMinGym, log: TrainingLog(), mode: mode)
        #expect(adapted.lifts[0].needsWeightReview)
        #expect(adapted.lifts[0].topLoad == nil)
        #expect(adapted.loads.isEmpty)
        #expect(adapted.lifts[0].change.reason?.contains("5 lb") == true)
        #expect(adapted.lifts[0].change.reason?.contains("minimum") == true)
        #expect(adapted.lifts[0].sets.allSatisfy { tenMinGym.dumbbell.contains($0.load) })
    }

    // H2: Saved 45 lb bench press reloaded with a 135 lb familiar set builds a proper ascending barbell ramp
    let saved45Bench = SavedRoutine(
        name: "Bench Base",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .benchPress, sets: placeholderBench.sets)]
    )
    var profileLog = TrainingLog()
    try profileLog.saveGym(full)
    profileLog.strengthProfile = StrengthProfile(
        experience: .regular,
        age: .young,
        sex: nil,
        references: [.benchPress: StrengthReference(load: 135, unit: .lb, reps: 5)]
    )
    let expected135 = try PlannedLift.build(.benchPress, in: full, topLoad: 135, light: false).sets
    for mode in [RoutineReloadMode.updateWeights, .adapt] {
        let adapted = RoutineAdapter.adapt(saved45Bench, to: full, log: profileLog, mode: mode)
        #expect(adapted.lifts[0].topLoad == 135)
        #expect(adapted.lifts[0].sets == expected135)
        let loads = adapted.lifts[0].sets.map(\.load)
        #expect(Set(loads).count > 1)
        #expect(zip(loads, loads.dropFirst()).allSatisfy(<=))
    }

    // M1: .exact snaps each saved set independently: [20, 25, 35] at [10, 15, 20, 25, 30] -> [20, 25, 30]
    let pyramidCurl = SavedRoutine(
        name: "Pyramid Curls",
        split: .pull,
        minutes: 20,
        unit: .lb,
        lifts: [
            SavedRoutineLift(
                exercise: .curl,
                sets: [
                    SetTarget(load: 20, reps: 12, isWarmup: false),
                    SetTarget(load: 25, reps: 10, isWarmup: false),
                    SetTarget(load: 35, reps: 8, isWarmup: false)
                ]
            )
        ]
    )
    let cappedExact = RoutineAdapter.adapt(pyramidCurl, to: tenMinGym, log: TrainingLog(), mode: .exact)
    #expect(cappedExact.lifts[0].sets.map(\.load) == [20, 25, 30])
    #expect(cappedExact.lifts[0].sets.map(\.reps) == [12, 10, 8])
    #expect(cappedExact.lifts[0].topLoad == 30)
    #expect(cappedExact.lifts[0].change.reason?.contains("maximum") == true)
    #expect(cappedExact.lifts[0].change.reason?.contains("30 lb") == true)

    // M2: Override conflict gives explicit slot-conflict reason, NOT "missing equipment"
    let twoPush = SavedRoutine(
        name: "Two Push",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(exercise: .benchPress, sets: [SetTarget(load: 95, reps: 5)]),
            SavedRoutineLift(exercise: .floorPress, sets: [SetTarget(load: 25, reps: 10)])
        ]
    )
    let conflictExact = RoutineAdapter.adapt(
        twoPush,
        to: full,
        log: TrainingLog(),
        mode: .exact,
        overrides: [twoPush.lifts[0].id: .floorPress]
    )
    #expect(conflictExact.lifts[0].exercise == .floorPress)
    #expect(conflictExact.lifts[1].exercise == nil)
    #expect(conflictExact.lifts[1].change.reason == "Dumbbell floor press is already selected on another slot in this routine.")
    let conflictAdapt = RoutineAdapter.adapt(
        twoPush,
        to: full,
        log: TrainingLog(),
        mode: .adapt,
        overrides: [twoPush.lifts[0].id: .floorPress]
    )
    #expect(conflictAdapt.lifts[0].exercise == .floorPress)
    #expect(conflictAdapt.lifts[1].exercise != nil && conflictAdapt.lifts[1].exercise != .floorPress)
    #expect(conflictAdapt.lifts[1].change.reason == "Dumbbell floor press is already selected on another slot in this routine.")
}

@MainActor @Test func stageTwoRegressionsH3H4M3M6AndFailedWriteRollback() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let logURL = dir.appending(path: "training.json")
    let file = LocalLog(url: logURL)
    let store = WorkoutStore(file: file)

    // H3: Saving a second routine before reviewing an unconfirmed minimum-gym load keeps weightUnconfirmed=true
    var heavyLegGym = Gym(name: "Heavy Stacks", equipment: [.legPressMachine], unit: .lb)
    heavyLegGym.setInventory(try #require(.exact([90, 140, 180])), for: .legPressMachine)
    #expect(store.choose(heavyLegGym))

    let lightLegRoutine = SavedRoutine(
        name: "Light Leg Press",
        split: .legs,
        minutes: 20,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .legPress, sets: [SetTarget(load: 45, reps: 10)])]
    )
    let initialAdapt = try #require(store.adaptRoutine(lightLegRoutine, mode: .exact))
    #expect(store.applyRoutine(initialAdapt))
    #expect(store.loads[.legPress] == nil && store.needsWeights)

    #expect(store.saveCurrentDraftAsRoutine(name: "Unreviewed Copy", defaultMode: .exact))
    let copied = try #require(store.savedRoutines.first { $0.name == "Unreviewed Copy" })
    #expect(copied.lifts[0].weightUnconfirmed == true)
    #expect(copied.lifts[0].topLoad == nil)
    #expect(copied.lifts[0].sets.allSatisfy { $0.load == 0 })

    let copyAdapt = try #require(store.adaptRoutine(copied, mode: .exact))
    #expect(store.applyRoutine(copyAdapt))
    #expect(store.loads[.legPress] == nil && store.needsWeights)

    store.resumeRotation()
    // H4: Excluding a lift in a staged 45m Push routine resets cleanly to Legs / 30m and preserves rotation
    let full = Gym.starters[0]
    #expect(store.choose(full))
    #expect(store.chooseMethod(.pushPullLegs))
    #expect(store.save { $0.defaultSplit = .legs })
    store.setDuration(30)
    store.switchTo(.legs)
    #expect(store.log.nextDay == .legs && store.log.minutes == 30)

    let pushUpRoutine = SavedRoutine(
        name: "Push With Push-Up",
        split: .push,
        minutes: 45,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])]
    )
    let pushAdapt = try #require(store.adaptRoutine(pushUpRoutine, mode: .adapt))
    #expect(store.applyRoutine(pushAdapt))
    #expect(store.isReplay && store.activeRoutineName == "Push With Push-Up")
    #expect(store.split == .push && store.minutes == 45)

    // M3: Stale adaptation containing .pushUp must be rejected after .pushUp is excluded
    let staleAdapt = try #require(store.adaptRoutine(pushUpRoutine, mode: .adapt))
    #expect(store.setPreference(.excluded, for: .pushUp))
    // H4 verification: excluding reset draft cleanly back to Legs / 30m
    #expect(!store.isReplay)
    #expect(store.activeRoutineName == nil)
    #expect(store.split == .legs)
    #expect(store.minutes == 30)

    let draftBeforeStale = store.exercises
    #expect(!store.applyRoutine(staleAdapt))
    #expect(store.exercises == draftBeforeStale)
    #expect(store.activeRoutineName == nil)

    // Logging 1 working set on restored Legs advances to Push (NOT Pull)
    let legLift = try #require(store.exercises.first)
    if let range = full.range(for: legLift) {
        store.useWeights(Dictionary(uniqueKeysWithValues: store.exercises.compactMap { ex in
            full.range(for: ex).map { (ex, $0.minimum) }
        }))
        _ = range
    }
    store.start()
    let logTime = Date.now.addingTimeInterval(-60)
    while let pos = store.log.active?.next {
        let target = try #require(store.log.active?.plan.lifts[pos.lift].sets[pos.set])
        #expect(store.save { try $0.record(pos, load: target.load, reps: target.reps, effort: 2, at: logTime) })
        if !target.isWarmup { break }
    }
    store.end()
    #expect(store.log.nextDay == .push)

    // M6: Canonical JSON bytes of saved routines are literally identical before & after cross-gym run
    #expect(store.setPreference(.neutral, for: .pushUp))
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys]
    let originalRoutine = SavedRoutine(
        name: "Byte Exact",
        split: .push,
        minutes: 30,
        unit: .lb,
        sourceGymName: "Full gym",
        lifts: [
            SavedRoutineLift(exercise: .benchPress, pinned: true, sets: [
                SetTarget(load: 45, reps: 10, isWarmup: true),
                SetTarget(load: 95, reps: 5),
                SetTarget(load: 105, reps: 4),
                SetTarget(load: 115, reps: 3)
            ]),
            SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 12)])
        ]
    )
    #expect(store.updateRoutine(originalRoutine))
    let persistedBefore = try file.load().savedRoutines.first { $0.id == originalRoutine.id }
    let bytesBefore = try encoder.encode(try #require(persistedBefore))

    let bw = Gym.starters[2]
    #expect(store.choose(bw))
    let bwAdapt = try #require(store.adaptRoutine(originalRoutine, mode: .adapt))
    #expect(store.applyRoutine(bwAdapt))
    store.start()
    let bwPos = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(bwPos, load: 0, reps: 10, effort: 2, at: Date.now) })
    store.end()

    let persistedAfter = try file.load().savedRoutines.first { $0.id == originalRoutine.id }
    let bytesAfter = try encoder.encode(try #require(persistedAfter))
    #expect(bytesBefore == bytesAfter)

    // Failed-write rollback: LocalLog.commit throws and preserves in-memory log untouched
    let blockedDir = dir.appending(path: "blocked.json")
    try FileManager.default.createDirectory(at: blockedDir, withIntermediateDirectories: true)
    let unwritable = LocalLog(url: blockedDir)
    var snapshotLog = store.log
    let logBeforeFail = snapshotLog
    #expect(throws: Error.self) {
        try unwritable.commit(&snapshotLog) { next in
            var extra = originalRoutine
            extra.id = UUID()
            extra.name = "Should Roll Back"
            try next.saveRoutine(extra)
        }
    }
    #expect(snapshotLog == logBeforeFail)
}

@Test func randomizedMixedLoadHeavyRampAndConflictAdaptationsStayValid() throws {
    struct SeededRNG: RandomNumberGenerator {
        var state: UInt64
        mutating func next() -> UInt64 {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return state
        }
    }
    var rng = SeededRNG(state: 0xABCD_2026)

    var hotel = Gym(name: "Hotel DB", equipment: [.dumbbells], unit: .lb)
    hotel.setInventory(try #require(.exact([10, 15, 20, 25, 30])), for: .dumbbells)
    var oneDB = Gym(name: "Single DB", equipment: [.dumbbells, .bench], unit: .lb)
    oneDB.singleDumbbell = true
    var garageKG = Gym(name: "Garage KG", equipment: [.barbell, .bench, .rack, .dumbbells], unit: .kg)
    garageKG.setInventory(try #require(.exact([20, 35, 50, 70])), for: .barbell)
    let targets = Gym.starters + [hotel, oneDB, garageKG]

    // Routine mixing pyramid working loads [20, 25, 35], low-cap heavy bench, and an unconfirmed lift
    let routine = SavedRoutine(
        name: "Stress Mix",
        split: .upper,
        minutes: 45,
        unit: .lb,
        sourceGymName: "Full gym",
        lifts: [
            SavedRoutineLift(exercise: .benchPress, pinned: true, sets: [
                SetTarget(load: 45, reps: 10, isWarmup: true),
                SetTarget(load: 45, reps: 5),
                SetTarget(load: 45, reps: 4),
                SetTarget(load: 45, reps: 3)
            ]),
            SavedRoutineLift(exercise: .curl, sets: [
                SetTarget(load: 20, reps: 12),
                SetTarget(load: 25, reps: 10),
                SetTarget(load: 35, reps: 8)
            ]),
            SavedRoutineLift(
                exercise: .dumbbellRow,
                sets: [SetTarget(load: 0, reps: 10)],
                weightUnconfirmed: true
            )
        ]
    )

    for target in targets {
        var log = TrainingLog()
        try log.saveGym(target)
        // Add higher familiar bench set to trigger heavy ramp rebuild
        log.strengthProfile = StrengthProfile(
            experience: .regular,
            age: .young,
            sex: nil,
            references: [.benchPress: StrengthReference(load: 135, unit: .lb, reps: 5)]
        )
        for ex in Exercise.allCases where rng.next() % 12 == 0 {
            log.preferences[ex] = .excluded
        }
        let overrides: [UUID: Exercise] = rng.next() % 2 == 0
            ? [routine.lifts[0].id: .curl] // deliberate conflict with slot 1
            : [:]
        for mode in RoutineReloadMode.allCases {
            let adapted = RoutineAdapter.adapt(routine, to: target, log: log, mode: mode, overrides: overrides)
            let chosen = adapted.plannedLifts.map(\.exercise)
            #expect(Set(chosen).count == chosen.count)
            for lift in adapted.lifts {
                if let ex = lift.exercise {
                    #expect(target.supports(ex))
                    #expect(log.preferences[ex] != .excluded)
                    for set in lift.sets {
                        if let range = target.range(for: ex) {
                            #expect(range.contains(set.load))
                        } else {
                            #expect(set.load == 0)
                        }
                    }
                    // Heavy bench reloaded above 45 lb without custom reps must keep ascending loads
                    if ex.heavy && ex == .benchPress && (lift.topLoad ?? 0) > 45 {
                        let loads = lift.sets.map(\.load)
                        #expect(zip(loads, loads.dropFirst()).allSatisfy(<=))
                    }
                } else {
                    #expect(lift.change.reason != nil)
                }
            }
        }
    }
}

@MainActor @Test func stageThreeRegressionsExactHeavyUnconfirmedSubDurationNonAlignedMaxM3M6() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let logURL = dir.appending(path: "training.json")
    let file = LocalLog(url: logURL)
    let store = WorkoutStore(file: file)
    let full = Gym.starters[0]
    #expect(store.choose(full))

    // 1. Exact heavy prescriptions survive adapt(.exact) -> apply -> preview -> preview(topLoad:) -> start()
    let descendingSets = [
        SetTarget(load: 45, reps: 10, isWarmup: true),
        SetTarget(load: 135, reps: 12),
        SetTarget(load: 115, reps: 10),
        SetTarget(load: 95, reps: 8)
    ]
    let ascending543Sets = [
        SetTarget(load: 45, reps: 10, isWarmup: true),
        SetTarget(load: 95, reps: 5),
        SetTarget(load: 105, reps: 4),
        SetTarget(load: 115, reps: 3)
    ]
    for (name, sets, top) in [("Desc Heavy", descendingSets, 135.0), ("Asc Heavy", ascending543Sets, 115.0)] {
        let r = SavedRoutine(
            name: name,
            split: .push,
            minutes: 30,
            unit: .lb,
            sourceGymName: "Full gym",
            defaultMode: .exact,
            lifts: [SavedRoutineLift(exercise: .benchPress, sets: sets)]
        )
        let adapted = try #require(store.adaptRoutine(r, mode: .exact))
        #expect(store.applyRoutine(adapted))
        #expect(store.preview(.benchPress)?.sets == sets)
        #expect(store.preview(.benchPress, topLoad: top)?.sets == sets)
        store.start()
        #expect(store.log.active?.plan.lifts.first?.sets == sets)
        store.end() // empty session discards cleanly
    }

    // 2. Unconfirmed substitution (automatic in .adapt OR explicit override in any mode) requires review with no history
    let unconfirmedBench = SavedRoutine(
        name: "Unconfirmed Bench",
        split: .push,
        minutes: 30,
        unit: .lb,
        sourceGymName: "Full gym",
        lifts: [SavedRoutineLift(exercise: .benchPress, sets: [SetTarget(load: 0, reps: 5)], weightUnconfirmed: true)]
    )
    let home = Gym.starters[1]
    #expect(store.choose(home))
    let autoSub = try #require(store.adaptRoutine(unconfirmedBench, mode: .adapt))
    #expect(autoSub.lifts[0].exercise != nil && autoSub.lifts[0].exercise != .benchPress)
    #expect(autoSub.lifts[0].needsWeightReview)
    #expect(autoSub.lifts[0].topLoad == nil)
    #expect(autoSub.loads.isEmpty)

    for mode in RoutineReloadMode.allCases {
        let overridden = try #require(store.adaptRoutine(
            unconfirmedBench,
            mode: mode,
            overrides: [unconfirmedBench.lifts[0].id: .floorPress]
        ))
        #expect(overridden.lifts[0].exercise == .floorPress)
        #expect(overridden.lifts[0].needsWeightReview)
        #expect(overridden.lifts[0].topLoad == nil)
        #expect(overridden.loads.isEmpty)
        #expect(overridden.lifts[0].change.reason?.contains("not confirmed") == true)
    }

    // 3. Time changes stay with the staged routine and never advance the scheduled day
    #expect(store.choose(full))
    #expect(store.chooseMethod(.pushPullLegs))
    #expect(store.save { $0.defaultSplit = .legs })
    store.setDuration(30)
    store.switchTo(.legs)
    let pushRoutine = SavedRoutine(
        name: "Push Quick",
        split: .push,
        minutes: 45,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])]
    )
    let pushAdapt = try #require(store.adaptRoutine(pushRoutine, mode: .exact))
    #expect(store.applyRoutine(pushAdapt))
    #expect(store.isReplay && store.split == .push && store.minutes == 45)
    store.setDuration(45)
    #expect(store.isReplay && store.split == .push && store.log.minutes == 30)
    store.setDuration(20)
    #expect(store.isReplay)
    #expect(store.activeRoutineName == "Push Quick")
    #expect(store.split == .push)
    #expect(store.minutes == 20 && store.log.minutes == 30)
    #expect(store.exercises == [.pushUp])
    store.useWeights(Dictionary(uniqueKeysWithValues: store.exercises.compactMap { ex in
        full.range(for: ex).map { (ex, $0.minimum) }
    }))
    store.start()
    while let pos = store.log.active?.next {
        let target = try #require(store.log.active?.plan.lifts[pos.lift].sets[pos.set])
        #expect(store.save { try $0.record(pos, load: target.load, reps: target.reps, effort: 2, at: .now) })
        if !target.isWarmup { break }
    }
    store.end()
    #expect(store.log.nextDay == .legs && store.minutes == 30)

    // 4. Non-aligned stepped max: LoadRange(10, 5, 32) caps [20, 25, 35] to [20, 25, 30] (not 32!)
    var nonAligned = Gym(name: "Stepped 32", equipment: [.dumbbells], unit: .lb)
    nonAligned.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 32), for: .dumbbells)
    #expect(store.choose(nonAligned))
    let pyramid = SavedRoutine(
        name: "Stepped Curl",
        split: .pull,
        minutes: 20,
        unit: .lb,
        lifts: [SavedRoutineLift(exercise: .curl, sets: [
            SetTarget(load: 20, reps: 12),
            SetTarget(load: 25, reps: 10),
            SetTarget(load: 35, reps: 8)
        ])]
    )
    let steppedAdapt = try #require(store.adaptRoutine(pyramid, mode: .exact))
    #expect(steppedAdapt.lifts[0].sets.map(\.load) == [20, 25, 30])
    #expect(steppedAdapt.lifts[0].topLoad == 30)
    #expect(steppedAdapt.lifts[0].change.reason?.contains("30 lb") == true)
    #expect(steppedAdapt.lifts[0].change.reason?.contains("32 lb") == false)
    #expect(store.applyRoutine(steppedAdapt))

    // 5. M3 raw adaptation.lifts validation rejects mixed valid + empty sets and in-range off-increment topLoad
    let mixedEmptyAdapt = RoutineAdaptation(
        routine: pyramid,
        targetGym: nonAligned,
        mode: .exact,
        lifts: [
            AdaptedLift(
                original: pyramid.lifts[0],
                exercise: .curl,
                sets: [SetTarget(load: 20, reps: 10)],
                topLoad: 20,
                change: .kept,
                alternatives: [],
                needsWeightReview: false
            ),
            AdaptedLift(
                original: SavedRoutineLift(exercise: .hammerCurl, sets: [SetTarget(load: 20, reps: 10)]),
                exercise: .hammerCurl,
                sets: [],
                topLoad: nil,
                change: .kept,
                alternatives: [],
                needsWeightReview: false
            )
        ]
    )
    #expect(!store.applyRoutine(mixedEmptyAdapt))

    let offIncrementAdapt = RoutineAdaptation(
        routine: pyramid,
        targetGym: nonAligned,
        mode: .exact,
        lifts: [AdaptedLift(
            original: pyramid.lifts[0],
            exercise: .curl,
            sets: [SetTarget(load: 20, reps: 10)],
            topLoad: 23, // inside 10...32 but off the 5 lb step
            change: .kept,
            alternatives: [],
            needsWeightReview: false
        )]
    )
    #expect(!store.applyRoutine(offIncrementAdapt))

    // 6. M6 raw JSON bytes check on disk WITHOUT decoding & re-encoding
    func rawRoutinesSlice(from data: Data) throws -> Data {
        let marker = Data("\"routines\":[".utf8)
        let startRange = try #require(data.range(of: marker))
        var depth = 0
        var inString = false
        var escaped = false
        var endIndex = startRange.lowerBound
        for i in data.indices where i >= startRange.upperBound - 1 {
            let byte = data[i]
            if escaped { escaped = false; continue }
            if inString {
                if byte == 0x5C { escaped = true } // backslash
                else if byte == 0x22 { inString = false } // quote
                continue
            }
            if byte == 0x22 { inString = true }
            else if byte == 0x5B { depth += 1 } // '['
            else if byte == 0x5D { // ']'
                depth -= 1
                if depth == 0 { endIndex = i + 1; break }
            }
        }
        return data[startRange.lowerBound..<endIndex]
    }

    #expect(store.updateRoutine(pyramid))
    let rawBefore = try rawRoutinesSlice(from: Data(contentsOf: logURL))
    let historyBefore = store.log.history.count
    store.resumeRotation()
    let bw = Gym.starters[2]
    #expect(store.choose(bw))
    let bwAdapt = try #require(store.adaptRoutine(pyramid, mode: .adapt))
    #expect(store.applyRoutine(bwAdapt))
    store.start()
    let bwPos = try #require(store.log.active?.next)
    let bwTarget = try #require(store.log.active?.plan.lifts[bwPos.lift].sets[bwPos.set])
    #expect(store.save { try $0.record(bwPos, load: bwTarget.load, reps: bwTarget.reps, effort: 2, at: .now) })
    store.end()
    #expect(store.log.history.count == historyBefore + 1)
    let rawAfter = try rawRoutinesSlice(from: Data(contentsOf: logURL))
    #expect(rawBefore == rawAfter)
}

@MainActor @Test func changingGymPreviewsWeightsAndCanRestoreTheOriginalWorkout() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "training.json")))
    let gyms = Gym.starters
    let full = gyms[0], home = gyms[1]
    try #require(store.choose(full))
    let routine = SavedRoutine.from(
        name: "Bench day",
        lifts: [PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 60, reps: 5)
        ])],
        gym: full, split: .push, minutes: 30, pinned: [.benchPress]
    )
    let loaded = try #require(store.adaptRoutine(routine, mode: .exact))
    try #require(store.applyRoutine(loaded))
    let initial = store.log
    let originalSets = store.preview(.benchPress)?.sets
    let change = try #require(store.gymChange(to: home))
    let suggested = change.preview(log: store.log)
    #expect(suggested.plannedLifts.map(\.exercise) == [.floorPress])
    let adjusted = change.preview(log: store.log, weights: [.floorPress: 20])
    #expect(adjusted.lifts.first?.topLoad == 20)
    #expect(store.log.gym == full)
    #expect(store.exercises == [.benchPress])
    #expect(store.held == [.benchPress])

    store.setDuration(20)
    #expect(!store.applyGymChange(change, adaptation: adjusted))
    #expect(store.log.gym == full)
    let updated = try #require(store.gymChange(to: home))
    let accepted = updated.preview(log: store.log, weights: [.floorPress: 20])
    try #require(store.applyGymChange(updated, adaptation: accepted))
    #expect(store.log.gym == home)
    #expect(store.held == [.floorPress])
    #expect(store.preview(.floorPress)?.sets == accepted.plannedLifts.first?.sets)
    #expect(store.loads[.floorPress] == 20)
    #expect(store.activeRoutineName == routine.name)
    #expect(store.minutes == 20)

    store.setDuration(45)
    let back = try #require(store.gymChange(to: full))
    let restored = back.preview(log: store.log)
    #expect(restored.plannedLifts.map(\.exercise) == [.benchPress])
    try #require(store.applyGymChange(back, adaptation: restored))
    #expect(store.preview(.benchPress)?.sets == originalSets)
    #expect(store.minutes == 45)
    #expect(store.held == [.benchPress])
    #expect(store.log.minutes == initial.minutes)
    #expect(store.log.defaultSplit == initial.defaultSplit)
    #expect(store.log.history == initial.history)
    #expect(store.log.savedRoutines == initial.savedRoutines)

    store.useWeights([.benchPress: 80])
    let revised = try #require(store.gymChange(to: home))
    #expect(revised.draft.lifts.first?.topLoad == 80)
}

@MainActor @Test func editingTimeOnAPinnedPlanKeepsExercisesAndDurationLocal() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "training.json")))
    try #require(store.choose(Gym.starters[0]))
    store.setDuration(60)
    let lineup = store.exercises
    let first = try #require(lineup.first)
    store.toggleHold(first)
    let timing = store.timing(for: 20)
    #expect(timing.estimatedMinutes > 20)
    store.setDuration(20)
    #expect(store.held == [first])
    #expect(store.exercises == lineup)
    #expect(store.minutes == 20)
    #expect(store.log.minutes == 60)
    #expect(store.timing?.estimatedMinutes == timing.estimatedMinutes)
    store.resumeRotation()
    #expect(store.minutes == 60)
}
