package app.hearthfit.android.ui.health

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val PULSEBRIDGE_E2EE_MEDIA_TYPE = "application/vnd.pulsebridge.e2ee+json"
private const val CANONICAL_FEED_PATH = "/api/v1/sync/canonical/feed"
private const val CANONICAL_CONFLICTS_PREFIX = "/api/v1/sync/canonical/triage/conflicts"
private val CONFLICT_ID_REGEX = Regex("^[A-Za-z0-9_-]+$")
private val unifiedConflictJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal enum class ConflictKind {
    SyncConflict,
    CanonicalTriage,
}

internal enum class UnifiedConflictChoice {
    First,
    Second,
}

internal enum class CanonicalTriageResolution(
    val wire: String,
    val expectedStatus: String,
) {
    ApplyFirst("apply_first", "resolved_first"),
    ApplySecond("apply_second", "resolved_second"),
}

internal data class ConflictOption(
    val deviceId: String,
    val label: String,
    val rawSummary: String,
    val timestamp: String? = null,
)

internal data class UnifiedConflict(
    val id: String,
    val kind: ConflictKind,
    val targetKey: String,
    val first: ConflictOption,
    val second: ConflictOption,
    val syncConflict: VaultConflict? = null,
    val canonicalConflict: CanonicalTriageConflictWire? = null,
)

@Serializable
internal data class E2eeEnvelopeWire(
    val version: Int,
    @SerialName("device_id") val deviceId: String,
    @SerialName("ephemeral_pubkey_b64") val ephemeralPubkeyB64: String,
    @SerialName("nonce_b64") val nonceB64: String,
    @SerialName("ciphertext_b64") val ciphertextB64: String,
)

@Serializable
internal data class TriageConflictProposalWire(
    @SerialName("device_id") val deviceId: String,
    @SerialName("mutation_id") val mutationId: String,
    val action: JsonElement,
    @SerialName("decided_at") val decidedAt: String,
)

@Serializable
internal data class CanonicalTriageConflictWire(
    @SerialName("conflict_id") val conflictId: String,
    @SerialName("target_key") val targetKey: String,
    @SerialName("base_revision") val baseRevision: Long,
    @SerialName("proposal_a") val proposalA: TriageConflictProposalWire,
    @SerialName("proposal_b") val proposalB: TriageConflictProposalWire,
    val status: String,
    @SerialName("resolved_action") val resolvedAction: JsonElement? = null,
    @SerialName("resolved_by_device_id") val resolvedByDeviceId: String? = null,
    @SerialName("created_revision") val createdRevision: Long,
    @SerialName("resolved_revision") val resolvedRevision: Long? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("resolved_at") val resolvedAt: String? = null,
)

@Serializable
internal data class CanonicalFeedConflictsWire(
    @SerialName("vault_revision") val vaultRevision: Long = 0,
    @SerialName("triage_conflicts") val triageConflicts: List<CanonicalTriageConflictWire> = emptyList(),
)

@Serializable
internal data class ResolveCanonicalTriageConflictRequestWire(
    @SerialName("mutation_id") val mutationId: String? = null,
    val resolution: String,
    @SerialName("decided_at") val decidedAt: String? = null,
)

@Serializable
internal data class ResolveCanonicalTriageConflictResponseWire(
    @SerialName("vault_revision") val vaultRevision: Long,
    val conflict: CanonicalTriageConflictWire,
    @SerialName("applied_decision_id") val appliedDecisionId: String? = null,
)

@Serializable
private data class VaultErrorEnvelopeWire(
    val error: String? = null,
    val message: String? = null,
)

internal class CanonicalTriageHttpException(
    val statusCode: Int,
    val errorCode: String? = null,
    override val message: String,
) : IOException(message)

internal class UnifiedConflictRefreshException(
    val errors: Map<ConflictKind, Throwable>,
) : IOException(
    "Conflict inbox refresh failed for ${errors.keys.joinToString()}: " +
        errors.entries.joinToString("; ") { "${it.key}=${it.value.message ?: it.value::class.simpleName}" },
    errors.values.firstOrNull(),
)

// Pluggable sender-authenticated v2 E2EE codec for `/api/v1/sync/canonical/` endpoints.
// Live paired transports seal/open v2 `E2eeEnvelopeWire` payloads bound to `(method, path)`
// without ever bypassing mandatory E2EE framing.
internal interface CanonicalE2eeCodec {
    fun seal(method: String, path: String, plaintext: ByteArray): ByteArray
    fun open(method: String, path: String, envelopeBytes: ByteArray): ByteArray
}

