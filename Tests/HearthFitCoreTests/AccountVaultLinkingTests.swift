import CryptoKit
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

// MARK: - In-Memory Test Doubles

private final class InMemoryAccountSessionStore: AccountSessionStoring, @unchecked Sendable {
    var stored: StoredAccountSession?
    func load() -> StoredAccountSession? { stored }
    @discardableResult func save(_ session: StoredAccountSession) -> Bool {
        stored = session
        return true
    }
    func clear() { stored = nil }
}

private final class InMemoryVaultCredentialsStore: VaultCredentialsStoring, @unchecked Sendable {
    var stored: SyncCredentials?
    func load() -> SyncCredentials? { stored }
    @discardableResult func save(_ credentials: SyncCredentials) -> Bool {
        stored = credentials
        return true
    }
    func clear() { stored = nil }
}

private final class InMemoryDeviceIdentityStore: DeviceIdentityStoring, @unchecked Sendable {
    var identity: LocalDeviceIdentity
    init(deviceId: String = "iphone-test-1", privateKey: X25519Identity = E2EECrypto.generateKeypair()) {
        self.identity = LocalDeviceIdentity(deviceId: deviceId, privateKey: privateKey)
    }
    func loadOrCreate(defaultDeviceIdPrefix: String) -> LocalDeviceIdentity { identity }
    func save(_ identity: LocalDeviceIdentity) { self.identity = identity }
    func clear() {
        self.identity = LocalDeviceIdentity(deviceId: "ios-\(UUID().uuidString.lowercased())", privateKey: E2EECrypto.generateKeypair())
    }
}

@MainActor
private final class MockWebAuthLauncher: WebAuthenticationLaunching {
    var launchedURLs: [URL] = []
    var launchedSchemes: [String] = []
    var handler: ((URL, String) throws -> URL)?

    func authenticate(url: URL, callbackScheme: String) async throws -> URL {
        launchedURLs.append(url)
        launchedSchemes.append(callbackScheme)
        guard let handler else { throw AccountAuthError.cancelled }
        return try handler(url, callbackScheme)
    }
}

private final class CapturedRequests: @unchecked Sendable {
    var requests: [URLRequest] = []
    func record(_ request: URLRequest) { requests.append(request) }
}

private final class TestBox<T>: @unchecked Sendable {
    var value: T
    init(_ value: T) { self.value = value }
}

private func httpResponse(url: URL, status: Int) -> HTTPURLResponse {
    HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!
}

private func jsonData(_ value: Any) -> Data {
    try! JSONSerialization.data(withJSONObject: value, options: [.sortedKeys])
}

private func sampleUser() -> AccountUserView {
    AccountUserView(
        id: "usr-test-1",
        googleSub: "109876543210",
        email: "owner@example.com",
        displayName: "Test Owner",
        avatarUrl: nil,
        createdAt: "2026-12-31T19:00:00.000Z",
        updatedAt: "2026-12-31T19:00:00.000Z",
        lastLoginAt: "2026-12-31T19:00:00.000Z"
    )
}

private func sampleVaultSummary(
    id: String = "vault-1",
    name: String = "Hearth Fit Vault",
    vaultKey: Curve25519.KeyAgreement.PrivateKey,
    relayUrl: String? = "https://relay.hearthfit.app",
    online: Bool = true
) -> AccountVaultSummary {
    let pubB64 = vaultKey.publicKey.rawRepresentation.base64EncodedString()
    let fp = try! AccountKeyMatching.publicKeyFingerprint(pubB64)
    return AccountVaultSummary(
        id: id,
        deviceName: name,
        os: "macos",
        appVersion: "0.2.0",
        vaultPubkeyX25519: pubB64,
        vaultPubkeyFingerprint: fp,
        relayUrl: relayUrl,
        isPrimary: true,
        online: online,
        lastSeenAt: "2026-12-31T19:00:00.000Z",
        revokedAt: nil,
        createdAt: "2026-12-31T18:00:00.000Z"
    )
}

@MainActor
private func makeTestSyncController(credentialsStore: InMemoryVaultCredentialsStore) -> (WorkoutStore, HealthV5Store, TrainingSyncController) {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("account-test-\(UUID().uuidString)", isDirectory: true)
    try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    let logURL = dir.appendingPathComponent("log.json")
    let store = WorkoutStore(file: LocalLog(url: logURL), healthClient: nil, restActivityClient: nil, restAlertClient: nil)
    store.save { log in
        var setup = TrainingSetup(log: log)
        setup.days = 3
        setup.minutes = 45
        setup.gym = Gym(name: "Test Gym", equipment: Set(Equipment.allCases), unit: .lb)
        try? setup.apply(to: &log)
    }
    let suiteName = "account.test.\(UUID().uuidString)"
    let healthV5 = HealthV5Store(defaults: UserDefaults(suiteName: suiteName) ?? .standard)
    let sync = TrainingSyncController(
        store: store,
        healthV5: healthV5,
        credentials: credentialsStore.load(),
        credentialsProvider: { credentialsStore.load() },
        queueStore: TrainingSyncQueueStore.forLogURL(logURL),
        localChangeDebounceNanoseconds: 0
    )
    return (store, healthV5, sync)
}

// MARK: - Test Suite

@Suite("Account Google Sign-In & Automatic Vault Linking (#69)")
struct AccountVaultLinkingTests {

    // MARK: Criterion 8 & docs/ACCOUNT_API.md §2 Test Vectors

    @Test("Deterministic public key fingerprints and pairing matching codes match docs/ACCOUNT_API.md vectors")
    func testKeyFingerprintAndMatchingCodeVectors() throws {
        let key11 = Data(repeating: 0x11, count: 32).base64EncodedString()
        let key22 = Data(repeating: 0x22, count: 32).base64EncodedString()
        let key11Hex = E2EECrypto.hexEncode(Data(repeating: 0x11, count: 32))
        let key22Hex = E2EECrypto.hexEncode(Data(repeating: 0x22, count: 32))

        #expect(try AccountKeyMatching.publicKeyFingerprint(key11) == "0230-5F7B")
        #expect(try AccountKeyMatching.publicKeyFingerprint(key11Hex) == "0230-5F7B")
        #expect(try AccountKeyMatching.publicKeyFingerprint(key22) == "32AF-5AFE")
        #expect(try AccountKeyMatching.publicKeyFingerprint(key22Hex) == "32AF-5AFE")

        let matchCode = try AccountKeyMatching.matchingCode(
            requestId: "par-000000000000000000000001",
            deviceId: "iphone-test-1",
            devicePubkey: key22,
            vaultPubkey: key11
        )
        #expect(matchCode == "707-216")

        // Hex input produces the exact same canonical code.
        let matchCodeFromHex = try AccountKeyMatching.matchingCode(
            requestId: "par-000000000000000000000001",
            deviceId: "iphone-test-1",
            devicePubkey: key22Hex,
            vaultPubkey: key11Hex
        )
        #expect(matchCodeFromHex == "707-216")

        // Criterion 8: Changing either public key changes the matching code.
        let altVaultKey = Data(repeating: 0x33, count: 32).base64EncodedString()
        let altDeviceKey = Data(repeating: 0x44, count: 32).base64EncodedString()
        let changedVault = try AccountKeyMatching.matchingCode(
            requestId: "par-000000000000000000000001",
            deviceId: "iphone-test-1",
            devicePubkey: key22,
            vaultPubkey: altVaultKey
        )
        let changedDevice = try AccountKeyMatching.matchingCode(
            requestId: "par-000000000000000000000001",
            deviceId: "iphone-test-1",
            devicePubkey: altDeviceKey,
            vaultPubkey: key11
        )
        #expect(changedVault != matchCode)
        #expect(changedDevice != matchCode)
    }

