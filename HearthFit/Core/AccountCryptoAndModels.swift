import CryptoKit
import Foundation
import PulseBridgeKit
import Security

// MARK: - Default Account Control Plane Configuration

enum AccountControlPlaneConfig {
    static let defaultBaseURL = URL(string: "https://app.hearthfit.app")!
    static let defaultCallbackScheme = "hearthfit"
    static let defaultRedirectURI = "hearthfit://auth/callback"
    static let allowedRedirectURIs: Set<String> = [
        "hearthfit://auth/callback",
        "app.hearthfit.ios://auth/callback"
    ]

    static func resolveBaseURL(
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> URL {
        #if DEBUG
        if let raw = environment["HEARTH_ACCOUNT_URL"]?.trimmingCharacters(in: .whitespacesAndNewlines),
           let url = URL(string: raw),
           VaultEndpointPolicy.isAllowedBaseURL(url) {
            return url
        }
        #endif
        return defaultBaseURL
    }
}

// MARK: - Errors

enum AccountKeyError: LocalizedError, Equatable, Sendable {
    case invalidPublicKey
    case emptyIdentifier
    case invalidSealedEnvelope
    case vaultPubkeyMismatch
    case requestIdMismatch
    case deviceIdMismatch
    case matchingCodeMismatch
    case decryptionFailed

    var errorDescription: String? {
        switch self {
        case .invalidPublicKey:
            "Invalid X25519 public key."
        case .emptyIdentifier:
            "Request ID and device ID must not be empty."
        case .invalidSealedEnvelope:
            "The enrollment response from the vault was incomplete or invalid."
        case .vaultPubkeyMismatch:
            "The vault public key did not match the verified key."
        case .requestIdMismatch:
            "The enrollment response did not match the active approval request."
        case .deviceIdMismatch:
            "The enrollment response did not match this device."
        case .matchingCodeMismatch:
            "The matching key code did not match the vault public key."
        case .decryptionFailed:
            "Could not decrypt the vault enrollment response."
        }
    }
}

enum AccountAuthError: LocalizedError, Equatable, Sendable {
    case invalidBaseURL
    case disallowedRedirectURI
    case cancelled
    case missingCallbackCode
    case stateMismatch
    case unexpectedTokenInRedirect
    case accountNotAllowed
    case allowlistUnconfigured
    case oauthUnconfigured
    case oauthFailed(String)
    case sessionExpired
    case noVaultLinked
    case vaultMismatch
    case devicePubkeyConflict
    case deviceNotFound
    case serverError(statusCode: Int, code: String, message: String)
    case unreachable(String)
    case invalidResponse

    var errorDescription: String? {
        switch self {
        case .invalidBaseURL:
            "The account service address must use HTTPS."
        case .disallowedRedirectURI:
            "The app sign-in callback URI is not allowed."
        case .cancelled:
            "Sign-in was canceled."
        case .missingCallbackCode:
            "Sign-in did not return an authorization code."
        case .stateMismatch:
            "Sign-in verification failed (state mismatch). Please try again."
        case .unexpectedTokenInRedirect:
            "Rejected an unexpected token in the sign-in redirect."
        case .accountNotAllowed:
            "This Google account is not allowed for this Hearth Fit service."
        case .allowlistUnconfigured:
            "Sign-in is currently unavailable because the account allowlist is not configured."
        case .oauthUnconfigured:
            "Google sign-in is not configured on the account service."
        case .oauthFailed(let reason):
            "Google sign-in could not be completed (\(reason))."
        case .sessionExpired:
            "Your Google account session expired. Sign in again to manage your vault."
        case .noVaultLinked:
            "Link your Mac vault first."
        case .vaultMismatch:
            "Your account's primary vault changed. Refresh to see the current vault."
        case .devicePubkeyConflict:
            "This device ID is already active with a different key."
        case .deviceNotFound:
            "Device was not found on this account."
        case .serverError(_, _, let message):
            message
        case .unreachable(let detail):
            detail.isEmpty ? "Can't reach the Hearth Fit account service." : detail
        case .invalidResponse:
            "Received an unexpected response from the account service."
        }
    }
}

// MARK: - Deterministic Public Key Fingerprints & Pairing Matching Codes (docs/ACCOUNT_API.md §2)

enum AccountKeyMatching {
    /// Decodes a 32-byte X25519 public key from either standard Base64 or 64-character hex.
    static func decodeX25519PublicKey(_ raw: String) throws -> Data {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw AccountKeyError.invalidPublicKey }

