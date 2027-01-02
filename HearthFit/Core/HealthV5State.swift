import Foundation
import Observation

// MARK: - Navigation & Connection Contracts

enum HealthV5Tab: String, CaseIterable, Identifiable, Hashable, Sendable {
    case today
    case week
    case muscles
    case journal
    case health

    var id: String { rawValue }

    var title: String {
        switch self {
        case .today: "Today"
        case .week: "Week"
        case .muscles: "Muscles"
        case .journal: "Journal"
        case .health: "Health"
        }
    }
}

enum HealthV5DetailRoute: Hashable, Sendable {
    case readiness
    case sleep
    case vitals
    case activityLoad
    case trends
    case triage
    case workout(String)
    case postWorkout
}

enum HealthV5Metric: String, CaseIterable, Hashable, Sendable {
    case readiness
    case sleep
    case hrv
    case rhr
    case activityLoad

    var title: String {
        switch self {
        case .readiness: "Readiness"
        case .sleep: "Sleep"
        case .hrv: "Heartbeat spacing (HRV)"
        case .rhr: "Resting heart rate"
        case .activityLoad: "Daily activity load"
        }
    }
}

enum HealthV5ConnectionState: String, Equatable, Sendable {
    case notLinked
    case linked
    case offline
    case permissionMissing
}

enum HealthV5DayMode: String, Equatable, Sendable {
    case morning
    case evening

    /// Local 24-hour boundary where Today switches from Morning to Evening mode (6:00 PM).
    static let eveningStartHour = 18

    static func from(date: Date, calendar: Calendar = .autoupdatingCurrent) -> HealthV5DayMode {
        calendar.component(.hour, from: date) >= eveningStartHour ? .evening : .morning
    }

    var label: String {
        switch self {
        case .morning: "Morning"
        case .evening: "Evening"
        }
    }
}

// MARK: - Readiness Band, Verdicts & Copy Constants

enum HealthV5ReadinessBand: String, CaseIterable, Equatable, Sendable {
    case high
    case steady
    case lower
    case building
    case noScore

    var badgeGlyph: String {
        switch self {
        case .high: "▲"
        case .steady: "●"
        case .lower: "▼"
        case .building, .noScore: "○"
        }
    }

    var badgeTitle: String {
        switch self {
        case .high: "High"
        case .steady: "Steady"
        case .lower: "Lower"
        case .building: "Building"
        case .noScore: "No score"
        }
    }

    var badgeText: String {
        "\(badgeGlyph) \(badgeTitle)"
    }

    var spokenLabel: String {
        badgeTitle
    }

    static func from(
        vaultScore: Int?,
        recordedNights: Int,
        connection: HealthV5ConnectionState = .linked
    ) -> HealthV5ReadinessBand {
        guard let score = vaultScore, (0...100).contains(score) else {
            switch connection {
            case .notLinked, .permissionMissing:
                return .noScore
            case .offline:
                return recordedNights > 0 && recordedNights < 7 ? .building : .noScore
            case .linked:
                return recordedNights < 7 ? .building : .noScore
            }
        }
        if score >= 75 { return .high }
        if score >= 55 { return .steady }
        return .lower
    }
}

/// Set 1 Revised Wake verdicts (zero workout split collisions).
enum HealthV5Verdict {
    static let trainHard = "Good day to train hard"
    static let steadyTraining = "Good day for steady training"
    static let lighterSuggested = "Lighter day suggested"
    static let timeToRecover = "Time to recover"
    static let followUsualPlan = "Follow your usual plan"

    static func headline(band: HealthV5ReadinessBand, isScheduledDayOff: Bool) -> String {
        if isScheduledDayOff {
            return timeToRecover
        }
        switch band {
        case .high: return trainHard
        case .steady: return steadyTraining
        case .lower: return lighterSuggested
        case .building, .noScore: return followUsualPlan
        }
    }
}

enum HealthV5Copy {
    static let whyNoScoreYet = "Why no score yet?"
    static let reminderHeadline = "Get a quiet nudge when your day is ready"
    static let reminderBody = "Fires on this device once sleep and readiness arrive, or at your backup time. Lock screen shows only “Your day is ready” — never health numbers."
    static let firstWeekExplainer = "After 7 nights, we can compare last night’s sleep with your usual sleep."
    static let notMedicalAdvice = "Training estimate · Not medical advice"
    static let notLinkedStatus = "Not linked"
    static let noReadingLastNight = "No reading for last night"
    static let waitingForFirstNight = "Waiting for first night"
    static let noSleepRecordedLastNight = "No sleep recorded last night"
    static let bedtimeSubtitle = "Based on your wake time"
    static let bedtimeTravelSubtitle = "Based on your wake time · adjusting to local clock"
    static let cardioRecordNotice = "Record it on your watch or Peloton — it'll merge here"

    static func bedtimeSurfaceSubtitle(isTraveling: Bool) -> String {
        isTraveling ? bedtimeTravelSubtitle : bedtimeSubtitle
    }

    static func formatDuration(minutes: Int) -> String {
        let clamped = max(0, minutes)
        let hours = clamped / 60
        let mins = clamped % 60
        if hours == 0 {
            return "\(mins)m"
        }
        return String(format: "%dh %02dm", hours, mins)
    }
}

// MARK: - Exact §5 VoiceOver Accessibility Labels

enum HealthV5Accessibility {
    static func readinessGaugeLabel(
        score: Int?,
        band: HealthV5ReadinessBand,
        usualRange: ClosedRange<Int>?,
        buildingNights: Int?
    ) -> String {
        if let score, (0...100).contains(score) {
            if let range = usualRange {
                let position: String
                if score > range.upperBound {
                    position = "above"
                } else if score < range.lowerBound {
                    position = "below"
                } else {
                    position = "within"
                }
                return "Readiness gauge: \(score) out of 100, \(band.spokenLabel), \(position) your usual range of \(range.lowerBound) to \(range.upperBound)."
            }
            return "Readiness gauge: \(score) out of 100, \(band.spokenLabel)."
        }
        if let nights = buildingNights, band == .building {
            let clamped = min(max(nights, 0), 7)
            return "Readiness baseline building: \(clamped) of 7 nights recorded. Score unavailable."
        }
        return "Readiness score unavailable. Waiting for all three overnight readings."
    }

    static func wakeStopLabel(
        wakeTimeText: String?,
        verdict: String,
        score: Int?,
        band: HealthV5ReadinessBand,
        reasonText: String?
    ) -> String {
        let timePart = wakeTimeText ?? "time unavailable"
        let readinessPart = score.map { "\($0), \(band.spokenLabel)" } ?? "unavailable, \(band.spokenLabel)"
        if let reasonText, !reasonText.isEmpty {
            return "Wake stop at \(timePart). \(verdict). Readiness \(readinessPart). \(reasonText)"
        }
        return "Wake stop at \(timePart). \(verdict). Readiness \(readinessPart)."
    }

    static func nowDividerLabel(timeText: String) -> String {
        "Current time \(timeText)"
    }

    static func workoutStopLabel(
        timeText: String = "8:00 AM",
        planName: String,
        modeLabel: String,
        durationMinutes: Int,
        totalSets: Int,
        volumeText: String,
        isExpanded: Bool
    ) -> String {
        let tail = isExpanded
            ? "Expanded with split, mode, pin, swap, preference, and warm-up controls."
            : "Activate Customize to edit lifts in one tap."
        return "Workout stop at \(timeText). \(planName), \(modeLabel) mode, \(durationMinutes) minutes, \(totalSets) sets, \(volumeText). \(tail)"
    }

    static func restDayStopLabel() -> String {
        "Planned rest day. Rest Day, active recovery. Log workout anyway available."
    }

    static func missedWorkoutStopLabel(timeText: String = "8:00 AM", planName: String) -> String {
        "\(timeText) \(planName) skipped. No problem. Options to move to tomorrow or log anyway."
    }

    static func secondWorkoutStopLabel(
        timeText: String = "5:30 PM",
        title: String,
        durationMinutes: Int,
        distanceText: String,
        combinedLoadText: String
    ) -> String {
        "Second workout at \(timeText). \(title), \(durationMinutes) minutes, \(distanceText). Combined daily activity load \(combinedLoadText)."
    }

    static func reminderPromptStopLabel(backupTime: HealthV5ReminderTime) -> String {
        "Morning reminder prompt. Optional local reminder at \(backupTime.displayLabel)."
    }

    static func pmAlertsStopLabel(count: Int, isExpanded: Bool) -> String {
        let state = isExpanded ? "Expanded." : "Collapsed. Activate Review to inspect items."
        return "PM review stop. \(count) things to review. \(state)"
    }

    static func pmSingleDuplicateStopLabel(title: String, openCount: Int) -> String {
        "PM possible duplicate. \(title) saved twice. \(openCount) open."
    }

    static func pmOfflineConflictStopLabel(
        title: String,
        localSummary: String,
        remoteSummary: String
    ) -> String {
        "Possible duplicate workout. \(title): \(localSummary), \(remoteSummary)."
    }

    static func replicaTriageItemLabel(
        entityLabel: String,
        revision: Int64,
        isResolved: Bool
    ) -> String {
        let state = isResolved ? "Aligned to Mac vault." : "Waiting for vault confirmation."
        return "Private replica mismatch. \(entityLabel) at revision \(revision). \(state)"
    }

    static func travelBannerLabel(offsetText: String, cityName: String) -> String {
        let spokenOffset = offsetText
            .replacingOccurrences(of: "+", with: "plus ")
            .replacingOccurrences(of: "-", with: "minus ")
            .replacingOccurrences(of: "h", with: " hours")
        return "Travel notice: Time zone changed, \(spokenOffset), \(cityName). Wake and bedtime are adjusting to local clock."
    }

    static func bedtimeStopLabel(
        bedtimeText: String,
        surfaceSubtitle: String,
        goalHoursText: String
    ) -> String {
        "Bedtime stop tonight at \(bedtimeText). \(surfaceSubtitle). Sleep goal \(goalHoursText)."
    }

    static func tomorrowStopLabel(
        dayName: String,
        planName: String,
        durationMinutes: Int?,
        totalSets: Int?,
        openingSummary: String?
    ) -> String {
        let durationText = durationMinutes.map { "\($0) minutes" } ?? "duration unavailable"
        let setsText = totalSets.map { "\($0) sets" } ?? "sets unavailable"
        let openingText: String
        if let openingSummary, !openingSummary.isEmpty {
            openingText = "Opens with \(openingSummary)."
        } else {
            openingText = "Opening lift unavailable."
        }
        return "Tomorrow stop, \(dayName). \(planName), \(durationText), \(setsText). \(openingText)"
    }
}

// MARK: - Vault-Fed Readiness Input (Zero Phone Readiness Math)

enum HealthV5MissingReason: String, Equatable, Hashable, Sendable {
    case sleep = "sleep_missing"
    case hrv = "hrv_missing"
    case restingHeartRate = "rhr_missing"
    case hrvBaseline = "hrv_baseline_insufficient"
    case restingBaseline = "rhr_baseline_insufficient"
    case unavailable = "unavailable"

    var userMessage: String {
        switch self {
        case .sleep: "Missing sleep"
        case .hrv: "Missing HRV"
        case .restingHeartRate: "Missing resting heart rate"
        case .hrvBaseline: "Not enough HRV baseline data"
        case .restingBaseline: "Not enough resting heart rate baseline data"
        case .unavailable: "Readiness unavailable"
        }
    }
}

/// Pure presentation view of vault-supplied readiness values.
/// The phone never computes readiness from raw vitals or fills missing inputs.
struct HealthV5ReadinessInput: Equatable, Sendable {
    let finalScore: Int?
    let hrvComponentScore: Int?
    let rhrComponentScore: Int?
    let sleepComponentScore: Int?
    let usualRange: ClosedRange<Int>?
    let usualMedian: Int?
    let recordedNights: Int
    let justReachedBaseline: Bool
    let missingReasons: [HealthV5MissingReason]
    let reasonSummary: String?
    let canonical: Bool

    init(
        finalScore: Int? = nil,
        hrvComponentScore: Int? = nil,
        rhrComponentScore: Int? = nil,
        sleepComponentScore: Int? = nil,
        usualRange: ClosedRange<Int>? = nil,
        usualMedian: Int? = nil,
        recordedNights: Int = 0,
        justReachedBaseline: Bool = false,
        missingReasons: [HealthV5MissingReason] = [],
        reasonSummary: String? = nil,
        canonical: Bool = false
    ) {
        self.finalScore = finalScore.flatMap { (0...100).contains($0) ? $0 : nil }
        self.hrvComponentScore = hrvComponentScore.flatMap { (0...100).contains($0) ? $0 : nil }
        self.rhrComponentScore = rhrComponentScore.flatMap { (0...100).contains($0) ? $0 : nil }
        self.sleepComponentScore = sleepComponentScore.flatMap { (0...100).contains($0) ? $0 : nil }
        self.usualRange = usualRange
        self.usualMedian = usualMedian.flatMap { (0...100).contains($0) ? $0 : nil }
        self.recordedNights = max(0, recordedNights)
        self.justReachedBaseline = justReachedBaseline
        self.missingReasons = missingReasons
        self.reasonSummary = reasonSummary
        self.canonical = canonical
    }

    /// The canonical producer has already checked the per-device baseline.
    /// A local night count cannot establish eligibility for a remote series.
    var effectiveScore: Int? {
        guard missingReasons.isEmpty, canonical || recordedNights >= 7, let finalScore else {
            return nil
        }
        return finalScore
    }

    var clampedBuildingNights: Int {
        min(max(recordedNights, 0), 7)
    }

    var nightsProgressText: String {
        "\(clampedBuildingNights) of 7 nights"
    }

    var firstWeekSubtitle: String? {
        if justReachedBaseline && recordedNights >= 7 {
            return "Baseline ready"
        }
        guard recordedNights < 7, effectiveScore == nil else { return nil }
        let remaining = max(1, 7 - recordedNights)
        return remaining == 1 ? "Baseline in 1 night" : "Baseline in \(remaining) nights"
    }

