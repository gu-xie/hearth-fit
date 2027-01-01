package app.hearthfit.android

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.aggregate.AggregationResultGroupedByPeriod
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.StepsRecord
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
import app.hearthfit.android.platform.HealthConnectChangeTokenStore
import app.hearthfit.android.platform.HealthConnectFeatureSupport
import app.hearthfit.android.platform.HealthConnectHrvRmssdSample
import app.hearthfit.android.platform.HealthConnectIncrementalReader
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.platform.HealthConnectRhrSample
import app.hearthfit.android.platform.HealthConnectSleepSample
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.RawBodySampleDto
import app.hearthfit.android.platform.RawHrvSampleDto
import app.hearthfit.android.platform.RawRhrSampleDto
import app.hearthfit.android.platform.RawSleepSessionDto
import app.hearthfit.android.platform.RawVitalSampleDto
import app.hearthfit.android.platform.buildLocalHealthConnectSnapshot
import app.hearthfit.android.ui.health.ConsentedRoutePointUpload
import app.hearthfit.android.ui.health.ConsentedWorkoutRouteUpload
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.encodeCanonicalHealthIngestPayload
import app.hearthfit.android.ui.health.isDeferredExcludedHealthType
import app.hearthfit.android.ui.health.validateHealthUploadBatch
import app.hearthfit.core.HealthConnectTypeStatus
import app.hearthfit.core.HealthConnectTypeSummary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.reflect.KClass

/**
 * Behavioral unit tests for Issue #68 (per-type denial independence, debug summary status labels,
 * zero health values in logs, HRV RMSSD vs SDNN separation, foreground-only route consent, and
 * Phase B local snapshot bridge).
 */
class HealthConnectReadSetBehaviorTest {

    private val now: Instant = Instant.parse("2028-04-10T14:00:00Z")
    private val utc: ZoneOffset = ZoneOffset.UTC

    private class FakeReadOnlyHealthConnectClient(
        private val recordsByType: Map<KClass<out Record>, List<Record>>,
    ) : HealthConnectClient {
        val readTypesRequested = mutableListOf<KClass<out Record>>()

        override val permissionController: PermissionController
            get() = error("Unused in unit test")

        override val features: HealthConnectFeatures
            get() = error("Unused in unit test")

        override suspend fun insertRecords(records: List<Record>): InsertRecordsResponse =
            error("Read-only contract violated: insertRecords must never be called")

        override suspend fun updateRecords(records: List<Record>): Unit =
            error("Read-only contract violated: updateRecords must never be called")

        override suspend fun deleteRecords(
            recordType: KClass<out Record>,
            recordIdsList: List<String>,
            clientRecordIdsList: List<String>,
        ): Unit = error("Read-only contract violated: deleteRecords must never be called")

        override suspend fun deleteRecords(
            recordType: KClass<out Record>,
            timeRangeFilter: androidx.health.connect.client.time.TimeRangeFilter,
        ): Unit = error("Read-only contract violated: deleteRecords must never be called")

        override suspend fun <T : Record> readRecord(
            recordType: KClass<T>,
            recordId: String,
        ): ReadRecordResponse<T> = error("Unused in unit test")

        @Suppress("UNCHECKED_CAST")
        override suspend fun <T : Record> readRecords(
            request: ReadRecordsRequest<T>,
        ): ReadRecordsResponse<T> {
            readTypesRequested.add(request.recordType)
            val matching = recordsByType[request.recordType].orEmpty() as List<T>
            val start = request.pageToken?.toInt() ?: 0
            val end = minOf(start + request.pageSize, matching.size)
            return ReadRecordsResponse(matching.subList(start, end), end.takeIf { it < matching.size }?.toString())
        }

        override suspend fun aggregate(request: AggregateRequest): AggregationResult =
            error("Unused in unit test")

        override suspend fun aggregateGroupByDuration(
            request: AggregateGroupByDurationRequest,
        ): List<AggregationResultGroupedByDuration> = error("Unused in unit test")

        override suspend fun aggregateGroupByPeriod(
            request: AggregateGroupByPeriodRequest,
        ): List<AggregationResultGroupedByPeriod> = error("Unused in unit test")

        override suspend fun getChangesToken(request: ChangesTokenRequest): String =
            "token-${request.recordTypes.joinToString(",") { it.simpleName.orEmpty() }}"

        override suspend fun getChanges(changesToken: String): ChangesResponse =
            ChangesResponse(emptyList(), "caught-up", false, false)
    }

