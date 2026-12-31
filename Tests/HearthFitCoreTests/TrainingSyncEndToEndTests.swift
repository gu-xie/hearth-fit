import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

/// Full in-memory Vault simulator implementing v2 E2EE training push/pull, idempotent batch replay,
/// offline set union, concurrent conflict creation, tombstone protection, and conflict resolution.
private actor FullInMemoryTrainingVault {
    struct StoredWorkout {
        var record: SyncedWorkoutRecord
    }

    struct StoredSet {
        var record: SyncedSetRecord
    }

    struct StoredOverride {
        var date: String
        var kind: DayPlanKind
        var deviceId: String
        var revision: Int64
    }

    struct StoredTombstone {
        var entityType: String
        var entityId: String
        var deletedRevision: Int64
        var deletedByDeviceId: String
    }

    private var currentRevision: Int64 = 0
    private var workouts: [String: StoredWorkout] = [:]
    private var sets: [String: StoredSet] = [:]
    private var overrides: [String: StoredOverride] = [:]
    private var tombstones: [String: StoredTombstone] = [:]
    private var conflicts: [String: VaultConflict] = [:]
    private var batches: [String: TrainingSyncPushResponse] = [:]

    var offline = false
    var failAfterApplyingNextPush = false
    private(set) var callLog: [String] = []
    private(set) var pushRequests: [FullTrainingSyncPushRequest] = []

    func setOffline(_ value: Bool) { offline = value }
    func setFailAfterApplyingNextPush(_ value: Bool) { failAfterApplyingNextPush = value }

    func seedOverride(date: String, kind: DayPlanKind, deviceId: String) {
        currentRevision += 1
        tombstones.removeValue(forKey: "day_plan_override:\(date)")
        overrides[date] = StoredOverride(date: date, kind: kind, deviceId: deviceId, revision: currentRevision)
    }

    func setCount() -> Int { sets.count }
    func workoutCount() -> Int { workouts.count }
    func workoutRecord(id: String) -> SyncedWorkoutRecord? { workouts[id]?.record }
    func openConflictList() -> [VaultConflict] { conflicts.values.filter { $0.status == "open" } }

    func push(_ payload: Data, deviceId: String) throws -> Data {
        callLog.append("push:\(deviceId)")
        if offline { throw ReplicaError.unavailable }
        let req = try JSONDecoder().decode(FullTrainingSyncPushRequest.self, from: payload)
        pushRequests.append(req)

        if let prior = batches[req.batchId] {
            let replay = TrainingSyncPushResponse(
                batchId: prior.batchId,
                vaultRevision: prior.vaultRevision,
                idempotentReplay: true,
                outcomes: prior.outcomes,
                conflicts: prior.conflicts
            )
            return try encodePushResponse(replay)
        }

        var outcomes: [TrainingSyncMutationOutcome] = []
        var createdConflicts: [VaultConflict] = []

        for mutation in req.mutations {
            switch mutation.op {
            case .upsertWorkout(let p):
                if let existing = workouts[p.id]?.record,
                   mutation.baseRevision < existing.revision,
                   (existing.status != p.status || existing.finishedAt != p.finishedAt) {
                    currentRevision += 1
                    let cid = "conf-wk-\(p.id)-\(currentRevision)"
                    let conflict = VaultConflict(
                        conflictId: cid,
                        entityType: "workout",
                        entityId: p.id,
                        fieldName: existing.status != p.status ? "status" : "finished_at",
                        conflictKind: "concurrent_field_edit",
                        baseRevision: mutation.baseRevision,
                        acceptedRevision: existing.revision,
                        acceptedValue: existing.status,
                        incomingValue: p.status,
                        acceptedByDeviceId: existing.sourceDeviceId ?? "unknown",
                        incomingByDeviceId: deviceId,
                        status: "open"
                    )
                    conflicts[cid] = conflict
                    createdConflicts.append(conflict)
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "workout",
                        entityId: p.id,
                        status: "conflicted",
                        entityRevision: existing.revision
                    ))
                    continue
                }
                currentRevision += 1
                let rec = SyncedWorkoutRecord(
                    id: p.id,
                    status: p.status,
                    gymId: p.gymId,
                    split: p.split,
                    minutes: p.minutes,
                    plan: p.plan,
                    startedAt: p.startedAt,
                    finishedAt: p.finishedAt,
                    preparedSet: p.preparedSet,
                    restStartedAt: p.restStartedAt,
                    restUntil: p.restUntil,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    originRecordId: p.originRecordId ?? p.id,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                workouts[p.id] = StoredWorkout(record: rec)
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "workout",
                    entityId: p.id,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .upsertSet(let p):
                guard workouts[p.workoutId] != nil else {
                    throw ReplicaError.invalid
                }
                currentRevision += 1
                let rec = SyncedSetRecord(
                    id: p.id,
                    workoutId: p.workoutId,
                    completedIndex: p.completedIndex,
                    exercise: p.exercise,
                    load: p.load,
                    reps: p.reps,
                    isWarmup: p.isWarmup,
                    repsInReserve: p.repsInReserve,
                    loggedAt: p.loggedAt,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                sets[p.id] = StoredSet(record: rec)
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "set",
                    entityId: p.id,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .upsertDayPlanOverride(let date, let kind):
                let tombKey = "day_plan_override:\(date)"
                if let tomb = tombstones[tombKey], mutation.baseRevision < tomb.deletedRevision {
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "rejected_tombstone_no_op",
                        entityRevision: tomb.deletedRevision
                    ))
                    continue
                }
                if let existing = overrides[date],
                   mutation.baseRevision < existing.revision,
                   existing.kind != kind {
                    currentRevision += 1
                    let cid = "conf-\(date)-\(currentRevision)"
                    let conflict = VaultConflict(
                        conflictId: cid,
                        entityType: "day_plan_override",
                        entityId: date,
                        fieldName: "kind",
                        conflictKind: "concurrent_field_edit",
                        baseRevision: mutation.baseRevision,
                        acceptedRevision: existing.revision,
                        acceptedValue: existing.kind.rawValue,
                        incomingValue: kind.rawValue,
                        acceptedByDeviceId: existing.deviceId,
                        incomingByDeviceId: deviceId,
                        status: "open"
                    )
                    conflicts[cid] = conflict
                    createdConflicts.append(conflict)
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "conflicted",
                        entityRevision: existing.revision
                    ))
                    continue
                }
                currentRevision += 1
                tombstones.removeValue(forKey: tombKey)
                overrides[date] = StoredOverride(date: date, kind: kind, deviceId: deviceId, revision: currentRevision)
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "day_plan_override",
                    entityId: date,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .deleteDayPlanOverride(let date):
                let tombKey = "day_plan_override:\(date)"
                if overrides.removeValue(forKey: date) == nil {
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "already_deleted",
                        entityRevision: tombstones[tombKey]?.deletedRevision
                    ))
                    continue
                }
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "day_plan_override",
                    entityId: date,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "day_plan_override",
                    entityId: date,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            default:
                // Gyms, routines, preferences, reviews accepted cleanly
                currentRevision += 1
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: mutation.op.entityType,
                    entityId: mutation.op.entityId,
                    status: "applied",
                    entityRevision: currentRevision
                ))
            }
        }

        let response = TrainingSyncPushResponse(
            batchId: req.batchId,
            vaultRevision: currentRevision,
            idempotentReplay: false,
            outcomes: outcomes,
            conflicts: createdConflicts
        )
        batches[req.batchId] = response

        if failAfterApplyingNextPush {
            failAfterApplyingNextPush = false
            throw ReplicaError.unavailable
        }

        return try encodePushResponse(response)
    }

    func pull(sinceRevision: Int64, deviceId: String) throws -> Data {
        callLog.append("pull:\(deviceId):\(sinceRevision)")
        if offline { throw ReplicaError.unavailable }
        guard sinceRevision >= 0, sinceRevision <= currentRevision else {
            throw ReplicaError.invalid
        }

        let workoutsJSON: [[String: Any]] = try workouts.values
            .filter { $0.record.revision > sinceRevision }
            .sorted { $0.record.revision < $1.record.revision }
            .map { try toJSONObject($0.record) }

        let setsJSON: [[String: Any]] = try sets.values
            .filter { $0.record.revision > sinceRevision }
            .sorted { $0.record.revision < $1.record.revision }
            .map { try toJSONObject($0.record) }

        let overridesJSON: [[String: Any]] = overrides.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map {
                [
                    "date": $0.date,
                    "kind": $0.kind.rawValue,
                    "source_platform": "ios",
                    "source_device_id": $0.deviceId,
                    "revision": $0.revision,
                    "updated_at": "2026-06-15T12:00:00Z"
                ]
            }

        let tombstonesJSON: [[String: Any]] = tombstones.values
            .filter { $0.deletedRevision > sinceRevision }
            .sorted { $0.deletedRevision < $1.deletedRevision }
            .map {
                [
                    "entity_type": $0.entityType,
                    "entity_id": $0.entityId,
                    "deleted_revision": $0.deletedRevision,
                    "deleted_by_device_id": $0.deletedByDeviceId,
                    "deleted_at": "2026-06-15T12:05:00Z"
                ]
            }

        let openConflictsJSON: [[String: Any]] = conflicts.values
            .filter { $0.status == "open" }
            .map(conflictToJSONObject)

        let payload: [String: Any] = [
            "current_revision": currentRevision,
            "since_revision": sinceRevision,
            "workouts": workoutsJSON,
            "sets": setsJSON,
            "routines": [],
            "gyms": [],
            "preferences": [],
            "reviews": [],
            "triage_decisions": [],
            "day_plan_overrides": overridesJSON,
            "tombstones": tombstonesJSON,
            "open_conflicts": openConflictsJSON,
            "resolved_conflicts": []
        ]
        return try JSONSerialization.data(withJSONObject: payload, options: .sortedKeys)
    }

    func listOpenConflictsJSON() throws -> Data {
        let open = conflicts.values.filter { $0.status == "open" }.map(conflictToJSONObject)
        let body: [String: Any] = [
            "current_revision": currentRevision,
            "open_count": open.count,
            "conflicts": open
        ]
        return try JSONSerialization.data(withJSONObject: body, options: .sortedKeys)
    }

    func resolveConflictJSON(conflictId: String, choice: String) throws -> Data {
        guard let existing = conflicts[conflictId], existing.status == "open" else {
            throw ReplicaError.invalid
        }
        currentRevision += 1
        let resolvedStatus = "resolved_\(choice)"
        let resolved = VaultConflict(
            conflictId: existing.conflictId,
            entityType: existing.entityType,
            entityId: existing.entityId,
            fieldName: existing.fieldName,
            conflictKind: existing.conflictKind,
            baseRevision: existing.baseRevision,
            acceptedRevision: existing.acceptedRevision,
            acceptedValue: existing.acceptedValue,
            incomingValue: existing.incomingValue,
            acceptedByDeviceId: existing.acceptedByDeviceId,
            incomingByDeviceId: existing.incomingByDeviceId,
            status: resolvedStatus
        )
        conflicts[conflictId] = resolved

        if existing.entityType == "day_plan_override" {
            let winningRaw = (choice == "apply_incoming") ? existing.incomingValue : existing.acceptedValue
            if let winningKind = DayPlanKind(rawValue: winningRaw) {
                overrides[existing.entityId] = StoredOverride(
                    date: existing.entityId,
                    kind: winningKind,
                    deviceId: "resolved",
                    revision: currentRevision
                )
            }
        }

        let body: [String: Any] = [
            "ok": true,
            "vault_revision": currentRevision,
            "conflict": conflictToJSONObject(resolved)
        ]
        return try JSONSerialization.data(withJSONObject: body, options: .sortedKeys)
    }

    private func toJSONObject<T: Encodable>(_ value: T) throws -> [String: Any] {
        let data = try JSONEncoder().encode(value)
        return (try JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    private func encodePushResponse(_ response: TrainingSyncPushResponse) throws -> Data {
        let outcomesJSON: [[String: Any]] = response.outcomes.map { o in
            var dict: [String: Any] = [
                "mutation_id": o.mutationId,
                "entity_type": o.entityType,
                "entity_id": o.entityId,
                "status": o.status
            ]
            if let rev = o.entityRevision { dict["entity_revision"] = rev }
            return dict
        }
        let body: [String: Any] = [
            "batch_id": response.batchId,
            "vault_revision": response.vaultRevision,
            "idempotent_replay": response.idempotentReplay,
            "outcomes": outcomesJSON,
            "conflicts": response.conflicts.map(conflictToJSONObject)
        ]
        return try JSONSerialization.data(withJSONObject: body, options: .sortedKeys)
    }

    private func conflictToJSONObject(_ c: VaultConflict) -> [String: Any] {
        [
            "conflict_id": c.conflictId,
            "entity_type": c.entityType,
            "entity_id": c.entityId,
            "field_name": c.fieldName,
            "conflict_kind": c.conflictKind,
            "base_revision": c.baseRevision,
            "accepted_revision": c.acceptedRevision,
            "accepted_value": c.acceptedValue,
            "incoming_value": c.incomingValue,
            "accepted_by_device_id": c.acceptedByDeviceId,
            "incoming_by_device_id": c.incomingByDeviceId,
            "status": c.status
        ]
    }
}

private struct DeviceScopedVaultTransport: TrainingSyncVault {
    let vault: FullInMemoryTrainingVault
    let deviceId: String

    func trainingPush(_ payload: Data) async throws -> Data {
        try await vault.push(payload, deviceId: deviceId)
    }

    func trainingPull(sinceRevision: Int64) async throws -> Data {
        try await vault.pull(sinceRevision: sinceRevision, deviceId: deviceId)
    }
}

private final class TestReachabilityMonitor: ReplicaPathMonitoring, @unchecked Sendable {
    private let lock = NSLock()
    private var handler: (@Sendable (ReplicaNetworkReachability) -> Void)?
    private(set) var startCount = 0
    private(set) var stopCount = 0

    func start(onUpdate: @escaping @Sendable (ReplicaNetworkReachability) -> Void) {
        lock.lock()
        startCount += 1
        handler = onUpdate
        lock.unlock()
    }

    func stop() {
        lock.lock()
        stopCount += 1
        handler = nil
        lock.unlock()
    }

    func emit(_ state: ReplicaNetworkReachability) {
        lock.lock()
        let current = handler
        lock.unlock()
        current?(state)
    }
}

@MainActor
struct TrainingSyncEndToEndTests {
    private static func fixedDate(year: Int = 2026, month: Int = 6, day: Int = 15, hour: Int = 9) -> Date {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone.current
        return calendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour))!
    }

    private func makeIsolatedPaths() -> (logFile: LocalLog, queueStore: TrainingSyncQueueStore) {
        let base = FileManager.default.temporaryDirectory
            .appendingPathComponent("training-sync-e2e-\(UUID().uuidString)")
        let logURL = base.appendingPathExtension("json")
        let queueURL = base.appendingPathExtension("queue.json")
        return (LocalLog(url: logURL), TrainingSyncQueueStore(url: queueURL))
    }

    private func makeConfiguredStore(file: LocalLog, clock: @escaping () -> Date) -> WorkoutStore {
        let store = WorkoutStore(file: file, now: clock)
        if store.log.gym == nil {
            var setup = TrainingSetup(log: store.log)
            setup.days = 3
            setup.goal = .balanced
            setup.minutes = 45
            setup.gym = Gym(name: "Home Gym", equipment: Set(Equipment.allCases), unit: .lb)
            _ = store.finishSetup(setup)
        }
        return store
    }

    @Test("Launch, foreground, local commit, and reconnect wiring trigger coalesced sync (and unpaired is zero-network)")
    func launchForegroundAndReconnectLifecycleWiring() async throws {
        let today = Self.fixedDate()
        let paths = makeIsolatedPaths()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let monitor = TestReachabilityMonitor()

        // 1. Unpaired controller makes zero network calls and starts zero monitors.
        let unpaired = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            credentials: nil,
            queueStore: paths.queueStore,
            pathMonitor: monitor
        )
        #expect(!unpaired.isConfigured)
        unpaired.handleScenePhaseActive()
        #expect(await unpaired.syncNow(trigger: .launch) == false)
        #expect(monitor.startCount == 0)

        // 2. Paired controller runs launch + foreground + reconnect sync passes cleanly.
        let vault = FullInMemoryTrainingVault()
        let transport = DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-18-pro")
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: transport,
            queueStore: paths.queueStore,
            pathMonitor: monitor,
            now: { today },
            localChangeDebounceNanoseconds: 0
        )
        #expect(controller.isConfigured)

        // Launch sync
        #expect(await controller.syncNow(trigger: .launch))
        #expect(controller.syncPassCount == 1)
        #expect(controller.lastTrigger == .launch)

        // Foreground active starts reachability monitor and triggers foreground sync
        controller.handleScenePhaseActive()
        await controller.waitForInFlightSync()
        #expect(monitor.startCount == 1)
        #expect(controller.syncPassCount == 2)
        #expect(controller.lastTrigger == .foreground)

        // Offline -> online transition triggers reconnect flush
        monitor.emit(.unsatisfied)
        monitor.emit(.satisfied)
        for _ in 0..<20 where controller.syncPassCount < 3 {
            await Task.yield()
            await controller.waitForInFlightSync()
        }
        #expect(controller.syncPassCount == 3)
        #expect(controller.lastTrigger == .reconnect)

        controller.stop()
        #expect(monitor.stopCount == 1)
    }

    @Test("Offline sets + override survive simulated force-kill mid-change and mid-push retry with zero duplicates")
    func diskQueueSurvivesForceKillAndMidPushRetryWithZeroDuplicates() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()

        // Step 1: Go offline on Phone A, start workout, log 2 sets, finish, and set Cardio override.
        await vault.setOffline(true)
        var loggedWorkoutID: UUID
        var loggedSetIDs: [UUID]
        let persistedMutationIDsBeforeKill: [String]
        do {
            let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
            let healthA = HealthV5Store()
            let controllerA = TrainingSyncController(
                store: storeA,
                healthV5: healthA,
                vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
                queueStore: pathsA.queueStore,
                now: { today },
                localChangeDebounceNanoseconds: 5_000_000_000
            )

            // Start a workout and log 2 sets offline
            storeA.start()
            let active = try #require(storeA.log.active)
            loggedWorkoutID = active.id
            for idx in 0..<2 {
                let pos = try #require(storeA.log.active?.next)
                let load = max(pos.target.load, 45)
                #expect(storeA.save {
                    try $0.record(pos, load: load, reps: pos.target.reps, effort: 2, at: today.addingTimeInterval(Double(idx + 1) * 60))
                })
            }
            let activeAfterSets = try #require(storeA.log.active)
            loggedSetIDs = activeAfterSets.completed.compactMap(\.id)
            #expect(loggedSetIDs.count == 2)
            storeA.end()
            #expect(storeA.selectDayPlan(.cardio))

            // Verify queue file is ALREADY persisted on disk BEFORE kill!
            let diskState = pathsA.queueStore.load()
            #expect(!diskState.pendingMutations.isEmpty)
            #expect(diskState.pendingMutations.contains { $0.entityKey == "workout:\(loggedWorkoutID.uuidString.lowercased())" })
            for sid in loggedSetIDs {
                #expect(diskState.pendingMutations.contains { $0.entityKey == "set:\(sid.uuidString.lowercased())" })
            }
            #expect(diskState.pendingMutations.contains { $0.entityKey == "day_plan_override:2026-06-15" })
            // Verify workout strictly precedes sets in dependency order!
            let workoutIdx = try #require(diskState.pendingMutations.firstIndex { $0.op.entityType == "workout" })
            let firstSetIdx = try #require(diskState.pendingMutations.firstIndex { $0.op.entityType == "set" })
            #expect(workoutIdx < firstSetIdx)
            persistedMutationIDsBeforeKill = diskState.pendingMutations.map(\.mutationId)
            controllerA.stop()
        }
        // --- SIMULATED FORCE-KILL OF PHONE A (all in-memory objects dropped) ---

        // Step 2: Bring Vault online, but simulate crash AFTER Vault accepts push and BEFORE client receives HTTP 200!
        await vault.setOffline(false)
        await vault.setFailAfterApplyingNextPush(true)
        let inFlightBatchID: String
        do {
            let relaunchedStoreA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
            let relaunchedHealthA = HealthV5Store()
            let relaunchedControllerA = TrainingSyncController(
                store: relaunchedStoreA,
                healthV5: relaunchedHealthA,
                vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
                queueStore: pathsA.queueStore,
                now: { today }
            )
            #expect(await relaunchedControllerA.syncNow(trigger: .launch) == false)

            // Queue file on disk now holds `in_flight_batch` with stable batch_id + exact same mutation_ids!
            let diskAfterMidPushCrash = pathsA.queueStore.load()
            let inFlight = try #require(diskAfterMidPushCrash.inFlightBatch)
            inFlightBatchID = inFlight.batchId
            for mid in persistedMutationIDsBeforeKill {
                #expect(inFlight.mutations.map(\.mutationId).contains(mid))
            }
            relaunchedControllerA.stop()
        }
        // --- SECOND SIMULATED FORCE-KILL MID-HTTP-RESPONSE ---

        // Step 3: Relaunch Phone A again -> retries EXACT same batch_id -> Vault returns idempotent_replay -> zero duplicates!
        let finalStoreA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let finalHealthA = HealthV5Store()
        let finalControllerA = TrainingSyncController(
            store: finalStoreA,
            healthV5: finalHealthA,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
            queueStore: pathsA.queueStore,
            now: { today }
        )
        #expect(await finalControllerA.syncNow(trigger: .launch))
        #expect(!finalControllerA.hasQueuedWork)
        #expect(await vault.workoutCount() == 1)
        #expect(await vault.setCount() == 2)

        let recordedPushes = await vault.pushRequests
        #expect(recordedPushes.count == 2)
        #expect(recordedPushes[0].batchId == inFlightBatchID)
        #expect(recordedPushes[1].batchId == inFlightBatchID)
        #expect(recordedPushes[0].mutations.map(\.mutationId) == recordedPushes[1].mutations.map(\.mutationId))

        // Step 4: Phone B foregrounds and pulls -> gets exact workout, exact 2 sets (ZERO duplicates), and Cardio override!
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthB = HealthV5Store()
        let controllerB = TrainingSyncController(
            store: storeB,
            healthV5: healthB,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-b"),
            queueStore: pathsB.queueStore,
            now: { today }
        )
        #expect(await controllerB.syncNow(trigger: .foreground))
        #expect(storeB.activeDayPlanOverride == .cardio)
        let syncedSessionB = try #require(storeB.log.history.first { $0.id == loggedWorkoutID })
        #expect(syncedSessionB.completed.count == 2)
        #expect(Set(syncedSessionB.completed.compactMap(\.id)) == Set(loggedSetIDs))
    }

    @Test("First start uploads pre-existing local dayPlanOverride before first full pull (never clobbered by Vault)")
    func firstStartUploadsLocalStateBeforeFirstFullPull() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()

        // Create local state BEFORE any sync coordinator exists
        do {
            let offlineStore = makeConfiguredStore(file: paths.logFile, clock: { today })
            #expect(offlineStore.selectDayPlan(.cardio))
        }

        // Vault already has a conflicting `.rest` override from another device
        await vault.seedOverride(date: "2026-06-15", kind: .rest, deviceId: "android-pixel")

        // First-start while Vault is offline must abort BEFORE pulling
        await vault.setOffline(true)
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-18-pro"),
            queueStore: paths.queueStore,
            now: { today }
        )
        #expect(await controller.syncNow(trigger: .launch) == false)
        #expect(store.activeDayPlanOverride == .cardio)
        #expect(paths.queueStore.load().hasCompletedInitialSync == false)

        // Now connect -> push MUST execute strictly BEFORE pull -> conflict surfaces in HealthV5Store!
        await vault.setOffline(false)
        #expect(await controller.syncNow(trigger: .reconnect))

        let calls = await vault.callLog
        let firstPushIdx = try #require(calls.firstIndex(where: { $0.hasPrefix("push:iphone-18-pro") }))
        let firstPullIdx = try #require(calls.firstIndex(where: { $0.hasPrefix("pull:iphone-18-pro") }))
        #expect(firstPushIdx < firstPullIdx)

        // Explicit conflict surfaced instead of silently discarding local Cardio!
        #expect(healthV5.snapshot.hasConflictAlert)
        #expect(healthV5.snapshot.hasVaultSyncConflictAlert)
        #expect(healthV5.snapshot.openAlertCount == 1)
        let conflict = try #require(healthV5.snapshot.vaultSyncConflicts.first)
        #expect(conflict.entityType == "day_plan_override")
        #expect(conflict.acceptedValue == "rest")
        #expect(conflict.incomingValue == "cardio")
    }

    @Test("Dual-device concurrent conflict surfaces in VaultConflictInbox & HealthV5Store and resolves over v2 E2EE")
    func concurrentConflictSurfacesInHealthV5AndResolvesOverV2E2EE() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceAKey = E2EECrypto.generateKeypair()
        let deviceBKey = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)

        func makeE2EEClient(
            deviceId: String,
            deviceKey: X25519Identity
        ) -> (PairedReplicaVault, VaultConflictInbox) {
            let devicePubHex = E2EECrypto.hexEncode(deviceKey.publicKey.rawRepresentation)
            let creds = SyncCredentials(
                baseURL: URL(string: "https://vault.example")!,
                deviceId: deviceId,
                deviceToken: "tok-\(deviceId)",
                vaultPubkeyHex: vaultPubHex,
                devicePrivateKey: deviceKey
            )
            let transport: @Sendable (URLRequest) async throws -> (Data, URLResponse) = { request in
                let url = try #require(request.url)
                #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer tok-\(deviceId)")
                #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
                let ok = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!

                let plainResp: Data
                let canonicalPath = url.path
                let method = request.httpMethod ?? "GET"

                if method == "POST" && canonicalPath == "/api/v1/sync/training/push" {
                    let wireBody = try #require(request.httpBody)
                    let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: wireBody)
                    let plainReq = try E2EECrypto.openAuthenticated(
                        recipientPrivateKey: vaultKey,
                        expectedSenderPubkeyHex: devicePubHex,
                        method: "POST",
                        path: canonicalPath,
                        envelope: reqEnv
                    )
                    plainResp = try await vault.push(plainReq, deviceId: deviceId)
                } else if method == "GET" && canonicalPath == "/api/v1/sync/training/pull" {
                    let since = URLComponents(url: url, resolvingAgainstBaseURL: false)?
                        .queryItems?.first(where: { $0.name == "since_revision" })?.value
                        .flatMap(Int64.init) ?? 0
                    plainResp = try await vault.pull(sinceRevision: since, deviceId: deviceId)
                } else if method == "GET" && canonicalPath == "/api/v1/sync/conflicts" {
                    plainResp = try await vault.listOpenConflictsJSON()
                } else if method == "POST" && canonicalPath.hasPrefix("/api/v1/sync/conflicts/") && canonicalPath.hasSuffix("/resolve") {
                    let wireBody = try #require(request.httpBody)
                    let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: wireBody)
                    let plainReq = try E2EECrypto.openAuthenticated(
                        recipientPrivateKey: vaultKey,
                        expectedSenderPubkeyHex: devicePubHex,
                        method: "POST",
                        path: canonicalPath,
                        envelope: reqEnv
                    )
                    let decoded = try JSONDecoder().decode([String: String].self, from: plainReq)
                    let choice = try #require(decoded["choice"])
                    let cid = canonicalPath
                        .replacingOccurrences(of: "/api/v1/sync/conflicts/", with: "")
                        .replacingOccurrences(of: "/resolve", with: "")
                    plainResp = try await vault.resolveConflictJSON(conflictId: cid, choice: choice)
                } else {
                    throw ReplicaError.invalid
                }

                let respEnv = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: devicePubHex,
                    deviceId: deviceId,
                    method: method,
                    path: canonicalPath,
                    plaintext: plainResp
                )
                return (try JSONEncoder().encode(respEnv), ok)
            }
            return (
                PairedReplicaVault(credentials: creds, send: transport),
                VaultConflictInbox(credentials: creds, send: transport)
            )
        }

        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()
        let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthA = HealthV5Store()
        let healthB = HealthV5Store()
        let (vaultA, inboxA) = makeE2EEClient(deviceId: "iphone-18-pro", deviceKey: deviceAKey)
        let (vaultB, inboxB) = makeE2EEClient(deviceId: "iphone-duo", deviceKey: deviceBKey)

        let ctrlA = TrainingSyncController(store: storeA, healthV5: healthA, vault: vaultA, conflictInbox: inboxA, queueStore: pathsA.queueStore, now: { today }, localChangeDebounceNanoseconds: 5_000_000_000)
        let ctrlB = TrainingSyncController(store: storeB, healthV5: healthB, vault: vaultB, conflictInbox: inboxB, queueStore: pathsB.queueStore, now: { today }, localChangeDebounceNanoseconds: 5_000_000_000)

        // Initial clean sync on both devices
        #expect(await ctrlA.syncNow(trigger: .launch))
        #expect(await ctrlB.syncNow(trigger: .launch))

        // Take Vault offline and make concurrent edits on BOTH devices
        await vault.setOffline(true)
        #expect(storeA.selectDayPlan(.cardio))
        #expect(storeB.selectDayPlan(.rest))

        // Reconnect and sync both -> Vault opens conflict; BOTH HealthV5Stores surface it!
        await vault.setOffline(false)
        #expect(await ctrlA.syncNow(trigger: .foreground))
        #expect(await ctrlB.syncNow(trigger: .foreground))
        // Sync A once more to pick up the conflict created when B pushed
        #expect(await ctrlA.syncNow(trigger: .foreground))

        #expect(healthA.snapshot.hasConflictAlert)
        #expect(healthB.snapshot.hasConflictAlert)
        #expect(healthA.snapshot.vaultSyncConflicts.count == 1)
        #expect(healthB.snapshot.vaultSyncConflicts.count == 1)

        // Resolve conflict on Phone B choosing incoming (`rest`) over v2 E2EE
        let conflictB = try #require(healthB.snapshot.vaultSyncConflicts.first)
        #expect(await healthB.resolveVaultSyncConflict(conflictB, choice: .applyIncoming))

        // Foreground Phone A -> both converge to `.rest` with ZERO open conflicts!
        #expect(await ctrlA.syncNow(trigger: .foreground))
        #expect(storeA.activeDayPlanOverride == .rest)
        #expect(storeB.activeDayPlanOverride == .rest)
        #expect(healthA.snapshot.vaultSyncConflicts.isEmpty)
        #expect(healthB.snapshot.vaultSyncConflicts.isEmpty)
        #expect(!healthA.snapshot.hasConflictAlert)
        #expect(!healthB.snapshot.hasConflictAlert)

        // Clear override on Phone A -> sync -> deleted override stays deleted on BOTH phones!
        #expect(storeA.clearDayPlanOverride())
        #expect(await ctrlA.syncNow(trigger: .foreground))
        #expect(await ctrlB.syncNow(trigger: .foreground))
        #expect(storeA.activeDayPlanOverride == nil)
        #expect(storeB.activeDayPlanOverride == nil)
    }

    #if DEBUG
    @Test("Debug vault launch hook accepts loopback HTTP + E2EE keys and rejects remote plaintext HTTP")
    func debugVaultLaunchCredentialsPolicy() {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let vaultPub = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)
        let devicePriv = E2EECrypto.hexEncode(deviceKey.rawRepresentation)

        let loopbackCreds = VaultCredentialsStore.debugLaunchCredentials(environment: [
            "HEARTH_VAULT_URL": "http://127.0.0.1:8787",
            "HEARTH_VAULT_DEVICE_ID": "ios-sim-1",
            "HEARTH_VAULT_TOKEN": "tok-local-1",
            "HEARTH_VAULT_PUBKEY": vaultPub,
            "HEARTH_VAULT_PRIVKEY_HEX": devicePriv
        ])
        #expect(loopbackCreds != nil)
        #expect(loopbackCreds?.baseURL.absoluteString == "http://127.0.0.1:8787")
        #expect(loopbackCreds?.deviceId == "ios-sim-1")

        // Remote non-loopback HTTP MUST still be rejected even in DEBUG builds!
        let insecureRemote = VaultCredentialsStore.debugLaunchCredentials(environment: [
            "HEARTH_VAULT_URL": "http://example.com:8787",
            "HEARTH_VAULT_DEVICE_ID": "ios-sim-1",
            "HEARTH_VAULT_TOKEN": "tok-local-1",
            "HEARTH_VAULT_PUBKEY": vaultPub,
            "HEARTH_VAULT_PRIVKEY_HEX": devicePriv
        ])
        #expect(insecureRemote == nil)
    }
    #endif

    @Test("Offline Start -> failed in_flight_batch -> offline Sets + Finish -> reconnect produces 0 self-conflicts and completed workout")
    func offlineInFlightPromotionThenFollowUpEditProducesZeroSelfConflicts() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "ios-sim-1"),
            queueStore: paths.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )

        // Initial clean sync so base revision > 0
        #expect(await controller.syncNow(trigger: .launch))

        // Take Vault offline and start workout -> failed push promotes active workout to in_flight_batch!
        await vault.setOffline(true)
        store.start()
        let workoutID = try #require(store.log.active?.id)
        let workoutIDStr = workoutID.uuidString.lowercased()
        #expect(await controller.syncNow(trigger: .localChange) == false)

        let midOfflineDisk = paths.queueStore.load()
        #expect(midOfflineDisk.inFlightBatch?.mutations.contains { $0.entityKey == "workout:\(workoutIDStr)" } == true)

        // While STILL offline, log 2 sets & finish workout -> queues completed workout in pending_mutations!
        for idx in 0..<2 {
            let pos = try #require(store.log.active?.next)
            let load = max(pos.target.load, 45)
            #expect(store.save {
                try $0.record(pos, load: load, reps: pos.target.reps, effort: 2, at: today.addingTimeInterval(Double(idx + 1) * 60))
            })
        }
        store.end()

        let preKillDisk = paths.queueStore.load()
        #expect(preKillDisk.inFlightBatch != nil)
        #expect(preKillDisk.pendingMutations.contains { $0.entityKey == "workout:\(workoutIDStr)" })
        #expect(preKillDisk.pendingMutations.filter { $0.op.entityType == "set" }.count == 2)
        controller.stop()

        // Simulate force-kill + Vault reconnect + relaunch!
        await vault.setOffline(false)
        let relaunchedStore = makeConfiguredStore(file: paths.logFile, clock: { today })
        let relaunchedHealth = HealthV5Store()
        let relaunchedController = TrainingSyncController(
            store: relaunchedStore,
            healthV5: relaunchedHealth,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "ios-sim-1"),
            queueStore: paths.queueStore,
            now: { today }
        )

        #expect(await relaunchedController.syncNow(trigger: .launch))
        #expect(!relaunchedController.hasQueuedWork)
        #expect(await vault.openConflictList().isEmpty)
        #expect(relaunchedHealth.snapshot.vaultSyncConflicts.isEmpty)
        #expect(!relaunchedHealth.snapshot.hasConflictAlert)

        let syncedWorkout = try #require(await vault.workoutRecord(id: workoutIDStr))
        #expect(syncedWorkout.status == "completed")
        #expect(syncedWorkout.finishedAt != nil)
        #expect(await vault.setCount() == 2)
    }
}
