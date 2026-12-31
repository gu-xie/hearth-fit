import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

private func delta(_ since: Int, _ revision: Int, workouts: String = "", tombstones: String = "") -> Data {
    Data("""
    {"since_revision":\(since),"current_revision":\(revision),"workouts":[\(workouts)],
     "sets":[],"gyms":[],"preferences":[],"routines":[],"reviews":[],"triage_decisions":[],
     "tombstones":[\(tombstones)]}
    """.utf8)
}

private actor SyntheticVault: ReplicaVault {
    let replies: [Int64: Data]
    private(set) var cursors: [Int64] = []
    init(_ replies: [Int64: Data]) { self.replies = replies }
    func trainingPull(sinceRevision: Int64) throws -> Data {
        cursors.append(sinceRevision)
        guard let reply = replies[sinceRevision] else { throw ReplicaError.unavailable }
        return reply
    }
}

private actor FakeCloud: ReplicaStore {
    var version: ReplicaVersion?
    var competitor: ReplicaSnapshot?
    private(set) var reads = 0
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
        let vault = SyntheticVault([0: delta(0, 1, workouts: row), 1: delta(1, 2, tombstones: marker)])
        let sync = PrivateReplica(vaultID: id, vault: vault, store: cloud, enabled: true)
        #expect(await sync.refresh() == .current(1))
        await cloud.disconnect(true)
        #expect(await sync.refresh() == .deferred)
        #expect(await sync.cached(atLeast: 0) == nil)
        await cloud.disconnect(false)
        await cloud.failNextWrite()
        #expect(await sync.refresh() == .deferred)
        #expect(await sync.cached(atLeast: 0)?.revision == 1)
        #expect(await sync.refresh() == .current(2))
        #expect(await vault.cursors == [0, 1, 1])
        #expect(await sync.cached(atLeast: 2)?.rows[key]?.revision == 2)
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
}
