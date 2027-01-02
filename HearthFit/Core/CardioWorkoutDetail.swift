import Foundation

/// Human-readable app name resolver for imported workouts across Health Connect
/// (Android package names) and Apple Health (bundle IDs, HKSource names, and devices).
enum WorkoutSourceName {
    private static let exactMap: [String: String] = [
        // Fitbit
        "com.fitbit.fitbitmobile": "Fitbit",
        "com.fitbit.fitbit": "Fitbit",

        // Pixel Watch / Wear OS
        "com.google.android.wearable.fitbit": "Pixel Watch",
        "com.google.android.apps.wear.companion": "Pixel Watch",
        "com.google.android.wearable.healthservices": "Pixel Watch",
        "com.google.android.apps.pixel.watch": "Pixel Watch",

        // Peloton
        "com.onepeloton.callisto": "Peloton",
        "com.onepeloton.peloton": "Peloton",
        "com.peloton.onepeloton": "Peloton",

        // Apple Watch / Apple Fitness / Apple Health
        "com.apple.sessiontrackerapp": "Apple Watch",

        // Garmin
        "com.garmin.android.apps.connectmobile": "Garmin",
        "com.garmin.connect.mobile": "Garmin",

        // Strava
        "com.strava": "Strava",
        "com.strava.stravaride": "Strava",

        // Samsung Health
        "com.sec.android.app.shealth": "Samsung Health",
        "com.samsung.android.app.shealth": "Samsung Health",
        "com.samsung.shealth": "Samsung Health",
        "com.samsung.android.wear.shealth": "Samsung Health",

        // Google Fit
        "com.google.android.apps.fitness": "Google Fit",
        "com.google.ios.fit": "Google Fit",

        // Oura
        "com.ouraring.oura": "Oura",
        "com.ouraring.ouraring": "Oura",

        // Whoop
        "com.whoop.android": "Whoop",
        "com.whoop.whoop": "Whoop",

        // Polar
        "fi.polar.polarflow": "Polar",
        "fi.polar.beat": "Polar",
        "fi.polar.polarbeat": "Polar",

        // Coros
        "com.coros.coros": "Coros",
        "com.yf.smart.coros": "Coros",

        // Wahoo
        "com.wahoofitness.fitness": "Wahoo",
        "com.wahoofitness.elemnt": "Wahoo",
        "com.wahoofitness.wahoofitness": "Wahoo",
        "com.wahoofitness.wahooutility": "Wahoo",

        // Zwift
        "com.zwift.zwiftgame": "Zwift",
        "com.zwift.android.prod": "Zwift",
        "com.zwift.zgame": "Zwift",

        // Other popular cardio & training apps
        "com.nike.plusgps": "Nike Run Club",
        "com.nike.nikeplus-gps": "Nike Run Club",
        "com.runtastic.android": "Adidas Running",
        "com.runtastic.android.pro2": "Adidas Running",
        "com.runtastic.runtastic": "Adidas Running",
        "com.mapmyrun.android2": "MapMyRun",
        "com.mapmyfitness.mapmyrun": "MapMyRun",
        "com.mapmyride.android2": "MapMyRide",
        "com.mapmyfitness.mapmyride": "MapMyRide",
        "com.mapmyfitness.android2": "MapMyFitness",
        "com.mapmyfitness.mapmyfitness": "MapMyFitness",
        "com.alltrails.alltrails": "AllTrails",
        "de.komoot.android": "Komoot",
        "de.komoot.berlinbikeapp": "Komoot",
        "com.stt.android.suunto": "Suunto",
        "com.suunto.movescount": "Suunto",
        "com.amer.suunto": "Suunto",
        "com.runna.app": "Runna",
        "com.runna.runna": "Runna",
        "com.concept2.ergdata": "Concept2",
        "com.hevy": "Hevy",
        "com.hevyapp.hevy": "Hevy",
        "io.strongapp.strong": "Strong",
        "com.strongapp.strong": "Strong",
        "com.myfitnesspal.android": "MyFitnessPal",
        "com.myfitnesspal.mfp": "MyFitnessPal",
        "nl.appyhapps.healthsync": "Health Sync",
        "app.hearthfit.android": "Hearth Fit",
        "app.hearthfit.ios": "Hearth Fit",
        "com.hearthfit.hearthfit": "Hearth Fit",
    ]

    /// Direct lookup in the known package/bundle-ID catalog without fallbacks.
    static func knownDisplayName(for identifier: String) -> String? {
        let trimmed = identifier.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return exactMap[trimmed.lowercased()]
    }

    /// Resolves a human-readable source name from a package/bundle identifier plus
    /// optional Apple Health HKSource name and hardware/device descriptors.
    /// Falls back to the raw identifier when unknown.
    static func resolve(
        identifier: String?,
        hkSourceName: String? = nil,
        deviceName: String? = nil,
        deviceModel: String? = nil,
        productType: String? = nil
    ) -> String {
        let rawId = identifier?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let lowerId = rawId.lowercased()
        let cleanSource = hkSourceName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let isAppleWatchHardware = isWatchHardware(
            productType: productType,
            deviceModel: deviceModel,
            deviceName: deviceName,
            hkSourceName: cleanSource
        )

        // 1. Exact known package or bundle identifier (third-party apps keep their app name
        //    even when recorded on an Apple Watch or Pixel Watch).
        if let mapped = exactMap[lowerId] {
            return mapped
        }

        // 2. Apple first-party Health / Fitness / Watch bundle identifiers.
        if isAppleFirstPartyIdentifier(lowerId) {
            if isAppleWatchHardware {
                return "Apple Watch"
            }
            if lowerId == "com.apple.fitness" || lowerId.hasPrefix("com.apple.fitness.") {
                return "Apple Fitness"
            }
            if !cleanSource.isEmpty && !looksLikeBundleIdentifier(cleanSource) {
                if cleanSource.caseInsensitiveCompare("Health") == .orderedSame {
                    return "Apple Health"
                }
                return cleanSource
            }
            return "Apple Health"
        }

        // 3. Apple Health HKSource name fallback for third-party iOS apps not in the static map.
        if !cleanSource.isEmpty && !looksLikeBundleIdentifier(cleanSource) {
            if isAppleWatchHardware &&
                (cleanSource.caseInsensitiveCompare("Health") == .orderedSame ||
                    cleanSource.caseInsensitiveCompare("Fitness") == .orderedSame) {
                return "Apple Watch"
            }
            return cleanSource
        }

        // 4. Hardware-only Apple Watch fallback when no identifier or clean source exists.
        if rawId.isEmpty && isAppleWatchHardware {
            return "Apple Watch"
        }

        // 5. Fall back to the raw identifier when unknown.
        if !rawId.isEmpty {
            return rawId
        }
        return "Unknown"
    }

    private static func isAppleFirstPartyIdentifier(_ lowerId: String) -> Bool {
        lowerId == "com.apple.health"
            || lowerId.hasPrefix("com.apple.health.")
            || lowerId == "com.apple.fitness"
            || lowerId.hasPrefix("com.apple.fitness.")
            || lowerId == "com.apple.nanohealth"
            || lowerId.hasPrefix("com.apple.nanohealth.")
    }

    private static func isWatchHardware(
        productType: String?,
        deviceModel: String?,
        deviceName: String?,
        hkSourceName: String
    ) -> Bool {
        if let pt = productType?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           pt.hasPrefix("watch") {
            return true
        }
        if let model = deviceModel?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           model.contains("watch") {
            return true
        }
        if let name = deviceName?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           name.contains("apple watch") {
            return true
        }
        return hkSourceName.lowercased().contains("apple watch")
    }

    private static func looksLikeBundleIdentifier(_ value: String) -> Bool {
        guard value.contains("."), !value.contains(" ") else { return false }
        let segments = value.split(separator: ".", omittingEmptySubsequences: false)
        guard segments.count >= 2 else { return false }
        let first = segments[0].lowercased()
        let commonRoots: Set<String> = ["com", "org", "net", "io", "app", "de", "fi", "nl", "uk", "ch", "co"]
        return commonRoots.contains(first)
    }
}

