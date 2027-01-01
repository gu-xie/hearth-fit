import SwiftUI

// MARK: - Semantic Color Mapping (100% Theme Tokens, Zero Hardcoded Hex)

extension TodayRingVisualTone {
    var ringColor: Color {
        switch self {
        case .high: HealthV5Colors.readinessHigh
        case .moderate: HealthV5Colors.readinessModerate
        case .low: HealthV5Colors.readinessLow
        case .accent: HealthV5Colors.loadTotal
        case .sleep: HealthV5Colors.sleepRem
        case .unavailable: HealthV5Colors.readinessUnavailable
        }
    }

    var subtitleColor: Color {
        switch self {
        case .high: HealthV5Colors.readinessHigh
        case .moderate: HealthV5Colors.readinessModerate
        case .low: HealthV5Colors.readinessLow
        case .accent: HealthV5Colors.accent
        case .sleep: HealthV5Colors.readinessModerate
        case .unavailable: HealthV5Colors.secondary
        }
    }
}

extension TodayPastFeedSegment.Tone {
    var color: Color {
        switch self {
        case .sleepDeep: HealthV5Colors.sleepDeep
        case .sleepCore: HealthV5Colors.sleepCore
        case .sleepRem: HealthV5Colors.sleepRem
        case .sleepUnspecified: HealthV5Colors.secondary
        case .sleepAwake: HealthV5Colors.sleepAwake
        case .zone1: HealthV5Colors.secondary
        case .zone2: HealthV5Colors.success
        case .zone3: HealthV5Colors.accent
        case .zone4: HealthV5Colors.caution
        case .zone5: HealthV5Colors.danger
        }
    }
}

// MARK: - Adapter: Live HealthV5Store + WorkoutStore -> TodayTimelinePresentation

