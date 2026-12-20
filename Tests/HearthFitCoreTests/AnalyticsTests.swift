import Foundation
import Testing
@testable import HearthFitCore

@Test func generationVariabilityCasesLabelsAndCodable() throws {
    #expect(GenerationVariability.allCases == [.low, .balanced, .high])
    #expect(GenerationVariability.low.label == "Consistent")
    #expect(GenerationVariability.balanced.label == "Balanced")
    #expect(GenerationVariability.high.label == "Varied")
    for mode in GenerationVariability.allCases {
        #expect(!mode.summary.isEmpty)
        let data = try JSONEncoder().encode(mode)
        #expect(try JSONDecoder().decode(GenerationVariability.self, from: data) == mode)
    }
}

@Test func epleyEstimatedOneRMHandlesEdgeCasesAndThirtyRepCap() {
    #expect(StrengthAnalytics.estimatedOneRM(load: 0, reps: 5) == 0)
    #expect(StrengthAnalytics.estimatedOneRM(load: -10, reps: 5) == 0)
    #expect(StrengthAnalytics.estimatedOneRM(load: .nan, reps: 5) == 0)
    #expect(StrengthAnalytics.estimatedOneRM(load: .infinity, reps: 5) == 0)
    #expect(StrengthAnalytics.estimatedOneRM(load: 100, reps: 0) == 0)
    #expect(StrengthAnalytics.estimatedOneRM(load: 100, reps: -3) == 0)

    // 1 rep returns load verbatim.
    #expect(StrengthAnalytics.estimatedOneRM(load: 225, reps: 1) == 225)
    // 5 reps: 100 * (1 + 5/30)
    #expect(abs(StrengthAnalytics.estimatedOneRM(load: 100, reps: 5) - (100.0 * 35.0 / 30.0)) < 1e-9)
    // 30+ rep cap: 30 reps and 50 reps return identical 2x load.
    #expect(abs(StrengthAnalytics.estimatedOneRM(load: 100, reps: 30) - 200.0) < 1e-9)
    #expect(abs(StrengthAnalytics.estimatedOneRM(load: 100, reps: 50) - 200.0) < 1e-9)
}

@Test func manualRecoveryOverrideValidityAndFortyEightHourExpiry() {
    let base = Date(timeIntervalSince1970: 1_765_000_000)

    let valid = ManualRecoveryOverride(value: 75, setAt: base)
    #expect(valid.isValid)
    #expect(valid.isActive(at: base))
    #expect(valid.isActive(at: base.addingTimeInterval(48 * 3600)))
    #expect(!valid.isActive(at: base.addingTimeInterval(48 * 3600 + 1)))
    #expect(!valid.isActive(at: base.addingTimeInterval(-1)))

    #expect(ManualRecoveryOverride(value: 0, setAt: base).isValid)
    #expect(ManualRecoveryOverride(value: 100, setAt: base).isValid)
    #expect(!ManualRecoveryOverride(value: -1, setAt: base).isValid)
    #expect(!ManualRecoveryOverride(value: 101, setAt: base).isValid)
    #expect(!ManualRecoveryOverride(value: 50, setAt: Date(timeIntervalSinceReferenceDate: 2e11)).isValid)
    #expect(!ManualRecoveryOverride(value: 50, setAt: Date(timeIntervalSinceReferenceDate: .infinity)).isValid)
}

