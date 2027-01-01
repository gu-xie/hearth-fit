import Foundation
import Observation

/// Legacy save preferences and pending IDs are intentionally ignored on
/// decode. No version of this client can submit workouts to Apple Health.
struct HealthSettings: Codable, Equatable {
    var importWorkouts = false
    var useForRecovery = true
    var includeMetrics: Bool?
    var remindToTrack: Bool?
    var reviewStoreID: UUID?
    var maxHeartRateBpm: Int?
    var ageYears: Int?
    var distanceUnit: DistanceUnit?
    var cardioBackfillVersion: Int?
}

struct HealthWorkout: Codable, Equatable, Identifiable, Sendable {
    /// These are product estimates for planning, never measured readiness.
    enum Activity: String, Codable, Sendable {
        case run, walk, ride, swim, row, legs, upper, mixed, strength, core, other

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
            case .strength: "figure.strengthtraining.traditional"
            case .core: "figure.core.training"
            case .other: "figure.cooldown"
            }
        }

        var isCardio: Bool {
            switch self {
            case .run, .walk, .ride, .swim, .row, .legs, .upper, .mixed: true
            case .strength, .core, .other: false
            }
        }

        var muscles: [Muscle] {
            switch self {
            case .run, .walk, .legs: [.quads, .glutes, .hamstrings, .calves]
            case .ride: [.quads, .glutes, .hamstrings, .calves]
            case .swim: [.shoulders, .back, .triceps, .chest, .core, .quads]
            case .row: [.back, .biceps, .quads, .glutes, .hamstrings, .core]
            case .upper: [.shoulders, .triceps, .biceps, .back, .core]
            case .mixed: Muscle.allCases
            case .core: [.core]
            case .strength, .other: []
            }
        }

        var pointsPerHour: Double {
            switch self {
            case .run: 30
            case .walk: 8
            case .ride, .swim, .row, .upper, .legs: 20
            case .mixed: 12
            case .strength, .core: 24
            case .other: 0
            }
        }
    }

    let id: UUID
    var title: String
    var activity: Activity
    var source: String
    var rawSource: String? = nil
    let startedAt: Date
    let endedAt: Date
    let duration: TimeInterval
    var distanceMeters: Double?
    var kilocalories: Double?
    var caloriesKind: CaloriesKind? = nil
    var caloriesLabel: String? = nil
    var fromHearthFit = false

    var averageHeartRate: Double?
    var maximumHeartRate: Double?
    var heartRateZones: [HeartRateZoneBucket]? = nil
    var effortScore: Double?
    var review: WorkoutReview?
    var elevationGainMeters: Double? = nil
    var autoRating: WorkoutAutoRating? = nil

    var effectiveEffortFactor: Double {
        if let review, review.effort != nil { return review.effortFactor }
        if let autoRating { return autoRating.effortFactor }
        return 1
    }

    var muscles: [Muscle] {
        let focus = review?.muscles ?? []
        let trained = focus.isEmpty ? activity.muscles : focus
        return Muscle.allCases.filter { trained.contains($0) || review?.feelings[$0] != nil }
    }

    func impact(at date: Date) -> Double {
        guard !muscles.isEmpty else { return 0 }
        let rate = review?.focusTitle == nil ? activity.pointsPerHour : Activity.strength.pointsPerHour
        let points = rate * duration / 3600 * effectiveEffortFactor
        return min(40, points) * WorkoutReview.remaining(since: endedAt, at: date)
    }

    func recoveryPoints(at date: Date) -> [Muscle: Double] {
        let remaining = WorkoutReview.remaining(since: endedAt, at: date)
        guard remaining > 0 else { return [:] }
        let score = impact(at: date)
        let focus = review?.muscles ?? []
        let affected = focus.isEmpty ? activity.muscles : focus
        var points = Dictionary(uniqueKeysWithValues: affected.map { ($0, score) })
        review?.applyFeelings(to: &points, remaining: remaining)
        return points
    }

    mutating func removeMetrics() {
        kilocalories = nil
        caloriesKind = nil
        caloriesLabel = nil
        averageHeartRate = nil
        maximumHeartRate = nil
        heartRateZones = nil
        effortScore = nil
        autoRating = nil
    }

    static func visible(_ workouts: [Self], at date: Date) -> [Self] {
        var seen: Set<UUID> = []
        return workouts.filter {
            !$0.fromHearthFit && $0.startedAt <= $0.endedAt && $0.endedAt <= date
                && $0.duration.isFinite && $0.duration > 0 && seen.insert($0.id).inserted
        }.sorted { $0.startedAt > $1.startedAt }
    }
}

