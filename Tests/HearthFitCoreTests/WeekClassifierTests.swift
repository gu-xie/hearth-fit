import Foundation
import Testing
@testable import HearthFitCore

@Suite("Week Classifier & Next-Day Suggestion (#92)")
struct WeekClassifierTests {
    private static func utcCalendar() -> Calendar {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = .gmt
        return cal
    }

    private static func makeStrengthSession(at start: Date, durationMinutes: Double = 45) throws -> TrainingSession {
        let gym = Gym.starters[0]
        let lift = PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 135, reps: 8),
            SetTarget(load: 135, reps: 8),
            SetTarget(load: 135, reps: 8),
            SetTarget(load: 135, reps: 8),
        ])
        var session = try TrainingSession(
            plan: WorkoutPlan(gym: gym, split: .push, minutes: 45, lifts: [lift], isReplay: true),
            startedAt: start
        )
        for i in 0..<4 {
            try session.record(try #require(session.next), load: 135, reps: 8, effort: 2, at: start.addingTimeInterval(Double(i + 1) * 300))
        }
        try session.finish(at: start.addingTimeInterval(durationMinutes * 60))
        return session
    }

    private static func makeRun(at start: Date, durationMinutes: Double = 50) -> HealthWorkout {
        var run = HealthWorkout(
            id: UUID(),
            title: "Running",
            activity: .run,
            source: "Fitbit",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: start,
            endedAt: start.addingTimeInterval(durationMinutes * 60),
            duration: durationMinutes * 60,
            distanceMeters: 2.01 * 1609.344,
            averageHeartRate: 153,
            maximumHeartRate: 181
        )
        run.autoRating = WorkoutAutoRater.rate(workout: run)
        return run
    }

    private static func makeWalk(at start: Date, durationMinutes: Double = 30) -> HealthWorkout {
        var walk = HealthWorkout(
            id: UUID(),
            title: "Walking",
            activity: .walk,
            source: "Apple Watch",
            startedAt: start,
            endedAt: start.addingTimeInterval(durationMinutes * 60),
            duration: durationMinutes * 60
        )
        walk.autoRating = WorkoutAutoRater.rate(workout: walk)
        return walk
    }

    @Test("Classifies strength only, 50-min run only, run + strength (Mixed), walk only (Light), and nothing (Rest) matching §11 within 1 point")
    func fiveFixtureDayClassifications() throws {
        let cal = Self.utcCalendar()
        let day = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 0)))
        let morning = day.addingTimeInterval(8 * 3600)
        let noon = day.addingTimeInterval(12 * 3600)

        let session = try Self.makeStrengthSession(at: noon, durationMinutes: 45)
        let run = Self.makeRun(at: morning, durationMinutes: 50)
        let walk = Self.makeWalk(at: morning, durationMinutes: 30)

        let expectedStrengthStrain = 45.0 * Double(WorkoutAutoRater.rate(session: session).effort) / 5.0
        let expectedRunStrain = 50.0 * Double(run.autoRating!.effort) / 5.0
        let expectedWalkStrain = 30.0 * Double(walk.autoRating!.effort) / 5.0

        // 1. Strength only -> .strength
        let strengthOnly = WeekClassifier.classifyDay(date: day, sessions: [session], now: day.addingTimeInterval(72_000))
        #expect(strengthOnly.type == .strength)
        #expect(strengthOnly.isActive)
        #expect(abs(strengthOnly.strengthStrain - expectedStrengthStrain) < 1.0)
        #expect(strengthOnly.cardioStrain == 0)

        // 2. 50-min run only -> .cardio
        let runOnly = WeekClassifier.classifyDay(date: day, importedWorkouts: [run], now: day.addingTimeInterval(72_000))
        #expect(runOnly.type == .cardio)
        #expect(runOnly.isActive)
        #expect(abs(runOnly.cardioStrain - expectedRunStrain) < 1.0)
        #expect(runOnly.strengthStrain == 0)

        // 3. Run + strength -> .mixed (both present, neither >= 60%)
        let mixed = WeekClassifier.classifyDay(
            date: day,
            sessions: [session],
            importedWorkouts: [run],
            now: day.addingTimeInterval(72_000)
        )
        #expect(mixed.type == .mixed)
        #expect(mixed.isActive)
        #expect(abs(mixed.strengthStrain - expectedStrengthStrain) < 1.0)
        #expect(abs(mixed.cardioStrain - expectedRunStrain) < 1.0)
        #expect(abs(mixed.totalStrain - (expectedStrengthStrain + expectedRunStrain)) < 1.0)

        // 4. Walk only -> .light (still counts as active!)
        let walkOnly = WeekClassifier.classifyDay(date: day, importedWorkouts: [walk], now: day.addingTimeInterval(72_000))
        #expect(walkOnly.type == .light)
        #expect(walkOnly.isActive)
        #expect(abs(walkOnly.cardioStrain - expectedWalkStrain) < 1.0)

        // 5. Nothing -> .rest (not active)
        let restDay = WeekClassifier.classifyDay(date: day, now: day.addingTimeInterval(72_000))
        #expect(restDay.type == .rest)
        #expect(!restDay.isActive)
        #expect(restDay.totalStrain == 0)
    }

    @Test("Next-day suggestion follows alternating strength, cardio, rest pattern unless recovery < 40")
    func alternatingPatternAndLowRecoveryOverride() throws {
        let cal = Self.utcCalendar()
        let start = try #require(cal.date(from: DateComponents(year: 2026, month: 12, day: 18, hour: 0)))

        // Pattern: Strength, Cardio, Rest, Strength, Cardio, Rest, Strength (Day 6 -> today is Strength)
        let pattern: [WeekDayActivityType] = [.strength, .cardio, .rest, .strength, .cardio, .rest, .strength]
        let days = pattern.enumerated().map { idx, type in
            WeekDayClassification(
                date: start.addingTimeInterval(Double(idx) * 86_400),
                type: type,
                isFuture: false,
                strengthStrain: type == .strength ? 64 : 0,
                cardioStrain: type == .cardio ? 70 : 0,
                totalStrain: type == .rest ? 0 : 65,
                strainTarget: 70,
                activeMinutes: type == .rest ? 0 : 45,
                workoutCount: type == .rest ? 0 : 1
            )
        }

        // Good recovery (75): after Strength, pattern predicts Cardio
        let afterStrength = WeekClassifier.suggestNextDay(recentDays: days, todayRecovery: 75)
        #expect(afterStrength.kind == .cardio)
        #expect(!afterStrength.isLowRecoveryOverride)

        // Low recovery (35 < 40): overrides pattern -> Rest!
        let lowRecovery = WeekClassifier.suggestNextDay(recentDays: days, todayRecovery: 35)
        #expect(lowRecovery.kind == .rest)
        #expect(lowRecovery.isLowRecoveryOverride)

        // If today is Cardio (day 7): pattern predicts Rest
        var afterCardioDays = days
        afterCardioDays.append(WeekDayClassification(
            date: start.addingTimeInterval(7 * 86_400),
            type: .cardio,
            isFuture: false,
            strengthStrain: 0,
            cardioStrain: 70,
            totalStrain: 70,
            strainTarget: 70,
            activeMinutes: 50,
            workoutCount: 1
        ))
        #expect(WeekClassifier.suggestNextDay(recentDays: afterCardioDays, todayRecovery: 75).kind == .rest)

        // If today is Rest (day 8): pattern predicts Strength
        afterCardioDays.append(WeekDayClassification(
            date: start.addingTimeInterval(8 * 86_400),
            type: .rest,
            isFuture: false,
            strengthStrain: 0,
            cardioStrain: 0,
            totalStrain: 0,
            strainTarget: 70,
            activeMinutes: 0,
            workoutCount: 0
        ))
        #expect(WeekClassifier.suggestNextDay(recentDays: afterCardioDays, todayRecovery: 80, preferredNextSplit: .push).kind == .strength)
    }

    @Test("8 weeks (56 days) of data classifies and computes next-day suggestion well under 300 ms")
    func eightWeeksPerformanceBenchmark() throws {
        let cal = Self.utcCalendar()
        let start = try #require(cal.date(from: DateComponents(year: 2026, month: 11, day: 1, hour: 0)))
        let today = cal.date(byAdding: .day, value: 55, to: start)!

        var sessions: [TrainingSession] = []
        var imports: [HealthWorkout] = []
        var passive: [Date: WeekDayPassiveMetrics] = [:]

        for offset in 0..<56 {
            let day = cal.date(byAdding: .day, value: offset, to: start)!
            switch offset % 3 {
            case 0:
                sessions.append(try Self.makeStrengthSession(at: day.addingTimeInterval(12 * 3600), durationMinutes: 45))
                passive[day] = WeekDayPassiveMetrics(steps: 6_500, recoveryScore: 78)
            case 1:
                imports.append(Self.makeRun(at: day.addingTimeInterval(8 * 3600), durationMinutes: 50))
                passive[day] = WeekDayPassiveMetrics(steps: 9_200, recoveryScore: 72)
            default:
                passive[day] = WeekDayPassiveMetrics(steps: 1_500, activeMinutes: 10, recoveryScore: 84)
            }
        }

        let clock = ContinuousClock()
        var summary: WeekClassificationSummary?
        let elapsed = clock.measure {
            summary = WeekClassifier.classifyRange(
                startDay: start,
                dayCount: 56,
                today: today,
                sessions: sessions,
                importedWorkouts: imports,
                passiveByDay: passive,
                todayRecovery: 78,
                calendar: cal
            )
        }
        let elapsedMs = Double(elapsed.components.seconds) * 1000.0
            + Double(elapsed.components.attoseconds) / 1e15

        #expect(elapsedMs < 300.0, "Expected < 300 ms for 8 weeks, took \(elapsedMs) ms")
        #expect(summary?.days.count == 56)
        #expect((summary?.activeDaysCount ?? 0) > 30)
    }
}
