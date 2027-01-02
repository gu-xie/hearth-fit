package app.hearthfit.android.ui.health

import android.util.Log
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.platform.HEALTH_CONNECT_ECOSYSTEM
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.InvalidHealthRecords
import app.hearthfit.android.platform.RawActivitySampleDto
import app.hearthfit.android.platform.RawBodySampleDto
import app.hearthfit.android.platform.RawDeletionTombstoneDto
import app.hearthfit.android.platform.RawHrSampleDto
import app.hearthfit.android.platform.RawHrvSampleDto
import app.hearthfit.android.platform.RawRhrSampleDto
import app.hearthfit.android.platform.RawSleepSessionDto
import app.hearthfit.android.platform.RawVitalSampleDto
import app.hearthfit.android.platform.RawWorkoutDto
import app.hearthfit.android.platform.verifiedFor
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val VAULT_CANONICAL_HEALTH_PATH = "/api/v1/sync/canonical/health"
internal const val VAULT_CANONICAL_HEALTH_SLEEP_PATH = "/api/v1/sync/canonical/health/sleep"
internal const val VAULT_CANONICAL_HEALTH_HRV_PATH = "/api/v1/sync/canonical/health/hrv"
internal const val VAULT_CANONICAL_HEALTH_RHR_PATH = "/api/v1/sync/canonical/health/rhr"
private const val VAULT_HEALTH_UPLOAD_LOG_TAG = "VaultHealthUpload"
private const val MAX_CANONICAL_HEALTH_SPAN_DAYS = 90L

private val vaultHealthUploadJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Deferred / excluded metric aliases and prefixes matching `vault/contracts/health-read-set.json`.
 * Client-side upload validation fails closed if any deferred category ever appears in a batch.
 */
private val DEFERRED_EXCLUDED_METRICS: Set<String> = setOf(
    "nutrition",
    "hydration",
    "water",
    "dietary_water",
    "caffeine",
    "dietary_caffeine",
    "blood_glucose",
    "glucose",
    "height",
    "body_water_mass",
    "body_water",
    "bone_mass",
    "basal_metabolic_rate",
    "bmr",
    "mindfulness",
    "mindful_session",
    "cycle",
    "menstruation",
    "menstrual_flow",
    "ovulation_test",
    "cervical_mucus",
    "basal_body_temperature",
    "intermenstrual_bleeding",
    "sexual_activity",
    "clinical_records",
    "clinical_record",
    "medical_records",
    "medical_data",
)

private val DEFERRED_EXCLUDED_PREFIXES: List<String> = listOf(
    "dietary",
    "medical_",
    "clinical_",
    "read_medical_data",
)

@Serializable
internal data class ConsentedRoutePointUpload(
    @SerialName("recorded_at") val recordedAtIso: String,
    val latitude: Double,
    val longitude: Double,
    @SerialName("altitude_meters") val altitudeMeters: Double? = null,
)

/**
 * Foreground-consented exercise route payload for optional upload.
 * Criterion 13: [consentGranted] MUST be `true` — routes without explicit foreground consent
 * are rejected before serialization and never transmitted.
 */
@Serializable
internal data class ConsentedWorkoutRouteUpload(
    @SerialName("workout_origin_record_id") val workoutOriginRecordId: String,
    @SerialName("consent_granted") val consentGranted: Boolean,
    val points: List<ConsentedRoutePointUpload> = emptyList(),
)

/**
 * Exact 1:1 mirror of Vault `CanonicalHealthIngestResponse` (`vault/crates/core/src/canonical_triage.rs`).
 */
@Serializable
internal data class VaultHealthUploadAck(
    @SerialName("vault_revision") val vaultRevision: Long = 0L,
    @SerialName("read_only_health") val readOnlyHealth: Boolean = true,
    @SerialName("accepted_sleep") val acceptedSleep: Int = 0,
    @SerialName("accepted_hrv") val acceptedHrv: Int = 0,
    @SerialName("accepted_rhr") val acceptedRhr: Int = 0,
    @SerialName("accepted_heart_rate") val acceptedHeartRate: Int = 0,
    @SerialName("accepted_vitals") val acceptedVitals: Int = 0,
    @SerialName("accepted_body") val acceptedBody: Int = 0,
    @SerialName("accepted_activity") val acceptedActivity: Int = 0,
    @SerialName("ignored_stale") val ignoredStale: Int = 0,
    @SerialName("blocked_tombstoned") val blockedTombstoned: Int = 0,
    @kotlinx.serialization.Transient val acceptedWorkouts: Int = 0,
    @kotlinx.serialization.Transient val ignoredWorkouts: Int = 0,
)

// ---------------------------------------------------------------------------
// Phase B Canonical Read Responses (1:1 with `vault/crates/core/src/health_read_set_store.rs`)
// ---------------------------------------------------------------------------

@Serializable
internal data class CanonicalSleepBaseline(
    @SerialName("window_days") val windowDays: Long = 28L,
    @SerialName("min_days") val minDays: Int = 7,
    val from: String = "",
    val through: String = "",
    @SerialName("median_asleep_minutes") val medianAsleepMinutes: Double? = null,
    @SerialName("days_count") val daysCount: Int = 0,
    @SerialName("days_needed") val daysNeeded: Int = 7,
)

@Serializable
internal data class CanonicalSleepStageSegment(
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    val stage: String,
)

@Serializable
internal data class CanonicalSleepStageTotalsMs(
    @SerialName("awake_ms") val awakeMs: Long = 0L,
    @SerialName("rem_ms") val remMs: Long = 0L,
    @SerialName("core_ms") val coreMs: Long = 0L,
    @SerialName("deep_ms") val deepMs: Long = 0L,
    @SerialName("unspecified_ms") val unspecifiedMs: Long = 0L,
)

@Serializable
internal data class CanonicalSleepSessionDetail(
    val date: String,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    @SerialName("asleep_duration_ms") val asleepDurationMs: Long,
    @SerialName("in_bed_duration_ms") val inBedDurationMs: Long? = null,
    val efficiency: Double? = null,
    val stages: List<CanonicalSleepStageSegment> = emptyList(),
    @SerialName("stage_totals_ms") val stageTotalsMs: CanonicalSleepStageTotalsMs? = null,
    @SerialName("start_zone_offset_sec") val startZoneOffsetSec: Int = 0,
    @SerialName("end_zone_offset_sec") val endZoneOffsetSec: Int = 0,
    @SerialName("tz_name") val tzName: String? = null,
    val sources: List<String> = emptyList(),
    @SerialName("start_offset_supplied") val startOffsetSupplied: Boolean? = null,
    @SerialName("end_offset_supplied") val endOffsetSupplied: Boolean? = null,
    val report: SleepReport? = null,
)

@Serializable
internal data class CanonicalSleepDayDetail(
    val date: String,
    @SerialName("main_sleep") val mainSleep: CanonicalSleepSessionDetail? = null,
    val naps: List<CanonicalSleepSessionDetail> = emptyList(),
    val headline: String? = null,
)

@Serializable
internal data class CanonicalHealthSleepResponse(
    @SerialName("vault_revision") val vaultRevision: Long = 0L,
    @SerialName("read_only_health") val readOnlyHealth: Boolean = true,
    val from: String = "",
    val through: String = "",
    @SerialName("tz_offset_minutes") val tzOffsetMinutes: Int = 0,
    @SerialName("sleep_goal_hours") val sleepGoalHours: Double = DEFAULT_SLEEP_GOAL / 60.0,
    @SerialName("is_estimate") val isEstimate: Boolean = true,
    val baseline: CanonicalSleepBaseline = CanonicalSleepBaseline(),
    val days: List<CanonicalSleepDayDetail> = emptyList(),
    @SerialName("latest_completed") val latestCompleted: String? = null,
    val schedule: SleepSchedule? = null,
    val sources: List<String> = emptyList(),
)

