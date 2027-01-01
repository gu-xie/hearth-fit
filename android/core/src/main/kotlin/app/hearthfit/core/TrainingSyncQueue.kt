package app.hearthfit.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID

internal val TrainingSyncQueueJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Describes a fail-closed training sync queue error (corrupt JSON, unsupported schema version,
 * or failed disk write). Never silently drops pending uploads or overwrites unreadable queue files.
 */
data class TrainingSyncQueueError(
    val message: String,
    val quarantinedFile: File? = null,
    val isTransientWriteError: Boolean = false,
    val cause: Throwable? = null,
)

class TrainingSyncQueueException(
    val queueError: TrainingSyncQueueError,
) : IOException(queueError.message, queueError.cause)

/**
 * Single queued mutation persisted on disk with a stable [mutationId] and [entityKey].
 * [op] holds the exact Vault `TrainingMutationOp` tagged JSON object (`{"kind": "...", ...}`).
 */
@Serializable
data class QueuedTrainingMutation(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("entity_key") val entityKey: String,
    @SerialName("base_revision") val baseRevision: Long,
    @SerialName("has_user_edit") val hasUserEdit: Boolean = true,
    @SerialName("changed_fields") val changedFields: List<String>? = null,
    val op: JsonObject,
    @SerialName("field_edits") val fieldEdits: Map<String, String>? = null,
) {
    val opKind: String
        get() = op["kind"]?.jsonPrimitive?.content.orEmpty()
}

/**
 * In-flight push batch persisted BEFORE issuing the HTTP POST so that crashing or
 * losing connectivity mid-request replays the exact same `batch_id` and `mutation_id`s
 * (`idempotent_replay: true` on Vault) with zero duplicates.
 */
@Serializable
data class InFlightTrainingBatch(
    @SerialName("batch_id") val batchId: String,
    @SerialName("client_sent_at") val clientSentAt: String,
    val mutations: List<QueuedTrainingMutation>,
)

/**
 * Crash-safe on-disk state for training sync: cursor, per-entity revisions,
 * first-start completion flag, in-flight batch, pending mutation queue, and
 * unpaired-edit tracking metadata.
 */
@Serializable
data class TrainingSyncQueueState(
    @SerialName("schema_version") val schemaVersion: Int = SUPPORTED_SCHEMA_VERSION,
    @SerialName("has_completed_initial_sync") val hasCompletedInitialSync: Boolean = false,
    @SerialName("last_pulled_revision") val lastPulledRevision: Long = 0L,
    @SerialName("entity_revisions") val entityRevisions: Map<String, Long> = emptyMap(),
    @SerialName("in_flight_batch") val inFlightBatch: InFlightTrainingBatch? = null,
    @SerialName("pending_mutations") val pendingMutations: List<QueuedTrainingMutation> = emptyList(),
    @SerialName("needs_reseed") val needsReseed: Boolean = false,
    @SerialName("last_tracked_log_sha256") val lastTrackedLogSha256: String? = null,
    @SerialName("synced_live_keys") val syncedLiveKeys: Set<String>? = null,
    @SerialName("last_synced_at") val lastSyncedAt: String? = null,
    @SerialName("vault_identity") val vaultIdentity: String? = null,
) {
    companion object {
        const val SUPPORTED_SCHEMA_VERSION: Int = 1
    }
}

/**
 * Atomic disk-persisted queue and cursor store for Hearth Fit training sync.
 *
 * Fail-closed guarantees:
 * - Never throws during construction if the on-disk queue file is corrupt or has an unsupported
 *   `schema_version`. Instead quarantines the bad file to a `.corrupt-...` sibling (never deleting
 *   or overwriting it), marks [isFailedClosed] = true, and exposes the error via [queueError] /
 *   [errorFlow] so the UI can show an inline sync error without crashing at launch.
 * - On any disk write error, preserves all pending / in-flight mutations in memory (never dropping
 *   pending uploads), fails closed, and surfaces the error via [errorFlow].
 */