/// Distance display unit for cardio splits, pace, and speed.
enum DistanceUnit: String, Codable, CaseIterable, Equatable, Sendable {
    case miles
    case kilometers

    var metersPerUnit: Double {
        switch self {
        case .miles: 1609.344
        case .kilometers: 1000.0
        }
    }

    var shortLabel: String {
        switch self {
        case .miles: "mi"
        case .kilometers: "km"
        }
    }

    var paceUnitLabel: String {
        switch self {
        case .miles: "/mi"
        case .kilometers: "/km"
        }
    }

    var speedUnitLabel: String {
        switch self {
        case .miles: "mph"
        case .kilometers: "km/h"
        }
    }

    static func from(weightUnit: WeightUnit) -> DistanceUnit {
        weightUnit == .kg ? .kilometers : .miles
    }

    static func fromLocale(_ locale: Locale = .current) -> DistanceUnit {
        let system = locale.measurementSystem
        return (system == .us || system == .uk) ? .miles : .kilometers
    }

    static func resolve(
        explicit: DistanceUnit? = nil,
        healthSettings: HealthSettings? = nil,
        weightUnit: WeightUnit? = nil,
        locale: Locale = .current
    ) -> DistanceUnit {
        if let explicit { return explicit }
        if let configured = healthSettings?.distanceUnit { return configured }
        if let weightUnit { return from(weightUnit: weightUnit) }
        return fromLocale(locale)
    }
}

/// One energy interval sample (active or total/basal) from HealthKit or Health Connect.
struct EnergyIntervalSample: Equatable, Sendable {
    let start: Date
    let end: Date
    let kilocalories: Double
    let sourceIdentifier: String?

    init(start: Date, end: Date, kilocalories: Double, sourceIdentifier: String? = nil) {
        self.start = start
        self.end = end
        self.kilocalories = kilocalories
        self.sourceIdentifier = sourceIdentifier
    }
}

struct EnergyIntervalSummary: Equatable, Sendable {
    let kilocalories: Double
    let coveredSeconds: Double
    let coverageRatio: Double
    let sampleCount: Int
}

enum CaloriesKind: String, Codable, Equatable, Sendable {
    /// Active energy passed both coverage and plausibility checks.
    case active
    /// Total energy (active + basal) used as fallback because active was missing, incomplete, or implausible.
    case total
    /// Active energy was present but failed coverage or plausibility checks, and total calories were unavailable.
    case activePartial
}

enum CaloriesFallbackReason: String, Codable, Equatable, Sendable {
    case activeMissing
    case incompleteActiveCoverage
    case implausibleActiveRate
}

struct ResolvedCalories: Codable, Equatable, Sendable {
    let kilocalories: Double
    let kind: CaloriesKind
    let label: String
    let fallbackReason: CaloriesFallbackReason?
    let activeCoverageRatio: Double?
}

/// Resolves workout calories with duration coverage and per-activity sanity thresholds.
///
/// Documented minimum plausible active calorie burn rates (kcal/min):
/// - `run`: 2.0 kcal/min (slow jogging is ~6–10 kcal/min; below 2.0 indicates partial/broken active reads)
/// - `ride`: 1.5 kcal/min (easy cycling is ~4–7 kcal/min; conservative floor avoids rejecting recovery spins)
/// - `walk`: 1.0 kcal/min (light walking is ~2–4 kcal/min; conservative floor avoids rejecting slow walks)
/// - `swim`, `row`: 2.0 kcal/min (vigorous full-body endurance sports)
/// - `legs`, `upper`, `mixed`: 1.5 kcal/min (hiking, stairs, elliptical, HIIT, mixed cardio)
/// - `strength`, `core`: 1.0 kcal/min (includes rest intervals between sets)
/// - `other`: 0.5 kcal/min (yoga, mobility, stretching)
enum CardioCaloriesResolver {
    static let minimumActiveCoverageRatio: Double = 0.50

    static func minimumPlausibleActiveKcalPerMinute(for activity: HealthWorkout.Activity) -> Double {
        switch activity {
        case .run, .swim, .row: 2.0
        case .ride, .legs, .upper, .mixed: 1.5
        case .walk, .strength, .core: 1.0
        case .other: 0.5
        }
    }

    /// Summarizes overlapping energy interval records clipped and prorated to `[workoutStart, workoutEnd]`.
    /// When `preferredSourceIdentifier` matches at least one valid overlapping sample, only samples from
    /// that source are used so unrelated apps cannot pollute or double-count the workout's energy.
    static func summarizeIntervals(
        _ samples: [EnergyIntervalSample],
        workoutStart: Date,
        workoutEnd: Date,
        preferredSourceIdentifier: String? = nil
    ) -> EnergyIntervalSummary? {
        let workoutDuration = workoutEnd.timeIntervalSince(workoutStart)
        guard workoutDuration.isFinite, workoutDuration > 0 else { return nil }

        let validOverlapping = samples.filter { sample in
            sample.kilocalories.isFinite && sample.kilocalories > 0
                && sample.start <= sample.end
                && sample.end > workoutStart
                && sample.start < workoutEnd
        }
        guard !validOverlapping.isEmpty else { return nil }

        let preferred = preferredSourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let filtered: [EnergyIntervalSample]
        if let preferred, !preferred.isEmpty {
            let matching = validOverlapping.filter {
                $0.sourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == preferred
            }
            filtered = matching.isEmpty ? validOverlapping : matching
        } else {
            filtered = validOverlapping
        }

        var totalKcal = 0.0
        var clippedIntervals: [(start: Double, end: Double)] = []
        clippedIntervals.reserveCapacity(filtered.count)

        for sample in filtered {
            let clippedStart = max(sample.start, workoutStart)
            let clippedEnd = min(sample.end, workoutEnd)
            let clippedDuration = clippedEnd.timeIntervalSince(clippedStart)
            let rawDuration = sample.end.timeIntervalSince(sample.start)
            if rawDuration > 0 {
                guard clippedDuration > 0 else { continue }
                let fraction = min(1.0, clippedDuration / rawDuration)
                totalKcal += sample.kilocalories * fraction
                clippedIntervals.append((
                    clippedStart.timeIntervalSince(workoutStart),
                    clippedEnd.timeIntervalSince(workoutStart)
                ))
            } else {
                // Point sample inside the workout window.
                totalKcal += sample.kilocalories
            }
        }

        guard totalKcal.isFinite, totalKcal > 0 else { return nil }

        let coveredSeconds = mergedDurationSeconds(clippedIntervals)
        let coverageRatio = min(1.0, max(0.0, coveredSeconds / workoutDuration))
        return EnergyIntervalSummary(
            kilocalories: totalKcal,
            coveredSeconds: coveredSeconds,
            coverageRatio: coverageRatio,
            sampleCount: filtered.count
        )
    }

