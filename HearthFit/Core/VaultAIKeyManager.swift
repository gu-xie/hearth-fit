import Foundation
import Observation
import PulseBridgeKit
import Security

// MARK: - Constants & Validation

enum VaultAIKeyConstants {
    static let defaultProvider = "gemini"
    static let cacheTTLSeconds: TimeInterval = 7 * 24 * 60 * 60
    static let vaultWinsNotice = "Using the AI key saved on your Mac vault."
    static let expiredMessage = "Reconnect to your Mac vault to use Live Coach."
    static let minKeyBytes = 20
    static let maxKeyBytes = 512
}

enum AIKeyValidation {
    static func normalizeProvider(_ raw: String) -> String? {
        let normalized = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard (1...32).contains(normalized.utf8.count),
              let first = normalized.utf8.first,
              (first >= 97 && first <= 122) || (first >= 48 && first <= 57),
              normalized.utf8.allSatisfy({
                  ($0 >= 97 && $0 <= 122) || ($0 >= 48 && $0 <= 57) || $0 == 95 || $0 == 45
              })
        else { return nil }
        return normalized
    }

    static func validateKey(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (VaultAIKeyConstants.minKeyBytes...VaultAIKeyConstants.maxKeyBytes).contains(trimmed.utf8.count),
              trimmed.utf8.allSatisfy({ (33...126).contains($0) })
        else { return nil }
        return trimmed
    }

    static func last4(of key: String) -> String {
        String(key.suffix(4))
    }

    static func displayName(for provider: String) -> String {
        switch provider.lowercased() {
        case "gemini": return "Google Gemini"
        case "openai": return "OpenAI"
        case "anthropic": return "Anthropic"
        default: return provider
        }
    }
}

// MARK: - Metadata & Link Reconciliation Types

enum AIKeySource: String, Codable, Equatable, Sendable {
    case none
    case local
    case vaultCache = "vault_cache"
}

/// Safe non-secret display & cache metadata for an AI provider key.
/// NEVER contains raw key material.
struct AIProviderKeyMetadata: Codable, Equatable, Sendable {
    var provider: String
    var displayName: String
    var configured: Bool
    var last4: String?
    var updatedAt: Date?
    var lastSyncedAt: Date?
    var revision: UInt64
    var source: AIKeySource

    static func unconfigured(provider: String = VaultAIKeyConstants.defaultProvider) -> AIProviderKeyMetadata {
        AIProviderKeyMetadata(
            provider: provider,
            displayName: AIKeyValidation.displayName(for: provider),
            configured: false,
            last4: nil,
            updatedAt: nil,
            lastSyncedAt: nil,
            revision: 0,
            source: .none
        )
    }

    func isCacheExpired(at date: Date) -> Bool {
        guard configured, source == .vaultCache else { return false }
        guard let lastSyncedAt else { return true }
        return date.timeIntervalSince(lastSyncedAt) >= VaultAIKeyConstants.cacheTTLSeconds
    }

    func isUsable(at date: Date) -> Bool {
        configured && !isCacheExpired(at: date)
    }
}

enum AIKeyLinkOutcome: Equatable, Sendable {
    /// Phone had a local key, vault had none: uploaded over E2EE v2, vault confirmed,
    /// phone's own local copy deleted, vault cache stored.
    case uploadedLocalToVault(AIProviderKeyMetadata)
    /// Both phone and vault had a key: vault won, phone's own local copy deleted,
    /// vault cache updated, and one-line notice emitted with no prompt.
    case vaultWonReplacedLocal(metadata: AIProviderKeyMetadata, notice: String)
    /// Phone had no local key, vault had one: synced into 7-day cache.
    case syncedFromVault(AIProviderKeyMetadata)
    /// Neither phone nor vault has a key.
    case neitherConfigured
    /// Network or transient error occurred before vault confirmed; local copy preserved.
    case vaultUnreachableKeptLocal
    /// Vault rejected credentials (401/403); phone cache deleted immediately.
    case deviceRevoked
}

// MARK: - Wire Payloads (Mandatory v2 E2EE Sync Channel)

struct VaultAIKeyDeviceItem: Codable, Equatable, Sendable {
    let provider: String
    let displayName: String?
    let configured: Bool
    let apiKey: String?
    let last4: String?
    let updatedAt: String?
    let revision: UInt64

    enum CodingKeys: String, CodingKey {
        case provider, configured, last4, revision
        case displayName = "display_name"
        case apiKey = "api_key"
        case updatedAt = "updated_at"
    }
}