    var missingReasonsText: String? {
        guard !missingReasons.isEmpty else { return nil }
        return missingReasons.map(\.userMessage).joined(separator: " · ")
    }

    static let empty = HealthV5ReadinessInput()
}

// MARK: - Strict HRV Separation & Resting Heart Rate

enum HealthV5HRVMethod: String, Equatable, Hashable, Sendable {
    case sdnn = "SDNN"
    case rmssd = "RMSSD"
}

struct HealthV5HRVSeries: Identifiable, Equatable, Sendable {
    let id: String
    let deviceID: String
    let deviceName: String
    let method: HealthV5HRVMethod
    let todayMs: Int?
    let usualMedianMs: Int?
    let usualRangeMs: ClosedRange<Int>?
    let isReadinessInput: Bool
    let unavailableReason: String?

    init(
        id: String,
        deviceID: String,
        deviceName: String,
        method: HealthV5HRVMethod,
        todayMs: Int? = nil,
        usualMedianMs: Int? = nil,
        usualRangeMs: ClosedRange<Int>? = nil,
        isReadinessInput: Bool = false,
        unavailableReason: String? = nil
    ) {
        self.id = id
        self.deviceID = deviceID
        self.deviceName = deviceName
        self.method = method
        self.todayMs = todayMs.flatMap { $0 > 0 ? $0 : nil }
        self.usualMedianMs = usualMedianMs.flatMap { $0 > 0 ? $0 : nil }
        self.usualRangeMs = usualRangeMs
        self.isReadinessInput = isReadinessInput
        self.unavailableReason = unavailableReason
    }

    static func separate(_ series: [HealthV5HRVSeries]) -> (sdnn: [HealthV5HRVSeries], rmssd: [HealthV5HRVSeries]) {
        (
            sdnn: series.filter { $0.method == .sdnn },
            rmssd: series.filter { $0.method == .rmssd }
        )
    }
}

struct HealthV5RHRReading: Equatable, Sendable {
    let deviceName: String?
    let todayBpm: Int?
    let usualMedianBpm: Int?
    let usualRangeBpm: ClosedRange<Int>?
    let unavailableReason: String?

    init(
        deviceName: String? = nil,
        todayBpm: Int? = nil,
        usualMedianBpm: Int? = nil,
        usualRangeBpm: ClosedRange<Int>? = nil,
        unavailableReason: String? = nil
    ) {
        self.deviceName = deviceName
        self.todayBpm = todayBpm.flatMap { $0 > 0 ? $0 : nil }
        self.usualMedianBpm = usualMedianBpm.flatMap { $0 > 0 ? $0 : nil }
        self.usualRangeBpm = usualRangeBpm
        self.unavailableReason = unavailableReason
    }

    static let empty = HealthV5RHRReading()
}

// MARK: - Deterministic Sleep Selection & Global Sleep Goal

struct HealthV5SleepGoal: Equatable, Sendable {
    static let minMinutes = 360   // 6.0h
    static let maxMinutes = 600   // 10.0h
    static let stepMinutes = 30   // 0.5h
    static let defaultMinutes = 480 // 8.0h

    let minutes: Int

    init(minutes: Int = defaultMinutes) {
        if (Self.minMinutes...Self.maxMinutes).contains(minutes),
           minutes.isMultiple(of: Self.stepMinutes) {
            self.minutes = minutes
        } else {
            self.minutes = Self.defaultMinutes
        }
    }

    var hours: Double {
        Double(minutes) / 60.0
    }

    var formattedHours: String {
        String(format: "%.1fh", hours)
    }

    static var allOptions: [HealthV5SleepGoal] {
        stride(from: minMinutes, through: maxMinutes, by: stepMinutes).map(HealthV5SleepGoal.init(minutes:))
    }
}

struct HealthV5SleepSession: Identifiable, Equatable, Sendable {
    let id: String
    let deviceName: String
    let startMinute: Int
    let endMinute: Int
    let asleepMinutes: Int
    let inBedMinutes: Int
    let deepMinutes: Int?
    let coreMinutes: Int?
    let remMinutes: Int?
    let awakeMinutes: Int?
    let hasDetailedStages: Bool
    let isWatch: Bool
    let isActiveWatch: Bool
    let isNap: Bool
    let windowText: String?

    init(
        id: String,
        deviceName: String,
        startMinute: Int,
        endMinute: Int,
        asleepMinutes: Int,
        inBedMinutes: Int,
        deepMinutes: Int? = nil,
        coreMinutes: Int? = nil,
        remMinutes: Int? = nil,
        awakeMinutes: Int? = nil,
        hasDetailedStages: Bool,
        isWatch: Bool = false,
        isActiveWatch: Bool = false,
        isNap: Bool = false,
        windowText: String? = nil
    ) {
        self.id = id
        self.deviceName = deviceName
        self.startMinute = startMinute
        self.endMinute = endMinute
        self.asleepMinutes = max(0, asleepMinutes)
        self.inBedMinutes = max(asleepMinutes, inBedMinutes)
        self.deepMinutes = deepMinutes
        self.coreMinutes = coreMinutes
        self.remMinutes = remMinutes
        self.awakeMinutes = awakeMinutes
        self.hasDetailedStages = hasDetailedStages
        self.isWatch = isWatch
        self.isActiveWatch = isActiveWatch
        self.isNap = isNap
        self.windowText = windowText
    }

    var formattedAsleep: String {
        HealthV5Copy.formatDuration(minutes: asleepMinutes)
    }

    var formattedInBed: String {
        HealthV5Copy.formatDuration(minutes: inBedMinutes)
    }

    var efficiencyPercent: Int? {
        guard inBedMinutes > 0 else { return nil }
        return Int((Double(asleepMinutes) / Double(inBedMinutes) * 100.0).rounded())
    }
}

struct HealthV5SleepSelection: Equatable, Sendable {
    let primary: HealthV5SleepSession
    let alternates: [HealthV5SleepSession]
    let naps: [HealthV5SleepSession]
    let reasonText: String
}

/// Deterministic primary overnight sleep selector:
/// 1) detailed sleep stages present first,
/// 2) longer time asleep,
/// 3) watch / active watch device tie-breaker,
/// 4) earlier start minute,
/// 5) stable session ID.
/// Naps are always kept separate.
enum HealthV5SleepSelector {
    static func selectPrimary(from sessions: [HealthV5SleepSession]) -> HealthV5SleepSelection? {
        let naps = sessions
            .filter(\.isNap)
            .sorted { ($0.startMinute, $0.id) < ($1.startMinute, $1.id) }
        let overnight = sessions.filter { !$0.isNap }
        guard !overnight.isEmpty else { return nil }

        let ranked = overnight.sorted { lhs, rhs in
            if lhs.hasDetailedStages != rhs.hasDetailedStages {
                return lhs.hasDetailedStages && !rhs.hasDetailedStages
            }
            if lhs.asleepMinutes != rhs.asleepMinutes {
                return lhs.asleepMinutes > rhs.asleepMinutes
            }
            if lhs.isWatch != rhs.isWatch {
                return lhs.isWatch && !rhs.isWatch
            }
            if lhs.isActiveWatch != rhs.isActiveWatch {
                return lhs.isActiveWatch && !rhs.isActiveWatch
            }
            if lhs.startMinute != rhs.startMinute {
                return lhs.startMinute < rhs.startMinute
            }
            return lhs.id < rhs.id
        }

        let primary = ranked[0]
        let alternates = Array(ranked.dropFirst())
        let reasonText = plainLanguageReason(primary: primary, alternates: alternates)
        return HealthV5SleepSelection(
            primary: primary,
            alternates: alternates,
            naps: naps,
            reasonText: reasonText
        )
    }

    private static func plainLanguageReason(
        primary: HealthV5SleepSession,
        alternates: [HealthV5SleepSession]
    ) -> String {
        guard !alternates.isEmpty else {
            return primary.hasDetailedStages
                ? "Recorded by \(primary.deviceName) with detailed sleep stages."
                : "Recorded by \(primary.deviceName)."
        }
        if primary.hasDetailedStages, alternates.contains(where: { !$0.hasDetailedStages }) {
            return "Using \(primary.deviceName) because it recorded detailed sleep stages."
        }
        if alternates.allSatisfy({ primary.asleepMinutes > $0.asleepMinutes }) {
            return "Using \(primary.deviceName) because it captured the longest overnight sleep."
        }
        return "Using \(primary.deviceName) as your primary overnight recording."
    }
}

// MARK: - Raw Daily Activity Load (Never Capped / Rescaled)

enum HealthV5ActivityCategory: String, Equatable, Sendable {
    case lifting
    case cardio
}

struct HealthV5WorkoutEffortItem: Identifiable, Equatable, Sendable {
    let id: String
    let title: String
    let category: HealthV5ActivityCategory
    let activeMinutes: Int?
    var effortRating: Int?
    let sourceName: String?
    let detailSummary: String

    init(
        id: String,
        title: String,
        category: HealthV5ActivityCategory,
        activeMinutes: Int?,
        effortRating: Int? = nil,
        sourceName: String? = nil,
        detailSummary: String = ""
    ) {
        self.id = id
        self.title = title
        self.category = category
        self.activeMinutes = activeMinutes.flatMap { $0 >= 0 ? $0 : nil }
        self.effortRating = effortRating.map { min(max($0, 1), 10) }
        self.sourceName = sourceName
        self.detailSummary = detailSummary
    }

    var effectiveEffort: Int {
        effortRating.map { min(max($0, 1), 10) } ?? 5
    }

    var isDefaultEffort: Bool {
        effortRating == nil
    }

    var effortBadgeText: String {
        "\(effectiveEffort)/10"
    }

    var effortDescription: String {
        isDefaultEffort ? "\(effectiveEffort)/10 default" : "\(effectiveEffort)/10 rated"
    }

    /// Raw additive formula: activeMinutes * effort / 5. Never capped.
    var load: Double? {
        guard let activeMinutes, activeMinutes >= 0 else { return nil }
        return Double(activeMinutes) * Double(effectiveEffort) / 5.0
    }
}

struct HealthV5ActivityLoad: Equatable, Sendable {
    var workouts: [HealthV5WorkoutEffortItem]
    let steps: Int?
    let sevenDayAverage: Double?
    let canonicalMilli: Int?
    let authoritative: Bool
    let unavailableReason: String?

    init(
        workouts: [HealthV5WorkoutEffortItem] = [],
        steps: Int? = nil,
        sevenDayAverage: Double? = nil,
        canonicalMilli: Int? = nil,
        authoritative: Bool = false,
        unavailableReason: String? = nil
    ) {
        self.workouts = workouts
        self.steps = steps.flatMap { $0 >= 0 ? $0 : nil }
        self.canonicalMilli = canonicalMilli
        self.authoritative = authoritative
        self.sevenDayAverage = sevenDayAverage.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        self.unavailableReason = unavailableReason
    }

    var stepsLoad: Double? {
        guard let steps, steps >= 0 else { return nil }
        return Double(steps) / 1000.0
    }

    var liftingLoad: Double {
        workouts
            .filter { $0.category == .lifting }
            .compactMap(\.load)
            .reduce(0, +)
    }

    var cardioLoad: Double {
        workouts
            .filter { $0.category == .cardio }
            .compactMap(\.load)
            .reduce(0, +)
    }

    /// Exact raw additive daily activity load: sum(workout loads) + steps / 1,000.
    /// Never capped at 0-21 or rescaled.
    var totalLoad: Double? {
        if authoritative { return canonicalMilli.map { Double($0) / 1000 } }
        guard let stepsLoad else { return nil }
        var sum = stepsLoad
        for workout in workouts {
            guard let itemLoad = workout.load else { return nil }
            sum += itemLoad
        }
        return (sum * 10).rounded() / 10
    }

    var formattedTotalLoad: String {
        guard let totalLoad else { return "—" }
        return String(format: "%.1f", totalLoad)
    }

    static let empty = HealthV5ActivityLoad()
}

// MARK: - Exact §10.4 Richness Breakdown (matches vault/crates/dedupe/src/richness.rs)

struct HealthV5RichnessInputs: Equatable, Sendable {
    var isHearthFitWithCompletedSets: Bool = false
    var gpsRouteCompleted: Bool = false
    var gpsRouteConsent: Bool = false
    var gpsRoutePoints: Int = 0
    var hrSeriesCount: Int = 0
    var avgHRBpm: Double? = nil
    var maxHRBpm: Double? = nil
    var distanceMeters: Double? = nil
    var activeEnergyKcal: Double? = nil
    var totalEnergyKcal: Double? = nil
    var hasSplits: Bool = false
    var hasPauseIntervals: Bool = false
    var hasElevation: Bool = false
    var elevationGainMeters: Double? = nil
}

struct HealthV5RichnessFactor: Identifiable, Equatable, Sendable {
    enum Kind: String, Equatable, Sendable {
        case hearthFitSets
        case gpsRoute
        case hrSeries
        case distance
        case hrSummary
        case activeEnergy
        case extras
    }

    let kind: Kind
    let label: String
    let points: Int

    var id: String { kind.rawValue }
}

/// Exact §10.4 richness score matching `vault/crates/dedupe/src/richness.rs`.
/// Contains ONLY the 7 canonical vault factors (0...16 max).
struct HealthV5RichnessBreakdown: Equatable, Sendable {
    let hearthFitSetsPts: Int   // 0 or 5
    let gpsRoutePts: Int        // 0 or 4
    let hrSeriesPts: Int        // 0 or 3
    let distancePts: Int        // 0 or 2
    let hrSummaryPts: Int       // 0 or 1 (strictly 0 if hrSeriesPts > 0)
    let activeEnergyPts: Int    // 0 or 1
    let extrasPts: Int          // 0 or 1