    /// Resolves active vs. total calories according to coverage (< 50%) and plausibility thresholds.
    /// Never invents a value; returns `nil` when neither active nor total calories are available.
    static func resolve(
        activity: HealthWorkout.Activity,
        durationSeconds: Double,
        activeKilocalories: Double?,
        activeCoverageRatio: Double?,
        totalKilocalories: Double?
    ) -> ResolvedCalories? {
        let validActive = activeKilocalories.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }
        let validTotal = totalKilocalories.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }

        let durationMinutes = (durationSeconds.isFinite && durationSeconds > 0) ? (durationSeconds / 60.0) : 0.0
        let minRate = minimumPlausibleActiveKcalPerMinute(for: activity)

        let activeIssue: CaloriesFallbackReason?
        if let active = validActive {
            if let coverage = activeCoverageRatio, coverage.isFinite, coverage < minimumActiveCoverageRatio {
                activeIssue = .incompleteActiveCoverage
            } else if durationMinutes > 0, (active / durationMinutes) < minRate {
                activeIssue = .implausibleActiveRate
            } else {
                activeIssue = nil
            }
        } else {
            activeIssue = .activeMissing
        }

        if let active = validActive, activeIssue == nil {
            return ResolvedCalories(
                kilocalories: active,
                kind: .active,
                label: "Active calories",
                fallbackReason: nil,
                activeCoverageRatio: activeCoverageRatio
            )
        }

        if let total = validTotal {
            return ResolvedCalories(
                kilocalories: total,
                kind: .total,
                label: "Total calories",
                fallbackReason: activeIssue,
                activeCoverageRatio: activeCoverageRatio
            )
        }

        if let active = validActive {
            let label = activeIssue == .incompleteActiveCoverage
                ? "Active calories (partial)"
                : "Active calories (low)"
            return ResolvedCalories(
                kilocalories: active,
                kind: .activePartial,
                label: label,
                fallbackReason: activeIssue,
                activeCoverageRatio: activeCoverageRatio
            )
        }

        return nil
    }

    /// Resolves Apple Health calories across `HKWorkout` active/basal statistics,
    /// `HKWorkout.totalEnergyBurned`, and boundary-prorated interval samples over `[workoutStart, workoutEnd]`.
    static func resolveAppleHealth(
        activity: HealthWorkout.Activity,
        workoutStart: Date,
        workoutEnd: Date,
        durationSeconds: Double,
        sourceBundleIdentifier: String? = nil,
        statisticsActiveKcal: Double? = nil,
        statisticsBasalKcal: Double? = nil,
        workoutTotalEnergyKcal: Double? = nil,
        activeIntervalSamples: [EnergyIntervalSample] = [],
        basalIntervalSamples: [EnergyIntervalSample] = []
    ) -> ResolvedCalories? {
        let activeSummary = summarizeIntervals(
            activeIntervalSamples,
            workoutStart: workoutStart,
            workoutEnd: workoutEnd,
            preferredSourceIdentifier: sourceBundleIdentifier
        )
        let basalSummary = summarizeIntervals(
            basalIntervalSamples,
            workoutStart: workoutStart,
            workoutEnd: workoutEnd,
            preferredSourceIdentifier: sourceBundleIdentifier
        )

        let validStatActive = statisticsActiveKcal.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }
        let activeKcal = validStatActive ?? activeSummary?.kilocalories
        let activeCoverage = activeSummary?.coverageRatio

        let validStatBasal = statisticsBasalKcal.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }
        let basalKcal = validStatBasal ?? basalSummary?.kilocalories
        let totalFromBasal: Double? = basalKcal.map { ($0 + (activeKcal ?? 0.0)) }

        // On iOS, `HKWorkout.totalEnergyBurned` mirrors `activeEnergyBurned` for native Apple Watch
        // workouts; only treat it as a distinct total fallback when active is absent or it differs
        // meaningfully from the active statistic.
        let validWorkoutTotal = workoutTotalEnergyKcal.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }
        let distinctWorkoutTotal: Double? = {
            guard let total = validWorkoutTotal else { return nil }
            if let active = activeKcal, active > 0 {
                let relativeDiff = abs(total - active) / active
                if relativeDiff < 0.01 { return nil }
            }
            return total
        }()

        let totalKcal: Double? = switch (totalFromBasal, distinctWorkoutTotal) {
        case let (fromBasal?, fromWorkout?): max(fromBasal, fromWorkout)
        case let (fromBasal?, nil): fromBasal
        case let (nil, fromWorkout?): fromWorkout
        case (nil, nil): nil
        }

        return resolve(
            activity: activity,
            durationSeconds: durationSeconds,
            activeKilocalories: activeKcal,
            activeCoverageRatio: activeCoverage,
            totalKilocalories: totalKcal
        )
    }

    private static func mergedDurationSeconds(_ intervals: [(start: Double, end: Double)]) -> Double {
        guard !intervals.isEmpty else { return 0 }
        let sorted = intervals.sorted { $0.start < $1.start }
        var total = 0.0
        var currentStart = sorted[0].start
        var currentEnd = sorted[0].end
        for item in sorted.dropFirst() {
            if item.start <= currentEnd {
                if item.end > currentEnd { currentEnd = item.end }
            } else {
                total += max(0, currentEnd - currentStart)
                currentStart = item.start
                currentEnd = item.end
            }
        }
        total += max(0, currentEnd - currentStart)
        return total
    }
}

/// Heart rate training zones 1–5 derived from max HR (% of max HR).
enum HeartRateZone: Int, CaseIterable, Codable, Equatable, Sendable {
    case zone1 = 1
    case zone2 = 2
    case zone3 = 3
    case zone4 = 4
    case zone5 = 5

    var shortLabel: String { "Z\(rawValue)" }

    var name: String {
        switch self {
        case .zone1: "Warm-up"
        case .zone2: "Easy"
        case .zone3: "Aerobic"
        case .zone4: "Threshold"
        case .zone5: "Peak"
        }
    }
}

enum MaxHeartRateSource: String, Equatable, Sendable {
    case custom
    case ageFormula
    case profileAgeBand
    case defaultEstimate
}

struct ResolvedMaxHeartRate: Equatable, Sendable {
    let bpm: Int
    let source: MaxHeartRateSource
    let ageUsed: Int?

    static let validRange = 100...240
    static let validAgeRange = 10...110
    static let defaultAge = 30

    /// Resolves max HR using explicit override -> HealthSettings -> explicit age ->
    /// HealthSettings age -> StrengthProfile.AgeBand midpoint -> default (220 - 30 = 190).
    static func resolve(
        explicitMaxHR: Int? = nil,
        ageYears: Int? = nil,
        healthSettings: HealthSettings? = nil,
        strengthProfile: StrengthProfile? = nil
    ) -> ResolvedMaxHeartRate {
        if let maxHR = explicitMaxHR, validRange.contains(maxHR) {
            return ResolvedMaxHeartRate(bpm: maxHR, source: .custom, ageUsed: nil)
        }
        if let savedMaxHR = healthSettings?.maxHeartRateBpm, validRange.contains(savedMaxHR) {
            return ResolvedMaxHeartRate(bpm: savedMaxHR, source: .custom, ageUsed: nil)
        }
        if let age = ageYears, validAgeRange.contains(age) {
            let computed = min(220, max(100, 220 - age))
            return ResolvedMaxHeartRate(bpm: computed, source: .ageFormula, ageUsed: age)
        }
        if let savedAge = healthSettings?.ageYears, validAgeRange.contains(savedAge) {
            let computed = min(220, max(100, 220 - savedAge))
            return ResolvedMaxHeartRate(bpm: computed, source: .ageFormula, ageUsed: savedAge)
        }
        if let band = strengthProfile?.age {
            let representativeAge: Int = switch band {
            case .under18: 16
            case .young: 29
            case .middle: 50
            case .older: 65
            }
            return ResolvedMaxHeartRate(
                bpm: 220 - representativeAge,
                source: .profileAgeBand,
                ageUsed: representativeAge
            )
        }
        return ResolvedMaxHeartRate(
            bpm: 220 - defaultAge,
            source: .defaultEstimate,
            ageUsed: defaultAge
        )
    }

    var zoneThresholds: (z2Min: Int, z3Min: Int, z4Min: Int, z5Min: Int) {
        let maxValue = Double(bpm)
        return (
            z2Min: Int((maxValue * 0.60).rounded()),
            z3Min: Int((maxValue * 0.70).rounded()),
            z4Min: Int((maxValue * 0.80).rounded()),
            z5Min: Int((maxValue * 0.90).rounded())
        )
    }

    func zone(for bpmValue: Double) -> HeartRateZone {
        let t = zoneThresholds
        let roundedBpm = Int(bpmValue.rounded())
        if roundedBpm < t.z2Min { return .zone1 }
        if roundedBpm < t.z3Min { return .zone2 }
        if roundedBpm < t.z4Min { return .zone3 }
        if roundedBpm < t.z5Min { return .zone4 }
        return .zone5
    }
}

struct HeartRateSample: Equatable, Sendable {
    let timestamp: Date
    let bpm: Double
}

