import Foundation
import Testing
@testable import HearthFitCore

@Suite("Today Timeline UI Presentation Model (#91)")
struct TodayTimelineUIModelTests {

    private func utcCalendar() -> Calendar {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(secondsFromGMT: 0)!
        return cal
    }

    private func utcDate(_ year: Int, _ month: Int, _ day: Int, _ hour: Int, _ minute: Int = 0) -> Date {
        let cal = utcCalendar()
        return cal.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute))!
    }

    @Test("Header collapses at 42 px of scroll in either direction with 18 px hysteresis")
    func headerCollapsesAt42PxWithHysteresis() {
        var state = TodayHeaderCollapseState()
        #expect(!state.isCollapsed)

        // Just under threshold stays expanded
        state.update(scrollDeltaFromNow: 41.9)
        #expect(!state.isCollapsed)
        state.update(scrollDeltaFromNow: -41.9)
        #expect(!state.isCollapsed)

        // Exactly 42 px down into future collapses
        state.update(scrollDeltaFromNow: 42.0)
        #expect(state.isCollapsed)

        // Inside hysteresis band (18..<42) stays collapsed to prevent oscillation
        state.update(scrollDeltaFromNow: 30.0)
        #expect(state.isCollapsed)
        state.update(scrollDeltaFromNow: 18.0)
        #expect(state.isCollapsed)

        // Dropping below 18 restores expanded hero
        state.update(scrollDeltaFromNow: 17.9)
        #expect(!state.isCollapsed)

        // Scrolling UP 42 px into past also collapses
        state.update(scrollDeltaFromNow: -42.0)
        #expect(state.isCollapsed)
        state.update(scrollDeltaFromNow: 0.0)
        #expect(!state.isCollapsed)

        // Floating return chip direction
        #expect(TodayHeaderCollapseState.floatingReturnLabel(scrollDeltaFromNow: 0) == nil)
        #expect(TodayHeaderCollapseState.floatingReturnLabel(scrollDeltaFromNow: -150) == "Now ↓")
        #expect(TodayHeaderCollapseState.floatingReturnLabel(scrollDeltaFromNow: 150) == "Now ↑")
    }

    @Test("Past-feed items sum EXACTLY to the Strain ring value across sleep, run, strength, and steps")
    func pastFeedItemsSumExactlyToStrainRing() throws {
        let cal = utcCalendar()
        let now = utcDate(2026, 6, 16, 14, 15)

        let sleep = TodaySleepSummary(
            id: "sleep-1",
            startedAt: utcDate(2026, 6, 15, 22, 48),
            endedAt: utcDate(2026, 6, 16, 6, 30),
            asleepMinutes: 462,
            source: "Apple Watch"
        )

        let runStart = utcDate(2026, 6, 16, 8, 10)
        let runEnd = runStart.addingTimeInterval(50 * 60)
        let runWorkout = HealthWorkout(
            id: UUID(),
            title: "Morning Run",
            activity: .run,
            source: "Fitbit",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: runStart,
            endedAt: runEnd,
            duration: 50 * 60,
            distanceMeters: 8400,
            kilocalories: 615,
            averageHeartRate: 153,
            maximumHeartRate: 181,
            effortScore: 7
        )

        let gym = Gym.starters[0]
        let liftStart = utcDate(2026, 6, 16, 12, 20)
        let liftEnd = liftStart.addingTimeInterval(48 * 60)
        let lift = PlannedLift(exercise: .benchPress, sets: [
            SetTarget(load: 185, reps: 6),
            SetTarget(load: 185, reps: 6),
            SetTarget(load: 185, reps: 6),
            SetTarget(load: 185, reps: 6),
        ])
        var session = try TrainingSession(
            plan: WorkoutPlan(gym: gym, split: .push, minutes: 48, lifts: [lift], isReplay: true),
            startedAt: liftStart
        )
        for i in 0..<4 {
            try session.record(try #require(session.next), load: 185, reps: 6, effort: 2, at: liftStart.addingTimeInterval(Double(i + 1) * 400))
        }
        try session.finish(at: liftEnd)

        let snapshot = TodayTimelineBuilder.build(
            now: now,
            sessions: [session],
            importedWorkouts: [runWorkout],
            sleepSessions: [sleep],
            stepsToday: 8_420,
            readiness: TodayReadinessInput(
                hrvScore: 85,
                restingHeartRateScore: 80,
                sleepScore: 80,
                baselineNights: 14
            ),
            sleepGoalMinutes: 480,
            calendar: cal
        )

        let presentation = TodayTimelinePresentationBuilder.build(
            from: snapshot,
            recoveryUsualRange: 68...84,
            recoveryUsualMedian: 76
        )

        // Past items include Sleep, Run, Push, and Steps
        #expect(presentation.pastFeedItems.count == 4)
        #expect(presentation.pastFeedItems.first?.kind == .sleep)
        #expect(presentation.pastFeedItems.last?.kind == .steps)

        // Completed session count counts Sleep + Run + Push = 3 (excludes Steps!)
        #expect(presentation.completedSessionCount == 3)
        #expect(presentation.completedJumpPillLabel == "↑ 3 completed today")

        // EXACT SUM INVARIANT: sum of displayed past-feed cards == Strain ring value
        let sumOfPastCards = TodayStrainFormatter.roundTenth(
            presentation.pastFeedItems.reduce(0.0) { $0 + $1.strainPoints }
        )
        #expect(presentation.strainRingTotal == sumOfPastCards)
        #expect(presentation.strainRing.centerValue == TodayStrainFormatter.format(sumOfPastCards))
        #expect(presentation.strainDetail.strainTotalFormatted == TodayStrainFormatter.format(sumOfPastCards))
        #expect(presentation.strainDetail.rows.count == 3) // Run + Push + Steps (sleep is 0 strain)
    }

    @Test("Tapping any ring opens the latest completed reading, even when today's reading is missing/cached")
    func tappingRingOpensLatestCompletedReading() {
        let now = utcDate(2026, 6, 16, 14, 40)
        let snapshot = TodayTimelineBuilder.build(
            now: now,
            stepsToday: 4_200,
            readiness: nil,
            calendar: utcCalendar()
        )

        // Historical/cached fallback when today's overnight readings haven't synced yet
        let presentation = TodayTimelinePresentationBuilder.build(
            from: snapshot,
            recoveryUsualRange: 68...84,
            recoveryUsualMedian: 76,
            historicalRecovery: (score: 78, dateLabel: "Yesterday · Cached"),
            historicalSleep: (asleepMinutes: 444, dateLabel: "Yesterday · Cached", source: "Apple Watch"),
            isOffline: true
        )

        let recDetail = presentation.detail(for: .recovery)
        #expect(recDetail.recoveryScore == 78)
        #expect(recDetail.readingTimestampLabel == "Yesterday · Cached")
        #expect(recDetail.isCachedOrHistorical)
        #expect(recDetail.recoveryUsualRange == 68...84)
        #expect(recDetail.rows.count == 3)

        let sleepDetail = presentation.detail(for: .sleep)
        #expect(sleepDetail.title == "Sleep · 7h 24m")
        #expect(sleepDetail.readingTimestampLabel == "Yesterday · Cached")
        #expect(sleepDetail.isCachedOrHistorical)

        let strainDetail = presentation.detail(for: .strain)
        #expect(strainDetail.strainTotalFormatted == "4.2")
        #expect(strainDetail.rows.count == 1)
    }

    @Test("Missing permission or Day 1 building renders dashed empty ring with cause, never 0")
    func missingStatesRenderDashedTrackNeverZero() {
        let now = utcDate(2026, 6, 15, 8, 30)
        let snapshot = TodayTimelineBuilder.build(
            now: now,
            readiness: TodayReadinessInput(baselineNights: 1),
            calendar: utcCalendar()
        )

        let day1 = TodayTimelinePresentationBuilder.build(
            from: snapshot,
            baselineNights: 1
        )
        #expect(day1.sleepRing.isDashed)
        #expect(day1.strainRing.isDashed)
        #expect(day1.recoveryRing.isDashed)
        #expect(day1.recoveryRing.centerValue == "—")
        #expect(day1.recoveryRing.centerValue != "0")
        #expect(day1.recoveryRing.subtitle == "Day 1 of 7")

        let noPerm = TodayTimelinePresentationBuilder.build(
            from: snapshot,
            needsHealthPermission: true
        )
        #expect(noPerm.recoveryRing.isDashed)
        #expect(noPerm.recoveryRing.centerValue == "—")
        #expect(noPerm.recoveryDetail.needsPermission)
        #expect(noPerm.sleepRing.isDashed)
        #expect(noPerm.sleepDetail.needsPermission)
    }

    @Test("Empty today keeps an open strain ring while its detail uses the last completed day")
    func priorLoadIsDetailOnly() {
        let ui = TodayTimelinePresentationBuilder.assemblePresentation(
            cards: [], hasStepsSignal: false, historicalStrain: (58, "Yesterday"),
            recoveryState: .missing(cause: "No reading"), sleepState: .missing(cause: "No reading"),
            strainTarget: nil
        )
        #expect(ui.strainRing.isDashed)
        #expect(ui.strainRingTotal == nil)
        #expect(ui.detail(for: .strain).readingTimestampLabel == "Yesterday")
        #expect(ui.detail(for: .strain).strainTotalFormatted == "58")
    }

    @Test("Responsive layout matches iPhone 18 Pro, Duo Folded, Duo Unfolded, and AX3")
    func responsiveLayoutBreakpoints() {
        let iphone18Pro = TodayResponsiveLayout.resolve(viewportWidth: 402, isLargeAccessibilityText: false, hasPastItems: true)
        #expect(!iphone18Pro.isDualPane)
        #expect(iphone18Pro.heroMode == .splitTwoColumn)
        #expect(iphone18Pro.showLatestPastPeek)

        let duoFolded = TodayResponsiveLayout.resolve(viewportWidth: 360, isLargeAccessibilityText: false, hasPastItems: true)
        #expect(!duoFolded.isDualPane)
        #expect(duoFolded.heroMode == .stackedRingsAboveVerdict)
        #expect(!duoFolded.showLatestPastPeek)

        let duoUnfolded = TodayResponsiveLayout.resolve(viewportWidth: 720, isLargeAccessibilityText: false, hasPastItems: true)
        #expect(duoUnfolded.isDualPane)
        #expect(duoUnfolded.heroMode == .stackedRingsAboveVerdict)
        #expect(!duoUnfolded.showLatestPastPeek)

        let ax3 = TodayResponsiveLayout.resolve(viewportWidth: 402, isLargeAccessibilityText: true, hasPastItems: true)
        #expect(!ax3.isDualPane)
        #expect(ax3.heroMode == .stackedRingsAboveVerdict)
        #expect(!ax3.showLatestPastPeek)
    }
}