@Serializable
internal data class CanonicalHrvRawPoint(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("recorded_date") val recordedDate: String,
    @SerialName("recorded_at_ms") val recordedAtMs: Long,
    @SerialName("value_ms") val valueMs: Double,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("source_revision") val sourceRevision: Long = 1L,
)

@Serializable
internal data class CanonicalHrvDailyPoint(
    val date: String,
    @SerialName("value_ms") val valueMs: Double,
    @SerialName("sample_count") val sampleCount: Int = 0,
    @SerialName("source_label") val sourceLabel: String = "",
)

@Serializable
internal data class CanonicalHrvSeriesDetail(
    @SerialName("device_id") val deviceId: String,
    val ecosystem: String = "",
    @SerialName("device_kind") val deviceKind: String = "unknown",
    val method: String,
    @SerialName("source_label") val sourceLabel: String = "",
    @SerialName("originating_apps") val originatingApps: List<String> = emptyList(),
    @SerialName("baseline_median_ms") val baselineMedianMs: Double? = null,
    @SerialName("baseline_days") val baselineDays: Int = 0,
    @SerialName("days_needed") val daysNeeded: Int = 7,
    @SerialName("latest_value_ms") val latestValueMs: Double? = null,
    val daily: List<CanonicalHrvDailyPoint> = emptyList(),
    val samples: List<CanonicalHrvRawPoint> = emptyList(),
)

@Serializable
internal data class CanonicalHealthHrvResponse(
    @SerialName("vault_revision") val vaultRevision: Long = 0L,
    @SerialName("read_only_health") val readOnlyHealth: Boolean = true,
    val from: String = "",
    val through: String = "",
    @SerialName("tz_offset_minutes") val tzOffsetMinutes: Int = 0,
    @SerialName("baseline_window_days") val baselineWindowDays: Long = 28L,
    @SerialName("baseline_min_days") val baselineMinDays: Int = 7,
    @SerialName("baseline_from") val baselineFrom: String = "",
    @SerialName("baseline_through") val baselineThrough: String = "",
    val series: List<CanonicalHrvSeriesDetail> = emptyList(),
    val sources: List<String> = emptyList(),
)

@Serializable
internal data class CanonicalRhrBaseline(
    @SerialName("window_days") val windowDays: Long = 28L,
    @SerialName("min_days") val minDays: Int = 7,
    val from: String = "",
    val through: String = "",
    @SerialName("median_bpm") val medianBpm: Double? = null,
    @SerialName("days_count") val daysCount: Int = 0,
    @SerialName("days_needed") val daysNeeded: Int = 7,
)

@Serializable
internal data class CanonicalRhrRawPoint(
    @SerialName("origin_record_id") val originRecordId: String,
    val ecosystem: String = "",
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("device_kind") val deviceKind: String = "unknown",
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("recorded_at_ms") val recordedAtMs: Long,
    val bpm: Double,
    @SerialName("source_revision") val sourceRevision: Long = 1L,
)

@Serializable
internal data class CanonicalRhrDailyDetail(
    val date: String,
    @SerialName("selected_bpm") val selectedBpm: Double? = null,
    @SerialName("selected_device_id") val selectedDeviceId: String? = null,
    @SerialName("selected_source_label") val selectedSourceLabel: String? = null,
    val samples: List<CanonicalRhrRawPoint> = emptyList(),
)

@Serializable
internal data class CanonicalHealthRhrResponse(
    @SerialName("vault_revision") val vaultRevision: Long = 0L,
    @SerialName("read_only_health") val readOnlyHealth: Boolean = true,
    val from: String = "",
    val through: String = "",
    @SerialName("tz_offset_minutes") val tzOffsetMinutes: Int = 0,
    val baseline: CanonicalRhrBaseline = CanonicalRhrBaseline(),
    val days: List<CanonicalRhrDailyDetail> = emptyList(),
    val sources: List<String> = emptyList(),
)

internal fun parseCanonicalHealthSleepResponse(payloadJson: String): CanonicalHealthSleepResponse =
    vaultHealthUploadJson.decodeFromString(payloadJson)

internal fun parseCanonicalHealthHrvResponse(payloadJson: String): CanonicalHealthHrvResponse =
    vaultHealthUploadJson.decodeFromString(payloadJson)

internal fun parseCanonicalHealthRhrResponse(payloadJson: String): CanonicalHealthRhrResponse =
    vaultHealthUploadJson.decodeFromString(payloadJson)

// ---------------------------------------------------------------------------
// POST /api/v1/sync/canonical/health Wire DTOs (1:1 with `canonical_triage.rs` + `health_read_set_store.rs`)
// ---------------------------------------------------------------------------

@Serializable
private data class CanonicalSleepStageWire(
    val unknown: Boolean? = null,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    val stage: String,
)

@Serializable
private data class CanonicalSleepIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    @SerialName("start_zone_offset_sec") val startZoneOffsetSec: Int? = null,
    @SerialName("end_zone_offset_sec") val endZoneOffsetSec: Int? = null,
    @SerialName("tz_name") val tzName: String? = null,
    @SerialName("asleep_duration_ms") val asleepDurationMs: Long,
    @SerialName("in_bed_duration_ms") val inBedDurationMs: Long? = null,
    val stages: List<CanonicalSleepStageWire> = emptyList(),
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

@Serializable
private data class CanonicalHrvIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    val method: String,
    @SerialName("recorded_date") val recordedDate: String,
    @SerialName("recorded_at_ms") val recordedAtMs: Long,
    @SerialName("value_ms") val valueMs: Double,
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

@Serializable
private data class CanonicalRhrIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("recorded_date") val recordedDate: String,
    @SerialName("recorded_at_ms") val recordedAtMs: Long,
    val bpm: Double,
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

@Serializable
private data class CanonicalHeartRateIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("workout_origin_id") val workoutOriginId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("sample_time") val sampleTime: String,
    val bpm: Double,
    @SerialName("zone_offset_sec") val zoneOffsetSec: Int? = null,
    @SerialName("tz_name") val tzName: String? = null,
    val metadata: JsonObject? = null,
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

@Serializable
private data class CanonicalVitalIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("metric_type") val metricType: String,
    @SerialName("value_kind") val valueKind: String? = null,
    val value: Double,
    @SerialName("secondary_value") val secondaryValue: Double? = null,
    val unit: String? = null,
    @SerialName("recorded_date") val recordedDate: String,
    @SerialName("recorded_at_ms") val recordedAtMs: Long,
    @SerialName("end_at_ms") val endAtMs: Long? = null,
    @SerialName("zone_offset_sec") val zoneOffsetSec: Int? = null,
    @SerialName("tz_name") val tzName: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("recording_method") val recordingMethod: String? = null,
    val metadata: JsonObject? = null,
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

@Serializable
private data class CanonicalBodyIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("metric_type") val metricType: String,
    @SerialName("value_kind") val valueKind: String? = null,
    val value: Double,
    @SerialName("secondary_value") val secondaryValue: Double? = null,
    val unit: String? = null,
    @SerialName("recorded_date") val recordedDate: String,
    @SerialName("recorded_at_ms") val recordedAtMs: Long,
    @SerialName("zone_offset_sec") val zoneOffsetSec: Int? = null,
    @SerialName("tz_name") val tzName: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("recording_method") val recordingMethod: String? = null,
    val metadata: JsonObject? = null,
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

