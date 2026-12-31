import Foundation
import PulseBridgeKit

struct VaultConflict: Decodable, Equatable, Identifiable, Sendable {
    let conflictId: String
    let entityType: String
    let entityId: String
    let fieldName: String
    let conflictKind: String
    let baseRevision: Int64
    let acceptedRevision: Int64
    let acceptedValue: String
    let incomingValue: String
    let acceptedByDeviceId: String
    let incomingByDeviceId: String
    let status: String

    var id: String { conflictId }

    enum CodingKeys: String, CodingKey {
        case conflictId = "conflict_id"
        case entityType = "entity_type"
        case entityId = "entity_id"
        case fieldName = "field_name"
        case conflictKind = "conflict_kind"
        case baseRevision = "base_revision"
        case acceptedRevision = "accepted_revision"
        case acceptedValue = "accepted_value"
        case incomingValue = "incoming_value"
        case acceptedByDeviceId = "accepted_by_device_id"
        case incomingByDeviceId = "incoming_by_device_id"
        case status
    }

    init(
        conflictId: String,
        entityType: String = "triage_decision",
        entityId: String,
        fieldName: String = "decision",
        conflictKind: String = "concurrent_field_edit",
        baseRevision: Int64 = 0,
        acceptedRevision: Int64 = 0,
        acceptedValue: String,
        incomingValue: String,
        acceptedByDeviceId: String,
        incomingByDeviceId: String,
        status: String
    ) {
        self.conflictId = conflictId
        self.entityType = entityType
        self.entityId = entityId
        self.fieldName = fieldName
        self.conflictKind = conflictKind
        self.baseRevision = baseRevision
        self.acceptedRevision = acceptedRevision
        self.acceptedValue = acceptedValue
        self.incomingValue = incomingValue
        self.acceptedByDeviceId = acceptedByDeviceId
        self.incomingByDeviceId = incomingByDeviceId
        self.status = status
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        conflictId = try container.decode(String.self, forKey: .conflictId)
        entityType = try container.decodeIfPresent(String.self, forKey: .entityType) ?? "triage_decision"
        entityId = try container.decode(String.self, forKey: .entityId)
        fieldName = try container.decodeIfPresent(String.self, forKey: .fieldName) ?? "decision"
        conflictKind = try container.decodeIfPresent(String.self, forKey: .conflictKind) ?? "concurrent_field_edit"
        baseRevision = try container.decodeIfPresent(Int64.self, forKey: .baseRevision) ?? 0
        acceptedRevision = try container.decodeIfPresent(Int64.self, forKey: .acceptedRevision) ?? 0
        acceptedValue = Self.decodeFlexibleValue(container: container, key: .acceptedValue)
        incomingValue = Self.decodeFlexibleValue(container: container, key: .incomingValue)
        acceptedByDeviceId = try container.decode(String.self, forKey: .acceptedByDeviceId)
        incomingByDeviceId = try container.decode(String.self, forKey: .incomingByDeviceId)
        status = try container.decode(String.self, forKey: .status)
    }

    private static func decodeFlexibleValue(
        container: KeyedDecodingContainer<CodingKeys>,
        key: CodingKeys
    ) -> String {
        if let str = try? container.decode(String.self, forKey: key) {
            return str
        }
        if let jsonVal = try? container.decode(TrainingJSONValue.self, forKey: key) {
            return jsonVal.displaySummary
        }
        return "—"
    }

    var displayTitle: String {
        switch entityType {
        case "day_plan_override":
            return "Day plan · \(entityId)"
        case "workout":
            return "Workout edit · \(fieldName)"
        case "set":
            return "Logged set · \(fieldName)"
        case "routine":
            return "Saved routine · \(fieldName)"
        case "gym":
            return "Gym profile · \(fieldName)"
        case "preference":
            return "Training setting · \(entityId)"
        case "review":
            return "Workout review · \(fieldName)"
        case "triage_decision":
            return "Duplicate workout decision"
        default:
            return "\(entityType.capitalized) · \(fieldName)"
        }
    }

    var acceptedLabel: String {
        Self.formatChoiceValue(acceptedValue, entityType: entityType)
    }

    var incomingLabel: String {
        Self.formatChoiceValue(incomingValue, entityType: entityType)
    }

    private static func formatChoiceValue(_ raw: String, entityType: String) -> String {
        let lower = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch lower {
        case "cardio": return "Cardio"
        case "rest": return "Rest Day"
        case "pair": return "Merge"
        case "keep_separate": return "Keep separate"
        case "undo": return "Undo"
        default:
            return raw.isEmpty ? "—" : raw
        }
    }
}

enum VaultChoice: String, Encodable, Sendable {
    case keepAccepted = "keep_accepted"
    case applyIncoming = "apply_incoming"
}

