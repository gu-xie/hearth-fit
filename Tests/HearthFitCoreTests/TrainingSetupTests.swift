import Foundation
import Testing
@testable import HearthFitCore

private let familiarSets: [Exercise: StrengthReference] = [
    .benchPress: .init(load: 165, unit: .lb, reps: 5),
    .backSquat: .init(load: 100, unit: .kg, reps: 5),
    .deadlift: .init(load: 245, unit: .lb, reps: 4)
]

@Test func allWeeklySchedulesAndEveryGoalProduceAnInventoryAwareFirstWorkout() throws {
    let log = TrainingLog()
    for days in 1...7 {
        let method: TrainingMethod = days == 1 ? .fullBody : days == 2 ? .upperLower : .pushPullLegs
        for goal in TrainingGoal.allCases {
            for gym in log.gyms {
                var draft = TrainingSetup(log: log)
                draft.days = days
                draft.gym = gym
                draft.goal = goal
                draft.minutes = 45
                draft.profile = StrengthProfile(references: familiarSets)
                let preview = try #require(SetupPlan(setup: draft, log: log, date: .now, activities: []))
                #expect(preview.day == method.days[0])
                let mainGroups = preview.rows.filter { !$0.id.isCore }.map(\.id.muscle.group)
                #expect(Set(mainGroups) == Set(preview.day.groups))
                #expect(preview.rows.last?.id.muscle == .core)
                #expect(preview.rows.allSatisfy { gym.supports($0.id) })
                #expect(log.gym == nil && log.strengthProfile == nil && log.trainingDaysPerWeek == nil)
                var saved = log
                try draft.apply(to: &saved)
                let decoded = try LocalLog.decode(JSONEncoder().encode(saved))
                #expect(decoded.gym == gym && decoded.method == method && decoded.trainingDaysPerWeek == days)
                #expect(decoded.effectiveGoal == goal && decoded.minutes == 45)
                #expect(decoded.history.isEmpty && decoded.active == nil)
            }
        }
    }
}

@Test func benchmarksReachEveryWeightedExerciseWithExplicitOriginsAndNoUpwardRounding() throws {
    var log = TrainingLog()
    log.strengthProfile = StrengthProfile(references: familiarSets)
    for unit in WeightUnit.allCases {
        let gym = Gym(name: "All", equipment: Set(Equipment.allCases), unit: unit)
        for lift in Exercise.allCases {
            let estimate = log.suggestion(for: lift, in: gym)
            guard let range = gym.range(for: lift) else {
                #expect(estimate == nil)
                continue
            }
            let value = try #require(estimate, "Missing \(lift)")
            switch value.basis {
            case .reference(let reference): #expect(familiarSets[lift] == reference)
            case .related(let anchor, let set):
                #expect(familiarSets[anchor] == set)
                #expect(lift.benchmarkReference?.lift == anchor)
            default: Issue.record("No benchmark for \(lift)")
            }
            let load = try #require(value.load, "Could not start \(lift)")
            #expect(range.contains(load))
        }
    }
    let gym = log.gyms[0]
    let start = try #require(log.suggestion(for: .latPulldown, in: gym)?.load)
    log.strengthProfile?.references[.deadlift] = .init(load: 150, unit: .lb, reps: 1)
    let lower = try #require(log.suggestion(for: .latPulldown, in: gym)?.load)
    #expect(lower < start)
    log.strengthProfile?.references[.deadlift] = .init(load: 150, unit: .lb, reps: 10)
    #expect(try #require(log.suggestion(for: .latPulldown, in: gym)?.load) > lower)
    var single = Gym(name: "Travel", equipment: [.dumbbells])
    single.singleDumbbell = true
    single.dumbbell = try #require(.exact([10, 22, 37, 61]))
    #expect(log.suggestion(for: .floorPress, in: single) == nil)
    #expect(log.suggestion(for: .gobletSquat, in: single)?.load == 37)
    try log.setPreference(.excluded, for: .backSquat, note: nil)
    if case .related(.deadlift, _)? = log.suggestion(for: .gobletSquat, in: single)?.basis {
        // Expected fallback to deadlift when back squat is excluded.
    } else {
        Issue.record("Expected .related(.deadlift, ...), got \(String(describing: log.suggestion(for: .gobletSquat, in: single)?.basis))")
    }
    try log.setPreference(.excluded, for: .deadlift, note: nil)
    try log.setPreference(.excluded, for: .benchPress, note: nil)
    #expect(log.suggestion(for: .gobletSquat, in: single)?.basis == .profile)
    log.strengthProfile?.age = .under18
    #expect(log.suggestion(for: .latPulldown, in: gym) == nil)
}

