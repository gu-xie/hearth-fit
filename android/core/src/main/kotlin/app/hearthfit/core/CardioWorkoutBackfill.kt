package app.hearthfit.core

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * User-editable fields on an imported workout that a backfill or sync refresh
 * must never overwrite once changed by the user.
 */
@Serializable
enum class ImportedWorkoutEditableField {
    title,
    activity,
    rating,
    notes,
    calories,
    split,
    muscles,
    feelings,
}

/**
 * User-applied overrides on an imported workout, persisted independently of
 * Health Connect / Apple Health snapshots so backfill and subsequent syncs never
 * clobber manual edits.
 */
@Serializable
data class ImportedWorkoutUserEdits(
    val editedFields: Set<ImportedWorkoutEditableField> = emptySet(),
    val title: String? = null,
    val activity: HealthWorkout.Activity? = null,
    val kilocalories: Double? = null,
    val caloriesKind: CaloriesKind? = null,
    val caloriesLabel: String? = null,
    val review: WorkoutReview? = null,
    val decision: ImportDecision? = null,
) {
    val isEmpty: Boolean
        get() = decision == null && editedFields.isEmpty() &&
            title == null &&
            activity == null &&
            kilocalories == null &&
            caloriesKind == null &&
            caloriesLabel == null &&
            (review == null || review.isEmpty)

    val effectiveEditedFields: Set<ImportedWorkoutEditableField>
        get() = buildSet {
            addAll(editedFields)
            if (title != null) add(ImportedWorkoutEditableField.title)
            if (activity != null) add(ImportedWorkoutEditableField.activity)
            if (kilocalories != null) add(ImportedWorkoutEditableField.calories)
            if (review != null) {
                if (review.effort != null) add(ImportedWorkoutEditableField.rating)
                if (review.notes.trim().isNotEmpty()) add(ImportedWorkoutEditableField.notes)
                if (review.split != null) add(ImportedWorkoutEditableField.split)
                if (review.customMuscles.isNotEmpty()) add(ImportedWorkoutEditableField.muscles)
                if (review.feelings.isNotEmpty()) add(ImportedWorkoutEditableField.feelings)
            }
        }

    val isValid: Boolean
        get() {
            if (kilocalories != null && (!kilocalories.isFiniteDouble() || kilocalories < 0.0)) {
                return false
            }
            if (title != null && title.length > 200) {
                return false
            }
            return review == null || review.isValid
        }
}

/**
 * Protected, device-only, backup-excluded store for user edits on imported
 * workouts. Uses the same opaque SHA-256 namespace hashing as [ImportedReviews]
 * so no raw workout UUIDs or health measurements leak into backups.
 */
class ImportedWorkoutEditsStore(
    logFile: File,
    private val namespace: UUID,
) {
    private val directory: File = File("${logFile.path}.reviews")

    val file: File
        get() = File(directory, "${namespace.toString().uppercase()}.edits.json")

    fun key(id: UUID): String {
        val raw = (namespace.toString().uppercase() + id.toString().uppercase())
            .toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        return Base64.getEncoder().encodeToString(digest)
    }

    fun load(): Map<String, ImportedWorkoutUserEdits> {
        val target = file
        if (!target.exists()) return emptyMap()
        val text = target.readText(Charsets.UTF_8)
        val entries = HearthJson.decodeFromString<Map<String, ImportedWorkoutUserEdits>>(text)
        if (!entries.values.all { it.isValid }) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        return entries
    }

    fun save(edits: ImportedWorkoutUserEdits?, id: UUID) {
        val entries = load().toMutableMap()
        val lookupKey = key(id)
        if (edits != null && !edits.isEmpty) {
            entries[lookupKey] = edits
        } else {
            entries.remove(lookupKey)
        }
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create reviews directory: ${directory.path}")
        }
        directory.setReadable(false, false)
        directory.setReadable(true, true)
        directory.setWritable(false, false)
        directory.setWritable(true, true)
        directory.setExecutable(false, false)
        directory.setExecutable(true, true)

        val payload = HearthJson.encodeToString(entries).toByteArray(Charsets.UTF_8)
        val target = file
        val temp = File(directory, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            temp.writeBytes(payload)
            temp.setReadable(false, false)
            temp.setReadable(true, true)
            temp.setWritable(false, false)
            temp.setWritable(true, true)
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            target.setReadable(false, false)
            target.setReadable(true, true)
            target.setWritable(false, false)
            target.setWritable(true, true)
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }
}

