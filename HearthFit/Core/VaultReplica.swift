import Foundation
import os

/// The only input is an authenticated, decrypted GET /api/v1/sync/training/pull.
/// This port deliberately has no mutation or conflict-resolution operation.
protocol ReplicaVault: Sendable {
    func trainingPull(sinceRevision: Int64) async throws -> Data
}

struct ReplicaSnapshot: Codable, Equatable, Sendable {
    enum Kind: String, Codable, Sendable, CaseIterable {
        case workout, set, gym, routine, preference, review
        case dayPlanOverride = "day_plan_override"

        var collection: String {
            switch self {
            case .preference: "preferences"
            case .dayPlanOverride: "day_plan_overrides"
            default: rawValue + "s"
            }
        }

        var label: String {
            switch self {
            case .workout: "Workout"
            case .set: "Logged set"
            case .gym: "Gym profile"
            case .routine: "Saved routine"
            case .preference: "Training setting"
            case .review: "Workout review"
            case .dayPlanOverride: "Day plan override"
            }
        }
    }

    struct Key: Codable, Hashable, Sendable {
        let kind: Kind
        let id: String
    }

    struct Row: Codable, Equatable, Sendable {
        let revision: Int64
        // A nil payload is a durable deletion marker, never a pre-delete snapshot.
        let payload: Data?
    }

    let vaultID: UUID
    private(set) var revision: Int64 = 0
    private(set) var rows: [Key: Row] = [:]

    func advancing(with data: Data) throws -> Self {
        typealias Object = [String: Any]
        guard let pull = try JSONSerialization.jsonObject(with: data) as? Object,
              pull["since_revision"] as? Int64 == revision,
              let current = pull["current_revision"] as? Int64, current >= revision,
              let deleted = pull["tombstones"] as? [Object] else { throw ReplicaError.invalid }

        var result = self
        var mismatchesByKey: [Key: ReplicaMismatch] = [:]
        func recordMismatch(
            key: Key,
            revision: Int64,
            iCloudRow: Row?,
            macVaultRow: Row?,
            macVaultFallback: String = "Removed in Mac vault"
        ) {
            guard mismatchesByKey[key] == nil else { return }
            mismatchesByKey[key] = Self.makeMismatch(
                key: key,
                revision: revision,
                iCloudRow: iCloudRow,
                macVaultRow: macVaultRow,
                macVaultFallback: macVaultFallback
            )
        }

        func put(_ kind: Kind, _ id: String?, _ version: Any?, _ payload: Data?) throws {
            guard let id, !id.isEmpty, let version = version as? Int64,
                  version > 0, version <= current else { throw ReplicaError.invalid }
            let key = Key(kind: kind, id: id)
            let incoming = Row(revision: version, payload: payload)
            if version <= revision {
                guard let old = rows[key], old.revision == version else { throw ReplicaError.invalid }
                if old != incoming {
                    recordMismatch(key: key, revision: version, iCloudRow: old, macVaultRow: incoming)
                }
                return
            }
            if let old = result.rows[key] {
                if old.revision > version || (old.revision == version && old.payload == nil) { return }
                if old.revision == version && payload != nil {
                    if old != incoming {
                        recordMismatch(key: key, revision: version, iCloudRow: old, macVaultRow: incoming)
                    }
                    return
                }
            }
            result.rows[key] = incoming
        }

        // Drop an existing native review if the vault retargets it. Never
        // create a replica key or tombstone for an imported review.
        func excludeReview(_ id: String?, _ version: Any?) throws {
            guard let id, let version = version as? Int64, version > 0, version <= current
            else { throw ReplicaError.invalid }
            let key = Key(kind: .review, id: id)
            guard let old = result.rows[key] else { return }
            if old.revision == version {
                recordMismatch(
                    key: key,
                    revision: version,
                    iCloudRow: old,
                    macVaultRow: nil,
                    macVaultFallback: "Removed in Mac vault"
                )
                return
            }
            if old.revision < version { result.rows.removeValue(forKey: key) }
        }

        for kind in Kind.allCases {
            let records: [Object]
            if kind == .dayPlanOverride, pull[kind.collection] == nil {
                records = []
            } else {
                guard let parsed = pull[kind.collection] as? [Object] else { throw ReplicaError.invalid }
                records = parsed
            }
            for record in records {
                let id: String?
                switch kind {
                case .preference:
                    guard let scope = record["scope"] as? String, let key = record["pref_key"] as? String
                    else { throw ReplicaError.invalid }
                    guard Self.safePreference(scope, key) else { continue }
                    id = scope + ":" + key
                case .review:
                    id = record["review_id"] as? String
                    guard Self.nativeReview(record) else {
                        try excludeReview(id, record["revision"])
                        continue
                    }
                case .dayPlanOverride:
                    guard let date = record["date"] as? String,
                          DayPlanOverride.isValidDateKey(date),
                          let rawKind = record["kind"] as? String,
                          DayPlanKind(rawValue: rawKind) != nil
                    else { throw ReplicaError.invalid }
                    id = date
                default: id = record["id"] as? String
                }
                let version = record["revision"]
                let payload = try JSONSerialization.data(withJSONObject: Self.trainingFields(record), options: .sortedKeys)
                try put(kind, id, version, payload)
            }
        }
        for marker in deleted {
            guard let type = marker["entity_type"] as? String else { throw ReplicaError.invalid }
            if type == "triage_decision" { continue }
            guard let kind = Kind(rawValue: type),
                  let id = marker["entity_id"] as? String else { throw ReplicaError.invalid }
            if kind == .review {
                let prior = marker["pre_delete_snapshot"] as? Object ?? [:]
                guard Self.nativeReview(prior) else {
                    try excludeReview(id, marker["deleted_revision"])
                    continue
                }
            }
            if kind == .preference {
                let parts = id.split(separator: ":", maxSplits: 1)
                guard parts.count == 2 else { throw ReplicaError.invalid }
                guard Self.safePreference(String(parts[0]), String(parts[1])) else { continue }
            }
            if kind == .dayPlanOverride {
                guard DayPlanOverride.isValidDateKey(id) else { throw ReplicaError.invalid }
            }
            try put(kind, id, marker["deleted_revision"], nil)
        }
        if !mismatchesByKey.isEmpty {
            let sorted = mismatchesByKey.values.sorted {
                ($0.key.kind.rawValue, $0.key.id) < ($1.key.kind.rawValue, $1.key.id)
            }
            throw ReplicaError.mismatch(sorted)
        }
        result.revision = current
        return result
    }

