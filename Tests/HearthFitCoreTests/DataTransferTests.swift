import Foundation
import Testing
@testable import HearthFitCore

@Test func fullJSONExportAndImportRoundTripRestoresEverythingWithoutHealthImports() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let exportURL = dir.appending(path: "export.json")
    let importURL = dir.appending(path: "restored.json")

    var source = TrainingLog()
    var garageLB = Gym(name: "Garage LB", equipment: [.barbell, .bench, .rack, .dumbbells, .kettlebell], unit: .lb)
    garageLB.setInventory(try #require(.exact([45, 75, 115, 135])), for: .barbell)
    garageLB.setInventory(try #require(.exact([15, 25, 35])), for: .kettlebell)
    var hotelKG = Gym(name: "Hotel KG", equipment: [.dumbbells], unit: .kg)
    hotelKG.singleDumbbell = true
    hotelKG.setInventory(try #require(.exact([8, 12, 16])), for: .dumbbells)
    try source.saveGym(garageLB)
    try source.saveGym(hotelKG)
    try source.saveGym(garageLB)

    // Rotations, preferences + notes, strength profile, and Health settings (no imported workouts on disk)
    source.chooseMethod(.pushPullLegs)
    source.defaultSplit = .pull
    source.chooseMethod(.upperLower)
    source.defaultSplit = .upper
    source.minutes = 45
    try source.setPreference(.preferred, for: .benchPress, note: "Favorite lift")
    try source.setPreference(.excluded, for: .lateralRaise, note: "Shoulder pinch")
    try source.setPreference(.neutral, for: .curl, note: "Track tempo")
    source.strengthProfile = StrengthProfile(
        experience: .regular,
        age: .young,
        sex: nil,
        references: [.benchPress: StrengthReference(load: 135, unit: .lb, reps: 5)]
    )
    source.health = HealthSettings(importWorkouts: true, saveWorkouts: true, useForRecovery: false)

    // Completed LB session with warm-up + working sets + RIR + nil RIR
    let base = Date(timeIntervalSince1970: 1_760_000_000)
    let lbPlan = WorkoutPlan(
        gym: garageLB,
        split: .push,
        minutes: 45,
        lifts: [
            PlannedLift(exercise: .benchPress, sets: [
                SetTarget(load: 45, reps: 10, isWarmup: true),
                SetTarget(load: 115, reps: 5, isWarmup: false),
                SetTarget(load: 135, reps: 3, isWarmup: false)
            ])
        ],
        isReplay: true
    )
    try source.begin(lbPlan, at: base)
    try source.record(try #require(source.active?.next), load: 45, reps: 10, effort: nil, at: base.addingTimeInterval(30))
    try source.record(try #require(source.active?.next), load: 115, reps: 5, effort: 2, at: base.addingTimeInterval(120))
    try source.record(try #require(source.active?.next), load: 135, reps: 3, effort: 1, at: base.addingTimeInterval(240))
    try source.end(at: base.addingTimeInterval(300))

    // Completed KG single-dumbbell session
    try source.saveGym(hotelKG)
    let kgPlan = WorkoutPlan(
        gym: hotelKG,
        split: .legs,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .gobletSquat, sets: [SetTarget(load: 12, reps: 10, isWarmup: false)])
        ],
        isReplay: true
    )
    try source.begin(kgPlan, at: base.addingTimeInterval(3600))
    try source.record(try #require(source.active?.next), load: 12, reps: 10, effort: 3, at: base.addingTimeInterval(3660))
    try source.end(at: base.addingTimeInterval(3900))

    // Saved routines including varied reps and weightUnconfirmed
    try source.saveRoutine(SavedRoutine(
        name: "Varied Upper",
        split: .upper,
        minutes: 45,
        unit: .lb,
        sourceGymName: "Garage LB",
        defaultMode: .updateWeights,
        lifts: [
            SavedRoutineLift(exercise: .benchPress, pinned: true, sets: [
                SetTarget(load: 45, reps: 10, isWarmup: true),
                SetTarget(load: 95, reps: 12),
                SetTarget(load: 105, reps: 10),
                SetTarget(load: 115, reps: 8)
            ]),
            SavedRoutineLift(exercise: .curl, sets: [SetTarget(load: 0, reps: 10)], weightUnconfirmed: true)
        ]
    ))

    // Active workout left in progress during export
    try source.saveGym(garageLB)
    let activePlan = WorkoutPlan(
        gym: garageLB,
        split: .upper,
        minutes: 45,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 12)])]
    )
    try source.begin(activePlan, at: base.addingTimeInterval(7200))
    try source.record(try #require(source.active?.next), load: 0, reps: 12, effort: 2, at: base.addingTimeInterval(7260))

    let sourceFile = LocalLog(url: exportURL)
    try sourceFile.save(source)
    let exportedData = try Data(contentsOf: exportURL)
    let exportedText = String(decoding: exportedData, as: UTF8.self)
    #expect(!exportedText.contains("HealthWorkout"))
    #expect(!exportedText.contains("healthWorkouts"))

    let preview = try LogImportPreview.inspect(exportedData)
    #expect(preview.gymCount == source.gyms.count)
    #expect(preview.workoutCount == 2)
    #expect(preview.setCount == 5) // 4 completed history sets + 1 active logged set
    #expect(preview.routineCount == 1)
    #expect(preview.preferenceCount == 3) // 2 rated + 1 neutral with note
    #expect(preview.hasStrengthProfile)
    #expect(preview.hasActiveWorkout)
    #expect(preview.log == source)

    let restoreFile = LocalLog(url: importURL)
    try restoreFile.save(preview.log)
    let reloaded = try restoreFile.load()
    #expect(reloaded == source)
}

@Test func csvExportFormatSortingUnitsEffortAndRFC4180Escaping() throws {
    // Empty history -> header only with CRLF terminator
    let emptyCSV = CSVExporter.export(TrainingLog())
    #expect(emptyCSV == CSVExporter.header + "\r\n")

    // RFC-4180 escaping including CRLF grapheme cluster
    #expect(CSVExporter.escape("Bench press") == "Bench press")
    #expect(CSVExporter.escape("Press, incline") == "\"Press, incline\"")
    #expect(CSVExporter.escape("Say \"hi\"") == "\"Say \"\"hi\"\"\"")
    #expect(CSVExporter.escape("line1\nline2") == "\"line1\nline2\"")
    #expect(CSVExporter.escape("line1\rline2") == "\"line1\rline2\"")
    #expect(CSVExporter.escape("A\r\nB") == "\"A\r\nB\"")

    // Populate two sessions out of chronological insertion order (history[0] is newer)
    var log = TrainingLog()
    let lbGym = Gym(name: "LB Gym", equipment: [.barbell, .bench, .rack], unit: .lb)
    let kgGym = Gym(name: "KG Gym", equipment: [.dumbbells], unit: .kg)
    try log.saveGym(lbGym)
    try log.saveGym(kgGym)

    let t0 = Date(timeIntervalSince1970: 1_760_000_000) // 2025-10-09T08:53:20Z
    let fmt = ISO8601DateFormatter()
    fmt.formatOptions = [.withInternetDateTime]

    // Older LB session with warmup (nil effort) and working set (effort 2)
    try log.saveGym(lbGym)
    let lbPlan = WorkoutPlan(
        gym: lbGym,
        split: .push,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .benchPress, sets: [
                SetTarget(load: 45, reps: 10, isWarmup: true),
                SetTarget(load: 135.5, reps: 5, isWarmup: false)
            ])
        ],
        isReplay: true
    )
    // Use a gym that supports 135.5 (2.5 step works for 135.5? No, 0.5 step does!)
    var lbMicro = lbGym
    lbMicro.bar = LoadRange(minimum: 45, increment: 0.5, maximum: 315)
    try log.saveGym(lbMicro)
    let microPlan = WorkoutPlan(gym: lbMicro, split: lbPlan.split, minutes: lbPlan.minutes, lifts: lbPlan.lifts, isReplay: true)
    try log.begin(microPlan, at: t0)
    let s1 = t0.addingTimeInterval(30)
    let s2 = t0.addingTimeInterval(90)
    try log.record(try #require(log.active?.next), load: 45, reps: 10, effort: nil, at: s1)
    try log.record(try #require(log.active?.next), load: 135.5, reps: 5, effort: 2, at: s2)
    try log.end(at: t0.addingTimeInterval(200))

    // Newer KG session with same timestamp tie-break check & kg preserved
    try log.saveGym(kgGym)
    let kgPlan = WorkoutPlan(
        gym: kgGym,
        split: .pull,
        minutes: 30,
        lifts: [PlannedLift(exercise: .curl, sets: [SetTarget(load: 12.5, reps: 10, isWarmup: false)])],
        isReplay: true
    )
    let s3 = t0.addingTimeInterval(3600)
    try log.begin(kgPlan, at: s3)
    try log.record(try #require(log.active?.next), load: 12.5, reps: 10, effort: 1, at: s3)
    try log.end(at: s3.addingTimeInterval(120))

    // Add an active workout with 1 logged set (M2)
    let activeTime = t0.addingTimeInterval(7200)
    let activePlan = WorkoutPlan(
        gym: kgGym,
        split: .pull,
        minutes: 30,
        lifts: [PlannedLift(exercise: .curl, sets: [SetTarget(load: 12.5, reps: 12, isWarmup: false)])],
        isReplay: true
    )
    try log.begin(activePlan, at: activeTime)
    try log.record(try #require(log.active?.next), load: 12.5, reps: 12, effort: 3, at: activeTime.addingTimeInterval(10))

    // Verify in-memory Health workout never enters CSV, active set IS included, decimals use "." (M3), CRLF (L1)
    let csv = CSVExporter.export(log)
    #expect(csv.hasSuffix("\r\n"))
    let lines = csv.components(separatedBy: "\r\n")
    #expect(lines.count == 6) // header + 3 history + 1 active + trailing empty
    #expect(lines[0] == "date,exercise,set_type,weight,unit,reps,effort")
    #expect(lines[1] == "\(fmt.string(from: s1)),Bench press,warmup,45,lb,10,")
    #expect(lines[2] == "\(fmt.string(from: s2)),Bench press,working,135.5,lb,5,2")
    #expect(lines[3] == "\(fmt.string(from: s3)),Dumbbell curl,working,12.5,kg,10,1")
    #expect(lines[4] == "\(fmt.string(from: activeTime.addingTimeInterval(10))),Dumbbell curl,working,12.5,kg,12,3")
    #expect(lines[5] == "")
    #expect(!lines[3].contains("12,5"))
}

@Test func importRejectsCorruptWrongVersionInvalidAndOversizedPayloadsSafely() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let existingURL = dir.appending(path: "training.json")
    let file = LocalLog(url: existingURL)
    var baseline = TrainingLog()
    try baseline.setPreference(.preferred, for: .pushUp, note: "Keep me")
    try file.save(baseline)
    let diskBefore = try Data(contentsOf: existingURL)

    // 1. Corrupt JSON
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(Data("{not valid json".utf8))
    }

    // 2. Wrong version
    let wrongVersion = Data(String(decoding: diskBefore, as: UTF8.self)
        .replacingOccurrences(of: "\"version\":1", with: "\"version\":99").utf8)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(wrongVersion)
    }

    // 3. Invalid gym name inside JSON
    var badGymLog = baseline
    badGymLog.gyms[0].name = "   "
    let badGymData = try JSONEncoder().encode(badGymLog)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(badGymData)
    }

    // 4. Invalid routine inside JSON (duplicate exercises)
    var badRoutineLog = baseline
    badRoutineLog.routines = [SavedRoutine(
        name: "Bad",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)]),
            SavedRoutineLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 8)])
        ]
    )]
    let badRoutineData = try JSONEncoder().encode(badRoutineLog)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(badRoutineData)
    }

    // 5. Oversized payload (> 25 MiB)
    let oversized = Data(repeating: 0x20, count: LogImportPreview.maxImportBytes + 1)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(oversized)
    }

    // Existing disk file is completely untouched
    #expect(try Data(contentsOf: existingURL) == diskBefore)
}

