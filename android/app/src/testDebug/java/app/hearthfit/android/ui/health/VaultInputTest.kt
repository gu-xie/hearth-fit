package app.hearthfit.android.ui.health

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VaultInputTest {
    private val day = checkNotNull(HealthFixture.Normal.state().day)
    private val key = checkNotNull(day.readinessKey)

    @Test fun vaultComponentsOverrideRawChanges() {
        assertEquals(82, day.copy(hrvMs = mapOf(key to 12), restingBpm = 96).readiness(480))
        assertEquals(29, day.copy(components = day.components.copy(readiness = 29)).readiness(480))
        assertNull(day.copy(components = VaultReadinessComponents()).readiness(480))
    }

    @Test fun independentMinimumsAndDeviceSpecificBaselines() {
        val other = key.copy(deviceId = "other")
        val samples = List(7) { Night(460) } + List(7) { Night(restingBpm = 52) } +
            List(7) { Night(hrvMs = mapOf(key to 60, other to 95)) }
        val enough = day.copy(history = samples)
        assertEquals(82, enough.readiness(480))
        assertEquals(60.0, enough.hrvMedian(key))
        assertEquals(95.0, enough.hrvMedian(other))
        for (index in listOf(0, 7, 14)) {
            val short = samples.toMutableList()
            short.removeAt(index)
            assertNull(day.copy(history = short).readiness(480))
        }
        assertNull(enough.copy(readinessKey = other, hrvMs = mapOf(other to 64)).readiness(480))
    }

    @Test fun stagesThenTimeAsleepThenDevice() {
        val long = SleepRecord("long", "A", 0, 470, 450, 1)
        val short = SleepRecord("short", "B", 20, 520, 435, 4, true)
        fun winner(a: SleepRecord, b: SleepRecord) = sleepEntries(listOf(b, a)).single().primary
        assertEquals(long, winner(short, long))
        assertEquals(short, winner(short, long.copy(stages = 0)))
        assertEquals(short, winner(short, long.copy(asleepMinutes = 435)))
        val preferred = short.copy(id = "preferred", primaryWatch = true)
        assertEquals(preferred, winner(short, preferred))
    }

    @Test fun absentVaultReadinessShowsDashAndReason() {
        val missing = day.components.copy(readiness = null, missingReasons = listOf("sleep_missing"))
        val state = HealthViewState(day.copy(components = missing))
        assertEquals("—", state.readinessText)
        assertEquals("Missing sleep", state.missingReason(Metric.Readiness))
        assertNull(day.copy(components = day.components.copy(sleepScore = null)).readiness(480))
        assertNull(day.copy(components = missing.copy(missingReasons = emptyList())).readiness(480))
    }

    @Test fun suppliedRichnessOutranksFieldCount() {
        val rich = Recording("a", "Vault A", "", 9)
        val lean = Recording("b", "Vault B", "", 1, fields = mapOf(RecordedField.CompletedSets to "3"))
        assertEquals(rich, UnifiedWorkout("Ride", listOf(lean, rich)).primary)
    }

    @Test fun trendsUseOnlyVaultAndKeepCalendarGaps() = runBlocking {
        val end = LocalDate.of(2028, 3, 1)
        val repo = VaultHealthRepository { from, through ->
            assertEquals(end.minusDays(89), from)
            assertEquals(end, through)
            mapOf(from to VaultTrendDay(steps = 0), end to VaultTrendDay(strain = 91.42))
        }
        val series = repo.trends90(end)
        assertEquals(90, series.size)
        assertEquals(0, series.first().day?.steps)
        assertNull(series[88].day)
        assertEquals(91.42, series.last().day?.strain)
        assertEquals(90, syntheticVault.trends90(end).size)
        val failed = VaultHealthRepository { _, _ -> error("offline") }
        assertTrue(runCatching { failed.trends90(end) }.isFailure)
    }

    @Test fun canonicalFeedDecodesScoresAndMissingReasons() {
        val json = """
            {"health_summary":{"date":"2028-01-10","readiness":{"status":"ready","score":86.5,
            "components":{"hrv_score":85.0,"rhr_score":85.0,"sleep_score":90.0},
            "inputs":{"hrv_device_id":"watch","hrv_method":"sdnn","sleep_goal_hours":8.0},
            "missing_reasons":[]}}}
        """
        val date = LocalDate.parse("2028-01-10")
        assertEquals(87, day.withCanonicalReadiness(json, date).readiness(480))
        val missing = json.replace("86.5", "null").replace("ready", "not_enough_data")
            .replace("[]", """["hrv_baseline_insufficient","rhr_missing"]""")
        val state = HealthViewState(day.withCanonicalReadiness(missing, date))
        assertEquals("—", state.readinessText)
        assertEquals("Not enough HRV baseline data · Missing resting heart rate", state.missingReason(Metric.Readiness))
    }
}