    /// Reconciles stored rows (at revisions `<= revision`) and any newer vault changes against
    /// an authoritative full pull (`since_revision = 0`) on reconnect.
    func reconciling(with data: Data) throws -> Self {
        if revision == 0 && rows.isEmpty {
            return try advancing(with: data)
        }
        typealias Object = [String: Any]
        guard let pull = try JSONSerialization.jsonObject(with: data) as? Object,
              pull["since_revision"] as? Int64 == 0,
              let current = pull["current_revision"] as? Int64, current >= revision,
              let deleted = pull["tombstones"] as? [Object],
              let reviews = pull[Kind.review.collection] as? [Object] else { throw ReplicaError.invalid }

        let authoritative = try ReplicaSnapshot(vaultID: vaultID).advancing(with: data)
        var excludedReviewRevisions: [String: Int64] = [:]
        for record in reviews where !Self.nativeReview(record) {
            guard let id = record["review_id"] as? String, !id.isEmpty,
                  let version = record["revision"] as? Int64, version > 0, version <= current
            else { throw ReplicaError.invalid }
            excludedReviewRevisions[id] = max(excludedReviewRevisions[id] ?? 0, version)
        }
        for marker in deleted where marker["entity_type"] as? String == Kind.review.rawValue {
            let prior = marker["pre_delete_snapshot"] as? Object ?? [:]
            guard !Self.nativeReview(prior) else { continue }
            guard let id = marker["entity_id"] as? String, !id.isEmpty,
                  let version = marker["deleted_revision"] as? Int64, version > 0, version <= current
            else { throw ReplicaError.invalid }
            excludedReviewRevisions[id] = max(excludedReviewRevisions[id] ?? 0, version)
        }

        var merged = authoritative
        let sortedKeys = rows.keys.sorted { ($0.kind.rawValue, $0.id) < ($1.kind.rawValue, $1.id) }
        var mismatches: [ReplicaMismatch] = []
        for key in sortedKeys {
            guard let old = rows[key] else { continue }
            if let incoming = authoritative.rows[key] {
                if incoming.revision > old.revision { continue }
                if incoming.revision == old.revision {
                    if old == incoming { continue }
                    // A vault tombstone wins same-revision ties without retaining deleted payloads.
                    if old.payload != nil && incoming.payload == nil { continue }
                    mismatches.append(
                        Self.makeMismatch(
                            key: key,
                            revision: old.revision,
                            iCloudRow: old,
                            macVaultRow: incoming
                        )
                    )
                    continue
                }
                mismatches.append(
                    Self.makeMismatch(
                        key: key,
                        revision: old.revision,
                        iCloudRow: old,
                        macVaultRow: incoming
                    )
                )
                continue
            }
            // If this key is already tombstoned locally and the authoritative vault snapshot
            // has no live row for it, keep the tombstone and never resurrect or flag drift.
            if old.payload == nil {
                merged.rows[key] = old
                continue
            }
            if key.kind == .review, let excludedRev = excludedReviewRevisions[key.id] {
                if excludedRev > old.revision { continue }
                mismatches.append(
                    Self.makeMismatch(
                        key: key,
                        revision: old.revision,
                        iCloudRow: old,
                        macVaultRow: nil,
                        macVaultFallback: "Removed in Mac vault"
                    )
                )
                continue
            }
            mismatches.append(
                Self.makeMismatch(
                    key: key,
                    revision: old.revision,
                    iCloudRow: old,
                    macVaultRow: nil,
                    macVaultFallback: "Removed in Mac vault"
                )
            )
        }
        if !mismatches.isEmpty {
            throw ReplicaError.mismatch(mismatches)
        }
        return merged
    }

