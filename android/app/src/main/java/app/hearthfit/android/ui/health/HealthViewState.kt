package app.hearthfit.android.ui.health

import app.hearthfit.core.TriageDecisionEntry
import java.util.Locale

internal enum class HealthPage(val title: String) {
    Overview("Health"),
    Readiness("Readiness"),
    Sleep("Sleep"),
    Strain("Strain"),
    Vitals("HRV & resting HR"),
    Inbox("Duplicate triage inbox"),
}

internal enum class Metric(val label: String, val page: HealthPage?) {
    Readiness("Readiness", HealthPage.Readiness),
    Sleep("Sleep", HealthPage.Sleep),
    Strain("Strain", HealthPage.Strain),
    Hrv("HRV", HealthPage.Vitals),
    RestingHr("Resting HR", HealthPage.Vitals),
    Activity("Daily activity", null),
}

@kotlinx.serialization.Serializable
internal data class WorkoutRoute(
    val workouts: List<UnifiedWorkout> = emptyList(),
    @kotlinx.serialization.Transient val selected: UnifiedWorkout? = null,
    @kotlinx.serialization.Transient val page: HealthPage = HealthPage.Overview,
    val edits: Map<Set<String>, WorkoutEdit> = emptyMap(),
    val reviews: Map<Set<String>, Int> = emptyMap(),
) {
    // Review groups are one inbox item but remain separate contributions until confirmed.
    val timeline get() = workouts.flatMap { workout ->
        if (workout.needsReview) workout.separate().map { it.copy(needsReview = true, reason = workout.reason) }
        else listOf(workout)
    }

    fun refresh(incoming: List<UnifiedWorkout>): WorkoutRoute {
        // A stale snapshot can present a pending pair as merged, split, or absent.
        // Refresh its raw records, but only resolve() may clear the local conflict.
        val pending = workouts.filter { it.conflict != null }
        val pendingIds = pending.flatMap { it.ids }.toSet()
        val records = incoming.flatMap { it.recordings }.associateBy { it.id }
        val retained = pending.map { group ->
            val choices = checkNotNull(group.conflict).choices
            val remote = incoming.find { it.ids == group.ids }?.conflict
            val sources = group.recordings.map { records[it.id] ?: it }
            group.copy(
                recordings = sources,
                primary = sources.single { it.id == group.primary.id },
                conflict = Conflict((choices + remote?.choices.orEmpty()).distinct()),
            )
        }
        val refreshed = incoming.flatMap { workout ->
            if (workout.ids.any { it in pendingIds }) {
                // Keep unrelated records if the incoming grouping also changed.
                return@flatMap workout.separate().filter { it.primary.id !in pendingIds }
            }
            val edit = edits[workout.ids]
            if (edit == null || (workout.conflict != null && workout.conflict.choices.toSet() != edit.resolvedConflict?.choices?.toSet())) {
                listOf(workout)
            } else workout.applyDecision(edit.decision)
        }.map { it.copy(reviewedEffort = reviews[it.ids] ?: it.reviewedEffort) }
        val updated = refreshed + retained
        return copy(workouts = updated, selected = updated.find { it.ids == selected?.ids })
    }

    fun applySyncedTriageDecisions(decisions: Map<String, TriageDecisionEntry>): WorkoutRoute {
        if (decisions.isEmpty()) return this
        var updatedWorkouts = workouts
        var updatedEdits = edits
        var changed = false
        for (entry in decisions.values) {
            if (!entry.isValid) continue
            val pairIds = setOf(entry.iosWorkoutId, entry.androidWorkoutId)
            if (pairIds.size != 2) continue
            when (entry.decision) {
                "pair" -> {
                    val grouped = updatedWorkouts.firstOrNull { it.ids == pairIds }
                    if (grouped != null) {
                        val edit = WorkoutEdit(Decision.Merge(grouped.primary.id), grouped.conflict)
                        val replacements = grouped.applyDecision(edit.decision)
                        if (grouped.needsReview || grouped.conflict != null || updatedEdits[pairIds] != edit) {
                            updatedWorkouts = updatedWorkouts.flatMap { if (it == grouped) replacements else listOf(it) }
                            updatedEdits = updatedEdits + (pairIds to edit)
                            changed = true
                        }
                    } else {
                        val firstSingle = updatedWorkouts.firstOrNull { it.ids == setOf(entry.iosWorkoutId) }
                        val secondSingle = updatedWorkouts.firstOrNull { it.ids == setOf(entry.androidWorkoutId) }
                        if (firstSingle != null && secondSingle != null) {
                            val merged = UnifiedWorkout(
                                title = firstSingle.title.ifBlank { secondSingle.title },
                                recordings = listOf(firstSingle.primary, secondSingle.primary),
                                needsReview = false,
                                manualPrimary = true,
                                reviewedEffort = firstSingle.reviewedEffort ?: secondSingle.reviewedEffort,
                            )
                            val edit = WorkoutEdit(Decision.Merge(merged.primary.id))
                            updatedWorkouts = updatedWorkouts.mapNotNull { w ->
                                when (w) {
                                    firstSingle -> merged
                                    secondSingle -> null
                                    else -> w
                                }
                            }
                            updatedEdits = updatedEdits + (pairIds to edit)
                            changed = true
                        } else if (updatedEdits[pairIds]?.decision !is Decision.Merge) {
                            updatedEdits = updatedEdits + (pairIds to WorkoutEdit(Decision.Merge(entry.iosWorkoutId)))
                            changed = true
                        }
                    }
                }
                "keep_separate" -> {
                    val grouped = updatedWorkouts.firstOrNull { it.ids == pairIds }
                    if (grouped != null) {
                        val edit = WorkoutEdit(Decision.Separate, grouped.conflict)
                        val replacements = grouped.applyDecision(Decision.Separate)
                        updatedWorkouts = updatedWorkouts.flatMap { if (it == grouped) replacements else listOf(it) }
                        updatedEdits = updatedEdits + (pairIds to edit)
                        changed = true
                    } else if (updatedEdits[pairIds]?.decision != Decision.Separate) {
                        updatedEdits = updatedEdits + (pairIds to WorkoutEdit(Decision.Separate))
                        changed = true
                    }
                }
                "undo" -> {
                    val hadEdit = pairIds in updatedEdits
                    if (hadEdit) {
                        updatedEdits = updatedEdits.filterKeys { it != pairIds }
                        changed = true
                    }
                    val grouped = updatedWorkouts.firstOrNull { it.ids == pairIds }
                    if (grouped != null && (!grouped.needsReview || grouped.manualPrimary)) {
                        val restored = grouped.copy(needsReview = true, manualPrimary = false)
                        updatedWorkouts = updatedWorkouts.map { if (it == grouped) restored else it }
                        changed = true
                    } else if (hadEdit) {
                        val firstSingle = updatedWorkouts.firstOrNull { it.ids == setOf(entry.iosWorkoutId) }
                        val secondSingle = updatedWorkouts.firstOrNull { it.ids == setOf(entry.androidWorkoutId) }
                        if (firstSingle != null && secondSingle != null) {
                            val restored = UnifiedWorkout(
                                title = firstSingle.title.ifBlank { secondSingle.title },
                                recordings = listOf(firstSingle.primary, secondSingle.primary),
                                needsReview = true,
                                reviewedEffort = firstSingle.reviewedEffort ?: secondSingle.reviewedEffort,
                            )
                            updatedWorkouts = updatedWorkouts.mapNotNull { w ->
                                when (w) {
                                    firstSingle -> restored
                                    secondSingle -> null
                                    else -> w
                                }
                            }
                            changed = true
                        }
                    }
                }
            }
        }
        if (!changed) return this
        val nextSelected = selected?.let { sel ->
            updatedWorkouts.find { it.ids == sel.ids }
                ?: updatedWorkouts.find { it.ids.containsAll(sel.ids) }
        }
        return copy(workouts = updatedWorkouts, selected = nextSelected, edits = updatedEdits)
    }
}

