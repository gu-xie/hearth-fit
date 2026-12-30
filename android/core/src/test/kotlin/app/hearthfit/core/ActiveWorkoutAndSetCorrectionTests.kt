package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

class ActiveWorkoutAndSetCorrectionTests {

    private val start = Instant.ofEpochSecond(1_795_000_000)
    private val fullLB = Gym.starters[0]
    private val bwLB = Gym.starters[2]

    private fun startedLog(lifts: List<PlannedLift>, gym: Gym = fullLB, split: Split = Split.full): TrainingLog {
        val log = TrainingLog().saveGym(gym)
        return log.begin(WorkoutPlan(gym, split, 30, lifts, isReplay = true), at = start)
    }

    @Test
    fun trainingSessionLifecycleValidationUndoEarlyFinishAndEmptyDiscard() {
        var log = TrainingLog().saveGym(fullLB)
        val plan = Planner(fullLB, Split.push, 20, emptyMap(), emptyMap())
            .makePlan(listOf(Exercise.benchPress, Exercise.pushUp), mapOf(Exercise.benchPress to 185.0))
        log = log.begin(plan, start)

        val pos = log.active!!.next!!
        assertThrowsTrainingError(TrainingError.invalidLoad) { log.record(pos, 47.0, 10, null, start) }
        assertThrowsTrainingError(TrainingError.invalidReps) { log.record(pos, 45.0, 0, null, start) }
        assertThrowsTrainingError(TrainingError.invalidReps) { log.record(pos, 45.0, 1000, null, start) }
        assertThrowsTrainingError(TrainingError.invalidEffort) { log.record(pos, 45.0, 10, 5, start) }
        assertThrowsTrainingError(TrainingError.invalidEffort) { log.record(pos, 45.0, 10, -1, start) }

        log = log.record(pos, 45.0, 8, 4, start)
        assertThrowsTrainingError(TrainingError.staleSet) { log.record(pos, 45.0, 8, null, start) }
        assertEquals(1, log.active!!.completed.size)
        assertEquals(8, log.active!!.completed.first().actual.reps)
        assertEquals(4, log.active!!.completed.first().repsInReserve)
        assertEquals(start.plusSeconds(WorkoutTiming.warmupRest.toLong()), log.active!!.restUntil)
        assertNotNull(log.active!!.currentRestToken)

        log = log.skipRest()
        assertNull(log.active!!.restUntil)
        assertNull(log.active!!.currentRestToken)

        log = log.undo()
        assertEquals(pos, log.active!!.next)
        assertTrue(log.active!!.completed.isEmpty())

        // Empty session discarded on end()
        log = log.end(start.plusSeconds(60))
        assertNull(log.active)
        assertTrue(log.history.isEmpty())

        // Partial finish retains logged sets and only advances rotation if working split set logged
        var partial = TrainingLog().saveGym(fullLB).chooseMethod(TrainingMethod.pushPullLegs)
        partial = partial.begin(plan, start)
        // Log only 1 warmup -> hasSplitWork == false -> rotation stays Push
        partial = partial.record(partial.active!!.next!!, 45.0, 10, null, start)
        assertFalse(partial.active!!.hasSplitWork)
        partial = partial.end(start.plusSeconds(60))
        assertEquals(1, partial.history.size)
        assertEquals(Split.push, partial.nextDay)

        // Finishing a session directly with empty completed throws nothingLogged
        val emptySession = TrainingSession.create(plan, start)
        assertThrowsTrainingError(TrainingError.nothingLogged) { emptySession.finishing(start) }
    }

