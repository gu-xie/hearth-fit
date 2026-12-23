import Foundation

enum TrainingGroup: String, CaseIterable, Codable {
    case push = "Push"
    case pull = "Pull"
    case legs = "Legs"
}

enum Muscle: String, CaseIterable, Codable {
    case chest = "Chest", shoulders = "Shoulders", triceps = "Triceps"
    case back = "Back", biceps = "Biceps"
    case quads = "Quads", glutes = "Glutes", hamstrings = "Hamstrings", calves = "Calves"

    var group: TrainingGroup {
        switch self {
        case .chest, .shoulders, .triceps: .push
        case .back, .biceps: .pull
        case .quads, .glutes, .hamstrings, .calves: .legs
        }
    }
}

/// One training method spans sessions. A Split identifies the workout that
/// actually happened, including one-off light and recovery-based workouts.
enum TrainingMethod: String, Codable, CaseIterable, Identifiable {
    case fullBody = "Full body"
    case pushPullLegs = "Push / Pull / Legs"
    case upperLower = "Upper / Lower"

    var id: Self { self }

    var days: [Split] {
        switch self {
        case .fullBody: [.full]
        case .pushPullLegs: [.push, .pull, .legs]
        case .upperLower: [.upper, .lower]
        }
    }

    func after(_ day: Split) -> Split {
        guard let index = days.firstIndex(of: day) else { return days[0] }
        return days[(index + 1) % days.count]
    }
}

enum Split: String, Codable, CaseIterable {
    case push = "Push", pull = "Pull", legs = "Legs"
    case upper = "Upper body", lower = "Lower body", full = "Full body"
    case fresh = "Fresh muscles", light = "Light day"

    var method: TrainingMethod? {
        switch self {
        case .full: .fullBody
        case .push, .pull, .legs: .pushPullLegs
        case .upper, .lower: .upperLower
        case .fresh, .light: nil
        }
    }

    var shortTitle: String {
        switch self {
        case .upper: "Upper"
        case .lower: "Lower"
        case .fresh: "Fresh"
        case .light: "Light"
        default: rawValue
        }
    }

    var groups: [TrainingGroup] {
        switch self {
        case .push: [.push]
        case .pull: [.pull]
        case .legs, .lower: [.legs]
        case .upper: [.push, .pull]
        case .full, .fresh, .light: [.push, .pull, .legs]
        }
    }
}

enum Preference: String, CaseIterable, Codable {
    case preferred = "Preferred", neutral = "Neutral", less = "Less often", excluded = "Exclude"

    var rank: Int {
        switch self {
        case .preferred: 0
        case .neutral: 1
        case .less: 2
        case .excluded: 3
        }
    }
}

enum Exercise: String, CaseIterable, Codable, Identifiable {
    case benchPress, overheadPress, floorPress, shoulderPress, tricepsExtension, lateralRaise
    case pushUp, chestFly, tricepsKickback, pikePushUp, closeGripPushUp, plankUpDown
    case scapularPushUp, wallTricepsExtension, kneePushUp, wallPushUp, chestDip, tricepsDip
    case barbellRow, dumbbellRow, curl, pullUp, reverseFly, hammerCurl, shrug, pullover
    case pronePull, reverseSnowAngel, proneT, selfResistedCurl, floorRow, swimmer, birdDog, proneY
    case backSquat, deadlift, gobletSquat, dumbbellHinge, dumbbellBridge, weightedCalfRaise
    case squat, lunge, gluteBridge, calfRaise, lateralLunge, hamstringWalkout, singleLegHinge, donkeyKick

    case kettlebellSquat, kettlebellDeadlift, bandPullApart, bandCurl, cableCurl, cablePushdown
    case machineChestPress, latPulldown, seatedRow, legExtension, legCurl, legPress

    case crunch, bicycleCrunch, deadBug, lyingLegRaise, vUp, russianTwist
    case plankShoulderTap, sidePlankDip, mountainClimber, hangingKneeRaise, bandPallofPress
    case dumbbellBenchPress, floorFly, closeGripBenchPress, skullCrusher, arnoldPress, frontRaise, uprightRow
    case chinUp, singleArmRow, rearDeltRow, superman, concentrationCurl, reverseCurl, crossBodyCurl
    case frontSquat, barbellRDL, barbellHipThrust, bulgarianSplitSquat, dumbbellLunge, dumbbellSingleLegRDL, seatedCalfRaise
    case kettlebellSwing, kettlebellPress, kettlebellRow, bandChestPress, bandSquat
    case facePull, cableLateralRaise, legPressCalfRaise