@Test func strengthScoresFormulaCrossUnitConversionAndZeroNaN() throws {
    let empty = StrengthAnalytics.scores(from: [], unit: .lb)
    #expect(!empty.hasData)
    #expect(empty.overall == 0)
    #expect(empty.byGroup[.push] == 0)
    #expect(empty.byGroup[.pull] == 0)
    #expect(empty.byGroup[.legs] == 0)

    var lbGym = Gym(name: "LB Home", equipment: [.barbell, .rack, .bench], unit: .lb)
    lbGym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    var kgGym = Gym(name: "KG Travel", equipment: [.barbell, .rack, .bench], unit: .kg)
    kgGym.setInventory(LoadRange(minimum: 20, increment: 2.5, maximum: 150), for: .barbell)

    func finishedSession(
        gym: Gym,
        split: Split,
        exercise: Exercise,
        sets: [(load: Double, reps: Int, warmup: Bool)],
        at date: Date
    ) throws -> TrainingSession {
        let targets = sets.map { SetTarget(load: $0.load, reps: $0.reps, isWarmup: $0.warmup) }
        let plan = WorkoutPlan(
            gym: gym,
            split: split,
            minutes: 30,
            lifts: [PlannedLift(exercise: exercise, sets: targets)],
            isReplay: true
        )
        var session = try TrainingSession(plan: plan, startedAt: date)
        for (idx, set) in sets.enumerated() {
            let pos = try #require(session.next)
            try session.record(pos, load: set.load, reps: set.reps, effort: 2, at: date.addingTimeInterval(Double(idx) * 60))
        }
        try session.finish(at: date.addingTimeInterval(1200))
        return session
    }

    let t0 = Date(timeIntervalSince1970: 1_760_000_000)
    // Push: Bench Press session 1 (warm-up ignored, working 100 lb x 5 -> 116.6667 lb)
    let bench1 = try finishedSession(
        gym: lbGym,
        split: .push,
        exercise: .benchPress,
        sets: [(load: 45, reps: 10, warmup: true), (load: 100, reps: 5, warmup: false)],
        at: t0
    )
    // Push: Bench Press session 2 in KG (60 kg x 5 -> 132.277 lb x 5 -> 154.323 lb -> PR & +delta!)
    let bench2 = try finishedSession(
        gym: kgGym,
        split: .push,
        exercise: .benchPress,
        sets: [(load: 60, reps: 5, warmup: false)],
        at: t0.addingTimeInterval(3 * 86_400)
    )
    // Pull: Barbell Row session 1 (150 lb x 6 -> 180 lb, 1 session)
    let row1 = try finishedSession(
        gym: lbGym,
        split: .pull,
        exercise: .barbellRow,
        sets: [(load: 150, reps: 6, warmup: false)],
        at: t0.addingTimeInterval(86_400)
    )
    // Pull: Barbell Row session 2 (same 150 lb x 6 -> flat delta, 2 sessions)
    let row2 = try finishedSession(
        gym: lbGym,
        split: .pull,
        exercise: .barbellRow,
        sets: [(load: 150, reps: 6, warmup: false)],
        at: t0.addingTimeInterval(4 * 86_400)
    )
    // Bodyweight-only (0 load) push-up must NOT appear in strength analytics.
    let bwGym = Gym(name: "BW", equipment: [], unit: .lb)
    let bwSession = try finishedSession(
        gym: bwGym,
        split: .push,
        exercise: .pushUp,
        sets: [(load: 0, reps: 15, warmup: false)],
        at: t0.addingTimeInterval(2 * 86_400)
    )

    let lbScores = StrengthAnalytics.scores(from: [bench2, row2, bwSession, row1, bench1], unit: .lb)
    #expect(lbScores.hasData)
    #expect(lbScores.lifts.count == 2)
    // Sorted by bestOneRM descending: row (180 lb) before bench (~154.32 lb).
    #expect(lbScores.lifts.map(\.exercise) == [.barbellRow, .benchPress])

    // Exact score formula check:
    // Row: 70 * (180/180) + min(20, 2*4=8) + flat(5) = 83
    // Bench: 70 * (1.0) + min(20, 2*4=8) + rising(10) = 88
    #expect(lbScores.byGroup[.push] == 88)
    #expect(lbScores.byGroup[.pull] == 83)
    #expect(lbScores.byGroup[.legs] == 0)
    // Overall = mean of trained groups (push=88, pull=83) -> 85.5 rounds to 86.
    #expect(lbScores.overall == 86)

    let benchSummary = try #require(lbScores.lifts.first { $0.exercise == .benchPress })
    #expect(benchSummary.sessionCount == 2)
    #expect(benchSummary.points.count == 2)
    #expect(benchSummary.points[0].date < benchSummary.points[1].date)
    #expect(benchSummary.bestOneRM.isFinite && benchSummary.latestOneRM.isFinite && benchSummary.trendDelta.isFinite)
    #expect(benchSummary.trendDelta > 0)
    let expectedBenchBest = WeightUnit.kg.convert(60, to: .lb) * (1.0 + 5.0 / 30.0)
    #expect(abs(benchSummary.bestOneRM - expectedBenchBest) < 1e-6)
    #expect(abs(benchSummary.bestSetLoad - WeightUnit.kg.convert(60, to: .lb)) < 1e-6)
    #expect(benchSummary.bestSetReps == 5)

    // Same scores in kg (scores are unit-invariant!).
    let kgScores = StrengthAnalytics.scores(from: [bench1, bench2, row1, row2], unit: .kg)
    #expect(kgScores.overall == lbScores.overall)
    #expect(kgScores.byGroup == lbScores.byGroup)
    for lift in kgScores.lifts {
        #expect(lift.unit == .kg)
        #expect(lift.bestOneRM.isFinite && lift.latestOneRM.isFinite && lift.trendDelta.isFinite)
    }
}

