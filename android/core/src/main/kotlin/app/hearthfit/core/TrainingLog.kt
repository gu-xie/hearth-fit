package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal val VALID_WORKOUT_MINUTES: Set<Int> = setOf(20, 30, 45, 60)

@Serializable
enum class DayPlanKind {
    cardio,
    rest,
}

sealed interface DayPlanOverrideChange {
    val date: String

    data class Upsert(val override: DayPlanOverride) : DayPlanOverrideChange {
        override val date: String get() = override.date
    }

    data class Clear(override val date: String) : DayPlanOverrideChange
}

@Serializable
data class DayPlanOverride(
    val date: String,
    val kind: DayPlanKind,
) {
    val isValid: Boolean
        get() = isValidDateKey(date)

    companion object {
        private val DATE_KEY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

        fun isValidDateKey(value: String): Boolean {
            if (!DATE_KEY_REGEX.matches(value)) return false
            val parsed = runCatching { LocalDate.parse(value) }.getOrNull() ?: return false
            return parsed.year in 1970..9999 && parsed.toString() == value
        }
    }
}

@Serializable
data class TriageDecisionEntry(
    val iosWorkoutId: String,
    val androidWorkoutId: String,
    val decision: String,
) {
    val pairKey: String
        get() = "$iosWorkoutId::$androidWorkoutId"

    val isValid: Boolean
        get() = iosWorkoutId.isNotBlank() &&
            androidWorkoutId.isNotBlank() &&
            decision in VALID_DECISIONS

    companion object {
        val VALID_DECISIONS: Set<String> = setOf("pair", "keep_separate", "undo")
    }
}

