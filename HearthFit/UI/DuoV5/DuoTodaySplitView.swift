import SwiftUI

/// Adaptive Today tab entry point supporting iPhone Duo Wide (45%/55% split pane)
/// and automatic single-column reflow on compact iPhone screens or AX3 Dynamic Type.
/// Launches directly onto the Today Day Rail split view by default, with `Full view >`
/// opening `WorkoutView(gym:)` inside the Today tab whenever the user wants full editing.
struct DuoTodaySplitView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let gym: Gym

    @State private var selectedInspector: TodayV5InspectorSelection? = nil
    @State private var showingFullWorkout = false
    @State private var localWhyMetric: HealthV5Metric? = nil
    @State private var ratingWorkoutID: String? = nil
    @State private var swapToast: SwapUndoToast? = nil
    @State private var toastDismissTask: Task<Void, Never>? = nil

    private struct SwapUndoToast: Identifiable {
        let id = UUID()
        let message: String
        let undo: (() -> Void)?
    }

    private struct WhySheetSelection: Identifiable {
        let metric: HealthV5Metric
        var id: String { metric.rawValue }
    }

    private struct EffortSheetSelection: Identifiable {
        let id: String
    }

    private func hasCompletedWorkout(at liveDate: Date) -> Bool {
        healthV5.snapshot.hasCompletedWorkoutForTodaySummary(
            dayMode: healthV5.effectiveDayMode(at: liveDate),
            showingPostWorkoutSummary: healthV5.showingPostWorkoutSummary,
            hasLocalCompletedWorkout: store.lastCompletedWorkout != nil
        )
    }

    private func defaultInspector(at liveDate: Date) -> TodayV5InspectorSelection {
        let completed = hasCompletedWorkout(at: liveDate)
        if healthV5.showingPostWorkoutSummary && completed {
            return .postWorkoutSummary
        }
        if healthV5.showingBedtimeSheet {
            return .bedtime
        }
        if healthV5.effectiveDayMode(at: liveDate) == .evening {
            return .tomorrowPreview
        }
        if healthV5.snapshot.hasConflictAlert || (!healthV5.snapshot.alerts.isEmpty && healthV5.snapshot.alerts.count < 3) {
            return .triage
        }
        return .workoutControls
    }

    private func activeInspector(at liveDate: Date) -> TodayV5InspectorSelection {
        let candidate = selectedInspector ?? defaultInspector(at: liveDate)
        if candidate == .postWorkoutSummary && !hasCompletedWorkout(at: liveDate) {
            return .workoutControls
        }
        return candidate
    }

    var body: some View {
        Group {
            if !healthV5.usesDayRailOnToday {
                WorkoutView(gym: gym)
            } else if showingFullWorkout {
                WorkoutView(gym: gym, onBackToDayRail: { showingFullWorkout = false })
            } else {
                GeometryReader { bounds in
                    let wide = bounds.size.width >= HealthV5Layout.duoBreakpoint && dynamicTypeSize <= .xxLarge
                    if wide {
                        wideSplitLayout(totalWidth: bounds.size.width)
                    } else {
                        TodayV5ContainerView(gym: gym)
                    }
                }
                .background(HealthV5Colors.canvas.ignoresSafeArea())
            }
        }
        .onChange(of: store.isReplay, initial: true) { _, isReplay in
            if isReplay {
                showingFullWorkout = true
            }
        }
    }

    private func wideSplitLayout(totalWidth: CGFloat) -> some View {
        let contentWidth = min(totalWidth, HealthV5Layout.duoMaxWidth)
        let usable = max(0, contentWidth - HealthV5Layout.duoDividerWidth)
        let leadingWidth = max(0, (usable * HealthV5Layout.duoLeadingFraction).rounded(.down))

        return TimelineView(.periodic(from: .now, by: 60)) { context in
            let liveDate = healthV5.resolvedLiveDate(timelineDate: context.date)
            let effectiveDayMode = healthV5.effectiveDayMode(at: liveDate)
            let completed = hasCompletedWorkout(at: liveDate)
            let currentInspector = activeInspector(at: liveDate)

            ZStack(alignment: .bottom) {
                HStack(alignment: .top, spacing: 0) {
                    ScrollView {
                        TodayDayRailView(
                            gym: gym,
                            wide: true,
                            selectedInspector: currentInspector,
                            onSelectInspector: { next in
                                withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                                    selectedInspector = next
                                }
                            },
                            onOpenWhy: { metric in
                                openWhy(metric)
                            },
                            onOpenFullWorkout: {
                                showingFullWorkout = true
                            },
                            onOpenTomorrow: {
                                withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                                    selectedInspector = .tomorrowPreview
                                }
                            },
                            onOpenEffortRating: { item in
                                ratingWorkoutID = item.id
                            },
                            onInlineToast: { message, undo in
                                presentSwapToast(message: message, undo: undo)
                            }
                        )
                    }
                    .frame(width: leadingWidth)
                    .frame(maxHeight: .infinity, alignment: .top)
                    .accessibilityIdentifier("duo.today.leading")

                    Rectangle()
                        .fill(HealthV5Colors.separator)
                        .frame(width: HealthV5Layout.duoDividerWidth)
                        .frame(maxHeight: .infinity)
                        .accessibilityHidden(true)

                    ScrollView {
                        trailingInspector(for: currentInspector, hasCompletedWorkout: completed)
                            .padding(.horizontal, 16)
                            .padding(.top, 10)
                            .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                    .accessibilityIdentifier("duo.today.trailing")
                }
                .frame(maxWidth: HealthV5Layout.duoMaxWidth, maxHeight: .infinity, alignment: .top)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                .background(HealthV5Colors.canvas)
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("duo.today.split")

                toastOverlay
            }
            .onChange(of: effectiveDayMode) { _, newMode in
                withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                    if newMode == .evening {
                        if selectedInspector == nil
                            && !(healthV5.showingPostWorkoutSummary && completed)
                            && !healthV5.showingBedtimeSheet {
                            // Keep selectedInspector nil so defaultInspector(at:) drives .tomorrowPreview
                            // automatically while still allowing post-workout or bedtime state to take priority.
                            selectedInspector = nil
                        }
                    } else if selectedInspector == .tomorrowPreview {
                        selectedInspector = nil
                    }
                }
            }
            .onChange(of: healthV5.showingPostWorkoutSummary) { _, isShowing in
                if isShowing && completed {
                    selectedInspector = .postWorkoutSummary
                }
            }
        }
        .sheet(item: Binding<EffortSheetSelection?>(
            get: { ratingWorkoutID.map(EffortSheetSelection.init(id:)) },
            set: { ratingWorkoutID = $0?.id }
        )) { selection in
            HealthV5EffortRatingSheet(workoutID: selection.id)
        }
        .sheet(item: Binding<WhySheetSelection?>(
            get: { localWhyMetric.map(WhySheetSelection.init(metric:)) },
            set: { localWhyMetric = $0?.metric }
        )) { selection in
            HealthWhySheet(metric: selection.metric) { detailRoute in
                localWhyMetric = nil
                handleDetailJump(detailRoute)
            }
        }
        .onChange(of: healthV5.showingBedtimeSheet) { _, isShowing in
            if isShowing {
                selectedInspector = .bedtime
                healthV5.showingBedtimeSheet = false
            }
        }
        .onChange(of: healthV5.toast?.id) { _, newID in
            scheduleToastAutoDismiss(isHealthToast: newID != nil)
        }
    }

    // MARK: - 55% Trailing Inspector

    @ViewBuilder
    private func trailingInspector(
        for selection: TodayV5InspectorSelection,
        hasCompletedWorkout: Bool
    ) -> some View {
        switch selection {
        case .workoutControls:
            workoutControlsInspector(hasCompletedWorkout: hasCompletedWorkout)
        case .postWorkoutSummary:
            PostWorkoutSummaryView(
                wide: true,
                backLabel: "workout",
                onSelectRoute: { route in
                    handleDetailJump(route)
                },
                onDone: {
                    withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                        healthV5.showingPostWorkoutSummary = false
                        selectedInspector = .workoutControls
                    }
                }
            )
        case .tomorrowPreview:
            VStack(alignment: .leading, spacing: 14) {
                let tomorrow = healthV5.snapshot.railWorkout?.tomorrowPlan ?? store.realTomorrowPlan
                let dayName = tomorrow?.dayFullName ?? "Tomorrow"
                trailingHeader(
                    eyebrow: "Tomorrow · \(dayName)",
                    title: tomorrowHeaderTitle(for: tomorrow)
                )
                TodayTomorrowPreviewContent(wide: true)
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("duo.today.tomorrowPreview")
        case .bedtime:
            VStack(alignment: .leading, spacing: 14) {
                trailingHeader(
                    eyebrow: "Tonight’s sleep target",
                    title: "Bedtime & Sleep Goal"
                )
                TodayBedtimeSheetContent(
                    wide: true,
                    onOpenSleepInHealth: {
                        healthV5.openDetail(.sleep)
                    }
                )
            }
        case .triage:
            HealthV5DetailView(
                route: .triage,
                wide: true,
                onSelectRoute: { route in
                    handleDetailJump(route)
                },
                onOpenWhy: { metric in
                    openWhy(metric)
                }
            )
        case .readiness:
            HealthV5DetailView(
                route: .readiness,
                wide: true,
                onSelectRoute: { route in
                    handleDetailJump(route)
                },
                onOpenWhy: { metric in
                    openWhy(metric)
                }
            )
        case .sleep:
            HealthV5DetailView(
                route: .sleep,
                wide: true,
                onSelectRoute: { route in
                    handleDetailJump(route)
                },
                onOpenWhy: { metric in
                    openWhy(metric)
                }
            )
        }
    }

    private func workoutControlsInspector(hasCompletedWorkout: Bool) -> some View {
        let dayOverride = store.activeDayPlanOverride
        let rail = healthV5.snapshot.railWorkout
        let isRest = healthV5.snapshot.isEffectiveRestDay(dayPlanOverride: dayOverride)
        let isCardio = dayOverride == .cardio
        let modeText: String = {
            if isRest { return "Rest" }
            if isCardio { return "Cardio" }
            if let rail { return rail.modeLabel }
            return store.split == .light ? "Light" : (store.minutes <= 20 ? "Quick" : "Normal")
        }()
        let statsSummary: String = {
            if isRest {
                return "Rest Day · Active recovery"
            }
            if isCardio {
                return "Cardio"
            }
            if let rail {
                return "\(rail.title) · \(rail.durationMinutes) min · \(rail.totalSets) sets · \(rail.volumeText)"
            }
            guard let title = store.realPlanTitle else { return "—" }
            let sets = store.plannedWorkingSetCount
            let duration = store.timing?.estimatedMinutes
            switch (duration, sets) {
            case (let mins?, let count?) where mins > 0 && count > 0:
                return "\(title) · \(mins) min · \(count) sets"
            case (_, let count?) where count > 0:
                return "\(title) · \(count) sets"
            default:
                return title
            }
        }()

        return VStack(alignment: .leading, spacing: 14) {
            trailingHeader(
                eyebrow: "Today’s workout · \(modeText)",
                title: statsSummary
            )

            TodayWorkoutControlsView(
                gym: gym,
                wide: true,
                onInlineToast: { message, undo in
                    presentSwapToast(message: message, undo: undo)
                }
            )

            if !isRest && !isCardio && hasCompletedWorkout {
                Button {
                    withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                        selectedInspector = .postWorkoutSummary
                    }
                } label: {
                    Text("View post-workout summary")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.onAccent)
                        .frame(maxWidth: .infinity, minHeight: 46)
                        .background(HealthV5Colors.accent, in: Plate(cut: 8))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("duo.today.finishOrSummary")
            }
        }
    }

    private func tomorrowHeaderTitle(for tomorrow: HealthV5TomorrowPlan?) -> String {
        guard let tomorrow else {
            return "—"
        }
        return "\(tomorrow.title) · \(tomorrow.formattedMetricsSummary)"
    }

    private func trailingHeader(eyebrow: String, title: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(eyebrow)
                .font(.caption.weight(.medium))
                .foregroundStyle(HealthV5Colors.secondary)
            Text(title)
                .font(.headline.weight(.bold).monospacedDigit())
                .foregroundStyle(HealthV5Colors.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            Rule()
                .padding(.top, 2)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("duo.today.trailingHeader")
    }

    // MARK: - Actions & Toast

    private func openWhy(_ metric: HealthV5Metric) {
        guard healthV5.snapshot.canExplain(metric) else { return }
        localWhyMetric = metric
    }

    private func handleDetailJump(_ route: HealthV5DetailRoute) {
        switch route {
        case .readiness:
            selectedInspector = .readiness
        case .sleep:
            selectedInspector = .sleep
        case .triage:
            selectedInspector = .triage
        case .postWorkout:
            if hasCompletedWorkout(at: healthV5.currentDate) {
                selectedInspector = .postWorkoutSummary
            }
        case .vitals, .activityLoad, .trends, .workout:
            healthV5.openDetail(route)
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
                    store.undoLighterPlan()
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
