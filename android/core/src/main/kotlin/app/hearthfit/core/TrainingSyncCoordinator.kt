package app.hearthfit.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

// ============================================================================
// Wire Contract Models (matching vault/crates/core/src/sync_conflicts.rs)
// ============================================================================

@Serializable
data class TrainingSyncWireMutation(
    @SerialName("mutation_id") val mutationId: String,
    @SerialName("base_revision") val baseRevision: Long,
    @SerialName("has_user_edit") val hasUserEdit: Boolean = true,
    @SerialName("changed_fields") val changedFields: List<String>? = null,
    val op: JsonObject,
)

@Serializable
data class FullTrainingSyncPushRequest(
    @SerialName("batch_id") val batchId: String,
    @SerialName("client_sent_at") val clientSentAt: String? = null,
    val mutations: List<TrainingSyncWireMutation>,
    @SerialName("field_edits") val fieldEdits: Map<String, Map<String, String>>? = null,
)

@Serializable
data class TrainingSyncConflictRecord(
    @SerialName("conflict_id") val conflictId: String,
    @SerialName("entity_type") val entityType: String,
    @SerialName("entity_id") val entityId: String,
    @SerialName("field_name") val fieldName: String,
    @SerialName("conflict_kind") val conflictKind: String,
    @SerialName("base_revision") val baseRevision: Long = 0L,
    @SerialName("accepted_revision") val acceptedRevision: Long = 0L,
    @SerialName("accepted_value") val acceptedValue: JsonElement = JsonNull,
    @SerialName("accepted_by_device_id") val acceptedByDeviceId: String = "",
    @SerialName("incoming_value") val incomingValue: JsonElement = JsonNull,
    @SerialName("incoming_by_device_id") val incomingByDeviceId: String = "",
    @SerialName("incoming_mutation_id") val incomingMutationId: String = "",
    val status: String = "open",
    @SerialName("resolved_value") val resolvedValue: JsonElement? = null,
    @SerialName("resolved_by_device_id") val resolvedByDeviceId: String? = null,
    @SerialName("resolved_revision") val resolvedRevision: Long? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("resolved_at") val resolvedAt: String? = null,
    @SerialName("accepted_device_name") val acceptedDeviceName: String? = null,
    @SerialName("incoming_device_name") val incomingDeviceName: String? = null,
)

@Serializable
data class FullTrainingSyncPushResponse(
    @SerialName("batch_id") val batchId: String,
    @SerialName("vault_revision") val vaultRevision: Long,
    @SerialName("idempotent_replay") val idempotentReplay: Boolean = false,
    val outcomes: List<TrainingSyncMutationOutcome> = emptyList(),
    val conflicts: List<TrainingSyncConflictRecord> = emptyList(),
)

@Serializable
data class SyncedGymRecord(
    val id: String,
    val name: String,
    val unit: String,
    val equipment: JsonElement,
    @SerialName("bar_range") val barRange: JsonElement,
    @SerialName("dumbbell_range") val dumbbellRange: JsonElement,
    @SerialName("single_dumbbell") val singleDumbbell: Boolean? = null,
    @SerialName("bar_plates") val barPlates: JsonElement? = null,
    @SerialName("bar_plate_pairs") val barPlatePairs: JsonElement? = null,
    @SerialName("use_plate_increments") val usePlateIncrements: Boolean? = null,
    @SerialName("custom_ranges") val customRanges: JsonElement? = null,
    val revision: Long,
)

