import HealthKit
import SwiftUI
import UIKit

@main
struct HearthFitApp: App {
    @State private var store: WorkoutStore
    @State private var liveAccess = LiveAccess()

    init() {
        Self.configureOpaqueTabBar()
        let store = WorkoutStore(
            file: Self.logFile,
            healthClient: Self.healthClient,
            restActivityClient: Self.restActivityClient,
            restAlertClient: Self.restAlertClient
        )
        #if DEBUG
        if Self.hasFlag("-health-demo-gym"), store.log.gym == nil {
            var setup = TrainingSetup(log: store.log)
            setup.days = 3
            setup.goal = .balanced
            setup.minutes = 45
            setup.gym = Gym.starters.first ?? Gym(name: "Full gym", equipment: Set(Equipment.allCases))
            _ = store.finishSetup(setup)
        }
        #endif
        _store = State(initialValue: store)
        RestTimerIntentBridge.adjustRest = { [weak store] seconds, sessionID, restToken in
            await store?.adjustRestFromIntent(by: seconds, sessionID: sessionID, restToken: restToken)
        }
        RestTimerIntentBridge.skipRest = { [weak store] sessionID, restToken in
            await store?.skipRestFromIntent(sessionID: sessionID, restToken: restToken)
        }
        RestNotificationDelegate.install()
    }

    private static func configureOpaqueTabBar() {
        let appearance = UITabBarAppearance()
        appearance.configureWithOpaqueBackground()
        appearance.backgroundColor = UIColor(HealthTheme.tabBarBackground)
        appearance.shadowColor = UIColor(Brand.separator)
        UITabBar.appearance().standardAppearance = appearance
        UITabBar.appearance().scrollEdgeAppearance = appearance
        UITabBar.appearance().isTranslucent = false
    }

    private static var restAlertClient: (any RestAlertClient)? {
        #if DEBUG
        let environment = ProcessInfo.processInfo.environment
        if let key = environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil {
            if environment["HEARTH_TEST_REST_ALERTS"] != "simulator" {
                return nil
            }
        }
        #endif
        return UserNotificationRestAlertClient()
    }

    private static var restActivityClient: (any RestActivityClient)? {
        #if DEBUG
        if ProcessInfo.processInfo.environment["HEARTH_TEST_LIVE_ACTIVITY"] == "disabled" {
            return DisabledRestActivityClient()
        }
        #endif
        #if canImport(ActivityKit)
        return ActivityKitRestClient()
        #else
        return nil
        #endif
    }

    private static var healthClient: (any WorkoutHealthClient)? {
        #if DEBUG
        let environment = ProcessInfo.processInfo.environment
        if let key = environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil {
            if environment["HEARTH_TEST_HEALTH"] == "fixture" { return FixtureHealthClient() }
            if environment["HEARTH_TEST_HEALTH"] == "fixture-core" { return FixtureHealthClient(strengthType: .coreTraining) }
            #if targetEnvironment(simulator)
            if environment["HEARTH_TEST_HEALTH"] != "simulator" { return nil }
            #else
            return nil
            #endif
        }
        #endif
        guard HKHealthStore.isHealthDataAvailable() else { return nil }
        return AppleHealthClient()
    }

    private static var logFile: LocalLog {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value) {
            return LocalLog(url: URL.applicationSupportDirectory.appending(path: "UITests/\(key).json"))
        }
        #endif
        return .application
    }

    #if DEBUG
    fileprivate static func launchArgumentValue(for flag: String) -> String? {
        let args = ProcessInfo.processInfo.arguments
        guard let idx = args.firstIndex(of: flag), args.indices.contains(idx + 1) else { return nil }
        return args[idx + 1]
    }

    fileprivate static func hasFlag(_ flag: String) -> Bool {
        ProcessInfo.processInfo.arguments.contains(flag)
    }

    // Exercise both appearances without changing the simulator's system settings.
    private static var testAppearance: ColorScheme? {
        if let arg = launchArgumentValue(for: "-health-appearance") {
            switch arg.lowercased() {
            case "light": return .light
            case "dark": return .dark
            default: break
            }
        }
        let environment = ProcessInfo.processInfo.environment
        if let key = environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil {
            switch environment["HEARTH_TEST_APPEARANCE"] {
            case "light": return .light
            case "dark": return .dark
            default: return nil
            }
        }
        return nil
    }
    #endif

    var body: some Scene {
        WindowGroup {
            RootView()
                .tint(Brand.accent)
                .environment(store)
                .environment(liveAccess)
                #if DEBUG
                .preferredColorScheme(Self.testAppearance)
                #endif
        }
    }
}

