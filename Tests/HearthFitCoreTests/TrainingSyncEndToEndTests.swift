import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

/// Full in-memory Vault simulator implementing v2 E2EE training push/pull, idempotent batch replay,
/// offline set union, concurrent conflict creation, tombstone protection, and conflict resolution.
private actor FullInMemoryTrainingVault {
    struct StoredWorkout {
        var record: SyncedWorkoutRecord
    }

    struct StoredSet {
        var record: SyncedSetRecord
    }

    struct StoredOverride {
        var date: String
        var kind: DayPlanKind
        var deviceId: String
        var revision: Int64
    }

    struct StoredTombstone {
        var entityType: String
        var entityId: String
        var deletedRevision: Int64
        var deletedByDeviceId: String
        var preDeleteSnapshot: [String: Any] = [:]
    }

    private var currentRevision: Int64 = 0
    private var gyms: [String: SyncedGymRecord] = [:]
    private var routines: [String: SyncedRoutineRecord] = [:]
    private var workouts: [String: StoredWorkout] = [:]
    private var sets: [String: StoredSet] = [:]
    private var reviews: [String: SyncedReviewRecord] = [:]
    private var preferences: [String: SyncedPreferenceRecord] = [:]
    private var triageDecisions: [String: SyncedTriageDecisionRecord] = [:]
    private var overrides: [String: StoredOverride] = [:]
    private var tombstones: [String: StoredTombstone] = [:]
    private var conflicts: [String: VaultConflict] = [:]
    private var batches: [String: TrainingSyncPushResponse] = [:]

    var offline = false
    var failAfterApplyingNextPush = false
    private(set) var callLog: [String] = []
    private(set) var pushRequests: [FullTrainingSyncPushRequest] = []

    func setOffline(_ value: Bool) { offline = value }
    func setFailAfterApplyingNextPush(_ value: Bool) { failAfterApplyingNextPush = value }

    func seedOverride(date: String, kind: DayPlanKind, deviceId: String) {
        currentRevision += 1
        tombstones.removeValue(forKey: "day_plan_override:\(date)")
        overrides[date] = StoredOverride(date: date, kind: kind, deviceId: deviceId, revision: currentRevision)
    }

    func setCount() -> Int { sets.count }
    func workoutCount() -> Int { workouts.count }
    func gymRecords() -> [SyncedGymRecord] { Array(gyms.values) }
    func preferenceValue(scope: String, key: String) -> TrainingJSONValue? { preferences["\(scope):\(key)"]?.value }
    func workoutRecord(id: String) -> SyncedWorkoutRecord? { workouts[id]?.record }
    func triageDecisionRecord(pairKey: String) -> SyncedTriageDecisionRecord? { triageDecisions[pairKey] }
    func tombstoneCount() -> Int { tombstones.count }
    func openConflictList() -> [VaultConflict] { conflicts.values.filter { $0.status == "open" } }

    func push(_ payload: Data, deviceId: String) throws -> Data {
        callLog.append("push:\(deviceId)")
        if offline { throw ReplicaError.unavailable }
        let req = try JSONDecoder().decode(FullTrainingSyncPushRequest.self, from: payload)
        pushRequests.append(req)

        if let prior = batches[req.batchId] {
            let replay = TrainingSyncPushResponse(
                batchId: prior.batchId,
                vaultRevision: prior.vaultRevision,
                idempotentReplay: true,
                outcomes: prior.outcomes,
                conflicts: prior.conflicts
            )
            return try encodePushResponse(replay)
        }

        var outcomes: [TrainingSyncMutationOutcome] = []
        var createdConflicts: [VaultConflict] = []

        for mutation in req.mutations {
            switch mutation.op {
            case .upsertWorkout(let p):
                if let existing = workouts[p.id]?.record,
                   mutation.baseRevision < existing.revision,
                   (existing.status != p.status || existing.finishedAt != p.finishedAt) {
                    currentRevision += 1
                    let cid = "conf-wk-\(p.id)-\(currentRevision)"
                    let conflict = VaultConflict(
                        conflictId: cid,
                        entityType: "workout",
                        entityId: p.id,
                        fieldName: existing.status != p.status ? "status" : "finished_at",
                        conflictKind: "concurrent_field_edit",
                        baseRevision: mutation.baseRevision,
                        acceptedRevision: existing.revision,
                        acceptedValue: existing.status,
                        incomingValue: p.status,
                        acceptedByDeviceId: existing.sourceDeviceId ?? "unknown",
                        incomingByDeviceId: deviceId,
                        status: "open"
                    )
                    conflicts[cid] = conflict
                    createdConflicts.append(conflict)
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "workout",
                        entityId: p.id,
                        status: "conflicted",
                        entityRevision: existing.revision
                    ))
                    continue
                }
                currentRevision += 1
                let rec = SyncedWorkoutRecord(
                    id: p.id,
                    status: p.status,
                    gymId: p.gymId,
                    split: p.split,
                    minutes: p.minutes,
                    plan: p.plan,
                    startedAt: p.startedAt,
                    finishedAt: p.finishedAt,
                    preparedSet: p.preparedSet,
                    restStartedAt: p.restStartedAt,
                    restUntil: p.restUntil,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    originRecordId: p.originRecordId ?? p.id,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                workouts[p.id] = StoredWorkout(record: rec)
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "workout",
                    entityId: p.id,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .upsertSet(let p):
                guard workouts[p.workoutId] != nil else {
                    throw ReplicaError.invalid
                }
                currentRevision += 1
                let rec = SyncedSetRecord(
                    id: p.id,
                    workoutId: p.workoutId,
                    completedIndex: p.completedIndex,
                    exercise: p.exercise,
                    load: p.load,
                    reps: p.reps,
                    isWarmup: p.isWarmup,
                    repsInReserve: p.repsInReserve,
                    loggedAt: p.loggedAt,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                sets[p.id] = StoredSet(record: rec)
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "set",
                    entityId: p.id,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .upsertDayPlanOverride(let date, let kind):
                let tombKey = "day_plan_override:\(date)"
                if let tomb = tombstones[tombKey], mutation.baseRevision < tomb.deletedRevision {
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "rejected_tombstone_no_op",
                        entityRevision: tomb.deletedRevision
                    ))
                    continue
                }
                if let existing = overrides[date],
                   mutation.baseRevision < existing.revision,
                   existing.kind != kind {
                    currentRevision += 1
                    let cid = "conf-\(date)-\(currentRevision)"
                    let conflict = VaultConflict(
                        conflictId: cid,
                        entityType: "day_plan_override",
                        entityId: date,
                        fieldName: "kind",
                        conflictKind: "concurrent_field_edit",
                        baseRevision: mutation.baseRevision,
                        acceptedRevision: existing.revision,
                        acceptedValue: existing.kind.rawValue,
                        incomingValue: kind.rawValue,
                        acceptedByDeviceId: existing.deviceId,
                        incomingByDeviceId: deviceId,
                        status: "open"
                    )
                    conflicts[cid] = conflict
                    createdConflicts.append(conflict)
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "conflicted",
                        entityRevision: existing.revision
                    ))
                    continue
                }
                currentRevision += 1
                tombstones.removeValue(forKey: tombKey)
                overrides[date] = StoredOverride(date: date, kind: kind, deviceId: deviceId, revision: currentRevision)
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "day_plan_override",
                    entityId: date,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .deleteDayPlanOverride(let date):
                let tombKey = "day_plan_override:\(date)"
                if overrides.removeValue(forKey: date) == nil {
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "day_plan_override",
                        entityId: date,
                        status: "already_deleted",
                        entityRevision: tombstones[tombKey]?.deletedRevision
                    ))
                    continue
                }
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "day_plan_override",
                    entityId: date,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "day_plan_override",
                    entityId: date,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .upsertGym(let p):
                currentRevision += 1
                gyms[p.id] = SyncedGymRecord(
                    id: p.id,
                    name: p.name,
                    unit: p.unit,
                    equipment: p.equipment,
                    barRange: p.barRange,
                    dumbbellRange: p.dumbbellRange,
                    singleDumbbell: p.singleDumbbell,
                    barPlates: p.barPlates,
                    barPlatePairs: p.barPlatePairs,
                    usePlateIncrements: p.usePlateIncrements,
                    customRanges: p.customRanges,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "gym",
                    entityId: p.id,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .deleteGym(let id):
                let tombKey = "gym:\(id)"
                gyms.removeValue(forKey: id)
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "gym",
                    entityId: id,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "gym",
                    entityId: id,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .upsertRoutine(let p):
                currentRevision += 1
                routines[p.id] = SyncedRoutineRecord(
                    id: p.id,
                    name: p.name,
                    split: p.split,
                    minutes: p.minutes,
                    unit: p.unit,
                    sourceGymName: p.sourceGymName,
                    defaultMode: p.defaultMode,
                    lifts: p.lifts,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "routine",
                    entityId: p.id,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .deleteRoutine(let id):
                let tombKey = "routine:\(id)"
                routines.removeValue(forKey: id)
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "routine",
                    entityId: id,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "routine",
                    entityId: id,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .deleteWorkout(let id):
                let tombKey = "workout:\(id)"
                workouts.removeValue(forKey: id)
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "workout",
                    entityId: id,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                for (setID, stored) in sets where stored.record.workoutId == id {
                    sets.removeValue(forKey: setID)
                    tombstones["set:\(setID)"] = StoredTombstone(
                        entityType: "set",
                        entityId: setID,
                        deletedRevision: currentRevision,
                        deletedByDeviceId: deviceId
                    )
                }
                for (revID, stored) in reviews where stored.trainingWorkoutId == id {
                    reviews.removeValue(forKey: revID)
                    tombstones["review:\(revID)"] = StoredTombstone(
                        entityType: "review",
                        entityId: revID,
                        deletedRevision: currentRevision,
                        deletedByDeviceId: deviceId,
                        preDeleteSnapshot: ["training_workout_id": id]
                    )
                }
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "workout",
                    entityId: id,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .deleteSet(let id):
                let tombKey = "set:\(id)"
                sets.removeValue(forKey: id)
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "set",
                    entityId: id,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "set",
                    entityId: id,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .upsertReview(let p):
                currentRevision += 1
                reviews[p.reviewId] = SyncedReviewRecord(
                    reviewId: p.reviewId,
                    targetKind: p.targetKind,
                    trainingWorkoutId: p.trainingWorkoutId,
                    split: p.split,
                    customMuscles: p.customMuscles,
                    effort: p.effort,
                    feelings: p.feelings,
                    notes: p.notes,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "review",
                    entityId: p.reviewId,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .deleteReview(let reviewId):
                let tombKey = "review:\(reviewId)"
                let priorWorkoutId = reviews.removeValue(forKey: reviewId)?.trainingWorkoutId
                currentRevision += 1
                var snap: [String: Any] = [:]
                if let priorWorkoutId {
                    snap["training_workout_id"] = priorWorkoutId
                }
                tombstones[tombKey] = StoredTombstone(
                    entityType: "review",
                    entityId: reviewId,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId,
                    preDeleteSnapshot: snap
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "review",
                    entityId: reviewId,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .upsertPreference(let p):
                let eid = "\(p.scope):\(p.prefKey)"
                let tombKey = "preference:\(eid)"
                if let tomb = tombstones[tombKey], mutation.baseRevision < tomb.deletedRevision {
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "preference",
                        entityId: eid,
                        status: "rejected_tombstone_no_op",
                        entityRevision: tomb.deletedRevision
                    ))
                    continue
                }
                tombstones.removeValue(forKey: tombKey)
                currentRevision += 1
                preferences[eid] = SyncedPreferenceRecord(
                    scope: p.scope,
                    prefKey: p.prefKey,
                    value: p.value,
                    sourcePlatform: "ios",
                    sourceDeviceId: deviceId,
                    revision: currentRevision,
                    updatedAt: req.clientSentAt
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "preference",
                    entityId: eid,
                    status: "applied",
                    entityRevision: currentRevision
                ))

            case .deletePreference(let scope, let prefKey):
                let eid = "\(scope):\(prefKey)"
                let tombKey = "preference:\(eid)"
                preferences.removeValue(forKey: eid)
                currentRevision += 1
                tombstones[tombKey] = StoredTombstone(
                    entityType: "preference",
                    entityId: eid,
                    deletedRevision: currentRevision,
                    deletedByDeviceId: deviceId
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "preference",
                    entityId: eid,
                    status: "deleted",
                    entityRevision: currentRevision
                ))

            case .triageDecision(let p):
                let pairKey = "\(p.iosWorkoutId)::\(p.androidWorkoutId)"
                if let existing = triageDecisions[pairKey],
                   mutation.baseRevision < existing.vaultRevision,
                   existing.decision != p.decision {
                    currentRevision += 1
                    let cid = "conf-triage-\(currentRevision)"
                    let conflict = VaultConflict(
                        conflictId: cid,
                        entityType: "triage_decision",
                        entityId: pairKey,
                        fieldName: "decision",
                        conflictKind: "concurrent_field_edit",
                        baseRevision: mutation.baseRevision,
                        acceptedRevision: existing.vaultRevision,
                        acceptedValue: existing.decision,
                        incomingValue: p.decision,
                        acceptedByDeviceId: existing.decidedByDeviceId ?? "unknown",
                        incomingByDeviceId: deviceId,
                        status: "open"
                    )
                    conflicts[cid] = conflict
                    createdConflicts.append(conflict)
                    outcomes.append(TrainingSyncMutationOutcome(
                        mutationId: mutation.mutationId,
                        entityType: "triage_decision",
                        entityId: pairKey,
                        status: "conflicted",
                        entityRevision: existing.vaultRevision
                    ))
                    continue
                }
                currentRevision += 1
                triageDecisions[pairKey] = SyncedTriageDecisionRecord(
                    pairKey: pairKey,
                    iosWorkoutId: p.iosWorkoutId,
                    androidWorkoutId: p.androidWorkoutId,
                    decision: p.decision,
                    vaultRevision: currentRevision,
                    decidedByDeviceId: deviceId,
                    updatedAt: req.clientSentAt ?? "2026-06-15T12:00:00Z"
                )
                outcomes.append(TrainingSyncMutationOutcome(
                    mutationId: mutation.mutationId,
                    entityType: "triage_decision",
                    entityId: pairKey,
                    status: "applied",
                    entityRevision: currentRevision
                ))
            }
        }

        let response = TrainingSyncPushResponse(
            batchId: req.batchId,
            vaultRevision: currentRevision,
            idempotentReplay: false,
            outcomes: outcomes,
            conflicts: createdConflicts
        )
        batches[req.batchId] = response

        if failAfterApplyingNextPush {
            failAfterApplyingNextPush = false
            throw ReplicaError.unavailable
        }

        return try encodePushResponse(response)
    }

    func pull(sinceRevision: Int64, deviceId: String) throws -> Data {
        callLog.append("pull:\(deviceId):\(sinceRevision)")
        if offline { throw ReplicaError.unavailable }
        guard sinceRevision >= 0, sinceRevision <= currentRevision else {
            throw ReplicaError.invalid
        }

        let workoutsJSON: [[String: Any]] = try workouts.values
            .filter { $0.record.revision > sinceRevision }
            .sorted { $0.record.revision < $1.record.revision }
            .map { try toJSONObject($0.record) }

        let setsJSON: [[String: Any]] = try sets.values
            .filter { $0.record.revision > sinceRevision }
            .sorted { $0.record.revision < $1.record.revision }
            .map { try toJSONObject($0.record) }

        let overridesJSON: [[String: Any]] = overrides.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map {
                [
                    "date": $0.date,
                    "kind": $0.kind.rawValue,
                    "source_platform": "ios",
                    "source_device_id": $0.deviceId,
                    "revision": $0.revision,
                    "updated_at": "2026-06-15T12:00:00Z"
                ]
            }

        let gymsJSON: [[String: Any]] = try gyms.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map { try toJSONObject($0) }

        let routinesJSON: [[String: Any]] = try routines.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map { try toJSONObject($0) }

        let reviewsJSON: [[String: Any]] = try reviews.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map { try toJSONObject($0) }

        let preferencesJSON: [[String: Any]] = try preferences.values
            .filter { $0.revision > sinceRevision }
            .sorted { $0.revision < $1.revision }
            .map { try toJSONObject($0) }

        let triageJSON: [[String: Any]] = try triageDecisions.values
            .filter { $0.vaultRevision > sinceRevision }
            .sorted { $0.vaultRevision < $1.vaultRevision }
            .map { try toJSONObject($0) }

        let tombstonesJSON: [[String: Any]] = tombstones.values
            .filter { $0.deletedRevision > sinceRevision }
            .sorted { $0.deletedRevision < $1.deletedRevision }
            .map {
                [
                    "entity_type": $0.entityType,
                    "entity_id": $0.entityId,
                    "deleted_revision": $0.deletedRevision,
                    "deleted_by_device_id": $0.deletedByDeviceId,
                    "pre_delete_snapshot": $0.preDeleteSnapshot,
                    "deleted_at": "2026-06-15T12:05:00Z"
                ]
            }

        let openConflictsJSON: [[String: Any]] = conflicts.values
            .filter { $0.status == "open" }
            .map(conflictToJSONObject)

        let payload: [String: Any] = [
            "current_revision": currentRevision,
            "since_revision": sinceRevision,
            "workouts": workoutsJSON,
            "sets": setsJSON,
            "routines": routinesJSON,
            "gyms": gymsJSON,
            "preferences": preferencesJSON,
            "reviews": reviewsJSON,
            "triage_decisions": triageJSON,
            "day_plan_overrides": overridesJSON,
            "tombstones": tombstonesJSON,
            "open_conflicts": openConflictsJSON,
            "resolved_conflicts": []
        ]
        return try JSONSerialization.data(withJSONObject: payload, options: .sortedKeys)
    }

    func listOpenConflictsJSON() throws -> Data {
        let open = conflicts.values.filter { $0.status == "open" }.map(conflictToJSONObject)
        let body: [String: Any] = [
            "current_revision": currentRevision,
            "open_count": open.count,
            "conflicts": open
        ]
        return try JSONSerialization.data(withJSONObject: body, options: .sortedKeys)
    }

    func resolveConflictJSON(conflictId: String, choice: String) throws -> Data {
        guard let existing = conflicts[conflictId], existing.status == "open" else {
            throw ReplicaError.invalid
        }
        currentRevision += 1
        let resolvedStatus = "resolved_\(choice)"
        let resolved = VaultConflict(
            conflictId: existing.conflictId,
            entityType: existing.entityType,
            entityId: existing.entityId,
            fieldName: existing.fieldName,
            conflictKind: existing.conflictKind,
            baseRevision: existing.baseRevision,
            acceptedRevision: existing.acceptedRevision,
            acceptedValue: existing.acceptedValue,
            incomingValue: existing.incomingValue,
            acceptedByDeviceId: existing.acceptedByDeviceId,
            incomingByDeviceId: existing.incomingByDeviceId,
            status: resolvedStatus
        )
        conflicts[conflictId] = resolved

        if existing.entityType == "day_plan_override" {
            let winningRaw = (choice == "apply_incoming") ? existing.incomingValue : existing.acceptedValue
            if let winningKind = DayPlanKind(rawValue: winningRaw) {
                overrides[existing.entityId] = StoredOverride(
                    date: existing.entityId,
                    kind: winningKind,
                    deviceId: "resolved",
                    revision: currentRevision
                )
            }
        }

        let body: [String: Any] = [
            "ok": true,
            "vault_revision": currentRevision,
            "conflict": conflictToJSONObject(resolved)
        ]
        return try JSONSerialization.data(withJSONObject: body, options: .sortedKeys)
    }

    private func toJSONObject<T: Encodable>(_ value: T) throws -> [String: Any] {
        let data = try JSONEncoder().encode(value)
        return (try JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    private func encodePushResponse(_ response: TrainingSyncPushResponse) throws -> Data {
        let outcomesJSON: [[String: Any]] = response.outcomes.map { o in
            var dict: [String: Any] = [
                "mutation_id": o.mutationId,
                "entity_type": o.entityType,
                "entity_id": o.entityId,
                "status": o.status
            ]
            if let rev = o.entityRevision { dict["entity_revision"] = rev }
            return dict
        }
        let body: [String: Any] = [
            "batch_id": response.batchId,
            "vault_revision": response.vaultRevision,
            "idempotent_replay": response.idempotentReplay,
            "outcomes": outcomesJSON,
            "conflicts": response.conflicts.map(conflictToJSONObject)
        ]
        return try JSONSerialization.data(withJSONObject: body, options: .sortedKeys)
    }

    private func conflictToJSONObject(_ c: VaultConflict) -> [String: Any] {
        [
            "conflict_id": c.conflictId,
            "entity_type": c.entityType,
            "entity_id": c.entityId,
            "field_name": c.fieldName,
            "conflict_kind": c.conflictKind,
            "base_revision": c.baseRevision,
            "accepted_revision": c.acceptedRevision,
            "accepted_value": c.acceptedValue,
            "incoming_value": c.incomingValue,
            "accepted_by_device_id": c.acceptedByDeviceId,
            "incoming_by_device_id": c.incomingByDeviceId,
            "status": c.status
        ]
    }
}

private struct DeviceScopedVaultTransport: TrainingSyncVault {
    let vault: FullInMemoryTrainingVault
    let deviceId: String

    func trainingPush(_ payload: Data) async throws -> Data {
        try await vault.push(payload, deviceId: deviceId)
    }

    func trainingPull(sinceRevision: Int64) async throws -> Data {
        try await vault.pull(sinceRevision: sinceRevision, deviceId: deviceId)
    }
}

private final class TestReachabilityMonitor: ReplicaPathMonitoring, @unchecked Sendable {
    private let lock = NSLock()
    private var handler: (@Sendable (ReplicaNetworkReachability) -> Void)?
    private(set) var startCount = 0
    private(set) var stopCount = 0

    func start(onUpdate: @escaping @Sendable (ReplicaNetworkReachability) -> Void) {
        lock.lock()
        startCount += 1
        handler = onUpdate
        lock.unlock()
    }

    func stop() {
        lock.lock()
        stopCount += 1
        handler = nil
        lock.unlock()
    }

    func emit(_ state: ReplicaNetworkReachability) {
        lock.lock()
        let current = handler
        lock.unlock()
        current?(state)
    }
}

@MainActor
struct TrainingSyncEndToEndTests {
    private static func fixedDate(year: Int = 2026, month: Int = 6, day: Int = 15, hour: Int = 9) -> Date {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone.current
        return calendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour))!
    }

    private func makeIsolatedPaths() -> (logFile: LocalLog, queueStore: TrainingSyncQueueStore) {
        let base = FileManager.default.temporaryDirectory
            .appendingPathComponent("training-sync-e2e-\(UUID().uuidString)")
        let logURL = base.appendingPathExtension("json")
        let queueURL = base.appendingPathExtension("queue.json")
        return (LocalLog(url: logURL), TrainingSyncQueueStore(url: queueURL))
    }

    private func makeConfiguredStore(file: LocalLog, clock: @escaping () -> Date) -> WorkoutStore {
        let store = WorkoutStore(file: file, now: clock)
        if store.log.gym == nil {
            var setup = TrainingSetup(log: store.log)
            setup.days = 3
            setup.goal = .balanced
            setup.minutes = 45
            setup.gym = Gym(name: "Home Gym", equipment: Set(Equipment.allCases), unit: .lb)
            _ = store.finishSetup(setup)
        }
        return store
    }

    @Test("Launch, foreground, local commit, and reconnect wiring trigger coalesced sync (and unpaired is zero-network)")
    func launchForegroundAndReconnectLifecycleWiring() async throws {
        let today = Self.fixedDate()
        let paths = makeIsolatedPaths()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let monitor = TestReachabilityMonitor()

        // 1. Unpaired controller makes zero network calls and starts zero monitors.
        let unpaired = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            credentials: nil,
            queueStore: paths.queueStore,
            pathMonitor: monitor
        )
        #expect(!unpaired.isConfigured)
        unpaired.handleScenePhaseActive()
        #expect(await unpaired.syncNow(trigger: .launch) == false)
        #expect(monitor.startCount == 0)

        // 2. Paired controller runs launch + foreground + reconnect sync passes cleanly.
        let vault = FullInMemoryTrainingVault()
        let transport = DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-18-pro")
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: transport,
            queueStore: paths.queueStore,
            pathMonitor: monitor,
            now: { today },
            localChangeDebounceNanoseconds: 0
        )
        #expect(controller.isConfigured)

        // Launch sync
        #expect(await controller.syncNow(trigger: .launch))
        #expect(controller.syncPassCount == 1)
        #expect(controller.lastTrigger == .launch)

        // Foreground active starts reachability monitor and triggers foreground sync
        controller.handleScenePhaseActive()
        await controller.waitForInFlightSync()
        #expect(monitor.startCount == 1)
        #expect(controller.syncPassCount == 2)
        #expect(controller.lastTrigger == .foreground)

        // Offline -> online transition triggers reconnect flush
        monitor.emit(.unsatisfied)
        monitor.emit(.satisfied)
        for _ in 0..<20 where controller.syncPassCount < 3 {
            await Task.yield()
            await controller.waitForInFlightSync()
        }
        #expect(controller.syncPassCount == 3)
        #expect(controller.lastTrigger == .reconnect)

        controller.stop()
        #expect(monitor.stopCount == 1)
    }

    @Test("Offline sets + override survive simulated force-kill mid-change and mid-push retry with zero duplicates")
    func diskQueueSurvivesForceKillAndMidPushRetryWithZeroDuplicates() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()

        // Step 1: Go offline on Phone A, start workout, log 2 sets, finish, and set Cardio override.
        await vault.setOffline(true)
        var loggedWorkoutID: UUID
        var loggedSetIDs: [UUID]
        let persistedMutationIDsBeforeKill: [String]
        do {
            let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
            let healthA = HealthV5Store()
            let controllerA = TrainingSyncController(
                store: storeA,
                healthV5: healthA,
                vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
                queueStore: pathsA.queueStore,
                now: { today },
                localChangeDebounceNanoseconds: 5_000_000_000
            )

            // Start a workout and log 2 sets offline
            storeA.start()
            let active = try #require(storeA.log.active)
            loggedWorkoutID = active.id
            for idx in 0..<2 {
                let pos = try #require(storeA.log.active?.next)
                let load = max(pos.target.load, 45)
                #expect(storeA.save {
                    try $0.record(pos, load: load, reps: pos.target.reps, effort: 2, at: today.addingTimeInterval(Double(idx + 1) * 60))
                })
            }
            let activeAfterSets = try #require(storeA.log.active)
            loggedSetIDs = activeAfterSets.completed.compactMap(\.id)
            #expect(loggedSetIDs.count == 2)
            storeA.end()
            #expect(storeA.selectDayPlan(.cardio))

            // Verify queue file is ALREADY persisted on disk BEFORE kill!
            let diskState = try pathsA.queueStore.load()
            #expect(!diskState.pendingMutations.isEmpty)
            #expect(diskState.pendingMutations.contains { $0.entityKey == "workout:\(loggedWorkoutID.uuidString.lowercased())" })
            for sid in loggedSetIDs {
                #expect(diskState.pendingMutations.contains { $0.entityKey == "set:\(sid.uuidString.lowercased())" })
            }
            #expect(diskState.pendingMutations.contains { $0.entityKey == "day_plan_override:2026-06-15" })
            // Verify workout strictly precedes sets in dependency order!
            let workoutIdx = try #require(diskState.pendingMutations.firstIndex { $0.op.entityType == "workout" })
            let firstSetIdx = try #require(diskState.pendingMutations.firstIndex { $0.op.entityType == "set" })
            #expect(workoutIdx < firstSetIdx)
            persistedMutationIDsBeforeKill = diskState.pendingMutations.map(\.mutationId)
            controllerA.stop()
        }
        // --- SIMULATED FORCE-KILL OF PHONE A (all in-memory objects dropped) ---

        // Step 2: Bring Vault online, but simulate crash AFTER Vault accepts push and BEFORE client receives HTTP 200!
        await vault.setOffline(false)
        await vault.setFailAfterApplyingNextPush(true)
        let inFlightBatchID: String
        do {
            let relaunchedStoreA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
            let relaunchedHealthA = HealthV5Store()
            let relaunchedControllerA = TrainingSyncController(
                store: relaunchedStoreA,
                healthV5: relaunchedHealthA,
                vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
                queueStore: pathsA.queueStore,
                now: { today }
            )
            #expect(await relaunchedControllerA.syncNow(trigger: .launch) == false)

            // Queue file on disk now holds `in_flight_batch` with stable batch_id + exact same mutation_ids!
            let diskAfterMidPushCrash = try pathsA.queueStore.load()
            let inFlight = try #require(diskAfterMidPushCrash.inFlightBatch)
            inFlightBatchID = inFlight.batchId
            for mid in persistedMutationIDsBeforeKill {
                #expect(inFlight.mutations.map(\.mutationId).contains(mid))
            }
            relaunchedControllerA.stop()
        }
        // --- SECOND SIMULATED FORCE-KILL MID-HTTP-RESPONSE ---

        // Step 3: Relaunch Phone A again -> retries EXACT same batch_id -> Vault returns idempotent_replay -> zero duplicates!
        let finalStoreA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let finalHealthA = HealthV5Store()
        let finalControllerA = TrainingSyncController(
            store: finalStoreA,
            healthV5: finalHealthA,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
            queueStore: pathsA.queueStore,
            now: { today }
        )
        #expect(await finalControllerA.syncNow(trigger: .launch))
        #expect(!finalControllerA.hasQueuedWork)
        #expect(await vault.workoutCount() == 1)
        #expect(await vault.setCount() == 2)

        let recordedPushes = await vault.pushRequests
        #expect(recordedPushes.count == 2)
        #expect(recordedPushes[0].batchId == inFlightBatchID)
        #expect(recordedPushes[1].batchId == inFlightBatchID)
        #expect(recordedPushes[0].mutations.map(\.mutationId) == recordedPushes[1].mutations.map(\.mutationId))

        // Step 4: Phone B foregrounds and pulls -> gets exact workout, exact 2 sets (ZERO duplicates), and Cardio override!
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthB = HealthV5Store()
        let controllerB = TrainingSyncController(
            store: storeB,
            healthV5: healthB,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-b"),
            queueStore: pathsB.queueStore,
            now: { today }
        )
        #expect(await controllerB.syncNow(trigger: .foreground))
        #expect(storeB.activeDayPlanOverride == .cardio)
        let syncedSessionB = try #require(storeB.log.history.first { $0.id == loggedWorkoutID })
        #expect(syncedSessionB.completed.count == 2)
        #expect(Set(syncedSessionB.completed.compactMap(\.id)) == Set(loggedSetIDs))
    }

    @Test("Queued edit clocks survive replay and only duplicate decisions reach Review")
    func fieldEditReplayAndReview() throws {
        var queue = TrainingSyncQueueState()
        let date = Self.fixedDate()
        let op = TrainingMutationOp.upsertPreference(.init(scope: "setting", prefKey: "minutes", value: .int(30)))
        queue.enqueue(op, editedAt: date)
        let disk = try JSONEncoder().encode(queue)
        let restored = try JSONDecoder().decode(TrainingSyncQueueState.self, from: disk)
        let mutation = try #require(restored.pendingMutations.first)
        let batch = InFlightTrainingBatch(batchId: "fixture", clientSentAt: "later", mutations: [mutation])
        #expect(batch.pushRequest.fieldEdits?[mutation.mutationId]?["*"] == TrainingSyncTimestamp.format(date))
        let health = HealthV5Store()
        health.applyVaultSyncConflicts([VaultConflict(
            conflictId: "old", entityType: "preference", entityId: "strength_profile:default",
            acceptedValue: "{}", incomingValue: "{}", acceptedByDeviceId: "a", incomingByDeviceId: "b", status: "open"
        )])
        #expect(!health.snapshot.hasVaultSyncConflictAlert)
        #expect(TrainingSyncController.transient(URLError(.cannotFindHost)))
        #expect(TrainingSyncController.transient(URLError(.secureConnectionFailed)))
    }

    @Test("First start uploads pre-existing local dayPlanOverride before first full pull (never clobbered by Vault)")
    func firstStartUploadsLocalStateBeforeFirstFullPull() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()

        // Create local state BEFORE any sync coordinator exists
        do {
            let offlineStore = makeConfiguredStore(file: paths.logFile, clock: { today })
            #expect(offlineStore.selectDayPlan(.cardio))
        }

        // Vault already has a conflicting `.rest` override from another device
        await vault.seedOverride(date: "2026-06-15", kind: .rest, deviceId: "android-pixel")

        // First-start while Vault is offline must abort BEFORE pulling
        await vault.setOffline(true)
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-18-pro"),
            queueStore: paths.queueStore,
            now: { today }
        )
        #expect(await controller.syncNow(trigger: .launch) == false)
        #expect(store.activeDayPlanOverride == .cardio)
        #expect(try paths.queueStore.load().hasCompletedInitialSync == false)

        // Now connect -> push MUST execute strictly BEFORE pull -> apply the accepted value.
        await vault.setOffline(false)
        #expect(await controller.syncNow(trigger: .reconnect))

        let calls = await vault.callLog
        let firstPushIdx = try #require(calls.firstIndex(where: { $0.hasPrefix("push:iphone-18-pro") }))
        let firstPullIdx = try #require(calls.firstIndex(where: { $0.hasPrefix("pull:iphone-18-pro") }))
        #expect(firstPushIdx < firstPullIdx)

        #expect(!healthV5.snapshot.hasVaultSyncConflictAlert)
        #expect(healthV5.snapshot.trainingSyncError == nil)
        #expect(store.activeDayPlanOverride == .rest)
    }

    @Test("Concurrent training edits keep the accepted field over v2 E2EE without a badge")
    func concurrentConflictResolvesOverV2E2EE() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceAKey = E2EECrypto.generateKeypair()
        let deviceBKey = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)

        func makeE2EEClient(
            deviceId: String,
            deviceKey: X25519Identity
        ) -> (PairedReplicaVault, VaultConflictInbox) {
            let devicePubHex = E2EECrypto.hexEncode(deviceKey.publicKey.rawRepresentation)
            let creds = SyncCredentials(
                baseURL: URL(string: "https://vault.example")!,
                deviceId: deviceId,
                deviceToken: "tok-\(deviceId)",
                vaultPubkeyHex: vaultPubHex,
                devicePrivateKey: deviceKey
            )
            let transport: @Sendable (URLRequest) async throws -> (Data, URLResponse) = { request in
                let url = try #require(request.url)
                #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer tok-\(deviceId)")
                #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
                let ok = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!

                let plainResp: Data
                let canonicalPath = url.path
                let method = request.httpMethod ?? "GET"

                if method == "POST" && canonicalPath == "/api/v1/sync/training/push" {
                    let wireBody = try #require(request.httpBody)
                    let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: wireBody)
                    let plainReq = try E2EECrypto.openAuthenticated(
                        recipientPrivateKey: vaultKey,
                        expectedSenderPubkeyHex: devicePubHex,
                        method: "POST",
                        path: canonicalPath,
                        envelope: reqEnv
                    )
                    plainResp = try await vault.push(plainReq, deviceId: deviceId)
                } else if method == "GET" && canonicalPath == "/api/v1/sync/training/pull" {
                    let since = URLComponents(url: url, resolvingAgainstBaseURL: false)?
                        .queryItems?.first(where: { $0.name == "since_revision" })?.value
                        .flatMap(Int64.init) ?? 0
                    plainResp = try await vault.pull(sinceRevision: since, deviceId: deviceId)
                } else if method == "GET" && canonicalPath == "/api/v1/sync/conflicts" {
                    plainResp = try await vault.listOpenConflictsJSON()
                } else if method == "POST" && canonicalPath.hasPrefix("/api/v1/sync/conflicts/") && canonicalPath.hasSuffix("/resolve") {
                    let wireBody = try #require(request.httpBody)
                    let reqEnv = try JSONDecoder().decode(E2EEEnvelope.self, from: wireBody)
                    let plainReq = try E2EECrypto.openAuthenticated(
                        recipientPrivateKey: vaultKey,
                        expectedSenderPubkeyHex: devicePubHex,
                        method: "POST",
                        path: canonicalPath,
                        envelope: reqEnv
                    )
                    let decoded = try JSONDecoder().decode([String: String].self, from: plainReq)
                    let choice = try #require(decoded["choice"])
                    let cid = canonicalPath
                        .replacingOccurrences(of: "/api/v1/sync/conflicts/", with: "")
                        .replacingOccurrences(of: "/resolve", with: "")
                    plainResp = try await vault.resolveConflictJSON(conflictId: cid, choice: choice)
                } else {
                    throw ReplicaError.invalid
                }

                let respEnv = try E2EECrypto.sealAuthenticated(
                    senderPrivateKey: vaultKey,
                    recipientPubkeyHex: devicePubHex,
                    deviceId: deviceId,
                    method: method,
                    path: canonicalPath,
                    plaintext: plainResp
                )
                return (try JSONEncoder().encode(respEnv), ok)
            }
            return (
                PairedReplicaVault(credentials: creds, send: transport),
                VaultConflictInbox(credentials: creds, send: transport)
            )
        }

        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()
        let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthA = HealthV5Store()
        let healthB = HealthV5Store()
        let (vaultA, inboxA) = makeE2EEClient(deviceId: "iphone-18-pro", deviceKey: deviceAKey)
        let (vaultB, inboxB) = makeE2EEClient(deviceId: "iphone-duo", deviceKey: deviceBKey)

        let ctrlA = TrainingSyncController(store: storeA, healthV5: healthA, vault: vaultA, conflictInbox: inboxA, queueStore: pathsA.queueStore, now: { today }, localChangeDebounceNanoseconds: 5_000_000_000)
        let ctrlB = TrainingSyncController(store: storeB, healthV5: healthB, vault: vaultB, conflictInbox: inboxB, queueStore: pathsB.queueStore, now: { today }, localChangeDebounceNanoseconds: 5_000_000_000)

        // Initial clean sync on both devices
        #expect(await ctrlA.syncNow(trigger: .launch))
        #expect(await ctrlB.syncNow(trigger: .launch))

        // Take Vault offline and make concurrent edits on BOTH devices
        await vault.setOffline(true)
        #expect(storeA.selectDayPlan(.cardio))
        #expect(storeB.selectDayPlan(.rest))

        // Reconnect and sync both -> the accepted plan wins.
        await vault.setOffline(false)
        #expect(await ctrlA.syncNow(trigger: .foreground))
        #expect(await ctrlB.syncNow(trigger: .foreground))
        // Sync A once more to pick up the conflict created when B pushed
        #expect(await ctrlA.syncNow(trigger: .foreground))

        #expect(await vault.openConflictList().isEmpty)
        #expect(storeA.activeDayPlanOverride == .cardio)
        #expect(storeB.activeDayPlanOverride == .cardio)
        #expect(healthA.snapshot.vaultSyncConflicts.isEmpty)
        #expect(healthB.snapshot.vaultSyncConflicts.isEmpty)
        #expect(!healthA.snapshot.hasConflictAlert)
        #expect(!healthB.snapshot.hasConflictAlert)

        // Clear override on Phone A -> sync -> deleted override stays deleted on BOTH phones!
        #expect(storeA.clearDayPlanOverride())
        #expect(await ctrlA.syncNow(trigger: .foreground))
        #expect(await ctrlB.syncNow(trigger: .foreground))
        #expect(storeA.activeDayPlanOverride == nil)
        #expect(storeB.activeDayPlanOverride == nil)
    }

    #if DEBUG
    @Test("Debug vault launch hook accepts loopback HTTP + E2EE keys and rejects remote plaintext HTTP")
    func debugVaultLaunchCredentialsPolicy() {
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let vaultPub = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)
        let devicePriv = E2EECrypto.hexEncode(deviceKey.rawRepresentation)

        let loopbackCreds = VaultCredentialsStore.debugLaunchCredentials(environment: [
            "HEARTH_VAULT_URL": "http://127.0.0.1:8787",
            "HEARTH_VAULT_DEVICE_ID": "ios-sim-1",
            "HEARTH_VAULT_TOKEN": "tok-local-1",
            "HEARTH_VAULT_PUBKEY": vaultPub,
            "HEARTH_VAULT_PRIVKEY_HEX": devicePriv
        ])
        #expect(loopbackCreds != nil)
        #expect(loopbackCreds?.baseURL.absoluteString == "http://127.0.0.1:8787")
        #expect(loopbackCreds?.deviceId == "ios-sim-1")

        // Remote non-loopback HTTP MUST still be rejected even in DEBUG builds!
        let insecureRemote = VaultCredentialsStore.debugLaunchCredentials(environment: [
            "HEARTH_VAULT_URL": "http://example.com:8787",
            "HEARTH_VAULT_DEVICE_ID": "ios-sim-1",
            "HEARTH_VAULT_TOKEN": "tok-local-1",
            "HEARTH_VAULT_PUBKEY": vaultPub,
            "HEARTH_VAULT_PRIVKEY_HEX": devicePriv
        ])
        #expect(insecureRemote == nil)
    }
    #endif

    @Test("Offline Start -> failed in_flight_batch -> offline Sets + Finish -> reconnect produces 0 self-conflicts and completed workout")
    func offlineInFlightPromotionThenFollowUpEditProducesZeroSelfConflicts() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "ios-sim-1"),
            queueStore: paths.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )

        // Initial clean sync so base revision > 0
        #expect(await controller.syncNow(trigger: .launch))

        // Take Vault offline and start workout -> failed push promotes active workout to in_flight_batch!
        await vault.setOffline(true)
        store.start()
        let workoutID = try #require(store.log.active?.id)
        let workoutIDStr = workoutID.uuidString.lowercased()
        #expect(await controller.syncNow(trigger: .localChange) == false)

        let midOfflineDisk = try paths.queueStore.load()
        #expect(midOfflineDisk.inFlightBatch?.mutations.contains { $0.entityKey == "workout:\(workoutIDStr)" } == true)

        // While STILL offline, log 2 sets & finish workout -> queues completed workout in pending_mutations!
        for idx in 0..<2 {
            let pos = try #require(store.log.active?.next)
            let load = max(pos.target.load, 45)
            #expect(store.save {
                try $0.record(pos, load: load, reps: pos.target.reps, effort: 2, at: today.addingTimeInterval(Double(idx + 1) * 60))
            })
        }
        store.end()

        let preKillDisk = try paths.queueStore.load()
        #expect(preKillDisk.inFlightBatch != nil)
        #expect(preKillDisk.pendingMutations.contains { $0.entityKey == "workout:\(workoutIDStr)" })
        #expect(preKillDisk.pendingMutations.filter { $0.op.entityType == "set" }.count == 2)
        controller.stop()

        // Simulate force-kill + Vault reconnect + relaunch!
        await vault.setOffline(false)
        let relaunchedStore = makeConfiguredStore(file: paths.logFile, clock: { today })
        let relaunchedHealth = HealthV5Store()
        let relaunchedController = TrainingSyncController(
            store: relaunchedStore,
            healthV5: relaunchedHealth,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "ios-sim-1"),
            queueStore: paths.queueStore,
            now: { today }
        )

        #expect(await relaunchedController.syncNow(trigger: .launch))
        #expect(!relaunchedController.hasQueuedWork)
        #expect(await vault.openConflictList().isEmpty)
        #expect(relaunchedHealth.snapshot.vaultSyncConflicts.isEmpty)
        #expect(!relaunchedHealth.snapshot.hasConflictAlert)

        let syncedWorkout = try #require(await vault.workoutRecord(id: workoutIDStr))
        #expect(syncedWorkout.status == "completed")
        #expect(syncedWorkout.finishedAt != nil)
        #expect(await vault.setCount() == 2)
    }

    // MARK: - Item 1: Triage Decisions Sync (Enqueue, Push, Pull, Apply)

    @Test("Triage UI actions enqueue .triageDecision mutations, push to Vault, and converge on receiving phone")
    func triageDecisionsEnqueuePushPullAndConvergeAcrossPhones() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()

        func makeDuplicateWorkout() -> HealthV5CanonicalWorkout {
            let iosRec = HealthV5SourceRecording(
                id: "ios-wk-101",
                sourceName: "Apple Watch Ultra 3",
                windowSummary: "7:30 – 7:58 AM",
                durationSummary: "28 min",
                metricsNote: "HR series · 298 kcal",
                richness: HealthV5RichnessBreakdown(hrSeriesPts: 3, activeEnergyPts: 1),
                isWatch: true,
                isActiveWatch: true,
                startTimestamp: 1_767_079_800
            )
            let androidRec = HealthV5SourceRecording(
                id: "android-wk-202",
                sourceName: "Pixel Watch",
                windowSummary: "7:31 – 7:59 AM",
                durationSummary: "28 min",
                metricsNote: "Distance · 310 kcal",
                richness: HealthV5RichnessBreakdown(distancePts: 2, activeEnergyPts: 1),
                isWatch: false,
                isActiveWatch: false,
                startTimestamp: 1_767_079_860
            )
            return HealthV5CanonicalWorkout(
                id: "wk-dup-cycle",
                title: "Indoor Cycling",
                recordings: [iosRec, androidRec],
                decision: .pending,
                conflict: nil,
                previousDecision: nil,
                iosWorkoutId: "ios-wk-101",
                androidWorkoutId: "android-wk-202"
            )
        }

        func makeHealthWithDuplicate() -> HealthV5Store {
            var snap = HealthV5Snapshot.empty
            let dup = makeDuplicateWorkout()
            snap.canonicalWorkouts = [dup]
            snap.alerts = [
                .duplicateWorkout(
                    id: "dup-\(dup.id)",
                    workoutID: dup.id,
                    title: dup.title,
                    summary: "Possible duplicate"
                )
            ]
            return HealthV5Store(snapshot: snap)
        }

        let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthA = makeHealthWithDuplicate()
        let healthB = makeHealthWithDuplicate()

        let ctrlA = TrainingSyncController(
            store: storeA,
            healthV5: healthA,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
            queueStore: pathsA.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )
        let ctrlB = TrainingSyncController(
            store: storeB,
            healthV5: healthB,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-b"),
            queueStore: pathsB.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )

        #expect(await ctrlA.syncNow(trigger: .launch))
        #expect(await ctrlB.syncNow(trigger: .launch))

        // 1. User taps "Merge duplicate" on Phone A (shared by compact iPhone & Duo UI).
        healthA.mergeCanonicalWorkout(id: "wk-dup-cycle")
        #expect(storeA.triageDecision(iosWorkoutId: "ios-wk-101", androidWorkoutId: "android-wk-202") == .pair)
        let queuedAfterMerge = try pathsA.queueStore.load().pendingMutations
        #expect(queuedAfterMerge.contains {
            $0.op == .triageDecision(TriageDecisionSyncPayload(
                iosWorkoutId: "ios-wk-101",
                androidWorkoutId: "android-wk-202",
                decision: "pair"
            ))
        })

        // Push from Phone A and pull on Phone B -> Phone B converges to merged with alert cleared and ZERO echo!
        #expect(await ctrlA.syncNow(trigger: .localChange))
        let storedInVault = try #require(await vault.triageDecisionRecord(pairKey: "ios-wk-101::android-wk-202"))
        #expect(storedInVault.decision == "pair")

        #expect(await ctrlB.syncNow(trigger: .foreground))
        #expect(storeB.triageDecision(iosWorkoutId: "ios-wk-101", androidWorkoutId: "android-wk-202") == .pair)
        #expect(healthB.snapshot.canonicalWorkouts.first?.isMerged == true)
        #expect(healthB.snapshot.alerts.isEmpty)
        #expect(!ctrlB.hasQueuedWork)

        // 2. User taps "Keep separate" (split) on Phone B -> pushes "keep_separate" -> Phone A converges!
        healthB.splitCanonicalWorkout(id: "wk-dup-cycle")
        #expect(await ctrlB.syncNow(trigger: .localChange))
        #expect(await ctrlA.syncNow(trigger: .foreground))
        #expect(storeA.triageDecision(iosWorkoutId: "ios-wk-101", androidWorkoutId: "android-wk-202") == .keepSeparate)
        #expect(healthA.snapshot.canonicalWorkouts.first?.decision == .separate)

        // 3. Direct enqueueTriageDecision with "undo" -> reverts Phone B back to pending and restores alert!
        ctrlA.enqueueTriageDecision(
            iosWorkoutId: "ios-wk-101",
            androidWorkoutId: "android-wk-202",
            decision: .undo
        )
        #expect(await ctrlA.syncNow(trigger: .localChange))
        #expect(await ctrlB.syncNow(trigger: .foreground))
        #expect(storeB.triageDecision(iosWorkoutId: "ios-wk-101", androidWorkoutId: "android-wk-202") == .undo)
        #expect(healthB.snapshot.canonicalWorkouts.first?.decision == .pending)
        #expect(healthB.snapshot.alerts.count == 1)

        ctrlA.stop()
        ctrlB.stop()
    }

    // MARK: - Item 2: All Tombstone Types (Emit, Apply, and Stay Deleted)

    @Test("Every tombstone type (gym, routine, workout, last set of finished session, review, preference, day_plan_override, triage_decision) deletes locally and never resurrects")
    func everyTombstoneTypeDeletesLocallyAndStaysDeleted() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()

        let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthA = HealthV5Store()
        let healthB = HealthV5Store()

        let ctrlA = TrainingSyncController(
            store: storeA,
            healthV5: healthA,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-a"),
            queueStore: pathsA.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )
        let ctrlB = TrainingSyncController(
            store: storeB,
            healthV5: healthB,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-b"),
            queueStore: pathsB.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )

        #expect(await ctrlA.syncNow(trigger: .launch))
        #expect(await ctrlB.syncNow(trigger: .launch))

        // Seed EVERY entity type on Phone A:
        // 1. Custom gym
        let travelGym = Gym(name: "Travel Gym", equipment: Set(Equipment.allCases), unit: .lb)
        #expect(storeA.save { try $0.saveGym(travelGym) })

        // 2. Saved routine
        let routine = SavedRoutine(
            name: "Upper Express",
            split: .upper,
            minutes: 30,
            unit: .lb,
            lifts: [SavedRoutineLift(exercise: .benchPress, sets: [SetTarget(load: 135, reps: 8)])]
        )
        #expect(storeA.save { try $0.saveRoutine(routine) })

        // 3. Finished workout #1 with a SINGLE logged set + a WorkoutReview (to test last-set tombstone & review tombstone!)
        storeA.start()
        let finishedSessionID = try #require(storeA.log.active?.id)
        let pos1 = try #require(storeA.log.active?.next)
        #expect(storeA.save {
            try $0.record(pos1, load: max(pos1.target.load, 20), reps: pos1.target.reps, effort: 2, at: today.addingTimeInterval(60))
        })
        let singleSetID = try #require(storeA.log.active?.completed.first?.id)
        storeA.end()
        var review = WorkoutReview()
        review.effort = 4
        review.notes = "Felt strong"
        #expect(storeA.reviewSession(finishedSessionID, review: review))

        // 4. Finished workout #2 (to test full workout tombstone)
        storeA.start()
        let deletedWorkoutID = try #require(storeA.log.active?.id)
        let pos2 = try #require(storeA.log.active?.next)
        #expect(storeA.save {
            try $0.record(pos2, load: max(pos2.target.load, 20), reps: pos2.target.reps, effort: 1, at: today.addingTimeInterval(180))
        })
        storeA.end()

        // 5. Preferences (goal + exercise preference)
        #expect(storeA.save {
            $0.setGoal(.strength)
            try $0.setPreference(.preferred, for: .benchPress, note: nil)
        })

        // 6. Day-plan override
        #expect(storeA.selectDayPlan(.cardio))

        // Sync Phone A -> Phone B and verify all entities arrived on Phone B!
        #expect(await ctrlA.syncNow(trigger: .localChange))
        #expect(await ctrlB.syncNow(trigger: .foreground))

        #expect(storeB.log.gyms.contains { $0.id == travelGym.id })
        #expect(storeB.log.savedRoutines.contains { $0.id == routine.id })
        #expect(storeB.log.history.first(where: { $0.id == finishedSessionID })?.completed.count == 1)
        #expect(storeB.log.history.first(where: { $0.id == finishedSessionID })?.review?.notes == "Felt strong")
        #expect(storeB.log.history.contains { $0.id == deletedWorkoutID })
        #expect(storeB.log.goal == .strength)
        #expect(storeB.log.preferences[.benchPress] == .preferred)
        #expect(storeB.activeDayPlanOverride == .cardio)

        // Now delete EVERY entity type on Phone A:
        // a) Clear review
        #expect(storeA.reviewSession(finishedSessionID, review: nil))
        // b) Remove the LAST set of finished workout #1
        #expect(storeA.save { log in
            var history = log.history
            if let idx = history.firstIndex(where: { $0.id == finishedSessionID }) {
                let s = history[idx]
                history[idx] = TrainingSession(
                    syncedID: s.id,
                    plan: s.plan,
                    startedAt: s.startedAt,
                    completed: [],
                    preparedSet: nil,
                    restStartedAt: nil,
                    restUntil: nil,
                    finishedAt: s.finishedAt,
                    review: s.review
                )
                log.replaceSyncedSessions(active: log.active, history: history)
            }
        })
        // c) Delete finished workout #2
        #expect(storeA.save { log in
            let remaining = log.history.filter { $0.id != deletedWorkoutID }
            log.replaceSyncedSessions(active: log.active, history: remaining)
        })
        // d) Delete routine
        #expect(storeA.deleteRoutine(id: routine.id))
        // e) Delete gym (switch selected gym away first on A, while B still has it!)
        let fallbackGymID = try #require(storeA.log.gyms.first { $0.id != travelGym.id }?.id)
        #expect(storeA.save { log in
            log.selectedGymID = fallbackGymID
            log.gyms.removeAll { $0.id == travelGym.id }
        })
        // f) Delete preferences (reset goal to .balanced and exercise preference to .neutral)
        #expect(storeA.save { log in
            log.setGoal(.balanced)
            try log.setPreference(.neutral, for: .benchPress, note: nil)
        })
        // g) Clear day-plan override
        #expect(storeA.clearDayPlanOverride())

        // Verify local deletions emitted tombstones for EVERY type in the pending queue!
        let queuedOps = try pathsA.queueStore.load().pendingMutations.map(\.op)
        #expect(queuedOps.contains(.deleteReview(reviewId: TrainingLogSyncMapper.deterministicReviewID(workoutID: finishedSessionID))))
        #expect(queuedOps.contains(.deleteSet(id: singleSetID.uuidString.lowercased())))
        #expect(queuedOps.contains(.deleteWorkout(id: deletedWorkoutID.uuidString.lowercased())))
        #expect(queuedOps.contains(.deleteRoutine(id: routine.id.uuidString.lowercased())))
        #expect(queuedOps.contains(.deleteGym(id: travelGym.id.uuidString.lowercased())))
        #expect(queuedOps.contains(.deletePreference(scope: "setting", prefKey: "goal")))
        #expect(queuedOps.contains(.deletePreference(scope: "exercise_pref", prefKey: Exercise.benchPress.rawValue)))
        #expect(queuedOps.contains(.deleteDayPlanOverride(date: "2026-06-15")))

        // Push deletions from A -> pull on B -> EVERY deleted entity must be gone on Phone B!
        #expect(await ctrlA.syncNow(trigger: .localChange))
        #expect(await ctrlB.syncNow(trigger: .foreground))

        #expect(!storeB.log.gyms.contains { $0.id == travelGym.id })
        #expect(storeB.log.isValid)
        #expect(!storeB.log.savedRoutines.contains { $0.id == routine.id })
        let finishedOnB = try #require(storeB.log.history.first { $0.id == finishedSessionID })
        #expect(finishedOnB.completed.isEmpty)
        #expect(finishedOnB.review == nil)
        #expect(!storeB.log.history.contains { $0.id == deletedWorkoutID })
        #expect(storeB.log.goal == nil)
        #expect((storeB.log.preferences[.benchPress] ?? .neutral) == .neutral)
        #expect(storeB.activeDayPlanOverride == nil)

        // Subsequent pull must NOT resurrect any deleted data!
        #expect(await ctrlB.syncNow(trigger: .foreground))
        #expect(!storeB.log.gyms.contains { $0.id == travelGym.id })
        #expect(storeB.log.history.first(where: { $0.id == finishedSessionID })?.completed.isEmpty == true)
        #expect(storeB.log.history.first(where: { $0.id == finishedSessionID })?.review == nil)
        #expect(storeB.log.goal == nil)
        #expect(storeB.log.preferences[.benchPress] == nil)

        // Also test direct tombstones for:
        // - review with non-standard review_id resolved via pre_delete_snapshot.training_workout_id
        // - setting preferences default_split & minutes tombstones + older live preference ignored
        // - defensive triage_decision tombstone
        // - deleting the currently selected gym on Phone B
        #expect(storeB.save { log in
            log.defaultSplit = .push
            log.minutes = 60
            try log.setTriageDecision(TriageDecisionEntry(
                iosWorkoutId: "ios-x",
                androidWorkoutId: "and-y",
                decision: .pair
            ))
            var rev = WorkoutReview()
            rev.notes = "Custom review id"
            try log.setReview(rev, for: finishedSessionID)
        })
        let selectedGymOnB = try #require(storeB.log.selectedGymID)
        let directPayload = TrainingSyncPullPayload(
            currentRevision: 500,
            sinceRevision: 400,
            preferences: [
                // Older live preference at rev 450 must be ignored when tombstone is at rev 490!
                SyncedPreferenceRecord(
                    scope: "setting",
                    prefKey: "minutes",
                    value: .int(60),
                    sourcePlatform: "android",
                    sourceDeviceId: "pixel",
                    revision: 450,
                    updatedAt: nil
                )
            ],
            tombstones: [
                SyncedTombstoneRecord(
                    entityType: "review",
                    entityId: "custom-review-id-99",
                    deletedRevision: 490,
                    deletedByDeviceId: "pixel",
                    preDeleteSnapshot: .object(["training_workout_id": .string(finishedSessionID.uuidString.lowercased())])
                ),
                SyncedTombstoneRecord(
                    entityType: "preference",
                    entityId: "setting:default_split",
                    deletedRevision: 490,
                    deletedByDeviceId: "pixel"
                ),
                SyncedTombstoneRecord(
                    entityType: "preference",
                    entityId: "setting:minutes",
                    deletedRevision: 490,
                    deletedByDeviceId: "pixel"
                ),
                SyncedTombstoneRecord(
                    entityType: "triage_decision",
                    entityId: "ios-x::and-y",
                    deletedRevision: 490,
                    deletedByDeviceId: "pixel"
                ),
                SyncedTombstoneRecord(
                    entityType: "gym",
                    entityId: selectedGymOnB.uuidString.lowercased(),
                    deletedRevision: 490,
                    deletedByDeviceId: "pixel"
                )
            ]
        )
        _ = try storeB.applySyncedTrainingPull(directPayload)
        #expect(storeB.log.isValid)
        #expect(!storeB.log.gyms.contains { $0.id == selectedGymOnB })
        #expect(storeB.log.history.first(where: { $0.id == finishedSessionID })?.review == nil)
        #expect(storeB.log.defaultSplit == .full)
        #expect(storeB.log.minutes == 30)
        #expect(storeB.triageDecision(pairKey: "ios-x::and-y") == nil)

        ctrlA.stop()
        ctrlB.stop()
    }

    // MARK: - Item 3: Fail Closed on Corrupt Queue, Wrong Schema Version, and Failed Queue Write

    @Test("Corrupt JSON queue file quarantines aside, never resets to empty, and surfaces inline sync error (no modal)")
    func corruptQueueFileQuarantinesAsideAndFailsClosedWithInlineError() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()
        let badBytes = Data("{corrupt-json-pending-uploads".utf8)
        try FileManager.default.createDirectory(
            at: paths.queueStore.url.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try badBytes.write(to: paths.queueStore.url)

        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-corrupt"),
            queueStore: paths.queueStore,
            now: { today }
        )

        #expect(controller.isFailedClosed)
        #expect(controller.lastSyncError != nil)
        #expect(healthV5.snapshot.trainingSyncError != nil)
        #expect(store.message == nil) // Criterion 36: inline error ONLY, never a modal alert!

        // Original corrupt file MUST be preserved aside in a `.corrupt-...` sibling!
        let quarantinedURL = try #require(controller.queueFailure?.quarantinedURL)
        #expect(quarantinedURL.lastPathComponent.contains(".corrupt-"))
        #expect(try Data(contentsOf: quarantinedURL) == badBytes)
        #expect(!FileManager.default.fileExists(atPath: paths.queueStore.url.path))

        // Sync must halt (zero network calls, returns false) and local edits must NOT overwrite queue!
        #expect(await controller.syncNow(trigger: .launch) == false)
        #expect(await vault.callLog.isEmpty)
        #expect(store.selectDayPlan(.cardio))
        #expect(!FileManager.default.fileExists(atPath: paths.queueStore.url.path))
        #expect(store.message == nil)

        controller.stop()
    }

    @Test("Wrong schema version queue file quarantines aside and fails closed with inline error")
    func wrongSchemaVersionQueueQuarantinesAsideAndFailsClosed() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()
        let futureSchemaBytes = Data(#"{"schema_version":99,"has_completed_initial_sync":true,"last_pulled_revision":42,"entity_revisions":{},"pending_mutations":[]}"#.utf8)
        try FileManager.default.createDirectory(
            at: paths.queueStore.url.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        try futureSchemaBytes.write(to: paths.queueStore.url)

        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-schema"),
            queueStore: paths.queueStore,
            now: { today }
        )

        #expect(controller.isFailedClosed)
        guard case .unsupportedSchemaVersion(let found, let expected, let quarantinedURL) = controller.queueFailure else {
            Issue.record("Expected unsupportedSchemaVersion failure, got \(String(describing: controller.queueFailure))")
            return
        }
        #expect(found == 99)
        #expect(expected == TrainingSyncQueueState.currentSchemaVersion)
        let savedBadFile = try #require(quarantinedURL)
        #expect(try Data(contentsOf: savedBadFile) == futureSchemaBytes)
        #expect(healthV5.snapshot.trainingSyncError != nil)
        #expect(store.message == nil)
        #expect(await controller.syncNow(trigger: .launch) == false)
        #expect(await vault.callLog.isEmpty)

        controller.stop()
    }

    @Test("Failed queue write is never ignored: fails closed and surfaces inline sync error")
    func failedQueueWriteFailsClosedAndSurfacesInlineError() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let paths = makeIsolatedPaths()

        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-write-fail"),
            queueStore: paths.queueStore,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )
        #expect(!controller.isFailedClosed)

        // Force a deterministic real filesystem write failure by creating a directory at the queue file path.
        try FileManager.default.createDirectory(at: paths.queueStore.url, withIntermediateDirectories: true)

        // Local commit succeeds in WorkoutStore, while queue write fails -> must fail closed immediately!
        #expect(store.selectDayPlan(.rest))
        #expect(controller.isFailedClosed)
        guard case .writeFailed = controller.queueFailure else {
            Issue.record("Expected writeFailed, got \(String(describing: controller.queueFailure))")
            return
        }
        #expect(controller.lastSyncError != nil)
        #expect(healthV5.snapshot.trainingSyncError != nil)
        #expect(store.message == nil) // Inline error only, never modal!

        // Subsequent sync must halt cleanly without dropping state or making network calls.
        #expect(await controller.syncNow(trigger: .manual) == false)
        #expect(await vault.callLog.isEmpty)

        controller.stop()
    }

    // MARK: - Item 4: Unpaired Edits -> Pairing / Re-Pairing Reseed & Upload

    @Test("Edits made while unpaired are reseeded and uploaded on pairing without losing any data")
    func unpairedEditsReseedAndUploadWhenPairingCompletes() async throws {
        let today = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()
        let pathsA = makeIsolatedPaths()
        let pathsB = makeIsolatedPaths()
        let monitor = TestReachabilityMonitor()

        let storeA = makeConfiguredStore(file: pathsA.logFile, clock: { today })
        let healthA = HealthV5Store()

        // Start completely unpaired (zero network calls, zero monitors)
        let ctrlA = TrainingSyncController(
            store: storeA,
            healthV5: healthA,
            credentials: nil,
            queueStore: pathsA.queueStore,
            pathMonitor: monitor,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )
        #expect(!ctrlA.isConfigured)

        // Make rich local edits while unpaired: routine, finished workout + set + review, preference, Cardio override, triage decision!
        let unpairedRoutine = SavedRoutine(
            name: "Unpaired Routine",
            split: .push,
            minutes: 45,
            unit: .lb,
            lifts: [SavedRoutineLift(exercise: .benchPress, sets: [SetTarget(load: 155, reps: 5)])]
        )
        #expect(storeA.save { try $0.saveRoutine(unpairedRoutine) })
        #expect(storeA.save {
            $0.setGoal(.hypertrophy)
            try $0.setPreference(.preferred, for: .backSquat, note: nil)
        })
        storeA.start()
        let unpairedWorkoutID = try #require(storeA.log.active?.id)
        let pos = try #require(storeA.log.active?.next)
        #expect(storeA.save {
            try $0.record(pos, load: max(pos.target.load, 45), reps: pos.target.reps, effort: 2, at: today.addingTimeInterval(60))
        })
        storeA.end()
        var review = WorkoutReview()
        review.notes = "Logged while unpaired"
        #expect(storeA.reviewSession(unpairedWorkoutID, review: review))
        #expect(storeA.selectDayPlan(.cardio))
        ctrlA.enqueueTriageDecision(
            iosWorkoutId: "ios-unpaired-1",
            androidWorkoutId: "and-unpaired-2",
            decision: .pair
        )

        // Still unpaired: zero Vault traffic and zero reachability monitors started!
        #expect(await vault.callLog.isEmpty)
        #expect(monitor.startCount == 0)

        // Now pairing completes -> controller reseeds and uploads all unpaired edits BEFORE pulling!
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let creds = SyncCredentials(
            baseURL: URL(string: "https://vault.example")!,
            deviceId: "iphone-paired-a",
            deviceToken: "tok-a",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        )
        ctrlA.configurePairing(
            credentials: creds,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-paired-a"),
            triggerSync: false
        )
        #expect(ctrlA.isConfigured)
        #expect(await ctrlA.syncNow(trigger: .paired))

        let calls = await vault.callLog
        let firstPush = try #require(calls.firstIndex(where: { $0.hasPrefix("push:iphone-paired-a") }))
        let firstPull = try #require(calls.firstIndex(where: { $0.hasPrefix("pull:iphone-paired-a") }))
        #expect(firstPush < firstPull)

        // Phone B syncs and receives EVERY edit made while Phone A was unpaired!
        let storeB = makeConfiguredStore(file: pathsB.logFile, clock: { today })
        let healthB = HealthV5Store()
        let ctrlB = TrainingSyncController(
            store: storeB,
            healthV5: healthB,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-b"),
            queueStore: pathsB.queueStore,
            now: { today }
        )
        #expect(await ctrlB.syncNow(trigger: .launch))

        #expect(storeB.log.savedRoutines.contains { $0.id == unpairedRoutine.id })
        #expect(storeB.log.goal == .hypertrophy)
        #expect(storeB.log.preferences[.backSquat] == .preferred)
        let pulledWorkoutB = try #require(storeB.log.history.first { $0.id == unpairedWorkoutID })
        #expect(pulledWorkoutB.completed.count == 1)
        #expect(pulledWorkoutB.review?.notes == "Logged while unpaired")
        #expect(storeB.activeDayPlanOverride == .cardio)
        #expect(storeB.triageDecision(iosWorkoutId: "ios-unpaired-1", androidWorkoutId: "and-unpaired-2") == .pair)

        // Part 2: Unpair a previously-synced phone -> edit & delete while unpaired -> re-pair -> zero data loss!
        ctrlA.unpair()
        #expect(!ctrlA.isConfigured)
        #expect(storeA.deleteRoutine(id: unpairedRoutine.id))
        #expect(storeA.selectDayPlan(.rest))
        ctrlA.enqueueTriageDecision(
            iosWorkoutId: "ios-unpaired-1",
            androidWorkoutId: "and-unpaired-2",
            decision: .keepSeparate
        )

        // Re-pair and sync -> Phone B sees the deleted routine, Rest override, and updated triage decision!
        ctrlA.configurePairing(
            credentials: creds,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "iphone-paired-a"),
            triggerSync: false
        )
        #expect(await ctrlA.syncNow(trigger: .paired))
        #expect(await ctrlB.syncNow(trigger: .foreground))

        #expect(!storeB.log.savedRoutines.contains { $0.id == unpairedRoutine.id })
        #expect(storeB.activeDayPlanOverride == .rest)
        #expect(storeB.triageDecision(iosWorkoutId: "ios-unpaired-1", androidWorkoutId: "and-unpaired-2") == .keepSeparate)

        ctrlA.stop()
        ctrlB.stop()
    }

    @Test("Foreground activation discovers newly saved credentials via credentialsProvider and reseeds unpaired edits")
    func foregroundDiscoversNewCredentialsAndReseedsUnpairedEdits() async throws {
        let today = Self.fixedDate()
        let paths = makeIsolatedPaths()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let healthV5 = HealthV5Store()
        let monitor = TestReachabilityMonitor()

        var dynamicCreds: SyncCredentials? = nil
        let controller = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            credentials: nil,
            credentialsProvider: { dynamicCreds },
            queueStore: paths.queueStore,
            pathMonitor: monitor,
            now: { today },
            localChangeDebounceNanoseconds: 5_000_000_000
        )

        #expect(!controller.isConfigured)
        #expect(store.selectDayPlan(.cardio))
        #expect(controller.hasQueuedWork)

        // Pairing finishes and saves credentials -> foreground check detects them and re-seeds queue!
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        dynamicCreds = SyncCredentials(
            baseURL: URL(string: "https://vault.invalid")!,
            deviceId: "iphone-late-pair",
            deviceToken: "tok-late",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        )

        controller.refreshCredentialsIfNeeded()
        #expect(controller.isConfigured)
        let queuedAfterPairing = try paths.queueStore.load()
        #expect(queuedAfterPairing.hasCompletedInitialSync == false)
        #expect(queuedAfterPairing.pendingMutations.contains { $0.entityKey == "day_plan_override:2026-06-15" })

        controller.stop()
    }

    @Test("Cross-platform wire parity: canonical UUIDv5 review_id vector and canonical/legacy preference scopes")
    func crossPlatformReviewIDAndPreferenceScopeParity() throws {
        // 1. Canonical Vault / Android UUIDv5 reference vector:
        //    NAMESPACE_DNS (6ba7b810-9dad-11d1-80b4-00c04fd430c8), name "training_review|<workout_id>"
        let refWorkoutID = try #require(UUID(uuidString: "11111111-2222-3333-4444-555555555555"))
        #expect(
            TrainingLogSyncMapper.deterministicReviewID(workoutID: refWorkoutID)
                == "545acc9a-4c37-548d-a24d-ac1c2d7c9354"
        )

        // 2. Canonical preference emission uses ("setting", "defaultSplit") and ("exercise_pref", rawValue).
        let today = Self.fixedDate()
        let paths = makeIsolatedPaths()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let before = store.log
        let targetSplit: Split = (before.defaultSplit == .push) ? .pull : .push
        #expect(store.save { log in
            log.defaultSplit = targetSplit
            try log.setPreference(.preferred, for: .benchPress, note: nil)
        })
        let diffOps = TrainingLogSyncMapper.diff(before: before, after: store.log)
        #expect(diffOps.contains(.upsertPreference(PreferenceSyncPayload(
            scope: "setting",
            prefKey: "defaultSplit",
            value: .string(targetSplit.rawValue)
        ))))
        #expect(diffOps.contains(.upsertPreference(PreferenceSyncPayload(
            scope: "exercise_pref",
            prefKey: Exercise.benchPress.rawValue,
            value: .string(Preference.preferred.rawValue)
        ))))

        let seedOps = TrainingLogSyncMapper.initialSeedMutations(from: store.log)
        #expect(seedOps.contains(.upsertPreference(PreferenceSyncPayload(
            scope: "setting",
            prefKey: "defaultSplit",
            value: .string(targetSplit.rawValue)
        ))))
        #expect(seedOps.contains(.upsertPreference(PreferenceSyncPayload(
            scope: "exercise_pref",
            prefKey: Exercise.benchPress.rawValue,
            value: .string(Preference.preferred.rawValue)
        ))))

        // 3. Review tombstone with ONLY canonical UUIDv5 review_id (empty pre_delete_snapshot) clears local review!
        store.start()
        let sessionID = try #require(store.log.active?.id)
        let pos = try #require(store.log.active?.next)
        #expect(store.save {
            try $0.record(pos, load: max(pos.target.load, 45), reps: pos.target.reps, effort: 2, at: today.addingTimeInterval(60))
        })
        store.end()
        var review = WorkoutReview()
        review.notes = "Cross-platform review"
        #expect(store.reviewSession(sessionID, review: review))
        #expect(store.log.history.first(where: { $0.id == sessionID })?.review?.notes == "Cross-platform review")

        let canonicalReviewID = TrainingLogSyncMapper.deterministicReviewID(workoutID: sessionID)
        let canonicalTombstonePayload = TrainingSyncPullPayload(
            currentRevision: 10,
            sinceRevision: 0,
            tombstones: [
                SyncedTombstoneRecord(
                    entityType: "review",
                    entityId: canonicalReviewID,
                    deletedRevision: 10,
                    deletedByDeviceId: "android-pixel",
                    preDeleteSnapshot: .object([:])
                ),
                SyncedTombstoneRecord(
                    entityType: "preference",
                    entityId: "setting:defaultSplit",
                    deletedRevision: 10,
                    deletedByDeviceId: "android-pixel"
                ),
                SyncedTombstoneRecord(
                    entityType: "preference",
                    entityId: "exercise_pref:\(Exercise.benchPress.rawValue)",
                    deletedRevision: 10,
                    deletedByDeviceId: "android-pixel"
                )
            ]
        )
        _ = try store.applySyncedTrainingPull(canonicalTombstonePayload)
        #expect(store.log.history.first(where: { $0.id == sessionID })?.review == nil)
        #expect(store.log.defaultSplit == .full)
        #expect(store.log.preferences[.benchPress] == nil)

        // 4. Legacy preference keys ("setting:default_split", "exercise:*") are also accepted on pull & tombstone!
        let legacyUpsertPayload = TrainingSyncPullPayload(
            currentRevision: 20,
            sinceRevision: 10,
            preferences: [
                SyncedPreferenceRecord(
                    scope: "setting",
                    prefKey: "default_split",
                    value: .string(Split.legs.rawValue),
                    sourcePlatform: "ios",
                    sourceDeviceId: "legacy-ios",
                    revision: 15,
                    updatedAt: nil
                ),
                SyncedPreferenceRecord(
                    scope: "exercise",
                    prefKey: Exercise.backSquat.rawValue,
                    value: .string(Preference.less.rawValue),
                    sourcePlatform: "ios",
                    sourceDeviceId: "legacy-ios",
                    revision: 16,
                    updatedAt: nil
                )
            ]
        )
        _ = try store.applySyncedTrainingPull(legacyUpsertPayload)
        #expect(store.log.defaultSplit == .legs)
        #expect(store.log.preferences[.backSquat] == .less)

        let legacyTombstonePayload = TrainingSyncPullPayload(
            currentRevision: 30,
            sinceRevision: 20,
            tombstones: [
                SyncedTombstoneRecord(
                    entityType: "preference",
                    entityId: "setting:default_split",
                    deletedRevision: 25,
                    deletedByDeviceId: "legacy-ios"
                ),
                SyncedTombstoneRecord(
                    entityType: "preference",
                    entityId: "exercise:\(Exercise.backSquat.rawValue)",
                    deletedRevision: 26,
                    deletedByDeviceId: "legacy-ios"
                )
            ]
        )
        _ = try store.applySyncedTrainingPull(legacyTombstonePayload)
        #expect(store.log.defaultSplit == .full)
        #expect(store.log.preferences[.backSquat] == nil)
    }

    @Test("Fresh phone with untouched defaults never overwrites existing vault settings and adopts vault state")
    func freshPhoneDefaultsNeverOverwriteExistingVaultAndAdoptVaultState() async throws {
        let fixedNow = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()

        // 1. Existing phone populates the vault with Garage Gym, 45 min, Push split, Strength goal, and 1 workout.
        let existingPaths = makeIsolatedPaths()
        let existingStore = WorkoutStore(file: existingPaths.logFile, now: { fixedNow })
        let garageGym = Gym(
            name: "Garage Gym",
            equipment: [.barbell, .bench, .rack, .dumbbells],
            unit: .kg
        )
        #expect(existingStore.save { log in
            try log.saveGym(garageGym)
            log.minutes = 45
            log.defaultSplit = Split.push
            log.setGoal(.strength)
        })
        let benchLift = try PlannedLift.build(.benchPress, in: garageGym, topLoad: 80, light: false)
        let existingPlan = WorkoutPlan(gym: garageGym, split: .push, minutes: 45, lifts: [benchLift])
        #expect(existingStore.save { log in
            try log.begin(existingPlan, at: fixedNow.addingTimeInterval(-3600))
            if let pos = log.active?.next {
                try log.record(pos, load: 80, reps: 5, effort: 2, at: fixedNow.addingTimeInterval(-3500))
            }
            try log.end(at: fixedNow.addingTimeInterval(-3000))
        })
        let existingCoord = TrainingSyncCoordinator(
            store: existingStore,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "existing-ios"),
            queueStore: existingPaths.queueStore,
            now: { fixedNow }
        )
        _ = try await existingCoord.sync()

        // 2. Fresh phone starts with untouched fresh-install defaults (Full gym, 30 min, balanced goal),
        //    then enrolls with the existing populated vault.
        let freshPaths = makeIsolatedPaths()
        let freshStore = WorkoutStore(file: freshPaths.logFile, now: { fixedNow })
        #expect(freshStore.applyFreshInstallDefaults())
        #expect(freshStore.log.hasUntouchedDefaults)
        #expect(freshStore.log.gym?.name == "Full gym")
        let freshCoord = TrainingSyncCoordinator(
            store: freshStore,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "fresh-ios"),
            queueStore: freshPaths.queueStore,
            now: { fixedNow }
        )
        _ = try await freshCoord.sync()

        // 3. Vault's existing state MUST win (zero overwrites, zero phantom Full gym, zero conflicts).
        let vaultGyms = await vault.gymRecords()
        #expect(vaultGyms.count == 1)
        #expect(vaultGyms.first?.id == garageGym.id.uuidString.lowercased())
        #expect(await vault.preferenceValue(scope: "setting", key: "minutes") == .int(45))
        #expect(await vault.preferenceValue(scope: "setting", key: "defaultSplit") == .string(Split.push.rawValue))
        #expect(await vault.preferenceValue(scope: "setting", key: "goal") == .string(TrainingGoal.strength.rawValue))
        #expect(await vault.openConflictList().isEmpty)

        // 4. Fresh phone MUST adopt the vault's existing gym, settings, and workout history.
        #expect(!freshStore.log.hasUntouchedDefaults)
        #expect(freshStore.log.gym?.id == garageGym.id)
        #expect(freshStore.log.minutes == 45)
        #expect(freshStore.log.defaultSplit == .push)
        #expect(freshStore.log.goal == .strength)
        #expect(freshStore.log.history.count == 1)
    }

    @Test("Explicit Welcome changes and previously saved settings still seed the vault")
    func customizedWelcomeStillSyncs() throws {
        var log = TrainingLog()
        var setup = TrainingSetup(log: log)
        setup.minutes = 45
        try setup.apply(to: &log)
        #expect(!log.hasUntouchedDefaults)
        #expect(TrainingLogSyncMapper.initialSeedMutations(from: log).contains(
            .upsertPreference(.init(scope: "setting", prefKey: "minutes", value: .int(45)))
        ))

        var restored = TrainingLog()
        restored.gyms[0].name = "Garage"
        try TrainingSetup(log: restored).apply(to: &restored)
        #expect(!restored.hasUntouchedDefaults)
    }

    @Test("Default setup preserves the populated vault and uploads only the pre-approval workout and set",
          arguments: [false, true])
    func freshPhonePreApprovalWorkoutMergesWithoutOverwritingSettings(useWelcome: Bool) async throws {
        let fixedNow = Self.fixedDate()
        let vault = FullInMemoryTrainingVault()

        // 1. Existing phone populates vault with the RC fixture’s gym, settings and one historical set.
        let existingPaths = makeIsolatedPaths()
        let existingStore = WorkoutStore(file: existingPaths.logFile, now: { fixedNow })
        let garageGym = Gym(name: "QA Populated Garage Gym", equipment: [.barbell, .bench, .rack, .dumbbells, .pullUpBar], unit: .kg)
        #expect(existingStore.save { log in
            try log.saveGym(garageGym)
            log.minutes = 45
            log.defaultSplit = Split.push
            log.preferences[.benchPress] = .preferred
            log.weeklyGoal = [.push: 14, .pull: 14, .legs: 12]
        })
        let benchLift = try PlannedLift.build(.benchPress, in: garageGym, topLoad: 80, light: false)
        let existingPlan = WorkoutPlan(gym: garageGym, split: .push, minutes: 45, lifts: [benchLift])
        #expect(existingStore.save { log in
            try log.begin(existingPlan, at: fixedNow.addingTimeInterval(-7200))
            if let pos = log.active?.next {
                try log.record(pos, load: 80, reps: 5, effort: 2, at: fixedNow.addingTimeInterval(-7100))
            }
            try log.end(at: fixedNow.addingTimeInterval(-6600))
        })
        let existingCoord = TrainingSyncCoordinator(
            store: existingStore,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "existing-ios"),
            queueStore: existingPaths.queueStore,
            now: { fixedNow }
        )
        // Migration includes even the default-valued Legs target.
        existingCoord.enqueue(.upsertPreference(.init(
            scope: "weekly_goal", prefKey: TrainingGroup.legs.rawValue, value: .int(12)
        )))
        _ = try await existingCoord.sync()
        func snapshot() async throws -> TrainingSyncPullPayload {
            let data = try await vault.pull(sinceRevision: 0, deviceId: "snapshot")
            return try JSONDecoder().decode(TrainingSyncPullPayload.self, from: data)
        }
        let before = try await snapshot()
        #expect(before.gyms.count == 1)
        #expect(before.preferences.count == 7)
        #expect(before.workouts.count == 1 && before.sets.count == 1)

        // 2. Finish the real setup path, quick-log a set, then relaunch before pairing.
        let freshPaths = makeIsolatedPaths()
        let phone = WorkoutStore(file: freshPaths.logFile, now: { fixedNow })
        if useWelcome {
            #expect(phone.finishSetup(TrainingSetup(log: phone.log)))
        } else {
            #expect(phone.applyFreshInstallDefaults())
        }
        #expect(phone.quickLogSet(reps: 12))
        let freshStore = WorkoutStore(file: freshPaths.logFile, now: { fixedNow })
        let activeWorkoutID = try #require(freshStore.log.active?.id)
        let setID = try #require(freshStore.log.active?.completed.first?.id)
        #expect(freshStore.log.hasUntouchedDefaults)

        // 3. Pair & sync while workout is active.
        let freshCoord = TrainingSyncCoordinator(
            store: freshStore,
            vault: DeviceScopedVaultTransport(vault: vault, deviceId: "fresh-ios"),
            queueStore: freshPaths.queueStore,
            now: { fixedNow }
        )
        _ = try await freshCoord.sync()
        _ = try await freshCoord.sync() // A repeat sync must not reseed the starter gym.
        let after = try await snapshot()
        #expect(after.gyms == before.gyms)
        #expect(after.preferences == before.preferences)
        #expect(after.workouts.count == 2 && after.sets.count == 2)
        let uploaded = try #require(after.sets.first { $0.id == setID.uuidString.lowercased() })
        #expect(uploaded.workoutId == activeWorkoutID.uuidString.lowercased())
        #expect(uploaded.reps == 12)
        #expect(await vault.openConflictList().isEmpty)

        // Active workout on fresh phone is NOT interrupted or reset, while vault history is pulled.
        #expect(freshStore.log.active?.id == activeWorkoutID)
        #expect(freshStore.log.active?.completed.count == 1)
        #expect(freshStore.log.history.count == 1)
        #expect(freshStore.log.minutes == 45)
        #expect(freshStore.log.defaultSplit == .push)
        #expect(freshStore.log.weeklyGoal[.push] == 14)
    }
}

