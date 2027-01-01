package app.hearthfit.android.platform

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.CyclingPedalingCadenceRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsCadenceRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectTypeStatus
import app.hearthfit.core.HealthConnectTypeSummary
import app.hearthfit.core.classifyThrowable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

private const val HC_READSET_LOG_TAG = "HearthFitHealthConnect"
private const val MAX_BACKFILL_PAGES = 20
private const val MAX_CHANGES_PAGES = 20

/**
 * Runtime Health Connect feature-flag availability matrix.
 * `activityIntensity` is `false` on `connect-client:1.1.0-beta01` (added in 1.2.0-alpha01).
 */
data class HealthConnectFeatureSupport(
    val skinTemperature: Boolean = false,
    val history: Boolean = false,
    val background: Boolean = false,
    val activityIntensity: Boolean = false,
)

enum class HealthConnectFeatureFlag {
    None,
    SkinTemperature,
    ActivityIntensity,
    History,
    Background,
}

data class HealthConnectReadTypeSpec(
    val typeKey: String,
    val displayName: String,
    val permission: String,
    val recordClass: KClass<out Record>?,
    val featureFlag: HealthConnectFeatureFlag = HealthConnectFeatureFlag.None,
    val requiresForegroundConsent: Boolean = false,
) {
    fun isFeatureAvailable(support: HealthConnectFeatureSupport): Boolean = when (featureFlag) {
        HealthConnectFeatureFlag.None -> true
        HealthConnectFeatureFlag.SkinTemperature -> support.skinTemperature
        HealthConnectFeatureFlag.ActivityIntensity -> support.activityIntensity
        HealthConnectFeatureFlag.History -> support.history
        HealthConnectFeatureFlag.Background -> support.background
    }
}

/**
 * Canonical 26-permission Bevel-parity Health Connect read set (Issue #68 / §7.1).
 *
 * Security & privacy invariants:
 * - Strictly read-only: ZERO `WRITE_*` permissions.
 * - ZERO deferred v1.1 permissions (no nutrition, hydration, caffeine, blood glucose, height,
 *   body water, bone mass, BMR, mindfulness, cycle/reproductive, planned exercise, wheelchair,
 *   or clinical/medical records).
 * - `READ_EXERCISE_ROUTES` is in [MANIFEST_READ_PERMISSIONS] / [ALL_26_READ_PERMISSIONS] for
 *   manifest parity, but NEVER included in [bulkRequestPermissions] — routes stay strictly
 *   behind foreground per-session `ExerciseRouteRequestContract()` consent.
 */