struct VaultAIKeysFetchResponse: Codable, Equatable, Sendable {
    let vaultPubkeyX25519: String
    let syncedAt: String
    let providers: [VaultAIKeyDeviceItem]

    enum CodingKeys: String, CodingKey {
        case providers
        case vaultPubkeyX25519 = "vault_pubkey_x25519"
        case syncedAt = "synced_at"
    }
}

struct VaultAIKeySaveResponse: Codable, Equatable, Sendable {
    let outcome: String // "stored" | "vault_wins"
    let provider: String
    let displayName: String?
    let configured: Bool
    let apiKey: String?
    let last4: String?
    let updatedAt: String?
    let revision: UInt64
    let syncedAt: String

    enum CodingKeys: String, CodingKey {
        case outcome, provider, configured, last4, revision
        case displayName = "display_name"
        case apiKey = "api_key"
        case updatedAt = "updated_at"
        case syncedAt = "synced_at"
    }
}

struct VaultAIKeyDeleteResponse: Codable, Equatable, Sendable {
    let outcome: String // "deleted"
    let provider: String
    let displayName: String?
    let configured: Bool
    let last4: String?
    let updatedAt: String?
    let revision: UInt64
    let syncedAt: String

    enum CodingKeys: String, CodingKey {
        case outcome, provider, configured, last4, revision
        case displayName = "display_name"
        case updatedAt = "updated_at"
        case syncedAt = "synced_at"
    }
}

// MARK: - Mandatory v2 E2EE Client (Direct to Mac Vault / Relay)

protocol VaultAIKeysTransporting: Sendable {
    func fetchKeys(credentials: SyncCredentials) async throws -> VaultAIKeysFetchResponse
    func saveKey(
        credentials: SyncCredentials,
        provider: String,
        apiKey: String,
        ifAbsent: Bool
    ) async throws -> VaultAIKeySaveResponse
    func deleteKey(
        credentials: SyncCredentials,
        provider: String
    ) async throws -> VaultAIKeyDeleteResponse
}

struct VaultAIKeysClient: VaultAIKeysTransporting {
    private struct SaveRequestBody: Encodable {
        let apiKey: String
        let ifAbsent: Bool

        enum CodingKeys: String, CodingKey {
            case apiKey = "api_key"
            case ifAbsent = "if_absent"
        }
    }

    private struct EmptyDeleteBody: Encodable {}

    let send: AccountHTTPTransport

    init(send: @escaping AccountHTTPTransport = { try await URLSession.shared.data(for: $0) }) {
        self.send = send
    }

    func fetchKeys(credentials: SyncCredentials) async throws -> VaultAIKeysFetchResponse {
        let path = "/api/v1/sync/ai-keys"
        let data = try await performE2EE(credentials: credentials, method: "GET", path: path, plaintext: nil)
        let decoded = try JSONDecoder().decode(VaultAIKeysFetchResponse.self, from: data)
        let reportedHex = try AccountKeyMatching.canonicalHexPublicKey(decoded.vaultPubkeyX25519)
        guard reportedHex == credentials.vaultPubkeyHex.lowercased() else {
            throw AccountKeyError.vaultPubkeyMismatch
        }
        return decoded
    }

    func saveKey(
        credentials: SyncCredentials,
        provider: String,
        apiKey: String,
        ifAbsent: Bool
    ) async throws -> VaultAIKeySaveResponse {
        guard let normProvider = AIKeyValidation.normalizeProvider(provider) else {
            throw SyncClientError.httpError(400)
        }
        let path = "/api/v1/sync/ai-keys/\(normProvider)"
        let plaintext = try JSONEncoder().encode(SaveRequestBody(apiKey: apiKey, ifAbsent: ifAbsent))
        let data = try await performE2EE(credentials: credentials, method: "POST", path: path, plaintext: plaintext)
        return try JSONDecoder().decode(VaultAIKeySaveResponse.self, from: data)
    }

    func deleteKey(
        credentials: SyncCredentials,
        provider: String
    ) async throws -> VaultAIKeyDeleteResponse {
        guard let normProvider = AIKeyValidation.normalizeProvider(provider) else {
            throw SyncClientError.httpError(400)
        }
        let path = "/api/v1/sync/ai-keys/\(normProvider)/delete"
        let plaintext = try JSONEncoder().encode(EmptyDeleteBody())
        let data = try await performE2EE(credentials: credentials, method: "POST", path: path, plaintext: plaintext)
        return try JSONDecoder().decode(VaultAIKeyDeleteResponse.self, from: data)
    }

