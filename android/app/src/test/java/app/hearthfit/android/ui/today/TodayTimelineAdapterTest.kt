package app.hearthfit.android.ui.today

import androidx.health.connect.client.records.ExerciseSessionRecord
import app.hearthfit.android.platform.HealthConnectAdapter
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthV5FeedMeta
import app.hearthfit.android.ui.health.HealthV5SleepStagesMeta
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.Night
import app.hearthfit.android.ui.health.Recording
import app.hearthfit.android.ui.health.SleepRecord
import app.hearthfit.android.ui.health.TrendPoint
import app.hearthfit.android.ui.health.UnifiedWorkout
import app.hearthfit.android.ui.health.VaultReadinessComponents
import app.hearthfit.android.ui.health.VaultTrendDay
import app.hearthfit.android.ui.health.WorkoutRoute
import app.hearthfit.core.Gym
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TodayHeaderCollapseState
import app.hearthfit.core.TodayHeroLayoutMode
import app.hearthfit.core.TodayPastFeedCardModel
import app.hearthfit.core.TodayResponsiveLayout
import app.hearthfit.core.TodayRingKind
import app.hearthfit.core.TodayStrainFormatter
import app.hearthfit.core.WeekDayKind
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TodayTimelineAdapterTest {

    private fun timeAt(now: Instant) =
        TodayTime(Clock.fixed(now, ZoneOffset.UTC), SimpleDateFormat("HH:mm", Locale.US))

    private fun tempWorkoutStore(): WorkoutStore {
        val file = File.createTempFile("hearth-today-timeline-", ".json")
        file.delete()
        file.deleteOnExit()
        return WorkoutStore(file = LocalLog(file))
    }

    @Test
    fun todayKeepsSyntheticHealthConnectWalksVisibleWithoutMakingTheDayCardio() {
        val store = tempWorkoutStore()
        val now = Instant.parse("2026-06-16T14:15:00Z")
        val ui = HealthV5UiState(
            core = HealthViewState(day = HealthDay(steps = 9_000)),
            scoreDate = LocalDate.of(2026, 6, 16),
        )
        fun feed(vararg types: Int) = run {
            store.health.seedStoredWorkouts(types.mapIndexed { index, type ->
                val (title, activity) = HealthConnectAdapter.mapExerciseType(type)
                val start = now.minusSeconds((index + 1) * 3600L)
                HealthWorkout(UUID.randomUUID(), title, activity, "Health Connect", start, start.plusSeconds(1800), 1800.0)
            })
            AndroidTodayTimelineAdapter.build(ui, store, timeAt(now))
        }

        assertEquals(WeekDayKind.Rest, feed().dayKind)
        val walk = ExerciseSessionRecord.EXERCISE_TYPE_WALKING
        val walking = feed(walk)
        assertEquals(WeekDayKind.Rest, walking.dayKind)
        assertEquals("◌ Walk · 30 min", walking.pastFeedItems.first().displayTitle)
        assertEquals(1, walking.completedSessionCount)
        assertTrue(requireNotNull(walking.strainRingTotal) > 9.0)
        assertEquals(WeekDayKind.Strength, feed(walk, ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING).dayKind)
        assertEquals(WeekDayKind.Cardio, feed(walk, ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY).dayKind)
    }

    @Test
    fun todayRecognizesLoggedWalksWithoutAnImportedWorkout() {
        val walk = UnifiedWorkout("Evening walk", listOf(Recording("walk", "Watch", "30 min", 1, activeMinutes = 30)))
        val ui = HealthV5UiState(
            core = HealthViewState(day = HealthDay(), route = WorkoutRoute(workouts = listOf(walk))),
            scoreDate = LocalDate.of(2026, 6, 16),
        )
        val feed = AndroidTodayTimelineAdapter.build(ui, tempWorkoutStore(), timeAt(Instant.parse("2026-06-16T21:00:00Z")))
        assertEquals(WeekDayKind.Rest, feed.dayKind)
        assertEquals("◌ Walk · 30 min", feed.pastFeedItems.single().displayTitle)
        assertEquals(30.0, feed.strainRingTotal)
    }

    @Test
    fun pastFeedItemsSumExactlyToStrainRingOnLiveHealthUiState() {
        val store = tempWorkoutStore()
        val today = LocalDate.of(2026, 6, 16)
        val hrvKey = HrvKey("pixel-watch", HrvMethod.RMSSD)
        val sleepRec = SleepRecord(
            id = "sleep-1",
            source = "Pixel Watch",
            startMinute = 0L,
            endMinute = 490L,
            asleepMinutes = 462,
            stages = 4,
            watch = true,
        )
        val baselineHistory = List(14) {
            Night(
                sleepMinutes = 460,
                hrvMs = mapOf(hrvKey to 62),
                restingBpm = 52,
            )
        }
        val day = HealthDay(
            sleep = listOf(sleepRec),
            hrvMs = mapOf(hrvKey to 64),
            restingBpm = 51,
            components = VaultReadinessComponents(
                hrvScores = mapOf(hrvKey to 85),
                restingScore = 80,
                sleepScore = 80,
                readiness = 82,
                goalMinutes = 480,
            ),
            readinessKey = hrvKey,
            steps = 8_420,
            history = baselineHistory,
            previousLoads = List(7) { 70.0 },
        )
        val runRecording = Recording(
            id = "run-1",
            source = "com.fitbit.FitbitMobile",
            summary = "50 min · 8.4 km",
            richness = 6,
            activeMinutes = 50,
            watch = true,
            startMinute = 8 * 60 + 10L,
        )
        val runWorkout = UnifiedWorkout(
            title = "Morning Run",
            recordings = listOf(runRecording),
            reviewedEffort = 7,
        )
        val ui = HealthV5UiState(
            core = HealthViewState(
                day = day,
                goalMinutes = 480,
                route = WorkoutRoute(workouts = listOf(runWorkout)),
            ),
            scoreDate = today,
            wakeTimeLabel = "6:48 AM",
            feedMeta = HealthV5FeedMeta(
                date = today,
                sleepStages = HealthV5SleepStagesMeta(
                    deepMinutes = 111,
                    coreMinutes = 217,
                    remMinutes = 106,
                    awakeMinutes = 28,
                    efficiencyPercent = 94,
                    inBedMinutes = 490,
                ),
                usualReadinessLow = 68,
                usualReadinessHigh = 84,
                usualReadinessMidpoint = 76,
            ),
        )

        val presentation = AndroidTodayTimelineAdapter.build(
            healthUi = ui,
            store = store,
            time = timeAt(Instant.parse("2026-06-16T14:15:00Z")),
        )

        assertEquals(TodayPastFeedCardModel.Kind.Sleep, presentation.pastFeedItems.first().kind)
        assertEquals(TodayPastFeedCardModel.Kind.Steps, presentation.pastFeedItems.last().kind)
        assertEquals("14:15", presentation.pastFeedItems.last().timestampLabel)
        assertEquals("Today through 14:15", presentation.strainRing.latestReadingLabel)
        assertEquals(2, presentation.completedSessionCount) // Sleep + Morning Run (steps excluded)

        val sum = TodayStrainFormatter.roundTenth(presentation.pastFeedItems.sumOf { it.strainPoints })
        assertEquals(sum, presentation.strainRingTotal)
        assertEquals(TodayStrainFormatter.format(sum), presentation.strainRing.centerValue)
        assertEquals(TodayStrainFormatter.format(sum), presentation.strainDetail.strainTotalFormatted)
    }

    @Test
    fun offlineHistoryStaysOutOfTodaySleepAndRecovery() {
        val store = tempWorkoutStore()
        val today = LocalDate.of(2026, 6, 16)
        val yesterday = today.minusDays(1)
        val ui = HealthV5UiState(
            core = HealthViewState(day = null, offline = true, goalMinutes = 480),
            scoreDate = today,
            trendPoints = listOf(
                TrendPoint(
                    date = yesterday,
                    day = VaultTrendDay(
                        readiness = 78,
                        sleepMinutes = 444,
                        strain = 58.0,
                        restingBpm = 52,
                    ),
                ),
            ),
        )

        val presentation = AndroidTodayTimelineAdapter.build(
            healthUi = ui,
            store = store,
            time = timeAt(Instant.parse("2026-06-16T14:40:00Z")),
        )

        val recDetail = presentation.detail(TodayRingKind.Recovery)
        assertEquals(null, recDetail.recoveryScore)
        assertEquals("No sleep recorded last night", recDetail.readingTimestampLabel)
        assertTrue(presentation.pastFeedItems.none { it.kind == TodayPastFeedCardModel.Kind.Sleep })

        assertTrue(presentation.strainRing.isDashed)
        assertEquals("58", presentation.detail(TodayRingKind.Strain).strainTotalFormatted)
        assertTrue(presentation.detail(TodayRingKind.Strain).readingTimestampLabel.contains("Yesterday"))

        val sleepDetail = presentation.detail(TodayRingKind.Sleep)
        assertEquals("No sleep recorded last night", sleepDetail.readingTimestampLabel)
        assertEquals(444, ui.latestSleepReading()?.value)
        assertEquals(78, ui.latestReadinessReading()?.value)
    }

    @Test
    fun dayOneKeepsThreeDashedRingsUntilActivityArrives() {
        val now = Instant.parse("2026-06-16T09:30:00Z")
        val presentation = AndroidTodayTimelineAdapter.build(
            healthUi = HealthV5UiState(scoreDate = now.atZone(ZoneOffset.UTC).toLocalDate()),
            store = tempWorkoutStore(),
            time = timeAt(now),
        )
        assertTrue(presentation.strainRing.isDashed)
        assertEquals("—", presentation.strainRing.centerValue)
        for (ring in listOf(presentation.recoveryRing, presentation.sleepRing)) {
            assertTrue(ring.isDashed)
            assertEquals("No sleep recorded last night", ring.subtitle)
            assertEquals("–", ring.centerValue)
        }
    }

    @Test
    fun headerCollapseAt42PxAndDuoResponsiveLayoutParity() {
        var collapse = TodayHeaderCollapseState()
        collapse = collapse.updated(41.5)
        assertFalse(collapse.isCollapsed)
        collapse = collapse.updated(42.0)
        assertTrue(collapse.isCollapsed)
        collapse = collapse.updated(20.0)
        assertTrue(collapse.isCollapsed)
        collapse = collapse.updated(17.0)
        assertFalse(collapse.isCollapsed)

        val duoFolded = TodayResponsiveLayout.resolve(360.0, isLargeAccessibilityText = false, hasPastItems = true)
        assertFalse(duoFolded.isDualPane)
        assertEquals(TodayHeroLayoutMode.StackedRingsAboveVerdict, duoFolded.heroMode)
        assertFalse(duoFolded.showLatestPastPeek)

        val duoUnfolded = TodayResponsiveLayout.resolve(720.0, isLargeAccessibilityText = false, hasPastItems = true)
        assertTrue(duoUnfolded.isDualPane)
        assertEquals(TodayHeroLayoutMode.StackedRingsAboveVerdict, duoUnfolded.heroMode)
    }
}