        if trimmed.count == 64, let hexBytes = try? E2EECrypto.hexDecode(trimmed), hexBytes.count == 32 {
            return hexBytes
        }
        if let b64Bytes = Data(base64Encoded: trimmed), b64Bytes.count == 32 {
            return b64Bytes
        }
        throw AccountKeyError.invalidPublicKey
    }

    static func canonicalBase64PublicKey(_ raw: String) throws -> String {
        try decodeX25519PublicKey(raw).base64EncodedString()
    }

    static func canonicalHexPublicKey(_ raw: String) throws -> String {
        try E2EECrypto.hexEncode(decodeX25519PublicKey(raw)).lowercased()
    }

    /// Deterministic public key fingerprint `XXXX-XXXX` (`docs/ACCOUNT_API.md` §2.1):
    /// `SHA-256(UTF8("hearthfit-pubkey-fp-v1:") || raw_bytes)[0..4]` in uppercase hex.
    static func publicKeyFingerprint(_ rawPublicKey: String) throws -> String {
        let rawBytes = try decodeX25519PublicKey(rawPublicKey)
        var input = Data("hearthfit-pubkey-fp-v1:".utf8)
        input.append(rawBytes)
        let digest = Array(SHA256.hash(data: input))
        let hex = digest.prefix(4).map { String(format: "%02X", $0) }.joined()
        return "\(hex.prefix(4))-\(hex.dropFirst(4))"
    }

    /// Deterministic 6-digit matching code `XXX-XXX` (`docs/ACCOUNT_API.md` §2.2):
    /// `SHA-256("hearthfit-pair-match-v1\n<request_id>\n<device_id>\n<device_pubkey_b64>\n<vault_pubkey_b64>")`.
    static func matchingCode(
        requestId: String,
        deviceId: String,
        devicePubkey: String,
        vaultPubkey: String
    ) throws -> String {
        let req = requestId.trimmingCharacters(in: .whitespacesAndNewlines)
        let dev = deviceId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !req.isEmpty, !dev.isEmpty else { throw AccountKeyError.emptyIdentifier }

        let deviceB64 = try canonicalBase64PublicKey(devicePubkey)
        let vaultB64 = try canonicalBase64PublicKey(vaultPubkey)
        let message = "hearthfit-pair-match-v1\n\(req)\n\(dev)\n\(deviceB64)\n\(vaultB64)"
        let digest = Array(SHA256.hash(data: Data(message.utf8)))
        let value = ((UInt32(digest[0]) << 16) | (UInt32(digest[1]) << 8) | UInt32(digest[2])) % 1_000_000
        return String(format: "%03u-%03u", value / 1000, value % 1000)
    }

    static func constantTimeEqual(_ lhs: String, _ rhs: String) -> Bool {
        let a = Array(lhs.utf8)
        let b = Array(rhs.utf8)
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count {
            diff |= a[i] ^ b[i]
        }
        return diff == 0
    }
}

// MARK: - PKCE S256 & Brokered Mobile OAuth Helpers (docs/ACCOUNT_API.md §4.4 - §4.6)

struct AccountPKCE: Equatable, Sendable {
    let verifier: String
    let challenge: String
    let state: String

    init(verifier: String, state: String) {
        self.verifier = verifier
        self.challenge = Self.s256Challenge(for: verifier)
        self.state = state
    }

    static func generate() -> AccountPKCE {
        AccountPKCE(
            verifier: randomBase64URL(byteCount: 32),
            state: randomBase64URL(byteCount: 24)
        )
    }

    static func s256Challenge(for verifier: String) -> String {
        let digest = Data(SHA256.hash(data: Data(verifier.utf8)))
        return base64URLEncode(digest)
    }

    static func randomBase64URL(byteCount: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        let status = SecRandomCopyBytes(kSecRandomDefault, byteCount, &bytes)
        if status != errSecSuccess {
            for i in 0..<byteCount {
                bytes[i] = UInt8.random(in: 0...255)
            }
        }
        return base64URLEncode(Data(bytes))
    }

