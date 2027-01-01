package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.LocalHealthConnectStoreData
import app.hearthfit.android.platform.RawSleepSessionDto
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

private fun deviceClass(kind: String) = when (kind) {
    "watch" -> "Android watch"
    "fitness_band" -> "Fitness Band"
    else -> "Health Connect"
}

private fun String.millis() = Instant.parse(this).toEpochMilli()

// Reuse the app's existing overlap selection. The presentation never feeds readiness or upload.
internal fun LocalHealthConnectStoreData.localSleepDays(
    now: Instant, goal: Int, zone: ZoneId = ZoneId.systemDefault(),
): List<CanonicalSleepDayDetail> {
    val records = sleep.values.filterNot { it.deleted }.mapNotNull { raw ->
        val start = raw.startTimeIso.millis() / SLEEP_MINUTE
        val end = raw.endTimeIso.millis() / SLEEP_MINUTE
        val minutes = minOf(raw.asleepMinutes ?: (end - start).toInt(), (end - start).toInt())
        if (raw.endTimeIso.millis() > now.toEpochMilli() || minutes <= 0) return@mapNotNull null
        SleepRecord(raw.originRecordId, deviceClass(raw.deviceKind), start, end, minutes,
            raw.stages.size, raw.deviceKind == "watch" || raw.stages.isNotEmpty())
    }
    fun SleepRecord.wake() = Instant.parse(sleep.getValue(id).endTimeIso).atZone(zone)
    val samples = localSleepSamples()
    val devices = mutableMapOf<LocalDate, String>()
    return sleepEntries(records).groupBy { it.primary.wake().toLocalDate() }.toSortedMap().map { (date, entries) ->
        val main = entries.filter {
            it.primary.asleepMinutes >= 180 &&
                it.primary.wake().toLocalTime() in LocalTime.of(3, 0)..LocalTime.of(13, 0)
        }.maxByOrNull { it.primary.asleepMinutes }
        val winner = main?.let { sleep.getValue(it.primary.id) }

        fun detail(entry: SleepEntry): CanonicalSleepSessionDetail {
            val primary = entry.primary
            val raw = sleep.getValue(primary.id)
            val session = raw.session(date, primary.asleepMinutes)
            val gap = winner?.takeIf { it.deviceId == raw.deviceId }?.let {
                maxOf(it.startTimeIso.millis() - session.endMs, session.startMs - it.endTimeIso.millis())
            }?.takeIf { it in 0..120 * SLEEP_MINUTE }
            val others = entry.records.filter { it != primary }.map {
                val reason = when {
                    primary.stages > 0 && it.stages == 0 -> "Recorded sleep stages"
                    primary.asleepMinutes > it.asleepMinutes -> "More recorded time asleep"
                    else -> "Recording priority tie-break"
                }
                SleepRecording(reason, it.source, it.asleepMinutes * SLEEP_MINUTE)
            }
            val estimated = session.stages.none { it.stage != "unknown" && it.stage != "awake" }
            val report = session.describeSleep(goal, primary.source, estimated)
            val prior = devices.filterKeys { it >= date.minusDays(30) }.values
            return session.copy(report = report.copy(
                otherRecordings = others, splitGapMs = gap,
                differentSourceMajority = prior.count { it != raw.deviceId } * 2 > prior.size,
                vitals = if (entry == main) samples.inWindow(session, raw.deviceId) else null,
            ))
        }
        val day = CanonicalSleepDayDetail(date.toString(), main?.let(::detail), entries.filter { it != main }.map(::detail))
        if (winner != null) devices[date] = winner.deviceId
        day
    }
}

private fun RawSleepSessionDto.session(date: LocalDate, minutes: Int) = CanonicalSleepSessionDetail(
    date.toString(), startTimeIso.millis(), endTimeIso.millis(), minutes * SLEEP_MINUTE,
    stages = stages.map {
        CanonicalSleepStageSegment(it.startTimeIso.millis(), it.endTimeIso.millis(),
            normalizeSleepStageForVault(it.stage) ?: "unknown")
    },
    startZoneOffsetSec = startZoneOffset?.let { ZoneOffset.of(it).totalSeconds } ?: 0,
    endZoneOffsetSec = endZoneOffset?.let { ZoneOffset.of(it).totalSeconds } ?: 0,
    startOffsetSupplied = startZoneOffset != null, endOffsetSupplied = endZoneOffset != null,
)

private data class Point(
    val time: Long, val device: String, val source: String, val metric: String, val value: Double,
    val paired: Boolean = false,
)

private fun LocalHealthConnectStoreData.localSleepSamples() = buildList {
    for (r in hr.values) if (!r.deleted) for (p in r.samples) {
        add(Point(p.recordedAtIso.millis(), r.deviceId, deviceClass(r.deviceKind), "heart_rate", p.bpm.toDouble()))
    }
    for (r in hrv.values) if (!r.deleted && r.method in setOf("rmssd", "sdnn")) {
        add(Point(r.recordedAtIso.millis(), r.deviceId, deviceClass(r.deviceKind), r.method, r.value ?: continue))
    }
    for (r in vitals.values) {
        if (r.deleted || r.metric !in setOf("oxygen_saturation", "respiratory_rate", "skin_temperature")) continue
        if (r.metric == "skin_temperature" && r.valueKind != "delta") continue
        val baseline = vitals[r.originRecordId.substringBefore(":delta:") + ":baseline"]
        val paired = baseline != null && !baseline.deleted && baseline.deviceId == r.deviceId &&
            baseline.valueKind == "baseline" && baseline.value != null && baseline.metric == r.metric
        add(Point(r.startTimeIso.millis(), r.deviceId, deviceClass(r.deviceKind), r.metric, r.value ?: continue, paired))
    }
}.sortedBy { it.time }

private fun List<Point>.inWindow(s: CanonicalSleepSessionDetail, device: String): SleepVitals {
    val from = binarySearch { if (it.time < s.startMs) -1 else 1 }.inv()
    val through = binarySearch { if (it.time < s.endMs) -1 else 1 }.inv()
    val readings = subList(from, through).groupBy { it.metric }.mapValues { (metric, points) ->
        val devices = points.groupBy { it.device }
        val selected = devices[device] ?: devices.toSortedMap().values.maxBy { it.size }
        val values = selected.map { it.value }.sorted()
        val value = if (metric == "sdnn" || metric == "rmssd")
            (values[values.lastIndex / 2] + values[values.size / 2]) / 2 else values.average()
        val kind = when {
            metric != "skin_temperature" -> metric
            selected.all { it.paired } -> "skin_change_from_baseline"
            else -> "recorded_skin_change"
        }
        val reading = SleepVital(selected.first().source, selected.first().device != device, value, kind)
        if (metric != "heart_rate") return@mapValues reading
        val width = 5 * SLEEP_MINUTE
        var previous: Long? = null
        val series = selected.groupBy { s.startMs + (it.time - s.startMs) / width * width }.map { (time, bin) ->
            val gap = previous?.let { bin.first().time - it > 15 * SLEEP_MINUTE } ?: false
            previous = bin.last().time
            SleepHeartPoint(time, bin.map { it.value }.average(), gap)
        }
        reading.copy(minimum = values.first(), maximum = values.last(), series = series)
    }
    return SleepVitals(readings, emptyMap())
}
