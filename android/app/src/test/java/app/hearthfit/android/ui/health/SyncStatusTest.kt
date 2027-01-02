package app.hearthfit.android.ui.health

import java.io.File
import java.net.UnknownHostException
import java.time.Instant
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncStatusTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aHealthUploadFailureIsImmediateEvenAfterTrainingSuccess() {
        val state = HistoryState(failedTypes = setOf("hrv_rmssd"), result = RefreshResult(1, 5),
            receipts = mapOf("sleep_session" to app.hearthfit.android.platform.IngestCounts(invalid = 2)))
        val status = syncStatus(state, 2, trainingSuccess = Instant.ofEpochMilli(2))
        assertTrue(status.caution)
        assertEquals("Health sync incomplete", status.title)
        assertEquals(setOf("hrv_rmssd"), status.queuedTypes)
        assertTrue(status.detail!!.contains("2"))
    }

    @Test fun deferredReadIsVisibleAfterUploadEvenWhenTrainingSucceeds() {
        val failure = null.failed(VaultOfflineException(), 50).copy(recentRead = true)
        val state = HistoryState(failure = failure, result = RefreshResult(50, null))
        val status = syncStatus(state, 52, trainingSuccess = Instant.ofEpochMilli(51))
        assertTrue(status.caution)
        assertEquals(SyncCopy.vault, status.title)
        assertEquals(SyncCopy.vaultDetail, status.detail)
    }

    @Test fun exactProgressAndBoundaries() {
        val run = SyncRun(0, 64, 100).acknowledged(9380, 0).acknowledged(3100, 10_000)
        assertEquals("12,480 records · 64% of windows · 310/s · about 1 min left", run.line(10_000, false))
        assertEquals("12,480 records · 64% of windows · 0/s · about 1 min left", run.line(20_000, false))
        assertEquals("0 records · 0% of windows · —/s · estimating time", SyncRun(0).line(4999, false))
        val half = SyncRun(0, 1, 2)
        assertTrue(half.line(90_000, false).endsWith("about 2 min left"))
        assertTrue(half.line(5_400_000, false).endsWith("about 90 min left"))
        assertTrue(half.line(5_401_000, false).endsWith("about 2 h left"))
        assertEquals(SyncCopy.finishing, run.copy(completed = 99, indexingSince = 9999).line(10_000, false))
        assertNull(syncStatus(HistoryState(run = run), 2999).chip)
        assertEquals("Syncing", syncStatus(HistoryState(run = run), 3000).chip)
        assertEquals("Paused in background", syncStatus(HistoryState(run = run, background = true), 3000).chip)
        assertNull(syncAge(899_999))
        assertEquals("15 min", syncAge(900_000))
        assertEquals("2 h", syncAge(7_200_000))
        assertEquals("3 d", syncAge(259_200_000))
        assertEquals("Refreshed · 1,234 new records", RefreshResult(0, 1234).label)
        val result = HistoryState(result = RefreshResult(0, 0))
        assertEquals(SyncCopy.refreshedEmpty, syncStatus(result, 3999).title)
        assertEquals(SyncCopy.upToDate, syncStatus(result, 4000).title)
    }

    @Test fun quietUntilFifteenMinutesAndResetOnSuccess() {
        val failure = null.failed(UnknownHostException("untrusted.invalid"), 50)
        val state = HistoryState(failure = failure)
        assertEquals(SyncStatus(), syncStatus(state, 900049))
        val queued = state.copy(queuedTypes = setOf("sleep_session"))
        assertEquals(SyncStatus(), syncStatus(queued, 900049))
        assertEquals(queued.queuedTypes, syncStatus(queued, 900050).queuedTypes)
        assertEquals(SyncCopy.relay, syncStatus(state, 900050).chip)
        val offline = failure.failed(VaultOfflineException(), 900050)
        assertEquals(SyncCopy.vault, syncStatus(HistoryState(), 900050, trainingFailure = offline).chip)
        assertNull(syncStatus(state, 900051, trainingSuccess = Instant.ofEpochMilli(900050)).chip)
        assertEquals(SyncCopy.waiting, syncStatus(HistoryState(), 0, queued = true).chip)
        assertEquals(SyncCopy.lastSynced("15 min"), syncStatus(HistoryState(syncedAtMs = 0), 900000).chip)
    }

    @Test fun seededRetriesAndAcknowledgementsNeverFinishEarly() {
        val random = Random(232)
        val progress = Regex("""(\d{1,3}(,\d{3})*) records · \d{1,3}% of windows · (\d+|—)/s · (about .+ left|estimating time)""")
        repeat(100) {
            var run = SyncRun(0, total = 100)
            var now = 0L
            var failure: SyncFailure? = null
            repeat(180) {
                now += random.nextLong(1, 60_000)
                when (random.nextInt(5)) {
                    0 -> failure = failure.failed(UnknownHostException(), now)
                    1 -> run = run.copy(completed = minOf(100, run.completed + 3))
                    2 -> if (run.completed >= 99) run = run.copy(indexingSince = now)
                    3 -> {
                        run = run.acknowledged(random.nextInt(401), now).copy(indexingSince = null)
                        failure = null
                    }
                }
                val line = run.line(now, failure != null)
                if (line == SyncCopy.finishing) {
                    assertTrue(run.percent >= 99 && failure == null && now - requireNotNull(run.indexingSince) < 10_000)
                } else assertTrue(line, progress.matches(line))
                val view = syncStatus(HistoryState(run = run, failure = failure), now)
                assertEquals(failure?.visible(now) == true, view.caution)
            }
        }
    }

    @Test fun retryClockAndUnfinishedPassRemainQuiet() {
        assertEquals(listOf(5000L, 10000L, 20000L, 40000L), (0..3).map(::syncRetryDelay))
        assertTrue((4..100).all { syncRetryDelay(it) in 30000L..60000L })
        val fastFailure = HistoryState(run = SyncRun(0), failure = SyncFailure(100, false, 1))
        assertEquals(SyncStatus(), syncStatus(fastFailure, 80_000))
        val running = SyncRun(0, 16, 25).acknowledged(3100, 5000)
        val before = HistoryState(run = running)
        val after = before.copy(failure = SyncFailure(6000, false, 1))
        assertEquals(syncStatus(before, 6000), syncStatus(after, 600_000))
    }

    @Test fun offlineDecisionsAreBoundToTheirVault() {
        val file = File(folder.root, "choices")
        val key = PhoneE2eeKeyStoreTest.InMemoryAesGcmKeystoreBackend()
        val choices = mapOf("synthetic-match" to UnifiedConflictChoice.Second)
        ReviewChoiceStore(file, "one", key).write(choices)
        assertFalse(file.readText().contains("synthetic-match"))
        assertEquals(choices, ReviewChoiceStore(file, "one", key).read())
        assertTrue(ReviewChoiceStore(file, "two", key).read().isEmpty())
    }
}
