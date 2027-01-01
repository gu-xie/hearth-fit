package app.hearthfit.android.ui.health

import app.hearthfit.core.TrainingSyncTransport
import java.io.IOException
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private const val VAULT_TRAINING_PUSH_PATH = "/api/v1/sync/training/push"
private const val VAULT_TRAINING_PULL_PATH = "/api/v1/sync/training/pull"

/**
 * Device-authenticated, mandatory v2 E2EE transport for Hearth Fit training sync
 * (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`).
 * Enforces HTTPS, disables redirects, and fails closed on plaintext responses.
 */
internal class VaultSyncRevokedException(
    val statusCode: Int,
    message: String,
) : IOException(message)

internal class VaultProtocolException : IOException("Expected v2 E2EE response from the vault")

internal class VaultHttpException(val status: Int) : IOException("Vault request failed (HTTP $status)")

internal fun Throwable.isTransientSyncFailure(): Boolean = when (this) {
    is VaultSyncRevokedException, is VaultSyncRoutingException, is VaultProtocolException -> false
    is VaultHttpException -> status == 408 || status == 429 || status >= 500
    is VaultTrendsHttpException -> statusCode == 408 || statusCode == 429 || statusCode >= 500
    is CanonicalTriageHttpException -> statusCode == 408 || statusCode == 429 || statusCode >= 500
    // Includes DNS, socket/connect timeouts, network switches and TLS handshakes.
    is IOException -> true
    else -> false
}

internal class VaultOfflineException : IOException("Your Mac vault is offline. Sync will resume when it reconnects.")

internal class VaultSyncRoutingException(val statusCode: Int) : IOException(
    if (statusCode == 410) "Your Mac vault was unlinked." else "Your account now uses a different vault.",
)

internal class VaultTrainingSyncClient(
    base: HttpUrl,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
) : TrainingSyncTransport {
    constructor(
        base: HttpUrl,
        deviceToken: () -> String,
        localKeypair: E2eeKeypair,
        vaultPublicKeyHex: String,
        deviceId: String,
        client: OkHttpClient = OkHttpClient(),
        allowDebugLoopbackHttp: Boolean = false,
    ) : this(
        base = base,
        deviceToken = deviceToken,
        e2eeCodec = PulseBridgeE2eeV2Codec(
            localKeypair = localKeypair,
            peerPublicKeyHex = vaultPublicKeyHex,
            deviceId = deviceId,
        ),
        client = client,
        allowDebugLoopbackHttp = allowDebugLoopbackHttp,
    )

    constructor(
        base: HttpUrl,
        deviceToken: () -> String,
        keyStore: PhoneE2eeKeyStore,
        vaultPublicKeyHex: String,
        deviceId: String,
        client: OkHttpClient = OkHttpClient(),
        allowDebugLoopbackHttp: Boolean = false,
    ) : this(
        base = base,
        deviceToken = deviceToken,
        e2eeCodec = PulseBridgeE2eeV2Codec(
            keyStore = keyStore,
            peerPublicKeyHex = vaultPublicKeyHex,
            deviceId = deviceId,
        ),
        client = client,
        allowDebugLoopbackHttp = allowDebugLoopbackHttp,
    )

    init {
        validateVaultBaseUrl(
            base = base,
            allowDebugLoopbackHttp = allowDebugLoopbackHttp,
            label = "Vault training sync endpoint",
        )
    }

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val pushEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/training/push")
        .build()

    private val pullEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/training/pull")
        .build()

    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

    override suspend fun pushTraining(payloadJson: String): String = withContext(Dispatchers.IO) {
        // Sample the phone clock at this attempt, even when replaying a day-old batch.
        val batch = Json.parseToJsonElement(payloadJson).jsonObject
        val timed = JsonObject(batch + ("client_clock" to JsonPrimitive(Instant.now().toString())))
        val sealed = e2eeCodec.seal("POST", VAULT_TRAINING_PUSH_PATH, timed.toString().encodeToByteArray())
        val request = Request.Builder()
            .url(pushEndpoint)
            .post(sealed.toRequestBody(e2eeMediaType))
        execute("POST", VAULT_TRAINING_PUSH_PATH, request)
    }

    override suspend fun pullTraining(sinceRevision: Long): String = withContext(Dispatchers.IO) {
        require(sinceRevision >= 0L) { "sinceRevision must be non-negative" }
        val url = pullEndpoint.newBuilder()
            .addQueryParameter("since_revision", sinceRevision.toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
        execute("GET", VAULT_TRAINING_PULL_PATH, request)
    }

    private fun execute(
        method: String,
        canonicalPath: String,
        request: Request.Builder,
    ): String {
        val token = deviceToken().also { require(it.isNotBlank()) { "Device token must not be blank" } }
        val built = request
            .header("Authorization", "Bearer $token")
            .header("x-pulsebridge-e2ee", "1")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()
        http.newCall(built).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code == 401 || response.code == 403) {
                    throw VaultSyncRevokedException(
                        statusCode = response.code,
                        message = "Vault training sync request failed (${response.code})",
                    )
                }
                if (built.url.encodedPath.startsWith("/phone/")) {
                    when (response.code) {
                        409, 410 -> throw VaultSyncRoutingException(response.code)
                        503 -> throw VaultOfflineException()
                    }
                }
                throw VaultHttpException(response.code)
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true)) {
                throw VaultProtocolException()
            }
            val rawBody = response.body?.bytes() ?: throw IOException("Missing training sync response body")
            return e2eeCodec.open(method, canonicalPath, rawBody).decodeToString()
        }
    }
}
