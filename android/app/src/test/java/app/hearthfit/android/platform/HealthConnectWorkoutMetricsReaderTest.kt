package app.hearthfit.android.platform

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.aggregate.AggregationResultGroupedByPeriod
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.CyclingPedalingCadenceRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsCadenceRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ChangesResponse
import androidx.health.connect.client.response.InsertRecordsResponse
import androidx.health.connect.client.response.ReadRecordResponse
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import app.hearthfit.core.CadenceUnit
import app.hearthfit.core.CaloriesKind
import app.hearthfit.core.CardioWorkoutDetailBuilder
import app.hearthfit.core.DistanceUnit
import app.hearthfit.core.HealthWorkout
import app.hearthfit.core.WorkoutSourceName
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.abs
import kotlin.reflect.KClass

/**
 * Regression tests for #87 Android Health Connect workout calories, origin-scoped aggregation,
 * proportional boundary slicing, multi-page pagination, and detail sample reads.
 */
class HealthConnectWorkoutMetricsReaderTest {

    // Dec 31, 2026 3:39 PM – 4:29 PM CT (UTC-6) = 21:39:00Z – 22:29:00Z (50 min, 2.01 mi)
    private val runStart = Instant.parse("2026-12-31T21:39:00Z")
    private val runEnd = Instant.parse("2026-12-31T22:29:00Z")
    private val fitbitOrigin = DataOrigin("com.fitbit.FitbitMobile")
    private val googleFitOrigin = DataOrigin("com.google.android.apps.fitness")

