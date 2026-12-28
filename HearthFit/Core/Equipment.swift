import Foundation

enum WeightUnit: String, Codable, CaseIterable {
    case lb, kg
}

enum Equipment: String, Codable, CaseIterable, Identifiable {
    case barbell, bench, rack, dumbbells, pullUpBar, dipBar
    case kettlebell, resistanceBand, lowCable, highCable
    case chestPressMachine, latPulldownMachine, rowMachine
    case legPressMachine, legExtensionMachine, legCurlMachine

    var id: Self { self }

    var label: String {
        switch self {
        case .barbell: "Barbell and plates"
        case .bench: "Flat bench"
        case .rack: "Squat rack"
        case .dumbbells: "Dumbbells"
        case .pullUpBar: "Pull-up bar"
        case .dipBar: "Dip bar"
        case .kettlebell: "Kettlebells"
        case .resistanceBand: "Long resistance band"
        case .lowCable: "Low cable"
        case .highCable: "High cable"
        case .chestPressMachine: "Chest press"
        case .latPulldownMachine: "Lat pulldown"
        case .rowMachine: "Seated row"
        case .legPressMachine: "Leg press"
        case .legExtensionMachine: "Leg extension"
        case .legCurlMachine: "Seated leg curl"
        }
    }

    var isWeighted: Bool {
        switch self {
        case .bench, .rack, .pullUpBar, .dipBar, .resistanceBand: false
        default: true
        }
    }

    func defaultRange(_ unit: WeightUnit) -> LoadRange? {
        switch self {
        case .barbell: Gym.defaultBar(unit)
        case .dumbbells: Gym.defaultDumbbell(unit)
        case .kettlebell: .exact(unit == .lb ? [5, 10, 15, 20, 25, 30, 35, 45, 55] : [4, 6, 8, 12, 16, 20, 24, 28, 32])
        case .bench, .rack, .pullUpBar, .dipBar, .resistanceBand: nil
        default: unit == .lb
            ? LoadRange(minimum: 5, increment: 5, maximum: 200)
            : LoadRange(minimum: 2.5, increment: 2.5, maximum: 100)
        }
    }
}

/// Every index is an available load. An optional list represents uneven
/// jumps and single weights while keeping existing v1 ranges readable.
struct LoadRange: Codable, Equatable {
    var minimum: Double
    var increment: Double
    var maximum: Double
    private(set) var available: [Double]?

    private static func valid(_ value: Double) -> Bool {
        (0.25...2000).contains(value) && abs(value * 100 - (value * 100).rounded()) < 1e-7
    }

    static func exact(_ weights: [Double]) -> LoadRange? {
        guard !weights.isEmpty, weights.allSatisfy(valid) else { return nil }
        let values = Set(weights.map { ($0 * 100).rounded() / 100 }).sorted()
        guard let first = values.first, let last = values.last else { return nil }
        return LoadRange(minimum: first, increment: 1, maximum: last, available: values)
    }

    var isValid: Bool {
        guard Self.valid(minimum), Self.valid(maximum), maximum >= minimum else { return false }
        guard let available else { return Self.valid(increment) }
        return available.first == minimum && available.last == maximum && available.allSatisfy(Self.valid)
            && zip(available, available.dropFirst()).allSatisfy(<)
    }

    var lastIndex: Int {
        if let available { return max(0, available.count - 1) }
        return isValid ? Int(((maximum - minimum) / increment + 1e-8).rounded(.down)) : 0
    }

    func load(at index: Int) -> Double {
        let step = min(max(index, 0), lastIndex)
        if let available { return available.isEmpty ? minimum : available[step] }
        return minimum + increment * Double(step)
    }

    func index(atOrBelow value: Double) -> Int {
        guard isValid, value.isFinite else { return 0 }
        if let available { return available.lastIndex { $0 <= value + 1e-7 } ?? 0 }
        let bounded = min(max(value, minimum), maximum)
        return Int(((bounded - minimum) / increment + 1e-8).rounded(.down))
    }

    func contains(_ value: Double) -> Bool {
        isValid && value.isFinite && abs(load(at: index(atOrBelow: value)) - value) < 1e-7
    }

    func next(after value: Double) -> Double? {
        let index = index(atOrBelow: value)
        guard contains(value), index < lastIndex else { return nil }
        return load(at: index + 1)
    }
}

