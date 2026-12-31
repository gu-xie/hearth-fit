package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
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
import kotlin.math.abs

class CardioWorkoutBackfillTests {
    // Synthetic Dec 31 50-min 2.01 mi Fitbit run fixture (3:39 PM - 4:29 PM CT = 21:39Z - 22:29Z).
    private val runStart: Instant = Instant.ofEpochSecond(1_798_753_140L)
    private val runEnd: Instant = Instant.ofEpochSecond(1_798_756_140L)
    private val runDistanceMeters: Double = 2.01 * 1609.344

    private fun makeLegacyFitbitRunFixture(
        id: UUID = UUID.fromString("87000000-0000-4000-8000-000000000031"),
        title: String = "Running",
        activity: HealthWorkout.Activity = HealthWorkout.Activity.run,
        kilocalories: Double? = 40.0,
        review: WorkoutReview? = null,
    ): HealthWorkout = HealthWorkout(
        id = id,
        title = title,
        activity = activity,
        source = "com.fitbit.FitbitMobile",
        rawSource = "com.fitbit.FitbitMobile",
        startedAt = runStart,
        endedAt = runEnd,
        duration = 3000.0,
        distanceMeters = runDistanceMeters,
        kilocalories = kilocalories,
        caloriesKind = null,
        caloriesLabel = null,
        averageHeartRate = 152.0,
        maximumHeartRate = 174.0,
        heartRateZones = null,
        review = review,
    )

    private fun makeSyntheticFitbitSamples(): CardioWorkoutSamples {
        val bpms = doubleArrayOf(
            122.0, 128.0, 134.0, 138.0, 142.0, 145.0, 148.0, 150.0, 152.0, 154.0,
            155.0, 156.0, 157.0, 158.0, 160.0, 161.0, 162.0, 163.0, 164.0, 165.0,
            166.0, 167.0, 168.0, 169.0, 170.0, 171.0, 172.0, 173.0, 174.0, 172.0,
            170.0, 168.0, 166.0, 164.0, 162.0, 160.0, 158.0, 156.0, 155.0, 154.0,
            152.0, 150.0, 148.0, 146.0, 144.0, 142.0, 140.0, 138.0, 135.0, 132.0,
        )
        val hrSamples = bpms.mapIndexed { idx, bpm ->
            HeartRateSample(timestamp = runStart.plusSeconds(idx * 60L), bpm = bpm)
        }
        return CardioWorkoutSamples(
            heartRateSamples = hrSamples,
            activeEnergySamples = listOf(
                EnergyIntervalSample(
                    start = runStart.plusSeconds(600),
                    end = runStart.plusSeconds(900),
                    kilocalories = 40.0,
                    sourceIdentifier = "com.fitbit.FitbitMobile",
                ),
            ),
            totalEnergySamples = listOf(
                EnergyIntervalSample(
                    start = runStart,
                    end = runEnd,
                    kilocalories = 615.0,
                    sourceIdentifier = "com.fitbit.FitbitMobile",
                ),
            ),
        )
    }

    @Test
    fun storedFitbitRunBackfillsTo615TotalFitbitAndHrZonesWhileUserEditsSurvive() {
        val review = WorkoutReview(
            effort = 8,
            notes = "Felt strong on the back half",
        )
        val storedFixture = makeLegacyFitbitRunFixture(
            title = "New Year's Eve Tempo Run",
            review = review,
        )

        // Round-trip through JSON to validate stored fixture serialization.
        val encoded = HearthJson.encodeToString(storedFixture)
        val decodedStored = HearthJson.decodeFromString<HealthWorkout>(encoded)
        assertEquals(40.0, decodedStored.kilocalories ?: 0.0, 0.001)
        assertEquals("com.fitbit.FitbitMobile", decodedStored.source)
        assertNull(decodedStored.caloriesKind)
        assertNull(decodedStored.heartRateZones)

        val userEdits = ImportedWorkoutUserEdits(
            editedFields = setOf(
                ImportedWorkoutEditableField.title,
                ImportedWorkoutEditableField.rating,
                ImportedWorkoutEditableField.notes,
            ),
            title = "New Year's Eve Tempo Run",
            review = review,
        )
        val maxHr = ResolvedMaxHeartRate.resolve(ageYears = 30)

        val backfilled = CardioWorkoutBackfill.backfillWorkout(
            stored = decodedStored,
            samples = makeSyntheticFitbitSamples(),
            userEdits = userEdits,
            maxHeartRate = maxHr,
            includeMetrics = true,
        )

        // Calories recomputed from 40 -> ~615 labeled Total.
        assertEquals(CaloriesKind.total, backfilled.caloriesKind)
        assertEquals("Total calories", backfilled.caloriesLabel)
        assertTrue(abs((backfilled.kilocalories ?: 0.0) - 615.0) <= 615.0 * 0.05)

        // Source resolved from package ID -> human name, preserving rawSource.
        assertEquals("Fitbit", backfilled.source)
        assertEquals("com.fitbit.FitbitMobile", backfilled.rawSource)

        // HR zones 1-5 recomputed.
        val zones = backfilled.heartRateZones
        assertNotNull(zones)
        assertEquals(5, zones!!.size)
        val totalZoneSeconds = zones.sumOf { it.durationSeconds }
        assertTrue(totalZoneSeconds > 2000.0)

        // User-edited title, rating, and notes survived untouched.
        assertEquals("New Year's Eve Tempo Run", backfilled.title)
        assertEquals(8, backfilled.review?.effort)
        assertEquals("Felt strong on the back half", backfilled.review?.notes)

        // Direct idempotency: running backfill again produces identical output.
        val secondPass = CardioWorkoutBackfill.backfillWorkout(
            stored = backfilled,
            samples = makeSyntheticFitbitSamples(),
            userEdits = userEdits,
            maxHeartRate = maxHr,
            includeMetrics = true,
        )
        assertEquals(backfilled, secondPass)
    }

