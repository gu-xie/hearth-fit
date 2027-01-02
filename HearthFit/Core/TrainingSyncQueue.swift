import CryptoKit
import Foundation
import PulseBridgeKit

// MARK: - Lossless JSON Value (Preserves Int64 vs Double for Rust serde_json compatibility)

enum TrainingJSONValue: Codable, Equatable, Sendable {
    case string(String)
    case int(Int64)
    case double(Double)
    case bool(Bool)
    case object([String: TrainingJSONValue])
    case array([TrainingJSONValue])
    case null

    init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            self = .null
        } else if let b = try? container.decode(Bool.self) {
            self = .bool(b)
        } else if let i = try? container.decode(Int64.self) {
            self = .int(i)
        } else if let d = try? container.decode(Double.self) {
            self = .double(d)
        } else if let s = try? container.decode(String.self) {
            self = .string(s)
        } else if let arr = try? container.decode([TrainingJSONValue].self) {
            self = .array(arr)
        } else if let obj = try? container.decode([String: TrainingJSONValue].self) {
            self = .object(obj)
        } else {
            throw DecodingError.dataCorruptedError(
                in: container,
                debugDescription: "Unsupported TrainingJSONValue"
            )
        }
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .string(let s): try container.encode(s)
        case .int(let i): try container.encode(i)
        case .double(let d): try container.encode(d)
        case .bool(let b): try container.encode(b)
        case .object(let o): try container.encode(o)
        case .array(let a): try container.encode(a)
        case .null: try container.encodeNil()
        }
    }

    static func fromEncodable<T: Encodable>(_ value: T, dateEncodingStrategy: JSONEncoder.DateEncodingStrategy = .iso8601) throws -> TrainingJSONValue {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        encoder.dateEncodingStrategy = dateEncodingStrategy
        let data = try encoder.encode(value)
        return try JSONDecoder().decode(TrainingJSONValue.self, from: data)
    }

    func decode<T: Decodable>(_ type: T.Type, dateDecodingStrategy: JSONDecoder.DateDecodingStrategy = .iso8601) throws -> T {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(self)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = dateDecodingStrategy
        return try decoder.decode(type, from: data)
    }

    var stringValue: String? {
        if case .string(let s) = self { return s }
        return nil
    }

    var intValue: Int64? {
        switch self {
        case .int(let i): return i
        case .double(let d) where d.rounded() == d: return Int64(d)
        default: return nil
        }
    }

    var boolValue: Bool? {
        if case .bool(let b) = self { return b }
        return nil
    }

    var displaySummary: String {
        switch self {
        case .null:
            return "Removed"
        case .bool(let b):
            return b ? "Yes" : "No"
        case .int(let i):
            return String(i)
        case .double(let d):
            if d.rounded() == d, abs(d) < 1e15 {
                return String(Int64(d))
            }
            return String(d)
        case .string(let s):
            return s.isEmpty ? "(empty)" : s
        case .array(let arr):
            if arr.isEmpty { return "None" }
            return arr.map(\.displaySummary).joined(separator: ", ")
        case .object(let obj):
            if obj["deleted"]?.boolValue == true {
                return "Deleted"
            }
            if let kind = obj["kind"]?.stringValue ?? obj["day_plan_kind"]?.stringValue {
                return kind.capitalized
            }
            let parts = obj.keys.sorted().compactMap { key -> String? in
                guard let val = obj[key] else { return nil }
                return "\(key): \(val.displaySummary)"
            }
            return parts.isEmpty ? "{}" : parts.joined(separator: " · ")
        }
    }
}

// MARK: - RFC-3339 Timestamp Formatting & Parsing

enum TrainingSyncTimestamp {
    static func format(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }

    static func parse(_ string: String) -> Date? {
        let withFrac = ISO8601DateFormatter()
        withFrac.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = withFrac.date(from: string) { return date }

        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        return plain.date(from: string)
    }
}

// MARK: - Full Vault Training Sync Mutation Payloads (Matching vault/crates/core/src/sync_conflicts.rs)

struct GymSyncPayload: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let unit: String
    let equipment: TrainingJSONValue
    let barRange: TrainingJSONValue
    let dumbbellRange: TrainingJSONValue
    let singleDumbbell: Bool?
    let barPlates: TrainingJSONValue?
    let barPlatePairs: TrainingJSONValue?
    let usePlateIncrements: Bool?
    let customRanges: TrainingJSONValue?

    enum CodingKeys: String, CodingKey {
        case id, name, unit, equipment
        case barRange = "bar_range"
        case dumbbellRange = "dumbbell_range"
        case singleDumbbell = "single_dumbbell"
        case barPlates = "bar_plates"
        case barPlatePairs = "bar_plate_pairs"
        case usePlateIncrements = "use_plate_increments"
        case customRanges = "custom_ranges"
    }
}

struct RoutineSyncPayload: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let split: String
    let minutes: Int64
    let unit: String
    let sourceGymName: String?
    let defaultMode: String
    let lifts: TrainingJSONValue

    enum CodingKeys: String, CodingKey {
        case id, name, split, minutes, unit, lifts
        case sourceGymName = "source_gym_name"
        case defaultMode = "default_mode"
    }
}

struct WorkoutSyncPayload: Codable, Equatable, Sendable {
    let id: String
    let status: String
    let gymId: String
    let split: String
    let minutes: Int64
    let plan: TrainingJSONValue
    let startedAt: String
    let finishedAt: String?
    let preparedSet: TrainingJSONValue?
    let restStartedAt: String?
    let restUntil: String?
    let originRecordId: String?

    enum CodingKeys: String, CodingKey {
        case id, status, split, minutes, plan
        case gymId = "gym_id"
        case startedAt = "started_at"
        case finishedAt = "finished_at"
        case preparedSet = "prepared_set"
        case restStartedAt = "rest_started_at"
        case restUntil = "rest_until"
        case originRecordId = "origin_record_id"
    }
}

struct SetSyncPayload: Codable, Equatable, Sendable {
    let id: String
    let workoutId: String
    let completedIndex: Int64
    let exercise: String
    let load: Double
    let reps: Int64
    let isWarmup: Bool
    let repsInReserve: Int64?
    let loggedAt: String

    enum CodingKeys: String, CodingKey {
        case id, exercise, load, reps
        case workoutId = "workout_id"
        case completedIndex = "completed_index"
        case isWarmup = "is_warmup"
        case repsInReserve = "reps_in_reserve"
        case loggedAt = "logged_at"
    }
}

struct PreferenceSyncPayload: Codable, Equatable, Sendable {
    let scope: String
    let prefKey: String
    let value: TrainingJSONValue

    enum CodingKeys: String, CodingKey {
        case scope, value
        case prefKey = "pref_key"
    }
}

struct ReviewSyncPayload: Codable, Equatable, Sendable {
    let reviewId: String
    let targetKind: String
    let trainingWorkoutId: String?
    let split: String?
    let customMuscles: TrainingJSONValue
    let effort: Int64?
    let feelings: TrainingJSONValue
    let notes: String

    enum CodingKeys: String, CodingKey {
        case split, effort, feelings, notes
        case reviewId = "review_id"
        case targetKind = "target_kind"
        case trainingWorkoutId = "training_workout_id"
        case customMuscles = "custom_muscles"
    }
}

struct TriageDecisionSyncPayload: Codable, Equatable, Sendable {
    let iosWorkoutId: String
    let androidWorkoutId: String
    let decision: String

    enum CodingKeys: String, CodingKey {
        case decision
        case iosWorkoutId = "ios_workout_id"
        case androidWorkoutId = "android_workout_id"
    }
}