@MainActor @Test func setupRoundTripStartsExactlyThePreviewAndPreservesRotationAndHistoryOnReplay() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "log.json"))
    let store = WorkoutStore(file: file)
    var draft = TrainingSetup(log: store.log)
    draft.goal = .strength
    draft.days = 5
    draft.profile = StrengthProfile(references: familiarSets)
    let preview = try #require(store.setupPlan(for: draft))
    #expect(!FileManager.default.fileExists(atPath: file.url.path))
    #expect(store.finishSetup(draft))
    #expect(!store.needsWeights && store.loads.isEmpty)
    #expect(store.exercises == preview.rows.map(\.id))
    let reopened = WorkoutStore(file: file)
    #expect(!reopened.needsWeights)
    reopened.start()
    let session = try #require(reopened.log.active)
    #expect(session.plan.lifts == preview.rows.compactMap(\.lift))
    #expect(!reopened.finishSetup(draft))
    #expect(!reopened.setTrainingDays(2))
    #expect(!reopened.replayOnboarding())
    while let position = reopened.log.active?.next, reopened.log.active?.workingSets.isEmpty == true {
        let target = session.plan.lifts[position.lift].sets[position.set]
        #expect(reopened.save { try $0.record(position, load: target.load, reps: target.reps) })
    }
    reopened.end()
    let completed = reopened.log.history
    #expect(reopened.split == .pull)
    #expect(reopened.replayOnboarding())
    let again = TrainingSetup(log: reopened.log)
    #expect(again.profile == draft.profile && again.gym == draft.gym)
    #expect(reopened.setupPlan(for: again)?.day == .pull)
    #expect(reopened.finishSetup(again))
    #expect(reopened.log.history == completed && reopened.split == .pull)
    #expect(reopened.setTrainingDays(2) && reopened.split == .upper)
    #expect(reopened.setTrainingDays(4) && reopened.split == .pull)
    #expect(try file.load().trainingDaysPerWeek == 4)
}

@MainActor @Test func missingLoadsAndUnapprovedWeightsNeverStartAndInvalidSetupRollsBack() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "log.json"))
    let store = WorkoutStore(file: file)
    var setup = TrainingSetup(log: store.log)
    let before = store.log
    for days in [0, 8] {
        setup.days = days
        #expect(!store.finishSetup(setup))
        #expect(store.log == before)
        var invalid = before
        invalid.trainingDaysPerWeek = days
        #expect(throws: TrainingError.incompatibleFile) { try LocalLog.decode(JSONEncoder().encode(invalid)) }
    }
    setup.days = 3
    setup.gym = Gym(name: "Fixed", equipment: [.chestPressMachine])
    setup.gym.setInventory(try #require(.exact([100, 110])), for: .chestPressMachine)
    #expect(store.finishSetup(setup))
    #expect(store.needsWeights)
    store.start()
    #expect(store.log.active == nil)
    store.useWeights([.machineChestPress: 110])
    #expect(!store.needsWeights)
    store.start()
    #expect(store.log.active?.plan.lifts.first?.sets.first?.load == 110)
    store.end()
    setup.startWithSuggestions = false
    setup.gym = before.gyms[0]
    #expect(store.finishSetup(setup))
    #expect(store.needsWeights)
    store.start()
    #expect(store.log.active == nil)
}

