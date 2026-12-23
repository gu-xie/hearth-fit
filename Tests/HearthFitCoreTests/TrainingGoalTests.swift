import Foundation
import Testing
@testable import HearthFitCore

@MainActor @Test func trainingGoalChangesSchemesAndRepsWhilePreservingHeavyWarmups() throws {
    var gym = Gym(name: "Full", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)

    // Balanced (legacy nil default).
    let freshLog = TrainingLog()
    #expect(freshLog.goal == nil)
    #expect(freshLog.effectiveGoal == .balanced)
    #expect(Exercise.benchPress.defaultScheme(for: .balanced) == .rampPyramid)
    #expect(Exercise.floorPress.defaultScheme(for: .balanced) == .straight)
    #expect(Exercise.curl.defaultScheme(for: .balanced) == .straight)
    #expect(LoadingSchemeBuilder.straightReps(for: .benchPress, goal: .balanced) == 5)
    #expect(LoadingSchemeBuilder.straightReps(for: .floorPress, goal: .balanced) == 10)
    #expect(LoadingSchemeBuilder.straightReps(for: .curl, goal: .balanced) == 10)

    // Strength & Hypertrophy defaults.
    #expect(Exercise.benchPress.defaultScheme(for: .strength) == .rampPyramid)
    #expect(Exercise.floorPress.defaultScheme(for: .strength) == .straight)
    #expect(Exercise.legPress.defaultScheme(for: .strength) == .topSetBackOff)
    #expect(Exercise.curl.defaultScheme(for: .strength) == .straight)
    #expect(LoadingSchemeBuilder.straightReps(for: .curl, goal: .strength) == 8)

    for ex in [Exercise.benchPress, .floorPress, .curl] {
        #expect(ex.defaultScheme(for: .hypertrophy) == .doubleProgression)
    }
    #expect(LoadingSchemeBuilder.straightReps(for: .benchPress, goal: .hypertrophy) == 8)
    #expect(LoadingSchemeBuilder.straightReps(for: .floorPress, goal: .hypertrophy) == 10)
    #expect(LoadingSchemeBuilder.straightReps(for: .curl, goal: .hypertrophy) == 12)

    // All 108 combinations (9 heavy compounds x 3 goals x 4 schemes) retain canonical warm-ups at 135 lb.
    let heavyExercises = Exercise.allCases.filter(\.heavy)
    #expect(heavyExercises.count == 9)
    var comboCount = 0
    for exercise in heavyExercises {
        for goal in TrainingGoal.allCases {
            for scheme in LoadingScheme.allCases {
                let lift = try PlannedLift.build(
                    exercise, in: gym, topLoad: 135, light: false, scheme: scheme, goal: goal
                )
                #expect(lift.hasCanonicalWarmups)
                #expect(lift.warmups >= 3)
                comboCount += 1
            }
        }
    }
    #expect(comboCount == 108)

    // Explicit loadingSchemes overrides survive goal changes; active workouts and saved routines are untouched.
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let file = LocalLog(url: dir.appending(path: "goal.json"))
    let store = WorkoutStore(file: file)
    let bw = Gym(name: "BW", equipment: [], unit: .lb)
    #expect(store.choose(bw))
    #expect(store.saveCurrentDraftAsRoutine(name: "Keep Routine"))
    let savedRoutineSnapshot = store.savedRoutines
    store.setLoadingScheme(.topSetBackOff, for: .pushUp)
    store.start()
    let activeSnapshot = store.log.active

    #expect(store.setGoal(.hypertrophy))
    #expect(store.log.goal == .hypertrophy)
    #expect(store.log.effectiveGoal == .hypertrophy)
    #expect(store.log.loadingScheme(for: .pushUp) == .topSetBackOff)
    #expect(store.log.active == activeSnapshot)
    #expect(store.savedRoutines == savedRoutineSnapshot)

    let reloaded = try file.load()
    #expect(reloaded.goal == .hypertrophy)
    #expect(reloaded.effectiveGoal == .hypertrophy)

    #expect(store.setGoal(.strength))
    let decoded = try JSONDecoder().decode(TrainingLog.self, from: try JSONEncoder().encode(store.log))
    #expect(decoded.goal == .strength)
    #expect(decoded.effectiveGoal == .strength)
}

@Test func goalAwareReferenceSuggestionsMatchPrescribedTopSetReps() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    var gym = Gym(name: "Home", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)

    var profile = StrengthProfile()
    profile.references[.floorPress] = StrengthReference(load: 40, unit: .lb, reps: 6)
    profile.references[.benchPress] = StrengthReference(load: 135, unit: .lb, reps: 3)

    // Under .strength: floorPress (.topSetBackOff, 6-rep top set) repeats 40 lb (NOT .missedReps).
    var strengthLog = TrainingLog()
    try strengthLog.saveGym(gym)
    strengthLog.strengthProfile = profile
    strengthLog.setGoal(.strength)
    let strengthFloor = try #require(strengthLog.suggestion(for: .floorPress, in: gym, at: now))
    #expect(strengthFloor.load == 40)
    #expect(strengthFloor.change == .repeatLoad)

    // Under .hypertrophy: benchPress (.doubleProgression, 5-rep start) reduces load with .missedReps.
    var hyperLog = TrainingLog()
    try hyperLog.saveGym(gym)
    hyperLog.strengthProfile = profile
    hyperLog.setGoal(.hypertrophy)
    let hyperBench = try #require(hyperLog.suggestion(for: .benchPress, in: gym, at: now))
    #expect(hyperBench.change == .missedReps)
    #expect((hyperBench.load ?? 999) < 135)

    // Under .balanced: benchPress 135 x 3 repeats 135 lb, floorPress 40 x 10 repeats 40 lb.
    var balancedLog = TrainingLog()
    try balancedLog.saveGym(gym)
    var balancedProfile = StrengthProfile()
    balancedProfile.references[.benchPress] = StrengthReference(load: 135, unit: .lb, reps: 3)
    balancedProfile.references[.floorPress] = StrengthReference(load: 40, unit: .lb, reps: 10)
    balancedLog.strengthProfile = balancedProfile
    balancedLog.setGoal(.balanced)

    let balBench = try #require(balancedLog.suggestion(for: .benchPress, in: gym, at: now))
    #expect(balBench.load == 135)
    #expect(balBench.change == .repeatLoad)

    let balFloor = try #require(balancedLog.suggestion(for: .floorPress, in: gym, at: now))
    #expect(balFloor.load == 40)
    #expect(balFloor.change == .repeatLoad)
}

