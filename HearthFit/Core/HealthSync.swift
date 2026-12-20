import Foundation
import Observation

/// Only preferences and IDs of local sessions belong in the training log.
/// Apple Health workouts are a read-only snapshot, never encoded or exported.
struct HealthSettings: Codable, Equatable {
    var importWorkouts = false
    var saveWorkouts = false
    var useForRecovery = true
    var pending: [UUID] = []
    var saved: Set<UUID> = []

    func isValid(for history: [TrainingSession]) -> Bool {
        let queued = Set(pending)
        let local = Set(history.map(\.id))
        return (saveWorkouts || pending.isEmpty) && queued.count == pending.count
            && queued.isDisjoint(with: saved) && queued.union(saved).isSubset(of: local)
    }
}

struct HealthWorkout: Equatable, Identifiable, Sendable {
    /// These are product estimates for planning, never measured readiness.
    enum Activity: Sendable {
        case run, walk, ride, swim, row, legs, upper, mixed, other

        var symbol: String {
            switch self {
            case .run: "figure.run"
            case .walk: "figure.walk"
            case .ride: "bicycle"
            case .swim: "figure.pool.swim"
            case .row: "figure.rower"
            case .legs: "figure.stair.stepper"
            case .upper: "figure.hand.cycling"
            case .mixed: "figure.mixed.cardio"
            case .other: "figure.cooldown"
            }
        }

        var muscles: [Muscle] {
            switch self {
            case .run, .walk, .legs: [.quads, .glutes, .hamstrings, .calves]
            case .ride: [.quads, .glutes, .hamstrings]
            case .swim: [.shoulders, .back, .triceps, .chest, .quads]
            case .row: [.back, .biceps, .quads, .glutes, .hamstrings]
            case .upper: [.shoulders, .triceps, .biceps, .back]
            case .mixed: Muscle.allCases
            case .other: []
            }
        }

        var pointsPerHour: Double {
            switch self {
            case .run: 30
            case .walk: 8
            case .ride, .swim, .row, .upper, .legs: 20
            case .mixed: 12
            case .other: 0
            }
        }
    }

    let id: UUID
    let title: String
    let activity: Activity
    let source: String
    let startedAt: Date
    let endedAt: Date
    let duration: TimeInterval
    var distanceMeters: Double?
    var kilocalories: Double?
    var fromHearthFit = false

    func impact(at date: Date) -> Double {
        let age = date.timeIntervalSince(endedAt)
        guard age >= 0, age < 48 * 3600 else { return 0 }
        return min(40, activity.pointsPerHour * duration / 3600) * (1 - age / (48 * 3600))
    }

    static func visible(_ workouts: [Self], at date: Date) -> [Self] {
        var seen: Set<UUID> = []
        return workouts.filter {
            !$0.fromHearthFit && $0.startedAt <= $0.endedAt && $0.endedAt <= date
                && $0.duration.isFinite && $0.duration > 0 && seen.insert($0.id).inserted
        }.sorted { $0.startedAt > $1.startedAt }
    }
}

/// This is the entire payload sent to HealthKit. No gym, profile, lifts,
/// weights, notes, inferred calories or imported records leave the local log.
struct StrengthWorkout: Equatable, Sendable {
    let id: UUID
    let start: Date
    let end: Date
    var syncID: String { "app.hearthfit.ios.workout.\(id.uuidString)" }

    init?(_ session: TrainingSession) {
        guard let end = session.finishedAt, end >= session.startedAt, !session.completed.isEmpty else { return nil }
        id = session.id
        start = session.startedAt
        self.end = end
    }
}

enum HealthDirection { case read, write, both }

@MainActor
protocol WorkoutHealthClient: AnyObject {
    var available: Bool { get }
    var canWrite: Bool { get }
    var earliestReadDate: Date? { get }
    func authorize(read: Bool, write: Bool) async throws
    func workouts() async throws -> [HealthWorkout]
    func save(_ workout: StrengthWorkout) async throws
    #if DEBUG && targetEnvironment(simulator)
    func nativeMatchSummary(for sessionIDs: [UUID]) async -> String?
    #endif
}

extension WorkoutHealthClient {
    var earliestReadDate: Date? { nil }
    #if DEBUG && targetEnvironment(simulator)
    func nativeMatchSummary(for sessionIDs: [UUID]) async -> String? { nil }
    #endif
}

