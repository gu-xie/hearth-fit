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
        assertEquals(29, day.copy(components = VaultReadinessComponents(mapOf(key to 0), 0)).readiness(480))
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

    @Test fun longerRecordingBeatsMoreStages() {
        val long = SleepRecord("long", "A", 0, 500, 430, 1)
        val short = SleepRecord("short", "B", 20, 460, 435, 4, true)
        assertEquals(long, sleepEntries(listOf(short, long)).single().primary)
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
}
