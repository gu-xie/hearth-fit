package app.hearthfit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class TrainingGoal(val rawValue: String) {
    @SerialName("balanced") balanced("balanced"),
    @SerialName("strength") strength("strength"),
    @SerialName("hypertrophy") hypertrophy("hypertrophy");

    val id: TrainingGoal get() = this

    val label: String
        get() = when (this) {
            balanced -> "Balanced"
            strength -> "Strength"
            hypertrophy -> "Hypertrophy"
        }

    val summary: String
        get() = when (this) {
            balanced -> "Mix strength ramps on heavy barbell lifts with straight working sets"
            strength -> "Prioritize heavier top sets and lower reps across compound lifts"
            hypertrophy -> "Use double progression to add reps inside your range before adding weight"
        }
}

@Serializable
enum class ExerciseTier(val rawValue: String) {
    @SerialName("Heavy compound") heavyCompound("Heavy compound"),
    @SerialName("Secondary compound") secondaryCompound("Secondary compound"),
    @SerialName("Isolation") isolation("Isolation");

    val id: ExerciseTier get() = this
}

val Exercise.tier: ExerciseTier
    get() = when (this) {
        Exercise.benchPress, Exercise.overheadPress, Exercise.barbellRow, Exercise.backSquat,
        Exercise.deadlift, Exercise.closeGripBenchPress, Exercise.frontSquat,
        Exercise.barbellRDL, Exercise.barbellHipThrust ->
            ExerciseTier.heavyCompound

        Exercise.floorPress, Exercise.shoulderPress, Exercise.pushUp, Exercise.pikePushUp,
        Exercise.closeGripPushUp, Exercise.plankUpDown, Exercise.kneePushUp, Exercise.wallPushUp,
        Exercise.chestDip, Exercise.tricepsDip, Exercise.machineChestPress,
        Exercise.dumbbellRow, Exercise.pullUp, Exercise.floorRow, Exercise.latPulldown,
        Exercise.seatedRow, Exercise.gobletSquat, Exercise.dumbbellHinge, Exercise.dumbbellBridge,
        Exercise.squat, Exercise.lunge, Exercise.gluteBridge, Exercise.lateralLunge,
        Exercise.singleLegHinge, Exercise.kettlebellSquat, Exercise.kettlebellDeadlift,
        Exercise.legPress, Exercise.vUp, Exercise.plankShoulderTap, Exercise.mountainClimber,
        Exercise.hangingKneeRaise, Exercise.dumbbellBenchPress, Exercise.arnoldPress,
        Exercise.uprightRow, Exercise.chinUp, Exercise.singleArmRow, Exercise.rearDeltRow,
        Exercise.bulgarianSplitSquat, Exercise.dumbbellLunge, Exercise.dumbbellSingleLegRDL,
        Exercise.kettlebellSwing, Exercise.kettlebellPress, Exercise.kettlebellRow,
        Exercise.bandChestPress, Exercise.bandSquat ->
            ExerciseTier.secondaryCompound

        Exercise.tricepsExtension, Exercise.lateralRaise, Exercise.chestFly, Exercise.tricepsKickback,
        Exercise.scapularPushUp, Exercise.wallTricepsExtension, Exercise.cablePushdown,
        Exercise.curl, Exercise.reverseFly, Exercise.hammerCurl, Exercise.shrug, Exercise.pullover,
        Exercise.pronePull, Exercise.reverseSnowAngel, Exercise.proneT, Exercise.selfResistedCurl,
        Exercise.swimmer, Exercise.birdDog, Exercise.proneY, Exercise.bandPullApart,
        Exercise.bandCurl, Exercise.cableCurl, Exercise.weightedCalfRaise, Exercise.calfRaise,
        Exercise.hamstringWalkout, Exercise.donkeyKick, Exercise.legExtension, Exercise.legCurl,
        Exercise.crunch, Exercise.bicycleCrunch, Exercise.deadBug, Exercise.lyingLegRaise,
        Exercise.russianTwist, Exercise.sidePlankDip, Exercise.bandPallofPress,
        Exercise.floorFly, Exercise.skullCrusher, Exercise.frontRaise, Exercise.superman,
        Exercise.concentrationCurl, Exercise.reverseCurl, Exercise.crossBodyCurl,
        Exercise.seatedCalfRaise, Exercise.facePull, Exercise.cableLateralRaise,
        Exercise.legPressCalfRaise ->
            ExerciseTier.isolation
    }