@MainActor
private final class ImportTestHealthClient: WorkoutHealthClient {
    var available = true
    var canWrite = true
    var earliestReadDate: Date?
    var samples: [HealthWorkout] = []
    var writes: [StrengthWorkout] = []
    var onAuthorize: (() async -> Void)?
    var onWorkouts: (() async -> Void)?
    var onSave: (() async -> Void)?

    func authorize(read: Bool, write: Bool) async throws {
        if let onAuthorize {
            self.onAuthorize = nil
            await onAuthorize()
        }
    }
    func workouts() async throws -> [HealthWorkout] {
        if let onWorkouts {
            self.onWorkouts = nil
            await onWorkouts()
        }
        return samples
    }
    func save(_ workout: StrengthWorkout) async throws {
        writes.append(workout)
        if let onSave {
            self.onSave = nil
            await onSave()
        }
    }
}

@MainActor @Test func workoutStoreExportImportRoundTripClearsHealthAndProtectsActiveWorkout() async throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let storeAURL = dir.appending(path: "storeA.json")
    let storeBURL = dir.appending(path: "storeB.json")
    let storeA = WorkoutStore(file: LocalLog(url: storeAURL))

    // Populate Store A with custom gym, rotations, prefs/notes, strength profile, routine, and completed workout
    var garage = Gym(name: "Garage A", equipment: [.barbell, .bench, .rack, .dumbbells], unit: .lb)
    garage.setInventory(try #require(.exact([45, 95, 135, 185])), for: .barbell)
    #expect(storeA.choose(garage))
    #expect(storeA.chooseMethod(.pushPullLegs))
    #expect(storeA.save { $0.defaultSplit = .pull })
    #expect(storeA.chooseMethod(.upperLower))
    #expect(storeA.save { $0.defaultSplit = .upper })
    storeA.setDuration(45)
    #expect(storeA.setPreference(.preferred, for: .benchPress, note: "Primary push"))
    #expect(storeA.setPreference(.excluded, for: .lateralRaise, note: "Shoulder"))
    #expect(storeA.setStrengthProfile(StrengthProfile(
        experience: .experienced,
        age: .young,
        sex: nil,
        references: [.benchPress: StrengthReference(load: 185, unit: .lb, reps: 5)]
    )))
    #expect(storeA.save { $0.weeklyGoal = [.push: 15, .pull: 14, .legs: 12] })

    let base = Date(timeIntervalSince1970: 1_760_000_000)
    let planA = WorkoutPlan(
        gym: garage,
        split: .push,
        minutes: 45,
        lifts: [PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 135, reps: 5, isWarmup: false)
        ])],
        isReplay: true
    )
    #expect(storeA.save { try $0.begin(planA, at: base) })
    while let pos = storeA.log.active?.next {
        let t = planA.lifts[pos.lift].sets[pos.set]
        #expect(storeA.save { try $0.record(pos, load: t.load, reps: t.reps, effort: 2, at: base.addingTimeInterval(60)) })
    }
    storeA.end()
    let finished = try #require(storeA.log.history.first)
    #expect(storeA.saveSessionAsRoutine(finished, name: "Garage Bench", pinned: [.benchPress], defaultMode: .exact))

    // Store B starts with in-memory Health imports enabled
    let clientB = ImportTestHealthClient()
    let run = HealthWorkout(
        id: UUID(),
        title: "Running",
        activity: .run,
        source: "Synthetic Runner",
        startedAt: Date.now.addingTimeInterval(-3600),
        endedAt: Date.now,
        duration: 3600,
        distanceMeters: 8000,
        kilocalories: 450,
        fromHearthFit: false
    )
    clientB.samples = [run]
    let storeB = WorkoutStore(file: LocalLog(url: storeBURL), healthClient: clientB)
    #expect(storeB.choose(Gym.starters[2]))
    await storeB.health.set(.read, enabled: true, in: storeB)
    #expect(!storeB.health.workouts.isEmpty)

    // 1. Corrupt, oversized, and missing files throw without changing storeB.log
    let logBeforeErrors = storeB.log
    let corruptURL = dir.appending(path: "corrupt.json")
    try Data("nope".utf8).write(to: corruptURL)
    #expect(throws: TrainingError.incompatibleFile) {
        try storeB.inspectImport(from: corruptURL)
    }
    let oversizedURL = dir.appending(path: "oversized.json")
    try Data(repeating: 0x20, count: LogImportPreview.maxImportBytes + 1).write(to: oversizedURL)
    #expect(throws: TrainingError.incompatibleFile) {
        try storeB.inspectImport(from: oversizedURL)
    }
    let missingURL = dir.appending(path: "missing.json")
    #expect(throws: Error.self) {
        try storeB.inspectImport(from: missingURL)
    }
    #expect(storeB.log == logBeforeErrors)

    // 2. applyImport is refused while storeB has an active workout (leaves active session & disk untouched)
    let preview = try storeB.inspectImport(from: storeA.logURL)
    storeB.start()
    let activeID = try #require(storeB.log.active?.id)
    let diskWhileActive = try Data(contentsOf: storeBURL)
    storeB.message = nil
    #expect(!storeB.applyImport(preview))
    #expect(storeB.message == TrainingError.active.errorDescription)
    #expect(storeB.log.active?.id == activeID)
    #expect(try Data(contentsOf: storeBURL) == diskWhileActive)
    storeB.end() // discard empty active workout

    // 3. Applying import restores 100% of Store A state, matches CSV export, and clears Health imports
    #expect(storeB.applyImport(preview))
    #expect(storeB.log.gyms == storeA.log.gyms)
    #expect(storeB.log.history == storeA.log.history)
    #expect(storeB.log.savedRoutines == storeA.log.savedRoutines)
    #expect(storeB.log.preferences == storeA.log.preferences)
    #expect(storeB.log.preferenceNotes == storeA.log.preferenceNotes)
    #expect(storeB.log.strengthProfile == storeA.log.strengthProfile)
    #expect(storeB.log.minutes == storeA.log.minutes)
    #expect(storeB.log.defaultSplit == storeA.log.defaultSplit)
    #expect(storeB.log.pausedDays == storeA.log.pausedDays)
    #expect(storeB.log.weeklyGoal == storeA.log.weeklyGoal)
    #expect(storeB.log.health == nil)
    #expect(storeB.csvExport == storeA.csvExport)
    #expect(storeB.health.workouts.isEmpty)
}

