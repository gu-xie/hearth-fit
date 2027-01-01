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
    private let store = HKHealthStore()
    private let trends: TrainingSyncController
    private weak var healthV5: HealthV5Store?
    private let localPersistence: LocalHealthStorePersistence
    private(set) var localHealthStore: LocalHealthStoreData
    private var observers: [HKObserverQuery] = []
    private var running: [AppleReadType: Task<Void, Never>] = [:]
    let history = VaultHistoryStore()
    private var refreshTask: Task<Void, Never>?
    private var reportTask: Task<Void, Never>?
    private var lastReport: Date?
    private var streamProgress: [AppleReadType: HistoryProgress] = [:]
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
            running[kind]?.cancel()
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
        self.healthV5 = healthV5
        self.localPersistence = localPersistence
        self.localHealthStore = localPersistence.load()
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
            if let bytes = try? Data(contentsOf: file),
               let cursor = try? JSONDecoder().decode(AppleCursor.self, from: bytes) {
                inventory[kind] = cursor.inventory
                streamProgress[kind] = cursor.history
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
        enabled = false
        localReadEnabled = false
        generation = UUID()
        sleepTask?.cancel()
        healthV5?.sleepHistory = SleepHistory()
        refreshTask?.cancel()
        refreshTask = nil
        reportTask?.cancel()
        reportTask = nil
        lastReport = nil
        streamProgress.removeAll()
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
        } catch { message = "Route access unavailable." }
    }

    func leaveForeground() {
        routeConsent = false
        running[.route]?.cancel()
    }

    func didSyncVault() {
        if enabled && !failed.isEmpty { startRefresh() }
        else { refreshHistory() }
    }

    private var sleepTask: Task<Void, Never>?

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
        sleepTask?.cancel()
        let date = healthV5.currentDate
        let calendar = healthV5.calendar
        let goal = healthV5.snapshot.bedtime.sleepGoal.minutes
        guard let credentials = VaultCredentialsStore.resolveActiveCredentials() else {
            if localReadEnabled {
                let local = localHealthStore
                sleepTask = Task {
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
        sleepTask = Task {
            do {
                let cache = try await AppleVaultTransport(credentials: credentials)
                    .fetchSleepDetail(through: date, calendar: calendar, goal: SleepGoal(minutes: goal))
                guard !Task.isCancelled,
                      VaultCredentialsStore.resolveActiveCredentials()?.vaultPubkeyHex == credentials.vaultPubkeyHex,
                      let feed = try cache.response(for: credentials.vaultPubkeyHex) else { return }
                // Merge into the live store, including any imports made while the request was in flight.
                localHealthStore.cachedSleep = cache
                try? localPersistence.save(localHealthStore)
                healthV5.sleepHistory = SleepHistory(feed, now: date, calendar: calendar, goal: goal, syncedAt: cache.syncedAt)
            } catch {
                guard !Task.isCancelled, VaultCredentialsStore.resolveActiveCredentials()?.vaultPubkeyHex == credentials.vaultPubkeyHex else { return }
                restoreSleep(credentials)
            }
        }
    }

    func refreshHistory() {
        refreshSleep()
        if ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil,
           let credentials = VaultCredentialsStore.resolveActiveCredentials() {
            // Reading the account's merged history does not grant permission
            // to read or upload any Apple Health records on this phone.
            history.refresh(using: AppleVaultTransport(credentials: credentials))
        }
    }

    func refresh() async {
        restore()
        if let refreshTask { return await refreshTask.value }
        refreshHistory()
        guard localReadEnabled || enabled else { return }
        let token = generation
        let task = Task { await refreshStreams() }
        refreshTask = task
        await task.value
        if generation == token { refreshTask = nil }
    }

    private func refreshStreams() async {
        let first: [AppleReadType] = [.sleepAnalysis, .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD, .restingHeartRate]
        let kinds = first + AppleReadType.standard.filter { !first.contains($0) }
        if enabled {
            for type in kinds {
                guard !Task.isCancelled else { return }
                await sync(type, prepareOnly: true)
            }
            publishProgress(force: true)
        }
        for type in kinds {
            guard !Task.isCancelled else { return }
            await sync(type)
            if type == .restingHeartRate {
                if enabled {
                    trends.triggerTrendsRefresh()
                } else {
                    healthV5?.applyLocalHealthStore(localHealthStore)
                }
            }
        }
        guard !Task.isCancelled else { return }
        if enabled, let credentials = VaultCredentialsStore.resolveActiveCredentials() {
            await flushPendingRecords()
            guard !Task.isCancelled else { return }
            publishProgress(force: true, finishedQueue: true)
            history.refresh(using: AppleVaultTransport(credentials: credentials))
            refreshSleep()
            await trends.refreshTrendsNow()
        } else if localReadEnabled {
            refreshSleep()
            healthV5?.applyLocalHealthStore(localHealthStore)
        }
    }

    private func publishProgress(force: Bool = false, finishedQueue: Bool = false) {
        guard enabled, !Task.isCancelled, let credentials = VaultCredentialsStore.resolveActiveCredentials(),
              localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) else { return }
        let kinds = AppleReadType.standard.filter { !access.disabled.contains($0) && !denied.contains($0) }
        let previous = progress
        let queueReady = finishedQueue || previous?.finished == true
        progress = HistoryProgress.aggregate(streamProgress, kinds: kinds,
                                             queueReady: queueReady && failed.isDisjoint(with: kinds))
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
                    let items = Array(records.prefix(250))
                    let deletions = Array(removed.prefix(250 - items.count))
                    let batch = try AppleHealthBatch(kind: kind, observations: items, removed: deletions, cursor: &cursor)
                    try await batch.send(using: AppleVaultTransport(credentials: credentials))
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
                if token == generation { failed.insert(kind) }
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
                    if self.enabled && self.progress?.finished != true {
                        await self.refresh()
                    } else {
                        await self.sync(kind)
                    }
                }
            }
            observers.append(query)
            store.execute(query)
            Task { try? await store.enableBackgroundDelivery(for: type, frequency: .hourly) }
        }
    }

    private func sync(_ kind: AppleReadType, prepareOnly: Bool = false) async {
        guard access.allows(kind, active: UIApplication.shared.applicationState == .active) else { return }
        if let pending = running[kind] { return await pending.value }
        guard (localReadEnabled || enabled), let activeScope = scope, let type = kind.sampleType else { return }
        let credentials = enabled ? VaultCredentialsStore.resolveActiveCredentials() : nil
        if enabled {
            guard let credentials, pairedScope() == activeScope,
                  localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) else { return }
        } else if kind == .route { return }
        let token = generation
        let task = Task {
            do {
                try await drain(kind, type, activeScope, credentials, prepareOnly: prepareOnly)
                guard generation == token else { return }
                failed.remove(kind)
                denied.remove(kind)
            } catch SyncClientError.deviceRevoked {
                if generation == token { history.onRevoked?() }
            } catch {
                guard generation == token, !Task.isCancelled else { return }
                if (error as? HKError)?.code == .errorAuthorizationDenied {
                    denied.insert(kind)
                } else { failed.insert(kind) }
            }
        }
        running[kind] = task
        await task.value
        if generation == token { running[kind] = nil }
    }

    private func drain(_ kind: AppleReadType, _ type: HKSampleType, _ activeScope: String,
                       _ credentials: SyncCredentials?, prepareOnly: Bool) async throws {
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
        var cursor = credentials == nil
            ? AppleCursor.start(bound: bound, previous: previous)
            : AppleCursor.fullHistory(bound: bound, previous: previous)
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
            // Count once, in bounded pages with a throwaway anchor. The actual
            // upload anchor advances only after an authenticated receipt.
            var total = 0
            var after: Data?
            if kind != .route {
                while true {
                    try checkAccess()
                    let part = try await AppleHealthPage.read(store: store, type: type, since: cursor.since,
                                                              after: after, limit: 2500)
                    if part.samples.isEmpty && part.removed.isEmpty { break }
                    total += part.samples.count + part.removed.count
                    after = part.anchor
                }
            }
            try checkAccess()
            cursor.history = HistoryProgress(total: total)
            try JSONEncoder().encode(cursor).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            streamProgress[kind] = cursor.history
        }
        if prepareOnly { return }
        var changedLocalStore = false
        while true {
            try checkAccess()
            let page = try await AppleHealthPage.read(store: store, type: type, since: cursor.since, after: cursor.anchor)
            try checkAccess()
            let empty = page.samples.isEmpty && page.removed.isEmpty
            if !empty {
                if kind == .route {
                    guard let credentials else { throw AppleImportError.interrupted }
                    let transport = AppleVaultTransport(credentials: credentials)
                    cursor.routeParents = try await AppleRoutes.sync(page, store: store, transport: transport,
                                                                     parents: cursor.routeParents ?? [:], checkAccess: checkAccess)
                } else {
                    let records = try page.samples.map { try AppleObservation(kind: kind, sample: $0) }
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
                            using: AppleVaultTransport(credentials: credentials))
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
                    let part = try await AppleHealthPage.read(store: store, type: type, since: cursor.since, after: after)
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
            try JSONEncoder().encode(cursor).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            inventory[kind] = cursor.inventory
            if let receipt = cursor.history, receipt != streamProgress[kind] {
                streamProgress[kind] = receipt
                publishProgress()
            }
            if empty { return }
        }
    }
}
