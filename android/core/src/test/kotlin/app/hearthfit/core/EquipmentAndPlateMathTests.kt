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
import kotlin.math.abs

class EquipmentAndPlateMathTests {

    @Test
    fun allSixteenEquipmentTypesUnlockExactExercisesAndProperties() {
        assertEquals(16, Equipment.entries.size)
        assertEquals(100, Exercise.entries.size)

        val mappings: List<Pair<Equipment, Set<Exercise>>> = listOf(
            Equipment.dipBar to setOf(Exercise.chestDip, Exercise.tricepsDip),
            Equipment.kettlebell to setOf(
                Exercise.kettlebellSquat, Exercise.kettlebellDeadlift,
                Exercise.kettlebellSwing, Exercise.kettlebellPress, Exercise.kettlebellRow
            ),
            Equipment.resistanceBand to setOf(
                Exercise.bandPullApart, Exercise.bandCurl, Exercise.bandPallofPress,
                Exercise.bandChestPress, Exercise.bandSquat
            ),
            Equipment.lowCable to setOf(Exercise.cableCurl, Exercise.cableLateralRaise),
            Equipment.highCable to setOf(Exercise.cablePushdown, Exercise.facePull),
            Equipment.rowMachine to setOf(Exercise.seatedRow),
            Equipment.latPulldownMachine to setOf(Exercise.latPulldown),
            Equipment.chestPressMachine to setOf(Exercise.machineChestPress),
            Equipment.legCurlMachine to setOf(Exercise.legCurl),
            Equipment.legExtensionMachine to setOf(Exercise.legExtension),
            Equipment.legPressMachine to setOf(Exercise.legPress, Exercise.legPressCalfRaise)
        )

        val baseline = Exercise.entries.filter { it.gear.isEmpty() }.toSet()
        for ((item, moves) in mappings) {
            val gym = Gym(name = "Custom", equipment = setOf(item))
            val allowed = Exercise.entries.filter { gym.supports(it) }.toSet()
            assertEquals("Mismatch for $item", moves, allowed - baseline)

            val planner = Planner(gym, Split.full, 45, emptyMap(), emptyMap())
            assertTrue("Planner should use $item", planner.exercises().any { it in moves })
            for (lift in moves) {
                assertTrue(lift.equipmentLabel != "Bodyweight")
                assertEquals(item.isWeighted, gym.range(lift) != null)
                assertTrue(gym.supports(lift))
                assertFalse(Gym.starters[2].supports(lift))
            }
        }

        // Unweighted vs weighted flags across all 16 equipment types
        val unweighted = setOf(
            Equipment.bench, Equipment.rack, Equipment.pullUpBar, Equipment.dipBar, Equipment.resistanceBand
        )
        for (eq in Equipment.entries) {
            assertEquals(eq !in unweighted, eq.isWeighted)
            assertEquals(eq.isWeighted, eq.defaultRange(WeightUnit.lb) != null)
            assertEquals(eq.isWeighted, eq.defaultRange(WeightUnit.kg) != null)
            assertTrue(eq.label.isNotBlank())
        }

        // Every equipment type is referenced by at least one exercise, and each exercise has at most 1 weighted gear item.
        assertEquals(Equipment.entries.toSet(), Exercise.entries.flatMap { it.gear }.toSet())
        assertTrue(Exercise.entries.all { ex -> ex.gear.count { it.isWeighted } <= 1 })
    }