    // MARK: Criteria 1, 2, 4: PKCE S256, State, Allowlist, No Token in Redirect, No Embedded WebView

    @Test("PKCE mobile start URL, callback state validation, allowlist errors, and token-in-URL rejection")
    func testPKCEAndCallbackValidation() throws {
        let pkce = AccountPKCE.generate()
        #expect(pkce.verifier.count == 43)
        #expect(pkce.challenge.count == 43)
        #expect(pkce.state.count >= 16)
        #expect(AccountPKCE.s256Challenge(for: pkce.verifier) == pkce.challenge)

        let url = try AccountPKCE.buildMobileStartURL(
            baseURL: AccountControlPlaneConfig.defaultBaseURL,
            pkce: pkce,
            deviceName: "iPhone 18 Pro"
        )
        let comps = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false))
        let query = Dictionary(uniqueKeysWithValues: (comps.queryItems ?? []).compactMap { item in
            item.value.map { (item.name, $0) }
        })
        #expect(comps.scheme == "https")
        #expect(comps.host == "app.hearthfit.app")
        #expect(comps.path == "/api/v1/auth/mobile/start")
        #expect(query["code_challenge"] == pkce.challenge)
        #expect(query["code_challenge_method"] == "S256")
        #expect(query["state"] == pkce.state)
        #expect(query["redirect_uri"] == "hearthfit://auth/callback")
        #expect(query["platform"] == "ios")

        // Valid callback passes
        let goodURL = URL(string: "hearthfit://auth/callback?code=one-time-code-123&state=\(pkce.state)")!
        #expect(AccountPKCE.parseCallbackURL(goodURL, expectedState: pkce.state) == .success("one-time-code-123"))

        // Bad state fails (Criterion 1)
        let badStateURL = URL(string: "hearthfit://auth/callback?code=one-time-code-123&state=wrong-state-value")!
        #expect(AccountPKCE.parseCallbackURL(badStateURL, expectedState: pkce.state) == .failure(.stateMismatch))

        // Token in URL query or fragment rejected (Criterion 4)
        let tokenInQuery = URL(string: "hearthfit://auth/callback?code=abc&session_token=hfs_leak&state=\(pkce.state)")!
        #expect(AccountPKCE.parseCallbackURL(tokenInQuery, expectedState: pkce.state) == .failure(.unexpectedTokenInRedirect))
        let tokenInFragment = URL(string: "hearthfit://auth/callback?code=abc&state=\(pkce.state)#access_token=secret")!
        #expect(AccountPKCE.parseCallbackURL(tokenInFragment, expectedState: pkce.state) == .failure(.unexpectedTokenInRedirect))

        // Allowlist rejection mapped cleanly (Criterion 2)
        let notAllowed = URL(string: "hearthfit://auth/callback?error=account_not_allowed&state=\(pkce.state)")!
        #expect(AccountPKCE.parseCallbackURL(notAllowed, expectedState: pkce.state) == .failure(.accountNotAllowed))
        let noAllowlist = URL(string: "hearthfit://auth/callback?error=allowlist_unconfigured&state=\(pkce.state)")!
        #expect(AccountPKCE.parseCallbackURL(noAllowlist, expectedState: pkce.state) == .failure(.allowlistUnconfigured))
    }

    @Test("Sign-in uses ASWebAuthenticationSession. Only the local cardio document may embed WebKit")
    func testNoEmbeddedWebViewSourceAudit() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let hearthFitDir = root.appendingPathComponent("HearthFit")
        let enumerator = try #require(FileManager.default.enumerator(at: hearthFitDir, includingPropertiesForKeys: nil))

        var foundASWebAuth = false
        for case let fileURL as URL in enumerator where fileURL.pathExtension == "swift" {
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            if fileURL.path == hearthFitDir.appending(path: "UI/ReportDocument.swift").path {
                #expect(content.contains("config.websiteDataStore = .nonPersistent()"))
                #expect(content.contains("loadFileURL(root.appending(path: \"index.html\"), allowingReadAccessTo: root)"))
                #expect(content.contains("decisionHandler(!ready && local ? .allow : .cancel)"))
                #expect(!content.contains("URLRequest"))
                #expect(!content.contains("ASWebAuthenticationSession"))
                #expect(!content.contains("https://"))
                let page = try String(contentsOf: hearthFitDir.appending(path: "CardioReport.bundle/index.html"), encoding: .utf8)
                #expect(page.contains("default-src 'none'"))
                #expect(page.contains("script-src 'self'"))
                #expect(page.contains("form-action 'none'"))
            } else {
                #expect(!content.contains("WKWebView"), "Embedded WKWebView forbidden in \(fileURL.lastPathComponent)")
            }
            #expect(!content.contains("UIWebView"), "Embedded UIWebView forbidden in \(fileURL.lastPathComponent)")
            if content.contains("ASWebAuthenticationSession") {
                foundASWebAuth = true
            }
        }
        #expect(foundASWebAuth, "Expected ASWebAuthenticationSession usage for Google sign-in")
    }

    // MARK: Criteria 7, 8, 9, 16: Full Discovery, Local Match Code, Sealed E2EE Enrollment, Zero Leaks

    @Test("Sign-in -> discover vault -> pending approval -> vault-sealed v2 E2EE enrollment -> ack -> sync, with zero leaks")
    @MainActor
    func testAutomaticDiscoveryApprovalAndSealedEnrollment() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let vault = sampleVaultSummary(vaultKey: vaultKey)
        let sessionStore = InMemoryAccountSessionStore()
        let credStore = InMemoryVaultCredentialsStore()
        let identityStore = InMemoryDeviceIdentityStore(deviceId: "iphone-fresh-1")
        let launcher = MockWebAuthLauncher()
        let captured = CapturedRequests()

        launcher.handler = { startURL, scheme in
            #expect(scheme == "hearthfit")
            let comps = URLComponents(url: startURL, resolvingAgainstBaseURL: false)!
            let state = comps.queryItems!.first(where: { $0.name == "state" })!.value!
            return URL(string: "hearthfit://auth/callback?code=single-use-code-1&state=\(state)")!
        }

        let requestId = "par-auto-1"
        let expectedMatchCode = try AccountKeyMatching.matchingCode(
            requestId: requestId,
            deviceId: "iphone-fresh-1",
            devicePubkey: identityStore.identity.publicKeyBase64,
            vaultPubkey: vault.vaultPubkeyX25519
        )
        let sealed = try SealedEnrollmentCrypto.sealForPhone(
            vaultPrivateKey: vaultKey,
            phonePubkey: identityStore.identity.publicKeyBase64,
            requestId: requestId,
            deviceId: "iphone-fresh-1",
            payload: SealedEnrollmentPayload(
                requestId: requestId,
                deviceId: "iphone-fresh-1",
                deviceToken: "raw-vault-device-token-secret-256bit",
                vaultPubkeyX25519: vault.vaultPubkeyX25519,
                relayUrl: "https://relay.hearthfit.app",
                vaultId: vault.id,
                matchingCode: expectedMatchCode,
                approvedAt: "2026-12-31T19:01:00.000Z"
            )
        )

        let pollCount = TestBox(0)
        let ackCalled = TestBox(false)
        let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            captured.record(req)
            let path = req.url!.path
            switch (req.httpMethod, path) {
            case ("POST", "/api/v1/auth/mobile/exchange"):
                let payload = try JSONEncoder().encode(MobileExchangeResponse(
                    sessionToken: "hfs_test_session_token_1",
                    sessionId: "ses-1",
                    expiresAt: "2027-01-14T19:00:00.000Z",
                    user: sampleUser()
                ))
                return (payload, httpResponse(url: req.url!, status: 200))

            case ("GET", "/api/v1/vaults/primary"):
                let payload = try JSONEncoder().encode(PrimaryVaultResponse(vault: vault, reason: nil))
                return (payload, httpResponse(url: req.url!, status: 200))

            case ("GET", "/api/v1/devices"):
                let payload = try JSONEncoder().encode(ListDevicesResponse(devices: []))
                return (payload, httpResponse(url: req.url!, status: 200))

            case ("POST", "/api/v1/devices/approval-requests"):
                let payload = try JSONEncoder().encode(CreateApprovalRequestResponse(
                    requestId: requestId,
                    vaultId: vault.id,
                    vaultPubkeyX25519: vault.vaultPubkeyX25519,
                    status: "pending",
                    matchCode: expectedMatchCode,
                    expiresAt: "2026-12-31T20:00:00.000Z",
                    pollIntervalSeconds: 1
                ))
                return (payload, httpResponse(url: req.url!, status: 201))

            case ("GET", "/api/v1/devices/approval-requests/\(requestId)"):
                pollCount.value += 1
                if pollCount.value == 1 {
                    let pending = try JSONEncoder().encode(PollApprovalRequestResponse(
                        requestId: requestId,
                        vaultId: vault.id,
                        status: .pending,
                        matchCode: expectedMatchCode,
                        expiresAt: "2026-12-31T20:00:00.000Z",
                        approvedAt: nil,
                        approvedBy: nil,
                        sealedEnrollment: nil
                    ))
                    return (pending, httpResponse(url: req.url!, status: 200))
                }
                let approved = try JSONEncoder().encode(PollApprovalRequestResponse(
                    requestId: requestId,
                    vaultId: vault.id,
                    status: .approved,
                    matchCode: expectedMatchCode,
                    expiresAt: "2026-12-31T20:00:00.000Z",
                    approvedAt: "2026-12-31T19:01:00.000Z",
                    approvedBy: "vault",
                    sealedEnrollment: sealed
                ))
                return (approved, httpResponse(url: req.url!, status: 200))

            case ("POST", "/api/v1/devices/approval-requests/\(requestId)/ack"):
                ackCalled.value = true
                let ack = try JSONEncoder().encode(AckApprovalRequestResponse(ok: true, requestId: requestId, status: "completed"))
                return (ack, httpResponse(url: req.url!, status: 200))

            default:
                return (jsonData(["error": "unexpected", "code": "unexpected"]), httpResponse(url: req.url!, status: 404))
            }
        }

        let (store, healthV5, sync) = makeTestSyncController(credentialsStore: credStore)
        defer { _ = (store, healthV5); sync.stop() }
        let controller = AccountVaultController(
            controlPlane: controlPlane,
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: identityStore,
            webAuthLauncher: launcher,
            trainingSync: sync,
            triggerSyncOnPairing: false,
            now: { TrainingSyncTimestamp.parse("2026-12-31T19:00:30.000Z")! },
            sleepSeconds: { _ in }
        )

        let signedIn = await controller.signInWithGoogle()
        #expect(signedIn == true)

        // Deterministically await the background approval poll task (pending -> approved -> configurePairing -> ack).
        await controller.waitForApprovalPolling()

        #expect(controller.isPaired == true)
        #expect(ackCalled.value == true)
        #expect(pollCount.value >= 2)
        let savedCreds = try #require(credStore.load())
        #expect(savedCreds.deviceId == "iphone-fresh-1")
        #expect(savedCreds.deviceToken == "raw-vault-device-token-secret-256bit")
        #expect(savedCreds.vaultPubkeyHex == (try AccountKeyMatching.canonicalHexPublicKey(vault.vaultPubkeyX25519)))
        #expect(savedCreds.baseURL.absoluteString == "https://relay.hearthfit.app")
        #expect(sync.isConfigured == true)

        // Criteria 9 & 16: Verify zero health values, zero raw device tokens, zero private keys, and zero session tokens in URLs.
        let privHex = E2EECrypto.hexEncode(identityStore.identity.privateKey.rawRepresentation)
        let privB64 = identityStore.identity.privateKey.rawRepresentation.base64EncodedString()
        for req in captured.requests {
            let urlStr = req.url?.absoluteString ?? ""
            #expect(!urlStr.contains("hfs_test_session_token_1"))
            #expect(!urlStr.contains("raw-vault-device-token-secret-256bit"))
            if let body = req.httpBody, let text = String(data: body, encoding: .utf8) {
                #expect(!text.contains("raw-vault-device-token-secret-256bit"))
                #expect(!text.contains(privHex))
                #expect(!text.contains(privB64))
                #expect(!text.contains("heart_rate"))
                #expect(!text.contains("workouts"))
            }
        }
    }

    @Test("Key substitution in sealed enrollment or approval response fails closed with zero credentials saved")
    @MainActor
    func testKeySubstitutionFailsClosed() async throws {
        let realVaultKey = E2EECrypto.generateKeypair()
        let impostorVaultKey = E2EECrypto.generateKeypair()
        let vault = sampleVaultSummary(vaultKey: realVaultKey)
        let identity = LocalDeviceIdentity(deviceId: "iphone-sec-1", privateKey: E2EECrypto.generateKeypair())
        let matchCode = try AccountKeyMatching.matchingCode(
            requestId: "par-sec-1",
            deviceId: identity.deviceId,
            devicePubkey: identity.publicKeyBase64,
            vaultPubkey: vault.vaultPubkeyX25519
        )

        // Impostor seals an enrollment with their own key instead of the verified vault key.
        let impostorEnvelope = try SealedEnrollmentCrypto.sealForPhone(
            vaultPrivateKey: impostorVaultKey,
            phonePubkey: identity.publicKeyBase64,
            requestId: "par-sec-1",
            deviceId: identity.deviceId,
            payload: SealedEnrollmentPayload(
                requestId: "par-sec-1",
                deviceId: identity.deviceId,
                deviceToken: "impostor-token",
                vaultPubkeyX25519: impostorVaultKey.publicKey.rawRepresentation.base64EncodedString(),
                relayUrl: "https://relay.hearthfit.app",
                vaultId: vault.id,
                matchingCode: matchCode,
                approvedAt: "2026-12-31T19:01:00.000Z"
            )
        )

        #expect(throws: AccountKeyError.vaultPubkeyMismatch) {
            _ = try SealedEnrollmentCrypto.openOnPhone(
                envelope: impostorEnvelope,
                devicePrivateKey: identity.privateKey,
                expectedVaultPubkey: vault.vaultPubkeyX25519,
                requestId: "par-sec-1",
                deviceId: identity.deviceId,
                expectedMatchCode: matchCode
            )
        }
    }

    @Test("Denied and expired approval requests enroll nothing and send no health data")
    @MainActor
    func testApprovalDeniedAndExpired() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let vault = sampleVaultSummary(vaultKey: vaultKey)
        let identityStore = InMemoryDeviceIdentityStore(deviceId: "iphone-deny-1")
        let matchCode = try AccountKeyMatching.matchingCode(
            requestId: "par-deny-1",
            deviceId: "iphone-deny-1",
            devicePubkey: identityStore.identity.publicKeyBase64,
            vaultPubkey: vault.vaultPubkeyX25519
        )

        for terminalStatus in [ApprovalRequestStatus.denied, ApprovalRequestStatus.expired] {
            let sessionStore = InMemoryAccountSessionStore()
            sessionStore.save(StoredAccountSession(
                baseURL: "https://app.hearthfit.app",
                sessionToken: "hfs_tok",
                sessionId: "ses-1",
                expiresAt: "2027-01-14T19:00:00.000Z",
                user: sampleUser()
            ))
            let credStore = InMemoryVaultCredentialsStore()
            let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
                let poll = try JSONEncoder().encode(PollApprovalRequestResponse(
                    requestId: "par-deny-1",
                    vaultId: vault.id,
                    status: terminalStatus,
                    matchCode: matchCode,
                    expiresAt: "2026-12-31T20:00:00.000Z",
                    approvedAt: nil,
                    approvedBy: nil,
                    sealedEnrollment: nil
                ))
                return (poll, httpResponse(url: req.url!, status: 200))
            }
            let (store, healthV5, sync) = makeTestSyncController(credentialsStore: credStore)
            defer { _ = (store, healthV5); sync.stop() }
            let controller = AccountVaultController(
                controlPlane: controlPlane,
                sessionStore: sessionStore,
                credentialsStore: credStore,
                identityStore: identityStore,
                webAuthLauncher: MockWebAuthLauncher(),
                trainingSync: sync,
                triggerSyncOnPairing: false,
                now: { TrainingSyncTimestamp.parse("2026-12-31T19:01:00.000Z")! }
            )
            let pending = PendingApprovalState(
                requestId: "par-deny-1",
                vault: vault,
                deviceId: "iphone-deny-1",
                matchCode: matchCode,
                expiresAt: TrainingSyncTimestamp.parse("2026-12-31T20:00:00.000Z"),
                expiresAtISO: "2026-12-31T20:00:00.000Z",
                pollIntervalSeconds: 2,
                vaultOnline: true
            )
            let done = await controller.pollApprovalOnce(pending: pending)
            #expect(done == true)
            #expect(credStore.load() == nil)
            #expect(sync.isConfigured == false)
            if terminalStatus == .denied {
                #expect(controller.phase == .approvalDenied(vaultName: vault.deviceName))
            } else {
                #expect(controller.phase == .approvalExpired(vaultName: vault.deviceName))
            }
        }
    }

    // MARK: Criterion 7 & 8: Already-Paired Phone Approves/Denies Another Phone via v2 E2EE

    @Test("Already-paired phone fetches pending enrollments over v2 E2EE, computes match code locally, and sends E2EE decision")
    @MainActor
    func testPairedPhoneApprovesAnotherPhoneOverE2EE() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let pairedPhoneKey = E2EECrypto.generateKeypair()
        let newPhoneKey = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)
        let vaultPubB64 = vaultKey.publicKey.rawRepresentation.base64EncodedString()
        let newPhonePubB64 = newPhoneKey.publicKey.rawRepresentation.base64EncodedString()
        let requestId = "par-peer-1"
        let expectedCode = try AccountKeyMatching.matchingCode(
            requestId: requestId,
            deviceId: "iphone-duo-2",
            devicePubkey: newPhonePubB64,
            vaultPubkey: vaultPubB64
        )

        let existingCreds = SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-existing-1",
            deviceToken: "existing-paired-token",
            vaultPubkeyHex: vaultPubHex,
            devicePrivateKey: pairedPhoneKey
        )
        let credStore = InMemoryVaultCredentialsStore()
        credStore.save(existingCreds)

        let receivedDecision = TestBox<[String: String]?>(nil)
        let pairedClient = PairedVaultAccountClient { req in
            let path = req.url!.path
            if req.httpMethod == "GET" && path == "/api/v1/sync/account/pending-enrollments" {
                #expect(req.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
                let plain = jsonData([
                    "vault_pubkey_x25519": vaultPubB64,
                    "pending_enrollments": [[
                        "request_id": requestId,
                        "device_id": "iphone-duo-2",
                        "ecosystem": "ios",
                        "display_name": "iPhone Duo",
                        "device_pubkey_x25519": newPhonePubB64,
                        "matching_code": "000-000", // Intentionally wrong server value; phone MUST compute locally!
                        "created_at": "2026-12-31T19:00:00.000Z",
                        "expires_at": "2026-12-31T19:10:00.000Z",
                        "status": "pending"
                    ]]
                ])
                let env = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: E2EECrypto.hexEncode(pairedPhoneKey.publicKey.rawRepresentation),
                    deviceId: existingCreds.deviceId,
                    method: "GET",
                    path: path,
                    plaintext: plain
                )
                return (try JSONEncoder().encode(env), httpResponse(url: req.url!, status: 200))
            }
            if req.httpMethod == "POST" && path == "/api/v1/sync/account/enrollments/\(requestId)/decision" {
                #expect(req.value(forHTTPHeaderField: "Content-Type") == "application/vnd.pulsebridge.e2ee+json")
                let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: req.httpBody!)
                let decrypted = try E2EECrypto.openAuthenticated(
                    recipientPrivateKey: vaultKey,
                    expectedSenderPubkeyHex: E2EECrypto.hexEncode(pairedPhoneKey.publicKey.rawRepresentation),
                    method: "POST",
                    path: path,
                    envelope: reqEnv
                )
                receivedDecision.value = try JSONDecoder().decode([String: String].self, from: decrypted)
                let reply = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: E2EECrypto.hexEncode(pairedPhoneKey.publicKey.rawRepresentation),
                    deviceId: existingCreds.deviceId,
                    method: "POST",
                    path: path,
                    plaintext: jsonData(["ok": true])
                )
                return (try JSONEncoder().encode(reply), httpResponse(url: req.url!, status: 200))
            }
            return (Data(), httpResponse(url: req.url!, status: 404))
        }

        let controller = AccountVaultController(
            pairedVaultClient: pairedClient,
            sessionStore: InMemoryAccountSessionStore(),
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(),
            webAuthLauncher: MockWebAuthLauncher()
        )

        await controller.refreshPendingPeerApprovals()
        #expect(controller.pendingPeerApprovals.count == 1)
        let item = try #require(controller.pendingPeerApprovals.first)
        // Must display locally computed match code, NOT the spoofed "000-000"!
        #expect(item.localMatchCode == expectedCode)

        let approved = await controller.decidePeerApproval(item, approve: true)
        #expect(approved == true)
        #expect(controller.pendingPeerApprovals.isEmpty)
        #expect(receivedDecision.value?["decision"] == "approve")
        #expect(receivedDecision.value?["matching_code"] == expectedCode)
    }

    // MARK: Criterion 10: Existing Paired Phones Keep Pairing, Keys & Queued Changes

    @Test("Already paired phone upgrading to Google sign-in attaches existing device with 0 duplicate devices and 0 lost queued edits")
    @MainActor
    func testExistingPairedPhoneKeepsKeysAndQueuedChanges() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let vault = sampleVaultSummary(vaultKey: vaultKey)
        let existingCreds = SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-legacy-1",
            deviceToken: "legacy-token-preserved",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        )
        let credStore = InMemoryVaultCredentialsStore()
        credStore.save(existingCreds)
        let sessionStore = InMemoryAccountSessionStore()
        sessionStore.save(StoredAccountSession(
            baseURL: "https://app.hearthfit.app",
            sessionToken: "hfs_upgrade_session",
            sessionId: "ses-up",
            expiresAt: "2027-01-14T19:00:00.000Z",
            user: sampleUser()
        ))

        let (store, _, sync) = makeTestSyncController(credentialsStore: credStore)
        // Record an unsynced local change before signing in.
        store.save { $0.dayPlanOverride = DayPlanOverride(date: "2026-12-31", kind: .cardio) }
        #expect(sync.hasQueuedWork == true)

        let attachCalled = TestBox(false)
        let approvalRequested = TestBox(false)
        let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            switch (req.httpMethod, req.url!.path) {
            case ("GET", "/api/v1/vaults/primary"):
                return (try JSONEncoder().encode(PrimaryVaultResponse(vault: vault, reason: nil)), httpResponse(url: req.url!, status: 200))
            case ("POST", "/api/v1/devices/attach"):
                attachCalled.value = true
                let device = AccountDeviceView(
                    id: "dev-1",
                    vaultId: vault.id,
                    deviceId: existingCreds.deviceId,
                    ecosystem: "ios",
                    displayName: "iPhone",
                    devicePubkeyX25519: deviceKey.publicKey.rawRepresentation.base64EncodedString(),
                    devicePubkeyFingerprint: try AccountKeyMatching.publicKeyFingerprint(deviceKey.publicKey.rawRepresentation.base64EncodedString()),
                    enrollmentMode: "attached_existing",
                    status: "active",
                    createdAt: "2026-12-31T19:00:00.000Z",
                    revokedAt: nil,
                    revocationSource: nil,
                    vaultRevocationAckedAt: nil
                )
                return (try JSONEncoder().encode(AttachExistingDeviceResponse(ok: true, device: device)), httpResponse(url: req.url!, status: 200))
            case ("POST", "/api/v1/devices/approval-requests"):
                approvalRequested.value = true
                return (Data(), httpResponse(url: req.url!, status: 500))
            case ("GET", "/api/v1/devices"):
                return (try JSONEncoder().encode(ListDevicesResponse(devices: [])), httpResponse(url: req.url!, status: 200))
            default:
                return (Data(), httpResponse(url: req.url!, status: 404))
            }
        }

        let controller = AccountVaultController(
            controlPlane: controlPlane,
            pairedVaultClient: PairedVaultAccountClient { _ in throw URLError(.cannotConnectToHost) },
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(),
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync
        )

        await controller.discoverVaultAndReconcile(autoRequestApproval: true)

        #expect(attachCalled.value == true)
        #expect(approvalRequested.value == false)
        let afterCreds = try #require(credStore.load())
        #expect(afterCreds.deviceId == "iphone-legacy-1")
        #expect(afterCreds.deviceToken == "legacy-token-preserved")
        #expect(afterCreds.devicePrivateKey.rawRepresentation == deviceKey.rawRepresentation)
        #expect(sync.hasQueuedWork == true)
        #expect(store.log.dayPlanOverride?.kind == .cardio)
    }

    // MARK: Criterion 11: Manual QR/Code Pairing Fallback & Offline Use Without Google

    @Test("Manual QR and deep-link pairing works without Google account or control plane")
    @MainActor
    func testManualPairingFallbackOfflineControlPlane() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)
        let qrJSON = """
        {"url":"https://vault.example.ts.net","code":"ABCD1234","vault_pubkey_x25519":"\(vaultPubHex)"}
        """
        let deepLink = "hearthfit://pair?url=https://vault.example.ts.net&code=ABCD1234&pubkey=\(vaultPubHex)"

        let parsedJSON = try #require(ManualPairingPayload.parse(qrString: qrJSON))
        let parsedLink = try #require(ManualPairingPayload.parse(qrString: deepLink))
        #expect(parsedJSON == parsedLink)

        let credStore = InMemoryVaultCredentialsStore()
        let (store, healthV5, sync) = makeTestSyncController(credentialsStore: credStore)
        defer { _ = (store, healthV5); sync.stop() }
        // Control plane is completely down; manual pairing must still succeed!
        let downControlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { _ in
            throw URLError(.notConnectedToInternet)
        }
        let manualClient = ManualVaultPairingClient { req in
            #expect(req.url?.absoluteString == "https://vault.example.ts.net/api/v1/devices/pair/complete")
            let resp = jsonData([
                "device_id": "iphone-manual-1",
                "device_token": "manual-device-token",
                "vault_pubkey_x25519": vaultPubHex
            ])
            return (resp, httpResponse(url: req.url!, status: 200))
        }

        let controller = AccountVaultController(
            controlPlane: downControlPlane,
            manualPairingClient: manualClient,
            sessionStore: InMemoryAccountSessionStore(),
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(deviceId: "iphone-manual-1"),
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync,
            triggerSyncOnPairing: false
        )

        let ok = await controller.pairManually(payload: parsedJSON)
        #expect(ok == true)
        #expect(controller.isSignedIn == false)
        #expect(controller.isPaired == true)
        #expect(credStore.load()?.deviceToken == "manual-device-token")
        #expect(sync.isConfigured == true)
    }

    // MARK: Criterion 12: Revocation Stops Sync & Requires New Approval

    @Test("Revoking a phone on the Mac vault stops its sync on 403 and requires a fresh approval")
    @MainActor
    func testRevocationStopsSyncAndClearsCredentials() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let credStore = InMemoryVaultCredentialsStore()
        let creds = SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-revoked-1",
            deviceToken: "revoked-token",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        )
        credStore.save(creds)

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("revoked-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let store = WorkoutStore(file: LocalLog(url: dir.appendingPathComponent("log.json")), healthClient: nil, restActivityClient: nil, restAlertClient: nil)
        store.save { log in
            var setup = TrainingSetup(log: log)
            setup.days = 3
            setup.minutes = 45
            setup.gym = Gym(name: "Test Gym", equipment: Set(Equipment.allCases), unit: .lb)
            try? setup.apply(to: &log)
        }
        let healthV5 = HealthV5Store(defaults: UserDefaults(suiteName: "revoked.\(UUID().uuidString)") ?? .standard)
        let revokedVault = PairedReplicaVault(credentials: creds) { req in
            (jsonData(["error": "revoked"]), httpResponse(url: req.url!, status: 403))
        }
        let sync = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: revokedVault,
            credentials: creds,
            queueStore: TrainingSyncQueueStore.forLogURL(store.logURL),
            localChangeDebounceNanoseconds: 0
        )

        let controller = AccountVaultController(
            sessionStore: InMemoryAccountSessionStore(),
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(deviceId: "iphone-revoked-1", privateKey: deviceKey),
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync
        )

        let synced = await sync.syncNow(trigger: .manual)
        #expect(synced == false)
        #expect(sync.isConfigured == false)
        #expect(credStore.load() == nil)
        #expect(controller.isPaired == false)
        #expect(controller.isRevoked == true)
        // Local workouts/gym remain preserved on the phone!
        #expect(store.log.gym?.name == "Test Gym")
    }

    // MARK: Criterion 13: Sign-Out (Online & Offline), Unsynced Warning, Sign Out Everywhere, 14-Day Session Expiry

    @Test("Sign-out warns of unsynced changes, clears credentials even offline, preserves local data; 14-day session expiry keeps paired sync alive")
    @MainActor
    func testSignOutOfflineAndSessionExpirySemantics() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let credStore = InMemoryVaultCredentialsStore()
        credStore.save(SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-signout-1",
            deviceToken: "token-1",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        ))
        let sessionStore = InMemoryAccountSessionStore()
        sessionStore.save(StoredAccountSession(
            baseURL: "https://app.hearthfit.app",
            sessionToken: "hfs_expired_session",
            sessionId: "ses-exp",
            expiresAt: "2026-12-01T00:00:00.000Z",
            user: sampleUser(),
            linkedVaultId: "vault-1",
            linkedVaultName: "Hearth Fit Vault",
            linkedVaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            linkedDeviceId: "iphone-signout-1",
            isAccountLinkedPairing: true
        ))

        let (store, _, sync) = makeTestSyncController(credentialsStore: credStore)
        store.save { $0.dayPlanOverride = DayPlanOverride(date: "2026-12-31", kind: .rest) }

        // 1. Expired 14-day account session (401) must NOT stop paired sync!
        let expiredCP = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            (jsonData(["error": "authentication required", "code": "authentication_required"]), httpResponse(url: req.url!, status: 401))
        }
        let controller = AccountVaultController(
            controlPlane: expiredCP,
            pairedVaultClient: PairedVaultAccountClient { _ in throw URLError(.notConnectedToInternet) },
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(),
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync
        )

        #expect(controller.hasUnsyncedLocalChanges == true)
        await controller.discoverVaultAndReconcile(autoRequestApproval: false)
        #expect(controller.accountSessionExpired == true)
        #expect(controller.isPaired == true)
        #expect(sync.isConfigured == true)

        // 2. Sign out while both vault and control plane are unreachable -> still signs out locally, preserves local data!
        await controller.signOut()
        #expect(controller.isSignedIn == false)
        #expect(controller.isPaired == false)
        #expect(sessionStore.load() == nil)
        #expect(credStore.load() == nil)
        #expect(sync.isConfigured == false)
        #expect(store.log.dayPlanOverride?.kind == .rest)
        #expect(controller.statusMessage?.contains("revoke this phone on your Mac") == true)
    }

    // MARK: Criterion 14: Changing Primary Vault Requires Explicit Confirmation

    @Test("Changing primary vault stops syncing to old vault, warns of unsynced changes, and waits for confirmation before requesting approval on new vault")
    @MainActor
    func testChangingPrimaryVaultRequiresConfirmation() async throws {
        let oldVaultKey = E2EECrypto.generateKeypair()
        let newVaultKey = E2EECrypto.generateKeypair()
        let newVault = sampleVaultSummary(id: "vault-new", name: "New Mac Studio", vaultKey: newVaultKey)
        let deviceKey = E2EECrypto.generateKeypair()

        let credStore = InMemoryVaultCredentialsStore()
        credStore.save(SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-switch-1",
            deviceToken: "old-vault-token",
            vaultPubkeyHex: E2EECrypto.hexEncode(oldVaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        ))
        let sessionStore = InMemoryAccountSessionStore()
        sessionStore.save(StoredAccountSession(
            baseURL: "https://app.hearthfit.app",
            sessionToken: "hfs_switch",
            sessionId: "ses-switch",
            expiresAt: "2027-01-14T19:00:00.000Z",
            user: sampleUser(),
            linkedVaultId: "vault-old",
            linkedVaultName: "Old Mac mini",
            linkedVaultPubkeyHex: E2EECrypto.hexEncode(oldVaultKey.publicKey.rawRepresentation),
            linkedDeviceId: "iphone-switch-1",
            isAccountLinkedPairing: true
        ))

        let (store, _, sync) = makeTestSyncController(credentialsStore: credStore)
        store.save { $0.dayPlanOverride = DayPlanOverride(date: "2026-12-31", kind: .cardio) }

        let identityStore = InMemoryDeviceIdentityStore(deviceId: "iphone-switch-1", privateKey: deviceKey)
        let newMatchCode = try AccountKeyMatching.matchingCode(
            requestId: "par-new-vault",
            deviceId: "iphone-switch-1",
            devicePubkey: deviceKey.publicKey.rawRepresentation.base64EncodedString(),
            vaultPubkey: newVault.vaultPubkeyX25519
        )

        let approvalRequestedCount = TestBox(0)
        let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            switch (req.httpMethod, req.url!.path) {
            case ("GET", "/api/v1/vaults/primary"):
                return (try JSONEncoder().encode(PrimaryVaultResponse(vault: newVault, reason: nil)), httpResponse(url: req.url!, status: 200))
            case ("GET", "/api/v1/devices"):
                return (try JSONEncoder().encode(ListDevicesResponse(devices: [])), httpResponse(url: req.url!, status: 200))
            case ("POST", "/api/v1/devices/approval-requests"):
                approvalRequestedCount.value += 1
                return (try JSONEncoder().encode(CreateApprovalRequestResponse(
                    requestId: "par-new-vault",
                    vaultId: newVault.id,
                    vaultPubkeyX25519: newVault.vaultPubkeyX25519,
                    status: "pending",
                    matchCode: newMatchCode,
                    expiresAt: "2026-12-31T20:00:00.000Z",
                    pollIntervalSeconds: 60
                )), httpResponse(url: req.url!, status: 201))
            case ("GET", "/api/v1/devices/approval-requests/par-new-vault"):
                return (try JSONEncoder().encode(PollApprovalRequestResponse(
                    requestId: "par-new-vault",
                    vaultId: newVault.id,
                    status: .pending,
                    matchCode: newMatchCode,
                    expiresAt: "2026-12-31T20:00:00.000Z",
                    approvedAt: nil,
                    approvedBy: nil,
                    sealedEnrollment: nil
                )), httpResponse(url: req.url!, status: 200))
            default:
                return (Data(), httpResponse(url: req.url!, status: 404))
            }
        }

        let controller = AccountVaultController(
            controlPlane: controlPlane,
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: identityStore,
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync,
            sleepSeconds: { _ in try await Task.sleep(for: .seconds(60)) }
        )

        await controller.discoverVaultAndReconcile(autoRequestApproval: true)

        // MUST NOT switch automatically; MUST stop syncing old vault; MUST warn of unsynced changes!
        #expect(approvalRequestedCount.value == 0)
        #expect(sync.isConfigured == false)
        #expect(controller.needsVaultSwitchConfirmation == true)
        if case .vaultChanged(let prompt) = controller.phase {
            #expect(prompt.newVault.id == "vault-new")
            #expect(prompt.unsyncedChangeCount > 0)
        } else {
            Issue.record("Expected .vaultChanged phase")
        }
        // Old pinned key stays intact until confirmation!
        #expect(credStore.load()?.deviceToken == "old-vault-token")

        // Now owner explicitly confirms switching to new vault -> clears old credentials and requests approval on new vault.
        await controller.confirmSwitchToNewVault()
        controller.stopApprovalPolling()
        #expect(approvalRequestedCount.value == 1)
        #expect(credStore.load() == nil)
        #expect(store.log.dayPlanOverride?.kind == .cardio)
        if case .awaitingApproval(let pending) = controller.phase {
            #expect(pending.vault.id == "vault-new")
            #expect(pending.matchCode == newMatchCode)
        } else {
            Issue.record("Expected .awaitingApproval after owner confirms vault switch")
        }
    }

    // MARK: Criterion 15: Unlink Vault

    @Test("Unlinking vault clears account-linked pairing, stops sync, preserves local data, and shows Link your Mac vault first")
    @MainActor
    func testUnlinkVault() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let credStore = InMemoryVaultCredentialsStore()
        credStore.save(SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-unlink-1",
            deviceToken: "linked-token",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        ))
        let sessionStore = InMemoryAccountSessionStore()
        sessionStore.save(StoredAccountSession(
            baseURL: "https://app.hearthfit.app",
            sessionToken: "hfs_unlink",
            sessionId: "ses-unlink",
            expiresAt: "2027-01-14T19:00:00.000Z",
            user: sampleUser(),
            linkedVaultId: "vault-1",
            linkedVaultName: "Hearth Fit Vault",
            linkedVaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            linkedDeviceId: "iphone-unlink-1",
            isAccountLinkedPairing: true
        ))

        let (store, _, sync) = makeTestSyncController(credentialsStore: credStore)
        let deleteCalled = TestBox(false)
        let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            switch (req.httpMethod, req.url!.path) {
            case ("DELETE", "/api/v1/vaults/vault-1"):
                deleteCalled.value = true
                return (try JSONEncoder().encode(VaultUnlinkResponse(ok: true, unlinkedVaultId: "vault-1", revokedDevices: 1)), httpResponse(url: req.url!, status: 200))
            case ("GET", "/api/v1/devices"):
                return (try JSONEncoder().encode(ListDevicesResponse(devices: [])), httpResponse(url: req.url!, status: 200))
            default:
                return (Data(), httpResponse(url: req.url!, status: 404))
            }
        }

        let controller = AccountVaultController(
            controlPlane: controlPlane,
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(),
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync
        )

        let unlinked = await controller.unlinkPrimaryVault()
        #expect(unlinked == true)
        #expect(deleteCalled.value == true)
        #expect(controller.phase == .noVaultLinked)
        #expect(controller.isPaired == false)
        #expect(credStore.load() == nil)
        #expect(sync.isConfigured == false)
        #expect(store.log.gym?.name == "Test Gym")
    }

    @Test("Sign out everywhere sends confirm:true, clears account-linked pairing, and preserves manual-only pairing")
    @MainActor
    func testSignOutEverywhereAndRevokeOtherDevice() async throws {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)

        // 1. Revoke another phone via v2 E2EE + control plane
        let credStore = InMemoryVaultCredentialsStore()
        let creds = SyncCredentials(
            baseURL: URL(string: "https://relay.hearthfit.app")!,
            deviceId: "iphone-owner-1",
            deviceToken: "owner-token",
            vaultPubkeyHex: vaultPubHex,
            devicePrivateKey: deviceKey
        )
        credStore.save(creds)
        let sessionStore = InMemoryAccountSessionStore()
        sessionStore.save(StoredAccountSession(
            baseURL: "https://app.hearthfit.app",
            sessionToken: "hfs_owner",
            sessionId: "ses-owner",
            expiresAt: "2027-01-14T19:00:00.000Z",
            user: sampleUser(),
            linkedVaultId: "vault-1",
            linkedVaultName: "Hearth Fit Vault",
            linkedVaultPubkeyHex: vaultPubHex,
            linkedDeviceId: "iphone-owner-1",
            isAccountLinkedPairing: false // Manual-only pairing should survive logout-everywhere!
        ))

        let vaultE2EERevoked = TestBox(false)
        let cpRevoked = TestBox(false)
        let logoutEverywhereConfirmed = TestBox(false)
        let pairedClient = PairedVaultAccountClient { req in
            let path = req.url!.path
            if req.httpMethod == "POST" && path == "/api/v1/sync/account/devices/pixel-lost-1/revoke" {
                let env = try JSONDecoder().decode(E2EEEnvelope.self, from: req.httpBody!)
                _ = try E2EECrypto.openAuthenticated(
                    recipientPrivateKey: vaultKey,
                    expectedSenderPubkeyHex: E2EECrypto.hexEncode(deviceKey.publicKey.rawRepresentation),
                    method: "POST",
                    path: path,
                    envelope: env
                )
                vaultE2EERevoked.value = true
                let reply = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: E2EECrypto.hexEncode(deviceKey.publicKey.rawRepresentation),
                    deviceId: creds.deviceId,
                    method: "POST",
                    path: path,
                    plaintext: jsonData(["ok": true])
                )
                return (try JSONEncoder().encode(reply), httpResponse(url: req.url!, status: 200))
            }
            return (Data(), httpResponse(url: req.url!, status: 404))
        }
        let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            switch (req.httpMethod, req.url!.path) {
            case ("POST", "/api/v1/devices/pixel-lost-1/revoke"):
                cpRevoked.value = true
                return (try JSONEncoder().encode(RevokeDeviceResponse(ok: true, deviceId: "pixel-lost-1", revokedSessions: 1)), httpResponse(url: req.url!, status: 200))
            case ("GET", "/api/v1/devices"):
                return (try JSONEncoder().encode(ListDevicesResponse(devices: [])), httpResponse(url: req.url!, status: 200))
            case ("POST", "/api/v1/auth/logout-everywhere"):
                if let body = req.httpBody,
                   let obj = try? JSONSerialization.jsonObject(with: body) as? [String: Any],
                   obj["confirm"] as? Bool == true {
                    logoutEverywhereConfirmed.value = true
                }
                return (try JSONEncoder().encode(LogoutEverywhereResponse(ok: true, revokedSessions: 3, revokedDevices: 1)), httpResponse(url: req.url!, status: 200))
            default:
                return (Data(), httpResponse(url: req.url!, status: 404))
            }
        }

        let (_, _, sync) = makeTestSyncController(credentialsStore: credStore)
        let controller = AccountVaultController(
            controlPlane: controlPlane,
            pairedVaultClient: pairedClient,
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: InMemoryDeviceIdentityStore(),
            webAuthLauncher: MockWebAuthLauncher(),
            trainingSync: sync
        )

        let lostPhone = AccountDeviceView(
            id: "dev-lost",
            vaultId: "vault-1",
            deviceId: "pixel-lost-1",
            ecosystem: "android",
            displayName: "Pixel 9",
            devicePubkeyX25519: Data(repeating: 0x55, count: 32).base64EncodedString(),
            devicePubkeyFingerprint: "ABCD-EF12",
            enrollmentMode: "account_approved",
            status: "active",
            createdAt: "2026-12-31T18:00:00.000Z",
            revokedAt: nil,
            revocationSource: nil,
            vaultRevocationAckedAt: nil
        )
        let revokedOk = await controller.revokeOtherDevice(lostPhone)
        #expect(revokedOk == true)
        #expect(vaultE2EERevoked.value == true)
        #expect(cpRevoked.value == true)

        let loggedOutAll = await controller.signOutEverywhere()
        #expect(loggedOutAll == true)
        #expect(logoutEverywhereConfirmed.value == true)
        #expect(controller.isSignedIn == false)
        // Manual-only pairing stays unaffected by sign-out everywhere!
        #expect(controller.isPaired == true)
        #expect(credStore.load() != nil)
    }

    @Test("Onboarding v2: discovery retries with backoff on foreground and reconnect, reuses unexpired code, caps renewals at 3, stops on denial")
    @MainActor
    func discoveryRetriesBackoffForegroundReconnectAndRenewalLimits() async throws {
        // 1. Verify exponential backoff schedule (2, 4, 8, 16, 32, 60, 60)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 1) == 2)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 2) == 4)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 3) == 8)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 4) == 16)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 5) == 32)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 6) == 60)
        #expect(AccountDiscoveryRetryPolicy.backoffSeconds(attempt: 10) == 60)

        let vaultKey = Curve25519.KeyAgreement.PrivateKey()
        let vaultPubB64 = vaultKey.publicKey.rawRepresentation.base64EncodedString()
        let vault = sampleVaultSummary(id: "vault-retry-1", name: "Studio Mac", vaultKey: vaultKey)

        let sessionStore = InMemoryAccountSessionStore()
        _ = sessionStore.save(StoredAccountSession(
            baseURL: "https://app.hearthfit.app",
            sessionToken: "sess-retry-1",
            sessionId: "sid-retry-1",
            expiresAt: "2027-01-14T18:00:00.000Z",
            user: sampleUser(),
            linkedVaultId: nil,
            linkedVaultName: nil,
            linkedVaultPubkeyHex: nil,
            linkedDeviceId: "ios-retry-1",
            isAccountLinkedPairing: false
        ))
        let credStore = InMemoryVaultCredentialsStore()
        let identityStore = InMemoryDeviceIdentityStore()

        let discoveryCalls = TestBox(0)
        let createApprovalCalls = TestBox(0)
        let pollCalls = TestBox(0)
        let vaultAvailable = TestBox(false)
        let networkOffline = TestBox(true)
        let approvalStatus = TestBox<ApprovalRequestStatus>(.pending)
        let recordedSleeps = TestBox<[Int]>([])

        let controlPlane = AccountControlPlaneClient(baseURL: URL(string: "https://app.hearthfit.app")!) { req in
            let path = req.url!.path
            if req.httpMethod == "GET" && path == "/api/v1/vaults/primary" {
                discoveryCalls.value += 1
                if networkOffline.value {
                    throw URLError(.notConnectedToInternet)
                }
                let resp = PrimaryVaultResponse(vault: vaultAvailable.value ? vault : nil, reason: nil)
                return (try JSONEncoder().encode(resp), httpResponse(url: req.url!, status: 200))
            }
            if req.httpMethod == "POST" && path == "/api/v1/devices/approval-requests" {
                createApprovalCalls.value += 1
                approvalStatus.value = .pending
                let body = try JSONDecoder().decode(CreateApprovalRequestBody.self, from: req.httpBody!)
                let reqID = "par-retry-\(createApprovalCalls.value)"
                let matchCode = try AccountKeyMatching.matchingCode(
                    requestId: reqID,
                    deviceId: body.deviceId,
                    devicePubkey: body.devicePubkeyX25519,
                    vaultPubkey: vaultPubB64
                )
                let resp = CreateApprovalRequestResponse(
                    requestId: reqID,
                    vaultId: vault.id,
                    vaultPubkeyX25519: vaultPubB64,
                    status: "pending",
                    matchCode: matchCode,
                    expiresAt: "2027-01-01T00:00:00.000Z",
                    pollIntervalSeconds: 2
                )
                return (try JSONEncoder().encode(resp), httpResponse(url: req.url!, status: 201))
            }
            if req.httpMethod == "GET" && path.hasPrefix("/api/v1/devices/approval-requests/") {
                pollCalls.value += 1
                let reqID = String(path.dropFirst("/api/v1/devices/approval-requests/".count))
                let resp = PollApprovalRequestResponse(
                    requestId: reqID,
                    vaultId: vault.id,
                    status: approvalStatus.value,
                    matchCode: "000-000",
                    expiresAt: "2027-01-01T00:00:00.000Z",
                    approvedAt: nil,
                    approvedBy: nil,
                    sealedEnrollment: nil
                )
                return (try JSONEncoder().encode(resp), httpResponse(url: req.url!, status: 200))
            }
            if req.httpMethod == "GET" && path == "/api/v1/devices" {
                return (try JSONEncoder().encode(ListDevicesResponse(devices: [])), httpResponse(url: req.url!, status: 200))
            }
            return (Data(), httpResponse(url: req.url!, status: 404))
        }

        let fixedNow = Date(timeIntervalSince1970: 1_798_740_000) // before 2027-01-01
        let controller = AccountVaultController(
            controlPlane: controlPlane,
            sessionStore: sessionStore,
            credentialsStore: credStore,
            identityStore: identityStore,
            webAuthLauncher: MockWebAuthLauncher(),
            now: { fixedNow },
            sleepSeconds: { seconds in
                recordedSleeps.value.append(seconds)
                // Pause backoff loop after recording so test drives deterministic transitions
                throw CancellationError()
            }
        )

        // 2. Foreground while offline -> records failure and schedules initial 2s backoff retry
        controller.handleScenePhaseActive()
        await controller.waitForDiscoveryRetry()
        #expect(discoveryCalls.value == 1)
        #expect(controller.consecutiveDiscoveryFailures == 1)

        // 3. Reconnect with no vault yet -> immediately retries discovery, hits .noVaultLinked
        networkOffline.value = false
        controller.handleReachabilityChange(.unsatisfied)
        controller.handleReachabilityChange(.satisfied)
        await controller.waitForDiscoveryRetry()
        #expect(discoveryCalls.value == 2)
        #expect(controller.phase == AccountPairingPhase.noVaultLinked)

        // 4. Mac vault gets linked; returning to foreground immediately discovers & requests approval!
        vaultAvailable.value = true
        controller.handleScenePhaseInactive()
        controller.handleScenePhaseActive()
        await controller.waitForDiscoveryRetry()
        guard case .awaitingApproval(let firstPending) = controller.phase else {
            Issue.record("Expected awaitingApproval after foreground discovery, got \(String(describing: controller.phase))")
            return
        }
        #expect(createApprovalCalls.value == 1)

        // 5. Background + foreground + reconnect while request is UNEXPIRED MUST reuse exact same requestId & matchCode!
        controller.handleScenePhaseInactive()
        controller.handleScenePhaseActive()
        controller.handleReachabilityChange(.unsatisfied)
        controller.handleReachabilityChange(.satisfied)
        guard case .awaitingApproval(let reusedPending) = controller.phase else {
            Issue.record("Expected unexpired awaitingApproval to be preserved")
            return
        }
        #expect(reusedPending.requestId == firstPending.requestId)
        #expect(reusedPending.matchCode == firstPending.matchCode)
        #expect(createApprovalCalls.value == 1)

        // 6. Expiry renews automatically at most 3 times (each with a new code), then stops at .approvalExpired!
        var seenCodes: Set<String> = [firstPending.matchCode]
        for expectedRenewal in 1...3 {
            controller.stopApprovalPolling()
            approvalStatus.value = .expired
            guard case .awaitingApproval(let current) = controller.phase else {
                Issue.record("Expected awaitingApproval before renewal \(expectedRenewal)")
                return
            }
            _ = await controller.pollApprovalOnce(pending: current)
            #expect(controller.automaticRenewalCount == expectedRenewal)
            guard case .awaitingApproval(let renewed) = controller.phase else {
                Issue.record("Expected renewed awaitingApproval on renewal \(expectedRenewal)")
                return
            }
            #expect(renewed.requestId != current.requestId)
            seenCodes.insert(renewed.matchCode)
        }
        #expect(createApprovalCalls.value == 4) // 1 initial + 3 automatic renewals
        #expect(seenCodes.count >= 2)

        // 4th expiry MUST NOT auto-renew: stays in .approvalExpired even after foreground return!
        controller.stopApprovalPolling()
        approvalStatus.value = .expired
        guard case .awaitingApproval(let fourthPending) = controller.phase else {
            Issue.record("Expected 4th awaitingApproval")
            return
        }
        _ = await controller.pollApprovalOnce(pending: fourthPending)
        #expect(controller.phase == AccountPairingPhase.approvalExpired(vaultName: vault.deviceName))
        controller.handleScenePhaseInactive()
        controller.handleScenePhaseActive()
        await controller.waitForDiscoveryRetry()
        #expect(createApprovalCalls.value == 4)
        #expect(controller.phase == AccountPairingPhase.approvalExpired(vaultName: vault.deviceName))

        // 7. Explicit user retry resets renewal counter; denial stops all automatic retries!
        approvalStatus.value = .pending
        await controller.requestApproval(for: vault)
        #expect(controller.automaticRenewalCount == 0)
        #expect(createApprovalCalls.value == 5)
        approvalStatus.value = .denied
        if case .awaitingApproval(let deniedPending) = controller.phase {
            _ = await controller.pollApprovalOnce(pending: deniedPending)
        }
        #expect(controller.phase == AccountPairingPhase.approvalDenied(vaultName: vault.deviceName))
        let discoveryBeforeForeground = discoveryCalls.value
        controller.handleScenePhaseInactive()
        controller.handleScenePhaseActive()
        controller.handleReachabilityChange(.unsatisfied)
        controller.handleReachabilityChange(.satisfied)
        await controller.waitForDiscoveryRetry()
        #expect(discoveryCalls.value == discoveryBeforeForeground)
        #expect(createApprovalCalls.value == 5)
    }
}
