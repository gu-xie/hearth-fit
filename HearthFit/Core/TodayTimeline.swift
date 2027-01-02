import Foundation

/// Single tunable configuration for Today's three-ring scorecard and notable activity blocks (#91).
enum TodayScorecardConfig {
    /// Minimum duration (seconds) for an unlogged activity block to appear in Today's timeline.
    static let notableActivityBlockMinSeconds: Double = 600.0
    /// Minimum step count for an unlogged activity block to appear in Today's timeline.
    static let notableActivityBlockMinSteps: Int = 1_000
    /// Default sleep goal in minutes (8 hours) when none is configured.
    static let defaultSleepGoalMinutes: Int = 480

    /// §11 readiness weights: 0.4 HRV + 0.3 RHR + 0.3 sleep.
    static let hrvWeight: Double = 0.4
    static let rhrWeight: Double = 0.3
    static let sleepWeight: Double = 0.3

    /// Derives today's strain target from today's recovery score (0–100).
    /// Tunable in one place; falls back to `baselineAverageLoad` or 60.0 when recovery is unavailable.
    static func strainTarget(forRecovery recovery: Int?, baselineAverageLoad: Double? = nil) -> Double {
        guard let recovery else {
            if let base = baselineAverageLoad, base.isFinite, base > 0 { return base }
            return 60.0
        }
        switch recovery {
        case 80...100: return 85.0
        case 65..<80: return 70.0
        case 40..<65: return 50.0
        default: return 30.0
        }
    }
}

/// Last night's sleep summary attributed to the morning's local calendar day.
struct TodaySleepSummary: Equatable, Sendable {
    let id: String
    let startedAt: Date
    let endedAt: Date
    let asleepMinutes: Int
    let source: String
    let rawSource: String?

    init(
        id: String,
        startedAt: Date,
        endedAt: Date,
        asleepMinutes: Int,
        source: String,
        rawSource: String? = nil
    ) {
        self.id = id
        self.startedAt = startedAt
        self.endedAt = endedAt
        self.asleepMinutes = asleepMinutes
        self.source = source
        self.rawSource = rawSource
    }
}

/// Notable non-workout activity block (e.g., an unlogged brisk walk or step burst).
struct TodayActivityBlock: Equatable, Sendable {
    let id: String
    let title: String
    let startedAt: Date
    let endedAt: Date
    let steps: Int?
    let effort: Int?
    let source: String?

    init(
        id: String,
        title: String,
        startedAt: Date,
        endedAt: Date,
        steps: Int? = nil,
        effort: Int? = nil,
        source: String? = nil
    ) {
        self.id = id
        self.title = title
        self.startedAt = startedAt
        self.endedAt = endedAt
        self.steps = steps
        self.effort = effort
        self.source = source
    }

    var durationSeconds: Double {
        max(0.0, endedAt.timeIntervalSince(startedAt))
    }
}

/// §11 readiness component inputs for Today's Recovery ring.
struct TodayReadinessInput: Equatable, Sendable {
    /// Component scores in 0...100 from the canonical vault or local fixture.
    var hrvScore: Double?
    var restingHeartRateScore: Double?
    var sleepScore: Double?
    /// Optional authoritative final score from Vault (still validated against missing reasons).
    var canonicalFinalScore: Double?
    /// Number of baseline nights available (nil skips the baseline gate when pre-validated).
    var baselineNights: Int?
    /// Explicit missing reasons from Vault or platform sync.
    var missingReasons: [String] = []
    /// Optional 7-day average load used as fallback strain target when recovery is missing.
    var baselineAverageLoad: Double?

