import Foundation

public struct E2EEEnvelope: Codable, Sendable, Equatable {
    public let version: UInt8
    public let deviceId: String
    public let ephemeralPubkeyB64: String
    public let nonceB64: String
    public let ciphertextB64: String

    enum CodingKeys: String, CodingKey {
        case version
        case deviceId = "device_id"
        case ephemeralPubkeyB64 = "ephemeral_pubkey_b64"
        case nonceB64 = "nonce_b64"
        case ciphertextB64 = "ciphertext_b64"
    }

    public init(
        version: UInt8 = 1,
        deviceId: String,
        ephemeralPubkeyB64: String,
        nonceB64: String,
        ciphertextB64: String
    ) {
        self.version = version
        self.deviceId = deviceId
        self.ephemeralPubkeyB64 = ephemeralPubkeyB64
        self.nonceB64 = nonceB64
        self.ciphertextB64 = ciphertextB64
    }
}

public struct PushActivitySample: Codable, Sendable, Equatable {
    public let originRecordId: String
    public let deviceId: String
    public let deviceTier: String
    public let metricType: String
    public let startTime: String
    public let endTime: String
    public let startZoneOffsetSec: Int
    public let endZoneOffsetSec: Int
    public let tzName: String?
    public let intValue: Int64?
    public let realValue: Double?
    public let recordingMethod: String
    public let sourceRevision: Int

    enum CodingKeys: String, CodingKey {
        case originRecordId = "origin_record_id"
        case deviceId = "device_id"
        case deviceTier = "device_tier"
        case metricType = "metric_type"
        case startTime = "start_time"
        case endTime = "end_time"
        case startZoneOffsetSec = "start_zone_offset_sec"
        case endZoneOffsetSec = "end_zone_offset_sec"
        case tzName = "tz_name"
        case intValue = "int_value"
        case realValue = "real_value"
        case recordingMethod = "recording_method"
        case sourceRevision = "source_revision"
    }

    public init(
        originRecordId: String,
        deviceId: String,
        deviceTier: String = "watch",
        metricType: String,
        startTime: String,
        endTime: String,
        startZoneOffsetSec: Int = -21600,
        endZoneOffsetSec: Int = -21600,
        tzName: String? = "America/Chicago",
        intValue: Int64? = nil,
        realValue: Double? = nil,
        recordingMethod: String = "automatically_recorded",
        sourceRevision: Int = 1
    ) {
        self.originRecordId = originRecordId
        self.deviceId = deviceId
        self.deviceTier = deviceTier
        self.metricType = metricType
        self.startTime = startTime
        self.endTime = endTime
        self.startZoneOffsetSec = startZoneOffsetSec
        self.endZoneOffsetSec = endZoneOffsetSec
        self.tzName = tzName
        self.intValue = intValue
        self.realValue = realValue
        self.recordingMethod = recordingMethod
        self.sourceRevision = sourceRevision
    }
}

public struct PushWorkout: Codable, Sendable, Equatable {
    public let originRecordId: String
    public let deviceId: String
    public let rawActivityType: String
    public let isIndoor: Bool
    public let title: String
    public let startTime: String
    public let endTime: String
    public let startZoneOffsetSec: Int
    public let endZoneOffsetSec: Int
    public let elapsedDurationSec: Int
    public let activeDurationSec: Int
    public let reportedDistanceM: Double?
    public let gpsDistanceM: Double?
    public let activeCaloriesKcal: Double?
    public let totalCaloriesKcal: Double?
    public let avgHrBpm: Double?
    public let maxHrBpm: Double?
    public let elevationGainM: Double?
    public let routeStatus: String
    public let routeRevision: Int
    public let sourceRevision: Int

