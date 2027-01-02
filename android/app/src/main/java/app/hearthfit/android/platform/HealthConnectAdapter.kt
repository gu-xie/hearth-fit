package app.hearthfit.android.platform

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import app.hearthfit.core.CardioWorkoutSamples
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.HealthConnectReadException
import app.hearthfit.core.HealthConnectTypeSummary
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.WorkoutAutoRater
import app.hearthfit.core.WorkoutHealthClient
import app.hearthfit.core.WorkoutReadPrompt
import app.hearthfit.core.WorkoutSourceName
import app.hearthfit.core.classifyThrowable
import app.hearthfit.core.formatHealthConnectFailure
import app.hearthfit.core.formatMissingPermissionReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.reflect.KClass

private const val HC_ADAPTER_LOG_TAG = "HearthFitHealthConnect"

/**
 * Compatibility facade over [HealthConnectReadSet] exposing the exact 26-permission Bevel-parity
 * read-only Health Connect permission catalog matching AndroidManifest.xml 1:1.
 *
 * Strictly read-only (zero WRITE_* permissions, zero deferred v1.1 types, and exercise routes
 * remain behind foreground per-session ExerciseRouteRequestContract consent).
 */
object HealthConnectV1Permissions {
    val READ_EXERCISE: String = HealthConnectReadSet.READ_EXERCISE
    val READ_SLEEP: String = HealthConnectReadSet.READ_SLEEP
    val READ_HEART_RATE: String = HealthConnectReadSet.READ_HEART_RATE
    val READ_HEART_RATE_VARIABILITY: String = HealthConnectReadSet.READ_HEART_RATE_VARIABILITY
    val READ_RESTING_HEART_RATE: String = HealthConnectReadSet.READ_RESTING_HEART_RATE
    val READ_STEPS: String = HealthConnectReadSet.READ_STEPS
    val READ_ACTIVE_CALORIES: String = HealthConnectReadSet.READ_ACTIVE_CALORIES_BURNED
    val READ_TOTAL_CALORIES: String = HealthConnectReadSet.READ_TOTAL_CALORIES_BURNED
    val READ_DISTANCE: String = HealthConnectReadSet.READ_DISTANCE
    val READ_ELEVATION_GAINED: String = HealthConnectReadSet.READ_ELEVATION_GAINED

    /** All 23 data-type read permissions (strictly read-only). */
    val DATA_READ_PERMISSIONS: Set<String> = HealthConnectReadSet.DATA_READ_PERMISSIONS

    /** History read permission (>30 days on Android 14+ Health Connect). */
    val HISTORY_READ_PERMISSION: String = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY

    /** Background read permission (WorkManager periodic sync when granted). */
    val BACKGROUND_READ_PERMISSION: String = HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND

    /** Exact 26 Health Connect read permissions matching AndroidManifest.xml 1:1. */
    val ALL_READ_PERMISSIONS: Set<String> = HealthConnectReadSet.ALL_26_READ_PERMISSIONS

    fun requestedPermissions(
        historyFeatureSupported: Boolean,
        skinTemperatureSupported: Boolean = false,
        backgroundSupported: Boolean = false,
        activityIntensitySupported: Boolean = false,
    ): Set<String> = HealthConnectReadSet.bulkRequestPermissions(
        HealthConnectFeatureSupport(
            skinTemperature = skinTemperatureSupported,
            history = historyFeatureSupported,
            background = backgroundSupported,
            activityIntensity = activityIntensitySupported,
        ),
    )

    fun displayName(permission: String): String = HealthConnectReadSet.displayName(permission)
}

data class ReadWindowResult(
    val effectiveStart: Instant,
    val historyLimited: Boolean,
)

/**
 * Pure read-window clamp enforcing Android 14+ Health Connect's 30-day lookback cap
 * whenever `READ_HEALTH_DATA_HISTORY` is not granted (with a 1-minute safety buffer inside
 * the 30-day boundary to avoid sub-second clock-drift SecurityExceptions).
 */
fun computeReadWindow(
    requestedStart: Instant,
    now: Instant,
    hasHistoryPermission: Boolean,
): ReadWindowResult {
    require(requestedStart.isBefore(now)) {
        "requestedStart ($requestedStart) must be before now ($now)"
    }
    if (hasHistoryPermission) {
        return ReadWindowResult(effectiveStart = requestedStart, historyLimited = false)
    }
    val safeThirtyDayStart = now
        .minus(Duration.ofDays(HEALTH_CONNECT_NO_HISTORY_LOOKBACK_DAYS))
        .plus(Duration.ofMinutes(1))
    return if (requestedStart.isBefore(safeThirtyDayStart)) {
        ReadWindowResult(effectiveStart = safeThirtyDayStart, historyLimited = true)
    } else {
        ReadWindowResult(effectiveStart = requestedStart, historyLimited = false)
    }
}

