package app.hearthfit.android.platform

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.WorkoutHealthClient
import app.hearthfit.core.WorkoutReadPrompt
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Strictly read-only Android Health Connect client.
 * Never requests or holds any Health Connect write permissions.
 */
class HealthConnectAdapter(
    context: Context,
    @Volatile
    private var permissionRequester: (suspend (Set<String>) -> Set<String>)? = null,
) : WorkoutHealthClient {
    private val appContext = context.applicationContext

    @Volatile
    private var _earliestReadDate: Instant? = null
    override val earliestReadDate: Instant?
        get() = _earliestReadDate

    val sdkStatus: Int
        get() = HealthConnectClient.getSdkStatus(appContext)

    override val available: Boolean
        get() = sdkStatus == HealthConnectClient.SDK_AVAILABLE

    private val client: HealthConnectClient?
        get() = if (available) {
            runCatching { HealthConnectClient.getOrCreate(appContext) }.getOrNull()
        } else {
            null
        }

    fun bindPermissionRequester(requester: (suspend (Set<String>) -> Set<String>)?) {
        permissionRequester = requester
    }

    override suspend fun workoutReadPrompt(): WorkoutReadPrompt {
        val hc = client ?: return WorkoutReadPrompt.unknown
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
        val hc = client ?: throw IllegalStateException("Health Connect is unavailable on this device.")
        val requested = readPermissions(includeMetrics)
        val granted = hc.permissionController.getGrantedPermissions()
        if (requested.all { it in granted }) return

        val requester = permissionRequester
            ?: throw IllegalStateException("No Health Connect permission launcher is currently attached.")
        requester(requested)
    }

    override suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout> {
        val hc = client ?: return emptyList()
        val granted = hc.permissionController.getGrantedPermissions()
        if (PERMISSION_READ_EXERCISE !in granted) {
            return emptyList()
        }

        val now = Instant.now()
        val preferredStart = now.minus(Duration.ofDays(DEFAULT_LOOKBACK_DAYS))
        val fallbackStart = now.minus(Duration.ofDays(FALLBACK_LOOKBACK_DAYS))

        val (sessions, windowStart) = try {
            readExerciseSessions(hc, preferredStart, now) to preferredStart
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            readExerciseSessions(hc, fallbackStart, now) to fallbackStart
        }
        _earliestReadDate = windowStart

        val canReadDistance = PERMISSION_READ_DISTANCE in granted
        val canReadCalories = includeMetrics && PERMISSION_READ_ACTIVE_CALORIES in granted
        val canReadHeartRate = includeMetrics && PERMISSION_READ_HEART_RATE in granted

        val ownPackage = appContext.packageName
        val sourceLabels = HashMap<String, String>()

        return sessions
            .sortedByDescending { it.startTime }
            .map { record ->
                val dataOriginPackage = record.metadata.dataOrigin.packageName
                val sourceName = sourceLabels.getOrPut(dataOriginPackage) {
                    resolveSourceLabel(dataOriginPackage)
                }
                val (defaultTitle, activity) = mapExerciseType(record.exerciseType)
                val title = record.title?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle
                val durationSeconds = Duration.between(record.startTime, record.endTime).toMillis() / 1000.0
                val stableId = stableUuidForRecord(record.metadata.id)

                val metrics = readOptionalMetrics(
                    client = hc,
                    startTime = record.startTime,
                    endTime = record.endTime,
                    readDistance = canReadDistance,
                    readCalories = canReadCalories,
                    readHeartRate = canReadHeartRate,
                )

                HealthWorkout(
                    id = stableId,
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
                )
            }
    }

    private suspend fun readExerciseSessions(
        client: HealthConnectClient,
        start: Instant,
        end: Instant,
    ): List<ExerciseSessionRecord> {
        val all = ArrayList<ExerciseSessionRecord>()
        var pageToken: String? = null
        var pages = 0
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = ExerciseSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageToken = pageToken,
                )
            )
            all.addAll(response.records)
            pageToken = response.pageToken
            pages += 1
        } while (pageToken != null && pages < MAX_PAGES)
        return all
    }

    private data class SessionMetrics(
        val distanceMeters: Double? = null,
        val kilocalories: Double? = null,
        val averageHeartRate: Double? = null,
        val maximumHeartRate: Double? = null,
    )

    /**
     * Optional metrics must never block a permitted workout read.
     */
    private suspend fun readOptionalMetrics(
        client: HealthConnectClient,
        startTime: Instant,
        endTime: Instant,
        readDistance: Boolean,
        readCalories: Boolean,
        readHeartRate: Boolean,
    ): SessionMetrics {
        if (!startTime.isBefore(endTime)) return SessionMetrics()
        val aggregateMetrics = buildSet {
            if (readDistance) add(DistanceRecord.DISTANCE_TOTAL)
            if (readCalories) add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
            if (readHeartRate) {
                add(HeartRateRecord.BPM_AVG)
                add(HeartRateRecord.BPM_MAX)
            }
        }
        if (aggregateMetrics.isEmpty()) return SessionMetrics()

        return try {
            val result = client.aggregate(
                AggregateRequest(
                    metrics = aggregateMetrics,
                    timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                )
            )
            SessionMetrics(
                distanceMeters = if (readDistance) result[DistanceRecord.DISTANCE_TOTAL]?.inMeters else null,
                kilocalories = if (readCalories) result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories else null,
                averageHeartRate = if (readHeartRate) result[HeartRateRecord.BPM_AVG]?.toDouble() else null,
                maximumHeartRate = if (readHeartRate) result[HeartRateRecord.BPM_MAX]?.toDouble() else null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            SessionMetrics()
        }
    }

    private fun resolveSourceLabel(packageName: String): String {
        if (packageName.isBlank()) return "Health Connect"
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
        private const val FALLBACK_LOOKBACK_DAYS = 30L
        private const val MAX_PAGES = 20

        val PERMISSION_READ_EXERCISE: String =
            HealthPermission.getReadPermission(ExerciseSessionRecord::class)

        val PERMISSION_READ_ACTIVE_CALORIES: String =
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)

        val PERMISSION_READ_HEART_RATE: String =
            HealthPermission.getReadPermission(HeartRateRecord::class)

        val PERMISSION_READ_DISTANCE: String =
            HealthPermission.getReadPermission(DistanceRecord::class)

        /** Base read-only workout permission set (never includes any write permission). */
        val WORKOUT_READ_PERMISSIONS: Set<String> = setOf(
            PERMISSION_READ_EXERCISE,
        )

        /** Expanded read-only workout + metrics permission set (never includes any write permission). */
        val METRICS_READ_PERMISSIONS: Set<String> = setOf(
            PERMISSION_READ_EXERCISE,
            PERMISSION_READ_ACTIVE_CALORIES,
            PERMISSION_READ_HEART_RATE,
            PERMISSION_READ_DISTANCE,
        )

        fun readPermissions(includeMetrics: Boolean): Set<String> =
            if (includeMetrics) METRICS_READ_PERMISSIONS else WORKOUT_READ_PERMISSIONS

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
