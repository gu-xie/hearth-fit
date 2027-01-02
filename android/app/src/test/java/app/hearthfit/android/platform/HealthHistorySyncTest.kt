package app.hearthfit.android.platform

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

    private suspend fun runSync(limited: Boolean = false) {
        HealthHistorySync(
            source, { allowed }, { saved = it },
            { part ->
                val points = part.rawHrSamples.single().samples
                assertTrue(points.size <= 400)
                if (points.first().bpm == failAt) throw IOException("offline")
                acknowledged.add(points.first().bpm)
            },
            { reports.add(it) }, ZoneOffset.UTC,
            onWindow = { completed, total, key -> windows.add(Triple(completed, total, key)) },
        ).run(saved, types, limited, now)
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
            HealthHistorySync(source, { true }, {}, {}, {}, awaitScreen = gate::awaitScreen)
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