/**
 * One-time, idempotent cardio workout backfill engine (#87 follow-up).
 *
 * Recomputes calories (active vs total fallback), human-readable source name,
 * and heart-rate zones 1–5 for already-imported workouts on the next sync
 * without requiring manual re-import, while strictly preserving every field
 * edited by the user (title, type/activity, rating, notes, manually entered
 * calories, and review feedback).
 */
object CardioWorkoutBackfill {
    /** Monotonic version marker persisted on [HealthSettings.cardioBackfillVersion]. */
    const val CURRENT_VERSION: Int = 1

    data class MigrationResult(
        val workouts: List<HealthWorkout>,
        val ran: Boolean,
        val updatedCount: Int,
        val failedSampleCount: Int,
        val completedVersion: Int,
    )

    /**
     * Applies user edits onto a workout, always taking precedence over imported
     * or recomputed values for any edited field.
     */
    fun applyUserEdits(
        edits: ImportedWorkoutUserEdits?,
        workout: HealthWorkout,
    ): HealthWorkout {
        if (edits == null) return workout
        val edited = edits.effectiveEditedFields
        var result = workout
        if (ImportedWorkoutEditableField.title in edited && edits.title != null) {
            result = result.copy(title = edits.title)
        }
        if (ImportedWorkoutEditableField.activity in edited && edits.activity != null) {
            result = result.copy(activity = edits.activity)
        }
        if (ImportedWorkoutEditableField.calories in edited && edits.kilocalories != null) {
            result = result.copy(
                kilocalories = edits.kilocalories,
                caloriesKind = edits.caloriesKind,
                caloriesLabel = edits.caloriesLabel,
            )
        }
        if (edits.review != null) {
            result = result.copy(
                review = mergeReview(
                    existing = result.review,
                    edits = edits.review,
                    editedFields = edited,
                ),
            )
        }
        return result
    }

