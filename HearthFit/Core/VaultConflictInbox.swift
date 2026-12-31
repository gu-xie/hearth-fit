import Foundation

struct VaultConflict: Decodable, Equatable, Sendable {
    let conflictId, entityId, acceptedValue, incomingValue: String
    let acceptedByDeviceId, incomingByDeviceId, status: String
}

enum VaultChoice: String, Encodable, Sendable {
    case keepAccepted = "keep_accepted"
    case applyIncoming = "apply_incoming"
}

/// Device-scoped triage only. Errors leave the last confirmed banner state intact.
actor VaultConflictInbox {
    typealias Transport = @Sendable (URLRequest) async throws -> (Data, URLResponse)
    private struct Inbox: Decodable { let conflicts: [VaultConflict] }
    private struct Decision: Encodable { let choice: VaultChoice }
    private struct Resolution: Decodable { let ok: Bool; let conflict: VaultConflict }
    enum Failure: Error { case busy, invalidRequest, rejected(Int), invalidResponse }

    private let endpoint: URL
    private let deviceToken: @Sendable () throws -> String
    private let send: Transport
    private var busy = false
    private(set) var conflicts: [VaultConflict] = []

    init(base: URL, deviceToken: @escaping @Sendable () throws -> String,
         send: @escaping Transport = { try await URLSession.shared.data(for: $0) }) {
        endpoint = base.appending(path: "api/v1/sync/conflicts")
        self.deviceToken = deviceToken
        self.send = send
    }

    private func call<T: Decodable>(_ request: URLRequest) async throws -> T {
        guard !busy else { throw Failure.busy }
        guard endpoint.scheme == "https" else { throw Failure.invalidRequest }
        var request = request
        let token = try deviceToken()
        guard !token.isEmpty else { throw Failure.invalidRequest }
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.cachePolicy = .reloadIgnoringLocalCacheData
        busy = true
        defer { busy = false }
        let (data, response) = try await send(request)
        guard let http = response as? HTTPURLResponse else { throw Failure.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw Failure.rejected(http.statusCode) }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return try decoder.decode(T.self, from: data)
    }

    @discardableResult
    func refresh() async throws -> [VaultConflict] {
        let url = endpoint.appending(queryItems: [
            URLQueryItem(name: "status", value: "open"),
            URLQueryItem(name: "entity_type", value: "triage_decision")
        ])
        let inbox: Inbox = try await call(URLRequest(url: url))
        conflicts = inbox.conflicts.filter { $0.status == "open" }
        return conflicts
    }

    @discardableResult
    func resolve(_ item: VaultConflict, choice: VaultChoice) async throws -> VaultConflict {
        guard conflicts.contains(item), !item.conflictId.isEmpty,
              item.conflictId.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" })
        else { throw Failure.invalidRequest }
        var request = URLRequest(url: endpoint.appending(component: item.conflictId).appending(component: "resolve"))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Decision(choice: choice))
        let reply: Resolution = try await call(request)
        guard reply.ok, reply.conflict.conflictId == item.conflictId,
              reply.conflict.status == "resolved_" + choice.rawValue else { throw Failure.invalidResponse }
        conflicts.removeAll { $0 == item }
        return reply.conflict
    }
}
