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
import app.hearthfit.android.ui.health.validRecords
import app.hearthfit.android.ui.health.writeAtomicOwnerOnly
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectTypeStatus
import app.hearthfit.core.HealthConnectTypeSummary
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

    fun trackedTypes(): Set<String> = synchronized(lock) { readMapLocked().keys }

    fun save(typeKey: String, token: String, invalid: Int = 0) = synchronized(lock) {
        val current = readMapLocked().toMutableMap()
        current[typeKey] = token
        if (invalid > 0) {
            val key = "__invalid_$typeKey"
            current[key] = ((current[key]?.toLongOrNull() ?: 0) + invalid).toString()
        }
        writeMapLocked(current)
    }

    // Keep pre-upgrade change tokens (including deletion events). Completion of
    // one type must not depend on a sibling's permission, provider or disk write.
    fun needsReconciliation(typeKey: String, limited: Boolean): Boolean = synchronized(lock) {
        val current = readMapLocked()
        val marker = current["__snapshot_v1_$typeKey"]
        when {
            marker != null -> marker != limited.toString()
            typeKey in nightTypes -> true
            typeKey in CARDIO_BACKFILL_TYPE_KEYS -> (current[CARDIO_BACKFILL_VERSION_KEY]?.toIntOrNull() ?: 0) < 1
            else -> false
        }
    }

    fun finishSnapshot(typeKey: String, token: String, limited: Boolean, invalid: Int = 0) = synchronized(lock) {
        val current = readMapLocked().toMutableMap()
        current[typeKey] = token
        current["__snapshot_v1_$typeKey"] = limited.toString()
        current["__invalid_$typeKey"] = invalid.toString()
        writeMapLocked(current)
    }

    fun invalidCounts(): Map<String, Int> = synchronized(lock) {
        readMapLocked().filterKeys { it.startsWith("__invalid_") }
            .mapKeys { it.key.removePrefix("__invalid_") }
            .mapValues { it.value.toInt() }.filterValues { it > 0 }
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

    private companion object {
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
        writeAtomicOwnerOnly(file, json.encodeToString(tokens).encodeToByteArray())
    }
}

class HealthConnectReadFailure(val result: HealthConnectIncrementalSyncResult) :
    Exception("Health Connect read failed for " +
        result.summaries.filter { it.status == HealthConnectTypeStatus.ReadError }.joinToString { it.typeKey })