@MainActor @Test func manualMethodAndSetupStayInSyncWithoutDiscardingCompatibleDaysOrDraft() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "log.json"))
    let store = WorkoutStore(file: file)
    var draft = TrainingSetup(log: store.log)
    draft.days = 2
    #expect(store.finishSetup(draft))
    #expect(store.chooseMethod(.pushPullLegs))
    #expect(store.log.trainingDaysPerWeek == 3)
    #expect(TrainingSetup(log: try file.load()).method == .pushPullLegs)
    store.switchTo(.pull)
    #expect(store.setTrainingDays(5))
    #expect(store.split == .pull && store.log.trainingDaysPerWeek == 5)
    #expect(store.chooseMethod(.pushPullLegs))
    #expect(store.log.trainingDaysPerWeek == 5)
    #expect(store.chooseMethod(.fullBody))
    #expect(store.log.trainingDaysPerWeek == 1)
    #expect(store.replayOnboarding())
    let replayed = TrainingSetup(log: store.log)
    #expect(replayed.days == 1 && replayed.method == .fullBody)
    #expect(store.finishSetup(replayed))
    #expect(store.log.method == .fullBody)
}

@MainActor @Test func interruptedSetupReplayKeepsTheLastCustomGymAndDiscardsUnfinishedEdits() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "log.json"))
    let store = WorkoutStore(file: file)
    var draft = TrainingSetup(log: store.log)
    draft.gym = Gym(name: "Travel", equipment: [.dumbbells], unit: .kg)
    draft.gym.singleDumbbell = true
    draft.gym.dumbbell = try #require(.exact([8, 12, 16]))
    #expect(store.finishSetup(draft))
    #expect(store.replayOnboarding())
    #expect(store.log.selectedGymID == nil && store.log.setupGymID == draft.gym.id)
    let relaunched = WorkoutStore(file: file)
    #expect(!relaunched.loadFailed)
    let replay = TrainingSetup(log: relaunched.log)
    #expect(replay.gym == draft.gym)
    #expect(relaunched.finishSetup(replay))
    #expect(try file.load().setupGymID == nil)
    #expect(relaunched.log.gym == draft.gym)
}

@Test func heavierStepsRequireTheNewTargetAndRespectLocalSessionFeedback() throws {
    var log = TrainingLog()
    var gym = Gym(name: "Dumbbells", equipment: [.dumbbells])
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 80), for: .dumbbells)
    try log.saveGym(gym)
    log.setGoal(.strength)
    let date = Date.now
    func complete(_ offset: TimeInterval) throws {
        let lift = try PlannedLift.build(.floorPress, in: gym, topLoad: 50, light: false,
                                         scheme: log.loadingScheme(for: .floorPress), goal: log.effectiveGoal)
        let plan = WorkoutPlan(gym: gym, split: .push, minutes: 20, lifts: [lift])
        let start = date.addingTimeInterval(offset)
        try log.begin(plan, at: start)
        while let position = log.active?.next {
            let target = lift.sets[position.set]
            try log.record(position, load: target.load, reps: target.reps, effort: 3, at: start.addingTimeInterval(60))
        }
        try log.end(at: start.addingTimeInterval(100))
    }
    try complete(-100000)
    try complete(-80000)
    #expect(log.suggestion(for: .floorPress, in: gym, at: date)?.load == 55)
    log.setGoal(.balanced)
    let corrected = try #require(log.suggestion(for: .floorPress, in: gym, at: date))
    #expect(corrected.load == 45 && corrected.change == .missedReps)
    try complete(-60000)
    #expect(log.suggestion(for: .floorPress, in: gym, at: date)?.load == 50)
    try complete(-30000)
    #expect(log.suggestion(for: .floorPress, in: gym, at: date)?.load == 55)
    let id = try #require(log.history.first?.id)
    try log.setReview(WorkoutReview(effort: 9), for: id)
    #expect(log.suggestion(for: .floorPress, in: gym, at: date)?.load == 50)
    try log.setReview(WorkoutReview(feelings: [.chest: .sore]), for: id)
    #expect(log.suggestion(for: .floorPress, in: gym, at: date)?.load == 50)
    try log.setReview(WorkoutReview(feelings: [.calves: .sore]), for: id)
    #expect(log.suggestion(for: .floorPress, in: gym, at: date)?.load == 55)
}

