package app.hearthfit.android.ui.health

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
            "Health Connect permission required"
        metric == Metric.Readiness && day != null -> day.readinessReason ?:
            if (goalMinutes != day.components.goalMinutes) "Waiting for updated sleep goal" else "No data recorded"
        offline -> "No cached data"
        else -> "No data recorded"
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
    fun undo() = previous?.let { copy(route = it, previous = null) } ?: this
}
