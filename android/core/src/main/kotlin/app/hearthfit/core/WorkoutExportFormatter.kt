package app.hearthfit.core

import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.max

data class WorkoutExportOptions(
    val includeWarmups: Boolean = true,
    val includeRPE: Boolean = true
)

data class ExportedSet(
    val id: String,
    val index: Int,
    val isWarmup: Boolean,
    val loadDisplay: String,
    val reps: Int,
    val rpe: Int?
)

data class WorkoutExportEntry(
    val id: String,
    val label: String,
    val canonicalName: String,
    val equipmentNote: String?,
    val supersetPartnerLabel: String?,
    val isCore: Boolean,
    val sets: List<ExportedSet>
)

data class WorkoutExportDocument(
    val title: String,
    val subtitle: String,
    val entries: List<WorkoutExportEntry>,
    val workingSetCount: Int,
    val exerciseCount: Int,
    val totalVolumeDisplay: String?,
    val plainText: String
)

/**
 * Standard gym and equipment naming optimized for Bevel's exercise library matching.
 */
val Exercise.bevelCanonicalName: String
    get() = when (this) {
        // Barbell
        Exercise.benchPress -> "Barbell Bench Press"
        Exercise.overheadPress -> "Barbell Overhead Press"
        Exercise.backSquat -> "Barbell Back Squat"
        Exercise.deadlift -> "Barbell Deadlift"
        Exercise.barbellRow -> "Barbell Row"

        // Dumbbells
        Exercise.floorPress -> "Dumbbell Floor Press"
        Exercise.shoulderPress -> "Dumbbell Shoulder Press"
        Exercise.tricepsExtension -> "Dumbbell Overhead Triceps Extension"
        Exercise.lateralRaise -> "Dumbbell Lateral Raise"
        Exercise.chestFly -> "Dumbbell Chest Fly"
        Exercise.tricepsKickback -> "Dumbbell Triceps Kickback"
        Exercise.dumbbellRow -> "Dumbbell Row"
        Exercise.reverseFly -> "Dumbbell Reverse Fly"
        Exercise.curl -> "Dumbbell Curl"
        Exercise.hammerCurl -> "Dumbbell Hammer Curl"
        Exercise.shrug -> "Dumbbell Shrug"
        Exercise.pullover -> "Dumbbell Pullover"
        Exercise.gobletSquat -> "Dumbbell Goblet Squat"
        Exercise.dumbbellHinge -> "Dumbbell Romanian Deadlift"
        Exercise.dumbbellBridge -> "Dumbbell Glute Bridge"
        Exercise.weightedCalfRaise -> "Dumbbell Calf Raise"

        // Cables, Machines, Kettlebells, Bands
        Exercise.cableCurl -> "Cable Curl"
        Exercise.cablePushdown -> "Cable Triceps Pushdown"
        Exercise.machineChestPress -> "Machine Chest Press"
        Exercise.latPulldown -> "Lat Pulldown"
        Exercise.seatedRow -> "Seated Cable Row"
        Exercise.legExtension -> "Leg Extension"
        Exercise.legCurl -> "Seated Leg Curl"
        Exercise.legPress -> "Leg Press"
        Exercise.kettlebellSquat -> "Kettlebell Goblet Squat"
        Exercise.kettlebellDeadlift -> "Kettlebell Deadlift"
        Exercise.bandPullApart -> "Resistance Band Pull-Apart"
        Exercise.bandCurl -> "Resistance Band Curl"

        // Bodyweight, Bar, Core
        Exercise.pushUp -> "Push-Up"
        Exercise.pikePushUp -> "Pike Push-Up"
        Exercise.closeGripPushUp -> "Close-Grip Push-Up"
        Exercise.kneePushUp -> "Knee Push-Up"
        Exercise.wallPushUp -> "Wall Push-Up"
        Exercise.scapularPushUp -> "Scapular Push-Up"
        Exercise.wallTricepsExtension -> "Wall Triceps Extension"
        Exercise.pullUp -> "Pull-Up"
        Exercise.chestDip -> "Chest Dip"
        Exercise.tricepsDip -> "Triceps Dip"
        Exercise.squat -> "Bodyweight Squat"
        Exercise.lunge -> "Reverse Lunge"
        Exercise.lateralLunge -> "Side Lunge"
        Exercise.gluteBridge -> "Glute Bridge"
        Exercise.calfRaise -> "Standing Calf Raise"
        Exercise.hamstringWalkout -> "Hamstring Walkout"
        Exercise.singleLegHinge -> "Single-Leg Romanian Deadlift"
        Exercise.donkeyKick -> "Donkey Kick"
        Exercise.pronePull -> "Prone Pull-Down"
        Exercise.reverseSnowAngel -> "Reverse Snow Angel"
        Exercise.proneT -> "Prone T Raise"
        Exercise.proneY -> "Prone Y Raise"
        Exercise.selfResistedCurl -> "Self-Resisted Curl"
        Exercise.floorRow -> "Supine Elbow Row"
        Exercise.plankUpDown -> "Plank Up-Down"
        Exercise.birdDog -> "Bird Dog"
        Exercise.swimmer -> "Prone Swimmer"

        // Expanded Core
        Exercise.crunch -> "Crunch"
        Exercise.bicycleCrunch -> "Bicycle Crunch"
        Exercise.deadBug -> "Dead Bug"
        Exercise.lyingLegRaise -> "Lying Leg Raise"
        Exercise.vUp -> "V-Up"
        Exercise.russianTwist -> "Russian Twist"
        Exercise.plankShoulderTap -> "Plank Shoulder Tap"
        Exercise.sidePlankDip -> "Side Plank Hip Dip"
        Exercise.mountainClimber -> "Mountain Climber"
        Exercise.hangingKneeRaise -> "Hanging Knee Raise"
        Exercise.bandPallofPress -> "Resistance Band Pallof Press"

        // Expanded Push
        Exercise.dumbbellBenchPress -> "Dumbbell Bench Press"
        Exercise.floorFly -> "Dumbbell Floor Fly"
        Exercise.closeGripBenchPress -> "Close-Grip Barbell Bench Press"
        Exercise.skullCrusher -> "Dumbbell Skull Crusher"
        Exercise.arnoldPress -> "Arnold Press"
        Exercise.frontRaise -> "Dumbbell Front Raise"
        Exercise.uprightRow -> "Dumbbell Upright Row"

        // Expanded Pull
        Exercise.chinUp -> "Chin-Up"
        Exercise.singleArmRow -> "Single-Arm Dumbbell Row"
        Exercise.rearDeltRow -> "Wide-Elbow Dumbbell Row"
        Exercise.superman -> "Superman"
        Exercise.concentrationCurl -> "Dumbbell Concentration Curl"
        Exercise.reverseCurl -> "Dumbbell Reverse Curl"
        Exercise.crossBodyCurl -> "Cross-Body Hammer Curl"

        // Expanded Legs
        Exercise.frontSquat -> "Barbell Front Squat"
        Exercise.barbellRDL -> "Barbell Romanian Deadlift"
        Exercise.barbellHipThrust -> "Barbell Hip Thrust"
        Exercise.bulgarianSplitSquat -> "Bulgarian Split Squat"
        Exercise.dumbbellLunge -> "Dumbbell Reverse Lunge"
        Exercise.dumbbellSingleLegRDL -> "Dumbbell Single-Leg Romanian Deadlift"
        Exercise.seatedCalfRaise -> "Seated Dumbbell Calf Raise"

        // Expanded Stations
        Exercise.kettlebellSwing -> "Kettlebell Swing"
        Exercise.kettlebellPress -> "Kettlebell Overhead Press"
        Exercise.kettlebellRow -> "Single-Arm Kettlebell Row"
        Exercise.bandChestPress -> "Resistance Band Chest Press"
        Exercise.bandSquat -> "Resistance Band Squat"
        Exercise.facePull -> "Cable Face Pull"
        Exercise.cableLateralRaise -> "Cable Lateral Raise"
        Exercise.legPressCalfRaise -> "Leg Press Calf Raise"
    }

