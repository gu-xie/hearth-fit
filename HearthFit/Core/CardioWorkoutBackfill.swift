import CryptoKit
import Foundation

/// User-editable fields on an imported workout that a backfill or sync refresh
/// must never overwrite once changed by the user.
enum ImportedWorkoutEditableField: String, Codable, Hashable, CaseIterable, Sendable {
    case title
    case activity
    case rating
    case notes
    case calories
    case split
    case muscles
    case feelings
}

/// User-applied overrides on an imported workout, persisted independently of
/// HealthKit / Health Connect snapshots so backfill and subsequent syncs never
/// clobber manual edits.
struct ImportedWorkoutUserEdits: Codable, Equatable, Sendable {
    var decision: ImportDecision? = nil
    var editedFields: Set<ImportedWorkoutEditableField> = []
    var title: String?
    var activity: HealthWorkout.Activity?
    var kilocalories: Double?
    var caloriesKind: CaloriesKind?
    var caloriesLabel: String?
    var review: WorkoutReview?

    var isEmpty: Bool {
        decision == nil && editedFields.isEmpty
            && title == nil
            && activity == nil
            && kilocalories == nil
            && caloriesKind == nil
            && caloriesLabel == nil
            && (review?.isEmpty ?? true)
    }

    var effectiveEditedFields: Set<ImportedWorkoutEditableField> {
        var fields = editedFields
        if title != nil { fields.insert(.title) }
        if activity != nil { fields.insert(.activity) }
        if kilocalories != nil { fields.insert(.calories) }
        if let review {
            if review.effort != nil { fields.insert(.rating) }
            if !review.notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                fields.insert(.notes)
            }
            if review.split != nil { fields.insert(.split) }
            if !review.customMuscles.isEmpty { fields.insert(.muscles) }
            if !review.feelings.isEmpty { fields.insert(.feelings) }
        }
        return fields
    }

    var isValid: Bool {
        if let kilocalories, (!kilocalories.isFinite || kilocalories < 0) {
            return false
        }
        if let title, title.count > 200 {
            return false
        }
        return review?.isValid != false
    }
}

/// Protected, device-only, backup-excluded store for user edits on imported
/// workouts. Uses the same opaque SHA-256 namespace hashing as `ImportedReviews`
/// so no raw workout UUIDs or health measurements leak into backups.
struct ImportedWorkoutEditsStore {
    private let directory: URL
    private let namespace: UUID

    init(logURL: URL, namespace: UUID) {
        directory = logURL.appendingPathExtension("reviews")
        self.namespace = namespace
    }

    var url: URL { directory.appending(path: namespace.uuidString + ".edits.json") }

    func key(for id: UUID) -> String {
        Data(SHA256.hash(data: Data((namespace.uuidString + id.uuidString).utf8))).base64EncodedString()
    }

    func load() throws -> [String: ImportedWorkoutUserEdits] {
        do {
            let entries = try JSONDecoder().decode(
                [String: ImportedWorkoutUserEdits].self,
                from: Data(contentsOf: url)
            )
            guard entries.values.allSatisfy(\.isValid) else { throw TrainingError.incompatibleFile }
            return entries
        } catch CocoaError.fileReadNoSuchFile {
            return [:]
        }
    }

