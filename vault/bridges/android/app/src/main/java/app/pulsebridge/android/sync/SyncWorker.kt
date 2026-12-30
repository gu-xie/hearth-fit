package app.pulsebridge.android.sync

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.pulsebridge.android.crypto.E2eeCrypto
import app.pulsebridge.android.crypto.X25519Keypair
import app.pulsebridge.android.health.HealthConnectBridge
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/**
 * Native Android WorkManager periodic background sync worker (H7).
 * - Uses per-type Health Connect change tokens so EVERY `DeletionChange` preserves its exact
 *   entity_type (`"workout"` vs `"activity_sample"`).
 * - Serializes actual upserted records including `ExerciseRouteResult.Data` GPS points before
 *   marking routes `"complete"`.
 * - Queues ALL `ExerciseRouteResult.ConsentRequired` workouts into `pending_route_queue_json`
 *   (never overwriting earlier pending workouts).
 * - Advances per-type change tokens ONLY after `VaultSyncClient` confirms authenticated v2 delivery.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private data class TypeStream(
        val prefKey: String,
        val entityType: String,
        val recordClass: KClass<out Record>,
    )

    private val streams = listOf(
        TypeStream("hc_token_steps", "activity_sample", StepsRecord::class),
        TypeStream("hc_token_distance", "activity_sample", DistanceRecord::class),
        TypeStream("hc_token_calories", "activity_sample", TotalCaloriesBurnedRecord::class),
        TypeStream("hc_token_hr", "activity_sample", HeartRateRecord::class),
        TypeStream("hc_token_elevation", "activity_sample", ElevationGainedRecord::class),
        TypeStream("hc_token_workouts", "workout", ExerciseSessionRecord::class),
    )

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null)
        val deviceToken = prefs.getString("device_token", null)
        val vaultUrl = prefs.getString("vault_url", null)
        val vaultPubHex = prefs.getString("vault_pubkey_hex", null)
        val privHex = prefs.getString("device_privkey_hex", null)
        if (deviceId.isNullOrBlank() || deviceToken.isNullOrBlank() || vaultUrl.isNullOrBlank() ||
            vaultPubHex.isNullOrBlank() || privHex.isNullOrBlank()
        ) {
            return Result.failure()
        }

        val status = HealthConnectClient.getSdkStatus(applicationContext)
        if (status != HealthConnectClient.SDK_AVAILABLE) {
            return Result.retry()
        }

        return try {
            val hcClient = HealthConnectClient.getOrCreate(applicationContext)
            val bridge = HealthConnectBridge(hcClient)

            val activitySamples = JSONArray()
            val workouts = JSONArray()
            val deletions = JSONArray()
            val nextTokens = mutableMapOf<String, String>()
            val newPendingRoutes = mutableListOf<Pair<String, String>>()

            for (stream in streams) {
                val existingToken = prefs.getString(stream.prefKey, null)
                val typeSet = setOf(stream.recordClass)
                val token = existingToken ?: bridge.requestBootstrapToken(typeSet)
                val delta = bridge.pullDelta(token, typeSet)
                nextTokens[stream.prefKey] = delta.nextToken

                for (delId in delta.deletedIds) {
                    deletions.put(
                        JSONObject()
                            .put("entity_type", stream.entityType)
                            .put("origin_record_id", delId),
                    )
                }

                for (rec in delta.upsertedRecords) {
                    val originId = rec.metadata.id
                    val devName = rec.metadata.device?.model?.ifBlank { null } ?: "fitbit_air"
                    when (rec) {
                        is StepsRecord -> {
                            activitySamples.put(
                                JSONObject()
                                    .put("origin_record_id", originId)
                                    .put("device_id", devName)
                                    .put("device_tier", "watch")
                                    .put("metric_type", "steps")
                                    .put("start_time", rec.startTime.toString())
                                    .put("end_time", rec.endTime.toString())
                                    .put("start_zone_offset_sec", rec.startZoneOffset?.totalSeconds ?: 0)
                                    .put("end_zone_offset_sec", rec.endZoneOffset?.totalSeconds ?: 0)
                                    .put("int_value", rec.count)
                                    .put("recording_method", "automatically_recorded")
                                    .put("source_revision", 1),
                            )
                        }
                        is DistanceRecord -> {
                            activitySamples.put(
                                JSONObject()
                                    .put("origin_record_id", originId)
                                    .put("device_id", devName)
                                    .put("device_tier", "watch")
                                    .put("metric_type", "distance_walk_run_m")
                                    .put("start_time", rec.startTime.toString())
                                    .put("end_time", rec.endTime.toString())
                                    .put("start_zone_offset_sec", rec.startZoneOffset?.totalSeconds ?: 0)
                                    .put("end_zone_offset_sec", rec.endZoneOffset?.totalSeconds ?: 0)
                                    .put("real_value", rec.distance.inMeters)
                                    .put("recording_method", "automatically_recorded")
                                    .put("source_revision", 1),
                            )
                        }
                        is TotalCaloriesBurnedRecord -> {
                            activitySamples.put(
                                JSONObject()
                                    .put("origin_record_id", originId)
                                    .put("device_id", devName)
                                    .put("device_tier", "watch")
                                    .put("metric_type", "total_calories_kcal")
                                    .put("start_time", rec.startTime.toString())
                                    .put("end_time", rec.endTime.toString())
                                    .put("start_zone_offset_sec", rec.startZoneOffset?.totalSeconds ?: 0)
                                    .put("end_zone_offset_sec", rec.endZoneOffset?.totalSeconds ?: 0)
                                    .put("real_value", rec.energy.inKilocalories)
                                    .put("recording_method", "automatically_recorded")
                                    .put("source_revision", 1),
                            )
                        }
                        is HeartRateRecord -> {
                            for ((idx, sample) in rec.samples.withIndex()) {
                                activitySamples.put(
                                    JSONObject()
                                        .put("origin_record_id", "$originId:$idx")
                                        .put("device_id", devName)
                                        .put("device_tier", "watch")
                                        .put("metric_type", "heart_rate_bpm")
                                        .put("start_time", sample.time.toString())
                                        .put("end_time", sample.time.toString())
                                        .put("start_zone_offset_sec", rec.startZoneOffset?.totalSeconds ?: 0)
                                        .put("end_zone_offset_sec", rec.endZoneOffset?.totalSeconds ?: 0)
                                        .put("real_value", sample.beatsPerMinute.toDouble())
                                        .put("recording_method", "automatically_recorded")
                                        .put("source_revision", 1),
                                )
                            }
                        }
                        is ExerciseSessionRecord -> {
                            val durSec = Duration.between(rec.startTime, rec.endTime).seconds.coerceAtLeast(1)
                            val title = rec.title?.ifBlank { null } ?: "Workout"
                            val gpsPoints = JSONArray()
                            val routeStatus = when (val rr = rec.exerciseRouteResult) {
                                is ExerciseRouteResult.Data -> {
                                    for (loc in rr.exerciseRoute.route) {
                                        val offsetSec = Duration.between(rec.startTime, loc.time).toMillis() / 1000.0
                                        gpsPoints.put(
                                            JSONObject()
                                                .put("offset_sec", offsetSec.coerceAtLeast(0.0))
                                                .put("lat", loc.latitude)
                                                .put("lon", loc.longitude)
                                                .put("alt_m", loc.altitude?.inMeters),
                                        )
                                    }
                                    if (gpsPoints.length() > 0) "complete" else "none"
                                }
                                is ExerciseRouteResult.ConsentRequired -> {
                                    newPendingRoutes += originId to title
                                    "pending_foreground_consent"
                                }
                                else -> "none"
                            }
                            workouts.put(
                                JSONObject()
                                    .put("origin_record_id", originId)
                                    .put("device_id", devName)
                                    .put("raw_activity_type", "EXERCISE_TYPE_${rec.exerciseType}")
                                    .put("is_indoor", false)
                                    .put("title", title)
                                    .put("start_time", rec.startTime.toString())
                                    .put("end_time", rec.endTime.toString())
                                    .put("start_zone_offset_sec", rec.startZoneOffset?.totalSeconds ?: 0)
                                    .put("end_zone_offset_sec", rec.endZoneOffset?.totalSeconds ?: 0)
                                    .put("elapsed_duration_sec", durSec)
                                    .put("active_duration_sec", durSec)
                                    .put("route_status", routeStatus)
                                    .put("route_revision", if (routeStatus == "complete") 1 else 0)
                                    .put("gps_points", gpsPoints)
                                    .put("source_revision", 1),
                            )
                        }
                    }
                }
            }

            val pushPayload = JSONObject()
                .put("batch_id", "and-${UUID.randomUUID()}")
                .put("pushed_at", Instant.now().toString())
                .put("activity_samples", activitySamples)
                .put("workouts", workouts)
                .put("deletions", deletions)
                .toString()

            val priv = X25519PrivateKeyParameters(E2eeCrypto.hexDecode(privHex), 0)
            val creds = VaultCredentials(
                baseUrl = vaultUrl,
                deviceId = deviceId,
                deviceToken = deviceToken,
                vaultPubkeyHex = vaultPubHex,
                keypair = X25519Keypair(priv, priv.generatePublicKey()),
            )
            when (VaultSyncClient().postEncrypted(creds, "/api/v1/sync/push", pushPayload)) {
                is SyncCallOutcome.Ok -> {
                    // Atomically commit BOTH per-type change tokens AND pending routes in one locked commit();
                    // if disk persistence fails, retry rather than advancing tokens past unpersisted routes!
                    val committed = PendingRouteQueue.commitTokensAndEnqueue(
                        applicationContext,
                        nextTokens,
                        newPendingRoutes,
                    )
                    if (committed) Result.success() else Result.retry()
                }
                is SyncCallOutcome.DeviceRevoked -> Result.failure()
                is SyncCallOutcome.VaultOffline, is SyncCallOutcome.Error -> Result.retry()
            }
        } catch (_: SecurityException) {
            Result.failure()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "pulsebridge_periodic_sync"
        const val PREFS_NAME = "pulsebridge_sync_prefs"
        const val PENDING_ROUTE_QUEUE_KEY = "pending_route_queue_json"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }
    }
}
