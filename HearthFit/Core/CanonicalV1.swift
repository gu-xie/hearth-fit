import CanonicalWire
import CryptoKit
import Foundation
import PulseBridgeKit

struct ReplicaWorkout: Decodable, Sendable, Equatable {
    struct Source: Decodable, Sendable, Equatable {
        let ecosystem, originRecordId, deviceId: String
        let revision: Int64
    }
    struct Lift: Codable, Sendable, Equatable {
        let id, exercise: String
        let reps, weightG: Int?
    }
    struct HeartRate: Decodable, Sendable, Equatable {
        let sampleCount: Int
        let meanBpm, peakBpm: Int?
        let ecosystems: [String]
    }
    let date, subtype: String
    let title: String?
    let startMs, endMs, activeMs: Int64
    let sources: [Source]
    let sets: [Lift]
    let reviewIds: [String]
    let effort: Int
    let effortMethod: String
    let distanceMm, activeEnergyMkcal: Int64?
    let hr: HeartRate
}

struct ReplicaNight: Decodable, Sendable, Equatable {
    struct Stage: Decodable, Sendable, Equatable {
        let startMs, endMs: Int64
        let stage: String
    }
    let startMs, endMs, asleepMs: Int64
    let ecosystem: String
    let stages: [Stage]
}

struct ReplicaDay: Decodable, Sendable, Equatable {
    struct Effort: Decodable, Sendable, Equatable {
        let id: String
        let effort: Int
    }
    let date: String
    let steps, strainMilli, readiness: Int?
    let distanceMm, activeEnergyMkcal, hrvMilliMs, rhrMilliBpm: Int?
    let hrvMethod, message: String?
    let sleep: ReplicaNight?
    let workoutEfforts: [Effort]?
    let sourceCounts: [String: Int]?
}

struct CanonicalRecord: Sendable {
    enum Kind: String, Sendable { case day, today, sources, workout }
    let kind: Kind
    let id: String
    let json: String
    let day: ReplicaDay?
    let workout: ReplicaWorkout?
    let counts: [String: Int]?
    var date: String? { day?.date ?? workout?.date }

    init(kind: Kind, id: String, json: String) throws {
        self.kind = kind
        self.id = id
        self.json = json
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let data = Data(json.utf8)
        day = kind == .today || kind == .day ? try decoder.decode(ReplicaDay.self, from: data) : nil
        workout = kind == .workout ? try decoder.decode(ReplicaWorkout.self, from: data) : nil
        struct Sources: Decodable { let sourceCounts: [String: Int] }
        counts = kind == .sources ? try decoder.decode(Sources.self, from: data).sourceCounts : nil
        if let workout {
            guard !workout.sources.isEmpty, workout.endMs >= workout.startMs, workout.activeMs >= 0,
                  (1...10).contains(workout.effort) else { throw ReplicaFailure.invalidPage }
        }
        if let date {
            guard VaultTrendsDateFormat.parseDayComponents(date) != nil else { throw ReplicaFailure.invalidPage }
        }
        guard kind != .day || (date == id && day?.workoutEfforts != nil && day?.sourceCounts != nil),
              kind != .sources || id == "all", kind != .today || id == "today" else {
            throw ReplicaFailure.invalidPage
        }
    }

    var semanticJSON: String {
        #"{"data":\#(json),"id":\#(CanonicalJSON.quote(id)),"kind":"\#(kind.rawValue)"}"#
    }
}

/// The wire representation has explicit nulls. Re-encoding a Decodable model
/// would lose them. Foundation's sortedKeys also uses a different collation.
enum CanonicalJSON {
    typealias Object = [String: Any]

    static func quote(_ string: String) -> String {
        var result = "\""
        for scalar in string.unicodeScalars {
            switch scalar.value {
            case 34: result += "\\\""
            case 92: result += "\\\\"
            case 8: result += "\\b"
            case 9: result += "\\t"
            case 10: result += "\\n"
            case 12: result += "\\f"
            case 13: result += "\\r"
            case 0...31: result += String(format: "\\u%04x", scalar.value)
            default: result.unicodeScalars.append(scalar)
            }
        }
        return result + "\""
    }

    static func less(_ a: String, _ b: String) -> Bool { a.utf8.lexicographicallyPrecedes(b.utf8) }

    static func encode(_ value: Any, key: String = "") throws -> String {
        if value is NSNull { return "null" }
        if let text = value as? String { return quote(text) }
        if let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
           let integer = Int64(number.stringValue), integer.magnitude < 1 << 53 {
            return String(integer)
        }
        if let object = value as? Object {
            let fields = try object.keys.sorted(by: less).map { name in
                try quote(name) + ":" + encode(object[name]!, key: name)
            }
            return "{" + fields.joined(separator: ",") + "}"
        }
        if var array = value as? [Any] {
            if let strings = array as? [String] {
                array = strings.sorted(by: less)
            } else if let rows = array as? [Object] {
                let keys: [String]
                switch key {
                case "sources": keys = ["ecosystem", "origin_record_id", "device_id"]
                case "stages": keys = ["start_ms", "end_ms", "stage"]
                default: keys = ["id"]
                }
                array = rows.sorted { a, b in
                    for field in keys {
                        if let x = a[field] as? Int64, let y = b[field] as? Int64, x != y { return x < y }
                        if let x = a[field] as? String, let y = b[field] as? String,
                           !x.utf8.elementsEqual(y.utf8) { return less(x, y) }
                    }
                    return false
                }
            }
            return try "[" + array.map { try encode($0) }.joined(separator: ",") + "]"
        }
        throw ReplicaFailure.invalidPage
    }
}

