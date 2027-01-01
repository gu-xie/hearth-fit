package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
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

/**
 * Full in-memory simulation of Vault training sync (`POST /api/v1/sync/training/push` and
 * `GET /api/v1/sync/training/pull`) supporting idempotent `batch_id` replay, workouts, sets,
 * gyms, day-plan overrides, tombstones, and conflict creation.
 */
private class InMemoryFullTrainingVault {
    private var revision: Long = 0L
    private val seenBatches = LinkedHashMap<String, String>()
    private val gyms = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val workouts = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val sets = LinkedHashMap<String, Pair<JsonObject, Long>>()
    private val preferences = LinkedHashMap<String, Triple<String, JsonElement, Long>>() // "scope:key" -> (scope, value, rev)
    private val overrides = LinkedHashMap<String, Pair<DayPlanKind, Long>>()
    private val tombstones = LinkedHashMap<String, Triple<String, String, Long>>() // key -> (type, id, rev)
    private val conflicts = LinkedHashMap<String, TrainingSyncConflictRecord>()

    val callLog = ArrayList<String>()
    val pushRequests = ArrayList<FullTrainingSyncPushRequest>()
    var failNextPush: Boolean = false
    var failPushAfterApply: Boolean = false

    fun seedRemoteOverride(date: String, kind: DayPlanKind) {
        revision += 1L
        overrides[date] = kind to revision
        tombstones.remove("day_plan_override:$date")
    }

    fun resolveConflict(conflictId: String, choice: String) {
        val existing = conflicts[conflictId] ?: error("Unknown conflict $conflictId")
        revision += 1L
        if (existing.entityType == "day_plan_override") {
            val chosen = if (choice == "apply_incoming") existing.incomingValue else existing.acceptedValue
            val rawKind = chosen.jsonPrimitive.content
            overrides[existing.entityId] = DayPlanKind.valueOf(rawKind) to revision
        }
        conflicts[conflictId] = existing.copy(
            status = "resolved_$choice",
            resolvedRevision = revision,
        )
    }

    fun liveSetCount(): Int = sets.size
    fun liveWorkoutCount(): Int = workouts.size
    fun liveGymCount(): Int = gyms.size
    fun liveGymIds(): Set<String> = gyms.keys.toSet()
    fun preferenceValue(scope: String, prefKey: String): JsonElement? = preferences["$scope:$prefKey"]?.second
    fun openConflictCount(): Int = conflicts.values.count { it.status == "open" }
    fun workoutStatus(workoutId: String): String? =
        workouts[workoutId.lowercase()]?.first?.get("status")?.jsonPrimitive?.content
    fun overrideKind(date: String): DayPlanKind? = overrides[date]?.first

    fun transportFor(deviceId: String): TrainingSyncTransport = object : TrainingSyncTransport {
        override suspend fun pushTraining(payloadJson: String): String {
            callLog.add("push:$deviceId")
            if (failNextPush) {
                failNextPush = false
                throw IOException("Simulated offline network failure before reaching Vault")
            }
            val req = TrainingSyncWireJson.decodeFromString(FullTrainingSyncPushRequest.serializer(), payloadJson)
            pushRequests.add(req)

            seenBatches[req.batchId]?.let { cached ->
                val decoded = TrainingSyncWireJson.decodeFromString(FullTrainingSyncPushResponse.serializer(), cached)
                return TrainingSyncWireJson.encodeToString(
                    FullTrainingSyncPushResponse.serializer(),
                    decoded.copy(idempotentReplay = true),
                )
            }

            val outcomes = ArrayList<TrainingSyncMutationOutcome>()
            val createdConflicts = ArrayList<TrainingSyncConflictRecord>()

            for (m in req.mutations) {
                val op = m.op
                when (val kind = op["kind"]?.jsonPrimitive?.content) {
                    "upsert_gym" -> {
                        val id = op["id"]!!.jsonPrimitive.content
                        revision += 1L
                        gyms[id] = op to revision
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "gym", id, "applied", revision))
                    }

                    "upsert_workout" -> {
                        val id = op["id"]!!.jsonPrimitive.content
                        val existing = workouts[id]
                        if (existing != null && m.baseRevision < existing.second) {
                            val existingStatus = existing.first["status"]?.jsonPrimitive?.content
                            val incomingStatus = op["status"]?.jsonPrimitive?.content
                            if (existingStatus != incomingStatus) {
                                val cid = "conf_wk_${id}_${conflicts.size + 1}"
                                val conflict = TrainingSyncConflictRecord(
                                    conflictId = cid,
                                    entityType = "workout",
                                    entityId = id,
                                    fieldName = "status",
                                    conflictKind = "concurrent_field_edit",
                                    baseRevision = m.baseRevision,
                                    acceptedRevision = existing.second,
                                    acceptedValue = JsonPrimitive(existingStatus.orEmpty()),
                                    acceptedByDeviceId = deviceId,
                                    incomingValue = JsonPrimitive(incomingStatus.orEmpty()),
                                    incomingByDeviceId = deviceId,
                                    incomingMutationId = m.mutationId,
                                    status = "open",
                                )
                                conflicts[cid] = conflict
                                createdConflicts.add(conflict)
                                outcomes.add(
                                    TrainingSyncMutationOutcome(
                                        m.mutationId,
                                        "workout",
                                        id,
                                        "conflicted",
                                        existing.second,
                                    ),
                                )
                                continue
                            }
                        }
                        revision += 1L
                        workouts[id] = op to revision
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "workout", id, "applied", revision))
                    }

