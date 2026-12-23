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
        case .benchPress, .barbellRow, .backSquat,
             .closeGripBenchPress, .frontSquat, .barbellRDL, .barbellHipThrust: return metric ? 20 : 45
        case .overheadPress: return metric ? 10 : 25
        case .deadlift: return metric ? 25 : 55
        case .kettlebellSquat, .kettlebellDeadlift, .kettlebellSwing, .kettlebellRow: return metric ? 8 : 15
        case .kettlebellPress: return metric ? 6 : 10
        case .cableCurl, .cablePushdown, .facePull: return metric ? 5 : 10
        case .cableLateralRaise: return metric ? 2.5 : 5
        case .latPulldown, .machineChestPress, .seatedRow, .legExtension, .legCurl: return metric ? 10 : 20
        case .legPressCalfRaise: return metric ? 15 : 30
        case .legPress: return metric ? 20 : 45
        case .lateralRaise, .chestFly, .reverseFly, .tricepsKickback,
             .floorFly, .skullCrusher, .frontRaise, .reverseCurl: return metric ? 2.5 : 5
        case .floorPress, .shoulderPress, .curl, .hammerCurl, .tricepsExtension,
             .pullover, .weightedCalfRaise,
             .dumbbellBenchPress, .arnoldPress, .uprightRow, .rearDeltRow,
             .concentrationCurl, .crossBodyCurl, .bulgarianSplitSquat,
             .dumbbellLunge, .seatedCalfRaise: return metric ? 5 : 10
        case .dumbbellRow, .shrug, .dumbbellHinge, .gobletSquat, .dumbbellBridge,
             .singleArmRow, .dumbbellSingleLegRDL:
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

        // Expanded heavy barbell compounds
        case .closeGripBenchPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.85, weight: 1.0)],
                fallbacks: [(.backSquat, 0.64), (.deadlift, 0.53)],
                ceiling: nil, safety: safety
            )
        case .frontSquat:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.80, weight: 1.0)],
                fallbacks: [(.deadlift, 0.66), (.benchPress, 1.00)],
                ceiling: nil, safety: safety
            )
        case .barbellRDL:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.72, weight: 1.0)],
                fallbacks: [(.backSquat, 0.85), (.benchPress, 1.05)],
                ceiling: nil, safety: safety
            )
        case .barbellHipThrust:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.85, weight: 1.0)],
                fallbacks: [(.backSquat, 1.00), (.benchPress, 1.25)],
                ceiling: nil, safety: safety
            )

        // Expanded dumbbell, kettlebell, cable & machine lifts
        case .dumbbellBenchPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.38, weight: 1.0)],
                fallbacks: [(.backSquat, 0.28), (.deadlift, 0.23)],
                ceiling: nil, safety: safety
            )
        case .floorFly:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.17, weight: 1.0)],
                fallbacks: [(.backSquat, 0.13), (.deadlift, 0.11)],
                ceiling: (lb: 45, kg: 20), safety: safety
            )
        case .skullCrusher:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.14, weight: 1.0)],
                fallbacks: [(.backSquat, 0.11), (.deadlift, 0.09)],
                ceiling: (lb: 40, kg: 18), safety: safety
            )
        case .arnoldPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.21, weight: 1.0)],
                fallbacks: [(.backSquat, 0.16), (.deadlift, 0.13)],
                ceiling: nil, safety: safety
            )
        case .frontRaise:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.11, weight: 1.0)],
                fallbacks: [(.backSquat, 0.08), (.deadlift, 0.07)],
                ceiling: (lb: 30, kg: 14), safety: safety
            )
        case .uprightRow:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.17, weight: 0.5), F(lift: .deadlift, scale: 0.12, weight: 0.5)],
                fallbacks: [(.backSquat, 0.14)],
                ceiling: (lb: 45, kg: 20), safety: safety
            )
        case .singleArmRow:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.24, weight: 0.5), F(lift: .benchPress, scale: 0.32, weight: 0.5)],
                fallbacks: [(.backSquat, 0.27)],
                ceiling: nil, safety: safety
            )
        case .rearDeltRow:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.15, weight: 0.5), F(lift: .benchPress, scale: 0.20, weight: 0.5)],
                fallbacks: [(.backSquat, 0.17)],
                ceiling: (lb: 45, kg: 20), safety: safety
            )
        case .concentrationCurl:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.15, weight: 0.5), F(lift: .deadlift, scale: 0.10, weight: 0.5)],
                fallbacks: [(.backSquat, 0.12)],
                ceiling: (lb: 50, kg: 22), safety: safety
            )
        case .reverseCurl:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.12, weight: 0.5), F(lift: .deadlift, scale: 0.08, weight: 0.5)],
                fallbacks: [(.backSquat, 0.10)],
                ceiling: (lb: 40, kg: 18), safety: safety
            )
        case .crossBodyCurl:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.18, weight: 0.5), F(lift: .deadlift, scale: 0.12, weight: 0.5)],
                fallbacks: [(.backSquat, 0.14)],
                ceiling: (lb: 60, kg: 28), safety: safety
            )
        case .bulgarianSplitSquat:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.16, weight: 1.0)],
                fallbacks: [(.deadlift, 0.13), (.benchPress, 0.20)],
                ceiling: nil, safety: safety
            )
        case .dumbbellLunge:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.18, weight: 1.0)],
                fallbacks: [(.deadlift, 0.15), (.benchPress, 0.22)],
                ceiling: nil, safety: safety
            )
        case .dumbbellSingleLegRDL:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.18, weight: 1.0)],
                fallbacks: [(.backSquat, 0.21), (.benchPress, 0.26)],
                ceiling: nil, safety: safety
            )
        case .seatedCalfRaise:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.20, weight: 1.0)],
                fallbacks: [(.deadlift, 0.17), (.benchPress, 0.25)],
                ceiling: nil, safety: safety
            )
        case .kettlebellSwing:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.26, weight: 1.0)],
                fallbacks: [(.backSquat, 0.30), (.benchPress, 0.38)],
                ceiling: nil, safety: safety
            )
        case .kettlebellPress:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.22, weight: 1.0)],
                fallbacks: [(.backSquat, 0.17), (.deadlift, 0.14)],
                ceiling: nil, safety: safety
            )
        case .kettlebellRow:
            return BenchmarkFormula(
                primary: [F(lift: .deadlift, scale: 0.22, weight: 0.5), F(lift: .benchPress, scale: 0.30, weight: 0.5)],
                fallbacks: [(.backSquat, 0.25)],
                ceiling: nil, safety: safety
            )
        case .facePull:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.22, weight: 0.5), F(lift: .deadlift, scale: 0.15, weight: 0.5)],
                fallbacks: [(.backSquat, 0.18)],
                ceiling: (lb: 80, kg: 36), safety: safety
            )
        case .cableLateralRaise:
            return BenchmarkFormula(
                primary: [F(lift: .benchPress, scale: 0.10, weight: 1.0)],
                fallbacks: [(.backSquat, 0.08), (.deadlift, 0.07)],
                ceiling: (lb: 30, kg: 14), safety: safety
            )
        case .legPressCalfRaise:
            return BenchmarkFormula(
                primary: [F(lift: .backSquat, scale: 0.90, weight: 1.0)],
                fallbacks: [(.deadlift, 0.75), (.benchPress, 1.15)],
                ceiling: nil, safety: safety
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
        case .closeGripBenchPress: (.benchPress, 0.85)
        case .frontSquat: (.backSquat, 0.80)
        case .barbellRDL: (.deadlift, 0.72)
        case .barbellHipThrust: (.deadlift, 0.85)
        case .dumbbellBenchPress: (.floorPress, 1.05)
        case .floorFly: (.chestFly, 1.0)
        case .skullCrusher: (.tricepsExtension, 0.50)
        case .arnoldPress: (.shoulderPress, 0.88)
        case .frontRaise: (.lateralRaise, 1.0)
        case .uprightRow: (.shoulderPress, 0.75)
        case .singleArmRow: (.dumbbellRow, 1.05)
        case .rearDeltRow: (.dumbbellRow, 0.70)
        case .concentrationCurl: (.curl, 0.90)
        case .reverseCurl: (.curl, 0.75)
        case .crossBodyCurl: (.hammerCurl, 0.95)
        case .bulgarianSplitSquat: (.gobletSquat, 0.48)
        case .dumbbellLunge: (.gobletSquat, 0.52)
        case .dumbbellSingleLegRDL: (.dumbbellHinge, 0.75)
        case .seatedCalfRaise: (.weightedCalfRaise, 0.85)
        case .kettlebellSwing: (.kettlebellDeadlift, 0.80)
        case .kettlebellPress: (.shoulderPress, 0.92)
        case .kettlebellRow: (.dumbbellRow, 1.0)
        case .cableLateralRaise: (.lateralRaise, 0.90)
        case .legPressCalfRaise: (.legPress, 0.65)
        default: nil
        }
    }
}
