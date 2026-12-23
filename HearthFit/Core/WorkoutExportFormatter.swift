import Foundation

struct WorkoutExportOptions: Equatable, Sendable {
    var includeWarmups: Bool
    var includeRPE: Bool

    init(includeWarmups: Bool = true, includeRPE: Bool = true) {
        self.includeWarmups = includeWarmups
        self.includeRPE = includeRPE
    }
}

struct ExportedSet: Equatable, Identifiable, Sendable {
    let id: String
    let index: Int
    let isWarmup: Bool
    let loadDisplay: String
    let reps: Int
    let rpe: Int?
}

struct WorkoutExportEntry: Equatable, Identifiable, Sendable {
    let id: String
    let label: String
    let canonicalName: String
    let equipmentNote: String?
    let supersetPartnerLabel: String?
    let isCore: Bool
    let sets: [ExportedSet]
}

struct WorkoutExportDocument: Equatable, Sendable {
    let title: String
    let subtitle: String
    let entries: [WorkoutExportEntry]
    let workingSetCount: Int
    let exerciseCount: Int
    let totalVolumeDisplay: String?
    let plainText: String
}

extension Exercise {
    /// Standard gym and equipment naming optimized for Bevel's exercise library matching.
    var bevelCanonicalName: String {
        switch self {
        // Barbell
        case .benchPress: "Barbell Bench Press"
        case .overheadPress: "Barbell Overhead Press"
        case .backSquat: "Barbell Back Squat"
        case .deadlift: "Barbell Deadlift"
        case .barbellRow: "Barbell Row"

        // Dumbbells
        case .floorPress: "Dumbbell Floor Press"
        case .shoulderPress: "Dumbbell Shoulder Press"
        case .tricepsExtension: "Dumbbell Overhead Triceps Extension"
        case .lateralRaise: "Dumbbell Lateral Raise"
        case .chestFly: "Dumbbell Chest Fly"
        case .tricepsKickback: "Dumbbell Triceps Kickback"
        case .dumbbellRow: "Dumbbell Row"
        case .reverseFly: "Dumbbell Reverse Fly"
        case .curl: "Dumbbell Curl"
        case .hammerCurl: "Dumbbell Hammer Curl"
        case .shrug: "Dumbbell Shrug"
        case .pullover: "Dumbbell Pullover"
        case .gobletSquat: "Dumbbell Goblet Squat"
        case .dumbbellHinge: "Dumbbell Romanian Deadlift"
        case .dumbbellBridge: "Dumbbell Glute Bridge"
        case .weightedCalfRaise: "Dumbbell Calf Raise"

        // Cables, Machines, Kettlebells, Bands
        case .cableCurl: "Cable Curl"
        case .cablePushdown: "Cable Triceps Pushdown"
        case .machineChestPress: "Machine Chest Press"
        case .latPulldown: "Lat Pulldown"
        case .seatedRow: "Seated Cable Row"
        case .legExtension: "Leg Extension"
        case .legCurl: "Seated Leg Curl"
        case .legPress: "Leg Press"
        case .kettlebellSquat: "Kettlebell Goblet Squat"
        case .kettlebellDeadlift: "Kettlebell Deadlift"
        case .bandPullApart: "Resistance Band Pull-Apart"
        case .bandCurl: "Resistance Band Curl"

        // Bodyweight, Bar, Core
        case .pushUp: "Push-Up"
        case .pikePushUp: "Pike Push-Up"
        case .closeGripPushUp: "Close-Grip Push-Up"
        case .kneePushUp: "Knee Push-Up"
        case .wallPushUp: "Wall Push-Up"
        case .scapularPushUp: "Scapular Push-Up"
        case .wallTricepsExtension: "Wall Triceps Extension"
        case .pullUp: "Pull-Up"
        case .chestDip: "Chest Dip"
        case .tricepsDip: "Triceps Dip"
        case .squat: "Bodyweight Squat"
        case .lunge: "Reverse Lunge"
        case .lateralLunge: "Side Lunge"
        case .gluteBridge: "Glute Bridge"
        case .calfRaise: "Standing Calf Raise"
        case .hamstringWalkout: "Hamstring Walkout"
        case .singleLegHinge: "Single-Leg Romanian Deadlift"
        case .donkeyKick: "Donkey Kick"
        case .pronePull: "Prone Pull-Down"
        case .reverseSnowAngel: "Reverse Snow Angel"
        case .proneT: "Prone T Raise"
        case .proneY: "Prone Y Raise"
        case .selfResistedCurl: "Self-Resisted Curl"
        case .floorRow: "Supine Elbow Row"
        case .plankUpDown: "Plank Up-Down"
        case .birdDog: "Bird Dog"
        case .swimmer: "Prone Swimmer"

        // Expanded Core
        case .crunch: "Crunch"
        case .bicycleCrunch: "Bicycle Crunch"
        case .deadBug: "Dead Bug"
        case .lyingLegRaise: "Lying Leg Raise"
        case .vUp: "V-Up"
        case .russianTwist: "Russian Twist"
        case .plankShoulderTap: "Plank Shoulder Tap"
        case .sidePlankDip: "Side Plank Hip Dip"
        case .mountainClimber: "Mountain Climber"
        case .hangingKneeRaise: "Hanging Knee Raise"
        case .bandPallofPress: "Resistance Band Pallof Press"

        // Expanded Push
        case .dumbbellBenchPress: "Dumbbell Bench Press"
        case .floorFly: "Dumbbell Floor Fly"
        case .closeGripBenchPress: "Close-Grip Barbell Bench Press"
        case .skullCrusher: "Dumbbell Skull Crusher"
        case .arnoldPress: "Arnold Press"
        case .frontRaise: "Dumbbell Front Raise"
        case .uprightRow: "Dumbbell Upright Row"

        // Expanded Pull
        case .chinUp: "Chin-Up"
        case .singleArmRow: "Single-Arm Dumbbell Row"
        case .rearDeltRow: "Wide-Elbow Dumbbell Row"
        case .superman: "Superman"
        case .concentrationCurl: "Dumbbell Concentration Curl"
        case .reverseCurl: "Dumbbell Reverse Curl"
        case .crossBodyCurl: "Cross-Body Hammer Curl"

        // Expanded Legs
        case .frontSquat: "Barbell Front Squat"
        case .barbellRDL: "Barbell Romanian Deadlift"
        case .barbellHipThrust: "Barbell Hip Thrust"
        case .bulgarianSplitSquat: "Bulgarian Split Squat"
        case .dumbbellLunge: "Dumbbell Reverse Lunge"
        case .dumbbellSingleLegRDL: "Dumbbell Single-Leg Romanian Deadlift"
        case .seatedCalfRaise: "Seated Dumbbell Calf Raise"

        // Expanded Stations
        case .kettlebellSwing: "Kettlebell Swing"
        case .kettlebellPress: "Kettlebell Overhead Press"
        case .kettlebellRow: "Single-Arm Kettlebell Row"
        case .bandChestPress: "Resistance Band Chest Press"
        case .bandSquat: "Resistance Band Squat"
        case .facePull: "Cable Face Pull"
        case .cableLateralRaise: "Cable Lateral Raise"
        case .legPressCalfRaise: "Leg Press Calf Raise"
        }
    }
}