    enum CodingKeys: String, CodingKey {
        case originRecordId = "origin_record_id"
        case deviceId = "device_id"
        case rawActivityType = "raw_activity_type"
        case isIndoor = "is_indoor"
        case title
        case startTime = "start_time"
        case endTime = "end_time"
        case startZoneOffsetSec = "start_zone_offset_sec"
        case endZoneOffsetSec = "end_zone_offset_sec"
        case elapsedDurationSec = "elapsed_duration_sec"
        case activeDurationSec = "active_duration_sec"
        case reportedDistanceM = "reported_distance_m"
        case gpsDistanceM = "gps_distance_m"
        case activeCaloriesKcal = "active_calories_kcal"
        case totalCaloriesKcal = "total_calories_kcal"
        case avgHrBpm = "avg_hr_bpm"
        case maxHrBpm = "max_hr_bpm"
        case elevationGainM = "elevation_gain_m"
        case routeStatus = "route_status"
        case routeRevision = "route_revision"
        case sourceRevision = "source_revision"
    }

    public init(
        originRecordId: String,
        deviceId: String,
        rawActivityType: String,
        isIndoor: Bool = false,
        title: String,
        startTime: String,
        endTime: String,
        startZoneOffsetSec: Int = -21600,
        endZoneOffsetSec: Int = -21600,
        elapsedDurationSec: Int,
        activeDurationSec: Int,
        reportedDistanceM: Double? = nil,
        gpsDistanceM: Double? = nil,
        activeCaloriesKcal: Double? = nil,
        totalCaloriesKcal: Double? = nil,
        avgHrBpm: Double? = nil,
        maxHrBpm: Double? = nil,
        elevationGainM: Double? = nil,
        routeStatus: String = "none",
        routeRevision: Int = 0,
        sourceRevision: Int = 1
    ) {
        self.originRecordId = originRecordId
        self.deviceId = deviceId
        self.rawActivityType = rawActivityType
        self.isIndoor = isIndoor
        self.title = title
        self.startTime = startTime
        self.endTime = endTime
        self.startZoneOffsetSec = startZoneOffsetSec
        self.endZoneOffsetSec = endZoneOffsetSec
        self.elapsedDurationSec = elapsedDurationSec
        self.activeDurationSec = activeDurationSec
        self.reportedDistanceM = reportedDistanceM
        self.gpsDistanceM = gpsDistanceM
        self.activeCaloriesKcal = activeCaloriesKcal
        self.totalCaloriesKcal = totalCaloriesKcal
        self.avgHrBpm = avgHrBpm
        self.maxHrBpm = maxHrBpm
        self.elevationGainM = elevationGainM
        self.routeStatus = routeStatus
        self.routeRevision = routeRevision
        self.sourceRevision = sourceRevision
    }
}

public struct PushBatchRequest: Codable, Sendable, Equatable {
    public let batchId: String
    public let pushedAt: String
    public let activitySamples: [PushActivitySample]
    public let workouts: [PushWorkout]

    enum CodingKeys: String, CodingKey {
        case batchId = "batch_id"
        case pushedAt = "pushed_at"
        case activitySamples = "activity_samples"
        case workouts
    }

    public init(
        batchId: String,
        pushedAt: String,
        activitySamples: [PushActivitySample] = [],
        workouts: [PushWorkout] = []
    ) {
        self.batchId = batchId
        self.pushedAt = pushedAt
        self.activitySamples = activitySamples
        self.workouts = workouts
    }
}

public struct OutboxComponentSpec: Codable, Sendable, Equatable {
    public let componentKind: String
    public let syncIdentifier: String
    public let destinationRecordType: String
    public let destinationLocalId: String?
    public let desiredRevision: Int64

    enum CodingKeys: String, CodingKey {
        case componentKind = "component_kind"
        case syncIdentifier = "sync_identifier"
        case destinationRecordType = "destination_record_type"
        case destinationLocalId = "destination_local_id"
        case desiredRevision = "desired_revision"
    }
}

