import Foundation
import Observation
import PulseBridgeKit

/// Trigger reason for coalesced training sync passes.
enum TrainingSyncTrigger: String, Equatable, Sendable {
    case launch
    case foreground
    case localChange
    case reconnect
    case conflictResolved
    case paired
    case manual
}

/// Full bidirectional Hearth Fit training sync coordinator covering day-plan overrides,
/// workouts, logged sets, gyms, routines, reviews, preferences, triage decisions, tombstones,
/// and conflicts.
///
/// Guarantees:
/// - Durable atomic on-disk pending queue (`TrainingSyncQueueStore`): force-killing mid-change loses zero mutations.
/// - Fail-closed queue integrity: corrupt JSON, wrong schema versions, or failed queue writes quarantine bad files
///   aside and halt sync instead of silently resetting to empty or dropping pending uploads.
/// - Stable `mutation_id` + `in_flight_batch.batch_id` retry: re-sending after crash/timeout produces zero duplicates.
/// - First-start & post-pairing local-before-pull ordering: unsynced local state is enqueued and pushed BEFORE pulling.
@MainActor
final class TrainingSyncCoordinator {
    private unowned let store: WorkoutStore
    private let vault: any TrainingSyncVault
    private let queueStore: TrainingSyncQueueStore
    private let vaultFingerprint: String?
    private let now: () -> Date
    private var state: TrainingSyncQueueState

    /// Non-nil when the on-disk queue failed to load (corrupt/wrong-schema) or failed to save.
    /// While failed-closed, destructive overwrites and sync passes are halted so no edits are lost.
    private(set) var queueFailure: TrainingSyncQueueError?
    var isFailedClosed: Bool { queueFailure != nil }

    /// Invoked whenever open conflicts are observed from push/pull payloads.
    var onOpenConflictsUpdated: (([VaultConflict]) -> Void)?
    /// Invoked whenever pulled triage decisions are applied to `WorkoutStore`.
    var onTriageDecisionsUpdated: (([String: TriageDecisionEntry]) -> Void)?
    /// Invoked immediately whenever a queue persistence failure puts the coordinator into failed-closed state.
    var onQueueFailure: ((TrainingSyncQueueError) -> Void)?

    var lastSyncedAt: Date? { state.lastSyncedAt }
    var pendingChoices: [String: VaultChoice] { state.pendingChoices }

    @discardableResult
    func saveChoices(_ choices: [String: VaultChoice]) -> Bool {
        guard choices != state.pendingChoices else { return queueFailure == nil }
        let prior = state.pendingChoices
        state.pendingChoices = choices
        guard persistState() else {
            state.pendingChoices = prior
            return false
        }
        return true
    }
    var lastPulledRevision: Int64 { state.lastPulledRevision }
    var hasCompletedInitialSync: Bool { state.hasCompletedInitialSync }
    var entityRevisions: [String: Int64] { state.entityRevisions }
    var pendingMutations: [QueuedTrainingMutation] { state.pendingMutations }
    var inFlightBatch: InFlightTrainingBatch? { state.inFlightBatch }
    var hasQueuedWork: Bool { state.hasQueuedWork }
    var hasUnpairedLocalEdits: Bool { state.hasUnpairedLocalEdits }

    init(
        store: WorkoutStore,
        vault: any TrainingSyncVault,
        queueStore: TrainingSyncQueueStore? = nil,
        vaultFingerprint: String? = nil,
        now: @escaping () -> Date = { .now },
        attachToStore: Bool = true
    ) {
        self.store = store
        self.vault = vault
        self.queueStore = queueStore ?? TrainingSyncQueueStore.forLogURL(store.logURL)
        self.vaultFingerprint = vaultFingerprint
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

        if queueFailure == nil, let vaultFingerprint {
            if let prior = state.pairedVaultFingerprint, prior.hasSuffix("|" + vaultFingerprint) {
                // Older releases included the endpoint in the fingerprint. A route change
                // for the same device and pinned key must preserve cursors and in-flight edits.
                state.pairedVaultFingerprint = vaultFingerprint
                _ = persistState()
            } else if let priorFingerprint = state.pairedVaultFingerprint, priorFingerprint != vaultFingerprint {
                // Re-paired to a different vault or device identity: reset cursor and reseed all local data.
                state.lastPulledRevision = 0
                state.lastSyncedAt = nil
                state.pendingChoices = [:]
                state.entityRevisions = [:]
                state.inFlightBatch = nil
                state.hasCompletedInitialSync = false
                state.hasUnpairedLocalEdits = true
                state.pairedVaultFingerprint = vaultFingerprint
                _ = persistState()
            } else if state.pairedVaultFingerprint == nil {
                state.pairedVaultFingerprint = vaultFingerprint
            }
        }

        if attachToStore {
            store.onTrainingLogCommitted = { [weak self] before, after in
                self?.recordLocalCommit(before: before, after: after)
            }
        }
    }

    @discardableResult
    private func persistState() -> Bool {
        guard queueFailure == nil else {
            return false
        }
        do {
            try queueStore.save(state)
            return true
        } catch {
            let failure = TrainingSyncQueueError.writeFailed(reason: error.localizedDescription)
            queueFailure = failure
            onQueueFailure?(failure)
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
            onQueueFailure?(failure)
            throw failure
        }
    }

