import Foundation

/// Single tunable configuration table for automatic workout rating (#93).
///
/// All effort mapping thresholds, MET defaults, and activity→muscle weights live
/// here so tuning requires editing only one constant.
enum WorkoutAutoRatingConfig {
    /// Fixed Edwards TRIMP → effort (1–10) mapping table.
    /// Edwards TRIMP = Σ (minutes in HR zone z × z) for z ∈ 1...5.
    /// Each entry specifies the inclusive lower TRIMP bound for that effort level.
    static let edwardsTrimpEffortTable: [(minTrimp: Double, effort: Int)] = [
        (0.0, 1),
        (15.0, 2),
        (35.0, 3),
        (60.0, 4),
        (90.0, 5),
        (125.0, 6),
        (160.0, 7),
        (200.0, 8),
        (250.0, 9),
        (310.0, 10),
    ]

    /// Fallback MET-minutes (durationMinutes × activity MET) → effort (1–10) table
    /// used when no heart rate samples or HR summary are available.
    static let metMinutesEffortTable: [(minMetMinutes: Double, effort: Int)] = [
        (0.0, 1),
        (60.0, 2),
        (120.0, 3),
        (180.0, 4),
        (250.0, 5),
        (330.0, 6),
        (420.0, 7),
        (520.0, 8),
        (640.0, 9),
        (780.0, 10),
    ]

    /// Default MET (Metabolic Equivalent of Task) by activity type for no-HR fallback.
    static let activityMetDefaults: [HealthWorkout.Activity: Double] = [
        .run: 9.8,
        .swim: 8.0,
        .row: 7.5,
        .ride: 7.5,
        .mixed: 7.0,
        .legs: 6.5,
        .upper: 5.5,
        .strength: 5.0,
        .core: 4.0,
        .walk: 3.5,
        .other: 2.8,
    ]

    /// Activity-type → muscle map covering 12 canonical workout types.
    /// Each activity lists the primary muscles loaded by that movement pattern.
    enum ActivityProfileKey: String, CaseIterable, Equatable, Sendable {
        case run
        case walk
        case ride
        case row
        case swim
        case hike
        case stairs
        case elliptical
        case upperCardio
        case hiit
        case core
        case strength
        case yoga
    }

    static let activityMuscleMap: [ActivityProfileKey: [Muscle]] = [
        .run: [.quads, .glutes, .hamstrings, .calves],
        .walk: [.quads, .glutes, .hamstrings, .calves],
        .ride: [.quads, .glutes, .hamstrings, .calves],
        .row: [.back, .biceps, .quads, .glutes, .hamstrings, .core],
        .swim: [.shoulders, .back, .triceps, .chest, .core, .quads],
        .hike: [.quads, .glutes, .hamstrings, .calves],
        .stairs: [.quads, .glutes, .hamstrings, .calves],
        .elliptical: [.quads, .glutes, .hamstrings, .calves],
        .upperCardio: [.shoulders, .triceps, .biceps, .back, .core],
        .hiit: Muscle.allCases,
        .core: [.core],
        .strength: [],
        .yoga: [],
    ]

    static func profileKey(for activity: HealthWorkout.Activity, title: String? = nil) -> ActivityProfileKey {
        let lowerTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        switch activity {
        case .run: return .run
        case .walk: return .walk
        case .ride: return .ride
        case .row: return .row
        case .swim: return .swim
        case .legs:
            if lowerTitle.contains("stair") || lowerTitle.contains("step") { return .stairs }
            if lowerTitle.contains("elliptical") { return .elliptical }
            return .hike
        case .upper: return .upperCardio
        case .mixed: return .hiit
        case .core: return .core
        case .strength: return .strength
        case .other: return .yoga
        }
    }

    static func effort(forTrimp trimp: Double) -> Int {
        guard trimp.isFinite, trimp > 0 else { return 1 }
        var matched = 1
        for entry in edwardsTrimpEffortTable where trimp >= entry.minTrimp {
            matched = entry.effort
        }
        return matched
    }

