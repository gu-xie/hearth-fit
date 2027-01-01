package app.hearthfit.android.ui.health

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val DEFAULT_PHONE_E2EE_KEY_ALIAS = "hearthfit_phone_e2ee_v2_kek"
private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
private const val SEALED_BLOB_VERSION: Byte = 0x01
private const val GCM_IV_BYTES = 12
private const val GCM_TAG_BITS = 128
private const val GCM_TAG_BYTES = 16
private const val X25519_SEED_BYTES = 32
private const val KEYSTORE_AAD_PURPOSE = "hearthfit-phone-e2ee-v2-x25519-seed"

/**
 * Hardware-backed AEAD key-wrapping backend used by [PhoneE2eeKeyStore] to wrap the
 * 32-byte X25519 static private key seed without exposing raw key material in app storage.
 */
internal interface KeystoreAeadBackend {
    fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray
    fun decrypt(sealed: ByteArray, aad: ByteArray): ByteArray
    fun deleteKey()
}

/**
 * Production Android Keystore AES-256-GCM envelope backend.
 *
 * The 256-bit AES KEK is generated non-exportably inside `AndroidKeyStore`
 * (preferring StrongBox on API 28+ with automatic fallback to TEE-backed Keystore).
 * Sealed wire format: `version(1 byte = 0x01) || iv(12 bytes) || ciphertext_with_16byte_gcm_tag`.
 */
internal class AndroidKeystoreAesGcmBackend(
    val alias: String = DEFAULT_PHONE_E2EE_KEY_ALIAS,
) : KeystoreAeadBackend {
    init {
        require(alias.isNotBlank()) { "AndroidKeyStore alias must not be blank" }
    }

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        cipher.updateAAD(aad)
        val ciphertextWithTag = cipher.doFinal(plaintext)
        val iv = cipher.iv
            ?: throw GeneralSecurityException("AndroidKeyStore AES-GCM cipher did not produce an IV")
        if (iv.size != GCM_IV_BYTES) {
            throw GeneralSecurityException("Unexpected AES-GCM IV length: ${iv.size}")
        }
        val out = ByteArray(1 + GCM_IV_BYTES + ciphertextWithTag.size)
        out[0] = SEALED_BLOB_VERSION
        System.arraycopy(iv, 0, out, 1, GCM_IV_BYTES)
        System.arraycopy(ciphertextWithTag, 0, out, 1 + GCM_IV_BYTES, ciphertextWithTag.size)
        return out
    }

    override fun decrypt(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < 1 + GCM_IV_BYTES + GCM_TAG_BYTES) {
            throw GeneralSecurityException("Encrypted key blob is truncated (${sealed.size} bytes)")
        }
        if (sealed[0] != SEALED_BLOB_VERSION) {
            throw GeneralSecurityException("Unsupported encrypted key blob version: ${sealed[0]}")
        }
        val secretKey = loadExistingSecretKey()
        val iv = sealed.copyOfRange(1, 1 + GCM_IV_BYTES)
        val ciphertextWithTag = sealed.copyOfRange(1 + GCM_IV_BYTES, sealed.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertextWithTag)
    }

    override fun deleteKey() {
        val ks = loadKeyStore()
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
    }

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }

    private fun loadExistingSecretKey(): SecretKey {
        val ks = loadKeyStore()
        if (!ks.containsAlias(alias)) {
            throw GeneralSecurityException("Missing AndroidKeyStore KEK for alias '$alias'")
        }
        return ks.getKey(alias, null) as? SecretKey
            ?: throw GeneralSecurityException("AndroidKeyStore entry '$alias' is not a SecretKey")
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = loadKeyStore()
        if (ks.containsAlias(alias)) {
            return ks.getKey(alias, null) as? SecretKey
                ?: throw GeneralSecurityException("AndroidKeyStore entry '$alias' is not a SecretKey")
        }
        return generateSecretKey()
    }

    private fun generateSecretKey(): SecretKey {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateWithSpec(strongBox = true)
            } catch (ex: StrongBoxUnavailableException) {
                // Fall back cleanly to TEE-backed AndroidKeyStore.
            } catch (ex: ProviderException) {
                if (ex.cause !is StrongBoxUnavailableException) {
                    throw ex
                }
            }
        }
        return generateWithSpec(strongBox = false)
    }

    private fun generateWithSpec(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)

        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }

        generator.init(builder.build())
        return generator.generateKey()
    }
}

