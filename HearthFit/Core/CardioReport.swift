import Foundation

/// Decisions use the same protected device-only store and opaque keys as import edits.
/// Keep suppressed records in memory for Undo, never in the training log.
struct ImportDecision: Codable, Equatable, Sendable {
    enum Choice: String, Codable, Sendable { case both, first, second, linked }
    var deleted = false
    var peer: String?
    var choice: Choice?

    static func counted(_ rows: [HealthWorkout], edits: [String: ImportedWorkoutUserEdits],
                        key: (UUID) -> String) -> [HealthWorkout] {
        let keyed = rows.map { (key($0.id), $0) }
        let present = Set(keyed.map { $0.0 })
        var hidden = Set<String>()
        for (id, _) in keyed {
            guard let decision = edits[id]?.decision else { continue }
            if decision.deleted { hidden.insert(id); continue }
            guard let peer = decision.peer, present.contains(peer),
                  edits[peer]?.decision?.deleted != true else { continue }
            switch decision.choice {
            case .first, .linked: hidden.insert(peer)
            case .second: hidden.insert(id)
            default: break
            }
        }
        return keyed.compactMap { hidden.contains($0.0) ? nil : $0.1 }
    }
}

extension HealthWorkout {
    var reportSource: String {
        if canonicalID != nil { return source }
        let name = WorkoutSourceName.resolve(identifier: rawSource ?? source, hkSourceName: source)
        return name.contains(".") || name.isEmpty ? "Apple Health" : name
    }

    func overlaps(_ other: Self) -> Bool {
        guard id != other.id, activity == other.activity, activity.isCardio,
              reportSource != other.reportSource else { return false }
        let overlap = min(endedAt, other.endedAt).timeIntervalSince(max(startedAt, other.startedAt))
        return overlap >= 0.8 * max(duration, other.duration)
    }
}

/// Only presentation fields cross into the bundled document. No IDs, notes or device names.
struct CardioReport: Encodable {
    struct Row: Encodable {
        let sec: Double
        let duration: Double
        let hr: Double?
    }
    struct Calories: Encodable {
        let value: Int
        let kind: String
        let fallbackApplied: Bool
    }
    let id, title, source, dateShort, dateFull, timeRange, unit: String
    let weekSuggestion: String?
    let isIndoor, isRide: Bool
    let durationSec, elapsed: Double
    let distanceMi: Double?
    let calories: Calories?
    let cadence, elevationFt, avg, peak, defaultRpe: Int?
    let cadenceUnit, duplicateSource, resolution, routeMode, offlineSavedAt: String?
    let beforeStrain, targetStrain, age, maxHr: Int
    let samples: [Int]
    let offsets: [Double]
    let zones, points: [[Double]]
    let splits: [String: [Row]]

    init(_ w: HealthWorkout, data: CardioWorkoutSamples, settings: HealthSettings,
         profile: StrengthProfile?, timeline: TodayTimelineSnapshot,
         duplicate: HealthWorkout?, choice: ImportDecision.Choice?, offline: Date?,
         week: WeekActivitySummary) {
        weekSuggestion = week.suggestion?.rawValue
        id = offline == nil ? "workout" : "offline"
        offlineSavedAt = offline?.formatted(date: .omitted, time: .shortened)
        let maxRate = ResolvedMaxHeartRate.resolve(healthSettings: settings, strengthProfile: profile)
        var defaults = settings
        defaults.maxHeartRateBpm = nil
        age = ResolvedMaxHeartRate.resolve(healthSettings: defaults, strengthProfile: profile).ageUsed ?? 30
        maxHr = maxRate.bpm
        let preferred = DistanceUnit.resolve(healthSettings: settings)
        unit = preferred.shortLabel
        func detail(_ u: DistanceUnit) -> CardioWorkoutDetail {
            CardioWorkoutDetailBuilder.build(workout: w, samples: data, options: .init(unit: u, maxHeartRate: maxRate))
        }
        let miles = detail(.miles)
        let km = detail(.kilometers)
        splits = Dictionary(uniqueKeysWithValues: [miles, km].map { item in
            (item.unit.shortLabel, (item.paceAndSplits?.splits ?? []).compactMap { split -> Row? in
                guard let pace = split.paceSecondsPerUnit, pace > 0 else { return nil }
                return Row(sec: pace, duration: split.durationSeconds, hr: split.averageHeartRateBpm)
            })
        })
        isRide = miles.summary.prefersSpeed
        isIndoor = w.indoor == true || w.title.localizedCaseInsensitiveContains("indoor")
            || w.title.localizedCaseInsensitiveContains("treadmill")
        switch w.activity {
        case .run: title = isIndoor ? "Treadmill" : "Outdoor run"
        case .ride: title = isIndoor ? "Indoor ride" : "Outdoor ride"
        default: title = w.title
        }
        source = w.reportSource
        duplicateSource = duplicate?.reportSource
        resolution = choice?.rawValue
        dateShort = w.startedAt.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day())
        dateFull = w.startedAt.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day().year())
        timeRange = (w.startedAt..<w.endedAt).formatted(.interval.hour().minute())
        durationSec = miles.summary.durationSeconds
        elapsed = max(1, w.endedAt.timeIntervalSince(w.startedAt))
        distanceMi = miles.summary.distanceMeters.map { $0 / DistanceUnit.miles.metersPerUnit }
        calories = miles.summary.calories.map { c in
            Calories(value: Int(c.kilocalories.rounded()), kind: c.kind == .activePartial ? "active (partial)" : c.kind.rawValue,
                     fallbackApplied: c.kind == .total && c.fallbackReason != nil && c.fallbackReason != .activeMissing)
        }
        let extra = miles.supplementalMetrics
        cadence = extra?.cadence.map { Int($0.average.rounded()) }
        cadenceUnit = extra?.cadence?.unit.shortLabel
        elevationFt = extra?.elevationGainMeters.map { Int(($0 / 0.3048).rounded()) }
        let heart = miles.heartRate
        samples = heart?.series.map { Int($0.bpm.rounded()) } ?? []
        offsets = heart?.series.map(\.offsetSeconds) ?? []
        avg = heart?.averageBpm.map { Int($0.rounded()) }
        peak = heart?.hasChart == true || w.maximumHeartRate != nil ? heart.map { Int($0.peakBpm.rounded()) } : nil
        zones = (heart?.zones.isEmpty == false ? heart?.zones : w.heartRateZones)?.map { [$0.durationSeconds, $0.fraction] } ?? []
        defaultRpe = w.canonicalEffort ?? w.review?.effort
        beforeStrain = Int(timeline.pastItems.filter { $0.time < w.startedAt && $0.importedWorkoutId != w.id }
            .reduce(0.0) { $0 + $1.strainContribution }.rounded())
        targetStrain = Int(timeline.scorecard.strainTarget.rounded())
        if case .available(let route) = data.routeAvailability, route.count > 1, !isIndoor {
            let step = max(1, (route.count + 1999) / 2000)
            points = route.enumerated().compactMap { i, p in
                i % step == 0 || i == route.count - 1 ? [p.offsetSeconds, p.latitude, p.longitude] : nil
            }
            routeMode = "map"
        } else {
            points = []
            routeMode = isIndoor ? nil : offline != nil ? "offline" :
                data.routeAvailability == .requiresForegroundConsent ? "route-off" : nil
        }
    }
}
