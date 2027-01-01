import Foundation
import Testing
@testable import HearthFitCore

struct WeekActivityTests {
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        calendar.firstWeekday = 1
        return calendar
    }

    private func day(_ offset: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 10, day: 15 + offset))!
    }

    private func workout(_ activity: HealthWorkout.Activity, _ offset: Int, minute: Int = 480) -> HealthWorkout {
        let start = day(offset).addingTimeInterval(Double(minute * 60))
        let duration: Double = activity == .walk ? 1680 : 3000
        return HealthWorkout(id: UUID(), title: "Session", activity: activity, source: "Watch",
            startedAt: start, endedAt: start.addingTimeInterval(duration), duration: duration)
    }

    @Test func fixtureWeekReconcilesWithTodayAndFollowsCalendar() throws {
        let imports = [workout(.strength, -4), workout(.run, -3), workout(.walk, -2),
                       workout(.strength, -1, minute: 900), workout(.ride, -1)]
        let signals = [day(0): WeekDayReadings(steps: 0), day(-1): WeekDayReadings(steps: 8420)]
        let summary = WeekActivitySummary(at: day(0), now: day(0), sessions: [], imports: imports,
            readings: signals, nextSplit: .legs, calendar: calendar)
        #expect(summary.days.map(\.kind) == [.strength, .cardio, .light, .mixed, .rest, .ahead, .ahead])
        #expect(summary.days.map(\.minutes) == [50, 50, 28, 100, 0, 0, 0])
        #expect(summary.days[3].sessions.map(\.activity) == [.cardio, .fullBody])
        #expect(summary.activeDays == 4)
        #expect(summary.selectedDate == day(-1))
        for record in summary.days {
            #expect(abs(record.total - (record.timeline.scorecard.accumulatedStrain ?? 0)) < 0.0001)
        }
        var monday = calendar
        monday.firstWeekday = 2
        let live = WeekActivitySummary(at: day(0), now: day(0).addingTimeInterval(43200), sessions: [],
            imports: imports + [workout(.run, 0)], readings: signals, nextSplit: .legs, calendar: monday)
        #expect(live.days.first?.date == day(-3))
        #expect(live.selectedDate == day(0))
        #expect(live.days[3].kind == .cardio)
    }

    @Test func thresholdsAndGaps() {
        let lift = WeekSession(activity: .push, name: "Push", minutes: 30, strain: 6)
        func classify(_ strength: Double, _ cardio: Double) -> WeekDayKind {
            WeekClassifier.classify(strength: strength, cardio: cardio, minutes: 30, sessions: [lift], readings: .init())
        }
        #expect(classify(6, 4) == .strength)
        #expect(classify(5, 5) == .mixed)
        #expect(classify(4, 6) == .cardio)
        #expect(WeekClassifier.classify(strength: 0, cardio: 0, minutes: 0, sessions: [], readings: .init()) == .missing)
        #expect(WeekClassifier.classify(strength: 0, cardio: 0, minutes: 0, sessions: [], readings: .init(planned: true)) == .planned)
        #expect(WeekClassifier.classify(strength: 0, cardio: 1, minutes: 20, sessions: [], readings: .init()) == .light)
        #expect(WeekClassifier.classify(strength: 0, cardio: 0, minutes: 19, sessions: [], readings: .init()) == .rest)
        #expect([Split.push, .pull, .legs, .upper, .lower, .full].map(WeekActivity.init) + [.cardio, .rest] == WeekActivity.allCases)
    }

    @Test func nativeSessionAndItsWatchCopyCountOnceAcrossEightWeeks() throws {
        let start = day(0).addingTimeInterval(8 * 3600)
        let lift = PlannedLift(exercise: .benchPress, sets: [SetTarget(load: 135, reps: 8)])
        let plan = WorkoutPlan(gym: Gym.starters[0], split: .pull, minutes: 50, lifts: [lift], isReplay: true)
        var session = try TrainingSession(plan: plan, startedAt: start)
        try session.record(try #require(session.next), load: 135, reps: 8, effort: 2, at: start.addingTimeInterval(300))
        try session.finish(at: start.addingTimeInterval(3000))
        let history = (1...55).map { workout(.run, -$0) } + [workout(.strength, 0)]
        let began = ContinuousClock.now
        let week = WeekActivitySummary(at: day(0), now: day(0).addingTimeInterval(43200),
            sessions: [session], imports: history, nextSplit: .legs, calendar: calendar)
        let elapsed = began.duration(to: .now)
        #expect(elapsed < .milliseconds(300))
        #expect(week.days[4].sessions.map(\.activity) == [.pull])
        #expect(week.days[4].sets == 1)
        #expect(week.days[4].strength == WorkoutAutoRater.rate(session: session).strainContribution)
    }

    @Test func patternAndRecovery() {
        let history: [WeekDayKind] = [.strength, .cardio, .rest, .strength, .cardio, .rest, .strength]
        #expect(WeekClassifier.suggest(history: history, recovery: 40, nextSplit: .legs) == .cardio)
        #expect(WeekClassifier.suggest(history: history, recovery: 39, nextSplit: .legs) == .rest)
        #expect(WeekClassifier.suggest(history: Array(history.dropLast()), recovery: 82, nextSplit: .legs) == .legs)
        #expect(WeekClassifier.suggest(history: history + Array(repeating: .missing, count: 14), recovery: nil, nextSplit: .legs) == nil)
    }
}
