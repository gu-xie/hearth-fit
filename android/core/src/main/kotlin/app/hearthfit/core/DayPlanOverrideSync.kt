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
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`).
 */
class DayPlanOverrideSyncCoordinator(
    private val store: WorkoutStore,
    private val transport: TrainingSyncTransport,
    private val now: () -> Instant = { Instant.now() },
) {
    var lastSyncedRevision: Long = 0L
        private set

    private val _dateRevisions = LinkedHashMap<String, Long>()
    val dateRevisions: Map<String, Long>
        get() = _dateRevisions.toMap()

    private val _pendingChanges = ArrayList<DayPlanOverrideChange>()
    val pendingChanges: List<DayPlanOverrideChange>
        get() = _pendingChanges.toList()

    init {
        store.onDayPlanOverrideChange = { change ->
            enqueue(change)
        }
    }

    fun enqueue(change: DayPlanOverrideChange) {
        val index = _pendingChanges.indexOfFirst { it.date == change.date }
        if (index >= 0) {
            _pendingChanges[index] = change
        } else {
            _pendingChanges.add(change)
        }
    }

    suspend fun pushPendingChanges(): TrainingSyncPushResponse? {
        if (_pendingChanges.isEmpty()) return null
        val snapshot = _pendingChanges.toList()
        val sentAt = DateTimeFormatter.ISO_INSTANT.format(now().truncatedTo(ChronoUnit.SECONDS))

        val mutations = snapshot.map { change ->
            val baseRev = _dateRevisions[change.date] ?: lastSyncedRevision
            val op = when (change) {
                is DayPlanOverrideChange.Upsert -> DayPlanOverrideMutationOp.Upsert(
                    date = change.override.date,
                    dayPlanKind = change.override.kind,
                )
                is DayPlanOverrideChange.Clear -> DayPlanOverrideMutationOp.Delete(
                    date = change.date,
                )
            }
            TrainingSyncMutation(
                mutationId = UUID.randomUUID().toString(),
                baseRevision = baseRev,
                hasUserEdit = true,
                op = op,
            )
        }

        val request = TrainingSyncPushRequest(
            batchId = UUID.randomUUID().toString(),
            clientSentAt = sentAt,
            mutations = mutations,
        )
        val payloadJson = TrainingSyncWireJson.encodeToString(TrainingSyncPushRequest.serializer(), request)
        val responseJson = transport.pushTraining(payloadJson)
        val response = TrainingSyncWireJson.decodeFromString(TrainingSyncPushResponse.serializer(), responseJson)

        // Remove only the exact changes just sent (preserve any newer edits queued while in flight).
        _pendingChanges.removeAll { it in snapshot }

        for (outcome in response.outcomes) {
            if (outcome.entityType == "day_plan_override" && outcome.entityRevision != null) {
                val prev = _dateRevisions[outcome.entityId] ?: 0L
                if (outcome.entityRevision > prev) {
                    _dateRevisions[outcome.entityId] = outcome.entityRevision
                }
            }
        }
        for (change in snapshot) {
            val matchingOutcome = response.outcomes.firstOrNull {
                it.entityType == "day_plan_override" && it.entityId == change.date
            }
            if (matchingOutcome == null ||
                matchingOutcome.status == "applied" ||
                matchingOutcome.status == "deleted"
            ) {
                val prev = _dateRevisions[change.date] ?: 0L
                if (response.vaultRevision > prev) {
                    _dateRevisions[change.date] = response.vaultRevision
                }
            }
        }

        return response
    }

    suspend fun pullAndApply(): Long {
        val rawJson = transport.pullTraining(lastSyncedRevision)
        val payload = TrainingSyncWireJson.decodeFromString(TrainingSyncPullPayload.serializer(), rawJson)
        require(payload.sinceRevision == lastSyncedRevision && payload.currentRevision >= lastSyncedRevision) {
            "Invalid training pull cursor: since=${payload.sinceRevision}, current=${payload.currentRevision}, local=$lastSyncedRevision"
        }
        val pendingDates = _pendingChanges.map { it.date }.toSet()
        val updatedRevisions = store.applySyncedDayPlanPull(
            payload = payload,
            knownDateRevisions = _dateRevisions,
            skipDates = pendingDates,
        )
        for ((date, rev) in updatedRevisions) {
            val prev = _dateRevisions[date] ?: 0L
            if (rev > prev) {
                _dateRevisions[date] = rev
            }
        }
        lastSyncedRevision = payload.currentRevision
        return lastSyncedRevision
    }

    suspend fun sync(): Long {
        pushPendingChanges()
        return pullAndApply()
    }
}