    static func base64URLEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    /// Builds `GET /api/v1/auth/mobile/start` with PKCE S256, state, and allowlisted callback URI.
    static func buildMobileStartURL(
        baseURL: URL,
        redirectURI: String = AccountControlPlaneConfig.defaultRedirectURI,
        pkce: AccountPKCE,
        deviceName: String? = nil
    ) throws -> URL {
        guard VaultEndpointPolicy.isAllowedBaseURL(baseURL) else {
            throw AccountAuthError.invalidBaseURL
        }
        guard AccountControlPlaneConfig.allowedRedirectURIs.contains(redirectURI) else {
            throw AccountAuthError.disallowedRedirectURI
        }
        var components = URLComponents(
            url: baseURL.appending(path: "/api/v1/auth/mobile/start"),
            resolvingAgainstBaseURL: false
        )
        var items: [URLQueryItem] = [
            URLQueryItem(name: "code_challenge", value: pkce.challenge),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "state", value: pkce.state),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "platform", value: "ios")
        ]
        if let deviceName = deviceName?.trimmingCharacters(in: .whitespacesAndNewlines),
           !deviceName.isEmpty {
            items.append(URLQueryItem(name: "device_name", value: String(deviceName.prefix(80))))
        }
        components?.queryItems = items
        guard let url = components?.url else {
            throw AccountAuthError.invalidBaseURL
        }
        return url
    }

    /// Validates the brokered mobile callback URL, checking state in constant time and rejecting
    /// any redirect carrying raw session or Google tokens.
    static func parseCallbackURL(
        _ callbackURL: URL,
        expectedRedirectURI: String = AccountControlPlaneConfig.defaultRedirectURI,
        expectedState: String
    ) -> Result<String, AccountAuthError> {
        guard let expected = URLComponents(string: expectedRedirectURI),
              let actual = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false),
              actual.scheme?.lowercased() == expected.scheme?.lowercased(),
              actual.host?.lowercased() == expected.host?.lowercased(),
              actual.path == expected.path
        else {
            return .failure(.disallowedRedirectURI)
        }

        let queryItems = actual.queryItems ?? []
        let params = Dictionary(
            queryItems.compactMap { item -> (String, String)? in
                guard let value = item.value else { return nil }
                return (item.name.lowercased(), value)
            },
            uniquingKeysWith: { first, _ in first }
        )

        // Spec §8.2 step 3 & §13 criterion 4: No Google token or Hearth Fit session token may appear in a URL.
        let forbiddenKeys: Set<String> = [
            "session_token", "access_token", "id_token", "refresh_token", "device_token", "token"
        ]
        if !forbiddenKeys.isDisjoint(with: params.keys) {
            return .failure(.unexpectedTokenInRedirect)
        }
        if let fragment = actual.fragment?.lowercased(),
           forbiddenKeys.contains(where: { fragment.contains("\($0)=") }) {
            return .failure(.unexpectedTokenInRedirect)
        }

        guard let returnedState = params["state"],
              !returnedState.isEmpty,
              AccountKeyMatching.constantTimeEqual(returnedState, expectedState)
        else {
            return .failure(.stateMismatch)
        }

        if let errorCode = params["error"]?.trimmingCharacters(in: .whitespacesAndNewlines),
           !errorCode.isEmpty {
            switch errorCode {
            case "account_not_allowed":
                return .failure(.accountNotAllowed)
            case "allowlist_unconfigured":
                return .failure(.allowlistUnconfigured)
            case "oauth_unconfigured":
                return .failure(.oauthUnconfigured)
            case "invalid_state":
                return .failure(.stateMismatch)
            case "access_denied":
                return .failure(.cancelled)
            default:
                return .failure(.oauthFailed(errorCode))
            }
        }

        guard let code = params["code"]?.trimmingCharacters(in: .whitespacesAndNewlines),
              !code.isEmpty
        else {
            return .failure(.missingCallbackCode)
        }
        return .success(code)
    }
}

// MARK: - Sealed Enrollment Decryption (docs/ACCOUNT_API.md §6.4 & vault/crates/server/src/account.rs)

struct SealedEnrollmentEnvelope: Codable, Equatable, Sendable {
    let version: UInt8
    let vaultPubkeyX25519: String
    let ephemeralPubkeyB64: String
    let nonceB64: String
    let ciphertextB64: String

    enum CodingKeys: String, CodingKey {
        case version
        case vaultPubkeyX25519 = "vault_pubkey_x25519"
        case ephemeralPubkeyB64 = "ephemeral_pubkey_b64"
        case nonceB64 = "nonce_b64"
        case ciphertextB64 = "ciphertext_b64"
    }
}

struct SealedEnrollmentPayload: Codable, Equatable, Sendable {
    let requestId: String?
    let deviceId: String?
    let deviceToken: String
    let vaultPubkeyX25519: String
    let relayUrl: String?
    let vaultId: String?
    let matchingCode: String?
    let approvedAt: String?

    enum CodingKeys: String, CodingKey {
        case requestId = "request_id"
        case deviceId = "device_id"
        case deviceToken = "device_token"
        case vaultPubkeyX25519 = "vault_pubkey_x25519"
        case relayUrl = "relay_url"
        case vaultId = "vault_id"
        case matchingCode = "matching_code"
        case approvedAt = "approved_at"
    }
}

