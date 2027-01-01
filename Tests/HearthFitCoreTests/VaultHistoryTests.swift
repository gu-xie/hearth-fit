import CryptoKit
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

private struct HistoryFixture: Sendable {
    let vault = E2EECrypto.generateKeypair()
    let device = E2EECrypto.generateKeypair()
    var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return calendar
    }

    func credentials(_ base: String = "https://staging-app.hearthfit.app/phone") -> SyncCredentials {
        SyncCredentials(baseURL: URL(string: base)!, deviceId: "fixture", deviceToken: "synthetic",
                        vaultPubkeyHex: E2EECrypto.hexEncode(vault.publicKey.rawRepresentation),
                        devicePrivateKey: device)
    }

    func respond(_ request: URLRequest, with payload: [String: Any]) throws -> (Data, URLResponse) {
        let url = try #require(request.url)
        #expect(url.path.hasPrefix("/phone/api/v1/sync/"))
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer " + credentials().transportBearer)
        #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
        let path = String(url.path.dropFirst("/phone".count))
        let envelope = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: vault, recipientPubkeyHex: E2EECrypto.hexEncode(device.publicKey.rawRepresentation),
            deviceId: "fixture", method: try #require(request.httpMethod), path: path,
            plaintext: JSONSerialization.data(withJSONObject: payload))
        return (try JSONEncoder().encode(envelope), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
    }

    func reader(incomplete: Bool = false) -> VaultHistoryReader {
        let transport = AppleVaultTransport(credentials: credentials()) { request in
            let url = try #require(request.url)
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let format = VaultTrendsDateFormat.self
            #expect(request.httpMethod == "GET")
            var response: [String: Any] = ["vault_revision": 8, "read_only_health": true]
            if url.path.hasSuffix("/feed") {
                let winner: [String: Any] = [
                    "id": "winner-1", "start_ms": 1_798_718_400_000 as Int64, "duration_ms": 1800000,
                    "subtype": "walking", "primary_source_label": "Health Connect",
                    "source_keys": ["apple_health", "health_connect"], "attached_reviews": ["ignored"]
                ]
                response["canonical_workouts"] = [winner, winner]
                response["earliest_history_date"] = "2026-01-01"
            } else {
                let start = try #require(query.first { $0.name == "from" }?.value)
                let end = try #require(query.first { $0.name == "through" }?.value)
                var date = try #require(format.parseDay(start, calendar: calendar))
                let last = try #require(format.parseDay(end, calendar: calendar))
                response["from"] = start
                response["through"] = end
                response["tz_offset_minutes"] = 0
                response["sleep_goal_hours"] = 8
                response["is_estimate"] = true
                var days: [[String: Any]] = []
                while date <= last {
                    let key = format.formatDay(date, calendar: calendar)
                    var row: [String: Any] = ["date": key]
                    if url.path.hasSuffix("/trends") {
                        row["steps"] = key < "2026-12-25" ? 1000 : 2000
                    } else {
                        #expect(url.path.hasSuffix("/health/sleep"))
                        row["naps"] = []
                        if key == "2026-01-01" {
                            let session: [String: Any] = ["start_ms": date.healthMilliseconds,
                                "end_ms": date.healthMilliseconds + 900000, "asleep_duration_ms": 900000]
                            row["main_sleep"] = session
                            row["naps"] = [session]
                        }
                    }
                    days.append(row)
                    date = calendar.date(byAdding: .day, value: 1, to: date)!
                }
                #expect((1...90).contains(days.count))
                if incomplete && start == "2026-01-01" { days.removeLast() }
                response["days"] = days
            }
            return try respond(request, with: response)
        }
        return VaultHistoryReader(transport: transport, calendar: calendar)
    }
}

@MainActor private final class ReportClock {
    var date = Date(timeIntervalSince1970: 1_800_000_000)
    var importing = false
}