    @Test
    fun dipBarUnlocksDistinctPushOptionsWithoutChangingOldGyms() {
        val bars = Gym(name = "Parallel bars", equipment = setOf(Equipment.dipBar))
        val old = Gym(name = "Full gym", equipment = Equipment.entries.toSet() - Equipment.dipBar)
        val planner = Planner(bars, Split.push, 30, emptyMap(), emptyMap())

        assertEquals("Dip bar", bars.equipmentSummary)
        assertNull(bars.inventory(Equipment.dipBar))
        assertEquals(Exercise.chestDip, planner.exercises().first())
        assertEquals(1, planner.exercises().count { Equipment.dipBar in it.gear })
        assertTrue(Exercise.tricepsDip in planner.replacements(Exercise.chestDip, planner.exercises()))
        assertEquals(Muscle.chest, Exercise.chestDip.muscle)
        assertEquals(Muscle.triceps, Exercise.tricepsDip.muscle)

        val log = TrainingLog().saveGym(old)
        val restored = LocalLog.decode(LocalLog.encode(log))
        assertEquals(old, restored.gym)

        for (lift in listOf(Exercise.chestDip, Exercise.tricepsDip)) {
            assertFalse(old.supports(lift))
            assertTrue(Gym.starters[0].supports(lift))
            assertTrue(lift.matchesLibrarySearch("dips"))
            assertTrue(lift.matchesLibrarySearch("parallel bars"))
            assertEquals(ExerciseTier.secondaryCompound, lift.tier)
            assertEquals(TrainingGroup.push, lift.muscle.group)
            assertTrue(lift.allowsAddedWeight)
            assertEquals("Dip bar", lift.equipmentLabel)
            assertNull(lift.trialWeight(WeightUnit.lb))

            val built = PlannedLift.build(lift, bars, null, false)
            assertTrue(built.sets.all { it.load == 0.0 && !it.isWarmup })

            assertThrowsTrainingError(TrainingError.unsupported) {
                PlannedLift.build(lift, old, 0.0, false)
            }
            assertThrowsTrainingError(TrainingError.invalidLoad) {
                PlannedLift.build(lift, bars, 3.0, false)
            }

            val metric = Gym(name = "Dips", equipment = setOf(Equipment.dipBar), unit = WeightUnit.kg)
            assertTrue(metric.allowsLoad(1.25, lift))
            assertFalse(metric.allowsLoad(2.0, lift))
            assertFalse(lift in Planner(bars, Split.pull, 30, emptyMap(), emptyMap()).candidates)
        }
    }

    @Test
    fun loadRangeEvenExactValidationAndBounds() {
        // Even range
        val bar = LoadRange(minimum = 15.0, increment = 2.5, maximum = 24.0)
        assertTrue(bar.isValid)
        assertEquals(3, bar.lastIndex)
        assertEquals(22.5, bar.load(20), 1e-9)
        assertEquals(15.0, bar.load(-5), 1e-9)
        assertFalse(bar.contains(24.0))
        assertTrue(bar.contains(22.5))
        assertEquals(17.5, bar.next(15.0))
        assertNull(bar.next(22.5))
        assertNull(bar.next(16.0))
        assertFalse(bar.contains(Double.NaN))
        assertFalse(bar.contains(Double.POSITIVE_INFINITY))

        // Invalid even ranges
        assertFalse(LoadRange(minimum = 45.0, increment = 0.0, maximum = 225.0).isValid)
        assertFalse(LoadRange(minimum = 45.0, increment = 5.0, maximum = 20.0).isValid)
        assertFalse(LoadRange(minimum = Double.POSITIVE_INFINITY, increment = 5.0, maximum = 20.0).isValid)
        assertFalse(LoadRange(minimum = 20.0, increment = 1.125, maximum = 30.0).isValid)
        assertFalse(LoadRange(minimum = 0.1, increment = 0.25, maximum = 10.0).isValid)
        assertFalse(LoadRange(minimum = 5.0, increment = 5.0, maximum = 2500.0).isValid)
        assertTrue(LoadRange(minimum = 20.0, increment = 1.25, maximum = 30.0).contains(23.75))

        // Exact ranges
        val one = LoadRange.exact(listOf(12.5))
        assertNotNull(one)
        assertEquals(0, one!!.lastIndex)
        assertTrue(one.contains(12.5))
        assertNull(one.next(12.5))
        assertNull(LoadRange.exact(emptyList()))
        assertNull(LoadRange.exact(listOf(12.0, -2.0)))
        assertNull(LoadRange.exact(listOf(Double.NaN)))
        assertNull(LoadRange.exact(listOf(10.0, 40.001)))

        val mixed = LoadRange.exact(listOf(15.0, 22.5, 22.5, 10.0, 20.0, 32.0))
        assertNotNull(mixed)
        assertEquals(listOf(10.0, 15.0, 20.0, 22.5, 32.0), mixed!!.available)
        assertFalse(mixed.contains(12.5))
        assertEquals(22.5, mixed.load(mixed.indexAtOrBelow(30.0)), 1e-9)
        assertEquals(32.0, mixed.next(22.5))
        assertEquals(22.5, mixed.next(20.0))
        assertNull(mixed.next(17.0))

        // Malformed manual LoadRange with unsorted/duplicate available
        assertFalse(LoadRange(10.0, 1.0, 20.0, available = listOf(10.0, 20.0, 15.0)).isValid)
        assertFalse(LoadRange(10.0, 1.0, 20.0, available = listOf(10.0, 10.0, 20.0)).isValid)
        assertFalse(LoadRange(5.0, 1.0, 20.0, available = listOf(10.0, 20.0)).isValid)
    }

