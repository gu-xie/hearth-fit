import Foundation

/// Pure, platform-agnostic UI presentation logic for the Today Timeline + Three-Ring Scorecard (#91).
/// Keeps collapse physics, exact strain reconciliation, latest-completed-reading resolution,
/// and responsive layout decisions 1:1 with Android's `TodayTimelineUIModel.kt`.

// MARK: - Sticky Header Collapse State (42 pt/dp threshold + 18 pt/dp hysteresis)

struct TodayHeaderCollapseState: Equatable, Sendable {
    /// Scroll distance (logical pixels / pt / dp) away from the Now anchor that collapses the hero.
    static let collapseThreshold: Double = 42.0
    /// Hysteresis restore threshold to prevent oscillation when scrolling near 42.
    static let expandThreshold: Double = 18.0
    /// Distance away from Now before showing the floating "Now ↑ / Now ↓" return chip.
    static let floatingNowThreshold: Double = 110.0
    /// Motion duration in milliseconds (< 200 ms budget).
    static let transitionDurationMs: Int = 170

    private(set) var isCollapsed: Bool = false

    init(isCollapsed: Bool = false) {
        self.isCollapsed = isCollapsed
    }

    /// Evaluates the next collapsed state for a signed scroll offset relative to the Now anchor.
    /// Negative offset = scrolled up into Past; positive offset = scrolled down into Future.
    @discardableResult
    mutating func update(scrollDeltaFromNow: Double) -> Bool {
        isCollapsed = Self.nextCollapsedState(
            currentlyCollapsed: isCollapsed,
            scrollDeltaFromNow: scrollDeltaFromNow
        )
        return isCollapsed
    }

    /// Pure transition function for unit testing and declarative UI bindings.
    static func nextCollapsedState(
        currentlyCollapsed: Bool,
        scrollDeltaFromNow: Double
    ) -> Bool {
        guard scrollDeltaFromNow.isFinite else { return currentlyCollapsed }
        let distance = abs(scrollDeltaFromNow)
        if !currentlyCollapsed && distance >= collapseThreshold {
            return true
        }
        if currentlyCollapsed && distance < expandThreshold {
            return false
        }
        return currentlyCollapsed
    }

    /// Direction hint for the floating return-to-Now pill, or nil when near Now.
    static func floatingReturnLabel(scrollDeltaFromNow: Double) -> String? {
        guard scrollDeltaFromNow.isFinite, abs(scrollDeltaFromNow) > floatingNowThreshold else {
            return nil
        }
        return scrollDeltaFromNow < 0 ? "Now ↓" : "Now ↑"
    }
}

// MARK: - Responsive Hero Layout Rules (iPhone, Duo Folded, Duo Unfolded, AX3)

enum TodayHeroLayoutMode: Equatable, Sendable {
    /// Asymmetric 2-column split (Verdict left, 3 stacked ring rows right).
    case splitTwoColumn
    /// Compact horizontal 3-ring strip directly above verdict (narrow widths, Duo panes, AX3).
    case stackedRingsAboveVerdict
}

struct TodayResponsiveLayout: Equatable, Sendable {
    static let narrowHeroBreakpoint: Double = 368.0
    static let duoUnfoldedBreakpoint: Double = 720.0
    static let pastPeekMinWidth: Double = 375.0

    let isDualPane: Bool
    let heroMode: TodayHeroLayoutMode
    let showLatestPastPeek: Bool

    static func resolve(
        viewportWidth: Double,
        isLargeAccessibilityText: Bool,
        hasPastItems: Bool
    ) -> TodayResponsiveLayout {
        let dualPane = viewportWidth >= duoUnfoldedBreakpoint && !isLargeAccessibilityText
        let heroMode: TodayHeroLayoutMode = (dualPane || viewportWidth <= narrowHeroBreakpoint || isLargeAccessibilityText)
            ? .stackedRingsAboveVerdict
            : .splitTwoColumn
        let showPeek = hasPastItems
            && !dualPane
            && !isLargeAccessibilityText
            && viewportWidth >= pastPeekMinWidth
        return TodayResponsiveLayout(
            isDualPane: dualPane,
            heroMode: heroMode,
            showLatestPastPeek: showPeek
        )
    }
}

// MARK: - Three-Ring Tap Targets & Latest Completed Reading Resolution

enum TodayRingKind: String, CaseIterable, Identifiable, Hashable, Sendable {
    case recovery
    case strain
    case sleep

    var id: String { rawValue }

    var title: String {
        switch self {
        case .recovery: "Recovery"
        case .strain: "Strain"
        case .sleep: "Sleep"
        }
    }
}

enum TodayRingVisualTone: String, Equatable, Sendable {
    case high
    case moderate
    case low
    case accent
    case sleep
    case unavailable
}

