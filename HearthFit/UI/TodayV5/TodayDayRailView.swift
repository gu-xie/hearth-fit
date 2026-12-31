import SwiftUI

enum TodayV5InspectorSelection: Hashable, Sendable {
    case workoutControls
    case tomorrowPreview
    case postWorkoutSummary
    case bedtime
    case triage
    case readiness
    case sleep
}

enum TodayBedtimeFormatter {
    /// Computes target bedtime from wake time minus global sleep goal so slider
    /// edits update the bedtime token live across Day Rail and Bedtime Sheet.
    static func targetTimeText(for bedtime: HealthV5BedtimeSummary) -> String {
        guard bedtime.targetTimeText != nil else { return "—" }
        guard let wakeMinutes = parseClockMinutes(bedtime.wakeTimeText) else {
            return bedtime.targetTimeText ?? "—"
        }
        let targetMinutes = (wakeMinutes - bedtime.sleepGoal.minutes + 1440) % 1440
        return formatClockLowercase(minutes: targetMinutes)
    }

    static func splitClock(_ text: String?) -> (main: String, sub: String) {
        guard let text, !text.isEmpty, text != "—" else {
            return ("—", "Wake")
        }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let upper = trimmed.uppercased()
        if upper.hasSuffix(" AM") {
            return (String(trimmed.dropLast(3)), "AM")
        }
        if upper.hasSuffix(" PM") {
            return (String(trimmed.dropLast(3)), "PM")
        }
        return (trimmed, "")
    }

    private static func parseClockMinutes(_ text: String?) -> Int? {
        guard let text else { return nil }
        let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: " ")
        guard parts.count == 2 else { return nil }
        let hm = parts[0].split(separator: ":")
        guard hm.count == 2, let rawHour = Int(hm[0]), let minute = Int(hm[1]),
              (1...12).contains(rawHour), (0...59).contains(minute) else {
            return nil
        }
        let meridiem = parts[1].uppercased()
        var hour = rawHour % 12
        if meridiem == "PM" { hour += 12 }
        return hour * 60 + minute
    }

    private static func formatClockLowercase(minutes: Int) -> String {
        let wrapped = ((minutes % 1440) + 1440) % 1440
        let hour24 = wrapped / 60
        let minute = wrapped % 60
        let meridiem = hour24 >= 12 ? "pm" : "am"
        let hour12 = (hour24 % 12 == 0) ? 12 : (hour24 % 12)
        return String(format: "%d:%02d %@", hour12, minute, meridiem)
    }
}