struct HeartRateZoneBucket: Codable, Equatable, Sendable {
    let zone: HeartRateZone
    let minBpm: Int?
    let maxBpm: Int?
    let durationSeconds: Double
    let fraction: Double
}

struct HeartRateChartPoint: Equatable, Sendable {
    let offsetSeconds: Double
    let bpm: Double
}

struct DistanceIntervalSample: Equatable, Sendable {
    let start: Date
    let end: Date
    let meters: Double
    let sourceIdentifier: String?

    init(start: Date, end: Date, meters: Double, sourceIdentifier: String? = nil) {
        self.start = start
        self.end = end
        self.meters = meters
        self.sourceIdentifier = sourceIdentifier
    }
}

struct ElevationIntervalSample: Equatable, Sendable {
    let start: Date
    let end: Date
    let meters: Double
    let sourceIdentifier: String?

    init(start: Date, end: Date, meters: Double, sourceIdentifier: String? = nil) {
        self.start = start
        self.end = end
        self.meters = meters
        self.sourceIdentifier = sourceIdentifier
    }
}

enum CadenceUnit: String, Equatable, Sendable {
    case stepsPerMinute
    case revolutionsPerMinute

    var shortLabel: String {
        switch self {
        case .stepsPerMinute: "spm"
        case .revolutionsPerMinute: "rpm"
        }
    }
}

struct CadenceSample: Equatable, Sendable {
    let timestamp: Date
    let value: Double
    let unit: CadenceUnit
    let sourceIdentifier: String?

    init(timestamp: Date, value: Double, unit: CadenceUnit, sourceIdentifier: String? = nil) {
        self.timestamp = timestamp
        self.value = value
        self.unit = unit
        self.sourceIdentifier = sourceIdentifier
    }
}

struct RouteCoordinatePoint: Equatable, Sendable {
    let offsetSeconds: Double
    let latitude: Double
    let longitude: Double
    let altitudeMeters: Double?
}

enum RouteAvailability: Equatable, Sendable {
    case unavailable
    case requiresForegroundConsent
    case available([RouteCoordinatePoint])
}

struct WorkoutSplit: Equatable, Sendable {
    let index: Int
    let distanceMeters: Double
    let durationSeconds: Double
    let paceSecondsPerUnit: Double?
    let speedMetersPerSecond: Double?
    let averageHeartRateBpm: Double?
    let elevationGainMeters: Double?
    let isPartial: Bool
}

struct PaceChartPoint: Equatable, Sendable {
    let offsetSeconds: Double
    let paceSecondsPerUnit: Double
    let speedMetersPerSecond: Double
}

struct CadenceSummary: Equatable, Sendable {
    let average: Double
    let peak: Double
    let unit: CadenceUnit
}

/// Raw samples collected from HealthKit or Health Connect for a single workout window.
struct CardioWorkoutSamples: Equatable, Sendable {
    var heartRateSamples: [HeartRateSample] = []
    var distanceSamples: [DistanceIntervalSample] = []
    var activeEnergySamples: [EnergyIntervalSample] = []
    var totalEnergySamples: [EnergyIntervalSample] = []
    /// Basal energy samples (used on Apple Health where Total = Active + Basal).
    var basalEnergySamples: [EnergyIntervalSample] = []
    /// Optional aggregate totals when raw interval records are unavailable.
    var activeCaloriesTotalKcal: Double?
    var totalCaloriesTotalKcal: Double?
    var elevationSamples: [ElevationIntervalSample] = []
    var cadenceSamples: [CadenceSample] = []
    var routeAvailability: RouteAvailability = .unavailable
    var sourceDeviceName: String?
    var sourceDeviceModel: String?
    var sourceProductType: String?
    var hkSourceName: String?
}

/// Presentation-ready cardio workout detail view-model shape.
/// Optional sections are `nil` when empty so UI layers hide them rather than showing zeros.
struct CardioWorkoutDetail: Equatable, Sendable {
    enum SectionKind: String, Equatable, Sendable {
        case summary
        case heartRate
        case paceAndSplits
        case supplementalMetrics
        case route
        case effort
    }

    struct SourceInfo: Equatable, Sendable {
        let displayName: String
        let rawIdentifier: String
        let deviceName: String?
    }

    struct SummarySection: Equatable, Sendable {
        let durationSeconds: Double
        let distanceMeters: Double?
        let averagePaceSecondsPerUnit: Double?
        let averageSpeedMetersPerSecond: Double?
        let prefersSpeed: Bool
        let averageHeartRateBpm: Double?
        let calories: ResolvedCalories?
    }

    struct HeartRateSection: Equatable, Sendable {
        let averageBpm: Double?
        let peakBpm: Double
        let minBpm: Double?
        let maxHeartRate: ResolvedMaxHeartRate
        let series: [HeartRateChartPoint]
        let zones: [HeartRateZoneBucket]

        var hasChart: Bool { series.count >= 2 }
        var hasZones: Bool { zones.contains { $0.durationSeconds > 0 } }
    }

    struct PaceAndSplitsSection: Equatable, Sendable {
        let unit: DistanceUnit
        let averagePaceSecondsPerUnit: Double?
        let averageSpeedMetersPerSecond: Double?
        let splits: [WorkoutSplit]
        let paceSeries: [PaceChartPoint]
    }

    struct SupplementalMetricsSection: Equatable, Sendable {
        let elevationGainMeters: Double?
        let cadence: CadenceSummary?
    }

    struct RouteSection: Equatable, Sendable {
        let availability: RouteAvailability
        let consentPrompt: String?
    }

    struct EffortSection: Equatable, Sendable {
        let strainContribution: Double?
        let recoveryImpactPoints: Double?
        let affectedMuscles: [Muscle]
        let recoveryActive: Bool
        let healthEffortScore: Double?
        let reviewEffortRpe: Int?
        let reviewNotes: String?
        let autoRating: WorkoutAutoRating?
    }

    let workoutId: UUID
    let title: String
    let activity: HealthWorkout.Activity
    let source: SourceInfo
    let startedAt: Date
    let endedAt: Date
    let unit: DistanceUnit
    let summary: SummarySection
    let heartRate: HeartRateSection?
    let paceAndSplits: PaceAndSplitsSection?
    let supplementalMetrics: SupplementalMetricsSection?
    let route: RouteSection?
    let effort: EffortSection?

    var visibleSections: [SectionKind] {
        var result: [SectionKind] = [.summary]
        if heartRate != nil { result.append(.heartRate) }
        if paceAndSplits != nil { result.append(.paceAndSplits) }
        if supplementalMetrics != nil { result.append(.supplementalMetrics) }
        if route != nil { result.append(.route) }
        if effort != nil { result.append(.effort) }
        return result
    }
}

/// Pure, deterministic builder for `CardioWorkoutDetail`.
enum CardioWorkoutDetailBuilder {
    static let defaultMaxChartPoints = 240
    static let defaultMaxHeartRateGapSeconds: Double = 300.0
    static let minimumPartialSplitMeters: Double = 10.0
    static let minimumValidSpeedMps: Double = 0.1
    static let maximumValidSpeedMps: Double = 35.0

    struct Options: Equatable, Sendable {
        var unit: DistanceUnit
        var maxHeartRate: ResolvedMaxHeartRate
        var maxChartPoints: Int = CardioWorkoutDetailBuilder.defaultMaxChartPoints
        var maxHeartRateGapSeconds: Double = CardioWorkoutDetailBuilder.defaultMaxHeartRateGapSeconds
        var now: Date = .now

        init(
            unit: DistanceUnit = .miles,
            maxHeartRate: ResolvedMaxHeartRate = .resolve(),
            maxChartPoints: Int = CardioWorkoutDetailBuilder.defaultMaxChartPoints,
            maxHeartRateGapSeconds: Double = CardioWorkoutDetailBuilder.defaultMaxHeartRateGapSeconds,
            now: Date = .now
        ) {
            self.unit = unit
            self.maxHeartRate = maxHeartRate
            self.maxChartPoints = max(2, maxChartPoints)
            self.maxHeartRateGapSeconds = max(1, maxHeartRateGapSeconds)
            self.now = now
        }
    }