val Exercise.defaultScheme: LoadingScheme
    get() = defaultScheme(forGoal = TrainingGoal.balanced)

fun Exercise.defaultScheme(forGoal: TrainingGoal): LoadingScheme {
    if (isCore) {
        return if (forGoal == TrainingGoal.hypertrophy) LoadingScheme.doubleProgression else LoadingScheme.straight
    }
    if (Equipment.dumbbells in gear) {
        return if (forGoal == TrainingGoal.hypertrophy) LoadingScheme.doubleProgression else LoadingScheme.straight
    }
    return when (forGoal) {
        TrainingGoal.balanced -> when (tier) {
            ExerciseTier.heavyCompound -> LoadingScheme.rampPyramid
            ExerciseTier.secondaryCompound, ExerciseTier.isolation -> LoadingScheme.straight
        }
        TrainingGoal.strength -> when (tier) {
            ExerciseTier.heavyCompound -> LoadingScheme.rampPyramid
            ExerciseTier.secondaryCompound -> LoadingScheme.topSetBackOff
            ExerciseTier.isolation -> LoadingScheme.straight
        }
        TrainingGoal.hypertrophy -> LoadingScheme.doubleProgression
    }
}

@Serializable
enum class LoadingScheme(val rawValue: String) {
    @SerialName("straight") straight("straight"),
    @SerialName("rampPyramid") rampPyramid("rampPyramid"),
    @SerialName("topSetBackOff") topSetBackOff("topSetBackOff"),
    @SerialName("doubleProgression") doubleProgression("doubleProgression");

    val id: LoadingScheme get() = this

    val label: String
        get() = when (this) {
            straight -> "Straight sets"
            rampPyramid -> "Ramp / pyramid"
            topSetBackOff -> "Top set + back-off"
            doubleProgression -> "Double progression"
        }

    val summary: String
        get() = when (this) {
            straight -> "Same weight and reps across working sets"
            rampPyramid -> "Build up to your heaviest set with fewer reps"
            topSetBackOff -> "One heavy set followed by lighter volume sets"
            doubleProgression -> "Add reps inside your range before adding weight"
        }
}

object LoadingSchemeBuilder {
    private data class LoadScore(
        val unbuildable: Int,
        val microPenalty: Int,
        val plateCount: Int,
        val relDist: Double,
        val above: Int
    ) : Comparable<LoadScore> {
        override fun compareTo(other: LoadScore): Int {
            unbuildable.compareTo(other.unbuildable).let { if (it != 0) return it }
            microPenalty.compareTo(other.microPenalty).let { if (it != 0) return it }
            plateCount.compareTo(other.plateCount).let { if (it != 0) return it }
            relDist.compareTo(other.relDist).let { if (it != 0) return it }
            return above.compareTo(other.above)
        }
    }

    private data class StrictRampCandidate(
        val indices: List<Int>,
        val plates: Int,
        val distance: Double
    )

    private data class SnappedRampCandidate(
        val indices: List<Int>,
        val unbuildable: Int,
        val plates: Int,
        val distance: Double
    )

    fun repRange(forExercise: Exercise): IntRange {
        if (forExercise.isCore) return 15..25
        return when (forExercise.tier) {
            ExerciseTier.heavyCompound -> 5..8
            ExerciseTier.secondaryCompound -> 8..12
            ExerciseTier.isolation -> 10..15
        }
    }

    fun straightReps(forExercise: Exercise, goal: TrainingGoal = TrainingGoal.balanced): Int {
        if (forExercise.isCore) return if (goal == TrainingGoal.strength) 15 else 20
        return when (goal) {
            TrainingGoal.balanced -> when (forExercise.tier) {
                ExerciseTier.heavyCompound -> 5
                ExerciseTier.secondaryCompound, ExerciseTier.isolation -> 10
            }
            TrainingGoal.strength -> when (forExercise.tier) {
                ExerciseTier.heavyCompound -> 5
                ExerciseTier.secondaryCompound -> 6
                ExerciseTier.isolation -> 8
            }
            TrainingGoal.hypertrophy -> when (forExercise.tier) {
                ExerciseTier.heavyCompound -> 8
                ExerciseTier.secondaryCompound -> 10
                ExerciseTier.isolation -> 12
            }
        }
    }