@Test func trainingCalendarMonthGridAlignmentAndImportIsolation() throws {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = try #require(TimeZone(secondsFromGMT: 0))
    calendar.firstWeekday = 2 // Monday

    let dec2026 = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 15, hour: 12)))
    let dec1 = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 1, hour: 9)))
    let dec10 = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 10, hour: 18)))

    let bwGym = Gym(name: "BW", equipment: [], unit: .lb)
    let plan = WorkoutPlan(
        gym: bwGym,
        split: .push,
        minutes: 20,
        lifts: [PlannedLift(exercise: .pushUp, sets: [
            SetTarget(load: 0, reps: 10, isWarmup: true),
            SetTarget(load: 0, reps: 12, isWarmup: false),
            SetTarget(load: 0, reps: 12, isWarmup: false),
        ])],
        isReplay: true
    )
    var session = try TrainingSession(plan: plan, startedAt: dec1)
    for idx in 0..<3 {
        let pos = try #require(session.next)
        try session.record(pos, load: 0, reps: idx == 0 ? 10 : 12, effort: 2, at: dec1.addingTimeInterval(Double(idx) * 60))
    }
    try session.finish(at: dec1.addingTimeInterval(600))

    let run = HealthWorkout(
        id: UUID(),
        title: "Morning Run",
        activity: .run,
        source: "Apple Watch",
        startedAt: dec1,
        endedAt: dec1.addingTimeInterval(1800),
        duration: 1800
    )
    let ride = HealthWorkout(
        id: UUID(),
        title: "Cycle",
        activity: .ride,
        source: "Apple Watch",
        startedAt: dec10,
        endedAt: dec10.addingTimeInterval(2400),
        duration: 2400
    )
    let hearthDuplicate = HealthWorkout(
        id: UUID(),
        title: "Hearth Fit",
        activity: .upper,
        source: "Hearth Fit",
        startedAt: dec10,
        endedAt: dec10.addingTimeInterval(1800),
        duration: 1800,
        fromHearthFit: true
    )

    let grid = TrainingCalendar.monthGrid(
        for: dec2026,
        sessions: [session],
        imported: [run, ride, hearthDuplicate],
        calendar: calendar
    )
    #expect(!grid.isEmpty)
    #expect(grid.count % 7 == 0)
    // First cell must be Monday (weekday == 2).
    #expect(calendar.component(.weekday, from: grid[0].id) == 2)
    // Dec 2026 starts on Tuesday -> 1 leading Nov 30 cell + 31 Dec days + 3 trailing Jan cells = 35.
    #expect(grid.count == 35)
    #expect(grid.filter(\.inMonth).count == 31)

    let day1 = try #require(grid.first { $0.inMonth && $0.dayNumber == 1 })
    #expect(day1.localSessions == 1)
    #expect(day1.importedWorkouts == 1)
    // Warm-up (1) and imported run (1) must NEVER inflate workingSets (only 2 real working sets).
    #expect(day1.workingSets == 2)

    let day10 = try #require(grid.first { $0.inMonth && $0.dayNumber == 10 })
    #expect(day10.localSessions == 0)
    #expect(day10.importedWorkouts == 1) // hearthDuplicate excluded
    #expect(day10.workingSets == 0)

    let title = TrainingCalendar.monthTitle(for: dec2026, calendar: calendar)
    #expect(title.contains("2026"))
}

