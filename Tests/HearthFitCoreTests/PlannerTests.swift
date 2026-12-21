import Foundation
import Testing
@testable import HearthFitCore

private let full = Gym(name: "Test rack", equipment: Set(Equipment.allCases))

@Test func heavyRampUsesPlateMathAndCapsTheLoad() throws {
    let lift = try PlannedLift.build(.benchPress, in: full, topLoad: 185, light: false)
    #expect(lift.sets.map(\.load) == [45, 70, 105, 140, 175, 180, 185])
    #expect(lift.sets.map(\.reps) == [10, 6, 4, 2, 5, 4, 3])
    #expect(lift.warmups == 4)
    #expect(lift.workingSets == 3)
    #expect(throws: TrainingError.invalidLoad) {
        try PlannedLift.build(.backSquat, in: full, topLoad: 102, light: false)
    }
    #expect(throws: TrainingError.invalidLoad) {
        try PlannedLift.build(.backSquat, in: full, topLoad: 320, light: false)
    }
}

@Test func rangeLimitsAndLowCeilings() throws {
    var gym = Gym(name: "Small rack", equipment: [.barbell], unit: .kg)
    gym.bar = LoadRange(minimum: 15, increment: 2.5, maximum: 24)
    #expect(gym.bar.lastIndex == 3)
    #expect(gym.bar.load(at: 20) == 22.5)
    #expect(!gym.bar.contains(24))
    let lightest = try PlannedLift.build(.deadlift, in: gym, topLoad: 15, light: false)
    #expect(lightest.warmups == 1)
    #expect(lightest.sets.allSatisfy { $0.load == 15 })
    let capped = try PlannedLift.build(.deadlift, in: gym, topLoad: 22.5, light: false)
    #expect(capped.sets.map(\.load) == [15, 17.5, 20, 22.5, 22.5, 22.5])
    #expect(!LoadRange(minimum: 45, increment: 0, maximum: 225).isValid)
    #expect(!LoadRange(minimum: 45, increment: 5, maximum: 20).isValid)
    #expect(!LoadRange(minimum: .infinity, increment: 5, maximum: 20).isValid)
    #expect(!LoadRange(minimum: 20, increment: 1.125, maximum: 30).isValid)
    #expect(LoadRange(minimum: 20, increment: 1.25, maximum: 30).contains(23.75))
    #expect(!gym.bar.contains(.nan))
}

@Test func overAThousandCombinationsRespectInventoryAndExclusions() throws {
    for i in 0..<1024 {
        let gear = Set(Equipment.allCases.enumerated().compactMap { i & (1 << $0.offset) != 0 ? $0.element : nil })
        var gym = Gym(name: "Fixture", equipment: gear, unit: i.isMultiple(of: 3) ? .kg : .lb)
        gym.bar.increment = [1.25, 2.5, 5, 10][(i / 13) % 4]
        let split = Split.allCases[(i / 32) % Split.allCases.count]
        let excluded = Exercise.allCases[(i * 7) % Exercise.allCases.count]
        let planner = Planner(
            gym: gym, split: split, minutes: [20, 30, 45, 60][i / 256],
            preferences: [excluded: .excluded], recovery: [.chest: 20, .back: 83]
        )
        let moves = planner.exercises(variation: i)
        #expect(moves == planner.exercises(variation: i))
        #expect(!moves.isEmpty && moves.allSatisfy { $0 != excluded && gym.supports($0) })
        #expect(moves.allSatisfy { split.groups.contains($0.muscle.group) || $0.isCore })
        var weights = [Exercise: Double]()
        for move in moves {
            let swaps = planner.replacements(for: move, in: moves)
            #expect(swaps.allSatisfy { !moves.contains($0) && $0 != excluded && gym.supports($0) })
            if let range = gym.range(for: move) { weights[move] = range.load(at: 6 + i % 18) }
        }
        let plan = try planner.makePlan(exercises: moves, loads: weights)
        for lift in plan.lifts {
            if let ladder = gym.range(for: lift.exercise) {
                #expect(lift.sets.allSatisfy { ladder.contains($0.load) && $0.load <= weights[lift.exercise]! })
            }
            if split == .light {
                #expect(lift.workingSets == 2 && !lift.exercise.heavy)
            }
            if lift.exercise.heavy {
                #expect(lift.warmups >= 3)
                #expect(zip(lift.sets, lift.sets.dropFirst()).allSatisfy { $0.load < $1.load })
            }
        }
    }
}

@Test func preferencesApplyToPlanEditsAsWellAsGeneration() {
    let planner = Planner(
        gym: full, split: .push, minutes: 30,
        preferences: [.benchPress: .excluded, .closeGripPushUp: .preferred], recovery: [:]
    )
    #expect(planner.exercises().first == .closeGripPushUp)
    #expect(throws: TrainingError.unsupported) {
        try planner.makePlan(exercises: [.benchPress], loads: [.benchPress: 185])
    }
    #expect(throws: TrainingError.unsupported) {
        try planner.makePlan(exercises: [.squat], loads: [:])
    }
    let allExcluded = Dictionary(uniqueKeysWithValues: Exercise.allCases.map { ($0, Preference.excluded) })
    let empty = Planner(gym: full, split: .legs, minutes: 45, preferences: allExcluded, recovery: [:])
    #expect(empty.exercises().isEmpty)
    #expect(throws: TrainingError.emptyPlan) { try empty.makePlan(exercises: [], loads: [:]) }
}

@Test func recoveryAffectsSelectionAndNoLoadIsGuessed() throws {
    let planner = Planner(gym: full, split: .push, minutes: 20, preferences: [:], recovery: [.chest: 12])
    #expect(planner.exercises().first?.muscle == .shoulders)
    #expect(throws: TrainingError.invalidLoad) {
        try planner.makePlan(exercises: [.overheadPress], loads: [:])
    }
    let noGear = Gym(name: "Away", equipment: [])
    #expect(throws: TrainingError.unsupported) {
        try PlannedLift.build(.benchPress, in: noGear, topLoad: 185, light: false)
    }
    #expect(throws: TrainingError.invalidLoad) {
        try PlannedLift.build(.pushUp, in: noGear, topLoad: 3, light: false)
    }
    let bandOnly = Gym(name: "Band", equipment: [.resistanceBand])
    #expect(throws: TrainingError.invalidLoad) {
        try PlannedLift.build(.bandCurl, in: bandOnly, topLoad: 10, light: false)
    }
}
