package app.hearthfit.android

import androidx.test.platform.app.InstrumentationRegistry
import app.hearthfit.core.CaloriesKind
import app.hearthfit.core.CardioWorkoutBackfill
import app.hearthfit.core.CardioWorkoutSamples
import app.hearthfit.core.EnergyIntervalSample
import app.hearthfit.core.HealthSettings
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.HeartRateSample
import app.hearthfit.core.ImportedWorkoutEditableField
import app.hearthfit.core.ImportedWorkoutUserEdits
import app.hearthfit.core.LocalLog
import app.hearthfit.core.WorkoutHealthClient
import app.hearthfit.core.WorkoutReadPrompt
import app.hearthfit.core.WorkoutReview
import app.hearthfit.core.WorkoutStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/**
 * Permanent RC check (#103): verifies one-time cardio workout backfill and 2x relaunch
 * idempotence directly on the Android emulator filesystem, including the synthetic
 * Fitbit-origin 50-min / 2.01-mi / ~615 kcal Total run with small active slice and HR zones 1-5.
 */
class CardioBackfillIdempotenceAndroidTest {
    private val runStart: Instant = Instant.ofEpochSecond(1_798_753_140L)
    private val runEnd: Instant = Instant.ofEpochSecond(1_798_756_140L)
    private val runDistanceMeters: Double = 2.01 * 1609.344

    @Test
    fun upgradedFitbitRunBackfillsTo615TotalAndSecondRelaunchIsByteIdentical() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val qaDir = File(context.noBackupFilesDir, "rc-backfill-${UUID.randomUUID()}")
        qaDir.mkdirs()
        try {
            val logFile = File(qaDir, "training.json")
            val workoutId = UUID.fromString("87000000-0000-4000-8000-000000000103")
            val legacyFitbitRun = HealthWorkout(
                id = workoutId,
                title = "Running",
                activity = HealthWorkout.Activity.run,
                source = "com.fitbit.FitbitMobile",
                rawSource = "com.fitbit.FitbitMobile",
                startedAt = runStart,
                endedAt = runEnd,
                duration = 3000.0,
                distanceMeters = runDistanceMeters,
                kilocalories = 40.0,
                caloriesKind = null,
                caloriesLabel = null,
                averageHeartRate = 152.0,
                maximumHeartRate = 174.0,
                heartRateZones = null,
                review = null,
            )

            val bpms = doubleArrayOf(
                122.0, 128.0, 134.0, 138.0, 142.0, 145.0, 148.0, 150.0, 152.0, 154.0,
                155.0, 156.0, 157.0, 158.0, 160.0, 161.0, 162.0, 163.0, 164.0, 165.0,
                166.0, 167.0, 168.0, 169.0, 170.0, 171.0, 172.0, 173.0, 174.0, 172.0,
                170.0, 168.0, 166.0, 164.0, 162.0, 160.0, 158.0, 156.0, 155.0, 154.0,
                152.0, 150.0, 148.0, 146.0, 144.0, 142.0, 140.0, 138.0, 135.0, 132.0,
            )
            val samples = CardioWorkoutSamples(
                heartRateSamples = bpms.mapIndexed { idx, bpm ->
                    HeartRateSample(timestamp = runStart.plusSeconds(idx * 60L), bpm = bpm)
                },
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

            var detailCalls = 0
            var clientWorkouts = listOf(legacyFitbitRun)
            val client = object : WorkoutHealthClient {
                override val available: Boolean = true
                override suspend fun workoutReadPrompt(): WorkoutReadPrompt = WorkoutReadPrompt.unnecessary
                override suspend fun authorize(includeMetrics: Boolean) = Unit
                override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> = clientWorkouts
                override suspend fun cardioDetailSamples(
                    workout: HealthWorkout,
                    includeMetrics: Boolean,
                ): CardioWorkoutSamples {
                    detailCalls += 1
                    return samples
                }
            }

            // Simulate pre-#103 build data on disk (cardioBackfillVersion = null) + user edits.
            val clockNow = runEnd.plusSeconds(600)
            val firstLaunchStore = WorkoutStore(
                file = LocalLog(logFile),
                healthClient = client,
                now = { clockNow },
            )
            assertTrue(
                firstLaunchStore.save { log ->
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
            firstLaunchStore.health.seedStoredWorkouts(listOf(legacyFitbitRun))
            assertTrue(
                firstLaunchStore.health.reviewWorkout(
                    workoutId,
                    WorkoutReview(effort = 8, notes = "RC upgrade test notes"),
                    firstLaunchStore,
                ),
            )
            assertTrue(
                firstLaunchStore.health.editWorkout(
                    workoutId,
                    ImportedWorkoutUserEdits(
                        editedFields = setOf(ImportedWorkoutEditableField.title),
                        title = "Morning Tempo Run",
                    ),
                    firstLaunchStore,
                ),
            )

            // Backfill Run 1 (first sync after upgrade over older build).
            firstLaunchStore.health.refresh(firstLaunchStore)
            val afterRun1 = firstLaunchStore.health.workouts.first { it.id == workoutId }
            val diskAfterRun1 = logFile.readBytes()

            assertEquals(CardioWorkoutBackfill.CURRENT_VERSION, firstLaunchStore.log.health?.cardioBackfillVersion)
            assertEquals(1, detailCalls)
            assertEquals("Fitbit", afterRun1.source)
            assertEquals(CaloriesKind.total, afterRun1.caloriesKind)
            assertTrue((afterRun1.caloriesLabel ?: "").contains("Total", ignoreCase = true))
            assertTrue(abs((afterRun1.kilocalories ?: 0.0) - 615.0) <= 615.0 * 0.05)
            assertEquals(
                listOf("zone1", "zone2", "zone3", "zone4", "zone5"),
                afterRun1.heartRateZones?.map { it.zone.name }?.sorted(),
            )
            assertEquals("Morning Tempo Run", afterRun1.title)
            assertEquals(8, afterRun1.review?.effort)
            assertEquals("RC upgrade test notes", afterRun1.review?.notes)

            // Backfill Run 2 (cold relaunch: fresh WorkoutStore reading the same on-disk logFile).
            clientWorkouts = listOf(afterRun1)
            val secondLaunchStore = WorkoutStore(
                file = LocalLog(logFile),
                healthClient = client,
                now = { clockNow.plusSeconds(120) },
            )
            secondLaunchStore.health.refresh(secondLaunchStore)
            val afterRun2 = secondLaunchStore.health.workouts.first { it.id == workoutId }
            val diskAfterRun2 = logFile.readBytes()

            // Second run must change nothing: same workout record, calories, source, zones, edits, and disk bytes.
            assertEquals(1, detailCalls)
            assertEquals(afterRun1, afterRun2)
            assertArrayEquals(diskAfterRun1, diskAfterRun2)
        } finally {
            qaDir.deleteRecursively()
        }
    }
}
