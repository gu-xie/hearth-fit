import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

private func delta(
    _ since: Int,
    _ revision: Int,
    workouts: String = "",
    reviews: String = "",
    tombstones: String = ""
) -> Data {
    Data("""
    {"since_revision":\(since),"current_revision":\(revision),"workouts":[\(workouts)],
     "sets":[],"gyms":[],"preferences":[],"routines":[],"reviews":[\(reviews)],"triage_decisions":[],
     "tombstones":[\(tombstones)]}
    """.utf8)
}

private actor SyntheticVault: ReplicaVault {
    var replies: [Int64: Data]
    var offline = false
    private(set) var cursors: [Int64] = []
    init(_ replies: [Int64: Data]) { self.replies = replies }
    func setReplies(_ newReplies: [Int64: Data]) { replies = newReplies }
    func disconnect(_ value: Bool) { offline = value }
    func trainingPull(sinceRevision: Int64) throws -> Data {
        cursors.append(sinceRevision)
        if offline { throw ReplicaError.unavailable }
        guard let reply = replies[sinceRevision] else { throw ReplicaError.unavailable }
        return reply
    }
}

private actor FakeCloud: ReplicaStore {
    var version: ReplicaVersion?
    var competitor: ReplicaSnapshot?
    private(set) var reads = 0
    private(set) var saves = 0
    var offline = false
    var failSave = false

    func disconnect(_ value: Bool) { offline = value }
    func failNextWrite() { failSave = true }
    func race(with snapshot: ReplicaSnapshot) { competitor = snapshot }

    func read(vaultID: UUID) throws -> ReplicaVersion? {
        reads += 1
        if offline { throw ReplicaError.unavailable }
        return version
    }

    func save(_ snapshot: ReplicaSnapshot, matching tag: String?) throws {
        if failSave {
            failSave = false
            throw ReplicaError.unavailable
        }
        if let competitor {
            version = ReplicaVersion(snapshot: competitor, tag: "other")
            self.competitor = nil
        }
        guard tag == version?.tag else { throw ReplicaError.changed }
        let data = try JSONEncoder().encode(snapshot)
        version = ReplicaVersion(snapshot: try JSONDecoder().decode(ReplicaSnapshot.self, from: data),
                                 tag: UUID().uuidString)
        saves += 1
    }
}

struct PrivateReplicaTests {
    private let id = UUID()
    private let key = ReplicaSnapshot.Key(kind: .workout, id: "w")
    private let row = #"{"id":"w","revision":1,"minutes":20}"#
    private let marker = #"{"entity_type":"workout","entity_id":"w","deleted_revision":2,"pre_delete_snapshot":{"notes":"private"}}"#

    @Test func tombstonesBeatStaleAndEqualRowsUntilVaultRestores() throws {
        for revision in [1, 2] {
            let record = row.replacingOccurrences(of: ":1,", with: ":\(revision),")
            let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 2, workouts: record, tombstones: marker))
            let deleted = try #require(snapshot.rows[key])
            #expect(deleted.revision == 2 && deleted.payload == nil)
            #expect(throws: ReplicaError.self) { try snapshot.advancing(with: delta(0, 1, workouts: row)) }
            #expect(throws: ReplicaError.self) { try snapshot.advancing(with: delta(2, 3, workouts: row)) }
            let restored = try snapshot.advancing(with: delta(2, 3, workouts: #"{"id":"w","revision":3}"#))
            #expect(restored.rows[key]?.payload != nil)
        }
    }

