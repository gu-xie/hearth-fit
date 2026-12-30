import Foundation

enum TrendWindow: String, CaseIterable, Hashable, Sendable {
    case sevenDays = "7d"
    case thirtyDays = "30d"
    case ninetyDays = "90d"
}

enum TrendMetric: String, CaseIterable, Hashable, Sendable {
    case readiness
    case sleepHours
    case strain
    case hrvSDNN
    case hrvRMSSD
    case restingHR
}

struct TrendSeries: Equatable, Sendable {
    let metric: TrendMetric
    let window: TrendWindow
    let labels: [String]
    let values: [Double]
    let median28d: Double
    let iqrLow: Double
    let iqrHigh: Double
    let unit: String
    let readout: String
    let sourceCaption: String
}

struct HealthTrendBundle: Equatable, Sendable {
    let window: TrendWindow
    let readiness: TrendSeries?
    let sleep: TrendSeries?
    let strain: TrendSeries?
    let hrvSDNN: TrendSeries?
    let hrvRMSSD: TrendSeries?
    let restingHR: TrendSeries?

    init(
        window: TrendWindow,
        readiness: TrendSeries? = nil,
        sleep: TrendSeries? = nil,
        strain: TrendSeries? = nil,
        hrvSDNN: TrendSeries? = nil,
        hrvRMSSD: TrendSeries? = nil,
        restingHR: TrendSeries? = nil
    ) {
        self.window = window
        self.readiness = readiness
        self.sleep = sleep
        self.strain = strain
        self.hrvSDNN = hrvSDNN
        self.hrvRMSSD = hrvRMSSD
        self.restingHR = restingHR
    }
}

/// Vault-backed trend repository. Phones read 7d/30d/90d series from synced
/// Vault history and never compute 90-day baselines from phone-only data.
protocol HealthTrendsRepository: Sendable {
    func trends(for window: TrendWindow) -> HealthTrendBundle?
}

struct EmptyHealthTrendsRepository: HealthTrendsRepository {
    init() {}
    func trends(for window: TrendWindow) -> HealthTrendBundle? { nil }
}

#if DEBUG
struct SyntheticVaultTrendsRepository: HealthTrendsRepository {
    init() {}