struct VaultHistoryTests {
    @Test func encryptedSleepReportSurvivesOfflineReopen() async throws {
        let fixture = HistoryFixture()
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent()
        let payload = try Data(contentsOf: root.appending(path: "vault/contracts/sleep-v2-night.json"))
        let date = try #require(VaultTrendsDateFormat.parseDay("2026-05-15", calendar: fixture.calendar))
            .addingTimeInterval(12 * 3600)
        let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
            let url = try #require(request.url)
            let parameters = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            #expect(request.httpMethod == "GET")
            #expect(url.path.hasSuffix("/canonical/health/sleep"))
            #expect(parameters.contains(URLQueryItem(name: "days", value: "90")))
            #expect(parameters.contains(URLQueryItem(name: "through", value: "2026-05-15")))
            #expect(parameters.contains(URLQueryItem(name: "sleep_goal_hours", value: "8.0")))
            let json = try #require(JSONSerialization.jsonObject(with: payload) as? [String: Any])
            return try fixture.respond(request, with: json)
        }
        let cache = try await transport.fetchSleepDetail(through: date, calendar: fixture.calendar, goal: SleepGoal())
        let response = try #require(try cache.response(for: fixture.credentials().vaultPubkeyHex))
        let history = SleepHistory(response, now: date, calendar: fixture.calendar, goal: 480,
                                   syncedAt: cache.syncedAt, offline: true)
        let night = try #require(history.latest)
        #expect(history.offline && !history.legacy)
        #expect(night.headline == response.days[0].headline)
        #expect(night.goalPercent == 92 && night.metric("efficiency_percent") == 80)
        #expect(night.segment(at: night.initialCursor)?.startMs == 1778817600000)
        #expect(night.vitals?.missing["oxygen_saturation"] != nil)
        #expect(SleepHistory(response, now: date.addingTimeInterval(-21600),
                             calendar: fixture.calendar, goal: 480).latest == nil)
    }

    @Test func fullYearUsesCanonicalWinnersAndRetainsOldSleep() async throws {
        let fixture = HistoryFixture()
        let end = try #require(VaultTrendsDateFormat.parseDay("2026-12-31", calendar: fixture.calendar))
        let snapshot = try await fixture.reader().read(through: end)
        #expect(snapshot.days.count == 365)
        #expect(Set(snapshot.days.map(\.id)).count == 365)
        #expect(snapshot.days.first?.id == "2026-12-31")
        #expect(snapshot.days.last?.id == "2026-01-01")
        #expect(snapshot.days.filter { $0.summary.steps == 2000 }.count == 7)
        #expect(snapshot.days.last?.mainSleep?.asleepDurationMs == 900000)
        #expect(snapshot.days.last?.naps.count == 1)
        #expect(snapshot.days.flatMap(\.workouts).map(\.primarySourceLabel) == ["Health Connect"])
        await #expect(throws: VaultTrendsError.invalidResponse) {
            try await fixture.reader(incomplete: true).read(through: end)
        }
    }

    @Test @MainActor func offlineSnapshotIsAuthenticatedScopedAndClearedOnRevocation() async throws {
        let fixture = HistoryFixture()
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let cache = VaultHistoryCache(file: folder.appending(path: "test.sealed"))
        let end = try #require(VaultTrendsDateFormat.parseDay("2026-12-31", calendar: fixture.calendar))
        let snapshot = try await fixture.reader().read(through: end)
        try cache.save(snapshot, using: fixture.credentials())
        let bytes = try Data(contentsOf: cache.file)
        #expect(bytes.range(of: Data("Health Connect".utf8)) == nil)
        #expect(bytes.range(of: Data("2026-01-01".utf8)) == nil)
        #expect(throws: (any Error).self) { try cache.load(using: HistoryFixture().credentials()) }
        let clock = ReportClock()
        let store = VaultHistoryStore(cache: cache, reports: VaultReportRefresh(now: { clock.date }))
        store.restore(using: fixture.credentials())
        let offline = AppleVaultTransport(credentials: fixture.credentials()) { _ in throw URLError(.notConnectedToInternet) }
        _ = await store.refresh(using: offline).value
        #expect(store.snapshot == snapshot)
        #expect(store.unavailable)
        let revoked = AppleVaultTransport(credentials: fixture.credentials()) { request in
            (Data(), HTTPURLResponse(url: request.url!, statusCode: 403, httpVersion: nil, headerFields: nil)!)
        }
        var revokedCalled = false
        store.onRevoked = { revokedCalled = true }
        clock.date.addTimeInterval(VaultReportRefresh.interval)
        _ = await store.refresh(using: revoked).value
        #expect(revokedCalled)
        #expect(store.snapshot == nil)
        #expect(!FileManager.default.fileExists(atPath: cache.file.path))
        try cache.save(snapshot, using: fixture.credentials())
        store.restore(using: fixture.credentials())
        let pending = store.refresh(using: fixture.reader().transport)
        store.clear()
        _ = await pending.value
        #expect(store.snapshot == nil)
        #expect(!FileManager.default.fileExists(atPath: cache.file.path))
    }

    @Test func progressOnlyGoesToAccountPhoneAndContainsCountsOnly() async throws {
        let fixture = HistoryFixture()
        var stream = HistoryProgress(total: 370)
        stream.acknowledge(250)
        let valid = AppleVaultTransport(credentials: fixture.credentials()) { request in
            let url = try #require(request.url)
            #expect(url.path == "/phone/history-progress")
            #expect(request.httpMethod == "POST")
            #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer " + fixture.credentials().transportBearer)
            let json = try #require(try JSONSerialization.jsonObject(with: request.httpBody!) as? [String: Any])
            #expect(Set(json.keys) == ["completed", "total", "finished"])
            #expect(json["completed"] as? Int == 250)
            #expect(json["total"] as? Int == 370)
            #expect(json["finished"] as? Bool == false)
            return (Data(), HTTPURLResponse(url: url, statusCode: 204, httpVersion: nil, headerFields: nil)!)
        }
        try await valid.report(stream)
        for base in ["https://vault.example.test/phone", "https://app.hearthfit.app/phone/other",
                     "https://app.hearthfit.app", "http://app.hearthfit.app/phone", "https://app.hearthfit.app/phone?x=1"] {
            let invalid = AppleVaultTransport(credentials: fixture.credentials(base)) { _ in
                Issue.record("Progress escaped the account route")
                throw AppleImportError.rejected
            }
            try await invalid.report(stream)
        }
    }

    @Test func interruptedUploadRetriesFromLastAuthenticatedReceipt() async throws {
        let fixture = HistoryFixture()
        let credentials = fixture.credentials()
        let record = AppleObservation(kind: .stepCount, id: "stable-origin", device: "synthetic-device", product: nil,
                                      source: "test.source", start: Date(timeIntervalSince1970: 1600000000),
                                      end: Date(timeIntervalSince1970: 1600000060), zone: fixture.calendar.timeZone,
                                      manual: false, payload: .quantity(123))
        var cursor = AppleCursor.fullHistory(bound: nil, previous: nil)
        cursor.history = HistoryProgress(total: 2)
        cursor.acknowledge(anchor: Data([1]), count: 1, kind: .stepCount)
        let checkpoint = try JSONEncoder().encode(cursor)
        let rejected = AppleVaultTransport(credentials: credentials) { request in
            try fixture.respond(request, with: ["read_only_health": true, "accepted_activity": 0])
        }
        await #expect(throws: AppleImportError.rejected) {
            try await cursor.uploading([record], removed: [], kind: .stepCount, anchor: Data([2]),
                                       sourceRevision: 1, using: rejected)
        }
        #expect(cursor.anchor == Data([1]))
        #expect(cursor.history?.completed == 1)
        let retry = AppleVaultTransport(credentials: credentials) { request in
            let body = try #require(request.httpBody)
            #expect(body.range(of: Data("stable-origin".utf8)) == nil)
            let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: body)
            #expect(envelope.version == 2)
            let plaintext = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: fixture.vault,
                expectedSenderPubkeyHex: E2EECrypto.hexEncode(fixture.device.publicKey.rawRepresentation),
                method: "POST", path: "/api/v1/sync/canonical/health", envelope: envelope)
            let json = try #require(try JSONSerialization.jsonObject(with: plaintext) as? [String: Any])
            let rows = try #require(json["activity_samples"] as? [[String: Any]])
            #expect(rows.first?["origin_record_id"] as? String == record.id)
            // Server committed the first attempt before the receipt was lost.
            return try fixture.respond(request, with: ["read_only_health": true, "ignored_stale": 1])
        }
        let restored = try JSONDecoder().decode(AppleCursor.self, from: checkpoint)
        let next = try await restored.uploading([record], removed: [], kind: .stepCount, anchor: Data([2]),
                                                sourceRevision: 1, using: retry)
        #expect(next.anchor == Data([2]))
        #expect(next.history?.completed == 2)
    }

    @Test func legacyMigrationResumeAndIncrementalAnchorsAreIndependent() throws {
        var old = AppleCursor.start(bound: nil, previous: nil)
        old.anchor = Data([42])
        let legacy = try JSONDecoder().decode(AppleCursor.self, from: JSONEncoder().encode(old))
        var cursor = AppleCursor.fullHistory(bound: nil, previous: legacy)
        #expect(cursor.since == .distantPast)
        #expect(cursor.anchor == nil)
        cursor.history = HistoryProgress(total: 300)
        cursor.acknowledge(anchor: Data([1]), count: 250, kind: .heartRate)
        let checkpoint = try JSONEncoder().encode(cursor)
        let restored = try JSONDecoder().decode(AppleCursor.self, from: checkpoint)
        var resumed = AppleCursor.fullHistory(bound: nil, previous: restored)
        let reset = resumed.prepareOneTimeCardioBackfill(for: .heartRate)
        #expect(!reset)
        #expect(resumed.anchor == Data([1]))
        #expect(resumed.history?.completed == 250)
        let restricted = AppleCursor.fullHistory(bound: Date(timeIntervalSince1970: 1), previous: restored)
        #expect(restricted.anchor == nil)
        resumed.acknowledge(anchor: Data([2]), count: 50, kind: .heartRate)
        #expect(resumed.history?.finished == false)
        resumed.acknowledge(anchor: Data([3]), count: 0, kind: .heartRate)
        #expect(resumed.history?.finished == true)
        resumed.acknowledge(anchor: Data([4]), count: 4, kind: .heartRate)
        #expect(resumed.history?.completed == 300)
        #expect(resumed.anchor == Data([4]))
        let streams: [AppleReadType: HistoryProgress] = [.heartRate: resumed.history!, .stepCount: cursor.history!]
        #expect(HistoryProgress.aggregate(streams, kinds: [.heartRate, .stepCount])?.completed == 550)
        #expect(HistoryProgress.aggregate(streams, kinds: [.heartRate, .stepCount])?.finished == false)
        #expect(HistoryProgress.aggregate(streams, kinds: [.heartRate])?.finished == true)
        #expect(HistoryProgress.aggregate(streams, kinds: [.heartRate], queueReady: false)?.finished == false)
        #expect(HistoryProgress.aggregate(streams, kinds: [.heartRate, .workout]) == nil)
    }
}

