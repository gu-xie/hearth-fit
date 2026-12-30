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
)

internal enum class VaultChoice(val wire: String) {
    KeepAccepted("keep_accepted"), ApplyIncoming("apply_incoming")
}

@Serializable private data class InboxResponse(val conflicts: List<VaultConflict>)
@Serializable private data class Resolution(val ok: Boolean, val conflict: VaultConflict)

// Use the paired device token, never the owner API. A failed request leaves both choices visible.
internal class VaultConflictInbox(
    base: HttpUrl,
    private val deviceToken: () -> String,
    client: OkHttpClient = OkHttpClient(),
) {
    init { require(base.isHttps) }
    private val http = client.newBuilder().followRedirects(false).build()
    private val endpoint = base.newBuilder().addPathSegments("api/v1/sync/conflicts").build()
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val pending = MutableStateFlow<List<VaultConflict>>(emptyList())
    val conflicts = pending.asStateFlow()

    private suspend fun send(request: Request.Builder) = withContext(Dispatchers.IO) {
        val token = deviceToken().also { require(it.isNotBlank()) }
        http.newCall(request.header("Authorization", "Bearer $token").build()).execute().use {
            if (!it.isSuccessful) throw IOException("Vault conflict request failed (${it.code})")
            it.body?.string() ?: throw IOException("Missing conflict response")
        }
    }

    suspend fun refresh() = lock.withLock {
        val url = endpoint.newBuilder().addQueryParameter("status", "open")
            .addQueryParameter("entity_type", "triage_decision").build()
        val body = send(Request.Builder().url(url))
        pending.value = json.decodeFromString<InboxResponse>(body).conflicts.filter { it.status == "open" }
    }

    suspend fun resolve(item: VaultConflict, choice: VaultChoice) = lock.withLock {
        require(item in pending.value && item.id.matches(Regex("[A-Za-z0-9_-]+")))
        val url = endpoint.newBuilder().addPathSegment(item.id).addPathSegment("resolve").build()
        val payload = """{"choice":"${choice.wire}"}""".toRequestBody("application/json".toMediaType())
        val reply = json.decodeFromString<Resolution>(send(Request.Builder().url(url).post(payload)))
        check(reply.ok && reply.conflict.id == item.id && reply.conflict.status == "resolved_${choice.wire}")
        pending.value = pending.value - item
        reply.conflict
    }
}