@MainActor @Test func milestoneThreeRegressionsC1C2H1H2H3AndRollback() async throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let existingURL = dir.appending(path: "existing.json")
    let file = LocalLog(url: existingURL)
    let gym = Gym.starters[2]
    let validPlan = WorkoutPlan(
        gym: gym,
        split: .full,
        minutes: 30,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])]
    )
    var baseline = TrainingLog()
    try baseline.saveGym(gym)
    try file.save(baseline)
    let diskBefore = try Data(contentsOf: existingURL)

    // C1: Active workout with selectedGymID == nil rejected
    var nilSelectedLog = baseline
    try nilSelectedLog.begin(validPlan, at: Date(timeIntervalSince1970: 1_760_000_000))
    nilSelectedLog.selectedGymID = nil
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try JSONEncoder().encode(nilSelectedLog))
    }

    // C1: Active workout with mismatched active.plan.gym != selected gym rejected
    var mismatchedGymLog = baseline
    try mismatchedGymLog.begin(validPlan, at: Date(timeIntervalSince1970: 1_760_000_000))
    let selectedIndex = try #require(mismatchedGymLog.gyms.firstIndex { $0.id == mismatchedGymLog.selectedGymID })
    mismatchedGymLog.gyms[selectedIndex].name = "Different Name"
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try JSONEncoder().encode(mismatchedGymLog))
    }

    // C2: Extreme restUntil (1e30) and invalid plan.minutes (999) rejected
    var baseActive = baseline
    try baseActive.begin(validPlan, at: Date(timeIntervalSince1970: 1_760_000_000))
    try baseActive.record(try #require(baseActive.active?.next), load: 0, reps: 10, at: Date(timeIntervalSince1970: 1_760_000_030))
    let activeObj = try JSONSerialization.jsonObject(with: JSONEncoder().encode(baseActive)) as! [String: Any]

    var extremeRest = activeObj
    var act1 = extremeRest["active"] as! [String: Any]
    act1["restUntil"] = 1e30
    extremeRest["active"] = act1
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try JSONSerialization.data(withJSONObject: extremeRest))
    }

    var badMinutes = activeObj
    var act2 = badMinutes["active"] as! [String: Any]
    var plan2 = act2["plan"] as! [String: Any]
    plan2["minutes"] = 999
    act2["plan"] = plan2
    badMinutes["active"] = act2
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try JSONSerialization.data(withJSONObject: badMinutes))
    }

    // H2: Duplicate planned exercises rejected by inspect, AND CSVExporter never traps on synthetic duplicate input
    let dupLift = PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])
    let dupPlan = WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: [dupLift, dupLift])
    var dupSession = try TrainingSession(plan: dupPlan, startedAt: Date(timeIntervalSince1970: 1_760_000_000))
    try dupSession.record(try #require(dupSession.next), load: 0, reps: 10, effort: 2, at: Date(timeIntervalSince1970: 1_760_000_030))
    try dupSession.finish(at: Date(timeIntervalSince1970: 1_760_000_060))
    var dupLog = baseline
    var dupObj = try JSONSerialization.jsonObject(with: JSONEncoder().encode(dupLog)) as! [String: Any]
    dupObj["history"] = [try JSONSerialization.jsonObject(with: JSONEncoder().encode(dupSession))]
    let dupData = try JSONSerialization.data(withJSONObject: dupObj)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(dupData)
    }
    // Decode directly bypassing LocalLog.decode to verify CSVExporter never traps on duplicate planned lifts
    dupLog = try JSONDecoder().decode(TrainingLog.self, from: dupData)
    let dupCSV = CSVExporter.export(dupLog)
    #expect(dupCSV.components(separatedBy: "\r\n").count == 3)

    // Existing disk file untouched after all rejections
    #expect(try Data(contentsOf: existingURL) == diskBefore)

    // H3: Backup with health.saveWorkouts = true + pending workout imports with health == nil and triggers 0 writes
    var healthBackup = baseline
    try healthBackup.begin(validPlan, at: Date.now.addingTimeInterval(-600))
    try healthBackup.record(try #require(healthBackup.active?.next), load: 0, reps: 10, effort: 2, at: Date.now.addingTimeInterval(-540))
    healthBackup.health = HealthSettings(importWorkouts: true, saveWorkouts: true, useForRecovery: true)
    try healthBackup.end(at: Date.now.addingTimeInterval(-300))
    #expect(healthBackup.health?.pending.count == 1)

    let h3Client = ImportTestHealthClient()
    let h3Store = WorkoutStore(file: LocalLog(url: dir.appending(path: "h3.json")), healthClient: h3Client)
    let h3Preview = try LogImportPreview.inspect(try JSONEncoder().encode(healthBackup))
    #expect(h3Store.applyImport(h3Preview))
    #expect(h3Store.log.health == nil)
    await h3Store.health.refresh(in: h3Store)
    #expect(h3Client.writes.isEmpty)

    // H1: In-flight Health refresh started BEFORE applyImport cannot repopulate workouts after replacement
    let h1Client = ImportTestHealthClient()
    h1Client.samples = [HealthWorkout(
        id: UUID(),
        title: "Stale Run",
        activity: .run,
        source: "Synthetic",
        startedAt: Date.now.addingTimeInterval(-3600),
        endedAt: Date.now,
        duration: 3600,
        distanceMeters: 5000,
        kilocalories: 300,
        fromHearthFit: false
    )]
    let h1Store = WorkoutStore(file: LocalLog(url: dir.appending(path: "h1.json")), healthClient: h1Client)
    #expect(h1Store.choose(gym))
    await h1Store.health.set(.read, enabled: true, in: h1Store)
    #expect(h1Store.health.workouts.count == 1)
    let cleanPreview = try LogImportPreview.inspect(try JSONEncoder().encode(baseline))
    h1Client.onWorkouts = {
        _ = h1Store.applyImport(cleanPreview)
    }
    await h1Store.health.refresh(in: h1Store)
    #expect(h1Store.log.health == nil)
    #expect(h1Store.health.workouts.isEmpty)
    #expect(h1Client.writes.isEmpty)

    // M1: Failed-write rollback on applyImport with a healthy loaded store (read-only parent dir)
    let roDir = dir.appending(path: "readonly")
    try FileManager.default.createDirectory(at: roDir, withIntermediateDirectories: true)
    let roURL = roDir.appending(path: "training.json")
    let roStore = WorkoutStore(file: LocalLog(url: roURL))
    #expect(!roStore.loadFailed)
    #expect(roStore.choose(gym))
    let beforeFail = roStore.log
    try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: roDir.path)
    defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: roDir.path) }
    #expect(!roStore.applyImport(cleanPreview))
    #expect(roStore.log == beforeFail)

    // C2: Future-dated active session (tomorrow) rejected by LogImportPreview.inspect
    var futureLog = baseline
    let tomorrow = Date.now.addingTimeInterval(24 * 3600)
    try futureLog.begin(validPlan, at: tomorrow)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(try JSONEncoder().encode(futureLog))
    }

    // H1: In-flight HealthSync.set(.both, enabled: true) during applyImport does NOT enable Health or populate workouts
    let authClient = ImportTestHealthClient()
    authClient.samples = h1Client.samples
    let authStore = WorkoutStore(file: LocalLog(url: dir.appending(path: "h1-auth.json")), healthClient: authClient)
    #expect(authStore.choose(gym))
    authClient.onAuthorize = {
        _ = authStore.applyImport(cleanPreview)
    }
    await authStore.health.set(.both, enabled: true, in: authStore)
    #expect(authStore.log.health == nil)
    #expect(authStore.health.workouts.isEmpty)

    // H1: In-flight writePending completion during applyImport does NOT mutate replacement log's health
    let saveClient = ImportTestHealthClient()
    let saveStore = WorkoutStore(file: LocalLog(url: dir.appending(path: "h1-save.json")), healthClient: saveClient)
    #expect(saveStore.choose(gym))
    await saveStore.health.set(.write, enabled: true, in: saveStore)
    let tSave = Date.now.addingTimeInterval(-120)
    #expect(saveStore.save { try $0.begin(validPlan, at: tSave) })
    let savePos = try #require(saveStore.log.active?.next)
    #expect(saveStore.save {
        try $0.record(savePos, load: 0, reps: 10, effort: 2, at: tSave.addingTimeInterval(30))
        try $0.end(at: tSave.addingTimeInterval(60))
    })
    #expect(saveStore.log.health?.pending.count == 1)
    saveClient.onSave = {
        _ = saveStore.applyImport(cleanPreview)
    }
    await saveStore.health.refresh(in: saveStore)
    #expect(saveStore.log.health == nil)
    #expect(saveStore.log.history.isEmpty)
}
