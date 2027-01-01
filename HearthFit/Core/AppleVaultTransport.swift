import Foundation
import PulseBridgeKit

struct AppleVaultTransport: Sendable {
    let credentials: SyncCredentials
    var send: PairedVaultTrendsClient.Transport = { try await URLSession.shared.data(for: $0) }

    func perform(path: String, body: Data? = nil, query: [URLQueryItem] = []) async throws -> Data {
        guard VaultEndpointPolicy.isAllowedBaseURL(credentials.baseURL),
              !credentials.deviceToken.isEmpty else { throw AppleImportError.rejected }
        let method = body == nil ? "GET" : "POST"
        let media = "application/vnd.pulsebridge.e2ee+json"
        let base = credentials.baseURL.appending(path: path)
        var request = URLRequest(url: query.isEmpty ? base : base.appending(queryItems: query), cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = method
        request.setValue("Bearer " + credentials.transportBearer, forHTTPHeaderField: "Authorization")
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
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw AppleImportError.rejected }
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey, expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: method, path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: data))
    }
}
