package app.hearthfit.android.platform

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.CyclingPedalingCadenceRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsCadenceRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import app.hearthfit.core.CadenceSample
import app.hearthfit.core.CadenceUnit
import app.hearthfit.core.CardioCaloriesResolver
import app.hearthfit.core.CardioWorkoutSamples
import app.hearthfit.core.DistanceIntervalSample
import app.hearthfit.core.ElevationIntervalSample
import app.hearthfit.core.EnergyIntervalSample
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.HeartRateSample
import app.hearthfit.core.ResolvedCalories
import kotlinx.coroutines.CancellationException
import java.time.Instant
import kotlin.reflect.KClass

/**
 * Strictly read-only Health Connect workout metrics & detail-sample reader.
 *
 * Key invariants:
 * - Aggregates over the exercise session's exact `[startTime, endTime]` window using
 *   `dataOriginFilter = setOf(sessionOrigin)` first so records from other apps never
 *   override what the recording app actually wrote (e.g. Fitbit writing TotalCaloriesBurned).
 * - Handles boundary-spanning records proportionally (via Health Connect `aggregate()` and
 *   proportional interval clipping when reading raw records for coverage/splits).
 * - Always paginates through all pages (`pageToken != null`), never stopping at page 1.
 * - Isolates optional metric reads so an error in one metric never wipes out the others.
 * - Never bulk-reads exercise routes (foreground per-session consent only per #68).
 */