data class HealthConnectIncrementalSyncResult(
    val summaries: List<HealthConnectTypeSummary>,
    val historyLimited: Boolean,
    val windowStart: Instant,
    val windowEnd: Instant,
    val invalid: Map<String, Int> = emptyMap(),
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
    private val awaitScreen: suspend () -> Unit = {},
) {
    internal fun historySource(): HealthHistorySource = object : HealthHistorySource {
        override suspend fun begin(type: HealthConnectReadTypeSpec, start: Instant, end: Instant): HistoryCursor {
            val recordType = requireNotNull(type.recordClass)
            val changes = client.getChangesToken(ChangesTokenRequest(setOf(recordType)))
            // Bound the snapshot *after* obtaining its token. A writer can add
            // records while another type is opening or the device is locked.
            val until = maxOf(end, Instant.now())
            val oldest = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = TimeRangeFilter.between(start, until),
                    pageSize = 1,
                ),
            ).records.firstOrNull()
            val first = (oldest?.let { recordLocalDate(it, zoneId) } ?: end.atZone(zoneId).toLocalDate()).toEpochDay()
            return HistoryCursor(start.toEpochMilli(), until.toEpochMilli(), first, first, changes, scanned = oldest == null)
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
                check(!delta.hasMore || delta.nextChangesToken != cursor.changes)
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
                        else -> throw InvalidHealthRecords(1)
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
                            pageSize = pageSize(type.typeKey),
                            pageToken = cursor.page,
                        ),
                    )
                } catch (error: IllegalArgumentException) {
                    if (cursor.page != null) return null
                    throw error
                }
                check(page.pageToken == null || page.pageToken != cursor.page)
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
            var outside = 0L
            var invalid = 0L
            for (record in records) {
                if (limited && (recordStart(record) ?: Instant.EPOCH) < floor) {
                    outside++
                } else if (!appendCanonicalDto(record, sleep, hrv, rhr, vital, body, activity, hr, workouts)) {
                    invalid++
                }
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
            return HistoryPage(batch, next, more, IngestCounts(invalid = invalid, outsideGrant = outside))
        }
    }

    suspend fun syncIncremental(
        grantedPermissions: Set<String>,
        featureSupport: HealthConnectFeatureSupport,
        requestedStart: Instant,
        now: Instant = Instant.now(),
        recentReady: suspend () -> Unit = {},
        persist: suspend (HealthConnectVaultSyncBatch) -> Unit,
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

        val summaries = mutableListOf<HealthConnectTypeSummary>()

        val tracked = tokenStore.trackedTypes()
        val ordered = HealthConnectReadSet.SHIP_LIST_TYPES.sortedBy {
            when {
                it.typeKey in nightTypes -> 0
                it.typeKey in tracked -> 1
                else -> 2
            }
        }
        for ((index, spec) in ordered.withIndex()) {
            if (index == nightTypes.size && summaries.any { it.recordCount > 0 }) {
                recentReady()
            }
            val summary = readSingleType(
                spec = spec,
                grantedPermissions = grantedPermissions,
                featureSupport = featureSupport,
                windowStart = window.effectiveStart,
                now = now,
                limited = window.historyLimited,
                persist = persist,
            )
            summaries.add(summary)
        }

        return HealthConnectIncrementalSyncResult(
            summaries = summaries,
            historyLimited = window.historyLimited,
            windowStart = window.effectiveStart,
            windowEnd = now,
            invalid = tokenStore.invalidCounts().filterKeys { key -> summaries.any { it.typeKey == key && it.permissionGranted } },
        ).also { result ->
            if (summaries.any { it.status == HealthConnectTypeStatus.ReadError }) throw HealthConnectReadFailure(result)
        }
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
                limited = window.historyLimited,
                persist = null,
            )
        }
    }

    private suspend fun readSingleType(
        spec: HealthConnectReadTypeSpec,
        grantedPermissions: Set<String>,
        featureSupport: HealthConnectFeatureSupport,
        windowStart: Instant,
        now: Instant,
        limited: Boolean,
        persist: (suspend (HealthConnectVaultSyncBatch) -> Unit)?,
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
            var firstDate: LocalDate? = null
            var lastDate: LocalDate? = null
            val sources = LinkedHashSet<String>()
            var count = 0

            suspend fun consume(records: List<Record>, deleted: List<RawDeletionTombstoneDto>): Int {
                count += records.size
                for (record in records) {
                    val source = sourceLabelResolver(record.metadata.dataOrigin.packageName)
                    if (source.isNotBlank()) sources.add(source)
                    val date = recordLocalDate(record, zoneId) ?: continue
                    if (firstDate == null || date.isBefore(firstDate)) firstDate = date
                    if (lastDate == null || date.isAfter(lastDate)) lastDate = date
                }
                if (persist == null || (records.isEmpty() && deleted.isEmpty())) return 0
                var invalid = 0
                val sleep = mutableListOf<RawSleepSessionDto>()
                val hrv = mutableListOf<RawHrvSampleDto>()
                val rhr = mutableListOf<RawRhrSampleDto>()
                val vital = mutableListOf<RawVitalSampleDto>()
                val body = mutableListOf<RawBodySampleDto>()
                val activity = mutableListOf<RawActivitySampleDto>()
                val hr = mutableListOf<RawHrSampleDto>()
                val workouts = mutableListOf<RawWorkoutDto>()
                records.forEach {
                    if (!appendCanonicalDto(it, sleep, hrv, rhr, vital, body, activity, hr, workouts)) invalid++
                }
                val batch = HealthConnectVaultSyncBatch(
                    capturedAtIso = now.toString(), historyLimited = limited, rawSleepSessions = sleep,
                    rawHrvSamples = hrv, rawRhrSamples = rhr, rawVitalSamples = vital, rawBodySamples = body,
                    rawActivitySamples = activity, rawHrSamples = hr, rawWorkouts = workouts, tombstones = deleted,
                )
                // Step cadence is a local-only derivative.
                persist(if (spec.typeKey == "steps_cadence") batch else batch.validRecords { invalid += it })
                return invalid
            }

            awaitScreen()
            val token = if (persist != null) tokenStore.load(spec.typeKey) else null
            val drained = token != null && readDeltaChanges(spec.typeKey, token, now, ::consume)
            if (!drained || tokenStore.needsReconciliation(spec.typeKey, limited)) {
                // Capture before scanning to include edits made during the scan. On failure
                // replay idempotently instead of advancing past a page that never committed.
                val fresh = when {
                    persist == null -> null
                    drained -> requireNotNull(tokenStore.load(spec.typeKey))
                    else -> client.getChangesToken(ChangesTokenRequest(setOf(recordClass)))
                }
                val until = if (fresh != null) maxOf(now, Instant.now()) else now
                var rejected = 0
                var page: String? = null
                do {
                    awaitScreen()
                    val result = client.readRecords(ReadRecordsRequest(
                        recordType = recordClass, timeRangeFilter = TimeRangeFilter.between(windowStart, until),
                        pageSize = pageSize(spec.typeKey), pageToken = page, ascendingOrder = false,
                    ))
                    rejected += consume(result.records, emptyList())
                    check(result.pageToken == null || result.pageToken != page)
                    page = result.pageToken
                } while (page != null)
                if (fresh != null) {
                    tokenStore.finishSnapshot(spec.typeKey, fresh, limited, rejected)
                    check(readDeltaChanges(spec.typeKey, fresh, now, ::consume))
                }
            }

            HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = true,
                featureAvailable = true,
                recordCount = count,
                firstDate = firstDate,
                lastDate = lastDate,
                sources = sources.toList(),
                status = HealthConnectTypeStatus.Granted,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            logInfo("health_connect_type_error type=${spec.typeKey} error=${t::class.simpleName}")
            HealthConnectTypeSummary(
                typeKey = spec.typeKey,
                displayName = spec.displayName,
                permission = spec.permission,
                permissionGranted = true,
                featureAvailable = true,
                recordCount = 0,
                status = HealthConnectTypeStatus.ReadError,
                errorReason = "Read error",
            )
        }
    }

    private fun pageSize(key: String) = when (key) {
        "heart_rate", "speed", "power", "cycling_cadence" -> 32
        "sleep_session" -> 40
        else -> 400
    }

    private suspend fun readDeltaChanges(
        typeKey: String,
        initialToken: String,
        now: Instant,
        consume: suspend (List<Record>, List<RawDeletionTombstoneDto>) -> Int,
    ): Boolean {
        var token = initialToken
        do {
            awaitScreen()
            val response = client.getChanges(token)
            if (response.changesTokenExpired) {
                tokenStore.clear(typeKey)
                return false
            }
            val upserted = mutableListOf<Record>()
            val deleted = mutableListOf<RawDeletionTombstoneDto>()
            for (change in response.changes) {
                when (change) {
                    is UpsertionChange -> upserted.add(change.record)
                    is DeletionChange -> deleted.add(RawDeletionTombstoneDto(
                        originRecordId = change.recordId, recordTypeKey = typeKey, deletedAtIso = now.toString(),
                    ))
                }
            }
            check(!response.hasMore || response.nextChangesToken != token)
            check(upserted.size + deleted.size == response.changes.size)
            val invalid = consume(upserted, deleted)
            token = response.nextChangesToken
            tokenStore.save(typeKey, token, invalid)
        } while (response.hasMore)
        return true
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
    ): Boolean {
        val before = sleepDtos.size + hrvDtos.size + rhrDtos.size + vitalDtos.size + bodyDtos.size +
            activityDtos.size + hrDtos.size + workoutDtos.size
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
                        value = record.count.takeIf { it >= 0L }?.toDouble(),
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
                        value = record.energy.inKilocalories.takeIf { it.isFinite() && it >= 0.0 },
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
                        value = record.energy.inKilocalories.takeIf { it.isFinite() && it >= 0.0 },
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
                        value = record.distance.inMeters.takeIf { it.isFinite() && it >= 0.0 },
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
                        value = record.elevation.inMeters.takeIf { it.isFinite() && it >= 0.0 },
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
                        value = record.floors.takeIf { it.isFinite() && it >= 0.0 },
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
        return before < sleepDtos.size + hrvDtos.size + rhrDtos.size + vitalDtos.size + bodyDtos.size +
            activityDtos.size + hrDtos.size + workoutDtos.size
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
        val app = applicationContext as? HearthFitApplication ?: return Result.failure()
        app.imports.awaitScreen()
        val adapter = app.healthConnectAdapter
        if (adapter.sdkAvailability() != HealthConnectAvailability.Available) {
            return Result.success()
        }
        val granted = runCatching { adapter.getGrantedPermissions() }.getOrNull()
            ?: return Result.retry()
        if (HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND !in granted) {
            return Result.success()
        }

        val lock = app.imports.incremental
        if (!lock.tryLock()) return Result.retry()
        return try {
            val result = try {
                adapter.syncIncrementalToVaultPayload(persist = app::persistHealthPage)
            } catch (partial: HealthConnectReadFailure) {
                partial.result
            }
            app.store.health.updateTypeSummaries(result.summaries)
            app.history.recordImport(result)
            app.syncPendingLocalHealthToVault()?.getOrThrow()
            if (result.summaries.any { it.status == HealthConnectTypeStatus.ReadError }) Result.retry()
            else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching {
                Log.w(HC_READSET_LOG_TAG, "health_connect_bg_sync_failed error=${t::class.simpleName}")
            }
            Result.retry()
        } finally {
            lock.unlock()
        }
    }

    companion object {
        const val WORK_NAME: String = "hearthfit_health_connect_background_sync"
        private const val REPEAT_INTERVAL_HOURS: Long = 6L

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

internal fun mapSleepStage(stage: Int): String = when (stage) {
    SleepSessionRecord.STAGE_TYPE_AWAKE -> "awake"
    SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "awake_in_bed"
    SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "out_of_bed"
    SleepSessionRecord.STAGE_TYPE_SLEEPING -> "sleeping"
    SleepSessionRecord.STAGE_TYPE_LIGHT -> "light"
    SleepSessionRecord.STAGE_TYPE_DEEP -> "deep"
    SleepSessionRecord.STAGE_TYPE_REM -> "rem"
    else -> "unknown"
}