/// Complete, UI-ready presentation state for one ring in both the expanded Hero and sticky Compact bar.
struct TodayRingDisplayModel: Equatable, Sendable {
    let kind: TodayRingKind
    let title: String
    /// Short value drawn inside the circular ring (`"82"`, `"64"`, `"7h42"`, or `"—"`).
    let centerValue: String
    /// Subtitle shown beside or beneath the ring (`"▲ High"`, `"64 / 80 target"`, `"Day 1 of 7"`).
    let subtitle: String
    /// Progress fraction in `0...1` (0 when dashed/missing).
    let progress: Double
    /// True when the input is unavailable or building baseline — renders a dashed empty track, never 0.
    let isDashed: Bool
    let tone: TodayRingVisualTone
    /// Timestamp/date label for the latest completed reading shown in the drill-down drawer.
    let latestReadingLabel: String
    /// Exact VoiceOver / TalkBack accessibility label from SPEC §6.1.
    let accessibilityLabel: String
    /// Exact VoiceOver / TalkBack accessibility hint from SPEC §6.1.
    let accessibilityHint: String
}

/// Latest completed reading payload opened immediately when tapping any ring (zero empty-today dead ends).
struct TodayLatestReadingDetail: Equatable, Sendable {
    struct Row: Equatable, Identifiable, Sendable {
        let id: String
        let badge: String?
        let label: String
        let value: String
    }

    let kind: TodayRingKind
    let title: String
    let readingTimestampLabel: String
    let summary: String
    let isCachedOrHistorical: Bool
    let needsPermission: Bool
    let recoveryScore: Int?
    let recoveryUsualRange: ClosedRange<Int>?
    let recoveryUsualMedian: Int?
    let recoveryBandGlyph: String?
    let recoveryBandTitle: String?
    let rows: [Row]
    let strainTotalFormatted: String?
    let sleepStageSegments: [TodayPastFeedSegment]
    let footerNote: String
}

// MARK: - Past Feed Items & Exact Strain Sum Reconciliation

struct TodayPastFeedSegment: Equatable, Identifiable, Sendable {
    enum Tone: String, Equatable, Sendable {
        case sleepDeep, sleepCore, sleepRem, sleepAwake, sleepUnspecified
        case zone1, zone2, zone3, zone4, zone5
    }

    let id: String
    let label: String
    let fraction: Double
    let tone: Tone

    static func zones(_ buckets: [HeartRateZoneBucket]?) -> [Self] {
        let tones: [Tone] = [.zone1, .zone2, .zone3, .zone4, .zone5]
        return (buckets ?? []).filter { $0.fraction > 0 }.map {
            Self(id: $0.zone.shortLabel, label: $0.zone.shortLabel, fraction: $0.fraction, tone: tones[$0.zone.rawValue - 1])
        }
    }
}

struct TodayPastFeedCardModel: Equatable, Identifiable, Sendable {
    enum Kind: String, Equatable, Sendable {
        case sleep
        case cardioWorkout
        case lightActivity
        case strengthSession
        case activityBlock
        case steps

        static func imported(_ activity: WeekActivity?) -> Self {
            if activity == .cardio { return .cardioWorkout }
            return activity?.isStrength == true ? .strengthSession : .activityBlock
        }

        static func synced(_ item: HealthV5WorkoutEffortItem) -> Self {
            if item.category == .lifting { return .strengthSession }
            // Synced summaries have a title but no pace or workout type.
            let words = item.title.lowercased().split { !$0.isLetter }
            return words.contains { ["walk", "walking", "hike", "hiking"].contains($0) } ? .lightActivity : .cardioWorkout
        }
    }

    enum MergeStatus: Equatable, Sendable {
        case none
        case merged(summary: String)
        case pendingDuplicate(summary: String)
    }

    let id: String
    let kind: Kind
    let timestampLabel: String
    let sourceLabel: String
    let title: String
    let metricSummary: String
    /// Exact strain points rounded to 0.1 so `sum(pastFeedItems.strainPoints) == strainRingTotal` strictly.
    let strainPoints: Double
    let takeaway: String?
    let segments: [TodayPastFeedSegment]
    let hourlyBars: [Double]
    let mergeStatus: MergeStatus
    let detailTarget: TodayRingKind
    let workoutID: String?

    static func walk(_ walk: TimelineWalk, id: String, time: String, source: String, strain: Double,
                     workoutID: String?, mergeStatus: MergeStatus = .none) -> Self {
        Self(id: id, kind: .lightActivity, timestampLabel: time, sourceLabel: source,
             title: walk.minutes.map { "Walk · \($0) min" } ?? "Walk",
             metricSummary: walk.metrics, strainPoints: strain, takeaway: "Light activity · counts toward strain",
             segments: [], hourlyBars: [], mergeStatus: mergeStatus, detailTarget: .strain, workoutID: workoutID)
    }

    var formattedStrainChip: String? {
        guard kind != .lightActivity, strainPoints > 0 else { return nil }
        return "+\(TodayStrainFormatter.format(strainPoints)) strain"
    }

