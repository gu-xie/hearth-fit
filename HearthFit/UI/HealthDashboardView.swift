import SwiftUI

struct HealthDashboardView: View {
    @Binding var dashboard: HealthDashboard
    let trendsRepository: any HealthTrendsRepository
    let initialRoute: HealthRoute?
    let initialWhy: HealthDashboard.WhyTopic?
    let initialTrendWindow: TrendWindow
    let onOpenToday: () -> Void
    let onOpenMuscles: () -> Void

    @Environment(WorkoutStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var navigationPath: [HealthRoute] = []
    @State private var wideRoute: HealthRoute?
    @State private var activeWhy: HealthDashboard.WhyTopic?
    @State private var activeEffortID: String?
    @State private var toastText: String?
    @State private var toastCanUndoEffort = false
    @State private var appliedInitialState = false

    init(
        dashboard: Binding<HealthDashboard>,
        trendsRepository: any HealthTrendsRepository = EmptyHealthTrendsRepository(),
        initialRoute: HealthRoute? = nil,
        initialWhy: HealthDashboard.WhyTopic? = nil,
        initialTrendWindow: TrendWindow = .sevenDays,
        onOpenToday: @escaping () -> Void = {},
        onOpenMuscles: @escaping () -> Void = {}
    ) {
        _dashboard = dashboard
        self.trendsRepository = trendsRepository
        self.initialRoute = initialRoute
        self.initialWhy = initialWhy
        self.initialTrendWindow = initialTrendWindow
        self.onOpenToday = onOpenToday
        self.onOpenMuscles = onOpenMuscles
    }

    private var plannedDayTitle: String {
        store.split.shortTitle
    }

    private var defaultWideRoute: HealthRoute {
        if dashboard.hasConflict || dashboard.pendingCount > 0 {
            return .triage
        }
        return .readiness
    }

    private var activeWideRoute: HealthRoute {
        wideRoute ?? navigationPath.last ?? defaultWideRoute
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            GeometryReader { bounds in
                let wide = bounds.size.width >= HealthTheme.Pane.breakpoint && dynamicTypeSize <= .xxLarge
                if wide {
                    wideSplitLayout(width: bounds.size.width)
                } else {
                    compactStackLayout
                }
            }
            .background(Brand.canvas.ignoresSafeArea())

            if let toastText {
                HealthToastBar(
                    text: toastText,
                    onUndo: toastCanUndoEffort && dashboard.canUndoEffort ? {
                        withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                            dashboard.undoEffort()
                            self.toastText = nil
                            self.toastCanUndoEffort = false
                        }
                    } : nil,
                    onDismiss: {
                        withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                            self.toastText = nil
                            self.toastCanUndoEffort = false
                        }
                    }
                )
                .padding(.horizontal, 14)
                .padding(.bottom, 10)
                .transition(reduceMotion ? .identity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        .toolbarBackground(HealthTheme.tabBarBackground, for: .tabBar)
        .toolbarBackground(.visible, for: .tabBar)
        .onAppear {
            guard !appliedInitialState else { return }
            appliedInitialState = true
            if let initialRoute {
                navigationPath = [initialRoute]
                wideRoute = initialRoute
            }
            if let initialWhy, dashboard.canExplain(initialWhy) {
                activeWhy = initialWhy
            }
        }
        .onChange(of: dashboard.lastToast) { _, newValue in
            guard let newValue else { return }
            showToast(newValue, canUndoEffort: false)
            dashboard.lastToast = nil
        }
        .sheet(item: $activeWhy) { topic in
            HealthWhySheet(
                breakdown: dashboard.whyBreakdown(for: topic),
                onDismiss: { activeWhy = nil }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .sheet(item: effortSheetBinding) { contributor in
            HealthEffortReviewSheet(
                contributor: contributor,
                currentDailyLoad: dashboard.strain ?? 0,
                onSave: { effort in
                    dashboard.review(contributor.id, effort: effort)
                    activeEffortID = nil
                    showToast("Updated \(contributor.title) effort to \(effort)/10", canUndoEffort: true)
                },
                onReset: {
                    dashboard.resetEffort(contributor.id)
                    activeEffortID = nil
                    showToast("Reset \(contributor.title) effort to 5/10 (default)", canUndoEffort: true)
                },
                onDismiss: { activeEffortID = nil }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
    }

    private func wideSplitLayout(width availableWidth: CGFloat) -> some View {
        let totalWidth = min(availableWidth, HealthTheme.Pane.maximum)
        let dividerWidth = HealthTheme.Pane.dividerWidth
        let usableWidth = max(0, totalWidth - dividerWidth)
        let leadingWidth = (usableWidth * HealthTheme.Pane.leadingFraction).rounded(.down)
        let trailingWidth = max(0, usableWidth - leadingWidth)
        let currentRoute = activeWideRoute

        return HStack(spacing: 0) {
            HealthOverviewView(
                dashboard: $dashboard,
                selectedRoute: currentRoute,
                wide: true,
                plannedDayTitle: plannedDayTitle,
                canApplyLighterPlan: store.canApplyLighterPlanFromHealth,
                onSelectRoute: { route in
                    selectWideRoute(route)
                },
                onOpenWhy: { topic in
                    openWhy(topic)
                },
                onOpenEffort: { contributorID in
                    activeEffortID = contributorID
                },
                onOpenToday: onOpenToday,
                onUseLighterPlan: {
                    if store.applyLighterPlanFromHealth() {
                        onOpenToday()
                    }
                },
                onOpenMuscles: onOpenMuscles
            )
            .frame(width: leadingWidth)
            .frame(maxHeight: .infinity)
            .clipped()
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("health.duo.leading")

            Rectangle()
                .fill(Brand.separator)
                .frame(width: dividerWidth)
                .frame(maxHeight: .infinity)
                .accessibilityHidden(true)

            detailView(for: currentRoute, wide: true)
                .id(currentRoute)
                .frame(width: trailingWidth)
                .frame(maxHeight: .infinity)
                .clipped()
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("health.duo.trailing")
        }
        .frame(width: totalWidth)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Brand.canvas.ignoresSafeArea())
        .tint(Brand.accent)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.duo.split")
    }

    private var compactStackLayout: some View {
        NavigationStack(path: $navigationPath) {
            HealthOverviewView(
                dashboard: $dashboard,
                selectedRoute: navigationPath.last,
                wide: false,
                plannedDayTitle: plannedDayTitle,
                canApplyLighterPlan: store.canApplyLighterPlanFromHealth,
                onSelectRoute: { route in
                    navigationPath.append(route)
                    wideRoute = route
                },
                onOpenWhy: { topic in
                    openWhy(topic)
                },
                onOpenEffort: { contributorID in
                    activeEffortID = contributorID
                },
                onOpenToday: onOpenToday,
                onUseLighterPlan: {
                    if store.applyLighterPlanFromHealth() {
                        onOpenToday()
                    }
                },
                onOpenMuscles: onOpenMuscles
            )
            .toolbar(.hidden, for: .navigationBar)
            .navigationDestination(for: HealthRoute.self) { route in
                detailView(for: route, wide: false)
                    .navigationTitle("")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbarBackground(HealthTheme.tabBarBackground, for: .tabBar)
                    .toolbarBackground(.visible, for: .tabBar)
            }
        }
        .tint(Brand.accent)
    }

    private func selectWideRoute(_ route: HealthRoute) {
        withAnimation(HealthTheme.transitionAnimation(reduceMotion: reduceMotion)) {
            wideRoute = route
        }
    }

    private var effortSheetBinding: Binding<HealthDashboard.StrainContributor?> {
        Binding(
            get: {
                guard let id = activeEffortID else { return nil }
                return dashboard.contributors.first(where: { $0.id == id })
            },
            set: { newValue in
                activeEffortID = newValue?.id
            }
        )
    }

    @ViewBuilder
    private func detailView(for route: HealthRoute, wide: Bool) -> some View {
        switch route {
        case .readiness:
            HealthReadinessDetailView(
                dashboard: $dashboard,
                wide: wide,
                onOpenWhy: { openWhy($0) }
            )

        case .sleep:
            HealthSleepDetailView(
                dashboard: $dashboard,
                wide: wide,
                onOpenWhy: { openWhy($0) }
            )

        case .strain:
            HealthStrainDetailView(
                dashboard: $dashboard,
                wide: wide,
                onOpenWhy: { openWhy($0) },
                onOpenEffort: { activeEffortID = $0 },
                onOpenWorkout: { workoutID in
                    if wide {
                        selectWideRoute(.workout(workoutID))
                    } else {
                        navigationPath.append(.workout(workoutID))
                    }
                }
            )

        case .trends:
            HealthTrendsDetailView(
                dashboard: dashboard,
                trendsRepository: trendsRepository,
                initialWindow: initialTrendWindow,
                wide: wide
            )

        case .vitals:
            HealthVitalsDetailView(
                dashboard: dashboard,
                trendsRepository: trendsRepository,
                wide: wide,
                onOpenWhy: { openWhy($0) }
            )

        case .workout(let id):
            if let index = dashboard.workouts.firstIndex(where: { $0.id == id }) {
                let contributor = dashboard.contributors.first(where: { $0.workoutID == id })
                HealthWorkoutDetailView(
                    workout: $dashboard.workouts[index],
                    contributor: contributor,
                    wide: wide,
                    onOpenEffort: { activeEffortID = $0 },
                    onToast: { showToast($0, canUndoEffort: false) }
                )
            } else {
                ContentUnavailableView("Workout unavailable", systemImage: "figure.strengthtraining.traditional")
                    .pageSurface()
            }

        case .triage:
            HealthTriageInboxView(
                dashboard: $dashboard,
                wide: wide,
                onOpenWorkout: { workoutID in
                    if wide {
                        selectWideRoute(.workout(workoutID))
                    } else {
                        navigationPath.append(.workout(workoutID))
                    }
                },
                onToast: { showToast($0, canUndoEffort: false) }
            )
        }
    }

    private func openWhy(_ topic: HealthDashboard.WhyTopic) {
        guard dashboard.canExplain(topic) else { return }
        activeWhy = topic
    }

    private func showToast(_ text: String, canUndoEffort: Bool) {
        withAnimation(HealthTheme.transitionAnimation(reduceMotion: reduceMotion)) {
            toastText = text
            toastCanUndoEffort = canUndoEffort
        }
    }
}

#if DEBUG
private struct HealthDashboardPreviewHost: View {
    @State var dashboard: HealthDashboard
    let repository: any HealthTrendsRepository

    var body: some View {
        HealthDashboardView(
            dashboard: $dashboard,
            trendsRepository: repository
        )
        .environment(WorkoutStore())
    }
}

#Preview("Health · Normal") {
    HealthDashboardPreviewHost(dashboard: .fixture(.normal), repository: SyntheticVaultTrendsRepository())
}
#Preview("Health · Duo Wide", traits: .fixedLayout(width: 840, height: 780)) {
    HealthDashboardPreviewHost(dashboard: .fixture(.normal), repository: SyntheticVaultTrendsRepository())
}
#Preview("Health · Low Readiness") {
    HealthDashboardPreviewHost(dashboard: .fixture(.low), repository: SyntheticVaultTrendsRepository())
}
#Preview("Health · Building") {
    HealthDashboardPreviewHost(dashboard: .fixture(.building), repository: SyntheticVaultTrendsRepository())
}
#Preview("Health · Permission Off") {
    HealthDashboardPreviewHost(dashboard: .fixture(.permission), repository: SyntheticVaultTrendsRepository())
}
#Preview("Health · Conflict") {
    HealthDashboardPreviewHost(dashboard: .fixture(.conflict), repository: SyntheticVaultTrendsRepository())
}
#Preview("Health · Empty") {
    HealthDashboardPreviewHost(dashboard: .fixture(.empty), repository: EmptyHealthTrendsRepository())
}
#endif