enum HealthScope { case read, metrics }

/// HealthKit reports whether a request would show a sheet. It deliberately
/// doesn't reveal whether someone granted or declined a read permission.
enum WorkoutReadPrompt { case needed, unnecessary, unknown }

@MainActor
protocol WorkoutHealthClient: AnyObject {
    var available: Bool { get }
    var earliestReadDate: Date? { get }
    func workoutReadPrompt() async -> WorkoutReadPrompt
    func authorize(includeMetrics: Bool) async throws
    func workouts(includeMetrics: Bool) async throws -> [HealthWorkout]
    func cardioDetailSamples(for workout: HealthWorkout, includeMetrics: Bool) async throws -> CardioWorkoutSamples
}

extension WorkoutHealthClient {
    var earliestReadDate: Date? { nil }
    func workoutReadPrompt() async -> WorkoutReadPrompt { .unknown }
    func cardioDetailSamples(for workout: HealthWorkout, includeMetrics: Bool) async throws -> CardioWorkoutSamples {
        CardioWorkoutSamples()
    }
}

@MainActor @Observable
final class HealthSync {
    private let client: (any WorkoutHealthClient)?
    private(set) var workouts: [HealthWorkout] = []
    private(set) var lastRead: Date?
    private(set) var earliestReadDate: Date?
    private(set) var readPrompt: WorkoutReadPrompt?
    private(set) var readingIssue: String?
    private(set) var metricsIssue: String?
    private(set) var reviewIssue: String?
    private(set) var busy = false
    private var refreshRequested = false
    private var generation = 0

    init(client: (any WorkoutHealthClient)?) { self.client = client }
    var available: Bool { client?.available == true }

    /// Before opt-in, only check whether iOS would need to ask. Returning
    /// lifters who already enabled import get a fresh read of the visible data.
    func checkSetupAccess(in store: WorkoutStore) async {
        guard !store.loadFailed, let client, client.available else { return }
        if store.log.health?.importWorkouts == true {
            if !busy { await refresh(in: store) }
            return
        }
        guard !busy else { return }
        let run = generation
        busy = true
        let prompt = await client.workoutReadPrompt()
        busy = false
        guard run == generation, store.log.health?.importWorkouts != true else { return }
        readPrompt = prompt
    }

    func set(_ scope: HealthScope, enabled: Bool, in store: WorkoutStore) async {
        guard !store.loadFailed, !busy || !enabled else { return }
        guard scope == .read || store.log.health?.importWorkouts == true else { return }
        if enabled {
            guard let client, client.available else { return }
            let run = generation
            busy = true
            do {
                try await client.authorize(includeMetrics: scope == .metrics || store.log.health?.includeMetrics == true)
            } catch {
                busy = false
                guard run == generation else { return }
                if scope == .metrics {
                    metricsIssue = "Couldn’t request workout metrics. You can still read workouts."
                } else {
                    readingIssue = "Couldn’t request access. Try again on your iPhone."
                }
                return
            }
            busy = false
            guard run == generation else { return }
        }
        guard store.save({ log in
            var settings = log.health ?? HealthSettings()
            switch scope {
            case .read:
                settings.importWorkouts = enabled
                if !enabled { settings.includeMetrics = nil }
            case .metrics:
                settings.includeMetrics = enabled
            }
            log.health = settings
        }) else { return }
        if scope == .read { readingIssue = nil }
        metricsIssue = nil
        if enabled {
            await refresh(in: store)
        } else if scope == .read {
            invalidateForLogReplacement()
            store.replanForHealth()
        } else {
            generation += 1
            for index in workouts.indices { workouts[index].removeMetrics() }
        }
    }

