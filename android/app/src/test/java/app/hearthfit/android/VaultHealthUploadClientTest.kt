package app.hearthfit.android

import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.InvalidHealthRecords
import app.hearthfit.android.platform.RawActivitySampleDto
import app.hearthfit.android.platform.RawBodySampleDto
import app.hearthfit.android.platform.RawDeletionTombstoneDto
import app.hearthfit.android.platform.RawHrPointDto
import app.hearthfit.android.platform.RawHrSampleDto
import app.hearthfit.android.platform.RawHrvSampleDto
import app.hearthfit.android.platform.RawRhrSampleDto
import app.hearthfit.android.platform.RawSleepSessionDto
import app.hearthfit.android.platform.RawSleepStageDto
import app.hearthfit.android.platform.RawVitalSampleDto
import app.hearthfit.android.platform.RawWorkoutDto
import app.hearthfit.android.ui.health.ConsentedRoutePointUpload
import app.hearthfit.android.ui.health.ConsentedWorkoutRouteUpload
import app.hearthfit.android.ui.health.VaultHealthUploadAck
import app.hearthfit.android.ui.health.encodeCanonicalHealthIngestPayload
import app.hearthfit.android.ui.health.isDeferredExcludedHealthType
import app.hearthfit.android.ui.health.parseCanonicalHealthHrvResponse
import app.hearthfit.android.ui.health.parseCanonicalHealthRhrResponse
import app.hearthfit.android.ui.health.parseCanonicalHealthSleepResponse
import app.hearthfit.android.ui.health.validRecords
import app.hearthfit.android.ui.health.validateHealthUploadBatch
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies 1:1 JSON wire parity between [VaultHealthUploadClient] and PR #70 (`a660cbd`):
 * - `POST /api/v1/sync/canonical/health` (`CanonicalHealthIngestRequest` / `CanonicalHealthIngestResponse`)
 * - Phase B `GET /api/v1/sync/canonical/health/{sleep,hrv,rhr}` responses
 * - Client-side rejection of deferred excluded types and unconsented routes
 * - Zero health values in log summaries (`safeCountSummary`)
 */
class VaultHealthUploadClientTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun encodeCanonicalHealthIngestPayloadMatchesPr70RustStructsFieldForField() {
        val batch = HealthConnectVaultSyncBatch(
            capturedAtIso = "2026-05-06T12:00:00Z",
            historyLimited = false,
            rawSleepSessions = listOf(
                RawSleepSessionDto(
                    originRecordId = "sleep-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    startTimeIso = "2026-05-06T04:00:00Z",
                    endTimeIso = "2026-05-06T11:30:00Z",
                    startZoneOffset = "-05:00",
                    endZoneOffset = "-05:00",
                    asleepMinutes = 432,
                    stages = listOf(
                        RawSleepStageDto("2026-05-06T04:15:00Z", "2026-05-06T05:45:00Z", "deep"),
                        RawSleepStageDto("2026-05-06T05:45:00Z", "2026-05-06T07:15:00Z", "light"),
                    ),
                    sourceRevision = 3L,
                ),
            ),
            rawHrvSamples = listOf(
                RawHrvSampleDto(
                    originRecordId = "hrv-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    method = "rmssd",
                    recordedAtIso = "2026-05-06T10:30:00Z",
                    zoneOffset = "-05:00",
                    value = 64.5,
                    sourceRevision = 2L,
                ),
            ),
            rawRhrSamples = listOf(
                RawRhrSampleDto(
                    originRecordId = "rhr-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    recordedAtIso = "2026-05-06T11:00:00Z",
                    zoneOffset = "-05:00",
                    value = 52L,
                    sourceRevision = 2L,
                ),
            ),
            rawHrSamples = listOf(
                RawHrSampleDto(
                    originRecordId = "hr-batch-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    startTimeIso = "2026-05-06T14:00:00Z",
                    endTimeIso = "2026-05-06T14:05:00Z",
                    startZoneOffset = "-05:00",
                    samples = listOf(
                        RawHrPointDto("2026-05-06T14:00:00Z", 138L),
                        RawHrPointDto("2026-05-06T14:05:00Z", 152L),
                    ),
                    sourceRevision = 1L,
                ),
            ),
            rawVitalSamples = listOf(
                RawVitalSampleDto(
                    originRecordId = "skin-1:baseline",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metric = "skin_temperature",
                    startTimeIso = "2026-05-06T04:00:00Z",
                    endTimeIso = "2026-05-06T11:30:00Z",
                    startZoneOffset = "-05:00",
                    value = 34.2,
                    unit = "°C",
                    valueKind = "baseline",
                    measurementLocation = "wrist",
                    sourceRevision = 1L,
                ),
                RawVitalSampleDto(
                    originRecordId = "skin-1:delta:0",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metric = "skin_temperature",
                    startTimeIso = "2026-05-06T08:00:00Z",
                    endTimeIso = "2026-05-06T08:00:00Z",
                    startZoneOffset = "-05:00",
                    value = -0.3,
                    unit = "°C",
                    valueKind = "delta",
                    measurementLocation = "wrist",
                    sourceRevision = 1L,
                ),
                RawVitalSampleDto(
                    originRecordId = "spo2-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metric = "oxygen_saturation",
                    startTimeIso = "2026-05-06T09:00:00Z",
                    endTimeIso = "2026-05-06T09:00:00Z",
                    startZoneOffset = "-05:00",
                    value = 98.0,
                    unit = "%",
                    sourceRevision = 1L,
                ),
            ),
            rawBodySamples = listOf(
                RawBodySampleDto(
                    originRecordId = "weight-1",
                    deviceId = "smart-scale",
                    deviceKind = "connected_equipment",
                    originatingApp = "com.scale.app",
                    metric = "weight",
                    recordedAtIso = "2026-05-06T12:10:00Z",
                    zoneOffset = "-05:00",
                    value = 79.4,
                    unit = "kg",
                ),
                RawBodySampleDto(
                    originRecordId = "bp-1:systolic",
                    deviceId = "bp-cuff",
                    deviceKind = "connected_equipment",
                    originatingApp = "com.bp.app",
                    metric = "blood_pressure_systolic",
                    recordedAtIso = "2026-05-06T12:15:00Z",
                    zoneOffset = "-05:00",
                    value = 118.0,
                    unit = "mmHg",
                    pairGroupId = "bp-1",
                ),
                RawBodySampleDto(
                    originRecordId = "bp-1:diastolic",
                    deviceId = "bp-cuff",
                    deviceKind = "connected_equipment",
                    originatingApp = "com.bp.app",
                    metric = "blood_pressure_diastolic",
                    recordedAtIso = "2026-05-06T12:15:00Z",
                    zoneOffset = "-05:00",
                    value = 76.0,
                    unit = "mmHg",
                    pairGroupId = "bp-1",
                ),
            ),
            rawActivitySamples = listOf(
                RawActivitySampleDto(
                    originRecordId = "steps-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metricType = "steps",
                    startTimeIso = "2026-05-06T12:00:00Z",
                    endTimeIso = "2026-05-06T13:00:00Z",
                    startZoneOffset = "-05:00",
                    endZoneOffset = "-05:00",
                    value = 3450.0,
                    unit = "count",
                ),
                RawActivitySampleDto(
                    originRecordId = "act-cal-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metricType = "active_calories",
                    startTimeIso = "2026-05-06T14:00:00Z",
                    endTimeIso = "2026-05-06T14:45:00Z",
                    startZoneOffset = "-05:00",
                    endZoneOffset = "-05:00",
                    value = 412.5,
                    unit = "kcal",
                ),
                RawActivitySampleDto(
                    originRecordId = "floors-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metricType = "floors_climbed",
                    startTimeIso = "2026-05-06T14:00:00Z",
                    endTimeIso = "2026-05-06T14:45:00Z",
                    value = 8.0,
                    unit = "floors",
                ),
                // Unsupported steps_cadence must be omitted instead of poisoning the Vault batch with 400.
                RawActivitySampleDto(
                    originRecordId = "scad-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metricType = "steps_cadence",
                    startTimeIso = "2026-05-06T14:00:00Z",
                    endTimeIso = "2026-05-06T14:00:00Z",
                    value = 172.0,
                    unit = "rpm",
                ),
            ),
            rawWorkouts = listOf(
                RawWorkoutDto(
                    originRecordId = "wk-1",
                    deviceId = "pixel-watch",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    title = "Tempo Run",
                    exerciseType = 56,
                    startTimeIso = "2026-05-06T14:00:00Z",
                    endTimeIso = "2026-05-06T14:45:00Z",
                    durationSeconds = 2700.0,
                ),
            ),
            tombstones = listOf(
                RawDeletionTombstoneDto(
                    originRecordId = "sleep-deleted-1",
                    recordTypeKey = "sleep_session",
                    deletedAtIso = "2026-05-06T15:00:00Z",
                ),
                RawDeletionTombstoneDto(
                    originRecordId = "hr-deleted-1",
                    recordTypeKey = "heart_rate",
                    deletedAtIso = "2026-05-06T15:00:00Z",
                ),
            ),
        )

