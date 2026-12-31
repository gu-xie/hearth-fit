package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

class WorkoutAutoRatingTests {

    private val baseStart = Instant.parse("2026-12-31T21:39:00Z")
    private val baseEnd = Instant.parse("2026-12-31T22:29:00Z") // 50 min

    @Test
    fun fiftyMinuteRunGetsAutoEffortStrainAndMuscleLoadWithZeroInput() {
        val samples = (0 until 50).map { minute ->
            val bpm = when {
                minute < 5 -> 128.0
                minute < 20 -> 148.0
                minute < 45 -> 160.0
                minute < 49 -> 175.0
                else -> 181.0
            }
            HeartRateSample(timestamp = baseStart.plusSeconds(minute * 60L), bpm = bpm)
        }
        val maxHR = ResolvedMaxHeartRate.resolve(explicitMaxHR = 190)
        val run = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = baseStart,
            endedAt = baseEnd,
            duration = 3000.0,
            distanceMeters = 2.01 * 1609.344,
            averageHeartRate = 153.0,
            maximumHeartRate = 181.0,
            rawSource = "com.fitbit.FitbitMobile",
        )

        val rating = WorkoutAutoRater.rate(run, heartRateSamples = samples, maxHeartRate = maxHR)
        assertEquals(WorkoutRatingMethod.heartRateTrimp, rating.method)
        assertFalse(rating.isEdited)
        assertEquals("Auto-rated · Edit", rating.rowTitle)
        assertTrue("Expected effort 6..9, got ${rating.effort}", rating.effort in 6..9)
        assertTrue((rating.trimpScore ?: 0.0) > 150.0)

        val expectedStrain = 50.0 * rating.effort / 5.0
        assertEquals(expectedStrain, rating.strainContribution, 1e-6)