/// Device-scoped conflict triage inbox. Errors leave the last confirmed banner state intact.
/// When initialized with `SyncCredentials`, enforces mandatory v2 E2EE framing (`x-pulsebridge-e2ee: 1`
/// and `application/vnd.pulsebridge.e2ee+json`) matching `PairedReplicaVault` and Vault server routes.
actor VaultConflictInbox {
    typealias Transport = @Sendable (URLRequest) async throws -> (Data, URLResponse)
    private struct Inbox: Decodable { let conflicts: [VaultConflict] }
    private struct Decision: Encodable { let choice: VaultChoice }
    private struct Resolution: Decodable { let ok: Bool; let conflict: VaultConflict }
    enum Failure: Error { case busy, invalidRequest, rejected(Int), invalidResponse }

    private let baseURL: URL
    private let endpoint: URL
    private let deviceToken: @Sendable () throws -> String
    private let credentials: SyncCredentials?
    private let send: Transport
    private var busy = false
    private(set) var conflicts: [VaultConflict] = []

    /// Legacy initializer retained for unit test compatibility (triage-decision queries).
    init(base: URL, deviceToken: @escaping @Sendable () throws -> String,
         send: @escaping Transport = { try await URLSession.shared.data(for: $0) }) {
        self.baseURL = base
        self.endpoint = base.appending(path: "api/v1/sync/conflicts")
        self.deviceToken = deviceToken
        self.credentials = nil
        self.send = send
    }

    /// Production v2 E2EE initializer supporting ALL open Vault training & triage conflicts.
    init(credentials: SyncCredentials,
         send: @escaping Transport = { try await URLSession.shared.data(for: $0) }) {
        self.baseURL = credentials.baseURL
        self.endpoint = credentials.baseURL.appending(path: "api/v1/sync/conflicts")
        self.deviceToken = { credentials.deviceToken }
        self.credentials = credentials
        self.send = send
    }

    private func call<T: Decodable>(
        method: String,
        canonicalPath: String,
        url: URL,
        plaintextBody: Data? = nil
    ) async throws -> T {
        guard !busy else { throw Failure.busy }
        if credentials != nil {
            guard VaultEndpointPolicy.isAllowedBaseURL(baseURL) else { throw Failure.invalidRequest }
        } else {
            guard endpoint.scheme == "https" else { throw Failure.invalidRequest }
        }

        let token = try deviceToken()
        guard !token.isEmpty else { throw Failure.invalidRequest }

        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = method
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")

        if let credentials {
            request.setValue("1", forHTTPHeaderField: "x-pulsebridge-e2ee")
            request.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Accept")
            if let plaintextBody {
                let envelope = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: credentials.devicePrivateKey,
                    recipientPubkeyHex: credentials.vaultPubkeyHex,
                    deviceId: credentials.deviceId,
                    method: method,
                    path: canonicalPath,
                    plaintext: plaintextBody
                )
                request.setValue("application/vnd.pulsebridge.e2ee+json", forHTTPHeaderField: "Content-Type")
                request.httpBody = try JSONEncoder().encode(envelope)
            }
        } else if let plaintextBody {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = plaintextBody
        }

        busy = true
        defer { busy = false }

        let (data, response) = try await send(request)
        guard let http = response as? HTTPURLResponse else { throw Failure.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw Failure.rejected(http.statusCode) }

        let responsePlaintext: Data
        if let credentials {
            let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: data)
            responsePlaintext = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: credentials.devicePrivateKey,
                expectedSenderPubkeyHex: credentials.vaultPubkeyHex,
                method: method,
                path: canonicalPath,
                envelope: envelope
            )
        } else {
            responsePlaintext = data
        }

        let decoder = JSONDecoder()
        return try decoder.decode(T.self, from: responsePlaintext)
    }

    /// Refreshes open `triage_decision` conflicts (preserves legacy behavior).
    @discardableResult
    func refresh() async throws -> [VaultConflict] {
        try await refresh(entityType: "triage_decision")
    }

    /// Refreshes ALL open Vault conflicts (day-plan overrides, workouts, sets, preferences, reviews, and triage).
    @discardableResult
    func refreshAllOpen() async throws -> [VaultConflict] {
        try await refresh(entityType: nil)
    }

    @discardableResult
    func refresh(entityType: String?) async throws -> [VaultConflict] {
        var items = [URLQueryItem(name: "status", value: "open")]
        if let entityType, !entityType.isEmpty {
            items.append(URLQueryItem(name: "entity_type", value: entityType))
        }
        let url = endpoint.appending(queryItems: items)
        let inbox: Inbox = try await call(
            method: "GET",
            canonicalPath: "/api/v1/sync/conflicts",
            url: url
        )
        conflicts = inbox.conflicts.filter { $0.status == "open" }
        return conflicts
    }

    /// Replaces cached open conflicts from a decrypted `TrainingSyncPullPayload.openConflicts` snapshot.
    func updateCachedConflicts(_ openConflicts: [VaultConflict]) {
        conflicts = openConflicts.filter { $0.status == "open" }
    }

    @discardableResult
    func resolve(_ item: VaultConflict, choice: VaultChoice) async throws -> VaultConflict {
        guard conflicts.contains(item), !item.conflictId.isEmpty,
              item.conflictId.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" })
        else { throw Failure.invalidRequest }
        let canonicalPath = "/api/v1/sync/conflicts/\(item.conflictId)/resolve"
        let url = endpoint.appending(component: item.conflictId).appending(component: "resolve")
        let body = try JSONEncoder().encode(Decision(choice: choice))
        let reply: Resolution = try await call(
            method: "POST",
            canonicalPath: canonicalPath,
            url: url,
            plaintextBody: body
        )
        guard reply.ok, reply.conflict.conflictId == item.conflictId,
              reply.conflict.status == "resolved_" + choice.rawValue else { throw Failure.invalidResponse }
        conflicts.removeAll { $0.conflictId == item.conflictId }
        return reply.conflict
    }
}
