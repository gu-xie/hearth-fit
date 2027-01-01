package app.hearthfit.android.live

import app.hearthfit.android.BuildConfig
import app.hearthfit.android.account.AccountCrypto
import app.hearthfit.android.account.ApiErrorEnvelope
import app.hearthfit.android.account.VaultDeviceHttpException
import app.hearthfit.android.ui.health.CanonicalE2eeCodec
import app.hearthfit.android.ui.health.E2eeKeypair
import app.hearthfit.android.ui.health.PULSEBRIDGE_E2EE_MEDIA_TYPE
import app.hearthfit.android.ui.health.PhoneE2eeKeyStore
import app.hearthfit.android.ui.health.PulseBridgeE2eeV2Codec
import app.hearthfit.android.ui.health.VaultSyncCredentials
import app.hearthfit.android.ui.health.validateVaultBaseUrl
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private const val VAULT_AI_KEYS_PATH = "/api/v1/sync/ai-keys"

private val vaultAiKeysJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private val aiKeysE2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

@Serializable
internal data class VaultAiKeyDeviceItem(
    val provider: String,
    @SerialName("display_name") val displayName: String? = null,
    val configured: Boolean,
    @SerialName("api_key") val apiKey: String? = null,
    val last4: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val revision: Long = 0L,
)

@Serializable
internal data class VaultAiKeysFetchResponse(
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String,
    @SerialName("synced_at") val syncedAt: String,
    val providers: List<VaultAiKeyDeviceItem>,
)

@Serializable
internal data class VaultAiKeySaveRequest(
    @SerialName("api_key") val apiKey: String,
    @SerialName("if_absent") val ifAbsent: Boolean = false,
)

@Serializable
internal data class VaultAiKeySaveResponse(
    val outcome: String, // "stored" | "vault_wins"
    val provider: String,
    @SerialName("display_name") val displayName: String? = null,
    val configured: Boolean,
    @SerialName("api_key") val apiKey: String? = null,
    val last4: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val revision: Long = 0L,
    @SerialName("synced_at") val syncedAt: String,
)

@Serializable
internal data class VaultAiKeyDeleteResponse(
    val outcome: String, // "deleted"
    val provider: String,
    @SerialName("display_name") val displayName: String? = null,
    val configured: Boolean = false,
    val last4: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val revision: Long = 0L,
    @SerialName("synced_at") val syncedAt: String,
)

internal interface VaultAiKeysTransport {
    suspend fun fetchKeys(): VaultAiKeysFetchResponse
    suspend fun saveKey(
        provider: String,
        apiKey: String,
        ifAbsent: Boolean,
    ): VaultAiKeySaveResponse
    suspend fun deleteKey(provider: String): VaultAiKeyDeleteResponse
}

/**
 * Mandatory v2 E2EE client for paired-phone AI provider key sync routes on the Mac Vault:
 * - `GET /api/v1/sync/ai-keys`
 * - `POST /api/v1/sync/ai-keys/{provider}`
 * - `POST /api/v1/sync/ai-keys/{provider}/delete`
 *
 * Keys travel ONLY over the existing sender-authenticated v2 E2EE channel and NEVER
 * touch the Cloudflare account control plane or D1.
 */