    func save(_ edits: ImportedWorkoutUserEdits?, for id: UUID) throws {
        var entries = try load()
        entries[key(for: id)] = edits?.isEmpty == true ? nil : edits
        var destination = directory
        try FileManager.default.createDirectory(at: destination, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try destination.setResourceValues(values)
#if os(iOS)
        let writeOptions: Data.WritingOptions = [.atomic, .completeFileProtection]
#else
        let writeOptions: Data.WritingOptions = [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
#endif
        try JSONEncoder().encode(entries).write(to: url, options: writeOptions)
    }
}

/// One-time, idempotent cardio workout backfill engine (#87 follow-up).
///
/// Recomputes calories (active vs total fallback), human-readable source name,
/// and heart-rate zones 1–5 for already-imported workouts on the next sync
/// without requiring manual re-import, while strictly preserving every field
/// edited by the user (title, type/activity, rating, notes, manually entered
/// calories, and review feedback).
enum CardioWorkoutBackfill {
    /// Monotonic version marker persisted on `HealthSettings.cardioBackfillVersion`.
    static let currentVersion = 1

    struct MigrationResult: Equatable, Sendable {
        let workouts: [HealthWorkout]
        let ran: Bool
        let updatedCount: Int
        let failedSampleCount: Int
        let completedVersion: Int
    }

    /// Applies user edits onto a workout, always taking precedence over imported
    /// or recomputed values for any edited field.
    static func applyUserEdits(
        _ edits: ImportedWorkoutUserEdits?,
        to workout: HealthWorkout
    ) -> HealthWorkout {
        guard let edits else { return workout }
        var result = workout
        let edited = edits.effectiveEditedFields
        if edited.contains(.title), let customTitle = edits.title {
            result.title = customTitle
        }
        if edited.contains(.activity), let customActivity = edits.activity {
            result.activity = customActivity
        }
        if edited.contains(.calories), let customCalories = edits.kilocalories {
            result.kilocalories = customCalories
            result.caloriesKind = edits.caloriesKind
            result.caloriesLabel = edits.caloriesLabel
        }
        if let editedReview = edits.review {
            result.review = mergeReview(existing: result.review, edits: editedReview, editedFields: edited)
        }
        return result
    }

    /// Pure, deterministic, idempotent recomputation of calories, source name,
    /// and HR zones for a single already-imported workout.
    static func backfillWorkout(
        stored: HealthWorkout,
        refreshed: HealthWorkout? = nil,
        samples: CardioWorkoutSamples = CardioWorkoutSamples(),
        userEdits: ImportedWorkoutUserEdits? = nil,
        editedFields: Set<ImportedWorkoutEditableField> = [],
        maxHeartRate: ResolvedMaxHeartRate = .resolve(),
        includeMetrics: Bool = true
    ) -> HealthWorkout {
        let protectedFields = editedFields.union(userEdits?.effectiveEditedFields ?? [])

        // Start from the stored workout so fields not explicitly recomputed remain intact.
        var result = stored

        // 1. Preserve user-edited title / activity, otherwise accept refreshed metadata if available.
        if protectedFields.contains(.title) {
            result.title = userEdits?.title ?? stored.title
        } else if let refreshedTitle = refreshed?.title, !refreshedTitle.isEmpty {
            result.title = refreshedTitle
        }

        if protectedFields.contains(.activity) {
            result.activity = userEdits?.activity ?? stored.activity
        } else if let refreshedActivity = refreshed?.activity {
            result.activity = refreshedActivity
        }

        // 2. Recompute human-readable source name while preserving rawSource identifier
        //    only when one was already recorded or when a raw package/bundle ID resolved
        //    to a cleaner human-readable display name.
        let rawSourceId = stored.rawSource
            ?? refreshed?.rawSource
            ?? stored.source
        let resolvedSource = WorkoutSourceName.resolve(
            identifier: rawSourceId,
            hkSourceName: samples.hkSourceName
                ?? (refreshed?.rawSource != nil ? refreshed?.source : nil)
                ?? (stored.rawSource != nil ? stored.source : nil),
            deviceName: samples.sourceDeviceName,
            deviceModel: samples.sourceDeviceModel,
            productType: samples.sourceProductType
        )
        result.source = resolvedSource
        if stored.rawSource != nil || refreshed?.rawSource != nil || resolvedSource != stored.source {
            result.rawSource = rawSourceId
        }

        // 3. Recompute metrics (calories + HR zones) only when metrics are enabled.
        if includeMetrics {
            let hasFreshEnergyData = !samples.activeEnergySamples.isEmpty
                || !samples.totalEnergySamples.isEmpty
                || !samples.basalEnergySamples.isEmpty
                || samples.activeCaloriesTotalKcal != nil
                || samples.totalCaloriesTotalKcal != nil
            let hasFreshHRData = !samples.heartRateSamples.isEmpty

            // Use the underlying (non-edited) activity if only user-edited title changed,
            // or the workout's effective activity for cardio detail calculation.
            var detailInput = result
            if let refreshed, !protectedFields.contains(.calories) {
                if detailInput.caloriesKind == nil, let kind = refreshed.caloriesKind {
                    detailInput.kilocalories = refreshed.kilocalories
                    detailInput.caloriesKind = kind
                    detailInput.caloriesLabel = refreshed.caloriesLabel
                }
            }

            let detail = CardioWorkoutDetailBuilder.build(
                workout: detailInput,
                samples: samples,
                options: CardioWorkoutDetailBuilder.Options(maxHeartRate: maxHeartRate)
            )

            // 3a. Recompute calories unless user manually entered/edited calories.
            if protectedFields.contains(.calories) {
                result.kilocalories = userEdits?.kilocalories ?? stored.kilocalories
                result.caloriesKind = userEdits?.caloriesKind ?? stored.caloriesKind
                result.caloriesLabel = userEdits?.caloriesLabel ?? stored.caloriesLabel
            } else if hasFreshEnergyData || refreshed?.caloriesKind != nil || stored.caloriesKind != nil {
                if let resolvedCalories = detail.summary.calories {
                    result.kilocalories = resolvedCalories.kilocalories
                    result.caloriesKind = resolvedCalories.kind
                    result.caloriesLabel = resolvedCalories.label
                } else if let refreshed, refreshed.kilocalories != nil {
                    result.kilocalories = refreshed.kilocalories
                    result.caloriesKind = refreshed.caloriesKind
                    result.caloriesLabel = refreshed.caloriesLabel
                }
            } else if let resolvedCalories = detail.summary.calories, resolvedCalories.kind == .activePartial {
                // Flag implausible stored active calories even when total samples are absent.
                result.kilocalories = resolvedCalories.kilocalories
                result.caloriesKind = resolvedCalories.kind
                result.caloriesLabel = resolvedCalories.label
            }

            // 3b. Recompute HR zones and summary HR when HR samples are available.
            if hasFreshHRData, let hr = detail.heartRate {
                if hr.hasZones {
                    result.heartRateZones = hr.zones
                }
                if let avg = hr.averageBpm {
                    result.averageHeartRate = avg
                }
                if hr.peakBpm.isFinite, hr.peakBpm > 0 {
                    result.maximumHeartRate = hr.peakBpm
                }
            }
        } else {
            if !protectedFields.contains(.calories) {
                result.removeMetrics()
            } else {
                result.averageHeartRate = nil
                result.maximumHeartRate = nil
                result.effortScore = nil
                result.heartRateZones = nil
            }
        }

        // 4. Always preserve user review (rating, notes, split, custom muscles, feelings).
        if let editedReview = userEdits?.review {
            result.review = mergeReview(
                existing: stored.review,
                edits: editedReview,
                editedFields: protectedFields
            )
        } else {
            result.review = stored.review
        }

        return result
    }

    /// Runs the one-time migration across stored imported workouts.
    ///
    /// Strictly idempotent: if `currentVersion >= Self.currentVersion`, returns
    /// immediately with `ran == false` and makes zero sample-provider calls.
    static func migrateStoredWorkouts(
        isolation: isolated (any Actor)? = #isolation,
        stored: [HealthWorkout],
        currentVersion: Int,
        includeMetrics: Bool,
        maxHeartRate: ResolvedMaxHeartRate = .resolve(),
        refreshedByID: [UUID: HealthWorkout] = [:],
        userEditsByID: [UUID: ImportedWorkoutUserEdits] = [:],
        editedFieldsByID: [UUID: Set<ImportedWorkoutEditableField>] = [:],
        samplesProvider: (HealthWorkout) async throws -> CardioWorkoutSamples
    ) async -> MigrationResult {
        if currentVersion >= Self.currentVersion {
            return MigrationResult(
                workouts: stored,
                ran: false,
                updatedCount: 0,
                failedSampleCount: 0,
                completedVersion: currentVersion
            )
        }

        var output: [HealthWorkout] = []
        output.reserveCapacity(stored.count)
        var updatedCount = 0
        var failedSampleCount = 0

        for workout in stored {
            var samples = CardioWorkoutSamples()
            if includeMetrics {
                do {
                    samples = try await samplesProvider(workout)
                } catch {
                    failedSampleCount += 1
                }
            }
            let migrated = backfillWorkout(
                stored: workout,
                refreshed: refreshedByID[workout.id],
                samples: samples,
                userEdits: userEditsByID[workout.id],
                editedFields: editedFieldsByID[workout.id] ?? [],
                maxHeartRate: maxHeartRate,
                includeMetrics: includeMetrics
            )
            if migrated != workout {
                updatedCount += 1
            }
            output.append(migrated)
        }

        // Only advance the one-time version marker when metrics backfill ran without
        // sample fetch failures so interrupted migrations retry cleanly on the next sync.
        let completedVersion = (includeMetrics && failedSampleCount == 0)
            ? Self.currentVersion
            : currentVersion

        return MigrationResult(
            workouts: output,
            ran: true,
            updatedCount: updatedCount,
            failedSampleCount: failedSampleCount,
            completedVersion: completedVersion
        )
    }

    private static func mergeReview(
        existing: WorkoutReview?,
        edits: WorkoutReview,
        editedFields: Set<ImportedWorkoutEditableField>
    ) -> WorkoutReview {
        var merged = existing ?? WorkoutReview()
        if editedFields.contains(.split) || edits.split != nil {
            merged.split = edits.split
            if edits.split != nil {
                merged.customMuscles = []
            }
        }
        if editedFields.contains(.muscles) || !edits.customMuscles.isEmpty {
            merged.customMuscles = edits.customMuscles
            if !edits.customMuscles.isEmpty {
                merged.split = nil
            }
        }
        if editedFields.contains(.rating) || edits.effort != nil {
            merged.effort = edits.effort
        }
        if editedFields.contains(.feelings) || !edits.feelings.isEmpty {
            merged.feelings = edits.feelings
        }
        if editedFields.contains(.notes)
            || !edits.notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            merged.notes = edits.notes
        }
        return merged
    }
}