    fun heaviestSetTargetReps(
        forExercise: Exercise,
        scheme: LoadingScheme,
        goal: TrainingGoal,
        light: Boolean
    ): Int {
        if (light) return if (forExercise.isCore) 12 else 6
        return when (scheme) {
            LoadingScheme.straight -> straightReps(forExercise = forExercise, goal = goal)
            LoadingScheme.rampPyramid -> {
                if (forExercise.isCore) 15
                else if (forExercise.tier == ExerciseTier.heavyCompound) 3 else 6
            }
            LoadingScheme.topSetBackOff -> {
                if (forExercise.isCore) 15
                else when (forExercise.tier) {
                    ExerciseTier.heavyCompound -> 5
                    ExerciseTier.secondaryCompound -> 6
                    ExerciseTier.isolation -> 8
                }
            }
            LoadingScheme.doubleProgression -> repRange(forExercise).first
        }
    }

    fun workingSets(
        forExercise: Exercise,
        topLoad: Double,
        inRange: LoadRange?,
        scheme: LoadingScheme,
        light: Boolean,
        history: List<TrainingSession>,
        before: Instant? = null,
        unit: WeightUnit? = null,
        goal: TrainingGoal = TrainingGoal.balanced,
        plates: List<Double>? = null,
        pairs: Map<Double, Int>? = null,
        strictPlates: Boolean = false
    ): List<SetTarget> {
        if (light) {
            val load = inRange?.let { it.load(at = it.indexAtOrBelow(topLoad)) } ?: topLoad
            val reps = if (forExercise.isCore) 12 else 6
            return List(2) { SetTarget(load = load, reps = reps, isWarmup = false) }
        }

        if (inRange == null) {
            val effectiveRepRange = repRange(forExercise)
            val step = if ((unit ?: WeightUnit.lb) == WeightUnit.lb) 2.5 else 1.25
            val targetLoad = if (forExercise.allowsAddedWeight && topLoad > 0.0) {
                val maxLoad = if ((unit ?: WeightUnit.lb) == WeightUnit.lb) 200.0 else 100.0
                min(maxLoad, floor((topLoad + 1e-7) / step) * step)
            } else {
                0.0
            }
            return when (scheme) {
                LoadingScheme.doubleProgression -> {
                    val reps = nextDoubleProgressionReps(
                        forExercise = forExercise,
                        topLoad = targetLoad,
                        repRange = effectiveRepRange,
                        history = history,
                        unit = unit
                    )
                    List(3) { SetTarget(load = targetLoad, reps = reps, isWarmup = false) }
                }
                LoadingScheme.rampPyramid -> {
                    if (forExercise.allowsAddedWeight && targetLoad > 0.0) {
                        val mid = max(0.0, targetLoad - step)
                        val low = max(0.0, targetLoad - step * 2.0)
                        val loads = listOf(low, mid, targetLoad)
                        val reps = if (forExercise.isCore) listOf(22, 18, 15) else listOf(10, 8, 6)
                        loads.zip(reps).map { (l, r) -> SetTarget(load = l, reps = r, isWarmup = false) }
                    } else {
                        val reps = if (forExercise.isCore) listOf(22, 18, 15) else listOf(12, 10, 8)
                        reps.map { SetTarget(load = targetLoad, reps = it, isWarmup = false) }
                    }
                }
                LoadingScheme.topSetBackOff -> {
                    val topReps = if (forExercise.isCore) 15 else if (forExercise.tier == ExerciseTier.isolation) 8 else 6
                    val backOffReps = if (forExercise.isCore) 20 else topReps + 2
                    if (forExercise.allowsAddedWeight && targetLoad > 0.0) {
                        val rawBackOff = floor((targetLoad * 0.85 + 1e-7) / step) * step
                        val backOff = min(max(0.0, targetLoad - step), rawBackOff)
                        listOf(
                            SetTarget(load = targetLoad, reps = topReps, isWarmup = false),
                            SetTarget(load = backOff, reps = backOffReps, isWarmup = false),
                            SetTarget(load = backOff, reps = backOffReps, isWarmup = false)
                        )
                    } else {
                        listOf(topReps, backOffReps, backOffReps).map {
                            SetTarget(load = targetLoad, reps = it, isWarmup = false)
                        }
                    }
                }
                LoadingScheme.straight -> {
                    val reps = carriedStraightReps(forExercise = forExercise, history = history, before = before)
                        ?: straightReps(forExercise = forExercise, goal = goal)
                    List(3) { SetTarget(load = targetLoad, reps = reps, isWarmup = false) }
                }
            }
        }

        val end = inRange.indexAtOrBelow(topLoad)
        val top = inRange.load(at = end)

        return when (scheme) {
            LoadingScheme.straight -> {
                val reps = carriedStraightReps(forExercise = forExercise, history = history, before = before)
                    ?: straightReps(forExercise = forExercise, goal = goal)
                List(3) { SetTarget(load = top, reps = reps, isWarmup = false) }
            }

            LoadingScheme.rampPyramid -> {
                if (forExercise.tier == ExerciseTier.heavyCompound) {
                    val effectiveUnit = unit ?: WeightUnit.lb
                    val effectivePlates = BarbellPlateMath.normalizedPlates(
                        plates ?: Gym.defaultBarPlates(effectiveUnit)
                    )
                    val solver = BarbellPlateMath.Solver(
                        barWeight = inRange.minimum,
                        plates = effectivePlates,
                        maxTotal = top,
                        pairs = pairs
                    )
                    val indices = heavyRampWorkingIndices(
                        end = end,
                        top = top,
                        inRange = inRange,
                        plates = effectivePlates,
                        solver = solver,
                        strictPlates = strictPlates
                    )
                    indices.zip(listOf(5, 4, 3)).map { (idx, reps) ->
                        SetTarget(load = inRange.load(at = idx), reps = reps, isWarmup = false)
                    }
                } else {
                    val indices = when {
                        end >= 2 -> listOf(end - 2, end - 1, end)
                        end == 1 -> listOf(0, 1, 1)
                        else -> listOf(0, 0, 0)
                    }
                    indices.zip(listOf(10, 8, 6)).map { (idx, reps) ->
                        SetTarget(load = inRange.load(at = idx), reps = reps, isWarmup = false)
                    }
                }
            }

            LoadingScheme.topSetBackOff -> {
                val topReps: Int
                val backOffReps: Int
                when (forExercise.tier) {
                    ExerciseTier.heavyCompound -> {
                        topReps = 5
                        backOffReps = 8
                    }
                    ExerciseTier.secondaryCompound -> {
                        topReps = 6
                        backOffReps = 8
                    }
                    ExerciseTier.isolation -> {
                        topReps = 8
                        backOffReps = 10
                    }
                }
                val backOffLoad = if (forExercise.tier == ExerciseTier.heavyCompound) {
                    val effectiveUnit = unit ?: WeightUnit.lb
                    val effectivePlates = BarbellPlateMath.normalizedPlates(
                        plates ?: Gym.defaultBarPlates(effectiveUnit)
                    )
                    val solver = BarbellPlateMath.Solver(
                        barWeight = inRange.minimum,
                        plates = effectivePlates,
                        maxTotal = top,
                        pairs = pairs
                    )
                    heavyBackOffLoad(
                        end = end,
                        top = top,
                        inRange = inRange,
                        plates = effectivePlates,
                        unit = effectiveUnit,
                        solver = solver,
                        strictPlates = strictPlates
                    )
                } else {
                    val backOffIndex = if (end == 0) 0 else min(end - 1, inRange.indexAtOrBelow(top * 0.85))
                    inRange.load(at = backOffIndex)
                }
                listOf(
                    SetTarget(load = top, reps = topReps, isWarmup = false),
                    SetTarget(load = backOffLoad, reps = backOffReps, isWarmup = false),
                    SetTarget(load = backOffLoad, reps = backOffReps, isWarmup = false)
                )
            }

            LoadingScheme.doubleProgression -> {
                val reps = nextDoubleProgressionReps(
                    forExercise = forExercise,
                    topLoad = top,
                    repRange = repRange(forExercise),
                    history = history,
                    unit = unit
                )
                List(3) { SetTarget(load = top, reps = reps, isWarmup = false) }
            }
        }
    }