    static func effort(forMetMinutes metMinutes: Double) -> Int {
        guard metMinutes.isFinite, metMinutes > 0 else { return 1 }
        var matched = 1
        for entry in metMinutesEffortTable where metMinutes >= entry.minMetMinutes {
            matched = entry.effort
        }
        return matched
    }

    static func defaultMet(for activity: HealthWorkout.Activity) -> Double {
        activityMetDefaults[activity] ?? 3.5
    }
}

enum WorkoutRatingMethod: String, Codable, Equatable, Sendable {
    case heartRateTrimp
    case heartRateSummary
    case metFallback
    case loggedStrengthSets
    case manualEdit
}

/// One-tap post-session feel adjustment for strength sessions (#93 rule 4).
enum SessionFeelAdjustment: String, CaseIterable, Equatable, Sendable {
    case easier
    case asRated
    case harder

    var label: String {
        switch self {
        case .easier: "Easier"
        case .asRated: "As rated"
        case .harder: "Harder"
        }
    }

    var effortDelta: Int {
        switch self {
        case .easier: -2
        case .asRated: 0
        case .harder: 2
        }
    }

    func apply(to baseEffort: Int) -> Int {
        min(10, max(1, baseEffort + effortDelta))
    }
}

/// Automatic (or manually overridden) workout effort, §11 strain contribution, and muscle load.
struct WorkoutAutoRating: Codable, Equatable, Sendable {
    let effort: Int
    let method: WorkoutRatingMethod
    let isEdited: Bool
    /// Raw Edwards TRIMP score when computed from HR zones/summary; nil for MET/strength/manual.
    let trimpScore: Double?
    /// Raw MET-minutes when computed via MET fallback; nil otherwise.
    let metMinutes: Double?
    /// §11 strain contribution: activeMinutes × effort / 5.0.
    let strainContribution: Double
    /// Un-decayed per-muscle fatigue points at workout completion (fed into 48h linear decay).
    let muscleLoad: [Muscle: Double]

    var effortFactor: Double {
        1.0 + Double(effort - 5) * 0.08
    }

    var methodLabel: String {
        switch method {
        case .heartRateTrimp: "Heart rate zones"
        case .heartRateSummary: "Heart rate"
        case .metFallback: "Estimated without heart rate"
        case .loggedStrengthSets: "Logged sets & RIR"
        case .manualEdit: "Edited"
        }
    }

    var rowTitle: String {
        isEdited ? "Edited · Edit" : "Auto-rated · Edit"
    }

    var summaryLine: String {
        "Effort \(effort)/10 · \(methodLabel)"
    }
}

/// Pure, deterministic workout auto-rater reusing #87 HR zones and §11 strain formulas.
enum WorkoutAutoRater {
    /// Standard §11 strain formula: `activeMinutes × effort / 5.0`.
    static func strainContribution(durationSeconds: Double, effort: Int) -> Double {
        guard durationSeconds.isFinite, durationSeconds > 0 else { return 0 }
        let clampedEffort = min(10, max(1, effort))
        return (durationSeconds / 60.0) * Double(clampedEffort) / 5.0
    }

    /// Computes Edwards TRIMP from #87 HR zone buckets: `Σ (zoneMinutes × zoneNumber)`.
    static func edwardsTrimp(from zones: [HeartRateZoneBucket]) -> Double {
        zones.reduce(0.0) { total, bucket in
            guard bucket.durationSeconds.isFinite, bucket.durationSeconds > 0 else { return total }
            return total + (bucket.durationSeconds / 60.0) * Double(bucket.zone.rawValue)
        }
    }