@Test func savedAndSwappedSetsUseTheirOwnRepsForProgression() throws {
    var gym = Gym(name: "Home", equipment: [.dumbbells])
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 80), for: .dumbbells)
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.strength)
    let press = try PlannedLift.build(.floorPress, in: gym, topLoad: 50, light: false, scheme: .topSetBackOff, goal: .strength)
    #expect(press.sets.map(\.reps) == [6, 8, 8])
    for day in [2, 1] {
        let start = Date.now.addingTimeInterval(-86400 * Double(day))
        try log.begin(WorkoutPlan(gym: gym, split: .push, minutes: 20, lifts: [press]), at: start)
        while let position = log.active?.next {
            let set = press.sets[position.set]
            try log.record(position, load: set.load, reps: set.reps, effort: 3, at: start.addingTimeInterval(30))
        }
        try log.end(at: start.addingTimeInterval(120))
    }
    #expect(log.suggestion(for: .floorPress, in: gym)?.load == 55)
    let lift = SavedRoutineLift(exercise: .floorPress, sets: Array(repeating: SetTarget(load: 40, reps: 10), count: 3))
    let routine = SavedRoutine(name: "Ten reps", split: .push, minutes: 20, unit: .lb, lifts: [lift])
    let exact = RoutineAdapter.adapt(routine, to: gym, log: log, mode: .exact)
    #expect(exact.lifts.first?.sets == [SetTarget(load: 25, reps: 8, isWarmup: true)] + lift.sets)
    for mode in [RoutineReloadMode.adapt, .updateWeights] {
        let updated = RoutineAdapter.adapt(routine, to: gym, log: log, mode: mode)
        #expect(updated.lifts.first?.topLoad == 45)
        #expect(updated.lifts.first?.sets == [SetTarget(load: 25, reps: 8, isWarmup: true)] + Array(repeating: SetTarget(load: 45, reps: 10), count: 3))
    }
    var swap = routine
    swap.lifts[0].exercise = .machineChestPress
    let swapped = RoutineAdapter.adapt(swap, to: gym, log: log, mode: .adapt, overrides: [lift.id: .floorPress])
    #expect(swapped.lifts.first?.exercise == .floorPress)
    #expect(swapped.lifts.first?.topLoad == 45)
    #expect(swapped.lifts.first?.sets.filter { !$0.isWarmup }.map(\.reps) == [10, 10, 10])
    #expect(swapped.lifts.first?.sets.filter(\.isWarmup) == [SetTarget(load: 25, reps: 8, isWarmup: true)])
    #expect(routine.lifts == [lift])
}

@Test func reducingAddedWeightToZeroDoesNotRestoreTheSavedPlate() throws {
    let gym = Gym.starters[0]
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.strength)
    let pull = try PlannedLift.build(.pullUp, in: gym, topLoad: 2.5, light: false, goal: .strength)
    let start = Date.now.addingTimeInterval(-86400)
    try log.begin(WorkoutPlan(gym: gym, split: .pull, minutes: 20, lifts: [pull]), at: start)
    while let position = log.active?.next {
        let set = pull.sets[position.set]
        try log.record(position, load: set.load, reps: set.reps, effort: 2, at: start.addingTimeInterval(30))
    }
    try log.end(at: start.addingTimeInterval(90))
    #expect(log.suggestion(for: .pullUp, in: gym)?.load == 2.5)
    let lift = SavedRoutineLift(exercise: .pullUp, sets: [SetTarget(load: 10, reps: 12)])
    let routine = SavedRoutine(name: "Pull", split: .pull, minutes: 20, unit: .lb, lifts: [lift])
    let adjusted = RoutineAdapter.adapt(routine, to: gym, log: log, mode: .adapt)
    #expect(adjusted.lifts.first?.topLoad == nil)
    #expect(adjusted.lifts.first?.sets == [SetTarget(load: 0, reps: 12)])
    #expect(adjusted.lifts.first?.change.reason?.contains("bodyweight") == true)
    let later = start.addingTimeInterval(3600)
    let unweighted = WorkoutPlan(gym: gym, split: .pull, minutes: 20, lifts: adjusted.plannedLifts)
    try log.begin(unweighted, at: later)
    let position = try #require(log.active?.next)
    try log.record(position, load: 0, reps: 8, effort: 0, at: later.addingTimeInterval(20))
    try log.end(at: later.addingTimeInterval(90))
    for mode in [RoutineReloadMode.adapt, .updateWeights] {
        let next = RoutineAdapter.adapt(routine, to: gym, log: log, mode: mode)
        #expect(next.lifts.first?.sets == [SetTarget(load: 0, reps: 12)])
        #expect(next.lifts.first?.topLoad == nil)
    }
    #expect(RoutineAdapter.adapt(routine, to: gym, log: log, mode: .exact).lifts.first?.topLoad == 10)
}

