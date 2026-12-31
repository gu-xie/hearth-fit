import Foundation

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
    var measurements: HealthMeasurements?
    var sleepEntries: [SleepEntry] = []
    var goal = SleepGoal()
    var baselineDays: Int { measurements?.baselineDays ?? 0 }
    private(set) var efforts: [String: Int] = [:]
    var workouts: [UnifiedWorkout] = []

    var pendingCount: Int {
        hasPermission ? workouts.filter { $0.decision == .pending }.count : 0
    }

    var status: Status {
        if !hasPermission { return .missingPermission }
        if measurements == nil && workouts.isEmpty { return .empty }
        return baselineDays < 7 ? .buildingBaseline(days: baselineDays) : .ready
    }

    var readiness: HealthMeasurements.Readiness {
        guard hasPermission else { return .unavailable("Apple Health access required") }
        return measurements?.readiness(goal: goal) ?? .unavailable("No health data yet")
    }

    var readinessText: String { value(for: .readiness) ?? "—" }

    var readinessReason: String? {
        if case .unavailable(let reason) = readiness { return reason }
        return nil
    }

    private(set) var suggestionDismissed = false
    private(set) var lighterPreview = false

    mutating func previewLighter() { lighterPreview = suggestLightDay }
    mutating func keepPlanned() {
        suggestionDismissed = true
        lighterPreview = false
    }

    var suggestLightDay: Bool {
        guard !suggestionDismissed else { return false }
        if case .score(let score) = readiness { return score < 55 }
        return false
    }

    var conflictCount: Int {
        hasPermission ? workouts.filter { $0.conflict != nil }.count : 0
    }

    var contributors: [WorkoutLoad] {
        guard hasPermission else { return [] }
        return workouts.flatMap { workout in
            let counted = workout.countedRecordings
            return counted.map { recording in
                // A primary override must not discard a review of the canonical workout.
                let merged = counted.count == 1
                let key = merged ? workout.id : recording.id
                let fallback = merged ? workout.recordings.filter { $0.activeMinutes != nil }
                    .min { $0.outranks($1) } : nil
                return WorkoutLoad(id: key, title: workout.title, minutes: recording.activeMinutes ?? fallback?.activeMinutes,
                                   minutesSource: recording.activeMinutes == nil ? fallback?.source : recording.source,
                                   review: efforts[key])
            }
        }
    }

    mutating func review(_ id: String, effort: Int) {
        guard (1...10).contains(effort), contributors.contains(where: { $0.id == id }) else { return }
        efforts[id] = effort
    }

    var strain: Double? {
        guard hasPermission, let steps = measurements?.today.steps, steps >= 0 else { return nil }
        var total = Double(steps) / 1000
        for workout in contributors {
            guard let load = workout.load else { return nil }
            total += load
        }
        return total
    }

    var strainAverage: Double? { hasPermission ? measurements?.averageLoad : nil }

    func value(for metric: Metric) -> String? {
        guard hasPermission, let measurements else { return nil }
        let day = measurements.today
        switch metric {
        case .readiness:
            if case .score(let score) = readiness { return String(score) }
            return nil
        case .sleep:
            guard let minutes = day.sleepMinutes, minutes > 0 else { return nil }
            return "\(minutes / 60)h \(minutes % 60)m"
        case .hrv:
            guard let key = measurements.selectedHRV, let ms = day.hrv[key], ms > 0 else { return nil }
            return "\(ms) ms"
        case .restingHR:
            guard let bpm = day.restingBPM, bpm > 0 else { return nil }
            return "\(bpm) bpm"
        case .activity:
            guard let steps = day.steps, steps >= 0 else { return nil }
            return "\(steps) steps"
        case .strain:
            return strain.map { String(format: "%.1f", $0) }
        }
    }
}

/// Persist edits independently of the daily readings and navigation state.
/// The caller supplies a private file scoped to the current log.
struct HealthDecisionStore {
    private struct Snapshot: Codable {
        let goalMinutes: Int
        let efforts: [String: Int]
        let workouts: [UnifiedWorkout]
    }

    let file: URL

    func load() throws -> HealthDashboard {
        guard FileManager.default.fileExists(atPath: file.path) else { return HealthDashboard() }
        let snapshot = try JSONDecoder().decode(Snapshot.self, from: Data(contentsOf: file))
        var state = HealthDashboard(goal: SleepGoal(minutes: snapshot.goalMinutes), workouts: snapshot.workouts)
        state.restoreEfforts(snapshot.efforts)
        return state
    }

    func save(_ state: HealthDashboard) throws {
        let snapshot = Snapshot(goalMinutes: state.goal.minutes, efforts: state.efforts, workouts: state.workouts)
        let data = try JSONEncoder().encode(snapshot)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        #if os(iOS)
        try data.write(to: file, options: [.atomic, .completeFileProtection])
        #else
        try data.write(to: file, options: .atomic)
        #endif
    }
}

private extension HealthDashboard {
    mutating func restoreEfforts(_ saved: [String: Int]) {
        efforts = saved.filter { (1...10).contains($0.value) }
    }
}
