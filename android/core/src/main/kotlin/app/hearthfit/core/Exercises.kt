package app.hearthfit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs

@Serializable
enum class TrainingGroup(val rawValue: String) {
    @SerialName("Push") push("Push"),
    @SerialName("Pull") pull("Pull"),
    @SerialName("Legs") legs("Legs"),
    @SerialName("Core") core("Core");

    companion object {
        /**
         * Core finishers can accompany any split. They don't add a training
         * day or require a new weekly target in an existing log.
         */
        val splitGroups: List<TrainingGroup> = listOf(push, pull, legs)
    }
}

@Serializable
enum class Muscle(val rawValue: String) {
    @SerialName("Chest") chest("Chest"),
    @SerialName("Shoulders") shoulders("Shoulders"),
    @SerialName("Triceps") triceps("Triceps"),
    @SerialName("Back") back("Back"),
    @SerialName("Biceps") biceps("Biceps"),
    @SerialName("Core") core("Core"),
    @SerialName("Quads") quads("Quads"),
    @SerialName("Glutes") glutes("Glutes"),
    @SerialName("Hamstrings") hamstrings("Hamstrings"),
    @SerialName("Calves") calves("Calves");

    val group: TrainingGroup
        get() = when (this) {
            chest, shoulders, triceps -> TrainingGroup.push
            back, biceps -> TrainingGroup.pull
            core -> TrainingGroup.core
            quads, glutes, hamstrings, calves -> TrainingGroup.legs
        }
}

/**
 * One training method spans sessions. A Split identifies the workout that
 * actually happened, including one-off light and recovery-based workouts.
 */
@Serializable
enum class TrainingMethod(val rawValue: String) {
    @SerialName("Full body") fullBody("Full body"),
    @SerialName("Push / Pull / Legs") pushPullLegs("Push / Pull / Legs"),
    @SerialName("Upper / Lower") upperLower("Upper / Lower");

    val id: TrainingMethod get() = this

    val days: List<Split>
        get() = when (this) {
            fullBody -> listOf(Split.full)
            pushPullLegs -> listOf(Split.push, Split.pull, Split.legs)
            upperLower -> listOf(Split.upper, Split.lower)
        }

    fun after(day: Split): Split {
        val index = days.indexOf(day)
        if (index < 0) return days[0]
        return days[(index + 1) % days.size]
    }
}

@Serializable
enum class Split(val rawValue: String) {
    @SerialName("Push") push("Push"),
    @SerialName("Pull") pull("Pull"),
    @SerialName("Legs") legs("Legs"),
    @SerialName("Upper body") upper("Upper body"),
    @SerialName("Lower body") lower("Lower body"),
    @SerialName("Full body") full("Full body"),
    @SerialName("Fresh muscles") fresh("Fresh muscles"),
    @SerialName("Light day") light("Light day");

    val method: TrainingMethod?
        get() = when (this) {
            full -> TrainingMethod.fullBody
            push, pull, legs -> TrainingMethod.pushPullLegs
            upper, lower -> TrainingMethod.upperLower
            fresh, light -> null
        }

    val shortTitle: String
        get() = when (this) {
            upper -> "Upper"
            lower -> "Lower"
            fresh -> "Fresh"
            light -> "Light"
            else -> rawValue
        }

    val groups: List<TrainingGroup>
        get() = when (this) {
            push -> listOf(TrainingGroup.push)
            pull -> listOf(TrainingGroup.pull)
            legs, lower -> listOf(TrainingGroup.legs)
            upper -> listOf(TrainingGroup.push, TrainingGroup.pull)
            full, fresh, light -> TrainingGroup.splitGroups
        }
}

@Serializable
enum class Preference(val rawValue: String) {
    @SerialName("Preferred") preferred("Preferred"),
    @SerialName("Neutral") neutral("Neutral"),
    @SerialName("Less often") less("Less often"),
    @SerialName("Exclude") excluded("Exclude");

    val rank: Int
        get() = when (this) {
            preferred -> 0
            neutral -> 1
            less -> 2
            excluded -> 3
        }
}

@Serializable
enum class Exercise {
    benchPress, overheadPress, floorPress, shoulderPress, tricepsExtension, lateralRaise,
    pushUp, chestFly, tricepsKickback, pikePushUp, closeGripPushUp, plankUpDown,
    scapularPushUp, wallTricepsExtension, kneePushUp, wallPushUp, chestDip, tricepsDip,
    barbellRow, dumbbellRow, curl, pullUp, reverseFly, hammerCurl, shrug, pullover,
    pronePull, reverseSnowAngel, proneT, selfResistedCurl, floorRow, swimmer, birdDog, proneY,
    backSquat, deadlift, gobletSquat, dumbbellHinge, dumbbellBridge, weightedCalfRaise,
    squat, lunge, gluteBridge, calfRaise, lateralLunge, hamstringWalkout, singleLegHinge, donkeyKick,

