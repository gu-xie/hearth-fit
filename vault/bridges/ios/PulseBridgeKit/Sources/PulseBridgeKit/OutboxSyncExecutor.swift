import Foundation
#if canImport(HealthKit) && os(iOS)
import CoreLocation
import HealthKit
#endif

/// Platform-neutral GPS point passed into `HealthKitSyncStore` for Stage-2 route attachment.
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

/// Platform-neutral workout materialization result preserving every component UUID.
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

/// Abstraction over HealthKit operations used by `OutboxSyncExecutor` so the EXACT production
/// synchronization, journaling, crash-recovery, and retraction logic runs under deterministic unit tests (H6).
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
/// Production HealthKit adapter bridging `HealthKitBridge` to `HealthKitSyncStore`.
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
        let res = try await bridge.materializeWorkout(
            activityType: .other,
            isIndoor: false,
            start: start,
            end: end,
            activeCaloriesKcal: activeCaloriesKcal,
            distanceMeters: distanceMeters,
            syncIdentifier: syncIdentifier,
            syncVersion: syncVersion
        )
        return WorkoutMaterializationUUIDs(
            workoutUUID: res.workout.uuid,
            distanceUUID: res.distanceSampleUUID,
            activeEnergyUUID: res.activeEnergySampleUUID
        )
    }

    public func attachRoute(
        parentWorkoutUUID: UUID,
        locations: [RouteLocationPoint],
        routeSyncIdentifier: String,
        routeRevision: Int
    ) async throws -> UUID {
        guard let parentWorkout = try await bridge.fetchWorkout(uuid: parentWorkoutUUID) else {
            throw NSError(
                domain: "PulseBridgeKit",
                code: 3,
                userInfo: [NSLocalizedDescriptionKey: "Parent HKWorkout \(parentWorkoutUUID) not found"]
            )
        }
        let clLocations = locations.map { pt in
            CLLocation(
                coordinate: CLLocationCoordinate2D(latitude: pt.latitude, longitude: pt.longitude),
                altitude: pt.altitudeMeters,
                horizontalAccuracy: 5.0,
                verticalAccuracy: 5.0,
                timestamp: parentWorkout.startDate.addingTimeInterval(pt.offsetSec)
            )
        }
        return try await bridge.attachRoutePreservingParentUUID(
            parentWorkout: parentWorkout,
            locations: clLocations,
            routeSyncIdentifier: routeSyncIdentifier,
            routeRevision: routeRevision
        )
    }

    public func materializeInterval(
        componentKind: String,
        value: Double,
        start: Date,
        end: Date,
        syncIdentifier: String,
        syncVersion: Int
    ) async throws -> UUID {
        let spec: (HKQuantityTypeIdentifier, HKUnit)? = {
            switch componentKind {
            case "steps": return (.stepCount, .count())
            case "distance": return (.distanceWalkingRunning, .meter())
            case "active_energy": return (.activeEnergyBurned, .kilocalorie())
            case "heart_rate": return (.heartRate, HKUnit.count().unitDivided(by: .minute()))
            default: return nil
            }
        }()
        guard let (id, unit) = spec,
              let qType = HKQuantityType.quantityType(forIdentifier: id)
        else {
            throw NSError(
                domain: "PulseBridgeKit",
                code: 4,
                userInfo: [NSLocalizedDescriptionKey: "Unsupported interval component kind: \(componentKind)"]
            )
        }
        return try await bridge.materializeQuantitySample(
            quantityType: qType,
            quantity: HKQuantity(unit: unit, doubleValue: value),
            start: start,
            end: end,
            syncIdentifier: syncIdentifier,
            syncVersion: syncVersion
        )
    }

    public func deleteObject(uuid: UUID, componentKind: String) async throws {
        guard let sampleType = Self.sampleType(for: componentKind) else {
            throw NSError(
                domain: "PulseBridgeKit",
                code: 5,
                userInfo: [NSLocalizedDescriptionKey: "Unsupported component kind: \(componentKind)"]
            )
        }
        try await bridge.deleteMirroredObject(hkUUID: uuid, sampleType: sampleType)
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
        guard let sampleType = Self.sampleType(for: componentKind) else {
            throw NSError(
                domain: "PulseBridgeKit",
                code: 5,
                userInfo: [NSLocalizedDescriptionKey: "Unsupported component kind: \(componentKind)"]
            )
        }
        try await bridge.deleteMirroredObjects(
            syncIdentifier: syncIdentifier,
            sampleType: sampleType,
            excludingUUID: excludingUUID
        )
    }
}
#endif