@Serializable
data class SyncedRoutineRecord(
    val id: String,
    val name: String,
    val split: String,
    val minutes: Int,
    val unit: String,
    @SerialName("source_gym_name") val sourceGymName: String? = null,
    @SerialName("default_mode") val defaultMode: String = "adapt",
    val lifts: JsonElement,
    val revision: Long,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SyncedWorkoutRecord(
    val id: String,
    val status: String,
    @SerialName("gym_id") val gymId: String,
    val split: String,
    val minutes: Int,
    val plan: JsonElement,
    @SerialName("started_at") val startedAt: String,
    @SerialName("finished_at") val finishedAt: String? = null,
    @SerialName("prepared_set") val preparedSet: JsonElement? = null,
    @SerialName("rest_started_at") val restStartedAt: String? = null,
    @SerialName("rest_until") val restUntil: String? = null,
    val revision: Long,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SyncedSetRecord(
    val id: String,
    @SerialName("workout_id") val workoutId: String,
    @SerialName("completed_index") val completedIndex: Int,
    val exercise: String,
    val load: Double,
    val reps: Int,
    @SerialName("is_warmup") val isWarmup: Boolean = false,
    @SerialName("reps_in_reserve") val repsInReserve: Int? = null,
    @SerialName("logged_at") val loggedAt: String,
    val revision: Long,
)

@Serializable
data class SyncedPreferenceRecord(
    val scope: String,
    @SerialName("pref_key") val prefKey: String,
    val value: JsonElement,
    val revision: Long,
)

@Serializable
data class SyncedReviewRecord(
    @SerialName("review_id") val reviewId: String,
    @SerialName("target_kind") val targetKind: String,
    @SerialName("training_workout_id") val trainingWorkoutId: String? = null,
    val split: String? = null,
    @SerialName("custom_muscles") val customMuscles: JsonElement = JsonArray(emptyList()),
    val effort: Int? = null,
    val feelings: JsonElement = JsonObject(emptyMap()),
    val notes: String = "",
    val revision: Long,
)

@Serializable
data class SyncedTriageDecisionRecord(
    @SerialName("pair_key") val pairKey: String,
    @SerialName("ios_workout_id") val iosWorkoutId: String,
    @SerialName("android_workout_id") val androidWorkoutId: String,
    val decision: String,
    @SerialName("vault_revision") val vaultRevision: Long,
)

@Serializable
data class FullTrainingSyncPullPayload(
    @SerialName("current_revision") val currentRevision: Long,
    @SerialName("since_revision") val sinceRevision: Long,
    val workouts: List<SyncedWorkoutRecord> = emptyList(),
    val sets: List<SyncedSetRecord> = emptyList(),
    val routines: List<SyncedRoutineRecord> = emptyList(),
    val gyms: List<SyncedGymRecord> = emptyList(),
    val preferences: List<SyncedPreferenceRecord> = emptyList(),
    val reviews: List<SyncedReviewRecord> = emptyList(),
    @SerialName("triage_decisions") val triageDecisions: List<SyncedTriageDecisionRecord> = emptyList(),
    @SerialName("day_plan_overrides") val dayPlanOverrides: List<SyncedDayPlanOverrideRecord> = emptyList(),
    val tombstones: List<SyncedTombstoneRecord> = emptyList(),
    @SerialName("open_conflicts") val openConflicts: List<TrainingSyncConflictRecord> = emptyList(),
    @SerialName("resolved_conflicts") val resolvedConflicts: List<TrainingSyncConflictRecord> = emptyList(),
)

// ============================================================================
// TrainingLog <-> Vault Mutation Mapping & Diffing
// ============================================================================

internal object TrainingLogSyncMapper {
    // Matches `MIGRATION_UUID_NAMESPACE` in vault/crates/core/src/migration.rs
    private val MIGRATION_NAMESPACE: UUID = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8")

    fun entityKey(entityType: String, entityId: String): String = "$entityType:$entityId"

    fun normalizeId(id: UUID): String = id.toString().lowercase()

    fun deterministicReviewId(workoutId: UUID): String =
        uuidV5(MIGRATION_NAMESPACE, "training_review|${normalizeId(workoutId)}").toString().lowercase()

    fun stableSetId(workoutId: UUID, completedIndex: Int, set: LoggedSet): String {
        set.id?.let { return normalizeId(it) }
        val loggedAt = formatInstant(set.loggedAt)
        val input = "legacy_set|${normalizeId(workoutId)}|$completedIndex|${set.exercise.rawValue}|$loggedAt|${set.actual.isWarmup}"
        return uuidV5(MIGRATION_NAMESPACE, input).toString().lowercase()
    }

    fun formatInstant(instant: Instant): String =
        DateTimeFormatter.ISO_INSTANT.format(instant)

    fun parseInstant(raw: String): Instant = Instant.parse(raw)

    // Compare wire fields in both directions so a stale snapshot never claims
    // a field that only the other phone changed.
    fun timedDiff(
        before: TrainingLog,
        after: TrainingLog,
        revisions: Map<String, Long>,
        cursor: Long,
        at: Instant,
    ): List<QueuedTrainingMutation> {
        val today = at.atZone(ZoneId.systemDefault()).toLocalDate()
        val edits = diffLogs(before, after, revisions, cursor, today)
        if (edits.isEmpty()) return edits
        val previous = diffLogs(after, before, revisions, cursor, today).associateBy { it.entityKey }
        return edits.map { edit ->
            val prior = previous[edit.entityKey]
            val fields = if (prior?.opKind == edit.opKind && edit.opKind != "upsert_day_plan_override") {
                edit.op.keys.filter { prior.op[it] != edit.op[it] }
            } else null
            edit.copy(
                changedFields = fields,
                fieldEdits = (fields ?: listOf("*")).associateWith { at.toString() },
            )
        }
    }

    fun diffLogs(
        before: TrainingLog,
        after: TrainingLog,
        entityRevisions: Map<String, Long>,
        lastPulledRevision: Long,
        today: LocalDate,
    ): List<QueuedTrainingMutation> {
        val out = ArrayList<QueuedTrainingMutation>()

        fun baseRev(key: String): Long = entityRevisions[key] ?: lastPulledRevision

        fun emit(key: String, op: JsonObject) {
            out.add(
                QueuedTrainingMutation(
                    mutationId = UUID.randomUUID().toString().lowercase(),
                    entityKey = key,
                    baseRevision = baseRev(key),
                    hasUserEdit = true,
                    op = op,
                ),
            )
        }

        val skipDefaultSettings = after.hasUntouchedDefaults

        // 1. Gyms (only track gyms that are selected, referenced, or explicitly edited/removed;
        //    never push untouched starter defaults)
        val beforeGyms = before.gyms.associateBy { normalizeId(it.id) }
        val afterGyms = after.gyms.associateBy { normalizeId(it.id) }
        if (!skipDefaultSettings) {
            val afterReferencedGymIds = referencedGymIds(after)
            for ((id, gym) in afterGyms) {
                val prev = beforeGyms[id]
                if (prev != gym && (prev != null || id in afterReferencedGymIds)) {
                    emit(entityKey("gym", id), encodeUpsertGym(gym))
                }
            }
            for (id in beforeGyms.keys) {
                if (id !in afterGyms) {
                    emit(entityKey("gym", id), encodeDelete("delete_gym", "id", id))
                }
            }
        }

        // 2. Saved routines
        val beforeRoutines = before.savedRoutines.associateBy { normalizeId(it.id) }
        val afterRoutines = after.savedRoutines.associateBy { normalizeId(it.id) }
        for ((id, routine) in afterRoutines) {
            if (beforeRoutines[id] != routine) {
                emit(entityKey("routine", id), encodeUpsertRoutine(routine))
            }
        }
        for (id in beforeRoutines.keys) {
            if (id !in afterRoutines) {
                emit(entityKey("routine", id), encodeDelete("delete_routine", "id", id))
            }
        }

        // 3. Workouts (active + history), child sets, and reviews
        val beforeSessions = allSessionsById(before)
        val afterSessions = allSessionsById(after)

        for ((id, afterPair) in afterSessions) {
            val (afterSession, afterStatus) = afterPair
            val beforePair = beforeSessions[id]
            val beforeSession = beforePair?.first
            val beforeStatus = beforePair?.second

            val workoutFieldsChanged = beforeSession == null ||
                beforeStatus != afterStatus ||
                beforeSession.plan != afterSession.plan ||
                beforeSession.startedAt != afterSession.startedAt ||
                beforeSession.finishedAt != afterSession.finishedAt ||
                beforeSession.preparedSet != afterSession.preparedSet ||
                beforeSession.restStartedAt != afterSession.restStartedAt ||
                beforeSession.restUntil != afterSession.restUntil

            if (workoutFieldsChanged) {
                // Ensure the session's gym is present before the workout if it wasn't already emitted
                // (skip untouched fresh-install starter gym so a pre-approval workout never inserts
                // a phantom starter gym into an existing populated vault).
                val gymId = normalizeId(afterSession.plan.gym.id)
                if (!skipDefaultSettings &&
                    out.none { it.entityKey == entityKey("gym", gymId) } &&
                    beforeGyms[gymId] == null
                ) {
                    emit(entityKey("gym", gymId), encodeUpsertGym(afterSession.plan.gym))
                }
                emit(entityKey("workout", id), encodeUpsertWorkout(afterSession, afterStatus))
            }

            // Diff sets by stable set.id
            val beforeSets = beforeSession?.let { indexedSets(it) } ?: emptyMap()
            val afterSets = indexedSets(afterSession)
            for ((setId, afterEntry) in afterSets) {
                if (beforeSets[setId] != afterEntry) {
                    emit(
                        entityKey("set", setId),
                        encodeUpsertSet(
                            setId = setId,
                            workoutId = id,
                            completedIndex = afterEntry.first,
                            set = afterEntry.second,
                        ),
                    )
                }
            }
            for (setId in beforeSets.keys) {
                if (setId !in afterSets) {
                    emit(entityKey("set", setId), encodeDelete("delete_set", "id", setId))
                }
            }

            // Diff review
            if (beforeSession?.review != afterSession.review) {
                val reviewId = deterministicReviewId(afterSession.id)
                val nextReview = afterSession.review
                if (nextReview != null) {
                    emit(
                        entityKey("review", reviewId),
                        encodeUpsertReview(reviewId = reviewId, workoutId = id, review = nextReview),
                    )
                } else if (beforeSession?.review != null) {
                    emit(entityKey("review", reviewId), encodeDelete("delete_review", "review_id", reviewId))
                }
            }
        }

        for ((id, beforePair) in beforeSessions) {
            if (id !in afterSessions) {
                emit(entityKey("workout", id), encodeDelete("delete_workout", "id", id))
                val (beforeSession, _) = beforePair
                for (setId in indexedSets(beforeSession).keys) {
                    emit(entityKey("set", setId), encodeDelete("delete_set", "id", setId))
                }
                if (beforeSession.review != null) {
                    val reviewId = deterministicReviewId(beforeSession.id)
                    emit(entityKey("review", reviewId), encodeDelete("delete_review", "review_id", reviewId))
                }
            }
        }

        // 4. Preferences & training settings (never emit untouched fresh-install defaults)
        if (!skipDefaultSettings) {
            val beforePrefs = extractSyncablePreferences(before)
            val afterPrefs = extractSyncablePreferences(after)
            for ((scopeKey, value) in afterPrefs) {
                if (beforePrefs[scopeKey] != value) {
                    val (scope, prefKey) = scopeKey
                    emit(
                        entityKey("preference", "$scope:$prefKey"),
                        encodeUpsertPreference(scope, prefKey, value),
                    )
                }
            }
            for (scopeKey in beforePrefs.keys) {
                if (scopeKey !in afterPrefs) {
                    val (scope, prefKey) = scopeKey
                    emit(
                        entityKey("preference", "$scope:$prefKey"),
                        encodeDeletePreference(scope, prefKey),
                    )
                }
            }
        }

        // 5. Day-plan override
        if (before.dayPlanOverride != after.dayPlanOverride) {
            val prevOv = before.dayPlanOverride
            val nextOv = after.dayPlanOverride
            if (nextOv != null && nextOv.isValid) {
                emit(
                    entityKey("day_plan_override", nextOv.date),
                    encodeUpsertDayPlanOverride(nextOv),
                )
                if (prevOv != null && prevOv.date != nextOv.date && prevOv.date == today.toString()) {
                    emit(
                        entityKey("day_plan_override", prevOv.date),
                        encodeDeleteDayPlanOverride(prevOv.date),
                    )
                }
            } else if (prevOv != null && prevOv.date == today.toString()) {
                emit(
                    entityKey("day_plan_override", prevOv.date),
                    encodeDeleteDayPlanOverride(prevOv.date),
                )
            }
        }

        // 6. Triage decisions
        val beforeTriage = before.triageDecisions.orEmpty()
        val afterTriage = after.triageDecisions.orEmpty()
        for ((pairKey, entry) in afterTriage) {
            if (beforeTriage[pairKey] != entry && entry.isValid) {
                emit(
                    entityKey("triage_decision", entry.pairKey),
                    encodeTriageDecision(
                        iosWorkoutId = entry.iosWorkoutId,
                        androidWorkoutId = entry.androidWorkoutId,
                        decision = entry.decision,
                    ),
                )
            }
        }
        for ((pairKey, prevEntry) in beforeTriage) {
            if (pairKey !in afterTriage && prevEntry.isValid) {
                emit(
                    entityKey("triage_decision", prevEntry.pairKey),
                    encodeTriageDecision(
                        iosWorkoutId = prevEntry.iosWorkoutId,
                        androidWorkoutId = prevEntry.androidWorkoutId,
                        decision = "undo",
                    ),
                )
            }
        }

        return out
    }

    /**
     * Seeds unsynced local state on first start (`!hasCompletedInitialSync`) or reseed after
     * unpaired edits BEFORE the next Vault pull so local overrides, workouts, sets, routines,
     * gyms, reviews, preferences, and triage decisions are uploaded first and cannot be silently
     * clobbered by older Vault values.
     */
    fun seedInitialLocalMutations(
        log: TrainingLog,
        alreadyQueuedKeys: Set<String>,
        entityRevisions: Map<String, Long>,
        defaultBaseRevision: Long = 0L,
        previouslySyncedLiveKeys: Set<String>? = null,
    ): List<QueuedTrainingMutation> {
        val out = ArrayList<QueuedTrainingMutation>()

        fun emitIfAbsent(key: String, op: JsonObject) {
            if (key in alreadyQueuedKeys) return
            if (out.any { it.entityKey == key }) return
            out.add(
                QueuedTrainingMutation(
                    mutationId = UUID.randomUUID().toString().lowercase(),
                    entityKey = key,
                    baseRevision = entityRevisions[key] ?: defaultBaseRevision,
                    hasUserEdit = true,
                    op = op,
                ),
            )
        }

        // Always seed day-plan override if present locally.
        log.dayPlanOverride?.takeIf { it.isValid }?.let { ov ->
            emitIfAbsent(entityKey("day_plan_override", ov.date), encodeUpsertDayPlanOverride(ov))
        }

        // Always seed local triage decisions if present.
        log.triageDecisions?.values?.forEach { entry ->
            if (entry.isValid) {
                emitIfAbsent(
                    entityKey("triage_decision", entry.pairKey),
                    encodeTriageDecision(
                        iosWorkoutId = entry.iosWorkoutId,
                        androidWorkoutId = entry.androidWorkoutId,
                        decision = entry.decision,
                    ),
                )
            }
        }

        // Only seed gyms when settings have been explicitly configured (never push untouched fresh-install defaults).
        val untouchedDefaults = log.hasUntouchedDefaults
        if (!untouchedDefaults) {
            val refGymIds = referencedGymIds(log)
            for (gym in log.gyms) {
                val id = normalizeId(gym.id)
                if (id in refGymIds) {
                    emitIfAbsent(entityKey("gym", id), encodeUpsertGym(gym))
                }
            }
        }

        // Seed saved routines.
        for (routine in log.savedRoutines) {
            val id = normalizeId(routine.id)
            emitIfAbsent(entityKey("routine", id), encodeUpsertRoutine(routine))
        }

        // Seed active + historical workouts, sets (after parent workout), and reviews.
        val sessions = allSessionsById(log)
        for ((id, pair) in sessions) {
            val (session, status) = pair
            if (!untouchedDefaults) {
                val gymId = normalizeId(session.plan.gym.id)
                emitIfAbsent(entityKey("gym", gymId), encodeUpsertGym(session.plan.gym))
            }
            emitIfAbsent(entityKey("workout", id), encodeUpsertWorkout(session, status))
            for ((setId, entry) in indexedSets(session)) {
                emitIfAbsent(
                    entityKey("set", setId),
                    encodeUpsertSet(
                        setId = setId,
                        workoutId = id,
                        completedIndex = entry.first,
                        set = entry.second,
                    ),
                )
            }
            session.review?.let { review ->
                val reviewId = deterministicReviewId(session.id)
                emitIfAbsent(
                    entityKey("review", reviewId),
                    encodeUpsertReview(reviewId = reviewId, workoutId = id, review = review),
                )
            }
        }

        // Seed user preferences whenever the log has been explicitly configured (never untouched defaults).
        val hasLocalConfiguration = !untouchedDefaults && (
            log.selectedGymID != null ||
                sessions.isNotEmpty() ||
                log.savedRoutines.isNotEmpty() ||
                log.preferences.isNotEmpty() ||
                !log.preferenceNotes.isNullOrEmpty() ||
                !log.loadingSchemes.isNullOrEmpty() ||
                !log.recoveryOverrides.isNullOrEmpty() ||
                log.strengthProfile != null ||
                log.variability != null ||
                log.goal != null ||
                log.trainingDaysPerWeek != null ||
                log.startWithSuggestions != null ||
                log.restAlertsEnabled != null ||
                log.anchorHeavyBarbellFirst != null ||
                log.coachPriority != null ||
                !log.pausedDays.isNullOrEmpty() ||
                log.dayPlanOverride != null ||
                !log.triageDecisions.isNullOrEmpty()
            )
        if (hasLocalConfiguration) {
            for ((scopeKey, value) in extractSyncablePreferences(log)) {
                val (scope, prefKey) = scopeKey
                emitIfAbsent(
                    entityKey("preference", "$scope:$prefKey"),
                    encodeUpsertPreference(scope, prefKey, value),
                )
            }
        }

        // On reseed after unpaired edits, also emit deletes for previously synced entities removed locally while unpaired.
        if (!previouslySyncedLiveKeys.isNullOrEmpty()) {
            val currentKeys = liveEntityKeys(log)
            for (removedKey in previouslySyncedLiveKeys) {
                if (removedKey in currentKeys) continue
                val deleteOp = encodeDeleteForEntityKey(removedKey) ?: continue
                emitIfAbsent(removedKey, deleteOp)
            }
        }

        return out
    }

    fun liveEntityKeys(log: TrainingLog): Set<String> {
        val keys = LinkedHashSet<String>()
        log.dayPlanOverride?.takeIf { it.isValid }?.let { ov ->
            keys.add(entityKey("day_plan_override", ov.date))
        }
        log.triageDecisions?.values?.forEach { entry ->
            if (entry.isValid) {
                keys.add(entityKey("triage_decision", entry.pairKey))
            }
        }
        val refGymIds = referencedGymIds(log)
        for (gym in log.gyms) {
            val id = normalizeId(gym.id)
            if (id in refGymIds) {
                keys.add(entityKey("gym", id))
            }
        }
        for (routine in log.savedRoutines) {
            keys.add(entityKey("routine", normalizeId(routine.id)))
        }
        val sessions = allSessionsById(log)
        for ((id, pair) in sessions) {
            val (session, _) = pair
            keys.add(entityKey("gym", normalizeId(session.plan.gym.id)))
            keys.add(entityKey("workout", id))
            for (setId in indexedSets(session).keys) {
                keys.add(entityKey("set", setId))
            }
            if (session.review != null) {
                keys.add(entityKey("review", deterministicReviewId(session.id)))
            }
        }
        for ((scopeKey, _) in extractSyncablePreferences(log)) {
            val (scope, prefKey) = scopeKey
            keys.add(entityKey("preference", "$scope:$prefKey"))
        }
        return keys
    }

    fun encodeDeleteForEntityKey(key: String): JsonObject? {
        val colonIdx = key.indexOf(':')
        if (colonIdx <= 0 || colonIdx >= key.lastIndex) return null
        val type = key.substring(0, colonIdx)
        val id = key.substring(colonIdx + 1)
        return when (type) {
            "gym" -> encodeDelete("delete_gym", "id", id)
            "routine" -> encodeDelete("delete_routine", "id", id)
            "workout" -> encodeDelete("delete_workout", "id", id)
            "set" -> encodeDelete("delete_set", "id", id)
            "review" -> encodeDelete("delete_review", "review_id", id)
            "day_plan_override" -> encodeDeleteDayPlanOverride(id)
            "preference" -> {
                val sep = id.indexOf(':')
                if (sep <= 0 || sep >= id.lastIndex) return null
                encodeDeletePreference(id.substring(0, sep), id.substring(sep + 1))
            }
            "triage_decision" -> {
                val sep = id.indexOf("::")
                if (sep <= 0 || sep + 2 > id.lastIndex) return null
                encodeTriageDecision(id.substring(0, sep), id.substring(sep + 2), "undo")
            }
            else -> null
        }
    }

    fun computeLogSha256(log: TrainingLog): String? = runCatching {
        val bytes = LocalLog.encode(log)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        digest.joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun encodeTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: String,
    ): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("triage_decision"))
        put("ios_workout_id", JsonPrimitive(iosWorkoutId))
        put("android_workout_id", JsonPrimitive(androidWorkoutId))
        put("decision", JsonPrimitive(decision))
    }

    fun encodeUpsertDayPlanOverride(override: DayPlanOverride): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("upsert_day_plan_override"))
        put("date", JsonPrimitive(override.date))
        put("day_plan_kind", JsonPrimitive(override.kind.name))
    }

    fun encodeDeleteDayPlanOverride(date: String): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("delete_day_plan_override"))
        put("date", JsonPrimitive(date))
    }

    private fun encodeDelete(kind: String, idField: String, idValue: String): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive(kind))
        put(idField, JsonPrimitive(idValue))
    }

    private fun encodeUpsertGym(gym: Gym): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("upsert_gym"))
        put("id", JsonPrimitive(normalizeId(gym.id)))
        put("name", JsonPrimitive(gym.name))
        put("unit", JsonPrimitive(gym.unit.rawValue))
        put(
            "equipment",
            buildJsonArray {
                gym.equipment.map { it.rawValue }.sorted().forEach { add(JsonPrimitive(it)) }
            },
        )
        put("bar_range", HearthJson.encodeToJsonElement(LoadRange.serializer(), gym.bar))
        put("dumbbell_range", HearthJson.encodeToJsonElement(LoadRange.serializer(), gym.dumbbell))
        put("single_dumbbell", gym.singleDumbbell?.let { JsonPrimitive(it) } ?: JsonNull)
        put(
            "bar_plates",
            gym.barPlates?.let { plates ->
                buildJsonArray { plates.forEach { add(JsonPrimitive(it)) } }
            } ?: JsonNull,
        )
        put(
            "bar_plate_pairs",
            gym.barPlatePairs?.let { pairs ->
                HearthJson.encodeToJsonElement(DoubleIntMapSerializer, pairs)
            } ?: JsonNull,
        )
        put("use_plate_increments", gym.usePlateIncrements?.let { JsonPrimitive(it) } ?: JsonNull)
        put(
            "custom_ranges",
            gym.customRanges?.let { ranges ->
                buildJsonObject {
                    ranges.entries.sortedBy { it.key.rawValue }.forEach { (eq, lr) ->
                        put(eq.rawValue, HearthJson.encodeToJsonElement(LoadRange.serializer(), lr))
                    }
                }
            } ?: JsonNull,
        )
    }

    private fun encodeUpsertRoutine(routine: SavedRoutine): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("upsert_routine"))
        put("id", JsonPrimitive(normalizeId(routine.id)))
        put("name", JsonPrimitive(routine.name))
        put("split", JsonPrimitive(routine.split.rawValue))
        put("minutes", JsonPrimitive(routine.minutes))
        put("unit", JsonPrimitive(routine.unit.rawValue))
        put("source_gym_name", routine.sourceGymName?.let { JsonPrimitive(it) } ?: JsonNull)
        put("default_mode", JsonPrimitive(routine.defaultMode.rawValue))
        put(
            "lifts",
            buildJsonArray {
                routine.lifts.forEach { lift ->
                    add(HearthJson.encodeToJsonElement(SavedRoutineLift.serializer(), lift))
                }
            },
        )
    }

    private fun encodeUpsertWorkout(session: TrainingSession, status: String): JsonObject = buildJsonObject {
        val workoutId = normalizeId(session.id)
        put("kind", JsonPrimitive("upsert_workout"))
        put("id", JsonPrimitive(workoutId))
        put("status", JsonPrimitive(status))
        put("gym_id", JsonPrimitive(normalizeId(session.plan.gym.id)))
        put("split", JsonPrimitive(session.plan.split.rawValue))
        put("minutes", JsonPrimitive(session.plan.minutes))
        put("plan", HearthJson.encodeToJsonElement(WorkoutPlan.serializer(), session.plan))
        put("started_at", JsonPrimitive(formatInstant(session.startedAt)))
        put("finished_at", session.finishedAt?.let { JsonPrimitive(formatInstant(it)) } ?: JsonNull)
        put(
            "prepared_set",
            session.preparedSet?.let { HearthJson.encodeToJsonElement(SetAdjustment.serializer(), it) } ?: JsonNull,
        )
        put("rest_started_at", session.restStartedAt?.let { JsonPrimitive(formatInstant(it)) } ?: JsonNull)
        put("rest_until", session.restUntil?.let { JsonPrimitive(formatInstant(it)) } ?: JsonNull)
        put("origin_record_id", JsonPrimitive(workoutId))
    }

    private fun encodeUpsertSet(
        setId: String,
        workoutId: String,
        completedIndex: Int,
        set: LoggedSet,
    ): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("upsert_set"))
        put("id", JsonPrimitive(setId))
        put("workout_id", JsonPrimitive(workoutId))
        put("completed_index", JsonPrimitive(completedIndex))
        put("exercise", JsonPrimitive(set.exercise.rawValue))
        put("load", JsonPrimitive(if (set.actual.load == 0.0) 0.0 else set.actual.load))
        put("reps", JsonPrimitive(set.actual.reps))
        put("is_warmup", JsonPrimitive(set.actual.isWarmup))
        put("reps_in_reserve", set.repsInReserve?.let { JsonPrimitive(it) } ?: JsonNull)
        put("logged_at", JsonPrimitive(formatInstant(set.loggedAt)))
    }

    private fun encodeUpsertReview(
        reviewId: String,
        workoutId: String,
        review: WorkoutReview,
    ): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("upsert_review"))
        put("review_id", JsonPrimitive(reviewId))
        put("target_kind", JsonPrimitive("training_workout"))
        put("training_workout_id", JsonPrimitive(workoutId))
        put("split", review.split?.let { JsonPrimitive(it.rawValue) } ?: JsonNull)
        put(
            "custom_muscles",
            buildJsonArray {
                review.customMuscles.map { it.rawValue }.sorted().forEach { add(JsonPrimitive(it)) }
            },
        )
        put("effort", review.effort?.let { JsonPrimitive(it) } ?: JsonNull)
        put(
            "feelings",
            buildJsonObject {
                review.feelings.entries.sortedBy { it.key.rawValue }.forEach { (muscle, feeling) ->
                    put(muscle.rawValue, JsonPrimitive(feeling.rawValue))
                }
            },
        )
        put("notes", JsonPrimitive(review.notes))
    }

    private fun encodeUpsertPreference(scope: String, prefKey: String, value: JsonElement): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("upsert_preference"))
        put("scope", JsonPrimitive(scope))
        put("pref_key", JsonPrimitive(prefKey))
        put("value", value)
    }

    private fun encodeDeletePreference(scope: String, prefKey: String): JsonObject = buildJsonObject {
        put("kind", JsonPrimitive("delete_preference"))
        put("scope", JsonPrimitive(scope))
        put("pref_key", JsonPrimitive(prefKey))
    }

    private fun referencedGymIds(log: TrainingLog): Set<String> {
        val ids = LinkedHashSet<String>()
        log.selectedGymID?.let { ids.add(normalizeId(it)) }
        log.setupGymID?.let { ids.add(normalizeId(it)) }
        log.temporaryGymReturnID?.let { ids.add(normalizeId(it)) }
        log.active?.let { ids.add(normalizeId(it.plan.gym.id)) }
        log.history.forEach { ids.add(normalizeId(it.plan.gym.id)) }
        return ids
    }

    private fun allSessionsById(log: TrainingLog): Map<String, Pair<TrainingSession, String>> {
        val map = LinkedHashMap<String, Pair<TrainingSession, String>>()
        for (session in log.history) {
            map[normalizeId(session.id)] = session to "completed"
        }
        log.active?.let { active ->
            map[normalizeId(active.id)] = active to "active"
        }
        return map
    }

    private fun indexedSets(session: TrainingSession): Map<String, Pair<Int, LoggedSet>> {
        val map = LinkedHashMap<String, Pair<Int, LoggedSet>>()
        session.completed.forEachIndexed { index, set ->
            val setId = stableSetId(session.id, index, set)
            map[setId] = index to set
        }
        return map
    }

    private fun extractSyncablePreferences(log: TrainingLog): Map<Pair<String, String>, JsonElement> {
        val prefs = LinkedHashMap<Pair<String, String>, JsonElement>()
        log.selectedGymID?.let { prefs["setting" to "selectedGymID"] = JsonPrimitive(normalizeId(it)) }
        prefs["setting" to "defaultSplit"] = JsonPrimitive(log.defaultSplit.rawValue)
        prefs["setting" to "minutes"] = JsonPrimitive(log.minutes)
        log.variability?.let { prefs["setting" to "variability"] = HearthJson.encodeToJsonElement(GenerationVariability.serializer(), it) }
        log.goal?.let { prefs["setting" to "goal"] = HearthJson.encodeToJsonElement(TrainingGoal.serializer(), it) }
        log.trainingDaysPerWeek?.let { prefs["setting" to "trainingDaysPerWeek"] = JsonPrimitive(it) }
        log.startWithSuggestions?.let { prefs["setting" to "startWithSuggestions"] = JsonPrimitive(it) }
        log.restAlertsEnabled?.let { prefs["setting" to "restAlertsEnabled"] = JsonPrimitive(it) }
        log.anchorHeavyBarbellFirst?.let { prefs["setting" to "anchorHeavyBarbellFirst"] = JsonPrimitive(it) }

        for ((exercise, pref) in log.preferences) {
            if (pref != Preference.neutral) {
                prefs["exercise_pref" to exercise.rawValue] = JsonPrimitive(pref.rawValue)
            }
        }
        log.preferenceNotes?.forEach { (exercise, note) ->
            prefs["exercise_note" to exercise.rawValue] = JsonPrimitive(note)
        }
        log.loadingSchemes?.forEach { (exercise, scheme) ->
            prefs["loading_scheme" to exercise.rawValue] = HearthJson.encodeToJsonElement(LoadingScheme.serializer(), scheme)
        }
        for ((group, target) in log.weeklyGoal) {
            prefs["weekly_goal" to group.rawValue] = JsonPrimitive(target)
        }
        log.pausedDays?.forEach { (method, split) ->
            prefs["paused_day" to method.rawValue] = JsonPrimitive(split.rawValue)
        }
        log.recoveryOverrides?.forEach { (muscle, override) ->
            prefs["recovery_override" to muscle.rawValue] = HearthJson.encodeToJsonElement(ManualRecoveryOverride.serializer(), override)
        }
        log.strengthProfile?.let { profile ->
            prefs["strength_profile" to "default"] = HearthJson.encodeToJsonElement(StrengthProfile.serializer(), profile)
        }
        log.coachPriority?.let { priority ->
            prefs["coach_priority" to "default"] = HearthJson.encodeToJsonElement(CoachPriority.serializer(), priority)
        }
        return prefs
    }

    private fun uuidV5(namespace: UUID, name: String): UUID {
        val md = MessageDigest.getInstance("SHA-1")
        val nsBytes = ByteBuffer.allocate(16)
            .putLong(namespace.mostSignificantBits)
            .putLong(namespace.leastSignificantBits)
            .array()
        md.update(nsBytes)
        md.update(name.toByteArray(Charsets.UTF_8))
        val digest = md.digest()
        digest[6] = ((digest[6].toInt() and 0x0f) or 0x50).toByte()
        digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
        val bb = ByteBuffer.wrap(digest)
        return UUID(bb.long, bb.long)
    }

    // --- Decoding helpers for Pull Payload ---

    fun decodeGym(record: SyncedGymRecord): Gym? = runCatching {
        val id = UUID.fromString(record.id)
        val unit = WeightUnit.entries.first { it.rawValue == record.unit }
        val equipment = HearthJson.decodeFromJsonElement(
            kotlinx.serialization.builtins.SetSerializer(Equipment.serializer()),
            record.equipment,
        )
        val bar = HearthJson.decodeFromJsonElement(LoadRange.serializer(), record.barRange)
        val dumbbell = HearthJson.decodeFromJsonElement(LoadRange.serializer(), record.dumbbellRange)
        val barPlates = record.barPlates?.takeUnless { it is JsonNull }?.let {
            HearthJson.decodeFromJsonElement(
                ListSerializer(Double.serializer()),
                it,
            )
        }
        val barPlatePairs = record.barPlatePairs?.takeUnless { it is JsonNull }?.let {
            HearthJson.decodeFromJsonElement(DoubleIntMapSerializer, it)
        }
        val customRanges = record.customRanges?.takeUnless { it is JsonNull }?.let {
            HearthJson.decodeFromJsonElement(
                SwiftMapSerializer(Equipment.serializer(), LoadRange.serializer()),
                it,
            )
        }
        Gym(
            id = id,
            name = record.name,
            equipment = equipment,
            unit = unit,
            bar = bar,
            dumbbell = dumbbell,
            singleDumbbell = record.singleDumbbell,
            barPlates = barPlates,
            barPlatePairs = barPlatePairs,
            usePlateIncrements = record.usePlateIncrements,
            customRanges = customRanges,
        ).takeIf { it.isValid }
    }.getOrNull()

    fun decodeRoutine(record: SyncedRoutineRecord): SavedRoutine? = runCatching {
        val id = UUID.fromString(record.id)
        val split = Split.entries.first { it.rawValue == record.split }
        val unit = WeightUnit.entries.first { it.rawValue == record.unit }
        val defaultMode = RoutineReloadMode.entries.firstOrNull { it.rawValue == record.defaultMode }
            ?: RoutineReloadMode.adapt
        val lifts = HearthJson.decodeFromJsonElement(
            kotlinx.serialization.builtins.ListSerializer(SavedRoutineLift.serializer()),
            record.lifts,
        )
        val updatedAt = record.updatedAt?.let { runCatching { parseInstant(it) }.getOrNull() } ?: Instant.now()
        SavedRoutine(
            id = id,
            name = record.name,
            split = split,
            minutes = record.minutes,
            unit = unit,
            sourceGymName = record.sourceGymName,
            defaultMode = defaultMode,
            lifts = lifts,
            updatedAt = updatedAt,
        ).takeIf { it.isValid }
    }.getOrNull()

    fun decodeSet(record: SyncedSetRecord): LoggedSet? = runCatching {
        val id = UUID.fromString(record.id)
        val exercise = Exercise.entries.first { it.rawValue == record.exercise }
        val loggedAt = parseInstant(record.loggedAt)
        LoggedSet(
            id = id,
            exercise = exercise,
            actual = SetTarget(load = record.load, reps = record.reps, isWarmup = record.isWarmup),
            repsInReserve = record.repsInReserve,
            loggedAt = loggedAt,
        )
    }.getOrNull()

    fun decodeReview(record: SyncedReviewRecord): WorkoutReview? = runCatching {
        val split = record.split?.let { raw -> Split.entries.firstOrNull { it.rawValue == raw } }
        val customMuscles = HearthJson.decodeFromJsonElement(
            kotlinx.serialization.builtins.SetSerializer(Muscle.serializer()),
            record.customMuscles,
        )
        val feelings = HearthJson.decodeFromJsonElement(
            SwiftMapSerializer(Muscle.serializer(), WorkoutReview.Feeling.serializer()),
            record.feelings,
        )
        WorkoutReview(
            split = split,
            customMuscles = customMuscles,
            effort = record.effort,
            feelings = feelings,
            notes = record.notes,
        ).takeIf { it.isValid && !it.isEmpty }
    }.getOrNull()

    fun decodeWorkoutPlan(planElement: JsonElement): WorkoutPlan? = runCatching {
        HearthJson.decodeFromJsonElement(WorkoutPlan.serializer(), planElement)
    }.getOrNull()

    fun decodePreparedSet(element: JsonElement?): SetAdjustment? =
        element?.takeUnless { it is JsonNull }?.let {
            runCatching { HearthJson.decodeFromJsonElement(SetAdjustment.serializer(), it) }.getOrNull()
        }
}

