package app.hearthfit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PlannerAndLoadingSchemeTests {

    private val fullLB = Gym(name = "Full LB", equipment = Equipment.entries.toSet(), unit = WeightUnit.lb)
    private val fullKG = Gym(name = "Full KG", equipment = Equipment.entries.toSet(), unit = WeightUnit.kg)

    @Test
    fun catalogIntegrityAllHundredExercisesTiersAndDefaultSchemes() {
        assertEquals(100, Exercise.entries.size)
        val heavy = Exercise.entries.filter { it.heavy }
        assertEquals(9, heavy.size)
        val core = Exercise.entries.filter { it.isCore }
        assertEquals(14, core.size)

        for (exercise in Exercise.entries) {
            assertTrue(exercise.title.isNotBlank())
            assertTrue(exercise.equipmentLabel.isNotBlank())
            assertTrue(exercise.weightInstructions.isNotBlank())
            assertEquals(exercise.heavy, exercise.tier == ExerciseTier.heavyCompound)
            assertEquals(
                if (exercise.heavy) LoadingScheme.rampPyramid else LoadingScheme.straight,
                exercise.defaultScheme
            )

            // Balanced / Strength / Hypertrophy default schemes
            val expectedBalanced = if (exercise.heavy) LoadingScheme.rampPyramid else LoadingScheme.straight
            assertEquals(expectedBalanced, exercise.defaultScheme(TrainingGoal.balanced))
            assertEquals(LoadingScheme.doubleProgression, exercise.defaultScheme(TrainingGoal.hypertrophy))

            val expectedStrength = when {
                exercise.isCore -> LoadingScheme.straight
                Equipment.dumbbells in exercise.gear -> LoadingScheme.straight
                exercise.tier == ExerciseTier.heavyCompound -> LoadingScheme.rampPyramid
                exercise.tier == ExerciseTier.secondaryCompound -> LoadingScheme.topSetBackOff
                else -> LoadingScheme.straight
            }
            assertEquals(expectedStrength, exercise.defaultScheme(TrainingGoal.strength))

            // Weighted exercises have trial weights in both lb and kg; unweighted do not
            val weighted = exercise.gear.any { it.isWeighted }
            assertEquals(weighted, exercise.trialWeight(WeightUnit.lb) != null)
            assertEquals(weighted, exercise.trialWeight(WeightUnit.kg) != null)

            // Search matches title, muscle, equipmentLabel, and every gear label
            assertTrue(exercise.matchesLibrarySearch(exercise.title))
            assertTrue(exercise.matchesLibrarySearch(exercise.muscle.rawValue))
            assertTrue(exercise.matchesLibrarySearch(exercise.equipmentLabel))
            for (gear in exercise.gear) {
                assertTrue(exercise.matchesLibrarySearch(gear.label))
            }
        }

        // Spot check tiers & search edge cases
        assertEquals(ExerciseTier.heavyCompound, Exercise.benchPress.tier)
        assertEquals(ExerciseTier.heavyCompound, Exercise.backSquat.tier)
        assertEquals(ExerciseTier.heavyCompound, Exercise.deadlift.tier)
        assertEquals(ExerciseTier.secondaryCompound, Exercise.floorPress.tier)
        assertEquals(ExerciseTier.secondaryCompound, Exercise.legPress.tier)
        assertEquals(ExerciseTier.isolation, Exercise.curl.tier)
        assertEquals(LoadingScheme.topSetBackOff, Exercise.legPress.defaultScheme(TrainingGoal.strength))
        assertEquals(LoadingScheme.topSetBackOff, Exercise.machineChestPress.defaultScheme(TrainingGoal.strength))
        assertEquals(LoadingScheme.straight, Exercise.floorPress.defaultScheme(TrainingGoal.strength))

        assertTrue(Exercise.wallPushUp.matchesLibrarySearch(" Wall push up "))
        assertTrue(Exercise.pullUp.matchesLibrarySearch("PULLUP BAR"))
        assertTrue(Exercise.benchPress.matchesLibrarySearch("squat rack"))
        assertTrue(Exercise.benchPress.matchesLibrarySearch("rack"))
        assertFalse(Exercise.benchPress.matchesLibrarySearch("squat"))
        assertFalse(Exercise.pushUp.matchesLibrarySearch("flat bench"))
    }

    @Test
    fun plateAwareBarbellWarmupRampsInLbKgAndStrictPlates() {
        val squat205 = PlannedLift.build(Exercise.backSquat, fullLB, 205.0, false)
        assertEquals(listOf(45.0, 65.0, 95.0, 135.0), squat205.sets.filter { it.isWarmup }.map { it.load })
        assertEquals(listOf(10, 6, 4, 2), squat205.sets.filter { it.isWarmup }.map { it.reps })
        assertEquals(listOf(165.0, 185.0, 205.0), squat205.sets.filter { !it.isWarmup }.map { it.load })
        assertEquals(listOf(5, 4, 3), squat205.sets.filter { !it.isWarmup }.map { it.reps })

        val bench185 = PlannedLift.build(Exercise.benchPress, fullLB, 185.0, false)
        assertEquals(listOf(45.0, 65.0, 95.0, 135.0, 165.0, 175.0, 185.0), bench185.sets.map { it.load })
        assertEquals(listOf(10, 6, 4, 2, 5, 4, 3), bench185.sets.map { it.reps })

        assertEquals(
            listOf(185.0, 205.0, 225.0),
            PlannedLift.build(Exercise.backSquat, fullLB, 225.0, false).sets.filter { !it.isWarmup }.map { it.load }
        )
        assertEquals(
            listOf(275.0, 295.0, 315.0),
            PlannedLift.build(Exercise.backSquat, fullLB, 315.0, false).sets.filter { !it.isWarmup }.map { it.load }
        )
        assertEquals(
            listOf(115.0, 125.0, 135.0),
            PlannedLift.build(Exercise.benchPress, fullLB, 135.0, false).sets.filter { !it.isWarmup }.map { it.load }
        )
        assertEquals(
            listOf(75.0, 85.0, 95.0),
            PlannedLift.build(Exercise.overheadPress, fullLB, 95.0, false).sets.filter { !it.isWarmup }.map { it.load }
        )
        val press65 = PlannedLift.build(Exercise.overheadPress, fullLB, 65.0, false)
        assertEquals(listOf(60.0, 65.0, 65.0), press65.sets.filter { !it.isWarmup }.map { it.load })
        assertEquals(3, press65.warmups)

        // Metric ramps
        val squat100 = PlannedLift.build(Exercise.backSquat, fullKG, 100.0, false)
        assertEquals(listOf(80.0, 90.0, 100.0), squat100.sets.filter { !it.isWarmup }.map { it.load })
        assertEquals(4, squat100.warmups)
        assertTrue(squat100.sets.zipWithNext().all { (a, b) -> a.load < b.load })

        val bench60 = PlannedLift.build(Exercise.benchPress, fullKG, 60.0, false)
        assertEquals(listOf(50.0, 55.0, 60.0), bench60.sets.filter { !it.isWarmup }.map { it.load })

        // Empty bar gets 1 warm-up set at bar weight
        val emptyBar = PlannedLift.build(Exercise.benchPress, fullLB, 45.0, false)
        assertEquals(1, emptyBar.warmups)
        assertEquals(SetTarget(45.0, 6, isWarmup = true), emptyBar.sets.first())

        // All 108 heavy combinations (9 heavy x 3 goals x 4 schemes) retain canonical ascending warmups
        var combos = 0
        for (ex in Exercise.entries.filter { it.heavy }) {
            for (goal in TrainingGoal.entries) {
                for (scheme in LoadingScheme.entries) {
                    val built = PlannedLift.build(ex, fullLB, 135.0, false, scheme = scheme, goal = goal)
                    assertTrue(built.hasCanonicalWarmups)
                    assertTrue(built.warmups >= 3)
                    val warmups = built.sets.filter { it.isWarmup }
                    assertTrue(warmups.zipWithNext().all { (a, b) -> a.load < b.load })
                    combos += 1
                }
            }
        }
        assertEquals(108, combos)

        // Strict explicit plates [45, 25, 10] exclude unbuildable warmups and ramps
        val noSmall = Gym(
            name = "No Small Plates",
            equipment = setOf(Equipment.barbell, Equipment.rack, Equipment.bench),
            unit = WeightUnit.lb
        ).copy(barPlates = Gym.normalizeBarPlates(listOf(45.0, 25.0, 10.0)))
        for (top in listOf(135.0, 115.0, 65.0)) {
            val built = PlannedLift.build(Exercise.backSquat, noSmall, top, false)
            assertTrue(built.sets.all { noSmall.platesPerSide(it.load) != null })
        }
        val s135 = PlannedLift.build(Exercise.backSquat, noSmall, 135.0, false)
        assertEquals(listOf(45.0, 65.0, 85.0), s135.sets.filter { it.isWarmup }.map { it.load })
        assertEquals(listOf(95.0, 115.0, 135.0), s135.sets.filter { !it.isWarmup }.map { it.load })

        // Same-top retarget repairs unbuildable warmup
        val badSeed = listOf(
            SetTarget(45.0, 10, isWarmup = true),
            SetTarget(90.0, 6, isWarmup = true),
            SetTarget(95.0, 5),
            SetTarget(115.0, 4),
            SetTarget(135.0, 3)
        )
        val repaired = PlannedLift.retarget(badSeed, Exercise.backSquat, 135.0, noSmall, LoadingScheme.rampPyramid)
        assertTrue(repaired.all { noSmall.platesPerSide(it.load) != null })
        assertEquals(listOf(45.0, 65.0, 85.0), repaired.filter { it.isWarmup }.map { it.load })
    }

    @Test
    fun dumbbellHeroWarmupsAndRetargetScaling() {
        val dbGym = Gym(name = "Home DB", equipment = setOf(Equipment.dumbbells), unit = WeightUnit.lb)
        val planner = Planner(dbGym, Split.push, 30, emptyMap(), emptyMap())
        val moves = planner.exercises()
        assertTrue(moves.first().isDumbbellHero)
        assertTrue(Planner.usesDumbbellHeroWarmup(moves[0], moves, Split.push))

        val built = PlannedLift.build(moves[0], dbGym, 40.0, false, goal = TrainingGoal.strength, heroWarmup = true)
        val warmups = built.sets.filter { it.isWarmup }
        val work = built.sets.filter { !it.isWarmup }
        assertEquals(listOf(SetTarget(25.0, 8, isWarmup = true)), warmups)
        assertEquals(3, work.size)
        assertTrue(work.all { it.load == 40.0 && it.reps == 6 })

        // Suppressed when barbell present, not Slot 1, or light day
        assertFalse(Planner.usesDumbbellHeroWarmup(Exercise.floorPress, listOf(Exercise.benchPress, Exercise.floorPress), Split.push))
        assertFalse(Planner.usesDumbbellHeroWarmup(Exercise.shoulderPress, listOf(Exercise.floorPress, Exercise.shoulderPress), Split.push))
        assertFalse(Planner.usesDumbbellHeroWarmup(Exercise.floorPress, listOf(Exercise.floorPress), Split.light))

        // At minimum dumbbell load, hero warmup is omitted
        val minBuilt = PlannedLift.build(Exercise.floorPress, dbGym, dbGym.dumbbell.minimum, false, heroWarmup = true)
        assertEquals(0, minBuilt.warmups)

        // Retarget scales single warmup at 0.65 ratio and drops at minimum
        val retargeted = PlannedLift.retarget(built.sets, moves[0], 50.0, dbGym)
        assertEquals(listOf(SetTarget(30.0, 8, isWarmup = true)), retargeted.filter { it.isWarmup })
        val retargetedMin = PlannedLift.retarget(built.sets, moves[0], dbGym.dumbbell.minimum, dbGym)
        assertTrue(retargetedMin.filter { it.isWarmup }.isEmpty())
    }

    @Test
    fun topSetBackOffAndAddedWeightLadders() {
        val lift = PlannedLift.build(Exercise.backSquat, fullLB, 225.0, false, scheme = LoadingScheme.topSetBackOff)
        val work = lift.sets.filter { !it.isWarmup }
        assertEquals(3, work.size)
        assertEquals(225.0, work[0].load, 1e-9)
        assertEquals(5, work[0].reps)
        assertTrue(work[1].load < 225.0 && work[1].load == work[2].load)
        assertEquals(8, work[1].reps)
        assertNotNull(fullLB.platesPerSide(work[1].load))

        // Retarget preserves top-set + back-off load drop
        val dbTB = PlannedLift.build(Exercise.floorPress, fullLB, 30.0, false, scheme = LoadingScheme.topSetBackOff)
        val retargeted = PlannedLift.retarget(dbTB.sets, Exercise.floorPress, 40.0, fullLB)
        assertEquals(40.0, retargeted[0].load, 1e-9)
        assertTrue(retargeted[1].load < 40.0 && retargeted[1].load == retargeted[2].load)

        // Added-weight bodyweight ladders
        val bwRamp = LoadingSchemeBuilder.workingSets(
            Exercise.pushUp, 15.0, null, LoadingScheme.rampPyramid, false, emptyList(), unit = WeightUnit.lb
        )
        assertEquals(listOf(10.0, 12.5, 15.0), bwRamp.map { it.load })
        assertEquals(listOf(10, 8, 6), bwRamp.map { it.reps })

        val bwTB = LoadingSchemeBuilder.workingSets(
            Exercise.pushUp, 15.0, null, LoadingScheme.topSetBackOff, false, emptyList(), unit = WeightUnit.lb
        )
        assertEquals(listOf(15.0, 12.5, 12.5), bwTB.map { it.load })
        assertEquals(listOf(6, 8, 8), bwTB.map { it.reps })

        // Resistance band stays reps-only
        val bandRamp = LoadingSchemeBuilder.workingSets(
            Exercise.bandCurl, 15.0, null, LoadingScheme.rampPyramid, false, emptyList(), unit = WeightUnit.lb
        )
        assertTrue(bandRamp.all { it.load == 0.0 })
    }

    @Test
    fun doubleProgressionAdvancesWithinRangeResetsOnLoadChangeAndHandlesCrossUnit() {
        val range = fullLB.dumbbell
        val baseTime = Instant.ofEpochSecond(1_765_000_000)

        fun completedSession(
            gym: Gym,
            ex: Exercise,
            prescribedLoad: Double,
            targetReps: Int,
            actualLoad: Double,
            actualReps: Int,
            setCount: Int = 3
        ): TrainingSession {
            val lift = PlannedLift(ex, List(3) { SetTarget(prescribedLoad, targetReps) })
            val plan = WorkoutPlan(gym, Split.pull, 30, listOf(lift), isReplay = true)
            var s = TrainingSession.create(plan, baseTime)
            repeat(setCount) {
                s = s.recording(s.next!!, actualLoad, actualReps, 2, baseTime.plusSeconds(60))
            }
            return s.finishing(baseTime.plusSeconds(300))
        }

        // No history -> starts at lowerBound (10 for isolation, 8 for secondary, 15 for core)
        assertEquals(
            listOf(10, 10, 10),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 20.0, range, LoadingScheme.doubleProgression, false, emptyList()).map { it.reps }
        )
        assertEquals(
            listOf(8, 8, 8),
            LoadingSchemeBuilder.workingSets(Exercise.pushUp, 0.0, null, LoadingScheme.doubleProgression, false, emptyList()).map { it.reps }
        )
        assertEquals(
            listOf(15, 15, 15),
            LoadingSchemeBuilder.workingSets(Exercise.crunch, 0.0, null, LoadingScheme.doubleProgression, false, emptyList()).map { it.reps }
        )

        // Met target 10 -> advances to 11
        val s10 = completedSession(fullLB, Exercise.curl, 20.0, 10, 20.0, 10)
        assertEquals(
            listOf(11, 11, 11),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 20.0, range, LoadingScheme.doubleProgression, false, listOf(s10)).map { it.reps }
        )

        // Upper bound 15 at same load -> holds 15
        val s15 = completedSession(fullLB, Exercise.curl, 20.0, 15, 20.0, 15)
        assertEquals(
            listOf(15, 15, 15),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 20.0, range, LoadingScheme.doubleProgression, false, listOf(s15)).map { it.reps }
        )

        // Load increased (20 -> 25) -> resets to 10
        assertEquals(
            listOf(10, 10, 10),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 25.0, range, LoadingScheme.doubleProgression, false, listOf(s15)).map { it.reps }
        )

        // Missed target 12 with 11 -> holds 12
        val missed = completedSession(fullLB, Exercise.curl, 20.0, 12, 20.0, 11)
        assertEquals(
            listOf(12, 12, 12),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 20.0, range, LoadingScheme.doubleProgression, false, listOf(missed)).map { it.reps }
        )

        // Raised load full sets (15x10 -> 50x12) -> 13; partial 1 set -> 12
        val raisedFull = completedSession(fullLB, Exercise.curl, 15.0, 10, 50.0, 12, setCount = 3)
        assertEquals(
            listOf(13, 13, 13),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 50.0, range, LoadingScheme.doubleProgression, false, listOf(raisedFull), unit = WeightUnit.lb).map { it.reps }
        )
        val raisedPartial = completedSession(fullLB, Exercise.curl, 15.0, 10, 50.0, 12, setCount = 1)
        assertEquals(
            listOf(12, 12, 12),
            LoadingSchemeBuilder.workingSets(Exercise.curl, 50.0, range, LoadingScheme.doubleProgression, false, listOf(raisedPartial), unit = WeightUnit.lb).map { it.reps }
        )

        // Cross-unit: 100 kg history is NOT 100 lb -> resets to lower bound 5
        val kgBench = completedSession(fullKG, Exercise.benchPress, 100.0, 7, 100.0, 7)
        val lbSets = LoadingSchemeBuilder.workingSets(
            Exercise.benchPress, 100.0, fullLB.bar, LoadingScheme.doubleProgression,
            false, listOf(kgBench), unit = WeightUnit.lb
        )
        assertEquals(listOf(5, 5, 5), lbSets.map { it.reps })
    }

    @Test
    fun carriedStraightRepsPersistenceDeloadGoalChangeBeforeFilterAndCoreGuard() {
        val t1 = Instant.ofEpochSecond(1_765_000_000)
        val t2 = t1.plusSeconds(2 * 86_400)
        val t3 = t2.plusSeconds(2 * 86_400)

        fun logStraight(
            log: TrainingLog,
            ex: Exercise,
            prescribed: List<SetTarget>,
            actualLoad: Double,
            actualReps: Int,
            at: Instant
        ): TrainingLog {
            val plan = WorkoutPlan(fullLB, Split.pull, 30, listOf(PlannedLift(ex, prescribed)), isReplay = true)
            var next = log.begin(plan, at)
            while (next.active?.next != null) {
                next = next.record(next.active!!.next!!, actualLoad, actualReps, 2, at)
            }
            return next.end(at)
        }

        var log = TrainingLog().saveGym(fullLB)
        // Workout 1: 15x10 prescribed -> user logs 50x12
        log = logStraight(log, Exercise.curl, List(3) { SetTarget(15.0, 10) }, 50.0, 12, t1)
        assertEquals(12, LoadingSchemeBuilder.carriedStraightReps(Exercise.curl, log.history))

        // Workout 2: user logs 50x12 verbatim -> streak keeps 12
        log = logStraight(log, Exercise.curl, List(3) { SetTarget(50.0, 12) }, 50.0, 12, t2)
        assertEquals(12, LoadingSchemeBuilder.carriedStraightReps(Exercise.curl, log.history))

        // Workout 3: missed reps (50x12 prescribed -> 50x9 logged) -> deload keeps target 12
        log = logStraight(log, Exercise.curl, List(3) { SetTarget(50.0, 12) }, 50.0, 9, t3)
        assertEquals(12, LoadingSchemeBuilder.carriedStraightReps(Exercise.curl, log.history))

        // before-timestamp filtering ignores newer override
        var timeLog = TrainingLog().saveGym(fullLB)
        timeLog = logStraight(timeLog, Exercise.curl, List(3) { SetTarget(30.0, 10) }, 30.0, 10, t1)
        timeLog = logStraight(timeLog, Exercise.curl, List(3) { SetTarget(30.0, 10) }, 50.0, 8, t2)
        assertNull(LoadingSchemeBuilder.carriedStraightReps(Exercise.curl, timeLog.history, before = t1.plusSeconds(86_400)))
        assertEquals(8, LoadingSchemeBuilder.carriedStraightReps(Exercise.curl, timeLog.history, before = t2))

        // Non-uniform scheme breaks prior streak
        val ramp = listOf(SetTarget(35.0, 10), SetTarget(40.0, 8), SetTarget(45.0, 6))
        val rampPlan = WorkoutPlan(fullLB, Split.pull, 30, listOf(PlannedLift(Exercise.curl, ramp)), isReplay = true)
        var broken = timeLog.begin(rampPlan, t3)
        for (target in ramp) {
            broken = broken.record(broken.active!!.next!!, target.load, target.reps, 2, t3)
        }
        broken = broken.end(t3)
        assertNull(LoadingSchemeBuilder.carriedStraightReps(Exercise.curl, broken.history))

        // Legacy weighted Core history does NOT leak into new bodyweight Core prescriptions
        var coreLog = TrainingLog().saveGym(fullLB)
        coreLog = logStraight(coreLog, Exercise.plankUpDown, List(3) { SetTarget(0.0, 10) }, 25.0, 8, t1)
        assertNull(LoadingSchemeBuilder.carriedStraightReps(Exercise.plankUpDown, coreLog.history))
        val balancedCore = PlannedLift.build(Exercise.plankUpDown, fullLB, null, false, history = coreLog.history, goal = TrainingGoal.balanced)
        assertEquals(listOf(20, 20, 20), balancedCore.sets.map { it.reps })
        assertTrue(balancedCore.sets.all { it.load == 0.0 })
    }

    @Test
    fun plannerRankingPreferencesRecoveryWeightReviewReplacementAndVariability() {
        // Preferences
        val prefPlanner = Planner(
            fullLB, Split.push, 30,
            preferences = mapOf(Exercise.benchPress to Preference.excluded, Exercise.closeGripPushUp to Preference.preferred),
            recovery = emptyMap()
        )
        assertEquals(Exercise.closeGripPushUp, prefPlanner.exercises().first())
        assertThrowsTrainingError(TrainingError.unsupported) {
            prefPlanner.makePlan(listOf(Exercise.benchPress), mapOf(Exercise.benchPress to 185.0))
        }
        assertThrowsTrainingError(TrainingError.unsupported) {
            prefPlanner.makePlan(listOf(Exercise.squat), emptyMap())
        }

        // Recovery shifts away from fatigued chest
        val fatigued = Planner(fullLB, Split.push, 20, emptyMap(), mapOf(Muscle.chest to 12))
        assertEquals(Muscle.shoulders, fatigued.exercises().first().muscle)

        // All excluded yields empty plan
        val allExcluded = Exercise.entries.associateWith { Preference.excluded }
        val emptyPlanner = Planner(fullLB, Split.legs, 45, allExcluded, emptyMap())
        assertTrue(emptyPlanner.exercises().isEmpty())
        assertThrowsTrainingError(TrainingError.emptyPlan) {
            emptyPlanner.makePlan(emptyList(), emptyMap())
        }

        // weightReviewReplacement avoids pullUp/dipBar suspension lifts while keeping manual replacements
        val reviewPlanner = Planner(fullLB, Split.full, 30, emptyMap(), emptyMap())
        val draft = listOf(Exercise.benchPress, Exercise.barbellRow)
        assertTrue(Exercise.chestDip in reviewPlanner.replacements(Exercise.benchPress, draft))
        assertTrue(Exercise.pullUp in reviewPlanner.replacements(Exercise.barbellRow, draft))
        assertEquals(Exercise.bandChestPress, reviewPlanner.weightReviewReplacement(Exercise.benchPress, draft))
        assertEquals(Exercise.pushUp, reviewPlanner.weightReviewReplacement(Exercise.benchPress, draft + Exercise.bandChestPress))
        assertEquals(Exercise.bandCurl, reviewPlanner.weightReviewReplacement(Exercise.curl, listOf(Exercise.curl)))

        // Variability low vs high reacts to recentCounts
        val recent = mapOf(Exercise.benchPress to 2, Exercise.floorPress to 2, Exercise.shoulderPress to 2)
        val low = Planner(fullLB, Split.push, 30, emptyMap(), emptyMap(), GenerationVariability.low, recent).exercises()
        val high = Planner(fullLB, Split.push, 30, emptyMap(), emptyMap(), GenerationVariability.high, recent).exercises()
        assertTrue(low != high)
        assertTrue(Exercise.floorPress in low)
    }

    @Test
    fun coreFinisherReservationAndRotationAcrossSplitsDurationsAndGoals() {
        val allCore = Exercise.entries.filter { it.isCore }
        assertEquals(14, allCore.size)

        // Matrix across every split x duration x goal
        for (split in Split.entries) {
            for (minutes in listOf(20, 30, 45, 60)) {
                val planner = Planner(fullLB, split, minutes, emptyMap(), emptyMap())
                val moves = planner.exercises()
                assertTrue(moves.isNotEmpty())
                val coreMoves = moves.filter { it.isCore }
                val expectsCore = !(split == Split.upper && minutes == 20 && moves.size == 2)
                if (expectsCore) {
                    assertEquals("Expected 1 core in $split $minutes", 1, coreMoves.size)
                    assertTrue("Expected core last in $split $minutes", moves.last().isCore)
                } else {
                    assertTrue(coreMoves.isEmpty())
                }
                val loads = moves.mapNotNull { m -> fullLB.range(m)?.let { m to it.minimum } }.toMap()
                for (goal in TrainingGoal.entries) {
                    val plan = planner.makePlan(moves, loads, goal = goal)
                    for (lift in plan.lifts.filter { it.exercise.isCore }) {
                        val work = lift.sets.filter { !it.isWarmup }
                        assertTrue(work.all { it.load == 0.0 })
                        val minReps = if (split == Split.light) 12 else 15
                        assertTrue(work.all { it.reps >= minReps })
                        assertEquals(WorkoutTiming.coreRest, plan.timing.rest(0, lift))
                    }
                }
            }
        }

        // recentCounts rotates across all 14 core finishers
        val recent = LinkedHashMap<Exercise, Int>()
        val picked = LinkedHashSet<Exercise>()
        repeat(allCore.size) {
            val planner = Planner(fullLB, Split.push, 30, emptyMap(), emptyMap(), recentCounts = recent)
            val last = planner.exercises().last()
            assertTrue(last.isCore)
            picked.add(last)
            recent[last] = (recent[last] ?: 0) + 1
        }
        assertEquals(allCore.toSet(), picked)

        // Excluding all core omits core cleanly
        val noCorePrefs = allCore.associateWith { Preference.excluded }
        val noCoreMoves = Planner(fullLB, Split.push, 30, noCorePrefs, emptyMap()).exercises()
        assertTrue(noCoreMoves.isNotEmpty() && noCoreMoves.none { it.isCore })

        // Preferred non-heavy lift on short Push still reserves Core finisher
        val shortPush = Planner(fullLB, Split.push, 20, mapOf(Exercise.shoulderPress to Preference.preferred), emptyMap()).exercises()
        assertEquals(Exercise.shoulderPress, shortPush.first())
        assertTrue(shortPush.last().isCore)

        // Bodyweight gym never duplicates core across any split/duration
        val bw = Gym.starters[2]
        for (split in Split.entries) {
            for (minutes in listOf(20, 30, 45, 60)) {
                val moves = Planner(bw, split, minutes, emptyMap(), emptyMap()).exercises()
                assertEquals(1, moves.count { it.isCore })
                assertTrue(moves.last().isCore)
            }
        }
    }

    @Test
    fun anchorHeavyBarbellFirstAndFeasibleGroupCoverage() {
        for (split in listOf(Split.push, Split.pull, Split.legs, Split.upper, Split.lower, Split.full, Split.fresh)) {
            val planner = Planner(
                fullLB, split, 30,
                preferences = mapOf(
                    Exercise.pushUp to Preference.preferred,
                    Exercise.curl to Preference.preferred,
                    Exercise.lunge to Preference.preferred
                ),
                recovery = mapOf(Muscle.chest to 30, Muscle.back to 30, Muscle.quads to 30, Muscle.shoulders to 95),
                anchorHeavyBarbellFirst = true
            )
            assertTrue("Expected heavy first for $split", planner.exercises().first().heavy)
        }

        // Barbell-only full body anchors heavy and covers feasible groups
        val barbellOnly = Gym(name = "Barbell Only", equipment = setOf(Equipment.barbell))
        val bbPlan = Planner(barbellOnly, Split.full, 30, emptyMap(), emptyMap(), anchorHeavyBarbellFirst = true).exercises()
        assertTrue(bbPlan.first() == Exercise.barbellRow || bbPlan.first() == Exercise.deadlift)
        val bbGroups = bbPlan.filter { !it.isCore }.map { it.muscle.group }.toSet()
        assertTrue(TrainingGroup.pull in bbGroups && TrainingGroup.legs in bbGroups)

        // Anchor off, pinned slot 0, light day, dumbbell-only
        assertEquals(
            Exercise.pushUp,
            Planner(fullLB, Split.push, 30, mapOf(Exercise.pushUp to Preference.preferred), emptyMap(), anchorHeavyBarbellFirst = false).exercises().first()
        )
        assertEquals(
            Exercise.pushUp,
            Planner(fullLB, Split.push, 30, emptyMap(), emptyMap(), anchorHeavyBarbellFirst = true).exercises(keeping = mapOf(0 to Exercise.pushUp)).first()
        )
        assertTrue(
            Planner(fullLB, Split.light, 30, emptyMap(), emptyMap(), anchorHeavyBarbellFirst = true).exercises().none { it.heavy }
        )

        // Upper 20m with pushUp pinned in Slot 2 -> Slot 1 picks barbellRow covering Pull + Push
        val upperPlan = Planner(fullLB, Split.upper, 20, emptyMap(), emptyMap(), anchorHeavyBarbellFirst = true)
            .exercises(keeping = mapOf(1 to Exercise.pushUp))
        assertEquals(Exercise.barbellRow, upperPlan.first())
        assertEquals(Exercise.pushUp, upperPlan[1])
    }

    @Test
    fun timingCapacityAndOnScreenBudgetExactMatch() {
        assertEquals(4, WorkoutTiming.capacity(20, heavy = 0, light = false))
        assertEquals(6, WorkoutTiming.capacity(30, heavy = 0, light = false))
        assertEquals(8, WorkoutTiming.capacity(45, heavy = 0, light = false))
        assertEquals(11, WorkoutTiming.capacity(60, heavy = 0, light = false))
        assertEquals(2, WorkoutTiming.capacity(20, heavy = 0, light = true))
        assertTrue(WorkoutTiming.capacity(30, heavy = 1, light = false) < 6)

        val now = Instant.ofEpochSecond(1_765_000_000)
        for (minutes in listOf(30, 45)) {
            val planner = Planner(fullLB, Split.full, minutes, emptyMap(), emptyMap())
            val moves = planner.exercises()
            assertEquals(if (minutes == 30) 5 else 8, moves.size)
            val loads = moves.mapNotNull { m -> fullLB.range(m)?.let { m to it.load(20) } }.toMap()
            val plan = planner.makePlan(moves, loads)

            var session = TrainingSession.create(plan, now)
            var elapsed = WorkoutTiming.changeover
            while (session.next != null) {
                val pos = session.next!!
                val set = plan.lifts[pos.lift].sets[pos.set]
                session = session.recording(pos, set.load, set.reps, null, now)
                val perRep = if (plan.lifts[pos.lift].exercise.isCore) WorkoutTiming.coreSecondsPerRep else WorkoutTiming.secondsPerRep
                elapsed += set.reps * perRep
                elapsed += session.restUntil?.secondsSince(now)?.toInt() ?: 0
            }
            assertNull(session.restUntil)
            assertEquals(plan.timing.seconds, elapsed)
            assertEquals(minutes, plan.timing.estimatedMinutes)
        }
    }

    @Test
    fun deterministicSweepAcrossEquipmentSplitsAndDurationsRespectsAllInvariants() {
        val allEq = Equipment.entries
        val allSplits = Split.entries
        val allEx = Exercise.entries
        val durations = listOf(20, 30, 45, 60)
        val steps = listOf(1.25, 2.5, 5.0, 10.0)

        for (i in 0 until 256) {
            val mask: Long = when (i) {
                0 -> 0L
                255 -> -1L
                else -> {
                    var z = i.toLong() + -7046029254386353131L
                    z = (z xor (z ushr 30)) * -4658895280553007687L
                    z = (z xor (z ushr 27)) * -7723592293110705685L
                    z xor (z ushr 31)
                }
            }
            val gear = allEq.filterIndexed { idx, _ -> (mask and (1L shl idx)) != 0L }.toSet()
            val unit = if (i % 3 == 0) WeightUnit.kg else WeightUnit.lb
            var gym = Gym(name = "Fixture $i", equipment = gear, unit = unit)
            gym = gym.copy(bar = gym.bar.copy(increment = steps[(i / 13) % 4]))
            val split = allSplits[(i / 8) % allSplits.size]
            val excluded = allEx[(i * 7) % allEx.size]
            val minutes = durations[(i / 64) % 4]

            val planner = Planner(
                gym, split, minutes,
                preferences = mapOf(excluded to Preference.excluded),
                recovery = mapOf(Muscle.chest to 20, Muscle.back to 83)
            )
            val moves = planner.exercises(variation = i)
            assertTrue(moves.isNotEmpty())
            assertEquals(moves.size, moves.toSet().size)
            assertTrue(moves.all { it != excluded && gym.supports(it) })
            assertTrue(moves.all { it.muscle.group in split.groups || it.isCore })

            val weights = LinkedHashMap<Exercise, Double>()
            for (move in moves) {
                val swaps = planner.replacements(move, moves)
                assertTrue(swaps.all { it !in moves && it != excluded && gym.supports(it) })
                gym.range(move)?.let { weights[move] = it.load(6 + i % 18) }
            }
            val plan = planner.makePlan(moves, weights)
            for (lift in plan.lifts) {
                gym.range(lift.exercise)?.let { range ->
                    val cap = weights[lift.exercise]!!
                    assertTrue(lift.sets.all { range.contains(it.load) && it.load <= cap + 1e-7 })
                }
                if (split == Split.light) {
                    assertEquals(2, lift.workingSets)
                    assertFalse(lift.exercise.heavy)
                }
                if (lift.exercise.heavy) {
                    assertTrue(lift.warmups >= 3)
                    assertTrue(lift.sets.zipWithNext().all { (a, b) -> a.load < b.load })
                }
            }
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
