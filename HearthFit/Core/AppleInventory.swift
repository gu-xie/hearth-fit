import Foundation
import HealthKit

/// A receipt for the local stream, kept with its anchor. Never retain route points.
struct AppleInventory: Codable, Equatable {
    private(set) var count = 0
    private(set) var first: Date?
    private(set) var last: Date?
    private(set) var sources = Set<String>()

    mutating func include(start: Date, end: Date, source: String) {
        count += 1
        first = min(first ?? start, start)
        last = max(last ?? end, end)
        sources.insert(source)
    }

    mutating func include(_ samples: [HKSample]) {
        for sample in samples {
            include(start: sample.startDate, end: sample.endDate, source: sample.sourceRevision.source.bundleIdentifier)
        }
    }

    mutating func merge(_ other: Self) {
        count += other.count
        if let date = other.first { first = min(first ?? date, date) }
        if let date = other.last { last = max(last ?? date, date) }
        sources.formUnion(other.sources)
    }

    var summary: String {
        guard count > 0, let first, let last else { return "No data" }
        let range = first.formatted(date: .abbreviated, time: .omitted) + " – " + last.formatted(date: .abbreviated, time: .omitted)
        return "\(count) · \(range) · " + sources.sorted().joined(separator: ", ")
    }
}

struct AppleAccess {
    var disabled = Set<AppleReadType>()
    var foregroundConsent = false

    func allows(_ kind: AppleReadType, active: Bool) -> Bool {
        !disabled.contains(kind) && (kind != .route || (foregroundConsent && active))
    }
}