enum SealedEnrollmentCrypto {
    static func completionPath(requestId: String) -> String {
        "/api/v1/account/enrollments/\(requestId)/complete"
    }

    /// Seals an enrollment payload from a vault keypair to a phone public key (used in tests
    /// and matches `vault/crates/server/src/account.rs::seal_enrollment_for_phone`).
    static func sealForPhone(
        vaultPrivateKey: Curve25519.KeyAgreement.PrivateKey,
        phonePubkey: String,
        requestId: String,
        deviceId: String,
        payload: SealedEnrollmentPayload
    ) throws -> SealedEnrollmentEnvelope {
        let phoneHex = try AccountKeyMatching.canonicalHexPublicKey(phonePubkey)
        let plaintext = try JSONEncoder().encode(payload)
        let e2ee = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: vaultPrivateKey,
            recipientPubkeyHex: phoneHex,
            deviceId: deviceId,
            method: "POST",
            path: completionPath(requestId: requestId),
            plaintext: plaintext
        )
        return SealedEnrollmentEnvelope(
            version: e2ee.version,
            vaultPubkeyX25519: vaultPrivateKey.publicKey.rawRepresentation.base64EncodedString(),
            ephemeralPubkeyB64: e2ee.ephemeralPubkeyB64,
            nonceB64: e2ee.nonceB64,
            ciphertextB64: e2ee.ciphertextB64
        )
    }

    /// Opens and strictly verifies a vault-sealed v2 E2EE enrollment envelope on the phone.
    /// Rejects any key substitution, request mismatch, or matching-code mismatch.
    static func openOnPhone(
        envelope: SealedEnrollmentEnvelope,
        devicePrivateKey: Curve25519.KeyAgreement.PrivateKey,
        expectedVaultPubkey: String,
        requestId: String,
        deviceId: String,
        expectedMatchCode: String
    ) throws -> SealedEnrollmentPayload {
        guard envelope.version == 2 else {
            throw AccountKeyError.invalidSealedEnvelope
        }
        let expectedVaultHex = try AccountKeyMatching.canonicalHexPublicKey(expectedVaultPubkey)
        let wireVaultHex = try AccountKeyMatching.canonicalHexPublicKey(envelope.vaultPubkeyX25519)
        guard wireVaultHex == expectedVaultHex else {
            throw AccountKeyError.vaultPubkeyMismatch
        }

        let e2ee = E2EEEnvelope(
            version: envelope.version,
            deviceId: deviceId,
            ephemeralPubkeyB64: envelope.ephemeralPubkeyB64,
            nonceB64: envelope.nonceB64,
            ciphertextB64: envelope.ciphertextB64
        )

        let plaintext: Data
        do {
            plaintext = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: devicePrivateKey,
                expectedSenderPubkeyHex: expectedVaultHex,
                method: "POST",
                path: completionPath(requestId: requestId),
                envelope: e2ee
            )
        } catch {
            throw AccountKeyError.decryptionFailed
        }

        let payload: SealedEnrollmentPayload
        do {
            payload = try JSONDecoder().decode(SealedEnrollmentPayload.self, from: plaintext)
        } catch {
            throw AccountKeyError.invalidSealedEnvelope
        }

        guard !payload.deviceToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw AccountKeyError.invalidSealedEnvelope
        }
        if let payloadRequestId = payload.requestId, payloadRequestId != requestId {
            throw AccountKeyError.requestIdMismatch
        }
        if let payloadDeviceId = payload.deviceId, payloadDeviceId != deviceId {
            throw AccountKeyError.deviceIdMismatch
        }

        let decryptedVaultHex = try AccountKeyMatching.canonicalHexPublicKey(payload.vaultPubkeyX25519)
        guard decryptedVaultHex == expectedVaultHex else {
            throw AccountKeyError.vaultPubkeyMismatch
        }

        let devicePubkeyB64 = devicePrivateKey.publicKey.rawRepresentation.base64EncodedString()
        let recomputedCode = try AccountKeyMatching.matchingCode(
            requestId: requestId,
            deviceId: deviceId,
            devicePubkey: devicePubkeyB64,
            vaultPubkey: decryptedVaultHex
        )
        guard AccountKeyMatching.constantTimeEqual(recomputedCode, expectedMatchCode) else {
            throw AccountKeyError.matchingCodeMismatch
        }
        if let payloadCode = payload.matchingCode,
           !AccountKeyMatching.constantTimeEqual(payloadCode, expectedMatchCode) {
            throw AccountKeyError.matchingCodeMismatch
        }

        return payload
    }
}