    var id: String { rawValue }
    var title: String {
        switch self {
        case .benchPress: "Bench press"
        case .overheadPress: "Overhead press"
        case .floorPress: "Dumbbell floor press"
        case .shoulderPress: "Dumbbell shoulder press"
        case .tricepsExtension: "Overhead triceps extension"
        case .lateralRaise: "Lateral raise"
        case .pushUp: "Push-up"
        case .chestFly: "Dumbbell chest fly"
        case .tricepsKickback: "Triceps kickback"
        case .pikePushUp: "Pike push-up"
        case .closeGripPushUp: "Close-grip push-up"
        case .plankUpDown: "Plank up-down"
        case .scapularPushUp: "Scapular push-up"
        case .wallTricepsExtension: "Wall triceps extension"
        case .kneePushUp: "Knee push-up"
        case .wallPushUp: "Wall push-up"
        case .chestDip: "Chest dip"
        case .tricepsDip: "Triceps dip"
        case .barbellRow: "Barbell row"
        case .pullUp: "Pull-up"
        case .dumbbellRow: "Dumbbell row"
        case .reverseFly: "Reverse fly"
        case .curl: "Dumbbell curl"
        case .hammerCurl: "Hammer curl"
        case .shrug: "Dumbbell shrug"
        case .pullover: "Dumbbell pullover"
        case .pronePull: "Prone pull-down"
        case .reverseSnowAngel: "Reverse snow angel"
        case .proneT: "Prone T raise"
        case .selfResistedCurl: "Self-resisted curl"
        case .floorRow: "Supine elbow row"
        case .swimmer: "Prone swimmer"
        case .birdDog: "Bird dog"
        case .proneY: "Prone Y raise"
        case .backSquat: "Back squat"
        case .deadlift: "Deadlift"
        case .gobletSquat: "Goblet squat"
        case .dumbbellHinge: "Dumbbell Romanian deadlift"
        case .dumbbellBridge: "Dumbbell glute bridge"
        case .weightedCalfRaise: "Dumbbell calf raise"
        case .squat: "Bodyweight squat"
        case .lunge: "Reverse lunge"
        case .gluteBridge: "Glute bridge"
        case .calfRaise: "Calf raise"
        case .lateralLunge: "Side lunge"
        case .hamstringWalkout: "Hamstring walkout"
        case .singleLegHinge: "Single-leg hinge"
        case .donkeyKick: "Donkey kick"
        case .kettlebellSquat: "Kettlebell goblet squat"
        case .kettlebellDeadlift: "Kettlebell deadlift"
        case .bandPullApart: "Band pull-apart"
        case .bandCurl: "Resistance band curl"
        case .cableCurl: "Cable curl"
        case .cablePushdown: "Cable triceps pushdown"
        case .machineChestPress: "Machine chest press"
        case .latPulldown: "Lat pulldown"
        case .seatedRow: "Seated cable row"
        case .legExtension: "Leg extension"
        case .legCurl: "Seated leg curl"
        case .legPress: "Seated leg press"
        case .crunch: "Crunch"
        case .bicycleCrunch: "Bicycle crunch"
        case .deadBug: "Dead bug"
        case .lyingLegRaise: "Lying leg raise"
        case .vUp: "V-up"
        case .russianTwist: "Russian twist"
        case .plankShoulderTap: "Plank shoulder tap"
        case .sidePlankDip: "Side plank hip dip"
        case .mountainClimber: "Mountain climber"
        case .hangingKneeRaise: "Hanging knee raise"
        case .bandPallofPress: "Band Pallof press"
        case .dumbbellBenchPress: "Dumbbell bench press"
        case .floorFly: "Dumbbell floor fly"
        case .closeGripBenchPress: "Close-grip bench press"
        case .skullCrusher: "Dumbbell skull crusher"
        case .arnoldPress: "Arnold press"
        case .frontRaise: "Dumbbell front raise"
        case .uprightRow: "Dumbbell upright row"
        case .chinUp: "Chin-up"
        case .singleArmRow: "Single-arm dumbbell row"
        case .rearDeltRow: "Wide-elbow dumbbell row"
        case .superman: "Superman"
        case .concentrationCurl: "Concentration curl"
        case .reverseCurl: "Dumbbell reverse curl"
        case .crossBodyCurl: "Cross-body hammer curl"
        case .frontSquat: "Front squat"
        case .barbellRDL: "Barbell Romanian deadlift"
        case .barbellHipThrust: "Barbell hip thrust"
        case .bulgarianSplitSquat: "Bulgarian split squat"
        case .dumbbellLunge: "Dumbbell reverse lunge"
        case .dumbbellSingleLegRDL: "Dumbbell single-leg RDL"
        case .seatedCalfRaise: "Seated dumbbell calf raise"
        case .kettlebellSwing: "Kettlebell swing"
        case .kettlebellPress: "Kettlebell overhead press"
        case .kettlebellRow: "Kettlebell row"
        case .bandChestPress: "Resistance band chest press"
        case .bandSquat: "Resistance band squat"
        case .facePull: "Cable face pull"
        case .cableLateralRaise: "Cable lateral raise"
        case .legPressCalfRaise: "Leg press calf raise"
        }
    }

