package app.hearthfit.android.ui.health

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val SLEEP_MINUTE = 60_000L
internal val sleepDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val clockFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

internal fun sleepDuration(ms: Number?): String {
    val minutes = ms?.let { (it.toDouble() / SLEEP_MINUTE).roundToInt() } ?: return "—"
    return when {
        minutes == 0 && ms.toDouble() > 0 -> "<1m"
        minutes < 60 -> "${minutes}m"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }
}

// Only display device classes. Legacy feeds can contain app packages or personal names.
internal fun sleepSource(label: String?): String = when (label) {
    "Apple Watch", "iPhone", "Apple Health", "Health Connect" -> label
    "Fitness Band", "Pixel Watch", "Android wearable", "Android watch" -> "$label (Health Connect)"
    else -> "Source unavailable"
}

internal fun CanonicalSleepSessionDetail.clockAt(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val (start, end) = offsets(zone)
    val instant = Instant.ofEpochMilli(ms)
    // Use the recorded zone to place the transition when its offsets match both ends.
    val recorded = tzName?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: zone
    fun offsetAt(time: Long) = recorded.rules.getOffset(Instant.ofEpochMilli(time)).totalSeconds
    val offset = when {
        ms <= startMs -> start
        ms >= endMs || start == end -> end
        offsetAt(startMs) == start && offsetAt(endMs) == end -> offsetAt(ms)
        else -> end
    }
    return instant.atOffset(ZoneOffset.ofTotalSeconds(offset)).format(clockFormat)
}

internal fun CanonicalSleepSessionDetail.clockMinute(wake: Boolean): Double {
    val (start, end) = offsets(ZoneId.systemDefault())
    val time = if (wake) endMs + end * 1000L else startMs + start * 1000L
    return Math.floorMod(time, 86_400_000L) / 60_000.0
}

internal fun CanonicalSleepSessionDetail.zoneNote(zone: ZoneId = ZoneId.systemDefault()): String? {
    val (start, end) = offsets(zone)
    fun label(offset: Int) = if (offset == 0) "UTC" else "UTC${ZoneOffset.ofTotalSeconds(offset)}"
    val assumed = !(startOffsetSupplied ?: (startZoneOffsetSec != 0)) ||
        !(endOffsetSupplied ?: (endZoneOffsetSec != 0))
    val different = start != end || start != zone.rules.getOffset(Instant.ofEpochMilli(startMs)).totalSeconds ||
        end != zone.rules.getOffset(Instant.ofEpochMilli(endMs)).totalSeconds
    if (!different && !assumed) return null
    return listOfNotNull(if (start == end) label(start) else "${label(start)} → ${label(end)}",
        "Device zone used for missing offset".takeIf { assumed }).joinToString(" · ")
}

internal fun CanonicalSleepSessionDetail.describeSleep(
    goal: Int, source: String, estimated: Boolean = false,
): SleepReport {
    val display = offlineSleep(startMs, endMs, asleepDurationMs, goal, stages.map {
        it.copy(stage = normalizeSleepStageForVault(it.stage) ?: "unknown")
    }, estimated, offsets(ZoneId.systemDefault()).second)
    val sleeping = display.timeline.filter { it.stage in display.asleepPercent }
    val awake = display.totalsMs["awake"] ?: 0
    val detailed = display.asleepPercent.keys.any { it != "unspecified" }
    val known = display.totalsMs.filterKeys { it != "unknown" }.values.sum()
    val window = endMs - startMs
    val pauses = display.timeline.filter {
        it.stage == "awake" && sleeping.isNotEmpty() &&
            it.startMs >= sleeping.first().endMs && it.endMs <= sleeping.last().startMs
    }
    return SleepReport(
        source, emptyList(), window,
        startOffsetSupplied == true && endOffsetSupplied == true && startZoneOffsetSec != endZoneOffsetSec,
        estimated, detailed, abs(known - awake - asleepDurationMs) > SLEEP_MINUTE,
        display.timeline, display.totalsMs, display.asleepPercent,
        awakenings = pauses.takeIf { detailed || awake > 0 },
        continuityPercent = if (window > 0 && known >= window * 0.9)
            100.0 * asleepDurationMs / (asleepDurationMs + awake) else null,
        efficiencyPercent = inBedDurationMs?.takeIf { it >= asleepDurationMs }?.let { 100.0 * asleepDurationMs / it },
        efficiencyReason = when {
            inBedDurationMs == null -> "Time in bed not recorded"
            inBedDurationMs < asleepDurationMs -> "Time in bed inconsistent"
            else -> null
        },
        headline = display.headline, comparisons = emptyMap(), differentSourceMajority = false,
    )
}