    @Test
    fun historyAndIncrementalScanPastTwentyPagesWithIndependentCheckpoints() = runBlocking {
        val records = List(8_001) { index ->
            val end = now.minusSeconds((8_001L - index) * 3600)
            StepsRecord(
                startTime = end.minusSeconds(60),
                startZoneOffset = utc,
                endTime = end,
                endZoneOffset = utc,
                count = 100,
                metadata = testMetadata("step-$index", "fixture"),
            )
        }
        val fake = FakeReadOnlyHealthConnectClient(mapOf(StepsRecord::class to records))
        val tokenFile = File(Files.createTempDirectory("hc-history").toFile(), "tokens.json")
        val reader = HealthConnectIncrementalReader(fake, HealthConnectChangeTokenStore(tokenFile), { it }, utc)
        val source = reader.historySource()
        val type = HealthConnectReadSet.SHIP_LIST_TYPES.single { it.typeKey == "steps" }
        var cursor = source.begin(type, Instant.EPOCH, now)
        val ids = mutableSetOf<String>()
        while (!cursor.scanned) {
            val page = requireNotNull(source.read(type, cursor, false))
            ids.addAll(page.batch.rawActivitySamples.map { it.originRecordId })
            cursor = page.next
        }
        assertEquals(8_001, ids.size)
        assertEquals("caught-up", source.read(type, cursor, false)?.next?.changes)
        assertFalse(tokenFile.exists())

        val tokens = HealthConnectChangeTokenStore(tokenFile)
        val support = HealthConnectFeatureSupport(history = true)
        val grants = setOf(HealthConnectReadSet.READ_STEPS, HealthConnectReadSet.READ_HEALTH_DATA_HISTORY)
        var committed = 0
        val failed = reader.syncIncremental(grants, support, Instant.EPOCH, now) { batch ->
            if (committed > 0) error("Synthetic disk failure")
            committed += batch.totalRecordCount
        }
        assertEquals(400, committed)
        assertEquals(HealthConnectTypeStatus.ReadError, failed.summaries.single { it.typeKey == "steps" }.status)
        assertNull(tokens.load("steps"))
        committed = 0
        reader.syncIncremental(grants, support, Instant.EPOCH, now) { batch ->
            check(batch.totalRecordCount in 1..400)
            assertNull(tokens.load("steps"))
            committed += batch.totalRecordCount
        }
        assertEquals(8_001, committed)
        assertTrue(tokens.load("steps") != null)
    }