/// Complete Vault `TrainingMutationOp` enum matching `vault/crates/core/src/sync_conflicts.rs`.
enum TrainingMutationOp: Equatable, Sendable {
    case upsertGym(GymSyncPayload)
    case deleteGym(id: String)
    case upsertRoutine(RoutineSyncPayload)
    case deleteRoutine(id: String)
    case upsertWorkout(WorkoutSyncPayload)
    case deleteWorkout(id: String)
    case upsertSet(SetSyncPayload)
    case deleteSet(id: String)
    case upsertPreference(PreferenceSyncPayload)
    case deletePreference(scope: String, prefKey: String)
    case upsertReview(ReviewSyncPayload)
    case deleteReview(reviewId: String)
    case triageDecision(TriageDecisionSyncPayload)
    case upsertDayPlanOverride(date: String, dayPlanKind: DayPlanKind)
    case deleteDayPlanOverride(date: String)

    var entityType: String {
        switch self {
        case .upsertGym, .deleteGym: "gym"
        case .upsertRoutine, .deleteRoutine: "routine"
        case .upsertWorkout, .deleteWorkout: "workout"
        case .upsertSet, .deleteSet: "set"
        case .upsertPreference, .deletePreference: "preference"
        case .upsertReview, .deleteReview: "review"
        case .triageDecision: "triage_decision"
        case .upsertDayPlanOverride, .deleteDayPlanOverride: "day_plan_override"
        }
    }

    var entityId: String {
        switch self {
        case .upsertGym(let p): p.id
        case .deleteGym(let id): id
        case .upsertRoutine(let p): p.id
        case .deleteRoutine(let id): id
        case .upsertWorkout(let p): p.id
        case .deleteWorkout(let id): id
        case .upsertSet(let p): p.id
        case .deleteSet(let id): id
        case .upsertPreference(let p): "\(p.scope):\(p.prefKey)"
        case .deletePreference(let scope, let prefKey): "\(scope):\(prefKey)"
        case .upsertReview(let p): p.reviewId
        case .deleteReview(let reviewId): reviewId
        case .triageDecision(let p): "\(p.iosWorkoutId)::\(p.androidWorkoutId)"
        case .upsertDayPlanOverride(let date, _): date
        case .deleteDayPlanOverride(let date): date
        }
    }

    var entityKey: String {
        "\(entityType):\(entityId)"
    }

    /// Ensures parent entities precede child entities in every push batch
    /// (`gym -> routine -> workout -> set -> review -> preference -> triage -> day_plan_override`).
    var dependencyRank: Int {
        switch self {
        case .upsertGym: 0
        case .upsertRoutine: 1
        case .upsertWorkout: 2
        case .upsertSet: 3
        case .upsertReview: 4
        case .upsertPreference: 5
        case .triageDecision: 6
        case .upsertDayPlanOverride: 7
        case .deleteDayPlanOverride: 8
        case .deletePreference: 9
        case .deleteReview: 10
        case .deleteSet: 11
        case .deleteWorkout: 12
        case .deleteRoutine: 13
        case .deleteGym: 14
        }
    }

    var dayPlanOverrideChange: DayPlanOverrideChange? {
        switch self {
        case .upsertDayPlanOverride(let date, let kind):
            return .upsert(DayPlanOverride(date: date, kind: kind))
        case .deleteDayPlanOverride(let date):
            return .clear(date: date)
        default:
            return nil
        }
    }
}

extension TrainingMutationOp: Codable {
    private enum CodingKeys: String, CodingKey {
        case kind
        case id
        case name
        case unit
        case equipment
        case barRange = "bar_range"
        case dumbbellRange = "dumbbell_range"
        case singleDumbbell = "single_dumbbell"
        case barPlates = "bar_plates"
        case barPlatePairs = "bar_plate_pairs"
        case usePlateIncrements = "use_plate_increments"
        case customRanges = "custom_ranges"
        case split
        case minutes
        case sourceGymName = "source_gym_name"
        case defaultMode = "default_mode"
        case lifts
        case status
        case gymId = "gym_id"
        case plan
        case startedAt = "started_at"
        case finishedAt = "finished_at"
        case preparedSet = "prepared_set"
        case restStartedAt = "rest_started_at"
        case restUntil = "rest_until"
        case originRecordId = "origin_record_id"
        case workoutId = "workout_id"
        case completedIndex = "completed_index"
        case exercise
        case load
        case reps
        case isWarmup = "is_warmup"
        case repsInReserve = "reps_in_reserve"
        case loggedAt = "logged_at"
        case scope
        case prefKey = "pref_key"
        case value
        case reviewId = "review_id"
        case targetKind = "target_kind"
        case trainingWorkoutId = "training_workout_id"
        case customMuscles = "custom_muscles"
        case effort
        case feelings
        case notes
        case iosWorkoutId = "ios_workout_id"
        case androidWorkoutId = "android_workout_id"
        case decision
        case date
        case dayPlanKind = "day_plan_kind"
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let kind = try container.decode(String.self, forKey: .kind)
        switch kind {
        case "upsert_gym":
            self = .upsertGym(try GymSyncPayload(from: decoder))
        case "delete_gym":
            self = .deleteGym(id: try container.decode(String.self, forKey: .id))
        case "upsert_routine":
            self = .upsertRoutine(try RoutineSyncPayload(from: decoder))
        case "delete_routine":
            self = .deleteRoutine(id: try container.decode(String.self, forKey: .id))
        case "upsert_workout":
            self = .upsertWorkout(try WorkoutSyncPayload(from: decoder))
        case "delete_workout":
            self = .deleteWorkout(id: try container.decode(String.self, forKey: .id))
        case "upsert_set":
            self = .upsertSet(try SetSyncPayload(from: decoder))
        case "delete_set":
            self = .deleteSet(id: try container.decode(String.self, forKey: .id))
        case "upsert_preference":
            self = .upsertPreference(try PreferenceSyncPayload(from: decoder))
        case "delete_preference":
            self = .deletePreference(
                scope: try container.decode(String.self, forKey: .scope),
                prefKey: try container.decode(String.self, forKey: .prefKey)
            )
        case "upsert_review":
            self = .upsertReview(try ReviewSyncPayload(from: decoder))
        case "delete_review":
            self = .deleteReview(reviewId: try container.decode(String.self, forKey: .reviewId))
        case "triage_decision":
            self = .triageDecision(try TriageDecisionSyncPayload(from: decoder))
        case "upsert_day_plan_override":
            let date = try container.decode(String.self, forKey: .date)
            let planKind = try container.decode(DayPlanKind.self, forKey: .dayPlanKind)
            self = .upsertDayPlanOverride(date: date, dayPlanKind: planKind)
        case "delete_day_plan_override":
            let date = try container.decode(String.self, forKey: .date)
            self = .deleteDayPlanOverride(date: date)
        default:
            throw DecodingError.dataCorruptedError(
                forKey: .kind,
                in: container,
                debugDescription: "Unsupported TrainingMutationOp kind: \(kind)"
            )
        }
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case .upsertGym(let p):
            try container.encode("upsert_gym", forKey: .kind)
            try container.encode(p.id, forKey: .id)
            try container.encode(p.name, forKey: .name)
            try container.encode(p.unit, forKey: .unit)
            try container.encode(p.equipment, forKey: .equipment)
            try container.encode(p.barRange, forKey: .barRange)
            try container.encode(p.dumbbellRange, forKey: .dumbbellRange)
            try container.encodeIfPresent(p.singleDumbbell, forKey: .singleDumbbell)
            try container.encodeIfPresent(p.barPlates, forKey: .barPlates)
            try container.encodeIfPresent(p.barPlatePairs, forKey: .barPlatePairs)
            try container.encodeIfPresent(p.usePlateIncrements, forKey: .usePlateIncrements)
            try container.encodeIfPresent(p.customRanges, forKey: .customRanges)
        case .deleteGym(let id):
            try container.encode("delete_gym", forKey: .kind)
            try container.encode(id, forKey: .id)
        case .upsertRoutine(let p):
            try container.encode("upsert_routine", forKey: .kind)
            try container.encode(p.id, forKey: .id)
            try container.encode(p.name, forKey: .name)
            try container.encode(p.split, forKey: .split)
            try container.encode(p.minutes, forKey: .minutes)
            try container.encode(p.unit, forKey: .unit)
            try container.encodeIfPresent(p.sourceGymName, forKey: .sourceGymName)
            try container.encode(p.defaultMode, forKey: .defaultMode)
            try container.encode(p.lifts, forKey: .lifts)
        case .deleteRoutine(let id):
            try container.encode("delete_routine", forKey: .kind)
            try container.encode(id, forKey: .id)
        case .upsertWorkout(let p):
            try container.encode("upsert_workout", forKey: .kind)
            try container.encode(p.id, forKey: .id)
            try container.encode(p.status, forKey: .status)
            try container.encode(p.gymId, forKey: .gymId)
            try container.encode(p.split, forKey: .split)
            try container.encode(p.minutes, forKey: .minutes)
            try container.encode(p.plan, forKey: .plan)
            try container.encode(p.startedAt, forKey: .startedAt)
            try container.encode(p.finishedAt, forKey: .finishedAt)
            try container.encode(p.preparedSet, forKey: .preparedSet)
            try container.encode(p.restStartedAt, forKey: .restStartedAt)
            try container.encode(p.restUntil, forKey: .restUntil)
            try container.encodeIfPresent(p.originRecordId, forKey: .originRecordId)
        case .deleteWorkout(let id):
            try container.encode("delete_workout", forKey: .kind)
            try container.encode(id, forKey: .id)
        case .upsertSet(let p):
            try container.encode("upsert_set", forKey: .kind)
            try container.encode(p.id, forKey: .id)
            try container.encode(p.workoutId, forKey: .workoutId)
            try container.encode(p.completedIndex, forKey: .completedIndex)
            try container.encode(p.exercise, forKey: .exercise)
            try container.encode(p.load, forKey: .load)
            try container.encode(p.reps, forKey: .reps)
            try container.encode(p.isWarmup, forKey: .isWarmup)
            try container.encode(p.repsInReserve, forKey: .repsInReserve)
            try container.encode(p.loggedAt, forKey: .loggedAt)
        case .deleteSet(let id):
            try container.encode("delete_set", forKey: .kind)
            try container.encode(id, forKey: .id)
        case .upsertPreference(let p):
            try container.encode("upsert_preference", forKey: .kind)
            try container.encode(p.scope, forKey: .scope)
            try container.encode(p.prefKey, forKey: .prefKey)
            try container.encode(p.value, forKey: .value)
        case .deletePreference(let scope, let prefKey):
            try container.encode("delete_preference", forKey: .kind)
            try container.encode(scope, forKey: .scope)
            try container.encode(prefKey, forKey: .prefKey)
        case .upsertReview(let p):
            try container.encode("upsert_review", forKey: .kind)
            try container.encode(p.reviewId, forKey: .reviewId)
            try container.encode(p.targetKind, forKey: .targetKind)
            try container.encode(p.trainingWorkoutId, forKey: .trainingWorkoutId)
            try container.encode(p.split, forKey: .split)
            try container.encode(p.customMuscles, forKey: .customMuscles)
            try container.encode(p.effort, forKey: .effort)
            try container.encode(p.feelings, forKey: .feelings)
            try container.encode(p.notes, forKey: .notes)
        case .deleteReview(let reviewId):
            try container.encode("delete_review", forKey: .kind)
            try container.encode(reviewId, forKey: .reviewId)
        case .triageDecision(let p):
            try container.encode("triage_decision", forKey: .kind)
            try container.encode(p.iosWorkoutId, forKey: .iosWorkoutId)
            try container.encode(p.androidWorkoutId, forKey: .androidWorkoutId)
            try container.encode(p.decision, forKey: .decision)
        case .upsertDayPlanOverride(let date, let planKind):
            try container.encode("upsert_day_plan_override", forKey: .kind)
            try container.encode(date, forKey: .date)
            try container.encode(planKind, forKey: .dayPlanKind)
        case .deleteDayPlanOverride(let date):
            try container.encode("delete_day_plan_override", forKey: .kind)
            try container.encode(date, forKey: .date)
        }
    }
}

