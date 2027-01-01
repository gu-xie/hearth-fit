import CryptoKit
import Foundation

public enum SyncClientError: Error, Equatable {
    case deviceRevoked
    case vaultOffline
    case e2eeRequired
    case vaultPubkeyMismatch
    case httpError(Int)
}

public typealias X25519Identity = Curve25519.KeyAgreement.PrivateKey

public struct SyncCredentials: Sendable {
    public let baseURL: URL
    public let deviceId: String
    public let deviceToken: String
    public let vaultPubkeyHex: String
    public let devicePrivateKey: X25519Identity

    /// Only the Mac keeps the device token digest. The account relay authenticates
    /// a separate scoped bearer and forwards v2 envelopes unchanged.
    public var transportBearer: String {
        guard baseURL.path == "/phone", !deviceToken.isEmpty else { return deviceToken }
        let digest = E2EECrypto.hexEncode(Data(SHA256.hash(data: Data(deviceToken.utf8))))
        return E2EECrypto.hexEncode(Data(SHA256.hash(data: Data(("hearthfit-relay-v1:" + digest).utf8))))
    }

    public init(
        baseURL: URL,
        deviceId: String,
        deviceToken: String,
        vaultPubkeyHex: String,
        devicePrivateKey: X25519Identity
    ) {
        self.baseURL = baseURL
        self.deviceId = deviceId
        self.deviceToken = deviceToken
        self.vaultPubkeyHex = vaultPubkeyHex
        self.devicePrivateKey = devicePrivateKey
    }
}

public actor SyncClient {
    private let session: URLSession
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init(session: URLSession = .shared) {
        self.session = session
    }

    /// Completes device pairing while pinning the returned Vault X25519 public key against
    /// the out-of-band `expectedVaultPubkeyHex` scanned from the Mac mini Vault QR code.
    public func pairComplete(
        baseURL: URL,
        pairingCode: String,
        expectedVaultPubkeyHex: String,
        deviceId: String,
        displayName: String,
        watchName: String?,
        devicePrivateKey: X25519Identity
    ) async throws -> PairCompleteResponse {
        var req = URLRequest(url: baseURL.appendingPathComponent("/api/v1/devices/pair/complete"))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let payload: [String: Any] = [
            "code": pairingCode,
            "device_id": deviceId,
            "ecosystem": "ios",
            "display_name": displayName,
            "watch_name": watchName ?? "Apple Watch Ultra 3",
            "device_pubkey_x25519": E2EECrypto.hexEncode(devicePrivateKey.publicKey.rawRepresentation),
        ]
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)
        let (data, resp) = try await session.data(for: req)
        try checkStatus(resp)
        let decoded = try decoder.decode(PairCompleteResponse.self, from: data)
        guard decoded.vaultPubkeyX25519.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            == expectedVaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        else {
            throw SyncClientError.vaultPubkeyMismatch
        }
        return decoded
    }

    public func pushBatch(credentials: SyncCredentials, batch: PushBatchRequest) async throws -> Data {
        let path = "/api/v1/sync/push"
        let plaintext = try encoder.encode(batch)
        let envelope = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: credentials.devicePrivateKey,
            recipientPubkeyHex: credentials.vaultPubkeyHex,
            deviceId: credentials.deviceId,
            method: "POST",
            path: path,
            plaintext: plaintext
        )

        var req = URLRequest(url: credentials.baseURL.appendingPathComponent(path))
        req.httpMethod = "POST"
        req.setValue("Bearer \(credentials.transportBearer)", forHTTPHeaderField: "Authorization")
        req.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(envelope)

        let (data, resp) = try await session.data(for: req)
        try checkStatus(resp)
        let respEnvelope = try decoder.decode(E2EEEnvelope.self, from: data)
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "POST",
            path: path,
            envelope: respEnvelope
        )
    }

    public func pullTargets(credentials: SyncCredentials, afterSeq: Int64) async throws -> PullResponse {
        let path = "/api/v1/sync/pull"
        let url = URL(string: "\(credentials.baseURL.absoluteString)\(path)?after_seq=\(afterSeq)")!
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("Bearer \(credentials.transportBearer)", forHTTPHeaderField: "Authorization")
        req.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")

        let (data, resp) = try await session.data(for: req)
        try checkStatus(resp)
        let respEnvelope = try decoder.decode(E2EEEnvelope.self, from: data)
        let plain = try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "GET",
            path: path,
            envelope: respEnvelope
        )
        return try decoder.decode(PullResponse.self, from: plain)
    }

    @discardableResult
    public func ackTargets(credentials: SyncCredentials, acks: [AckItem]) async throws -> AckResponse {
        let path = "/api/v1/sync/ack"
        let bodyObj = ["acks": acks]
        let plaintext = try encoder.encode(bodyObj)
        let envelope = try E2EECrypto.sealAuthenticated(
            senderPrivateKey: credentials.devicePrivateKey,
            recipientPubkeyHex: credentials.vaultPubkeyHex,
            deviceId: credentials.deviceId,
            method: "POST",
            path: path,
            plaintext: plaintext
        )

        var req = URLRequest(url: credentials.baseURL.appendingPathComponent(path))
        req.httpMethod = "POST"
        req.setValue("Bearer \(credentials.transportBearer)", forHTTPHeaderField: "Authorization")
        req.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(envelope)

        let (data, resp) = try await session.data(for: req)
        try checkStatus(resp)
        // Decrypt, cryptographically authenticate, and decode the Vault's v2 ACK response!
        let respEnvelope = try decoder.decode(E2EEEnvelope.self, from: data)
        let plain = try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "POST",
            path: path,
            envelope: respEnvelope
        )
        return try decoder.decode(AckResponse.self, from: plain)
    }

    private func checkStatus(_ resp: URLResponse) throws {
        guard let http = resp as? HTTPURLResponse else { throw SyncClientError.httpError(0) }
        switch http.statusCode {
        case 200..<300: return
        case 403: throw SyncClientError.deviceRevoked
        case 415: throw SyncClientError.e2eeRequired
        case 503: throw SyncClientError.vaultOffline
        default: throw SyncClientError.httpError(http.statusCode)
        }
    }
}