    /// Explicit vault-authoritative replacement used only after the user confirms a triage item.
    /// Still rejects rolled-back cursors, malformed batches, and intra-batch vault contradictions.
    func replacingWithAuthoritative(_ data: Data) throws -> Self {
        let authoritative = try ReplicaSnapshot(vaultID: vaultID).advancing(with: data)
        guard authoritative.revision >= revision else { throw ReplicaError.invalid }
        return authoritative
    }

    private static func nativeReview(_ record: [String: Any]) -> Bool {
        guard record["target_kind"] as? String == "training_workout",
              let id = record["training_workout_id"] as? String, !id.isEmpty else { return false }
        return ["external_workout_id", "ecosystem", "review_namespace", "opaque_key_hash"].allSatisfy {
            record[$0] == nil || record[$0] is NSNull
        }
    }

    // Arbitrary device preferences may contain credentials or private consent settings.
    private static func safePreference(_ scope: String, _ key: String) -> Bool {
        scope == "setting" && [
            "default_split", "unit", "sleep_goal_minutes", "rest_seconds", "default_gym_id",
            "day_plan_override", "dayPlanOverride"
        ].contains(key)
    }

    // Replica opt-in never grants route consent. Project only known training
    // fields, including inside plans, rather than forwarding new vault fields.
    private static let fields: Set<String> = [
        "id", "revision", "updated_at", "name", "unit", "equipment", "bar_range", "dumbbell_range",
        "single_dumbbell", "bar_plates", "bar_plate_pairs", "use_plate_increments", "custom_ranges",
        "split", "minutes", "source_gym_name", "default_mode", "lifts", "status", "gym_id", "plan",
        "started_at", "finished_at", "prepared_set", "rest_started_at", "rest_until", "workout_id",
        "completed_index", "exercise", "load", "reps", "is_warmup", "reps_in_reserve", "logged_at",
        "scope", "pref_key", "value", "review_id", "target_kind", "training_workout_id",
        "custom_muscles", "effort", "feelings", "notes",
        "day_plan_override", "dayPlanOverride", "day_plan_kind", "date", "kind",
        "gym", "sets", "isReplay", "isCustom", "pinned", "supersetID", "weightUnconfirmed", "isWarmup",
        "bar", "dumbbell", "singleDumbbell", "barPlates", "barPlatePairs", "usePlateIncrements",
        "customRanges", "minimum", "maximum", "increment", "available", "repsInReserve"
    ]

