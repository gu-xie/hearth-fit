import CryptoKit
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

@Suite("Vault 90-Day Trends Repository & Release Wiring")
struct VaultTrendsRepositoryTests {
    private static var repoRoot: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
    }

    private func chicagoCalendar() throws -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
        return calendar
    }

    private func utcCalendar() -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return calendar
    }

    private func makeCredentials(
        baseURLString: String = "https://vault.example.test",
        deviceId: String = "iphone-trends-test",
        deviceToken: String = "test-device-token"
    ) -> (credentials: SyncCredentials, vaultKey: Curve25519.KeyAgreement.PrivateKey) {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let credentials = SyncCredentials(
            baseURL: URL(string: baseURLString)!,
            deviceId: deviceId,
            deviceToken: deviceToken,
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        )
        return (credentials, vaultKey)
    }

    private func sealVaultResponse(
        json: String,
        vaultKey: Curve25519.KeyAgreement.PrivateKey,
        credentials: SyncCredentials,
        path: String = PairedVaultTrendsClient.canonicalPath
    ) throws -> Data {
        let devicePubHex = E2EECrypto.hexEncode(credentials.devicePrivateKey.publicKey.rawRepresentation)
        let envelope = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: vaultKey,
            recipientPubkeyHex: devicePubHex,
            deviceId: credentials.deviceId,
            method: "GET",
            path: path,
            plaintext: Data(json.utf8)
        )
        return try JSONEncoder().encode(envelope)
    }

    private func httpResponse(url: URL, statusCode: Int = 200) -> HTTPURLResponse {
        HTTPURLResponse(
            url: url,
            statusCode: statusCode,
            httpVersion: "HTTP/1.1",
            headerFields: ["Content-Type": "application/vnd.pulsebridge.e2ee+json"]
        )!
    }

    // MARK: - 1. Wire Protocol & Mandatory v2 E2EE Client Tests

    @Test("PairedVaultTrendsClient sends exact E2EE headers/query params and opens authenticated v2 response")
    func clientSendsHeadersQueryParamsAndDecryptsV2Envelope() async throws {
        let calendar = try chicagoCalendar()
        let throughDate = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 30, hour: 9, minute: 0)))
        let (creds, vaultKey) = makeCredentials()

        let json = """
        {
          "vault_revision": 42,
          "read_only_health": true,
          "from": "2026-10-02",
          "through": "2026-12-30",
          "tz_offset_minutes": -360,
          "sleep_goal_hours": 7.5,
          "is_estimate": true,
          "days": [
            {
              "date": "2026-12-29",
              "readiness": 81,
              "sleep_minutes": 452,
              "strain": 74.25,
              "hrv": [
                { "device_id": "watch-ultra", "method": "sdnn", "value_ms": 62.5, "source_label": "Apple Watch" },
                { "device_id": "ring-air", "method": "rmssd", "value_ms": 48.0, "source_label": "Fitbit Air" }
              ],
              "resting_bpm": 52.0,
              "steps": 8420,
              "distance_km": 6.31,
              "active_kcal": 540.0
            },
            {
              "date": "2026-12-30",
              "readiness": null,
              "sleep_minutes": null,
              "strain": 0.0,
              "hrv": [],
              "resting_bpm": null,
              "steps": 0,
              "distance_km": 0.0,
              "active_kcal": 0.0
            }
          ]
        }
        """

        let captured = CapturedRequestBox()
        let sealed = try sealVaultResponse(json: json, vaultKey: vaultKey, credentials: creds)
        let client = PairedVaultTrendsClient(credentials: creds) { request in
            await captured.set(request)
            return (sealed, httpResponse(url: request.url!, statusCode: 200))
        }

        let response = try await client.fetchTrends(
            through: throughDate,
            days: 90,
            calendar: calendar,
            sleepGoalHours: 7.5
        )

        let req = try #require(await captured.request)
        #expect(req.httpMethod == "GET")
        #expect(req.value(forHTTPHeaderField: "Authorization") == "Bearer test-device-token")
        #expect(req.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
        #expect(req.value(forHTTPHeaderField: "Accept") == "application/vnd.pulsebridge.e2ee+json")

        let reqURL = try #require(req.url)
        let components = try #require(URLComponents(url: reqURL, resolvingAgainstBaseURL: false))
        #expect(components.path == "/api/v1/sync/canonical/trends")
        let queryMap = Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        #expect(queryMap["through"] == "2026-12-30")
        #expect(queryMap["days"] == "90")
        #expect(queryMap["tz_offset_minutes"] == "-360")
        #expect(queryMap["sleep_goal_hours"] == "7.50")

        #expect(response.vaultRevision == 42)
        #expect(response.readOnlyHealth == true)
        #expect(response.from == "2026-10-02")
        #expect(response.through == "2026-12-30")
        #expect(response.tzOffsetMinutes == -360)
        #expect(response.sleepGoalHours == 7.5)
        #expect(response.days.count == 2)
        #expect(response.days[0].readiness == 81)
        #expect(response.days[0].sleepMinutes == 452)
        #expect(response.days[0].strain == 74.25)
        #expect(response.days[0].hrv.count == 2)
        #expect(response.days[0].restingBpm == 52.0)
        #expect(response.days[1].steps == 0)
        #expect(response.days[1].strain == 0.0)
        #expect(!response.days[1].isEmpty)
    }

    @Test("PairedVaultTrendsClient fails closed on plaintext JSON, wrong sender key, wrong path AAD, bad HTTP status, and insecure remote HTTP")
    func clientFailsClosedOnSecurityAndProtocolErrors() async throws {
        let calendar = utcCalendar()
        let through = try #require(calendar.date(from: DateComponents(year: 2026, month: 12, day: 30)))
        let (creds, vaultKey) = makeCredentials()

        let validJSON = """
        {"vault_revision":1,"read_only_health":true,"from":"2026-12-24","through":"2026-12-30","tz_offset_minutes":0,"sleep_goal_hours":8.0,"is_estimate":true,"days":[]}
        """

        // 1. Plaintext JSON response (never allowed!)
        let plaintextClient = PairedVaultTrendsClient(credentials: creds) { request in
            (Data(validJSON.utf8), httpResponse(url: request.url!, statusCode: 200))
        }
        await #expect(throws: VaultTrendsError.invalidResponse) {
            _ = try await plaintextClient.fetchTrends(through: through, days: 7, calendar: calendar)
        }

        // 2. Wrong Vault sender key
        let rogueKey = E2EECrypto.generateKeypair()
        let rogueEnvelope = try sealVaultResponse(json: validJSON, vaultKey: rogueKey, credentials: creds)
        let rogueClient = PairedVaultTrendsClient(credentials: creds) { request in
            (rogueEnvelope, httpResponse(url: request.url!, statusCode: 200))
        }
        await #expect(throws: VaultTrendsError.invalidResponse) {
            _ = try await rogueClient.fetchTrends(through: through, days: 7, calendar: calendar)
        }

        // 3. Wrong path AAD
        let wrongPathEnvelope = try sealVaultResponse(
            json: validJSON,
            vaultKey: vaultKey,
            credentials: creds,
            path: "/api/v1/sync/canonical/feed"
        )
        let wrongPathClient = PairedVaultTrendsClient(credentials: creds) { request in
            (wrongPathEnvelope, httpResponse(url: request.url!, statusCode: 200))
        }
        await #expect(throws: VaultTrendsError.invalidResponse) {
            _ = try await wrongPathClient.fetchTrends(through: through, days: 7, calendar: calendar)
        }

        // 4. HTTP error codes (401, 403, 503, 500)
        for (code, expected) in [
            (401, VaultTrendsError.unauthorized(401)),
            (403, VaultTrendsError.unauthorized(403)),
            (503, VaultTrendsError.vaultPaused),
            (500, VaultTrendsError.httpStatus(500))
        ] {
            let errClient = PairedVaultTrendsClient(credentials: creds) { request in
                (Data(#"{"error":"err","code":"err"}"#.utf8), httpResponse(url: request.url!, statusCode: code))
            }
            await #expect(throws: expected) {
                _ = try await errClient.fetchTrends(through: through, days: 7, calendar: calendar)
            }
        }

        // 5. Insecure non-loopback HTTP URL rejected
        let (insecureCreds, _) = makeCredentials(baseURLString: "http://vault.example.test")
        let insecureClient = PairedVaultTrendsClient(credentials: insecureCreds) { _ in
            Issue.record("Transport must never be called for disallowed HTTP URL")
            throw VaultTrendsError.invalidRequest
        }
        await #expect(throws: VaultTrendsError.invalidRequest) {
            _ = try await insecureClient.fetchTrends(through: through, days: 7, calendar: calendar)
        }

        // 6. Invalid date inside decrypted payload rejected
        let invalidDateJSON = """
        {"vault_revision":1,"read_only_health":true,"from":"2026-02-01","through":"2026-02-31","tz_offset_minutes":0,"sleep_goal_hours":8.0,"is_estimate":true,"days":[]}
        """
        let badDateSealed = try sealVaultResponse(json: invalidDateJSON, vaultKey: vaultKey, credentials: creds)
        let badDateClient = PairedVaultTrendsClient(credentials: creds) { request in
            (badDateSealed, httpResponse(url: request.url!, statusCode: 200))
        }
        await #expect(throws: VaultTrendsError.invalidResponse) {
            _ = try await badDateClient.fetchTrends(through: through, days: 7, calendar: calendar)
        }
    }

    // MARK: - 2. 7D / 30D / 90D Windowing, Sparse Days, Measured Zero & HRV Separation

    @Test("VaultBackedHealthV5TrendsRepository builds DST-safe 7D/30D/90D windows, preserves measured zeros, keeps gaps nil, and strictly separates HRV")
    func repositoryWindowingSparseDaysMeasuredZerosAndHRVSeparation() throws {
        let calendar = try chicagoCalendar()
        // Spans America/Chicago March 8, 2026 DST spring-forward cleanly.
        let end = try #require(calendar.date(from: DateComponents(year: 2026, month: 4, day: 1)))
        let start = try #require(calendar.date(byAdding: .day, value: -89, to: end)) // 2026-01-02
        let mid = try #require(calendar.date(byAdding: .day, value: -20, to: end)) // 2026-03-12
        let recent = try #require(calendar.date(byAdding: .day, value: -2, to: end)) // 2026-03-30

        let startKey = VaultTrendsDateFormat.formatDay(start, calendar: calendar)
        let midKey = VaultTrendsDateFormat.formatDay(mid, calendar: calendar)
        let recentKey = VaultTrendsDateFormat.formatDay(recent, calendar: calendar)
        let endKey = VaultTrendsDateFormat.formatDay(end, calendar: calendar)

        let response = VaultTrendsResponse(
            vaultRevision: 99,
            from: startKey,
            through: endKey,
            tzOffsetMinutes: -300,
            sleepGoalHours: 8.0,
            days: [
                // 90D oldest boundary: measured zero readiness, zero strain, zero steps, and older SDNN device
                VaultTrendsDayRecord(
                    date: startKey,
                    readiness: 0,
                    sleepMinutes: 420,
                    strain: 0.0,
                    hrv: [
                        VaultTrendsHRVRecord(deviceId: "watch-old", method: "sdnn", valueMs: 39.0, sourceLabel: "Old Watch")
                    ],
                    restingBpm: 58.0,
                    steps: 0,
                    distanceKm: 0.0,
                    activeKcal: 0.0
                ),
                // 30D window: newer SDNN device + RMSSD device
                VaultTrendsDayRecord(
                    date: midKey,
                    readiness: 76,
                    sleepMinutes: 450,
                    strain: 61.5,
                    hrv: [
                        VaultTrendsHRVRecord(deviceId: "watch-new", method: "sdnn", valueMs: 64.0, sourceLabel: "Apple Watch"),
                        VaultTrendsHRVRecord(deviceId: "ring-air", method: "rmssd", valueMs: 49.5, sourceLabel: "Fitbit Air")
                    ],
                    restingBpm: 52.0,
                    steps: 7800
                ),
                // 7D window: sparse readings with both HRV methods kept strictly separate
                VaultTrendsDayRecord(
                    date: recentKey,
                    readiness: 83,
                    sleepMinutes: 480,
                    strain: 88.2,
                    hrv: [
                        VaultTrendsHRVRecord(deviceId: "watch-new", method: "sdnn", valueMs: 68.0, sourceLabel: "Apple Watch"),
                        VaultTrendsHRVRecord(deviceId: "ring-air", method: "rmssd", valueMs: 53.0, sourceLabel: "Fitbit Air")
                    ],
                    restingBpm: 50.0,
                    steps: 9400
                ),
                // Explicit empty gap day for today (end)
                VaultTrendsDayRecord(date: endKey)
            ]
        )

        let repo = VaultBackedHealthV5TrendsRepository(response: response, calendar: calendar)

        // VaultHealthRepository.trends90(through:) parity across DST
        let vaultDays = try repo.trends90(through: end)
        #expect(vaultDays.count == 90)
        #expect(Set(vaultDays.map(\.date)).count == 90)
        #expect(vaultDays.first?.date == start)
        #expect(vaultDays.first?.readings?.readiness == 0)
        #expect(vaultDays.first?.readings?.load == 0.0)
        #expect(vaultDays.first?.readings?.steps == 0)
        #expect(vaultDays.first?.readings?.hrv[HRVKey(deviceID: "watch-old", method: .sdnn)] == 39)
        // Gap day (today) stays nil
        #expect(vaultDays.last?.date == end)
        #expect(vaultDays.last?.readings == nil)
        // Both HRV methods preserved under distinct keys in HealthDay
        let midDay = try #require(vaultDays.first { $0.date == mid }?.readings)
        #expect(midDay.hrv[HRVKey(deviceID: "watch-new", method: .sdnn)] == 64)
        #expect(midDay.hrv[HRVKey(deviceID: "ring-air", method: .rmssd)] == 50)

        // 7D, 30D, 90D HealthV5TrendsWindow checks
        let w7 = repo.window(for: .d7)
        let w30 = repo.window(for: .d30)
        let w90 = repo.window(for: .d90)
        #expect(w7.readiness.points.count == 7)
        #expect(w30.readiness.points.count == 30)
        #expect(w90.readiness.points.count == 90)

        // Never fabricates usual ranges or medians
        for win in [w7, w30, w90] {
            #expect(win.readiness.usualRange == nil)
            #expect(win.readiness.usualMedian == nil)
            #expect(win.sleepHours.usualRange == nil)
            #expect(win.activityLoad.usualMedian == nil)
            #expect(win.hrvSDNN.usualRange == nil)
            #expect(win.hrvRMSSD.usualRange == nil)
            #expect(win.rhrBpm.usualRange == nil)
        }

        // Measured 0 on oldest 90D day stays 0.0
        #expect(w90.readiness.points.first?.value == 0.0)
        #expect(w90.readiness.points.first?.day == start)
        #expect(w90.activityLoad.points.first?.value == 0.0)
        #expect(w90.sleepHours.points.first?.value == 7.0)

        // Empty today stays nil
        #expect(w7.readiness.points.last?.day == end)
        #expect(w7.readiness.points.last?.value == nil)

        // Strict HRV separation: watch-new SDNN is selected (most recent), watch-old SDNN is NOT merged in!
        #expect(w90.hrvSDNN.summaryNote == "Apple Watch · SDNN")
        #expect(w90.hrvSDNN.points.first?.value == nil) // watch-old excluded from watch-new series!
        #expect(w90.hrvSDNN.points.first { $0.day == mid }?.value == 64.0)
        #expect(w90.hrvSDNN.points.first { $0.day == recent }?.value == 68.0)

        // RMSSD is strictly separate from SDNN
        #expect(w90.hrvRMSSD.summaryNote == "Fitbit Air · RMSSD")
        #expect(w90.hrvRMSSD.points.first { $0.day == mid }?.value == 49.5)
        #expect(w90.hrvRMSSD.points.first { $0.day == recent }?.value == 53.0)
    }

    // MARK: - 3. §14 Criterion 35 Dated Latest-Reading Fallback via Vault Trends

    @Test("Criterion 35 dated latest-reading fallback works across 90D vault trends when today is missing, and stays nil when unpaired")
    @MainActor
    func criterion35FallbackUsesRealVaultTrends() throws {
        let calendar = try chicagoCalendar()
        let today = try #require(calendar.date(from: DateComponents(year: 2026, month: 4, day: 1, hour: 8, minute: 30)))
        let fortyFiveDaysAgo = try #require(calendar.date(byAdding: .day, value: -45, to: calendar.startOfDay(for: today)))
        let tenDaysAgo = try #require(calendar.date(byAdding: .day, value: -10, to: calendar.startOfDay(for: today)))
        let futureDay = try #require(calendar.date(byAdding: .day, value: 2, to: calendar.startOfDay(for: today)))

        let response = VaultTrendsResponse(
            vaultRevision: 15,
            from: "2026-01-02",
            through: "2026-04-01",
            days: [
                VaultTrendsDayRecord(
                    date: VaultTrendsDateFormat.formatDay(fortyFiveDaysAgo, calendar: calendar),
                    readiness: 79,
                    sleepMinutes: 465,
                    hrv: [VaultTrendsHRVRecord(deviceId: "watch-1", method: "sdnn", valueMs: 61.0, sourceLabel: "Apple Watch")],
                    restingBpm: 51.0
                ),
                VaultTrendsDayRecord(
                    date: VaultTrendsDateFormat.formatDay(tenDaysAgo, calendar: calendar),
                    hrv: [VaultTrendsHRVRecord(deviceId: "ring-1", method: "rmssd", valueMs: 54.0, sourceLabel: "Fitbit Air")]
                ),
                // Future day must be ignored by criterion 35 fallback
                VaultTrendsDayRecord(
                    date: VaultTrendsDateFormat.formatDay(futureDay, calendar: calendar),
                    readiness: 99,
                    sleepMinutes: 540,
                    restingBpm: 44.0
                ),
                // Today has no readings yet
                VaultTrendsDayRecord(date: "2026-04-01")
            ]
        )

        let repo = VaultBackedHealthV5TrendsRepository(response: response, calendar: calendar)
        let store = HealthV5Store(clock: { today }, calendar: calendar)

        // Unpaired store MUST NOT surface readings
        #expect(store.snapshot.connection == .notLinked)
        #expect(store.detailReading(\.readiness, current: nil) == nil)

        // Applying vault trends links store and enables dated criterion 35 fallback across full 90D history!
        store.applyVaultTrends(repo, at: today)
        #expect(store.snapshot.connection == .linked)

        let readiness = try #require(store.detailReading(\.readiness, current: nil))
        #expect(readiness.value == 79)
        #expect(readiness.day == fortyFiveDaysAgo)
        #expect(readiness.historical == true)
        #expect(readiness.label == "Feb 15, 2026")

        let sleep = try #require(store.detailReading(\.sleepHours, current: nil))
        #expect(sleep.value == 465)
        #expect(sleep.historical == true)
        #expect(sleep.label == "Feb 15, 2026")

        let sdnn = try #require(store.detailReading(\.hrvSDNN, current: nil))
        #expect(sdnn.value == 61)
        #expect(sdnn.label == "Feb 15, 2026")

        let rmssd = try #require(store.detailReading(\.hrvRMSSD, current: nil))
        #expect(rmssd.value == 54)
        #expect(rmssd.day == tenDaysAgo)
        #expect(rmssd.label == "Mar 22, 2026")

        // More recent RMSSD wins preferred method without merging with SDNN
        #expect(HealthDetailReading.preferredMethod(sdnn: sdnn, rmssd: rmssd) == .rmssd)

        let rhr = try #require(store.detailReading(\.rhrBpm, current: nil))
        #expect(rhr.value == 51)
        #expect(rhr.label == "Feb 15, 2026")

        // Unpairing immediately wipes vault trends and restores empty/unpaired state
        store.clearVaultTrendsForUnpair()
        #expect(store.snapshot.connection == .notLinked)
        #expect(store.trendsLoadState == .unpaired)
        #expect(store.detailReading(\.readiness, current: nil) == nil)
        #expect(!store.trendsWindow(for: .d90).hasAnyData)
    }

    // MARK: - 4. Lifecycle: Pairing, Unpairing, Offline Cache Preservation, Day Change, Sleep Goal & Race Guard

    @Test("TrainingSyncController handles unpaired inline reason, pairing refresh, offline cache preservation, day-change, sleep-goal refresh, and mid-flight unpair")
    @MainActor
    func controllerTrendsLifecycleAndUnpairedInlineReason() async throws {
        let calendar = utcCalendar()
        let clockBox = MutableClockBox(
            date: try #require(calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: 9, minute: 0)))
        )
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("vault-trends-test-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let logFile = LocalLog(url: dir.appendingPathComponent("training.json"))
        let queueStore = TrainingSyncQueueStore(url: dir.appendingPathComponent("queue.json"))
        let workoutStore = WorkoutStore(file: logFile)
        let healthV5 = HealthV5Store(clock: { clockBox.date }, calendar: calendar)

        // 1. Unpaired start: zero network calls, calm inline unpaired reason, empty trends
        let mockTrends = MockVaultTrendsFetcher()
        let controller = TrainingSyncController(
            store: workoutStore,
            healthV5: healthV5,
            trendsClientFactory: { _ in mockTrends },
            credentials: nil,
            queueStore: queueStore,
            now: { clockBox.date }
        )
        #expect(!controller.isConfigured)
        #expect(!controller.hasTrendsClient)
        #expect(healthV5.trendsLoadState == .unpaired)
        #expect(healthV5.trendsEmptyState.title == "Vault not paired")
        #expect(healthV5.trendsEmptyState.detail.contains("Link your local vault"))
        #expect(!healthV5.trendsEmptyState.canRetry)
        #expect(await controller.refreshTrendsNow() == false)
        #expect(await mockTrends.callCount == 0)

        // 2. Pair to Vault -> refresh populates VaultBackedHealthV5TrendsRepository
        await mockTrends.setResult(.success(VaultTrendsResponse(
            vaultRevision: 7,
            from: "2026-03-18",
            through: "2026-06-15",
            days: [
                VaultTrendsDayRecord(date: "2026-06-14", readiness: 84, sleepMinutes: 460, strain: 72.5, restingBpm: 50.0),
                VaultTrendsDayRecord(date: "2026-06-15")
            ]
        )))
        let (credsA, _) = makeCredentials(deviceId: "iphone-a")
        controller.configurePairing(
            credentials: credsA,
            vault: NoOpTrainingVault(),
            trendsClient: mockTrends,
            triggerSync: false
        )
        #expect(controller.isConfigured)
        #expect(controller.hasTrendsClient)
        #expect(await controller.refreshTrendsNow() == true)
        #expect(await mockTrends.callCount == 1)
        #expect(healthV5.trendsRepository is VaultBackedHealthV5TrendsRepository)
        #expect(healthV5.trendsLoadState == .loaded(vaultRevision: 7, throughDate: "2026-06-15"))
        #expect(healthV5.detailReading(\.readiness, current: nil)?.value == 84)
        #expect(healthV5.detailReading(\.readiness, current: nil)?.label == "Jun 14, 2026")

        // 3. Offline error AFTER load preserves cached vault trends (never wipes or invents)
        await mockTrends.setResult(.failure(VaultTrendsError.httpStatus(503)))
        #expect(await controller.refreshTrendsNow() == false)
        #expect(healthV5.snapshot.connection == .offline)
        #expect(healthV5.trendsRepository is VaultBackedHealthV5TrendsRepository)
        #expect(healthV5.detailReading(\.readiness, current: nil)?.value == 84)
        if case .failed = healthV5.trendsLoadState {
            // expected
        } else {
            Issue.record("Expected failed trendsLoadState when vault is offline")
        }

        // 4. Same-day check does not spuriously re-fetch; calendar day change DOES trigger refresh
        await mockTrends.setResult(.success(VaultTrendsResponse(
            vaultRevision: 8,
            from: "2026-03-19",
            through: "2026-06-16",
            days: [
                VaultTrendsDayRecord(date: "2026-06-16", readiness: 88, sleepMinutes: 480)
            ]
        )))
        let callsBeforeSameDay = await mockTrends.callCount
        controller.handleDayChangeIfNeeded(at: clockBox.date)
        await controller.waitForInFlightTrendsRefresh()
        #expect(await mockTrends.callCount == callsBeforeSameDay)

        // Advance past midnight -> day change refreshes trends!
        clockBox.date = try #require(calendar.date(from: DateComponents(year: 2026, month: 6, day: 16, hour: 0, minute: 5)))
        controller.handleDayChangeIfNeeded(at: clockBox.date)
        await controller.waitForInFlightTrendsRefresh()
        #expect(await mockTrends.callCount == callsBeforeSameDay + 1)
        #expect(healthV5.trendsLoadState == .loaded(vaultRevision: 8, throughDate: "2026-06-16"))
        #expect(healthV5.detailReading(\.readiness, current: nil)?.value == 88)
        #expect(healthV5.detailReading(\.readiness, current: nil)?.label == "Today")

        // 5. Global sleep goal change triggers trends refresh with updated sleep_goal_hours
        let callsBeforeGoal = await mockTrends.callCount
        healthV5.setSleepGoal(minutes: 450) // 7.5h
        await controller.waitForInFlightTrendsRefresh()
        #expect(await mockTrends.callCount == callsBeforeGoal + 1)
        #expect(await mockTrends.lastSleepGoalHours == 7.5)

        // 6. Mid-flight unpair discards late Vault response and keeps store strictly unpaired
        await mockTrends.setDelayNanoseconds(80_000_000)
        let inFlight = Task { @MainActor in
            await controller.refreshTrendsNow()
        }
        try await Task.sleep(nanoseconds: 15_000_000)
        controller.unpair()
        let lateResult = await inFlight.value
        #expect(lateResult == false)
        #expect(!controller.isConfigured)
        #expect(healthV5.snapshot.connection == .notLinked)
        #expect(healthV5.trendsLoadState == .unpaired)
        #expect(!(healthV5.trendsRepository is VaultBackedHealthV5TrendsRepository))
        #expect(!healthV5.trendsWindow(for: .d90).hasAnyData)

        // 7. Re-pairing to a different vault clears prior cache cleanly
        await mockTrends.setDelayNanoseconds(0)
        let (credsB, _) = makeCredentials(deviceId: "iphone-b")
        controller.configurePairing(
            credentials: credsB,
            vault: NoOpTrainingVault(),
            trendsClient: mockTrends,
            triggerSync: false
        )
        #expect(controller.isConfigured)
        #expect(healthV5.trendsLoadState == .idle)

        controller.stop()
    }

    // MARK: - 5. Release Configuration Wiring & Debug Fixture Exclusion Audit

    @Test("Release-configured wiring selects PairedVaultTrendsClient when paired, Empty when unpaired, and never synthetic fixtures")
    @MainActor
    func releaseWiringUsesPairedVaultClientAndNeverDebugFixtures() throws {
        let (creds, _) = makeCredentials()
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("vault-release-wiring-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        // Wiring policy check
        #expect(HealthV5TrendsWiring.resolveMode(hasPairedCredentials: true, isDebugFixtureActive: false) == .pairedVault)
        #expect(HealthV5TrendsWiring.resolveMode(hasPairedCredentials: false, isDebugFixtureActive: false) == .unpaired)
        let wiredClient = HealthV5TrendsWiring.makeTrendsClient(credentials: creds, isDebugFixtureActive: false)
        #expect(wiredClient is PairedVaultTrendsClient)
        #expect(HealthV5TrendsWiring.makeTrendsClient(credentials: nil, isDebugFixtureActive: false) == nil)

        // Production TrainingSyncController (vault == nil, credentials supplied like HearthFitApp.swift)
        // automatically wires PairedVaultTrendsClient!
        let workoutStore = WorkoutStore(file: LocalLog(url: dir.appendingPathComponent("training.json")))
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: workoutStore,
            healthV5: healthV5,
            credentials: creds,
            queueStore: TrainingSyncQueueStore(url: dir.appendingPathComponent("queue.json"))
        )
        #expect(controller.isConfigured)
        #expect(controller.hasTrendsClient)
        #expect(healthV5.trendsLoadState == .idle)
        #if DEBUG
        #expect(!(healthV5.trendsRepository is SyntheticHealthV5TrendsRepository))
        #endif
        controller.stop()
    }

    @Test("Source audit: Release builds exclude SyntheticHealthV5TrendsRepository/HealthV5DebugFixtures and wire paired Vault trends")
    func releaseBuildExcludesDebugFixturesAndWiresVaultTrends() throws {
        let trendsRepoSource = try String(
            contentsOf: Self.repoRoot.appendingPathComponent("HearthFit/Core/HealthV5TrendsRepository.swift"),
            encoding: .utf8
        )
        let debugGuardRange = try #require(trendsRepoSource.range(of: "#if DEBUG"))
        let syntheticRange = try #require(trendsRepoSource.range(of: "struct SyntheticHealthV5TrendsRepository"))
        #expect(debugGuardRange.lowerBound < syntheticRange.lowerBound)

        let stateSource = try String(
            contentsOf: Self.repoRoot.appendingPathComponent("HearthFit/Core/HealthV5State.swift"),
            encoding: .utf8
        )
        let stateDebugGuard = try #require(stateSource.range(of: "#if DEBUG\nenum HealthV5DebugPreviewMode"))
        let fixturesRange = try #require(stateSource.range(of: "enum HealthV5DebugFixtures"))
        let debugLaunchRange = try #require(stateSource.range(of: "func applyDebugLaunch("))
        #expect(stateDebugGuard.lowerBound < fixturesRange.lowerBound)
        #expect(stateDebugGuard.lowerBound < debugLaunchRange.lowerBound)
        #expect(!stateSource[..<stateDebugGuard.lowerBound].contains("SyntheticHealthV5TrendsRepository"))

        let appSource = try String(
            contentsOf: Self.repoRoot.appendingPathComponent("HearthFit/HearthFitApp.swift"),
            encoding: .utf8
        )
        // Release branch of HearthFitApp creates HealthV5Store and wires TrainingSyncController with VaultCredentialsStore.
        #expect(appSource.contains("VaultCredentialsStore.resolveActiveCredentials()"))
        #expect(appSource.contains("TrainingSyncController("))
        #expect(appSource.contains("handleDayChangeIfNeeded"))
        #expect(!appSource.contains("SyntheticHealthV5TrendsRepository"))
        // applyDebugLaunch only appears inside #if DEBUG (before #else)
        let appElseRange = try #require(appSource.range(of: "#else\n        let healthV5 = HealthV5Store("))
        let appDebugCallRange = try #require(appSource.range(of: "healthV5.applyDebugLaunch()"))
        #expect(appDebugCallRange.upperBound < appElseRange.lowerBound)

        // VaultTrendsRepository enforces mandatory v2 E2EE and HTTPS policy.
        let vaultTrendsSource = try String(
            contentsOf: Self.repoRoot.appendingPathComponent("HearthFit/Core/VaultTrendsRepository.swift"),
            encoding: .utf8
        )
        #expect(vaultTrendsSource.contains("VaultEndpointPolicy.isAllowedBaseURL"))
        #expect(vaultTrendsSource.contains("E2EECrypto.openAuthenticated"))
        #expect(vaultTrendsSource.contains("/api/v1/sync/canonical/trends"))
        #expect(!vaultTrendsSource.contains("SyntheticHealthV5TrendsRepository"))
    }
}

