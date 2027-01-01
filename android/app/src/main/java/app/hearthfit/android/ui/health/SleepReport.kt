package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.LocalHealthConnectStore
import app.hearthfit.android.platform.RawSleepSessionDto
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class SleepSchedule(
    val count: Int,
    @SerialName("onset_variation_minutes") val onsetVariationMinutes: Double? = null,
    @SerialName("wake_variation_minutes") val wakeVariationMinutes: Double? = null,
)

@Serializable
internal data class SleepComparison(
    val count: Int,
    val mean: Double? = null,
    val p25: Double? = null,
    val p75: Double? = null,
)

@Serializable
internal data class SleepRecording(
    @SerialName("selection_reason") val selectionReason: String,
    val source: String,
    @SerialName("asleep_ms") val asleepMs: Long,
)

@Serializable
internal data class SleepHeartPoint(
    @SerialName("start_ms") val startMs: Long,
    val mean: Double,
    @SerialName("break_before") val breakBefore: Boolean,
)

@Serializable
internal data class SleepVital(
    val source: String,
    val fallback: Boolean,
    val value: Double,
    val kind: String,
    val minimum: Double? = null,
    val maximum: Double? = null,
    val series: List<SleepHeartPoint>? = null,
)

@Serializable
internal data class SleepVitals(
    val readings: Map<String, SleepVital>,
    val missing: Map<String, String>,
)

@Serializable
internal data class SleepReport(
    val source: String,
    @SerialName("other_recordings") val otherRecordings: List<SleepRecording>,
    @SerialName("window_ms") val windowMs: Long,
    @SerialName("zone_changed") val zoneChanged: Boolean,
    val estimated: Boolean,
    val detailed: Boolean,
    val partial: Boolean,
    val timeline: List<CanonicalSleepStageSegment>,
    @SerialName("totals_ms") val totalsMs: Map<String, Long>,
    @SerialName("asleep_percent") val asleepPercent: Map<String, Double>,
    val awakenings: List<CanonicalSleepStageSegment>? = null,
    @SerialName("continuity_percent") val continuityPercent: Double? = null,
    @SerialName("efficiency_percent") val efficiencyPercent: Double? = null,
    @SerialName("efficiency_reason") val efficiencyReason: String? = null,
    @SerialName("goal_percent") val goalPercent: Int? = null,
    val headline: String? = null,
    @SerialName("split_gap_ms") val splitGapMs: Long? = null,
    val comparisons: Map<String, SleepComparison>,
    @SerialName("different_source_majority") val differentSourceMajority: Boolean,
    val vitals: SleepVitals? = null,
)

@Serializable
internal data class CachedSleep(val vault: String, val syncedAtMs: Long, val data: String) {
    fun response(pairedVault: String): CanonicalHealthSleepResponse? =
        if (pairedVault.isBlank() || pairedVault != vault) null else parseCanonicalHealthSleepResponse(data)
}

internal suspend fun VaultHealthUploadClient.refreshSleep(
    through: LocalDate,
    goalMinutes: Int,
    vault: String,
    store: LocalHealthConnectStore,
): Result<CanonicalHealthSleepResponse> =
    fetchSleepDetail(through.minusDays(89), through, goalMinutes) { data ->
        store.cacheSleep(CachedSleep(vault, System.currentTimeMillis(), data))
    }

internal fun CanonicalSleepSessionDetail.offsets(zone: ZoneId): Pair<Int, Int> {
    fun resolve(supplied: Boolean?, offset: Int, time: Long): Int =
        if (supplied ?: (offset != 0)) offset else zone.rules.getOffset(Instant.ofEpochMilli(time)).totalSeconds
    return resolve(startOffsetSupplied, startZoneOffsetSec, startMs) to
        resolve(endOffsetSupplied, endZoneOffsetSec, endMs)
}

internal val CanonicalSleepStageSegment.label: String
    get() = when (stage) {
        "core", "light" -> "Core / Light"
        "rem" -> "REM"
        "deep" -> "Deep"
        "awake" -> "Awake"
        "unspecified" -> "Asleep (unspecified)"
        else -> "No data"
    }