    private static let metadataSummaryKeys: Set<String> = [
        "id", "revision", "review_id", "target_kind", "training_workout_id", "scope"
    ]

    private static func makeMismatch(
        key: Key,
        revision: Int64,
        iCloudRow: Row?,
        macVaultRow: Row?,
        macVaultFallback: String = "Removed in Mac vault"
    ) -> ReplicaMismatch {
        let summaries = summarizePair(
            iCloudRow: iCloudRow,
            macVaultRow: macVaultRow,
            macVaultFallback: macVaultFallback
        )
        return ReplicaMismatch(
            key: key,
            revision: revision,
            iCloudCopy: summaries.iCloud,
            macVaultCopy: summaries.macVault
        )
    }

    /// Formats concise, deterministic, human-readable summaries of both the stored iCloud copy
    /// and the authoritative Mac vault copy for local triage display only. Never logs values.
    private static func summarizePair(
        iCloudRow: Row?,
        macVaultRow: Row?,
        macVaultFallback: String
    ) -> (iCloud: String, macVault: String) {
        let iCloudObject = iCloudRow?.payload.flatMap(decodeObject)
        let macVaultObject = macVaultRow?.payload.flatMap(decodeObject)

        if let iCloudRow, let macVaultRow, let lhs = iCloudObject, let rhs = macVaultObject {
            let allKeys = Set(lhs.keys).union(rhs.keys).sorted()
            let differingAll = allKeys.filter { key in
                canonicalJSONString(lhs[key]) != canonicalJSONString(rhs[key])
            }
            let differingContent = differingAll.filter { !metadataSummaryKeys.contains($0) }
            let revisionDiffers = iCloudRow.revision != macVaultRow.revision

            var lhsParts: [String] = []
            var rhsParts: [String] = []
            if revisionDiffers {
                lhsParts.append("Revision: \(iCloudRow.revision)")
                rhsParts.append("Revision: \(macVaultRow.revision)")
            }

            let selectedKeys: [String]
            if !differingContent.isEmpty {
                selectedKeys = differingContent
            } else if !differingAll.isEmpty {
                selectedKeys = differingAll.filter { $0 != "revision" }
            } else {
                selectedKeys = allKeys.filter { !metadataSummaryKeys.contains($0) }
            }

            for field in selectedKeys {
                let label = humanLabel(for: field)
                let (lhsValue, rhsValue) = diffPair(lhs: lhs[field], rhs: rhs[field])
                lhsParts.append("\(label): \(lhsValue)")
                rhsParts.append("\(label): \(rhsValue)")
            }

            let iCloudSummary = lhsParts.isEmpty ? "Present (revision \(iCloudRow.revision))" : lhsParts.joined(separator: " · ")
            let macVaultSummary = rhsParts.isEmpty ? "Present (revision \(macVaultRow.revision))" : rhsParts.joined(separator: " · ")
            return (iCloudSummary, macVaultSummary)
        }

        let iCloudSummary: String = {
            guard let iCloudRow else { return "Missing in iCloud" }
            guard let payload = iCloudRow.payload else { return "Removed in iCloud" }
            return summarizeSinglePayload(payload, revision: iCloudRow.revision)
        }()

        let macVaultSummary: String = {
            guard let macVaultRow else { return macVaultFallback }
            guard let payload = macVaultRow.payload else { return "Removed in Mac vault" }
            return summarizeSinglePayload(payload, revision: macVaultRow.revision)
        }()

        return (iCloudSummary, macVaultSummary)
    }

    private static let elementContextKeys = ["exercise", "name", "title"]

    private static func elementContextLabel(in object: [String: Any]) -> (key: String, value: String)? {
        for key in elementContextKeys {
            if let text = object[key] as? String, !text.isEmpty {
                return (key, text)
            }
        }
        return nil
    }

    private static func isScalarValue(_ value: Any) -> Bool {
        !(value is [String: Any]) && !(value is [Any])
    }

    private static func isScalarArray(_ array: [Any]) -> Bool {
        array.allSatisfy(isScalarValue)
    }

