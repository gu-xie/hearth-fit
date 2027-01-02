import BackgroundTasks
import CryptoKit
import HealthKit
import PulseBridgeKit
import SwiftUI

// HealthKit supplies a non-Sendable callback on its own queue. Transfer
// ownership once to the observer task, which completes after the sync.
private struct ObserverCompletion: @unchecked Sendable {
    let finish: HKObserverQueryCompletionHandler
}

@MainActor @Observable
final class AppleHealthImport {
    private static let root = URL.applicationSupportDirectory.appending(path: "HealthAnchors")
    private static let localAnchorScope = "local"
    private static let processingID = "app.hearthfit.ios.health-import"
    private var wake = BackfillWake()
    private var processingTask: BGProcessingTask?

    func registerBackgroundImport() {
        guard isHealthKitUsable() else { return }
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.processingID, using: .main) { [weak self] task in
            MainActor.assumeIsolated {
                guard let self, let processing = task as? BGProcessingTask else {
                    task.setTaskCompleted(success: false)
                    return
                }
                self.beginProcessing(processing)
            }
        }
        if enabled { scheduleImport() }
    }

    private func scheduleImport() {
        guard wake.submit(enabled: enabled) else { return }
        let request = BGProcessingTaskRequest(identifier: Self.processingID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        do { try BGTaskScheduler.shared.submit(request) }
        catch { wake.rejected() }
    }

    private func cancelScheduledImport() {
        wake.rejected()
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.processingID)
    }

    private func beginProcessing(_ task: BGProcessingTask) {
        processingTask = task
        wake.begin()
        let id = ObjectIdentifier(task)
        task.expirationHandler = { [weak self] in
            Task { @MainActor in
                guard let self, self.processingTask.map(ObjectIdentifier.init) == id else { return }
                if !self.foreground { self.interruptImport() }
                self.finishProcessing(success: false)
            }
        }
        // Queue the next opportunity before doing work in case iOS kills us.
        scheduleImport()
        Task { [weak self] in
            guard let self, processingTask.map(ObjectIdentifier.init) == id else { return }
            await refresh()
            guard processingTask.map(ObjectIdentifier.init) == id else { return }
            finishProcessing(success: !enabled || progress?.finished == true)
        }
    }

    private func finishProcessing(success: Bool) {
        guard wake.finish(), let task = processingTask else { return }
        task.expirationHandler = nil
        processingTask = nil
        if success { cancelScheduledImport() } else { scheduleImport() }
        task.setTaskCompleted(success: success)
    }

    private func interruptImport() {
        refreshTask?.cancel()
        running.values.forEach { $0.cancel() }
    }

    private let store = HKHealthStore()
    private let trends: TrainingSyncController
    private weak var healthV5: HealthV5Store?
    private let localPersistence: LocalHealthStorePersistence
    private(set) var localHealthStore: LocalHealthStoreData
    private var observers: [HKObserverQuery] = []
    private var running: [BackfillLane: Task<Void, Never>] = [:]
    private var ledgers: [AppleReadType: HistoryLedger] = [:]
    private(set) var phase: HistoryPhase = .recent
    private var foreground = UIApplication.shared.applicationState == .active
    private var failedLanes = Set<BackfillLane>()
    let history: VaultHistoryStore
    private var refreshTask: Task<Void, Never>?
    private var retry = BackfillRetry()
    private var retryTask: Task<Void, Never>?
    private var waitingForVault: Bool { retry.interrupted }
    private(set) var run: SyncRun?
    private var completedLanes = Set<BackfillLane>()
    private var lastSuccess: Date?
    private var outage: SyncOutage?
    private var paused = false
    private var result: (status: SyncStatus, until: Date)?
    private var interruptedKinds = Set<AppleReadType>()
    private var sendingKind: AppleReadType?
    private var windowPace = WindowPace()
    #if DEBUG && targetEnvironment(simulator)
    private var fixtureTime: Date?
    #endif

    var refreshing: Bool { run?.manual == true }
    var hasSource: Bool { enabled || localReadEnabled }
    var failure: SyncOutage? {
        [outage, trends.outage].compactMap { $0 }.min { $0.since < $1.since }
    }
    var keptLatestEdit: Bool { trends.keptLatestEdit }

    func status(at date: Date, source: Bool = false) -> SyncStatus {
        #if DEBUG && targetEnvironment(simulator)
        let date = fixtureTime ?? date
        #endif
        if paused { return .paused }
        if let failure, failure.visible(at: date) {
            var status = SyncStatus.unavailable(failure.cause)
            if refreshing && source { status.title = SyncCopy.refreshFailed }
            return status
        }
        if source, let result, result.until > date { return result.status }
        if let run {
            return run.status(at: outage?.since ?? date, retrying: outage != nil)
        }
        if let start = trends.syncStarted, trends.outage == nil, date.timeIntervalSince(start) >= 3 {
            return SyncRun(started: start).status(at: date)
        }
        let last = [lastSuccess, trends.lastSuccess].compactMap { $0 }.max()
        let queued = !failed.isEmpty || (trends.isConfigured && trends.hasQueuedWork)
            || healthV5?.snapshot.savedChoices.isEmpty == false
        return .idle(last: last, queued: queued, now: trends.outage?.since ?? date)
    }

    func typeStatus(_ kind: AppleReadType, at date: Date) -> String {
        if kind.sampleType == nil { return SyncCopy.unavailable }
        if access.disabled.contains(kind) || denied.contains(kind) { return SyncCopy.permissionOff }
        let active = running.keys.contains { $0.kind == kind } || sendingKind == kind
        if paused || outage?.visible(at: date) == true {
            if active || failed.contains(kind) || interruptedKinds.contains(kind) { return SyncCopy.waiting }
        } else if outage != nil {
            if interruptedKinds.contains(kind) { return SyncCopy.syncing }
        } else if active { return SyncCopy.syncing }
        else if failed.contains(kind) { return SyncCopy.waiting }
        return (inventory[kind]?.count ?? 0) == 0 ? SyncCopy.noData : SyncCopy.upToDate
    }

    private func noteFailure(_ cause: SyncOutage.Cause) {
        if outage == nil {
            outage = SyncOutage(since: .now, cause: cause)
            interruptedKinds = Set(running.keys.map(\.kind))
            if let sendingKind { interruptedKinds.insert(sendingKind) }
        } else { outage?.retry(cause) }
        run?.indexing = false
    }

    private func retryIfNeeded(_ error: Error) {
        if error is URLError { noteFailure(.relay) }
        else if case BatchTransportError.busy = error { /* classified by transport */ }
        else { return }
        retry.interrupt()
    }

    func refreshVault() async {
        guard enabled, !refreshing else { return }
        #if DEBUG && targetEnvironment(simulator)
        if fixtureTime != nil {
            startRun(manual: true)
            try? await Task.sleep(for: .seconds(2))
            run = nil
            sendingKind = nil
            fixtureTime = nil
            lastSuccess = .now
            result = (.init(title: SyncCopy.refreshedEmpty, icon: "checkmark.circle", tone: .success),
                      Date().addingTimeInterval(4))
            return
        }
        #endif
        result = nil
        if run != nil { run?.manual = true }
        else { startRun(manual: true) }
        await refresh()
    }

    private func startRun(manual: Bool) {
        completedLanes.removeAll()
        windowPace = WindowPace()
        run = SyncRun(started: .now, manual: manual)
        updateWindows()
    }

    private func updateWindows() {
        let kinds = AppleReadType.standard.filter { !access.disabled.contains($0) && !denied.contains($0) }
        let lanes = BackfillLane.phases(kinds).flatMap(\.1)
        let done = lanes.filter { completedLanes.contains($0) }.count
        run?.windows = done
        run?.total = lanes.count
        run?.eta = windowPace.estimate(done: done, total: lanes.count, now: .now)
    }

    private func batchTransport(_ credentials: SyncCredentials) -> AppleVaultTransport {
        let token = generation
        var transport = AppleVaultTransport(credentials: credentials)
        transport.onRelayStatus = { [weak self] unavailable in
            guard let self, token == generation, !Task.isCancelled else { return }
            retry.reportUnavailable(unavailable)
            if !unavailable { outage = nil }
        }
        transport.onFailure = { [weak self] cause in
            guard let self, token == generation, !Task.isCancelled else { return }
            noteFailure(cause)
        }
        transport.onReceipt = { [weak self] count, accepted in
            guard let self, token == generation, !Task.isCancelled else { return }
            run?.acknowledge(count, accepted: accepted, at: .now)
        }
        return transport
    }
    private var reportTask: Task<Void, Never>?
    private var lastReport: Date?
    private var pace = WindowPace()
    private var timingStart = ContinuousClock.now
    private(set) var progress: HistoryProgress?
    private(set) var enabled = false
    private(set) var localReadEnabled = false
    var localReadAuthorized: Bool { localReadEnabled || localHealthStore.consent.localReadEnabled }

    func setPendingAccountVaultUploadConsent(expectedVaultPubkeyHex: String?) {
        guard localHealthStore.consent.localReadEnabled else { return }
        localHealthStore.consent.vaultUpload = .pendingAccountVault(
            expectedVaultPubkeyHex: expectedVaultPubkeyHex?.lowercased()
        )
        try? localPersistence.save(localHealthStore)
        if pairedScope() != nil { startRefresh() }
    }
    private(set) var failed = Set<AppleReadType>()
    private(set) var denied = Set<AppleReadType>()
    private(set) var message: String?
    private var scope: String?
    private var generation = UUID()
    private(set) var inventory: [AppleReadType: AppleInventory] = [:]
    private(set) var access = AppleAccess()
    private var routeConsent: Bool {
        get { access.foregroundConsent }
        set { access.foregroundConsent = newValue }
    }

    func setAllowed(_ kind: AppleReadType, allowed: Bool) {
        guard let activeScope = scope ?? (localReadEnabled ? Self.localAnchorScope : nil),
              (enabled || localReadEnabled),
              kind != .route else { return }
        if allowed {
            access.disabled.remove(kind)
            Task {
                if let refreshTask { await refreshTask.value }
                await refresh()
            }
        } else {
            access.disabled.insert(kind)
            for (lane, task) in running where lane.kind == kind { task.cancel() }
            publishProgress()
        }
        UserDefaults.standard.set(access.disabled.map(\.rawValue), forKey: "appleExcluded." + activeScope)
    }

    init(
        trends: TrainingSyncController,
        healthV5: HealthV5Store? = nil,
        localPersistence: LocalHealthStorePersistence = .application
    ) {
        self.trends = trends
        self.history = VaultHistoryStore(reports: trends.reports)
        self.healthV5 = healthV5
        self.localPersistence = localPersistence
        self.localHealthStore = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil
            ? localPersistence.load() : LocalHealthStoreData()
        trends.reports.importing = { [weak self] in
            guard let self else { return false }
            return self.refreshTask != nil || !self.running.isEmpty || self.retryTask != nil || self.waitingForVault
        }
        trends.onReconnect = { [weak self] in
            guard let self, outage != nil else { return }
            Task { await self.refresh() }
        }
        restore()
        if ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil,
           let credentials = VaultCredentialsStore.resolveActiveCredentials() {
            history.restore(using: credentials)
            restoreSleep(credentials)
        }
    }

    func vaultLinked() {
        guard ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil,
              let credentials = VaultCredentialsStore.resolveActiveCredentials() else { return }
        history.restore(using: credentials)
        restoreSleep(credentials)
        startRefresh()
    }

    func vaultUnlinked() {
        history.clear()
        localHealthStore.cachedSleep = nil
        stop()
        UserDefaults.standard.removeObject(forKey: "appleVaultImport")
        localHealthStore.consent.vaultUpload = .none
        try? localPersistence.save(localHealthStore)
        restore()
    }

    func startRefresh() {
        // Observer and replica notifications share the scheduled retry.
        guard retryTask == nil else { return }
        Task { await refresh() }
    }

    private func isHealthKitUsable() -> Bool {
        HKHealthStore.isHealthDataAvailable()
            && ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil
    }

    private func pairedScope() -> String? {
        guard isHealthKitUsable(),
              let credentials = VaultCredentialsStore.resolveActiveCredentials() else { return nil }
        let key = credentials.vaultPubkeyHex + ":" + credentials.deviceId
        return SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func restore() {
        let current = pairedScope()
        let credentials = isHealthKitUsable() ? VaultCredentialsStore.resolveActiveCredentials() : nil

        // Migrate legacy opt-ins only when there is no explicit consent
        // record. A pending or different Vault key must never be overridden.
        if let current, let credentials {
            let key = credentials.vaultPubkeyHex.lowercased()
            switch localHealthStore.consent.vaultUpload {
            case .pendingAccountVault where localHealthStore.consent.localReadEnabled:
                _ = localHealthStore.consent.vaultUpload.resolveForApprovedPairing(vaultPubkeyHex: key)
                UserDefaults.standard.removeObject(forKey: "appleVaultImport")
                try? localPersistence.save(localHealthStore)
            case .none where current == UserDefaults.standard.string(forKey: "appleVaultImport"):
                localHealthStore.consent.localReadEnabled = true
                localHealthStore.consent.vaultUpload = .consentedVault(vaultPubkeyHex: key)
                try? localPersistence.save(localHealthStore)
            default: break
            }
        }

        let effectiveLocalEnabled = isHealthKitUsable() && localHealthStore.consent.localReadEnabled
        let effectiveVaultEnabled = credentials.map {
            localHealthStore.consent.allowsUpload(toVaultPubkeyHex: $0.vaultPubkeyHex)
        } ?? false

        // Local reads must never consume the anchor of a future upload.
        let nextScope = effectiveVaultEnabled ? current : (effectiveLocalEnabled ? Self.localAnchorScope : nil)
        guard nextScope != scope || effectiveVaultEnabled != enabled || effectiveLocalEnabled != localReadEnabled else {
            return
        }

        stop()
        scope = nextScope
        localReadEnabled = effectiveLocalEnabled
        enabled = effectiveVaultEnabled
        if let nextScope {
            if enabled {
                lastSuccess = UserDefaults.standard.object(forKey: "appleLastSync." + nextScope) as? Date
            }
            let off = UserDefaults.standard.stringArray(forKey: "appleExcluded." + nextScope) ?? []
            access.disabled = Set(off.compactMap(AppleReadType.init(rawValue:)))
        }
        if localReadEnabled || enabled { observe() }
        loadInventory()
        if !enabled && localReadEnabled {
            healthV5?.applyLocalHealthStore(localHealthStore)
        }
    }

    private func loadInventory() {
        guard (enabled || localReadEnabled), let activeScope = scope else { return }
        let directory = Self.root.appending(path: activeScope)
        for kind in AppleReadType.allCases {
            let file = directory.appending(path: kind.rawValue)
            if enabled, let bytes = try? Data(contentsOf: file.appendingPathExtension("windows")),
               let ledger = try? JSONDecoder().decode(HistoryLedger.self, from: bytes) {
                ledgers[kind] = ledger
                inventory[kind] = ledger.inventory
            } else if let bytes = try? Data(contentsOf: file),
               let cursor = try? JSONDecoder().decode(AppleCursor.self, from: bytes) {
                inventory[kind] = cursor.inventory
            }
        }
    }

    /// Requests the full 32-type read-only Apple Health set (excluding GPS routes) for unpaired
    /// local reads (offline mode or Google onboarding before vault approval).
    func connectLocal(
        pendingAccountVaultUpload: Bool = false,
        expectedVaultPubkeyHex: String? = nil
    ) async {
        guard isHealthKitUsable() else {
            message = "Apple Health access is unavailable on this device."
            return
        }
        let token = generation
        do {
            try await store.requestAuthorization(toShare: [], read: AppleReadType.request)
            guard token == generation else { return }
            localHealthStore.consent.localReadEnabled = true
            if pendingAccountVaultUpload {
                localHealthStore.consent.vaultUpload = .pendingAccountVault(
                    expectedVaultPubkeyHex: expectedVaultPubkeyHex?.lowercased()
                )
            } else if case .none = localHealthStore.consent.vaultUpload {
                localHealthStore.consent.vaultUpload = .none
            }
            try? localPersistence.save(localHealthStore)
            message = nil
            restore()
            startRefresh()
        } catch {
            message = "Apple Health access is unavailable. Try again later."
        }
    }

    /// Explicitly grants vault-upload consent for previously read local health data when an
    /// offline user opts in during Settings -> "Link Google" or manual pairing.
    func grantVaultUploadConsent(forVaultPubkeyHex vaultPubkeyHex: String) async {
        localHealthStore.consent.localReadEnabled = true
        localHealthStore.consent.vaultUpload = .consentedVault(vaultPubkeyHex: vaultPubkeyHex.lowercased())
        try? localPersistence.save(localHealthStore)
        if let paired = pairedScope(),
           VaultCredentialsStore.resolveActiveCredentials()?.vaultPubkeyHex.lowercased() == vaultPubkeyHex.lowercased() {
            UserDefaults.standard.set(paired, forKey: "appleVaultImport")
        }
        restore()
        startRefresh()
    }

    func connect() async {
        restore()
        guard let currentPairedScope = pairedScope(),
              let credentials = VaultCredentialsStore.resolveActiveCredentials() else {
            // Unpaired device: enable local full-set read into LocalHealthStore so offline readiness works.
            await connectLocal(pendingAccountVaultUpload: false)
            return
        }
        let token = generation
        do {
            try await store.requestAuthorization(toShare: [], read: AppleReadType.request)
            guard pairedScope() == currentPairedScope, token == generation else { return }
            UserDefaults.standard.set(currentPairedScope, forKey: "appleVaultImport")
            localHealthStore.consent.localReadEnabled = true
            localHealthStore.consent.vaultUpload = .consentedVault(vaultPubkeyHex: credentials.vaultPubkeyHex.lowercased())
            try? localPersistence.save(localHealthStore)
            restore()
            message = nil
            observe()
            startRefresh()
        } catch { message = "Apple Health access is unavailable. Try again later." }
    }

    func resetLocalData() {
        guard ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil else { return }
        disconnect()
        history.clear()
        localHealthStore = LocalHealthStoreData()
        localPersistence.clear()
        try? FileManager.default.removeItem(at: Self.root)
    }

    func disconnect() {
        UserDefaults.standard.removeObject(forKey: "appleVaultImport")
        localHealthStore.consent = LocalHealthConsentState()
        try? localPersistence.save(localHealthStore)
        stop()
        Task { try? await store.disableAllBackgroundDelivery() }
    }

    private func stop() {
        if enabled {
            cancelScheduledImport()
            if let scope { UserDefaults.standard.removeObject(forKey: "appleLastSync." + scope) }
        }
        finishProcessing(success: true)
        enabled = false
        localReadEnabled = false
        generation = UUID()
        localSleepTask?.cancel()
        trends.reports.reset(.sleep)
        healthV5?.sleepHistory = SleepHistory()
        refreshTask?.cancel()
        refreshTask = nil
        retryTask?.cancel()
        retryTask = nil
        retry = BackfillRetry()
        run = nil
        lastSuccess = nil
        outage = nil
        result = nil
        paused = false
        sendingKind = nil
        interruptedKinds.removeAll()
        reportTask?.cancel()
        reportTask = nil
        lastReport = nil
        ledgers.removeAll()
        failedLanes.removeAll()
        phase = .recent
        pace = WindowPace()
        progress = nil
        scope = nil
        routeConsent = false
        observers.forEach { store.stop($0) }
        observers.removeAll()
        running.values.forEach { $0.cancel() }
        running.removeAll()
        inventory.removeAll()
        failed.removeAll()
        denied.removeAll()
        message = nil
    }

    func importRoutes() async {
        guard enabled, UIApplication.shared.applicationState == .active else { return }
        let token = generation
        do {
            try await store.requestAuthorization(toShare: [], read: AppleReadType.foregroundRouteRequest)
            guard enabled, token == generation, UIApplication.shared.applicationState == .active else { return }
            routeConsent = true
            defer { routeConsent = false }
            await sync(.route)
            refreshReportsWhenIdle()
        } catch { message = "Route access unavailable." }
    }

    func leaveForeground() {
        routeConsent = false
        if enabled && run != nil { paused = true }
        let wasForeground = foreground
        foreground = false
        retryTask?.cancel()
        retryTask = nil
        if enabled {
            // Cancel the foreground group, including its unstructured per-lane
            // children. Only acknowledged pages have durable checkpoints.
            if wasForeground || !wake.processing { interruptImport() }
            scheduleImport()
        }
        running[BackfillLane(kind: .route, window: .all)]?.cancel()
    }

    // The workout reader can backfill stored sessions independently of the
    // anchored HealthKit upload. Only the last importer to finish resumes reads.
    func workoutImportChanged(_ importing: Bool) {
        trends.reports.importingWorkouts = importing
        if !importing { refreshReportsWhenIdle() }
    }

    private func refreshReportsWhenIdle() {
        guard foreground, !trends.reports.busy else { return }
        refreshHistory()
        trends.triggerTrendsRefresh()
    }

    func didSyncVault() {
        if enabled && !failed.isEmpty { startRefresh() }
        else { refreshHistory() }
    }

    private var localSleepTask: Task<Void, Never>?

    private func restoreSleep(_ credentials: SyncCredentials) {
        guard let healthV5 else { return }
        guard let cache = localHealthStore.cachedSleep,
              let feed = try? cache.response(for: credentials.vaultPubkeyHex) else {
            healthV5.sleepHistory = SleepHistory()
            return
        }
        healthV5.sleepHistory = SleepHistory(feed, now: healthV5.currentDate, calendar: healthV5.calendar,
            goal: healthV5.snapshot.bedtime.sleepGoal.minutes, syncedAt: cache.syncedAt, offline: true)
    }

    func refreshSleep() {
        guard ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil, let healthV5 else { return }
        localSleepTask?.cancel()
        let date = healthV5.currentDate
        let calendar = healthV5.calendar
        let goal = healthV5.snapshot.bedtime.sleepGoal.minutes
        guard let credentials = VaultCredentialsStore.resolveActiveCredentials() else {
            if localReadEnabled {
                let local = localHealthStore
                localSleepTask = Task {
                    let result = await Task.detached(priority: .utility) {
                        local.sleepHistory(now: date, calendar: calendar, goal: goal)
                    }.value
                    guard !Task.isCancelled, VaultCredentialsStore.resolveActiveCredentials() == nil else { return }
                    healthV5.sleepHistory = result
                }
            }
            return
        }
        if localHealthStore.cachedSleep?.vault != credentials.vaultPubkeyHex {
            healthV5.sleepHistory = SleepHistory()
        }
        trends.reports.refreshSleep(using: AppleVaultTransport(credentials: credentials), through: date,
                                    calendar: calendar, goal: SleepGoal(minutes: goal)) { [self] result in
            guard let active = VaultCredentialsStore.resolveActiveCredentials(),
                  active.vaultPubkeyHex == credentials.vaultPubkeyHex,
                  active.deviceId == credentials.deviceId else { throw CancellationError() }
            switch result {
            case .success(let cache):
                guard let feed = try cache.response(for: credentials.vaultPubkeyHex) else { throw CancellationError() }
                // Merge into the live store, including any imports made while the request was in flight.
                localHealthStore.cachedSleep = cache
                try? localPersistence.save(localHealthStore)
                healthV5.sleepHistory = SleepHistory(feed, now: date, calendar: calendar, goal: goal, syncedAt: cache.syncedAt)
            case .failure:
                restoreSleep(credentials)
            }
        }
    }

    // Only the history sheet needs all pages. A successful training sync or
    // a HealthKit observer notification should not re-read years of reports.
    private var historyVisible = false

    func setHistoryVisible(_ visible: Bool) {
        historyVisible = visible
        if visible { refreshMergedHistory() }
    }

    func refreshHistory() {
        refreshSleep()
        if historyVisible { refreshMergedHistory() }
    }

    private func refreshMergedHistory() {
        if ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil,
           let credentials = VaultCredentialsStore.resolveActiveCredentials() {
            // Reading the account's merged history does not grant permission
            // to read or upload any Apple Health records on this phone.
            history.refresh(using: AppleVaultTransport(credentials: credentials))
        }
    }

    func refresh() async {
        foreground = UIApplication.shared.applicationState == .active
        if foreground { paused = false }
        restore()
        if let pending = refreshTask {
            await pending.value
            guard pending.isCancelled, !Task.isCancelled else { return }
            if refreshTask == pending { refreshTask = nil }
            if let next = refreshTask { return await next.value }
        }
        retryTask?.cancel()
        retryTask = nil
        retry.beginPass()
        guard localReadEnabled || enabled else {
            if foreground { refreshHistory() }
            return
        }
        let token = generation
        if enabled && run == nil { startRun(manual: false) }
        let task = Task { await refreshStreams() }
        refreshTask = task
        await task.value
        if generation == token, refreshTask == task {
            refreshTask = nil
            if enabled {
                if !task.isCancelled && !waitingForVault {
                    if failed.isDisjoint(with: AppleReadType.standard) {
                        lastSuccess = .now
                        if let scope { UserDefaults.standard.set(lastSuccess, forKey: "appleLastSync." + scope) }
                        outage = nil
                        paused = false
                        if let run, run.manual { result = (run.result, Date().addingTimeInterval(4)) }
                    } else if refreshing {
                        result = (.waiting, Date().addingTimeInterval(4))
                    }
                    run = nil
                }
                if !task.isCancelled, let delay = retry.nextDelay(), foreground {
                    retryTask = Task { [weak self] in
                        try? await Task.sleep(for: delay)
                        guard !Task.isCancelled, let self, generation == token, enabled, foreground else { return }
                        retryTask = nil
                        await refresh()
                    }
                }
                if progress?.finished == true && !task.isCancelled && !waitingForVault { cancelScheduledImport() }
                else { scheduleImport() }
            }
            if !task.isCancelled { refreshReportsWhenIdle() }
        }
    }

    private func refreshStreams() async {
        let first: [AppleReadType] = [.sleepAnalysis, .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD, .restingHeartRate]
        let kinds = first + AppleReadType.standard.filter { !first.contains($0) }
        if enabled {
            timingStart = .now
            pace = WindowPace()
            phase = .recent
            publishProgress(force: true)
            let needsPreview = DailyPreview.kinds.contains {
                !access.disabled.contains($0) && ledgers[$0]?.windows["recent"]?.history?.finished != true
            }
            if needsPreview { await updateDailyPreview(clear: false) }
            for (stage, lanes) in BackfillLane.phases(AppleReadType.standard) {
                guard !Task.isCancelled else { return }
                phase = stage
                publishProgress(force: true)
                await run(lanes)
                guard !Task.isCancelled else { return }
                publishProgress(force: true)
                if waitingForVault { return }
                if needsPreview, stage == .samples, lanes.first?.window == .recent,
                   failed.isDisjoint(with: DailyPreview.kinds) {
                    await updateDailyPreview(clear: true)
                }
            }
            phase = .finishing
            publishProgress(force: true)
        } else {
            for type in kinds {
                guard !Task.isCancelled else { return }
                await sync(type)
                if type == .restingHeartRate { healthV5?.applyLocalHealthStore(localHealthStore) }
            }
        }
        guard !Task.isCancelled else { return }
        if enabled, let credentials = VaultCredentialsStore.resolveActiveCredentials() {
            await flushPendingRecords()
            if waitingForVault { publishProgress(force: true); return }
            if let activeScope = scope, !Task.isCancelled, pairedScope() == activeScope,
               ledgers[.heartRate]?.indexFinalized != true, !access.disabled.contains(.heartRate),
               !failed.contains(.heartRate), ledgers[.heartRate]?.progress(for: .heartRate)?.finished == true,
               localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) {
                do {
                    let token = generation
                    defer { if generation == token { run?.indexing = false } }
                    for attempt in 0...60 {
                        try Task.checkCancellation()
                        guard enabled, pairedScope() == activeScope, scope == activeScope,
                              !access.disabled.contains(.heartRate) else { return }
                        let result = try await batchTransport(credentials).perform(
                            path: "/api/v1/sync/canonical/health", body: Data(#"{"batch_id":"finish-bulk-v1"}"#.utf8))
                        guard generation == token, !Task.isCancelled else { return }
                        let object = try JSONSerialization.jsonObject(with: result) as? [String: Any]
                        guard object?["read_only_health"] as? Bool == true else { throw AppleImportError.rejected }
                        if object?["index_pending"] as? Bool != true { break }
                        // Enter the final state only on explicit confirmation from the vault,
                        // after every participating window and the local queue have drained.
                        run?.indexing = failed.isDisjoint(with: AppleReadType.standard)
                        guard attempt < 60 else {
                            noteFailure(.vault)
                            throw BatchTransportError.busy
                        }
                        try await Task.sleep(for: .seconds(3))
                    }
                    guard !Task.isCancelled, scope == activeScope, var ledger = ledgers[.heartRate] else { return }
                    ledger.indexFinalized = true
                    let file = Self.root.appending(path: activeScope).appending(path: AppleReadType.heartRate.rawValue)
                    try JSONEncoder().encode(ledger).write(to: file.appendingPathExtension("windows"),
                        options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                    ledgers[.heartRate] = ledger
                } catch {
                    if !Task.isCancelled && scope == activeScope {
                        retryIfNeeded(error)
                        failed.insert(.heartRate)
                    }
                }
            }
            guard !Task.isCancelled else { return }
            publishProgress(force: true, finishedQueue: true)
        } else if localReadEnabled {
            healthV5?.applyLocalHealthStore(localHealthStore)
        }
    }

    private func updateDailyPreview(clear: Bool) async {
        guard enabled, let credentials = VaultCredentialsStore.resolveActiveCredentials(),
              pairedScope() == scope else { return }
        let token = generation
        let now = Date()
        let allowed = DailyPreview.kinds.filter { !access.disabled.contains($0) }
        var rows: [DailyPreview] = []
        if !clear {
            for kind in allowed {
                guard !Task.isCancelled, token == generation, !access.disabled.contains(kind) else { return }
                if let days = try? await DailyPreview.read(kind, store: store, now: now) { rows += days }
            }
        }
        guard !Task.isCancelled, token == generation, enabled, pairedScope() == scope,
              access.disabled.isDisjoint(with: allowed),
              localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) else { return }
        // The preview is optional on older vaults. No durable raw checkpoint
        // depends on this response, and an abandoned preview expires in a day.
        _ = try? await AppleVaultTransport(credentials: credentials).perform(
            path: DailyPreview.path, body: JSONEncoder().encode(rows))
    }

    // Fill the next free lane immediately. When the app leaves the foreground,
    // already submitted receipts settle before another lane can start.
    private func run(_ lanes: [BackfillLane]) async {
        await BackfillScheduler.run(lanes, foreground: { foreground }, canStart: { !waitingForVault }) { [weak self] lane in
            await self?.sync(lane.kind, window: lane.window)
        }
    }

    private func publishProgress(force: Bool = false, finishedQueue: Bool = false) {
        guard enabled, !Task.isCancelled, let credentials = VaultCredentialsStore.resolveActiveCredentials(),
              localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) else { return }
        let kinds = AppleReadType.standard.filter { !access.disabled.contains($0) && !denied.contains($0) }
        let previous = progress
        let queueReady = finishedQueue || previous?.finished == true
        progress = HistoryProgress.windowed(ledgers: ledgers, kinds: kinds, phase: phase,
            queueReady: queueReady && failed.isDisjoint(with: kinds), pace: &pace, now: .now)
        if let progress, force || previous?.completed != progress.completed {
            ImportTiming.checkpoint.record(since: timingStart, count: progress.completed)
        }
        guard let progress, force || previous != progress,
              force || progress.finished || lastReport.map({ Date().timeIntervalSince($0) >= 5 }) != false else { return }
        lastReport = .now
        // Progress is best effort. A failed hub update cannot invalidate an
        // encrypted Vault receipt or prevent the next page from uploading.
        reportTask?.cancel()
        reportTask = Task { try? await AppleVaultTransport(credentials: credentials).report(progress) }
    }

    func flushLocalHealthToVaultIfConsented() async {
        // Let the anchored import claim any overlapping local records first.
        if enabled { await refresh() }
    }

    private func flushPendingRecords() async {
        guard enabled, let credentials = VaultCredentialsStore.resolveActiveCredentials(),
              localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) else { return }
        let token = generation
        let key = credentials.vaultPubkeyHex
        for kind in AppleReadType.standard where !failed.contains(kind) && !denied.contains(kind) && !access.disabled.contains(kind) {
            guard token == generation, !Task.isCancelled else { return }
            let pending = localHealthStore.pendingForVault(kind: kind, vaultPubkeyHex: key)
            guard !pending.observations.isEmpty || !pending.removed.isEmpty else { continue }
            // Use the same bounded, acknowledged batches for the existing
            // offline queue. Never replace live consent with a stale snapshot.
            do {
                var cursor = AppleCursor.start(bound: nil, previous: nil)
                cursor.sleep = localHealthStore.vaultProgress[key.lowercased()]?.sleepIndex
                var records = pending.observations[...]
                var removed = pending.removed[...]
                while !records.isEmpty || !removed.isEmpty {
                    guard token == generation, !Task.isCancelled, !access.disabled.contains(kind),
                          localHealthStore.consent.allowsUpload(toVaultPubkeyHex: key) else { return }
                    let limit = BackfillLane.pageSize(kind)
                    let items = Array(records.prefix(limit))
                    let deletions = Array(removed.prefix(limit - items.count))
                    sendingKind = kind
                    defer { if generation == token { sendingKind = nil } }
                    cursor = try await cursor.sending(items, removed: deletions, kind: kind,
                                                       sourceRevision: 1, using: batchTransport(credentials))
                    guard token == generation, !Task.isCancelled else { return }
                    localHealthStore.markUploadedToVault(kind: kind, observationIDs: items.map(\.id),
                        removedIDs: deletions.map(\.uuidString), sleepIndex: cursor.sleep, vaultPubkeyHex: key)
                    try localPersistence.save(localHealthStore)
                    records = records.dropFirst(items.count)
                    removed = removed.dropFirst(deletions.count)
                }
            } catch SyncClientError.deviceRevoked {
                if token == generation { history.onRevoked?() }
                return
            } catch {
                if token == generation, !Task.isCancelled {
                    failed.insert(kind)
                    retryIfNeeded(error)
                }
                return
            }
        }
    }

    private func observe() {
        guard observers.isEmpty else { return }
        for kind in AppleReadType.standard {
            guard let type = kind.sampleType else { continue }
            let query = HKObserverQuery(sampleType: type, predicate: nil) { [weak self] _, done, error in
                let completion = ObserverCompletion(finish: done)
                Task { @MainActor in
                    defer { completion.finish() }
                    guard let self, error == nil else { return }
                    guard !self.access.disabled.contains(kind) else { return }
                    if self.enabled {
                        // Acknowledge the observer promptly. BGProcessing owns
                        // the resumable drain outside a foreground scene.
                        self.scheduleImport()
                        if self.foreground { self.startRefresh() }
                    } else {
                        await self.sync(kind)
                    }
                }
            }
            observers.append(query)
            store.execute(query)
            Task { try? await store.enableBackgroundDelivery(for: type, frequency: .immediate) }
        }
    }

    private func sync(_ kind: AppleReadType, window: BackfillLane.Window = .all) async {
        guard !Task.isCancelled else { return }
        let lane = BackfillLane(kind: kind, window: window)
        guard access.allows(kind, active: UIApplication.shared.applicationState == .active) else { return }
        if let pending = running[lane] { return await pending.value }
        guard (localReadEnabled || enabled), let activeScope = scope, let type = kind.sampleType else { return }
        let credentials = enabled ? VaultCredentialsStore.resolveActiveCredentials() : nil
        if enabled {
            guard let credentials, pairedScope() == activeScope,
                  localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) else { return }
        } else if kind == .route { return }
        let token = generation
        let task = Task {
            do {
                try await drain(kind, type, activeScope, credentials, window: window)
                guard generation == token else { return }
                failedLanes.remove(lane)
                if !failedLanes.contains(where: { $0.kind == kind }) { failed.remove(kind) }
                denied.remove(kind)
                if window != .all {
                    completedLanes.insert(lane)
                    updateWindows()
                }
            } catch SyncClientError.deviceRevoked {
                if generation == token { history.onRevoked?() }
            } catch {
                guard generation == token, !Task.isCancelled else { return }
                if (error as? HKError)?.code == .errorAuthorizationDenied {
                    denied.insert(kind)
                    updateWindows()
                } else {
                    if window != .all { retryIfNeeded(error) }
                    failedLanes.insert(lane)
                    failed.insert(kind)
                }
            }
        }
        running[lane] = task
        await task.value
        if generation == token { running[lane] = nil }
    }

    private func drain(_ kind: AppleReadType, _ type: HKSampleType, _ activeScope: String,
                       _ credentials: SyncCredentials?, window: BackfillLane.Window) async throws {
        var directory = Self.root.appending(path: activeScope)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var flags = URLResourceValues()
        flags.isExcludedFromBackup = true
        try directory.setResourceValues(flags)
        let file = directory.appending(path: kind.rawValue)
        let previous = try? JSONDecoder().decode(AppleCursor.self, from: Data(contentsOf: file))
        var bound: Date?
        #if compiler(>=6.4)
        if #available(iOS 27, *) {
            bound = try await store.earliestAuthorizedSampleDate(for: [type])[type]
        }
        #endif
        let partitioned = credentials != nil && window != .all
        if partitioned && (ledgers[kind] == nil || ledgers[kind]?.bound != bound) {
            // Legacy anchors use a different predicate. Reuse aliases, never
            // reuse their anchors across partitions. Stable origins make replay safe.
            ledgers[kind] = HistoryLedger(pivot: Date(), bound: bound, sleep: previous?.sleep)
        }
        let until = partitioned ? window.bounds(pivot: ledgers[kind]!.pivot).end : nil
        var cursor = partitioned ? ledgers[kind]!.cursor(window) : credentials == nil
            ? AppleCursor.start(bound: bound, previous: previous)
            : AppleCursor.fullHistory(bound: bound, previous: previous)
        func persist(_ current: AppleCursor) throws {
            let options: Data.WritingOptions = [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
            if partitioned {
                guard var latest = ledgers[kind], latest.bound == bound else { throw AppleImportError.interrupted }
                if kind == .heartRate && current.history?.finished == false { latest.indexFinalized = false }
                latest.commit(current, for: window)
                try JSONEncoder().encode(latest).write(to: file.appendingPathExtension("windows"), options: options)
                ledgers[kind] = latest
                inventory[kind] = latest.inventory
            } else {
                try JSONEncoder().encode(current).write(to: file, options: options)
                inventory[kind] = current.inventory
            }
        }
        let runningCardioBackfill = credentials == nil
            ? cursor.prepareOneTimeCardioBackfill(for: kind)
            : AppleCursor.requiresCardioBackfill(for: kind) && cursor.history?.finished != true
        let sourceRevision = runningCardioBackfill ? 2 : 1
        func checkAccess() throws {
            guard (localReadEnabled || enabled), !Task.isCancelled, scope == activeScope,
                  access.allows(kind, active: UIApplication.shared.applicationState == .active)
            else { throw AppleImportError.interrupted }
            if let credentials {
                guard enabled, localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex)
                else { throw AppleImportError.interrupted }
            }
        }
        try checkAccess()
        if credentials != nil, cursor.history == nil {
            // The census used to read every sample before the first receipt.
            // Start immediately. Only empty anchored reads prove completion.
            cursor.history = HistoryProgress(total: 0)
            try persist(cursor)
        }
        if let until, until <= cursor.since {
            cursor.history?.acknowledge(0)
            try persist(cursor)
            return
        }
        var changedLocalStore = false
        while true {
            try checkAccess()
            let queryStart = ContinuousClock.now
            let page = try await AppleHealthPage.read(store: store, type: type, since: cursor.since, after: cursor.anchor,
                limit: partitioned ? BackfillLane.pageSize(kind) : 250, until: until, partitioned: partitioned)
            try checkAccess()
            ImportTiming.query.record(since: queryStart, count: page.samples.count + page.removed.count)
            let empty = page.samples.isEmpty && page.removed.isEmpty
            if !empty {
                if kind == .route {
                    guard let credentials else { throw AppleImportError.interrupted }
                    let transport = AppleVaultTransport(credentials: credentials)
                    cursor.routeParents = try await AppleRoutes.sync(page, store: store, transport: transport,
                                                                     parents: cursor.routeParents ?? [:], checkAccess: checkAccess)
                } else {
                    let convertStart = ContinuousClock.now
                    let records = try await page.observations(for: kind)
                    ImportTiming.convert.record(since: convertStart, count: records.count)
                    try checkAccess()
                    // The historical stream goes directly to the vault. The
                    // phone's short local readiness window stays bounded.
                    let cutoff = Date().addingTimeInterval(-Double(LocalHealthStoreData.retentionDays) * 86400)
                    let recent = records.filter { $0.end >= cutoff }
                    if !recent.isEmpty || !page.removed.isEmpty {
                        localHealthStore.ingest(kind: kind, observations: recent, removed: page.removed)
                        if credentials == nil { try localPersistence.save(localHealthStore) }
                    }

                    if let credentials {
                        try checkAccess()
                        cursor = try await cursor.uploading(records, removed: page.removed, kind: kind,
                            anchor: page.anchor, sourceRevision: sourceRevision,
                            using: batchTransport(credentials))
                        try checkAccess()
                        if !recent.isEmpty || !page.removed.isEmpty {
                            changedLocalStore = true
                            localHealthStore.markUploadedToVault(
                                kind: kind,
                                observationIDs: recent.map(\.id),
                                removedIDs: page.removed.map(\.uuidString),
                                sleepIndex: kind == .sleepAnalysis ? cursor.sleep : nil,
                                vaultPubkeyHex: credentials.vaultPubkeyHex
                            )
                        }
                    }
                }
            }
            try checkAccess()
            cursor.inventory.include(page.samples)
            if !page.removed.isEmpty { cursor.recount = true }
            // A deletion can remove a boundary date or the only sample from a source.
            // Recount metadata in bounded pages only after draining the changes.
            if empty && cursor.recount {
                var current = AppleInventory()
                var after: Data?
                while true {
                    try checkAccess()
                    let part = try await AppleHealthPage.read(store: store, type: type, since: cursor.since, after: after, limit: 2000, until: until, partitioned: partitioned)
                    current.include(part.samples)
                    after = part.anchor
                    if part.samples.isEmpty && part.removed.isEmpty { break }
                }
                try checkAccess()
                cursor.inventory = current
                cursor.recount = false
            }
            if empty || credentials == nil || kind == .route {
                cursor.acknowledge(anchor: page.anchor, count: page.samples.count + page.removed.count, kind: kind)
            }
            if empty && changedLocalStore { try localPersistence.save(localHealthStore) }
            if empty && runningCardioBackfill && credentials == nil {
                cursor.markCardioBackfillComplete(for: kind)
            }
            try persist(cursor)
            if partitioned { publishProgress() }
            if empty { return }
        }
    }
}