    private class FakeWorkoutHealthConnectClient(
        private val recordsByType: Map<KClass<out Record>, List<Record>>,
        private val pageSize: Int = 1000,
        private val failingMetricKeys: Set<String> = emptySet(),
    ) : HealthConnectClient {
        val aggregateRequests = mutableListOf<CapturedAggregateRequest>()
        val readRequests = mutableListOf<ReadRecordsRequest<*>>()

        data class CapturedAggregateRequest(
            val metrics: Set<androidx.health.connect.client.aggregate.AggregateMetric<*>>,
            val startTime: Instant?,
            val endTime: Instant?,
            val dataOriginFilter: Set<DataOrigin>,
        )

        private fun <V> readInternalField(target: Any, name: String): V {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            return field.get(target) as V
        }

        override val permissionController: PermissionController get() = error("Unused")
        override val features: HealthConnectFeatures get() = error("Unused")

        override suspend fun insertRecords(records: List<Record>): InsertRecordsResponse =
            error("Read-only violation")

        override suspend fun updateRecords(records: List<Record>): Unit =
            error("Read-only violation")

        override suspend fun deleteRecords(
            recordType: KClass<out Record>,
            recordIdsList: List<String>,
            clientRecordIdsList: List<String>,
        ): Unit = error("Read-only violation")

        override suspend fun deleteRecords(
            recordType: KClass<out Record>,
            timeRangeFilter: androidx.health.connect.client.time.TimeRangeFilter,
        ): Unit = error("Read-only violation")

        override suspend fun <T : Record> readRecord(
            recordType: KClass<T>,
            recordId: String,
        ): ReadRecordResponse<T> = error("Unused")

        @Suppress("UNCHECKED_CAST")
        override suspend fun <T : Record> readRecords(
            request: ReadRecordsRequest<T>,
        ): ReadRecordsResponse<T> {
            readRequests.add(request)
            val all = recordsByType[request.recordType].orEmpty().filter { record ->
                val origins = request.dataOriginFilter
                if (origins.isNotEmpty() && record.metadata.dataOrigin !in origins) {
                    return@filter false
                }
                true
            } as List<T>

            val offset = request.pageToken?.toIntOrNull() ?: 0
            val slice = all.drop(offset).take(pageSize)
            val nextToken = if (offset + pageSize < all.size) (offset + pageSize).toString() else null
            return ReadRecordsResponse(records = slice, pageToken = nextToken)
        }

        override suspend fun aggregate(request: AggregateRequest): AggregationResult {
            val metrics: Set<androidx.health.connect.client.aggregate.AggregateMetric<*>> =
                readInternalField(request, "metrics")
            val timeRangeFilter: androidx.health.connect.client.time.TimeRangeFilter =
                readInternalField(request, "timeRangeFilter")
            val origins: Set<DataOrigin> = readInternalField(request, "dataOriginFilter")
            val startTime: Instant? = readInternalField(timeRangeFilter, "startTime")
            val endTime: Instant? = readInternalField(timeRangeFilter, "endTime")

            aggregateRequests.add(
                CapturedAggregateRequest(
                    metrics = metrics,
                    startTime = startTime,
                    endTime = endTime,
                    dataOriginFilter = origins,
                ),
            )
            for (metric in metrics) {
                if (metric.metricKey in failingMetricKeys) {
                    throw SecurityException("Simulated denied metric ${metric.metricKey}")
                }
            }

            val start = startTime ?: Instant.MIN
            val end = endTime ?: Instant.MAX

            val longValues = mutableMapOf<String, Long>()
            val doubleValues = mutableMapOf<String, Double>()
            val dataOrigins = mutableSetOf<DataOrigin>()

            fun <T : Record> filtered(type: KClass<T>): List<T> {
                @Suppress("UNCHECKED_CAST")
                return recordsByType[type].orEmpty()
                    .filter { origins.isEmpty() || it.metadata.dataOrigin in origins } as List<T>
            }

            fun overlapRatio(recStart: Instant, recEnd: Instant): Double {
                val clipStart = if (recStart.isAfter(start)) recStart else start
                val clipEnd = if (recEnd.isBefore(end)) recEnd else end
                val clippedMs = Duration.between(clipStart, clipEnd).toMillis()
                val rawMs = Duration.between(recStart, recEnd).toMillis()
                if (clippedMs <= 0L || rawMs <= 0L) return 0.0
                return clippedMs.toDouble() / rawMs.toDouble()
            }

            if (ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL in metrics) {
                var sum = 0.0
                for (rec in filtered(ActiveCaloriesBurnedRecord::class)) {
                    val ratio = overlapRatio(rec.startTime, rec.endTime)
                    if (ratio > 0.0) {
                        sum += rec.energy.inKilocalories * ratio
                        dataOrigins.add(rec.metadata.dataOrigin)
                    }
                }
                if (sum > 0.0) {
                    doubleValues[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL.metricKey] = sum
                }
            }

            if (TotalCaloriesBurnedRecord.ENERGY_TOTAL in metrics) {
                var sum = 0.0
                for (rec in filtered(TotalCaloriesBurnedRecord::class)) {
                    val ratio = overlapRatio(rec.startTime, rec.endTime)
                    if (ratio > 0.0) {
                        sum += rec.energy.inKilocalories * ratio
                        dataOrigins.add(rec.metadata.dataOrigin)
                    }
                }
                if (sum > 0.0) {
                    doubleValues[TotalCaloriesBurnedRecord.ENERGY_TOTAL.metricKey] = sum
                }
            }

            if (DistanceRecord.DISTANCE_TOTAL in metrics) {
                var sum = 0.0
                for (rec in filtered(DistanceRecord::class)) {
                    val ratio = overlapRatio(rec.startTime, rec.endTime)
                    if (ratio > 0.0) {
                        sum += rec.distance.inMeters * ratio
                        dataOrigins.add(rec.metadata.dataOrigin)
                    }
                }
                if (sum > 0.0) {
                    doubleValues[DistanceRecord.DISTANCE_TOTAL.metricKey] = sum
                }
            }

            if (ElevationGainedRecord.ELEVATION_GAINED_TOTAL in metrics) {
                var sum = 0.0
                for (rec in filtered(ElevationGainedRecord::class)) {
                    val ratio = overlapRatio(rec.startTime, rec.endTime)
                    if (ratio > 0.0) {
                        sum += rec.elevation.inMeters * ratio
                        dataOrigins.add(rec.metadata.dataOrigin)
                    }
                }
                if (sum > 0.0) {
                    doubleValues[ElevationGainedRecord.ELEVATION_GAINED_TOTAL.metricKey] = sum
                }
            }

            if (HeartRateRecord.BPM_AVG in metrics || HeartRateRecord.BPM_MAX in metrics) {
                val bpms = filtered(HeartRateRecord::class).flatMap { rec ->
                    rec.samples
                        .filter { !it.time.isBefore(start) && !it.time.isAfter(end) }
                        .map { it.beatsPerMinute }
                }
                if (bpms.isNotEmpty()) {
                    longValues[HeartRateRecord.BPM_AVG.metricKey] = (bpms.sum() / bpms.size)
                    longValues[HeartRateRecord.BPM_MAX.metricKey] = bpms.max()
                }
            }

            val ctor = AggregationResult::class.java.getDeclaredConstructor(
                Map::class.java,
                Map::class.java,
                Set::class.java,
            )
            ctor.isAccessible = true
            return ctor.newInstance(longValues, doubleValues, dataOrigins)
        }

        override suspend fun aggregateGroupByDuration(
            request: AggregateGroupByDurationRequest,
        ): List<AggregationResultGroupedByDuration> = error("Unused")

        override suspend fun aggregateGroupByPeriod(
            request: AggregateGroupByPeriodRequest,
        ): List<AggregationResultGroupedByPeriod> = error("Unused")

        override suspend fun getChangesToken(request: ChangesTokenRequest): String = "tok"
        override suspend fun getChanges(changesToken: String): ChangesResponse = error("Unused")
    }

