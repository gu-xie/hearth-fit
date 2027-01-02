package app.hearthfit.android.ui.health

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Only main sessions compete here. History can still navigate to older nights and naps.
// Contract: vault/contracts/today-last-night.json
internal data class TodaySleep(val night: SleepNight?, val recovery: Int?, val wake: Int?) {
    companion object {
        private val watches = setOf("Apple Watch", "Android watch", "Pixel Watch")
        val priority = compareByDescending<SleepNight> { it.report.detailed }
            .thenByDescending { it.asleepMs }
            .thenByDescending { it.report.source in watches }
            .thenBy { it.session?.startMs }
            .thenBy { it.session?.endMs }
            .thenBy { it.report.source }

        fun select(mains: Collection<SleepNight>, now: Instant, zone: ZoneId): SleepNight? {
            val end = now.toEpochMilli()
            val start = maxOf(now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli(),
                end - 36 * 3_600_000L)
            return mains.filter { night ->
                val s = night.session ?: return@filter false
                s.startMs < s.endMs && s.asleepDurationMs > 0 && s.endMs in start..end
            }.minWithOrNull(priority)
        }
    }
}

private val wakeClock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

// In the direct Health Connect read path the day stores elapsed minutes from local
// midnight. Convert back to instants before looking up clock minutes, including DST.
private fun HealthV5UiState.directNight(zone: ZoneId): SleepNight? {
    if (core.missingPermission) return null
    val main = core.day?.mainSleep ?: return null
    val midnight = scoreDate.atStartOfDay(zone).toInstant()
    val end = midnight.plusSeconds(main.endMinute * 60)
    if (!isLocalMainSleep(main.asleepMinutes, end.atZone(zone).toLocalTime())) return null
    val session = CanonicalSleepSessionDetail(scoreDate.toString(),
        midnight.plusSeconds(main.startMinute * 60).toEpochMilli(), end.toEpochMilli(),
        main.asleepMinutes * SLEEP_MINUTE)
    return SleepNight(scoreDate, session.asleepDurationMs, session, session.describeSleep(core.goalMinutes, "Health Connect"))
}

internal fun HealthV5UiState.forToday(now: Instant, zone: ZoneId): HealthV5UiState {
    val date = now.atZone(zone).toLocalDate()
    val mains = sleepNights?.nights?.values ?: listOfNotNull(directNight(zone))
    val night = TodaySleep.select(mains, now, zone)
    val wake = night?.session?.let { Instant.ofEpochMilli(it.endMs).atZone(zone) }
    val minute = wake?.toLocalTime()?.toSecondOfDay()?.div(60)
    val score = if (night == null) null
    else if (core.day?.canonical == true) core.metrics?.readiness?.takeIf { scoreDate == date }
    else sleepNights?.readiness?.get(date)
        ?: trendPoints.firstOrNull { it.date == date }?.day?.readiness
        ?: core.metrics?.readiness?.takeIf { scoreDate == date }
    return copy(overnight = TodaySleep(night, score, minute), wakeMinuteOfDay = minute,
        wakeTimeLabel = wake?.format(wakeClock), bedtimeTimeLabel = null)
}