    private static func diffPair(lhs: Any?, rhs: Any?) -> (String, String) {
        if let lhsObj = lhs as? [String: Any], let rhsObj = rhs as? [String: Any] {
            return diffObject(lhsObj, rhsObj)
        }
        if let lhsArr = lhs as? [Any], let rhsArr = rhs as? [Any] {
            return diffArray(lhsArr, rhsArr)
        }
        let lhsText = formatValue(lhs)
        let rhsText = formatValue(rhs)
        if lhsText == rhsText && canonicalJSONString(lhs) != canonicalJSONString(rhs) {
            return (typeQualifiedValue(lhs), typeQualifiedValue(rhs))
        }
        return (lhsText, rhsText)
    }

    private static func diffObject(_ lhs: [String: Any], _ rhs: [String: Any]) -> (String, String) {
        let allKeys = Set(lhs.keys).union(rhs.keys).sorted()
        let differingKeys = allKeys.filter { key in
            canonicalJSONString(lhs[key]) != canonicalJSONString(rhs[key])
        }
        guard !differingKeys.isEmpty else {
            return (formatObject(lhs), formatObject(rhs))
        }
        var lhsEntries: [String] = []
        var rhsEntries: [String] = []
        for key in differingKeys {
            let label = humanLabel(for: key)
            let (lhsValue, rhsValue) = diffPair(lhs: lhs[key], rhs: rhs[key])
            lhsEntries.append("\(label): \(lhsValue)")
            rhsEntries.append("\(label): \(rhsValue)")
        }
        return (lhsEntries.joined(separator: ", "), rhsEntries.joined(separator: ", "))
    }

    private static func diffArray(_ lhs: [Any], _ rhs: [Any]) -> (String, String) {
        if isScalarArray(lhs) && isScalarArray(rhs) {
            let lhsText = formatValue(lhs)
            let rhsText = formatValue(rhs)
            if lhsText == rhsText && canonicalJSONString(lhs) != canonicalJSONString(rhs) {
                return (
                    lhs.map(typeQualifiedValue).joined(separator: ", "),
                    rhs.map(typeQualifiedValue).joined(separator: ", ")
                )
            }
            return (lhsText, rhsText)
        }
        if lhs.isEmpty {
            return ("None", formatStructuredArray(rhs))
        }
        if rhs.isEmpty {
            return (formatStructuredArray(lhs), "None")
        }

        let count = max(lhs.count, rhs.count)
        var lhsEntries: [String] = []
        var rhsEntries: [String] = []
        for index in 0..<count {
            let lhsElement: Any? = index < lhs.count ? lhs[index] : nil
            let rhsElement: Any? = index < rhs.count ? rhs[index] : nil
            if let lhsElement, let rhsElement,
               canonicalJSONString(lhsElement) == canonicalJSONString(rhsElement) {
                continue
            }
            let (lhsEntry, rhsEntry) = diffArrayElement(index: index, lhs: lhsElement, rhs: rhsElement)
            lhsEntries.append(lhsEntry)
            rhsEntries.append(rhsEntry)
        }
        if lhsEntries.isEmpty && rhsEntries.isEmpty {
            return (formatStructuredArray(lhs), formatStructuredArray(rhs))
        }
        return (lhsEntries.joined(separator: "; "), rhsEntries.joined(separator: "; "))
    }

