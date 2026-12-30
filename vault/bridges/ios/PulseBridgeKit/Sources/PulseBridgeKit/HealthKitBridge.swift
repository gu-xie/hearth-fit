import Foundation
#if canImport(HealthKit)
import HealthKit
#endif

/// Hearth Fit compatibility mapping ensuring Fitbit/Health Connect strength subtypes map to the exact
/// canonical subtype strings used for workout classification.
public enum HearthFitActivityMapper {
    public static func canonicalStrengthSubtype(for rawHealthConnectType: String) -> String {
        switch rawHealthConnectType.uppercased() {
        case "EXERCISE_TYPE_WEIGHTLIFTING", "STRENGTH_TRADITIONAL":
            return "strength_traditional"
        case "EXERCISE_TYPE_CALISTHENICS", "EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING", "STRENGTH_FUNCTIONAL":
            return "strength_functional"
        case "EXERCISE_TYPE_PILATES", "STRENGTH_CORE":
            return "strength_core"
        default:
            return "other"
        }
    }

    public static func isHearthFitLinkedSubtype(_ subtype: String) -> Bool {
        subtype == "strength_traditional" || subtype == "strength_functional" || subtype == "strength_core"
    }
}

#if canImport(HealthKit) && os(iOS)
/// Strictly read-only native Swift HealthKit observer and anchored delta reader.
/// - Requests read-only authorization (`toShare: []`) — never requests HealthKit write permissions.
/// - Registers `HKObserverQuery` + `enableBackgroundDelivery` natively in Swift.
/// - Reads deltas via `HKAnchoredObjectQuery` persisting anchors in `DurableSyncQueue`.
/// - Performs zero HealthKit writes, saves, updates, or deletions.
public final class HealthKitBridge: @unchecked Sendable {
    private let store = HKHealthStore()

    public init() {}

    public func isAvailable() -> Bool {
        HKHealthStore.isHealthDataAvailable()
    }

    /// Requests strictly read-only HealthKit authorization (`toShare: []`).
    public func requestReadOnlyAuthorization(readTypes: Set<HKObjectType>) async throws {
        try await store.requestAuthorization(toShare: [], read: readTypes)
    }

    public func startObserving(
        sampleType: HKSampleType,
        onUpdate: @escaping @Sendable () -> Void
    ) async throws {
        try await store.enableBackgroundDelivery(for: sampleType, frequency: .immediate)
        let query = HKObserverQuery(sampleType: sampleType, predicate: nil) { _, completionHandler, error in
            if error == nil {
                onUpdate()
            }
            completionHandler()
        }
        store.execute(query)
    }

    public func readAnchoredWorkouts(
        queue: DurableSyncQueue,
        anchorKey: String = "hk_anchor_workouts"
    ) async throws -> (added: [HKWorkout], deletedUUIDs: [UUID]) {
        let existingAnchor: HKQueryAnchor?
        if let blob = try queue.loadBlob(key: anchorKey) {
            existingAnchor = try? NSKeyedUnarchiver.unarchivedObject(ofClass: HKQueryAnchor.self, from: blob)
        } else {
            existingAnchor = nil
        }

        let (workouts, deleted, anchorData): ([HKWorkout], [UUID], Data?) = try await withCheckedThrowingContinuation { cont in
            let query = HKAnchoredObjectQuery(
                type: HKObjectType.workoutType(),
                predicate: nil,
                anchor: existingAnchor,
                limit: HKObjectQueryNoLimit
            ) { _, samples, deletedObjects, newAnchor, error in
                if let error {
                    cont.resume(throwing: error)
                    return
                }
                let data = newAnchor.flatMap {
                    try? NSKeyedArchiver.archivedData(withRootObject: $0, requiringSecureCoding: true)
                }
                let workouts = (samples as? [HKWorkout]) ?? []
                let deleted = (deletedObjects ?? []).map(\.uuid)
                cont.resume(returning: (workouts, deleted, data))
            }
            store.execute(query)
        }
        if let anchorData {
            try queue.saveBlob(key: anchorKey, data: anchorData)
        }
        return (workouts, deleted)
    }

    /// Read-only lookup for an existing `HKWorkout` by UUID.
    public func fetchWorkout(uuid: UUID) async throws -> HKWorkout? {
        let predicate = HKQuery.predicateForObject(with: uuid)
        return try await withCheckedThrowingContinuation { cont in
            let q = HKSampleQuery(
                sampleType: HKObjectType.workoutType(),
                predicate: predicate,
                limit: 1,
                sortDescriptors: nil
            ) { _, samples, error in
                if let error {
                    cont.resume(throwing: error)
                } else {
                    cont.resume(returning: samples?.first as? HKWorkout)
                }
            }
            store.execute(q)
        }
    }

    /// Read-only query for legacy mirrored objects tagged with `HKMetadataKeySyncIdentifier`.
    public func findMirroredObjectInfos(
        syncIdentifier: String,
        sampleType: HKSampleType
    ) async throws -> [(uuid: UUID, syncVersion: Int?)] {
        let predicate = HKQuery.predicateForObjects(
            withMetadataKey: HKMetadataKeySyncIdentifier,
            allowedValues: [syncIdentifier]
        )
        return try await withCheckedThrowingContinuation { cont in
            let q = HKSampleQuery(
                sampleType: sampleType,
                predicate: predicate,
                limit: HKObjectQueryNoLimit,
                sortDescriptors: nil
            ) { _, samples, error in
                if let error {
                    cont.resume(throwing: error)
                    return
                }
                let matched = (samples ?? []).map { sample in
                    let ver = (sample.metadata?[HKMetadataKeySyncVersion] as? NSNumber)?.intValue
                    return (uuid: sample.uuid, syncVersion: ver)
                }
                cont.resume(returning: matched)
            }
            store.execute(q)
        }
    }

    public func findMirroredObjects(
        syncIdentifier: String,
        syncVersion: Int? = nil,
        sampleType: HKSampleType
    ) async throws -> [UUID] {
        let infos = try await findMirroredObjectInfos(syncIdentifier: syncIdentifier, sampleType: sampleType)
        return infos.compactMap { info in
            if let expectedVer = syncVersion, info.syncVersion != expectedVer {
                return nil
            }
            return info.uuid
        }
    }
}
#endif