@Serializable
private data class CanonicalActivityIngestWire(
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("metric_type") val metricType: String,
    @SerialName("start_time") val startTime: String,
    @SerialName("end_time") val endTime: String,
    @SerialName("start_zone_offset_sec") val startZoneOffsetSec: Int? = null,
    @SerialName("end_zone_offset_sec") val endZoneOffsetSec: Int? = null,
    @SerialName("tz_name") val tzName: String? = null,
    @SerialName("int_value") val intValue: Long? = null,
    @SerialName("real_value") val realValue: Double? = null,
    val unit: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_tier") val deviceTier: String? = null,
    @SerialName("device_kind") val deviceKind: String? = null,
    @SerialName("originating_app") val originatingApp: String? = null,
    @SerialName("recording_method") val recordingMethod: String? = null,
    val metadata: JsonObject? = null,
    @SerialName("source_revision") val sourceRevision: Long? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

/**
 * Exact 1:1 canonical health ingest wire payload for `POST /api/v1/sync/canonical/health`
 * (`vault/crates/core/src/canonical_triage.rs::CanonicalHealthIngestRequest`).
 *
 * Carries all 7 Vault canonical families (`sleep_sessions`, `hrv_samples`, `rhr_samples`,
 * `heart_rate_samples`, `vital_samples`, `body_samples`, `activity_samples`), plus additive
 * `workouts`, `tombstones`, and foreground-consented `workout_routes` (ignored cleanly by
 * Vault serde when unused).
 */
@Serializable
private data class CanonicalHealthIngestWire(
    @SerialName("batch_id") val batchId: String,
    @SerialName("schema_version") val schemaVersion: Int,
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("captured_at") val capturedAtIso: String,
    @SerialName("history_limited") val historyLimited: Boolean = false,
    @SerialName("sleep_sessions") val sleepSessions: List<CanonicalSleepIngestWire> = emptyList(),
    @SerialName("hrv_samples") val hrvSamples: List<CanonicalHrvIngestWire> = emptyList(),
    @SerialName("rhr_samples") val rhrSamples: List<CanonicalRhrIngestWire> = emptyList(),
    @SerialName("heart_rate_samples") val heartRateSamples: List<CanonicalHeartRateIngestWire> = emptyList(),
    @SerialName("vital_samples") val vitalSamples: List<CanonicalVitalIngestWire> = emptyList(),
    @SerialName("body_samples") val bodySamples: List<CanonicalBodyIngestWire> = emptyList(),
    @SerialName("activity_samples") val activitySamples: List<CanonicalActivityIngestWire> = emptyList(),
    val workouts: List<RawWorkoutDto> = emptyList(),
    val tombstones: List<RawDeletionTombstoneDto> = emptyList(),
    @SerialName("workout_routes") val workoutRoutes: List<ConsentedWorkoutRouteUpload> = emptyList(),
)

/**
 * Validates that [metricOrType] is not in the deferred/excluded health type set.
 */
internal fun isDeferredExcludedHealthType(metricOrType: String): Boolean {
    val normalized = metricOrType.trim().lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return false
    if (normalized in DEFERRED_EXCLUDED_METRICS) return true
    return DEFERRED_EXCLUDED_PREFIXES.any { prefix -> normalized.startsWith(prefix) }
}

/**
 * Enforces Issue #68 client-side upload invariants before serialization:
 * - Rejects any deferred/excluded metric or tombstone type.
 * - Rejects any workout route whose `consentGranted` is not `true` (Criterion 13).
 */
internal fun validateHealthUploadBatch(
    batch: HealthConnectVaultSyncBatch,
    consentedRoutes: List<ConsentedWorkoutRouteUpload> = emptyList(),
) {
    for (sample in batch.rawVitalSamples) {
        require(!isDeferredExcludedHealthType(sample.metric)) {
            "Deferred health vital type rejected before upload: ${sample.metric}"
        }
    }
    for (sample in batch.rawBodySamples) {
        require(!isDeferredExcludedHealthType(sample.metric)) {
            "Deferred health body type rejected before upload: ${sample.metric}"
        }
    }
    for (sample in batch.rawActivitySamples) {
        require(!isDeferredExcludedHealthType(sample.metricType)) {
            "Deferred health activity type rejected before upload: ${sample.metricType}"
        }
    }
    for (tombstone in batch.tombstones) {
        require(!isDeferredExcludedHealthType(tombstone.recordTypeKey)) {
            "Deferred health tombstone type rejected before upload: ${tombstone.recordTypeKey}"
        }
    }
    for (route in consentedRoutes) {
        require(route.consentGranted) {
            "Exercise route upload requires explicit foreground consent (consentGranted == true)"
        }
    }
}

/** Retain valid siblings on a malformed provider page. The caller must account
 * for rejected items separately from the Vault receipt. */
internal fun HealthConnectVaultSyncBatch.validRecords(
    rejected: (Int) -> Unit,
): HealthConnectVaultSyncBatch {
    val zone = ZoneOffset.UTC
    var invalidChildren = 0
    val valid = copy(
        rawSleepSessions = rawSleepSessions.map { row ->
            val stages = row.stages.filter {
                val start = parseInstantOrNull(it.startTimeIso)
                val end = parseInstantOrNull(it.endTimeIso)
                start != null && end != null && end.toEpochMilli() > start.toEpochMilli()
            }
            invalidChildren += row.stages.size - stages.size
            if (stages.size == row.stages.size) row else row.copy(stages = stages)
        }.filter { it.originRecordId.isNotBlank() && it.toCanonicalWire() != null },
        rawHrvSamples = rawHrvSamples.filter { it.originRecordId.isNotBlank() && it.toCanonicalWire(zone) != null },
        rawRhrSamples = rawRhrSamples.filter { it.originRecordId.isNotBlank() && it.toCanonicalWire(zone) != null },
        rawVitalSamples = rawVitalSamples.filter { it.originRecordId.isNotBlank() && it.toCanonicalWire(zone) != null },
        rawBodySamples = rawBodySamples.filter { it.originRecordId.isNotBlank() && it.toCanonicalWire(zone) != null },
        rawActivitySamples = rawActivitySamples.filter { it.originRecordId.isNotBlank() && it.toCanonicalWire() != null },
        rawWorkouts = rawWorkouts.filter {
            it.originRecordId.isNotBlank() && (it.deleted ||
                (parseInstantOrNull(it.startTimeIso) != null && parseInstantOrNull(it.endTimeIso) != null))
        },
        rawHrSamples = rawHrSamples.map { row ->
            val samples = row.samples.filter { (row.deleted || it.bpm > 0) && parseInstantOrNull(it.recordedAtIso) != null }
            invalidChildren += row.samples.size - samples.size
            if (samples.size == row.samples.size) row else row.copy(samples = samples)
        }.filter { it.originRecordId.isNotBlank() && (it.deleted || it.samples.isNotEmpty()) },
        tombstones = tombstones.filter {
            it.originRecordId.isNotBlank() && parseInstantOrNull(it.deletedAtIso) != null &&
                (it.recordTypeKey in setOf("sleep_session", "sleep", "hrv_rmssd", "hrv", "resting_heart_rate",
                    "rhr", "heart_rate", "exercise_session") ||
                    normalizeVitalMetricForVault(it.recordTypeKey) != null ||
                    normalizeBodyMetricForVault(it.recordTypeKey) != null ||
                    normalizeActivityMetricForVault(it.recordTypeKey) != null)
        },
    )
    val count = invalidChildren + totalRecordCount + tombstones.size - valid.totalRecordCount - valid.tombstones.size
    if (count != 0) rejected(count)
    return valid
}

/**
 * Serializes a validated [HealthConnectVaultSyncBatch] into canonical Vault ingest JSON
 * aligned 1:1 with `CanonicalHealthIngestRequest` (`a660cbd`).
 * Pure helper exposed for deterministic unit tests (never logs health values).
 */
internal fun encodeCanonicalHealthIngestPayload(
    batch: HealthConnectVaultSyncBatch,
    batchId: String = UUID.randomUUID().toString(),
    consentedRoutes: List<ConsentedWorkoutRouteUpload> = emptyList(),
    defaultZoneId: ZoneId = ZoneId.systemDefault(),
): String {
    validateHealthUploadBatch(batch, consentedRoutes)

    batch.validRecords { throw InvalidHealthRecords(it) }
    val sleepList = batch.rawSleepSessions.map { requireNotNull(it.toCanonicalWire()) }.toMutableList()
    val hrvList = batch.rawHrvSamples.map { requireNotNull(it.toCanonicalWire(defaultZoneId)) }.toMutableList()
    val rhrList = batch.rawRhrSamples.map { requireNotNull(it.toCanonicalWire(defaultZoneId)) }.toMutableList()
    val hrList = batch.rawHrSamples.flatMap { it.toCanonicalWireList() }.toMutableList()
    val vitalList = batch.rawVitalSamples.map { requireNotNull(it.toCanonicalWire(defaultZoneId)) }.toMutableList()
    val bodyList = batch.rawBodySamples.map { requireNotNull(it.toCanonicalWire(defaultZoneId)) }.toMutableList()
    val activityList = batch.rawActivitySamples.map { requireNotNull(it.toCanonicalWire()) }.toMutableList()

    // Translate Health Connect DeletionChange tombstones into `is_deleted: true` canonical items
    // so Vault immediately records durable `health_sample_tombstones`.
    for (tomb in batch.tombstones) {
        val origin = tomb.originRecordId.trim()
        val deletedInstant = requireNotNull(parseInstantOrNull(tomb.deletedAtIso))
        val deletedDate = deletedInstant.atZone(defaultZoneId).toLocalDate().toString()
        val deletedMs = deletedInstant.toEpochMilli()
        when (tomb.recordTypeKey.trim().lowercase(Locale.ROOT)) {
            "sleep_session", "sleep" -> sleepList.add(
                CanonicalSleepIngestWire(
                    originRecordId = origin,
                    startMs = 0L,
                    endMs = 0L,
                    asleepDurationMs = 0L,
                    isDeleted = true,
                ),
            )
            "hrv_rmssd", "hrv" -> hrvList.add(
                CanonicalHrvIngestWire(
                    originRecordId = origin,
                    method = "rmssd",
                    recordedDate = deletedDate,
                    recordedAtMs = deletedMs,
                    valueMs = 0.0,
                    isDeleted = true,
                ),
            )
            "resting_heart_rate", "rhr" -> rhrList.add(
                CanonicalRhrIngestWire(
                    originRecordId = origin,
                    recordedDate = deletedDate,
                    recordedAtMs = deletedMs,
                    bpm = 0.0,
                    isDeleted = true,
                ),
            )
            "heart_rate" -> hrList.add(
                CanonicalHeartRateIngestWire(
                    originRecordId = origin,
                    sampleTime = "",
                    bpm = 0.0,
                    isDeleted = true,
                ),
            )
            "respiratory_rate", "oxygen_saturation", "skin_temperature", "body_temperature", "vo2_max" -> {
                val (metric, unit) = requireNotNull(normalizeVitalMetricForVault(tomb.recordTypeKey))
                vitalList.add(
                    CanonicalVitalIngestWire(
                        originRecordId = origin,
                        metricType = metric,
                        valueKind = if (metric == "skin_temperature") "nightly_value" else "point",
                        value = 0.0,
                        unit = unit,
                        recordedDate = deletedDate,
                        recordedAtMs = deletedMs,
                        isDeleted = true,
                    ),
                )
            }
            "weight", "body_mass", "body_fat", "body_fat_percentage", "lean_body_mass", "blood_pressure" -> {
                val (metric, unit) = requireNotNull(normalizeBodyMetricForVault(tomb.recordTypeKey))
                bodyList.add(
                    CanonicalBodyIngestWire(
                        originRecordId = origin,
                        metricType = metric,
                        valueKind = if (metric == "blood_pressure") "point" else "point",
                        value = 0.0,
                        unit = unit,
                        recordedDate = deletedDate,
                        recordedAtMs = deletedMs,
                        isDeleted = true,
                    ),
                )
            }
            "steps", "active_calories", "active_energy_burned", "total_calories", "total_calories_burned",
            "distance", "elevation_gained", "floors_climbed", "flights_climbed", "activity_intensity",
            "speed", "power", "cycling_cadence",
            -> {
                val (metric, unit) = requireNotNull(normalizeActivityMetricForVault(tomb.recordTypeKey))
                activityList.add(
                    CanonicalActivityIngestWire(
                        originRecordId = origin,
                        metricType = metric,
                        startTime = "",
                        endTime = "",
                        unit = unit,
                        isDeleted = true,
                    ),
                )
            }
            "exercise_session" -> Unit // Sent through the workout push endpoint.
            else -> throw InvalidHealthRecords(1)
        }
    }

    val wire = CanonicalHealthIngestWire(
        batchId = batchId,
        schemaVersion = batch.schemaVersion,
        ecosystem = batch.ecosystem,
        capturedAtIso = batch.capturedAtIso,
        historyLimited = batch.historyLimited,
        sleepSessions = sleepList,
        hrvSamples = hrvList,
        rhrSamples = rhrList,
        heartRateSamples = hrList,
        vitalSamples = vitalList,
        bodySamples = bodyList,
        activitySamples = activityList,
        workouts = batch.rawWorkouts,
        tombstones = batch.tombstones,
        workoutRoutes = consentedRoutes.filter { it.consentGranted },
    )
    return vaultHealthUploadJson.encodeToString(wire)
}

/**
 * Strictly read-only, device-authenticated, mandatory v2 E2EE client for:
 * - Phase A upload: `POST /api/v1/sync/canonical/health`
 * - Phase B reads: `GET /api/v1/sync/canonical/health/{sleep,hrv,rhr}`
 *
 * Security & privacy invariants (Issue #68 criteria 12, 13, 14, 18):
 * - Read-only Health Connect contract: never writes, updates, or deletes Health Connect data.
 * - Mandatory v2 E2EE envelope (`PulseBridgeE2eeV2Codec`), HTTPS enforced in Release,
 *   zero redirects, fail-closed on plaintext or non-E2EE responses.
 * - Rejects deferred excluded types and unconsented workout routes before serialization.
 * - Logs ONLY `batch.safeCountSummary()` and HTTP status / accepted counts — ZERO health values.
 */
internal class VaultHealthUploadClient(
    base: HttpUrl,
    private val deviceToken: () -> String,
    private val deviceId: String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    constructor(
        base: HttpUrl,
        deviceToken: () -> String,
        localKeypair: E2eeKeypair,
        vaultPublicKeyHex: String,
        deviceId: String,
        client: OkHttpClient = OkHttpClient(),
        allowDebugLoopbackHttp: Boolean = false,
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        base = base,
        deviceToken = deviceToken,
        deviceId = deviceId,
        e2eeCodec = PulseBridgeE2eeV2Codec(
            localKeypair = localKeypair,
            peerPublicKeyHex = vaultPublicKeyHex,
            deviceId = deviceId,
        ),
        client = client,
        allowDebugLoopbackHttp = allowDebugLoopbackHttp,
        zoneIdProvider = zoneIdProvider,
    )

    constructor(
        base: HttpUrl,
        deviceToken: () -> String,
        keyStore: PhoneE2eeKeyStore,
        vaultPublicKeyHex: String,
        deviceId: String,
        client: OkHttpClient = OkHttpClient(),
        allowDebugLoopbackHttp: Boolean = false,
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        base = base,
        deviceToken = deviceToken,
        deviceId = deviceId,
        e2eeCodec = PulseBridgeE2eeV2Codec(
            keyStore = keyStore,
            peerPublicKeyHex = vaultPublicKeyHex,
            deviceId = deviceId,
        ),
        client = client,
        allowDebugLoopbackHttp = allowDebugLoopbackHttp,
        zoneIdProvider = zoneIdProvider,
    )

    init {
        validateVaultBaseUrl(
            base = base,
            allowDebugLoopbackHttp = allowDebugLoopbackHttp,
            label = "Vault health upload endpoint",
        )
        require(deviceId.isNotBlank()) { "Device ID must not be blank" }
    }

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val syncBase = base

    private val sleepDetailEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/canonical/health/sleep")
        .build()

    private val hrvDetailEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/canonical/health/hrv")
        .build()

    private val rhrDetailEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/canonical/health/rhr")
        .build()

    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

    suspend fun uploadHealthBatch(
        batch: HealthConnectVaultSyncBatch,
        consentedRoutes: List<ConsentedWorkoutRouteUpload> = emptyList(),
        batchId: String = UUID.randomUUID().toString(),
    ): Result<VaultHealthUploadAck> = withContext(Dispatchers.IO) {
        runCatching {
            validateHealthUploadBatch(batch, consentedRoutes)
            var workouts = VaultHealthUploadAck()
            batch.workoutPush(batchId)?.let { payload ->
                batch.validRecords { throw InvalidHealthRecords(it) }
                val ack = postEncrypted(VAULT_WORKOUT_PUSH_PATH, payload)
                val push = vaultHealthUploadJson.parseToJsonElement(ack).jsonObject
                require(push.getValue("batch_id").jsonPrimitive.content == batchId)
                val accepted = push.getValue("accepted_workouts").jsonPrimitive.int
                val deleted = push.getValue("processed_deletions").jsonPrimitive.int
                val live = batch.rawWorkouts.count { !it.deleted }
                require(accepted in 0..live && deleted == batch.rawWorkouts.size - live +
                    batch.tombstones.count { it.recordTypeKey == "exercise_session" })
                // Push reports a combined remainder for mirrors, stale revisions and deletion fences.
                workouts = VaultHealthUploadAck(acceptedWorkouts = accepted + deleted, ignoredWorkouts = live - accepted)
            }
            val health = batch.copy(
                rawWorkouts = emptyList(),
                tombstones = batch.tombstones.filterNot { it.recordTypeKey == "exercise_session" },
            )
            if (health.totalRecordCount == 0 && health.tombstones.isEmpty() && consentedRoutes.isEmpty()) {
                return@runCatching workouts
            }
            val payload = encodeCanonicalHealthIngestPayload(health, batchId, consentedRoutes, zoneIdProvider())
            val ack = postEncrypted(VAULT_CANONICAL_HEALTH_PATH, payload)
            val fields = vaultHealthUploadJson.parseToJsonElement(ack).jsonObject
            require("vault_revision" in fields && "read_only_health" in fields)
            vaultHealthUploadJson.decodeFromString<VaultHealthUploadAck>(ack).copy(
                acceptedWorkouts = workouts.acceptedWorkouts, ignoredWorkouts = workouts.ignoredWorkouts,
            ).also { it.verifiedFor(batch) }
        }
    }

    private fun postEncrypted(path: String, payload: String): String {
        val sealed = e2eeCodec.seal("POST", path, payload.encodeToByteArray())
        return executeEncrypted(
            Request.Builder().url(endpoint(path)).post(sealed.toRequestBody(e2eeMediaType)), path,
        )
    }

    private fun endpoint(path: String) = syncBase.newBuilder().addPathSegments(path.removePrefix("/")).build()

    internal fun replicaPage(position: ReplicaPosition): String {
        val path = "/api/v1/sync/canonical/v1/${position.operation}"
        val url = endpoint(path).newBuilder()
        url.addQueryParameter("encoding", "zlib")
        position.cursor?.let { url.addQueryParameter("cursor", it) }
        return executeEncrypted(Request.Builder().url(url.build()).get(), path)
    }

    internal fun openHistoryStream(): okhttp3.WebSocket? {
        if (!syncBase.isHttps || syncBase.port != 443 || syncBase.encodedPath.trimEnd('/') != "/phone" ||
            syncBase.host !in setOf("app.hearthfit.app", "staging-app.hearthfit.app")) return null
        val request = Request.Builder().url(endpoint("/history-progress"))
            .header("Authorization", authorization()).build()
        return http.newWebSocket(request, object : okhttp3.WebSocketListener() {
            override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        })
    }

    /**
     * Phase B E2EE read: `GET /api/v1/sync/canonical/health/sleep`.
     */
    suspend fun fetchSleepDetail(
        from: LocalDate,
        through: LocalDate,
        sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL,
        cache: ((String) -> Unit)? = null,
    ): Result<CanonicalHealthSleepResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val goalMinutes = sleepGoalMinutes.takeIf { validGoal(it) } ?: DEFAULT_SLEEP_GOAL
            val decrypted = executeCanonicalHealthGet(
                endpoint = sleepDetailEndpoint,
                canonicalPath = VAULT_CANONICAL_HEALTH_SLEEP_PATH,
                from = from,
                through = through,
                sleepGoalHours = goalMinutes / 60.0,
            )
            parseCanonicalHealthSleepResponse(decrypted).also { cache?.invoke(decrypted) }
        }
    }

    /**
     * Phase B E2EE read: `GET /api/v1/sync/canonical/health/hrv`.
     */
    suspend fun fetchHrvDetail(
        from: LocalDate,
        through: LocalDate,
    ): Result<CanonicalHealthHrvResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val decrypted = executeCanonicalHealthGet(
                endpoint = hrvDetailEndpoint,
                canonicalPath = VAULT_CANONICAL_HEALTH_HRV_PATH,
                from = from,
                through = through,
                sleepGoalHours = null,
            )
            parseCanonicalHealthHrvResponse(decrypted)
        }
    }

    /**
     * Phase B E2EE read: `GET /api/v1/sync/canonical/health/rhr`.
     */
    suspend fun fetchRhrDetail(
        from: LocalDate,
        through: LocalDate,
    ): Result<CanonicalHealthRhrResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val decrypted = executeCanonicalHealthGet(
                endpoint = rhrDetailEndpoint,
                canonicalPath = VAULT_CANONICAL_HEALTH_RHR_PATH,
                from = from,
                through = through,
                sleepGoalHours = null,
            )
            parseCanonicalHealthRhrResponse(decrypted)
        }
    }

    private fun executeCanonicalHealthGet(
        endpoint: HttpUrl,
        canonicalPath: String,
        from: LocalDate,
        through: LocalDate,
        sleepGoalHours: Double?,
    ): String {
        require(!from.isAfter(through)) { "from ($from) must not be after through ($through)" }
        val spanDays = ChronoUnit.DAYS.between(from, through) + 1L
        require(spanDays in 1L..MAX_CANONICAL_HEALTH_SPAN_DAYS) {
            "Canonical health span must be 1..$MAX_CANONICAL_HEALTH_SPAN_DAYS days (got $spanDays)"
        }
        val tzOffsetMinutes = (through.atStartOfDay(zoneIdProvider()).offset.totalSeconds / 60)
            .coerceIn(-840, 840)

        val urlBuilder = endpoint.newBuilder()
            .addQueryParameter("from", from.toString())
            .addQueryParameter("through", through.toString())
            .addQueryParameter("tz_offset_minutes", tzOffsetMinutes.toString())
        if (sleepGoalHours != null) {
            urlBuilder.addQueryParameter("sleep_goal_hours", formatSleepGoalHours(sleepGoalHours))
        }

        return executeEncrypted(Request.Builder().url(urlBuilder.build()).get(), canonicalPath)
    }

    private fun authorization(): String {
        val token = deviceToken().also { require(it.isNotBlank()) }
        return "Bearer $token"
    }

    private fun executeEncrypted(builder: Request.Builder, canonicalPath: String): String {
        val request = builder
            .header("Authorization", authorization())
            .header("X-Device-Id", deviceId)
            .header("x-pulsebridge-e2ee", "1")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()

        http.newCall(request).execute().use { response ->
            val statusCode = response.code
            if (!response.isSuccessful) {
                logSafe("fetch_http_error path=$canonicalPath status=$statusCode")
                if (statusCode == 401 || statusCode == 403) {
                    throw VaultSyncRevokedException(statusCode, "Health sync authorization failed")
                }
                if (statusCode == 503 && request.url.encodedPath.startsWith("/phone/")) throw VaultOfflineException()
                throw VaultHttpException(statusCode)
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true)) {
                throw VaultProtocolException()
            }
            val rawBody = response.body?.bytes()
                ?: throw IOException("Missing canonical health response body")
            val body = e2eeCodec.open(request.method, canonicalPath, rawBody)
            return if (canonicalPath.startsWith("/api/v1/sync/canonical/v1/")) {
                decodeCanonicalResponse(body)
            } else body.decodeToString()
        }
    }

    private fun logSafe(message: String) {
        runCatching { Log.i(VAULT_HEALTH_UPLOAD_LOG_TAG, message) }
    }

    companion object {
        /**
         * Creates a fail-closed [VaultHealthUploadClient] from persisted [VaultSyncCredentialsStore],
         * or returns `null` when the device is unpaired or credentials are invalid.
         */
        fun fromCredentialsStore(
            credentialsStore: VaultSyncCredentialsStore,
            keyStore: PhoneE2eeKeyStore,
            client: OkHttpClient = OkHttpClient(),
        ): VaultHealthUploadClient? {
            val creds = credentialsStore.loadOrNull() ?: return null
            val url = creds.baseUrl.trim().toHttpUrlOrNull() ?: return null
            val debugPrivateHex = if (BuildConfig.DEBUG) creds.debugPrivateKeyHex else null
            return runCatching {
                if (!debugPrivateHex.isNullOrBlank()) {
                    VaultHealthUploadClient(
                        base = url,
                        deviceToken = { credentialsStore.loadOrNull()?.takeIf { it.queueIdentity == creds.queueIdentity }?.relayBearer
                            ?: throw IOException("Vault sync is no longer active") },
                        localKeypair = E2eeKeypair.fromSecretHex(debugPrivateHex),
                        vaultPublicKeyHex = creds.vaultPublicKeyHex,
                        deviceId = creds.deviceId,
                        client = client,
                        allowDebugLoopbackHttp = creds.allowDebugLoopbackHttp,
                    )
                } else {
                    VaultHealthUploadClient(
                        base = url,
                        deviceToken = { credentialsStore.loadOrNull()?.takeIf { it.queueIdentity == creds.queueIdentity }?.relayBearer
                            ?: throw IOException("Vault sync is no longer active") },
                        keyStore = keyStore,
                        vaultPublicKeyHex = creds.vaultPublicKeyHex,
                        deviceId = creds.deviceId,
                        client = client,
                        allowDebugLoopbackHttp = creds.allowDebugLoopbackHttp,
                    )
                }
            }.getOrNull()
        }
    }
}

