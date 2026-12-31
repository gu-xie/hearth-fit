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
    case manual
}

/// Full bidirectional Hearth Fit training sync coordinator covering day-plan overrides,
/// workouts, logged sets, gyms, routines, reviews, preferences, tombstones, and conflicts.
///
/// Guarantees:
/// - Durable atomic on-disk pending queue (`TrainingSyncQueueStore`): force-killing mid-change loses zero mutations.
/// - Stable `mutation_id` + `in_flight_batch.batch_id` retry: re-sending after crash/timeout produces zero duplicates.
/// - First-start local-before-pull ordering: unsynced local state is enqueued and pushed BEFORE the first pull.
@MainActor
final class TrainingSyncCoordinator {
    private unowned let store: WorkoutStore
    private let vault: any TrainingSyncVault
    private let queueStore: TrainingSyncQueueStore
    private let now: () -> Date
    private var state: TrainingSyncQueueState

    /// Invoked whenever open conflicts are observed from push/pull payloads.
    var onOpenConflictsUpdated: (([VaultConflict]) -> Void)?

    var lastPulledRevision: Int64 { state.lastPulledRevision }
    var hasCompletedInitialSync: Bool { state.hasCompletedInitialSync }
    var entityRevisions: [String: Int64] { state.entityRevisions }
    var pendingMutations: [QueuedTrainingMutation] { state.pendingMutations }
    var inFlightBatch: InFlightTrainingBatch? { state.inFlightBatch }
    var hasQueuedWork: Bool { state.hasQueuedWork }

    init(
        store: WorkoutStore,
        vault: any TrainingSyncVault,
        queueStore: TrainingSyncQueueStore? = nil,
        now: @escaping () -> Date = { .now },
        attachToStore: Bool = true
    ) {
        self.store = store
        self.vault = vault
        self.queueStore = queueStore ?? TrainingSyncQueueStore.forLogURL(store.logURL)
        self.now = now
        self.state = self.queueStore.load()

        if attachToStore {
            store.onTrainingLogCommitted = { [weak self] before, after in
                self?.recordLocalCommit(before: before, after: after)
            }
        }
    }

    private func persistState() {
        try? queueStore.save(state)
    }

    /// Synchronously diffs a local `WorkoutStore.save(...)` commit and atomically persists
    /// every resulting mutation to disk with stable `mutation_id`s.
    func recordLocalCommit(before: TrainingLog, after: TrainingLog) {
        let ops = TrainingLogSyncMapper.diff(before: before, after: after)
        guard !ops.isEmpty else { return }
        for op in ops {
            state.enqueue(op)
        }
        persistState()
    }

    func enqueue(_ op: TrainingMutationOp, baseRevision: Int64? = nil, hasUserEdit: Bool = true) {
        state.enqueue(op, baseRevision: baseRevision, hasUserEdit: hasUserEdit)
        persistState()
    }

    /// Item 3 (First-Start Local-Before-Pull):
    /// Before the first full pull completes (`!hasCompletedInitialSync`), scan local `TrainingLog`
    /// and enqueue unsynced local state (`dayPlanOverride`, gyms, routines, workouts, sets, reviews,
    /// preferences) with `base_revision = 0` and persist atomically to disk BEFORE pushing.
    func seedInitialLocalStateIfNeeded() {
        guard !state.hasCompletedInitialSync else { return }
        let ops = TrainingLogSyncMapper.initialSeedMutations(from: store.log)
        guard !ops.isEmpty else { return }
        let protected = state.protectedEntityKeys
        var didEnqueue = false
        for op in ops {
            if protected.contains(op.entityKey) || state.entityRevisions[op.entityKey] != nil {
                continue
            }
            state.enqueue(op, baseRevision: 0, hasUserEdit: true)
            didEnqueue = true
        }
        if didEnqueue {
            persistState()
        }
    }

