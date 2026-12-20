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
    var preferredName: String?
    static let nameLimit = 32

    var normalized: StrengthProfile {
        var profile = self
        let name = preferredName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        profile.preferredName = name.isEmpty ? nil : name
        return profile
    }

    var isValid: Bool {
        if let name = preferredName {
            guard name.count <= Self.nameLimit, normalized.preferredName == name,
                  !name.contains(where: { $0.isNewline || $0 == "\t" }) else { return false }
        }
        return references.allSatisfy { exercise, value in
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

    /// Calibrate a first practice load from a familiar movement. These are
    /// deliberately bounded product defaults, not strength equivalences.
    /// Paired dumbbell factors are per hand, machines use the displayed stack.
    var benchmarkReference: (lift: Exercise, scale: Double)? {
        switch self {
        case .overheadPress: (.benchPress, 0.45)
        case .floorPress: (.benchPress, 0.30)
        case .shoulderPress: (.benchPress, 0.18)
        case .chestFly: (.benchPress, 0.10)
        case .tricepsExtension, .cablePushdown: (.benchPress, 0.15)
        case .tricepsKickback, .lateralRaise: (.benchPress, 0.07)
        case .machineChestPress: (.benchPress, 0.45)
        case .barbellRow: (.deadlift, 0.35)
        case .dumbbellRow, .shrug: (.deadlift, 0.15)
        case .curl, .hammerCurl: (.deadlift, 0.07)
        case .reverseFly: (.deadlift, 0.04)
        case .pullover, .cableCurl: (.deadlift, 0.10)
        case .latPulldown, .seatedRow: (.deadlift, 0.25)
        case .dumbbellHinge: (.deadlift, 0.30)
        case .dumbbellBridge, .kettlebellDeadlift: (.deadlift, 0.22)
        case .legCurl: (.deadlift, 0.14)
        case .gobletSquat: (.backSquat, 0.30)
        case .kettlebellSquat: (.backSquat, 0.22)
        case .weightedCalfRaise: (.backSquat, 0.12)
        case .legExtension: (.backSquat, 0.18)
        case .legPress: (.backSquat, 0.55)
        default: nil
        }
    }

    /// A directly related variation takes precedence over a broader benchmark.
    var alternativeReference: (lift: Exercise, scale: Double)? {
        switch self {
        case .shoulderPress: (.overheadPress, 0.30)
        case .dumbbellRow: (.barbellRow, 0.30)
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
