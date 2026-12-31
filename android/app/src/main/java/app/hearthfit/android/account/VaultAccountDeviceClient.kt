package app.hearthfit.android.account

import app.hearthfit.android.BuildConfig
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private const val VAULT_ACCOUNT_ATTACH_PATH = "/api/v1/sync/account/attach"
private const val VAULT_PENDING_ENROLLMENTS_PATH = "/api/v1/sync/account/pending-enrollments"

private val vaultAccountJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

private val plainJsonMediaType = "application/json; charset=utf-8".toMediaType()
private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

internal class VaultDeviceHttpException(
    val statusCode: Int,
    val errorCode: String?,
    override val message: String,
) : IOException(message) {
    val isRevokedOrUnauthorized: Boolean
        get() = statusCode == 401 || errorCode == "device_revoked"
}

/**
 * Mandatory v2 E2EE client for paired-phone account routes on the Mac Vault
 * (`vault/crates/server/src/account_routes.rs`):
 * - `POST /api/v1/sync/account/attach` (attach existing paired device to signed-in account)
 * - `GET /api/v1/sync/account/pending-enrollments` (list pending phone approvals)
 * - `POST /api/v1/sync/account/enrollments/{request_id}/decision` (approve/deny another phone)
 * - `POST /api/v1/sync/account/devices/{device_id}/revoke` (revoke peer or self)
 */
internal class VaultAccountDeviceClient(
    private val base: HttpUrl,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
) {
    init {
        validateVaultBaseUrl(
            base = base,
            allowDebugLoopbackHttp = BuildConfig.DEBUG && allowDebugLoopbackHttp,
            label = "Vault account endpoint",
        )
    }

    private val http: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun attachAccount(
        accountSub: String?,
        sessionId: String?,
    ): VaultAttachAccountOutcome {
        val bodyJson = vaultAccountJson.encodeToString(
            VaultAttachAccountRequest(accountSub = accountSub, sessionId = sessionId),
        )
        return postE2ee(VAULT_ACCOUNT_ATTACH_PATH, bodyJson)
    }

    suspend fun listPendingEnrollments(): VaultPendingEnrollmentsResponse =
        getE2ee(VAULT_PENDING_ENROLLMENTS_PATH)

    suspend fun decideEnrollment(
        requestId: String,
        approve: Boolean,
        matchingCode: String? = null,
        reason: String? = null,
    ): PairedPhoneDecisionOutcome {
        val path = "/api/v1/sync/account/enrollments/$requestId/decision"
        val decision = if (approve) "approve" else "deny"
        val bodyJson = vaultAccountJson.encodeToString(
            PairedPhoneDecisionRequest(
                decision = decision,
                matchingCode = matchingCode?.takeIf { it.isNotBlank() },
                reason = reason?.takeIf { it.isNotBlank() },
            ),
        )
        return postE2ee(path, bodyJson)
    }

    suspend fun revokeDevice(
        targetDeviceId: String,
        reason: String? = null,
    ): PairedPhoneRevokeOutcome {
        val path = "/api/v1/sync/account/devices/$targetDeviceId/revoke"
        val bodyJson = vaultAccountJson.encodeToString(
            PairedPhoneRevokeRequest(reason = reason),
        )
        return postE2ee(path, bodyJson)
    }

    private suspend inline fun <reified T> getE2ee(canonicalPath: String): T =
        withContext(Dispatchers.IO) {
            val url = buildUrl(canonicalPath)
            val req = Request.Builder().url(url).get()
            val decrypted = executeE2ee("GET", canonicalPath, req)
            vaultAccountJson.decodeFromString<T>(decrypted)
        }

    private suspend inline fun <reified T> postE2ee(
        canonicalPath: String,
        plaintextJson: String,
    ): T = withContext(Dispatchers.IO) {
        val url = buildUrl(canonicalPath)
        val sealed = e2eeCodec.seal("POST", canonicalPath, plaintextJson.encodeToByteArray())
        val req = Request.Builder()
            .url(url)
            .post(sealed.toRequestBody(e2eeMediaType))
        val decrypted = executeE2ee("POST", canonicalPath, req)
        vaultAccountJson.decodeFromString<T>(decrypted)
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
        val token = deviceToken().also { require(it.isNotBlank()) { "Device token must not be blank" } }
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
                    vaultAccountJson.decodeFromString<ApiErrorEnvelope>(errText)
                }.getOrNull()
                throw VaultDeviceHttpException(
                    statusCode = response.code,
                    errorCode = parsed?.code?.takeIf { it.isNotBlank() },
                    message = parsed?.error?.takeIf { it.isNotBlank() }
                        ?: "Vault request failed (${response.code})",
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
        ): VaultAccountDeviceClient {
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
            return VaultAccountDeviceClient(
                base = baseUrl,
                deviceToken = { credentials.deviceToken },
                e2eeCodec = codec,
                client = client,
                allowDebugLoopbackHttp = allowLoopback,
            )
        }
    }
}