internal interface CanonicalTriageConflictTransport {
    suspend fun fetchOpenConflicts(): List<CanonicalTriageConflictWire>

    suspend fun resolveConflict(
        conflictId: String,
        resolution: CanonicalTriageResolution,
        mutationId: String,
        decidedAt: String? = null,
    ): ResolveCanonicalTriageConflictResponseWire
}

/**
 * HTTPS-only device-authenticated transport for `/api/v1/sync/canonical/feed` and
 * `/api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve`.
 *
 * Security invariants:
 * - Requires HTTPS base URL and disables HTTP/SSL redirects.
 * - Authenticates strictly with paired device Bearer token (never owner headers or owner tokens).
 * - Enforces mandatory `application/vnd.pulsebridge.e2ee+json` v2 E2EE framing on requests and responses.
 */
internal class HttpCanonicalTriageConflictTransport(
    base: HttpUrl,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
) : CanonicalTriageConflictTransport {
    init {
        require(base.isHttps) { "Canonical triage conflict endpoint must use HTTPS" }
    }

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val feedEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/canonical/feed")
        .build()

    private val conflictsEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/canonical/triage/conflicts")
        .build()

    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

    override suspend fun fetchOpenConflicts(): List<CanonicalTriageConflictWire> {
        val decrypted = sendEncrypted(
            method = "GET",
            canonicalPath = CANONICAL_FEED_PATH,
            request = Request.Builder().url(feedEndpoint).get(),
        )
        val feed = unifiedConflictJson.decodeFromString<CanonicalFeedConflictsWire>(decrypted)
        return feed.triageConflicts.filter { it.status == "open" }
    }

    override suspend fun resolveConflict(
        conflictId: String,
        resolution: CanonicalTriageResolution,
        mutationId: String,
        decidedAt: String?,
    ): ResolveCanonicalTriageConflictResponseWire {
        require(CONFLICT_ID_REGEX.matches(conflictId)) {
            "Invalid canonical triage conflict_id: $conflictId"
        }
        require(mutationId.isNotBlank()) { "mutation_id must not be blank" }

        val canonicalPath = "$CANONICAL_CONFLICTS_PREFIX/$conflictId/resolve"
        val url = conflictsEndpoint.newBuilder()
            .addPathSegment(conflictId)
            .addPathSegment("resolve")
            .build()

        val requestPayload = ResolveCanonicalTriageConflictRequestWire(
            mutationId = mutationId,
            resolution = resolution.wire,
            decidedAt = decidedAt?.takeIf { it.isNotBlank() },
        )
        val plaintext = unifiedConflictJson.encodeToString(requestPayload).encodeToByteArray()
        val sealedBody = e2eeCodec.seal("POST", canonicalPath, plaintext)
        val request = Request.Builder()
            .url(url)
            .post(sealedBody.toRequestBody(e2eeMediaType))

        val decrypted = sendEncrypted(
            method = "POST",
            canonicalPath = canonicalPath,
            request = request,
        )
        val response = unifiedConflictJson.decodeFromString<ResolveCanonicalTriageConflictResponseWire>(decrypted)
        check(
            response.conflict.conflictId == conflictId &&
                response.conflict.status == resolution.expectedStatus,
        ) {
            "Unexpected canonical triage resolution response for $conflictId: status=${response.conflict.status}"
        }
        return response
    }

    private suspend fun sendEncrypted(
        method: String,
        canonicalPath: String,
        request: Request.Builder,
    ): String = withContext(Dispatchers.IO) {
        val token = deviceToken().also {
            require(it.isNotBlank()) { "Device bearer token must not be blank" }
        }
        val built = request
            .header("Authorization", "Bearer $token")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()

        http.newCall(built).execute().use { response ->
            val rawBytes = response.body?.bytes()
                ?: throw IOException("Missing canonical triage response body")
            if (!response.isSuccessful) {
                val parsed = runCatching {
                    unifiedConflictJson.decodeFromString<VaultErrorEnvelopeWire>(rawBytes.decodeToString())
                }.getOrNull()
                val detail = listOfNotNull(parsed?.error, parsed?.message).joinToString(": ")
                val suffix = if (detail.isNotBlank()) " ($detail)" else ""
                throw CanonicalTriageHttpException(
                    statusCode = response.code,
                    errorCode = parsed?.error,
                    message = "Canonical triage request failed (${response.code})$suffix",
                )
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE)) {
                throw IOException(
                    "Canonical triage response must use $PULSEBRIDGE_E2EE_MEDIA_TYPE, got '$contentType'",
                )
            }
            e2eeCodec.open(method, canonicalPath, rawBytes).decodeToString()
        }
    }
}

