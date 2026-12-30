package app.hearthfit.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * What the lifter remembers, kept separate from measured sets or Health metrics.
 */
@Serializable
data class WorkoutReview(
    val split: Split? = null,
    val customMuscles: Set<Muscle> = emptySet(),
    val effort: Int? = null,
    @Serializable(with = SwiftMapSerializer::class)
    val feelings: Map<Muscle, Feeling> = emptyMap(),
    val notes: String = "",
) {
    @Serializable
    enum class Feeling(val rawValue: String) {
        @SerialName("Fine")
        fine("Fine"),

        @SerialName("Sore")
        sore("Sore"),
    }

    val isValid: Boolean
        get() = (split == null || (split.method != null && customMuscles.isEmpty())) &&
            (effort == null || effort in 1..10) &&
            notes.graphemeCount() <= noteLimit

    val isEmpty: Boolean
        get() = split == null &&
            customMuscles.isEmpty() &&
            effort == null &&
            feelings.isEmpty() &&
            notes.trim { it.isWhitespace() || it == '\u00A0' || it == '\u0085' }.isEmpty()

    val muscles: List<Muscle>
        get() = Muscle.entries.filter { muscle ->
            split?.groups?.contains(muscle.group) ?: customMuscles.contains(muscle)
        }

    val focusTitle: String?
        get() = when {
            split != null -> split.rawValue
            customMuscles.isEmpty() -> null
            else -> muscles.joinToString(", ") { it.rawValue }
        }

    fun matches(term: String): Boolean {
        if (term.isEmpty()) return false
        if (notes.contains(term, ignoreCase = true) ||
            focusTitle?.contains(term, ignoreCase = true) == true
        ) {
            return true
        }
        return muscles.any { it.rawValue.contains(term, ignoreCase = true) } ||
            feelings.any { (muscle, feeling) ->
                "${muscle.rawValue} ${feeling.rawValue}".contains(term, ignoreCase = true)
            }
    }

    /**
     * A neutral rating of five leaves the estimate alone. Do not infer a
     * personal effort rating from a watch score or heart rate.
     */
    val effortFactor: Double
        get() = 1.0 + ((effort ?: 5) - 5).toDouble() * 0.08

    /**
     * Apply feedback to this workout only. Other sessions keep contributing.
     */
    fun applyFeelings(points: MutableMap<Muscle, Double>, remaining: Double) {
        if (remaining <= 0.0) return
        for ((muscle, feeling) in feelings) {
            when (feeling) {
                Feeling.fine -> points[muscle] = 0.0
                Feeling.sore -> points[muscle] = max(points[muscle] ?: 0.0, 40.0 * remaining)
            }
        }
    }

    companion object {
        const val noteLimit: Int = 500
        const val window: Double = 48.0 * 3600.0

        fun remaining(since: Instant, at: Instant): Double {
            val age = diffSeconds(at, since)
            return if (age >= 0.0) max(0.0, 1.0 - age / window) else 0.0
        }

        fun prefill(session: TrainingSession): WorkoutReview {
            val logged = if (session.workingSets.isEmpty()) session.completed else session.workingSets
            val nonCoreGroups = logged
                .map { it.exercise }
                .filter { !it.isCore }
                .map { it.muscle.group }
                .toSet()
            val loggedMuscles = logged.map { it.exercise.muscle }.toSet()
            val reviewSplits = setOf(
                Split.push,
                Split.pull,
                Split.legs,
                Split.upper,
                Split.lower,
                Split.full,
            )

            var split: Split? = null
            var customMuscles: Set<Muscle> = emptySet()

            if (loggedMuscles == setOf(Muscle.core)) {
                customMuscles = setOf(Muscle.core)
            } else if (reviewSplits.contains(session.plan.split) &&
                session.plan.split.groups.toSet().containsAll(nonCoreGroups)
            ) {
                split = session.plan.split
            } else {
                when (nonCoreGroups) {
                    setOf(TrainingGroup.push) -> split = Split.push
                    setOf(TrainingGroup.pull) -> split = Split.pull
                    setOf(TrainingGroup.legs) -> split = Split.legs
                    setOf(TrainingGroup.push, TrainingGroup.pull) -> split = Split.upper
                    setOf(TrainingGroup.push, TrainingGroup.pull, TrainingGroup.legs) -> split = Split.full
                    else -> customMuscles = loggedMuscles
                }
            }

            val rirs = session.workingSets.mapNotNull { it.repsInReserve }
            val effort = if (rirs.isNotEmpty()) {
                val avgRPE = rirs.sumOf { 10 - it }.toDouble() / rirs.size.toDouble()
                min(10, max(1, roundHalfAwayFromZero(avgRPE)))
            } else {
                null
            }

            return WorkoutReview(
                split = split,
                customMuscles = customMuscles,
                effort = effort,
            )
        }
    }
}

/**
 * Imported workout reviews live in a protected device-only directory alongside
 * the log. A new log or restore uses a fresh namespace. The file contains only
 * user input and opaque lookup keys, never workout IDs, dates or telemetry.
 */
class ImportedReviews(
    logFile: File,
    private val namespace: UUID,
) {
    private val directory: File = File("${logFile.path}.reviews")

    val file: File
        get() = File(directory, "${namespace.toString().uppercase()}.json")

    val url: File
        get() = file

    fun key(id: UUID): String {
        val raw = (namespace.toString().uppercase() + id.toString().uppercase())
            .toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        return Base64.getEncoder().encodeToString(digest)
    }

    fun load(): Map<String, WorkoutReview> {
        val target = file
        if (!target.exists()) return emptyMap()
        val text = target.readText(Charsets.UTF_8)
        val entries = HearthJson.decodeFromString<Map<String, WorkoutReview>>(text)
        if (!entries.values.all { it.isValid }) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        return entries
    }

    fun save(review: WorkoutReview?, id: UUID) {
        // Refuse to replace an unreadable collection, including while locked.
        val entries = load().toMutableMap()
        val lookupKey = key(id)
        if (review != null) {
            entries[lookupKey] = review
        } else {
            entries.remove(lookupKey)
        }
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not create reviews directory: ${directory.path}")
        }
        restrictPrivateDirectory(directory)

        val payload = HearthJson.encodeToString(entries).toByteArray(Charsets.UTF_8)
        val target = file
        val temp = File(directory, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            temp.writeBytes(payload)
            restrictPrivateFile(temp)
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
            restrictPrivateFile(target)
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    companion object {
        fun erase(logFile: File) {
            val directory = File("${logFile.path}.reviews")
            if (!directory.exists()) return
            if (!directory.deleteRecursively()) {
                throw IOException("Could not erase reviews directory: ${directory.path}")
            }
        }
    }
}

private fun diffSeconds(later: Instant, earlier: Instant): Double =
    (later.epochSecond.toDouble() - earlier.epochSecond.toDouble()) +
        (later.nano - earlier.nano).toDouble() / 1_000_000_000.0

private fun roundHalfAwayFromZero(value: Double): Int =
    if (value >= 0.0) floor(value + 0.5).toInt() else ceil(value - 0.5).toInt()

private fun restrictPrivateDirectory(dir: File) {
    dir.setReadable(false, false)
    dir.setReadable(true, true)
    dir.setWritable(false, false)
    dir.setWritable(true, true)
    dir.setExecutable(false, false)
    dir.setExecutable(true, true)
}

private fun restrictPrivateFile(file: File) {
    file.setReadable(false, false)
    file.setReadable(true, true)
    file.setWritable(false, false)
    file.setWritable(true, true)
}