    static func build(
        workout: HealthWorkout,
        samples: CardioWorkoutSamples = CardioWorkoutSamples(),
        options: Options = Options()
    ) -> CardioWorkoutDetail {
        let rawSourceId = workout.rawSource ?? workout.source
        let preferredSource = workout.rawSource?.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedSourceName = workout.canonicalID != nil ? workout.source : WorkoutSourceName.resolve(
            identifier: rawSourceId,
            hkSourceName: samples.hkSourceName ?? (workout.rawSource != nil ? workout.source : nil),
            deviceName: samples.sourceDeviceName,
            deviceModel: samples.sourceDeviceModel,
            productType: samples.sourceProductType
        )
        let sourceInfo = CardioWorkoutDetail.SourceInfo(
            displayName: resolvedSourceName,
            rawIdentifier: rawSourceId,
            deviceName: samples.sourceDeviceName
        )

        let workoutDuration = workout.duration.isFinite && workout.duration > 0
            ? workout.duration
            : max(0, workout.endedAt.timeIntervalSince(workout.startedAt))

        // 1. Heart rate analysis (single-pass O(N) zones + peak/avg/min + downsampled chart).
        let inWindowHR = extractInWindowHeartRate(
            samples.heartRateSamples,
            start: workout.startedAt,
            end: workout.endedAt
        )
        let heartRateSection = buildHeartRateSection(
            inWindowSamples: inWindowHR,
            workout: workout,
            maxHR: options.maxHeartRate,
            maxChartPoints: options.maxChartPoints,
            maxGapSeconds: options.maxHeartRateGapSeconds
        )

        // 2. Distance, splits & pace series.
        let cleanedDistances = cleanDistanceIntervals(
            samples.distanceSamples,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            preferredSourceIdentifier: preferredSource
        )
        let cleanedElevations = cleanElevationIntervals(
            samples.elevationSamples,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            preferredSourceIdentifier: preferredSource
        )

        let sampleDistanceTotal = cleanedDistances.reduce(0.0) { $0 + $1.meters }
        let effectiveDistanceMeters: Double? = {
            if let recorded = workout.distanceMeters, recorded.isFinite, recorded > 0 {
                return recorded
            }
            return sampleDistanceTotal > 0 ? sampleDistanceTotal : nil
        }()

        let averageSpeedMps: Double? = {
            guard let dist = effectiveDistanceMeters, dist > 0, workoutDuration > 0 else { return nil }
            let speed = dist / workoutDuration
            return speed.isFinite && speed > 0 ? speed : nil
        }()

        let averagePaceSecPerUnit: Double? = {
            guard let dist = effectiveDistanceMeters, dist > 0, workoutDuration > 0 else { return nil }
            let units = dist / options.unit.metersPerUnit
            guard units > 0 else { return nil }
            let pace = workoutDuration / units
            return pace.isFinite && pace > 0 ? pace : nil
        }()

        let paceAndSplitsSection = buildPaceAndSplitsSection(
            cleanedDistances: cleanedDistances,
            inWindowHR: inWindowHR,
            cleanedElevations: cleanedElevations,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            unit: options.unit,
            averagePaceSecondsPerUnit: averagePaceSecPerUnit,
            averageSpeedMetersPerSecond: averageSpeedMps,
            maxChartPoints: options.maxChartPoints
        )

        // 3. Calories fallback & sanity check.
        let resolvedCalories = resolveWorkoutCalories(
            workout: workout,
            samples: samples,
            workoutDuration: workoutDuration,
            preferredSource: preferredSource
        )

        // 4. Supplemental metrics (elevation & cadence ONLY when recorded).
        let elevationGainMeters: Double? = {
            if !cleanedElevations.isEmpty {
                let sum = cleanedElevations.reduce(0.0) { $0 + $1.meters }
                return (sum.isFinite && sum > 0) ? sum : nil
            }
            if let recorded = workout.elevationGainMeters, recorded.isFinite, recorded > 0 {
                return recorded
            }
            return nil
        }()

        let cadenceSummary = buildCadenceSummary(
            samples.cadenceSamples,
            activity: workout.activity,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            preferredSourceIdentifier: preferredSource
        )

        let supplementalMetrics: CardioWorkoutDetail.SupplementalMetricsSection? =
            (elevationGainMeters != nil || cadenceSummary != nil)
            ? CardioWorkoutDetail.SupplementalMetricsSection(
                elevationGainMeters: elevationGainMeters,
                cadence: cadenceSummary
            )
            : nil

        // 5. Route section (hidden when unavailable).
        let routeSection: CardioWorkoutDetail.RouteSection? = switch samples.routeAvailability {
        case .unavailable:
            nil
        case .requiresForegroundConsent:
            CardioWorkoutDetail.RouteSection(
                availability: .requiresForegroundConsent,
                consentPrompt: "Allow workout route access to view the GPS map for this workout."
            )
        case .available(let points) where !points.isEmpty:
            CardioWorkoutDetail.RouteSection(
                availability: .available(points),
                consentPrompt: nil
            )
        case .available:
            nil
        }

        // 6. Effort & recovery section (§11 strain contribution + 48h recovery + auto-rating / RPE).
        let effortSection = buildEffortSection(
            workout: workout,
            heartRateSection: heartRateSection,
            durationSeconds: workoutDuration,
            maxHeartRate: options.maxHeartRate,
            now: options.now
        )

        let summary = CardioWorkoutDetail.SummarySection(
            durationSeconds: workoutDuration,
            distanceMeters: effectiveDistanceMeters,
            averagePaceSecondsPerUnit: averagePaceSecPerUnit,
            averageSpeedMetersPerSecond: averageSpeedMps,
            prefersSpeed: workout.activity == .ride,
            averageHeartRateBpm: heartRateSection?.averageBpm,
            calories: resolvedCalories
        )

        return CardioWorkoutDetail(
            workoutId: workout.id,
            title: workout.title,
            activity: workout.activity,
            source: sourceInfo,
            startedAt: workout.startedAt,
            endedAt: workout.endedAt,
            unit: options.unit,
            summary: summary,
            heartRate: heartRateSection,
            paceAndSplits: paceAndSplitsSection,
            supplementalMetrics: supplementalMetrics,
            route: routeSection,
            effort: effortSection
        )
    }

    // MARK: - Calories

    private static func resolveWorkoutCalories(
        workout: HealthWorkout,
        samples: CardioWorkoutSamples,
        workoutDuration: Double,
        preferredSource: String?
    ) -> ResolvedCalories? {
        let activeSummary = CardioCaloriesResolver.summarizeIntervals(
            samples.activeEnergySamples,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            preferredSourceIdentifier: preferredSource
        )
        let totalSummary = CardioCaloriesResolver.summarizeIntervals(
            samples.totalEnergySamples,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            preferredSourceIdentifier: preferredSource
        )
        let basalSummary = CardioCaloriesResolver.summarizeIntervals(
            samples.basalEnergySamples,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            preferredSourceIdentifier: preferredSource
        )

        let hasFreshEnergyData = activeSummary != nil
            || totalSummary != nil
            || basalSummary != nil
            || samples.activeCaloriesTotalKcal != nil
            || samples.totalCaloriesTotalKcal != nil

        let activeKcal: Double?
        let totalKcal: Double?
        if hasFreshEnergyData {
            activeKcal = samples.activeCaloriesTotalKcal ?? activeSummary?.kilocalories
            let derivedTotalFromBasal: Double? = {
                guard let basal = basalSummary?.kilocalories, basal > 0 else { return nil }
                if let active = activeKcal, active.isFinite, active > 0 {
                    return active + basal
                }
                return basal
            }()
            totalKcal = samples.totalCaloriesTotalKcal
                ?? totalSummary?.kilocalories
                ?? derivedTotalFromBasal
        } else if workout.caloriesKind == .total {
            activeKcal = nil
            totalKcal = workout.kilocalories
        } else {
            activeKcal = workout.kilocalories
            totalKcal = nil
        }

        return CardioCaloriesResolver.resolve(
            activity: workout.activity,
            durationSeconds: workoutDuration,
            activeKilocalories: activeKcal,
            activeCoverageRatio: activeSummary?.coverageRatio,
            totalKilocalories: totalKcal
        )
    }