    var muscle: Muscle {
        switch self {
        case .benchPress, .floorPress, .pushUp, .chestFly, .wallPushUp, .kneePushUp, .chestDip,
             .machineChestPress, .dumbbellBenchPress, .floorFly, .bandChestPress: .chest
        case .shoulderPress, .overheadPress, .lateralRaise, .pikePushUp, .plankUpDown, .scapularPushUp,
             .plankShoulderTap, .sidePlankDip, .bandPallofPress, .arnoldPress, .frontRaise, .uprightRow,
             .kettlebellPress, .cableLateralRaise: .shoulders
        case .closeGripPushUp, .tricepsKickback, .tricepsExtension, .wallTricepsExtension, .tricepsDip,
             .cablePushdown, .closeGripBenchPress, .skullCrusher: .triceps
        case .barbellRow, .pullUp, .dumbbellRow, .reverseFly, .pronePull, .reverseSnowAngel, .proneT,
             .shrug, .pullover, .floorRow, .swimmer, .birdDog, .proneY, .latPulldown, .seatedRow,
             .bandPullApart, .crunch, .deadBug, .russianTwist, .hangingKneeRaise, .singleArmRow,
             .rearDeltRow, .superman, .kettlebellRow, .facePull: .back
        case .curl, .hammerCurl, .selfResistedCurl, .cableCurl, .bandCurl,
             .chinUp, .concentrationCurl, .reverseCurl, .crossBodyCurl: .biceps
        case .backSquat, .gobletSquat, .squat, .lunge, .lateralLunge, .kettlebellSquat, .legPress,
             .legExtension, .bicycleCrunch, .lyingLegRaise, .vUp, .mountainClimber,
             .frontSquat, .bulgarianSplitSquat, .dumbbellLunge, .bandSquat: .quads
        case .deadlift, .dumbbellHinge, .hamstringWalkout, .singleLegHinge, .kettlebellDeadlift, .legCurl,
             .barbellRDL, .dumbbellSingleLegRDL: .hamstrings
        case .gluteBridge, .dumbbellBridge, .donkeyKick, .barbellHipThrust, .kettlebellSwing: .glutes
        case .calfRaise, .weightedCalfRaise, .seatedCalfRaise, .legPressCalfRaise: .calves
        }
    }

    var gear: Set<Equipment> {
        switch self {
        case .benchPress, .closeGripBenchPress: [.barbell, .bench, .rack]
        case .backSquat, .overheadPress, .frontSquat: [.barbell, .rack]
        case .barbellHipThrust: [.barbell, .bench]
        case .deadlift, .barbellRow, .barbellRDL: [.barbell]
        case .pullUp, .chinUp, .hangingKneeRaise: [.pullUpBar]
        case .chestDip, .tricepsDip: [.dipBar]
        case .kettlebellSquat, .kettlebellDeadlift, .kettlebellSwing, .kettlebellPress, .kettlebellRow: [.kettlebell]
        case .bandCurl, .bandPullApart, .bandPallofPress, .bandChestPress, .bandSquat: [.resistanceBand]
        case .cableCurl, .cableLateralRaise: [.lowCable]
        case .cablePushdown, .facePull: [.highCable]
        case .machineChestPress: [.chestPressMachine]
        case .latPulldown: [.latPulldownMachine]
        case .seatedRow: [.rowMachine]
        case .legPress, .legPressCalfRaise: [.legPressMachine]
        case .legCurl: [.legCurlMachine]
        case .legExtension: [.legExtensionMachine]
        case .chestFly, .pullover, .dumbbellBenchPress, .skullCrusher, .concentrationCurl,
             .bulgarianSplitSquat, .seatedCalfRaise: [.dumbbells, .bench]
        case .floorPress, .shoulderPress, .lateralRaise, .tricepsExtension, .tricepsKickback,
             .dumbbellRow, .reverseFly, .curl, .hammerCurl, .shrug, .gobletSquat,
             .dumbbellHinge, .dumbbellBridge, .weightedCalfRaise,
             .floorFly, .arnoldPress, .frontRaise, .uprightRow, .singleArmRow, .rearDeltRow,
             .reverseCurl, .crossBodyCurl, .dumbbellLunge, .dumbbellSingleLegRDL: [.dumbbells]
        default: []
        }
    }

