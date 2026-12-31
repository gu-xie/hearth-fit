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

        var collection: String {
            switch self {
            case .preference: "preferences"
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
        func put(_ kind: Kind, _ id: String?, _ version: Any?, _ payload: Data?) throws {
            guard let id, !id.isEmpty, let version = version as? Int64,
                  version > 0, version <= current else { throw ReplicaError.invalid }
            let key = Key(kind: kind, id: id)
            let incoming = Row(revision: version, payload: payload)
            if version <= revision {
                guard let old = rows[key], old.revision == version else { throw ReplicaError.invalid }
                guard old == incoming else { throw ReplicaError.mismatch(key, version) }
                return
            }
            if let old = result.rows[key] {
                if old.revision > version || (old.revision == version && old.payload == nil) { return }
                if old.revision == version && payload != nil {
                    guard old == incoming else { throw ReplicaError.mismatch(key, version) }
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
            if old.revision == version { throw ReplicaError.mismatch(key, version) }
            if old.revision < version { result.rows.removeValue(forKey: key) }
        }

        for kind in Kind.allCases {
            guard let records = pull[kind.collection] as? [Object] else { throw ReplicaError.invalid }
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
            try put(kind, id, marker["deleted_revision"], nil)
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

        let sortedKeys = rows.keys.sorted { ($0.kind.rawValue, $0.id) < ($1.kind.rawValue, $1.id) }
        for key in sortedKeys {
            guard let old = rows[key] else { continue }
            if let incoming = authoritative.rows[key] {
                if incoming.revision > old.revision { continue }
                if incoming.revision == old.revision {
                    if old == incoming { continue }
                    // A vault tombstone wins same-revision ties without retaining deleted payloads.
                    if old.payload != nil && incoming.payload == nil { continue }
                    throw ReplicaError.mismatch(key, old.revision)
                }
                throw ReplicaError.mismatch(key, old.revision)
            }
            if key.kind == .review, let excludedRev = excludedReviewRevisions[key.id] {
                if excludedRev > old.revision { continue }
                throw ReplicaError.mismatch(key, old.revision)
            }
            throw ReplicaError.mismatch(key, old.revision)
        }
        return authoritative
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
        scope == "setting" && ["default_split", "unit", "sleep_goal_minutes", "rest_seconds", "default_gym_id"].contains(key)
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
        "gym", "sets", "isReplay", "isCustom", "pinned", "supersetID", "weightUnconfirmed", "isWarmup",
        "bar", "dumbbell", "singleDumbbell", "barPlates", "barPlatePairs", "usePlateIncrements",
        "customRanges", "minimum", "maximum", "increment", "available", "repsInReserve"
    ]

    private static func trainingFields(_ value: Any) -> Any {
        if let array = value as? [Any] { return array.map(trainingFields) }
        guard let object = value as? [String: Any] else { return value }
        return object.filter { field, _ in
            fields.contains(field) || Equipment(rawValue: field) != nil || Double(field) != nil
        }.mapValues(trainingFields)
    }
}

enum ReplicaError: Error {
    case invalid, changed, unavailable
    case mismatch(ReplicaSnapshot.Key, Int64)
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
        case needsTriage(key: ReplicaSnapshot.Key, revision: Int64)
    }
    let vaultID: UUID
    let vault: any ReplicaVault
    let store: any ReplicaStore
    var enabled = false
    private let recheckPending = OSAllocatedUnfairLock(initialState: false)

    init(vaultID: UUID, vault: any ReplicaVault, store: any ReplicaStore, enabled: Bool = false) {
        self.vaultID = vaultID
        self.vault = vault
        self.store = store
        self.enabled = enabled
    }

    var needsReconnectRecheck: Bool {
        recheckPending.withLock { $0 }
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
            } catch ReplicaError.mismatch(let key, let revision) {
                recheckPending.withLock { $0 = true }
                return .needsTriage(key: key, revision: revision)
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
            } catch ReplicaError.mismatch(let key, let revision) {
                recheckPending.withLock { $0 = true }
                return .needsTriage(key: key, revision: revision)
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
