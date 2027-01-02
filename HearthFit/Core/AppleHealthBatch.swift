import Foundation
import HealthKit

extension AppleReadType {
    var metric: (id: String, unit: String) {
        switch self {
        case .workout: ("workout", "session")
        case .workoutEffortScore: ("workout_effort_score", "score")
        case .estimatedWorkoutEffortScore: ("estimated_workout_effort_score", "score")
        case .route: ("workout_route", "route")
        case .sleepAnalysis: ("sleep", "session")
        case .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD: ("hrv", "ms")
        case .restingHeartRate: ("resting_heart_rate", "bpm")
        case .heartRate: ("heart_rate", "bpm")
        case .heartRateRecoveryOneMinute: ("heart_rate_recovery_one_minute", "bpm")
        case .respiratoryRate: ("respiratory_rate", "breaths/min")
        case .oxygenSaturation: ("oxygen_saturation", "percent")
        case .appleSleepingWristTemperature: ("skin_temperature", "degC")
        case .bodyTemperature: ("body_temperature", "degC")
        case .vo2Max: ("vo2_max", "ml/kg/min")
        case .bloodPressureSystolic, .bloodPressureDiastolic: ("blood_pressure", "mmHg")
        case .bodyMass: ("body_mass", "kg")
        case .bodyFatPercentage: ("body_fat_percentage", "percent")
        case .leanBodyMass: ("lean_body_mass", "kg")
        case .activeEnergyBurned: ("active_energy_burned", "kcal")
        case .basalEnergyBurned: ("basal_energy_burned", "kcal")
        case .stepCount: ("steps", "count")
        case .distanceWalkingRunning, .distanceCycling, .distanceSwimming: ("distance", "m")
        case .flightsClimbed: ("flights_climbed", "floors")
        case .appleExerciseTime: ("activity_intensity", "min")
        case .runningSpeed, .cyclingSpeed: ("speed", "m/s")
        case .runningPower, .cyclingPower: ("power", "W")
        case .cyclingCadence: ("cycling_cadence", "rpm")
        }
    }

    var family: String {
        switch self {
        case .workout: "workouts"
        case .route: "routes"
        case .sleepAnalysis: "sleep_sessions"
        case .heartRateVariabilityRMSSD, .heartRateVariabilitySDNN: "hrv_samples"
        case .restingHeartRate: "rhr_samples"
        case .heartRate: "heart_rate_samples"
        case .bodyMass, .leanBodyMass, .bodyFatPercentage, .bloodPressureSystolic, .bloodPressureDiastolic:
            "body_samples"
        case .respiratoryRate, .oxygenSaturation, .bodyTemperature, .appleSleepingWristTemperature,
             .vo2Max, .heartRateRecoveryOneMinute, .workoutEffortScore, .estimatedWorkoutEffortScore:
            "vital_samples"
        default: "activity_samples"
        }
    }
}

