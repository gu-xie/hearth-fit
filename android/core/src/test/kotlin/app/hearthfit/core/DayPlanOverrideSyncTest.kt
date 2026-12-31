package app.hearthfit.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/**
 * In-memory simulation of Vault Schema v7 (`training_day_plan_overrides` + `tombstones`)
 * implementing the exact wire contract for `/api/v1/sync/training/push` and `/pull`.
 */
private class InMemoryTrainingSyncVault(
    private val defaultPlatform: String = "android",
    private val defaultDeviceId: String = "android-test",
) : TrainingSyncTransport {
    private data class LiveRow(
        val date: String,
        val kind: DayPlanKind,
        val sourcePlatform: String,
        val sourceDeviceId: String,
        val revision: Long,
        val updatedAt: String,
    )

    private data class Tombstone(
        val date: String,
        val deletedRevision: Long,
        val deletedByDeviceId: String,
        val preDeleteKind: DayPlanKind,
        val deletedAt: String,
    )

    private var currentRevision: Long = 0L
    private val liveRows = LinkedHashMap<String, LiveRow>()
    private val tombstones = LinkedHashMap<String, Tombstone>()
    val recordedPushPayloads = ArrayList<String>()

    override suspend fun pushTraining(payloadJson: String): String {
        recordedPushPayloads.add(payloadJson)
        val req = TrainingSyncWireJson.decodeFromString(TrainingSyncPushRequest.serializer(), payloadJson)
        val outcomes = ArrayList<TrainingSyncMutationOutcome>()

        for (mutation in req.mutations) {
            when (val op = mutation.op) {
                is DayPlanOverrideMutationOp.Upsert -> {
                    require(DayPlanOverride.isValidDateKey(op.date))
                    val tomb = tombstones[op.date]
                    if (tomb != null && mutation.baseRevision < tomb.deletedRevision) {
                        val status = if (tomb.preDeleteKind == op.dayPlanKind || !mutation.hasUserEdit) {
                            "rejected_tombstone_no_op"
                        } else {
                            "conflicted"
                        }
                        outcomes.add(
                            TrainingSyncMutationOutcome(
                                mutationId = mutation.mutationId,
                                entityType = "day_plan_override",
                                entityId = op.date,
                                status = status,
                                entityRevision = tomb.deletedRevision,
                            ),
                        )
                        continue
                    }
                    val existing = liveRows[op.date]
                    if (existing != null && mutation.baseRevision < existing.revision && existing.kind != op.dayPlanKind) {
                        outcomes.add(
                            TrainingSyncMutationOutcome(
                                mutationId = mutation.mutationId,
                                entityType = "day_plan_override",
                                entityId = op.date,
                                status = "conflicted",
                                entityRevision = existing.revision,
                            ),
                        )
                        continue
                    }
                    currentRevision += 1L
                    tombstones.remove(op.date)
                    liveRows[op.date] = LiveRow(
                        date = op.date,
                        kind = op.dayPlanKind,
                        sourcePlatform = defaultPlatform,
                        sourceDeviceId = defaultDeviceId,
                        revision = currentRevision,
                        updatedAt = req.clientSentAt ?: "2026-06-15T14:00:00Z",
                    )
                    outcomes.add(
                        TrainingSyncMutationOutcome(
                            mutationId = mutation.mutationId,
                            entityType = "day_plan_override",
                            entityId = op.date,
                            status = "applied",
                            entityRevision = currentRevision,
                        ),
                    )
                }

                is DayPlanOverrideMutationOp.Delete -> {
                    require(DayPlanOverride.isValidDateKey(op.date))
                    val existing = liveRows.remove(op.date)
                    if (existing == null) {
                        outcomes.add(
                            TrainingSyncMutationOutcome(
                                mutationId = mutation.mutationId,
                                entityType = "day_plan_override",
                                entityId = op.date,
                                status = "already_deleted",
                                entityRevision = tombstones[op.date]?.deletedRevision,
                            ),
                        )
                        continue
                    }
                    currentRevision += 1L
                    tombstones[op.date] = Tombstone(
                        date = op.date,
                        deletedRevision = currentRevision,
                        deletedByDeviceId = defaultDeviceId,
                        preDeleteKind = existing.kind,
                        deletedAt = req.clientSentAt ?: "2026-06-15T14:05:00Z",
                    )
                    outcomes.add(
                        TrainingSyncMutationOutcome(
                            mutationId = mutation.mutationId,
                            entityType = "day_plan_override",
                            entityId = op.date,
                            status = "deleted",
                            entityRevision = currentRevision,
                        ),
                    )
                }
            }
        }

        val response = TrainingSyncPushResponse(
            batchId = req.batchId,
            vaultRevision = currentRevision,
            idempotentReplay = false,
            outcomes = outcomes,
        )
        return TrainingSyncWireJson.encodeToString(TrainingSyncPushResponse.serializer(), response)
    }

    override suspend fun pullTraining(sinceRevision: Long): String {
        require(sinceRevision in 0L..currentRevision)
        val body: JsonObject = buildJsonObject {
            put("current_revision", JsonPrimitive(currentRevision))
            put("since_revision", JsonPrimitive(sinceRevision))
            put("workouts", JsonArray(emptyList()))
            put("sets", JsonArray(emptyList()))
            put("routines", JsonArray(emptyList()))
            put("gyms", JsonArray(emptyList()))
            put("preferences", JsonArray(emptyList()))
            put("reviews", JsonArray(emptyList()))
            put(
                "day_plan_overrides",
                buildJsonArray {
                    liveRows.values
                        .filter { it.revision > sinceRevision }
                        .sortedBy { it.revision }
                        .forEach { row ->
                            add(
                                buildJsonObject {
                                    put("date", JsonPrimitive(row.date))
                                    put("kind", JsonPrimitive(row.kind.name))
                                    put("source_platform", JsonPrimitive(row.sourcePlatform))
                                    put("source_device_id", JsonPrimitive(row.sourceDeviceId))
                                    put("revision", JsonPrimitive(row.revision))
                                    put("updated_at", JsonPrimitive(row.updatedAt))
                                },
                            )
                        }
                },
            )
            put("triage_decisions", JsonArray(emptyList()))
            put(
                "tombstones",
                buildJsonArray {
                    tombstones.values
                        .filter { it.deletedRevision > sinceRevision }
                        .sortedBy { it.deletedRevision }
                        .forEach { tomb ->
                            add(
                                buildJsonObject {
                                    put("entity_type", JsonPrimitive("day_plan_override"))
                                    put("entity_id", JsonPrimitive(tomb.date))
                                    put("deleted_revision", JsonPrimitive(tomb.deletedRevision))
                                    put("deleted_by_device_id", JsonPrimitive(tomb.deletedByDeviceId))
                                    put(
                                        "pre_delete_snapshot",
                                        buildJsonObject {
                                            put("date", JsonPrimitive(tomb.date))
                                            put("kind", JsonPrimitive(tomb.preDeleteKind.name))
                                        },
                                    )
                                    put("deleted_at", JsonPrimitive(tomb.deletedAt))
                                },
                            )
                        }
                },
            )
        }
        return body.toString()
    }
}

class DayPlanOverrideSyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val todayInstant: Instant = Instant.parse("2026-06-15T12:00:00Z")

    private fun seededStore(name: String, clock: () -> Instant = { todayInstant }): Pair<WorkoutStore, File> {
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
    fun twoDeviceRoundTripCardioRestClearAndReset() = runBlocking {
        val vault = InMemoryTrainingSyncVault()
        val (storeA, fileA) = seededStore("device-a")
        val (storeB, fileB) = seededStore("device-b")
        val coordA = DayPlanOverrideSyncCoordinator(store = storeA, transport = vault, now = { todayInstant })
        val coordB = DayPlanOverrideSyncCoordinator(store = storeB, transport = vault, now = { todayInstant })

        // 1. Device A selects Cardio -> pushes to Vault -> Device B pulls Cardio
        assertTrue(storeA.selectDayPlan(DayPlanKind.cardio))
        assertEquals(DayPlanKind.cardio, storeA.activeDayPlanOverride)
        assertEquals(1, coordA.pendingChanges.size)

        assertEquals(1L, coordA.sync())
        assertTrue(coordA.pendingChanges.isEmpty())

        assertEquals(1L, coordB.sync())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), storeB.log.dayPlanOverride)
        assertEquals(DayPlanKind.cardio, storeB.activeDayPlanOverride)
        assertEquals(DayPlanKind.cardio, storeB.state.value.dayPlanOverride)
        assertTrue(coordB.pendingChanges.isEmpty())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), LocalLog(fileB).load().dayPlanOverride)

        // 2. Device B switches to Rest -> pushes to Vault -> Device A pulls Rest
        assertTrue(storeB.selectDayPlan(DayPlanKind.rest))
        assertEquals(2L, coordB.sync())

        assertEquals(2L, coordA.sync())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.rest), storeA.log.dayPlanOverride)
        assertEquals(DayPlanKind.rest, storeA.activeDayPlanOverride)
        assertEquals(DayPlanKind.rest, storeA.state.value.dayPlanOverride)
        assertTrue(coordA.pendingChanges.isEmpty())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.rest), LocalLog(fileA).load().dayPlanOverride)

        // 3. Device A switches back to a strength split -> clears & tombstones -> Device B pulls cleared state
        storeA.switchTo(Split.push)
        assertNull(storeA.log.dayPlanOverride)
        assertNull(storeA.activeDayPlanOverride)
        assertEquals(listOf(DayPlanOverrideChange.Clear("2026-06-15")), coordA.pendingChanges)

        assertEquals(3L, coordA.sync())
        assertEquals(3L, coordB.sync())
        assertNull(storeB.log.dayPlanOverride)
        assertNull(storeB.activeDayPlanOverride)
        assertNull(storeB.state.value.dayPlanOverride)
        assertNull(LocalLog(fileB).load().dayPlanOverride)

        // 4. Device B re-sets Cardio after observing clear (base_revision == 3 >= deleted_revision 3)
        assertTrue(storeB.selectDayPlan(DayPlanKind.cardio))
        assertEquals(4L, coordB.sync())
        assertEquals(4L, coordA.sync())
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), storeA.log.dayPlanOverride)
        assertEquals(DayPlanKind.cardio, storeA.activeDayPlanOverride)
    }

    @Test
    fun wireJsonParityWithIosAndVaultSchemaV7AndCrossDayIsolation() = runBlocking {
        val vault = InMemoryTrainingSyncVault()
        val (store, _) = seededStore("wire-parity")
        val coordinator = DayPlanOverrideSyncCoordinator(store = store, transport = vault, now = { todayInstant })

        assertTrue(store.selectDayPlan(DayPlanKind.cardio))
        coordinator.pushPendingChanges()
        assertTrue(store.clearDayPlanOverride())
        coordinator.pushPendingChanges()

        assertEquals(2, vault.recordedPushPayloads.size)

        val upsertJson = Json.parseToJsonElement(vault.recordedPushPayloads[0]).jsonObject
        val upsertMutation = upsertJson["mutations"]!!.jsonArray.single().jsonObject
        val upsertOp = upsertMutation["op"]!!.jsonObject
        assertEquals(0L, upsertMutation["base_revision"]!!.jsonPrimitive.long)
        assertEquals("true", upsertMutation["has_user_edit"]!!.jsonPrimitive.content)
        assertEquals("upsert_day_plan_override", upsertOp["kind"]!!.jsonPrimitive.content)
        assertEquals("2026-06-15", upsertOp["date"]!!.jsonPrimitive.content)
        assertEquals("cardio", upsertOp["day_plan_kind"]!!.jsonPrimitive.content)
        assertFalse(upsertOp.containsKey("type"))

        val deleteJson = Json.parseToJsonElement(vault.recordedPushPayloads[1]).jsonObject
        val deleteMutation = deleteJson["mutations"]!!.jsonArray.single().jsonObject
        val deleteOp = deleteMutation["op"]!!.jsonObject
        assertEquals(1L, deleteMutation["base_revision"]!!.jsonPrimitive.long)
        assertEquals("delete_day_plan_override", deleteOp["kind"]!!.jsonPrimitive.content)
        assertEquals("2026-06-15", deleteOp["date"]!!.jsonPrimitive.content)
        assertFalse(deleteOp.containsKey("day_plan_kind"))

        // Parse verbatim iOS/Vault pull payload with cross-day records
        val iosVaultPullJson = """
            {
              "current_revision": 5,
              "since_revision": 0,
              "workouts": [],
              "sets": [],
              "routines": [],
              "gyms": [],
              "preferences": [],
              "reviews": [],
              "day_plan_overrides": [
                {
                  "date": "2026-06-14",
                  "kind": "rest",
                  "source_platform": "ios",
                  "source_device_id": "iphone-duo-1",
                  "revision": 4,
                  "updated_at": "2026-06-14T18:00:00Z"
                },
                {
                  "date": "2026-06-15",
                  "kind": "cardio",
                  "source_platform": "ios",
                  "source_device_id": "iphone-duo-1",
                  "revision": 5,
                  "updated_at": "2026-06-15T14:00:00Z"
                }
              ],
              "triage_decisions": [],
              "tombstones": []
            }
        """.trimIndent()

        val (androidDevice, _) = seededStore("ios-to-android")
        assertEquals(5L, androidDevice.applySyncedDayPlanPullJson(iosVaultPullJson))
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), androidDevice.log.dayPlanOverride)
        assertEquals(DayPlanKind.cardio, androidDevice.activeDayPlanOverride)

        // Pull affecting only yesterday/tomorrow does not clobber today's override
        val otherDaysJson = """
            {
              "current_revision": 6,
              "since_revision": 5,
              "day_plan_overrides": [
                {
                  "date": "2026-06-16",
                  "kind": "rest",
                  "source_platform": "ios",
                  "source_device_id": "iphone-duo-1",
                  "revision": 6,
                  "updated_at": "2026-06-15T15:00:00Z"
                }
              ],
              "tombstones": [
                {
                  "entity_type": "day_plan_override",
                  "entity_id": "2026-06-14",
                  "deleted_revision": 6,
                  "deleted_by_device_id": "iphone-duo-1",
                  "pre_delete_snapshot": { "date": "2026-06-14", "kind": "rest" },
                  "deleted_at": "2026-06-15T15:00:00Z"
                }
              ]
            }
        """.trimIndent()
        assertEquals(6L, androidDevice.applySyncedDayPlanPullJson(otherDaysJson))
        assertEquals(DayPlanOverride("2026-06-15", DayPlanKind.cardio), androidDevice.log.dayPlanOverride)

        // Tombstone for today clears today's override
        val clearTodayJson = """
            {
              "current_revision": 7,
              "since_revision": 6,
              "day_plan_overrides": [],
              "tombstones": [
                {
                  "entity_type": "day_plan_override",
                  "entity_id": "2026-06-15",
                  "deleted_revision": 7,
                  "deleted_by_device_id": "iphone-duo-1",
                  "pre_delete_snapshot": { "date": "2026-06-15", "kind": "cardio" },
                  "deleted_at": "2026-06-15T16:00:00Z"
                }
              ]
            }
        """.trimIndent()
        assertEquals(7L, androidDevice.applySyncedDayPlanPullJson(clearTodayJson))
        assertNull(androidDevice.log.dayPlanOverride)
        assertNull(androidDevice.activeDayPlanOverride)
    }

    @Test
    fun invalidDateKeysAreRejectedByDayPlanOverrideValidation() {
        assertTrue(DayPlanOverride.isValidDateKey("2026-06-15"))
        assertFalse(DayPlanOverride.isValidDateKey("2026-02-30"))
        assertFalse(DayPlanOverride.isValidDateKey("2026-6-5"))
        assertFalse(DayPlanOverride.isValidDateKey("1969-12-31"))
        assertFalse(TrainingLog(dayPlanOverride = DayPlanOverride("not-a-date", DayPlanKind.cardio)).isValid)
    }
}
