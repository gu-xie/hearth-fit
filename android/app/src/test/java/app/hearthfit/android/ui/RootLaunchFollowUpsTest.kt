package app.hearthfit.android.ui

import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.FirstWeekState
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthSession
import app.hearthfit.android.ui.health.HealthV5Copy
import app.hearthfit.android.ui.health.HealthV5FeedMeta
import app.hearthfit.android.ui.health.HealthV5SleepStagesMeta
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.Night
import app.hearthfit.android.ui.health.ResolvedReading
import app.hearthfit.android.ui.health.SecondWorkoutInfo
import app.hearthfit.android.ui.health.SleepRecord
import app.hearthfit.android.ui.health.TomorrowPreview
import app.hearthfit.android.ui.health.TrendPoint
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.health.VaultReadinessComponents
import app.hearthfit.android.ui.health.VaultTrendDay
import app.hearthfit.android.ui.health.WhyTopic
import app.hearthfit.core.Gym
import app.hearthfit.core.LocalLog
import app.hearthfit.core.Split
import app.hearthfit.core.WorkoutStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
        assertEquals("Couldn’t load saved trends.", uiState.trendError)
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

    // -------------------------------------------------------------------------
    // 3d: Midnight rollover clears stale previous-day data and reloads stored day
    // -------------------------------------------------------------------------

    private fun sampleHealthDay(
        readiness: Int,
        sleepMinutes: Int,
        hrvMs: Int,
        restingBpm: Int,
        steps: Int,
        key: HrvKey = HrvKey("watch", HrvMethod.SDNN),
        goalMinutes: Int = 480,
    ): HealthDay = HealthDay(
        sleep = listOf(SleepRecord("s-1", "Watch", -60, -60 + sleepMinutes.toLong(), sleepMinutes, stages = 4, watch = true)),
        hrvMs = mapOf(key to hrvMs),
        restingBpm = restingBpm,
        components = VaultReadinessComponents(
            hrvScores = mapOf(key to readiness),
            restingScore = readiness,
            sleepScore = readiness,
            readiness = readiness,
            goalMinutes = goalMinutes,
        ),
        readinessKey = key,
        steps = steps,
        history = List(10) {
            Night(sleepMinutes = 450, hrvMs = mapOf(key to 60), restingBpm = 53)
        },
    )

    @Test
    fun syncLiveClockStateClearsPreviousDaySnapshotAtMidnightWhilePreservingSameDayEveningTransition() {
        val day1 = LocalDate.of(2026, 6, 15)
        val day2 = LocalDate.of(2026, 6, 16)
        val key = HrvKey("watch", HrvMethod.SDNN)
        val day1Health = sampleHealthDay(readiness = 82, sleepMinutes = 462, hrvMs = 64, restingBpm = 51, steps = 9200, key = key)
        val day1Meta = HealthV5FeedMeta(
            date = day1,
            sleepStages = HealthV5SleepStagesMeta(90, 240, 100, 20, efficiencyPercent = 92, inBedMinutes = 480),
        )

        val initial = HealthV5UiState(
            core = HealthViewState(
                day = day1Health,
                goalMinutes = 450,
                suggestionDismissed = true,
                lighterPreview = true,
            ),
            scoreDate = day1,
            dayPhase = DayPhase.Morning,
            firstWeek = FirstWeekState(dayNumber = 7, recordedNights = 7, nightSevenJustArrived = true),
            wakeTimeLabel = "7:02 AM",
            wakeMinuteOfDay = 422,
            bedtimeTimeLabel = "11:02 pm",
            workoutExpanded = true,
            secondWorkout = SecondWorkoutInfo("5:30 PM", "Tempo Run", 30, 5.2),
            missedWorkoutMovedToTomorrow = true,
            tomorrowPreview = TomorrowPreview("Tuesday", "Pull A", 45, 9),
            showPostWorkoutSummary = true,
            postWorkoutUndoMergeDone = true,
            feedMeta = day1Meta,
            trendPoints = listOf(
                TrendPoint(
                    date = day1,
                    day = VaultTrendDay(
                        readiness = 82,
                        sleepMinutes = 462,
                        hrv = mapOf(key to 64),
                        restingBpm = 51,
                    ),
                ),
            ),
        )

        // Same-day transition at 18:00 preserves Day 1 health snapshot
        val eveningClock = Clock.fixed(Instant.parse("2026-06-15T18:05:00Z"), ZoneOffset.UTC)
        val sameDayEvening = syncLiveClockState(initial.copy(showPostWorkoutSummary = false), eveningClock)
        assertEquals(day1, sameDayEvening.scoreDate)
        assertEquals(DayPhase.Evening, sameDayEvening.dayPhase)
        assertEquals(day1Health, sameDayEvening.core.day)
        assertEquals(day1Meta, sameDayEvening.feedMeta)
        assertEquals("7:02 AM", sameDayEvening.wakeTimeLabel)

        // Midnight rollover to Day 2 MUST clear yesterday's snapshot so it is NEVER labeled "Today" / "Last night"
        val midnightClock = Clock.fixed(Instant.parse("2026-06-16T00:00:00Z"), ZoneOffset.UTC)
        val afterMidnight = syncLiveClockState(initial, midnightClock)
        assertEquals(day2, afterMidnight.scoreDate)
        assertEquals(DayPhase.Morning, afterMidnight.dayPhase)
        assertNull(afterMidnight.core.day)
        assertNull(afterMidnight.readinessScore)
        assertNull(afterMidnight.feedMeta)
        assertNull(afterMidnight.firstWeek)
        assertNull(afterMidnight.wakeTimeLabel)
        assertNull(afterMidnight.wakeMinuteOfDay)
        assertNull(afterMidnight.bedtimeTimeLabel)
        assertNull(afterMidnight.secondWorkout)
        assertNull(afterMidnight.tomorrowPreview)
        assertFalse(afterMidnight.workoutExpanded)
        assertFalse(afterMidnight.missedWorkoutMovedToTomorrow)
        assertFalse(afterMidnight.showPostWorkoutSummary)
        assertFalse(afterMidnight.postWorkoutUndoMergeDone)
        assertFalse(afterMidnight.core.suggestionDismissed)
        assertFalse(afterMidnight.core.lighterPreview)
        // Persisted sleep goal survives midnight
        assertEquals(450, afterMidnight.core.goalMinutes)

        // Day 1 readings remain accessible ONLY as dated "Yesterday" fallback (criterion 35)
        val fallbackReadiness = afterMidnight.latestReadinessReading()
        assertEquals(ResolvedReading(82, day1, isFallback = true), fallbackReadiness)
        assertEquals("Yesterday", HealthV5Copy.readinessDateLabel(fallbackReadiness!!.date, day2))
        val fallbackSleep = afterMidnight.latestSleepReading()
        assertEquals(ResolvedReading(462, day1, isFallback = true), fallbackSleep)
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(fallbackSleep!!.date, day2))
    }

    @Test
    fun midnightLoopReloadsStoredCurrentDayHealthDataAndNeverMislabelsPriorDayAsCurrent() = runTest {
        val dir = Files.createTempDirectory("hf-midnight-reload").toFile()
        try {
            val day1 = LocalDate.of(2026, 6, 15)
            val day2 = LocalDate.of(2026, 6, 16)
            val day3 = LocalDate.of(2026, 6, 17)
            val key = HrvKey("watch", HrvMethod.SDNN)

            val day1Health = sampleHealthDay(readiness = 85, sleepMinutes = 465, hrvMs = 66, restingBpm = 50, steps = 9500, key = key, goalMinutes = 450)
            val day3Health = sampleHealthDay(readiness = 73, sleepMinutes = 420, hrvMs = 58, restingBpm = 54, steps = 1200, key = key, goalMinutes = 450)

            val session = HealthSession(
                file = File(dir, "decisions.json"),
                ioDispatcher = StandardTestDispatcher(testScheduler),
            )
            // Persist user's 450m sleep goal AND place Day 1 transient day into HealthSession's in-memory cache
            session.update { it.setGoal(450).copy(day = day1Health) }

            val storedDays = mapOf<LocalDate, StoredHealthDaySnapshot?>(
                day1 to StoredHealthDaySnapshot(date = day1, day = day1Health, wakeTimeLabel = "6:55 AM", wakeMinuteOfDay = 415),
                day2 to null, // Day 2 has no stored readings yet after midnight
                day3 to StoredHealthDaySnapshot(
                    date = day3,
                    day = day3Health,
                    feedMeta = HealthV5FeedMeta(date = day3),
                    wakeTimeLabel = "7:15 AM",
                    wakeMinuteOfDay = 435,
                ),
            )
            val loadedDates = mutableListOf<LocalDate>()

            val start = Instant.parse("2026-06-15T23:59:30Z")
            val liveClock = object : Clock() {
                override fun getZone(): ZoneId = ZoneOffset.UTC
                override fun withZone(zone: ZoneId): Clock = this
                override fun instant(): Instant = start.plusMillis(testScheduler.currentTime)
            }

            var uiState = HealthV5UiState(
                core = session.state(),
                scoreDate = day1,
                dayPhase = defaultDayPhase(liveClock),
                wakeTimeLabel = "6:55 AM",
                wakeMinuteOfDay = 415,
                trendPoints = listOf(
                    TrendPoint(day1, VaultTrendDay(readiness = 85, sleepMinutes = 465, hrv = mapOf(key to 66), restingBpm = 50)),
                ),
            )
            assertEquals(85, uiState.readinessScore)
            assertEquals("Today", HealthV5Copy.readinessDateLabel(uiState.latestReadinessReading()!!.date, day1))

            val job = backgroundScope.launch {
                runLiveClockSyncLoop(
                    clock = liveClock,
                    onDateChanged = { newDate ->
                        loadedDates += newDate
                        reloadStoredHealthDay(
                            scoreDate = newDate,
                            healthSession = session,
                            loadStoredDay = { date -> storedDays[date] },
                            reloadSessionFromDisk = true,
                        ) { transform ->
                            uiState = transform(uiState)
                        }
                    },
                ) { transform ->
                    uiState = transform(uiState)
                }
            }

            runCurrent()
            assertTrue(loadedDates.isEmpty())
            assertEquals(day1, uiState.scoreDate)
            assertEquals(85, uiState.readinessScore)

            // Cross midnight into Day 2 (no stored health snapshot for Day 2)
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(listOf(day2), loadedDates)
            assertEquals(day2, uiState.scoreDate)
            assertEquals(DayPhase.Morning, uiState.dayPhase)
            assertNull("Prior day's HealthDay must be cleared on Day 2", uiState.core.day)
            assertNull("HealthSession cached prior-day snapshot must be cleared too", session.state().day)
            assertEquals(450, uiState.core.goalMinutes)
            assertNull(uiState.wakeTimeLabel)
            // Yesterday's score is NEVER labeled as Today; falls back to dated Yesterday reading
            val day2Fallback = uiState.latestReadinessReading()
            assertEquals(ResolvedReading(85, day1, isFallback = true), day2Fallback)
            assertEquals("Yesterday", HealthV5Copy.readinessDateLabel(day2Fallback!!.date, day2))

            // Cross another 24 hours into Day 3 (which DOES have stored health data)
            advanceTimeBy(24L * 3600L * 1000L)
            runCurrent()
            assertEquals(listOf(day2, day3), loadedDates)
            assertEquals(day3, uiState.scoreDate)
            assertEquals(DayPhase.Morning, uiState.dayPhase)
            assertEquals(day3Health, uiState.core.day)
            assertEquals(day3Health, session.state().day)
            assertEquals(73, uiState.readinessScore)
            assertEquals("7:15 AM", uiState.wakeTimeLabel)
            assertEquals(day3, uiState.feedMeta?.date)
            assertEquals(ResolvedReading(73, day3, isFallback = false), uiState.latestReadinessReading())
            assertEquals("Today", HealthV5Copy.readinessDateLabel(uiState.latestReadinessReading()!!.date, day3))

            job.cancel()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reloadStoredHealthDayRejectsMismatchedPriorDaySnapshotAndStaleInFlightResponse() = runTest {
        val day1 = LocalDate.of(2026, 6, 15)
        val day2 = LocalDate.of(2026, 6, 16)
        val day3 = LocalDate.of(2026, 6, 17)
        val key = HrvKey("watch", HrvMethod.SDNN)
        val day1Health = sampleHealthDay(readiness = 88, sleepMinutes = 470, hrvMs = 68, restingBpm = 49, steps = 10000, key = key)

        // 1. Store mistakenly returns Day 1 snapshot when asked for Day 2 -> MUST be rejected
        var uiState = HealthV5UiState(scoreDate = day2)
        assertTrue(
            reloadStoredHealthDay(
                scoreDate = day2,
                healthSession = null,
                loadStoredDay = { StoredHealthDaySnapshot(date = day1, day = day1Health, wakeTimeLabel = "7:00 AM") },
            ) { uiState = it(uiState) },
        )
        assertNull("Mismatched prior-day snapshot must never populate current day", uiState.core.day)
        assertNull(uiState.wakeTimeLabel)

        // 2. scoreDate advances mid-flight -> stale Day 2 result is discarded
        var midFlightState = HealthV5UiState(scoreDate = day2)
        assertTrue(
            reloadStoredHealthDay(
                scoreDate = day2,
                healthSession = null,
                loadStoredDay = {
                    midFlightState = midFlightState.copy(scoreDate = day3)
                    StoredHealthDaySnapshot(date = day2, day = day1Health, wakeTimeLabel = "6:45 AM")
                },
            ) { midFlightState = it(midFlightState) },
        )
        assertEquals(day3, midFlightState.scoreDate)
        assertNull(midFlightState.core.day)
        assertNull(midFlightState.wakeTimeLabel)

        // 3. CancellationException propagates cleanly
        var caughtCancellation = false
        try {
            reloadStoredHealthDay(
                scoreDate = day3,
                healthSession = null,
                loadStoredDay = { throw CancellationException("cancelled") },
            ) { midFlightState = it(midFlightState) }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
    }
}