// Local fallback for one selected session. Never changes canonical duration or readiness.
internal data class OfflineSleep(
    val timeline: List<CanonicalSleepStageSegment>,
    val headline: String,
    val totalsMs: Map<String, Long>,
    val asleepPercent: Map<String, Double>,
)

internal fun offlineSleep(
    start: Long, end: Long, asleep: Long, goalMinutes: Int,
    stages: List<CanonicalSleepStageSegment>, estimated: Boolean, offset: Int,
): OfflineSleep {
    val valid = stages.filter { it.startMs < end && it.endMs > start && it.endMs > it.startMs }
    val edges = sortedSetOf(start, end)
    valid.forEach { edges.add(maxOf(start, it.startMs)); edges.add(minOf(end, it.endMs)) }
    val ranked = valid.filter { it.stage != "unknown" }
        .sortedWith(compareBy({ it.stage == "unspecified" }, { it.startMs }))
    val timeline = mutableListOf<CanonicalSleepStageSegment>()
    val totals = mutableMapOf<String, Long>()
    edges.zipWithNext { a, b ->
        val kind = ranked.firstOrNull { it.startMs <= a && it.endMs >= b }?.stage ?: "unknown"
        totals[kind] = (totals[kind] ?: 0L) + b - a
        val from = if (timeline.lastOrNull()?.stage == kind) timeline.removeAt(timeline.lastIndex).startMs else a
        timeline.add(CanonicalSleepStageSegment(from, b, kind))
    }
    val sleeping = totals.filterKeys { it != "unknown" && it != "awake" }
    val total = sleeping.values.sum()
    val headline = sleepHeadline(asleep, goalMinutes, estimated, offset, timeline, sleeping.keys)
    return OfflineSleep(timeline, headline, totals, sleeping.mapValues { 100.0 * it.value / total })
}

internal fun sleepHeadline(
    asleep: Long, goalMinutes: Int, estimated: Boolean, offset: Int,
    timeline: List<CanonicalSleepStageSegment>, sleeping: Set<String>,
): String {
    val goal = goalMinutes * 60_000L
    val close = asleep * 10 >= goal * 9
    return when {
        asleep <= 0 -> "No overnight sleep recorded"
        estimated -> {
            val minutes = (asleep + 30_000L) / 60_000L
            "Estimated sleep: ${minutes / 60}h ${minutes % 60}m"
        }
        sleeping.all { it == "unspecified" } -> when {
            asleep >= goal -> "Sleep goal met"
            close -> "Close to your sleep goal"
            else -> "Short sleep"
        }
        else -> {
            val base = if (close) "Solid sleep" else "Short sleep"
            val first = timeline.first { it.stage in sleeping }.endMs
            val last = timeline.last { it.stage in sleeping }.startMs
            val pauses = timeline.filter { it.stage == "awake" && it.startMs >= first && it.endMs <= last }
            val longest = pauses.maxByOrNull { it.endMs - it.startMs }
            base + when {
                longest != null && longest.endMs - longest.startMs >= 1_800_000L -> {
                    val hour = Math.floorMod(longest.startMs / 1000 + offset, 86400L) / 3600
                    when {
                        hour < 4 -> " with a long night pause"
                        hour < 12 -> " with a long morning pause"
                        else -> " with a long pause"
                    }
                }
                pauses.size >= 3 -> " with several awakenings"
                else -> ""
            }
        }
    }
}

internal fun RawSleepSessionDto.offlineSleep(
    goalMinutes: Int, zone: ZoneId = ZoneId.systemDefault(),
): OfflineSleep {
    val start = Instant.parse(startTimeIso).toEpochMilli()
    val end = Instant.parse(endTimeIso)
    val segments = stages.map {
        CanonicalSleepStageSegment(Instant.parse(it.startTimeIso).toEpochMilli(), Instant.parse(it.endTimeIso).toEpochMilli(),
            normalizeSleepStageForVault(it.stage) ?: "unknown")
    }
    val offset = endZoneOffset?.let { java.time.ZoneOffset.of(it) } ?: zone.rules.getOffset(end)
    return offlineSleep(start, end.toEpochMilli(), asleepMinutes?.takeIf { it > 0 }?.times(60_000L) ?: (end.toEpochMilli() - start),
        goalMinutes, segments, segments.none { it.stage != "awake" && it.stage != "unknown" }, offset.totalSeconds)
}
