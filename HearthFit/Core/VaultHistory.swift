import CryptoKit
import Foundation
import Observation
import PulseBridgeKit

/// Keep only the canonical winners and session summaries. Do not persist
/// attached reviews, route points, stage segments, or high-frequency samples.
struct HistoryWorkout: Codable, Equatable, Identifiable, Sendable {
    let id: String
    let title: String?
    let subtype: String
    let startMs: Int64
    let durationMs: Int64
    let primarySourceLabel: String

    var start: Date { Date(timeIntervalSince1970: Double(startMs) / 1000) }
}

struct HistorySleep: Codable, Equatable, Sendable {
    let startMs: Int64
    let endMs: Int64
    let asleepDurationMs: Int64
}

struct HistoryDay: Codable, Equatable, Identifiable, Sendable {
    let date: Date
    let summary: VaultTrendsDayRecord
    let mainSleep: HistorySleep?
    let naps: [HistorySleep]
    let workouts: [HistoryWorkout]
    var id: String { summary.date }
}

struct VaultHistory: Codable, Equatable, Sendable {
    let revision: Int64?
    let through: String
    let timeZone: String
    let days: [HistoryDay]
}

@MainActor @Observable
final class VaultHistoryStore {
    private(set) var snapshot: VaultHistory?
    private(set) var projection: ReplicaProjection?
    private var replacements: [UUID: UUID] = [:]
    func selection(_ id: UUID) -> UUID { replacements[id] ?? id }
    private(set) var sessions: [TrainingSession] = []
    private(set) var workouts: [HealthWorkout] = []
    private(set) var unavailable = false
    private(set) var refreshing = false
    private var location: ReplicaLocation?
    private var replica: ReplicaChannel?
    private let reports: VaultReportRefresh
    private weak var store: WorkoutStore?
    private weak var health: HealthV5Store?
    private weak var sync: TrainingSyncController?
    var onRevoked: (() -> Void)?

    init(store: WorkoutStore, health: HealthV5Store?, sync: TrainingSyncController) {
        self.store = store
        self.health = health
        self.sync = sync
        reports = sync.reports
    }

    func restore(using credentials: SyncCredentials) {
        let next = ReplicaLocation(credentials)
        if location?.account == next.account, replica != nil { return }
        if location?.account != next.account, location != nil { clear() }
        location = next
        store?.pairedHistory = self
        if let health, !health.usesCanonicalReplica {
            health.clearReplica()
            health.usesCanonicalReplica = true
        }
        do {
            #if DEBUG && targetEnvironment(simulator)
            ReplicaProbe.mark("before-open")
            #endif
            let database = try CanonicalReplica(next.open())
            replica = ReplicaChannel(database)
            if let sync, let store {
                let pending = sync.pendingSessionIDs
                try database.enqueue(store.log.history.filter { pending.contains($0.id) }, ecosystem: "hearth_fit")
            }
            try publish(database, view: database.read(), offline: true)
            unavailable = false
            #if DEBUG && targetEnvironment(simulator)
            ReplicaProbe.mark("restored")
            #endif
            let legacy = URL.applicationSupportDirectory.appending(path: "MergedHistory/v1.sealed")
            if FileManager.default.fileExists(atPath: legacy.path) { try FileManager.default.removeItem(at: legacy) }
        } catch { unavailable = true }
    }

    func clear() {
        reports.reset(.history)
        replica?.access { $0.db.close() }
        replica = nil
        projection = nil
        replacements = [:]
        sessions = []
        workouts = []
        store?.pairedHistory = nil
        health?.clearReplica()
        refreshing = false
        snapshot = nil
        do {
            try location?.destroy()
            unavailable = false
        } catch { unavailable = true }
        location = nil
    }

    func changedSessions(_ before: [TrainingSession], _ after: [TrainingSession]) {
        guard let replica else { return }
        let old = Dictionary(uniqueKeysWithValues: before.map { ($0.id, $0) })
        let new = Set(after.map(\.id))
        do {
            try replica.access { database in
                try database.enqueue(after.filter { old[$0.id] != $0 }, ecosystem: "hearth_fit",
                                     removing: old.keys.filter { !new.contains($0) })
                try publishWorkouts(database)
            }
        } catch { unavailable = true }
    }

    func ingest(_ rows: [AppleObservation], removed: [UUID]) throws {
        guard let replica else { throw ReplicaFailure.closed }
        try replica.access { database in
            try database.enqueue(rows.compactMap(\.pendingWorkout), ecosystem: "apple_health", removing: removed)
            try publishWorkouts(database)
        }
    }

    private func publishWorkouts(_ replica: CanonicalReplica) throws {
        var imports = try replica.pending(HealthWorkout.self, ecosystem: "apple_health")
        var training = try replica.pending(TrainingSession.self, ecosystem: "hearth_fit")
        let local = Dictionary(uniqueKeysWithValues: (store?.log.history ?? []).map { ($0.id, $0) })
        for row in projection?.records ?? [] {
            guard let workout = row.workout else { continue }
            let existing = workout.sessionKey.flatMap(UUID.init(uuidString:)).flatMap { local[$0] }
            let session = workout.session(local: existing)
            if let session { training.append(session) }
            imports.append(workout.display(id: row.id, session: session?.id))
        }
        sessions = training.sorted { $0.startedAt > $1.startedAt }
        workouts = imports.sorted { $0.startedAt > $1.startedAt }
    }

    private func publish(_ replica: CanonicalReplica, view: ReplicaProjection?, offline: Bool) throws {
        projection = view
        replacements = Dictionary(uniqueKeysWithValues: try replica.db.query("SELECT old,target FROM aliases") {
            (ReplicaSources.selection($0.string(0)), ReplicaSources.selection($0.string(1)))
        })
        try publishWorkouts(replica)
        guard let projection else { return }
        snapshot = projection.history()
        health?.applyReplica(projection, offline: offline)
    }

    func selection(_ screen: ReplicaProjection.Screen, through date: Date) -> ReplicaSelection {
        let ids = projection.flatMap { view in
            try? replica?.access { try $0.workoutIDs(view, screen: screen, through: date) }
        }
        return ReplicaSelection(projection, screen: screen, through: date, sessions: sessions,
                                workouts: workouts, indexedIDs: ids)
    }

    func refreshCurrent() async {
        if let credentials = VaultCredentialsStore.resolveActiveCredentials() {
            _ = await refresh(using: AppleVaultTransport(credentials: credentials)).value
        }
    }

    @discardableResult
    func refresh(using transport: AppleVaultTransport) -> Task<Bool, Never> {
        restore(using: transport.credentials)
        guard let replica else { return Task { false } }
        let request = VaultReportRefresh.Request(scope: location?.account, date: reports.now(), calendar: .current)
        return reports.refresh(.history, request: request) { [self] in
            refreshing = true
            defer { if self.replica === replica { refreshing = false } }
            do {
                let view = try await replica.pull(transport, prior: projection)
                try Task.checkCancellation()
                guard self.replica === replica else { throw CancellationError() }
                if view.revision != projection?.revision || view.zone != projection?.zone {
                    try replica.access { try publish($0, view: view, offline: false) }
                } else if health?.snapshot.connection == .offline || health?.sleepHistory.offline == true {
                    health?.applyReplica(view, offline: false)
                }
                unavailable = false
            } catch {
                try Task.checkCancellation()
                guard self.replica === replica else { throw CancellationError() }
                if case SyncClientError.deviceRevoked = error {
                    clear()
                    onRevoked?()
                } else {
                    unavailable = true
                    health?.markVaultTrendsFailed(SyncCopy.vault)
                }
                throw error
            }
        }
    }
}
