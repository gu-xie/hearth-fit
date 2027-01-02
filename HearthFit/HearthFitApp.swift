import HealthKit
import SwiftUI
import UIKit

@main
struct HearthFitApp: App {
    @State private var store: WorkoutStore
    @State private var liveAccess: LiveAccess
    @State private var healthV5: HealthV5Store
    @State private var healthImport: AppleHealthImport
    @State private var trainingSync: TrainingSyncController
    @State private var accountVault: AccountVaultController
    @State private var appearanceStore: AppAppearanceStore
    @State private var onboarding: OnboardingV2Store

    init() {
        #if DEBUG && targetEnvironment(simulator)
        ReplicaProbe.prepare()
        if ProcessInfo.processInfo.arguments.contains("-workout-start-fixture"),
           ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil {
            setenv("HEARTH_UI_TEST_STORE", UUID().uuidString, 1)
            setenv("HEARTH_TEST_LIVE_ACTIVITY", "disabled", 1)
            if ProcessInfo.processInfo.arguments.contains("-workout-start-light") {
                setenv("HEARTH_TEST_APPEARANCE", "light", 1)
            }
        }
        if let fixture = SyncFixture.current {
            setenv("HEARTH_UI_TEST_STORE", UUID().uuidString, 1)
            setenv("HEARTH_TEST_HEALTH", "fixture", 1)
            setenv("HEARTH_TEST_APPEARANCE", fixture.theme, 1)
        }
        #endif
        Self.configureOpaqueTabBar()
        let defaults = Self.healthV5Defaults
        let appearanceStore = AppAppearanceStore(defaults: defaults)
        Self.applyWindowAppearance(Self.resolvedInitialAppearance(stored: appearanceStore.appearance))
        let logFile = Self.logFile
        let store = WorkoutStore(
            file: logFile,
            healthClient: Self.healthClient,
            restActivityClient: Self.restActivityClient,
            restAlertClient: Self.restAlertClient
        )
        #if DEBUG
        if (HealthV5DebugLaunch.shouldSkipSetup() || SyncFixture.current != nil), store.log.gym == nil {
            store.save { log in
                var setup = TrainingSetup(log: log)
                setup.days = 3
                setup.minutes = 45
                setup.gym = Gym(name: "Home Gym", equipment: Set(Equipment.allCases), unit: .lb)
                try setup.apply(to: &log)
                #if targetEnvironment(simulator)
                if ProcessInfo.processInfo.arguments.contains("-workout-start-fixture") {
                    try log.addWorkoutStartHistory(gym: setup.gym)
                    if ProcessInfo.processInfo.arguments.contains("-workout-start-weights") {
                        log.startWithSuggestions = false
                    }
                }
                #endif
            }
        }
        #endif
        #if DEBUG
        let pinnedClock: (@Sendable () -> Date)?
        if let fixedDate = HealthV5DebugLaunch.debugClockDate() {
            pinnedClock = { fixedDate }
        } else {
            pinnedClock = nil
        }
        let healthV5 = HealthV5Store(
            defaults: Self.healthV5Defaults,
            clock: pinnedClock
        )
        healthV5.applyDebugLaunch()
        #else
        let healthV5 = HealthV5Store(defaults: Self.healthV5Defaults)
        #endif
        if let saved = Self.healthV5Defaults.object(forKey: SleepGoal.key) as? Int {
            healthV5.snapshot.bedtime.sleepGoal = HealthV5SleepGoal(minutes: saved)
        }
        #if DEBUG
        let credentialsStore = Self.vaultCredentialsStore
        #if targetEnvironment(simulator)
        StagingLinkGate.prepareUpgradeIfRequested(store: credentialsStore)
        #endif
        let trainingSync = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            credentials: VaultCredentialsStore.resolveActiveCredentials(store: credentialsStore),
            credentialsProvider: { VaultCredentialsStore.resolveActiveCredentials(store: credentialsStore) },
            queueStore: TrainingSyncQueueStore.forLogURL(logFile.url)
        )
        #else
        let credentialsStore = VaultCredentialsStore()
        let trainingSync = TrainingSyncController(
            store: store,
            healthV5: healthV5,
            credentials: VaultCredentialsStore.resolveActiveCredentials(),
            credentialsProvider: { VaultCredentialsStore.resolveActiveCredentials() },
            queueStore: TrainingSyncQueueStore.forLogURL(logFile.url)
        )
        #endif
        let liveAccess = LiveAccess(
            credentialsProvider: { VaultCredentialsStore.resolveActiveCredentials(store: credentialsStore) }
        )
        let deviceName = Self.accountDeviceModel
        let accountVault = AccountVaultController(
            controlPlane: AccountControlPlaneClient(baseURL: AccountControlPlaneConfig.resolveBaseURL()),
            sessionStore: Self.accountSessionStore,
            credentialsStore: credentialsStore,
            identityStore: Self.deviceIdentityStore,
            webAuthLauncher: ASWebAuthenticationSessionLauncher(),
            trainingSync: trainingSync,
            pathMonitor: SystemReplicaPathMonitor(),
            deviceDisplayNameProvider: { deviceName }
        )
        let healthImport = AppleHealthImport(trends: trainingSync, healthV5: healthV5, workouts: store)
        #if DEBUG && targetEnvironment(simulator)
        if let fixture = SyncFixture.current {
            healthImport.configureFixture(fixture.state, health: healthV5)
        }
        #endif
        healthImport.registerBackgroundImport()
        healthImport.history.onRevoked = { [weak accountVault] in
            accountVault?.handleLocalDeviceRevoked()
        }
        liveAccess.coordinator.onDeviceRevoked = { [weak accountVault] in
            accountVault?.handleLocalDeviceRevoked()
        }
        accountVault.onVaultLinked = { [weak liveAccess, weak healthImport] creds in
            healthImport?.vaultLinked()
            _ = await liveAccess?.onVaultLinked(credentials: creds)
        }
        accountVault.onVaultUnlinked = { [weak liveAccess, weak healthImport] in
            healthImport?.vaultUnlinked()
            liveAccess?.clearVaultCache()
        }
        trainingSync.onSyncSucceeded = { [weak liveAccess, weak healthImport] creds in
            healthImport?.didSyncVault()
            await liveAccess?.syncIfPaired(credentials: creds)
        }
        let onboarding = OnboardingV2Store(defaults: Self.healthV5Defaults)
        let hasExistingTrainingData = store.log.gym != nil
            || store.log.selectedGymID != nil
            || store.log.setupGymID != nil
            || !store.log.history.isEmpty
            || store.log.active != nil
        onboarding.reconcileLaunchState(
            hasExistingTrainingData: hasExistingTrainingData,
            isPaired: accountVault.isPaired,
            isAccountLinked: accountVault.session?.isAccountLinkedPairing == true,
            isSignedIn: accountVault.isSignedIn
        )
        _store = State(initialValue: store)
        _liveAccess = State(initialValue: liveAccess)
        _healthV5 = State(initialValue: healthV5)
        _healthImport = State(initialValue: healthImport)
        _trainingSync = State(initialValue: trainingSync)
        #if DEBUG && targetEnvironment(simulator)
        _accountVault = State(initialValue: AccountDeviceFixture.controllerIfRequested() ?? accountVault)
        #else
        _accountVault = State(initialValue: accountVault)
        #endif
        _appearanceStore = State(initialValue: appearanceStore)
        _onboarding = State(initialValue: onboarding)
        RestTimerIntentBridge.adjustRest = { [weak store] seconds, sessionID, restToken in
            await store?.adjustRestFromIntent(by: seconds, sessionID: sessionID, restToken: restToken)
        }
        RestTimerIntentBridge.skipRest = { [weak store] sessionID, restToken in
            await store?.skipRestFromIntent(sessionID: sessionID, restToken: restToken)
        }
        RestNotificationDelegate.install()
        #if DEBUG && targetEnvironment(simulator)
        ReplicaProbe.mark("init-complete")
        #endif
    }

    /// The user-assigned name can be generic or personal. Register the hardware
    /// model on both enrollment and reattachment so other phones can identify it.
    private static var accountDeviceModel: String {
        #if targetEnvironment(simulator)
        let identifier = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] ?? ""
        #else
        var info = utsname()
        guard uname(&info) == 0 else { return UIDevice.current.model }
        let identifier = withUnsafeBytes(of: &info.machine) {
            String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self)
        }
        #endif
        return AccountDeviceView.modelName(for: identifier) ?? UIDevice.current.model
    }

    private static func configureOpaqueTabBar() {
        let appearance = UITabBarAppearance()
        appearance.configureWithOpaqueBackground()
        appearance.backgroundColor = UIColor(HealthV5Colors.tabBarBg)
        appearance.shadowColor = UIColor(HealthV5Colors.separator)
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

    private static var healthV5Defaults: UserDefaults {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value),
           let suite = UserDefaults(suiteName: "app.hearthfit.uitest.\(key.uuidString)") {
            return suite
        }
        #endif
        return .standard
    }

    private static var accountSessionStore: KeychainAccountSessionStore {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value) {
            return KeychainAccountSessionStore(service: "app.hearthfit.uitest.\(key.uuidString).account")
        }
        #endif
        return KeychainAccountSessionStore()
    }

    private static var vaultCredentialsStore: VaultCredentialsStore {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value) {
            return VaultCredentialsStore(service: "app.hearthfit.uitest.\(key.uuidString).vault")
        }
        #endif
        return VaultCredentialsStore()
    }

    private static var deviceIdentityStore: KeychainDeviceIdentityStore {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value) {
            return KeychainDeviceIdentityStore(service: "app.hearthfit.uitest.\(key.uuidString).identity")
        }
        #endif
        return KeychainDeviceIdentityStore()
    }

    private static var logFile: LocalLog {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"],
           let key = UUID(uuidString: value) {
            return LocalLog(url: URL.applicationSupportDirectory.appending(path: "UITests/\(key).json"))
        }
        if HealthV5DebugLaunch.shouldSkipSetup() {
            return LocalLog(url: FileManager.default.temporaryDirectory.appending(path: "healthv5-debug-\(UUID().uuidString).json"))
        }
        #endif
        return .application
    }

    #if DEBUG
    // Exercise both appearances without changing the simulator's system settings.
    private static var testAppearanceOverride: AppAppearance? {
        let environment = ProcessInfo.processInfo.environment
        let hasTestStore = environment["HEARTH_UI_TEST_STORE"].flatMap(UUID.init(uuidString:)) != nil
        guard hasTestStore || HealthV5DebugLaunch.hasAnyHealthV5Arg() else { return nil }
        switch environment["HEARTH_TEST_APPEARANCE"] {
        case "light": return .light
        case "dark": return .dark
        default: return nil
        }
    }
    #endif

    private static func resolvedInitialAppearance(stored: AppAppearance) -> AppAppearance {
        #if DEBUG
        if let override = testAppearanceOverride {
            return override
        }
        #endif
        return stored
    }

    private var effectiveAppearance: AppAppearance {
        Self.resolvedInitialAppearance(stored: appearanceStore.appearance)
    }

    private static func applyWindowAppearance(_ appearance: AppAppearance) {
        let style = appearance.uiUserInterfaceStyle
        let canvas = UIColor(Brand.canvas)
        for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
            for window in scene.windows {
                window.overrideUserInterfaceStyle = style
                window.backgroundColor = canvas
            }
        }
    }

    var body: some Scene {
        let activeAppearance = effectiveAppearance
        WindowGroup {
            Group {
                #if DEBUG
                if let fixture = SyncFixture.current {
                    SyncFixtureView(fixture: fixture).modifier(CardioHost()).modifier(SleepHost())
                } else if let id = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"].flatMap(UUID.init(uuidString:)),
                   ProcessInfo.processInfo.arguments.contains("-relay-recovery-fixture") {
                    #if targetEnvironment(simulator)
                    HistorySyncStatus().padding().task { await healthImport.exerciseRelayRecovery(id) }
                    #endif
                } else if let argument = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix("cardio=") }) {
                    ReportDocument(fixture: String(argument.dropFirst(7)))
                        .preferredColorScheme(argument.contains("light") ? .light : .dark)
                } else if let previewMode = HealthV5DebugLaunch.previewMode() {
                    HealthV5DebugPreviewHost(mode: previewMode)
                } else {
                    RootView(initialTab: healthV5.requestedTab ?? .today)
                }
                #else
                RootView(initialTab: healthV5.requestedTab ?? .today)
                #endif
            }
            .tint(Brand.accent)
            .environment(store)
            .environment(liveAccess)
            .environment(healthV5)
            .onChange(of: healthV5.snapshot.bedtime.sleepGoal.minutes) { _, minutes in
                Self.healthV5Defaults.set(minutes, forKey: SleepGoal.key)
            }
            .environment(trainingSync)
            .environment(healthImport)
            .environment(\.calendar, healthV5.effectiveCalendar)
            .environment(accountVault)
            .environment(appearanceStore)
            .preferredColorScheme(activeAppearance.preferredColorScheme)
            .onAppear {
                Self.applyWindowAppearance(activeAppearance)
            }
            .onChange(of: activeAppearance) { _, next in
                Self.applyWindowAppearance(next)
            }
            .environment(onboarding)
        }
    }
}