    // MARK: - Heart Rate

    private static func extractInWindowHeartRate(
        _ samples: [HeartRateSample],
        start: Date,
        end: Date
    ) -> [HeartRateSample] {
        guard !samples.isEmpty, start <= end else { return [] }
        var filtered: [HeartRateSample] = []
        filtered.reserveCapacity(samples.count)
        var sorted = true
        var lastTimestamp = Date.distantPast
        for sample in samples {
            guard sample.bpm.isFinite, sample.bpm >= 20, sample.bpm <= 260,
                  sample.timestamp >= start, sample.timestamp <= end else { continue }
            if sample.timestamp < lastTimestamp { sorted = false }
            lastTimestamp = sample.timestamp
            filtered.append(sample)
        }
        if !sorted {
            filtered.sort { $0.timestamp < $1.timestamp }
        }
        return filtered
    }

    private static func buildHeartRateSection(
        inWindowSamples: [HeartRateSample],
        workout: HealthWorkout,
        maxHR: ResolvedMaxHeartRate,
        maxChartPoints: Int,
        maxGapSeconds: Double
    ) -> CardioWorkoutDetail.HeartRateSection? {
        if inWindowSamples.isEmpty {
            let avg = workout.averageHeartRate.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil }
            let peak = workout.maximumHeartRate.flatMap { ($0.isFinite && $0 > 0) ? $0 : nil } ?? avg
            guard let resolvedPeak = peak else { return nil }
            return CardioWorkoutDetail.HeartRateSection(
                averageBpm: avg,
                peakBpm: resolvedPeak,
                minBpm: nil,
                maxHeartRate: maxHR,
                series: [],
                zones: []
            )
        }

        let thresholds = maxHR.zoneThresholds
        var zoneDurations = [0.0, 0.0, 0.0, 0.0, 0.0]
        var peakBpm = -Double.infinity
        var minBpm = Double.infinity
        var weightedBpmSum = 0.0
        var totalWeight = 0.0
        var rawBpmSum = 0.0
        var lastStep = 0.0

        let count = inWindowSamples.count
        for i in 0..<count {
            let sample = inWindowSamples[i]
            let bpm = sample.bpm
            if bpm > peakBpm { peakBpm = bpm }
            if bpm < minBpm { minBpm = bpm }
            rawBpmSum += bpm

            let dt: Double
            if i + 1 < count {
                let rawDt = inWindowSamples[i + 1].timestamp.timeIntervalSince(sample.timestamp)
                dt = min(max(0.0, rawDt), maxGapSeconds)
                if dt > 0 { lastStep = dt }
            } else if count >= 2 {
                let remaining = max(0.0, workout.endedAt.timeIntervalSince(sample.timestamp))
                dt = min(remaining, min(lastStep, maxGapSeconds))
            } else {
                dt = 0.0
            }

            if dt > 0 {
                let zoneIndex = zoneIndexFor(bpm: bpm, thresholds: thresholds)
                zoneDurations[zoneIndex] += dt
                weightedBpmSum += bpm * dt
                totalWeight += dt
            }
        }

        let averageBpm = totalWeight > 0 ? (weightedBpmSum / totalWeight) : (rawBpmSum / Double(count))
        let totalZoneSeconds = zoneDurations.reduce(0.0, +)

        let zones: [HeartRateZoneBucket]
        if totalZoneSeconds > 0 {
            let ranges: [(Int?, Int?)] = [
                (nil, thresholds.z2Min - 1),
                (thresholds.z2Min, thresholds.z3Min - 1),
                (thresholds.z3Min, thresholds.z4Min - 1),
                (thresholds.z4Min, thresholds.z5Min - 1),
                (thresholds.z5Min, nil),
            ]
            zones = HeartRateZone.allCases.enumerated().map { idx, zone in
                let dur = zoneDurations[idx]
                return HeartRateZoneBucket(
                    zone: zone,
                    minBpm: ranges[idx].0,
                    maxBpm: ranges[idx].1,
                    durationSeconds: dur,
                    fraction: dur / totalZoneSeconds
                )
            }
        } else {
            zones = []
        }

        let series = downsampleHeartRate(
            inWindowSamples,
            workoutStart: workout.startedAt,
            workoutEnd: workout.endedAt,
            maxPoints: maxChartPoints
        )