    /// Synchronously diffs a local `WorkoutStore.save(...)` commit and atomically persists
    /// every resulting mutation to disk with stable `mutation_id`s.
    func recordLocalCommit(before: TrainingLog, after: TrainingLog) {
        guard queueFailure == nil else { return }
        let ops = TrainingLogSyncMapper.diff(before: before, after: after)
        guard !ops.isEmpty else { return }
        state.enqueueChanges(ops, previous: TrainingLogSyncMapper.diff(before: after, after: before), at: now())
        persistState()
    }

    func enqueue(_ op: TrainingMutationOp, baseRevision: Int64? = nil, hasUserEdit: Bool = true) {
        guard queueFailure == nil else { return }
        state.enqueue(op, baseRevision: baseRevision, hasUserEdit: hasUserEdit, editedAt: now())
        persistState()
    }

    func enqueueTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: TriageDecisionKind
    ) {
        let entry = TriageDecisionEntry(
            iosWorkoutId: iosWorkoutId,
            androidWorkoutId: androidWorkoutId,
            decision: decision
        )
        guard entry.isValid else { return }
        enqueue(.triageDecision(TriageDecisionSyncPayload(
            iosWorkoutId: entry.iosWorkoutId,
            androidWorkoutId: entry.androidWorkoutId,
            decision: entry.decision.rawValue
        )))
    }

    /// First-Start & Post-Pairing Local-Before-Pull:
    /// Before initial sync completes (`!hasCompletedInitialSync`) or whenever local edits were made
    /// while unpaired (`hasUnpairedLocalEdits` / `forceReseed`), scan local `TrainingLog` and enqueue
    /// unsynced local state (`dayPlanOverride`, gyms, routines, workouts, sets, reviews, preferences,
    /// and triage decisions) and persist atomically to disk BEFORE pushing.
    func seedInitialLocalStateIfNeeded(forceReseed: Bool = false) {
        guard queueFailure == nil else { return }
        let shouldSeed = forceReseed || !state.hasCompletedInitialSync || state.hasUnpairedLocalEdits
        guard shouldSeed else { return }
        let ops = TrainingLogSyncMapper.initialSeedMutations(from: store.log)
        guard !ops.isEmpty else { return }
        let protected = state.protectedEntityKeys
        var didEnqueue = false
        for op in ops {
            if protected.contains(op.entityKey) {
                continue
            }
            if !forceReseed && !state.hasUnpairedLocalEdits && state.entityRevisions[op.entityKey] != nil {
                continue
            }
            let baseRev = state.entityRevisions[op.entityKey] ?? 0
            state.enqueue(op, baseRevision: baseRev, hasUserEdit: true)
            didEnqueue = true
        }
        if didEnqueue {
            persistState()
        }
    }

    /// Forces a local reseed after pairing or re-pairing so edits made while unpaired are always
    /// uploaded strictly before pulling from the Vault.
    func reseedLocalStateForPairing() {
        guard queueFailure == nil else { return }
        state.hasUnpairedLocalEdits = true
        seedInitialLocalStateIfNeeded(forceReseed: true)
        if state.hasQueuedWork {
            state.hasCompletedInitialSync = false
        }
        if let vaultFingerprint {
            state.pairedVaultFingerprint = vaultFingerprint
        }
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
                // Prior attempt crashed/timed out after persisting in_flight_batch.
                // Re-send exact batch_id + mutation_ids for Vault idempotent replay.
                batch = existing
            } else {
                state.sortPendingMutations()
                batch = InFlightTrainingBatch(
                    batchId: UUID().uuidString.lowercased(),
                    clientSentAt: TrainingSyncTimestamp.format(now()),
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

            for outcome in response.outcomes {
                let key = "\(outcome.entityType):\(outcome.entityId)"
                if let entityRev = outcome.entityRevision {
                    state.entityRevisions[key] = max(state.entityRevisions[key] ?? 0, entityRev)
                }
            }
            var cleanlyAcceptedRevisions: [String: Int64] = [:]
            for mutation in batch.mutations {
                let key = mutation.entityKey
                let matchingOutcome = response.outcomes.first { $0.mutationId == mutation.mutationId }
                    ?? response.outcomes.first { "\($0.entityType):\($0.entityId)" == key }
                let isCleanlyAccepted = matchingOutcome == nil
                    || matchingOutcome?.status == "applied"
                    || matchingOutcome?.status == "deleted"
                    || matchingOutcome?.status == "already_deleted"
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
            if !response.conflicts.isEmpty {
                onOpenConflictsUpdated?(response.conflicts.filter { $0.status == "open" })
            }
            lastResponse = response
        }
        return lastResponse
    }

    @discardableResult
    func pullAndApply() async throws -> TrainingSyncPullPayload {
        if let failure = queueFailure {
            throw failure
        }
        let data = try await vault.trainingPull(sinceRevision: state.lastPulledRevision)
        let payload = try JSONDecoder().decode(TrainingSyncPullPayload.self, from: data)
        guard payload.sinceRevision == state.lastPulledRevision,
              payload.currentRevision >= state.lastPulledRevision else {
            throw ReplicaError.invalid
        }
        let updatedRevisions = try store.applySyncedTrainingPull(
            payload,
            knownEntityRevisions: state.entityRevisions,
            skipEntityKeys: state.protectedEntityKeys
        )
        for (key, rev) in updatedRevisions {
            state.entityRevisions[key] = max(state.entityRevisions[key] ?? 0, rev)
        }
        state.lastSyncedAt = now()
        state.lastPulledRevision = payload.currentRevision
        state.hasCompletedInitialSync = true
        state.hasUnpairedLocalEdits = false
        if let vaultFingerprint {
            state.pairedVaultFingerprint = vaultFingerprint
        }
        try saveStateOrFailClosed()
        onOpenConflictsUpdated?(payload.openConflicts.filter { $0.status == "open" })
        if !payload.triageDecisions.isEmpty || payload.tombstones.contains(where: { $0.entityType == "triage_decision" }) {
            onTriageDecisionsUpdated?(store.log.triageDecisions ?? [:])
        }
        return payload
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
        // If push fails (offline / server down), abort BEFORE pulling so first-start/unpaired
        // local state is never overwritten and `hasCompletedInitialSync` stays false.
        _ = try await pushPendingChanges()
        let pull = try await pullAndApply()
        return pull.currentRevision
    }
}

