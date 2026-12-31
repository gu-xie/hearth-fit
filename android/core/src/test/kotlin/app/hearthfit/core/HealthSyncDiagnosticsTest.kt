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

class HealthSyncDiagnosticsTest {

    private val now: Instant = Instant.parse("2028-01-10T14:00:00Z")

    private fun newStore(client: WorkoutHealthClient?): WorkoutStore {
        val dir = Files.createTempDirectory("hearth-health-sync-diag").toFile()
        val file = File(dir, "training.json")
        return WorkoutStore(
            file = LocalLog(file),
            healthClient = client,
            now = { now },
        ).apply {
            finishSetup(
                TrainingSetup(
                    goal = TrainingGoal.balanced,
                    days = 3,
                    minutes = 45,
                    gym = Gym.starters.first(),
                    startWithSuggestions = true,
                ),
            )
        }
    }

    private fun sampleWorkout(): HealthWorkout = HealthWorkout(
        id = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        title = "Morning Run",
        activity = HealthWorkout.Activity.run,
        source = "Pixel Watch",
        startedAt = now.minusSeconds(7200),
        endedAt = now.minusSeconds(5400),
        duration = 1800.0,
        distanceMeters = 5200.0,
        kilocalories = 340.0,
        elevationGainMeters = 45.0,
    )

    private class FakeDiagnosticHealthClient(
        var availabilityState: HealthConnectAvailability = HealthConnectAvailability.Available,
        var availabilityDetail: String? = null,
        var granted: Set<String> = emptySet(),
        var requested: Set<String> = setOf("android.permission.health.READ_EXERCISE"),
        var missingLabels: List<String> = emptyList(),
        var historyMissing: Boolean = false,
        var promptResult: WorkoutReadPrompt = WorkoutReadPrompt.unnecessary,
        var records: List<HealthWorkout> = emptyList(),
        var throwOnWorkouts: Throwable? = null,
        var throwOnAuthorize: Throwable? = null,
    ) : WorkoutHealthClient {
        var workoutsReadCount: Int = 0
            private set

        override val available: Boolean
            get() = availabilityState == HealthConnectAvailability.Available

        override val earliestReadDate: Instant?
            get() = if (records.isEmpty()) null else records.minOf { it.startedAt }

        override fun sdkAvailability(): HealthConnectAvailability = availabilityState

        override fun sdkAvailabilityDetail(): String? = availabilityDetail

        override suspend fun inspectDiagnostics(includeMetrics: Boolean): HealthConnectDiagnostics {
            if (availabilityState != HealthConnectAvailability.Available) {
                val kind = when (availabilityState) {
                    HealthConnectAvailability.UpdateRequired -> HealthConnectFailureKind.UpdateRequired
                    HealthConnectAvailability.NotInstalled -> HealthConnectFailureKind.NotInstalled
                    HealthConnectAvailability.Error -> HealthConnectFailureKind.ReadError
                    HealthConnectAvailability.Available -> null
                }
                val reason = kind?.let { formatHealthConnectFailure(it, detail = availabilityDetail) }
                return HealthConnectDiagnostics(
                    availability = availabilityState,
                    failureKind = kind,
                    failureDetail = availabilityDetail,
                    inlineReason = reason,
                )
            }
            val kind = when {
                missingLabels.isNotEmpty() -> HealthConnectFailureKind.PermissionMissing
                historyMissing -> HealthConnectFailureKind.HistoryPermissionMissing
                else -> null
            }
            val reason = kind?.let { formatHealthConnectFailure(it, missingLabels = missingLabels) }
            return HealthConnectDiagnostics(
                availability = HealthConnectAvailability.Available,
                grantedPermissions = granted,
                requestedPermissions = requested,
                missingPermissionLabels = missingLabels,
                historyPermissionMissing = historyMissing,
                failureKind = kind,
                inlineReason = reason,
            )
        }

        override suspend fun workoutReadPrompt(): WorkoutReadPrompt = promptResult

        override suspend fun authorize(includeMetrics: Boolean) {
            throwOnAuthorize?.let { throw it }
        }

        override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> {
            workoutsReadCount += 1
            throwOnWorkouts?.let { throw it }
            return records
        }
    }

