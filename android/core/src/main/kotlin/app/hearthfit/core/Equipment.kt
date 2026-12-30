package app.hearthfit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Exact Swift `Double.rounded()` (round to nearest, ties away from zero).
 */
internal fun Double.roundAwayFromZero(): Double {
    if (!isFiniteDouble() || abs(this) >= 4_503_599_627_370_496.0) return this
    return if (this >= 0.0) {
        val f = floor(this)
        if (this - f >= 0.5) f + 1.0 else f
    } else {
        val c = ceil(this)
        if (c - this >= 0.5) c - 1.0 else c
    }
}

val Double.loadLabel: String
    get() = formatLoadLabel()

@Serializable
enum class WeightUnit(val rawValue: String) {
    @SerialName("lb") lb("lb"),
    @SerialName("kg") kg("kg");

    fun convert(value: Double, to: WeightUnit): Double {
        if (this == to) return value
        return if (this == lb) value * 0.45359237 else value / 0.45359237
    }
}

@Serializable
enum class Equipment(val rawValue: String) {
    @SerialName("barbell") barbell("barbell"),
    @SerialName("bench") bench("bench"),
    @SerialName("rack") rack("rack"),
    @SerialName("dumbbells") dumbbells("dumbbells"),
    @SerialName("pullUpBar") pullUpBar("pullUpBar"),
    @SerialName("dipBar") dipBar("dipBar"),
    @SerialName("kettlebell") kettlebell("kettlebell"),
    @SerialName("resistanceBand") resistanceBand("resistanceBand"),
    @SerialName("lowCable") lowCable("lowCable"),
    @SerialName("highCable") highCable("highCable"),
    @SerialName("chestPressMachine") chestPressMachine("chestPressMachine"),
    @SerialName("latPulldownMachine") latPulldownMachine("latPulldownMachine"),
    @SerialName("rowMachine") rowMachine("rowMachine"),
    @SerialName("legPressMachine") legPressMachine("legPressMachine"),
    @SerialName("legExtensionMachine") legExtensionMachine("legExtensionMachine"),
    @SerialName("legCurlMachine") legCurlMachine("legCurlMachine");

    val id: Equipment get() = this

    val label: String
        get() = when (this) {
            barbell -> "Barbell and plates"
            bench -> "Flat bench"
            rack -> "Squat rack"
            dumbbells -> "Dumbbells"
            pullUpBar -> "Pull-up bar"
            dipBar -> "Dip bar"
            kettlebell -> "Kettlebells"
            resistanceBand -> "Long resistance band"
            lowCable -> "Low cable"
            highCable -> "High cable"
            chestPressMachine -> "Chest press"
            latPulldownMachine -> "Lat pulldown"
            rowMachine -> "Seated row"
            legPressMachine -> "Leg press"
            legExtensionMachine -> "Leg extension"
            legCurlMachine -> "Seated leg curl"
        }

    val isWeighted: Boolean
        get() = when (this) {
            bench, rack, pullUpBar, dipBar, resistanceBand -> false
            else -> true
        }

    fun defaultRange(unit: WeightUnit): LoadRange? = when (this) {
        barbell -> Gym.defaultBar(unit)
        dumbbells -> Gym.defaultDumbbell(unit)
        kettlebell -> LoadRange.exact(
            if (unit == WeightUnit.lb) {
                listOf(5.0, 10.0, 15.0, 20.0, 25.0, 30.0, 35.0, 45.0, 55.0)
            } else {
                listOf(4.0, 6.0, 8.0, 12.0, 16.0, 20.0, 24.0, 28.0, 32.0)
            }
        )
        bench, rack, pullUpBar, dipBar, resistanceBand -> null
        else -> if (unit == WeightUnit.lb) {
            LoadRange(minimum = 5.0, increment = 5.0, maximum = 200.0)
        } else {
            LoadRange(minimum = 2.5, increment = 2.5, maximum = 100.0)
        }
    }
}

/**
 * Every index is an available load. An optional list represents uneven
 * jumps and single weights while keeping existing v1 ranges readable.
 */
