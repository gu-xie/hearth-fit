import Foundation

enum HealthV5TrendRange: String, CaseIterable, Identifiable, Sendable {
    case d7 = "7D"
    case d30 = "30D"
    case d90 = "90D"

    var id: String { rawValue }

    var dayCount: Int {
        switch self {
        case .d7: 7
        case .d30: 30
        case .d90: 90
        }
    }
}

struct HealthV5TrendPoint: Identifiable, Equatable, Sendable {
    let id: String
    let label: String
    let value: Double?

    /// Vault calendar day for sparse series. An undated full daily window ends today.
    let day: Date?

    init(id: String, label: String, value: Double?, day: Date? = nil) {
        self.day = day
        self.id = id
        self.label = label
        self.value = value.flatMap { $0.isFinite ? $0 : nil }
    }
}

struct HealthV5TrendSeries: Equatable, Sendable {
    let points: [HealthV5TrendPoint]
    let usualRange: ClosedRange<Double>?
    let usualMedian: Double?
    let summaryNote: String?
    let baselineNote: String?

    init(
        points: [HealthV5TrendPoint] = [],
        usualRange: ClosedRange<Double>? = nil,
        usualMedian: Double? = nil,
        summaryNote: String? = nil,
        baselineNote: String? = nil
    ) {
        self.points = points
        self.usualRange = usualRange
        self.usualMedian = usualMedian.flatMap { $0.isFinite ? $0 : nil }
        self.summaryNote = summaryNote
        self.baselineNote = baselineNote
    }

    var hasData: Bool {
        points.contains { $0.value != nil }
    }

    var hasBaseline: Bool {
        usualMedian != nil || usualRange != nil
    }

    static let empty = HealthV5TrendSeries()
}

struct HealthV5TrendsWindow: Equatable, Sendable {
    let range: HealthV5TrendRange
    let readiness: HealthV5TrendSeries
    let sleepHours: HealthV5TrendSeries
    let activityLoad: HealthV5TrendSeries
    let hrvSDNN: HealthV5TrendSeries
    let hrvRMSSD: HealthV5TrendSeries
    let rhrBpm: HealthV5TrendSeries

    var hasAnyData: Bool {
        readiness.hasData
            || sleepHours.hasData
            || activityLoad.hasData
            || hrvSDNN.hasData
            || hrvRMSSD.hasData
            || rhrBpm.hasData
    }

    var hasAnyBaseline: Bool {
        readiness.hasBaseline
            || sleepHours.hasBaseline
            || activityLoad.hasBaseline
            || hrvSDNN.hasBaseline
            || hrvRMSSD.hasBaseline
            || rhrBpm.hasBaseline
    }

    var hasAnyUsualRange: Bool {
        readiness.usualRange != nil
            || sleepHours.usualRange != nil
            || activityLoad.usualRange != nil
            || hrvSDNN.usualRange != nil
            || hrvRMSSD.usualRange != nil
            || rhrBpm.usualRange != nil
    }

    static func empty(range: HealthV5TrendRange) -> HealthV5TrendsWindow {
        HealthV5TrendsWindow(
            range: range,
            readiness: .empty,
            sleepHours: .empty,
            activityLoad: .empty,
            hrvSDNN: .empty,
            hrvRMSSD: .empty,
            rhrBpm: .empty
        )
    }
}

protocol HealthV5TrendsRepository: Sendable {
    func window(for range: HealthV5TrendRange) -> HealthV5TrendsWindow
}

/// Production default repository before a vault is linked.
/// Never invents synthetic history or hardcoded baselines.
struct EmptyHealthV5TrendsRepository: HealthV5TrendsRepository, Equatable, Sendable {
    init() {}

    func window(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
        .empty(range: range)
    }
}

#if DEBUG
struct SyntheticHealthV5TrendsRepository: HealthV5TrendsRepository, Equatable, Sendable {
    enum Profile: String, Sendable {
        case normal
        case low
        case building
        case empty
    }

    let profile: Profile

    init(profile: Profile = .normal) {
        self.profile = profile
    }

    func window(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
        switch profile {
        case .empty:
            return .empty(range: range)
        case .building:
            return buildingWindow(for: range)
        case .normal:
            return scoredWindow(for: range, todayReadiness: 82, todayHRV: 62, todayRHR: 51, todayLoad: 64.2)
        case .low:
            return scoredWindow(for: range, todayReadiness: 41, todayHRV: 39, todayRHR: 61, todayLoad: 38.5)
        }
    }

    private func labels(for range: HealthV5TrendRange) -> [String] {
        switch range {
        case .d7:
            return ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Today"]
        case .d30:
            return (1...30).map { $0 == 30 ? "Today" : "D\($0)" }
        case .d90:
            return (1...18).map { $0 == 18 ? "Today" : "W\($0)" }
        }
    }