    private func performE2EE(
        credentials: SyncCredentials,
        method: String,
        path: String,
        plaintext: Data?
    ) async throws -> Data {
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL),
              !credentials.deviceToken.isEmpty else {
            throw AccountAuthError.invalidBaseURL
        }
        let cleanBase = credentials.baseURL.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: cleanBase + path) else {
            throw AccountAuthError.invalidBaseURL
        }

        let media = "application/vnd.pulsebridge.e2ee+json"
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        req.httpMethod = method
        req.setValue("Bearer \(credentials.transportBearer)", forHTTPHeaderField: "Authorization")
        req.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        req.setValue(media, forHTTPHeaderField: "Accept")
        if let plaintext {
            req.setValue(media, forHTTPHeaderField: "Content-Type")
            let envelope = try E2EECrypto.sealAuthenticated(
                senderPrivateKey: credentials.devicePrivateKey,
                recipientPubkeyHex: credentials.vaultPubkeyHex,
                deviceId: credentials.deviceId,
                method: method,
                path: path,
                plaintext: plaintext
            )
            req.httpBody = try JSONEncoder().encode(envelope)
        }

        let (data, response) = try await send(req)
        guard let http = response as? HTTPURLResponse else {
            throw SyncClientError.httpError(0)
        }
        switch http.statusCode {
        case 200..<300:
            let contentType = http.value(forHTTPHeaderField: "Content-Type") ?? ""
            guard contentType.lowercased().hasPrefix(media) else {
                throw SyncClientError.e2eeRequired
            }
            let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: data)
            return try E2EECrypto.openAuthenticated(
                recipientPrivateKey: credentials.devicePrivateKey,
                expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
                method: method,
                path: path,
                envelope: envelope
            )
        case 401, 403:
            throw SyncClientError.deviceRevoked
        case 415:
            throw SyncClientError.e2eeRequired
        case 503:
            throw SyncClientError.vaultOffline
        default:
            throw SyncClientError.httpError(http.statusCode)
        }
    }
}

// MARK: - Device-Only Keychain Storage (Separate Local & Vault-Cache Slots)

protocol AIKeySecureStoring: Sendable {
    func hasLocalKey(provider: String) -> Bool
    func readLocalKey(provider: String) throws -> String?
    @discardableResult func saveLocalKey(_ key: String, provider: String, updatedAt: Date) -> Bool
    @discardableResult func deleteLocalKey(provider: String) -> Bool

    func hasVaultCachedKey(provider: String) -> Bool
    func readVaultCachedKey(provider: String) throws -> String?
    @discardableResult func saveVaultCachedKey(_ key: String, metadata: AIProviderKeyMetadata) -> Bool
    @discardableResult func deleteVaultCachedKey(provider: String) -> Bool

    func readMetadata(provider: String) -> AIProviderKeyMetadata
    @discardableResult func saveMetadata(_ metadata: AIProviderKeyMetadata) -> Bool
    @discardableResult func deleteAll(provider: String) -> Bool
}

/// Device-only, non-synchronizable Keychain storage with separate slots for:
/// 1. Offline local key (preserves exact legacy service/account for existing installs)
/// 2. 7-day vault-cached key (same device-only, unlocked-only, non-synchronizable protections)
/// 3. Non-secret display/expiry metadata (never contains the key)
struct KeychainAIKeyStore: AIKeySecureStoring {
    let service: String
    let metadataService: String
    let account: String

    init(
        service: String = "app.hearthfit.ios.gemini-live",
        metadataService: String = "app.hearthfit.ios.gemini-live.meta",
        account: String = "personal"
    ) {
        self.service = service
        self.metadataService = metadataService
        self.account = account
    }

    private func localSelector(provider: String) -> [String: Any] {
        let acct = provider == VaultAIKeyConstants.defaultProvider
            ? account
            : "\(account)-local-\(provider)"
        return [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: acct,
            kSecAttrSynchronizable as String: false
        ]
    }