    func setReminder(_ enabled: Bool, in store: WorkoutStore) {
        store.save { log in
            var settings = log.health ?? HealthSettings()
            settings.remindToTrack = enabled
            log.health = settings
        }
    }

    func setRecovery(_ enabled: Bool, in store: WorkoutStore) {
        if store.save({ $0.health?.useForRecovery = enabled }) {
            store.replanForHealth()
        }
    }

    func invalidateForLogReplacement() {
        generation += 1
        refreshRequested = false
        readPrompt = nil
        clearSnapshot()
    }

    private func clearSnapshot() {
        workouts = []
        lastRead = nil
        earliestReadDate = nil
        readingIssue = nil
        metricsIssue = nil
        reviewIssue = nil
    }

    @discardableResult
    func reviewWorkout(_ id: UUID, review: WorkoutReview?, in store: WorkoutStore) -> Bool {
        guard !store.loadFailed, store.log.health?.importWorkouts == true,
              let index = workouts.firstIndex(where: { $0.id == id }), review?.isValid != false else {
            return false
        }
        let namespace = store.log.health?.reviewStoreID ?? UUID()
        if store.log.health?.reviewStoreID == nil,
           !store.save({ $0.health?.reviewStoreID = namespace }) { return false }
        let file = ImportedReviews(logURL: store.logURL, namespace: namespace)
        let value = review?.isEmpty == true ? nil : review
        do {
            try file.save(value, for: id)
            workouts[index].review = value
            reviewIssue = nil
            store.replanForHealth()
            return true
        } catch {
            reviewIssue = "Couldn’t save your workout review. Unlock your iPhone and try again."
            return false
        }
    }

    @discardableResult
    func editWorkout(_ id: UUID, edits: ImportedWorkoutUserEdits?, in store: WorkoutStore) -> Bool {
        guard !store.loadFailed, store.log.health?.importWorkouts == true,
              let index = workouts.firstIndex(where: { $0.id == id }),
              edits?.isValid != false else {
            return false
        }
        let namespace = store.log.health?.reviewStoreID ?? UUID()
        if store.log.health?.reviewStoreID == nil,
           !store.save({ $0.health?.reviewStoreID = namespace }) { return false }
        let file = ImportedWorkoutEditsStore(logURL: store.logURL, namespace: namespace)
        let value = edits?.isEmpty == true ? nil : edits
        do {
            try file.save(value, for: id)
            if let value {
                workouts[index] = CardioWorkoutBackfill.applyUserEdits(value, to: workouts[index])
            }
            reviewIssue = nil
            store.replanForHealth()
            return true
        } catch {
            reviewIssue = "Couldn’t save your workout edits. Unlock your iPhone and try again."
            return false
        }
    }

    /// Seeds already-imported workouts (for example from a persisted snapshot or
    /// regression fixture) so the next `refresh(in:)` backfills them in place.
    func seedStoredWorkouts(_ stored: [HealthWorkout]) {
        workouts = stored
    }

    private func loadUserEdits(in store: WorkoutStore) -> (edits: [String: ImportedWorkoutUserEdits], file: ImportedWorkoutEditsStore?) {
        guard let namespace = store.log.health?.reviewStoreID else { return ([:], nil) }
        let file = ImportedWorkoutEditsStore(logURL: store.logURL, namespace: namespace)
        let loaded = (try? file.load()) ?? [:]
        return (loaded, file)
    }