/// App-level lifecycle controller that owns the real training sync coordinator, conflict inbox,
/// single-flight sync coalescing, local-change debounced push, offline->online reconnect flush,
/// fail-closed queue error reporting, and unpaired->paired reseed handoff.
///
/// Shared by both compact iPhone and wide iPhone Duo layouts via `HearthFitApp` -> `RootView`.
/// When unpaired (`credentials == nil`), performs zero network calls while recording local edits
/// into the durable queue so pairing/re-pairing uploads everything without loss.
@MainActor @Observable
final class TrainingSyncController {
    private weak var store: WorkoutStore?
    private weak var healthV5: HealthV5Store?
    private var coordinator: TrainingSyncCoordinator?
    private var conflictInbox: VaultConflictInbox?
    private var activeTrendsClient: (any VaultTrendsFetching)?
    private let trendsClientFactory: ((SyncCredentials) -> any VaultTrendsFetching)?
    private let queueStore: TrainingSyncQueueStore
    private let pathMonitor: any ReplicaPathMonitoring
    private let credentialsProvider: (() -> SyncCredentials?)?
    private let now: () -> Date
    private let localChangeDebounceNanoseconds: UInt64
    private var activeFingerprint: String?

    private(set) var isConfigured: Bool = false
    private(set) var isSyncing: Bool = false
    private(set) var lastSyncedRevision: Int64 = 0
    private(set) var lastSyncError: String?
    private(set) var queueFailure: TrainingSyncQueueError?
    private(set) var syncPassCount: Int = 0
    private(set) var trendsRefreshCount: Int = 0
    private(set) var lastTrigger: TrainingSyncTrigger?
    var onDeviceRevoked: (@MainActor () -> Void)?
    var onAccountRouteChanged: (@MainActor (AccountRouteError) -> Void)?
    var onSyncSucceeded: (@MainActor (SyncCredentials) async -> Void)?

    var isFailedClosed: Bool {
        queueFailure != nil || (coordinator?.isFailedClosed ?? false)
    }

    var hasTrendsClient: Bool {
        activeTrendsClient != nil
    }

    private var isAppActive = false
    private var isMonitorStarted = false
    private var lastReachability: ReplicaNetworkReachability?
    private var needsReconnectSync = false
    private var inFlightTask: Task<Void, Never>?
    private var pendingFollowUpTrigger: TrainingSyncTrigger?
    private var retryTask: Task<Void, Never>?
    private var retryAttempt = 0
    private(set) var outage: SyncOutage?
    private(set) var syncStarted: Date?
    private(set) var keptLatestEdit = false
    var pendingSessionIDs: Set<UUID> {
        guard let coordinator else { return [] }
        let mutations = coordinator.pendingMutations + (coordinator.inFlightBatch?.mutations ?? [])
        return Set(mutations.compactMap {
            if case .upsertWorkout(let payload) = $0.op { return UUID(uuidString: payload.id) }
            return nil
        })
    }
    var queuedReview: Bool {
        guard outage != nil, let coordinator else { return false }
        let edits = coordinator.pendingMutations + (coordinator.inFlightBatch?.mutations ?? [])
        return edits.contains { if case .triageDecision = $0.op { true } else { false } }
    }
    var lastSuccess: Date? { coordinator?.lastSyncedAt }
    var onReconnect: (() -> Void)?

    private func noteFailure(_ error: Error) {
        let cause: SyncOutage.Cause
        switch error {
        case SyncClientError.vaultOffline, VaultTrendsError.vaultPaused, VaultConflictInbox.Failure.rejected(503):
            cause = .vault
        default: cause = .relay
        }
        if outage == nil { outage = SyncOutage(since: now(), cause: cause) }
        else { outage?.retry(cause) }
    }

    private func saveChoices(_ choices: [String: VaultChoice]) {
        guard coordinator?.saveChoices(choices) == true else { return }
        healthV5?.snapshot.savedChoices = Set(choices.keys)
    }
    private var localDebounceTask: Task<Void, Never>?
    let reports: VaultReportRefresh
    private var monitorContinuation: AsyncStream<ReplicaNetworkReachability>.Continuation?
    private var monitorTask: Task<Void, Never>?

