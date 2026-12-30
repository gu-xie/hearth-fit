import HealthKit
import SwiftUI
import UIKit

@main
struct HearthFitApp: App {
    @State private var store: WorkoutStore
    @State private var liveAccess = LiveAccess()

    init() {
        let store = WorkoutStore(
            file: Self.logFile,
            healthClient: Self.healthClient,
            restActivityClient: Self.restActivityClient,
            restAlertClient: Self.restAlertClient
        )
        _store = State(initialValue: store)
        RestTimerIntentBridge.adjustRest = { [weak store] seconds, sessionID, restToken in
            await store?.adjustRestFromIntent(by: seconds, sessionID: sessionID, restToken: restToken)
        }
        RestTimerIntentBridge.skipRest = { [weak store] sessionID, restToken in
            await store?.skipRestFromIntent(sessionID: sessionID, restToken: restToken)
        }
        RestNotificationDelegate.install()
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
    // Exercise both appearances without changing the simulator's system settings.
    private static var testAppearance: ColorScheme? {
        let environment = ProcessInfo.processInfo.environment
        guard let key = environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil else { return nil }
        switch environment["HEARTH_TEST_APPEARANCE"] {
        case "light": return .light
        case "dark": return .dark
        default: return nil
        }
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
            case .health: "heart.fill"
            }
        }
    }

    @State private var tab: Tab = .today
    @State private var privacyShield = PrivacyShield()
    @State private var restCompleted = 0
    @Environment(WorkoutStore.self) private var store
    @Environment(LiveAccess.self) private var liveAccess
    @Environment(\.scenePhase) private var scene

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
                AdaptiveTabs(selection: $tab, destinations: Tab.allCases) { destination in
                    Label(destination.rawValue, systemImage: destination.symbol)
                } content: { destination in
                    switch destination {
                    case .today:
                        if let session = store.log.active {
                            ActiveWorkoutView(session: session)
                        } else if let summary = store.completedSummarySession {
                            WorkoutSummarySheet(session: summary)
                        } else {
                            WorkoutView(gym: gym)
                        }
                    case .week: WeekView()
                    case .muscles: MusclesView()
                    case .journal: JournalView { tab = .today }
                    case .health: Text("Health")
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
            if url.scheme == "hearthfit" { tab = .today }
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

/// The system places the tab bar in the Duo side rail. Keep one hierarchy
/// across posture changes so each destination retains its local state.
private struct AdaptiveTabs<Destination: Hashable, TabLabel: View, Content: View>: View {
    @Binding var selection: Destination
    let destinations: [Destination]
    @ViewBuilder let label: (Destination) -> TabLabel
    @ViewBuilder let content: (Destination) -> Content

    var body: some View {
        TabView(selection: $selection) {
            ForEach(destinations, id: \.self) { destination in
                content(destination)
                    .tabItem { label(destination) }
                    .tag(destination)
            }
        }
    }
}
