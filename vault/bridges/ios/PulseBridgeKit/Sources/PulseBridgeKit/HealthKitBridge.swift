import Foundation
#if canImport(HealthKit)
import HealthKit
import CoreLocation
#endif

/// Hearth Fit compatibility mapping ensuring Fitbit/Health Connect strength subtypes map to the exact
/// `HKWorkoutActivityType` cases that Hearth Fit's `AppleHealthClient.swift` reads and links by `HKWorkout.uuid`.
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
/// Result of materializing a mirrored workout into HealthKit, preserving every
/// created HealthKit UUID (`workout`, `distance`, `active_energy`) for durable tracking and retraction (H6).
public struct MaterializedWorkoutResult: @unchecked Sendable {
    public let workout: HKWorkout
    public let distanceSampleUUID: UUID?
    public let activeEnergySampleUUID: UUID?
}

/// Native Swift HealthKit observer, anchored delta reader, and atomic workout/route materializer (H6).
/// - Registers `HKObserverQuery` + `enableBackgroundDelivery` natively in Swift.
/// - Reads deltas via `HKAnchoredObjectQuery` persisting anchors in `DurableSyncQueue`.
/// - Calls `HKWorkoutBuilder.addMetadata(...)` BEFORE `finishWorkout()` so `HKMetadataKeySyncIdentifier` is atomic.
/// - Attaches Stage-2 GPS routes via an independent `HKWorkoutRouteBuilder` attached to the EXISTING parent `HKWorkout`
///   so `HKWorkout.uuid` never changes and Hearth Fit private review links remain intact.
public final class HealthKitBridge: @unchecked Sendable {
    private let store = HKHealthStore()

    public init() {}

