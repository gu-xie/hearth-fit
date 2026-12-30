import CryptoKit
import Foundation
import SQLite3
import XCTest
@testable import PulseBridgeKit

final class PulseBridgeKitTests: XCTestCase {
    func testE2EEEnvelopeRoundtripAndPathBinding() throws {
        let vaultKP = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKP.publicKey.rawRepresentation)
        let plaintext = Data("{\"steps\":11420,\"workout\":\"Morning Sprint\"}".utf8)

        let env = try E2EECrypto.seal(
            recipientPubkeyHex: vaultPubHex,
            deviceId: "iphone_duo",
            method: "POST",
            path: "/api/v1/sync/push",
            plaintext: plaintext
        )

        let opened = try E2EECrypto.open(
            recipientPrivateKey: vaultKP,
            method: "POST",
            path: "/api/v1/sync/push",
            envelope: env
        )
        XCTAssertEqual(opened, plaintext)

        // Wrong path must fail AEAD authentication
        XCTAssertThrowsError(
            try E2EECrypto.open(
                recipientPrivateKey: vaultKP,
                method: "POST",
                path: "/api/v1/sync/ack",
                envelope: env
            )
        )
    }

    func testDurableSQLiteQueuePreservesBatchesCursorAndHearthFitUUID() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let dbPath = dir.appendingPathComponent("ios_queue.sqlite").path

        let batch = PushBatchRequest(
            batchId: "ios-batch-1",
            pushedAt: "2026-12-30T14:00:00Z",
            activitySamples: [
                PushActivitySample(
                    originRecordId: "hk-1",
                    deviceId: "apple_watch_ultra_3",
                    metricType: "steps",
                    startTime: "2026-12-30T13:12:00Z",
                    endTime: "2026-12-30T13:54:15Z",
                    intValue: 6140
                )
            ]
        )

        do {
            let q = try DurableSyncQueue(path: dbPath)
            try q.enqueueBatch(batch)
            try q.setLastAppliedSeq(42)
            try q.saveMirrorComponent(
                targetId: "tgt_strength_1",
                componentKind: "workout",
                hkUUID: "8F1B9D62-1111-4444-8888-AABBCCDDEEFF",
                revision: 1
            )
        }

        // Re-open after simulated app termination: all state must persist intact
        let q2 = try DurableSyncQueue(path: dbPath)
        let pending = try q2.pendingBatches()
        XCTAssertEqual(pending.count, 1)
        XCTAssertEqual(pending[0].batchId, "ios-batch-1")
        XCTAssertEqual(try q2.lastAppliedSeq(), 42)
        XCTAssertEqual(
            try q2.lookupMirrorUUID(targetId: "tgt_strength_1", componentKind: "workout"),
            "8F1B9D62-1111-4444-8888-AABBCCDDEEFF"
        )
        try q2.removeBatch(batchId: "ios-batch-1")
        XCTAssertTrue(try q2.pendingBatches().isEmpty)

        // SQLite read errors (injected SQLITE_INTERRUPT) MUST throw instead of returning nil / []!
        XCTAssertEqual(try q2.listMirrorComponents(targetId: "tgt_strength_1").count, 1)
        sqlite3_progress_handler(q2.rawHandleForTesting, 1, { _ in 1 }, nil)
        XCTAssertThrowsError(try q2.lookupMirrorUUID(targetId: "tgt_strength_1", componentKind: "workout"))
        XCTAssertThrowsError(try q2.listMirrorComponents(targetId: "tgt_strength_1"))
        sqlite3_progress_handler(q2.rawHandleForTesting, 0, nil, nil)
        XCTAssertEqual(
            try q2.lookupMirrorUUID(targetId: "tgt_strength_1", componentKind: "workout"),
            "8F1B9D62-1111-4444-8888-AABBCCDDEEFF"
        )
        XCTAssertEqual(try q2.listMirrorComponents(targetId: "tgt_strength_1").count, 1)
    }

    func testPairingStateMachineBlocksStaleCompletionAfterExpiryOrMismatch() {
        var sm = PairingStateMachine()
        sm.enterCode()
        guard let token = sm.beginExchange() else {
            return XCTFail("Expected exchange token")
        }
        // Code expires while exchange is in flight
        sm.markExpired()
        XCTAssertFalse(sm.completeExchange(generation: token))
        XCTAssertEqual(sm.phase, .expired)

        // Mismatch while exchange is in flight
        sm.enterCode()
        guard let token2 = sm.beginExchange() else {
            return XCTFail("Expected second exchange token")
        }
        sm.markFingerprintMismatch()
        XCTAssertFalse(sm.completeExchange(generation: token2))
        XCTAssertEqual(sm.phase, .fingerprintMismatch)

        // Valid completion succeeds
        sm.enterCode()
        guard let token3 = sm.beginExchange() else {
            return XCTFail("Expected third exchange token")
        }
        XCTAssertTrue(sm.completeExchange(generation: token3))
        XCTAssertEqual(sm.phase, .paired)
    }

    func testHearthFitStrengthSubtypes() {
        XCTAssertEqual(
            HearthFitActivityMapper.canonicalStrengthSubtype(for: "EXERCISE_TYPE_WEIGHTLIFTING"),
            "strength_traditional"
        )
        XCTAssertTrue(HearthFitActivityMapper.isHearthFitLinkedSubtype("strength_traditional"))
        XCTAssertTrue(HearthFitActivityMapper.isHearthFitLinkedSubtype("strength_functional"))
        XCTAssertTrue(HearthFitActivityMapper.isHearthFitLinkedSubtype("strength_core"))
        XCTAssertFalse(HearthFitActivityMapper.isHearthFitLinkedSubtype("running"))
    }

    func testLiveSwiftToRustVaultE2EEInteropWhenConfigured() async throws {
        guard let urlStr = ProcessInfo.processInfo.environment["PULSEBRIDGE_VAULT_URL"],
              let baseURL = URL(string: urlStr)
        else {
            return
        }
        let ownerToken = ProcessInfo.processInfo.environment["PULSEBRIDGE_OWNER_TOKEN"] ?? ""

        var initReq = URLRequest(url: baseURL.appendingPathComponent("/api/v1/devices/pair/init"))
        initReq.httpMethod = "POST"
        initReq.setValue("application/json", forHTTPHeaderField: "Content-Type")
        initReq.setValue("Bearer \(ownerToken)", forHTTPHeaderField: "Authorization")
        initReq.httpBody = Data("{}".utf8)
        let (initData, _) = try await URLSession.shared.data(for: initReq)
        let initObj = try JSONSerialization.jsonObject(with: initData) as! [String: Any]
        let pairingCode = initObj["code"] as! String
        let expectedVaultPub = initObj["vault_pubkey_x25519"] as! String

        let client = SyncClient()
        let phoneKP = E2EECrypto.generateKeypair()
        let wrongPub = String(repeating: "ff", count: 32)
        do {
            _ = try await client.pairComplete(
                baseURL: baseURL,
                pairingCode: pairingCode,
                expectedVaultPubkeyHex: wrongPub,
                deviceId: "iphone_swift_mismatch",
                displayName: "Mismatch Test",
                watchName: nil,
                devicePrivateKey: phoneKP
            )
            XCTFail("Expected vaultPubkeyMismatch for tampered Vault public key")
        } catch let err as SyncClientError {
            XCTAssertEqual(err, .vaultPubkeyMismatch)
        }

        let (initData2, _) = try await URLSession.shared.data(for: initReq)
        let initObj2 = try JSONSerialization.jsonObject(with: initData2) as! [String: Any]
        let pairingCode2 = initObj2["code"] as! String
        let paired = try await client.pairComplete(
            baseURL: baseURL,
            pairingCode: pairingCode2,
            expectedVaultPubkeyHex: expectedVaultPub,
            deviceId: "iphone_swift_interop",
            displayName: "iPhone Duo Swift Test",
            watchName: "Apple Watch Ultra 3",
            devicePrivateKey: phoneKP
        )

        let creds = SyncCredentials(
            baseURL: baseURL,
            deviceId: paired.deviceId,
            deviceToken: paired.deviceToken,
            vaultPubkeyHex: paired.vaultPubkeyX25519,
            devicePrivateKey: phoneKP
        )
        let batch = PushBatchRequest(
            batchId: "swift-rust-interop-1",
            pushedAt: "2026-12-30T15:00:00Z",
            workouts: [
                PushWorkout(
                    originRecordId: "hk-swift-interop-1",
                    deviceId: "apple_watch_ultra_3",
                    rawActivityType: "running",
                    title: "Swift-Rust E2EE v2 Interop Run",
                    startTime: "2026-12-30T15:00:00Z",
                    endTime: "2026-12-30T15:25:00Z",
                    elapsedDurationSec: 1500,
                    activeDurationSec: 1500,
                    reportedDistanceM: 4800,
                    activeCaloriesKcal: 340
                )
            ]
        )
        let decryptedResp = try await client.pushBatch(credentials: creds, batch: batch)
        let respObj = try JSONSerialization.jsonObject(with: decryptedResp) as! [String: Any]
        XCTAssertEqual(respObj["accepted_workouts"] as? Int, 1)

        let pulled = try await client.pullTargets(credentials: creds, afterSeq: 0)
        XCTAssertTrue(pulled.operations.isEmpty)
        XCTAssertFalse(pulled.hasMore)
    }

    func testReadOnlyCutoverBlocksQueuedUpsertsAndRetractionsWithZeroHealthKitWritesAndPreservesMirrors() async throws {
        actor SpyHealthKitSyncStore: HealthKitSyncStore {
            private(set) var workoutWrites = 0
            private(set) var routeWrites = 0
            private(set) var intervalWrites = 0
            private(set) var singleDeletes = 0
            private(set) var bulkDeletes = 0
            private(set) var readLookups = 0

            var totalMutations: Int {
                workoutWrites + routeWrites + intervalWrites + singleDeletes + bulkDeletes
            }

            nonisolated func supportsComponentKind(_ kind: String) -> Bool {
                ["workout", "route", "steps", "distance", "active_energy", "heart_rate"].contains(kind)
            }

            func materializeWorkout(
                start _: Date, end _: Date, activeCaloriesKcal _: Double?, distanceMeters _: Double?,
                syncIdentifier _: String, syncVersion _: Int
            ) async throws -> WorkoutMaterializationUUIDs {
                workoutWrites += 1
                throw ReadOnlyCutoverError.outboundHealthWritesDisabled
            }

            func attachRoute(
                parentWorkoutUUID _: UUID, locations _: [RouteLocationPoint],
                routeSyncIdentifier _: String, routeRevision _: Int
            ) async throws -> UUID {
                routeWrites += 1
                throw ReadOnlyCutoverError.outboundHealthWritesDisabled
            }

            func materializeInterval(
                componentKind _: String, value _: Double, start _: Date, end _: Date,
                syncIdentifier _: String, syncVersion _: Int
            ) async throws -> UUID {
                intervalWrites += 1
                throw ReadOnlyCutoverError.outboundHealthWritesDisabled
            }

            func deleteObject(uuid _: UUID, componentKind _: String) async throws {
                singleDeletes += 1
                throw ReadOnlyCutoverError.outboundHealthWritesDisabled
            }

            func findObjectInfos(syncIdentifier _: String, componentKind _: String) async throws -> [MirroredObjectInfo] {
                readLookups += 1
                return []
            }

            func deleteObjects(syncIdentifier _: String, componentKind _: String, excludingUUID _: UUID?) async throws {
                bulkDeletes += 1
                throw ReadOnlyCutoverError.outboundHealthWritesDisabled
            }
        }

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let queue = try DurableSyncQueue(path: dir.appendingPathComponent("readonly_cutover.sqlite").path)

        let preservedWorkoutUUID = "8F1B9D62-1111-4444-8888-AABBCCDDEEFF"
        let preservedRouteUUID = "9A2C8E73-2222-4444-8888-112233445566"

        try queue.saveMirrorComponentWithSyncMapping(
            targetId: "tgt_workout_legacy",
            componentKind: "workout",
            syncIdentifier: "pb:w:w1:workout",
            hkUUID: preservedWorkoutUUID,
            revision: 1
        )
        try queue.recordJournalUUID(
            targetId: "tgt_workout_legacy",
            componentKind: "workout",
            syncIdentifier: "pb:w:w1:workout",
            hkUUID: preservedWorkoutUUID,
            revision: 1
        )
        try queue.saveMirrorComponent(
            targetId: "tgt_route_legacy",
            componentKind: "route",
            hkUUID: preservedRouteUUID,
            revision: 1
        )

        let legacyOperations: [OutboxItem] = [
            OutboxItem(
                seq: 10,
                targetId: "tgt_workout_new",
                opKind: "upsert",
                entityType: "workout",
                canonicalId: "w2",
                desiredRevision: 1,
                payload: .object([
                    "start_time": .string("2026-12-30T10:00:00Z"),
                    "end_time": .string("2026-12-30T10:30:00Z"),
                    "active_calories_kcal": .number(250),
                ]),
                components: [
                    OutboxComponentSpec(
                        componentKind: "workout",
                        syncIdentifier: "pb:w:w2:workout",
                        destinationRecordType: "HKWorkout",
                        destinationLocalId: nil,
                        desiredRevision: 1
                    )
                ]
            ),
            OutboxItem(
                seq: 11,
                targetId: "tgt_route_legacy",
                opKind: "upsert",
                entityType: "route",
                canonicalId: "w1",
                desiredRevision: 2,
                payload: .object([
                    "parent_workout_sync_id": .string("pb:w:w1:workout"),
                    "route_revision": .number(2),
                    "gps_points": .array([
                        .object(["offset_sec": .number(0), "lat": .number(41.88), "lon": .number(-87.63), "alt_m": .number(180)])
                    ]),
                ]),
                components: [
                    OutboxComponentSpec(
                        componentKind: "route",
                        syncIdentifier: "pb:w:w1:route",
                        destinationRecordType: "HKWorkoutRoute",
                        destinationLocalId: preservedRouteUUID,
                        desiredRevision: 2
                    )
                ]
            ),
            OutboxItem(
                seq: 12,
                targetId: "tgt_interval_steps",
                opKind: "upsert",
                entityType: "interval",
                canonicalId: "iv:steps:1:2",
                desiredRevision: 1,
                payload: .object([
                    "start_time": .string("2026-12-30T11:00:00Z"),
                    "end_time": .string("2026-12-30T11:10:00Z"),
                    "int_value": .number(450),
                ]),
                components: [
                    OutboxComponentSpec(
                        componentKind: "steps",
                        syncIdentifier: "pb:iv:ios:steps:1:2",
                        destinationRecordType: "steps",
                        destinationLocalId: nil,
                        desiredRevision: 1
                    )
                ]
            ),
            OutboxItem(
                seq: 13,
                targetId: "tgt_workout_legacy",
                opKind: "retract",
                entityType: "workout",
                canonicalId: "w1",
                desiredRevision: 2,
                payload: .object(["reason": .string("legacy_retract")]),
                components: [
                    OutboxComponentSpec(
                        componentKind: "workout",
                        syncIdentifier: "pb:w:w1:workout",
                        destinationRecordType: "HKWorkout",
                        destinationLocalId: preservedWorkoutUUID,
                        desiredRevision: 2
                    )
                ]
            ),
            OutboxItem(
                seq: 14,
                targetId: "tgt_route_legacy",
                opKind: "retract",
                entityType: "route",
                canonicalId: "w1",
                desiredRevision: 3,
                payload: .object(["reason": .string("legacy_retract")]),
                components: []
            ),
        ]

        XCTAssertTrue(OutboxSyncExecutor.outboundHealthWritesDisabled)

        let spy = SpyHealthKitSyncStore()
        let result = await OutboxSyncExecutor.apply(
            operations: legacyOperations,
            store: spy,
            queue: queue
        )

        XCTAssertTrue(result.allApplied)
        XCTAssertTrue(result.acks.isEmpty)
        XCTAssertEqual(result.blockedOperations, legacyOperations.count)
        let workoutWrites = await spy.workoutWrites
        let routeWrites = await spy.routeWrites
        let intervalWrites = await spy.intervalWrites
        let singleDeletes = await spy.singleDeletes
        let bulkDeletes = await spy.bulkDeletes
        let totalMutations = await spy.totalMutations
        XCTAssertEqual(workoutWrites, 0)
        XCTAssertEqual(routeWrites, 0)
        XCTAssertEqual(intervalWrites, 0)
        XCTAssertEqual(singleDeletes, 0)
        XCTAssertEqual(bulkDeletes, 0)
        XCTAssertEqual(totalMutations, 0)

        // All existing DurableSyncQueue mirror mappings must remain completely untouched!
        XCTAssertEqual(
            try queue.lookupMirrorUUID(targetId: "tgt_workout_legacy", componentKind: "workout"),
            preservedWorkoutUUID
        )
        XCTAssertEqual(
            try queue.lookupMirrorUUID(targetId: "tgt_route_legacy", componentKind: "route"),
            preservedRouteUUID
        )
        XCTAssertEqual(
            try queue.listJournalUUIDs(targetId: "tgt_workout_legacy", componentKind: "workout"),
            [preservedWorkoutUUID]
        )
        XCTAssertEqual(
            try queue.loadBlob(key: "sync:pb:w:w1:workout"),
            Data(preservedWorkoutUUID.utf8)
        )
    }

    func testHealthKitBridgeSourceIsStrictlyReadOnly() throws {
        let testFileURL = URL(fileURLWithPath: #filePath)
        let packageRoot = testFileURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let bridgePath = packageRoot
            .appendingPathComponent("Sources/PulseBridgeKit/HealthKitBridge.swift")
        let source = try String(contentsOf: bridgePath, encoding: .utf8)

        XCTAssertTrue(
            source.contains("requestAuthorization(toShare: [], read:"),
            "HealthKitBridge.swift must request read-only authorization with toShare: []"
        )
        let forbiddenWriteTokens = [
            "HKWorkoutBuilder",
            "HKWorkoutRouteBuilder",
            "store.save(",
            "deleteObjects(",
            "beginCollection(",
            "finishWorkout(",
            "finishRoute(",
            "addSamples(",
            "insertRouteData(",
        ]
        for token in forbiddenWriteTokens {
            XCTAssertFalse(
                source.contains(token),
                "HealthKitBridge.swift must not contain HealthKit write/delete API '\(token)'"
            )
        }
    }
}