    init(
        hrvScore: Double? = nil,
        restingHeartRateScore: Double? = nil,
        sleepScore: Double? = nil,
        canonicalFinalScore: Double? = nil,
        baselineNights: Int? = nil,
        missingReasons: [String] = [],
        baselineAverageLoad: Double? = nil
    ) {
        self.hrvScore = hrvScore
        self.restingHeartRateScore = restingHeartRateScore
        self.sleepScore = sleepScore
        self.canonicalFinalScore = canonicalFinalScore
        self.baselineNights = baselineNights
        self.missingReasons = missingReasons
        self.baselineAverageLoad = baselineAverageLoad
    }
}

/// Live ring state: either an available reading against its target, or an explicit missing cause (never 0).
enum TodayRingState: Equatable, Sendable {
    case available(value: Double, target: Double, progress: Double, displayValue: String, subtitle: String)
    case missing(cause: String)

    var numericValue: Double? {
        if case .available(let value, _, _, _, _) = self { return value }
        return nil
    }

    var missingCause: String? {
        if case .missing(let cause) = self { return cause }
        return nil
    }
}

/// Three-ring scorecard for Today (#91): Recovery, Strain, and Sleep.
struct TodayScorecard: Equatable, Sendable {
    let recovery: TodayRingState
    let strain: TodayRingState
    let sleep: TodayRingState
    /// Exact unrounded accumulated §11 strain for today (workouts + sessions + activity blocks + steps/1000).
    let accumulatedStrain: Double?
    let strainTarget: Double
}

struct TimelineWalk: Equatable, Sendable {
    let minutes: Int?
    let metrics: String

    init(minutes: Int?, metrics: String) {
        self.minutes = minutes
        self.metrics = metrics
    }

    init?(_ workout: HealthWorkout, unit: DistanceUnit) {
        guard workout.isDayWalk else { return nil }
        minutes = max(1, Int((workout.duration / 60).rounded()))
        var parts: [String] = []
        if let meters = workout.distanceMeters, meters.isFinite, meters > 0 {
            parts.append(String(format: "%.1f %@", meters / unit.metersPerUnit, unit.shortLabel))
        }
        if let hr = workout.averageHeartRate, hr.isFinite, hr > 0 {
            parts.append("\(Int(hr.rounded())) bpm")
        }
        metrics = parts.joined(separator: " · ")
    }
}

/// One chronological completed item above "now" in Today's timeline.
struct TodayTimelineItem: Equatable, Identifiable, Sendable {
    enum Kind: String, Equatable, Sendable {
        case sleep
        case hearthFitSession
        case importedWorkout
        case activityBlock
    }

    let id: String
    let time: Date
    let endTime: Date?
    let kind: Kind
    let title: String
    let sourceName: String
    let keyMetric: String
    let strainContribution: Double
    let sessionId: UUID?
    let importedWorkoutId: UUID?
    var importedActivity: WeekActivity? = nil
    var walk: TimelineWalk? = nil
}

/// Complete Today data-layer snapshot: scorecard rings + time-ordered completed items.
struct TodayTimelineSnapshot: Equatable, Sendable {
    let dayStart: Date
    let dayEnd: Date
    let now: Date
    let scorecard: TodayScorecard
    let pastItems: [TodayTimelineItem]
    let stepsToday: Int?
}