    private func withReviews(_ snapshot: [HealthWorkout], in store: WorkoutStore, metrics: Bool) -> [HealthWorkout] {
        var result = snapshot
        for index in result.indices {
            result[index].review = nil
            if !metrics { result[index].removeMetrics() }
        }
        reviewIssue = nil
        guard let namespace = store.log.health?.reviewStoreID else { return result }
        let file = ImportedReviews(logURL: store.logURL, namespace: namespace)
        do {
            let reviews = try file.load()
            if !reviews.isEmpty {
                for index in result.indices {
                    result[index].review = reviews[file.key(for: result[index].id)]
                }
            }
        } catch {
            reviewIssue = "Couldn’t read your workout reviews. Unlock your iPhone and refresh."
        }
        let editsFile = ImportedWorkoutEditsStore(logURL: store.logURL, namespace: namespace)
        if let edits = try? editsFile.load(), !edits.isEmpty {
            for index in result.indices {
                if let workoutEdits = edits[editsFile.key(for: result[index].id)] {
                    result[index] = CardioWorkoutBackfill.applyUserEdits(workoutEdits, to: result[index])
                }
            }
        }
        return result
    }

    /// A foreground event, pull to refresh and just-finished session can
    /// overlap. Coalesce refreshes and discard results for an old log or scope.
    func refresh(in store: WorkoutStore) async {
        guard !store.loadFailed, store.log.health?.importWorkouts == true,
              let client, client.available else { return }
        guard !busy else { refreshRequested = true; return }
        busy = true
        defer { busy = false }
        repeat {
            let run = generation
            refreshRequested = false
            guard let settings = store.log.health, settings.importWorkouts else { return }
            let metrics = settings.includeMetrics == true
            let prompt = await client.workoutReadPrompt()
            guard run == generation, store.log.health?.importWorkouts == true else { continue }
            readPrompt = prompt
            if prompt == .needed {
                // A restored preference or reset permission isn't consent.
                clearSnapshot()
                store.replanForHealth()
                continue
            }
            do {
                let snapshot = try await client.workouts(includeMetrics: metrics)
                guard run == generation, store.log.health?.importWorkouts == true else { continue }
                let visible = HealthWorkout.visible(snapshot, at: .now)
                let previousByID = Dictionary(uniqueKeysWithValues: workouts.map { ($0.id, $0) })
                var merged = withReviews(visible, in: store, metrics: metrics)

                // Preserve already-computed HR zones across steady-state refreshes once migrated.
                if metrics {
                    for index in merged.indices {
                        if merged[index].heartRateZones == nil,
                           let priorZones = previousByID[merged[index].id]?.heartRateZones {
                            merged[index].heartRateZones = priorZones
                        }
                    }
                }

                // One-time automatic cardio backfill for already-imported workouts (#87 follow-up).
                let currentBackfillVersion = store.log.health?.cardioBackfillVersion ?? 0
                if currentBackfillVersion < CardioWorkoutBackfill.currentVersion {
                    let (editsMap, editsFile) = loadUserEdits(in: store)
                    var userEditsByID: [UUID: ImportedWorkoutUserEdits] = [:]
                    if let editsFile {
                        for workout in merged {
                            if let edit = editsMap[editsFile.key(for: workout.id)] {
                                userEditsByID[workout.id] = edit
                            }
                        }
                    }
                    let maxHR = ResolvedMaxHeartRate.resolve(
                        healthSettings: store.log.health,
                        strengthProfile: store.log.strengthProfile
                    )
                    let migration = await CardioWorkoutBackfill.migrateStoredWorkouts(
                        stored: merged,
                        currentVersion: currentBackfillVersion,
                        includeMetrics: metrics,
                        maxHeartRate: maxHR,
                        userEditsByID: userEditsByID,
                        samplesProvider: { workout in
                            try await client.cardioDetailSamples(for: workout, includeMetrics: metrics)
                        }
                    )
                    guard run == generation, store.log.health?.importWorkouts == true else { continue }
                    merged = migration.workouts
                    if migration.completedVersion > currentBackfillVersion {
                        _ = store.save { log in
                            var health = log.health ?? HealthSettings()
                            health.cardioBackfillVersion = migration.completedVersion
                            log.health = health
                        }
                    }
                }

                workouts = merged
                earliestReadDate = client.earliestReadDate
                lastRead = .now
                readingIssue = nil
                store.replanForHealth()
            } catch {
                guard run == generation, store.log.health?.importWorkouts == true else { continue }
                readingIssue = "Couldn’t refresh your workout history. Unlock your iPhone and try again."
                store.replanForHealth()
            }
        } while refreshRequested
    }
}