// MARK: - Durable On-Disk Queue Schema (v1)

struct QueuedTrainingMutation: Codable, Equatable, Sendable {
    let mutationId: String
    let entityKey: String
    let fieldEdits: [String: String]?
    let baseRevision: Int64
    let hasUserEdit: Bool
    let changedFields: [String]?
    let op: TrainingMutationOp

    enum CodingKeys: String, CodingKey {
        case mutationId = "mutation_id"
        case fieldEdits = "field_edits"
        case entityKey = "entity_key"
        case baseRevision = "base_revision"
        case hasUserEdit = "has_user_edit"
        case changedFields = "changed_fields"
        case op
    }

    init(
        mutationId: String = UUID().uuidString.lowercased(),
        baseRevision: Int64,
        hasUserEdit: Bool = true,
        changedFields: [String]? = nil,
        fieldEdits: [String: String]? = nil,
        op: TrainingMutationOp
    ) {
        self.mutationId = mutationId
        self.fieldEdits = fieldEdits
        self.entityKey = op.entityKey
        self.baseRevision = baseRevision
        self.hasUserEdit = hasUserEdit
        self.changedFields = changedFields
        self.op = op
    }

    var wireMutation: FullTrainingSyncMutation {
        FullTrainingSyncMutation(
            mutationId: mutationId,
            baseRevision: baseRevision,
            hasUserEdit: hasUserEdit,
            changedFields: changedFields,
            op: op
        )
    }

    func withBaseRevision(_ newBaseRevision: Int64) -> QueuedTrainingMutation {
        QueuedTrainingMutation(
            mutationId: mutationId,
            baseRevision: newBaseRevision,
            hasUserEdit: hasUserEdit,
            changedFields: changedFields,
            fieldEdits: fieldEdits,
            op: op
        )
    }
}

struct FullTrainingSyncMutation: Codable, Equatable, Sendable {
    let mutationId: String
    let baseRevision: Int64
    let hasUserEdit: Bool
    let changedFields: [String]?
    let op: TrainingMutationOp

    enum CodingKeys: String, CodingKey {
        case mutationId = "mutation_id"
        case baseRevision = "base_revision"
        case hasUserEdit = "has_user_edit"
        case changedFields = "changed_fields"
        case op
    }
}

struct FullTrainingSyncPushRequest: Codable, Equatable, Sendable {
    let batchId: String
    let clientSentAt: String?
    let mutations: [FullTrainingSyncMutation]
    var fieldEdits: [String: [String: String]]? = nil

    enum CodingKeys: String, CodingKey {
        case batchId = "batch_id"
        case fieldEdits = "field_edits"
        case clientSentAt = "client_sent_at"
        case mutations
    }
}

struct InFlightTrainingBatch: Codable, Equatable, Sendable {
    let batchId: String
    let clientSentAt: String
    let mutations: [QueuedTrainingMutation]

    enum CodingKeys: String, CodingKey {
        case batchId = "batch_id"
        case clientSentAt = "client_sent_at"
        case mutations
    }

    var pushRequest: FullTrainingSyncPushRequest {
        var edits: [String: [String: String]] = [:]
        for mutation in mutations {
            edits[mutation.mutationId] = mutation.fieldEdits
        }
        return FullTrainingSyncPushRequest(
            batchId: batchId,
            clientSentAt: clientSentAt,
            mutations: mutations.map(\.wireMutation),
            fieldEdits: edits.isEmpty ? nil : edits
        )
    }
}

struct TrainingSyncQueueState: Codable, Equatable, Sendable {
    static let currentSchemaVersion = 1

    var schemaVersion: Int = Self.currentSchemaVersion
    var hasCompletedInitialSync: Bool = false
    var lastPulledRevision: Int64 = 0
    var entityRevisions: [String: Int64] = [:]
    var inFlightBatch: InFlightTrainingBatch? = nil
    var pendingMutations: [QueuedTrainingMutation] = []
    var pairedVaultFingerprint: String? = nil
    var hasUnpairedLocalEdits: Bool = false
    var lastSyncedAt: Date?
    var pendingChoices: [String: VaultChoice] = [:]