/// Pure, deterministic builder for Today's timeline and §11 three-ring scorecard (#91).
enum TodayTimelineBuilder {
    static func build(
        now: Date = .now,
        sessions: [TrainingSession] = [],
        importedWorkouts: [HealthWorkout] = [],
        sleepSessions: [TodaySleepSummary] = [],
        activityBlocks: [TodayActivityBlock] = [],
        stepsToday: Int? = nil,
        readiness: TodayReadinessInput? = nil,
        sleepGoalMinutes: Int = TodayScorecardConfig.defaultSleepGoalMinutes,
        unit: DistanceUnit = .miles,
        maxHeartRate: ResolvedMaxHeartRate = .resolve(),
        calendar: Calendar = .current
    ) -> TodayTimelineSnapshot {
        let dayStart = calendar.startOfDay(for: now)
        let dayEnd = calendar.date(byAdding: .day, value: 1, to: dayStart) ?? dayStart.addingTimeInterval(86_400)
        let validGoal = (360...600).contains(sleepGoalMinutes) ? sleepGoalMinutes : TodayScorecardConfig.defaultSleepGoalMinutes

        // 1. Last night's sleep belongs to today when its wake time (endedAt) falls in [dayStart, dayEnd).
        //    Pick the main sleep (longest asleepMinutes) as the first item of Today's timeline.
        let todaysSleep = sleepSessions
            .filter { $0.asleepMinutes > 0 && $0.endedAt >= dayStart && $0.endedAt < dayEnd }
            .max { lhs, rhs in
                if lhs.asleepMinutes != rhs.asleepMinutes { return lhs.asleepMinutes < rhs.asleepMinutes }
                return lhs.endedAt < rhs.endedAt
            }

        // 2. Deduplicate paired local strength sessions & imported workouts via HealthMatches.
        let visibleImports = HealthWorkout.visible(importedWorkouts, at: max(now, dayEnd))
        let matches = HealthMatches(sessions: sessions, imports: visibleImports)

        let todaysSessions = sessions.filter { session in
            guard !session.completed.isEmpty else { return false }
            let anchor = matches.linked[session.id]?.startedAt ?? session.finishedAt ?? session.startedAt
            return anchor >= dayStart && anchor < dayEnd
        }

        let todaysImports = matches.standalone.filter { workout in
            workout.startedAt >= dayStart && workout.startedAt < dayEnd
        }

        let todaysBlocks = activityBlocks.filter { block in
            let isNotable = block.durationSeconds >= TodayScorecardConfig.notableActivityBlockMinSeconds
                || (block.steps ?? 0) >= TodayScorecardConfig.notableActivityBlockMinSteps
            return isNotable && block.startedAt >= dayStart && block.startedAt < dayEnd
        }

        // 3. Build timeline items & accumulate §11 strain.
        var daytimeItems: [TodayTimelineItem] = []
        var totalStrain = 0.0
        var hasStrainSignal = false

        for session in todaysSessions {
            let rating = WorkoutAutoRater.rate(session: session)
            let strain = matches.linked[session.id]?.canonicalStrain ?? rating.strainContribution
            totalStrain += strain
            hasStrainSignal = true

            daytimeItems.append(TodayTimelineItem(
                id: "session:\(session.id.uuidString)",
                time: session.startedAt,
                endTime: session.finishedAt,
                kind: .hearthFitSession,
                title: session.plan.split.rawValue,
                sourceName: matches.linked[session.id]?.canonicalID == nil ? "Hearth Fit" : matches.linked[session.id]?.source ?? "Hearth Fit",
                keyMetric: formatSessionKeyMetric(session),
                strainContribution: strain,
                sessionId: session.id,
                importedWorkoutId: matches.linked[session.id]?.id
            ))
        }

        for workout in todaysImports {
            let rating = workout.autoRating ?? WorkoutAutoRater.rate(workout: workout, maxHeartRate: maxHeartRate)
            let strain = workout.canonicalStrain ?? rating.strainContribution
            totalStrain += strain
            hasStrainSignal = true

            let sourceName = workout.canonicalID != nil ? workout.source : WorkoutSourceName.resolve(
                identifier: workout.rawSource ?? workout.source,
                hkSourceName: workout.rawSource != nil ? workout.source : nil
            )
            daytimeItems.append(TodayTimelineItem(
                id: "import:\(workout.id.uuidString)",
                time: workout.startedAt,
                endTime: workout.endedAt,
                kind: .importedWorkout,
                title: workout.title,
                sourceName: sourceName,
                keyMetric: formatImportedKeyMetric(workout, unit: unit),
                strainContribution: strain,
                sessionId: nil,
                importedWorkoutId: workout.id,
                importedActivity: WeekActivity(workout: workout),
                walk: TimelineWalk(workout, unit: unit)
            ))
        }

        for block in todaysBlocks {
            let effort = min(10, max(1, block.effort ?? 3))
            let strain = WorkoutAutoRater.strainContribution(durationSeconds: block.durationSeconds, effort: effort)
            totalStrain += strain
            hasStrainSignal = true

            let sourceName = block.source.map { WorkoutSourceName.resolve(identifier: $0) } ?? "Activity"
            daytimeItems.append(TodayTimelineItem(
                id: "block:\(block.id)",
                time: block.startedAt,
                endTime: block.endedAt,
                kind: .activityBlock,
                title: block.title,
                sourceName: sourceName,
                keyMetric: formatActivityBlockKeyMetric(block),
                strainContribution: strain,
                sessionId: nil,
                importedWorkoutId: nil
            ))
        }

        // Steps add steps / 1000.0 to §11 strain.
        if let steps = stepsToday, steps >= 0 {
            totalStrain += Double(steps) / 1000.0
            hasStrainSignal = true
        }

        // Sort daytime items chronologically; last night's sleep is always the first item.
        daytimeItems.sort { lhs, rhs in
            if lhs.time != rhs.time { return lhs.time < rhs.time }
            return lhs.id < rhs.id
        }

        var pastItems: [TodayTimelineItem] = []
        if let sleep = todaysSleep {
            let sourceName = WorkoutSourceName.resolve(
                identifier: sleep.rawSource ?? sleep.source,
                hkSourceName: sleep.rawSource != nil ? sleep.source : nil
            )
            pastItems.append(TodayTimelineItem(
                id: "sleep:\(sleep.id)",
                time: sleep.startedAt,
                endTime: sleep.endedAt,
                kind: .sleep,
                title: "Sleep",
                sourceName: sourceName,
                keyMetric: formatSleepDuration(sleep.asleepMinutes),
                strainContribution: 0.0,
                sessionId: nil,
                importedWorkoutId: nil
            ))
        }
        pastItems.append(contentsOf: daytimeItems)

        // 4. Compute three §11 scorecard rings (missing input -> .missing(cause:), never 0).
        let recoveryRing = buildRecoveryRing(readiness: readiness, hasSleep: todaysSleep != nil)
        let recoveryScoreInt = recoveryRing.numericValue.map { Int($0.rounded()) }
        let strainTarget = TodayScorecardConfig.strainTarget(
            forRecovery: recoveryScoreInt,
            baselineAverageLoad: readiness?.baselineAverageLoad
        )
        let strainRing: TodayRingState = if hasStrainSignal {
            .available(
                value: totalStrain,
                target: strainTarget,
                progress: min(1.0, max(0.0, totalStrain / max(1.0, strainTarget))),
                displayValue: String(format: "%.1f", totalStrain),
                subtitle: "Target \(Int(strainTarget.rounded()))"
            )
        } else {
            .missing(cause: "No activity recorded yet today")
        }

        let sleepRing: TodayRingState = if let sleep = todaysSleep {
            .available(
                value: Double(sleep.asleepMinutes),
                target: Double(validGoal),
                progress: min(1.0, max(0.0, Double(sleep.asleepMinutes) / Double(validGoal))),
                displayValue: formatSleepDuration(sleep.asleepMinutes),
                subtitle: "Goal \(formatSleepDuration(validGoal))"
            )
        } else {
            .missing(cause: "Missing last night's sleep")
        }

        let scorecard = TodayScorecard(
            recovery: recoveryRing,
            strain: strainRing,
            sleep: sleepRing,
            accumulatedStrain: hasStrainSignal ? totalStrain : nil,
            strainTarget: strainTarget
        )

        return TodayTimelineSnapshot(
            dayStart: dayStart,
            dayEnd: dayEnd,
            now: now,
            scorecard: scorecard,
            pastItems: pastItems,
            stepsToday: stepsToday
        )
    }