/**
 * Unified Android conflict inbox surfacing BOTH:
 * - Kind 1 (`ConflictKind.SyncConflict`): legacy sync conflicts via `VaultConflictInbox`
 *   (`/api/v1/sync/conflicts` -> `/api/v1/sync/conflicts/{id}/resolve`), and
 * - Kind 2 (`ConflictKind.CanonicalTriage`): canonical triage conflicts via `CanonicalTriageConflictTransport`
 *   (`/api/v1/sync/canonical/feed` -> `/api/v1/sync/canonical/triage/conflicts/{id}/resolve`).
 *
 * Neither offline decision ever wins automatically; any failure retains both choices visible.
 */
internal class UnifiedConflictInbox(
    private val syncInbox: VaultConflictInbox? = null,
    private val canonicalTransport: CanonicalTriageConflictTransport? = null,
    private val mutationIdGenerator: () -> String = { "resolve-${UUID.randomUUID()}" },
    private val decidedAtProvider: () -> String? = { null },
) {
    init {
        require(syncInbox != null || canonicalTransport != null) {
            "UnifiedConflictInbox requires at least one conflict source"
        }
    }

    private val lock = Mutex()
    private var canonicalPending: List<CanonicalTriageConflictWire> = emptyList()
    private val pending = MutableStateFlow<List<UnifiedConflict>>(emptyList())
    private val refreshErrors = MutableStateFlow<Map<ConflictKind, Throwable>>(emptyMap())

    val conflicts: StateFlow<List<UnifiedConflict>> = pending.asStateFlow()
    val lastRefreshErrors: StateFlow<Map<ConflictKind, Throwable>> = refreshErrors.asStateFlow()

    init {
        republishLocked()
    }

    suspend fun refresh() = lock.withLock {
        val errors = linkedMapOf<ConflictKind, Throwable>()

        syncInbox?.let { inbox ->
            runCatching { inbox.refresh() }
                .onFailure { errors[ConflictKind.SyncConflict] = it }
        }

        canonicalTransport?.let { transport ->
            runCatching { transport.fetchOpenConflicts() }
                .onSuccess { fetched ->
                    canonicalPending = fetched.filter { it.status == "open" }
                }
                .onFailure { errors[ConflictKind.CanonicalTriage] = it }
        }

        republishLocked()
        refreshErrors.value = errors.toMap()

        if (errors.isNotEmpty()) {
            throw UnifiedConflictRefreshException(errors.toMap())
        }
    }

    suspend fun resolve(
        item: UnifiedConflict,
        choice: UnifiedConflictChoice,
    ): UnifiedConflict = lock.withLock {
        require(CONFLICT_ID_REGEX.matches(item.id)) {
            "Invalid conflict_id: ${item.id}"
        }

        when (item.kind) {
            ConflictKind.SyncConflict -> {
                val inbox = requireNotNull(syncInbox) {
                    "SyncConflict source is not configured"
                }
                val current = inbox.conflicts.value.firstOrNull { it.id == item.id }
                    ?: throw IllegalArgumentException("Open sync conflict not found: ${item.id}")
                val vaultChoice = when (choice) {
                    UnifiedConflictChoice.First -> VaultChoice.KeepAccepted
                    UnifiedConflictChoice.Second -> VaultChoice.ApplyIncoming
                }
                val resolved = inbox.resolve(current, vaultChoice)
                republishLocked()
                item.copy(syncConflict = resolved)
            }

            ConflictKind.CanonicalTriage -> {
                val transport = requireNotNull(canonicalTransport) {
                    "CanonicalTriage source is not configured"
                }
                val current = canonicalPending.firstOrNull { it.conflictId == item.id }
                    ?: throw IllegalArgumentException("Open canonical triage conflict not found: ${item.id}")
                val resolution = when (choice) {
                    UnifiedConflictChoice.First -> CanonicalTriageResolution.ApplyFirst
                    UnifiedConflictChoice.Second -> CanonicalTriageResolution.ApplySecond
                }
                val mutationId = mutationIdGenerator().also {
                    require(it.isNotBlank()) { "mutation_id must not be blank" }
                }
                val response = transport.resolveConflict(
                    conflictId = current.conflictId,
                    resolution = resolution,
                    mutationId = mutationId,
                    decidedAt = decidedAtProvider(),
                )
                check(
                    response.conflict.conflictId == current.conflictId &&
                        response.conflict.status == resolution.expectedStatus,
                ) {
                    "Canonical triage conflict ${current.conflictId} was not confirmed as ${resolution.expectedStatus}"
                }
                canonicalPending = canonicalPending.filterNot { it.conflictId == current.conflictId }
                republishLocked()
                item.copy(canonicalConflict = response.conflict)
            }
        }
    }

    private fun republishLocked() {
        val syncItems = syncInbox?.conflicts?.value.orEmpty()
            .filter { it.status == "open" }
            .map { it.toUnifiedConflict() }
        val canonicalItems = canonicalPending
            .filter { it.status == "open" }
            .map { it.toUnifiedConflict() }

        val deduped = LinkedHashMap<Pair<ConflictKind, String>, UnifiedConflict>()
        for (item in syncItems + canonicalItems) {
            deduped.putIfAbsent(item.kind to item.id, item)
        }
        pending.value = deduped.values.sortedWith(
            compareBy<UnifiedConflict>({ it.kind.ordinal }, { it.targetKey }, { it.id }),
        )
    }
}