@MainActor @Test func manualRecoveryOverrideShapesPlannerExpiresAndAutoClearsOnNewWorkSet() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    var now = Date(timeIntervalSince1970: 1_765_000_000)
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m5-recovery.json")), now: { now })

    var gym = Gym(name: "Full", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)
    #expect(store.choose(gym))
    store.switchTo(.push)

    let baselineFirst = try #require(store.planner?.exercises().first)
    #expect(baselineFirst.muscle == .chest)

    // Setting chest recovery to 10 shifts the untouched Push draft away from chest immediately.
    #expect(store.setRecoveryOverride(10, for: .chest))
    #expect(store.log.activeRecoveryOverride(for: .chest, at: now)?.value == 10)
    #expect(store.log.recovery(at: now)[.chest] == 10)
    let fatiguedFirst = try #require(store.planner?.exercises().first)
    #expect(fatiguedFirst.muscle != .chest)
    #expect(store.exercises.first?.muscle != .chest)

    // Clearing the override restores chest as the top Push pick.
    #expect(store.setRecoveryOverride(nil, for: .chest))
    #expect(store.log.activeRecoveryOverride(for: .chest, at: now) == nil)
    #expect(store.planner?.exercises().first?.muscle == .chest)

    // Re-apply and verify 48h expiry.
    #expect(store.setRecoveryOverride(15, for: .chest))
    #expect(store.log.activeRecoveryOverride(for: .chest, at: now.addingTimeInterval(48 * 3600))?.value == 15)
    #expect(store.log.activeRecoveryOverride(for: .chest, at: now.addingTimeInterval(48 * 3600 + 1)) == nil)

    // Re-apply and verify auto-clear when a new chest working set is logged after setAt.
    #expect(store.setRecoveryOverride(20, for: .chest))
    let setTime = now.addingTimeInterval(600)
    let pushPlan = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 135, reps: 5)])],
        isReplay: true
    )
    #expect(store.save {
        try $0.begin(pushPlan, at: now.addingTimeInterval(300))
        let pos = try #require($0.active?.next)
        try $0.record(pos, load: 135, reps: 5, effort: 2, at: setTime)
        try $0.end(at: now.addingTimeInterval(900))
    })
    now = now.addingTimeInterval(1200)
    #expect(store.log.activeRecoveryOverride(for: .chest, at: now) == nil)
}