private fun RawSleepSessionDto.toCanonicalWire(): CanonicalSleepIngestWire? {
    if (deleted) {
        return CanonicalSleepIngestWire(
            originRecordId = originRecordId,
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            startMs = parseInstantOrNull(startTimeIso)?.toEpochMilli() ?: 0L,
            endMs = parseInstantOrNull(endTimeIso)?.toEpochMilli() ?: 0L,
            startZoneOffsetSec = parseZoneOffsetSeconds(startZoneOffset),
            endZoneOffsetSec = parseZoneOffsetSeconds(endZoneOffset),
            asleepDurationMs = 0L,
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = true,
        )
    }
    val startInstant = parseInstantOrNull(startTimeIso) ?: return null
    val endInstant = parseInstantOrNull(endTimeIso) ?: return null
    if (!endInstant.isAfter(startInstant)) return null
    val startMs = startInstant.toEpochMilli()
    val endMs = endInstant.toEpochMilli()
    val asleepMs = asleepMinutes?.takeIf { it > 0 }?.toLong()?.times(60_000L) ?: (endMs - startMs)
    val canonicalStages = stages.map { st ->
        val s = parseInstantOrNull(st.startTimeIso)?.toEpochMilli() ?: return null
        val e = parseInstantOrNull(st.endTimeIso)?.toEpochMilli() ?: return null
        if (e <= s) return null
        val normalized = normalizeSleepStageForVault(st.stage)
        CanonicalSleepStageWire(
            startMs = s,
            endMs = e,
            stage = normalized ?: "unspecified",
            unknown = true.takeIf { normalized == null },
        )
    }
    return CanonicalSleepIngestWire(
        originRecordId = originRecordId,
        deviceId = deviceId.takeIf(String::isNotBlank),
        deviceKind = deviceKind.takeIf(String::isNotBlank),
        originatingApp = originatingApp.takeIf(String::isNotBlank),
        startMs = startMs,
        endMs = endMs,
        startZoneOffsetSec = parseZoneOffsetSeconds(startZoneOffset),
        endZoneOffsetSec = parseZoneOffsetSeconds(endZoneOffset),
        asleepDurationMs = asleepMs,
        // Health Connect gives a session window, not measured in-bed time.
        inBedDurationMs = null,
        stages = canonicalStages,
        sourceRevision = sourceRevision.takeIf { it > 0L },
        isDeleted = false,
    )
}