        val consentedRoutes = listOf(
            ConsentedWorkoutRouteUpload(
                workoutOriginRecordId = "wk-1",
                consentGranted = true,
                points = listOf(
                    ConsentedRoutePointUpload("2026-05-06T14:00:00Z", 41.8800, -87.6300, 180.0),
                ),
            ),
        )

        var excluded = 0
        val supported = batch.validRecords { excluded += it }
        assertEquals(1, excluded)
        val encoded = encodeCanonicalHealthIngestPayload(
            batch = supported,
            batchId = "batch-test-001",
            consentedRoutes = consentedRoutes,
            defaultZoneId = ZoneOffset.UTC,
        )
        val root = json.parseToJsonElement(encoded).jsonObject

        assertEquals("batch-test-001", root["batch_id"]?.jsonPrimitive?.content)

        // 1. Sleep (1 live + 1 tombstone with is_deleted=true, zone offsets in seconds, light->core)
        val sleepArr = root["sleep_sessions"]!!.jsonArray
        assertEquals(2, sleepArr.size)
        val sleep0 = sleepArr[0].jsonObject
        assertEquals("sleep-1", sleep0["origin_record_id"]?.jsonPrimitive?.content)
        assertEquals(-18000, sleep0["start_zone_offset_sec"]?.jsonPrimitive?.int)
        assertEquals(-18000, sleep0["end_zone_offset_sec"]?.jsonPrimitive?.int)
        assertEquals(432L * 60_000L, sleep0["asleep_duration_ms"]?.jsonPrimitive?.long)
        assertEquals("core", sleep0["stages"]!!.jsonArray[1].jsonObject["stage"]?.jsonPrimitive?.content)
        assertTrue(sleepArr[1].jsonObject["is_deleted"]!!.jsonPrimitive.boolean)

        // 2. HRV RMSSD
        val hrv0 = root["hrv_samples"]!!.jsonArray[0].jsonObject
        assertEquals("rmssd", hrv0["method"]?.jsonPrimitive?.content)
        assertEquals("2026-05-06", hrv0["recorded_date"]?.jsonPrimitive?.content)
        assertEquals(64.5, hrv0["value_ms"]!!.jsonPrimitive.double, 0.001)

        // 3. RHR
        val rhr0 = root["rhr_samples"]!!.jsonArray[0].jsonObject
        assertEquals("2026-05-06", rhr0["recorded_date"]?.jsonPrimitive?.content)
        assertEquals(52.0, rhr0["bpm"]!!.jsonPrimitive.double, 0.001)

        // 4. Heart rate uses exact PR #70 key `heart_rate_samples` (2 points + 1 tombstone)
        assertNull(root["hr_samples"])
        val hrArr = root["heart_rate_samples"]!!.jsonArray
        assertEquals(3, hrArr.size)
        assertEquals("2026-05-06T14:00:00Z", hrArr[0].jsonObject["sample_time"]?.jsonPrimitive?.content)
        assertEquals(138.0, hrArr[0].jsonObject["bpm"]!!.jsonPrimitive.double, 0.001)
        assertEquals(-18000, hrArr[0].jsonObject["zone_offset_sec"]?.jsonPrimitive?.int)
        assertTrue(hrArr[2].jsonObject["is_deleted"]!!.jsonPrimitive.boolean)
        assertEquals("", hrArr[2].jsonObject["sample_time"]?.jsonPrimitive?.content)

        // 5. Vitals use `metric_type`, skin_temperature "baseline" -> "nightly_value", "°C" -> "degC", "%" -> "percent"
        val vitalArr = root["vital_samples"]!!.jsonArray
        assertEquals(3, vitalArr.size)
        val skinBase = vitalArr[0].jsonObject
        assertEquals("skin_temperature", skinBase["metric_type"]?.jsonPrimitive?.content)
        assertEquals("nightly_value", skinBase["value_kind"]?.jsonPrimitive?.content)
        assertEquals("degC", skinBase["unit"]?.jsonPrimitive?.content)
        assertEquals("wrist", skinBase["metadata"]?.jsonObject?.get("measurement_location")?.jsonPrimitive?.content)
        val skinDelta = vitalArr[1].jsonObject
        assertEquals("delta", skinDelta["value_kind"]?.jsonPrimitive?.content)
        assertEquals(-0.3, skinDelta["value"]!!.jsonPrimitive.double, 0.001)
        val spo2 = vitalArr[2].jsonObject
        assertEquals("oxygen_saturation", spo2["metric_type"]?.jsonPrimitive?.content)
        assertEquals("percent", spo2["unit"]?.jsonPrimitive?.content)