@MainActor
enum TodayTimelineLiveAdapter {
    static func build(
        healthV5: HealthV5Store,
        store: WorkoutStore,
        at liveDate: Date
    ) -> TodayTimelinePresentation {
        let snapshot = healthV5.snapshot
        let calendar = healthV5.effectiveCalendar
        let dayStart = calendar.startOfDay(for: liveDate)
        let dayEnd = calendar.date(byAdding: .day, value: 1, to: dayStart) ?? dayStart.addingTimeInterval(86_400)
        let nowTime = healthV5.nowTimeText(at: liveDate)
        let isOffline = snapshot.connection == .offline
        let needsPerm = snapshot.connection == .permissionMissing
        let goalMinutes = snapshot.bedtime.sleepGoal.minutes

        let repository = healthV5.trendsRepository as? VaultBackedHealthV5TrendsRepository
        let readings = try? repository?.dailyReadings(from: dayStart, through: dayStart)
        let daily = readings?[dayStart]
        let stepsToday = daily?.steps ?? snapshot.activityLoad.steps
        let recovery = daily?.readiness ?? snapshot.readiness.effectiveScore
        let window = healthV5.trendsRepository.window(for: .d90)
        var cards: [TodayPastFeedCardModel] = []

        // 1. Last night's primary sleep (always item #1 when present).
        var sleepSegments: [TodayPastFeedSegment] = []
        let hasHistory = !healthV5.sleepHistory.days.isEmpty
        let primarySleep = hasHistory ? nil : snapshot.primarySleepSelection?.primary
        let latest = healthV5.sleepHistory.latest
        let current = latest?.date == healthV5.sleepHistory.days.last?.id
        let asleep = hasHistory ? (current ? latest?.minutes : nil) : primarySleep?.asleepMinutes ?? daily?.sleepMinutes
        if let latest {
            sleepSegments = latest.summarySegments
            let label = latest.date == healthV5.sleepHistory.days.last?.id ? "Last night" : SleepText.date(latest.date)
            cards.append(TodayPastFeedCardModel(
                id: "sleep:overnight", kind: .sleep, timestampLabel: label, sourceLabel: latest.source,
                title: "Sleep · " + TodayTimelinePresentationBuilder.formatSleepSpaced(latest.minutes),
                metricSummary: "\(latest.goalPercent)% of goal", strainPoints: 0, takeaway: latest.headline,
                segments: sleepSegments, hourlyBars: [], mergeStatus: .none, detailTarget: .sleep, workoutID: nil
            ))
        } else if let primary = primarySleep, primary.asleepMinutes > 0 {
            sleepSegments = buildSleepSegments(from: primary)
            let pct = Int((Double(primary.asleepMinutes) / Double(max(goalMinutes, 1)) * 100.0).rounded())
            let goalShort = TodayTimelinePresentationBuilder.formatGoalShort(goalMinutes)
            let timeLabel = snapshot.wakeTimeText ?? (isOffline ? "Yesterday" : "Last night")
            cards.append(TodayPastFeedCardModel(
                id: "sleep:\(primary.id)",
                kind: .sleep,
                timestampLabel: isOffline ? "Yesterday · Cached" : timeLabel,
                sourceLabel: isOffline ? "Cached" : "Last night",
                title: "Sleep · \(primary.formattedAsleep)",
                metricSummary: "\(pct)% of \(goalShort)",
                strainPoints: 0.0,
                takeaway: snapshot.primarySleepSelection?.reasonText,
                segments: sleepSegments,
                hourlyBars: [],
                mergeStatus: .none,
                detailTarget: .sleep,
                workoutID: nil
            ))
        }

        if latest == nil, primarySleep == nil, let asleep, asleep > 0, !needsPerm {
            cards.append(TodayPastFeedCardModel(
                id: "sleep:overnight", kind: .sleep, timestampLabel: "Last night", sourceLabel: "Health",
                title: "Sleep · " + TodayTimelinePresentationBuilder.formatSleepSpaced(asleep),
                metricSummary: "Goal " + TodayTimelinePresentationBuilder.formatGoalShort(goalMinutes),
                strainPoints: 0, takeaway: nil, segments: [], hourlyBars: [], mergeStatus: .none,
                detailTarget: .sleep, workoutID: nil
            ))
        }

        // 2. Completed workouts from HealthV5 activityLoad (authoritative synced/fixture items)
        //    plus any local Hearth Fit sessions or imported workouts not already represented.
        var seenIDs = Set<String>()
        var starts = [String: Date]()
        // The import feed below owns cardio visibility, local decisions and raw strain.
        let cardioIDs = store.health.cardioImportIDs
        for item in snapshot.activityLoad.workouts {
            let recording = snapshot.canonicalWorkouts.first { $0.id == item.id }
            if cardioIDs.contains(item.id.lowercased()) ||
                recording?.recordings.contains(where: { cardioIDs.contains($0.id.lowercased()) }) == true { continue }
            let roundedStrain = TodayStrainFormatter.roundTenth(item.load ?? 0)
            let isStrength = item.category == .lifting
            let sourceDisplay = WorkoutSourceName.resolve(identifier: item.sourceName ?? (isStrength ? "Hearth Fit" : "Health"))
            let mergeStatus: TodayPastFeedCardModel.MergeStatus = recording?.isMerged == true
                ? .merged(summary: "Combined recordings · Review sources") : .none
            seenIDs.insert(item.id.lowercased())
            for source in recording?.recordings ?? [] { seenIDs.insert(source.id.lowercased()) }
            let start = recording?.primaryRecording.map { Date(timeIntervalSince1970: $0.startTimestamp) }
            starts["load:\(item.id)"] = start
            let kind = TodayPastFeedCardModel.Kind.synced(item)
            let time = start.map { formatClock($0, calendar: calendar) } ?? "Today"
            if kind == .lightActivity {
                let walk = TimelineWalk(minutes: item.activeMinutes, metrics: item.detailSummary)
                cards.append(.walk(walk, id: "load:\(item.id)", time: time, source: sourceDisplay,
                                   strain: roundedStrain, workoutID: item.id, mergeStatus: mergeStatus))
                continue
            }
            cards.append(TodayPastFeedCardModel(
                id: "load:\(item.id)",
                kind: kind,
                timestampLabel: time,
                sourceLabel: sourceDisplay,
                title: item.title,
                metricSummary: [item.activeMinutes.map { "\($0)m" }, item.detailSummary.isEmpty ? item.effortBadgeText : item.detailSummary].compactMap { $0 }.joined(separator: " · "),
                strainPoints: roundedStrain,
                takeaway: nil,
                segments: [],
                hourlyBars: [],
                mergeStatus: mergeStatus,
                detailTarget: .strain,
                workoutID: item.id
            ))
        }

        // Include today's local Hearth Fit completed sessions / imported workouts if not already in activityLoad.
        let localSnapshot = TodayTimelineBuilder.build(
            now: liveDate,
            sessions: store.log.history,
            importedWorkouts: store.health.workouts,
            sleepSessions: [],
            stepsToday: nil,
            sleepGoalMinutes: goalMinutes,
            unit: .resolve(healthSettings: store.log.health),
            calendar: calendar
        )
        for item in localSnapshot.pastItems where item.kind != .sleep {
            let ids = [item.sessionId, item.importedWorkoutId].compactMap { $0?.uuidString.lowercased() }
            guard seenIDs.isDisjoint(with: ids), item.time < dayEnd, (item.endTime ?? item.time) <= liveDate else { continue }
            starts[item.id] = item.time
            let roundedStrain = TodayStrainFormatter.roundTenth(item.strainContribution)
            if let walk = item.walk {
                cards.append(.walk(walk, id: item.id, time: formatClock(item.time, calendar: calendar),
                                   source: item.sourceName, strain: roundedStrain, workoutID: item.importedWorkoutId?.uuidString))
                continue
            }
            let workout = item.importedWorkoutId.flatMap { id in store.health.workouts.first { $0.id == id } }
            let isStrength = item.kind == .hearthFitSession || workout?.activity == .strength || workout?.activity == .core
            cards.append(TodayPastFeedCardModel(
                id: item.id,
                kind: isStrength ? .strengthSession : (item.kind == .importedWorkout ? .imported(item.importedActivity) : .activityBlock),
                timestampLabel: formatClock(item.time, calendar: calendar),
                sourceLabel: item.sourceName,
                title: item.title,
                metricSummary: item.keyMetric,
                strainPoints: roundedStrain,
                takeaway: workout?.averageHeartRate.map { "Average heart rate · \(Int($0.rounded())) bpm" },
                segments: TodayPastFeedSegment.zones(workout?.heartRateZones),
                hourlyBars: [],
                mergeStatus: (isStrength && item.importedWorkoutId != nil)
                    ? .merged(summary: "Merged watch + Hearth Fit · 1 tap to review")
                    : .none,
                detailTarget: .strain,
                workoutID: item.importedWorkoutId?.uuidString ?? item.sessionId?.uuidString
            ))
        }

        for workout in snapshot.canonicalWorkouts where workout.decision == .pending && workout.conflict == nil && !seenIDs.contains(workout.id.lowercased()) {
            guard !cardioIDs.contains(workout.id.lowercased()),
                  !workout.recordings.contains(where: { cardioIDs.contains($0.id.lowercased()) }),
                  let primary = workout.primaryRecording else { continue }
            let start = Date(timeIntervalSince1970: primary.startTimestamp)
            starts[workout.id] = start
            cards.append(TodayPastFeedCardModel(
                id: workout.id, kind: .activityBlock, timestampLabel: primary.windowSummary,
                sourceLabel: primary.sourceName, title: workout.title, metricSummary: primary.durationSummary,
                strainPoints: 0, takeaway: "Excluded until reviewed.", segments: [], hourlyBars: [],
                mergeStatus: .pendingDuplicate(summary: "Possible duplicate"),
                detailTarget: .strain, workoutID: workout.id
            ))
        }
        cards.sort { lhs, rhs in
            if lhs.kind == .sleep || rhs.kind == .sleep { return lhs.kind == .sleep && rhs.kind != .sleep }
            return (starts[lhs.id] ?? .distantFuture) < (starts[rhs.id] ?? .distantFuture)
        }

        // 3. Daily steps card so pastFeedItems sums EXACTLY to the Strain ring value.
        if let steps = stepsToday, steps > 0 {
            let stepsStrain = TodayStrainFormatter.roundTenth(Double(steps) / 1000.0)
            cards.append(TodayPastFeedCardModel(
                id: "steps:today",
                kind: .steps,
                timestampLabel: nowTime,
                sourceLabel: isOffline ? "Local" : "Activity",
                title: "\(formatSteps(steps)) steps",
                metricSummary: "Day total",
                strainPoints: stepsStrain,
                takeaway: "Daily steps count toward today’s additive strain.",
                segments: [],
                hourlyBars: [],
                mergeStatus: .none,
                detailTarget: .strain,
                workoutID: nil
            ))
        }

        // 4. Recovery & Sleep ring states + historical fallback (so tapping any ring ALWAYS opens
        //    the latest completed reading rather than an empty today).
        let recoveryState: TodayRingState = {
            if let score = recovery {
                return .available(
                    value: Double(score),
                    target: 100.0,
                    progress: Double(score) / 100.0,
                    displayValue: "\(score)",
                    subtitle: snapshot.readinessBand.badgeText
                )
            }
            let cause = snapshot.readiness.missingReasonsText
                ?? snapshot.readiness.firstWeekSubtitle
                ?? (needsPerm ? "Health permission needed" : "Building baseline")
            return .missing(cause: cause)
        }()

        let sleepState: TodayRingState = {
            if let asleep, asleep > 0, !needsPerm {
                return .available(
                    value: Double(asleep),
                    target: Double(goalMinutes),
                    progress: min(1.0, Double(asleep) / Double(max(goalMinutes, 1))),
                    displayValue: TodayTimelinePresentationBuilder.formatSleepSpaced(asleep),
                    subtitle: "Goal \(TodayTimelinePresentationBuilder.formatGoalShort(goalMinutes))"
                )
            }
            return .missing(cause: snapshot.sleepUnavailableReason ?? "No sleep recorded last night")
        }()

        let historicalRecovery = window.readiness.points.last { $0.value != nil && ($0.day ?? .distantFuture) < dayStart }.flatMap { point in
            point.value.map { (score: Int($0.rounded()), dateLabel: point.label + (isOffline ? " · Cached" : " · Latest reading")) }
        }
        let historicalSleep = hasHistory ? latest.map {
            (asleepMinutes: $0.minutes, dateLabel: SleepText.date($0.date), source: $0.source)
        } : window.sleepHours.points.last { ($0.value ?? 0) > 0 && ($0.day ?? .distantFuture) < dayStart }.flatMap { point in
            point.value.map { (asleepMinutes: Int(($0 * 60).rounded()), dateLabel: point.label + (isOffline ? " · Cached" : " · Latest reading"), source: "Overnight sleep") }
        }

        let recoveryScoreInt = recovery
        let strainTarget = TodayScorecardConfig.strainTarget(
            forRecovery: recoveryScoreInt,
            baselineAverageLoad: snapshot.activityLoad.sevenDayAverage
        )

        let hrvSummary: String? = {
            if let primaryHrv = snapshot.hrvSeries.first(where: { $0.todayMs != nil }),
               let ms = primaryHrv.todayMs {
                let method = primaryHrv.method.rawValue.uppercased()
                if let med = primaryHrv.usualMedianMs {
                    let delta = ms - med
                    let sign = delta >= 0 ? "+" : ""
                    return "\(ms) ms \(method) · \(sign)\(delta) ms vs usual"
                }
                return "\(ms) ms \(method)"
            }
            return snapshot.hrvSeries.first?.unavailableReason
        }()

        let rhrSummary: String? = {
            if let bpm = snapshot.rhr.todayBpm {
                if let med = snapshot.rhr.usualMedianBpm {
                    let delta = bpm - med
                    let sign = delta >= 0 ? "+" : ""
                    return "\(bpm) bpm · \(sign)\(delta) bpm vs usual"
                }
                return "\(bpm) bpm"
            }
            return snapshot.rhr.unavailableReason
        }()

        let priorLoad = window.activityLoad.points.last {
            $0.value != nil && ($0.day ?? .distantFuture) < dayStart
        }
        return TodayTimelinePresentationBuilder.assemblePresentation(
            cards: cards,
            hasStepsSignal: (stepsToday ?? 0) > 0,
            historicalStrain: priorLoad.flatMap { point in point.value.map { ($0, point.label + (isOffline ? " · Cached" : " · Latest reading")) } },
            wakeTime: snapshot.wakeTimeText,
            recoveryState: recoveryState,
            sleepState: sleepState,
            strainTarget: strainTarget,
            recoveryUsualRange: snapshot.readiness.usualRange,
            recoveryUsualMedian: snapshot.readiness.usualMedian,
            historicalRecovery: historicalRecovery,
            historicalSleep: historicalSleep,
            baselineNights: min(snapshot.readiness.recordedNights + 1, 7),
            needsHealthPermission: needsPerm,
            isOffline: isOffline,
            sleepGoalMinutes: goalMinutes,
            nowTimeLabel: nowTime,
            hrvSummary: hrvSummary,
            rhrSummary: rhrSummary,
            sleepStages: sleepSegments
        )
    }

