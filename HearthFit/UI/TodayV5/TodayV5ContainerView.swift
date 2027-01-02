import SwiftUI

/// Entry container for the `.today` tab when no workout is active.
/// Launches directly onto the Today Day Rail by default, with `Full view >`
/// opening `WorkoutView(gym:)` inside the Today tab whenever the user wants full editing.
struct TodayV5ContainerView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let gym: Gym

    @State private var showingFullWorkout = false
    @State private var showingTomorrowSheet = false
    @State private var localWhyMetric: HealthV5Metric? = nil
    @State private var selectedCard: TodayPastFeedCardModel?
    @State private var selectedRingDetail: TodayRingKind? = nil
    @State private var ratingWorkoutItem: HealthV5WorkoutEffortItem? = nil
    @State private var swapToast: SwapUndoToast? = nil
    @State private var toastDismissTask: Task<Void, Never>? = nil
    @State private var collapseState = TodayHeaderCollapseState()
    @State private var scrollDeltaFromNow: Double = 0
    @State private var pastHeight: CGFloat = 0
    @State private var expandedHeight: CGFloat = 0
    @State private var compactHeight: CGFloat = 0
    @State private var collapseLockUntil: Date = .distantPast

    private struct SwapUndoToast: Identifiable {
        let id = UUID()
        let message: String
        let undo: (() -> Void)?
    }

    private struct WhySheetSelection: Identifiable {
        let metric: HealthV5Metric
        var id: String { metric.rawValue }
    }

    var body: some View {
        Group {
            if !healthV5.usesDayRailOnToday {
                WorkoutView(gym: gym)
            } else if showingFullWorkout {
                WorkoutView(gym: gym, onBackToDayRail: { showingFullWorkout = false })
            } else {
                GeometryReader { bounds in
                    TimelineView(.periodic(from: .now, by: 60)) { context in
                        let liveDate = healthV5.resolvedLiveDate(timelineDate: context.date)
                        let presentation = TodayTimelineLiveAdapter.build(
                            healthV5: healthV5,
                            store: store,
                            at: liveDate
                        )
                        let responsive = TodayResponsiveLayout.resolve(
                            viewportWidth: Double(bounds.size.width),
                            isLargeAccessibilityText: dynamicTypeSize.isAccessibilitySize,
                            hasPastItems: !presentation.pastFeedItems.isEmpty
                        )
                        let nowTime = healthV5.nowTimeText(at: liveDate)

                        ZStack(alignment: .bottom) {
                            ScrollViewReader { scrollProxy in
                                VStack(spacing: 0) {
                                    todayTopBar(liveDate: liveDate, nowTime: nowTime)

                                    if healthV5.snapshot.connection == .offline {
                                        offlineStatusBanner
                                    }

                                    TodayScorecardHeroView(
                                        verdictHeadline: healthV5.snapshot.effectiveWakeHeadline(dayPlanOverride: store.activeDayPlanOverride),
                                        verdictTone: heroVerdictTone,
                                        reasonText: heroReasonLine(presentation: presentation),
                                        baselineNights: healthV5.snapshot.readiness.recordedNights,
                                        showBaselineDots: healthV5.snapshot.readinessBand == .building && healthV5.snapshot.readiness.effectiveScore == nil,
                                        showBaselineReadyBar: healthV5.snapshot.readiness.justReachedBaseline && healthV5.snapshot.readiness.recordedNights >= 7,
                                        primaryActionLabel: heroPrimaryActionLabel(at: liveDate),
                                        whyButtonLabel: healthV5.snapshot.readinessWhyButtonLabel,
                                        presentation: presentation,
                                        layoutMode: responsive.heroMode,
                                        isCollapsed: collapseState.isCollapsed,
                                        onPrimaryAction: { handleHeroPrimaryAction(at: liveDate) },
                                        onWhyAction: {
                                            if healthV5.snapshot.canExplain(.readiness) {
                                                localWhyMetric = .readiness
                                            } else {
                                                selectedCard = nil; selectedRingDetail = .recovery
                                            }
                                        },
                                        onSelectRing: { ring in
                                            if ring == .sleep { healthV5.sleepDestination = SleepDestination(origin: "Today"); return }
                                            selectedCard = nil; selectedRingDetail = ring
                                        },
                                        onJumpToNow: {
                                            jumpToNow(with: scrollProxy)
                                        }
                                    )
                                    .padding(.horizontal, 14)
                                    .padding(.bottom, 8)
                                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                                        if collapseState.isCollapsed { compactHeight = height }
                                        else { expandedHeight = height }
                                    }

                                    ScrollView {
                                        VStack(spacing: 0) {
                                            TodayPastTimelineSection(
                                                presentation: presentation,
                                                onSelectCard: { card in
                                                    if card.kind == .sleep { healthV5.sleepDestination = SleepDestination(origin: "Today"); return }
                                                    if let id = card.workoutID, healthV5.snapshot.canonicalWorkouts.contains(where: { $0.id == id }) {
                                                        healthV5.openDetail(.workout(id))
                                                    } else {
                                                        selectedCard = card; selectedRingDetail = card.detailTarget
                                                    }
                                                },
                                                onQuickMerge: { healthV5.mergeCanonicalWorkout(id: $0) }
                                            )
                                            .id("today.pastTop")
                                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                                                let atNow = !collapseState.isCollapsed || pastHeight == 0
                                                pastHeight = height
                                                if atNow { jumpToNow(with: scrollProxy, animated: false) }
                                            }

                                            TodayNowAnchorView(
                                                nowTimeText: nowTime,
                                                presentation: presentation,
                                                showLatestPastPeek: responsive.showLatestPastPeek && bounds.size.height >= 700,
                                                onTapNow: { jumpToNow(with: scrollProxy) },
                                                onJumpToPast: { jumpToPast(with: scrollProxy) }
                                            )
                                            .id("today.nowAnchor")

                                            TodayDayRailView(
                                                gym: gym,
                                                wide: false,
                                                showTimelineFutureOnly: true,
                                                onOpenWhy: { metric in
                                                    guard healthV5.snapshot.canExplain(metric) else { return }
                                                    localWhyMetric = metric
                                                },
                                                onOpenFullWorkout: { showingFullWorkout = true },
                                                onOpenTomorrow: { showingTomorrowSheet = true },
                                                onOpenEffortRating: { item in ratingWorkoutItem = item },
                                                onInlineToast: { message, undo in
                                                    presentSwapToast(message: message, undo: undo)
                                                }
                                            )
                                        }
                                        // Preserve the scroll range when the sticky header releases space.
                                        .padding(.bottom, collapseState.isCollapsed ? max(0, expandedHeight - compactHeight) : 0)
                                        .background(
                                            GeometryReader { content in
                                                Color.clear.preference(key: TodayNowAnchorYKey.self,
                                                    value: -content.frame(in: .named("today.timeline.scroll")).minY)
                                            }
                                        )
                                    }
                                    .workoutStartPane()
                                    .coordinateSpace(name: "today.timeline.scroll")
                                    .modifier(TodayScrollOffsetObserver { offset in
                                        handleScrollOffsetChange(offsetY: offset - Double(pastHeight))
                                    })
                                    .onPreferenceChange(TodayNowAnchorYKey.self) { offset in
                                        if #unavailable(iOS 18.0) {
                                            handleScrollOffsetChange(offsetY: Double(offset - pastHeight))
                                        }
                                    }
                                }
                                .background(HealthV5Colors.canvas.ignoresSafeArea())
                                .overlay(alignment: .bottomTrailing) {
                                    if let returnLabel = TodayHeaderCollapseState.floatingReturnLabel(scrollDeltaFromNow: scrollDeltaFromNow) {
                                        Button {
                                            jumpToNow(with: scrollProxy)
                                        } label: {
                                            Text(returnLabel)
                                                .font(.caption.weight(.bold))
                                                .foregroundStyle(HealthV5Colors.accent)
                                                .padding(.horizontal, 13)
                                                .frame(minHeight: 36)
                                                .background(HealthV5Colors.raised, in: Capsule())
                                                .overlay(Capsule().stroke(HealthV5Colors.accentBorder, lineWidth: 1))
                                        }
                                        .buttonStyle(.plain)
                                        .padding(.trailing, WorkoutStartLayout.clearance)
                                        .padding(.bottom, WorkoutStartLayout.margin)
                                        .accessibilityLabel("Jump back to Now.")
                                        .accessibilityIdentifier("today.jumpNowFab")
                                    }
                                }
                            }

                            toastOverlay
                        }
                        .blocksWorkoutStart(selectedRingDetail != nil || showingTomorrowSheet || localWhyMetric != nil
                            || ratingWorkoutItem != nil || healthV5.showingBedtimeSheet)
                        .sheet(item: $selectedRingDetail) { ring in
                            NavigationStack {
                                ScrollView {
                                    TodayRingDetailContent(
                                        detail: selectedCard.map { presentation.detail(for: $0) } ?? presentation.detail(for: ring),
                                        onOpenFullHealth: {
                                            selectedRingDetail = nil
                                            switch ring {
                                            case .recovery: healthV5.openDetail(.readiness)
                                            case .strain: healthV5.openDetail(.activityLoad)
                                            case .sleep: healthV5.openDetail(.sleep)
                                            }
                                        },
                                        onOpenSleepGoal: ring == .sleep ? {
                                            selectedRingDetail = nil
                                            healthV5.showingBedtimeSheet = true
                                        } : nil,
                                        onClose: { selectedRingDetail = nil }
                                    )
                                    .padding(16)
                                }
                                .background(HealthV5Colors.canvas.ignoresSafeArea())
                                .navigationBarHidden(true)
                            }
                            .presentationDetents([.medium, .large])
                            .presentationDragIndicator(.visible)
                        }
                    }
                }
                .sheet(isPresented: Binding(
                    get: { healthV5.showingBedtimeSheet },
                    set: { healthV5.showingBedtimeSheet = $0 }
                )) {
                    NavigationStack {
                        ScrollView {
                            TodayBedtimeSheetContent(
                                wide: false,
                                onDone: { healthV5.showingBedtimeSheet = false },
                                onOpenSleepInHealth: {
                                    healthV5.showingBedtimeSheet = false
                                    healthV5.openDetail(.sleep)
                                }
                            )
                            .padding(16)
                        }
                        .background(HealthV5Colors.canvas.ignoresSafeArea())
                        .navigationTitle("Bedtime & Sleep Goal")
                        .navigationBarTitleDisplayMode(.inline)
                    }
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
                }
                .sheet(isPresented: $showingTomorrowSheet) {
                    NavigationStack {
                        ScrollView {
                            TodayTomorrowPreviewContent(
                                wide: false,
                                onDone: { showingTomorrowSheet = false }
                            )
                            .padding(16)
                        }
                        .background(HealthV5Colors.canvas.ignoresSafeArea())
                        .navigationTitle("Tomorrow")
                        .navigationBarTitleDisplayMode(.inline)
                    }
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
                }
                .sheet(item: $ratingWorkoutItem) { item in
                    TodayEffortRatingSheet(item: item) { newRating in
                        healthV5.setEffortRating(newRating, for: item.id)
                        ratingWorkoutItem = nil
                    }
                }
                .sheet(item: Binding<WhySheetSelection?>(
                    get: { localWhyMetric.map(WhySheetSelection.init(metric:)) },
                    set: { localWhyMetric = $0?.metric }
                )) { selection in
                    HealthWhySheet(metric: selection.metric) { detailRoute in
                        localWhyMetric = nil
                        healthV5.openDetail(detailRoute)
                    }
                }
                .onChange(of: healthV5.toast?.id) { _, newID in
                    scheduleToastAutoDismiss(isHealthToast: newID != nil)
                }
            }
        }
        .onChange(of: store.isReplay, initial: true) { _, isReplay in
            if isReplay {
                showingFullWorkout = true
            }
        }
    }

    // MARK: - Top Bar, Offline Banner & Hero Helpers

    private func todayTopBar(liveDate: Date, nowTime: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("Today")
                .font(.title2.weight(.heavy))
                .tracking(-0.5)
                .foregroundStyle(HealthV5Colors.text)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("today.title")

            Text(healthV5.headerDateText(at: liveDate))
                .font(.footnote.weight(.medium))
                .foregroundStyle(HealthV5Colors.secondary)
                .lineLimit(1)
                .accessibilityIdentifier("today.dateSubtitle")

            Spacer(minLength: 4)

            Text(healthV5.snapshot.connection == .offline ? "Cached" : nowTime)
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(HealthV5Colors.secondary)
                .padding(.horizontal, 9)
                .padding(.vertical, 4)
                .background(HealthV5Colors.surface, in: Capsule())
                .overlay(Capsule().stroke(HealthV5Colors.separator, lineWidth: 1))
                .accessibilityIdentifier("today.headerChip")
        }
        .padding(.horizontal, 16)
        .padding(.top, 6)
        .padding(.bottom, 8)
    }

    private var offlineStatusBanner: some View {
        HStack(spacing: 8) {
            Text("Offline · \(healthV5.snapshot.statusLabel)")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.caution)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(HealthV5Colors.cautionSubtle, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(HealthV5Colors.cautionBorder, lineWidth: 1))
        .padding(.horizontal, 14)
        .padding(.bottom, 8)
        .accessibilityIdentifier("today.banner.offline")
    }

    private var heroVerdictTone: TodayRingVisualTone {
        switch healthV5.snapshot.readinessBand {
        case .high: .high
        case .steady: .moderate
        case .lower: .low
        case .building, .noScore: .unavailable
        }
    }

    private func heroReasonLine(presentation: TodayTimelinePresentation) -> String? {
        let snap = healthV5.snapshot
        if snap.readinessBand == .building && snap.readiness.effectiveScore == nil {
            let sub = snap.readiness.firstWeekSubtitle ?? "Building baseline"
            if let sleep = snap.primarySleepSelection?.primary.formattedAsleep {
                return "\(sub) · Slept \(sleep) last night"
            }
            return "\(sub) · Log workouts normally while we learn your range."
        }
        if let summary = snap.readiness.reasonSummary, !summary.isEmpty {
            if let total = presentation.strainRingTotal, let target = presentation.strainTarget, target > 0 {
                return "\(summary) Strain \(TodayStrainFormatter.format(total)) of your usual \(TodayStrainFormatter.format(target))."
            }
            return summary
        }
        if snap.connection == .permissionMissing {
            return "Health permission needed for Recovery & Sleep. Strength tracking is active."
        }
        return snap.readiness.missingReasonsText
    }

    private func heroPrimaryActionLabel(at liveDate: Date) -> String? {
        let snap = healthV5.snapshot
        if healthV5.effectiveDayMode(at: liveDate) == .evening {
            let tomorrowTitle = snap.railWorkout?.tomorrowPlan?.title ?? store.realTomorrowPlan?.title
            return tomorrowTitle.map { "Review tomorrow · \($0)" } ?? "Review tomorrow"
        }
        if snap.connection == .permissionMissing {
            return "Connect Health"
        }
        if snap.readinessBand == .lower, snap.lighterSwap.isEligible(readinessBand: .lower) {
            let plan = snap.railWorkout?.title ?? store.realPlanTitle ?? "workout"
            return "Preview lighter \(plan)"
        }
        let plan = snap.railWorkout?.title ?? store.realPlanTitle
        return plan.map { "Start \($0)" } ?? "Start workout"
    }

    private func handleHeroPrimaryAction(at liveDate: Date) {
        let snap = healthV5.snapshot
        if healthV5.effectiveDayMode(at: liveDate) == .evening {
            showingTomorrowSheet = true
            return
        }
        if snap.connection == .permissionMissing {
            selectedCard = nil; selectedRingDetail = .recovery
            return
        }
        if snap.readinessBand == .lower, snap.lighterSwap.isEligible(readinessBand: .lower) {
            if healthV5.applyLighterPlanSwap(dayPlanOverride: store.activeDayPlanOverride),
               let score = snap.readiness.effectiveScore,
               store.canUseLighterPlan(readiness: score, day: store.coachDate) {
                _ = store.useLighterPlan(readiness: score, day: store.coachDate)
            }
            return
        }
        if store.needsWeights {
            showingFullWorkout = true
        } else {
            store.start()
        }
    }

    private func handleScrollOffsetChange(offsetY: Double) {
        guard offsetY.isFinite else { return }
        guard Date() >= collapseLockUntil else { return }
        scrollDeltaFromNow = offsetY
        collapseState.update(scrollDeltaFromNow: offsetY)
    }

    private func jumpToNow(with proxy: ScrollViewProxy, animated: Bool = true) {
        collapseLockUntil = Date().addingTimeInterval(animated ? 0.18 : 0.05)
        collapseState = TodayHeaderCollapseState(isCollapsed: false)
        scrollDeltaFromNow = 0
        withAnimation(!animated || reduceMotion ? nil : .timingCurve(0.2, 0.8, 0.2, 1.0, duration: 0.16)) {
            proxy.scrollTo("today.nowAnchor", anchor: .top)
        }
    }

    private func jumpToPast(with proxy: ScrollViewProxy) {
        withAnimation(reduceMotion ? nil : .timingCurve(0.2, 0.8, 0.2, 1.0, duration: 0.16)) {
            proxy.scrollTo("today.pastTop", anchor: .top)
        }
    }

    @ViewBuilder
    private var toastOverlay: some View {
        if let swapToast {
            toastBar(
                message: swapToast.message,
                undoTitle: swapToast.undo != nil ? "Undo" : nil,
                undoIdentifier: "today.toast.undoSwap"
            ) {
                swapToast.undo?()
                self.swapToast = nil
            }
        } else if let healthToast = healthV5.toast {
            toastBar(
                message: healthToast.message,
                undoTitle: healthToast.undoTitle,
                undoIdentifier: "today.toast.undo"
            ) {
                let wasLighter = healthToast.undoAction == .undoLighterSwap
                healthV5.performToastUndo()
                if wasLighter && store.canUndoLighterPlan {
                    _ = store.undoLighterPlan()
                }
            }
        }
    }

    private func toastBar(
        message: String,
        undoTitle: String?,
        undoIdentifier: String,
        onUndo: @escaping () -> Void
    ) -> some View {
        HStack(spacing: 12) {
            Text(message)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
            if let undoTitle {
                Button(undoTitle, action: onUndo)
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(HealthV5Colors.accent)
                    .frame(minWidth: 44, minHeight: 40)
                    .buttonStyle(.plain)
                    .accessibilityIdentifier(undoIdentifier)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(HealthV5Colors.raised, in: Plate(cut: 8))
        .overlay(Plate(cut: 8).stroke(HealthV5Colors.accentBorder, lineWidth: 1))
        .padding(.horizontal, 16)
        .padding(.bottom, 12)
        .transition(reduceMotion ? .identity : .move(edge: .bottom).combined(with: .opacity))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.toast")
    }

    private func presentSwapToast(message: String, undo: (() -> Void)?) {
        swapToast = SwapUndoToast(message: message, undo: undo)
        scheduleToastAutoDismiss(isHealthToast: false)
    }

    private func scheduleToastAutoDismiss(isHealthToast: Bool) {
        toastDismissTask?.cancel()
        let seconds: UInt64 = (isHealthToast && healthV5.toast?.undoAction == .undoLighterSwap) ? 10 : 7
        toastDismissTask = Task {
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled else { return }
            if isHealthToast {
                healthV5.dismissToast()
            } else {
                swapToast = nil
            }
        }
    }
}

private struct TodayNowAnchorYKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = nextValue()
    }
}

