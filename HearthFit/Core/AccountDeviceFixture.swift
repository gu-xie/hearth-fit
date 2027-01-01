#if DEBUG && targetEnvironment(simulator)
import Foundation
import PulseBridgeKit

/// Exercise the real device list and revoke requests without a network or
/// credentials shared with the training, health or AI sync clients.
actor AccountDeviceFixture {
    private static let origin = URL(string: "https://fixture.example.com")!
    private static let key = String(repeating: "11", count: 32)
    private static let created = "2026-01-01T00:00:00Z"
    private static let vaultName = "Staging Vault"
    private var revoked = Set<String>()

    private struct Sessions: AccountSessionStoring {
        let value: StoredAccountSession
        func load() -> StoredAccountSession? { value }
        func save(_ session: StoredAccountSession) -> Bool { true }
        func clear() {}
    }

    private struct Credentials: VaultCredentialsStoring {
        let value: SyncCredentials
        var syncHold: VaultSyncHold? { get { nil } nonmutating set {} }
        func load() -> SyncCredentials? { value }
        func save(_ credentials: SyncCredentials) -> Bool { true }
        func clear() {}
    }

    @MainActor
    static func controllerIfRequested() -> AccountVaultController? {
        let env = ProcessInfo.processInfo.environment
        guard env["HEARTH_TEST_DEVICES"] == "1",
              let store = env["HEARTH_UI_TEST_STORE"].flatMap(UUID.init(uuidString:)) else { return nil }
        let fixture = AccountDeviceFixture()
        let service = "app.hearthfit.uitest.\(store).devices"
        let user = AccountUserView(
            id: "fixture", googleSub: "fixture", email: "long.account.for.duplicate.phone.testing@example.com",
            displayName: "Test Account", avatarUrl: nil, createdAt: created, updatedAt: created, lastLoginAt: nil
        )
        let sessions = Sessions(value: StoredAccountSession(
            baseURL: origin.absoluteString, sessionToken: "fixture", sessionId: "fixture",
            expiresAt: "2099-01-01T00:00:00Z", user: user, linkedVaultId: "vault",
            linkedVaultName: vaultName, linkedVaultPubkeyHex: key, linkedDeviceId: "local-0000",
            isAccountLinkedPairing: true
        ))
        let credentials = Credentials(value: SyncCredentials(
            baseURL: origin, deviceId: "local-0000", deviceToken: "fixture",
            vaultPubkeyHex: key, devicePrivateKey: X25519Identity()
        ))
        return AccountVaultController(
            controlPlane: AccountControlPlaneClient(baseURL: origin) { try await fixture.reply($0) },
            pairedVaultClient: PairedVaultAccountClient { _ in throw URLError(.notConnectedToInternet) },
            sessionStore: sessions, credentialsStore: credentials,
            identityStore: KeychainDeviceIdentityStore(service: service + ".identity"),
            webAuthLauncher: ASWebAuthenticationSessionLauncher()
        )
    }

    private func reply(_ request: URLRequest) throws -> (Data, URLResponse) {
        let devices = [
            ("local-0000", "0000-0000", "2026-12-30T19:20:00Z"),
            ("peer-A123", "AAAA-1111", "2026-12-27T16:32:00.000Z"),
            ("peer-B456", "BBBB-2222", "2026-12-29T15:45:00.000Z")
        ].map { id, fingerprint, seen in
            AccountDeviceView(
                id: id, vaultId: "vault", deviceId: id, ecosystem: "ios", displayName: "iPhone Duo",
                devicePubkeyX25519: "", devicePubkeyFingerprint: fingerprint, enrollmentMode: "account_approved",
                status: revoked.contains(id) ? "revoked" : "active", createdAt: Self.created,
                lastSeenAt: seen, revokedAt: nil, revocationSource: nil, vaultRevocationAckedAt: nil
            )
        }
        guard let url = request.url else { throw URLError(.badURL) }
        let data: Data
        let encoder = JSONEncoder()
        switch (request.httpMethod, url.path) {
        case ("GET", "/api/v1/vaults/primary"):
            let vault = AccountVaultSummary(
                id: "vault", deviceName: Self.vaultName, os: "macOS", appVersion: "1",
                vaultPubkeyX25519: Self.key, vaultPubkeyFingerprint: "1234-5678", relayUrl: nil,
                isPrimary: true, online: true, lastSeenAt: nil, revokedAt: nil, createdAt: Self.created
            )
            data = try encoder.encode(PrimaryVaultResponse(vault: vault, reason: nil))
        case ("POST", "/api/v1/devices/attach"):
            data = try encoder.encode(AttachExistingDeviceResponse(ok: true, device: devices[0]))
        case ("GET", "/api/v1/devices"):
            data = try encoder.encode(ListDevicesResponse(devices: devices))
        case ("POST", "/api/v1/devices/peer-A123/revoke"), ("POST", "/api/v1/devices/peer-B456/revoke"):
            let id = url.deletingLastPathComponent().lastPathComponent
            revoked.insert(id)
            data = try encoder.encode(RevokeDeviceResponse(ok: true, deviceId: id, revokedSessions: 1))
        default:
            throw URLError(.unsupportedURL)
        }
        return (data, HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
    }
}
#endif
