package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

class RoutineAndGymAdaptationTests {

    private val fullLB = Gym.starters[0]
    private val base = Instant.ofEpochSecond(1_765_000_000)

    @Test
    fun savedRoutineCreationFromDraftAndSessionValidationAndJsonRoundTrip() {
        val bench = PlannedLift(
            exercise = Exercise.benchPress,
            sets = listOf(
                SetTarget(45.0, 10, isWarmup = true),
                SetTarget(95.0, 12),
                SetTarget(105.0, 10),
                SetTarget(115.0, 8)
            )
        )
        val curl = PlannedLift(
            exercise = Exercise.curl,
            sets = listOf(SetTarget(20.0, 12), SetTarget(20.0, 10), SetTarget(20.0, 8))
        )
        val routine = SavedRoutine.from(
            name = "  Upper Favorites  ",
            lifts = listOf(bench, curl),
            gym = fullLB,
            split = Split.upper,
            minutes = 45,
            pinned = setOf(Exercise.benchPress),
            defaultMode = RoutineReloadMode.updateWeights,
            updatedAt = base
        )
        assertTrue(routine.isValid)
        assertEquals("Upper Favorites", routine.name)
        assertTrue(routine.lifts[0].pinned && !routine.lifts[1].pinned)
        assertEquals(115.0, routine.lifts[0].topLoad)

        // JSON roundtrip
        val encoded = HearthJson.encodeToString(SavedRoutine.serializer(), routine)
        assertEquals(routine, HearthJson.decodeFromString(SavedRoutine.serializer(), encoded))

        // Invalid routine cases
        assertFalse(routine.copy(name = "   ").isValid)
        assertFalse(routine.copy(name = "a".repeat(SavedRoutine.nameLimit + 1)).isValid)
        assertFalse(routine.copy(minutes = 37).isValid)
        assertFalse(routine.copy(lifts = routine.lifts + SavedRoutineLift(exercise = Exercise.benchPress, sets = bench.sets)).isValid)
        assertFalse(routine.copy(lifts = listOf(routine.lifts[0].copy(sets = listOf(SetTarget(45.0, 10, isWarmup = true))))).isValid)
        assertFalse(routine.copy(lifts = listOf(routine.lifts[0].copy(sets = listOf(SetTarget(-5.0, 10))))).isValid)
        assertFalse(
            SavedRoutine(
                name = "Bad Push", split = Split.push, minutes = 30, unit = WeightUnit.lb,
                lifts = listOf(SavedRoutineLift(exercise = Exercise.pushUp, sets = listOf(SetTarget(3.0, 10))))
            ).isValid
        )
        assertFalse(
            SavedRoutine(
                name = "Bad Band", split = Split.pull, minutes = 30, unit = WeightUnit.lb,
                lifts = listOf(SavedRoutineLift(exercise = Exercise.bandCurl, sets = listOf(SetTarget(3.0, 12))))
            ).isValid
        )

        // From completed partial TrainingSession keeps only performed lifts & exact varied reps
        val plan = WorkoutPlan(fullLB, Split.upper, 45, listOf(bench, curl))
        var session = TrainingSession.create(plan, base)
        repeat(bench.sets.size) {
            val pos = session.next!!
            val target = plan.lifts[pos.lift].sets[pos.set]
            session = session.recording(pos, target.load, target.reps, 2, base)
        }
        session = session.finishing(base.plusSeconds(900))
        val fromSession = SavedRoutine.from("From session", session, pinned = setOf(Exercise.benchPress), updatedAt = base)
        assertTrue(fromSession.isValid)
        assertEquals(1, fromSession.lifts.size)
        assertEquals(Exercise.benchPress, fromSession.lifts[0].exercise)
        assertEquals(listOf(12, 10, 8), fromSession.lifts[0].workingSets.map { it.reps })
    }