    // MARK: - Ring & Formatting Helpers

    private static func buildRecoveryRing(
        readiness: TodayReadinessInput?,
        hasSleep: Bool
    ) -> TodayRingState {
        guard let input = readiness else {
            return .missing(cause: hasSleep ? "Missing HRV and resting heart rate" : "Missing sleep, HRV, and resting heart rate")
        }
        if !input.missingReasons.isEmpty {
            return .missing(cause: input.missingReasons.joined(separator: " · "))
        }
        if let nights = input.baselineNights, nights < 7 {
            return .missing(cause: "Not enough baseline data (\(nights)/7 nights)")
        }
        guard let hrv = input.hrvScore, hrv.isFinite, (0.0...100.0).contains(hrv) else {
            return .missing(cause: "Missing HRV")
        }
        guard let rhr = input.restingHeartRateScore, rhr.isFinite, (0.0...100.0).contains(rhr) else {
            return .missing(cause: "Missing resting heart rate")
        }
        guard let sleep = input.sleepScore, sleep.isFinite, (0.0...100.0).contains(sleep) else {
            return .missing(cause: "Missing sleep")
        }

        // §11 readiness formula: 0.4 HRV + 0.3 RHR + 0.3 sleep (clamped 0...100).
        let computed = TodayScorecardConfig.hrvWeight * hrv
            + TodayScorecardConfig.rhrWeight * rhr
            + TodayScorecardConfig.sleepWeight * sleep
        let score = min(100.0, max(0.0, input.canonicalFinalScore ?? computed))
        let rounded = Int(score.rounded())
        return .available(
            value: Double(rounded),
            target: 100.0,
            progress: Double(rounded) / 100.0,
            displayValue: "\(rounded)",
            subtitle: "Recovery"
        )
    }