    /**
     * Pure, deterministic, idempotent recomputation of calories, source name,
     * and HR zones for a single already-imported workout.
     */
    fun backfillWorkout(
        stored: HealthWorkout,
        refreshed: HealthWorkout? = null,
        samples: CardioWorkoutSamples = CardioWorkoutSamples(),
        userEdits: ImportedWorkoutUserEdits? = null,
        editedFields: Set<ImportedWorkoutEditableField> = emptySet(),
        maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
        includeMetrics: Boolean = true,
    ): HealthWorkout {
        val protectedFields = editedFields + (userEdits?.effectiveEditedFields ?: emptySet())

        // 1. Preserve user-edited title / activity, otherwise accept refreshed metadata if available.
        val nextTitle = if (ImportedWorkoutEditableField.title in protectedFields) {
            userEdits?.title ?: stored.title
        } else {
            refreshed?.title?.takeIf { it.isNotEmpty() } ?: stored.title
        }

        val nextActivity = if (ImportedWorkoutEditableField.activity in protectedFields) {
            userEdits?.activity ?: stored.activity
        } else {
            refreshed?.activity ?: stored.activity
        }

        // 2. Recompute human-readable source name while preserving rawSource identifier
        //    only when one was already recorded or when a raw package/bundle ID resolved
        //    to a cleaner human-readable display name.
        val rawSourceId = stored.rawSource ?: refreshed?.rawSource ?: stored.source
        val resolvedSource = WorkoutSourceName.resolve(
            identifier = rawSourceId,
            hkSourceName = samples.hkSourceName
                ?: (if (refreshed?.rawSource != null) refreshed.source else null)
                ?: (if (stored.rawSource != null) stored.source else null),
            deviceName = samples.sourceDeviceName,
            deviceModel = samples.sourceDeviceModel,
            productType = samples.sourceProductType,
        )
        val nextRawSource = if (
            stored.rawSource != null ||
            refreshed?.rawSource != null ||
            resolvedSource != stored.source
        ) {
            rawSourceId
        } else {
            stored.rawSource
        }

        var result = stored.copy(
            title = nextTitle,
            activity = nextActivity,
            source = resolvedSource,
            rawSource = nextRawSource,
        )

        // 3. Recompute metrics (calories + HR zones) only when metrics are enabled.
        if (includeMetrics) {
            val hasFreshEnergyData = samples.activeEnergySamples.isNotEmpty() ||
                samples.totalEnergySamples.isNotEmpty() ||
                samples.basalEnergySamples.isNotEmpty() ||
                samples.activeCaloriesTotalKcal != null ||
                samples.totalCaloriesTotalKcal != null
            val hasFreshHrData = samples.heartRateSamples.isNotEmpty()

            var detailInput = result
            if (refreshed != null && ImportedWorkoutEditableField.calories !in protectedFields) {
                if (detailInput.caloriesKind == null && refreshed.caloriesKind != null) {
                    detailInput = detailInput.copy(
                        kilocalories = refreshed.kilocalories,
                        caloriesKind = refreshed.caloriesKind,
                        caloriesLabel = refreshed.caloriesLabel,
                    )
                }
            }

            val detail = CardioWorkoutDetailBuilder.build(
                workout = detailInput,
                samples = samples,
                options = CardioWorkoutDetailBuilder.Options(maxHeartRate = maxHeartRate),
            )

            // 3a. Recompute calories unless user manually entered/edited calories.
            if (ImportedWorkoutEditableField.calories in protectedFields) {
                result = result.copy(
                    kilocalories = userEdits?.kilocalories ?: stored.kilocalories,
                    caloriesKind = userEdits?.caloriesKind ?: stored.caloriesKind,
                    caloriesLabel = userEdits?.caloriesLabel ?: stored.caloriesLabel,
                )
            } else if (hasFreshEnergyData || refreshed?.caloriesKind != null || stored.caloriesKind != null) {
                val resolvedCalories = detail.summary.calories
                if (resolvedCalories != null) {
                    result = result.copy(
                        kilocalories = resolvedCalories.kilocalories,
                        caloriesKind = resolvedCalories.kind,
                        caloriesLabel = resolvedCalories.label,
                    )
                } else if (refreshed?.kilocalories != null) {
                    result = result.copy(
                        kilocalories = refreshed.kilocalories,
                        caloriesKind = refreshed.caloriesKind,
                        caloriesLabel = refreshed.caloriesLabel,
                    )
                }
            } else {
                val resolvedCalories = detail.summary.calories
                if (resolvedCalories != null && resolvedCalories.kind == CaloriesKind.activePartial) {
                    result = result.copy(
                        kilocalories = resolvedCalories.kilocalories,
                        caloriesKind = resolvedCalories.kind,
                        caloriesLabel = resolvedCalories.label,
                    )
                }
            }

            // 3b. Recompute HR zones and summary HR when HR samples are available.
            val hr = detail.heartRate
            if (hasFreshHrData && hr != null) {
                result = result.copy(
                    heartRateZones = if (hr.hasZones) hr.zones else result.heartRateZones,
                    averageHeartRate = hr.averageBpm ?: result.averageHeartRate,
                    maximumHeartRate = if (hr.peakBpm.isFiniteDouble() && hr.peakBpm > 0.0) {
                        hr.peakBpm
                    } else {
                        result.maximumHeartRate
                    },
                )
            }
        } else {
            result = if (ImportedWorkoutEditableField.calories !in protectedFields) {
                result.removingMetrics()
            } else {
                result.copy(
                    averageHeartRate = null,
                    maximumHeartRate = null,
                    heartRateZones = null,
                    effortScore = null,
                )
            }
        }

        // 4. Always preserve user review (rating, notes, split, custom muscles, feelings).
        val nextReview = if (userEdits?.review != null) {
            mergeReview(
                existing = stored.review,
                edits = userEdits.review,
                editedFields = protectedFields,
            )
        } else {
            stored.review
        }
        return result.copy(review = nextReview)
    }