enum WorkoutExportFormatter {
    private struct RawExerciseBlock {
        let id: String
        let exercise: Exercise
        let supersetID: UUID?
        let sets: [RawSet]
    }

    private struct RawSet {
        let id: String
        let isWarmup: Bool
        let load: Double
        let reps: Int
        let repsInReserve: Int?
    }

    static func format(
        session: TrainingSession,
        options: WorkoutExportOptions = .init(),
        calendar: Calendar = .current,
        locale: Locale = Locale(identifier: "en_US_POSIX")
    ) -> WorkoutExportDocument {
        let unit = session.plan.gym.unit
        let supersetByExercise: [Exercise: UUID] = Dictionary(
            session.plan.lifts.compactMap { lift in
                lift.supersetID.map { (lift.exercise, $0) }
            },
            uniquingKeysWith: { first, _ in first }
        )

        var orderedExercises: [Exercise] = []
        var setsByExercise: [Exercise: [RawSet]] = [:]

        for (offset, logged) in session.completed.enumerated() {
            if !options.includeWarmups && logged.actual.isWarmup { continue }
            if setsByExercise[logged.exercise] == nil {
                orderedExercises.append(logged.exercise)
                setsByExercise[logged.exercise] = []
            }
            let setID = logged.id?.uuidString ?? "\(session.id.uuidString)-\(offset)"
            setsByExercise[logged.exercise]?.append(
                RawSet(
                    id: setID,
                    isWarmup: logged.actual.isWarmup,
                    load: logged.actual.load,
                    reps: logged.actual.reps,
                    repsInReserve: logged.repsInReserve
                )
            )
        }

        let blocks: [RawExerciseBlock] = orderedExercises.compactMap { exercise in
            guard let rawSets = setsByExercise[exercise], !rawSets.isEmpty else { return nil }
            return RawExerciseBlock(
                id: "\(session.id.uuidString)-\(exercise.rawValue)",
                exercise: exercise,
                supersetID: supersetByExercise[exercise],
                sets: rawSets
            )
        }

        let dateString = formatDate(session.startedAt, calendar: calendar, locale: locale)
        let durationMinutes = sessionDurationMinutes(startedAt: session.startedAt, finishedAt: session.finishedAt)
        let title = "\(session.plan.split.rawValue) Workout — Hearth Fit"
        let headerTitle = durationMinutes.map { "\(title) (\($0) min)" } ?? title
        let subtitle = durationMinutes.map { "\(dateString) · \($0) min" } ?? dateString

        return buildDocument(
            title: title,
            headerLine: headerTitle,
            subtitleLine: dateString,
            documentSubtitle: subtitle,
            blocks: blocks,
            unit: unit,
            options: options,
            locale: locale
        )
    }