    @Test
    fun reloadModesAdaptUpdateWeightsAndKeepSavedSemantics() {
        val varied = SavedRoutineLift(
            exercise = Exercise.curl,
            pinned = true,
            sets = listOf(SetTarget(20.0, 12), SetTarget(20.0, 10), SetTarget(20.0, 8))
        )
        val heavy = SavedRoutineLift(
            exercise = Exercise.benchPress,
            pinned = false,
            sets = listOf(
                SetTarget(45.0, 10, isWarmup = true),
                SetTarget(95.0, 5),
                SetTarget(105.0, 4),
                SetTarget(115.0, 3)
            )
        )
        val routine = SavedRoutine(
            name = "Push & Arms",
            split = Split.upper,
            minutes = 45,
            unit = WeightUnit.lb,
            sourceGymName = "Full gym",
            defaultMode = RoutineReloadMode.updateWeights,
            lifts = listOf(heavy, varied),
            updatedAt = base
        )

        // Log 25 lb x 12 curls recently
        var log = TrainingLog().saveGym(fullLB)
        val curlPlan = Planner(fullLB, Split.pull, 30, emptyMap(), emptyMap())
            .makePlan(listOf(Exercise.curl), mapOf(Exercise.curl to 25.0))
        log = log.begin(curlPlan, base.minusSeconds(3600))
        while (log.active?.next != null) {
            val pos = log.active!!.next!!
            log = log.record(pos, 25.0, 12, 2, base.minusSeconds(3500))
        }
        log = log.end(base.minusSeconds(3300))

        // Keep saved (exact)
        val exact = RoutineAdapter.adapt(routine, fullLB, log, RoutineReloadMode.exact, at = base)
        assertFalse(exact.hasChanges)
        assertEquals(20.0, exact.lifts[1].topLoad)
        assertEquals(listOf(12, 10, 8), exact.lifts[1].sets.map { it.reps })
        assertEquals(heavy.sets, exact.lifts[0].sets)

        // Update weights preserves varied reps [12, 10, 8] while refreshing curl to 25 lb
        val updated = RoutineAdapter.adapt(routine, fullLB, log, RoutineReloadMode.updateWeights, at = base)
        assertEquals(25.0, updated.lifts[1].topLoad)
        assertEquals(listOf(12, 10, 8), updated.lifts[1].sets.map { it.reps })
        assertTrue(updated.lifts[1].change is AdaptationChange.KeptWeightUpdated)

        // Single-dumbbell hotel gym: exact omits both; adapt substitutes both without mutating routine
        val hotel = Gym("Hotel", setOf(Equipment.dumbbells)).copy(singleDumbbell = true)
        val snapshot = routine

        val exactHotel = RoutineAdapter.adapt(routine, hotel, log, RoutineReloadMode.exact, at = base)
        assertEquals(2, exactHotel.omittedCount)
        assertFalse(exactHotel.canApply)
        assertTrue(exactHotel.lifts[0].change.reason!!.contains("barbell"))
        assertTrue(exactHotel.lifts[1].change.reason!!.contains("one dumbbell"))
        assertTrue(exactHotel.lifts[0].alternatives.isNotEmpty())

        val adaptedHotel = RoutineAdapter.adapt(routine, hotel, log, RoutineReloadMode.adapt, at = base)
        assertTrue(adaptedHotel.canApply)
        assertEquals(2, adaptedHotel.substitutedCount)
        assertEquals(0, adaptedHotel.omittedCount)
        assertTrue(adaptedHotel.plannedLifts.all { hotel.supports(it.exercise) })
        assertEquals(snapshot, routine)
    }