    private func buildingWindow(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
        let dayLabels = labels(for: range)
        let sleepValues: [Double?] = dayLabels.enumerated().map { idx, _ in
            let fromEnd = dayLabels.count - 1 - idx
            let samples: [Double] = [7.4, 7.1, 6.9, 7.6, 8.0]
            return fromEnd < samples.count ? samples[samples.count - 1 - fromEnd] : nil
        }
        let loadValues: [Double?] = dayLabels.enumerated().map { idx, _ in
            let fromEnd = dayLabels.count - 1 - idx
            let samples: [Double] = [54.0, 48.2, 62.5, 41.0, 58.4]
            return fromEnd < samples.count ? samples[samples.count - 1 - fromEnd] : nil
        }
        return HealthV5TrendsWindow(
            range: range,
            readiness: HealthV5TrendSeries(
                points: dayLabels.enumerated().map { HealthV5TrendPoint(id: "r-\($0.offset)", label: $0.element, value: nil) },
                usualRange: nil,
                usualMedian: nil,
                summaryNote: "Baseline building (5 of 7 nights)"
            ),
            sleepHours: HealthV5TrendSeries(
                points: zip(dayLabels.indices, zip(dayLabels, sleepValues)).map { idx, pair in
                    HealthV5TrendPoint(id: "s-\(idx)", label: pair.0, value: pair.1)
                },
                usualRange: nil,
                usualMedian: nil,
                summaryNote: "5 nights logged"
            ),
            activityLoad: HealthV5TrendSeries(
                points: zip(dayLabels.indices, zip(dayLabels, loadValues)).map { idx, pair in
                    HealthV5TrendPoint(id: "l-\(idx)", label: pair.0, value: pair.1)
                },
                usualRange: nil,
                usualMedian: nil,
                summaryNote: "Raw daily activity load"
            ),
            hrvSDNN: .empty,
            hrvRMSSD: .empty,
            rhrBpm: .empty
        )
    }

    private func scoredWindow(
        for range: HealthV5TrendRange,
        todayReadiness: Double,
        todayHRV: Double,
        todayRHR: Double,
        todayLoad: Double
    ) -> HealthV5TrendsWindow {
        let dayLabels = labels(for: range)
        let count = dayLabels.count

        func series(
            prefix: String,
            seed: [Double],
            todayValue: Double,
            usualRange: ClosedRange<Double>?,
            usualMedian: Double?,
            note: String
        ) -> HealthV5TrendSeries {
            let points = dayLabels.enumerated().map { idx, label in
                let value = idx == count - 1 ? todayValue : seed[idx % seed.count]
                return HealthV5TrendPoint(id: "\(prefix)-\(idx)", label: label, value: value)
            }
            return HealthV5TrendSeries(
                points: points,
                usualRange: usualRange,
                usualMedian: usualMedian,
                summaryNote: note
            )
        }

        return HealthV5TrendsWindow(
            range: range,
            readiness: series(
                prefix: "r",
                seed: [74, 79, 71, 83, 76, 80, 69, 77],
                todayValue: todayReadiness,
                usualRange: 68...84,
                usualMedian: 76,
                note: "Usual 68–84"
            ),
            sleepHours: series(
                prefix: "s",
                seed: [7.4, 7.8, 7.1, 8.1, 7.5, 7.7, 7.2],
                todayValue: todayReadiness < 55 ? 5.9 : 7.6,
                usualRange: 7.0...8.2,
                usualMedian: 7.6,
                note: "Goal 8.0h"
            ),
            activityLoad: series(
                prefix: "l",
                seed: [76.0, 52.4, 88.6, 44.2, 81.5, 69.0, 72.8],
                todayValue: todayLoad,
                usualRange: nil,
                usualMedian: 84.0,
                note: "7-day avg 84.0"
            ),
            hrvSDNN: series(
                prefix: "sdnn",
                seed: [54, 58, 52, 61, 55, 59, 53],
                todayValue: todayHRV,
                usualRange: 50...64,
                usualMedian: 56,
                note: "Apple Watch · SDNN"
            ),
            hrvRMSSD: series(
                prefix: "rmssd",
                seed: [44, 47, 42, 49, 45, 48, 43],
                todayValue: todayReadiness < 55 ? 34 : 49,
                usualRange: 40...52,
                usualMedian: 46,
                note: "Fitbit Air · RMSSD"
            ),
            rhrBpm: series(
                prefix: "rhr",
                seed: [53, 52, 54, 51, 53, 52, 54],
                todayValue: todayRHR,
                usualRange: 50...56,
                usualMedian: 53,
                note: "Usual 50–56 bpm"
            )
        )
    }
}
#endif