    kettlebellSquat, kettlebellDeadlift, bandPullApart, bandCurl, cableCurl, cablePushdown,
    machineChestPress, latPulldown, seatedRow, legExtension, legCurl, legPress,

    crunch, bicycleCrunch, deadBug, lyingLegRaise, vUp, russianTwist,
    plankShoulderTap, sidePlankDip, mountainClimber, hangingKneeRaise, bandPallofPress,
    dumbbellBenchPress, floorFly, closeGripBenchPress, skullCrusher, arnoldPress, frontRaise, uprightRow,
    chinUp, singleArmRow, rearDeltRow, superman, concentrationCurl, reverseCurl, crossBodyCurl,
    frontSquat, barbellRDL, barbellHipThrust, bulgarianSplitSquat, dumbbellLunge, dumbbellSingleLegRDL, seatedCalfRaise,
    kettlebellSwing, kettlebellPress, kettlebellRow, bandChestPress, bandSquat,
    facePull, cableLateralRaise, legPressCalfRaise;

    val rawValue: String get() = name
    val id: String get() = rawValue

    val title: String
        get() = when (this) {
            benchPress -> "Bench press"
            overheadPress -> "Overhead press"
            floorPress -> "Dumbbell floor press"
            shoulderPress -> "Dumbbell shoulder press"
            tricepsExtension -> "Overhead triceps extension"
            lateralRaise -> "Lateral raise"
            pushUp -> "Push-up"
            chestFly -> "Dumbbell chest fly"
            tricepsKickback -> "Triceps kickback"
            pikePushUp -> "Pike push-up"
            closeGripPushUp -> "Close-grip push-up"
            plankUpDown -> "Plank up-down"
            scapularPushUp -> "Scapular push-up"
            wallTricepsExtension -> "Wall triceps extension"
            kneePushUp -> "Knee push-up"
            wallPushUp -> "Wall push-up"
            chestDip -> "Chest dip"
            tricepsDip -> "Triceps dip"
            barbellRow -> "Barbell row"
            pullUp -> "Pull-up"
            dumbbellRow -> "Dumbbell row"
            reverseFly -> "Reverse fly"
            curl -> "Dumbbell curl"
            hammerCurl -> "Hammer curl"
            shrug -> "Dumbbell shrug"
            pullover -> "Dumbbell pullover"
            pronePull -> "Prone pull-down"
            reverseSnowAngel -> "Reverse snow angel"
            proneT -> "Prone T raise"
            selfResistedCurl -> "Self-resisted curl"
            floorRow -> "Supine elbow row"
            swimmer -> "Prone swimmer"
            birdDog -> "Bird dog"
            proneY -> "Prone Y raise"
            backSquat -> "Back squat"
            deadlift -> "Deadlift"
            gobletSquat -> "Goblet squat"
            dumbbellHinge -> "Dumbbell Romanian deadlift"
            dumbbellBridge -> "Dumbbell glute bridge"
            weightedCalfRaise -> "Dumbbell calf raise"
            squat -> "Bodyweight squat"
            lunge -> "Reverse lunge"
            gluteBridge -> "Glute bridge"
            calfRaise -> "Calf raise"
            lateralLunge -> "Side lunge"
            hamstringWalkout -> "Hamstring walkout"
            singleLegHinge -> "Single-leg hinge"
            donkeyKick -> "Donkey kick"
            kettlebellSquat -> "Kettlebell goblet squat"
            kettlebellDeadlift -> "Kettlebell deadlift"
            bandPullApart -> "Band pull-apart"
            bandCurl -> "Resistance band curl"
            cableCurl -> "Cable curl"
            cablePushdown -> "Cable triceps pushdown"
            machineChestPress -> "Machine chest press"
            latPulldown -> "Lat pulldown"
            seatedRow -> "Seated cable row"
            legExtension -> "Leg extension"
            legCurl -> "Seated leg curl"
            legPress -> "Seated leg press"
            crunch -> "Crunch"
            bicycleCrunch -> "Bicycle crunch"
            deadBug -> "Dead bug"
            lyingLegRaise -> "Lying leg raise"
            vUp -> "V-up"
            russianTwist -> "Russian twist"
            plankShoulderTap -> "Plank shoulder tap"
            sidePlankDip -> "Side plank hip dip"
            mountainClimber -> "Mountain climber"
            hangingKneeRaise -> "Hanging knee raise"
            bandPallofPress -> "Band Pallof press"
            dumbbellBenchPress -> "Dumbbell bench press"
            floorFly -> "Dumbbell floor fly"
            closeGripBenchPress -> "Close-grip bench press"
            skullCrusher -> "Dumbbell skull crusher"
            arnoldPress -> "Arnold press"
            frontRaise -> "Dumbbell front raise"
            uprightRow -> "Dumbbell upright row"
            chinUp -> "Chin-up"
            singleArmRow -> "Single-arm dumbbell row"
            rearDeltRow -> "Wide-elbow dumbbell row"
            superman -> "Superman"
            concentrationCurl -> "Concentration curl"
            reverseCurl -> "Dumbbell reverse curl"
            crossBodyCurl -> "Cross-body hammer curl"
            frontSquat -> "Front squat"
            barbellRDL -> "Barbell Romanian deadlift"
            barbellHipThrust -> "Barbell hip thrust"
            bulgarianSplitSquat -> "Bulgarian split squat"
            dumbbellLunge -> "Dumbbell reverse lunge"
            dumbbellSingleLegRDL -> "Dumbbell single-leg RDL"
            seatedCalfRaise -> "Seated dumbbell calf raise"
            kettlebellSwing -> "Kettlebell swing"
            kettlebellPress -> "Kettlebell overhead press"
            kettlebellRow -> "Kettlebell row"
            bandChestPress -> "Resistance band chest press"
            bandSquat -> "Resistance band squat"
            facePull -> "Cable face pull"
            cableLateralRaise -> "Cable lateral raise"
            legPressCalfRaise -> "Leg press calf raise"
        }

