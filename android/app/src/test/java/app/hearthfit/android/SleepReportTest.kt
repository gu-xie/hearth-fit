package app.hearthfit.android

import androidx.health.connect.client.records.SleepSessionRecord
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.LocalHealthConnectStore
import app.hearthfit.android.platform.RawSleepSessionDto
import app.hearthfit.android.platform.RawSleepStageDto
import app.hearthfit.android.platform.mapSleepStage
import app.hearthfit.android.ui.health.CachedSleep
import app.hearthfit.android.ui.health.encodeCanonicalHealthIngestPayload
import app.hearthfit.android.ui.health.label
import app.hearthfit.android.ui.health.offlineSleep
import app.hearthfit.android.ui.health.offsets
import app.hearthfit.android.ui.health.parseCanonicalHealthSleepResponse
import java.io.File
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class SleepReportTest {
    @Test fun sharedFullNightOfflineAndOldVault() {
        val fixture = File("../../vault/contracts/sleep-v2-night.json").readText()
        val file = File.createTempFile("sleep-cache", ".json")
        try {
            val store = LocalHealthConnectStore(file)
            store.cacheSleep(CachedSleep("synthetic", 1000L, fixture))
            val cached = LocalHealthConnectStore(file).snapshotData().cachedSleep!!
            assertEquals(1000L, cached.syncedAtMs)
            assertNull(cached.response("different"))
            val s = cached.response("synthetic")!!.days.single().mainSleep!!
            val report = s.report!!
            assertEquals(0 to 0, s.offsets(ZoneOffset.ofHours(-5)))
            val local = offlineSleep(s.startMs, s.endMs, s.asleepDurationMs, 480, s.stages, false, 0)
            assertEquals("Solid sleep with a long morning pause", local.headline)
            assertEquals(report.headline, local.headline)
            assertEquals(report.timeline, local.timeline)
            assertEquals(report.totalsMs, local.totalsMs)
            assertEquals(report.asleepPercent, local.asleepPercent)
            assertEquals("Core / Light", local.timeline[1].label)
            assertEquals(92, report.goalPercent)
            assertEquals(80.0, report.efficiencyPercent)
            assertEquals(0, report.comparisons["asleep_ms"]!!.count)
            assertNotNull(report.vitals!!.missing["sdnn"])
        } finally { file.delete() }
        val legacy = parseCanonicalHealthSleepResponse("""
            {"days":[{"date":"2026-05-15","main_sleep":{"date":"2026-05-15","start_ms":10,"end_ms":30,
            "asleep_duration_ms":20,"stages":[{"stage":"unspecified","start_ms":10,"end_ms":30}]}}]}
        """).days.single().mainSleep!!
        assertNull(legacy.report)
        assertEquals(20L, legacy.asleepDurationMs)
        assertEquals("unspecified", legacy.stages.single().stage)
        assertEquals(3600 to 3600, legacy.offsets(ZoneOffset.ofHours(1)))
    }

    @Test fun genericSleepingUnknownLightAndMissingOffsetSurviveIngest() {
        val times = (0..3).map { "2026-05-15T0${it}:00:00Z" }
        val stages = listOf(SleepSessionRecord.STAGE_TYPE_SLEEPING, SleepSessionRecord.STAGE_TYPE_UNKNOWN,
            SleepSessionRecord.STAGE_TYPE_LIGHT).mapIndexed { i, kind ->
            RawSleepStageDto(times[i], times[i+1], mapSleepStage(kind))
        }
        val raw = RawSleepSessionDto(originRecordId = "night", deviceId = "fixture", deviceKind = "watch",
            originatingApp = "synthetic", startTimeIso = times.first(), endTimeIso = times.last(),
            startZoneOffset = "Z", endZoneOffset = null, asleepMinutes = 120, stages = stages)
        val batch = HealthConnectVaultSyncBatch(capturedAtIso = times.last(), historyLimited = false, rawSleepSessions = listOf(raw))
        val row = Json.parseToJsonElement(encodeCanonicalHealthIngestPayload(batch)).jsonObject["sleep_sessions"]!!.jsonArray.single().jsonObject
        assertEquals("0", row["start_zone_offset_sec"].toString())
        assertNull(row["end_zone_offset_sec"])
        assertNull(row["in_bed_duration_ms"])
        val wire = row["stages"]!!.jsonArray
        assertNull(wire[0].jsonObject["unknown"])
        assertTrue(wire[1].jsonObject["unknown"]!!.jsonPrimitive.boolean)
        assertEquals("core", wire[2].jsonObject["stage"]!!.jsonPrimitive.content)
        val local = raw.offlineSleep(480)
        assertEquals(listOf("Asleep (unspecified)", "No data", "Core / Light"), local.timeline.map { it.label })
        assertEquals(mapOf("unspecified" to 50.0, "core" to 50.0), local.asleepPercent)
        assertEquals("Estimated sleep: 3h 0m", raw.copy(asleepMinutes = 180, stages = emptyList()).offlineSleep(480).headline)
    }
}