    private static func diffArrayElement(index: Int, lhs: Any?, rhs: Any?) -> (String, String) {
        let prefix = "#\(index + 1)"
        if let lhsObj = lhs as? [String: Any], let rhsObj = rhs as? [String: Any] {
            let allKeys = Set(lhsObj.keys).union(rhsObj.keys).sorted()
            let differingKeys = allKeys.filter { key in
                canonicalJSONString(lhsObj[key]) != canonicalJSONString(rhsObj[key])
            }
            guard !differingKeys.isEmpty else {
                return ("\(prefix) \(formatElementObject(lhsObj))", "\(prefix) \(formatElementObject(rhsObj))")
            }
            var lhsParts: [String] = []
            var rhsParts: [String] = []
            for key in differingKeys {
                let label = humanLabel(for: key)
                let (lhsValue, rhsValue) = diffPair(lhs: lhsObj[key], rhs: rhsObj[key])
                lhsParts.append("\(label): \(lhsValue)")
                rhsParts.append("\(label): \(rhsValue)")
            }
            let lhsBody = lhsParts.joined(separator: ", ")
            let rhsBody = rhsParts.joined(separator: ", ")

            let lhsContext = elementContextLabel(in: lhsObj)
            let rhsContext = elementContextLabel(in: rhsObj)
            if let lhsContext, let rhsContext,
               lhsContext.key == rhsContext.key, lhsContext.value == rhsContext.value {
                return ("\(prefix) \(lhsContext.value) (\(lhsBody))", "\(prefix) \(rhsContext.value) (\(rhsBody))")
            }
            return ("\(prefix) \(lhsBody)", "\(prefix) \(rhsBody)")
        }
        if let lhsObj = lhs as? [String: Any], rhs == nil {
            return ("\(prefix) \(formatElementObject(lhsObj))", "\(prefix) —")
        }
        if lhs == nil, let rhsObj = rhs as? [String: Any] {
            return ("\(prefix) —", "\(prefix) \(formatElementObject(rhsObj))")
        }
        let (lhsValue, rhsValue) = diffPair(lhs: lhs, rhs: rhs)
        return ("\(prefix) \(lhsValue)", "\(prefix) \(rhsValue)")
    }

    private static func summarizeSinglePayload(_ payload: Data, revision: Int64) -> String {
        guard let object = decodeObject(payload) else {
            return "Present (revision \(revision))"
        }
        let sortedKeys = object.keys.sorted()
        let contentKeys = sortedKeys.filter { !metadataSummaryKeys.contains($0) }
        let selectedKeys = contentKeys.isEmpty ? sortedKeys.filter { $0 != "revision" } : contentKeys
        let parts = selectedKeys.map { field in
            "\(humanLabel(for: field)): \(formatValue(object[field]))"
        }
        return parts.isEmpty ? "Present (revision \(revision))" : parts.joined(separator: " · ")
    }

    private static func decodeObject(_ data: Data) -> [String: Any]? {
        // Project only the display copy. Mismatch detection and resolution use
        // the original payload and key, even when the differences are private.
        guard let object = try? JSONSerialization.jsonObject(with: data) else { return nil }
        return displayFields(object) as? [String: Any]
    }

    private static func displayFields(_ value: Any) -> Any {
        if let array = value as? [Any] { return array.map(displayFields) }
        if let object = value as? [String: Any] {
            let gymSelection = object["pref_key"] as? String == "default_gym_id"
            return object.filter { key, _ in
                key != "id" && !key.hasSuffix("_id") && !key.hasSuffix("ID")
                    && key != "pref_key" && !(gymSelection && key == "value")
            }.mapValues(displayFields)
        }
        if let text = value as? String {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if UUID(uuidString: trimmed) != nil || trimmed.hasPrefix("{") || trimmed.hasPrefix("[") {
                return "Private value"
            }
        }
        return value
    }

    private static func canonicalJSONString(_ value: Any?) -> String {
        guard let value else { return "<missing>" }
        if value is NSNull { return "null" }
        if JSONSerialization.isValidJSONObject(value),
           let data = try? JSONSerialization.data(withJSONObject: value, options: .sortedKeys) {
            return String(decoding: data, as: UTF8.self)
        }
        if let data = try? JSONSerialization.data(withJSONObject: [value], options: .sortedKeys) {
            return String(decoding: data, as: UTF8.self)
        }
        return String(describing: value)
    }

    private static func humanLabel(for key: String) -> String {
        switch key {
        case "pref_key": return "Setting"
        case "reps_in_reserve", "repsInReserve": return "RIR"
        case "is_warmup", "isWarmup": return "Warmup"
        case "updated_at": return "Updated"
        case "started_at": return "Started"
        case "finished_at": return "Finished"
        case "logged_at": return "Logged"
        case "completed_index": return "Set index"
        case "workout_id": return "Workout"
        case "gym_id": return "Gym"
        default:
            var spaced = ""
            for scalar in key {
                if scalar == "_" {
                    spaced.append(" ")
                } else if scalar.isUppercase, !spaced.isEmpty, spaced.last != " " {
                    spaced.append(" ")
                    spaced.append(scalar.lowercased())
                } else {
                    spaced.append(scalar)
                }
            }
            guard let first = spaced.first else { return key }
            return first.uppercased() + spaced.dropFirst()
        }
    }