    enum CodingKeys: String, CodingKey {
        case schemaVersion = "schema_version"
        case hasCompletedInitialSync = "has_completed_initial_sync"
        case lastPulledRevision = "last_pulled_revision"
        case entityRevisions = "entity_revisions"
        case inFlightBatch = "in_flight_batch"
        case pendingMutations = "pending_mutations"
        case pairedVaultFingerprint = "paired_vault_fingerprint"
        case lastSyncedAt = "last_synced_at"
        case pendingChoices = "pending_choices"
        case hasUnpairedLocalEdits = "has_unpaired_local_edits"
    }

    init(
        schemaVersion: Int = Self.currentSchemaVersion,
        hasCompletedInitialSync: Bool = false,
        lastPulledRevision: Int64 = 0,
        entityRevisions: [String: Int64] = [:],
        inFlightBatch: InFlightTrainingBatch? = nil,
        pendingMutations: [QueuedTrainingMutation] = [],
        pairedVaultFingerprint: String? = nil,
        hasUnpairedLocalEdits: Bool = false
    ) {
        self.schemaVersion = schemaVersion
        self.hasCompletedInitialSync = hasCompletedInitialSync
        self.lastPulledRevision = lastPulledRevision
        self.entityRevisions = entityRevisions
        self.inFlightBatch = inFlightBatch
        self.pendingMutations = pendingMutations
        self.pairedVaultFingerprint = pairedVaultFingerprint
        self.hasUnpairedLocalEdits = hasUnpairedLocalEdits
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        schemaVersion = try container.decode(Int.self, forKey: .schemaVersion)
        hasCompletedInitialSync = try container.decode(Bool.self, forKey: .hasCompletedInitialSync)
        lastPulledRevision = try container.decode(Int64.self, forKey: .lastPulledRevision)
        entityRevisions = try container.decode([String: Int64].self, forKey: .entityRevisions)
        inFlightBatch = try container.decodeIfPresent(InFlightTrainingBatch.self, forKey: .inFlightBatch)
        pendingMutations = try container.decode([QueuedTrainingMutation].self, forKey: .pendingMutations)
        pairedVaultFingerprint = try container.decodeIfPresent(String.self, forKey: .pairedVaultFingerprint)
        pendingChoices = try container.decodeIfPresent([String: VaultChoice].self, forKey: .pendingChoices) ?? [:]
        lastSyncedAt = try container.decodeIfPresent(Date.self, forKey: .lastSyncedAt)
        hasUnpairedLocalEdits = try container.decodeIfPresent(Bool.self, forKey: .hasUnpairedLocalEdits) ?? false
    }

    /// All entity keys currently queued or in flight, protected from overwrite during pulls.
    var protectedEntityKeys: Set<String> {
        var keys = Set(pendingMutations.map(\.entityKey))
        if let inFlight = inFlightBatch {
            keys.formUnion(inFlight.mutations.map(\.entityKey))
        }
        return keys
    }

    var hasQueuedWork: Bool {
        inFlightBatch != nil || !pendingMutations.isEmpty
    }

    // Compare wire fields in both directions so a stale copy of an untouched
    // field never competes with a real edit from the other phone.
    mutating func enqueueChanges(_ ops: [TrainingMutationOp], previous: [TrainingMutationOp], at: Date) {
        let prior = Dictionary(previous.map { ($0.entityKey, $0) }, uniquingKeysWith: { _, last in last })
        func fields(_ op: TrainingMutationOp) -> [String: TrainingJSONValue]? {
            guard let data = try? JSONEncoder().encode(op) else { return nil }
            return try? JSONDecoder().decode([String: TrainingJSONValue].self, from: data)
        }
        for op in ops {
            var changed: [String]?
            if op.entityType != "day_plan_override", let old = prior[op.entityKey],
               let lhs = fields(old), let rhs = fields(op), lhs["kind"] == rhs["kind"] {
                changed = Set(lhs.keys).union(rhs.keys).filter { lhs[$0] != rhs[$0] }.sorted()
            }
            enqueue(op, editedAt: at, changedFields: changed)
        }
    }

    /// Coalesces a mutation by `entity_key` while preserving strict dependency order
    /// and a stable `mutation_id` once enqueued.
    mutating func enqueue(
        _ op: TrainingMutationOp,
        baseRevision: Int64? = nil,
        hasUserEdit: Bool = true,
        editedAt: Date? = nil,
        changedFields: [String]? = nil
    ) {
        let key = op.entityKey
        var edits: [String: String] = [:]
        if let editedAt, hasUserEdit {
            let stamp = TrainingSyncTimestamp.format(editedAt)
            for field in changedFields ?? ["*"] { edits[field] = stamp }
        }
        let resolvedBase = baseRevision ?? entityRevisions[key] ?? lastPulledRevision
        if let existingIndex = pendingMutations.firstIndex(where: { $0.entityKey == key }) {
            // Preserve the original baseRevision if the entity was already modified locally
            // since the last sync, and assign a fresh mutation_id because payload changed.
            let previous = pendingMutations[existingIndex]
            let originalBase = previous.baseRevision
            var combined = changedFields
            if let changedFields {
                combined = previous.changedFields.map { Set($0 + changedFields).sorted() }
                edits = (previous.fieldEdits ?? [:]).merging(edits) { _, new in new }
            }
            pendingMutations[existingIndex] = QueuedTrainingMutation(
                mutationId: UUID().uuidString.lowercased(),
                baseRevision: originalBase,
                hasUserEdit: hasUserEdit,
                changedFields: combined,
                fieldEdits: edits.isEmpty ? nil : edits,
                op: op
            )
        } else {
            pendingMutations.append(
                QueuedTrainingMutation(
                    mutationId: UUID().uuidString.lowercased(),
                    baseRevision: resolvedBase,
                    hasUserEdit: hasUserEdit,
                    changedFields: changedFields,
                    fieldEdits: edits.isEmpty ? nil : edits,
                    op: op
                )
            )
        }
        sortPendingMutations()
    }

    mutating func sortPendingMutations() {
        let indexed = pendingMutations.enumerated().map { ($0.offset, $0.element) }
        pendingMutations = indexed.sorted { lhs, rhs in
            if lhs.1.op.dependencyRank != rhs.1.op.dependencyRank {
                return lhs.1.op.dependencyRank < rhs.1.op.dependencyRank
            }
            return lhs.0 < rhs.0
        }.map(\.1)
    }

    /// Advances `baseRevision` on queued follow-up edits for entities whose prior `in_flight_batch`
    /// mutation was cleanly accepted (`applied` / `deleted` / `no_op`), preventing spurious self-conflicts
    /// when an entity is edited again offline after a failed push attempt.
    mutating func advancePendingBaseRevisions(_ cleanlyAcceptedRevisions: [String: Int64]) {
        guard !cleanlyAcceptedRevisions.isEmpty else { return }
        for index in pendingMutations.indices {
            let key = pendingMutations[index].entityKey
            if let acceptedRev = cleanlyAcceptedRevisions[key],
               pendingMutations[index].baseRevision < acceptedRev {
                pendingMutations[index] = pendingMutations[index].withBaseRevision(acceptedRev)
            }
        }
    }
}

enum TrainingSyncQueueError: LocalizedError, Equatable, Sendable {
    case corruptFile(quarantinedURL: URL?, reason: String)
    case unsupportedSchemaVersion(found: Int, expected: Int, quarantinedURL: URL?)
    case writeFailed(reason: String)

    var quarantinedURL: URL? {
        switch self {
        case .corruptFile(let url, _), .unsupportedSchemaVersion(_, _, let url):
            return url
        case .writeFailed:
            return nil
        }
    }