    private func cacheSelector(provider: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: "\(account)-vault-cache-\(provider)",
            kSecAttrSynchronizable as String: false
        ]
    }

    private func metaSelector(provider: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: metadataService,
            kSecAttrAccount as String: "\(account)-meta-\(provider)",
            kSecAttrSynchronizable as String: false
        ]
    }

    private func exists(_ selector: [String: Any]) -> Bool {
        SecItemCopyMatching(selector as CFDictionary, nil) == errSecSuccess
    }

    private func readSecret(_ selector: [String: Any]) throws -> String? {
        var query = selector
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess,
              let data = item as? Data,
              let value = String(data: data, encoding: .utf8),
              !value.isEmpty
        else {
            throw LiveError.locked
        }
        return value
    }

    private func writeSecret(_ value: String, selector: [String: Any]) -> Bool {
        let data: [String: Any] = [
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            kSecValueData as String: Data(value.utf8)
        ]
        var status = SecItemAdd(selector.merging(data) { _, new in new } as CFDictionary, nil)
        if status == errSecDuplicateItem {
            status = SecItemUpdate(selector as CFDictionary, data as CFDictionary)
        }
        return status == errSecSuccess
    }

    private func deleteItem(_ selector: [String: Any]) -> Bool {
        let status = SecItemDelete(selector as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }

    func hasLocalKey(provider: String) -> Bool {
        exists(localSelector(provider: provider))
    }

    func readLocalKey(provider: String) throws -> String? {
        try readSecret(localSelector(provider: provider))
    }

    func saveLocalKey(_ key: String, provider: String, updatedAt: Date) -> Bool {
        guard writeSecret(key, selector: localSelector(provider: provider)) else { return false }
        let meta = AIProviderKeyMetadata(
            provider: provider,
            displayName: AIKeyValidation.displayName(for: provider),
            configured: true,
            last4: AIKeyValidation.last4(of: key),
            updatedAt: updatedAt,
            lastSyncedAt: nil,
            revision: 0,
            source: .local
        )
        return saveMetadata(meta)
    }

    func deleteLocalKey(provider: String) -> Bool {
        let deleted = deleteItem(localSelector(provider: provider))
        if deleted {
            let current = readStoredMetadata(provider: provider)
            if current?.source == .local && !hasVaultCachedKey(provider: provider) {
                _ = saveMetadata(.unconfigured(provider: provider))
            }
        }
        return deleted
    }

    func hasVaultCachedKey(provider: String) -> Bool {
        exists(cacheSelector(provider: provider))
    }

    func readVaultCachedKey(provider: String) throws -> String? {
        try readSecret(cacheSelector(provider: provider))
    }

    func saveVaultCachedKey(_ key: String, metadata: AIProviderKeyMetadata) -> Bool {
        guard writeSecret(key, selector: cacheSelector(provider: metadata.provider)) else { return false }
        var normalized = metadata
        normalized.configured = true
        normalized.source = .vaultCache
        if normalized.last4 == nil {
            normalized.last4 = AIKeyValidation.last4(of: key)
        }
        return saveMetadata(normalized)
    }

    func deleteVaultCachedKey(provider: String) -> Bool {
        let deleted = deleteItem(cacheSelector(provider: provider))
        if deleted {
            if hasLocalKey(provider: provider) {
                let current = readStoredMetadata(provider: provider)
                if current?.source == .vaultCache {
                    _ = saveMetadata(AIProviderKeyMetadata(
                        provider: provider,
                        displayName: AIKeyValidation.displayName(for: provider),
                        configured: true,
                        last4: nil,
                        updatedAt: nil,
                        lastSyncedAt: nil,
                        revision: 0,
                        source: .local
                    ))
                }
            } else {
                _ = saveMetadata(.unconfigured(provider: provider))
            }
        }
        return deleted
    }

    private func readStoredMetadata(provider: String) -> AIProviderKeyMetadata? {
        var query = metaSelector(provider: provider)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data,
              let decoded = try? JSONDecoder().decode(AIProviderKeyMetadata.self, from: data)
        else { return nil }
        return decoded
    }

    func readMetadata(provider: String) -> AIProviderKeyMetadata {
        let hasCache = hasVaultCachedKey(provider: provider)
        let hasLocal = hasLocalKey(provider: provider)
        if let stored = readStoredMetadata(provider: provider) {
            if stored.source == .vaultCache && hasCache {
                return stored
            }
            if stored.source == .local && hasLocal {
                return stored
            }
        }
        if hasCache {
            return AIProviderKeyMetadata(
                provider: provider,
                displayName: AIKeyValidation.displayName(for: provider),
                configured: true,
                last4: nil,
                updatedAt: nil,
                lastSyncedAt: nil,
                revision: 0,
                source: .vaultCache
            )
        }
        if hasLocal {
            // Backward compatibility with legacy local key saved prior to #90
            return AIProviderKeyMetadata(
                provider: provider,
                displayName: AIKeyValidation.displayName(for: provider),
                configured: true,
                last4: nil,
                updatedAt: nil,
                lastSyncedAt: nil,
                revision: 0,
                source: .local
            )
        }
        return .unconfigured(provider: provider)
    }

    func saveMetadata(_ metadata: AIProviderKeyMetadata) -> Bool {
        guard let encoded = try? JSONEncoder().encode(metadata) else { return false }
        let selector = metaSelector(provider: metadata.provider)
        let attrs: [String: Any] = [
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            kSecValueData as String: encoded
        ]
        var status = SecItemAdd(selector.merging(attrs) { _, new in new } as CFDictionary, nil)
        if status == errSecDuplicateItem {
            status = SecItemUpdate(selector as CFDictionary, attrs as CFDictionary)
        }
        return status == errSecSuccess
    }

    func deleteAll(provider: String) -> Bool {
        let a = deleteItem(localSelector(provider: provider))
        let b = deleteItem(cacheSelector(provider: provider))
        let c = deleteItem(metaSelector(provider: provider))
        return a && b && c
    }
}