    func trends(for window: TrendWindow) -> HealthTrendBundle? {
        switch window {
        case .sevenDays:
            let labels = ["Wed", "Thu", "Fri", "Sat", "Sun", "Mon", "Tue"]
            return HealthTrendBundle(
                window: .sevenDays,
                readiness: TrendSeries(
                    metric: .readiness,
                    window: .sevenDays,
                    labels: labels,
                    values: [74, 77, 72, 79, 81, 78, 82],
                    median28d: 76,
                    iqrLow: 68,
                    iqrHigh: 84,
                    unit: "pts",
                    readout: "Holding +6 pts above 28d median across 7d · Steady overnight recovery.",
                    sourceCaption: "28d med 76 · IQR 68–84"
                ),
                sleep: TrendSeries(
                    metric: .sleepHours,
                    window: .sevenDays,
                    labels: labels,
                    values: [7.4, 7.8, 6.9, 8.2, 8.0, 7.5, 7.7],
                    median28d: 7.6,
                    iqrLow: 7.1,
                    iqrHigh: 8.1,
                    unit: "h",
                    readout: "Averaging 7h 39m over 7d · Within 21m of your global sleep goal.",
                    sourceCaption: "28d med 7.6h · IQR 7.1–8.1h"
                ),
                strain: TrendSeries(
                    metric: .strain,
                    window: .sevenDays,
                    labels: labels,
                    values: [76.8, 43.1, 80.4, 80.2, 35.6, 82.9, 91.4],
                    median28d: 84.0,
                    iqrLow: 72.0,
                    iqrHigh: 92.0,
                    unit: "load",
                    readout: "Strength contributes 57% of lifting-day load · 7d avg 84.0.",
                    sourceCaption: "Strength + Cardio + Steps"
                ),
                hrvSDNN: TrendSeries(
                    metric: .hrvSDNN,
                    window: .sevenDays,
                    labels: labels,
                    values: [57, 60, 55, 62, 63, 61, 64],
                    median28d: 58,
                    iqrLow: 52,
                    iqrHigh: 64,
                    unit: "ms",
                    readout: "SDNN (Ultra 3) sits at top edge of 28d IQR (+6 ms vs median).",
                    sourceCaption: "SDNN · Apple Watch Ultra 3"
                ),
                hrvRMSSD: TrendSeries(
                    metric: .hrvRMSSD,
                    window: .sevenDays,
                    labels: labels,
                    values: [65, 68, 63, 70, 72, 69, 71],
                    median28d: 66,
                    iqrLow: 60,
                    iqrHigh: 72,
                    unit: "ms",
                    readout: "RMSSD (Fitbit Air) tracked on its own baseline (+5 ms vs median).",
                    sourceCaption: "RMSSD · Fitbit Air"
                ),
                restingHR: TrendSeries(
                    metric: .restingHR,
                    window: .sevenDays,
                    labels: labels,
                    values: [53, 52, 54, 52, 51, 52, 51],
                    median28d: 53,
                    iqrLow: 51,
                    iqrHigh: 55,
                    unit: "bpm",
                    readout: "Overnight RHR trending 2 bpm lower than 28d median.",
                    sourceCaption: "28d med 53 bpm"
                )
            )

        case .thirtyDays:
            let labels = ["W1", "W1+", "W2", "W2+", "W3", "W3+", "W4", "Now"]
            return HealthTrendBundle(
                window: .thirtyDays,
                readiness: TrendSeries(
                    metric: .readiness,
                    window: .thirtyDays,
                    labels: labels,
                    values: [71, 75, 73, 78, 76, 80, 77, 82],
                    median28d: 76,
                    iqrLow: 68,
                    iqrHigh: 84,
                    unit: "pts",
                    readout: "30d trajectory moved +7 pts with fewer sub-65 dips.",
                    sourceCaption: "28d med 76 · IQR 68–84"
                ),
                sleep: TrendSeries(
                    metric: .sleepHours,
                    window: .thirtyDays,
                    labels: labels,
                    values: [7.2, 7.5, 7.4, 7.7, 7.6, 7.9, 7.6, 7.7],
                    median28d: 7.6,
                    iqrLow: 7.1,
                    iqrHigh: 8.1,
                    unit: "h",
                    readout: "30d nightly consistency tightened inside a 48m window.",
                    sourceCaption: "28d med 7.6h · IQR 7.1–8.1h"
                ),
                strain: TrendSeries(
                    metric: .strain,
                    window: .thirtyDays,
                    labels: labels,
                    values: [76.4, 76.8, 83.0, 82.7, 83.1, 86.3, 84.9, 91.4],
                    median28d: 84.0,
                    iqrLow: 72.0,
                    iqrHigh: 92.0,
                    unit: "load",
                    readout: "Progressive strength volume rose +12% over 30d without load spikes.",
                    sourceCaption: "Strength + Cardio + Steps"
                ),
                hrvSDNN: TrendSeries(
                    metric: .hrvSDNN,
                    window: .thirtyDays,
                    labels: labels,
                    values: [54, 56, 57, 59, 58, 61, 60, 64],
                    median28d: 58,
                    iqrLow: 52,
                    iqrHigh: 64,
                    unit: "ms",
                    readout: "30d SDNN median drifted upward from 55 ms to 58 ms.",
                    sourceCaption: "SDNN · Apple Watch Ultra 3"
                ),
                hrvRMSSD: TrendSeries(
                    metric: .hrvRMSSD,
                    window: .thirtyDays,
                    labels: labels,
                    values: [62, 64, 65, 67, 66, 69, 68, 71],
                    median28d: 66,
                    iqrLow: 60,
                    iqrHigh: 72,
                    unit: "ms",
                    readout: "30d RMSSD (Fitbit Air) echoes steady upward drift separately.",
                    sourceCaption: "RMSSD · Fitbit Air"
                ),
                restingHR: TrendSeries(
                    metric: .restingHR,
                    window: .thirtyDays,
                    labels: labels,
                    values: [55, 54, 54, 53, 53, 52, 52, 51],
                    median28d: 53,
                    iqrLow: 51,
                    iqrHigh: 55,
                    unit: "bpm",
                    readout: "Overnight RHR eased by 3 bpm across the 30-day block.",
                    sourceCaption: "28d med 53 bpm"
                )
            )

        case .ninetyDays:
            let labels = ["Oct", "Oct+", "Nov", "Nov+", "Dec", "Dec+", "Now"]
            return HealthTrendBundle(
                window: .ninetyDays,
                readiness: TrendSeries(
                    metric: .readiness,
                    window: .ninetyDays,
                    labels: labels,
                    values: [69, 72, 74, 73, 77, 79, 82],
                    median28d: 76,
                    iqrLow: 68,
                    iqrHigh: 84,
                    unit: "pts",
                    readout: "90d baseline stabilized +9 pts since autumn mesocycle start.",
                    sourceCaption: "28d med 76 · IQR 68–84"
                ),
                sleep: TrendSeries(
                    metric: .sleepHours,
                    window: .ninetyDays,
                    labels: labels,
                    values: [7.0, 7.2, 7.4, 7.5, 7.6, 7.7, 7.7],
                    median28d: 7.6,
                    iqrLow: 7.1,
                    iqrHigh: 8.1,
                    unit: "h",
                    readout: "90d average sleep gained +38m/night after setting an 8.0h target.",
                    sourceCaption: "28d med 7.6h · IQR 7.1–8.1h"
                ),
                strain: TrendSeries(
                    metric: .strain,
                    window: .ninetyDays,
                    labels: labels,
                    values: [68.0, 74.2, 76.5, 81.7, 81.9, 87.1, 91.4],
                    median28d: 84.0,
                    iqrLow: 72.0,
                    iqrHigh: 92.0,
                    unit: "load",
                    readout: "Balanced 90d build: lifting load climbed steadily alongside steady steps.",
                    sourceCaption: "Strength + Cardio + Steps"
                ),
                hrvSDNN: TrendSeries(
                    metric: .hrvSDNN,
                    window: .ninetyDays,
                    labels: labels,
                    values: [51, 53, 55, 56, 58, 60, 64],
                    median28d: 58,
                    iqrLow: 52,
                    iqrHigh: 64,
                    unit: "ms",
                    readout: "90d SDNN (Ultra 3) expanded baseline IQR from 48–58 to 52–64 ms.",
                    sourceCaption: "SDNN · Apple Watch Ultra 3"
                ),
                hrvRMSSD: TrendSeries(
                    metric: .hrvRMSSD,
                    window: .ninetyDays,
                    labels: labels,
                    values: [59, 61, 63, 64, 66, 68, 71],
                    median28d: 66,
                    iqrLow: 60,
                    iqrHigh: 72,
                    unit: "ms",
                    readout: "90d RMSSD (Fitbit Air) tracked independently with zero cross-mixing.",
                    sourceCaption: "RMSSD · Fitbit Air"
                ),
                restingHR: TrendSeries(
                    metric: .restingHR,
                    window: .ninetyDays,
                    labels: labels,
                    values: [56, 55, 54, 54, 53, 52, 51],
                    median28d: 53,
                    iqrLow: 51,
                    iqrHigh: 55,
                    unit: "bpm",
                    readout: "90d overnight RHR down 5 bpm across consistent training weeks.",
                    sourceCaption: "28d med 53 bpm"
                )
            )
        }
    }
}
#endif
