import CryptoKit
import Foundation
import PulseBridgeKit

// MARK: - HTTP Transport Alias

typealias AccountHTTPTransport = @Sendable (URLRequest) async throws -> (Data, URLResponse)

// MARK: - Account Control Plane Client (https://app.hearthfit.app)

struct AccountControlPlaneClient: Sendable {
    let baseURL: URL
    let send: AccountHTTPTransport

    init(
        baseURL: URL = AccountControlPlaneConfig.resolveBaseURL(),
        send: @escaping AccountHTTPTransport = { try await URLSession.shared.data(for: $0) }
    ) {
        self.baseURL = baseURL
        self.send = send
    }

    func fetchMeta() async throws -> AccountMetaResponse {
        try await request(method: "GET", path: "/api/v1/meta", bearerToken: nil, body: Optional<Int>.none)
    }

    func exchangeMobileCode(_ body: MobileExchangeRequest) async throws -> MobileExchangeResponse {
        try await request(method: "POST", path: "/api/v1/auth/mobile/exchange", bearerToken: nil, body: body)
    }

    func fetchAuthStatus(sessionToken: String) async throws -> AuthStatusResponse {
        try await request(method: "GET", path: "/api/v1/auth/status", bearerToken: sessionToken, body: Optional<Int>.none)
    }

    @discardableResult
    func logout(sessionToken: String) async throws -> LogoutResponse {
        try await request(method: "POST", path: "/api/v1/auth/logout", bearerToken: sessionToken, body: Optional<Int>.none)
    }

    func logoutEverywhere(sessionToken: String) async throws -> LogoutEverywhereResponse {
        try await request(
            method: "POST",
            path: "/api/v1/auth/logout-everywhere",
            bearerToken: sessionToken,
            body: LogoutEverywhereRequest(confirm: true)
        )
    }

    func fetchPrimaryVault(sessionToken: String) async throws -> PrimaryVaultResponse {
        try await request(method: "GET", path: "/api/v1/vaults/primary", bearerToken: sessionToken, body: Optional<Int>.none)
    }

    func unlinkVault(sessionToken: String, vaultId: String) async throws -> VaultUnlinkResponse {
        try await request(
            method: "DELETE",
            path: "/api/v1/vaults/\(encodedPathComponent(vaultId))",
            bearerToken: sessionToken,
            body: Optional<Int>.none
        )
    }

    func createApprovalRequest(
        sessionToken: String,
        body: CreateApprovalRequestBody
    ) async throws -> CreateApprovalRequestResponse {
        try await request(
            method: "POST",
            path: "/api/v1/devices/approval-requests",
            bearerToken: sessionToken,
            body: body
        )
    }

    func pollApprovalRequest(
        sessionToken: String,
        requestId: String
    ) async throws -> PollApprovalRequestResponse {
        try await request(
            method: "GET",
            path: "/api/v1/devices/approval-requests/\(encodedPathComponent(requestId))",
            bearerToken: sessionToken,
            body: Optional<Int>.none
        )
    }

    @discardableResult
    func ackApprovalRequest(
        sessionToken: String,
        requestId: String
    ) async throws -> AckApprovalRequestResponse {
        try await request(
            method: "POST",
            path: "/api/v1/devices/approval-requests/\(encodedPathComponent(requestId))/ack",
            bearerToken: sessionToken,
            body: Optional<Int>.none
        )
    }

    func attachExistingDevice(
        sessionToken: String,
        body: AttachExistingDeviceRequest
    ) async throws -> AttachExistingDeviceResponse {
        try await request(
            method: "POST",
            path: "/api/v1/devices/attach",
            bearerToken: sessionToken,
            body: body
        )
    }

    func listDevices(sessionToken: String) async throws -> ListDevicesResponse {
        try await request(method: "GET", path: "/api/v1/devices", bearerToken: sessionToken, body: Optional<Int>.none)
    }

    @discardableResult
    func revokeDevice(
        sessionToken: String,
        deviceId: String,
        reason: String = "account_session"
    ) async throws -> RevokeDeviceResponse {
        try await request(
            method: "POST",
            path: "/api/v1/devices/\(encodedPathComponent(deviceId))/revoke",
            bearerToken: sessionToken,
            body: RevokeDeviceRequest(reason: reason)
        )
    }

    private func encodedPathComponent(_ value: String) -> String {
        value.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? value
    }