    init(
        hearthFitSetsPts: Int = 0,
        gpsRoutePts: Int = 0,
        hrSeriesPts: Int = 0,
        distancePts: Int = 0,
        hrSummaryPts: Int = 0,
        activeEnergyPts: Int = 0,
        extrasPts: Int = 0
    ) {
        self.hearthFitSetsPts = hearthFitSetsPts > 0 ? 5 : 0
        self.gpsRoutePts = gpsRoutePts > 0 ? 4 : 0
        self.hrSeriesPts = hrSeriesPts > 0 ? 3 : 0
        self.distancePts = distancePts > 0 ? 2 : 0
        self.hrSummaryPts = (self.hrSeriesPts == 0 && hrSummaryPts > 0) ? 1 : 0
        self.activeEnergyPts = activeEnergyPts > 0 ? 1 : 0
        self.extrasPts = extrasPts > 0 ? 1 : 0
    }

    static func compute(from inputs: HealthV5RichnessInputs) -> HealthV5RichnessBreakdown {
        func isValidPos(_ value: Double?) -> Bool {
            guard let value else { return false }
            return value.isFinite && value > 0
        }

        let setsPts = inputs.isHearthFitWithCompletedSets ? 5 : 0
        let gpsPts = (inputs.gpsRouteCompleted && inputs.gpsRouteConsent && inputs.gpsRoutePoints > 0) ? 4 : 0
        let hrSeries = inputs.hrSeriesCount > 0 ? 3 : 0
        let hrSummary = (hrSeries == 0 && (isValidPos(inputs.avgHRBpm) || isValidPos(inputs.maxHRBpm))) ? 1 : 0
        let distPts = isValidPos(inputs.distanceMeters) ? 2 : 0
        let activeEnergy = isValidPos(inputs.activeEnergyKcal) ? 1 : 0
        let extras = (
            inputs.hasSplits
            || inputs.hasPauseIntervals
            || inputs.hasElevation
            || isValidPos(inputs.elevationGainMeters)
        ) ? 1 : 0

        return HealthV5RichnessBreakdown(
            hearthFitSetsPts: setsPts,
            gpsRoutePts: gpsPts,
            hrSeriesPts: hrSeries,
            distancePts: distPts,
            hrSummaryPts: hrSummary,
            activeEnergyPts: activeEnergy,
            extrasPts: extras
        )
    }

    var total: Int {
        hearthFitSetsPts
            + gpsRoutePts
            + hrSeriesPts
            + distancePts
            + hrSummaryPts
            + activeEnergyPts
            + extrasPts
    }

    var factors: [HealthV5RichnessFactor] {
        var result: [HealthV5RichnessFactor] = []
        if hearthFitSetsPts > 0 {
            result.append(HealthV5RichnessFactor(kind: .hearthFitSets, label: "Logged sets", points: hearthFitSetsPts))
        }
        if gpsRoutePts > 0 {
            result.append(HealthV5RichnessFactor(kind: .gpsRoute, label: "GPS route", points: gpsRoutePts))
        }
        if hrSeriesPts > 0 {
            result.append(HealthV5RichnessFactor(kind: .hrSeries, label: "Heart-rate series", points: hrSeriesPts))
        }
        if distancePts > 0 {
            result.append(HealthV5RichnessFactor(kind: .distance, label: "Distance", points: distancePts))
        }
        if hrSummaryPts > 0 {
            result.append(HealthV5RichnessFactor(kind: .hrSummary, label: "Heart-rate summary", points: hrSummaryPts))
        }
        if activeEnergyPts > 0 {
            result.append(HealthV5RichnessFactor(kind: .activeEnergy, label: "Active energy", points: activeEnergyPts))
        }
        if extrasPts > 0 {
            result.append(HealthV5RichnessFactor(kind: .extras, label: "Splits, pauses, or elevation", points: extrasPts))
        }
        return result
    }
}

struct HealthV5SourceRecording: Identifiable, Equatable, Sendable {
    let id: String
    let sourceName: String
    let windowSummary: String
    let durationSummary: String
    let metricsNote: String
    let richness: HealthV5RichnessBreakdown
    let isWatch: Bool
    let isActiveWatch: Bool
    let startTimestamp: TimeInterval
}

enum HealthV5MergeDecision: Equatable, Sendable {
    case pending
    case separate
    case merged(primaryID: String)
}

/// A workout match can have two competing proposals.
/// Only ambiguous duplicate recordings need this review.
struct HealthV5OfflineConflict: Equatable, Sendable {
    let localDeviceName: String
    let localChoiceLabel: String
    let localDecision: HealthV5MergeDecision
    let remoteDeviceName: String
    let remoteChoiceLabel: String
    let remoteDecision: HealthV5MergeDecision
    var isResolved: Bool

    var localSummary: String {
        "\(localDeviceName) chose \(localChoiceLabel)"
    }

    var remoteSummary: String {
        "\(remoteDeviceName) chose \(remoteChoiceLabel)"
    }
}

struct HealthV5CanonicalWorkout: Identifiable, Equatable, Sendable {
    let id: String
    let title: String
    let recordings: [HealthV5SourceRecording]
    var decision: HealthV5MergeDecision
    var conflict: HealthV5OfflineConflict?
    var previousDecision: HealthV5MergeDecision?
    var iosWorkoutId: String? = nil
    var androidWorkoutId: String? = nil

