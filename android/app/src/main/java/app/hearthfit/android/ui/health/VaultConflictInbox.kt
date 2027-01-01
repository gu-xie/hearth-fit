package app.hearthfit.android.ui.health

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
internal data class VaultConflict(
    @SerialName("conflict_id") val id: String,
    @SerialName("entity_id") val pair: String,
    @SerialName("accepted_value") val accepted: String,
    @SerialName("incoming_value") val incoming: String,
    @SerialName("accepted_by_device_id") val acceptedDevice: String,
    @SerialName("incoming_by_device_id") val incomingDevice: String,
    val status: String,
    @SerialName("accepted_device_name") val acceptedName: String? = null,
    @SerialName("incoming_device_name") val incomingName: String? = null,
)

internal enum class VaultChoice(val wire: String) {
    KeepAccepted("keep_accepted"), ApplyIncoming("apply_incoming")
}

@Serializable private data class InboxResponse(val conflicts: List<VaultConflict>)
@Serializable private data class Resolution(val ok: Boolean, val conflict: VaultConflict)

private const val VAULT_SYNC_CONFLICTS_PATH = "/api/v1/sync/conflicts"

// Use the paired device token, never the owner API, and enforce mandatory v2 E2EE framing.
// Any HTTP, plaintext, or cryptographic failure fails closed and leaves both choices visible.
internal class VaultConflictInbox(
    base: HttpUrl,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
) {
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
            label = "Vault conflict inbox endpoint",
        )
    }
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val endpoint = base.newBuilder().addPathSegments("api/v1/sync/conflicts").build()
    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val pending = MutableStateFlow<List<VaultConflict>>(emptyList())
    val conflicts = pending.asStateFlow()

    private suspend fun send(
        method: String,
        canonicalPath: String,
        request: Request.Builder,
    ): String = withContext(Dispatchers.IO) {
        val token = deviceToken().also { require(it.isNotBlank()) }
        val built = request
            .header("Authorization", "Bearer $token")
            .header("x-pulsebridge-e2ee", "1")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()
        http.newCall(built).execute().use { response ->
            if (!response.isSuccessful) throw VaultHttpException(response.code)
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE, ignoreCase = true)) {
                throw IOException(
                    "Expected v2 E2EE response ($PULSEBRIDGE_E2EE_MEDIA_TYPE), got '$contentType'",
                )
            }
            val rawBody = response.body?.bytes() ?: throw IOException("Missing conflict response")
            e2eeCodec.open(method, canonicalPath, rawBody).decodeToString()
        }
    }

    suspend fun refresh() = lock.withLock {
        val url = endpoint.newBuilder().addQueryParameter("status", "open")
            .addQueryParameter("entity_type", "triage_decision").build()
        val body = send("GET", VAULT_SYNC_CONFLICTS_PATH, Request.Builder().url(url).get())
        pending.value = json.decodeFromString<InboxResponse>(body).conflicts.filter { it.status == "open" }
    }

    suspend fun resolve(item: VaultConflict, choice: VaultChoice) = lock.withLock {
        require(item in pending.value && item.id.matches(Regex("[A-Za-z0-9_-]+")))
        val canonicalPath = "$VAULT_SYNC_CONFLICTS_PATH/${item.id}/resolve"
        val url = endpoint.newBuilder().addPathSegment(item.id).addPathSegment("resolve").build()
        val rawPayload = """{"choice":"${choice.wire}"}""".encodeToByteArray()
        val sealedPayload = e2eeCodec.seal("POST", canonicalPath, rawPayload).toRequestBody(e2eeMediaType)
        val body = send("POST", canonicalPath, Request.Builder().url(url).post(sealedPayload))
        val reply = json.decodeFromString<Resolution>(body)
        check(reply.ok && reply.conflict.id == item.id && reply.conflict.status == "resolved_${choice.wire}")
        pending.value = pending.value - item
        reply.conflict
    }
}