class HealthConnectWorkoutMetricsReader(
    private val client: HealthConnectClient,
    private val awaitScreen: suspend () -> Unit = {},
) {
    data class SessionMetrics(
        val distanceMeters: Double? = null,
        val calories: ResolvedCalories? = null,
        val averageHeartRate: Double? = null,
        val maximumHeartRate: Double? = null,
        val elevationGainMeters: Double? = null,
    ) {
        val kilocalories: Double? get() = calories?.kilocalories
    }

    suspend fun readSessionMetrics(
        activity: HealthWorkout.Activity,
        startTime: Instant,
        endTime: Instant,
        durationSeconds: Double,
        dataOrigin: DataOrigin?,
        readDistance: Boolean,
        readActiveCalories: Boolean,
        readTotalCalories: Boolean,
        readHeartRate: Boolean,
        readElevation: Boolean,
    ): SessionMetrics {
        if (!startTime.isBefore(endTime)) return SessionMetrics()
        val originFilter = dataOrigin
            ?.takeIf { it.packageName.isNotBlank() }
            ?.let { setOf(it) }
            ?: emptySet()

        val distanceMeters = if (readDistance) {
            aggregateWithOriginFallback(startTime, endTime, originFilter) { filter ->
                client.aggregate(
                    AggregateRequest(
                        metrics = setOf(DistanceRecord.DISTANCE_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                        dataOriginFilter = filter,
                    ),
                )[DistanceRecord.DISTANCE_TOTAL]?.inMeters
            }
        } else {
            null
        }

        val (avgHr, maxHr) = if (readHeartRate) {
            readHeartRateSummary(startTime, endTime, originFilter)
        } else {
            null to null
        }

        val elevationMeters = if (readElevation) {
            aggregateWithOriginFallback(startTime, endTime, originFilter) { filter ->
                client.aggregate(
                    AggregateRequest(
                        metrics = setOf(ElevationGainedRecord.ELEVATION_GAINED_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                        dataOriginFilter = filter,
                    ),
                )[ElevationGainedRecord.ELEVATION_GAINED_TOTAL]?.inMeters
            }
        } else {
            null
        }

        val resolvedCalories = if (readActiveCalories || readTotalCalories) {
            readResolvedCalories(
                activity = activity,
                startTime = startTime,
                endTime = endTime,
                durationSeconds = durationSeconds,
                originFilter = originFilter,
                readActiveCalories = readActiveCalories,
                readTotalCalories = readTotalCalories,
            )
        } else {
            null
        }

        return SessionMetrics(
            distanceMeters = distanceMeters,
            calories = resolvedCalories,
            averageHeartRate = avgHr,
            maximumHeartRate = maxHr,
            elevationGainMeters = elevationMeters,
        )
    }

    suspend fun readCardioDetailSamples(
        workout: HealthWorkout,
        grantedPermissions: Set<String>,
        includeMetrics: Boolean,
    ): CardioWorkoutSamples {
        val startTime = workout.startedAt
        val endTime = workout.endedAt
        if (!startTime.isBefore(endTime)) return CardioWorkoutSamples()

        val originPkg = workout.rawSource?.trim().orEmpty()
        val originFilter = if (originPkg.isNotEmpty()) setOf(DataOrigin(originPkg)) else emptySet()

        val canReadDistance = HealthConnectReadSet.READ_DISTANCE in grantedPermissions
        val canReadElevation = HealthConnectReadSet.READ_ELEVATION_GAINED in grantedPermissions
        val canReadHr = includeMetrics && HealthConnectReadSet.READ_HEART_RATE in grantedPermissions
        val canReadActiveCal = includeMetrics && HealthConnectReadSet.READ_ACTIVE_CALORIES_BURNED in grantedPermissions
        val canReadTotalCal = includeMetrics && HealthConnectReadSet.READ_TOTAL_CALORIES_BURNED in grantedPermissions
        val canReadSteps = includeMetrics && HealthConnectReadSet.READ_STEPS in grantedPermissions
        val canReadExercise = includeMetrics && HealthConnectReadSet.READ_EXERCISE in grantedPermissions

        val hrSamples = if (canReadHr) {
            val records = readRecordsWithOriginFallback(HeartRateRecord::class, startTime, endTime, originFilter)
            records.flatMap { rec ->
                rec.samples.map { pt -> HeartRateSample(timestamp = pt.time, bpm = pt.beatsPerMinute.toDouble()) }
            }
        } else {
            emptyList()
        }

        val distanceSamples = if (canReadDistance) {
            val records = readRecordsWithOriginFallback(DistanceRecord::class, startTime, endTime, originFilter)
            records.map { rec ->
                DistanceIntervalSample(
                    start = rec.startTime,
                    end = rec.endTime,
                    meters = rec.distance.inMeters,
                    sourceIdentifier = rec.metadata.dataOrigin.packageName,
                )
            }
        } else {
            emptyList()
        }

        val elevationSamples = if (canReadElevation) {
            val records = readRecordsWithOriginFallback(ElevationGainedRecord::class, startTime, endTime, originFilter)
            records.map { rec ->
                ElevationIntervalSample(
                    start = rec.startTime,
                    end = rec.endTime,
                    meters = rec.elevation.inMeters,
                    sourceIdentifier = rec.metadata.dataOrigin.packageName,
                )
            }
        } else {
            emptyList()
        }

        val energy = if (canReadActiveCal || canReadTotalCal) {
            readEnergyBundle(
                startTime = startTime,
                endTime = endTime,
                originFilter = originFilter,
                readActiveCalories = canReadActiveCal,
                readTotalCalories = canReadTotalCal,
            )
        } else {
            EnergyBundle()
        }

        val cadenceSamples = buildList {
            if (workout.activity == HealthWorkout.Activity.ride) {
                if (canReadExercise) {
                    val records = readRecordsWithOriginFallback(
                        CyclingPedalingCadenceRecord::class,
                        startTime,
                        endTime,
                        originFilter,
                    )
                    for (rec in records) {
                        val pkg = rec.metadata.dataOrigin.packageName
                        for (sample in rec.samples) {
                            add(
                                CadenceSample(
                                    timestamp = sample.time,
                                    value = sample.revolutionsPerMinute,
                                    unit = CadenceUnit.revolutionsPerMinute,
                                    sourceIdentifier = pkg,
                                ),
                            )
                        }
                    }
                }
            } else if (canReadSteps) {
                val records = readRecordsWithOriginFallback(
                    StepsCadenceRecord::class,
                    startTime,
                    endTime,
                    originFilter,
                )
                for (rec in records) {
                    val pkg = rec.metadata.dataOrigin.packageName
                    for (sample in rec.samples) {
                        add(
                            CadenceSample(
                                timestamp = sample.time,
                                value = sample.rate,
                                unit = CadenceUnit.stepsPerMinute,
                                sourceIdentifier = pkg,
                            ),
                        )
                    }
                }
            }
        }

        return CardioWorkoutSamples(
            heartRateSamples = hrSamples,
            distanceSamples = distanceSamples,
            activeEnergySamples = energy.activeSamples,
            totalEnergySamples = energy.totalSamples,
            activeCaloriesTotalKcal = energy.activeAggregateKcal,
            totalCaloriesTotalKcal = energy.totalAggregateKcal,
            elevationSamples = elevationSamples,
            cadenceSamples = cadenceSamples,
        )
    }

    private data class EnergyBundle(
        val activeAggregateKcal: Double? = null,
        val totalAggregateKcal: Double? = null,
        val activeSamples: List<EnergyIntervalSample> = emptyList(),
        val totalSamples: List<EnergyIntervalSample> = emptyList(),
    )

    private suspend fun readResolvedCalories(
        activity: HealthWorkout.Activity,
        startTime: Instant,
        endTime: Instant,
        durationSeconds: Double,
        originFilter: Set<DataOrigin>,
        readActiveCalories: Boolean,
        readTotalCalories: Boolean,
    ): ResolvedCalories? {
        val bundle = readEnergyBundle(
            startTime = startTime,
            endTime = endTime,
            originFilter = originFilter,
            readActiveCalories = readActiveCalories,
            readTotalCalories = readTotalCalories,
        )
        val preferredOrigin = originFilter.singleOrNull()?.packageName

        val activeSummary = CardioCaloriesResolver.summarizeIntervals(
            bundle.activeSamples,
            workoutStart = startTime,
            workoutEnd = endTime,
            preferredSourceIdentifier = preferredOrigin,
        )
        val totalSummary = CardioCaloriesResolver.summarizeIntervals(
            bundle.totalSamples,
            workoutStart = startTime,
            workoutEnd = endTime,
            preferredSourceIdentifier = preferredOrigin,
        )

        val activeKcal = bundle.activeAggregateKcal ?: activeSummary?.kilocalories
        val totalKcal = bundle.totalAggregateKcal ?: totalSummary?.kilocalories

        return CardioCaloriesResolver.resolve(
            activity = activity,
            durationSeconds = durationSeconds,
            activeKilocalories = activeKcal,
            activeCoverageRatio = activeSummary?.coverageRatio,
            totalKilocalories = totalKcal,
        )
    }

    /**
     * Reads active & total calories strictly scoped to `originFilter` first.
     * Only if the workout session's own data origin wrote NEITHER active NOR total calories
     * does this fall back to unfiltered (all-origins) reads.
     */
    private suspend fun readEnergyBundle(
        startTime: Instant,
        endTime: Instant,
        originFilter: Set<DataOrigin>,
        readActiveCalories: Boolean,
        readTotalCalories: Boolean,
    ): EnergyBundle {
        val scoped = readEnergyForOriginFilter(
            startTime = startTime,
            endTime = endTime,
            originFilter = originFilter,
            readActiveCalories = readActiveCalories,
            readTotalCalories = readTotalCalories,
        )
        val hasScopedEnergy = scoped.activeAggregateKcal != null ||
            scoped.totalAggregateKcal != null ||
            scoped.activeSamples.isNotEmpty() ||
            scoped.totalSamples.isNotEmpty()
        if (hasScopedEnergy || originFilter.isEmpty()) {
            return scoped
        }
        return readEnergyForOriginFilter(
            startTime = startTime,
            endTime = endTime,
            originFilter = emptySet(),
            readActiveCalories = readActiveCalories,
            readTotalCalories = readTotalCalories,
        )
    }

    private suspend fun readEnergyForOriginFilter(
        startTime: Instant,
        endTime: Instant,
        originFilter: Set<DataOrigin>,
        readActiveCalories: Boolean,
        readTotalCalories: Boolean,
    ): EnergyBundle {
        val activeAgg = if (readActiveCalories) {
            safeRead {
                client.aggregate(
                    AggregateRequest(
                        metrics = setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                        dataOriginFilter = originFilter,
                    ),
                )[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
            }
        } else {
            null
        }

        val totalAgg = if (readTotalCalories) {
            safeRead {
                client.aggregate(
                    AggregateRequest(
                        metrics = setOf(TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                        timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                        dataOriginFilter = originFilter,
                    ),
                )[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
            }
        } else {
            null
        }

        val activeSamples = if (readActiveCalories) {
            safeRead {
                readAllRecords(ActiveCaloriesBurnedRecord::class, startTime, endTime, originFilter).map { rec ->
                    EnergyIntervalSample(
                        start = rec.startTime,
                        end = rec.endTime,
                        kilocalories = rec.energy.inKilocalories,
                        sourceIdentifier = rec.metadata.dataOrigin.packageName,
                    )
                }
            }.orEmpty()
        } else {
            emptyList()
        }

        val totalSamples = if (readTotalCalories) {
            safeRead {
                readAllRecords(TotalCaloriesBurnedRecord::class, startTime, endTime, originFilter).map { rec ->
                    EnergyIntervalSample(
                        start = rec.startTime,
                        end = rec.endTime,
                        kilocalories = rec.energy.inKilocalories,
                        sourceIdentifier = rec.metadata.dataOrigin.packageName,
                    )
                }
            }.orEmpty()
        } else {
            emptyList()
        }

        return EnergyBundle(
            activeAggregateKcal = activeAgg,
            totalAggregateKcal = totalAgg,
            activeSamples = activeSamples,
            totalSamples = totalSamples,
        )
    }

    private suspend fun readHeartRateSummary(
        startTime: Instant,
        endTime: Instant,
        originFilter: Set<DataOrigin>,
    ): Pair<Double?, Double?> {
        val scoped = safeRead {
            val result = client.aggregate(
                AggregateRequest(
                    metrics = setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX),
                    timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                    dataOriginFilter = originFilter,
                ),
            )
            result[HeartRateRecord.BPM_AVG]?.toDouble() to result[HeartRateRecord.BPM_MAX]?.toDouble()
        }
        if ((scoped?.first != null || scoped?.second != null) || originFilter.isEmpty()) {
            return scoped ?: (null to null)
        }
        return safeRead {
            val result = client.aggregate(
                AggregateRequest(
                    metrics = setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX),
                    timeRangeFilter = TimeRangeFilter.between(startTime, endTime),
                ),
            )
            result[HeartRateRecord.BPM_AVG]?.toDouble() to result[HeartRateRecord.BPM_MAX]?.toDouble()
        } ?: (null to null)
    }

    private suspend fun <T> aggregateWithOriginFallback(
        startTime: Instant,
        endTime: Instant,
        originFilter: Set<DataOrigin>,
        block: suspend (Set<DataOrigin>) -> T?,
    ): T? {
        if (originFilter.isNotEmpty()) {
            val scoped = safeRead { block(originFilter) }
            if (scoped != null) return scoped
        }
        return safeRead { block(emptySet()) }
    }

    private suspend fun <T : Record> readRecordsWithOriginFallback(
        recordType: KClass<T>,
        startTime: Instant,
        endTime: Instant,
        originFilter: Set<DataOrigin>,
    ): List<T> {
        if (originFilter.isNotEmpty()) {
            val scoped = safeRead { readAllRecords(recordType, startTime, endTime, originFilter) }.orEmpty()
            if (scoped.isNotEmpty()) return scoped
        }
        return safeRead { readAllRecords(recordType, startTime, endTime, emptySet()) }.orEmpty()
    }

    suspend fun <T : Record> readAllRecords(
        recordType: KClass<T>,
        start: Instant,
        end: Instant,
        dataOriginFilter: Set<DataOrigin> = emptySet(),
    ): List<T> {
        if (!start.isBefore(end)) return emptyList()
        val all = ArrayList<T>()
        var pageToken: String? = null
        var pages = 0
        do {
            awaitScreen()
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    dataOriginFilter = dataOriginFilter,
                    pageToken = pageToken,
                ),
            )
            all.addAll(response.records)
            pageToken = response.pageToken
            pages += 1
        } while (pageToken != null && pages < MAX_DETAIL_PAGES)
        return all
    }

    private suspend inline fun <T> safeRead(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    companion object {
        private const val MAX_DETAIL_PAGES = 100
    }
}