object HealthConnectReadSet {
    val READ_EXERCISE: String = HealthPermission.getReadPermission(ExerciseSessionRecord::class)
    val READ_ACTIVE_CALORIES_BURNED: String =
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)
    val READ_HEART_RATE: String = HealthPermission.getReadPermission(HeartRateRecord::class)
    val READ_DISTANCE: String = HealthPermission.getReadPermission(DistanceRecord::class)
    val READ_STEPS: String = HealthPermission.getReadPermission(StepsRecord::class)
    val READ_TOTAL_CALORIES_BURNED: String =
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class)
    val READ_ELEVATION_GAINED: String =
        HealthPermission.getReadPermission(ElevationGainedRecord::class)
    val READ_FLOORS_CLIMBED: String =
        HealthPermission.getReadPermission(FloorsClimbedRecord::class)
    val READ_SPEED: String = HealthPermission.getReadPermission(SpeedRecord::class)
    val READ_POWER: String = HealthPermission.getReadPermission(PowerRecord::class)
    const val READ_ACTIVITY_INTENSITY: String = "android.permission.health.READ_ACTIVITY_INTENSITY"

    val READ_SLEEP: String = HealthPermission.getReadPermission(SleepSessionRecord::class)
    val READ_HEART_RATE_VARIABILITY: String =
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class)
    val READ_RESTING_HEART_RATE: String =
        HealthPermission.getReadPermission(RestingHeartRateRecord::class)
    val READ_RESPIRATORY_RATE: String =
        HealthPermission.getReadPermission(RespiratoryRateRecord::class)
    val READ_OXYGEN_SATURATION: String =
        HealthPermission.getReadPermission(OxygenSaturationRecord::class)
    val READ_SKIN_TEMPERATURE: String =
        HealthPermission.getReadPermission(SkinTemperatureRecord::class)
    val READ_BODY_TEMPERATURE: String =
        HealthPermission.getReadPermission(BodyTemperatureRecord::class)
    val READ_VO2_MAX: String = HealthPermission.getReadPermission(Vo2MaxRecord::class)

    val READ_WEIGHT: String = HealthPermission.getReadPermission(WeightRecord::class)
    val READ_BODY_FAT: String = HealthPermission.getReadPermission(BodyFatRecord::class)
    val READ_LEAN_BODY_MASS: String =
        HealthPermission.getReadPermission(LeanBodyMassRecord::class)
    val READ_BLOOD_PRESSURE: String =
        HealthPermission.getReadPermission(BloodPressureRecord::class)

    /** Exercise routes require explicit foreground per-session consent (`ExerciseRouteRequestContract`). */
    const val READ_EXERCISE_ROUTES: String = "android.permission.health.READ_EXERCISE_ROUTES"

    val READ_HEALTH_DATA_HISTORY: String = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
    val READ_HEALTH_DATA_IN_BACKGROUND: String =
        HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

    /** All 23 data-type read permissions (excludes route foreground consent, history, background). */
    val DATA_READ_PERMISSIONS: Set<String> = linkedSetOf(
        READ_EXERCISE,
        READ_ACTIVE_CALORIES_BURNED,
        READ_HEART_RATE,
        READ_DISTANCE,
        READ_STEPS,
        READ_TOTAL_CALORIES_BURNED,
        READ_ELEVATION_GAINED,
        READ_FLOORS_CLIMBED,
        READ_SPEED,
        READ_POWER,
        READ_ACTIVITY_INTENSITY,
        READ_SLEEP,
        READ_HEART_RATE_VARIABILITY,
        READ_RESTING_HEART_RATE,
        READ_RESPIRATORY_RATE,
        READ_OXYGEN_SATURATION,
        READ_SKIN_TEMPERATURE,
        READ_BODY_TEMPERATURE,
        READ_VO2_MAX,
        READ_WEIGHT,
        READ_BODY_FAT,
        READ_LEAN_BODY_MASS,
        READ_BLOOD_PRESSURE,
    )

    /** Exact 26 read-only Health Connect permissions declared in AndroidManifest.xml. */
    val ALL_26_READ_PERMISSIONS: Set<String> = linkedSetOf<String>().apply {
        addAll(DATA_READ_PERMISSIONS)
        add(READ_EXERCISE_ROUTES)
        add(READ_HEALTH_DATA_HISTORY)
        add(READ_HEALTH_DATA_IN_BACKGROUND)
    }

    /** Alias matching Issue #68 manifest audit terminology. */
    val MANIFEST_READ_PERMISSIONS: Set<String> = ALL_26_READ_PERMISSIONS

    /**
     * Exact permissions requested via `PermissionController` bulk prompt.
     * Excludes `READ_EXERCISE_ROUTES` (foreground per-session consent only) and any
     * feature-flagged permissions unsupported by the current device/SDK.
     */
    fun bulkRequestPermissions(featureSupport: HealthConnectFeatureSupport): Set<String> =
        linkedSetOf<String>().apply {
            add(READ_EXERCISE)
            add(READ_ACTIVE_CALORIES_BURNED)
            add(READ_HEART_RATE)
            add(READ_DISTANCE)
            add(READ_STEPS)
            add(READ_TOTAL_CALORIES_BURNED)
            add(READ_ELEVATION_GAINED)
            add(READ_FLOORS_CLIMBED)
            add(READ_SPEED)
            add(READ_POWER)
            if (featureSupport.activityIntensity) add(READ_ACTIVITY_INTENSITY)
            add(READ_SLEEP)
            add(READ_HEART_RATE_VARIABILITY)
            add(READ_RESTING_HEART_RATE)
            add(READ_RESPIRATORY_RATE)
            add(READ_OXYGEN_SATURATION)
            if (featureSupport.skinTemperature) add(READ_SKIN_TEMPERATURE)
            add(READ_BODY_TEMPERATURE)
            add(READ_VO2_MAX)
            add(READ_WEIGHT)
            add(READ_BODY_FAT)
            add(READ_LEAN_BODY_MASS)
            add(READ_BLOOD_PRESSURE)
            if (featureSupport.history) add(READ_HEALTH_DATA_HISTORY)
            if (featureSupport.background) add(READ_HEALTH_DATA_IN_BACKGROUND)
        }

    /**
     * Returns feature-flagged permission names unavailable on this device/SDK so callers can
     * log them strictly by permission name (zero health values).
     */
    fun unavailableFeaturePermissions(featureSupport: HealthConnectFeatureSupport): List<String> =
        buildList {
            if (!featureSupport.skinTemperature) add(READ_SKIN_TEMPERATURE)
            if (!featureSupport.activityIntensity) add(READ_ACTIVITY_INTENSITY)
            if (!featureSupport.history) add(READ_HEALTH_DATA_HISTORY)
            if (!featureSupport.background) add(READ_HEALTH_DATA_IN_BACKGROUND)
        }

    /** Complete ship-list reader specs for Phase A incremental sync and Debug Data Summary. */
    val SHIP_LIST_TYPES: List<HealthConnectReadTypeSpec> = listOf(
        HealthConnectReadTypeSpec("exercise_session", "Workouts", READ_EXERCISE, ExerciseSessionRecord::class),
        HealthConnectReadTypeSpec("sleep_session", "Sleep", READ_SLEEP, SleepSessionRecord::class),
        HealthConnectReadTypeSpec("heart_rate", "Heart rate", READ_HEART_RATE, HeartRateRecord::class),
        HealthConnectReadTypeSpec("hrv_rmssd", "HRV (RMSSD)", READ_HEART_RATE_VARIABILITY, HeartRateVariabilityRmssdRecord::class),
        HealthConnectReadTypeSpec("resting_heart_rate", "Resting heart rate", READ_RESTING_HEART_RATE, RestingHeartRateRecord::class),
        HealthConnectReadTypeSpec("respiratory_rate", "Respiratory rate", READ_RESPIRATORY_RATE, RespiratoryRateRecord::class),
        HealthConnectReadTypeSpec("oxygen_saturation", "Blood oxygen (SpO2)", READ_OXYGEN_SATURATION, OxygenSaturationRecord::class),
        HealthConnectReadTypeSpec("skin_temperature", "Skin temperature", READ_SKIN_TEMPERATURE, SkinTemperatureRecord::class, HealthConnectFeatureFlag.SkinTemperature),
        HealthConnectReadTypeSpec("body_temperature", "Body temperature", READ_BODY_TEMPERATURE, BodyTemperatureRecord::class),
        HealthConnectReadTypeSpec("vo2_max", "VO2 max", READ_VO2_MAX, Vo2MaxRecord::class),
        HealthConnectReadTypeSpec("steps", "Steps", READ_STEPS, StepsRecord::class),
        HealthConnectReadTypeSpec("active_calories", "Active calories", READ_ACTIVE_CALORIES_BURNED, ActiveCaloriesBurnedRecord::class),
        HealthConnectReadTypeSpec("total_calories", "Total calories", READ_TOTAL_CALORIES_BURNED, TotalCaloriesBurnedRecord::class),
        HealthConnectReadTypeSpec("distance", "Distance", READ_DISTANCE, DistanceRecord::class),
        HealthConnectReadTypeSpec("elevation_gained", "Elevation gained", READ_ELEVATION_GAINED, ElevationGainedRecord::class),
        HealthConnectReadTypeSpec("floors_climbed", "Floors climbed", READ_FLOORS_CLIMBED, FloorsClimbedRecord::class),
        HealthConnectReadTypeSpec("speed", "Speed", READ_SPEED, SpeedRecord::class),
        HealthConnectReadTypeSpec("power", "Power", READ_POWER, PowerRecord::class),
        HealthConnectReadTypeSpec("cycling_cadence", "Cycling cadence", READ_EXERCISE, CyclingPedalingCadenceRecord::class),
        HealthConnectReadTypeSpec("steps_cadence", "Steps cadence", READ_STEPS, StepsCadenceRecord::class),
        HealthConnectReadTypeSpec("activity_intensity", "Activity intensity", READ_ACTIVITY_INTENSITY, null, HealthConnectFeatureFlag.ActivityIntensity),
        HealthConnectReadTypeSpec("weight", "Weight", READ_WEIGHT, WeightRecord::class),
        HealthConnectReadTypeSpec("body_fat", "Body fat", READ_BODY_FAT, BodyFatRecord::class),
        HealthConnectReadTypeSpec("lean_body_mass", "Lean body mass", READ_LEAN_BODY_MASS, LeanBodyMassRecord::class),
        HealthConnectReadTypeSpec("blood_pressure", "Blood pressure", READ_BLOOD_PRESSURE, BloodPressureRecord::class),
        HealthConnectReadTypeSpec("exercise_routes", "Workout routes (on demand)", READ_EXERCISE_ROUTES, null, requiresForegroundConsent = true),
    )

    fun displayName(permission: String): String = when (permission) {
        READ_EXERCISE -> "Workouts"
        READ_ACTIVE_CALORIES_BURNED -> "Active calories"
        READ_HEART_RATE -> "Heart rate"
        READ_DISTANCE -> "Distance"
        READ_STEPS -> "Steps"
        READ_TOTAL_CALORIES_BURNED -> "Total calories"
        READ_ELEVATION_GAINED -> "Elevation gained"
        READ_FLOORS_CLIMBED -> "Floors climbed"
        READ_SPEED -> "Speed"
        READ_POWER -> "Power"
        READ_ACTIVITY_INTENSITY -> "Activity intensity"
        READ_SLEEP -> "Sleep"
        READ_HEART_RATE_VARIABILITY -> "HRV (RMSSD)"
        READ_RESTING_HEART_RATE -> "Resting heart rate"
        READ_RESPIRATORY_RATE -> "Respiratory rate"
        READ_OXYGEN_SATURATION -> "Blood oxygen (SpO2)"
        READ_SKIN_TEMPERATURE -> "Skin temperature"
        READ_BODY_TEMPERATURE -> "Body temperature"
        READ_VO2_MAX -> "VO2 max"
        READ_WEIGHT -> "Weight"
        READ_BODY_FAT -> "Body fat"
        READ_LEAN_BODY_MASS -> "Lean body mass"
        READ_BLOOD_PRESSURE -> "Blood pressure"
        READ_EXERCISE_ROUTES -> "Workout routes"
        READ_HEALTH_DATA_HISTORY -> "History older than 30 days"
        READ_HEALTH_DATA_IN_BACKGROUND -> "Background read"
        else -> permission.substringAfterLast('.')
    }
}

