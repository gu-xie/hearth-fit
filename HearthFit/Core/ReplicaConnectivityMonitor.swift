import Foundation
import Network

/// Minimal reachability state used to drive private-replica reconnect rechecks.
enum ReplicaNetworkReachability: Equatable, Sendable {
    case satisfied
    case unsatisfied
}

/// Minimal abstraction over `NWPathMonitor` so unit tests can drive offline -> online
/// transitions deterministically without real networking.
protocol ReplicaPathMonitoring: AnyObject, Sendable {
    func start(onUpdate: @escaping @Sendable (ReplicaNetworkReachability) -> Void)
    func stop()
}

/// Production `Network.NWPathMonitor`-backed reachability monitor.
final class SystemReplicaPathMonitor: ReplicaPathMonitoring, @unchecked Sendable {
    private let queue = DispatchQueue(label: "app.hearthfit.replica.path-monitor", qos: .utility)
    private let lock = NSLock()
    private var monitor: NWPathMonitor?

    func start(onUpdate: @escaping @Sendable (ReplicaNetworkReachability) -> Void) {
        lock.lock()
        defer { lock.unlock() }
        guard monitor == nil else { return }
        let pathMonitor = NWPathMonitor()
        pathMonitor.pathUpdateHandler = { path in
            let state: ReplicaNetworkReachability = (path.status == .satisfied) ? .satisfied : .unsatisfied
            onUpdate(state)
        }
        pathMonitor.start(queue: queue)
        monitor = pathMonitor
    }

    func stop() {
        lock.lock()
        let current = monitor
        monitor = nil
        lock.unlock()
        current?.cancel()
    }

    deinit {
        stop()
    }
}

/// Coordinates private-replica first-launch verification and in-session reconnect rechecks.
///
/// - When `healthV5.privateReplica == nil` or `enabled == false` (the default), this controller
///   does not start path monitoring and makes zero CloudKit or vault calls.
/// - On first active launch with an enabled replica, it triggers `refreshPrivateReplica()`, which
///   performs a full stored-row recheck (`since_revision = 0`) because `PrivateReplica` starts
///   with `needsReconnectRecheck = true`.
/// - Whenever connectivity transitions from offline (`.unsatisfied`) back to online (`.satisfied`)
///   while the app is open, it triggers `recheckPrivateReplicaOnReconnect()`.
@MainActor
final class ReplicaConnectivityController {
    private let pathMonitor: any ReplicaPathMonitoring
    private weak var healthV5: HealthV5Store?
    private var isStarted = false
    private var isAppActive = false
    private var lastReachability: ReplicaNetworkReachability?
    private var needsReconnectOnNextSatisfied = false
    private var hasRunInitialLaunchRefresh = false
    private var monitorStreamContinuation: AsyncStream<ReplicaNetworkReachability>.Continuation?
    private var monitorTask: Task<Void, Never>?
    private var inFlightTask: Task<Void, Never>?

    init(pathMonitor: any ReplicaPathMonitoring = SystemReplicaPathMonitor()) {
        self.pathMonitor = pathMonitor
    }

    deinit {
        pathMonitor.stop()
    }

    private var isReplicaEnabled: Bool {
        healthV5?.privateReplica?.enabled == true
    }

    func attach(to store: HealthV5Store) {
        healthV5 = store
        startMonitorIfNeeded()
    }

    func setAppActive(_ active: Bool) {
        isAppActive = active
        guard let healthV5 else { return }
        if active {
            startMonitorIfNeeded()
            guard isReplicaEnabled else { return }
            if !hasRunInitialLaunchRefresh {
                hasRunInitialLaunchRefresh = true
                needsReconnectOnNextSatisfied = false
                triggerRefresh(on: healthV5, forceReconnectRecheck: false)
            } else if needsReconnectOnNextSatisfied && lastReachability != .unsatisfied {
                needsReconnectOnNextSatisfied = false
                triggerRefresh(on: healthV5, forceReconnectRecheck: true)
            } else {
                triggerRefresh(on: healthV5, forceReconnectRecheck: false)
            }
        } else {
            healthV5.markPrivateReplicaReconnectPending()
        }
    }

    /// Processes a network path status transition on the main actor.
    func handleReachabilityChange(_ reachability: ReplicaNetworkReachability) {
        let previous = lastReachability
        lastReachability = reachability

        guard let healthV5, isReplicaEnabled else { return }

        switch reachability {
        case .unsatisfied:
            needsReconnectOnNextSatisfied = true
            healthV5.markPrivateReplicaReconnectPending()
        case .satisfied:
            let returnedOnline = (previous == .unsatisfied) || needsReconnectOnNextSatisfied
            if returnedOnline {
                if isAppActive {
                    needsReconnectOnNextSatisfied = false
                    triggerRefresh(on: healthV5, forceReconnectRecheck: true)
                }
            } else if isAppActive && !hasRunInitialLaunchRefresh {
                hasRunInitialLaunchRefresh = true
                triggerRefresh(on: healthV5, forceReconnectRecheck: false)
            }
        }
    }

    /// Awaits any in-flight refresh or reconnect recheck task.
    func waitForInFlightRefresh() async {
        await inFlightTask?.value
    }

    func stop() {
        inFlightTask?.cancel()
        inFlightTask = nil
        monitorTask?.cancel()
        monitorTask = nil
        monitorStreamContinuation?.finish()
        monitorStreamContinuation = nil
        if isStarted {
            pathMonitor.stop()
            isStarted = false
        }
    }

    private func startMonitorIfNeeded() {
        guard !isStarted, isReplicaEnabled else { return }
        isStarted = true
        let (stream, continuation) = AsyncStream<ReplicaNetworkReachability>.makeStream()
        monitorStreamContinuation = continuation
        monitorTask = Task { @MainActor [weak self] in
            for await state in stream {
                guard !Task.isCancelled else { break }
                self?.handleReachabilityChange(state)
            }
        }
        pathMonitor.start { state in
            continuation.yield(state)
        }
    }

    private func triggerRefresh(on store: HealthV5Store, forceReconnectRecheck: Bool) {
        let previousTask = inFlightTask
        inFlightTask = Task { @MainActor in
            await previousTask?.value
            guard !Task.isCancelled, store.privateReplica?.enabled == true else { return }
            if forceReconnectRecheck {
                await store.recheckPrivateReplicaOnReconnect()
            } else {
                await store.refreshPrivateReplica()
            }
        }
    }
}