    @Test
    fun perTypeDenialOfSpO2LeavesOtherGrantedTypesReadingNormally() = runBlocking {
        val sampleTime = now.minus(Duration.ofHours(6))
        val metadata = testMetadata(
            id = "rec-1",
            packageName = "com.fitbit.FitbitMobile",
        )
        val stepsRecord = StepsRecord(
            startTime = sampleTime.minus(Duration.ofHours(1)),
            startZoneOffset = utc,
            endTime = sampleTime,
            endZoneOffset = utc,
            count = 4250L,
            metadata = metadata,
        )
        val rhrRecord = RestingHeartRateRecord(
            time = sampleTime,
            zoneOffset = utc,
            beatsPerMinute = 51L,
            metadata = metadata,
        )
        val hrvRecord = HeartRateVariabilityRmssdRecord(
            time = sampleTime,
            zoneOffset = utc,
            heartRateVariabilityMillis = 67.5,
            metadata = metadata,
        )

        val fakeClient = FakeReadOnlyHealthConnectClient(
            recordsByType = mapOf(
                StepsRecord::class to listOf(stepsRecord),
                RestingHeartRateRecord::class to listOf(rhrRecord),
                HeartRateVariabilityRmssdRecord::class to listOf(hrvRecord),
            ),
        )
        val tokenFile = File(Files.createTempDirectory("hc-tokens").toFile(), "tokens.json")
        val reader = HealthConnectIncrementalReader(
            client = fakeClient,
            tokenStore = HealthConnectChangeTokenStore(tokenFile),
            sourceLabelResolver = { pkg -> if (pkg.contains("fitbit")) "Fitbit" else pkg },
            zoneId = utc,
        )

        // Grant every bulk permission EXCEPT READ_OXYGEN_SATURATION (SpO2)
        val support = HealthConnectFeatureSupport(
            skinTemperature = true,
            history = true,
            background = true,
            activityIntensity = false,
        )
        val grantedExceptSpO2 = HealthConnectReadSet.bulkRequestPermissions(support) -
            HealthConnectReadSet.READ_OXYGEN_SATURATION

        val batches = mutableListOf<HealthConnectVaultSyncBatch>()
        val result = reader.syncIncremental(
            persist = { batches.add(it) },
            grantedPermissions = grantedExceptSpO2,
            featureSupport = support,
            requestedStart = now.minus(Duration.ofDays(14)),
            now = now,
        )

        val spo2Summary = result.summaries.single { it.typeKey == "oxygen_saturation" }
        assertEquals(HealthConnectTypeStatus.PermissionOff, spo2Summary.status)
        assertEquals("Permission off", spo2Summary.statusLabel)
        assertFalse(spo2Summary.permissionGranted)

        val stepsSummary = result.summaries.single { it.typeKey == "steps" }
        assertEquals(HealthConnectTypeStatus.Granted, stepsSummary.status)
        assertEquals(1, stepsSummary.recordCount)
        assertEquals("1 record", stepsSummary.statusLabel)
        assertEquals(listOf("Fitbit"), stepsSummary.sources)

        val rhrSummary = result.summaries.single { it.typeKey == "resting_heart_rate" }
        assertEquals(HealthConnectTypeStatus.Granted, rhrSummary.status)
        assertEquals(1, rhrSummary.recordCount)

        val hrvSummary = result.summaries.single { it.typeKey == "hrv_rmssd" }
        assertEquals(HealthConnectTypeStatus.Granted, hrvSummary.status)
        assertEquals(1, hrvSummary.recordCount)
        assertEquals("rmssd", batches.flatMap { it.rawHrvSamples }.single().method)

        // Activity intensity unavailable on device -> FeatureUnavailable ("Unavailable on device")
        val intensitySummary = result.summaries.single { it.typeKey == "activity_intensity" }
        assertEquals(HealthConnectTypeStatus.FeatureUnavailable, intensitySummary.status)
        assertEquals("Unavailable on device", intensitySummary.statusLabel)
    }

    @Test
    fun debugSummaryLabelsShowNoDataPermissionOffAndUnavailableNeverZero() {
        val noData = HealthConnectTypeSummary(
            typeKey = "steps",
            displayName = "Steps",
            permission = HealthConnectReadSet.READ_STEPS,
            permissionGranted = true,
            featureAvailable = true,
            recordCount = 0,
            status = HealthConnectTypeStatus.Granted,
        )
        assertEquals("No data", noData.statusLabel)
        assertFalse(noData.statusLabel.contains("0"))

        val permOff = HealthConnectTypeSummary(
            typeKey = "oxygen_saturation",
            displayName = "Blood oxygen (SpO2)",
            permission = HealthConnectReadSet.READ_OXYGEN_SATURATION,
            permissionGranted = false,
            featureAvailable = true,
            recordCount = 0,
            status = HealthConnectTypeStatus.PermissionOff,
        )
        assertEquals("Permission off", permOff.statusLabel)
        assertFalse(permOff.statusLabel.contains("0"))

        val unavailable = HealthConnectTypeSummary(
            typeKey = "skin_temperature",
            displayName = "Skin temperature",
            permission = HealthConnectReadSet.READ_SKIN_TEMPERATURE,
            permissionGranted = false,
            featureAvailable = false,
            recordCount = 0,
            status = HealthConnectTypeStatus.FeatureUnavailable,
        )
        assertEquals("Unavailable on device", unavailable.statusLabel)
        assertFalse(unavailable.statusLabel.contains("0"))

        val oneRecord = noData.copy(recordCount = 1)
        assertEquals("1 record", oneRecord.statusLabel)

        val multiRecords = noData.copy(recordCount = 12)
        assertEquals("12 records", multiRecords.statusLabel)
    }

