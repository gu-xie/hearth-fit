package app.hearthfit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import kotlin.math.abs

/**
 * Swift's Double.rounded() uses toNearestOrAwayFromZero, whereas Kotlin's
 * kotlin.math.round() uses IEEE round-to-nearest-even. Use this helper anywhere
 * Swift uses `.rounded()` to keep exact parity on .5 boundaries.
 */
internal fun Double.swiftRounded(): Double = roundAwayFromZero()

internal fun Instant.secondsSince(other: Instant): Double {
    return (epochSecond - other.epochSecond).toDouble() +
        (nano - other.nano).toDouble() / 1_000_000_000.0
}

internal fun Char.isSwiftNewline(): Boolean {
    return this == '\n' || this == '\r' || this == '\u000B' || this == '\u000C' ||
        this == '\u0085' || this == '\u2028' || this == '\u2029'
}

internal fun String.trimSwiftWhitespace(): String {
    return trim { it.isWhitespace() || it == '\u00A0' || it.isSwiftNewline() }
}

/**
 * Optional context for the first time a lift appears. Nothing here is
 * required to train. A known working set takes priority over these defaults.
 */
@Serializable
data class StrengthProfile(
    val experience: Experience = Experience.new,
    val age: AgeBand? = null,
    val sex: Sex? = null,
    @Serializable(with = SwiftMapSerializer::class)
    val references: Map<Exercise, StrengthReference> = emptyMap(),
    val preferredName: String? = null
) {
    @Serializable
    enum class Experience(val rawValue: String) {
        @SerialName("Getting started")
        new("Getting started"),

        @SerialName("Training regularly")
        regular("Training regularly"),

        @SerialName("Experienced")
        experienced("Experienced")
    }

    @Serializable
    enum class AgeBand(val rawValue: String) {
        @SerialName("Under 18")
        under18("Under 18"),

        @SerialName("18\u201339")
        young("18\u201339"),

        @SerialName("40\u201359")
        middle("40\u201359"),

        @SerialName("60+")
        older("60+")
    }

    @Serializable
    enum class Sex(val rawValue: String) {
        @SerialName("Female")
        female("Female"),

        @SerialName("Male")
        male("Male")
    }

    companion object {
        const val nameLimit: Int = 32
    }

    val normalized: StrengthProfile
        get() {
            val name = preferredName?.trimSwiftWhitespace() ?: ""
            return copy(preferredName = name.ifEmpty { null })
        }

    val isValid: Boolean
        get() {
            val name = preferredName
            if (name != null) {
                if (name.graphemeCount() > nameLimit || normalized.preferredName != name ||
                    name.any { it.isSwiftNewline() || it == '\t' }
                ) {
                    return false
                }
            }
            return references.all { (exercise, value) ->
                exercise.gear.any { it.isWeighted } && value.isValid
            }
        }

    /**
     * Product defaults for a first practice set, not measured strength
     * norms. The optional context only nudges this fallback. In particular
     * it never scales a weight someone has already lifted.
     */
    fun firstTrial(exercise: Exercise, unit: WeightUnit): Double? {
        if (age == AgeBand.under18) return null
        val base = exercise.trialWeight(unit) ?: return null
        val level = when (experience) {
            Experience.new -> 1.0
            Experience.regular -> 1.5
            Experience.experienced -> 2.0
        }
        val adjustment = when (age) {
            AgeBand.middle -> 0.9
            AgeBand.older -> 0.8
            else -> 1.0
        }
        val reference = when (sex) {
            Sex.female -> 0.9
            Sex.male -> 1.1
            null -> 1.0
        }
        return base * level * adjustment * reference
    }
}

@Serializable
data class StrengthReference(
    val load: Double,
    val unit: WeightUnit,
    val reps: Int
) {
    val isValid: Boolean
        get() = load.isFiniteDouble() &&
            load in 0.25..2000.0 &&
            reps in 1..999 &&
            abs((load * 100.0).swiftRounded() - load * 100.0) < 1e-7
}

data class ExerciseReference(
    val lift: Exercise,
    val scale: Double
)

data class BenchmarkFormula(
    val primary: List<Factor>,
    val fallbacks: List<ExerciseReference>,
    val ceiling: Ceiling?,
    val safety: Double
) {
    data class Factor(
        val lift: Exercise,
        val scale: Double,
        val weight: Double
    )

    data class Ceiling(
        val lb: Double,
        val kg: Double
    )
}

