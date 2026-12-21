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

    struct BenchmarkFormula {
        struct Factor {
            let lift: Exercise
            let scale: Double
            let weight: Double
        }
        let primary: [Factor]
        let fallbacks: [(lift: Exercise, scale: Double)]
        let ceiling: (lb: Double, kg: Double)?
        let safety: Double
    }

    /// Biomechanical starting-weight transfer from familiar compound benchmarks
    /// (bench press, back squat, deadlift). Factors reflect barbell totals vs.
    /// per-hand dumbbells, displayed machine stacks, and safe small-joint ceilings.
    var benchmarkFormula: BenchmarkFormula? {
        typealias F = BenchmarkFormula.Factor
        let safety = 0.92
        switch self {
        // Heavy / machine-supported (can go heavier or near benchmark)
        case .legPress:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 1.35, weight: 1.0)],
                fallbacks: [(.deadlift, 1.15), (.benchPress, 1.75)],
                ceiling: nil, safety: safety
            )
        case .deadlift:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 1.18, weight: 1.0)],
                fallbacks: [(.benchPress, 1.50)],
                ceiling: nil, safety: safety
            )
        case .backSquat:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.82, weight: 1.0)],
                fallbacks: [(.benchPress, 1.25)],
                ceiling: nil, safety: safety
            )
        case .benchPress:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.75, weight: 0.5), F(lift: .deadlift, scale: 0.62, weight: 0.5)],
                fallbacks: [],
                ceiling: nil, safety: safety
            )
        case .machineChestPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.80, weight: 1.0)],
                fallbacks: [(.backSquat, 0.60), (.deadlift, 0.50)],
                ceiling: nil, safety: safety
            )
        case .barbellRow:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.55, weight: 0.5), F(lift: .benchPress, scale: 0.75, weight: 0.5)],
                fallbacks: [(.backSquat, 0.62)],
                ceiling: nil, safety: safety
            )
        case .overheadPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.62, weight: 1.0)],
                fallbacks: [(.backSquat, 0.46), (.deadlift, 0.38)],
                ceiling: nil, safety: safety
            )
        case .latPulldown, .seatedRow:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.68, weight: 0.5), F(lift: .deadlift, scale: 0.46, weight: 0.5)],
                fallbacks: [(.backSquat, 0.54)],
                ceiling: nil, safety: safety
            )
        case .shrug:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.26, weight: 1.0)],
                fallbacks: [(.backSquat, 0.30), (.benchPress, 0.36)],
                ceiling: nil, safety: safety
            )
        case .dumbbellBridge:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.38, weight: 1.0)],
                fallbacks: [(.backSquat, 0.44), (.benchPress, 0.55)],
                ceiling: nil, safety: safety
            )
        case .weightedCalfRaise:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.24, weight: 1.0)],
                fallbacks: [(.deadlift, 0.20), (.benchPress, 0.30)],
                ceiling: nil, safety: safety
            )

        // Moderate compounds & bilateral cable/machine isolations
        case .floorPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.36, weight: 1.0)],
                fallbacks: [(.backSquat, 0.27), (.deadlift, 0.22)],
                ceiling: nil, safety: safety
            )
        case .shoulderPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.24, weight: 1.0)],
                fallbacks: [(.backSquat, 0.18), (.deadlift, 0.15)],
                ceiling: nil, safety: safety
            )
        case .dumbbellRow:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.22, weight: 0.5), F(lift: .benchPress, scale: 0.30, weight: 0.5)],
                fallbacks: [(.backSquat, 0.25)],
                ceiling: nil, safety: safety
            )
        case .gobletSquat:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.34, weight: 1.0)],
                fallbacks: [(.deadlift, 0.28), (.benchPress, 0.42)],
                ceiling: nil, safety: safety
            )
        case .kettlebellSquat:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.28, weight: 1.0)],
                fallbacks: [(.deadlift, 0.24), (.benchPress, 0.35)],
                ceiling: nil, safety: safety
            )
        case .dumbbellHinge:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.24, weight: 1.0)],
                fallbacks: [(.backSquat, 0.28), (.benchPress, 0.35)],
                ceiling: nil, safety: safety
            )
        case .kettlebellDeadlift:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.32, weight: 1.0)],
                fallbacks: [(.backSquat, 0.38), (.benchPress, 0.46)],
                ceiling: nil, safety: safety
            )
        case .legExtension:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.42, weight: 1.0)],
                fallbacks: [(.deadlift, 0.35), (.benchPress, 0.52)],
                ceiling: nil, safety: safety
            )
        case .legCurl:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.32, weight: 1.0)],
                fallbacks: [(.backSquat, 0.38), (.benchPress, 0.48)],
                ceiling: nil, safety: safety
            )
        case .cablePushdown:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.32, weight: 1.0)],
                fallbacks: [(.deadlift, 0.20), (.backSquat, 0.24)],
                ceiling: nil, safety: safety
            )
        case .cableCurl:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.28, weight: 0.5), F(lift: .deadlift, scale: 0.18, weight: 0.5)],
                fallbacks: [(.backSquat, 0.21)],
                ceiling: nil, safety: safety
            )
        case .tricepsExtension:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.24, weight: 1.0)],
                fallbacks: [(.deadlift, 0.16), (.backSquat, 0.19)],
                ceiling: nil, safety: safety
            )
        case .pullover:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.28, weight: 1.0)],
                fallbacks: [(.deadlift, 0.18), (.backSquat, 0.22)],
                ceiling: nil, safety: safety
            )

        // Strict small-joint / long-lever isolations with explicit ceilings
        case .curl:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.16, weight: 0.5), F(lift: .deadlift, scale: 0.11, weight: 0.5)],
                fallbacks: [(.backSquat, 0.13)],
                ceiling: (lb: 55, kg: 25), safety: safety
            )
        case .hammerCurl:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.19, weight: 0.5), F(lift: .deadlift, scale: 0.13, weight: 0.5)],
                fallbacks: [(.backSquat, 0.15)],
                ceiling: (lb: 65, kg: 30), safety: safety
            )
        case .chestFly:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.17, weight: 1.0)],
                fallbacks: [(.backSquat, 0.13), (.deadlift, 0.11)],
                ceiling: (lb: 45, kg: 20), safety: safety
            )
        case .lateralRaise:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.11, weight: 1.0)],
                fallbacks: [(.backSquat, 0.08), (.deadlift, 0.07)],
                ceiling: (lb: 30, kg: 14), safety: safety
            )
        case .tricepsKickback:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.11, weight: 1.0)],
                fallbacks: [(.backSquat, 0.08), (.deadlift, 0.07)],
                ceiling: (lb: 30, kg: 14), safety: safety
            )
        case .reverseFly:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.10, weight: 0.5), F(lift: .deadlift, scale: 0.065, weight: 0.5)],
                fallbacks: [(.backSquat, 0.08)],
                ceiling: (lb: 25, kg: 12), safety: safety
            )

        default:
            return nil
        }
    }

    /// Calibrate a first practice load from a familiar movement.
    /// Returns the primary benchmark factor when available.
    var benchmarkReference: (lift: Exercise, scale: Double)? {
        benchmarkFormula?.primary.first.map { ($0.lift, $0.scale) }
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
