import Foundation
import Testing
@testable import HearthFitCore

@Test func individualStationsAndToolsUnlockExactlyTheirExercises() throws {
    let mappings: [(Equipment, Set<Exercise>)] = [
        (.dipBar, [.chestDip, .tricepsDip]),
        (.kettlebell, [.kettlebellSquat, .kettlebellDeadlift, .kettlebellSwing, .kettlebellPress, .kettlebellRow]),
        (.resistanceBand, [.bandPullApart, .bandCurl, .bandPallofPress, .bandChestPress, .bandSquat]),
        (.lowCable, [.cableCurl, .cableLateralRaise]), (.highCable, [.cablePushdown, .facePull]),
        (.rowMachine, [.seatedRow]), (.latPulldownMachine, [.latPulldown]),
        (.chestPressMachine, [.machineChestPress]), (.legCurlMachine, [.legCurl]),
        (.legExtensionMachine, [.legExtension]), (.legPressMachine, [.legPress, .legPressCalfRaise])
    ]
    let baseline = Set(Exercise.allCases.filter { $0.gear.isEmpty })
    for (item, moves) in mappings {
        let gym = Gym(name: "Custom", equipment: [item])
        let allowed = Set(Exercise.allCases.filter(gym.supports))
        #expect(allowed.subtracting(baseline) == moves)
        let planner = Planner(gym: gym, split: .full, minutes: 45, preferences: [:], recovery: [:])
        #expect(!Set(planner.exercises()).isDisjoint(with: moves))
        for lift in moves {
            #expect(lift.equipmentLabel != "Bodyweight")
            #expect((gym.range(for: lift) != nil) == item.isWeighted)
            #expect(gym.supports(lift))
            #expect(!Gym.starters[2].supports(lift))
        }
    }
    #expect(Set(Exercise.allCases.flatMap(\.gear)) == Set(Equipment.allCases))
    #expect(Exercise.allCases.allSatisfy { $0.gear.filter(\.isWeighted).count <= 1 })
}

@Test func dipBarUnlocksDistinctPushOptionsWithoutChangingOldGyms() throws {
    let bars = Gym(name: "Parallel bars", equipment: [.dipBar])
    let old = Gym(name: "Full gym", equipment: Set(Equipment.allCases).subtracting([.dipBar]))
    let planner = Planner(gym: bars, split: .push, minutes: 30, preferences: [:], recovery: [:])
    #expect(bars.equipmentSummary == "Dip bar")
    #expect(bars.inventory(for: .dipBar) == nil)
    #expect(planner.exercises().first == .chestDip)
    #expect(planner.exercises().filter { $0.gear.contains(.dipBar) }.count == 1)
    #expect(planner.replacements(for: .chestDip, in: planner.exercises()).contains(.tricepsDip))
    #expect(Exercise.chestDip.muscle == .chest && Exercise.tricepsDip.muscle == .triceps)
    var log = TrainingLog()
    try log.saveGym(old)
    let restored = try LocalLog.decode(JSONEncoder().encode(log))
    #expect(restored.gym == old)
    for lift in [Exercise.chestDip, .tricepsDip] {
        #expect(!old.supports(lift) && Gym.starters[0].supports(lift))
        #expect(lift.matchesLibrarySearch("dips") && lift.matchesLibrarySearch("parallel bars"))
        #expect(lift.tier == .secondaryCompound && lift.muscle.group == .push)
        #expect(lift.allowsAddedWeight && lift.equipmentLabel == "Dip bar")
        #expect(lift.trialWeight(in: .lb) == nil)
        #expect(try PlannedLift.build(lift, in: bars, topLoad: nil, light: false).sets.allSatisfy {
            $0.load == 0 && !$0.isWarmup
        })
        #expect(throws: TrainingError.unsupported) {
            try PlannedLift.build(lift, in: old, topLoad: 0, light: false)
        }
        #expect(throws: TrainingError.invalidLoad) {
            try PlannedLift.build(lift, in: bars, topLoad: 3, light: false)
        }
        let metric = Gym(name: "Dips", equipment: [.dipBar], unit: .kg)
        #expect(metric.allowsLoad(1.25, for: lift) && !metric.allowsLoad(2, for: lift))
        #expect(!Planner(gym: bars, split: .pull, minutes: 30, preferences: [:], recovery: [:]).candidates.contains(lift))
    }
}