/// Chronological Health v5 Today Day Rail.
/// Matches v5 Morning, Expanded Workout Controls, First Week (Days 1-7 + Night 7 Ready),
/// 5 Edge Days (Rest, Two Workouts, Missed, Travel, 3+ Alerts), Evening Mode, and AX3.
struct TodayDayRailView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(OnboardingV2Store.self) private var onboarding
    @Environment(AccountVaultController.self) private var accountVault
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let gym: Gym
    var wide: Bool = false
    var selectedInspector: TodayV5InspectorSelection? = nil
    var onSelectInspector: ((TodayV5InspectorSelection) -> Void)? = nil
    var onOpenWhy: ((HealthV5Metric) -> Void)? = nil
    var onOpenFullWorkout: () -> Void = {}
    var onOpenTomorrow: () -> Void = {}
    var onOpenEffortRating: ((HealthV5WorkoutEffortItem) -> Void)? = nil
    var onInlineToast: ((String, (() -> Void)?) -> Void)? = nil

    @State private var containerWidth: CGFloat = 393
    @State private var missedBackupTomorrow: HealthV5TomorrowPlan? = nil
    @State private var showingCardioRecordNotice = false
    @State private var accountSheetMode: AccountConnectionSheetMode? = nil
    @State private var quickLogExpanded = false
    @State private var quickLogReps: Int = 10
    @State private var notificationScheduler = MorningNotificationScheduler(
        client: UserNotificationMorningClient()
    )

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }
    private var isNarrowContainer: Bool {
        containerWidth < HealthV5Layout.narrowPhoneBreakpoint || dynamicTypeSize.isAccessibilitySize || wide
    }

    private func isEvening(at liveDate: Date) -> Bool {
        healthV5.effectiveDayMode(at: liveDate) == .evening
    }

    private func isMorning(at liveDate: Date) -> Bool {
        healthV5.effectiveDayMode(at: liveDate) == .morning
    }

    private func foldWake(at liveDate: Date) -> Bool {
        if !wide && healthV5.workoutExpandedOnRail {
            return true
        }
        return isEvening(at: liveDate) && !healthV5.isWakeCardExpandedInEvening(at: liveDate)
    }

    private var displayBedtimeText: String {
        TodayBedtimeFormatter.targetTimeText(for: snapshot.bedtime)
    }

    private var isFirstWeekBuilding: Bool {
        snapshot.readinessBand == .building && snapshot.readiness.effectiveScore == nil
    }

    private var isEffectiveRestDay: Bool {
        snapshot.isEffectiveRestDay(dayPlanOverride: store.activeDayPlanOverride)
    }

    private var effectiveWakeHeadline: String {
        snapshot.effectiveWakeHeadline(dayPlanOverride: store.activeDayPlanOverride)
    }

    private func dateSubtitle(at liveDate: Date) -> String {
        let mode = healthV5.effectiveDayMode(at: liveDate)
        if isFirstWeekBuilding {
            let dayNumber = min(max(snapshot.readiness.recordedNights + 1, 1), 7)
            return "Day \(dayNumber) · \(mode.label)"
        }
        let dateText = healthV5.headerDateText(at: liveDate)
        if let travel = snapshot.travelNotice {
            return "\(dateText) · \(travel.cityName) (\(travel.offsetText))"
        }
        return "\(dateText) · \(mode.label)"
    }

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { context in
            let liveDate = healthV5.resolvedLiveDate(timelineDate: context.date)
            let evening = isEvening(at: liveDate)
            let morning = isMorning(at: liveDate)
            let nowTime = healthV5.nowTimeText(at: liveDate)

            VStack(alignment: .leading, spacing: 14) {
                todayHeader(at: liveDate)

                DayRailSpineContainer {
                    wakeStop(at: liveDate)
                    systemStatusBanners

                    if morning {
                        DayRailNowDivider(timeText: nowTime)
                            .accessibilityIdentifier("today.nowDivider.morning")
                    }

                    workoutStop(isEvening: evening)

                    if let secondWorkout = snapshot.railWorkout?.secondWorkout {
                        secondWorkoutStop(secondWorkout)
                    }

                    // Onboarding v2: Pending approval card sits strictly AFTER Wake & Workout.
                    if case .awaitingApproval(let pending) = accountVault.phase,
                       !onboarding.pendingApprovalCardDismissed {
                        pendingApprovalRailStop(pending)
                    }

                    // Onboarding v2: One-time upgrade card for existing manually paired users only.
                    if onboarding.shouldShowUpgradeLinkGoogleCard {
                        upgradeLinkGoogleRailStop
                    }

                    // Polish #2 & Above-the-Fold Rule:
                    // First-Morning Reminder Prompt MUST render strictly AFTER the Planned Workout stop
                    // and ONLY during morning mode (never at night).
                    if healthV5.shouldShowMorningReminderPrompt(at: liveDate) {
                        morningReminderPromptStop
                    }

                    if !snapshot.alerts.isEmpty {
                        pmAlertsStop
                    }

                    if evening {
                        DayRailNowDivider(timeText: nowTime)
                            .accessibilityIdentifier("today.nowDivider.evening")
                    }

                    bedtimeStop(isEvening: evening)

                    if let tomorrow = effectiveTomorrowPlan {
                        tomorrowStop(tomorrow)
                    } else {
                        emptyTomorrowStop
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 10)
            .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(
            GeometryReader { geo in
                Color.clear
                    .onAppear { containerWidth = geo.size.width }
                    .onChange(of: geo.size.width) { _, newWidth in
                        if newWidth > 0 { containerWidth = newWidth }
                    }
            }
        )
        .alert("Cardio", isPresented: $showingCardioRecordNotice) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(HealthV5Copy.cardioRecordNotice)
        }
        .sheet(item: $accountSheetMode) { mode in
            AccountVaultSheet(initialMode: mode)
        }
    }

    // MARK: - Header

    private func todayHeader(at liveDate: Date) -> some View {
        HealthV5AdaptiveRow(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(dateSubtitle(at: liveDate))
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .accessibilityIdentifier("today.dateSubtitle")
                Text("Today")
                    .font(.title.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("today.title")
            }
        } trailing: {
            if healthV5.reminderEnabled {
                HStack(spacing: 5) {
                    Image(systemName: "bell.fill")
                        .font(.caption2.weight(.semibold))
                    Text(healthV5.reminderBackupTime.displayLabel)
                        .font(.caption.weight(.semibold).monospacedDigit())
                }
                .foregroundStyle(HealthV5Colors.accent)
                .accessibilityIdentifier("today.reminderEnabledBadge")
            }
        }
    }

    // MARK: - System Status Banners (Sync Error / Offline / Permission / Travel / Empty)

    @ViewBuilder
    private var systemStatusBanners: some View {
        if let syncError = snapshot.trainingSyncError, !syncError.isEmpty {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.dangerBorder,
                background: HealthV5Colors.dangerSubtle,
                padding: 12
            ) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("Sync paused")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.danger)
                    Text(syncError)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("today.banner.syncError")
        }

        if snapshot.connection == .offline {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.cautionBorder,
                background: HealthV5Colors.cautionSubtle,
                padding: 12
            ) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("Mac offline · \(snapshot.statusLabel)")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.caution)
                    Text("Showing saved readings. Any duplicate choices will sync when back online.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("today.banner.offline")
        }

        if snapshot.connection == .permissionMissing {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.cautionBorder,
                background: HealthV5Colors.cautionSubtle,
                padding: 12
            ) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Image(systemName: "lock.fill")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.caution)
                        Text("Sleep and heartbeat access is off")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.caution)
                    }
                    Text("Allow read-only access in Apple Health. Hearth Fit never writes back.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("today.banner.permission")
        }

        if let travel = snapshot.travelNotice {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.travelBorder,
                background: HealthV5Colors.travelBg,
                padding: 12
            ) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Image(systemName: "globe")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                        Text(travel.bannerTitle)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Text("Wake and bedtime are adjusting to your local clock. No data lost.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(HealthV5Accessibility.travelBannerLabel(
                offsetText: travel.offsetText,
                cityName: travel.cityName
            ))
            .accessibilityIdentifier("today.banner.travel")
        }

        if snapshot.connection == .notLinked && !onboarding.shouldSuppressConnectionPrompts {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.accentBorder,
                background: HealthV5Colors.surface,
                padding: 12
            ) {
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(HealthV5Copy.notLinkedStatus)
                            .font(.caption.weight(.bold))
                            .foregroundStyle(HealthV5Colors.accent)
                        Text("Connect your Mac mini")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                        Text("Reads Apple Watch and workout history locally. No subscription, no deleted originals.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    WrapLayout(spacing: 8, lineSpacing: 8) {
                        Button {
                            accountSheetMode = .automaticAutoSignIn
                        } label: {
                            Label("Sign in with Google", systemImage: "person.badge.key.fill")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(Brand.onAccent)
                                .padding(.horizontal, 12)
                                .frame(minHeight: 40)
                                .background(Brand.accent, in: Plate(cut: 6))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.banner.signInWithGoogle")

                        Button {
                            accountSheetMode = .manual
                        } label: {
                            Label("Pair with code", systemImage: "qrcode")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .padding(.horizontal, 12)
                                .frame(minHeight: 40)
                                .background(HealthV5Colors.raised, in: Plate(cut: 6))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.banner.manualPair")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.banner.empty")
        }
    }

    // MARK: - STOP 1: Wake

    private func wakeStop(at liveDate: Date) -> some View {
        let clock = TodayBedtimeFormatter.splitClock(snapshot.wakeTimeText)
        let wakeTint = HealthV5Colors.markerAccent(for: snapshot.readinessBand)
        let wakeReason = wakeReasonLine
        let evening = isEvening(at: liveDate)
        let morning = isMorning(at: liveDate)
        let folded = foldWake(at: liveDate)

        return DayRailStopRow(
            timeText: clock.main,
            subTimeText: clock.sub.isEmpty ? nil : clock.sub,
            nodeTint: wakeTint,
            isHollow: folded
        ) {
            VStack(alignment: .leading, spacing: 6) {
                // Kicker row: Wake · Training estimate + Badge + Why? (Polish #1)
                let wakeKickerTrailing = WrapLayout(spacing: 6, lineSpacing: 4) {
                    HealthV5ReadinessBadge(band: snapshot.readinessBand)
                        .accessibilityIdentifier("today.wake.badge")

                    if let whyTitle = snapshot.readinessWhyButtonLabel {
                        Button {
                            if let onOpenWhy {
                                onOpenWhy(.readiness)
                            } else {
                                healthV5.openWhy(.readiness)
                            }
                        } label: {
                            HStack(spacing: 3) {
                                Text(whyTitle)
                                Image(systemName: "chevron.right")
                                    .font(.caption2.weight(.bold))
                            }
                            .font(.caption.weight(.semibold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.accent)
                            .frame(minHeight: 28)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.wake.why")
                    }
                }
                if wide {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Wake · Training estimate")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        wakeKickerTrailing
                    }
                } else {
                    HealthV5AdaptiveRow(spacing: 6) {
                        Text("Wake · Training estimate")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        wakeKickerTrailing
                    }
                }

                if folded {
                    foldedWakeCard(reason: wakeReason, isEvening: evening, liveDate: liveDate)
                } else {
                    expandedWakeCard(reason: wakeReason, isMorning: morning)
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.wakeStopLabel(
                wakeTimeText: snapshot.wakeTimeText,
                verdict: effectiveWakeHeadline,
                score: snapshot.readiness.effectiveScore,
                band: snapshot.readinessBand,
                reasonText: wakeReason
            ))
            .accessibilityIdentifier("today.stop.wake")
        }
    }

    private func foldedWakeCard(reason: String?, isEvening: Bool, liveDate: Date) -> some View {
        Button {
            withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                if !wide && healthV5.workoutExpandedOnRail {
                    healthV5.workoutExpandedOnRail = false
                } else if isEvening {
                    healthV5.toggleEveningWakeCardExpanded(at: liveDate)
                }
            }
        } label: {
            HealthV5ChamferCard(cut: 8, padding: 12) {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(effectiveWakeHeadline)
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                        let scoreText = snapshot.readiness.effectiveScore.map(String.init) ?? "—"
                        let detail = reason.map { "Readiness \(scoreText) · \($0)" } ?? "Readiness \(scoreText)"
                        Text(detail)
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 4)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.control)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("today.wake.folded")
    }

    private func expandedWakeCard(reason: String?, isMorning: Bool) -> some View {
        let tintOverlay: Color? = {
            guard isMorning else { return nil }
            return snapshot.readinessBand == .lower ? HealthV5Colors.morningWarm : HealthV5Colors.morningTint
        }()
        let border = (wide && selectedInspector == .readiness)
            ? HealthV5Colors.accentBorder
            : HealthV5Colors.separator

        return HealthV5ChamferCard(
            cut: 8,
            borderColor: border,
            background: HealthV5Colors.surface,
            tintOverlay: tintOverlay,
            padding: 14
        ) {
            VStack(alignment: .leading, spacing: 10) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(effectiveWakeHeadline)
                        .font(.title2.weight(.bold))
                        .tracking(-0.4)
                        .foregroundStyle(HealthV5Colors.text)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("today.wake.headline")

                    if let reason, !reason.isEmpty {
                        Text(reason)
                            .font(.subheadline)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("today.wake.reason")
                    }
                }

                // Night 7 Ready one-time badge above the first calculated gauge
                if snapshot.readiness.justReachedBaseline && snapshot.readiness.recordedNights >= 7 {
                    HealthV5FirstWeekBar(
                        recordedNights: 7,
                        totalNights: 7,
                        baselineReady: true
                    )
                    .accessibilityIdentifier("today.wake.baselineReadyBar")
                }

                HealthV5ReadinessGauge(
                    score: snapshot.readiness.effectiveScore,
                    band: snapshot.readinessBand,
                    usualRange: snapshot.readiness.usualRange,
                    usualMedian: snapshot.readiness.usualMedian,
                    buildingNights: snapshot.readinessBand == .building ? snapshot.readiness.clampedBuildingNights : nil,
                    justReachedBaseline: snapshot.readiness.justReachedBaseline,
                    unavailableCaption: snapshot.readiness.missingReasonsText ?? (snapshot.connection == .notLinked ? "No score" : nil)
                )
                .accessibilityIdentifier("today.wake.gauge")

                if isFirstWeekBuilding {
                    Text(HealthV5Copy.firstWeekExplainer)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                #if DEBUG
                if isFirstWeekBuilding && snapshot.readiness.recordedNights == 6 {
                    Button {
                        withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                            let existingRail = healthV5.snapshot.railWorkout
                            var ready = HealthV5DebugFixtures.snapshot(for: .day7Ready)
                            if let existingRail {
                                ready.railWorkout = existingRail
                            }
                            healthV5.snapshot = ready
                        }
                    } label: {
                        Text("Preview 7th night arriving → Baseline ready")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                            .multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 10)
                            .frame(maxWidth: .infinity, minHeight: 40)
                            .background(HealthV5Colors.raised, in: Plate(cut: 6))
                            .overlay(Plate(cut: 6).stroke(HealthV5Colors.separator, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.wake.simulateNight7")
                }
                #endif

                HealthV5AdaptiveRow(spacing: 8) {
                    Text(wakeFooterSummary)
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                } trailing: {
                    Button {
                        if wide, let onSelectInspector {
                            onSelectInspector(.readiness)
                        } else {
                            healthV5.openDetail(.readiness)
                        }
                    } label: {
                        HStack(spacing: 3) {
                            Text("Body details")
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.bold))
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .frame(minHeight: 28)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.wake.bodyDetails")
                }
            }
        }
    }

    private var wakeReasonLine: String? {
        if isFirstWeekBuilding {
            let subtitle = snapshot.readiness.firstWeekSubtitle ?? "Baseline building"
            if let primarySleep = snapshot.primarySleepSelection {
                return "\(subtitle) · Slept \(primarySleep.primary.formattedAsleep) last night"
            }
            if let reason = snapshot.sleepUnavailableReason, !reason.isEmpty {
                return "\(subtitle) · \(reason)"
            }
            return "\(subtitle) · \(HealthV5Copy.waitingForFirstNight)"
        }
        if isEffectiveRestDay {
            if let summary = snapshot.readiness.reasonSummary, !summary.isEmpty {
                return "Scheduled day off · \(summary.lowercased())"
            }
            return "Scheduled day off"
        }
        return snapshot.readiness.reasonSummary ?? snapshot.readiness.missingReasonsText
    }

    private var wakeFooterSummary: String {
        let scorePart = snapshot.readiness.effectiveScore.map(String.init) ?? "—"
        if isFirstWeekBuilding {
            if let sleep = snapshot.primarySleepSelection?.primary.formattedAsleep {
                return "Readiness \(scorePart) · Sleep \(sleep)"
            }
            let sleepStatus = snapshot.sleepUnavailableReason ?? HealthV5Copy.waitingForFirstNight
            return "Readiness \(scorePart) · Sleep \(sleepStatus)"
        }
        return "Readiness \(scorePart) · Not medical advice"
    }

    // MARK: - STOP 2: Workout (8:00 AM / Rest Day / Missed / Completed)

    @ViewBuilder
    private func workoutStop(isEvening: Bool) -> some View {
        let rail = effectiveRailWorkout
        let isTwoWorkouts = rail.secondWorkout != nil
        let isCompleted = (snapshot.railWorkout != nil && isEvening) || isTwoWorkouts

        if isEffectiveRestDay && !healthV5.workoutExpandedOnRail {
            restDayStop(rail)
        } else if rail.isMissed {
            missedWorkoutStop(rail)
        } else if isCompleted {
            completedWorkoutStop(rail)
        } else {
            plannedWorkoutStop(rail)
        }
    }

    private var effectiveTomorrowPlan: HealthV5TomorrowPlan? {
        snapshot.railWorkout?.tomorrowPlan ?? store.realTomorrowPlan
    }

    private var effectiveRailWorkout: HealthV5RailWorkoutSummary {
        if let override = store.activeDayPlanOverride {
            switch override {
            case .rest:
                return HealthV5RailWorkoutSummary(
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
                    tomorrowPlan: effectiveTomorrowPlan
                )
            case .cardio:
                return HealthV5RailWorkoutSummary(
                    timeText: "8:00 AM",
                    title: "Cardio",
                    modeLabel: "Cardio",
                    durationMinutes: 0,
                    totalSets: 0,
                    volumeText: "",
                    isRestDay: false,
                    isMissed: false,
                    movedToTomorrow: false,
                    secondWorkout: nil,
                    tomorrowPlan: effectiveTomorrowPlan
                )
            }
        }
        if let rail = snapshot.railWorkout {
            return rail
        }
        let duration = store.timing?.estimatedMinutes ?? 0
        let sets = store.plannedWorkingSetCount ?? 0
        let title = store.realPlanTitle ?? "—"
        let volume = store.exercises.isEmpty ? "—" : "\(store.exercises.count) exercises"
        return HealthV5RailWorkoutSummary(
            timeText: "8:00 AM",
            title: title,
            modeLabel: store.split == .light ? "Light" : "Normal",
            durationMinutes: duration,
            totalSets: sets,
            volumeText: volume,
            isRestDay: false,
            isMissed: false,
            movedToTomorrow: false,
            secondWorkout: nil,
            tomorrowPlan: store.realTomorrowPlan
        )
    }

    private func restDayStop(_ rail: HealthV5RailWorkoutSummary) -> some View {
        DayRailStopRow(
            timeText: "Day",
            subTimeText: "Off",
            nodeTint: HealthV5Colors.secondary,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Scheduled day off")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text("Active recovery")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, padding: 14) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Rest Day")
                            .font(.headline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                        Text("Active recovery · Walk, stretch, or stay off your feet.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)

                        Button {
                            if wide, let onSelectInspector {
                                onSelectInspector(.workoutControls)
                            } else {
                                withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                                    healthV5.workoutExpandedOnRail = true
                                }
                            }
                        } label: {
                            HStack(spacing: 4) {
                                Text("Log workout anyway")
                                Image(systemName: "chevron.right")
                                    .font(.caption2.weight(.bold))
                            }
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .frame(minHeight: 36)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.rest.logAnyway")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.restDayStopLabel())
            .accessibilityIdentifier("today.stop.restDay")
        }
    }

    private func missedWorkoutStop(_ rail: HealthV5RailWorkoutSummary) -> some View {
        let clock = TodayBedtimeFormatter.splitClock(rail.timeText)
        return DayRailStopRow(
            timeText: clock.main,
            subTimeText: clock.sub.isEmpty ? nil : clock.sub,
            nodeTint: HealthV5Colors.secondary,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Planned workout")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text("Skipped · No problem")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("\(rail.title) · Skipped")
                                .font(.headline.weight(.bold))
                                .foregroundStyle(HealthV5Colors.text)
                            Text(
                                rail.movedToTomorrow
                                    ? "Moved to tomorrow (Thursday). No penalty."
                                    : "Skipped · No problem. Pick up whenever you are ready."
                            )
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        }

                        if rail.movedToTomorrow {
                            HealthV5AdaptiveRow(spacing: 8) {
                                Text("\(rail.title) is now lined up for tomorrow")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.accent)
                            } trailing: {
                                Button("Undo") {
                                    undoMoveMissedToTomorrow()
                                }
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .frame(minWidth: 44, minHeight: 36)
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("today.missed.undoMove")
                            }
                        } else {
                            WrapLayout(spacing: 10, lineSpacing: 8) {
                                HealthV5CompactActionButton(title: "Move to tomorrow", emphasis: .secondary) {
                                    missedBackupTomorrow = rail.tomorrowPlan
                                    healthV5.moveMissedWorkoutToTomorrow()
                                }
                                .accessibilityIdentifier("today.missed.moveToTomorrow")

                                Button {
                                    healthV5.snapshot.railWorkout?.isMissed = false
                                    healthV5.snapshot.railWorkout?.movedToTomorrow = false
                                } label: {
                                    HStack(spacing: 4) {
                                        Text("Log anyway")
                                        Image(systemName: "chevron.right")
                                            .font(.caption2.weight(.bold))
                                    }
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.accent)
                                    .frame(minHeight: 38)
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("today.missed.logAnyway")
                            }
                        }
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.missedWorkoutStopLabel(
                timeText: rail.timeText,
                planName: rail.title
            ))
            .accessibilityIdentifier("today.stop.missedWorkout")
        }
    }

    private func completedWorkoutStop(_ rail: HealthV5RailWorkoutSummary) -> some View {
        let clock = TodayBedtimeFormatter.splitClock(rail.timeText)
        let pushWorkout = snapshot.activityLoad.workouts.first { $0.category == .lifting }
        let loadValue = pushWorkout?.load ?? (Double(rail.durationMinutes) * 5.0 / 5.0)
        let effortText = pushWorkout?.effortBadgeText ?? "5/10"
        let effortCTA = (pushWorkout?.isDefaultEffort ?? true) ? "How hard did it feel?" : "Edit rating"
        let border = (wide && selectedInspector == .postWorkoutSummary)
            ? HealthV5Colors.accentBorder
            : HealthV5Colors.separator

        return DayRailStopRow(
            timeText: clock.main,
            subTimeText: clock.sub.isEmpty ? nil : clock.sub,
            nodeTint: HealthV5Colors.success,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Completed workout")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text(String(format: "+%.1f load", loadValue))
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, borderColor: border, padding: 14) {
                    VStack(alignment: .leading, spacing: 8) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            HStack(spacing: 6) {
                                Text(rail.title)
                                    .font(.headline.weight(.bold))
                                    .foregroundStyle(HealthV5Colors.text)
                                Image(systemName: "checkmark")
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(HealthV5Colors.success)
                                    .accessibilityHidden(true)
                            }
                        } trailing: {
                            Button {
                                if wide, let onSelectInspector {
                                    onSelectInspector(.postWorkoutSummary)
                                } else {
                                    healthV5.openDetail(.postWorkout)
                                }
                            } label: {
                                HStack(spacing: 3) {
                                    Text("Summary")
                                    Image(systemName: "chevron.right")
                                        .font(.caption2.weight(.bold))
                                }
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .frame(minHeight: 28)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.workout.summary")
                        }

                        Text("\(rail.durationMinutes) min · \(rail.totalSets) sets · \(rail.volumeText)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)

                        if let pushWorkout {
                            Button {
                                onOpenEffortRating?(pushWorkout)
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Workout effort rating: \(effortText) ·")
                                        .foregroundStyle(HealthV5Colors.secondary)
                                    Text(effortCTA)
                                        .fontWeight(.semibold)
                                        .foregroundStyle(HealthV5Colors.accent)
                                }
                                .font(.caption.monospacedDigit())
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.workout.effortCTA")
                        }
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.stop.completedWorkout")
        }
    }

    private func plannedWorkoutStop(_ rail: HealthV5RailWorkoutSummary) -> some View {
        let clock = TodayBedtimeFormatter.splitClock(rail.timeText)
        let isExpanded = !wide && healthV5.workoutExpandedOnRail
        let isUserCardio = store.activeDayPlanOverride == .cardio
        let isCardio = isUserCardio || rail.modeLabel.lowercased() == "cardio"
        let showLighterOffer = !isCardio
            && !rail.isRestDay
            && store.activeDayPlanOverride == nil
            && snapshot.lighterSwap.isEligible(readinessBand: snapshot.readinessBand)
            && !snapshot.lighterSwap.isApplied
            && store.log.active == nil
        let showLighterActive = !isCardio
            && !rail.isRestDay
            && store.activeDayPlanOverride == nil
            && snapshot.lighterSwap.isApplied
        let hasFixtureRail = snapshot.railWorkout != nil && store.activeDayPlanOverride == nil
        let hasRealPlanMetrics = hasFixtureRail || store.plannedWorkingSetCount != nil
        let displayDurationMinutes: Int = {
            if isUserCardio { return 0 }
            guard isCardio else { return rail.durationMinutes }
            if rail.title.localizedCaseInsensitiveContains("20-min") { return 20 }
            if rail.title.localizedCaseInsensitiveContains("30-min") { return 30 }
            return rail.durationMinutes
        }()
        let displayTotalSets: Int = {
            if isUserCardio { return 0 }
            if isCardio {
                return rail.totalSets > 0 ? rail.totalSets : (hasFixtureRail ? 3 : 0)
            }
            return rail.totalSets
        }()
        let displayVolumeText: String = {
            if isUserCardio { return "Record it on your watch or Peloton — it'll merge here" }
            guard isCardio else { return rail.volumeText }
            if rail.title.localizedCaseInsensitiveContains("walk") {
                return "\(displayDurationMinutes) min steady walk"
            }
            if displayDurationMinutes > 0 {
                return "\(displayDurationMinutes) min steady effort"
            }
            return "—"
        }()
        let statsLine: String = {
            if rail.isRestDay { return "Active recovery" }
            if isUserCardio { return "Record it on your watch or Peloton — it'll merge here" }
            guard hasRealPlanMetrics else { return "—" }
            if isCardio && displayDurationMinutes == 0 && displayTotalSets == 0 {
                return "—"
            }
            var parts: [String] = []
            if displayDurationMinutes > 0 { parts.append("\(displayDurationMinutes) min") }
            if displayTotalSets > 0 { parts.append("\(displayTotalSets) sets") }
            if !displayVolumeText.isEmpty && displayVolumeText != "—" { parts.append(displayVolumeText) }
            return parts.isEmpty ? "—" : parts.joined(separator: " · ")
        }()
        let kickerTrailingText: String = {
            if rail.isRestDay { return "Day off" }
            if isUserCardio { return "Cardio" }
            guard hasRealPlanMetrics, displayTotalSets > 0 else { return "—" }
            return "0 of \(displayTotalSets) sets"
        }()
        let border = (wide && selectedInspector == .workoutControls)
            ? HealthV5Colors.accentBorder
            : HealthV5Colors.separator

        return DayRailStopRow(
            timeText: clock.main,
            subTimeText: clock.sub.isEmpty ? nil : clock.sub,
            nodeTint: HealthV5Colors.push,
            isHollow: !isExpanded
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Workout · \(rail.modeLabel)")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text(kickerTrailingText)
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("today.workout.setCount")
                }

                HealthV5ChamferCard(cut: 8, borderColor: border, padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        // Polish #3:
                        // On 393px screens, Duo 45% leading pane (~360px), and AX3,
                        // stack Customize cleanly BELOW the full-width workout stats so stats never squeeze!
                        if isNarrowContainer {
                            VStack(alignment: .leading, spacing: 6) {
                                HealthV5AdaptiveRow(spacing: 8) {
                                    Button {
                                        toggleWorkoutControls()
                                    } label: {
                                        Text(rail.title)
                                            .font(.headline.weight(.bold))
                                            .foregroundStyle(HealthV5Colors.text)
                                            .multilineTextAlignment(.leading)
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityIdentifier("today.workout.titleButton")
                                } trailing: {
                                    fullViewLinkButton
                                }

                                Text(statsLine)
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                                    .accessibilityIdentifier("today.workout.stats")

                                HStack(spacing: 8) {
                                    customizeToggleButton(isExpanded: isExpanded)
                                    Spacer(minLength: 0)
                                }
                                .padding(.top, 2)
                            }
                        } else {
                            HStack(alignment: .top, spacing: 10) {
                                Button {
                                    toggleWorkoutControls()
                                } label: {
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(rail.title)
                                            .font(.headline.weight(.bold))
                                            .foregroundStyle(HealthV5Colors.text)
                                        Text(statsLine)
                                            .font(.caption.monospacedDigit())
                                            .foregroundStyle(HealthV5Colors.secondary)
                                            .accessibilityIdentifier("today.workout.stats")
                                    }
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("today.workout.titleButton")

                                Spacer(minLength: 6)

                                HStack(spacing: 8) {
                                    customizeToggleButton(isExpanded: isExpanded)
                                    fullViewLinkButton
                                }
                            }
                        }

                        // Non-binding Use lighter plan card (low readiness + unstarted auto plan only)
                        if showLighterOffer {
                            lighterPlanOfferCard(planTitle: rail.title)
                        } else if showLighterActive {
                            lighterPlanActiveBar(planTitle: rail.title)
                        }

                        // 1-tap inline workout controls on compact iPhone
                        if isExpanded {
                            Divider().overlay(HealthV5Colors.separator)
                            TodayWorkoutControlsView(
                                gym: gym,
                                wide: false,
                                onInlineToast: onInlineToast
                            )
                        }

                        // Primary workout actions (Start / Resume / Log workout + Day 1 Bodyweight Quick Set)
                        if !rail.isRestDay {
                            if store.needsWeights,
                               !isCardio,
                               store.log.active == nil,
                               let candidate = store.quickLogCandidate,
                               candidate.isBodyweight {
                                bodyweightQuickLogSection(candidate: candidate)
                            }

                            WrapLayout(spacing: 10, lineSpacing: 8) {
                                HealthV5CompactActionButton(
                                    title: primaryWorkoutButtonTitle,
                                    emphasis: .secondary,
                                    minHeight: 40
                                ) {
                                    if isCardio {
                                        showingCardioRecordNotice = true
                                    } else if store.log.active != nil {
                                        // Active workout view takes over at RootView
                                    } else if store.needsWeights {
                                        onOpenFullWorkout()
                                    } else {
                                        store.start()
                                    }
                                }
                                .accessibilityIdentifier("today.workout.start")

                                Button("Log workout") {
                                    if isCardio {
                                        showingCardioRecordNotice = true
                                    } else {
                                        onOpenFullWorkout()
                                    }
                                }
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.secondary)
                                .frame(minHeight: 40)
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("today.workout.logWorkout")
                            }

                            if let nextLine = nextExercisePreviewLine(for: rail) {
                                Text(nextLine)
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.workoutStopLabel(
                timeText: rail.timeText,
                planName: rail.title,
                modeLabel: rail.modeLabel,
                durationMinutes: displayDurationMinutes,
                totalSets: displayTotalSets,
                volumeText: displayVolumeText,
                isExpanded: isExpanded
            ))
            .accessibilityIdentifier("today.stop.workout")
        }
    }

    // MARK: - Onboarding v2: 2-Tap Bodyweight First Quick Set & Post-Workout Sync / Upgrade Stops

    private func bodyweightQuickLogSection(candidate: WorkoutStore.QuickLogSetCandidate) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                Text("\(candidate.exercise.title) · Quick start")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.text)
                Text("Bodyweight first set — Hearth Fit never invents starter weights.")
                    .font(.caption)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if quickLogExpanded {
                HStack(spacing: 10) {
                    Text("\(candidate.exercise.title) · Bodyweight")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(HealthV5Colors.text)
                    Spacer(minLength: 4)
                    HStack(spacing: 6) {
                        Button {
                            quickLogReps = max(1, quickLogReps - 1)
                        } label: {
                            Image(systemName: "minus")
                                .font(.caption.weight(.bold))
                                .frame(width: 32, height: 32)
                                .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8))
                                .foregroundStyle(HealthV5Colors.text)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Decrease reps")

                        Text("× \(quickLogReps)")
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.text)
                            .frame(minWidth: 36)

                        Button {
                            quickLogReps = min(100, quickLogReps + 1)
                        } label: {
                            Image(systemName: "plus")
                                .font(.caption.weight(.bold))
                                .frame(width: 32, height: 32)
                                .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8))
                                .foregroundStyle(HealthV5Colors.text)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Increase reps")
                    }
                }
                .padding(10)
                .background(HealthV5Colors.canvas, in: RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(HealthV5Colors.separator, lineWidth: 1))

                Button {
                    let loggedReps = quickLogReps
                    if store.quickLogSet(reps: loggedReps) {
                        quickLogExpanded = false
                        onInlineToast?("Saved \(candidate.exercise.title), bodyweight × \(loggedReps)", {
                            _ = store.save { try $0.undo() }
                        })
                    }
                } label: {
                    Text("Save set")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(MainActionStyle())
                .accessibilityIdentifier("today.quickLog.saveSet")
            } else {
                Button {
                    quickLogReps = candidate.reps
                    quickLogExpanded = true
                } label: {
                    Text("+ Log a set")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(MainActionStyle())
                .accessibilityLabel("Log a bodyweight set of \(candidate.exercise.title)")
                .accessibilityIdentifier("today.quickLog.open")
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.quickLog.card")
    }

    private func pendingApprovalRailStop(_ pending: PendingApprovalState) -> some View {
        let digits = pending.matchCode.filter(\.isNumber)
        let formattedCode = digits.count == 6 ? "\(digits.prefix(3))  \(digits.suffix(3))" : pending.matchCode
        return DayRailStopRow(
            timeText: "Sync",
            subTimeText: nil,
            nodeTint: Brand.caution,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Sync status")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text("Approval pending")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(
                    cut: 8,
                    borderColor: Brand.caution.opacity(0.45),
                    background: HealthV5Colors.surface,
                    padding: 14
                ) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .top, spacing: 8) {
                            Text("Approve this phone on \(pending.vault.deviceName)")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 8)
                            Button("Hide") {
                                onboarding.dismissPendingApprovalCard()
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 32)
                            .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8))
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.pendingApproval.dismiss")
                        }

                        HStack {
                            Text("Matching code")
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                            Spacer()
                            Text(formattedCode)
                                .font(.subheadline.weight(.bold).monospaced())
                                .monospacedDigit()
                                .foregroundStyle(HealthV5Colors.text)
                                .accessibilityIdentifier("today.pendingApproval.code")
                        }

                        Text("Retrying silently in the background. You can keep logging workouts locally until approved.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)

                        Button {
                            accountSheetMode = .manual
                        } label: {
                            Text("Pair with QR or code")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                                .padding(.horizontal, 12)
                                .frame(minHeight: 36)
                                .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8))
                                .overlay(RoundedRectangle(cornerRadius: 8).stroke(HealthV5Colors.separator, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.pendingApproval.manualPair")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.stop.pendingApproval")
        }
    }

    private var upgradeLinkGoogleRailStop: some View {
        DayRailStopRow(
            timeText: "Sync",
            subTimeText: nil,
            nodeTint: HealthV5Colors.secondary,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Optional sync upgrade")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text("One-time")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface, padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .top, spacing: 8) {
                            Text("Link Google to find your vault from other devices.")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 8)
                            Button("Dismiss") {
                                onboarding.dismissUpgradeLinkGoogleCard()
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 32)
                            .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8))
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.upgradeLinkGoogle.dismiss")
                        }

                        Text("Your existing manual pairing still works. Link Google anytime to discover your Mac vault across devices.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)

                        Button {
                            onboarding.dismissUpgradeLinkGoogleCard()
                            accountSheetMode = .automaticAutoSignIn
                        } label: {
                            Text("Link Google")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                                .padding(.horizontal, 14)
                                .frame(minHeight: 40)
                                .background(HealthV5Colors.raised, in: Plate(cut: 6))
                                .overlay(Plate(cut: 6).stroke(HealthV5Colors.separator, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.upgradeLinkGoogle.action")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.stop.upgradeLinkGoogle")
        }
    }

    private func customizeToggleButton(isExpanded: Bool) -> some View {
        Button {
            toggleWorkoutControls()
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "slider.horizontal.3")
                    .font(.caption.weight(.semibold))
                Text(isExpanded ? "Done" : "Customize")
                    .font(.footnote.weight(.semibold))
            }
            .foregroundStyle(isExpanded ? HealthV5Colors.accent : HealthV5Colors.text)
            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
            .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .frame(minHeight: 36)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(isExpanded ? HealthV5Colors.accentSubtle : HealthV5Colors.raised)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .stroke(isExpanded ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
        .accessibilityIdentifier("today.workout.customize")
    }

    private var fullViewLinkButton: some View {
        Button {
            onOpenFullWorkout()
        } label: {
            HStack(spacing: 3) {
                Text("Full view")
                Image(systemName: "chevron.right")
                    .font(.caption2.weight(.bold))
            }
            .font(.footnote.weight(.semibold))
            .foregroundStyle(HealthV5Colors.accent)
            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
            .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
            .frame(minHeight: 32)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("today.workout.fullView")
    }

    private var primaryWorkoutButtonTitle: String {
        if store.log.active != nil { return "Resume workout" }
        if store.completedSummarySession != nil { return "View log" }
        return "Start workout"
    }

    private func nextExercisePreviewLine(for rail: HealthV5RailWorkoutSummary) -> String? {
        if store.activeDayPlanOverride == .cardio {
            return nil
        }
        if rail.modeLabel.lowercased() == "cardio" {
            if rail.title.localizedCaseInsensitiveContains("walk") {
                return "Next: Easy Warm-up Walk · 5 min"
            }
            if rail.title.localizedCaseInsensitiveContains("run") {
                return "Next: Easy Warm-up Jog · 10 min"
            }
            return nil
        }
        guard let first = store.exercises.first else { return nil }
        if let firstWork = store.preview(first)?.sets.first(where: { !$0.isWarmup }) {
            if firstWork.load > 0 {
                return "Next: \(first.title) · \(firstWork.load.loadLabel) \(gym.unit.rawValue) × \(firstWork.reps)"
            }
            return "Next: \(first.title) · \(firstWork.reps) reps"
        }
        return "Next: \(first.title)"
    }

    private func lighterPlanOfferCard(planTitle: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Lighter \(planTitle) available")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
            Text("Changes today only. Your planned \(planTitle) stays untouched unless you choose lighter.")
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
                .fixedSize(horizontal: false, vertical: true)
            WrapLayout(spacing: 10, lineSpacing: 8) {
                HealthV5CompactActionButton(title: "Use lighter plan", emphasis: .caution) {
                    if healthV5.applyLighterPlanSwap(dayPlanOverride: store.activeDayPlanOverride) {
                        let score = snapshot.readiness.effectiveScore
                        if store.canUseLighterPlan(readiness: score, day: store.coachDate) {
                            _ = store.useLighterPlan(readiness: score, day: store.coachDate)
                        }
                    }
                }
                .accessibilityIdentifier("today.lighter.use")

                Button("Keep planned \(planTitle)") {
                    healthV5.keepFullPlan()
                }
                .font(.footnote.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)
                .frame(minHeight: 38)
                .buttonStyle(.plain)
                .accessibilityIdentifier("today.lighter.keep")
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(HealthV5Colors.cautionSubtle)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.cautionBorder, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.lighter.offer")
    }

    private func lighterPlanActiveBar(planTitle: String) -> some View {
        HealthV5AdaptiveRow(spacing: 8) {
            Text("Lighter \(planTitle) active for today only")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
        } trailing: {
            if store.log.active == nil {
                Button("Undo") {
                    healthV5.undoLighterPlanSwap()
                    if store.canUndoLighterPlan {
                        _ = store.undoLighterPlan()
                    }
                }
                .font(.footnote.weight(.bold))
                .foregroundStyle(HealthV5Colors.accent)
                .frame(minWidth: 44, minHeight: 36)
                .buttonStyle(.plain)
                .accessibilityIdentifier("today.lighter.inlineUndo")
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(HealthV5Colors.accentSubtle)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.accentBorder, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.lighter.activeBanner")
    }

    // MARK: - STOP 2b: Second Workout (Two Workouts Edge Day)

    private func secondWorkoutStop(_ second: HealthV5SecondWorkout) -> some View {
        let clock = TodayBedtimeFormatter.splitClock(second.timeText)
        let cardioItem = snapshot.activityLoad.workouts.first { $0.category == .cardio }
        let runLoad = cardioItem?.load ?? (Double(second.durationMinutes) * 5.0 / 5.0)
        let effortBadgeText = "Effort \(cardioItem?.effortBadgeText ?? "5/10")"
        let combinedTotal = snapshot.activityLoad.formattedTotalLoad
        let stepsLoad = snapshot.activityLoad.stepsLoad ?? 0

        return DayRailStopRow(
            timeText: clock.main,
            subTimeText: clock.sub.isEmpty ? nil : clock.sub,
            nodeTint: HealthV5Colors.loadCardio,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Second workout")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text(String(format: "+%.1f load", runLoad))
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HealthV5AdaptiveRow(spacing: 8, forceStacked: isNarrowContainer) {
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(alignment: .firstTextBaseline, spacing: 6) {
                                    Text(second.title)
                                        .font(.headline.weight(.bold))
                                        .foregroundStyle(HealthV5Colors.text)
                                        .fixedSize(horizontal: false, vertical: true)
                                    Image(systemName: "checkmark")
                                        .font(.caption.weight(.bold))
                                        .foregroundStyle(HealthV5Colors.success)
                                        .accessibilityHidden(true)
                                }
                                Text("\(second.durationMinutes) min · \(second.distanceText)\(cardioItem?.sourceName.map { " · \($0)" } ?? "")")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        } trailing: {
                            Button {
                                if let cardioItem {
                                    onOpenEffortRating?(cardioItem)
                                }
                            } label: {
                                HealthV5EffortBadge(
                                    text: effortBadgeText,
                                    isDefault: cardioItem?.isDefaultEffort ?? true
                                )
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.secondWorkout.effort")
                        }

                        Divider().overlay(HealthV5Colors.separator)

                        HealthV5AdaptiveRow(spacing: 6) {
                            Text("Combined daily activity load: \(combinedTotal)")
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.text)
                                .accessibilityIdentifier("today.secondWorkout.combinedLoad")
                        } trailing: {
                            Text(String(
                                format: "Lifting %.1f + Run %.1f + Steps %.1f",
                                snapshot.activityLoad.liftingLoad,
                                snapshot.activityLoad.cardioLoad,
                                stepsLoad
                            ))
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.secondWorkoutStopLabel(
                timeText: second.timeText,
                title: second.title,
                durationMinutes: second.durationMinutes,
                distanceText: second.distanceText,
                combinedLoadText: combinedTotal
            ))
            .accessibilityIdentifier("today.stop.secondWorkout")
        }
    }

    // MARK: - First-Morning Reminder Prompt (Polish #2 — Strictly AFTER Planned Workout!)

    private var morningReminderPromptStop: some View {
        DayRailStopRow(
            timeText: "Tip",
            nodeTint: HealthV5Colors.accent,
            isHollow: true
        ) {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.accentBorder,
                background: HealthV5Colors.surface,
                padding: 14
            ) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .top, spacing: 8) {
                        Image(systemName: "bell")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .padding(.top, 1)
                        Text(HealthV5Copy.reminderHeadline)
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("today.reminder.headline")
                    }

                    Text(HealthV5Copy.reminderBody)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    VStack(alignment: .leading, spacing: 6) {
                        Text("Backup time")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)

                        WrapLayout(spacing: 6, lineSpacing: 6) {
                            ForEach(HealthV5ReminderTime.allCases) { option in
                                let selected = healthV5.reminderBackupTime == option
                                Button {
                                    healthV5.reminderBackupTime = option
                                } label: {
                                    Text(option.displayLabel)
                                        .font(.caption.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(selected ? HealthV5Colors.accent : HealthV5Colors.text)
                                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                                        .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 7)
                                        .frame(minHeight: 34)
                                        .background(
                                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                                .fill(selected ? HealthV5Colors.accentSubtle : HealthV5Colors.canvas)
                                        )
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                                .stroke(selected ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
                                        )
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(selected ? .isSelected : [])
                                .accessibilityIdentifier("today.reminder.time.\(option.rawValue)")
                            }
                        }
                    }

                    WrapLayout(spacing: 12, lineSpacing: 8) {
                        HealthV5CompactActionButton(title: "Enable reminder", emphasis: .primary) {
                            Task {
                                _ = await healthV5.enableMorningReminder(using: notificationScheduler)
                            }
                        }
                        .accessibilityIdentifier("today.reminder.enable")

                        Button("Not now") {
                            withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                                healthV5.dismissReminderPrompt()
                            }
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .frame(minHeight: 44)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.reminder.notNow")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.reminderPromptStopLabel(
                backupTime: healthV5.reminderBackupTime
            ))
            .accessibilityIdentifier("today.stop.reminderPrompt")
        }
    }

    // MARK: - STOP 3: PM Review / Alerts (Polish #4 — Padded Review Toggle)

    @ViewBuilder
    private var pmAlertsStop: some View {
        if snapshot.shouldCollapseAlerts || healthV5.alertsExpanded {
            collapsedOrExpandedAlertsStop
        } else if let first = snapshot.alerts.first {
            singleAlertStop(first)
        }
    }

    private var collapsedOrExpandedAlertsStop: some View {
        let count = snapshot.openAlertCount
        let countLabel = count == 1 ? "1 thing to review" : "\(count) things to review"
        let summaryTitles = snapshot.alerts.map(\.title).joined(separator: " · ")

        return DayRailStopRow(
            timeText: "PM",
            subTimeText: "Review",
            nodeTint: HealthV5Colors.caution,
            isHollow: false
        ) {
            HealthV5ChamferCard(
                cut: 8,
                borderColor: HealthV5Colors.cautionBorder,
                background: HealthV5Colors.cautionSubtle,
                padding: 14
            ) {
                VStack(alignment: .leading, spacing: 12) {
                    HealthV5AdaptiveRow(spacing: 10) {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 6) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.caution)
                                Text(countLabel)
                                    .font(.subheadline.weight(.bold))
                                    .foregroundStyle(HealthV5Colors.caution)
                                    .accessibilityIdentifier("today.alerts.countTitle")
                            }
                            Text(summaryTitles)
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    } trailing: {
                        // Polish #4: generous horizontal padding & never clipped
                        HealthV5CompactActionButton(
                            title: healthV5.alertsExpanded ? "Collapse" : "Review",
                            emphasis: .secondary
                        ) {
                            withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                                healthV5.alertsExpanded.toggle()
                            }
                        }
                        .accessibilityValue(healthV5.alertsExpanded ? "Expanded" : "Collapsed")
                        .accessibilityIdentifier("today.alerts.reviewToggle")
                    }

                    if healthV5.alertsExpanded {
                        VStack(alignment: .leading, spacing: 10) {
                            ForEach(snapshot.alerts) { alert in
                                alertItemCard(alert)
                            }
                        }
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.pmAlertsStopLabel(
                count: count,
                isExpanded: healthV5.alertsExpanded
            ))
            .accessibilityIdentifier("today.stop.pmAlerts")
        }
    }

    private func singleAlertStop(_ alert: HealthV5AlertItem) -> some View {
        let isConflict = alert.isConflict
        let tone = isConflict ? HealthV5Colors.danger : HealthV5Colors.caution
        let border = isConflict ? HealthV5Colors.dangerBorder : HealthV5Colors.cautionBorder
        let bg = isConflict ? HealthV5Colors.dangerSubtle : HealthV5Colors.cautionSubtle
        let stopLabel: String = {
            switch alert {
            case .duplicateWorkout(_, _, let title, _):
                return HealthV5Accessibility.pmSingleDuplicateStopLabel(title: title, openCount: snapshot.openAlertCount)
            case .offlineConflict(_, _, let title, let localSummary, let remoteSummary):
                return HealthV5Accessibility.pmOfflineConflictStopLabel(
                    title: title,
                    localSummary: localSummary,
                    remoteSummary: remoteSummary
                )
            case .replicaConflict(_, _, _, let title, let summary):
                return "\(title). \(summary)"
            case .vaultSyncConflict(_, _, let title, let acceptedSummary, let incomingSummary):
                return HealthV5Accessibility.pmOfflineConflictStopLabel(
                    title: title,
                    localSummary: acceptedSummary,
                    remoteSummary: incomingSummary
                )
            case .staleSync:
                return HealthV5Accessibility.pmAlertsStopLabel(count: snapshot.openAlertCount, isExpanded: true)
            }
        }()

        let kickerTitle: String = {
            switch alert {
            case .replicaConflict:
                return "Private replica mismatch"
            case .offlineConflict, .vaultSyncConflict:
                return "Devices disagree"
            case .duplicateWorkout, .staleSync:
                return "Possible duplicate · \(snapshot.openAlertCount) open"
            }
        }()

        return DayRailStopRow(
            timeText: "PM",
            subTimeText: isConflict ? "Conflict" : "Review",
            nodeTint: tone,
            isHollow: false
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text(kickerTitle)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(tone)
                } trailing: {
                    Button {
                        if wide, let onSelectInspector {
                            onSelectInspector(.triage)
                        } else {
                            healthV5.openDetail(.triage)
                        }
                    } label: {
                        HStack(spacing: 3) {
                            Text(isConflict ? "Details" : "Review all")
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.bold))
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.alerts.openTriage")
                }

                HealthV5ChamferCard(cut: 8, borderColor: border, background: bg, padding: 12) {
                    alertItemCard(alert, nested: false)
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(stopLabel)
            .accessibilityIdentifier("today.stop.pmAlertSingle")
        }
    }

    private func alertItemCard(_ alert: HealthV5AlertItem, nested: Bool = true) -> some View {
        let content = VStack(alignment: .leading, spacing: 8) {
            Text(alert.title)
                .font(.footnote.weight(.bold))
                .foregroundStyle(alert.isConflict ? HealthV5Colors.danger : HealthV5Colors.text)
            Text(alert.summary)
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
                .fixedSize(horizontal: false, vertical: true)

            WrapLayout(spacing: 8, lineSpacing: 8) {
                switch alert {
                case .duplicateWorkout(_, let workoutID, _, _):
                    HealthV5CompactActionButton(title: "Merge duplicate", emphasis: .primary) {
                        healthV5.mergeCanonicalWorkout(id: workoutID)
                    }
                    .accessibilityIdentifier("today.alert.merge.\(alert.id)")

                    HealthV5CompactActionButton(title: "Keep separate", emphasis: .secondary) {
                        healthV5.keepSeparateCanonicalWorkout(id: workoutID)
                    }
                    .accessibilityIdentifier("today.alert.separate.\(alert.id)")

                case .offlineConflict(_, let workoutID, _, _, _):
                    HealthV5CompactActionButton(title: "Use iPhone", emphasis: .primary) {
                        healthV5.resolveOfflineConflict(workoutID: workoutID, keepLocal: true)
                    }
                    .accessibilityIdentifier("today.alert.useIphone.\(alert.id)")

                    HealthV5CompactActionButton(title: "Use Pixel", emphasis: .secondary) {
                        healthV5.resolveOfflineConflict(workoutID: workoutID, keepLocal: false)
                    }
                    .accessibilityIdentifier("today.alert.usePixel.\(alert.id)")

                case .replicaConflict(let id, _, _, _, _):
                    HealthV5CompactActionButton(title: "Review in Health", emphasis: .primary) {
                        if wide, let onSelectInspector {
                            onSelectInspector(.triage)
                        } else {
                            healthV5.openDetail(.triage)
                        }
                    }
                    .accessibilityIdentifier("today.alert.reviewReplica.\(id)")

                case .vaultSyncConflict(_, let conflictId, _, _, _):
                    HealthV5CompactActionButton(title: "Review conflict", emphasis: .primary) {
                        if wide, let onSelectInspector {
                            onSelectInspector(.triage)
                        } else {
                            healthV5.openDetail(.triage)
                        }
                    }
                    .accessibilityIdentifier("today.alert.reviewVaultConflict.\(conflictId)")

                case .staleSync(let id, let sourceName, _):
                    HealthV5CompactActionButton(title: "Sync \(sourceName) now", emphasis: .primary) {
                        healthV5.dismissStaleAlert(id: id)
                    }
                    .accessibilityIdentifier("today.alert.sync.\(id)")

                    HealthV5CompactActionButton(title: "Check later", emphasis: .secondary) {
                        healthV5.dismissStaleAlert(id: id)
                    }
                    .accessibilityIdentifier("today.alert.later.\(id)")
                }
            }
        }

        return Group {
            if nested {
                content
                    .padding(10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(HealthV5Colors.surface)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(alert.isConflict ? HealthV5Colors.dangerBorder : HealthV5Colors.separator, lineWidth: 1)
                    )
            } else {
                content
            }
        }
    }

    // MARK: - STOP 4: Bedtime

    private func bedtimeStop(isEvening: Bool) -> some View {
        let clock: (main: String, sub: String) = {
            guard displayBedtimeText != "—" else { return ("—", "Bed") }
            return TodayBedtimeFormatter.splitClock(displayBedtimeText)
        }()
        let border = (wide && selectedInspector == .bedtime)
            ? HealthV5Colors.accentBorder
            : HealthV5Colors.separator

        return DayRailStopRow(
            timeText: clock.main,
            subTimeText: clock.sub.isEmpty ? nil : clock.sub,
            nodeTint: HealthV5Colors.sleepRem,
            isHollow: !isEvening
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Bedtime · Tonight")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text("Goal \(snapshot.bedtime.sleepGoal.formattedHours)")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .accessibilityIdentifier("today.bedtime.goal")
                }

                HealthV5ChamferCard(
                    cut: 8,
                    borderColor: border,
                    background: HealthV5Colors.surface,
                    tintOverlay: isEvening ? HealthV5Colors.eveningTint : nil,
                    padding: 14
                ) {
                    VStack(alignment: .leading, spacing: 8) {
                        HealthV5AdaptiveRow(spacing: 8, forceStacked: isNarrowContainer) {
                            HStack(spacing: 8) {
                                Text("Aim for")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.text)
                                    .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                                HealthV5BedtimeToken(timeText: displayBedtimeText) {
                                    openBedtimeSheet()
                                }
                                .accessibilityLabel("Target bedtime \(displayBedtimeText). Tap to see why this time and adjust sleep goal.")
                                .accessibilityIdentifier("today.bedtime.token")
                            }
                        } trailing: {
                            Button {
                                openBedtimeSheet()
                            } label: {
                                HStack(spacing: 3) {
                                    Text("Why this time?")
                                    Image(systemName: "chevron.right")
                                        .font(.caption2.weight(.bold))
                                }
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                                .frame(minHeight: 28)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.bedtime.why")
                        }

                        Text(snapshot.bedtimeSurfaceSubtitle)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("today.bedtime.subtitle")
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.bedtimeStopLabel(
                bedtimeText: displayBedtimeText,
                surfaceSubtitle: snapshot.bedtimeSurfaceSubtitle,
                goalHoursText: snapshot.bedtime.sleepGoal.formattedHours
            ))
            .accessibilityIdentifier("today.stop.bedtime")
        }
    }

    // MARK: - STOP 5: Tomorrow (0-tap visibility in Evening Mode!)

    private func tomorrowStop(_ tomorrow: HealthV5TomorrowPlan) -> some View {
        let isPush = tomorrow.title.localizedCaseInsensitiveContains("push")
        let accentBarTint = isPush ? HealthV5Colors.push : HealthV5Colors.pull
        let border = (wide && selectedInspector == .tomorrowPreview)
            ? HealthV5Colors.accentBorder
            : HealthV5Colors.separator

        return DayRailStopRow(
            timeText: tomorrow.dayAbbreviation,
            subTimeText: "Next",
            nodeTint: accentBarTint,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Tomorrow")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text(tomorrow.formattedMetricsSummary)
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                Button {
                    if wide, let onSelectInspector {
                        onSelectInspector(.tomorrowPreview)
                    } else {
                        onOpenTomorrow()
                    }
                } label: {
                    HealthV5ChamferCard(cut: 8, borderColor: border, padding: 14) {
                        HStack(spacing: 10) {
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .fill(accentBarTint)
                                .frame(width: 3)
                                .accessibilityHidden(true)

                            VStack(alignment: .leading, spacing: 4) {
                                Text("\(tomorrow.title) · \(tomorrow.formattedMetricsSummary)")
                                    .font(.headline.weight(.bold))
                                    .foregroundStyle(HealthV5Colors.text)
                                    .fixedSize(horizontal: false, vertical: true)
                                Text(tomorrow.formattedOpeningSummary)
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.text)
                                    .fixedSize(horizontal: false, vertical: true)
                            }

                            Spacer(minLength: 4)

                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.control)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("today.tomorrow.card")
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel(HealthV5Accessibility.tomorrowStopLabel(
                dayName: tomorrow.dayFullName,
                planName: tomorrow.title,
                durationMinutes: tomorrow.durationMinutes,
                totalSets: tomorrow.totalSets,
                openingSummary: tomorrow.openingSummary
            ))
            .accessibilityIdentifier("today.stop.tomorrow")
        }
    }

    private var emptyTomorrowStop: some View {
        DayRailStopRow(
            timeText: "Next",
            nodeTint: HealthV5Colors.nodeMuted,
            isHollow: true
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 6) {
                    Text("Tomorrow")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                } trailing: {
                    Text("—")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, padding: 14) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("—")
                            .font(.headline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .accessibilityIdentifier("today.tomorrow.emptyTitle")
                        Text("No planned workout for tomorrow yet.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("today.stop.tomorrow")
        }
    }

    // MARK: - Helpers

    private func toggleWorkoutControls() {
        if wide, let onSelectInspector {
            onSelectInspector(.workoutControls)
        } else {
            withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                healthV5.workoutExpandedOnRail.toggle()
            }
        }
    }

    private func openBedtimeSheet() {
        if wide, let onSelectInspector {
            onSelectInspector(.bedtime)
        } else {
            healthV5.showingBedtimeSheet = true
        }
    }

    private func undoMoveMissedToTomorrow() {
        guard var rail = healthV5.snapshot.railWorkout else { return }
        rail.movedToTomorrow = false
        if let backup = missedBackupTomorrow {
            rail.tomorrowPlan = backup
        }
        healthV5.snapshot.railWorkout = rail
        healthV5.dismissToast()
    }
}