    val muscle: Muscle
        get() = when (this) {
            benchPress, floorPress, pushUp, chestFly, wallPushUp, kneePushUp, chestDip,
            machineChestPress, dumbbellBenchPress, floorFly, bandChestPress -> Muscle.chest

            shoulderPress, overheadPress, lateralRaise, pikePushUp, scapularPushUp,
            arnoldPress, frontRaise, uprightRow, kettlebellPress, cableLateralRaise -> Muscle.shoulders

            closeGripPushUp, tricepsKickback, tricepsExtension, wallTricepsExtension, tricepsDip,
            cablePushdown, closeGripBenchPress, skullCrusher -> Muscle.triceps

            barbellRow, pullUp, dumbbellRow, reverseFly, pronePull, reverseSnowAngel, proneT,
            shrug, pullover, floorRow, proneY, latPulldown, seatedRow, bandPullApart, singleArmRow,
            rearDeltRow, superman, kettlebellRow, facePull -> Muscle.back

            curl, hammerCurl, selfResistedCurl, cableCurl, bandCurl,
            chinUp, concentrationCurl, reverseCurl, crossBodyCurl -> Muscle.biceps

            plankUpDown, birdDog, swimmer, crunch, bicycleCrunch, deadBug, lyingLegRaise,
            vUp, russianTwist, plankShoulderTap, sidePlankDip, mountainClimber, hangingKneeRaise,
            bandPallofPress -> Muscle.core

            backSquat, gobletSquat, squat, lunge, lateralLunge, kettlebellSquat, legPress, legExtension,
            frontSquat, bulgarianSplitSquat, dumbbellLunge, bandSquat -> Muscle.quads

            deadlift, dumbbellHinge, hamstringWalkout, singleLegHinge, kettlebellDeadlift, legCurl,
            barbellRDL, dumbbellSingleLegRDL -> Muscle.hamstrings

            gluteBridge, dumbbellBridge, donkeyKick, barbellHipThrust, kettlebellSwing -> Muscle.glutes

            calfRaise, weightedCalfRaise, seatedCalfRaise, legPressCalfRaise -> Muscle.calves
        }