// MARK: - Control Plane & Vault E2EE Wire Models (docs/ACCOUNT_API.md)

struct ApiErrorEnvelope: Decodable, Equatable, Sendable {
    let error: String
    let code: String
}

struct AccountUserView: Codable, Equatable, Sendable {
    let id: String
    let googleSub: String
    let email: String
    let displayName: String
    let avatarUrl: String?
    let createdAt: String
    let updatedAt: String
    let lastLoginAt: String?

    enum CodingKeys: String, CodingKey {
        case id
        case googleSub = "google_sub"
        case email
        case displayName = "display_name"
        case avatarUrl = "avatar_url"
        case createdAt = "created_at"
        case updatedAt = "updated_at"
        case lastLoginAt = "last_login_at"
    }
}

struct AccountMetaResponse: Codable, Equatable, Sendable {
    let name: String
    let version: String
    let publicUrl: String
    let authMode: String
    let singleAccount: Bool
    let oauthScopes: [String]
    let mobileRedirectUris: [String]
    let sessionTtlDays: Int
    let mobileCodeTtlSeconds: Int
    let vaultPairCodeTtlSeconds: Int
    let approvalRequestTtlSeconds: Int

    enum CodingKeys: String, CodingKey {
        case name, version
        case publicUrl = "public_url"
        case authMode = "auth_mode"
        case singleAccount = "single_account"
        case oauthScopes = "oauth_scopes"
        case mobileRedirectUris = "mobile_redirect_uris"
        case sessionTtlDays = "session_ttl_days"
        case mobileCodeTtlSeconds = "mobile_code_ttl_seconds"
        case vaultPairCodeTtlSeconds = "vault_pair_code_ttl_seconds"
        case approvalRequestTtlSeconds = "approval_request_ttl_seconds"
    }
}

struct AuthStatusResponse: Codable, Equatable, Sendable {
    let authMode: String
    let googleConfigured: Bool
    let allowlistConfigured: Bool
    let publicUrl: String
    let authenticated: Bool
    let sessionId: String?
    let sessionKind: String?
    let currentUser: AccountUserView?

    enum CodingKeys: String, CodingKey {
        case authMode = "auth_mode"
        case googleConfigured = "google_configured"
        case allowlistConfigured = "allowlist_configured"
        case publicUrl = "public_url"
        case authenticated
        case sessionId = "session_id"
        case sessionKind = "session_kind"
        case currentUser = "current_user"
    }
}

struct MobileExchangeRequest: Codable, Equatable, Sendable {
    let code: String
    let codeVerifier: String
    let redirectUri: String
    let deviceId: String?
    let platform: String
    let deviceName: String?

    enum CodingKeys: String, CodingKey {
        case code, platform
        case codeVerifier = "code_verifier"
        case redirectUri = "redirect_uri"
        case deviceId = "device_id"
        case deviceName = "device_name"
    }
}

struct MobileExchangeResponse: Codable, Equatable, Sendable {
    let sessionToken: String
    let sessionId: String
    let expiresAt: String
    let user: AccountUserView

    enum CodingKeys: String, CodingKey {
        case user
        case sessionToken = "session_token"
        case sessionId = "session_id"
        case expiresAt = "expires_at"
    }
}

struct LogoutResponse: Codable, Equatable, Sendable {
    let ok: Bool
}

struct LogoutEverywhereRequest: Codable, Equatable, Sendable {
    let confirm: Bool
}

struct LogoutEverywhereResponse: Codable, Equatable, Sendable {
    let ok: Bool
    let revokedSessions: Int
    let revokedDevices: Int

    enum CodingKeys: String, CodingKey {
        case ok
        case revokedSessions = "revoked_sessions"
        case revokedDevices = "revoked_devices"
    }
}

struct AccountVaultSummary: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let deviceName: String
    let os: String
    let appVersion: String
    let vaultPubkeyX25519: String
    let vaultPubkeyFingerprint: String
    let relayUrl: String?
    let isPrimary: Bool
    let online: Bool
    let lastSeenAt: String?
    let revokedAt: String?
    let createdAt: String

    enum CodingKeys: String, CodingKey {
        case id, os, online
        case deviceName = "device_name"
        case appVersion = "app_version"
        case vaultPubkeyX25519 = "vault_pubkey_x25519"
        case vaultPubkeyFingerprint = "vault_pubkey_fingerprint"
        case relayUrl = "relay_url"
        case isPrimary = "is_primary"
        case lastSeenAt = "last_seen_at"
        case revokedAt = "revoked_at"
        case createdAt = "created_at"
    }

    /// Locally computed fingerprint from `vaultPubkeyX25519` (never blindly trusting server string).
    var verifiedFingerprint: String {
        (try? AccountKeyMatching.publicKeyFingerprint(vaultPubkeyX25519)) ?? vaultPubkeyFingerprint
    }
}