    @Test
    fun safeCountSummaryAndUnavailableFeaturesContainZeroHealthValues() {
        val batch = HealthConnectVaultSyncBatch(
            capturedAtIso = now.toString(),
            rawSleepSessions = listOf(
                RawSleepSessionDto(
                    originRecordId = "sleep-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    startTimeIso = "2028-04-09T23:00:00Z",
                    endTimeIso = "2028-04-10T06:22:00Z",
                    asleepMinutes = 442,
                ),
            ),
            rawHrvSamples = listOf(
                RawHrvSampleDto(
                    originRecordId = "hrv-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    method = "rmssd",
                    recordedAtIso = "2028-04-10T05:00:00Z",
                    value = 67.5,
                ),
            ),
            rawRhrSamples = listOf(
                RawRhrSampleDto(
                    originRecordId = "rhr-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    recordedAtIso = "2028-04-10T05:00:00Z",
                    value = 51L,
                ),
            ),
            rawVitalSamples = listOf(
                RawVitalSampleDto(
                    originRecordId = "spo2-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metric = "oxygen_saturation",
                    startTimeIso = "2028-04-10T05:00:00Z",
                    endTimeIso = "2028-04-10T05:00:00Z",
                    value = 98.2,
                    unit = "percent",
                ),
            ),
            rawBodySamples = listOf(
                RawBodySampleDto(
                    originRecordId = "bp-1",
                    deviceId = "cuff",
                    deviceKind = "unknown",
                    originatingApp = "com.example.bp",
                    metric = "blood_pressure_systolic",
                    recordedAtIso = "2028-04-10T07:00:00Z",
                    value = 122.0,
                    unit = "mmHg",
                    pairGroupId = "bp-pair-1",
                ),
            ),
        )

        val summary = batch.safeCountSummary()
        assertTrue(summary.contains("sleep=1"))
        assertTrue(summary.contains("hrv=1"))
        assertTrue(summary.contains("rhr=1"))
        assertTrue(summary.contains("vitals=1"))
        assertTrue(summary.contains("body=1"))

        val sensitiveValues = listOf("442", "67.5", "51", "98.2", "122.0", "122")
        for (secret in sensitiveValues) {
            assertFalse("safeCountSummary must never leak health value '$secret': $summary", summary.contains(secret))
        }

        val unavailable = HealthConnectReadSet.unavailableFeaturePermissions(
            HealthConnectFeatureSupport(
                skinTemperature = false,
                history = false,
                background = false,
                activityIntensity = false,
            ),
        )
        for (entry in unavailable) {
            assertTrue(entry.startsWith("android.permission.health.READ_"))
            for (secret in sensitiveValues) {
                assertFalse(entry.contains(secret))
            }
        }
    }

    @Test
    fun localSnapshotKeepsHrvStrictlyRmssdAndNeverFabricatesReadiness() {
        val refDate = LocalDate.of(2028, 4, 10)
        val yesterday = refDate.minusDays(1)
        val snapshot = buildLocalHealthConnectSnapshot(
            sleepSessions = listOf(
                HealthConnectSleepSample(
                    id = "s-1",
                    source = "Fitbit",
                    startTime = Instant.parse("2028-04-08T23:10:00Z"),
                    endTime = Instant.parse("2028-04-09T06:40:00Z"),
                    asleepMinutes = 435,
                    stageCount = 4,
                ),
            ),
            hrvRmssdSamples = listOf(
                HealthConnectHrvRmssdSample(
                    id = "h-1",
                    source = "Fitbit",
                    time = Instant.parse("2028-04-10T05:30:00Z"),
                    rmssdMillis = 68.4,
                ),
            ),
            rhrSamples = listOf(
                HealthConnectRhrSample(
                    id = "r-1",
                    source = "Fitbit",
                    time = Instant.parse("2028-04-10T05:30:00Z"),
                    beatsPerMinute = 52L,
                ),
            ),
            referenceDate = refDate,
            zoneId = utc,
        )

        val todayDay = snapshot.todayDay
        assertNotNull(todayDay)
        // Strictly RMSSD — zero SDNN entries
        assertTrue(todayDay!!.hrvMs.keys.isNotEmpty())
        assertTrue(todayDay.hrvMs.keys.all { it.method == HrvMethod.RMSSD })
        assertTrue(todayDay.hrvMs.keys.none { it.method == HrvMethod.SDNN })
        assertEquals(68, todayDay.hrvMs.values.single())
        assertEquals(52, todayDay.restingBpm)

        // Never fabricates readiness score or baseline history
        assertNull(todayDay.components.readiness)
        assertTrue(todayDay.components.hrvScores.isEmpty())
        assertNull(todayDay.components.restingScore)
        assertNull(todayDay.components.sleepScore)

        // Yesterday's sleep stored in trendDays with null readiness (never fabricated)
        val yesterdayTrend = snapshot.trendDays[yesterday]
        assertNotNull(yesterdayTrend)
        assertEquals(435, yesterdayTrend!!.sleepMinutes)
        assertNull(yesterdayTrend.readiness)
    }