@Serializable
data class TrainingLog(
    val version: Int = 1,
    val gyms: List<Gym> = Gym.starters,
    @Serializable(with = UuidSerializer::class) val selectedGymID: UUID? = null,
    @Serializable(with = UuidSerializer::class) val setupGymID: UUID? = null,
    // Keep the original v1 day key. A saved Push or Lower day already
    // identifies the right method. Remember paused rotations independently.
    val defaultSplit: Split = Split.full,
    @Serializable(with = SwiftMapSerializer::class)
    val pausedDays: Map<TrainingMethod, Split>? = null,
    val strengthProfile: StrengthProfile? = null,
    val health: HealthSettings? = null,
    // Optional so earlier v1 snapshots without saved routines still open.
    val routines: List<SavedRoutine>? = null,
    val minutes: Int = 30,
    @Serializable(with = SwiftMapSerializer::class)
    val preferences: Map<Exercise, Preference> = emptyMap(),
    // Optional so earlier v1 snapshots without notes still open.
    @Serializable(with = SwiftMapSerializer::class)
    val preferenceNotes: Map<Exercise, String>? = null,
    // Optional per-exercise loading scheme overrides; null entries fall back to tier default.
    @Serializable(with = SwiftMapSerializer::class)
    val loadingSchemes: Map<Exercise, LoadingScheme>? = null,
    // Optional per-muscle manual recovery overrides and workout variety preference.
    @Serializable(with = SwiftMapSerializer::class)
    val recoveryOverrides: Map<Muscle, ManualRecoveryOverride>? = null,
    val variability: GenerationVariability? = null,
    val goal: TrainingGoal? = null,
    // Missing in older logs. Preserve their manual split and weight review.
    val trainingDaysPerWeek: Int? = null,
    val startWithSuggestions: Boolean? = null,
    // Optional so earlier v1 snapshots default to rest completion alerts enabled.
    val restAlertsEnabled: Boolean? = null,
    // Optional so earlier v1 snapshots default to anchoring a heavy barbell lift first.
    val anchorHeavyBarbellFirst: Boolean? = null,
    // Optional v1 additions. Only explicitly confirmed choices are persisted.
    val coachPriority: CoachPriority? = null,
    val stationNotes: List<StationNote>? = null,
    @Serializable(with = UuidSerializer::class) val temporaryGymReturnID: UUID? = null,
    // Optional per-date non-strength day plan override (Cardio / Rest) persisted & synced in TrainingLog.
    val dayPlanOverride: DayPlanOverride? = null,
    // Optional synced duplicate-workout triage decisions keyed by "{ios_workout_id}::{android_workout_id}".
    val triageDecisions: Map<String, TriageDecisionEntry>? = null,
    // True when onboarding v2 saved fresh-install defaults (Full gym, 30 min, balanced goal)
    // before any user customization or vault sync. Cleared on explicit setting/gym edits or
    // when adopting state from a paired vault so untouched defaults never overwrite vault data.
    val usesUntouchedDefaults: Boolean? = null,
    @Serializable(with = SwiftMapSerializer::class)
    val weeklyGoal: Map<TrainingGroup, Int> = mapOf(
        TrainingGroup.push to 12,
        TrainingGroup.pull to 12,
        TrainingGroup.legs to 12
    ),
    val active: TrainingSession? = null,
    val history: List<TrainingSession> = emptyList()
) {
    companion object {
        const val noteLimit: Int = 160
    }

    val gym: Gym?
        get() = gyms.firstOrNull { it.id == selectedGymID }

    val hasUntouchedDefaults: Boolean
        get() = usesUntouchedDefaults == true

    val savedRoutines: List<SavedRoutine>
        get() = routines ?: emptyList()

    val effectiveGoal: TrainingGoal
        get() = goal ?: TrainingGoal.balanced

    val effectiveRestAlertsEnabled: Boolean
        get() = restAlertsEnabled ?: true

    val effectiveAnchorHeavyBarbellFirst: Boolean
        get() = anchorHeavyBarbellFirst ?: true

    val method: TrainingMethod
        get() = defaultSplit.method ?: TrainingMethod.fullBody

    val nextDay: Split
        get() = if (defaultSplit.method == null) Split.full else defaultSplit

    fun nextDay(selection: TrainingMethod): Split {
        if (selection == method) return nextDay
        return pausedDays?.get(selection) ?: selection.days[0]
    }

    fun chooseMethod(selection: TrainingMethod): TrainingLog {
        val day = nextDay(selection)
        // A manual method switch must agree with Settings and replayed setup.
        // Preserve an explicit 4–7 day schedule across changes within P/P/L.
        val updatedDays = if (trainingDaysPerWeek != null && TrainingSetup.method(trainingDaysPerWeek) != selection) {
            selection.days.size
        } else {
            trainingDaysPerWeek
        }
        val paused = (pausedDays ?: emptyMap()).toMutableMap()
        if (method.days.size > 1) {
            paused[method] = nextDay
        }
        paused.remove(selection)
        return copy(
            trainingDaysPerWeek = updatedDays,
            pausedDays = paused.ifEmpty { null },
            defaultSplit = day
        )
    }

    fun loadingScheme(exercise: Exercise): LoadingScheme {
        return loadingSchemes?.get(exercise) ?: exercise.defaultScheme(effectiveGoal)
    }

    fun setLoadingScheme(scheme: LoadingScheme, exercise: Exercise): TrainingLog {
        val map = (loadingSchemes ?: emptyMap()).toMutableMap()
        if (scheme == exercise.defaultScheme(effectiveGoal)) {
            map.remove(exercise)
        } else {
            map[exercise] = scheme
        }
        return copy(loadingSchemes = map.ifEmpty { null })
    }

    fun setGoal(value: TrainingGoal): TrainingLog {
        return copy(goal = if (value == TrainingGoal.balanced) null else value)
    }

    fun setPreference(preference: Preference, exercise: Exercise, note: String? = null): TrainingLog {
        val updatedNotes: Map<Exercise, String>? = if (note != null) {
            val trimmed = note.trimSwiftWhitespace()
            if (trimmed.graphemeCount() > noteLimit) throw TrainingException(TrainingError.noteTooLong)
            val notes = (preferenceNotes ?: emptyMap()).toMutableMap()
            if (trimmed.isEmpty()) {
                notes.remove(exercise)
            } else {
                notes[exercise] = trimmed
            }
            notes.ifEmpty { null }
        } else {
            preferenceNotes
        }
        val updatedPrefs = preferences.toMutableMap()
        updatedPrefs[exercise] = preference
        return copy(preferences = updatedPrefs, preferenceNotes = updatedNotes)
    }

    fun beginSetup(): TrainingLog {
        if (active != null) throw TrainingException(TrainingError.active)
        return copy(
            setupGymID = selectedGymID ?: setupGymID,
            selectedGymID = null
        )
    }

    fun saveGym(gym: Gym): TrainingLog {
        if (!gym.isValid) throw TrainingException(TrainingError.invalidGym)
        val updatedGyms = gyms.toMutableList()
        val index = updatedGyms.indexOfFirst { it.id == gym.id }
        if (index >= 0) {
            updatedGyms[index] = gym
        } else {
            updatedGyms.add(gym)
        }
        return copy(
            gyms = updatedGyms,
            setupGymID = null,
            selectedGymID = gym.id,
            usesUntouchedDefaults = null,
        )
    }

    /**
     * Saves onboarding v2 fresh-install defaults (Full gym, 30 minutes, balanced goal) marked as
     * untouched so enrolling with an existing vault never overwrites vault settings.
     * No-op if the user already has a saved gym.
     */
    fun applyingFreshInstallDefaults(): TrainingLog {
        if (selectedGymID != null) return this
        val allEquipment = Equipment.entries.toSet()
        val updatedGyms = gyms.toMutableList()
        val existingFull = updatedGyms.firstOrNull { it.equipment == allEquipment }
        val fullGym = existingFull ?: Gym(name = "Full gym", equipment = allEquipment).also {
            updatedGyms.add(0, it)
        }
        return copy(
            gyms = updatedGyms,
            setupGymID = null,
            selectedGymID = fullGym.id,
            minutes = 30,
            defaultSplit = Split.full,
            goal = null,
            usesUntouchedDefaults = true,
        )
    }

    /**
     * Returns true if any gym, routine, or training-setting field changed relative to [previous]
     * (excluding workout logging, day-plan overrides, triage decisions, and health settings).
     */
    fun didCustomizeTrainingSettings(previous: TrainingLog): Boolean =
        gyms != previous.gyms ||
            selectedGymID != previous.selectedGymID ||
            defaultSplit != previous.defaultSplit ||
            pausedDays != previous.pausedDays ||
            strengthProfile != previous.strengthProfile ||
            routines != previous.routines ||
            minutes != previous.minutes ||
            preferences != previous.preferences ||
            preferenceNotes != previous.preferenceNotes ||
            loadingSchemes != previous.loadingSchemes ||
            recoveryOverrides != previous.recoveryOverrides ||
            variability != previous.variability ||
            goal != previous.goal ||
            trainingDaysPerWeek != previous.trainingDaysPerWeek ||
            startWithSuggestions != previous.startWithSuggestions ||
            restAlertsEnabled != previous.restAlertsEnabled ||
            anchorHeavyBarbellFirst != previous.anchorHeavyBarbellFirst ||
            coachPriority != previous.coachPriority ||
            weeklyGoal != previous.weeklyGoal

    fun saveRoutine(routine: SavedRoutine): TrainingLog {
        val cleaned = routine.copy(name = routine.name.trimSwiftWhitespace())
        if (!cleaned.isValid) throw TrainingException(TrainingError.invalidRoutine)
        val list = (routines ?: emptyList()).toMutableList()
        val index = list.indexOfFirst { it.id == cleaned.id }
        if (index >= 0) {
            list[index] = cleaned
        } else {
            list.add(0, cleaned)
        }
        return copy(routines = list)
    }

    fun deleteRoutine(id: UUID): TrainingLog {
        val existing = routines ?: return this
        val updated = existing.filterNot { it.id == id }
        return copy(routines = updated.ifEmpty { null })
    }

    fun begin(plan: WorkoutPlan, at: Instant = Instant.now()): TrainingLog {
        if (active != null) throw TrainingException(TrainingError.active)
        if (plan.gym != gym) throw TrainingException(TrainingError.invalidGym)
        if (plan.isReplay == true || plan.isCustom == true) {
            val supported = plan.lifts.all { lift ->
                plan.gym.supports(lift.exercise) &&
                    preferences[lift.exercise] != Preference.excluded &&
                    (plan.split != Split.light || !lift.exercise.heavy)
            }
            if (!supported) throw TrainingException(TrainingError.unsupported)
        } else {
            val planner = Planner(plan.gym, plan.split, plan.minutes, preferences, emptyMap())
            val allowed = planner.candidates.toSet()
            if (!plan.lifts.all { it.exercise in allowed }) {
                throw TrainingException(TrainingError.unsupported)
            }
        }
        val session = TrainingSession.create(plan = plan, startedAt = at)
        if (!session.isValid) throw TrainingException(TrainingError.invalidLoad)
        return copy(active = session)
    }

    fun record(
        position: SetPosition,
        load: Double,
        reps: Int,
        effort: Int? = null,
        at: Instant = Instant.now()
    ): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.recording(position, load, reps, effort, at))
    }

    fun prepareNext(position: SetPosition, load: Double, reps: Int): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.preparingNext(position, load, reps))
    }

    fun correctLastSet(
        workout: UUID,
        expected: LoggedSet,
        load: Double,
        reps: Int,
        effort: Int?
    ): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.correctingLastSet(workout, expected, load, reps, effort))
    }

    fun adjustRest(deltaSeconds: Int, at: Instant = Instant.now()): TrainingLog {
        val current = active ?: return this
        return copy(active = current.adjustingRest(deltaSeconds, at))
    }

    fun skipRest(): TrainingLog {
        val current = active ?: return this
        return copy(active = current.skippingRest())
    }

    fun undo(): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.undoing())
    }

    fun addActiveLift(lift: PlannedLift): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        if (preferences[lift.exercise] == Preference.excluded) {
            throw TrainingException(TrainingError.unsupported)
        }
        return copy(active = current.addingLift(lift))
    }

    fun removeActiveLift(index: Int): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.removingUpcomingLift(index))
    }

    fun moveActiveLift(source: Int, destination: Int): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.movingUpcomingLift(source, destination))
    }

    fun toggleActiveSuperset(index: Int): TrainingLog {
        val current = active ?: throw TrainingException(TrainingError.staleSet)
        return copy(active = current.togglingSuperset(index))
    }

    /**
     * Ending early retains every logged set. Only a completely empty plan goes away.
     */
    fun end(at: Instant = Instant.now()): TrainingLog {
        val session = active ?: throw TrainingException(TrainingError.staleSet)
        var nextHistory = history
        var nextCoachPriority = coachPriority
        var nextDefaultSplit = defaultSplit

        if (session.completed.isNotEmpty()) {
            val finished = session.finishing(at)
            nextHistory = listOf(finished) + history
            val priority = coachPriority
            if (finished.plan.isReplay != true &&
                priority != null &&
                finished.plan.split == priority.split &&
                finished.workingSets.any { it.exercise == priority.exercise }
            ) {
                nextCoachPriority = null
            }
            if (finished.plan.isReplay != true &&
                finished.plan.split.method == method &&
                finished.hasSplitWork
            ) {
                nextDefaultSplit = method.after(finished.plan.split)
            }
        }

        val previous = temporaryGymReturnID
        return if (previous != null) {
            copy(
                gyms = gyms.filterNot { it.id == session.plan.gym.id },
                selectedGymID = previous,
                temporaryGymReturnID = null,
                defaultSplit = nextDefaultSplit,
                coachPriority = nextCoachPriority,
                active = null,
                history = nextHistory
            )
        } else {
            copy(
                defaultSplit = nextDefaultSplit,
                coachPriority = nextCoachPriority,
                active = null,
                history = nextHistory
            )
        }
    }

    fun week(
        at: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        weekFields: WeekFields = WeekFields.of(Locale.getDefault())
    ): Map<TrainingGroup, Int> {
        return TrainingWeek(this, at, zone, weekFields).totals
    }

    /**
     * Returns a read-only snapshot with an isolated history and no active session
     * for chronological recap and progression checks.
     */
    fun isolating(history: List<TrainingSession>): TrainingLog {
        val previous = temporaryGymReturnID
        return if (previous != null) {
            copy(
                gyms = gyms.filterNot { it.id == selectedGymID },
                selectedGymID = previous,
                temporaryGymReturnID = null,
                active = null,
                history = history
            )
        } else {
            copy(active = null, history = history)
        }
    }

    fun activeRecoveryOverride(muscle: Muscle, at: Instant): ManualRecoveryOverride? {
        val override = recoveryOverrides?.get(muscle) ?: return null
        if (!override.isActive(at)) return null
        val sessions = if (active != null) history + active else history
        for (session in sessions) {
            if (session.workingSets.any {
                    it.exercise.muscle == muscle &&
                        it.loggedAt.isAfter(override.setAt) &&
                        !it.loggedAt.isAfter(at)
                }
            ) {
                return null
            }
        }
        return override
    }

    fun setRecoveryOverride(value: Int?, muscle: Muscle, at: Instant = Instant.now()): TrainingLog {
        val map = (recoveryOverrides ?: emptyMap()).toMutableMap()
        if (value != null) {
            map[muscle] = ManualRecoveryOverride(value = min(100, max(0, value)), setAt = at)
        } else {
            map.remove(muscle)
        }
        return copy(recoveryOverrides = map.ifEmpty { null })
    }

    fun setReview(review: WorkoutReview?, id: UUID): TrainingLog {
        val index = history.indexOfFirst { it.id == id }
        if (index < 0 || review?.isValid == false) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        val normalized = if (review?.isEmpty == true) null else review
        val updated = history.toMutableList()
        updated[index] = updated[index].withReview(normalized)
        return copy(history = updated)
    }

    // Functional-style aliases used by WorkoutStore and CoachWorkout
    fun choosingMethod(selection: TrainingMethod): TrainingLog = chooseMethod(selection)
    fun withLoadingScheme(scheme: LoadingScheme, exercise: Exercise): TrainingLog = setLoadingScheme(scheme, exercise)
    fun withGoal(value: TrainingGoal): TrainingLog = setGoal(value)
    fun withPreference(preference: Preference, exercise: Exercise, note: String? = null): TrainingLog = setPreference(preference, exercise, note)
    fun beginningSetup(): TrainingLog = beginSetup()
    fun savingGym(gym: Gym): TrainingLog = saveGym(gym)
    fun savingRoutine(routine: SavedRoutine): TrainingLog = saveRoutine(routine)
    fun deletingRoutine(id: UUID): TrainingLog = deleteRoutine(id)
    fun beginning(plan: WorkoutPlan, at: Instant = Instant.now()): TrainingLog = begin(plan, at)
    fun recording(position: SetPosition, load: Double, reps: Int, effort: Int? = null, at: Instant = Instant.now()): TrainingLog = record(position, load, reps, effort, at)
    fun preparingNext(position: SetPosition, load: Double, reps: Int): TrainingLog = prepareNext(position, load, reps)
    fun correctingLastSet(workout: UUID, expected: LoggedSet, load: Double, reps: Int, effort: Int?): TrainingLog = correctLastSet(workout, expected, load, reps, effort)
    fun adjustingRest(deltaSeconds: Int, at: Instant = Instant.now()): TrainingLog = adjustRest(deltaSeconds, at)
    fun skippingRest(): TrainingLog = skipRest()
    fun undoing(): TrainingLog = undo()
    fun addingActiveLift(lift: PlannedLift): TrainingLog = addActiveLift(lift)
    fun removingActiveLift(index: Int): TrainingLog = removeActiveLift(index)
    fun movingActiveLift(source: Int, destination: Int): TrainingLog = moveActiveLift(source, destination)
    fun togglingActiveSuperset(index: Int): TrainingLog = toggleActiveSuperset(index)
    fun ending(at: Instant = Instant.now()): TrainingLog = end(at)
    fun withRecoveryOverride(value: Int?, muscle: Muscle, at: Instant = Instant.now()): TrainingLog = setRecoveryOverride(value, muscle, at)
    fun withReview(review: WorkoutReview?, id: UUID): TrainingLog = setReview(review, id)
    fun withTrainingDays(days: Int): TrainingLog = setTrainingDays(days)

    /**
     * A planning estimate. Matched Health workouts add telemetry to a local
     * session, never a second load or a second set of muscle penalties.
     */
    fun recovery(at: Instant, including: List<HealthWorkout> = emptyList()): Map<Muscle, Int> {
        val fatigue = LinkedHashMap<Muscle, Double>()
        val matches = HealthMatches(history, including)
        val sessions = if (active != null) history + active else history
        for (session in sessions) {
            val review = session.review ?: matches.linked[session.id]?.review
            val points = LinkedHashMap<Muscle, Double>()
            for (set in session.workingSets) {
                if (set.loggedAt.isAfter(at)) continue
                val remaining = WorkoutReview.remaining(set.loggedAt, at)
                val contribution = (10 - (set.repsInReserve ?: 2)).toDouble() * (review?.effortFactor ?: 1.0)
                points[set.exercise.muscle] = (points[set.exercise.muscle] ?: 0.0) + contribution * remaining
            }
            val end = session.finishedAt
            if (end != null) {
                review?.applyFeelings(points, WorkoutReview.remaining(end, at))
            }
            for ((muscle, pts) in points) {
                fatigue[muscle] = (fatigue[muscle] ?: 0.0) + pts
            }
        }
        for (workout in matches.standalone) {
            for ((muscle, pts) in workout.recoveryPoints(at)) {
                fatigue[muscle] = (fatigue[muscle] ?: 0.0) + pts
            }
        }
        val result = LinkedHashMap<Muscle, Int>()
        for ((muscle, pts) in fatigue) {
            result[muscle] = max(0.0, 100.0 - pts).swiftRounded().toInt()
        }
        for (muscle in Muscle.entries) {
            val manual = activeRecoveryOverride(muscle, at)
            if (manual != null) {
                result[muscle] = manual.value
            }
        }
        return result
    }

    /**
     * The newest explicit response for each muscle, independent of the
     * estimated percentage or a manual planning override.
     */
    fun recentFeelings(
        at: Instant,
        including: List<HealthWorkout>
    ): Map<Muscle, WorkoutReview.Feeling> {
        val matches = HealthMatches(history, including)
        val values = LinkedHashMap<Muscle, Pair<Instant, WorkoutReview.Feeling>>()
        fun include(review: WorkoutReview?, end: Instant) {
            if (review == null || WorkoutReview.remaining(end, at) <= 0.0) return
            for ((muscle, value) in review.feelings) {
                val existing = values[muscle]?.first ?: Instant.MIN
                if (existing.isBefore(end)) {
                    values[muscle] = end to value
                }
            }
        }
        for (session in history) {
            val end = session.finishedAt
            if (end != null) {
                include(session.review ?: matches.linked[session.id]?.review, end)
            }
        }
        for (workout in matches.standalone) {
            include(workout.review, workout.endedAt)
        }
        return values.mapValues { it.value.second }
    }

    val isValid: Boolean
        get() {
            if (version != 1 || gyms.isEmpty() || !gyms.all { it.isValid } || !this.validCoachData) {
                return false
            }
            if (trainingDaysPerWeek != null && trainingDaysPerWeek !in TrainingSetup.dayOptions) {
                return false
            }
            if (strengthProfile?.isValid == false) return false
            if (recoveryOverrides?.values?.all { it.isValid } == false) return false
            if (routines?.all { it.isValid } == false) return false
            val routineList = routines ?: emptyList()
            if (routineList.map { it.id }.toSet().size != routineList.size) return false
            if (pausedDays?.all { (m, split) -> split in m.days } == false) return false
            if (preferenceNotes?.values?.all { it.graphemeCount() <= noteLimit } == false) return false
            if (dayPlanOverride?.isValid == false) return false
            if (triageDecisions?.all { (k, v) -> k == v.pairKey && v.isValid } == false) return false
            if (gyms.map { it.id }.toSet().size != gyms.size) return false
            if (selectedGymID != null && gym == null) return false
            if (setupGymID != null && (selectedGymID != null || gyms.none { it.id == setupGymID })) {
                return false
            }
            if (weeklyGoal.size != TrainingGroup.splitGroups.size) return false
            if (!TrainingGroup.splitGroups.all { (weeklyGoal[it] ?: 0) in 1..100 }) return false
            if (minutes !in VALID_WORKOUT_MINUTES) return false
            val allSessions = if (active != null) history + active else history
            if (allSessions.map { it.id }.toSet().size != allSessions.size) return false
            val setIDs = allSessions.flatMap { it.completed }.mapNotNull { it.id }
            if (setIDs.toSet().size != setIDs.size) return false
            if (!history.all { it.finishedAt != null && it.isValid }) return false
            val current = active
            if (current != null) {
                if (current.finishedAt != null || !current.isValid || gym == null || current.plan.gym != gym) {
                    return false
                }
            }
            return true
        }
}

