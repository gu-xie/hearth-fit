import Foundation
import Testing
@testable import HearthFitCore

private func logLift(
    _ lift: Exercise, load: Double, log: inout TrainingLog, at date: Date = .now,
    extra: Int = 0, effort: Int? = nil, limit: Int = .max, light: Bool = false
) throws {
    let gym = log.gyms[0]
    try log.saveGym(gym)
    let planner = Planner(gym: gym, split: light ? .light : .full, minutes: 30, preferences: [:], recovery: [:])
    let plan = try planner.makePlan(exercises: [lift], loads: [lift: load])
    try log.begin(plan, at: date)
    while let active = log.active, let position = active.next, active.completed.count < limit {
        let set = plan.lifts[0].sets[position.set]
        try log.record(position, load: set.load, reps: set.reps + (set.isWarmup ? 0 : extra),
                       effort: set.isWarmup ? nil : effort, at: date)
    }
    try log.end(at: date)
}

@Test func profileIsOptionalAndEveryEstimateUsesRealEquipment() throws {
    var log = TrainingLog()
    let gym = log.gyms[0]
    #expect(log.suggestion(for: .benchPress, in: gym)?.basis == .starter)
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 45)
    #expect(log.suggestion(for: .pushUp, in: gym) == nil)
    #expect(log.suggestion(for: .benchPress, in: log.gyms[1]) == nil)
    log.strengthProfile = StrengthProfile(experience: .regular, age: .young, sex: .male)
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 70)
    log.strengthProfile?.sex = .female
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 60)
    log.strengthProfile?.age = .older
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 45)
    log.strengthProfile?.experience = .new
    let below = try #require(log.suggestion(for: .benchPress, in: gym))
    #expect(below.load == nil && below.basis == .profile)
    log.strengthProfile?.age = .under18
    #expect(log.suggestion(for: .benchPress, in: gym) == nil)
    for unit in WeightUnit.allCases {
        let full = Gym(name: "All", equipment: Set(Equipment.allCases), unit: unit)
        for level in StrengthProfile.Experience.allCases {
            for age in StrengthProfile.AgeBand.allCases where age != .under18 {
                for sex in StrengthProfile.Sex.allCases {
                    log.strengthProfile = StrengthProfile(experience: level, age: age, sex: sex)
                    for lift in Exercise.allCases {
                        let suggestion = log.suggestion(for: lift, in: full)
                        if let range = full.range(for: lift) {
                            #expect(suggestion?.basis == .profile)
                            if let load = suggestion?.load { #expect(range.contains(load)) }
                        } else { #expect(suggestion == nil) }
                    }
                }
            }
        }
    }
}

@Test func actualWorkWinsOverProfileReferencesAndWarmupsNeverBecomeStrengthRecords() throws {
    var log = TrainingLog()
    let gym = log.gyms[0]
    let known = StrengthReference(load: 185, unit: .lb, reps: 5)
    log.strengthProfile = StrengthProfile(experience: .new, age: .older, sex: .female, references: [.benchPress: known])
    try logLift(.benchPress, load: 135, log: &log, limit: 3)
    #expect(log.suggestion(for: .benchPress, in: gym)?.basis == .reference(known))
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 185)
    let estimate = log.suggestion(for: .floorPress, in: gym)
    #expect(estimate?.basis == .related(.benchPress, known) && estimate?.load == 50)
    let date = Date()
    try logLift(.benchPress, load: 135, log: &log, at: date)
    log = try LocalLog.decode(JSONEncoder().encode(log))
    let actual = StrengthReference(load: 135, unit: .lb, reps: 3)
    #expect(log.suggestion(for: .benchPress, in: gym)?.basis == .history(actual, date))
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 135)
    log.strengthProfile = nil
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 135)
    try log.setPreference(.excluded, for: .benchPress, note: nil)
    #expect(log.suggestion(for: .benchPress, in: gym) == nil)
    #expect(log.suggestion(for: .floorPress, in: gym)?.basis == .starter)
}

