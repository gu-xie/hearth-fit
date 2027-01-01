import CryptoKit
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

@Suite("Vault AI Provider Keys & 7-Day Phone Cache (#90)")
struct VaultAIKeySyncTests {
    private static let fakeLocalKey = "FAKE_TEST_GEMINI_KEY_IOS_LOCAL_1111"
    private static let fakeVaultKey = "FAKE_TEST_GEMINI_KEY_VAULT_SRC_2222"
    private static let fakeRotatedKey = "FAKE_TEST_GEMINI_KEY_ROTATED_3333"
    private static let fakeEnteredKey = "FAKE_TEST_GEMINI_KEY_ENTERED_4444"

    private final class MutableClock: @unchecked Sendable {
        private let lock = NSLock()
        private var current: Date

        init(_ initial: Date) {
            self.current = initial
        }

        var now: Date {
            lock.withLock { current }
        }

        func advance(seconds: TimeInterval) {
            lock.withLock { current = current.addingTimeInterval(seconds) }
        }
    }

    private final class SendableBox<Value: Sendable>: @unchecked Sendable {
        private let lock = NSLock()
        private var storage: Value
        init(_ initial: Value) { self.storage = initial }
        var value: Value {
            get { lock.withLock { storage } }
            set { lock.withLock { storage = newValue } }
        }
    }

    /// Simulates a real Mac Vault server with mandatory sender-authenticated E2EE v2
    /// and captures all raw HTTP wire payloads so tests can assert zero plaintext leakage.
    private final class MockE2EEVaultServer: @unchecked Sendable {
        private let lock = NSLock()
        let vaultPrivateKey = E2EECrypto.generateKeypair()
        var vaultPubkeyHex: String {
            E2EECrypto.hexEncode(vaultPrivateKey.publicKey.rawRepresentation)
        }

        private var devices: [String: (token: String, pubkeyHex: String, revoked: Bool)] = [:]
        private var storedGeminiKey: String?
        private var revision: UInt64 = 0
        private var updatedAtISO: String?
        var failNextRequest = false
        var capturedWirePayloads: [String] = []

        init(initialGeminiKey: String? = nil) {
            if let initialGeminiKey {
                self.storedGeminiKey = initialGeminiKey
                self.revision = 1
                self.updatedAtISO = "2026-12-31T18:00:00Z"
            }
        }

        func enrollPhone(deviceId: String) -> SyncCredentials {
            let phoneKey = E2EECrypto.generateKeypair()
            let token = "tok_\(deviceId)_synthetic"
            let pubHex = E2EECrypto.hexEncode(phoneKey.publicKey.rawRepresentation)
            lock.withLock {
                devices[deviceId] = (token: token, pubkeyHex: pubHex, revoked: false)
            }
            return SyncCredentials(
                baseURL: URL(string: "https://relay.example.com")!,
                deviceId: deviceId,
                deviceToken: token,
                vaultPubkeyHex: vaultPubkeyHex,
                devicePrivateKey: phoneKey
            )
        }

        func revokePhone(deviceId: String) {
            lock.withLock {
                if var entry = devices[deviceId] {
                    entry.revoked = true
                    devices[deviceId] = entry
                }
            }
        }

        func setVaultKeyDirectly(_ newKey: String?, updatedAt: String = "2026-12-31T19:00:00Z") {
            lock.withLock {
                revision += 1
                storedGeminiKey = newKey
                updatedAtISO = updatedAt
            }
        }

        var currentVaultKey: String? {
            lock.withLock { storedGeminiKey }
        }

        func makeTransport() -> AccountHTTPTransport {
            { [self] request in
                try handle(request)
            }
        }

