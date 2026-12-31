package app.hearthfit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

internal val TrainingSyncQueueJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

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
 * first-start completion flag, in-flight batch, and pending mutation queue.
 */
@Serializable
data class TrainingSyncQueueState(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("has_completed_initial_sync") val hasCompletedInitialSync: Boolean = false,
    @SerialName("last_pulled_revision") val lastPulledRevision: Long = 0L,
    @SerialName("entity_revisions") val entityRevisions: Map<String, Long> = emptyMap(),
    @SerialName("in_flight_batch") val inFlightBatch: InFlightTrainingBatch? = null,
    @SerialName("pending_mutations") val pendingMutations: List<QueuedTrainingMutation> = emptyList(),
)

/**
 * Atomic disk-persisted queue and cursor store for Hearth Fit training sync.
 *
 * Writes use temp-file + `fd.sync()` + [LocalLog.replaceFile] so force-killing the app
 * immediately after any mutation never drops queued edits or corrupts the queue file.
 */
class TrainingSyncQueueStore(
    val file: File?,
) {
    private val lock = Any()
    private var _state: TrainingSyncQueueState = loadFromDisk(file)

    val state: TrainingSyncQueueState
        get() = synchronized(lock) { _state }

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
     * Coalesces incoming mutations by `entity_key`, preserves strict Vault dependency ordering
     * (`gym -> routine -> workout -> set -> review -> preference -> day_plan_override -> triage -> deletes`),
     * and atomically persists to disk synchronously before returning.
     */
    fun enqueue(mutations: List<QueuedTrainingMutation>): TrainingSyncQueueState = synchronized(lock) {
        if (mutations.isEmpty()) return _state
        val byKey = LinkedHashMap<String, QueuedTrainingMutation>()
        for (existing in _state.pendingMutations) {
            byKey[existing.entityKey] = existing
        }
        for (incoming in mutations) {
            val prev = byKey[incoming.entityKey]
            // Preserve the first queued baseRevision when coalescing multiple offline edits to the same entity.
            val merged = if (prev != null) {
                incoming.copy(baseRevision = minOf(prev.baseRevision, incoming.baseRevision))
            } else {
                incoming
            }
            byKey[incoming.entityKey] = merged
        }
        val ordered = orderForVaultPush(byKey.values.toList())
        val next = _state.copy(pendingMutations = ordered)
        persistLocked(next)
        _state = next
        next
    }

    /**
     * Seeds initial local mutations on first start (skipping any `entity_key` already pending
     * or in flight) and atomically persists them BEFORE the first pull can run.
     */
    fun seedIfNeeded(buildMutations: (TrainingSyncQueueState, Set<String>) -> List<QueuedTrainingMutation>): TrainingSyncQueueState =
        synchronized(lock) {
            if (_state.hasCompletedInitialSync) return _state
            val alreadyQueued = LinkedHashSet<String>()
            _state.inFlightBatch?.mutations?.forEach { alreadyQueued.add(it.entityKey) }
            _state.pendingMutations.forEach { alreadyQueued.add(it.entityKey) }
            val seeded = buildMutations(_state, alreadyQueued)
            if (seeded.isEmpty()) return _state
            enqueue(seeded)
        }

    /**
     * Returns the existing `in_flight_batch` if one crashed mid-flight (guaranteeing exact
     * `batch_id` + `mutation_id` idempotent replay), or atomically promotes `pending_mutations`
     * into a new `in_flight_batch` persisted to disk BEFORE the HTTP POST executes.
     */
    fun prepareInFlightBatch(clientSentAt: String): InFlightTrainingBatch? = synchronized(lock) {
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
        persistLocked(next)
        _state = next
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
        persistLocked(next)
        _state = next
        next
    }

    /**
     * Advances the pull cursor and per-entity revisions after applying a validated pull payload.
     */
    fun advancePullCursor(
        newRevision: Long,
        updatedEntityRevisions: Map<String, Long>,
        markInitialSyncComplete: Boolean = true,
    ): TrainingSyncQueueState = synchronized(lock) {
        val mergedRevs = mergeRevisions(_state.entityRevisions, updatedEntityRevisions)
        val next = _state.copy(
            hasCompletedInitialSync = _state.hasCompletedInitialSync || markInitialSyncComplete,
            lastPulledRevision = maxOf(_state.lastPulledRevision, newRevision),
            entityRevisions = mergedRevs,
        )
        persistLocked(next)
        _state = next
        next
    }

    private fun persistLocked(next: TrainingSyncQueueState) {
        val target = file ?: return
        val bytes = TrainingSyncQueueJson.encodeToString(TrainingSyncQueueState.serializer(), next)
            .toByteArray(StandardCharsets.UTF_8)
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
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

    companion object {
        private fun loadFromDisk(file: File?): TrainingSyncQueueState {
            if (file == null || !file.exists()) return TrainingSyncQueueState()
            val text = file.readText(StandardCharsets.UTF_8)
            if (text.isBlank()) return TrainingSyncQueueState()
            return TrainingSyncQueueJson.decodeFromString(TrainingSyncQueueState.serializer(), text)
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