@Test func compressedPageSplitsBeforeCheckpointAndRequiresAuthenticatedReceipts() async throws {
    let fixture = HistoryFixture()
    let observations = (0..<2000).map { i in
        AppleObservation(kind: .heartRate, id: UUID().uuidString, device: "fixture", product: nil,
                         source: "test", start: Date(timeIntervalSince1970: Double(i)),
                         end: Date(timeIntervalSince1970: Double(i)), zone: .gmt, manual: false, payload: .quantity(75))
    }
    let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
        let body = try #require(request.httpBody)
        #expect(body.count < 256 * 1024)
        let plain = try E2EECrypto.openAuthenticated(
            recipientPrivateKey: fixture.vault, expectedSenderPubkeyHex: E2EECrypto.hexEncode(fixture.device.publicKey.rawRepresentation),
            method: "POST", path: "/api/v1/sync/canonical/health", envelope: JSONDecoder().decode(E2EEEnvelope.self, from: body))
        #expect(plain.prefix(4) == Data("HFZ1".utf8))
        let json = try (Data(plain.dropFirst(8)) as NSData).decompressed(using: .zlib) as Data
        #expect(plain[4..<8].reduce(0) { $0 * 256 + Int($1) } == json.count)
        let object = try JSONSerialization.jsonObject(with: json) as? [String: Any]
        let count = try #require((object?["heart_rate_samples"] as? [Any])?.count)
        if count > 1000 {
            return (Data(), HTTPURLResponse(url: try #require(request.url), statusCode: 413, httpVersion: nil, headerFields: nil)!)
        }
        #expect(count == 1000)
        return try fixture.respond(request, with: ["read_only_health": true, "accepted_heart_rate": count])
    }
    var cursor = AppleCursor.fullHistory(bound: nil, previous: nil)
    cursor.history = HistoryProgress(total: 2000)
    let next = try await cursor.uploading(observations, removed: [], kind: .heartRate, anchor: Data([1]),
                                          sourceRevision: 2, using: transport)
    #expect(next.history?.completed == 2000)
    #expect(next.anchor == Data([1]))
    #expect(cursor.anchor == nil)
}

private actor MockRelayPace {
    var active = 0
    var peak = 0
    var receipts = 0

    func waitForReceipt(expected: Int) async throws {
        active += 1
        defer { active -= 1 }
        peak = max(peak, active)
        // Let slow CI workers reach the same barrier before the mock RTT.
        let deadline = ContinuousClock.now.advanced(by: .seconds(10))
        while peak < expected && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(1))
        }
        try await Task.sleep(for: .milliseconds(250))
        receipts += 1
    }
}

