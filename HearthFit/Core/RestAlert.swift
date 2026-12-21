import Foundation
import Observation

/// Privacy-safe local notification payload scheduled when a rest countdown completes.
/// Never include user name, strength profile, gym name, Apple Health data, or notes.
struct RestAlertSnapshot: Equatable, Sendable {
    let sessionID: UUID
    let fireAt: Date
    let title: String
    let body: String

    static func make(from session: TrainingSession?, at now: Date) -> RestAlertSnapshot? {
        guard let session,
              session.finishedAt == nil,
              let position = session.next,
              let restUntil = session.restUntil,
              restUntil > now
        else { return nil }
        let lift = session.plan.lifts[position.lift]
        let target = lift.sets[position.set]
        let nextSetLabel = target.isWarmup
            ? "Warm-up \(position.set + 1) of \(lift.warmups)"
            : "Work set \(position.set + 1 - lift.warmups) of \(lift.workingSets)"
        return RestAlertSnapshot(
            sessionID: session.id,
            fireAt: restUntil,
            title: "Rest complete",
            body: "\(lift.exercise.title) · \(nextSetLabel)"
        )
    }
}

enum RestAlertAuthorization: Equatable, Sendable {
    case notDetermined
    case authorized
    case denied
    case unsupported
}

@MainActor
protocol RestAlertClient: AnyObject {
    func authorizationStatus() async -> RestAlertAuthorization
    func requestAuthorization() async -> Bool
    func schedule(_ snapshot: RestAlertSnapshot, now: Date) async throws
    func cancelAll() async
}

/// Serializes local rest-complete notification transitions so rapid log, adjust,
/// skip, undo, and finish actions never race or leave stale pending alerts behind.
@MainActor @Observable
final class RestAlertCoordinator {
    private let client: (any RestAlertClient)?
    private let now: () -> Date
    private(set) var status: RestAlertAuthorization
    private(set) var scheduledSnapshot: RestAlertSnapshot?
    private var hasRequestedPermission = false

    private struct PendingRequest {
        let snapshot: RestAlertSnapshot?
        let enabled: Bool
        let requestPermissionIfNeeded: Bool
    }

    private var pending: PendingRequest?
    private var hasPending: Bool { pending != nil }
    private var drainTask: Task<Void, Never>?

    init(client: (any RestAlertClient)? = nil, now: @escaping () -> Date = { .now }) {
        self.client = client
        self.now = now
        status = client == nil ? .unsupported : .notDetermined
    }

    func reconcile(
        session: TrainingSession?,
        enabled: Bool,
        at now: Date,
        requestPermissionIfNeeded: Bool = false
    ) {
        let snapshot = enabled ? RestAlertSnapshot.make(from: session, at: now) : nil
        let mergedPrompt = (pending?.requestPermissionIfNeeded ?? false) || requestPermissionIfNeeded
        pending = PendingRequest(
            snapshot: snapshot,
            enabled: enabled,
            requestPermissionIfNeeded: mergedPrompt
        )
        guard drainTask == nil else { return }
        drainTask = Task { [weak self] in
            await self?.drain()
        }
    }

    func flush() async {
        while let task = drainTask {
            await task.value
        }
    }

    private func drain() async {
        defer { drainTask = nil }
        while let request = pending {
            pending = nil
            await apply(request)
        }
    }

    private func apply(_ request: PendingRequest) async {
        guard let client else {
            status = .unsupported
            scheduledSnapshot = nil
            return
        }

        // Always refresh authorization status so returning from iOS Settings clears stale
        // .denied warnings even when no rest countdown is active.
        var auth = await client.authorizationStatus()
        status = auth

        if hasPending { return }

        guard request.enabled, let snapshot = request.snapshot else {
            await client.cancelAll()
            scheduledSnapshot = nil
            return
        }

        if auth == .notDetermined, request.requestPermissionIfNeeded, !hasRequestedPermission {
            hasRequestedPermission = true
            _ = await client.requestAuthorization()
            auth = await client.authorizationStatus()
            status = auth
            if hasPending { return }
        }

        guard auth == .authorized else {
            await client.cancelAll()
            scheduledSnapshot = nil
            return
        }

        let currentNow = now()
        guard snapshot.fireAt > currentNow else {
            await client.cancelAll()
            scheduledSnapshot = nil
            return
        }

        if scheduledSnapshot == snapshot {
            return
        }

        do {
            try await client.schedule(snapshot, now: currentNow)
            scheduledSnapshot = snapshot
        } catch {
            scheduledSnapshot = nil
        }
    }
}