    @Test
    fun exerciseRoutesAreExcludedFromBulkRequestAndNeverBulkRead() = runBlocking {
        val allSupported = HealthConnectFeatureSupport(
            skinTemperature = true,
            history = true,
            background = true,
            activityIntensity = true,
        )
        assertFalse(
            HealthConnectReadSet.READ_EXERCISE_ROUTES in
                HealthConnectReadSet.bulkRequestPermissions(allSupported),
        )
        val routeSpec = HealthConnectReadSet.SHIP_LIST_TYPES.single { it.typeKey == "exercise_routes" }
        assertTrue(routeSpec.requiresForegroundConsent)
        assertNull(routeSpec.recordClass)

        val fakeClient = FakeReadOnlyHealthConnectClient(emptyMap())
        val tokenFile = File(Files.createTempDirectory("hc-route-tokens").toFile(), "tokens.json")
        val reader = HealthConnectIncrementalReader(
            client = fakeClient,
            tokenStore = HealthConnectChangeTokenStore(tokenFile),
            sourceLabelResolver = { it },
            zoneId = utc,
        )

        // Even if READ_EXERCISE_ROUTES happens to be in grantedPermissions, incremental sync never bulk-reads routes
        val result = reader.syncIncremental(
            persist = { error("Unexpected page") },
            grantedPermissions = setOf(HealthConnectReadSet.READ_EXERCISE_ROUTES),
            featureSupport = allSupported,
            requestedStart = now.minus(Duration.ofDays(7)),
            now = now,
        )
        assertTrue(
            "Incremental sync must never query HealthConnectClient when only READ_EXERCISE_ROUTES is granted",
            fakeClient.readTypesRequested.isEmpty(),
        )
        val routeSummary = result.summaries.single { it.typeKey == "exercise_routes" }
        assertEquals(0, routeSummary.recordCount)
    }

