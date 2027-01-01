package app.hearthfit.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * Full-protocol in-memory Vault simulator covering ALL 8 entity types and ALL 7 tombstone types
 * (`gym`, `routine`, `workout`, `set`, `preference`, `review`, `day_plan_override`, `triage_decision`).
 */
private class FullProtocolTestVault {
    private var revision: Long = 0L
    private val gyms = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val routines = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val workouts = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val sets = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val reviews = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val preferences = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val overrides = LinkedHashMap<String, Pair<DayPlanKind, Long>>()
    private val triageDecisions = LinkedHashMap<String, Triple<JsonObject, Long, String>>()
    private val tombstones = LinkedHashMap<String, TombstoneEntry>()

    val pushedMutations = ArrayList<TrainingSyncWireMutation>()
    var pushCalls = 0
    var pullCalls = 0

    data class TombstoneEntry(
        val entityType: String,
        val entityId: String,
        val deletedRevision: Long,
        val preDeleteSnapshot: JsonElement? = null,
    )

    fun liveGymIds(): Set<String> = gyms.keys.toSet()
    fun liveRoutineIds(): Set<String> = routines.keys.toSet()
    fun liveWorkoutIds(): Set<String> = workouts.keys.toSet()
    fun liveSetIds(): Set<String> = sets.keys.toSet()
    fun liveReviewIds(): Set<String> = reviews.keys.toSet()
    fun livePreferenceKeys(): Set<String> = preferences.keys.toSet()
    fun triageDecision(pairKey: String): String? =
        triageDecisions[pairKey]?.first?.get("decision")?.jsonPrimitive?.content