    /// Computes effort, §11 strain, and muscle load for an imported workout.
    /// Manual `workout.review?.effort` always takes precedence over automatic estimates
    /// and is marked `isEdited = true` so later re-imports never overwrite it.
    static func rate(
        workout: HealthWorkout,
        heartRateSamples: [HeartRateSample] = [],
        maxHeartRate: ResolvedMaxHeartRate = .resolve()
    ) -> WorkoutAutoRating {
        let durationSeconds = workout.duration.isFinite && workout.duration > 0
            ? workout.duration
            : max(0.0, workout.endedAt.timeIntervalSince(workout.startedAt))

        // 1. Respect manual review override if present.
        if let editedEffort = workout.review?.effort, (1...10).contains(editedEffort) {
            let muscles = muscleLoadForImported(
                workout: workout,
                durationSeconds: durationSeconds,
                effort: editedEffort
            )
            return WorkoutAutoRating(
                effort: editedEffort,
                method: .manualEdit,
                isEdited: true,
                trimpScore: nil,
                metMinutes: nil,
                strainContribution: strainContribution(durationSeconds: durationSeconds, effort: editedEffort),
                muscleLoad: muscles
            )
        }

        // 2. If full HR samples exist in the workout window, reuse #87's zone bucketing for Edwards TRIMP.
        if !heartRateSamples.isEmpty {
            let detail = CardioWorkoutDetailBuilder.build(
                workout: workout,
                samples: CardioWorkoutSamples(heartRateSamples: heartRateSamples),
                options: .init(maxHeartRate: maxHeartRate, now: workout.endedAt)
            )
            if let zones = detail.heartRate?.zones, detail.heartRate?.hasZones == true {
                let trimp = edwardsTrimp(from: zones)
                let effort = WorkoutAutoRatingConfig.effort(forTrimp: trimp)
                let muscles = muscleLoadForImported(
                    workout: workout,
                    durationSeconds: durationSeconds,
                    effort: effort
                )
                return WorkoutAutoRating(
                    effort: effort,
                    method: .heartRateTrimp,
                    isEdited: false,
                    trimpScore: trimp,
                    metMinutes: nil,
                    strainContribution: strainContribution(durationSeconds: durationSeconds, effort: effort),
                    muscleLoad: muscles
                )
            }
        }

        // 3. Summary HR (averageHeartRate / maximumHeartRate) without full sample series.
        if let avgHr = workout.averageHeartRate, avgHr.isFinite, avgHr >= 30, avgHr <= 260, durationSeconds > 0 {
            let avgZone = Double(maxHeartRate.zone(for: avgHr).rawValue)
            let effectiveZone: Double
            if let peakHr = workout.maximumHeartRate, peakHr.isFinite, peakHr >= avgHr, peakHr <= 260 {
                let peakZone = Double(maxHeartRate.zone(for: peakHr).rawValue)
                effectiveZone = avgZone * 0.8 + peakZone * 0.2
            } else {
                effectiveZone = avgZone
            }
            let trimp = (durationSeconds / 60.0) * effectiveZone
            let effort = WorkoutAutoRatingConfig.effort(forTrimp: trimp)
            let muscles = muscleLoadForImported(
                workout: workout,
                durationSeconds: durationSeconds,
                effort: effort
            )
            return WorkoutAutoRating(
                effort: effort,
                method: .heartRateSummary,
                isEdited: false,
                trimpScore: trimp,
                metMinutes: nil,
                strainContribution: strainContribution(durationSeconds: durationSeconds, effort: effort),
                muscleLoad: muscles
            )
        }

        // 4. No-HR fallback: durationMinutes × activity-type MET default.
        let met = WorkoutAutoRatingConfig.defaultMet(for: workout.activity)
        let metMins = max(0.0, (durationSeconds / 60.0) * met)
        let effort = WorkoutAutoRatingConfig.effort(forMetMinutes: metMins)
        let muscles = muscleLoadForImported(
            workout: workout,
            durationSeconds: durationSeconds,
            effort: effort
        )
        return WorkoutAutoRating(
            effort: effort,
            method: .metFallback,
            isEdited: false,
            trimpScore: nil,
            metMinutes: metMins,
            strainContribution: strainContribution(durationSeconds: durationSeconds, effort: effort),
            muscleLoad: muscles
        )
    }

