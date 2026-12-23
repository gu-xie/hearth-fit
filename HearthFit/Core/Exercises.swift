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
        }
    }

    var muscle: Muscle {
        switch self {
        case .benchPress, .floorPress, .pushUp, .chestFly, .wallPushUp, .kneePushUp, .chestDip, .machineChestPress: .chest
        case .shoulderPress, .overheadPress, .lateralRaise, .pikePushUp, .plankUpDown, .scapularPushUp: .shoulders
        case .closeGripPushUp, .tricepsKickback, .tricepsExtension, .wallTricepsExtension, .tricepsDip, .cablePushdown: .triceps
        case .barbellRow, .pullUp, .dumbbellRow, .reverseFly, .pronePull, .reverseSnowAngel, .proneT,
             .shrug, .pullover, .floorRow, .swimmer, .birdDog, .proneY, .latPulldown, .seatedRow, .bandPullApart: .back
        case .curl, .hammerCurl, .selfResistedCurl, .cableCurl, .bandCurl: .biceps
        case .backSquat, .gobletSquat, .squat, .lunge, .lateralLunge, .kettlebellSquat, .legPress, .legExtension: .quads
        case .deadlift, .dumbbellHinge, .hamstringWalkout, .singleLegHinge, .kettlebellDeadlift, .legCurl: .hamstrings
        case .gluteBridge, .dumbbellBridge, .donkeyKick: .glutes
        case .calfRaise, .weightedCalfRaise: .calves
        }
    }

    var gear: Set<Equipment> {
        switch self {
        case .benchPress: [.barbell, .bench, .rack]
        case .backSquat, .overheadPress: [.barbell, .rack]
        case .deadlift, .barbellRow: [.barbell]
        case .pullUp: [.pullUpBar]
        case .chestDip, .tricepsDip: [.dipBar]
        case .kettlebellSquat, .kettlebellDeadlift: [.kettlebell]
        case .bandCurl, .bandPullApart: [.resistanceBand]
        case .cableCurl: [.lowCable]
        case .cablePushdown: [.highCable]
        case .machineChestPress: [.chestPressMachine]
        case .latPulldown: [.latPulldownMachine]
        case .seatedRow: [.rowMachine]
        case .legPress: [.legPressMachine]
        case .legCurl: [.legCurlMachine]
        case .legExtension: [.legExtensionMachine]
        case .chestFly, .pullover: [.dumbbells, .bench]
        case .floorPress, .shoulderPress, .lateralRaise, .tricepsExtension, .tricepsKickback,
             .dumbbellRow, .reverseFly, .curl, .hammerCurl, .shrug, .gobletSquat,
             .dumbbellHinge, .dumbbellBridge, .weightedCalfRaise: [.dumbbells]
        default: []
        }
    }

    /// Bodyweight high-rep core finisher woven into the end of each workout.
    var isCore: Bool {
        switch self {
        case .plankUpDown, .birdDog, .swimmer: true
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
        case .floorPress, .pushUp, .kneePushUp, .wallPushUp, .machineChestPress: .benchPress
        case .shoulderPress, .pikePushUp: .overheadPress
        case .dumbbellRow, .floorRow, .seatedRow: .barbellRow
        case .hammerCurl, .selfResistedCurl, .cableCurl, .bandCurl: .curl
        case .gobletSquat, .squat, .kettlebellSquat, .legPress: .backSquat
        case .dumbbellHinge, .singleLegHinge, .kettlebellDeadlift: .deadlift
        case .bandPullApart: .reverseFly
        case .latPulldown: .pullUp
        case .cablePushdown: .tricepsExtension
        case .tricepsDip: .chestDip
        case .dumbbellBridge: .gluteBridge
        case .weightedCalfRaise: .calfRaise
        default: self
        }
    }
    var perHand: Bool {
        gear.contains(.dumbbells) && ![.gobletSquat, .tricepsExtension, .pullover, .dumbbellBridge].contains(self)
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
        return fields.contains { normalized($0).contains(term) }
            || gear.contains { normalized($0.label).hasSuffix(term) }
    }
}