/// Crash-safe, journaled outbox operation executor shared by production `SyncHomeView` and tests (H6).
/// Guarantees:
/// - Write-ahead `pending_writes` intent BEFORE HealthKit writes and `mirror_uuid_journal` tracking
///   of EVERY created UUID until superseded cleanup succeeds.
/// - Interrupted replacement recovery by `(syncIdentifier, syncVersion)` avoiding duplicate writes.
/// - Complete retraction sweeping `mirror_components`, `mirror_uuid_journal`, Vault `destinationLocalId`,
///   AND HealthKit `HKMetadataKeySyncIdentifier` so interrupted replacement routes can NEVER survive retraction.
public enum OutboxSyncExecutor {
    public struct ExecutionResult: Sendable {
        public let acks: [AckItem]
        public let allApplied: Bool
    }

    public static func apply(
        operations: [OutboxItem],
        store: HealthKitSyncStore,
        queue: DurableSyncQueue
    ) async -> ExecutionResult {
        var acks: [AckItem] = []
        var allApplied = true
        let iso = ISO8601DateFormatter()

        for op in operations {
            do {
                if op.opKind == "retract" {
                    if op.components.isEmpty {
                        let localComps = try queue.listMirrorComponents(targetId: op.targetId)
                        var localOk = true
                        for lc in localComps {
                            guard store.supportsComponentKind(lc.componentKind),
                                  let parsedUUID = UUID(uuidString: lc.hkUUID)
                            else {
                                localOk = false
                                break
                            }
                            try await store.deleteObject(uuid: parsedUUID, componentKind: lc.componentKind)
                            try queue.deleteMirrorComponent(targetId: op.targetId, componentKind: lc.componentKind)
                            try queue.clearPendingWrite(targetId: op.targetId, componentKind: lc.componentKind)
                        }
                        if localOk {
                            acks.append(
                                AckItem(
                                    outboxSeq: op.seq,
                                    targetId: op.targetId,
                                    appliedRevision: op.desiredRevision,
                                    status: "retracted",
                                    components: []
                                )
                            )
                        } else {
                            allApplied = false
                            acks.append(failedAck(for: op))
                        }
                        continue
                    }

                    var compAcks: [ComponentAck] = []
                    var retractValid = true
                    for comp in op.components {
                        guard store.supportsComponentKind(comp.componentKind) else {
                            retractValid = false
                            break
                        }
                        let localUUID = try queue.lookupMirrorUUID(
                            targetId: op.targetId,
                            componentKind: comp.componentKind
                        )
                        let journalUUIDs = try queue.listJournalUUIDs(
                            targetId: op.targetId,
                            componentKind: comp.componentKind
                        )
                        let serverUUID = comp.destinationLocalId

                        var candidateUUIDs: [String] = []
                        for candidate in [localUUID, serverUUID].compactMap({ $0 }) + journalUUIDs {
                            if !candidateUUIDs.contains(candidate) {
                                candidateUUIDs.append(candidate)
                            }
                        }

                        for uuidStr in candidateUUIDs {
                            guard let parsedUUID = UUID(uuidString: uuidStr) else {
                                retractValid = false
                                break
                            }
                            try await store.deleteObject(uuid: parsedUUID, componentKind: comp.componentKind)
                            try queue.removeJournalUUID(
                                targetId: op.targetId,
                                componentKind: comp.componentKind,
                                hkUUID: uuidStr
                            )
                        }
                        if !retractValid { break }

                        // Sweep ANY unpersisted interrupted replacement object by HKMetadataKeySyncIdentifier!
                        try await store.deleteObjects(
                            syncIdentifier: comp.syncIdentifier,
                            componentKind: comp.componentKind,
                            excludingUUID: nil
                        )
                        try queue.deleteMirrorComponent(targetId: op.targetId, componentKind: comp.componentKind)
                        try queue.clearPendingWrite(targetId: op.targetId, componentKind: comp.componentKind)

                        compAcks.append(
                            ComponentAck(
                                componentKind: comp.componentKind,
                                syncIdentifier: comp.syncIdentifier,
                                destinationLocalId: serverUUID ?? localUUID
                            )
                        )
                    }
                    if retractValid && compAcks.count == op.components.count {
                        acks.append(
                            AckItem(
                                outboxSeq: op.seq,
                                targetId: op.targetId,
                                appliedRevision: op.desiredRevision,
                                status: "retracted",
                                components: compAcks
                            )
                        )
                    } else {
                        allApplied = false
                        acks.append(failedAck(for: op))
                    }
                } else if op.entityType == "workout",
                          let obj = op.payload.objectValue,
                          let startStr = obj["start_time"]?.stringValue,
                          let endStr = obj["end_time"]?.stringValue,
                          let start = iso.date(from: startStr),
                          let end = iso.date(from: endStr),
                          let workoutComp = op.components.first(where: { $0.componentKind == "workout" })
                {
                    var reusedAcks: [ComponentAck] = []
                    var allReused = !op.components.isEmpty
                    for comp in op.components {
                        if let existing = try queue.lookupMirrorRecord(
                            targetId: op.targetId,
                            componentKind: comp.componentKind
                        ), existing.revision >= op.desiredRevision {
                            reusedAcks.append(
                                ComponentAck(
                                    componentKind: comp.componentKind,
                                    syncIdentifier: comp.syncIdentifier,
                                    destinationLocalId: existing.hkUUID
                                )
                            )
                        } else {
                            allReused = false
                            break
                        }
                    }
                    if allReused {
                        // Repair any missing `sync:<syncIdentifier>` parent lookup blobs before returning `synced`!
                        for ackComp in reusedAcks {
                            if let hkUUID = ackComp.destinationLocalId {
                                try queue.saveBlob(key: "sync:\(ackComp.syncIdentifier)", data: Data(hkUUID.utf8))
                            }
                        }
                        acks.append(
                            AckItem(
                                outboxSeq: op.seq,
                                targetId: op.targetId,
                                appliedRevision: op.desiredRevision,
                                status: "synced",
                                components: reusedAcks
                            )
                        )
                        continue
                    }

                    for comp in op.components {
                        try queue.recordPendingWrite(
                            targetId: op.targetId,
                            componentKind: comp.componentKind,
                            syncIdentifier: comp.syncIdentifier,
                            desiredRevision: op.desiredRevision
                        )
                    }
                    let materialized = try await store.materializeWorkout(
                        start: start,
                        end: end,
                        activeCaloriesKcal: obj["active_calories_kcal"]?.doubleValue,
                        distanceMeters: obj["reported_distance_m"]?.doubleValue,
                        syncIdentifier: workoutComp.syncIdentifier,
                        syncVersion: Int(op.desiredRevision)
                    )
                    var compAcks: [ComponentAck] = []
                    var complete = true
                    for comp in op.components {
                        let resolvedUUID: UUID?
                        switch comp.componentKind {
                        case "workout": resolvedUUID = materialized.workoutUUID
                        case "distance": resolvedUUID = materialized.distanceUUID
                        case "active_energy": resolvedUUID = materialized.activeEnergyUUID
                        default: resolvedUUID = nil
                        }
                        guard let uuid = resolvedUUID else {
                            complete = false
                            break
                        }
                        let uuidStr = uuid.uuidString
                        try queue.recordJournalUUID(
                            targetId: op.targetId,
                            componentKind: comp.componentKind,
                            syncIdentifier: comp.syncIdentifier,
                            hkUUID: uuidStr,
                            revision: op.desiredRevision
                        )
                        // Atomically persist mirror + `sync:<syncIdentifier>` parent mapping + clear pending write!
                        try queue.saveMirrorComponentWithSyncMapping(
                            targetId: op.targetId,
                            componentKind: comp.componentKind,
                            syncIdentifier: comp.syncIdentifier,
                            hkUUID: uuidStr,
                            revision: op.desiredRevision
                        )
                        compAcks.append(
                            ComponentAck(
                                componentKind: comp.componentKind,
                                syncIdentifier: comp.syncIdentifier,
                                destinationLocalId: uuidStr
                            )
                        )
                    }
                    if complete && compAcks.count == op.components.count {
                        acks.append(
                            AckItem(
                                outboxSeq: op.seq,
                                targetId: op.targetId,
                                appliedRevision: op.desiredRevision,
                                status: "synced",
                                components: compAcks
                            )
                        )
                    } else {
                        allApplied = false
                        acks.append(failedAck(for: op))
                    }
                } else if op.entityType == "route",
                          let obj = op.payload.objectValue,
                          let parentSyncId = obj["parent_workout_sync_id"]?.stringValue,
                          let routeRevDouble = obj["route_revision"]?.doubleValue,
                          let routeComp = op.components.first(where: { $0.componentKind == "route" })
                {
                    let payloadRouteRev = Int(routeRevDouble)
                    let existingRecord = try queue.lookupMirrorRecord(
                        targetId: op.targetId,
                        componentKind: routeComp.componentKind
                    )
                    let routeUUIDStr: String
                    if let existing = existingRecord, existing.revision >= op.desiredRevision {
                        routeUUIDStr = existing.hkUUID
                    } else {
                        // 1. Write-ahead intent BEFORE touching HealthKit!
                        try queue.recordPendingWrite(
                            targetId: op.targetId,
                            componentKind: routeComp.componentKind,
                            syncIdentifier: routeComp.syncIdentifier,
                            desiredRevision: op.desiredRevision
                        )

                        // 2. H6-A: Inspect ALL existing HealthKit routes for this `syncIdentifier`.
                        //    - Known superseded UUIDs (`existingRecord?.hkUUID` or `routeComp.destinationLocalId`)
                        //      can NEVER be recovered as an interrupted write of the new revision!
                        //    - Compute `nextSyncVersion` strictly greater than every known old route's
                        //      HealthKit syncVersion AND >= max(desiredRevision, payloadRouteRev),
                        //      eliminating legacy syncVersion collisions cleanly.
                        let knownOldUUIDs = Set(
                            [existingRecord?.hkUUID, routeComp.destinationLocalId].compactMap { $0 }
                        )
                        let allExistingInfos = try await store.findObjectInfos(
                            syncIdentifier: routeComp.syncIdentifier,
                            componentKind: routeComp.componentKind
                        )
                        let highestOldSyncVersion = allExistingInfos
                            .filter { knownOldUUIDs.contains($0.uuid.uuidString) }
                            .compactMap(\.syncVersion)
                            .max() ?? 0
                        let nextSyncVersion = max(
                            Int(op.desiredRevision),
                            payloadRouteRev,
                            highestOldSyncVersion + 1
                        )
                        let interruptedMatches = allExistingInfos.filter { info in
                            !knownOldUUIDs.contains(info.uuid.uuidString)
                                && (info.syncVersion ?? 0) >= nextSyncVersion
                        }

                        let routeUUID: UUID
                        if let recovered = interruptedMatches.first {
                            routeUUID = recovered.uuid
                        } else {
                            // Resolve parent HKWorkout UUID from (1) kv_state blob, (2) durable
                            // mirror_uuid_journal, or (3) unambiguous HealthKit lookup by parentSyncId,
                            // repairing the kv_state mapping so route-only ops after cursor advancement succeed!
                            var resolvedParentUUID: UUID?
                            if let parentUUIDData = try queue.loadBlob(key: "sync:\(parentSyncId)"),
                               let parentUUIDStr = String(data: parentUUIDData, encoding: .utf8)
                            {
                                resolvedParentUUID = UUID(uuidString: parentUUIDStr)
                            }
                            if resolvedParentUUID == nil,
                               let journalStr = try queue.lookupJournalUUID(
                                   syncIdentifier: parentSyncId,
                                   componentKind: "workout"
                               ),
                               let parsed = UUID(uuidString: journalStr)
                            {
                                resolvedParentUUID = parsed
                                try queue.saveBlob(key: "sync:\(parentSyncId)", data: Data(journalStr.utf8))
                            }
                            if resolvedParentUUID == nil {
                                let hkParents = try await store.findObjectInfos(
                                    syncIdentifier: parentSyncId,
                                    componentKind: "workout"
                                )
                                if hkParents.count == 1, let onlyParent = hkParents.first {
                                    resolvedParentUUID = onlyParent.uuid
                                    try queue.saveBlob(
                                        key: "sync:\(parentSyncId)",
                                        data: Data(onlyParent.uuid.uuidString.utf8)
                                    )
                                }
                            }
                            guard let parentUUID = resolvedParentUUID else {
                                allApplied = false
                                acks.append(failedAck(for: op))
                                continue
                            }
                            var locations: [RouteLocationPoint] = []
                            if case let .array(pts)? = obj["gps_points"] {
                                for pt in pts {
                                    guard let p = pt.objectValue,
                                          let lat = p["lat"]?.doubleValue,
                                          let lon = p["lon"]?.doubleValue
                                    else { continue }
                                    locations.append(
                                        RouteLocationPoint(
                                            offsetSec: p["offset_sec"]?.doubleValue ?? 0.0,
                                            latitude: lat,
                                            longitude: lon,
                                            altitudeMeters: p["alt_m"]?.doubleValue ?? 0.0
                                        )
                                    )
                                }
                            }
                            routeUUID = try await store.attachRoute(
                                parentWorkoutUUID: parentUUID,
                                locations: locations,
                                routeSyncIdentifier: routeComp.syncIdentifier,
                                routeRevision: nextSyncVersion
                            )
                        }
                        routeUUIDStr = routeUUID.uuidString

                        // 3. Journal the new replacement UUID BEFORE deleting superseded older UUIDs!
                        try queue.recordJournalUUID(
                            targetId: op.targetId,
                            componentKind: routeComp.componentKind,
                            syncIdentifier: routeComp.syncIdentifier,
                            hkUUID: routeUUIDStr,
                            revision: op.desiredRevision
                        )

                        // 4. Delete ALL superseded older routes (local, server, journaled, AND any duplicate in HealthKit).
                        var supersededUUIDs: [String] = []
                        for candidate in [existingRecord?.hkUUID, routeComp.destinationLocalId].compactMap({ $0 })
                            + (try queue.listJournalUUIDs(targetId: op.targetId, componentKind: routeComp.componentKind))
                        {
                            if candidate != routeUUIDStr && !supersededUUIDs.contains(candidate) {
                                supersededUUIDs.append(candidate)
                            }
                        }
                        for oldStr in supersededUUIDs {
                            if let oldUUID = UUID(uuidString: oldStr) {
                                try await store.deleteObject(uuid: oldUUID, componentKind: routeComp.componentKind)
                                try queue.removeJournalUUID(
                                    targetId: op.targetId,
                                    componentKind: routeComp.componentKind,
                                    hkUUID: oldStr
                                )
                            }
                        }
                        try await store.deleteObjects(
                            syncIdentifier: routeComp.syncIdentifier,
                            componentKind: routeComp.componentKind,
                            excludingUUID: routeUUID
                        )

                        // 5. Commit new active mirror UUID and clear pending write intent.
                        try queue.saveMirrorComponent(
                            targetId: op.targetId,
                            componentKind: routeComp.componentKind,
                            hkUUID: routeUUIDStr,
                            revision: op.desiredRevision
                        )
                        try queue.clearPendingWrite(targetId: op.targetId, componentKind: routeComp.componentKind)
                    }

                    acks.append(
                        AckItem(
                            outboxSeq: op.seq,
                            targetId: op.targetId,
                            appliedRevision: op.desiredRevision,
                            status: "synced",
                            components: [
                                ComponentAck(
                                    componentKind: routeComp.componentKind,
                                    syncIdentifier: routeComp.syncIdentifier,
                                    destinationLocalId: routeUUIDStr
                                )
                            ]
                        )
                    )
                } else if op.entityType == "interval",
                          let obj = op.payload.objectValue,
                          let startStr = obj["start_time"]?.stringValue,
                          let endStr = obj["end_time"]?.stringValue,
                          let start = iso.date(from: startStr),
                          let end = iso.date(from: endStr),
                          let comp = op.components.first
                {
                    let numericValue = obj["real_value"]?.doubleValue ?? obj["int_value"]?.doubleValue
                    if let existing = try queue.lookupMirrorRecord(
                        targetId: op.targetId,
                        componentKind: comp.componentKind
                    ), existing.revision >= op.desiredRevision {
                        acks.append(
                            AckItem(
                                outboxSeq: op.seq,
                                targetId: op.targetId,
                                appliedRevision: op.desiredRevision,
                                status: "synced",
                                components: [
                                    ComponentAck(
                                        componentKind: comp.componentKind,
                                        syncIdentifier: comp.syncIdentifier,
                                        destinationLocalId: existing.hkUUID
                                    )
                                ]
                            )
                        )
                    } else if let val = numericValue, store.supportsComponentKind(comp.componentKind) {
                        try queue.recordPendingWrite(
                            targetId: op.targetId,
                            componentKind: comp.componentKind,
                            syncIdentifier: comp.syncIdentifier,
                            desiredRevision: op.desiredRevision
                        )
                        let sampleUUID = try await store.materializeInterval(
                            componentKind: comp.componentKind,
                            value: val,
                            start: start,
                            end: end,
                            syncIdentifier: comp.syncIdentifier,
                            syncVersion: Int(op.desiredRevision)
                        )
                        let uuidStr = sampleUUID.uuidString
                        try queue.recordJournalUUID(
                            targetId: op.targetId,
                            componentKind: comp.componentKind,
                            syncIdentifier: comp.syncIdentifier,
                            hkUUID: uuidStr,
                            revision: op.desiredRevision
                        )
                        try queue.saveMirrorComponent(
                            targetId: op.targetId,
                            componentKind: comp.componentKind,
                            hkUUID: uuidStr,
                            revision: op.desiredRevision
                        )
                        try queue.clearPendingWrite(targetId: op.targetId, componentKind: comp.componentKind)
                        acks.append(
                            AckItem(
                                outboxSeq: op.seq,
                                targetId: op.targetId,
                                appliedRevision: op.desiredRevision,
                                status: "synced",
                                components: [
                                    ComponentAck(
                                        componentKind: comp.componentKind,
                                        syncIdentifier: comp.syncIdentifier,
                                        destinationLocalId: uuidStr
                                    )
                                ]
                            )
                        )
                    } else {
                        allApplied = false
                        acks.append(failedAck(for: op))
                    }
                } else {
                    allApplied = false
                    acks.append(failedAck(for: op))
                }
            } catch {
                allApplied = false
                acks.append(failedAck(for: op))
            }
        }

        return ExecutionResult(acks: acks, allApplied: allApplied)
    }

    private static func failedAck(for op: OutboxItem) -> AckItem {
        AckItem(
            outboxSeq: op.seq,
            targetId: op.targetId,
            appliedRevision: op.desiredRevision,
            status: "failed",
            components: []
        )
    }
}
