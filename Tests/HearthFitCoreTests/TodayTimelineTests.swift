import Foundation
import Testing
@testable import HearthFitCore

@Suite("Today Timeline & Three-Ring Scorecard (#91)")
struct TodayTimelineTests {
    private static func chicagoCalendar() throws -> Calendar {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
        return cal
    }

    @Test("Fixture day orders sleep, 50-min run, strength session chronologically and matches §11 strain within 1 point")
    func fixtureDayTimeOrderAndStrainSum() throws {
        let cal = try Self.chicagoCalendar()
        let sleepStart = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 30, hour: 22, minute: 45)))
        let sleepEnd = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 6, minute: 30)))
        let runStart = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 8, minute: 0)))
        let runEnd = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 8, minute: 50)))
        let liftStart = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 12, minute: 15)))
        let liftEnd = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 12, minute: 55)))
        let now = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 17, minute: 0)))

        let sleep = TodaySleepSummary(
            id: "sleep-1",
            startedAt: sleepStart,
            endedAt: sleepEnd,
            asleepMinutes: 455,
            source: "com.fitbit.FitbitMobile",
            rawSource: "com.fitbit.FitbitMobile"
        )

        var importedRun = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "com.fitbit.FitbitMobile",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: runStart,
            endedAt: runEnd,
            duration: 3000,
            distanceMeters: 2.01 * 1609.344,
            averageHeartRate: 153,
            maximumHeartRate: 181
        )
        importedRun.autoRating = WorkoutAutoRater.rate(workout: importedRun)

        let gym = Gym.starters[0]
        let lift = PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 135, reps: 8),
            SetTarget(load: 135, reps: 8),
            SetTarget(load: 135, reps: 8),
            SetTarget(load: 135, reps: 8),
        ])
        var session = try TrainingSession(
            plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift], isReplay: true),
            startedAt: liftStart
        )
        for i in 0..<4 {
            try session.record(try #require(session.next), load: 135, reps: 8, effort: 2, at: liftStart.addingTimeInterval(Double(i + 1) * 400))
        }
        try session.finish(at: liftEnd) // 40 min

        let readiness = TodayReadinessInput(
            hrvScore: 80,
            restingHeartRateScore: 70,
            sleepScore: 90,
            baselineNights: 14
        )
        // §11 readiness = 0.4 * 80 + 0.3 * 70 + 0.3 * 90 = 32 + 21 + 27 = 80

        let snapshot = TodayTimelineBuilder.build(
            now: now,
            sessions: [session],
            importedWorkouts: [importedRun],
            sleepSessions: [sleep],
            stepsToday: 8_000,
            readiness: readiness,
            sleepGoalMinutes: 480,
            unit: .miles,
            calendar: cal
        )

        // Past items ordered strictly: sleep, run, strength session
        #expect(snapshot.pastItems.map(\.kind) == [.sleep, .importedWorkout, .hearthFitSession])
        #expect(snapshot.pastItems[0].sourceName == "Fitbit")
        #expect(snapshot.pastItems[1].sourceName == "Fitbit")
        #expect(snapshot.pastItems[2].sourceName == "Hearth Fit")

        // Three §11 rings
        #expect(snapshot.scorecard.recovery.numericValue == 80)
        #expect(snapshot.scorecard.sleep.numericValue == 455)

        let expectedRunStrain = 50.0 * Double(importedRun.autoRating!.effort) / 5.0
        let expectedSessionStrain = 40.0 * Double(WorkoutAutoRater.rate(session: session).effort) / 5.0
        let expectedStepsStrain = 8_000.0 / 1000.0
        let expectedTotalStrain = expectedRunStrain + expectedSessionStrain + expectedStepsStrain
        let actualStrain = try #require(snapshot.scorecard.strain.numericValue)
        #expect(abs(actualStrain - expectedTotalStrain) < 1.0)
        #expect(snapshot.scorecard.strainTarget == 85.0)
    }

    @Test("Missing ring inputs produce explicit missing+cause states instead of 0 and midnight resets yesterday")
    func missingInputsAndLocalMidnightReset() throws {
        let cal = try Self.chicagoCalendar()
        let yesterdayRunStart = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 30, hour: 17, minute: 0)))
        let yesterdayRunEnd = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 30, hour: 17, minute: 45)))
        let now = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 7, minute: 0)))

        let yesterdayRun = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Fitbit",
            startedAt: yesterdayRunStart,
            endedAt: yesterdayRunEnd,
            duration: 2700
        )

        let emptyToday = TodayTimelineBuilder.build(
            now: now,
            importedWorkouts: [yesterdayRun],
            readiness: TodayReadinessInput(hrvScore: nil, restingHeartRateScore: 72, sleepScore: nil),
            calendar: cal
        )
        #expect(emptyToday.pastItems.isEmpty)
        #expect(emptyToday.scorecard.recovery.numericValue == nil)
        #expect(emptyToday.scorecard.recovery.missingCause == "Missing HRV")
        #expect(emptyToday.scorecard.strain.numericValue == nil)
        #expect(emptyToday.scorecard.strain.missingCause != nil)
        #expect(emptyToday.scorecard.sleep.numericValue == nil)
        #expect(emptyToday.scorecard.sleep.missingCause != nil)
    }

    @MainActor
    @Test("Live Today timeline and Strain ring update within 60 s when an imported workout is read")
    func liveUpdateWhenImportedWorkoutArrives() async throws {
        final class LiveClient: WorkoutHealthClient {
            let available = true
            var list: [HealthWorkout] = []
            func workoutReadPrompt() async -> WorkoutReadPrompt { .unnecessary }
            func authorize(includeMetrics: Bool) async throws {}
            func workouts(includeMetrics: Bool) async throws -> [HealthWorkout] { list }
        }

        let cal = try Self.chicagoCalendar()
        let now = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 16, minute: 30)))
        let runStart = now.addingTimeInterval(-3600)
        let runEnd = now.addingTimeInterval(-600)

        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let client = LiveClient()
        let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "training.json")), healthClient: client, now: { now })
        #expect(store.choose(store.log.gyms[2]))
        await store.health.set(.read, enabled: true, in: store)
        await store.health.set(.metrics, enabled: true, in: store)

        let before = TodayTimelineBuilder.build(now: now, importedWorkouts: store.health.workouts, stepsToday: 2_000, calendar: cal)
        #expect(before.pastItems.isEmpty)
        #expect(abs((before.scorecard.strain.numericValue ?? 0) - 2.0) < 0.01)

        var newRun = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "com.fitbit.FitbitMobile",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: runStart,
            endedAt: runEnd,
            duration: 3000,
            averageHeartRate: 153,
            maximumHeartRate: 181
        )
        newRun.autoRating = WorkoutAutoRater.rate(workout: newRun)
        client.list = [newRun]

        let t0 = ContinuousClock.now
        await store.health.refresh(in: store)
        let after = TodayTimelineBuilder.build(now: now, importedWorkouts: store.health.workouts, stepsToday: 2_000, calendar: cal)
        let elapsed = ContinuousClock.now - t0

        #expect(elapsed < .seconds(60))
        #expect(after.pastItems.count == 1)
        #expect(after.pastItems[0].sourceName == "Fitbit")
        #expect((after.scorecard.strain.numericValue ?? 0) > (before.scorecard.strain.numericValue ?? 0))
    }
}