/// Deterministic thread-safe in-memory key store for SwiftPM unit tests.
final class InMemoryAIKeyStore: AIKeySecureStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var localKeys: [String: String] = [:]
    private var cacheKeys: [String: String] = [:]
    private var metadataByProvider: [String: AIProviderKeyMetadata] = [:]

    init() {}

    func hasLocalKey(provider: String) -> Bool {
        lock.withLock { localKeys[provider] != nil }
    }

    func readLocalKey(provider: String) throws -> String? {
        lock.withLock { localKeys[provider] }
    }

    func saveLocalKey(_ key: String, provider: String, updatedAt: Date) -> Bool {
        lock.withLock {
            localKeys[provider] = key
            metadataByProvider[provider] = AIProviderKeyMetadata(
                provider: provider,
                displayName: AIKeyValidation.displayName(for: provider),
                configured: true,
                last4: AIKeyValidation.last4(of: key),
                updatedAt: updatedAt,
                lastSyncedAt: nil,
                revision: 0,
                source: .local
            )
            return true
        }
    }

    func deleteLocalKey(provider: String) -> Bool {
        lock.withLock {
            localKeys.removeValue(forKey: provider)
            if metadataByProvider[provider]?.source == .local && cacheKeys[provider] == nil {
                metadataByProvider[provider] = .unconfigured(provider: provider)
            }
            return true
        }
    }

    func hasVaultCachedKey(provider: String) -> Bool {
        lock.withLock { cacheKeys[provider] != nil }
    }

    func readVaultCachedKey(provider: String) throws -> String? {
        lock.withLock { cacheKeys[provider] }
    }

    func saveVaultCachedKey(_ key: String, metadata: AIProviderKeyMetadata) -> Bool {
        lock.withLock {
            cacheKeys[metadata.provider] = key
            var normalized = metadata
            normalized.configured = true
            normalized.source = .vaultCache
            if normalized.last4 == nil {
                normalized.last4 = AIKeyValidation.last4(of: key)
            }
            metadataByProvider[metadata.provider] = normalized
            return true
        }
    }

    func deleteVaultCachedKey(provider: String) -> Bool {
        lock.withLock {
            cacheKeys.removeValue(forKey: provider)
            if localKeys[provider] == nil {
                metadataByProvider[provider] = .unconfigured(provider: provider)
            } else if metadataByProvider[provider]?.source == .vaultCache {
                let localKey = localKeys[provider]!
                metadataByProvider[provider] = AIProviderKeyMetadata(
                    provider: provider,
                    displayName: AIKeyValidation.displayName(for: provider),
                    configured: true,
                    last4: AIKeyValidation.last4(of: localKey),
                    updatedAt: nil,
                    lastSyncedAt: nil,
                    revision: 0,
                    source: .local
                )
            }
            return true
        }
    }

    func readMetadata(provider: String) -> AIProviderKeyMetadata {
        lock.withLock {
            if let meta = metadataByProvider[provider] {
                if meta.source == .vaultCache && cacheKeys[provider] != nil {
                    return meta
                }
                if meta.source == .local && localKeys[provider] != nil {
                    return meta
                }
            }
            if let cached = cacheKeys[provider] {
                return AIProviderKeyMetadata(
                    provider: provider,
                    displayName: AIKeyValidation.displayName(for: provider),
                    configured: true,
                    last4: AIKeyValidation.last4(of: cached),
                    updatedAt: nil,
                    lastSyncedAt: nil,
                    revision: 0,
                    source: .vaultCache
                )
            }
            if let local = localKeys[provider] {
                return AIProviderKeyMetadata(
                    provider: provider,
                    displayName: AIKeyValidation.displayName(for: provider),
                    configured: true,
                    last4: AIKeyValidation.last4(of: local),
                    updatedAt: nil,
                    lastSyncedAt: nil,
                    revision: 0,
                    source: .local
                )
            }
            return .unconfigured(provider: provider)
        }
    }

    func saveMetadata(_ metadata: AIProviderKeyMetadata) -> Bool {
        lock.withLock {
            metadataByProvider[metadata.provider] = metadata
            return true
        }
    }

    func deleteAll(provider: String) -> Bool {
        lock.withLock {
            localKeys.removeValue(forKey: provider)
            cacheKeys.removeValue(forKey: provider)
            metadataByProvider.removeValue(forKey: provider)
            return true
        }
    }
}

