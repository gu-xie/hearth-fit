package app.hearthfit.android.live

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.hearthfit.android.account.VaultDeviceHttpException
import app.hearthfit.android.ui.health.VaultSyncCredentials
import app.hearthfit.core.LiveError
import app.hearthfit.core.LiveException
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.time.Instant
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val DEFAULT_AI_PROVIDER = "gemini"
internal const val VAULT_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
internal const val VAULT_WINS_AI_KEY_NOTICE = "Using the AI key saved on your Mac vault."
internal const val VAULT_CACHE_EXPIRED_MESSAGE = "Reconnect to your Mac vault to use Live Coach."

enum class AiKeySource {
    NONE,
    LOCAL,
    VAULT_CACHE,
}

/**
 * Safe non-secret display & cache metadata for an AI provider key.
 * NEVER contains raw API key material.
 */
@Serializable
data class AiProviderKeyMetadata(
    val provider: String = DEFAULT_AI_PROVIDER,
    val displayName: String = "Google Gemini",
    val configured: Boolean = false,
    val last4: String? = null,
    val updatedAtIso: String? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val revision: Long = 0L,
    val source: AiKeySource = AiKeySource.NONE,
) {
    fun isCacheExpired(nowEpochMs: Long): Boolean {
        if (!configured || source != AiKeySource.VAULT_CACHE) return false
        val synced = lastSyncedAtEpochMs ?: return true
        return nowEpochMs - synced >= VAULT_CACHE_TTL_MS
    }

    fun isUsable(nowEpochMs: Long): Boolean = configured && !isCacheExpired(nowEpochMs)

    companion object {
        fun unconfigured(provider: String = DEFAULT_AI_PROVIDER): AiProviderKeyMetadata =
            AiProviderKeyMetadata(
                provider = provider,
                displayName = aiProviderDisplayName(provider),
                configured = false,
                last4 = null,
                updatedAtIso = null,
                lastSyncedAtEpochMs = null,
                revision = 0L,
                source = AiKeySource.NONE,
            )
    }
}

internal sealed interface AiKeyLinkOutcome {
    data class UploadedLocalToVault(val metadata: AiProviderKeyMetadata) : AiKeyLinkOutcome
    data class VaultWonReplacedLocal(
        val metadata: AiProviderKeyMetadata,
        val notice: String = VAULT_WINS_AI_KEY_NOTICE,
    ) : AiKeyLinkOutcome
    data class SyncedFromVault(val metadata: AiProviderKeyMetadata) : AiKeyLinkOutcome
    data object NeitherConfigured : AiKeyLinkOutcome
    data object VaultUnreachableKeptLocal : AiKeyLinkOutcome
    data object DeviceRevoked : AiKeyLinkOutcome
}

internal interface LiveKeySecretStorage {
    fun hasLocalKey(): Boolean
    fun readLocalKey(): String?
    fun saveLocalKey(key: String, updatedAtIso: String): Boolean
    fun deleteLocalKey(): Boolean

    fun hasVaultCachedKey(): Boolean
    fun readVaultCachedKey(): String?
    fun saveVaultCachedKey(key: String, metadata: AiProviderKeyMetadata): Boolean
    fun deleteVaultCachedKey(): Boolean

    fun readMetadata(): AiProviderKeyMetadata
    fun deleteAll(): Boolean
}

private val liveMetaJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM storage with separated device-only,
 * non-backed-up slots for:
 * 1. Local personal key (offline mode, preserving exact legacy file & alias).
 * 2. 7-day vault-cached key (same AndroidKeyStore + noBackupFilesDir protections).
 * 3. Non-secret display/expiry metadata file (NEVER stores raw key material).
 */