    static func buildSleepSegments(from sleep: HealthV5SleepSession) -> [TodayPastFeedSegment] {
        let deep = Double(max(sleep.deepMinutes ?? 0, 0))
        let core = Double(max(sleep.coreMinutes ?? 0, 0))
        let rem = Double(max(sleep.remMinutes ?? 0, 0))
        let awake = Double(max(sleep.awakeMinutes ?? 0, 0))
        let total = deep + core + rem + awake
        guard total > 0 else { return [] }
        let raw: [(String, Double, TodayPastFeedSegment.Tone)] = [
            ("Deep", deep / total, .sleepDeep),
            ("Core / Light", core / total, .sleepCore),
            ("REM", rem / total, .sleepRem),
            ("Awake", awake / total, .sleepAwake),
        ]
        return raw.compactMap { name, frac, tone in
            guard frac > 0 else { return nil }
            let pct = Int((frac * 100.0).rounded())
            return TodayPastFeedSegment(id: name.lowercased(), label: "\(name) \(pct)%", fraction: frac, tone: tone)
        }
    }

    private static func formatClock(_ date: Date, calendar: Calendar) -> String {
        let f = DateFormatter()
        f.calendar = calendar
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "h:mm a"
        return f.string(from: date)
    }

    private static func formatSteps(_ value: Int) -> String {
        let f = NumberFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.numberStyle = .decimal
        return f.string(from: NSNumber(value: value)) ?? "\(value)"
    }
}

