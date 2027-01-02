package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.DailySeries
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

internal fun isLocalMainSleep(minutes: Int, wake: LocalTime): Boolean =
    minutes >= 180 && wake in LocalTime.of(3, 0)..LocalTime.of(13, 0)

// Reuse the app's existing overlap selection. The presentation never feeds readiness or upload.
internal fun LocalHealthConnectStoreData.localSleepDays(
    now: Instant, goal: Int, zone: ZoneId = ZoneId.systemDefault(),
    signals: ((Long, Long, (LocalHealthConnectStoreData) -> Unit) -> Unit)? = null,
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
    val devices = mutableMapOf<LocalDate, String>()
    return sleepEntries(records).groupBy { it.primary.wake().toLocalDate() }.toSortedMap().map { (date, entries) ->
        val main = entries.filter {
            isLocalMainSleep(it.primary.asleepMinutes, it.primary.wake().toLocalTime())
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
                vitals = if (entry == main) {
                    val stats = NightSignals(session)
                    if (signals == null) stats.add(this@localSleepDays)
                    else signals(session.startMs, session.endMs, stats::add)
                    stats.vitals(raw.deviceId)
                } else null,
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

/** Keep five-minute heart-rate bins and summary statistics, never a history-wide point list. */
private class NightSignals(private val session: CanonicalSleepSessionDetail) {
    private class Bin {
        var count = 0
        var sum = 0.0
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        fun add(time: Long, value: Double) {
            count++
            sum += value
            first = minOf(first, time)
            last = maxOf(last, time)
        }
    }

    private class Summary(val source: String, val device: String) {
        var count = 0
        var sum = 0.0
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        var paired = true
        var median: DailySeries? = null
        val bins = sortedMapOf<Long, Bin>()
    }

    private val measurements = mutableMapOf<String, MutableMap<String, Summary>>()

    private fun sample(time: Long, device: String, kind: String, metric: String, value: Double, paired: Boolean = false) {
        if (time !in session.startMs until session.endMs) return
        val byDevice = measurements.getOrPut(metric) { sortedMapOf() }
        val stats = byDevice.getOrPut(device) { Summary(deviceClass(kind), device) }
        stats.count++
        stats.sum += value
        stats.paired = stats.paired && paired
        when (metric) {
            "heart_rate" -> {
                stats.min = minOf(stats.min, value)
                stats.max = maxOf(stats.max, value)
                val width = 5 * SLEEP_MINUTE
                val bin = session.startMs + (time - session.startMs) / width * width
                stats.bins.getOrPut(bin, ::Bin).add(time, value)
            }
            "rmssd", "sdnn" -> {
                val series = stats.median ?: DailySeries().also { stats.median = it }
                series.add(value, false)
            }
        }
    }

    fun add(data: LocalHealthConnectStoreData) {
        for (r in data.hr.values) if (!r.deleted) for (p in r.samples) {
            sample(p.recordedAtIso.millis(), r.deviceId, r.deviceKind, "heart_rate", p.bpm.toDouble())
        }
        for (r in data.hrv.values) if (!r.deleted && (r.method == "rmssd" || r.method == "sdnn")) {
            sample(r.recordedAtIso.millis(), r.deviceId, r.deviceKind, r.method, r.value ?: continue)
        }
        for (r in data.vitals.values) {
            if (r.deleted || r.metric !in setOf("oxygen_saturation", "respiratory_rate", "skin_temperature")) continue
            if (r.metric == "skin_temperature" && r.valueKind != "delta") continue
            val baseline = data.vitals[r.originRecordId.substringBefore(":delta:") + ":baseline"]
            val paired = baseline != null && !baseline.deleted && baseline.deviceId == r.deviceId &&
                baseline.valueKind == "baseline" && baseline.value != null && baseline.metric == r.metric
            sample(r.startTimeIso.millis(), r.deviceId, r.deviceKind, r.metric, r.value ?: continue, paired)
        }
    }

    fun vitals(device: String) = SleepVitals(measurements.mapValues { (metric, devices) ->
        val selected = devices[device] ?: devices.values.maxBy { it.count }
        val value = selected.median?.median() ?: selected.sum / selected.count
        val kind = when {
            metric != "skin_temperature" -> metric
            selected.paired -> "skin_change_from_baseline"
            else -> "recorded_skin_change"
        }
        val reading = SleepVital(selected.source, selected.device != device, value, kind)
        if (metric != "heart_rate") return@mapValues reading
        var previous: Long? = null
        val series = selected.bins.map { (time, bin) ->
            val gap = previous?.let { bin.first - it > 15 * SLEEP_MINUTE } ?: false
            previous = bin.last
            SleepHeartPoint(time, bin.sum / bin.count, gap)
        }
        reading.copy(minimum = selected.min, maximum = selected.max, series = series)
    }, emptyMap())
}
