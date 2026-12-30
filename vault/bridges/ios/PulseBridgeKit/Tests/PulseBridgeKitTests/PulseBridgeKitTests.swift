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

        // H6b-1: SQLite read errors (injected SQLITE_INTERRUPT) MUST throw instead of returning nil / []!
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

        // 1. Initialize pairing on live Rust Vault using owner token (C1)
        var initReq = URLRequest(url: baseURL.appendingPathComponent("/api/v1/devices/pair/init"))
        initReq.httpMethod = "POST"
        initReq.setValue("application/json", forHTTPHeaderField: "Content-Type")
        initReq.setValue("Bearer \(ownerToken)", forHTTPHeaderField: "Authorization")
        initReq.httpBody = Data("{}".utf8)
        let (initData, _) = try await URLSession.shared.data(for: initReq)
        let initObj = try JSONSerialization.jsonObject(with: initData) as! [String: Any]
        let pairingCode = initObj["code"] as! String
        let expectedVaultPub = initObj["vault_pubkey_x25519"] as! String

        // 2a. Mismatched pinned pubkey MUST fail with SyncClientError.vaultPubkeyMismatch (C2)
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

        // 2b. Fresh pairing code with matching pinned Vault pubkey succeeds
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

        // 3. Seal & push a workout batch with Swift v2 authenticated E2EE -> Rust Vault verifies sender & decrypts -> Swift decrypts!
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

        // 4. Encrypted v2 pull verifies payload deserialization too
        let pulled = try await client.pullTargets(credentials: creds, afterSeq: 0)
        XCTAssertGreaterThanOrEqual(pulled.nextSeq, 0)
    }

    func testRouteReplacementCrashRecoveryAndZeroSurvivingRoutesOnRetract() async throws {
        final class MockHKStore: HealthKitSyncStore, @unchecked Sendable {
            struct Entry {
                let uuid: UUID
                let kind: String
                let syncIdentifier: String
                let syncVersion: Int
            }
            var entries: [UUID: Entry] = [:]
            var attachCount = 0
            var failNextDeleteUUID: UUID?
            var onAfterAttach: (() -> Void)?

            func supportsComponentKind(_ kind: String) -> Bool {
                ["workout", "route", "steps", "distance", "active_energy", "heart_rate"].contains(kind)
            }

            func materializeWorkout(
                start: Date, end: Date, activeCaloriesKcal: Double?, distanceMeters: Double?,
                syncIdentifier: String, syncVersion: Int
            ) async throws -> WorkoutMaterializationUUIDs {
                let w = UUID()
                entries[w] = Entry(uuid: w, kind: "workout", syncIdentifier: syncIdentifier, syncVersion: syncVersion)
                return WorkoutMaterializationUUIDs(workoutUUID: w, distanceUUID: nil, activeEnergyUUID: nil)
            }

            func attachRoute(
                parentWorkoutUUID: UUID, locations: [RouteLocationPoint],
                routeSyncIdentifier: String, routeRevision: Int
            ) async throws -> UUID {
                attachCount += 1
                let r = UUID()
                entries[r] = Entry(uuid: r, kind: "route", syncIdentifier: routeSyncIdentifier, syncVersion: routeRevision)
                onAfterAttach?()
                return r
            }

            func materializeInterval(
                componentKind: String, value: Double, start: Date, end: Date,
                syncIdentifier: String, syncVersion: Int
            ) async throws -> UUID {
                let id = UUID()
                entries[id] = Entry(uuid: id, kind: componentKind, syncIdentifier: syncIdentifier, syncVersion: syncVersion)
                return id
            }

            func deleteObject(uuid: UUID, componentKind: String) async throws {
                if failNextDeleteUUID == uuid {
                    failNextDeleteUUID = nil
                    throw NSError(domain: "MockHK", code: 1, userInfo: [NSLocalizedDescriptionKey: "injected delete failure"])
                }
                entries.removeValue(forKey: uuid)
            }

            func findObjectInfos(syncIdentifier: String, componentKind: String) async throws -> [MirroredObjectInfo] {
                entries.values
                    .filter { $0.kind == componentKind && $0.syncIdentifier == syncIdentifier }
                    .map { MirroredObjectInfo(uuid: $0.uuid, syncVersion: $0.syncVersion) }
            }

            func deleteObjects(syncIdentifier: String, componentKind: String, excludingUUID: UUID?) async throws {
                let victims = try await findObjectInfos(syncIdentifier: syncIdentifier, componentKind: componentKind)
                    .map(\.uuid)
                for v in victims where v != excludingUUID {
                    try await deleteObject(uuid: v, componentKind: componentKind)
                }
            }
        }

        func makeRouteOp(seq: Int64, rev: Int64, opKind: String, routeRev: Int, serverUUID: String?) -> OutboxItem {
            let payload: JSONValue = .object([
                "parent_workout_sync_id": .string("pb:w:w1:workout"),
                "route_revision": .number(Double(routeRev)),
                "gps_points": .array([
                    .object(["offset_sec": .number(0), "lat": .number(37.77), "lon": .number(-122.41), "alt_m": .number(10)])
                ]),
            ])
            return OutboxItem(
                seq: seq,
                targetId: "tgt_rt_1",
                opKind: opKind,
                entityType: "route",
                canonicalId: "w1",
                desiredRevision: rev,
                payload: payload,
                components: [
                    OutboxComponentSpec(
                        componentKind: "route",
                        syncIdentifier: "pb:w:w1:route",
                        destinationRecordType: "HKWorkoutRoute",
                        destinationLocalId: serverUUID,
                        desiredRevision: rev
                    )
                ]
            )
        }

        // Failure Path 1: Old-route deletion throws AFTER replacement UUID B is created -> Rev 3 retract leaves 0 routes!
        do {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let q = try DurableSyncQueue(path: dir.appendingPathComponent("q1.sqlite").path)
            try q.saveBlob(key: "sync:pb:w:w1:workout", data: Data(UUID().uuidString.utf8))
            let store = MockHKStore()

            let r1 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 1, rev: 1, opKind: "upsert", routeRev: 1, serverUUID: nil)],
                store: store,
                queue: q
            )
            XCTAssertTrue(r1.allApplied)
            let uuidAStr = try XCTUnwrap(r1.acks[0].components[0].destinationLocalId)
            let uuidA = try XCTUnwrap(UUID(uuidString: uuidAStr))

            // Inject failure when deleting old route A during rev 2 replacement!
            store.failNextDeleteUUID = uuidA
            let r2 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 2, rev: 2, opKind: "upsert", routeRev: 2, serverUUID: uuidAStr)],
                store: store,
                queue: q
            )
            XCTAssertFalse(r2.allApplied)
            XCTAssertEqual(r2.acks[0].status, "failed")
            XCTAssertEqual(store.entries.count, 2, "Both A and replacement B exist before retraction")

            // Rev 3 route-only retraction MUST delete BOTH A and journaled B!
            let r3 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 3, rev: 3, opKind: "retract", routeRev: 2, serverUUID: uuidAStr)],
                store: store,
                queue: q
            )
            XCTAssertTrue(r3.allApplied)
            XCTAssertEqual(r3.acks[0].status, "retracted")
            XCTAssertEqual(r3.acks[0].components[0].destinationLocalId, uuidAStr)
            XCTAssertTrue(store.entries.isEmpty, "H6: replacement route B must NOT survive retraction")
        }

        // Failure Path 2: SQLite persistence throws IMMEDIATELY after replacement UUID B is created!
        // Test BOTH (2a) Rev 3 retraction leaves 0 routes AND (2b) Rev 2 retry recovers B without creating C!
        for testRetry in [false, true] {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let q = try DurableSyncQueue(path: dir.appendingPathComponent("q2.sqlite").path)
            try q.saveBlob(key: "sync:pb:w:w1:workout", data: Data(UUID().uuidString.utf8))
            let store = MockHKStore()

            let r1 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 1, rev: 1, opKind: "upsert", routeRev: 1, serverUUID: nil)],
                store: store,
                queue: q
            )
            XCTAssertTrue(r1.allApplied)
            let uuidAStr = try XCTUnwrap(r1.acks[0].components[0].destinationLocalId)

            // Inject SQLITE_INTERRUPT immediately after HealthKit attaches UUID B (before journaling B!)
            store.onAfterAttach = {
                sqlite3_progress_handler(q.rawHandleForTesting, 1, { _ in 1 }, nil)
            }
            let r2Fail = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 2, rev: 2, opKind: "upsert", routeRev: 2, serverUUID: uuidAStr)],
                store: store,
                queue: q
            )
            store.onAfterAttach = nil
            sqlite3_progress_handler(q.rawHandleForTesting, 0, nil, nil)
            XCTAssertFalse(r2Fail.allApplied)
            XCTAssertEqual(r2Fail.acks[0].status, "failed")
            XCTAssertEqual(store.entries.count, 2, "Unpersisted replacement B is live in HealthKit")

            if testRetry {
                // 2b: Retrying rev 2 recovers UUID B by (syncIdentifier, routeRev) without attaching UUID C!
                let attachesBeforeRetry = store.attachCount
                let r2Retry = await OutboxSyncExecutor.apply(
                    operations: [makeRouteOp(seq: 2, rev: 2, opKind: "upsert", routeRev: 2, serverUUID: uuidAStr)],
                    store: store,
                    queue: q
                )
                XCTAssertTrue(r2Retry.allApplied)
                XCTAssertEqual(store.attachCount, attachesBeforeRetry, "Must recover B without attaching duplicate C")
                XCTAssertEqual(store.entries.count, 1, "Old route A must be deleted, leaving only recovered B")
                let uuidBStr = try XCTUnwrap(r2Retry.acks[0].components[0].destinationLocalId)
                XCTAssertNotEqual(uuidBStr, uuidAStr)
            } else {
                // 2a: Rev 3 retraction sweeps BOTH A and unpersisted B via HKMetadataKeySyncIdentifier!
                let r3 = await OutboxSyncExecutor.apply(
                    operations: [makeRouteOp(seq: 3, rev: 3, opKind: "retract", routeRev: 2, serverUUID: uuidAStr)],
                    store: store,
                    queue: q
                )
                XCTAssertTrue(r3.allApplied)
                XCTAssertEqual(r3.acks[0].status, "retracted")
                XCTAssertEqual(r3.acks[0].components[0].destinationLocalId, uuidAStr)
                XCTAssertTrue(store.entries.isEmpty, "H6: unpersisted replacement B must NOT survive retraction")
            }
        }

        // Changed GPS with unchanged source `route_revision = 1` (desiredRevision 1 -> 2)
        // MUST attach a fresh route B (syncVersion=2) and delete A rather than falsely reusing A!
        do {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let q = try DurableSyncQueue(path: dir.appendingPathComponent("q3.sqlite").path)
            try q.saveBlob(key: "sync:pb:w:w1:workout", data: Data(UUID().uuidString.utf8))
            let store = MockHKStore()

            let r1 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 1, rev: 1, opKind: "upsert", routeRev: 1, serverUUID: nil)],
                store: store,
                queue: q
            )
            XCTAssertTrue(r1.allApplied)
            let uuidAStr = try XCTUnwrap(r1.acks[0].components[0].destinationLocalId)

            // Vault emits desiredRevision = 2 while payload still carries source route_revision = 1
            let r2 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 2, rev: 2, opKind: "upsert", routeRev: 1, serverUUID: uuidAStr)],
                store: store,
                queue: q
            )
            XCTAssertTrue(r2.allApplied)
            let uuidBStr = try XCTUnwrap(r2.acks[0].components[0].destinationLocalId)
            XCTAssertNotEqual(uuidBStr, uuidAStr, "H6-A: changed GPS must attach fresh route B, never reuse A")
            XCTAssertEqual(store.entries.count, 1)
            XCTAssertEqual(store.entries.values.first?.syncVersion, 2)
        }

        // Missing parent lookup blob after restart is repaired during workout reuse
        // AND atomic `saveMirrorComponentWithSyncMapping` never commits a mirror without its parent blob!
        do {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let dbPath = dir.appendingPathComponent("q4.sqlite").path
            let store = MockHKStore()

            let workoutOp = OutboxItem(
                seq: 10,
                targetId: "tgt_w_atomic",
                opKind: "upsert",
                entityType: "workout",
                canonicalId: "w1",
                desiredRevision: 1,
                payload: .object([
                    "start_time": .string("2026-12-30T10:00:00Z"),
                    "end_time": .string("2026-12-30T10:20:00Z"),
                ]),
                components: [
                    OutboxComponentSpec(
                        componentKind: "workout",
                        syncIdentifier: "pb:w:w1:workout",
                        destinationRecordType: "HKWorkout",
                        destinationLocalId: nil,
                        desiredRevision: 1
                    )
                ]
            )

            // 1. Atomic write succeeds -> reopen DB -> BOTH mirror AND sync:<id> blob exist, route attaches cleanly!
            do {
                let q = try DurableSyncQueue(path: dbPath)
                let wr = await OutboxSyncExecutor.apply(operations: [workoutOp], store: store, queue: q)
                XCTAssertTrue(wr.allApplied)
            }
            do {
                let qReopened = try DurableSyncQueue(path: dbPath)
                XCTAssertNotNil(try qReopened.loadBlob(key: "sync:pb:w:w1:workout"))
                // Simulate pre-existing legacy DB missing the blob (mirror exists without kv_state blob):
                var stmt: OpaquePointer?
                XCTAssertEqual(
                    sqlite3_prepare_v2(qReopened.rawHandleForTesting, "DELETE FROM kv_state WHERE key = 'sync:pb:w:w1:workout'", -1, &stmt, nil),
                    SQLITE_OK
                )
                XCTAssertEqual(sqlite3_step(stmt), SQLITE_DONE)
                sqlite3_finalize(stmt)
                XCTAssertNil(try qReopened.loadBlob(key: "sync:pb:w:w1:workout"))

                // Retry workout + route -> workout reuse repairs missing blob AND route attaches on first try!
                let combined = await OutboxSyncExecutor.apply(
                    operations: [
                        workoutOp,
                        makeRouteOp(seq: 11, rev: 1, opKind: "upsert", routeRev: 1, serverUUID: nil),
                    ],
                    store: store,
                    queue: qReopened
                )
                XCTAssertTrue(combined.allApplied, "H6-B: workout reuse must repair missing parent blob so route attaches")
                XCTAssertEqual(combined.acks[0].status, "synced")
                XCTAssertEqual(combined.acks[1].status, "synced")
                XCTAssertNotNil(try qReopened.loadBlob(key: "sync:pb:w:w1:workout"))
            }
        }

        // Legacy route A (desiredRevision=1, syncVersion=2) followed by Replacement B
        // (desiredRevision=2, routeRev=3) MUST NOT falsely reuse A; MUST attach fresh B with syncVersion >= 3!
        do {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let q = try DurableSyncQueue(path: dir.appendingPathComponent("q5.sqlite").path)
            try q.saveBlob(key: "sync:pb:w:w1:workout", data: Data(UUID().uuidString.utf8))
            let store = MockHKStore()

            // Seed legacy route A with desiredRevision=1 in SQLite and syncVersion=2 in HealthKit!
            let legacyUUID = UUID()
            store.entries[legacyUUID] = MockHKStore.Entry(
                uuid: legacyUUID,
                kind: "route",
                syncIdentifier: "pb:w:w1:route",
                syncVersion: 2
            )
            try q.saveMirrorComponent(
                targetId: "tgt_rt_1",
                componentKind: "route",
                hkUUID: legacyUUID.uuidString,
                revision: 1
            )

            let r2 = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 2, rev: 2, opKind: "upsert", routeRev: 3, serverUUID: legacyUUID.uuidString)],
                store: store,
                queue: q
            )
            XCTAssertTrue(r2.allApplied)
            let uuidBStr = try XCTUnwrap(r2.acks[0].components[0].destinationLocalId)
            XCTAssertNotEqual(uuidBStr, legacyUUID.uuidString, "H6-A: legacy syncVersion=2 route A must NOT be reused")
            XCTAssertEqual(store.entries.count, 1)
            XCTAssertGreaterThan(store.entries.values.first?.syncVersion ?? 0, 2)
        }

        // Route-only operation AFTER parent workout is already behind cursor with missing kv_state blob
        // MUST recover parent UUID from durable journal / HealthKit and attach route on first try!
        do {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let q = try DurableSyncQueue(path: dir.appendingPathComponent("q6.sqlite").path)
            let store = MockHKStore()

            // Parent workout exists in HealthKit ONLY (kv_state blob missing, workout behind cursor!)
            let parentWorkoutUUID = UUID()
            store.entries[parentWorkoutUUID] = MockHKStore.Entry(
                uuid: parentWorkoutUUID,
                kind: "workout",
                syncIdentifier: "pb:w:w1:workout",
                syncVersion: 1
            )
            XCTAssertNil(try q.loadBlob(key: "sync:pb:w:w1:workout"))

            let routeOnly = await OutboxSyncExecutor.apply(
                operations: [makeRouteOp(seq: 20, rev: 1, opKind: "upsert", routeRev: 1, serverUUID: nil)],
                store: store,
                queue: q
            )
            XCTAssertTrue(routeOnly.allApplied, "H6-B: route-only op must recover missing parent UUID behind cursor")
            XCTAssertEqual(routeOnly.acks[0].status, "synced")
            XCTAssertEqual(
                try q.loadBlob(key: "sync:pb:w:w1:workout"),
                Data(parentWorkoutUUID.uuidString.utf8),
                "Recovered parent mapping must be repaired in kv_state"
            )
        }
    }
}