    private static func formatSleepDuration(_ minutes: Int) -> String {
        let clamped = max(0, minutes)
        let h = clamped / 60
        let m = clamped % 60
        if h == 0 { return "\(m)m" }
        return m == 0 ? "\(h)h" : "\(h)h \(m)m"
    }

    private static func formatDurationMinutes(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 60 else { return "<1 min" }
        let mins = Int(seconds / 60.0)
        if mins < 60 { return "\(mins) min" }
        return mins % 60 == 0 ? "\(mins / 60) hr" : "\(mins / 60)h \(mins % 60)m"
    }

    private static func formatSessionKeyMetric(_ session: TrainingSession) -> String {
        let workSets = session.workingSets
        let setCount = workSets.isEmpty ? session.completed.count : workSets.count
        let setLabel = "\(setCount) \(setCount == 1 ? "set" : "sets")"
        let volume = workSets.reduce(0.0) { total, set in
            let factor = set.exercise.perHand ? 2.0 : 1.0
            return total + set.actual.load * Double(set.actual.reps) * factor
        }
        var parts = [setLabel]
        if volume > 0 {
            parts.append("\(Int(volume.rounded())) \(session.plan.gym.unit.rawValue)")
        }
        parts.append(formatDurationMinutes(session.elapsed))
        return parts.joined(separator: " · ")
    }

    private static func formatImportedKeyMetric(_ workout: HealthWorkout, unit: DistanceUnit) -> String {
        var parts: [String] = []
        if let meters = workout.distanceMeters, meters.isFinite, meters > 0 {
            let converted = meters / unit.metersPerUnit
            parts.append(String(format: "%.2f %@", converted, unit.shortLabel))
        }
        parts.append(formatDurationMinutes(workout.duration))
        return parts.joined(separator: " · ")
    }

    private static func formatActivityBlockKeyMetric(_ block: TodayActivityBlock) -> String {
        var parts = [formatDurationMinutes(block.durationSeconds)]
        if let steps = block.steps, steps > 0 {
            parts.append("\(steps) steps")
        }
        return parts.joined(separator: " · ")
    }
}