        for (muscle in listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves)) {
            assertTrue((rating.muscleLoad[muscle] ?: 0.0) > 0.0)
        }
        assertNull(rating.muscleLoad[Muscle.chest])

        val ratedRun = run.copy(autoRating = rating)
        val recovery = TrainingLog().recovery(baseEnd, including = listOf(ratedRun))
        for (muscle in listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves)) {
            assertTrue((recovery[muscle] ?: 100) < 100)
        }

        val detail = CardioWorkoutDetailBuilder.build(
            workout = ratedRun,
            samples = CardioWorkoutSamples(heartRateSamples = samples),
            options = CardioWorkoutDetailBuilder.Options(
                unit = DistanceUnit.miles,
                maxHeartRate = maxHR,
                now = baseEnd,
            ),
        )
        assertEquals(expectedStrain, detail.effort!!.strainContribution!!, 1e-6)
        assertEquals(rating.effort, detail.effort!!.autoRating!!.effort)
    }

    @Test
    fun noHeartRateFixturesUseMetFallbackAndAreLabeled() {
        val runNoHR = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Strava",
            startedAt = baseStart,
            endedAt = baseEnd,
            duration = 3000.0,
        )
        val runRating = WorkoutAutoRater.rate(runNoHR)
        assertEquals(WorkoutRatingMethod.metFallback, runRating.method)
        assertEquals("Estimated without heart rate", runRating.methodLabel)
        assertFalse(runRating.isEdited)
        assertEquals(490.0, runRating.metMinutes!!, 1e-6)
        assertEquals(7, runRating.effort)

        val walkNoHR = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Walking",
            activity = HealthWorkout.Activity.walk,
            source = "Apple Watch",
            startedAt = baseStart,
            endedAt = baseStart.plusSeconds(1800),
            duration = 1800.0,
        )
        val walkRating = WorkoutAutoRater.rate(walkNoHR)
        assertEquals(WorkoutRatingMethod.metFallback, walkRating.method)
        assertEquals("Estimated without heart rate", walkRating.methodLabel)
        assertEquals(2, walkRating.effort)
    }

    @Test
    fun trimpAndMetTableEdges() {
        val trimpCases = listOf(
            -5.0 to 1,
            0.0 to 1,
            14.99 to 1,
            15.0 to 2,
            34.99 to 2,
            35.0 to 3,
            59.99 to 3,
            60.0 to 4,
            89.99 to 4,
            90.0 to 5,
            124.99 to 5,
            125.0 to 6,
            159.99 to 6,
            160.0 to 7,
            199.99 to 7,
            200.0 to 8,
            249.99 to 8,
            250.0 to 9,
            309.99 to 9,
            310.0 to 10,
            600.0 to 10,
        )
        for ((trimp, expected) in trimpCases) {
            assertEquals("TRIMP=$trimp", expected, WorkoutAutoRatingConfig.effortForTrimp(trimp))
        }

        assertEquals(1, WorkoutAutoRatingConfig.effortForMetMinutes(0.0))
        assertEquals(1, WorkoutAutoRatingConfig.effortForMetMinutes(59.9))
        assertEquals(2, WorkoutAutoRatingConfig.effortForMetMinutes(60.0))
        assertEquals(10, WorkoutAutoRatingConfig.effortForMetMinutes(780.0))
    }

    @Test
    fun activityMuscleMapCoversAtLeastTenTypes() {
        val map = WorkoutAutoRatingConfig.activityMuscleMap
        assertTrue(map.size >= 10)
        assertEquals(
            listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves),
            map[WorkoutAutoRatingConfig.ActivityProfileKey.run],
        )
        assertTrue(Muscle.quads in map[WorkoutAutoRatingConfig.ActivityProfileKey.ride].orEmpty())
        assertTrue(Muscle.glutes in map[WorkoutAutoRatingConfig.ActivityProfileKey.ride].orEmpty())
        assertTrue(Muscle.calves in map[WorkoutAutoRatingConfig.ActivityProfileKey.ride].orEmpty())
        assertTrue(Muscle.back in map[WorkoutAutoRatingConfig.ActivityProfileKey.row].orEmpty())
        assertTrue(Muscle.quads in map[WorkoutAutoRatingConfig.ActivityProfileKey.row].orEmpty())
        assertTrue(Muscle.core in map[WorkoutAutoRatingConfig.ActivityProfileKey.row].orEmpty())
        assertTrue(Muscle.shoulders in map[WorkoutAutoRatingConfig.ActivityProfileKey.swim].orEmpty())
        assertEquals(Muscle.entries.size, map[WorkoutAutoRatingConfig.ActivityProfileKey.hiit]?.size)
        assertEquals(listOf(Muscle.core), map[WorkoutAutoRatingConfig.ActivityProfileKey.core])
    }

    @Test
    fun strengthSessionAutoRatingAndOneTapFeelRow() {
        val gym = Gym.starters[0]
        val lift = PlannedLift(
            Exercise.benchPress,
            List(4) { SetTarget(135.0, 8) },
        )
        val plan = WorkoutPlan(gym, Split.push, 30, listOf(lift), isReplay = true)
        var session = TrainingSession.create(plan, baseStart)
        for (i in 0 until 4) {
            session = session.recording(session.next!!, 135.0, 8, 2, baseStart.plusSeconds((i + 1) * 300L))
        }
        session = session.finishing(baseStart.plusSeconds(1800))

        val auto = WorkoutAutoRater.rate(session)
        assertEquals(8, auto.effort)
        assertEquals(WorkoutRatingMethod.loggedStrengthSets, auto.method)
        assertFalse(auto.isEdited)
        assertEquals(30.0 * 8.0 / 5.0, auto.strainContribution, 1e-6)
        assertTrue((auto.muscleLoad[Muscle.chest] ?: 0.0) > 0.0)

        assertNull(WorkoutAutoRater.reviewForFeelAdjustment(SessionFeelAdjustment.asRated, session))

        val easierReview = WorkoutAutoRater.reviewForFeelAdjustment(SessionFeelAdjustment.easier, session)
        assertNotNull(easierReview)
        assertEquals(6, easierReview!!.effort)
        val easierRated = WorkoutAutoRater.rate(session.withReview(easierReview))
        assertEquals(6, easierRated.effort)
        assertTrue(easierRated.isEdited)
        assertEquals(30.0 * 6.0 / 5.0, easierRated.strainContribution, 1e-6)

        val harderReview = WorkoutAutoRater.reviewForFeelAdjustment(SessionFeelAdjustment.harder, session)
        assertEquals(10, harderReview!!.effort)
    }

    @Test
    fun manualEditSurvivesReimportAndRecoveryUpdatesImmediately() = runBlocking {
        val dir = Files.createTempDirectory("hf-autorate").toFile()
        try {
            val now = baseEnd.plusSeconds(600)
            val baseRun = HealthWorkout(
                id = UUID.randomUUID(),
                title = "Running",
                activity = HealthWorkout.Activity.run,
                source = "Fitbit",
                startedAt = baseStart,
                endedAt = baseEnd,
                duration = 3000.0,
                averageHeartRate = 153.0,
                maximumHeartRate = 181.0,
                rawSource = "com.fitbit.FitbitMobile",
            )
            val importedRun = baseRun.copy(autoRating = WorkoutAutoRater.rate(baseRun))

            var samplesToReturn: List<HealthWorkout> = emptyList()
            val client = object : WorkoutHealthClient {
                override val available: Boolean = true
                override suspend fun workoutReadPrompt() = WorkoutReadPrompt.unnecessary
                override suspend fun authorize(includeMetrics: Boolean) {}
                override suspend fun workouts(includeMetrics: Boolean) = samplesToReturn
            }

            val store = WorkoutStore(LocalLog(File(dir, "training.json")), healthClient = client, now = { now })
            assertTrue(store.choose(store.log.gyms[2]))
            store.health.set(HealthScope.read, true, store)
            store.health.set(HealthScope.metrics, true, store)
            assertTrue(store.recoverySnapshot().isEmpty())

            samplesToReturn = listOf(importedRun)
            val t0 = System.nanoTime()
            store.health.refresh(store)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue("Expected recovery refresh < 60s, took $elapsedMs ms", elapsedMs < 60_000.0)

            val autoRecovery = store.recoverySnapshot()
            assertTrue((autoRecovery[Muscle.quads] ?: 100) < 100)
            assertTrue((autoRecovery[Muscle.calves] ?: 100) < 100)

            // User manually edits effort to 4/10
            assertTrue(store.health.reviewWorkout(importedRun.id, WorkoutReview(effort = 4), store))
            val editedRating = WorkoutAutoRater.rate(store.health.workouts.first())
            assertEquals(4, editedRating.effort)
            assertTrue(editedRating.isEdited)

            // Re-import never overwrites the manual edit
            samplesToReturn = listOf(baseRun.copy(autoRating = WorkoutAutoRater.rate(baseRun)))
            store.health.refresh(store)
            val afterReimport = store.health.workouts.first()
            assertEquals(4, afterReimport.review?.effort)
            val resolved = WorkoutAutoRater.rate(afterReimport)
            assertEquals(4, resolved.effort)
            assertTrue(resolved.isEdited)
        } finally {
            dir.deleteRecursively()
        }
    }
}
