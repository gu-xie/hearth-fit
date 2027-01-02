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

struct TrainingSyncPushResponse: Decodable, Equatable, Sendable {
    let batchId: String
    let vaultRevision: Int64
    let idempotentReplay: Bool
    let outcomes: [TrainingSyncMutationOutcome]
    let conflicts: [VaultConflict]

    enum CodingKeys: String, CodingKey {
        case batchId = "batch_id"
        case vaultRevision = "vault_revision"
        case idempotentReplay = "idempotent_replay"
        case outcomes
        case conflicts
    }

    init(
        batchId: String,
        vaultRevision: Int64,
        idempotentReplay: Bool = false,
        outcomes: [TrainingSyncMutationOutcome] = [],
        conflicts: [VaultConflict] = []
    ) {
        self.batchId = batchId
        self.vaultRevision = vaultRevision
        self.idempotentReplay = idempotentReplay
        self.outcomes = outcomes
        self.conflicts = conflicts
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        batchId = try container.decode(String.self, forKey: .batchId)
        vaultRevision = try container.decode(Int64.self, forKey: .vaultRevision)
        idempotentReplay = try container.decodeIfPresent(Bool.self, forKey: .idempotentReplay) ?? false
        outcomes = try container.decodeIfPresent([TrainingSyncMutationOutcome].self, forKey: .outcomes) ?? []
        conflicts = try container.decodeIfPresent([VaultConflict].self, forKey: .conflicts) ?? []
    }
}

extension TrainingSyncPushResponse: Encodable {
    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(batchId, forKey: .batchId)
        try container.encode(vaultRevision, forKey: .vaultRevision)
        try container.encode(idempotentReplay, forKey: .idempotentReplay)
        try container.encode(outcomes, forKey: .outcomes)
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
    let preDeleteSnapshot: TrainingJSONValue?
    let deletedAt: String?

    enum CodingKeys: String, CodingKey {
        case entityType = "entity_type"
        case entityId = "entity_id"
        case deletedRevision = "deleted_revision"
        case deletedByDeviceId = "deleted_by_device_id"
        case preDeleteSnapshot = "pre_delete_snapshot"
        case deletedAt = "deleted_at"
    }

    init(
        entityType: String,
        entityId: String,
        deletedRevision: Int64,
        deletedByDeviceId: String? = nil,
        preDeleteSnapshot: TrainingJSONValue? = nil,
        deletedAt: String? = nil
    ) {
        self.entityType = entityType
        self.entityId = entityId
        self.deletedRevision = deletedRevision
        self.deletedByDeviceId = deletedByDeviceId
        self.preDeleteSnapshot = preDeleteSnapshot
        self.deletedAt = deletedAt
    }
}

struct TrainingSyncPullPayload: Decodable, Equatable, Sendable {
    let currentRevision: Int64
    let sinceRevision: Int64
    let workouts: [SyncedWorkoutRecord]
    let sets: [SyncedSetRecord]
    let routines: [SyncedRoutineRecord]
    let gyms: [SyncedGymRecord]
    let preferences: [SyncedPreferenceRecord]
    let reviews: [SyncedReviewRecord]
    let triageDecisions: [SyncedTriageDecisionRecord]
    let dayPlanOverrides: [SyncedDayPlanOverrideRecord]
    let tombstones: [SyncedTombstoneRecord]
    let openConflicts: [VaultConflict]
    let resolvedConflicts: [VaultConflict]

    enum CodingKeys: String, CodingKey {
        case currentRevision = "current_revision"
        case sinceRevision = "since_revision"
        case workouts
        case sets
        case routines
        case gyms
        case preferences
        case reviews
        case triageDecisions = "triage_decisions"
        case dayPlanOverrides = "day_plan_overrides"
        case tombstones
        case openConflicts = "open_conflicts"
        case resolvedConflicts = "resolved_conflicts"
    }

