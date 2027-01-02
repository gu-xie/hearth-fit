package app.hearthfit.android.ui.health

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
        val port = InstrumentationRegistry.getArguments().getString("port")!!.toInt()
        val files = ReplicaFiles(object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = File(context.noBackupFilesDir, "canonical-pages")
        })
        Socket("127.0.0.1", port).use { socket ->
            val phone = E2eeKeypair.generate()
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = socket.getOutputStream()
            output.write(phone.publicHex().encodeToByteArray())
            val public = ByteArray(64).also(input::readFully).decodeToString()
            val codec = PulseBridgeE2eeV2Codec(phone, public, "synthetic")
            val credentials = VaultSyncCredentials(deviceId = "pages", deviceToken = "fixture",
                vaultPublicKeyHex = public)
            val samples = mutableListOf<Long>()
            try {
                repeat(20) { i ->
                    files.unlink()
                    val replica = CanonicalReplica(files.connect(credentials))
                    check(replica.position().cursor == null)
                    val start = SystemClock.elapsedRealtimeNanos()
                    output.write(i)
                    do {
                        val length = input.readInt()
                        val sealed = ByteArray(length).also(input::readFully)
                        val body = codec.open("GET", "/api/v1/sync/canonical/v1/snapshot", sealed)
                        val position = replica.applyPage(replica.position(), body.decodeToString())
                    } while (position.next != null)
                    samples.add(SystemClock.elapsedRealtimeNanos() - start)
                    files.close()
                    val restored = CanonicalReplica(files.connect(credentials))
                    check(restored.position().revision == 242L)
                    restored.db.query("SELECT count(*),count(DISTINCT day) FROM records").use {
                        check(it.moveToFirst() && it.getInt(0) == 18002 && it.getInt(1) == 90)
                    }
                }
                File(context.cacheDir, "durable.json").writeText(samples.toString())
            } finally {
                files.unlink()
            }
        }
    }
}