// MARK: - Circular Ring Primitive (Color-Blind Safe + Dashed Missing Track)

/// The Today dial and Week's split rings use the same 46-point view box.
struct ScorecardRingGeometry {
    let diameter: CGFloat
    var scale: CGFloat { diameter / 46 }
    var radius: CGFloat { 19 * scale }
    var stroke: CGFloat { 4.6 * scale }
}

struct TodayCircularRingDial: View {
    let model: TodayRingDisplayModel
    var diameter: CGFloat = 46
    var lineWidth: CGFloat = 4.6
    var compactText: Bool = false
    private var geometry: ScorecardRingGeometry { .init(diameter: diameter) }

    var body: some View {
        ZStack {
            if model.isDashed {
                Circle()
                    .stroke(
                        HealthV5Colors.separator,
                        style: StrokeStyle(lineWidth: lineWidth, lineCap: .butt, dash: [3.5, 4.2])
                    )
            } else {
                Circle()
                    .stroke(HealthV5Colors.separator.opacity(0.65), lineWidth: lineWidth)
                Circle()
                    .trim(from: 0, to: CGFloat(min(max(model.progress, 0), 1.0)))
                    .stroke(
                        model.tone.ringColor,
                        style: StrokeStyle(lineWidth: lineWidth, lineCap: .round)
                    )
                    .rotationEffect(.degrees(-90))
            }

            Text(model.centerValue)
                .font(.system(size: compactText ? 9.5 : (model.centerValue.count >= 4 ? 9.5 : 13), weight: .heavy, design: .default).monospacedDigit())
                .foregroundStyle(HealthV5Colors.text)
                .lineLimit(1)
                .minimumScaleFactor(0.75)
        }
        .frame(width: 2 * geometry.radius, height: 2 * geometry.radius)
        .frame(width: diameter, height: diameter)
        .accessibilityHidden(true)
    }
}

