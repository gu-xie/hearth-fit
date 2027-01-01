package app.hearthfit.android.account

import android.content.Context
import app.hearthfit.android.ui.health.AndroidKeystoreAesGcmBackend
import app.hearthfit.android.ui.health.KeystoreAeadBackend
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.GeneralSecurityException
import java.util.Arrays
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val DEFAULT_ACCOUNT_SESSION_KEY_ALIAS = "hearthfit_account_session_kek"
private const val SESSION_AAD_PREFIX = "hearthfit-account-session-v1"
private const val PENDING_AUTH_AAD_PREFIX = "hearthfit-pending-mobile-auth-v1"

private val accountStoreJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Hardware-backed Android Keystore persistence for the phone's Hearth Fit account
 * bearer session (`hfs_...`) and transient PKCE/state auth requests (spec §8.2 step 4).
 *
 * Security invariants:
 * - Never writes raw session tokens or PKCE verifiers in plaintext to disk or SharedPreferences.
 * - Wraps serialized secrets with a non-exportable AndroidKeyStore AES-256-GCM KEK.
 * - Stores wrapped blobs in `noBackupFilesDir` with `0600` owner-only permissions via atomic rename.
 * - Fails closed on tampering, wrong AAD, or missing KEK.
 */
internal class AccountSessionStore(
    val sessionFile: File,
    val pendingAuthFile: File,
    val deviceIdFile: File,
    private val backend: KeystoreAeadBackend,
    private val aadContext: String = DEFAULT_ACCOUNT_SESSION_KEY_ALIAS,
) {
    constructor(
        context: Context,
        alias: String = DEFAULT_ACCOUNT_SESSION_KEY_ALIAS,
    ) : this(
        sessionFile = File(context.noBackupFilesDir, "hearthfit/account-session-v1.bin"),
        pendingAuthFile = File(context.noBackupFilesDir, "hearthfit/account-pending-auth-v1.bin"),
        deviceIdFile = File(context.noBackupFilesDir, "hearthfit/device-id-v1.txt"),
        backend = AndroidKeystoreAesGcmBackend(alias),
        aadContext = alias,
    )

    init {
        require(aadContext.isNotBlank()) { "AccountSessionStore AAD context must not be blank" }
    }

    private val lock = Any()
    private val sessionAad = "$SESSION_AAD_PREFIX:$aadContext".toByteArray(StandardCharsets.UTF_8)
    private val pendingAuthAad = "$PENDING_AUTH_AAD_PREFIX:$aadContext".toByteArray(StandardCharsets.UTF_8)

    fun loadSessionOrNull(): StoredAccountSession? = synchronized(lock) {
        if (!sessionFile.exists()) return null
        val blob = sessionFile.readBytes()
        if (blob.isEmpty()) {
            throw GeneralSecurityException("Encrypted account session blob is empty")
        }
        val plaintext = backend.decrypt(blob, sessionAad)
        try {
            val decoded = accountStoreJson.decodeFromString<StoredAccountSession>(
                plaintext.toString(StandardCharsets.UTF_8),
            )
            if (decoded.sessionToken.isBlank() || decoded.user.googleSub.isBlank()) {
                throw GeneralSecurityException("Stored account session is incomplete")
            }
            decoded
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    fun saveSession(session: StoredAccountSession) = synchronized(lock) {
        require(session.sessionToken.isNotBlank()) { "sessionToken must not be blank" }
        val plaintext = accountStoreJson.encodeToString(session).toByteArray(StandardCharsets.UTF_8)
        try {
            val sealed = backend.encrypt(plaintext, sessionAad)
            writeAtomicOwnerOnly(sessionFile, sealed)
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    fun clearSession() = synchronized(lock) {
        if (sessionFile.exists()) {
            sessionFile.delete()
        }
    }

    // This non-secret marker intentionally survives account/session removal.
    // A fresh login alone must never silently undo remote device revocation.
    private val reconnectFile = File(sessionFile.parentFile, "account-reconnect-required")
    val requiresReconnect: Boolean get() = reconnectFile.exists()

    fun requireReconnect() = synchronized(lock) {
        writeAtomicOwnerOnly(reconnectFile, byteArrayOf(1))
    }

    fun allowReconnect(): Boolean = synchronized(lock) {
        !requiresReconnect || reconnectFile.delete()
    }

    fun savePendingAuth(request: PendingMobileAuthRequest) = synchronized(lock) {
        val plaintext = accountStoreJson.encodeToString(request).toByteArray(StandardCharsets.UTF_8)
        try {
            val sealed = backend.encrypt(plaintext, pendingAuthAad)
            writeAtomicOwnerOnly(pendingAuthFile, sealed)
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    fun loadPendingAuthOrNull(): PendingMobileAuthRequest? = synchronized(lock) {
        if (!pendingAuthFile.exists()) return null
        val blob = runCatching { pendingAuthFile.readBytes() }.getOrNull() ?: return null
        if (blob.isEmpty()) return null
        val plaintext = runCatching { backend.decrypt(blob, pendingAuthAad) }.getOrNull() ?: return null
        try {
            runCatching {
                accountStoreJson.decodeFromString<PendingMobileAuthRequest>(
                    plaintext.toString(StandardCharsets.UTF_8),
                )
            }.getOrNull()
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    fun clearPendingAuth() = synchronized(lock) {
        if (pendingAuthFile.exists()) {
            pendingAuthFile.delete()
        }
    }

    /**
     * Returns a stable device ID for this phone. If the phone is already paired via manual
     * pairing, [existingPairedDeviceId] takes precedence and is persisted so upgrades never
     * create a duplicate device identity (spec §13 criterion 10).
     */
    fun getOrCreateDeviceId(existingPairedDeviceId: String? = null): String = synchronized(lock) {
        val existing = existingPairedDeviceId?.trim()?.takeIf { it.isNotEmpty() }
        if (existing != null) {
            runCatching {
                writeAtomicOwnerOnly(deviceIdFile, existing.toByteArray(StandardCharsets.UTF_8))
            }
            return existing
        }
        if (deviceIdFile.exists()) {
            val stored = runCatching {
                deviceIdFile.readText(StandardCharsets.UTF_8).trim()
            }.getOrNull()
            if (!stored.isNullOrEmpty()) {
                return stored
            }
        }
        val generated = "android-${UUID.randomUUID()}"
        writeAtomicOwnerOnly(deviceIdFile, generated.toByteArray(StandardCharsets.UTF_8))
        return generated
    }

    companion object {
        private fun writeAtomicOwnerOnly(target: File, data: ByteArray) {
            val parent = target.absoluteFile.parentFile
                ?: throw IllegalArgumentException("Storage file must have a parent directory: $target")
            if (!parent.exists()) {
                parent.mkdirs()
            }
            val tmp = File.createTempFile(".hearthfit-acct-", ".tmp", parent)
            try {
                setOwnerOnlyPermissions(tmp)
                FileOutputStream(tmp).use { out ->
                    out.write(data)
                    out.flush()
                    out.fd.sync()
                }
                setOwnerOnlyPermissions(tmp)
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: Exception) {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
                setOwnerOnlyPermissions(target)
            } finally {
                if (tmp.exists()) {
                    tmp.delete()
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
    }
}
