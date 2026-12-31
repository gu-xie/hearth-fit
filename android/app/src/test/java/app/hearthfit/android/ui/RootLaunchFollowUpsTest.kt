package app.hearthfit.android.ui

import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.TrendPoint
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.health.VaultTrendDay
import app.hearthfit.android.ui.health.WhyTopic
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.Split
import app.hearthfit.core.WorkoutStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class RootLaunchFollowUpsTest {

    private class MutableClock(
        var currentInstant: Instant,
        private val zoneId: ZoneId = ZoneOffset.UTC,
    ) : Clock() {
        override fun getZone(): ZoneId = zoneId
        override fun withZone(zone: ZoneId): Clock = MutableClock(currentInstant, zone)
        override fun instant(): Instant = currentInstant
    }

    // -------------------------------------------------------------------------
    // 3a: Failed automatic rest expiry at launch stays inline (not global dialog)
    // -------------------------------------------------------------------------

    @Test
    fun failedLaunchRestExpiryStaysInlineWhileExplicitUserActionStillUsesGlobalMessage() {
        val dir = Files.createTempDirectory("hf-root-3a").toFile()
        try {
            val file = LocalLog(File(dir, "training.json"))
            val startedAt = Instant.parse("2026-06-15T12:00:00Z")
            val setup = WorkoutStore(file, now = { startedAt })
            assertTrue(setup.choose(Gym.starters[2]))
            setup.switchTo(Split.push)
            setup.start()
            val first = requireNotNull(setup.log.active?.next)
            assertTrue(setup.save { it.record(first, load = 0.0, reps = 10, at = startedAt) })
            val deadline = requireNotNull(setup.log.active?.restUntil)

            val launchedStore = WorkoutStore(file, now = { deadline })
            assertTrue(file.file.delete())
            assertTrue(file.file.mkdirs())
            File(file.file, "lock").writeText("block")

            // Simulates RootView.handleForegroundSync() at launch:
            assertFalse(launchedStore.expireRestIfNeeded())
            assertNull("Automatic rest expiry must not open RootView AlertDialog", launchedStore.message)
            assertNotNull("Automatic rest expiry failure must surface inline", launchedStore.restExpiryIssue)

            // Explicit user action failure still populates store.message for AlertDialog.
            assertFalse(launchedStore.skipRest())
            assertNotNull(launchedStore.message)

            // Recovery clears inline issue once write succeeds.
            launchedStore.message = null
            assertTrue(file.file.deleteRecursively())
            assertTrue(launchedStore.expireRestIfNeeded())
            assertNull(launchedStore.message)
            assertNull(launchedStore.restExpiryIssue)
        } finally {
            dir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 3b: RootView trends reload executes on refresh/date/repo triggers
    // -------------------------------------------------------------------------

    @Test
    fun reloadTrendsReplacesStaleCachedTrendsWhenRefreshTriggers() = runTest {
        val scoreDate = LocalDate.of(2026, 6, 15)
        val stalePoints = listOf(TrendPoint(scoreDate, VaultTrendDay(readiness = 55)))
        var uiState = HealthV5UiState(
            scoreDate = scoreDate,
            trendPoints = stalePoints,
        )

        var fetchCount = 0
        var latestReadiness = 82
        val repo = VaultHealthRepository { _, through ->
            fetchCount += 1
            mapOf(through to VaultTrendDay(readiness = latestReadiness))
        }

        // Even though uiState.trendPoints is already non-empty, reloadTrends must refetch.
        val firstOk = reloadTrends(repo, uiState.scoreDate) { transform ->
            uiState = transform(uiState)
        }
        assertTrue(firstOk)
        assertEquals(1, fetchCount)
        assertFalse(uiState.trendLoading)
        assertNull(uiState.trendError)
        assertEquals(90, uiState.trendPoints.size)
        assertEquals(82, uiState.trendPoints.last().day?.readiness)

        // Subsequent refresh (e.g., foreground resume or vault update) reloads fresh readings.
        latestReadiness = 91
        val secondOk = reloadTrends(repo, uiState.scoreDate) { transform ->
            uiState = transform(uiState)
        }
        assertTrue(secondOk)
        assertEquals(2, fetchCount)
        assertEquals(91, uiState.trendPoints.last().day?.readiness)
    }

    @Test
    fun reloadTrendsReloadsWhenScoreDateAdvancesOrRepositorySwaps() = runTest {
        val day1 = LocalDate.of(2026, 6, 15)
        val day2 = LocalDate.of(2026, 6, 16)
        var uiState = HealthV5UiState(scoreDate = day1)

        val queriedThrough = mutableListOf<LocalDate>()
        val repoA = VaultHealthRepository { _, through ->
            queriedThrough += through
            mapOf(through to VaultTrendDay(readiness = 70, sleepMinutes = 430))
        }
        val repoB = VaultHealthRepository { _, through ->
            queriedThrough += through
            mapOf(through to VaultTrendDay(readiness = 84, sleepMinutes = 480))
        }

        assertTrue(reloadTrends(repoA, uiState.scoreDate) { uiState = it(uiState) })
        assertEquals(day1, uiState.trendPoints.last().date)
        assertEquals(70, uiState.trendPoints.last().day?.readiness)

        // Advance scoreDate across midnight -> must reload for day2.
        uiState = uiState.copy(scoreDate = day2)
        assertTrue(reloadTrends(repoA, uiState.scoreDate) { uiState = it(uiState) })
        assertEquals(day2, uiState.trendPoints.last().date)
        assertEquals(70, uiState.trendPoints.last().day?.readiness)

        // Swap repository -> must reload from new repository instead of keeping cached trends.
        assertTrue(reloadTrends(repoB, uiState.scoreDate) { uiState = it(uiState) })
        assertEquals(day2, uiState.trendPoints.last().date)
        assertEquals(84, uiState.trendPoints.last().day?.readiness)
        assertEquals(listOf(day1, day2, day2), queriedThrough)
    }

    @Test
    fun reloadTrendsPreservesCachedPointsOnFailureAndClearsErrorOnRetry() = runTest {
        val scoreDate = LocalDate.of(2026, 6, 15)
        var uiState = HealthV5UiState(scoreDate = scoreDate)
        var shouldFail = false
        var readiness = 76
        val repo = VaultHealthRepository { _, through ->
            if (shouldFail) error("Vault offline")
            mapOf(through to VaultTrendDay(readiness = readiness))
        }

        assertTrue(reloadTrends(repo, scoreDate) { uiState = it(uiState) })
        assertEquals(76, uiState.trendPoints.last().day?.readiness)
        assertNull(uiState.trendError)

        shouldFail = true
        assertFalse(reloadTrends(repo, scoreDate) { uiState = it(uiState) })
        assertFalse(uiState.trendLoading)
        assertEquals("Vault offline", uiState.trendError)
        assertEquals(76, uiState.trendPoints.last().day?.readiness)

        shouldFail = false
        readiness = 88
        assertTrue(reloadTrends(repo, scoreDate) { uiState = it(uiState) })
        assertFalse(uiState.trendLoading)
        assertNull(uiState.trendError)
        assertEquals(88, uiState.trendPoints.last().day?.readiness)
    }

    @Test
    fun reloadTrendsDiscardsStaleResponseWhenScoreDateAdvancesMidFlightAndRethrowsCancellation() = runTest {
        val day1 = LocalDate.of(2026, 6, 15)
        val day2 = LocalDate.of(2026, 6, 16)
        var uiState = HealthV5UiState(
            scoreDate = day1,
            trendPoints = listOf(TrendPoint(day2, VaultTrendDay(readiness = 90))),
        )
        val staleRepo = VaultHealthRepository { _, through ->
            // Simulate scoreDate advancing to day2 while day1 request is in flight.
            uiState = uiState.copy(scoreDate = day2)
            mapOf(through to VaultTrendDay(readiness = 50))
        }

        assertTrue(reloadTrends(staleRepo, day1) { uiState = it(uiState) })
        assertEquals(day2, uiState.scoreDate)
        assertEquals(90, uiState.trendPoints.last().day?.readiness)

        val cancellingRepo = VaultHealthRepository { _, _ ->
            throw CancellationException("effect restarted")
        }
        var caughtCancellation = false
        try {
            reloadTrends(cancellingRepo, day2) { uiState = it(uiState) }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
        assertNull(uiState.trendError)
    }

    // -------------------------------------------------------------------------
    // 3c: Live clock dayPhase transitions & morning notification does not force morning
    // -------------------------------------------------------------------------

    @Test
    fun defaultDayPhaseAndBoundaryDelayFollow1800AndMidnight() {
        val zone = ZoneOffset.UTC
        fun clockAt(iso: String): Clock = Clock.fixed(Instant.parse(iso), zone)

        assertEquals(DayPhase.Morning, defaultDayPhase(clockAt("2026-06-15T00:00:00Z")))
        assertEquals(DayPhase.Morning, defaultDayPhase(clockAt("2026-06-15T08:15:00Z")))
        assertEquals(DayPhase.Morning, defaultDayPhase(clockAt("2026-06-15T17:59:59Z")))
        assertEquals(DayPhase.Evening, defaultDayPhase(clockAt("2026-06-15T18:00:00Z")))
        assertEquals(DayPhase.Evening, defaultDayPhase(clockAt("2026-06-15T23:59:59Z")))
        assertEquals(DayPhase.Morning, defaultDayPhase(clockAt("2026-06-16T00:00:00Z")))

        assertEquals(30_000L, millisUntilNextDayPhaseBoundary(clockAt("2026-06-15T17:59:30Z")))
        assertEquals(6L * 3600L * 1000L, millisUntilNextDayPhaseBoundary(clockAt("2026-06-15T18:00:00Z")))
        assertEquals(15_000L, millisUntilNextDayPhaseBoundary(clockAt("2026-06-15T23:59:45Z")))

        // Spring-forward DST day in America/Chicago (2026-03-08 skips 02:00->03:00): 01:00 -> 18:00 is 16 hours.
        val chicago = ZoneId.of("America/Chicago")
        val dstSpringMorning = Clock.fixed(
            LocalDate.of(2026, 3, 8).atTime(1, 0).atZone(chicago).toInstant(),
            chicago,
        )
        assertEquals(16L * 3600L * 1000L, millisUntilNextDayPhaseBoundary(dstSpringMorning))
    }

    @Test
    fun liveClockLoopTransitionsMorningToEveningAt1800AndEveningToMorningAtMidnight() = runTest {
        val start = Instant.parse("2026-06-15T17:59:00Z")
        val liveClock = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = start.plusMillis(testScheduler.currentTime)
        }

        var uiState = HealthV5UiState(
            scoreDate = LocalDate.of(2026, 6, 15),
            dayPhase = defaultDayPhase(liveClock),
        )
        val job = backgroundScope.launch {
            runLiveClockSyncLoop(liveClock) { transform ->
                uiState = transform(uiState)
            }
        }

        runCurrent()
        assertEquals(DayPhase.Morning, uiState.dayPhase)
        assertEquals(LocalDate.of(2026, 6, 15), uiState.scoreDate)

        // 17:59:59 -> still Morning.
        advanceTimeBy(59_000L)
        runCurrent()
        assertEquals(DayPhase.Morning, uiState.dayPhase)

        // Cross 18:00:00 -> Evening.
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(DayPhase.Evening, uiState.dayPhase)
        assertEquals(LocalDate.of(2026, 6, 15), uiState.scoreDate)

        // 23:59:59 -> still Evening.
        advanceTimeBy(6L * 3600L * 1000L - 1_000L)
        runCurrent()
        assertEquals(DayPhase.Evening, uiState.dayPhase)
        assertEquals(LocalDate.of(2026, 6, 15), uiState.scoreDate)

        // Cross 00:00:00 midnight -> Morning on the new day.
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(DayPhase.Morning, uiState.dayPhase)
        assertEquals(LocalDate.of(2026, 6, 16), uiState.scoreDate)

        job.cancel()
    }

    @Test
    fun morningNotificationDoesNotForceMorningInEveningAndKeepsClockDrivenPhase() {
        // Case (a): Opened from morning notification at 08:00 -> Morning, then clock passes 18:00 -> Evening.
        val clockA = MutableClock(Instant.parse("2026-06-15T08:00:00Z"))
        var stateA = HealthV5UiState(
            scoreDate = LocalDate.of(2026, 6, 15),
            dayPhase = defaultDayPhase(clockA),
            showPostWorkoutSummary = true,
            showBedtimeSheet = true,
            activeWhyTopic = WhyTopic.Readiness,
            workoutExpanded = true,
        )
        stateA = applyOpenTodayMorning(stateA, clockA)
        assertEquals(DayPhase.Morning, stateA.dayPhase)
        assertFalse(stateA.showPostWorkoutSummary)
        assertFalse(stateA.showBedtimeSheet)
        assertNull(stateA.activeWhyTopic)
        assertFalse(stateA.workoutExpanded)

        clockA.currentInstant = Instant.parse("2026-06-15T18:05:00Z")
        stateA = syncLiveClockState(stateA, clockA)
        assertEquals(DayPhase.Evening, stateA.dayPhase)

        // Case (b): Opened from a stale morning notification in the evening (19:30) -> MUST stay Evening.
        val clockB = MutableClock(Instant.parse("2026-06-15T19:30:00Z"))
        var stateB = HealthV5UiState(
            scoreDate = LocalDate.of(2026, 6, 15),
            dayPhase = DayPhase.Evening,
            showPostWorkoutSummary = true,
            showBedtimeSheet = true,
            activeWhyTopic = WhyTopic.Sleep,
            workoutExpanded = true,
        )
        stateB = applyOpenTodayMorning(stateB, clockB)
        assertEquals(DayPhase.Evening, stateB.dayPhase)
        assertFalse(stateB.showPostWorkoutSummary)
        assertFalse(stateB.showBedtimeSheet)
        assertNull(stateB.activeWhyTopic)
        assertFalse(stateB.workoutExpanded)

        // Even if PostWorkoutSummary had temporarily set DayPhase.PostWorkout in the evening,
        // morning notification returns to live clock phase (Evening), never Morning.
        var stateC = HealthV5UiState(
            scoreDate = LocalDate.of(2026, 6, 15),
            dayPhase = DayPhase.PostWorkout,
            showPostWorkoutSummary = true,
        )
        stateC = applyOpenTodayMorning(stateC, clockB)
        assertEquals(DayPhase.Evening, stateC.dayPhase)
        assertFalse(stateC.showPostWorkoutSummary)
    }
}