@Test func weightReviewAvoidsFullBodySuspensionWithoutHidingManualSwaps() {
    let gym = Gym.starters[0]
    let planner = Planner(gym: gym, split: .full, minutes: 30, preferences: [:], recovery: [:])
    let draft: [Exercise] = [.benchPress, .barbellRow]
    #expect(planner.replacements(for: .benchPress, in: draft).contains(.chestDip))
    #expect(planner.replacements(for: .barbellRow, in: draft).contains(.pullUp))
    #expect(planner.weightReviewReplacement(for: .benchPress, in: draft) == .bandChestPress)
    #expect(planner.weightReviewReplacement(for: .benchPress, in: draft + [.bandChestPress]) == .pushUp)
    #expect(planner.weightReviewReplacement(for: .benchPress, in: draft + [.bandChestPress, .pushUp]) == .kneePushUp)
    #expect(planner.weightReviewReplacement(for: .curl, in: [.curl]) == .bandCurl)
    let excluded = Dictionary(uniqueKeysWithValues: Exercise.allCases.filter {
        $0.gear.isEmpty || $0.gear == [.resistanceBand]
    }.map { ($0, Preference.excluded) })
    let filtered = Planner(gym: gym, split: .full, minutes: 30, preferences: excluded, recovery: [:])
    #expect(filtered.weightReviewReplacement(for: .benchPress, in: draft) == nil)
    #expect(filtered.weightReviewReplacement(for: .barbellRow, in: draft) == nil)
    #expect(filtered.replacements(for: .benchPress, in: draft).contains(.tricepsDip))
}

