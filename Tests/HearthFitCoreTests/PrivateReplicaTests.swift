import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

private func delta(
    _ since: Int,
    _ revision: Int,
    workouts: String = "",
    sets: String = "",
    gyms: String = "",
    preferences: String = "",
    routines: String = "",
    reviews: String = "",
    tombstones: String = ""
) -> Data {
    Data("""
    {"since_revision":\(since),"current_revision":\(revision),"workouts":[\(workouts)],
     "sets":[\(sets)],"gyms":[\(gyms)],"preferences":[\(preferences)],"routines":[\(routines)],"reviews":[\(reviews)],"triage_decisions":[],
     "tombstones":[\(tombstones)]}
    """.utf8)
}

private final class FakePathMonitor: ReplicaPathMonitoring, @unchecked Sendable {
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

    func send(_ state: ReplicaNetworkReachability) {
        lock.lock()
        let current = handler
        lock.unlock()
        current?(state)
    }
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
        let vault = SyntheticVault([0: delta(0, 0)])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        // Complete first-launch verification cleanly at revision 0 so connected refresh uses incremental retry.
        #expect(await sync.refresh() == .current(0))
        #expect(!sync.needsReconnectRecheck)

        await cloud.race(with: deleted)
        await vault.setReplies([0: delta(0, 1, workouts: row), 2: delta(2, 2)])
        #expect(await sync.refresh() == .current(2))
        #expect(await vault.cursors == [0, 0, 2])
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
        let expected = ReplicaMismatch(
            key: key,
            revision: 1,
            iCloudCopy: "Minutes: 20",
            macVaultCopy: "Minutes: 30"
        )
        for existing in [false, true] {
            let cloud = FakeCloud()
            let original = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 1, workouts: row))
            if existing { try await cloud.save(original, matching: nil) }
            // Freshly initialized PrivateReplica runs full recheck (since_revision=0) on first launch.
            let vault = SyntheticVault([0: delta(0, 1, workouts: existing ? changed : row + "," + changed)])
            let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
            #expect(await sync.refresh() == .needsTriage([expected]))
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
        let expected = ReplicaMismatch(
            key: key,
            revision: 2,
            iCloudCopy: "Minutes: 20",
            macVaultCopy: "Minutes: 35"
        )
        #expect(await sync.reconnect() == .needsTriage([expected]))
        #expect(sync.needsReconnectRecheck)
        #expect(await vault.cursors == [0, 2, 0])
        #expect(await cloud.version?.snapshot == committedSnapshot)
        #expect(await cloud.saves == 1)
    }

    @Test func firstLaunchWithExistingStoredRowsRunsFullRecheckWithoutPriorDeferredError() async throws {
        let cloud = FakeCloud()
        let storedRow = #"{"id":"w","revision":2,"minutes":20}"#
        let driftedVaultRow = #"{"id":"w","revision":2,"minutes":35}"#
        let existingSnapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 2, workouts: storedRow))
        try await cloud.save(existingSnapshot, matching: nil)

        // Incremental pull since_revision=2 is empty, while full pull since_revision=0 reveals drift at rev 2.
        let vault = SyntheticVault([
            0: delta(0, 2, workouts: driftedVaultRow),
            2: delta(2, 2)
        ])
        let freshReplica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        #expect(freshReplica.needsReconnectRecheck)

        // Very first refresh() after launch must pull since_revision=0 without any prior .deferred error.
        let expected = ReplicaMismatch(
            key: key,
            revision: 2,
            iCloudCopy: "Minutes: 20",
            macVaultCopy: "Minutes: 35"
        )
        #expect(await freshReplica.refresh() == .needsTriage([expected]))
        #expect(await vault.cursors == [0])
        #expect(freshReplica.needsReconnectRecheck)
        #expect(await cloud.version?.snapshot == existingSnapshot)

        // Clean first launch clears needsReconnectRecheck and subsequent refreshes resume incremental cursor pulls.
        let cleanVault = SyntheticVault([
            0: delta(0, 2, workouts: storedRow),
            2: delta(2, 2)
        ])
        let cleanReplica = PrivateReplica(vaultID: id, vault: cleanVault, store: cloud, enabled: true)
        #expect(cleanReplica.needsReconnectRecheck)
        #expect(await cleanReplica.refresh() == .current(2))
        #expect(!cleanReplica.needsReconnectRecheck)
        #expect(await cleanReplica.refresh() == .current(2))
        #expect(await cleanVault.cursors == [0, 2])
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
            let expected = ReplicaMismatch(
                key: key,
                revision: 1,
                iCloudCopy: "Minutes: 20",
                macVaultCopy: "Removed in Mac vault"
            )
            #expect(await sync.reconnect() == .needsTriage([expected]))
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
        let expected = ReplicaMismatch(
            key: key,
            revision: 1,
            iCloudCopy: "Minutes: 20 · Notes: sensitive-payload-token",
            macVaultCopy: "Minutes: 30 · Notes: updated-vault-secret"
        )
        #expect(await store.recheckPrivateReplicaOnReconnect() == .needsTriage([expected]))

        // Triage queue surfaces the item with both local summaries, increments pending count, and sets conflict flag.
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.snapshot.hasConflictAlert)
        #expect(store.snapshot.hasReplicaConflictAlert)
        let item = try #require(store.snapshot.openReplicaTriageItems.first)
        #expect(item.key == key)
        #expect(item.revision == 1)
        #expect(item.entityLabel == "Workout")
        #expect(!item.isResolved)
        #expect(item.iCloudCopy == "Minutes: 20 · Notes: sensitive-payload-token")
        #expect(item.macVaultCopy == "Minutes: 30 · Notes: updated-vault-secret")
        #expect(item.summary.contains("revision 1"))
        #expect(!item.summary.contains("(w)"))

        let voiceOver = HealthV5Accessibility.replicaTriageItemLabel(
            entityLabel: item.entityLabel,
            revision: item.revision,
            isResolved: item.isResolved
        )
        #expect(voiceOver == "Private replica mismatch. Workout at revision 1. Waiting for vault confirmation.")

        // Re-running recheck while mismatch persists does not duplicate or auto-resolve the triage alert.
        #expect(await store.recheckReplicaTriageItem(itemID: item.id) == .needsTriage([expected]))
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.snapshot.replicaTriageItems.count == 1)
        #expect(store.snapshot.openReplicaTriageItems.count == 1)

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

    @Test @MainActor func multipleMismatchesInSinglePassAllSurfaceWithBothValuesAndStayOpenUntilConfirmed() async throws {
        let cloud = FakeCloud()
        let initial = delta(
            0, 3,
            workouts: #"{"id":"w-2","revision":2,"minutes":20},{"id":"w-1","revision":1,"minutes":45}"#,
            sets: #"{"id":"s-1","revision":3,"exercise":"Bench Press","load":185,"reps":8}"#,
            preferences: #"{"scope":"setting","pref_key":"default_split","value":"push","revision":1}"#
        )
        let vault = SyntheticVault([0: initial])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        let store = HealthV5Store(privateReplica: replica)

        #expect(await store.refreshPrivateReplica() == .current(3))
        let committedSnapshot = try #require(await cloud.version?.snapshot)

        // Three distinct mismatches in one pass:
        // 1. preference setting:default_split changed value at rev 1
        // 2. set s-1 changed load/reps at rev 3
        // 3. workout w-1 changed minutes at rev 1, AND workout w-2 removed from Mac vault!
        let diverged = delta(
            0, 3,
            workouts: #"{"id":"w-1","revision":1,"minutes":60}"#,
            sets: #"{"id":"s-1","revision":3,"exercise":"Bench Press","load":205,"reps":6}"#,
            preferences: #"{"scope":"setting","pref_key":"default_split","value":"upper_lower","revision":1}"#
        )
        await vault.setReplies([0: diverged])

        let status = await store.recheckPrivateReplicaOnReconnect()
        let expectedMismatches = [
            ReplicaMismatch(
                key: ReplicaSnapshot.Key(kind: .preference, id: "setting:default_split"),
                revision: 1,
                iCloudCopy: "Value: push",
                macVaultCopy: "Value: upper_lower"
            ),
            ReplicaMismatch(
                key: ReplicaSnapshot.Key(kind: .set, id: "s-1"),
                revision: 3,
                iCloudCopy: "Load: 185 · Reps: 8",
                macVaultCopy: "Load: 205 · Reps: 6"
            ),
            ReplicaMismatch(
                key: ReplicaSnapshot.Key(kind: .workout, id: "w-1"),
                revision: 1,
                iCloudCopy: "Minutes: 45",
                macVaultCopy: "Minutes: 60"
            ),
            ReplicaMismatch(
                key: ReplicaSnapshot.Key(kind: .workout, id: "w-2"),
                revision: 2,
                iCloudCopy: "Minutes: 20",
                macVaultCopy: "Removed in Mac vault"
            )
        ]
        #expect(status == .needsTriage(expectedMismatches))

        // ALL 4 mismatches are surfaced as separate triage items with BOTH values and counted in openAlertCount.
        #expect(store.snapshot.openAlertCount == 4)
        #expect(store.snapshot.hasConflictAlert)
        #expect(store.snapshot.openReplicaTriageItems.count == 4)
        #expect(store.snapshot.openReplicaTriageItems.map(\.key) == expectedMismatches.map(\.key))
        #expect(store.snapshot.openReplicaTriageItems.map(\.iCloudCopy) == expectedMismatches.map(\.iCloudCopy))
        #expect(store.snapshot.openReplicaTriageItems.map(\.macVaultCopy) == expectedMismatches.map(\.macVaultCopy))

        // Subsequent refreshes and rechecks MUST NOT auto-apply or overwrite CloudKit — all 4 stay open.
        #expect(await store.refreshPrivateReplica() == .needsTriage(expectedMismatches))
        #expect(store.snapshot.openAlertCount == 4)
        #expect(store.snapshot.openReplicaTriageItems.count == 4)
        #expect(await cloud.version?.snapshot == committedSnapshot)

        // Only explicit user tap ("Use Mac vault copy") resolves and writes the authoritative snapshot.
        let firstItem = try #require(store.snapshot.openReplicaTriageItems.first)
        #expect(await store.confirmAuthoritativeVaultForReplica(itemID: firstItem.id) == .current(3))
        #expect(store.snapshot.openAlertCount == 0)
        #expect(!store.snapshot.hasConflictAlert)
        #expect(store.snapshot.openReplicaTriageItems.isEmpty)
        let syncedSnapshot = try #require(await replica.cached(atLeast: 3))
        #expect(syncedSnapshot.rows[ReplicaSnapshot.Key(kind: .workout, id: "w-2")] == nil)
        let updatedSetPayload = try #require(syncedSnapshot.rows[ReplicaSnapshot.Key(kind: .set, id: "s-1")]?.payload)
        #expect(String(decoding: updatedSetPayload, as: UTF8.self).contains("\"load\":205"))
    }

    @Test @MainActor func networkMonitorTransitionTriggersReconnectRecheckAndDetectsDriftWhileAppIsOpen() async throws {
        let cloud = FakeCloud()
        let initialRow = #"{"id":"w","revision":2,"minutes":20}"#
        let driftedRow = #"{"id":"w","revision":2,"minutes":50}"#
        let vault = SyntheticVault([
            0: delta(0, 2, workouts: initialRow),
            2: delta(2, 2)
        ])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        let store = HealthV5Store(privateReplica: replica)
        let monitor = FakePathMonitor()
        let controller = ReplicaConnectivityController(pathMonitor: monitor)

        controller.attach(to: store)
        #expect(monitor.startCount == 1)

        // First active launch runs initial refresh (full recheck from 0) cleanly.
        controller.setAppActive(true)
        await controller.waitForInFlightRefresh()
        #expect(await vault.cursors == [0])
        #expect(!replica.needsReconnectRecheck)
        #expect(store.snapshot.openAlertCount == 0)

        // Initial .satisfied notification right after launch should not cause a spurious duplicate recheck.
        monitor.send(.satisfied)
        await Task.yield()
        await controller.waitForInFlightRefresh()
        #expect(await vault.cursors == [0])

        // Vault drifts at <= cursor while connectivity drops and returns while app remains open.
        await vault.setReplies([
            0: delta(0, 2, workouts: driftedRow),
            2: delta(2, 2)
        ])
        // Drive offline -> online directly through the path monitor callback in FIFO order.
        monitor.send(.unsatisfied)
        monitor.send(.satisfied)
        for _ in 0..<20 where store.snapshot.openAlertCount == 0 {
            await Task.yield()
            await controller.waitForInFlightRefresh()
        }

        // Reconnect transition triggered full pull since_revision=0 and surfaced the drift.
        #expect(await vault.cursors == [0, 0])
        #expect(store.snapshot.openAlertCount == 1)
        #expect(store.snapshot.hasConflictAlert)
        let item = try #require(store.snapshot.openReplicaTriageItems.first)
        #expect(item.key == key)
        #expect(item.revision == 2)
        #expect(item.iCloudCopy == "Minutes: 20")
        #expect(item.macVaultCopy == "Minutes: 50")

        controller.stop()
        #expect(monitor.stopCount == 1)
    }

    @Test @MainActor func connectivityControllerDoesNothingWhenReplicaIsOffByDefault() async {
        let monitor = FakePathMonitor()
        let controller = ReplicaConnectivityController(pathMonitor: monitor)
        let defaultStore = HealthV5Store()

        controller.attach(to: defaultStore)
        controller.setAppActive(true)
        controller.handleReachabilityChange(.unsatisfied)
        controller.handleReachabilityChange(.satisfied)
        await controller.waitForInFlightRefresh()

        #expect(monitor.startCount == 0)
        #expect(defaultStore.privateReplica == nil)
        #expect(defaultStore.snapshot.openAlertCount == 0)

        // Also verify with an attached but disabled replica (enabled = false).
        let cloud = FakeCloud()
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let disabledStore = HealthV5Store(
            privateReplica: PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: false)
        )
        let disabledController = ReplicaConnectivityController(pathMonitor: monitor)
        disabledController.attach(to: disabledStore)
        disabledController.setAppActive(true)
        disabledController.handleReachabilityChange(.unsatisfied)
        disabledController.handleReachabilityChange(.satisfied)
        await disabledController.waitForInFlightRefresh()

        #expect(monitor.startCount == 0)
        #expect(await cloud.reads == 0)
        #expect(await vault.cursors.isEmpty)
        #expect(disabledStore.snapshot.openAlertCount == 0)
    }

    @Test @MainActor func recheckClearsTriageCleanlyOnceVaultAdvancesRevision() async throws {
        let cloud = FakeCloud()
        let diverged = #"{"id":"w","revision":1,"minutes":30}"#
        let vault = SyntheticVault([0: delta(0, 1, workouts: row)])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        let store = HealthV5Store(privateReplica: replica)

        #expect(await store.refreshPrivateReplica() == .current(1))
        await vault.setReplies([0: delta(0, 1, workouts: diverged)])
        let expected = ReplicaMismatch(
            key: key,
            revision: 1,
            iCloudCopy: "Minutes: 20",
            macVaultCopy: "Minutes: 30"
        )
        #expect(await store.recheckPrivateReplicaOnReconnect() == .needsTriage([expected]))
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

    // MARK: - Recursive Nested Diff Summaries

    @Test func replicaComparisonHidesIdentifiersAndSerializedValues() async throws {
        let cloud = FakeCloud()
        let stored = #"{"id":"record-key","revision":1,"gym_id":"gym-key","plan":{"id":"plan-key","minutes":25},"notes":"{\"private\":1}"}"#
        let remote = #"{"id":"record-key","revision":1,"gym_id":"other-key","plan":{"id":"second-key","minutes":45},"notes":"[1,2]"}"#
        let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 1, workouts: stored))
        try await cloud.save(snapshot, matching: nil)
        let vault = SyntheticVault([0: delta(0, 1, workouts: remote)])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        guard case .needsTriage(let items) = await replica.refresh() else {
            Issue.record("Expected a same-revision mismatch")
            return
        }
        let item = try #require(items.first)
        #expect(item.key.id == "record-key")
        #expect(item.iCloudCopy.contains("25"))
        #expect(item.macVaultCopy.contains("45"))
        for label in [item.iCloudCopy, item.macVaultCopy] {
            #expect(!label.contains("-key"))
            #expect(!label.contains("{"))
            #expect(!label.contains("["))
        }
    }

    @Test func routineAndWorkoutPlanLiftsNestedMismatchShowsActualValuesNotItemCounts() async throws {
        // 1. Saved routine with 1 lift on both sides differing ONLY in nested reps and load.
        do {
            let cloud = FakeCloud()
            let storedRoutine = #"{"id":"r-1","revision":1,"name":"Upper A","lifts":[{"exercise":"Bench Press","sets":3,"reps":5,"load":185}]}"#
            let vaultRoutine = #"{"id":"r-1","revision":1,"name":"Upper A","lifts":[{"exercise":"Bench Press","sets":3,"reps":8,"load":195}]}"#
            let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 1, routines: storedRoutine))
            try await cloud.save(snapshot, matching: nil)

            let replica = PrivateReplica(vaultID: id, vault: SyntheticVault([0: delta(0, 1, routines: vaultRoutine)]), store: cloud, enabled: true)
            let status = await replica.refresh()
            guard case .needsTriage(let mismatches) = status else {
                Issue.record("Expected needsTriage, got \(status)")
                return
            }
            let mismatch = try #require(mismatches.first)
            #expect(mismatches.count == 1)
            #expect(mismatch.key == ReplicaSnapshot.Key(kind: .routine, id: "r-1"))
            #expect(mismatch.iCloudCopy != mismatch.macVaultCopy)
            #expect(!mismatch.iCloudCopy.contains("1 items"))
            #expect(!mismatch.macVaultCopy.contains("1 items"))
            #expect(mismatch.iCloudCopy.contains("#1"))
            #expect(mismatch.iCloudCopy.contains("Bench Press"))
            #expect(mismatch.iCloudCopy.contains("185"))
            #expect(mismatch.iCloudCopy.contains("5"))
            #expect(mismatch.macVaultCopy.contains("#1"))
            #expect(mismatch.macVaultCopy.contains("Bench Press"))
            #expect(mismatch.macVaultCopy.contains("195"))
            #expect(mismatch.macVaultCopy.contains("8"))
        }

        // 2. Workout with plan.lifts (same array count = 1) differing ONLY in nested reps and load.
        do {
            let cloud = FakeCloud()
            let storedWorkout = #"{"id":"w-plan","revision":2,"minutes":45,"plan":{"name":"Push Day","lifts":[{"exercise":"Bench Press","sets":3,"reps":5,"load":185}]}}"#
            let vaultWorkout = #"{"id":"w-plan","revision":2,"minutes":45,"plan":{"name":"Push Day","lifts":[{"exercise":"Bench Press","sets":3,"reps":8,"load":195}]}}"#
            let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 2, workouts: storedWorkout))
            try await cloud.save(snapshot, matching: nil)

            let replica = PrivateReplica(vaultID: id, vault: SyntheticVault([0: delta(0, 2, workouts: vaultWorkout)]), store: cloud, enabled: true)
            let status = await replica.refresh()
            guard case .needsTriage(let mismatches) = status else {
                Issue.record("Expected needsTriage, got \(status)")
                return
            }
            let mismatch = try #require(mismatches.first)
            #expect(mismatches.count == 1)
            #expect(mismatch.key == ReplicaSnapshot.Key(kind: .workout, id: "w-plan"))
            #expect(mismatch.iCloudCopy != mismatch.macVaultCopy)
            #expect(!mismatch.iCloudCopy.contains("1 items"))
            #expect(!mismatch.macVaultCopy.contains("1 items"))
            #expect(mismatch.iCloudCopy.contains("Bench Press"))
            #expect(mismatch.iCloudCopy.contains("185"))
            #expect(mismatch.iCloudCopy.contains("5"))
            #expect(mismatch.macVaultCopy.contains("Bench Press"))
            #expect(mismatch.macVaultCopy.contains("195"))
            #expect(mismatch.macVaultCopy.contains("8"))
        }

        // 3. Array length mismatch (1 lift vs 2 lifts) shows added lift's name, load, and reps.
        do {
            let cloud = FakeCloud()
            let oneLift = #"{"id":"r-len","revision":3,"name":"Upper B","lifts":[{"exercise":"Bench Press","sets":3,"reps":5,"load":185}]}"#
            let twoLifts = #"{"id":"r-len","revision":3,"name":"Upper B","lifts":[{"exercise":"Bench Press","sets":3,"reps":5,"load":185},{"exercise":"Incline Dumbbell Press","sets":4,"reps":10,"load":70}]}"#
            let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 3, routines: oneLift))
            try await cloud.save(snapshot, matching: nil)

            let replica = PrivateReplica(vaultID: id, vault: SyntheticVault([0: delta(0, 3, routines: twoLifts)]), store: cloud, enabled: true)
            let status = await replica.refresh()
            guard case .needsTriage(let mismatches) = status else {
                Issue.record("Expected needsTriage, got \(status)")
                return
            }
            let mismatch = try #require(mismatches.first)
            #expect(mismatch.iCloudCopy != mismatch.macVaultCopy)
            #expect(!mismatch.iCloudCopy.contains("items"))
            #expect(!mismatch.macVaultCopy.contains("items"))
            #expect(mismatch.iCloudCopy.contains("#2"))
            #expect(mismatch.macVaultCopy.contains("#2"))
            #expect(mismatch.macVaultCopy.contains("Incline Dumbbell Press"))
            #expect(mismatch.macVaultCopy.contains("70"))
            #expect(mismatch.macVaultCopy.contains("10"))
            #expect(mismatch.macVaultCopy.contains("4"))
        }

        // 4. Removed routine with nested lifts shows full nested lifts on iCloud side and preserves Mac vault removal label.
        do {
            let cloud = FakeCloud()
            let storedRoutine = #"{"id":"r-del","revision":1,"name":"Legs","lifts":[{"exercise":"Back Squat","sets":3,"reps":5,"load":225}]}"#
            let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 1, routines: storedRoutine))
            try await cloud.save(snapshot, matching: nil)

            let replica = PrivateReplica(vaultID: id, vault: SyntheticVault([0: delta(0, 1)]), store: cloud, enabled: true)
            let status = await replica.refresh()
            guard case .needsTriage(let mismatches) = status else {
                Issue.record("Expected needsTriage, got \(status)")
                return
            }
            let mismatch = try #require(mismatches.first)
            #expect(!mismatch.iCloudCopy.contains("1 items"))
            #expect(mismatch.iCloudCopy.contains("Back Squat"))
            #expect(mismatch.iCloudCopy.contains("225"))
            #expect(mismatch.iCloudCopy.contains("5"))
            #expect(mismatch.macVaultCopy == "Removed in Mac vault")
        }
    }

    @Test func mismatchRetainsAllDifferingKeysBeyondFourIncludingNestedObjectsAndScalarArrays() async throws {
        let cloud = FakeCloud()
        let storedGym = """
        {"id":"g-1","revision":2,
         "name":"Home Garage",
         "unit":"lb",
         "single_dumbbell":false,
         "use_plate_increments":false,
         "equipment":["barbell","dumbbell"],
         "bar_plates":[45,25,10],
         "bar_range":{"minimum":45,"maximum":315,"increment":5,"available":true,"name":"Standard Bar","unit":"lb"}}
        """
        let vaultGym = """
        {"id":"g-1","revision":2,
         "name":"Downtown Club",
         "unit":"kg",
         "single_dumbbell":true,
         "use_plate_increments":true,
         "equipment":["barbell","dumbbell","cable"],
         "bar_plates":[20,10,5,2.5],
         "bar_range":{"minimum":20,"maximum":220,"increment":2.5,"available":false,"name":"Competition Bar","unit":"kg"}}
        """
        let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 2, gyms: storedGym))
        try await cloud.save(snapshot, matching: nil)

        let replica = PrivateReplica(vaultID: id, vault: SyntheticVault([0: delta(0, 2, gyms: vaultGym)]), store: cloud, enabled: true)
        let status = await replica.refresh()
        guard case .needsTriage(let mismatches) = status else {
            Issue.record("Expected needsTriage, got \(status)")
            return
        }
        let mismatch = try #require(mismatches.first)
        #expect(mismatch.key == ReplicaSnapshot.Key(kind: .gym, id: "g-1"))
        #expect(mismatch.iCloudCopy != mismatch.macVaultCopy)
        #expect(!mismatch.iCloudCopy.contains("…"))
        #expect(!mismatch.macVaultCopy.contains("…"))
        #expect(!mismatch.iCloudCopy.contains("items"))
        #expect(!mismatch.macVaultCopy.contains("items"))

        // Every one of the 7 top-level keys AND all 6 nested bar_range keys must be present!
        let expectedICloudTokens = [
            "Bar plates: 45, 25, 10",
            "Available: Yes",
            "Increment: 5",
            "Maximum: 315",
            "Minimum: 45",
            "Name: Standard Bar",
            "Unit: lb",
            "Equipment: barbell, dumbbell",
            "Name: Home Garage",
            "Single dumbbell: No",
            "Use plate increments: No"
        ]
        let expectedMacVaultTokens = [
            "Bar plates: 20, 10, 5, 2.5",
            "Available: No",
            "Increment: 2.5",
            "Maximum: 220",
            "Minimum: 20",
            "Name: Competition Bar",
            "Unit: kg",
            "Equipment: barbell, dumbbell, cable",
            "Name: Downtown Club",
            "Single dumbbell: Yes",
            "Use plate increments: Yes"
        ]
        for token in expectedICloudTokens {
            #expect(mismatch.iCloudCopy.contains(token), "Missing iCloud token: \(token) in \(mismatch.iCloudCopy)")
        }
        for token in expectedMacVaultTokens {
            #expect(mismatch.macVaultCopy.contains(token), "Missing Mac vault token: \(token) in \(mismatch.macVaultCopy)")
        }
    }

    @Test func longStringOver159CharactersShowsFullDistinctTailWithoutTruncation() async throws {
        let sharedPrefix = String(repeating: "session-note-block-", count: 10) // 190 chars (> 170 and > 159)
        let iCloudTail = "icloud-tail-delta-alpha"
        let macVaultTail = "macvault-tail-delta-omega"
        let iCloudNotes = sharedPrefix + iCloudTail
        let macVaultNotes = sharedPrefix + macVaultTail
        #expect(iCloudNotes.count > 200)
        #expect(macVaultNotes.count > 200)

        let cloud = FakeCloud()
        let storedWorkout = #"{"id":"w-long","revision":1,"minutes":45,"notes":"\#(iCloudNotes)"}"#
        let vaultWorkout = #"{"id":"w-long","revision":1,"minutes":45,"notes":"\#(macVaultNotes)"}"#
        let snapshot = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 1, workouts: storedWorkout))
        try await cloud.save(snapshot, matching: nil)

        let replica = PrivateReplica(vaultID: id, vault: SyntheticVault([0: delta(0, 1, workouts: vaultWorkout)]), store: cloud, enabled: true)
        let status = await replica.refresh()
        guard case .needsTriage(let mismatches) = status else {
            Issue.record("Expected needsTriage, got \(status)")
            return
        }
        let mismatch = try #require(mismatches.first)
        #expect(mismatch.iCloudCopy != mismatch.macVaultCopy)
        #expect(!mismatch.iCloudCopy.contains("…"))
        #expect(!mismatch.macVaultCopy.contains("…"))
        #expect(mismatch.iCloudCopy == "Notes: \(iCloudNotes)")
        #expect(mismatch.macVaultCopy == "Notes: \(macVaultNotes)")
        #expect(mismatch.iCloudCopy.hasSuffix(iCloudTail))
        #expect(mismatch.macVaultCopy.hasSuffix(macVaultTail))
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
        #expect(store.snapshot.openReplicaTriageItems.first?.iCloudCopy == "Minutes: 45")
        #expect(store.snapshot.openReplicaTriageItems.first?.macVaultCopy == "Minutes: 52")
    }

    @Test func iCloudTombstoneVsLiveMacVaultRowAtSameRevisionSurfacesBothLabels() async throws {
        let cloud = FakeCloud()
        let tombstoneAtRev2 = #"{"entity_type":"workout","entity_id":"w","deleted_revision":2,"pre_delete_snapshot":{"notes":"private"}}"#
        let storedTombstone = try ReplicaSnapshot(vaultID: id).advancing(with: delta(0, 2, tombstones: tombstoneAtRev2))
        try await cloud.save(storedTombstone, matching: nil)

        let liveVaultRow = #"{"id":"w","revision":2,"minutes":40}"#
        let vault = SyntheticVault([0: delta(0, 2, workouts: liveVaultRow)])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)

        let expected = ReplicaMismatch(
            key: key,
            revision: 2,
            iCloudCopy: "Removed in iCloud",
            macVaultCopy: "Minutes: 40"
        )
        #expect(await replica.refresh() == .needsTriage([expected]))
        #expect(await cloud.version?.snapshot == storedTombstone)
    }
    #endif

    @Test func cardioAndRestDayPlanOverridesSurvivePrivateReplicaRoundTrip() async throws {
        struct PreferenceRecord: Decodable {
            let scope: String
            let pref_key: String
            let value: DayPlanOverride
        }

        let cloud = FakeCloud()
        let cardioPref = #"{"scope":"setting","pref_key":"day_plan_override","value":{"date":"2026-06-15","kind":"cardio","secret":"drop-me"},"revision":1}"#
        let restPref = #"{"scope":"setting","pref_key":"day_plan_override","value":{"date":"2026-06-15","kind":"rest"},"revision":2}"#
        let clearTombstone = #"{"entity_type":"preference","entity_id":"setting:day_plan_override","deleted_revision":3}"#

        let vault = SyntheticVault([
            0: delta(0, 1, preferences: cardioPref),
            1: delta(1, 2, preferences: restPref),
            2: delta(2, 3, tombstones: clearTombstone)
        ])
        let replica = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        let prefKey = ReplicaSnapshot.Key(kind: .preference, id: "setting:day_plan_override")

        // 1. Cardio override round-trips through PrivateReplica + FakeCloud JSON encoding while stripping unknown keys
        #expect(await replica.refresh() == .current(1))
        let cardioPayload = try #require(await replica.cached(atLeast: 1)?.rows[prefKey]?.payload)
        let cardioJSON = String(decoding: cardioPayload, as: UTF8.self)
        #expect(!cardioJSON.contains("drop-me"))
        let decodedCardio = try JSONDecoder().decode(PreferenceRecord.self, from: cardioPayload)
        #expect(decodedCardio.value == DayPlanOverride(date: "2026-06-15", kind: .cardio))

        // 2. Switching to Rest override round-trips cleanly to .rest
        #expect(await replica.refresh() == .current(2))
        let restPayload = try #require(await replica.cached(atLeast: 2)?.rows[prefKey]?.payload)
        let decodedRest = try JSONDecoder().decode(PreferenceRecord.self, from: restPayload)
        #expect(decodedRest.value == DayPlanOverride(date: "2026-06-15", kind: .rest))

        // 3. Tombstone clears override when user switches back to strength
        #expect(await replica.refresh() == .current(3))
        let clearedRow = try #require(await replica.cached(atLeast: 3)?.rows[prefKey])
        #expect(clearedRow.revision == 3)
        #expect(clearedRow.payload == nil)
    }

    @Test func dayPlanOverrideInvalidKindAndInvalidTombstoneDateFailClosed() throws {
        let invalidKindPayload = Data("""
        {"since_revision":0,"current_revision":1,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],
         "day_plan_overrides":[{"date":"2026-06-15","kind":"swimming","revision":1}],
         "triage_decisions":[],"tombstones":[]}
        """.utf8)
        #expect(throws: ReplicaError.self) {
            try ReplicaSnapshot(vaultID: id).advancing(with: invalidKindPayload)
        }

        let invalidTombstoneDatePayload = Data("""
        {"since_revision":0,"current_revision":1,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],"day_plan_overrides":[],
         "triage_decisions":[],
         "tombstones":[{"entity_type":"day_plan_override","entity_id":"2026-02-30","deleted_revision":1}]}
        """.utf8)
        #expect(throws: ReplicaError.self) {
            try ReplicaSnapshot(vaultID: id).advancing(with: invalidTombstoneDatePayload)
        }
    }

    @Test func deletedDayPlanOverrideStaysDeletedAcrossIncrementalPullsAndReconnectReconciling() async throws {
        let overrideKey = ReplicaSnapshot.Key(kind: .dayPlanOverride, id: "2026-06-15")
        let liveRev1 = Data("""
        {"since_revision":0,"current_revision":1,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],
         "day_plan_overrides":[{"date":"2026-06-15","kind":"cardio","revision":1}],
         "triage_decisions":[],"tombstones":[]}
        """.utf8)
        let deletedRev2 = Data("""
        {"since_revision":1,"current_revision":2,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],"day_plan_overrides":[],
         "triage_decisions":[],
         "tombstones":[{"entity_type":"day_plan_override","entity_id":"2026-06-15","deleted_revision":2}]}
        """.utf8)
        let emptyFullPullRev3 = Data("""
        {"since_revision":0,"current_revision":3,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],"day_plan_overrides":[],
         "triage_decisions":[],"tombstones":[]}
        """.utf8)
        let staleResurrectionAtRev2 = Data("""
        {"since_revision":0,"current_revision":2,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],
         "day_plan_overrides":[{"date":"2026-06-15","kind":"cardio","revision":2}],
         "triage_decisions":[],"tombstones":[]}
        """.utf8)
        let staleIncrementalRev1 = Data("""
        {"since_revision":2,"current_revision":3,"workouts":[],"sets":[],"gyms":[],
         "preferences":[],"routines":[],"reviews":[],
         "day_plan_overrides":[{"date":"2026-06-15","kind":"cardio","revision":1}],
         "triage_decisions":[],"tombstones":[]}
        """.utf8)

        let snap1 = try ReplicaSnapshot(vaultID: id).advancing(with: liveRev1)
        #expect(snap1.rows[overrideKey]?.payload != nil)

        let snap2 = try snap1.advancing(with: deletedRev2)
        let tombRow = try #require(snap2.rows[overrideKey])
        #expect(tombRow.revision == 2)
        #expect(tombRow.payload == nil)

        // Stale incremental pull with rev 1 live row must fail closed and never resurrect.
        #expect(throws: ReplicaError.self) {
            try snap2.advancing(with: staleIncrementalRev1)
        }

        // Reconnect full pull where Vault has compacted/absent tombstone keeps deleted (no resurrection, no spurious mismatch).
        let reconciledClean = try snap2.reconciling(with: emptyFullPullRev3)
        let keptTombstone = try #require(reconciledClean.rows[overrideKey])
        #expect(keptTombstone.revision == 2)
        #expect(keptTombstone.payload == nil)

        // Reconnect full pull where Vault contradicts with a live row at same revision 2 flags mismatch and NEVER resurrects.
        do {
            _ = try snap2.reconciling(with: staleResurrectionAtRev2)
            Issue.record("Expected ReplicaError.mismatch when vault contradicts tombstoned day_plan_override")
        } catch ReplicaError.mismatch(let mismatches) {
            #expect(mismatches.count == 1)
            #expect(mismatches.first?.key == overrideKey)
            #expect(mismatches.first?.iCloudCopy == "Removed in iCloud")
        }
    }
}