    var triagePair: (iosWorkoutId: String, androidWorkoutId: String)? {
        if let ios = iosWorkoutId?.trimmingCharacters(in: .whitespacesAndNewlines), !ios.isEmpty,
           let android = androidWorkoutId?.trimmingCharacters(in: .whitespacesAndNewlines), !android.isEmpty {
            return (ios, android)
        }
        if let separator = id.range(of: "::") {
            let ios = String(id[..<separator.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
            let android = String(id[separator.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if !ios.isEmpty && !android.isEmpty {
                return (ios, android)
            }
        }
        guard recordings.count >= 2 else { return nil }
        let isIOSHint: (HealthV5SourceRecording) -> Bool = { rec in
            let hay = "\(rec.id) \(rec.sourceName)".lowercased()
            return rec.isWatch || hay.contains("ios") || hay.contains("iphone") || hay.contains("apple")
        }
        let isAndroidHint: (HealthV5SourceRecording) -> Bool = { rec in
            let hay = "\(rec.id) \(rec.sourceName)".lowercased()
            return hay.contains("android") || hay.contains("pixel") || hay.contains("health connect") || hay.contains("fitbit")
        }
        if let iosRec = recordings.first(where: isIOSHint),
           let otherRec = recordings.first(where: { $0.id != iosRec.id }) {
            return (iosRec.id, otherRec.id)
        }
        if let androidRec = recordings.first(where: isAndroidHint),
           let otherRec = recordings.first(where: { $0.id != androidRec.id }) {
            return (otherRec.id, androidRec.id)
        }
        return (recordings[0].id, recordings[1].id)
    }

    func matchesTriageEntry(_ entry: TriageDecisionEntry) -> Bool {
        if let pair = triagePair,
           pair.iosWorkoutId == entry.iosWorkoutId && pair.androidWorkoutId == entry.androidWorkoutId {
            return true
        }
        if id == entry.pairKey {
            return true
        }
        let recordingIDs = Set(recordings.map(\.id))
        return recordingIDs.contains(entry.iosWorkoutId) && recordingIDs.contains(entry.androidWorkoutId)
    }

    mutating func applySyncedDecision(_ newDecision: HealthV5MergeDecision) {
        guard decision != newDecision else { return }
        decision = newDecision
        previousDecision = nil
    }

    var primaryRecording: HealthV5SourceRecording? {
        switch decision {
        case .merged(let primaryID):
            return recordings.first { $0.id == primaryID } ?? Self.preferredPrimary(from: recordings)
        case .pending, .separate:
            return Self.preferredPrimary(from: recordings)
        }
    }

    var canUndo: Bool {
        previousDecision != nil
    }

    var isMerged: Bool {
        if case .merged = decision { return true }
        return false
    }

    static func preferredPrimary(from recordings: [HealthV5SourceRecording]) -> HealthV5SourceRecording? {
        recordings.sorted { lhs, rhs in
            if lhs.richness.total != rhs.richness.total {
                return lhs.richness.total > rhs.richness.total
            }
            if lhs.isWatch != rhs.isWatch {
                return lhs.isWatch && !rhs.isWatch
            }
            if lhs.isActiveWatch != rhs.isActiveWatch {
                return lhs.isActiveWatch && !rhs.isActiveWatch
            }
            if lhs.startTimestamp != rhs.startTimestamp {
                return lhs.startTimestamp < rhs.startTimestamp
            }
            return lhs.id < rhs.id
        }.first
    }

    mutating func merge(primaryID: String? = nil) {
        let targetID = primaryID ?? Self.preferredPrimary(from: recordings)?.id
        guard let targetID else { return }
        previousDecision = decision
        decision = .merged(primaryID: targetID)
    }

    mutating func keepSeparate() {
        previousDecision = decision
        decision = .separate
    }

    mutating func split() {
        previousDecision = decision
        decision = .separate
    }

    mutating func pickPrimary(_ recordingID: String) {
        guard recordings.contains(where: { $0.id == recordingID }) else { return }
        previousDecision = decision
        decision = .merged(primaryID: recordingID)
    }

    mutating func resolveConflict(keepLocal: Bool) {
        guard var conflict else { return }
        previousDecision = decision
        decision = keepLocal ? conflict.localDecision : conflict.remoteDecision
        conflict.isResolved = true
        self.conflict = conflict
    }

    mutating func undo() {
        guard let prior = previousDecision else { return }
        decision = prior
        previousDecision = nil
        if var conflict, conflict.isResolved {
            conflict.isResolved = false
            self.conflict = conflict
        }
    }
}

/// Surfaces a `PrivateReplica` same-revision mismatch into the Health review queue with
/// local summaries of both the iCloud copy and the authoritative Mac vault copy.
/// Never log `iCloudCopy` or `macVaultCopy`.
struct HealthV5ReplicaTriageItem: Identifiable, Equatable, Sendable {
    let key: ReplicaSnapshot.Key
    let revision: Int64
    let iCloudCopy: String
    let macVaultCopy: String
    var isResolved: Bool

    init(
        key: ReplicaSnapshot.Key,
        revision: Int64,
        iCloudCopy: String,
        macVaultCopy: String,
        isResolved: Bool = false
    ) {
        self.key = key
        self.revision = revision
        self.iCloudCopy = iCloudCopy
        self.macVaultCopy = macVaultCopy
        self.isResolved = isResolved
    }

    var id: String {
        "replica-\(key.kind.rawValue)-\(key.id)-r\(revision)"
    }

    var entityLabel: String {
        key.kind.label
    }

    var title: String {
        "Private replica mismatch · \(entityLabel)"
    }

    var summary: String {
        "Stored iCloud copy of \(entityLabel.lowercased()) differs from your Mac vault at revision \(revision). Nothing was overwritten."
    }
}

// MARK: - Alerts, Travel, Lighter-Plan Swap & Day Rail Models

enum HealthV5AlertItem: Identifiable, Equatable, Sendable {
    case duplicateWorkout(id: String, workoutID: String, title: String, summary: String)
    case offlineConflict(id: String, workoutID: String, title: String, localSummary: String, remoteSummary: String)
    case replicaConflict(id: String, key: ReplicaSnapshot.Key, revision: Int64, title: String, summary: String)
    case vaultSyncConflict(id: String, conflictId: String, title: String, acceptedSummary: String, incomingSummary: String)
    case staleSync(id: String, sourceName: String, summary: String)

    var id: String {
        switch self {
        case .duplicateWorkout(let id, _, _, _),
             .offlineConflict(let id, _, _, _, _),
             .replicaConflict(let id, _, _, _, _),
             .vaultSyncConflict(let id, _, _, _, _),
             .staleSync(let id, _, _):
            return id
        }
    }

    var title: String {
        switch self {
        case .duplicateWorkout(_, _, let title, _),
             .offlineConflict(_, _, let title, _, _),
             .replicaConflict(_, _, _, let title, _),
             .vaultSyncConflict(_, _, let title, _, _):
            return title
        case .staleSync(_, let sourceName, _):
            return "\(sourceName) sync is out of date"
        }
    }

    var summary: String {
        switch self {
        case .duplicateWorkout(_, _, _, let summary),
             .replicaConflict(_, _, _, _, let summary),
             .staleSync(_, _, let summary):
            return summary
        case .offlineConflict(_, _, _, let localSummary, let remoteSummary):
            return "\(localSummary) · \(remoteSummary). Both stay saved."
        case .vaultSyncConflict(_, _, _, let acceptedSummary, let incomingSummary):
            return "\(acceptedSummary) · \(incomingSummary). Should they count as one workout?"
        }
    }

    var isConflict: Bool {
        switch self {
        case .offlineConflict, .replicaConflict, .vaultSyncConflict:
            return true
        case .duplicateWorkout, .staleSync:
            return false
        }
    }
}

struct HealthV5TravelNotice: Equatable, Sendable {
    let offsetText: String
    let cityName: String

    var bannerTitle: String {
        "Time zone changed · \(offsetText) · \(cityName)"
    }
}

/// Guards lighter-plan swap strictly to low-readiness days for today's unstarted,
/// auto-generated plan. Never alters confirmed drafts, active workouts, manual picks,
/// or future days.
struct HealthV5LighterSwapState: Equatable, Sendable {
    var isTodayAutoGeneratedUnstartedPlan: Bool
    var isActiveWorkout: Bool
    var isConfirmedDraft: Bool
    var isManualPick: Bool
    var isFutureDay: Bool
    var isApplied: Bool
    var userKeptFullPlan: Bool

    init(
        isTodayAutoGeneratedUnstartedPlan: Bool = false,
        isActiveWorkout: Bool = false,
        isConfirmedDraft: Bool = false,
        isManualPick: Bool = false,
        isFutureDay: Bool = false,
        isApplied: Bool = false,
        userKeptFullPlan: Bool = false
    ) {
        self.isTodayAutoGeneratedUnstartedPlan = isTodayAutoGeneratedUnstartedPlan
        self.isActiveWorkout = isActiveWorkout
        self.isConfirmedDraft = isConfirmedDraft
        self.isManualPick = isManualPick
        self.isFutureDay = isFutureDay
        self.isApplied = isApplied
        self.userKeptFullPlan = userKeptFullPlan
    }

    func isEligible(readinessBand: HealthV5ReadinessBand) -> Bool {
        readinessBand == .lower
            && isTodayAutoGeneratedUnstartedPlan
            && !isActiveWorkout
            && !isConfirmedDraft
            && !isManualPick
            && !isFutureDay
            && !userKeptFullPlan
    }
}

struct HealthV5SecondWorkout: Equatable, Sendable {
    let timeText: String
    let title: String
    let durationMinutes: Int
    let distanceText: String
}

struct HealthV5TomorrowPlan: Equatable, Sendable {
    let dayAbbreviation: String
    let dayFullName: String
    let title: String
    let durationMinutes: Int?
    let totalSets: Int?
    let openingSummary: String?

    var formattedDuration: String {
        durationMinutes.map { "\($0) min" } ?? "—"
    }

    var formattedSetCount: String {
        totalSets.map { "\($0) sets" } ?? "—"
    }

    var formattedMetricsSummary: String {
        "\(formattedDuration) · \(formattedSetCount)"
    }

    var formattedOpeningSummary: String {
        guard let openingSummary, !openingSummary.isEmpty else { return "—" }
        return openingSummary
    }
}

struct HealthV5RailWorkoutSummary: Equatable, Sendable {
    let timeText: String
    var title: String
    var modeLabel: String
    var durationMinutes: Int
    var totalSets: Int
    var volumeText: String
    var isRestDay: Bool
    var isMissed: Bool
    var movedToTomorrow: Bool
    var secondWorkout: HealthV5SecondWorkout?
    var tomorrowPlan: HealthV5TomorrowPlan?
}

struct HealthV5BedtimeSummary: Equatable, Sendable {
    let targetTimeText: String?
    let wakeTimeText: String?
    var sleepGoal: HealthV5SleepGoal
    let unavailableReason: String?

    static let empty = HealthV5BedtimeSummary(
        targetTimeText: nil,
        wakeTimeText: nil,
        sleepGoal: HealthV5SleepGoal(),
        unavailableReason: "No wake time recorded yet"
    )
}

struct HealthV5RecordedSource: Identifiable, Equatable, Sendable {
    let id: String
    let name: String
    let category: String
    let lastSyncedText: String
    let isStale: Bool
}

// MARK: - Unified Health v5 Snapshot

struct HealthV5Snapshot: Equatable, Sendable {
    var connection: HealthV5ConnectionState
    var statusLabel: String
    var wakeTimeText: String?
    var nowTimeMorningText: String?
    var nowTimeEveningText: String?
    var isScheduledDayOff: Bool
    var readiness: HealthV5ReadinessInput
    var sleepSessions: [HealthV5SleepSession]
    var sleepUnavailableReason: String?
    var hrvSeries: [HealthV5HRVSeries]
    var rhr: HealthV5RHRReading
    var activityLoad: HealthV5ActivityLoad
    var canonicalWorkouts: [HealthV5CanonicalWorkout]
    var replicaTriageItems: [HealthV5ReplicaTriageItem] = []
    var vaultSyncConflicts: [VaultConflict] = []
    var savedChoices = Set<String>()
    var syncedTriageDecisions: [String: TriageDecisionEntry] = [:]
    var trainingSyncError: String? = nil
    var alerts: [HealthV5AlertItem]
    var recordedSources: [HealthV5RecordedSource]
    var travelNotice: HealthV5TravelNotice?
    var lighterSwap: HealthV5LighterSwapState
    var bedtime: HealthV5BedtimeSummary
    var railWorkout: HealthV5RailWorkoutSummary?

    var readinessBand: HealthV5ReadinessBand {
        HealthV5ReadinessBand.from(
            vaultScore: readiness.effectiveScore,
            recordedNights: readiness.recordedNights,
            connection: connection
        )
    }

    var wakeHeadline: String {
        HealthV5Verdict.headline(band: readinessBand, isScheduledDayOff: isScheduledDayOff)
    }

    func isEffectiveRestDay(dayPlanOverride: DayPlanKind?) -> Bool {
        if let dayPlanOverride {
            return dayPlanOverride == .rest
        }
        return isScheduledDayOff || (railWorkout?.isRestDay == true)
    }

    func effectiveWakeHeadline(dayPlanOverride: DayPlanKind?) -> String {
        HealthV5Verdict.headline(
            band: readinessBand,
            isScheduledDayOff: isEffectiveRestDay(dayPlanOverride: dayPlanOverride)
        )
    }

    /// Whether the snapshot itself carries at least one completed workout record.
    var hasRecordedCompletedWorkout: Bool {
        !activityLoad.workouts.isEmpty || !canonicalWorkouts.isEmpty
    }

    /// Whether a completed workout actually exists for Today's post-workout summary CTA/inspector.
    /// Guards against showing post-workout controls or "Finished"/"Workout saved" when no workout
    /// has been completed yet.
    func hasCompletedWorkoutForTodaySummary(
        dayMode: HealthV5DayMode,
        showingPostWorkoutSummary: Bool,
        hasLocalCompletedWorkout: Bool
    ) -> Bool {
        if hasLocalCompletedWorkout {
            return true
        }
        guard hasRecordedCompletedWorkout else {
            return false
        }
        if showingPostWorkoutSummary || dayMode == .evening || railWorkout?.secondWorkout != nil {
            return true
        }
        // Real linked snapshots (without a morning debug rail fixture) represent synced workouts.
        return railWorkout == nil
    }

    var primarySleepSelection: HealthV5SleepSelection? {
        HealthV5SleepSelector.selectPrimary(from: sleepSessions)
    }

    var separatedHRV: (sdnn: [HealthV5HRVSeries], rmssd: [HealthV5HRVSeries]) {
        HealthV5HRVSeries.separate(hrvSeries)
    }

    var openAlertCount: Int {
        alerts.count
    }

    var shouldCollapseAlerts: Bool {
        alerts.count >= 3
    }

    var hasConflictAlert: Bool {
        alerts.contains(where: \.isConflict)
    }

    var openReplicaTriageItems: [HealthV5ReplicaTriageItem] {
        replicaTriageItems.filter { !$0.isResolved }
    }

    var hasReplicaConflictAlert: Bool {
        alerts.contains {
            if case .replicaConflict = $0 { return true }
            return false
        }
    }

    var hasOfflineWorkoutConflictAlert: Bool {
        alerts.contains {
            if case .offlineConflict = $0 { return true }
            return false
        }
    }

    var hasVaultSyncConflictAlert: Bool {
        !vaultSyncConflicts.isEmpty
    }

    var bedtimeSurfaceSubtitle: String {
        if bedtime.targetTimeText == nil, let unavailable = bedtime.unavailableReason {
            return unavailable
        }
        return HealthV5Copy.bedtimeSurfaceSubtitle(isTraveling: travelNotice != nil)
    }

    /// Hides "Why?" completely whenever there is neither a value nor an explicit
    /// vault-provided explanation/missing reason or baseline countdown.
    func canExplain(_ metric: HealthV5Metric) -> Bool {
        switch metric {
        case .readiness:
            if readiness.effectiveScore != nil { return true }
            if readinessBand == .building { return true }
            if !readiness.missingReasons.isEmpty { return true }
            return false
        case .sleep:
            if primarySleepSelection != nil { return true }
            if let reason = sleepUnavailableReason, !reason.isEmpty { return true }
            return false
        case .hrv:
            if hrvSeries.contains(where: { $0.todayMs != nil }) { return true }
            if hrvSeries.contains(where: { ($0.unavailableReason ?? "").isEmpty == false }) { return true }
            return false
        case .rhr:
            if rhr.todayBpm != nil { return true }
            if let reason = rhr.unavailableReason, !reason.isEmpty { return true }
            return false
        case .activityLoad:
            if activityLoad.totalLoad != nil { return true }
            if let reason = activityLoad.unavailableReason, !reason.isEmpty { return true }
            return false
        }
    }

    /// Polish #1: Returns "Why {score}?" when scored, "Why no score yet?" when unscored
    /// with an explanation, and nil when nothing exists to explain.
    var readinessWhyButtonLabel: String? {
        guard canExplain(.readiness) else { return nil }
        if let score = readiness.effectiveScore {
            return "Why \(score)?"
        }
        return HealthV5Copy.whyNoScoreYet
    }

    /// Production default empty snapshot before a vault is linked.
    /// Zero fake baselines, zero hardcoded devices, zero fabricated synced claims.
    static let empty = HealthV5Snapshot(
        connection: .notLinked,
        statusLabel: HealthV5Copy.notLinkedStatus,
        wakeTimeText: nil,
        nowTimeMorningText: nil,
        nowTimeEveningText: nil,
        isScheduledDayOff: false,
        readiness: .empty,
        sleepSessions: [],
        sleepUnavailableReason: nil,
        hrvSeries: [],
        rhr: .empty,
        activityLoad: .empty,
        canonicalWorkouts: [],
        alerts: [],
        recordedSources: [],
        travelNotice: nil,
        lighterSwap: HealthV5LighterSwapState(),
        bedtime: .empty,
        railWorkout: nil
    )
}

// MARK: - Store & Cross-Tab Routing

enum HealthV5ToastAction: Equatable, Sendable {
    case undoLighterSwap
    case undoCanonicalWorkout(id: String)
}

struct HealthV5Toast: Identifiable, Equatable, Sendable {
    let id = UUID()
    let message: String
    let undoTitle: String?
    let undoAction: HealthV5ToastAction?
}

enum HealthV5ReminderStorageKeys {
    static let handled = "hearthfit.healthv5.morningReminder.handled"
    static let enabled = "hearthfit.healthv5.morningReminder.enabled"
    static let backupTime = "hearthfit.healthv5.morningReminder.backupTime"
}

@MainActor @Observable
final class HealthV5Store {
    private let defaults: UserDefaults
    private let clock: @Sendable () -> Date
    private let usesLiveSystemClock: Bool
    private let fixedCalendar: Calendar?
    var snapshot: HealthV5Snapshot
    private(set) var readinessDay: String?
    var sleepHistory = SleepHistory()
    var sleepDestination: SleepDestination?
    var trendsRepository: any HealthV5TrendsRepository
    var trendsLoadState: HealthV5TrendsLoadState
    private(set) var lastTrendsRefreshDayKey: String? = nil
    var usesDayRailOnToday: Bool
    /// Optional private CloudKit training replica. Stays `nil` (off by default) unless
    /// explicitly opted in and paired.
    var privateReplica: PrivateReplica?
    var replicaActionBusy: Bool = false
    var replicaStatusNote: String?
    /// Handler wired by `TrainingSyncController` to resolve live Vault training/triage conflicts.
    var onResolveVaultSyncConflict: ((VaultConflict, VaultChoice) async -> Bool)?
    /// Handler wired by `TrainingSyncController` to persist & enqueue duplicate-workout triage decisions.
    var onTriageDecision: ((_ iosWorkoutId: String, _ androidWorkoutId: String, _ decision: TriageDecisionKind) -> Void)?
    /// Handler wired by `TrainingSyncController` to refresh 90-day trends from the paired Vault.
    var onRefreshTrends: (() async -> Void)?
    /// Handler wired by `TrainingSyncController` to re-fetch Vault trends when global sleep goal changes.
    var onSleepGoalChanged: ((HealthV5SleepGoal) -> Void)?
    var vaultConflictActionBusy: Bool = false
    var dayMode: HealthV5DayMode
    var usesPinnedFixtureClock: Bool = false
    var pinnedDateText: String? = nil
    #if DEBUG
    var usesDebugFixture: Bool = false
    #endif
    /// Local calendar-day key (`YYYY-MM-DD`) on which the user expanded the folded Wake card
    /// during evening without overriding clock-derived `dayMode` or re-enabling the morning
    /// reminder prompt. Resets automatically once a new calendar day starts.
    private(set) var wakeCardExpandedDayKey: String? = nil
    var reminderPromptVisible: Bool
    var reminderBackupTime: HealthV5ReminderTime
    var reminderEnabled: Bool
    var workoutExpandedOnRail: Bool = false
    var alertsExpanded: Bool = false

    // Cross-tab routing state consumed by PR 2 (Health), PR 3 (Today), and PR 4 (Duo).
    var requestedTab: HealthV5Tab?
    var activeHealthDetail: HealthV5DetailRoute?
    var activeWhyMetric: HealthV5Metric?
    var showingPostWorkoutSummary: Bool = false
    var showingBedtimeSheet: Bool = false
    var toast: HealthV5Toast?

    var usesCanonicalReplica = false
    var replicaProjection: ReplicaProjection?

    var effectiveCalendar: Calendar {
        replicaProjection?.calendar ?? fixedCalendar ?? .autoupdatingCurrent
    }

    var calendar: Calendar {
        effectiveCalendar
    }

    init(
        snapshot: HealthV5Snapshot = .empty,
        trendsRepository: any HealthV5TrendsRepository = EmptyHealthV5TrendsRepository(),
        trendsLoadState: HealthV5TrendsLoadState? = nil,
        usesDayRailOnToday: Bool = true,
        defaults: UserDefaults = .standard,
        clock: (@Sendable () -> Date)? = nil,
        calendar: Calendar? = nil,
        privateReplica: PrivateReplica? = nil
    ) {
        self.defaults = defaults
        self.usesLiveSystemClock = (clock == nil)
        self.clock = clock ?? Date.init
        self.fixedCalendar = calendar
        self.snapshot = snapshot
        self.trendsRepository = trendsRepository
        if let trendsLoadState {
            self.trendsLoadState = trendsLoadState
        } else if let vaultRepo = trendsRepository as? VaultBackedHealthV5TrendsRepository {
            self.trendsLoadState = .loaded(
                vaultRevision: vaultRepo.vaultRevision,
                throughDate: vaultRepo.throughDateString
            )
        } else {
            self.trendsLoadState = snapshot.connection == .notLinked ? .unpaired : .idle
        }
        self.usesDayRailOnToday = usesDayRailOnToday
        self.privateReplica = privateReplica
        self.dayMode = HealthV5DayMode.from(date: self.clock(), calendar: calendar ?? .autoupdatingCurrent)
        let savedHandled = defaults.bool(forKey: HealthV5ReminderStorageKeys.handled)
        let savedEnabled = defaults.bool(forKey: HealthV5ReminderStorageKeys.enabled)
        let savedTime = defaults.string(forKey: HealthV5ReminderStorageKeys.backupTime)
            .flatMap(HealthV5ReminderTime.init(rawValue:)) ?? .t700
        self.reminderBackupTime = savedTime
        self.reminderEnabled = savedEnabled
        self.reminderPromptVisible = !savedHandled && !savedEnabled
    }

    var currentDate: Date {
        clock()
    }

    func resolvedLiveDate(timelineDate: Date) -> Date {
        usesLiveSystemClock ? timelineDate : clock()
    }

    func effectiveDayMode(at date: Date? = nil) -> HealthV5DayMode {
        if usesPinnedFixtureClock {
            return dayMode
        }
        return HealthV5DayMode.from(date: date ?? clock(), calendar: calendar)
    }

    private func localDayKey(for date: Date) -> String {
        let components = effectiveCalendar.dateComponents([.year, .month, .day], from: date)
        return String(
            format: "%04d-%02d-%02d",
            components.year ?? 0,
            components.month ?? 0,
            components.day ?? 0
        )
    }

    func isWakeCardExpandedInEvening(at date: Date? = nil) -> Bool {
        guard let wakeCardExpandedDayKey else { return false }
        return wakeCardExpandedDayKey == localDayKey(for: date ?? clock())
    }

    func toggleEveningWakeCardExpanded(at date: Date? = nil) {
        let targetDate = date ?? clock()
        if isWakeCardExpandedInEvening(at: targetDate) {
            wakeCardExpandedDayKey = nil
        } else {
            wakeCardExpandedDayKey = localDayKey(for: targetDate)
        }
    }

    func expandWakeCardInEvening(at date: Date? = nil) {
        wakeCardExpandedDayKey = localDayKey(for: date ?? clock())
    }

    func collapseWakeCardInEvening() {
        wakeCardExpandedDayKey = nil
    }

    var wakeCardExpandedInEvening: Bool {
        get { isWakeCardExpandedInEvening() }
        set {
            if newValue {
                expandWakeCardInEvening()
            } else {
                collapseWakeCardInEvening()
            }
        }
    }

    func headerDateText(at date: Date? = nil) -> String {
        if usesPinnedFixtureClock, let pinnedDateText {
            return pinnedDateText
        }
        let activeCalendar = calendar
        let formatter = DateFormatter()
        formatter.calendar = activeCalendar
        formatter.timeZone = activeCalendar.timeZone
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "EEEE, MMM d"
        return formatter.string(from: date ?? clock())
    }

    func nowTimeText(at date: Date? = nil) -> String {
        let mode = effectiveDayMode(at: date)
        if usesPinnedFixtureClock {
            if mode == .morning, let pinned = snapshot.nowTimeMorningText {
                return pinned
            }
            if mode == .evening, let pinned = snapshot.nowTimeEveningText {
                return pinned
            }
        }
        let activeCalendar = calendar
        let formatter = DateFormatter()
        formatter.calendar = activeCalendar
        formatter.timeZone = activeCalendar.timeZone
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "h:mm a"
        return formatter.string(from: date ?? clock())
    }

    func nowDividerVoiceOverLabel(at date: Date? = nil) -> String {
        HealthV5Accessibility.nowDividerLabel(timeText: nowTimeText(at: date))
    }

    func shouldShowMorningReminderPrompt(at date: Date? = nil) -> Bool {
        effectiveDayMode(at: date) == .morning && reminderPromptVisible && !reminderEnabled
    }

    var currentNowTimeText: String {
        nowTimeText()
    }

    var shouldUseVaultTrends: Bool {
        #if DEBUG
        return !usesDebugFixture
        #else
        return true
        #endif
    }

    var trendsEmptyState: HealthV5TrendsEmptyState {
        HealthV5TrendsEmptyState.resolve(connection: snapshot.connection, loadState: trendsLoadState)
    }

    func currentDayKey(at date: Date? = nil) -> String {
        localDayKey(for: date ?? clock())
    }

    func trendsWindow(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
        trendsRepository.window(for: range)
    }

    func applyVaultTrends(_ repository: VaultBackedHealthV5TrendsRepository, at date: Date? = nil) {
        trendsRepository = repository
        trendsLoadState = .loaded(
            vaultRevision: repository.vaultRevision,
            throughDate: repository.throughDateString
        )
        lastTrendsRefreshDayKey = localDayKey(for: date ?? clock())
        if snapshot.connection == .notLinked || snapshot.connection == .offline {
            snapshot.connection = .linked
            snapshot.statusLabel = "Synced"
        }
    }

    /// Populates readiness, vitals, and 7D/30D/90D trends from the on-device `LocalHealthStoreData`
    /// when the phone is unpaired (offline mode or waiting for vault approval). Never overwrites
    /// authoritative vault data once linked.
    func applyLocalHealthStore(_ localStore: LocalHealthStoreData, at date: Date? = nil) {
        guard !usesCanonicalReplica, snapshot.connection != .linked else { return }
        guard localStore.totalObservationCount > 0 else { return }
        let targetDate = date ?? clock()
        let sleepGoalMins = snapshot.bedtime.sleepGoal.minutes
        let readiness = localStore.computeReadiness(
            for: targetDate,
            sleepGoalMinutes: sleepGoalMins,
            calendar: effectiveCalendar
        )
        readinessDay = currentDayKey(at: targetDate)
        snapshot.readiness = readiness.readinessInput
        if let rhrBpm = readiness.rhrBpm {
            snapshot.rhr = HealthV5RHRReading(
                deviceName: "Apple Health",
                todayBpm: Int(rhrBpm.rounded()),
                usualMedianBpm: readiness.rhrBaselineBpm.map { Int($0.rounded()) }
            )
        }
        if let hrvMs = readiness.hrvMs,
           let deviceId = readiness.hrvDeviceId,
           let method = readiness.hrvMethod {
            let series = HealthV5HRVSeries(
                id: "\(deviceId):\(method.rawValue)",
                deviceID: deviceId,
                deviceName: "Apple Health",
                method: method,
                todayMs: Int(hrvMs.rounded()),
                usualMedianMs: readiness.hrvBaselineMs.map { Int($0.rounded()) },
                isReadinessInput: true
            )
            snapshot.hrvSeries = [series]
        }
        trendsRepository = localStore.buildLocalTrendsRepository(
            through: targetDate,
            sleepGoalMinutes: sleepGoalMins,
            calendar: effectiveCalendar
        )
    }

    func markVaultTrendsFailed(_ message: String) {
        trendsLoadState = .failed(message)
        if snapshot.connection == .linked || snapshot.connection == .notLinked {
            snapshot.connection = .offline
            snapshot.statusLabel = "Offline"
        }
    }

    func clearVaultTrendsForUnpair() {
        readinessDay = nil
        sleepHistory = SleepHistory()
        trendsRepository = EmptyHealthV5TrendsRepository()
        trendsLoadState = .unpaired
        lastTrendsRefreshDayKey = nil
        snapshot.connection = .notLinked
        snapshot.statusLabel = HealthV5Copy.notLinkedStatus
    }

    func resetTrendsRefreshTracking() {
        lastTrendsRefreshDayKey = nil
    }

    func openTodayMorning() {
        requestedTab = .today
        activeHealthDetail = nil
        activeWhyMetric = nil
        showingPostWorkoutSummary = false
        showingBedtimeSheet = false
        workoutExpandedOnRail = false
        wakeCardExpandedInEvening = false
    }

    func openWhy(_ metric: HealthV5Metric) {
        guard snapshot.canExplain(metric) else { return }
        activeWhyMetric = metric
    }

    func openDetail(_ route: HealthV5DetailRoute) {
        if route == .sleep {
            sleepDestination = SleepDestination(origin: "Today")
            return
        }
        if route == .postWorkout {
            showingPostWorkoutSummary = true
            return
        }
        activeHealthDetail = route
        requestedTab = .health
    }

    func setSleepGoal(minutes: Int) {
        let updated = HealthV5SleepGoal(minutes: minutes)
        guard updated != snapshot.bedtime.sleepGoal else { return }
        snapshot.bedtime.sleepGoal = updated
        for index in sleepHistory.days.indices {
            sleepHistory.days[index].night?.updateGoal(updated.minutes)
        }
        onSleepGoalChanged?(updated)
    }

    func setEffortRating(_ rating: Int, for workoutID: String) {
        let clamped = min(max(rating, 1), 10)
        guard let index = snapshot.activityLoad.workouts.firstIndex(where: { $0.id == workoutID }) else {
            return
        }
        snapshot.activityLoad.workouts[index].effortRating = clamped
    }

    @discardableResult
    func applyLighterPlanSwap(dayPlanOverride: DayPlanKind? = nil) -> Bool {
        guard dayPlanOverride == nil,
              !snapshot.isEffectiveRestDay(dayPlanOverride: dayPlanOverride),
              snapshot.railWorkout?.modeLabel.lowercased() != "cardio",
              snapshot.lighterSwap.isEligible(readinessBand: snapshot.readinessBand),
              !snapshot.lighterSwap.isApplied else {
            return false
        }
        snapshot.lighterSwap.isApplied = true
        if snapshot.railWorkout != nil {
            snapshot.railWorkout?.modeLabel = "Light"
        }
        toast = HealthV5Toast(
            message: "Switched to lighter plan for today",
            undoTitle: "Undo",
            undoAction: .undoLighterSwap
        )
        return true
    }

    func undoLighterPlanSwap() {
        guard snapshot.lighterSwap.isApplied else { return }
        snapshot.lighterSwap.isApplied = false
        if snapshot.railWorkout != nil {
            snapshot.railWorkout?.modeLabel = "Normal"
        }
        toast = nil
    }

    func keepFullPlan() {
        snapshot.lighterSwap.userKeptFullPlan = true
        snapshot.lighterSwap.isApplied = false
        toast = nil
    }

    private func emitTriageDecision(for workout: HealthV5CanonicalWorkout, decision: TriageDecisionKind) {
        guard let pair = workout.triagePair else { return }
        let entry = TriageDecisionEntry(
            iosWorkoutId: pair.iosWorkoutId,
            androidWorkoutId: pair.androidWorkoutId,
            decision: decision
        )
        snapshot.syncedTriageDecisions[entry.pairKey] = entry
        onTriageDecision?(pair.iosWorkoutId, pair.androidWorkoutId, decision)
    }

    func mergeCanonicalWorkout(id: String, primaryID: String? = nil) {
        guard let index = snapshot.canonicalWorkouts.firstIndex(where: { $0.id == id }) else { return }
        snapshot.canonicalWorkouts[index].merge(primaryID: primaryID)
        removeAlerts(forWorkoutID: id)
        emitTriageDecision(for: snapshot.canonicalWorkouts[index], decision: .pair)
        toast = HealthV5Toast(
            message: "Combined recordings · originals kept",
            undoTitle: "Undo",
            undoAction: .undoCanonicalWorkout(id: id)
        )
    }

    func keepSeparateCanonicalWorkout(id: String) {
        guard let index = snapshot.canonicalWorkouts.firstIndex(where: { $0.id == id }) else { return }
        snapshot.canonicalWorkouts[index].keepSeparate()
        removeAlerts(forWorkoutID: id)
        emitTriageDecision(for: snapshot.canonicalWorkouts[index], decision: .keepSeparate)
        toast = HealthV5Toast(
            message: "Kept recordings separate",
            undoTitle: "Undo",
            undoAction: .undoCanonicalWorkout(id: id)
        )
    }

    func splitCanonicalWorkout(id: String) {
        guard let index = snapshot.canonicalWorkouts.firstIndex(where: { $0.id == id }) else { return }
        snapshot.canonicalWorkouts[index].split()
        emitTriageDecision(for: snapshot.canonicalWorkouts[index], decision: .keepSeparate)
        toast = HealthV5Toast(
            message: "Separated recordings · originals intact",
            undoTitle: "Undo",
            undoAction: .undoCanonicalWorkout(id: id)
        )
    }

    func pickPrimaryRecording(workoutID: String, recordingID: String) {
        guard let index = snapshot.canonicalWorkouts.firstIndex(where: { $0.id == workoutID }) else { return }
        snapshot.canonicalWorkouts[index].pickPrimary(recordingID)
        removeAlerts(forWorkoutID: workoutID)
        emitTriageDecision(for: snapshot.canonicalWorkouts[index], decision: .pair)
    }

    func resolveOfflineConflict(workoutID: String, keepLocal: Bool) {
        guard let index = snapshot.canonicalWorkouts.firstIndex(where: { $0.id == workoutID }) else { return }
        snapshot.canonicalWorkouts[index].resolveConflict(keepLocal: keepLocal)
        removeAlerts(forWorkoutID: workoutID)
        let decision: TriageDecisionKind = snapshot.canonicalWorkouts[index].decision == .separate ? .keepSeparate : .pair
        emitTriageDecision(for: snapshot.canonicalWorkouts[index], decision: decision)
        toast = HealthV5Toast(
            message: "Sync conflict resolved · originals kept",
            undoTitle: "Undo",
            undoAction: .undoCanonicalWorkout(id: workoutID)
        )
    }

    func undoCanonicalWorkout(id: String) {
        guard let index = snapshot.canonicalWorkouts.firstIndex(where: { $0.id == id }) else { return }
        snapshot.canonicalWorkouts[index].undo()
        restoreAlertIfNeeded(for: snapshot.canonicalWorkouts[index])
        let syncedDecision: TriageDecisionKind = switch snapshot.canonicalWorkouts[index].decision {
        case .pending: .undo
        case .separate: .keepSeparate
        case .merged: .pair
        }
        emitTriageDecision(for: snapshot.canonicalWorkouts[index], decision: syncedDecision)
        toast = nil
    }

    /// Applies pulled Vault triage decisions to local canonical workouts and alerts without
    /// emitting `onTriageDecision` (preventing echo loops back to the Vault).
    func applySyncedTriageDecisions(_ decisions: [String: TriageDecisionEntry]) {
        snapshot.syncedTriageDecisions = decisions
        guard !decisions.isEmpty else { return }
        for index in snapshot.canonicalWorkouts.indices {
            guard let match = decisions.values.first(where: { snapshot.canonicalWorkouts[index].matchesTriageEntry($0) }) else {
                continue
            }
            let workoutID = snapshot.canonicalWorkouts[index].id
            switch match.decision {
            case .pair:
                if case .merged = snapshot.canonicalWorkouts[index].decision {
                    // Already merged; preserve chosen primary.
                } else if let primaryID = HealthV5CanonicalWorkout.preferredPrimary(from: snapshot.canonicalWorkouts[index].recordings)?.id {
                    snapshot.canonicalWorkouts[index].applySyncedDecision(.merged(primaryID: primaryID))
                }
                removeAlerts(forWorkoutID: workoutID)
            case .keepSeparate:
                snapshot.canonicalWorkouts[index].applySyncedDecision(.separate)
                removeAlerts(forWorkoutID: workoutID)
            case .undo:
                snapshot.canonicalWorkouts[index].applySyncedDecision(.pending)
                restoreAlertIfNeeded(for: snapshot.canonicalWorkouts[index])
            }
        }
    }

    /// Surfaces an inline (non-modal) training sync / queue error banner in iOS & Duo UI.
    func applyTrainingSyncError(_ message: String?) {
        snapshot.trainingSyncError = message
    }

    func dismissStaleAlert(id: String) {
        snapshot.alerts.removeAll { $0.id == id }
    }

    /// Surfaces open Vault training/triage sync conflicts into the Health review queue and tab badge.
    func applyVaultSyncConflicts(_ conflicts: [VaultConflict]) {
        let open = conflicts.filter { $0.status == "open" && $0.entityType == "triage_decision" }
        snapshot.vaultSyncConflicts = open
        snapshot.alerts.removeAll { alert in
            if case .vaultSyncConflict = alert { return true }
            return false
        }
        for conflict in open {
            snapshot.alerts.append(
                .vaultSyncConflict(
                    id: "vault-conflict-\(conflict.conflictId)",
                    conflictId: conflict.conflictId,
                    title: conflict.displayTitle,
                    acceptedSummary: "\(conflict.acceptedDevice): \(conflict.acceptedLabel)",
                    incomingSummary: "\(conflict.incomingDevice): \(conflict.incomingLabel)"
                )
            )
        }
    }

    @discardableResult
    func resolveVaultSyncConflict(_ conflict: VaultConflict, choice: VaultChoice) async -> Bool {
        guard !vaultConflictActionBusy else { return false }
        vaultConflictActionBusy = true
        defer { vaultConflictActionBusy = false }
        if let handler = onResolveVaultSyncConflict {
            let resolved = await handler(conflict, choice)
            if resolved {
                toast = HealthV5Toast(
                    message: "Sync conflict resolved · vault updated",
                    undoTitle: nil,
                    undoAction: nil
                )
            }
            return resolved
        }
        return false
    }

    /// Marks the paired private replica for authoritative stored-row verification on next refresh.
    /// Strict no-op when the replica is absent or disabled (the default).
    func markPrivateReplicaReconnectPending() {
        guard let replica = privateReplica, replica.enabled else { return }
        replica.markReconnectPending()
    }

    /// Bridges a `PrivateReplica.Status` outcome into the Health review queue without logging
    /// stored training values. `.disabled` is always a no-op.
    func applyReplicaStatus(_ status: PrivateReplica.Status) {
        switch status {
        case .disabled:
            return
        case .deferred:
            replicaStatusNote = "Mac vault is unreachable right now. Try rechecking once reconnected."
        case .current:
            replicaStatusNote = nil
            clearOpenReplicaTriageItems()
        case .needsTriage(let mismatches):
            replicaStatusNote = nil
            replaceOpenReplicaTriageItems(with: mismatches)
        }
    }

    /// Runs a private replica refresh if (and only if) a paired replica is attached and enabled.
    @discardableResult
    func refreshPrivateReplica(recheckStoredRows: Bool = false) async -> PrivateReplica.Status {
        guard let replica = privateReplica, replica.enabled else { return .disabled }
        replicaActionBusy = true
        defer { replicaActionBusy = false }
        let status = await replica.refresh(recheckStoredRows: recheckStoredRows)
        applyReplicaStatus(status)
        return status
    }

    /// Performs an authoritative reconnect recheck (`since_revision = 0`) when enabled.
    @discardableResult
    func recheckPrivateReplicaOnReconnect() async -> PrivateReplica.Status {
        await refreshPrivateReplica(recheckStoredRows: true)
    }

    /// Rechecks stored replica rows against the vault from the triage queue without overwriting
    /// a same-revision mismatch.
    @discardableResult
    func recheckReplicaTriageItem(itemID: String) async -> PrivateReplica.Status {
        guard let replica = privateReplica else {
            replicaStatusNote = "Connect your paired Mac vault to recheck stored replica rows."
            return .disabled
        }
        guard replica.enabled else { return .disabled }
        let status = await refreshPrivateReplica(recheckStoredRows: true)
        if case .current = status {
            toast = HealthV5Toast(message: "Private replica rechecked and current", undoTitle: nil, undoAction: nil)
        }
        return status
    }

    /// Explicit user confirmation from the triage queue that the Mac vault copy is authoritative.
    @discardableResult
    func confirmAuthoritativeVaultForReplica(itemID: String? = nil) async -> PrivateReplica.Status {
        if let replica = privateReplica {
            guard replica.enabled else { return .disabled }
            replicaActionBusy = true
            defer { replicaActionBusy = false }
            let status = await replica.resolveTriageWithVault()
            applyReplicaStatus(status)
            if case .current = status {
                toast = HealthV5Toast(message: "Private replica aligned to Mac vault", undoTitle: nil, undoAction: nil)
            }
            return status
        }

        // Detached state (e.g. preview or externally reconciled status): mark the selected item resolved.
        resolveReplicaTriageItemsInState(matchingID: itemID)
        replicaStatusNote = nil
        toast = HealthV5Toast(message: "Private replica aligned to Mac vault", undoTitle: nil, undoAction: nil)
        return .disabled
    }

    private func replaceOpenReplicaTriageItems(with mismatches: [ReplicaMismatch]) {
        let newItems = mismatches.map {
            HealthV5ReplicaTriageItem(
                key: $0.key,
                revision: $0.revision,
                iCloudCopy: $0.iCloudCopy,
                macVaultCopy: $0.macVaultCopy,
                isResolved: false
            )
        }
        let newIDs = Set(newItems.map(\.id))
        let previouslyResolved = snapshot.replicaTriageItems.filter { $0.isResolved && !newIDs.contains($0.id) }
        snapshot.replicaTriageItems = newItems + previouslyResolved

        snapshot.alerts.removeAll { alert in
            if case .replicaConflict = alert { return true }
            return false
        }
        for item in newItems {
            snapshot.alerts.append(
                .replicaConflict(
                    id: item.id,
                    key: item.key,
                    revision: item.revision,
                    title: item.title,
                    summary: item.summary
                )
            )
        }
    }

    private func clearOpenReplicaTriageItems() {
        resolveReplicaTriageItemsInState(matchingID: nil)
    }

    private func resolveReplicaTriageItemsInState(matchingID: String?) {
        for index in snapshot.replicaTriageItems.indices {
            if matchingID == nil || snapshot.replicaTriageItems[index].id == matchingID {
                snapshot.replicaTriageItems[index].isResolved = true
            }
        }
        snapshot.alerts.removeAll { alert in
            if case .replicaConflict(let id, _, _, _, _) = alert {
                return matchingID == nil || id == matchingID
            }
            return false
        }
    }

    func moveMissedWorkoutToTomorrow() {
        guard var rail = snapshot.railWorkout, rail.isMissed else { return }
        rail.movedToTomorrow = true
        if let tomorrow = rail.tomorrowPlan {
            rail.tomorrowPlan = HealthV5TomorrowPlan(
                dayAbbreviation: tomorrow.dayAbbreviation,
                dayFullName: tomorrow.dayFullName,
                title: rail.title,
                durationMinutes: rail.durationMinutes > 0 ? rail.durationMinutes : nil,
                totalSets: rail.totalSets > 0 ? rail.totalSets : nil,
                openingSummary: tomorrow.openingSummary
            )
        }
        snapshot.railWorkout = rail
        toast = HealthV5Toast(message: "Moved \(rail.title) to tomorrow", undoTitle: nil, undoAction: nil)
    }

    func performToastUndo() {
        guard let action = toast?.undoAction else { return }
        switch action {
        case .undoLighterSwap:
            undoLighterPlanSwap()
        case .undoCanonicalWorkout(let id):
            undoCanonicalWorkout(id: id)
        }
    }

    func dismissToast() {
        toast = nil
    }

    func dismissReminderPrompt() {
        reminderPromptVisible = false
        defaults.set(true, forKey: HealthV5ReminderStorageKeys.handled)
    }

    func enableMorningReminder(using scheduler: MorningNotificationScheduler) async -> Bool {
        let enabled = await scheduler.enableReminder(backupTime: reminderBackupTime)
        reminderEnabled = enabled
        if enabled {
            reminderPromptVisible = false
            defaults.set(true, forKey: HealthV5ReminderStorageKeys.handled)
            defaults.set(true, forKey: HealthV5ReminderStorageKeys.enabled)
            defaults.set(reminderBackupTime.rawValue, forKey: HealthV5ReminderStorageKeys.backupTime)
        } else if scheduler.authorization == .denied {
            reminderPromptVisible = false
            defaults.set(true, forKey: HealthV5ReminderStorageKeys.handled)
        }
        return enabled
    }

    private func removeAlerts(forWorkoutID workoutID: String) {
        snapshot.alerts.removeAll { alert in
            switch alert {
            case .duplicateWorkout(_, let wid, _, _),
                 .offlineConflict(_, let wid, _, _, _):
                return wid == workoutID
            case .replicaConflict, .vaultSyncConflict, .staleSync:
                return false
            }
        }
    }

    private func restoreAlertIfNeeded(for workout: HealthV5CanonicalWorkout) {
        if let conflict = workout.conflict, !conflict.isResolved {
            let alert = HealthV5AlertItem.offlineConflict(
                id: "conflict-\(workout.id)",
                workoutID: workout.id,
                title: workout.title,
                localSummary: conflict.localSummary,
                remoteSummary: conflict.remoteSummary
            )
            if !snapshot.alerts.contains(where: { $0.id == alert.id }) {
                snapshot.alerts.append(alert)
            }
        } else if workout.decision == .pending {
            let alert = HealthV5AlertItem.duplicateWorkout(
                id: "dup-\(workout.id)",
                workoutID: workout.id,
                title: workout.title,
                summary: "\(workout.title) saved twice."
            )
            if !snapshot.alerts.contains(where: { $0.id == alert.id }) {
                snapshot.alerts.append(alert)
            }
        }
    }
}

// MARK: - DEBUG-Only Fixtures & Deterministic Launch Parsing (Stripped in Release)

#if DEBUG
enum HealthV5DebugPreviewMode: String, Sendable {
    case specimen
    case lock
}

enum HealthV5DebugState: String, CaseIterable, Sendable {
    // 8 Core states
    case normal
    case low
    case triage
    case building
    case permission
    case offline
    case empty
    case conflict

    // First Week (Days 1-7 + Night 7 Ready)
    case day1
    case day2
    case day3
    case day4
    case day5
    case day6
    case day7
    case day7Ready = "day7-ready"

    // 5 Edge Days
    case edgeRest = "edge-rest"
    case edgeTwoWorkouts = "edge-two-workouts"
    case edgeMissed = "edge-missed"
    case edgeTravel = "edge-travel"
    case edgeAlerts3 = "edge-alerts3"
}

enum HealthV5DebugRoute: String, CaseIterable, Sendable {
    case overview
    case workoutControls = "workout-controls"
    case postWorkout = "post-workout"
    case evening
    case bedtime
    case readiness
    case sleep
    case vitals
    case load
    case trends
    case triage
}

enum HealthV5DebugLaunch {
    static func argumentValue(after flag: String, in arguments: [String] = ProcessInfo.processInfo.arguments) -> String? {
        guard let index = arguments.firstIndex(of: flag), index + 1 < arguments.count else {
            return nil
        }
        return arguments[index + 1]
    }

    static func shouldSkipSetup(in arguments: [String] = ProcessInfo.processInfo.arguments) -> Bool {
        arguments.contains("-healthv5-skip-setup")
    }

    static func previewMode(in arguments: [String] = ProcessInfo.processInfo.arguments) -> HealthV5DebugPreviewMode? {
        argumentValue(after: "-healthv5-preview", in: arguments).flatMap(HealthV5DebugPreviewMode.init(rawValue:))
    }

    static func initialTab(in arguments: [String] = ProcessInfo.processInfo.arguments) -> HealthV5Tab? {
        argumentValue(after: "-healthv5-tab", in: arguments).flatMap(HealthV5Tab.init(rawValue:))
    }

    static func debugState(in arguments: [String] = ProcessInfo.processInfo.arguments) -> HealthV5DebugState? {
        argumentValue(after: "-healthv5-state", in: arguments).flatMap(HealthV5DebugState.init(rawValue:))
    }

    static func debugRoute(in arguments: [String] = ProcessInfo.processInfo.arguments) -> HealthV5DebugRoute? {
        argumentValue(after: "-healthv5-route", in: arguments).flatMap(HealthV5DebugRoute.init(rawValue:))
    }

    static func reminderPromptOverride(in arguments: [String] = ProcessInfo.processInfo.arguments) -> Bool? {
        switch argumentValue(after: "-healthv5-reminder-prompt", in: arguments) {
        case "show": true
        case "hide": false
        default: nil
        }
    }

    /// Parses `-healthv5-clock YYYY-MM-DDTHH:mm` in local time for deterministic DEBUG clock tests.
    static func debugClockDate(
        in arguments: [String] = ProcessInfo.processInfo.arguments,
        calendar: Calendar = .autoupdatingCurrent
    ) -> Date? {
        guard let raw = argumentValue(after: "-healthv5-clock", in: arguments) else { return nil }
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm"
        return formatter.date(from: raw)
    }

    static func replicaTriageSeeds(in arguments: [String] = ProcessInfo.processInfo.arguments) -> [ReplicaMismatch] {
        guard let raw = argumentValue(after: "-healthv5-replica-triage", in: arguments) else {
            return []
        }
        return raw.split(separator: ";").compactMap { entry in
            let segments = entry.split(separator: "|", maxSplits: 2).map(String.init)
            let parts = segments[0].split(separator: ":", maxSplits: 2)
            guard parts.count == 3,
                  let kind = ReplicaSnapshot.Kind(rawValue: String(parts[0])),
                  !parts[1].isEmpty,
                  let revision = Int64(parts[2]),
                  revision > 0 else {
                return nil
            }
            let iCloudCopy = segments.count > 1 && !segments[1].isEmpty ? segments[1] : "Minutes: 45"
            let macVaultCopy = segments.count > 2 && !segments[2].isEmpty ? segments[2] : "Minutes: 52"
            return ReplicaMismatch(
                key: ReplicaSnapshot.Key(kind: kind, id: String(parts[1])),
                revision: revision,
                iCloudCopy: iCloudCopy,
                macVaultCopy: macVaultCopy
            )
        }
    }

    static func hasAnyHealthV5Arg(in arguments: [String] = ProcessInfo.processInfo.arguments) -> Bool {
        arguments.contains { $0.hasPrefix("-healthv5-") }
    }
}

enum HealthV5DebugFixtures {
    static func snapshot(for state: HealthV5DebugState) -> HealthV5Snapshot {
        switch state {
        case .normal:
            return makeNormalSnapshot()
        case .low:
            return makeLowSnapshot()
        case .triage:
            return makeTriageSnapshot()
        case .building:
            return makeBuildingSnapshot(nights: 5, sleepMinutes: 439, workoutTitle: "Push A", mode: "Normal")
        case .permission:
            return makePermissionSnapshot()
        case .offline:
            return makeOfflineSnapshot()
        case .empty:
            return .empty
        case .conflict:
            return makeConflictSnapshot()
        case .day1:
            return makeBuildingSnapshot(nights: 0, sleepMinutes: nil, workoutTitle: "Push A", mode: "Normal")
        case .day2:
            return makeBuildingSnapshot(nights: 1, sleepMinutes: 432, workoutTitle: "Pull A", mode: "Normal")
        case .day3:
            return makeBuildingSnapshot(nights: 2, sleepMinutes: 408, workoutTitle: "Legs A", mode: "Normal")
        case .day4:
            return makeBuildingSnapshot(nights: 3, sleepMinutes: 455, workoutTitle: "20-min Walk", mode: "Cardio")
        case .day5:
            return makeBuildingSnapshot(nights: 4, sleepMinutes: 482, workoutTitle: "Upper A", mode: "Normal")
        case .day6:
            return makeBuildingSnapshot(nights: 5, sleepMinutes: 439, workoutTitle: "Lower A", mode: "Normal")
        case .day7:
            return makeBuildingSnapshot(nights: 6, sleepMinutes: 464, workoutTitle: "30-min Tempo Run", mode: "Cardio")
        case .day7Ready:
            return makeDay7ReadySnapshot()
        case .edgeRest:
            return makeRestDaySnapshot()
        case .edgeTwoWorkouts:
            return makeTwoWorkoutsSnapshot()
        case .edgeMissed:
            return makeMissedWorkoutSnapshot()
        case .edgeTravel:
            return makeTravelSnapshot()
        case .edgeAlerts3:
            return makeThreeAlertsSnapshot()
        }
    }

    static func trendsRepository(for state: HealthV5DebugState) -> any HealthV5TrendsRepository {
        switch state {
        case .empty, .permission:
            return EmptyHealthV5TrendsRepository()
        case .building, .day1, .day2, .day3, .day4, .day5, .day6, .day7:
            return SyntheticHealthV5TrendsRepository(profile: .building)
        case .low:
            return SyntheticHealthV5TrendsRepository(profile: .low)
        default:
            return SyntheticHealthV5TrendsRepository(profile: .normal)
        }
    }

    private static var defaultTomorrowPull: HealthV5TomorrowPlan {
        HealthV5TomorrowPlan(
            dayAbbreviation: "Thu",
            dayFullName: "Thursday",
            title: "Pull A",
            durationMinutes: 48,
            totalSets: 9,
            openingSummary: "Weighted Pull-Ups 3×6"
        )
    }

    private static var defaultPushRail: HealthV5RailWorkoutSummary {
        HealthV5RailWorkoutSummary(
            timeText: "8:00 AM",
            title: "Push A",
            modeLabel: "Normal",
            durationMinutes: 52,
            totalSets: 9,
            volumeText: "14,520 lb",
            isRestDay: false,
            isMissed: false,
            movedToTomorrow: false,
            secondWorkout: nil,
            tomorrowPlan: defaultTomorrowPull
        )
    }

    private static var defaultSleepSessions: [HealthV5SleepSession] {
        [
            HealthV5SleepSession(
                id: "sleep-watch-1",
                deviceName: "Apple Watch Ultra 3",
                startMinute: 23 * 60 + 4,
                endMinute: 31 * 60 + 2,
                asleepMinutes: 458,
                inBedMinutes: 478,
                deepMinutes: 94,
                coreMinutes: 256,
                remMinutes: 108,
                awakeMinutes: 20,
                hasDetailedStages: true,
                isWatch: true,
                isActiveWatch: true,
                isNap: false,
                windowText: "11:04 PM – 7:02 AM"
            ),
            HealthV5SleepSession(
                id: "sleep-ring-1",
                deviceName: "Fitbit Air",
                startMinute: 23 * 60 + 10,
                endMinute: 31 * 60 + 2,
                asleepMinutes: 446,
                inBedMinutes: 472,
                hasDetailedStages: false,
                isWatch: false,
                isActiveWatch: false,
                isNap: false,
                windowText: "11:10 PM – 7:02 AM"
            ),
            HealthV5SleepSession(
                id: "nap-1",
                deviceName: "Apple Watch Ultra 3",
                startMinute: 14 * 60 + 10,
                endMinute: 14 * 60 + 38,
                asleepMinutes: 28,
                inBedMinutes: 30,
                hasDetailedStages: false,
                isWatch: true,
                isActiveWatch: true,
                isNap: true,
                windowText: "2:10 PM – 2:38 PM"
            )
        ]
    }

    private static var defaultHRVSeries: [HealthV5HRVSeries] {
        [
            HealthV5HRVSeries(
                id: "hrv-watch-sdnn",
                deviceID: "watch-ultra-3",
                deviceName: "Apple Watch Ultra 3",
                method: .sdnn,
                todayMs: 62,
                usualMedianMs: 56,
                usualRangeMs: 50...64,
                isReadinessInput: true
            ),
            HealthV5HRVSeries(
                id: "hrv-fitbit-rmssd",
                deviceID: "fitbit-air",
                deviceName: "Fitbit Air",
                method: .rmssd,
                todayMs: 49,
                usualMedianMs: 46,
                usualRangeMs: 40...52,
                isReadinessInput: false
            )
        ]
    }

    private static var defaultMergedPushWorkout: HealthV5CanonicalWorkout {
        let hfRecording = HealthV5SourceRecording(
            id: "rec-hf-push",
            sourceName: "Hearth Fit",
            windowSummary: "8:02 – 8:54 AM",
            durationSummary: "52 min",
            metricsNote: "9 logged sets · 14,520 lb",
            richness: HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
                isHearthFitWithCompletedSets: true
            )),
            isWatch: false,
            isActiveWatch: false,
            startTimestamp: 1_767_081_720
        )
        let watchRecording = HealthV5SourceRecording(
            id: "rec-watch-push",
            sourceName: "Apple Watch Ultra 3",
            windowSummary: "8:01 – 8:55 AM",
            durationSummary: "54 min",
            metricsNote: "HR series · 312 kcal active",
            richness: HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
                hrSeriesCount: 184,
                activeEnergyKcal: 312
            )),
            isWatch: true,
            isActiveWatch: true,
            startTimestamp: 1_767_081_660
        )
        return HealthV5CanonicalWorkout(
            id: "wk-push-a",
            title: "Push A",
            recordings: [hfRecording, watchRecording],
            decision: .merged(primaryID: hfRecording.id),
            conflict: nil,
            previousDecision: nil
        )
    }

