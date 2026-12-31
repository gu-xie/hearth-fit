import Foundation
import PulseBridgeKit

/// Bidirectional authenticated Vault transport for Hearth Fit training sync
/// (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`).
protocol TrainingSyncVault: ReplicaVault, Sendable {
    func trainingPush(_ payload: Data) async throws -> Data
}

/// Wire contract matching Vault `TrainingMutationOp` (`upsert_day_plan_override` / `delete_day_plan_override`).
enum DayPlanOverrideMutationOp: Equatable, Sendable {
    case upsert(date: String, dayPlanKind: DayPlanKind)
    case delete(date: String)

    var date: String {
        switch self {
        case .upsert(let date, _), .delete(let date): date
        }
    }
}

extension DayPlanOverrideMutationOp: Codable {
    private enum CodingKeys: String, CodingKey {
        case kind
        case date
        case dayPlanKind = "day_plan_kind"
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let opKind = try container.decode(String.self, forKey: .kind)
        let date = try container.decode(String.self, forKey: .date)
        switch opKind {
        case "upsert_day_plan_override":
            let planKind = try container.decode(DayPlanKind.self, forKey: .dayPlanKind)
            self = .upsert(date: date, dayPlanKind: planKind)
        case "delete_day_plan_override":
            self = .delete(date: date)
        default:
            throw DecodingError.dataCorruptedError(
                forKey: .kind,
                in: container,
                debugDescription: "Unsupported day plan override mutation kind: \(opKind)"
            )
        }
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case .upsert(let date, let planKind):
            try container.encode("upsert_day_plan_override", forKey: .kind)
            try container.encode(date, forKey: .date)
            try container.encode(planKind, forKey: .dayPlanKind)
        case .delete(let date):
            try container.encode("delete_day_plan_override", forKey: .kind)
            try container.encode(date, forKey: .date)
        }
    }
}

struct TrainingSyncMutation: Codable, Equatable, Sendable {
    let mutationId: String
    let baseRevision: Int64
    let hasUserEdit: Bool
    let op: DayPlanOverrideMutationOp

    enum CodingKeys: String, CodingKey {
        case mutationId = "mutation_id"
        case baseRevision = "base_revision"
        case hasUserEdit = "has_user_edit"
        case op
    }
}

struct TrainingSyncPushRequest: Codable, Equatable, Sendable {
    let batchId: String
    let clientSentAt: String?
    let mutations: [TrainingSyncMutation]

    enum CodingKeys: String, CodingKey {
        case batchId = "batch_id"
        case clientSentAt = "client_sent_at"
        case mutations
    }
}

struct TrainingSyncMutationOutcome: Codable, Equatable, Sendable {
    let mutationId: String
    let entityType: String
    let entityId: String
    let status: String
    let entityRevision: Int64?

    enum CodingKeys: String, CodingKey {
        case mutationId = "mutation_id"
        case entityType = "entity_type"
        case entityId = "entity_id"
        case status
        case entityRevision = "entity_revision"
    }
}

struct TrainingSyncPushResponse: Codable, Equatable, Sendable {
    let batchId: String
    let vaultRevision: Int64
    let idempotentReplay: Bool
    let outcomes: [TrainingSyncMutationOutcome]

    enum CodingKeys: String, CodingKey {
        case batchId = "batch_id"
        case vaultRevision = "vault_revision"
        case idempotentReplay = "idempotent_replay"
        case outcomes
    }

    init(
        batchId: String,
        vaultRevision: Int64,
        idempotentReplay: Bool = false,
        outcomes: [TrainingSyncMutationOutcome] = []
    ) {
        self.batchId = batchId
        self.vaultRevision = vaultRevision
        self.idempotentReplay = idempotentReplay
        self.outcomes = outcomes
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        batchId = try container.decode(String.self, forKey: .batchId)
        vaultRevision = try container.decode(Int64.self, forKey: .vaultRevision)
        idempotentReplay = try container.decodeIfPresent(Bool.self, forKey: .idempotentReplay) ?? false
        outcomes = try container.decodeIfPresent([TrainingSyncMutationOutcome].self, forKey: .outcomes) ?? []
    }
}

