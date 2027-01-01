import Foundation

/// HealthKit returns intervals, sometimes split across anchored pages. Keep
/// the minimal interval index alongside the anchor to rebuild a corrected night.
struct AppleSleepInterval: Codable, Equatable, Sendable {
    let id: String
    let device: String
    let product: String?
    let source: String
    let start: Date
    let end: Date
    let zone: TimeZone
    let stage: String
    var zoneSupplied: Bool? = nil
}

struct AppleNight: Equatable {
    var intervals: [AppleSleepInterval]
    var end: Date
    var first: AppleSleepInterval { intervals[0] }

    static func group(_ intervals: [AppleSleepInterval]) -> [Self] {
        let sorted = intervals.filter { $0.end > $0.start }.sorted {
            ($0.device, $0.source, $0.start, $0.id) < ($1.device, $1.source, $1.start, $1.id)
        }
        var groups: [Self] = []
        for interval in sorted {
            if let last = groups.last, last.first.device == interval.device, last.first.source == interval.source,
               interval.start.timeIntervalSince(last.end) <= 30 * 60 {
                let index = groups.count - 1
                groups[index].intervals.append(interval)
                groups[index].end = max(interval.end, last.end)
            } else {
                groups.append(Self(intervals: [interval], end: interval.end))
            }
        }
        return groups
    }

    /// Count the union of actual asleep samples. In-bed time often overlaps all stages.
    func duration(inBed: Bool) -> Int64? {
        var through: Date?
        var total: TimeInterval = 0
        for interval in intervals {
            if inBed ? interval.stage != "in_bed" : ["awake", "in_bed", "unknown"].contains(interval.stage) { continue }
            let from = max(through ?? interval.start, interval.start)
            total += max(0, interval.end.timeIntervalSince(from))
            through = max(from, interval.end)
        }
        return through == nil ? nil : Int64((total * 1000).rounded())
    }
}

extension Date {
    var healthMilliseconds: Int64 { Int64((timeIntervalSince1970 * 1000).rounded()) }
}

struct AppleSleepIndex: Codable, Equatable, Sendable {
    var entries: [String: AppleSleepInterval] = [:]
    var revision: Int64 = 0
    private var aliases: [String: String] = [:]
    private var retired = Set<String>()

    mutating func update(_ additions: [AppleSleepInterval], removing: [UUID]) -> [[String: Any]] {
        let before = AppleNight.group(Array(entries.values))
        for item in additions { entries[item.id] = item }
        for id in removing { entries[id.uuidString] = nil }
        let after = AppleNight.group(Array(entries.values))
        let previous = Dictionary(uniqueKeysWithValues: before.map { ($0.first.id, $0) })
        let live = Set(after.map { $0.first.id })
        revision = max(revision + 1, Date().healthMilliseconds)
        var rows: [[String: Any]] = []
        for night in after where previous[night.first.id] != night {
            var row = night.row(revision: revision)
            // An earlier interval can join a night and later be removed.
            // Never reuse an origin the vault has already tombstoned.
            let key = night.first.id
            if retired.contains(key), aliases[key] == nil {
                aliases[key] = key + ":" + String(revision)
            }
            row["origin_record_id"] = aliases[key] ?? key
            rows.append(row)
        }
        for night in before where !live.contains(night.first.id) {
            var row = night.row(revision: revision)
            let key = night.first.id
            retired.insert(key)
            row["origin_record_id"] = aliases.removeValue(forKey: key) ?? key
            row["is_deleted"] = true
            rows.append(row)
        }
        return rows
    }
}

extension AppleNight {
    func row(revision: Int64) -> [String: Any] {
        let stages: [[String: Any]] = intervals.filter { $0.stage != "in_bed" }.map {
            var stage: [String: Any] = [
                "stage": ["asleep", "unknown"].contains($0.stage) ? "unspecified" : $0.stage,
                "start_ms": $0.start.healthMilliseconds, "end_ms": $0.end.healthMilliseconds
            ]
            if $0.stage == "unknown" { stage["unknown"] = true }
            return stage
        }
        var item: [String: Any] = [
            "origin_record_id": first.id, "device_id": first.device, "originating_app": first.source,
            "start_ms": first.start.healthMilliseconds, "end_ms": end.healthMilliseconds,
            "source_revision": revision, "stages": stages,
            // An in-bed-only session has no recorded asleep intervals. The vault excludes it from totals.
            "asleep_duration_ms": duration(inBed: false) ?? 0
        ]
        if first.zoneSupplied == true {
            item["tz_name"] = first.zone.identifier
            item["start_zone_offset_sec"] = first.zone.secondsFromGMT(for: first.start)
        }
        if let last = intervals.last(where: { $0.end == end }), last.zoneSupplied == true {
            item["end_zone_offset_sec"] = last.zone.secondsFromGMT(for: end)
        }
        item["in_bed_duration_ms"] = duration(inBed: true)
        item["device_kind"] = first.product
        return item
    }
}