@Serializable
data class LoadRange(
    val minimum: Double,
    val increment: Double,
    val maximum: Double,
    val available: List<Double>? = null
) {
    companion object {
        private fun valid(value: Double): Boolean =
            value.isFiniteDouble() &&
                value in 0.25..2000.0 &&
                abs(value * 100.0 - (value * 100.0).roundAwayFromZero()) < 1e-7

        fun exact(weights: List<Double>): LoadRange? {
            if (weights.isEmpty() || !weights.all(::valid)) return null
            val values = weights.map { (it * 100.0).roundAwayFromZero() / 100.0 }.toSet().sorted()
            val first = values.firstOrNull() ?: return null
            val last = values.lastOrNull() ?: return null
            return LoadRange(minimum = first, increment = 1.0, maximum = last, available = values)
        }
    }

    val isValid: Boolean
        get() {
            if (!valid(minimum) || !valid(maximum) || maximum < minimum) return false
            val avail = available ?: return valid(increment)
            return avail.firstOrNull() == minimum &&
                avail.lastOrNull() == maximum &&
                avail.all(::valid) &&
                avail.zipWithNext().all { (a, b) -> a < b }
        }

    val lastIndex: Int
        get() {
            available?.let { return max(0, it.size - 1) }
            return if (isValid) floor((maximum - minimum) / increment + 1e-8).toInt() else 0
        }

    fun load(at: Int): Double {
        val step = min(max(at, 0), lastIndex)
        available?.let { return if (it.isEmpty()) minimum else it[step] }
        return minimum + increment * step.toDouble()
    }

    fun indexAtOrBelow(value: Double): Int {
        if (!isValid || !value.isFiniteDouble()) return 0
        available?.let { list ->
            val idx = list.indexOfLast { it <= value + 1e-7 }
            return if (idx >= 0) idx else 0
        }
        val bounded = min(max(value, minimum), maximum)
        return floor((bounded - minimum) / increment + 1e-8).toInt()
    }

    fun contains(value: Double): Boolean =
        isValid && value.isFiniteDouble() && abs(load(at = indexAtOrBelow(value)) - value) < 1e-7

    fun next(after: Double): Double? {
        val index = indexAtOrBelow(after)
        if (!contains(after) || index >= lastIndex) return null
        return load(at = index + 1)
    }
}