/// Covers the entire scene—including presented sheets—when backgrounded so
/// memory-only imported Apple Health details are not captured in app-switcher snapshots.
@MainActor
private final class PrivacyShield {
    private var window: UIWindow?
    private var appearance: AppAppearance = .system

    func setVisible(_ visible: Bool) {
        if visible {
            if let existing = window {
                existing.overrideUserInterfaceStyle = appearance.uiUserInterfaceStyle
                UIView.performWithoutAnimation { existing.isHidden = false }
                return
            }
            guard let scene = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene })
                .first(where: { $0.activationState == .foregroundActive || $0.activationState == .foregroundInactive })
                ?? UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first
            else { return }
            let cover = UIWindow(windowScene: scene)
            cover.windowLevel = .alert + 1
            cover.isUserInteractionEnabled = true
            cover.overrideUserInterfaceStyle = appearance.uiUserInterfaceStyle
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

    func updateAppearance(_ next: AppAppearance) {
        appearance = next
        window?.overrideUserInterfaceStyle = next.uiUserInterfaceStyle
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

private extension HealthV5Tab {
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

struct RootView: View {
    @State private var tab: HealthV5Tab

    // SwiftUI lays out the selected tab before the initial onChange runs.
    // Start on the pending destination so we only build one screen at launch.
    init(initialTab: HealthV5Tab) {
        _tab = State(initialValue: initialTab)
    }

    @State private var showingWorkoutStart = false
    @State private var emptyWorkoutStart: Date?
    @State private var keyboardVisible = false
    @State private var privacyShield = PrivacyShield()
    @State private var replicaConnectivity = ReplicaConnectivityController()
    @State private var restCompleted = 0
    @Environment(WorkoutStore.self) private var store
    @Environment(LiveAccess.self) private var liveAccess
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(AppleHealthImport.self) private var healthImport
    @Environment(TrainingSyncController.self) private var trainingSync
    @Environment(AccountVaultController.self) private var accountVault
    @Environment(AppAppearanceStore.self) private var appearanceStore
    @Environment(OnboardingV2Store.self) private var onboarding
    @Environment(\.scenePhase) private var scene
    @Environment(\.isSceneCaptured) private var isSceneCaptured

    private var shouldConcealDetails: Bool {
        (appearanceStore.shieldScreenCapture && isSceneCaptured)
            || scene != .active && (healthImport.enabled || trainingSync.isConfigured || accountVault.isSignedIn || liveAccess.configured || store.log.health?.importWorkouts == true || !store.health.workouts.isEmpty)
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
            } else if onboarding.shouldPresentOnboarding {
                OnboardingV2FlowView()
            } else if let gym = store.log.gym {
                DuoAdaptiveTabShell(
                    selection: $tab,
                    destinations: HealthV5Tab.allCases,
                    badge: { _ in .none },
                    title: \.title,
                    symbol: \.symbol
                ) { destination in
                    #if DEBUG && targetEnvironment(simulator)
                    let _ = ReplicaProbe.mark("build-tab=\(destination.rawValue)")
                    #endif
                    Group {
                        switch destination {
                        case .today:
                            Group {
                                if let session = store.log.active {
                                    ActiveWorkoutView(session: session)
                                } else if let emptyWorkoutStart {
                                    EmptyWorkoutView(gym: gym, startedAt: emptyWorkoutStart) {
                                        self.emptyWorkoutStart = nil
                                    }
                                } else if let summary = store.completedSummarySession {
                                    WorkoutSummarySheet(session: summary)
                                } else {
                                    DuoTodaySplitView(gym: gym)
                                }
                            }
                        case .week:
                            WeekView()
                        case .muscles:
                            MusclesView()
                        case .journal:
                            JournalView { tab = .today }
                        case .health:
                            DuoHealthSplitView()
                        }
                    }
                    .workoutStartButton(visible: store.log.active == nil && emptyWorkoutStart == nil
                        && !keyboardVisible && !showingWorkoutStart) {
                        guard store.log.active == nil, emptyWorkoutStart == nil else { return }
                        showingWorkoutStart = true
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
                    keyboardVisible = true
                }
                .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
                    keyboardVisible = false
                }
                .modifier(WorkoutStartPresentation(isPresented: $showingWorkoutStart, gym: gym) {
                    guard store.log.active == nil, emptyWorkoutStart == nil else { return }
                    store.dismissCompletedSummary()
                    emptyWorkoutStart = store.coachDate
                    showingWorkoutStart = false
                    tab = .today
                })
                .onChange(of: store.log.active?.id) { _, id in
                    if id != nil, showingWorkoutStart || emptyWorkoutStart != nil {
                        emptyWorkoutStart = nil
                        showingWorkoutStart = false
                        tab = .today
                    }
                }
            } else {
                WelcomeView(log: store.log)
            }
        }
        #if DEBUG && targetEnvironment(simulator)
        .overlay(alignment: .top) { StagingLinkResult() }
        #endif
        .modifier(CardioHost())
        .modifier(SleepHost())
        .onChange(of: healthV5.snapshot.bedtime.sleepGoal.minutes) {
            healthImport.refreshSleep()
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
        .task {
            let synced = await trainingSync.syncNow(trigger: .launch)
            if !synced && trainingSync.isConfigured {
                await trainingSync.refreshTrendsNow()
                await liveAccess.syncIfPaired()
            }
        }
        .onChange(of: accountVault.phase, initial: true) {
            let pendingId: String? = {
                if case .awaitingApproval(let pending) = accountVault.phase {
                    return pending.requestId
                }
                return nil
            }()
            onboarding.updateConnectionState(
                isPaired: accountVault.isPaired,
                isAccountLinked: accountVault.session?.isAccountLinkedPairing == true,
                isSignedIn: accountVault.isSignedIn,
                pendingRequestId: pendingId
            )
        }
        .onChange(of: scene, initial: true) {
            privacyShield.updateAppearance(appearanceStore.appearance)
            privacyShield.setVisible(shouldConcealDetails)
            replicaConnectivity.attach(to: healthV5)
            if scene == .active {
                liveAccess.refresh()
                Task { await liveAccess.syncIfPaired() }
                if !store.expireRestIfNeeded() { store.syncRestActivity() }
                store.replanForHealth()
                refreshHealth()
                replicaConnectivity.setAppActive(true)
                trainingSync.handleScenePhaseActive()
                accountVault.handleScenePhaseActive()
                Task { await healthImport.refresh() }
            } else {
                replicaConnectivity.setAppActive(false)
                accountVault.handleScenePhaseInactive()
                healthImport.leaveForeground()
                trainingSync.handleScenePhaseInactive()
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in
            trainingSync.handleDayChangeIfNeeded()
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in
            trainingSync.handleDayChangeIfNeeded(force: true)
        }
        .onChange(of: healthV5.privateReplica?.enabled == true) { _, enabled in
            replicaConnectivity.attach(to: healthV5)
            if enabled && scene == .active {
                replicaConnectivity.setAppActive(true)
            } else if !enabled {
                replicaConnectivity.stop()
            }
        }
        .onDisappear {
            replicaConnectivity.stop()
            trainingSync.stop()
        }
        .onOpenURL { url in
            if MorningNotificationPayload.isMorningDeepLink(url) {
                healthV5.openTodayMorning()
                tab = .today
            } else if url.scheme == "hearthfit" {
                tab = .today
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: RestNotificationDelegate.openActiveWorkoutNotification)) { _ in
            tab = .today
        }
        .onChange(of: healthV5.requestedTab, initial: true) {
            applyRequestedTabIfNeeded()
        }
        .onChange(of: healthV5.showingPostWorkoutSummary, initial: true) {
            if healthV5.showingPostWorkoutSummary && healthV5.requestedTab == nil {
                tab = .health
            }
        }
        .onChange(of: shouldConcealDetails) {
            privacyShield.setVisible(shouldConcealDetails)
        }
        .onChange(of: appearanceStore.appearance, initial: true) { _, next in
            privacyShield.updateAppearance(next)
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

    private func applyRequestedTabIfNeeded() {
        guard let requested = healthV5.requestedTab else { return }
        tab = requested
        healthV5.requestedTab = nil
    }

    private func refreshHealth() {
        guard !store.loadFailed, store.pairedHistory != nil || store.log.health?.importWorkouts == true else { return }
        Task { await store.health.refresh(in: store) }
    }
}
