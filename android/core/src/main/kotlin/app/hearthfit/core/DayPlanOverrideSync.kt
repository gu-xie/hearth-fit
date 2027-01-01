package app.hearthfit.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Bidirectional authenticated Vault transport for Hearth Fit training sync
 * (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`).
 */
interface TrainingSyncTransport {
    suspend fun pushTraining(payloadJson: String): String
    suspend fun pullTraining(sinceRevision: Long): String
}

/**
 * Wire contract matching Vault `TrainingMutationOp` (`upsert_day_plan_override` / `delete_day_plan_override`).
 */
@Serializable(with = DayPlanOverrideMutationOpSerializer::class)
sealed interface DayPlanOverrideMutationOp {
    val date: String

    data class Upsert(
        override val date: String,
        val dayPlanKind: DayPlanKind,
    ) : DayPlanOverrideMutationOp

    data class Delete(
        override val date: String,
    ) : DayPlanOverrideMutationOp
}

internal object DayPlanOverrideMutationOpSerializer : KSerializer<DayPlanOverrideMutationOp> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("DayPlanOverrideMutationOp") {
        element<String>("kind")
        element<String>("date")
        element<String>("day_plan_kind", isOptional = true)
    }

    override fun serialize(encoder: Encoder, value: DayPlanOverrideMutationOp) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("DayPlanOverrideMutationOp only supports JSON encoding")
        val obj: JsonObject = when (value) {
            is DayPlanOverrideMutationOp.Upsert -> buildJsonObject {
                put("kind", JsonPrimitive("upsert_day_plan_override"))
                put("date", JsonPrimitive(value.date))
                put("day_plan_kind", JsonPrimitive(value.dayPlanKind.name))
            }
            is DayPlanOverrideMutationOp.Delete -> buildJsonObject {
                put("kind", JsonPrimitive("delete_day_plan_override"))
                put("date", JsonPrimitive(value.date))
            }
        }
        jsonEncoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): DayPlanOverrideMutationOp {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("DayPlanOverrideMutationOp only supports JSON decoding")
        val obj = jsonDecoder.decodeJsonElement().jsonObject
        val kind = obj["kind"]?.jsonPrimitive?.content
            ?: throw SerializationException("Missing 'kind' in DayPlanOverrideMutationOp")
        val date = obj["date"]?.jsonPrimitive?.content
            ?: throw SerializationException("Missing 'date' in DayPlanOverrideMutationOp")
        return when (kind) {
            "upsert_day_plan_override" -> {
                val rawPlanKind = obj["day_plan_kind"]?.jsonPrimitive?.content
                    ?: throw SerializationException("Missing 'day_plan_kind' in upsert_day_plan_override")
                val planKind = DayPlanKind.entries.firstOrNull { it.name == rawPlanKind }
                    ?: throw SerializationException("Invalid day_plan_kind: $rawPlanKind")
                DayPlanOverrideMutationOp.Upsert(date = date, dayPlanKind = planKind)
            }
            "delete_day_plan_override" -> DayPlanOverrideMutationOp.Delete(date = date)
            else -> throw SerializationException("Unsupported day plan override mutation kind: $kind")
        }
    }
}

@Serializable
data class TrainingSyncMutation(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("base_revision") val baseRevision: Long,
    @SerialName("has_user_edit") val hasUserEdit: Boolean = true,
    val op: DayPlanOverrideMutationOp,
)

@Serializable
data class TrainingSyncPushRequest(
    @SerialName("batch_id") val batchId: String,
    @SerialName("client_sent_at") val clientSentAt: String? = null,
    val mutations: List<TrainingSyncMutation>,
    @SerialName("field_edits") val fieldEdits: Map<String, Map<String, String>>? = null,
)

@Serializable
data class TrainingSyncMutationOutcome(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("entity_type") val entityType: String,
    @SerialName("entity_id") val entityId: String,
    val status: String,
    @SerialName("entity_revision") val entityRevision: Long? = null,
)

@Serializable
data class TrainingSyncPushResponse(
    @SerialName("batch_id") val batchId: String,
    @SerialName("vault_revision") val vaultRevision: Long,
    @SerialName("idempotent_replay") val idempotentReplay: Boolean = false,
    val outcomes: List<TrainingSyncMutationOutcome> = emptyList(),
)

@Serializable
data class SyncedDayPlanOverrideRecord(
    val date: String,
    val kind: DayPlanKind,
    @SerialName("source_platform") val sourcePlatform: String? = null,
    @SerialName("source_device_id") val sourceDeviceId: String? = null,
    val revision: Long,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SyncedTombstoneRecord(
    @SerialName("entity_type") val entityType: String,
    @SerialName("entity_id") val entityId: String,
    @SerialName("deleted_revision") val deletedRevision: Long,
    @SerialName("deleted_by_device_id") val deletedByDeviceId: String? = null,
    @SerialName("pre_delete_snapshot") val preDeleteSnapshot: JsonElement? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class TrainingSyncPullPayload(
    @SerialName("current_revision") val currentRevision: Long,
    @SerialName("since_revision") val sinceRevision: Long,
    @SerialName("day_plan_overrides") val dayPlanOverrides: List<SyncedDayPlanOverrideRecord> = emptyList(),
    val tombstones: List<SyncedTombstoneRecord> = emptyList(),
)

internal val TrainingSyncWireJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Wires Android [WorkoutStore] day-plan overrides (`Cardio` / `Rest` / Clear) into Vault training sync
 * (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`), backed by an atomic
 * disk-persisted queue ([TrainingSyncQueueStore]) with idempotent retries and first-start
 * local-before-pull ordering.
 */
