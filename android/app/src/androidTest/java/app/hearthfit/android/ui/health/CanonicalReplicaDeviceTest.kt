package app.hearthfit.android.ui.health

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.core.Gym
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingSetup
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Invoke each phase in a separate instrumentation process on the isolated debug package. */
class CanonicalReplicaDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext.applicationContext as HearthFitApplication
    private fun fixture(name: String) = runner.context.assets.open("canonical-v1/$name.json")
        .bufferedReader().use { Json.parseToJsonElement(it.readText()) }

    private fun verify(db: CanonicalReplica, stage: String) {
        val expected = fixture("expected").jsonObject.getValue(stage).jsonObject.getValue("screens").jsonObject
        val names = listOf("snapshot", "today", "week", "journal_30d", "journal_12m", "journal_all", "health", "muscles")
        for ((index, screen) in ReplicaScreen.entries.withIndex()) {
            val hash = db.screen(screen).sha256()
            assertEquals(expected.getValue(names[index]).jsonObject.getValue("sha256").jsonPrimitive.content, hash)
            if (index == 0) Log.i("ReplicaGate", "$stage $hash")
        }
    }

    @Test fun processBoundary(): Unit = runBlocking {
        assumeTrue(BuildConfig.DEBUG && app.packageName.endsWith(".replicatest"))
        val phase = InstrumentationRegistry.getArguments().getString("phase")
        assumeTrue(phase != null)
        app.trainingSyncControllerFlow.filterNotNull().first()
        val pid = File(app.noBackupFilesDir, "replica-test-pid")
        val dir = File(app.noBackupFilesDir, "hearthfit/replicas")
        val snapshot = fixture("snapshot").jsonArray.map { it.jsonObject.getValue("response").toString() }
        val changes = fixture("changes").jsonArray.map { it.jsonObject.getValue("response").toString() }
        if (phase == "first") {
            check(app.vaultCredentialsStore.loadOrNull(includePaused = true) == null)
            val credentials = VaultSyncCredentials(debugBaseUrl = "https://127.0.0.1:1",
                deviceId = "synthetic", accountVaultId = "synthetic", deviceToken = "synthetic",
                vaultPublicKeyHex = E2eeKeypair.generate().publicHex())
            app.phoneE2eeKeyStore.getOrCreateKeypair()
            app.onboardingStore.chooseOffline()
            app.onboardingStore.completeOnboarding()
            if (app.store.log.gym == null) {
                app.store.finishSetup(TrainingSetup(TrainingGoal.balanced, 3, 45, Gym.starters.first()))
            }
            val files = ReplicaFiles(app)
            val db = CanonicalReplica(files.connect(credentials))
            val pending = fixture("snapshot").jsonArray.last().jsonObject.getValue("response")
                .jsonObject.getValue("records").jsonArray.last().jsonObject.getValue("data").jsonObject
            db.enqueue("health_connect", "b", pending.getValue("start_ms").jsonPrimitive.long, pending.toString())
            db.applyPage(db.position(), snapshot.first())
            check(db.position().cursor == "snapshot1")
            app.vaultCredentialsStore.save(credentials)
            // Leave SQLCipher open. Process termination must not be needed to flush any checkpoint.
        } else {
            check(pid.readText() != Process.myPid().toString())
            val db = app.history.state.first { it.replica != null }.replica!!
            val requests = mutableListOf<String?>()
            when (phase) {
                "resume" -> {
                    assertEquals(1, db.pending().size)
                    db.pull {
                        requests.add(it.cursor)
                        check(it.cursor == "snapshot1")
                        snapshot.last()
                    }
                    verify(db, "snapshot")
                    assertTrue(db.pending().isEmpty())
                    db.applyPage(db.position(), changes.first())
                    verify(db, "snapshot")
                    assertEquals(listOf("snapshot1"), requests)
                }
                "finish" -> {
                    verify(db, "snapshot")
                    db.pull {
                        requests.add(it.cursor)
                        check(it.cursor == "changes1")
                        changes.last()
                    }
                    verify(db, "changes")
                    assertEquals(listOf("changes1"), requests)
                    assertEquals("w1", db.resolve("w2"))
                    assertEquals(120, db.detail("w1")!!.data.hr.mean_bpm)
                    val folder = dir.listFiles()!!.single()
                    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    assertNull(ks.getKey("hearthfit.replica.v1.${folder.name}", null).encoded)
                    folder.listFiles()!!.forEach {
                        val bytes = it.readBytes().decodeToString()
                        assertFalse(bytes.startsWith("SQLite format"))
                        assertFalse(bytes.contains("Pull / café"))
                        assertFalse(bytes.contains("checkpoint12"))
                    }
                }
                "history" -> {
                    val start = SystemClock.elapsedRealtime()
                    val home = requireNotNull(app.history.state.value.home)
                    assertEquals(8200, home.today.today?.steps)
                    val week = home.week
                    assertEquals(7, week.days.size)
                    assertEquals(1825, db.screen(ReplicaScreen.Health).days.size)
                    assertEquals(30, db.screen(ReplicaScreen.Journal30).workouts.size)
                    assertEquals(7, week.workouts.size)
                    assertEquals(1825, db.screen(ReplicaScreen.JournalAll).totals!!.count)
                    Log.i("ReplicaGate", "offline open + combined 7-day and all-time queries ms=" +
                        (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) +
                        " query_ms=" + (SystemClock.elapsedRealtime() - start))
                }
                "populate" -> populate(db, fixture("changes").jsonArray)
                "rotate" -> {
                    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    val original = requireNotNull(app.vaultCredentialsStore.loadOrNull())
                    var last = original
                    for (replacement in listOf(original.copy(deviceToken = "renewed"),
                            original.copy(accountVaultId = "other"))) {
                        app.configureVaultCredentials(replacement)
                        val fresh = app.history.state.first {
                            it.replica?.db?.path?.contains(replacement.replicaId) == true
                        }.replica!!
                        assertNull(fresh.position().cursor)
                        assertTrue(fresh.pending().isEmpty())
                        assertTrue(fresh.screen(ReplicaScreen.Snapshot).rows.isEmpty())
                        assertFalse(File(dir, last.replicaId).exists())
                        assertFalse(ks.containsAlias("hearthfit.replica.v1.${last.replicaId}"))
                        last = replacement
                    }
                }
                "unlink" -> {
                    val name = dir.listFiles()!!.single().name
                    app.configureVaultCredentials(null)
                    app.history.state.first { !it.paired }
                    app.trainingSyncControllerFlow.first { it?.isConfigured == false }
                    assertTrue(dir.listFiles().isNullOrEmpty())
                    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    assertFalse(ks.containsAlias("hearthfit.replica.v1.$name"))
                }
                else -> error("Unknown test phase")
            }
            Log.i("ReplicaGate", "$phase completed in a new process, pages requested=${requests.size}")
        }
        pid.writeText(Process.myPid().toString())
        if (phase in listOf("first", "resume") &&
            InstrumentationRegistry.getArguments().getString("killAfterCommit") == "yes") {
            Log.i("ReplicaGate", "Killing after $phase commit")
            Process.killProcess(Process.myPid())
        }
    }

    private suspend fun populate(db: CanonicalReplica, pages: JsonArray) {
        val rows = pages.flatMap { it.jsonObject.getValue("response").jsonObject.getValue("records").jsonArray }
            .map { it.jsonObject }
        val zone = ZoneId.of("America/Chicago")
        val today = Instant.now().atZone(zone).toLocalDate()
        val first = today.minusDays(1824)
        val workout = rows.first { it.getValue("id").jsonPrimitive.content == "w1" }.getValue("data").jsonObject
        val header = """{"version":1,"revision":13,"reporting_time_zone":"America/Chicago","""
        val phone = E2eeKeypair.generate()
        val vault = E2eeKeypair.generate()
        val sender = PulseBridgeE2eeV2Codec(vault, phone.publicHex(), "synthetic")
        val receiver = PulseBridgeE2eeV2Codec(phone, vault.publicHex(), "synthetic")
        var bytes = 0L
        fun exchange(operation: String, body: String): String {
            val path = "/api/v1/sync/canonical/v1/$operation"
            val envelope = sender.seal("GET", path, body.encodeToByteArray())
            bytes += envelope.size
            return receiver.open("GET", path, envelope).decodeToString()
        }
        fun deliver(body: String) {
            db.applyPage(db.position(), exchange("snapshot", body))
        }
        db.resetTransfer(db.position(), expired = true)
        (0..1824).chunked(100).forEach { indexes ->
            val records = indexes.joinToString(",") { n ->
                val date = first.plusDays(n.toLong())
                val day = V1Day(date.toString(), 8200, null, null, null, null, null, null, null,
                    50200, listOf(V1Day.Effort(date.toString(), 7)),
                    mapOf("apple_health" to 1, "hearth_fit" to 1, "health_connect" to 1))
                """{"kind":"day","id":"$date","revision":13,"data":${Json.encodeToString(V1Day.serializer(), day)},"replaced_by":null}"""
            }
            deliver(header + """"records":[$records],"next_cursor":"day-${indexes.last()}","changes_cursor":null}""")
        }
        val sources = """{"kind":"sources","id":"all","revision":13,"data":{"source_counts":{"apple_health":1825,"hearth_fit":1825,"health_connect":1825}},"replaced_by":null}"""
        val current = """{"kind":"today","id":"today","revision":13,"data":{"date":"$today","sleep":null,"readiness":null,"message":"No sleep recorded last night","steps":8200,"strain_milli":50200},"replaced_by":null}"""
        deliver(header + """"records":[$sources,$current],"next_cursor":"first","changes_cursor":null}""")
        (0..1824).chunked(100).forEach { indexes ->
            val records = indexes.joinToString(",") { n ->
                val date = first.plusDays(n.toLong())
                val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val data = JsonObject(workout + mapOf(
                    "date" to JsonPrimitive(date.toString()), "start_ms" to JsonPrimitive(start),
                    "end_ms" to JsonPrimitive(start + 1800000),
                    "sources" to JsonArray(workout.getValue("sources").jsonArray.map {
                        JsonObject(it.jsonObject + ("origin_record_id" to JsonPrimitive("run-$n")))
                    }),
                ))
                """{"kind":"workout","id":"$date","revision":13,"data":$data,"replaced_by":null}"""
            }
            val cursor = if (indexes.last() == 1824) """"next_cursor":null,"changes_cursor":"end""""
                else """"next_cursor":"${indexes.last()}","changes_cursor":null"""
            deliver(header + """"records":[$records],$cursor}""")
        }
        val full = bytes
        fun writes() = db.db.query("SELECT total_changes()").use {
            check(it.moveToFirst())
            it.getLong(0)
        }
        val before = writes()
        db.pull {
            check(it.operation == "changes" && it.cursor == "end")
            exchange("changes", header + """"records":[],"next_cursor":null,"changes_cursor":"end"}""")
        }
        check(writes() == before)
        val delta = bytes - full
        check(delta * 100 < full)
        Log.i("ReplicaGate", "Encrypted response bytes snapshot=$full unchanged=$delta")
    }
}