    /// Non-weighted high-rep core finisher woven into the end of each workout.
    var isCore: Bool {
        switch self {
        case .plankUpDown, .birdDog, .swimmer,
             .crunch, .bicycleCrunch, .deadBug, .lyingLegRaise, .vUp, .russianTwist,
             .plankShoulderTap, .sidePlankDip, .mountainClimber, .hangingKneeRaise, .bandPallofPress: true
        default: false
        }
    }

    var heavy: Bool { gear.contains(.barbell) }
    var isDumbbellHero: Bool { gear.contains(.dumbbells) && movement.heavy }

    var allowsAddedWeight: Bool { gear.isEmpty || gear == [.pullUpBar] || gear == [.dipBar] }
    var offersAddedWeight: Bool { allowsAddedWeight && !isCore }

    func loadDisplay(_ load: Double, unit: WeightUnit) -> String {
        if gear.contains(where: \.isWeighted) {
            return "\(load.loadLabel) \(unit.rawValue)"
        }
        return abs(load) < 1e-7 ? "Bodyweight" : "+\(load.loadLabel) \(unit.rawValue)"
    }

    /// Group close variations so an alternate grip doesn't crowd out
    /// another movement when there's room for only a handful of exercises.
    var movement: Exercise {
        switch self {
        case .floorPress, .pushUp, .kneePushUp, .wallPushUp, .machineChestPress,
             .dumbbellBenchPress, .bandChestPress: .benchPress
        case .floorFly: .chestFly
        case .shoulderPress, .pikePushUp, .arnoldPress, .kettlebellPress: .overheadPress
        case .cableLateralRaise: .lateralRaise
        case .dumbbellRow, .floorRow, .seatedRow, .singleArmRow, .kettlebellRow: .barbellRow
        case .hammerCurl, .selfResistedCurl, .cableCurl, .bandCurl,
             .concentrationCurl, .reverseCurl, .crossBodyCurl: .curl
        case .gobletSquat, .squat, .kettlebellSquat, .legPress, .frontSquat, .bandSquat: .backSquat
        case .bulgarianSplitSquat, .dumbbellLunge: .lunge
        case .dumbbellHinge, .singleLegHinge, .kettlebellDeadlift,
             .barbellRDL, .dumbbellSingleLegRDL, .kettlebellSwing: .deadlift
        case .bandPullApart, .rearDeltRow, .facePull: .reverseFly
        case .latPulldown, .chinUp: .pullUp
        case .cablePushdown, .skullCrusher: .tricepsExtension
        case .tricepsDip: .chestDip
        case .dumbbellBridge, .barbellHipThrust: .gluteBridge
        case .weightedCalfRaise, .seatedCalfRaise, .legPressCalfRaise: .calfRaise
        default: self
        }
    }
    var perHand: Bool {
        gear.contains(.dumbbells) && ![.gobletSquat, .tricepsExtension, .pullover, .dumbbellBridge, .singleArmRow, .concentrationCurl, .dumbbellSingleLegRDL].contains(self)
    }

    var equipmentLabel: String {
        if heavy { return "Barbell" }
        if gear.contains(.dumbbells) { return perHand ? "Dumbbells · each" : "One dumbbell" }
        switch gear.first {
        case .kettlebell: return "Kettlebell"
        case .resistanceBand: return "Resistance band"
        case .highCable: return "High cable"
        case .lowCable: return "Low cable"
        case .pullUpBar: return "Pull-up bar"
        case .dipBar: return "Dip bar"
        case nil: return "Bodyweight"
        default: return "Machine"
        }
    }