/**
 * No-backup persistent store for Health Connect incremental change tokens (`getChangesToken`).
 * Stored strictly under `context.noBackupFilesDir` per §12 privacy rule 4.
 */
class HealthConnectChangeTokenStore(
    private val file: File,
) {
    constructor(context: Context) : this(
        File(context.applicationContext.noBackupFilesDir, "hearthfit/hc-change-tokens-v1.json"),
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    fun load(typeKey: String): String? = synchronized(lock) {
        readMapLocked()[typeKey]?.takeIf { it.isNotBlank() }
    }

    fun save(typeKey: String, token: String) = synchronized(lock) {
        val current = readMapLocked().toMutableMap()
        current[typeKey] = token
        writeMapLocked(current)
    }

    fun clear(typeKey: String) = synchronized(lock) {
        val current = readMapLocked().toMutableMap()
        if (current.remove(typeKey) != null) {
            writeMapLocked(current)
        }
    }

    fun clearAll() = synchronized(lock) {
        if (file.exists()) {
            file.delete()
        }
    }

    fun cardioBackfillVersion(): Int = synchronized(lock) {
        readMapLocked()[CARDIO_BACKFILL_VERSION_KEY]?.toIntOrNull() ?: 0
    }

    /**
     * Clears incremental change tokens ONCE for workout/calories/HR/distance types when
     * upgrading from a pre-backfill token store so already-imported Health Connect workouts
     * are re-read on the next sync without manual re-import. Idempotent once stamped.
     */
    fun prepareOneTimeCardioBackfillIfNeeded(): Boolean = synchronized(lock) {
        val current = readMapLocked().toMutableMap()
        val version = current[CARDIO_BACKFILL_VERSION_KEY]?.toIntOrNull() ?: 0
        if (version >= CURRENT_CARDIO_BACKFILL_VERSION) {
            return@synchronized false
        }
        var changed = false
        for (key in CARDIO_BACKFILL_TYPE_KEYS) {
            if (current.remove(key) != null) {
                changed = true
            }
        }
        if (changed) {
            writeMapLocked(current)
        }
        true
    }

    fun markCardioBackfillComplete() = synchronized(lock) {
        val current = readMapLocked().toMutableMap()
        current[CARDIO_BACKFILL_VERSION_KEY] = CURRENT_CARDIO_BACKFILL_VERSION.toString()
        writeMapLocked(current)
    }

    companion object {
        const val CURRENT_CARDIO_BACKFILL_VERSION: Int = 1
        private const val CARDIO_BACKFILL_VERSION_KEY: String = "__cardio_backfill_version"
        val CARDIO_BACKFILL_TYPE_KEYS: Set<String> = setOf(
            "exercise_session",
            "active_calories",
            "total_calories",
            "heart_rate",
            "distance",
        )
    }

    private fun readMapLocked(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, String>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyMap())
    }

    private fun writeMapLocked(tokens: Map<String, String>) {
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(tokens), Charsets.UTF_8)
    }
}

data class HealthConnectIncrementalSyncResult(
    val batch: HealthConnectVaultSyncBatch,
    val summaries: List<HealthConnectTypeSummary>,
    val historyLimited: Boolean,
    val windowStart: Instant,
    val windowEnd: Instant,
)

/**
 * Strictly read-only, per-type independent incremental reader across all 26 Health Connect
 * ship-list permissions. Never calls `insertRecords`, `updateRecords`, or `deleteRecords`,
 * never logs health values (counts and type names only), and never reads exercise routes
 * before foreground per-session consent.
 */