    init(
        store: WorkoutStore,
        healthV5: HealthV5Store,
        vault: (any TrainingSyncVault)? = nil,
        conflictInbox: VaultConflictInbox? = nil,
        trendsClient: (any VaultTrendsFetching)? = nil,
        trendsClientFactory: ((SyncCredentials) -> any VaultTrendsFetching)? = nil,
        credentials: SyncCredentials? = nil,
        credentialsProvider: (() -> SyncCredentials?)? = nil,
        queueStore: TrainingSyncQueueStore? = nil,
        pathMonitor: any ReplicaPathMonitoring = SystemReplicaPathMonitor(),
        now: @escaping () -> Date = { .now },
        localChangeDebounceNanoseconds: UInt64 = 300_000_000
    ) {
        self.store = store
        self.healthV5 = healthV5
        self.trendsClientFactory = trendsClientFactory
        self.queueStore = queueStore ?? TrainingSyncQueueStore.forLogURL(store.logURL)
        self.pathMonitor = pathMonitor
        self.credentialsProvider = credentialsProvider
        self.now = now
        self.reports = VaultReportRefresh(now: now)
        self.localChangeDebounceNanoseconds = localChangeDebounceNanoseconds

        // Always connect local triage UI actions (compact iPhone + Duo) to WorkoutStore persistence
        // so both paired and unpaired triage decisions are persisted and queued without loss.
        healthV5.onTriageDecision = { [weak self] iosWorkoutId, androidWorkoutId, decision in
            self?.enqueueTriageDecision(
                iosWorkoutId: iosWorkoutId,
                androidWorkoutId: androidWorkoutId,
                decision: decision
            )
        }
        healthV5.onRefreshTrends = { [weak self] in
            _ = await self?.refreshTrendsNow()
        }
        healthV5.onSleepGoalChanged = { [weak self] _ in
            self?.triggerTrendsRefresh()
        }
        if let existingTriage = store.log.triageDecisions, !existingTriage.isEmpty {
            healthV5.applySyncedTriageDecisions(existingTriage)
        }

        let resolvedCredentials = credentials ?? credentialsProvider?()
        let resolvedVault: (any TrainingSyncVault)? = vault ?? resolvedCredentials.map { PairedReplicaVault(credentials: $0) }
        let resolvedInbox: VaultConflictInbox? = conflictInbox ?? resolvedCredentials.map { VaultConflictInbox(credentials: $0) }
        let resolvedTrendsClient = Self.resolveTrendsClient(
            explicitClient: trendsClient,
            factory: trendsClientFactory,
            credentials: resolvedCredentials,
            hasCustomVault: vault != nil,
            shouldUseVaultTrends: healthV5.shouldUseVaultTrends
        )

        if let resolvedVault {
            let fingerprint = resolvedCredentials.map(Self.fingerprint(for:))
            attachPairedCoordinator(
                store: store,
                healthV5: healthV5,
                vault: resolvedVault,
                conflictInbox: resolvedInbox,
                trendsClient: resolvedTrendsClient,
                vaultFingerprint: fingerprint,
                reseedForNewPairing: false
            )
        } else {
            attachUnpairedRecorder(store: store, healthV5: healthV5)
        }
    }

    private static func resolveTrendsClient(
        explicitClient: (any VaultTrendsFetching)?,
        factory: ((SyncCredentials) -> any VaultTrendsFetching)?,
        credentials: SyncCredentials?,
        hasCustomVault: Bool,
        shouldUseVaultTrends: Bool
    ) -> (any VaultTrendsFetching)? {
        guard shouldUseVaultTrends else { return nil }
        if let explicitClient { return explicitClient }
        guard let credentials else { return nil }
        if let factory { return factory(credentials) }
        // When a unit test injects a custom mock `TrainingSyncVault` without a trends client/factory,
        // avoid opening live sockets against placeholder test URLs; production always leaves `vault == nil`.
        guard !hasCustomVault else { return nil }
        return HealthV5TrendsWiring.makeTrendsClient(
            credentials: credentials,
            isDebugFixtureActive: false
        )
    }

    private static func fingerprint(for credentials: SyncCredentials) -> String {
        "\(credentials.deviceId)|\(credentials.vaultPubkeyHex)"
    }

    private func attachPairedCoordinator(
        store: WorkoutStore,
        healthV5: HealthV5Store,
        vault: any TrainingSyncVault,
        conflictInbox: VaultConflictInbox?,
        trendsClient: (any VaultTrendsFetching)?,
        vaultFingerprint: String?,
        reseedForNewPairing: Bool
    ) {
        let coord = TrainingSyncCoordinator(
            store: store,
            vault: vault,
            queueStore: queueStore,
            vaultFingerprint: vaultFingerprint,
            now: now,
            attachToStore: false
        )
        self.coordinator = coord
        outage = nil
        keptLatestEdit = false
        healthV5.snapshot.savedChoices = Set(coord.pendingChoices.keys)
        self.conflictInbox = conflictInbox
        self.activeTrendsClient = trendsClient
        self.activeFingerprint = vaultFingerprint
        self.isConfigured = true
        self.lastSyncedRevision = coord.lastPulledRevision
        if healthV5.shouldUseVaultTrends, trendsClient != nil, healthV5.trendsLoadState == .unpaired {
            healthV5.trendsLoadState = .idle
        }

        coord.onOpenConflictsUpdated = { [weak healthV5] conflicts in
            healthV5?.applyVaultSyncConflicts(conflicts)
        }
        coord.onTriageDecisionsUpdated = { [weak healthV5] decisions in
            healthV5?.applySyncedTriageDecisions(decisions)
        }
        coord.onQueueFailure = { [weak self] failure in
            self?.recordQueueFailure(failure)
        }

        if let failure = coord.queueFailure {
            recordQueueFailure(failure)
        } else if reseedForNewPairing {
            coord.reseedLocalStateForPairing()
            if let failure = coord.queueFailure {
                recordQueueFailure(failure)
            }
        }

        store.onTrainingLogCommitted = { [weak self, weak coord] before, after in
            coord?.recordLocalCommit(before: before, after: after)
            if let failure = coord?.queueFailure {
                self?.recordQueueFailure(failure)
                return
            }
            self?.scheduleLocalChangeSync()
        }

        healthV5.onResolveVaultSyncConflict = { [weak self] conflict, choice in
            guard let self else { return false }
            return await self.resolveConflict(conflict, choice: choice)
        }
    }

