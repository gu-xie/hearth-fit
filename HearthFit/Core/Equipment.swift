import Foundation

enum WeightUnit: String, Codable, CaseIterable {
    case lb, kg
}

enum Equipment: String, Codable, CaseIterable {
    case barbell, bench, rack, dumbbells, pullUpBar

    var label: String {
        switch self {
        case .barbell: "Barbell and plates"
        case .bench: "Flat bench"
        case .rack: "Squat rack"
        case .dumbbells: "Dumbbells"
        case .pullUpBar: "Pull-up bar"
        }
    }
}

/// The bar includes the bar itself. Dumbbell weights are per hand.
/// Index arithmetic keeps every generated load on the actual ladder.
struct LoadRange: Codable, Equatable {
    var minimum: Double
    var increment: Double
    var maximum: Double

    var isValid: Bool {
        // The UI displays two decimal places. Never accept a range that
        // would make a displayed weight impossible to enter again.
        [minimum, increment, maximum].allSatisfy {
            (0.25...2000).contains($0) && abs($0 * 100 - ($0 * 100).rounded()) < 1e-7
        } && maximum >= minimum
    }

    var lastIndex: Int { isValid ? Int(((maximum - minimum) / increment + 1e-8).rounded(.down)) : 0 }

    func load(at index: Int) -> Double {
        minimum + increment * Double(min(max(index, 0), lastIndex))
    }

    func index(atOrBelow value: Double) -> Int {
        guard isValid, value.isFinite else { return 0 }
        let bounded = min(max(value, minimum), maximum)
        return Int(((bounded - minimum) / increment + 1e-8).rounded(.down))
    }

    func contains(_ value: Double) -> Bool {
        isValid && value.isFinite && abs(load(at: index(atOrBelow: value)) - value) < 1e-7
    }
}

struct Gym: Codable, Equatable, Identifiable {
    var id: UUID = UUID()
    var name: String
    var equipment: Set<Equipment>
    var unit: WeightUnit
    var bar: LoadRange
    var dumbbell: LoadRange

    init(name: String, equipment: Set<Equipment>, unit: WeightUnit = .lb) {
        self.name = name
        self.equipment = equipment
        self.unit = unit
        bar = Self.defaultBar(unit)
        dumbbell = Self.defaultDumbbell(unit)
    }

    static func defaultBar(_ unit: WeightUnit) -> LoadRange {
        unit == .lb
            ? LoadRange(minimum: 45, increment: 5, maximum: 315)
            : LoadRange(minimum: 20, increment: 2.5, maximum: 140)
    }

    static func defaultDumbbell(_ unit: WeightUnit) -> LoadRange {
        unit == .lb
            ? LoadRange(minimum: 5, increment: 5, maximum: 50)
            : LoadRange(minimum: 2.5, increment: 2.5, maximum: 25)
    }

    var isValid: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && bar.isValid && dumbbell.isValid
    }

    static var starters: [Gym] {
        [
            Gym(name: "Full gym", equipment: [.barbell, .rack, .bench, .dumbbells, .pullUpBar]),
            Gym(name: "Home gym", equipment: [.dumbbells]),
            Gym(name: "Bodyweight", equipment: [])
        ]
    }

    func range(for lift: Exercise) -> LoadRange? {
        if lift.gear.contains(.barbell) { return bar }
        if lift.gear.contains(.dumbbells) { return dumbbell }
        return nil
    }

    func supports(_ lift: Exercise) -> Bool {
        equipment.isSuperset(of: lift.gear)
    }
}

extension Double {
    var loadLabel: String {
        formatted(.number.grouping(.never).precision(.fractionLength(0...2)))
    }
}