// ============================================================================
// Full Training Sync Coordinator (Items 1, 2, 3)
// ============================================================================

/**
 * End-to-end bidirectional training sync coordinator backed by an atomic disk-persisted
 * queue ([TrainingSyncQueueStore]).
 *
 * Guarantees:
 * - **Item 2 (Crash-Safe Disk Queue)**: Every local mutation in [WorkoutStore] (workouts, sets,
 *   gyms, routines, preferences, reviews, day-plan overrides) and explicit triage decisions are
 *   persisted atomically to disk with stable `mutation_id`s before returning. In-flight batches
 *   replay with the exact same `batch_id` + `mutation_id`s on retry so zero duplicates are created.
 * - **Item 3 (First-Start Local-Before-Pull)**: When `!hasCompletedInitialSync`, local
 *   `TrainingLog.dayPlanOverride` and unsynced local workouts/sets/gyms/routines/preferences are
 *   seeded and pushed BEFORE the first pull executes. If the push fails offline, the pull is
 *   skipped so Vault never overwrites newer local data.
 * - **Conflict Surfacing**: Any conflicts returned by push or pull are exposed on [openConflicts].
 */
class TrainingSyncCoordinator(
    private val store: WorkoutStore,
    private val transport: TrainingSyncTransport,
    queueFile: File? = null,
    private val now: () -> Instant = { Instant.now() },
    private val onLocalChangeQueued: (() -> Unit)? = null,
    private val applyOnStoreThread: suspend (() -> Unit) -> Unit = { block -> block() },
    vaultIdentity: String? = null,
    queueStoreOverride: TrainingSyncQueueStore? = null,
) {
    val queueStore: TrainingSyncQueueStore = queueStoreOverride ?: TrainingSyncQueueStore(queueFile, now = now)

    private val syncMutex = Mutex()
    private val _openConflicts = MutableStateFlow<List<TrainingSyncConflictRecord>>(emptyList())
    val openConflicts: StateFlow<List<TrainingSyncConflictRecord>> = _openConflicts.asStateFlow()

    val queueError: StateFlow<TrainingSyncQueueError?>
        get() = queueStore.errorFlow

    val lastSyncedRevision: Long
        get() = queueStore.lastPulledRevision

    val hasCompletedInitialSync: Boolean
        get() = queueStore.hasCompletedInitialSync

    val entityRevisions: Map<String, Long>
        get() = queueStore.entityRevisions

    val pendingMutations: List<QueuedTrainingMutation>
        get() = queueStore.pendingMutations

    val inFlightBatch: InFlightTrainingBatch?
        get() = queueStore.inFlightBatch

    init {
        runCatching { queueStore.reconcileVaultIdentity(vaultIdentity) }
        attachToStore()
    }

    private var isAttachedToStore: Boolean = false

    fun attachToStore() {
        isAttachedToStore = true
        store.onLogCommitted = { before, after ->
            val mutations = TrainingLogSyncMapper.timedDiff(
                before, after, queueStore.entityRevisions, queueStore.lastPulledRevision, now(),
            )
            if (mutations.isNotEmpty()) {
                val postSha = TrainingLogSyncMapper.computeLogSha256(after)
                // Never throw out of WorkoutStore.onLogCommitted (avoids false save failure and modal AlertDialog).
                // On write error or quarantined queue, queueStore retains pending mutations in memory and
                // publishes the error on queueStore.errorFlow for inline UI display.
                runCatching {
                    queueStore.enqueue(mutations, postLogSha256 = postSha)
                }
                onLocalChangeQueued?.invoke()
            }
        }
    }

    fun detachFromStore() {
        isAttachedToStore = false
        store.onLogCommitted = null
    }

    /**
     * Records a triage decision (`keep_separate` | `pair` | `undo`) locally and durably enqueues
     * it onto disk for Vault push.
     */
    fun enqueueTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: String,
    ) {
        val entry = TriageDecisionEntry(
            iosWorkoutId = iosWorkoutId,
            androidWorkoutId = androidWorkoutId,
            decision = decision,
        )
        require(entry.isValid) {
            "Invalid triage decision: ios='$iosWorkoutId', android='$androidWorkoutId', decision='$decision'"
        }
        val pairKey = entry.pairKey
        val key = TrainingLogSyncMapper.entityKey("triage_decision", pairKey)
        val alreadyStored = store.log.triageDecisions?.get(pairKey) == entry
        if (!alreadyStored && !store.loadFailed) {
            // The attached store queues a diff on commit. Sync waits for that write
            // before reading the pending mutations.
            if (store.recordTriageDecision(iosWorkoutId, androidWorkoutId, decision) && isAttachedToStore) {
                return
            }
        }
        val baseRev = queueStore.entityRevisions[key] ?: queueStore.lastPulledRevision
        val postSha = if (!store.loadFailed) TrainingLogSyncMapper.computeLogSha256(store.log) else null
        runCatching {
            queueStore.enqueue(
                listOf(
                    QueuedTrainingMutation(
                        mutationId = UUID.randomUUID().toString().lowercase(),
                        entityKey = key,
                        baseRevision = baseRev,
                        hasUserEdit = true,
                        fieldEdits = mapOf("decision" to now().toString()),
                        op = TrainingLogSyncMapper.encodeTriageDecision(
                            iosWorkoutId = iosWorkoutId,
                            androidWorkoutId = androidWorkoutId,
                            decision = decision,
                        ),
                    ),
                ),
                postLogSha256 = postSha,
            )
        }
        onLocalChangeQueued?.invoke()
    }

    /**
     * Seeds local state on first start (when `!hasCompletedInitialSync`) without issuing network I/O.
     */
    fun seedInitialLocalStateIfNeeded() {
        queueStore.seedIfNeeded { state, alreadyQueued ->
            TrainingLogSyncMapper.seedInitialLocalMutations(
                log = store.log,
                alreadyQueuedKeys = alreadyQueued,
                entityRevisions = state.entityRevisions,
            )
        }
    }

    /**
     * Reseeds any local edits or deletions made while unpaired before pushing/pulling so nothing is lost.
     */
    fun reseedUnpairedEditsIfNeeded() {
        if (store.loadFailed) return
        val currentSha = TrainingLogSyncMapper.computeLogSha256(store.log)
        val needsUnpairedReseed = queueStore.needsReseed ||
            (queueStore.lastTrackedLogSha256 != null && currentSha != null && currentSha != queueStore.lastTrackedLogSha256)
        if (!needsUnpairedReseed) return
        queueStore.reseedLocalState(postLogSha256 = currentSha) { state, alreadyQueued ->
            TrainingLogSyncMapper.seedInitialLocalMutations(
                log = store.log,
                alreadyQueuedKeys = alreadyQueued,
                entityRevisions = state.entityRevisions,
                defaultBaseRevision = state.lastPulledRevision,
                previouslySyncedLiveKeys = state.syncedLiveKeys,
            )
        }
    }

    /**
     * Pushes all queued mutations (replaying any interrupted `in_flight_batch` with its exact
     * `batch_id` + `mutation_id`s first). Throws if transport fails, leaving `in_flight_batch`
     * intact on disk for idempotent retry.
     */
    suspend fun pushPendingChanges(): List<FullTrainingSyncPushResponse> = syncMutex.withLock {
        store.snapshotForSync()
        queueStore.ensureHealthyForSync()
        pushPendingChangesLocked()
    }

    /**
     * Pulls deltas from Vault since `lastPulledRevision` and applies them to [WorkoutStore].
     */
    suspend fun pullAndApply(): Long = syncMutex.withLock {
        queueStore.ensureHealthyForSync()
        pullAndApplyLocked()
    }

    /**
     * Full serialized sync cycle:
     * 0. Verify queue health (fail closed on corrupt/wrong-schema queue or unwritable disk).
     * 1. On first start (`!hasCompletedInitialSync`) or after unpaired edits, seed/reseed local
     *    overrides/workouts/sets/routines/gyms/reviews/preferences/triage decisions to disk.
     * 2. Push all pending/in-flight mutations FIRST (aborting before pull if push fails!).
     * 3. Pull Vault deltas and apply cleanly without clobbering any newer pending mutations.
     */
    suspend fun sync(): Long = syncMutex.withLock {
        store.snapshotForSync()
        queueStore.ensureHealthyForSync()
        if (!queueStore.hasCompletedInitialSync) {
            seedInitialLocalStateIfNeeded()
        } else {
            reseedUnpairedEditsIfNeeded()
        }
        pushPendingChangesLocked()
        pullAndApplyLocked()
    }

    private suspend fun pushPendingChangesLocked(): List<FullTrainingSyncPushResponse> {
        val responses = ArrayList<FullTrainingSyncPushResponse>()
        while (true) {
            val sentAt = DateTimeFormatter.ISO_INSTANT.format(now().truncatedTo(ChronoUnit.SECONDS))
            val batch = queueStore.prepareInFlightBatch(sentAt) ?: break
            val request = FullTrainingSyncPushRequest(
                batchId = batch.batchId,
                clientSentAt = batch.clientSentAt,
                fieldEdits = batch.mutations.mapNotNull { m ->
                    m.fieldEdits?.let { m.mutationId to it }
                }.toMap().ifEmpty { null },
                mutations = batch.mutations.map { m ->
                    TrainingSyncWireMutation(
                        mutationId = m.mutationId,
                        baseRevision = m.baseRevision,
                        hasUserEdit = m.hasUserEdit,
                        changedFields = m.changedFields,
                        op = m.op,
                    )
                },
            )
            val payloadJson = TrainingSyncWireJson.encodeToString(FullTrainingSyncPushRequest.serializer(), request)
            val responseJson = transport.pushTraining(payloadJson)
            val response = TrainingSyncWireJson.decodeFromString(FullTrainingSyncPushResponse.serializer(), responseJson)

            val updatedRevs = LinkedHashMap<String, Long>()
            val cleanlyAppliedRevs = LinkedHashMap<String, Long>()
            val cleanStatuses = setOf("applied", "deleted", "no_op")
            for (outcome in response.outcomes) {
                val key = TrainingLogSyncMapper.entityKey(outcome.entityType, outcome.entityId)
                val rev = outcome.entityRevision ?: if (outcome.status in cleanStatuses) {
                    response.vaultRevision
                } else {
                    null
                }
                if (rev != null) {
                    val prev = updatedRevs[key] ?: 0L
                    if (rev > prev) updatedRevs[key] = rev
                }
            }
            for (m in batch.mutations) {
                val matching = response.outcomes.firstOrNull { it.mutationId == m.mutationId }
                val isClean = when {
                    matching != null -> matching.status in cleanStatuses
                    else -> response.conflicts.isEmpty()
                }
                if (isClean) {
                    val acceptedRev = matching?.entityRevision ?: response.vaultRevision
                    val prevUpdated = updatedRevs[m.entityKey] ?: 0L
                    if (acceptedRev > prevUpdated) {
                        updatedRevs[m.entityKey] = acceptedRev
                    }
                    val prevClean = cleanlyAppliedRevs[m.entityKey] ?: 0L
                    if (acceptedRev > prevClean) {
                        cleanlyAppliedRevs[m.entityKey] = acceptedRev
                    }
                }
            }

            if (response.conflicts.isNotEmpty()) {
                _openConflicts.value = (_openConflicts.value + response.conflicts).filter { it.status == "open" }.distinctBy { it.conflictId }
            }

            queueStore.completeInFlightBatch(
                batchId = batch.batchId,
                updatedEntityRevisions = updatedRevs,
                cleanlyAppliedRevisions = cleanlyAppliedRevs,
            )
            responses.add(response)
        }
        return responses
    }

    private suspend fun pullAndApplyLocked(): Long {
        val sinceRev = queueStore.lastPulledRevision
        val rawJson = transport.pullTraining(sinceRev)
        val payload = TrainingSyncWireJson.decodeFromString(FullTrainingSyncPullPayload.serializer(), rawJson)
        require(payload.sinceRevision == sinceRev && payload.currentRevision >= sinceRev) {
            "Invalid training pull cursor: since=${payload.sinceRevision}, current=${payload.currentRevision}, local=$sinceRev"
        }

        val before = store.snapshotForSync()
        val pendingKeys = queueStore.pendingEntityKeys()
        var publication: (() -> Unit)? = null
        val updatedRevisions = store.mergeTrainingPull(
            before = before,
            payload = payload,
            knownEntityRevisions = queueStore.entityRevisions,
            skipEntityKeys = pendingKeys,
        ) { publication = it }
        val snapshot = store.log.takeUnless { store.loadFailed }
        publication?.let { applyOnStoreThread(it) }
        val postPullSha = snapshot?.let(TrainingLogSyncMapper::computeLogSha256)
        val postPullLiveKeys = snapshot?.let(TrainingLogSyncMapper::liveEntityKeys)

        // open_conflicts is a complete snapshot. Only resolved_conflicts is cursor-scoped.
        _openConflicts.value = payload.openConflicts.filter { it.status == "open" }
        queueStore.advancePullCursor(
            newRevision = payload.currentRevision,
            updatedEntityRevisions = updatedRevisions,
            markInitialSyncComplete = true,
            postPullLogSha256 = postPullSha,
            postPullLiveKeys = postPullLiveKeys,
        )
        return queueStore.lastPulledRevision
    }

    fun markConflictResolved(conflictId: String) {
        _openConflicts.value = _openConflicts.value.filterNot { it.conflictId == conflictId }
    }
}