    @Test
    fun vaultUploadValidationRejectsDeferredTypesAndUnconsentedRoutes() {
        assertTrue(isDeferredExcludedHealthType("blood_glucose"))
        assertTrue(isDeferredExcludedHealthType("nutrition"))
        assertTrue(isDeferredExcludedHealthType("menstruation"))
        assertTrue(isDeferredExcludedHealthType("READ_MEDICAL_DATA_LAB_RESULTS"))
        assertFalse(isDeferredExcludedHealthType("oxygen_saturation"))
        assertFalse(isDeferredExcludedHealthType("body_weight"))

        val deferredBatch = HealthConnectVaultSyncBatch(
            capturedAtIso = "2028-04-10T06:05:00Z",
            rawVitalSamples = listOf(
                RawVitalSampleDto(
                    originRecordId = "v-deferred",
                    deviceId = "dev-fitbit",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metric = "blood_glucose",
                    startTimeIso = "2028-04-10T06:00:00Z",
                    endTimeIso = "2028-04-10T06:00:00Z",
                    value = 95.0,
                    unit = "mg/dL",
                ),
            ),
        )
        var deferredThrew = false
        try {
            validateHealthUploadBatch(deferredBatch)
        } catch (_: IllegalArgumentException) {
            deferredThrew = true
        }
        assertTrue("Deferred metric blood_glucose must be rejected before upload", deferredThrew)

        val validBatch = HealthConnectVaultSyncBatch(
            capturedAtIso = "2028-04-10T06:05:00Z",
            rawRhrSamples = listOf(
                RawRhrSampleDto(
                    originRecordId = "rhr-1",
                    deviceId = "dev-fitbit",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    recordedAtIso = "2028-04-10T05:30:00Z",
                    value = 52L,
                ),
            ),
            rawHrvSamples = listOf(
                RawHrvSampleDto(
                    originRecordId = "hrv-1",
                    deviceId = "dev-fitbit",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    recordedAtIso = "2028-04-10T05:30:00Z",
                    value = 66.2,
                ),
            ),
        )

        val unconsentedRoute = ConsentedWorkoutRouteUpload(
            workoutOriginRecordId = "ex-1",
            consentGranted = false,
            points = listOf(
                ConsentedRoutePointUpload(
                    recordedAtIso = "2028-04-10T07:00:00Z",
                    latitude = 37.7749,
                    longitude = -122.4194,
                ),
            ),
        )
        var unconsentedThrew = false
        try {
            validateHealthUploadBatch(validBatch, listOf(unconsentedRoute))
        } catch (_: IllegalArgumentException) {
            unconsentedThrew = true
        }
        assertTrue("Unconsented exercise route must be rejected before upload", unconsentedThrew)

        val encoded = encodeCanonicalHealthIngestPayload(
            batch = validBatch,
            batchId = "batch-test-1",
            consentedRoutes = listOf(unconsentedRoute.copy(consentGranted = true)),
            defaultZoneId = utc,
        )
        assertTrue(encoded.contains("\"hrv_samples\""))
        assertTrue(encoded.contains("\"rhr_samples\""))
        assertTrue(encoded.contains("\"rmssd\""))
        assertTrue(encoded.contains("\"workout_routes\""))
    }

    @Test
    fun healthV5UiStateWithLocalSnapshotPreservesRmssdAndNullReadiness() {
        val refDate = LocalDate.of(2028, 4, 10)
        val snapshot = buildLocalHealthConnectSnapshot(
            sleepSessions = listOf(
                HealthConnectSleepSample(
                    id = "s-2",
                    source = "Fitbit",
                    startTime = Instant.parse("2028-04-09T23:00:00Z"),
                    endTime = Instant.parse("2028-04-10T06:30:00Z"),
                    asleepMinutes = 450,
                    stageCount = 4,
                ),
            ),
            hrvRmssdSamples = listOf(
                HealthConnectHrvRmssdSample(
                    id = "h-2",
                    source = "Fitbit",
                    time = Instant.parse("2028-04-10T06:00:00Z"),
                    rmssdMillis = 71.0,
                ),
            ),
            rhrSamples = listOf(
                HealthConnectRhrSample(
                    id = "r-2",
                    source = "Fitbit",
                    time = Instant.parse("2028-04-10T06:00:00Z"),
                    beatsPerMinute = 50L,
                ),
            ),
            referenceDate = refDate,
            zoneId = utc,
        )

        val baseState = HealthV5UiState(
            scoreDate = refDate,
            core = HealthViewState(
                day = HealthDay(),
            ),
        )
        val merged = baseState.withLocalHealthConnectSnapshot(snapshot)
        assertNull("Local snapshot must never fabricate a readiness score", merged.readinessScore)
        assertEquals(450, merged.core.day?.sleep?.single()?.asleepMinutes)
        assertEquals(50, merged.core.day?.restingBpm)
        assertTrue(merged.core.day?.hrvMs?.keys?.all { it.method == HrvMethod.RMSSD } == true)
        assertTrue(merged.core.day?.hrvMs?.keys?.none { it.method == HrvMethod.SDNN } == true)
    }

    private fun testMetadata(id: String, packageName: String): Metadata {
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
            Metadata.RECORDING_METHOD_UNKNOWN,
            id,
            DataOrigin(packageName),
            now,
            null,
            0L,
            null,
        )
    }
}
