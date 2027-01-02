import SwiftUI

/// Adaptive Health tab entry point supporting iPhone Duo Wide (45%/55% split pane)
/// and automatic single-column reflow on compact iPhone screens or AX3 Dynamic Type.
/// Embeds `HealthDrilldownView(wide: true)` + `HealthV5DetailView(wide: true)` with zero duplication.
struct DuoHealthSplitView: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var selectedRoute: HealthV5DetailRoute? = nil
    @State private var toastDismissTask: Task<Void, Never>? = nil

    private var defaultRoute: HealthV5DetailRoute {
        if healthV5.showingPostWorkoutSummary {
            return .postWorkout
        }
        if let active = healthV5.activeHealthDetail {
            return active
        }
        if healthV5.snapshot.hasConflictAlert || healthV5.snapshot.openAlertCount > 0 {
            return .triage
        }
        return .readiness
    }

    private var activeRoute: HealthV5DetailRoute {
        if healthV5.showingPostWorkoutSummary {
            return .postWorkout
        }
        return selectedRoute ?? defaultRoute
    }

    var body: some View {
        GeometryReader { bounds in
            let wide = bounds.size.width >= HealthV5Layout.duoBreakpoint && dynamicTypeSize <= .xxLarge
            if wide {
                wideSplitLayout(totalWidth: bounds.size.width)
            } else {
                HealthDrilldownView()
            }
        }
        .background(HealthV5Colors.canvas.ignoresSafeArea())
    }

    private func wideSplitLayout(totalWidth: CGFloat) -> some View {
        let contentWidth = min(totalWidth, HealthV5Layout.duoMaxWidth)
        let usable = max(0, contentWidth - HealthV5Layout.duoDividerWidth)
        let leadingWidth = max(0, (usable * HealthV5Layout.duoLeadingFraction).rounded(.down))

        return ZStack(alignment: .bottom) {
            HStack(alignment: .top, spacing: 0) {
                ScrollView {
                    HealthDrilldownView(
                        wide: true,
                        selectedRoute: activeRoute,
                        onSelectRoute: { route in
                            selectRoute(route)
                        },
                        onOpenWhy: { metric in
                            openWhy(metric)
                        }
                    )
                    .padding(.horizontal, 16)
                    .padding(.top, 10)
                    .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(width: leadingWidth)
                .frame(maxHeight: .infinity, alignment: .top)
                .accessibilityIdentifier("duo.health.leading")

                Rectangle()
                    .fill(HealthV5Colors.separator)
                    .frame(width: HealthV5Layout.duoDividerWidth)
                    .frame(maxHeight: .infinity)
                    .accessibilityHidden(true)

                ScrollView {
                    HealthV5DetailView(
                        route: activeRoute,
                        wide: true,
                        onSelectRoute: { route in
                            selectRoute(route)
                        },
                        onOpenWhy: { metric in
                            openWhy(metric)
                        },
                        onDismiss: {
                            let fallback: HealthV5DetailRoute = (healthV5.snapshot.hasConflictAlert || healthV5.snapshot.openAlertCount > 0)
                                ? .triage
                                : .readiness
                            selectRoute(fallback)
                        }
                    )
                    .padding(.horizontal, 16)
                    .padding(.top, 10)
                    .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                .accessibilityIdentifier("duo.health.trailing")
                .workoutStartPane()
            }
            .frame(maxWidth: HealthV5Layout.duoMaxWidth, maxHeight: .infinity, alignment: .top)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background(HealthV5Colors.canvas)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("duo.health.split")

            if let toast = healthV5.toast {
                healthToastBar(toast)
            }
        }
        .onChange(of: healthV5.activeHealthDetail) { _, newDetail in
            if let newDetail {
                selectedRoute = newDetail
                if newDetail != .postWorkout {
                    healthV5.showingPostWorkoutSummary = false
                }
            }
        }
        .onChange(of: healthV5.showingPostWorkoutSummary) { _, isShowing in
            if isShowing {
                selectedRoute = .postWorkout
            }
        }
        .onChange(of: healthV5.toast?.id) { _, newID in
            scheduleToastAutoDismiss(hasToast: newID != nil)
        }
        .sheet(
            isPresented: Binding(
                get: { healthV5.activeWhyMetric != nil },
                set: { if !$0 { healthV5.activeWhyMetric = nil } }
            )
        ) {
            if let metric = healthV5.activeWhyMetric {
                HealthWhySheet(metric: metric) { detailRoute in
                    selectRoute(detailRoute)
                }
            }
        }
    }

    private func selectRoute(_ route: HealthV5DetailRoute) {
        if route == .sleep {
            healthV5.sleepDestination = SleepDestination(origin: "Health")
            return
        }
        withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
            if route == .postWorkout {
                healthV5.showingPostWorkoutSummary = true
                selectedRoute = .postWorkout
            } else {
                healthV5.showingPostWorkoutSummary = false
                selectedRoute = route
                healthV5.activeHealthDetail = route
            }
        }
    }

    private func openWhy(_ metric: HealthV5Metric) {
        guard healthV5.snapshot.canExplain(metric) else { return }
        healthV5.openWhy(metric)
    }

    private func healthToastBar(_ toast: HealthV5Toast) -> some View {
        HStack(spacing: 12) {
            Text(toast.message)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
            if let undoTitle = toast.undoTitle {
                Button(undoTitle) {
                    healthV5.performToastUndo()
                }
                .font(.footnote.weight(.bold))
                .foregroundStyle(HealthV5Colors.accent)
                .frame(minWidth: 44, minHeight: 40)
                .buttonStyle(.plain)
                .accessibilityIdentifier("healthv5.toast.undo")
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
        .accessibilityIdentifier("healthv5.toast")
    }

    private func scheduleToastAutoDismiss(hasToast: Bool) {
        toastDismissTask?.cancel()
        guard hasToast else { return }
        toastDismissTask = Task {
            try? await Task.sleep(for: .seconds(7))
            guard !Task.isCancelled else { return }
            healthV5.dismissToast()
        }
    }
}