@Test func manualRecoveryOverrideRoundTripsAndImportRejectsInvalidValues() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    var log = TrainingLog()
    try log.saveGym(Gym.starters[0])
    log.setRecoveryOverride(35, for: .quads, at: now)
    log.variability = .high

    let file = LocalLog(url: dir.appending(path: "roundtrip.json"))
    try file.save(log)
    let reloaded = try file.load()
    #expect(reloaded.activeRecoveryOverride(for: .quads, at: now)?.value == 35)
    #expect(reloaded.variability == .high)

    let encoded = try JSONEncoder().encode(log)
    let preview = try LogImportPreview.inspect(encoded, now: now)
    #expect(preview.log.activeRecoveryOverride(for: .quads, at: now)?.value == 35)
    #expect(preview.log.variability == .high)

    // Out-of-range value 150 must be rejected by LogImportPreview.inspect.
    var badValueObject = try #require(try JSONSerialization.jsonObject(with: encoded) as? [String: Any])
    badValueObject["recoveryOverrides"] = ["Quads", ["value": 150, "setAt": now.timeIntervalSinceReferenceDate]]
    let badValueData = try JSONSerialization.data(withJSONObject: badValueObject)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(badValueData, now: now)
    }

    // Extreme timestamp 1e30 must be rejected by LogImportPreview.inspect.
    var badDateObject = try #require(try JSONSerialization.jsonObject(with: encoded) as? [String: Any])
    badDateObject["recoveryOverrides"] = ["Quads", ["value": 50, "setAt": 1e30]]
    let badDateData = try JSONSerialization.data(withJSONObject: badDateObject)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(badDateData, now: now)
    }
}

@MainActor @Test func generationVariabilityRotatesEligibleLiftsWithoutViolatingExclusionsOrEquipment() throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m5-variability.json")), now: { now })

    var gym = Gym(name: "DB + Bar", equipment: [.barbell, .dumbbells, .bench, .rack], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 10, increment: 5, maximum: 100), for: .dumbbells)
    #expect(store.choose(gym))
    store.switchTo(.push)
    #expect(store.save { $0.preferences[.chestFly] = .excluded })

    // Log a Push session featuring benchPress + floorPress + shoulderPress.
    let recentPlan = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 30,
        lifts: [
            PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 135, reps: 5)]),
            PlannedLift(exercise: .floorPress, sets: [SetTarget(load: 40, reps: 10)]),
            PlannedLift(exercise: .shoulderPress, sets: [SetTarget(load: 25, reps: 10)]),
        ],
        isReplay: true
    )
    #expect(store.save {
        try $0.begin(recentPlan, at: now.addingTimeInterval(-3 * 86_400))
        while let pos = $0.active?.next {
            let t = recentPlan.lifts[pos.lift].sets[pos.set]
            try $0.record(pos, load: t.load, reps: t.reps, effort: 2, at: now.addingTimeInterval(-3 * 86_400 + 60))
        }
        try $0.end(at: now.addingTimeInterval(-3 * 86_400 + 1200))
    })

    #expect(store.setVariability(.low))
    let lowLineup = try #require(store.planner?.exercises())
    #expect(lowLineup.contains(.benchPress))
    #expect(lowLineup.contains(.floorPress))

    #expect(store.setVariability(.balanced))
    let balancedLineup = try #require(store.planner?.exercises())
    #expect(!balancedLineup.isEmpty)

    #expect(store.setVariability(.high))
    let highLineup = try #require(store.planner?.exercises())
    #expect(highLineup != lowLineup)

    // Across all three modes, exclusions and equipment constraints must always hold.
    for lineup in [lowLineup, balancedLineup, highLineup] {
        #expect(!lineup.contains(.chestFly))
        #expect(lineup.allSatisfy { gym.supports($0) })
    }
}

@MainActor
private final class AnalyticsHealthStub: WorkoutHealthClient {
    var available = true
    var canWrite = true
    var samples: [HealthWorkout] = []
    func authorize(read: Bool, write: Bool) async throws {}
    func workouts() async throws -> [HealthWorkout] { samples }
    func save(_ workout: StrengthWorkout) async throws {}
}