@Test func uniqueSessionAndLoggedSetIDsValidatedWithLegacyNilCompatibility() throws {
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let bw = Gym(name: "BW", equipment: [], unit: .lb)

    func makeFinishedLog() throws -> TrainingLog {
        var log = TrainingLog()
        try log.saveGym(bw)
        let plan = WorkoutPlan(
            gym: bw,
            split: .push,
            minutes: 20,
            lifts: [PlannedLift(exercise: .pushUp, sets: [
                SetTarget(load: 0, reps: 10),
                SetTarget(load: 0, reps: 10),
            ])],
            isReplay: true
        )
        try log.begin(plan, at: now.addingTimeInterval(-600))
        let p0 = try #require(log.active?.next)
        try log.record(p0, load: 0, reps: 10, effort: 2, at: now.addingTimeInterval(-540))
        let p1 = try #require(log.active?.next)
        try log.record(p1, load: 0, reps: 10, effort: 2, at: now.addingTimeInterval(-480))
        try log.end(at: now.addingTimeInterval(-300))
        return log
    }

    // Newly recorded sets receive unique non-nil UUIDs.
    let fresh = try makeFinishedLog()
    #expect(fresh.isValid)
    let firstSession = try #require(fresh.history.first)
    let recordedIDs = firstSession.completed.compactMap(\.id)
    #expect(recordedIDs.count == 2)
    #expect(Set(recordedIDs).count == 2)

    // Legacy JSON omitting LoggedSet.id decodes cleanly with id == nil and passes isValid + inspect.
    let freshData = try JSONEncoder().encode(fresh)
    var legacyObj = try #require(try JSONSerialization.jsonObject(with: freshData) as? [String: Any])
    var legacyHistory = try #require(legacyObj["history"] as? [[String: Any]])
    var legacyCompleted = try #require(legacyHistory[0]["completed"] as? [[String: Any]])
    for i in legacyCompleted.indices {
        legacyCompleted[i].removeValue(forKey: "id")
    }
    legacyHistory[0]["completed"] = legacyCompleted
    legacyObj["history"] = legacyHistory
    let legacyData = try JSONSerialization.data(withJSONObject: legacyObj)
    let legacyPreview = try LogImportPreview.inspect(legacyData, now: now)
    #expect(legacyPreview.log.isValid)
    #expect(legacyPreview.log.history[0].completed.allSatisfy { $0.id == nil })

    // Duplicate session UUID in history rejected by isValid and LogImportPreview.inspect.
    var dupHistObj = try #require(try JSONSerialization.jsonObject(with: freshData) as? [String: Any])
    let hist = try #require(dupHistObj["history"] as? [[String: Any]])
    dupHistObj["history"] = [hist[0], hist[0]]
    let dupHistData = try JSONSerialization.data(withJSONObject: dupHistObj)
    #expect(throws: TrainingError.incompatibleFile) {
        _ = try LocalLog.decode(dupHistData)
    }
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(dupHistData, now: now)
    }

    // Duplicate session UUID across history + active rejected by LocalLog.decode and LogImportPreview.inspect.
    var dupActiveObj = try #require(try JSONSerialization.jsonObject(with: freshData) as? [String: Any])
    var activeCopy = hist[0]
    activeCopy.removeValue(forKey: "finishedAt")
    dupActiveObj["active"] = activeCopy
    let dupActiveData = try JSONSerialization.data(withJSONObject: dupActiveObj)
    #expect(throws: TrainingError.incompatibleFile) {
        _ = try LocalLog.decode(dupActiveData)
    }
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(dupActiveData, now: now)
    }

    // Duplicate non-nil LoggedSet.id rejected by LocalLog.decode and LogImportPreview.inspect.
    var dupSetObj = try #require(try JSONSerialization.jsonObject(with: freshData) as? [String: Any])
    var dupSetHist = try #require(dupSetObj["history"] as? [[String: Any]])
    var dupSets = try #require(dupSetHist[0]["completed"] as? [[String: Any]])
    let firstSetID = try #require(dupSets[0]["id"])
    dupSets[1]["id"] = firstSetID
    dupSetHist[0]["completed"] = dupSets
    dupSetObj["history"] = dupSetHist
    let dupSetData = try JSONSerialization.data(withJSONObject: dupSetObj)
    #expect(throws: TrainingError.incompatibleFile) {
        _ = try LocalLog.decode(dupSetData)
    }
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(dupSetData, now: now)
    }
    // Also verify TrainingLog.isValid directly on a JSONDecoder-decoded duplicate-ID log.
    let rawDupDecoded = try JSONDecoder().decode(TrainingLog.self, from: dupHistData)
    #expect(!rawDupDecoded.isValid)
    let rawDupActive = try JSONDecoder().decode(TrainingLog.self, from: dupActiveData)
    #expect(!rawDupActive.isValid)
    let rawDupSet = try JSONDecoder().decode(TrainingLog.self, from: dupSetData)
    #expect(!rawDupSet.isValid)
}