@Test func lowInventoryAccountsForAllRepsAtTheSnappedTopLoad() throws {
    var gym = Gym.starters[0]
    gym.setInventory(try #require(.exact([45, 50, 55])), for: .barbell)
    var log = TrainingLog()
    try log.saveGym(gym)
    for (load, reps, expected) in [(45.0, 3, nil as Double?), (45, 6, 45), (55, 3, 45), (55, 5, 55)] {
        log.strengthProfile = StrengthProfile(references: [.benchPress: .init(load: load, unit: .lb, reps: reps)])
        let result = try #require(log.suggestion(for: .benchPress, in: gym))
        #expect(result.load == expected)
        var setup = TrainingSetup(log: log)
        setup.days = 3
        let plan = try #require(SetupPlan(setup: setup, log: log, date: .now, activities: []))
        let row = try #require(plan.rows.first { $0.id == .benchPress })
        #expect(row.lift?.sets.map(\.load).max() == expected)
    }
}

@Test func repeatingAnEmptyBarWarmupDoesNotRaiseTheWorkingRepTarget() throws {
    let gym = Gym.starters[0]
    var log = TrainingLog()
    try log.saveGym(gym)
    let start = Date.now.addingTimeInterval(-3600)
    let bench = try PlannedLift.build(.benchPress, in: gym, topLoad: 45, light: false)
    #expect(bench.sets.first == SetTarget(load: 45, reps: 6, isWarmup: true))
    try log.begin(WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [bench]), at: start)
    for (index, set) in bench.sets.prefix(2).enumerated() {
        let position = try #require(log.active?.next)
        try log.record(position, load: set.load, reps: set.reps, at: start.addingTimeInterval(Double(index + 1) * 30))
    }
    try log.end(at: start.addingTimeInterval(90))
    let session = try #require(log.history.first)
    let routine = SavedRoutine.from(name: "Empty bar", session: session)
    let kept = RoutineAdapter.adapt(routine, to: gym, log: log, mode: .adapt)
    #expect(kept.lifts.first?.needsWeightReview == false)
    #expect(kept.lifts.first?.topLoad == 45)
    #expect(kept.lifts.first?.sets == Array(bench.sets.prefix(2)))
    #expect(log.suggestion(for: .benchPress, in: gym)?.load == 45)

    // A six-rep warm-up never proves six working reps or a longer warm-up.
    for index in [0, 1] {
        var more = routine
        more.lifts[0].sets[index].reps += 1
        let adjusted = RoutineAdapter.adapt(more, to: gym, log: log, mode: .adapt)
        #expect(adjusted.lifts.first?.needsWeightReview == true)
        #expect(adjusted.lifts.first?.topLoad == nil)
    }
}

