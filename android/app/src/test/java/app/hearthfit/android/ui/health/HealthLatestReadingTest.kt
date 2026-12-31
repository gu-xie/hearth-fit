package app.hearthfit.android.ui.health

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthLatestReadingTest {
    private val refDate: LocalDate = LocalDate.of(2026, 5, 7) // Thursday
    private val sdnnKey = HrvKey("watch", HrvMethod.SDNN)
    private val rmssdKey = HrvKey("band", HrvMethod.RMSSD)

    private fun completedBaselineHistory(
        nights: Int = 10,
        hrvSdnn: Int = 62,
        hrvRmssd: Int? = 58,
        sleepMin: Int = 450,
        rhr: Int = 54,
    ): List<Night> = List(nights) {
        val hrv = buildMap {
            put(sdnnKey, hrvSdnn)
            if (hrvRmssd != null) put(rmssdKey, hrvRmssd)
        }
        Night(sleepMinutes = sleepMin, hrvMs = hrv, restingBpm = rhr)
    }

    @Test
    fun readingDateLabelFormatsRelativeAndCalendarDates() {
        // Readiness uses "Today" for today's reading; Sleep/HRV/RHR use "Last night"
        assertEquals("Today", HealthV5Copy.readinessDateLabel(refDate, refDate))
        assertEquals("Today", HealthV5Copy.readingDateLabel(refDate, refDate, isReadiness = true))
        assertEquals("Last night", HealthV5Copy.readingDateLabel(refDate, refDate))

        // Older dates format identically for Readiness and overnight signals
        assertEquals("Yesterday", HealthV5Copy.readinessDateLabel(refDate.minusDays(1), refDate))
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(refDate.minusDays(1), refDate))

        // 2..6 days ago -> "EEE, MMM d"
        assertEquals("Mon, May 4", HealthV5Copy.readinessDateLabel(LocalDate.of(2026, 5, 4), refDate))
        assertEquals("Mon, May 4", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 4), refDate))
        assertEquals("Tue, May 5", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 5), refDate))
        assertEquals("Fri, May 1", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 1), refDate))

        // 7+ days ago same year -> "MMM d"
        assertEquals("Apr 30", HealthV5Copy.readinessDateLabel(LocalDate.of(2026, 4, 30), refDate))
        assertEquals("Apr 30", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 4, 30), refDate))
        assertEquals("Apr 14", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 4, 14), refDate))

        // Prior year -> "MMM d, yyyy"
        assertEquals("Dec 28, 2025", HealthV5Copy.readinessDateLabel(LocalDate.of(2025, 12, 28), refDate))
        assertEquals("Dec 28, 2025", HealthV5Copy.readingDateLabel(LocalDate.of(2025, 12, 28), refDate))

        // Future date guard (< 0 days ago)
        assertEquals("May 10", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 10), refDate))
        assertEquals("Jan 2, 2027", HealthV5Copy.readingDateLabel(LocalDate.of(2027, 1, 2), refDate))

        assertEquals(
            "Latest completed reading · Yesterday",
            HealthV5Copy.latestCompletedReadingNote("Yesterday"),
        )
    }

    @Test
    fun resolversReturnTodayForReadinessAndLastNightForSleepHrvRhrWhenCompletedToday() {
        val day = HealthDay(
            sleep = listOf(SleepRecord("s-1", "Watch", -60, 410, 462, stages = 4, watch = true)),
            hrvMs = mapOf(sdnnKey to 68, rmssdKey to 71),
            restingBpm = 51,
            components = VaultReadinessComponents(
                hrvScores = mapOf(sdnnKey to 80),
                restingScore = 82,
                sleepScore = 78,
                readiness = 80,
                goalMinutes = DEFAULT_SLEEP_GOAL,
            ),
            readinessKey = sdnnKey,
            history = completedBaselineHistory(),
        )
        val state = HealthV5UiState(
            core = HealthViewState(day = day),
            scoreDate = refDate,
            vaultConnected = true,
            trendPoints = listOf(
                TrendPoint(
                    date = refDate.minusDays(1),
                    day = VaultTrendDay(
                        readiness = 72,
                        sleepMinutes = 420,
                        hrv = mapOf(sdnnKey to 60),
                        restingBpm = 55,
                    ),
                ),
            ),
        )

        val readiness = state.latestReadinessReading()
        assertEquals(ResolvedReading(80, refDate, isFallback = false), readiness)
        assertEquals("Today", HealthV5Copy.readinessDateLabel(readiness!!.date, refDate))
        assertEquals(
            "Today · Personal baseline & sleep goal",
            v5DetailSubtitle(isTrends = false, page = HealthPage.Readiness, workout = null, state = state),
        )
        assertTrue(state.whyBreakdown(WhyTopic.Readiness).subtitle.startsWith("Today"))
        assertFalse(state.whyBreakdown(WhyTopic.Readiness).subtitle.contains("Last night"))

        val sleep = state.latestSleepReading()
        assertEquals(ResolvedReading(462, refDate, isFallback = false), sleep)
        assertEquals("Last night", HealthV5Copy.readingDateLabel(sleep!!.date, refDate))
        assertEquals(
            "Last night · Overnight stages & sleep sessions",
            v5DetailSubtitle(isTrends = false, page = HealthPage.Sleep, workout = null, state = state),
        )
        assertTrue(state.whyBreakdown(WhyTopic.Sleep).subtitle.startsWith("Last night"))

        val hrv = state.latestHrvReading()
        assertEquals(ResolvedReading(68, refDate, isFallback = false), hrv)
        assertEquals("Last night", HealthV5Copy.readingDateLabel(hrv!!.date, refDate))
        assertTrue(state.whyBreakdown(WhyTopic.Hrv).subtitle.startsWith("Last night"))

        val rhr = state.latestRhrReading()
        assertEquals(ResolvedReading(51, refDate, isFallback = false), rhr)
        assertEquals("Last night", HealthV5Copy.readingDateLabel(rhr!!.date, refDate))
        assertTrue(state.whyBreakdown(WhyTopic.Rhr).subtitle.startsWith("Last night"))
        assertEquals(
            "Last night · SDNN & RMSSD tracked separately",
            v5DetailSubtitle(isTrends = false, page = HealthPage.Vitals, workout = null, state = state),
        )
    }

    @Test
    fun resolversFallBackToLatestCompletedTrendPointAndIgnoreNullAndFutureEntries() {
        val emptyToday = HealthDay(
            sleep = emptyList(),
            hrvMs = emptyMap(),
            restingBpm = null,
            components = VaultReadinessComponents(),
            readinessKey = sdnnKey,
            history = emptyList(),
        )
        val threeDaysAgo = refDate.minusDays(3) // Mon, May 4
        val yesterday = refDate.minusDays(1)
        val state = HealthV5UiState(
            core = HealthViewState(day = emptyToday),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = refDate.minusDays(5),
                    day = VaultTrendDay(
                        readiness = 61,
                        sleepMinutes = 390,
                        hrv = mapOf(sdnnKey to 54),
                        restingBpm = 57,
                    ),
                ),
                TrendPoint(
                    date = threeDaysAgo,
                    day = VaultTrendDay(
                        readiness = 74,
                        sleepMinutes = 455,
                        hrv = mapOf(sdnnKey to 64),
                        restingBpm = 52,
                    ),
                ),
                // Empty yesterday slot should be skipped in favor of 3 days ago
                TrendPoint(date = yesterday, day = null),
                // Today is partial/empty
                TrendPoint(date = refDate, day = VaultTrendDay()),
                // Future date must be ignored
                TrendPoint(
                    date = refDate.plusDays(1),
                    day = VaultTrendDay(
                        readiness = 99,
                        sleepMinutes = 540,
                        hrv = mapOf(sdnnKey to 99),
                        restingBpm = 44,
                    ),
                ),
            ),
        )

        val readiness = state.latestReadinessReading()
        assertEquals(ResolvedReading(74, threeDaysAgo, isFallback = true), readiness)
        assertEquals("Mon, May 4", HealthV5Copy.readingDateLabel(readiness!!.date, refDate))

        val sleep = state.latestSleepReading()
        assertEquals(ResolvedReading(455, threeDaysAgo, isFallback = true), sleep)
        assertEquals("Mon, May 4", HealthV5Copy.readingDateLabel(sleep!!.date, refDate))

        val hrv = state.latestHrvReading()
        assertEquals(ResolvedReading(64, threeDaysAgo, isFallback = true), hrv)
        assertEquals("Mon, May 4", HealthV5Copy.readingDateLabel(hrv!!.date, refDate))

        val rhr = state.latestRhrReading()
        assertEquals(ResolvedReading(52, threeDaysAgo, isFallback = true), rhr)
        assertEquals("Mon, May 4", HealthV5Copy.readingDateLabel(rhr!!.date, refDate))

        assertNotNull(state.trendDayFor(threeDaysAgo))
        assertNull(state.trendDayFor(yesterday))
    }

    @Test
    fun resolversFallBackToHistoryWhenTrendPointsEmptyAndMapPriorCalendarDates() {
        // history is oldest-first, one slot per prior calendar day:
        // index 0 -> refDate - 3 (Mon, May 4)
        // index 1 -> refDate - 2 (Tue, May 5)
        // index 2 -> refDate - 1 (Yesterday)
        val day = HealthDay(
            sleep = emptyList(),
            hrvMs = emptyMap(),
            restingBpm = null,
            readinessKey = sdnnKey,
            history = listOf(
                Night(sleepMinutes = 438, hrvMs = mapOf(sdnnKey to 63), restingBpm = 53),
                Night(sleepMinutes = null, hrvMs = emptyMap(), restingBpm = 54),
                Night(sleepMinutes = null, hrvMs = emptyMap(), restingBpm = null),
            ),
        )
        val state = HealthV5UiState(
            core = HealthViewState(day = day),
            scoreDate = refDate,
            trendPoints = emptyList(),
        )

        // Readiness cannot be fabricated from raw Night history alone
        assertNull(state.latestReadinessReading())

        // Sleep and HRV come from index 0 (refDate - 3 days)
        assertEquals(
            ResolvedReading(438, refDate.minusDays(3), isFallback = true),
            state.latestSleepReading(),
        )
        assertEquals(
            ResolvedReading(63, refDate.minusDays(3), isFallback = true),
            state.latestHrvReading(),
        )
        // RHR comes from index 1 (refDate - 2 days)
        assertEquals(
            ResolvedReading(54, refDate.minusDays(2), isFallback = true),
            state.latestRhrReading(),
        )

        // When latest night in history has data, date maps to Yesterday (refDate - 1)
        val yesterdayDay = day.copy(
            history = listOf(
                Night(sleepMinutes = 470, hrvMs = mapOf(sdnnKey to 66), restingBpm = 50),
            ),
        )
        val yesterdayState = HealthV5UiState(core = HealthViewState(day = yesterdayDay), scoreDate = refDate)
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(yesterdayState.latestSleepReading()!!.date, refDate))
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(yesterdayState.latestHrvReading()!!.date, refDate))
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(yesterdayState.latestRhrReading()!!.date, refDate))
    }

    @Test
    fun zeroCompletedReadingsReturnsNullAcrossAllFourResolversWithNoFakeNumbers() {
        val emptyState = HealthV5UiState(
            core = HealthViewState(day = null),
            scoreDate = refDate,
            trendPoints = emptyList(),
            firstWeek = FirstWeekState(dayNumber = 1, recordedNights = 0),
        )

        assertNull(emptyState.latestReadinessReading())
        assertNull(emptyState.latestSleepReading())
        assertNull(emptyState.latestHrvReading())
        assertNull(emptyState.latestRhrReading())
        assertFalse(emptyState.canExplain(WhyTopic.Readiness))
        assertFalse(emptyState.canExplain(WhyTopic.Sleep))
        assertFalse(emptyState.canExplain(WhyTopic.Hrv))
        assertFalse(emptyState.canExplain(WhyTopic.Rhr))
    }

    @Test
    fun missingPermissionGatesReadinessSleepAndHrvWhileAllowingLatestRhr() {
        val yesterday = refDate.minusDays(1)
        val day = HealthDay(
            sleep = emptyList(),
            hrvMs = emptyMap(),
            restingBpm = null,
            readinessKey = sdnnKey,
            history = emptyList(),
        )
        val state = HealthV5UiState(
            core = HealthViewState(day = day, missingPermission = true),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = yesterday,
                    day = VaultTrendDay(
                        readiness = 78,
                        sleepMinutes = 460,
                        hrv = mapOf(sdnnKey to 65),
                        restingBpm = 52,
                    ),
                ),
            ),
        )

        assertNull(state.latestReadinessReading())
        assertNull(state.latestSleepReading())
        assertNull(state.latestHrvReading())
        assertEquals(ResolvedReading(52, yesterday, isFallback = true), state.latestRhrReading())
        assertFalse(state.canExplain(WhyTopic.Readiness))
        assertFalse(state.canExplain(WhyTopic.Sleep))
        assertFalse(state.canExplain(WhyTopic.Hrv))
        assertTrue(state.canExplain(WhyTopic.Rhr))
    }

    @Test
    fun strictSdnnVsRmssdSeparationNeverCrossMixesAndPicksHistoricalKeyWhenTodayEmpty() {
        val twoDaysAgo = refDate.minusDays(2)
        val emptyToday = HealthDay(
            hrvMs = emptyMap(),
            readinessKey = null,
            history = emptyList(),
        )
        val sdnnOnlyState = HealthV5UiState(
            core = HealthViewState(day = emptyToday),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = twoDaysAgo,
                    day = VaultTrendDay(hrv = mapOf(sdnnKey to 61)),
                ),
            ),
        )

        // Today has no HRV keys -> effectiveHrvKey resolves to historical SDNN key
        assertEquals(listOf(sdnnKey), sdnnOnlyState.availableHrvKeys())
        assertEquals(sdnnKey, sdnnOnlyState.effectiveHrvKey())
        assertEquals(ResolvedReading(61, twoDaysAgo, isFallback = true), sdnnOnlyState.latestHrvReading())

        // Explicitly selecting RMSSD when RMSSD has no readings MUST return null (never SDNN!)
        assertNull(sdnnOnlyState.latestHrvReading(rmssdKey))
        val rmssdSelected = sdnnOnlyState.selectHrvKey(rmssdKey)
        assertEquals(rmssdKey, rmssdSelected.effectiveHrvKey())
        assertNull(rmssdSelected.latestHrvReading())

        // When both methods exist across day/history/trends, availableHrvKeys orders SDNN before RMSSD,
        // and effectiveHrvKey opens on whichever method has the newest reading (today's RMSSD beats yesterday's SDNN)
        val bothState = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    hrvMs = mapOf(rmssdKey to 70),
                    readinessKey = sdnnKey,
                    history = listOf(Night(hrvMs = mapOf(sdnnKey to 59))),
                ),
            ),
            scoreDate = refDate,
        )
        assertEquals(listOf(sdnnKey, rmssdKey), bothState.availableHrvKeys())
        assertEquals(rmssdKey, bothState.effectiveHrvKey())
        assertEquals(ResolvedReading(70, refDate, isFallback = false), bothState.latestHrvReading())
        assertEquals(ResolvedReading(59, refDate.minusDays(1), isFallback = true), bothState.latestHrvReading(sdnnKey))
        assertEquals(ResolvedReading(70, refDate, isFallback = false), bothState.latestHrvReading(rmssdKey))

        // Explicit user pick overrides to SDNN while keeping SDNN and RMSSD series strictly separate
        val sdnnPicked = bothState.selectHrvKey(sdnnKey)
        assertEquals(sdnnKey, sdnnPicked.effectiveHrvKey())
        assertEquals(ResolvedReading(59, refDate.minusDays(1), isFallback = true), sdnnPicked.latestHrvReading())
        assertEquals(ResolvedReading(70, refDate, isFallback = false), sdnnPicked.latestHrvReading(rmssdKey))
    }

    @Test
    fun effectiveHrvKeyOpensOnNewestMethodAcrossFallbackDatesAndTiesToSdnn() {
        val threeDaysAgo = refDate.minusDays(3)
        val yesterday = refDate.minusDays(1)

        // Both historical: yesterday's RMSSD beats 3-day-old SDNN even when readinessKey is SDNN
        val rmssdNewerFallback = HealthV5UiState(
            core = HealthViewState(day = HealthDay(readinessKey = sdnnKey)),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(date = threeDaysAgo, day = VaultTrendDay(hrv = mapOf(sdnnKey to 58))),
                TrendPoint(date = yesterday, day = VaultTrendDay(hrv = mapOf(rmssdKey to 69))),
            ),
        )
        assertEquals(rmssdKey, rmssdNewerFallback.effectiveHrvKey())
        assertEquals(ResolvedReading(69, yesterday, isFallback = true), rmssdNewerFallback.latestHrvReading())
        assertEquals(ResolvedReading(58, threeDaysAgo, isFallback = true), rmssdNewerFallback.latestHrvReading(sdnnKey))

        // Explicit user pick overrides to SDNN
        val userPickedSdnn = rmssdNewerFallback.selectHrvKey(sdnnKey)
        assertEquals(sdnnKey, userPickedSdnn.effectiveHrvKey())
        assertEquals(ResolvedReading(58, threeDaysAgo, isFallback = true), userPickedSdnn.latestHrvReading())

        // Today's SDNN beats yesterday's RMSSD
        val sdnnNewer = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    hrvMs = mapOf(sdnnKey to 64),
                    history = listOf(Night(hrvMs = mapOf(rmssdKey to 72))),
                ),
            ),
            scoreDate = refDate,
        )
        assertEquals(sdnnKey, sdnnNewer.effectiveHrvKey())
        assertEquals(ResolvedReading(64, refDate, isFallback = false), sdnnNewer.latestHrvReading())

        // Tie on same newest date prefers SDNN without mixing
        val tied = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(date = yesterday, day = VaultTrendDay(hrv = mapOf(sdnnKey to 60, rmssdKey to 75))),
            ),
        )
        assertEquals(sdnnKey, tied.effectiveHrvKey())
        assertEquals(ResolvedReading(60, yesterday, isFallback = true), tied.latestHrvReading())
        assertEquals(ResolvedReading(75, yesterday, isFallback = true), tied.latestHrvReading(rmssdKey))
    }

    @Test
    fun newerOfTrendAndDayHistoryWinsAcrossSleepHrvAndRhr() {
        val fourDaysAgo = refDate.minusDays(4)
        val threeDaysAgo = refDate.minusDays(3)
        val yesterday = refDate.minusDays(1)

        // Case 1: Newer day history (yesterday) beats older trend (4 days ago)
        val historyNewerState = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    readinessKey = sdnnKey,
                    history = listOf(
                        Night(sleepMinutes = 400, hrvMs = mapOf(sdnnKey to 55), restingBpm = 56),
                        Night(sleepMinutes = 468, hrvMs = mapOf(sdnnKey to 67, rmssdKey to 73), restingBpm = 50),
                    ),
                ),
            ),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = fourDaysAgo,
                    day = VaultTrendDay(
                        readiness = 71,
                        sleepMinutes = 415,
                        hrv = mapOf(sdnnKey to 52),
                        restingBpm = 58,
                    ),
                ),
            ),
        )
        assertEquals(ResolvedReading(71, fourDaysAgo, isFallback = true), historyNewerState.latestReadinessReading())
        assertEquals(ResolvedReading(468, yesterday, isFallback = true), historyNewerState.latestSleepReading())
        assertEquals(ResolvedReading(67, yesterday, isFallback = true), historyNewerState.latestHrvReading(sdnnKey))
        assertEquals(ResolvedReading(73, yesterday, isFallback = true), historyNewerState.latestHrvReading(rmssdKey))
        assertEquals(ResolvedReading(50, yesterday, isFallback = true), historyNewerState.latestRhrReading())

        // Case 2: Newer trend (yesterday) beats older day history (3 days ago)
        val trendNewerState = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    readinessKey = sdnnKey,
                    history = listOf(
                        Night(sleepMinutes = 410, hrvMs = mapOf(sdnnKey to 54), restingBpm = 57),
                        Night(),
                        Night(),
                    ),
                ),
            ),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = yesterday,
                    day = VaultTrendDay(
                        readiness = 79,
                        sleepMinutes = 472,
                        hrv = mapOf(sdnnKey to 69),
                        restingBpm = 49,
                    ),
                ),
            ),
        )
        assertEquals(ResolvedReading(79, yesterday, isFallback = true), trendNewerState.latestReadinessReading())
        assertEquals(ResolvedReading(472, yesterday, isFallback = true), trendNewerState.latestSleepReading())
        assertEquals(ResolvedReading(69, yesterday, isFallback = true), trendNewerState.latestHrvReading(sdnnKey))
        assertEquals(ResolvedReading(49, yesterday, isFallback = true), trendNewerState.latestRhrReading())

        // Case 3: effectiveHrvKey picks RMSSD from newer day history over SDNN from older trend
        val crossSourceHrv = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    readinessKey = sdnnKey,
                    history = listOf(
                        Night(hrvMs = mapOf(rmssdKey to 74)),
                    ),
                ),
            ),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = threeDaysAgo,
                    day = VaultTrendDay(hrv = mapOf(sdnnKey to 61)),
                ),
            ),
        )
        assertEquals(rmssdKey, crossSourceHrv.effectiveHrvKey())
        assertEquals(ResolvedReading(74, yesterday, isFallback = true), crossSourceHrv.latestHrvReading())
        assertEquals(ResolvedReading(61, threeDaysAgo, isFallback = true), crossSourceHrv.latestHrvReading(sdnnKey))
    }

    @Test
    fun emptyHrvAndRhrDetailReasonsCoverStoredReasonPermissionNotLinkedOfflineBaselineAndNoReadings() {
        // 1. Stored overview reason on per-key HRV meta and RHR meta
        val storedPerKey = HealthV5UiState(
            core = HealthViewState(day = HealthDay(readinessKey = sdnnKey)),
            scoreDate = refDate,
            vaultConnected = true,
            feedMeta = HealthV5FeedMeta(
                date = refDate,
                hrvBaselines = mapOf(
                    sdnnKey to HealthV5HrvBaselineMeta(
                        key = sdnnKey,
                        sourceLabel = "Watch",
                        latestValueMs = null,
                        baselineMedianMs = null,
                        baselineDays = 2,
                        unavailableReason = "Collecting overnight baseline",
                    ),
                ),
                rhrMeta = HealthV5RhrMeta(
                    latestBpm = null,
                    baselineMedianBpm = null,
                    baselineDays = 2,
                    sourceLabel = "Watch",
                    unavailableReason = "Collecting overnight baseline",
                ),
            ),
        )
        assertEquals("Collecting overnight baseline", storedPerKey.emptyHrvReason(sdnnKey))
        assertEquals("Collecting overnight baseline", storedPerKey.emptyRhrReason())
        // Another HRV key without a stored reason does not inherit SDNN's per-key reason
        assertEquals(HealthV5Copy.VITALS_NO_READINGS_YET, storedPerKey.emptyHrvReason(rmssdKey))

        // 1b. Stored overview reason on feedMeta when no HRV series exist yet
        val storedFeedLevel = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            vaultConnected = true,
            feedMeta = HealthV5FeedMeta(
                date = refDate,
                hrvUnavailableReason = "Collecting overnight baseline",
                rhrUnavailableReason = "Collecting overnight baseline",
            ),
        )
        assertEquals("Collecting overnight baseline", storedFeedLevel.emptyHrvReason())
        assertEquals("Collecting overnight baseline", storedFeedLevel.emptyRhrReason())

        // 2. First week baseline collecting (linked, <7 nights, no readings yet)
        val firstWeek = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            vaultConnected = true,
            firstWeek = FirstWeekState(dayNumber = 1, recordedNights = 0),
        )
        assertEquals("Collecting overnight baseline", firstWeek.emptyHrvReason())
        assertEquals("Collecting overnight baseline", firstWeek.emptyRhrReason())

        // 3. Missing Health Connect permission
        val missingPermission = HealthV5UiState(
            core = HealthViewState(day = HealthDay(), missingPermission = true),
            scoreDate = refDate,
            vaultConnected = true,
        )
        assertEquals("Health Connect permission required", missingPermission.emptyHrvReason())
        assertEquals("Health Connect permission required", missingPermission.emptyRhrReason())

        // 4. Not linked
        val notLinked = HealthV5UiState(
            core = HealthViewState(day = null),
            scoreDate = refDate,
            vaultConnected = false,
            trendPoints = emptyList(),
        )
        assertEquals("Not linked to local Vault", notLinked.emptyHrvReason())
        assertEquals("Not linked to local Vault", notLinked.emptyRhrReason())

        // 5. Offline / unreachable vault with no cached readings -> Criterion 35 copy
        val offlineEmpty = HealthV5UiState(
            core = HealthViewState(day = null, offline = true),
            scoreDate = refDate,
            vaultConnected = false,
            trendPoints = emptyList(),
        )
        assertEquals("Can't reach your Mac vault", offlineEmpty.emptyHrvReason())
        assertEquals("Can't reach your Mac vault", offlineEmpty.emptyRhrReason())

        // 5b. Linked vault unreachable via trends fetch error or sync error
        val trendsFetchFailed = HealthV5UiState(
            core = HealthViewState(day = null, offline = false),
            scoreDate = refDate,
            vaultConnected = true,
            trendPoints = emptyList(),
            trendError = "Local Vault is temporarily paused or unavailable (503).",
        )
        assertEquals("Can't reach your Mac vault", trendsFetchFailed.emptyHrvReason())
        assertEquals("Can't reach your Mac vault", trendsFetchFailed.emptyRhrReason())
        assertEquals("Can't reach your Mac vault", trendsFetchFailed.emptyReadinessReason())
        assertEquals("Can't reach your Mac vault", trendsFetchFailed.emptySleepReason())

        val syncFailed = HealthV5UiState(
            core = HealthViewState(day = null, offline = false),
            scoreDate = refDate,
            vaultConnected = true,
            trendPoints = emptyList(),
            syncError = "Connection refused",
        )
        assertEquals("Can't reach your Mac vault", syncFailed.emptyHrvReason())
        assertEquals("Can't reach your Mac vault", syncFailed.emptyRhrReason())

        // 6. Linked with permission granted, no readings yet
        val linkedNoReadings = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            vaultConnected = true,
            trendPoints = emptyList(),
        )
        assertEquals("No readings yet", linkedNoReadings.emptyHrvReason())
        assertEquals("No readings yet", linkedNoReadings.emptyRhrReason())
    }

    @Test
    fun readinessAndSleepEmptyReasonsNameActualCauseNeverGenericNoDataRecorded() {
        // 1. Not linked
        val notLinked = HealthV5UiState(
            core = HealthViewState(day = null),
            scoreDate = refDate,
            vaultConnected = false,
            trendPoints = emptyList(),
        )
        assertEquals("Not linked to local Vault", notLinked.emptyReadinessReason())
        assertEquals("Not linked to local Vault", notLinked.emptySleepReason())
        assertEquals("Not linked to local Vault", readinessDeltaOrReasonText(notLinked))

        // 2. Unreachable vault (offline)
        val unreachable = HealthV5UiState(
            core = HealthViewState(day = null, offline = true),
            scoreDate = refDate,
            vaultConnected = true,
            trendPoints = emptyList(),
        )
        assertEquals("Can't reach your Mac vault", unreachable.emptyReadinessReason())
        assertEquals("Can't reach your Mac vault", unreachable.emptySleepReason())
        assertEquals("Can't reach your Mac vault", readinessDeltaOrReasonText(unreachable))

        // 3. Baseline nights remaining (first week day 4 -> 3 recorded, 4 remaining)
        val baselineBuilding = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            vaultConnected = true,
            firstWeek = FirstWeekState(dayNumber = 4, recordedNights = 3),
        )
        assertEquals("Baseline in 4 nights", baselineBuilding.emptyReadinessReason())
        assertEquals("No sleep recorded last night", baselineBuilding.emptySleepReason())
        assertEquals("Baseline in 4 nights", readinessDeltaOrReasonText(baselineBuilding))

        // 3b. First week day 1 (0 nights recorded) -> Sleep says waiting for first night
        val firstNight = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            vaultConnected = true,
            firstWeek = FirstWeekState(dayNumber = 1, recordedNights = 0),
        )
        assertEquals("Baseline in 7 nights", firstNight.emptyReadinessReason())
        assertEquals("Waiting for first night", firstNight.emptySleepReason())

        // 3c. Singular baseline night remaining (6 of 7 nights)
        val oneNightLeft = HealthV5UiState(
            core = HealthViewState(day = HealthDay()),
            scoreDate = refDate,
            vaultConnected = true,
            firstWeek = FirstWeekState(dayNumber = 7, recordedNights = 6),
        )
        assertEquals("Baseline in 1 night", oneNightLeft.emptyReadinessReason())

        // 4. Baseline already built (>=7 nights), no sleep last night
        val missedSleep = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    sleep = emptyList(),
                    hrvMs = mapOf(sdnnKey to 62),
                    restingBpm = 53,
                    readinessKey = sdnnKey,
                    history = completedBaselineHistory(nights = 10),
                ),
            ),
            scoreDate = refDate,
            vaultConnected = true,
        )
        assertEquals("Missing sleep", missedSleep.emptyReadinessReason())
        assertEquals("No sleep recorded last night", missedSleep.emptySleepReason())

        // 5. Permission missing
        val noPerm = HealthV5UiState(
            core = HealthViewState(day = HealthDay(), missingPermission = true),
            scoreDate = refDate,
            vaultConnected = true,
        )
        assertEquals("Health Connect permission required", noPerm.emptyReadinessReason())
        assertEquals("Health Connect permission required", noPerm.emptySleepReason())

        // None of the empty causes ever fall back to generic "No data recorded"
        for (state in listOf(notLinked, unreachable, baselineBuilding, firstNight, oneNightLeft, missedSleep, noPerm)) {
            assertFalse(state.emptyReadinessReason().contains("No data recorded", ignoreCase = true))
            assertFalse(state.emptySleepReason().contains("No data recorded", ignoreCase = true))
        }
    }

    @Test
    fun whyBreakdownUsesDynamicReadingDateLabelOnFallbackNeverHardcodedLastNight() {
        val threeDaysAgo = refDate.minusDays(3) // Mon, May 4
        val state = HealthV5UiState(
            core = HealthViewState(day = HealthDay(readinessKey = sdnnKey)),
            scoreDate = refDate,
            trendPoints = listOf(
                TrendPoint(
                    date = threeDaysAgo,
                    day = VaultTrendDay(
                        readiness = 75,
                        sleepMinutes = 465,
                        hrv = mapOf(sdnnKey to 66),
                        restingBpm = 51,
                    ),
                ),
            ),
            feedMeta = HealthV5FeedMeta(
                date = refDate,
                // Today's stages must NOT be attributed to a 3-day-old fallback sleep reading
                sleepStages = HealthV5SleepStagesMeta(90, 240, 100, 20, efficiencyPercent = 93, inBedMinutes = 480),
            ),
        )

        val readinessWhy = state.whyBreakdown(WhyTopic.Readiness)
        assertEquals("Why Readiness is 75", readinessWhy.title)
        assertTrue(readinessWhy.subtitle.startsWith("Mon, May 4"))
        assertFalse(readinessWhy.subtitle.contains("Last night"))

        val sleepWhy = state.whyBreakdown(WhyTopic.Sleep)
        assertEquals("Why Sleep is 7h 45m", sleepWhy.title)
        assertTrue(sleepWhy.subtitle.startsWith("Mon, May 4"))
        assertTrue(sleepWhy.rows.first().label.contains("Mon, May 4"))
        assertFalse(sleepWhy.rows.first().detail.contains("93% efficiency"))

        val hrvWhy = state.whyBreakdown(WhyTopic.Hrv)
        assertEquals("Why Heartbeat spacing is 66 ms", hrvWhy.title)
        assertEquals("Mon, May 4 (SDNN)", hrvWhy.rows.first().label)
        assertFalse(hrvWhy.rows.first().label.contains("Last night"))
        assertTrue(hrvWhy.subtitle.startsWith("Mon, May 4"))

        val rhrWhy = state.whyBreakdown(WhyTopic.Rhr)
        assertEquals("Why Resting heart rate is 51 bpm", rhrWhy.title)
        assertEquals("Mon, May 4", rhrWhy.rows.first().label)
        assertFalse(rhrWhy.rows.first().label.contains("Last night"))
        assertTrue(rhrWhy.subtitle.startsWith("Mon, May 4"))
    }

    @Test
    fun initialLaunchUiStateHasZeroModalsOrSheetsOpen() {
        val initial = HealthV5UiState()
        assertFalse(initial.showBedtimeSheet)
        assertNull(initial.activeWhyTopic)
        assertNull(initial.effortReviewWorkoutIds)
        assertFalse(initial.showPostWorkoutSummary)
        assertFalse(initial.showTrends)
    }
}