private fun isSaneInstant(instant: Instant): Boolean {
    val interval = InstantSerializer.toAppleReferenceSeconds(instant)
    return interval.isFiniteDouble() && abs(interval) < 1e11
}

val TrainingSession.isValid: Boolean
    get() {
        val currentReview = review
        if (!(currentReview == null || (finishedAt != null && currentReview.isValid)) ||
            !plan.gym.isValid ||
            plan.minutes !in VALID_WORKOUT_MINUTES ||
            (plan.lifts.isEmpty() && (!plan.isEmptyCustom || finishedAt != null || restUntil != null)) ||
            !plan.hasValidSupersets ||
            plan.lifts.map { it.exercise }.toSet().size != plan.lifts.size ||
            !isSaneInstant(startedAt) ||
            completed.size > plan.totalSets
        ) {
            return false
        }
        val finished = finishedAt
        if (finished != null) {
            if (!isSaneInstant(finished) || finished.isBefore(startedAt)) return false
        }
        val until = restUntil
        if (until != null) {
            val delta = until.secondsSince(startedAt)
            if (!isSaneInstant(until) || delta < -60.0 || delta > 86_400.0 * 30.0) return false
        }
        val restStart = restStartedAt
        if (restStart != null) {
            if (!isSaneInstant(restStart) || until == null || restStart.isAfter(until)) return false
        }
        // Each save validates the full history. Solve the frozen gym's plate
        // inventory once per session across planned and logged barbell sets.
        val barbellRange by lazy { plan.gym.barbellRange }
        fun allowsLoad(load: Double, exercise: Exercise): Boolean {
            if (Equipment.barbell in exercise.gear) return barbellRange.contains(load)
            return plan.gym.allowsLoad(load, exercise)
        }
        for (lift in plan.lifts) {
            if (lift.sets.isEmpty() || !plan.gym.supports(lift.exercise)) return false
            for (target in lift.sets) {
                if (target.reps !in 1..999 || !allowsLoad(target.load, lift.exercise)) return false
            }
        }
        val slots = plan.orderedSetSlots()
        if (slots.size != plan.totalSets) return false
        for ((index, set) in completed.withIndex()) {
            val slot = slots[index]
            val lift = plan.lifts[slot.lift]
            val target = lift.sets[slot.set]
            if (set.exercise != lift.exercise ||
                set.actual.isWarmup != target.isWarmup ||
                !isSaneInstant(set.loggedAt) ||
                set.actual.reps !in 1..999 ||
                !allowsLoad(set.actual.load, lift.exercise) ||
                (set.repsInReserve ?: 0) !in 0..4
            ) {
                return false
            }
        }
        val prepared = preparedSet
        if (prepared != null) {
            val nextPos = next ?: return false
            if (!prepared.matches(nextPos) ||
                (prepared.load == null && prepared.reps == null) ||
                nextPos.target.reps !in 1..999 ||
                !allowsLoad(nextPos.target.load, nextPos.exercise)
            ) {
                return false
            }
        }
        return true
    }
