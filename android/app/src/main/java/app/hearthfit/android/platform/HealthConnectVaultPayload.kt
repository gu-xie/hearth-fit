package app.hearthfit.android.platform

import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HrvKey
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.Night
import app.hearthfit.android.ui.health.SleepRecord
import app.hearthfit.android.ui.health.VaultTrendDay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Canonical read-only Vault ingest DTOs matching spec §11 units:
 * - HR / RHR: bpm
 * - HRV: ms (`method = "rmssd"` for Health Connect)
 * - Respiratory rate: breaths/min
 * - SpO2: % (0..100)
 * - Temperature / skin temperature delta: °C (with `value_kind = "baseline"` or `"delta"`)
 * - VO2 max: ml/kg/min
 * - Weight / lean body mass: kg
 * - Body fat: %
 * - Blood pressure: mmHg
 * - Energy: kcal
 * - Distance / elevation: m
 * - Speed: m/s
 * - Power: W
 * - Cadence: rpm
 *
 * Missing measurements ALWAYS stay `null` — never coerced to `0`.
 */
@Serializable
data class RawSleepStageDto(
    @SerialName("start_time") val startTimeIso: String,
    @SerialName("end_time") val endTimeIso: String,
    val stage: String,
)

@Serializable
data class RawSleepSessionDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    @SerialName("start_time") val startTimeIso: String,
    @SerialName("end_time") val endTimeIso: String,
    @SerialName("start_zone_offset") val startZoneOffset: String? = null,
    @SerialName("end_zone_offset") val endZoneOffset: String? = null,
    @SerialName("asleep_minutes") val asleepMinutes: Int? = null,
    val stages: List<RawSleepStageDto> = emptyList(),
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawHrvSampleDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    val method: String = "rmssd",
    @SerialName("recorded_at") val recordedAtIso: String,
    @SerialName("zone_offset") val zoneOffset: String? = null,
    val value: Double? = null,
    val unit: String = "ms",
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawRhrSampleDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    @SerialName("recorded_at") val recordedAtIso: String,
    @SerialName("zone_offset") val zoneOffset: String? = null,
    val value: Long? = null,
    val unit: String = "bpm",
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawVitalSampleDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    val metric: String,
    @SerialName("start_time") val startTimeIso: String,
    @SerialName("end_time") val endTimeIso: String,
    @SerialName("start_zone_offset") val startZoneOffset: String? = null,
    @SerialName("end_zone_offset") val endZoneOffset: String? = null,
    val value: Double? = null,
    val unit: String,
    @SerialName("value_kind") val valueKind: String? = null,
    @SerialName("measurement_location") val measurementLocation: String? = null,
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawBodySampleDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    val metric: String,
    @SerialName("recorded_at") val recordedAtIso: String,
    @SerialName("zone_offset") val zoneOffset: String? = null,
    val value: Double? = null,
    val unit: String,
    @SerialName("pair_group_id") val pairGroupId: String? = null,
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawActivitySampleDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    @SerialName("metric_type") val metricType: String,
    @SerialName("start_time") val startTimeIso: String,
    @SerialName("end_time") val endTimeIso: String,
    @SerialName("start_zone_offset") val startZoneOffset: String? = null,
    @SerialName("end_zone_offset") val endZoneOffset: String? = null,
    val value: Double? = null,
    val unit: String,
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawHrPointDto(
    @SerialName("recorded_at") val recordedAtIso: String,
    val bpm: Long,
)

@Serializable
data class RawHrSampleDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    @SerialName("start_time") val startTimeIso: String,
    @SerialName("end_time") val endTimeIso: String,
    @SerialName("start_zone_offset") val startZoneOffset: String? = null,
    @SerialName("end_zone_offset") val endZoneOffset: String? = null,
    val samples: List<RawHrPointDto> = emptyList(),
    val unit: String = "bpm",
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawWorkoutDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_kind") val deviceKind: String,
    @SerialName("originating_app") val originatingApp: String,
    val title: String,
    @SerialName("exercise_type") val exerciseType: Int,
    @SerialName("start_time") val startTimeIso: String,
    @SerialName("end_time") val endTimeIso: String,
    @SerialName("start_zone_offset") val startZoneOffset: String? = null,
    @SerialName("end_zone_offset") val endZoneOffset: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Double,
    @SerialName("distance_meters") val distanceMeters: Double? = null,
    @SerialName("active_energy_kcal") val activeEnergyKcal: Double? = null,
    @SerialName("total_energy_kcal") val totalEnergyKcal: Double? = null,
    @SerialName("calories_kind") val caloriesKind: String? = null,
    @SerialName("calories_label") val caloriesLabel: String? = null,
    @SerialName("avg_hr_bpm") val avgHrBpm: Double? = null,
    @SerialName("max_hr_bpm") val maxHrBpm: Double? = null,
    @SerialName("elevation_gain_meters") val elevationGainMeters: Double? = null,
    @SerialName("has_splits") val hasSplits: Boolean = false,
    @SerialName("has_pause_intervals") val hasPauseIntervals: Boolean = false,
    @SerialName("source_revision") val sourceRevision: Long = 0L,
    @SerialName("recording_method") val recordingMethod: String = "unknown",
    val deleted: Boolean = false,
)