    private static func formatValue(_ value: Any?) -> String {
        guard let value, !(value is NSNull) else { return "—" }
        if let text = value as? String {
            return text.isEmpty ? "(empty)" : text
        }
        if let number = value as? NSNumber {
            if CFGetTypeID(number) == CFBooleanGetTypeID() {
                return number.boolValue ? "Yes" : "No"
            }
            let doubleValue = number.doubleValue
            if doubleValue.rounded() == doubleValue, abs(doubleValue) < 1e15 {
                return String(Int64(doubleValue))
            }
            return number.stringValue
        }
        if let array = value as? [Any] {
            if array.isEmpty { return "None" }
            if isScalarArray(array) {
                return array.map(formatValue).joined(separator: ", ")
            }
            return formatStructuredArray(array)
        }
        if let object = value as? [String: Any] {
            return formatObject(object)
        }
        return String(describing: value)
    }

    private static func formatStructuredArray(_ array: [Any]) -> String {
        if array.isEmpty { return "None" }
        return array.enumerated().map { index, element in
            let prefix = "#\(index + 1)"
            if let object = element as? [String: Any] {
                return "\(prefix) \(formatElementObject(object))"
            }
            return "\(prefix) \(formatValue(element))"
        }.joined(separator: "; ")
    }

    private static func formatElementObject(_ object: [String: Any]) -> String {
        if object.isEmpty { return "None" }
        if let context = elementContextLabel(in: object) {
            let remaining = object.keys.sorted().filter { $0 != context.key }.map { key in
                "\(humanLabel(for: key)): \(formatValue(object[key]))"
            }
            if remaining.isEmpty {
                return context.value
            }
            return "\(context.value) (\(remaining.joined(separator: ", ")))"
        }
        return formatObject(object)
    }

    private static func formatObject(_ object: [String: Any]) -> String {
        if object.isEmpty { return "None" }
        return object.keys.sorted().map { key in
            "\(humanLabel(for: key)): \(formatValue(object[key]))"
        }.joined(separator: ", ")
    }

    private static func typeQualifiedValue(_ value: Any?) -> String {
        guard let value else { return "—" }
        if value is NSNull { return "Null" }
        if let text = value as? String {
            return text.isEmpty ? "(empty)" : "\"\(text)\""
        }
        if let number = value as? NSNumber {
            if CFGetTypeID(number) == CFBooleanGetTypeID() {
                return number.boolValue ? "Yes (bool)" : "No (bool)"
            }
            return formatValue(number)
        }
        if let array = value as? [Any] {
            return "List: \(formatValue(array))"
        }
        if let object = value as? [String: Any] {
            return "Details: \(formatObject(object))"
        }
        return String(describing: value)
    }

    private static func trainingFields(_ value: Any) -> Any {
        if let array = value as? [Any] { return array.map(trainingFields) }
        guard let object = value as? [String: Any] else { return value }
        return object.filter { field, _ in
            fields.contains(field) || Equipment(rawValue: field) != nil || Double(field) != nil
        }.mapValues(trainingFields)
    }
}

/// Captures a single same-revision mismatch or drifted stored row discovered during
/// replica synchronization or reconnect recheck, preserving concise local summaries of
/// both copies for user triage. Never log these summaries.
struct ReplicaMismatch: Equatable, Hashable, Sendable {
    let key: ReplicaSnapshot.Key
    let revision: Int64
    let iCloudCopy: String
    let macVaultCopy: String
}

enum ReplicaError: Error {
    case invalid, changed, unavailable
    case mismatch([ReplicaMismatch])
}

struct ReplicaVersion: Sendable {
    let snapshot: ReplicaSnapshot
    let tag: String
}

protocol ReplicaStore: Sendable {
    func read(vaultID: UUID) async throws -> ReplicaVersion?
    func save(_ snapshot: ReplicaSnapshot, matching tag: String?) async throws
}

/// No dependencies on workout logging. A failed pass leaves the last committed
/// cursor intact so the next refresh replays the same vault changes.
struct PrivateReplica: Sendable {
    enum Status: Equatable, Sendable {
        case disabled, current(Int64), deferred
        case needsTriage([ReplicaMismatch])
    }
    let vaultID: UUID
    let vault: any ReplicaVault
    let store: any ReplicaStore
    var enabled = false
    /// Starts `true` so the first refresh after launch always performs a full stored-row
    /// recheck (`since_revision = 0`) instead of an incremental pull from `cursor`.
    private let recheckPending = OSAllocatedUnfairLock(initialState: true)