private fun RawHrvSampleDto.toCanonicalWire(defaultZoneId: ZoneId): CanonicalHrvIngestWire? {
    val recorded = parseInstantOrNull(recordedAtIso)
    if (deleted) {
        val instant = recorded ?: Instant.EPOCH
        return CanonicalHrvIngestWire(
            originRecordId = originRecordId,
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            method = method.trim().lowercase(Locale.ROOT).ifBlank { "rmssd" },
            recordedDate = localDateForInstant(instant, zoneOffset, defaultZoneId).toString(),
            recordedAtMs = instant.toEpochMilli(),
            valueMs = 0.0,
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = true,
        )
    }
    val instant = recorded ?: return null
    val ms = value?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val date = localDateForInstant(instant, zoneOffset, defaultZoneId)
    return CanonicalHrvIngestWire(
        originRecordId = originRecordId,
        deviceId = deviceId.takeIf(String::isNotBlank),
        deviceKind = deviceKind.takeIf(String::isNotBlank),
        originatingApp = originatingApp.takeIf(String::isNotBlank),
        method = method.trim().lowercase(Locale.ROOT).ifBlank { "rmssd" },
        recordedDate = date.toString(),
        recordedAtMs = instant.toEpochMilli(),
        valueMs = ms,
        sourceRevision = sourceRevision.takeIf { it > 0L },
        isDeleted = false,
    )
}

