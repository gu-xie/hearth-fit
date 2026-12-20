import Foundation

/// Optional context for the first time a lift appears. Nothing here is
/// required to train. A known working set takes priority over these defaults.
struct StrengthProfile: Codable, Equatable {
    enum Experience: String, CaseIterable, Codable {
        case new = "Getting started", regular = "Training regularly", experienced = "Experienced"
    }

    enum AgeBand: String, CaseIterable, Codable {
        case under18 = "Under 18", young = "18–39", middle = "40–59", older = "60+"
    }

    enum Sex: String, CaseIterable, Codable {
        case female = "Female", male = "Male"
    }

    var experience: Experience = .new
    var age: AgeBand?
    var sex: Sex?
    var references: [Exercise: StrengthReference] = [:]

    var isValid: Bool {
        references.allSatisfy { exercise, value in
            exercise.gear.contains(where: \.isWeighted) && value.isValid
        }
    }

    /// Product defaults for a first practice set, not measured strength
    /// norms. The optional context only nudges this fallback. In particular
    /// it never scales a weight someone has already lifted.
    func firstTrial(for exercise: Exercise, unit: WeightUnit) -> Double? {
        guard age != .under18, let base = exercise.trialWeight(in: unit) else { return nil }
        let level: Double = switch experience {
        case .new: 1
        case .regular: 1.5
        case .experienced: 2
        }
        let adjustment: Double = switch age {
        case .middle: 0.9
        case .older: 0.8
        default: 1
        }
        let reference: Double = switch sex {
        case .female: 0.9
        case .male: 1.1
        case nil: 1
        }
        return base * level * adjustment * reference
    }
}

struct StrengthReference: Equatable, Codable {
    let load: Double
    let unit: WeightUnit
    let reps: Int

    var isValid: Bool {
        (0.25...2000).contains(load) && (1...999).contains(reps)
            && abs((load * 100).rounded() - load * 100) < 1e-7
    }
}

extension WeightUnit {
    func convert(_ value: Double, to destination: WeightUnit) -> Double {
        guard self != destination else { return value }
        return self == .lb ? value * 0.45359237 : value / 0.45359237
    }
}

extension Exercise {
    /// Independent starter presets for common imperial and metric inventories.
    /// All hand-held pairs are per hand. These numbers are never used for
    /// unit conversion or to round a prior set up to the lightest weight.
    func trialWeight(in unit: WeightUnit) -> Double? {
        let metric = unit == .kg
        switch self {
        case .benchPress, .barbellRow, .backSquat: return metric ? 20 : 45
        case .overheadPress: return metric ? 10 : 25
        case .deadlift: return metric ? 25 : 55
        case .kettlebellSquat, .kettlebellDeadlift: return metric ? 8 : 15
        case .cableCurl, .cablePushdown: return metric ? 5 : 10
        case .latPulldown, .machineChestPress, .seatedRow, .legExtension, .legCurl: return metric ? 10 : 20
        case .legPress: return metric ? 20 : 45
        case .lateralRaise, .chestFly, .reverseFly, .tricepsKickback: return metric ? 2.5 : 5
        case .floorPress, .shoulderPress, .curl, .hammerCurl, .tricepsExtension,
             .pullover, .weightedCalfRaise: return metric ? 5 : 10
        case .dumbbellRow, .shrug, .dumbbellHinge, .gobletSquat, .dumbbellBridge:
            return metric ? 7.5 : 15
        default: return nil
        }
    }

    /// Transfer only between explicitly paired variations. For instance,
    /// a barbell total and a single dumbbell are different quantities.
    var alternativeReference: (lift: Exercise, scale: Double)? {
        switch self {
        case .floorPress: (.benchPress, 0.30)
        case .shoulderPress: (.overheadPress, 0.30)
        case .dumbbellRow: (.barbellRow, 0.30)
        case .dumbbellHinge: (.deadlift, 0.30)
        case .gobletSquat: (.backSquat, 0.30)
        case .benchPress: (.floorPress, 1.5)
        case .overheadPress: (.shoulderPress, 1.5)
        case .barbellRow: (.dumbbellRow, 1.5)
        case .deadlift: (.dumbbellHinge, 1.5)
        case .backSquat: (.gobletSquat, 1.5)
        case .curl: (.hammerCurl, 0.85)
        case .hammerCurl: (.curl, 0.85)
        default: nil
        }
    }
}