@Test @MainActor func encryptedLaneThroughputAndBackpressure() async throws {
    let fixture = HistoryFixture()
    let kinds: [AppleReadType] = [.heartRate, .stepCount, .distanceWalkingRunning, .activeEnergyBurned]
    let lanes = try #require(BackfillLane.phases(kinds).first { $0.0 == .samples }?.1)
    let size = BackfillLane.pageSize(.heartRate)
    let inputs = (0..<(lanes.count * size)).map { i in
        AppleObservation(kind: lanes[i / size].kind, id: UUID().uuidString, device: "fixture", product: nil,
                         source: "test", start: Date(timeIntervalSince1970: Double(i)),
                         end: Date(timeIntervalSince1970: Double(i)), zone: .gmt, manual: false, payload: .quantity(75))
    }
    // Hold encoding and the fixture constant to isolate page size and concurrency.
    var runs = [(true, size), (false, size)]
    if ProcessInfo.processInfo.environment["HEARTH_BACKFILL_BASELINE"] == "1" {
        runs.insert(contentsOf: [(false, 250), (false, 2000), (true, 2000)], at: 0)
    }
    for (active, pageSize) in runs {
        let relay = MockRelayPace()
        let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
            let wire = try #require(request.httpBody)
            #expect(wire.count <= BatchEncoding.maxEnvelope)
            let plain = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: fixture.vault, expectedSenderPubkeyHex: E2EECrypto.hexEncode(fixture.device.publicKey.rawRepresentation),
                method: "POST", path: "/api/v1/sync/canonical/health", envelope: JSONDecoder().decode(E2EEEnvelope.self, from: wire))
            let json = try (Data(plain.dropFirst(8)) as NSData).decompressed(using: .zlib) as Data
            let row = try JSONSerialization.jsonObject(with: json) as? [String: Any]
            let heart = row?["heart_rate_samples"] as? [Any]
            let activity = row?["activity_samples"] as? [Any]
            let count = try #require((heart ?? activity)?.count)
            try await relay.waitForReceipt(expected: active ? 4 : 1)
            let accepted = heart == nil ? "accepted_activity" : "accepted_heart_rate"
            return try fixture.respond(request, with: ["read_only_health": true, accepted: count])
        }
        let start = ContinuousClock.now
        await BackfillScheduler.run(lanes, foreground: { active }) { lane in
            do {
                let index = try #require(lanes.firstIndex(of: lane))
                let slice = Array(inputs[(index * size)..<((index + 1) * size)])
                var cursor = AppleCursor.fullHistory(bound: nil, previous: nil)
                cursor.history = HistoryProgress(total: slice.count)
                for offset in stride(from: 0, to: size, by: pageSize) {
                    let page = Array(slice[offset..<min(offset + pageSize, size)])
                    cursor = try await cursor.uploading(page, removed: [], kind: lane.kind,
                        anchor: Data([UInt8(offset / pageSize)]), sourceRevision: 2, using: transport)
                }
                #expect(cursor.history?.completed == size)
            } catch { Issue.record("Synthetic upload failed") }
        }
        let time = start.duration(to: .now).components
        let seconds = Double(time.seconds) + Double(time.attoseconds) / 1e18
        let peak = await relay.peak
        #expect(peak == (active ? 4 : 1))
        #expect(await relay.receipts == inputs.count / pageSize)
        print("Mock relay lanes=\(peak) page=\(pageSize) rows=\(inputs.count) seconds=\(seconds) rows/s=\(Int(Double(inputs.count) / seconds))")
    }
}


