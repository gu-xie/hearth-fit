import Foundation

struct VaultTrendDay {
    let date: Date
    let readings: HealthDay?
}

/// Reads daily aggregates from the vault only. Dates are in the vault calendar.
protocol VaultHealthRepository {
    var calendar: Calendar { get }
    func dailyReadings(from start: Date, through end: Date) throws -> [Date: HealthDay]
}

extension VaultHealthRepository {
    func trends90(through date: Date) throws -> [VaultTrendDay] {
        let end = calendar.startOfDay(for: date)
        let days = try (-89...0).map { offset -> Date in
            guard let day = calendar.date(byAdding: .day, value: offset, to: end) else {
                throw CocoaError(.coderInvalidValue)
            }
            return calendar.startOfDay(for: day)
        }
        let records = try dailyReadings(from: days[0], through: end)
        return days.map { VaultTrendDay(date: $0, readings: records[$0]) }
    }
}

#if DEBUG || SWIFT_PACKAGE
struct SyntheticVaultHealthRepository: VaultHealthRepository {
    let calendar: Calendar
    let records: [Date: HealthDay]

    func dailyReadings(from start: Date, through end: Date) -> [Date: HealthDay] {
        records.filter { (start...end).contains($0.key) }
    }
}
#endif