private const val HEALTH_CONNECT_NO_HISTORY_LOOKBACK_DAYS = 30L

data class HealthConnectSleepSample(
    val id: String,
    val source: String,
    val startTime: Instant,
    val endTime: Instant,
    val asleepMinutes: Int,
    val stageCount: Int,
    val stages: List<RawSleepStageDto> = emptyList(),
    val startOffsetSec: Int? = null,
    val endOffsetSec: Int? = null,
)

data class HealthConnectHrvRmssdSample(
    val id: String,
    val source: String,
    val time: Instant,
    val rmssdMillis: Double,
)

data class HealthConnectRhrSample(
    val id: String,
    val source: String,
    val time: Instant,
    val beatsPerMinute: Long,
)

data class HealthConnectV1Signals(
    val windowStart: Instant,
    val windowEnd: Instant,
    val historyLimited: Boolean,
    val sleepSessions: List<HealthConnectSleepSample>,
    val hrvRmssdSamples: List<HealthConnectHrvRmssdSample>,
    val restingHeartRateSamples: List<HealthConnectRhrSample>,
    val totalSteps: Long?,
    val grantedPermissions: Set<String>,
    val missingPermissionLabels: List<String>,
)

/**
 * Strictly read-only Android Health Connect client.
 * Never requests or holds any Health Connect write permissions.
 */
