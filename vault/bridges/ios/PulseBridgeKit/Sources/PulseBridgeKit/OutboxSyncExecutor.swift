import Foundation
#if canImport(HealthKit) && os(iOS)
import HealthKit
#endif

/// Error thrown if any caller attempts an outbound HealthKit write or deletion after read-only cutover.
public enum ReadOnlyCutoverError: Error, Equatable, Sendable {
    case outboundHealthWritesDisabled
}

/// Platform-neutral GPS point kept for API compatibility with legacy outbox payloads.
public struct RouteLocationPoint: Sendable {
    public let offsetSec: Double
    public let latitude: Double
    public let longitude: Double
    public let altitudeMeters: Double

    public init(offsetSec: Double, latitude: Double, longitude: Double, altitudeMeters: Double) {
        self.offsetSec = offsetSec
        self.latitude = latitude
        self.longitude = longitude
        self.altitudeMeters = altitudeMeters
    }
}

/// Platform-neutral workout materialization result kept for protocol compatibility.
public struct WorkoutMaterializationUUIDs: Sendable {
    public let workoutUUID: UUID
    public let distanceUUID: UUID?
    public let activeEnergyUUID: UUID?

    public init(workoutUUID: UUID, distanceUUID: UUID?, activeEnergyUUID: UUID?) {
        self.workoutUUID = workoutUUID
        self.distanceUUID = distanceUUID
        self.activeEnergyUUID = activeEnergyUUID
    }
}

/// Metadata descriptor for an existing HealthKit mirrored object discovered by sync identifier.
public struct MirroredObjectInfo: Sendable {
    public let uuid: UUID
    public let syncVersion: Int?

    public init(uuid: UUID, syncVersion: Int?) {
        self.uuid = uuid
        self.syncVersion = syncVersion
    }
}

/// Abstraction over HealthKit operations used by `OutboxSyncExecutor` so unit tests can attach
/// a spy store and verify zero writes, updates, or deletions are executed under read-only cutover.
public protocol HealthKitSyncStore: Sendable {
    func supportsComponentKind(_ kind: String) -> Bool

    func materializeWorkout(
        start: Date,
        end: Date,
        activeCaloriesKcal: Double?,
        distanceMeters: Double?,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> WorkoutMaterializationUUIDs

    func attachRoute(
        parentWorkoutUUID: UUID,
        locations: [RouteLocationPoint],
        routeSyncIdentifier: String,
        routeRevision: Int
    ) async throws -> UUID

    func materializeInterval(
        componentKind: String,
        value: Double,
        start: Date,
        end: Date,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> UUID

    func deleteObject(uuid: UUID, componentKind: String) async throws

    func findObjectInfos(syncIdentifier: String, componentKind: String) async throws -> [MirroredObjectInfo]

    func deleteObjects(syncIdentifier: String, componentKind: String, excludingUUID: UUID?) async throws
}

#if canImport(HealthKit) && os(iOS)
/// Strictly read-only production HealthKit adapter bridging `HealthKitBridge` to `HealthKitSyncStore`.
/// All mutating operations fail closed with `ReadOnlyCutoverError.outboundHealthWritesDisabled`.
public final class LiveHealthKitSyncStore: HealthKitSyncStore, @unchecked Sendable {
    private let bridge: HealthKitBridge

    public init(bridge: HealthKitBridge = HealthKitBridge()) {
        self.bridge = bridge
    }

    public static func sampleType(for componentKind: String) -> HKSampleType? {
        switch componentKind {
        case "workout":
            return HKObjectType.workoutType()
        case "route":
            return HKSeriesType.workoutRoute()
        case "steps":
            return HKQuantityType.quantityType(forIdentifier: .stepCount)
        case "distance":
            return HKQuantityType.quantityType(forIdentifier: .distanceWalkingRunning)
        case "active_energy":
            return HKQuantityType.quantityType(forIdentifier: .activeEnergyBurned)
        case "heart_rate":
            return HKQuantityType.quantityType(forIdentifier: .heartRate)
        default:
            return nil
        }
    }

    public func supportsComponentKind(_ kind: String) -> Bool {
        Self.sampleType(for: kind) != nil
    }

    public func materializeWorkout(
        start: Date,
        end: Date,
        activeCaloriesKcal: Double?,
        distanceMeters: Double?,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> WorkoutMaterializationUUIDs {
        throw ReadOnlyCutoverError.outboundHealthWritesDisabled
    }

    public func attachRoute(
        parentWorkoutUUID: UUID,
        locations: [RouteLocationPoint],
        routeSyncIdentifier: String,
        routeRevision: Int
    ) async throws -> UUID {
        throw ReadOnlyCutoverError.outboundHealthWritesDisabled
    }

    public func materializeInterval(
        componentKind: String,
        value: Double,
        start: Date,
        end: Date,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> UUID {
        throw ReadOnlyCutoverError.outboundHealthWritesDisabled
    }

    public func deleteObject(uuid: UUID, componentKind: String) async throws {
        throw ReadOnlyCutoverError.outboundHealthWritesDisabled
    }

    public func findObjectInfos(syncIdentifier: String, componentKind: String) async throws -> [MirroredObjectInfo] {
        guard let sampleType = Self.sampleType(for: componentKind) else {
            throw NSError(
                domain: "PulseBridgeKit",
                code: 5,
                userInfo: [NSLocalizedDescriptionKey: "Unsupported component kind: \(componentKind)"]
            )
        }
        return try await bridge.findMirroredObjectInfos(
            syncIdentifier: syncIdentifier,
            sampleType: sampleType
        ).map { MirroredObjectInfo(uuid: $0.uuid, syncVersion: $0.syncVersion) }
    }

    public func deleteObjects(syncIdentifier: String, componentKind: String, excludingUUID: UUID?) async throws {
        throw ReadOnlyCutoverError.outboundHealthWritesDisabled
    }
}
#endif

/// Read-only cutover outbox executor.
///
/// Outbound HealthKit writes and retractions are permanently disabled:
/// - Blocks every queued legacy `upsert` and `retract` operation without invoking any write,
///   update, or delete call on `HealthKitSyncStore`.
/// - Preserves all existing `DurableSyncQueue` mirror mappings (`mirror_components`,
///   `mirror_uuid_journal`, and `kv_state`) intact so previously mirrored HealthKit records
///   stay in place and never duplicate.
public enum OutboxSyncExecutor {
    public static let outboundHealthWritesDisabled = true

    public struct ExecutionResult: Sendable {
        public let acks: [AckItem]
        public let allApplied: Bool
        public let blockedOperations: Int

        public init(acks: [AckItem], allApplied: Bool, blockedOperations: Int = 0) {
            self.acks = acks
            self.allApplied = allApplied
            self.blockedOperations = blockedOperations
        }
    }

    public static func apply(
        operations: [OutboxItem],
        store _: HealthKitSyncStore,
        queue _: DurableSyncQueue
    ) async -> ExecutionResult {
        ExecutionResult(
            acks: [],
            allApplied: true,
            blockedOperations: operations.count
        )
    }
}
