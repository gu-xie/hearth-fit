package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.LocalHealthConnectSnapshot
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class TodaySleepTest {
    @Serializable private data class Row(
        val source: String, val start_ms: Long, val end_ms: Long, val asleep_ms: Long,
        val detailed: Boolean, val main: Boolean,
    )
    @Serializable private data class Vector(
        val name: String, val zone: String, val now_ms: Long, val sessions: List<Row>,
        val expected: Int?, val wake: Int?, val bedtime: Int?,
    )

    @Test fun sharedLastNightContract() {
        val fixture = File("../../vault/contracts/today-last-night.json").readText()
        for (v in Json.decodeFromString<List<Vector>>(fixture)) {
            val zone = ZoneId.of(v.zone)
            val now = Instant.ofEpochMilli(v.now_ms)
            val today = now.atZone(zone).toLocalDate()
            val days = v.sessions.map { row ->
                val date = Instant.ofEpochMilli(row.end_ms).atZone(zone).toLocalDate().toString()
                val stages = if (row.detailed) listOf(CanonicalSleepStageSegment(row.start_ms, row.end_ms, "deep"))
                    else emptyList()
                val session = CanonicalSleepSessionDetail(date, row.start_ms, row.end_ms, row.asleep_ms,
                    sources = listOf(row.source), stages = stages)
                if (row.main) CanonicalSleepDayDetail(date, session)
                else CanonicalSleepDayDetail(date, naps = listOf(session))
            }
            val book = sleepNights(days, today, v.now_ms, 480, readiness = mapOf(today to 82))
            val ui = HealthV5UiState(scoreDate = today, sleepNights = book, wakeTimeLabel = "stale",
                bedtimeTimeLabel = "stale", core = HealthViewState(goalMinutes = 480)).forToday(now, zone)
            assertEquals(v.expected?.let { v.sessions[it].source }, ui.overnight?.night?.report?.source, v.name)
            assertEquals(v.wake, ui.wakeMinuteOfDay, v.name)
            assertEquals(v.expected?.let { 82 }, ui.readinessScore, v.name)
            assertEquals(v.bedtime?.let { java.time.LocalTime.ofSecondOfDay(it * 60L)
                .format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)).lowercase() },
                ui.resolvedBedtimeLabel, v.name)
            if (v.expected == null) assertEquals("No sleep recorded last night", ui.bedtimeSurfaceSubtitle, v.name)
        }
    }

    @Test fun lateLocalSnapshotCannotRepopulateTodayAfterMidnight() {
        val date = LocalDate.parse("2027-01-01")
        val prior = LocalHealthConnectSnapshot(date.minusDays(1),
            HealthDay(sleep = listOf(SleepRecord("old", "watch", -60, 420, 440))), emptyMap())
        val ui = HealthV5UiState(scoreDate = date).withLocalHealthConnectSnapshot(prior)
        assertNull(ui.core.day)
    }
}