    @Test
    fun exactWeightsSurvivePersistenceAndNeverCreateUnavailableWarmups() {
        val one = LoadRange.exact(listOf(12.5))!!
        val mixed = LoadRange.exact(listOf(15.0, 22.5, 22.5, 10.0, 20.0, 32.0))!!
        val legRange = LoadRange.exact(listOf(30.0, 50.0, 80.0))!!

        var gym = Gym(
            name = "Garage",
            equipment = setOf(
                Equipment.barbell, Equipment.bench, Equipment.rack,
                Equipment.dumbbells, Equipment.kettlebell, Equipment.legPressMachine
            )
        )
            .withInventory(mixed, Equipment.barbell)
            .withInventory(mixed, Equipment.dumbbells)
            .withInventory(one, Equipment.kettlebell)
            .withInventory(legRange, Equipment.legPressMachine)

        val ramp = PlannedLift.build(Exercise.benchPress, gym, 32.0, false)
        assertTrue(ramp.sets.all { mixed.contains(it.load) })

        assertThrowsTrainingError(TrainingError.invalidLoad) {
            PlannedLift.build(Exercise.legPress, gym, 40.0, false)
        }

        val log = TrainingLog().saveGym(gym)
        val gym2 = LocalLog.decode(LocalLog.encode(log)).gym!!
        assertEquals(gym, gym2)
        assertEquals(one, gym2.range(Exercise.kettlebellDeadlift))
        assertEquals(50.0, gym2.range(Exercise.legPress)?.next(30.0))

        gym = gym.withSwitchedUnit(WeightUnit.kg)
        assertEquals(gym2.equipment, gym.equipment)
        assertEquals(4.0, gym.range(Exercise.kettlebellSquat)!!.minimum, 1e-9)
        assertEquals(2.5, gym.range(Exercise.legPress)!!.minimum, 1e-9)
        assertEquals(20.0, gym.bar.minimum, 1e-9)
    }

    @Test
    fun barbellPlateMathUnlimitedAndNonGreedyTargets() {
        // Non-canonical set: 85 lb with 45 lb bar and [25, 15, 10] -> 20/side = [10, 10]
        assertEquals(
            listOf(10.0, 10.0),
            BarbellPlateMath.platesPerSide(85.0, 45.0, listOf(25.0, 15.0, 10.0))
        )

        // Large non-greedy target: 465 lb with 45 lb bar and [45, 35] -> 210/side = 6 x 35
        val expected = List(6) { 35.0 }
        assertEquals(expected, BarbellPlateMath.platesPerSide(465.0, 45.0, listOf(45.0, 35.0)))
        val solver = BarbellPlateMath.Solver(45.0, listOf(45.0, 35.0), 465.0)
        assertTrue(solver.canBuild(465.0))
        assertEquals(6, solver.plateCount(465.0))
        assertEquals(expected, solver.platesPerSide(465.0))

        // Standard lb formatting
        val fullLB = Gym.starters[0]
        assertEquals(emptyList<Double>(), fullLB.platesPerSide(45.0))
        assertEquals("Empty bar", fullLB.plateBreakdownLabel(45.0))
        assertEquals(listOf(45.0, 25.0, 10.0), fullLB.platesPerSide(205.0))
        assertEquals("45 + 25 + 10 lb / side", fullLB.plateBreakdownLabel(205.0))
        assertEquals("2 × 45 lb / side", fullLB.plateBreakdownLabel(225.0))
        assertNull(fullLB.platesPerSide(40.0))
        assertNull(fullLB.platesPerSide(47.5))
    }

