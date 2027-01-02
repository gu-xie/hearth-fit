package app.hearthfit.android.platform

import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.HrvMethod
import app.hearthfit.android.ui.health.VaultHealthUploadAck
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class LocalHealthConnectStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val utc = ZoneOffset.UTC

    private fun makeBatchForDay(
        date: LocalDate,
        asleepMinutes: Int,
        hrvMs: Double,
        rhrBpm: Long,
        steps: Double = 8500.0,
    ): HealthConnectVaultSyncBatch {
        val wake = date.atTime(7, 0).toInstant(utc)
        val bed = wake.minusSeconds(asleepMinutes.toLong() * 60L)
        val tag = date.toString()
        return HealthConnectVaultSyncBatch(
            capturedAtIso = wake.toString(),
            rawSleepSessions = listOf(
                RawSleepSessionDto(
                    originRecordId = "sleep-$tag",
                    deviceId = "pixel-watch-1",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    startTimeIso = bed.toString(),
                    endTimeIso = wake.toString(),
                    asleepMinutes = asleepMinutes,
                ),
            ),
            rawHrvSamples = listOf(
                RawHrvSampleDto(
                    originRecordId = "hrv-$tag",
                    deviceId = "pixel-watch-1",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    method = "rmssd",
                    recordedAtIso = wake.toString(),
                    value = hrvMs,
                ),
            ),
            rawRhrSamples = listOf(
                RawRhrSampleDto(
                    originRecordId = "rhr-$tag",
                    deviceId = "pixel-watch-1",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    recordedAtIso = wake.toString(),
                    value = rhrBpm,
                ),
            ),
            rawActivitySamples = listOf(
                RawActivitySampleDto(
                    originRecordId = "steps-$tag",
                    deviceId = "pixel-watch-1",
                    deviceKind = "watch",
                    originatingApp = "com.fitbit.FitbitMobile",
                    metricType = "steps",
                    startTimeIso = date.atTime(12, 0).toInstant(utc).toString(),
                    endTimeIso = date.atTime(13, 0).toInstant(utc).toString(),
                    value = steps,
                    unit = "count",
                ),
            ),
        )
    }

    @Test
    fun failedPageAndShortReceiptStayPendingWhileOtherPagesCommit() = runBlocking {
        val file = File(folder.root, "outbox.json")
        val store = LocalHealthConnectStore(file)
        val now = Instant.parse("2027-01-02T08:00:00Z")
        val batch = makeBatchForDay(LocalDate.of(2027, 1, 1), 480, 42.0, 55)
        val vault = "22".repeat(32)
        store.ingest(batch.copy(rawHrvSamples = List(401) {
            batch.rawHrvSamples.single().copy(originRecordId = "hrv-$it")
        }), now)
        store.grantPendingAccountVaultUploadConsent(vault)
        val events = mutableListOf<String>()
        val outcome = store.syncPendingToVault(vault, now, onFailure = { type, _ -> events.add("failed-$type") }) {
            val key = it.byType().keys.single()
            events.add(key)
            when {
                key == "sleep_session" -> Result.failure(java.io.IOException("synthetic"))
                key == "hrv_rmssd" && it.rawHrvSamples.size == 400 -> Result.success(VaultHealthUploadAck())
                key == "hrv_rmssd" -> Result.success(VaultHealthUploadAck(ignoredStale = 1))
                key == "resting_heart_rate" -> Result.success(VaultHealthUploadAck(blockedTombstoned = 1))
                else -> Result.success(VaultHealthUploadAck(acceptedActivity = 1))
            }
        }
        assertTrue(outcome.exceptionOrNull() is java.io.IOException)
        assertEquals(listOf("sleep_session", "failed-sleep_session", "hrv_rmssd", "failed-hrv_rmssd",
            "hrv_rmssd", "resting_heart_rate", "steps"), events)
        HealthRecordPages(file).use {
            assertEquals(1L, it.receipts(vault, "hrv_rmssd").stale)
            assertEquals(1L, it.receipts(vault, "resting_heart_rate").tombstoned)
            assertEquals(0L, it.receipts(vault, "sleep_session").accepted)
        }
        val replay = LocalHealthConnectStore(file).syncPendingToVault(vault, now) {
            Result.success(VaultHealthUploadAck(acceptedSleep = it.rawSleepSessions.size, acceptedHrv = it.rawHrvSamples.size))
        }.getOrThrow()
        assertEquals(401, replay.uploadedRecordCount)
    }

    @Test
    fun migrateLegacyRowsConsentAndAcknowledgementsAndReopen() = runBlocking {
        val file = File(folder.root, "upgrade.json")
        val day = LocalDate.of(2026, 6, 15)
        val batch = makeBatchForDay(day, 450, 60.0, 52L)
        val vault = "11".repeat(32)
        val old = LocalHealthConnectStoreData(
            consent = LocalHealthUploadConsent(localReadEnabled = true, consentedVaultPubkeyHex = vault),
            hrv = batch.rawHrvSamples.associateBy { it.originRecordId },
            sleep = batch.rawSleepSessions.associateBy { it.originRecordId },
            vaultProgress = mapOf(vault to LocalHealthVaultProgress(
                uploadedHrvIds = setOf(batch.rawHrvSamples.single().originRecordId),
            )),
        )
        file.writeText(Json { encodeDefaults = true }.encodeToString(old))
        val store = LocalHealthConnectStore(file)
        val uploaded = store.syncPendingToVault(vault) {
            assertEquals(1, it.rawSleepSessions.size)
            assertTrue(it.rawHrvSamples.isEmpty())
            Result.success(VaultHealthUploadAck(acceptedSleep = 1))
        }.getOrThrow()
        assertEquals(1, uploaded.uploadedRecordCount)
        assertFalse(file.exists())
        val reopened = LocalHealthConnectStore(file)
        assertEquals(old.consent, reopened.snapshotData().consent)
        assertEquals(old.sleep.keys, reopened.sleepSessions().sleep.keys)
        assertEquals(0, reopened.syncPendingToVault(vault) { error("Duplicate") }.getOrThrow().uploadedRecordCount)
    }

    @Test
    fun incompleteLegacyStoreCannotBeReplacedWithPartialMigration() {
        val file = File(folder.root, "interrupted.json")
        val broken = """{"schema_version":1,"hrv":{"incomplete":"""
        file.writeText(broken)
        assertTrue(runCatching { LocalHealthConnectStore(file).snapshotData() }.isFailure)
        assertEquals(broken, file.readText())
        file.writeText("""{"schema_version":1,"consent":{"local_read_enabled":true}}""")
        assertTrue(LocalHealthConnectStore(file).snapshotData().consent.localReadEnabled)
    }

    @Test
    fun uploadIsBoundedAndRetainsUpdatesAndFilteredRows() = runBlocking {
        val file = File(folder.root, "pages.json")
        val store = LocalHealthConnectStore(file)
        val day = LocalDate.of(2026, 6, 15)
        val now = day.atStartOfDay(utc).toInstant()
        val vault = "11".repeat(32)
        val template = makeBatchForDay(day, 450, 60.0, 52L).rawHrvSamples.single()
        val rows = List(1001) { template.copy(originRecordId = it.toString()) }
        val batch = HealthConnectVaultSyncBatch(capturedAtIso = now.toString(), rawHrvSamples = rows)
        store.ingest(batch, now)
        store.grantPendingAccountVaultUploadConsent(vault)
        val sizes = mutableListOf<Int>()
        val first = store.syncPendingToVault(vault, now, filter = { page ->
            sizes.add(page.totalRecordCount)
            page.copy(rawHrvSamples = page.rawHrvSamples.filter { it.originRecordId != "1" })
        }) {
            if (sizes.size == 1) {
                store.ingest(batch.copy(rawHrvSamples = listOf(it.rawHrvSamples.first().copy(sourceRevision = 2))), now, vault)
            }
            Result.success(VaultHealthUploadAck(acceptedHrv = it.rawHrvSamples.size))
        }.getOrThrow()
        assertTrue(sizes.size >= 3 && sizes.all { it in 1..400 })
        val remaining = mutableListOf<String>()
        val second = store.syncPendingToVault(vault, now) {
            remaining.addAll(it.rawHrvSamples.map { row -> row.originRecordId })
            Result.success(VaultHealthUploadAck(acceptedHrv = it.rawHrvSamples.size))
        }.getOrThrow()
        assertEquals(1002, first.uploadedRecordCount + second.uploadedRecordCount)
        assertTrue("1" in remaining)
        assertEquals(0, store.syncPendingToVault(vault, now) { error("Duplicate") }.getOrThrow().uploadedRecordCount)
    }

    @Test
    fun unpairedLocalStoreComputesSection11ReadinessOnceSevenBaselineNightsExist() {
        val store = LocalHealthConnectStore(File(folder.root, "local-health.json"))
        val refDate = LocalDate.of(2026, 6, 15)
        val now = refDate.atTime(8, 0).toInstant(utc)

        // 1. Only 5 prior nights + today -> must NOT fabricate a readiness score.
        for (offset in -5L..0L) {
            store.ingest(makeBatchForDay(refDate.plusDays(offset), 450, 60.0, 52L), now = now)
        }
        val buildingSnap = store.buildLocalSnapshot(referenceDate = refDate, sleepGoalMinutes = 480, zoneId = utc)
        assertNotNull(buildingSnap.todayDay)
        assertNull("Must not fabricate readiness with < 7 baseline nights", buildingSnap.todayDay?.readiness(480))

        // 2. Add 2 more prior nights (total 7 baseline nights) + today's improved readings.
        for (offset in listOf(-7L, -6L)) {
            store.ingest(makeBatchForDay(refDate.plusDays(offset), 450, 60.0, 52L), now = now)
        }
        store.ingest(makeBatchForDay(refDate, 480, 66.0, 50L), now = now)

        val readySnap = store.buildLocalSnapshot(referenceDate = refDate, sleepGoalMinutes = 480, zoneId = utc)
        assertEquals(89, readySnap.todayDay?.readiness(480))
        assertEquals(89, readySnap.trendDays[refDate]?.readiness)
        assertTrue(readySnap.todayDay?.hrvMs?.keys?.all { it.method == HrvMethod.RMSSD } == true)

        // Verify HealthV5UiState surfaces local readiness when unpaired.
        val uiState = HealthV5UiState(scoreDate = refDate, core = HealthViewState(day = HealthDay()))
            .withLocalHealthConnectSnapshot(readySnap)
        assertEquals(89, uiState.readinessScore)
    }

    @Test
    fun consentBoundariesEnforcedAndPendingLocalRecordsSyncViaExistingProtocolOnPairing() = runBlocking {
        val store = LocalHealthConnectStore(File(folder.root, "local-health-consent.json"))
        val refDate = LocalDate.of(2026, 6, 15)
        val now = refDate.atTime(8, 0).toInstant(utc)
        val vaultKey = "11".repeat(32)
        val otherVaultKey = "22".repeat(32)

        // Ingest offline (unpaired) -> marks offlineOnlyNoUpload = true.
        store.ingest(makeBatchForDay(refDate, 460, 64.0, 51L), now = now, pairedVaultPubkeyHex = null)
        assertTrue(store.snapshotData().consent.offlineOnlyNoUpload)

        var uploadCalls = 0
        val uploader: suspend (HealthConnectVaultSyncBatch) -> Result<VaultHealthUploadAck> = { batch ->
            uploadCalls += 1
            Result.success(VaultHealthUploadAck(acceptedSleep = batch.rawSleepSessions.size,
                acceptedHrv = batch.rawHrvSamples.size, acceptedRhr = batch.rawRhrSamples.size,
                acceptedActivity = batch.rawActivitySamples.size))
        }

        // 1. Offline consent: pairing MUST NOT auto-upload local health records.
        val offlineResult = store.syncPendingToVault(vaultKey, now = now, uploadBatch = uploader).getOrThrow()
        assertTrue(offlineResult.skippedDueToConsent)
        assertEquals(0, offlineResult.uploadedRecordCount)
        assertEquals(0, uploadCalls)

        // 2. Pending account consent for a DIFFERENT vault key: MUST revoke pending consent and upload 0.
        store.updateConsent {
            it.copy(
                pendingAccountVaultUpload = true,
                expectedAccountVaultPubkeyHex = otherVaultKey,
            )
        }
        val mismatchResult = store.syncPendingToVault(vaultKey, now = now, uploadBatch = uploader).getOrThrow()
        assertTrue(mismatchResult.skippedDueToConsent)
        assertEquals(0, uploadCalls)
        assertFalse(store.snapshotData().consent.pendingAccountVaultUpload)

        // 3. Pending account consent matching paired vault: MUST upload all 4 local records once.
        store.updateConsent {
            it.copy(
                pendingAccountVaultUpload = true,
                expectedAccountVaultPubkeyHex = vaultKey,
            )
        }
        val synced = store.syncPendingToVault(vaultKey, now = now, uploadBatch = uploader).getOrThrow()
        assertFalse(synced.skippedDueToConsent)
        assertEquals(4, synced.uploadedRecordCount)
        assertEquals(4, uploadCalls)
        assertEquals(vaultKey, store.snapshotData().consent.consentedVaultPubkeyHex)

        // 4. Repeat sync is idempotent: 0 duplicate uploads!
        val repeat = store.syncPendingToVault(vaultKey, now = now, uploadBatch = uploader).getOrThrow()
        assertEquals(0, repeat.uploadedRecordCount)
        assertEquals(4, uploadCalls)
    }
}
