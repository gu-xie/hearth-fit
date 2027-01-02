package app.hearthfit.android.ui.health

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import net.zetetic.database.sqlcipher.SQLiteDatabase

// The vault rotates the token on re-pair even if both public keys and the
// device ID are reused. Bind the envelope to that generation without storing
// any credential in a filename, alias or log.
internal val VaultSyncCredentials.replicaId: String
    get() {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf("replica-v1", accountVaultId.orEmpty(), queueIdentity, deviceToken)) {
            val bytes = field.encodeToByteArray()
            digest.update(bytes.size.toString().encodeToByteArray())
            digest.update(':'.code.toByte())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

/** A pairing owns a directory, its SQLCipher journal and a unique Keystore wrapping key.
 * Only an opaque digest appears in the filesystem or Keystore. Never replace a missing
 * envelope for an existing database or let a failed open delete the user's outbox.
 */
internal class ReplicaFiles(context: Context) {
    private val root = File(context.noBackupFilesDir, "hearthfit/replicas")
    private var open: Pair<String, Handle>? = null

    private class Handle(val database: SupportSQLiteDatabase, private val key: ByteArray) : Closeable {
        override fun close() {
            try {
                database.close()
            } finally {
                key.fill(0)
            }
        }
    }

    private fun wrapper(id: String) = AndroidKeystoreAesGcmBackend("hearthfit.replica.v1.$id")

    @Synchronized
    fun close() {
        open?.second?.close()
        open = null
    }

    @Synchronized
    fun unlink() {
        close()
        destroyExcept(null)
    }

    private fun destroyExcept(keep: String?) {
        root.listFiles()?.forEach { directory ->
            if (directory.name != keep) {
                wrapper(directory.name).deleteKey()
                check(directory.deleteRecursively()) { "Could not remove unlinked replica" }
            }
        }
    }

    @Synchronized
    fun connect(credentials: VaultSyncCredentials): SupportSQLiteDatabase {
        require(credentials.isValid)
        val id = credentials.replicaId
        val aad = id.encodeToByteArray()
        open?.let { (owner, handle) ->
            if (owner == id) return handle.database
            close()
        }
        destroyExcept(id)
        System.loadLibrary("sqlcipher")
        val directory = File(root, id)
        val envelope = File(directory, "key.bin")
        val file = File(directory, "canonical.db")
        val backend = wrapper(id)
        val secret = if (envelope.exists()) {
            backend.decrypt(envelope.readBytes(), aad)
        } else {
            check(!file.exists()) { "Missing replica key" }
            ByteArray(32).also {
                SecureRandom().nextBytes(it)
                writeAtomicOwnerOnly(envelope, backend.encrypt(it, aad))
            }
        }
        // SQLCipher raw key syntax. The key is uniform random data, never a password.
        // The driver retains the byte[] for future connections until the pool closes.
        val key = try {
            require(secret.size == 32)
            val hex = "0123456789abcdef"
            ByteArray(67).apply {
                this[0] = 120
                this[1] = 39
                secret.forEachIndexed { i, byte ->
                    this[2 + i * 2] = hex[(byte.toInt() and 255) ushr 4].code.toByte()
                    this[3 + i * 2] = hex[byte.toInt() and 15].code.toByte()
                }
                this[66] = 39
            }
        } finally {
            secret.fill(0)
        }
        try {
            val db = SQLiteDatabase.openDatabase(
                file.absolutePath, key, null, SQLiteDatabase.CREATE_IF_NECESSARY,
                { _, error -> throw error }, null,
            )
            open = id to Handle(db, key)
            return db
        } catch (error: Throwable) {
            key.fill(0)
            throw error
        }
    }
}
