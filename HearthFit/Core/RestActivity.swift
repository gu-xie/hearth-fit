import Foundation
import Observation

/// Privacy-safe rest countdown data shared with the Lock Screen and Dynamic Island.
/// Never include user name, strength profile, gym name, Apple Health data, or notes.
struct RestActivitySnapshot: Equatable, Sendable {
    let sessionID: UUID
    let restToken: String
    let restStartedAt: Date
    let restEndsAt: Date
    let nextExerciseTitle: String
    let nextSetLabel: String
    let supersetRoundLabel: String?
    let completedSets: Int
    let totalSets: Int
    let group: TrainingGroup

    static func make(from session: TrainingSession?, at now: Date) -> RestActivitySnapshot? {
        guard let session,
              session.finishedAt == nil,
              let position = session.next,
              let restUntil = session.restUntil,
              let restToken = session.currentRestToken,
              restUntil > now
        else { return nil }
        let lift = session.plan.lifts[position.lift]
        let target = lift.sets[position.set]
        let nextSetLabel = target.isWarmup
            ? "Warm-up \(position.set + 1) of \(lift.warmups)"
            : "Work set \(position.set + 1 - lift.warmups) of \(lift.workingSets)"
        let startedAt = min(session.restStartedAt ?? session.completed.last?.loggedAt ?? now, restUntil)
        return RestActivitySnapshot(
            sessionID: session.id,
            restToken: restToken,
            restStartedAt: startedAt,
            restEndsAt: restUntil,
            nextExerciseTitle: lift.exercise.title,
            nextSetLabel: nextSetLabel,
            supersetRoundLabel: session.plan.supersetRoundLabel(at: position),
            completedSets: session.completed.count,
            totalSets: session.plan.totalSets,
            group: lift.exercise.muscle.group
        )
    }
}

enum RestActivityStatus: Equatable, Sendable {
    case idle
    case active
    case disabledByUser
    case unsupported
    case unavailable
}

struct RestActivityRecord: Equatable, Sendable {
    let id: String
    let sessionID: UUID
    let snapshot: RestActivitySnapshot?
}

@MainActor
protocol RestActivityClient: AnyObject {
    var isSupported: Bool { get }
    var areActivitiesEnabled: Bool { get }
    func existingActivities() -> [RestActivityRecord]
    func start(_ snapshot: RestActivitySnapshot) async throws -> String
    func update(id: String, snapshot: RestActivitySnapshot) async throws
    func end(id: String) async
}

/// Serializes Live Activity transitions so rapid log, adjust, skip, and undo
/// actions cannot race out of order or leave orphaned activities behind.
@MainActor @Observable
final class RestActivityCoordinator {
    private let client: (any RestActivityClient)?
    private(set) var status: RestActivityStatus
    private(set) var activeSnapshot: RestActivitySnapshot?
    private var pendingSnapshot: RestActivitySnapshot?
    private var hasPending = false
    private var drainTask: Task<Void, Never>?

    init(client: (any RestActivityClient)? = nil) {
        self.client = client
        if let client {
            if !client.isSupported {
                status = .unsupported
            } else if !client.areActivitiesEnabled {
                status = .disabledByUser
            } else {
                status = .idle
            }
        } else {
            status = .unsupported
        }
    }

    func reconcile(session: TrainingSession?, at now: Date) {
        pendingSnapshot = RestActivitySnapshot.make(from: session, at: now)
        hasPending = true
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
        while hasPending {
            let desired = pendingSnapshot
            pendingSnapshot = nil
            hasPending = false
            await apply(desired)
        }
    }

    private func apply(_ desired: RestActivitySnapshot?) async {
        guard let client else {
            activeSnapshot = nil
            status = .unsupported
            return
        }
        let existing = client.existingActivities()
        guard let snapshot = desired else {
            for record in existing {
                await client.end(id: record.id)
            }
            activeSnapshot = nil
            if !client.isSupported {
                status = .unsupported
            } else if !client.areActivitiesEnabled {
                status = .disabledByUser
            } else {
                status = .idle
            }
            return
        }
        for record in existing where record.sessionID != snapshot.sessionID {
            await client.end(id: record.id)
        }
        let matching = existing.filter { $0.sessionID == snapshot.sessionID }
        if let primary = matching.first {
            for duplicate in matching.dropFirst() {
                await client.end(id: duplicate.id)
            }
            if primary.snapshot == snapshot {
                activeSnapshot = snapshot
                if !client.isSupported {
                    status = .unsupported
                } else if !client.areActivitiesEnabled {
                    status = .disabledByUser
                } else {
                    status = .active
                }
                return
            }
            do {
                try await client.update(id: primary.id, snapshot: snapshot)
                activeSnapshot = snapshot
                status = .active
            } catch {
                await client.end(id: primary.id)
                await startFresh(snapshot, using: client)
            }
        } else {
            await startFresh(snapshot, using: client)
        }
    }

    private func startFresh(_ snapshot: RestActivitySnapshot, using client: any RestActivityClient) async {
        guard client.isSupported else {
            activeSnapshot = nil
            status = .unsupported
            return
        }
        guard client.areActivitiesEnabled else {
            activeSnapshot = nil
            status = .disabledByUser
            return
        }
        do {
            _ = try await client.start(snapshot)
            activeSnapshot = snapshot
            status = .active
        } catch {
            activeSnapshot = nil
            status = .unavailable
        }
    }
}
