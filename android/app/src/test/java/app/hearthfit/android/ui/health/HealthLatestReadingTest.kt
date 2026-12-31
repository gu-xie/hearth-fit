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
        assertEquals("Last night", HealthV5Copy.readingDateLabel(refDate, refDate))
        assertEquals("Yesterday", HealthV5Copy.readingDateLabel(refDate.minusDays(1), refDate))

        // 2..6 days ago -> "EEE, MMM d"
        assertEquals("Mon, May 4", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 4), refDate))
        assertEquals("Tue, May 5", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 5), refDate))
        assertEquals("Fri, May 1", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 5, 1), refDate))

        // 7+ days ago same year -> "MMM d"
        assertEquals("Apr 30", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 4, 30), refDate))
        assertEquals("Apr 14", HealthV5Copy.readingDateLabel(LocalDate.of(2026, 4, 14), refDate))

        // Prior year -> "MMM d, yyyy"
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
    fun resolversReturnTodayReadingLabeledLastNightWhenCompletedToday() {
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
        assertEquals("Last night", HealthV5Copy.readingDateLabel(readiness!!.date, refDate))

        val sleep = state.latestSleepReading()
        assertEquals(ResolvedReading(462, refDate, isFallback = false), sleep)
        assertEquals("Last night", HealthV5Copy.readingDateLabel(sleep!!.date, refDate))

        val hrv = state.latestHrvReading()
        assertEquals(ResolvedReading(68, refDate, isFallback = false), hrv)
        assertEquals("Last night", HealthV5Copy.readingDateLabel(hrv!!.date, refDate))

        val rhr = state.latestRhrReading()
        assertEquals(ResolvedReading(51, refDate, isFallback = false), rhr)
        assertEquals("Last night", HealthV5Copy.readingDateLabel(rhr!!.date, refDate))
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

        // When both methods exist across day/history/trends, availableHrvKeys orders SDNN before RMSSD
        val bothState = HealthV5UiState(
            core = HealthViewState(
                day = HealthDay(
                    hrvMs = mapOf(rmssdKey to 70),
                    history = listOf(Night(hrvMs = mapOf(sdnnKey to 59))),
                ),
            ),
            scoreDate = refDate,
        )
        assertEquals(listOf(sdnnKey, rmssdKey), bothState.availableHrvKeys())
        assertEquals(ResolvedReading(59, refDate.minusDays(1), isFallback = true), bothState.latestHrvReading(sdnnKey))
        assertEquals(ResolvedReading(70, refDate, isFallback = false), bothState.latestHrvReading(rmssdKey))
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
