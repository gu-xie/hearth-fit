import Foundation
import PulseBridgeKit

enum BatchEncoding {
    static let maxPlaintext = 8 << 20
    static let maxEnvelope = 2 << 20

    static func encode(_ body: Data) throws -> Data {
        guard body.count <= maxPlaintext else { throw BatchTransportError.tooLarge }
        guard body.count >= 4096 else { return body }
        let compressed = try (body as NSData).compressed(using: .zlib) as Data
        guard compressed.count + 8 < body.count else { return body }
        var framed = Data("HFZ1".utf8)
        withUnsafeBytes(of: UInt32(body.count).bigEndian) { framed.append(contentsOf: $0) }
        framed.append(compressed)
        return framed
    }
}

struct ReplicaCursorExpired: Error {}

enum BatchTransportError: Error { case tooLarge, busy }

struct AppleVaultTransport: Sendable {
    let credentials: SyncCredentials
    var onRelayStatus: (@MainActor @Sendable (Bool) -> Void)?
    var onReceipt: (@MainActor @Sendable (Int, Int) -> Void)?
    var onFailure: (@MainActor @Sendable (SyncOutage.Cause) -> Void)?
    var send: PairedVaultTrendsClient.Transport

    init(credentials: SyncCredentials,
         send: @escaping PairedVaultTrendsClient.Transport = { try await URLSession.shared.data(for: $0) }) {
        self.credentials = credentials
        self.send = send
    }

    private func authorizedRequest(path: String, query: [URLQueryItem] = []) throws -> URLRequest {
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL),
              !credentials.deviceToken.isEmpty else { throw AppleImportError.rejected }
        let base = credentials.baseURL.appending(path: path)
        var url = query.isEmpty ? base : base.appending(queryItems: query)
        if query.contains(where: { $0.name == "cursor" }) {
            // Form decoders treat a literal plus as a space. Cursors are opaque.
            guard var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { throw AppleImportError.rejected }
            parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
            guard let encoded = parts.url else { throw AppleImportError.rejected }
            url = encoded
        }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.setValue("Bearer " + credentials.transportBearer, forHTTPHeaderField: "Authorization")
        return request
    }

    func report(_ progress: HistoryProgress) async throws {
        // Only the account service accepts these aggregate counts. Never send
        // them to a legacy Vault endpoint, relay or an arbitrary path prefix.
        let base = credentials.baseURL
        guard base.scheme == "https", base.port == nil, base.user == nil, base.password == nil,
              base.query == nil, base.fragment == nil,
              ["app.hearthfit.app", "staging-app.hearthfit.app"].contains(base.host ?? ""),
              base.path(percentEncoded: true) == "/phone" else { return }
        var request = try authorizedRequest(path: "history-progress")
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(progress)
        try Task.checkCancellation()
        let (_, response) = try await send(request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw AppleImportError.rejected
        }
    }

    func perform(path: String, body: Data? = nil, query: [URLQueryItem] = [], recordCount: Int? = nil, compress: Bool = true) async throws -> Data {
        let method = body == nil ? "GET" : "POST"
        let media = "application/vnd.pulsebridge.e2ee+json"
        var request = try authorizedRequest(path: path, query: query)
        request.httpMethod = method
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        request.setValue(media, forHTTPHeaderField: "Accept")
        var compressed = false
        let batch = path == "/api/v1/sync/canonical/health" || path == "/api/v1/sync/push"
        if let body {
            let sealStart = ContinuousClock.now
            let payload = batch && compress ? try BatchEncoding.encode(body) : body
            compressed = payload.count < body.count
            request.setValue(media, forHTTPHeaderField: "Content-Type")
            let envelope = try E2EECrypto.sealAuthenticated(
                senderPrivateKey: credentials.devicePrivateKey, recipientPubkeyHex: credentials.vaultPubkeyHex,
                deviceId: credentials.deviceId, method: method, path: path, plaintext: payload)
            let wire = try JSONEncoder().encode(envelope)
            if batch && wire.count > BatchEncoding.maxEnvelope { throw BatchTransportError.tooLarge }
            request.httpBody = wire
            if let recordCount { ImportTiming.seal.record(since: sealStart, count: recordCount) }
        }
        try Task.checkCancellation()
        let sendStart = ContinuousClock.now
        let (data, response) = try await send(request)
        if let recordCount { ImportTiming.roundTrip.record(since: sendStart, count: recordCount) }
        try Task.checkCancellation()
        let status = (response as? HTTPURLResponse)?.statusCode
        if status == 401 || status == 403 { throw SyncClientError.deviceRevoked }
        if batch, let status, status == 408 || status == 429 || (500...599).contains(status) {
            await onFailure?(status == 503 && credentials.baseURL.path == "/phone" ? .vault : .relay)
            await onRelayStatus?(true)
            throw BatchTransportError.busy
        }
        if status == 410 && path.hasPrefix("/api/v1/sync/canonical/v1/") { throw ReplicaCursorExpired() }
        if status == 413 { throw BatchTransportError.tooLarge }
        if status == 400 && compressed {
            // Older vaults reject non-JSON plaintext before applying the batch.
            return try await perform(path: path, body: body, query: query, recordCount: recordCount, compress: false)
        }
        guard status == 200 else { throw AppleImportError.rejected }
        let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: data)
        let plaintext = try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey, expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: method, path: path, envelope: envelope)
        if batch { await onRelayStatus?(false) }
        return plaintext
    }
}