struct SyncedDayPlanOverrideRecord: Codable, Equatable, Sendable {
    let date: String
    let kind: DayPlanKind
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case date
        case kind
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case revision
        case updatedAt = "updated_at"
    }
}

struct SyncedTombstoneRecord: Codable, Equatable, Sendable {
    let entityType: String
    let entityId: String
    let deletedRevision: Int64
    let deletedByDeviceId: String?
    let deletedAt: String?

    enum CodingKeys: String, CodingKey {
        case entityType = "entity_type"
        case entityId = "entity_id"
        case deletedRevision = "deleted_revision"
        case deletedByDeviceId = "deleted_by_device_id"
        case deletedAt = "deleted_at"
    }
}

struct TrainingSyncPullPayload: Codable, Equatable, Sendable {
    let currentRevision: Int64
    let sinceRevision: Int64
    let dayPlanOverrides: [SyncedDayPlanOverrideRecord]
    let tombstones: [SyncedTombstoneRecord]

    enum CodingKeys: String, CodingKey {
        case currentRevision = "current_revision"
        case sinceRevision = "since_revision"
        case dayPlanOverrides = "day_plan_overrides"
        case tombstones
    }

    init(
        currentRevision: Int64,
        sinceRevision: Int64,
        dayPlanOverrides: [SyncedDayPlanOverrideRecord] = [],
        tombstones: [SyncedTombstoneRecord] = []
    ) {
        self.currentRevision = currentRevision
        self.sinceRevision = sinceRevision
        self.dayPlanOverrides = dayPlanOverrides
        self.tombstones = tombstones
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        currentRevision = try container.decode(Int64.self, forKey: .currentRevision)
        sinceRevision = try container.decode(Int64.self, forKey: .sinceRevision)
        dayPlanOverrides = try container.decodeIfPresent([SyncedDayPlanOverrideRecord].self, forKey: .dayPlanOverrides) ?? []
        tombstones = try container.decodeIfPresent([SyncedTombstoneRecord].self, forKey: .tombstones) ?? []
    }
}

/// Reuse the bridge's authenticated envelope and pinned vault key. No plaintext fallback.
struct PairedReplicaVault: TrainingSyncVault {
    let credentials: SyncCredentials
    var send: @Sendable (URLRequest) async throws -> (Data, URLResponse) = {
        try await URLSession.shared.data(for: $0)
    }

    func trainingPull(sinceRevision: Int64) async throws -> Data {
        let path = "/api/v1/sync/training/pull"
        guard credentials.baseURL.scheme == "https", sinceRevision >= 0 else { throw ReplicaError.invalid }
        let url = credentials.baseURL.appending(path: path).appending(queryItems: [
            .init(name: "since_revision", value: String(sinceRevision))
        ])
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.setValue("Bearer " + credentials.deviceToken, forHTTPHeaderField: "Authorization")
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        let (data, response) = try await send(request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw ReplicaError.unavailable }
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "GET", path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: data)
        )
    }

    func trainingPush(_ payload: Data) async throws -> Data {
        let path = "/api/v1/sync/training/push"
        guard credentials.baseURL.scheme == "https" else { throw ReplicaError.invalid }
        let envelope = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: credentials.devicePrivateKey,
            recipientPubkeyHex: credentials.vaultPubkeyHex,
            deviceId: credentials.deviceId,
            method: "POST",
            path: path,
            plaintext: payload
        )
        let url = credentials.baseURL.appending(path: path)
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = "POST"
        request.setValue("Bearer " + credentials.deviceToken, forHTTPHeaderField: "Authorization")
        request.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Content-Type")
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        request.httpBody = try JSONEncoder().encode(envelope)
        let (data, response) = try await send(request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw ReplicaError.unavailable }
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "POST", path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: data)
        )
    }
}

/// Wires `WorkoutStore` day-plan overrides (`Cardio` / `Rest` / Clear) into Vault training sync
/// (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`).
@MainActor
final class DayPlanOverrideSyncCoordinator {
    private unowned let store: WorkoutStore
    private let vault: any TrainingSyncVault
    private let now: () -> Date
    private(set) var lastSyncedRevision: Int64 = 0
    private(set) var dateRevisions: [String: Int64] = [:]
    private(set) var pendingChanges: [DayPlanOverrideChange] = []

