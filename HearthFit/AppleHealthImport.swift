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
    private let store = HKHealthStore()
    private let trends: TrainingSyncController
    private var observers: [HKObserverQuery] = []
    private var running: [AppleReadType: Task<Void, Never>] = [:]
    private(set) var enabled = false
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
        guard let scope, enabled, kind != .route else { return }
        if allowed {
            access.disabled.remove(kind)
            Task { await sync(kind) }
        } else {
            access.disabled.insert(kind)
            running[kind]?.cancel()
        }
        UserDefaults.standard.set(access.disabled.map(\.rawValue), forKey: "appleExcluded." + scope)
    }

    init(trends: TrainingSyncController) {
        self.trends = trends
        restore()
    }

    private func pairedScope() -> String? {
        guard HKHealthStore.isHealthDataAvailable(),
              ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"] == nil,
              let credentials = VaultCredentialsStore.resolveActiveCredentials() else { return nil }
        let key = credentials.vaultPubkeyHex + ":" + credentials.deviceId
        return SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func restore() {
        let current = pairedScope()
        guard current != scope else { return }
        stop()
        scope = current
        enabled = current != nil && current == UserDefaults.standard.string(forKey: "appleVaultImport")
        if let current {
            let off = UserDefaults.standard.stringArray(forKey: "appleExcluded." + current) ?? []
            access.disabled = Set(off.compactMap(AppleReadType.init(rawValue:)))
        }
        if enabled { observe() }
        loadInventory()
    }

    private func loadInventory() {
        guard enabled, let scope else { return }
        let directory = Self.root.appending(path: scope)
        for kind in AppleReadType.allCases {
            let file = directory.appending(path: kind.rawValue)
            if let bytes = try? Data(contentsOf: file),
               let cursor = try? JSONDecoder().decode(AppleCursor.self, from: bytes) {
                inventory[kind] = cursor.inventory
            }
        }
    }

    func connect() async {
        restore()
        guard let scope else { message = "Pair your Mac vault first."; return }
        let token = generation
        do {
            try await store.requestAuthorization(toShare: [], read: AppleReadType.request)
            guard pairedScope() == scope, token == generation else { return }
            UserDefaults.standard.set(scope, forKey: "appleVaultImport")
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
        try? FileManager.default.removeItem(at: Self.root)
    }

    func disconnect() {
        UserDefaults.standard.removeObject(forKey: "appleVaultImport")
        stop()
        Task { try? await store.disableAllBackgroundDelivery() }
    }

    private func stop() {
        enabled = false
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
            try await store.requestAuthorization(toShare: [], read: [HKSeriesType.workoutRoute()])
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
        guard enabled else { return }
        let first: [AppleReadType] = [.sleepAnalysis, .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD, .restingHeartRate]
        for type in first + AppleReadType.standard.filter({ !first.contains($0) }) {
            guard enabled, !Task.isCancelled else { return }
            await sync(type)
            if type == .restingHeartRate { trends.triggerTrendsRefresh() }
        }
        if enabled { await trends.refreshTrendsNow() }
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
        guard enabled, let scope, pairedScope() == scope, let type = kind.sampleType,
              let credentials = VaultCredentialsStore.resolveActiveCredentials() else { return }
        let token = generation
        let task = Task {
            do {
                try await drain(kind, type, scope, credentials)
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

    private func drain(_ kind: AppleReadType, _ type: HKSampleType, _ scope: String,
                       _ credentials: SyncCredentials) async throws {
        var directory = Self.root.appending(path: scope)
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
        func checkAccess() throws {
            guard enabled, !Task.isCancelled, pairedScope() == scope,
                  access.allows(kind, active: UIApplication.shared.applicationState == .active)
            else { throw AppleImportError.interrupted }
        }
        while true {
            try checkAccess()
            let page = try await AppleHealthPage.read(store: store, type: type, since: cursor.since, after: cursor.anchor)
            try checkAccess()
            let empty = page.samples.isEmpty && page.removed.isEmpty
            if !empty {
                let transport = AppleVaultTransport(credentials: credentials)
                if kind == .route {
                    cursor.routeParents = try await AppleRoutes.sync(page, store: store, transport: transport,
                                                                     parents: cursor.routeParents ?? [:], checkAccess: checkAccess)
                } else {
                    let records = try page.samples.map { try AppleObservation(kind: kind, sample: $0) }
                    let batch = try AppleHealthBatch(kind: kind, observations: records, removed: page.removed, cursor: &cursor)
                    try checkAccess()
                    try await batch.send(using: transport)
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
            try JSONEncoder().encode(cursor).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            inventory[kind] = cursor.inventory
            if empty { return }
        }
    }
}