private actor BusyRelay {
    private(set) var calls = 0
    func next() -> Int { calls += 1; return calls }
}

@Test func queuedPageRetriesOverloadWithoutAdvancingHistory() async throws {
    let fixture = HistoryFixture()
    let relay = BusyRelay()
    let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
        if await relay.next() == 1 {
            return (Data(), HTTPURLResponse(url: try #require(request.url), statusCode: 503,
                                            httpVersion: nil, headerFields: nil)!)
        }
        return try fixture.respond(request, with: ["read_only_health": true, "ignored_stale": 1])
    }
    let cursor = AppleCursor.fullHistory(bound: nil, previous: nil)
    let next = try await cursor.sending([], removed: [UUID()], kind: .stepCount,
                                        sourceRevision: 1, using: transport)
    #expect(await relay.calls == 2)
    #expect(next.anchor == nil)
    #expect(next.history == nil)
}

@Test func relayFailureRetriesOnlyTheUnacknowledgedPage() async throws {
    let fixture = HistoryFixture()
    let relay = BusyRelay()
    let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
        let wire = try #require(request.httpBody)
        let plain = try E2EECrypto.openAuthenticated(
            recipientPrivateKey: fixture.vault, expectedSenderPubkeyHex: E2EECrypto.hexEncode(fixture.device.publicKey.rawRepresentation),
            method: "POST", path: "/api/v1/sync/canonical/health", envelope: JSONDecoder().decode(E2EEEnvelope.self, from: wire))
        let json = try (Data(plain.dropFirst(8)) as NSData).decompressed(using: .zlib) as Data
        let page = try #require(JSONSerialization.jsonObject(with: json) as? [String: Any])
        let rows = try #require(page["activity_samples"] as? [[String: Any]])
        #expect(rows.count == 4000)
        if await relay.next() == 1 {
            return (Data(), HTTPURLResponse(url: try #require(request.url), statusCode: 500,
                                            httpVersion: nil, headerFields: nil)!)
        }
        return try fixture.respond(request, with: ["read_only_health": true, "accepted_activity": rows.count])
    }
    var cursor = AppleCursor.fullHistory(bound: nil, previous: nil)
    cursor.history = HistoryProgress(total: 0)
    cursor.acknowledge(anchor: Data([1]), count: 4000, kind: .stepCount)
    let checkpoint = try JSONEncoder().encode(cursor)
    let resumed = try JSONDecoder().decode(AppleCursor.self, from: checkpoint)
    let page = (0..<4000).map { i in
        AppleObservation(kind: .stepCount, id: UUID().uuidString, device: "fixture", product: nil,
            source: "test", start: Date(timeIntervalSince1970: Double(i)),
            end: Date(timeIntervalSince1970: Double(i + 1)), zone: .gmt, manual: false, payload: .quantity(1))
    }
    let next = try await resumed.uploading(page, removed: [], kind: .stepCount, anchor: Data([2]),
                                          sourceRevision: 1, using: transport)
    #expect(await relay.calls == 2)
    #expect(resumed.anchor == Data([1]))
    #expect(next.anchor == Data([2]))
    #expect(next.history?.completed == 8000)
}