    fun heavyBackOffLoad(
        end: Int,
        top: Double,
        inRange: LoadRange,
        plates: List<Double>,
        unit: WeightUnit,
        pairs: Map<Double, Int>? = null,
        strictPlates: Boolean = false
    ): Double {
        if (end < 1) return inRange.load(at = 0)
        val solver = BarbellPlateMath.Solver(
            barWeight = inRange.minimum,
            plates = plates,
            maxTotal = top,
            pairs = pairs
        )
        return heavyBackOffLoad(
            end = end,
            top = top,
            inRange = inRange,
            plates = plates,
            unit = unit,
            solver = solver,
            strictPlates = strictPlates
        )
    }

    private fun heavyBackOffLoad(
        end: Int,
        top: Double,
        inRange: LoadRange,
        plates: List<Double>,
        unit: WeightUnit,
        solver: BarbellPlateMath.Solver,
        strictPlates: Boolean
    ): Double {
        if (end < 1) return inRange.load(at = 0)
        val target = top * 0.85
        val poolIndices = if (strictPlates && plates.isNotEmpty()) {
            val filtered = (0 until end).filter { solver.canBuild(inRange.load(at = it)) }
            if (filtered.isEmpty()) return inRange.load(at = end)
            filtered
        } else {
            (0 until end).toList()
        }
        val baseline = poolIndices.lastOrNull { inRange.load(at = it) <= target + 1e-7 } ?: poolIndices[0]
        if (plates.isEmpty()) return inRange.load(at = baseline)
        val smallestPlate = plates.lastOrNull() ?: if (unit == WeightUnit.kg) 1.25 else 2.5
        val microThreshold = if (unit == WeightUnit.kg) 1.25 else 2.5
        val window = max(smallestPlate * 2.0, top * 0.05)

        val candidates = linkedSetOf(baseline)
        val basePos = poolIndices.indexOf(baseline)
        if (basePos >= 0) {
            if (basePos + 1 < poolIndices.size) candidates.add(poolIndices[basePos + 1])
            if (basePos - 1 >= 0) candidates.add(poolIndices[basePos - 1])
        }
        for (idx in poolIndices) {
            if (abs(inRange.load(at = idx) - target) <= window + 1e-7) {
                candidates.add(idx)
            }
        }

        fun score(idx: Int): LoadScore {
            val load = inRange.load(at = idx)
            val dist = abs(load - target)
            val relDist = if (top > 0.0) dist / top else dist
            val above = if (load > target + 1e-7) 1 else 0
            val breakdown = solver.platesPerSide(load)
            return if (breakdown != null) {
                val usesMicro = breakdown.any { it <= microThreshold + 1e-7 } && relDist <= 0.03 + 1e-7
                val microPenalty = if (usesMicro) 1 else 0
                LoadScore(0, microPenalty, breakdown.size, relDist, above)
            } else {
                LoadScore(1, 1, 999, relDist, above)
            }
        }

        val best = candidates.minByOrNull(::score) ?: baseline
        return inRange.load(at = best)
    }