    public func isAvailable() -> Bool {
        HKHealthStore.isHealthDataAvailable()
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

    public func materializeWorkout(
        activityType: HKWorkoutActivityType,
        isIndoor: Bool,
        start: Date,
        end: Date,
        activeCaloriesKcal: Double?,
        distanceMeters: Double?,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> MaterializedWorkoutResult {
        let config = HKWorkoutConfiguration()
        config.activityType = activityType
        config.locationType = isIndoor ? .indoor : .outdoor

        let builder = HKWorkoutBuilder(healthStore: store, configuration: config, device: nil)
        try await builder.beginCollection(at: start)

        var samples: [HKSample] = []
        var activeEnergyUUID: UUID?
        var distanceUUID: UUID?
        if let kcal = activeCaloriesKcal,
           let energyType = HKQuantityType.quantityType(forIdentifier: .activeEnergyBurned)
        {
            let sample = HKQuantitySample(
                type: energyType,
                quantity: HKQuantity(unit: .kilocalorie(), doubleValue: kcal),
                start: start,
                end: end
            )
            activeEnergyUUID = sample.uuid
            samples.append(sample)
        }
        if let dist = distanceMeters,
           let distType = HKQuantityType.quantityType(forIdentifier: .distanceWalkingRunning)
        {
            let sample = HKQuantitySample(
                type: distType,
                quantity: HKQuantity(unit: .meter(), doubleValue: dist),
                start: start,
                end: end
            )
            distanceUUID = sample.uuid
            samples.append(sample)
        }
        if !samples.isEmpty {
            try await builder.addSamples(samples)
        }

        try await builder.endCollection(at: end)
        // CRITICAL: Call addMetadata BEFORE finishWorkout() so HKMetadataKeySyncIdentifier is atomically persisted!
        try await builder.addMetadata([
            HKMetadataKeySyncIdentifier: syncIdentifier,
            HKMetadataKeySyncVersion: syncVersion,
            HKMetadataKeyIndoorWorkout: isIndoor,
        ])
        guard let workout = try await builder.finishWorkout() else {
            throw NSError(domain: "PulseBridgeKit", code: 1, userInfo: [NSLocalizedDescriptionKey: "finishWorkout returned nil"])
        }
        return MaterializedWorkoutResult(
            workout: workout,
            distanceSampleUUID: distanceUUID,
            activeEnergySampleUUID: activeEnergyUUID
        )
    }

    /// Writes a standalone mirrored interval quantity sample (steps, distance, active energy, heart rate)
    /// with atomic sync metadata and returns its persisted HealthKit UUID (H6).
    public func materializeQuantitySample(
        quantityType: HKQuantityType,
        quantity: HKQuantity,
        start: Date,
        end: Date,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> UUID {
        let sample = HKQuantitySample(
            type: quantityType,
            quantity: quantity,
            start: start,
            end: end,
            metadata: [
                HKMetadataKeySyncIdentifier: syncIdentifier,
                HKMetadataKeySyncVersion: syncVersion,
            ]
        )
        try await store.save(sample)
        return sample.uuid
    }

    /// Fetches an existing mirrored parent `HKWorkout` by UUID so Stage-2 GPS routes attach without replacing it.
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

    public func attachRoutePreservingParentUUID(
        parentWorkout: HKWorkout,
        locations: [CLLocation],
        routeSyncIdentifier: String,
        routeRevision: Int
    ) async throws -> UUID {
        let routeBuilder = HKWorkoutRouteBuilder(healthStore: store, device: nil)
        if !locations.isEmpty {
            try await routeBuilder.insertRouteData(locations)
        }
        let metadata: [String: Any] = [
            HKMetadataKeySyncIdentifier: routeSyncIdentifier,
            HKMetadataKeySyncVersion: routeRevision,
            HKMetadataKeyExternalUUID: parentWorkout.uuid.uuidString,
        ]
        let route = try await routeBuilder.finishRoute(with: parentWorkout, metadata: metadata)
        return route.uuid
    }

    /// Deletes the mirrored HealthKit object by UUID and confirms either deletion or established absence (H6).
    @discardableResult
    public func deleteMirroredObject(hkUUID: UUID, sampleType: HKSampleType) async throws -> Int {
        let predicate = HKQuery.predicateForObject(with: hkUUID)
        let deletedCount = try await store.deleteObjects(of: sampleType, predicate: predicate)
        if deletedCount > 0 {
            return deletedCount
        }
        // Confirm the object is genuinely absent rather than still present due to unauthorized delete.
        let stillExists: Bool = try await withCheckedThrowingContinuation { cont in
            let q = HKSampleQuery(
                sampleType: sampleType,
                predicate: predicate,
                limit: 1,
                sortDescriptors: nil
            ) { _, samples, error in
                if let error {
                    cont.resume(throwing: error)
                } else {
                    cont.resume(returning: !(samples ?? []).isEmpty)
                }
            }
            store.execute(q)
        }
        if stillExists {
            throw NSError(
                domain: "PulseBridgeKit",
                code: 2,
                userInfo: [NSLocalizedDescriptionKey: "HealthKit object \(hkUUID) remained present after deleteObjects"]
            )
        }
        return 0
    }

    /// Queries HealthKit for all mirrored objects tagged with `HKMetadataKeySyncIdentifier`,
    /// returning both UUID and stored `HKMetadataKeySyncVersion` so replacements advance strictly
    /// beyond legacy sync versions and interrupted writes can be unambiguously distinguished (H6-A).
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

    /// Deletes EVERY HealthKit sample matching `HKMetadataKeySyncIdentifier` (optionally excluding `keepUUID`)
    /// and verifies zero unwanted samples remain (H6).
    public func deleteMirroredObjects(
        syncIdentifier: String,
        sampleType: HKSampleType,
        excludingUUID: UUID? = nil
    ) async throws {
        let uuids = try await findMirroredObjects(syncIdentifier: syncIdentifier, sampleType: sampleType)
        for u in uuids where u != excludingUUID {
            try await deleteMirroredObject(hkUUID: u, sampleType: sampleType)
        }
    }
}
#endif