class DayPlanOverrideSyncCoordinator(
    private val store: WorkoutStore,
    private val transport: TrainingSyncTransport,
    private val now: () -> Instant = { Instant.now() },
    queueFile: File? = null,
) {
    private val queueStore = TrainingSyncQueueStore(queueFile)

    val lastSyncedRevision: Long
        get() = queueStore.lastPulledRevision

    val hasCompletedInitialSync: Boolean
        get() = queueStore.hasCompletedInitialSync

    val dateRevisions: Map<String, Long>
        get() = queueStore.entityRevisions.entries
            .filter { it.key.startsWith(DAY_PLAN_ENTITY_PREFIX) }
            .associate { it.key.removePrefix(DAY_PLAN_ENTITY_PREFIX) to it.value }

    val pendingChanges: List<DayPlanOverrideChange>
        get() = (queueStore.inFlightBatch?.mutations.orEmpty() + queueStore.pendingMutations)
            .mapNotNull(::mutationToDayPlanChange)

    init {
        store.onDayPlanOverrideChange = { change ->
            enqueue(change)
        }
    }

    fun enqueue(change: DayPlanOverrideChange) {
        val key = "$DAY_PLAN_ENTITY_PREFIX${change.date}"
        val baseRev = queueStore.entityRevisions[key] ?: queueStore.lastPulledRevision
        val op = when (change) {
            is DayPlanOverrideChange.Upsert -> TrainingLogSyncMapper.encodeUpsertDayPlanOverride(change.override)
            is DayPlanOverrideChange.Clear -> TrainingLogSyncMapper.encodeDeleteDayPlanOverride(change.date)
        }
        queueStore.enqueue(
            listOf(
                QueuedTrainingMutation(
                    mutationId = UUID.randomUUID().toString().lowercase(),
                    entityKey = key,
                    baseRevision = baseRev,
                    hasUserEdit = true,
                    op = op,
                    fieldEdits = mapOf("kind" to now().toString()),
                ),
            ),
        )
    }

    /**
     * Seeds locally saved `TrainingLog.dayPlanOverride` into the durable queue on first start
     * before any Vault pull can execute.
     */
    fun seedInitialLocalOverrideIfNeeded() {
        queueStore.seedIfNeeded { state, alreadyQueued ->
            val local = store.log.dayPlanOverride?.takeIf { it.isValid } ?: return@seedIfNeeded emptyList()
            val key = "$DAY_PLAN_ENTITY_PREFIX${local.date}"
            if (key in alreadyQueued) return@seedIfNeeded emptyList()
            listOf(
                QueuedTrainingMutation(
                    mutationId = UUID.randomUUID().toString().lowercase(),
                    entityKey = key,
                    baseRevision = state.entityRevisions[key] ?: 0L,
                    hasUserEdit = true,
                    op = TrainingLogSyncMapper.encodeUpsertDayPlanOverride(local),
                ),
            )
        }
    }

    suspend fun pushPendingChanges(): TrainingSyncPushResponse? {
        var lastResponse: TrainingSyncPushResponse? = null
        while (true) {
            val sentAt = DateTimeFormatter.ISO_INSTANT.format(now().truncatedTo(ChronoUnit.SECONDS))
            val batch = queueStore.prepareInFlightBatch(sentAt) ?: break
            val wireMutations = batch.mutations.map { queued ->
                val decodedOp = TrainingSyncWireJson.decodeFromJsonElement(
                    DayPlanOverrideMutationOpSerializer,
                    queued.op,
                )
                TrainingSyncMutation(
                    mutationId = queued.mutationId,
                    baseRevision = queued.baseRevision,
                    hasUserEdit = queued.hasUserEdit,
                    op = decodedOp,
                )
            }
            val request = TrainingSyncPushRequest(
                batchId = batch.batchId,
                clientSentAt = batch.clientSentAt,
                mutations = wireMutations,
                fieldEdits = batch.mutations.mapNotNull { m ->
                    m.fieldEdits?.let { m.mutationId to it }
                }.toMap().ifEmpty { null },
            )
            val payloadJson = TrainingSyncWireJson.encodeToString(TrainingSyncPushRequest.serializer(), request)
            val responseJson = transport.pushTraining(payloadJson)
            val response = TrainingSyncWireJson.decodeFromString(TrainingSyncPushResponse.serializer(), responseJson)

            val updatedRevs = LinkedHashMap<String, Long>()
            val cleanlyAppliedRevs = LinkedHashMap<String, Long>()
            val cleanStatuses = setOf("applied", "deleted", "no_op")
            for (outcome in response.outcomes) {
                if (outcome.entityType == "day_plan_override" && outcome.entityRevision != null) {
                    val key = "$DAY_PLAN_ENTITY_PREFIX${outcome.entityId}"
                    val prev = updatedRevs[key] ?: 0L
                    if (outcome.entityRevision > prev) {
                        updatedRevs[key] = outcome.entityRevision
                    }
                }
            }
            for (queued in batch.mutations) {
                val date = queued.entityKey.removePrefix(DAY_PLAN_ENTITY_PREFIX)
                val matchingOutcome = response.outcomes.firstOrNull {
                    it.mutationId == queued.mutationId
                } ?: response.outcomes.firstOrNull {
                    it.entityType == "day_plan_override" && it.entityId == date
                }
                if (matchingOutcome == null || matchingOutcome.status in cleanStatuses) {
                    val acceptedRev = matchingOutcome?.entityRevision ?: response.vaultRevision
                    val prev = updatedRevs[queued.entityKey] ?: 0L
                    if (acceptedRev > prev) {
                        updatedRevs[queued.entityKey] = acceptedRev
                    }
                    val prevClean = cleanlyAppliedRevs[queued.entityKey] ?: 0L
                    if (acceptedRev > prevClean) {
                        cleanlyAppliedRevs[queued.entityKey] = acceptedRev
                    }
                }
            }

            queueStore.completeInFlightBatch(
                batchId = batch.batchId,
                updatedEntityRevisions = updatedRevs,
                cleanlyAppliedRevisions = cleanlyAppliedRevs,
            )
            lastResponse = response
        }
        return lastResponse
    }

    suspend fun pullAndApply(): Long {
        queueStore.ensureHealthyForSync()
        val sinceRev = queueStore.lastPulledRevision
        val rawJson = transport.pullTraining(sinceRev)
        val payload = TrainingSyncWireJson.decodeFromString(TrainingSyncPullPayload.serializer(), rawJson)
        require(payload.sinceRevision == sinceRev && payload.currentRevision >= sinceRev) {
            "Invalid training pull cursor: since=${payload.sinceRevision}, current=${payload.currentRevision}, local=$sinceRev"
        }
        val pendingDates = queueStore.pendingEntityKeys()
            .filter { it.startsWith(DAY_PLAN_ENTITY_PREFIX) }
            .map { it.removePrefix(DAY_PLAN_ENTITY_PREFIX) }
            .toSet()
        val updatedRevisions = store.applySyncedDayPlanPull(
            payload = payload,
            knownDateRevisions = dateRevisions,
            skipDates = pendingDates,
        )
        val entityRevUpdates = updatedRevisions.entries.associate { (date, rev) ->
            "$DAY_PLAN_ENTITY_PREFIX$date" to rev
        }
        queueStore.advancePullCursor(
            newRevision = payload.currentRevision,
            updatedEntityRevisions = entityRevUpdates,
            markInitialSyncComplete = true,
        )
        return queueStore.lastPulledRevision
    }

    suspend fun sync(): Long {
        queueStore.ensureHealthyForSync()
        if (!queueStore.hasCompletedInitialSync) {
            seedInitialLocalOverrideIfNeeded()
        }
        pushPendingChanges()
        return pullAndApply()
    }

    companion object {
        private const val DAY_PLAN_ENTITY_PREFIX = "day_plan_override:"

        private fun mutationToDayPlanChange(mutation: QueuedTrainingMutation): DayPlanOverrideChange? {
            if (!mutation.entityKey.startsWith(DAY_PLAN_ENTITY_PREFIX)) return null
            val kind = mutation.op["kind"]?.jsonPrimitive?.content ?: return null
            val date = mutation.op["date"]?.jsonPrimitive?.content ?: return null
            return when (kind) {
                "upsert_day_plan_override" -> {
                    val rawPlan = mutation.op["day_plan_kind"]?.jsonPrimitive?.content ?: return null
                    val planKind = DayPlanKind.entries.firstOrNull { it.name == rawPlan } ?: return null
                    DayPlanOverrideChange.Upsert(DayPlanOverride(date = date, kind = planKind))
                }
                "delete_day_plan_override" -> DayPlanOverrideChange.Clear(date)
                else -> null
            }
        }
    }
}