    private fun heavyRampWorkingIndices(
        end: Int,
        top: Double,
        inRange: LoadRange,
        plates: List<Double>,
        solver: BarbellPlateMath.Solver,
        strictPlates: Boolean
    ): List<Int> {
        if (strictPlates && plates.isNotEmpty()) {
            val buildable = (0..end).filter { solver.canBuild(inRange.load(at = it)) }
            val strictlyLower = buildable.filter { it < end }
            if (strictlyLower.size < 5) {
                if (strictlyLower.size == 4) {
                    return listOf(strictlyLower[3], end, end)
                }
                return listOf(end, end, end)
            }
            val allowedLower = strictlyLower.drop(3)
            val allowedSet = allowedLower.toSet()
            val pairSteps = plates.map { it * 2.0 }.sorted()
            val maxIdealStep = top * 0.106 + 1e-7
            val preferredSteps = pairSteps.filter { it <= maxIdealStep }.reversed()
            val fallbackSteps = pairSteps.filter { it > maxIdealStep }
            val orderedSteps = preferredSteps + fallbackSteps

            for (step in orderedSteps) {
                val mid = top - step
                val first = top - 2.0 * step
                if (inRange.contains(mid) && inRange.contains(first)) {
                    val i1 = inRange.indexAtOrBelow(mid)
                    val i0 = inRange.indexAtOrBelow(first)
                    if (i0 in allowedSet && i1 in allowedSet && i0 < i1 && i1 < end) {
                        return listOf(i0, i1, end)
                    }
                }
            }

            for (step in orderedSteps) {
                val midTarget = top - step
                val firstTarget = top - 2.0 * step
                val tol = max(step * 0.6, 1e-6)
                val midCandidates = allowedLower.filter { abs(inRange.load(at = it) - midTarget) <= tol + 1e-7 }
                var best: StrictRampCandidate? = null
                for (i1 in midCandidates) {
                    val firstCandidates = allowedLower.filter {
                        it < i1 && abs(inRange.load(at = it) - firstTarget) <= tol + 1e-7
                    }
                    val mLoad = inRange.load(at = i1)
                    val mCount = solver.plateCount(mLoad) ?: 99
                    for (i0 in firstCandidates) {
                        val fLoad = inRange.load(at = i0)
                        val fCount = solver.plateCount(fLoad) ?: 99
                        val dist = abs(mLoad - midTarget) + abs(fLoad - firstTarget)
                        val candidate = StrictRampCandidate(listOf(i0, i1, end), mCount + fCount, dist)
                        val current = best
                        if (current == null ||
                            candidate.plates < current.plates ||
                            (candidate.plates == current.plates && candidate.distance < current.distance)
                        ) {
                            best = candidate
                        }
                    }
                }
                if (best != null) return best.indices
            }

            val count = allowedLower.size
            return listOf(allowedLower[count - 2], allowedLower[count - 1], end)
        }

        if (end < 5) {
            val first = end - min(2, max(0, end - 3))
            return (0..2).map { min(end, first + it) }
        }
        val pairSteps = plates.map { it * 2.0 }.sorted()
        if (pairSteps.isEmpty()) {
            return listOf(max(3, end - 2), end - 1, end)
        }

        // 0.106 puts 95 lb -> 10 lb jump (75/85/95), 185 lb -> 10 lb jump (165/175/185),
        // 205 lb -> 20 lb jump (165/185/205), 100 kg -> 10 kg jump (80/90/100).
        val maxIdealStep = top * 0.106 + 1e-7
        val preferredSteps = pairSteps.filter { it <= maxIdealStep }.reversed()
        val fallbackSteps = pairSteps.filter { it > maxIdealStep }
        val orderedSteps = preferredSteps + fallbackSteps

        fun exactMatch(step: Double): List<Int>? {
            val mid = top - step
            val first = top - 2.0 * step
            if (!inRange.contains(mid) || !inRange.contains(first)) return null
            val i1 = inRange.indexAtOrBelow(mid)
            val i0 = inRange.indexAtOrBelow(first)
            if (i0 < 3 || i0 >= i1 || i1 >= end) return null
            return listOf(i0, i1, end)
        }

        fun snappedMatch(step: Double): SnappedRampCandidate? {
            val midTarget = top - step
            val firstTarget = top - 2.0 * step
            val tol = max(step * 0.6, 1e-6)

            val midCandidates = (4 until end).filter { abs(inRange.load(at = it) - midTarget) <= tol + 1e-7 }
            var best: SnappedRampCandidate? = null
            for (i1 in midCandidates) {
                val firstCandidates = (3 until i1).filter {
                    abs(inRange.load(at = it) - firstTarget) <= tol + 1e-7
                }
                val mLoad = inRange.load(at = i1)
                val mCount = solver.plateCount(mLoad)
                for (i0 in firstCandidates) {
                    val fLoad = inRange.load(at = i0)
                    val fCount = solver.plateCount(fLoad)
                    val unbuildable = (if (mCount == null) 1 else 0) + (if (fCount == null) 1 else 0)
                    val plateCount = (mCount ?: 99) + (fCount ?: 99)
                    val dist = abs(mLoad - midTarget) + abs(fLoad - firstTarget)
                    val candidate = SnappedRampCandidate(listOf(i0, i1, end), unbuildable, plateCount, dist)
                    val current = best
                    if (current == null || isBetterSnapped(candidate, current)) {
                        best = candidate
                    }
                }
            }
            return best
        }

        for (step in orderedSteps) {
            val exact = exactMatch(step) ?: continue
            val midOk = solver.canBuild(inRange.load(at = exact[1]))
            val firstOk = solver.canBuild(inRange.load(at = exact[0]))
            if (midOk && firstOk) return exact
        }
        for (step in orderedSteps) {
            val exact = exactMatch(step)
            if (exact != null) return exact
        }
        for (step in orderedSteps) {
            val snapped = snappedMatch(step)
            if (snapped != null) return snapped.indices
        }
        return listOf(max(3, end - 2), end - 1, end)
    }