    @Test
    fun refreshStatusOnResumeReReadsPermissionsAndImportsWorkoutsAfterExternalGrant() = runBlocking {
        val client = FakeDiagnosticHealthClient(
            availabilityState = HealthConnectAvailability.Available,
            granted = emptySet(),
            missingLabels = listOf("Workouts"),
            promptResult = WorkoutReadPrompt.needed,
            records = listOf(sampleWorkout()),
        )
        val store = newStore(client)
        assertFalse(store.log.health?.importWorkouts == true)

        // Initial resume before external OS grant: surfaces PermissionMissing naming Workouts
        store.health.refreshStatusOnResume(store)
        assertEquals(0, store.health.workouts.size)
        assertEquals(HealthConnectFailureKind.PermissionMissing, store.health.diagnostics.failureKind)
        assertTrue(store.health.diagnostics.inlineReason.orEmpty().contains("Workouts"))

        // User grants READ_EXERCISE externally in Android Settings -> next resume reads immediately
        client.granted = setOf("android.permission.health.READ_EXERCISE")
        client.missingLabels = emptyList()
        client.promptResult = WorkoutReadPrompt.unnecessary

        store.health.refreshStatusOnResume(store)
        assertEquals(1, client.workoutsReadCount)
        assertEquals(1, store.health.workouts.size)
        assertEquals(45.0, store.health.workouts.single().elevationGainMeters)
        assertNull(store.health.diagnostics.failureKind)
        assertNull(store.health.readingIssue)
    }

    @Test
    fun revokingReadExerciseProducesPermissionMissingNamingWorkouts() = runBlocking {
        val client = FakeDiagnosticHealthClient(
            availabilityState = HealthConnectAvailability.Available,
            granted = setOf("android.permission.health.READ_EXERCISE"),
            records = listOf(sampleWorkout()),
        )
        val store = newStore(client)
        store.health.set(HealthScope.read, enabled = true, store = store)
        assertEquals(1, store.health.workouts.size)

        // Revoke READ_EXERCISE
        client.granted = emptySet()
        client.missingLabels = listOf("Workouts")
        client.promptResult = WorkoutReadPrompt.needed

        store.health.refreshStatusOnResume(store)
        assertEquals(0, store.health.workouts.size)
        assertEquals(HealthConnectFailureKind.PermissionMissing, store.health.diagnostics.failureKind)
        val reason = store.health.readingIssue
        assertNotNull(reason)
        assertTrue("Expected reason to name 'Workouts' but was: $reason", reason!!.contains("Workouts"))
    }