struct Gym: Codable, Equatable, Identifiable {
    var id: UUID = UUID()
    var name: String
    var equipment: Set<Equipment>
    var unit: WeightUnit
    var bar: LoadRange
    var dumbbell: LoadRange
    var singleDumbbell: Bool?
    var barPlates: [Double]?
    // Omitted on older logs and at gyms with an unrestricted supply of each plate.
    var barPlatePairs: [Double: Int]?
    var usePlateIncrements: Bool?
    private var customRanges: [Equipment: LoadRange]?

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

    static func defaultBarPlates(_ unit: WeightUnit) -> [Double] {
        unit == .lb ? [45, 25, 10, 5, 2.5] : [20, 15, 10, 5, 2.5, 1.25]
    }

    static func selectableBarPlates(_ unit: WeightUnit) -> [Double] {
        unit == .lb ? [45, 35, 25, 10, 5, 2.5, 1.25] : [25, 20, 15, 10, 5, 2.5, 1.25, 0.5]
    }

    static func normalizeBarPlates(_ plates: [Double]) -> [Double]? {
        guard !plates.isEmpty, plates.allSatisfy(Self.isValidBarPlate) else { return nil }
        return Set(plates.map { ($0 * 100).rounded() / 100 }).sorted(by: >)
    }

    private static func isValidBarPlate(_ value: Double) -> Bool {
        value.isFinite && (0.25...100).contains(value) && abs(value * 100 - (value * 100).rounded()) < 1e-7
    }

    var effectiveBarPlates: [Double] {
        if let barPlates, !barPlates.isEmpty { return barPlates }
        return Self.defaultBarPlates(unit)
    }

    func platesPerSide(for totalLoad: Double) -> [Double]? {
        BarbellPlateMath.platesPerSide(for: totalLoad, barWeight: bar.minimum, plates: effectiveBarPlates, pairs: barPlatePairs)
    }

    static func plateList(_ plates: [Double]) -> String {
        let groups = Dictionary(grouping: plates, by: { $0 })
        return groups.keys.sorted(by: >).map { size in
            let count = groups[size]?.count ?? 0
            return count > 1 ? "\(count) × \(size.loadLabel)" : size.loadLabel
        }.joined(separator: " + ")
    }

    func plateBreakdownLabel(for totalLoad: Double) -> String? {
        platesPerSide(for: totalLoad).map(plateBreakdownLabel(plates:))
    }

    func plateBreakdownLabel(plates: [Double]) -> String {
        if plates.isEmpty { return "Empty bar" }
        return "\(Self.plateList(plates)) \(unit.rawValue) / side"
    }

    static func defaultDumbbell(_ unit: WeightUnit) -> LoadRange {
        unit == .lb
            ? LoadRange(minimum: 5, increment: 5, maximum: 50)
            : LoadRange(minimum: 2.5, increment: 2.5, maximum: 25)
    }

    var isValid: Bool {
        let validPlates: Bool
        if let barPlates {
            validPlates = !barPlates.isEmpty
                && barPlates.allSatisfy(Self.isValidBarPlate)
                && zip(barPlates, barPlates.dropFirst()).allSatisfy(>)
        } else {
            validPlates = true
        }
        if let barPlatePairs {
            guard let barPlates, Set(barPlates) == Set(barPlatePairs.keys),
                  barPlatePairs.values.allSatisfy({ (1...99).contains($0) }) else { return false }
        }
        if usePlateIncrements == true && (barPlates == nil || bar.available != nil) { return false }
        return !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && bar.isValid && dumbbell.isValid
            && validPlates
            && (customRanges?.allSatisfy { $0.key.isWeighted && $0.value.isValid } ?? true)
    }

    static var starters: [Gym] {
        [
            Gym(name: "Full gym", equipment: Set(Equipment.allCases)),
            Gym(name: "Home gym", equipment: [.dumbbells]),
            Gym(name: "Bodyweight", equipment: [])
        ]
    }

    func inventory(for item: Equipment) -> LoadRange? {
        switch item {
        case .barbell: bar
        case .dumbbells: dumbbell
        default: customRanges?[item] ?? item.defaultRange(unit)
        }
    }

    mutating func setInventory(_ range: LoadRange, for item: Equipment) {
        guard item.isWeighted else { return }
        switch item {
        case .barbell:
            bar = range
            usePlateIncrements = nil
        case .dumbbells: dumbbell = range
        default:
            var ranges = customRanges ?? [:]
            ranges[item] = range
            customRanges = ranges
        }
    }