@Serializable
data class RawDeletionTombstoneDto(
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("origin_record_id") val originRecordId: String,
    @SerialName("record_type") val recordTypeKey: String,
    @SerialName("deleted_at") val deletedAtIso: String,
)

@Serializable
data class HealthConnectVaultSyncBatch(
    @SerialName("schema_version") val schemaVersion: Int = 2,
    val ecosystem: String = HEALTH_CONNECT_ECOSYSTEM,
    @SerialName("captured_at") val capturedAtIso: String,
    @SerialName("history_limited") val historyLimited: Boolean = false,
    @SerialName("raw_sleep_sessions") val rawSleepSessions: List<RawSleepSessionDto> = emptyList(),
    @SerialName("raw_hrv_samples") val rawHrvSamples: List<RawHrvSampleDto> = emptyList(),
    @SerialName("raw_rhr_samples") val rawRhrSamples: List<RawRhrSampleDto> = emptyList(),
    @SerialName("raw_vital_samples") val rawVitalSamples: List<RawVitalSampleDto> = emptyList(),
    @SerialName("raw_body_samples") val rawBodySamples: List<RawBodySampleDto> = emptyList(),
    @SerialName("raw_activity_samples") val rawActivitySamples: List<RawActivitySampleDto> = emptyList(),
    @SerialName("raw_hr_samples") val rawHrSamples: List<RawHrSampleDto> = emptyList(),
    @SerialName("raw_workouts") val rawWorkouts: List<RawWorkoutDto> = emptyList(),
    val tombstones: List<RawDeletionTombstoneDto> = emptyList(),
) {
    val totalRecordCount: Int
        get() = rawSleepSessions.size +
            rawHrvSamples.size +
            rawRhrSamples.size +
            rawVitalSamples.size +
            rawBodySamples.size +
            rawActivitySamples.size +
            rawHrSamples.size +
            rawWorkouts.size

    /**
     * Privacy-safe log summary: type names and counts ONLY — zero health values!
     */
    fun safeCountSummary(): String =
        "hc_batch(sleep=${rawSleepSessions.size}, hrv=${rawHrvSamples.size}, rhr=${rawRhrSamples.size}, " +
            "vitals=${rawVitalSamples.size}, body=${rawBodySamples.size}, activity=${rawActivitySamples.size}, " +
            "hr=${rawHrSamples.size}, workouts=${rawWorkouts.size}, tombstones=${tombstones.size})"
}

const val HEALTH_CONNECT_ECOSYSTEM: String = "health_connect"

/**
 * Phase B local snapshot bridge output: converts real Health Connect Sleep, HRV (RMSSD),
 * RHR, and Steps readings into [HealthDay] and dated [VaultTrendDay] entries without altering
 * any §11 readiness formula or fabricating scores/baselines.
 */
internal data class LocalHealthConnectSnapshot(
    val referenceDate: LocalDate,
    val todayDay: HealthDay?,
    val trendDays: Map<LocalDate, VaultTrendDay>,
)

/**
 * Converts real Health Connect readings into a [LocalHealthConnectSnapshot] for Phase B
 * detail screens (Sleep, HRV RMSSD, RHR) alongside Vault canonical data.
 *
 * Invariants:
 * - Health Connect HRV is strictly tagged [HrvMethod.RMSSD] (never mixed with SDNN).
 * - Missing values stay `null` (never coerced to `0`).
 * - Never fabricates readiness scores or baseline components.
 */