private fun RawRhrSampleDto.toCanonicalWire(defaultZoneId: ZoneId): CanonicalRhrIngestWire? {
    val recorded = parseInstantOrNull(recordedAtIso)
    if (deleted) {
        val instant = recorded ?: Instant.EPOCH
        return CanonicalRhrIngestWire(
            originRecordId = originRecordId,
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            recordedDate = localDateForInstant(instant, zoneOffset, defaultZoneId).toString(),
            recordedAtMs = instant.toEpochMilli(),
            bpm = 0.0,
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = true,
        )
    }
    val instant = recorded ?: return null
    val bpmValue = value?.takeIf { it > 0L }?.toDouble() ?: return null
    val date = localDateForInstant(instant, zoneOffset, defaultZoneId)
    return CanonicalRhrIngestWire(
        originRecordId = originRecordId,
        deviceId = deviceId.takeIf(String::isNotBlank),
        deviceKind = deviceKind.takeIf(String::isNotBlank),
        originatingApp = originatingApp.takeIf(String::isNotBlank),
        recordedDate = date.toString(),
        recordedAtMs = instant.toEpochMilli(),
        bpm = bpmValue,
        sourceRevision = sourceRevision.takeIf { it > 0L },
        isDeleted = false,
    )
}

private fun RawHrSampleDto.toCanonicalWireList(): List<CanonicalHeartRateIngestWire> {
    val offsetSec = parseZoneOffsetSeconds(startZoneOffset)
    if (deleted && samples.isEmpty()) {
        return listOf(
            CanonicalHeartRateIngestWire(
                originRecordId = originRecordId,
                deviceId = deviceId.takeIf(String::isNotBlank),
                deviceKind = deviceKind.takeIf(String::isNotBlank),
                originatingApp = originatingApp.takeIf(String::isNotBlank),
                sampleTime = "",
                bpm = 0.0,
                zoneOffsetSec = offsetSec,
                sourceRevision = sourceRevision.takeIf { it > 0L },
                isDeleted = true,
            ),
        )
    }
    return samples.map { pt ->
        CanonicalHeartRateIngestWire(
            originRecordId = originRecordId,
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            sampleTime = pt.recordedAtIso.trim(),
            bpm = pt.bpm.toDouble(),
            zoneOffsetSec = offsetSec,
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = deleted,
        )
    }
}

