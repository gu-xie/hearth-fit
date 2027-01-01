package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.LocalHealthConnectStore
import app.hearthfit.android.platform.RawActivitySampleDto
import app.hearthfit.core.DayPlanKind
import app.hearthfit.core.LocalLog
import app.hearthfit.core.TrainingSyncTransport
import app.hearthfit.core.WorkoutStore
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineReplayDeviceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun replayAndRelayOutageDoNotProduceEitherBanner() = runBlocking {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val day = now.atZone(ZoneId.systemDefault()).toLocalDate()
        val health = LocalHealthConnectStore(folder.root.resolve("health.json"))
        val vaultKey = "ab".repeat(32)
        health.grantPendingAccountVaultUploadConsent(vaultKey)
        health.ingest(
            HealthConnectVaultSyncBatch(
                capturedAtIso = now.toString(),
                rawActivitySamples = listOf(
                    RawActivitySampleDto(
                        originRecordId = "fixture", deviceId = "test", deviceKind = "phone",
                        originatingApp = "test.fixture", metricType = "steps", unit = "count",
                        startTimeIso = now.minusSeconds(60).toString(), endTimeIso = now.toString(), value = 1.0,
                    ),
                ),
            ),
            now,
        )

        val record = TrainingFieldConflictWire(
            conflictId = "plan", entityType = "day_plan_override", entityId = day.toString(),
            fieldName = "kind", conflictKind = "concurrent_field_edit", acceptedRevision = 1,
            acceptedValue = JsonPrimitive("rest"), incomingValue = JsonPrimitive("cardio"),
            acceptedByDeviceId = "ios", incomingByDeviceId = "test", status = "open",
        )
        var offline = true
        var original: String? = null
        var resolved = false
        val vault = object : TrainingSyncTransport, TrainingFieldConflictTransport {
            override suspend fun pushTraining(payloadJson: String): String {
                if (original == null) original = payloadJson
                if (offline) throw UnknownHostException("fixture.invalid")
                check(original == payloadJson)
                val batch = Json.parseToJsonElement(payloadJson).jsonObject.getValue("batch_id").jsonPrimitive
                return """{"batch_id":$batch,"vault_revision":2,"conflicts":[$wire]}"""
            }

            val wire = Json.encodeToString(TrainingFieldConflictWire.serializer(), record)
            override suspend fun pullTraining(sinceRevision: Long): String {
                if (offline) throw VaultOfflineException()
                val open = if (resolved) "" else wire
                return """{"since_revision":$sinceRevision,"current_revision":${if (resolved) 3 else 2},
                    "day_plan_overrides":[{"date":"$day","kind":"rest","revision":1}],"open_conflicts":[$open]}"""
            }

            override suspend fun fetchOpenConflicts() = if (resolved) emptyList() else listOf(record)
            override suspend fun resolveConflict(conflictId: String, choice: VaultChoice): ResolveTrainingConflictResponseWire {
                check(conflictId == record.conflictId && choice == VaultChoice.KeepAccepted)
                resolved = true
                return ResolveTrainingConflictResponseWire(true, 3, record.copy(status = "resolved_keep_accepted"))
            }
        }
        val file = folder.root.resolve("log.json")
        fun controller() = AndroidTrainingSyncController(
            store = WorkoutStore(LocalLog(file), now = { now }),
            queueFile = folder.root.resolve("queue.json"), transport = vault,
            conflictInbox = UnifiedConflictInbox(trainingTransport = vault), scope = this, now = { now },
        )
        check(WorkoutStore(LocalLog(file), now = { now }).selectDayPlan(DayPlanKind.cardio))
        val first = controller()
        try {
            assertTrue(first.syncNow(TrainingSyncTrigger.Launch).isFailure)
            assertTrue(first.pendingMutationCount.value > 0)
            assertEquals(null, first.syncError.value)
            assertEquals(null, first.conflictError.value)
        } finally {
            first.close()
        }
        offline = false
        val replay = controller()
        try {
            replay.syncNow(TrainingSyncTrigger.Reconnect).getOrThrow()
            assertEquals(0, replay.pendingMutationCount.value)
            offline = true
            assertTrue(replay.syncNow(TrainingSyncTrigger.ForegroundResume).isFailure)
            val paused = replay.syncError.value != null
            val conflict = replay.openVaultConflicts.value.isNotEmpty()
            assertTrue("paused=$paused conflict=$conflict", !paused && !conflict)
            assertTrue(resolved)
            assertEquals(DayPlanKind.rest, WorkoutStore(LocalLog(file), now = { now }).log.dayPlanOverride?.kind)
            offline = false
            replay.syncNow(TrainingSyncTrigger.Reconnect).getOrThrow()
            val outcome = health.syncPendingToVault(vaultKey, now) {
                Result.success(VaultHealthUploadAck(acceptedActivity = it.rawActivitySamples.size))
            }.getOrThrow()
            assertEquals(1, outcome.uploadedRecordCount)
            val nextSync = health.syncPendingToVault(vaultKey, now) {
                error("An acknowledged record was queued for upload again")
            }.getOrThrow()
            assertFalse(nextSync.skippedDueToConsent)
            assertEquals(0, nextSync.uploadedRecordCount)
        } finally {
            replay.close()
        }
    }
}