    mutating func switchUnit(to newUnit: WeightUnit) {
        guard newUnit != unit else { return }
        unit = newUnit
        bar = Self.defaultBar(unit)
        dumbbell = Self.defaultDumbbell(unit)
        barPlates = nil
        barPlatePairs = nil
        usePlateIncrements = nil
        customRanges = nil
    }

    mutating func restoreRanges(from saved: Gym) {
        guard saved.unit == unit else { return }
        bar = saved.bar
        dumbbell = saved.dumbbell
        barPlates = saved.barPlates
        barPlatePairs = saved.barPlatePairs
        usePlateIncrements = saved.usePlateIncrements
        customRanges = saved.customRanges
    }

    var equipmentSummary: String {
        if equipment.isEmpty { return "No equipment" }
        if equipment == Set(Equipment.allCases) { return "Free weights, cables and machines" }
        if equipment == [.dumbbells] { return singleDumbbell == true ? "One dumbbell" : "Dumbbells only" }
        if equipment.count == 1, let only = equipment.first { return only.label }
        if equipment == [.pullUpBar, .dipBar] { return "Pull-up bar & dip bar" }
        let free: Set<Equipment> = [.barbell, .bench, .rack, .dumbbells, .pullUpBar, .dipBar, .kettlebell]
        let cables: Set<Equipment> = [.resistanceBand, .lowCable, .highCable]
        let machines: Set<Equipment> = [
            .chestPressMachine, .latPulldownMachine, .rowMachine,
            .legPressMachine, .legExtensionMachine, .legCurlMachine
        ]
        var parts: [String] = []
        if !equipment.isDisjoint(with: free) { parts.append("free weights") }
        if !equipment.isDisjoint(with: cables) { parts.append("bands & cables") }
        if !equipment.isDisjoint(with: machines) { parts.append("machines") }
        let text = parts.joined(separator: ", ")
        return text.prefix(1).uppercased() + text.dropFirst()
    }

    func range(for lift: Exercise) -> LoadRange? {
        guard let raw = lift.gear.first(where: \.isWeighted).flatMap(inventory) else { return nil }
        return lift.gear.contains(.barbell) ? barbellRange : raw
    }

    var barbellRange: LoadRange {
        guard let barPlates, bar.isValid else { return bar }
        let solver = BarbellPlateMath.Solver(barWeight: bar.minimum, plates: barPlates, maxTotal: bar.maximum, pairs: barPlatePairs)
        if usePlateIncrements == true {
            return LoadRange.exact(solver.totals) ?? bar
        }
        // Preserve an explicitly limited list or an older gym's chosen step.
        let buildable = (0...bar.lastIndex).map { bar.load(at: $0) }.filter { solver.canBuild($0) }
        return LoadRange.exact(buildable) ?? bar
    }

    var addedWeightStep: Double { unit == .lb ? 2.5 : 1.25 }
    var addedWeightMaximum: Double { unit == .lb ? 200 : 100 }

    func allowsAddedWeight(_ load: Double) -> Bool {
        if load == 0 { return true }
        guard load.isFinite, load >= addedWeightStep - 1e-7, load <= addedWeightMaximum + 1e-7 else { return false }
        let steps = load / addedWeightStep
        return abs(steps - steps.rounded()) < 1e-6
    }

    func allowsLoad(_ load: Double, for lift: Exercise) -> Bool {
        if let range = range(for: lift) { return range.contains(load) }
        if lift.allowsAddedWeight { return allowsAddedWeight(load) }
        return load == 0
    }

    func supports(_ lift: Exercise) -> Bool {
        equipment.isSuperset(of: lift.gear) && !(singleDumbbell == true && lift.perHand)
    }
}

enum BarbellPlateMath {
    /// Find the fewest plates per side for every reachable load through maxTotal.
    struct Solver {
        let barCents: Int
        let plateCents: [Int]
        let gcdCents: Int
        let maxPerSideCents: Int
        private let dp: [Int]
        // Each link captures the stack at the time it was built. A later
        // improvement to a smaller sum must not reuse a plate already taken.
        private indirect enum Stack {
            case empty
            case plate(Int, Stack)
        }
        private let stacks: [Stack]
        private let inf: Int