// MARK: - AI Key Sync & 7-Day Cache Coordinator

@MainActor @Observable
final class VaultAIKeyCoordinator {
    let storage: any AIKeySecureStoring
    private let client: any VaultAIKeysTransporting
    private var credentialsProvider: @Sendable () -> SyncCredentials?
    private let now: @Sendable () -> Date

    var onDeviceRevoked: (() -> Void)?

    private(set) var metadata: AIProviderKeyMetadata
    private(set) var linkNotice: String?
    private(set) var lastError: String?
    private(set) var isPaired: Bool

    var isCacheExpired: Bool {
        metadata.isCacheExpired(at: now())
    }

    /// True only when a usable (non-expired) key is available for Live Coach.
    var configured: Bool {
        metadata.isUsable(at: now())
    }

    /// True when either a usable key exists OR a vault-cached key exists but expired
    /// (so Live Coach can show "Reconnect to your Mac vault to use Live Coach.").
    var hasKeyOrExpiredCache: Bool {
        metadata.configured
    }

    var hasLocalKey: Bool {
        storage.hasLocalKey(provider: VaultAIKeyConstants.defaultProvider)
    }

    var hasVaultCache: Bool {
        storage.hasVaultCachedKey(provider: VaultAIKeyConstants.defaultProvider)
    }

    init(
        storage: any AIKeySecureStoring = KeychainAIKeyStore(),
        client: any VaultAIKeysTransporting = VaultAIKeysClient(),
        credentialsProvider: @escaping @Sendable () -> SyncCredentials? = { nil },
        now: @escaping @Sendable () -> Date = { .now }
    ) {
        self.storage = storage
        self.client = client
        self.credentialsProvider = credentialsProvider
        self.now = now
        self.metadata = storage.readMetadata(provider: VaultAIKeyConstants.defaultProvider)
        self.isPaired = credentialsProvider() != nil
    }

    func updateCredentialsProvider(_ provider: @escaping @Sendable () -> SyncCredentials?) {
        self.credentialsProvider = provider
        self.isPaired = provider() != nil
        refresh()
    }

    func refresh() {
        isPaired = credentialsProvider() != nil
        metadata = storage.readMetadata(provider: VaultAIKeyConstants.defaultProvider)
    }

    func dismissLinkNotice() {
        linkNotice = nil
    }

    /// Returns the active Gemini API key for direct connection to Google Gemini Live.
    /// Works offline while the 7-day vault cache is valid; refuses expired cache with
    /// `LiveError.vaultCacheExpired` ("Reconnect to your Mac vault to use Live Coach.").
    func credential(provider: String = VaultAIKeyConstants.defaultProvider) throws -> String {
        let current = storage.readMetadata(provider: provider)
        metadata = current

        switch current.source {
        case .vaultCache:
            if current.isCacheExpired(at: now()) {
                throw LiveError.vaultCacheExpired
            }
            guard let cached = try storage.readVaultCachedKey(provider: provider), !cached.isEmpty else {
                throw LiveError.locked
            }
            return cached
        case .local:
            guard let local = try storage.readLocalKey(provider: provider), !local.isEmpty else {
                throw LiveError.locked
            }
            return local
        case .none:
            throw LiveError.locked
        }
    }

    /// Synchronous offline-only save (Rule 6: unpaired mode stays local).
    @discardableResult
    func saveLocalOffline(_ raw: String, provider: String = VaultAIKeyConstants.defaultProvider) -> Bool {
        guard let key = AIKeyValidation.validateKey(raw) else { return false }
        guard storage.saveLocalKey(key, provider: provider, updatedAt: now()) else { return false }
        lastError = nil
        refresh()
        return true
    }