    @Test
    fun pinnedPriorityOverridesBelowMinimumUnconfirmedAndIndependentSnapping() {
        // Unconfirmed weights require review across all modes unless backed by history
        val unconfirmed = SavedRoutine.from(
            name = "Unconfirmed Bench",
            lifts = listOf(PlannedLift.build(Exercise.benchPress, fullLB, 45.0, false)),
            gym = fullLB,
            split = Split.push,
            minutes = 30,
            pinned = emptySet(),
            unconfirmedWeights = setOf(Exercise.benchPress),
            updatedAt = base
        )
        assertTrue(unconfirmed.lifts[0].weightUnconfirmed == true)
        assertNull(unconfirmed.lifts[0].topLoad)
        for (mode in RoutineReloadMode.entries) {
            val adapted = RoutineAdapter.adapt(unconfirmed, fullLB, TrainingLog(), mode, at = base)
            assertTrue(adapted.lifts[0].needsWeightReview)
            assertNull(adapted.lifts[0].topLoad)
            assertTrue(adapted.loads.isEmpty())
        }

        // Below-minimum saved load NEVER rounds up silently in any mode
        val tenMinGym = Gym("Hotel Rack", setOf(Equipment.dumbbells))
            .withInventory(LoadRange.exact(listOf(10.0, 15.0, 20.0, 25.0, 30.0))!!, Equipment.dumbbells)
        val lightCurl = SavedRoutine(
            name = "Light Curls", split = Split.pull, minutes = 20, unit = WeightUnit.lb,
            lifts = listOf(SavedRoutineLift(exercise = Exercise.curl, sets = listOf(SetTarget(5.0, 12), SetTarget(5.0, 10))))
        )
        for (mode in RoutineReloadMode.entries) {
            val adapted = RoutineAdapter.adapt(lightCurl, tenMinGym, TrainingLog(), mode, at = base)
            assertTrue(adapted.lifts[0].needsWeightReview)
            assertNull(adapted.lifts[0].topLoad)
            assertTrue(adapted.lifts[0].change.reason!!.contains("minimum"))
        }

        // Independent set snapping in exact mode: [20, 25, 35] -> [20, 25, 30]
        val pyramid = SavedRoutine(
            name = "Pyramid", split = Split.pull, minutes = 20, unit = WeightUnit.lb,
            lifts = listOf(
                SavedRoutineLift(
                    exercise = Exercise.curl,
                    sets = listOf(SetTarget(20.0, 12), SetTarget(25.0, 10), SetTarget(35.0, 8))
                )
            )
        )
        val capped = RoutineAdapter.adapt(pyramid, tenMinGym, TrainingLog(), RoutineReloadMode.exact, at = base)
        assertEquals(listOf(20.0, 25.0, 30.0), capped.lifts[0].sets.map { it.load })
        assertEquals(30.0, capped.lifts[0].topLoad)
        assertTrue(capped.lifts[0].change.reason!!.contains("maximum"))

        // Pinned lift preserved, exclusions honored, override conflict produces explicit slot-conflict reason
        val twoPush = SavedRoutine(
            name = "Two Push", split = Split.push, minutes = 30, unit = WeightUnit.lb,
            lifts = listOf(
                SavedRoutineLift(exercise = Exercise.benchPress, pinned = true, sets = listOf(SetTarget(95.0, 5))),
                SavedRoutineLift(exercise = Exercise.floorPress, sets = listOf(SetTarget(25.0, 10)))
            )
        )
        val conflict = RoutineAdapter.adapt(
            twoPush, fullLB, TrainingLog(), RoutineReloadMode.adapt,
            overrides = mapOf(twoPush.lifts[0].id to Exercise.floorPress), at = base
        )
        assertEquals(Exercise.floorPress, conflict.lifts[0].exercise)
        assertTrue(conflict.lifts[1].exercise != null && conflict.lifts[1].exercise != Exercise.floorPress)
        assertEquals(
            "Dumbbell floor press is already selected on another slot in this routine.",
            conflict.lifts[1].change.reason
        )
        assertEquals(setOf(Exercise.floorPress), conflict.keptPinned)

        // Core substitutions stay isolated to Core exercises
        val bw = Gym.starters[2]
        val coreMix = SavedRoutine(
            name = "Core Mix", split = Split.full, minutes = 30, unit = WeightUnit.lb,
            lifts = listOf(
                SavedRoutineLift(exercise = Exercise.benchPress, sets = List(3) { SetTarget(135.0, 5) }),
                SavedRoutineLift(exercise = Exercise.hangingKneeRaise, sets = List(3) { SetTarget(0.0, 20) }),
                SavedRoutineLift(exercise = Exercise.bandPallofPress, sets = List(3) { SetTarget(0.0, 20) })
            )
        )
        val adaptedCore = RoutineAdapter.adapt(coreMix, bw, TrainingLog(), RoutineReloadMode.adapt, at = base)
        assertFalse(adaptedCore.lifts[0].exercise!!.isCore)
        assertTrue(adaptedCore.lifts[1].exercise!!.isCore)
        assertTrue(adaptedCore.lifts[2].exercise!!.isCore)
        assertTrue(adaptedCore.lifts[1].exercise != adaptedCore.lifts[2].exercise)
        assertTrue(adaptedCore.lifts[1].alternatives.all { it.isCore })

        // Added-weight cross-unit conversion (+15, +12.5, +12.5 lb -> 6.25, 5, 5 kg across all modes)
        val bwKG = Gym("BW KG", emptySet(), WeightUnit.kg)
        val addedRoutine = SavedRoutine(
            name = "Push Back-Off", split = Split.push, minutes = 30, unit = WeightUnit.lb,
            lifts = listOf(
                SavedRoutineLift(
                    exercise = Exercise.pushUp,
                    sets = listOf(SetTarget(15.0, 6), SetTarget(12.5, 8), SetTarget(12.5, 8))
                )
            )
        )
        for (mode in RoutineReloadMode.entries) {
            val res = RoutineAdapter.adapt(addedRoutine, bwKG, TrainingLog(), mode, at = base)
            assertEquals(listOf(6.25, 5.0, 5.0), res.lifts[0].sets.map { it.load })
        }
    }