/**
 * Independent starter presets for common imperial and metric inventories.
 * All hand-held pairs are per hand. These numbers are never used for
 * unit conversion or to round a prior set up to the lightest weight.
 */
fun Exercise.trialWeight(unit: WeightUnit): Double? {
    val metric = unit == WeightUnit.kg
    return when (this) {
        Exercise.benchPress,
        Exercise.barbellRow,
        Exercise.backSquat,
        Exercise.closeGripBenchPress,
        Exercise.frontSquat,
        Exercise.barbellRDL,
        Exercise.barbellHipThrust -> if (metric) 20.0 else 45.0

        Exercise.overheadPress -> if (metric) 10.0 else 25.0
        Exercise.deadlift -> if (metric) 25.0 else 55.0

        Exercise.kettlebellSquat,
        Exercise.kettlebellDeadlift,
        Exercise.kettlebellSwing,
        Exercise.kettlebellRow -> if (metric) 8.0 else 15.0

        Exercise.kettlebellPress -> if (metric) 6.0 else 10.0

        Exercise.cableCurl,
        Exercise.cablePushdown,
        Exercise.facePull -> if (metric) 5.0 else 10.0

        Exercise.cableLateralRaise -> if (metric) 2.5 else 5.0

        Exercise.latPulldown,
        Exercise.machineChestPress,
        Exercise.seatedRow,
        Exercise.legExtension,
        Exercise.legCurl -> if (metric) 10.0 else 20.0

        Exercise.legPressCalfRaise -> if (metric) 15.0 else 30.0
        Exercise.legPress -> if (metric) 20.0 else 45.0

        Exercise.lateralRaise,
        Exercise.chestFly,
        Exercise.reverseFly,
        Exercise.tricepsKickback,
        Exercise.floorFly,
        Exercise.skullCrusher,
        Exercise.frontRaise,
        Exercise.reverseCurl -> if (metric) 2.5 else 5.0

        Exercise.floorPress,
        Exercise.shoulderPress,
        Exercise.curl,
        Exercise.hammerCurl,
        Exercise.tricepsExtension,
        Exercise.pullover,
        Exercise.weightedCalfRaise,
        Exercise.dumbbellBenchPress,
        Exercise.arnoldPress,
        Exercise.uprightRow,
        Exercise.rearDeltRow,
        Exercise.concentrationCurl,
        Exercise.crossBodyCurl,
        Exercise.bulgarianSplitSquat,
        Exercise.dumbbellLunge,
        Exercise.seatedCalfRaise -> if (metric) 5.0 else 10.0

        Exercise.dumbbellRow,
        Exercise.shrug,
        Exercise.dumbbellHinge,
        Exercise.gobletSquat,
        Exercise.dumbbellBridge,
        Exercise.singleArmRow,
        Exercise.dumbbellSingleLegRDL -> if (metric) 7.5 else 15.0

        else -> null
    }
}

/**
 * Biomechanical starting-weight transfer from familiar compound benchmarks
 * (bench press, back squat, deadlift). Factors reflect barbell totals vs.
 * per-hand dumbbells, displayed machine stacks, and safe small-joint ceilings.
 */