// MARK: - Test Doubles

private actor CapturedRequestBox {
    var request: URLRequest?
    func set(_ req: URLRequest) { request = req }
}

private final class MutableClockBox: @unchecked Sendable {
    var date: Date
    init(date: Date) { self.date = date }
}

private actor MockVaultTrendsFetcher: VaultTrendsFetching {
    private(set) var callCount: Int = 0
    private(set) var lastSleepGoalHours: Double?
    private var result: Result<VaultTrendsResponse, Error> = .failure(VaultTrendsError.httpStatus(500))
    private var delayNanoseconds: UInt64 = 0

    func setResult(_ newResult: Result<VaultTrendsResponse, Error>) {
        result = newResult
    }

    func setDelayNanoseconds(_ ns: UInt64) {
        delayNanoseconds = ns
    }

    func fetchTrends(
        through date: Date,
        days: Int,
        calendar: Calendar,
        sleepGoalHours: Double
    ) async throws -> VaultTrendsResponse {
        callCount += 1
        lastSleepGoalHours = sleepGoalHours
        if delayNanoseconds > 0 {
            try await Task.sleep(nanoseconds: delayNanoseconds)
        }
        return try result.get()
    }
}

private struct NoOpTrainingVault: TrainingSyncVault {
    func trainingPull(sinceRevision: Int64) async throws -> Data {
        let json = """
        {"current_revision":\(sinceRevision),"since_revision":\(sinceRevision),"workouts":[],"sets":[],"routines":[],"gyms":[],"preferences":[],"reviews":[],"triage_decisions":[],"day_plan_overrides":[],"tombstones":[],"open_conflicts":[],"resolved_conflicts":[]}
        """
        return Data(json.utf8)
    }

    func trainingPush(_ payload: Data) async throws -> Data {
        Data(#"{"batch_id":"noop","vault_revision":1,"idempotent_replay":false,"outcomes":[],"conflicts":[]}"#.utf8)
    }
}