    @Test
    fun crossGymChangePreviewApplyAndReturnTripRestore() {
        val dir = Files.createTempDirectory("hf-gymchange").toFile()
        try {
            val store = WorkoutStore(LocalLog(File(dir, "training.json")), now = { base })
            val full = Gym(name = "Full", equipment = setOf(Equipment.barbell, Equipment.rack, Equipment.bench, Equipment.dumbbells))
            val bw = Gym(name = "BW", equipment = emptySet())
            assertTrue(store.choose(full))

            // Complete a superset (benchPress + pushUp) at Full gym
            val pairID = UUID.randomUUID()
            val ssPlan = WorkoutPlan(
                full, Split.push, 30,
                listOf(
                    PlannedLift(Exercise.benchPress, listOf(SetTarget(135.0, 5)), pairID),
                    PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)), pairID)
                ),
                isReplay = true
            )
            assertTrue(store.save { log ->
                var cur = log.begin(ssPlan, base.minusSeconds(600))
                while (cur.active?.next != null) {
                    val pos = cur.active!!.next!!
                    cur = cur.record(pos, pos.target.load, pos.target.reps, 2, base.minusSeconds(540))
                }
                cur.end(base.minusSeconds(300))
            })
            val saved = store.log.history.first()

            // Switch to BW and replay -> only pushUp kept, superset cleared
            assertTrue(store.choose(bw))
            assertTrue(store.replay(saved))
            assertEquals(listOf(Exercise.pushUp), store.exercises)
            assertTrue(store.draftSupersets.isEmpty())

            // GymChange back to Full restores both lifts AND matching superset pair!
            val changeToFull = store.gymChange(full)
            assertNotNull(changeToFull)
            val preview = changeToFull!!.preview(store.log)
            assertTrue(store.applyGymChange(changeToFull, preview))
            assertEquals(listOf(Exercise.benchPress, Exercise.pushUp), store.exercises)
            val ssA = store.draftSupersets[Exercise.benchPress]
            val ssB = store.draftSupersets[Exercise.pushUp]
            assertNotNull(ssA)
            assertEquals(ssA, ssB)

            // Returning from Full back to BW uses priorGym to restore the exact BW lineup without substitutions
            val backToBW = store.gymChange(bw)!!
            val backBWPreview = backToBW.preview(store.log)
            assertEquals(0, backBWPreview.substitutedCount)
            assertTrue(store.applyGymChange(backToBW, backBWPreview))
            assertEquals(bw, store.log.gym)
            assertEquals(listOf(Exercise.pushUp), store.exercises)

            // Fresh customized draft at Full -> BW substitutes barbell lifts, then BW -> Full restores original lineup
            store.resumeRotation()
            assertTrue(store.choose(full))
            store.switchTo(Split.push)
            store.useWeights(mapOf(Exercise.benchPress to 135.0))
            val fullLineup = store.exercises
            val fullToBW = store.gymChange(bw)!!
            val bwAdapt = fullToBW.preview(store.log)
            assertTrue(bwAdapt.substitutedCount >= 1)
            assertTrue(store.applyGymChange(fullToBW, bwAdapt))
            assertEquals(bw, store.log.gym)
            assertTrue(store.exercises.all { bw.supports(it) })

            val bwReturnFull = store.gymChange(full)!!
            val returnPreview = bwReturnFull.preview(store.log)
            assertTrue(store.applyGymChange(bwReturnFull, returnPreview))
            assertEquals(fullLineup, store.exercises)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionReplayFiltersEquipmentExclusionsUnitsSupersetsAndCrossSplitAdditions() {
        val pairID = UUID.randomUUID()
        val plan = WorkoutPlan(
            fullLB, Split.push, 30,
            listOf(
                PlannedLift(Exercise.benchPress, listOf(SetTarget(45.0, 10, isWarmup = true), SetTarget(185.0, 5)), pairID),
                PlannedLift(Exercise.pushUp, listOf(SetTarget(15.0, 10)), pairID),
                PlannedLift(Exercise.backSquat, listOf(SetTarget(135.0, 5))),
                PlannedLift(Exercise.lateralRaise, listOf(SetTarget(10.0, 10)))
            ),
            isCustom = true
        )
        var session = TrainingSession.create(plan, base)
        // Record bench warmup, bench work at edited 175, pushUp at +15, backSquat at 135; leave lateralRaise unlogged
        session = session.recording(session.next!!, 45.0, 10, null, base)
        session = session.recording(session.next!!, 175.0, 5, 2, base.plusSeconds(60))
        session = session.recording(session.next!!, 15.0, 10, 2, base.plusSeconds(120))
        session = session.recording(session.next!!, 135.0, 5, 2, base.plusSeconds(180))
        session = session.finishing(base.plusSeconds(300))

        // Same gym preserves performed lifts (incl. cross-split backSquat), actual top loads, and superset pair
        val same = SessionReplay(session, fullLB, emptyMap())
        assertEquals(listOf(Exercise.benchPress, Exercise.pushUp, Exercise.backSquat), same.exercises)
        assertTrue(same.skipped.isEmpty())
        assertEquals(mapOf(Exercise.benchPress to 175.0, Exercise.pushUp to 15.0, Exercise.backSquat to 135.0), same.loads)
        assertEquals(pairID, same.supersetIDs[Exercise.benchPress])
        assertEquals(pairID, same.supersetIDs[Exercise.pushUp])

        // Excluding pushUp breaks superset pair and moves pushUp to skipped
        val excluded = SessionReplay(session, fullLB, mapOf(Exercise.pushUp to Preference.excluded))
        assertEquals(listOf(Exercise.benchPress, Exercise.backSquat), excluded.exercises)
        assertEquals(listOf(Exercise.pushUp), excluded.skipped)
        assertTrue(excluded.supersetIDs.isEmpty())

        // Cross-unit metric bodyweight gym keeps pushUp with converted snapped added weight and skips barbell lifts
        val bwKG = Gym("Hotel KG", emptySet(), WeightUnit.kg)
        val away = SessionReplay(session, bwKG, emptyMap())
        assertEquals(listOf(Exercise.pushUp), away.exercises)
        assertEquals(listOf(Exercise.benchPress, Exercise.backSquat), away.skipped)
        val convertedPush = away.loads[Exercise.pushUp]!!
        assertTrue(convertedPush > 0.0 && convertedPush < 15.0 && bwKG.allowsAddedWeight(convertedPush))
    }

    @Test
    fun randomizedCrossGymAdaptationSweepAndEmptyBarWarmupAndZeroAddedWeight() {
        val singleDB = Gym("One DB", setOf(Equipment.dumbbells, Equipment.bench))
            .copy(singleDumbbell = true)
            .withInventory(LoadRange.exact(listOf(15.0, 22.5, 30.0))!!, Equipment.dumbbells)
        val exactBar = Gym("Garage", setOf(Equipment.barbell, Equipment.bench, Equipment.rack, Equipment.kettlebell), WeightUnit.kg)
            .withInventory(LoadRange.exact(listOf(20.0, 30.0, 42.5, 60.0))!!, Equipment.barbell)
            .withInventory(LoadRange.exact(listOf(12.0, 20.0, 24.0))!!, Equipment.kettlebell)
        val bandOnly = Gym("Band", setOf(Equipment.resistanceBand))
        val machines = Gym(
            "Machines",
            setOf(
                Equipment.lowCable, Equipment.highCable, Equipment.chestPressMachine,
                Equipment.latPulldownMachine, Equipment.rowMachine, Equipment.legPressMachine,
                Equipment.legExtensionMachine, Equipment.legCurlMachine
            )
        )
        val allGyms = Gym.starters + listOf(singleDB, exactBar, bandOnly, machines)
        var state = 0xBEEF_2026L
        fun nextRand(): Long {
            state = state * 6364136223846793005L + 1442695040888963407L
            return state ushr 1
        }

        for (sourceGym in allGyms) {
            val planner = Planner(sourceGym, Split.full, 45, emptyMap(), emptyMap())
            val picks = planner.exercises(variation = (nextRand() % 5).toInt())
            if (picks.isEmpty()) continue
            val planned = picks.map { ex ->
                val load = sourceGym.range(ex)?.let { r -> r.load((nextRand() % (r.lastIndex + 1)).toInt()) }
                runCatching { PlannedLift.build(ex, sourceGym, load, false) }
                    .getOrElse { PlannedLift(ex, listOf(SetTarget(load ?: 0.0, 10))) }
            }
            val routine = SavedRoutine.from("Seeded ${sourceGym.name}", planned, sourceGym, Split.full, 45, picks.take(1).toSet(), updatedAt = base)
            val originalCopy = routine

            for (targetGym in allGyms) {
                var log = TrainingLog().saveGym(targetGym)
                val prefs = Exercise.entries.filter { nextRand() % 8L == 0L }.associateWith { Preference.excluded }
                log = log.copy(preferences = prefs)
                for (mode in RoutineReloadMode.entries) {
                    val adapted = RoutineAdapter.adapt(routine, targetGym, log, mode, at = base)
                    assertEquals(originalCopy, routine)
                    val chosen = adapted.plannedLifts.map { it.exercise }
                    assertEquals(chosen.size, chosen.toSet().size)
                    for (lift in adapted.lifts) {
                        val ex = lift.exercise
                        if (ex != null) {
                            assertTrue(targetGym.supports(ex))
                            assertTrue(log.preferences[ex] != Preference.excluded)
                            assertTrue(lift.sets.isNotEmpty())
                            for (set in lift.sets) {
                                val range = targetGym.range(ex)
                                if (range != null) {
                                    assertTrue(range.contains(set.load))
                                } else {
                                    assertEquals(0.0, set.load, 1e-9)
                                }
                            }
                        } else {
                            assertNotNull(lift.change.reason)
                        }
                    }
                }
            }
        }

        // Empty-bar warmup does not raise working rep target on SavedRoutine adapt
        var emptyLog = TrainingLog().saveGym(fullLB)
        val emptyBench = PlannedLift.build(Exercise.benchPress, fullLB, 45.0, false)
        emptyLog = emptyLog.begin(WorkoutPlan(fullLB, Split.push, 30, listOf(emptyBench)), base)
        for (i in 0 until 2) {
            val s = emptyBench.sets[i]
            emptyLog = emptyLog.record(emptyLog.active!!.next!!, s.load, s.reps, null, base.plusSeconds((i + 1) * 30L))
        }
        emptyLog = emptyLog.end(base.plusSeconds(90))
        val emptyRoutine = SavedRoutine.from("Empty bar", emptyLog.history.first(), updatedAt = base)
        val kept = RoutineAdapter.adapt(emptyRoutine, fullLB, emptyLog, RoutineReloadMode.adapt, at = base.plusSeconds(120))
        assertFalse(kept.lifts.first().needsWeightReview)
        assertEquals(45.0, kept.lifts.first().topLoad)

        // Reducing added weight to 0 means bodyweight even when saved routine had +10 lb
        var pullLog = TrainingLog().saveGym(fullLB).setGoal(TrainingGoal.strength)
        val pull = PlannedLift.build(Exercise.pullUp, fullLB, 2.5, false, goal = TrainingGoal.strength)
        pullLog = pullLog.begin(WorkoutPlan(fullLB, Split.pull, 20, listOf(pull)), base)
        while (pullLog.active?.next != null) {
            val pos = pullLog.active!!.next!!
            val s = pull.sets[pos.set]
            pullLog = pullLog.record(pos, s.load, s.reps, 2, base.plusSeconds(30))
        }
        pullLog = pullLog.end(base.plusSeconds(90))
        val savedPull = SavedRoutine(
            name = "Pull", split = Split.pull, minutes = 20, unit = WeightUnit.lb,
            lifts = listOf(SavedRoutineLift(exercise = Exercise.pullUp, sets = listOf(SetTarget(10.0, 12))))
        )
        val adj = RoutineAdapter.adapt(savedPull, fullLB, pullLog, RoutineReloadMode.adapt, at = base.plusSeconds(120))
        assertNull(adj.lifts.first().topLoad)
        assertEquals(listOf(SetTarget(0.0, 12)), adj.lifts.first().sets)
        assertTrue(adj.lifts.first().change.reason!!.contains("bodyweight"))
    }
}
