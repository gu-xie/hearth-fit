package app.hearthfit.android.ui.health

import app.hearthfit.android.HearthFitApplication
import app.hearthfit.core.Gym
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.File
import java.net.Socket
import org.junit.Test

/** Timed from request to SQLCipher publication. Only ephemeral public keys cross the bridge. */
class CanonicalPages {
    @Test fun measure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.hearthfit.android.replicatest")
        // A full database and the two gzip streams can trigger Android
        // cache eviction before instrumentation returns to the collector.
        // Remove previous outputs first so only this run can satisfy it.
        for (name in listOf("pull.json", "phases.json", "durable.json", "unchanged.json", "volume.json")) {
            val output = File(context.filesDir, name)
            check(!output.exists() || output.delete())
        }
        val port = InstrumentationRegistry.getArguments().getString("port")!!.toInt()
        val seed = InstrumentationRegistry.getArguments().getString("seedJournal") == "true"
        val app = context.applicationContext as HearthFitApplication
        if (seed) {
            check(InstrumentationRegistry.getArguments().getString("full") == "true")
            runBlocking { app.trainingSyncControllerFlow.filterNotNull().first() }
            check(app.vaultCredentialsStore.loadOrNull(includePaused = true) == null)
            app.phoneE2eeKeyStore.getOrCreateKeypair()
            app.onboardingStore.chooseOffline()
            app.onboardingStore.completeOnboarding()
            if (app.store.log.gym == null) {
                app.store.finishSetup(TrainingSetup(TrainingGoal.balanced, 3, 45, Gym.starters.first()))
            }
        }
        val files = if (seed) ReplicaFiles(app) else ReplicaFiles(object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = File(context.noBackupFilesDir, "canonical-pages")
        })
        Socket("127.0.0.1", port).use { socket ->
            val phone = E2eeKeypair.generate()
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = socket.getOutputStream()
            output.write(phone.publicHex().encodeToByteArray())
            val public = ByteArray(64).also(input::readFully).decodeToString()
            val codec = PulseBridgeE2eeV2Codec(phone, public, "synthetic")
            val credentials = VaultSyncCredentials(debugBaseUrl = "https://127.0.0.1:1",
                deviceId = "pages", accountVaultId = "synthetic", deviceToken = "fixture",
                vaultPublicKeyHex = public)
            val samples = mutableListOf<Long>()
            try {
                val full = InstrumentationRegistry.getArguments().getString("full") == "true"
                val profiles = mutableListOf<List<Long>>()
                for (i in if (full) 255..255 else 0..19) {
                    files.unlink()
                    val replica = CanonicalReplica(files.connect(credentials))
                    check(replica.position().cursor == null)
                    replica.db.query("SELECT count(*) FROM records").use { check(it.moveToFirst() && it.getLong(0) == 0L) }
                    var traffic = 0L
                    val start = SystemClock.elapsedRealtimeNanos()
                    val costs = LongArray(3)
                    var mark = start
                    fun split(index: Int) {
                        val now = SystemClock.elapsedRealtimeNanos()
                        costs[index] += now - mark
                        mark = now
                    }
                    val alloc = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")!!.toLong()
                    output.write(i)
                    do {
                        val length = input.readInt()
                        traffic += length + 4L
                        val sealed = ByteArray(length).also(input::readFully)
                        split(0)
                        val body = decodeCanonicalResponse(codec.open("GET", "/api/v1/sync/canonical/v1/snapshot", sealed))
                        split(1)
                        val position = replica.applyPage(replica.position(), body)
                        split(2)
                    } while (position.next != null)
                    val durable = SystemClock.elapsedRealtimeNanos()
                    samples.add(durable - start)
                    val bytes = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")!!.toLong() - alloc
                    println("COST $i ${Thread.currentThread().name} ${costs.toList()} $bytes")
                    profiles.add(costs.toList() + bytes)
                    files.close()
                    val restored = CanonicalReplica(files.connect(credentials))
                    check(restored.position().revision == 242L)
                    val expected = if (full) 4_800_002 else 18_002
                    restored.db.query("SELECT count(*),count(DISTINCT day) FROM records").use {
                        check(it.moveToFirst() && it.getInt(0) == expected && it.getInt(1) == (if (full) 24_000 else 90))
                    }
                    if (i == 0 || full) {
                        restored.db.query("""EXPLAIN QUERY PLAN SELECT id FROM records INDEXED BY by_day
                            WHERE kind='workout' AND day BETWEEN '2026-10-04' AND '2027-01-01'""").use {
                            check(it.moveToFirst() && it.getString(3).contains("by_day"))
                            println("Date plan ${it.getString(3)}")
                        }
                    }
                    if (full) {
                        File(context.filesDir, "pull.json").writeText(
                            """{"start_ns":$start,"durable_ns":$durable,"before":0,"after":$expected,"expected":$expected,"records":$expected,"bytes":$traffic}""")
                        if (InstrumentationRegistry.getArguments().getString("export") == "true") {
                            restored.exportVolume(context.filesDir)
                        }
                        fun changes(db: CanonicalReplica, op: Int): Long {
                            val request = db.position()
                            check(request.operation == "changes")
                            output.write(java.nio.ByteBuffer.allocate(9).put(op.toByte()).putLong(request.revision).array())
                            val packet = ByteArray(input.readInt()).also(input::readFully)
                            val body = codec.open("GET", "/api/v1/sync/canonical/v1/changes", packet)
                            check(db.applyPage(request, decodeCanonicalResponse(body)).next == null)
                            return packet.size + 13L
                        }
                        changes(restored, 253)
                        files.close()
                        val resumed = CanonicalReplica(files.connect(credentials))
                        val original = resumed.position()
                        val delta = changes(resumed, 254)
                        check(original == resumed.position())
                        resumed.db.query("SELECT total_changes(),count(*) FROM records").use {
                            check(it.moveToFirst() && it.getLong(0) == 0L && it.getInt(1) == expected)
                        }
                        File(context.filesDir, "unchanged.json").writeText(
                            """{"requests":1,"bytes":$delta,"changed":0,"records":$expected}""")
                    }
                }
                File(context.filesDir, "phases.json").writeText(profiles.toString())
                File(context.filesDir, "durable.json").writeText(samples.toString())
            } finally {
                files.close()
                if (!seed) files.unlink()
            }
            if (seed) app.vaultCredentialsStore.save(credentials)
        }
    }
}