internal data class HealthViewState(
    val day: HealthDay? = null,
    val goalMinutes: Int = DEFAULT_SLEEP_GOAL,
    val missingPermission: Boolean = false,
    val offline: Boolean = false,
    val route: WorkoutRoute = WorkoutRoute(),
    val previous: WorkoutRoute? = null,
    val suggestionDismissed: Boolean = false,
    val lighterPreview: Boolean = false,
) {
    init { require(validGoal(goalMinutes)) }

    val metrics = day?.let {
        val visible = if (missingPermission) it.copy(sleep = emptyList(), hrvMs = emptyMap()) else it
        HealthMetrics(visible, goalMinutes, route.timeline)
    }
    val readinessText get() = metrics?.readiness?.toString() ?: "—"
    val suggestLighterDay get() = !suggestionDismissed && metrics?.readiness in 0..54
    val conflicts get() = route.workouts.filter { it.conflict != null }
    val unresolved get() = route.workouts.count { it.needsReview }
    val canGoBack get() = route.selected != null || route.page != HealthPage.Overview

    fun navigate(page: HealthPage) = copy(route = route.copy(page = page, selected = null))
    fun home() = navigate(HealthPage.Overview)
    fun back() = if (route.selected != null) open(null) else home()
    fun open(workout: UnifiedWorkout?) = copy(route = route.copy(
        selected = workout?.let { item -> route.workouts.find { it.ids.containsAll(item.ids) } },
    ))
    fun setGoal(minutes: Int) = copy(goalMinutes = minutes)
    fun previewLighter() = copy(lighterPreview = suggestLighterDay)
    fun keepPlanned() = copy(suggestionDismissed = true, lighterPreview = false)

    fun missingReason(metric: Metric) = when {
        missingPermission && metric in setOf(Metric.Sleep, Metric.Hrv, Metric.Readiness) ->
            HealthV5Copy.VITALS_PERMISSION_REQUIRED
        metric == Metric.Readiness && day != null -> day.readinessReason ?:
            if (goalMinutes != day.components.goalMinutes) "Waiting for updated sleep goal"
            else HealthV5Copy.baselineCountdown(day.baselineNights)
        offline -> HealthV5Copy.VAULT_UNREACHABLE
        metric == Metric.Readiness -> HealthV5Copy.baselineCountdown(0)
        metric == Metric.Sleep -> HealthV5Copy.FIRST_WEEK_MISSED_NIGHT
        metric == Metric.Hrv || metric == Metric.RestingHr -> HealthV5Copy.VITALS_NO_READINGS_YET
        else -> "No activity recorded yet"
    }

    fun merge(primary: Recording? = route.selected?.primary) =
        if (primary == null) this else decide(Decision.Merge(primary.id))

    fun separate() = decide(Decision.Separate)
    fun pickPrimary(recording: Recording) = merge(recording)

    fun resolve(choice: DeviceChoice): HealthViewState {
        val conflict = route.selected?.conflict ?: return this
        require(choice in conflict.choices)
        return decide(choice.decision, conflict)
    }

    private fun decide(decision: Decision, conflict: Conflict? = null): HealthViewState {
        val selected = route.selected ?: return this
        if (selected.conflict != conflict || selected.recordings.size < 2) return this
        val replacements = selected.applyDecision(decision)
        val edit = WorkoutEdit(decision, conflict ?: route.edits[selected.ids]?.resolvedConflict)
        val next = route.copy(
            workouts = route.workouts.flatMap { if (it == selected) replacements else listOf(it) },
            selected = replacements.singleOrNull(),
            edits = route.edits + (selected.ids to edit),
            reviews = route.reviews + replacements.mapNotNull { item ->
                item.reviewedEffort?.let { item.ids to it }
            },
        )
        return copy(route = next, previous = route)
    }

    fun review(effort: Int): HealthViewState {
        require(effort in 1..10)
        val selected = route.selected ?: return this
        if (selected.needsReview) return this
        val reviewed = selected.copy(reviewedEffort = effort)
        return copy(route = route.copy(
            selected = reviewed,
            workouts = route.workouts.map { if (it == selected) reviewed else it },
            reviews = route.reviews + (selected.ids to effort),
        ), previous = route)
    }

    fun resync(workouts: List<UnifiedWorkout>) = copy(route = route.refresh(workouts), previous = null)
    fun applySyncedTriageDecisions(decisions: Map<String, TriageDecisionEntry>): HealthViewState {
        val nextRoute = route.applySyncedTriageDecisions(decisions)
        return if (nextRoute == route) this else copy(route = nextRoute)
    }
    fun undo() = previous?.let { copy(route = it, previous = null) } ?: this
}