@Test func interruptedWindowsCannotReportFinishing() throws {
    var pace = WindowPace()
    let kinds: [AppleReadType] = [.workout, .sleepAnalysis, .restingHeartRate, .heartRate, .stepCount,
                                 .activeEnergyBurned, .distanceWalkingRunning, .flightsClimbed]
    var ledgers: [AppleReadType: HistoryLedger] = [:]
    let lanes = BackfillLane.phases(kinds).flatMap(\.1)
    for lane in lanes.prefix(7) {
        var ledger = ledgers[lane.kind] ?? HistoryLedger(pivot: .now, bound: nil)
        var cursor = ledger.cursor(lane.window)
        cursor.history = HistoryProgress(total: 0)
        cursor.acknowledge(anchor: Data([1]), count: 0, kind: lane.kind)
        ledger.commit(cursor, for: lane.window)
        ledgers[lane.kind] = ledger
    }
    let progress = try #require(HistoryProgress.windowed(ledgers: ledgers, kinds: kinds, phase: .finishing,
        queueReady: false, pace: &pace, now: .now))
    #expect(progress.percent == 26)
    #expect(progress.phase == .samples)
    #expect(!progress.finished)
}

@Test @MainActor func sustainedRelayOutagePausesNewLanesAndRecoversFromCheckpoint() async throws {
    let fixture = HistoryFixture()
    let relay = BusyRelay()
    let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
        if await relay.next() <= 4 {
            return (Data(), HTTPURLResponse(url: try #require(request.url), statusCode: 503,
                                            httpVersion: nil, headerFields: nil)!)
        }
        return try fixture.respond(request, with: ["read_only_health": true, "ignored_stale": 1])
    }
    @MainActor final class Import {
        var retry = BackfillRetry()
        var ledger = HistoryLedger(pivot: .now, bound: nil)
        var started = 0
        let deletion = UUID()

        func upload(_ lane: BackfillLane, using transport: AppleVaultTransport) async {
            started += 1
            var cursor = ledger.cursor(lane.window)
            cursor.history = HistoryProgress(total: 0)
            do {
                let next = try await cursor.uploading([], removed: [deletion], kind: lane.kind,
                    anchor: Data([1]), sourceRevision: 1, using: transport)
                ledger.commit(next, for: lane.window)
            } catch BatchTransportError.busy {
                retry.interrupt()
            } catch { Issue.record("Unexpected upload failure") }
        }
    }
    let importer = Import()
    let lanes = BackfillLane.phases([.stepCount]).flatMap(\.1)
    func drain() async {
        importer.retry.beginPass()
        await BackfillScheduler.run(lanes, foreground: { false }, canStart: { !importer.retry.interrupted }) { lane in
            await importer.upload(lane, using: transport)
        }
    }
    await drain()
    #expect(importer.started == 1)
    #expect(importer.ledger.windows.isEmpty)
    #expect(await relay.calls == 4)
    #expect(importer.retry.nextDelay(draw: 1) == .seconds(5))
    await drain()
    #expect(importer.ledger.windows.count == lanes.count)
    #expect(importer.retry.nextDelay(draw: 1) == nil)
    for seconds in [5, 10, 20, 40, 80, 120, 120] {
        importer.retry.beginPass()
        importer.retry.interrupt()
        importer.retry.interrupt()
        #expect(importer.retry.nextDelay(draw: 1) == .seconds(seconds))
    }
}

