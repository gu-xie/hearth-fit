package app.hearthfit.android.ui.health

import app.hearthfit.core.TrainingSyncConflictRecord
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
import kotlinx.serialization.json.JsonNull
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
private const val SYNC_CONFLICTS_PATH = "/api/v1/sync/conflicts"
private const val CANONICAL_FEED_PATH = "/api/v1/sync/canonical/feed"
private const val CANONICAL_CONFLICTS_PREFIX = "/api/v1/sync/canonical/triage/conflicts"
private const val TRIAGE_DECISION_ENTITY_TYPE = "triage_decision"
private val CONFLICT_ID_REGEX = Regex("^[A-Za-z0-9_-]+$")
private val unifiedConflictJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal enum class ConflictKind {
    SyncConflict,
    TrainingField,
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
    val trainingConflict: TrainingFieldConflictWire? = null,
    val entityType: String? = null,
    val fieldName: String? = null,
    val conflictReason: String? = null,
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
internal data class TrainingFieldConflictWire(
    @SerialName("conflict_id") val conflictId: String,
    @SerialName("entity_type") val entityType: String,
    @SerialName("entity_id") val entityId: String,
    @SerialName("field_name") val fieldName: String,
    @SerialName("conflict_kind") val conflictKind: String,
    @SerialName("base_revision") val baseRevision: Long = 0,
    @SerialName("accepted_revision") val acceptedRevision: Long = 0,
    @SerialName("accepted_value") val acceptedValue: JsonElement,
    @SerialName("accepted_by_device_id") val acceptedByDeviceId: String,
    @SerialName("incoming_value") val incomingValue: JsonElement,
    @SerialName("incoming_by_device_id") val incomingByDeviceId: String,
    @SerialName("incoming_mutation_id") val incomingMutationId: String = "",
    val status: String,
    @SerialName("resolved_value") val resolvedValue: JsonElement? = null,
    @SerialName("resolved_by_device_id") val resolvedByDeviceId: String? = null,
    @SerialName("resolved_revision") val resolvedRevision: Long? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("resolved_at") val resolvedAt: String? = null,
)

@Serializable
internal data class TrainingConflictListResponseWire(
    @SerialName("current_revision") val currentRevision: Long = 0,
    @SerialName("open_count") val openCount: Int = 0,
    val conflicts: List<TrainingFieldConflictWire> = emptyList(),
)

@Serializable
internal data class ResolveTrainingConflictRequestWire(
    val choice: String,
)

@Serializable
internal data class ResolveTrainingConflictResponseWire(
    val ok: Boolean,
    @SerialName("vault_revision") val vaultRevision: Long = 0,
    val conflict: TrainingFieldConflictWire,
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

// Sender-authenticated v2 E2EE codec for `/api/v1/sync/canonical/` and relayed `/api/v1/sync/` endpoints.
// Production callers use `PulseBridgeE2eeV2Codec` (Noise-IK dual-DH X25519 + HKDF-SHA256 + XChaCha20-Poly1305)
// without ever bypassing mandatory v2 E2EE framing.
internal interface CanonicalE2eeCodec {
    fun seal(method: String, path: String, plaintext: ByteArray): ByteArray
    fun open(method: String, path: String, envelopeBytes: ByteArray): ByteArray
}

internal interface TrainingFieldConflictTransport {
    suspend fun fetchOpenConflicts(): List<TrainingFieldConflictWire>

    suspend fun resolveConflict(
        conflictId: String,
        choice: VaultChoice,
    ): ResolveTrainingConflictResponseWire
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
 * HTTPS-only, mandatory v2 E2EE device-authenticated transport for non-triage training-field conflicts
 * (`/api/v1/sync/conflicts?status=open` and `/api/v1/sync/conflicts/{conflict_id}/resolve`).
 *
 * Security invariants:
 * - Filters out `entity_type == "triage_decision"` so there is zero overlap with `VaultConflictInbox`.
 * - Fails closed on plaintext: ALWAYS sends `x-pulsebridge-e2ee: 1`, seals POST requests as
 *   `application/vnd.pulsebridge.e2ee+json`, and rejects any non-E2EE GET/POST response.
 */
internal class HttpTrainingFieldConflictTransport(
    base: HttpUrl,
    private val deviceToken: () -> String,
    private val e2eeCodec: CanonicalE2eeCodec,
    client: OkHttpClient = OkHttpClient(),
    allowDebugLoopbackHttp: Boolean = false,
) : TrainingFieldConflictTransport {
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
            label = "Training conflict endpoint",
        )
    }

    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val conflictsEndpoint = base.newBuilder()
        .addPathSegments("api/v1/sync/conflicts")
        .build()

    private val e2eeMediaType = PULSEBRIDGE_E2EE_MEDIA_TYPE.toMediaType()

    override suspend fun fetchOpenConflicts(): List<TrainingFieldConflictWire> {
        val url = conflictsEndpoint.newBuilder()
            .addQueryParameter("status", "open")
            .build()
        val body = sendEncrypted(
            method = "GET",
            canonicalPath = SYNC_CONFLICTS_PATH,
            request = Request.Builder().url(url).get(),
        )
        return unifiedConflictJson.decodeFromString<TrainingConflictListResponseWire>(body)
            .conflicts
            .filter { it.status == "open" && it.entityType != TRIAGE_DECISION_ENTITY_TYPE }
    }

    override suspend fun resolveConflict(
        conflictId: String,
        choice: VaultChoice,
    ): ResolveTrainingConflictResponseWire {
        require(CONFLICT_ID_REGEX.matches(conflictId)) {
            "Invalid training conflict_id: $conflictId"
        }
        val canonicalPath = "$SYNC_CONFLICTS_PATH/$conflictId/resolve"
        val url = conflictsEndpoint.newBuilder()
            .addPathSegment(conflictId)
            .addPathSegment("resolve")
            .build()
        val plaintext = unifiedConflictJson
            .encodeToString(ResolveTrainingConflictRequestWire(choice = choice.wire))
            .encodeToByteArray()

        val sealedBody = e2eeCodec.seal("POST", canonicalPath, plaintext)
        val body = sendEncrypted(
            method = "POST",
            canonicalPath = canonicalPath,
            request = Request.Builder().url(url).post(sealedBody.toRequestBody(e2eeMediaType)),
        )
        val response = unifiedConflictJson.decodeFromString<ResolveTrainingConflictResponseWire>(body)
        val expectedStatus = "resolved_${choice.wire}"
        check(
            response.ok &&
                response.conflict.conflictId == conflictId &&
                response.conflict.status == expectedStatus,
        ) {
            "Unexpected training conflict resolution response for $conflictId: ok=${response.ok}, status=${response.conflict.status}"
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
            .header("x-pulsebridge-e2ee", "1")
            .header("Accept", PULSEBRIDGE_E2EE_MEDIA_TYPE)
            .build()

        http.newCall(built).execute().use { response ->
            val rawBytes = response.body?.bytes()
                ?: throw IOException("Missing training conflict response body")
            if (!response.isSuccessful) {
                val parsed = runCatching {
                    unifiedConflictJson.decodeFromString<VaultErrorEnvelopeWire>(rawBytes.decodeToString())
                }.getOrNull()
                val detail = listOfNotNull(parsed?.error, parsed?.message).joinToString(": ")
                val suffix = if (detail.isNotBlank()) " ($detail)" else ""
                throw CanonicalTriageHttpException(
                    statusCode = response.code,
                    errorCode = parsed?.error,
                    message = "Training conflict request failed (${response.code})$suffix",
                )
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (!contentType.startsWith(PULSEBRIDGE_E2EE_MEDIA_TYPE)) {
                throw IOException(
                    "Training conflict E2EE response must use $PULSEBRIDGE_E2EE_MEDIA_TYPE, got '$contentType'",
                )
            }
            e2eeCodec.open(method, canonicalPath, rawBytes).decodeToString()
        }
    }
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
    allowDebugLoopbackHttp: Boolean = false,
) : CanonicalTriageConflictTransport {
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
            label = "Canonical triage conflict endpoint",
        )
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
 * Unified Android conflict inbox surfacing ALL THREE conflict classes:
 * - Kind 1 (`ConflictKind.SyncConflict`): legacy triage sync conflicts via `VaultConflictInbox`
 *   (`/api/v1/sync/conflicts?status=open&entity_type=triage_decision` -> `/api/v1/sync/conflicts/{id}/resolve`),
 * - Kind 2 (`ConflictKind.TrainingField`): concurrent training-field edits & stale updates on deleted entities
 *   via `TrainingFieldConflictTransport` (`/api/v1/sync/conflicts?status=open` excluding `triage_decision` ->
 *   `/api/v1/sync/conflicts/{id}/resolve`), and
 * - Kind 3 (`ConflictKind.CanonicalTriage`): canonical triage conflicts via `CanonicalTriageConflictTransport`
 *   (`/api/v1/sync/canonical/feed` -> `/api/v1/sync/canonical/triage/conflicts/{id}/resolve`).
 *
 * The controller settles legacy field edits privately. Only ambiguous recordings need review.
 */
internal class UnifiedConflictInbox(
    private val syncInbox: VaultConflictInbox? = null,
    private val canonicalTransport: CanonicalTriageConflictTransport? = null,
    private val mutationIdGenerator: () -> String = { "resolve-${UUID.randomUUID()}" },
    private val decidedAtProvider: () -> String? = { null },
    private val trainingTransport: TrainingFieldConflictTransport? = null,
) {
    init {
        require(syncInbox != null || trainingTransport != null || canonicalTransport != null) {
            "UnifiedConflictInbox requires at least one conflict source"
        }
    }

    private val lock = Mutex()
    private var trainingPending: List<TrainingFieldConflictWire> = emptyList()
    private var canonicalPending: List<CanonicalTriageConflictWire> = emptyList()
    private val pending = MutableStateFlow<List<UnifiedConflict>>(emptyList())
    private val refreshErrors = MutableStateFlow<Map<ConflictKind, Throwable>>(emptyMap())

    val conflicts: StateFlow<List<UnifiedConflict>> = pending.asStateFlow()
    val lastRefreshErrors: StateFlow<Map<ConflictKind, Throwable>> = refreshErrors.asStateFlow()

    init {
        republishLocked()
    }

    // The training pull includes every open conflict, even for an unchanged cursor.
    // An empty snapshot clears both inboxes. Only standalone refreshes need separate GETs.
    suspend fun refresh(pulled: List<TrainingSyncConflictRecord>? = null) = lock.withLock {
        val errors = linkedMapOf<ConflictKind, Throwable>()

        syncInbox?.let { inbox ->
            runCatching {
                if (pulled == null) {
                    inbox.refresh()
                } else {
                    val triage = pulled.filter { it.status == "open" && it.entityType == TRIAGE_DECISION_ENTITY_TYPE }
                    inbox.replaceFromPull(triage.map { it.toTriageConflict() })
                }
            }.onFailure { errors[ConflictKind.SyncConflict] = it }
        }

        trainingTransport?.let { transport ->
            runCatching {
                val fetched = pulled?.map { it.toTrainingConflict() } ?: transport.fetchOpenConflicts()
                trainingPending = fetched.filter { it.status == "open" && it.entityType != TRIAGE_DECISION_ENTITY_TYPE }
            }.onFailure { errors[ConflictKind.TrainingField] = it }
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

            ConflictKind.TrainingField -> {
                val transport = requireNotNull(trainingTransport) {
                    "TrainingField source is not configured"
                }
                val current = trainingPending.firstOrNull { it.conflictId == item.id }
                    ?: throw IllegalArgumentException("Open training conflict not found: ${item.id}")
                val vaultChoice = when (choice) {
                    UnifiedConflictChoice.First -> VaultChoice.KeepAccepted
                    UnifiedConflictChoice.Second -> VaultChoice.ApplyIncoming
                }
                val expectedStatus = "resolved_${vaultChoice.wire}"
                val response = transport.resolveConflict(
                    conflictId = current.conflictId,
                    choice = vaultChoice,
                )
                check(
                    response.ok &&
                        response.conflict.conflictId == current.conflictId &&
                        response.conflict.status == expectedStatus,
                ) {
                    "Training conflict ${current.conflictId} was not confirmed as $expectedStatus"
                }
                trainingPending = trainingPending.filterNot { it.conflictId == current.conflictId }
                republishLocked()
                item.copy(trainingConflict = response.conflict)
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
        val trainingItems = trainingPending
            .filter { it.status == "open" && it.entityType != TRIAGE_DECISION_ENTITY_TYPE }
            .map { it.toUnifiedConflict() }
        val canonicalItems = canonicalPending
            .filter { it.status == "open" }
            .map { it.toUnifiedConflict() }

        val deduped = LinkedHashMap<Pair<ConflictKind, String>, UnifiedConflict>()
        for (item in syncItems + trainingItems + canonicalItems) {
            deduped.putIfAbsent(item.kind to item.id, item)
        }
        pending.value = deduped.values.sortedWith(
            compareBy<UnifiedConflict>({ it.kind.ordinal }, { it.targetKey }, { it.id }),
        )
    }
}

private fun TrainingSyncConflictRecord.toTriageConflict() = VaultConflict(
    id = conflictId,
    pair = entityId,
    accepted = acceptedValue.jsonPrimitive.content,
    incoming = incomingValue.jsonPrimitive.content,
    acceptedDevice = acceptedByDeviceId,
    incomingDevice = incomingByDeviceId,
    status = status,
    acceptedName = acceptedDeviceName,
    incomingName = incomingDeviceName,
)

private fun TrainingSyncConflictRecord.toTrainingConflict() = TrainingFieldConflictWire(
    conflictId = conflictId,
    entityType = entityType,
    entityId = entityId,
    fieldName = fieldName,
    conflictKind = conflictKind,
    baseRevision = baseRevision,
    acceptedRevision = acceptedRevision,
    acceptedValue = acceptedValue,
    acceptedByDeviceId = acceptedByDeviceId,
    incomingValue = incomingValue,
    incomingByDeviceId = incomingByDeviceId,
    incomingMutationId = incomingMutationId,
    status = status,
    createdAt = createdAt,
)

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
    trainingConflict = null,
    entityType = TRIAGE_DECISION_ENTITY_TYPE,
    fieldName = "decision",
    conflictReason = "concurrent_field_edit",
)

private fun TrainingFieldConflictWire.toUnifiedConflict(): UnifiedConflict {
    val acceptedSummary = formatJsonValueSummary(acceptedValue)
    val incomingSummary = formatJsonValueSummary(incomingValue)
    return UnifiedConflict(
        id = conflictId,
        kind = ConflictKind.TrainingField,
        targetKey = "$entityType:$entityId.$fieldName",
        first = ConflictOption(
            deviceId = acceptedByDeviceId,
            label = formatTrainingFieldLabel(fieldName, acceptedValue, conflictKind, isAccepted = true),
            rawSummary = acceptedSummary,
            timestamp = createdAt,
        ),
        second = ConflictOption(
            deviceId = incomingByDeviceId,
            label = formatTrainingFieldLabel(fieldName, incomingValue, conflictKind, isAccepted = false),
            rawSummary = incomingSummary,
            timestamp = createdAt,
        ),
        syncConflict = null,
        canonicalConflict = null,
        trainingConflict = this,
        entityType = entityType,
        fieldName = fieldName,
        conflictReason = conflictKind,
    )
}

private fun CanonicalTriageConflictWire.toUnifiedConflict(): UnifiedConflict = UnifiedConflict(
    id = conflictId,
    kind = ConflictKind.CanonicalTriage,
    targetKey = targetKey,
    first = proposalA.toConflictOption(),
    second = proposalB.toConflictOption(),
    syncConflict = null,
    canonicalConflict = this,
    trainingConflict = null,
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

private fun formatTrainingFieldLabel(
    fieldName: String,
    value: JsonElement,
    conflictKind: String,
    isAccepted: Boolean,
): String {
    val summary = formatJsonValueSummary(value)
    if (conflictKind == "stale_update_on_deleted_entity") {
        return if (isAccepted && (value is JsonNull || summary.equals("deleted", ignoreCase = true))) {
            "Keep deleted"
        } else if (isAccepted) {
            "Keep current ($summary)"
        } else {
            "Restore edit ($summary)"
        }
    }
    val readableField = fieldName
        .split('_', '.')
        .filter { it.isNotBlank() }
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
        .ifEmpty { "Value" }
    return "$readableField: $summary"
}

private fun formatJsonValueSummary(value: JsonElement): String = when (value) {
    is JsonNull -> "null"
    is JsonPrimitive -> if (value.isString) value.content else value.toString()
    else -> value.toString()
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