#if DEBUG && targetEnvironment(simulator)
// Exercise the actual status view, page sender and protected checkpoint
// across process death. No HealthKit reads, stored credentials or network.
extension AppleHealthImport {
    func configureFixture(_ state: String, health: HealthV5Store) {
        let now = Date()
        fixtureTime = now
        enabled = true
        lastSuccess = now
        let review = state.hasPrefix("review")
        health.snapshot = HealthV5DebugFixtures.snapshot(for: review ? .edgeAlerts3 : .normal)
        if state == "review-offline" {
            let item = VaultConflict(conflictId: "sample", entityId: "match", acceptedValue: "pair",
                incomingValue: "keep_separate", acceptedByDeviceId: "one", incomingByDeviceId: "two", status: "open",
                acceptedName: "iPhone", incomingName: "Pixel")
            health.applyVaultSyncConflicts([item])
            health.snapshot.savedChoices = [item.id]
        }
        for (kind, count) in [(AppleReadType.workout, 1204), (.sleepAnalysis, 842), (.heartRate, 48920),
                              (.heartRateVariabilitySDNN, 2115), (.stepCount, 3650)] {
            var entry = AppleInventory()
            for _ in 0..<count { entry.include(start: now, end: now, source: "Sample") }
            inventory[kind] = entry
        }
        denied = [.restingHeartRate]
        switch state {
        case "syncing", "syncing-early", "transient", "finishing", "refresh-progress", "preparing":
            let early = state == "syncing-early"
            run = SyncRun(started: now.addingTimeInterval(early ? -4 : -45), manual: state == "refresh-progress")
            if state != "preparing" {
                run?.acknowledge(9380, accepted: 9380, at: now.addingTimeInterval(-20))
                run?.acknowledge(3100, accepted: 3100, at: now)
                run?.windows = state == "finishing" ? 99 : early ? 4 : 64
                run?.total = 100
                run?.eta = early ? nil : 60
                run?.indexing = state == "finishing"
            }
            sendingKind = .workout
            if state == "transient" { noteFailure(.relay) }
        case "background": paused = true
        case "waiting": failed = [.workout, .sleepAnalysis]
        case "last-synced": lastSuccess = now.addingTimeInterval(-7200)
        case "vault", "relay", "details":
            outage = SyncOutage(since: now.addingTimeInterval(-901), cause: state == "vault" ? .vault : .relay, retries: 7)
            failed = [.workout, .sleepAnalysis, .heartRate]
        case "partial-permission": denied.formUnion([.activeEnergyBurned, .distanceCycling])
        case "refresh-failed":
            run = SyncRun(started: now, manual: true)
            outage = SyncOutage(since: now.addingTimeInterval(-901), cause: .relay)
        case "refresh-done", "refresh-done-empty":
            var finished = SyncRun(started: now, manual: true)
            finished.acknowledge(36, accepted: state == "refresh-done" ? 36 : 0, at: now)
            result = (finished.result, now.addingTimeInterval(4))
        default: break
        }
    }