    private fun isBetterSnapped(a: SnappedRampCandidate, b: SnappedRampCandidate): Boolean {
        if (a.unbuildable != b.unbuildable) return a.unbuildable < b.unbuildable
        if (a.plates != b.plates) return a.plates < b.plates
        return a.distance < b.distance
    }

    fun dumbbellHeroWarmups(
        firstWorkingLoad: Double,
        inRange: LoadRange
    ): List<SetTarget> {
        val first = inRange.indexAtOrBelow(firstWorkingLoad)
        if (first <= 0) return emptyList()
        val work = inRange.load(at = first)
        val warmupIndex = min(first - 1, inRange.indexAtOrBelow(work * 0.65))
        return listOf(SetTarget(load = inRange.load(at = warmupIndex), reps = 8, isWarmup = true))
    }

    fun warmups(
        forExercise: Exercise,
        firstWorkingLoad: Double,
        inRange: LoadRange,
        plates: List<Double>? = null,
        unit: WeightUnit? = null,
        pairs: Map<Double, Int>? = null,
        strictPlates: Boolean = false
    ): List<SetTarget> {
        if (forExercise.tier != ExerciseTier.heavyCompound) return emptyList()
        val first = inRange.indexAtOrBelow(firstWorkingLoad)
        val work = inRange.load(at = first)
        val effectiveUnit = unit ?: WeightUnit.lb
        val effectivePlates = BarbellPlateMath.normalizedPlates(
            plates ?: Gym.defaultBarPlates(effectiveUnit)
        )
        val solver = BarbellPlateMath.Solver(
            barWeight = inRange.minimum,
            plates = effectivePlates,
            maxTotal = work,
            pairs = pairs
        )
        val smallestPlate = effectivePlates.lastOrNull() ?: if (effectiveUnit == WeightUnit.kg) 1.25 else 2.5
        val microThreshold = if (effectiveUnit == WeightUnit.kg) 1.25 else 2.5
        val maxDist = max(smallestPlate * 2.0, work * 0.09)

        val poolIndices = if (strictPlates && effectivePlates.isNotEmpty()) {
            (0 until first).filter { solver.canBuild(inRange.load(at = it)) }
        } else {
            (0 until first).toList()
        }
        val warmupCount = min(4, poolIndices.size)
        val reps = listOf(10, 6, 4, 2)
        val ratios = listOf(0.0, 0.40, 0.60, 0.80)

        var previousPos = -1
        val sets = mutableListOf<SetTarget>()
        for (index in 0 until warmupCount) {
            val loPos = previousPos + 1
            val hiPos = poolIndices.size - (warmupCount - index)
            if (index == 0) {
                sets.add(SetTarget(load = inRange.load(at = poolIndices[loPos]), reps = reps[0], isWarmup = true))
                previousPos = loPos
                continue
            }
            val target = work * ratios[index]
            val proposedPos = (hiPos downTo loPos).firstOrNull { pos ->
                inRange.load(at = poolIndices[pos]) <= target + 1e-7
            } ?: loPos
            val baselinePos = min(max(proposedPos, loPos), hiPos)

            val candidatePositions = linkedSetOf(baselinePos)
            for (pos in loPos..hiPos) {
                if (abs(inRange.load(at = poolIndices[pos]) - target) <= maxDist + 1e-7) {
                    candidatePositions.add(pos)
                }
            }
            if (effectivePlates.isNotEmpty() && !strictPlates) {
                val anyBuildableInWindow = candidatePositions.any { pos ->
                    solver.canBuild(inRange.load(at = poolIndices[pos]))
                }
                if (!anyBuildableInWindow) {
                    for (pos in loPos..hiPos) {
                        if (solver.canBuild(inRange.load(at = poolIndices[pos]))) {
                            candidatePositions.add(pos)
                        }
                    }
                }
            }

            fun score(pos: Int): LoadScore {
                val load = inRange.load(at = poolIndices[pos])
                val dist = abs(load - target)
                val relDist = if (work > 0.0) dist / work else dist
                val above = if (load > target + 1e-7) 1 else 0
                val breakdown = solver.platesPerSide(load)
                return if (breakdown != null) {
                    val microPenalty = if (breakdown.any { it <= microThreshold + 1e-7 }) 1 else 0
                    LoadScore(0, microPenalty, breakdown.size, relDist, above)
                } else {
                    LoadScore(1, 1, 999, relDist, above)
                }
            }

            val nextPos = if (effectivePlates.isEmpty()) {
                baselinePos
            } else {
                candidatePositions.minByOrNull(::score) ?: baselinePos
            }
            sets.add(SetTarget(load = inRange.load(at = poolIndices[nextPos]), reps = reps[index], isWarmup = true))
            previousPos = nextPos
        }
        if (first == 0) {
            sets.add(SetTarget(load = work, reps = 6, isWarmup = true))
        }
        return sets
    }