                    "upsert_set" -> {
                        val id = op["id"]!!.jsonPrimitive.content
                        val workoutId = op["workout_id"]!!.jsonPrimitive.content
                        require(workoutId in workouts) {
                            "parent training_workout '$workoutId' must precede set '$id'"
                        }
                        revision += 1L
                        sets[id] = op to revision
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "set", id, "applied", revision))
                    }

                    "upsert_day_plan_override" -> {
                        val date = op["date"]!!.jsonPrimitive.content
                        val planKind = DayPlanKind.valueOf(op["day_plan_kind"]!!.jsonPrimitive.content)
                        val existing = overrides[date]
                        val tomb = tombstones["day_plan_override:$date"]
                        if (tomb != null && m.baseRevision < tomb.third) {
                            outcomes.add(
                                TrainingSyncMutationOutcome(
                                    m.mutationId,
                                    "day_plan_override",
                                    date,
                                    "conflicted",
                                    tomb.third,
                                ),
                            )
                        } else if (existing != null && m.baseRevision < existing.second && existing.first != planKind) {
                            val cid = "conf_${date}_${conflicts.size + 1}"
                            val conflict = TrainingSyncConflictRecord(
                                conflictId = cid,
                                entityType = "day_plan_override",
                                entityId = date,
                                fieldName = "kind",
                                conflictKind = "concurrent_field_edit",
                                baseRevision = m.baseRevision,
                                acceptedRevision = existing.second,
                                acceptedValue = JsonPrimitive(existing.first.name),
                                acceptedByDeviceId = "other-device",
                                incomingValue = JsonPrimitive(planKind.name),
                                incomingByDeviceId = deviceId,
                                incomingMutationId = m.mutationId,
                                status = "open",
                            )
                            conflicts[cid] = conflict
                            createdConflicts.add(conflict)
                            outcomes.add(
                                TrainingSyncMutationOutcome(
                                    m.mutationId,
                                    "day_plan_override",
                                    date,
                                    "conflicted",
                                    existing.second,
                                ),
                            )
                        } else {
                            revision += 1L
                            tombstones.remove("day_plan_override:$date")
                            overrides[date] = planKind to revision
                            outcomes.add(
                                TrainingSyncMutationOutcome(
                                    m.mutationId,
                                    "day_plan_override",
                                    date,
                                    "applied",
                                    revision,
                                ),
                            )
                        }
                    }

                    "delete_day_plan_override" -> {
                        val date = op["date"]!!.jsonPrimitive.content
                        overrides.remove(date)
                        revision += 1L
                        tombstones["day_plan_override:$date"] = Triple("day_plan_override", date, revision)
                        outcomes.add(
                            TrainingSyncMutationOutcome(
                                m.mutationId,
                                "day_plan_override",
                                date,
                                "deleted",
                                revision,
                            ),
                        )
                    }

                    "upsert_preference" -> {
                        val scope = op["scope"]!!.jsonPrimitive.content
                        val prefKey = op["pref_key"]!!.jsonPrimitive.content
                        val value = op["value"]!!
                        val key = "$scope:$prefKey"
                        revision += 1L
                        preferences[key] = Triple(scope, value, revision)
                        outcomes.add(TrainingSyncMutationOutcome(m.mutationId, "preference", key, "applied", revision))
                    }

                    else -> {
                        val eid = op["id"]?.jsonPrimitive?.content
                            ?: op["pref_key"]?.jsonPrimitive?.content
                            ?: "misc"
                        revision += 1L
                        outcomes.add(
                            TrainingSyncMutationOutcome(
                                m.mutationId,
                                kind.orEmpty(),
                                eid,
                                "applied",
                                revision,
                            ),
                        )
                    }
                }
            }

            val resp = FullTrainingSyncPushResponse(
                batchId = req.batchId,
                vaultRevision = revision,
                idempotentReplay = false,
                outcomes = outcomes,
                conflicts = createdConflicts,
            )
            val encoded = TrainingSyncWireJson.encodeToString(FullTrainingSyncPushResponse.serializer(), resp)
            seenBatches[req.batchId] = encoded

            if (failPushAfterApply) {
                failPushAfterApply = false
                throw IOException("Simulated crash/timeout AFTER Vault committed batch ${req.batchId}")
            }
            return encoded
        }

        override suspend fun pullTraining(sinceRevision: Long): String {
            callLog.add("pull:$deviceId:$sinceRevision")
            val body = buildJsonObject {
                put("current_revision", JsonPrimitive(revision))
                put("since_revision", JsonPrimitive(sinceRevision))
                put(
                    "gyms",
                    buildJsonArray {
                        gyms.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(
                                buildJsonObject {
                                    for ((k, v) in op) if (k != "kind") put(k, v)
                                    put("revision", JsonPrimitive(rev))
                                },
                            )
                        }
                    },
                )
                put("routines", JsonArray(emptyList()))
                put(
                    "workouts",
                    buildJsonArray {
                        workouts.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(
                                buildJsonObject {
                                    for ((k, v) in op) if (k != "kind") put(k, v)
                                    put("revision", JsonPrimitive(rev))
                                },
                            )
                        }
                    },
                )
                put(
                    "sets",
                    buildJsonArray {
                        sets.values.filter { it.second > sinceRevision }.forEach { (op, rev) ->
                            add(
                                buildJsonObject {
                                    for ((k, v) in op) if (k != "kind") put(k, v)
                                    put("revision", JsonPrimitive(rev))
                                },
                            )
                        }
                    },
                )
                put(
                    "preferences",
                    buildJsonArray {
                        preferences.entries
                            .filter { it.value.third > sinceRevision }
                            .forEach { (key, triple) ->
                                val prefKey = key.substringAfter(':')
                                add(
                                    buildJsonObject {
                                        put("scope", JsonPrimitive(triple.first))
                                        put("pref_key", JsonPrimitive(prefKey))
                                        put("value", triple.second)
                                        put("revision", JsonPrimitive(triple.third))
                                    },
                                )
                            }
                    },
                )
                put("reviews", JsonArray(emptyList()))
                put("triage_decisions", JsonArray(emptyList()))
                put(
                    "day_plan_overrides",
                    buildJsonArray {
                        overrides.entries
                            .filter { it.value.second > sinceRevision }
                            .forEach { (date, pair) ->
                                add(
                                    buildJsonObject {
                                        put("date", JsonPrimitive(date))
                                        put("kind", JsonPrimitive(pair.first.name))
                                        put("revision", JsonPrimitive(pair.second))
                                    },
                                )
                            }
                    },
                )
                put(
                    "tombstones",
                    buildJsonArray {
                        tombstones.values
                            .filter { it.third > sinceRevision }
                            .forEach { (type, id, rev) ->
                                add(
                                    buildJsonObject {
                                        put("entity_type", JsonPrimitive(type))
                                        put("entity_id", JsonPrimitive(id))
                                        put("deleted_revision", JsonPrimitive(rev))
                                    },
                                )
                            }
                    },
                )
                put(
                    "open_conflicts",
                    buildJsonArray {
                        conflicts.values.filter { it.status == "open" }.forEach { c ->
                            add(TrainingSyncWireJson.encodeToJsonElement(TrainingSyncConflictRecord.serializer(), c))
                        }
                    },
                )
                put(
                    "resolved_conflicts",
                    buildJsonArray {
                        conflicts.values.filter { it.status != "open" }.forEach { c ->
                            add(TrainingSyncWireJson.encodeToJsonElement(TrainingSyncConflictRecord.serializer(), c))
                        }
                    },
                )
            }
            return body.toString()
        }
    }
}

class TrainingSyncQueueAndCoordinatorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val baseInstant: Instant = Instant.parse("2026-06-15T12:00:00Z")

    @Test
    fun offlineEditsPreserveIndividualFieldTimesAcrossCoalescingAndRestart() {
        val queueFile = File(folder.root, "offline.json")
        val log = TrainingLog()
        val first = log.copy(gyms = log.gyms.mapIndexed { index, gym ->
            if (index == 0) gym.copy(name = "Garage") else gym
        })
        val second = first.copy(gyms = first.gyms.mapIndexed { index, gym ->
            if (index == 0) gym.copy(unit = if (gym.unit == WeightUnit.lb) WeightUnit.kg else WeightUnit.lb) else gym
        })
        TrainingSyncQueueStore(queueFile, now = { baseInstant }).recordOfflineEdits(log, first)
        val later = baseInstant.plusSeconds(90)
        TrainingSyncQueueStore(queueFile, now = { later }).recordOfflineEdits(first, second)
        val gym = TrainingSyncQueueStore(queueFile).state.pendingMutations.single { it.opKind == "upsert_gym" }
        assertEquals(setOf("name", "unit"), gym.changedFields?.toSet())
        assertEquals(mapOf("name" to baseInstant.toString(), "unit" to later.toString()), gym.fieldEdits)
    }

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

    private fun logTwoSetsAndFinish(store: WorkoutStore, startedAt: Instant) {
        val gym = store.log.gym!!
        val plan = WorkoutPlan(
            gym = gym,
            split = Split.push,
            minutes = 30,
            lifts = listOf(
                PlannedLift(
                    exercise = Exercise.benchPress,
                    sets = listOf(
                        SetTarget(load = 135.0, reps = 8),
                        SetTarget(load = 135.0, reps = 8),
                    ),
                ),
            ),
            isReplay = true,
        )
        assertTrue(store.save { it.beginning(plan, startedAt) })
        val pos1 = store.log.active!!.next!!
        assertTrue(store.save { it.recording(pos1, 135.0, 8, 2, startedAt.plusSeconds(60)) })
        val pos2 = store.log.active!!.next!!
        assertTrue(store.save { it.recording(pos2, 135.0, 8, 1, startedAt.plusSeconds(180)) })
        store.end(showSummary = false)
    }

    @Test
    fun diskQueuePersistsAcrossSimulatedKillMidChangeAndReplaysIdempotentlyWithZeroDuplicates() = runBlocking {
        val vault = InMemoryFullTrainingVault()
        val (storeA, logFileA) = createSeededStore("device-a")
        val queueFileA = File(folder.root, "device-a.sync-queue.json")

        val coordA1 = TrainingSyncCoordinator(
            store = storeA,
            transport = vault.transportFor("android-a"),
            queueFile = queueFileA,
            now = { baseInstant },
        )

        // Log 2 sets offline + set day-plan override while Vault is unreachable
        assertTrue(storeA.selectDayPlan(DayPlanKind.cardio))
        logTwoSetsAndFinish(storeA, baseInstant.plusSeconds(10))

        // Verify mutations were persisted atomically to disk with workout BEFORE sets
        assertTrue("Queue file must exist on disk immediately", queueFileA.exists())
        val persistedBeforeKill = TrainingSyncQueueStore(queueFileA).state
        assertTrue(persistedBeforeKill.pendingMutations.isNotEmpty())
        val workoutIdx = persistedBeforeKill.pendingMutations.indexOfFirst { it.opKind == "upsert_workout" }
        val firstSetIdx = persistedBeforeKill.pendingMutations.indexOfFirst { it.opKind == "upsert_set" }
        assertTrue("upsert_workout must precede upsert_set", workoutIdx in 0 until firstSetIdx)
        val savedMutationIds = persistedBeforeKill.pendingMutations.map { it.mutationId }

        // Simulate crash AFTER Vault commits the batch but BEFORE client receives HTTP 200
        vault.failPushAfterApply = true
        val pushErr = runCatching { coordA1.sync() }.exceptionOrNull()
        assertTrue("Expected simulated mid-flight crash IOException", pushErr is IOException)
        assertNotNull("in_flight_batch must stay persisted on disk after mid-flight failure", coordA1.inFlightBatch)
        val crashedBatchId = coordA1.inFlightBatch!!.batchId

        // Simulate process force-kill and cold relaunch from disk files ONLY
        coordA1.detachFromStore()
        val relaunchedStoreA = WorkoutStore(file = LocalLog(logFileA), now = { baseInstant })
        val relaunchedCoordA = TrainingSyncCoordinator(
            store = relaunchedStoreA,
            transport = vault.transportFor("android-a"),
            queueFile = queueFileA,
            now = { baseInstant },
        )
        assertNotNull("Relaunched coordinator must reload in_flight_batch from disk", relaunchedCoordA.inFlightBatch)
        assertEquals(crashedBatchId, relaunchedCoordA.inFlightBatch!!.batchId)
        assertEquals(
            savedMutationIds,
            relaunchedCoordA.inFlightBatch!!.mutations.filter { it.mutationId in savedMutationIds }.map { it.mutationId },
        )

        // Retry sync after relaunch: exact same batch_id replays idempotently -> ZERO duplicates!
        val responses = relaunchedCoordA.pushPendingChanges()
        assertEquals(1, responses.size)
        assertTrue("Retry must receive idempotent_replay=true from Vault", responses.single().idempotentReplay)
        assertNull(relaunchedCoordA.inFlightBatch)
        assertTrue(relaunchedCoordA.pendingMutations.isEmpty())
        assertEquals(1, vault.liveWorkoutCount())
        assertEquals(2, vault.liveSetCount())

        // Second device pulls and observes exact 1 workout + 2 sets + Cardio override, zero duplicates
        val (storeB, _) = createSeededStore("device-b")
        val coordB = TrainingSyncCoordinator(
            store = storeB,
            transport = vault.transportFor("android-b"),
            queueFile = File(folder.root, "device-b.sync-queue.json"),
            now = { baseInstant },
        )
        coordB.sync()
        assertEquals(1, storeB.log.history.size)
        assertEquals(2, storeB.log.history.single().completed.size)
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), storeB.log.dayPlanOverride)
    }

    @Test
    fun firstStartUploadsLocalOverrideBeforeFirstFullPullAndAbortsPullWhenOffline() = runBlocking {
        val vault = InMemoryFullTrainingVault()
        // Vault already has a different override (`rest`) at rev 1
        vault.seedRemoteOverride("2026-06-15", DayPlanKind.rest)

        // Local device already saved `cardio` BEFORE coordinator is ever constructed (first start!)
        val (store, logFile) = createSeededStore("first-start-local")
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), LocalLog(logFile).load().dayPlanOverride)

        val queueFile = File(folder.root, "first-start.sync-queue.json")
        val coordinator = TrainingSyncCoordinator(
            store = store,
            transport = vault.transportFor("android-first"),
            queueFile = queueFile,
            now = { baseInstant },
        )
        assertFalse(coordinator.hasCompletedInitialSync)

        // 1. Offline first start: push fails -> pull MUST NOT run -> local `cardio` untouched!
        vault.failNextPush = true
        val offlineErr = runCatching { coordinator.sync() }.exceptionOrNull()
        assertTrue(offlineErr is IOException)
        assertFalse(coordinator.hasCompletedInitialSync)
        assertEquals(listOf("push:android-first"), vault.callLog)
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), store.log.dayPlanOverride)

        // 2. Online first start: push runs BEFORE pull -> Vault creates explicit conflict instead of clobbering
        coordinator.sync()
        assertTrue(coordinator.hasCompletedInitialSync)
        assertEquals(
            listOf("push:android-first", "push:android-first", "pull:android-first:0"),
            vault.callLog,
        )
        assertEquals(1, vault.openConflictCount())
        assertEquals(1, coordinator.openConflicts.value.size)
        assertEquals("day_plan_override", coordinator.openConflicts.value.single().entityType)
    }

    @Test
    fun twoDevicesLogDistinctOfflineSetsUnionCleanlyAndDeletedOverrideStaysDeleted() = runBlocking {
        val vault = InMemoryFullTrainingVault()
        val (storeA, _) = createSeededStore("union-a")
        val (storeB, _) = createSeededStore("union-b")
        val coordA = TrainingSyncCoordinator(
            store = storeA,
            transport = vault.transportFor("phone-a"),
            queueFile = File(folder.root, "union-a.sync-queue.json"),
            now = { baseInstant },
        )
        val coordB = TrainingSyncCoordinator(
            store = storeB,
            transport = vault.transportFor("phone-b"),
            queueFile = File(folder.root, "union-b.sync-queue.json"),
            now = { baseInstant },
        )

        // Both devices log separate workouts offline (2 sets each)
        logTwoSetsAndFinish(storeA, baseInstant)
        logTwoSetsAndFinish(storeB, baseInstant.plusSeconds(600))

        // Sync both -> union yields 2 workouts and 4 distinct sets on BOTH devices, zero duplicates
        coordA.sync()
        coordB.sync()
        coordA.sync()

        assertEquals(2, vault.liveWorkoutCount())
        assertEquals(4, vault.liveSetCount())
        assertEquals(2, storeA.log.history.size)
        assertEquals(2, storeB.log.history.size)
        assertEquals(4, storeA.log.history.sumOf { it.completed.size })
        assertEquals(4, storeB.log.history.sumOf { it.completed.size })

        // Device A sets Cardio -> sync -> Device A clears -> sync -> Device B pulls -> stays deleted across pulls
        assertTrue(storeA.selectDayPlan(DayPlanKind.cardio))
        coordA.sync()
        coordB.sync()
        assertEquals(DayPlanKind.cardio, storeB.activeDayPlanOverride)

        assertTrue(storeA.clearDayPlanOverride())
        coordA.sync()
        coordB.sync()
        assertNull(storeA.log.dayPlanOverride)
        assertNull(storeB.log.dayPlanOverride)

        // Additional pulls never resurrect the deleted override
        coordA.sync()
        coordB.sync()
        assertNull(storeA.log.dayPlanOverride)
        assertNull(storeB.log.dayPlanOverride)
    }

    @Test
    fun dayPlanOverrideSyncCoordinatorPersistsQueueToDiskAndSeedsBeforeFirstPull() = runBlocking {
        val vault = InMemoryFullTrainingVault()
        val (store, logFile) = createSeededStore("legacy-day-plan")
        val queueFile = File(folder.root, "legacy-day-plan.queue.json")

        // Pre-existing local override before coordinator exists
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))

        val coord1 = DayPlanOverrideSyncCoordinator(
            store = store,
            transport = vault.transportFor("dp-device"),
            now = { baseInstant },
            queueFile = queueFile,
        )
        // Simulate offline first sync -> seeds to disk, fails push, does NOT pull
        vault.failNextPush = true
        assertTrue(runCatching { coord1.sync() }.isFailure)
        assertFalse(coord1.hasCompletedInitialSync)
        assertTrue(queueFile.exists())

        // Relaunch coordinator from disk -> pushes seeded override then pulls cleanly
        val relaunchedStore = WorkoutStore(file = LocalLog(logFile), now = { baseInstant })
        val coord2 = DayPlanOverrideSyncCoordinator(
            store = relaunchedStore,
            transport = vault.transportFor("dp-device"),
            now = { baseInstant },
            queueFile = queueFile,
        )
        assertEquals(1, coord2.pendingChanges.size)
        coord2.sync()
        assertTrue(coord2.hasCompletedInitialSync)
        assertTrue(coord2.pendingChanges.isEmpty())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), relaunchedStore.log.dayPlanOverride)
    }

    @Test
    fun offlineStartFailedPushThenFinishWorkoutAdvancesPendingBaseRevisionWithZeroSelfConflicts() = runBlocking {
        val vault = InMemoryFullTrainingVault()
        val (store, logFile) = createSeededStore("offline-start-finish")
        val queueFile = File(folder.root, "offline-start-finish.sync-queue.json")

        val coord1 = TrainingSyncCoordinator(
            store = store,
            transport = vault.transportFor("android-emu-1"),
            queueFile = queueFile,
            now = { baseInstant },
        )
        // Initial online sync completes cleanly
        coord1.sync()
        assertTrue(coord1.hasCompletedInitialSync)
        assertEquals(0, vault.openConflictCount())

        // 1. Take Vault offline, tap "Start workout" -> debounced push promotes `status=active`
        //    into `in_flight_batch` and fails offline.
        val gym = store.log.gym!!
        val plan = WorkoutPlan(
            gym = gym,
            split = Split.push,
            minutes = 30,
            lifts = listOf(
                PlannedLift(
                    exercise = Exercise.benchPress,
                    sets = listOf(
                        SetTarget(load = 135.0, reps = 8),
                        SetTarget(load = 135.0, reps = 8),
                    ),
                ),
            ),
            isReplay = true,
        )
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        assertTrue(store.save { it.beginning(plan, baseInstant.plusSeconds(60)) })
        val workoutId = store.log.active!!.id.toString().lowercase()

        vault.failNextPush = true
        assertTrue(runCatching { coord1.sync() }.isFailure)
        assertNotNull("in_flight_batch must retain active workout + cardio override", coord1.inFlightBatch)

        // 2. Still offline: log 2 sets, end workout (`status=completed`), and change override to `rest`
        //    -> queued into `pending_mutations` with the pre-push baseRevision.
        val pos1 = store.log.active!!.next!!
        assertTrue(store.save { it.recording(pos1, 135.0, 8, 2, baseInstant.plusSeconds(120)) })
        val pos2 = store.log.active!!.next!!
        assertTrue(store.save { it.recording(pos2, 135.0, 8, 1, baseInstant.plusSeconds(180)) })
        store.end(showSummary = false)
        assertTrue(store.selectDayPlan(DayPlanKind.rest))

        assertTrue(coord1.pendingMutations.any { it.entityKey == "workout:$workoutId" })
        assertTrue(coord1.pendingMutations.any { it.entityKey == "day_plan_override:2026-06-15" })

        // 3. Force-kill and relaunch after Vault comes back online
        coord1.detachFromStore()
        val relaunchedStore = WorkoutStore(file = LocalLog(logFile), now = { baseInstant })
        val coord2 = TrainingSyncCoordinator(
            store = relaunchedStore,
            transport = vault.transportFor("android-emu-1"),
            queueFile = queueFile,
            now = { baseInstant },
        )
        coord2.sync()

        // 4. Verify ZERO self-conflicts, workout reached `completed` with both sets, override reached `rest`
        assertEquals(0, vault.openConflictCount())
        assertTrue(coord2.openConflicts.value.isEmpty())
        assertNull(coord2.inFlightBatch)
        assertTrue(coord2.pendingMutations.isEmpty())
        assertEquals("completed", vault.workoutStatus(workoutId))
        assertEquals(2, vault.liveSetCount())
        assertEquals(DayPlanKind.rest, vault.overrideKind("2026-06-15"))
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.rest), relaunchedStore.log.dayPlanOverride)
    }

    @Test
    fun conflictedInFlightOutcomeDoesNotAdvancePendingMutationBaseRevision() = runBlocking {
        val vault = InMemoryFullTrainingVault()
        val (store, _) = createSeededStore("conflict-guard")
        val queueFile = File(folder.root, "conflict-guard.sync-queue.json")
        val coord = TrainingSyncCoordinator(
            store = store,
            transport = vault.transportFor("android-emu-1"),
            queueFile = queueFile,
            now = { baseInstant },
        )
        coord.sync()
        val baseRev = coord.lastSyncedRevision

        // Another device writes `rest` to Vault at a newer revision
        vault.seedRemoteOverride("2026-06-15", DayPlanKind.rest)

        // Local device offline edits to `cardio`, fails push (promoted to in_flight_batch),
        // then edits again locally (queued in pending_mutations with original baseRev).
        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        vault.failNextPush = true
        assertTrue(runCatching { coord.pushPendingChanges() }.isFailure)
        assertNotNull(coord.inFlightBatch)

        // Queue a second mutation for the same entity while in_flight_batch holds the first
        coord.queueStore.enqueue(
            listOf(
                QueuedTrainingMutation(
                    mutationId = "pending-second-edit",
                    entityKey = "day_plan_override:2026-06-15",
                    baseRevision = baseRev,
                    hasUserEdit = true,
                    op = TrainingLogSyncMapper.encodeUpsertDayPlanOverride(
                        DayPlanOverride("2026-06-15", DayPlanKind.cardio),
                    ),
                ),
            ),
        )

        // When in_flight_batch completes with `status = "conflicted"`, pending mutation MUST keep baseRev
        // so the genuine conflict is never masked.
        val responses = coord.pushPendingChanges()
        assertEquals(2, responses.size)
        assertEquals("conflicted", responses[0].outcomes.single().status)
        assertEquals(
            baseRev,
            vault.pushRequests.last().mutations.single().baseRevision,
        )
        assertTrue(vault.openConflictCount() >= 1)
    }

    @Test
    fun freshPhoneDefaultsNeverOverwriteExistingVaultAndAdoptVaultState() = runBlocking {
        val vault = InMemoryFullTrainingVault()

        // 1. Existing phone populates the vault with Garage Gym, 45 min, Push split, Strength goal, and 1 workout.
        val existingFile = File(folder.root, "existing-vault.json")
        val existingStore = WorkoutStore(file = LocalLog(existingFile), now = { baseInstant })
        val garageGym = Gym(
            name = "Garage Gym",
            equipment = setOf(Equipment.barbell, Equipment.bench, Equipment.rack, Equipment.dumbbells),
            unit = WeightUnit.kg,
        )
        assertTrue(
            existingStore.save { log ->
                log.savingGym(garageGym).copy(
                    minutes = 45,
                    defaultSplit = Split.push,
                    goal = TrainingGoal.strength,
                )
            },
        )
        val benchLift = PlannedLift.build(Exercise.benchPress, garageGym, 80.0, false)
        val existingPlan = WorkoutPlan(gym = garageGym, split = Split.push, minutes = 45, lifts = listOf(benchLift))
        assertTrue(
            existingStore.save { log ->
                val started = log.beginning(existingPlan, baseInstant.minusSeconds(3600))
                val pos = started.active!!.next!!
                started.recording(pos, 80.0, 5, 2, baseInstant.minusSeconds(3500)).ending(baseInstant.minusSeconds(3000))
            },
        )
        val existingCoord = TrainingSyncCoordinator(
            store = existingStore,
            transport = vault.transportFor("existing-android"),
            queueFile = File(folder.root, "existing-vault.sync-queue.json"),
            now = { baseInstant },
        )
        existingCoord.sync()

        // 2. Fresh phone starts with untouched fresh-install defaults (Full gym, 30 min, balanced goal),
        //    then enrolls with the existing populated vault.
        val freshFile = File(folder.root, "fresh-phone.json")
        val freshStore = WorkoutStore(file = LocalLog(freshFile), now = { baseInstant })
        assertTrue(freshStore.applyFreshInstallDefaults())
        assertTrue(freshStore.log.hasUntouchedDefaults)
        assertEquals("Full gym", freshStore.log.gym?.name)
        val freshCoord = TrainingSyncCoordinator(
            store = freshStore,
            transport = vault.transportFor("fresh-android"),
            queueFile = File(folder.root, "fresh-phone.sync-queue.json"),
            now = { baseInstant },
        )
        freshCoord.sync()

        // 3. Vault's existing state MUST win (zero overwrites, zero phantom Full gym, zero conflicts).
        assertEquals(1, vault.liveGymCount())
        assertEquals(setOf(garageGym.id.toString().lowercase()), vault.liveGymIds())
        assertEquals(JsonPrimitive(45), vault.preferenceValue("setting", "minutes"))
        assertEquals(JsonPrimitive(Split.push.rawValue), vault.preferenceValue("setting", "defaultSplit"))
        assertEquals(JsonPrimitive(garageGym.id.toString().lowercase()), vault.preferenceValue("setting", "selectedGymID"))
        assertEquals(0, vault.openConflictCount())

        // 4. Fresh phone MUST adopt the vault's existing gym, settings, and workout history.
        assertFalse(freshStore.log.hasUntouchedDefaults)
        assertEquals(garageGym.id, freshStore.log.gym?.id)
        assertEquals(45, freshStore.log.minutes)
        assertEquals(Split.push, freshStore.log.defaultSplit)
        assertEquals(TrainingGoal.strength, freshStore.log.goal)
        assertEquals(1, freshStore.log.history.size)
    }

    @Test
    fun customizedWelcomeStillSyncs() {
        val log = TrainingLog()
        val customized = TrainingSetup(log).copy(minutes = 45).apply(log)
        assertFalse(customized.hasUntouchedDefaults)
        val seed = TrainingLogSyncMapper.seedInitialLocalMutations(customized, emptySet(), emptyMap())
        assertTrue(seed.any {
            it.op["pref_key"] == JsonPrimitive("minutes") && it.op["value"] == JsonPrimitive(45)
        })

        val restored = log.copy(gyms = log.gyms.mapIndexed { i, gym ->
            if (i == 0) gym.copy(name = "Garage") else gym
        })
        assertFalse(TrainingSetup(restored).apply(restored).hasUntouchedDefaults)
    }

    @Test
    fun freshPhonePreApprovalActiveWorkoutPreservedWhileVaultSettingsWin() =
        verifyPreApprovalQuickLog(useWelcome = false)

    @Test
    fun defaultWelcomeSetupPreservesPopulatedVaultAndUploadsPreApprovalQuickLog() =
        verifyPreApprovalQuickLog(useWelcome = true)

    private fun verifyPreApprovalQuickLog(useWelcome: Boolean) = runBlocking {
        val vault = InMemoryFullTrainingVault()

        // 1. Existing phone populates vault with the RC fixture’s gym, settings and one historical set.
        val existingFile = File(folder.root, "existing-vault-2.json")
        val existingStore = WorkoutStore(file = LocalLog(existingFile), now = { baseInstant })
        val garageGym = Gym(
            name = "QA Populated Garage Gym",
            equipment = setOf(Equipment.barbell, Equipment.bench, Equipment.rack, Equipment.dumbbells, Equipment.pullUpBar),
            unit = WeightUnit.kg,
        )
        assertTrue(
            existingStore.save { log ->
                log.savingGym(garageGym).copy(
                    minutes = 45,
                    defaultSplit = Split.push,
                    weeklyGoal = mapOf(TrainingGroup.push to 14, TrainingGroup.pull to 14, TrainingGroup.legs to 12),
                    preferences = mapOf(Exercise.benchPress to Preference.preferred),
                )
            },
        )
        val benchLift = PlannedLift.build(Exercise.benchPress, garageGym, 80.0, false)
        val existingPlan = WorkoutPlan(gym = garageGym, split = Split.push, minutes = 45, lifts = listOf(benchLift))
        assertTrue(
            existingStore.save { log ->
                val started = log.beginning(existingPlan, baseInstant.minusSeconds(7200))
                val pos = started.active!!.next!!
                started.recording(pos, 80.0, 5, 2, baseInstant.minusSeconds(7100)).ending(baseInstant.minusSeconds(6600))
            },
        )
        val existingCoord = TrainingSyncCoordinator(
            store = existingStore,
            transport = vault.transportFor("existing-android"),
            queueFile = File(folder.root, "existing-vault-2.sync-queue.json"),
            now = { baseInstant },
        )
        existingCoord.sync()

        suspend fun snapshot() = TrainingSyncWireJson.decodeFromString(
            FullTrainingSyncPullPayload.serializer(), vault.transportFor("snapshot").pullTraining(0),
        )
        val before = snapshot()
        assertEquals(1, before.gyms.size)
        assertEquals(7, before.preferences.size)
        assertEquals(1, vault.liveWorkoutCount())
        assertEquals(1, vault.liveSetCount())

        // 2. Finish the real setup path, quick-log a set, then relaunch before pairing.
        val freshFile = File(folder.root, "fresh-active.json")
        val phone = WorkoutStore(file = LocalLog(freshFile), now = { baseInstant })
        if (useWelcome) {
            assertTrue(phone.finishSetup(TrainingSetup(phone.log)))
        } else {
            assertTrue(phone.applyFreshInstallDefaults())
        }
        assertTrue(phone.quickLogSet(reps = 12))
        val freshStore = WorkoutStore(file = LocalLog(freshFile), now = { baseInstant })
        val activeWorkoutId = freshStore.log.active!!.id
        val setId = requireNotNull(freshStore.log.active!!.completed.single().id)
        assertTrue(freshStore.log.hasUntouchedDefaults)

        // 3. Pair & sync while workout is active.
        val freshCoord = TrainingSyncCoordinator(
            store = freshStore,
            transport = vault.transportFor("fresh-android"),
            queueFile = File(folder.root, "fresh-active.sync-queue.json"),
            now = { baseInstant },
        )
        freshCoord.sync()
        freshCoord.sync() // A repeat sync must not reseed the starter gym.
        val after = snapshot()
        assertEquals(before.gyms, after.gyms)
        assertEquals(before.preferences, after.preferences)
        assertEquals(2, vault.liveWorkoutCount())
        assertEquals(2, vault.liveSetCount())
        val uploaded = after.sets.single { it.id == setId.toString().lowercase() }
        assertEquals(activeWorkoutId.toString().lowercase(), uploaded.workoutId)
        assertEquals(12, uploaded.reps)
        assertEquals(0, vault.openConflictCount())

        // Active workout on fresh phone is NOT interrupted or reset, while vault history & settings are adopted.
        assertEquals(activeWorkoutId, freshStore.log.active?.id)
        assertEquals(1, freshStore.log.active?.completed?.size)
        assertEquals(1, freshStore.log.history.size)
        assertEquals(45, freshStore.log.minutes)
        assertEquals(Split.push, freshStore.log.defaultSplit)
        assertEquals(14, freshStore.log.weeklyGoal[TrainingGroup.push])
    }
}