internal fun resolveTriagePairIds(
    workout: UnifiedWorkout,
    existingDecisions: Map<String, TriageDecisionEntry>? = null,
): Pair<String, String>? {
    if (workout.recordings.size < 2) return null
    val ids = workout.ids
    existingDecisions?.values?.firstOrNull {
        setOf(it.iosWorkoutId, it.androidWorkoutId) == ids
    }?.let { return it.iosWorkoutId to it.androidWorkoutId }

    val iosLike = workout.recordings.filter { isIosLikeRecording(it) }
    val nonIosLike = workout.recordings.filterNot { isIosLikeRecording(it) }
    if (iosLike.size == 1 && nonIosLike.isNotEmpty()) {
        return iosLike.first().id to nonIosLike.first().id
    }
    val sorted = workout.recordings.map { it.id }.distinct().sorted()
    return if (sorted.size >= 2) sorted[0] to sorted[1] else null
}

internal fun resolveTriagePairIds(
    ids: Set<String>,
    workouts: List<UnifiedWorkout>,
    existingDecisions: Map<String, TriageDecisionEntry>? = null,
): Pair<String, String>? {
    if (ids.size < 2) return null
    existingDecisions?.values?.firstOrNull {
        setOf(it.iosWorkoutId, it.androidWorkoutId) == ids
    }?.let { return it.iosWorkoutId to it.androidWorkoutId }

    val recordings = workouts.flatMap { it.recordings }
        .filter { it.id in ids }
        .distinctBy { it.id }
    if (recordings.size >= 2) {
        val iosLike = recordings.filter { isIosLikeRecording(it) }
        val nonIosLike = recordings.filterNot { isIosLikeRecording(it) }
        if (iosLike.size == 1 && nonIosLike.isNotEmpty()) {
            return iosLike.first().id to nonIosLike.first().id
        }
    }
    val sorted = ids.sorted()
    return sorted[0] to sorted[1]
}

private fun isIosLikeRecording(recording: Recording): Boolean {
    val haystack = "${recording.id} ${recording.source}".lowercase(Locale.US)
    val mentionsAndroid = haystack.contains("android") ||
        haystack.contains("pixel") ||
        haystack.contains("health connect") ||
        haystack.contains("samsung") ||
        haystack.contains("wear os")
    if (mentionsAndroid) return false
    return haystack.contains("ios") ||
        haystack.contains("iphone") ||
        haystack.contains("apple") ||
        haystack.contains("ultra") ||
        haystack.contains("healthkit")
}
