package app.hearthfit.core

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

object CSVExporter {
    const val header: String = "date,exercise,set_type,weight,unit,reps,effort"

    fun export(log: TrainingLog): String {
        data class Row(
            val loggedAt: Instant,
            val startedAt: Instant,
            val completedIndex: Int,
            val line: String
        )

        val rows = mutableListOf<Row>()
        val sessions = if (log.active != null) log.history + log.active else log.history
        for (session in sessions) {
            val unit = session.plan.gym.unit.rawValue
            for ((completedIndex, entry) in session.completed.withIndex()) {
                val fields = listOf(
                    DateTimeFormatter.ISO_INSTANT.format(entry.loggedAt.truncatedTo(ChronoUnit.SECONDS)),
                    entry.exercise.title,
                    if (entry.actual.isWarmup) "warmup" else "working",
                    entry.actual.load.formatLoadLabel(),
                    unit,
                    entry.actual.reps.toString(),
                    entry.repsInReserve?.toString() ?: ""
                )
                rows.add(
                    Row(
                        loggedAt = entry.loggedAt,
                        startedAt = session.startedAt,
                        completedIndex = completedIndex,
                        line = fields.joinToString(",") { escape(it) }
                    )
                )
            }
        }

        rows.sortWith(
            compareBy<Row> { it.loggedAt }
                .thenBy { it.startedAt }
                .thenBy { it.completedIndex }
        )

        return (listOf(header) + rows.map { it.line }).joinToString("\r\n") + "\r\n"
    }

    fun escape(field: String): String {
        val needsQuoting = field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuoting) return field
        return "\"" + field.replace("\"", "\"\"") + "\""
    }
}

data class LogImportPreview(
    val log: TrainingLog,
    val gymCount: Int,
    val workoutCount: Int,
    val setCount: Int,
    val routineCount: Int,
    val preferenceCount: Int,
    val hasStrengthProfile: Boolean,
    val hasActiveWorkout: Boolean
) {
    companion object {
        const val maxImportBytes: Int = 25 * 1024 * 1024

        fun inspect(data: ByteArray, now: Instant = Instant.now()): LogImportPreview {
            if (data.size > maxImportBytes) {
                throw TrainingException(TrainingError.incompatibleFile)
            }
            val log = try {
                LocalLog.decode(data)
            } catch (_: Throwable) {
                throw TrainingException(TrainingError.incompatibleFile)
            }
            val maxAllowed = now.plusSeconds(300)
            val active = log.active
            if (active != null) {
                if (active.startedAt.isAfter(maxAllowed) ||
                    active.completed.any { it.loggedAt.isAfter(maxAllowed) }
                ) {
                    throw TrainingException(TrainingError.incompatibleFile)
                }
            }
            val overrides = log.recoveryOverrides
            if (overrides != null) {
                if (overrides.values.any { it.setAt.isAfter(maxAllowed) }) {
                    throw TrainingException(TrainingError.incompatibleFile)
                }
            }
            val notedExercises = log.preferenceNotes?.keys ?: emptySet()
            val ratedExercises = log.preferences.filterValues { it != Preference.neutral }.keys
            val preferenceCount = (ratedExercises + notedExercises).size
            val historySets = log.history.sumOf { it.completed.size }
            val activeSets = log.active?.completed?.size ?: 0
            return LogImportPreview(
                log = log,
                gymCount = log.gyms.size,
                workoutCount = log.history.size,
                setCount = historySets + activeSets,
                routineCount = log.savedRoutines.size,
                preferenceCount = preferenceCount,
                hasStrengthProfile = log.strengthProfile != null,
                hasActiveWorkout = log.active != null
            )
        }
    }
}
