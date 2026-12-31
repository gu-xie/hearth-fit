import Foundation
import PulseBridgeKit

/// Reuse the bridge's authenticated envelope and pinned vault key. No plaintext fallback.
struct PairedReplicaVault: ReplicaVault {
    let credentials: SyncCredentials
    var send: @Sendable (URLRequest) async throws -> (Data, URLResponse) = {
        try await URLSession.shared.data(for: $0)
    }

    func trainingPull(sinceRevision: Int64) async throws -> Data {
        let path = "/api/v1/sync/training/pull"
        guard credentials.baseURL.scheme == "https", sinceRevision >= 0 else { throw ReplicaError.invalid }
        let url = credentials.baseURL.appending(path: path).appending(queryItems: [
            .init(name: "since_revision", value: String(sinceRevision))
        ])
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.setValue("Bearer " + credentials.deviceToken, forHTTPHeaderField: "Authorization")
        request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
        let (data, response) = try await send(request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw ReplicaError.unavailable }
        return try E2EECrypto.openAuthenticated(
            recipientPrivateKey: credentials.devicePrivateKey,
            expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
            method: "GET", path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: data)
        )
    }
}

extension PrivateReplica {
    /// Pairing owns the stable vault namespace and the account selected at opt-in.
    static func paired(vaultID: UUID, credentials: SyncCredentials, cloudUserRecordName: String,
                       enabled: Bool = false) -> Self {
        Self(vaultID: vaultID, vault: PairedReplicaVault(credentials: credentials),
             store: PrivateCloudKitStore(pairedUser: cloudUserRecordName), enabled: enabled)
    }
}
