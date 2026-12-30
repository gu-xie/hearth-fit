import Foundation

struct SleepGoal: Equatable {
    static let key = "health.sleepGoalMinutes"
    let minutes: Int

    init(minutes: Int = 480) {
        self.minutes = (360...600).contains(minutes) && minutes.isMultiple(of: 15) ? minutes : 480
    }
}

struct HRVKey: Hashable {
    enum Method { case sdnn, rmssd }
    let deviceID: String
    let method: Method
}

/// The vault supplies all scores, including the final result. Missing inputs
/// cannot be filled from raw readings or from a different HRV series.
struct VaultReadinessComponents {
    enum MissingReason: String {
        case sleep = "sleep_missing"
        case hrv = "hrv_missing"
        case restingHeartRate = "rhr_missing"
        case hrvBaseline = "hrv_baseline_insufficient"
        case restingBaseline = "rhr_baseline_insufficient"
        case unavailable

        var message: String {
            switch self {
            case .sleep: "Missing sleep"
            case .hrv: "Missing HRV"
            case .restingHeartRate: "Missing resting heart rate"
            case .hrvBaseline: "Not enough HRV baseline data"
            case .restingBaseline: "Not enough resting heart rate baseline data"
            case .unavailable: "Readiness unavailable"
            }
        }
    }

    var hrvScores: [HRVKey: Int] = [:]
    var restingScore: Int?
    var sleepScore: Int?
    var finalScore: Int?
    var sleepGoalMinutes: Int?
    var missingReasons: [MissingReason] = []
}

/// One slot per calendar day, oldest first. A missing day is an empty slot,
/// never a reason to pull an older reading into the current window.
struct HealthDay {
    var hrv: [HRVKey: Int] = [:]
    var restingBPM: Int?
    var sleepMinutes: Int?
    var steps: Int?
    var load: Double?
    var readiness: Int?
    var distanceKm: Double?
    var activeKcal: Int?
}

struct HealthMeasurements {
    var today = HealthDay()
    var history: [HealthDay] = []
    var selectedHRV: HRVKey?
    var components = VaultReadinessComponents()

    var baselineDays: Int {
        guard let key = selectedHRV else { return 0 }
        let window = history.suffix(28)
        return min(window.filter { ($0.hrv[key] ?? 0) > 0 }.count,
                   window.filter { ($0.restingBPM ?? 0) > 0 }.count,
                   window.filter { ($0.sleepMinutes ?? 0) > 0 }.count)
    }

    func medianHRV(for key: HRVKey) -> Double? {
        let values = history.suffix(28).compactMap { $0.hrv[key] }.filter { $0 > 0 }.sorted()
        guard values.count >= 7 else { return nil }
        return (Double(values[(values.count - 1) / 2]) + Double(values[values.count / 2])) / 2
    }

    var averageLoad: Double? {
        let loads = history.suffix(7).compactMap(\.load).filter { $0.isFinite && $0 >= 0 }
        return loads.count == 7 ? loads.reduce(0, +) / 7 : nil
    }

    enum Readiness: Equatable {
        case unavailable(String)
        case score(Int)
    }

    func readiness(goal: SleepGoal) -> Readiness {
        if !components.missingReasons.isEmpty {
            return .unavailable(components.missingReasons.map(\.message).joined(separator: " · "))
        }
        guard let sleep = today.sleepMinutes, sleep > 0 else { return .unavailable("Missing sleep") }
        guard let key = selectedHRV, let hrv = today.hrv[key], hrv > 0 else { return .unavailable("Missing HRV") }
        guard let bpm = today.restingBPM, bpm > 0 else { return .unavailable("Missing resting heart rate") }
        guard baselineDays >= 7 else { return .unavailable("Not enough data · \(baselineDays)/7 nights") }
        guard let h = components.hrvScores[key], (0...100).contains(h) else { return .unavailable("Missing HRV score") }
        guard let r = components.restingScore, (0...100).contains(r) else { return .unavailable("Missing resting heart rate score") }
        guard let s = components.sleepScore, (0...100).contains(s) else { return .unavailable("Missing sleep score") }
        guard let score = components.finalScore, (0...100).contains(score) else {
            return .unavailable("Missing readiness score")
        }
        guard components.sleepGoalMinutes == goal.minutes else {
            return .unavailable("Waiting for the vault to refresh the sleep goal")
        }
        return .score(score)
    }
}

struct WorkoutLoad: Identifiable {
    let id: String
    let title: String
    let minutes: Int?
    let minutesSource: String?
    let review: Int?