    @discardableResult
    func pushPendingChanges() async throws -> TrainingSyncPushResponse? {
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
                try queueStore.save(state)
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
                    || matchingOutcome?.status == "no_op"
                if isCleanlyAccepted {
                    let acceptedRev = matchingOutcome?.entityRevision ?? response.vaultRevision
                    state.entityRevisions[key] = max(state.entityRevisions[key] ?? 0, acceptedRev)
                    cleanlyAcceptedRevisions[key] = max(cleanlyAcceptedRevisions[key] ?? 0, acceptedRev)
                }
            }

            state.advancePendingBaseRevisions(cleanlyAcceptedRevisions)
            state.inFlightBatch = nil
            try queueStore.save(state)
            if !response.conflicts.isEmpty {
                onOpenConflictsUpdated?(response.conflicts.filter { $0.status == "open" })
            }
            lastResponse = response
        }
        return lastResponse
    }

    @discardableResult
    func pullAndApply() async throws -> TrainingSyncPullPayload {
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
        state.lastPulledRevision = payload.currentRevision
        state.hasCompletedInitialSync = true
        try queueStore.save(state)
        onOpenConflictsUpdated?(payload.openConflicts.filter { $0.status == "open" })
        return payload
    }

    @discardableResult
    func sync() async throws -> Int64 {
        seedInitialLocalStateIfNeeded()
        // If push fails (offline / server down), abort BEFORE pulling so first-start local state
        // is never overwritten and `hasCompletedInitialSync` stays false.
        _ = try await pushPendingChanges()
        let pull = try await pullAndApply()
        return pull.currentRevision
    }
}

/// App-level lifecycle controller that owns the real training sync coordinator, conflict inbox,
/// single-flight sync coalescing, local-change debounced push, and offline->online reconnect flush.
///
/// Shared by both compact iPhone and wide iPhone Duo layouts via `HearthFitApp` -> `RootView`.
/// When unpaired (`credentials == nil`), performs zero network calls while still keeping the app
/// 100% offline-first.
@MainActor @Observable
final class TrainingSyncController {
    private weak var store: WorkoutStore?
    private weak var healthV5: HealthV5Store?
    private let coordinator: TrainingSyncCoordinator?
    private let conflictInbox: VaultConflictInbox?
    private let pathMonitor: any ReplicaPathMonitoring
    private let localChangeDebounceNanoseconds: UInt64

    private(set) var isConfigured: Bool
    private(set) var isSyncing: Bool = false
    private(set) var lastSyncedRevision: Int64 = 0
    private(set) var lastSyncError: String?
    private(set) var syncPassCount: Int = 0
    private(set) var lastTrigger: TrainingSyncTrigger?

    private var isAppActive = false
    private var isMonitorStarted = false
    private var lastReachability: ReplicaNetworkReachability?
    private var needsReconnectSync = false
    private var inFlightTask: Task<Void, Never>?
    private var pendingFollowUpTrigger: TrainingSyncTrigger?
    private var localDebounceTask: Task<Void, Never>?
    private var monitorContinuation: AsyncStream<ReplicaNetworkReachability>.Continuation?
    private var monitorTask: Task<Void, Never>?

    init(
        store: WorkoutStore,
        healthV5: HealthV5Store,
        vault: (any TrainingSyncVault)? = nil,
        conflictInbox: VaultConflictInbox? = nil,
        credentials: SyncCredentials? = nil,
        queueStore: TrainingSyncQueueStore? = nil,
        pathMonitor: any ReplicaPathMonitoring = SystemReplicaPathMonitor(),
        now: @escaping () -> Date = { .now },
        localChangeDebounceNanoseconds: UInt64 = 300_000_000
    ) {
        self.store = store
        self.healthV5 = healthV5
        self.pathMonitor = pathMonitor
        self.localChangeDebounceNanoseconds = localChangeDebounceNanoseconds

        let resolvedVault: (any TrainingSyncVault)? = vault ?? credentials.map { PairedReplicaVault(credentials: $0) }
        let resolvedInbox: VaultConflictInbox? = conflictInbox ?? credentials.map { VaultConflictInbox(credentials: $0) }
        self.conflictInbox = resolvedInbox

        if let resolvedVault {
            let coord = TrainingSyncCoordinator(
                store: store,
                vault: resolvedVault,
                queueStore: queueStore ?? TrainingSyncQueueStore.forLogURL(store.logURL),
                now: now,
                attachToStore: false
            )
            self.coordinator = coord
            self.isConfigured = true
            self.lastSyncedRevision = coord.lastPulledRevision

            coord.onOpenConflictsUpdated = { [weak healthV5] conflicts in
                healthV5?.applyVaultSyncConflicts(conflicts)
            }

            store.onTrainingLogCommitted = { [weak self, weak coord] before, after in
                coord?.recordLocalCommit(before: before, after: after)
                self?.scheduleLocalChangeSync()
            }

            healthV5.onResolveVaultSyncConflict = { [weak self] conflict, choice in
                guard let self else { return false }
                return await self.resolveConflict(conflict, choice: choice)
            }
        } else {
            self.coordinator = nil
            self.isConfigured = false
        }
    }

