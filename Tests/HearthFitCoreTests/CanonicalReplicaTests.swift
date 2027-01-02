import CryptoKit
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

private struct Vectors {
    typealias Object = [String: Any]
    let root = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().appending(path: "docs/sync/fixtures/canonical-v1")

    func json(_ name: String) throws -> Any {
        try JSONSerialization.jsonObject(with: Data(contentsOf: root.appending(path: name + ".json")))
    }
    func pages(_ operation: ReplicaRequest.Operation) throws -> [(ReplicaRequest, CanonicalPage)] {
        let exchanges = try #require(json(operation.rawValue) as? [Object])
        return try exchanges.map {
            let bytes = try JSONSerialization.data(withJSONObject: $0["response"]!, options: [.sortedKeys])
            return (ReplicaRequest(operation: operation, cursor: $0["cursor"] as? String), try CanonicalPage(bytes))
        }
    }
    func verify(_ projection: ReplicaProjection, _ operation: ReplicaRequest.Operation) throws {
        let expected = try #require(json("expected") as? Object)
        let state = try #require(expected[operation.rawValue] as? Object)
        let screens = try #require(state["screens"] as? [String: Object])
        for screen in ReplicaProjection.Screen.allCases {
            let fixture = try #require(screens[screen.rawValue])
            let digest = projection.hash(screen)
            #expect(digest == fixture["sha256"] as? String)
            if screen == .snapshot { print("iOS \(operation.rawValue) revision \(projection.revision) SHA256 \(digest)") }
            if let totals = fixture["totals"] as? [String: Int] {
                let workouts = projection.rows(screen).compactMap(\.workout)
                #expect(workouts.count == totals["workouts"])
                #expect(Set(workouts.map(\.date)).count == totals["active_days"])
                #expect(workouts.reduce(0) { $0 + Int($1.activeMs) } == totals["active_ms"])
            }
        }
    }
}

private struct TestDatabase {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    var file: URL { dir.appending(path: "canonical.sqlite") }
    let key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
    func open() throws -> CanonicalReplica { try CanonicalReplica(ReplicaDatabase(file: file, key: key)) }
    func remove() { try? FileManager.default.removeItem(at: dir) }
}