struct PrimaryVaultResponse: Codable, Equatable, Sendable {
    let vault: AccountVaultSummary?
    let reason: String?
}

struct VaultUnlinkResponse: Codable, Equatable, Sendable {
    let ok: Bool
    let unlinkedVaultId: String
    let revokedDevices: Int

    enum CodingKeys: String, CodingKey {
        case ok
        case unlinkedVaultId = "unlinked_vault_id"
        case revokedDevices = "revoked_devices"
    }
}

struct CreateApprovalRequestBody: Codable, Equatable, Sendable {
    let vaultId: String
    let deviceId: String
    let ecosystem: String
    let displayName: String
    let devicePubkeyX25519: String

    enum CodingKeys: String, CodingKey {
        case ecosystem
        case vaultId = "vault_id"
        case deviceId = "device_id"
        case displayName = "display_name"
        case devicePubkeyX25519 = "device_pubkey_x25519"
    }
}

struct CreateApprovalRequestResponse: Codable, Equatable, Sendable {
    let requestId: String
    let vaultId: String
    let vaultPubkeyX25519: String
    let status: String
    let matchCode: String
    let expiresAt: String
    let pollIntervalSeconds: Int

    enum CodingKeys: String, CodingKey {
        case status
        case requestId = "request_id"
        case vaultId = "vault_id"
        case vaultPubkeyX25519 = "vault_pubkey_x25519"
        case matchCode = "match_code"
        case expiresAt = "expires_at"
        case pollIntervalSeconds = "poll_interval_seconds"
    }
}

enum ApprovalRequestStatus: String, Codable, Equatable, Sendable {
    case pending
    case approved
    case denied
    case expired
    case completed
}

struct PollApprovalRequestResponse: Codable, Equatable, Sendable {
    let requestId: String
    let vaultId: String
    let status: ApprovalRequestStatus
    let matchCode: String
    let expiresAt: String
    let approvedAt: String?
    let approvedBy: String?
    let sealedEnrollment: SealedEnrollmentEnvelope?

    enum CodingKeys: String, CodingKey {
        case status
        case requestId = "request_id"
        case vaultId = "vault_id"
        case matchCode = "match_code"
        case expiresAt = "expires_at"
        case approvedAt = "approved_at"
        case approvedBy = "approved_by"
        case sealedEnrollment = "sealed_enrollment"
    }
}

struct AckApprovalRequestResponse: Codable, Equatable, Sendable {
    let ok: Bool
    let requestId: String
    let status: String

    enum CodingKeys: String, CodingKey {
        case ok, status
        case requestId = "request_id"
    }
}

struct AttachExistingDeviceRequest: Codable, Equatable, Sendable {
    let vaultId: String
    let deviceId: String
    let ecosystem: String
    let displayName: String
    let devicePubkeyX25519: String

    enum CodingKeys: String, CodingKey {
        case ecosystem
        case vaultId = "vault_id"
        case deviceId = "device_id"
        case displayName = "display_name"
        case devicePubkeyX25519 = "device_pubkey_x25519"
    }
}

struct AccountDeviceView: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let vaultId: String
    let deviceId: String
    let ecosystem: String
    let displayName: String
    let devicePubkeyX25519: String
    let devicePubkeyFingerprint: String
    let enrollmentMode: String
    let status: String
    let createdAt: String
    let revokedAt: String?
    let revocationSource: String?
    let vaultRevocationAckedAt: String?

    enum CodingKeys: String, CodingKey {
        case id, ecosystem, status
        case vaultId = "vault_id"
        case deviceId = "device_id"
        case displayName = "display_name"
        case devicePubkeyX25519 = "device_pubkey_x25519"
        case devicePubkeyFingerprint = "device_pubkey_fingerprint"
        case enrollmentMode = "enrollment_mode"
        case createdAt = "created_at"
        case revokedAt = "revoked_at"
        case revocationSource = "revocation_source"
        case vaultRevocationAckedAt = "vault_revocation_acked_at"
    }

    var isActive: Bool { status == "active" && revokedAt == nil }
}

struct AttachExistingDeviceResponse: Codable, Equatable, Sendable {
    let ok: Bool
    let device: AccountDeviceView
}

struct ListDevicesResponse: Codable, Equatable, Sendable {
    let devices: [AccountDeviceView]
}

