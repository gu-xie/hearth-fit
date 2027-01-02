package app.hearthfit.android.platform

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ReadRecordsResponse
import app.hearthfit.android.ui.health.E2eeKeypair
import app.hearthfit.android.ui.health.VaultHealthUploadClient
import java.io.File
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CanonicalProviderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun sessionSurvivesReopenAndIsAcknowledgedOnce() = runBlocking {
        val end = Instant.parse("2027-01-01T12:00:00Z")
        val start = end.minusSeconds(8 * 3600)
        val zone = ZoneId.of("America/Chicago")
        val offset = ZoneOffset.ofHours(-6)
        val id = "night-2027-01-01"
        // Health Connect sets the provider ID on read. Its SDK constructor is internal.
        val metadata = Metadata::class.java.getConstructor(
            Int::class.javaPrimitiveType, String::class.java, DataOrigin::class.java, Instant::class.java,
            String::class.java, Long::class.javaPrimitiveType, Device::class.java,
        ).newInstance(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, id, DataOrigin("qa.synthetic"),
            end, null, 1L, null)
        val split = start.plusSeconds(7200)
        val session = SleepSessionRecord(
            start, offset, end, offset, metadata = metadata, stages = listOf(
                SleepSessionRecord.Stage(start, split, SleepSessionRecord.STAGE_TYPE_DEEP),
                SleepSessionRecord.Stage(split, end, SleepSessionRecord.STAGE_TYPE_LIGHT),
            ),
        )
        val sdk = HealthConnectClient::class.java
        val provider = Proxy.newProxyInstance(sdk.classLoader, arrayOf(sdk)) { _, method, args ->
            check(method.name == "readRecords")
            check((args[0] as ReadRecordsRequest<*>).recordType == SleepSessionRecord::class)
            ReadRecordsResponse(records = listOf(session), pageToken = null)
        } as HealthConnectClient
        val source = HealthConnectIncrementalReader(
            provider, HealthConnectChangeTokenStore(File(folder.root, "changes")), { it }, zone,
        ).historySource()
        val type = historyTypes(setOf(HealthConnectReadSet.READ_SLEEP), HealthConnectFeatureSupport()).single()
        val cursor = HistoryCursor(start.toEpochMilli(), end.plusSeconds(1).toEpochMilli(), 0, 0, "qa")
        val batch = checkNotNull(source.read(type, cursor, limited = false)).batch
        check(batch.rawSleepSessions.single().originRecordId == id)
        val file = File(folder.root, "store")
        val port = System.getenv("HEARTH_QA_PORT")?.toInt()
        val public = if (port == null) "12".repeat(32) else requireNotNull(System.getenv("HEARTH_QA_PUBLIC"))
        LocalHealthConnectStore(file).apply {
            grantPendingAccountVaultUploadConsent(public)
            ingest(batch, end, public)
        }
        val reopened = LocalHealthConnectStore(file)
        check(reopened.sleepSessions().sleep.getValue(id).stages.size == 2)
        // The Rust integration test owns the listener and independently checks the raw row.
        if (port == null) return@runBlocking
        val client = VaultHealthUploadClient(
            base = "http://127.0.0.1:$port".toHttpUrl(), deviceId = "qa-hc",
            deviceToken = { requireNotNull(System.getenv("HEARTH_QA_DEVICE")) },
            localKeypair = E2eeKeypair.fromSecretHex(requireNotNull(System.getenv("HEARTH_QA_PHONE"))),
            vaultPublicKeyHex = public, allowDebugLoopbackHttp = true, zoneIdProvider = { zone },
        )
        val outcome = reopened.syncPendingToVault(public, end) { pending ->
            check(pending.rawSleepSessions.single().originRecordId == id)
            client.uploadHealthBatch(pending).also { check(it.getOrThrow().acceptedSleep == 1) }
        }.getOrThrow()
        check(outcome.uploadedRecordCount == 1)
        val again = LocalHealthConnectStore(file).syncPendingToVault(public, end) { error("replayed upload") }
        check(again.getOrThrow().uploadedRecordCount == 0)
        val date = LocalDate.parse("2027-01-01")
        val selected = client.fetchSleepDetail(date, date).getOrThrow().days.single().mainSleep
        check(selected?.endMs == end.toEpochMilli() && selected.stages.size == 2)
    }
}
