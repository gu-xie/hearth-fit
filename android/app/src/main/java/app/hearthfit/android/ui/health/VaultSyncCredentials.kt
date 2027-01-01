package app.hearthfit.android.ui.health

import app.hearthfit.android.BuildConfig
import app.hearthfit.android.account.AccountControlPlaneConfig
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import app.hearthfit.core.TrainingSyncQueueStore
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl

private val vaultCredsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private val DEBUG_LOOPBACK_HOSTS: Set<String> = setOf(
    "127.0.0.1",
    "localhost",
    "::1",
)

/**
 * Enforces HTTPS in all Release builds and by default in Debug builds.
 * Debug loopback HTTP (`127.0.0.1`, `localhost`, `::1`) is permitted
 * ONLY when `BuildConfig.DEBUG && allowDebugLoopbackHttp` (while still enforcing
 * mandatory v2 E2EE envelopes on every request and response).
 */
internal fun validateVaultBaseUrl(
    base: HttpUrl,
    allowDebugLoopbackHttp: Boolean = false,
    label: String = "Vault endpoint",
) {
    if (base.isHttps) return
    val loopbackAllowed = BuildConfig.DEBUG &&
        allowDebugLoopbackHttp &&
        base.host.lowercase() in DEBUG_LOOPBACK_HOSTS
    require(loopbackAllowed) { "$label must use HTTPS" }
}

/**
 * Paired Vault device credentials for authenticated v2 E2EE training sync and conflict inbox.
 *
 * Security invariants:
 * - Production pairings keep the X25519 static private key hardware-wrapped inside [PhoneE2eeKeyStore]
 *   (`debugPrivateKeyHex` is always `null` in release builds).
 * - Release builds reject any non-HTTPS endpoint (`allowDebugLoopbackHttp` is ignored when `!BuildConfig.DEBUG`).
 */
@Serializable
internal data class VaultSyncCredentials(
    // Only the debug variant's isolated Vault fixture can use a local test server.
    @SerialName("debug_base_url") private val debugBaseUrl: String? = null,
    @SerialName("account_vault_id") val accountVaultId: String? = null,
    @SerialName("sync_paused") val syncPaused: Boolean = false,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_token") val deviceToken: String,
    @SerialName("vault_public_key_hex") val vaultPublicKeyHex: String,
    @SerialName("allow_debug_loopback_http") val allowDebugLoopbackHttp: Boolean = false,
    @SerialName("debug_private_key_hex") val debugPrivateKeyHex: String? = null,
) {
    val baseUrl: String
        get() = if (BuildConfig.DEBUG && debugBaseUrl != null) debugBaseUrl
            else AccountControlPlaneConfig.resolveDefaultBaseUrl().newBuilder()
                .addPathSegment("phone").build().toString()

    // Derive the account relay credential locally. Never send the stored token
    // to the Worker or include the relay prefix in the E2EE canonical path.
    val relayBearer: String
        get() = if (BuildConfig.DEBUG && debugBaseUrl != null) deviceToken
            else sha256Hex("hearthfit-relay-v1:" + sha256Hex(deviceToken))

    val queueIdentity: String
        get() = "x25519:${vaultPublicKeyHex.lowercase()}|$deviceId"

    val isValid: Boolean
        get() = (accountVaultId == null || isAccountVaultId(accountVaultId)) &&
            baseUrl.isNotBlank() &&
            deviceId.isNotBlank() &&
            deviceToken.isNotBlank() &&
            vaultPublicKeyHex.trim().length == 64 &&
            (BuildConfig.DEBUG || (!allowDebugLoopbackHttp && debugPrivateKeyHex == null && debugBaseUrl == null))

    companion object {
        private val accountIdPattern = Regex("[a-zA-Z0-9_-]{1,128}")
        fun isAccountVaultId(value: String) = accountIdPattern.matches(value)

        private fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Persists vault identity and device token atomically with owner-only `0600`
 * permissions inside `noBackupFilesDir`. Never persists raw X25519 private keys in release builds.
 */
internal class VaultSyncCredentialsStore(
    val file: File,
    private val queueFile: File? = null,
) {
    private val lock = Any()

    fun loadOrNull(includePaused: Boolean = false): VaultSyncCredentials? = synchronized(lock) {
        if (!file.exists()) return null
        val text = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
        if (text.isBlank()) return null
        val parsed = runCatching {
            vaultCredsJson.decodeFromString<VaultSyncCredentials>(text)
        }.getOrNull() ?: return null
        val sanitized = if (BuildConfig.DEBUG) {
            parsed
        } else {
            parsed.copy(allowDebugLoopbackHttp = false, debugPrivateKeyHex = null)
        }
        if (!sanitized.isValid) return null
        if (text.contains("\"base_url\"")) {
            // Upgrade in place before first sync. Keep the cursor and pending
            // mutations only if the old queue belonged to this exact pairing.
            val oldEndpoint = runCatching {
                vaultCredsJson.parseToJsonElement(text).jsonObject["base_url"]?.jsonPrimitive?.content
            }.getOrNull()
            runCatching {
                if (oldEndpoint != null && queueFile?.exists() == true) {
                    val queue = TrainingSyncQueueStore(queueFile)
                    queue.migrateVaultIdentity("${oldEndpoint.trimEnd('/')}|${sanitized.deviceId}", sanitized.queueIdentity)
                }
                save(sanitized)
            }
        }
        sanitized.takeIf { includePaused || !it.syncPaused }
    }

    fun save(credentials: VaultSyncCredentials) = synchronized(lock) {
        val sanitized = if (BuildConfig.DEBUG) {
            credentials
        } else {
            credentials.copy(allowDebugLoopbackHttp = false, debugPrivateKeyHex = null)
        }
        require(sanitized.isValid) { "Invalid VaultSyncCredentials" }
        val bytes = vaultCredsJson.encodeToString(sanitized).toByteArray(StandardCharsets.UTF_8)
        writeAtomicOwnerOnly(file, bytes)
    }

    fun clear() = synchronized(lock) {
        if (file.exists()) {
            file.delete()
        }
    }

    companion object {
        private fun writeAtomicOwnerOnly(target: File, bytes: ByteArray) {
            val parent = target.absoluteFile.parentFile
                ?: throw IllegalArgumentException("Credentials file must have a parent directory: $target")
            if (!parent.exists()) {
                parent.mkdirs()
            }
            val tmp = File.createTempFile(".vault-creds-", ".tmp", parent)
            try {
                applyOwnerOnlyPermissions(tmp)
                FileOutputStream(tmp).use { out ->
                    out.write(bytes)
                    out.flush()
                    out.fd.sync()
                }
                applyOwnerOnlyPermissions(tmp)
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
                applyOwnerOnlyPermissions(target)
            } finally {
                if (tmp.exists()) {
                    tmp.delete()
                }
            }
        }

        private fun applyOwnerOnlyPermissions(file: File) {
            val applied = runCatching {
                Files.setPosixFilePermissions(
                    file.toPath(),
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            }.isSuccess
            if (!applied) {
                file.setReadable(false, false)
                file.setWritable(false, false)
                file.setExecutable(false, false)
                file.setReadable(true, true)
                file.setWritable(true, true)
            }
        }
    }
}