/**
 * Hardware-backed storage for the phone's static X25519 E2EE keypair.
 *
 * Security invariants:
 * - Never writes raw private keys or hex secrets to SharedPreferences or plain files.
 * - Wraps only the 32-byte X25519 private seed via a non-exportable AndroidKeyStore AES-256-GCM KEK.
 * - Stores the wrapped blob in `context.noBackupFilesDir` with owner-only `0600` permissions via atomic rename.
 * - Fails closed on any corruption, tampering, wrong AAD, or missing KEK — never silently regenerates over an existing blob.
 */
internal class PhoneE2eeKeyStore(
    val storageFile: File,
    private val backend: KeystoreAeadBackend,
    private val aadContext: String = DEFAULT_PHONE_E2EE_KEY_ALIAS,
) {
    constructor(
        context: Context,
        alias: String = DEFAULT_PHONE_E2EE_KEY_ALIAS,
    ) : this(
        storageFile = defaultStorageFile(context, alias),
        backend = AndroidKeystoreAesGcmBackend(alias),
        aadContext = alias,
    )

    init {
        require(aadContext.isNotBlank()) { "Keystore AAD context must not be blank" }
    }

    private val lock = Any()
    private val aadBytes: ByteArray = "$KEYSTORE_AAD_PURPOSE:$aadContext".toByteArray(Charsets.UTF_8)

    fun getOrCreateKeypair(): E2eeKeypair = synchronized(lock) {
        if (storageFile.exists()) {
            return readAndDecryptLocked()
        }
        val generated = E2eeKeypair.generate()
        val rawSecret = generated.copySecretBytes()
        try {
            val sealed = backend.encrypt(rawSecret, aadBytes)
            writeAtomicOwnerOnly(storageFile, sealed)
            generated
        } catch (ex: Throwable) {
            generated.destroy()
            throw ex
        } finally {
            Arrays.fill(rawSecret, 0.toByte())
        }
    }

    fun loadKeypairOrNull(): E2eeKeypair? = synchronized(lock) {
        if (!storageFile.exists()) {
            return null
        }
        readAndDecryptLocked()
    }

    fun publicKeyHex(): String {
        val kp = getOrCreateKeypair()
        return try {
            kp.publicHex()
        } finally {
            kp.destroy()
        }
    }

    fun deleteKeypair() = synchronized(lock) {
        var failure: Throwable? = null
        if (storageFile.exists() && !storageFile.delete()) {
            failure = IllegalStateException("Failed to delete encrypted E2EE key blob: ${storageFile.name}")
        }
        runCatching { backend.deleteKey() }.onFailure { err ->
            if (failure == null) failure = err else failure!!.addSuppressed(err)
        }
        failure?.let { throw it }
    }

    private fun readAndDecryptLocked(): E2eeKeypair {
        val blob = storageFile.readBytes()
        if (blob.isEmpty()) {
            throw GeneralSecurityException("Encrypted E2EE key blob is empty")
        }
        val plaintext = backend.decrypt(blob, aadBytes)
        return try {
            if (plaintext.size != X25519_SEED_BYTES) {
                throw GeneralSecurityException(
                    "Decrypted X25519 seed must be $X25519_SEED_BYTES bytes, got ${plaintext.size}",
                )
            }
            E2eeKeypair.fromSecretBytes(plaintext)
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    companion object {
        internal fun defaultStorageFile(context: Context, alias: String): File {
            val fileName = if (alias == DEFAULT_PHONE_E2EE_KEY_ALIAS) {
                "phone_e2ee_v2_seed.bin"
            } else {
                val safe = alias.replace(Regex("[^A-Za-z0-9_-]"), "_")
                "phone_e2ee_v2_seed_$safe.bin"
            }
            return File(context.noBackupFilesDir, fileName)
        }
    }
}

internal fun writeAtomicOwnerOnly(target: File, data: ByteArray) {
    val parent = target.parentFile
        ?: throw IllegalArgumentException("Storage file must have a parent directory: $target")
    if (!parent.exists()) {
        parent.mkdirs()
    }
    val temp = File.createTempFile("e2ee_seed_", ".tmp", parent)
    try {
        setOwnerOnlyPermissions(temp)
        FileOutputStream(temp).use { fos ->
            fos.write(data)
            fos.fd.sync()
        }
        setOwnerOnlyPermissions(temp)
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
        setOwnerOnlyPermissions(target)
    } finally {
        if (temp.exists()) {
            temp.delete()
        }
    }
}

private fun setOwnerOnlyPermissions(file: File) {
    val posixApplied = runCatching {
        Files.setPosixFilePermissions(
            file.toPath(),
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
        )
    }.isSuccess
    if (!posixApplied) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }
}