    /// Completed sessions counted by the `↑ N completed today` pill (sleep + finished workouts, excluding live steps).
    var countsAsCompletedSession: Bool {
        switch kind {
        case .sleep, .cardioWorkout, .lightActivity, .strengthSession:
            return true
        case .activityBlock, .steps:
            return false
        }
    }
}

enum TodayStrainFormatter {
    static func roundTenth(_ value: Double) -> Double {
        guard value.isFinite, value > 0 else { return 0.0 }
        return (value * 10.0).rounded() / 10.0
    }

    /// Formats whole numbers cleanly (`64.0 -> "64"`) and fractional values to one decimal (`64.5 -> "64.5"`).
    static func format(_ value: Double) -> String {
        let rounded = roundTenth(value)
        if abs(rounded - rounded.rounded()) < 0.0001 {
            return "\(Int(rounded.rounded()))"
        }
        return String(format: "%.1f", rounded)
    }
}

/// Complete reconciled Today Timeline presentation state guaranteeing:
/// 1. `pastFeedItems.reduce(0) { $0 + $1.strainPoints } == strainRingTotal` (exact match).
/// 2. Tapping any ring resolves to a `TodayLatestReadingDetail` with an explicit date/time label.
/// 3. `completedSessionCount` counts sleep + finished workouts and excludes live steps.
struct TodayTimelinePresentation: Equatable, Sendable {
    let pastFeedItems: [TodayPastFeedCardModel]
    /// Exact sum of `pastFeedItems.map(\.strainPoints)`, rounded to 0.1.
    let strainRingTotal: Double?
    let strainTarget: Double?
    let recoveryRing: TodayRingDisplayModel
    let strainRing: TodayRingDisplayModel
    let sleepRing: TodayRingDisplayModel
    let completedSessionCount: Int
    let latestPastPeekTitle: String?
    let recoveryDetail: TodayLatestReadingDetail
    let strainDetail: TodayLatestReadingDetail
    let sleepDetail: TodayLatestReadingDetail

    var dayKind: WeekDayKind {
        WeekClassifier.classify(lifting: pastFeedItems.contains { $0.kind == .strengthSession },
                                aerobic: pastFeedItems.contains { $0.kind == .cardioWorkout })
    }

    var hasRestActivity: Bool {
        dayKind == .rest && pastFeedItems.contains { $0.kind == .lightActivity || $0.kind == .steps }
    }

    func detail(for ring: TodayRingKind) -> TodayLatestReadingDetail {
        switch ring {
        case .recovery: recoveryDetail
        case .strain: strainDetail
        case .sleep: sleepDetail
        }
    }

    func detail(for card: TodayPastFeedCardModel) -> TodayLatestReadingDetail {
        if card.kind == .sleep { return sleepDetail }
        let rows = card.segments.map {
            TodayLatestReadingDetail.Row(id: $0.id, badge: nil, label: $0.label, value: "\(Int(($0.fraction * 100).rounded()))%")
        }
        return TodayLatestReadingDetail(
            kind: .strain, title: card.title,
            readingTimestampLabel: card.timestampLabel + " · " + card.sourceLabel,
            summary: [card.metricSummary, card.takeaway].compactMap { $0 }.joined(separator: " · "),
            isCachedOrHistorical: false, needsPermission: false,
            recoveryScore: nil, recoveryUsualRange: nil, recoveryUsualMedian: nil,
            recoveryBandGlyph: nil, recoveryBandTitle: nil, rows: rows,
            strainTotalFormatted: nil, sleepStageSegments: card.segments, footerNote: card.formattedStrainChip ?? ""
        )
    }

    var completedJumpPillLabel: String? {
        guard completedSessionCount > 0 else { return nil }
        return "↑ \(completedSessionCount) completed today"
    }

    var formattedStrainSum: String {
        guard let strainRingTotal else { return "—" }
        return TodayStrainFormatter.format(strainRingTotal)
    }
}

// MARK: - Reconciler from Core TodayTimelineSnapshot (Data Layer -> UI Layer)