    /// Saves a key to the Mac vault when paired (Rule 2c & Rule 4), or locally when unpaired (Rule 6).
    @discardableResult
    func saveKey(_ raw: String, provider: String = VaultAIKeyConstants.defaultProvider) async -> Bool {
        guard let key = AIKeyValidation.validateKey(raw) else {
            lastError = "Couldn’t store this key. Check the value and try again."
            return false
        }
        guard let creds = credentialsProvider() else {
            let ok = saveLocalOffline(key, provider: provider)
            if !ok {
                lastError = "Couldn’t store this key. Check the value and unlock your iPhone."
            }
            return ok
        }

        do {
            let resp = try await client.saveKey(
                credentials: creds,
                provider: provider,
                apiKey: key,
                ifAbsent: false
            )
            let syncedAt = now()
            let keyToCache = resp.apiKey ?? key
            let newMeta = AIProviderKeyMetadata(
                provider: resp.provider,
                displayName: resp.displayName ?? AIKeyValidation.displayName(for: resp.provider),
                configured: true,
                last4: resp.last4 ?? AIKeyValidation.last4(of: keyToCache),
                updatedAt: Self.parseISO(resp.updatedAt) ?? syncedAt,
                lastSyncedAt: syncedAt,
                revision: resp.revision,
                source: .vaultCache
            )
            guard storage.saveVaultCachedKey(keyToCache, metadata: newMeta) else {
                lastError = "Saved on your Mac vault, but couldn’t update the local cache."
                return false
            }
            _ = storage.deleteLocalKey(provider: provider)
            linkNotice = nil
            lastError = nil
            refresh()
            return true
        } catch SyncClientError.deviceRevoked {
            clearVaultCache()
            onDeviceRevoked?()
            lastError = "This phone was revoked on your Mac vault."
            return false
        } catch {
            lastError = "Couldn’t reach your Mac vault to save the key. Reconnect and try again."
            return false
        }
    }

    /// Removes the key from the Mac vault when paired (Rule 4), or locally when unpaired.
    @discardableResult
    func forgetKey(provider: String = VaultAIKeyConstants.defaultProvider) async -> Bool {
        guard let creds = credentialsProvider() else {
            let ok = forgetLocalOnly(provider: provider)
            return ok
        }

        do {
            _ = try await client.deleteKey(credentials: creds, provider: provider)
            _ = storage.deleteVaultCachedKey(provider: provider)
            _ = storage.deleteLocalKey(provider: provider)
            linkNotice = nil
            lastError = nil
            refresh()
            return true
        } catch SyncClientError.deviceRevoked {
            clearVaultCache()
            onDeviceRevoked?()
            lastError = "This phone was revoked on your Mac vault."
            return false
        } catch {
            lastError = "Couldn’t reach your Mac vault to remove the key. Reconnect and try again."
            return false
        }
    }

    /// Synchronous local forget (used for offline mode and full local app reset).
    @discardableResult
    func forgetLocalOnly(provider: String = VaultAIKeyConstants.defaultProvider) -> Bool {
        let ok = storage.deleteAll(provider: provider)
        linkNotice = nil
        lastError = nil
        refresh()
        return ok
    }

    /// Immediately deletes the phone's cached vault key on revocation, sign-out, or unlink (Rule 5).
    func clearVaultCache(provider: String = VaultAIKeyConstants.defaultProvider) {
        _ = storage.deleteVaultCachedKey(provider: provider)
        linkNotice = nil
        refresh()
    }