    private func attachUnpairedRecorder(store: WorkoutStore, healthV5: HealthV5Store) {
        self.coordinator = nil
        self.conflictInbox = nil
        self.activeTrendsClient = nil
        self.activeFingerprint = nil
        self.isConfigured = false
        keptLatestEdit = false

        if healthV5.shouldUseVaultTrends {
            healthV5.clearVaultTrendsForUnpair()
        }

        switch queueStore.loadChecked() {
        case .empty, .loaded:
            break
        case .failedClosed(let failure):
            recordQueueFailure(failure)
        }

        store.onTrainingLogCommitted = { [weak self] before, after in
            self?.recordUnpairedLocalCommit(before: before, after: after)
        }
        healthV5.snapshot.savedChoices = []
        healthV5.applyVaultSyncConflicts([])
        healthV5.onResolveVaultSyncConflict = nil
    }

    private func recordUnpairedLocalCommit(before: TrainingLog, after: TrainingLog) {
        guard queueFailure == nil else { return }
        let ops = TrainingLogSyncMapper.diff(before: before, after: after)
        guard !ops.isEmpty else { return }

        var diskState: TrainingSyncQueueState
        switch queueStore.loadChecked() {
        case .empty:
            diskState = TrainingSyncQueueState()
        case .loaded(let loaded):
            diskState = loaded
        case .failedClosed(let failure):
            recordQueueFailure(failure)
            return
        }

        diskState.enqueueChanges(ops, previous: TrainingLogSyncMapper.diff(before: after, after: before), at: now())
        diskState.hasUnpairedLocalEdits = true
        do {
            try queueStore.save(diskState)
        } catch {
            recordQueueFailure(.writeFailed(reason: error.localizedDescription))
        }
    }

    private func recordQueueFailure(_ failure: TrainingSyncQueueError) {
        queueFailure = failure
        lastSyncError = failure.localizedDescription
        healthV5?.applyTrainingSyncError(failure.localizedDescription)
    }

    /// Transitions an unpaired (or previously paired) controller to paired mode, reseeding any
    /// local edits made while unpaired so they upload strictly before pulling from the Vault.
    func configurePairing(
        credentials: SyncCredentials,
        vault: (any TrainingSyncVault)? = nil,
        conflictInbox: VaultConflictInbox? = nil,
        trendsClient: (any VaultTrendsFetching)? = nil,
        triggerSync: Bool = true
    ) {
        guard let store, let healthV5 else { return }
        let newFingerprint = Self.fingerprint(for: credentials)
        if isConfigured && activeFingerprint == newFingerprint && vault == nil && trendsClient == nil {
            return
        }

        let switchedVault = activeFingerprint != nil && activeFingerprint != newFingerprint

        localDebounceTask?.cancel()
        localDebounceTask = nil
        inFlightTask?.cancel()
        inFlightTask = nil
        reports.reset(.trends)

        if switchedVault && healthV5.shouldUseVaultTrends {
            healthV5.trendsRepository = EmptyHealthV5TrendsRepository()
            healthV5.resetTrendsRefreshTracking()
        }

        let resolvedVault = vault ?? PairedReplicaVault(credentials: credentials)
        let resolvedInbox = conflictInbox ?? VaultConflictInbox(credentials: credentials)
        let resolvedTrendsClient = Self.resolveTrendsClient(
            explicitClient: trendsClient,
            factory: trendsClientFactory,
            credentials: credentials,
            hasCustomVault: vault != nil,
            shouldUseVaultTrends: healthV5.shouldUseVaultTrends
        )
        attachPairedCoordinator(
            store: store,
            healthV5: healthV5,
            vault: resolvedVault,
            conflictInbox: resolvedInbox,
            trendsClient: resolvedTrendsClient,
            vaultFingerprint: newFingerprint,
            reseedForNewPairing: true
        )

        if isAppActive {
            startMonitorIfNeeded()
        }
        if triggerSync {
            self.triggerSync(.paired)
        }
    }

    /// Transitions a paired controller back to unpaired mode with zero network calls while
    /// continuing to capture subsequent local edits for future re-pairing.
    func unpair() {
        stop()
        if let store, let healthV5 {
            attachUnpairedRecorder(store: store, healthV5: healthV5)
        } else {
            coordinator = nil
            conflictInbox = nil
            activeTrendsClient = nil
            activeFingerprint = nil
            isConfigured = false
        }
    }