    init(
        currentRevision: Int64,
        sinceRevision: Int64,
        workouts: [SyncedWorkoutRecord] = [],
        sets: [SyncedSetRecord] = [],
        routines: [SyncedRoutineRecord] = [],
        gyms: [SyncedGymRecord] = [],
        preferences: [SyncedPreferenceRecord] = [],
        reviews: [SyncedReviewRecord] = [],
        triageDecisions: [SyncedTriageDecisionRecord] = [],
        dayPlanOverrides: [SyncedDayPlanOverrideRecord] = [],
        tombstones: [SyncedTombstoneRecord] = [],
        openConflicts: [VaultConflict] = [],
        resolvedConflicts: [VaultConflict] = []
    ) {
        self.currentRevision = currentRevision
        self.sinceRevision = sinceRevision
        self.workouts = workouts
        self.sets = sets
        self.routines = routines
        self.gyms = gyms
        self.preferences = preferences
        self.reviews = reviews
        self.triageDecisions = triageDecisions
        self.dayPlanOverrides = dayPlanOverrides
        self.tombstones = tombstones
        self.openConflicts = openConflicts
        self.resolvedConflicts = resolvedConflicts
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        currentRevision = try container.decode(Int64.self, forKey: .currentRevision)
        sinceRevision = try container.decode(Int64.self, forKey: .sinceRevision)
        workouts = try container.decodeIfPresent([SyncedWorkoutRecord].self, forKey: .workouts) ?? []
        sets = try container.decodeIfPresent([SyncedSetRecord].self, forKey: .sets) ?? []
        routines = try container.decodeIfPresent([SyncedRoutineRecord].self, forKey: .routines) ?? []
        gyms = try container.decodeIfPresent([SyncedGymRecord].self, forKey: .gyms) ?? []
        preferences = try container.decodeIfPresent([SyncedPreferenceRecord].self, forKey: .preferences) ?? []
        reviews = try container.decodeIfPresent([SyncedReviewRecord].self, forKey: .reviews) ?? []
        triageDecisions = try container.decodeIfPresent([SyncedTriageDecisionRecord].self, forKey: .triageDecisions) ?? []
        dayPlanOverrides = try container.decodeIfPresent([SyncedDayPlanOverrideRecord].self, forKey: .dayPlanOverrides) ?? []
        tombstones = try container.decodeIfPresent([SyncedTombstoneRecord].self, forKey: .tombstones) ?? []
        openConflicts = try container.decodeIfPresent([VaultConflict].self, forKey: .openConflicts) ?? []
        resolvedConflicts = try container.decodeIfPresent([VaultConflict].self, forKey: .resolvedConflicts) ?? []
    }
}

enum AccountRouteError: Error {
    case replaced, unlinked
}

/// Reuse the bridge's authenticated envelope and pinned vault key. No plaintext fallback.
struct PairedReplicaVault: TrainingSyncVault {
    let credentials: SyncCredentials
    var send: @Sendable (URLRequest) async throws -> (Data, URLResponse) = {
        try await URLSession.shared.data(for: $0)
    }

    private func validateStatus(_ status: Int) throws {
        if credentials.baseURL.path == "/phone" {
            if status == 409 { throw AccountRouteError.replaced }
            if status == 410 { throw AccountRouteError.unlinked }
        }
        if status == 401 || status == 403 { throw SyncClientError.deviceRevoked }
        if status == 503 && credentials.baseURL.path == "/phone" { throw SyncClientError.vaultOffline }
        if status == 0 || status >= 500 { throw ReplicaError.unavailable }
        guard status == 200 else { throw SyncClientError.httpError(status) }
    }

    func trainingPull(sinceRevision: Int64) async throws -> Data {
        let path = "/api/v1/sync/training/pull"
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL), sinceRevision >= 0 else {
            throw ReplicaError.invalid
        }
        let url = credentials.baseURL.appending(path: path).appending(queryItems: [
            .init(name: "since_revision", value: String(sinceRevision))
        ])
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.setValue("Bearer " + credentials.transportBearer, forHTTPHeaderField: "Authorization")
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        request.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Accept")
        let (data, response) = try await send(request)
        let statusCode = (response as? HTTPURLResponse)?.statusCode ?? 0
        try validateStatus(statusCode)
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "GET", path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: data)
        )
    }

    func trainingPush(_ payload: Data) async throws -> Data {
        let path = "/api/v1/sync/training/push"
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL) else { throw ReplicaError.invalid }
        guard var batch = try JSONSerialization.jsonObject(with: payload) as? [String: Any] else {
            throw ReplicaError.invalid
        }
        batch["client_clock"] = TrainingSyncTimestamp.format(.now)
        let envelope = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: credentials.devicePrivateKey,
            recipientPubkeyHex: credentials.vaultPubkeyHex,
            deviceId: credentials.deviceId,
            method: "POST",
            path: path,
            plaintext: JSONSerialization.data(withJSONObject: batch)
        )
        let url = credentials.baseURL.appending(path: path)
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = "POST"
        request.setValue("Bearer " + credentials.transportBearer, forHTTPHeaderField: "Authorization")
        request.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Accept")
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        request.httpBody = try JSONEncoder().encode(envelope)
        let (data, response) = try await send(request)
        let statusCode = (response as? HTTPURLResponse)?.statusCode ?? 0
        try validateStatus(statusCode)
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "POST", path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: data)
        )
    }
}