@Serializable
data class Gym(
    @Serializable(with = UuidSerializer::class)
    val id: UUID = UUID.randomUUID(),
    val name: String,
    val equipment: Set<Equipment>,
    val unit: WeightUnit = WeightUnit.lb,
    val bar: LoadRange = defaultBar(unit),
    val dumbbell: LoadRange = defaultDumbbell(unit),
    val singleDumbbell: Boolean? = null,
    val barPlates: List<Double>? = null,
    // Omitted on older logs and at gyms with an unrestricted supply of each plate.
    @Serializable(with = DoubleIntMapSerializer::class)
    val barPlatePairs: Map<Double, Int>? = null,
    val usePlateIncrements: Boolean? = null,
    @Serializable(with = SwiftMapSerializer::class)
    val customRanges: Map<Equipment, LoadRange>? = null
) {
    constructor(name: String, equipment: Set<Equipment>) : this(
        id = UUID.randomUUID(),
        name = name,
        equipment = equipment,
        unit = WeightUnit.lb,
        bar = defaultBar(WeightUnit.lb),
        dumbbell = defaultDumbbell(WeightUnit.lb)
    )

    constructor(name: String, equipment: Set<Equipment>, unit: WeightUnit) : this(
        id = UUID.randomUUID(),
        name = name,
        equipment = equipment,
        unit = unit,
        bar = defaultBar(unit),
        dumbbell = defaultDumbbell(unit)
    )

    companion object {
        fun defaultBar(unit: WeightUnit): LoadRange =
            if (unit == WeightUnit.lb) {
                LoadRange(minimum = 45.0, increment = 5.0, maximum = 315.0)
            } else {
                LoadRange(minimum = 20.0, increment = 2.5, maximum = 140.0)
            }

        fun defaultBarPlates(unit: WeightUnit): List<Double> =
            if (unit == WeightUnit.lb) {
                listOf(45.0, 25.0, 10.0, 5.0, 2.5)
            } else {
                listOf(20.0, 15.0, 10.0, 5.0, 2.5, 1.25)
            }

        fun selectableBarPlates(unit: WeightUnit): List<Double> =
            if (unit == WeightUnit.lb) {
                listOf(45.0, 35.0, 25.0, 10.0, 5.0, 2.5, 1.25)
            } else {
                listOf(25.0, 20.0, 15.0, 10.0, 5.0, 2.5, 1.25, 0.5)
            }

        fun normalizeBarPlates(plates: List<Double>): List<Double>? {
            if (plates.isEmpty() || !plates.all(::isValidBarPlate)) return null
            return plates.map { (it * 100.0).roundAwayFromZero() / 100.0 }.toSet().sortedDescending()
        }

        private fun isValidBarPlate(value: Double): Boolean =
            value.isFiniteDouble() &&
                value in 0.25..100.0 &&
                abs(value * 100.0 - (value * 100.0).roundAwayFromZero()) < 1e-7

        fun plateList(plates: List<Double>): String {
            val groups = plates.groupBy { it }
            return groups.keys.sortedDescending().joinToString(" + ") { size ->
                val count = groups[size]?.size ?: 0
                if (count > 1) "$count × ${size.formatLoadLabel()}" else size.formatLoadLabel()
            }
        }

        fun defaultDumbbell(unit: WeightUnit): LoadRange =
            if (unit == WeightUnit.lb) {
                LoadRange(minimum = 5.0, increment = 5.0, maximum = 50.0)
            } else {
                LoadRange(minimum = 2.5, increment = 2.5, maximum = 25.0)
            }

        val starters: List<Gym>
            get() = listOf(
                Gym(name = "Full gym", equipment = Equipment.entries.toSet()),
                Gym(name = "Home gym", equipment = setOf(Equipment.dumbbells)),
                Gym(name = "Bodyweight", equipment = emptySet())
            )
    }

    val effectiveBarPlates: List<Double>
        get() = if (!barPlates.isNullOrEmpty()) barPlates else defaultBarPlates(unit)

    fun platesPerSide(forTotalLoad: Double): List<Double>? =
        BarbellPlateMath.platesPerSide(
            forTotalLoad = forTotalLoad,
            barWeight = bar.minimum,
            plates = effectiveBarPlates,
            pairs = barPlatePairs
        )

    fun plateBreakdownLabel(forTotalLoad: Double): String? =
        platesPerSide(forTotalLoad)?.let { plateBreakdownLabel(it) }

    fun plateBreakdownLabel(plates: List<Double>): String {
        if (plates.isEmpty()) return "Empty bar"
        return "${plateList(plates)} ${unit.rawValue} / side"
    }

    val isValid: Boolean
        get() {
            val validPlates = if (barPlates != null) {
                barPlates.isNotEmpty() &&
                    barPlates.all(::isValidBarPlate) &&
                    barPlates.zipWithNext().all { (a, b) -> a > b }
            } else {
                true
            }
            if (barPlatePairs != null) {
                if (barPlates == null ||
                    barPlates.toSet() != barPlatePairs.keys ||
                    !barPlatePairs.values.all { it in 1..99 }
                ) {
                    return false
                }
            }
            if (usePlateIncrements == true && (barPlates == null || bar.available != null)) {
                return false
            }
            return name.trim().isNotEmpty() &&
                bar.isValid &&
                dumbbell.isValid &&
                validPlates &&
                (customRanges?.all { (item, range) -> item.isWeighted && range.isValid } ?: true)
        }

    fun inventory(forItem: Equipment): LoadRange? = when (forItem) {
        Equipment.barbell -> bar
        Equipment.dumbbells -> dumbbell
        else -> customRanges?.get(forItem) ?: forItem.defaultRange(unit)
    }

    fun withInventory(range: LoadRange, forItem: Equipment): Gym {
        if (!forItem.isWeighted) return this
        return when (forItem) {
            Equipment.barbell -> copy(bar = range, usePlateIncrements = null)
            Equipment.dumbbells -> copy(dumbbell = range)
            else -> {
                val updated = (customRanges ?: emptyMap()) + (forItem to range)
                copy(customRanges = updated)
            }
        }
    }

    fun withSwitchedUnit(to: WeightUnit): Gym {
        if (to == unit) return this
        return copy(
            unit = to,
            bar = defaultBar(to),
            dumbbell = defaultDumbbell(to),
            barPlates = null,
            barPlatePairs = null,
            usePlateIncrements = null,
            customRanges = null
        )
    }

    fun restoringRanges(from: Gym): Gym {
        if (from.unit != unit) return this
        return copy(
            bar = from.bar,
            dumbbell = from.dumbbell,
            barPlates = from.barPlates,
            barPlatePairs = from.barPlatePairs,
            usePlateIncrements = from.usePlateIncrements,
            customRanges = from.customRanges
        )
    }

    val equipmentSummary: String
        get() {
            if (equipment.isEmpty()) return "No equipment"
            if (equipment == Equipment.entries.toSet()) return "Free weights, cables and machines"
            if (equipment == setOf(Equipment.dumbbells)) {
                return if (singleDumbbell == true) "One dumbbell" else "Dumbbells only"
            }
            if (equipment.size == 1) return equipment.first().label
            if (equipment == setOf(Equipment.pullUpBar, Equipment.dipBar)) return "Pull-up bar & dip bar"
            val free = setOf(
                Equipment.barbell, Equipment.bench, Equipment.rack, Equipment.dumbbells,
                Equipment.pullUpBar, Equipment.dipBar, Equipment.kettlebell
            )
            val cables = setOf(Equipment.resistanceBand, Equipment.lowCable, Equipment.highCable)
            val machines = setOf(
                Equipment.chestPressMachine, Equipment.latPulldownMachine, Equipment.rowMachine,
                Equipment.legPressMachine, Equipment.legExtensionMachine, Equipment.legCurlMachine
            )
            val parts = mutableListOf<String>()
            if (equipment.any { it in free }) parts.add("free weights")
            if (equipment.any { it in cables }) parts.add("bands & cables")
            if (equipment.any { it in machines }) parts.add("machines")
            val text = parts.joinToString(", ")
            return text.replaceFirstChar { it.uppercaseChar() }
        }

    fun range(forLift: Exercise): LoadRange? {
        val raw = forLift.gear.firstOrNull { it.isWeighted }?.let { inventory(it) } ?: return null
        return if (Equipment.barbell in forLift.gear) barbellRange else raw
    }

    val barbellRange: LoadRange
        get() {
            val plates = barPlates
            if (plates == null || !bar.isValid) return bar
            val solver = BarbellPlateMath.Solver(
                barWeight = bar.minimum,
                plates = plates,
                maxTotal = bar.maximum,
                pairs = barPlatePairs
            )
            if (usePlateIncrements == true) {
                return LoadRange.exact(solver.totals) ?: bar
            }
            // Preserve an explicitly limited list or an older gym's chosen step.
            val buildable = (0..bar.lastIndex).map { bar.load(at = it) }.filter { solver.canBuild(it) }
            return LoadRange.exact(buildable) ?: bar
        }

    val addedWeightStep: Double
        get() = if (unit == WeightUnit.lb) 2.5 else 1.25

    val addedWeightMaximum: Double
        get() = if (unit == WeightUnit.lb) 200.0 else 100.0

    fun allowsAddedWeight(load: Double): Boolean {
        if (load == 0.0) return true
        if (!load.isFiniteDouble() ||
            load < addedWeightStep - 1e-7 ||
            load > addedWeightMaximum + 1e-7
        ) {
            return false
        }
        val steps = load / addedWeightStep
        return abs(steps - steps.roundAwayFromZero()) < 1e-6
    }

    fun allowsLoad(load: Double, forLift: Exercise): Boolean {
        range(forLift)?.let { return it.contains(load) }
        if (forLift.allowsAddedWeight) return allowsAddedWeight(load)
        return load == 0.0
    }

    fun supports(lift: Exercise): Boolean =
        equipment.containsAll(lift.gear) && !(singleDumbbell == true && lift.perHand)
}