    val gear: Set<Equipment>
        get() = when (this) {
            benchPress, closeGripBenchPress -> setOf(Equipment.barbell, Equipment.bench, Equipment.rack)
            backSquat, overheadPress, frontSquat -> setOf(Equipment.barbell, Equipment.rack)
            barbellHipThrust -> setOf(Equipment.barbell, Equipment.bench)
            deadlift, barbellRow, barbellRDL -> setOf(Equipment.barbell)
            pullUp, chinUp, hangingKneeRaise -> setOf(Equipment.pullUpBar)
            chestDip, tricepsDip -> setOf(Equipment.dipBar)
            kettlebellSquat, kettlebellDeadlift, kettlebellSwing, kettlebellPress, kettlebellRow ->
                setOf(Equipment.kettlebell)
            bandCurl, bandPullApart, bandPallofPress, bandChestPress, bandSquat ->
                setOf(Equipment.resistanceBand)
            cableCurl, cableLateralRaise -> setOf(Equipment.lowCable)
            cablePushdown, facePull -> setOf(Equipment.highCable)
            machineChestPress -> setOf(Equipment.chestPressMachine)
            latPulldown -> setOf(Equipment.latPulldownMachine)
            seatedRow -> setOf(Equipment.rowMachine)
            legPress, legPressCalfRaise -> setOf(Equipment.legPressMachine)
            legCurl -> setOf(Equipment.legCurlMachine)
            legExtension -> setOf(Equipment.legExtensionMachine)
            chestFly, pullover, dumbbellBenchPress, skullCrusher, concentrationCurl,
            bulgarianSplitSquat, seatedCalfRaise -> setOf(Equipment.dumbbells, Equipment.bench)
            floorPress, shoulderPress, lateralRaise, tricepsExtension, tricepsKickback,
            dumbbellRow, reverseFly, curl, hammerCurl, shrug, gobletSquat,
            dumbbellHinge, dumbbellBridge, weightedCalfRaise,
            floorFly, arnoldPress, frontRaise, uprightRow, singleArmRow, rearDeltRow,
            reverseCurl, crossBodyCurl, dumbbellLunge, dumbbellSingleLegRDL -> setOf(Equipment.dumbbells)
            else -> emptySet()
        }

    /**
     * Non-weighted high-rep core finisher woven into the end of each workout.
     */
    val isCore: Boolean get() = muscle == Muscle.core

    val heavy: Boolean get() = Equipment.barbell in gear

    val isDumbbellHero: Boolean get() = Equipment.dumbbells in gear && movement.heavy

    val allowsAddedWeight: Boolean
        get() = gear.isEmpty() || gear == setOf(Equipment.pullUpBar) || gear == setOf(Equipment.dipBar)

    val offersAddedWeight: Boolean get() = allowsAddedWeight && !isCore

    fun loadDisplay(load: Double, unit: WeightUnit): String {
        if (gear.any { it.isWeighted }) {
            return "${load.formatLoadLabel()} ${unit.rawValue}"
        }
        return if (abs(load) < 1e-7) "Bodyweight" else "+${load.formatLoadLabel()} ${unit.rawValue}"
    }

    /**
     * Group close variations so an alternate grip doesn't crowd out
     * another movement when there's room for only a handful of exercises.
     */
    val movement: Exercise
        get() = when (this) {
            floorPress, pushUp, kneePushUp, wallPushUp, machineChestPress,
            dumbbellBenchPress, bandChestPress -> benchPress
            floorFly -> chestFly
            shoulderPress, pikePushUp, arnoldPress, kettlebellPress -> overheadPress
            cableLateralRaise -> lateralRaise
            dumbbellRow, floorRow, seatedRow, singleArmRow, kettlebellRow -> barbellRow
            hammerCurl, selfResistedCurl, cableCurl, bandCurl,
            concentrationCurl, reverseCurl, crossBodyCurl -> curl
            gobletSquat, squat, kettlebellSquat, legPress, frontSquat, bandSquat -> backSquat
            bulgarianSplitSquat, dumbbellLunge -> lunge
            dumbbellHinge, singleLegHinge, kettlebellDeadlift,
            barbellRDL, dumbbellSingleLegRDL, kettlebellSwing -> deadlift
            bandPullApart, rearDeltRow, facePull -> reverseFly
            latPulldown, chinUp -> pullUp
            cablePushdown, skullCrusher -> tricepsExtension
            tricepsDip -> chestDip
            dumbbellBridge, barbellHipThrust -> gluteBridge
            weightedCalfRaise, seatedCalfRaise, legPressCalfRaise -> calfRaise
            else -> this
        }

    val perHand: Boolean
        get() = Equipment.dumbbells in gear && this !in SINGLE_DUMBBELL_LIFTS

    val equipmentLabel: String
        get() {
            if (heavy) return "Barbell"
            if (Equipment.dumbbells in gear) return if (perHand) "Dumbbells · each" else "One dumbbell"
            return when (gear.firstOrNull()) {
                Equipment.kettlebell -> "Kettlebell"
                Equipment.resistanceBand -> "Resistance band"
                Equipment.highCable -> "High cable"
                Equipment.lowCable -> "Low cable"
                Equipment.pullUpBar -> "Pull-up bar"
                Equipment.dipBar -> "Dip bar"
                null -> "Bodyweight"
                else -> "Machine"
            }
        }