    @Test
    fun limitedPlatesDPMatchesExhaustiveSubsetEnumeration() {
        val counts = mapOf(15.0 to 1, 10.0 to 2, 7.5 to 1, 5.0 to 1, 2.5 to 1)
        val solver = BarbellPlateMath.Solver(
            barWeight = 45.0,
            plates = counts.keys.toList(),
            maxTotal = 155.0,
            pairs = counts
        )
        val stock = counts.flatMap { (size, count) -> List(count) { size } }
        val best = HashMap<Double, Int>()
        for (mask in 0 until (1 shl stock.size)) {
            var total = 45.0
            var bits = 0
            for (i in stock.indices) {
                if ((mask and (1 shl i)) != 0) {
                    total += 2.0 * stock[i]
                    bits += 1
                }
            }
            best[total] = minOf(best[total] ?: Int.MAX_VALUE, bits)
        }

        assertEquals(best.keys.sorted(), solver.totals)
        for ((total, minCount) in best) {
            val plates = solver.platesPerSide(total)
            assertNotNull("Expected buildable total $total", plates)
            assertEquals("Fewest plates for $total", minCount, plates!!.size)
            assertEquals(total, 45.0 + 2.0 * plates.sum(), 1e-7)
            for ((size, available) in counts) {
                assertTrue(
                    "Reused pair $size for $total",
                    plates.count { it == size } <= available
                )
            }
        }
    }

    @Test
    fun exactPlatePairsDetermineWeightsPreparationAndFractionalMetricJumps() {
        val gym = Gym.starters[0].copy(
            barPlates = listOf(25.0, 10.0),
            barPlatePairs = mapOf(25.0 to 1, 10.0 to 1),
            usePlateIncrements = true
        )
        assertTrue(gym.isValid)
        assertEquals(listOf(45.0, 65.0, 95.0, 115.0), gym.range(Exercise.benchPress)?.available)
        assertEquals(95.0, gym.range(Exercise.benchPress)?.next(65.0))
        assertNull(gym.platesPerSide(85.0))
        assertThrowsTrainingError(TrainingError.invalidLoad) {
            PlannedLift.build(Exercise.benchPress, gym, 85.0, false)
        }

        val lift = PlannedLift.build(Exercise.benchPress, gym, 115.0, false)
        assertTrue(lift.sets.all { gym.platesPerSide(it.load) != null })
        val plan = WorkoutPlan(gym, Split.push, 20, listOf(lift))
        val now = Instant.ofEpochSecond(1_765_000_000)
        var session = TrainingSession.create(plan, now)
        assertEquals("Start with the empty bar", session.barbellPreparation(45.0)?.change)
        assertEquals("Add 10 lb per side", session.barbellPreparation(65.0)?.change)
        session = session.recording(session.next!!, 65.0, 8, null, now)
        assertEquals("Swap 10 for 25 lb per side", session.barbellPreparation(95.0)?.change)
        assertEquals("Add 25 lb per side", session.barbellPreparation(115.0)?.change)
        assertEquals("25 + 10 lb / side", session.barbellPreparation(115.0)?.breakdown)
        assertEquals("Remove 10 lb per side", session.barbellPreparation(45.0)?.change)
        assertNull(session.barbellPreparation(85.0))
        assertEquals("Keep the same weight", session.barbellPreparation(65.0)?.change)

        // JSON roundtrip with barPlatePairs
        val encoded = HearthJson.encodeToString(Gym.serializer(), gym)
        assertEquals(gym, HearthJson.decodeFromString(Gym.serializer(), encoded))

        // Invalid barPlatePairs configurations
        assertFalse(gym.copy(barPlatePairs = mapOf(25.0 to 1)).isValid)
        assertFalse(gym.copy(barPlatePairs = mapOf(25.0 to 0, 10.0 to 1)).isValid)
        assertFalse(gym.copy(barPlatePairs = mapOf(25.0 to 100, 10.0 to 1)).isValid)
        assertFalse(gym.copy(barPlates = null, barPlatePairs = mapOf(25.0 to 1)).isValid)
        assertFalse(gym.copy(barPlates = null, usePlateIncrements = true).isValid)

        // Fractional metric plates + manual LoadRange.exact cap
        var metric = Gym(name = "Garage", equipment = setOf(Equipment.barbell, Equipment.rack), unit = WeightUnit.kg)
            .copy(
                barPlates = listOf(10.0, 1.25, 0.5),
                barPlatePairs = mapOf(10.0 to 2, 1.25 to 1, 0.5 to 1),
                usePlateIncrements = true
            )
        val range = metric.range(Exercise.backSquat)!!
        assertEquals(
            listOf(20.0, 21.0, 22.5, 23.5, 40.0, 41.0, 42.5, 43.5, 60.0, 61.0, 62.5, 63.5),
            range.available
        )
        assertEquals("2 × 10 + 1.25 + 0.5 kg / side", metric.plateBreakdownLabel(63.5))
        for (scheme in listOf(LoadingScheme.rampPyramid, LoadingScheme.topSetBackOff)) {
            val built = PlannedLift.build(Exercise.backSquat, metric, 63.5, false, scheme)
            assertTrue(built.sets.all { range.contains(it.load) })
        }
        metric = metric.withInventory(LoadRange.exact(listOf(20.0, 21.0, 22.0, 40.0, 50.0))!!, Equipment.barbell)
        assertEquals(listOf(20.0, 21.0, 40.0), metric.barbellRange.available)
    }

