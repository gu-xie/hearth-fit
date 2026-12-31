import CryptoKit
import Foundation
import PulseBridgeKit
import Security

/// Validates Vault endpoint URLs.
/// Release builds fail closed to HTTPS only.
/// Debug builds additionally permit local loopback HTTP (`127.0.0.1`, `localhost`, `::1`)
/// while still enforcing mandatory v2 E2EE envelopes on every request and response.
enum VaultEndpointPolicy {
    static func isAllowedBaseURL(_ url: URL) -> Bool {
        guard let scheme = url.scheme?.lowercased() else { return false }
        if scheme == "https" {
            return !(url.host?.isEmpty ?? true)
        }
        #if DEBUG
        if scheme == "http", let host = url.host?.lowercased() {
            return host == "127.0.0.1" || host == "localhost" || host == "::1"
        }
        #endif
        return false
    }
}

/// Persists paired Vault device credentials in the Keychain (never in plaintext files).
/// Returns `nil` when unpaired so the app remains 100% offline-first with zero network calls.
struct VaultCredentialsStore: Sendable {
    private struct StoredPayload: Codable {
        let baseURL: String
        let deviceId: String
        let deviceToken: String
        let vaultPubkeyHex: String
        let devicePrivateKeyHex: String
    }

    let service: String
    let account: String

    init(
        service: String = "app.hearthfit.vault.credentials",
        account: String = "paired-device-v1"
    ) {
        self.service = service
        self.account = account
    }

    func load() -> SyncCredentials? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess,
              let data = item as? Data,
              let payload = try? JSONDecoder().decode(StoredPayload.self, from: data)
        else {
            return nil
        }
        return Self.decodeCredentials(
            baseURLString: payload.baseURL,
            deviceId: payload.deviceId,
            deviceToken: payload.deviceToken,
            vaultPubkeyHex: payload.vaultPubkeyHex,
            devicePrivateKeyHex: payload.devicePrivateKeyHex
        )
    }

    @discardableResult
    func save(_ credentials: SyncCredentials) -> Bool {
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL),
              !credentials.deviceId.isEmpty,
              !credentials.deviceToken.isEmpty,
              !credentials.vaultPubkeyHex.isEmpty
        else {
            return false
        }
        let payload = StoredPayload(
            baseURL: credentials.baseURL.absoluteString,
            deviceId: credentials.deviceId,
            deviceToken: credentials.deviceToken,
            vaultPubkeyHex: credentials.vaultPubkeyHex,
            devicePrivateKeyHex: E2EECrypto.hexEncode(credentials.devicePrivateKey.rawRepresentation)
        )
        guard let data = try? JSONEncoder().encode(payload) else { return false }
        let baseQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(baseQuery as CFDictionary)
        var addQuery = baseQuery
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(addQuery as CFDictionary, nil) == errSecSuccess
    }

    func clear() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(query as CFDictionary)
    }

    /// Resolves active credentials for app launch.
    /// In Release builds, reads strictly from the Keychain.
    /// In Debug builds, allows launch environment configuration for local integration tests.
    static func resolveActiveCredentials(
        store: VaultCredentialsStore = VaultCredentialsStore(),
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> SyncCredentials? {
        #if DEBUG
        if let debugCredentials = debugLaunchCredentials(environment: environment) {
            return debugCredentials
        }
        #endif
        return store.load()
    }

    #if DEBUG
    static func debugLaunchCredentials(
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> SyncCredentials? {
        guard let baseURLString = environment["HEARTH_VAULT_URL"],
              let deviceId = environment["HEARTH_VAULT_DEVICE_ID"],
              let deviceToken = environment["HEARTH_VAULT_TOKEN"],
              let vaultPubkeyHex = environment["HEARTH_VAULT_PUBKEY"],
              let privateKeyHex = environment["HEARTH_VAULT_PRIVKEY_HEX"]
        else {
            return nil
        }
        return decodeCredentials(
            baseURLString: baseURLString,
            deviceId: deviceId,
            deviceToken: deviceToken,
            vaultPubkeyHex: vaultPubkeyHex,
            devicePrivateKeyHex: privateKeyHex
        )
    }
    #endif

    static func decodeCredentials(
        baseURLString: String,
        deviceId: String,
        deviceToken: String,
        vaultPubkeyHex: String,
        devicePrivateKeyHex: String
    ) -> SyncCredentials? {
        let trimmedURL = baseURLString.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedDevice = deviceId.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedToken = deviceToken.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedVaultPub = vaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let trimmedPrivHex = devicePrivateKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()

        guard let url = URL(string: trimmedURL),
              VaultEndpointPolicy.isAllowedBaseURL(url),
              !trimmedDevice.isEmpty,
              !trimmedToken.isEmpty,
              (try? E2EECrypto.hexDecode(trimmedVaultPub))?.count == 32,
              let privBytes = try? E2EECrypto.hexDecode(trimmedPrivHex),
              privBytes.count == 32,
              let privateKey = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privBytes)
        else {
            return nil
        }
        return SyncCredentials(
            baseURL: url,
            deviceId: trimmedDevice,
            deviceToken: trimmedToken,
            vaultPubkeyHex: trimmedVaultPub,
            devicePrivateKey: privateKey
        )
    }
}
