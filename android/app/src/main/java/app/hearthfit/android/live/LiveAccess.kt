package app.hearthfit.android.live

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.hearthfit.core.LiveError
import app.hearthfit.core.LiveException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM storage for the user's personal
 * Gemini API key in a private, non-backed-up local file.
 *
 * A personal key never enters app configuration, preferences, workout files,
 * or exported backups. Look up only metadata until the user taps Start.
 */
class LiveAccess(
    context: Context,
    account: String = DEFAULT_ACCOUNT,
) {
    private val appContext = context.applicationContext
    private val safeAccount = sanitizeAccount(account)
    private val keyAlias = "$KEY_ALIAS_PREFIX$safeAccount"
    private val storageFile = File(appContext.noBackupFilesDir, "$FILE_PREFIX$safeAccount$FILE_SUFFIX")
    private val lock = Any()

    private val _configured = MutableStateFlow(false)
    val configuredFlow: StateFlow<Boolean> = _configured.asStateFlow()
    val configured: Boolean get() = _configured.value

    init {
        refresh()
    }

    fun refresh() {
        synchronized(lock) {
            val present = storageFile.isFile &&
                storageFile.length() > HEADER_BYTES + GCM_TAG_BYTES &&
                hasKeystoreEntry()
            _configured.value = present
        }
    }

    fun save(raw: String): Boolean {
        val key = raw.trim()
        val plaintext = key.toByteArray(Charsets.UTF_8)
        try {
            if (plaintext.size !in MIN_KEY_BYTES..MAX_KEY_BYTES) return false
            if (!plaintext.all { byte -> (byte.toInt() and 0xFF) in 33..126 }) return false

            synchronized(lock) {
                val secretKey = getOrCreateKey() ?: return false
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                val iv = cipher.iv
                if (iv == null || iv.size !in MIN_IV_BYTES..MAX_IV_BYTES) return false
                val ciphertext = cipher.doFinal(plaintext)

                val payload = ByteArray(HEADER_BYTES + iv.size + ciphertext.size)
                payload[0] = FORMAT_VERSION
                payload[1] = iv.size.toByte()
                System.arraycopy(iv, 0, payload, HEADER_BYTES, iv.size)
                System.arraycopy(ciphertext, 0, payload, HEADER_BYTES + iv.size, ciphertext.size)

                writeAtomically(payload)
                _configured.value = true
                return true
            }
        } catch (_: Throwable) {
            return false
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    /**
     * Decrypts the stored key in memory on demand.
     * The only caller is the authenticated, fixed-host [GeminiSocket].
     */
    fun credential(): String {
        synchronized(lock) {
            var plaintext: ByteArray? = null
            try {
                if (!storageFile.isFile) throw LiveException(LiveError.locked)
                val payload = storageFile.readBytes()
                if (payload.size <= HEADER_BYTES + MIN_IV_BYTES + GCM_TAG_BYTES) {
                    throw LiveException(LiveError.locked)
                }
                if (payload[0] != FORMAT_VERSION) {
                    throw LiveException(LiveError.locked)
                }
                val ivLength = payload[1].toInt() and 0xFF
                if (ivLength !in MIN_IV_BYTES..MAX_IV_BYTES ||
                    payload.size <= HEADER_BYTES + ivLength + GCM_TAG_BYTES
                ) {
                    throw LiveException(LiveError.locked)
                }
                val iv = payload.copyOfRange(HEADER_BYTES, HEADER_BYTES + ivLength)
                val ciphertext = payload.copyOfRange(HEADER_BYTES + ivLength, payload.size)

                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val secretKey = keyStore.getKey(keyAlias, null) as? SecretKey
                    ?: throw LiveException(LiveError.locked)

                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                plaintext = cipher.doFinal(ciphertext)
                val value = String(plaintext, Charsets.UTF_8)
                if (value.isEmpty()) throw LiveException(LiveError.locked)
                return value
            } catch (e: LiveException) {
                throw e
            } catch (_: Throwable) {
                throw LiveException(LiveError.locked)
            } finally {
                plaintext?.let { Arrays.fill(it, 0.toByte()) }
            }
        }
    }

    fun forget(): Boolean {
        synchronized(lock) {
            val fileRemoved = wipeAndDelete(storageFile)
            val aliasRemoved = deleteKeystoreEntry(keyAlias)
            _configured.value = false
            return fileRemoved && aliasRemoved
        }
    }

    private fun hasKeystoreEntry(): Boolean = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.containsAlias(keyAlias)
    }.getOrDefault(false)

    private fun getOrCreateKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            generateKey(unlockedDeviceRequired = true)?.let { return it }
        }
        return generateKey(unlockedDeviceRequired = false)
    }

    private fun generateKey(unlockedDeviceRequired: Boolean): SecretKey? = runCatching {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_BITS)
            .setRandomizedEncryptionRequired(true)

        if (unlockedDeviceRequired && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(true)
        }
        keyGenerator.init(builder.build())
        keyGenerator.generateKey()
    }.getOrNull()

    private fun writeAtomically(payload: ByteArray) {
        val dir = storageFile.parentFile ?: appContext.noBackupFilesDir
        if (!dir.exists()) dir.mkdirs()
        val tempFile = File.createTempFile(".hearthfit-live-", ".tmp", dir)
        try {
            tempFile.setReadable(false, false)
            tempFile.setWritable(false, false)
            tempFile.setReadable(true, true)
            tempFile.setWritable(true, true)
            FileOutputStream(tempFile).use { stream ->
                stream.write(payload)
                stream.flush()
                stream.fd.sync()
            }
            if (!tempFile.renameTo(storageFile)) {
                tempFile.copyTo(storageFile, overwrite = true)
                storageFile.setReadable(false, false)
                storageFile.setWritable(false, false)
                storageFile.setReadable(true, true)
                storageFile.setWritable(true, true)
                wipeAndDelete(tempFile)
            }
        } catch (t: Throwable) {
            wipeAndDelete(tempFile)
            throw t
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AES_KEY_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
        private const val FORMAT_VERSION: Byte = 1
        private const val HEADER_BYTES = 2
        private const val MIN_IV_BYTES = 12
        private const val MAX_IV_BYTES = 16
        private const val MIN_KEY_BYTES = 20
        private const val MAX_KEY_BYTES = 512

        const val DEFAULT_ACCOUNT = "personal"
        private const val KEY_ALIAS_PREFIX = "app.hearthfit.android.gemini-live."
        private const val FILE_PREFIX = "hearthfit-live-key-"
        private const val FILE_SUFFIX = ".enc"

        private fun sanitizeAccount(account: String): String {
            val cleaned = account.replace(Regex("[^A-Za-z0-9_-]"), "")
            return cleaned.ifEmpty { DEFAULT_ACCOUNT }.take(64)
        }

        private fun wipeAndDelete(file: File): Boolean {
            if (!file.exists()) return true
            runCatching {
                val length = file.length().coerceIn(0L, 64L * 1024L).toInt()
                if (length > 0) {
                    FileOutputStream(file).use { stream ->
                        stream.write(ByteArray(length))
                        stream.flush()
                        stream.fd.sync()
                    }
                }
            }
            return file.delete() || !file.exists()
        }

        private fun deleteKeystoreEntry(alias: String): Boolean = runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
            true
        }.getOrDefault(false)

        /**
         * Removes all locally stored Gemini API keys and AndroidKeyStore aliases.
         * Invoked when the user triggers "Reset local data".
         */
        fun clearAll(context: Context) {
            val dir = context.applicationContext.noBackupFilesDir
            dir.listFiles { file ->
                file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
            }?.forEach { wipeAndDelete(it) }

            runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val aliases = keyStore.aliases().toList()
                for (alias in aliases) {
                    if (alias.startsWith(KEY_ALIAS_PREFIX)) {
                        keyStore.deleteEntry(alias)
                    }
                }
            }
        }
    }
}