/**
 * Manual QR / 8-character pairing code client (`POST /api/v1/devices/pair/complete`,
 * `vault/docs/API_SPEC.md` §1.1). Works without a Google account or control plane
 * over LAN/Tailscale or relay (spec §6, §13 criterion 11).
 */
internal class ManualVaultPairingClient(
    client: OkHttpClient = OkHttpClient(),
) {
    private val http: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun parseQrPayload(raw: String): ManualPairingQrPayload? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            vaultAccountJson.decodeFromString<ManualPairingQrPayload>(trimmed)
        }.getOrNull()?.takeIf { it.code.isNotBlank() }
    }

    suspend fun completeManualPairing(
        vaultBaseUrl: String,
        pairingCode: String,
        deviceId: String,
        displayName: String,
        devicePubkeyHex: String,
        expectedVaultPubkey: String? = null,
        allowDebugLoopbackHttp: Boolean = false,
    ): VaultSyncCredentials = withContext(Dispatchers.IO) {
        val parsedUrl = vaultBaseUrl.trim().trimEnd('/').toHttpUrl()
        val effectiveAllowLoopback = BuildConfig.DEBUG && allowDebugLoopbackHttp
        validateVaultBaseUrl(
            base = parsedUrl,
            allowDebugLoopbackHttp = effectiveAllowLoopback,
            label = "Vault pairing endpoint",
        )
        val normalizedCode = AccountCrypto.normalizeCodeDigits(pairingCode)
        require(normalizedCode.length == 8) {
            "Pairing code must be 8 characters (XXXX-XXXX)"
        }
        val normalizedDevicePubkeyHex = AccountCrypto.normalizeX25519PubkeyHex(devicePubkeyHex)
        val endpoint = parsedUrl.newBuilder()
            .addPathSegments("api/v1/devices/pair/complete")
            .build()
        val payload = ManualPairCompleteRequest(
            code = normalizedCode,
            deviceId = deviceId,
            ecosystem = "android",
            displayName = displayName.trim().take(80).ifEmpty { "Android Phone" },
            devicePubkeyX25519 = normalizedDevicePubkeyHex,
        )
        val request = Request.Builder()
            .url(endpoint)
            .post(vaultAccountJson.encodeToString(payload).toRequestBody(plainJsonMediaType))
            .header("Accept", "application/json")
            .build()

        http.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val parsedErr = runCatching {
                    vaultAccountJson.decodeFromString<ApiErrorEnvelope>(rawBody)
                }.getOrNull()
                throw VaultDeviceHttpException(
                    statusCode = response.code,
                    errorCode = parsedErr?.code?.takeIf { it.isNotBlank() },
                    message = parsedErr?.error?.takeIf { it.isNotBlank() }
                        ?: "Manual pairing failed (${response.code})",
                )
            }
            val result = vaultAccountJson.decodeFromString<ManualPairCompleteResponse>(rawBody)
            if (result.deviceToken.isBlank()) {
                throw IOException("Vault pairing response did not include a device token")
            }
            val returnedVaultHex = AccountCrypto.normalizeX25519PubkeyHex(result.vaultPubkeyX25519)
            if (!expectedVaultPubkey.isNullOrBlank()) {
                val expectedHex = AccountCrypto.normalizeX25519PubkeyHex(expectedVaultPubkey)
                if (!AccountCrypto.constantTimeEquals(returnedVaultHex, expectedHex)) {
                    throw IOException("Vault public key did not match the scanned pairing QR code")
                }
            }
            VaultSyncCredentials(
                baseUrl = parsedUrl.toString().trimEnd('/'),
                deviceId = result.deviceId.ifBlank { deviceId },
                deviceToken = result.deviceToken,
                vaultPublicKeyHex = returnedVaultHex,
                allowDebugLoopbackHttp = effectiveAllowLoopback,
            )
        }
    }
}