struct CanonicalPage: Sendable {
    struct Mutation: Sendable {
        let kind: CanonicalRecord.Kind
        let id: String
        let revision: Int64
        let date: String?
        let json: String?
        let replacement: String?
    }
    let revision: Int64
    let zone: String
    let next, changes: String?
    let rows: [Mutation]
    let raw: Data

    let validatedWire: Bool

    // Store canonical upserts as their validated source slices. UI decoding
    // belongs on the read path, never in the middle of a durable transfer.
    private init?(wire bytes: Data) {
        let scanned = bytes.withUnsafeBytes { data -> (Int64, String, String?, String?, [Mutation])? in
            let buffer = data.bindMemory(to: UInt8.self)
            guard let pointer = hf_scan(buffer.baseAddress, buffer.count) else { return nil }
            defer { hf_free(pointer) }
            let page = pointer.pointee
            func text(_ span: HFSpan) -> String {
                String(decoding: buffer[span.start..<(span.start + span.length)], as: UTF8.self)
            }
            func optional(_ span: HFSpan) -> String? { span.length == 0 ? nil : text(span) }
            let zone = text(page.zone)
            guard TimeZone(identifier: zone) != nil else { return nil }
            var rows = [Mutation]()
            rows.reserveCapacity(page.count)
            for row in UnsafeBufferPointer(start: page.rows, count: page.count) {
                guard let kind = CanonicalRecord.Kind(rawValue: text(row.kind)) else { return nil }
                rows.append(Mutation(kind: kind, id: text(row.id), revision: row.revision,
                                     date: optional(row.date), json: text(row.data), replacement: nil))
            }
            return (page.revision, zone, optional(page.next), optional(page.changes), rows)
        }
        guard let scanned else { return nil }
        (revision, zone, next, changes, rows) = scanned
        raw = bytes
        validatedWire = true
    }

    init(_ bytes: Data) throws {
        if let wire = Self(wire: bytes) {
            self = wire
            return
        }
        validatedWire = false
        typealias Object = CanonicalJSON.Object
        func nullable(_ value: Any?) throws -> String? {
            if value is NSNull { return nil }
            guard let text = value as? String, !text.isEmpty else { throw ReplicaFailure.invalidPage }
            return text
        }
        guard let header = try JSONSerialization.jsonObject(with: bytes) as? Object,
              header["version"] as? Int == 1, let revision = header["revision"] as? Int64, revision >= 0,
              let zone = header["reporting_time_zone"] as? String, TimeZone(identifier: zone) != nil,
              let mutations = header["records"] as? [Object] else { throw ReplicaFailure.invalidPage }
        raw = bytes
        self.revision = revision
        self.zone = zone
        next = try nullable(header["next_cursor"])
        changes = try nullable(header["changes_cursor"])
        guard (next == nil) != (changes == nil) else { throw ReplicaFailure.invalidPage }
        rows = try mutations.map { row in
            guard let rawKind = row["kind"] as? String, let kind = CanonicalRecord.Kind(rawValue: rawKind),
                  let id = row["id"] as? String, !id.isEmpty,
                  let version = row["revision"] as? Int64, version > 0, version <= revision else {
                throw ReplicaFailure.invalidPage
            }
            let replacement = try nullable(row["replaced_by"])
            let record: CanonicalRecord?
            if row["data"] is NSNull {
                guard replacement == nil || (kind == .workout && replacement != id) else { throw ReplicaFailure.invalidPage }
                record = nil
            } else {
                guard replacement == nil, let fields = row["data"] as? Object else { throw ReplicaFailure.invalidPage }
                let required: Set<String> = switch kind {
                case .sources: ["source_counts"]
                case .today: ["date", "steps", "strain_milli", "sleep", "readiness", "message"]
                case .day: ["date", "steps", "distance_mm", "active_energy_mkcal", "sleep", "hrv_milli_ms",
                            "hrv_method", "rhr_milli_bpm", "readiness", "strain_milli", "workout_efforts", "source_counts"]
                case .workout: ["date", "start_ms", "end_ms", "active_ms", "title", "subtype", "sources", "sets",
                                "review_ids", "effort", "effort_method", "distance_mm", "active_energy_mkcal", "hr"]
                }
                guard Set(fields.keys) == required else { throw ReplicaFailure.invalidPage }
                if kind == .workout {
                    guard let hr = fields["hr"] as? Object,
                          Set(hr.keys) == ["sample_count", "mean_bpm", "peak_bpm", "ecosystems"],
                          let sets = fields["sets"] as? [Object],
                          sets.allSatisfy({ Set($0.keys) == ["id", "exercise", "reps", "weight_g"] }) else {
                        throw ReplicaFailure.invalidPage
                    }
                }
                record = try CanonicalRecord(kind: kind, id: id, json: CanonicalJSON.encode(fields))
            }
            return Mutation(kind: kind, id: id, revision: version, date: record?.date,
                            json: record?.json, replacement: replacement)
        }
    }
}
