package app.hearthfit.android.ui.health

import app.hearthfit.android.platform.*
import app.hearthfit.android.ui.today.AndroidTodayTimelineAdapter
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class SleepNightReportTest {
    private val today = LocalDate.parse("2026-05-15")
    private val main = parseCanonicalHealthSleepResponse(File("../../vault/contracts/sleep-v2-night.json").readText())
        .days.single().mainSleep!!
    private fun day(i: Int, minutes: Int = 440): CanonicalSleepDayDetail {
        val date = today.minusDays(i.toLong()).toString()
        val session = main.copy(date = date, asleepDurationMs = minutes * SLEEP_MINUTE,
            report = main.report!!.copy(comparisons = emptyMap()))
        return CanonicalSleepDayDetail(date, session)
    }
    private fun book(days: List<CanonicalSleepDayDetail>) = sleepNights(days, today, Long.MAX_VALUE, 480)

    @Test fun sharedNightAndEntryCards() {
        val book = book(listOf(day(0), day(1)))
        val n = book.latest!!
        assertEquals("Solid sleep with a long morning pause", n.report.headline)
        assertEquals("4:00 AM · Awake · — bpm", n.inspect(n.report.awakenings!!.single().startMs))
        assertEquals(92, n.goalPercent(480))
        assertEquals(90.0, n.report.continuityPercent!!, .3)
        assertEquals(80.0, n.report.efficiencyPercent!!, .001)
        assertEquals(440, n.minutes)
        assertEquals(listOf(75, 100, 100), listOf(360, 480, 540).map {
            n.copy(asleepMs = it * SLEEP_MINUTE).goalPercent(480)
        })
        val state = HealthV5UiState(scoreDate = today, sleepNights = book)
        assertEquals(listOf("Awake 50m", "REM 39%", "Core / Light 48%", "Deep 14%"),
            AndroidTodayTimelineAdapter.buildSleepSegments(state, today.minusDays(1)).map { it.label })
        assertTrue(AndroidTodayTimelineAdapter.buildSleepSegments(state, today.minusDays(2)).isEmpty())
        assertEquals("Source unavailable", sleepSource("com.example.synthetic"))
    }

    @Test fun priorWindowCountsQuartilesAndCorrections() {
        for (count in listOf(6, 7, 30)) {
            val days = (1..count).map { day(it, 300 + it) } + day(0, 600) + day(31, 600)
            val history = book(days + day(0, 600))
            val c = history.comparison(history.latest!!, "asleep_ms")
            assertEquals(count, c.count)
            if (count < 7) {
                assertNull(c.mean)
                assertNull(c.p25)
            } else {
                assertEquals((301 + (count - 1) * .50) * SLEEP_MINUTE, c.mean!!, .01)
                assertEquals((301 + (count - 1) * .25) * SLEEP_MINUTE, c.p25!!, .01)
                assertEquals((301 + (count - 1) * .75) * SLEEP_MINUTE, c.p75!!, .01)
            }
        }
        val napOnly = day(0).copy(mainSleep = null, naps = listOf(main))
        assertNull(book(listOf(napOnly)).latest)
        val revised = book(listOf(napOnly, day(1), day(2, 420), day(2, 481), day(4, 0)))
        assertEquals(today.minusDays(1), revised.latest!!.date)
        assertEquals(481, revised.nights.getValue(today.minusDays(2)).minutes)
        assertEquals(1, revised.comparison(revised.latest!!, "asleep_ms").count)
        assertEquals(1, revised.other.size)
        assertNull(sleepNights(listOf(day(0)), today, main.endMs - 1, 480).latest)
    }

    @Test fun noInventedStagesAndLegacyVault() {
        val old = main.copy(report = null, stages = emptyList(), sources = listOf("Health Connect"), inBedDurationMs = null)
        val n = book(listOf(CanonicalSleepDayDetail(old.date, old))).latest!!
        assertTrue(n.oldVault)
        assertTrue(n.report.estimated)
        assertNull(n.report.efficiencyPercent)
        assertNull(n.report.continuityPercent)
        assertNull(n.report.awakenings)
        assertEquals("—", sleepDuration(n.report.totalsMs["deep"]))
        assertEquals("No data", n.report.timeline.single().label)
        val generic = old.copy(stages = listOf(CanonicalSleepStageSegment(old.startMs, old.endMs, "unspecified")))
        assertFalse(generic.describeSleep(480, "Apple Watch").detailed)
        val gap = main.copy(stages = main.stages.dropLast(1), inBedDurationMs = 10).describeSleep(480, "Apple Watch")
        assertTrue(gap.partial)
        assertNull(gap.continuityPercent)
        assertEquals("Time in bed inconsistent", gap.efficiencyReason)
        assertEquals("No data", gap.timeline.last().label)
    }

    @Test fun recordedOffsetsAndCircularSchedule() {
        val zone = ZoneId.of("America/Chicago")
        for ((date, hours) in listOf("2026-03-08" to 8, "2026-11-01" to 10)) {
            val d = LocalDate.parse(date)
            val start = d.minusDays(1).atTime(22, 0).atZone(zone)
            val end = d.atTime(7, 0).atZone(zone)
            val s = main.copy(startMs = start.toInstant().toEpochMilli(), endMs = end.toInstant().toEpochMilli(),
                startZoneOffsetSec = start.offset.totalSeconds, endZoneOffsetSec = end.offset.totalSeconds)
            assertEquals(hours * 3600000L, s.endMs - s.startMs)
            assertEquals("10:00 PM", s.clockAt(s.startMs))
            assertEquals("7:00 AM", s.clockAt(s.endMs))
            assertTrue(s.describeSleep(480, "Apple Watch").zoneChanged)
        }
        assertNull(sleepVariation(List(6) { 10.0 }))
        assertEquals(2.0, sleepVariation(listOf(1438.0, 1439.0, 0.0, 1.0, 2.0, 3.0, 1437.0))!!, .01)
    }

    @Test fun localOverlapSplitNapsAndVitalSelection() {
        fun time(min: Int) = Instant.ofEpochMilli(main.startMs + min * SLEEP_MINUTE).toString()
        fun raw(id: String, from: Int, to: Int, device: String = "a") = RawSleepSessionDto(
            originRecordId = id, deviceId = device, deviceKind = "fitness_band", originatingApp = "synthetic",
            startTimeIso = time(from), endTimeIso = time(to), asleepMinutes = to - from,
            stages = listOf(RawSleepStageDto(time(from), time(to), "light")))
        val a = raw("night", 0, 490)
        val b = raw("overlap", 0, 500, "b").copy(stages = emptyList())
        val split = raw("split", 550, 630)
        val nap = raw("nap", 900, 932)
        fun hr(id: String, device: String, times: List<Int>) = RawHrSampleDto(
            originRecordId = id, deviceId = device, deviceKind = "watch", originatingApp = "synthetic",
            startTimeIso = time(0), endTimeIso = time(500),
            samples = times.map { RawHrPointDto(time(it), 50L + it) })
        fun vital(id: String, kind: String, v: Double) = RawVitalSampleDto(
            originRecordId = id, deviceId = "a", deviceKind = "watch", originatingApp = "synthetic",
            startTimeIso = time(30), endTimeIso = time(30), metric = "skin_temperature", unit = "°C",
            value = v, valueKind = kind)
        fun hrv(method: String, device: String, v: Double) = RawHrvSampleDto(
            originRecordId = method, deviceId = device, deviceKind = "watch", originatingApp = "synthetic",
            recordedAtIso = time(0), method = method, value = v)
        val store = LocalHealthConnectStoreData(
            hr = mapOf("a" to hr("a", "a", listOf(0, 2, 22, 490)), "b" to hr("b", "b", (30..36).toList())),
            hrv = mapOf("a" to hrv("sdnn", "b", 75.0), "b" to hrv("rmssd", "a", 44.0)),
            vitals = listOf(vital("r:baseline", "baseline", 35.0), vital("r:delta:0", "delta", .25)).associateBy { it.originRecordId })
        for (list in listOf(listOf(a,b,split,nap), listOf(nap,split,b,a))) {
            val day = store.copy(sleep = list.associateBy { it.originRecordId })
                .localSleepDays(Instant.parse(time(1000)), 480, ZoneOffset.UTC).single()
            val winner = day.mainSleep!!
            assertEquals(490 * SLEEP_MINUTE, winner.asleepDurationMs)
            assertEquals(500 * SLEEP_MINUTE, winner.report!!.otherRecordings.single().asleepMs)
            assertEquals(2, day.naps.size)
            assertEquals(60 * SLEEP_MINUTE, day.naps.first().report!!.splitGapMs)
            assertNull(day.naps.last().report!!.splitGapMs)
            val readings = winner.report.vitals!!.readings
            val hr = readings.getValue("heart_rate")
            assertEquals(58.0, hr.value, .01)
            assertEquals(51.0, hr.series!!.first().mean, .01)
            assertTrue(hr.series.last().breakBefore)
            assertTrue(readings.getValue("sdnn").fallback)
            assertEquals(44.0, readings.getValue("rmssd").value, .01)
            assertEquals("skin_change_from_baseline", readings.getValue("skin_temperature").kind)
            assertEquals(.25, readings.getValue("skin_temperature").value, .001)
        }
    }
}