    var hasQueuedWork: Bool {
        coordinator?.hasQueuedWork ?? false
    }

    var pendingMutationCount: Int {
        guard let coordinator else { return 0 }
        return coordinator.pendingMutations.count + (coordinator.inFlightBatch?.mutations.count ?? 0)
    }

    func handleScenePhaseActive() {
        isAppActive = true
        guard isConfigured else { return }
        startMonitorIfNeeded()
        if needsReconnectSync && lastReachability != .unsatisfied {
            needsReconnectSync = false
            triggerSync(.reconnect)
        } else {
            triggerSync(.foreground)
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
                triggerSync(.reconnect)
            }
        }
    }

    func stop() {
        localDebounceTask?.cancel()
        localDebounceTask = nil
        inFlightTask?.cancel()
        inFlightTask = nil
        monitorTask?.cancel()
        monitorTask = nil
        monitorContinuation?.finish()
        monitorContinuation = nil
        if isMonitorStarted {
            pathMonitor.stop()
            isMonitorStarted = false
        }
    }

    /// Fire-and-forget coalesced sync trigger for SwiftUI lifecycle hooks.
    func triggerSync(_ trigger: TrainingSyncTrigger) {
        guard isConfigured else { return }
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
        guard isConfigured else { return false }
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
        guard let conflictInbox else { return false }
        do {
            _ = try await conflictInbox.resolve(conflict, choice: choice)
            let remaining = await conflictInbox.conflicts
            healthV5?.applyVaultSyncConflicts(remaining)
            _ = await syncNow(trigger: .conflictResolved)
            return true
        } catch {
            lastSyncError = error.localizedDescription
            return false
        }
    }

    private func scheduleLocalChangeSync() {
        guard isConfigured else { return }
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
            inFlightTask = nil
        }

        while let trigger = currentTrigger, !Task.isCancelled {
            pendingFollowUpTrigger = nil
            await executeSinglePass(trigger: trigger)
            currentTrigger = pendingFollowUpTrigger
        }
    }

    private func executeSinglePass(trigger: TrainingSyncTrigger) async {
        guard let coordinator else { return }
        isSyncing = true
        lastTrigger = trigger
        do {
            let revision = try await coordinator.sync()
            lastSyncedRevision = revision
            lastSyncError = nil
            syncPassCount += 1

            if let conflictInbox {
                if let liveConflicts = try? await conflictInbox.refreshAllOpen() {
                    healthV5?.applyVaultSyncConflicts(liveConflicts)
                } else {
                    // Preserve conflicts already surfaced by pull payload
                    let cached = healthV5?.snapshot.vaultSyncConflicts ?? []
                    await conflictInbox.updateCachedConflicts(cached)
                }
            }
            if let healthV5, healthV5.snapshot.connection == .notLinked || healthV5.snapshot.connection == .offline {
                healthV5.snapshot.connection = .linked
                healthV5.snapshot.statusLabel = "Synced"
            }
        } catch {
            lastSyncError = error.localizedDescription
            if let healthV5, healthV5.snapshot.connection == .linked {
                healthV5.snapshot.connection = .offline
            }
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