class HealthConnectAdapter(
    context: Context,
    @Volatile
    private var permissionRequester: (suspend (Set<String>) -> Set<String>)? = null,
) : WorkoutHealthClient {
    override val uiContext = Dispatchers.Main.immediate
    override val importContext = Dispatchers.IO.limitedParallelism(1)
    private val appContext = context.applicationContext
    private val imports = (appContext as? app.hearthfit.android.HearthFitApplication)?.imports ?: ImportGate()
    private val changeTokenStore = HealthConnectChangeTokenStore(appContext)

    @Volatile
    private var _earliestReadDate: Instant? = null
    override val earliestReadDate: Instant?
        get() = _earliestReadDate

    @Volatile
    private var _historyPermissionMissing: Boolean = false
    val historyPermissionMissing: Boolean
        get() = _historyPermissionMissing

    @Volatile
    private var _lastClientError: String? = null

    val sdkStatus: Int
        get() = HealthConnectClient.getSdkStatus(appContext)

    override fun sdkAvailability(): HealthConnectAvailability = when (sdkStatus) {
        HealthConnectClient.SDK_AVAILABLE -> {
            try {
                HealthConnectClient.getOrCreate(appContext)
                _lastClientError = null
                HealthConnectAvailability.Available
            } catch (t: Throwable) {
                val (_, detail) = classifyThrowable(t)
                _lastClientError = detail
                HealthConnectAvailability.Error
            }
        }
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
            _lastClientError = null
            HealthConnectAvailability.UpdateRequired
        }
        else -> {
            _lastClientError = null
            HealthConnectAvailability.NotInstalled
        }
    }

    override fun sdkAvailabilityDetail(): String? = _lastClientError

    override val available: Boolean
        get() = sdkAvailability() == HealthConnectAvailability.Available

    private fun requireClient(): HealthConnectClient = when (sdkAvailability()) {
        HealthConnectAvailability.Available -> {
            try {
                HealthConnectClient.getOrCreate(appContext).also { _lastClientError = null }
            } catch (t: Throwable) {
                val (_, detail) = classifyThrowable(t)
                _lastClientError = detail
                throw HealthConnectReadException(
                    kind = HealthConnectFailureKind.ReadError,
                    message = detail,
                    cause = t,
                )
            }
        }
        HealthConnectAvailability.UpdateRequired -> throw HealthConnectReadException(
            kind = HealthConnectFailureKind.UpdateRequired,
            message = formatHealthConnectFailure(HealthConnectFailureKind.UpdateRequired),
        )
        HealthConnectAvailability.NotInstalled -> throw HealthConnectReadException(
            kind = HealthConnectFailureKind.NotInstalled,
            message = formatHealthConnectFailure(HealthConnectFailureKind.NotInstalled),
        )
        HealthConnectAvailability.Error -> throw HealthConnectReadException(
            kind = HealthConnectFailureKind.ReadError,
            message = _lastClientError ?: "Health Connect client initialization failed.",
        )
    }

    fun bindPermissionRequester(requester: (suspend (Set<String>) -> Set<String>)?) {
        permissionRequester = requester
    }

    fun detectFeatureSupport(): HealthConnectFeatureSupport {
        val hc = runCatching { requireClient() }.getOrNull() ?: return HealthConnectFeatureSupport()
        val skinTemp = runCatching {
            hc.features.getFeatureStatus(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        }.getOrDefault(false)
        val history = runCatching {
            hc.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        }.getOrDefault(false)
        val background = runCatching {
            hc.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        }.getOrDefault(false)
        val support = HealthConnectFeatureSupport(
            skinTemperature = skinTemp,
            history = history,
            background = background,
            // ActivityIntensityRecord / FEATURE_ACTIVITY_INTENSITY require connect-client 1.2+ (compileSdk 36).
            activityIntensity = false,
        )
        val unavailable = HealthConnectReadSet.unavailableFeaturePermissions(support)
        if (unavailable.isNotEmpty()) {
            runCatching {
                Log.i(HC_ADAPTER_LOG_TAG, "health_connect_feature_gated_off permissions=${unavailable.joinToString(",")}")
            }
        }
        return support
    }

    internal fun historySource(): HealthHistorySource =
        HealthConnectIncrementalReader(requireClient(), changeTokenStore, ::resolveSourceLabel).historySource()

    internal suspend fun requestHistoryAccess() {
        if (isHistoryFeatureSupported() && PERMISSION_READ_HISTORY !in getGrantedPermissions()) {
            requireNotNull(permissionRequester)(setOf(PERMISSION_READ_HISTORY))
        }
    }

    fun isHistoryFeatureSupported(): Boolean = detectFeatureSupport().history

    fun requestedPermissions(): Set<String> =
        HealthConnectReadSet.bulkRequestPermissions(detectFeatureSupport())

    suspend fun getGrantedPermissions(): Set<String> =
        requireClient().permissionController.getGrantedPermissions()

    override suspend fun inspectDiagnostics(includeMetrics: Boolean): HealthConnectDiagnostics {
        val availability = sdkAvailability()
        if (availability != HealthConnectAvailability.Available) {
            val kind = when (availability) {
                HealthConnectAvailability.UpdateRequired -> HealthConnectFailureKind.UpdateRequired
                HealthConnectAvailability.NotInstalled -> HealthConnectFailureKind.NotInstalled
                HealthConnectAvailability.Error -> HealthConnectFailureKind.ReadError
                HealthConnectAvailability.Available -> null
            }
            val detail = _lastClientError
            val reason = kind?.let { formatHealthConnectFailure(it, detail = detail) }
            return HealthConnectDiagnostics(
                availability = availability,
                failureKind = kind,
                failureDetail = detail,
                inlineReason = reason,
            )
        }

        val hc = requireClient()
        val featureSupport = detectFeatureSupport()
        val requested = HealthConnectReadSet.bulkRequestPermissions(featureSupport)
        val granted = hc.permissionController.getGrantedPermissions()

        HealthConnectBackgroundSyncWorker.scheduleOrCancel(
            context = appContext,
            backgroundPermissionGranted = HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND in granted,
        )

        val missingAll = requested.filter { it !in granted }
        val missingData = missingAll.filter {
            it != HealthConnectReadSet.READ_HEALTH_DATA_HISTORY &&
                it != HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND
        }
        val historyMissing = featureSupport.history &&
            HealthConnectReadSet.READ_HEALTH_DATA_HISTORY !in granted
        _historyPermissionMissing = historyMissing

        val missingLabels = missingAll.map(HealthConnectReadSet::displayName)
        val missingDataLabels = missingData.map(HealthConnectReadSet::displayName)

        val (failureKind, inlineReason) = when {
            missingDataLabels.isNotEmpty() -> HealthConnectFailureKind.PermissionMissing to
                formatMissingPermissionReason(missingDataLabels)
            historyMissing -> HealthConnectFailureKind.HistoryPermissionMissing to
                formatHealthConnectFailure(HealthConnectFailureKind.HistoryPermissionMissing)
            else -> null to null
        }

        return HealthConnectDiagnostics(
            availability = HealthConnectAvailability.Available,
            grantedPermissions = granted,
            requestedPermissions = requested,
            missingPermissionLabels = missingLabels,
            historyPermissionMissing = historyMissing,
            failureKind = failureKind,
            failureDetail = null,
            inlineReason = inlineReason,
        )
    }

    override suspend fun readTypeSummaries(): List<HealthConnectTypeSummary> {
        val hc = runCatching { requireClient() }.getOrNull() ?: return emptyList()
        val featureSupport = detectFeatureSupport()
        val granted = hc.permissionController.getGrantedPermissions()
        val now = Instant.now()
        val reader = HealthConnectIncrementalReader(
            client = hc,
            tokenStore = changeTokenStore,
            sourceLabelResolver = ::resolveSourceLabel,
            awaitScreen = imports::awaitScreen,
        )
        return reader.readTypeSummaries(
            grantedPermissions = granted,
            featureSupport = featureSupport,
            requestedStart = now.minus(Duration.ofDays(DEFAULT_LOOKBACK_DAYS)),
            now = now,
        )
    }

    /**
     * Runs Phase A incremental change-token read across ALL granted ship-list types and
     * returns the canonical §11 [HealthConnectVaultSyncBatch] + per-type summaries.
     */
    suspend fun syncIncrementalToVaultPayload(
        lookbackDays: Long = DEFAULT_LOOKBACK_DAYS,
        now: Instant = Instant.now(),
        recentReady: suspend () -> Unit = {},
        persist: suspend (HealthConnectVaultSyncBatch) -> Unit,
    ): HealthConnectIncrementalSyncResult {
        val hc = requireClient()
        val featureSupport = detectFeatureSupport()
        val granted = hc.permissionController.getGrantedPermissions()
        HealthConnectBackgroundSyncWorker.scheduleOrCancel(
            context = appContext,
            backgroundPermissionGranted = HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND in granted,
        )
        val reader = HealthConnectIncrementalReader(
            client = hc,
            tokenStore = changeTokenStore,
            sourceLabelResolver = ::resolveSourceLabel,
            awaitScreen = imports::awaitScreen,
        )
        return reader.syncIncremental(
            recentReady = recentReady,
            persist = persist,
            grantedPermissions = granted,
            featureSupport = featureSupport,
            requestedStart = now.minus(Duration.ofDays(lookbackDays)),
            now = now,
        )
    }

    override suspend fun workoutReadPrompt(): WorkoutReadPrompt {
        if (sdkAvailability() != HealthConnectAvailability.Available) {
            return WorkoutReadPrompt.unknown
        }
        val hc = runCatching { requireClient() }.getOrNull() ?: return WorkoutReadPrompt.unknown
        val granted = try {
            hc.permissionController.getGrantedPermissions()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return WorkoutReadPrompt.unknown
        }
        return if (WORKOUT_READ_PERMISSIONS.all { it in granted }) {
            WorkoutReadPrompt.unnecessary
        } else {
            WorkoutReadPrompt.needed
        }
    }

    override suspend fun authorize(includeMetrics: Boolean) {
        val hc = requireClient()
        val featureSupport = detectFeatureSupport()
        val requested = HealthConnectReadSet.bulkRequestPermissions(featureSupport)
        val currentlyGranted = hc.permissionController.getGrantedPermissions()
        if (requested.all { it in currentlyGranted }) {
            HealthConnectBackgroundSyncWorker.scheduleOrCancel(
                context = appContext,
                backgroundPermissionGranted = HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND in currentlyGranted,
            )
            return
        }

        val requester = permissionRequester
            ?: throw HealthConnectReadException(
                kind = HealthConnectFailureKind.ReadError,
                message = "No Health Connect permission launcher is currently attached.",
            )
        requester(requested)

        // Always re-query actual granted permissions from Health Connect after the prompt finishes.
        val afterGranted = hc.permissionController.getGrantedPermissions()
        HealthConnectBackgroundSyncWorker.scheduleOrCancel(
            context = appContext,
            backgroundPermissionGranted = HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND in afterGranted,
        )
        if (HealthConnectReadSet.READ_EXERCISE !in afterGranted) {
            val missingDataLabels = requested
                .filter {
                    it !in afterGranted &&
                        it != HealthConnectReadSet.READ_HEALTH_DATA_HISTORY &&
                        it != HealthConnectReadSet.READ_HEALTH_DATA_IN_BACKGROUND
                }
                .map(HealthConnectReadSet::displayName)
                .ifEmpty { listOf(HealthConnectReadSet.displayName(HealthConnectReadSet.READ_EXERCISE)) }
            throw HealthConnectReadException(
                kind = HealthConnectFailureKind.PermissionMissing,
                missingPermissionLabels = missingDataLabels,
                message = formatMissingPermissionReason(missingDataLabels),
            )
        }
    }

    override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> {
        val now = Instant.now()
        val requestedStart = now.minus(Duration.ofDays(DEFAULT_LOOKBACK_DAYS))
        return workouts(since = requestedStart, now = now, includeMetrics = includeMetrics)
    }

    suspend fun workouts(
        since: Instant,
        now: Instant = Instant.now(),
        includeMetrics: Boolean = true,
    ): List<HealthWorkout> {
        val hc = requireClient()
        val granted = hc.permissionController.getGrantedPermissions()
        if (HealthConnectReadSet.READ_EXERCISE !in granted) {
            val missing = listOf(HealthConnectReadSet.displayName(HealthConnectReadSet.READ_EXERCISE))
            throw HealthConnectReadException(
                kind = HealthConnectFailureKind.PermissionMissing,
                missingPermissionLabels = missing,
                message = formatMissingPermissionReason(missing),
            )
        }

        val hasHistoryPermission = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY in granted
        val window = computeReadWindow(
            requestedStart = since,
            now = now,
            hasHistoryPermission = hasHistoryPermission,
        )
        _historyPermissionMissing = window.historyLimited

        _earliestReadDate = window.effectiveStart

        val canReadDistance = HealthConnectReadSet.READ_DISTANCE in granted
        val canReadElevation = HealthConnectReadSet.READ_ELEVATION_GAINED in granted
        val canReadActiveCalories = includeMetrics && HealthConnectReadSet.READ_ACTIVE_CALORIES_BURNED in granted
        val canReadTotalCalories = includeMetrics && HealthConnectReadSet.READ_TOTAL_CALORIES_BURNED in granted
        val canReadHeartRate = includeMetrics && HealthConnectReadSet.READ_HEART_RATE in granted

        val metricsReader = HealthConnectWorkoutMetricsReader(hc, imports::awaitScreen)
        val ownPackage = appContext.packageName
        val sourceLabels = HashMap<String, String>()

        return mapRecords(hc, ExerciseSessionRecord::class, window.effectiveStart, now) { record ->
            imports.awaitScreen()
            val dataOriginPackage = record.metadata.dataOrigin.packageName
            val sourceName = sourceLabels.getOrPut(dataOriginPackage) {
                resolveSourceLabel(dataOriginPackage)
            }
            val (defaultTitle, activity) = mapExerciseType(record.exerciseType)
            val title = record.title?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle
            val durationSeconds = Duration.between(record.startTime, record.endTime).toMillis() / 1000.0
            val stableId = stableUuidForRecord(record.metadata.id)

            val metrics = metricsReader.readSessionMetrics(
                activity = activity,
                startTime = record.startTime,
                endTime = record.endTime,
                durationSeconds = durationSeconds,
                dataOrigin = record.metadata.dataOrigin,
                readDistance = canReadDistance,
                readActiveCalories = canReadActiveCalories,
                readTotalCalories = canReadTotalCalories,
                readHeartRate = canReadHeartRate,
                readElevation = canReadElevation,
            )

            val baseWorkout = HealthWorkout(
                id = stableId,
                hiking = if (activity == HealthWorkout.Activity.legs) {
                    record.exerciseType == ExerciseSessionRecord.EXERCISE_TYPE_HIKING
                } else null,
                indoor = record.exerciseType == ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY ||
                    record.exerciseType == ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL,
                title = title,
                activity = activity,
                source = sourceName,
                startedAt = record.startTime,
                endedAt = record.endTime,
                duration = durationSeconds,
                distanceMeters = metrics.distanceMeters,
                kilocalories = if (includeMetrics) metrics.kilocalories else null,
                fromHearthFit = dataOriginPackage == ownPackage,
                averageHeartRate = if (includeMetrics) metrics.averageHeartRate else null,
                maximumHeartRate = if (includeMetrics) metrics.maximumHeartRate else null,
                effortScore = null,
                elevationGainMeters = metrics.elevationGainMeters,
                rawSource = dataOriginPackage,
                caloriesKind = if (includeMetrics) metrics.calories?.kind else null,
                caloriesLabel = if (includeMetrics) metrics.calories?.label else null,
            )
            if (includeMetrics) {
                baseWorkout.copy(autoRating = WorkoutAutoRater.rate(baseWorkout))
            } else {
                baseWorkout
            }
        }.sortedByDescending { it.startedAt }
    }

    // A foreground detail read must match the exact session, not just an overlapping time window.
    suspend fun reportSession(w: HealthWorkout): ExerciseSessionRecord? =
        mapRecords(requireClient(), ExerciseSessionRecord::class, w.startedAt, w.endedAt) { it }
            .firstOrNull { stableUuidForRecord(it.metadata.id) == w.id }

    override suspend fun cardioDetailSamples(
        workout: HealthWorkout,
        includeMetrics: Boolean,
    ): CardioWorkoutSamples {
        val hc = runCatching { requireClient() }.getOrNull() ?: return CardioWorkoutSamples()
        val granted = try {
            hc.permissionController.getGrantedPermissions()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return CardioWorkoutSamples()
        }
        return HealthConnectWorkoutMetricsReader(hc, imports::awaitScreen).readCardioDetailSamples(
            workout = workout,
            grantedPermissions = granted,
            includeMetrics = includeMetrics,
        )
    }

    /**
     * Reads v1 overnight & daily health signals (`SleepSessionRecord`,
     * `HeartRateVariabilityRmssdRecord`, `RestingHeartRateRecord`, `StepsRecord`) gated strictly
     * per granted permission and clamped via [computeReadWindow] when history permission is off.
     */
    suspend fun readV1HealthSignals(
        since: Instant,
        now: Instant = Instant.now(),
    ): HealthConnectV1Signals {
        val hc = requireClient()
        val granted = hc.permissionController.getGrantedPermissions()
        val hasHistoryPermission = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY in granted
        val window = computeReadWindow(
            requestedStart = since,
            now = now,
            hasHistoryPermission = hasHistoryPermission,
        )
        _historyPermissionMissing = window.historyLimited
        _earliestReadDate = window.effectiveStart

        val sourceLabels = HashMap<String, String>()
        fun sourceFor(pkg: String): String =
            sourceLabels.getOrPut(pkg) { resolveSourceLabel(pkg) }

        val sleepSessions = if (HealthConnectReadSet.READ_SLEEP in granted) {
            mapRecords(hc, SleepSessionRecord::class, window.effectiveStart, now) { record ->
                val asleepMinutes = computeSleepAsleepMinutes(record)
                HealthConnectSleepSample(
                    id = record.metadata.id,
                    source = sourceFor(record.metadata.dataOrigin.packageName),
                    startTime = record.startTime,
                    endTime = record.endTime,
                    asleepMinutes = asleepMinutes,
                    stageCount = record.stages.size,
                    stages = record.stages.map {
                        RawSleepStageDto(it.startTime.toString(), it.endTime.toString(), mapSleepStage(it.stage))
                    },
                    startOffsetSec = record.startZoneOffset?.totalSeconds,
                    endOffsetSec = record.endZoneOffset?.totalSeconds,
                )
            }
        } else {
            emptyList()
        }

        val hrvSamples = if (HealthConnectReadSet.READ_HEART_RATE_VARIABILITY in granted) {
            mapRecords(hc, HeartRateVariabilityRmssdRecord::class, window.effectiveStart, now) { record ->
                HealthConnectHrvRmssdSample(
                    id = record.metadata.id,
                    source = sourceFor(record.metadata.dataOrigin.packageName),
                    time = record.time,
                    rmssdMillis = record.heartRateVariabilityMillis,
                )
            }
        } else {
            emptyList()
        }

        val rhrSamples = if (HealthConnectReadSet.READ_RESTING_HEART_RATE in granted) {
            mapRecords(hc, RestingHeartRateRecord::class, window.effectiveStart, now) { record ->
                HealthConnectRhrSample(
                    id = record.metadata.id,
                    source = sourceFor(record.metadata.dataOrigin.packageName),
                    time = record.time,
                    beatsPerMinute = record.beatsPerMinute,
                )
            }
        } else {
            emptyList()
        }

        val totalSteps = if (HealthConnectReadSet.READ_STEPS in granted) {
            val agg = hc.aggregate(
                AggregateRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(window.effectiveStart, now),
                ),
            )
            agg[StepsRecord.COUNT_TOTAL]
        } else {
            null
        }

        val signalPermissions = listOf(
            HealthConnectReadSet.READ_SLEEP,
            HealthConnectReadSet.READ_HEART_RATE_VARIABILITY,
            HealthConnectReadSet.READ_RESTING_HEART_RATE,
            HealthConnectReadSet.READ_STEPS,
        )
        val missingLabels = signalPermissions
            .filter { it !in granted }
            .map(HealthConnectReadSet::displayName)

        return HealthConnectV1Signals(
            windowStart = window.effectiveStart,
            windowEnd = now,
            historyLimited = window.historyLimited,
            sleepSessions = sleepSessions,
            hrvRmssdSamples = hrvSamples,
            restingHeartRateSamples = rhrSamples,
            totalSteps = totalSteps,
            grantedPermissions = granted,
            missingPermissionLabels = missingLabels,
        )
    }

    private fun computeSleepAsleepMinutes(record: SleepSessionRecord): Int {
        val asleepStages = record.stages.filter { stage ->
            stage.stage == SleepSessionRecord.STAGE_TYPE_SLEEPING ||
                stage.stage == SleepSessionRecord.STAGE_TYPE_LIGHT ||
                stage.stage == SleepSessionRecord.STAGE_TYPE_DEEP ||
                stage.stage == SleepSessionRecord.STAGE_TYPE_REM
        }
        val millis = if (asleepStages.isNotEmpty()) {
            asleepStages.sumOf { stage ->
                Duration.between(stage.startTime, stage.endTime).toMillis().coerceAtLeast(0L)
            }
        } else {
            Duration.between(record.startTime, record.endTime).toMillis().coerceAtLeast(0L)
        }
        return (millis / 60_000L).toInt().coerceAtLeast(0)
    }

    private suspend fun <T : Record, R> mapRecords(
        client: HealthConnectClient,
        recordType: KClass<T>,
        start: Instant,
        end: Instant,
        transform: suspend (T) -> R,
    ): List<R> {
        require(start.isBefore(end)) { "start ($start) must be before end ($end)" }
        val mapped = ArrayList<R>()
        var pageToken: String? = null
        var pages = 0
        do {
            imports.awaitScreen()
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageToken = pageToken,
                ),
            )
            for (record in response.records) mapped.add(transform(record))
            pageToken = response.pageToken
            pages += 1
        } while (pageToken != null && pages < MAX_PAGES)
        return mapped
    }

    private fun resolveSourceLabel(packageName: String): String {
        if (packageName.isBlank()) return "Health Connect"
        WorkoutSourceName.knownDisplayName(packageName)?.let { return it }
        return runCatching {
            val pm = appContext.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() }
        }.getOrNull() ?: packageName
    }

    private fun stableUuidForRecord(recordId: String): UUID =
        runCatching { UUID.fromString(recordId) }
            .getOrElse { UUID.nameUUIDFromBytes(recordId.toByteArray(Charsets.UTF_8)) }

    companion object {
        private const val DEFAULT_LOOKBACK_DAYS = 90L
        private const val MAX_PAGES = 20

        val PERMISSION_READ_EXERCISE: String = HealthConnectReadSet.READ_EXERCISE
        val PERMISSION_READ_SLEEP: String = HealthConnectReadSet.READ_SLEEP
        val PERMISSION_READ_ACTIVE_CALORIES: String = HealthConnectReadSet.READ_ACTIVE_CALORIES_BURNED
        val PERMISSION_READ_HEART_RATE: String = HealthConnectReadSet.READ_HEART_RATE
        val PERMISSION_READ_HEART_RATE_VARIABILITY: String = HealthConnectReadSet.READ_HEART_RATE_VARIABILITY
        val PERMISSION_READ_RESTING_HEART_RATE: String = HealthConnectReadSet.READ_RESTING_HEART_RATE
        val PERMISSION_READ_STEPS: String = HealthConnectReadSet.READ_STEPS
        val PERMISSION_READ_DISTANCE: String = HealthConnectReadSet.READ_DISTANCE
        val PERMISSION_READ_ELEVATION_GAINED: String = HealthConnectReadSet.READ_ELEVATION_GAINED
        val PERMISSION_READ_HISTORY: String = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY

        /** Base read-only workout permission check (never includes any write permission). */
        val WORKOUT_READ_PERMISSIONS: Set<String> = setOf(
            PERMISSION_READ_EXERCISE,
        )

        /** Full read-only data permissions (never includes any write permission). */
        val METRICS_READ_PERMISSIONS: Set<String> = HealthConnectReadSet.DATA_READ_PERMISSIONS

        fun readPermissions(
            includeMetrics: Boolean,
            historyFeatureSupported: Boolean = true,
            skinTemperatureSupported: Boolean = false,
            backgroundSupported: Boolean = false,
            activityIntensitySupported: Boolean = false,
        ): Set<String> = HealthConnectReadSet.bulkRequestPermissions(
            HealthConnectFeatureSupport(
                skinTemperature = skinTemperatureSupported,
                history = historyFeatureSupported,
                background = backgroundSupported,
                activityIntensity = activityIntensitySupported,
            ),
        )

        fun createPermissionContract(): ActivityResultContract<Set<String>, Set<String>> =
            PermissionController.createRequestPermissionResultContract()

        fun mapExerciseType(exerciseType: Int): Pair<String, HealthWorkout.Activity> = when (exerciseType) {
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Running" to HealthWorkout.Activity.run

            ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Walking" to HealthWorkout.Activity.walk

            ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Hiking" to HealthWorkout.Activity.legs

            ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Cycling" to HealthWorkout.Activity.ride

            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER,
            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "Swimming" to HealthWorkout.Activity.swim

            ExerciseSessionRecord.EXERCISE_TYPE_ROWING,
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "Rowing" to HealthWorkout.Activity.row

            ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING,
            ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE -> "Stair climbing" to HealthWorkout.Activity.legs

            ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> "Elliptical" to HealthWorkout.Activity.legs
            ExerciseSessionRecord.EXERCISE_TYPE_SKIING -> "Skiing" to HealthWorkout.Activity.legs
            ExerciseSessionRecord.EXERCISE_TYPE_SNOWBOARDING -> "Snowboarding" to HealthWorkout.Activity.legs
            ExerciseSessionRecord.EXERCISE_TYPE_SNOWSHOEING -> "Snowshoeing" to HealthWorkout.Activity.legs
            ExerciseSessionRecord.EXERCISE_TYPE_SKATING -> "Skating" to HealthWorkout.Activity.legs
            ExerciseSessionRecord.EXERCISE_TYPE_ICE_SKATING -> "Ice skating" to HealthWorkout.Activity.legs

            ExerciseSessionRecord.EXERCISE_TYPE_PADDLING -> "Paddling" to HealthWorkout.Activity.upper
            ExerciseSessionRecord.EXERCISE_TYPE_WHEELCHAIR -> "Wheelchair" to HealthWorkout.Activity.upper

            ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
            ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "Strength training" to HealthWorkout.Activity.strength

            ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> "Functional strength" to HealthWorkout.Activity.strength

            ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING ->
                "High intensity intervals" to HealthWorkout.Activity.mixed

            ExerciseSessionRecord.EXERCISE_TYPE_BOOT_CAMP -> "Boot camp" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_EXERCISE_CLASS -> "Exercise class" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_DANCING -> "Dancing" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_BOXING -> "Boxing" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "Martial arts" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_ROCK_CLIMBING -> "Climbing" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON -> "Badminton" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL -> "Basketball" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_FENCING -> "Fencing" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AMERICAN -> "American football" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AUSTRALIAN -> "Australian football" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_GYMNASTICS -> "Gymnastics" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_HANDBALL -> "Handball" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_ICE_HOCKEY -> "Hockey" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_ROLLER_HOCKEY -> "Roller hockey" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_RACQUETBALL -> "Racquetball" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_RUGBY -> "Rugby" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_SOCCER -> "Soccer" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_SQUASH -> "Squash" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_SURFING -> "Surfing" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_TENNIS -> "Tennis" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_VOLLEYBALL -> "Volleyball" to HealthWorkout.Activity.mixed
            ExerciseSessionRecord.EXERCISE_TYPE_WATER_POLO -> "Water polo" to HealthWorkout.Activity.mixed

            ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_PILATES -> "Pilates" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING -> "Stretching" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_GUIDED_BREATHING -> "Guided breathing" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_BASEBALL -> "Baseball" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_SOFTBALL -> "Softball" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_CRICKET -> "Cricket" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_FRISBEE_DISC -> "Disc sports" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_GOLF -> "Golf" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_PARAGLIDING -> "Paragliding" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_SAILING -> "Sailing" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_SCUBA_DIVING -> "Diving" to HealthWorkout.Activity.other
            ExerciseSessionRecord.EXERCISE_TYPE_TABLE_TENNIS -> "Table tennis" to HealthWorkout.Activity.other

            else -> "Workout" to HealthWorkout.Activity.other
        }
    }
}