        // 6. Body samples use `metric_type` (`weight` -> `body_mass`), BP carries `pair_group_id` in metadata
        val bodyArr = root["body_samples"]!!.jsonArray
        assertEquals(3, bodyArr.size)
        assertEquals("body_mass", bodyArr[0].jsonObject["metric_type"]?.jsonPrimitive?.content)
        assertEquals("blood_pressure_systolic", bodyArr[1].jsonObject["metric_type"]?.jsonPrimitive?.content)
        assertEquals("systolic", bodyArr[1].jsonObject["value_kind"]?.jsonPrimitive?.content)
        assertEquals("bp-1", bodyArr[1].jsonObject["metadata"]?.jsonObject?.get("pair_group_id")?.jsonPrimitive?.content)
        assertEquals("diastolic", bodyArr[2].jsonObject["value_kind"]?.jsonPrimitive?.content)

        // 7. Activity samples: `steps` uses `int_value`, `active_calories` -> `active_energy_burned`, `floors_climbed` -> `flights_climbed`, `steps_cadence` filtered
        val actArr = root["activity_samples"]!!.jsonArray
        assertEquals(3, actArr.size)
        val stepsObj = actArr[0].jsonObject
        assertEquals("steps", stepsObj["metric_type"]?.jsonPrimitive?.content)
        assertEquals(3450L, stepsObj["int_value"]?.jsonPrimitive?.long)
        assertNull(stepsObj["real_value"])
        val activeObj = actArr[1].jsonObject
        assertEquals("active_energy_burned", activeObj["metric_type"]?.jsonPrimitive?.content)
        assertEquals(412.5, activeObj["real_value"]!!.jsonPrimitive.double, 0.001)
        assertNull(activeObj["int_value"])
        assertEquals("flights_climbed", actArr[2].jsonObject["metric_type"]?.jsonPrimitive?.content)