    @Test
    fun singleDumbbellFilteringAndDraftCompatibilityOnGymEdits() {
        var gym = Gym(name = "Hotel", equipment = setOf(Equipment.dumbbells, Equipment.bench))
            .copy(singleDumbbell = true)
        assertTrue(gym.supports(Exercise.gobletSquat))
        assertTrue(gym.supports(Exercise.tricepsExtension))
        assertTrue(gym.supports(Exercise.pullover))
        assertTrue(gym.supports(Exercise.singleArmRow))
        assertTrue(gym.supports(Exercise.concentrationCurl))
        assertFalse(gym.supports(Exercise.curl))
        assertFalse(gym.supports(Exercise.floorPress))
        assertTrue(Exercise.entries.filter { gym.supports(it) }.all { !it.perHand })

        gym = gym.copy(singleDumbbell = false)
        assertTrue(gym.supports(Exercise.curl))
        assertTrue(gym.supports(Exercise.floorPress))

        // WorkoutStore gym edit drops unavailable loads while preserving valid ones
        val dir = Files.createTempDirectory("hf-equip").toFile()
        try {
            val store = WorkoutStore(LocalLog(File(dir, "training.json")))
            var home = store.log.gyms[1]
            assertTrue(store.choose(home))
            store.useWeights(mapOf(Exercise.floorPress to 20.0, Exercise.shoulderPress to 15.0))
            home = home.withInventory(LoadRange.exact(listOf(10.0, 15.0, 30.0))!!, Equipment.dumbbells)
            assertTrue(store.choose(home))
            assertNull(store.loads[Exercise.floorPress])
            assertEquals(15.0, store.loads[Exercise.shoulderPress])
            home = home.copy(equipment = home.equipment - Equipment.dumbbells)
            assertTrue(store.choose(home))
            assertTrue(store.loads.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun addedBodyweightLoadsValidationAndLoadDisplay() {
        val fullLB = Gym.starters[0]
        val fullKG = Gym(name = "Metric", equipment = Equipment.entries.toSet(), unit = WeightUnit.kg)

        assertTrue(Exercise.pullUp.allowsAddedWeight)
        assertTrue(Exercise.pushUp.allowsAddedWeight)
        assertTrue(Exercise.chestDip.allowsAddedWeight)
        assertFalse(Exercise.bandCurl.allowsAddedWeight)
        assertFalse(Exercise.benchPress.allowsAddedWeight)

        assertTrue(fullLB.allowsLoad(0.0, Exercise.pushUp))
        assertTrue(fullLB.allowsLoad(2.5, Exercise.pushUp))
        assertTrue(fullLB.allowsLoad(15.0, Exercise.pullUp))
        assertTrue(fullLB.allowsLoad(200.0, Exercise.pullUp))
        assertFalse(fullLB.allowsLoad(-2.5, Exercise.pullUp))
        assertFalse(fullLB.allowsAddedWeight(-1e-8))
        assertFalse(fullLB.allowsAddedWeight(1e-20))
        assertFalse(fullLB.allowsLoad(3.0, Exercise.pullUp))
        assertFalse(fullLB.allowsLoad(205.0, Exercise.pullUp))

        assertTrue(fullKG.allowsLoad(0.0, Exercise.pullUp))
        assertTrue(fullKG.allowsLoad(1.25, Exercise.pullUp))
        assertTrue(fullKG.allowsLoad(100.0, Exercise.pullUp))
        assertFalse(fullKG.allowsLoad(101.25, Exercise.pullUp))

        assertTrue(fullLB.allowsLoad(0.0, Exercise.bandCurl))
        assertFalse(fullLB.allowsLoad(1e-8, Exercise.bandCurl))
        assertFalse(fullLB.allowsLoad(5.0, Exercise.bandCurl))

        assertEquals("Bodyweight", Exercise.pullUp.loadDisplay(0.0, WeightUnit.lb))
        assertEquals("+15 lb", Exercise.pullUp.loadDisplay(15.0, WeightUnit.lb))
        assertEquals("+10 kg", Exercise.pushUp.loadDisplay(10.0, WeightUnit.kg))
        assertEquals("135 lb", Exercise.benchPress.loadDisplay(135.0, WeightUnit.lb))
        assertEquals("22.5 kg", Exercise.benchPress.loadDisplay(22.5, WeightUnit.kg))
    }

    @Test
    fun unitSwitchingRestoringRangesSummariesAndBarPlatesValidation() {
        assertEquals("Free weights, cables and machines", Gym.starters[0].equipmentSummary)
        assertEquals("Dumbbells only", Gym.starters[1].equipmentSummary)
        assertEquals("No equipment", Gym.starters[2].equipmentSummary)
        assertEquals(
            "One dumbbell",
            Gym(name = "Travel", equipment = setOf(Equipment.dumbbells)).copy(singleDumbbell = true).equipmentSummary
        )
        assertEquals(
            "Long resistance band",
            Gym(name = "Band", equipment = setOf(Equipment.resistanceBand)).equipmentSummary
        )
        assertEquals(
            "Pull-up bar & dip bar",
            Gym(name = "Bars", equipment = setOf(Equipment.pullUpBar, Equipment.dipBar)).equipmentSummary
        )
        assertEquals(
            "Free weights",
            Gym(name = "Barbell", equipment = setOf(Equipment.barbell, Equipment.rack, Equipment.bench, Equipment.pullUpBar)).equipmentSummary
        )
        assertEquals(
            "Free weights, bands & cables, machines",
            Gym(name = "Hybrid", equipment = setOf(Equipment.barbell, Equipment.lowCable, Equipment.legPressMachine)).equipmentSummary
        )

        // Exact lb <-> kg conversion & restoringRanges
        assertEquals(45.359237, WeightUnit.lb.convert(100.0, WeightUnit.kg), 1e-6)
        assertEquals(100.0, WeightUnit.kg.convert(45.359237, WeightUnit.lb), 1e-6)
        assertEquals(50.0, WeightUnit.lb.convert(50.0, WeightUnit.lb), 1e-9)

        val lbBar = LoadRange.exact(listOf(45.0, 75.0, 115.0, 135.0))!!
        val lbLeg = LoadRange.exact(listOf(50.0, 90.0, 140.0))!!
        val customLB = Gym(
            name = "Garage",
            equipment = setOf(Equipment.barbell, Equipment.dumbbells, Equipment.kettlebell, Equipment.legPressMachine),
            unit = WeightUnit.lb
        )
            .copy(singleDumbbell = true)
            .withInventory(lbBar, Equipment.barbell)
            .withInventory(lbLeg, Equipment.legPressMachine)

        var edited = customLB.withSwitchedUnit(WeightUnit.kg)
        assertEquals(WeightUnit.kg, edited.unit)
        assertEquals(true, edited.singleDumbbell)
        assertNull(edited.barPlates)
        assertEquals(Gym.defaultBarPlates(WeightUnit.kg), edited.effectiveBarPlates)
        val kgLeg = LoadRange.exact(listOf(20.0, 40.0, 60.0))!!
        edited = edited.withInventory(kgLeg, Equipment.legPressMachine)
        val savedKG = edited

        edited = edited.withSwitchedUnit(WeightUnit.lb).restoringRanges(customLB)
        assertEquals(customLB, edited)
        assertEquals(lbBar, edited.range(Exercise.benchPress))
        assertEquals(lbLeg, edited.range(Exercise.legPress))

        // Explicit barPlates [45, 35, 10] filters unbuildable 75 lb (15/side) out of barbellRange
        val restrictedPlates = customLB.copy(barPlates = listOf(45.0, 35.0, 10.0))
        assertEquals(listOf(45.0, 115.0, 135.0), restrictedPlates.range(Exercise.benchPress)?.available)
        val switchedAndRestored = restrictedPlates.withSwitchedUnit(WeightUnit.kg).withSwitchedUnit(WeightUnit.lb).restoringRanges(restrictedPlates)
        assertEquals(listOf(45.0, 35.0, 10.0), switchedAndRestored.barPlates)

        edited = edited.withSwitchedUnit(WeightUnit.kg).restoringRanges(savedKG)
        assertEquals(kgLeg, edited.range(Exercise.legPress))
        assertEquals(true, edited.singleDumbbell)

        // restoringRanges is no-op across mismatched units
        assertEquals(edited, edited.restoringRanges(customLB))

        // barPlates validation
        val base = Gym(name = "Custom", equipment = setOf(Equipment.barbell))
        assertFalse(base.copy(barPlates = emptyList()).isValid)
        assertFalse(base.copy(barPlates = listOf(10.0, 45.0)).isValid)
        assertFalse(base.copy(barPlates = listOf(45.0, 45.0)).isValid)
        assertFalse(base.copy(barPlates = listOf(45.0, 0.1)).isValid)
        assertFalse(base.copy(barPlates = listOf(45.0, 1.125)).isValid)
        assertFalse(base.copy(name = "   ").isValid)
        assertEquals(listOf(45.0, 25.0, 10.0), Gym.normalizeBarPlates(listOf(10.0, 45.0, 25.0, 25.0)))
        assertNull(Gym.normalizeBarPlates(emptyList()))
    }

    @Test
    fun trainingSetupAllWeeklySchedulesGoalsAndValidation() {
        val log = TrainingLog()
        val familiar = mapOf(
            Exercise.benchPress to StrengthReference(165.0, WeightUnit.lb, 5),
            Exercise.backSquat to StrengthReference(100.0, WeightUnit.kg, 5),
            Exercise.deadlift to StrengthReference(245.0, WeightUnit.lb, 4)
        )
        val now = Instant.ofEpochSecond(1_765_000_000)

        for (days in 1..7) {
            val expectedMethod = when (days) {
                1 -> TrainingMethod.fullBody
                2 -> TrainingMethod.upperLower
                else -> TrainingMethod.pushPullLegs
            }
            for (goal in TrainingGoal.entries) {
                for (gym in log.gyms) {
                    val draft = TrainingSetup(log).copy(
                        days = days,
                        gym = gym,
                        goal = goal,
                        minutes = 45,
                        profile = StrengthProfile(references = familiar)
                    )
                    val preview = SetupPlan.build(draft, log, now, emptyList())
                    assertNotNull(preview)
                    assertEquals(expectedMethod.days[0], preview!!.day)
                    val mainGroups = preview.rows.filter { !it.id.isCore }.map { it.id.muscle.group }.toSet()
                    assertEquals(preview.day.groups.toSet(), mainGroups)
                    assertEquals(Muscle.core, preview.rows.last().id.muscle)
                    assertTrue(preview.rows.all { gym.supports(it.id) })

                    val saved = draft.apply(log)
                    val decoded = LocalLog.decode(LocalLog.encode(saved))
                    assertEquals(gym, decoded.gym)
                    assertEquals(expectedMethod, decoded.method)
                    assertEquals(days, decoded.trainingDaysPerWeek)
                    assertEquals(goal, decoded.effectiveGoal)
                    assertEquals(45, decoded.minutes)
                    assertTrue(decoded.history.isEmpty() && decoded.active == null)
                }
            }
        }

        // Invalid days rejected
        for (badDays in listOf(0, 8)) {
            assertThrowsTrainingError(TrainingError.incompatibleFile) {
                TrainingSetup(log).copy(days = badDays).apply(log)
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