    var errorDescription: String? {
        switch self {
        case .corruptFile:
            return "Local sync queue couldn't be read. The file was preserved aside so no pending changes are lost."
        case .unsupportedSchemaVersion(let found, let expected, _):
            return "Local sync queue uses schema v\(found) (expected v\(expected)). The file was preserved aside."
        case .writeFailed:
            return "Couldn't save pending sync changes to disk. Local workout data is safe."
        }
    }
}

enum TrainingSyncQueueLoadOutcome: Equatable, Sendable {
    case empty
    case loaded(TrainingSyncQueueState)
    case failedClosed(TrainingSyncQueueError)
}

/// Crash-safe atomic on-disk store for the pending training sync queue and cursor.
/// Fails closed on corrupt JSON or unsupported schema versions by quarantining the bad file
/// aside rather than silently resetting to empty and dropping pending uploads.
struct TrainingSyncQueueStore: Sendable {
    private struct SchemaHeader: Decodable {
        let schemaVersion: Int?

        enum CodingKeys: String, CodingKey {
            case schemaVersion = "schema_version"
        }
    }

    let url: URL

    static var application: TrainingSyncQueueStore {
        TrainingSyncQueueStore(
            url: URL.applicationSupportDirectory.appending(path: "HearthFit/training-sync-queue-v1.json")
        )
    }

    static func forLogURL(_ logURL: URL) -> TrainingSyncQueueStore {
        if logURL.standardizedFileURL == LocalLog.application.url.standardizedFileURL {
            return .application
        }
        return TrainingSyncQueueStore(url: logURL.appendingPathExtension("sync-queue.json"))
    }

    /// Loads the on-disk queue state, distinguishing a missing file (`.empty`) from a corrupt or
    /// wrong-schema file (`.failedClosed`). Bad files are moved aside to a `.corrupt-...` sibling
    /// and never silently overwritten or reset to empty.
    func loadChecked() -> TrainingSyncQueueLoadOutcome {
        let fm = FileManager.default
        let data: Data
        do {
            data = try Data(contentsOf: url)
        } catch let cocoaError as CocoaError where cocoaError.code == .fileReadNoSuchFile {
            return .empty
        } catch {
            if !fm.fileExists(atPath: url.path) {
                return .empty
            }
            return .failedClosed(.corruptFile(quarantinedURL: nil, reason: error.localizedDescription))
        }

        if let header = try? JSONDecoder().decode(SchemaHeader.self, from: data),
           let foundVersion = header.schemaVersion,
           foundVersion != TrainingSyncQueueState.currentSchemaVersion {
            let quarantined = quarantineBadFile()
            return .failedClosed(.unsupportedSchemaVersion(
                found: foundVersion,
                expected: TrainingSyncQueueState.currentSchemaVersion,
                quarantinedURL: quarantined
            ))
        }

        do {
            let decoded = try JSONDecoder().decode(TrainingSyncQueueState.self, from: data)
            guard decoded.schemaVersion == TrainingSyncQueueState.currentSchemaVersion else {
                let quarantined = quarantineBadFile()
                return .failedClosed(.unsupportedSchemaVersion(
                    found: decoded.schemaVersion,
                    expected: TrainingSyncQueueState.currentSchemaVersion,
                    quarantinedURL: quarantined
                ))
            }
            guard decoded.lastPulledRevision >= 0 else {
                let quarantined = quarantineBadFile()
                return .failedClosed(.corruptFile(
                    quarantinedURL: quarantined,
                    reason: "Negative last_pulled_revision (\(decoded.lastPulledRevision))"
                ))
            }
            return .loaded(decoded)
        } catch {
            let quarantined = quarantineBadFile()
            return .failedClosed(.corruptFile(quarantinedURL: quarantined, reason: error.localizedDescription))
        }
    }

    func load() throws -> TrainingSyncQueueState {
        switch loadChecked() {
        case .empty:
            return TrainingSyncQueueState()
        case .loaded(let state):
            return state
        case .failedClosed(let error):
            throw error
        }
    }

    private func quarantineBadFile() -> URL? {
        let fm = FileManager.default
        guard fm.fileExists(atPath: url.path) else { return nil }
        let directory = url.deletingLastPathComponent()
        let baseName = url.deletingPathExtension().lastPathComponent
        let ext = url.pathExtension.isEmpty ? "json" : url.pathExtension
        let stamp = Int(Date().timeIntervalSince1970)
        let suffix = UUID().uuidString.prefix(8).lowercased()
        let destination = directory.appendingPathComponent("\(baseName).corrupt-\(stamp)-\(suffix).\(ext)")
        do {
            try fm.moveItem(at: url, to: destination)
            return destination
        } catch {
            // Preserve the original file in place if quarantine rename fails.
            return nil
        }
    }

    func save(_ state: TrainingSyncQueueState) throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(state)
        try FileManager.default.createDirectory(
            at: url.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: [.atomic])
        #endif
    }
}

// MARK: - Full Vault Pull Record Models

struct SyncedGymRecord: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let unit: String
    let equipment: TrainingJSONValue
    let barRange: TrainingJSONValue
    let dumbbellRange: TrainingJSONValue
    let singleDumbbell: Bool?
    let barPlates: TrainingJSONValue?
    let barPlatePairs: TrainingJSONValue?
    let usePlateIncrements: Bool?
    let customRanges: TrainingJSONValue?
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case id, name, unit, equipment, revision
        case barRange = "bar_range"
        case dumbbellRange = "dumbbell_range"
        case singleDumbbell = "single_dumbbell"
        case barPlates = "bar_plates"
        case barPlatePairs = "bar_plate_pairs"
        case usePlateIncrements = "use_plate_increments"
        case customRanges = "custom_ranges"
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case updatedAt = "updated_at"
    }
}

struct SyncedRoutineRecord: Codable, Equatable, Sendable {
    let id: String
    let name: String
    let split: String
    let minutes: Int64
    let unit: String
    let sourceGymName: String?
    let defaultMode: String
    let lifts: TrainingJSONValue
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case id, name, split, minutes, unit, lifts, revision
        case sourceGymName = "source_gym_name"
        case defaultMode = "default_mode"
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case updatedAt = "updated_at"
    }
}

struct SyncedWorkoutRecord: Codable, Equatable, Sendable {
    let id: String
    let status: String
    let gymId: String
    let split: String
    let minutes: Int64
    let plan: TrainingJSONValue
    let startedAt: String
    let finishedAt: String?
    let preparedSet: TrainingJSONValue?
    let restStartedAt: String?
    let restUntil: String?
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let originRecordId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case id, status, split, minutes, plan, revision
        case gymId = "gym_id"
        case startedAt = "started_at"
        case finishedAt = "finished_at"
        case preparedSet = "prepared_set"
        case restStartedAt = "rest_started_at"
        case restUntil = "rest_until"
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case originRecordId = "origin_record_id"
        case updatedAt = "updated_at"
    }
}

struct SyncedSetRecord: Codable, Equatable, Sendable {
    let id: String
    let workoutId: String
    let completedIndex: Int64
    let exercise: String
    let load: Double
    let reps: Int64
    let isWarmup: Bool
    let repsInReserve: Int64?
    let loggedAt: String
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case id, exercise, load, reps, revision
        case workoutId = "workout_id"
        case completedIndex = "completed_index"
        case isWarmup = "is_warmup"
        case repsInReserve = "reps_in_reserve"
        case loggedAt = "logged_at"
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case updatedAt = "updated_at"
    }
}

struct SyncedPreferenceRecord: Codable, Equatable, Sendable {
    let scope: String
    let prefKey: String
    let value: TrainingJSONValue
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case scope, value, revision
        case prefKey = "pref_key"
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case updatedAt = "updated_at"
    }
}