@Test func canonicalReplicaWireAndGeneralDecoderAgree() throws {
    // Exercise the exact compact order emitted by the server. The contract
    // fixtures also have reordered names, escaped text and sleep stages.
    let vectors = Vectors()
    let pages = try vectors.pages(.snapshot)
    let mutations = pages.flatMap { $0.1.rows }
    let rows = mutations.compactMap { row -> String? in
        guard row.kind == .workout, let data = row.json?.replacingOccurrences(of: "café", with: "cafe") else { return nil }
        return #"{"revision":\#(row.revision),"kind":"workout","id":\#(CanonicalJSON.quote(row.id)),"data":\#(data),"replaced_by":null}"#
    }
    let wire = #"{"version":1,"revision":10,"reporting_time_zone":"UTC","records":[\#(rows.joined(separator: ","))],"next_cursor":null,"changes_cursor":"ten"}"#
    let fast = try CanonicalPage(Data(wire.utf8))
    #expect(fast.validatedWire)
    #expect(!fast.rows.isEmpty)
    let general = try CanonicalPage(Data((" " + wire).utf8))
    #expect(!general.validatedWire)
    #expect(fast.rows.map(\.id) == general.rows.map(\.id))
    #expect(fast.rows.map(\.json) == general.rows.map(\.json))
    #expect(fast.rows.map(\.date) == general.rows.map(\.date))
    for invalid in [
        wire.replacingOccurrences(of: #""version":1"#, with: #""version":1,"version":1"#),
        wire.replacingOccurrences(of: #""active_ms":"#, with: #""active_ms":0,"active_ms":"#),
        wire.replacingOccurrences(of: #""active_ms":"#, with: #""active_ms":-"#),
        wire.replacingOccurrences(of: #""revision":10"#, with: #""revision":9007199254740992"#),
        String(wire.dropLast()),
    ] {
        let page = try? CanonicalPage(Data(invalid.utf8))
        #expect(page?.validatedWire != true)
    }
}

@Test func canonicalReplicaFixtureReplay() throws {
    let vectors = Vectors(), storage = TestDatabase()
    defer { storage.remove() }
    for operation in [ReplicaRequest.Operation.snapshot, .changes] {
        for (sent, page) in try vectors.pages(operation) {
            let replica = try storage.open()
            #expect(try replica.request == sent)
            let published = try replica.apply(page, for: sent)
            #expect(published == (page.next == nil))
            #expect(try !replica.apply(page, for: sent))
            if published {
                let view = try #require(try replica.read())
                try vectors.verify(view, operation)
                let date = try #require(VaultTrendsDateFormat.parseDay(view.today.date, calendar: view.calendar))
                for screen in [ReplicaProjection.Screen.week, .month, .year, .all] {
                    let ids = try replica.workoutIDs(view, screen: screen, through: date)
                    #expect(ids == Set(view.rows(screen).filter { $0.workout != nil }.map { Data($0.id.utf8) }))
                }
            } else {
                #expect(try replica.read()?.revision == (operation == .snapshot ? nil : 10))
            }
            replica.db.close()
        }
    }
    let start = ContinuousClock.now
    let replica = try storage.open()
    let projection = try #require(try replica.read())
    let duration = start.duration(to: .now)
    print("SQLCipher reopen to decoded combined history \(duration)")
    #expect(duration < .seconds(1))
    #expect(try replica.resolved("w2") == "w1")
    #expect(projection.rows(.all).first?.workout?.hr.meanBpm == 120)
    #expect(projection.lastNight(at: Date(timeIntervalSince1970: 1793620800)) == nil)
    replica.db.close()
    let bytes = try Data(contentsOf: storage.file)
    #expect(bytes.range(of: Data("SQLite format".utf8)) == nil)
    #expect(bytes.range(of: Data("health_connect".utf8)) == nil)
    #expect(throws: ReplicaFailure.self) { try ReplicaDatabase(file: storage.file, key: Data(repeating: 1, count: 32)) }
}

@Test func canonicalReplicaUnchangedReopenDoesNotWrite() throws {
    let storage = TestDatabase()
    defer { storage.remove() }
    let original = try storage.open()
    for (request, page) in try Vectors().pages(.snapshot) {
        try original.apply(page, for: request)
    }
    original.db.close()
    let replica = try storage.open()
    let request = try replica.request
    let bytes = try JSONSerialization.data(withJSONObject: [
        "version": 1, "revision": 10, "reporting_time_zone": "America/Chicago",
        "records": [], "next_cursor": NSNull(), "changes_cursor": try #require(request.cursor)
    ] as [String: Any])
    let page = try CanonicalPage(bytes)
    var called = false
    let done = try replica.apply(page, for: request) { called = true }
    #expect(done && called)
    let changes = try replica.db.query("SELECT total_changes()") { $0.int(0) }
    #expect(changes == [0])
    #expect(try replica.request == request)
}

@Test func canonicalReplicaAtomicFailure() throws {
    let storage = TestDatabase()
    defer { storage.remove() }
    let replica = try storage.open()
    let pages = try Vectors().pages(.snapshot)
    try replica.apply(pages[0].1, for: pages[0].0)
    try replica.db.execute("CREATE TRIGGER fail BEFORE INSERT ON published BEGIN SELECT RAISE(ABORT,'fixture'); END")
    #expect(throws: ReplicaFailure.self) { try replica.apply(pages[1].1, for: pages[1].0) }
    #expect(try replica.request == pages[1].0)
    #expect(try replica.read() == nil)
    try replica.db.execute("DROP TRIGGER fail")
    try replica.apply(pages[1].1, for: pages[1].0)
    try replica.expired(replica.request)
    try replica.apply(pages[0].1, for: pages[0].0)
    #expect(try replica.read()?.revision == 10)
    let raw = String(decoding: pages[1].1.raw, as: UTF8.self)
    for invalid in [raw.replacingOccurrences(of: "\"version\":1", with: "\"version\":1,\"version\":1"),
                    raw.replacingOccurrences(of: "\"revision\":10", with: "\"revision\":11"),
                    raw.replacingOccurrences(of: "\"active_ms\":1800000", with: "\"active_ms\":1800001")] {
        #expect(throws: ReplicaFailure.self) { try replica.apply(CanonicalPage(Data(invalid.utf8)), for: pages[1].0) }
        #expect(try replica.request == pages[1].0)
    }
}

@Test func canonicalReplicaPendingSurvivesRestartAndOnlyMatchedIdentityRetires() throws {
    let storage = TestDatabase()
    defer { storage.remove() }
    var replica = try storage.open()
    let vectors = Vectors()
    let pages = try vectors.pages(.snapshot)
    let id = UUID()
    let pending = HealthWorkout(id: id, title: "Local", activity: .walk, source: "Apple Health",
        startedAt: .distantPast, endedAt: .distantPast, duration: 60)
    try replica.enqueue([pending, pending], ecosystem: "apple_health")
    replica.db.close()
    replica = try storage.open()
    #expect(try replica.pending(HealthWorkout.self, ecosystem: "apple_health") == [pending])
    try replica.apply(pages[0].1, for: pages[0].0)
    try replica.apply(pages[1].1, for: pages[1].0)
    try vectors.verify(#require(try replica.read()), .snapshot)
    #expect(try replica.pending(HealthWorkout.self, ecosystem: "apple_health") == [pending])
    let updates = try vectors.pages(.changes)
    let raw = String(decoding: updates[0].1.raw, as: UTF8.self)
        .replacingOccurrences(of: "\"origin_record_id\":\"a\"", with: "\"origin_record_id\":\"\(id.uuidString)\"")
    try replica.apply(CanonicalPage(Data(raw.utf8)), for: updates[0].0)
    #expect(try replica.pending(HealthWorkout.self, ecosystem: "apple_health") == [pending])
    try replica.apply(updates[1].1, for: updates[1].0)
    try replica.enqueue([pending], ecosystem: "apple_health")
    #expect(try replica.pending(HealthWorkout.self, ecosystem: "apple_health").isEmpty)
    #expect(try replica.read()?.rows(.all).count == 1)
}

@Test func canonicalReplicaFaultSimulation() throws {
    // Seeded fault locations include process closure, interruption just before
    // cursor publication, duplicate deliveries and an expired change cursor.
    let vectors = Vectors()
    let exchanges = try vectors.pages(.snapshot) + vectors.pages(.changes)
    for seed in 1...12 {
        var state = UInt64(seed)
        func draw() -> UInt64 {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return state >> 32
        }
        let storage = TestDatabase()
        defer { storage.remove() }
        var replica = try storage.open()
        var visible: Int64?
        for (request, page) in exchanges {
            if draw().isMultiple(of: 2) {
                replica.db.close()
                replica = try storage.open()
            }
            #expect(try replica.request == request)
            #expect(try replica.read()?.revision == visible)
            if draw().isMultiple(of: 2) {
                let table = page.next == nil ? "published" : "transfer"
                try replica.db.execute("CREATE TEMP TRIGGER fail BEFORE INSERT ON \(table) BEGIN SELECT RAISE(ABORT,'test'); END")
                #expect(throws: ReplicaFailure.self) { try replica.apply(page, for: request) }
                replica.db.close()
                replica = try storage.open()
                #expect(try replica.request == request)
                #expect(try replica.read()?.revision == visible)
            }
            let terminal = try replica.apply(page, for: request)
            if terminal { visible = page.revision }
            if draw().isMultiple(of: 2) { #expect(try !replica.apply(page, for: request)) }
            #expect(try replica.read()?.revision == visible)
        }
        try replica.expired(replica.request)
        #expect(try replica.request == ReplicaRequest(operation: .snapshot, cursor: nil))
        try vectors.verify(#require(try replica.read()), .changes)
    }
}

@Test func canonicalReplicaRejectsUntrustedFieldsAndStaleToday() throws {
    let storage = TestDatabase()
    defer { storage.remove() }
    let replica = try storage.open()
    let pages = try Vectors().pages(.snapshot)
    let raw = String(decoding: pages[0].1.raw, as: UTF8.self)
    for replacement in ["1.0", "true", "9007199254740992"] {
        let input = raw.replacingOccurrences(of: "\"version\":1", with: "\"version\":\(replacement)")
        #expect(throws: (any Error).self) { try replica.apply(CanonicalPage(Data(input.utf8)), for: pages[0].0) }
        #expect(try replica.request == pages[0].0)
    }
    for (sent, page) in pages { try replica.apply(page, for: sent) }
    let view = try #require(try replica.read())
    let wake = Date(timeIntervalSince1970: 1793534400)
    #expect(view.lastNight(at: wake.addingTimeInterval(-1)) == nil)
    #expect(view.lastNight(at: wake)?.ecosystem == "health_connect")
    #expect(view.lastNight(at: wake.addingTimeInterval(24 * 3600)) == nil)
    #expect(view.lastNight(at: wake.addingTimeInterval(36 * 3600 + 1)) == nil)
    #expect(view.today.strainMilli == 74200)
    #expect(view.rows(.all).count == 2)
    #expect(view.rows(.muscles).count == 1)
    #expect(view.counts == ["hearth_fit": 1, "apple_health": 1, "health_connect": 1])
    let attributes = try storage.dir.resourceValues(forKeys: [.isExcludedFromBackupKey])
    #expect(attributes.isExcludedFromBackup == true)
}

@Test func canonicalReplicaPairingScopeIgnoresTokenRotation() {
    let device = E2EECrypto.generateKeypair()
    func pairing(vault: String, token: String, key: Curve25519.KeyAgreement.PrivateKey) -> ReplicaLocation {
        ReplicaLocation(SyncCredentials(baseURL: URL(string: "https://synthetic.invalid")!, deviceId: "test",
            deviceToken: token, vaultPubkeyHex: vault, devicePrivateKey: key))
    }
    let first = pairing(vault: "a", token: "1", key: device)
    #expect(first.file == pairing(vault: "a", token: "2", key: device).file)
    #expect(first.file != pairing(vault: "b", token: "1", key: device).file)
    #expect(first.file != pairing(vault: "a", token: "1", key: E2EECrypto.generateKeypair()).file)
}

private actor SyntheticFeed {
    let vault = E2EECrypto.generateKeypair()
    let device = E2EECrypto.generateKeypair()
    private var exchanges: [(ReplicaRequest, CanonicalPage)]
    private var interrupted = false
    private(set) var delivered: [ReplicaRequest] = []

    init() throws {
        let vectors = Vectors()
        exchanges = try vectors.pages(.snapshot) + vectors.pages(.changes)
    }

    nonisolated var transport: AppleVaultTransport {
        let credentials = SyncCredentials(baseURL: URL(string: "https://synthetic.invalid/phone")!,
            deviceId: "probe", deviceToken: "synthetic",
            vaultPubkeyHex: E2EECrypto.hexEncode(vault.publicKey.rawRepresentation), devicePrivateKey: device)
        return AppleVaultTransport(credentials: credentials) { try await self.send($0) }
    }

    func send(_ request: URLRequest) throws -> (Data, URLResponse) {
        let url = try #require(request.url)
        let (sent, page) = try #require(exchanges.first)
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        #expect(request.httpMethod == "GET")
        #expect(url.path == "/phone" + sent.path)
        #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
        #expect(request.value(forHTTPHeaderField: "Authorization") != nil)
        #expect(query == (sent.cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? []))
        if delivered.count == 1 && !interrupted {
            interrupted = true
            throw URLError(.networkConnectionLost)
        }
        delivered.append(sent)
        exchanges.removeFirst()
        let envelope = try E2EECrypto.sealAuthenticated(senderPrivateKey: vault,
            recipientPubkeyHex: E2EECrypto.hexEncode(device.publicKey.rawRepresentation), deviceId: "probe",
            method: "GET", path: sent.path, plaintext: page.raw)
        return (try JSONEncoder().encode(envelope), HTTPURLResponse(url: url, statusCode: 200,
                                                                   httpVersion: nil, headerFields: nil)!)
    }
}

@Test @MainActor func canonicalReplicaAuthenticatedPullProjectsCombinedScreens() async throws {
    let storage = TestDatabase()
    defer { storage.remove() }
    let feed = try SyntheticFeed()
    var channel = try ReplicaChannel(storage.open())
    await #expect(throws: URLError.self) { try await channel.pull(feed.transport, prior: nil) }
    channel.access { $0.db.close() }
    channel = try ReplicaChannel(storage.open())
    let snapshot = try await channel.pull(feed.transport, prior: nil)
    let changes = try await channel.pull(feed.transport, prior: snapshot)
    let expected = try Vectors().pages(.snapshot) + Vectors().pages(.changes)
    #expect(await feed.delivered == expected.map(\.0))
    for (projection, operation) in [(snapshot, ReplicaRequest.Operation.snapshot), (changes, .changes)] {
        try Vectors().verify(projection, operation)
        let date = try #require(VaultTrendsDateFormat.parseDay(projection.today.date, calendar: projection.calendar))
            .addingTimeInterval(18 * 3600)
        let health = HealthV5Store(clock: { date })
        health.applyReplica(projection, offline: true)
        let today = health.todayHealth(at: date)
        #expect(today.steps == projection.today.steps)
        #expect(today.recovery == projection.today.readiness)
        #expect(today.sleep?.night.session.endMs == projection.lastNight(at: date)?.endMs)
        #expect(today.replicaDay?.strainMilli == projection.today.strainMilli)
        let tomorrow = health.todayHealth(at: date.addingTimeInterval(86400))
        #expect(tomorrow.sleep == nil && tomorrow.recovery == nil)
        #expect(tomorrow.steps == nil && tomorrow.replicaDay == nil)
        #expect(tomorrow.snapshot.bedtime.targetTimeText == nil)
        #expect(health.snapshot.recordedSources.count == 3)
        #expect(health.snapshot.readiness.effectiveScore == projection.today.readiness)
        #expect(health.snapshot.connection == .offline)
        #expect(health.snapshot.activityLoad.steps == projection.today.steps)
        #expect(health.snapshot.activityLoad.totalLoad == projection.today.strainMilli.map { Double($0) / 1000 })
        #expect(health.sleepHistory.latest?.source == "Health Connect")
        #expect(health.sleepHistory.latest?.minutes == 480)
        if operation == .changes {
            #expect(health.snapshot.sleepSessions.isEmpty)
            #expect(health.snapshot.sleepUnavailableReason == "No sleep recorded last night")
        }
        let workouts = projection.records.compactMap { $0.workout?.display(id: $0.id, session: nil) }
        for (period, screen) in [(TrainingJourney.Period.month, ReplicaProjection.Screen.month),
                                 (.year, .year), (.all, .all)] {
            let selected = ReplicaSelection(projection, screen: screen, through: date, sessions: [], workouts: workouts)
            let journey = TrainingJourney(sessions: selected.sessions, imports: selected.workouts,
                period: period, search: "", at: date, calendar: projection.calendar, canonical: true)
            #expect(journey.entries.count == (operation == .snapshot ? 2 : 1))
            #expect(journey.localCount == 1)
            #expect(journey.days == 1)
            #expect(journey.elapsed == (operation == .snapshot ? 3600 : 1800))
        }
        health.clearReplica()
        #expect(health.snapshot.recordedSources.isEmpty && health.sleepHistory.days.isEmpty)
    }
}

#if os(macOS) && DEBUG && compiler(>=6.2)
import Darwin

/// Each worker receives exactly the page requested by the persisted cursor.
/// Kill with the SQLCipher handle still open so WAL recovery runs on restart.
private struct CrashFixture {
    let root: URL
    init(parent: pid_t) {
        root = FileManager.default.temporaryDirectory.appending(path: "replica-kill-\(parent)")
    }
    var keyFile: URL { root.appending(path: "fixture.key") }
    func open() throws -> CanonicalReplica {
        try CanonicalReplica(ReplicaDatabase(file: root.appending(path: "history.sqlite"), key: Data(contentsOf: keyFile)))
    }
    static func worker(before: Bool = false) throws {
        let fixture = CrashFixture(parent: getppid())
        let database = try fixture.open()
        let request = try database.request
        let exchanges = try Vectors().pages(.snapshot) + Vectors().pages(.changes)
        guard let (index, exchange) = exchanges.enumerated().first(where: { $0.element.0 == request }) else {
            throw ReplicaFailure.stalePage
        }
        if before {
            database.db.beforeCommit = {
                // Delivery can be asynchronous on Darwin. Never return to COMMIT.
                guard kill(getpid(), SIGKILL) == 0 else { fatalError("Could not signal fixture") }
                pause()
                fatalError("Fixture survived SIGKILL")
            }
        }
        try database.apply(exchange.1, for: request)
        guard !before else { throw ReplicaFailure.invalidPage }
        try withExtendedLifetime(database) {
            // An exclusive marker fails the worker on any page replay.
            try Data().write(to: fixture.root.appending(path: "committed-\(index)"), options: .withoutOverwriting)
            kill(getpid(), SIGKILL)
        }
    }
}

@Test func canonicalReplicaProcessDeath() async throws {
    let fixture = CrashFixture(parent: getpid())
    try FileManager.default.createDirectory(at: fixture.root, withIntermediateDirectories: false)
    defer { try? FileManager.default.removeItem(at: fixture.root) }
    let key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
    try key.write(to: fixture.keyFile, options: .withoutOverwriting)
    let exchanges = try Vectors().pages(.snapshot) + Vectors().pages(.changes)
    for i in exchanges.indices {
        await #expect(processExitsWith: .signal(SIGKILL)) {
            try CrashFixture.worker(before: true)
        }
        let rolledBack = try fixture.open()
        #expect(try rolledBack.request == exchanges[i].0)
        #expect(try rolledBack.read()?.revision == [nil, nil, 10, 10][i])
        rolledBack.db.close()
        await #expect(processExitsWith: .signal(SIGKILL)) {
            try CrashFixture.worker()
        }
        let db = try fixture.open()
        #expect(FileManager.default.fileExists(atPath: fixture.root.appending(path: "committed-\(i)").path))
        if i + 1 < exchanges.count { #expect(try db.request == exchanges[i + 1].0) }
        #expect(try db.read()?.revision == [nil, 10, 10, 12][i])
        db.db.close()
    }
    try Vectors().verify(#require(try fixture.open().read()), .changes)
    print("SQLCipher process death: 8 SIGKILLs, 4 unique pages, 0 replays")

    // Measure a new process through the actual Journal model. This includes
    // Swift Testing startup and teardown, but excludes iOS UI and Keychain.
    let start = ContinuousClock.now
    await #expect(processExitsWith: .success) {
        let db = try CrashFixture(parent: getppid()).open()
        guard let view = try db.read(),
              let date = VaultTrendsDateFormat.parseDay(view.today.date, calendar: view.calendar) else {
            throw ReplicaFailure.invalidPage
        }
        let ids = try db.workoutIDs(view, screen: .all, through: date)
        let workouts = view.records.compactMap { $0.workout?.display(id: $0.id, session: nil) }
        let selection = ReplicaSelection(view, screen: .all, through: date, sessions: [], workouts: workouts,
                                         indexedIDs: ids)
        let journey = TrainingJourney(sessions: selection.sessions, imports: selection.workouts, period: .all,
                                      search: "", at: date, calendar: view.calendar, canonical: true)
        guard view.revision == 12, journey.entries.count == 1, journey.elapsed == 1800,
              selection.workouts.first?.averageHeartRate == 120 else { throw ReplicaFailure.invalidPage }
    }
    print("Offline macOS process through Journal model: \(start.duration(to: .now))")
}
#endif