object BarbellPlateMath {
    /**
     * Find the fewest plates per side for every reachable load through maxTotal.
     */
    class Solver(
        barWeight: Double,
        plates: List<Double>,
        maxTotal: Double,
        pairs: Map<Double, Int>? = null
    ) {
        // Each link captures the stack at the time it was built. A later
        // improvement to a smaller sum must not reuse a plate already taken.
        private sealed class Stack {
            data object Empty : Stack()
            class Plate(val index: Int, val next: Stack) : Stack()
        }

        val barCents: Int
        val plateCents: List<Int>
        val gcdCents: Int
        val maxPerSideCents: Int
        private val dp: IntArray
        private val stacks: Array<Stack>
        private val inf: Int

        init {
            val bar = if (barWeight.isFiniteDouble()) (barWeight * 100.0).roundAwayFromZero().toInt() else 0
            barCents = bar
            val uniquePlates = plates
                .filter { it.isFiniteDouble() && it > 0.0 }
                .map { (it * 100.0).roundAwayFromZero().toInt() }
                .filter { it > 0 }
                .toSet()
                .sortedDescending()
            plateCents = uniquePlates
            val g = uniquePlates.fold(0, ::gcd)
            gcdCents = g
            val scaled = if (g > 0) uniquePlates.map { it / g } else emptyList()
            val maxTotalCents = if (maxTotal.isFiniteDouble()) (maxTotal * 100.0).roundAwayFromZero().toInt() else bar
            val maxDiff = max(0, maxTotalCents - bar)
            maxPerSideCents = maxDiff / 2
            val maxScaled = if (g > 0 && maxPerSideCents > 0) maxPerSideCents / g else 0
            val sentinel = maxScaled + 1
            inf = sentinel
            val dpArr = IntArray(maxScaled + 1) { sentinel }
            val stacksArr = Array<Stack>(maxScaled + 1) { Stack.Empty }
            dpArr[0] = 0
            // Prefer the larger denomination on ties. Ascending sums allow
            // unlimited reuse. Descending sums spend each available pair once.
            for (i in scaled.indices.reversed()) {
                val size = scaled[i]
                if (size > maxScaled) continue
                val limit = pairs?.let { it[uniquePlates[i].toDouble() / 100.0] ?: 0 }
                val passes = min(limit ?: 1, maxScaled / size)
                for (pass in 0 until max(0, passes)) {
                    if (limit == null) {
                        for (sum in size..maxScaled) {
                            if (dpArr[sum - size] + 1 <= dpArr[sum]) {
                                dpArr[sum] = dpArr[sum - size] + 1
                                stacksArr[sum] = Stack.Plate(i, stacksArr[sum - size])
                            }
                        }
                    } else {
                        for (sum in maxScaled downTo size) {
                            if (dpArr[sum - size] + 1 <= dpArr[sum]) {
                                dpArr[sum] = dpArr[sum - size] + 1
                                stacksArr[sum] = Stack.Plate(i, stacksArr[sum - size])
                            }
                        }
                    }
                }
            }
            dp = dpArr
            stacks = stacksArr
        }

        val totals: List<Double>
            get() = dp.indices.mapNotNull { index ->
                if (dp[index] < inf) (barCents + 2 * index * gcdCents).toDouble() / 100.0 else null
            }

        private fun scaledTarget(forTotalLoad: Double): Int? {
            if (!forTotalLoad.isFiniteDouble()) return null
            val totalCents = (forTotalLoad * 100.0).roundAwayFromZero().toInt()
            val diff = totalCents - barCents
            if (diff < 0 || diff % 2 != 0) return null
            if (diff == 0) return 0
            if (gcdCents <= 0) return null
            val perSideCents = diff / 2
            if (barCents + 2 * perSideCents != totalCents ||
                perSideCents > maxPerSideCents ||
                perSideCents % gcdCents != 0
            ) {
                return null
            }
            val target = perSideCents / gcdCents
            if (target >= dp.size || dp[target] >= inf) return null
            return target
        }

        fun canBuild(totalLoad: Double): Boolean = scaledTarget(totalLoad) != null

        fun plateCount(forTotalLoad: Double): Int? {
            val target = scaledTarget(forTotalLoad) ?: return null
            return dp[target]
        }

        fun platesPerSide(forTotalLoad: Double): List<Double>? {
            val target = scaledTarget(forTotalLoad) ?: return null
            if (target == 0) return emptyList()
            val result = mutableListOf<Double>()
            var stack = stacks[target]
            while (stack is Stack.Plate) {
                result.add(plateCents[stack.index].toDouble() / 100.0)
                stack = stack.next
            }
            return result
        }
    }

    fun normalizedPlates(plates: List<Double>): List<Double> =
        Gym.normalizeBarPlates(plates) ?: emptyList()

    fun platesPerSide(
        forTotalLoad: Double,
        barWeight: Double,
        plates: List<Double>,
        pairs: Map<Double, Int>? = null
    ): List<Double>? {
        if (!forTotalLoad.isFiniteDouble() || !barWeight.isFiniteDouble() || forTotalLoad < barWeight - 1e-7) {
            return null
        }
        if (abs(forTotalLoad - barWeight) < 1e-7) return emptyList()
        val solver = Solver(barWeight = barWeight, plates = plates, maxTotal = forTotalLoad, pairs = pairs)
        return solver.platesPerSide(forTotalLoad)
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = abs(a)
        var y = abs(b)
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x
    }
}