    private func request<Body: Encodable, Response: Decodable>(
        method: String,
        path: String,
        bearerToken: String?,
        body: Body?
    ) async throws -> Response {
        guard VaultEndpointPolicy.isAllowedBaseURL(baseURL) else {
            throw AccountAuthError.invalidBaseURL
        }
        let cleanBase = baseURL.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: cleanBase + path) else {
            throw AccountAuthError.invalidBaseURL
        }

        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        req.httpMethod = method
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        if let bearerToken, !bearerToken.isEmpty {
            req.setValue("Bearer \(bearerToken)", forHTTPHeaderField: "Authorization")
        }
        if let body {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            req.httpBody = try encoder.encode(body)
        }

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await send(req)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw AccountAuthError.unreachable("Can't reach the Hearth Fit account service.")
        }

        guard let http = response as? HTTPURLResponse else {
            throw AccountAuthError.invalidResponse
        }
        if (200..<300).contains(http.statusCode) {
            do {
                return try JSONDecoder().decode(Response.self, from: data)
            } catch {
                throw AccountAuthError.invalidResponse
            }
        }

        let envelope = try? JSONDecoder().decode(ApiErrorEnvelope.self, from: data)
        let code = envelope?.code ?? "http_\(http.statusCode)"
        let message = envelope?.error ?? "Request failed with HTTP \(http.statusCode)."
        throw Self.mapError(statusCode: http.statusCode, code: code, message: message)
    }

    private static func mapError(statusCode: Int, code: String, message: String) -> AccountAuthError {
        if statusCode == 401 || code == "authentication_required" {
            return .sessionExpired
        }
        switch code {
        case "account_not_allowed":
            return .accountNotAllowed
        case "allowlist_unconfigured":
            return .allowlistUnconfigured
        case "oauth_unconfigured":
            return .oauthUnconfigured
        case "no_vault_linked":
            return .noVaultLinked
        case "vault_mismatch":
            return .vaultMismatch
        case "device_pubkey_conflict", "device_already_active":
            return .devicePubkeyConflict
        case "device_not_found":
            return .deviceNotFound
        default:
            return .serverError(statusCode: statusCode, code: code, message: message)
        }
    }
}

// MARK: - Paired-Phone E2EE v2 Account Client (Direct to Mac Vault / Relay)

struct PairedVaultAccountClient: Sendable {
    private struct AttachBody: Encodable {
        let accountSub: String?
        let sessionId: String?

        enum CodingKeys: String, CodingKey {
            case accountSub = "account_sub"
            case sessionId = "session_id"
        }
    }

    private struct PendingEnrollmentsPayload: Decodable {
        let pendingEnrollments: [VaultPendingEnrollmentItem]
        let vaultPubkeyX25519: String

        enum CodingKeys: String, CodingKey {
            case pendingEnrollments = "pending_enrollments"
            case vaultPubkeyX25519 = "vault_pubkey_x25519"
        }
    }

    private struct DecisionBody: Encodable {
        let decision: String
        let matchingCode: String?
        let reason: String?

        enum CodingKeys: String, CodingKey {
            case decision, reason
            case matchingCode = "matching_code"
        }
    }

    private struct RevokeBody: Encodable {
        let reason: String
    }

    let send: AccountHTTPTransport

    init(send: @escaping AccountHTTPTransport = { try await URLSession.shared.data(for: $0) }) {
        self.send = send
    }

    /// Notifies the Mac Vault over mandatory v2 E2EE that this already-paired phone attached to the Google account.
    func attachAccount(
        credentials: SyncCredentials,
        accountSub: String?,
        sessionId: String?
    ) async throws {
        let path = "/api/v1/sync/account/attach"
        let plaintext = try JSONEncoder().encode(AttachBody(accountSub: accountSub, sessionId: sessionId))
        _ = try await performE2EE(credentials: credentials, method: "POST", path: path, plaintext: plaintext)
    }

    /// Fetches pending phone enrollment requests over mandatory v2 E2EE and locally recomputes
    /// each matching code from this paired phone's pinned vault public key (spec §8.3 step 5 & §13 criterion 8).
    func fetchPendingEnrollments(
        credentials: SyncCredentials
    ) async throws -> [VerifiedPendingPeerApproval] {
        let path = "/api/v1/sync/account/pending-enrollments"
        let data = try await performE2EE(credentials: credentials, method: "GET", path: path, plaintext: nil)
        let decoded = try JSONDecoder().decode(PendingEnrollmentsPayload.self, from: data)

        // Verify the vault's reported public key matches our locally pinned key before displaying requests.
        let reportedHex = try AccountKeyMatching.canonicalHexPublicKey(decoded.vaultPubkeyX25519)
        guard reportedHex == credentials.vaultPubkeyHex.lowercased() else {
            throw AccountKeyError.vaultPubkeyMismatch
        }

        return decoded.pendingEnrollments.compactMap { item in
            guard item.status == "pending" else { return nil }
            guard let localCode = try? AccountKeyMatching.matchingCode(
                requestId: item.requestId,
                deviceId: item.deviceId,
                devicePubkey: item.devicePubkeyX25519,
                vaultPubkey: credentials.vaultPubkeyHex
            ),
            let deviceFp = try? AccountKeyMatching.publicKeyFingerprint(item.devicePubkeyX25519)
            else {
                return nil
            }
            return VerifiedPendingPeerApproval(
                requestId: item.requestId,
                deviceId: item.deviceId,
                ecosystem: item.ecosystem,
                displayName: item.displayName,
                devicePubkeyFingerprint: deviceFp,
                localMatchCode: localCode,
                expiresAt: item.expiresAt
            )
        }
    }