    /// Checks `credentialsProvider` for newly saved (or cleared) Keychain credentials on launch
    /// or foreground, reseeding and uploading any edits made while unpaired.
    func refreshCredentialsIfNeeded() {
        guard let credentialsProvider else { return }
        if let creds = credentialsProvider() {
            let fingerprint = Self.fingerprint(for: creds)
            if !isConfigured || activeFingerprint != fingerprint {
                configurePairing(credentials: creds, triggerSync: false)
            }
        } else if isConfigured && activeFingerprint != nil {
            unpair()
        }
    }

    /// Persists a duplicate-workout triage decision (`pair` / `keep_separate` / `undo`) locally,
    /// queues a `.triageDecision` mutation (both paired and unpaired), and triggers debounced upload.
    func enqueueTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: TriageDecisionKind
    ) {
        let entry = TriageDecisionEntry(
            iosWorkoutId: iosWorkoutId,
            androidWorkoutId: androidWorkoutId,
            decision: decision
        )
        guard entry.isValid else { return }

        let previousDecision = store?.triageDecision(pairKey: entry.pairKey)
        if let store, previousDecision != entry {
            // Persisting into TrainingLog synchronously invokes `onTrainingLogCommitted`,
            // which enqueues `.triageDecision` into the durable queue (paired or unpaired)
            // and schedules a debounced sync when paired.
            _ = store.recordTriageDecision(
                iosWorkoutId: entry.iosWorkoutId,
                androidWorkoutId: entry.androidWorkoutId,
                decision: entry.decision
            )
        } else if let coordinator {
            coordinator.enqueueTriageDecision(
                iosWorkoutId: entry.iosWorkoutId,
                androidWorkoutId: entry.androidWorkoutId,
                decision: entry.decision
            )
            if let failure = coordinator.queueFailure {
                recordQueueFailure(failure)
                return
            }
            scheduleLocalChangeSync()
        } else if queueFailure == nil {
            var diskState: TrainingSyncQueueState
            switch queueStore.loadChecked() {
            case .empty:
                diskState = TrainingSyncQueueState()
            case .loaded(let loaded):
                diskState = loaded
            case .failedClosed(let failure):
                recordQueueFailure(failure)
                return
            }
            diskState.enqueue(.triageDecision(TriageDecisionSyncPayload(
                iosWorkoutId: entry.iosWorkoutId,
                androidWorkoutId: entry.androidWorkoutId,
                decision: entry.decision.rawValue
            )), editedAt: now())
            diskState.hasUnpairedLocalEdits = true
            do {
                try queueStore.save(diskState)
            } catch {
                recordQueueFailure(.writeFailed(reason: error.localizedDescription))
            }
        }
    }

    var hasQueuedWork: Bool {
        if let coordinator {
            return coordinator.hasQueuedWork
        }
        if case .loaded(let diskState) = queueStore.loadChecked() {
            return diskState.hasQueuedWork
        }
        return false
    }

    var pendingMutationCount: Int {
        if let coordinator {
            return coordinator.pendingMutations.count + (coordinator.inFlightBatch?.mutations.count ?? 0)
        }
        if case .loaded(let diskState) = queueStore.loadChecked() {
            return diskState.pendingMutations.count + (diskState.inFlightBatch?.mutations.count ?? 0)
        }
        return 0
    }

    func handleScenePhaseActive() {
        isAppActive = true
        refreshCredentialsIfNeeded()
        guard isConfigured else { return }
        startMonitorIfNeeded()
        if isFailedClosed {
            // Read-only health trends remain available even if local training queue is failed-closed.
            triggerTrendsRefresh()
            return
        }
        if needsReconnectSync && lastReachability != .unsatisfied {
            needsReconnectSync = false
            triggerSync(.reconnect)
        } else {
            triggerSync(.foreground)
        }
    }

    func handleDayChangeIfNeeded(at date: Date? = nil, force: Bool = false) {
        refreshCredentialsIfNeeded()
        guard isConfigured, activeTrendsClient != nil, let healthV5, healthV5.shouldUseVaultTrends else {
            return
        }
        let dayKey = healthV5.currentDayKey(at: date)
        if force || healthV5.lastTrendsRefreshDayKey != dayKey {
            triggerTrendsRefresh()
        }
    }

    func handleScenePhaseInactive() {
        isAppActive = false
        localDebounceTask?.cancel()
        localDebounceTask = nil
    }

    func handleReachabilityChange(_ state: ReplicaNetworkReachability) {
        let previous = lastReachability
        lastReachability = state
        guard isConfigured else { return }

        switch state {
        case .unsatisfied:
            needsReconnectSync = true
        case .satisfied:
            let returnedOnline = (previous == .unsatisfied) || needsReconnectSync
            if returnedOnline && isAppActive {
                needsReconnectSync = false
                onReconnect?()
                triggerSync(.reconnect)
            }
        }
    }

    func stop() {
        clearRetry()
        outage = nil
        syncStarted = nil
        localDebounceTask?.cancel()
        localDebounceTask = nil
        inFlightTask?.cancel()
        inFlightTask = nil
        reports.reset(.trends)
        monitorTask?.cancel()
        monitorTask = nil
        monitorContinuation?.finish()
        monitorContinuation = nil
        if isMonitorStarted {
            pathMonitor.stop()
            isMonitorStarted = false
        }
    }

    func triggerTrendsRefresh() {
        _ = trendsRefresh()
    }

    @discardableResult
    func refreshTrendsNow() async -> Bool {
        refreshCredentialsIfNeeded()
        return await trendsRefresh()?.value ?? false
    }

    func waitForInFlightTrendsRefresh() async {
        await reports.wait(for: .trends)
    }

    var canonicalRefresh: (() -> Task<Bool, Never>?)?

    private func trendsRefresh() -> Task<Bool, Never>? {
        if let canonicalRefresh { return isConfigured ? canonicalRefresh() : nil }
        guard isConfigured, let client = activeTrendsClient, let healthV5, healthV5.shouldUseVaultTrends else {
            return nil
        }
        let targetDate = healthV5.currentDate
        let calendar = healthV5.calendar
        let goal = healthV5.snapshot.bedtime.sleepGoal
        let request = VaultReportRefresh.Request(scope: activeFingerprint, date: targetDate,
                                                 calendar: calendar, goalMinutes: goal.minutes)
        return reports.refresh(.trends, request: request) { [weak self] in
            guard let self, healthV5.shouldUseVaultTrends else { throw CancellationError() }
            if !(healthV5.trendsRepository is VaultBackedHealthV5TrendsRepository) {
                healthV5.trendsLoadState = .loading
            }
            do {
                let response = try await client.fetchTrends(through: targetDate, days: 90,
                    calendar: calendar, sleepGoalHours: goal.hours)
                try Task.checkCancellation()
                guard self.activeFingerprint == request.scope, healthV5.shouldUseVaultTrends else {
                    throw CancellationError()
                }
                let repository = VaultBackedHealthV5TrendsRepository(response: response, calendar: calendar)
                self.outage = nil
                healthV5.applyVaultTrends(repository, at: targetDate)
                self.trendsRefreshCount += 1
            } catch {
                try Task.checkCancellation()
                guard self.activeFingerprint == request.scope, healthV5.shouldUseVaultTrends else {
                    throw CancellationError()
                }
                if Self.transient(error) {
                    self.noteFailure(error)
                    if healthV5.trendsLoadState == .loading { healthV5.trendsLoadState = .idle }
                } else {
                    healthV5.markVaultTrendsFailed(SyncCopy.vault)
                }
                throw error
            }
        }
    }

    /// Fire-and-forget coalesced sync trigger for SwiftUI lifecycle hooks.
    func triggerSync(_ trigger: TrainingSyncTrigger) {
        guard isConfigured, !isFailedClosed else { return }
        if inFlightTask != nil {
            pendingFollowUpTrigger = trigger
            return
        }
        inFlightTask = Task { @MainActor [weak self] in
            guard let self else { return }
            await self.runSyncLoop(initialTrigger: trigger)
        }
    }

    /// Awaits completion of a coalesced single-flight sync pass.
    @discardableResult
    func syncNow(trigger: TrainingSyncTrigger = .manual) async -> Bool {
        refreshCredentialsIfNeeded()
        guard isConfigured else { return false }
        if let failure = queueFailure ?? coordinator?.queueFailure {
            recordQueueFailure(failure)
            return false
        }
        if let existing = inFlightTask {
            pendingFollowUpTrigger = trigger
            await existing.value
            await inFlightTask?.value
            return lastSyncError == nil
        }
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            await self.runSyncLoop(initialTrigger: trigger)
        }
        inFlightTask = task
        await task.value
        return lastSyncError == nil
    }

    func waitForInFlightSync() async {
        await inFlightTask?.value
    }

    /// Resolves an open Vault conflict via v2 E2EE and immediately pulls the converged state.
    @discardableResult
    func resolveConflict(_ conflict: VaultConflict, choice: VaultChoice) async -> Bool {
        guard let conflictInbox, let coordinator, !isFailedClosed else { return false }
        do {
            _ = try await conflictInbox.resolve(conflict, choice: choice)
            let remaining = await conflictInbox.conflicts
            guard self.coordinator === coordinator else { return false }
            healthV5?.applyVaultSyncConflicts(remaining)
            _ = await syncNow(trigger: .conflictResolved)
            return true
        } catch {
            guard self.coordinator === coordinator else { return false }
            if Self.transient(error) || (error as? VaultConflictInbox.Failure) == .busy {
                var pending = coordinator.pendingChoices
                pending[conflict.id] = choice
                saveChoices(pending)
                if Self.transient(error) { noteFailure(error) }
            }
            scheduleRetry()
            return false
        }
    }

    static func transient(_ error: Error) -> Bool {
        switch error {
        case is URLError, ReplicaError.unavailable, SyncClientError.vaultOffline, VaultTrendsError.vaultPaused:
            return true
        case SyncClientError.httpError(let code), VaultTrendsError.httpStatus(let code),
             VaultConflictInbox.Failure.rejected(let code):
            return code == 408 || code == 429 || code >= 500
        default:
            return false
        }
    }

    private func clearRetry() {
        retryTask?.cancel()
        retryTask = nil
        retryAttempt = 0
    }

    private func scheduleRetry() {
        guard isConfigured, retryTask == nil else { return }
        let cap = min(60, 5 << min(retryAttempt, 4))
        retryAttempt += 1
        retryTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: BackfillRetry.delay(milliseconds: cap * 1000))
            guard !Task.isCancelled, let self else { return }
            self.retryTask = nil
            self.triggerSync(.reconnect)
        }
    }

    private func scheduleLocalChangeSync() {
        guard isConfigured, !isFailedClosed else { return }
        localDebounceTask?.cancel()
        localDebounceTask = Task { @MainActor [weak self] in
            guard let self else { return }
            if self.localChangeDebounceNanoseconds > 0 {
                try? await Task.sleep(nanoseconds: self.localChangeDebounceNanoseconds)
            }
            guard !Task.isCancelled else { return }
            self.triggerSync(.localChange)
        }
    }

    private func runSyncLoop(initialTrigger: TrainingSyncTrigger) async {
        var currentTrigger: TrainingSyncTrigger? = initialTrigger
        defer {
            isSyncing = false
            syncStarted = nil
            inFlightTask = nil
        }

        while let trigger = currentTrigger, !Task.isCancelled {
            pendingFollowUpTrigger = nil
            await executeSinglePass(trigger: trigger)
            if isFailedClosed {
                pendingFollowUpTrigger = nil
                break
            }
            currentTrigger = pendingFollowUpTrigger
        }
    }

    private func executeSinglePass(trigger: TrainingSyncTrigger) async {
        guard let coordinator else { return }
        if let failure = queueFailure ?? coordinator.queueFailure {
            recordQueueFailure(failure)
            return
        }
        isSyncing = true
        syncStarted = now()
        lastTrigger = trigger
        do {
            let revision = try await coordinator.sync()
            guard self.coordinator === coordinator, !Task.isCancelled else { return }
            lastSyncedRevision = revision
            lastSyncError = nil
            healthV5?.applyTrainingSyncError(nil)
            syncPassCount += 1

            outage = nil
            var needsRetry = false
            if let conflictInbox {
                do {
                    let open = try await conflictInbox.refreshAllOpen()
                    guard self.coordinator === coordinator, !Task.isCancelled else { return }
                    saveChoices(coordinator.pendingChoices.filter { id, _ in open.contains { $0.id == id } })
                    healthV5?.applyVaultSyncConflicts(open)
                    for item in open {
                        // Legacy vaults lack field edit times. Keep the accepted
                        // value or tombstone and preserve both values in history.
                        let review = item.entityType == "triage_decision"
                        let choice = coordinator.pendingChoices[item.id]
                        if review && choice == nil { continue }
                        _ = try await conflictInbox.resolve(item, choice: choice ?? .keepAccepted)
                        guard self.coordinator === coordinator, !Task.isCancelled else { return }
                        if review { saveChoices(coordinator.pendingChoices.filter { $0.key != item.id }) }
                        else { keptLatestEdit = true }
                        if review { pendingFollowUpTrigger = .conflictResolved }
                    }
                    healthV5?.applyVaultSyncConflicts(await conflictInbox.conflicts)
                } catch {
                    guard self.coordinator === coordinator, !Task.isCancelled else { return }
                    if Self.transient(error) { noteFailure(error) }
                    needsRetry = true
                    await conflictInbox.updateCachedConflicts(healthV5?.snapshot.vaultSyncConflicts ?? [])
                }
            }
            if needsRetry { scheduleRetry() } else { clearRetry() }
            if let healthV5 {
                if healthV5.snapshot.connection == .notLinked || healthV5.snapshot.connection == .offline {
                    healthV5.snapshot.connection = .linked
                }
                if healthV5.snapshot.connection == .linked { healthV5.snapshot.statusLabel = "Synced" }
            }
            if Self.shouldRefreshTrends(for: trigger) {
                _ = await refreshTrendsNow()
            }
            if let onSyncSucceeded, let creds = credentialsProvider?() {
                await onSyncSucceeded(creds)
            }
        } catch let queueError as TrainingSyncQueueError {
            recordQueueFailure(queueError)
            if Self.shouldRefreshTrends(for: trigger) {
                _ = await refreshTrendsNow()
            }
        } catch let change as AccountRouteError {
            lastSyncError = change == .replaced
                ? "Your account now uses a different vault. Review it in Settings."
                : "Your Mac vault was unlinked."
            healthV5?.applyTrainingSyncError(lastSyncError)
            unpair()
            onAccountRouteChanged?(change)
        } catch SyncClientError.deviceRevoked {
            lastSyncError = "This phone was revoked on your Mac vault. Sign in with Google again to reconnect."
            healthV5?.applyTrainingSyncError(lastSyncError)
            unpair()
            onDeviceRevoked?()
        } catch {
            guard !Task.isCancelled else { return }
            lastSyncError = SyncCopy.waiting
            noteFailure(error)
            healthV5?.applyTrainingSyncError(nil)
            scheduleRetry()
        }
    }

    private static func shouldRefreshTrends(for trigger: TrainingSyncTrigger) -> Bool {
        switch trigger {
        case .launch, .foreground, .paired, .reconnect, .manual:
            return true
        case .localChange, .conflictResolved:
            return false
        }
    }

    private func startMonitorIfNeeded() {
        guard !isMonitorStarted, isConfigured else { return }
        isMonitorStarted = true
        let (stream, continuation) = AsyncStream<ReplicaNetworkReachability>.makeStream()
        monitorContinuation = continuation
        monitorTask = Task { @MainActor [weak self] in
            for await state in stream {
                guard !Task.isCancelled else { break }
                self?.handleReachabilityChange(state)
            }
        }
        pathMonitor.start { state in
            continuation.yield(state)
        }
    }
}