struct SyncedReviewRecord: Codable, Equatable, Sendable {
    let reviewId: String
    let targetKind: String
    let trainingWorkoutId: String?
    let split: String?
    let customMuscles: TrainingJSONValue
    let effort: Int64?
    let feelings: TrainingJSONValue
    let notes: String
    let sourcePlatform: String?
    let sourceDeviceId: String?
    let revision: Int64
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case split, effort, feelings, notes, revision
        case reviewId = "review_id"
        case targetKind = "target_kind"
        case trainingWorkoutId = "training_workout_id"
        case customMuscles = "custom_muscles"
        case sourcePlatform = "source_platform"
        case sourceDeviceId = "source_device_id"
        case updatedAt = "updated_at"
    }
}

struct SyncedTriageDecisionRecord: Codable, Equatable, Sendable {
    let pairKey: String
    let iosWorkoutId: String
    let androidWorkoutId: String
    let decision: String
    let vaultRevision: Int64
    let decidedByDeviceId: String?
    let updatedAt: String?

    enum CodingKeys: String, CodingKey {
        case decision
        case pairKey = "pair_key"
        case iosWorkoutId = "ios_workout_id"
        case androidWorkoutId = "android_workout_id"
        case vaultRevision = "vault_revision"
        case decidedByDeviceId = "decided_by_device_id"
        case updatedAt = "updated_at"
    }
}

// MARK: - TrainingLog <-> Vault Mutation Diffing & Initial Seeding

enum TrainingLogSyncMapper {
    static func gymPayload(from gym: Gym) -> GymSyncPayload? {
        let equipmentVal = TrainingJSONValue.array(
            gym.equipment.map(\.rawValue).sorted().map(TrainingJSONValue.string)
        )
        guard let barRange = try? TrainingJSONValue.fromEncodable(gym.bar),
              let dumbbellRange = try? TrainingJSONValue.fromEncodable(gym.dumbbell)
        else { return nil }

        let barPlates: TrainingJSONValue? = gym.barPlates.map {
            .array($0.map(TrainingJSONValue.double))
        }
        let barPlatePairs: TrainingJSONValue? = gym.barPlatePairs.map { pairs in
            var dict: [String: TrainingJSONValue] = [:]
            for (k, v) in pairs {
                let key = (k.rounded() == k) ? String(Int64(k)) : String(k)
                dict[key] = .int(Int64(v))
            }
            return .object(dict)
        }
        var customRangesDict: [String: TrainingJSONValue] = [:]
        for item in Equipment.allCases where item.isWeighted && item != .barbell && item != .dumbbells {
            if let range = gym.inventory(for: item), range != item.defaultRange(gym.unit),
               let encoded = try? TrainingJSONValue.fromEncodable(range) {
                customRangesDict[item.rawValue] = encoded
            }
        }
        let customRanges: TrainingJSONValue? = customRangesDict.isEmpty ? nil : .object(customRangesDict)

        return GymSyncPayload(
            id: gym.id.uuidString.lowercased(),
            name: gym.name,
            unit: gym.unit.rawValue,
            equipment: equipmentVal,
            barRange: barRange,
            dumbbellRange: dumbbellRange,
            singleDumbbell: gym.singleDumbbell,
            barPlates: barPlates,
            barPlatePairs: barPlatePairs,
            usePlateIncrements: gym.usePlateIncrements,
            customRanges: customRanges
        )
    }

    static func routinePayload(from routine: SavedRoutine) -> RoutineSyncPayload? {
        guard let lifts = try? TrainingJSONValue.fromEncodable(routine.lifts) else { return nil }
        return RoutineSyncPayload(
            id: routine.id.uuidString.lowercased(),
            name: routine.name,
            split: routine.split.rawValue,
            minutes: Int64(routine.minutes),
            unit: routine.unit.rawValue,
            sourceGymName: routine.sourceGymName,
            defaultMode: routine.defaultMode.rawValue,
            lifts: lifts
        )
    }

    static func workoutPayload(from session: TrainingSession) -> WorkoutSyncPayload? {
        guard let planVal = try? TrainingJSONValue.fromEncodable(session.plan) else { return nil }
        let preparedVal = session.preparedSet.flatMap { try? TrainingJSONValue.fromEncodable($0) }
        let isCompleted = session.finishedAt != nil
        let workoutID = session.id.uuidString.lowercased()
        return WorkoutSyncPayload(
            id: workoutID,
            status: isCompleted ? "completed" : "active",
            gymId: session.plan.gym.id.uuidString.lowercased(),
            split: session.plan.split.rawValue,
            minutes: Int64(session.plan.minutes),
            plan: planVal,
            startedAt: TrainingSyncTimestamp.format(session.startedAt),
            finishedAt: session.finishedAt.map(TrainingSyncTimestamp.format),
            preparedSet: preparedVal,
            restStartedAt: session.restStartedAt.map(TrainingSyncTimestamp.format),
            restUntil: session.restUntil.map(TrainingSyncTimestamp.format),
            originRecordId: workoutID
        )
    }

    static func setPayload(from set: LoggedSet, workoutID: UUID, index: Int) -> SetSyncPayload {
        let setID = (set.id ?? deterministicFallbackSetID(workoutID: workoutID, index: index, set: set))
            .uuidString.lowercased()
        return SetSyncPayload(
            id: setID,
            workoutId: workoutID.uuidString.lowercased(),
            completedIndex: Int64(index),
            exercise: set.exercise.rawValue,
            load: set.actual.load,
            reps: Int64(set.actual.reps),
            isWarmup: set.actual.isWarmup,
            repsInReserve: set.repsInReserve.map(Int64.init),
            loggedAt: TrainingSyncTimestamp.format(set.loggedAt)
        )
    }

    private static let dnsNamespaceBytes: [UInt8] = [
        0x6b, 0xa7, 0xb8, 0x10, 0x9d, 0xad, 0x11, 0xd1,
        0x80, 0xb4, 0x00, 0xc0, 0x4f, 0xd4, 0x30, 0xc8
    ]

    /// RFC 4122 UUIDv5 matching Rust `Uuid::new_v5(&Uuid::NAMESPACE_DNS, name.as_bytes())`
    /// and Android `TrainingLogSyncMapper.deterministicReviewId`.
    static func uuidv5DNS(_ name: String) -> String {
        var hasher = Insecure.SHA1()
        hasher.update(data: Data(dnsNamespaceBytes))
        hasher.update(data: Data(name.utf8))
        var bytes = Array(hasher.finalize().prefix(16))
        bytes[6] = (bytes[6] & 0x0F) | 0x50
        bytes[8] = (bytes[8] & 0x3F) | 0x80
        let uuid = UUID(uuid: (
            bytes[0], bytes[1], bytes[2], bytes[3],
            bytes[4], bytes[5], bytes[6], bytes[7],
            bytes[8], bytes[9], bytes[10], bytes[11],
            bytes[12], bytes[13], bytes[14], bytes[15]
        ))
        return uuid.uuidString.lowercased()
    }

    static func deterministicReviewID(workoutID: UUID) -> String {
        deterministicReviewID(workoutIDString: workoutID.uuidString)
    }

    static func deterministicReviewID(workoutIDString: String) -> String {
        uuidv5DNS("training_review|\(workoutIDString.lowercased())")
    }

    static func reviewPayload(from review: WorkoutReview, workoutID: UUID) -> ReviewSyncPayload {
        let wid = workoutID.uuidString.lowercased()
        let customMuscles = TrainingJSONValue.array(
            review.customMuscles.map(\.rawValue).sorted().map(TrainingJSONValue.string)
        )
        var feelingsObj: [String: TrainingJSONValue] = [:]
        for (muscle, feeling) in review.feelings {
            feelingsObj[muscle.rawValue] = .string(feeling.rawValue)
        }
        return ReviewSyncPayload(
            reviewId: deterministicReviewID(workoutID: workoutID),
            targetKind: "training_workout",
            trainingWorkoutId: wid,
            split: review.split?.rawValue,
            customMuscles: customMuscles,
            effort: review.effort.map(Int64.init),
            feelings: .object(feelingsObj),
            notes: review.notes
        )
    }