@Test @MainActor func relayAndQuotaFailuresAreVisibleUntilAuthenticatedRecovery() async throws {
    let fixture = HistoryFixture()
    @MainActor final class Status {
        var retry = BackfillRetry()
        var messages: [String?] = []
        func update(_ unavailable: Bool) {
            retry.reportUnavailable(unavailable)
            messages.append(retry.message)
        }
    }
    let status = Status()
    let relay = BusyRelay()
    var transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
        let call = await relay.next()
        if call <= 3 {
            // The existing Worker returns 500. The updated Worker translates
            // duration exhaustion to 503. A rate limit may also return 429.
            let code = [500, 503, 429][call - 1]
            return (Data(), HTTPURLResponse(url: try #require(request.url), statusCode: code,
                                           httpVersion: nil, headerFields: nil)!)
        }
        return try fixture.respond(request, with: ["read_only_health": true, "ignored_stale": 1])
    }
    transport.onRelayStatus = { status.update($0) }
    var cursor = AppleCursor.fullHistory(bound: nil, previous: nil)
    cursor.history = HistoryProgress(total: 0)
    cursor.acknowledge(anchor: Data([1]), count: 7, kind: .stepCount)
    let resumed = try await cursor.uploading([], removed: [UUID()], kind: .stepCount, anchor: Data([2]),
                                             sourceRevision: 1, using: transport)
    let expected = "Relay unavailable, will retry"
    #expect(status.messages == [expected, expected, expected, nil])
    #expect(cursor.anchor == Data([1]))
    #expect(resumed.anchor == Data([2]))
    #expect(resumed.history?.completed == 8)
    for attempt in 0..<3 {
        let upper = 250 << attempt
        #expect(BackfillRetry.delay(milliseconds: upper, draw: 0) == .milliseconds(upper / 2))
        #expect(BackfillRetry.delay(milliseconds: upper, draw: 1) == .milliseconds(upper))
    }
    var retry = BackfillRetry()
    retry.interrupt()
    #expect(retry.nextDelay(draw: 0) == .milliseconds(2500))
    #expect(retry.nextDelay(draw: 0.5) == .milliseconds(7500))
    #expect(retry.message == expected)
}