private fun VaultConflict.toUnifiedConflict(): UnifiedConflict = UnifiedConflict(
    id = id,
    kind = ConflictKind.SyncConflict,
    targetKey = pair,
    first = ConflictOption(
        deviceId = acceptedDevice,
        label = formatSyncActionLabel(accepted),
        rawSummary = accepted,
        timestamp = null,
    ),
    second = ConflictOption(
        deviceId = incomingDevice,
        label = formatSyncActionLabel(incoming),
        rawSummary = incoming,
        timestamp = null,
    ),
    syncConflict = this,
    canonicalConflict = null,
)

private fun CanonicalTriageConflictWire.toUnifiedConflict(): UnifiedConflict = UnifiedConflict(
    id = conflictId,
    kind = ConflictKind.CanonicalTriage,
    targetKey = targetKey,
    first = proposalA.toConflictOption(),
    second = proposalB.toConflictOption(),
    syncConflict = null,
    canonicalConflict = this,
)

private fun TriageConflictProposalWire.toConflictOption(): ConflictOption = ConflictOption(
    deviceId = deviceId,
    label = formatCanonicalActionLabel(action),
    rawSummary = formatCanonicalActionSummary(action),
    timestamp = decidedAt,
)

private fun formatSyncActionLabel(raw: String): String = when (raw.trim().lowercase()) {
    "pair" -> "Pair workouts"
    "keep_separate" -> "Keep separate"
    "undo" -> "Undo decision"
    else -> raw.trim().ifEmpty { "Unknown decision" }
}

private fun formatCanonicalActionLabel(action: JsonElement): String {
    val obj = action as? JsonObject ?: return (action as? JsonPrimitive)?.contentOrNull ?: action.toString()
    val variant = obj.keys.firstOrNull() ?: return "Unknown action"
    return when (variant) {
        "Merge" -> "Merge workouts"
        "KeepSeparate" -> "Keep separate"
        "Split" -> "Split workout"
        "SetManualPrimary" -> "Set primary source"
        "Undo" -> "Undo decision"
        else -> variant
    }
}

private fun formatCanonicalActionSummary(action: JsonElement): String {
    val obj = action as? JsonObject ?: return action.toString()
    val variant = obj.keys.firstOrNull() ?: return action.toString()
    val body = runCatching { obj[variant]?.jsonObject }.getOrNull() ?: return action.toString()

    return when (variant) {
        "Merge" -> {
            val keys = formatRecordKeys(body["keys"])
            val primary = formatSingleRecordKey(body["manual_primary"])
            if (primary != null) {
                "Merge ($keys; primary=$primary)"
            } else {
                "Merge ($keys)"
            }
        }

        "KeepSeparate" -> "KeepSeparate (${formatRecordKeys(body["keys"])})"
        "Split" -> "Split (${body["canonical_id"]?.jsonPrimitive?.contentOrNull.orEmpty()})"
        "SetManualPrimary" -> {
            val cid = body["canonical_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val primary = formatSingleRecordKey(body["primary_key"]).orEmpty()
            "SetManualPrimary ($cid -> $primary)"
        }

        "Undo" -> "Undo (${body["decision_id"]?.jsonPrimitive?.contentOrNull.orEmpty()})"
        else -> action.toString()
    }
}

private fun formatRecordKeys(element: JsonElement?): String {
    val array = runCatching { element?.jsonArray }.getOrNull() ?: return ""
    return array.mapNotNull { formatSingleRecordKey(it) }.joinToString(", ")
}

private fun formatSingleRecordKey(element: JsonElement?): String? {
    val obj = element as? JsonObject ?: return null
    val ecosystem = obj["ecosystem"]?.jsonPrimitive?.contentOrNull ?: return null
    val originId = obj["origin_record_id"]?.jsonPrimitive?.contentOrNull ?: return null
    return "$ecosystem:$originId"
}