// MARK: - Asymmetric Split Hero + 170ms Sticky Compact Bar

struct TodayScorecardHeroView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let verdictHeadline: String
    let verdictTone: TodayRingVisualTone
    let reasonText: String?
    let baselineNights: Int?
    let showBaselineDots: Bool
    let showBaselineReadyBar: Bool
    let primaryActionLabel: String?
    let whyButtonLabel: String?
    let presentation: TodayTimelinePresentation
    let layoutMode: TodayHeroLayoutMode
    let isCollapsed: Bool
    let onPrimaryAction: () -> Void
    let onWhyAction: () -> Void
    let onSelectRing: (TodayRingKind) -> Void
    let onJumpToNow: () -> Void

    private var headline: String {
        presentation.hasRestActivity ? HealthV5Verdict.timeToRecover : verdictHeadline
    }

    @ViewBuilder private var restChip: some View {
        if headline == HealthV5Verdict.timeToRecover {
            let tint = WeekActivity.rest.tint
            Text("☾ Rest")
                .font(.caption2.weight(.semibold))
                .foregroundStyle(tint)
                .padding(.horizontal, 8).padding(.vertical, 3)
                .background(tint.opacity(0.1), in: Capsule())
                .overlay(Capsule().stroke(tint.opacity(0.25), lineWidth: 0.5))
                .accessibilityLabel("Rest")
                .accessibilityIdentifier("today.restChip")
        }
    }

    private var eyebrowColor: Color {
        switch verdictTone {
        case .high: HealthV5Colors.readinessHigh
        case .low: HealthV5Colors.readinessLow
        case .unavailable: HealthV5Colors.secondary
        default: HealthV5Colors.accent
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            if isCollapsed {
                compactStickyBar
                    .transition(reduceMotion ? .identity : .opacity.combined(with: .move(edge: .top)))
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("today.hero.compact")
            } else {
                expandedHeroCard
                    .transition(reduceMotion ? .identity : .opacity)
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("today.hero.expanded")
            }
        }
        .background(
            RoundedRectangle(cornerRadius: isCollapsed ? 16 : 20, style: .continuous)
                .fill(HealthV5Colors.surface)
        )
        .overlay(
            RoundedRectangle(cornerRadius: isCollapsed ? 16 : 20, style: .continuous)
                .stroke(isCollapsed ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
        )
        .animation(
            reduceMotion ? nil : .timingCurve(0.2, 0.8, 0.2, 1.0, duration: Double(TodayHeaderCollapseState.transitionDurationMs) / 1000.0),
            value: isCollapsed
        )
    }

    // MARK: - Expanded Hero

    @ViewBuilder
    private var expandedHeroCard: some View {
        if layoutMode == .stackedRingsAboveVerdict {
            VStack(alignment: .leading, spacing: 10) {
                horizontalRingsStrip
                Divider().overlay(HealthV5Colors.separator)
                verdictColumn
            }
            .padding(.horizontal, 13)
            .padding(.vertical, 12)
        } else {
            HStack(alignment: .center, spacing: 10) {
                verdictColumn
                    .frame(maxWidth: .infinity, alignment: .leading)
                verticalRingsColumn
                    .frame(width: 136)
            }
            .padding(.leading, 15)
            .padding(.trailing, 12)
            .padding(.vertical, 14)
        }
    }

    private var verdictColumn: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 4) {
                Text("✦")
                    .accessibilityHidden(true)
                Text("TRAINING ESTIMATE")
            }
            .font(.system(size: 10, weight: .bold, design: .monospaced))
            .tracking(0.6)
            .foregroundStyle(eyebrowColor)

            Text(headline)
                .font(.title2.weight(.heavy))
                .tracking(-0.5)
                .foregroundStyle(HealthV5Colors.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("today.wake.headline")
            restChip

            if let reasonText, !reasonText.isEmpty {
                Text(reasonText)
                    .font(.footnote)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("today.wake.reason")
            }

            if showBaselineReadyBar {
                HealthV5FirstWeekBar(recordedNights: 7, totalNights: 7, baselineReady: true)
                    .accessibilityIdentifier("today.wake.baselineReadyBar")
            } else if showBaselineDots, let nights = baselineNights {
                baselineDotsRow(filled: min(max(nights, 0), 7))
            }

            HStack(spacing: 12) {
                if let primaryActionLabel, !primaryActionLabel.isEmpty {
                    Button(action: onPrimaryAction) {
                        HStack(spacing: 3) {
                            Text(primaryActionLabel)
                            Text("›")
                                .accessibilityHidden(true)
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .frame(minHeight: 44)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.hero.primaryLink")
                }

                if let whyButtonLabel, !whyButtonLabel.isEmpty {
                    Button(action: onWhyAction) {
                        Text(whyButtonLabel)
                            .font(.subheadline.weight(.semibold))
                            .underline()
                            .foregroundStyle(HealthV5Colors.accent)
                            .frame(minHeight: 44)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.wake.why")
                }
            }
        }
    }

    private func baselineDotsRow(filled: Int) -> some View {
        HStack(spacing: 5) {
            ForEach(0..<7, id: \.self) { idx in
                RoundedRectangle(cornerRadius: 3, style: .continuous)
                    .fill(idx < filled ? HealthV5Colors.nightFilled : HealthV5Colors.nightEmpty)
                    .overlay(
                        RoundedRectangle(cornerRadius: 3, style: .continuous)
                            .stroke(idx < filled ? HealthV5Colors.nightFilled : HealthV5Colors.nightEmptyBorder, lineWidth: 1)
                    )
                    .frame(width: 14, height: 6)
            }
            Text("Day \(min(7, filled + 1)) of 7")
                .font(.caption2.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Baseline progress: \(filled) of 7 nights")
        .accessibilityIdentifier("today.wake.baselineDots")
    }

    private var verticalRingsColumn: some View {
        VStack(alignment: .leading, spacing: 8) {
            ringRowButton(presentation.recoveryRing)
            ringRowButton(presentation.strainRing)
            ringRowButton(presentation.sleepRing)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Three-ring scorecard")
    }

    private var horizontalRingsStrip: some View {
        HStack(alignment: .top, spacing: 6) {
            ringColumnButton(presentation.recoveryRing)
            ringColumnButton(presentation.strainRing)
            ringColumnButton(presentation.sleepRing)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Three-ring scorecard")
    }

    private func ringRowButton(_ ring: TodayRingDisplayModel) -> some View {
        Button {
            onSelectRing(ring.kind)
        } label: {
            HStack(spacing: 8) {
                TodayCircularRingDial(model: ring, diameter: 44, lineWidth: 4.5)
                VStack(alignment: .leading, spacing: 1) {
                    Text(ring.title)
                        .font(.caption.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                        .lineLimit(1)
                    Text(ring.subtitle)
                        .font(.caption2.weight(.semibold).monospacedDigit())
                        .foregroundStyle(ring.tone.subtitleColor)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(minHeight: 46)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(ring.accessibilityLabel)
        .accessibilityHint(ring.accessibilityHint)
        .accessibilityIdentifier("today.ring.\(ring.kind.rawValue)")
    }

    private func ringColumnButton(_ ring: TodayRingDisplayModel) -> some View {
        Button {
            onSelectRing(ring.kind)
        } label: {
            VStack(spacing: 4) {
                TodayCircularRingDial(model: ring, diameter: 44, lineWidth: 4.5)
                Text(ring.title)
                    .font(.caption.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)
                    .lineLimit(1)
                Text(ring.subtitle)
                    .font(.caption2.weight(.semibold).monospacedDigit())
                    .foregroundStyle(ring.tone.subtitleColor)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, minHeight: 46)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(ring.accessibilityLabel)
        .accessibilityHint(ring.accessibilityHint)
        .accessibilityIdentifier("today.ring.\(ring.kind.rawValue)")
    }

    // MARK: - Sticky Compact Bar (170 ms collapse after 42 pt scroll)

    private var compactStickyBar: some View {
        HStack(spacing: 8) {
            HStack(spacing: 4) {
                compactRingButton(presentation.recoveryRing)
                compactRingButton(presentation.strainRing)
                compactRingButton(presentation.sleepRing)
            }

            VStack(alignment: .leading, spacing: 1) {
                Text(headline)
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                restChip
                Text("\(presentation.recoveryRing.subtitle) · Strain \(presentation.strainRing.centerValue)")
                    .font(.caption2.weight(.medium).monospacedDigit())
                    .foregroundStyle(HealthV5Colors.secondary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            Button(action: onJumpToNow) {
                Text("Now")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(HealthV5Colors.accent)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 44)
                    .background(HealthV5Colors.accentSubtle, in: Capsule())
                    .overlay(Capsule().stroke(HealthV5Colors.accentBorder, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Jump back to Now.")
            .accessibilityIdentifier("today.hero.compactNow")
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .frame(minHeight: 54)
    }

    private func compactRingButton(_ ring: TodayRingDisplayModel) -> some View {
        Button {
            onSelectRing(ring.kind)
        } label: {
            TodayCircularRingDial(model: ring, diameter: 36, lineWidth: 4.0, compactText: true)
                .frame(width: 40, height: 40)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(ring.accessibilityLabel)
        .accessibilityHint(ring.accessibilityHint)
        .accessibilityIdentifier("today.compactRing.\(ring.kind.rawValue)")
    }
}

// MARK: - Ring Latest Completed Reading Detail Sheet / In-Pane View

struct TodayRingDetailContent: View {
    let detail: TodayLatestReadingDetail
    var onOpenFullHealth: (() -> Void)? = nil
    var onOpenSleepGoal: (() -> Void)? = nil
    var onClose: (() -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(detail.title)
                        .font(.title3.weight(.heavy).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.text)
                        .accessibilityIdentifier("today.ringDetail.title")
                    Text(detail.readingTimestampLabel)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("today.ringDetail.timestamp")
                }
                Spacer(minLength: 4)
                if let onClose {
                    Button(action: onClose) {
                        Image(systemName: "xmark")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .frame(width: 44, height: 44)
                            .background(HealthV5Colors.raised, in: Circle())
                            .overlay(Circle().stroke(HealthV5Colors.separator, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close detail")
                    .accessibilityIdentifier("today.ringDetail.close")
                }
            }

            Text(detail.summary)
                .font(.subheadline)
                .foregroundStyle(HealthV5Colors.secondary)
                .fixedSize(horizontal: false, vertical: true)

            if detail.kind == .recovery, let score = detail.recoveryScore {
                let band: HealthV5ReadinessBand = score >= 75 ? .high : (score >= 55 ? .steady : .lower)
                HealthV5ReadinessGauge(
                    score: score,
                    band: band,
                    usualRange: detail.recoveryUsualRange,
                    usualMedian: detail.recoveryUsualMedian,
                    buildingNights: nil,
                    justReachedBaseline: false,
                    unavailableCaption: nil
                )
                .accessibilityIdentifier("today.ringDetail.recoveryGauge")
            }

            if !detail.sleepStageSegments.isEmpty {
                TodaySegmentBar(segments: detail.sleepStageSegments, height: 12)
            }

            VStack(spacing: 8) {
                ForEach(detail.rows) { row in
                    HStack(spacing: 8) {
                        if let badge = row.badge {
                            Text(badge)
                                .font(.caption2.weight(.bold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.accent)
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(HealthV5Colors.accentSubtle, in: RoundedRectangle(cornerRadius: 5, style: .continuous))
                        }
                        Text(row.label)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                        Spacer(minLength: 8)
                        Text(row.value)
                            .font(.caption.weight(.semibold).monospacedDigit())
                            .foregroundStyle(detail.kind == .strain ? HealthV5Colors.accent : HealthV5Colors.secondary)
                            .multilineTextAlignment(.trailing)
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 9)
                    .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(HealthV5Colors.separator, lineWidth: 1))
                }

                if detail.kind == .strain, let total = detail.strainTotalFormatted {
                    HStack {
                        Text("Total daily strain")
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                        Spacer()
                        Text(total)
                            .font(.subheadline.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.accent)
                            .accessibilityIdentifier("today.ringDetail.strainTotal")
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 10)
                    .background(HealthV5Colors.accentSubtle, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(HealthV5Colors.accentBorder, lineWidth: 1))
                }
            }

            HStack(spacing: 12) {
                if detail.kind == .sleep, let onOpenSleepGoal {
                    Button("Adjust sleep goal", action: onOpenSleepGoal)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .frame(minHeight: 40)
                        .buttonStyle(.plain)
                }
                Spacer(minLength: 0)
                if let onOpenFullHealth {
                    Button(action: onOpenFullHealth) {
                        HStack(spacing: 3) {
                            Text("Open in Health")
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.bold))
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .frame(minHeight: 40)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.ringDetail.openHealth")
                }
            }

            if !detail.footerNote.isEmpty {
                Text(detail.footerNote)
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.ringDetail.\(detail.kind.rawValue)")
    }
}

/// Reusable horizontal multi-segment bar for sleep stages and HR zones Z1–Z5.
struct TodaySegmentBar: View {
    let segments: [TodayPastFeedSegment]
    var height: CGFloat = 8

    var body: some View {
        GeometryReader { geo in
            let gap: CGFloat = 2
            let usable = max(0, geo.size.width - gap * CGFloat(max(segments.count - 1, 0)))
            HStack(spacing: gap) {
                ForEach(segments) { seg in
                    RoundedRectangle(cornerRadius: 2.5, style: .continuous)
                        .fill(seg.tone.color)
                        .frame(width: max(3, usable * CGFloat(seg.fraction)), height: height)
                }
            }
        }
        .frame(height: height)
        .accessibilityHidden(true)
    }
}