private actor ReportRequests {
    private(set) var paths: [String] = []
    func record(_ request: URLRequest) { paths.append(request.url!.lastPathComponent) }
}

extension VaultHistoryTests {
    @Test @MainActor func sleepSharesOneReadAndBacksOffAfterRelayErrors() async throws {
        let fixture = HistoryFixture()
        let clock = ReportClock()
        let reports = VaultReportRefresh(now: { clock.date })
        reports.importing = { clock.importing }
        let requests = ReportRequests()
        let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
            await requests.record(request)
            let code = await requests.paths.count == 1 ? 429 : 503
            return (Data(), HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: nil, headerFields: nil)!)
        }
        var failures = 0
        func appear() -> Task<Bool, Never> {
            reports.refreshSleep(using: transport, through: clock.date, calendar: fixture.calendar, goal: SleepGoal()) {
                if case .failure = $0 { failures += 1 }
            }
        }
        clock.importing = true
        for _ in 0..<100 { _ = await appear().value }
        #expect(await requests.paths.isEmpty)
        clock.importing = false
        let callers = (0..<50).map { _ in appear() }
        #expect(Set(callers).count == 1)
        for caller in callers { #expect(await caller.value == false) }
        #expect(failures == 1)
        #expect(await requests.paths == ["sleep"])
        clock.date.addTimeInterval(299)
        _ = await appear().value
        #expect(await requests.paths.count == 1)
        clock.date.addTimeInterval(1)
        _ = await appear().value
        #expect(await requests.paths.count == 2)
        clock.date.addTimeInterval(599)
        _ = await appear().value
        #expect(await requests.paths.count == 2)
        clock.date.addTimeInterval(1)
        _ = await appear().value
        #expect(await requests.paths.count == 3)
    }

    @Test @MainActor func historyStopsBetweenReportsAndCoalescesOnResume() async throws {
        let fixture = HistoryFixture()
        let clock = ReportClock()
        let reports = VaultReportRefresh(now: { clock.date })
        reports.importing = { clock.importing }
        let requests = ReportRequests()
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = VaultHistoryStore(cache: VaultHistoryCache(file: folder.appending(path: "history")), reports: reports)
        let source = fixture.reader().transport
        let transport = AppleVaultTransport(credentials: fixture.credentials()) { request in
            await requests.record(request)
            if await requests.paths == ["feed", "trends"] {
                await MainActor.run { clock.importing = true }
            }
            return try await source.send(request)
        }
        clock.importing = true
        for _ in 0..<100 { _ = await store.refresh(using: transport).value }
        #expect(await requests.paths.isEmpty)
        clock.importing = false
        _ = await store.refresh(using: transport).value
        #expect(await requests.paths == ["feed", "trends"])
        #expect(!store.unavailable && store.snapshot == nil)
        clock.importing = false
        let callers = (0..<50).map { _ in store.refresh(using: transport) }
        #expect(Set(callers).count == 1)
        for caller in callers { #expect(await caller.value) }
        let paths = await requests.paths
        #expect(paths.filter { $0 == "feed" }.count == 2)
        #expect(paths.contains("sleep"))
        #expect(store.snapshot != nil)
        for _ in 0..<20 { _ = await store.refresh(using: transport).value }
        #expect(await requests.paths == paths)
    }
}