        // 8. Workouts, tombstones, and consented routes present
        assertEquals(1, root["workouts"]!!.jsonArray.size)
        assertEquals(2, root["tombstones"]!!.jsonArray.size)
        assertEquals(1, root["workout_routes"]!!.jsonArray.size)
        assertTrue(root["workout_routes"]!!.jsonArray[0].jsonObject["consent_granted"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun malformedRowsCannotSilentlyDisappearInConversion() {
        val time = "2027-01-01T07:00:00Z"
        val batch = HealthConnectVaultSyncBatch(
            capturedAtIso = time,
            rawSleepSessions = listOf(RawSleepSessionDto(originRecordId = "sleep", deviceId = "test",
                deviceKind = "watch", originatingApp = "fixture", startTimeIso = time, endTimeIso = time)),
            rawHrvSamples = listOf(RawHrvSampleDto(originRecordId = "hrv", deviceId = "test",
                deviceKind = "watch", originatingApp = "fixture", recordedAtIso = time, value = Double.NaN)),
            rawRhrSamples = listOf(RawRhrSampleDto(originRecordId = "rhr", deviceId = "test",
                deviceKind = "watch", originatingApp = "fixture", recordedAtIso = time, value = 0)),
            tombstones = listOf(RawDeletionTombstoneDto(originRecordId = "", recordTypeKey = "sleep_session",
                deletedAtIso = time)),
        )
        val error = runCatching { encodeCanonicalHealthIngestPayload(batch) }.exceptionOrNull()
        assertEquals(4, (error as InvalidHealthRecords).count)
        assertFalse(error.message!!.contains(time))
    }

    @Test
    fun parsesCanonicalHealthIngestResponseAndPhaseBReadPayloads() {
        val ackJson = """
            {
              "vault_revision": 42,
              "read_only_health": true,
              "accepted_sleep": 1,
              "accepted_hrv": 2,
              "accepted_rhr": 1,
              "accepted_heart_rate": 120,
              "accepted_vitals": 4,
              "accepted_body": 3,
              "accepted_activity": 15,
              "ignored_stale": 1,
              "blocked_tombstoned": 2
            }
        """.trimIndent()
        val ack = json.decodeFromString<VaultHealthUploadAck>(ackJson)
        assertEquals(42L, ack.vaultRevision)
        assertTrue(ack.readOnlyHealth)
        assertEquals(120, ack.acceptedHeartRate)
        assertEquals(4, ack.acceptedVitals)
        assertEquals(3, ack.acceptedBody)
        assertEquals(15, ack.acceptedActivity)
        assertEquals(1, ack.ignoredStale)
        assertEquals(2, ack.blockedTombstoned)

        val sleepJson = """
            {
              "vault_revision": 42,
              "read_only_health": true,
              "from": "2026-05-01",
              "through": "2026-05-06",
              "tz_offset_minutes": -300,
              "sleep_goal_hours": 8.0,
              "is_estimate": true,
              "baseline": {
                "window_days": 28,
                "min_days": 7,
                "from": "2026-04-08",
                "through": "2026-05-05",
                "median_asleep_minutes": 448.0,
                "days_count": 14,
                "days_needed": 0
              },
              "days": [
                {
                  "date": "2026-05-06",
                  "main_sleep": {
                    "date": "2026-05-06",
                    "start_ms": 1778040000000,
                    "end_ms": 1778067000000,
                    "asleep_duration_ms": 25920000,
                    "in_bed_duration_ms": 27000000,
                    "efficiency": 0.96,
                    "stages": [{"start_ms": 1778040900000, "end_ms": 1778046300000, "stage": "deep"}],
                    "stage_totals_ms": {"awake_ms": 600000, "rem_ms": 5400000, "core_ms": 14520000, "deep_ms": 5400000, "unspecified_ms": 0},
                    "start_zone_offset_sec": -18000,
                    "end_zone_offset_sec": -18000,
                    "sources": ["Pixel Watch"]
                  },
                  "naps": []
                }
              ],
              "sources": ["Pixel Watch"]
            }
        """.trimIndent()
        val sleepResp = parseCanonicalHealthSleepResponse(sleepJson)
        assertEquals(42L, sleepResp.vaultRevision)
        assertEquals(448.0, sleepResp.baseline.medianAsleepMinutes!!, 0.001)
        assertEquals(1, sleepResp.days.size)
        assertNotNull(sleepResp.days[0].mainSleep)
        assertEquals(5400000L, sleepResp.days[0].mainSleep!!.stageTotalsMs!!.deepMs)

        val hrvJson = """
            {
              "vault_revision": 42,
              "read_only_health": true,
              "from": "2026-05-01",
              "through": "2026-05-06",
              "tz_offset_minutes": -300,
              "baseline_window_days": 28,
              "baseline_min_days": 7,
              "baseline_from": "2026-04-08",
              "baseline_through": "2026-05-05",
              "series": [
                {
                  "device_id": "pixel-watch",
                  "ecosystem": "android",
                  "device_kind": "watch_or_wearable",
                  "method": "rmssd",
                  "source_label": "Pixel Watch",
                  "originating_apps": ["Fitbit"],
                  "baseline_median_ms": 61.0,
                  "baseline_days": 12,
                  "days_needed": 0,
                  "latest_value_ms": 64.5,
                  "daily": [{"date": "2026-05-06", "value_ms": 64.5, "sample_count": 1, "source_label": "Pixel Watch"}],
                  "samples": [{"origin_record_id": "hrv-1", "recorded_date": "2026-05-06", "recorded_at_ms": 1778063400000, "value_ms": 64.5, "originating_app": "Fitbit", "source_revision": 2}]
                }
              ],
              "sources": ["Pixel Watch"]
            }
        """.trimIndent()
        val hrvResp = parseCanonicalHealthHrvResponse(hrvJson)
        assertEquals(1, hrvResp.series.size)
        assertEquals("rmssd", hrvResp.series[0].method)
        assertEquals(61.0, hrvResp.series[0].baselineMedianMs!!, 0.001)
        assertEquals(64.5, hrvResp.series[0].daily[0].valueMs, 0.001)

        val rhrJson = """
            {
              "vault_revision": 42,
              "read_only_health": true,
              "from": "2026-05-01",
              "through": "2026-05-06",
              "tz_offset_minutes": -300,
              "baseline": {
                "window_days": 28,
                "min_days": 7,
                "from": "2026-04-08",
                "through": "2026-05-05",
                "median_bpm": 53.0,
                "days_count": 14,
                "days_needed": 0
              },
              "days": [
                {
                  "date": "2026-05-06",
                  "selected_bpm": 52.0,
                  "selected_device_id": "pixel-watch",
                  "selected_source_label": "Pixel Watch",
                  "samples": [{"origin_record_id": "rhr-1", "ecosystem": "android", "device_id": "pixel-watch", "device_kind": "watch_or_wearable", "recorded_at_ms": 1778065200000, "bpm": 52.0, "source_revision": 2}]
                }
              ],
              "sources": ["Pixel Watch"]
            }
        """.trimIndent()
        val rhrResp = parseCanonicalHealthRhrResponse(rhrJson)
        assertEquals(53.0, rhrResp.baseline.medianBpm!!, 0.001)
        assertEquals(52.0, rhrResp.days[0].selectedBpm!!, 0.001)
    }

    @Test
    fun rejectsDeferredExcludedTypesAndUnconsentedRoutesClientSide() {
        val deferredNames = listOf("nutrition", "hydration", "caffeine", "blood_glucose", "dietary_water", "clinical_records")
        for (deferred in deferredNames) {
            assertTrue("Expected $deferred to be deferred", isDeferredExcludedHealthType(deferred))
            val batch = HealthConnectVaultSyncBatch(
                capturedAtIso = "2026-05-06T12:00:00Z",
                rawVitalSamples = listOf(
                    RawVitalSampleDto(
                        originRecordId = "def-1",
                        deviceId = "d1",
                        deviceKind = "phone",
                        originatingApp = "app",
                        metric = deferred,
                        startTimeIso = "2026-05-06T12:00:00Z",
                        endTimeIso = "2026-05-06T12:00:00Z",
                        value = 100.0,
                        unit = "unit",
                    ),
                ),
            )
            var threw = false
            try {
                encodeCanonicalHealthIngestPayload(batch)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected deferred metric $deferred to throw before serialization", threw)
        }

        val unconsentedRoute = ConsentedWorkoutRouteUpload(
            workoutOriginRecordId = "wk-unconsented",
            consentGranted = false,
            points = listOf(ConsentedRoutePointUpload("2026-05-06T14:00:00Z", 41.88, -87.63)),
        )
        var routeThrew = false
        try {
            validateHealthUploadBatch(
                HealthConnectVaultSyncBatch(capturedAtIso = "2026-05-06T12:00:00Z"),
                consentedRoutes = listOf(unconsentedRoute),
            )
        } catch (_: IllegalArgumentException) {
            routeThrew = true
        }
        assertTrue("Unconsented exercise route must be rejected before upload", routeThrew)
    }

    @Test
    fun safeCountSummaryNeverContainsHealthValues() {
        val batch = HealthConnectVaultSyncBatch(
            capturedAtIso = "2026-05-06T12:00:00Z",
            rawSleepSessions = listOf(
                RawSleepSessionDto(
                    originRecordId = "s-1",
                    deviceId = "watch",
                    deviceKind = "watch",
                    originatingApp = "fit",
                    startTimeIso = "2026-05-06T04:00:00Z",
                    endTimeIso = "2026-05-06T11:30:00Z",
                    asleepMinutes = 437,
                ),
            ),
            rawHrvSamples = listOf(
                RawHrvSampleDto(
                    originRecordId = "h-1",
                    deviceId = "watch",
                    deviceKind = "watch",
                    originatingApp = "fit",
                    recordedAtIso = "2026-05-06T10:30:00Z",
                    value = 67.5,
                ),
            ),
            rawVitalSamples = listOf(
                RawVitalSampleDto(
                    originRecordId = "v-1",
                    deviceId = "watch",
                    deviceKind = "watch",
                    originatingApp = "fit",
                    metric = "oxygen_saturation",
                    startTimeIso = "2026-05-06T09:00:00Z",
                    endTimeIso = "2026-05-06T09:00:00Z",
                    value = 98.4,
                    unit = "%",
                ),
            ),
        )
        val summary = batch.safeCountSummary()
        assertTrue(summary.contains("sleep=1"))
        assertTrue(summary.contains("hrv=1"))
        assertTrue(summary.contains("vitals=1"))
        assertFalse(summary.contains("437"))
        assertFalse(summary.contains("67.5"))
        assertFalse(summary.contains("98.4"))
    }
}