    @Test
    fun fitbitRun50Min615TotalWith40ActiveSliceProduces615TotalWithin5Percent() = runBlocking {
        // Boundary-spanning TotalCaloriesBurnedRecord: 10 min before -> 10 min after (70 min = 861 kcal)
        // Proportional slice inside [runStart, runEnd] = 861 * 50 / 70 = 615.0 kcal exact!
        val totalRecord = TotalCaloriesBurnedRecord(
            startTime = runStart.minusSeconds(600),
            startZoneOffset = ZoneOffset.ofHours(-6),
            endTime = runEnd.plusSeconds(600),
            endZoneOffset = ZoneOffset.ofHours(-6),
            energy = Energy.kilocalories(861.0),
            metadata = metadata("tot-1", fitbitOrigin),
        )
        // Small 40 kcal active slice written during the run
        val partialActiveRecord = ActiveCaloriesBurnedRecord(
            startTime = runStart.plusSeconds(600),
            startZoneOffset = ZoneOffset.ofHours(-6),
            endTime = runStart.plusSeconds(900),
            endZoneOffset = ZoneOffset.ofHours(-6),
            energy = Energy.kilocalories(40.0),
            metadata = metadata("act-1", fitbitOrigin),
        )
        val distanceRecord = DistanceRecord(
            startTime = runStart,
            startZoneOffset = ZoneOffset.ofHours(-6),
            endTime = runEnd,
            endZoneOffset = ZoneOffset.ofHours(-6),
            distance = Length.meters(2.01 * 1609.344),
            metadata = metadata("dist-1", fitbitOrigin),
        )

        val client = FakeWorkoutHealthConnectClient(
            recordsByType = mapOf(
                TotalCaloriesBurnedRecord::class to listOf(totalRecord),
                ActiveCaloriesBurnedRecord::class to listOf(partialActiveRecord),
                DistanceRecord::class to listOf(distanceRecord),
            ),
        )
        val reader = HealthConnectWorkoutMetricsReader(client)

        val metrics = reader.readSessionMetrics(
            activity = HealthWorkout.Activity.run,
            startTime = runStart,
            endTime = runEnd,
            durationSeconds = 3000.0,
            dataOrigin = fitbitOrigin,
            readDistance = true,
            readActiveCalories = true,
            readTotalCalories = true,
            readHeartRate = false,
            readElevation = false,
        )

        assertNotNull(metrics.calories)
        assertEquals(CaloriesKind.total, metrics.calories!!.kind)
        assertEquals("Total calories", metrics.calories!!.label)
        assertTrue(
            "Expected ~615 kcal within 5%, got ${metrics.kilocalories}",
            abs(metrics.kilocalories!! - 615.0) <= 615.0 * 0.05,
        )
        // Verify aggregate() was scoped to the session's exact start/end AND dataOrigin!
        assertTrue(
            client.aggregateRequests.any { req ->
                req.dataOriginFilter == setOf(fitbitOrigin) &&
                    req.startTime == runStart &&
                    req.endTime == runEnd &&
                    TotalCaloriesBurnedRecord.ENERGY_TOTAL in req.metrics
            },
        )
        assertEquals("Fitbit", WorkoutSourceName.resolve(fitbitOrigin.packageName))
    }