    fun carriedStraightReps(
        forExercise: Exercise,
        history: List<TrainingSession>,
        before: Instant? = null
    ): Int? {
        var streakReps: Int? = null
        for (session in history) {
            if (session.plan.split == Split.light) continue
            val logged = session.completed.filter { it.exercise == forExercise && !it.actual.isWarmup }
            if (logged.isEmpty()) continue
            val lift = session.plan.lifts.firstOrNull { it.exercise == forExercise } ?: continue
            val heaviestIndex = logged.indices.maxWithOrNull { a, b ->
                val lhs = logged[a].actual
                val rhs = logged[b].actual
                if (lhs.load == rhs.load) lhs.reps.compareTo(rhs.reps) else lhs.load.compareTo(rhs.load)
            } ?: continue
            val heaviest = logged[heaviestIndex]
            if (before != null && heaviest.loggedAt.isAfter(before)) continue
            if (forExercise.isCore && heaviest.actual.load > 1e-7) {
                // Legacy weighted Core sets must not override new high-rep bodyweight Core prescriptions.
                return null
            }
            val prevTargets = lift.sets.filter { !it.isWarmup }
            val firstTarget = prevTargets.firstOrNull() ?: return null
            if (!prevTargets.all { it.reps == firstTarget.reps }) return null
            val prescribed = if (heaviestIndex in prevTargets.indices) prevTargets[heaviestIndex] else firstTarget
            val actual = heaviest.actual
            val wasMissedAtSameOrLowerLoad = actual.reps < prescribed.reps && actual.load <= prescribed.load + 1e-7
            val target = streakReps
            if (target != null) {
                if (actual.reps == target) {
                    if (actual.reps != prescribed.reps && !wasMissedAtSameOrLowerLoad) {
                        return target
                    }
                    if (prescribed.reps == target) {
                        continue
                    } else {
                        return null
                    }
                } else if (wasMissedAtSameOrLowerLoad && prescribed.reps == target) {
                    continue
                } else {
                    return null
                }
            } else {
                if (wasMissedAtSameOrLowerLoad) {
                    streakReps = prescribed.reps
                    continue
                }
                if (actual.reps != prescribed.reps) {
                    return actual.reps
                } else {
                    streakReps = actual.reps
                }
            }
        }
        return null
    }

