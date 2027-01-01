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