struct RevokeDeviceRequest: Codable, Equatable, Sendable {
    let reason: String
}

struct RevokeDeviceResponse: Codable, Equatable, Sendable {
    let ok: Bool
    let deviceId: String
    let revokedSessions: Int

    enum CodingKeys: String, CodingKey {
        case ok
        case deviceId = "device_id"
        case revokedSessions = "revoked_sessions"
    }
}

// MARK: - Paired-Phone E2EE Vault Account Models (vault/crates/server/src/account_routes.rs)

struct VaultPendingEnrollmentItem: Codable, Equatable, Identifiable, Sendable {
    var id: String { requestId }
    let requestId: String
    let deviceId: String
    let ecosystem: String
    let displayName: String
    let devicePubkeyX25519: String
    let matchingCode: String
    let createdAt: String
    let expiresAt: String
    let status: String

    enum CodingKeys: String, CodingKey {
        case ecosystem, status
        case requestId = "request_id"
        case deviceId = "device_id"
        case displayName = "display_name"
        case devicePubkeyX25519 = "device_pubkey_x25519"
        case matchingCode = "matching_code"
        case createdAt = "created_at"
        case expiresAt = "expires_at"
    }
}

struct VerifiedPendingPeerApproval: Equatable, Identifiable, Sendable {
    var id: String { requestId }
    let requestId: String
    let deviceId: String
    let ecosystem: String
    let displayName: String
    let devicePubkeyFingerprint: String
    /// Computed locally on this paired phone from its own pinned vault public key.
    let localMatchCode: String
    let expiresAt: String
}

// MARK: - Manual QR / Code Pairing Payload (Fallback, zero Google account needed)

struct ManualPairingPayload: Equatable, Sendable {
    let baseURL: URL
    let pairingCode: String
    let vaultPubkeyHex: String
    let vaultPubkeyFingerprint: String

    /// Parses a scanned QR string (JSON or `hearthfit://pair?...`) or manual entry fields.
    static func parse(qrString: String) -> ManualPairingPayload? {
        let trimmed = qrString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        // 1. JSON payload: { "url"|"base_url"|"vault_url", "code"|"pairing_code", "vault_pubkey_x25519"|"pubkey" }
        if trimmed.hasPrefix("{"),
           let data = trimmed.data(using: .utf8),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            let rawURL = (obj["url"] ?? obj["base_url"] ?? obj["vault_url"]) as? String
            let rawCode = (obj["code"] ?? obj["pairing_code"]) as? String
            let rawPubkey = (obj["vault_pubkey_x25519"] ?? obj["pubkey"] ?? obj["vault_pubkey"]) as? String
            if let rawURL, let rawCode, let rawPubkey {
                return fromFields(urlString: rawURL, code: rawCode, vaultPubkey: rawPubkey)
            }
        }

        // 2. Deep-link URL: hearthfit://pair?url=...&code=...&pubkey=...
        if let components = URLComponents(string: trimmed),
           let items = components.queryItems {
            let params = Dictionary(
                items.compactMap { item -> (String, String)? in
                    guard let value = item.value else { return nil }
                    return (item.name.lowercased(), value)
                },
                uniquingKeysWith: { first, _ in first }
            )
            let rawURL = params["url"] ?? params["base_url"] ?? params["vault_url"]
            let rawCode = params["code"] ?? params["pairing_code"]
            let rawPubkey = params["vault_pubkey_x25519"] ?? params["pubkey"] ?? params["vault_pubkey"]
            if let rawURL, let rawCode, let rawPubkey {
                return fromFields(urlString: rawURL, code: rawCode, vaultPubkey: rawPubkey)
            }
        }

        return nil
    }

    static func fromFields(urlString: String, code: String, vaultPubkey: String) -> ManualPairingPayload? {
        let trimmedURL = urlString.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedCode = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmedURL),
              VaultEndpointPolicy.isAllowedBaseURL(url),
              !trimmedCode.isEmpty,
              let hex = try? AccountKeyMatching.canonicalHexPublicKey(vaultPubkey),
              let fingerprint = try? AccountKeyMatching.publicKeyFingerprint(hex)
        else {
            return nil
        }
        return ManualPairingPayload(
            baseURL: url,
            pairingCode: trimmedCode,
            vaultPubkeyHex: hex,
            vaultPubkeyFingerprint: fingerprint
        )
    }
}

// MARK: - Keychain Persistence (Account Session, Local Device Identity, Vault Credentials Protocol)