private fun RawVitalSampleDto.toCanonicalWire(defaultZoneId: ZoneId): CanonicalVitalIngestWire? {
    val (canonicalMetric, defaultUnit) = normalizeVitalMetricForVault(metric) ?: return null
    val canonicalKind = normalizeVitalValueKindForVault(canonicalMetric, valueKind)
    val startInstant = parseInstantOrNull(startTimeIso)
    val endInstant = parseInstantOrNull(endTimeIso)
    val metaObj = measurementLocation?.trim()?.takeIf(String::isNotEmpty)?.let { loc ->
        buildJsonObject { put("measurement_location", JsonPrimitive(loc)) }
    }
    if (deleted) {
        val instant = startInstant ?: Instant.EPOCH
        return CanonicalVitalIngestWire(
            originRecordId = originRecordId,
            metricType = canonicalMetric,
            valueKind = canonicalKind,
            value = 0.0,
            unit = normalizeUnitForVault(unit, defaultUnit),
            recordedDate = localDateForInstant(instant, startZoneOffset, defaultZoneId).toString(),
            recordedAtMs = instant.toEpochMilli(),
            zoneOffsetSec = parseZoneOffsetSeconds(startZoneOffset),
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            recordingMethod = recordingMethod.takeIf(String::isNotBlank),
            metadata = metaObj,
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = true,
        )
    }
    val instant = startInstant ?: return null
    val numeric = value?.takeIf { it.isFinite() } ?: return null
    val startMs = instant.toEpochMilli()
    val endMs = endInstant?.toEpochMilli()?.takeIf { it >= startMs }
    return CanonicalVitalIngestWire(
        originRecordId = originRecordId,
        metricType = canonicalMetric,
        valueKind = canonicalKind,
        value = numeric,
        unit = normalizeUnitForVault(unit, defaultUnit),
        recordedDate = localDateForInstant(instant, startZoneOffset, defaultZoneId).toString(),
        recordedAtMs = startMs,
        endAtMs = endMs,
        zoneOffsetSec = parseZoneOffsetSeconds(startZoneOffset),
        deviceId = deviceId.takeIf(String::isNotBlank),
        deviceKind = deviceKind.takeIf(String::isNotBlank),
        originatingApp = originatingApp.takeIf(String::isNotBlank),
        recordingMethod = recordingMethod.takeIf(String::isNotBlank),
        metadata = metaObj,
        sourceRevision = sourceRevision.takeIf { it > 0L },
        isDeleted = false,
    )
}

private fun RawBodySampleDto.toCanonicalWire(defaultZoneId: ZoneId): CanonicalBodyIngestWire? {
    val (canonicalMetric, defaultUnit) = normalizeBodyMetricForVault(metric) ?: return null
    val canonicalKind = when (canonicalMetric) {
        "blood_pressure_systolic" -> "systolic"
        "blood_pressure_diastolic" -> "diastolic"
        else -> "point"
    }
    val recorded = parseInstantOrNull(recordedAtIso)
    val metaObj = pairGroupId?.trim()?.takeIf(String::isNotEmpty)?.let { gid ->
        buildJsonObject { put("pair_group_id", JsonPrimitive(gid)) }
    }
    if (deleted) {
        val instant = recorded ?: Instant.EPOCH
        return CanonicalBodyIngestWire(
            originRecordId = originRecordId,
            metricType = canonicalMetric,
            valueKind = canonicalKind,
            value = 0.0,
            unit = normalizeUnitForVault(unit, defaultUnit),
            recordedDate = localDateForInstant(instant, zoneOffset, defaultZoneId).toString(),
            recordedAtMs = instant.toEpochMilli(),
            zoneOffsetSec = parseZoneOffsetSeconds(zoneOffset),
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            recordingMethod = recordingMethod.takeIf(String::isNotBlank),
            metadata = metaObj,
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = true,
        )
    }
    val instant = recorded ?: return null
    val numeric = value?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    return CanonicalBodyIngestWire(
        originRecordId = originRecordId,
        metricType = canonicalMetric,
        valueKind = canonicalKind,
        value = numeric,
        unit = normalizeUnitForVault(unit, defaultUnit),
        recordedDate = localDateForInstant(instant, zoneOffset, defaultZoneId).toString(),
        recordedAtMs = instant.toEpochMilli(),
        zoneOffsetSec = parseZoneOffsetSeconds(zoneOffset),
        deviceId = deviceId.takeIf(String::isNotBlank),
        deviceKind = deviceKind.takeIf(String::isNotBlank),
        originatingApp = originatingApp.takeIf(String::isNotBlank),
        recordingMethod = recordingMethod.takeIf(String::isNotBlank),
        metadata = metaObj,
        sourceRevision = sourceRevision.takeIf { it > 0L },
        isDeleted = false,
    )
}

