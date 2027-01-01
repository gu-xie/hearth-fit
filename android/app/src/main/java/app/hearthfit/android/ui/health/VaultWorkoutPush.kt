package app.hearthfit.android.ui.health

import androidx.health.connect.client.records.ExerciseSessionRecord
import app.hearthfit.android.platform.HealthConnectAdapter
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.RawWorkoutDto
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The canonical health ingest intentionally ignores workouts. The reconcile route owns
// workout origin IDs, tombstones and cross-platform winner selection.
internal const val VAULT_WORKOUT_PUSH_PATH = "/api/v1/sync/push"

private fun RawWorkoutDto.rawActivity(): String = when (exerciseType) {
    ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "running_treadmill"
    ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "cycling_stationary"
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "swimming_pool"
    ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "swimming_open_water"
    ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
    ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "weightlifting"
    ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> "functional_strength_training"
    ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING,
    ExerciseSessionRecord.EXERCISE_TYPE_BOOT_CAMP -> "hiit"
    ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING,
    ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE -> "exercise_type_stair_climbing"
    ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING -> "flexibility"
    ExerciseSessionRecord.EXERCISE_TYPE_PILATES -> "pilates"
    else -> HealthConnectAdapter.mapExerciseType(exerciseType).first.lowercase()
}

internal fun HealthConnectVaultSyncBatch.workoutPush(batchId: String): String? {
    val deletions = tombstones.filter { it.recordTypeKey == "exercise_session" }.map { it.originRecordId } +
        rawWorkouts.filter { it.deleted }.map { it.originRecordId }
    if (rawWorkouts.isEmpty() && deletions.isEmpty()) return null
    return buildJsonObject {
        put("batch_id", batchId)
        put("pushed_at", capturedAtIso)
        put("deletions", buildJsonArray {
            for (id in deletions.distinct()) add(buildJsonObject {
                put("entity_type", "workout")
                put("origin_record_id", id)
            })
        })
        put("workouts", buildJsonArray {
            for (workout in rawWorkouts) with(workout) {
                if (!deleted) add(buildJsonObject {
                    put("origin_record_id", originRecordId)
                    put("device_id", deviceId)
                    put("device_kind", deviceKind)
                    put("originating_app", originatingApp)
                    put("raw_activity_type", rawActivity())
                    put("title", title)
                    put("start_time", startTimeIso)
                    put("end_time", endTimeIso)
                    put("start_zone_offset_sec", startZoneOffset?.let { ZoneOffset.of(it).totalSeconds } ?: 0)
                    put("end_zone_offset_sec", endZoneOffset?.let { ZoneOffset.of(it).totalSeconds } ?: 0)
                    put("elapsed_duration_sec", durationSeconds.toLong())
                    put("active_duration_sec", durationSeconds.toLong())
                    put("reported_distance_m", JsonPrimitive(distanceMeters))
                    put("active_calories_kcal", JsonPrimitive(activeEnergyKcal))
                    put("total_calories_kcal", JsonPrimitive(totalEnergyKcal))
                    put("avg_hr_bpm", JsonPrimitive(avgHrBpm))
                    put("max_hr_bpm", JsonPrimitive(maxHrBpm))
                    put("elevation_gain_m", JsonPrimitive(elevationGainMeters))
                    put("route_status", "none")
                    put("source_revision", sourceRevision.coerceAtLeast(1))
                })
            }
        })
    }.toString()
}