val Exercise.benchmarkFormula: BenchmarkFormula?
    get() {
        val safety = 0.92
        fun f(lift: Exercise, scale: Double, weight: Double) = BenchmarkFormula.Factor(lift, scale, weight)
        fun r(lift: Exercise, scale: Double) = ExerciseReference(lift, scale)
        fun c(lb: Double, kg: Double) = BenchmarkFormula.Ceiling(lb, kg)

        return when (this) {
            // Heavy / machine-supported (can go heavier or near benchmark)
            Exercise.legPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 1.35, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 1.15), r(Exercise.benchPress, 1.75)),
                ceiling = null,
                safety = safety
            )
            Exercise.deadlift -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 1.18, 1.0)),
                fallbacks = listOf(r(Exercise.benchPress, 1.50)),
                ceiling = null,
                safety = safety
            )
            Exercise.backSquat -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.82, 1.0)),
                fallbacks = listOf(r(Exercise.benchPress, 1.25)),
                ceiling = null,
                safety = safety
            )
            Exercise.benchPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.75, 0.5), f(Exercise.deadlift, 0.62, 0.5)),
                fallbacks = emptyList(),
                ceiling = null,
                safety = safety
            )
            Exercise.machineChestPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.80, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.60), r(Exercise.deadlift, 0.50)),
                ceiling = null,
                safety = safety
            )
            Exercise.barbellRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.55, 0.5), f(Exercise.benchPress, 0.75, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.62)),
                ceiling = null,
                safety = safety
            )
            Exercise.overheadPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.62, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.46), r(Exercise.deadlift, 0.38)),
                ceiling = null,
                safety = safety
            )
            Exercise.latPulldown, Exercise.seatedRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.68, 0.5), f(Exercise.deadlift, 0.46, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.54)),
                ceiling = null,
                safety = safety
            )
            Exercise.shrug -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.26, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.30), r(Exercise.benchPress, 0.36)),
                ceiling = null,
                safety = safety
            )
            Exercise.dumbbellBridge -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.38, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.44), r(Exercise.benchPress, 0.55)),
                ceiling = null,
                safety = safety
            )
            Exercise.weightedCalfRaise -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.24, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.20), r(Exercise.benchPress, 0.30)),
                ceiling = null,
                safety = safety
            )

            // Moderate compounds & bilateral cable/machine isolations
            Exercise.floorPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.36, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.27), r(Exercise.deadlift, 0.22)),
                ceiling = null,
                safety = safety
            )
            Exercise.shoulderPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.24, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.18), r(Exercise.deadlift, 0.15)),
                ceiling = null,
                safety = safety
            )
            Exercise.dumbbellRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.22, 0.5), f(Exercise.benchPress, 0.30, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.25)),
                ceiling = null,
                safety = safety
            )
            Exercise.gobletSquat -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.34, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.28), r(Exercise.benchPress, 0.42)),
                ceiling = null,
                safety = safety
            )
            Exercise.kettlebellSquat -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.28, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.24), r(Exercise.benchPress, 0.35)),
                ceiling = null,
                safety = safety
            )
            Exercise.dumbbellHinge -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.24, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.28), r(Exercise.benchPress, 0.35)),
                ceiling = null,
                safety = safety
            )
            Exercise.kettlebellDeadlift -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.32, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.38), r(Exercise.benchPress, 0.46)),
                ceiling = null,
                safety = safety
            )
            Exercise.legExtension -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.42, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.35), r(Exercise.benchPress, 0.52)),
                ceiling = null,
                safety = safety
            )
            Exercise.legCurl -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.32, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.38), r(Exercise.benchPress, 0.48)),
                ceiling = null,
                safety = safety
            )
            Exercise.cablePushdown -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.32, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.20), r(Exercise.backSquat, 0.24)),
                ceiling = null,
                safety = safety
            )
            Exercise.cableCurl -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.28, 0.5), f(Exercise.deadlift, 0.18, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.21)),
                ceiling = null,
                safety = safety
            )
            Exercise.tricepsExtension -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.24, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.16), r(Exercise.backSquat, 0.19)),
                ceiling = null,
                safety = safety
            )
            Exercise.pullover -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.28, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.18), r(Exercise.backSquat, 0.22)),
                ceiling = null,
                safety = safety
            )

            // Strict small-joint / long-lever isolations with explicit ceilings
            Exercise.curl -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.16, 0.5), f(Exercise.deadlift, 0.11, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.13)),
                ceiling = c(55.0, 25.0),
                safety = safety
            )
            Exercise.hammerCurl -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.19, 0.5), f(Exercise.deadlift, 0.13, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.15)),
                ceiling = c(65.0, 30.0),
                safety = safety
            )
            Exercise.chestFly -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.17, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.13), r(Exercise.deadlift, 0.11)),
                ceiling = c(45.0, 20.0),
                safety = safety
            )
            Exercise.lateralRaise -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.11, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.08), r(Exercise.deadlift, 0.07)),
                ceiling = c(30.0, 14.0),
                safety = safety
            )
            Exercise.tricepsKickback -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.11, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.08), r(Exercise.deadlift, 0.07)),
                ceiling = c(30.0, 14.0),
                safety = safety
            )
            Exercise.reverseFly -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.10, 0.5), f(Exercise.deadlift, 0.065, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.08)),
                ceiling = c(25.0, 12.0),
                safety = safety
            )

            // Expanded heavy barbell compounds
            Exercise.closeGripBenchPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.85, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.64), r(Exercise.deadlift, 0.53)),
                ceiling = null,
                safety = safety
            )
            Exercise.frontSquat -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.80, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.66), r(Exercise.benchPress, 1.00)),
                ceiling = null,
                safety = safety
            )
            Exercise.barbellRDL -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.72, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.85), r(Exercise.benchPress, 1.05)),
                ceiling = null,
                safety = safety
            )
            Exercise.barbellHipThrust -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.85, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 1.00), r(Exercise.benchPress, 1.25)),
                ceiling = null,
                safety = safety
            )

            // Expanded dumbbell, kettlebell, cable & machine lifts
            Exercise.dumbbellBenchPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.38, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.28), r(Exercise.deadlift, 0.23)),
                ceiling = null,
                safety = safety
            )
            Exercise.floorFly -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.17, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.13), r(Exercise.deadlift, 0.11)),
                ceiling = c(45.0, 20.0),
                safety = safety
            )
            Exercise.skullCrusher -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.14, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.11), r(Exercise.deadlift, 0.09)),
                ceiling = c(40.0, 18.0),
                safety = safety
            )
            Exercise.arnoldPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.21, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.16), r(Exercise.deadlift, 0.13)),
                ceiling = null,
                safety = safety
            )
            Exercise.frontRaise -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.11, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.08), r(Exercise.deadlift, 0.07)),
                ceiling = c(30.0, 14.0),
                safety = safety
            )
            Exercise.uprightRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.17, 0.5), f(Exercise.deadlift, 0.12, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.14)),
                ceiling = c(45.0, 20.0),
                safety = safety
            )
            Exercise.singleArmRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.24, 0.5), f(Exercise.benchPress, 0.32, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.27)),
                ceiling = null,
                safety = safety
            )
            Exercise.rearDeltRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.15, 0.5), f(Exercise.benchPress, 0.20, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.17)),
                ceiling = c(45.0, 20.0),
                safety = safety
            )
            Exercise.concentrationCurl -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.15, 0.5), f(Exercise.deadlift, 0.10, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.12)),
                ceiling = c(50.0, 22.0),
                safety = safety
            )
            Exercise.reverseCurl -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.12, 0.5), f(Exercise.deadlift, 0.08, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.10)),
                ceiling = c(40.0, 18.0),
                safety = safety
            )
            Exercise.crossBodyCurl -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.18, 0.5), f(Exercise.deadlift, 0.12, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.14)),
                ceiling = c(60.0, 28.0),
                safety = safety
            )
            Exercise.bulgarianSplitSquat -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.16, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.13), r(Exercise.benchPress, 0.20)),
                ceiling = null,
                safety = safety
            )
            Exercise.dumbbellLunge -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.18, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.15), r(Exercise.benchPress, 0.22)),
                ceiling = null,
                safety = safety
            )
            Exercise.dumbbellSingleLegRDL -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.18, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.21), r(Exercise.benchPress, 0.26)),
                ceiling = null,
                safety = safety
            )
            Exercise.seatedCalfRaise -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.20, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.17), r(Exercise.benchPress, 0.25)),
                ceiling = null,
                safety = safety
            )
            Exercise.kettlebellSwing -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.26, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.30), r(Exercise.benchPress, 0.38)),
                ceiling = null,
                safety = safety
            )
            Exercise.kettlebellPress -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.22, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.17), r(Exercise.deadlift, 0.14)),
                ceiling = null,
                safety = safety
            )
            Exercise.kettlebellRow -> BenchmarkFormula(
                primary = listOf(f(Exercise.deadlift, 0.22, 0.5), f(Exercise.benchPress, 0.30, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.25)),
                ceiling = null,
                safety = safety
            )
            Exercise.facePull -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.22, 0.5), f(Exercise.deadlift, 0.15, 0.5)),
                fallbacks = listOf(r(Exercise.backSquat, 0.18)),
                ceiling = c(80.0, 36.0),
                safety = safety
            )
            Exercise.cableLateralRaise -> BenchmarkFormula(
                primary = listOf(f(Exercise.benchPress, 0.10, 1.0)),
                fallbacks = listOf(r(Exercise.backSquat, 0.08), r(Exercise.deadlift, 0.07)),
                ceiling = c(30.0, 14.0),
                safety = safety
            )
            Exercise.legPressCalfRaise -> BenchmarkFormula(
                primary = listOf(f(Exercise.backSquat, 0.90, 1.0)),
                fallbacks = listOf(r(Exercise.deadlift, 0.75), r(Exercise.benchPress, 1.15)),
                ceiling = null,
                safety = safety
            )

            else -> null
        }
    }