    /// Deterministic fallback UUID for any legacy set that lacked a stored UUID.
    static func deterministicFallbackSetID(workoutID: UUID, index: Int, set: LoggedSet) -> UUID {
        let stamp = Int64(set.loggedAt.timeIntervalSince1970.rounded())
        let seed = "\(workoutID.uuidString.lowercased())|\(index)|\(set.exercise.rawValue)|\(stamp)"
        var bytes = [UInt8](repeating: 0, count: 16)
        let utf8 = Array(seed.utf8)
        for (i, byte) in utf8.enumerated() {
            bytes[i % 16] = bytes[i % 16] &+ byte &+ UInt8(truncatingIfNeeded: i)
        }
        bytes[6] = (bytes[6] & 0x0F) | 0x50
        bytes[8] = (bytes[8] & 0x3F) | 0x80
        return UUID(uuid: (
            bytes[0], bytes[1], bytes[2], bytes[3],
            bytes[4], bytes[5], bytes[6], bytes[7],
            bytes[8], bytes[9], bytes[10], bytes[11],
            bytes[12], bytes[13], bytes[14], bytes[15]
        ))
    }

    /// Extracts all unsynced local state from `TrainingLog` in dependency order for first-start
    /// local-before-pull upload (Item 3).
    ///
    /// When `log.hasUntouchedDefaults` is true (a fresh install that has not customized its gym
    /// or training settings yet), starter gyms and default preferences are intentionally omitted
    /// so enrolling with an existing vault never overwrites the vault's settings or inserts
    /// phantom gyms. Any user-created workouts, sets, reviews, routines, day-plan overrides,
    /// or triage decisions made before approval are still seeded and uploaded cleanly.
    static func initialSeedMutations(from log: TrainingLog) -> [TrainingMutationOp] {
        var ops: [TrainingMutationOp] = []
        let untouchedDefaults = log.hasUntouchedDefaults

        // 1. Gyms (skip untouched starter default gym; only upload customized gyms or gyms
        //    needed when user has explicitly configured settings)
        if !untouchedDefaults {
            let referencedGymIDs: Set<UUID> = {
                var ids = Set<UUID>()
                if let sel = log.selectedGymID { ids.insert(sel) }
                if let active = log.active { ids.insert(active.plan.gym.id) }
                for session in log.history { ids.insert(session.plan.gym.id) }
                return ids
            }()
            for gym in log.gyms where referencedGymIDs.contains(gym.id) {
                if let payload = gymPayload(from: gym) {
                    ops.append(.upsertGym(payload))
                }
            }
        }

        // 2. Saved routines
        for routine in log.savedRoutines {
            if let payload = routinePayload(from: routine) {
                ops.append(.upsertRoutine(payload))
            }
        }

        // 3. Active + historical workouts and their sets + reviews (workouts strictly before child sets)
        let sessions = [log.active].compactMap { $0 } + log.history
        for session in sessions {
            if let workout = workoutPayload(from: session) {
                ops.append(.upsertWorkout(workout))
                for (index, set) in session.completed.enumerated() {
                    ops.append(.upsertSet(setPayload(from: set, workoutID: session.id, index: index)))
                }
                if let review = session.review, !review.isEmpty {
                    ops.append(.upsertReview(reviewPayload(from: review, workoutID: session.id)))
                }
            }
        }

        // 4. Safe training preferences (only user-configured choices; never untouched fresh defaults)
        if !untouchedDefaults, let selectedGymID = log.selectedGymID {
            ops.append(.upsertPreference(PreferenceSyncPayload(
                scope: "setting",
                prefKey: "selectedGymID",
                value: .string(selectedGymID.uuidString.lowercased())
            )))
            ops.append(.upsertPreference(PreferenceSyncPayload(
                scope: "setting",
                prefKey: "defaultSplit",
                value: .string(log.defaultSplit.rawValue)
            )))
            ops.append(.upsertPreference(PreferenceSyncPayload(
                scope: "setting",
                prefKey: "minutes",
                value: .int(Int64(log.minutes))
            )))
        }
        if !untouchedDefaults {
            if let goal = log.goal {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "goal",
                    value: .string(goal.rawValue)
                )))
            }
            if let days = log.trainingDaysPerWeek {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "trainingDaysPerWeek",
                    value: .int(Int64(days))
                )))
            }
            if let variability = log.variability,
               let encoded = try? TrainingJSONValue.fromEncodable(variability) {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "variability",
                    value: encoded
                )))
            }
            if let startWithSuggestions = log.startWithSuggestions {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "startWithSuggestions",
                    value: .bool(startWithSuggestions)
                )))
            }
            if let restAlertsEnabled = log.restAlertsEnabled {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "restAlertsEnabled",
                    value: .bool(restAlertsEnabled)
                )))
            }
            if let anchorHeavyBarbellFirst = log.anchorHeavyBarbellFirst {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "anchorHeavyBarbellFirst",
                    value: .bool(anchorHeavyBarbellFirst)
                )))
            }
            if let profile = log.strengthProfile,
               let encoded = try? TrainingJSONValue.fromEncodable(profile) {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "strength_profile",
                    prefKey: "default",
                    value: encoded
                )))
            }
            for (group, target) in log.weeklyGoal.sorted(by: { $0.key.rawValue < $1.key.rawValue })
                where target != 12 {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "weekly_goal",
                    prefKey: group.rawValue,
                    value: .int(Int64(target))
                )))
            }
        }
        for (exercise, pref) in log.preferences.sorted(by: { $0.key.rawValue < $1.key.rawValue }) where pref != .neutral {
            ops.append(.upsertPreference(PreferenceSyncPayload(
                scope: "exercise_pref",
                prefKey: exercise.rawValue,
                value: .string(pref.rawValue)
            )))
        }

        // 5. Day-plan override (Cardio / Rest)
        if let override = log.dayPlanOverride, override.isValid {
            ops.append(.upsertDayPlanOverride(date: override.date, dayPlanKind: override.kind))
        }

        // 6. Triage decisions (Merge / Keep separate / Undo)
        if let decisions = log.triageDecisions {
            for entry in decisions.values.sorted(by: { $0.pairKey < $1.pairKey }) where entry.isValid {
                ops.append(.triageDecision(TriageDecisionSyncPayload(
                    iosWorkoutId: entry.iosWorkoutId,
                    androidWorkoutId: entry.androidWorkoutId,
                    decision: entry.decision.rawValue
                )))
            }
        }

        return ops
    }

    /// Computes exact Vault mutations representing the local user commit from `before` to `after`.
    static func diff(before: TrainingLog, after: TrainingLog) -> [TrainingMutationOp] {
        var ops: [TrainingMutationOp] = []
        let skipDefaultSettings = after.hasUntouchedDefaults

        // 1. Gyms
        if !skipDefaultSettings {
            let beforeGyms = Dictionary(uniqueKeysWithValues: before.gyms.map { ($0.id, $0) })
            let afterGyms = Dictionary(uniqueKeysWithValues: after.gyms.map { ($0.id, $0) })
            for (id, gym) in afterGyms where beforeGyms[id] != gym {
                if let payload = gymPayload(from: gym) {
                    ops.append(.upsertGym(payload))
                }
            }
            for id in beforeGyms.keys where afterGyms[id] == nil {
                ops.append(.deleteGym(id: id.uuidString.lowercased()))
            }
        }

        // 2. Routines
        let beforeRoutines = Dictionary(uniqueKeysWithValues: before.savedRoutines.map { ($0.id, $0) })
        let afterRoutines = Dictionary(uniqueKeysWithValues: after.savedRoutines.map { ($0.id, $0) })
        for (id, routine) in afterRoutines where beforeRoutines[id] != routine {
            if let payload = routinePayload(from: routine) {
                ops.append(.upsertRoutine(payload))
            }
        }
        for id in beforeRoutines.keys where afterRoutines[id] == nil {
            ops.append(.deleteRoutine(id: id.uuidString.lowercased()))
        }

        // 3. Sessions (active + history unified by session.id)
        let beforeSessions = Dictionary(
            uniqueKeysWithValues: ([before.active].compactMap { $0 } + before.history).map { ($0.id, $0) }
        )
        let afterSessions = Dictionary(
            uniqueKeysWithValues: ([after.active].compactMap { $0 } + after.history).map { ($0.id, $0) }
        )

        for (id, session) in afterSessions {
            let previous = beforeSessions[id]
            let workoutMetadataChanged: Bool = {
                guard let previous else { return true }
                return previous.plan != session.plan
                    || previous.startedAt != session.startedAt
                    || previous.finishedAt != session.finishedAt
                    || previous.preparedSet != session.preparedSet
                    || previous.restStartedAt != session.restStartedAt
                    || previous.restUntil != session.restUntil
            }()

            if workoutMetadataChanged, let workout = workoutPayload(from: session) {
                ops.append(.upsertWorkout(workout))
            }

            // Sets diff (by stable set UUID)
            let prevSetsByID: [String: (Int, LoggedSet)] = {
                guard let previous else { return [:] }
                var map: [String: (Int, LoggedSet)] = [:]
                for (idx, set) in previous.completed.enumerated() {
                    let sid = setPayload(from: set, workoutID: id, index: idx).id
                    map[sid] = (idx, set)
                }
                return map
            }()

            var seenSetIDs: Set<String> = []
            for (idx, set) in session.completed.enumerated() {
                let payload = setPayload(from: set, workoutID: id, index: idx)
                seenSetIDs.insert(payload.id)
                if let (prevIdx, prevSet) = prevSetsByID[payload.id],
                   prevIdx == idx && prevSet == set {
                    continue
                }
                // Ensure parent workout exists before any new child set if workout wasn't just upserted
                if previous == nil && !workoutMetadataChanged, let workout = workoutPayload(from: session) {
                    ops.append(.upsertWorkout(workout))
                }
                ops.append(.upsertSet(payload))
            }
            for prevSetID in prevSetsByID.keys where !seenSetIDs.contains(prevSetID) {
                ops.append(.deleteSet(id: prevSetID))
            }

            // Review diff
            if previous?.review != session.review {
                if let review = session.review, !review.isEmpty {
                    ops.append(.upsertReview(reviewPayload(from: review, workoutID: id)))
                } else if previous?.review != nil {
                    ops.append(.deleteReview(reviewId: deterministicReviewID(workoutID: id)))
                }
            }
        }

        for id in beforeSessions.keys where afterSessions[id] == nil {
            ops.append(.deleteWorkout(id: id.uuidString.lowercased()))
        }

        // 4. Preferences diff
        if !skipDefaultSettings {
            if before.selectedGymID != after.selectedGymID {
                if let selectedGymID = after.selectedGymID {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "selectedGymID",
                        value: .string(selectedGymID.uuidString.lowercased())
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "selectedGymID"))
                }
            }
            if before.defaultSplit != after.defaultSplit {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "defaultSplit",
                    value: .string(after.defaultSplit.rawValue)
                )))
            }
            if before.minutes != after.minutes {
                ops.append(.upsertPreference(PreferenceSyncPayload(
                    scope: "setting",
                    prefKey: "minutes",
                    value: .int(Int64(after.minutes))
                )))
            }
            if before.goal != after.goal {
                if let goal = after.goal {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "goal",
                        value: .string(goal.rawValue)
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "goal"))
                }
            }
            if before.trainingDaysPerWeek != after.trainingDaysPerWeek {
                if let days = after.trainingDaysPerWeek {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "trainingDaysPerWeek",
                        value: .int(Int64(days))
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "trainingDaysPerWeek"))
                }
            }
            if before.strengthProfile != after.strengthProfile {
                if let profile = after.strengthProfile,
                   let encoded = try? TrainingJSONValue.fromEncodable(profile) {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "strength_profile",
                        prefKey: "default",
                        value: encoded
                    )))
                } else {
                    ops.append(.deletePreference(scope: "strength_profile", prefKey: "default"))
                }
            }
            if before.variability != after.variability {
                if let variability = after.variability,
                   let encoded = try? TrainingJSONValue.fromEncodable(variability) {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "variability",
                        value: encoded
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "variability"))
                }
            }
            if before.startWithSuggestions != after.startWithSuggestions {
                if let startWithSuggestions = after.startWithSuggestions {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "startWithSuggestions",
                        value: .bool(startWithSuggestions)
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "startWithSuggestions"))
                }
            }
            if before.restAlertsEnabled != after.restAlertsEnabled {
                if let restAlertsEnabled = after.restAlertsEnabled {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "restAlertsEnabled",
                        value: .bool(restAlertsEnabled)
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "restAlertsEnabled"))
                }
            }
            if before.anchorHeavyBarbellFirst != after.anchorHeavyBarbellFirst {
                if let anchorHeavyBarbellFirst = after.anchorHeavyBarbellFirst {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "setting",
                        prefKey: "anchorHeavyBarbellFirst",
                        value: .bool(anchorHeavyBarbellFirst)
                    )))
                } else {
                    ops.append(.deletePreference(scope: "setting", prefKey: "anchorHeavyBarbellFirst"))
                }
            }
            for group in TrainingGroup.splitGroups.sorted(by: { $0.rawValue < $1.rawValue }) {
                let beforeVal = before.weeklyGoal[group]
                let afterVal = after.weeklyGoal[group]
                if beforeVal != afterVal, let afterVal {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "weekly_goal",
                        prefKey: group.rawValue,
                        value: .int(Int64(afterVal))
                    )))
                }
            }
        }
        let allExercises = Set(before.preferences.keys).union(after.preferences.keys)
        for exercise in allExercises.sorted(by: { $0.rawValue < $1.rawValue }) {
            let beforePref = before.preferences[exercise] ?? .neutral
            let afterPref = after.preferences[exercise] ?? .neutral
            if beforePref != afterPref {
                if afterPref == .neutral {
                    ops.append(.deletePreference(scope: "exercise_pref", prefKey: exercise.rawValue))
                } else {
                    ops.append(.upsertPreference(PreferenceSyncPayload(
                        scope: "exercise_pref",
                        prefKey: exercise.rawValue,
                        value: .string(afterPref.rawValue)
                    )))
                }
            }
        }

        // 5. Day-plan override diff
        if before.dayPlanOverride != after.dayPlanOverride {
            if let newOverride = after.dayPlanOverride, newOverride.isValid {
                if let oldOverride = before.dayPlanOverride, oldOverride.date != newOverride.date {
                    ops.append(.deleteDayPlanOverride(date: oldOverride.date))
                }
                ops.append(.upsertDayPlanOverride(date: newOverride.date, dayPlanKind: newOverride.kind))
            } else if let oldOverride = before.dayPlanOverride, oldOverride.isValid {
                ops.append(.deleteDayPlanOverride(date: oldOverride.date))
            }
        }

        // 6. Triage decisions diff
        let beforeTriage = before.triageDecisions ?? [:]
        let afterTriage = after.triageDecisions ?? [:]
        for (pairKey, entry) in afterTriage.sorted(by: { $0.key < $1.key }) where beforeTriage[pairKey] != entry && entry.isValid {
            ops.append(.triageDecision(TriageDecisionSyncPayload(
                iosWorkoutId: entry.iosWorkoutId,
                androidWorkoutId: entry.androidWorkoutId,
                decision: entry.decision.rawValue
            )))
        }
        for (pairKey, removed) in beforeTriage.sorted(by: { $0.key < $1.key }) where afterTriage[pairKey] == nil && removed.isValid {
            ops.append(.triageDecision(TriageDecisionSyncPayload(
                iosWorkoutId: removed.iosWorkoutId,
                androidWorkoutId: removed.androidWorkoutId,
                decision: TriageDecisionKind.undo.rawValue
            )))
        }

        return ops
    }
}