    @Test
    fun foreignAppActiveCaloriesNeverOverrideSessionOriginsTotalCalories() = runBlocking {
        // Fitbit writes ONLY TotalCaloriesBurned (615 kcal); Google Fit writes ActiveCaloriesBurned (180 kcal).
        // Because we scope to the session's dataOrigin first, Fitbit's 615 total wins cleanly!
        val fitbitTotal = TotalCaloriesBurnedRecord(
            startTime = runStart,
            startZoneOffset = ZoneOffset.UTC,
            endTime = runEnd,
            endZoneOffset = ZoneOffset.UTC,
            energy = Energy.kilocalories(615.0),
            metadata = metadata("fitbit-tot", fitbitOrigin),
        )
        val foreignActive = ActiveCaloriesBurnedRecord(
            startTime = runStart,
            startZoneOffset = ZoneOffset.UTC,
            endTime = runEnd,
            endZoneOffset = ZoneOffset.UTC,
            energy = Energy.kilocalories(180.0),
            metadata = metadata("gfit-act", googleFitOrigin),
        )

        val client = FakeWorkoutHealthConnectClient(
            recordsByType = mapOf(
                TotalCaloriesBurnedRecord::class to listOf(fitbitTotal),
                ActiveCaloriesBurnedRecord::class to listOf(foreignActive),
            ),
        )
        val reader = HealthConnectWorkoutMetricsReader(client)

        val metrics = reader.readSessionMetrics(
            activity = HealthWorkout.Activity.run,
            startTime = runStart,
            endTime = runEnd,
            durationSeconds = 3000.0,
            dataOrigin = fitbitOrigin,
            readDistance = false,
            readActiveCalories = true,
            readTotalCalories = true,
            readHeartRate = false,
            readElevation = false,
        )

        assertEquals(CaloriesKind.total, metrics.calories?.kind)
        assertEquals("Total calories", metrics.calories?.label)
        assertEquals(615.0, metrics.kilocalories!!, 0.01)
    }

    @Test
    fun paginationReadsAllPagesAndIsolatesFailingOptionalMetrics() = runBlocking {
        // 5 HR records across 3 pages (pageSize = 2) + failing elevation metric must not wipe out HR/distance/calories
        val hrRecords = (0 until 5).map { idx ->
            val t = runStart.plusSeconds(idx * 600L)
            HeartRateRecord(
                startTime = t,
                startZoneOffset = ZoneOffset.UTC,
                endTime = t.plusSeconds(60),
                endZoneOffset = ZoneOffset.UTC,
                samples = listOf(HeartRateRecord.Sample(t, 140L + idx * 5L)),
                metadata = metadata("hr-$idx", fitbitOrigin),
            )
        }
        val distRecords = (0 until 5).map { idx ->
            val t = runStart.plusSeconds(idx * 600L)
            DistanceRecord(
                startTime = t,
                startZoneOffset = ZoneOffset.UTC,
                endTime = t.plusSeconds(600L),
                endZoneOffset = ZoneOffset.UTC,
                distance = Length.meters(646.956),
                metadata = metadata("dist-$idx", fitbitOrigin),
            )
        }
        val cadenceRecord = StepsCadenceRecord(
            startTime = runStart,
            startZoneOffset = ZoneOffset.UTC,
            endTime = runEnd,
            endZoneOffset = ZoneOffset.UTC,
            samples = listOf(
                StepsCadenceRecord.Sample(runStart.plusSeconds(300), 170.0),
                StepsCadenceRecord.Sample(runStart.plusSeconds(900), 174.0),
            ),
            metadata = metadata("cad-1", fitbitOrigin),
        )
        val totalRecord = TotalCaloriesBurnedRecord(
            startTime = runStart,
            startZoneOffset = ZoneOffset.UTC,
            endTime = runEnd,
            endZoneOffset = ZoneOffset.UTC,
            energy = Energy.kilocalories(615.0),
            metadata = metadata("tot-1", fitbitOrigin),
        )

        val client = FakeWorkoutHealthConnectClient(
            recordsByType = mapOf(
                HeartRateRecord::class to hrRecords,
                DistanceRecord::class to distRecords,
                StepsCadenceRecord::class to listOf(cadenceRecord),
                TotalCaloriesBurnedRecord::class to listOf(totalRecord),
            ),
            pageSize = 2,
            failingMetricKeys = setOf(ElevationGainedRecord.ELEVATION_GAINED_TOTAL.metricKey),
        )
        val reader = HealthConnectWorkoutMetricsReader(client)

        val summary = reader.readSessionMetrics(
            activity = HealthWorkout.Activity.run,
            startTime = runStart,
            endTime = runEnd,
            durationSeconds = 3000.0,
            dataOrigin = fitbitOrigin,
            readDistance = true,
            readActiveCalories = true,
            readTotalCalories = true,
            readHeartRate = true,
            readElevation = true,
        )
        // Failing elevation must NOT wipe out distance, calories, or HR.
        assertEquals(615.0, summary.kilocalories!!, 0.01)
        assertEquals(5 * 646.956, summary.distanceMeters!!, 0.01)
        assertEquals(160.0, summary.maximumHeartRate!!, 0.01)

        // Detail reader paginates through all 3 pages of HR and distance records.
        val workout = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Running",
            activity = HealthWorkout.Activity.run,
            source = "Fitbit",
            startedAt = runStart,
            endedAt = runEnd,
            duration = 3000.0,
            distanceMeters = summary.distanceMeters,
            kilocalories = summary.kilocalories,
            rawSource = fitbitOrigin.packageName,
            caloriesKind = summary.calories?.kind,
            caloriesLabel = summary.calories?.label,
        )
        val detailSamples = reader.readCardioDetailSamples(
            workout = workout,
            grantedPermissions = HealthConnectReadSet.DATA_READ_PERMISSIONS,
            includeMetrics = true,
        )
        assertEquals(5, detailSamples.heartRateSamples.size)
        assertEquals(5, detailSamples.distanceSamples.size)
        assertEquals(2, detailSamples.cadenceSamples.size)