    var effort: Int { review ?? 5 }
    var reviewLabel: String {
        review == nil ? "Effort 5/10 (default) · Add review" : "Effort \(effort)/10 · Edit review"
    }
    var load: Double? {
        guard let minutes, minutes >= 0 else { return nil }
        return Double(minutes) * Double(effort) / 5
    }
}

struct SleepRecord {
    let id: String
    let source: String
    let startMinute: Int
    let endMinute: Int
    let minutes: Int
    let stageCount: Int
    let watch: Bool
    var isActiveWatch = false
}

struct SleepEntry {
    let primary: SleepRecord
    let originals: [SleepRecord]

    /// Times use a shared epoch. Adjacent intervals do not overlap.
    static func grouped(_ records: [SleepRecord]) -> [Self] {
        var groups: [[SleepRecord]] = []
        var end = Int.min
        for record in records.sorted(by: { $0.startMinute < $1.startMinute }) {
            guard record.minutes > 0, record.endMinute > record.startMinute,
                  record.minutes <= record.endMinute - record.startMinute else { continue }
            if record.startMinute >= end { groups.append([]) }
            groups[groups.count - 1].append(record)
            end = max(end, record.endMinute)
        }
        return groups.compactMap { group in
            guard let best = group.min(by: { a, b in
                if (a.stageCount > 0) != (b.stageCount > 0) { return a.stageCount > 0 }
                if a.minutes != b.minutes { return a.minutes > b.minutes }
                if a.watch != b.watch { return a.watch }
                if a.watch && a.isActiveWatch != b.isActiveWatch { return a.isActiveWatch }
                if a.startMinute != b.startMinute { return a.startMinute < b.startMinute }
                return a.id < b.id
            }) else { return nil }
            return Self(primary: best, originals: group)
        }
    }
}

extension HealthDashboard {
    mutating func updateSleep(_ records: [SleepRecord]) {
        sleepEntries = SleepEntry.grouped(records)
        if measurements == nil { measurements = HealthMeasurements() }
        measurements?.today.sleepMinutes = sleepEntries.map { $0.primary.minutes }.max()
    }
}

#if DEBUG || SWIFT_PACKAGE
extension HRVKey {
    static let watchSDNN = HRVKey(deviceID: "watch", method: .sdnn)
    static let trackerRMSSD = HRVKey(deviceID: "tracker", method: .rmssd)
}

extension HealthDashboard {
    static func sample(days: Int = 28, offline: Bool = false, low: Bool = false) -> Self {
        let sleep = [
            SleepRecord(id: "night", source: "Ultra 3", startMinute: 0, endMinute: 502,
                        minutes: low ? 318 : 462, stageCount: 4, watch: true),
            SleepRecord(id: "overlap", source: "Fitbit Air", startMinute: 4, endMinute: 500,
                        minutes: low ? 315 : 458, stageCount: 4, watch: false),
            SleepRecord(id: "nap", source: "Ultra 3", startMinute: 900, endMinute: 928,
                        minutes: 28, stageCount: 1, watch: true)
        ]
        let history = (0..<days).map { index in
            let delta = index % 7 - 3
            return HealthDay(hrv: [.watchSDNN: 58 + delta, .trackerRMSSD: 66 + delta],
                             restingBPM: 53 - delta, sleepMinutes: 450 + delta,
                             load: 84 + Double(delta))
        }
        let today = HealthDay(hrv: [.watchSDNN: low ? 44 : 64, .trackerRMSSD: 71], restingBPM: low ? 59 : 51,
                              steps: low ? 5480 : 9420)
        let components = VaultReadinessComponents(hrvScores: [.watchSDNN: low ? 30 : 80],
                                                  restingScore: low ? 30 : 70,
                                                  sleepScore: low ? 66 : 96,
                                                  finalScore: low ? 41 : 82, sleepGoalMinutes: 480)
        let metrics = HealthMeasurements(today: today, history: history,
                                         selectedHRV: .watchSDNN, components: components)
        var push = UnifiedWorkout(id: "push", title: "Push A", recordings: [
            .init(id: "local", source: "Hearth Fit", summary: "52 min", richness: 5, activeMinutes: 52),
            .init(id: "watch", source: "Ultra 3", summary: "52 min", richness: 5, activeMinutes: 52, isWatch: true)
        ])
        var ride = UnifiedWorkout(id: "ride", title: "HIIT Ride", recordings: [
            .init(id: "bike", source: "Peloton", summary: "30 min", richness: 6, activeMinutes: 30),
            .init(id: "phone", source: "Pixel", summary: "30 min", richness: 3, activeMinutes: 30)
        ])
        push.merge()
        ride.merge()
        var state = Self(offline: offline, measurements: metrics, workouts: [push, ride])
        state.updateSleep(sleep)
        return state
    }
}
#endif