extension AppleObservation {
    func row(sourceRevision: Int = 1) throws -> [String: Any] {
        var fields: [String: Any] = [
            "origin_record_id": id, "device_id": device, "originating_app": source,
            "source_revision": max(1, sourceRevision), "start_zone_offset_sec": zone.secondsFromGMT(for: start),
            "end_zone_offset_sec": zone.secondsFromGMT(for: end)
        ]
        fields["device_kind"] = product
        switch payload {
        case .quantity(let value):
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = zone
            fields["recorded_date"] = VaultTrendsDateFormat.formatDay(start, calendar: calendar)
            fields["recorded_at_ms"] = start.healthMilliseconds
            fields["zone_offset_sec"] = zone.secondsFromGMT(for: start)
            fields["tz_name"] = zone.identifier
            fields["recording_method"] = manual.map { $0 ? "manual" : "automatic" } ?? "unknown"
            switch kind {
            case .heartRateVariabilityRMSSD, .heartRateVariabilitySDNN:
                fields["method"] = kind.valueKind
                fields["value_ms"] = value
            case .heartRate:
                fields["sample_time"] = start.ISO8601Format(Date.ISO8601FormatStyle(includingFractionalSeconds: true))
                fields["bpm"] = value
            case .restingHeartRate:
                fields["bpm"] = value
            default:
                fields["end_at_ms"] = end.healthMilliseconds
                fields["metric_type"] = kind.metric.id
                fields["unit"] = kind.metric.unit
                fields["value_kind"] = kind.valueKind ?? "point"
                if kind.family == "activity_samples" {
                    let format = Date.ISO8601FormatStyle(includingFractionalSeconds: true)
                    fields["start_time"] = start.ISO8601Format(format)
                    fields["end_time"] = end.ISO8601Format(format)
                    fields["real_value"] = value
                    if let subtype = kind.valueKind { fields["metadata"] = ["value_kind": subtype] }
                } else {
                    fields["value"] = value
                }
            }
        case .workout(let type, let indoor, let seconds, let distance, let energy, let totalEnergy, let averageHR, let maximumHR):
            let name = HKWorkoutActivityType(rawValue: type)?.vaultActivity ?? "other"
            fields["is_indoor"] = indoor
            fields["raw_activity_type"] = name
            fields["title"] = name
            fields["start_time"] = start.ISO8601Format()
            fields["end_time"] = end.ISO8601Format()
            fields["elapsed_duration_sec"] = Int(end.timeIntervalSince(start))
            fields["active_duration_sec"] = Int(seconds)
            fields["reported_distance_m"] = distance
            fields["active_calories_kcal"] = energy
            fields["total_calories_kcal"] = totalEnergy
            fields["avg_hr_bpm"] = averageHR
            fields["max_hr_bpm"] = maximumHR
            fields["route_status"] = "none"
        case .sleep: throw AppleImportError.invalidSample
        }
        return fields
    }
}

extension HKWorkoutActivityType {
    var vaultActivity: String {
        switch self {
        case .running: "running"
        case .walking: "walking"
        case .hiking: "hiking"
        case .cycling: "cycling"
        case .swimming: "swimming"
        case .traditionalStrengthTraining: "traditionalStrengthTraining"
        case .functionalStrengthTraining: "functionalStrengthTraining"
        case .coreTraining: "coreTraining"
        case .highIntensityIntervalTraining, .crossTraining: "hiit"
        case .rowing: "rowing"
        case .yoga: "yoga"
        case .pilates: "pilates"
        case .flexibility: "flexibility"
        case .elliptical: "elliptical"
        case .stairClimbing: "stairClimbing"
        default: "other"
        }
    }
}

struct AppleHealthBatch {
    let batchID = UUID().uuidString
    let path: String
    let body: Data
    let count: Int
    let kind: AppleReadType

    init(kind: AppleReadType, observations: [AppleObservation], removed: [UUID],
         cursor: inout AppleCursor, sourceRevision: Int = 1) throws {
        self.kind = kind
        var request: [String: Any] = ["batch_id": kind == .heartRate && cursor.history?.finished == false ? "bulk-v1/" + batchID : batchID]
        var rows: [[String: Any]]
        path = kind == .workout ? "/api/v1/sync/push" : "/api/v1/sync/canonical/health"
        switch kind {
        case .route: throw AppleImportError.invalidSample
        case .sleepAnalysis:
            var index = cursor.sleep ?? AppleSleepIndex()
            let intervals = try observations.map { item -> AppleSleepInterval in
                guard case .sleep(let stage) = item.payload else { throw AppleImportError.invalidSample }
                return AppleSleepInterval(id: item.id, device: item.device, product: item.product, source: item.source,
                                          start: item.start, end: item.end, zone: item.zone, stage: stage, zoneSupplied: item.zoneSupplied)
            }
            rows = index.update(intervals, removing: removed)
            cursor.sleep = index
        case .workout:
            request["pushed_at"] = Date().ISO8601Format()
            request["deletions"] = removed.map { ["entity_type": "workout", "origin_record_id": $0.uuidString] }
            rows = try observations.map { try $0.row(sourceRevision: sourceRevision) }
        default:
            rows = try observations.map { try $0.row(sourceRevision: sourceRevision) }
            for id in removed {
                var tombstone: [String: Any] = ["origin_record_id": id.uuidString, "source_revision": 2, "is_deleted": true,
                                                "metric_type": kind.metric.id, "value_kind": kind.valueKind ?? "point"]
                if kind == .heartRateVariabilitySDNN || kind == .heartRateVariabilityRMSSD || kind == .restingHeartRate {
                    // Legacy mandatory wire fields are ignored on deletion.
                    tombstone["method"] = kind.valueKind
                    tombstone["recorded_date"] = ""
                    tombstone["recorded_at_ms"] = 0
                    tombstone[kind == .restingHeartRate ? "bpm" : "value_ms"] = 0
                }
                rows.append(tombstone)
            }
        }
        request[kind.family] = rows
        count = rows.count + (kind == .workout ? removed.count : 0)
        body = try JSONSerialization.data(withJSONObject: request)
    }