internal data class SleepNight(
    val date: LocalDate,
    val asleepMs: Long,
    val session: CanonicalSleepSessionDetail?,
    val report: SleepReport,
    val oldVault: Boolean = false,
) {
    val minutes get() = (asleepMs / 60_000.0).roundToInt()
    val source get() = sleepSource(report.source)
    fun goalPercent(goal: Int) = (100.0 * asleepMs / (goal * SLEEP_MINUTE)).roundToInt().coerceAtMost(100)
    fun metric(key: String): Double? = when (key) {
        "asleep_ms" -> asleepMs.toDouble()
        "awakenings" -> report.awakenings?.size?.toDouble()
        "continuity_percent" -> report.continuityPercent
        "efficiency_percent" -> report.efficiencyPercent
        else -> report.totalsMs[key.removeSuffix("_ms")]?.toDouble()
    }

    fun inspect(ms: Long): String {
        val stage = report.timeline.firstOrNull { ms in it.startMs until it.endMs }
        val bpm = report.vitals?.readings?.get("heart_rate")?.series?.firstOrNull {
            ms in it.startMs until it.startMs + 5 * SLEEP_MINUTE
        }?.mean?.roundToInt()
        return "${session?.clockAt(ms)} · ${stage?.label ?: "No data"} · ${bpm ?: "—"} bpm"
    }
}

internal class SleepNights(
    val nights: Map<LocalDate, SleepNight>,
    val other: Map<LocalDate, List<CanonicalSleepSessionDetail>> = emptyMap(),
    val syncedAt: Long? = null,
    val offline: Boolean = false,
    val readiness: Map<LocalDate, Int> = emptyMap(),
) {
    val dates = nights.keys.sorted()
    val latest = dates.lastOrNull()?.let(nights::get)
    fun prior(date: LocalDate) = (1L..30L).mapNotNull { nights[date.minusDays(it)] }

    fun comparison(night: SleepNight, key: String): SleepComparison {
        // The vault also has the 30 days preceding the oldest fetched page.
        night.report.comparisons[key]?.let { return if (it.count >= 7) it else SleepComparison(it.count) }
        val values = prior(night.date).mapNotNull {
            if (key.endsWith("_ms") && key != "asleep_ms" && !it.report.detailed) null else it.metric(key)
        }.sorted()
        if (values.size < 7) return SleepComparison(values.size)
        fun percentile(p: Double): Double {
            val i = values.lastIndex * p
            val low = values[i.toInt()]
            return low + (values[i.toInt() + 1] - low) * (i - i.toInt())
        }
        return SleepComparison(values.size, values.average(), percentile(.25), percentile(.75))
    }
}

internal fun sleepNights(
    days: List<CanonicalSleepDayDetail>, today: LocalDate, now: Long, goal: Int,
    syncedAt: Long? = null, offline: Boolean = false,
    readiness: Map<LocalDate, Int> = emptyMap(),
): SleepNights {
    val nights = mutableMapOf<LocalDate, SleepNight>()
    val other = mutableMapOf<LocalDate, List<CanonicalSleepSessionDetail>>()
    fun completed(s: CanonicalSleepSessionDetail) = s.endMs <= now && s.startMs < s.endMs && s.asleepDurationMs > 0
    for (day in days) {
        val date = LocalDate.parse(day.date)
        if (date > today) continue
        val naps = day.naps.filter(::completed)
        if (naps.isNotEmpty()) {
            other[date] = (other[date].orEmpty() + naps).distinctBy { it.startMs to it.endMs }
        }
        val main = day.mainSleep?.takeIf(::completed) ?: continue
        val source = main.sources.firstOrNull()
        val legacyAndroid = main.report == null && source in listOf("Health Connect", "Android wearable")
        val s = if (legacyAndroid && main.inBedDurationMs == main.endMs - main.startMs)
            main.copy(inBedDurationMs = null) else main
        val report = s.report ?: s.describeSleep(goal, source.orEmpty(), legacyAndroid && s.stages.isEmpty())
        // Re-evaluate after a goal edit, even if rounding leaves the displayed percent unchanged.
        val headline = sleepHeadline(s.asleepDurationMs, goal, report.estimated,
            s.offsets(ZoneId.systemDefault()).second, report.timeline, report.asleepPercent.keys)
        val candidate = SleepNight(date, s.asleepDurationMs, s, report.copy(headline = headline), s.report == null)
        val previous = nights[date]
        if (previous == null || TodaySleep.priority.compare(candidate, previous) < 0) nights[date] = candidate
    }
    return SleepNights(nights, other, syncedAt, offline, readiness)
}

// Older summaries contain minutes only. Don't manufacture bedtimes, stages or device names.
internal fun HealthV5UiState.summarySleep(): SleepNights {
    val nights = mutableMapOf<LocalDate, SleepNight>()
    fun add(date: LocalDate, minutes: Int?) {
        if (minutes == null || minutes <= 0 || date > scoreDate || core.missingPermission) return
        val ms = minutes * SLEEP_MINUTE
        val summary = CanonicalSleepSessionDetail(date.toString(), 0, 0, ms)
        nights[date] = SleepNight(date, ms, null, summary.describeSleep(core.goalMinutes, ""), oldVault = true)
    }
    trendPoints.forEach { add(it.date, it.day?.sleepMinutes) }
    latestSleepReading()?.let { add(it.date, it.value) }
    return SleepNights(nights)
}

internal fun sleepVariation(times: List<Double>): Double? {
    if (times.size < 7) return null
    fun distance(a: Double, b: Double) = minOf(abs(a - b), 1440 - abs(a - b))
    val median = times.sorted().minBy { x -> times.sumOf { distance(it, x) } }
    val distances = times.map { distance(it, median) }.sorted()
    return (distances[distances.lastIndex / 2] + distances[distances.size / 2]) / 2
}