internal fun buildLocalHealthConnectSnapshot(
    sleepSessions: List<HealthConnectSleepSample>,
    hrvRmssdSamples: List<HealthConnectHrvRmssdSample>,
    rhrSamples: List<HealthConnectRhrSample>,
    stepsByDate: Map<LocalDate, Int> = emptyMap(),
    referenceDate: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): LocalHealthConnectSnapshot {
    val sleepByDate = sleepSessions.groupBy { sample ->
        sample.endTime.atZone(zoneId).toLocalDate()
    }
    val hrvByDate = hrvRmssdSamples.groupBy { sample ->
        sample.time.atZone(zoneId).toLocalDate()
    }
    val rhrByDate = rhrSamples.groupBy { sample ->
        sample.time.atZone(zoneId).toLocalDate()
    }

    val allDates = (sleepByDate.keys + hrvByDate.keys + rhrByDate.keys + stepsByDate.keys)
        .filter { !it.isAfter(referenceDate) }
        .toSortedSet()

    if (allDates.isEmpty()) {
        return LocalHealthConnectSnapshot(
            referenceDate = referenceDate,
            todayDay = null,
            trendDays = emptyMap(),
        )
    }

    fun hrvMapForDate(date: LocalDate): Map<HrvKey, Int> {
        val samples = hrvByDate[date].orEmpty()
        if (samples.isEmpty()) return emptyMap()
        return samples
            .groupBy { sample -> HrvKey(deviceId = sample.source.ifBlank { "health_connect" }, method = HrvMethod.RMSSD) }
            .mapValues { (_, list) ->
                val latest = list.maxBy { it.time }
                latest.rmssdMillis.roundToInt()
            }
            .filterValues { it > 0 }
    }

    fun rhrForDate(date: LocalDate): Int? {
        val latest = rhrByDate[date].orEmpty().maxByOrNull { it.time } ?: return null
        return latest.beatsPerMinute.toInt().takeIf { it > 0 }
    }

    fun sleepRecordsForDate(date: LocalDate): List<SleepRecord> {
        val dayStart = date.atStartOfDay(zoneId).toInstant()
        return sleepByDate[date].orEmpty().mapNotNull { sample ->
            val startMin = ChronoUnit.MINUTES.between(dayStart, sample.startTime)
            val endMin = ChronoUnit.MINUTES.between(dayStart, sample.endTime)
            val span = (endMin - startMin).toInt()
            val asleep = sample.asleepMinutes.coerceAtMost(span)
            if (asleep <= 0 || span <= 0) return@mapNotNull null
            SleepRecord(
                id = sample.id,
                source = sample.source.ifBlank { "Health Connect" },
                startMinute = startMin,
                endMinute = endMin,
                asleepMinutes = asleep,
                stages = sample.stageCount,
                watch = sample.stageCount > 0,
            )
        }
    }

    val trendDays = LinkedHashMap<LocalDate, VaultTrendDay>()
    for (date in allDates) {
        val sleepRecords = sleepRecordsForDate(date)
        val mainSleepMin = sleepRecords.maxOfOrNull { it.asleepMinutes }
        val hrvMap = hrvMapForDate(date)
        val rhr = rhrForDate(date)
        val steps = stepsByDate[date]?.takeIf { it > 0 }
        if (mainSleepMin != null || hrvMap.isNotEmpty() || rhr != null || steps != null) {
            trendDays[date] = VaultTrendDay(
                readiness = null, // Never fabricated locally; Vault computes canonical readiness.
                sleepMinutes = mainSleepMin,
                strain = null,
                hrv = hrvMap,
                restingBpm = rhr,
                steps = steps,
            )
        }
    }

    val priorDates = allDates.filter { it.isBefore(referenceDate) }
    val history: List<Night> = if (priorDates.isEmpty()) {
        emptyList()
    } else {
        val earliestPrior = maxOf(priorDates.first(), referenceDate.minusDays(89))
        val dayCount = ChronoUnit.DAYS.between(earliestPrior, referenceDate).toInt().coerceIn(1, 90)
        List(dayCount) { offset ->
            val date = earliestPrior.plusDays(offset.toLong())
            val day = trendDays[date]
            Night(
                sleepMinutes = day?.sleepMinutes,
                hrvMs = day?.hrv.orEmpty(),
                restingBpm = day?.restingBpm,
            )
        }
    }

    val todaySleep = sleepRecordsForDate(referenceDate)
    val todayHrv = hrvMapForDate(referenceDate)
    val todayRhr = rhrForDate(referenceDate)
    val todaySteps = stepsByDate[referenceDate]?.takeIf { it > 0 }
    val primaryKey = todayHrv.keys.firstOrNull()
        ?: history.asReversed().firstNotNullOfOrNull { it.hrvMs.keys.firstOrNull() }

    val todayDay = if (
        todaySleep.isNotEmpty() ||
        todayHrv.isNotEmpty() ||
        todayRhr != null ||
        todaySteps != null ||
        history.isNotEmpty()
    ) {
        HealthDay(
            sleep = todaySleep,
            hrvMs = todayHrv,
            restingBpm = todayRhr,
            readinessKey = primaryKey,
            steps = todaySteps,
            history = history,
        )
    } else {
        null
    }

    return LocalHealthConnectSnapshot(
        referenceDate = referenceDate,
        todayDay = todayDay,
        trendDays = trendDays,
    )
}
