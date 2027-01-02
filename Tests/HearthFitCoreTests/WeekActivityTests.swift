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
        #expect(summary.days.map(\.kind) == [.strength, .cardio, .rest, .mixed, .rest, .ahead, .ahead])
        #expect(summary.days.map(\.minutes) == [50, 50, 28, 100, 0, 0, 0])
        #expect(summary.days[3].sessions.map(\.activity) == [.cardio, .fullBody])
        let mixed = summary.days[3]
        let feed = TodayTimelinePresentationBuilder.build(from: mixed.timeline,
            historicalSleep: (440, "Overnight", "Health"), dayWorkouts: mixed.workouts, includeOvernightSummary: true)
        #expect(feed.pastFeedItems.map(\.kind) == [.sleep, .cardioWorkout, .strengthSession, .steps])
        #expect(feed.formattedStrainSum == TodayStrainFormatter.format(mixed.total))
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

    @Test func ringIdentitiesFollowClassifiedDaysSessionsAndTomorrowOnly() {
        let imports = [workout(.run, -3), workout(.walk, -2), workout(.strength, -1, minute: 900), workout(.ride, -1)]
        let week = WeekActivitySummary(at: day(0), now: day(0), sessions: [], imports: imports,
            readings: [day(0): WeekDayReadings(steps: 0)], nextSplit: .legs, calendar: calendar)
        let rings = week.rings()
        #expect(week.suggestion == .legs)
        #expect(rings.map(\.activity) == [nil, .cardio, .rest, .fullBody, .rest, .legs, nil])
        #expect(rings.map(\.glyph) == ["—", "♥", "☾", "✦", "☾", "▲", "—"])
        #expect(rings[3].captions.map(\.activity) == rings[3].day.sessions.map(\.activity))
        #expect(rings[3].day.strengthActivity == .fullBody)
        #expect(rings[3].day.cardioActivity == .cardio)
        #expect(week.rings(showSuggestion: false).map(\.activity) == week.days.map(\.activity))
        #expect(TrainingGroup.splitGroups.compactMap { WeekActivity(group: $0) } == [.push, .pull, .legs])
        #expect(WeekActivity(group: .core) == nil)

        // A recovery-driven recommendation must win even with a strength split queued.
        let low = WeekActivitySummary(at: day(0), now: day(0), sessions: [], imports: imports,
            readings: [day(0): WeekDayReadings(recovery: 30)], nextSplit: .legs, calendar: calendar)
        #expect(low.rings()[5].activity == low.suggestion)
        #expect(low.rings()[5].glyph == WeekActivity.rest.glyph)
    }

    private func recordedDay(_ workouts: [HealthWorkout], steps: Int = 15_000) -> WeekActivityDay {
        WeekActivitySummary(at: day(0), now: day(0), sessions: [], imports: workouts,
            readings: [day(-1): .init(steps: steps, activeMinutes: 90)], nextSplit: .legs, calendar: calendar).days[3]
    }

    @Test func passiveStepsCannotDecideDayType() {
        let steps = recordedDay([])
        #expect(steps.kind == .rest)
        #expect(steps.total == 15)
        let ring = WeekRingModel(day: steps, suggestion: nil)
        #expect(steps.cardioActivity == nil && steps.trainingStrain == 0)
        #expect(ring.names == ["☾ Rest"] && ring.metric == "0 sets")
        #expect(ring.walkNote == nil)
        #expect(TodayTimelinePresentationBuilder.build(from: steps.timeline).hasRestActivity)
        #expect(TodayTimelinePresentationBuilder.build(from: steps.timeline).dayKind == .rest)
        #expect(recordedDay([workout(.strength, -1)]).kind == .strength)
        #expect(recordedDay([workout(.other, -1)]).kind == .rest)
        let empty = WeekActivitySummary(at: day(0), now: day(0), sessions: [], imports: [],
            readings: [day(-1): .init(planned: true)], nextSplit: .legs, calendar: calendar)
        #expect(empty.days[2].kind == .missing)
        #expect(empty.days[3].kind == .planned)
    }

    @Test func walksStayInTimelineAndRetainLoad() {
        var walk = workout(.walk, -1)
        walk.title = "Walking"
        walk.kilocalories = 125
        let walks = recordedDay([walk, workout(.walk, -1, minute: 650)])
        let feed = TodayTimelinePresentationBuilder.build(from: walks.timeline)
        #expect(walks.kind == .rest)
        #expect(feed.dayKind == .rest)
        #expect(feed.pastFeedItems.map(\.kind) == [.lightActivity, .lightActivity, .steps])
        #expect(feed.pastFeedItems.first?.title == "Walk · 28 min")
        #expect(WeekRingModel(day: walks, suggestion: nil).walkNote == "◌ Walk 56 min")
        #expect(feed.completedSessionCount == 2)
        #expect(walks.workouts.first { $0.id == walk.id }?.kilocalories == 125)
        #expect(walks.total > 15)
        #expect(walks.timeline.scorecard.accumulatedStrain == walks.total)
        let lift = recordedDay([walk, workout(.strength, -1, minute: 800)])
        #expect(lift.kind == .strength)
        let strengthRing = WeekRingModel(day: lift, suggestion: nil)
        #expect(strengthRing.walkNote == "◌ Walk 28 min")
        #expect(strengthRing.names.count == 1 && lift.cardioActivity == nil)
        #expect(!strengthRing.metric.contains("sessions"))
        #expect(TodayTimelinePresentationBuilder.build(from: lift.timeline).dayKind == .strength)
        #expect(TodayPastFeedCardModel.Kind.synced(.init(id: "walk", title: "20-min Walk",
            category: .cardio, activeMinutes: 20)) == .lightActivity)
    }

    @Test func restRingAndQuietWalkCardPreserveMetricsAndDetail() throws {
        let start = day(-2).addingTimeInterval(8.5 * 3600)
        let walk = HealthWorkout(id: UUID(), title: "Walking", activity: .walk, source: "Health Connect",
            startedAt: start, endedAt: start.addingTimeInterval(1920), duration: 1920,
            distanceMeters: 2600, kilocalories: 123, averageHeartRate: 98,
            heartRateZones: [.init(zone: .zone1, minBpm: 80, maxBpm: 110, durationSeconds: 1920, fraction: 1)])
        let week = WeekActivitySummary(at: day(0), now: day(0), sessions: [], imports: [walk],
            readings: [day(-2): .init(steps: 3900)], nextSplit: .legs, unit: .kilometers, calendar: calendar)
        let ring = week.rings()[2]
        #expect(ring.title == "Rest" && ring.glyph == "☾")
        #expect(ring.names == ["☾ Rest"] && ring.metric == "0 sets")
        #expect(ring.walkNote == "◌ Walk 32 min")
        #expect(ring.spoken.contains("Rest, Rest, 0 sets, with a 32 minute walk"))
        #expect(!ring.spoken.contains("cardio"))
        #expect(ring.day.cardioActivity == nil && ring.day.trainingStrain == 0)
        let feed = TodayTimelinePresentationBuilder.build(from: ring.day.timeline, dayWorkouts: [walk])
        let card = try #require(feed.pastFeedItems.first)
        #expect(feed.hasRestActivity && feed.latestPastPeekTitle == "Walk · 32 min")
        #expect(card.title == "Walk · 32 min")
        #expect(card.metricSummary == "2.6 km · 98 bpm")
        #expect(card.takeaway == "Light activity · counts toward strain")
        #expect(card.segments.isEmpty && card.formattedStrainChip == nil)
        #expect(card.workoutID == walk.id.uuidString && card.strainPoints > 0)
        #expect(feed.pastFeedItems.last?.formattedStrainChip != nil)
        #expect(feed.formattedStrainSum == TodayStrainFormatter.format(ring.day.total))
        #expect(ring.day.workouts.first?.kilocalories == 123)
    }

    @Test(arguments: [HealthWorkout.Activity.run, .ride, .row, .swim, .mixed, .upper, .legs])
    func nonWalkingCardioQualifiesEvenWithAWalk(activity: HealthWorkout.Activity) {
        let day = recordedDay([workout(activity, -1), workout(.walk, -1, minute: 600)], steps: 0)
        #expect(day.kind == .cardio)
        #expect(TodayTimelinePresentationBuilder.build(from: day.timeline).dayKind == .cardio)
    }

    @Test func hikePaceDoesNotAffectOtherLegActivities() {
        var hike = workout(.legs, -1)
        hike.title = "Hiking"
        for distance: Double? in [nil, 3_000, 6_000, 6_001] {
            hike.distanceMeters = distance // 50 minutes, with 6 km exactly at 2 m/s.
            let day = recordedDay([hike])
            let expected: WeekDayKind = distance == 6_001 ? .cardio : .rest
            #expect(day.kind == expected)
            #expect(TodayTimelinePresentationBuilder.build(from: day.timeline).dayKind == expected)
        }
        hike.distanceMeters = nil
        for title in ["Stair climbing", "Elliptical"] {
            hike.title = title
            #expect(recordedDay([hike]).kind == .cardio)
        }
    }

    @Test func walkHistoryPredictsRest() {
        let recent = (-6...0).map { workout(.walk, $0) }
        let week = WeekActivitySummary(at: day(0), now: day(0).addingTimeInterval(43200),
            sessions: [], imports: recent, nextSplit: .legs, calendar: calendar)
        #expect(week.suggestion == .rest)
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

extension WeekActivityTests {
    @Test func eightGrayscaleIdentitiesAndReadableThemePairs() {
        let types = WeekActivity.allCases
        #expect(Set(types.map(\.glyph)).count == 8)
        for theme in [ThemePalette.light, ThemePalette.dark] {
            for type in types {
                for background in [theme.canvas, theme.surface, theme.raised] {
                    #expect(theme[keyPath: type.token].contrastRatio(against: background) >= 4.5)
                }
            }
        }
    }
}