        return CardioWorkoutDetail.HeartRateSection(
            averageBpm: averageBpm,
            peakBpm: peakBpm,
            minBpm: minBpm,
            maxHeartRate: maxHR,
            series: series,
            zones: zones
        )
    }

    @inline(__always)
    private static func zoneIndexFor(
        bpm: Double,
        thresholds: (z2Min: Int, z3Min: Int, z4Min: Int, z5Min: Int)
    ) -> Int {
        let roundedBpm = Int(bpm.rounded())
        if roundedBpm < thresholds.z2Min { return 0 }
        if roundedBpm < thresholds.z3Min { return 1 }
        if roundedBpm < thresholds.z4Min { return 2 }
        if roundedBpm < thresholds.z5Min { return 3 }
        return 4
    }

    private static func downsampleHeartRate(
        _ samples: [HeartRateSample],
        workoutStart: Date,
        workoutEnd: Date,
        maxPoints: Int
    ) -> [HeartRateChartPoint] {
        guard !samples.isEmpty else { return [] }
        if samples.count <= maxPoints {
            return samples.map {
                HeartRateChartPoint(
                    offsetSeconds: max(0, $0.timestamp.timeIntervalSince(workoutStart)),
                    bpm: $0.bpm
                )
            }
        }

        let span = max(1.0, workoutEnd.timeIntervalSince(workoutStart))
        let binCount = max(2, maxPoints)
        var binSum = Array(repeating: 0.0, count: binCount)
        var binOffsetSum = Array(repeating: 0.0, count: binCount)
        var binCounts = Array(repeating: 0, count: binCount)

        for sample in samples {
            let offset = max(0.0, sample.timestamp.timeIntervalSince(workoutStart))
            let rawIndex = Int((offset / span) * Double(binCount))
            let idx = min(binCount - 1, max(0, rawIndex))
            binSum[idx] += sample.bpm
            binOffsetSum[idx] += offset
            binCounts[idx] += 1
        }

        var result: [HeartRateChartPoint] = []
        result.reserveCapacity(binCount)
        for idx in 0..<binCount where binCounts[idx] > 0 {
            let n = Double(binCounts[idx])
            result.append(HeartRateChartPoint(
                offsetSeconds: binOffsetSum[idx] / n,
                bpm: binSum[idx] / n
            ))
        }
        return result
    }

    // MARK: - Distance, Splits & Pace Series

    private struct CleanedInterval {
        let start: Date
        let end: Date
        let durationSeconds: Double
        let meters: Double
    }

    private static func cleanDistanceIntervals(
        _ samples: [DistanceIntervalSample],
        workoutStart: Date,
        workoutEnd: Date,
        preferredSourceIdentifier: String?
    ) -> [CleanedInterval] {
        guard !samples.isEmpty, workoutStart < workoutEnd else { return [] }

        let valid = samples.filter { s in
            s.meters.isFinite && s.meters > 0
                && s.start < s.end
                && s.end > workoutStart
                && s.start < workoutEnd
        }
        guard !valid.isEmpty else { return [] }

        let filtered: [DistanceIntervalSample]
        if let preferred = preferredSourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           !preferred.isEmpty {
            let matching = valid.filter {
                $0.sourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == preferred
            }
            filtered = matching.isEmpty ? valid : matching
        } else {
            filtered = valid
        }

        let sorted = filtered.sorted { lhs, rhs in
            if lhs.start == rhs.start { return lhs.end < rhs.end }
            return lhs.start < rhs.start
        }

        var result: [CleanedInterval] = []
        result.reserveCapacity(sorted.count)
        var cursor = workoutStart

        for sample in sorted {
            let rawDuration = sample.end.timeIntervalSince(sample.start)
            guard rawDuration > 0 else { continue }
            let clippedStart = max(max(sample.start, workoutStart), cursor)
            let clippedEnd = min(sample.end, workoutEnd)
            let clippedDuration = clippedEnd.timeIntervalSince(clippedStart)
            guard clippedDuration > 0 else { continue }

            let proratedMeters = sample.meters * (clippedDuration / rawDuration)
            guard proratedMeters.isFinite, proratedMeters > 0 else { continue }

            result.append(CleanedInterval(
                start: clippedStart,
                end: clippedEnd,
                durationSeconds: clippedDuration,
                meters: proratedMeters
            ))
            cursor = clippedEnd
        }
        return result
    }

    private static func cleanElevationIntervals(
        _ samples: [ElevationIntervalSample],
        workoutStart: Date,
        workoutEnd: Date,
        preferredSourceIdentifier: String?
    ) -> [CleanedInterval] {
        guard !samples.isEmpty, workoutStart < workoutEnd else { return [] }

        let valid = samples.filter { s in
            s.meters.isFinite && s.meters > 0
                && s.start < s.end
                && s.end > workoutStart
                && s.start < workoutEnd
        }
        guard !valid.isEmpty else { return [] }

        let filtered: [ElevationIntervalSample]
        if let preferred = preferredSourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           !preferred.isEmpty {
            let matching = valid.filter {
                $0.sourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == preferred
            }
            filtered = matching.isEmpty ? valid : matching
        } else {
            filtered = valid
        }

        let sorted = filtered.sorted { lhs, rhs in
            if lhs.start == rhs.start { return lhs.end < rhs.end }
            return lhs.start < rhs.start
        }

        var result: [CleanedInterval] = []
        result.reserveCapacity(sorted.count)
        var cursor = workoutStart

        for sample in sorted {
            let rawDuration = sample.end.timeIntervalSince(sample.start)
            guard rawDuration > 0 else { continue }
            let clippedStart = max(max(sample.start, workoutStart), cursor)
            let clippedEnd = min(sample.end, workoutEnd)
            let clippedDuration = clippedEnd.timeIntervalSince(clippedStart)
            guard clippedDuration > 0 else { continue }

            let proratedMeters = sample.meters * (clippedDuration / rawDuration)
            guard proratedMeters.isFinite, proratedMeters > 0 else { continue }

            result.append(CleanedInterval(
                start: clippedStart,
                end: clippedEnd,
                durationSeconds: clippedDuration,
                meters: proratedMeters
            ))
            cursor = clippedEnd
        }
        return result
    }

    private static func buildPaceAndSplitsSection(
        cleanedDistances: [CleanedInterval],
        inWindowHR: [HeartRateSample],
        cleanedElevations: [CleanedInterval],
        workoutStart: Date,
        workoutEnd: Date,
        unit: DistanceUnit,
        averagePaceSecondsPerUnit: Double?,
        averageSpeedMetersPerSecond: Double?,
        maxChartPoints: Int
    ) -> CardioWorkoutDetail.PaceAndSplitsSection? {
        guard !cleanedDistances.isEmpty else { return nil }

        let splits = computeSplits(
            cleanedDistances: cleanedDistances,
            inWindowHR: inWindowHR,
            cleanedElevations: cleanedElevations,
            unit: unit
        )
        let paceSeries = computePaceSeries(
            cleanedDistances: cleanedDistances,
            workoutStart: workoutStart,
            workoutEnd: workoutEnd,
            unit: unit,
            maxPoints: maxChartPoints
        )

        guard !splits.isEmpty || !paceSeries.isEmpty else { return nil }
        return CardioWorkoutDetail.PaceAndSplitsSection(
            unit: unit,
            averagePaceSecondsPerUnit: averagePaceSecondsPerUnit,
            averageSpeedMetersPerSecond: averageSpeedMetersPerSecond,
            splits: splits,
            paceSeries: paceSeries
        )
    }

    private static func computeSplits(
        cleanedDistances: [CleanedInterval],
        inWindowHR: [HeartRateSample],
        cleanedElevations: [CleanedInterval],
        unit: DistanceUnit
    ) -> [WorkoutSplit] {
        guard !cleanedDistances.isEmpty else { return [] }
        let splitLength = unit.metersPerUnit

        struct SplitSpan {
            let index: Int
            let start: Date
            let end: Date
            let distanceMeters: Double
            let durationSeconds: Double
            let isPartial: Bool
        }

        var spans: [SplitSpan] = []
        var currentSplitMeters = 0.0
        var currentSplitSeconds = 0.0
        var currentSplitStart = cleanedDistances[0].start
        var nextIndex = 1

        for interval in cleanedDistances {
            var remainingMeters = interval.meters
            var remainingSeconds = interval.durationSeconds
            var segStart = interval.start

            while remainingMeters > 1e-9 {
                let needed = splitLength - currentSplitMeters
                if remainingMeters + 1e-9 >= needed {
                    let fraction = min(1.0, max(0.0, needed / remainingMeters))
                    let usedSeconds = remainingSeconds * fraction
                    let crossingTime = segStart.addingTimeInterval(usedSeconds)
                    let totalSplitSeconds = currentSplitSeconds + usedSeconds

                    spans.append(SplitSpan(
                        index: nextIndex,
                        start: currentSplitStart,
                        end: crossingTime,
                        distanceMeters: splitLength,
                        durationSeconds: totalSplitSeconds,
                        isPartial: false
                    ))
                    nextIndex += 1
                    remainingMeters = max(0.0, remainingMeters - needed)
                    remainingSeconds = max(0.0, remainingSeconds - usedSeconds)
                    segStart = crossingTime
                    currentSplitMeters = 0.0
                    currentSplitSeconds = 0.0
                    currentSplitStart = crossingTime
                } else {
                    currentSplitMeters += remainingMeters
                    currentSplitSeconds += remainingSeconds
                    remainingMeters = 0.0
                    remainingSeconds = 0.0
                }
            }
        }

        if currentSplitMeters >= minimumPartialSplitMeters, currentSplitSeconds > 0 {
            let lastEnd = cleanedDistances.last?.end ?? currentSplitStart.addingTimeInterval(currentSplitSeconds)
            spans.append(SplitSpan(
                index: nextIndex,
                start: currentSplitStart,
                end: lastEnd,
                distanceMeters: currentSplitMeters,
                durationSeconds: currentSplitSeconds,
                isPartial: currentSplitMeters < splitLength - 1.0
            ))
        }

        // Two-pointer O(N + S) pass for per-split average HR and elevation gain.
        var hrPointer = 0
        var elevPointer = 0
        return spans.map { span in
            while hrPointer < inWindowHR.count && inWindowHR[hrPointer].timestamp < span.start {
                hrPointer += 1
            }
            var hrSum = 0.0
            var hrCount = 0
            var scan = hrPointer
            while scan < inWindowHR.count && inWindowHR[scan].timestamp <= span.end {
                hrSum += inWindowHR[scan].bpm
                hrCount += 1
                scan += 1
            }
            hrPointer = scan

            while elevPointer < cleanedElevations.count && cleanedElevations[elevPointer].end <= span.start {
                elevPointer += 1
            }
            var elevSum = 0.0
            var hasElev = false
            var eScan = elevPointer
            while eScan < cleanedElevations.count && cleanedElevations[eScan].start < span.end {
                let seg = cleanedElevations[eScan]
                let overlapStart = max(seg.start, span.start)
                let overlapEnd = min(seg.end, span.end)
                let overlap = overlapEnd.timeIntervalSince(overlapStart)
                if overlap > 0, seg.durationSeconds > 0 {
                    elevSum += seg.meters * (overlap / seg.durationSeconds)
                    hasElev = true
                }
                if seg.end <= span.end {
                    eScan += 1
                } else {
                    break
                }
            }
            elevPointer = eScan

            let speed = span.durationSeconds > 0 ? (span.distanceMeters / span.durationSeconds) : nil
            let units = span.distanceMeters / splitLength
            let pace = (units > 0 && span.durationSeconds > 0) ? (span.durationSeconds / units) : nil

            return WorkoutSplit(
                index: span.index,
                distanceMeters: span.distanceMeters,
                durationSeconds: span.durationSeconds,
                paceSecondsPerUnit: pace.flatMap { $0.isFinite ? $0 : nil },
                speedMetersPerSecond: speed.flatMap { $0.isFinite ? $0 : nil },
                averageHeartRateBpm: hrCount > 0 ? (hrSum / Double(hrCount)) : nil,
                elevationGainMeters: (hasElev && elevSum > 0) ? elevSum : nil,
                isPartial: span.isPartial
            )
        }
    }

    private static func computePaceSeries(
        cleanedDistances: [CleanedInterval],
        workoutStart: Date,
        workoutEnd: Date,
        unit: DistanceUnit,
        maxPoints: Int
    ) -> [PaceChartPoint] {
        guard !cleanedDistances.isEmpty else { return [] }
        let unitMeters = unit.metersPerUnit

        if cleanedDistances.count <= maxPoints {
            var points: [PaceChartPoint] = []
            points.reserveCapacity(cleanedDistances.count)
            for interval in cleanedDistances {
                let speed = interval.meters / interval.durationSeconds
                guard speed.isFinite, speed >= minimumValidSpeedMps, speed <= maximumValidSpeedMps else { continue }
                let pace = unitMeters / speed
                guard pace.isFinite else { continue }
                let midpoint = interval.start.addingTimeInterval(interval.durationSeconds * 0.5)
                let offset = max(0.0, midpoint.timeIntervalSince(workoutStart))
                points.append(PaceChartPoint(
                    offsetSeconds: offset,
                    paceSecondsPerUnit: pace,
                    speedMetersPerSecond: speed
                ))
            }
            return points
        }

        let span = max(1.0, workoutEnd.timeIntervalSince(workoutStart))
        let binCount = max(2, maxPoints)
        var binMeters = Array(repeating: 0.0, count: binCount)
        var binDuration = Array(repeating: 0.0, count: binCount)
        var binOffsetSum = Array(repeating: 0.0, count: binCount)
        var binWeight = Array(repeating: 0.0, count: binCount)

        for interval in cleanedDistances {
            let midpoint = interval.start.addingTimeInterval(interval.durationSeconds * 0.5)
            let offset = max(0.0, midpoint.timeIntervalSince(workoutStart))
            let rawIdx = Int((offset / span) * Double(binCount))
            let idx = min(binCount - 1, max(0, rawIdx))
            binMeters[idx] += interval.meters
            binDuration[idx] += interval.durationSeconds
            binOffsetSum[idx] += offset * interval.durationSeconds
            binWeight[idx] += interval.durationSeconds
        }

        var points: [PaceChartPoint] = []
        points.reserveCapacity(binCount)
        for idx in 0..<binCount where binDuration[idx] > 0 && binMeters[idx] > 0 {
            let speed = binMeters[idx] / binDuration[idx]
            guard speed.isFinite, speed >= minimumValidSpeedMps, speed <= maximumValidSpeedMps else { continue }
            let pace = unitMeters / speed
            guard pace.isFinite else { continue }
            let offset = binWeight[idx] > 0 ? (binOffsetSum[idx] / binWeight[idx]) : 0.0
            points.append(PaceChartPoint(
                offsetSeconds: offset,
                paceSecondsPerUnit: pace,
                speedMetersPerSecond: speed
            ))
        }
        return points
    }

    // MARK: - Cadence

    private static func buildCadenceSummary(
        _ samples: [CadenceSample],
        activity: HealthWorkout.Activity,
        workoutStart: Date,
        workoutEnd: Date,
        preferredSourceIdentifier: String?
    ) -> CadenceSummary? {
        guard !samples.isEmpty else { return nil }
        let expectedUnit: CadenceUnit = activity == .ride ? .revolutionsPerMinute : .stepsPerMinute

        let valid = samples.filter { s in
            s.value.isFinite && s.value > 0
                && s.timestamp >= workoutStart && s.timestamp <= workoutEnd
        }
        guard !valid.isEmpty else { return nil }

        let matchingUnit = valid.filter { $0.unit == expectedUnit }
        let unitFiltered = matchingUnit.isEmpty ? valid : matchingUnit

        let sourceFiltered: [CadenceSample]
        if let preferred = preferredSourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           !preferred.isEmpty {
            let matching = unitFiltered.filter {
                $0.sourceIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == preferred
            }
            sourceFiltered = matching.isEmpty ? unitFiltered : matching
        } else {
            sourceFiltered = unitFiltered
        }

        var sum = 0.0
        var peak = -Double.infinity
        for sample in sourceFiltered {
            sum += sample.value
            if sample.value > peak { peak = sample.value }
        }
        guard peak.isFinite, peak > 0 else { return nil }
        return CadenceSummary(
            average: sum / Double(sourceFiltered.count),
            peak: peak,
            unit: sourceFiltered[0].unit
        )
    }

    // MARK: - Effort & Recovery (§11)

    private static func buildEffortSection(
        workout: HealthWorkout,
        heartRateSection: CardioWorkoutDetail.HeartRateSection?,
        durationSeconds: Double,
        maxHeartRate: ResolvedMaxHeartRate,
        now: Date
    ) -> CardioWorkoutDetail.EffortSection? {
        let rating: WorkoutAutoRating = {
            if let editedEffort = workout.review?.effort, (1...10).contains(editedEffort) {
                let muscles = WorkoutAutoRater.muscleLoadForImported(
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
                    strainContribution: WorkoutAutoRater.strainContribution(
                        durationSeconds: durationSeconds,
                        effort: editedEffort
                    ),
                    muscleLoad: muscles
                )
            }
            if let zones = heartRateSection?.zones, heartRateSection?.hasZones == true {
                let trimp = WorkoutAutoRater.edwardsTrimp(from: zones)
                let effort = WorkoutAutoRatingConfig.effort(forTrimp: trimp)
                let muscles = WorkoutAutoRater.muscleLoadForImported(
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
                    strainContribution: WorkoutAutoRater.strainContribution(
                        durationSeconds: durationSeconds,
                        effort: effort
                    ),
                    muscleLoad: muscles
                )
            }
            return workout.autoRating ?? WorkoutAutoRater.rate(
                workout: workout,
                maxHeartRate: maxHeartRate
            )
        }()

        let strainContribution: Double? = durationSeconds > 0 ? rating.strainContribution : nil

        let affectedMuscles = workout.muscles.filter { workout.review?.feelings[$0] != .fine }
        let remaining = WorkoutReview.remaining(since: workout.endedAt, at: now)
        let recoveryActive = remaining > 0 && !affectedMuscles.isEmpty
        var ratedWorkout = workout
        ratedWorkout.autoRating = rating
        let recoveryImpact: Double? = recoveryActive ? ratedWorkout.impact(at: now) : nil

        let healthEffort = workout.effortScore.flatMap { ($0.isFinite && (1.0...10.0).contains($0)) ? $0 : nil }
        let trimmedNotes = workout.review?.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        let notes = (trimmedNotes?.isEmpty == false) ? trimmedNotes : nil

        if strainContribution == nil && recoveryImpact == nil && healthEffort == nil && workout.review?.effort == nil && notes == nil {
            return nil
        }

        return CardioWorkoutDetail.EffortSection(
            strainContribution: strainContribution,
            recoveryImpactPoints: recoveryImpact,
            affectedMuscles: affectedMuscles,
            recoveryActive: recoveryActive,
            healthEffortScore: healthEffort,
            reviewEffortRpe: workout.review?.effort,
            reviewNotes: notes,
            autoRating: rating
        )
    }
}