internal class AndroidKeystoreLiveKeyStorage(
    context: Context,
    account: String = LiveAccess.DEFAULT_ACCOUNT,
) : LiveKeySecretStorage {

    private val appContext = context.applicationContext
    private val safeAccount = sanitizeAccount(account)
    private val localKeyAlias = "$KEY_ALIAS_PREFIX$safeAccount"
    private val cacheKeyAlias = "$CACHE_KEY_ALIAS_PREFIX$safeAccount"
    private val localStorageFile = File(appContext.noBackupFilesDir, "$FILE_PREFIX$safeAccount$FILE_SUFFIX")
    private val cacheStorageFile = File(appContext.noBackupFilesDir, "$CACHE_FILE_PREFIX$safeAccount$FILE_SUFFIX")
    private val metadataFile = File(appContext.noBackupFilesDir, "$META_FILE_PREFIX$safeAccount.json")
    private val lock = Any()

    override fun hasLocalKey(): Boolean = synchronized(lock) {
        hasEncryptedPayload(localStorageFile, localKeyAlias)
    }

    override fun readLocalKey(): String? = synchronized(lock) {
        if (!localStorageFile.isFile) return null
        decryptFile(localStorageFile, localKeyAlias)
    }

    override fun saveLocalKey(key: String, updatedAtIso: String): Boolean = synchronized(lock) {
        if (!encryptToFile(key, localStorageFile, localKeyAlias)) return false
        val meta = AiProviderKeyMetadata(
            provider = DEFAULT_AI_PROVIDER,
            displayName = aiProviderDisplayName(DEFAULT_AI_PROVIDER),
            configured = true,
            last4 = key.takeLast(4),
            updatedAtIso = updatedAtIso,
            lastSyncedAtEpochMs = null,
            revision = 0L,
            source = AiKeySource.LOCAL,
        )
        writeMetadataFile(meta)
        true
    }

    override fun deleteLocalKey(): Boolean = synchronized(lock) {
        val fileRemoved = wipeAndDelete(localStorageFile)
        val aliasRemoved = deleteKeystoreEntry(localKeyAlias)
        val current = readStoredMetadataOrNull()
        if (current?.source == AiKeySource.LOCAL && !hasEncryptedPayload(cacheStorageFile, cacheKeyAlias)) {
            writeMetadataFile(AiProviderKeyMetadata.unconfigured())
        }
        fileRemoved && aliasRemoved
    }

    override fun hasVaultCachedKey(): Boolean = synchronized(lock) {
        hasEncryptedPayload(cacheStorageFile, cacheKeyAlias)
    }

    override fun readVaultCachedKey(): String? = synchronized(lock) {
        if (!cacheStorageFile.isFile) return null
        decryptFile(cacheStorageFile, cacheKeyAlias)
    }

    override fun saveVaultCachedKey(key: String, metadata: AiProviderKeyMetadata): Boolean =
        synchronized(lock) {
            if (!encryptToFile(key, cacheStorageFile, cacheKeyAlias)) return false
            val normalized = metadata.copy(
                configured = true,
                source = AiKeySource.VAULT_CACHE,
                last4 = metadata.last4 ?: key.takeLast(4),
            )
            writeMetadataFile(normalized)
            true
        }

    override fun deleteVaultCachedKey(): Boolean = synchronized(lock) {
        val fileRemoved = wipeAndDelete(cacheStorageFile)
        val aliasRemoved = deleteKeystoreEntry(cacheKeyAlias)
        if (!hasEncryptedPayload(localStorageFile, localKeyAlias)) {
            writeMetadataFile(AiProviderKeyMetadata.unconfigured())
        } else {
            val current = readStoredMetadataOrNull()
            if (current?.source == AiKeySource.VAULT_CACHE) {
                writeMetadataFile(
                    AiProviderKeyMetadata(
                        provider = DEFAULT_AI_PROVIDER,
                        displayName = aiProviderDisplayName(DEFAULT_AI_PROVIDER),
                        configured = true,
                        last4 = null,
                        updatedAtIso = null,
                        lastSyncedAtEpochMs = null,
                        revision = 0L,
                        source = AiKeySource.LOCAL,
                    ),
                )
            }
        }
        fileRemoved && aliasRemoved
    }

    override fun readMetadata(): AiProviderKeyMetadata = synchronized(lock) {
        val hasCache = hasEncryptedPayload(cacheStorageFile, cacheKeyAlias)
        val hasLocal = hasEncryptedPayload(localStorageFile, localKeyAlias)
        val stored = readStoredMetadataOrNull()
        if (stored != null) {
            if (stored.source == AiKeySource.VAULT_CACHE && hasCache) return stored
            if (stored.source == AiKeySource.LOCAL && hasLocal) return stored
        }
        if (hasCache) {
            return AiProviderKeyMetadata(
                provider = DEFAULT_AI_PROVIDER,
                displayName = aiProviderDisplayName(DEFAULT_AI_PROVIDER),
                configured = true,
                source = AiKeySource.VAULT_CACHE,
            )
        }
        if (hasLocal) {
            // Backward compatibility with legacy local key written prior to #90
            return AiProviderKeyMetadata(
                provider = DEFAULT_AI_PROVIDER,
                displayName = aiProviderDisplayName(DEFAULT_AI_PROVIDER),
                configured = true,
                source = AiKeySource.LOCAL,
            )
        }
        AiProviderKeyMetadata.unconfigured()
    }

    override fun deleteAll(): Boolean = synchronized(lock) {
        val localOk = wipeAndDelete(localStorageFile) && deleteKeystoreEntry(localKeyAlias)
        val cacheOk = wipeAndDelete(cacheStorageFile) && deleteKeystoreEntry(cacheKeyAlias)
        val metaOk = !metadataFile.exists() || metadataFile.delete() || !metadataFile.exists()
        localOk && cacheOk && metaOk
    }

    private fun hasEncryptedPayload(file: File, alias: String): Boolean =
        file.isFile &&
            file.length() > HEADER_BYTES + GCM_TAG_BYTES &&
            hasKeystoreEntry(alias)

    private fun encryptToFile(key: String, targetFile: File, alias: String): Boolean {
        val plaintext = key.toByteArray(Charsets.UTF_8)
        return try {
            val secretKey = getOrCreateKey(alias) ?: return false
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
            writeAtomically(targetFile, payload)
            true
        } catch (_: Throwable) {
            false
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    private fun decryptFile(targetFile: File, alias: String): String {
        var plaintext: ByteArray? = null
        try {
            if (!targetFile.isFile) throw LiveException(LiveError.locked)
            val payload = targetFile.readBytes()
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
            val secretKey = keyStore.getKey(alias, null) as? SecretKey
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

    private fun readStoredMetadataOrNull(): AiProviderKeyMetadata? = runCatching {
        if (!metadataFile.isFile) return null
        liveMetaJson.decodeFromString<AiProviderKeyMetadata>(metadataFile.readText(Charsets.UTF_8))
    }.getOrNull()

    private fun writeMetadataFile(metadata: AiProviderKeyMetadata) {
        runCatching {
            val encoded = liveMetaJson.encodeToString(metadata).toByteArray(Charsets.UTF_8)
            writeAtomically(metadataFile, encoded)
        }
    }

    private fun hasKeystoreEntry(alias: String): Boolean = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.containsAlias(alias)
    }.getOrDefault(false)

    private fun getOrCreateKey(alias: String): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            generateKey(alias, unlockedDeviceRequired = true)?.let { return it }
        }
        return generateKey(alias, unlockedDeviceRequired = false)
    }

    private fun generateKey(alias: String, unlockedDeviceRequired: Boolean): SecretKey? = runCatching {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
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

    private fun writeAtomically(targetFile: File, payload: ByteArray) {
        val dir = targetFile.parentFile ?: appContext.noBackupFilesDir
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
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                targetFile.setReadable(false, false)
                targetFile.setWritable(false, false)
                targetFile.setReadable(true, true)
                targetFile.setWritable(true, true)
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

        internal const val KEY_ALIAS_PREFIX = "app.hearthfit.android.gemini-live."
        private const val CACHE_KEY_ALIAS_PREFIX = "app.hearthfit.android.gemini-live.cache."
        internal const val FILE_PREFIX = "hearthfit-live-key-"
        internal const val CACHE_FILE_PREFIX = "hearthfit-live-vault-cache-"
        internal const val META_FILE_PREFIX = "hearthfit-live-meta-"
        internal const val FILE_SUFFIX = ".enc"

        internal fun sanitizeAccount(account: String): String {
            val cleaned = account.replace(Regex("[^A-Za-z0-9_-]"), "")
            return cleaned.ifEmpty { LiveAccess.DEFAULT_ACCOUNT }.take(64)
        }

        internal fun wipeAndDelete(file: File): Boolean {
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

        internal fun deleteKeystoreEntry(alias: String): Boolean = runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
            true
        }.getOrDefault(false)
    }
}

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM manager for the user's Gemini API key.
 *
 * - When paired to a Mac vault, the vault is the source of truth and this phone holds a
 *   device-only, non-backed-up 7-day cache synced exclusively over E2EE v2.
 * - When unpaired (offline mode), the key stays local on this device with no expiry.
 * - A personal key never enters app configuration, preferences, workout files, exports, or logs.
 */
class LiveAccess internal constructor(
    internal val storage: LiveKeySecretStorage,
    private var credentialsProvider: () -> VaultSyncCredentials? = { null },
    private var transportFactory: (VaultSyncCredentials) -> VaultAiKeysTransport = {
        error("Vault AI key transport not bound")
    },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        account: String = DEFAULT_ACCOUNT,
    ) : this(
        storage = AndroidKeystoreLiveKeyStorage(context, account),
    )

    private var onDeviceRevoked: (() -> Unit)? = null

    private val _metadata = MutableStateFlow(AiProviderKeyMetadata.unconfigured())
    val metadataFlow: StateFlow<AiProviderKeyMetadata> = _metadata.asStateFlow()
    val metadata: AiProviderKeyMetadata get() = _metadata.value

    private val _configured = MutableStateFlow(false)
    val configuredFlow: StateFlow<Boolean> = _configured.asStateFlow()
    val configured: Boolean get() = _configured.value

    private val _isCacheExpired = MutableStateFlow(false)
    val isCacheExpiredFlow: StateFlow<Boolean> = _isCacheExpired.asStateFlow()
    val isCacheExpired: Boolean get() = _isCacheExpired.value

    private val _hasKeyOrExpiredCache = MutableStateFlow(false)
    val hasKeyOrExpiredCacheFlow: StateFlow<Boolean> = _hasKeyOrExpiredCache.asStateFlow()
    val hasKeyOrExpiredCache: Boolean get() = _hasKeyOrExpiredCache.value

    private val _isPaired = MutableStateFlow(false)
    val isPairedFlow: StateFlow<Boolean> = _isPaired.asStateFlow()
    val isPaired: Boolean get() = _isPaired.value

    private val _linkNotice = MutableStateFlow<String?>(null)
    val linkNoticeFlow: StateFlow<String?> = _linkNotice.asStateFlow()
    val linkNotice: String? get() = _linkNotice.value

    private val _lastError = MutableStateFlow<String?>(null)
    val lastErrorFlow: StateFlow<String?> = _lastError.asStateFlow()
    val lastError: String? get() = _lastError.value

    val hasLocalKey: Boolean get() = storage.hasLocalKey()
    val hasVaultCache: Boolean get() = storage.hasVaultCachedKey()

    init {
        refresh()
    }

    internal fun bindVaultSync(
        credentialsProvider: () -> VaultSyncCredentials?,
        transportFactory: (VaultSyncCredentials) -> VaultAiKeysTransport,
        onDeviceRevoked: (() -> Unit)? = null,
    ) {
        this.credentialsProvider = credentialsProvider
        this.transportFactory = transportFactory
        this.onDeviceRevoked = onDeviceRevoked
        refresh()
    }

    fun refresh() {
        val now = nowMs()
        val meta = storage.readMetadata()
        val expired = meta.isCacheExpired(now)
        val usable = meta.isUsable(now)
        _metadata.value = meta
        _isCacheExpired.value = expired
        _configured.value = usable
        _hasKeyOrExpiredCache.value = meta.configured
        _isPaired.value = runCatching { credentialsProvider() }.getOrNull() != null
    }

    fun dismissLinkNotice() {
        _linkNotice.value = null
    }

    /**
     * Synchronous local offline save (preserves offline mode and existing call sites).
     */
    fun save(raw: String): Boolean {
        val validated = validateKey(raw) ?: return false
        val updatedIso = Instant.ofEpochMilli(nowMs()).toString()
        val ok = storage.saveLocalKey(validated, updatedIso)
        if (ok) {
            _lastError.value = null
            refresh()
        }
        return ok
    }

    /**
     * Saves a key to the Mac vault over E2EE v2 when paired (Rules 2c & 4), or locally when
     * unpaired (Rule 6 offline mode).
     */
    suspend fun saveKey(raw: String): Boolean {
        val validated = validateKey(raw)
        if (validated == null) {
            _lastError.value = "Couldn’t store this key. Check the value and try again."
            return false
        }
        val creds = runCatching { credentialsProvider() }.getOrNull()
        if (creds == null) {
            val ok = save(validated)
            if (!ok) {
                _lastError.value = "Couldn’t store this key. Check the value and unlock your device."
            }
            return ok
        }
        return try {
            val resp = transportFactory(creds).saveKey(
                provider = DEFAULT_AI_PROVIDER,
                apiKey = validated,
                ifAbsent = false,
            )
            val now = nowMs()
            val keyToCache = resp.apiKey?.takeIf { it.isNotEmpty() } ?: validated
            val meta = AiProviderKeyMetadata(
                provider = resp.provider,
                displayName = resp.displayName ?: aiProviderDisplayName(resp.provider),
                configured = true,
                last4 = resp.last4 ?: keyToCache.takeLast(4),
                updatedAtIso = resp.updatedAt ?: Instant.ofEpochMilli(now).toString(),
                lastSyncedAtEpochMs = now,
                revision = resp.revision,
                source = AiKeySource.VAULT_CACHE,
            )
            if (!storage.saveVaultCachedKey(keyToCache, meta)) {
                _lastError.value = "Saved on your Mac vault, but couldn’t update the local cache."
                return false
            }
            storage.deleteLocalKey()
            _linkNotice.value = null
            _lastError.value = null
            refresh()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: VaultDeviceHttpException) {
            if (e.isRevokedOrUnauthorized) {
                clearVaultCache()
                onDeviceRevoked?.invoke()
                _lastError.value = "This phone was revoked on your Mac vault."
            } else {
                _lastError.value = "Couldn’t save the key to your Mac vault."
            }
            false
        } catch (_: Throwable) {
            _lastError.value = "Couldn’t reach your Mac vault to save the key. Reconnect and try again."
            false
        }
    }

    /**
     * Decrypts the active Gemini API key in memory on demand.
     * The only caller is the authenticated, fixed-host [GeminiSocket].
     * Works offline while the 7-day vault cache is valid; refuses expired cache with
     * [LiveError.vaultCacheExpired] ("Reconnect to your Mac vault to use Live Coach.").
     */
    fun credential(): String {
        val now = nowMs()
        val meta = storage.readMetadata()
        refresh()
        return when (meta.source) {
            AiKeySource.VAULT_CACHE -> {
                if (meta.isCacheExpired(now)) {
                    throw LiveException(LiveError.vaultCacheExpired)
                }
                storage.readVaultCachedKey()?.takeIf { it.isNotEmpty() }
                    ?: throw LiveException(LiveError.locked)
            }
            AiKeySource.LOCAL -> {
                storage.readLocalKey()?.takeIf { it.isNotEmpty() }
                    ?: throw LiveException(LiveError.locked)
            }
            AiKeySource.NONE -> throw LiveException(LiveError.locked)
        }
    }

    /**
     * Synchronous local forget (used for offline mode and local data reset).
     */
    fun forget(): Boolean {
        val ok = storage.deleteAll()
        _linkNotice.value = null
        _lastError.value = null
        refresh()
        return ok
    }

    /**
     * Removes the key from the Mac vault over E2EE v2 when paired (Rule 4), or locally when unpaired.
     */
    suspend fun forgetKey(): Boolean {
        val creds = runCatching { credentialsProvider() }.getOrNull() ?: return forget()
        return try {
            transportFactory(creds).deleteKey(DEFAULT_AI_PROVIDER)
            storage.deleteVaultCachedKey()
            storage.deleteLocalKey()
            _linkNotice.value = null
            _lastError.value = null
            refresh()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: VaultDeviceHttpException) {
            if (e.isRevokedOrUnauthorized) {
                clearVaultCache()
                onDeviceRevoked?.invoke()
                _lastError.value = "This phone was revoked on your Mac vault."
            } else {
                _lastError.value = "Couldn’t remove the key from your Mac vault."
            }
            false
        } catch (_: Throwable) {
            _lastError.value = "Couldn’t reach your Mac vault to remove the key. Reconnect and try again."
            false
        }
    }

    /**
     * Immediately deletes the phone's cached vault key on revocation, sign-out, or unlink (Rule 5).
     */
    fun clearVaultCache() {
        storage.deleteVaultCachedKey()
        _linkNotice.value = null
        refresh()
    }

    /**
     * Hook called on link or pair (Google approval, manual pairing, or onboarding v2 #84).
     * Implements Rule 2:
     * - Phone has local key, vault has none: upload over E2EE v2, confirm vault stored it,
     *   delete phone's own local copy, keep only cached copy.
     * - Both have a key: vault wins, delete phone's own local copy, show one-line notice.
     * - Neither has one (or phone has none): fetch vault key if present, or stay unconfigured.
     */
    internal suspend fun onVaultLinked(credentials: VaultSyncCredentials): AiKeyLinkOutcome {
        _isPaired.value = true
        _lastError.value = null

        val localKey = if (storage.hasLocalKey()) {
            runCatching { storage.readLocalKey() }.getOrNull()?.let(::validateKey)
        } else {
            null
        }

        if (localKey != null) {
            return try {
                val resp = transportFactory(credentials).saveKey(
                    provider = DEFAULT_AI_PROVIDER,
                    apiKey = localKey,
                    ifAbsent = true,
                )
                val resolvedKey = resp.apiKey?.takeIf { it.isNotEmpty() }
                    ?: return AiKeyLinkOutcome.VaultUnreachableKeptLocal
                val now = nowMs()
                val meta = AiProviderKeyMetadata(
                    provider = resp.provider,
                    displayName = resp.displayName ?: aiProviderDisplayName(resp.provider),
                    configured = true,
                    last4 = resp.last4 ?: resolvedKey.takeLast(4),
                    updatedAtIso = resp.updatedAt ?: Instant.ofEpochMilli(now).toString(),
                    lastSyncedAtEpochMs = now,
                    revision = resp.revision,
                    source = AiKeySource.VAULT_CACHE,
                )
                if (!storage.saveVaultCachedKey(resolvedKey, meta)) {
                    return AiKeyLinkOutcome.VaultUnreachableKeptLocal
                }
                // Only delete phone's own local copy AFTER vault confirmation!
                storage.deleteLocalKey()
                refresh()

                if (resp.outcome == "vault_wins") {
                    _linkNotice.value = VAULT_WINS_AI_KEY_NOTICE
                    AiKeyLinkOutcome.VaultWonReplacedLocal(meta, VAULT_WINS_AI_KEY_NOTICE)
                } else {
                    _linkNotice.value = null
                    AiKeyLinkOutcome.UploadedLocalToVault(meta)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: VaultDeviceHttpException) {
                if (e.isRevokedOrUnauthorized) {
                    clearVaultCache()
                    onDeviceRevoked?.invoke()
                    AiKeyLinkOutcome.DeviceRevoked
                } else {
                    refresh()
                    AiKeyLinkOutcome.VaultUnreachableKeptLocal
                }
            } catch (_: Throwable) {
                refresh()
                AiKeyLinkOutcome.VaultUnreachableKeptLocal
            }
        }

        return pullFromVault(credentials)
    }

    /** Alias hook for onboarding v2 (#84). */
    internal suspend fun onPaired(credentials: VaultSyncCredentials): AiKeyLinkOutcome =
        onVaultLinked(credentials)

    /**
     * Periodic / post-sync refresh:
     * - Reconciles any un-migrated local key if a prior link upload failed offline.
     * - Refreshes 7-day cache expiry on each successful vault sync (Rule 3).
     * - Picks up key rotations and removals from the vault or another paired phone (Rule 4).
     * - Clears cache immediately on revocation (Rule 5).
     */
    internal suspend fun syncWithVault(credentials: VaultSyncCredentials? = null): AiKeyLinkOutcome? {
        val creds = credentials ?: runCatching { credentialsProvider() }.getOrNull()
        if (creds == null) {
            refresh()
            return null
        }
        if (storage.hasLocalKey()) {
            return onVaultLinked(creds)
        }
        return pullFromVault(creds)
    }

    private suspend fun pullFromVault(credentials: VaultSyncCredentials): AiKeyLinkOutcome {
        return try {
            val resp = transportFactory(credentials).fetchKeys()
            val item = resp.providers.firstOrNull { it.provider == DEFAULT_AI_PROVIDER }
            val now = nowMs()
            if (item != null && item.configured && !item.apiKey.isNullOrEmpty()) {
                val meta = AiProviderKeyMetadata(
                    provider = item.provider,
                    displayName = item.displayName ?: aiProviderDisplayName(item.provider),
                    configured = true,
                    last4 = item.last4 ?: item.apiKey.takeLast(4),
                    updatedAtIso = item.updatedAt ?: Instant.ofEpochMilli(now).toString(),
                    lastSyncedAtEpochMs = now,
                    revision = item.revision,
                    source = AiKeySource.VAULT_CACHE,
                )
                storage.saveVaultCachedKey(item.apiKey, meta)
                refresh()
                AiKeyLinkOutcome.SyncedFromVault(meta)
            } else {
                // Key absent or removed in vault -> clear phone cache (Rule 4).
                storage.deleteVaultCachedKey()
                _linkNotice.value = null
                refresh()
                AiKeyLinkOutcome.NeitherConfigured
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: VaultDeviceHttpException) {
            if (e.isRevokedOrUnauthorized) {
                clearVaultCache()
                onDeviceRevoked?.invoke()
                AiKeyLinkOutcome.DeviceRevoked
            } else {
                refresh()
                AiKeyLinkOutcome.VaultUnreachableKeptLocal
            }
        } catch (_: Throwable) {
            refresh()
            AiKeyLinkOutcome.VaultUnreachableKeptLocal
        }
    }

    companion object {
        private const val MIN_KEY_BYTES = 20
        private const val MAX_KEY_BYTES = 512
        const val DEFAULT_ACCOUNT = "personal"

        internal fun validateKey(raw: String): String? {
            val key = raw.trim()
            val bytes = key.toByteArray(Charsets.UTF_8)
            val valid = bytes.size in MIN_KEY_BYTES..MAX_KEY_BYTES &&
                bytes.all { b -> (b.toInt() and 0xFF) in 33..126 }
            Arrays.fill(bytes, 0.toByte())
            return if (valid) key else null
        }

        /**
         * Removes all locally stored Gemini API keys, vault caches, metadata, and Keystore aliases.
         * Invoked when the user triggers "Reset local data".
         */
        fun clearAll(context: Context) {
            val dir = context.applicationContext.noBackupFilesDir
            dir.listFiles { file ->
                file.isFile && (
                    (file.name.startsWith(AndroidKeystoreLiveKeyStorage.FILE_PREFIX) &&
                        file.name.endsWith(AndroidKeystoreLiveKeyStorage.FILE_SUFFIX)) ||
                        (file.name.startsWith(AndroidKeystoreLiveKeyStorage.CACHE_FILE_PREFIX) &&
                            file.name.endsWith(AndroidKeystoreLiveKeyStorage.FILE_SUFFIX)) ||
                        (file.name.startsWith(AndroidKeystoreLiveKeyStorage.META_FILE_PREFIX) &&
                            file.name.endsWith(".json"))
                    )
            }?.forEach { AndroidKeystoreLiveKeyStorage.wipeAndDelete(it) }

            runCatching {
                val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val aliases = keyStore.aliases().toList()
                for (alias in aliases) {
                    if (alias.startsWith(AndroidKeystoreLiveKeyStorage.KEY_ALIAS_PREFIX)) {
                        keyStore.deleteEntry(alias)
                    }
                }
            }
        }
    }
}
