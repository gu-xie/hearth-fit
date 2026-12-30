package app.hearthfit.core

import java.time.Instant
import java.util.UUID
import kotlin.math.max

/**
 * Keep external fitness telemetry alongside the local lifts when the two records
 * clearly describe one workout. Never mutate a session or invent logged sets.
 */
data class HealthMatches(
    val linked: Map<UUID, HealthWorkout>,
    val standalone: List<HealthWorkout>,
) {
    private constructor(result: Pair<Map<UUID, HealthWorkout>, List<HealthWorkout>>) : this(
        linked = result.first,
        standalone = result.second,
    )

    constructor(
        sessions: List<TrainingSession>,
        imports: List<HealthWorkout>,
    ) : this(compute(sessions, imports))

    companion object {
        private fun compute(
            sessions: List<TrainingSession>,
            imports: List<HealthWorkout>,
        ): Pair<Map<UUID, HealthWorkout>, List<HealthWorkout>> {
            if (sessions.isEmpty() || imports.isEmpty()) {
                return emptyMap<UUID, HealthWorkout>() to imports
            }
            val sortedSessions = sessions
                .filter { it.completed.isNotEmpty() && sessionElapsedSeconds(it) > 0.0 }
                .sortedBy { it.startedAt }
            val strength = imports
                .filter {
                    (it.activity == HealthWorkout.Activity.strength ||
                        it.activity == HealthWorkout.Activity.core) &&
                        it.endedAt.isAfter(it.startedAt)
                }
                .sortedBy { it.startedAt }

            val candidates = LinkedHashMap<UUID, MutableList<HealthWorkout>>()
            val counts = HashMap<UUID, Int>()
            var first = 0

            for (workout in strength) {
                while (first < sortedSessions.size) {
                    val end = sortedSessions[first].finishedAt
                    if (end != null && !end.isAfter(workout.startedAt)) {
                        first += 1
                    } else {
                        break
                    }
                }
                for (index in first until sortedSessions.size) {
                    val local = sortedSessions[index]
                    if (!local.startedAt.isBefore(workout.endedAt)) break
                    val end = local.finishedAt ?: continue
                    val overlapEnd = if (end.isBefore(workout.endedAt)) end else workout.endedAt
                    val overlapStart = if (local.startedAt.isAfter(workout.startedAt)) {
                        local.startedAt
                    } else {
                        workout.startedAt
                    }
                    val overlap = instantSpanSeconds(overlapEnd, overlapStart)
                    val longest = max(
                        sessionElapsedSeconds(local),
                        instantSpanSeconds(workout.endedAt, workout.startedAt),
                    )
                    if (overlap < longest * 0.60) continue
                    // A timed Core Training workout cannot stand in for unrelated
                    // lifting. Only suppress its contribution if we logged Core work.
                    if (workout.activity == HealthWorkout.Activity.core &&
                        local.workingSets.none { it.exercise.isCore }
                    ) {
                        continue
                    }
                    candidates.getOrPut(local.id) { mutableListOf() }.add(workout)
                    counts[workout.id] = (counts[workout.id] ?: 0) + 1
                }
            }

            // A tie on either side is ambiguous. Keep both sources visible.
            val matches = LinkedHashMap<UUID, HealthWorkout>()
            for ((sessionId, values) in candidates) {
                if (values.size == 1) {
                    val match = values[0]
                    if (counts[match.id] == 1) {
                        matches[sessionId] = match
                    }
                }
            }
            val matchedIds = matches.values.mapTo(HashSet()) { it.id }
            val standalone = imports.filter { !matchedIds.contains(it.id) }
            return matches to standalone
        }

        private fun sessionElapsedSeconds(session: TrainingSession): Double {
            val end = session.finishedAt ?: return 0.0
            return max(0.0, instantSpanSeconds(end, session.startedAt))
        }

        private fun instantSpanSeconds(later: Instant, earlier: Instant): Double =
            (later.epochSecond.toDouble() - earlier.epochSecond.toDouble()) +
                (later.nano - earlier.nano).toDouble() / 1_000_000_000.0
    }
}
