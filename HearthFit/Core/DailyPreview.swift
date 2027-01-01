import Foundation
import HealthKit

/// Calendar days are presentation data only. Never mint synthetic HealthKit
/// identifiers or advance the raw sample anchor for a daily statistic.
struct DailyPreview: Codable, Sendable {
    let day: String
    let metric: String
    let value: Double

    static let kinds: [AppleReadType] = [.stepCount, .activeEnergyBurned, .distanceWalkingRunning]
    static let path = "/api/v1/sync/canonical/daily"

    static func read(_ kind: AppleReadType, store: HKHealthStore, now: Date) async throws -> [Self] {
        guard let type = kind.sampleType as? HKQuantityType, kinds.contains(kind) else { return [] }
        let calendar = Calendar.current
        let midnight = calendar.startOfDay(for: now)
        guard let start = calendar.date(byAdding: .day, value: -89, to: midnight) else { return [] }
        let predicate = HKQuery.predicateForSamples(withStart: start, end: now)
        let query = HKStatisticsCollectionQueryDescriptor(predicate: .quantitySample(type: type, predicate: predicate),
            options: .cumulativeSum, anchorDate: midnight, intervalComponents: DateComponents(day: 1))
        let collection = try await query.result(for: store)
        return (0..<90).compactMap { offset in
            guard let date = calendar.date(byAdding: .day, value: -offset, to: midnight),
                  let quantity = collection.statistics(for: date)?.sumQuantity(),
                  let value = kind.canonicalValue(quantity) else { return nil }
            return Self(day: VaultTrendsDateFormat.formatDay(date, calendar: calendar),
                        metric: kind.metric.id, value: value)
        }
    }
}
