package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class StrengthAndWeightSuggestionTests {

    private val base = Instant.ofEpochSecond(1_765_000_000)

    private fun makeFullGym(unit: WeightUnit = WeightUnit.lb): Gym {
        val gym = Gym(name = "Full ${unit.rawValue}", equipment = Equipment.entries.toSet(), unit = unit)
        return if (unit == WeightUnit.lb) {
            gym
                .withInventory(LoadRange(45.0, 5.0, 600.0), Equipment.barbell)
                .withInventory(LoadRange(5.0, 5.0, 120.0), Equipment.dumbbells)
                .withInventory(LoadRange(20.0, 10.0, 600.0), Equipment.legPressMachine)
                .withInventory(LoadRange(10.0, 10.0, 300.0), Equipment.latPulldownMachine)
                .withInventory(LoadRange(10.0, 10.0, 300.0), Equipment.chestPressMachine)
                .withInventory(LoadRange(10.0, 5.0, 200.0), Equipment.lowCable)
        } else {
            gym
                .withInventory(LoadRange(20.0, 2.5, 300.0), Equipment.barbell)
                .withInventory(LoadRange(2.0, 2.0, 60.0), Equipment.dumbbells)
        }
    }

    private fun logLift(
        log: TrainingLog,
        lift: Exercise,
        load: Double,
        at: Instant = base,
        extra: Int = 0,
        effort: Int? = null,
        limit: Int = Int.MAX_VALUE,
        light: Boolean = false
    ): TrainingLog {
        val gym = log.gym ?: log.gyms[0]
        var next = log.saveGym(gym)
        val planner = Planner(gym, if (light) Split.light else Split.full, 30, emptyMap(), emptyMap())
        val plan = planner.makePlan(listOf(lift), mapOf(lift to load))
        next = next.begin(plan, at)
        while (next.active != null && next.active!!.next != null && next.active!!.completed.size < limit) {
            val pos = next.active!!.next!!
            val set = plan.lifts[0].sets[pos.set]
            next = next.record(
                pos,
                set.load,
                set.reps + if (set.isWarmup) 0 else extra,
                if (set.isWarmup) null else effort,
                at
            )
        }
        return next.end(at)
    }

    @Test
    fun strengthProfileNormalizationValidationAndUnder18Guard() {
        val raw = StrengthProfile(
            experience = StrengthProfile.Experience.experienced,
            age = StrengthProfile.AgeBand.young,
            preferredName = "  Test User  "
        )
        assertEquals("Test User", raw.normalized.preferredName)
        assertTrue(raw.normalized.isValid)
        assertNull(StrengthProfile(preferredName = "   ").normalized.preferredName)
        assertFalse(StrengthProfile(preferredName = " Test ").isValid) // unnormalized leading/trailing space
        assertFalse(StrengthProfile(preferredName = "a".repeat(StrengthProfile.nameLimit + 1)).isValid)
        assertFalse(StrengthProfile(preferredName = "A\nB").isValid)
        assertFalse(StrengthProfile(preferredName = "A\tB").isValid)

        // Unweighted reference rejected; invalid reference load/reps/decimals rejected
        assertFalse(
            StrengthProfile(
                references = mapOf(Exercise.pushUp to StrengthReference(30.0, WeightUnit.lb, 5))
            ).isValid
        )
        assertFalse(StrengthReference(0.0, WeightUnit.lb, 5).isValid)
        assertFalse(StrengthReference(100.0, WeightUnit.lb, 0).isValid)
        assertFalse(StrengthReference(100.125, WeightUnit.lb, 5).isValid)
        assertFalse(StrengthReference(Double.NaN, WeightUnit.lb, 5).isValid)
        assertTrue(StrengthReference(135.25, WeightUnit.lb, 5).isValid)

        // Under-18 guard: blocks firstTrial, blocks benchmark transfers, blocks progression, allows direct reference
        val gym = makeFullGym(WeightUnit.lb)
        val benchRef = StrengthReference(185.0, WeightUnit.lb, 5)
        var youth = TrainingLog().saveGym(gym).copy(
            strengthProfile = StrengthProfile(
                experience = StrengthProfile.Experience.experienced,
                age = StrengthProfile.AgeBand.under18,
                references = mapOf(Exercise.benchPress to benchRef)
            )
        )
        assertNull(youth.strengthProfile!!.firstTrial(Exercise.benchPress, WeightUnit.lb))
        assertNull(youth.suggestion(Exercise.legPress, gym, at = base))
        assertNull(youth.suggestion(Exercise.floorPress, gym, at = base))
        // Direct reference is still honored
        val direct = youth.suggestion(Exercise.benchPress, gym, at = base)
        assertEquals(WeightSuggestion.Basis.Reference(benchRef), direct?.basis)
        assertEquals(185.0, direct?.load)

        // Under-18 cannot auto-progress after 2 comfortable sessions
        youth = logLift(youth, Exercise.benchPress, 185.0, at = base.minusSeconds(2 * 86_400), effort = 4)
        youth = logLift(youth, Exercise.benchPress, 185.0, at = base.minusSeconds(86_400), effort = 4)
        val held = youth.suggestion(Exercise.benchPress, gym, at = base)
        assertEquals(185.0, held?.load)
        assertEquals(WeightSuggestion.Change.repeatLoad, held?.change)
    }

    @Test
    fun profileStarterEstimatesAcrossAllExperiencesAgesSexesAndUnits() {
        val gym = Gym.starters[0]
        var log = TrainingLog()
        assertEquals(WeightSuggestion.Basis.Starter, log.suggestion(Exercise.benchPress, gym)?.basis)
        assertEquals(45.0, log.suggestion(Exercise.benchPress, gym)?.load)
        assertNull(log.suggestion(Exercise.pushUp, gym))
        assertNull(log.suggestion(Exercise.benchPress, log.gyms[1]))

        log = log.copy(strengthProfile = StrengthProfile(StrengthProfile.Experience.regular, StrengthProfile.AgeBand.young, StrengthProfile.Sex.male))
        assertEquals(70.0, log.suggestion(Exercise.benchPress, gym)?.load)
        log = log.copy(strengthProfile = log.strengthProfile!!.copy(sex = StrengthProfile.Sex.female))
        assertEquals(60.0, log.suggestion(Exercise.benchPress, gym)?.load)
        log = log.copy(strengthProfile = log.strengthProfile!!.copy(age = StrengthProfile.AgeBand.older))
        assertEquals(45.0, log.suggestion(Exercise.benchPress, gym)?.load)
        log = log.copy(strengthProfile = log.strengthProfile!!.copy(experience = StrengthProfile.Experience.new))
        val below = log.suggestion(Exercise.benchPress, gym)!!
        assertNull(below.load)
        assertEquals(WeightSuggestion.Basis.Profile, below.basis)

        for (unit in WeightUnit.entries) {
            val full = Gym("All", Equipment.entries.toSet(), unit)
            for (exp in StrengthProfile.Experience.entries) {
                for (age in StrengthProfile.AgeBand.entries.filter { it != StrengthProfile.AgeBand.under18 }) {
                    for (sex in StrengthProfile.Sex.entries) {
                        val pLog = TrainingLog().copy(strengthProfile = StrengthProfile(exp, age, sex))
                        for (lift in Exercise.entries) {
                            val s = pLog.suggestion(lift, full, at = base)
                            val range = full.range(lift)
                            if (range != null) {
                                assertEquals(WeightSuggestion.Basis.Profile, s?.basis)
                                s?.load?.let { assertTrue(range.contains(it)) }
                            } else {
                                assertNull(s)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun benchmarkFormulasBlendingFallbacksAndSmallJointCeilings() {
        val familiar = mapOf(
            Exercise.benchPress to StrengthReference(225.0, WeightUnit.lb, 5),
            Exercise.backSquat to StrengthReference(225.0, WeightUnit.lb, 5),
            Exercise.deadlift to StrengthReference(315.0, WeightUnit.lb, 5)
        )
        val lbGym = makeFullGym(WeightUnit.lb)
        val log = TrainingLog().saveGym(lbGym).copy(
            strengthProfile = StrengthProfile(StrengthProfile.Experience.experienced, references = familiar)
        )

        // Heavy loadable lifts exceed old trial caps cleanly
        assertTrue(log.suggestion(Exercise.legPress, lbGym, at = base)!!.load!! > 225.0)
        assertTrue(log.suggestion(Exercise.cableCurl, lbGym, at = base)!!.load!! > 30.0)
        assertTrue(log.suggestion(Exercise.latPulldown, lbGym, at = base)!!.load!! > 60.0)
        assertTrue(log.suggestion(Exercise.machineChestPress, lbGym, at = base)!!.load!! > 60.0)

        // Every weighted exercise is reachable in lb and kg with on-inventory loads
        for (unit in WeightUnit.entries) {
            val gym = makeFullGym(unit)
            for (lift in Exercise.entries) {
                val range = gym.range(lift)
                val est = log.suggestion(lift, gym, at = base)
                if (range == null) {
                    assertNull(est)
                } else {
                    assertNotNull("Missing estimate for $lift in $unit", est)
                    assertTrue(est!!.basis is WeightSuggestion.Basis.Reference || est.basis is WeightSuggestion.Basis.Related)
                    assertTrue(range.contains(est.load!!))
                }
            }
        }

        // Multi-benchmark blending lies between single-benchmark estimates
        val benchRef = StrengthReference(185.0, WeightUnit.lb, 5)
        val dlRef = StrengthReference(365.0, WeightUnit.lb, 5)
        val benchOnly = TrainingLog().saveGym(lbGym).copy(strengthProfile = StrengthProfile(references = mapOf(Exercise.benchPress to benchRef)))
        val dlOnly = TrainingLog().saveGym(lbGym).copy(strengthProfile = StrengthProfile(references = mapOf(Exercise.deadlift to dlRef)))
        val blended = TrainingLog().saveGym(lbGym).copy(strengthProfile = StrengthProfile(references = mapOf(Exercise.benchPress to benchRef, Exercise.deadlift to dlRef)))

        for (lift in listOf(Exercise.cableCurl, Exercise.barbellRow, Exercise.latPulldown)) {
            val b = benchOnly.suggestion(lift, lbGym, at = base)!!.load!!
            val d = dlOnly.suggestion(lift, lbGym, at = base)!!.load!!
            val both = blended.suggestion(lift, lbGym, at = base)!!.load!!
            assertTrue(both in minOf(b, d)..maxOf(b, d))
        }
        // Single-benchmark fallback from bench reaches lower body
        for (lift in listOf(Exercise.backSquat, Exercise.deadlift, Exercise.legPress)) {
            val s = benchOnly.suggestion(lift, lbGym, at = base)!!
            assertEquals(WeightSuggestion.Basis.Related(Exercise.benchPress, benchRef), s.basis)
            assertTrue(s.load!! > 0.0)
        }

        // Elite benchmarks respect small-joint biomechanical ceilings in lb and kg
        val eliteLB = TrainingLog().saveGym(lbGym).copy(
            strengthProfile = StrengthProfile(
                experience = StrengthProfile.Experience.experienced,
                references = mapOf(
                    Exercise.benchPress to StrengthReference(365.0, WeightUnit.lb, 5),
                    Exercise.backSquat to StrengthReference(495.0, WeightUnit.lb, 5),
                    Exercise.deadlift to StrengthReference(585.0, WeightUnit.lb, 5)
                )
            )
        )
        assertTrue(eliteLB.suggestion(Exercise.lateralRaise, lbGym, at = base)!!.load!! <= 30.0)
        assertTrue(eliteLB.suggestion(Exercise.reverseFly, lbGym, at = base)!!.load!! <= 25.0)
        assertTrue(eliteLB.suggestion(Exercise.tricepsKickback, lbGym, at = base)!!.load!! <= 30.0)
        assertTrue(eliteLB.suggestion(Exercise.chestFly, lbGym, at = base)!!.load!! <= 45.0)
        assertTrue(eliteLB.suggestion(Exercise.curl, lbGym, at = base)!!.load!! <= 55.0)
        assertTrue(eliteLB.suggestion(Exercise.hammerCurl, lbGym, at = base)!!.load!! <= 65.0)

        val kgGym = makeFullGym(WeightUnit.kg)
        val eliteKG = TrainingLog().saveGym(kgGym).copy(
            strengthProfile = StrengthProfile(
                experience = StrengthProfile.Experience.experienced,
                references = mapOf(
                    Exercise.benchPress to StrengthReference(165.0, WeightUnit.kg, 5),
                    Exercise.backSquat to StrengthReference(225.0, WeightUnit.kg, 5),
                    Exercise.deadlift to StrengthReference(265.0, WeightUnit.kg, 5)
                )
            )
        )
        assertTrue(eliteKG.suggestion(Exercise.lateralRaise, kgGym, at = base)!!.load!! <= 14.0)
        assertTrue(eliteKG.suggestion(Exercise.reverseFly, kgGym, at = base)!!.load!! <= 12.0)
        assertTrue(eliteKG.suggestion(Exercise.tricepsKickback, kgGym, at = base)!!.load!! <= 14.0)
        assertTrue(eliteKG.suggestion(Exercise.chestFly, kgGym, at = base)!!.load!! <= 20.0)
        assertTrue(eliteKG.suggestion(Exercise.curl, kgGym, at = base)!!.load!! <= 25.0)
        assertTrue(eliteKG.suggestion(Exercise.hammerCurl, kgGym, at = base)!!.load!! <= 30.0)
    }

    @Test
    fun fourTierHierarchyWarmupExclusionAndExcludedSourceFallback() {
        val gym = Gym.starters[0]
        val known = StrengthReference(185.0, WeightUnit.lb, 5)
        var log = TrainingLog().copy(
            strengthProfile = StrengthProfile(
                experience = StrengthProfile.Experience.new,
                age = StrengthProfile.AgeBand.older,
                sex = StrengthProfile.Sex.female,
                references = mapOf(Exercise.benchPress to known)
            )
        )

        // Warmup-only sets (limit = 3) never supersede profile reference
        log = logLift(log, Exercise.benchPress, 135.0, at = base, limit = 3)
        assertEquals(WeightSuggestion.Basis.Reference(known), log.suggestion(Exercise.benchPress, gym, at = base)?.basis)
        assertEquals(185.0, log.suggestion(Exercise.benchPress, gym, at = base)?.load)

        // Tier 3 Related derived from benchPress reference
        val rel = log.suggestion(Exercise.floorPress, gym, at = base)!!
        assertEquals(WeightSuggestion.Basis.Related(Exercise.benchPress, known), rel.basis)
        assertEquals(50.0, rel.load)

        // Tier 1 History supersedes Tier 2 Reference
        log = logLift(log, Exercise.benchPress, 135.0, at = base)
        val hist = log.suggestion(Exercise.benchPress, gym, at = base)!!
        assertEquals(WeightSuggestion.Basis.History(StrengthReference(135.0, WeightUnit.lb, 3), base), hist.basis)
        assertEquals(135.0, hist.load)

        // Excluding benchPress blocks both benchPress suggestion and benchPress as Related source -> Starter
        val stripped = log.copy(strengthProfile = null).setPreference(Preference.excluded, Exercise.benchPress)
        assertNull(stripped.suggestion(Exercise.benchPress, gym, at = base))
        assertEquals(WeightSuggestion.Basis.Starter, stripped.suggestion(Exercise.floorPress, gym, at = base)?.basis)
    }

    @Test
    fun detrainingEpleyShortSetZeroRirLightDayAndTenPercentCappedProgression() {
        val gym = Gym.starters[0]
        var log = TrainingLog()

        // 1 session comfortable -> repeatLoad; 2 sessions comfortable -> progress +5 lb
        log = logLift(log, Exercise.benchPress, 185.0, at = base, effort = 3)
        assertEquals(185.0, log.suggestion(Exercise.benchPress, gym, at = base)?.load)
        log = logLift(log, Exercise.benchPress, 185.0, at = base.plusSeconds(86_400), extra = 2)
        val prog = log.suggestion(Exercise.benchPress, gym, at = base.plusSeconds(2 * 86_400))!!
        assertEquals(190.0, prog.load)
        assertEquals(WeightSuggestion.Change.progress, prog.change)
        assertNull(prog.cappedStep)

        // 0-RIR -> -5% highEffort
        log = logLift(log, Exercise.benchPress, 185.0, at = base.plusSeconds(3 * 86_400), effort = 0)
        val hard = log.suggestion(Exercise.benchPress, gym, at = base.plusSeconds(4 * 86_400))!!
        assertEquals(175.0, hard.load)
        assertEquals(WeightSuggestion.Change.highEffort, hard.change)

        // 15 lb -> 20 lb is +33% (> 10% cap) -> repeats 15 lb with cappedStep = 20.0
        repeat(2) { i ->
            log = logLift(log, Exercise.curl, 15.0, at = base.plusSeconds(i * 86_400L), effort = 4)
        }
        val capped = log.suggestion(Exercise.curl, gym, at = base.plusSeconds(2 * 86_400))!!
        assertEquals(15.0, capped.load)
        assertEquals(WeightSuggestion.Change.repeatLoad, capped.change)
        assertEquals(20.0, capped.cappedStep)

        // 8-week (> 56 day) detraining -> -10% returning
        repeat(2) { i ->
            log = logLift(log, Exercise.backSquat, 95.0, at = base.plusSeconds(i * 86_400L), effort = 4, limit = 6)
        }
        assertEquals(85.0, log.suggestion(Exercise.backSquat, gym, at = base.plusSeconds(2 * 86_400))?.load)
        val returning = log.suggestion(Exercise.backSquat, gym, at = base.plusSeconds(60 * 86_400))!!
        assertEquals(WeightSuggestion.Change.returning, returning.change)
        assertEquals(75.0, returning.load)

        // Epley short-set reduction: 1-rep 40 lb reference for 10-rep curl -> 30 lb missedReps
        val shortLog = TrainingLog().copy(
            strengthProfile = StrengthProfile(references = mapOf(Exercise.curl to StrengthReference(40.0, WeightUnit.lb, 1)))
        )
        val shortSugg = shortLog.suggestion(Exercise.curl, gym, at = base)!!
        assertEquals(30.0, shortSugg.load)
        assertTrue(shortSugg.roundedDown)
        assertEquals(WeightSuggestion.Change.missedReps, shortSugg.change)

        // Light day -25% does not compound across consecutive light sessions
        var lightLog = TrainingLog()
        lightLog = logLift(lightLog, Exercise.gobletSquat, 40.0, at = base)
        assertEquals(30.0, lightLog.suggestion(Exercise.gobletSquat, gym, light = true, at = base)?.load)
        lightLog = logLift(lightLog, Exercise.gobletSquat, 30.0, at = base.plusSeconds(86_400), light = true)
        assertEquals(30.0, lightLog.suggestion(Exercise.gobletSquat, gym, light = true, at = base.plusSeconds(2 * 86_400))?.load)
        val highMinMetric = Gym("Hotel", setOf(Equipment.dumbbells), WeightUnit.kg).withInventory(LoadRange(15.0, 2.5, 30.0), Equipment.dumbbells)
        assertNull(lightLog.suggestion(Exercise.gobletSquat, highMinMetric, at = base.plusSeconds(2 * 86_400))?.load)
    }

    @Test
    fun localReviewSorenessAndEffortVetoProgressionAndAddedWeightProgression() {
        val dbGym = Gym("Dumbbells", setOf(Equipment.dumbbells))
            .withInventory(LoadRange(10.0, 5.0, 80.0), Equipment.dumbbells)
        var log = TrainingLog().saveGym(dbGym).setGoal(TrainingGoal.strength)

        fun completeFloorPress(offsetSeconds: Long) {
            val lift = PlannedLift.build(
                Exercise.floorPress, dbGym, 50.0, false,
                scheme = log.loadingScheme(Exercise.floorPress), goal = log.effectiveGoal
            )
            val startAt = base.plusSeconds(offsetSeconds)
            log = log.begin(WorkoutPlan(dbGym, Split.push, 20, listOf(lift)), startAt)
            while (log.active?.next != null) {
                val pos = log.active!!.next!!
                val t = lift.sets[pos.set]
                log = log.record(pos, t.load, t.reps, 3, startAt.plusSeconds(60))
            }
            log = log.end(startAt.plusSeconds(100))
        }

        completeFloorPress(-100_000)
        completeFloorPress(-80_000)
        assertEquals(55.0, log.suggestion(Exercise.floorPress, dbGym, at = base)?.load)

        // Switching to Balanced (10-rep target) turns 6-rep history into missedReps deload (45)
        log = log.setGoal(TrainingGoal.balanced)
        val corrected = log.suggestion(Exercise.floorPress, dbGym, at = base)!!
        assertEquals(45.0, corrected.load)
        assertEquals(WeightSuggestion.Change.missedReps, corrected.change)

        completeFloorPress(-60_000)
        assertEquals(50.0, log.suggestion(Exercise.floorPress, dbGym, at = base)?.load)
        completeFloorPress(-30_000)
        assertEquals(55.0, log.suggestion(Exercise.floorPress, dbGym, at = base)?.load)

        // Effort >= 9 or chest soreness vetoes progression; calves soreness does NOT veto chest
        val sessionId = log.history.first().id
        log = log.setReview(WorkoutReview(effort = 9), sessionId)
        assertEquals(50.0, log.suggestion(Exercise.floorPress, dbGym, at = base)?.load)
        log = log.setReview(WorkoutReview(feelings = mapOf(Muscle.chest to WorkoutReview.Feeling.sore)), sessionId)
        assertEquals(50.0, log.suggestion(Exercise.floorPress, dbGym, at = base)?.load)
        log = log.setReview(WorkoutReview(feelings = mapOf(Muscle.calves to WorkoutReview.Feeling.sore)), sessionId)
        assertEquals(55.0, log.suggestion(Exercise.floorPress, dbGym, at = base)?.load)

        // Added-weight dip progression and bodyweight reset
        val bars = Gym("Parallel bars", setOf(Equipment.dipBar))
        var dipLog = TrainingLog().saveGym(bars)
        for ((index, weight) in listOf(25.0, 25.0, 0.0).withIndex()) {
            val whenAt = base.plusSeconds((index - 3) * 86_400L)
            val lift = PlannedLift.build(Exercise.chestDip, bars, weight, false)
            dipLog = dipLog.begin(WorkoutPlan(bars, Split.full, 30, listOf(lift)), whenAt)
            while (dipLog.active?.next != null) {
                val pos = dipLog.active!!.next!!
                dipLog = dipLog.record(pos, weight, lift.sets[pos.set].reps, 3, whenAt.plusSeconds((pos.set + 1) * 60L))
            }
            dipLog = dipLog.end(whenAt.plusSeconds(300))
            val sugg = dipLog.suggestion(Exercise.chestDip, bars, at = base)
            when (index) {
                0 -> assertEquals(25.0, sugg?.load)
                1 -> {
                    assertEquals(27.5, sugg?.load)
                    assertEquals(WeightSuggestion.Change.progress, sugg?.change)
                }
                2 -> assertNull(sugg) // bodyweight reset
            }
            assertNull(dipLog.suggestion(Exercise.tricepsDip, bars, at = base))
        }
    }

    @Test
    fun mixedLoadDoubleProgressionBlockedAndLowInventorySnapping() {
        val barGym = Gym("Barbell", setOf(Equipment.barbell, Equipment.rack, Equipment.bench))
            .withInventory(LoadRange(45.0, 5.0, 225.0), Equipment.barbell)
        var dpLog = TrainingLog().saveGym(barGym).setLoadingScheme(LoadingScheme.doubleProgression, Exercise.benchPress)
        val mixedSets = listOf(SetTarget(100.0, 8), SetTarget(75.0, 8), SetTarget(75.0, 8))
        val mixedPlan = WorkoutPlan(barGym, Split.push, 30, listOf(PlannedLift(Exercise.benchPress, mixedSets)), isReplay = true)
        for (offset in listOf(-7200L, -3600L)) {
            dpLog = dpLog.begin(mixedPlan, base.plusSeconds(offset))
            while (dpLog.active?.next != null) {
                val pos = dpLog.active!!.next!!
                val t = mixedPlan.lifts[pos.lift].sets[pos.set]
                dpLog = dpLog.record(pos, t.load, t.reps, 2, base.plusSeconds(offset + 60))
            }
            dpLog = dpLog.end(base.plusSeconds(offset + 300))
        }
        val mixedSugg = dpLog.suggestion(Exercise.benchPress, barGym, at = base)!!
        assertEquals(WeightSuggestion.Change.repeatLoad, mixedSugg.change)
        assertEquals(100.0, mixedSugg.load)

        // Low inventory accounts for all reps at snapped top load
        val sparse = Gym.starters[0].withInventory(LoadRange.exact(listOf(45.0, 50.0, 55.0))!!, Equipment.barbell)
        var sparseLog = TrainingLog().saveGym(sparse)
        for ((load, reps, expected) in listOf(
            Triple(45.0, 3, null),
            Triple(45.0, 6, 45.0),
            Triple(55.0, 3, 45.0),
            Triple(55.0, 5, 55.0)
        )) {
            sparseLog = sparseLog.copy(
                strengthProfile = StrengthProfile(references = mapOf(Exercise.benchPress to StrengthReference(load, WeightUnit.lb, reps)))
            )
            assertEquals("For $load x $reps", expected, sparseLog.suggestion(Exercise.benchPress, sparse, at = base)?.load)
        }
    }
}
