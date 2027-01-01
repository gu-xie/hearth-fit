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
    private(set) var enabled = false
    private(set) var localReadEnabled = false
    var localReadAuthorized: Bool { localReadEnabled || localHealthStore.consent.localReadEnabled }

    func setPendingAccountVaultUploadConsent(expectedVaultPubkeyHex: String?) {
        guard localHealthStore.consent.localReadEnabled else { return }
        localHealthStore.consent.vaultUpload = .pendingAccountVault(
            expectedVaultPubkeyHex: expectedVaultPubkeyHex?.lowercased()
        )
        try? localPersistence.save(localHealthStore)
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
            Task { await sync(kind) }
        } else {
            access.disabled.insert(kind)
            running[kind]?.cancel()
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

        // Preserve existing paired-user consent from `appleVaultImport` UserDefaults seamlessly.
        let legacyVaultEnabled = current != nil && current == UserDefaults.standard.string(forKey: "appleVaultImport")
        if legacyVaultEnabled, let credentials {
            if !localHealthStore.consent.localReadEnabled {
                localHealthStore.consent.localReadEnabled = true
            }
            if !localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) {
                localHealthStore.consent.vaultUpload = .consentedVault(vaultPubkeyHex: credentials.vaultPubkeyHex.lowercased())
            }
            try? localPersistence.save(localHealthStore)
        } else if let credentials,
                  localHealthStore.consent.localReadEnabled,
                  case .pendingAccountVault = localHealthStore.consent.vaultUpload {
            if localHealthStore.consent.vaultUpload.resolveForApprovedPairing(vaultPubkeyHex: credentials.vaultPubkeyHex) {
                if let current {
                    UserDefaults.standard.set(current, forKey: "appleVaultImport")
                }
                try? localPersistence.save(localHealthStore)
            }
        }

        let effectiveLocalEnabled = isHealthKitUsable() && localHealthStore.consent.localReadEnabled
        let effectiveVaultEnabled: Bool = {
            guard let credentials else { return false }
            return legacyVaultEnabled || localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex)
        }()

        let nextScope = current ?? (effectiveLocalEnabled ? Self.localAnchorScope : nil)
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
            await refresh()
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
        if let paired = pairedScope() {
            UserDefaults.standard.set(paired, forKey: "appleVaultImport")
        }
        restore()
        await flushLocalHealthToVaultIfConsented()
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
            scope = currentPairedScope
            localReadEnabled = true
            enabled = true
            loadInventory()
            message = nil
            observe()
            await refresh()
        } catch { message = "Apple Health access is unavailable. Try again later." }
    }

    func resetLocalData() {
        guard ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil else { return }
        disconnect()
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

    func refresh() async {
        restore()
        guard localReadEnabled || enabled else { return }
        let first: [AppleReadType] = [.sleepAnalysis, .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD, .restingHeartRate]
        for type in first + AppleReadType.standard.filter({ !first.contains($0) }) {
            guard (localReadEnabled || enabled), !Task.isCancelled else { return }
            await sync(type)
            if type == .restingHeartRate {
                if enabled {
                    trends.triggerTrendsRefresh()
                } else {
                    healthV5?.applyLocalHealthStore(localHealthStore)
                }
            }
        }
        await flushLocalHealthToVaultIfConsented()
        if enabled {
            await trends.refreshTrendsNow()
        } else if localReadEnabled {
            healthV5?.applyLocalHealthStore(localHealthStore)
        }
    }

    /// Flushes any locally collected health records to the paired Mac vault via the existing
    /// mandatory E2EE v2 protocol when paired and vault-upload consent is granted.
    func flushLocalHealthToVaultIfConsented() async {
        guard enabled, let credentials = VaultCredentialsStore.resolveActiveCredentials() else { return }
        var working = localHealthStore
        do {
            let outcome = try await LocalHealthVaultSyncer.syncPending(
                store: &working,
                credentials: credentials
            )
            if !outcome.skippedDueToConsent {
                localHealthStore = working
                try? localPersistence.save(localHealthStore)
            }
        } catch {
            // Leave pending records unsent in LocalHealthStore for retry on next refresh.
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
                    await self.sync(kind)
                }
            }
            observers.append(query)
            store.execute(query)
            Task { try? await store.enableBackgroundDelivery(for: type, frequency: .hourly) }
        }
    }

    private func sync(_ kind: AppleReadType) async {
        guard access.allows(kind, active: UIApplication.shared.applicationState == .active) else { return }
        if let pending = running[kind] { return await pending.value }
        guard (localReadEnabled || enabled), let activeScope = scope, let type = kind.sampleType else { return }
        let credentials = enabled ? VaultCredentialsStore.resolveActiveCredentials() : nil
        if kind == .route && credentials == nil { return }
        let token = generation
        let task = Task {
            do {
                try await drain(kind, type, activeScope, credentials)
                guard generation == token else { return }
                failed.remove(kind)
                denied.remove(kind)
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
                       _ credentials: SyncCredentials?) async throws {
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
        var cursor = AppleCursor.start(bound: bound, previous: previous)
        let runningCardioBackfill = cursor.prepareOneTimeCardioBackfill(for: kind)
        let sourceRevision = runningCardioBackfill ? 2 : 1
        func checkAccess() throws {
            guard (localReadEnabled || enabled), !Task.isCancelled, scope == activeScope,
                  access.allows(kind, active: UIApplication.shared.applicationState == .active)
            else { throw AppleImportError.interrupted }
        }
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
                    localHealthStore.ingest(kind: kind, observations: records, removed: page.removed)
                    try? localPersistence.save(localHealthStore)

                    if let credentials, localHealthStore.consent.allowsUpload(toVaultPubkeyHex: credentials.vaultPubkeyHex) {
                        let transport = AppleVaultTransport(credentials: credentials)
                        let batch = try AppleHealthBatch(
                            kind: kind,
                            observations: records,
                            removed: page.removed,
                            cursor: &cursor,
                            sourceRevision: sourceRevision
                        )
                        try checkAccess()
                        try await batch.send(using: transport)
                        localHealthStore.markUploadedToVault(
                            kind: kind,
                            observationIDs: records.map(\.id),
                            removedIDs: page.removed.map(\.uuidString),
                            sleepIndex: kind == .sleepAnalysis ? cursor.sleep : nil,
                            vaultPubkeyHex: credentials.vaultPubkeyHex
                        )
                        try? localPersistence.save(localHealthStore)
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
            cursor.anchor = page.anchor
            if empty && runningCardioBackfill {
                cursor.markCardioBackfillComplete(for: kind)
            }
            try JSONEncoder().encode(cursor).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            inventory[kind] = cursor.inventory
            if empty { return }
        }
    }
}