    private static var defaultSources: [HealthV5RecordedSource] {
        [
            HealthV5RecordedSource(id: "src-hf", name: "Hearth Fit", category: "Strength sets", lastSyncedText: "Just now", isStale: false),
            HealthV5RecordedSource(id: "src-watch", name: "Apple Watch Ultra 3", category: "Sleep, HRV (SDNN), RHR, workouts", lastSyncedText: "12m ago", isStale: false),
            HealthV5RecordedSource(id: "src-fitbit", name: "Fitbit Air", category: "HRV (RMSSD), steps", lastSyncedText: "38m ago", isStale: false)
        ]
    }

    private static func makeNormalSnapshot() -> HealthV5Snapshot {
        HealthV5Snapshot(
            connection: .linked,
            statusLabel: "Demo data",
            wakeTimeText: "7:02 AM",
            nowTimeMorningText: "7:45 AM",
            nowTimeEveningText: "9:10 PM",
            isScheduledDayOff: false,
            readiness: HealthV5ReadinessInput(
                finalScore: 82,
                hrvComponentScore: 86,
                rhrComponentScore: 80,
                sleepComponentScore: 79,
                usualRange: 68...84,
                usualMedian: 76,
                recordedNights: 28,
                justReachedBaseline: false,
                missingReasons: [],
                reasonSummary: "Recovery above your usual range · lower resting pulse"
            ),
            sleepSessions: defaultSleepSessions,
            sleepUnavailableReason: nil,
            hrvSeries: defaultHRVSeries,
            rhr: HealthV5RHRReading(
                deviceName: "Apple Watch Ultra 3",
                todayBpm: 51,
                usualMedianBpm: 53,
                usualRangeBpm: 50...56
            ),
            activityLoad: HealthV5ActivityLoad(
                workouts: [
                    HealthV5WorkoutEffortItem(
                        id: "wk-push-a",
                        title: "Push A",
                        category: .lifting,
                        activeMinutes: 52,
                        effortRating: nil,
                        sourceName: "Hearth Fit + Apple Watch Ultra 3",
                        detailSummary: "9 sets · 14,520 lb"
                    )
                ],
                steps: 8_420,
                sevenDayAverage: 84.0
            ),
            canonicalWorkouts: [defaultMergedPushWorkout],
            alerts: [],
            recordedSources: defaultSources,
            travelNotice: nil,
            lighterSwap: HealthV5LighterSwapState(isTodayAutoGeneratedUnstartedPlan: true),
            bedtime: HealthV5BedtimeSummary(
                targetTimeText: "11:02 pm",
                wakeTimeText: "7:02 AM",
                sleepGoal: HealthV5SleepGoal(minutes: 480),
                unavailableReason: nil
            ),
            railWorkout: defaultPushRail
        )
    }

