import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

/// In-memory simulation of Vault Schema v7 (`training_day_plan_overrides` + `tombstones`)
/// implementing the exact wire contract for `/api/v1/sync/training/push` and `/pull`.
private actor InMemoryTrainingSyncVault: TrainingSyncVault {
    struct LiveRow {
        let date: String
        let kind: DayPlanKind
        let sourcePlatform: String
        let sourceDeviceId: String
        let revision: Int64
        let updatedAt: String
    }

    struct Tombstone {
        let date: String
        let deletedRevision: Int64
        let deletedByDeviceId: String
        let preDeleteKind: DayPlanKind
        let deletedAt: String
    }

    private var currentRevision: Int64 = 0
    private var liveRows: [String: LiveRow] = [:]
    private var tombstones: [String: Tombstone] = [:]
    private(set) var recordedPushPayloads: [Data] = []
    private let defaultPlatform: String
    private let defaultDeviceId: String

    init(defaultPlatform: String = "ios", defaultDeviceId: String = "device-test") {
        self.defaultPlatform = defaultPlatform
        self.defaultDeviceId = defaultDeviceId
    }

    private var offline = false
    private var processedBatches: [String: Data] = [:]
    private(set) var recordedBatchIDs: [String] = []
    private(set) var recordedMutationIDs: [String] = []
    private(set) var callOrder: [String] = []

    func setOffline(_ value: Bool) { offline = value }

    func seedOverride(date: String, kind: DayPlanKind, deviceId: String = "other-device") {
        currentRevision += 1
        tombstones.removeValue(forKey: date)
        liveRows[date] = LiveRow(
            date: date,
            kind: kind,
            sourcePlatform: "android",
            sourceDeviceId: deviceId,
            revision: currentRevision,
            updatedAt: "2026-06-15T08:00:00Z"
        )
    }

    func trainingPush(_ payload: Data) async throws -> Data {
        callOrder.append("push")
        if offline { throw ReplicaError.unavailable }
        recordedPushPayloads.append(payload)
        let req = try JSONDecoder().decode(TrainingSyncPushRequest.self, from: payload)
        recordedBatchIDs.append(req.batchId)
        recordedMutationIDs.append(contentsOf: req.mutations.map(\.mutationId))
        if let cached = processedBatches[req.batchId] {
            var replay = try JSONDecoder().decode(TrainingSyncPushResponse.self, from: cached)
            replay = TrainingSyncPushResponse(
                batchId: replay.batchId,
                vaultRevision: replay.vaultRevision,
                idempotentReplay: true,
                outcomes: replay.outcomes
            )
            return try JSONEncoder().encode(replay)
        }
        var outcomes: [TrainingSyncMutationOutcome] = []

        for mutation in req.mutations {
            switch mutation.op {
            case .upsert(let date, let kind):
                guard DayPlanOverride.isValidDateKey(date) else { throw ReplicaError.invalid }
                if let tomb = tombstones[date], mutation.baseRevision < tomb.deletedRevision {
                    let status = (tomb.preDeleteKind == kind || !mutation.hasUserEdit)
                        ? "rejected_tombstone_no_op"
                        : "conflicted"
                    outcomes.append(
                        TrainingSyncMutationOutcome(
                            mutationId: mutation.mutationId,
                            entityType: "day_plan_override",
                            entityId: date,
                            status: status,
                            entityRevision: tomb.deletedRevision
                        )
                    )
                    continue
                }
                if let existing = liveRows[date], mutation.baseRevision < existing.revision, existing.kind != kind {
                    outcomes.append(
                        TrainingSyncMutationOutcome(
                            mutationId: mutation.mutationId,
                            entityType: "day_plan_override",
                            entityId: date,
                            status: "conflicted",
                            entityRevision: existing.revision
                        )
                    )
                    continue
                }
                currentRevision += 1
                tombstones.removeValue(forKey: date)
                liveRows[date] = LiveRow(
                    date: date,
                    kind: kind,
                    sourcePlatform: defaultPlatform,
                    sourceDeviceId: defaultDeviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt ?? "2026-06-15T14:00:00Z"
                )
                outcomes.append(
                    TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "applied",
                        entityRevision: currentRevision
                    )
                )

            case .delete(let date):
                guard DayPlanOverride.isValidDateKey(date) else { throw ReplicaError.invalid }
                guard let existing = liveRows.removeValue(forKey: date) else {
                    outcomes.append(
                        TrainingSyncMutationOutcome(
                            mutationId: mutation.mutationId,
                            entityType: "day_plan_override",
                            entityId: date,
                            status: "already_deleted",
                            entityRevision: tombstones[date]?.deletedRevision
                        )
                    )
                    continue
                }
                currentRevision += 1
                tombstones[date] = Tombstone(
                    date: date,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: defaultDeviceId,
                    preDeleteKind: existing.kind,
                    deletedAt: req.clientSentAt ?? "2026-06-15T14:05:00Z"
                )
                outcomes.append(
                    TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "deleted",
                        entityRevision: currentRevision
                    )
                )
            }
        }

        let response = TrainingSyncPushResponse(
            batchId: req.batchId,
            vaultRevision: currentRevision,
            idempotentReplay: false,
            outcomes: outcomes
        )
        let encoded = try JSONEncoder().encode(response)
        processedBatches[req.batchId] = encoded
        return encoded
    }

    func trainingPull(sinceRevision: Int64) async throws -> Data {
        callOrder.append("pull")
        if offline { throw ReplicaError.unavailable }
        guard sinceRevision >= 0, sinceRevision <= currentRevision else {
            throw ReplicaError.invalid
        }
        let overrides: [[String: Any]] = liveRows.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map { row in
                [
                    "date": row.date,
                    "kind": row.kind.rawValue,
                    "source_platform": row.sourcePlatform,
                    "source_device_id": row.sourceDeviceId,
                    "revision": row.revision,
                    "updated_at": row.updatedAt
                ]
            }

        let deleted: [[String: Any]] = tombstones.values
            .filter { $0.deletedRevision > sinceRevision }
            .sorted { $0.deletedRevision < $1.deletedRevision }
            .map { tomb in
                [
                    "entity_type": "day_plan_override",
                    "entity_id": tomb.date,
                    "deleted_revision": tomb.deletedRevision,
                    "deleted_by_device_id": tomb.deletedByDeviceId,
                    "pre_delete_snapshot": [
                        "date": tomb.date,
                        "kind": tomb.preDeleteKind.rawValue
                    ],
                    "deleted_at": tomb.deletedAt
                ]
            }

        let envelope: [String: Any] = [
            "current_revision": currentRevision,
            "since_revision": sinceRevision,
            "workouts": [],
            "sets": [],
            "routines": [],
            "gyms": [],
            "preferences": [],
            "reviews": [],
            "day_plan_overrides": overrides,
            "triage_decisions": [],
            "tombstones": deleted
        ]
        return try JSONSerialization.data(withJSONObject: envelope, options: .sortedKeys)
    }
}