/**
 * Deterministic synthetic Health Connect client for UI testing.
 * Keeps sample UUIDs stable across relaunches so local reviews match the same synthetic workout.
 */
class FixtureHealthClient(
    private val strengthTitle: String = "Strength training",
    private val strengthActivity: HealthWorkout.Activity = HealthWorkout.Activity.strength,
    private val now: Instant = Instant.now(),
) : WorkoutHealthClient {
    override val available: Boolean = true

    private val strengthId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val runId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val rideId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val ownId = UUID.fromString("00000000-0000-4000-8000-000000000004")

    override suspend fun workoutReadPrompt(): WorkoutReadPrompt = WorkoutReadPrompt.unnecessary

    override suspend fun authorize(includeMetrics: Boolean) = Unit

    override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> {
        val recent = now.minusSeconds(1200)
        val date = now.minusSeconds(7200)
        val lastWeek = date.minusSeconds(7L * 86_400L)
        val running = HealthWorkout(
            id = runId,
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Test Watch",
            startedAt = date.minusSeconds(1800),
            endedAt = date,
            duration = 1800.0,
            distanceMeters = 5000.0,
            kilocalories = if (includeMetrics) 320.0 else null,
        )
        return listOf(
            HealthWorkout(
                id = strengthId,
                title = strengthTitle,
                activity = strengthActivity,
                source = "Test Watch",
                startedAt = recent.minusSeconds(2700),
                endedAt = recent,
                duration = 2700.0,
                kilocalories = if (includeMetrics) 285.0 else null,
                averageHeartRate = if (includeMetrics) 132.0 else null,
                maximumHeartRate = if (includeMetrics) 165.0 else null,
                effortScore = if (includeMetrics) 7.0 else null,
            ),
            running,
            running,
            HealthWorkout(
                id = rideId,
                title = "Cycling",
                activity = HealthWorkout.Activity.ride,
                source = "Test Bike",
                startedAt = lastWeek.minusSeconds(3600),
                endedAt = lastWeek,
                duration = 3600.0,
                distanceMeters = 22000.0,
            ),
            HealthWorkout(
                id = ownId,
                title = "Strength training",
                activity = HealthWorkout.Activity.strength,
                source = "Hearth Fit",
                startedAt = date.minusSeconds(180),
                endedAt = date,
                duration = 180.0,
                fromHearthFit = true,
            ),
        )
    }

    companion object {
        fun coreFixture(now: Instant = Instant.now()): FixtureHealthClient =
            FixtureHealthClient(
                strengthTitle = "Core training",
                strengthActivity = HealthWorkout.Activity.core,
                now = now,
            )
    }
}