extension TrainingSyncEndToEndTests {
    @Test func offlineChoiceSurvivesRelaunchAndStaysWithItsVault() async throws {
        let paths = makeIsolatedPaths()
        let today = Self.fixedDate()
        let store = makeConfiguredStore(file: paths.logFile, clock: { today })
        let health = HealthV5Store()
        let key = E2EECrypto.generateKeypair()
        let credentials = SyncCredentials(baseURL: URL(string: "https://vault.example")!,
            deviceId: "phone", deviceToken: "fixture", vaultPubkeyHex: E2EECrypto.hexEncode(key.publicKey.rawRepresentation),
            devicePrivateKey: E2EECrypto.generateKeypair())
        let vault = DeviceScopedVaultTransport(vault: FullInMemoryTrainingVault(), deviceId: "phone")
        let inbox = VaultConflictInbox(credentials: credentials) { _ in throw URLError(.cannotFindHost) }
        let conflict = VaultConflict(conflictId: "match", entityId: "example", acceptedValue: "pair",
            incomingValue: "keep_separate", acceptedByDeviceId: "left", incomingByDeviceId: "right", status: "open")
        await inbox.updateCachedConflicts([conflict])
        let controller = TrainingSyncController(store: store, healthV5: health, vault: vault,
            conflictInbox: inbox, credentials: credentials, queueStore: paths.queueStore, now: { today })
        health.applyVaultSyncConflicts([conflict])
        #expect(await controller.resolveConflict(conflict, choice: .applyIncoming) == false)
        #expect(controller.outage?.since == today)
        #expect(health.snapshot.reviewCount == 0)
        #expect(health.snapshot.savedChoices == ["match"])
        controller.stop()
        let resumed = TrainingSyncCoordinator(store: store, vault: vault, queueStore: paths.queueStore,
            vaultFingerprint: "phone|" + credentials.vaultPubkeyHex)
        #expect(resumed.pendingChoices["match"] == .applyIncoming)
        let other = TrainingSyncCoordinator(store: store, vault: vault, queueStore: paths.queueStore,
            vaultFingerprint: "other")
        #expect(other.pendingChoices.isEmpty)
    }
}
