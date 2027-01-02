package app.hearthfit.android.platform

import app.hearthfit.android.ui.health.HistoryRefresh
import app.hearthfit.android.ui.health.VaultHttpException
import app.hearthfit.android.ui.health.VaultOfflineException
import app.hearthfit.android.ui.health.VaultProtocolException
import app.hearthfit.android.ui.health.VaultSyncRevokedException
import app.hearthfit.android.ui.health.VaultSyncRoutingException
import app.hearthfit.android.ui.health.VaultHealthUploadAck
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class HealthHistorySyncTest {
    private val now = Instant.parse("2026-12-31T12:00:00Z")
    private val types = historyTypes(
        setOf(HealthConnectReadSet.READ_HEART_RATE, HealthConnectReadSet.READ_EXERCISE_ROUTES),
        HealthConnectFeatureSupport(history = true),
    )
    private var saved = HistoryCheckpoint()
    private val starts = mutableListOf<Instant>()
    private val pages = mutableListOf<String?>()
    private val acknowledged = mutableListOf<Long>()
    private val reports = mutableListOf<HistoryProgress>()
    private val windows = mutableListOf<Triple<Int, Int, String?>>()
    private var allowed = true
    private var failAt: Long? = null
    private var expires = false
    private var changes = false

    private fun batch(start: Long, count: Int) = HealthConnectVaultSyncBatch(
        capturedAtIso = now.toString(),
        rawHrSamples = listOf(RawHrSampleDto(
            originRecordId = "record-$start",
            deviceId = "wearable",
            deviceKind = "watch",
            originatingApp = "example.test",
            startTimeIso = now.minusSeconds(900).toString(),
            endTimeIso = now.toString(),
            samples = List(count) { RawHrPointDto(now.minusSeconds(it.toLong()).toString(), start + it) },
        )),
    )

    private val source = object : HealthHistorySource {
        override suspend fun begin(type: HealthConnectReadTypeSpec, start: Instant, end: Instant): HistoryCursor {
            assertEquals("heart_rate", type.typeKey)
            starts.add(start)
            val first = end.atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() - 29
            return HistoryCursor(start.toEpochMilli(), end.toEpochMilli(), first, first, "before")
        }

        override suspend fun read(type: HealthConnectReadTypeSpec, cursor: HistoryCursor, limited: Boolean): HistoryPage? {
            if (cursor.scanned) {
                if (expires) {
                    expires = false
                    return null
                }
                val delta = if (changes) batch(99, 1) else HealthConnectVaultSyncBatch(capturedAtIso = now.toString())
                changes = false
                return HistoryPage(delta, cursor.copy(changes = "after"), false)
            }
            pages.add(cursor.page)
            return if (cursor.page == null) HistoryPage(
                batch(50, 400), cursor.copy(page = "second", coveredBefore = cursor.firstDay + 12), true,
            ) else HistoryPage(batch(60, 805), cursor.copy(page = null, scanned = true), false)
        }
    }

    private suspend fun runSync(
        limited: Boolean = false,
        refresh: HistoryRefresh = HistoryRefresh(),
        read: suspend () -> Unit = {},
    ) {
        if (saved.cursors.values.any { !it.scanned }) refresh.requireRecent()
        HealthHistorySync(
            source, { allowed }, { saved = it },
            { part ->
                val points = part.rawHrSamples.single().samples
                assertTrue(points.size <= 400)
                if (points.first().bpm == failAt) throw IOException("offline")
                acknowledged.add(points.first().bpm)
                refresh.requireRecent()
                VaultHealthUploadAck(acceptedHeartRate = points.size)
            },
            { reports.add(it) }, ZoneOffset.UTC,
            onWindow = { completed, total, key -> windows.add(Triple(completed, total, key)) },
            recentReady = { refresh.recentReady(read) },
        ).run(saved, types, limited, now)
    }

    @Test
    fun unavailableRecentReadDoesNotStrandAResumedImportOrHideTheReadFailure() = runBlocking {
        val first = now.atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() - 33
        val cursor = HistoryCursor(0, now.toEpochMilli(), first, first + 31, "before", page = "second")
        saved = HistoryCheckpoint(cursors = mapOf("heart_rate" to cursor))
        val offline = VaultOfflineException()
        var reads = 0
        val refresh = HistoryRefresh()
        runSync(refresh = refresh) { reads++; throw offline }
        assertTrue(starts.isEmpty())
        assertEquals(listOf("second"), pages)
        assertEquals(listOf(60L, 460L, 860L), acknowledged)
        assertTrue(saved.cursors.getValue("heart_rate").scanned)
        assertEquals(listOf(HistoryProgress(31, 34, false), HistoryProgress(34, 34, true)), reports)
        assertSame(offline, runCatching { refresh.finish { reads++ } }.exceptionOrNull())
        assertEquals(1, reads)
    }

    @Test
    fun olderReadEndpointAndFailedUploadKeepTheUnacknowledgedPartPending() = runBlocking {
        failAt = 460
        val refresh = HistoryRefresh().apply { requireRecent() }
        val failure = runCatching { runSync(refresh = refresh) { throw VaultHttpException(404) } }.exceptionOrNull()
        assertEquals(404, (refresh.readFailure as VaultHttpException).status)
        assertEquals("offline", failure?.message)
        assertTrue(reports.none { it.finished })
        assertEquals("second", saved.cursors.getValue("heart_rate").page)
        failAt = null
        runSync()
        assertEquals(listOf(50L, 60L, 460L, 860L), acknowledged)
        assertTrue(reports.last().finished)
    }

    @Test
    fun rejectedOrCancelledReadStopsBeforeSnapshotUpload() = runBlocking {
        for (failure in listOf(VaultSyncRevokedException(403, "revoked"),
            VaultSyncRoutingException(410), VaultProtocolException(), VaultHttpException(400),
            kotlinx.coroutines.CancellationException(), IOException("credentials changed"))) {
            val refresh = HistoryRefresh().apply { requireRecent() }
            assertSame(failure, runCatching { runSync(refresh = refresh) { throw failure } }.exceptionOrNull())
            assertTrue(acknowledged.isEmpty())
            assertTrue(reports.isEmpty())
        }
    }

    @Test
    fun healthyRecentReadsAreCoalescedAndFullHistoryStillDownloads() = runBlocking {
        val refresh = HistoryRefresh()
        val reads = mutableListOf<Boolean>()
        refresh.recentReady { reads.add(true) }
        assertTrue(reads.isEmpty())
        refresh.requireRecent()
        refresh.recentReady { reads.add(true) }
        refresh.recentReady { reads.add(true) }
        assertEquals(listOf(true), reads)
        refresh.requireRecent()
        refresh.recentReady { reads.add(true) }
        refresh.finish { reads.add(false) }
        assertEquals(listOf(true, true, false), reads)
    }

    @Test
    fun failedFirstUploadAfter503KeepsSnapshotAndReceiptsPending() = runBlocking {
        val first = now.atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() - 33
        val cursor = HistoryCursor(0, now.toEpochMilli(), first, first + 31, "after", page = "second")
        saved = HistoryCheckpoint(cursors = mapOf("heart_rate" to cursor))
        failAt = 60
        assertEquals("offline", runCatching { runSync { throw VaultHttpException(503) } }.exceptionOrNull()?.message)
        assertEquals(cursor, saved.cursors.getValue("heart_rate"))
        assertTrue(acknowledged.isEmpty())
        assertEquals(listOf(HistoryProgress(31, 34, false)), reports)
    }

    @Test
    fun invalidSiblingsAreCountedAndUnbalancedReceiptsOnlyBlockTheirOwnToken() = runBlocking {
        val granted = setOf(HealthConnectReadSet.READ_HEART_RATE_VARIABILITY, HealthConnectReadSet.READ_RESTING_HEART_RATE)
        val signals = historyTypes(granted, HealthConnectFeatureSupport(history = true))
        val initial = HistoryCheckpoint(cursors = signals.associate {
            it.typeKey to HistoryCursor(0, now.toEpochMilli(), 1, 1, "before", scanned = true, reconciled = true)
        })
        val events = mutableListOf<String>()
        val hrv = RawHrvSampleDto(originRecordId = "valid", deviceId = "watch", deviceKind = "watch",
            originatingApp = "fixture", recordedAtIso = now.toString(), value = 42.0)
        val rhr = RawRhrSampleDto(originRecordId = "rest", deviceId = "watch", deviceKind = "watch",
            originatingApp = "fixture", recordedAtIso = now.toString(), value = 50)
        val fixture = object : HealthHistorySource {
            override suspend fun begin(type: HealthConnectReadTypeSpec, start: Instant, end: Instant) = error("Unexpected scan")
            override suspend fun read(type: HealthConnectReadTypeSpec, cursor: HistoryCursor, limited: Boolean): HistoryPage {
                val empty = HealthConnectVaultSyncBatch(capturedAtIso = now.toString())
                val batch = when {
                    cursor.changes == "after" -> empty
                    type.typeKey == "hrv_rmssd" -> empty.copy(rawHrvSamples = listOf(hrv))
                    else -> empty.copy(rawRhrSamples = listOf(rhr, rhr.copy(value = null), rhr.copy(recordedAtIso = "bad"),
                        rhr.copy(originRecordId = "stale"), rhr.copy(originRecordId = "deleted")))
                }
                return HistoryPage(batch, cursor.copy(changes = "after"), false)
            }
        }
        var fail = true
        val sync = HealthHistorySync(fixture, { true }, { saved = it }, { batch ->
            if (batch.rawHrvSamples.isNotEmpty()) {
                events.add("hrv")
                if (fail) VaultHealthUploadAck(acceptedSleep = 1) else VaultHealthUploadAck(acceptedHrv = 1)
            } else {
                events.add("rhr")
                assertEquals(3, batch.rawRhrSamples.size)
                VaultHealthUploadAck(acceptedRhr = 1, ignoredStale = 1, blockedTombstoned = 1)
            }
        }, { reports.add(it) }, onFailure = { key, _ -> events.add("failed-$key") },
            recentReady = { events.add("download") })
        assertTrue(runCatching { sync.run(initial, signals, false, now) }.isFailure)
        assertEquals(listOf("hrv", "failed-hrv_rmssd", "rhr"), events)
        assertTrue(reports.none { it.finished })
        assertEquals("before", saved.cursors.getValue("hrv_rmssd").changes)
        assertEquals("after", saved.cursors.getValue("resting_heart_rate").changes)
        assertEquals(IngestCounts(accepted = 1, stale = 1, tombstoned = 1, invalid = 2),
            saved.cursors.getValue("resting_heart_rate").counts)
        fail = false
        sync.run(saved, signals, false, now)
        assertEquals(listOf("hrv", "download"), events.takeLast(2))
        assertTrue(reports.last().finished)
    }

    @Test
    fun incompleteNegativeAndExcessReceiptsCannotCommit() {
        val part = batch(60, 2)
        for (ack in listOf(VaultHealthUploadAck(), VaultHealthUploadAck(acceptedHeartRate = 1),
            VaultHealthUploadAck(acceptedHeartRate = 3), VaultHealthUploadAck(ignoredStale = -1, blockedTombstoned = 3),
            VaultHealthUploadAck(acceptedHeartRate = 2, readOnlyHealth = false))) {
            assertTrue(runCatching { ack.verifiedFor(part) }.isFailure)
        }
        assertEquals(IngestCounts(accepted = 1, stale = 1),
            VaultHealthUploadAck(acceptedHeartRate = 1, ignoredStale = 1).verifiedFor(part))
    }

    @Test
    fun lockAtPartBoundariesNeverReplaysAcknowledgedParts() = runBlocking {
        val random = Random(182)
        repeat(32) {
            val gate = ImportGate(initiallyOpen = false)
            var checkpoint = HistoryCheckpoint()
            val sent = mutableListOf<Long>()
            var locked = true
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                HealthHistorySync(source, { true }, { checkpoint = it }, { part ->
                    check(!locked)
                    sent.add(part.rawHrSamples.single().samples.first().bpm)
                    if (random.nextBoolean()) {
                        locked = true
                        gate.setInteractive(false)
                    }
                    VaultHealthUploadAck(acceptedHeartRate = part.rawHrSamples.sumOf { it.samples.size })
                }, {}, ZoneOffset.UTC, gate::awaitScreen).run(HistoryCheckpoint(), types, false, now)
            }
            repeat(6) {
                val previous = sent.toList()
                yield()
                assertEquals(previous, sent)
                locked = false
                repeat(1 + random.nextInt(12)) { gate.setInteractive(true) }
                yield()
                assertEquals(listOf(50L, 60L, 460L, 860L).take(sent.size), sent)
            }
            assertTrue(job.isCompleted)
            assertEquals(listOf(50L, 60L, 460L, 860L), sent)
            assertEquals("after", checkpoint.cursors.getValue("heart_rate").changes)
        }
    }

    @Test
    fun cancellationWhileLockedDoesNotStartProviderRead() = runBlocking {
        val gate = ImportGate(false)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            HealthHistorySync(source, { true }, {}, { error("Locked") }, {}, awaitScreen = gate::awaitScreen)
                .run(HistoryCheckpoint(), types, false, now)
        }
        job.cancel()
        gate.setInteractive(true)
        job.join()
        assertTrue(starts.isEmpty())
    }

    @Test
    fun resumesWithinLargePageAndContinuesWithChanges() = runBlocking {
        failAt = 460
        assertTrue(runCatching { runSync() }.exceptionOrNull() is IOException)
        assertEquals("second", saved.cursors.getValue("heart_rate").page)
        assertEquals(HistoryProgress(12, 30, false), reports.last())
        assertTrue(windows.all { it == Triple(0, 2, "heart_rate") })
        failAt = null
        runSync()
        assertEquals(listOf(null, "second", "second"), pages)
        assertEquals(listOf(50L, 60L, 460L, 860L), acknowledged)
        assertEquals(HistoryProgress(30, 30, true), reports.last())
        assertEquals(Triple(2, 2, null), windows.last())
        assertEquals("after", saved.cursors.getValue("heart_rate").changes)
        changes = true
        runSync()
        runSync()
        assertEquals(listOf(50L, 60L, 460L, 860L, 99L), acknowledged)
        assertEquals(1, starts.size)
    }

    @Test
    fun permissionExpansionAndExpiryRestartOnlyThePermittedWindow() = runBlocking {
        allowed = false
        runSync(true)
        assertTrue(starts.isEmpty())
        allowed = true
        runSync(true)
        assertEquals(now.minus(Duration.ofDays(30)).plusSeconds(60), starts.single())
        runSync()
        assertEquals(Instant.EPOCH, starts.last())
        expires = true
        runSync()
        assertEquals(3, starts.size)
        assertEquals(1, types.size)
        assertFalse(saved.limited)
    }

    @Test
    fun pendingOfflineRecordsRespectCurrentGrantsAndLookback() {
        val recent = batch(50, 1)
        val history = recent.copy(rawHrSamples = recent.rawHrSamples + recent.rawHrSamples.single().copy(
            originRecordId = "older", startTimeIso = now.minus(Duration.ofDays(80)).toString(),
        ))
        val support = HealthConnectFeatureSupport(history = true)
        val hr = setOf(HealthConnectReadSet.READ_HEART_RATE)
        assertEquals(0, history.permittedHistory(emptySet(), support, now).totalRecordCount)
        assertEquals(1, history.permittedHistory(hr, support, now).totalRecordCount)
        assertEquals(2, history.permittedHistory(hr + HealthConnectReadSet.READ_HEALTH_DATA_HISTORY, support, now).totalRecordCount)
    }

    @Test
    fun explicitOfflineChoiceAndMismatchedConsentOverridePreviousPairing() {
        val previous = LocalHealthUploadConsent(localReadEnabled = true, consentedVaultPubkeyHex = "a")
        assertTrue(previous.allowsUpload("a"))
        assertFalse(previous.copy(offlineOnlyNoUpload = true).allowsUpload("a"))
        val pending = previous.copy(pendingAccountVaultUpload = true, expectedAccountVaultPubkeyHex = "b")
        assertFalse(pending.allowsUpload("a"))
        assertFalse(pending.resolvingForApprovedPairing("a").allowsUpload("a"))
    }
}