/// Wires `WorkoutStore` day-plan overrides (`Cardio` / `Rest` / Clear) into Vault training sync
/// (`POST /api/v1/sync/training/push` and `GET /api/v1/sync/training/pull`), backed by an
/// atomic on-disk pending queue (`TrainingSyncQueueStore`) with idempotent `batch_id`/`mutation_id`
/// retry and first-start local-before-pull ordering.
@MainActor
final class DayPlanOverrideSyncCoordinator {
    private unowned let store: WorkoutStore
    private let vault: any TrainingSyncVault
    private let queueStore: TrainingSyncQueueStore
    private let now: () -> Date
    private var state: TrainingSyncQueueState
    private(set) var queueFailure: TrainingSyncQueueError?
    var isFailedClosed: Bool { queueFailure != nil }

    var lastSyncedRevision: Int64 { state.lastPulledRevision }
    var hasCompletedInitialSync: Bool { state.hasCompletedInitialSync }

    var dateRevisions: [String: Int64] {
        var result: [String: Int64] = [:]
        for (key, rev) in state.entityRevisions where key.hasPrefix("day_plan_override:") {
            let date = String(key.dropFirst("day_plan_override:".count))
            result[date] = rev
        }
        return result
    }

    var pendingChanges: [DayPlanOverrideChange] {
        let inFlight = state.inFlightBatch?.mutations.compactMap(\.op.dayPlanOverrideChange) ?? []
        let pending = state.pendingMutations.compactMap(\.op.dayPlanOverrideChange)
        return inFlight + pending
    }

    var pendingMutationIDs: [String] {
        let inFlight = state.inFlightBatch?.mutations.map(\.mutationId) ?? []
        return inFlight + state.pendingMutations.map(\.mutationId)
    }

    init(
        store: WorkoutStore,
        vault: any TrainingSyncVault,
        queueStore: TrainingSyncQueueStore? = nil,
        now: @escaping () -> Date = { .now }
    ) {
        self.store = store
        self.vault = vault
        self.queueStore = queueStore ?? TrainingSyncQueueStore.forLogURL(store.logURL)
        self.now = now
        switch self.queueStore.loadChecked() {
        case .empty:
            self.state = TrainingSyncQueueState()
            self.queueFailure = nil
        case .loaded(let loaded):
            self.state = loaded
            self.queueFailure = nil
        case .failedClosed(let error):
            self.state = TrainingSyncQueueState()
            self.queueFailure = error
        }
        store.onDayPlanOverrideChange = { [weak self] change in
            self?.enqueue(change)
        }
    }

    deinit {
        // Store holds a weak-capturing closure; no retain cycle.
    }

    @discardableResult
    private func persistState() -> Bool {
        guard queueFailure == nil else { return false }
        do {
            try queueStore.save(state)
            return true
        } catch {
            queueFailure = .writeFailed(reason: error.localizedDescription)
            return false
        }
    }

    private func saveStateOrFailClosed() throws {
        if let failure = queueFailure {
            throw failure
        }
        do {
            try queueStore.save(state)
        } catch {
            let failure = TrainingSyncQueueError.writeFailed(reason: error.localizedDescription)
            queueFailure = failure
            throw failure
        }
    }

    func enqueue(_ change: DayPlanOverrideChange) {
        guard queueFailure == nil else { return }
        let op: TrainingMutationOp = switch change {
        case .upsert(let override):
            .upsertDayPlanOverride(date: override.date, dayPlanKind: override.kind)
        case .clear(let date):
            .deleteDayPlanOverride(date: date)
        }
        state.enqueue(op, editedAt: now())
        persistState()
    }