/**
 * Calibrate a first practice load from a familiar movement.
 * Returns the primary benchmark factor when available.
 */
val Exercise.benchmarkReference: ExerciseReference?
    get() = benchmarkFormula?.primary?.firstOrNull()?.let { ExerciseReference(it.lift, it.scale) }

/**
 * A directly related variation takes precedence over a broader benchmark.
 */
val Exercise.alternativeReference: ExerciseReference?
    get() = when (this) {
        Exercise.shoulderPress -> ExerciseReference(Exercise.overheadPress, 0.30)
        Exercise.dumbbellRow -> ExerciseReference(Exercise.barbellRow, 0.30)
        Exercise.benchPress -> ExerciseReference(Exercise.floorPress, 1.5)
        Exercise.overheadPress -> ExerciseReference(Exercise.shoulderPress, 1.5)
        Exercise.barbellRow -> ExerciseReference(Exercise.dumbbellRow, 1.5)
        Exercise.deadlift -> ExerciseReference(Exercise.dumbbellHinge, 1.5)
        Exercise.backSquat -> ExerciseReference(Exercise.gobletSquat, 1.5)
        Exercise.curl -> ExerciseReference(Exercise.hammerCurl, 0.85)
        Exercise.hammerCurl -> ExerciseReference(Exercise.curl, 0.85)
        Exercise.closeGripBenchPress -> ExerciseReference(Exercise.benchPress, 0.85)
        Exercise.frontSquat -> ExerciseReference(Exercise.backSquat, 0.80)
        Exercise.barbellRDL -> ExerciseReference(Exercise.deadlift, 0.72)
        Exercise.barbellHipThrust -> ExerciseReference(Exercise.deadlift, 0.85)
        Exercise.dumbbellBenchPress -> ExerciseReference(Exercise.floorPress, 1.05)
        Exercise.floorFly -> ExerciseReference(Exercise.chestFly, 1.0)
        Exercise.skullCrusher -> ExerciseReference(Exercise.tricepsExtension, 0.50)
        Exercise.arnoldPress -> ExerciseReference(Exercise.shoulderPress, 0.88)
        Exercise.frontRaise -> ExerciseReference(Exercise.lateralRaise, 1.0)
        Exercise.uprightRow -> ExerciseReference(Exercise.shoulderPress, 0.75)
        Exercise.singleArmRow -> ExerciseReference(Exercise.dumbbellRow, 1.05)
        Exercise.rearDeltRow -> ExerciseReference(Exercise.dumbbellRow, 0.70)
        Exercise.concentrationCurl -> ExerciseReference(Exercise.curl, 0.90)
        Exercise.reverseCurl -> ExerciseReference(Exercise.curl, 0.75)
        Exercise.crossBodyCurl -> ExerciseReference(Exercise.hammerCurl, 0.95)
        Exercise.bulgarianSplitSquat -> ExerciseReference(Exercise.gobletSquat, 0.48)
        Exercise.dumbbellLunge -> ExerciseReference(Exercise.gobletSquat, 0.52)
        Exercise.dumbbellSingleLegRDL -> ExerciseReference(Exercise.dumbbellHinge, 0.75)
        Exercise.seatedCalfRaise -> ExerciseReference(Exercise.weightedCalfRaise, 0.85)
        Exercise.kettlebellSwing -> ExerciseReference(Exercise.kettlebellDeadlift, 0.80)
        Exercise.kettlebellPress -> ExerciseReference(Exercise.shoulderPress, 0.92)
        Exercise.kettlebellRow -> ExerciseReference(Exercise.dumbbellRow, 1.0)
        Exercise.cableLateralRaise -> ExerciseReference(Exercise.lateralRaise, 0.90)
        Exercise.legPressCalfRaise -> ExerciseReference(Exercise.legPress, 0.65)
        else -> null
    }