private fun RawActivitySampleDto.toCanonicalWire(): CanonicalActivityIngestWire? {
    val (canonicalMetric, defaultUnit) = normalizeActivityMetricForVault(metricType) ?: return null
    if (deleted) {
        return CanonicalActivityIngestWire(
            originRecordId = originRecordId,
            metricType = canonicalMetric,
            startTime = startTimeIso.trim(),
            endTime = endTimeIso.trim(),
            startZoneOffsetSec = parseZoneOffsetSeconds(startZoneOffset),
            endZoneOffsetSec = parseZoneOffsetSeconds(endZoneOffset),
            unit = normalizeUnitForVault(unit, defaultUnit),
            deviceId = deviceId.takeIf(String::isNotBlank),
            deviceKind = deviceKind.takeIf(String::isNotBlank),
            originatingApp = originatingApp.takeIf(String::isNotBlank),
            recordingMethod = recordingMethod.takeIf(String::isNotBlank),
            sourceRevision = sourceRevision.takeIf { it > 0L },
            isDeleted = true,
        )
    }
    val startInstant = parseInstantOrNull(startTimeIso) ?: return null
    val endInstant = parseInstantOrNull(endTimeIso) ?: return null
    if (endInstant.isBefore(startInstant)) return null
    val numeric = value?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
    val isIntegerMetric = canonicalMetric == "steps"
    return CanonicalActivityIngestWire(
        originRecordId = originRecordId,
        metricType = canonicalMetric,
        startTime = startTimeIso.trim(),
        endTime = endTimeIso.trim(),
        startZoneOffsetSec = parseZoneOffsetSeconds(startZoneOffset),
        endZoneOffsetSec = parseZoneOffsetSeconds(endZoneOffset),
        intValue = if (isIntegerMetric) numeric.roundToLong() else null,
        realValue = if (isIntegerMetric) null else numeric,
        unit = normalizeUnitForVault(unit, defaultUnit),
        deviceId = deviceId.takeIf(String::isNotBlank),
        deviceKind = deviceKind.takeIf(String::isNotBlank),
        originatingApp = originatingApp.takeIf(String::isNotBlank),
        recordingMethod = recordingMethod.takeIf(String::isNotBlank),
        sourceRevision = sourceRevision.takeIf { it > 0L },
        isDeleted = false,
    )
}

private fun normalizeVitalMetricForVault(raw: String): Pair<String, String>? =
    when (raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')) {
        "respiratory_rate" -> "respiratory_rate" to "breaths/min"
        "oxygen_saturation" -> "oxygen_saturation" to "percent"
        "skin_temperature" -> "skin_temperature" to "degC"
        "body_temperature" -> "body_temperature" to "degC"
        "vo2_max" -> "vo2_max" to "ml/kg/min"
        "blood_pressure" -> "blood_pressure" to "mmHg"
        "blood_pressure_systolic" -> "blood_pressure_systolic" to "mmHg"
        "blood_pressure_diastolic" -> "blood_pressure_diastolic" to "mmHg"
        "heart_rate_recovery_one_minute" -> "heart_rate_recovery_one_minute" to "bpm"
        "workout_effort_score" -> "workout_effort_score" to "score"
        "estimated_workout_effort_score" -> "estimated_workout_effort_score" to "score"
        else -> null
    }

private fun normalizeVitalValueKindForVault(metric: String, rawKind: String?): String {
    val norm = rawKind?.trim()?.lowercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_')
    return when (metric) {
        "skin_temperature" -> when (norm) {
            "delta" -> "delta"
            else -> "nightly_value" // Maps Health Connect "baseline" -> Vault "nightly_value".
        }
        "blood_pressure_systolic" -> "systolic"
        "blood_pressure_diastolic" -> "diastolic"
        else -> if (norm.isNullOrEmpty() || norm == "absolute") "point" else norm
    }
}

private fun normalizeBodyMetricForVault(raw: String): Pair<String, String>? =
    when (raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')) {
        "weight", "body_mass" -> "body_mass" to "kg"
        "body_fat", "body_fat_percentage" -> "body_fat_percentage" to "percent"
        "lean_body_mass" -> "lean_body_mass" to "kg"
        "blood_pressure" -> "blood_pressure" to "mmHg"
        "blood_pressure_systolic" -> "blood_pressure_systolic" to "mmHg"
        "blood_pressure_diastolic" -> "blood_pressure_diastolic" to "mmHg"
        else -> null
    }

private fun normalizeActivityMetricForVault(raw: String): Pair<String, String>? =
    when (raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')) {
        "steps" -> "steps" to "count"
        "active_calories", "active_energy_burned", "active_calories_kcal" -> "active_energy_burned" to "kcal"
        "basal_energy_burned" -> "basal_energy_burned" to "kcal"
        "total_calories", "total_calories_burned", "total_calories_kcal" -> "total_calories_burned" to "kcal"
        "distance" -> "distance" to "m"
        "distance_walk_run_m", "distance_meters" -> "distance_walk_run_m" to "m"
        "distance_cycling_m" -> "distance_cycling_m" to "m"
        "distance_swimming_m" -> "distance_swimming_m" to "m"
        "floors_climbed", "flights_climbed" -> "flights_climbed" to "floors"
        "elevation_gained" -> "elevation_gained" to "m"
        "activity_intensity", "apple_exercise_time" -> "activity_intensity" to "min"
        "speed" -> "speed" to "m/s"
        "running_speed" -> "running_speed" to "m/s"
        "cycling_speed" -> "cycling_speed" to "m/s"
        "power" -> "power" to "W"
        "running_power" -> "running_power" to "W"
        "cycling_power" -> "cycling_power" to "W"
        "cycling_cadence" -> "cycling_cadence" to "rpm"
        else -> null
    }

private fun normalizeUnitForVault(rawUnit: String, defaultUnit: String): String =
    when (rawUnit.trim()) {
        "%" -> "percent"
        "°C", "C", "degC" -> "degC"
        "" -> defaultUnit
        else -> rawUnit.trim()
    }

private fun parseInstantOrNull(iso: String): Instant? =
    runCatching { Instant.parse(iso.trim()) }.getOrNull()

private fun parseZoneOffsetSeconds(zoneOffsetStr: String?): Int? =
    zoneOffsetStr?.trim()?.takeIf(String::isNotEmpty)?.let { raw ->
        runCatching { ZoneOffset.of(raw).totalSeconds }.getOrNull()
    }

private fun localDateForInstant(instant: Instant, zoneOffsetStr: String?, defaultZoneId: ZoneId): LocalDate {
    val zone: ZoneId = zoneOffsetStr?.trim()?.takeIf(String::isNotEmpty)?.let { raw ->
        runCatching { ZoneOffset.of(raw) }.getOrNull()
    } ?: defaultZoneId
    return instant.atZone(zone).toLocalDate()
}

internal fun normalizeSleepStageForVault(raw: String): String? = when (raw.trim().lowercase(Locale.ROOT)) {
    "awake", "awake_in_bed", "out_of_bed" -> "awake"
    "rem" -> "rem"
    "deep" -> "deep"
    "light", "core" -> "core"
    "sleeping", "unspecified" -> "unspecified"
    else -> null
}

private fun formatSleepGoalHours(hours: Double): String {
    val formatted = String.format(Locale.US, "%.2f", hours)
    return when {
        formatted.endsWith("00") -> String.format(Locale.US, "%.1f", hours)
        formatted.endsWith("0") -> formatted.dropLast(1)
        else -> formatted
    }
}

// Invoked only after sender authentication. Plain JSON is valid even when
// compression was requested. Never accept a prefix of a malformed stream.
internal fun decodeCanonicalResponse(body: ByteArray): String {
    if (body.firstOrNull()?.toInt() != 0x78) return body.decodeToString(throwOnInvalidSequence = true)
    val inflater = java.util.zip.Inflater()
    try {
        inflater.setInput(body)
        val out = java.io.ByteArrayOutputStream()
        val block = ByteArray(32768)
        while (!inflater.finished()) {
            val count = inflater.inflate(block)
            if (count == 0 && !inflater.finished()) throw VaultProtocolException()
            out.write(block, 0, count)
        }
        if (inflater.remaining != 0) throw VaultProtocolException()
        return out.toByteArray().decodeToString(throwOnInvalidSequence = true)
    } catch (_: java.util.zip.DataFormatException) {
        throw VaultProtocolException()
    } finally {
        inflater.end()
    }
}