    @Test func concurrentDeviceDeletionForcesFreshPull() async throws {
        let cloud = FakeCloud()
        let deleted = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 2, tombstones: marker))
        await cloud.race(with: deleted)
        let vault = SyntheticVault([0: delta(0, 1, workouts: row), 2: delta(2, 2)])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        #expect(await sync.refresh() == .current(2))
        #expect(await vault.cursors == [0, 2])
        #expect(await sync.cached(atLeast: 2) == deleted)
        #expect(await sync.cached(atLeast: 3) == nil)
    }

    @Test func unavailableCloudAndInterruptedSaveReplayFromLastCommit() async {
        let cloud = FakeCloud()
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        #expect(await sync.refresh() == .current(1))
        #expect(!sync.needsReconnectRecheck)
        await vault.setReplies([0: delta(0, 2, tombstones: marker), 1: delta(1, 2, tombstones: marker), 2: delta(2, 2)])
        await cloud.disconnect(true)
        #expect(await sync.refresh() == .deferred)
        #expect(sync.needsReconnectRecheck)
        #expect(await sync.cached(atLeast: 0) == nil)
        await cloud.disconnect(false)
        await cloud.failNextWrite()
        #expect(await sync.refresh() == .deferred)
        #expect(sync.needsReconnectRecheck)
        #expect(await sync.cached(atLeast: 0)?.revision == 1)
        #expect(await sync.refresh() == .current(2))
        #expect(!sync.needsReconnectRecheck)
        #expect(await vault.cursors == [0, 0, 0])
        #expect(await sync.cached(atLeast: 2)?.rows[key]?.revision == 2)
        #expect(await sync.cached(atLeast: 2)?.rows[key]?.payload == nil)
        // Once reconnect recheck succeeds, normal connected refresh resumes incremental pulls.
        #expect(await sync.refresh() == .current(2))
        #expect(await vault.cursors == [0, 0, 0, 2])
        let other = PrivateReplica(vaultID: UUID(), vault: vault, store: cloud, enabled: true)
        #expect(await other.cached(atLeast: 0) == nil)
        #expect(await other.refresh() == .deferred)
    }

    @Test func canonicalCollectionsExcludeRoutesSecretsAndDeletedContent() throws {
        let data = Data("""
        {"since_revision":0,"current_revision":2,
         "workouts":[{"id":"a","revision":1,"future_trace":"private","plan":{"lifts":[{"GPS_route":"private","latitude":11,"reps":5}]}}],
         "sets":[{"id":"a","revision":1}],"gyms":[{"id":"a","revision":1}],
         "routines":[{"id":"a","revision":1}],"reviews":[{"review_id":"a","revision":1,"target_kind":"training_workout","training_workout_id":"a"},
                     {"review_id":"import","revision":1,"target_kind":"imported_workout","ecosystem":"android",
                      "external_workout_id":"private","effort":9,"notes":"private"}],
         "preferences":[{"scope":"setting","pref_key":"default_split","value":"push","revision":1},
                        {"scope":"setting","pref_key":"api_key","value":"private","revision":1}],
         "triage_decisions":[{"pair_key":"a::b","vault_revision":2,"decision":"pair"}],
         "open_conflicts":[{"incoming_value":"private"}],"tombstones":[\(marker),
         {"entity_type":"triage_decision","entity_id":"a::b","deleted_revision":2},
         {"entity_type":"review","entity_id":"deleted-import","deleted_revision":2,
          "pre_delete_snapshot":{"target_kind":"imported_workout","external_workout_id":"private"}},
         {"entity_type":"review","entity_id":"deleted-native","deleted_revision":2,
          "pre_delete_snapshot":{"target_kind":"training_workout","training_workout_id":"w","notes":"private"}}]}
        """.utf8)
        let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: data)
        #expect(snapshot.rows.count == 8)
        #expect(snapshot.rows[.init(kind: .review, id: "a")]?.payload != nil)
        #expect(snapshot.rows[.init(kind: .review, id: "deleted-native")]?.revision == 2)
        #expect(snapshot.rows.keys.allSatisfy { !$0.id.contains("import") && !$0.id.contains("::") })
        let text = snapshot.rows.values.compactMap(\.payload).map { String(decoding: $0, as: UTF8.self) }.joined()
        #expect(!text.contains("private") && !text.contains("latitude"))
        #expect(text.contains("reps") && text.contains("push") && !text.contains("pair"))
        #expect(snapshot.rows[key]?.revision == 2)
    }

    @Test func invalidBatchNeverAdvancesCursor() async {
        for bad in [delta(1, 2), delta(0, 1, workouts: #"{"id":"w","revision":3}"#),
                    Data(#"{"since_revision":0,"current_revision":1}"#.utf8)] {
            let cloud = FakeCloud()
            let sync = PrivateReplica(vaultID: id, vault: SyntheticVault([0: bad]), store: cloud, enabled: true)
            #expect(await sync.refresh() == .deferred)
            #expect(await cloud.version == nil)
        }
    }

    @Test func disabledByDefaultSkipsBothStores() async {
        let cloud = FakeCloud()
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud)
        #expect(await sync.refresh() == .disabled)
        #expect(await sync.cached(atLeast: 0) == nil)
        #expect(await cloud.reads == 0)
        #expect(await vault.cursors.isEmpty)
    }

    @Test func sameRevisionMismatchRequiresTriageWithoutOverwriting() async throws {
        let changed = #"{"id":"w","revision":1,"minutes":30}"#
        for existing in [false, true] {
            let cloud = FakeCloud()
            let original = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 1, workouts: row))
            if existing { try await cloud.save(original, matching: nil) }
            let since = existing ? 1 : 0
            let vault = SyntheticVault([Int64(since): delta(since, 1, workouts: existing ? changed : row + "," + changed)])
            let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
            #expect(await sync.refresh() == .needsTriage(key: key, revision: 1))
            #expect(await cloud.version?.snapshot == (existing ? original : nil))
        }
    }

    @Test func pairedPullUsesAuthenticatedReadOnlyEndpoint() async throws {
        let device = X25519Identity()
        let vault = X25519Identity()
        let credentials = SyncCredentials(baseURL: try #require(URL(string: "https://vault.invalid")),
            deviceId: "fixture", deviceToken: "fixture",
            vaultPubkeyHex: E2EECrypto.hexEncode(vault.publicKey.rawRepresentation), devicePrivateKey: device)
        let data = delta(3, 4)
        let source = PairedReplicaVault(credentials: credentials) { request in
            let url = try #require(request.url)
            #expect(request.httpMethod == "GET")
            #expect(url.path == "/api/v1/sync/training/pull" && url.query == "since_revision=3")
            #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
            let envelope = try E2EECrypto.sealAuthenticated(senderPrivateKey: vault,
                recipientPubkeyHex: E2EECrypto.hexEncode(device.publicKey.rawRepresentation),
                deviceId: "fixture", method: "GET", path: url.path, plaintext: data)
            let response = try #require(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
            return (try JSONEncoder().encode(envelope), response)
        }
        #expect(try await source.trainingPull(sinceRevision: 3) == data)
    }

    // MARK: - Reconnect Recheck Prerequisites

    @Test func reconnectRecheckDetectsSameRevisionDivergenceWhenIncrementalPullIsEmpty() async throws {
        let cloud = FakeCloud()
        let initialRow = #"{"id":"w","revision":2,"minutes":20}"#
        let divergedRow = #"{"id":"w","revision":2,"minutes":35}"#
        let vault = SyntheticVault([
            0: delta(0, 2, workouts: initialRow),
            2: delta(2, 2)
        ])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        #expect(await sync.refresh() == .current(2))
        let committedSnapshot = try #require(await cloud.version?.snapshot)

        // Vault now has a different payload at the SAME revision 2; incremental pull since_revision=2 is empty.
        await vault.setReplies([
            0: delta(0, 2, workouts: divergedRow),
            2: delta(2, 2)
        ])
        // Connected incremental refresh does not re-pull <= cursor.
        #expect(await sync.refresh() == .current(2))
        #expect(await vault.cursors == [0, 2])

        // Reconnect recheck pulls from revision 0 and surfaces needsTriage without overwriting stored rows or cursor.
        #expect(await sync.reconnect() == .needsTriage(key: key, revision: 2))
        #expect(sync.needsReconnectRecheck)
        #expect(await vault.cursors == [0, 2, 0])
        #expect(await cloud.version?.snapshot == committedSnapshot)
        #expect(await cloud.saves == 1)
    }

    @Test func reconnectRecheckReconcilesHigherRevisionTombstonesAndRetargetedReviews() async throws {
        // 1. Stored row at rev 1 superseded by vault rev 2 on reconnect
        do {
            let cloud = FakeCloud()
            let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
            let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
            #expect(await sync.refresh() == .current(1))

            let updated = #"{"id":"w","revision":2,"minutes":45}"#
            await vault.setReplies([0: delta(0, 2, workouts: updated), 2: delta(2, 2)])
            sync.markReconnectPending()
            #expect(sync.needsReconnectRecheck)
            #expect(await sync.refresh() == .current(2))
            #expect(!sync.needsReconnectRecheck)
            let payload = try #require(await sync.cached(atLeast: 2)?.rows[key]?.payload)
            #expect(String(decoding: payload, as: UTF8.self).contains("\"minutes\":45"))
            #expect(await sync.refresh() == .current(2))
            #expect(await vault.cursors == [0, 0, 2])
        }

        // 2. Stored row at rev 1 converted to tombstone at same revision 1 without retaining deleted payload
        do {
            let cloud = FakeCloud()
            let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
            let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
            #expect(await sync.refresh() == .current(1))
            #expect(await cloud.saves == 1)

            let equalTombstone = #"{"entity_type":"workout","entity_id":"w","deleted_revision":1,"pre_delete_snapshot":{"notes":"private"}}"#
            await vault.setReplies([0: delta(0, 1, tombstones: equalTombstone)])
            #expect(await sync.reconnect() == .current(1))
            #expect(!sync.needsReconnectRecheck)
            let stored = try #require(await sync.cached(atLeast: 1)?.rows[key])
            #expect(stored.revision == 1 && stored.payload == nil)
            // Must have persisted the tombstone change even though cursor stayed at 1.
            #expect(await cloud.saves == 2)
        }

        // 3. Stored native review dropped cleanly if vault retargets it to an imported workout at a higher revision
        do {
            let cloud = FakeCloud()
            let nativeReview = #"{"review_id":"rev-1","revision":1,"target_kind":"training_workout","training_workout_id":"w"}"#
            let vault = SyntheticVault([0: delta(0, 1, workouts: row, reviews: nativeReview)])
            let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
            #expect(await sync.refresh() == .current(1))
            #expect(await sync.cached(atLeast: 1)?.rows[.init(kind: .review, id: "rev-1")] != nil)

            let retargeted = #"{"review_id":"rev-1","revision":2,"target_kind":"imported_workout","external_workout_id":"ext-1"}"#
            await vault.setReplies([0: delta(0, 2, workouts: row, reviews: retargeted)])
            #expect(await sync.reconnect() == .current(2))
            #expect(await sync.cached(atLeast: 2)?.rows[.init(kind: .review, id: "rev-1")] == nil)
        }

        // 4. Stored row missing from authoritative vault surfaces needsTriage deterministically
        do {
            let cloud = FakeCloud()
            let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
            let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
            #expect(await sync.refresh() == .current(1))
            let before = await cloud.version?.snapshot

            await vault.setReplies([0: delta(0, 1)])
            #expect(await sync.reconnect() == .needsTriage(key: key, revision: 1))
            #expect(await cloud.version?.snapshot == before)
        }
    }

    @Test func cleanReconnectVerifiesStoredRowsClearsPendingFlagWithoutSpuriousTriageOrWrites() async {
        let cloud = FakeCloud()
        let vault = SyntheticVault([
            0: delta(0, 1, workouts: row),
            1: delta(1, 1)
        ])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        #expect(await sync.refresh() == .current(1))
        #expect(await cloud.saves == 1)
        #expect(!sync.needsReconnectRecheck)

        // Vault temporarily goes offline -> deferred sets reconnect-pending.
        await vault.disconnect(true)
        #expect(await sync.refresh() == .deferred)
        #expect(sync.needsReconnectRecheck)

        // Vault reconnects with matching stored row at revision 1.
        await vault.disconnect(false)
        #expect(await sync.refresh() == .current(1))
        #expect(!sync.needsReconnectRecheck)
        // Stored rows already matched vault -> zero redundant CloudKit saves!
        #expect(await cloud.saves == 1)
        // Next connected refresh uses incremental cursor 1.
        #expect(await sync.refresh() == .current(1))
        #expect(await vault.cursors == [0, 1, 0, 1])
    }

    @Test func disabledByDefaultBlocksReconnectAndTriageResolution() async {
        let cloud = FakeCloud()
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud)
        sync.markReconnectPending()
        #expect(!sync.needsReconnectRecheck)
        #expect(await sync.reconnect() == .disabled)
        #expect(await sync.refresh(recheckStoredRows: true) == .disabled)
        #expect(await sync.resolveTriageWithVault() == .disabled)
        #expect(await cloud.reads == 0)
        #expect(await cloud.saves == 0)
        #expect(await vault.cursors.isEmpty)
    }

    // MARK: - iOS Triage UI / HealthV5Store Wiring

    @Test @MainActor func defaultHealthStoreKeepsReplicaOffWithZeroActivityAndZeroTriageItems() async {
        let defaultStore = HealthV5Store()
        #expect(defaultStore.privateReplica == nil)
        #expect(defaultStore.snapshot.replicaTriageItems.isEmpty)
        #expect(defaultStore.snapshot.openAlertCount == 0)
        #expect(!defaultStore.snapshot.hasConflictAlert)
        #expect(await defaultStore.refreshPrivateReplica() == .disabled)
        #expect(await defaultStore.recheckPrivateReplicaOnReconnect() == .disabled)
        defaultStore.applyReplicaStatus(.disabled)
        #expect(defaultStore.snapshot.openAlertCount == 0)
        #expect(defaultStore.replicaStatusNote == nil)

        // Even with a disabled PrivateReplica attached, zero CloudKit/vault activity occurs.
        let cloud = FakeCloud()
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let disabledReplica = PrivateReplica(vaultID: id, vault: vault, store: cloud)
        let storeWithDisabled = HealthV5Store(privateReplica: disabledReplica)
        storeWithDisabled.markPrivateReplicaReconnectPending()
        #expect(await storeWithDisabled.refreshPrivateReplica() == .disabled)
        #expect(await storeWithDisabled.recheckPrivateReplicaOnReconnect() == .disabled)
        #expect(await storeWithDisabled.confirmAuthoritativeVaultForReplica() == .disabled)
        #expect(await cloud.reads == 0)
        #expect(await vault.cursors.isEmpty)
        #expect(storeWithDisabled.snapshot.openAlertCount == 0)
    }

    @Test @MainActor func needsTriageSurfacesInReviewQueueAndResolvesAuthoritatively() async throws {
        let cloud = FakeCloud()
        let secretRow = #"{"id":"w","revision":1,"minutes":20,"notes":"sensitive-payload-token"}"#
        let divergedRow = #"{"id":"w","revision":1,"minutes":30,"notes":"updated-vault-secret"}"#
        let vault = SyntheticVault([0: delta(0, 1, workouts: secretRow)])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        let store = HealthV5Store(privateReplica: replica)

        #expect(await store.refreshPrivateReplica() == .current(1))
        #expect(store.snapshot.openAlertCount == 0)

        // Introduce a same-revision divergence at rev 1 and trigger reconnect recheck.
        await vault.setReplies([0: delta(0, 1, workouts: divergedRow)])
        #expect(await store.recheckPrivateReplicaOnReconnect() == .needsTriage(key: key, revision: 1))

        // Triage queue surfaces the item, increments pending count, and sets conflict flag without leaking payloads.
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.snapshot.hasConflictAlert)
        #expect(store.snapshot.hasReplicaConflictAlert)
        let item = try #require(store.snapshot.openReplicaTriageItems.first)
        #expect(item.key == key)
        #expect(item.revision == 1)
        #expect(item.entityLabel == "Workout")
        #expect(!item.isResolved)
        #expect(item.summary.contains("revision 1"))
        #expect(!item.summary.contains("sensitive-payload-token"))
        #expect(!item.summary.contains("updated-vault-secret"))

        let voiceOver = HealthV5Accessibility.replicaTriageItemLabel(
            entityLabel: item.entityLabel,
            entityID: item.key.id,
            revision: item.revision,
            isResolved: item.isResolved
        )
        #expect(voiceOver == "Private replica mismatch. Workout w at revision 1. Waiting for vault confirmation.")

        // Re-running recheck while mismatch persists does not duplicate the triage alert.
        #expect(await store.recheckReplicaTriageItem(itemID: item.id) == .needsTriage(key: key, revision: 1))
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.snapshot.replicaTriageItems.count == 1)

        // Offline vault during resolution keeps item open and surfaces a non-sensitive note.
        await vault.disconnect(true)
        #expect(await store.confirmAuthoritativeVaultForReplica(itemID: item.id) == .deferred)
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.replicaStatusNote != nil)

        // Reconnecting and confirming the authoritative Mac vault copy aligns CloudKit and clears triage.
        await vault.disconnect(false)
        #expect(await store.confirmAuthoritativeVaultForReplica(itemID: item.id) == .current(1))
        #expect(store.snapshot.openAlertCount == 0)
        #expect(!store.snapshot.hasConflictAlert)
        #expect(store.snapshot.openReplicaTriageItems.isEmpty)
        #expect(store.snapshot.replicaTriageItems.first?.isResolved == true)
        #expect(store.replicaStatusNote == nil)
        #expect(!replica.needsReconnectRecheck)
        let alignedPayload = try #require(await replica.cached(atLeast: 1)?.rows[key]?.payload)
        #expect(String(decoding: alignedPayload, as: UTF8.self).contains("\"minutes\":30"))
    }

    @Test @MainActor func recheckClearsTriageCleanlyOnceVaultAdvancesRevision() async throws {
        let cloud = FakeCloud()
        let diverged = #"{"id":"w","revision":1,"minutes":30}"#
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        let store = HealthV5Store(privateReplica: replica)

        #expect(await store.refreshPrivateReplica() == .current(1))
        await vault.setReplies([0: delta(0, 1, workouts: diverged)])
        #expect(await store.recheckPrivateReplicaOnReconnect() == .needsTriage(key: key, revision: 1))
        let item = try #require(store.snapshot.openReplicaTriageItems.first)
        #expect(store.snapshot.openAlertCount == 1)

        // Vault advances to revision 2 -> non-destructive Recheck resolves cleanly without forced overwrite.
        let newer = #"{"id":"w","revision":2,"minutes":40}"#
        await vault.setReplies([0: delta(0, 2, workouts: newer)])
        #expect(await store.recheckReplicaTriageItem(itemID: item.id) == .current(2))
        #expect(store.snapshot.openAlertCount == 0)
        #expect(!store.snapshot.hasConflictAlert)
        #expect(store.snapshot.openReplicaTriageItems.isEmpty)
        #expect(!replica.needsReconnectRecheck)
        let payload = try #require(await replica.cached(atLeast: 2)?.rows[key]?.payload)
        #expect(String(decoding: payload, as: UTF8.self).contains("\"minutes\":40"))
    }

    #if DEBUG
    @Test @MainActor func debugLaunchSeedsReplicaTriageItemWithoutEnablingReplica() {
        let store = HealthV5Store()
        store.applyDebugLaunch([
            "HearthFit",
            "-healthv5-tab", "health",
            "-healthv5-route", "triage",
            "-healthv5-replica-triage", "workout:wk-42:7"
        ])
        #expect(store.privateReplica == nil)
        #expect(store.activeHealthDetail == .triage)
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.snapshot.hasConflictAlert)
        #expect(store.snapshot.openReplicaTriageItems.first?.key == ReplicaSnapshot.Key(kind: .workout, id: "wk-42"))
        #expect(store.snapshot.openReplicaTriageItems.first?.revision == 7)
    }
    #endif
}