    var weightInstructions: String {
        if allowsAddedWeight { return "Enter only the weight you add to your bodyweight." }
        if heavy { return "Include the bar in the total." }
        if perHand { return "Enter the weight of one dumbbell." }
        if gear.contains(.dumbbells) { return "Enter the single dumbbell’s weight." }
        if gear.contains(.kettlebell) { return "Enter the weight of the kettlebell." }
        return "Use the weight shown on this machine’s stack."
    }

    func matchesLibrarySearch(_ query: String) -> Bool {
        func normalized(_ text: String) -> String {
            text.lowercased().filter { $0.isLetter || $0.isNumber }
        }
        let term = normalized(query)
        if term.isEmpty { return true }
        // "Rack" and "squat rack" find the rack. "Squat" alone should find
        // the movement without pulling in bench and overhead presses.
        var fields = [title, muscle.rawValue, equipmentLabel]
        if isCore {
            fields += ["Core", "Abs", "Abdominals", "Core finisher"]
        }
        if gear.contains(.dipBar) {
            fields += [title + "s", "Dip bars", "Parallel bars", "Weighted dips"]
            if self == .tricepsDip { fields.append("Tricep dips") }
        }
        switch self {
        case .crunch: fields += ["Crunches", "Sit-up"]
        case .bicycleCrunch: fields += ["Crunches", "Obliques"]
        case .deadBug: fields += ["Anti-extension"]
        case .lyingLegRaise: fields += ["Leg raises", "Lower abs"]
        case .vUp: fields += ["V-ups", "Jackknife"]
        case .russianTwist: fields += ["Obliques", "Rotation"]
        case .plankShoulderTap: fields += ["Plank", "Anti-rotation"]
        case .sidePlankDip: fields += ["Side plank", "Plank", "Obliques"]
        case .mountainClimber: fields += ["Mountain climbers", "Plank"]
        case .hangingKneeRaise: fields += ["Hanging leg raise", "Knee raises", "Lower abs"]
        case .bandPallofPress: fields += ["Pallof", "Anti-rotation", "Obliques"]
        case .dumbbellBenchPress: fields += ["DB bench"]
        case .floorFly: fields += ["Chest fly"]
        case .closeGripBenchPress: fields += ["CGBP", "Tricep bench"]
        case .skullCrusher: fields += ["Lying triceps extension", "Skull crushers"]
        case .arnoldPress: fields += ["Shoulder press", "Dumbbell press"]
        case .frontRaise: fields += ["Anterior delt"]
        case .uprightRow: fields += ["Traps", "Delts"]
        case .chinUp: fields += ["Chin-ups", "Underhand pull-up"]
        case .singleArmRow: fields += ["One-arm row", "Unilateral row"]
        case .rearDeltRow: fields += ["Rear delt row", "Upper back row"]
        case .superman: fields += ["Back extension", "Lower back"]
        case .concentrationCurl: fields += ["Seated curl", "Bicep curl"]
        case .reverseCurl: fields += ["Forearms", "Overhand curl"]
        case .crossBodyCurl: fields += ["Pinwheel curl", "Brachialis"]
        case .frontSquat: fields += ["Barbell front squat"]
        case .barbellRDL: fields += ["RDL", "Barbell RDL", "Hinge"]
        case .barbellHipThrust: fields += ["Hip thrusts", "Glute bridge"]
        case .bulgarianSplitSquat: fields += ["Split squat", "Rear foot elevated", "RFESS"]
        case .dumbbellLunge: fields += ["Lunges", "Walking lunge"]
        case .dumbbellSingleLegRDL: fields += ["Single-leg Romanian deadlift", "Single-leg hinge"]
        case .seatedCalfRaise: fields += ["Soleus", "Calf raises"]
        case .kettlebellSwing: fields += ["KB swing", "Russian swing", "Hinge"]
        case .kettlebellPress: fields += ["KB press", "Shoulder press"]
        case .kettlebellRow: fields += ["KB row", "One-arm row"]
        case .bandChestPress: fields += ["Band press"]
        case .bandSquat: fields += ["Banded squat"]
        case .facePull: fields += ["Face pulls", "Rear delt", "Rear delts"]
        case .cableLateralRaise: fields += ["Side raise", "Side delt"]
        case .legPressCalfRaise: fields += ["Machine calf raise", "Calf press"]
        default: break
        }
        return fields.contains { normalized($0).contains(term) }
            || gear.contains { normalized($0.label).hasSuffix(term) }
    }
}
