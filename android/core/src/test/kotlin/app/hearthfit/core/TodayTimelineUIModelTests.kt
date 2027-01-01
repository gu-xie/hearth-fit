package app.hearthfit.core

import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TodayTimelineUIModelTests {

    private fun utcInstant(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Instant =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneOffset.UTC).toInstant()

    @Test
    fun headerCollapsesAt42PxInEitherDirectionWithHysteresis() {
        var state = TodayHeaderCollapseState()
        assertFalse(state.isCollapsed)

        // Just under 42 stays expanded
        state = state.updated(41.9)
        assertFalse(state.isCollapsed)
        state = state.updated(-41.9)
        assertFalse(state.isCollapsed)

        // Exactly 42 px down into future collapses
        state = state.updated(42.0)
        assertTrue(state.isCollapsed)

        // Hysteresis band [18, 42) stays collapsed
        state = state.updated(30.0)
        assertTrue(state.isCollapsed)
        state = state.updated(18.0)
        assertTrue(state.isCollapsed)

        // Below 18 restores expanded hero
        state = state.updated(17.9)
        assertFalse(state.isCollapsed)

        // Scrolling UP 42 px into past also collapses
        state = state.updated(-42.0)
        assertTrue(state.isCollapsed)
        state = state.updated(0.0)
        assertFalse(state.isCollapsed)

        // Floating return chip
        assertNull(TodayHeaderCollapseState.floatingReturnLabel(0.0))
        assertEquals("Now ↓", TodayHeaderCollapseState.floatingReturnLabel(-150.0))
        assertEquals("Now ↑", TodayHeaderCollapseState.floatingReturnLabel(150.0))
    }

    @Test
    fun pastFeedItemsSumExactlyToStrainRing() {
        val now = utcInstant(2026, 6, 16, 14, 15)
        val sleep = TodaySleepSummary(
            id = "sleep-1",
            startedAt = utcInstant(2026, 6, 15, 22, 48),
            endedAt = utcInstant(2026, 6, 16, 6, 30),
            asleepMinutes = 462,
            source = "Pixel Watch",
        )
        val runStart = utcInstant(2026, 6, 16, 8, 10)
        val runWorkout = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Morning Run",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = runStart,
            endedAt = runStart.plusSeconds(50 * 60),
            duration = 50.0 * 60.0,
            distanceMeters = 8400.0,
            kilocalories = 615.0,
            averageHeartRate = 153.0,
            maximumHeartRate = 181.0,
            effortScore = 7.0,
            rawSource = "com.fitbit.FitbitMobile",
        )
        val gym = Gym.starters[0]
        val liftStart = utcInstant(2026, 6, 16, 12, 20)
        val liftEnd = liftStart.plusSeconds(48 * 60)
        val lift = PlannedLift(
            exercise = Exercise.benchPress,
            sets = List(4) { SetTarget(load = 185.0, reps = 6) },
        )
        val plan = WorkoutPlan(gym = gym, split = Split.push, minutes = 48, lifts = listOf(lift), isReplay = true)
        var session = TrainingSession.create(plan = plan, startedAt = liftStart)
        repeat(4) { i ->
            session = session.recording(
                position = requireNotNull(session.next),
                load = 185.0,
                reps = 6,
                effort = 2,
                at = liftStart.plusSeconds((i + 1) * 400L),
            )
        }
        session = session.finishing(at = liftEnd)

        val snapshot = TodayTimelineBuilder.build(
            now = now,
            sessions = listOf(session),
            importedWorkouts = listOf(runWorkout),
            sleepSessions = listOf(sleep),
            stepsToday = 8_420,
            readiness = TodayReadinessInput(
                hrvScore = 85.0,
                restingHeartRateScore = 80.0,
                sleepScore = 80.0,
                baselineNights = 14,
            ),
            sleepGoalMinutes = 480,
            zone = ZoneOffset.UTC,
        )

        val presentation = TodayTimelinePresentationBuilder.build(
            snapshot = snapshot,
            zone = ZoneOffset.UTC,
            recoveryUsualLow = 68,
            recoveryUsualHigh = 84,
            recoveryUsualMedian = 76,
        )

        assertEquals(4, presentation.pastFeedItems.size)
        assertEquals(TodayPastFeedCardModel.Kind.Sleep, presentation.pastFeedItems.first().kind)
        assertEquals(TodayPastFeedCardModel.Kind.Steps, presentation.pastFeedItems.last().kind)
        assertEquals(3, presentation.completedSessionCount)
        assertEquals("↑ 3 completed today", presentation.completedJumpPillLabel)

        val sumOfPastCards = TodayStrainFormatter.roundTenth(
            presentation.pastFeedItems.sumOf { it.strainPoints },
        )
        assertEquals(sumOfPastCards, presentation.strainRingTotal)
        assertEquals(TodayStrainFormatter.format(sumOfPastCards), presentation.strainRing.centerValue)
        assertEquals(TodayStrainFormatter.format(sumOfPastCards), presentation.strainDetail.strainTotalFormatted)
        assertEquals(3, presentation.strainDetail.rows.size)
    }

    @Test
    fun tappingRingOpensLatestCompletedReadingEvenWhenOfflineOrCached() {
        val now = utcInstant(2026, 6, 16, 14, 40)
        val snapshot = TodayTimelineBuilder.build(
            now = now,
            stepsToday = 4_200,
            readiness = null,
            zone = ZoneOffset.UTC,
        )

        val presentation = TodayTimelinePresentationBuilder.build(
            snapshot = snapshot,
            zone = ZoneOffset.UTC,
            recoveryUsualLow = 68,
            recoveryUsualHigh = 84,
            recoveryUsualMedian = 76,
            historicalRecovery = TodayHistoricalRecovery(score = 78, dateLabel = "Yesterday · Cached"),
            historicalSleep = TodayHistoricalSleep(asleepMinutes = 444, dateLabel = "Yesterday · Cached", source = "Pixel Watch"),
            isOffline = true,
        )

        val recDetail = presentation.detail(TodayRingKind.Recovery)
        assertEquals(78, recDetail.recoveryScore)
        assertEquals("Yesterday · Cached", recDetail.readingTimestampLabel)
        assertTrue(recDetail.isCachedOrHistorical)
        assertEquals(68, recDetail.recoveryUsualLow)
        assertEquals(84, recDetail.recoveryUsualHigh)
        assertEquals(3, recDetail.rows.size)

        val sleepDetail = presentation.detail(TodayRingKind.Sleep)
        assertEquals("Sleep · 7h 24m", sleepDetail.title)
        assertEquals("Yesterday · Cached", sleepDetail.readingTimestampLabel)
        assertTrue(sleepDetail.isCachedOrHistorical)

        val strainDetail = presentation.detail(TodayRingKind.Strain)
        assertEquals("4.2", strainDetail.strainTotalFormatted)
        assertEquals(1, strainDetail.rows.size)
    }

    @Test
    fun missingStatesRenderDashedTrackNeverZero() {
        val now = utcInstant(2026, 6, 15, 8, 30)
        val snapshot = TodayTimelineBuilder.build(
            now = now,
            readiness = TodayReadinessInput(baselineNights = 1),
            zone = ZoneOffset.UTC,
        )

        val day1 = TodayTimelinePresentationBuilder.build(
            snapshot = snapshot,
            zone = ZoneOffset.UTC,
            baselineNights = 1,
        )
        assertTrue(day1.recoveryRing.isDashed)
        assertEquals("—", day1.recoveryRing.centerValue)
        assertNotEquals("0", day1.recoveryRing.centerValue)
        assertEquals("Day 1 of 7", day1.recoveryRing.subtitle)

        val noPerm = TodayTimelinePresentationBuilder.build(
            snapshot = snapshot,
            zone = ZoneOffset.UTC,
            needsHealthPermission = true,
        )
        assertTrue(noPerm.recoveryRing.isDashed)
        assertEquals("—", noPerm.recoveryRing.centerValue)
        assertTrue(noPerm.recoveryDetail.needsPermission)
        assertTrue(noPerm.sleepRing.isDashed)
        assertTrue(noPerm.sleepDetail.needsPermission)
    }

    @Test
    fun responsiveLayoutMatchesPhoneDuoFoldedDuoUnfoldedAndLargeText() {
        val pixel = TodayResponsiveLayout.resolve(412.0, isLargeAccessibilityText = false, hasPastItems = true)
        assertFalse(pixel.isDualPane)
        assertEquals(TodayHeroLayoutMode.SplitTwoColumn, pixel.heroMode)
        assertTrue(pixel.showLatestPastPeek)

        val duoFolded = TodayResponsiveLayout.resolve(360.0, isLargeAccessibilityText = false, hasPastItems = true)
        assertFalse(duoFolded.isDualPane)
        assertEquals(TodayHeroLayoutMode.StackedRingsAboveVerdict, duoFolded.heroMode)
        assertFalse(duoFolded.showLatestPastPeek)

        val duoUnfolded = TodayResponsiveLayout.resolve(720.0, isLargeAccessibilityText = false, hasPastItems = true)
        assertTrue(duoUnfolded.isDualPane)
        assertEquals(TodayHeroLayoutMode.StackedRingsAboveVerdict, duoUnfolded.heroMode)
        assertFalse(duoUnfolded.showLatestPastPeek)

        val largeText = TodayResponsiveLayout.resolve(412.0, isLargeAccessibilityText = true, hasPastItems = true)
        assertFalse(largeText.isDualPane)
        assertEquals(TodayHeroLayoutMode.StackedRingsAboveVerdict, largeText.heroMode)
        assertFalse(largeText.showLatestPastPeek)
    }
}