    static func format(
        routine: SavedRoutine,
        gym: Gym?,
        options: WorkoutExportOptions = .init()
    ) -> WorkoutExportDocument {
        let unit = routine.unit
        let blocks: [RawExerciseBlock] = routine.lifts.compactMap { lift in
            let filtered = options.includeWarmups ? lift.sets : lift.sets.filter { !$0.isWarmup }
            guard !filtered.isEmpty else { return nil }
            let rawSets = filtered.enumerated().map { idx, target in
                RawSet(
                    id: "\(lift.id.uuidString)-\(idx)",
                    isWarmup: target.isWarmup,
                    load: target.load,
                    reps: target.reps,
                    repsInReserve: nil
                )
            }
            return RawExerciseBlock(
                id: lift.id.uuidString,
                exercise: lift.exercise,
                supersetID: lift.supersetID,
                sets: rawSets
            )
        }

        let trimmed = routine.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let baseName = trimmed.isEmpty ? routine.split.rawValue : trimmed
        let title = baseName.lowercased().hasSuffix("routine")
            ? "\(baseName) — Hearth Fit"
            : "\(baseName) Routine — Hearth Fit"
        let subtitle = routine.minutes > 0
            ? "Saved routine · \(routine.minutes) min"
            : "Saved routine"
        let effectiveUnit = routine.lifts.isEmpty ? (gym?.unit ?? unit) : unit

        let unresolved = Set(routine.lifts.filter { $0.weightUnconfirmed == true }.map(\.exercise))

        return buildDocument(
            title: title,
            headerLine: title,
            subtitleLine: subtitle,
            documentSubtitle: subtitle,
            blocks: blocks,
            unit: effectiveUnit,
            unresolved: unresolved,
            options: options,
            locale: Locale(identifier: "en_US_POSIX")
        )
    }

    static func format(
        plan: WorkoutPlan,
        title customTitle: String? = nil,
        unresolved: Set<Exercise> = [],
        options: WorkoutExportOptions = .init()
    ) -> WorkoutExportDocument {
        let unit = plan.gym.unit
        let blocks: [RawExerciseBlock] = plan.lifts.enumerated().compactMap { liftOffset, lift in
            let filtered = options.includeWarmups ? lift.sets : lift.sets.filter { !$0.isWarmup }
            guard !filtered.isEmpty else { return nil }
            let rawSets = filtered.enumerated().map { idx, target in
                RawSet(
                    id: "plan-\(liftOffset)-\(lift.exercise.rawValue)-\(idx)",
                    isWarmup: target.isWarmup,
                    load: target.load,
                    reps: target.reps,
                    repsInReserve: nil
                )
            }
            return RawExerciseBlock(
                id: "plan-\(liftOffset)-\(lift.exercise.rawValue)",
                exercise: lift.exercise,
                supersetID: lift.supersetID,
                sets: rawSets
            )
        }

        let trimmed = customTitle?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let title = trimmed.isEmpty
            ? "\(plan.split.rawValue) Workout — Hearth Fit"
            : "\(trimmed) — Hearth Fit"
        let subtitle = plan.minutes > 0
            ? "Planned routine · \(plan.minutes) min"
            : "Planned routine"

        return buildDocument(
            title: title,
            headerLine: title,
            subtitleLine: subtitle,
            documentSubtitle: subtitle,
            blocks: blocks,
            unit: unit,
            unresolved: unresolved,
            options: options,
            locale: Locale(identifier: "en_US_POSIX")
        )
    }

