package app.hearthfit.android.ui.health

import android.os.Process
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test

/** A separate process per boundary. Arm only the transaction for the requested page. */
class CanonicalFaults {
    @Test fun boundary(): Unit = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        check(context.packageName == "app.hearthfit.android.replicatest")
        val phase = requireNotNull(InstrumentationRegistry.getArguments().getString("boundary"))
        val (index, fault) = phase.split("-")
        val i = index.toInt()
        // The unpaired application legitimately erases its own replicas on startup.
        // Keep this synthetic pairing in the test sandbox across process deaths.
        val files = ReplicaFiles(object : android.content.ContextWrapper(context) {
            override fun getNoBackupFilesDir() = File(context.noBackupFilesDir, "canonical-test")
        })
        if (i == 0 && fault == "before") files.unlink()
        val credentials = VaultSyncCredentials(deviceId = "fault", deviceToken = "fixture",
            vaultPublicKeyHex = "74".repeat(32))
        val handle = files.connect(credentials)
        val marker = File(context.cacheDir, "boundary")
        fun die() {
            marker.writeText(phase)
            Process.killProcess(Process.myPid())
            error("process survived")
        }
        var armed = false
        val replica = CanonicalReplica(object : SupportSQLiteDatabase by handle {
            override fun setTransactionSuccessful() {
                if (armed && fault == "before") die()
                handle.setTransactionSuccessful()
            }
        })
        fun pages(name: String) = runner.context.assets.open("canonical-v1/$name.json")
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonArray }
        val pages = pages("snapshot") + pages("changes")
        val request = replica.position()
        check(request.revision == listOf(0L, 0L, 10L, 10L, 12L)[i])
        if (i == pages.size) {
            check(request.cursor == "checkpoint12")
            check(replica.pending().isEmpty())
            check(replica.screen(ReplicaScreen.JournalAll).workouts.single().id == "w1")
            check(replica.screen(ReplicaScreen.Snapshot).sha256() ==
                "0c538cb3322547cb49a93385723f47a176789f21d8f84b81ebdb9b2cfc762879")
            files.unlink()
            return@runBlocking
        }
        val exchange = pages[i].jsonObject
        check(request.cursor == exchange.getValue("cursor").jsonPrimitive.contentOrNull)
        check(replica.screen(ReplicaScreen.JournalAll).rows.size == if (i < 2) 0 else 2)
        if (i == 1 && fault == "before") {
            val local = pages[1].jsonObject.getValue("response").jsonObject.getValue("records")
                .jsonArray.last().jsonObject.getValue("data").jsonObject
            replica.enqueue("health_connect", "b", local.getValue("start_ms").jsonPrimitive.long, local.toString())
        }
        check(replica.screen(ReplicaScreen.JournalAll).pending.size == if (i == 1) 1 else 0)
        val lost = runCatching { replica.pull { check(it == request); throw IOException("offline") } }
        check(lost.exceptionOrNull() is IOException && replica.position() == request)
        armed = true
        replica.applyPage(request, exchange.getValue("response").toString())
        check(fault == "after")
        die()
    }
}