    init(vaultID: UUID, vault: any ReplicaVault, store: any ReplicaStore, enabled: Bool = false) {
        self.vaultID = vaultID
        self.vault = vault
        self.store = store
        self.enabled = enabled
    }

    var needsReconnectRecheck: Bool {
        enabled && recheckPending.withLock { $0 }
    }

    /// Marks stored replica rows for authoritative re-verification on the next refresh
    /// (for example after an offline period or vault reconnect). No-op when disabled.
    func markReconnectPending() {
        guard enabled else { return }
        recheckPending.withLock { $0 = true }
    }

    /// Reconciles stored replica rows against an authoritative full vault pull (`since_revision = 0`).
    func reconnect() async -> Status {
        await refresh(recheckStoredRows: true)
    }

    func refresh(recheckStoredRows: Bool = false) async -> Status {
        guard enabled else { return .disabled }
        let shouldRecheck = recheckStoredRows || recheckPending.withLock { $0 }
        for _ in 0..<3 {
            do {
                try Task.checkCancellation()
                let version = try await store.read(vaultID: vaultID)
                let base = version?.snapshot ?? ReplicaSnapshot(vaultID: vaultID)
                guard base.vaultID == vaultID else {
                    recheckPending.withLock { $0 = true }
                    return .deferred
                }
                let next: ReplicaSnapshot
                if shouldRecheck && (base.revision > 0 || !base.rows.isEmpty) {
                    let data = try await vault.trainingPull(sinceRevision: 0)
                    next = try base.reconciling(with: data)
                } else {
                    let data = try await vault.trainingPull(sinceRevision: base.revision)
                    next = try base.advancing(with: data)
                }
                if next != base {
                    try Task.checkCancellation()
                    try await store.save(next, matching: version?.tag)
                }
                recheckPending.withLock { $0 = false }
                return .current(next.revision)
            } catch ReplicaError.mismatch(let mismatches) {
                recheckPending.withLock { $0 = true }
                return .needsTriage(mismatches)
            } catch ReplicaError.changed {
                continue // Another Apple device won the conditional write. Re-pull from its cursor.
            } catch {
                recheckPending.withLock { $0 = true }
                return .deferred
            }
        }
        recheckPending.withLock { $0 = true }
        return .deferred
    }

    /// Explicit user-confirmed reconciliation after `needsTriage`: replaces stored replica rows
    /// with the authoritative vault snapshot (`since_revision = 0`) without mutating the vault or LocalLog.
    func resolveTriageWithVault() async -> Status {
        guard enabled else { return .disabled }
        for _ in 0..<3 {
            do {
                try Task.checkCancellation()
                let version = try await store.read(vaultID: vaultID)
                let base = version?.snapshot ?? ReplicaSnapshot(vaultID: vaultID)
                guard base.vaultID == vaultID else {
                    recheckPending.withLock { $0 = true }
                    return .deferred
                }
                let data = try await vault.trainingPull(sinceRevision: 0)
                let next = try base.replacingWithAuthoritative(data)
                if next != base {
                    try Task.checkCancellation()
                    try await store.save(next, matching: version?.tag)
                }
                recheckPending.withLock { $0 = false }
                return .current(next.revision)
            } catch ReplicaError.mismatch(let mismatches) {
                recheckPending.withLock { $0 = true }
                return .needsTriage(mismatches)
            } catch ReplicaError.changed {
                continue
            } catch {
                recheckPending.withLock { $0 = true }
                return .deferred
            }
        }
        recheckPending.withLock { $0 = true }
        return .deferred
    }

    /// For read-only presentation only. Never import this into LocalLog or send it to the vault.
    func cached(atLeast revision: Int64) async -> ReplicaSnapshot? {
        guard enabled, let result = try? await store.read(vaultID: vaultID),
              result.snapshot.vaultID == vaultID, result.snapshot.revision >= revision else { return nil }
        return result.snapshot
    }
}