enum TodayTimelinePresentationBuilder {
    /// Builds a `TodayTimelinePresentation` directly from #91's `TodayTimelineSnapshot`,
    /// adding the daily steps card when `stepsToday > 0` so `pastFeedItems` sums **exactly**
    /// to `strainRingTotal`.
    static func build(
        from snapshot: TodayTimelineSnapshot,
        recoveryUsualRange: ClosedRange<Int>? = nil,
        recoveryUsualMedian: Int? = nil,
        historicalRecovery: (score: Int, dateLabel: String)? = nil,
        historicalSleep: (asleepMinutes: Int, dateLabel: String, source: String)? = nil,
        baselineNights: Int? = nil,
        needsHealthPermission: Bool = false,
        isOffline: Bool = false,
        sleepGoalMinutes: Int = TodayScorecardConfig.defaultSleepGoalMinutes,
        hrvSummary: String? = nil,
        rhrSummary: String? = nil,
        sleepStages: [TodayPastFeedSegment] = [],
        dayWorkouts: [HealthWorkout] = [],
        includeOvernightSummary: Bool = false,
        timeFormatter: (Date) -> String = TodayTimelinePresentationBuilder.defaultTimeText
    ) -> TodayTimelinePresentation {
        var cards: [TodayPastFeedCardModel] = []

        if includeOvernightSummary, let sleep = historicalSleep, sleep.asleepMinutes > 0,
           !snapshot.pastItems.contains(where: { $0.kind == .sleep }) {
            let percent = Int((Double(sleep.asleepMinutes * 100) / Double(max(1, sleepGoalMinutes))).rounded())
            cards.append(TodayPastFeedCardModel(
                id: "sleep:overnight", kind: .sleep, timestampLabel: sleep.dateLabel, sourceLabel: sleep.source,
                title: "Sleep · " + formatSleepSpaced(sleep.asleepMinutes),
                metricSummary: "\(percent)% of \(formatGoalShort(sleepGoalMinutes))", strainPoints: 0,
                takeaway: nil, segments: sleepStages, hourlyBars: [], mergeStatus: .none, detailTarget: .sleep, workoutID: nil
            ))
        }
        for item in snapshot.pastItems {
            let workout = dayWorkouts.first { $0.id == item.importedWorkoutId }
            let roundedStrain = TodayStrainFormatter.roundTenth(item.strainContribution)
            if let walk = item.walk {
                cards.append(.walk(walk, id: item.id, time: timeFormatter(item.time), source: item.sourceName,
                                   strain: roundedStrain, workoutID: item.importedWorkoutId?.uuidString))
                continue
            }
            let kind: TodayPastFeedCardModel.Kind
            let target: TodayRingKind
            let segments: [TodayPastFeedSegment]
            let mergeStatus: TodayPastFeedCardModel.MergeStatus

            switch item.kind {
            case .sleep:
                kind = .sleep
                target = .sleep
                segments = sleepStages
                mergeStatus = .none
            case .importedWorkout:
                kind = .imported(item.importedActivity)
                target = .strain
                segments = TodayPastFeedSegment.zones(workout?.heartRateZones)
                mergeStatus = .none
            case .hearthFitSession:
                kind = .strengthSession
                target = .strain
                segments = []
                if item.importedWorkoutId != nil {
                    mergeStatus = .merged(summary: "Merged watch + Hearth Fit · 1 tap to review")
                } else {
                    mergeStatus = .none
                }
            case .activityBlock:
                kind = .activityBlock
                target = .strain
                segments = []
                mergeStatus = .none
            }

            let timeAnchor = item.kind == .sleep ? (item.endTime ?? item.time) : item.time
            let timeStr = timeFormatter(timeAnchor)
            let sourceStr = item.kind == .sleep ? "Last night" : item.sourceName

            cards.append(TodayPastFeedCardModel(
                id: item.id,
                kind: kind,
                timestampLabel: timeStr,
                sourceLabel: sourceStr,
                title: item.kind == .sleep ? "Sleep · \(item.keyMetric)" : item.title,
                metricSummary: item.keyMetric,
                strainPoints: roundedStrain,
                takeaway: workout?.averageHeartRate.map { "Average heart rate · \(Int($0.rounded())) bpm" },
                segments: segments,
                hourlyBars: [],
                mergeStatus: mergeStatus,
                detailTarget: target,
                workoutID: item.importedWorkoutId?.uuidString ?? item.sessionId?.uuidString
            ))
        }

        if let steps = snapshot.stepsToday, steps > 0 {
            let stepsStrain = TodayStrainFormatter.roundTenth(Double(steps) / 1000.0)
            let formattedSteps = formatIntegerWithCommas(steps)
            cards.append(TodayPastFeedCardModel(
                id: "steps:today",
                kind: .steps,
                timestampLabel: includeOvernightSummary ? "Day total" : timeFormatter(snapshot.now),
                sourceLabel: "Activity",
                title: "\(formattedSteps) steps",
                metricSummary: "Day total",
                strainPoints: stepsStrain,
                takeaway: "Daily steps count toward strain.",
                segments: [],
                hourlyBars: [],
                mergeStatus: .none,
                detailTarget: .strain,
                workoutID: nil
            ))
        }

        return assemblePresentation(
            cards: cards,
            hasStepsSignal: snapshot.stepsToday != nil,
            recoveryState: snapshot.scorecard.recovery,
            sleepState: snapshot.scorecard.sleep,
            strainTarget: snapshot.scorecard.strainTarget,
            recoveryUsualRange: recoveryUsualRange,
            recoveryUsualMedian: recoveryUsualMedian,
            historicalRecovery: historicalRecovery,
            historicalSleep: historicalSleep,
            baselineNights: baselineNights,
            needsHealthPermission: needsHealthPermission,
            isOffline: isOffline,
            sleepGoalMinutes: sleepGoalMinutes,
            nowTimeLabel: timeFormatter(snapshot.now),
            hrvSummary: hrvSummary,
            rhrSummary: rhrSummary,
            sleepStages: sleepStages
        )
    }