        val detail = CardioWorkoutDetailBuilder.build(
            workout = workout,
            samples = detailSamples,
            options = CardioWorkoutDetailBuilder.Options(unit = DistanceUnit.miles, now = runEnd),
        )
        assertEquals("Fitbit", detail.source.displayName)
        assertEquals(CaloriesKind.total, detail.summary.calories?.kind)
        assertEquals(615.0, detail.summary.calories!!.kilocalories, 0.01)
        assertEquals(160.0, detail.heartRate!!.peakBpm, 0.01)
        assertEquals(3, detail.paceAndSplits!!.splits.size)
        assertEquals(172.0, detail.supplementalMetrics!!.cadence!!.average, 0.01)
        assertEquals(CadenceUnit.stepsPerMinute, detail.supplementalMetrics!!.cadence!!.unit)
    }

    @Test
    fun cyclingDetailReadsCyclingPedalingCadence() = runBlocking {
        val rideOrigin = DataOrigin("com.onepeloton.callisto")
        val cyclingCadence = CyclingPedalingCadenceRecord(
            startTime = runStart,
            startZoneOffset = ZoneOffset.UTC,
            endTime = runEnd,
            endZoneOffset = ZoneOffset.UTC,
            samples = listOf(
                CyclingPedalingCadenceRecord.Sample(runStart.plusSeconds(300), 84.0),
                CyclingPedalingCadenceRecord.Sample(runStart.plusSeconds(900), 92.0),
            ),
            metadata = metadata("cyc-1", rideOrigin),
        )
        val client = FakeWorkoutHealthConnectClient(
            recordsByType = mapOf(
                CyclingPedalingCadenceRecord::class to listOf(cyclingCadence),
            ),
        )
        val reader = HealthConnectWorkoutMetricsReader(client)
        val ride = HealthWorkout(
            id = UUID.randomUUID(),
            title = "Cycling",
            activity = HealthWorkout.Activity.ride,
            source = "Peloton",
            startedAt = runStart,
            endedAt = runEnd,
            duration = 3000.0,
            rawSource = rideOrigin.packageName,
        )
        val detailSamples = reader.readCardioDetailSamples(
            workout = ride,
            grantedPermissions = HealthConnectReadSet.DATA_READ_PERMISSIONS,
            includeMetrics = true,
        )
        val detail = CardioWorkoutDetailBuilder.build(workout = ride, samples = detailSamples)
        assertEquals("Peloton", detail.source.displayName)
        assertTrue(detail.summary.prefersSpeed)
        assertEquals(88.0, detail.supplementalMetrics!!.cadence!!.average, 0.01)
        assertEquals(CadenceUnit.revolutionsPerMinute, detail.supplementalMetrics!!.cadence!!.unit)
    }

    private fun metadata(id: String, origin: DataOrigin): Metadata {
        val ctor = Metadata::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            DataOrigin::class.java,
            Instant::class.java,
            String::class.java,
            Long::class.javaPrimitiveType,
            Device::class.java,
        )
        return ctor.newInstance(
            Metadata.RECORDING_METHOD_ACTIVELY_RECORDED,
            id,
            origin,
            runEnd,
            null,
            0L,
            null,
        )
    }
}
