struct HealthDashboard {
    enum Metric: String, CaseIterable {
        case readiness = "Readiness"
        case sleep = "Sleep"
        case strain = "Strain"
        case hrv = "HRV"
        case restingHR = "Resting heart rate"
        case activity = "Daily activity"
    }

    enum Status: Equatable {
        case empty, buildingBaseline(days: Int), ready, missingPermission
    }

    var hasPermission = true
    var offline = false
    var baselineDays = 0
    var readings: [Metric: String] = [:]
    var workouts: [UnifiedWorkout] = []

    var status: Status {
        if !hasPermission { return .missingPermission }
        if baselineDays == 0 && readings.isEmpty && workouts.isEmpty { return .empty }
        return baselineDays < 7 ? .buildingBaseline(days: baselineDays) : .ready
    }

    func value(for metric: Metric) -> String? {
        guard hasPermission, metric != .readiness || baselineDays >= 7 else { return nil }
        return readings[metric]
    }
}

/// A group of candidate recordings. Decisions stay local to this dashboard session.
struct UnifiedWorkout: Identifiable {
    struct Recording: Identifiable {
        let id: String
        let source: String
        let summary: String
        let richness: Int
    }

    enum Decision: Equatable {
        case pending, separate, merged(primary: Recording.ID)
    }

    let id: String
    let title: String
    let recordings: [Recording]
    private(set) var decision: Decision = .pending
    private var history: [Decision] = []

    init(id: String, title: String, recordings: [Recording]) {
        self.id = id
        self.title = title
        self.recordings = recordings
    }

    var canUndo: Bool { !history.isEmpty }

    mutating func merge() {
        guard decision == .pending, recordings.count > 1,
              let best = recordings.max(by: { $0.richness < $1.richness }) else { return }
        change(to: .merged(primary: best.id))
    }

    mutating func keepSeparate() {
        guard decision == .pending else { return }
        change(to: .separate)
    }

    mutating func split() {
        guard case .merged = decision else { return }
        change(to: .separate)
    }

    mutating func pickPrimary(_ id: Recording.ID) {
        guard case .merged = decision, recordings.contains(where: { $0.id == id }) else { return }
        change(to: .merged(primary: id))
    }

    mutating func undo() {
        if let previous = history.popLast() { decision = previous }
    }

    private mutating func change(to next: Decision) {
        guard next != decision else { return }
        history.append(decision)
        decision = next
    }
}