@Test func optionalProfileSeedsOnlyUnknownLiftsAndSurvivesReplayAndBackup() throws {
    var log = TrainingLog()
    var setup = TrainingSetup(log: log)
    setup.days = 3
    setup.details.preferredName = "  Ana Lee  "
    setup.details.experience = .experienced
    setup.details.age = .young
    let preview = try #require(SetupPlan(setup: setup, log: log, date: .now, activities: []))
    #expect(preview.rows.first { $0.id == .benchPress }?.suggestion?.load == 90)
    #expect(log.strengthProfile == nil && log.gym == nil)
    setup.details.references = familiarSets
    let personalized = try #require(SetupPlan(setup: setup, log: log, date: .now, activities: []))
    #expect(personalized.rows.first { $0.id == .benchPress }?.suggestion?.load == 165)
    try setup.apply(to: &log)
    let snapshot = try JSONEncoder().encode(log)
    var restored = try LogImportPreview.inspect(snapshot).log
    #expect(restored.strengthProfile?.preferredName == "Ana Lee")
    #expect(restored.strengthProfile?.experience == .experienced)
    #expect(restored.strengthProfile?.references == familiarSets)
    try restored.beginSetup()
    var revisited = TrainingSetup(log: restored)
    #expect(revisited.details == setup.details.normalized)
    revisited.details.preferredName = "   "
    revisited.details.age = .under18
    revisited.details.sex = .female
    try revisited.apply(to: &restored)
    #expect(restored.strengthProfile?.preferredName == nil)
    #expect(restored.strengthProfile?.sex == .female)
    #expect(restored.suggestion(for: .benchPress, in: setup.gym)?.load == 165)
    #expect(restored.suggestion(for: .floorPress, in: setup.gym) == nil)
    #expect(!StrengthProfile(preferredName: String(repeating: "a", count: StrengthProfile.nameLimit + 1)).isValid)
    #expect(!StrengthProfile(preferredName: "A\nB").isValid)
    let legacy = StrengthProfile(references: familiarSets)
    let data = try JSONEncoder().encode(legacy)
    #expect(!String(decoding: data, as: UTF8.self).contains("preferredName"))
    #expect(try JSONDecoder().decode(StrengthProfile.self, from: data) == legacy)
}

@MainActor @Test func bodyweightOnboardingAndReplayKeepOptionalBenchmarksAndPreserveHistory() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let file = LocalLog(url: dir.appending(path: "bw-replay.json"))
    let store = WorkoutStore(file: file)

    let bw = try #require(store.log.gyms.first { $0.name == "Bodyweight" })
    var draft = TrainingSetup(log: store.log)
    draft.days = 2
    draft.gym = bw
    draft.details.preferredName = "Sam"
    draft.details.references = [.benchPress: .init(load: 155, unit: .lb, reps: 5)]

    // Previewing before saving leaves the log untouched.
    let preview = try #require(store.setupPlan(for: draft))
    #expect(preview.gym == bw)
    #expect(!preview.rows.isEmpty)
    #expect(store.log.gym == nil)

    #expect(store.finishSetup(draft))
    #expect(store.log.gym == bw)
    #expect(store.log.strengthProfile?.references[.benchPress]?.load == 155)

    // Log a workout so we have history to preserve across onboarding replay.
    store.start()
    let pos = try #require(store.log.active?.next)
    let startedAt = try #require(store.log.active?.startedAt)
    #expect(store.save { try $0.record(pos, load: 0, reps: pos.target.reps, effort: 2, at: startedAt) })
    store.end()
    let savedHistory = store.log.history
    #expect(savedHistory.count == 1)

    // Replay onboarding with Bodyweight and empty benchmarks -> history preserved.
    #expect(store.replayOnboarding())
    var replayed = TrainingSetup(log: store.log)
    #expect(replayed.gym == bw)
    #expect(replayed.details.preferredName == "Sam")
    #expect(replayed.details.references[.benchPress]?.load == 155)
    replayed.details.references = [:]
    #expect(store.setupPlan(for: replayed) != nil)
    #expect(store.finishSetup(replayed))
    #expect(store.log.history == savedHistory)
    #expect(store.log.strengthProfile?.references.isEmpty == true)
}