        private func handle(_ request: URLRequest) throws -> (Data, URLResponse) {
            let url = request.url!
            let method = request.httpMethod ?? "GET"
            let path = url.path

            let shouldFail = lock.withLock { () -> Bool in
                if let body = request.httpBody, let s = String(data: body, encoding: .utf8) {
                    capturedWirePayloads.append(s)
                }
                if failNextRequest {
                    failNextRequest = false
                    return true
                }
                return false
            }
            if shouldFail {
                return (
                    Data(#"{"error":"vault offline","code":"vault_offline"}"#.utf8),
                    HTTPURLResponse(url: url, statusCode: 503, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
                )
            }

            let bearer = request.value(forHTTPHeaderField: "Authorization")?.replacingOccurrences(of: "Bearer ", with: "")
            let deviceMatch: (deviceId: String, pubkeyHex: String, revoked: Bool)? = lock.withLock {
                for (id, entry) in devices where entry.token == bearer {
                    return (id, entry.pubkeyHex, entry.revoked)
                }
                return nil
            }
            guard let dev = deviceMatch else {
                return (
                    Data(#"{"error":"unknown token","code":"invalid_token"}"#.utf8),
                    HTTPURLResponse(url: url, statusCode: 401, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
                )
            }
            if dev.revoked {
                return (
                    Data(#"{"error":"revoked","code":"device_revoked"}"#.utf8),
                    HTTPURLResponse(url: url, statusCode: 403, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
                )
            }

            let media = "application/vnd.pulsebridge.e2ee+json"
            let responsePlain: Data
            if method == "GET", path == "/api/v1/sync/ai-keys" {
                let (key, rev, updated) = lock.withLock { (storedGeminiKey, revision, updatedAtISO) }
                var item: [String: Any] = [
                    "provider": "gemini",
                    "display_name": "Google Gemini",
                    "configured": key != nil,
                    "revision": rev
                ]
                if let key {
                    item["api_key"] = key
                    item["last4"] = String(key.suffix(4))
                }
                if let updated { item["updated_at"] = updated }
                let payload: [String: Any] = [
                    "vault_pubkey_x25519": vaultPubkeyHex,
                    "synced_at": "2026-12-31T18:30:00Z",
                    "providers": [item]
                ]
                responsePlain = try JSONSerialization.data(withJSONObject: payload)
            } else if method == "POST", path == "/api/v1/sync/ai-keys/gemini" {
                let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: request.httpBody ?? Data())
                let plain = try E2EECrypto.openAuthenticated(
                    recipientPrivateKey: vaultPrivateKey,
                    expectedSenderPubkeyHex: dev.pubkeyHex,
                    method: method,
                    path: path,
                    envelope: reqEnv
                )
                let obj = try JSONSerialization.jsonObject(with: plain) as! [String: Any]
                let incomingKey = obj["api_key"] as! String
                let ifAbsent = (obj["if_absent"] as? Bool) ?? false

                let (outcome, finalKey, rev, updated) = lock.withLock { () -> (String, String, UInt64, String) in
                    if ifAbsent, let existing = storedGeminiKey {
                        return ("vault_wins", existing, revision, updatedAtISO ?? "2026-12-31T18:00:00Z")
                    }
                    revision += 1
                    storedGeminiKey = incomingKey
                    let ts = "2026-12-31T18:30:00Z"
                    updatedAtISO = ts
                    return ("stored", incomingKey, revision, ts)
                }
                let payload: [String: Any] = [
                    "outcome": outcome,
                    "provider": "gemini",
                    "display_name": "Google Gemini",
                    "configured": true,
                    "api_key": finalKey,
                    "last4": String(finalKey.suffix(4)),
                    "updated_at": updated,
                    "revision": rev,
                    "synced_at": "2026-12-31T18:30:00Z"
                ]
                responsePlain = try JSONSerialization.data(withJSONObject: payload)
            } else if method == "POST", path == "/api/v1/sync/ai-keys/gemini/delete" {
                let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: request.httpBody ?? Data())
                _ = try E2EECrypto.openAuthenticated(
                    recipientPrivateKey: vaultPrivateKey,
                    expectedSenderPubkeyHex: dev.pubkeyHex,
                    method: method,
                    path: path,
                    envelope: reqEnv
                )
                let (rev, ts) = lock.withLock { () -> (UInt64, String) in
                    revision += 1
                    storedGeminiKey = nil
                    let nowTs = "2026-12-31T18:45:00Z"
                    updatedAtISO = nowTs
                    return (revision, nowTs)
                }
                let payload: [String: Any] = [
                    "outcome": "deleted",
                    "provider": "gemini",
                    "display_name": "Google Gemini",
                    "configured": false,
                    "updated_at": ts,
                    "revision": rev,
                    "synced_at": ts
                ]
                responsePlain = try JSONSerialization.data(withJSONObject: payload)
            } else {
                return (
                    Data(#"{"error":"not found"}"#.utf8),
                    HTTPURLResponse(url: url, statusCode: 404, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
                )
            }

            let respEnv = try E2EECrypto.sealAuthenticated(
                senderPrivateKey: vaultPrivateKey,
                recipientPubkeyHex: dev.pubkeyHex,
                deviceId: dev.deviceId,
                method: method,
                path: path,
                plaintext: responsePlain
            )
            let wireResp = try JSONEncoder().encode(respEnv)
            lock.withLock {
                if let s = String(data: wireResp, encoding: .utf8) {
                    capturedWirePayloads.append(s)
                }
            }
            return (
                wireResp,
                HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": media])!
            )
        }
    }

    @Test("Rule 2 Case 1: Phone has local key, vault has none -> uploads over E2EE v2, confirms, deletes local copy, keeps only cache")
    @MainActor
    func rule2Case1PhoneHasKeyVaultHasNone() async throws {
        let clock = MutableClock(Date(timeIntervalSince1970: 1_798_700_000))
        let server = MockE2EEVaultServer(initialGeminiKey: nil)
        let creds = server.enrollPhone(deviceId: "iphone-case1")
        let storage = InMemoryAIKeyStore()
        let currentCreds = SendableBox<SyncCredentials?>(nil)

        let coord = VaultAIKeyCoordinator(
            storage: storage,
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { currentCreds.value },
            now: { clock.now }
        )

        // Start in offline mode with a local key.
        #expect(coord.saveLocalOffline(Self.fakeLocalKey))
        #expect(coord.hasLocalKey)
        #expect(!coord.hasVaultCache)
        #expect(try coord.credential() == Self.fakeLocalKey)

        // If vault is unreachable before confirmation, phone MUST keep its own local key!
        server.failNextRequest = true
        currentCreds.value = creds
        let failedOutcome = await coord.onVaultLinked(credentials: creds)
        #expect(failedOutcome == .vaultUnreachableKeptLocal)
        #expect(coord.hasLocalKey, "Local copy must NOT be deleted before vault confirms")
        #expect(!coord.hasVaultCache)
        #expect(server.currentVaultKey == nil)

        // Now link succeeds: vault confirms storage -> phone deletes local copy and keeps only cache.
        let outcome = await coord.onVaultLinked(credentials: creds)
        if case .uploadedLocalToVault(let meta) = outcome {
            #expect(meta.configured)
            #expect(meta.last4 == "1111")
            #expect(meta.source == .vaultCache)
        } else {
            Issue.record("Expected uploadedLocalToVault, got \(outcome)")
        }

        #expect(server.currentVaultKey == Self.fakeLocalKey)
        #expect(!coord.hasLocalKey, "Phone's own local copy MUST be deleted after vault confirms")
        #expect(coord.hasVaultCache)
        #expect(coord.linkNotice == nil)
        #expect(try coord.credential() == Self.fakeLocalKey)

        // Verify raw fake key NEVER appeared in plaintext in E2EE wire traffic.
        #expect(!server.capturedWirePayloads.isEmpty)
        for wire in server.capturedWirePayloads {
            #expect(!wire.contains(Self.fakeLocalKey))
        }
    }

    @Test("Rule 2 Case 2: Both have a key -> vault wins, phone deletes local copy, shows one-line notice with no prompt")
    @MainActor
    func rule2Case2BothHaveKeyVaultWins() async throws {
        let clock = MutableClock(Date(timeIntervalSince1970: 1_798_700_000))
        let server = MockE2EEVaultServer(initialGeminiKey: Self.fakeVaultKey)
        let creds = server.enrollPhone(deviceId: "iphone-case2")
        let storage = InMemoryAIKeyStore()
        let currentCreds = SendableBox<SyncCredentials?>(nil)

        let coord = VaultAIKeyCoordinator(
            storage: storage,
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { currentCreds.value },
            now: { clock.now }
        )

        #expect(coord.saveLocalOffline(Self.fakeLocalKey))
        #expect(coord.hasLocalKey)

        currentCreds.value = creds
        let outcome = await coord.onVaultLinked(credentials: creds)
        if case .vaultWonReplacedLocal(let meta, let notice) = outcome {
            #expect(meta.last4 == "2222")
            #expect(notice == "Using the AI key saved on your Mac vault.")
        } else {
            Issue.record("Expected vaultWonReplacedLocal, got \(outcome)")
        }

        #expect(server.currentVaultKey == Self.fakeVaultKey)
        #expect(!coord.hasLocalKey, "Phone's own local copy MUST be deleted when vault wins")
        #expect(coord.hasVaultCache)
        #expect(coord.linkNotice == "Using the AI key saved on your Mac vault.")
        #expect(try coord.credential() == Self.fakeVaultKey)

        for wire in server.capturedWirePayloads {
            #expect(!wire.contains(Self.fakeLocalKey))
            #expect(!wire.contains(Self.fakeVaultKey))
        }
    }

    @Test("Rule 2 Case 3 & fresh link: Neither has key -> entering on paired phone saves to vault; fresh link pulls existing vault key")
    @MainActor
    func rule2Case3NeitherHasKeyAndFreshLink() async throws {
        let clock = MutableClock(Date(timeIntervalSince1970: 1_798_700_000))
        let server = MockE2EEVaultServer(initialGeminiKey: nil)
        let creds1 = server.enrollPhone(deviceId: "iphone-case3-a")
        let creds2 = server.enrollPhone(deviceId: "iphone-case3-b")

        let coord1 = VaultAIKeyCoordinator(
            storage: InMemoryAIKeyStore(),
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { creds1 },
            now: { clock.now }
        )

        let linkOutcome = await coord1.onVaultLinked(credentials: creds1)
        #expect(linkOutcome == .neitherConfigured)
        #expect(!coord1.configured)

        // User enters key on paired Phone 1 -> saved to vault and cached (no local copy).
        #expect(await coord1.saveKey(Self.fakeEnteredKey))
        #expect(server.currentVaultKey == Self.fakeEnteredKey)
        #expect(!coord1.hasLocalKey)
        #expect(coord1.hasVaultCache)
        #expect(try coord1.credential() == Self.fakeEnteredKey)

        // Fresh Phone 2 links with no local key -> immediately receives vault key without entering one.
        let coord2 = VaultAIKeyCoordinator(
            storage: InMemoryAIKeyStore(),
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { creds2 },
            now: { clock.now }
        )
        let freshOutcome = await coord2.onPaired(credentials: creds2)
        if case .syncedFromVault(let meta) = freshOutcome {
            #expect(meta.last4 == "4444")
        } else {
            Issue.record("Expected syncedFromVault, got \(freshOutcome)")
        }
        #expect(coord2.configured)
        #expect(!coord2.hasLocalKey)
        #expect(coord2.hasVaultCache)
        #expect(try coord2.credential() == Self.fakeEnteredKey)
    }

    @Test("Rule 3: Cache works offline while valid, expires at 7 days on fake clock, and refreshes on sync")
    @MainActor
    func rule3FakeClock7DayCacheExpiryAndRefresh() async throws {
        let start = Date(timeIntervalSince1970: 1_798_700_000)
        let clock = MutableClock(start)
        let server = MockE2EEVaultServer(initialGeminiKey: Self.fakeVaultKey)
        let creds = server.enrollPhone(deviceId: "iphone-expiry")

        let coord = VaultAIKeyCoordinator(
            storage: InMemoryAIKeyStore(),
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { creds },
            now: { clock.now }
        )

        _ = await coord.onVaultLinked(credentials: creds)
        #expect(coord.configured)
        #expect(!coord.isCacheExpired)

        // 7 days minus 1 second: still valid offline!
        clock.advance(seconds: VaultAIKeyConstants.cacheTTLSeconds - 1)
        coord.refresh()
        #expect(coord.configured)
        #expect(!coord.isCacheExpired)
        #expect(try coord.credential() == Self.fakeVaultKey)

        // Exactly 7 days: expired!
        clock.advance(seconds: 1)
        coord.refresh()
        #expect(coord.isCacheExpired)
        #expect(!coord.configured)
        #expect(coord.hasKeyOrExpiredCache)
        do {
            _ = try coord.credential()
            Issue.record("Expected LiveError.vaultCacheExpired at 7 days")
        } catch let error as LiveError {
            #expect(error == .vaultCacheExpired)
            #expect(error.localizedDescription == "Reconnect to your Mac vault to use Live Coach.")
        }

        // Reconnect and sync -> cache refreshed for another 7 days!
        _ = await coord.syncWithVault()
        #expect(!coord.isCacheExpired)
        #expect(coord.configured)
        #expect(try coord.credential() == Self.fakeVaultKey)
    }

    @Test("Rules 4 & 5: Rotating key updates second paired phone on next sync; removal & revocation clear cache immediately")
    @MainActor
    func rules4And5RotationRemovalAndRevocation() async throws {
        let clock = MutableClock(Date(timeIntervalSince1970: 1_798_700_000))
        let server = MockE2EEVaultServer(initialGeminiKey: Self.fakeVaultKey)
        let creds1 = server.enrollPhone(deviceId: "iphone-rot-1")
        let creds2 = server.enrollPhone(deviceId: "iphone-rot-2")

        let coord1 = VaultAIKeyCoordinator(
            storage: InMemoryAIKeyStore(),
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { creds1 },
            now: { clock.now }
        )
        let coord2 = VaultAIKeyCoordinator(
            storage: InMemoryAIKeyStore(),
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { creds2 },
            now: { clock.now }
        )

        _ = await coord1.onVaultLinked(credentials: creds1)
        _ = await coord2.onVaultLinked(credentials: creds2)
        #expect(try coord2.credential() == Self.fakeVaultKey)

        // Vault rotates the key -> Phone 2 picks it up on next sync!
        server.setVaultKeyDirectly(Self.fakeRotatedKey)
        _ = await coord2.syncWithVault()
        #expect(try coord2.credential() == Self.fakeRotatedKey)
        #expect(coord2.metadata.last4 == "3333")

        // Revoking Phone 2 clears its cache immediately on next sync!
        var revokedCallbackFired = false
        coord2.onDeviceRevoked = { revokedCallbackFired = true }
        server.revokePhone(deviceId: "iphone-rot-2")
        let revokedOutcome = await coord2.syncWithVault()
        #expect(revokedOutcome == .deviceRevoked)
        #expect(revokedCallbackFired)
        #expect(!coord2.hasVaultCache)
        #expect(!coord2.configured)

        // Removing key on Vault clears Phone 1's cache on next sync!
        server.setVaultKeyDirectly(nil)
        _ = await coord1.syncWithVault()
        #expect(!coord1.hasVaultCache)
        #expect(!coord1.configured)
    }

    @Test("Rule 6 & Non-goals: Offline key never expires and AI keys never enter exports or iCloud replica")
    @MainActor
    func rule6OfflineModeAndExportReplicaZeroLeak() async throws {
        let clock = MutableClock(Date(timeIntervalSince1970: 1_798_700_000))
        let storage = InMemoryAIKeyStore()
        let coord = VaultAIKeyCoordinator(
            storage: storage,
            client: VaultAIKeysClient(send: { _ in
                Issue.record("Offline mode must never make network calls")
                throw SyncClientError.vaultOffline
            }),
            credentialsProvider: { nil },
            now: { clock.now }
        )

        #expect(await coord.saveKey(Self.fakeLocalKey))
        // Even 30 days later, offline local key does not expire.
        clock.advance(seconds: 30 * 24 * 60 * 60)
        coord.refresh()
        #expect(!coord.isCacheExpired)
        #expect(coord.configured)
        #expect(try coord.credential() == Self.fakeLocalKey)

        // Verify local JSON export, CSV export, and iCloud ReplicaSnapshot never contain the AI key.
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }

        let logURL = tmpDir.appendingPathComponent("training.json")
        let store = WorkoutStore(file: LocalLog(url: logURL))
        store.save { log in
            var setup = TrainingSetup(log: log)
            setup.days = 3
            setup.minutes = 45
            setup.gym = Gym(name: "Test Gym", equipment: Set(Equipment.allCases), unit: .lb)
            try? setup.apply(to: &log)
        }
        let jsonData = try Data(contentsOf: logURL)
        let jsonText = String(data: jsonData, encoding: .utf8) ?? ""
        #expect(!jsonText.isEmpty)
        #expect(!jsonText.contains(Self.fakeLocalKey))
        #expect(!store.csvExport.contains(Self.fakeLocalKey))

        let replica = ReplicaSnapshot(vaultID: UUID())
        let replicaData = try JSONEncoder().encode(replica)
        let replicaText = String(data: replicaData, encoding: .utf8) ?? ""
        #expect(!replicaText.contains(Self.fakeLocalKey))
    }

    @Test("AccountVaultController hooks trigger AI key link reconciliation and clear cache on revoke, sign-out, and disconnect")
    @MainActor
    func accountVaultControllerHooksClearCacheOnRevokeSignOutAndDisconnect() async throws {
        struct StubWebAuthLauncher: WebAuthenticationLaunching {
            func authenticate(url: URL, callbackScheme: String) async throws -> URL {
                throw AccountAuthError.cancelled
            }
        }
        final class MemSessionStore: AccountSessionStoring, @unchecked Sendable {
            private let lock = NSLock()
            private var stored: StoredAccountSession?
            func load() -> StoredAccountSession? { lock.withLock { stored } }
            func save(_ session: StoredAccountSession) -> Bool { lock.withLock { stored = session; return true } }
            func clear() { lock.withLock { stored = nil } }
        }
        final class MemCredsStore: VaultCredentialsStoring, @unchecked Sendable {
            var syncHold: VaultSyncHold?
            private let lock = NSLock()
            private var stored: SyncCredentials?
            func load() -> SyncCredentials? { lock.withLock { stored } }
            func save(_ credentials: SyncCredentials) -> Bool { lock.withLock { stored = credentials; return true } }
            func clear() { lock.withLock { stored = nil } }
        }
        final class MemIdentityStore: DeviceIdentityStoring, @unchecked Sendable {
            private let lock = NSLock()
            private var stored: LocalDeviceIdentity?
            func loadOrCreate(defaultDeviceIdPrefix: String) -> LocalDeviceIdentity {
                lock.withLock {
                    if let stored { return stored }
                    let created = LocalDeviceIdentity(deviceId: "\(defaultDeviceIdPrefix)-hook-test", privateKey: E2EECrypto.generateKeypair())
                    stored = created
                    return created
                }
            }
            func save(_ identity: LocalDeviceIdentity) { lock.withLock { stored = identity } }
            func clear() { lock.withLock { stored = nil } }
        }

        let clock = MutableClock(Date(timeIntervalSince1970: 1_798_700_000))
        let server = MockE2EEVaultServer(initialGeminiKey: Self.fakeVaultKey)
        let creds = server.enrollPhone(deviceId: "iphone-hooks")
        let credsStore = MemCredsStore()
        _ = credsStore.save(creds)

        let aiCoord = VaultAIKeyCoordinator(
            storage: InMemoryAIKeyStore(),
            client: VaultAIKeysClient(send: server.makeTransport()),
            credentialsProvider: { credsStore.load() },
            now: { clock.now }
        )

        let controller = AccountVaultController(
            controlPlane: AccountControlPlaneClient(send: { req in
                (
                    Data(#"{"ok":true}"#.utf8),
                    HTTPURLResponse(url: req.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
                )
            }),
            pairedVaultClient: PairedVaultAccountClient(send: { req in
                (
                    Data(#"{"ok":true}"#.utf8),
                    HTTPURLResponse(url: req.url!, statusCode: 503, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
                )
            }),
            sessionStore: MemSessionStore(),
            credentialsStore: credsStore,
            identityStore: MemIdentityStore(),
            webAuthLauncher: StubWebAuthLauncher(),
            triggerSyncOnPairing: false
        )
        controller.onVaultLinked = { linkedCreds in
            _ = await aiCoord.onVaultLinked(credentials: linkedCreds)
        }
        controller.onVaultUnlinked = {
            aiCoord.clearVaultCache()
        }

        // Onboarding v2 (#84) hook populates cache from vault.
        await controller.onPaired(credentials: creds)
        #expect(aiCoord.hasVaultCache)
        #expect(try aiCoord.credential() == Self.fakeVaultKey)

        // Revocation immediately deletes cache.
        controller.handleLocalDeviceRevoked()
        #expect(!aiCoord.hasVaultCache)
        #expect(!aiCoord.configured)

        // Re-link and test sign-out deletes cache immediately.
        _ = credsStore.save(creds)
        await controller.notifyVaultLinked(credentials: creds)
        #expect(aiCoord.hasVaultCache)
        await controller.signOut()
        #expect(!aiCoord.hasVaultCache)

        // Re-link and test manual disconnect deletes cache immediately.
        _ = credsStore.save(creds)
        await controller.onPaired(credentials: creds)
        #expect(aiCoord.hasVaultCache)
        controller.disconnectManualPairing()
        #expect(!aiCoord.hasVaultCache)
    }
}