    // MARK: - Helpers

    private static func buildDocument(
        title: String,
        headerLine: String,
        subtitleLine: String,
        documentSubtitle: String,
        blocks: [RawExerciseBlock],
        unit: WeightUnit,
        unresolved: Set<Exercise> = [],
        options: WorkoutExportOptions,
        locale: Locale
    ) -> WorkoutExportDocument {
        let labels = assignLabels(for: blocks)

        var entries: [WorkoutExportEntry] = []
        var workingSetCount = 0
        var totalVolume = 0.0

        for (index, block) in blocks.enumerated() {
            let assignment = labels[index]
            let isUnresolved = unresolved.contains(block.exercise)
            var warmupIndex = 0
            var workingIndex = 0
            var exportedSets: [ExportedSet] = []

            for rawSet in block.sets {
                let displayIndex: Int
                if rawSet.isWarmup {
                    warmupIndex += 1
                    displayIndex = warmupIndex
                } else {
                    workingIndex += 1
                    displayIndex = workingIndex
                    workingSetCount += 1
                    if !isUnresolved && rawSet.load.isFinite && rawSet.load > 0 && rawSet.reps >= 1 {
                        let multiplier = block.exercise.perHand ? 2.0 : 1.0
                        let contribution = rawSet.load * Double(rawSet.reps) * multiplier
                        if contribution.isFinite {
                            totalVolume += contribution
                        }
                    }
                }

                let safeReps = max(0, rawSet.reps)
                let rpe: Int? = {
                    guard options.includeRPE,
                          let rir = rawSet.repsInReserve,
                          (0...4).contains(rir)
                    else { return nil }
                    return 10 - rir
                }()

                exportedSets.append(
                    ExportedSet(
                        id: rawSet.id,
                        index: displayIndex,
                        isWarmup: rawSet.isWarmup,
                        loadDisplay: isUnresolved ? "Weight TBD" : formatLoad(rawSet.load, for: block.exercise, unit: unit),
                        reps: safeReps,
                        rpe: rpe
                    )
                )
            }

            entries.append(
                WorkoutExportEntry(
                    id: block.id,
                    label: assignment.label,
                    canonicalName: block.exercise.bevelCanonicalName,
                    equipmentNote: block.exercise.equipmentLabel,
                    supersetPartnerLabel: assignment.partnerLabel,
                    isCore: block.exercise.isCore,
                    sets: exportedSets
                )
            )
        }

        let safeVolume = (totalVolume.isFinite && totalVolume > 0) ? totalVolume : 0
        let totalVolumeDisplay = safeVolume > 0 ? formatVolume(safeVolume, unit: unit, locale: locale) : nil
        let exerciseCount = entries.count

        let plainText = renderPlainText(
            headerLine: headerLine,
            subtitleLine: subtitleLine,
            entries: entries,
            workingSetCount: workingSetCount,
            exerciseCount: exerciseCount,
            totalVolumeDisplay: totalVolumeDisplay
        )

        return WorkoutExportDocument(
            title: title,
            subtitle: documentSubtitle,
            entries: entries,
            workingSetCount: workingSetCount,
            exerciseCount: exerciseCount,
            totalVolumeDisplay: totalVolumeDisplay,
            plainText: plainText
        )
    }

    private struct LabelAssignment {
        let label: String
        let partnerLabel: String?
    }

    private static func assignLabels(for blocks: [RawExerciseBlock]) -> [LabelAssignment] {
        var counts: [UUID: Int] = [:]
        for block in blocks {
            if let id = block.supersetID {
                counts[id, default: 0] += 1
            }
        }

        var groupBySuperset: [UUID: Int] = [:]
        var membersBySuperset: [UUID: [Int]] = [:]
        var labelByIndex: [Int: String] = [:]
        var nextGroup = 1

        for (index, block) in blocks.enumerated() {
            if let id = block.supersetID, (counts[id] ?? 0) == 2 {
                let groupNumber: Int
                if let existing = groupBySuperset[id] {
                    groupNumber = existing
                } else {
                    groupNumber = nextGroup
                    groupBySuperset[id] = groupNumber
                    nextGroup += 1
                }
                let positionInPair = membersBySuperset[id, default: []].count
                let suffix = positionInPair == 0 ? "A" : "B"
                membersBySuperset[id, default: []].append(index)
                labelByIndex[index] = "\(groupNumber)\(suffix)"
            } else {
                labelByIndex[index] = "\(nextGroup)"
                nextGroup += 1
            }
        }

        var partnerByIndex: [Int: String] = [:]
        for (_, indices) in membersBySuperset where indices.count == 2 {
            let first = indices[0]
            let second = indices[1]
            if let secondLabel = labelByIndex[second] {
                partnerByIndex[first] = "Superset with \(secondLabel)"
            }
            if let firstLabel = labelByIndex[first] {
                partnerByIndex[second] = "Superset with \(firstLabel)"
            }
        }

        return blocks.indices.map { index in
            LabelAssignment(
                label: labelByIndex[index] ?? "\(index + 1)",
                partnerLabel: partnerByIndex[index]
            )
        }
    }