    private static func makeLowSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.readiness = HealthV5ReadinessInput(
            finalScore: 41,
            hrvComponentScore: 34,
            rhrComponentScore: 42,
            sleepComponentScore: 49,
            usualRange: 68...84,
            usualMedian: 76,
            recordedNights: 28,
            reasonSummary: "Shorter sleep and elevated resting pulse"
        )
        snap.hrvSeries = [
            HealthV5HRVSeries(id: "hrv-watch-sdnn", deviceID: "watch-ultra-3", deviceName: "Apple Watch Ultra 3", method: .sdnn, todayMs: 39, usualMedianMs: 56, usualRangeMs: 50...64, isReadinessInput: true),
            HealthV5HRVSeries(id: "hrv-fitbit-rmssd", deviceID: "fitbit-air", deviceName: "Fitbit Air", method: .rmssd, todayMs: 34, usualMedianMs: 46, usualRangeMs: 40...52, isReadinessInput: false)
        ]
        snap.rhr = HealthV5RHRReading(deviceName: "Apple Watch Ultra 3", todayBpm: 61, usualMedianBpm: 53, usualRangeBpm: 50...56)
        snap.lighterSwap = HealthV5LighterSwapState(isTodayAutoGeneratedUnstartedPlan: true)
        return snap
    }

    private static func makeDuplicateCyclingWorkout() -> HealthV5CanonicalWorkout {
        let peloton = HealthV5SourceRecording(
            id: "rec-peloton-1",
            sourceName: "Peloton",
            windowSummary: "7:12 – 7:42 AM",
            durationSummary: "30 min",
            metricsNote: "Distance 14.2 km · 342 kcal active",
            richness: HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
                hrSeriesCount: 180,
                distanceMeters: 14_200,
                activeEnergyKcal: 342
            )),
            isWatch: false,
            isActiveWatch: false,
            startTimestamp: 1_767_078_720
        )
        let watch = HealthV5SourceRecording(
            id: "rec-watch-cycle",
            sourceName: "Apple Watch Ultra 3",
            windowSummary: "7:30 – 7:58 AM",
            durationSummary: "28 min",
            metricsNote: "HR series · 298 kcal active",
            richness: HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
                hrSeriesCount: 165,
                activeEnergyKcal: 298
            )),
            isWatch: true,
            isActiveWatch: true,
            startTimestamp: 1_767_079_800
        )
        return HealthV5CanonicalWorkout(
            id: "wk-indoor-cycling",
            title: "Indoor Cycling",
            recordings: [peloton, watch],
            decision: .pending,
            conflict: nil,
            previousDecision: nil
        )
    }

    private static func makeConflictWorkout() -> HealthV5CanonicalWorkout {
        let recA = HealthV5SourceRecording(
            id: "rec-conflict-peloton",
            sourceName: "Peloton",
            windowSummary: "5:40 – 6:10 PM",
            durationSummary: "30 min",
            metricsNote: "Distance 13.8 km · HR series · 325 kcal active",
            richness: HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
                hrSeriesCount: 170,
                distanceMeters: 13_800,
                activeEnergyKcal: 325
            )),
            isWatch: false,
            isActiveWatch: false,
            startTimestamp: 1_767_116_400
        )
        let recB = HealthV5SourceRecording(
            id: "rec-conflict-watch",
            sourceName: "Apple Watch Ultra 3",
            windowSummary: "5:42 – 6:11 PM",
            durationSummary: "29 min",
            metricsNote: "HR series · 310 kcal active",
            richness: HealthV5RichnessBreakdown.compute(from: HealthV5RichnessInputs(
                hrSeriesCount: 160,
                activeEnergyKcal: 310
            )),
            isWatch: true,
            isActiveWatch: true,
            startTimestamp: 1_767_116_520
        )
        return HealthV5CanonicalWorkout(
            id: "wk-conflict-ride",
            title: "Evening Ride",
            recordings: [recA, recB],
            decision: .pending,
            conflict: HealthV5OfflineConflict(
                localDeviceName: "iPhone",
                localChoiceLabel: "Merge",
                localDecision: .merged(primaryID: recA.id),
                remoteDeviceName: "Pixel",
                remoteChoiceLabel: "Keep separate",
                remoteDecision: .separate,
                isResolved: false
            ),
            previousDecision: nil
        )
    }

    private static func makeTriageSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        let dup = makeDuplicateCyclingWorkout()
        snap.canonicalWorkouts.append(dup)
        snap.alerts = [
            .duplicateWorkout(
                id: "dup-\(dup.id)",
                workoutID: dup.id,
                title: "Indoor Cycling",
                summary: "Peloton (7:12–7:42 AM) overlaps Apple Watch (7:30–7:58 AM)."
            )
        ]
        return snap
    }

    private static func makeConflictSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        let conflictWk = makeConflictWorkout()
        snap.canonicalWorkouts.append(conflictWk)
        snap.alerts = [
            .offlineConflict(
                id: "conflict-\(conflictWk.id)",
                workoutID: conflictWk.id,
                title: conflictWk.title,
                localSummary: "iPhone chose Merge",
                remoteSummary: "Pixel chose Keep separate"
            )
        ]
        return snap
    }

    private static func makeBuildingSnapshot(
        nights: Int,
        sleepMinutes: Int?,
        workoutTitle: String,
        mode: String
    ) -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        let remaining = max(1, 7 - nights)
        let subtitle = remaining == 1 ? "Baseline in 1 night" : "Baseline in \(remaining) nights"
        snap.readiness = HealthV5ReadinessInput(
            finalScore: nil,
            usualRange: nil,
            usualMedian: nil,
            recordedNights: nights,
            justReachedBaseline: false,
            missingReasons: [],
            reasonSummary: subtitle
        )
        if let sleepMinutes {
            snap.sleepSessions = [
                HealthV5SleepSession(
                    id: "sleep-fw-\(nights)",
                    deviceName: "Apple Watch Ultra 3",
                    startMinute: 23 * 60 + 15,
                    endMinute: 23 * 60 + 15 + sleepMinutes + 18,
                    asleepMinutes: sleepMinutes,
                    inBedMinutes: sleepMinutes + 18,
                    deepMinutes: Int(Double(sleepMinutes) * 0.2),
                    coreMinutes: Int(Double(sleepMinutes) * 0.58),
                    remMinutes: Int(Double(sleepMinutes) * 0.22),
                    awakeMinutes: 18,
                    hasDetailedStages: true,
                    isWatch: true,
                    isActiveWatch: true,
                    isNap: false,
                    windowText: "11:15 PM – 7:02 AM"
                )
            ]
            snap.sleepUnavailableReason = nil
        } else {
            snap.sleepSessions = []
            snap.activityLoad = .empty
            snap.canonicalWorkouts = []
            snap.sleepUnavailableReason = HealthV5Copy.waitingForFirstNight
            snap.wakeTimeText = nil
        }
        snap.hrvSeries = []
        snap.rhr = HealthV5RHRReading(unavailableReason: "Collecting overnight baseline")
        snap.railWorkout?.title = workoutTitle
        snap.railWorkout?.modeLabel = mode
        return snap
    }

    private static func makeDay7ReadySnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.readiness = HealthV5ReadinessInput(
            finalScore: 68,
            hrvComponentScore: 66,
            rhrComponentScore: 70,
            sleepComponentScore: 69,
            usualRange: 62...78,
            usualMedian: 70,
            recordedNights: 7,
            justReachedBaseline: true,
            missingReasons: [],
            reasonSummary: "Baseline ready"
        )
        snap.sleepSessions = [
            HealthV5SleepSession(
                id: "sleep-day7-ready",
                deviceName: "Apple Watch Ultra 3",
                startMinute: 23 * 60 + 20,
                endMinute: 31 * 60 + 2,
                asleepMinutes: 448,
                inBedMinutes: 462,
                deepMinutes: 90,
                coreMinutes: 256,
                remMinutes: 102,
                awakeMinutes: 14,
                hasDetailedStages: true,
                isWatch: true,
                isActiveWatch: true,
                isNap: false,
                windowText: "11:20 PM – 7:02 AM"
            )
        ]
        snap.railWorkout?.title = "30-min Tempo Run"
        snap.railWorkout?.modeLabel = "Cardio"
        snap.railWorkout?.durationMinutes = 30
        snap.railWorkout?.totalSets = 0
        snap.railWorkout?.volumeText = "5.2 km"
        return snap
    }

    private static func makePermissionSnapshot() -> HealthV5Snapshot {
        var snap = HealthV5Snapshot.empty
        snap.connection = .permissionMissing
        snap.statusLabel = "Health access needed"
        snap.readiness = HealthV5ReadinessInput(
            finalScore: nil,
            recordedNights: 0,
            missingReasons: [.sleep, .hrv, .restingHeartRate],
            reasonSummary: "Waiting for all 3 readings"
        )
        snap.sleepUnavailableReason = "Turn on sleep access to record overnight sleep"
        snap.bedtime = HealthV5BedtimeSummary(
            targetTimeText: nil,
            wakeTimeText: nil,
            sleepGoal: HealthV5SleepGoal(),
            unavailableReason: "Turn on sleep access to calculate bedtime"
        )
        snap.railWorkout = defaultPushRail
        return snap
    }

    private static func makeOfflineSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.connection = .offline
        snap.statusLabel = "Saved 3h ago"
        return snap
    }

    private static func makeRestDaySnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.isScheduledDayOff = true
        snap.canonicalWorkouts = []
        snap.activityLoad = HealthV5ActivityLoad(workouts: [
            HealthV5WorkoutEffortItem(id: "rest-walk", title: "Walking", category: .cardio,
                activeMinutes: 32, effortRating: 2, sourceName: "Health Connect", detailSummary: "2.6 km · 98 bpm")
        ], steps: 3_900)
        snap.railWorkout = HealthV5RailWorkoutSummary(
            timeText: "Day Off",
            title: "Rest Day",
            modeLabel: "Active recovery",
            durationMinutes: 0,
            totalSets: 0,
            volumeText: "Active recovery",
            isRestDay: true,
            isMissed: false,
            movedToTomorrow: false,
            secondWorkout: nil,
            tomorrowPlan: HealthV5TomorrowPlan(
                dayAbbreviation: "Thu",
                dayFullName: "Thursday",
                title: "Push A",
                durationMinutes: 52,
                totalSets: 9,
                openingSummary: "Barbell Bench Press 3×6"
            )
        )
        return snap
    }

    private static func makeTwoWorkoutsSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.railWorkout?.secondWorkout = HealthV5SecondWorkout(
            timeText: "5:30 PM",
            title: "Evening Tempo Run",
            durationMinutes: 30,
            distanceText: "5.2 km"
        )
        snap.activityLoad = HealthV5ActivityLoad(
            workouts: [
                HealthV5WorkoutEffortItem(
                    id: "wk-push-a",
                    title: "Push A",
                    category: .lifting,
                    activeMinutes: 52,
                    effortRating: nil,
                    sourceName: "Hearth Fit",
                    detailSummary: "9 sets · 14,520 lb"
                ),
                HealthV5WorkoutEffortItem(
                    id: "wk-tempo-run",
                    title: "Evening Tempo Run",
                    category: .cardio,
                    activeMinutes: 30,
                    effortRating: 5,
                    sourceName: "Apple Watch Ultra 3",
                    detailSummary: "30 min · 5.2 km"
                )
            ],
            steps: 9_400,
            sevenDayAverage: 84.0
        )
        return snap
    }

    private static func makeMissedWorkoutSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.railWorkout?.isMissed = true
        return snap
    }

    private static func makeTravelSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        snap.travelNotice = HealthV5TravelNotice(offsetText: "+7h", cityName: "London")
        snap.readiness = HealthV5ReadinessInput(
            finalScore: 82,
            hrvComponentScore: 86,
            rhrComponentScore: 80,
            sleepComponentScore: 79,
            usualRange: 68...84,
            usualMedian: 76,
            recordedNights: 28,
            reasonSummary: "Adjusted to local clock"
        )
        return snap
    }

    private static func makeThreeAlertsSnapshot() -> HealthV5Snapshot {
        var snap = makeNormalSnapshot()
        let dup = makeDuplicateCyclingWorkout()
        let conflict = makeConflictWorkout()
        snap.canonicalWorkouts.append(contentsOf: [dup, conflict])
        snap.alerts = [
            .duplicateWorkout(
                id: "dup-\(dup.id)",
                workoutID: dup.id,
                title: "Duplicate Peloton ride",
                summary: "Peloton (7:12–7:42 AM) overlaps Apple Watch (7:30–7:58 AM)."
            ),
            .offlineConflict(
                id: "conflict-\(conflict.id)",
                workoutID: conflict.id,
                title: "Possible duplicate workout",
                localSummary: "iPhone chose Merge",
                remoteSummary: "Pixel chose Keep separate"
            ),
            .staleSync(
                id: "stale-fitbit",
                sourceName: "Fitbit Air",
                summary: "Fitbit Air last synced 2 days ago."
            )
        ]
        return snap
    }
}

