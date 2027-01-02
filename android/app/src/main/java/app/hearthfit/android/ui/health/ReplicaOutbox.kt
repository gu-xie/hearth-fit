package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.HealthConnectAdapter
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.core.TrainingLog
import app.hearthfit.core.TrainingSyncQueueStore
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.elapsed
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// The upload queues own delivery. A successful POST alone must not make the
// pending row disappear while the vault is still materializing the change.
private fun CanonicalReplica.add(workout: V1Workout) {
    val source = workout.sources.single()
    enqueue(source.ecosystem, source.origin_record_id, workout.start_ms, Json.encodeToString(workout))
}

private fun CanonicalReplica.remove(ecosystem: String, id: String) {
    db.execSQL("DELETE FROM outbox WHERE ecosystem=? AND origin_id=?", arrayOf(ecosystem, id))
}

internal fun CanonicalReplica.pendingTraining(queue: TrainingSyncQueueStore, log: TrainingLog, device: String): Boolean {
    val keys = queue.pendingEntityKeys().filter { it.startsWith("workout:") }.map { it.substringAfter(':') }.toSet()
    if (keys.isEmpty()) return false
    val entries = log.history.filter { it.id.toString() in keys }.associateBy { it.id.toString() }
    transaction {
        for (id in keys) {
            val session = entries[id]
            if (session == null || session.finishedAt == null) {
                remove("hearth_fit", id)
                continue
            }
            val sets = session.completed.mapIndexed { i, set ->
                V1Workout.Set(set.id?.toString() ?: "$id/$i", set.exercise.rawValue, set.actual.reps,
                    (session.plan.gym.unit.convert(set.actual.load, WeightUnit.kg) * 1000).roundToLong())
            }
            add(V1Workout(
                session.startedAt.atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                session.startedAt.toEpochMilli(), requireNotNull(session.finishedAt).toEpochMilli(),
                (session.elapsed * 1000).roundToLong(), session.plan.split.rawValue, "traditional_strength",
                listOf(V1Workout.Source("hearth_fit", id, device, 0)), sets, emptyList(),
                session.review?.effort ?: 5, "pending", null, null, V1Workout.HR(0, null, null, emptyList()),
            ))
        }
    }
    return true
}

internal fun CanonicalReplica.pendingHealth(batch: HealthConnectVaultSyncBatch) = transaction {
    for (w in batch.rawWorkouts) {
        if (w.deleted) {
            remove("health_connect", w.originRecordId)
            continue
        }
        val start = Instant.parse(w.startTimeIso)
        add(V1Workout(
            start.atZone(ZoneId.systemDefault()).toLocalDate().toString(),
            start.toEpochMilli(), Instant.parse(w.endTimeIso).toEpochMilli(), (w.durationSeconds * 1000).roundToLong(),
            w.title, HealthConnectAdapter.mapExerciseType(w.exerciseType).second.name,
            listOf(V1Workout.Source("health_connect", w.originRecordId, w.deviceId, w.sourceRevision)),
            emptyList(), emptyList(), 5, "pending", w.distanceMeters?.times(1000)?.roundToLong(),
            w.activeEnergyKcal?.times(1000)?.roundToLong(),
            V1Workout.HR(0, w.avgHrBpm?.roundToInt(), w.maxHrBpm?.roundToInt(), emptyList()),
        ))
    }
    for (t in batch.tombstones) if (t.recordTypeKey == "exercise_session") remove("health_connect", t.originRecordId)
}