    /// Shared assembler used by both `TodayTimelineSnapshot` and live `HealthV5Snapshot`
    /// so the exact-sum invariant and latest-reading rules hold everywhere.
    static func assemblePresentation(
        cards: [TodayPastFeedCardModel],
        hasStepsSignal: Bool,
        historicalStrain: (value: Double, label: String)? = nil,
        useReplica: Bool = false,
        strainMilli: Int? = nil,
        wakeTime: String? = nil,
        recoveryState: TodayRingState,
        sleepState: TodayRingState,
        strainTarget: Double?,
        recoveryUsualRange: ClosedRange<Int>? = nil,
        recoveryUsualMedian: Int? = nil,
        historicalRecovery: (score: Int, dateLabel: String)? = nil,
        historicalSleep: (asleepMinutes: Int, dateLabel: String, source: String)? = nil,
        missingLastNight: Bool = false,
        baselineNights: Int? = nil,
        needsHealthPermission: Bool = false,
        isOffline: Bool = false,
        sleepGoalMinutes: Int = TodayScorecardConfig.defaultSleepGoalMinutes,
        nowTimeLabel: String = "Today",
        hrvSummary: String? = nil,
        rhrSummary: String? = nil,
        sleepStages: [TodayPastFeedSegment] = []
    ) -> TodayTimelinePresentation {
        // 1. Exact strain sum invariant: strainRingTotal is strictly the sum of displayed past-feed cards.
        let hasStrainActivity = cards.contains(where: { $0.strainPoints > 0 }) || hasStepsSignal
        let rawCardSum = cards.reduce(0.0) { $0 + TodayStrainFormatter.roundTenth($1.strainPoints) }
        let strainRingTotal: Double? = useReplica ? strainMilli.map { Double($0) / 1000 }
            : (hasStrainActivity ? TodayStrainFormatter.roundTenth(rawCardSum) : nil)

        func emptyNightRing(_ kind: TodayRingKind) -> TodayRingDisplayModel {
            TodayRingDisplayModel(kind: kind, title: kind.title, centerValue: "–", subtitle: TodaySleep.missing,
                progress: 0, isDashed: true, tone: .unavailable, latestReadingLabel: TodaySleep.missing,
                accessibilityLabel: "\(kind.title) ring: \(TodaySleep.missing).",
                accessibilityHint: "Double tap for details.")
        }
        let overnight = (wakeTime.map { "Last night · \($0)" } ?? "Last night") + (isOffline ? " · Cached" : "")
        let previousLoad = strainRingTotal == nil ? historicalStrain : nil
        let resolvedRecoveryScore: Int?
        let recoveryReadingLabel: String
        let recoveryIsHistorical: Bool
        switch recoveryState {
        case .available(let value, _, _, _, _):
            resolvedRecoveryScore = Int(value.rounded())
            recoveryReadingLabel = overnight
            recoveryIsHistorical = isOffline
        case .missing:
            if let historical = historicalRecovery, !missingLastNight, !needsHealthPermission {
                resolvedRecoveryScore = historical.score
                recoveryReadingLabel = historical.dateLabel
                recoveryIsHistorical = true
            } else {
                resolvedRecoveryScore = nil
                recoveryReadingLabel = recoveryState.missingCause ?? "Unavailable"
                recoveryIsHistorical = false
            }
        }

        let recoveryRing: TodayRingDisplayModel
        let recoveryBandGlyph: String?
        let recoveryBandTitle: String?
        if let score = resolvedRecoveryScore {
            let (glyph, bandTitle, tone): (String, String, TodayRingVisualTone) = {
                if score >= 75 { return ("▲", "High", .high) }
                if score >= 55 { return ("◆", "Moderate", .moderate) }
                return ("▼", "Low", .low)
            }()
            recoveryBandGlyph = glyph
            recoveryBandTitle = bandTitle
            let sub = recoveryIsHistorical ? recoveryReadingLabel : "\(glyph) \(bandTitle)"
            recoveryRing = TodayRingDisplayModel(
                kind: .recovery,
                title: "Recovery",
                centerValue: "\(score)",
                subtitle: sub,
                progress: min(1.0, max(0.0, Double(score) / 100.0)),
                isDashed: false,
                tone: tone,
                latestReadingLabel: recoveryReadingLabel,
                accessibilityLabel: "Recovery ring: \(score) out of 100, \(bandTitle), \(recoveryReadingLabel).",
                accessibilityHint: "Double tap for breakdown and usual range."
            )
        } else if missingLastNight {
            recoveryBandGlyph = nil
            recoveryBandTitle = nil
            recoveryRing = emptyNightRing(.recovery)
        } else if needsHealthPermission {
            recoveryBandGlyph = "○"
            recoveryBandTitle = "No access"
            recoveryRing = TodayRingDisplayModel(
                kind: .recovery,
                title: "Recovery",
                centerValue: "—",
                subtitle: "Connect Health",
                progress: 0,
                isDashed: true,
                tone: .unavailable,
                latestReadingLabel: "Health permission needed",
                accessibilityLabel: "Recovery ring: unavailable, Health permission needed.",
                accessibilityHint: "Double tap to connect Health."
            )
        } else {
            let nights = min(max(baselineNights ?? 0, 0), 7)
            let sub = nights < 7 ? "Day \(max(1, nights)) of 7" : (recoveryState.missingCause ?? "Building")
            recoveryBandGlyph = "○"
            recoveryBandTitle = "Building"
            recoveryRing = TodayRingDisplayModel(
                kind: .recovery,
                title: "Recovery",
                centerValue: "—",
                subtitle: sub,
                progress: 0,
                isDashed: true,
                tone: .unavailable,
                latestReadingLabel: nights < 7 ? "Building baseline · Day \(max(nights, 1)) of 7" : (recoveryState.missingCause ?? "No reading yet"),
                accessibilityLabel: "Recovery ring: unavailable, \(sub).",
                accessibilityHint: "Double tap for baseline progress."
            )
        }

        // 3. Strain ring + exact itemized breakdown matching pastFeedItems.
        let effectiveTarget: Double? = (resolvedRecoveryScore != nil || (strainTarget ?? 0) > 0) ? strainTarget : nil
        let strainRing: TodayRingDisplayModel
        if let total = strainRingTotal {
            let formattedTotal = TodayStrainFormatter.format(total)
            if let target = effectiveTarget, target > 0, resolvedRecoveryScore != nil {
                let formattedTarget = TodayStrainFormatter.format(target)
                let sub = isOffline ? "\(formattedTotal) / \(formattedTarget) local" : "\(formattedTotal) / \(formattedTarget) target"
                strainRing = TodayRingDisplayModel(
                    kind: .strain,
                    title: "Strain",
                    centerValue: formattedTotal,
                    subtitle: sub,
                    progress: min(1.0, max(0.0, total / target)),
                    isDashed: false,
                    tone: .accent,
                    latestReadingLabel: isOffline ? "Today · On-device log" : "Today through \(nowTimeLabel)",
                    accessibilityLabel: "Strain ring: \(formattedTotal) of \(formattedTarget) target.",
                    accessibilityHint: "Double tap for activity breakdown."
                )
            } else {
                strainRing = TodayRingDisplayModel(
                    kind: .strain,
                    title: "Strain",
                    centerValue: formattedTotal,
                    subtitle: "\(formattedTotal) · raw load",
                    progress: min(1.0, max(0.0, total / max(effectiveTarget ?? 60.0, 1.0))),
                    isDashed: false,
                    tone: .accent,
                    latestReadingLabel: "Today through \(nowTimeLabel)",
                    accessibilityLabel: "Strain ring: \(formattedTotal) raw load.",
                    accessibilityHint: "Double tap for activity breakdown."
                )
            }
        } else {
            strainRing = TodayRingDisplayModel(
                kind: .strain,
                title: "Strain",
                centerValue: "—",
                subtitle: "No activity yet",
                progress: 0,
                isDashed: true,
                tone: .unavailable,
                latestReadingLabel: "Today through \(nowTimeLabel)",
                accessibilityLabel: "Strain ring: unavailable, no activity recorded yet today.",
                accessibilityHint: "Double tap for activity breakdown."
            )
        }

        // 4. Sleep ring + latest completed reading detail.
        let resolvedSleepMinutes: Int?
        let sleepReadingLabel: String
        let sleepSourceNote: String
        let sleepIsHistorical: Bool
        switch sleepState {
        case .available(let value, _, _, _, _):
            resolvedSleepMinutes = Int(value.rounded())
            sleepReadingLabel = overnight
            sleepSourceNote = cards.first(where: { $0.kind == .sleep })?.sourceLabel ?? "Overnight sleep"
            sleepIsHistorical = isOffline
        case .missing:
            if let hist = historicalSleep, !missingLastNight, !needsHealthPermission {
                resolvedSleepMinutes = hist.asleepMinutes
                sleepReadingLabel = hist.dateLabel
                sleepSourceNote = hist.source
                sleepIsHistorical = true
            } else {
                resolvedSleepMinutes = nil
                sleepReadingLabel = needsHealthPermission ? "Health permission needed" : (sleepState.missingCause ?? "No sleep recorded")
                sleepSourceNote = "No sleep source connected yet"
                sleepIsHistorical = false
            }
        }

        let goalShort = formatGoalShort(sleepGoalMinutes)
        let sleepRing: TodayRingDisplayModel
        if let mins = resolvedSleepMinutes, mins > 0 {
            let compact = formatSleepCompact(mins)
            let full = formatSleepSpaced(mins)
            let sub = sleepIsHistorical ? sleepReadingLabel : "\(full) / \(goalShort)"
            sleepRing = TodayRingDisplayModel(
                kind: .sleep,
                title: "Sleep",
                centerValue: compact,
                subtitle: sub,
                progress: min(1.0, max(0.0, Double(mins) / Double(max(sleepGoalMinutes, 1)))),
                isDashed: false,
                tone: .sleep,
                latestReadingLabel: sleepReadingLabel,
                accessibilityLabel: "Sleep ring: \(full) of \(goalShort) goal, \(sleepReadingLabel).",
                accessibilityHint: "Double tap for sleep stages."
            )
        } else if missingLastNight {
            sleepRing = emptyNightRing(.sleep)
        } else if needsHealthPermission {
            sleepRing = TodayRingDisplayModel(
                kind: .sleep,
                title: "Sleep",
                centerValue: "—",
                subtitle: "Connect Health",
                progress: 0,
                isDashed: true,
                tone: .unavailable,
                latestReadingLabel: "Health permission needed",
                accessibilityLabel: "Sleep ring: unavailable, Health permission needed.",
                accessibilityHint: "Double tap to connect Health."
            )
        } else {
            sleepRing = TodayRingDisplayModel(
                kind: .sleep,
                title: "Sleep",
                centerValue: "—",
                subtitle: "No reading",
                progress: 0,
                isDashed: true,
                tone: .unavailable,
                latestReadingLabel: sleepReadingLabel,
                accessibilityLabel: "Sleep ring: unavailable, \(sleepReadingLabel).",
                accessibilityHint: "Double tap for sleep details."
            )
        }

        // 5. Latest completed reading detail sheets for all 3 rings.
        let recoveryDetail = TodayLatestReadingDetail(
            kind: .recovery,
            title: "Recovery · \(recoveryRing.centerValue)",
            readingTimestampLabel: recoveryRing.latestReadingLabel,
            summary: {
                if let score = resolvedRecoveryScore {
                    if let range = recoveryUsualRange {
                        let relation = score > range.upperBound ? "above" : (score < range.lowerBound ? "below" : "within")
                        return "Score \(score) sits \(relation) your usual range (\(range.lowerBound)–\(range.upperBound))."
                    }
                    return "Training estimate from overnight HRV, resting heart rate, and sleep."
                }
                if missingLastNight { return TodaySleep.missing }
                if needsHealthPermission {
                    return "Allow read access to HRV, Resting HR, and Sleep to calculate Recovery."
                }
                return "Recovery needs 7 overnight readings before showing a score. Never guessed or zeroed."
            }(),
            isCachedOrHistorical: recoveryIsHistorical,
            needsPermission: needsHealthPermission,
            recoveryScore: resolvedRecoveryScore,
            recoveryUsualRange: recoveryUsualRange,
            recoveryUsualMedian: recoveryUsualMedian,
            recoveryBandGlyph: recoveryBandGlyph,
            recoveryBandTitle: recoveryBandTitle,
            rows: [
                TodayLatestReadingDetail.Row(
                    id: "hrv",
                    badge: "40%",
                    label: "Overnight HRV",
                    value: hrvSummary ?? (needsHealthPermission ? "Permission required" : "Collecting baseline")
                ),
                TodayLatestReadingDetail.Row(
                    id: "rhr",
                    badge: "30%",
                    label: "Resting HR",
                    value: rhrSummary ?? (needsHealthPermission ? "Permission required" : "Collecting baseline")
                ),
                TodayLatestReadingDetail.Row(
                    id: "sleep",
                    badge: "30%",
                    label: "Sleep duration",
                    value: resolvedSleepMinutes.map { "\(formatSleepSpaced($0)) · \(Int((Double($0) / Double(max(sleepGoalMinutes, 1)) * 100.0).rounded()))% of \(goalShort) goal" }
                        ?? (needsHealthPermission ? "Permission required" : "No reading")
                )
            ],
            strainTotalFormatted: nil,
            sleepStageSegments: [],
            footerNote: "Training estimate only — compares overnight HRV, resting HR, and sleep against your 28-day median."
        )

        let strainRows = cards
            .filter { $0.strainPoints > 0 }
            .map { card in
                TodayLatestReadingDetail.Row(
                    id: card.id,
                    badge: nil,
                    label: card.title,
                    value: "+\(TodayStrainFormatter.format(card.strainPoints))"
                )
            }
        let formattedStrainTotal = (strainRingTotal ?? previousLoad?.value).map(TodayStrainFormatter.format) ?? "—"
        let strainDetailTitle: String = {
            if let target = effectiveTarget, target > 0, resolvedRecoveryScore != nil, strainRingTotal != nil {
                return "Strain · \(formattedStrainTotal) / \(TodayStrainFormatter.format(target))"
            }
            return "Strain · \(formattedStrainTotal)"
        }()
        let strainDetail = TodayLatestReadingDetail(
            kind: .strain,
            title: strainDetailTitle,
            readingTimestampLabel: previousLoad?.label ?? strainRing.latestReadingLabel,
            summary: previousLoad != nil ? "Latest recorded daily load." : strainRingTotal != nil
                ? "Additive daily load from today’s completed activities and steps."
                : "No completed workouts or steps recorded yet today.",
            isCachedOrHistorical: previousLoad != nil || isOffline,
            needsPermission: false,
            recoveryScore: nil,
            recoveryUsualRange: nil,
            recoveryUsualMedian: nil,
            recoveryBandGlyph: nil,
            recoveryBandTitle: nil,
            rows: strainRows,
            strainTotalFormatted: formattedStrainTotal,
            sleepStageSegments: [],
            footerNote: "Active minutes × effort ÷ 5, plus steps ÷ 1,000."
        )

        let sleepRows: [TodayLatestReadingDetail.Row] = sleepStages.map { seg in
            TodayLatestReadingDetail.Row(
                id: seg.id,
                badge: nil,
                label: seg.label,
                value: "\(Int((seg.fraction * 100).rounded()))%"
            )
        }
        let sleepDetail = TodayLatestReadingDetail(
            kind: .sleep,
            title: "Sleep · \(resolvedSleepMinutes.map(formatSleepSpaced) ?? sleepRing.centerValue)",
            readingTimestampLabel: sleepRing.latestReadingLabel,
            summary: resolvedSleepMinutes.map { mins in
                let pct = Int((Double(mins) / Double(max(sleepGoalMinutes, 1)) * 100.0).rounded())
                return "\(formatSleepSpaced(mins)) recorded (\(pct)% of your \(goalShort) sleep goal)."
            } ?? (missingLastNight ? TodaySleep.missing : needsHealthPermission
                ? "Grant Sleep read access to see nightly sleep stages and bedtime targets."
                : "No overnight sleep recorded yet."),
            isCachedOrHistorical: sleepIsHistorical,
            needsPermission: needsHealthPermission && resolvedSleepMinutes == nil,
            recoveryScore: nil,
            recoveryUsualRange: nil,
            recoveryUsualMedian: nil,
            recoveryBandGlyph: nil,
            recoveryBandTitle: nil,
            rows: sleepRows,
            strainTotalFormatted: nil,
            sleepStageSegments: sleepStages,
            footerNote: missingLastNight ? "" : sleepSourceNote
        )

        // 6. Completed count & Latest Past Peek.
        let completedSessionCount = cards.filter(\.countsAsCompletedSession).count
        let latestPeekCard = cards.last(where: { $0.countsAsCompletedSession && $0.kind != .sleep })
            ?? cards.last(where: { $0.countsAsCompletedSession })
            ?? cards.last
        let latestPastPeekTitle: String? = latestPeekCard.map { card in
            if let strainChip = card.formattedStrainChip {
                return "\(card.title) · \(strainChip)"
            }
            return card.title
        }

        return TodayTimelinePresentation(
            pastFeedItems: cards,
            strainRingTotal: strainRingTotal,
            strainTarget: effectiveTarget,
            recoveryRing: recoveryRing,
            strainRing: strainRing,
            sleepRing: sleepRing,
            completedSessionCount: completedSessionCount,
            latestPastPeekTitle: latestPastPeekTitle,
            recoveryDetail: recoveryDetail,
            strainDetail: strainDetail,
            sleepDetail: sleepDetail
        )
    }

    // MARK: - Formatting Helpers

    private static func defaultTimeText(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "h:mm a"
        return formatter.string(from: date)
    }

    static func formatSleepCompact(_ minutes: Int) -> String {
        let clamped = max(0, minutes)
        let h = clamped / 60
        let m = clamped % 60
        if h == 0 { return "\(m)m" }
        return String(format: "%dh%02d", h, m)
    }

    static func formatSleepSpaced(_ minutes: Int) -> String {
        let clamped = max(0, minutes)
        let h = clamped / 60
        let m = clamped % 60
        if h == 0 { return "\(m)m" }
        return m == 0 ? "\(h)h" : "\(h)h \(m)m"
    }

    static func formatGoalShort(_ minutes: Int) -> String {
        let hours = Double(max(minutes, 60)) / 60.0
        if abs(hours - hours.rounded()) < 0.01 {
            return "\(Int(hours.rounded()))h"
        }
        return String(format: "%.1fh", hours)
    }

    private static func formatIntegerWithCommas(_ value: Int) -> String {
        let formatter = NumberFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.numberStyle = .decimal
        return formatter.string(from: NSNumber(value: value)) ?? "\(value)"
    }
}