    /// Hook called on link or pair (Google approval, manual pairing, or onboarding v2 #84).
    /// Implements Rule 2:
    /// - Phone has local key, vault has none: upload over E2EE v2, confirm vault stored it,
    ///   delete phone's own local copy, keep only cached copy.
    /// - Both have a key: vault wins, delete phone's own local copy, show one-line notice.
    /// - Neither has one (or phone has none): fetch vault key if present, or stay unconfigured.
    @discardableResult
    func onVaultLinked(
        credentials: SyncCredentials,
        provider: String = VaultAIKeyConstants.defaultProvider
    ) async -> AIKeyLinkOutcome {
        isPaired = true
        lastError = nil

        if storage.hasLocalKey(provider: provider),
           let localKey = (try? storage.readLocalKey(provider: provider)) ?? nil,
           let validatedLocal = AIKeyValidation.validateKey(localKey) {
            do {
                let resp = try await client.saveKey(
                    credentials: credentials,
                    provider: provider,
                    apiKey: validatedLocal,
                    ifAbsent: true
                )
                let syncedAt = now()
                guard let resolvedKey = resp.apiKey, !resolvedKey.isEmpty else {
                    return .vaultUnreachableKeptLocal
                }
                let newMeta = AIProviderKeyMetadata(
                    provider: resp.provider,
                    displayName: resp.displayName ?? AIKeyValidation.displayName(for: resp.provider),
                    configured: true,
                    last4: resp.last4 ?? AIKeyValidation.last4(of: resolvedKey),
                    updatedAt: Self.parseISO(resp.updatedAt) ?? syncedAt,
                    lastSyncedAt: syncedAt,
                    revision: resp.revision,
                    source: .vaultCache
                )
                guard storage.saveVaultCachedKey(resolvedKey, metadata: newMeta) else {
                    return .vaultUnreachableKeptLocal
                }
                // Only delete the phone's own local copy AFTER the vault has confirmed!
                _ = storage.deleteLocalKey(provider: provider)
                refresh()

                if resp.outcome == "vault_wins" {
                    linkNotice = VaultAIKeyConstants.vaultWinsNotice
                    return .vaultWonReplacedLocal(
                        metadata: newMeta,
                        notice: VaultAIKeyConstants.vaultWinsNotice
                    )
                } else {
                    linkNotice = nil
                    return .uploadedLocalToVault(newMeta)
                }
            } catch SyncClientError.deviceRevoked {
                clearVaultCache(provider: provider)
                onDeviceRevoked?()
                return .deviceRevoked
            } catch {
                // Vault did NOT confirm: preserve phone's own local key until next sync.
                refresh()
                return .vaultUnreachableKeptLocal
            }
        }

        // Phone has no local key: pull vault state over E2EE v2.
        return await pullFromVault(credentials: credentials, provider: provider)
    }

    /// Alias hook for onboarding v2 (#84) callers.
    @discardableResult
    func onPaired(credentials: SyncCredentials) async -> AIKeyLinkOutcome {
        await onVaultLinked(credentials: credentials)
    }

    /// Periodic / post-sync refresh:
    /// - Reconciles any un-migrated local key (if prior link upload failed offline).
    /// - Refreshes 7-day cache expiry on each successful vault sync (Rule 3).
    /// - Picks up key rotations and removals from the vault or other paired phones (Rule 4).
    /// - Clears cache immediately on revocation (Rule 5).
    @discardableResult
    func syncWithVault(
        credentials: SyncCredentials? = nil,
        provider: String = VaultAIKeyConstants.defaultProvider
    ) async -> AIKeyLinkOutcome? {
        guard let creds = credentials ?? credentialsProvider() else {
            refresh()
            return nil
        }
        if storage.hasLocalKey(provider: provider) {
            return await onVaultLinked(credentials: creds, provider: provider)
        }
        return await pullFromVault(credentials: creds, provider: provider)
    }

    private func pullFromVault(
        credentials: SyncCredentials,
        provider: String
    ) async -> AIKeyLinkOutcome {
        do {
            let resp = try await client.fetchKeys(credentials: credentials)
            let syncedAt = now()
            if let item = resp.providers.first(where: { $0.provider == provider }),
               item.configured,
               let apiKey = item.apiKey,
               !apiKey.isEmpty {
                let newMeta = AIProviderKeyMetadata(
                    provider: item.provider,
                    displayName: item.displayName ?? AIKeyValidation.displayName(for: item.provider),
                    configured: true,
                    last4: item.last4 ?? AIKeyValidation.last4(of: apiKey),
                    updatedAt: Self.parseISO(item.updatedAt) ?? syncedAt,
                    lastSyncedAt: syncedAt,
                    revision: item.revision,
                    source: .vaultCache
                )
                _ = storage.saveVaultCachedKey(apiKey, metadata: newMeta)
                refresh()
                return .syncedFromVault(newMeta)
            } else {
                // Key absent or removed in vault -> clear phone cache (Rule 4).
                _ = storage.deleteVaultCachedKey(provider: provider)
                linkNotice = nil
                refresh()
                return .neitherConfigured
            }
        } catch SyncClientError.deviceRevoked {
            clearVaultCache(provider: provider)
            onDeviceRevoked?()
            return .deviceRevoked
        } catch {
            refresh()
            return .vaultUnreachableKeptLocal
        }
    }

    private static func parseISO(_ raw: String?) -> Date? {
        guard let raw, !raw.isEmpty else { return nil }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = fractional.date(from: raw) { return d }
        let standard = ISO8601DateFormatter()
        standard.formatOptions = [.withInternetDateTime]
        return standard.date(from: raw)
    }
}