    /// Seeds any pre-existing local `TrainingLog.dayPlanOverride` into the durable queue BEFORE
    /// the first full pull so Vault cannot overwrite a newer local value on first connect.
    private func seedInitialLocalStateIfNeeded() {
        guard queueFailure == nil, !state.hasCompletedInitialSync else { return }
        guard let localOverride = store.log.dayPlanOverride, localOverride.isValid else { return }
        let key = "day_plan_override:\(localOverride.date)"
        guard !state.protectedEntityKeys.contains(key),
              state.entityRevisions[key] == nil else {
            return
        }
        state.enqueue(
            .upsertDayPlanOverride(date: localOverride.date, dayPlanKind: localOverride.kind),
            baseRevision: 0,
            hasUserEdit: true
        )
        persistState()
    }

    @discardableResult
    func pushPendingChanges() async throws -> TrainingSyncPushResponse? {
        if let failure = queueFailure {
            throw failure
        }
        var lastResponse: TrainingSyncPushResponse?
        while state.inFlightBatch != nil || !state.pendingMutations.isEmpty {
            let batch: InFlightTrainingBatch
            if let existing = state.inFlightBatch {
                // Re-send exact in-flight batch with identical batch_id & mutation_ids -> idempotent replay.
                batch = existing
            } else {
                let formatter = ISO8601DateFormatter()
                formatter.formatOptions = [.withInternetDateTime]
                batch = InFlightTrainingBatch(
                    batchId: UUID().uuidString.lowercased(),
                    clientSentAt: formatter.string(from: now()),
                    mutations: state.pendingMutations
                )
                state.inFlightBatch = batch
                state.pendingMutations = []
                try saveStateOrFailClosed()
            }

            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            let payload = try encoder.encode(batch.pushRequest)
            let responseData = try await vault.trainingPush(payload)
            let response = try JSONDecoder().decode(TrainingSyncPushResponse.self, from: responseData)

            for outcome in response.outcomes where outcome.entityType == "day_plan_override" {
                if let entityRev = outcome.entityRevision {
                    let key = "day_plan_override:\(outcome.entityId)"
                    state.entityRevisions[key] = max(state.entityRevisions[key] ?? 0, entityRev)
                }
            }
            var cleanlyAcceptedRevisions: [String: Int64] = [:]
            for mutation in batch.mutations where mutation.op.entityType == "day_plan_override" {
                let date = mutation.op.entityId
                let key = "day_plan_override:\(date)"
                let matchingOutcome = response.outcomes.first { $0.mutationId == mutation.mutationId }
                    ?? response.outcomes.first {
                        $0.entityType == "day_plan_override" && $0.entityId == date
                    }
                let isCleanlyAccepted = matchingOutcome == nil
                    || matchingOutcome?.status == "applied"
                    || matchingOutcome?.status == "deleted"
                    || matchingOutcome?.status == "no_op"
                if isCleanlyAccepted {
                    let acceptedRev = matchingOutcome?.entityRevision ?? response.vaultRevision
                    state.entityRevisions[key] = max(state.entityRevisions[key] ?? 0, acceptedRev)
                    cleanlyAcceptedRevisions[key] = max(cleanlyAcceptedRevisions[key] ?? 0, acceptedRev)
                }
            }

            state.advancePendingBaseRevisions(cleanlyAcceptedRevisions)
            state.inFlightBatch = nil
            try saveStateOrFailClosed()
            lastResponse = response
        }
        return lastResponse
    }

    @discardableResult
    func pullAndApply() async throws -> Int64 {
        if let failure = queueFailure {
            throw failure
        }
        let data = try await vault.trainingPull(sinceRevision: state.lastPulledRevision)
        let payload = try JSONDecoder().decode(TrainingSyncPullPayload.self, from: data)
        guard payload.sinceRevision == state.lastPulledRevision,
              payload.currentRevision >= state.lastPulledRevision else {
            throw ReplicaError.invalid
        }
        let pendingDates = Set(pendingChanges.map(\.date))
        let updatedRevisions = try store.applySyncedDayPlanPull(
            payload,
            knownDateRevisions: dateRevisions,
            skipDates: pendingDates
        )
        for (date, rev) in updatedRevisions {
            let key = "day_plan_override:\(date)"
            state.entityRevisions[key] = max(state.entityRevisions[key] ?? 0, rev)
        }
        state.lastPulledRevision = payload.currentRevision
        state.hasCompletedInitialSync = true
        try saveStateOrFailClosed()
        return state.lastPulledRevision
    }

    @discardableResult
    func sync() async throws -> Int64 {
        if let failure = queueFailure {
            throw failure
        }
        seedInitialLocalStateIfNeeded()
        if let failure = queueFailure {
            throw failure
        }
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