    /// Auto-rates a local Hearth Fit strength session from logged sets, reps, load, and RIR/RPE.
    /// Manual `session.review?.effort` always wins when present.
    static func rate(session: TrainingSession) -> WorkoutAutoRating {
        let durationSeconds = session.elapsed
        let working = session.workingSets
        let setsToEvaluate = working.isEmpty ? session.completed : working

        let baseAutoEffort: Int = {
            guard !setsToEvaluate.isEmpty else { return 1 }
            let rirs = working.compactMap(\.repsInReserve)
            if !rirs.isEmpty {
                // Weighted RPE from logged RIR, gently adjusted for session volume.
                let avgRpe = Double(rirs.reduce(0) { $0 + (10 - $1) }) / Double(rirs.count)
                let volumeNudge: Double
                if working.count < 4 {
                    volumeNudge = -1.0
                } else if working.count >= 16 {
                    volumeNudge = 1.0
                } else {
                    volumeNudge = 0.0
                }
                return min(10, max(1, Int((avgRpe + volumeNudge).rounded())))
            }

            // No RIR entered: derive from working sets, reps, and load presence.
            let totalReps = setsToEvaluate.reduce(0) { $0 + $1.actual.reps }
            let weightedSets = setsToEvaluate.filter { $0.actual.load > 0 }.count
            let loadBonus = Double(weightedSets) * 0.25
            let rawScore = 3.0 + Double(setsToEvaluate.count) * 0.3 + Double(totalReps) / 120.0 + loadBonus
            return min(10, max(1, Int(rawScore.rounded())))
        }()

        let isEdited = session.review?.effort != nil
        let effort = session.review?.effort ?? baseAutoEffort
        let effortFactor = 1.0 + Double(effort - 5) * 0.08

        var muscleLoad: [Muscle: Double] = [:]
        for set in working {
            let contribution = Double(10 - (set.repsInReserve ?? 2)) * effortFactor
            muscleLoad[set.exercise.muscle, default: 0.0] += contribution
        }

        return WorkoutAutoRating(
            effort: effort,
            method: isEdited ? .manualEdit : .loggedStrengthSets,
            isEdited: isEdited,
            trimpScore: nil,
            metMinutes: nil,
            strainContribution: strainContribution(durationSeconds: durationSeconds, effort: effort),
            muscleLoad: muscleLoad
        )
    }

    /// Creates a `WorkoutReview` applying the one-tap post-session feel adjustment.
    /// Returns `nil` for `.asRated` so dismissing/confirming leaves the auto value without an override.
    static func reviewForFeelAdjustment(
        _ adjustment: SessionFeelAdjustment,
        session: TrainingSession
    ) -> WorkoutReview? {
        guard adjustment != .asRated else { return nil }
        let auto = rate(session: session)
        var review = session.review ?? WorkoutReview.prefill(for: session)
        review.effort = adjustment.apply(to: auto.effort)
        return review
    }

    static func muscleLoadForImported(
        workout: HealthWorkout,
        durationSeconds: Double,
        effort: Int
    ) -> [Muscle: Double] {
        let focus = workout.review?.muscles ?? []
        let profileKey = WorkoutAutoRatingConfig.profileKey(for: workout.activity, title: workout.title)
        let mapped = WorkoutAutoRatingConfig.activityMuscleMap[profileKey] ?? workout.activity.muscles
        let affected = focus.isEmpty ? mapped : focus
        guard !affected.isEmpty, durationSeconds > 0 else { return [:] }

        let rate = workout.review?.focusTitle == nil
            ? workout.activity.pointsPerHour
            : HealthWorkout.Activity.strength.pointsPerHour
        let effortFactor = 1.0 + Double(min(10, max(1, effort)) - 5) * 0.08
        let points = min(40.0, rate * (durationSeconds / 3600.0) * effortFactor)
        guard points > 0 else { return [:] }

        var result = Dictionary(uniqueKeysWithValues: affected.map { ($0, points) })
        workout.review?.applyFeelings(to: &result, remaining: 1.0)
        return result
    }
}
