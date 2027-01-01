package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.math.abs

class TodayTimelineTests {

    private val chicago: ZoneId = ZoneId.of("America/Chicago")

    private fun atChicago(year: Int, month: Int, day: Int, hour: Int, minute: Int) =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, chicago).toInstant()

    @Test
    fun fixtureDayOrdersSleepRunSessionAndMatchesSection11StrainWithin1Point() {
        val sleepStart = atChicago(2026, 12, 30, 22, 45)
        val sleepEnd = atChicago(2026, 12, 31, 6, 30)
        val runStart = atChicago(2026, 12, 31, 8, 0)
        val runEnd = atChicago(2026, 12, 31, 8, 50)
        val liftStart = atChicago(2026, 12, 31, 12, 15)
        val liftEnd = atChicago(2026, 12, 31, 12, 55)
        val now = atChicago(2026, 12, 31, 17, 0)

        val sleep = TodaySleepSummary(
            id = "sleep-1",
            startedAt = sleepStart,
            endedAt = sleepEnd,
            asleepMinutes = 455,
            source = "com.fitbit.FitbitMobile",
            rawSource = "com.fitbit.FitbitMobile",
        )

        val baseRun = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "com.fitbit.FitbitMobile",
            startedAt = runStart,
            endedAt = runEnd,
            duration = 3000.0,
            distanceMeters = 2.01 * 1609.344,
            averageHeartRate = 153.0,
            maximumHeartRate = 181.0,
            rawSource = "com.fitbit.FitbitMobile",
        )
        val importedRun = baseRun.copy(autoRating = WorkoutAutoRater.rate(baseRun))

        val gym = Gym.starters[0]
        val lift = PlannedLift(Exercise.benchPress, List(4) { SetTarget(135.0, 8) })
        var session = TrainingSession.create(WorkoutPlan(gym, Split.push, 30, listOf(lift), isReplay = true), liftStart)
        for (i in 0 until 4) {
            session = session.recording(session.next!!, 135.0, 8, 2, liftStart.plusSeconds((i + 1) * 400L))
        }
        session = session.finishing(liftEnd) // 40 min

        val readiness = TodayReadinessInput(
            hrvScore = 80.0,
            restingHeartRateScore = 70.0,
            sleepScore = 90.0,
            baselineNights = 14,
        )

        val snapshot = TodayTimelineBuilder.build(
            now = now,
            sessions = listOf(session),
            importedWorkouts = listOf(importedRun),
            sleepSessions = listOf(sleep),
            stepsToday = 8_000,
            readiness = readiness,
            sleepGoalMinutes = 480,
            unit = DistanceUnit.miles,
            zone = chicago,
        )

        assertEquals(
            listOf(
                TodayTimelineItem.Kind.sleep,
                TodayTimelineItem.Kind.importedWorkout,
                TodayTimelineItem.Kind.hearthFitSession,
            ),
            snapshot.pastItems.map { it.kind },
        )
        assertEquals("Fitbit", snapshot.pastItems[0].sourceName)
        assertEquals("Fitbit", snapshot.pastItems[1].sourceName)
        assertEquals("Hearth Fit", snapshot.pastItems[2].sourceName)

        assertEquals(80.0, snapshot.scorecard.recovery.numericValue!!, 1e-6)
        assertEquals(455.0, snapshot.scorecard.sleep.numericValue!!, 1e-6)

        val expectedRunStrain = 50.0 * importedRun.autoRating!!.effort / 5.0
        val expectedSessionStrain = 40.0 * WorkoutAutoRater.rate(session).effort / 5.0
        val expectedStepsStrain = 8_000.0 / 1000.0
        val expectedTotal = expectedRunStrain + expectedSessionStrain + expectedStepsStrain
        val actual = snapshot.scorecard.strain.numericValue!!
        assertTrue("Expected strain within 1 pt of $expectedTotal, got $actual", abs(actual - expectedTotal) < 1.0)
        assertEquals(85.0, snapshot.scorecard.strainTarget, 1e-6)
    }

    @Test
    fun missingRingInputsYieldMissingCauseNeverZeroAndMidnightResetsYesterday() {
        val yesterdayRun = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = atChicago(2026, 12, 30, 17, 0),
            endedAt = atChicago(2026, 12, 30, 17, 45),
            duration = 2700.0,
        )
        val now = atChicago(2026, 12, 31, 7, 0)

        val emptyToday = TodayTimelineBuilder.build(
            now = now,
            importedWorkouts = listOf(yesterdayRun),
            readiness = TodayReadinessInput(hrvScore = null, restingHeartRateScore = 72.0, sleepScore = null),
            zone = chicago,
        )
        assertTrue(emptyToday.pastItems.isEmpty())
        assertNull(emptyToday.scorecard.recovery.numericValue)
        assertEquals("Missing HRV", emptyToday.scorecard.recovery.missingCause)
        assertNull(emptyToday.scorecard.strain.numericValue)
        assertNotNull(emptyToday.scorecard.strain.missingCause)
        assertNull(emptyToday.scorecard.sleep.numericValue)
        assertNotNull(emptyToday.scorecard.sleep.missingCause)
    }

    @Test
    fun liveTodaySnapshotUpdatesWithin60sOnImportedWorkoutRead() = runBlocking {
        val dir = Files.createTempDirectory("hf-today-live").toFile()
        try {
            val now = atChicago(2026, 12, 31, 16, 30)
            val runStart = now.minusSeconds(3600)
            val runEnd = now.minusSeconds(600)

            var list = emptyList<HealthWorkout>()
            val client = object : WorkoutHealthClient {
                override val available: Boolean = true
                override suspend fun workoutReadPrompt() = WorkoutReadPrompt.unnecessary
                override suspend fun authorize(includeMetrics: Boolean) {}
                override suspend fun workouts(includeMetrics: Boolean) = list
            }
            val store = WorkoutStore(LocalLog(File(dir, "training.json")), healthClient = client, now = { now })
            assertTrue(store.choose(store.log.gyms[2]))
            store.health.set(HealthScope.read, true, store)
            store.health.set(HealthScope.metrics, true, store)

            val before = TodayTimelineBuilder.build(
                now = now,
                importedWorkouts = store.health.workouts,
                stepsToday = 2_000,
                zone = chicago,
            )
            assertTrue(before.pastItems.isEmpty())
            assertEquals(2.0, before.scorecard.strain.numericValue!!, 0.01)

            val baseRun = HealthWorkout(
                id = UUID.randomUUID(),
                title = "Running",
                activity = HealthWorkout.Activity.run,
                source = "com.fitbit.FitbitMobile",
                startedAt = runStart,
                endedAt = runEnd,
                duration = 3000.0,
                averageHeartRate = 153.0,
                maximumHeartRate = 181.0,
                rawSource = "com.fitbit.FitbitMobile",
            )
            list = listOf(baseRun.copy(autoRating = WorkoutAutoRater.rate(baseRun)))

            val t0 = System.nanoTime()
            store.health.refresh(store)
            val after = TodayTimelineBuilder.build(
                now = now,
                importedWorkouts = store.health.workouts,
                stepsToday = 2_000,
                zone = chicago,
            )
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

            assertTrue("Expected < 60s, took $elapsedMs ms", elapsedMs < 60_000.0)
            assertEquals(1, after.pastItems.size)
            assertEquals("Fitbit", after.pastItems[0].sourceName)
            assertTrue(after.scorecard.strain.numericValue!! > before.scorecard.strain.numericValue!!)
        } finally {
            dir.deleteRecursively()
        }
    }
}