struct StoredAccountSession: Codable, Equatable, Sendable {
    var baseURL: String
    var sessionToken: String
    var sessionId: String
    var expiresAt: String
    var user: AccountUserView
    var linkedVaultId: String?
    var linkedVaultName: String?
    var linkedVaultPubkeyHex: String?
    var linkedDeviceId: String?
    var isAccountLinkedPairing: Bool

    init(
        baseURL: String,
        sessionToken: String,
        sessionId: String,
        expiresAt: String,
        user: AccountUserView,
        linkedVaultId: String? = nil,
        linkedVaultName: String? = nil,
        linkedVaultPubkeyHex: String? = nil,
        linkedDeviceId: String? = nil,
        isAccountLinkedPairing: Bool = false
    ) {
        self.baseURL = baseURL
        self.sessionToken = sessionToken
        self.sessionId = sessionId
        self.expiresAt = expiresAt
        self.user = user
        self.linkedVaultId = linkedVaultId
        self.linkedVaultName = linkedVaultName
        self.linkedVaultPubkeyHex = linkedVaultPubkeyHex
        self.linkedDeviceId = linkedDeviceId
        self.isAccountLinkedPairing = isAccountLinkedPairing
    }
}

protocol AccountSessionStoring: Sendable {
    func load() -> StoredAccountSession?
    @discardableResult func save(_ session: StoredAccountSession) -> Bool
    func clear()
}

struct KeychainAccountSessionStore: AccountSessionStoring {
    let service: String
    let account: String

    init(
        service: String = "app.hearthfit.account.session",
        account: String = "account-session-v1"
    ) {
        self.service = service
        self.account = account
    }

    func load() -> StoredAccountSession? {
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
              let session = try? JSONDecoder().decode(StoredAccountSession.self, from: data),
              !session.sessionToken.isEmpty
        else {
            return nil
        }
        return session
    }

    @discardableResult
    func save(_ session: StoredAccountSession) -> Bool {
        guard !session.sessionToken.isEmpty,
              let url = URL(string: session.baseURL),
              VaultEndpointPolicy.isAllowedBaseURL(url),
              let data = try? JSONEncoder().encode(session)
        else {
            return false
        }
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
}

struct LocalDeviceIdentity: Sendable {
    let deviceId: String
    let privateKey: X25519Identity

    var publicKeyBase64: String {
        privateKey.publicKey.rawRepresentation.base64EncodedString()
    }

    var publicKeyHex: String {
        E2EECrypto.hexEncode(privateKey.publicKey.rawRepresentation)
    }
}

protocol DeviceIdentityStoring: Sendable {
    func loadOrCreate(defaultDeviceIdPrefix: String) -> LocalDeviceIdentity
    func save(_ identity: LocalDeviceIdentity)
    func clear()
}

struct KeychainDeviceIdentityStore: DeviceIdentityStoring {
    private struct StoredIdentity: Codable {
        let deviceId: String
        let privateKeyHex: String
    }

    let service: String
    let account: String

    init(
        service: String = "app.hearthfit.device.identity",
        account: String = "x25519-identity-v1"
    ) {
        self.service = service
        self.account = account
    }

    func loadOrCreate(defaultDeviceIdPrefix: String = "ios") -> LocalDeviceIdentity {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess,
           let data = item as? Data,
           let stored = try? JSONDecoder().decode(StoredIdentity.self, from: data),
           !stored.deviceId.isEmpty,
           let raw = try? E2EECrypto.hexDecode(stored.privateKeyHex),
           raw.count == 32,
           let privateKey = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: raw) {
            return LocalDeviceIdentity(deviceId: stored.deviceId, privateKey: privateKey)
        }

        let created = LocalDeviceIdentity(
            deviceId: "\(defaultDeviceIdPrefix)-\(UUID().uuidString.lowercased())",
            privateKey: E2EECrypto.generateKeypair()
        )
        save(created)
        return created
    }

    func save(_ identity: LocalDeviceIdentity) {
        let stored = StoredIdentity(
            deviceId: identity.deviceId,
            privateKeyHex: E2EECrypto.hexEncode(identity.privateKey.rawRepresentation)
        )
        guard let data = try? JSONEncoder().encode(stored) else { return }
        let baseQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(baseQuery as CFDictionary)
        var addQuery = baseQuery
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        _ = SecItemAdd(addQuery as CFDictionary, nil)
    }

    func clear() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(query as CFDictionary)
    }
}

protocol VaultCredentialsStoring: Sendable {
    func load() -> SyncCredentials?
    @discardableResult func save(_ credentials: SyncCredentials) -> Bool
    func clear()
}

extension VaultCredentialsStore: VaultCredentialsStoring {}