internal class VaultAiKeysClient(
    private val base: HttpUrl,
    private val expectedVaultPubkeyHex: String,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
) : VaultAiKeysTransport {

    init {
        validateVaultBaseUrl(
            base = base,
            allowDebugLoopbackHttp = BuildConfig.DEBUG && allowDebugLoopbackHttp,
            label = "Vault AI keys endpoint",
        )
    }

    private val http: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun fetchKeys(): VaultAiKeysFetchResponse = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(buildUrl(VAULT_AI_KEYS_PATH)).get()
        val decrypted = executeE2ee("GET", VAULT_AI_KEYS_PATH, req)
        val decoded = vaultAiKeysJson.decodeFromString<VaultAiKeysFetchResponse>(decrypted)
        val reportedHex = AccountCrypto.normalizeX25519PubkeyHex(decoded.vaultPubkeyX25519)
        val expectedHex = AccountCrypto.normalizeX25519PubkeyHex(expectedVaultPubkeyHex)
        if (!AccountCrypto.constantTimeEquals(reportedHex, expectedHex)) {
            throw IOException("Vault public key mismatch in AI key sync response")
        }
        decoded
    }

    override suspend fun saveKey(
        provider: String,
        apiKey: String,
        ifAbsent: Boolean,
    ): VaultAiKeySaveResponse = withContext(Dispatchers.IO) {
        val normProvider = normalizeAiProvider(provider)
            ?: throw IllegalArgumentException("Invalid AI provider: $provider")
        val path = "$VAULT_AI_KEYS_PATH/$normProvider"
        val bodyJson = vaultAiKeysJson.encodeToString(
            VaultAiKeySaveRequest(apiKey = apiKey, ifAbsent = ifAbsent),
        )
        val sealed = e2eeCodec.seal("POST", path, bodyJson.encodeToByteArray())
        val req = Request.Builder()
            .url(buildUrl(path))
            .post(sealed.toRequestBody(aiKeysE2eeMediaType))
        val decrypted = executeE2ee("POST", path, req)
        vaultAiKeysJson.decodeFromString<VaultAiKeySaveResponse>(decrypted)
    }

    override suspend fun deleteKey(provider: String): VaultAiKeyDeleteResponse =
        withContext(Dispatchers.IO) {
            val normProvider = normalizeAiProvider(provider)
                ?: throw IllegalArgumentException("Invalid AI provider: $provider")
            val path = "$VAULT_AI_KEYS_PATH/$normProvider/delete"
            val sealed = e2eeCodec.seal("POST", path, "{}".encodeToByteArray())
            val req = Request.Builder()
                .url(buildUrl(path))
                .post(sealed.toRequestBody(aiKeysE2eeMediaType))
            val decrypted = executeE2ee("POST", path, req)
            vaultAiKeysJson.decodeFromString<VaultAiKeyDeleteResponse>(decrypted)
        }

    private fun buildUrl(canonicalPath: String): HttpUrl {
        val builder = base.newBuilder()
        for (segment in canonicalPath.trimStart('/').split('/')) {
            if (segment.isNotEmpty()) {
                builder.addPathSegment(segment)
            }
        }
        return builder.build()
    }

    private fun executeE2ee(
        method: String,
        canonicalPath: String,
        requestBuilder: Request.Builder,
    ): String {
        val token = deviceToken().also {
            require(it.isNotBlank()) { "Device token must not be blank" }
        }
        val built = requestBuilder
            .header("Authorization", "Bearer $token")
            .header("x-pulsebridge-e2ee", "1")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()
        http.newCall(built).execute().use { response ->
            val rawBody = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) {
                val errText = rawBody.decodeToString()
                val parsed = runCatching {
                    vaultAiKeysJson.decodeFromString<ApiErrorEnvelope>(errText)
                }.getOrNull()
                throw VaultDeviceHttpException(
                    statusCode = response.code,
                    errorCode = parsed?.code?.takeIf { it.isNotBlank() },
                    message = parsed?.error?.takeIf { it.isNotBlank() }
                        ?: "Vault AI key request failed (${response.code})",
                )
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true)) {
                throw IOException(
                    "Expected v2 E2EE response ($PULSEBRIDGE_E2EE_MEDIA_TYPE), got '$contentType'",
                )
            }
            return e2eeCodec.open(method, canonicalPath, rawBody).decodeToString()
        }
    }

    companion object {
        fun fromCredentials(
            credentials: VaultSyncCredentials,
            keyStoreProvider: () -> PhoneE2eeKeyStore,
            client: OkHttpClient = OkHttpClient(),
        ): VaultAiKeysClient {
            val baseUrl = credentials.baseUrl.toHttpUrl()
            val allowLoopback = BuildConfig.DEBUG && credentials.allowDebugLoopbackHttp
            val codec: CanonicalE2eeCodec =
                if (BuildConfig.DEBUG && !credentials.debugPrivateKeyHex.isNullOrBlank()) {
                    PulseBridgeE2eeV2Codec(
                        localKeypair = E2eeKeypair.fromSecretHex(credentials.debugPrivateKeyHex),
                        peerPublicKeyHex = credentials.vaultPublicKeyHex,
                        deviceId = credentials.deviceId,
                    )
                } else {
                    PulseBridgeE2eeV2Codec(
                        keyStore = keyStoreProvider(),
                        peerPublicKeyHex = credentials.vaultPublicKeyHex,
                        deviceId = credentials.deviceId,
                    )
                }
            return VaultAiKeysClient(
                base = baseUrl,
                expectedVaultPubkeyHex = credentials.vaultPublicKeyHex,
                deviceToken = { credentials.relayBearer },
                e2eeCodec = codec,
                client = client,
                allowDebugLoopbackHttp = allowLoopback,
            )
        }
    }
}

internal fun normalizeAiProvider(raw: String): String? {
    val norm = raw.trim().lowercase()
    if (norm.isEmpty() || norm.length > 32) return null
    val first = norm[0]
    if (first !in 'a'..'z' && first !in '0'..'9') return null
    if (!norm.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }) return null
    return norm
}

internal fun aiProviderDisplayName(provider: String): String = when (provider.lowercase()) {
    "gemini" -> "Google Gemini"
    "openai" -> "OpenAI"
    "anthropic" -> "Anthropic"
    else -> provider
}