    func exerciseRelayRecovery(_ id: UUID) async {
        let file = URL.applicationSupportDirectory.appending(path: "relay-test-" + id.uuidString)
        let vault = E2EECrypto.generateKeypair()
        let device = E2EECrypto.generateKeypair()
        let credentials = SyncCredentials(baseURL: URL(string: "https://fixture.invalid/phone")!,
            deviceId: "fixture", deviceToken: "synthetic", vaultPubkeyHex: E2EECrypto.hexEncode(vault.publicKey.rawRepresentation),
            devicePrivateKey: device)
        do {
            let saved = try? Data(contentsOf: file)
            var ledger = try saved.map { try JSONDecoder().decode(HistoryLedger.self, from: $0) }
                ?? HistoryLedger(pivot: .now, bound: nil)
            var cursor = ledger.cursor(.recent)
            if saved == nil {
                cursor.history = HistoryProgress(total: 0)
                cursor.acknowledge(anchor: Data([1]), count: 7, kind: .stepCount)
                ledger.commit(cursor, for: .recent)
                try JSONEncoder().encode(ledger).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            }
            guard cursor.anchor == Data([1]), cursor.history?.completed == 7 else { return }
            progress = ledger.progress(for: .stepCount)
            run = SyncRun(started: .now)
            run?.acknowledge(7, accepted: 7, at: .now)
            let failures = RelayFixtureFaults()
            var transport = batchTransport(credentials)
            transport.send = { request in
                guard let url = request.url else { throw AppleImportError.rejected }
                let code = await failures.next()
                let response = HTTPURLResponse(url: url, statusCode: code, httpVersion: nil, headerFields: nil)!
                guard code == 200 else { return (Data(), response) }
                let path = "/api/v1/sync/canonical/health"
                let pub = E2EECrypto.hexEncode(device.publicKey.rawRepresentation)
                _ = try E2EECrypto.openAuthenticated(recipientPrivateKey: vault, expectedSenderPubkeyHex: pub,
                    method: "POST", path: path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: request.httpBody ?? Data()))
                let reply = try E2EECrypto.sealAuthenticated(senderPrivateKey: vault, recipientPubkeyHex: pub,
                    deviceId: "fixture", method: "POST", path: path,
                    plaintext: Data(#"{"read_only_health":true,"ignored_stale":1}"#.utf8))
                return (try JSONEncoder().encode(reply), response)
            }
            for _ in 0..<2 {
                retry.beginPass()
                do {
                    let next = try await cursor.uploading([], removed: [id], kind: .stepCount,
                        anchor: Data([2]), sourceRevision: 1, using: transport)
                    ledger.commit(next, for: .recent)
                    try JSONEncoder().encode(ledger).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                    progress = ledger.progress(for: .stepCount)
                    return
                } catch BatchTransportError.busy {
                    retry.interrupt()
                    if let delay = retry.nextDelay() { try await Task.sleep(for: delay) }
                }
            }
        } catch { assertionFailure("Relay fixture failed") }
    }
}

private actor RelayFixtureFaults {
    var count = 0
    func next() -> Int {
        defer { count += 1 }
        return count == 0 ? 500 : count < 4 ? 503 : 200
    }
}
#endif