    /**
     * Runs the one-time migration across stored imported workouts.
     *
     * Strictly idempotent: if `currentVersion >= CURRENT_VERSION`, returns
     * immediately with `ran == false` and makes zero [samplesProvider] calls.
     */
    suspend fun migrateStoredWorkouts(
        stored: List<HealthWorkout>,
        currentVersion: Int,
        includeMetrics: Boolean,
        maxHeartRate: ResolvedMaxHeartRate = ResolvedMaxHeartRate.resolve(),
        refreshedByID: Map<UUID, HealthWorkout> = emptyMap(),
        userEditsByID: Map<UUID, ImportedWorkoutUserEdits> = emptyMap(),
        editedFieldsByID: Map<UUID, Set<ImportedWorkoutEditableField>> = emptyMap(),
        samplesProvider: suspend (HealthWorkout) -> CardioWorkoutSamples,
    ): MigrationResult {
        if (currentVersion >= CURRENT_VERSION) {
            return MigrationResult(
                workouts = stored,
                ran = false,
                updatedCount = 0,
                failedSampleCount = 0,
                completedVersion = currentVersion,
            )
        }

        val output = ArrayList<HealthWorkout>(stored.size)
        var updatedCount = 0
        var failedSampleCount = 0

        for (workout in stored) {
            var samples = CardioWorkoutSamples()
            if (includeMetrics) {
                try {
                    samples = samplesProvider(workout)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    failedSampleCount += 1
                }
            }
            val migrated = backfillWorkout(
                stored = workout,
                refreshed = refreshedByID[workout.id],
                samples = samples,
                userEdits = userEditsByID[workout.id],
                editedFields = editedFieldsByID[workout.id] ?: emptySet(),
                maxHeartRate = maxHeartRate,
                includeMetrics = includeMetrics,
            )
            if (migrated != workout) {
                updatedCount += 1
            }
            output.add(migrated)
        }

        val completedVersion = if (includeMetrics && failedSampleCount == 0) {
            CURRENT_VERSION
        } else {
            currentVersion
        }

        return MigrationResult(
            workouts = output,
            ran = true,
            updatedCount = updatedCount,
            failedSampleCount = failedSampleCount,
            completedVersion = completedVersion,
        )
    }

    private fun mergeReview(
        existing: WorkoutReview?,
        edits: WorkoutReview,
        editedFields: Set<ImportedWorkoutEditableField>,
    ): WorkoutReview {
        var split = existing?.split
        var customMuscles = existing?.customMuscles ?: emptySet()
        var effort = existing?.effort
        var feelings = existing?.feelings ?: emptyMap()
        var notes = existing?.notes ?: ""

        if (ImportedWorkoutEditableField.split in editedFields || edits.split != null) {
            split = edits.split
            if (edits.split != null) {
                customMuscles = emptySet()
            }
        }
        if (ImportedWorkoutEditableField.muscles in editedFields || edits.customMuscles.isNotEmpty()) {
            customMuscles = edits.customMuscles
            if (edits.customMuscles.isNotEmpty()) {
                split = null
            }
        }
        if (ImportedWorkoutEditableField.rating in editedFields || edits.effort != null) {
            effort = edits.effort
        }
        if (ImportedWorkoutEditableField.feelings in editedFields || edits.feelings.isNotEmpty()) {
            feelings = edits.feelings
        }
        if (ImportedWorkoutEditableField.notes in editedFields || edits.notes.trim().isNotEmpty()) {
            notes = edits.notes
        }
        return WorkoutReview(
            split = split,
            customMuscles = customMuscles,
            effort = effort,
            feelings = feelings,
            notes = notes,
        )
    }
}
