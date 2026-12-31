import Foundation
import Testing
@testable import HearthFitCore

@Suite("Auto-Rate Workouts (#93)")
struct WorkoutAutoRatingTests {
    private static let baseEnd = Date(timeIntervalSince1970: 1_798_756_140)
    private static let baseStart = Date(timeIntervalSince1970: 1_798_753_140) // 50 min earlier

    @Test("Reported 50-min run (avg 153, peak 181 bpm) gets auto effort, §11 strain, and muscle load with zero input")
    func fiftyMinuteRunAutoRatingAndRecovery() {
        // Construct 50-min HR series averaging ~153 bpm with peak 181 bpm.
        var samples: [HeartRateSample] = []
        samples.reserveCapacity(50)
        for minute in 0..<50 {
            let bpm: Double
            switch minute {
            case 0..<5: bpm = 128        // Z2 warm-up
            case 5..<20: bpm = 148       // Z3 steady
            case 20..<45: bpm = 160      // Z4 threshold
            case 45..<49: bpm = 175      // Z5 push
            default: bpm = 181           // peak 181 bpm
            }
            samples.append(HeartRateSample(timestamp: Self.baseStart.addingTimeInterval(Double(minute) * 60), bpm: bpm))
        }

        let maxHR = ResolvedMaxHeartRate.resolve(explicitMaxHR: 190)
        var run = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Fitbit",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: Self.baseStart,
            endedAt: Self.baseEnd,
            duration: 3000,
            distanceMeters: 2.01 * 1609.344,
            averageHeartRate: 153,
            maximumHeartRate: 181
        )

        let rating = WorkoutAutoRater.rate(workout: run, heartRateSamples: samples, maxHeartRate: maxHR)
        #expect(rating.method == .heartRateTrimp)
        #expect(rating.isEdited == false)
        #expect(rating.rowTitle == "Auto-rated · Edit")
        #expect((6...9).contains(rating.effort))
        #expect(rating.trimpScore != nil && rating.trimpScore! > 150)

        // §11 strain = 50 min × effort / 5.0
        let expectedStrain = 50.0 * Double(rating.effort) / 5.0
        #expect(abs(rating.strainContribution - expectedStrain) < 1e-6)

        // Muscle load feeds quads, glutes, hamstrings, calves automatically
        for muscle in [Muscle.quads, .glutes, .hamstrings, .calves] {
            #expect((rating.muscleLoad[muscle] ?? 0) > 0)
        }
        #expect(rating.muscleLoad[.chest] == nil)

        // Feeds TrainingLog.recovery (Muscles tab 48h recovery) automatically with zero user input
        run.autoRating = rating
        let log = TrainingLog()
        let recovery = log.recovery(at: Self.baseEnd, including: [run])
        for muscle in [Muscle.quads, .glutes, .hamstrings, .calves] {
            #expect((recovery[muscle] ?? 100) < 100)
        }