    fun transportFor(deviceId: String): TrainingSyncTransport = object : TrainingSyncTransport {
        override suspend fun pushTraining(payloadJson: String): String {
            pushCalls += 1
            val req = TrainingSyncWireJson.decodeFromString(FullTrainingSyncPushRequest.serializer(), payloadJson)
            val outcomes = ArrayList<TrainingSyncMutationOutcome>()
            val conflicts = ArrayList<TrainingSyncConflictRecord>()

            for (m in req.mutations) {
                pushedMutations.add(m)
                val op = m.op
                when (val kind = op["kind"]?.jsonPrimitive?.content) {
                    "upsert_gym" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        revision += 1L
                        gyms[id] = op to revision
                        tombstones.remove("gym:$id")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "gym", id, "applied", revision))
                    }
                    "delete_gym" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        val prev = gyms.remove(id)?.first
                        revision += 1L
                        tombstones["gym:$id"] = TombstoneEntry("gym", id, revision, prev)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "gym", id, "deleted", revision))
                    }
                    "upsert_routine" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        revision += 1L
                        routines[id] = op to revision
                        tombstones.remove("routine:$id")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "routine", id, "applied", revision))
                    }
                    "delete_routine" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        val prev = routines.remove(id)?.first
                        revision += 1L
                        tombstones["routine:$id"] = TombstoneEntry("routine", id, revision, prev)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "routine", id, "deleted", revision))
                    }
                    "upsert_workout" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        revision += 1L
                        workouts[id] = op to revision
                        tombstones.remove("workout:$id")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "workout", id, "applied", revision))
                    }
                    "delete_workout" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        val prev = workouts.remove(id)?.first
                        revision += 1L
                        tombstones["workout:$id"] = TombstoneEntry("workout", id, revision, prev)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "workout", id, "deleted", revision))
                    }
                    "upsert_set" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        revision += 1L
                        sets[id] = op to revision
                        tombstones.remove("set:$id")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "set", id, "applied", revision))
                    }
                    "delete_set" -> {
                        val id = op["id"]!!.jsonPrimitive.content.lowercase()
                        val prev = sets.remove(id)?.first
                        revision += 1L
                        tombstones["set:$id"] = TombstoneEntry("set", id, revision, prev)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "set", id, "deleted", revision))
                    }
                    "upsert_review" -> {
                        val id = op["review_id"]!!.jsonPrimitive.content.lowercase()
                        revision += 1L
                        reviews[id] = op to revision
                        tombstones.remove("review:$id")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "review", id, "applied", revision))
                    }
                    "delete_review" -> {
                        val id = op["review_id"]!!.jsonPrimitive.content.lowercase()
                        val prev = reviews.remove(id)?.first
                        revision += 1L
                        tombstones["review:$id"] = TombstoneEntry("review", id, revision, prev)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "review", id, "deleted", revision))
                    }
                    "upsert_preference" -> {
                        val scope = op["scope"]!!.jsonPrimitive.content
                        val prefKey = op["pref_key"]!!.jsonPrimitive.content
                        val eid = "$scope:$prefKey"
                        revision += 1L
                        preferences[eid] = op to revision
                        tombstones.remove("preference:$eid")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "preference", eid, "applied", revision))
                    }
                    "delete_preference" -> {
                        val scope = op["scope"]!!.jsonPrimitive.content
                        val prefKey = op["pref_key"]!!.jsonPrimitive.content
                        val eid = "$scope:$prefKey"
                        val prev = preferences.remove(eid)?.first
                        revision += 1L
                        tombstones["preference:$eid"] = TombstoneEntry("preference", eid, revision, prev)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "preference", eid, "deleted", revision))
                    }
                    "upsert_day_plan_override" -> {
                        val date = op["date"]!!.jsonPrimitive.content
                        val planKind = DayPlanKind.valueOf(op["day_plan_kind"]!!.jsonPrimitive.content)
                        revision += 1L
                        overrides[date] = planKind to revision
                        tombstones.remove("day_plan_override:$date")
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "day_plan_override", date, "applied", revision))
                    }
                    "delete_day_plan_override" -> {
                        val date = op["date"]!!.jsonPrimitive.content
                        overrides.remove(date)
                        revision += 1L
                        tombstones["day_plan_override:$date"] = TombstoneEntry("day_plan_override", date, revision)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "day_plan_override", date, "deleted", revision))
                    }
                    "triage_decision" -> {
                        val iosId = op["ios_workout_id"]!!.jsonPrimitive.content
                        val andId = op["android_workout_id"]!!.jsonPrimitive.content
                        val decision = op["decision"]!!.jsonPrimitive.content
                        val pairKey = "$iosId::$andId"
                        val existing = triageDecisions[pairKey]
                        if (existing != null && m.baseRevision < existing.second &&
                            existing.first["decision"]!!.jsonPrimitive.content != decision
                        ) {
                            val cid = "conf_triage_${conflicts.size + 1}"
                            val conflict = TrainingSyncConflictRecord(
                                conflictId = cid,
                                entityType = "triage_decision",
                                entityId = pairKey,
                                fieldName = "decision",
                                conflictKind = "concurrent_field_edit",
                                baseRevision = m.baseRevision,
                                acceptedRevision = existing.second,
                                acceptedValue = existing.first["decision"]!!,
                                acceptedByDeviceId = existing.third,
                                incomingValue = JsonPrimitive(decision),
                                incomingByDeviceId = deviceId,
                                incomingMutationId = m.mutationId,
                                status = "open",
                            )
                            conflicts.add(conflict)
                            outcomes.add(
                                TrainingSyncMutationOutcome(
                                    m.mutationId,
                                    "triage_decision",
                                    pairKey,
                                    "conflicted",
                                    existing.second,
                                ),
                            )
                        } else {
                            revision += 1L
                            triageDecisions[pairKey] = Triple(op, revision, deviceId)
                            outcomes.add(
                                TrainingSyncMutationOutcome(
                                    m.mutationId,
                                    "triage_decision",
                                    pairKey,
                                    "applied",
                                    revision,
                                ),
                            )
                        }
                    }
                    else -> error("Unsupported op kind: $kind")
                }
            }

            val resp = FullTrainingSyncPushResponse(
                batchId = req.batchId,
                vaultRevision = revision,
                idempotentReplay = false,
                outcomes = outcomes,
                conflicts = conflicts,
            )
            return TrainingSyncWireJson.encodeToString(FullTrainingSyncPushResponse.serializer(), resp)
        }

        override suspend fun pullTraining(sinceRevision: Long): String {
            pullCalls += 1
            val body = buildJsonObject {
                put("current_revision", JsonPrimitive(revision))
                put("since_revision", JsonPrimitive(sinceRevision))
                put(
                    "gyms",
                    buildJsonArray {
                        gyms.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(buildJsonObject {
                                for ((k, v) in op) if (k != "kind") put(k, v)
                                put("revision", JsonPrimitive(rev))
                            })
                        }
                    },
                )
                put(
                    "routines",
                    buildJsonArray {
                        routines.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(buildJsonObject {
                                for ((k, v) in op) if (k != "kind") put(k, v)
                                put("revision", JsonPrimitive(rev))
                            })
                        }
                    },
                )
                put(
                    "workouts",
                    buildJsonArray {
                        workouts.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(buildJsonObject {
                                for ((k, v) in op) if (k != "kind") put(k, v)
                                put("revision", JsonPrimitive(rev))
                            })
                        }
                    },
                )
                put(
                    "sets",
                    buildJsonArray {
                        sets.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(buildJsonObject {
                                for ((k, v) in op) if (k != "kind") put(k, v)
                                put("revision", JsonPrimitive(rev))
                            })
                        }
                    },
                )
                put(
                    "preferences",
                    buildJsonArray {
                        preferences.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(buildJsonObject {
                                for ((k, v) in op) if (k != "kind") put(k, v)
                                put("revision", JsonPrimitive(rev))
                            })
                        }
                    },
                )
                put(
                    "reviews",
                    buildJsonArray {
                        reviews.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(buildJsonObject {
                                for ((k, v) in op) if (k != "kind") put(k, v)
                                put("revision", JsonPrimitive(rev))
                            })
                        }
                    },
                )
                put(
                    "triage_decisions",
                    buildJsonArray {
                        triageDecisions.entries.filter { it.value.second > sinceRevision }.forEach { (pairKey, triple) ->
                            val (op, rev, dev) = triple
                            add(buildJsonObject {
                                put("pair_key", JsonPrimitive(pairKey))
                                put("ios_workout_id", op["ios_workout_id"]!!)
                                put("android_workout_id", op["android_workout_id"]!!)
                                put("decision", op["decision"]!!)
                                put("vault_revision", JsonPrimitive(rev))
                                put("decided_by_device_id", JsonPrimitive(dev))
                                put("updated_at", JsonPrimitive("2026-06-15T12:00:00Z"))
                            })
                        }
                    },
                )
                put(
                    "day_plan_overrides",
                    buildJsonArray {
                        overrides.entries.filter { it.value.second > sinceRevision }.forEach { (date, pair) ->
                            add(buildJsonObject {
                                put("date", JsonPrimitive(date))
                                put("kind", JsonPrimitive(pair.first.name))
                                put("revision", JsonPrimitive(pair.second))
                            })
                        }
                    },
                )
                put(
                    "tombstones",
                    buildJsonArray {
                        tombstones.values.filter { it.deletedRevision > sinceRevision }.forEach { t ->
                            add(buildJsonObject {
                                put("entity_type", JsonPrimitive(t.entityType))
                                put("entity_id", JsonPrimitive(t.entityId))
                                put("deleted_revision", JsonPrimitive(t.deletedRevision))
                                if (t.preDeleteSnapshot != null) {
                                    put("pre_delete_snapshot", t.preDeleteSnapshot)
                                }
                            })
                        }
                    },
                )
                put("open_conflicts", JsonArray(emptyList()))
                put("resolved_conflicts", JsonArray(emptyList()))
            }
            return body.toString()
        }
    }
}