    func send(using transport: AppleVaultTransport) async throws {
        guard count > 0 else { return }
        let data = try await transport.perform(path: path, body: body, recordCount: count)
        guard let response = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw AppleImportError.rejected
        }
        if kind == .workout {
            guard response["batch_id"] as? String == batchID else { throw AppleImportError.rejected }
        } else {
            let accounted = response.reduce(0) { sum, entry in
                guard entry.key.hasPrefix("accepted_") || ["ignored_stale", "blocked_tombstoned"].contains(entry.key)
                else { return sum }
                return sum + (entry.value as? Int ?? 0)
            }
            guard response["read_only_health"] as? Bool == true, accounted >= count else { throw AppleImportError.rejected }
        }
        let accepted = response.reduce(0) { sum, entry in
            entry.key.hasPrefix("accepted_") ? sum + (entry.value as? Int ?? 0) : sum
        }
        await transport.onReceipt?(count, min(count, max(0, accepted)))
    }
}

extension AppleCursor {
    /// Construct the next cursor on a copy. In particular, a failed sleep
    /// upload must not advance the interval index or suppress the retry.
    func uploading(_ records: [AppleObservation], removed: [UUID], kind: AppleReadType,
                   anchor: Data, sourceRevision: Int, using transport: AppleVaultTransport) async throws -> Self {
        var next = try await sending(records, removed: removed, kind: kind,
                                     sourceRevision: sourceRevision, using: transport)
        next.acknowledge(anchor: anchor, count: records.count + removed.count, kind: kind)
        return next
    }

    // A queued local page needs the same split and retry guarantees without
    // advancing a HealthKit anchor. Preserve aliases only after all receipts.
    func sending(_ records: [AppleObservation], removed: [UUID], kind: AppleReadType,
                 sourceRevision: Int, using transport: AppleVaultTransport) async throws -> Self {
        var next = self
        var items = records[...]
        var deletions = removed[...]
        var limit = max(1, items.count + deletions.count)
        while !items.isEmpty || !deletions.isEmpty {
            try Task.checkCancellation()
            let part = items.prefix(limit)
            let removedPart = deletions.prefix(limit - part.count)
            var candidate = next
            let encodeStart = ContinuousClock.now
            let batch = try AppleHealthBatch(kind: kind, observations: Array(part), removed: Array(removedPart),
                                             cursor: &candidate, sourceRevision: sourceRevision)
            ImportTiming.encode.record(since: encodeStart, count: batch.count)
            do {
                for attempt in 0...3 {
                    do {
                        try await batch.send(using: transport)
                        break
                    } catch BatchTransportError.busy where attempt < 3 {
                        // Retry the same stable batch ID with a fresh seal.
                        try await Task.sleep(for: BackfillRetry.delay(milliseconds: 250 << attempt))
                    }
                }
            } catch BatchTransportError.tooLarge where limit > 1 {
                limit /= 2
                continue
            }
            next = candidate
            items = items.dropFirst(part.count)
            deletions = deletions.dropFirst(removedPart.count)
        }
        try Task.checkCancellation()
        return next
    }
}