    @Test
    fun supersetsRoundByRoundOrderingLabelsValidationUndoAndMixedChangePerSide() {
        val pairID = UUID.randomUUID()
        val liftA = PlannedLift(
            exercise = Exercise.benchPress,
            sets = listOf(
                SetTarget(45.0, 10, isWarmup = true),
                SetTarget(135.0, 5),
                SetTarget(135.0, 5),
                SetTarget(135.0, 5)
            ),
            supersetID = pairID
        )
        val liftB = PlannedLift(
            exercise = Exercise.dumbbellRow,
            sets = listOf(
                SetTarget(15.0, 10, isWarmup = true),
                SetTarget(40.0, 10),
                SetTarget(40.0, 10)
            ),
            supersetID = pairID
        )
        val plan = WorkoutPlan(fullLB, Split.full, 30, listOf(liftA, liftB), isReplay = true)
        assertTrue(plan.hasValidSupersets)
        assertEquals(1, plan.supersetPartner(0))
        assertEquals(0, plan.supersetPartner(1))

        // Both warmups first, then interleaved unequal rounds: A1, B1, A2, B2, A3
        val slots = plan.orderedSetSlots()
        assertEquals(listOf(0, 1, 0, 1, 0, 1, 0), slots.map { it.lift })
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 3), slots.map { it.set })

        var log = TrainingLog().saveGym(fullLB).begin(plan, start)
        val wuA = log.active!!.next!!
        assertNull(plan.supersetRoundLabel(wuA))
        log = log.record(wuA, 45.0, 10, null, start.plusSeconds(30))

        // Partner A started -> cannot unpair
        assertThrowsTrainingError(TrainingError.staleSet) { log.toggleActiveSuperset(0) }

        val wuB = log.active!!.next!!
        assertNull(plan.supersetRoundLabel(wuB))
        log = log.record(wuB, 15.0, 10, null, start.plusSeconds(60))

        val a1 = log.active!!.next!!
        assertEquals(0, a1.lift)
        assertEquals(1, a1.set)
        assertEquals("Superset · Round 1 of 3", plan.supersetRoundLabel(a1))
        log = log.record(a1, 135.0, 5, 2, start.plusSeconds(120))

        val b1 = log.active!!.next!!
        assertEquals(1, b1.lift)
        assertEquals(1, b1.set)
        assertEquals("Superset · Round 1 of 3", plan.supersetRoundLabel(b1))
        log = log.record(b1, 40.0, 10, 2, start.plusSeconds(180))

        val a2 = log.active!!.next!!
        assertEquals("Superset · Round 2 of 3", plan.supersetRoundLabel(a2))

        // Undo steps cleanly backwards across superset rounds
        log = log.undo()
        assertEquals(b1, log.active!!.next)
        log = log.undo()
        assertEquals(a1, log.active!!.next)

        // Malformed superset structures rejected
        val push = PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)), supersetID = pairID)
        val squat = PlannedLift(Exercise.squat, listOf(SetTarget(0.0, 10)))
        val lunge = PlannedLift(Exercise.lunge, listOf(SetTarget(0.0, 10)), supersetID = pairID)
        // Orphan
        assertFalse(WorkoutPlan(bwLB, Split.full, 30, listOf(push, squat)).hasValidSupersets)
        // Non-adjacent
        assertFalse(WorkoutPlan(bwLB, Split.full, 30, listOf(push, squat, lunge)).hasValidSupersets)
        // Triple
        assertFalse(WorkoutPlan(bwLB, Split.full, 30, listOf(push, squat.copy(supersetID = pairID), lunge)).hasValidSupersets)
        // Non-prefix warmup
        val nonPrefix = PlannedLift(
            Exercise.pushUp,
            listOf(SetTarget(0.0, 10, isWarmup = false), SetTarget(0.0, 10, isWarmup = true)),
            supersetID = pairID
        )
        assertFalse(WorkoutPlan(bwLB, Split.full, 30, listOf(nonPrefix, lunge)).hasValidSupersets)

        // Mixed-equipment superset changePerSide uses bench's own previous actual, not push-up's 0
        val mixedPlan = WorkoutPlan(
            fullLB, Split.push, 30,
            listOf(
                PlannedLift(Exercise.benchPress, listOf(SetTarget(135.0, 5), SetTarget(135.0, 5)), pairID),
                PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10), SetTarget(0.0, 10)), pairID)
            ),
            isReplay = true
        )
        var mixed = TrainingSession.create(mixedPlan, start)
        assertEquals(45.0, mixed.changePerSide(135.0))
        mixed = mixed.recording(mixed.next!!, 145.0, 5, 2, start.plusSeconds(30))
        assertNull(mixed.changePerSide(0.0))
        mixed = mixed.recording(mixed.next!!, 0.0, 10, 2, start.plusSeconds(60))
        assertEquals(0.0, mixed.changePerSide(145.0))
        assertEquals(-5.0, mixed.changePerSide(135.0))
        mixed = mixed.undoing().undoing()
        assertEquals(45.0, mixed.changePerSide(135.0))
    }

    @Test
    fun effectiveTargetPropagationAcrossSchemesWarmupsUnevenExactAndSupersets() {
        // Straight sets carry forward & revert on undo
        val straightLift = PlannedLift(Exercise.curl, List(3) { SetTarget(15.0, 8) })
        var s = TrainingSession.create(WorkoutPlan(fullLB, Split.pull, 30, listOf(straightLift)), start)
        s = s.recording(s.next!!, 50.0, 8, 2, start)
        assertEquals(SetTarget(50.0, 8), s.next!!.target)
        assertEquals(SetTarget(50.0, 8), s.effectiveTarget(0, 2))
        s = s.recording(s.next!!, 50.0, 12, 2, start.plusSeconds(60))
        assertEquals(SetTarget(50.0, 12), s.next!!.target)
        s = s.undoing()
        assertEquals(SetTarget(50.0, 8), s.next!!.target)
        s = s.undoing()
        assertEquals(SetTarget(15.0, 8), s.next!!.target)

        // Warmups stay isolated from working sets
        val wuLift = PlannedLift(
            Exercise.benchPress,
            listOf(
                SetTarget(45.0, 10, isWarmup = true),
                SetTarget(95.0, 5, isWarmup = true),
                SetTarget(135.0, 5),
                SetTarget(135.0, 5)
            )
        )
        var wuSession = TrainingSession.create(WorkoutPlan(fullLB, Split.push, 30, listOf(wuLift)), start)
        wuSession = wuSession.recording(wuSession.next!!, 65.0, 12, null, start)
        assertEquals(SetTarget(95.0, 5, isWarmup = true), wuSession.next!!.target)
        assertEquals(SetTarget(135.0, 5), wuSession.effectiveTarget(0, 2))
        wuSession = wuSession.recording(wuSession.next!!, 115.0, 8, null, start.plusSeconds(30))
        assertEquals(SetTarget(135.0, 5), wuSession.next!!.target)
        wuSession = wuSession.recording(wuSession.next!!, 155.0, 6, 2, start.plusSeconds(90))
        assertEquals(SetTarget(155.0, 6), wuSession.next!!.target)
        assertEquals(SetTarget(45.0, 10, isWarmup = true), wuSession.effectiveTarget(0, 0))

        // Ramp shifts by delta and clamps at ceiling (315) and rep floor (1)
        val rampLift = PlannedLift(
            Exercise.benchPress,
            listOf(SetTarget(175.0, 5), SetTarget(180.0, 4), SetTarget(185.0, 3))
        )
        var rampS = TrainingSession.create(WorkoutPlan(fullLB, Split.push, 30, listOf(rampLift)), start)
        rampS = rampS.recording(rampS.next!!, 195.0, 6, 2, start)
        assertEquals(SetTarget(200.0, 5), rampS.next!!.target)
        assertEquals(SetTarget(205.0, 4), rampS.effectiveTarget(0, 2))
        var clampS = TrainingSession.create(WorkoutPlan(fullLB, Split.push, 30, listOf(rampLift)), start)
        clampS = clampS.recording(clampS.next!!, 315.0, 1, 0, start)
        assertEquals(SetTarget(315.0, 1), clampS.next!!.target)
        assertEquals(SetTarget(315.0, 1), clampS.effectiveTarget(0, 2))

        // Uneven exact inventory shifts in load units (never jumping to 205/315)
        val uneven = Gym(name = "Uneven", equipment = setOf(Equipment.barbell, Equipment.rack))
            .withInventory(
                LoadRange.exact(listOf(45.0, 65.0, 95.0, 135.0, 145.0, 165.0, 170.0, 175.0, 180.0, 185.0, 205.0, 315.0))!!,
                Equipment.barbell
            )
        var unevenS = TrainingSession.create(
            WorkoutPlan(uneven, Split.legs, 30, listOf(PlannedLift(Exercise.backSquat, listOf(SetTarget(165.0, 5), SetTarget(185.0, 4), SetTarget(205.0, 3))))),
            start
        )
        unevenS = unevenS.recording(unevenS.next!!, 170.0, 5, 2, start)
        assertEquals(185.0, unevenS.next!!.target.load, 1e-9)
        unevenS = unevenS.recording(unevenS.next!!, 185.0, 4, 2, start)
        assertEquals(205.0, unevenS.next!!.target.load, 1e-9)

        // Added-weight back-off shifts by delta snapped to 2.5 lb
        val pullBO = PlannedLift(Exercise.pullUp, listOf(SetTarget(20.0, 6), SetTarget(15.0, 8), SetTarget(15.0, 8)))
        var boS = TrainingSession.create(WorkoutPlan(fullLB, Split.pull, 30, listOf(pullBO)), start)
        boS = boS.recording(boS.next!!, 32.5, 6, 2, start)
        assertEquals(SetTarget(27.5, 8), boS.next!!.target)
        assertEquals(SetTarget(27.5, 8), boS.effectiveTarget(0, 2))

        // Superset partners stay isolated across rounds
        val pairID = UUID.randomUUID()
        var ss = TrainingSession.create(
            WorkoutPlan(
                fullLB, Split.full, 30,
                listOf(
                    PlannedLift(Exercise.curl, List(2) { SetTarget(20.0, 10) }, pairID),
                    PlannedLift(Exercise.tricepsExtension, List(2) { SetTarget(30.0, 12) }, pairID)
                )
            ),
            start
        )
        ss = ss.recording(ss.next!!, 35.0, 8, 2, start)
        assertEquals(SetTarget(30.0, 12), ss.next!!.target) // B1 unaffected
        ss = ss.recording(ss.next!!, 40.0, 10, 2, start.plusSeconds(30))
        assertEquals(SetTarget(35.0, 8), ss.next!!.target) // A2 carried
        ss = ss.recording(ss.next!!, 35.0, 8, 2, start.plusSeconds(90))
        assertEquals(SetTarget(40.0, 10), ss.next!!.target) // B2 carried
    }

    @Test
    fun prepareNextAndCorrectLastSetSurviveRelaunchAndKeepRestIntact() {
        var log = startedLog(
            listOf(
                PlannedLift(
                    Exercise.benchPress,
                    listOf(SetTarget(135.0, 6), SetTarget(145.0, 5), SetTarget(155.0, 4))
                )
            )
        )
        log = log.record(log.active!!.next!!, 135.0, 6, null, start)
        val first = log.active!!.completed.last()
        val original = log.active!!
        val slot = original.next!!

        // Prepare next load = 140 (reps unchanged at 5)
        log = log.prepareNext(slot, 140.0, 5)
        log = LocalLog.decode(LocalLog.encode(log))
        assertEquals(SetTarget(140.0, 5), log.active!!.next!!.target)
        assertEquals(original.plan, log.active!!.plan)
        assertEquals(original.restUntil, log.active!!.restUntil)
        assertEquals(original.currentRestToken, log.active!!.currentRestToken)
        assertThrowsTrainingError(TrainingError.staleSet) { log.prepareNext(slot, 130.0, 7) }
        assertThrowsTrainingError(TrainingError.staleSet) { log.record(slot, 145.0, 5, null, start) }

        // Correcting prior set updates carried reps (5 -> 4) while keeping prepared load (140)
        log = log.correctLastSet(original.id, first, 125.0, 5, null)
        assertEquals(SetTarget(140.0, 4), log.active!!.next!!.target)
        log = log.skipRest()
        val nextPos = log.active!!.next!!
        log = log.record(nextPos, nextPos.target.load, nextPos.target.reps, null, start.plusSeconds(60))
        assertEquals(SetTarget(140.0, 4), log.active!!.completed.last().actual)
        assertNull(log.active!!.preparedSet)
        assertEquals(SetTarget(150.0, 3), log.active!!.next!!.target)

        // Prepared set clears on move, remove, undo, finish, or reset back to prescribed
        val push = PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)))
        val pull = PlannedLift(Exercise.pullUp, listOf(SetTarget(0.0, 5)))
        val squat = PlannedLift(Exercise.backSquat, listOf(SetTarget(95.0, 5)))
        var multi = startedLog(listOf(push, pull, squat))
        multi = multi.record(multi.active!!.next!!, 0.0, 10, null, start)
        val pSlot = multi.active!!.next!!
        multi = multi.prepareNext(pSlot, 0.0, 8)
        assertNotNull(multi.active!!.preparedSet)

        assertNull(multi.moveActiveLift(2, 1).active!!.preparedSet)
        assertNull(multi.removeActiveLift(1).active!!.preparedSet)
        assertNull(multi.undo().active!!.preparedSet)
        assertNull(multi.end(start.plusSeconds(60)).history.first().preparedSet)
        // Resetting prepared set back to original target clears preparedSet
        assertNull(multi.prepareNext(multi.active!!.next!!, 0.0, 5).active!!.preparedSet)

        // Correction preserves adjusted rest and RestActivitySnapshot across disk reload
        val dir = Files.createTempDirectory("hf-correct").toFile()
        try {
            val file = LocalLog(File(dir, "training.json"))
            var rampLog = startedLog(
                listOf(
                    PlannedLift(
                        Exercise.benchPress,
                        listOf(SetTarget(165.0, 5), SetTarget(175.0, 4), SetTarget(185.0, 3))
                    )
                )
            )
            rampLog = rampLog.record(rampLog.active!!.next!!, 165.0, 5, null, start)
            val logged = rampLog.active!!.completed.last()
            val session = rampLog.active!!
            val oldNext = session.next!!
            rampLog = rampLog.adjustRest(15, start.plusSeconds(30))
            val restSnap = RestActivitySnapshot.make(rampLog.active, start)!!
            rampLog = file.commit(rampLog) { it.correctLastSet(session.id, logged, 155.0, 4, 0) }
            val reloaded = file.load()
            assertEquals(rampLog, reloaded)
            val corrected = reloaded.active!!
            assertEquals(start.plusSeconds(165), corrected.restUntil)
            assertEquals(restSnap, RestActivitySnapshot.make(corrected, start))
            assertEquals(SetTarget(165.0, 3), corrected.next!!.target)
            assertEquals(5.0, corrected.changePerSide(165.0))
            assertThrowsTrainingError(TrainingError.staleSet) { rampLog.record(oldNext, 175.0, 4, null, start) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun warmupsKeepTypeAndInvalidOrStaleCorrectionsRejected() {
        val pair = UUID.randomUUID()
        val press = PlannedLift(
            Exercise.benchPress,
            listOf(SetTarget(45.0, 10, isWarmup = true), SetTarget(135.0, 5), SetTarget(135.0, 5)),
            supersetID = pair
        )
        val pull = PlannedLift(
            Exercise.pullUp,
            listOf(SetTarget(0.0, 8), SetTarget(0.0, 8)),
            supersetID = pair
        )
        var log = startedLog(listOf(press, pull))
        val id = log.active!!.id
        log = log.record(log.active!!.next!!, 45.0, 10, null, start)
        val warmup = log.active!!.completed.last()
        log = log.correctLastSet(id, warmup, 55.0, 8, null)
        assertEquals(SetTarget(55.0, 8, isWarmup = true), log.active!!.completed.last().actual)
        assertTrue(log.active!!.workingSets.isEmpty())
        assertEquals(press.sets[1], log.active!!.next!!.target)

        // Wrong workout ID, invalid load/reps/effort, stale snapshot, finished session all rejected
        assertThrowsTrainingError(TrainingError.staleSet) {
            log.correctLastSet(UUID.randomUUID(), log.active!!.completed.last(), 55.0, 8, 2)
        }
        assertThrowsTrainingError(TrainingError.invalidLoad) {
            log.correctLastSet(id, log.active!!.completed.last(), 47.0, 8, null)
        }
        assertThrowsTrainingError(TrainingError.invalidReps) {
            log.correctLastSet(id, log.active!!.completed.last(), 55.0, 0, null)
        }
        assertThrowsTrainingError(TrainingError.invalidEffort) {
            log.correctLastSet(id, log.active!!.completed.last(), 55.0, 8, 5)
        }
        // Stale original warmup snapshot rejected
        assertThrowsTrainingError(TrainingError.staleSet) {
            log.correctLastSet(id, warmup, 45.0, 10, null)
        }

        val finished = log.end(start.plusSeconds(300))
        assertThrowsTrainingError(TrainingError.staleSet) {
            finished.correctLastSet(id, finished.history.first().completed.last(), 55.0, 8, null)
        }
    }

    @Test
    fun adjustRestSkipRestFifteenMinuteCapAndExpiryBehavior() {
        var log = startedLog(
            listOf(PlannedLift(Exercise.pushUp, List(4) { SetTarget(0.0, 10) })),
            gym = bwLB,
            split = Split.push
        )
        log = log.record(log.active!!.next!!, 0.0, 10, 2, start)
        val initialUntil = log.active!!.restUntil!!
        val initialStart = log.active!!.restStartedAt!!

        // delta 0 is no-op
        assertEquals(initialUntil, log.adjustRest(0, start).active!!.restUntil)
        // +15s extends restUntil and keeps original restStartedAt
        log = log.adjustRest(TrainingSession.restAdjustmentStep, start)
        assertEquals(initialUntil.plusSeconds(15), log.active!!.restUntil)
        assertEquals(initialStart, log.active!!.restStartedAt)
        // Clamp at 15-minute maximum from `at`
        log = log.adjustRest(3_600, start)
        assertEquals(start.plusSeconds(TrainingSession.maximumRestDurationSeconds), log.active!!.restUntil)
        // Subtracting past zero clears rest completely
        log = log.adjustRest(-3_600, start)
        assertNull(log.active!!.restUntil)
        assertNull(log.active!!.restStartedAt)

        // Expired rest cannot be restarted by +15s or -15s
        for (delta in listOf(15, -15)) {
            log = log.record(log.active!!.next!!, 0.0, 10, 2, start)
            val expired = log.active!!.restUntil!!.plusSeconds(5)
            log = log.adjustRest(delta, expired)
            assertNull(log.active!!.restUntil)
            assertNull(log.active!!.restStartedAt)
        }
    }

    @Test
    fun swappingPreservesLoggedSetsRestAndUpcomingOrder() {
        val push = PlannedLift(Exercise.pushUp, List(3) { SetTarget(0.0, 10) })
        val squat = push.copy(exercise = Exercise.squat)
        val lunge = push.copy(exercise = Exercise.lunge)
        val log = startedLog(listOf(push, squat), gym = bwLB)
        val initial = log.active!!
        assertEquals(listOf(lunge, squat), initial.swappingLift(Exercise.pushUp, lunge).plan.lifts)
        val current = log.record(initial.next!!, 0.0, 10, 2, start).active!!
        val prepared = current.preparingNext(current.next!!, 0.0, 8)
        val swapped = prepared.swappingLift(Exercise.pushUp, lunge)
        assertEquals(current.completed, swapped.completed)
        assertEquals(current.restUntil, swapped.restUntil)
        assertEquals(listOf(push.copy(sets = push.sets.take(1)), lunge, squat), swapped.plan.lifts)
        assertEquals(Exercise.lunge, swapped.next!!.exercise)
        assertEquals(10, swapped.next!!.target.reps)
        assertEquals(prepared.next, prepared.swappingLift(Exercise.squat, lunge).next)
        assertThrowsTrainingError(TrainingError.staleSet) { swapped.swappingLift(Exercise.pushUp, squat) }
        assertThrowsTrainingError(TrainingError.unsupported) { current.swappingLift(Exercise.pushUp, squat) }
        val pair = log.toggleActiveSuperset(0)
        val started = pair.record(pair.active!!.next!!, 0.0, 10, 2, start).active!!
        assertThrowsTrainingError(TrainingError.staleSet) { started.swappingLift(Exercise.squat, lunge) }
    }

    @Test
    fun activePlanAddRemoveMoveAndToggleSupersetInvariants() {
        val lifts = listOf(
            PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10))),
            PlannedLift(Exercise.squat, listOf(SetTarget(0.0, 10))),
            PlannedLift(Exercise.lunge, listOf(SetTarget(0.0, 10))),
            PlannedLift(Exercise.calfRaise, listOf(SetTarget(0.0, 10)))
        )
        var log = startedLog(lifts, gym = bwLB)

        // Log lift 0 so index 0 is locked
        log = log.record(log.active!!.next!!, 0.0, 10, 2, start)
        assertEquals(1, log.active!!.firstUnstartedLiftIndex)
        assertThrowsTrainingError(TrainingError.staleSet) { log.moveActiveLift(0, 1) }
        assertThrowsTrainingError(TrainingError.staleSet) { log.moveActiveLift(2, 0) }
        assertThrowsTrainingError(TrainingError.staleSet) { log.removeActiveLift(0) }

        // Pair lifts 1 & 2, then insert lift 3 between them -> superset cleared cleanly
        log = log.toggleActiveSuperset(1)
        assertEquals(2, log.active!!.plan.supersetPartner(1))
        log = log.moveActiveLift(3, 2)
        assertTrue(log.active!!.plan.hasValidSupersets)
        assertTrue(log.active!!.plan.lifts.all { it.supersetID == null })
        assertEquals(Exercise.calfRaise, log.active!!.plan.lifts[2].exercise)

        // Stale SetPosition after reorder is rejected
        val preMoveLog = startedLog(
            listOf(
                PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10))),
                PlannedLift(Exercise.squat, listOf(SetTarget(0.0, 12)))
            ),
            gym = bwLB
        )
        val stalePos = preMoveLog.active!!.next!!
        val movedLog = preMoveLog.moveActiveLift(1, 0)
        assertEquals(Exercise.squat, movedLog.active!!.next!!.exercise)
        assertThrowsTrainingError(TrainingError.staleSet) {
            movedLog.record(stalePos, 0.0, 10, 2, start.plusSeconds(30))
        }

        // Removing all upcoming lifts clears restUntil
        var trim = log
        while (trim.active!!.plan.lifts.size > 1) {
            trim = trim.removeActiveLift(trim.active!!.plan.lifts.lastIndex)
        }
        assertNull(trim.active!!.next)
        assertNull(trim.active!!.restUntil)

        // Cannot remove last lift in single-lift session
        val single = startedLog(listOf(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10)))), gym = bwLB)
        assertThrowsTrainingError(TrainingError.staleSet) { single.removeActiveLift(0) }

        // Adding active lift validates duplicates, exclusions, equipment, and light day
        val excludedLog = single.setPreference(Preference.excluded, Exercise.gluteBridge)
        assertThrowsTrainingError(TrainingError.unsupported) {
            excludedLog.addActiveLift(PlannedLift(Exercise.gluteBridge, listOf(SetTarget(0.0, 10))))
        }
        assertThrowsTrainingError(TrainingError.unsupported) {
            excludedLog.addActiveLift(PlannedLift(Exercise.pushUp, listOf(SetTarget(0.0, 10))))
        }
        assertThrowsTrainingError(TrainingError.unsupported) {
            excludedLog.addActiveLift(PlannedLift(Exercise.benchPress, listOf(SetTarget(135.0, 5))))
        }
        val added = excludedLog.addActiveLift(PlannedLift(Exercise.squat, listOf(SetTarget(0.0, 12))))
        assertEquals(Exercise.squat, added.active!!.plan.lifts.last().exercise)
    }

    @Test
    fun crashPersistenceRoundtripAndFailedSaveRollback() {
        val dir = Files.createTempDirectory("hf-crash").toFile()
        try {
            val file = LocalLog(File(dir, "training.json"))
            assertNull(file.load().gym)

            val plan = Planner(fullLB, Split.push, 20, emptyMap(), emptyMap())
                .makePlan(listOf(Exercise.benchPress, Exercise.pushUp), mapOf(Exercise.benchPress to 185.0))
            var log = TrainingLog().saveGym(fullLB).begin(plan, start)

            for (index in 0 until 10) {
                val ts = start.plusSeconds(index * 181L)
                log = file.commit(log) { current ->
                    val next = current.active!!.next!!
                    val target = current.active!!.plan.lifts[next.lift].sets[next.set]
                    current.record(next, target.load, target.reps, 2, ts)
                }
                val restored = file.load()
                assertEquals(log, restored)
                assertEquals(index + 1, restored.active!!.completed.size)
                if (index == 0) assertEquals(start.plusSeconds(30), restored.active!!.restUntil)
                if (index == 4) assertEquals(ts.plusSeconds(150), restored.active!!.restUntil)
                log = restored
            }
            assertNull(log.active!!.next)
            assertNull(log.active!!.restUntil)
            log = file.commit(log) { it.end(start.plusSeconds(1800)) }
            val finished = file.load()
            assertNull(finished.active)
            assertEquals(1, finished.history.size)
            assertEquals(6, finished.history[0].workingSets.size)

            // Failed commit on invalid log leaves disk and in-memory log unchanged
            val before = finished
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                file.commit(before) { it.copy(weeklyGoal = it.weeklyGoal + (TrainingGroup.pull to 0)) }
            }
            assertEquals(before, file.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertThrowsTrainingError(expected: TrainingError, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected TrainingError.$expected but succeeded")
        } catch (e: TrainingException) {
            assertEquals(expected, e.error)
        }
    }
}