public enum JSONValue: Codable, Sendable, Equatable {
    case string(String)
    case number(Double)
    case bool(Bool)
    case object([String: JSONValue])
    case array([JSONValue])
    case null

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            self = .null
        } else if let b = try? container.decode(Bool.self) {
            self = .bool(b)
        } else if let n = try? container.decode(Double.self) {
            self = .number(n)
        } else if let s = try? container.decode(String.self) {
            self = .string(s)
        } else if let arr = try? container.decode([JSONValue].self) {
            self = .array(arr)
        } else if let obj = try? container.decode([String: JSONValue].self) {
            self = .object(obj)
        } else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Unsupported JSON value")
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .string(let s): try container.encode(s)
        case .number(let n): try container.encode(n)
        case .bool(let b): try container.encode(b)
        case .object(let o): try container.encode(o)
        case .array(let a): try container.encode(a)
        case .null: try container.encodeNil()
        }
    }

    public var stringValue: String? {
        if case .string(let s) = self { return s }
        return nil
    }

    public var doubleValue: Double? {
        if case .number(let n) = self { return n }
        return nil
    }

    public var objectValue: [String: JSONValue]? {
        if case .object(let o) = self { return o }
        return nil
    }
}

public struct OutboxItem: Codable, Sendable, Equatable {
    public let seq: Int64
    public let targetId: String
    public let opKind: String
    public let entityType: String
    public let canonicalId: String
    public let desiredRevision: Int64
    public let payload: JSONValue
    public let components: [OutboxComponentSpec]

    enum CodingKeys: String, CodingKey {
        case seq
        case targetId = "target_id"
        case opKind = "op_kind"
        case entityType = "entity_type"
        case canonicalId = "canonical_id"
        case desiredRevision = "desired_revision"
        case payload
        case components
    }
}

public struct PullResponse: Codable, Sendable {
    public let nextSeq: Int64
    public let hasMore: Bool
    public let operations: [OutboxItem]

    enum CodingKeys: String, CodingKey {
        case nextSeq = "next_seq"
        case hasMore = "has_more"
        case operations
    }
}

public struct ComponentAck: Codable, Sendable, Equatable {
    public let componentKind: String
    public let syncIdentifier: String
    public let destinationLocalId: String?

    enum CodingKeys: String, CodingKey {
        case componentKind = "component_kind"
        case syncIdentifier = "sync_identifier"
        case destinationLocalId = "destination_local_id"
    }

    public init(componentKind: String, syncIdentifier: String, destinationLocalId: String?) {
        self.componentKind = componentKind
        self.syncIdentifier = syncIdentifier
        self.destinationLocalId = destinationLocalId
    }
}

public struct AckItem: Codable, Sendable, Equatable {
    public let outboxSeq: Int64
    public let targetId: String
    public let appliedRevision: Int64
    public let status: String
    public let components: [ComponentAck]

    enum CodingKeys: String, CodingKey {
        case outboxSeq = "outbox_seq"
        case targetId = "target_id"
        case appliedRevision = "applied_revision"
        case status
        case components
    }

    public init(
        outboxSeq: Int64,
        targetId: String,
        appliedRevision: Int64,
        status: String = "synced",
        components: [ComponentAck] = []
    ) {
        self.outboxSeq = outboxSeq
        self.targetId = targetId
        self.appliedRevision = appliedRevision
        self.status = status
        self.components = components
    }
}

public struct AckResponse: Codable, Sendable, Equatable {
    public let applied: Int
    public let ignoredStale: Int

    enum CodingKeys: String, CodingKey {
        case applied
        case ignoredStale = "ignored_stale"
    }
}

public struct PairCompleteResponse: Codable, Sendable {
    public let deviceId: String
    public let deviceToken: String
    public let vaultPubkeyX25519: String

    enum CodingKeys: String, CodingKey {
        case deviceId = "device_id"
        case deviceToken = "device_token"
        case vaultPubkeyX25519 = "vault_pubkey_x25519"
    }
}