private actor InMemoryReplicaStore: ReplicaStore {
    var version: ReplicaVersion?

    func read(vaultID: UUID) async throws -> ReplicaVersion? {
        version
    }

    func save(_ snapshot: ReplicaSnapshot, matching tag: String?) async throws {
        guard version?.tag == tag else { throw ReplicaError.changed }
        version = ReplicaVersion(snapshot: snapshot, tag: UUID().uuidString)
    }
}

@MainActor
struct DayPlanOverrideSyncTests {
    private static func fixedDate(year: Int = 2026, month: Int = 6, day: Int = 15, hour: Int = 9) -> Date {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone.current
        return calendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour))!
    }

    private func makeStore(clock: @escaping () -> Date) -> (WorkoutStore, LocalLog) {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("day-plan-sync-\(UUID().uuidString).json")
        let logFile = LocalLog(url: url)
        let store = WorkoutStore(file: logFile, now: clock)
        var setup = TrainingSetup(log: store.log)
        setup.days = 3
        setup.goal = .balanced
        setup.minutes = 45
        setup.gym = Gym(name: "Home Gym", equipment: Set(Equipment.allCases), unit: .lb)
        _ = store.finishSetup(setup)
        return (store, logFile)
    }

    @Test("Two-device round-trip: Cardio -> Rest -> Clear (strength split) -> Re-set Cardio")
    func twoDeviceRoundTripCardioRestClearAndReset() async throws {
        let today = Self.fixedDate(year: 2026, month: 6, day: 15, hour: 9)
        let vault = InMemoryTrainingSyncVault()

        let (storeA, fileA) = makeStore(clock: { today })
        let (storeB, fileB) = makeStore(clock: { today })
        let coordA = DayPlanOverrideSyncCoordinator(store: storeA, vault: vault, now: { today })
        let coordB = DayPlanOverrideSyncCoordinator(store: storeB, vault: vault, now: { today })

        // 1. Device A sets Cardio -> pushes to Vault -> Device B pulls and gets Cardio
        #expect(storeA.selectDayPlan(.cardio))
        #expect(storeA.activeDayPlanOverride == .cardio)
        #expect(coordA.pendingChanges == [.upsert(DayPlanOverride(date: "2026-06-15", kind: .cardio))])

        #expect(try await coordA.sync() == 1)
        #expect(coordA.pendingChanges.isEmpty)

        #expect(try await coordB.sync() == 1)
        #expect(storeB.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))
        #expect(storeB.activeDayPlanOverride == .cardio)
        #expect(coordB.pendingChanges.isEmpty)
        #expect(try fileB.load().dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))

        // 2. Device B switches to Rest -> pushes to Vault -> Device A pulls and gets Rest
        #expect(storeB.selectDayPlan(.rest))
        #expect(storeB.activeDayPlanOverride == .rest)
        #expect(try await coordB.sync() == 2)

        #expect(try await coordA.sync() == 2)
        #expect(storeA.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .rest))
        #expect(storeA.activeDayPlanOverride == .rest)
        #expect(coordA.pendingChanges.isEmpty)
        #expect(try fileA.load().dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .rest))

        // 3. Device A clears override by switching back to a strength split -> Device B pulls cleared state
        storeA.switchTo(.push)
        #expect(storeA.log.dayPlanOverride == nil)
        #expect(storeA.activeDayPlanOverride == nil)
        #expect(coordA.pendingChanges == [.clear(date: "2026-06-15")])

        #expect(try await coordA.sync() == 3)
        #expect(try await coordB.sync() == 3)
        #expect(storeB.log.dayPlanOverride == nil)
        #expect(storeB.activeDayPlanOverride == nil)
        #expect(try fileB.load().dayPlanOverride == nil)

        // 4. Device B re-sets Cardio after observing the clear (base_revision == 3 >= deleted_revision 3)
        #expect(storeB.selectDayPlan(.cardio))
        #expect(try await coordB.sync() == 4)
        #expect(try await coordA.sync() == 4)
        #expect(storeA.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))
        #expect(storeA.activeDayPlanOverride == .cardio)
    }

    @Test("Wire JSON matches Vault Schema v7 & Android contract and isolates cross-day overrides")
    func crossPlatformWireJsonParityWithVaultAndAndroid() async throws {
        let today = Self.fixedDate(year: 2026, month: 6, day: 15, hour: 10)
        let vault = InMemoryTrainingSyncVault()
        let (store, _) = makeStore(clock: { today })
        let coordinator = DayPlanOverrideSyncCoordinator(store: store, vault: vault, now: { today })

        // Verify exact upsert push wire JSON
        #expect(store.selectDayPlan(.cardio))
        _ = try await coordinator.pushPendingChanges()

        // Verify exact delete push wire JSON
        #expect(store.clearDayPlanOverride())
        _ = try await coordinator.pushPendingChanges()

        let pushes = await vault.recordedPushPayloads
        #expect(pushes.count == 2)

        let upsertObj = try #require(try JSONSerialization.jsonObject(with: pushes[0]) as? [String: Any])
        let upsertMutations = try #require(upsertObj["mutations"] as? [[String: Any]])
        let upsertOp = try #require(upsertMutations.first?["op"] as? [String: Any])
        #expect(upsertMutations.first?["base_revision"] as? Int64 == 0)
        #expect(upsertMutations.first?["has_user_edit"] as? Bool == true)
        #expect(upsertOp["kind"] as? String == "upsert_day_plan_override")
        #expect(upsertOp["date"] as? String == "2026-06-15")
        #expect(upsertOp["day_plan_kind"] as? String == "cardio")

        let deleteObj = try #require(try JSONSerialization.jsonObject(with: pushes[1]) as? [String: Any])
        let deleteMutations = try #require(deleteObj["mutations"] as? [[String: Any]])
        let deleteOp = try #require(deleteMutations.first?["op"] as? [String: Any])
        #expect(deleteMutations.first?["base_revision"] as? Int64 == 1)
        #expect(deleteOp["kind"] as? String == "delete_day_plan_override")
        #expect(deleteOp["date"] as? String == "2026-06-15")
        #expect(deleteOp["day_plan_kind"] == nil)

        // Parse verbatim Vault/Android pull payload containing another day + today
        let androidPullJSON = """
        {
          "current_revision": 5,
          "since_revision": 0,
          "workouts": [],
          "sets": [],
          "routines": [],
          "gyms": [],
          "preferences": [],
          "reviews": [],
          "day_plan_overrides": [
            {
              "date": "2026-06-14",
              "kind": "rest",
              "source_platform": "android",
              "source_device_id": "pixel-9",
              "revision": 4,
              "updated_at": "2026-06-14T18:00:00Z"
            },
            {
              "date": "2026-06-15",
              "kind": "cardio",
              "source_platform": "android",
              "source_device_id": "pixel-9",
              "revision": 5,
              "updated_at": "2026-06-15T14:00:00Z"
            }
          ],
          "triage_decisions": [],
          "tombstones": []
        }
        """
        let (deviceB, _) = makeStore(clock: { today })
        let rev = try deviceB.applySyncedDayPlanPull(data: Data(androidPullJSON.utf8))
        #expect(rev == 5)
        #expect(deviceB.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))
        #expect(deviceB.activeDayPlanOverride == .cardio)

        // Applying a pull that ONLY modifies yesterday/tomorrow must NOT clobber today's override
        let otherDayPullJSON = """
        {
          "current_revision": 6,
          "since_revision": 5,
          "day_plan_overrides": [
            {
              "date": "2026-06-16",
              "kind": "rest",
              "source_platform": "android",
              "source_device_id": "pixel-9",
              "revision": 6,
              "updated_at": "2026-06-15T15:00:00Z"
            }
          ],
          "tombstones": [
            {
              "entity_type": "day_plan_override",
              "entity_id": "2026-06-14",
              "deleted_revision": 6,
              "deleted_by_device_id": "pixel-9",
              "pre_delete_snapshot": { "date": "2026-06-14", "kind": "rest" },
              "deleted_at": "2026-06-15T15:00:00Z"
            }
          ]
        }
        """
        #expect(try deviceB.applySyncedDayPlanPull(data: Data(otherDayPullJSON.utf8)) == 6)
        #expect(deviceB.log.dayPlanOverride == DayPlanOverride(date: "2026-06-15", kind: .cardio))

        // Applying a tombstone for today clears today's override
        let clearTodayPullJSON = """
        {
          "current_revision": 7,
          "since_revision": 6,
          "day_plan_overrides": [],
          "tombstones": [
            {
              "entity_type": "day_plan_override",
              "entity_id": "2026-06-15",
              "deleted_revision": 7,
              "deleted_by_device_id": "pixel-9",
              "pre_delete_snapshot": { "date": "2026-06-15", "kind": "cardio" },
              "deleted_at": "2026-06-15T16:00:00Z"
            }
          ]
        }
        """
        #expect(try deviceB.applySyncedDayPlanPull(data: Data(clearTodayPullJSON.utf8)) == 7)
        #expect(deviceB.log.dayPlanOverride == nil)
        #expect(deviceB.activeDayPlanOverride == nil)
    }

    @Test("PairedReplicaVault seals training push and opens training pull over authenticated v2 E2EE")
    func pairedReplicaVaultPushAndPullUseAuthenticatedV2E2EE() async throws {
        let deviceKey = E2EECrypto.generateKeypair()
        let vaultKey = E2EECrypto.generateKeypair()
        let devicePubHex = E2EECrypto.hexEncode(deviceKey.publicKey.rawRepresentation)
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)
        let backingVault = InMemoryTrainingSyncVault()

        let credentials = SyncCredentials(
            baseURL: URL(string: "https://vault.example")!,
            deviceId: "ios-duo-1",
            deviceToken: "dev-token-123",
            vaultPubkeyHex: vaultPubHex,
            devicePrivateKey: deviceKey
        )

        let pairedVault = PairedReplicaVault(credentials: credentials) { request in
            let url = try #require(request.url)
            #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer dev-token-123")
            #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
            let ok = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!

            if request.httpMethod == "POST" {
                #expect(url.path == "/api/v1/sync/training/push")
                #expect(request.value(forHTTPHeaderField: "Content-Type") == "application/vnd.pulsebridge.e2ee+json")
                let wireBody = try #require(request.httpBody)
                let wireText = String(decoding: wireBody, as: UTF8.self)
                #expect(!wireText.contains("upsert_day_plan_override"))
                #expect(!wireText.contains("cardio"))

                let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: wireBody)
                let plainReq = try E2EECrypto.openAuthenticated(
                    recipientPrivateKey: vaultKey,
                    expectedSenderPubkeyHex: devicePubHex,
                    method: "POST",
                    path: "/api/v1/sync/training/push",
                    envelope: reqEnv
                )
                let plainResp = try await backingVault.trainingPush(plainReq)
                let respEnv = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: devicePubHex,
                    deviceId: "ios-duo-1",
                    method: "POST",
                    path: "/api/v1/sync/training/push",
                    plaintext: plainResp
                )
                return (try JSONEncoder().encode(respEnv), ok)
            } else {
                #expect(url.path == "/api/v1/sync/training/pull")
                let since = URLComponents(url: url, resolvingAgainstBaseURL: false)?
                    .queryItems?.first(where: { $0.name == "since_revision" })?.value
                    .flatMap(Int64.init) ?? 0
                let plainResp = try await backingVault.trainingPull(sinceRevision: since)
                let respEnv = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: devicePubHex,
                    deviceId: "ios-duo-1",
                    method: "GET",
                    path: "/api/v1/sync/training/pull",
                    plaintext: plainResp
                )
                return (try JSONEncoder().encode(respEnv), ok)
            }
        }

        let today = Self.fixedDate(year: 2026, month: 6, day: 15, hour: 11)
        let (storeA, _) = makeStore(clock: { today })
        let (storeB, _) = makeStore(clock: { today })
        let coordA = DayPlanOverrideSyncCoordinator(store: storeA, vault: pairedVault, now: { today })
        let coordB = DayPlanOverrideSyncCoordinator(store: storeB, vault: pairedVault, now: { today })

        #expect(storeA.selectDayPlan(.cardio))
        #expect(try await coordA.sync() == 1)
        #expect(try await coordB.sync() == 1)
        #expect(storeB.activeDayPlanOverride == .cardio)
    }

    @Test("PrivateReplica tracks Schema v7 day_plan_overrides collection and day_plan_override tombstones")
    func privateReplicaTracksSchemaV7DayPlanOverridesAndTombstones() async throws {
        let vaultID = UUID()
        let cloud = InMemoryReplicaStore()
        let vault = InMemoryTrainingSyncVault()
        let replica = PrivateReplica(vaultID: vaultID, vault: vault, store: cloud, enabled: true)

        let today = Self.fixedDate(year: 2026, month: 6, day: 15, hour: 12)
        let (store, _) = makeStore(clock: { today })
        let coordinator = DayPlanOverrideSyncCoordinator(store: store, vault: vault, now: { today })

        // Push Cardio -> PrivateReplica pulls Schema v7 day_plan_overrides row
        #expect(store.selectDayPlan(.cardio))
        _ = try await coordinator.pushPendingChanges()
        #expect(await replica.refresh() == .current(1))

        let key = ReplicaSnapshot.Key(kind: .dayPlanOverride, id: "2026-06-15")
        let row1 = try #require(await replica.cached(atLeast: 1)?.rows[key])
        #expect(row1.revision == 1)
        let payload1 = try #require(row1.payload)
        let decoded1 = try JSONDecoder().decode(DayPlanOverride.self, from: payload1)
        #expect(decoded1 == DayPlanOverride(date: "2026-06-15", kind: .cardio))

        // Clear override -> PrivateReplica records durable tombstone (payload == nil)
        #expect(store.clearDayPlanOverride())
        _ = try await coordinator.pushPendingChanges()
        #expect(await replica.refresh() == .current(2))

        let row2 = try #require(await replica.cached(atLeast: 2)?.rows[key])
        #expect(row2.revision == 2)
        #expect(row2.payload == nil)
    }

    @Test("DayPlanOverrideSyncCoordinator persists pending mutations on disk across simulated kill with stable mutation_id")
    func diskQueueSurvivesKillWithStableMutationID() async throws {
        let today = Self.fixedDate(year: 2026, month: 6, day: 15, hour: 13)
        let vault = InMemoryTrainingSyncVault()
        await vault.setOffline(true)

        let (storeA, fileA) = makeStore(clock: { today })
        let queueURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("day-plan-queue-\(UUID().uuidString).json")
        let queueStore = TrainingSyncQueueStore(url: queueURL)

        let mutationIDBeforeKill: String
        do {
            let coordA = DayPlanOverrideSyncCoordinator(
                store: storeA,
                vault: vault,
                queueStore: queueStore,
                now: { today }
            )
            #expect(storeA.selectDayPlan(.cardio))
            #expect(coordA.pendingChanges == [.upsert(DayPlanOverride(date: "2026-06-15", kind: .cardio))])
            mutationIDBeforeKill = try #require(coordA.pendingMutationIDs.first)
            // Offline sync fails -> queue stays on disk!
            do {
                _ = try await coordA.sync()
                Issue.record("Expected offline failure")
            } catch {}
        }

        // Verify persisted queue on disk before relaunch
        let diskState = try queueStore.load()
        #expect(diskState.inFlightBatch?.mutations.first?.mutationId == mutationIDBeforeKill)

        // Relaunch store + coordinator from disk after reconnect
        await vault.setOffline(false)
        let relaunchedStore = WorkoutStore(file: fileA, now: { today })
        let relaunchedCoord = DayPlanOverrideSyncCoordinator(
            store: relaunchedStore,
            vault: vault,
            queueStore: queueStore,
            now: { today }
        )
        #expect(try await relaunchedCoord.sync() == 1)
        #expect(relaunchedCoord.pendingChanges.isEmpty)
        #expect(relaunchedCoord.hasCompletedInitialSync)
        #expect(await vault.recordedMutationIDs == [mutationIDBeforeKill])
    }

    @Test("First-start DayPlanOverrideSyncCoordinator uploads local override before first full pull")
    func firstStartUploadsLocalOverrideBeforeFirstPull() async throws {
        let today = Self.fixedDate(year: 2026, month: 6, day: 15, hour: 14)
        let vault = InMemoryTrainingSyncVault()

        // Create local override BEFORE coordinator ever exists
        let (store, file) = makeStore(clock: { today })
        #expect(store.selectDayPlan(.cardio))

        let queueStore = TrainingSyncQueueStore(
            url: FileManager.default.temporaryDirectory
                .appendingPathComponent("first-start-queue-\(UUID().uuidString).json")
        )
        let freshStore = WorkoutStore(file: file, now: { today })
        let coordinator = DayPlanOverrideSyncCoordinator(
            store: freshStore,
            vault: vault,
            queueStore: queueStore,
            now: { today }
        )

        // First sync pushes local Cardio BEFORE pulling revision 0
        #expect(try await coordinator.sync() == 1)
        #expect(await vault.callOrder == ["push", "pull"])
        #expect(freshStore.activeDayPlanOverride == .cardio)
        #expect(coordinator.hasCompletedInitialSync)

        // Another device pulling from Vault now sees Cardio!
        let (storeB, _) = makeStore(clock: { today })
        let coordB = DayPlanOverrideSyncCoordinator(store: storeB, vault: vault, now: { today })
        #expect(try await coordB.sync() == 1)
        #expect(storeB.activeDayPlanOverride == .cardio)
    }
}