object WorkoutExportFormatter {
    private data class RawExerciseBlock(
        val id: String,
        val exercise: Exercise,
        val supersetID: UUID?,
        val sets: List<RawSet>
    )

    private data class RawSet(
        val id: String,
        val isWarmup: Boolean,
        val load: Double,
        val reps: Int,
        val repsInReserve: Int?
    )

    private data class LabelAssignment(
        val label: String,
        val partnerLabel: String?
    )

    private val trailingWhitespaceRegex = Regex("\\s+$")

    fun format(
        session: TrainingSession,
        options: WorkoutExportOptions = WorkoutExportOptions(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.US
    ): WorkoutExportDocument {
        val unit = session.plan.gym.unit
        val supersetByExercise = LinkedHashMap<Exercise, UUID>()
        for (lift in session.plan.lifts) {
            val id = lift.supersetID
            if (id != null && lift.exercise !in supersetByExercise) {
                supersetByExercise[lift.exercise] = id
            }
        }

        val orderedExercises = mutableListOf<Exercise>()
        val setsByExercise = LinkedHashMap<Exercise, MutableList<RawSet>>()
        val sessionIdStr = session.id.toString().uppercase()

        for ((offset, logged) in session.completed.withIndex()) {
            if (!options.includeWarmups && logged.actual.isWarmup) continue
            val list = setsByExercise.getOrPut(logged.exercise) {
                orderedExercises.add(logged.exercise)
                mutableListOf()
            }
            val setID = logged.id?.toString()?.uppercase() ?: "$sessionIdStr-$offset"
            list.add(
                RawSet(
                    id = setID,
                    isWarmup = logged.actual.isWarmup,
                    load = logged.actual.load,
                    reps = logged.actual.reps,
                    repsInReserve = logged.repsInReserve
                )
            )
        }

        val blocks = orderedExercises.mapNotNull { exercise ->
            val rawSets = setsByExercise[exercise]
            if (rawSets.isNullOrEmpty()) return@mapNotNull null
            RawExerciseBlock(
                id = "$sessionIdStr-${exercise.rawValue}",
                exercise = exercise,
                supersetID = supersetByExercise[exercise],
                sets = rawSets
            )
        }

        val dateString = formatDate(session.startedAt, zone, locale)
        val durationMinutes = sessionDurationMinutes(session.startedAt, session.finishedAt)
        val title = "${session.plan.split.rawValue} Workout \u2014 Hearth Fit"
        val headerTitle = durationMinutes?.let { "$title ($it min)" } ?: title
        val subtitle = durationMinutes?.let { "$dateString \u00B7 $it min" } ?: dateString

        return buildDocument(
            title = title,
            headerLine = headerTitle,
            subtitleLine = dateString,
            documentSubtitle = subtitle,
            blocks = blocks,
            unit = unit,
            unresolved = emptySet(),
            options = options,
            locale = locale
        )
    }

    fun format(
        routine: SavedRoutine,
        gym: Gym?,
        options: WorkoutExportOptions = WorkoutExportOptions()
    ): WorkoutExportDocument {
        val unit = routine.unit
        val blocks = routine.lifts.mapNotNull { lift ->
            val filtered = if (options.includeWarmups) lift.sets else lift.sets.filter { !it.isWarmup }
            if (filtered.isEmpty()) return@mapNotNull null
            val liftIdStr = lift.id.toString().uppercase()
            val rawSets = filtered.mapIndexed { idx, target ->
                RawSet(
                    id = "$liftIdStr-$idx",
                    isWarmup = target.isWarmup,
                    load = target.load,
                    reps = target.reps,
                    repsInReserve = null
                )
            }
            RawExerciseBlock(
                id = liftIdStr,
                exercise = lift.exercise,
                supersetID = lift.supersetID,
                sets = rawSets
            )
        }

        val trimmed = routine.name.trimSwiftWhitespace()
        val baseName = trimmed.ifEmpty { routine.split.rawValue }
        val title = if (baseName.lowercase().endsWith("routine")) {
            "$baseName \u2014 Hearth Fit"
        } else {
            "$baseName Routine \u2014 Hearth Fit"
        }
        val subtitle = if (routine.minutes > 0) {
            "Saved routine \u00B7 ${routine.minutes} min"
        } else {
            "Saved routine"
        }
        val effectiveUnit = if (routine.lifts.isEmpty()) (gym?.unit ?: unit) else unit
        val unresolved = routine.lifts
            .filter { it.weightUnconfirmed == true }
            .map { it.exercise }
            .toSet()

        return buildDocument(
            title = title,
            headerLine = title,
            subtitleLine = subtitle,
            documentSubtitle = subtitle,
            blocks = blocks,
            unit = effectiveUnit,
            unresolved = unresolved,
            options = options,
            locale = Locale.US
        )
    }

    fun format(
        plan: WorkoutPlan,
        title: String? = null,
        unresolved: Set<Exercise> = emptySet(),
        options: WorkoutExportOptions = WorkoutExportOptions()
    ): WorkoutExportDocument {
        val unit = plan.gym.unit
        val blocks = plan.lifts.mapIndexedNotNull { liftOffset, lift ->
            val filtered = if (options.includeWarmups) lift.sets else lift.sets.filter { !it.isWarmup }
            if (filtered.isEmpty()) return@mapIndexedNotNull null
            val rawSets = filtered.mapIndexed { idx, target ->
                RawSet(
                    id = "plan-$liftOffset-${lift.exercise.rawValue}-$idx",
                    isWarmup = target.isWarmup,
                    load = target.load,
                    reps = target.reps,
                    repsInReserve = null
                )
            }
            RawExerciseBlock(
                id = "plan-$liftOffset-${lift.exercise.rawValue}",
                exercise = lift.exercise,
                supersetID = lift.supersetID,
                sets = rawSets
            )
        }

        val trimmed = title?.trimSwiftWhitespace() ?: ""
        val documentTitle = if (trimmed.isEmpty()) {
            "${plan.split.rawValue} Workout \u2014 Hearth Fit"
        } else {
            "$trimmed \u2014 Hearth Fit"
        }
        val subtitle = if (plan.minutes > 0) {
            "Planned routine \u00B7 ${plan.minutes} min"
        } else {
            "Planned routine"
        }

        return buildDocument(
            title = documentTitle,
            headerLine = documentTitle,
            subtitleLine = subtitle,
            documentSubtitle = subtitle,
            blocks = blocks,
            unit = unit,
            unresolved = unresolved,
            options = options,
            locale = Locale.US
        )
    }

    private fun buildDocument(
        title: String,
        headerLine: String,
        subtitleLine: String,
        documentSubtitle: String,
        blocks: List<RawExerciseBlock>,
        unit: WeightUnit,
        unresolved: Set<Exercise>,
        options: WorkoutExportOptions,
        locale: Locale
    ): WorkoutExportDocument {
        val labels = assignLabels(blocks)

        val entries = mutableListOf<WorkoutExportEntry>()
        var workingSetCount = 0
        var totalVolume = 0.0

        for ((index, block) in blocks.withIndex()) {
            val assignment = labels[index]
            val isUnresolved = block.exercise in unresolved
            var warmupIndex = 0
            var workingIndex = 0
            val exportedSets = mutableListOf<ExportedSet>()

            for (rawSet in block.sets) {
                val displayIndex: Int
                if (rawSet.isWarmup) {
                    warmupIndex += 1
                    displayIndex = warmupIndex
                } else {
                    workingIndex += 1
                    displayIndex = workingIndex
                    workingSetCount += 1
                    if (!isUnresolved && rawSet.load.isFiniteDouble() && rawSet.load > 0.0 && rawSet.reps >= 1) {
                        val multiplier = if (block.exercise.perHand) 2.0 else 1.0
                        val contribution = rawSet.load * rawSet.reps.toDouble() * multiplier
                        if (contribution.isFiniteDouble()) {
                            totalVolume += contribution
                        }
                    }
                }

                val safeReps = max(0, rawSet.reps)
                val rpe = if (options.includeRPE && rawSet.repsInReserve != null && rawSet.repsInReserve in 0..4) {
                    10 - rawSet.repsInReserve
                } else {
                    null
                }

                exportedSets.add(
                    ExportedSet(
                        id = rawSet.id,
                        index = displayIndex,
                        isWarmup = rawSet.isWarmup,
                        loadDisplay = if (isUnresolved) "Weight TBD" else formatLoad(rawSet.load, block.exercise, unit),
                        reps = safeReps,
                        rpe = rpe
                    )
                )
            }

            entries.add(
                WorkoutExportEntry(
                    id = block.id,
                    label = assignment.label,
                    canonicalName = block.exercise.bevelCanonicalName,
                    equipmentNote = block.exercise.equipmentLabel,
                    supersetPartnerLabel = assignment.partnerLabel,
                    isCore = block.exercise.isCore,
                    sets = exportedSets
                )
            )
        }

        val safeVolume = if (totalVolume.isFiniteDouble() && totalVolume > 0.0) totalVolume else 0.0
        val totalVolumeDisplay = if (safeVolume > 0.0) formatVolume(safeVolume, unit, locale) else null
        val exerciseCount = entries.size

        val plainText = renderPlainText(
            headerLine = headerLine,
            subtitleLine = subtitleLine,
            entries = entries,
            workingSetCount = workingSetCount,
            exerciseCount = exerciseCount,
            totalVolumeDisplay = totalVolumeDisplay
        )

        return WorkoutExportDocument(
            title = title,
            subtitle = documentSubtitle,
            entries = entries,
            workingSetCount = workingSetCount,
            exerciseCount = exerciseCount,
            totalVolumeDisplay = totalVolumeDisplay,
            plainText = plainText
        )
    }

    private fun assignLabels(blocks: List<RawExerciseBlock>): List<LabelAssignment> {
        val counts = HashMap<UUID, Int>()
        for (block in blocks) {
            val id = block.supersetID
            if (id != null) {
                counts[id] = (counts[id] ?: 0) + 1
            }
        }

        val groupBySuperset = HashMap<UUID, Int>()
        val membersBySuperset = HashMap<UUID, MutableList<Int>>()
        val labelByIndex = HashMap<Int, String>()
        var nextGroup = 1

        for ((index, block) in blocks.withIndex()) {
            val id = block.supersetID
            if (id != null && (counts[id] ?: 0) == 2) {
                val groupNumber = groupBySuperset.getOrPut(id) {
                    val assigned = nextGroup
                    nextGroup += 1
                    assigned
                }
                val members = membersBySuperset.getOrPut(id) { mutableListOf() }
                val suffix = if (members.isEmpty()) "A" else "B"
                members.add(index)
                labelByIndex[index] = "$groupNumber$suffix"
            } else {
                labelByIndex[index] = "$nextGroup"
                nextGroup += 1
            }
        }

        val partnerByIndex = HashMap<Int, String>()
        for ((_, indices) in membersBySuperset) {
            if (indices.size != 2) continue
            val first = indices[0]
            val second = indices[1]
            labelByIndex[second]?.let { secondLabel ->
                partnerByIndex[first] = "Superset with $secondLabel"
            }
            labelByIndex[first]?.let { firstLabel ->
                partnerByIndex[second] = "Superset with $firstLabel"
            }
        }

        return blocks.indices.map { index ->
            LabelAssignment(
                label = labelByIndex[index] ?: "${index + 1}",
                partnerLabel = partnerByIndex[index]
            )
        }
    }

    private fun formatLoad(load: Double, exercise: Exercise, unit: WeightUnit): String {
        val safeLoad = if (load.isFiniteDouble() && load >= 0.0) load else 0.0
        if (exercise.perHand) {
            return "${safeLoad.formatLoadLabel()} ${unit.rawValue} each"
        }
        if (Equipment.resistanceBand in exercise.gear) {
            return "Resistance band"
        }
        if (exercise.gear.any { it.isWeighted }) {
            return "${safeLoad.formatLoadLabel()} ${unit.rawValue}"
        }
        if (exercise.allowsAddedWeight) {
            return if (safeLoad > 1e-7) {
                "Bodyweight + ${safeLoad.formatLoadLabel()} ${unit.rawValue}"
            } else {
                "Bodyweight"
            }
        }
        return "Bodyweight"
    }

    private fun renderPlainText(
        headerLine: String,
        subtitleLine: String,
        entries: List<WorkoutExportEntry>,
        workingSetCount: Int,
        exerciseCount: Int,
        totalVolumeDisplay: String?
    ): String {
        val lines = mutableListOf(headerLine, subtitleLine)

        for (entry in entries) {
            lines.add("")
            val tags = mutableListOf<String>()
            entry.supersetPartnerLabel?.let { tags.add(it) }
            if (entry.isCore) {
                tags.add("Core")
            }
            val suffix = if (tags.isEmpty()) "" else " (${tags.joinToString(" \u00B7 ")})"
            lines.add("${entry.label}. ${entry.canonicalName}$suffix")

            for (set in entry.sets) {
                val prefix = if (set.isWarmup) "Warm-up ${set.index}" else "Set ${set.index}"
                val repsText = if (set.loadDisplay == "Bodyweight" || set.loadDisplay == "Resistance band") {
                    "${set.reps} ${if (set.reps == 1) "rep" else "reps"}"
                } else {
                    "${set.reps}"
                }
                val rpeSuffix = set.rpe?.let { " (RPE $it)" } ?: ""
                lines.add("   - $prefix: ${set.loadDisplay} \u00D7 $repsText$rpeSuffix")
            }
        }

        val setsLabel = if (workingSetCount == 1) "1 working set" else "$workingSetCount working sets"
        val exercisesLabel = if (exerciseCount == 1) "1 exercise" else "$exerciseCount exercises"
        val summaryParts = mutableListOf(setsLabel, exercisesLabel)
        if (totalVolumeDisplay != null) {
            summaryParts.add("$totalVolumeDisplay total volume")
        }

        lines.add("")
        lines.add("Summary: ${summaryParts.joinToString(" \u00B7 ")}")

        return lines.joinToString("\n") { it.replace(trailingWhitespaceRegex, "") }
    }

    private fun formatDate(date: Instant, zone: ZoneId, locale: Locale): String {
        val formatter = DateTimeFormatter.ofPattern("MMM d, yyyy", locale).withZone(zone)
        return formatter.format(date)
    }

    private fun sessionDurationMinutes(startedAt: Instant, finishedAt: Instant?): Int? {
        val end = finishedAt ?: return null
        val seconds = end.secondsSince(startedAt)
        if (!seconds.isFiniteDouble() || seconds < 0.0) return null
        val rounded = (seconds / 60.0).swiftRounded().toInt()
        return if (rounded > 0) rounded else null
    }

    private fun formatVolume(volume: Double, unit: WeightUnit, locale: Locale): String {
        val effectiveLocale = if (locale == Locale.ROOT || locale.toString() == "en_US_POSIX") {
            Locale.US
        } else {
            locale
        }
        val formatter = NumberFormat.getIntegerInstance(effectiveLocale).apply {
            isGroupingUsed = true
        }
        val rounded = volume.swiftRounded().toLong()
        return "${formatter.format(rounded)} ${unit.rawValue}"
    }
}