struct TodayScrollOffsetObserver: ViewModifier {
    let onChange: (Double) -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollGeometryChange(for: Double.self) { geo in
                Double(geo.contentOffset.y + geo.contentInsets.top)
            } action: { _, newValue in
                onChange(newValue)
            }
        } else {
            content
        }
    }
}

// MARK: - Reusable Bedtime & Sleep Goal Content (Embeddable in Sheet or Duo Trailing Pane)

struct TodayBedtimeSheetContent: View {
    @Environment(HealthV5Store.self) private var healthV5

    var wide: Bool = false
    var onDone: (() -> Void)? = nil
    var onOpenSleepInHealth: (() -> Void)? = nil

    private var bedtime: HealthV5BedtimeSummary { healthV5.snapshot.bedtime }
    private var displayTime: String { TodayBedtimeFormatter.targetTimeText(for: bedtime) }
    private var goalBinding: Binding<Double> {
        Binding(
            get: { bedtime.sleepGoal.hours },
            set: { newHours in
                let roundedMinutes = Int((newHours * 2).rounded()) * 30
                healthV5.setSleepGoal(minutes: roundedMinutes)
            }
        )
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Bedtime from last night’s wake time")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(HealthV5Colors.secondary)
                Text(displayTime)
                    .font(.largeTitle.weight(.bold).monospacedDigit())
                    .foregroundStyle(HealthV5Colors.bedtimeTokenFg)
                    .accessibilityIdentifier("today.bedtimeSheet.time")
                Text(healthV5.snapshot.bedtimeSurfaceSubtitle)
                    .font(.footnote)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if let selection = healthV5.snapshot.primarySleepSelection {
                HealthV5ChamferCard(cut: 8, background: HealthV5Colors.raised, padding: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Overnight sleep")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(HealthV5Colors.secondary)
                        Text(selection.reasonText)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                        Text("\(selection.primary.deviceName): \(selection.primary.windowText ?? selection.primary.formattedAsleep)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }
            }

            HealthV5ChamferCard(cut: 8, padding: 14) {
                VStack(alignment: .leading, spacing: 12) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Global sleep goal")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                            Text("6.0h–10.0h in 0.5h steps (same every day)")
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    } trailing: {
                        Text(bedtime.sleepGoal.formattedHours)
                            .font(.title3.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.accent)
                            .accessibilityIdentifier("today.bedtimeSheet.goalValue")
                    }

                    Slider(value: goalBinding, in: 6.0...10.0, step: 0.5)
                        .tint(HealthV5Colors.accent)
                        .accessibilityLabel("Global sleep goal in hours")
                        .accessibilityValue(bedtime.sleepGoal.formattedHours)
                        .accessibilityIdentifier("today.bedtimeSheet.slider")

                    HealthV5AdaptiveRow(spacing: 8) {
                        HStack(spacing: 8) {
                            HealthV5CompactActionButton(title: "-30 min", emphasis: .secondary) {
                                let next = max(HealthV5SleepGoal.minMinutes, bedtime.sleepGoal.minutes - 30)
                                healthV5.setSleepGoal(minutes: next)
                            }
                            .accessibilityIdentifier("today.bedtimeSheet.minus30")

                            HealthV5CompactActionButton(title: "+30 min", emphasis: .secondary) {
                                let next = min(HealthV5SleepGoal.maxMinutes, bedtime.sleepGoal.minutes + 30)
                                healthV5.setSleepGoal(minutes: next)
                            }
                            .accessibilityIdentifier("today.bedtimeSheet.plus30")
                        }
                    } trailing: {
                        Button("Reset 8.0h") {
                            healthV5.setSleepGoal(minutes: HealthV5SleepGoal.defaultMinutes)
                        }
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .frame(minHeight: 36)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("today.bedtimeSheet.reset")
                    }
                }
            }

            HealthV5AdaptiveRow(spacing: 10) {
                if let onOpenSleepInHealth {
                    Button {
                        onOpenSleepInHealth()
                    } label: {
                        HStack(spacing: 4) {
                            Text("Open Sleep in Health")
                            Image(systemName: "chevron.right")
                                .font(.caption2.weight(.bold))
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.accent)
                        .frame(minHeight: 40)
                    }
                    .buttonStyle(.plain)
                }
            } trailing: {
                if !wide, let onDone {
                    HealthV5CompactActionButton(title: "Done", emphasis: .primary, action: onDone)
                        .accessibilityIdentifier("today.bedtimeSheet.done")
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - Reusable Tomorrow Preview Content (Embeddable in Sheet or Duo Trailing Pane)

struct TodayTomorrowPreviewContent: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5

    var wide: Bool = false
    var onDone: (() -> Void)? = nil

    private var effectiveTomorrow: HealthV5TomorrowPlan? {
        healthV5.snapshot.railWorkout?.tomorrowPlan ?? store.realTomorrowPlan
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let tomorrow = effectiveTomorrow {
                VStack(alignment: .leading, spacing: 4) {
                    Text("\(tomorrow.dayFullName) · Up next")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                    Text(tomorrow.title)
                        .font(.title2.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                    Text(tomorrow.formattedMetricsSummary)
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                }

                HealthV5ChamferCard(cut: 8, padding: 14) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Opening lift")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(HealthV5Colors.secondary)
                        Text(tomorrow.formattedOpeningSummary)
                            .font(.callout.weight(.semibold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.text)
                        Text("Readiness updates tomorrow morning once overnight sleep and heart readings arrive.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            } else {
                HealthV5ChamferCard(cut: 8, padding: 14) {
                    Text("Tomorrow’s workout follows your rotation automatically.")
                        .font(.subheadline)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }

            if !wide, let onDone {
                HStack {
                    Spacer(minLength: 0)
                    HealthV5CompactActionButton(title: "Done", emphasis: .primary, action: onDone)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - Workout Effort Rating Sheet (1-10 Live Daily Load Recalculation)

private struct TodayEffortRatingSheet: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dismiss) private var dismiss

    let item: HealthV5WorkoutEffortItem
    let onSave: (Int) -> Void

    @State private var draftEffort: Int

    init(item: HealthV5WorkoutEffortItem, onSave: @escaping (Int) -> Void) {
        self.item = item
        self.onSave = onSave
        _draftEffort = State(initialValue: item.effectiveEffort)
    }

    private var previewItemLoad: Double {
        Double(item.activeMinutes ?? 0) * Double(draftEffort) / 5.0
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Workout effort rating (1–10) · How hard did it feel?")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                        Text(item.title)
                            .font(.title3.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                        if let mins = item.activeMinutes {
                            Text("\(mins) min active · \(item.detailSummary)")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    }

                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 5), spacing: 8) {
                        ForEach(1...10, id: \.self) { rating in
                            let selected = draftEffort == rating
                            Button {
                                draftEffort = rating
                            } label: {
                                Text("\(rating)")
                                    .font(.callout.weight(.bold).monospacedDigit())
                                    .foregroundStyle(selected ? HealthV5Colors.onAccent : HealthV5Colors.text)
                                    .frame(maxWidth: .infinity, minHeight: 44)
                                    .background(
                                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                                            .fill(selected ? HealthV5Colors.accent : HealthV5Colors.surface)
                                    )
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                                            .stroke(selected ? HealthV5Colors.accent : HealthV5Colors.separator, lineWidth: 1)
                                    )
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.effort.\(rating)")
                        }
                    }

                    HealthV5ChamferCard(cut: 8, background: HealthV5Colors.raised, padding: 12) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            Text("\(draftEffort)/10")
                                .font(.subheadline.weight(.bold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.text)
                        } trailing: {
                            Text(String(format: "+%.1f load", previewItemLoad))
                                .font(.subheadline.weight(.bold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.accent)
                        }
                    }

                    HealthV5AdaptiveRow(spacing: 10) {
                        Button("Reset default (5/10)") {
                            draftEffort = 5
                        }
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                        .frame(minHeight: 40)
                        .buttonStyle(.plain)
                    } trailing: {
                        HealthV5CompactActionButton(title: "Save rating (\(draftEffort)/10)", emphasis: .primary) {
                            onSave(draftEffort)
                        }
                        .accessibilityIdentifier("today.effort.save")
                    }
                }
                .padding(16)
            }
            .background(HealthV5Colors.canvas.ignoresSafeArea())
            .navigationTitle("Workout effort")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}