@MainActor @Observable
final class HealthSync {
    private let client: (any WorkoutHealthClient)?
    private(set) var workouts: [HealthWorkout] = []
    private(set) var lastRead: Date?
    private(set) var earliestReadDate: Date?
    private(set) var readingIssue: String?
    private(set) var writingIssue: String?
    private(set) var busy = false
    private var refreshRequested = false
    #if DEBUG && targetEnvironment(simulator)
    private(set) var nativeMatchSummary: String?
    #endif

    init(client: (any WorkoutHealthClient)?) { self.client = client }
    var available: Bool { client?.available == true }

    func set(_ direction: HealthDirection, enabled: Bool, in store: WorkoutStore) async {
        guard !store.loadFailed, !busy else { return }
        let reading = direction != .write
        let writing = direction != .read
        var allowWrite = enabled && writing
        if enabled {
            guard let client, client.available else { return }
            busy = true
            do {
                // Keep both selected scopes when adding a second direction.
                // HealthKit can otherwise drop the earlier authorization.
                let settings = store.log.health
                try await client.authorize(read: reading || settings?.importWorkouts == true,
                                           write: writing || (settings?.saveWorkouts == true && client.canWrite))
            } catch {
                busy = false
                if reading { readingIssue = "Couldn’t request workout history. Try again on your iPhone." }
                if writing { writingIssue = "Couldn’t request permission to save workouts. Try again on your iPhone." }
                return
            }
            busy = false
            if writing && !client.canWrite {
                writingIssue = Self.permissionMessage
                guard reading else { return }
                allowWrite = false
            }
        }
        guard store.save({ log in
            var settings = log.health ?? HealthSettings()
            if reading { settings.importWorkouts = enabled }
            if writing {
                settings.saveWorkouts = allowWrite
                if !enabled { settings.pending = [] }
            }
            log.health = settings
        }) else { return }
        if reading {
            readingIssue = nil
            if !enabled {
                workouts = []
                lastRead = nil
                earliestReadDate = nil
                store.replanForHealth()
            }
        }
        if writing && (!enabled || allowWrite) { writingIssue = nil }
        if enabled { await refresh(in: store) }
    }

    func setRecovery(_ enabled: Bool, in store: WorkoutStore) {
        if store.save({ $0.health?.useForRecovery = enabled }) {
            store.replanForHealth()
        }
    }

    /// A foreground event, a pull to refresh and a just-finished workout
    /// may overlap. Serialize them, and drain sessions logged during a query.
    func refresh(in store: WorkoutStore) async {
        guard !store.loadFailed, let client, client.available else { return }
        guard !busy else { refreshRequested = true; return }
        busy = true
        defer { busy = false }
        repeat {
            refreshRequested = false
            if store.log.health?.saveWorkouts == true { await writePending(in: store, using: client) }
            if store.log.health?.importWorkouts == true {
                do {
                    let snapshot = try await client.workouts()
                    let visible = HealthWorkout.visible(snapshot, at: .now)
                    workouts = visible
                    earliestReadDate = client.earliestReadDate
                    lastRead = .now
                    readingIssue = nil
                    // Always ask the store to evaluate decay-based replanning even when
                    // the visible snapshot array is unchanged; it safely defers if a sheet is open.
                    store.replanForHealth()
                } catch {
                    readingIssue = "Couldn’t refresh your workout history. Unlock your iPhone and try again."
                }
            }
            #if DEBUG && targetEnvironment(simulator)
            let tracked = (store.log.health?.pending ?? []) + Array(store.log.health?.saved ?? [])
            if !tracked.isEmpty {
                nativeMatchSummary = await client.nativeMatchSummary(for: tracked.sorted { $0.uuidString < $1.uuidString })
            } else if ProcessInfo.processInfo.environment["HEARTH_TEST_HEALTH"] == "simulator" {
                nativeMatchSummary = "0"
            }
            #endif
        } while refreshRequested
    }

    private static let permissionMessage = "Allow Hearth Fit to write Workouts in Apple Health to save new sessions."

    private func writePending(in store: WorkoutStore, using client: any WorkoutHealthClient) async {
        guard client.canWrite else { writingIssue = Self.permissionMessage; return }
        writingIssue = nil
        for id in store.log.health?.pending ?? [] {
            guard let session = store.log.history.first(where: { $0.id == id }),
                  let workout = StrengthWorkout(session) else {
                writingIssue = "Check the start and end times of the pending workout."
                continue
            }
            do {
                try await client.save(workout)
                guard store.save({ log in
                    log.health?.pending.removeAll { $0 == id }
                    log.health?.saved.insert(id)
                }) else { return }
            } catch {
                writingIssue = "Saved on this iPhone. Sync again to retry sending the workout to Apple Health."
            }
        }
    }
}
