package app.hearthfit.core

import java.time.Instant
import java.util.UUID

/**
 * An explanation for a recommendation, never a second persisted schedule.
 * An import can disappear or be relabeled without changing the local log.
 */
data class TrainingRotation(
    val source: Source,
    val completed: Split,
    val next: Split
) {
    sealed class Source {
        data class Local(val id: UUID) : Source()
        data class Imported(val id: UUID) : Source()
    }
}

/**
 * Only the lifter's choice of training focus counts. Cardio, soreness,
 * ratings and the muscles inferred for recovery don't complete a day.
 */
val WorkoutReview.trainingFocus: Split?
    get() {
        split?.let { return it }
        // A finisher can accompany any split and doesn't complete a day alone.
        val groups = customMuscles.map { it.group }.toSet() - TrainingGroup.core
        return when (groups) {
            setOf(TrainingGroup.push) -> Split.push
            setOf(TrainingGroup.pull) -> Split.pull
            setOf(TrainingGroup.legs) -> Split.legs
            setOf(TrainingGroup.push, TrainingGroup.pull) -> Split.upper
            else -> null
        }
    }

fun TrainingMethod.followingReview(focus: Split): Split? {
    if (this == TrainingMethod.fullBody) return null
    if (focus in days) return after(focus)
    return when (this to focus) {
        TrainingMethod.upperLower to Split.push,
        TrainingMethod.upperLower to Split.pull -> Split.lower
        TrainingMethod.upperLower to Split.legs -> Split.upper
        TrainingMethod.pushPullLegs to Split.lower -> Split.push
        TrainingMethod.pushPullLegs to Split.upper -> Split.legs
        else -> null
    }
}

/**
 * Start from the saved rotation. A more recent classification can
 * supersede it, but the next locally logged work day takes over again.
 */
fun TrainingLog.reviewedRotation(
    selection: TrainingMethod,
    at: Instant,
    including: List<HealthWorkout>
): TrainingRotation? {
    if (selection == TrainingMethod.fullBody) return null
    val hasReviewedImport = including.any { it.review?.trainingFocus != null }
    if (!hasReviewedImport && history.none { it.review?.trainingFocus != null }) {
        return null
    }

    val matches = HealthMatches(history, if (hasReviewedImport) including else emptyList())
    var latest = Instant.MIN
    var rotation: TrainingRotation? = null

    for (session in history) {
        val end = session.finishedAt ?: continue
        if (end.isAfter(at) || !end.isAfter(latest) ||
            session.plan.isReplay == true ||
            session.plan.split.method != selection ||
            !session.hasSplitWork
        ) {
            continue
        }
        latest = end
        rotation = null
        // Use the same single review Journal displays for a matched pair.
        val linked = matches.linked[session.id]
        val focus = (session.review ?: linked?.review)?.trainingFocus ?: continue
        val next = selection.followingReview(focus) ?: continue
        val source = if (session.review == null && linked != null) {
            TrainingRotation.Source.Imported(linked.id)
        } else {
            TrainingRotation.Source.Local(session.id)
        }
        rotation = TrainingRotation(source = source, completed = focus, next = next)
    }

    for (workout in matches.standalone) {
        if (workout.endedAt.isAfter(at) || !workout.endedAt.isAfter(latest)) continue
        val focus = workout.review?.trainingFocus ?: continue
        val next = selection.followingReview(focus) ?: continue
        latest = workout.endedAt
        rotation = TrainingRotation(
            source = TrainingRotation.Source.Imported(workout.id),
            completed = focus,
            next = next
        )
    }

    return rotation
}