    private static func formatLoad(_ load: Double, for exercise: Exercise, unit: WeightUnit) -> String {
        let safeLoad = (load.isFinite && load >= 0) ? load : 0
        if exercise.perHand {
            return "\(safeLoad.loadLabel) \(unit.rawValue) each"
        }
        if exercise.gear.contains(.resistanceBand) {
            return "Resistance band"
        }
        if exercise.gear.contains(where: \.isWeighted) {
            return "\(safeLoad.loadLabel) \(unit.rawValue)"
        }
        if exercise.allowsAddedWeight {
            return safeLoad > 1e-7 ? "Bodyweight + \(safeLoad.loadLabel) \(unit.rawValue)" : "Bodyweight"
        }
        return "Bodyweight"
    }

    private static func renderPlainText(
        headerLine: String,
        subtitleLine: String,
        entries: [WorkoutExportEntry],
        workingSetCount: Int,
        exerciseCount: Int,
        totalVolumeDisplay: String?
    ) -> String {
        var lines: [String] = [headerLine, subtitleLine]

        for entry in entries {
            lines.append("")
            var tags: [String] = []
            if let partner = entry.supersetPartnerLabel {
                tags.append(partner)
            }
            if entry.isCore {
                tags.append("Core")
            }
            let suffix = tags.isEmpty ? "" : " (\(tags.joined(separator: " · ")))"
            lines.append("\(entry.label). \(entry.canonicalName)\(suffix)")

            for set in entry.sets {
                let prefix = set.isWarmup ? "Warm-up \(set.index)" : "Set \(set.index)"
                let repsText: String
                if set.loadDisplay == "Bodyweight" || set.loadDisplay == "Resistance band" {
                    repsText = "\(set.reps) \(set.reps == 1 ? "rep" : "reps")"
                } else {
                    repsText = "\(set.reps)"
                }
                let rpeSuffix = set.rpe.map { " (RPE \($0))" } ?? ""
                lines.append("   - \(prefix): \(set.loadDisplay) × \(repsText)\(rpeSuffix)")
            }
        }

        let setsLabel = workingSetCount == 1 ? "1 working set" : "\(workingSetCount) working sets"
        let exercisesLabel = exerciseCount == 1 ? "1 exercise" : "\(exerciseCount) exercises"
        var summaryParts = [setsLabel, exercisesLabel]
        if let totalVolumeDisplay {
            summaryParts.append("\(totalVolumeDisplay) total volume")
        }

        lines.append("")
        lines.append("Summary: \(summaryParts.joined(separator: " · "))")

        return lines
            .map { $0.replacingOccurrences(of: #"\s+$"#, with: "", options: .regularExpression) }
            .joined(separator: "\n")
    }

    private static func formatDate(_ date: Date, calendar: Calendar, locale: Locale) -> String {
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.locale = locale
        formatter.dateFormat = "MMM d, yyyy"
        return formatter.string(from: date)
    }

    private static func sessionDurationMinutes(startedAt: Date, finishedAt: Date?) -> Int? {
        guard let finishedAt else { return nil }
        let seconds = finishedAt.timeIntervalSince(startedAt)
        guard seconds.isFinite, seconds >= 0 else { return nil }
        let rounded = Int((seconds / 60.0).rounded())
        return rounded > 0 ? rounded : nil
    }

    private static func formatVolume(_ volume: Double, unit: WeightUnit, locale: Locale) -> String {
        let formatter = NumberFormatter()
        formatter.locale = locale.identifier == "en_US_POSIX" ? Locale(identifier: "en_US") : locale
        formatter.numberStyle = .decimal
        formatter.usesGroupingSeparator = true
        formatter.maximumFractionDigits = 0
        formatter.minimumFractionDigits = 0
        let formatted = formatter.string(from: NSNumber(value: volume.rounded())) ?? "\(Int(volume.rounded()))"
        return "\(formatted) \(unit.rawValue)"
    }
}