class HealthConnectIncrementalReader(
    private val client: HealthConnectClient,
    private val tokenStore: HealthConnectChangeTokenStore,
    private val sourceLabelResolver: (String) -> String,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    internal fun historySource(): HealthHistorySource = object : HealthHistorySource {
        override suspend fun begin(type: HealthConnectReadTypeSpec, start: Instant, end: Instant): HistoryCursor {
            val recordType = requireNotNull(type.recordClass)
            val changes = client.getChangesToken(ChangesTokenRequest(setOf(recordType)))
            val oldest = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageSize = 1,
                ),
            ).records.firstOrNull()
            val first = (oldest?.let { recordLocalDate(it, zoneId) } ?: end.atZone(zoneId).toLocalDate()).toEpochDay()
            return HistoryCursor(start.toEpochMilli(), end.toEpochMilli(), first, first, changes, scanned = oldest == null)
        }

        override suspend fun read(
            type: HealthConnectReadTypeSpec,
            cursor: HistoryCursor,
            limited: Boolean,
        ): HistoryPage? {
            val records: List<Record>
            val next: HistoryCursor
            val more: Boolean
            val deleted = mutableListOf<RawDeletionTombstoneDto>()
            val now = Instant.now()
            if (cursor.scanned) {
                val delta = client.getChanges(cursor.changes)
                if (delta.changesTokenExpired) return null
                records = delta.changes.mapNotNull { change ->
                    when (change) {
                        is UpsertionChange -> change.record
                        is DeletionChange -> {
                            deleted.add(RawDeletionTombstoneDto(
                                originRecordId = change.recordId,
                                recordTypeKey = type.typeKey,
                                deletedAtIso = now.toString(),
                            ))
                            null
                        }
                        else -> null
                    }
                }
                next = cursor.copy(changes = delta.nextChangesToken)
                more = delta.hasMore
            } else {
                val page = try {
                    client.readRecords(
                        ReadRecordsRequest(
                            recordType = requireNotNull(type.recordClass),
                            timeRangeFilter = TimeRangeFilter.between(
                                Instant.ofEpochMilli(cursor.startMs), Instant.ofEpochMilli(cursor.endMs),
                            ),
                            pageSize = when (type.typeKey) {
                                "heart_rate", "speed", "power", "cycling_cadence" -> 32
                                "sleep_session" -> 40
                                else -> 400
                            },
                            pageToken = cursor.page,
                        ),
                    )
                } catch (error: IllegalArgumentException) {
                    if (cursor.page != null) return null
                    throw error
                }
                records = page.records
                more = page.pageToken != null
                val boundary = records.lastOrNull()?.let { recordLocalDate(it, zoneId)?.toEpochDay() }
                next = cursor.copy(
                    page = page.pageToken,
                    coveredBefore = maxOf(cursor.coveredBefore, boundary ?: cursor.coveredBefore),
                    scanned = !more,
                )
            }
            val sleep = mutableListOf<RawSleepSessionDto>()
            val hrv = mutableListOf<RawHrvSampleDto>()
            val rhr = mutableListOf<RawRhrSampleDto>()
            val vital = mutableListOf<RawVitalSampleDto>()
            val body = mutableListOf<RawBodySampleDto>()
            val activity = mutableListOf<RawActivitySampleDto>()
            val hr = mutableListOf<RawHrSampleDto>()
            val workouts = mutableListOf<RawWorkoutDto>()
            val floor = if (limited) now.minus(Duration.ofDays(30)) else Instant.EPOCH
            for (record in records) {
                if (limited && (recordStart(record) ?: Instant.EPOCH) < floor) continue
                appendCanonicalDto(record, sleep, hrv, rhr, vital, body, activity, hr, workouts)
            }
            val batch = HealthConnectVaultSyncBatch(
                capturedAtIso = now.toString(),
                historyLimited = limited,
                rawSleepSessions = sleep,
                rawHrvSamples = hrv,
                rawRhrSamples = rhr,
                rawVitalSamples = vital,
                rawBodySamples = body,
                rawActivitySamples = activity,
                rawHrSamples = hr,
                rawWorkouts = workouts,
                tombstones = deleted,
            )
            return HistoryPage(batch, next, more)
        }
    }

    suspend fun syncIncremental(
        grantedPermissions: Set<String>,
        featureSupport: HealthConnectFeatureSupport,
        requestedStart: Instant,
        now: Instant = Instant.now(),
    ): HealthConnectIncrementalSyncResult {
        val hasHistory = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY in grantedPermissions
        val window = computeReadWindow(
            requestedStart = requestedStart,
            now = now,
            hasHistoryPermission = hasHistory,
        )

        val unavailable = HealthConnectReadSet.unavailableFeaturePermissions(featureSupport)
        if (unavailable.isNotEmpty()) {
            logInfo("health_connect_unavailable_features permissions=${unavailable.joinToString(",")}")
        }

        val runningCardioBackfill = tokenStore.prepareOneTimeCardioBackfillIfNeeded()

        val sleepDtos = mutableListOf<RawSleepSessionDto>()
        val hrvDtos = mutableListOf<RawHrvSampleDto>()
        val rhrDtos = mutableListOf<RawRhrSampleDto>()
        val vitalDtos = mutableListOf<RawVitalSampleDto>()
        val bodyDtos = mutableListOf<RawBodySampleDto>()
        val activityDtos = mutableListOf<RawActivitySampleDto>()
        val hrDtos = mutableListOf<RawHrSampleDto>()
        val workoutDtos = mutableListOf<RawWorkoutDto>()
        val tombstones = mutableListOf<RawDeletionTombstoneDto>()
        val summaries = mutableListOf<HealthConnectTypeSummary>()

        for (spec in HealthConnectReadSet.SHIP_LIST_TYPES) {
            val summary = readSingleType(
                spec = spec,
                grantedPermissions = grantedPermissions,
                featureSupport = featureSupport,
                windowStart = window.effectiveStart,
                now = now,
                useIncrementalTokens = true,
                sleepDtos = sleepDtos,
                hrvDtos = hrvDtos,
                rhrDtos = rhrDtos,
                vitalDtos = vitalDtos,
                bodyDtos = bodyDtos,
                activityDtos = activityDtos,
                hrDtos = hrDtos,
                workoutDtos = workoutDtos,
                tombstones = tombstones,
            )
            summaries.add(summary)
        }

        val batch = HealthConnectVaultSyncBatch(
            capturedAtIso = now.toString(),
            historyLimited = window.historyLimited,
            rawSleepSessions = sleepDtos,
            rawHrvSamples = hrvDtos,
            rawRhrSamples = rhrDtos,
            rawVitalSamples = vitalDtos,
            rawBodySamples = bodyDtos,
            rawActivitySamples = activityDtos,
            rawHrSamples = hrDtos,
            rawWorkouts = workoutDtos,
            tombstones = tombstones,
        )
        logInfo(batch.safeCountSummary())

        if (runningCardioBackfill) {
            val cardioHadReadError = summaries.any { summary ->
                summary.typeKey in HealthConnectChangeTokenStore.CARDIO_BACKFILL_TYPE_KEYS &&
                    summary.status == HealthConnectTypeStatus.ReadError
            }
            if (!cardioHadReadError) {
                tokenStore.markCardioBackfillComplete()
            }
        }

        return HealthConnectIncrementalSyncResult(
            batch = batch,
            summaries = summaries,
            historyLimited = window.historyLimited,
            windowStart = window.effectiveStart,
            windowEnd = now,
        )
    }

    /**
     * Windowed read-only scan producing [HealthConnectTypeSummary] for every ship-list type
     * (used by the Debug Data Summary view to show full counts, first/last date, and sources).
     */
    suspend fun readTypeSummaries(
        grantedPermissions: Set<String>,
        featureSupport: HealthConnectFeatureSupport,
        requestedStart: Instant,
        now: Instant = Instant.now(),
    ): List<HealthConnectTypeSummary> {
        val hasHistory = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY in grantedPermissions
        val window = computeReadWindow(
            requestedStart = requestedStart,
            now = now,
            hasHistoryPermission = hasHistory,
        )
        return HealthConnectReadSet.SHIP_LIST_TYPES.map { spec ->
            readSingleType(
                spec = spec,
                grantedPermissions = grantedPermissions,
                featureSupport = featureSupport,
                windowStart = window.effectiveStart,
                now = now,
                useIncrementalTokens = false,
                sleepDtos = null,
                hrvDtos = null,
                rhrDtos = null,
                vitalDtos = null,
                bodyDtos = null,
                activityDtos = null,
                hrDtos = null,
                workoutDtos = null,
                tombstones = null,
            )
        }
    }

    private suspend fun readSingleType(
        spec: HealthConnectReadTypeSpec,
        grantedPermissions: Set<String>,
        featureSupport: HealthConnectFeatureSupport,
        windowStart: Instant,
        now: Instant,
        useIncrementalTokens: Boolean,
        sleepDtos: MutableList<RawSleepSessionDto>?,
        hrvDtos: MutableList<RawHrvSampleDto>?,
        rhrDtos: MutableList<RawRhrSampleDto>?,
        vitalDtos: MutableList<RawVitalSampleDto>?,
        bodyDtos: MutableList<RawBodySampleDto>?,
        activityDtos: MutableList<RawActivitySampleDto>?,
        hrDtos: MutableList<RawHrSampleDto>?,
        workoutDtos: MutableList<RawWorkoutDto>?,
        tombstones: MutableList<RawDeletionTombstoneDto>?,
    ): HealthConnectTypeSummary {
        val featureAvailable = spec.isFeatureAvailable(featureSupport)
        val granted = spec.permission in grantedPermissions

        if (spec.requiresForegroundConsent) {
            // Criterion 13: routes are never bulk-read before foreground per-session consent.
            return HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = granted,
                featureAvailable = true,
                recordCount = 0,
                status = if (granted) HealthConnectTypeStatus.Granted else HealthConnectTypeStatus.PermissionOff,
            )
        }

        if (!featureAvailable || spec.recordClass == null) {
            logInfo("health_connect_type_unavailable type=${spec.typeKey} permission=${spec.permission}")
            return HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = granted,
                featureAvailable = false,
                recordCount = 0,
                status = HealthConnectTypeStatus.FeatureUnavailable,
            )
        }

        if (!granted) {
            return HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = false,
                featureAvailable = true,
                recordCount = 0,
                status = HealthConnectTypeStatus.PermissionOff,
            )
        }

        return try {
            val recordClass = spec.recordClass
            val records: List<Record>
            if (useIncrementalTokens) {
                val existingToken = tokenStore.load(spec.typeKey)
                val delta = existingToken?.let { readDeltaChanges(spec.typeKey, it, now, tombstones) }
                if (delta != null) {
                    records = delta
                } else {
                    records = readWindowRecords(recordClass, windowStart, now)
                    val freshToken = client.getChangesToken(ChangesTokenRequest(setOf(recordClass)))
                    tokenStore.save(spec.typeKey, freshToken)
                }
            } else {
                records = readWindowRecords(recordClass, windowStart, now)
            }

            var firstDate: LocalDate? = null
            var lastDate: LocalDate? = null
            val sources = LinkedHashSet<String>()

            for (record in records) {
                val source = sourceLabelResolver(record.metadata.dataOrigin.packageName)
                if (source.isNotBlank()) sources.add(source)
                val date = recordLocalDate(record, zoneId)
                if (date != null) {
                    if (firstDate == null || date.isBefore(firstDate)) firstDate = date
                    if (lastDate == null || date.isAfter(lastDate)) lastDate = date
                }
                if (sleepDtos != null && hrvDtos != null && rhrDtos != null &&
                    vitalDtos != null && bodyDtos != null && activityDtos != null &&
                    hrDtos != null && workoutDtos != null
                ) {
                    appendCanonicalDto(
                        record = record,
                        sleepDtos = sleepDtos,
                        hrvDtos = hrvDtos,
                        rhrDtos = rhrDtos,
                        vitalDtos = vitalDtos,
                        bodyDtos = bodyDtos,
                        activityDtos = activityDtos,
                        hrDtos = hrDtos,
                        workoutDtos = workoutDtos,
                    )
                }
            }

            logInfo("health_connect_type_read type=${spec.typeKey} count=${records.size}")

            HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = true,
                featureAvailable = true,
                recordCount = records.size,
                firstDate = firstDate,
                lastDate = lastDate,
                sources = sources.toList(),
                status = HealthConnectTypeStatus.Granted,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val (_, detail) = classifyThrowable(t)
            logInfo("health_connect_type_error type=${spec.typeKey} error=${t::class.simpleName}")
            HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = true,
                featureAvailable = true,
                recordCount = 0,
                status = HealthConnectTypeStatus.ReadError,
                errorReason = detail,
            )
        }
    }

    /**
     * Reads incremental changes using a persisted token. Returns `null` when the token has
     * expired (clearing it so caller performs a clean windowed backfill).
     */
    private suspend fun readDeltaChanges(
        typeKey: String,
        initialToken: String,
        now: Instant,
        tombstones: MutableList<RawDeletionTombstoneDto>?,
    ): List<Record>? {
        val upserted = ArrayList<Record>()
        var token = initialToken
        var pages = 0
        do {
            val response = client.getChanges(token)
            if (response.changesTokenExpired) {
                tokenStore.clear(typeKey)
                logInfo("health_connect_token_expired type=$typeKey")
                return null
            }
            for (change in response.changes) {
                when (change) {
                    is UpsertionChange -> upserted.add(change.record)
                    is DeletionChange -> tombstones?.add(
                        RawDeletionTombstoneDto(
                            originRecordId = change.recordId,
                            recordTypeKey = typeKey,
                            deletedAtIso = now.toString(),
                        ),
                    )
                }
            }
            token = response.nextChangesToken
            pages += 1
        } while (response.hasMore && pages < MAX_CHANGES_PAGES)
        tokenStore.save(typeKey, token)
        return upserted
    }

    private suspend fun <T : Record> readWindowRecords(
        recordClass: KClass<T>,
        start: Instant,
        end: Instant,
    ): List<T> {
        val all = ArrayList<T>()
        var pageToken: String? = null
        var pages = 0
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordClass,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageToken = pageToken,
                ),
            )
            all.addAll(response.records)
            pageToken = response.pageToken
            pages += 1
        } while (pageToken != null && pages < MAX_BACKFILL_PAGES)
        return all
    }

    private fun appendCanonicalDto(
        record: Record,
        sleepDtos: MutableList<RawSleepSessionDto>,
        hrvDtos: MutableList<RawHrvSampleDto>,
        rhrDtos: MutableList<RawRhrSampleDto>,
        vitalDtos: MutableList<RawVitalSampleDto>,
        bodyDtos: MutableList<RawBodySampleDto>,
        activityDtos: MutableList<RawActivitySampleDto>,
        hrDtos: MutableList<RawHrSampleDto>,
        workoutDtos: MutableList<RawWorkoutDto>,
    ) {
        val meta = record.metadata
        val appPkg = meta.dataOrigin.packageName
        val deviceId = deriveDeviceId(meta)
        val deviceKind = deriveDeviceKind(meta.device)
        val rev = meta.clientRecordVersion
        val method = deriveRecordingMethod(meta.recordingMethod)

        when (record) {
            is SleepSessionRecord -> {
                val stages = record.stages.map { stage ->
                    RawSleepStageDto(
                        startTimeIso = stage.startTime.toString(),
                        endTimeIso = stage.endTime.toString(),
                        stage = mapSleepStage(stage.stage),
                    )
                }
                val asleepStages = record.stages.filter { st ->
                    st.stage == SleepSessionRecord.STAGE_TYPE_SLEEPING ||
                        st.stage == SleepSessionRecord.STAGE_TYPE_LIGHT ||
                        st.stage == SleepSessionRecord.STAGE_TYPE_DEEP ||
                        st.stage == SleepSessionRecord.STAGE_TYPE_REM
                }
                val millis = if (asleepStages.isNotEmpty()) {
                    asleepStages.sumOf { Duration.between(it.startTime, it.endTime).toMillis().coerceAtLeast(0L) }
                } else {
                    Duration.between(record.startTime, record.endTime).toMillis().coerceAtLeast(0L)
                }
                val asleepMin = (millis / 60_000L).toInt().takeIf { it > 0 }
                sleepDtos.add(
                    RawSleepSessionDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        asleepMinutes = asleepMin,
                        stages = stages,
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is HeartRateVariabilityRmssdRecord -> {
                hrvDtos.add(
                    RawHrvSampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        method = "rmssd",
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.heartRateVariabilityMillis.takeIf { it.isFinite() && it > 0.0 },
                        unit = "ms",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is RestingHeartRateRecord -> {
                rhrDtos.add(
                    RawRhrSampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.beatsPerMinute.takeIf { it > 0L },
                        unit = "bpm",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is RespiratoryRateRecord -> {
                vitalDtos.add(
                    RawVitalSampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "respiratory_rate",
                        startTimeIso = record.time.toString(),
                        endTimeIso = record.time.toString(),
                        startZoneOffset = record.zoneOffset?.id,
                        endZoneOffset = record.zoneOffset?.id,
                        value = record.rate.takeIf { it.isFinite() && it > 0.0 },
                        unit = "breaths/min",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is OxygenSaturationRecord -> {
                vitalDtos.add(
                    RawVitalSampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "oxygen_saturation",
                        startTimeIso = record.time.toString(),
                        endTimeIso = record.time.toString(),
                        startZoneOffset = record.zoneOffset?.id,
                        endZoneOffset = record.zoneOffset?.id,
                        value = record.percentage.value.takeIf { it.isFinite() && it > 0.0 },
                        unit = "%",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is SkinTemperatureRecord -> {
                val loc = mapSkinTempLocation(record.measurementLocation)
                record.baseline?.let { baselineTemp ->
                    vitalDtos.add(
                        RawVitalSampleDto(
                            originRecordId = "${meta.id}:baseline",
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            metric = "skin_temperature",
                            startTimeIso = record.startTime.toString(),
                            endTimeIso = record.endTime.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            value = baselineTemp.inCelsius.takeIf { it.isFinite() },
                            unit = "°C",
                            valueKind = "baseline",
                            measurementLocation = loc,
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
                record.deltas.forEachIndexed { idx, deltaSample ->
                    vitalDtos.add(
                        RawVitalSampleDto(
                            originRecordId = "${meta.id}:delta:$idx",
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            metric = "skin_temperature",
                            startTimeIso = deltaSample.time.toString(),
                            endTimeIso = deltaSample.time.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            value = deltaSample.delta.inCelsius.takeIf { it.isFinite() },
                            unit = "°C",
                            valueKind = "delta",
                            measurementLocation = loc,
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
            }

            is BodyTemperatureRecord -> {
                vitalDtos.add(
                    RawVitalSampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "body_temperature",
                        startTimeIso = record.time.toString(),
                        endTimeIso = record.time.toString(),
                        startZoneOffset = record.zoneOffset?.id,
                        endZoneOffset = record.zoneOffset?.id,
                        value = record.temperature.inCelsius.takeIf { it.isFinite() },
                        unit = "°C",
                        valueKind = "absolute",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is Vo2MaxRecord -> {
                vitalDtos.add(
                    RawVitalSampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "vo2_max",
                        startTimeIso = record.time.toString(),
                        endTimeIso = record.time.toString(),
                        startZoneOffset = record.zoneOffset?.id,
                        endZoneOffset = record.zoneOffset?.id,
                        value = record.vo2MillilitersPerMinuteKilogram.takeIf { it.isFinite() && it > 0.0 },
                        unit = "ml/kg/min",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is WeightRecord -> {
                bodyDtos.add(
                    RawBodySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "weight",
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.weight.inKilograms.takeIf { it.isFinite() && it > 0.0 },
                        unit = "kg",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is BodyFatRecord -> {
                bodyDtos.add(
                    RawBodySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "body_fat",
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.percentage.value.takeIf { it.isFinite() && it > 0.0 },
                        unit = "%",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is LeanBodyMassRecord -> {
                bodyDtos.add(
                    RawBodySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "lean_body_mass",
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.mass.inKilograms.takeIf { it.isFinite() && it > 0.0 },
                        unit = "kg",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is BloodPressureRecord -> {
                bodyDtos.add(
                    RawBodySampleDto(
                        originRecordId = "${meta.id}:systolic",
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "blood_pressure_systolic",
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.systolic.inMillimetersOfMercury.takeIf { it.isFinite() && it > 0.0 },
                        unit = "mmHg",
                        pairGroupId = meta.id,
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
                bodyDtos.add(
                    RawBodySampleDto(
                        originRecordId = "${meta.id}:diastolic",
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metric = "blood_pressure_diastolic",
                        recordedAtIso = record.time.toString(),
                        zoneOffset = record.zoneOffset?.id,
                        value = record.diastolic.inMillimetersOfMercury.takeIf { it.isFinite() && it > 0.0 },
                        unit = "mmHg",
                        pairGroupId = meta.id,
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is StepsRecord -> {
                activityDtos.add(
                    RawActivitySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metricType = "steps",
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        value = record.count.takeIf { it > 0L }?.toDouble(),
                        unit = "count",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is ActiveCaloriesBurnedRecord -> {
                activityDtos.add(
                    RawActivitySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metricType = "active_calories",
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        value = record.energy.inKilocalories.takeIf { it.isFinite() && it > 0.0 },
                        unit = "kcal",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is TotalCaloriesBurnedRecord -> {
                activityDtos.add(
                    RawActivitySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metricType = "total_calories",
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        value = record.energy.inKilocalories.takeIf { it.isFinite() && it > 0.0 },
                        unit = "kcal",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is DistanceRecord -> {
                activityDtos.add(
                    RawActivitySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metricType = "distance",
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        value = record.distance.inMeters.takeIf { it.isFinite() && it > 0.0 },
                        unit = "m",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is ElevationGainedRecord -> {
                activityDtos.add(
                    RawActivitySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metricType = "elevation_gained",
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        value = record.elevation.inMeters.takeIf { it.isFinite() && it > 0.0 },
                        unit = "m",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is FloorsClimbedRecord -> {
                activityDtos.add(
                    RawActivitySampleDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        metricType = "floors_climbed",
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        value = record.floors.takeIf { it.isFinite() && it > 0.0 },
                        unit = "floors",
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }

            is SpeedRecord -> {
                record.samples.forEachIndexed { idx, sample ->
                    activityDtos.add(
                        RawActivitySampleDto(
                            originRecordId = "${meta.id}:$idx",
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            metricType = "speed",
                            startTimeIso = sample.time.toString(),
                            endTimeIso = sample.time.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            value = sample.speed.inMetersPerSecond.takeIf { it.isFinite() && it >= 0.0 },
                            unit = "m/s",
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
            }

            is PowerRecord -> {
                record.samples.forEachIndexed { idx, sample ->
                    activityDtos.add(
                        RawActivitySampleDto(
                            originRecordId = "${meta.id}:$idx",
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            metricType = "power",
                            startTimeIso = sample.time.toString(),
                            endTimeIso = sample.time.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            value = sample.power.inWatts.takeIf { it.isFinite() && it >= 0.0 },
                            unit = "W",
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
            }

            is CyclingPedalingCadenceRecord -> {
                record.samples.forEachIndexed { idx, sample ->
                    activityDtos.add(
                        RawActivitySampleDto(
                            originRecordId = "${meta.id}:$idx",
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            metricType = "cycling_cadence",
                            startTimeIso = sample.time.toString(),
                            endTimeIso = sample.time.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            value = sample.revolutionsPerMinute.takeIf { it.isFinite() && it >= 0.0 },
                            unit = "rpm",
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
            }

            is StepsCadenceRecord -> {
                record.samples.forEachIndexed { idx, sample ->
                    activityDtos.add(
                        RawActivitySampleDto(
                            originRecordId = "${meta.id}:$idx",
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            metricType = "steps_cadence",
                            startTimeIso = sample.time.toString(),
                            endTimeIso = sample.time.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            value = sample.rate.takeIf { it.isFinite() && it >= 0.0 },
                            unit = "rpm",
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
            }

            is HeartRateRecord -> {
                val points = record.samples
                    .filter { it.beatsPerMinute > 0L }
                    .map { RawHrPointDto(recordedAtIso = it.time.toString(), bpm = it.beatsPerMinute) }
                if (points.isNotEmpty()) {
                    hrDtos.add(
                        RawHrSampleDto(
                            originRecordId = meta.id,
                            deviceId = deviceId,
                            deviceKind = deviceKind,
                            originatingApp = appPkg,
                            startTimeIso = record.startTime.toString(),
                            endTimeIso = record.endTime.toString(),
                            startZoneOffset = record.startZoneOffset?.id,
                            endZoneOffset = record.endZoneOffset?.id,
                            samples = points,
                            unit = "bpm",
                            sourceRevision = rev,
                            recordingMethod = method,
                        ),
                    )
                }
            }

            is ExerciseSessionRecord -> {
                val (defaultTitle, _) = HealthConnectAdapter.mapExerciseType(record.exerciseType)
                val title = record.title?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle
                val durationSeconds = Duration.between(record.startTime, record.endTime).toMillis() / 1000.0
                workoutDtos.add(
                    RawWorkoutDto(
                        originRecordId = meta.id,
                        deviceId = deviceId,
                        deviceKind = deviceKind,
                        originatingApp = appPkg,
                        title = title,
                        exerciseType = record.exerciseType,
                        startTimeIso = record.startTime.toString(),
                        endTimeIso = record.endTime.toString(),
                        startZoneOffset = record.startZoneOffset?.id,
                        endZoneOffset = record.endZoneOffset?.id,
                        durationSeconds = durationSeconds.coerceAtLeast(0.0),
                        hasSplits = record.laps.isNotEmpty(),
                        hasPauseIntervals = record.segments.isNotEmpty(),
                        sourceRevision = rev,
                        recordingMethod = method,
                    ),
                )
            }
        }
    }

    private fun recordLocalDate(record: Record, zoneId: ZoneId): LocalDate? =
        when (record) {
            is SleepSessionRecord -> record.endTime
            is SkinTemperatureRecord -> record.endTime
            else -> recordStart(record)
        }?.atZone(zoneId)?.toLocalDate()

    private fun recordStart(record: Record): Instant? = when (record) {
        is ExerciseSessionRecord -> record.startTime
        is SleepSessionRecord -> record.startTime
        is HeartRateRecord -> record.startTime
        is HeartRateVariabilityRmssdRecord -> record.time
        is RestingHeartRateRecord -> record.time
        is RespiratoryRateRecord -> record.time
        is OxygenSaturationRecord -> record.time
        is SkinTemperatureRecord -> record.startTime
        is BodyTemperatureRecord -> record.time
        is Vo2MaxRecord -> record.time
        is StepsRecord -> record.startTime
        is ActiveCaloriesBurnedRecord -> record.startTime
        is TotalCaloriesBurnedRecord -> record.startTime
        is DistanceRecord -> record.startTime
        is ElevationGainedRecord -> record.startTime
        is FloorsClimbedRecord -> record.startTime
        is SpeedRecord -> record.startTime
        is PowerRecord -> record.startTime
        is CyclingPedalingCadenceRecord -> record.startTime
        is StepsCadenceRecord -> record.startTime
        is WeightRecord -> record.time
        is BodyFatRecord -> record.time
        is LeanBodyMassRecord -> record.time
        is BloodPressureRecord -> record.time
        else -> null
    }

    private fun deriveDeviceId(meta: Metadata): String {
        val mfg = meta.device?.manufacturer?.trim().orEmpty()
        val model = meta.device?.model?.trim().orEmpty()
        val combined = listOf(mfg, model).filter { it.isNotEmpty() }.joinToString("_")
        return combined.ifEmpty { meta.dataOrigin.packageName.ifBlank { "health_connect" } }
    }

    private fun deriveDeviceKind(device: Device?): String = when (device?.type) {
        Device.TYPE_WATCH -> "watch"
        Device.TYPE_PHONE -> "phone"
        Device.TYPE_SCALE -> "scale"
        Device.TYPE_RING -> "ring"
        Device.TYPE_HEAD_MOUNTED -> "head_mounted"
        Device.TYPE_FITNESS_BAND -> "fitness_band"
        Device.TYPE_CHEST_STRAP -> "chest_strap"
        Device.TYPE_SMART_DISPLAY -> "smart_display"
        else -> "unknown"
    }

    private fun deriveRecordingMethod(method: Int): String = when (method) {
        Metadata.RECORDING_METHOD_ACTIVELY_RECORDED -> "active"
        Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED -> "automatic"
        Metadata.RECORDING_METHOD_MANUAL_ENTRY -> "manual"
        else -> "unknown"
    }

    private fun mapSleepStage(stage: Int): String = when (stage) {
        SleepSessionRecord.STAGE_TYPE_AWAKE -> "awake"
        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "awake_in_bed"
        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "out_of_bed"
        SleepSessionRecord.STAGE_TYPE_SLEEPING -> "sleeping"
        SleepSessionRecord.STAGE_TYPE_LIGHT -> "light"
        SleepSessionRecord.STAGE_TYPE_DEEP -> "deep"
        SleepSessionRecord.STAGE_TYPE_REM -> "rem"
        else -> "unknown"
    }

    private fun mapSkinTempLocation(location: Int): String = when (location) {
        SkinTemperatureRecord.MEASUREMENT_LOCATION_FINGER -> "finger"
        SkinTemperatureRecord.MEASUREMENT_LOCATION_TOE -> "toe"
        SkinTemperatureRecord.MEASUREMENT_LOCATION_WRIST -> "wrist"
        else -> "unknown"
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(HC_READSET_LOG_TAG, message) }
    }
}

/**
 * WorkManager background Health Connect sync worker (Issue #68 criterion 9).
 *
 * Runs strictly when `READ_HEALTH_DATA_IN_BACKGROUND` is granted; otherwise exits cleanly so
 * foreground app-open sync handles updates. Logs counts and type names ONLY — zero health values.
 */
class HealthConnectBackgroundSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? HearthFitApplication
        val adapter = app?.healthConnectAdapter ?: HealthConnectAdapter(applicationContext)
        if (adapter.sdkAvailability() != HealthConnectAvailability.Available) {
            return Result.success()
        }
        val granted = runCatching { adapter.getGrantedPermissions() }.getOrNull()
            ?: return Result.retry()
        if (HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND !in granted) {
            return Result.success()
        }

        return try {
            val result = adapter.syncIncrementalToVaultPayload()
            app?.store?.health?.updateTypeSummaries(result.summaries)
            onBatchReady?.invoke(result.batch, result.summaries)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching {
                Log.w(HC_READSET_LOG_TAG, "health_connect_bg_sync_failed error=${t::class.simpleName}")
            }
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME: String = "hearthfit_health_connect_background_sync"
        private const val REPEAT_INTERVAL_HOURS: Long = 6L

        @Volatile
        var onBatchReady: (suspend (HealthConnectVaultSyncBatch, List<HealthConnectTypeSummary>) -> Unit)? = null

        fun scheduleOrCancel(context: Context, backgroundPermissionGranted: Boolean) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (backgroundPermissionGranted) {
                    val request = PeriodicWorkRequestBuilder<HealthConnectBackgroundSyncWorker>(
                        REPEAT_INTERVAL_HOURS,
                        TimeUnit.HOURS,
                    ).build()
                    wm.enqueueUniquePeriodicWork(
                        WORK_NAME,
                        ExistingPeriodicWorkPolicy.KEEP,
                        request,
                    )
                } else {
                    wm.cancelUniqueWork(WORK_NAME)
                }
            }
        }
    }
}