        // CardioWorkoutDetail reuses the exact same auto-rated §11 strain
        let detail = CardioWorkoutDetailBuilder.build(
            workout: run,
            samples: CardioWorkoutSamples(heartRateSamples: samples),
            options: .init(unit: .miles, maxHeartRate: maxHR, now: Self.baseEnd)
        )
        #expect(abs((detail.effort?.strainContribution ?? 0) - expectedStrain) < 1e-6)
        #expect(detail.effort?.autoRating?.effort == rating.effort)
    }

    @Test("No-HR fixtures fall back to duration × MET and are labeled 'Estimated without heart rate'")
    func noHeartRateMetFallback() {
        let runNoHR = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Strava",
            startedAt: Self.baseStart,
            endedAt: Self.baseEnd,
            duration: 3000
        )
        let runRating = WorkoutAutoRater.rate(workout: runNoHR)
        #expect(runRating.method == .metFallback)
        #expect(runRating.methodLabel == "Estimated without heart rate")
        #expect(runRating.isEdited == false)
        // 50 min × 9.8 MET = 490 MET-min -> effort 7
        #expect(abs((runRating.metMinutes ?? 0) - 490.0) < 1e-6)
        #expect(runRating.effort == 7)

        let walkNoHR = HealthWorkout(
            id: UUID(),
            title: "Walking",
            activity: .walk,
            source: "Apple Watch",
            startedAt: Self.baseStart,
            endedAt: Self.baseStart.addingTimeInterval(1800),
            duration: 1800
        )
        let walkRating = WorkoutAutoRater.rate(workout: walkNoHR)
        #expect(walkRating.method == .metFallback)
        #expect(walkRating.methodLabel == "Estimated without heart rate")
        // 30 min × 3.5 MET = 105 MET-min -> effort 2
        #expect(walkRating.effort == 2)
    }

    @Test("Edwards TRIMP-to-effort table edges and MET-minutes edges")
    func trimpAndMetTableEdges() {
        let trimpCases: [(Double, Int)] = [
            (-5.0, 1),
            (0.0, 1),
            (14.99, 1),
            (15.0, 2),
            (34.99, 2),
            (35.0, 3),
            (59.99, 3),
            (60.0, 4),
            (89.99, 4),
            (90.0, 5),
            (124.99, 5),
            (125.0, 6),
            (159.99, 6),
            (160.0, 7),
            (199.99, 7),
            (200.0, 8),
            (249.99, 8),
            (250.0, 9),
            (309.99, 9),
            (310.0, 10),
            (600.0, 10),
        ]
        for (trimp, expected) in trimpCases {
            #expect(WorkoutAutoRatingConfig.effort(forTrimp: trimp) == expected)
        }

        #expect(WorkoutAutoRatingConfig.effort(forMetMinutes: 0.0) == 1)
        #expect(WorkoutAutoRatingConfig.effort(forMetMinutes: 59.9) == 1)
        #expect(WorkoutAutoRatingConfig.effort(forMetMinutes: 60.0) == 2)
        #expect(WorkoutAutoRatingConfig.effort(forMetMinutes: 780.0) == 10)
    }

    @Test("Activity-to-muscle map covers at least 10 activity types with expected primary muscles")
    func activityMuscleMapCoversTenPlusTypes() {
        let map = WorkoutAutoRatingConfig.activityMuscleMap
        #expect(map.count >= 10)
        #expect(map[.run] == [.quads, .glutes, .hamstrings, .calves])
        #expect(map[.ride]?.contains(.quads) == true)
        #expect(map[.ride]?.contains(.glutes) == true)
        #expect(map[.ride]?.contains(.calves) == true)
        #expect(map[.row]?.contains(.back) == true)
        #expect(map[.row]?.contains(.quads) == true)
        #expect(map[.row]?.contains(.core) == true)
        #expect(map[.swim]?.contains(.shoulders) == true)
        #expect(map[.swim]?.contains(.back) == true)
        #expect(map[.walk] == [.quads, .glutes, .hamstrings, .calves])
        #expect(map[.hike] == [.quads, .glutes, .hamstrings, .calves])
        #expect(map[.stairs] == [.quads, .glutes, .hamstrings, .calves])
        #expect(map[.elliptical] == [.quads, .glutes, .hamstrings, .calves])
        #expect(map[.upperCardio]?.contains(.shoulders) == true)
        #expect(map[.hiit]?.count == Muscle.allCases.count)
        #expect(map[.core] == [.core])
    }

    @Test("Strength session auto-rating and one-tap feel row adjust effort and strain, while As rated keeps auto")
    func strengthSessionAutoRatingAndFeelRow() throws {
        let gym = Gym.starters[0]
        let lifts = [
            PlannedLift(exercise: .benchPress, sets: [
                SetTarget(load: 135, reps: 8),
                SetTarget(load: 135, reps: 8),
                SetTarget(load: 135, reps: 8),
                SetTarget(load: 135, reps: 8),
            ]),
        ]
        let plan = WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: lifts, isReplay: true)
        var session = try TrainingSession(plan: plan, startedAt: Self.baseStart)
        for i in 0..<4 {
            let pos = try #require(session.next)
            try session.record(pos, load: 135, reps: 8, effort: 2, at: Self.baseStart.addingTimeInterval(Double(i + 1) * 300))
        }
        try session.finish(at: Self.baseStart.addingTimeInterval(1800)) // 30 min

        let auto = WorkoutAutoRater.rate(session: session)
        // 4 working sets at RIR 2 -> RPE 8 -> effort 8
        #expect(auto.effort == 8)
        #expect(auto.method == .loggedStrengthSets)
        #expect(auto.isEdited == false)
        #expect(abs(auto.strainContribution - (30.0 * 8.0 / 5.0)) < 1e-6)
        #expect((auto.muscleLoad[.chest] ?? 0) > 0)

        // Tapping "As rated" returns nil review (keeps auto value without manual override)
        #expect(WorkoutAutoRater.reviewForFeelAdjustment(.asRated, session: session) == nil)

        // Tapping "Easier" lowers effort by 2 -> 6 and updates strain
        let easierReview = try #require(WorkoutAutoRater.reviewForFeelAdjustment(.easier, session: session))
        #expect(easierReview.effort == 6)
        var easierSession = session
        easierSession.review = easierReview
        let easierRated = WorkoutAutoRater.rate(session: easierSession)
        #expect(easierRated.effort == 6 && easierRated.isEdited == true)
        #expect(abs(easierRated.strainContribution - (30.0 * 6.0 / 5.0)) < 1e-6)

        // Tapping "Harder" raises effort by 2 -> 10 (clamped)
        let harderReview = try #require(WorkoutAutoRater.reviewForFeelAdjustment(.harder, session: session))
        #expect(harderReview.effort == 10)
    }

    @MainActor
    @Test("Manual edit survives re-import and Muscles recovery updates immediately upon HealthSync refresh")
    func manualEditSurvivesReimportAndRecoveryUpdatesImmediately() async throws {
        final class ReimportClient: WorkoutHealthClient {
            let available = true
            var workoutsToReturn: [HealthWorkout] = []
            func workoutReadPrompt() async -> WorkoutReadPrompt { .unnecessary }
            func authorize(includeMetrics: Bool) async throws {}
            func workouts(includeMetrics: Bool) async throws -> [HealthWorkout] { workoutsToReturn }
        }

        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let now = Date.now
        let start = now.addingTimeInterval(-3600)
        let end = now.addingTimeInterval(-600)

        var importedRun = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Fitbit",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: start,
            endedAt: end,
            duration: 3000,
            averageHeartRate: 153,
            maximumHeartRate: 181
        )
        importedRun.autoRating = WorkoutAutoRater.rate(workout: importedRun)

        let client = ReimportClient()
        let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "training.json")), healthClient: client, now: { now })
        #expect(store.choose(store.log.gyms[2]))

        await store.health.set(.read, enabled: true, in: store)
        await store.health.set(.metrics, enabled: true, in: store)
        #expect(store.recoverySnapshot().isEmpty)

        // Simulate imported workout arriving on refresh -> Muscles recovery updates immediately (< 1s, well under 60s).
        client.workoutsToReturn = [importedRun]
        let t0 = ContinuousClock.now
        await store.health.refresh(in: store)
        let elapsed = ContinuousClock.now - t0
        #expect(elapsed < .seconds(60))

        let autoRecovery = store.recoverySnapshot()
        #expect((autoRecovery[.quads] ?? 100) < 100)
        #expect((autoRecovery[.calves] ?? 100) < 100)

        // User manually edits effort to 4/10 -> replaces auto rating and is marked edited.
        #expect(store.health.reviewWorkout(importedRun.id, review: WorkoutReview(effort: 4), in: store))
        let editedWorkout = try #require(store.health.workouts.first)
        let editedRating = WorkoutAutoRater.rate(workout: editedWorkout)
        #expect(editedRating.effort == 4 && editedRating.isEdited == true)

        // Subsequent re-import with freshly auto-rated HealthWorkout NEVER overwrites the manual edit.
        var reimportedRun = importedRun
        reimportedRun.autoRating = WorkoutAutoRater.rate(workout: importedRun)
        client.workoutsToReturn = [reimportedRun]
        await store.health.refresh(in: store)

        let afterReimport = try #require(store.health.workouts.first)
        #expect(afterReimport.review?.effort == 4)
        let resolvedAfterReimport = WorkoutAutoRater.rate(workout: afterReimport)
        #expect(resolvedAfterReimport.effort == 4 && resolvedAfterReimport.isEdited == true)
    }
}