extension HealthV5Store {
    func applyDebugLaunch(_ arguments: [String] = ProcessInfo.processInfo.arguments) {
        guard HealthV5DebugLaunch.hasAnyHealthV5Arg(in: arguments) else { return }

        if let state = HealthV5DebugLaunch.debugState(in: arguments) {
            snapshot = HealthV5DebugFixtures.snapshot(for: state)
            readinessDay = currentDayKey()
            trendsRepository = HealthV5DebugFixtures.trendsRepository(for: state)
            trendsLoadState = snapshot.connection == .notLinked ? .unpaired : .idle
            usesDebugFixture = true
            usesDayRailOnToday = true
            usesPinnedFixtureClock = true
            pinnedDateText = "Wednesday, Dec 30"
            dayMode = .morning
            wakeCardExpandedInEvening = false
        } else if HealthV5DebugLaunch.debugRoute(in: arguments) != nil
            || HealthV5DebugLaunch.reminderPromptOverride(in: arguments) != nil {
            usesDayRailOnToday = true
        }

        if let i = arguments.firstIndex(of: "-sleep-fixture"), arguments.indices.contains(i + 1) {
            sleepHistory = SleepFixture.history(now: currentDate, calendar: calendar,
                goal: snapshot.bedtime.sleepGoal.minutes, scenario: arguments[i + 1])
        }

        if let reminderOverride = HealthV5DebugLaunch.reminderPromptOverride(in: arguments) {
            reminderPromptVisible = reminderOverride
            if reminderOverride {
                reminderEnabled = false
            }
        } else if HealthV5DebugLaunch.debugState(in: arguments) != nil {
            // Deterministic debug fixture launches default to prompt hidden unless
            // explicitly requested with -healthv5-reminder-prompt show.
            reminderPromptVisible = false
        }

        if let tab = HealthV5DebugLaunch.initialTab(in: arguments) {
            requestedTab = tab
        }

        let replicaSeeds = HealthV5DebugLaunch.replicaTriageSeeds(in: arguments)
        if !replicaSeeds.isEmpty {
            applyReplicaStatus(.needsTriage(replicaSeeds))
        }

        if let route = HealthV5DebugLaunch.debugRoute(in: arguments) {
            switch route {
            case .overview:
                break
            case .workoutControls:
                workoutExpandedOnRail = true
            case .postWorkout:
                showingPostWorkoutSummary = true
            case .evening:
                usesPinnedFixtureClock = true
                dayMode = .evening
                wakeCardExpandedInEvening = false
            case .bedtime:
                usesPinnedFixtureClock = true
                dayMode = .evening
                wakeCardExpandedInEvening = false
                showingBedtimeSheet = true
            case .readiness:
                activeHealthDetail = .readiness
            case .sleep:
                sleepDestination = SleepDestination(origin: "Health")
            case .vitals:
                activeHealthDetail = .vitals
            case .load:
                activeHealthDetail = .activityLoad
            case .trends:
                activeHealthDetail = .trends
            case .triage:
                activeHealthDetail = .triage
            }
        }
    }
}
#endif