class TrainingSyncQueueStore(
    val file: File?,
    private val now: () -> Instant = { Instant.now() },
    private val atomicWriter: ((File, ByteArray) -> Unit)? = null,
) {
    private val lock = Any()
    private var _state: TrainingSyncQueueState
    private var _queueError: TrainingSyncQueueError?
    private val _errorFlow: MutableStateFlow<TrainingSyncQueueError?>

    init {
        val loaded = loadFromDiskSafely(file, now)
        _state = loaded.state
        _queueError = loaded.error
        _errorFlow = MutableStateFlow(loaded.error)
    }

    val state: TrainingSyncQueueState
        get() = synchronized(lock) { _state }

    val queueError: TrainingSyncQueueError?
        get() = synchronized(lock) { _queueError }

    val errorFlow: StateFlow<TrainingSyncQueueError?>
        get() = _errorFlow.asStateFlow()

    val isFailedClosed: Boolean
        get() = synchronized(lock) { _queueError != null }

    val hasCompletedInitialSync: Boolean
        get() = synchronized(lock) { _state.hasCompletedInitialSync }

    val lastPulledRevision: Long
        get() = synchronized(lock) { _state.lastPulledRevision }

    val entityRevisions: Map<String, Long>
        get() = synchronized(lock) { _state.entityRevisions }

    val pendingMutations: List<QueuedTrainingMutation>
        get() = synchronized(lock) { _state.pendingMutations }

    val inFlightBatch: InFlightTrainingBatch?
        get() = synchronized(lock) { _state.inFlightBatch }

    val needsReseed: Boolean
        get() = synchronized(lock) { _state.needsReseed }

    val lastTrackedLogSha256: String?
        get() = synchronized(lock) { _state.lastTrackedLogSha256 }

    val syncedLiveKeys: Set<String>?
        get() = synchronized(lock) { _state.syncedLiveKeys }

    val vaultIdentity: String?
        get() = synchronized(lock) { _state.vaultIdentity }

    val totalQueuedCount: Int
        get() = synchronized(lock) {
            (_state.inFlightBatch?.mutations?.size ?: 0) + _state.pendingMutations.size
        }

    fun pendingEntityKeys(): Set<String> = synchronized(lock) {
        val keys = LinkedHashSet<String>()
        _state.inFlightBatch?.mutations?.forEach { keys.add(it.entityKey) }
        _state.pendingMutations.forEach { keys.add(it.entityKey) }
        keys
    }

    /**
     * Verifies the queue is healthy before starting a sync pass.
     * - If the queue was quarantined due to corruption or unsupported schema version, fails closed.
     * - If the last disk write failed transiently, retries persisting the preserved in-memory queue
     *   first and clears the error only once persistence succeeds.
     */
    fun ensureHealthyForSync() = synchronized(lock) {
        val err = _queueError ?: return@synchronized
        if (!err.isTransientWriteError) {
            throw TrainingSyncQueueException(err)
        }
        persistOrFailClosedLocked(_state, keepOnFailure = _state)
    }

    /** Change a legacy routing identity to the same pairing's pinned key without reseeding. */
    fun migrateVaultIdentity(previous: String, current: String) = synchronized(lock) {
        if (_state.vaultIdentity != previous || _queueError != null) return@synchronized
        persistOrFailClosedLocked(_state.copy(vaultIdentity = current), keepOnFailure = _state)
    }

    /**
     * Reconciles the persisted vault key and device identity.
     * When pairing switches to a different Vault/device pairing, resets cursor state for the new
     * Vault while preserving any queued local edits (resetting their `baseRevision` to 0 so they
     * upload cleanly to the new Vault).
     */
    fun reconcileVaultIdentity(identity: String?) = synchronized(lock) {
        if (identity.isNullOrBlank()) return@synchronized
        val err = _queueError
        if (err != null && !err.isTransientWriteError) return@synchronized
        val currentIdentity = _state.vaultIdentity
        if (currentIdentity == identity) return@synchronized
        val next = if (currentIdentity == null) {
            _state.copy(vaultIdentity = identity)
        } else {
            _state.copy(
                hasCompletedInitialSync = false,
                lastPulledRevision = 0L,
                lastSyncedAt = null,
                entityRevisions = emptyMap(),
                inFlightBatch = _state.inFlightBatch?.let { batch ->
                    batch.copy(mutations = batch.mutations.map { it.copy(baseRevision = 0L) })
                },
                pendingMutations = _state.pendingMutations.map { it.copy(baseRevision = 0L) },
                needsReseed = true,
                lastTrackedLogSha256 = null,
                syncedLiveKeys = null,
                vaultIdentity = identity,
            )
        }
        if (file != null && (currentIdentity != null || file.exists())) {
            persistOrFailClosedLocked(next, keepOnFailure = next)
        } else {
            _state = next
        }
    }

    /**
     * Keep the original edit times while unpaired and reseed missing records on reconnect.
     */
    fun recordOfflineEdits(before: TrainingLog, after: TrainingLog) {
        val changes = TrainingLogSyncMapper.timedDiff(before, after, entityRevisions, lastPulledRevision, now())
        if (changes.isNotEmpty()) enqueue(changes, TrainingLogSyncMapper.computeLogSha256(after))
        markNeedsReseed()
    }

    fun markNeedsReseed() = synchronized(lock) {
        val err = _queueError
        if (err != null && !err.isTransientWriteError) return@synchronized
        if (_state.needsReseed) return@synchronized
        val next = _state.copy(needsReseed = true)
        persistOrFailClosedLocked(next, keepOnFailure = next)
    }

    /**
     * Coalesces incoming mutations by `entity_key`, preserves strict Vault dependency ordering
     * (`gym -> routine -> workout -> set -> review -> preference -> day_plan_override -> triage -> deletes`),
     * and atomically persists to disk synchronously before returning.
     *
     * On write error or quarantined queue, NEVER drops [mutations]: preserves them in memory and
     * throws [TrainingSyncQueueException] after publishing [errorFlow].
     */
    fun enqueue(
        mutations: List<QueuedTrainingMutation>,
        postLogSha256: String? = null,
    ): TrainingSyncQueueState = synchronized(lock) {
        val mergedPending = if (mutations.isEmpty()) {
            _state.pendingMutations
        } else {
            val byKey = LinkedHashMap<String, QueuedTrainingMutation>()
            for (existing in _state.pendingMutations) {
                byKey[existing.entityKey] = existing
            }
            for (incoming in mutations) {
                val prev = byKey[incoming.entityKey]
                // Preserve the first queued baseRevision when coalescing multiple offline edits to the same entity.
                val merged = if (prev != null) {
                    val combine = prev.opKind == incoming.opKind && incoming.changedFields != null
                    incoming.copy(
                        baseRevision = minOf(prev.baseRevision, incoming.baseRevision),
                        changedFields = if (combine) prev.changedFields?.union(incoming.changedFields.orEmpty())?.toList()
                            else incoming.changedFields,
                        fieldEdits = if (combine) prev.fieldEdits.orEmpty() + incoming.fieldEdits.orEmpty()
                            else incoming.fieldEdits,
                    )
                } else {
                    incoming
                }
                byKey[incoming.entityKey] = merged
            }
            orderForVaultPush(byKey.values.toList())
        }

        if (mutations.isEmpty() && postLogSha256 == null) return _state

        val quarantined = _queueError?.takeIf { !it.isTransientWriteError }
        if (quarantined != null) {
            // Keep pending mutations in memory (never drop!), do not overwrite quarantined queue on disk.
            _state = _state.copy(pendingMutations = mergedPending)
            throw TrainingSyncQueueException(quarantined)
        }

        val next = _state.copy(
            pendingMutations = mergedPending,
            lastTrackedLogSha256 = postLogSha256 ?: _state.lastTrackedLogSha256,
        )
        // If persistence fails, retain mergedPending in memory (never drop!) and keep old sha256 so relaunch reseeds.
        val failureState = _state.copy(pendingMutations = mergedPending)
        persistOrFailClosedLocked(next, keepOnFailure = failureState)
        _state
    }

    /**
     * Seeds initial local mutations on first start (skipping any `entity_key` already pending
     * or in flight) and atomically persists them BEFORE the first pull can run.
     */
    fun seedIfNeeded(
        buildMutations: (TrainingSyncQueueState, Set<String>) -> List<QueuedTrainingMutation>,
    ): TrainingSyncQueueState = synchronized(lock) {
        ensureHealthyForSync()
        if (_state.hasCompletedInitialSync) return _state
        val alreadyQueued = pendingEntityKeys()
        val seeded = buildMutations(_state, alreadyQueued)
        if (seeded.isEmpty()) return _state
        enqueue(seeded)
    }

    /**
     * Reseeds unsynced local mutations (e.g. edits or deletions made while unpaired) skipping any
     * `entity_key` already pending or in flight, and atomically persists them BEFORE the next pull.
     */
    fun reseedLocalState(
        postLogSha256: String?,
        buildMutations: (TrainingSyncQueueState, Set<String>) -> List<QueuedTrainingMutation>,
    ): TrainingSyncQueueState = synchronized(lock) {
        ensureHealthyForSync()
        val alreadyQueued = pendingEntityKeys()
        val seeded = buildMutations(_state, alreadyQueued)
        if (seeded.isEmpty()) {
            val next = _state.copy(
                needsReseed = false,
                lastTrackedLogSha256 = postLogSha256 ?: _state.lastTrackedLogSha256,
            )
            if (next != _state) {
                persistOrFailClosedLocked(next, keepOnFailure = _state)
            }
            return _state
        }
        val byKey = LinkedHashMap<String, QueuedTrainingMutation>()
        for (existing in _state.pendingMutations) {
            byKey[existing.entityKey] = existing
        }
        for (incoming in seeded) {
            val prev = byKey[incoming.entityKey]
            byKey[incoming.entityKey] = if (prev != null) {
                incoming.copy(baseRevision = minOf(prev.baseRevision, incoming.baseRevision))
            } else {
                incoming
            }
        }
        val ordered = orderForVaultPush(byKey.values.toList())
        val next = _state.copy(
            pendingMutations = ordered,
            needsReseed = false,
            lastTrackedLogSha256 = postLogSha256 ?: _state.lastTrackedLogSha256,
        )
        val failureState = _state.copy(pendingMutations = ordered)
        persistOrFailClosedLocked(next, keepOnFailure = failureState)
        _state
    }

    /**
     * Returns the existing `in_flight_batch` if one crashed mid-flight (guaranteeing exact
     * `batch_id` + `mutation_id` idempotent replay), or atomically promotes `pending_mutations`
     * into a new `in_flight_batch` persisted to disk BEFORE the HTTP POST executes.
     */
    fun prepareInFlightBatch(clientSentAt: String): InFlightTrainingBatch? = synchronized(lock) {
        ensureHealthyForSync()
        _state.inFlightBatch?.let { return it }
        if (_state.pendingMutations.isEmpty()) return null
        val batch = InFlightTrainingBatch(
            batchId = UUID.randomUUID().toString().lowercase(),
            clientSentAt = clientSentAt,
            mutations = orderForVaultPush(_state.pendingMutations),
        )
        val next = _state.copy(
            inFlightBatch = batch,
            pendingMutations = emptyList(),
        )
        persistOrFailClosedLocked(next, keepOnFailure = _state)
        batch
    }

    /**
     * Marks the in-flight batch complete after Vault acknowledges it, merges monotonic
     * per-entity revisions, advances `baseRevision` on any matching `entityKey` still queued
     * in `pendingMutations` for mutations cleanly accepted (`applied` / `deleted` / `no_op`),
     * and atomically persists.
     */
    fun completeInFlightBatch(
        batchId: String,
        updatedEntityRevisions: Map<String, Long>,
        cleanlyAppliedRevisions: Map<String, Long> = emptyMap(),
    ): TrainingSyncQueueState = synchronized(lock) {
        ensureHealthyForSync()
        val currentInFlight = _state.inFlightBatch
        require(currentInFlight == null || currentInFlight.batchId == batchId) {
            "In-flight batch mismatch: expected=${currentInFlight?.batchId}, got=$batchId"
        }
        val mergedRevs = mergeRevisions(_state.entityRevisions, updatedEntityRevisions)
        val updatedPending = if (cleanlyAppliedRevisions.isEmpty() || _state.pendingMutations.isEmpty()) {
            _state.pendingMutations
        } else {
            _state.pendingMutations.map { pending ->
                val acceptedRev = cleanlyAppliedRevisions[pending.entityKey]
                if (acceptedRev != null && pending.baseRevision < acceptedRev) {
                    pending.copy(baseRevision = acceptedRev)
                } else {
                    pending
                }
            }
        }
        val next = _state.copy(
            entityRevisions = mergedRevs,
            inFlightBatch = null,
            pendingMutations = updatedPending,
        )
        persistOrFailClosedLocked(next, keepOnFailure = _state)
        _state
    }

    /**
     * Advances the pull cursor and per-entity revisions after applying a validated pull payload.
     */
    fun advancePullCursor(
        newRevision: Long,
        updatedEntityRevisions: Map<String, Long>,
        markInitialSyncComplete: Boolean = true,
        postPullLogSha256: String? = null,
        postPullLiveKeys: Set<String>? = null,
    ): TrainingSyncQueueState = synchronized(lock) {
        ensureHealthyForSync()
        val mergedRevs = mergeRevisions(_state.entityRevisions, updatedEntityRevisions)
        val next = _state.copy(
            hasCompletedInitialSync = _state.hasCompletedInitialSync || markInitialSyncComplete,
            lastSyncedAt = now().toString(),
            lastPulledRevision = maxOf(_state.lastPulledRevision, newRevision),
            entityRevisions = mergedRevs,
            needsReseed = false,
            lastTrackedLogSha256 = postPullLogSha256 ?: _state.lastTrackedLogSha256,
            syncedLiveKeys = postPullLiveKeys ?: _state.syncedLiveKeys,
        )
        persistOrFailClosedLocked(next, keepOnFailure = _state)
        _state
    }

    private fun persistOrFailClosedLocked(
        next: TrainingSyncQueueState,
        keepOnFailure: TrainingSyncQueueState,
    ) {
        try {
            persistLocked(next)
            _state = next
            if (_queueError != null) {
                _queueError = null
                _errorFlow.value = null
            }
        } catch (t: Throwable) {
            if (t is Error) throw t
            _state = keepOnFailure
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "unknown I/O error"
            val err = TrainingSyncQueueError(
                message = "Couldn't save sync queue ($detail). Pending uploads are kept in memory until storage is available.",
                quarantinedFile = null,
                isTransientWriteError = true,
                cause = t,
            )
            _queueError = err
            _errorFlow.value = err
            throw TrainingSyncQueueException(err)
        }
    }

    private fun persistLocked(next: TrainingSyncQueueState) {
        val target = file ?: return
        val bytes = TrainingSyncQueueJson.encodeToString(TrainingSyncQueueState.serializer(), next)
            .toByteArray(StandardCharsets.UTF_8)
        if (atomicWriter != null) {
            atomicWriter.invoke(target, bytes)
            return
        }
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            if (!parent.mkdirs() && !parent.exists()) {
                throw IOException("Couldn't create queue directory: ${parent.path}")
            }
        }
        val tmp = File.createTempFile(".training-sync-queue-", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { stream ->
                stream.write(bytes)
                stream.flush()
                stream.fd.sync()
            }
            LocalLog.replaceFile(tmp.toPath(), target.toPath())
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private data class LoadOutcome(
        val state: TrainingSyncQueueState,
        val error: TrainingSyncQueueError?,
    )

    companion object {
        const val SUPPORTED_SCHEMA_VERSION: Int = TrainingSyncQueueState.SUPPORTED_SCHEMA_VERSION

        private fun loadFromDiskSafely(file: File?, now: () -> Instant): LoadOutcome {
            if (file == null || !file.exists()) {
                return LoadOutcome(TrainingSyncQueueState(), null)
            }
            return try {
                val text = file.readText(StandardCharsets.UTF_8)
                if (text.isBlank()) {
                    throw IllegalStateException("Sync queue file is empty")
                }
                val parsed = TrainingSyncQueueJson.parseToJsonElement(text)
                val obj = parsed as? JsonObject
                    ?: throw IllegalStateException("Sync queue root must be a JSON object")
                val schemaVersionElement = obj["schema_version"]
                    ?: throw IllegalStateException("Sync queue is missing required schema_version")
                val schemaVersion = schemaVersionElement.jsonPrimitive.intOrNull
                    ?: throw IllegalStateException("Sync queue schema_version is not an integer")
                if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
                    throw IllegalStateException(
                        "Unsupported sync queue schema_version=$schemaVersion (supported=$SUPPORTED_SCHEMA_VERSION)",
                    )
                }
                val state = TrainingSyncQueueJson.decodeFromJsonElement(
                    TrainingSyncQueueState.serializer(),
                    obj,
                )
                if (state.lastPulledRevision < 0L) {
                    throw IllegalStateException("Invalid negative last_pulled_revision=${state.lastPulledRevision}")
                }
                LoadOutcome(state, null)
            } catch (t: Throwable) {
                if (t is Error) throw t
                val quarantined = quarantineCorruptFile(file, now())
                val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "unreadable file"
                val keptNote = quarantined?.let { " Kept aside as ${it.name}." } ?: " Original file left untouched."
                LoadOutcome(
                    state = TrainingSyncQueueState(),
                    error = TrainingSyncQueueError(
                        message = "Sync paused: saved sync queue couldn't be read ($detail).$keptNote Local workouts stay safe on this device.",
                        quarantinedFile = quarantined,
                        isTransientWriteError = false,
                        cause = t,
                    ),
                )
            }
        }

        private fun quarantineCorruptFile(file: File, timestamp: Instant): File? {
            if (!file.exists()) return null
            val parent = file.absoluteFile.parentFile ?: return null
            val baseName = "${file.name}.corrupt-${timestamp.toEpochMilli()}"
            var candidate = File(parent, baseName)
            var suffix = 1
            while (candidate.exists()) {
                candidate = File(parent, "$baseName-$suffix")
                suffix += 1
            }
            val moved = runCatching {
                try {
                    Files.move(
                        file.toPath(),
                        candidate.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: Exception) {
                    Files.move(file.toPath(), candidate.toPath())
                }
                candidate
            }.getOrNull()
            return moved?.takeIf { it.exists() }
        }

        private fun mergeRevisions(
            current: Map<String, Long>,
            updates: Map<String, Long>,
        ): Map<String, Long> {
            if (updates.isEmpty()) return current
            val merged = LinkedHashMap<String, Long>(current.size + updates.size)
            merged.putAll(current)
            for ((key, rev) in updates) {
                val prev = merged[key] ?: 0L
                if (rev > prev) {
                    merged[key] = rev
                }
            }
            return merged
        }

        /**
         * Enforces Vault dependency order so parent entities (`gym`, `workout`) are always
         * upserted before dependent children (`routine`, `set`, `review`), and children are
         * deleted before parents.
         */
        internal fun orderForVaultPush(mutations: List<QueuedTrainingMutation>): List<QueuedTrainingMutation> {
            if (mutations.size <= 1) return mutations
            return mutations.withIndex()
                .sortedWith(compareBy<IndexedValue<QueuedTrainingMutation>> { opPriority(it.value.opKind) }.thenBy { it.index })
                .map { it.value }
        }

        private fun opPriority(kind: String): Int = when (kind) {
            "upsert_gym" -> 10
            "upsert_routine" -> 20
            "upsert_workout" -> 30
            "upsert_set" -> 40
            "upsert_review" -> 50
            "upsert_preference" -> 60
            "upsert_day_plan_override" -> 70
            "triage_decision" -> 80
            "delete_set" -> 90
            "delete_review" -> 95
            "delete_workout" -> 100
            "delete_routine" -> 110
            "delete_gym" -> 120
            "delete_preference" -> 130
            "delete_day_plan_override" -> 140
            else -> 150
        }
    }
}