    val weightInstructions: String
        get() = when {
            allowsAddedWeight -> "Enter only the weight you add to your bodyweight."
            heavy -> "Include the bar in the total."
            perHand -> "Enter the weight of one dumbbell."
            Equipment.dumbbells in gear -> "Enter the single dumbbell’s weight."
            Equipment.kettlebell in gear -> "Enter the weight of the kettlebell."
            else -> "Use the weight shown on this machine’s stack."
        }

    fun matchesLibrarySearch(query: String): Boolean {
        fun normalized(text: String): String =
            text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

        val term = normalized(query)
        if (term.isEmpty()) return true
        // "Rack" and "squat rack" find the rack. "Squat" alone should find
        // the movement without pulling in bench and overhead presses.
        val fields = mutableListOf(title, muscle.rawValue, equipmentLabel)
        if (isCore) {
            fields += listOf("Abs", "Abdominals", "Core finisher")
        }
        if (Equipment.dipBar in gear) {
            fields += listOf("${title}s", "Dip bars", "Parallel bars", "Weighted dips")
            if (this == tricepsDip) fields.add("Tricep dips")
        }
        when (this) {
            crunch -> fields += listOf("Crunches", "Sit-up")
            bicycleCrunch -> fields += listOf("Crunches", "Obliques")
            deadBug -> fields += listOf("Anti-extension")
            lyingLegRaise -> fields += listOf("Leg raises", "Lower abs")
            vUp -> fields += listOf("V-ups", "Jackknife")
            russianTwist -> fields += listOf("Obliques", "Rotation")
            plankShoulderTap -> fields += listOf("Plank", "Anti-rotation")
            sidePlankDip -> fields += listOf("Side plank", "Plank", "Obliques")
            mountainClimber -> fields += listOf("Mountain climbers", "Plank")
            hangingKneeRaise -> fields += listOf("Hanging leg raise", "Knee raises", "Lower abs")
            bandPallofPress -> fields += listOf("Pallof", "Anti-rotation", "Obliques")
            dumbbellBenchPress -> fields += listOf("DB bench")
            floorFly -> fields += listOf("Chest fly")
            closeGripBenchPress -> fields += listOf("CGBP", "Tricep bench")
            skullCrusher -> fields += listOf("Lying triceps extension", "Skull crushers")
            arnoldPress -> fields += listOf("Shoulder press", "Dumbbell press")
            frontRaise -> fields += listOf("Anterior delt")
            uprightRow -> fields += listOf("Traps", "Delts")
            chinUp -> fields += listOf("Chin-ups", "Underhand pull-up")
            singleArmRow -> fields += listOf("One-arm row", "Unilateral row")
            rearDeltRow -> fields += listOf("Rear delt row", "Upper back row")
            superman -> fields += listOf("Back extension", "Lower back")
            concentrationCurl -> fields += listOf("Seated curl", "Bicep curl")
            reverseCurl -> fields += listOf("Forearms", "Overhand curl")
            crossBodyCurl -> fields += listOf("Pinwheel curl", "Brachialis")
            frontSquat -> fields += listOf("Barbell front squat")
            barbellRDL -> fields += listOf("RDL", "Barbell RDL", "Hinge")
            barbellHipThrust -> fields += listOf("Hip thrusts", "Glute bridge")
            bulgarianSplitSquat -> fields += listOf("Split squat", "Rear foot elevated", "RFESS")
            dumbbellLunge -> fields += listOf("Lunges", "Walking lunge")
            dumbbellSingleLegRDL -> fields += listOf("Single-leg Romanian deadlift", "Single-leg hinge")
            seatedCalfRaise -> fields += listOf("Soleus", "Calf raises")
            kettlebellSwing -> fields += listOf("KB swing", "Russian swing", "Hinge")
            kettlebellPress -> fields += listOf("KB press", "Shoulder press")
            kettlebellRow -> fields += listOf("KB row", "One-arm row")
            bandChestPress -> fields += listOf("Band press")
            bandSquat -> fields += listOf("Banded squat")
            facePull -> fields += listOf("Face pulls", "Rear delt", "Rear delts")
            cableLateralRaise -> fields += listOf("Side raise", "Side delt")
            legPressCalfRaise -> fields += listOf("Machine calf raise", "Calf press")
            else -> Unit
        }
        return fields.any { normalized(it).contains(term) } ||
            gear.any { normalized(it.label).endsWith(term) }
    }

    companion object {
        private val SINGLE_DUMBBELL_LIFTS = setOf(
            gobletSquat,
            tricepsExtension,
            pullover,
            dumbbellBridge,
            singleArmRow,
            concentrationCurl,
            dumbbellSingleLegRDL
        )
    }
}
