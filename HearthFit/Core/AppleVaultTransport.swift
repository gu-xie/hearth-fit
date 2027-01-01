import Foundation
import PulseBridgeKit

struct AppleVaultTransport: Sendable {
    let credentials: SyncCredentials
    var send: PairedVaultTrendsClient.Transport = { try await URLSession.shared.data(for: $0) }

    private func authorizedRequest(path: String, query: [URLQueryItem] = []) throws -> URLRequest {
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL),
              !credentials.deviceToken.isEmpty else { throw AppleImportError.rejected }
        let base = credentials.baseURL.appending(path: path)
        var request = URLRequest(url: query.isEmpty ? base : base.appending(queryItems: query), cachePolicy: .reloadIgnoringLocalCacheData)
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

    func perform(path: String, body: Data? = nil, query: [URLQueryItem] = []) async throws -> Data {
        let method = body == nil ? "GET" : "POST"
        let media = "application/vnd.pulsebridge.e2ee+json"
        var request = try authorizedRequest(path: path, query: query)
        request.httpMethod = method
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        request.setValue(media, forHTTPHeaderField: "Accept")
        if let body {
            request.setValue(media, forHTTPHeaderField: "Content-Type")
            let envelope = try E2EECrypto.sealAuthenticated(
                senderPrivateKey: credentials.devicePrivateKey, recipientPubkeyHex: credentials.vaultPubkeyHex,
                deviceId: credentials.deviceId, method: method, path: path, plaintext: body)
            request.httpBody = try JSONEncoder().encode(envelope)
        }
        try Task.checkCancellation()
        let (data, response) = try await send(request)
        try Task.checkCancellation()
        let status = (response as? HTTPURLResponse)?.statusCode
        if status == 401 || status == 403 { throw SyncClientError.deviceRevoked }
        guard status == 200 else { throw AppleImportError.rejected }
        let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: data)
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey, expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: method, path: path, envelope: envelope)
    }
}