    private fun nextDoubleProgressionReps(
        forExercise: Exercise,
        topLoad: Double,
        repRange: IntRange,
        history: List<TrainingSession>,
        unit: WeightUnit?
    ): Int {
        for (session in history) {
            if (session.plan.split == Split.light) continue
            val lift = session.plan.lifts.firstOrNull { it.exercise == forExercise } ?: continue
            val logged = session.completed.filter { it.exercise == forExercise && !it.actual.isWarmup }
            if (logged.isEmpty()) continue
            val tolerance = if (unit != null && session.plan.gym.unit != unit) 0.5 else 0.01
            val allMatchLoad = logged.all { entry ->
                val converted = unit?.let { session.plan.gym.unit.convert(entry.actual.load, to = it) }
                    ?: entry.actual.load
                abs(converted - topLoad) < tolerance
            }
            if (!allMatchLoad) return repRange.first
            val prevTargets = lift.sets.filter { !it.isWarmup }
            val prevTargetReps = prevTargets.firstOrNull()?.reps ?: repRange.first
            val achievedFloor = logged.minOfOrNull { it.actual.reps } ?: prevTargetReps
            val raisedLoad = prevTargets.isNotEmpty() &&
                logged.zip(prevTargets).all { (l, t) -> l.actual.load > t.load + 1e-7 }
            if (raisedLoad) {
                val clampedAchieved = min(max(achievedFloor, repRange.first), repRange.last)
                if (logged.size >= prevTargets.size && achievedFloor >= repRange.first) {
                    return min(repRange.last, clampedAchieved + 1)
                }
                return clampedAchieved
            }
            val effectiveBase = min(max(max(prevTargetReps, achievedFloor), repRange.first), repRange.last)
            if (logged.size >= prevTargets.size && logged.all { it.actual.reps >= prevTargetReps }) {
                return min(repRange.last, effectiveBase + 1)
            }
            return effectiveBase
        }
        return repRange.first
    }
}