@Test func dipProgressionUsesOnlyAddedLoadForThatVariationAndRespectsBodyweightReset() throws {
    let gym = Gym(name: "Parallel bars", equipment: [.dipBar])
    var log = TrainingLog()
    try log.saveGym(gym)
    for (index, weight) in [25.0, 25, 0].enumerated() {
        let date = Date.now.addingTimeInterval(Double(index - 3) * 86400)
        let lift = try PlannedLift.build(.chestDip, in: gym, topLoad: weight, light: false)
        try log.begin(WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: [lift]), at: date)
        while let position = log.active?.next {
            try log.record(position, load: weight, reps: lift.sets[position.set].reps, effort: 3,
                           at: date.addingTimeInterval(Double(position.set + 1) * 60))
        }
        try log.end(at: date.addingTimeInterval(300))
        log = try LocalLog.decode(JSONEncoder().encode(log))
        let suggestion = log.suggestion(for: .chestDip, in: gym)
        if index == 0 { #expect(suggestion?.load == 25) }
        if index == 1 { #expect(suggestion?.load == 27.5 && suggestion?.change == .progress) }
        if index == 2 { #expect(suggestion == nil) }
        #expect(log.suggestion(for: .tricepsDip, in: gym) == nil)
        #expect(log.suggestion(for: .chestDip, in: Gym.starters[2]) == nil)
    }
}

@Test func exactWeightsSurviveRelaunchAndCannotCreateUnavailableWarmupsOrSteps() throws {
    let one = try #require(LoadRange.exact([12.5]))
    #expect(one.lastIndex == 0 && one.contains(12.5) && one.next(after: 12.5) == nil)
    #expect(LoadRange.exact([]) == nil && LoadRange.exact([12, -2]) == nil)
    #expect(LoadRange.exact([.nan]) == nil && LoadRange.exact([10, 40.001]) == nil)
    let mixed = try #require(LoadRange.exact([15, 22.5, 22.5, 10, 20, 32]))
    #expect(mixed.available == [10, 15, 20, 22.5, 32])
    #expect(!mixed.contains(12.5) && mixed.load(at: mixed.index(atOrBelow: 30)) == 22.5)
    #expect(mixed.next(after: 22.5) == 32 && mixed.next(after: 20) == 22.5)
    #expect(mixed.next(after: 17) == nil)
    var gym = Gym(name: "Garage", equipment: [.barbell, .bench, .rack, .dumbbells, .kettlebell, .legPressMachine])
    gym.setInventory(mixed, for: .barbell)
    gym.setInventory(mixed, for: .dumbbells)
    gym.setInventory(one, for: .kettlebell)
    gym.setInventory(try #require(.exact([30, 50, 80])), for: .legPressMachine)
    let ramp = try PlannedLift.build(.benchPress, in: gym, topLoad: 32, light: false)
    #expect(ramp.sets.allSatisfy { mixed.contains($0.load) })
    #expect(throws: TrainingError.invalidLoad) {
        try PlannedLift.build(.legPress, in: gym, topLoad: 40, light: false)
    }
    var log = TrainingLog()
    try log.saveGym(gym)
    let snapshot = try JSONEncoder().encode(log)
    let gym2 = try #require(LocalLog.decode(snapshot).gym)
    #expect(gym2 == gym)
    #expect(gym2.range(for: .kettlebellDeadlift) == one)
    #expect(gym2.range(for: .legPress)?.next(after: 30) == 50)
    gym.switchUnit(to: .kg)
    #expect(gym.equipment == gym2.equipment && gym.range(for: .kettlebellSquat)?.minimum == 4)
    #expect(gym.range(for: .legPress)?.minimum == 2.5 && gym.bar.minimum == 20)
}

@Test func singleDumbbellAndGymEditsKeepOnlyCompatibleDraftWeights() throws {
    var gym = Gym(name: "Hotel", equipment: [.dumbbells, .bench])
    gym.singleDumbbell = true
    #expect(gym.supports(.gobletSquat) && gym.supports(.tricepsExtension) && gym.supports(.pullover))
    #expect(!gym.supports(.curl) && !gym.supports(.floorPress))
    #expect(Exercise.allCases.filter(gym.supports).allSatisfy { !$0.perHand })
    gym.singleDumbbell = false
    #expect(gym.supports(.curl) && gym.supports(.floorPress))
    #expect(Exercise.cableCurl.matchesLibrarySearch("low cable"))
}

@MainActor @Test func gymEditPreservesValidLocalWeightsButDropsAnUnavailableLoad() throws {
    let path = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: path) }
    let store = WorkoutStore(file: LocalLog(url: path.appending(path: "training.json")))
    var gym = store.log.gyms[1]
    #expect(store.choose(gym))
    store.useWeights([.floorPress: 20, .shoulderPress: 15])
    gym.setInventory(try #require(.exact([10, 15, 30])), for: .dumbbells)
    #expect(store.choose(gym))
    #expect(store.loads[.floorPress] == nil && store.loads[.shoulderPress] == 15)
    gym.equipment.remove(.dumbbells)
    #expect(store.choose(gym))
    #expect(store.loads.isEmpty)
}

@Test func existingFiveItemGymsNeverGainMachinesOnUpgrade() throws {
    var log = TrainingLog()
    let previous = Gym(name: "Full gym", equipment: [.barbell, .bench, .rack, .dumbbells, .pullUpBar])
    try log.saveGym(previous)
    let old = try JSONEncoder().encode(log)
    let restored = try LocalLog.decode(old)
    #expect(restored.gym == previous)
    #expect(restored.gym?.supports(.benchPress) == true && restored.gym?.supports(.legPress) == false)
    #expect(restored.health == nil)
}

@Test func catalogCountsUnitRestoreAndEquipmentSummariesMatchShippedInventory() throws {
    #expect(Equipment.allCases.count == 16)
    #expect(Exercise.allCases.count == 100)
    for exercise in Exercise.allCases {
        let weighted = exercise.gear.contains(where: \.isWeighted)
        #expect((exercise.trialWeight(in: .lb) != nil) == weighted)
        #expect((exercise.trialWeight(in: .kg) != nil) == weighted)
        for item in exercise.gear {
            #expect(exercise.matchesLibrarySearch(item.label))
        }
    }

    // Starters & custom gym summaries stay accurate
    #expect(Gym.starters[0].equipmentSummary == "Free weights, cables and machines")
    #expect(Gym.starters[1].equipmentSummary == "Dumbbells only")
    #expect(Gym.starters[2].equipmentSummary == "No equipment")
    var oneDB = Gym(name: "Travel", equipment: [.dumbbells])
    oneDB.singleDumbbell = true
    #expect(oneDB.equipmentSummary == "One dumbbell")
    #expect(Gym(name: "Band", equipment: [.resistanceBand]).equipmentSummary == "Long resistance band")
    #expect(Gym(name: "Press", equipment: [.chestPressMachine]).equipmentSummary == "Chest press")
    #expect(Gym(name: "Barbell", equipment: [.barbell, .rack, .bench, .pullUpBar]).equipmentSummary == "Free weights")
    #expect(Gym(name: "Hybrid", equipment: [.barbell, .lowCable, .legPressMachine]).equipmentSummary == "Free weights, bands & cables, machines")

    // Switching lb -> kg -> lb restores exact custom ranges without polluting customRanges
    let original = Gym(name: "Plain", equipment: [.barbell, .bench, .rack, .kettlebell], unit: .lb)
    var working = original
    working.switchUnit(to: .kg)
    #expect(working.unit == .kg && working.bar == Gym.defaultBar(.kg))
    working.switchUnit(to: .lb)
    working.restoreRanges(from: original)
    #expect(working == original)

    // Custom lb & kg edits round-trip cleanly and preserve singleDumbbell
    var customLB = Gym(name: "Garage", equipment: [.barbell, .dumbbells, .kettlebell, .legPressMachine], unit: .lb)
    customLB.singleDumbbell = true
    let lbBar = try #require(LoadRange.exact([45, 75, 115, 135]))
    let lbLeg = try #require(LoadRange.exact([50, 90, 140]))
    customLB.setInventory(lbBar, for: .barbell)
    customLB.setInventory(lbLeg, for: .legPressMachine)

    var edited = customLB
    let savedLB = edited
    edited.switchUnit(to: .kg)
    #expect(edited.singleDumbbell == true)
    let kgLeg = try #require(LoadRange.exact([20, 40, 60]))
    edited.setInventory(kgLeg, for: .legPressMachine)
    let savedKG = edited

    edited.switchUnit(to: .lb)
    edited.restoreRanges(from: savedLB)
    #expect(edited == customLB)
    #expect(edited.range(for: .benchPress) == lbBar)
    #expect(edited.range(for: .legPress) == lbLeg)

    edited.switchUnit(to: .kg)
    edited.restoreRanges(from: savedKG)
    #expect(edited.range(for: .legPress) == kgLeg)
    #expect(edited.singleDumbbell == true)
}

@Test func progressionRespectsUnevenExactCapSingleDumbbellAndCrossUnitHistory() throws {
    let base = Date(timeIntervalSince1970: 1_750_000_000)
    let weekAgo = base.addingTimeInterval(-7 * 24 * 3600)
    let twoWeeksAgo = base.addingTimeInterval(-14 * 24 * 3600)

    // Two comfortable sessions with a >10% exact-list gap must NOT jump >10%
    var uneven = Gym(name: "Uneven", equipment: [.dumbbells, .legPressMachine], unit: .lb)
    uneven.setInventory(try #require(.exact([20, 22, 30])), for: .legPressMachine)
    uneven.setInventory(try #require(.exact([10, 15, 25])), for: .dumbbells)
    uneven.singleDumbbell = true

    func runTwoSessions(load: Double) throws -> TrainingLog {
        var log = TrainingLog()
        try log.saveGym(uneven)
        for when in [twoWeeksAgo, weekAgo] {
            let plan = try Planner(gym: uneven, split: .legs, minutes: 30, preferences: [:], recovery: [:])
                .makePlan(exercises: [.legPress], loads: [.legPress: load])
            try log.begin(plan, at: when)
            while let pos = log.active?.next {
                try log.record(pos, load: load, reps: 12, effort: 3, at: when)
            }
            try log.end(at: when)
        }
        return log
    }

    // 20 -> 22 is exactly +10% (allowed)
    let logA = try runTwoSessions(load: 20)
    let smallStep = try #require(logA.suggestion(for: .legPress, in: uneven, at: base))
    #expect(smallStep.change == .progress && smallStep.load == 22)

    // 22 -> 30 is +36% (>10%), must repeat 22 instead of jumping to 30
    let logB = try runTwoSessions(load: 22)
    let capped = try #require(logB.suggestion(for: .legPress, in: uneven, at: base))
    #expect(capped.change == .repeatLoad && capped.load == 22)

    // Cross-unit switch rounds down to available exact load, or nil if below minimum
    var metric = uneven
    metric.switchUnit(to: .kg)
    metric.setInventory(try #require(.exact([5, 9, 15])), for: .legPressMachine)
    let converted = try #require(logB.suggestion(for: .legPress, in: metric, at: base))
    #expect(converted.load == 9 && converted.roundedDown)

    metric.setInventory(try #require(.exact([15, 25])), for: .legPressMachine)
    let tooLight = try #require(logB.suggestion(for: .legPress, in: metric, at: base))
    #expect(tooLight.load == nil)

    // Single dumbbell forbids pair-only suggestions
    #expect(logB.suggestion(for: .curl, in: uneven, at: base) == nil)
    #expect(logB.suggestion(for: .gobletSquat, in: uneven, at: base) != nil)
}

@Test func randomizedProfilesRespectInventoryIncrementsWarmupsProgressionAndReplay() async throws {
    struct SeededRNG: RandomNumberGenerator {
        var state: UInt64
        mutating func next() -> UInt64 {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return state
        }
    }

    var exactBar = Gym(name: "Exact bar", equipment: [.barbell, .bench, .rack, .pullUpBar], unit: .lb)
    exactBar.setInventory(try #require(.exact([45, 55, 65, 95, 115, 135])), for: .barbell)

    var singleValueBar = Gym(name: "Bar only", equipment: [.barbell, .bench, .rack], unit: .kg)
    singleValueBar.setInventory(try #require(.exact([20])), for: .barbell)

    var singleDB = Gym(name: "One DB", equipment: [.dumbbells, .bench], unit: .lb)
    singleDB.singleDumbbell = true
    singleDB.setInventory(try #require(.exact([12.5, 22.5, 35])), for: .dumbbells)

    let bandOnly = Gym(name: "Band", equipment: [.resistanceBand], unit: .lb)

    var cableMachine = Gym(
        name: "Cables & machines",
        equipment: [.lowCable, .highCable, .chestPressMachine, .latPulldownMachine,
                    .rowMachine, .legPressMachine, .legExtensionMachine, .legCurlMachine],
        unit: .kg
    )
    cableMachine.setInventory(try #require(.exact([7.5, 15, 22.5, 40])), for: .chestPressMachine)
    cableMachine.setInventory(try #require(.exact([10, 20, 35, 60])), for: .legPressMachine)
    cableMachine.setInventory(try #require(.exact([5, 12.5, 20])), for: .lowCable)

    var mixedKB = Gym(name: "KB + band + DB", equipment: [.kettlebell, .resistanceBand, .dumbbells], unit: .lb)
    mixedKB.setInventory(try #require(.exact([18, 26, 35])), for: .kettlebell)
    mixedKB.setInventory(LoadRange(minimum: 5, increment: 2.5, maximum: 20), for: .dumbbells)

    let profiles = Gym.starters + [exactBar, singleValueBar, singleDB, bandOnly, cableMachine, mixedKB]

    try await withThrowingTaskGroup(of: Void.self) { group in
        for (profileIndex, gym) in profiles.enumerated() {
            group.addTask {
                var rng = SeededRNG(state: 0xC0FFEE_2026 ^ (UInt64(profileIndex &+ 1) &* 0x9E37_79B9_7F4A_7C15))
                // Exercise every split (including lower, full, fresh, and light) with varied preferences
                for (trial, split) in Split.allCases.enumerated() {
                    var prefs: [Exercise: Preference] = [:]
                    for lift in Exercise.allCases {
                        let roll = Int(rng.next() % 10)
                        if trial > 0 && roll == 0 { prefs[lift] = .excluded }
                        else if roll == 1 { prefs[lift] = .preferred }
                        else if roll == 2 { prefs[lift] = .less }
                    }
                    let minutes = [20, 30, 45, 60][trial % 4]
                    let planner = Planner(gym: gym, split: split, minutes: minutes, preferences: prefs, recovery: [:])

                    // Initial lineup + Mix variations
                    var pinned: [Int: Exercise] = [:]
                    let initial = planner.exercises(variation: 0)
                    if let first = initial.first { pinned[0] = first }
                    // Also inject an invalid/excluded pin to ensure Planner drops it
                    if let forbidden = Exercise.allCases.first(where: { !gym.supports($0) || prefs[$0] == .excluded }) {
                        pinned[1] = forbidden
                    }

                    var log = TrainingLog()
                    try log.saveGym(gym)
                    log.preferences = prefs

                    for variation in 0..<2 {
                        let lineup = planner.exercises(variation: variation, keeping: pinned)
                        #expect(Set(lineup).count == lineup.count)
                        var chosenLoads: [Exercise: Double] = [:]
                        for lift in lineup {
                            #expect(gym.supports(lift))
                            #expect(prefs[lift] != .excluded)
                            #expect(!(split == .light && lift.heavy))
                            #expect(split.groups.contains(lift.muscle.group) || lift.isCore)
                            if let range = gym.range(for: lift) {
                                let suggestion = log.suggestion(for: lift, in: gym, light: split == .light)
                                if let suggested = suggestion?.load {
                                    #expect(range.contains(suggested))
                                    #expect(suggested <= range.maximum + 1e-7)
                                    #expect(suggested >= range.minimum - 1e-7)
                                }
                                let pick = range.load(at: Int(rng.next() % UInt64(range.lastIndex + 1)))
                                chosenLoads[lift] = pick
                            } else {
                                #expect(log.suggestion(for: lift, in: gym, light: split == .light) == nil)
                            }
                            if variation == 0 {
                                // Verify swaps strictly obey inventory & exclusions
                                for alt in planner.replacements(for: lift, in: lineup) {
                                    #expect(gym.supports(alt))
                                    #expect(prefs[alt] != .excluded)
                                    #expect(!(split == .light && alt.heavy))
                                    #expect(lift.isCore ? alt.isCore : (!alt.isCore && alt.muscle.group == lift.muscle.group))
                                    #expect(!lineup.contains(alt))
                                }
                            }
                        }
                        if lineup.isEmpty { continue }

                        let plan = try planner.makePlan(exercises: lineup, loads: chosenLoads)
                        #expect(plan.timing.restSeconds >= 0)
                        // Every planned warm-up and working set must be strictly on-inventory and <= cap
                        for planned in plan.lifts {
                            let cap = chosenLoads[planned.exercise] ?? 0
                            for set in planned.sets {
                                if let range = gym.range(for: planned.exercise) {
                                    #expect(range.contains(set.load))
                                    #expect(set.load <= cap + 1e-7)
                                    #expect(set.load <= range.maximum + 1e-7)
                                } else {
                                    #expect(set.load == 0)
                                }
                            }
                            if planned.exercise.heavy {
                                #expect(planned.warmups >= 1)
                            } else if split == .light {
                                #expect(planned.workingSets == 2)
                                #expect(planned.sets.allSatisfy { $0.reps == (planned.exercise.isCore ? 12 : 6) })
                            }
                        }

                        // Verify off-increment / above-max loads are rejected during build and session recording
                        if variation == 0 {
                            var session = try TrainingSession(plan: plan, startedAt: Date(timeIntervalSince1970: 1_750_000_000))
                            let firstLift = plan.lifts[0]
                            if let range = gym.range(for: firstLift.exercise), let pos = session.next {
                                #expect(throws: TrainingError.invalidLoad) {
                                    try session.record(pos, load: range.maximum + 10, reps: 5, effort: 2, at: session.startedAt)
                                }
                            }
                            while let pos = session.next {
                                let target = plan.lifts[pos.lift].sets[pos.set]
                                try session.record(pos, load: target.load, reps: target.reps, effort: 2, at: session.startedAt)
                            }
                            try session.finish(at: session.startedAt.addingTimeInterval(600))
                            #expect(session.isValid)

                            // Replay into every OTHER profile strictly preserves inventory & load validity
                            for targetGym in profiles {
                                let replay = SessionReplay(session: session, gym: targetGym, preferences: prefs)
                                for lift in replay.exercises {
                                    #expect(targetGym.supports(lift))
                                    #expect(prefs[lift] != .excluded)
                                    if let load = replay.loads[lift] {
                                        #expect(session.plan.gym.unit == targetGym.unit)
                                        #expect(targetGym.range(for: lift)?.contains(load) == true)
                                    }
                                }
                                #expect(Set(replay.exercises).isDisjoint(with: Set(replay.skipped)))
                            }
                        }
                    }
                }
            }
        }
        try await group.waitForAll()
    }
}

@Test func frozenPreMilestone01c70c8SnapshotDecodesLosslessly() throws {
    let gymID = "11111111-1111-1111-1111-111111111111"
    let activeID = "22222222-2222-2222-2222-222222222222"
    let historyID = "33333333-3333-3333-3333-333333333333"
    let json = """
    {
      "version": 1,
      "gyms": [
        {
          "id": "\(gymID)",
          "name": "Garage 01c70c8",
          "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
          "unit": "lb",
          "bar": { "minimum": 45, "increment": 2.5, "maximum": 365 },
          "dumbbell": { "minimum": 5, "increment": 2.5, "maximum": 75 }
        }
      ],
      "selectedGymID": "\(gymID)",
      "defaultSplit": "Push",
      "pausedDays": ["Upper / Lower", "Lower body"],
      "minutes": 45,
      "preferences": ["benchPress", "Preferred", "lateralRaise", "Exclude"],
      "preferenceNotes": ["lateralRaise", "Shoulder pinch"],
      "weeklyGoal": ["Push", 12, "Pull", 10, "Legs", 14],
      "active": {
        "id": "\(activeID)",
        "plan": {
          "gym": {
            "id": "\(gymID)",
            "name": "Garage 01c70c8",
            "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
            "unit": "lb",
            "bar": { "minimum": 45, "increment": 2.5, "maximum": 365 },
            "dumbbell": { "minimum": 5, "increment": 2.5, "maximum": 75 }
          },
          "split": "Push",
          "minutes": 45,
          "lifts": [
            {
              "exercise": "benchPress",
              "sets": [
                { "load": 45, "reps": 10, "isWarmup": true },
                { "load": 95, "reps": 5, "isWarmup": false },
                { "load": 100, "reps": 4, "isWarmup": false }
              ]
            }
          ]
        },
        "startedAt": 800000000,
        "completed": [
          {
            "exercise": "benchPress",
            "actual": { "load": 47.5, "reps": 10, "isWarmup": true },
            "repsInReserve": 3,
            "loggedAt": 800000060
          }
        ],
        "restUntil": 800000120
      },
      "history": [
        {
          "id": "\(historyID)",
          "plan": {
            "gym": {
              "id": "\(gymID)",
              "name": "Garage 01c70c8",
              "equipment": ["barbell", "bench", "rack", "dumbbells", "pullUpBar"],
              "unit": "lb",
              "bar": { "minimum": 45, "increment": 2.5, "maximum": 365 },
              "dumbbell": { "minimum": 5, "increment": 2.5, "maximum": 75 }
            },
            "split": "Pull",
            "minutes": 30,
            "lifts": [
              {
                "exercise": "curl",
                "sets": [
                  { "load": 22.5, "reps": 10, "isWarmup": false }
                ]
              }
            ]
          },
          "startedAt": 799900000,
          "completed": [
            {
              "exercise": "curl",
              "actual": { "load": 22.5, "reps": 10, "isWarmup": false },
              "repsInReserve": 2,
              "loggedAt": 799900120
            }
          ],
          "finishedAt": 799900600
        }
      ]
    }
    """
    let decoded = try LocalLog.decode(Data(json.utf8))
    #expect(decoded.isValid)
    #expect(decoded.version == 1)
    #expect(decoded.health == nil)
    #expect(decoded.defaultSplit == .push)
    #expect(decoded.pausedDays == [.upperLower: .lower])
    #expect(decoded.preferences == [.benchPress: .preferred, .lateralRaise: .excluded])
    #expect(decoded.preferenceNotes == [.lateralRaise: "Shoulder pinch"])
    let gym = try #require(decoded.gym)
    #expect(gym.equipment == [.barbell, .bench, .rack, .dumbbells, .pullUpBar])
    #expect(gym.bar == LoadRange(minimum: 45, increment: 2.5, maximum: 365))
    #expect(gym.dumbbell == LoadRange(minimum: 5, increment: 2.5, maximum: 75))
    #expect(gym.singleDumbbell == nil)
    #expect(decoded.active?.completed.first?.actual.load == 47.5)
    #expect(decoded.active?.completed.first?.actual.isWarmup == true)
    #expect(decoded.active?.restUntil == Date(timeIntervalSinceReferenceDate: 800000120))
    #expect(decoded.history.count == 1)
    #expect(decoded.history.first?.id == UUID(uuidString: historyID))
    #expect(decoded.history.first?.completed.first?.actual.load == 22.5)
}

@MainActor @Test func replayPreservesAcrossRenameAndRebuildsOrClearsWhenEquipmentRemoved() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "training.json")))

    var full = Gym(name: "Main gym", equipment: [.barbell, .bench, .rack, .dumbbells])
    #expect(store.choose(full))

    // Set a Push/Pull/Legs rotation at Legs with default 30 min duration
    #expect(store.chooseMethod(.pushPullLegs))
    #expect(store.save { $0.defaultSplit = .legs })
    store.setDuration(30)
    store.switchTo(.legs)
    #expect(store.log.nextDay == .legs)
    #expect(store.log.minutes == 30)

    // Complete a 45-minute push session mixing barbell + dumbbell lifts (does not consume Legs)
    var sessionPlan = try Planner(gym: full, split: .push, minutes: 45, preferences: [:], recovery: [:])
        .makePlan(exercises: [.benchPress, .floorPress], loads: [.benchPress: 135, .floorPress: 30])
    sessionPlan.isReplay = true
    let when = Date(timeIntervalSince1970: 1_750_000_000)
    #expect(store.save { try $0.begin(sessionPlan, at: when) })
    while let pos = store.log.active?.next {
        let target = sessionPlan.lifts[pos.lift].sets[pos.set]
        #expect(store.save { try $0.record(pos, load: target.load, reps: target.reps, effort: 2, at: when.addingTimeInterval(60)) })
    }
    store.end()
    let finished = try #require(store.log.history.first)
    #expect(store.log.nextDay == .legs)

    // Stage 45-min push replay and verify rename preserves exact replay state
    #expect(store.replay(finished))
    #expect(store.isReplay)
    #expect(store.split == .push)
    #expect(store.minutes == 45)
    #expect(store.exercises == [.benchPress, .floorPress])
    #expect(store.loads == [.benchPress: 135, .floorPress: 30])

    full.name = "Renamed Main Gym"
    #expect(store.choose(full))
    #expect(store.isReplay)
    #expect(store.split == .push)
    #expect(store.minutes == 45)
    #expect(store.exercises == [.benchPress, .floorPress])
    #expect(store.loads == [.benchPress: 135, .floorPress: 30])

    // Review changes to the replay without throwing away the compatible lift.
    full.equipment.remove(.barbell)
    full.equipment.remove(.bench)
    full.equipment.remove(.rack)
    let change = try #require(store.gymChange(to: full))
    let preview = change.preview(log: store.log)
    #expect(store.exercises == [.benchPress, .floorPress])
    #expect(preview.substitutedCount == 1)
    #expect(store.applyGymChange(change, adaptation: preview))
    #expect(store.isReplay && store.activeRoutineName == nil)
    #expect(store.exercises.last == .floorPress && store.loads[.floorPress] == 30)

    full.equipment.remove(.dumbbells)
    let body = try #require(store.gymChange(to: full))
    #expect(store.applyGymChange(body, adaptation: body.preview(log: store.log)))
    #expect(store.isReplay && store.split == .push && store.minutes == 45)
    #expect(!store.exercises.isEmpty)
    #expect(store.exercises.allSatisfy(full.supports))
    #expect(store.log.history.first == finished)
    store.resumeRotation()
    #expect(store.split == .legs && store.minutes == 30)

    // Starting, logging one work set, and ending advances Legs -> Push (not Pull)
    store.start()
    let pos = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(pos, load: 0, reps: 10, effort: 2, at: .now) })
    store.end()
    #expect(store.log.nextDay == .push)
}

@Test func exactPlatePairsDetermineAllWeightsAndChangesBetweenSets() throws {
    var gym = Gym.starters[0]
    gym.barPlates = [25, 10]
    gym.barPlatePairs = [25: 1, 10: 1]
    gym.usePlateIncrements = true
    #expect(gym.isValid)
    #expect(gym.range(for: .benchPress)?.available == [45, 65, 95, 115])
    #expect(gym.range(for: .benchPress)?.next(after: 65) == 95)
    #expect(gym.platesPerSide(for: 85) == nil)
    #expect(throws: TrainingError.invalidLoad) {
        try PlannedLift.build(.benchPress, in: gym, topLoad: 85, light: false)
    }
    let lift = try PlannedLift.build(.benchPress, in: gym, topLoad: 115, light: false)
    #expect(lift.sets.allSatisfy { gym.platesPerSide(for: $0.load) != nil })
    let plan = WorkoutPlan(gym: gym, split: .push, minutes: 20, lifts: [lift])
    var session = try TrainingSession(plan: plan, startedAt: .now)
    #expect(session.barbellPreparation(to: 65)?.change == "Add 10 lb per side")
    try session.record(try #require(session.next), load: 65, reps: 8, effort: nil, at: .now)
    #expect(session.barbellPreparation(to: 95)?.change == "Swap 10 for 25 lb per side")
    #expect(session.barbellPreparation(to: 115)?.change == "Add 25 lb per side")
    #expect(session.barbellPreparation(to: 115)?.breakdown == "25 + 10 lb / side")
    #expect(session.barbellPreparation(to: 45)?.change == "Remove 10 lb per side")
    #expect(session.barbellPreparation(to: 85) == nil)
    #expect(session.barbellPreparation(to: 65)?.change == "Keep the same weight")
    #expect(try JSONDecoder().decode(Gym.self, from: JSONEncoder().encode(gym)) == gym)

    let saved = gym
    gym.switchUnit(to: .kg)
    #expect(gym.barPlatePairs == nil && gym.usePlateIncrements == nil)
    gym.switchUnit(to: .lb)
    gym.restoreRanges(from: saved)
    #expect(gym == saved)
    gym.barPlatePairs = [25: 1]
    #expect(!gym.isValid)
    gym.barPlatePairs = [25: 0, 10: 1]
    #expect(!gym.isValid)
}

@Test func plateIncrementsIncludeFractionalJumpsAndRespectManualLimits() throws {
    var gym = Gym(name: "Garage", equipment: [.barbell, .rack], unit: .kg)
    gym.barPlates = [10, 1.25, 0.5]
    gym.barPlatePairs = [10: 2, 1.25: 1, 0.5: 1]
    gym.usePlateIncrements = true
    let range = try #require(gym.range(for: .backSquat))
    #expect(range.available == [20, 21, 22.5, 23.5, 40, 41, 42.5, 43.5, 60, 61, 62.5, 63.5])
    #expect(gym.plateBreakdownLabel(for: 63.5) == "2 × 10 + 1.25 + 0.5 kg / side")
    for scheme in [LoadingScheme.rampPyramid, .topSetBackOff] {
        let lift = try PlannedLift.build(.backSquat, in: gym, topLoad: 63.5, light: false, scheme: scheme)
        #expect(lift.sets.allSatisfy { range.contains($0.load) })
    }
    gym.setInventory(try #require(LoadRange.exact([20, 21, 22, 40, 50])), for: .barbell)
    #expect(gym.barbellRange.available == [20, 21, 40])
}

@Test func limitedPlatesFindBestCombinationWithoutReusingPairs() {
    let counts: [Double: Int] = [15: 1, 10: 2, 7.5: 1, 5: 1, 2.5: 1]
    let solver = BarbellPlateMath.Solver(barWeight: 45, plates: Array(counts.keys), maxTotal: 155, pairs: counts)
    let stock = counts.flatMap { Array(repeating: $0.key, count: $0.value) }
    var best: [Double: Int] = [:]
    for mask in 0..<(1 << stock.count) {
        let total = stock.indices.filter { mask & (1 << $0) != 0 }.reduce(45.0) { $0 + 2 * stock[$1] }
        best[total] = min(best[total] ?? Int.max, mask.nonzeroBitCount)
    }
    #expect(solver.totals == best.keys.sorted())
    for (total, count) in best {
        let plates = solver.platesPerSide(for: total) ?? []
        #expect(plates.count == count)
        #expect(45 + 2 * plates.reduce(0, +) == total)
        #expect(counts.allSatisfy { size, available in plates.filter { $0 == size }.count <= available })
    }
}