@Test func progressionNeedsTwoCompleteComfortableSessionsAndASmallIncrement() throws {
    var log = TrainingLog()
    let gym = log.gyms[0]
    try logLift(.benchPress, load: 185, log: &log, effort: 3)
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 185)
    try logLift(.benchPress, load: 185, log: &log, extra: 2)
    let next = log.suggestion(for: .benchPress, in: gym)
    #expect(next?.load == 190 && next?.change == .progress)
    try logLift(.benchPress, load: 185, log: &log, effort: 0)
    let reduce = log.suggestion(for: .benchPress, in: gym)
    #expect(reduce?.load == 175 && reduce?.change == .highEffort)
    for _ in 0..<2 { try logLift(.curl, load: 15, log: &log, effort: 4) }
    #expect(log.suggestion(for: .curl, in: gym)?.load == 15)
    for _ in 0..<2 { try logLift(.backSquat, load: 95, log: &log, effort: 4, limit: 6) }
    #expect(log.suggestion(for: .backSquat, in: gym)?.load == 90)
    let future = Date().addingTimeInterval(60 * 86400)
    let returning = log.suggestion(for: .backSquat, in: gym, at: future)
    #expect(returning?.change == .returning && returning?.load == 80)
}

@Test func oneRepReferenceIsNotTreatedAsATenRepWorkingWeight() throws {
    var log = TrainingLog()
    let gym = log.gyms[0]
    log.strengthProfile = StrengthProfile(references: [.curl: .init(load: 40, unit: .lb, reps: 1)])
    let suggestion = try #require(log.suggestion(for: .curl, in: gym))
    #expect(suggestion.load == 30 && suggestion.roundedDown && suggestion.change == .missedReps)
    try logLift(.curl, load: 40, log: &log, extra: -9, limit: 1)
    #expect(log.suggestion(for: .curl, in: gym)?.load == 30)
}

@Test func lighterSessionsDoNotCompoundReductionsAndCannotForceAnIncrease() throws {
    var log = TrainingLog()
    let gym = log.gyms[0]
    try logLift(.gobletSquat, load: 40, log: &log)
    #expect(log.suggestion(for: .gobletSquat, in: gym, light: true)?.load == 30)
    try logLift(.gobletSquat, load: 30, log: &log, light: true)
    #expect(log.suggestion(for: .gobletSquat, in: gym, light: true)?.load == 30)
    var metric = Gym(name: "Hotel", equipment: [.dumbbells], unit: .kg)
    metric.dumbbell.minimum = 15
    #expect(log.suggestion(for: .gobletSquat, in: metric)?.load == nil)
}

@MainActor @Test func suggestionsRequireReviewAndNeverOverrideManualEditsOrCorruptProfiles() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "weights.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[0])
    store.chooseMethod(.pushPullLegs)
    #expect(store.needsWeights && store.loads.isEmpty)
    store.start()
    #expect(store.log.active == nil)
    store.useWeights([.benchPress: 105, .shoulderPress: 3.7])
    #expect(store.loads == [.benchPress: 105])
    let profile = StrengthProfile(experience: .experienced, references: [.curl: .init(load: 25, unit: .lb, reps: 10)])
    #expect(store.setStrengthProfile(profile))
    #expect(store.loads[.benchPress] == 105 && store.suggestions[.benchPress]?.load == 90)
    var invalid = profile
    invalid.references[.pushUp] = .init(load: 30, unit: .kg, reps: 5)
    #expect(!store.setStrengthProfile(invalid))
    invalid.references = [.benchPress: .init(load: 0, unit: .kg, reps: 0)]
    #expect(!store.setStrengthProfile(invalid))
    #expect(try file.load().strengthProfile == profile)
    store.useWeights(store.suggestions.compactMapValues(\.load).filter { store.loads[$0.key] == nil })
    #expect(!store.needsWeights)
    store.start()
    #expect(store.log.active?.plan.lifts.first?.sets.last?.load == 105)
    store.end()
    #expect(store.setStrengthProfile(nil))
    #expect(try file.load().strengthProfile == nil)
}