@MainActor @Test func storeStrengthScoresTracksPRsMonotonicallyAndIgnoresHealthImports() async throws {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }

    let now = Date(timeIntervalSince1970: 1_765_000_000)
    let client = AnalyticsHealthStub()
    let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "m5-scores.json")), healthClient: client, now: { now })

    var gym = Gym(name: "Full", equipment: [.barbell, .rack, .bench], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    #expect(store.choose(gym))

    // Empty history -> 0 across the board.
    #expect(!store.strengthScores.hasData)
    #expect(store.strengthScores.overall == 0)

    // Log session 1: Bench 100 lb x 5.
    let s1 = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 100, reps: 5)])],
        isReplay: true
    )
    #expect(store.save {
        try $0.begin(s1, at: now.addingTimeInterval(-7200))
        let pos = try #require($0.active?.next)
        try $0.record(pos, load: 100, reps: 5, effort: 2, at: now.addingTimeInterval(-7100))
        try $0.end(at: now.addingTimeInterval(-6000))
    })
    let afterOne = store.strengthScores
    #expect(afterOne.hasData)
    #expect((1...100).contains(afterOne.overall))
    let firstBest = try #require(afterOne.lifts.first { $0.exercise == .benchPress }?.bestOneRM)

    // Log session 2: Bench PR 135 lb x 5 -> higher score & higher bestOneRM.
    let s2 = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 135, reps: 5)])],
        isReplay: true
    )
    #expect(store.save {
        try $0.begin(s2, at: now.addingTimeInterval(-3600))
        let pos = try #require($0.active?.next)
        try $0.record(pos, load: 135, reps: 5, effort: 2, at: now.addingTimeInterval(-3500))
        try $0.end(at: now.addingTimeInterval(-2400))
    })
    let afterPR = store.strengthScores
    #expect(afterPR.overall > afterOne.overall)
    let secondBest = try #require(afterPR.lifts.first { $0.exercise == .benchPress }?.bestOneRM)
    #expect(secondBest > firstBest)

    // Imported Health workouts are never included in strengthScores.
    client.samples = [
        HealthWorkout(
            id: UUID(),
            title: "External Strength",
            activity: .upper,
            source: "Other App",
            startedAt: now.addingTimeInterval(-1800),
            endedAt: now.addingTimeInterval(-600),
            duration: 1200
        )
    ]
    await store.health.set(.read, enabled: true, in: store)
    #expect(!store.health.workouts.isEmpty)
    #expect(store.strengthScores == afterPR)
}