    @Test
    fun manuallyEditedCaloriesAndActivityTypeSurviveBackfillWhileSourceAndZonesRecompute() {
        val storedFixture = makeLegacyFitbitRunFixture(
            title = "Custom Trail Session",
            activity = HealthWorkout.Activity.walk,
            kilocalories = 540.0,
        )
        val userEdits = ImportedWorkoutUserEdits(
            editedFields = setOf(
                ImportedWorkoutEditableField.title,
                ImportedWorkoutEditableField.activity,
                ImportedWorkoutEditableField.calories,
            ),
            title = "Custom Trail Session",
            activity = HealthWorkout.Activity.walk,
            kilocalories = 540.0,
            caloriesKind = CaloriesKind.active,
            caloriesLabel = "Manual calories",
        )

        val backfilled = CardioWorkoutBackfill.backfillWorkout(
            stored = storedFixture,
            refreshed = makeLegacyFitbitRunFixture(
                title = "Running",
                activity = HealthWorkout.Activity.run,
                kilocalories = 615.0,
            ),
            samples = makeSyntheticFitbitSamples(),
            userEdits = userEdits,
            includeMetrics = true,
        )

        assertEquals("Custom Trail Session", backfilled.title)
        assertEquals(HealthWorkout.Activity.walk, backfilled.activity)
        assertEquals(540.0, backfilled.kilocalories ?: 0.0, 0.001)
        assertEquals(CaloriesKind.active, backfilled.caloriesKind)
        assertEquals("Manual calories", backfilled.caloriesLabel)
        // Non-edited derived fields still recompute.
        assertEquals("Fitbit", backfilled.source)
        assertEquals(5, backfilled.heartRateZones?.size)
    }

    @Test
    fun healthSyncAutomaticallyRunsOneTimeBackfillPersistsVersionMarkerAndIsIdempotent() = runBlocking {
        val dir = Files.createTempDirectory("hearth-android-backfill-test").toFile()
        try {
            val logFile = File(dir, "log.json")
            val workoutId = UUID.fromString("87000000-0000-4000-8000-000000000099")
            val legacyRun = makeLegacyFitbitRunFixture(id = workoutId, kilocalories = 40.0)
            val samples = makeSyntheticFitbitSamples()

            var detailCallCount = 0
            var clientSnapshot = listOf(legacyRun)

            val fakeClient = object : WorkoutHealthClient {
                override val available: Boolean = true
                override suspend fun workoutReadPrompt(): WorkoutReadPrompt = WorkoutReadPrompt.unnecessary
                override suspend fun authorize(includeMetrics: Boolean) = Unit
                override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> = clientSnapshot
                override suspend fun cardioDetailSamples(
                    workout: HealthWorkout,
                    includeMetrics: Boolean,
                ): CardioWorkoutSamples {
                    detailCallCount += 1
                    return samples
                }
            }

            val clockNow = runEnd.plusSeconds(600)
            val store = WorkoutStore(
                file = LocalLog(logFile),
                healthClient = fakeClient,
                now = { clockNow },
            )

            assertTrue(
                store.save { log ->
                    log.copy(
                        health = HealthSettings(
                            importWorkouts = true,
                            useForRecovery = true,
                            includeMetrics = true,
                            cardioBackfillVersion = null,
                        ),
                    )
                },
            )
            store.health.seedStoredWorkouts(listOf(legacyRun))

            val review = WorkoutReview(
                effort = 9,
                notes = "Threshold intervals on river trail",
            )
            assertTrue(store.health.reviewWorkout(workoutId, review, store))
            assertTrue(
                store.health.editWorkout(
                    workoutId,
                    ImportedWorkoutUserEdits(
                        editedFields = setOf(ImportedWorkoutEditableField.title),
                        title = "River Trail 50m Run",
                    ),
                    store,
                ),
            )

            // First sync automatically runs one-time backfill without manual re-import.
            store.health.refresh(store)

            assertEquals(CardioWorkoutBackfill.CURRENT_VERSION, store.log.health?.cardioBackfillVersion)
            assertEquals(1, detailCallCount)

            val updated = store.health.workouts.first { it.id == workoutId }
            assertEquals("Fitbit", updated.source)
            assertEquals(CaloriesKind.total, updated.caloriesKind)
            assertEquals("Total calories", updated.caloriesLabel)
            assertTrue(abs((updated.kilocalories ?: 0.0) - 615.0) <= 615.0 * 0.05)
            assertEquals(5, updated.heartRateZones?.size)
            // User edits survived!
            assertEquals("River Trail 50m Run", updated.title)
            assertEquals(9, updated.review?.effort)
            assertEquals("Threshold intervals on river trail", updated.review?.notes)

            // Second sync is idempotent: version marker skips re-running sample backfill.
            clientSnapshot = listOf(updated)
            store.health.refresh(store)
            assertEquals(1, detailCallCount)
            val afterSecondSync = store.health.workouts.first { it.id == workoutId }
            assertEquals(updated, afterSecondSync)
            assertFalse(store.health.workouts.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
