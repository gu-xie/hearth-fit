import CryptoKit
import Foundation
import HealthKit

enum ReplicaSources {
    static func label(_ ecosystem: String) -> String {
        switch ecosystem {
        case "hearth_fit": "Hearth Fit"
        case "apple_health": "Apple Health"
        case "health_connect": "Health Connect"
        default: ecosystem
        }
    }

    static func display(_ sources: [String]) -> String {
        Set(sources).sorted().map(label).joined(separator: " · ")
    }

    /// SwiftUI's existing selection type is UUID. The canonical key remains
    /// opaque and is retained on the workout for decisions and replacements.
    static func selection(_ id: String) -> UUID {
        let digest = SHA256.hash(data: Data(id.utf8))
        return digest.withUnsafeBytes { UUID(uuid: $0.loadUnaligned(as: uuid_t.self)) }
    }

    static func activity(_ subtype: String) -> HealthWorkout.Activity {
        switch subtype {
        case "run", "running", "treadmill_running": .run
        case "walk", "walking": .walk
        case "hike", "hiking", "stairClimbing", "stair_climbing", "elliptical": .legs
        case "cycling", "biking", "indoor_cycling", "ride": .ride
        case "swimming", "swim": .swim
        case "rowing", "row": .row
        case "strength", "traditional_strength", "functional_strength", "traditionalStrengthTraining",
             "functionalStrengthTraining", "strength_training": .strength
        case "core", "core_training", "coreTraining": .core
        case "hiit", "high_intensity_interval_training": .mixed
        default: .other
        }
    }
}

extension AppleObservation {
    var pendingWorkout: HealthWorkout? {
        guard case let .workout(type, indoor, seconds, distance, energy, _, mean, peak) = payload,
              let uuid = UUID(uuidString: id) else { return nil }
        let name = HKWorkoutActivityType(rawValue: type)?.vaultActivity ?? "other"
        return HealthWorkout(id: uuid, title: name.capitalized, activity: ReplicaSources.activity(name),
            source: "Apple Health", startedAt: start, endedAt: end, duration: seconds, distanceMeters: distance,
            kilocalories: energy, indoor: indoor, pendingSource: "apple_health",
            averageHeartRate: mean, maximumHeartRate: peak)
    }
}

extension ReplicaWorkout {
    var sessionKey: String? { sources.first(where: { $0.ecosystem == "hearth_fit" })?.originRecordId }
    var sourceLabel: String { ReplicaSources.display(sources.map(\.ecosystem)) }
    var start: Date { Date(timeIntervalSince1970: Double(startMs) / 1000) }
    var end: Date { Date(timeIntervalSince1970: Double(endMs) / 1000) }
    var duration: Double { Double(activeMs) / 1000 }

    func display(id: String, session: UUID?) -> HealthWorkout {
        HealthWorkout(id: ReplicaSources.selection(id), title: title ?? subtype.replacingOccurrences(of: "_", with: " ").capitalized,
            activity: ReplicaSources.activity(subtype), source: sourceLabel,
            startedAt: start, endedAt: end, duration: duration,
            distanceMeters: distanceMm.map { Double($0) / 1000 }, kilocalories: activeEnergyMkcal.map { Double($0) / 1000 },
            canonicalID: id, linkedSessionID: session, canonicalEffort: effort,
            canonicalSets: sets, canonicalTrainingID: sessionKey,
            heartRateSources: hr.ecosystems.isEmpty ? nil : ReplicaSources.display(hr.ecosystems),
            averageHeartRate: hr.meanBpm.map(Double.init), maximumHeartRate: hr.peakBpm.map(Double.init),
            effortScore: Double(effort))
    }

    /// Only the editable plan and review come from the training log. Identity,
    /// set membership, weights, reps and duration belong to the published row.
    func session(local: TrainingSession?) -> TrainingSession? {
        guard let key = sessionKey, !sets.isEmpty else { return nil }
        let id = UUID(uuidString: key) ?? ReplicaSources.selection("training:" + key)
        var gym = local?.plan.gym ?? Gym(name: "Hearth Fit", equipment: [], unit: .kg)
        if local == nil { gym.id = ReplicaSources.selection("training-gym:" + key) }
        let completed: [LoggedSet] = sets.compactMap { lift in
            guard let exercise = Exercise(rawValue: lift.exercise) ?? Exercise.allCases.first(where: {
                $0.title.caseInsensitiveCompare(lift.exercise) == .orderedSame
            }), let reps = lift.reps else { return nil }
            let kg = Double(lift.weightG ?? 0) / 1000
            return LoggedSet(id: UUID(uuidString: lift.id) ?? ReplicaSources.selection(lift.id), exercise: exercise,
                actual: SetTarget(load: WeightUnit.kg.convert(kg, to: gym.unit), reps: reps),
                repsInReserve: nil, loggedAt: start)
        }
        // Unknown exercise vocabulary remains inspectable in workout details.
        guard completed.count == sets.count else { return nil }
        let grouped = Dictionary(grouping: completed, by: \.exercise)
        let lifts = Exercise.allCases.compactMap { exercise in
            grouped[exercise].map { PlannedLift(exercise: exercise, sets: $0.map(\.actual)) }
        }
        let plan = WorkoutPlan(gym: gym, split: local?.plan.split ?? .full,
                               minutes: Int(activeMs / 60000), lifts: lifts)
        return TrainingSession(syncedID: id, plan: plan, startedAt: start, completed: completed, preparedSet: nil,
            restStartedAt: nil, restUntil: nil, finishedAt: start.addingTimeInterval(duration), review: local?.review)
    }
}