        init(barWeight: Double, plates: [Double], maxTotal: Double, pairs: [Double: Int]? = nil) {
            let bar = barWeight.isFinite ? Int((barWeight * 100.0).rounded()) : 0
            self.barCents = bar
            let uniquePlates = Set(
                plates.filter { $0.isFinite && $0 > 0 }
                    .map { Int(($0 * 100.0).rounded()) }
                    .filter { $0 > 0 }
            ).sorted(by: >)
            self.plateCents = uniquePlates
            let g = uniquePlates.reduce(0, BarbellPlateMath.gcd)
            self.gcdCents = g
            let scaled = g > 0 ? uniquePlates.map { $0 / g } : []
            let maxTotalCents = maxTotal.isFinite ? Int((maxTotal * 100.0).rounded()) : bar
            let maxDiff = max(0, maxTotalCents - bar)
            self.maxPerSideCents = maxDiff / 2
            let maxScaled = (g > 0 && maxPerSideCents > 0) ? maxPerSideCents / g : 0
            let sentinel = maxScaled + 1
            self.inf = sentinel
            var dp = Array(repeating: sentinel, count: maxScaled + 1)
            var stacks = Array(repeating: Stack.empty, count: maxScaled + 1)
            dp[0] = 0
            // Prefer the larger denomination on ties. Ascending sums allow
            // unlimited reuse. Descending sums spend each available pair once.
            for i in scaled.indices.reversed() where scaled[i] <= maxScaled {
                let size = scaled[i]
                let limit = pairs.map { $0[Double(uniquePlates[i]) / 100] ?? 0 }
                let passes = min(limit ?? 1, maxScaled / size)
                for _ in 0..<max(0, passes) {
                    let sums = limit == nil ? stride(from: size, through: maxScaled, by: 1)
                                            : stride(from: maxScaled, through: size, by: -1)
                    for sum in sums where dp[sum - size] + 1 <= dp[sum] {
                        dp[sum] = dp[sum - size] + 1
                        stacks[sum] = .plate(i, stacks[sum - size])
                    }
                }
            }
            self.dp = dp
            self.stacks = stacks
        }

        var totals: [Double] {
            dp.indices.compactMap { index in
                dp[index] < inf ? Double(barCents + 2 * index * gcdCents) / 100 : nil
            }
        }

        private func scaledTarget(for totalLoad: Double) -> Int? {
            guard totalLoad.isFinite else { return nil }
            let totalCents = Int((totalLoad * 100.0).rounded())
            let diff = totalCents - barCents
            guard diff >= 0, diff.isMultiple(of: 2) else { return nil }
            if diff == 0 { return 0 }
            guard gcdCents > 0 else { return nil }
            let perSideCents = diff / 2
            guard barCents + 2 * perSideCents == totalCents,
                  perSideCents <= maxPerSideCents,
                  perSideCents.isMultiple(of: gcdCents)
            else { return nil }
            let target = perSideCents / gcdCents
            guard target < dp.count, dp[target] < inf else { return nil }
            return target
        }

        func canBuild(_ totalLoad: Double) -> Bool {
            scaledTarget(for: totalLoad) != nil
        }

        func plateCount(for totalLoad: Double) -> Int? {
            guard let target = scaledTarget(for: totalLoad) else { return nil }
            return dp[target]
        }

        func platesPerSide(for totalLoad: Double) -> [Double]? {
            guard let target = scaledTarget(for: totalLoad) else { return nil }
            if target == 0 { return [] }
            var result: [Double] = []
            var stack = stacks[target]
            while case let .plate(index, next) = stack {
                result.append(Double(plateCents[index]) / 100)
                stack = next
            }
            return result
        }
    }

    static func normalizedPlates(_ plates: [Double]) -> [Double] {
        Gym.normalizeBarPlates(plates) ?? []
    }

    static func platesPerSide(for totalLoad: Double, barWeight: Double, plates: [Double], pairs: [Double: Int]? = nil) -> [Double]? {
        guard totalLoad.isFinite, barWeight.isFinite, totalLoad >= barWeight - 1e-7 else { return nil }
        if abs(totalLoad - barWeight) < 1e-7 { return [] }
        let solver = Solver(barWeight: barWeight, plates: plates, maxTotal: totalLoad, pairs: pairs)
        return solver.platesPerSide(for: totalLoad)
    }

    private static func gcd(_ a: Int, _ b: Int) -> Int {
        var x = abs(a), y = abs(b)
        while y != 0 {
            let t = x % y
            x = y
            y = t
        }
        return x
    }
}

extension Double {
    var loadLabel: String {
        formatted(.number.grouping(.never).precision(.fractionLength(0...2)))
    }
}