    @Test
    fun allFiveFailureKindsProduceExactNonGenericReasons() = runBlocking {
        // 1. NotInstalled
        run {
            val client = FakeDiagnosticHealthClient(
                availabilityState = HealthConnectAvailability.NotInstalled,
            )
            val store = newStore(client)
            store.health.refreshStatusOnResume(store)
            assertEquals(HealthConnectFailureKind.NotInstalled, store.health.diagnostics.failureKind)
            assertTrue(store.health.diagnostics.inlineReason.orEmpty().contains("not installed", ignoreCase = true))
        }

        // 2. UpdateRequired
        run {
            val client = FakeDiagnosticHealthClient(
                availabilityState = HealthConnectAvailability.UpdateRequired,
            )
            val store = newStore(client)
            store.health.refreshStatusOnResume(store)
            assertEquals(HealthConnectFailureKind.UpdateRequired, store.health.diagnostics.failureKind)
            assertTrue(store.health.diagnostics.inlineReason.orEmpty().contains("update required", ignoreCase = true))
        }

        // 3. PermissionMissing naming specific types
        run {
            val client = FakeDiagnosticHealthClient(
                availabilityState = HealthConnectAvailability.Available,
                missingLabels = listOf("Sleep", "HRV (RMSSD)"),
            )
            val store = newStore(client)
            store.health.refreshStatusOnResume(store)
            assertEquals(HealthConnectFailureKind.PermissionMissing, store.health.diagnostics.failureKind)
            val reason = store.health.diagnostics.inlineReason.orEmpty()
            assertTrue(reason.contains("Sleep"))
            assertTrue(reason.contains("HRV (RMSSD)"))
        }

        // 4. HistoryPermissionMissing
        run {
            val client = FakeDiagnosticHealthClient(
                availabilityState = HealthConnectAvailability.Available,
                granted = setOf("android.permission.health.READ_EXERCISE"),
                historyMissing = true,
                records = listOf(sampleWorkout()),
            )
            val store = newStore(client)
            store.health.refreshStatusOnResume(store)
            assertEquals(HealthConnectFailureKind.HistoryPermissionMissing, store.health.diagnostics.failureKind)
            assertTrue(store.health.diagnostics.historyPermissionMissing)
            assertTrue(store.health.diagnostics.inlineReason.orEmpty().contains("30 days", ignoreCase = true))
        }

        // 5. ReadError preserves exact exception class & message (never generic "Unlock your phone")
        run {
            val client = FakeDiagnosticHealthClient(
                availabilityState = HealthConnectAvailability.Available,
                granted = setOf("android.permission.health.READ_EXERCISE"),
                throwOnWorkouts = SecurityException("Read not permitted"),
            )
            val store = newStore(client)
            store.health.refreshStatusOnResume(store)
            assertEquals(HealthConnectFailureKind.ReadError, store.health.diagnostics.failureKind)
            val reason = store.health.readingIssue.orEmpty()
            assertTrue("Expected SecurityException in reason: $reason", reason.contains("SecurityException"))
            assertTrue("Expected 'Read not permitted' in reason: $reason", reason.contains("Read not permitted"))
            assertFalse("Must never show generic lock-screen message: $reason", reason.contains("Unlock your phone", ignoreCase = true))
        }

        // 5b. Remote-style exception preserves exact exception class & message
        run {
            class FakeRemoteException(msg: String) : RuntimeException(msg)
            val (kind, detail) = classifyThrowable(FakeRemoteException("Binder died"))
            assertEquals(HealthConnectFailureKind.ReadError, kind)
            assertTrue(detail.contains("FakeRemoteException"))
            assertTrue(detail.contains("Binder died"))
            assertFalse(detail.contains("Unlock your phone", ignoreCase = true))
        }
    }

    @Test
    fun refreshStatusOnResumeClearsStaleReadingIssueWhenAllPermissionsBecomeGranted() = runBlocking {
        val required = setOf(
            "android.permission.health.READ_EXERCISE",
            "android.permission.health.READ_SLEEP",
        )
        val client = FakeDiagnosticHealthClient(
            availabilityState = HealthConnectAvailability.Available,
            granted = emptySet(),
            requested = required,
            missingLabels = listOf("Workouts", "Sleep"),
            promptResult = WorkoutReadPrompt.needed,
            throwOnAuthorize = HealthConnectReadException(
                kind = HealthConnectFailureKind.PermissionMissing,
                missingPermissionLabels = listOf("Workouts", "Sleep"),
                message = formatMissingPermissionReason(listOf("Workouts", "Sleep")),
            ),
        )
        val store = newStore(client)

        // Prior failed attempt sets readingIssue while importWorkouts stays false
        store.health.set(HealthScope.read, enabled = true, store = store)
        assertNotNull(store.health.readingIssue)
        assertFalse(store.log.health?.importWorkouts == true)

        // User grants all requested permissions in system Health Connect and returns
        client.granted = required
        client.missingLabels = emptyList()
        client.promptResult = WorkoutReadPrompt.unnecessary

        store.health.refreshStatusOnResume(store)
        assertNull(store.health.readingIssue)
        assertNull(store.health.diagnostics.failureKind)
        assertEquals(required, store.health.diagnostics.grantedPermissions)
        assertEquals(required, store.health.diagnostics.requestedPermissions)
    }
}