@Test func milestoneFiveAstraReviewRegressionsM1M2M4L2() throws {
    // L2: Overflow in Epley 1RM must return 0 instead of infinity.
    #expect(StrengthAnalytics.estimatedOneRM(load: .greatestFiniteMagnitude, reps: 30) == 0)

    // M1: Relative trend delta makes lb and kg scores identical for 155 lb x 2 -> 75 kg x 1.
    var lbGym = Gym(name: "LB", equipment: [.barbell, .rack, .bench], unit: .lb)
    lbGym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    var kgGym = Gym(name: "KG", equipment: [.barbell, .rack, .bench], unit: .kg)
    kgGym.setInventory(LoadRange(minimum: 20, increment: 2.5, maximum: 150), for: .barbell)

    let t0 = Date(timeIntervalSince1970: 1_760_000_000)
    let s1Plan = WorkoutPlan(
        gym: lbGym, split: .push, minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 155, reps: 2)])],
        isReplay: true
    )
    var s1 = try TrainingSession(plan: s1Plan, startedAt: t0)
    try s1.record(try #require(s1.next), load: 155, reps: 2, effort: 2, at: t0.addingTimeInterval(60))
    try s1.finish(at: t0.addingTimeInterval(300))

    let s2Plan = WorkoutPlan(
        gym: kgGym, split: .push, minutes: 30,
        lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 75, reps: 1)])],
        isReplay: true
    )
    var s2 = try TrainingSession(plan: s2Plan, startedAt: t0.addingTimeInterval(86_400))
    try s2.record(try #require(s2.next), load: 75, reps: 1, effort: 2, at: t0.addingTimeInterval(86_460))
    try s2.finish(at: t0.addingTimeInterval(86_700))

    let lbScores = StrengthAnalytics.scores(from: [s1, s2], unit: .lb)
    let kgScores = StrengthAnalytics.scores(from: [s1, s2], unit: .kg)
    #expect(lbScores.overall == kgScores.overall)
    #expect(lbScores.byGroup == kgScores.byGroup)

    // M1 Astra boundary fixtures (canonical .lb scoring guarantees exact unit invariance):
    func checkInvariantPair(load1: Double, reps1: Int, load2: Double, reps2: Int) throws {
        var gym = Gym(name: "Fine LB", equipment: [.barbell, .rack, .bench], unit: .lb)
        gym.setInventory(LoadRange(minimum: 45, increment: 0.25, maximum: 500), for: .barbell)
        let p1 = WorkoutPlan(
            gym: gym, split: .push, minutes: 30,
            lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: load1, reps: reps1)])],
            isReplay: true
        )
        var a = try TrainingSession(plan: p1, startedAt: t0)
        try a.record(try #require(a.next), load: load1, reps: reps1, effort: 2, at: t0.addingTimeInterval(60))
        try a.finish(at: t0.addingTimeInterval(300))

        let p2 = WorkoutPlan(
            gym: gym, split: .push, minutes: 30,
            lifts: [PlannedLift(exercise: .benchPress, sets: [SetTarget(load: load2, reps: reps2)])],
            isReplay: true
        )
        var b = try TrainingSession(plan: p2, startedAt: t0.addingTimeInterval(86_400))
        try b.record(try #require(b.next), load: load2, reps: reps2, effort: 2, at: t0.addingTimeInterval(86_460))
        try b.finish(at: t0.addingTimeInterval(86_700))

        let lb = StrengthAnalytics.scores(from: [a, b], unit: .lb)
        let kg = StrengthAnalytics.scores(from: [a, b], unit: .kg)
        #expect(lb.overall == kg.overall)
        #expect(lb.byGroup == kg.byGroup)
    }
    try checkInvariantPair(load1: 100, reps1: 5, load2: 75, reps2: 5)
    try checkInvariantPair(load1: 312.5, reps1: 2, load2: 277.75, reps2: 6)

    // M2: Overnight Dec 1 23:59 -> Dec 2 00:02 session marks Dec 1 (session.startedAt),
    // while workingSets are attributed to Dec 2 (set.loggedAt).
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = try #require(TimeZone(secondsFromGMT: 0))
    let startDec1 = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 1, hour: 23, minute: 59)))
    let logDec2 = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 2, hour: 0, minute: 2)))
    let bwGym = Gym(name: "BW", equipment: [], unit: .lb)
    let overnightPlan = WorkoutPlan(
        gym: bwGym, split: .push, minutes: 20,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 10)])],
        isReplay: true
    )
    var overnight = try TrainingSession(plan: overnightPlan, startedAt: startDec1)
    try overnight.record(try #require(overnight.next), load: 0, reps: 10, effort: 2, at: logDec2)
    try overnight.finish(at: logDec2.addingTimeInterval(60))

    let grid = TrainingCalendar.monthGrid(for: startDec1, sessions: [overnight], imported: [], calendar: calendar)
    let dec1 = try #require(grid.first { $0.inMonth && $0.dayNumber == 1 })
    let dec2 = try #require(grid.first { $0.inMonth && $0.dayNumber == 2 })
    #expect(dec1.localSessions == 1)
    #expect(dec1.workingSets == 0)
    #expect(dec2.localSessions == 0)
    #expect(dec2.workingSets == 1)

    // M4: Future 14-day recovery override is rejected by LogImportPreview.inspect.
    let now = Date(timeIntervalSince1970: 1_765_000_000)
    var futureLog = TrainingLog()
    try futureLog.saveGym(Gym.starters[0])
    futureLog.setRecoveryOverride(40, for: .chest, at: now.addingTimeInterval(14 * 86_400))
    let futureData = try JSONEncoder().encode(futureLog)
    #expect(throws: TrainingError.incompatibleFile) {
        try LogImportPreview.inspect(futureData, now: now)
    }
}