    /// Approves or denies a pending phone enrollment from this already-paired phone via v2 E2EE.
    func decideEnrollment(
        credentials: SyncCredentials,
        requestId: String,
        approve: Bool,
        matchingCode: String?,
        reason: String? = nil
    ) async throws {
        let encodedId = requestId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? requestId
        let path = "/api/v1/sync/account/enrollments/\(encodedId)/decision"
        let body = DecisionBody(
            decision: approve ? "approve" : "deny",
            matchingCode: approve ? matchingCode : nil,
            reason: reason
        )
        let plaintext = try JSONEncoder().encode(body)
        _ = try await performE2EE(credentials: credentials, method: "POST", path: path, plaintext: plaintext)
    }

    /// Requests revocation of another phone (or this phone on sign-out) over mandatory v2 E2EE.
    func revokeDevice(
        credentials: SyncCredentials,
        targetDeviceId: String,
        reason: String
    ) async throws {
        let encodedId = targetDeviceId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? targetDeviceId
        let path = "/api/v1/sync/account/devices/\(encodedId)/revoke"
        let plaintext = try JSONEncoder().encode(RevokeBody(reason: reason))
        _ = try await performE2EE(credentials: credentials, method: "POST", path: path, plaintext: plaintext)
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
        req.setValue("Bearer \(credentials.deviceToken)", forHTTPHeaderField: "Authorization")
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

// MARK: - Manual QR / Code Pairing Fallback Client (Zero Google Account Dependency)

struct ManualVaultPairingClient: Sendable {
    let send: AccountHTTPTransport

    init(send: @escaping AccountHTTPTransport = { try await URLSession.shared.data(for: $0) }) {
        self.send = send
    }

    func pairComplete(
        payload: ManualPairingPayload,
        deviceId: String,
        displayName: String,
        devicePrivateKey: X25519Identity
    ) async throws -> SyncCredentials {
        guard VaultEndpointPolicy.isAllowedBaseURL(payload.baseURL) else {
            throw AccountAuthError.invalidBaseURL
        }
        let cleanBase = payload.baseURL.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: cleanBase + "/api/v1/devices/pair/complete") else {
            throw AccountAuthError.invalidBaseURL
        }

        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        let body: [String: Any] = [
            "code": payload.pairingCode,
            "device_id": deviceId,
            "ecosystem": "ios",
            "display_name": displayName,
            "watch_name": "Apple Watch",
            "device_pubkey_x25519": E2EECrypto.hexEncode(devicePrivateKey.publicKey.rawRepresentation)
        ]
        req.httpBody = try JSONSerialization.data(withJSONObject: body)

        let (data, response) = try await send(req)
        guard let http = response as? HTTPURLResponse else {
            throw SyncClientError.httpError(0)
        }
        guard (200..<300).contains(http.statusCode) else {
            if http.statusCode == 403 { throw SyncClientError.deviceRevoked }
            if http.statusCode == 503 { throw SyncClientError.vaultOffline }
            throw SyncClientError.httpError(http.statusCode)
        }

        let decoded = try JSONDecoder().decode(PairCompleteResponse.self, from: data)
        let returnedHex = try AccountKeyMatching.canonicalHexPublicKey(decoded.vaultPubkeyX25519)
        guard returnedHex == payload.vaultPubkeyHex else {
            throw SyncClientError.vaultPubkeyMismatch
        }
        guard !decoded.deviceToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw AccountKeyError.invalidSealedEnvelope
        }
        return SyncCredentials(
            baseURL: payload.baseURL,
            deviceId: deviceId,
            deviceToken: decoded.deviceToken,
            vaultPubkeyHex: returnedHex,
            devicePrivateKey: devicePrivateKey
        )
    }
}