class TrainingSyncPr62FixesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val baseInstant: Instant = Instant.parse("2026-06-15T12:00:00Z")

    private fun createSeededStore(name: String, clock: () -> Instant = { baseInstant }): Pair<WorkoutStore, File> {
        val file = File(folder.root, "$name.json")
        val store = WorkoutStore(file = LocalLog(file), now = clock)
        assertTrue(
            store.finishSetup(
                TrainingSetup(
                    goal = TrainingGoal.balanced,
                    days = 3,
                    minutes = 45,
                    gym = Gym.starters.first(),
                    startWithSuggestions = true,
                ),
            ),
        )
        return store to file
    }

    @Test
    fun syncSnapshotWaitsForQueuedLocalEdits() = runTest {
        val store = WorkoutStore(LocalLog(File(folder.root, "async.json")), syncWrites = this)
        val queued = mutableListOf<Int>()
        store.onLogCommitted = { _, next -> queued.add(next.minutes) }
        assertTrue(store.save { it.copy(minutes = 30) })
        assertTrue(store.save { it.copy(minutes = 45) })
        assertTrue(queued.isEmpty())
        val snapshot = async(start = CoroutineStart.UNDISPATCHED) { store.snapshotForSync() }
        assertFalse(snapshot.isCompleted)
        assertEquals(45, snapshot.await().minutes)
        assertEquals(listOf(30, 45), queued)

        assertTrue(store.save { it.copy(minutes = 30) })
        store.onLogCommitted = { _, _ -> error("Edit crossed a pairing boundary") }
        store.snapshotForSync()
        assertEquals(listOf(30, 45), queued)
    }

    @Test
    fun localCommitWinsIfLogChangesDuringBackgroundMerge() {
        val (store, file) = createSeededStore("concurrent")
        val before = store.log
        var commits = 0
        store.onLogCommitted = { _, _ -> commits++ }
        assertTrue(store.save { it.copy(minutes = 30) })
        val payload = FullTrainingSyncPullPayload(
            currentRevision = 1,
            sinceRevision = 0,
            dayPlanOverrides = listOf(SyncedDayPlanOverrideRecord(
                baseInstant.atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(),
                DayPlanKind.rest, revision = 1,
            )),
        )
        val failure = runCatching {
            store.mergeTrainingPull(before, payload, emptyMap(), emptySet()) { it() }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(30, store.log.minutes)
        assertNull(store.log.dayPlanOverride)
        assertEquals(store.log, LocalLog(file).load())
        assertFalse(folder.root.listFiles().orEmpty().any { it.name.endsWith(".tmp") })

        store.applySyncedTrainingPull(payload)
        assertEquals(DayPlanKind.rest, store.log.dayPlanOverride?.kind)
        assertEquals(30, store.log.minutes)
        assertEquals(1, commits)
        assertEquals(store.log, LocalLog(file).load())
    }

    private fun buildBenchPlan(gym: Gym, setCount: Int = 2): WorkoutPlan = WorkoutPlan(
        gym = gym,
        split = Split.push,
        minutes = 30,
        lifts = listOf(
            PlannedLift(
                exercise = Exercise.benchPress,
                sets = List(setCount) { SetTarget(load = 135.0, reps = 8) },
            ),
        ),
        isReplay = true,
    )

    // =========================================================================
    // Item 1: Triage decisions (enqueue, upload, pull, apply, undo)
    // =========================================================================

    @Test
    fun triageDecisionEnqueueUploadPullApplyAndUndoRoundTrip() = runBlocking {
        val vault = FullProtocolTestVault()
        val (storeA, fileA) = createSeededStore("triage-a")
        val (storeB, fileB) = createSeededStore("triage-b")
        val coordA = TrainingSyncCoordinator(storeA, vault.transportFor("android-a"), File(folder.root, "triage-a.q"), now = { baseInstant })
        val coordB = TrainingSyncCoordinator(storeB, vault.transportFor("android-b"), File(folder.root, "triage-b.q"), now = { baseInstant })

        coordA.sync()
        coordB.sync()

        // 1. Device A merges a pair -> recorded locally, enqueued with exact Vault schema, uploaded
        coordA.enqueueTriageDecision("ios-wk-100", "android-wk-200", "pair")
        assertEquals(
            TriageDecisionEntry("ios-wk-100", "android-wk-200", "pair"),
            storeA.triageDecisions["ios-wk-100::android-wk-200"],
        )
        assertEquals(
            TriageDecisionEntry("ios-wk-100", "android-wk-200", "pair"),
            LocalLog(fileA).load().triageDecisions?.get("ios-wk-100::android-wk-200"),
        )
        coordA.sync()

        val pushedTriage = vault.pushedMutations.last { it.op["kind"]?.jsonPrimitive?.content == "triage_decision" }
        assertEquals("ios-wk-100", pushedTriage.op["ios_workout_id"]?.jsonPrimitive?.content)
        assertEquals("android-wk-200", pushedTriage.op["android_workout_id"]?.jsonPrimitive?.content)
        assertEquals("pair", pushedTriage.op["decision"]?.jsonPrimitive?.content)
        assertEquals("pair", vault.triageDecision("ios-wk-100::android-wk-200"))

        // 2. Device B pulls -> applies triage decision into WorkoutStore + persists to disk
        coordB.sync()
        assertEquals(
            TriageDecisionEntry("ios-wk-100", "android-wk-200", "pair"),
            storeB.triageDecisions["ios-wk-100::android-wk-200"],
        )
        assertEquals(
            TriageDecisionEntry("ios-wk-100", "android-wk-200", "pair"),
            LocalLog(fileB).load().triageDecisions?.get("ios-wk-100::android-wk-200"),
        )

        // 3. Device B changes to keep_separate -> Device A pulls keep_separate
        coordB.enqueueTriageDecision("ios-wk-100", "android-wk-200", "keep_separate")
        coordB.sync()
        coordA.sync()
        assertEquals("keep_separate", storeA.triageDecisions["ios-wk-100::android-wk-200"]?.decision)

        // 4. Device A sends undo -> Device B pulls undo
        coordA.enqueueTriageDecision("ios-wk-100", "android-wk-200", "undo")
        coordA.sync()
        coordB.sync()
        assertEquals("undo", storeB.triageDecisions["ios-wk-100::android-wk-200"]?.decision)
    }

    // =========================================================================
    // Item 2: ALL tombstone types (pull + apply + local deletion emission)
    // =========================================================================

    @Test
    fun allTombstoneTypesPropagateClearLocalStateAndNeverResurrect() = runBlocking {
        val vault = FullProtocolTestVault()
        val (storeA, _) = createSeededStore("tomb-a")
        val (storeB, _) = createSeededStore("tomb-b")
        val coordA = TrainingSyncCoordinator(storeA, vault.transportFor("dev-a"), File(folder.root, "tomb-a.q"), now = { baseInstant })
        val coordB = TrainingSyncCoordinator(storeB, vault.transportFor("dev-b"), File(folder.root, "tomb-b.q"), now = { baseInstant })

        // Create every entity type on Device A:
        // 1) Custom second gym + switch back and forth
        val extraGym = Gym.starters.first().copy(id = UUID.randomUUID(), name = "Garage Gym")
        assertTrue(storeA.choose(extraGym))
        // 2) Saved routine
        val routine = storeA.saveCustomRoutine(
            name = "Upper Power",
            split = Split.push,
            minutes = 30,
            exercises = listOf(Exercise.benchPress),
        )!!
        // 3) Finished workout with 2 sets + WorkoutReview
        val plan = buildBenchPlan(extraGym, setCount = 2)
        assertTrue(storeA.save { it.beginning(plan, baseInstant) })
        assertTrue(storeA.save { it.recording(it.active!!.next!!, 135.0, 8, 2, baseInstant.plusSeconds(60)) })
        assertTrue(storeA.save { it.recording(it.active!!.next!!, 135.0, 8, 1, baseInstant.plusSeconds(120)) })
        storeA.end(showSummary = true)
        val workoutId = storeA.log.history.single().id
        val review = WorkoutReview(
            split = Split.push,
            effort = 8,
            feelings = mapOf(Muscle.chest to WorkoutReview.Feeling.fine),
            notes = "Felt sharp",
        )
        assertTrue(storeA.reviewSession(workoutId, review))
        // 4) Preferences across multiple scopes
        assertTrue(storeA.setGoal(TrainingGoal.strength))
        assertTrue(storeA.setVariability(GenerationVariability.low))
        assertTrue(storeA.setRestAlertsEnabled(false))
        assertTrue(storeA.setAnchorHeavyBarbellFirst(false))
        assertTrue(storeA.setPreference(Preference.preferred, Exercise.benchPress, note = "Pause at chest"))
        assertTrue(storeA.setLoadingScheme(LoadingScheme.topSetBackOff, Exercise.benchPress))
        assertTrue(storeA.setRecoveryOverride(85, Muscle.chest))
        assertTrue(storeA.setStrengthProfile(StrengthProfile(preferredName = "Alex")))
        assertTrue(storeA.savePriority(CoachPriority(split = Split.push, exercise = Exercise.benchPress)))
        // 5) Day-plan override
        assertTrue(storeA.selectDayPlan(DayPlanKind.cardio))
        // 6) Triage decision
        coordA.enqueueTriageDecision("ios-1", "and-1", "pair")

        // Sync A -> B and verify B received everything
        coordA.sync()
        coordB.sync()
        assertTrue(storeB.log.gyms.any { it.id == extraGym.id })
        assertTrue(storeB.savedRoutines.any { it.id == routine.id })
        assertEquals(1, storeB.log.history.size)
        assertEquals(2, storeB.log.history.single().completed.size)
        assertEquals(review, storeB.log.history.single().review)
        assertEquals(TrainingGoal.strength, storeB.log.goal)
        assertEquals(GenerationVariability.low, storeB.log.variability)
        assertEquals(false, storeB.log.restAlertsEnabled)
        assertEquals(false, storeB.log.anchorHeavyBarbellFirst)
        assertEquals("Pause at chest", storeB.log.preferenceNotes?.get(Exercise.benchPress))
        assertEquals(LoadingScheme.topSetBackOff, storeB.log.loadingSchemes?.get(Exercise.benchPress))
        assertNotNull(storeB.log.recoveryOverrides?.get(Muscle.chest))
        assertEquals("Alex", storeB.log.strengthProfile?.preferredName)
        assertNotNull(storeB.log.coachPriority)
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), storeB.log.dayPlanOverride)
        assertEquals("pair", storeB.triageDecisions["ios-1::and-1"]?.decision)

        // --- DELETE 1: Review tombstone clears local review on B without workout re-send ---
        assertTrue(storeA.reviewSession(workoutId, null))
        coordA.sync()
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_review" })
        coordB.sync()
        assertNull("Pulled review tombstone MUST clear local review on Device B", storeB.log.history.single().review)

        // --- DELETE 2: Preference tombstones across all scopes clear/reset local preferences on B ---
        assertTrue(storeA.setGoal(TrainingGoal.balanced))
        assertTrue(storeA.setVariability(GenerationVariability.balanced))
        assertTrue(storeA.setRestAlertsEnabled(true))
        assertTrue(storeA.setAnchorHeavyBarbellFirst(true))
        assertTrue(storeA.setPreference(Preference.neutral, Exercise.benchPress, note = ""))
        assertTrue(storeA.setLoadingScheme(Exercise.benchPress.defaultScheme(TrainingGoal.balanced), Exercise.benchPress))
        assertTrue(storeA.setRecoveryOverride(null, Muscle.chest))
        assertTrue(storeA.setStrengthProfile(null))
        assertTrue(storeA.savePriority(null))
        coordA.sync()
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_preference" })
        coordB.sync()
        assertNull(storeB.log.goal)
        assertNull(storeB.log.variability)
        assertNull(storeB.log.restAlertsEnabled)
        assertNull(storeB.log.anchorHeavyBarbellFirst)
        assertFalse(Exercise.benchPress in storeB.log.preferences)
        assertNull(storeB.log.preferenceNotes)
        assertNull(storeB.log.loadingSchemes)
        assertNull(storeB.log.recoveryOverrides)
        assertNull(storeB.log.strengthProfile)
        assertNull(storeB.log.coachPriority)

        // --- DELETE 3: Routine tombstone ---
        assertTrue(storeA.deleteRoutine(routine.id))
        coordA.sync()
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_routine" })
        coordB.sync()
        assertTrue(storeB.savedRoutines.isEmpty())

        // --- DELETE 4: Day-plan override tombstone ---
        assertTrue(storeA.clearDayPlanOverride())
        coordA.sync()
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_day_plan_override" })
        coordB.sync()
        assertNull(storeB.log.dayPlanOverride)

        // --- DELETE 5: Gym tombstone (even when previously selectedGymID on B!) ---
        val starterGym = Gym.starters.first()
        assertTrue(storeA.choose(starterGym))
        assertTrue(storeA.save { it.copy(gyms = it.gyms.filterNot { g -> g.id == extraGym.id }) })
        coordA.sync()
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_gym" })
        coordB.sync()
        assertFalse("Deleted gym MUST be removed on Device B", storeB.log.gyms.any { it.id == extraGym.id })
        assertEquals(starterGym.id, storeB.log.selectedGymID)

        // --- DELETE 6: Workout tombstone (and local workout deletion emits workout + set + review tombstones) ---
        val setsOnBBeforeWorkoutDelete = storeB.log.history.single().completed
        assertEquals(2, setsOnBBeforeWorkoutDelete.size)
        // First verify set tombstones (2nd set + LAST remaining set of finished session) on an isolated copy of storeB
        val (storeC, _) = createSeededStore("tomb-c")
        val coordC = TrainingSyncCoordinator(storeC, vault.transportFor("dev-c"), File(folder.root, "tomb-c.q"), now = { baseInstant })
        coordC.sync()
        assertEquals(1, storeC.log.history.size)
        val setsOnC = storeC.log.history.single().completed
        val setId1 = TrainingLogSyncMapper.stableSetId(workoutId, 0, setsOnC[0])
        val setId2 = TrainingLogSyncMapper.stableSetId(workoutId, 1, setsOnC[1])
        val setTombRev1 = coordC.lastSyncedRevision + 10L
        storeC.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = setTombRev1,
                sinceRevision = coordC.lastSyncedRevision,
                tombstones = listOf(SyncedTombstoneRecord("set", setId2.uppercase(), setTombRev1)),
            ),
        )
        assertEquals(1, storeC.log.history.single().completed.size)
        val setTombRev2 = setTombRev1 + 1L
        storeC.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = setTombRev2,
                sinceRevision = setTombRev1,
                tombstones = listOf(SyncedTombstoneRecord("set", setId1, setTombRev2)),
            ),
        )
        assertEquals(0, storeC.log.history.single().completed.size)
        assertTrue(storeC.log.isValid)
        // Also verify weekly_goal preference tombstone resets to default 12, and legacy aliases
        // ("setting:default_split", "exercise:<rawValue>") apply & tombstone cleanly.
        val prefTombRev = setTombRev2 + 1L
        assertTrue(storeC.save { it.copy(weeklyGoal = it.weeklyGoal + (TrainingGroup.push to 18)) })
        storeC.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = prefTombRev,
                sinceRevision = setTombRev2,
                preferences = listOf(
                    SyncedPreferenceRecord("setting", "default_split", JsonPrimitive(Split.push.rawValue), prefTombRev),
                    SyncedPreferenceRecord("exercise", Exercise.barbellRow.rawValue, JsonPrimitive(Preference.preferred.rawValue), prefTombRev),
                ),
                tombstones = listOf(SyncedTombstoneRecord("preference", "weekly_goal:${TrainingGroup.push.rawValue}", prefTombRev)),
            ),
        )
        assertEquals(12, storeC.log.weeklyGoal[TrainingGroup.push])
        assertEquals(Split.push, storeC.log.defaultSplit)
        assertEquals(Preference.preferred, storeC.log.preferences[Exercise.barbellRow])

        val aliasTombRev = prefTombRev + 1L
        storeC.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = aliasTombRev,
                sinceRevision = prefTombRev,
                tombstones = listOf(
                    SyncedTombstoneRecord("preference", "setting:default_split", aliasTombRev),
                    SyncedTombstoneRecord("preference", "exercise:${Exercise.barbellRow.rawValue}", aliasTombRev),
                ),
            ),
        )
        assertEquals(Split.full, storeC.log.defaultSplit)
        assertFalse(Exercise.barbellRow in storeC.log.preferences)

        // Now delete workout on A -> verify delete_workout + delete_set emitted -> sync B -> removed on B
        assertTrue(storeA.save { it.copy(history = emptyList()) })
        coordA.sync()
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_workout" })
        assertTrue(vault.pushedMutations.any { it.op["kind"]?.jsonPrimitive?.content == "delete_set" })
        coordB.sync()
        assertTrue("Deleted workout MUST be removed on Device B", storeB.log.history.isEmpty())

        // --- DELETE 7: Defensive triage_decision tombstone + undo ---
        val triageTombRev = coordB.lastSyncedRevision + 5L
        storeB.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = triageTombRev,
                sinceRevision = coordB.lastSyncedRevision,
                tombstones = listOf(SyncedTombstoneRecord("triage_decision", "ios-1::and-1", triageTombRev)),
            ),
        )
        assertNull(storeB.triageDecisions["ios-1::and-1"])

        // Extra syncs never resurrect any deleted entity on A or B
        coordA.sync()
        coordB.sync()
        assertTrue(storeB.log.history.isEmpty())
        assertTrue(storeB.savedRoutines.isEmpty())
        assertNull(storeB.log.dayPlanOverride)
        assertFalse(storeB.log.gyms.any { it.id == extraGym.id })
    }

    @Test
    fun activeSessionSetTombstoneClearsStalePreparedSetAndReviewTombstoneViaSnapshotClearsLocalReview() {
        val (store, _) = createSeededStore("active-and-snapshot")
        val gym = store.log.gym!!

        // 1. Finished workout with review cleared via non-deterministic review_id + pre_delete_snapshot
        val finishedPlan = buildBenchPlan(gym, setCount = 1)
        assertTrue(store.save { it.beginning(finishedPlan, baseInstant) })
        assertTrue(store.save { it.recording(it.active!!.next!!, 135.0, 8, 2, baseInstant.plusSeconds(30)) })
        store.end(showSummary = false)
        val wkId = store.log.history.single().id
        assertTrue(store.reviewSession(wkId, WorkoutReview(effort = 7, notes = "Solid")))
        assertNotNull(store.log.history.single().review)

        store.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = 5,
                sinceRevision = 0,
                tombstones = listOf(
                    SyncedTombstoneRecord(
                        entityType = "review",
                        entityId = UUID.randomUUID().toString(),
                        deletedRevision = 5,
                        preDeleteSnapshot = buildJsonObject {
                            put("training_workout_id", JsonPrimitive(wkId.toString().uppercase()))
                        },
                    ),
                ),
            ),
        )
        assertNull(store.log.history.single().review)

        // 2. Active workout with 1 logged set + preparedSet for slot 2 -> tombstone set 1 clears stale preparedSet
        val activePlan = buildBenchPlan(gym, setCount = 2)
        assertTrue(store.save { it.beginning(activePlan, baseInstant.plusSeconds(600)) })
        assertTrue(store.save { it.recording(it.active!!.next!!, 135.0, 8, 2, baseInstant.plusSeconds(660)) })
        val secondPos = store.log.active!!.next!!
        assertTrue(store.save { it.preparingNext(secondPos, 145.0, 6) })
        assertNotNull(store.log.active!!.preparedSet)
        val activeId = store.log.active!!.id
        val firstSetId = TrainingLogSyncMapper.stableSetId(activeId, 0, store.log.active!!.completed.single())

        store.applySyncedTrainingPull(
            FullTrainingSyncPullPayload(
                currentRevision = 6,
                sinceRevision = 5,
                tombstones = listOf(SyncedTombstoneRecord("set", firstSetId, 6)),
            ),
        )
        assertNotNull(store.log.active)
        assertTrue(store.log.active!!.completed.isEmpty())
        assertNull(store.log.active!!.preparedSet)
        assertTrue(store.log.isValid)
    }

    // =========================================================================
    // Item 3: Fail closed on corrupt / wrong-schema / failed-write queue
    // =========================================================================

    @Test
    fun corruptJsonQueueQuarantinesFileFailsClosedWithoutCrashingOrModalMessage() = runBlocking {
        val vault = FullProtocolTestVault()
        val (store, _) = createSeededStore("corrupt-queue")
        val queueFile = File(folder.root, "corrupt.sync-queue.json")
        val badContent = "{not valid json!!!"
        queueFile.writeText(badContent)

        // Construction MUST NOT crash at launch
        val coordinator = TrainingSyncCoordinator(
            store = store,
            transport = vault.transportFor("android-corrupt"),
            queueFile = queueFile,
            now = { baseInstant },
        )

        assertTrue(coordinator.queueStore.isFailedClosed)
        val qErr = coordinator.queueError.value
        assertNotNull(qErr)
        assertNotNull("Bad file must be quarantined aside, never deleted", qErr!!.quarantinedFile)
        assertTrue(qErr.quarantinedFile!!.exists())
        assertTrue(qErr.quarantinedFile!!.name.startsWith("corrupt.sync-queue.json.corrupt-"))
        assertEquals(badContent, qErr.quarantinedFile!!.readText())
        assertFalse("Original bad path moved aside to quarantine", queueFile.exists())

        // Sync fails closed with zero network calls
        val syncErr = runCatching { coordinator.sync() }.exceptionOrNull()
        assertTrue(syncErr is TrainingSyncQueueException)
        assertEquals(0, vault.pushCalls)
        assertEquals(0, vault.pullCalls)

        // Local edits STILL succeed without crashing or triggering WorkoutStore.message (no modal dialog!)
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        assertNull("Queue error must NEVER set WorkoutStore.message modal dialog", store.message)
        assertEquals(1, coordinator.pendingMutations.size)
        assertFalse("Quarantined queue must not silently overwrite original path", queueFile.exists())
    }

    @Test
    fun wrongSchemaVersionAndMissingSchemaVersionQuarantineAndFailClosed() = runBlocking {
        val vault = FullProtocolTestVault()
        val (store1, _) = createSeededStore("wrong-schema")
        val wrongSchemaFile = File(folder.root, "wrong-schema.sync-queue.json")
        val wrongContent = """{"schema_version":99,"has_completed_initial_sync":true,"pending_mutations":[]}"""
        wrongSchemaFile.writeText(wrongContent)

        val coord1 = TrainingSyncCoordinator(store1, vault.transportFor("dev-1"), wrongSchemaFile, now = { baseInstant })
        assertTrue(coord1.queueStore.isFailedClosed)
        val err1 = coord1.queueError.value!!
        assertTrue(err1.message.contains("schema_version=99"))
        assertEquals(wrongContent, err1.quarantinedFile!!.readText())
        assertTrue(runCatching { coord1.sync() }.exceptionOrNull() is TrainingSyncQueueException)
        assertEquals(0, vault.pushCalls)
        assertEquals(0, vault.pullCalls)

        // Also test missing schema_version (unrelated JSON object) and blank file
        val missingSchemaFile = File(folder.root, "missing-schema.sync-queue.json")
        missingSchemaFile.writeText("""{"foo":"bar"}""")
        val storeMissing = TrainingSyncQueueStore(missingSchemaFile, now = { baseInstant })
        assertTrue(storeMissing.isFailedClosed)
        assertEquals("""{"foo":"bar"}""", storeMissing.queueError!!.quarantinedFile!!.readText())

        val blankFile = File(folder.root, "blank.sync-queue.json")
        blankFile.writeText("   ")
        val storeBlank = TrainingSyncQueueStore(blankFile, now = { baseInstant })
        assertTrue(storeBlank.isFailedClosed)
        assertEquals("   ", storeBlank.queueError!!.quarantinedFile!!.readText())
    }

    @Test
    fun failedQueueWritePreservesPendingUploadsFailsClosedAndRecoversWhenDiskWritable() = runBlocking {
        val vault = FullProtocolTestVault()
        val (store, _) = createSeededStore("write-fail")
        val queueFile = File(folder.root, "write-fail.sync-queue.json")
        var failWrites = true

        val queueStore = TrainingSyncQueueStore(
            file = queueFile,
            now = { baseInstant },
            atomicWriter = { target, bytes ->
                if (failWrites) throw IOException("Simulated ENOSPC")
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            },
        )
        val coordinator = TrainingSyncCoordinator(
            store = store,
            transport = vault.transportFor("dev-write"),
            queueFile = queueFile,
            now = { baseInstant },
            queueStoreOverride = queueStore,
        )

        // Local edit while queue disk writes fail -> save succeeds, NO modal message, pending NOT dropped!
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        assertNull(store.message)
        assertTrue(queueStore.isFailedClosed)
        assertNotNull(queueStore.queueError)
        assertTrue(queueStore.queueError!!.isTransientWriteError)
        assertTrue(
            "Pending upload MUST NOT be dropped on write failure",
            queueStore.pendingMutations.any { it.entityKey == "day_plan_override:2026-06-15" },
        )

        // Sync fails closed while writes still fail
        assertTrue(runCatching { coordinator.sync() }.exceptionOrNull() is TrainingSyncQueueException)
        assertEquals(0, vault.pushCalls)
        assertEquals(0, vault.pullCalls)

        // Disk becomes writable again -> next sync persists preserved pending uploads and pushes cleanly!
        failWrites = false
        coordinator.sync()
        assertFalse(queueStore.isFailedClosed)
        assertNull(queueStore.queueError)
        assertTrue(queueStore.pendingMutations.isEmpty())
        assertEquals(1, vault.pushCalls)
        assertEquals(1, vault.pullCalls)
        assertTrue(queueFile.exists())

        // Also test write failure during completeInFlightBatch -> inFlightBatch MUST NOT be dropped!
        assertTrue(store.selectDayPlan(DayPlanKind.rest))
        val batch = queueStore.prepareInFlightBatch("2026-06-15T12:05:00Z")!!
        failWrites = true
        assertTrue(
            runCatching { queueStore.completeInFlightBatch(batch.batchId, emptyMap()) }.exceptionOrNull()
                is TrainingSyncQueueException,
        )
        assertNotNull("in_flight_batch must stay intact when completion persist fails", queueStore.inFlightBatch)
        assertEquals(batch.batchId, queueStore.inFlightBatch!!.batchId)
    }

    // =========================================================================
    // Item 4: Unpaired edits -> pairing / re-pairing -> reseed & upload
    // =========================================================================

    @Test
    fun unpairedEditsBeforeFirstPairAndAfterUnpairRepairReseedAndUploadWithoutLoss() = runBlocking {
        val vault = FullProtocolTestVault()
        val (storeA, logFileA) = createSeededStore("unpaired-a")
        val queueFileA = File(folder.root, "unpaired-a.sync-queue.json")

        // 1. Make edits while NEVER paired (no coordinator attached yet)
        assertTrue(storeA.selectDayPlan(DayPlanKind.cardio))
        assertTrue(storeA.setGoal(TrainingGoal.strength))
        val routine1 = storeA.saveCustomRoutine("Push Unpaired", Split.push, 30, listOf(Exercise.benchPress))!!
        assertTrue(storeA.recordTriageDecision("ios-u1", "and-u1", "pair"))

        // Pair for the first time -> seeds & uploads everything made while unpaired
        val coordA1 = TrainingSyncCoordinator(
            store = storeA,
            transport = vault.transportFor("dev-a"),
            queueFile = queueFileA,
            now = { baseInstant },
            vaultIdentity = "https://vault-a.invalid|dev-a",
        )
        coordA1.sync()
        assertTrue(coordA1.hasCompletedInitialSync)
        assertTrue(routine1.id.toString().lowercase() in vault.liveRoutineIds())
        assertEquals("pair", vault.triageDecision("ios-u1::and-u1"))

        // 2. Unpair (detach coordinator) and simulate edits + a deletion while unpaired!
        coordA1.detachFromStore()
        val unpairedStore = WorkoutStore(file = LocalLog(logFileA), now = { baseInstant })
        val routine2 = unpairedStore.saveCustomRoutine("Pull While Unpaired", Split.pull, 30, listOf(Exercise.barbellRow))!!
        assertTrue(unpairedStore.deleteRoutine(routine1.id))
        assertTrue(unpairedStore.selectDayPlan(DayPlanKind.rest))
        assertTrue(unpairedStore.recordTriageDecision("ios-u2", "and-u2", "keep_separate"))

        // 3. Re-pair to same Vault -> detects unpaired edits via log fingerprint & reseeds BEFORE pull!
        val coordA2 = TrainingSyncCoordinator(
            store = unpairedStore,
            transport = vault.transportFor("dev-a"),
            queueFile = queueFileA,
            now = { baseInstant },
            vaultIdentity = "https://vault-a.invalid|dev-a",
        )
        coordA2.sync()

        // Verify Device B receives ALL unpaired additions AND the unpaired routine deletion!
        val (storeB, _) = createSeededStore("unpaired-b")
        val coordB = TrainingSyncCoordinator(
            store = storeB,
            transport = vault.transportFor("dev-b"),
            queueFile = File(folder.root, "unpaired-b.sync-queue.json"),
            now = { baseInstant },
            vaultIdentity = "https://vault-a.invalid|dev-b",
        )
        coordB.sync()
        assertFalse("Routine deleted while unpaired MUST be deleted on Vault & Device B", storeB.savedRoutines.any { it.id == routine1.id })
        assertTrue("Routine added while unpaired MUST upload to Vault & Device B", storeB.savedRoutines.any { it.id == routine2.id })
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.rest), storeB.log.dayPlanOverride)
        assertEquals("keep_separate", storeB.triageDecisions["ios-u2::and-u2"]?.decision)

        // 4. Re-pair to a brand-new Vault B (different vaultIdentity) -> resets cursor & uploads all local state cleanly!
        coordA2.detachFromStore()
        val vaultB = FullProtocolTestVault()
        val coordNewVault = TrainingSyncCoordinator(
            store = unpairedStore,
            transport = vaultB.transportFor("dev-a-new"),
            queueFile = queueFileA,
            now = { baseInstant },
            vaultIdentity = "https://vault-b.invalid|dev-a-new",
        )
        coordNewVault.sync()
        assertTrue(routine2.id.toString().lowercase() in vaultB.liveRoutineIds())
        assertEquals("keep_separate", vaultB.triageDecision("ios-u2::and-u2"))
    }
}