/// Covers the entire scene—including presented sheets—when backgrounded so
/// memory-only imported Apple Health details are not captured in app-switcher snapshots.
@MainActor
private final class PrivacyShield {
    private var window: UIWindow?

    func setVisible(_ visible: Bool) {
        if visible {
            guard window == nil else {
                UIView.performWithoutAnimation { window?.isHidden = false }
                return
            }
            guard let scene = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene })
                .first(where: { $0.activationState == .foregroundActive || $0.activationState == .foregroundInactive })
                ?? UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first
            else { return }
            let cover = UIWindow(windowScene: scene)
            cover.windowLevel = .alert + 1
            cover.isUserInteractionEnabled = false
            let host = UIHostingController(rootView: PrivacyShieldView())
            host.view.backgroundColor = UIColor(Brand.canvas)
            cover.rootViewController = host
            UIView.performWithoutAnimation {
                cover.isHidden = false
                cover.layoutIfNeeded()
            }
            window = cover
        } else if let cover = window {
            UIView.performWithoutAnimation {
                cover.isHidden = true
            }
            window = nil
        }
    }
}

private struct PrivacyShieldView: View {
    var body: some View {
        ZStack {
            Brand.canvas.ignoresSafeArea()
            VStack(spacing: 12) {
                Image(systemName: "dumbbell.fill")
                    .font(.system(size: 32, weight: .semibold))
                    .foregroundStyle(Brand.accent)
                Text("Hearth Fit")
                    .font(.title3.weight(.bold))
                    .foregroundStyle(Brand.text)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Hearth Fit privacy cover")
        .accessibilityIdentifier("privacyShield")
    }
}

struct RootView: View {
    private enum Tab: String, CaseIterable {
        case today = "Today"
        case week = "Week"
        case muscles = "Muscles"
        case journal = "Journal"
        case health = "Health"

        var symbol: String {
            switch self {
            case .today: "dumbbell.fill"
            case .week: "calendar"
            case .muscles: "figure.arms.open"
            case .journal: "book.closed"
            case .health: "waveform.path.ecg"
            }
        }
    }

    @State private var tab: Tab
    @State private var healthDashboard: HealthDashboard
    @State private var privacyShield = PrivacyShield()
    @State private var restCompleted = 0
    @Environment(WorkoutStore.self) private var store
    @Environment(LiveAccess.self) private var liveAccess
    @Environment(\.scenePhase) private var scene

    private let healthTrendsRepository: any HealthTrendsRepository
    private let initialHealthRoute: HealthRoute?
    private let initialHealthWhy: HealthDashboard.WhyTopic?
    private let initialTrendWindow: TrendWindow

    init() {
        #if DEBUG
        let env = ProcessInfo.processInfo.environment
        let stateRaw = HearthFitApp.launchArgumentValue(for: "-health-state") ?? env["HEARTH_HEALTH_STATE"]
        let demoState = stateRaw.flatMap { HealthDemoState(rawValue: $0.lowercased()) }
        var initialDashboard = demoState.map(HealthDashboard.fixture) ?? HealthDashboard()
        if HearthFitApp.hasFlag("-health-brief") || env["HEARTH_HEALTH_BRIEF"] == "1" {
            initialDashboard.morningBriefOpen = true
        }
        let repo: any HealthTrendsRepository = (demoState != nil && demoState != .empty)
            ? SyntheticVaultTrendsRepository()
            : EmptyHealthTrendsRepository()
        let startTab: Tab = (HearthFitApp.hasFlag("-health-tab") || env["HEARTH_HEALTH_TAB"] == "1") ? .health : .today
        let detailArg = HearthFitApp.launchArgumentValue(for: "-health-detail") ?? env["HEARTH_HEALTH_DETAIL"]
        let whyArg = HearthFitApp.launchArgumentValue(for: "-health-why") ?? env["HEARTH_HEALTH_WHY"]
        let windowArg = HearthFitApp.launchArgumentValue(for: "-health-trend-window") ?? env["HEARTH_HEALTH_TREND_WINDOW"]

        _tab = State(initialValue: startTab)
        _healthDashboard = State(initialValue: initialDashboard)
        healthTrendsRepository = repo
        initialHealthRoute = Self.parseHealthRoute(detailArg)
        initialHealthWhy = whyArg.flatMap { HealthDashboard.WhyTopic(rawValue: $0.lowercased()) }
        initialTrendWindow = windowArg.flatMap { TrendWindow(rawValue: $0.lowercased()) } ?? .sevenDays
        #else
        _tab = State(initialValue: .today)
        _healthDashboard = State(initialValue: HealthDashboard())
        healthTrendsRepository = EmptyHealthTrendsRepository()
        initialHealthRoute = nil
        initialHealthWhy = nil
        initialTrendWindow = .sevenDays
        #endif
    }

    #if DEBUG
    private static func parseHealthRoute(_ raw: String?) -> HealthRoute? {
        guard let raw else { return nil }
        switch raw.lowercased() {
        case "readiness": return .readiness
        case "sleep": return .sleep
        case "strain": return .strain
        case "trends": return .trends
        case "vitals": return .vitals
        case "workout-push": return .workout("workout-push")
        case "workout-hiit": return .workout("workout-hiit")
        case "triage": return .triage
        default: return nil
        }
    }
    #endif

    private var healthTabBadge: TabBadge {
        if healthDashboard.hasConflict { return .conflict }
        if healthDashboard.pendingCount > 0 { return .count(healthDashboard.pendingCount) }
        return .none
    }

    private var shouldConcealDetails: Bool {
        scene != .active && (liveAccess.configured || store.log.health?.importWorkouts == true || !store.health.workouts.isEmpty)
    }

    var body: some View {
        Group {
            if store.loadFailed {
                ContentUnavailableView {
                    Label("Couldn’t open your log", systemImage: "externaldrive.badge.exclamationmark")
                } description: {
                    Text("Your file is unchanged. Try again before recording a workout.")
                } actions: {
                    Button("Try again") { store.reload() }
                }
            } else if let gym = store.log.gym {
                AdaptiveTabs(
                    selection: $tab,
                    destinations: Tab.allCases,
                    badge: { $0 == .health ? healthTabBadge : .none },
                    title: \.rawValue,
                    symbol: \.symbol
                ) { destination in
                    switch destination {
                    case .today:
                        if let session = store.log.active {
                            ActiveWorkoutView(session: session)
                        } else if let summary = store.completedSummarySession {
                            WorkoutSummarySheet(session: summary)
                        } else {
                            WorkoutView(
                                gym: gym,
                                healthReadinessScore: healthDashboard.readiness.score,
                                showLighterSuggestion: healthDashboard.suggestLightDay,
                                onDismissHealthSuggestion: { healthDashboard.dismissSuggestion() }
                            )
                        }
                    case .week:
                        WeekView()
                    case .muscles:
                        MusclesView()
                    case .journal:
                        JournalView { tab = .today }
                    case .health:
                        HealthDashboardView(
                            dashboard: $healthDashboard,
                            trendsRepository: healthTrendsRepository,
                            initialRoute: initialHealthRoute,
                            initialWhy: initialHealthWhy,
                            initialTrendWindow: initialTrendWindow,
                            onOpenToday: { tab = .today },
                            onOpenMuscles: { tab = .muscles }
                        )
                    }
                }
            } else {
                WelcomeView(log: store.log)
            }
        }
        // Keep the deadline independent of the selected tab and any open
        // movement preview. SwiftUI cancels this task on adjustment or skip.
        .task(id: store.log.active?.restUntil) {
            guard let deadline = store.log.active?.restUntil else { return }
            let remaining = deadline.timeIntervalSinceNow
            if remaining > 0 {
                do { try await Task.sleep(for: .seconds(remaining)) }
                catch { return }
            }
            guard !Task.isCancelled, store.expireRestIfNeeded() else { return }
            if remaining > 0, scene == .active, store.log.effectiveRestAlertsEnabled {
                restCompleted += 1
            }
        }
        .sensoryFeedback(.success, trigger: restCompleted)
        .onChange(of: scene, initial: true) {
            privacyShield.setVisible(shouldConcealDetails)
            if scene == .active {
                liveAccess.refresh()
                if !store.expireRestIfNeeded() { store.syncRestActivity() }
                store.replanForHealth()
                refreshHealth()
            }
        }
        .onOpenURL { url in
            if url.scheme == "hearthfit" {
                tab = url.host == "health" ? .health : .today
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: RestNotificationDelegate.openActiveWorkoutNotification)) { _ in
            tab = .today
        }
        .onChange(of: shouldConcealDetails) {
            privacyShield.setVisible(shouldConcealDetails)
        }
        .onChange(of: store.log.history.first?.id) { refreshHealth() }
        .onChange(of: tab) { if tab == .journal { refreshHealth() } }
        .alert("Hearth Fit", isPresented: Binding(
            get: { store.message != nil },
            set: { if !$0 { store.message = nil } }
        )) { Button("OK") { store.message = nil } } message: {
            Text(store.message ?? "")
        }
    }

    private func refreshHealth() {
        guard !store.loadFailed, store.log.health?.importWorkouts == true else { return }
        Task { await store.health.refresh(in: store) }
    }
}

private enum TabBadge: Equatable {
    case none
    case count(Int)
    case conflict

    var text: String? {
        switch self {
        case .none: nil
        case .count(let value): value > 0 ? "\(value)" : nil
        case .conflict: "!"
        }
    }

    var isConflict: Bool {
        self == .conflict
    }
}

/// Keep one tab hierarchy so folding/unfolding preserves selection and workout state.
/// On wide Duo layouts (>= 720pt), replaces the native tab bar with a 100% opaque
/// full-width 5-tab bar matching Health v2.
private struct AdaptiveTabs<Destination: Hashable, Content: View>: View {
    @Binding var selection: Destination
    let destinations: [Destination]
    let badge: (Destination) -> TabBadge
    let title: (Destination) -> String
    let symbol: (Destination) -> String
    @ViewBuilder let content: (Destination) -> Content

    var body: some View {
        GeometryReader { bounds in
            let wide = bounds.size.width >= HealthTheme.Pane.breakpoint
            VStack(spacing: 0) {
                TabView(selection: $selection) {
                    ForEach(destinations, id: \.self) { destination in
                        let tabBadge = badge(destination)
                        content(destination)
                            .toolbar(wide ? .hidden : .visible, for: .tabBar)
                            .toolbarBackground(HealthTheme.tabBarBackground, for: .tabBar)
                            .toolbarBackground(.visible, for: .tabBar)
                            .tabItem { Label(title(destination), systemImage: symbol(destination)) }
                            .badge(tabBadge.text)
                            .tag(destination)
                    }
                }
                .tint(Brand.accent)
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                if wide {
                    bottomBar
                }
            }
            .background(HealthTheme.tabBarBackground.ignoresSafeArea())
        }
    }

    private var bottomBar: some View {
        HStack(spacing: 0) {
            ForEach(destinations, id: \.self) { destination in
                let selected = destination == selection
                let tabBadge = badge(destination)
                Button {
                    selection = destination
                } label: {
                    VStack(spacing: 4) {
                        Image(systemName: symbol(destination))
                            .font(.system(size: 18, weight: selected ? .semibold : .medium))
                            .frame(height: 20)
                            .overlay(alignment: .topTrailing) {
                                if let badgeText = tabBadge.text {
                                    Text(badgeText)
                                        .font(.system(size: 10, weight: .bold))
                                        .monospacedDigit()
                                        .foregroundStyle(Brand.onAccent)
                                        .padding(.horizontal, 5)
                                        .frame(minWidth: 16, minHeight: 16)
                                        .background(
                                            tabBadge.isConflict ? Brand.danger : Brand.accent,
                                            in: Capsule()
                                        )
                                        .offset(x: 11, y: -6)
                                }
                            }
                        Text(title(destination))
                            .font(.system(size: 11, weight: selected ? .semibold : .medium))
                            .lineLimit(1)
                    }
                    .foregroundStyle(selected ? Brand.accent : Brand.secondary)
                    .frame(maxWidth: .infinity, minHeight: HealthTheme.Pane.tabBarMinHeight)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(title(destination))
                .accessibilityValue(tabBadge.text ?? "")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .frame(maxWidth: HealthTheme.Pane.maximum)
        .padding(.horizontal, 8)
        .frame(maxWidth: .infinity)
        .background(HealthTheme.tabBarBackground.ignoresSafeArea(edges: .bottom))
        .overlay(alignment: .top) {
            Rectangle()
                .fill(Brand.separator)
                .frame(height: HealthTheme.Pane.dividerWidth)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("wideTabs")
    }
}