    init(
        store: WorkoutStore,
        vault: any TrainingSyncVault,
        now: @escaping () -> Date = { .now }
    ) {
        self.store = store
        self.vault = vault
        self.now = now
        store.onDayPlanOverrideChange = { [weak self] change in
            self?.enqueue(change)
        }
    }

    deinit {
        // Store holds a weak-capturing closure; no retain cycle.
    }

    func enqueue(_ change: DayPlanOverrideChange) {
        if let existingIndex = pendingChanges.firstIndex(where: { $0.date == change.date }) {
            pendingChanges[existingIndex] = change
        } else {
            pendingChanges.append(change)
        }
    }

    @discardableResult
    func pushPendingChanges() async throws -> TrainingSyncPushResponse? {
        guard !pendingChanges.isEmpty else { return nil }
        let snapshot = pendingChanges
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]

        let mutations = snapshot.map { change -> TrainingSyncMutation in
            let date = change.date
            let baseRev = dateRevisions[date] ?? lastSyncedRevision
            let op: DayPlanOverrideMutationOp = switch change {
            case .upsert(let override):
                .upsert(date: override.date, dayPlanKind: override.kind)
            case .clear(let clearDate):
                .delete(date: clearDate)
            }
            return TrainingSyncMutation(
                mutationId: UUID().uuidString.lowercased(),
                baseRevision: baseRev,
                hasUserEdit: true,
                op: op
            )
        }

        let request = TrainingSyncPushRequest(
            batchId: UUID().uuidString.lowercased(),
            clientSentAt: formatter.string(from: now()),
            mutations: mutations
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let payload = try encoder.encode(request)
        let responseData = try await vault.trainingPush(payload)
        let response = try JSONDecoder().decode(TrainingSyncPushResponse.self, from: responseData)

        // Remove only the exact changes we just sent (keep any newer edits queued while in flight).
        pendingChanges.removeAll { pending in
            snapshot.contains(pending)
        }

        for outcome in response.outcomes where outcome.entityType == "day_plan_override" {
            if let entityRev = outcome.entityRevision {
                dateRevisions[outcome.entityId] = max(dateRevisions[outcome.entityId] ?? 0, entityRev)
            }
        }
        for change in snapshot {
            if dateRevisions[change.date] == nil || (dateRevisions[change.date] ?? 0) < response.vaultRevision {
                // Only advance if no conflicting/rejected outcome contradicted it.
                let matchingOutcome = response.outcomes.first {
                    $0.entityType == "day_plan_override" && $0.entityId == change.date
                }
                if matchingOutcome == nil || matchingOutcome?.status == "applied" || matchingOutcome?.status == "deleted" {
                    dateRevisions[change.date] = max(dateRevisions[change.date] ?? 0, response.vaultRevision)
                }
            }
        }

        return response
    }

    @discardableResult
    func pullAndApply() async throws -> Int64 {
        let data = try await vault.trainingPull(sinceRevision: lastSyncedRevision)
        let payload = try JSONDecoder().decode(TrainingSyncPullPayload.self, from: data)
        guard payload.sinceRevision == lastSyncedRevision,
              payload.currentRevision >= lastSyncedRevision else {
            throw ReplicaError.invalid
        }
        let pendingDates = Set(pendingChanges.map(\.date))
        let updatedRevisions = try store.applySyncedDayPlanPull(
            payload,
            knownDateRevisions: dateRevisions,
            skipDates: pendingDates
        )
        for (date, rev) in updatedRevisions {
            dateRevisions[date] = max(dateRevisions[date] ?? 0, rev)
        }
        lastSyncedRevision = payload.currentRevision
        return lastSyncedRevision
    }

    @discardableResult
    func sync() async throws -> Int64 {
        _ = try await pushPendingChanges()
        return try await pullAndApply()
    }
}

extension PrivateReplica {
    /// Pairing owns the stable vault namespace and the account selected at opt-in.
    static func paired(vaultID: UUID, credentials: SyncCredentials, cloudUserRecordName: String,
                       enabled: Bool = false) -> Self {
        Self(vaultID: vaultID, vault: PairedReplicaVault(credentials: credentials),
             store: PrivateCloudKitStore(pairedUser: cloudUserRecordName), enabled: enabled)
    }
}
