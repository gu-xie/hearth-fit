package app.hearthfit.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class WorkoutStoreSnapshot(
    val revision: Long,
    val log: TrainingLog,
    val loadFailed: Boolean,
    val split: Split,
    val isReplay: Boolean,
    val activeRoutineName: String?,
    val draftSupersets: Map<Exercise, UUID>,
    val completedSummarySessionID: UUID?,
    val minutes: Int,
    val held: Set<Exercise>,
    val exercises: List<Exercise>,
    val loads: Map<Exercise, Double>,
    val suggestions: Map<Exercise, WeightSuggestion>,
    val lineupChangeLabel: String?,
    val message: String?,
    val dayPlanOverride: DayPlanKind? = null,
    val restExpiryIssue: String? = null,
)

/**
 * Drafts stay in memory. Starting freezes an exact plan, including the gym,
 * so later profile edits cannot reinterpret the weights in a saved session.
 */
class WorkoutStore(
    private val file: LocalLog,
    healthClient: WorkoutHealthClient? = null,
    restActivityClient: RestActivityClient? = null,
    restAlertClient: RestAlertClient? = null,
    private val syncWrites: CoroutineScope? = null,
    private val now: () -> Instant = { Instant.now() },
) {
    private data class PriorGymState(
        val id: UUID,
        val original: SavedRoutine,
        val adapted: SavedRoutine,
    )

    /**
     * Lineup changes are reversible until the next edit. The original set
     * templates and pairing must come back with the exercises.
     */
    private data class LineupChange(
        val label: String,
        val minutes: Int,
        val exercises: List<Exercise>,
        val held: Set<Exercise>,
        val variation: Int,
        val customized: Boolean,
        val sets: Map<Exercise, List<SetTarget>>,
        val unconfirmed: Set<Exercise>,
        val supersets: Map<Exercise, UUID>,
    )

    val health: HealthSync = HealthSync(client = healthClient, now = now)
    val restActivity: RestActivityCoordinator = RestActivityCoordinator(restActivityClient)
    val restAlerts: RestAlertCoordinator = RestAlertCoordinator(restAlertClient, now)

    val logURL: File get() = file.file
    val logFile: File get() = file.file

    @Volatile var log: TrainingLog = TrainingLog()
        private set
    @Volatile var loadFailed: Boolean = false
        private set
    var split: Split = Split.full
        private set
    var isReplay: Boolean = false
        private set
    var activeRoutineName: String? = null
        private set
    private var replaySourceID: UUID? = null
    private var priorGym: PriorGymState? = null
    private var routineSets: MutableMap<Exercise, List<SetTarget>> = LinkedHashMap()
    private var routineUnconfirmed: MutableSet<Exercise> = LinkedHashSet()
    var draftSupersets: Map<Exercise, UUID> = emptyMap()
        private set
    @Volatile var completedSummarySessionID: UUID? = null
        private set
    var minutes: Int = 30
        private set
    var held: Set<Exercise> = emptySet()
        private set
    var exercises: List<Exercise> = emptyList()
        private set
    var loads: Map<Exercise, Double> = emptyMap()
        private set
    var suggestions: Map<Exercise, WeightSuggestion> = emptyMap()
        private set
    private var variation: Int = 0
    private var draftCustomized: Boolean = false
    private var followsRotation: Boolean = true
    private var draftSheetCount: Int = 0
    private var pendingHealthReplan: Boolean = false
    private var previousLineup: LineupChange? = null

    private var _message: String? = null
    private var isApplyingFreshInstallDefaults: Boolean = false
    /**
     * Callback invoked whenever a local user action commits a new [TrainingLog] snapshot to disk.
     * Not invoked while applying remote synced payloads to prevent echo loops.
     */
    @Volatile var onLogCommitted: ((TrainingLog, TrainingLog) -> Unit)? = null
    private var lastSyncWrite: Job? = null

    /** The Android writer is serial. Capture both under the commit lock, then suspend
     * outside it so a pull cannot race a newly saved but not yet queued local mutation. */
    internal suspend fun snapshotForSync(): TrainingLog {
        val (snapshot, write) = synchronized(this) { log to lastSyncWrite }
        write?.join()
        return snapshot
    }

    /**
     * Inline error message for an automatic rest expiration write failure so launch/background
     * rest expiry never triggers the global error dialog.
     */
    var restExpiryIssue: String? = null
        private set
    /**
     * Callback invoked whenever a local user action updates or clears today's [TrainingLog.dayPlanOverride].
     * Not invoked when applying remote synced snapshots to avoid echo loops.
     */
    var onDayPlanOverrideChange: ((DayPlanOverrideChange) -> Unit)? = null
    var message: String?
        get() = _message
        set(value) {
            if (_message != value) {
                _message = value
                bumpRevision()
            }
        }

    val lineupChangeLabel: String? get() = previousLineup?.label

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private val _state = MutableStateFlow(captureSnapshot(0L))
    val state: StateFlow<WorkoutStoreSnapshot> = _state.asStateFlow()

    init {
        reload()
    }

    private fun captureSnapshot(rev: Long): WorkoutStoreSnapshot = WorkoutStoreSnapshot(
        revision = rev,
        log = log,
        loadFailed = loadFailed,
        split = split,
        isReplay = isReplay,
        activeRoutineName = activeRoutineName,
        draftSupersets = draftSupersets,
        completedSummarySessionID = completedSummarySessionID,
        minutes = minutes,
        held = held,
        exercises = exercises,
        loads = loads,
        suggestions = suggestions,
        lineupChangeLabel = previousLineup?.label,
        message = _message,
        dayPlanOverride = activeDayPlanOverride,
        restExpiryIssue = restExpiryIssue,
    )

    private fun bumpRevision() {
        val nextRev = _revision.value + 1L
        _revision.value = nextRev
        _state.value = captureSnapshot(nextRev)
    }

    fun syncRestActivity() {
        if (loadFailed) return
        val timestamp = now()
        restActivity.reconcile(log.active, timestamp)
        restAlerts.reconcile(
            session = log.active,
            enabled = log.effectiveRestAlertsEnabled,
            at = timestamp,
        )
    }

    val completedSummarySession: TrainingSession?
        get() = completedSummarySessionID?.let { id -> log.history.firstOrNull { it.id == id } }

    fun dismissCompletedSummary() {
        completedSummarySessionID = null
        bumpRevision()
    }

    @Synchronized
    fun reload() {
        try {
            log = file.load()
            loadFailed = false
            _message = null
            restExpiryIssue = null
            completedSummarySessionID = null
            resetDraft()
            syncRestActivity()
        } catch (_: Exception) {
            loadFailed = true
            bumpRevision()
        }
    }

    fun save(update: (TrainingLog) -> TrainingLog): Boolean =
        commit(update) { _message = it }

    /**
     * Saves onboarding v2 fresh-install defaults (Full gym, 30 min, balanced goal) marked as
     * untouched so enrolling with an existing vault never overwrites vault data or settings.
     */
    fun applyFreshInstallDefaults(): Boolean {
        if (loadFailed) return false
        if (log.selectedGymID != null) return true
        isApplyingFreshInstallDefaults = true
        return try {
            if (!save { it.applyingFreshInstallDefaults() }) return false
            resetDraft()
            true
        } finally {
            isApplyingFreshInstallDefaults = false
        }
    }

    /**
     * Candidate for the two-tap Today quick-log action (`+ Log a set` -> `Save set`).
     * Never invents lifting weights: on a fresh install with no confirmed weights, falls back
     * to a bodyweight movement (`load == 0.0`).
     */
    data class QuickLogSetCandidate(
        val exercise: Exercise,
        val load: Double,
        val reps: Int,
        val isBodyweight: Boolean,
        val isFromActiveSession: Boolean,
    )

    val quickLogCandidate: QuickLogSetCandidate?
        get() {
            val active = log.active
            if (active != null) {
                val next = active.next ?: return null
                val load = active.preparedSet?.load ?: next.target.load
                val reps = active.preparedSet?.reps ?: next.target.reps
                val isBw = active.plan.gym.range(next.exercise) == null && next.exercise.gear.isEmpty()
                return QuickLogSetCandidate(
                    exercise = next.exercise,
                    load = load,
                    reps = reps,
                    isBodyweight = isBw,
                    isFromActiveSession = true,
                )
            }
            val gym = log.gym ?: return null

            // If today's draft already has a lift with a real confirmed/suggested load (or bodyweight),
            // use the opening ready lift without ever inventing a lifting weight.
            if (!needsWeights) {
                for (lift in exercises) {
                    val isWeighted = gym.range(lift) != null
                    if (isWeighted && proposedLoad(lift) == null) continue
                    val planned = preview(lift) ?: continue
                    val firstSet = planned.sets.firstOrNull { !it.isWarmup } ?: planned.sets.firstOrNull()
                        ?: continue
                    return QuickLogSetCandidate(
                        exercise = lift,
                        load = firstSet.load,
                        reps = firstSet.reps,
                        isBodyweight = !isWeighted && lift.gear.isEmpty(),
                        isFromActiveSession = false,
                    )
                }
            }

            // Fresh install (or draft with unconfirmed weights): pick a bodyweight movement (load == 0.0).
            fun isEligibleBodyweight(lift: Exercise): Boolean =
                lift.gear.isEmpty() &&
                    gym.range(lift) == null &&
                    gym.supports(lift) &&
                    log.preferences[lift] != Preference.excluded &&
                    (split != Split.light || !lift.heavy)

            val bw = exercises.firstOrNull(::isEligibleBodyweight)
                ?: PREFERRED_QUICK_LOG_BODYWEIGHT_EXERCISES.firstOrNull(::isEligibleBodyweight)
                ?: Exercise.entries.firstOrNull(::isEligibleBodyweight)
                ?: return null

            val planned = runCatching {
                PlannedLift.build(
                    exercise = bw,
                    inGym = gym,
                    topLoad = 0.0,
                    light = split == Split.light,
                    scheme = log.loadingScheme(bw),
                    history = log.history,
                    goal = log.effectiveGoal,
                )
            }.getOrNull()
            val firstSet = planned?.sets?.firstOrNull { !it.isWarmup } ?: planned?.sets?.firstOrNull()
            return QuickLogSetCandidate(
                exercise = bw,
                load = 0.0,
                reps = firstSet?.reps ?: 10,
                isBodyweight = true,
                isFromActiveSession = false,
            )
        }

    /**
     * Logs a single quick set from Today in one atomic commit.
     * - If a workout is active, records its next set.
     * - If no workout is active, starts a focused session for [quickLogCandidate] (a bodyweight
     *   movement on fresh installs, or the opening prefilled lift when weights exist) and records
     *   its first set immediately. Never invents a weight for a weighted lift, and preserves
     *   [TrainingLog.usesUntouchedDefaults] so later vault enrollment won't overwrite vault settings.
     */
    fun quickLogSet(reps: Int? = null, load: Double? = null, effort: Int? = null): Boolean {
        if (loadFailed) return false
        val candidate = quickLogCandidate ?: return false
        val resolvedReps = reps ?: candidate.reps
        val resolvedLoad = load ?: candidate.load
        if (resolvedReps <= 0 || resolvedLoad < 0.0) return false
        val timestamp = now()

        val active = log.active
        if (active != null) {
            val next = active.next ?: return false
            return save { it.record(next, resolvedLoad, resolvedReps, effort, timestamp) }
        }

        val gym = log.gym ?: return false
        val isWeighted = gym.range(candidate.exercise) != null
        if (isWeighted) {
            if ((load == null && proposedLoad(candidate.exercise) == null) ||
                resolvedLoad <= 0.0 ||
                !gym.allowsLoad(resolvedLoad, candidate.exercise)
            ) {
                _message = TrainingError.invalidLoad.errorDescription
                bumpRevision()
                return false
            }
        } else if (!gym.allowsLoad(resolvedLoad, candidate.exercise)) {
            _message = TrainingError.invalidLoad.errorDescription
            bumpRevision()
            return false
        }

        return try {
            val plannedLift = PlannedLift.build(
                exercise = candidate.exercise,
                inGym = gym,
                topLoad = resolvedLoad,
                light = split == Split.light,
                scheme = log.loadingScheme(candidate.exercise),
                history = log.history,
                goal = log.effectiveGoal,
            )
            val plan = WorkoutPlan(
                gym = gym,
                split = split,
                minutes = minutes,
                lifts = listOf(plannedLift),
                isCustom = true,
            )
            val succeeded = save { current ->
                val started = current.begin(plan, timestamp)
                val firstPos = started.active?.next ?: throw TrainingException(TrainingError.staleSet)
                started.record(firstPos, resolvedLoad, resolvedReps, effort, timestamp)
            }
            if (succeeded) {
                completedSummarySessionID = null
                draftSheetCount = 0
                pendingHealthReplan = false
                bumpRevision()
            }
            succeeded
        } catch (e: Exception) {
            _message = e.message
            bumpRevision()
            false
        }
    }

    @Synchronized
    private fun commit(
        update: (TrainingLog) -> TrainingLog,
        onFailure: (String) -> Unit,
    ): Boolean {
        if (loadFailed) return false
        return try {
            val previous = log
            val next = file.commit(previous) { current ->
                val updated = update(current)
                if (!isApplyingFreshInstallDefaults &&
                    previous.hasUntouchedDefaults && updated.hasUntouchedDefaults &&
                    updated.didCustomizeTrainingSettings(previous)
                ) {
                    updated.copy(usesUntouchedDefaults = null)
                } else {
                    updated
                }
            }
            log = next
            if (log.active?.restUntil == null) {
                restExpiryIssue = null
            }
            syncRestActivity()
            bumpRevision()
            if (!isApplyingFreshInstallDefaults) {
                onLogCommitted?.let { committed ->
                    if (syncWrites == null) committed(previous, next)
                    else lastSyncWrite = syncWrites.launch {
                        // Pairing can replace the queue before this write runs. A detached
                        // controller must never write its old snapshot into the new queue.
                        if (onLogCommitted === committed) committed(previous, next)
                    }
                }
            }
            true
        } catch (e: Exception) {
            onFailure(e.message?.takeIf { it.isNotBlank() } ?: "Couldn't save training log.")
            bumpRevision()
            false
        }
    }

    fun adjustRest(by: Int): Boolean {
        val timestamp = now()
        return save { it.adjustingRest(by, timestamp) }
    }

    fun skipRest(): Boolean = save { it.skippingRest() }

    /**
     * Read the live deadline so an old timer tick can't clear an extension or a new rest.
     * Expiration can run during launch, so a failed automatic save stays inline instead of
     * setting [message] for the global error dialog.
     */
    @Synchronized
    fun expireRestIfNeeded(): Boolean {
        val deadline = log.active?.restUntil ?: return false
        if (deadline.isAfter(now())) return false
        return commit({ it.skippingRest() }) { restExpiryIssue = it }
    }

    suspend fun adjustRestFromIntent(by: Int, sessionID: String, restToken: String) {
        if (loadFailed) return
        val active = log.active ?: return
        if (!active.id.toString().equals(sessionID, ignoreCase = true) ||
            active.currentRestToken != restToken
        ) {
            return
        }
        if (!adjustRest(by)) return
        restActivity.flush()
        restAlerts.flush()
    }

    suspend fun skipRestFromIntent(sessionID: String, restToken: String) {
        if (loadFailed) return
        val active = log.active ?: return
        if (!active.id.toString().equals(sessionID, ignoreCase = true) ||
            active.currentRestToken != restToken
        ) {
            return
        }
        if (!save { it.skippingRest() }) return
        restActivity.flush()
        restAlerts.flush()
    }

    fun setRestAlertsEnabled(enabled: Boolean): Boolean =
        save { it.copy(restAlertsEnabled = if (enabled) null else false) }

    val canRequestRestNotifications: Boolean
        get() = log.effectiveRestAlertsEnabled && restAlerts.status == RestAlertAuthorization.notDetermined

    fun requestRestNotifications() {
        if (loadFailed || !canRequestRestNotifications) return
        restAlerts.reconcile(
            session = log.active,
            enabled = true,
            at = now(),
            requestPermissionIfNeeded = true,
        )
    }

    val healthMatches: HealthMatches
        get() = HealthMatches(log.history, health.workouts)

    /**
     * Setup can offer the newest independent strength session. A linked
     * record already has a local log and is reviewed from Journal instead.
     */
    val setupStrengthWorkout: HealthWorkout?
        get() {
            if (health.reviewIssue != null || recoveryActivities.isEmpty()) return null
            return healthMatches.standalone
                .asSequence()
                .filter { it.activity == HealthWorkout.Activity.strength }
                .maxByOrNull { it.endedAt }
        }

    fun reviewSession(id: UUID, review: WorkoutReview?): Boolean {
        if (!save { it.withReview(review, id) }) return false
        if (log.active == null && !isReplay) updateSuggestions()
        replanForHealth()
        bumpRevision()
        return true
    }

    val fitnessReminder: Boolean
        get() = health.available && log.health?.remindToTrack != false

    val recoveryActivities: List<HealthWorkout>
        get() {
            val settings = log.health
            if (settings == null ||
                !settings.importWorkouts ||
                !settings.useForRecovery ||
                health.readingIssue != null
            ) {
                return emptyList()
            }
            return health.workouts
        }

    fun rotation(forMethod: TrainingMethod): TrainingRotation? =
        log.reviewedRotation(forMethod, now(), recoveryActivities)

    fun nextDay(forMethod: TrainingMethod): Split =
        rotation(forMethod)?.next ?: log.nextDay(forMethod)

    val nextDay: Split get() = nextDay(log.method)

    val hasCustomizedDraft: Boolean
        get() = draftCustomized || isReplay || held.isNotEmpty() || loads.isNotEmpty() || variation != 0

    /**
     * A late query must never rewrite a replay, manual swap, confirmed
     * weight, mixed plan, an in-progress session, or an open editing sheet.
     */
    val canReplanForHealth: Boolean
        get() = log.active == null && !hasCustomizedDraft && draftSheetCount == 0

    fun beginDraftSheet() {
        draftSheetCount += 1
    }

    fun endDraftSheet() {
        draftSheetCount = maxOf(0, draftSheetCount - 1)
        if (draftSheetCount == 0 && pendingHealthReplan) {
            pendingHealthReplan = false
            replanForHealth()
        }
    }

    fun replanForHealth() {
        if (log.active != null || hasCustomizedDraft) return
        if (draftSheetCount > 0) {
            pendingHealthReplan = true
            return
        }
        if (followsRotation) {
            val day = nextDay
            if (day != split) {
                split = day
                refresh()
                return
            }
        }
        val target = plannedLineup
        if (target != exercises) refresh()
    }

    val planner: Planner?
        get() {
            val gym = log.gym ?: return null
            return log.planner(gym, split, minutes, now(), recoveryActivities)
        }

    fun setupPlan(setup: TrainingSetup): SetupPlan? =
        SetupPlan.build(setup, log, now(), recoveryActivities)

    fun finishSetup(setup: TrainingSetup): Boolean {
        if (!save { setup.apply(it) }) return false
        resetDraft()
        return true
    }

    fun setTrainingDays(days: Int): Boolean {
        val previous = log.method
        if (!save { it.withTrainingDays(days) }) return false
        if (log.method != previous) resumeRotation()
        return true
    }

    val strengthScores: StrengthScores
        get() = StrengthAnalytics.scores(log.history, log.gym?.unit ?: WeightUnit.lb)

    fun recap(session: TrainingSession): SessionRecap =
        SessionRecap.build(session, log, now())

    fun setRecoveryOverride(value: Int?, forMuscle: Muscle): Boolean {
        if (!save { it.withRecoveryOverride(value, forMuscle, now()) }) return false
        replanForHealth()
        return true
    }

    fun setVariability(value: GenerationVariability): Boolean {
        if (!save { it.copy(variability = if (value == GenerationVariability.balanced) null else value) }) {
            return false
        }
        if (log.active == null && !isReplay && !draftCustomized) {
            refresh()
        }
        return true
    }

    fun setAnchorHeavyBarbellFirst(enabled: Boolean): Boolean {
        if (!save { it.copy(anchorHeavyBarbellFirst = if (enabled) null else false) }) {
            return false
        }
        if (log.active == null && !isReplay && !draftCustomized) {
            refresh()
        }
        return true
    }

    /**
     * Show this session and the days that will follow it if it's saved.
     * A replay or a lighter day sits in front of the regular rotation.
     */
    val upcomingDays: List<Split>
        get() {
            val current = log.active?.plan?.split ?: split
            val extra = (log.active?.plan?.isReplay ?: isReplay) || current.method != log.method
            var day = if (extra) nextDay else current
            val days = mutableListOf<Split>()
            if (extra) days.add(current)
            repeat(log.method.days.size) {
                days.add(day)
                day = log.method.after(day)
            }
            return days
        }

    /**
     * The Start button confirms only the values shown on Today. Never
     * infer added bodyweight loads, fill gaps in replays or override edits.
     */
    fun proposedLoad(lift: Exercise): Double? {
        loads[lift]?.let { return it }
        if (log.startWithSuggestions != true ||
            isReplay ||
            routineSets[lift] != null ||
            log.gym?.range(lift) == null
        ) {
            return null
        }
        return suggestions[lift]?.load
    }

    val needsWeights: Boolean
        get() {
            val gym = log.gym ?: return false
            return exercises.any { gym.range(it) != null && proposedLoad(it) == null }
        }

    val savedRoutines: List<SavedRoutine> get() = log.savedRoutines

    val canSaveCurrentDraftAsRoutine: Boolean
        get() = log.gym != null && exercises.isNotEmpty()

    fun preview(exercise: Exercise): PlannedLift? = preview(exercise, includeHeroWarmup = true)

    private fun preview(exercise: Exercise, includeHeroWarmup: Boolean): PlannedLift? {
        val gym = log.gym ?: return null
        val heroWarmup = includeHeroWarmup && Planner.usesDumbbellHeroWarmup(exercise, exercises, split)
        val custom = routineSets[exercise]
        if (custom != null) {
            if (!gym.supports(exercise) || (split == Split.light && exercise.heavy)) return null
            val requestedScheme = if (exercise in routineUnconfirmed) log.loadingScheme(exercise) else null
            val range = gym.range(exercise)
            if (range != null) {
                val top = loads[exercise]
                if (top == null || !range.contains(top)) return null
                return PlannedLift(
                    exercise = exercise,
                    sets = PlannedLift.retarget(
                        custom,
                        exercise,
                        top,
                        gym,
                        scheme = requestedScheme,
                        heroWarmup = heroWarmup,
                    ),
                )
            }
            val top = loads[exercise] ?: (custom.filterNot { it.isWarmup }.maxOfOrNull { it.load } ?: 0.0)
            return PlannedLift(
                exercise = exercise,
                sets = PlannedLift.retarget(
                    custom,
                    exercise,
                    top,
                    gym,
                    scheme = requestedScheme,
                    heroWarmup = heroWarmup,
                ),
            )
        }
        return runCatching {
            PlannedLift.build(
                exercise,
                gym,
                proposedLoad(exercise),
                split == Split.light,
                scheme = log.loadingScheme(exercise),
                history = log.history,
                goal = log.effectiveGoal,
                heroWarmup = heroWarmup,
            )
        }.getOrNull()
    }

    fun preview(exercise: Exercise, topLoad: Double): PlannedLift? {
        val gym = log.gym ?: return null
        if (!gym.supports(exercise) || (split == Split.light && exercise.heavy)) return null
        val heroWarmup = Planner.usesDumbbellHeroWarmup(exercise, exercises, split)
        val custom = routineSets[exercise]
        if (custom != null) {
            if (!gym.allowsLoad(topLoad, exercise)) return null
            val requestedScheme = if (exercise in routineUnconfirmed) log.loadingScheme(exercise) else null
            return PlannedLift(
                exercise = exercise,
                sets = PlannedLift.retarget(
                    custom,
                    exercise,
                    topLoad,
                    gym,
                    scheme = requestedScheme,
                    heroWarmup = heroWarmup,
                ),
            )
        }
        return runCatching {
            PlannedLift.build(
                exercise,
                gym,
                topLoad,
                split == Split.light,
                scheme = log.loadingScheme(exercise),
                history = log.history,
                goal = log.effectiveGoal,
                heroWarmup = heroWarmup,
            )
        }.getOrNull()
    }

    private val draftLifts: List<PlannedLift>
        get() {
            val gym = log.gym ?: return emptyList()
            return exercises.mapNotNull { lift ->
                preview(lift)?.let { return@mapNotNull it }
                val range = gym.range(lift) ?: return@mapNotNull null
                // Reserve a full ramp while the weight is unknown. This value is
                // used for time only and is never a suggested or confirmed load.
                val estimate = suggestions[lift]?.load ?: range.load(range.lastIndex)
                val heroWarmup = Planner.usesDumbbellHeroWarmup(lift, exercises, split)
                val custom = routineSets[lift]
                if (custom != null) {
                    val requestedScheme = if (lift in routineUnconfirmed) log.loadingScheme(lift) else null
                    PlannedLift(
                        exercise = lift,
                        sets = PlannedLift.retarget(
                            custom,
                            lift,
                            estimate,
                            gym,
                            scheme = requestedScheme,
                            heroWarmup = heroWarmup,
                        ),
                    )
                } else {
                    runCatching {
                        PlannedLift.build(
                            lift,
                            gym,
                            estimate,
                            split == Split.light,
                            scheme = log.loadingScheme(lift),
                            history = log.history,
                            goal = log.effectiveGoal,
                            heroWarmup = heroWarmup,
                        )
                    }.getOrNull()
                }
            }
        }

    val timing: WorkoutTiming?
        get() {
            if (log.gym == null || exercises.isEmpty()) return null
            return WorkoutTiming(draftLifts, minutes)
        }

    fun timing(forMinutes: Int): WorkoutTiming = WorkoutTiming(draftLifts, forMinutes)

    fun movementRoutine(focus: Exercise? = null): MovementRoutine? {
        val gym = log.gym ?: return null
        val unresolved = exercises.filter {
            gym.range(it) != null && loads[it] == null && suggestions[it]?.load == null
        }.toSet()
        return MovementRoutine.from(
            lifts = draftLifts,
            split = split,
            minutes = minutes,
            focus = focus,
            unit = gym.unit,
            unresolved = unresolved,
        )
    }

    fun setStrengthProfile(profile: StrengthProfile?): Boolean {
        if (!save { it.copy(strengthProfile = profile?.normalized) }) return false
        updateSuggestions()
        bumpRevision()
        return true
    }

    private fun hasSameCapabilities(lhs: Gym, rhs: Gym): Boolean =
        lhs.copy(id = rhs.id, name = rhs.name) == rhs

    /**
     * Capture today's actual edits, including pins and supersets. No gym or
     * workout state changes while the lifter reviews the proposed lineup.
     */
    fun gymChange(to: Gym): GymChange? {
        val current = log.gym ?: return null
        if (log.active != null || !hasCustomizedDraft) return null
        if (current.id == to.id && hasSameCapabilities(current, to)) return null
        val draft = draftRoutine(name = activeRoutineName ?: split.rawValue) ?: return null
        var proposal = draft
        // A return trip can restore the original lineup. Never discard edits made
        // since adapting it, and keep any new time limit.
        val prior = priorGym
        val replayId = replaySourceID
        if (prior != null &&
            prior.id == to.id &&
            current.id != to.id &&
            draft.hasSameLineup(prior.adapted)
        ) {
            proposal = prior.original.copy(minutes = minutes)
        } else if (replayId != null) {
            val session = log.history.firstOrNull { it.id == replayId }
            if (session != null && session.plan.gym.unit == current.unit) {
                // A partial Journal replay can regain missing superset partners.
                val original = SessionReplay(session, current, log.preferences)
                val restored = SessionReplay(session, to, log.preferences)
                val currentSet = exercises.toSet()
                val restoredSet = restored.exercises.toSet()
                if (exercises == original.exercises &&
                    restoredSet.containsAll(currentSet) &&
                    currentSet.size < restoredSet.size
                ) {
                    val performed = SavedRoutine.from(name = draft.name, session = session)
                    val restoredLifts = restored.exercises.mapNotNull { exercise ->
                        val row = draft.lifts.firstOrNull { it.exercise == exercise }
                            ?: performed.lifts.firstOrNull { it.exercise == exercise }
                        row?.copy(supersetID = restored.supersetIDs[exercise])
                    }
                    proposal = proposal.copy(lifts = restoredLifts)
                }
            }
        }
        return GymChange(
            source = current,
            target = to,
            original = draft,
            draft = proposal,
            recovery = recoverySnapshot(),
        )
    }

    fun choose(gym: Gym): Boolean {
        val previous = log.gym
        val sameGym = previous?.id == gym.id && previous.unit == gym.unit
        val unchanged = sameGym && previous != null && hasSameCapabilities(previous, gym)
        // A replay must go through the change preview, never fall back to the rotation.
        if (log.active != null || (isReplay && !unchanged) || !save { it.savingGym(gym) }) {
            return false
        }
        if (unchanged) return true
        loads = if (sameGym) {
            loads.filter { (lift, value) -> gym.supports(lift) && gym.allowsLoad(value, lift) }
        } else {
            emptyMap()
        }
        draftCustomized = loads.isNotEmpty()
        refresh()
        return true
    }

    fun chooseMethod(value: TrainingMethod): Boolean {
        if (log.active != null || !save { it.choosingMethod(value) }) return false
        resumeRotation()
        return true
    }

    private data class LighterSwap(val day: LocalDate, val split: Split, val lifts: List<Exercise>, val minutes: Int)
    private var lighterSwap: LighterSwap? = null
    private fun today() = now().atZone(ZoneId.systemDefault()).toLocalDate()

    val activeDayPlanOverride: DayPlanKind?
        get() = log.dayPlanOverride?.takeIf { it.date == today().toString() }?.kind

    val triageDecisions: Map<String, TriageDecisionEntry>
        get() = log.triageDecisions.orEmpty()

    fun recordTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: String,
    ): Boolean {
        if (loadFailed) return false
        val entry = TriageDecisionEntry(
            iosWorkoutId = iosWorkoutId,
            androidWorkoutId = androidWorkoutId,
            decision = decision,
        )
        if (!entry.isValid) return false
        if (log.triageDecisions?.get(entry.pairKey) == entry) return true
        return save { current ->
            val updated = (current.triageDecisions ?: emptyMap()).toMutableMap()
            updated[entry.pairKey] = entry
            current.copy(triageDecisions = updated)
        }
    }

    fun selectDayPlan(kind: DayPlanKind): Boolean {
        if (loadFailed || log.active != null) return false
        val override = DayPlanOverride(date = today().toString(), kind = kind)
        if (!save { it.copy(dayPlanOverride = override) }) return false
        lighterSwap = null
        bumpRevision()
        onDayPlanOverrideChange?.invoke(DayPlanOverrideChange.Upsert(override))
        return true
    }

    fun clearDayPlanOverride(): Boolean {
        val previous = log.dayPlanOverride ?: return true
        if (!save { it.copy(dayPlanOverride = null) }) return false
        bumpRevision()
        if (previous.date == today().toString()) {
            onDayPlanOverrideChange?.invoke(DayPlanOverrideChange.Clear(previous.date))
        }
        return true
    }

    /**
     * Applies day-plan override records and tombstones from a decrypted Vault training sync pull payload.
     * Does not emit [onDayPlanOverrideChange] so pulled state never echoes back to the Vault.
     */
    fun applySyncedDayPlanPull(
        payload: TrainingSyncPullPayload,
        knownDateRevisions: Map<String, Long> = emptyMap(),
        skipDates: Set<String> = emptySet(),
    ): Map<String, Long> {
        val before = log
        val (revisions, next) = resolveDayPlan(before, payload, knownDateRevisions, skipDates)
        if (!loadFailed && next !== before) {
            installPull(before, next)
            if (next.dayPlanOverride != null) lighterSwap = null
            bumpRevision()
        }
        return revisions
    }

    private fun resolveDayPlan(
        before: TrainingLog,
        payload: TrainingSyncPullPayload,
        knownDateRevisions: Map<String, Long>,
        skipDates: Set<String>,
    ): Pair<Map<String, Long>, TrainingLog> {
        require(payload.currentRevision >= payload.sinceRevision) {
            "Invalid pull payload: current_revision=${payload.currentRevision} < since_revision=${payload.sinceRevision}"
        }

        val resolvedKind = LinkedHashMap<String, DayPlanKind?>()
        val resolvedRevision = LinkedHashMap<String, Long>()

        for (record in payload.dayPlanOverrides) {
            require(
                DayPlanOverride.isValidDateKey(record.date) &&
                    record.revision in 1L..payload.currentRevision,
            ) {
                "Invalid synced day plan override record for date='${record.date}' rev=${record.revision}"
            }
            val existingRev = resolvedRevision[record.date]
            if (existingRev == null || record.revision > existingRev) {
                resolvedRevision[record.date] = record.revision
                resolvedKind[record.date] = record.kind
            }
        }

        for (marker in payload.tombstones) {
            if (marker.entityType != "day_plan_override") continue
            require(
                DayPlanOverride.isValidDateKey(marker.entityId) &&
                    marker.deletedRevision in 1L..payload.currentRevision,
            ) {
                "Invalid day plan override tombstone for entity='${marker.entityId}' rev=${marker.deletedRevision}"
            }
            val existingRev = resolvedRevision[marker.entityId]
            // Tombstone wins same-revision or newer ties.
            if (existingRev == null || marker.deletedRevision >= existingRev) {
                resolvedRevision[marker.entityId] = marker.deletedRevision
                resolvedKind[marker.entityId] = null
            }
        }

        val todayKey = today().toString()
        val existingDate = before.dayPlanOverride?.date
        val date = when {
            todayKey in resolvedRevision && todayKey !in skipDates -> todayKey
            existingDate != null && existingDate in resolvedRevision &&
                existingDate !in skipDates && resolvedKind[existingDate] == null -> existingDate
            else -> return resolvedRevision to before
        }
        if (resolvedRevision.getValue(date) < (knownDateRevisions[date] ?: 0L)) return resolvedRevision to before
        val incoming = resolvedKind[date]?.let { DayPlanOverride(date, it) }
        if (incoming == before.dayPlanOverride || (incoming == null && existingDate != date)) {
            return resolvedRevision to before
        }
        return resolvedRevision to before.copy(dayPlanOverride = incoming)
    }

    /** A local edit during a pull invalidates the merge. Leave the cursor untouched so the
     * next pass sees the new pending keys. A failed rename never publishes a new snapshot. */
    internal fun installPull(before: TrainingLog, next: TrainingLog) {
        file.stage(next) { install ->
            synchronized(this) {
                check(!loadFailed && log === before) { "Training changed during pull" }
                install()
                log = next
            }
        }
    }

    fun applySyncedDayPlanPullJson(rawJson: String): Long {
        val payload = TrainingSyncWireJson.decodeFromString(TrainingSyncPullPayload.serializer(), rawJson)
        applySyncedDayPlanPull(payload)
        return payload.currentRevision
    }

    /**
     * Applies a full decrypted Vault training sync pull payload (gyms, routines, workouts,
     * sets unioned by stable `set.id`, reviews, preferences, day-plan overrides, and tombstones)
     * without emitting local commit callbacks.
     */
    fun applySyncedTrainingPull(
        payload: FullTrainingSyncPullPayload,
        knownEntityRevisions: Map<String, Long> = emptyMap(),
        skipEntityKeys: Set<String> = emptySet(),
    ): Map<String, Long> {
        return mergeTrainingPull(log, payload, knownEntityRevisions, skipEntityKeys) { it() }
    }

    internal fun mergeTrainingPull(
        before: TrainingLog,
        payload: FullTrainingSyncPullPayload,
        knownEntityRevisions: Map<String, Long>,
        skipEntityKeys: Set<String>,
        publish: (() -> Unit) -> Unit,
    ): Map<String, Long> {
        require(payload.currentRevision >= payload.sinceRevision) {
            "Invalid pull payload: current_revision=${payload.currentRevision} < since_revision=${payload.sinceRevision}"
        }

        val updatedRevisions = LinkedHashMap<String, Long>()
        fun recordRev(key: String, rev: Long) {
            val prev = updatedRevisions[key] ?: 0L
            if (rev > prev) updatedRevisions[key] = rev
        }

        // Validate and collect tombstones by (entity_type, entity_id) -> deleted_revision
        val tombstonesByKey = LinkedHashMap<String, Long>()
        val tombstoneSnapshotsByKey = LinkedHashMap<String, kotlinx.serialization.json.JsonElement?>()
        for (marker in payload.tombstones) {
            require(marker.deletedRevision in 1L..payload.currentRevision) {
                "Invalid tombstone revision for ${marker.entityType}:${marker.entityId} rev=${marker.deletedRevision}"
            }
            if (marker.entityType == "day_plan_override") {
                require(DayPlanOverride.isValidDateKey(marker.entityId)) {
                    "Invalid day plan override tombstone date='${marker.entityId}'"
                }
            }
            val normalizedEntityId = when (marker.entityType) {
                "gym", "routine", "workout", "set", "review" -> marker.entityId.lowercase()
                else -> marker.entityId
            }
            val key = TrainingLogSyncMapper.entityKey(marker.entityType, normalizedEntityId)
            val prev = tombstonesByKey[key]
            if (prev == null || marker.deletedRevision >= prev) {
                tombstonesByKey[key] = marker.deletedRevision
                if (marker.preDeleteSnapshot != null) {
                    tombstoneSnapshotsByKey[key] = marker.preDeleteSnapshot
                }
            }
            recordRev(key, marker.deletedRevision)
        }

        // 1. Apply day-plan overrides & day-plan tombstones with strict validation
        val knownDayPlanRevs = knownEntityRevisions.entries
            .filter { it.key.startsWith("day_plan_override:") }
            .associate { it.key.removePrefix("day_plan_override:") to it.value }
        val skipDates = skipEntityKeys
            .filter { it.startsWith("day_plan_override:") }
            .map { it.removePrefix("day_plan_override:") }
            .toSet()
        val (dayPlanRevs, planned) = resolveDayPlan(
            before = before,
            payload = TrainingSyncPullPayload(
                currentRevision = payload.currentRevision,
                sinceRevision = payload.sinceRevision,
                dayPlanOverrides = payload.dayPlanOverrides,
                tombstones = payload.tombstones,
            ),
            knownDateRevisions = knownDayPlanRevs,
            skipDates = skipDates,
        )
        for ((date, rev) in dayPlanRevs) {
            recordRev(TrainingLogSyncMapper.entityKey("day_plan_override", date), rev)
        }

        if (loadFailed) return updatedRevisions

        // 2. Apply gyms, routines, workouts, sets, reviews, preferences, and triage decisions atomically
        val summaryId = completedSummarySessionID
        var candidate = planned
        var changed = false

        // --- Gyms (upserts first; gym tombstones applied after workouts & preferences so selectedGymID/active updates take effect first) ---
        val gymsById = LinkedHashMap<String, Gym>()
        for (gym in candidate.gyms) {
            gymsById[TrainingLogSyncMapper.normalizeId(gym.id)] = gym
        }
        val appliedGymRevisions = LinkedHashMap<String, Long>()
        val pulledGymIds = ArrayList<UUID>()
        var gymsChanged = false
        for (gymRec in payload.gyms) {
            val id = gymRec.id.lowercase()
            val key = TrainingLogSyncMapper.entityKey("gym", id)
            recordRev(key, gymRec.revision)
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= gymRec.revision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (gymRec.revision < knownRev) continue
            val decoded = TrainingLogSyncMapper.decodeGym(gymRec) ?: continue
            appliedGymRevisions[id] = maxOf(appliedGymRevisions[id] ?: 0L, gymRec.revision)
            pulledGymIds.add(decoded.id)
            if (gymsById[id] != decoded) {
                gymsById[id] = decoded
                gymsChanged = true
            }
        }
        if (gymsChanged && gymsById.isNotEmpty()) {
            candidate = candidate.copy(gyms = gymsById.values.toList())
            changed = true
        }

        // --- Routines ---
        val routinesById = LinkedHashMap<String, SavedRoutine>()
        for (routine in candidate.savedRoutines) {
            routinesById[TrainingLogSyncMapper.normalizeId(routine.id)] = routine
        }
        val appliedRoutineRevisions = LinkedHashMap<String, Long>()
        var routinesChanged = false
        for (routineRec in payload.routines) {
            val id = routineRec.id.lowercase()
            val key = TrainingLogSyncMapper.entityKey("routine", id)
            recordRev(key, routineRec.revision)
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= routineRec.revision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (routineRec.revision < knownRev) continue
            val decoded = TrainingLogSyncMapper.decodeRoutine(routineRec) ?: continue
            appliedRoutineRevisions[id] = maxOf(appliedRoutineRevisions[id] ?: 0L, routineRec.revision)
            if (routinesById[id] != decoded) {
                routinesById[id] = decoded
                routinesChanged = true
            }
        }
        for ((key, tombRev) in tombstonesByKey) {
            if (!key.startsWith("routine:") || key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (tombRev < knownRev) continue
            val id = key.removePrefix("routine:")
            if ((appliedRoutineRevisions[id] ?: 0L) > tombRev) continue
            if (routinesById.remove(id) != null) {
                routinesChanged = true
            }
        }
        if (routinesChanged) {
            candidate = candidate.copy(routines = routinesById.values.toList().ifEmpty { null })
            changed = true
        }

        // --- Reviews indexed by training_workout_id + review tombstones ---
        val reviewsByWorkoutId = LinkedHashMap<String, WorkoutReview>()
        val appliedReviewRevisions = LinkedHashMap<String, Long>()
        for (reviewRec in payload.reviews) {
            val reviewId = reviewRec.reviewId.lowercase()
            val key = TrainingLogSyncMapper.entityKey("review", reviewId)
            recordRev(key, reviewRec.revision)
            if (reviewRec.targetKind != "training_workout") continue
            val workoutId = reviewRec.trainingWorkoutId?.lowercase() ?: continue
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= reviewRec.revision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (reviewRec.revision < knownRev) continue
            val decoded = TrainingLogSyncMapper.decodeReview(reviewRec) ?: continue
            appliedReviewRevisions[reviewId] = maxOf(appliedReviewRevisions[reviewId] ?: 0L, reviewRec.revision)
            reviewsByWorkoutId[workoutId] = decoded
        }
        val tombstonedReviewIds = LinkedHashSet<String>()
        val tombstonedReviewWorkoutIds = LinkedHashSet<String>()
        for ((key, tombRev) in tombstonesByKey) {
            if (!key.startsWith("review:") || key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (tombRev < knownRev) continue
            val reviewId = key.removePrefix("review:")
            if ((appliedReviewRevisions[reviewId] ?: 0L) > tombRev) continue
            tombstonedReviewIds.add(reviewId)
            val snapObj = tombstoneSnapshotsByKey[key] as? kotlinx.serialization.json.JsonObject
            val snapWorkoutId = (snapObj?.get("training_workout_id") as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotBlank() }
                ?.lowercase()
            if (snapWorkoutId != null) {
                tombstonedReviewWorkoutIds.add(snapWorkoutId)
            }
        }

        // --- Sets indexed by workout_id + set tombstones ---
        val pulledSetsByWorkout = LinkedHashMap<String, MutableList<SyncedSetRecord>>()
        val appliedSetRevisions = LinkedHashMap<String, Long>()
        for (setRec in payload.sets) {
            val setId = setRec.id.lowercase()
            val key = TrainingLogSyncMapper.entityKey("set", setId)
            recordRev(key, setRec.revision)
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= setRec.revision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (setRec.revision < knownRev) continue
            val workoutId = setRec.workoutId.lowercase()
            appliedSetRevisions[setId] = maxOf(appliedSetRevisions[setId] ?: 0L, setRec.revision)
            pulledSetsByWorkout.getOrPut(workoutId) { ArrayList() }.add(setRec)
        }
        val tombstonedSetIds = tombstonesByKey.entries
            .filter { (key, tombRev) ->
                if (!key.startsWith("set:") || key in skipEntityKeys) return@filter false
                val setId = key.removePrefix("set:")
                tombRev >= (knownEntityRevisions[key] ?: 0L) && tombRev >= (appliedSetRevisions[setId] ?: 0L)
            }
            .map { it.key.removePrefix("set:") }
            .toSet()

        // --- Workouts + Unioned Sets ---
        val historyById = LinkedHashMap<String, TrainingSession>()
        for (session in candidate.history) {
            historyById[TrainingLogSyncMapper.normalizeId(session.id)] = session
        }
        var activeSession: TrainingSession? = candidate.active
        var workoutsChanged = false
        var summarySessionDeleted = false

        fun mergeSetsForSession(
            workoutId: String,
            existing: TrainingSession?,
            plan: WorkoutPlan,
        ): List<LoggedSet> {
            val incomingSets = pulledSetsByWorkout[workoutId].orEmpty()
            val bySetId = LinkedHashMap<String, Pair<Int, LoggedSet>>()
            if (existing != null) {
                existing.completed.forEachIndexed { idx, logged ->
                    val setId = TrainingLogSyncMapper.stableSetId(existing.id, idx, logged)
                    if (setId !in tombstonedSetIds) {
                        val normalized = if (logged.id != null) logged else logged.copy(id = UUID.fromString(setId))
                        bySetId[setId] = idx to normalized
                    }
                }
            }
            for (rec in incomingSets) {
                val decoded = TrainingLogSyncMapper.decodeSet(rec) ?: continue
                val setId = rec.id.lowercase()
                bySetId[setId] = rec.completedIndex to decoded
            }
            val ordered = bySetId.values
                .sortedWith(
                    compareBy<Pair<Int, LoggedSet>>({ it.first }, { it.second.loggedAt }, { it.second.id?.toString().orEmpty() }),
                )
                .map { it.second }
            return if (ordered.size <= plan.totalSets) ordered else ordered.take(plan.totalSets)
        }

        fun sessionHasTombstonedSet(session: TrainingSession): Boolean {
            if (tombstonedSetIds.isEmpty()) return false
            return session.completed.indices.any { idx ->
                TrainingLogSyncMapper.stableSetId(session.id, idx, session.completed[idx]) in tombstonedSetIds
            }
        }

        // Apply workout deletions first
        val appliedWorkoutRevisions = LinkedHashMap<String, Long>()
        for (workoutRec in payload.workouts) {
            val workoutId = workoutRec.id.lowercase()
            val key = TrainingLogSyncMapper.entityKey("workout", workoutId)
            val tombRev = tombstonesByKey[key]
            if (tombRev == null || workoutRec.revision > tombRev) {
                appliedWorkoutRevisions[workoutId] = maxOf(appliedWorkoutRevisions[workoutId] ?: 0L, workoutRec.revision)
            }
        }
        for ((key, tombRev) in tombstonesByKey) {
            if (!key.startsWith("workout:") || key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (tombRev < knownRev) continue
            val workoutId = key.removePrefix("workout:")
            if ((appliedWorkoutRevisions[workoutId] ?: 0L) > tombRev) continue
            if (historyById.remove(workoutId) != null) {
                workoutsChanged = true
            }
            if (activeSession != null && TrainingLogSyncMapper.normalizeId(activeSession.id) == workoutId) {
                activeSession = null
                workoutsChanged = true
            }
            if (summaryId != null && TrainingLogSyncMapper.normalizeId(summaryId) == workoutId) {
                summarySessionDeleted = true
            }
        }

        for (workoutRec in payload.workouts) {
            val workoutId = workoutRec.id.lowercase()
            val key = TrainingLogSyncMapper.entityKey("workout", workoutId)
            recordRev(key, workoutRec.revision)
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= workoutRec.revision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (workoutRec.revision < knownRev) continue

            val uuid = runCatching { UUID.fromString(workoutId) }.getOrNull() ?: continue
            val plan = TrainingLogSyncMapper.decodeWorkoutPlan(workoutRec.plan) ?: continue
            val startedAt = runCatching { TrainingLogSyncMapper.parseInstant(workoutRec.startedAt) }.getOrNull()
                ?: continue
            val finishedAt = workoutRec.finishedAt?.let {
                runCatching { TrainingLogSyncMapper.parseInstant(it) }.getOrNull()
            }
            val preparedSet = TrainingLogSyncMapper.decodePreparedSet(workoutRec.preparedSet)
            val restStartedAt = workoutRec.restStartedAt?.let {
                runCatching { TrainingLogSyncMapper.parseInstant(it) }.getOrNull()
            }
            val restUntil = workoutRec.restUntil?.let {
                runCatching { TrainingLogSyncMapper.parseInstant(it) }.getOrNull()
            }

            val existing = historyById[workoutId]
                ?: activeSession?.takeIf { TrainingLogSyncMapper.normalizeId(it.id) == workoutId }
            val mergedSets = mergeSetsForSession(workoutId, existing, plan)
            val reviewId = TrainingLogSyncMapper.deterministicReviewId(uuid)
            val reviewDeleted = reviewId in tombstonedReviewIds ||
                workoutId in tombstonedReviewWorkoutIds ||
                "review-$workoutId" in tombstonedReviewIds ||
                workoutId in tombstonedReviewIds
            val review = reviewsByWorkoutId[workoutId] ?: if (reviewDeleted) null else existing?.review

            var rebuilt = TrainingSession(
                id = uuid,
                plan = plan,
                startedAt = startedAt,
                completed = mergedSets,
                preparedSet = if (finishedAt != null) null else preparedSet,
                restStartedAt = if (finishedAt != null) null else restStartedAt,
                restUntil = if (finishedAt != null) null else restUntil,
                finishedAt = finishedAt,
                review = if (finishedAt != null) review else null,
            )
            if (rebuilt.preparedSet != null) {
                val nextPos = rebuilt.next
                if (nextPos == null || !rebuilt.preparedSet!!.matches(nextPos)) {
                    rebuilt = rebuilt.copy(preparedSet = null)
                }
            }

            // Ensure session's gym exists in gyms map so active sessions remain valid
            val planGymId = TrainingLogSyncMapper.normalizeId(plan.gym.id)
            if (planGymId !in gymsById) {
                gymsById[planGymId] = plan.gym
                candidate = candidate.copy(gyms = gymsById.values.toList())
                changed = true
            }

            if (workoutRec.status == "completed" && rebuilt.finishedAt != null && rebuilt.isValid) {
                if (activeSession != null && TrainingLogSyncMapper.normalizeId(activeSession.id) == workoutId) {
                    activeSession = null
                }
                if (historyById[workoutId] != rebuilt) {
                    historyById[workoutId] = rebuilt
                    workoutsChanged = true
                }
            } else if (workoutRec.status == "active" && rebuilt.finishedAt == null && rebuilt.isValid) {
                if (activeSession == null || TrainingLogSyncMapper.normalizeId(activeSession.id) == workoutId) {
                    // Only adopt a remote active session if we can align selectedGymID safely
                    val currentSelectedGymId = candidate.selectedGymID?.let { TrainingLogSyncMapper.normalizeId(it) }
                    val canAdoptGym = currentSelectedGymId == planGymId ||
                        (TrainingLogSyncMapper.entityKey("preference", "setting:selectedGymID") !in skipEntityKeys)
                    if (canAdoptGym && activeSession != rebuilt) {
                        if (currentSelectedGymId != planGymId) {
                            candidate = candidate.copy(
                                selectedGymID = plan.gym.id,
                                setupGymID = null,
                            )
                            changed = true
                        }
                        activeSession = rebuilt
                        workoutsChanged = true
                    }
                }
            }
        }

        // Also merge newly pulled sets, set tombstones, reviews, and review tombstones for existing
        // workouts that were not re-sent in `payload.workouts`.
        val handledWorkoutIds = payload.workouts.map { it.id.lowercase() }.toSet()
        for ((workoutId, existingHistory) in historyById.entries.toList()) {
            if (workoutId in handledWorkoutIds) continue
            if (workoutId !in pulledSetsByWorkout && !sessionHasTombstonedSet(existingHistory)) continue
            val mergedSets = mergeSetsForSession(workoutId, existingHistory, existingHistory.plan)
            val updated = existingHistory.copy(completed = mergedSets)
            if (updated != existingHistory && updated.isValid) {
                historyById[workoutId] = updated
                workoutsChanged = true
            }
        }
        activeSession?.let { currentActive ->
            val activeId = TrainingLogSyncMapper.normalizeId(currentActive.id)
            if (activeId !in handledWorkoutIds &&
                (activeId in pulledSetsByWorkout || sessionHasTombstonedSet(currentActive))
            ) {
                val mergedSets = mergeSetsForSession(activeId, currentActive, currentActive.plan)
                var updated = currentActive.copy(completed = mergedSets)
                if (updated.preparedSet != null) {
                    val nextPos = updated.next
                    if (nextPos == null || !updated.preparedSet!!.matches(nextPos)) {
                        updated = updated.copy(preparedSet = null)
                    }
                }
                if (updated != currentActive && updated.isValid) {
                    activeSession = updated
                    workoutsChanged = true
                }
            }
        }
        for ((workoutId, review) in reviewsByWorkoutId) {
            if (workoutId in handledWorkoutIds) continue
            val existingHistory = historyById[workoutId] ?: continue
            val updated = existingHistory.withReview(review)
            if (updated != existingHistory && updated.isValid) {
                historyById[workoutId] = updated
                workoutsChanged = true
            }
        }
        if (tombstonedReviewIds.isNotEmpty() || tombstonedReviewWorkoutIds.isNotEmpty()) {
            for ((workoutId, existingHistory) in historyById.entries.toList()) {
                if (existingHistory.review == null || workoutId in reviewsByWorkoutId) continue
                val reviewId = TrainingLogSyncMapper.deterministicReviewId(existingHistory.id)
                if (reviewId in tombstonedReviewIds ||
                    workoutId in tombstonedReviewWorkoutIds ||
                    "review-$workoutId" in tombstonedReviewIds ||
                    workoutId in tombstonedReviewIds
                ) {
                    val cleared = existingHistory.withReview(null)
                    if (cleared != existingHistory && cleared.isValid) {
                        historyById[workoutId] = cleared
                        workoutsChanged = true
                    }
                }
            }
        }

        if (workoutsChanged) {
            val sortedHistory = historyById.values.sortedByDescending { it.finishedAt ?: it.startedAt }
            candidate = candidate.copy(
                active = activeSession,
                history = sortedHistory,
            )
            changed = true
        }

        // --- Preferences (upserts + tombstones) ---
        val appliedPrefRevisions = LinkedHashMap<String, Long>()
        var pulledSelectedGymId: UUID? = null
        for (prefRec in payload.preferences) {
            val key = TrainingLogSyncMapper.entityKey("preference", "${prefRec.scope}:${prefRec.prefKey}")
            recordRev(key, prefRec.revision)
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= prefRec.revision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (prefRec.revision < knownRev) continue

            appliedPrefRevisions[key] = maxOf(appliedPrefRevisions[key] ?: 0L, prefRec.revision)
            if (prefRec.scope == "setting" && prefRec.prefKey == "selectedGymID") {
                val raw = (prefRec.value as? kotlinx.serialization.json.JsonPrimitive)?.content
                if (raw != null) {
                    pulledSelectedGymId = runCatching { UUID.fromString(raw) }.getOrNull()
                }
            }
            val next = applySyncedPreference(candidate, prefRec.scope, prefRec.prefKey, prefRec.value)
            if (next != candidate && next.isValid) {
                candidate = next
                changed = true
            }
        }

        // If this phone had untouched fresh-install defaults and the vault supplied existing
        // gym/settings state, adopt the vault's gym (when no active workout would be interrupted)
        // and clear the untouched-defaults marker.
        if (candidate.hasUntouchedDefaults &&
            (pulledGymIds.isNotEmpty() || payload.preferences.isNotEmpty() || payload.workouts.isNotEmpty())
        ) {
            var adopted = candidate.copy(usesUntouchedDefaults = null)
            if (adopted.active == null) {
                val targetGymId = pulledSelectedGymId?.takeIf { id -> adopted.gyms.any { it.id == id } }
                    ?: pulledGymIds.firstOrNull { id -> adopted.gyms.any { it.id == id } }
                if (targetGymId != null && adopted.selectedGymID != targetGymId) {
                    adopted = adopted.copy(selectedGymID = targetGymId, setupGymID = null)
                }
            }
            if (adopted != candidate && adopted.isValid) {
                candidate = adopted
                changed = true
            }
        }
        for ((key, tombRev) in tombstonesByKey) {
            if (!key.startsWith("preference:") || key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (tombRev < knownRev) continue
            if ((appliedPrefRevisions[key] ?: 0L) > tombRev) continue
            val rawPref = key.removePrefix("preference:")
            val colonIdx = rawPref.indexOf(':')
            if (colonIdx <= 0 || colonIdx >= rawPref.lastIndex) continue
            val scope = rawPref.substring(0, colonIdx)
            val prefKey = rawPref.substring(colonIdx + 1)
            val next = applySyncedPreferenceDeletion(candidate, scope, prefKey)
            if (next != candidate && next.isValid) {
                candidate = next
                changed = true
            }
        }

        // --- Gym tombstones (applied after workouts & preferences so active/selectedGymID updates settle first) ---
        var gymTombstonesChanged = false
        for ((key, tombRev) in tombstonesByKey) {
            if (!key.startsWith("gym:") || key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (tombRev < knownRev) continue
            val id = key.removePrefix("gym:")
            if ((appliedGymRevisions[id] ?: 0L) > tombRev) continue
            val activeGymId = candidate.active?.let { TrainingLogSyncMapper.normalizeId(it.plan.gym.id) }
            if (gymsById.size > 1 && gymsById.containsKey(id) && activeGymId != id) {
                gymsById.remove(id)
                gymTombstonesChanged = true
                var nextSelected = candidate.selectedGymID
                if (nextSelected != null && TrainingLogSyncMapper.normalizeId(nextSelected) == id) {
                    nextSelected = gymsById.values.first().id
                }
                val nextSetup = candidate.setupGymID?.takeUnless { TrainingLogSyncMapper.normalizeId(it) == id }
                val nextTempReturn = candidate.temporaryGymReturnID?.takeUnless { TrainingLogSyncMapper.normalizeId(it) == id }
                candidate = candidate.copy(
                    gyms = gymsById.values.toList(),
                    selectedGymID = nextSelected,
                    setupGymID = nextSetup,
                    temporaryGymReturnID = nextTempReturn,
                )
            }
        }
        if (gymTombstonesChanged) {
            changed = true
        }

        // --- Triage decisions (pulled decisions + defensive tombstones) ---
        val triageByKey = LinkedHashMap<String, TriageDecisionEntry>()
        candidate.triageDecisions?.let { triageByKey.putAll(it) }
        val appliedTriageRevisions = LinkedHashMap<String, Long>()
        var triageChanged = false
        for (triageRec in payload.triageDecisions) {
            val pairKey = triageRec.pairKey.ifBlank { "${triageRec.iosWorkoutId}::${triageRec.androidWorkoutId}" }
            val key = TrainingLogSyncMapper.entityKey("triage_decision", pairKey)
            recordRev(key, triageRec.vaultRevision)
            val tombRev = tombstonesByKey[key]
            if (tombRev != null && tombRev >= triageRec.vaultRevision) continue
            if (key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (triageRec.vaultRevision < knownRev) continue
            val entry = TriageDecisionEntry(
                iosWorkoutId = triageRec.iosWorkoutId,
                androidWorkoutId = triageRec.androidWorkoutId,
                decision = triageRec.decision,
            )
            if (!entry.isValid) continue
            appliedTriageRevisions[pairKey] = maxOf(appliedTriageRevisions[pairKey] ?: 0L, triageRec.vaultRevision)
            if (triageByKey[pairKey] != entry) {
                triageByKey[pairKey] = entry
                triageChanged = true
            }
        }
        for ((key, tombRev) in tombstonesByKey) {
            if (!key.startsWith("triage_decision:") || key in skipEntityKeys) continue
            val knownRev = knownEntityRevisions[key] ?: 0L
            if (tombRev < knownRev) continue
            val pairKey = key.removePrefix("triage_decision:")
            if ((appliedTriageRevisions[pairKey] ?: 0L) > tombRev) continue
            if (triageByKey.remove(pairKey) != null) {
                triageChanged = true
            }
        }
        if (triageChanged) {
            candidate = candidate.copy(triageDecisions = triageByKey.ifEmpty { null })
            changed = true
        }

        val reset = changed && candidate != planned && candidate.isValid
        val next = if (reset) candidate else planned
        if (next !== before) installPull(before, next)
        if (next !== before || summarySessionDeleted) publish {
            if (summarySessionDeleted && completedSummarySessionID == summaryId) completedSummarySessionID = null
            if (log === next) {
                if (planned !== before && planned.dayPlanOverride != null) lighterSwap = null
                syncRestActivity()
                if (reset && log.active == null && !hasCustomizedDraft) resetDraft()
            }
            bumpRevision()
        }

        return updatedRevisions
    }

    private fun applySyncedPreference(
        current: TrainingLog,
        scope: String,
        prefKey: String,
        value: kotlinx.serialization.json.JsonElement,
    ): TrainingLog = runCatching {
        when (scope) {
            "setting" -> when (prefKey) {
                "selectedGymID" -> {
                    val id = UUID.fromString(
                        (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return current,
                    )
                    if (current.active == null && current.gyms.any { it.id == id }) {
                        current.copy(selectedGymID = id, setupGymID = null)
                    } else {
                        current
                    }
                }
                "defaultSplit", "default_split" -> {
                    val raw = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return current
                    val s = Split.entries.firstOrNull { it.rawValue == raw } ?: return current
                    current.copy(defaultSplit = s)
                }
                "minutes" -> {
                    val mins = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
                        ?: return current
                    if (mins in VALID_WORKOUT_MINUTES) current.copy(minutes = mins) else current
                }
                "variability" -> {
                    val v = HearthJson.decodeFromJsonElement(GenerationVariability.serializer(), value)
                    current.copy(variability = if (v == GenerationVariability.balanced) null else v)
                }
                "goal" -> {
                    val g = HearthJson.decodeFromJsonElement(TrainingGoal.serializer(), value)
                    current.copy(goal = if (g == TrainingGoal.balanced) null else g)
                }
                "trainingDaysPerWeek" -> {
                    val d = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
                        ?: return current
                    if (d in TrainingSetup.dayOptions) current.copy(trainingDaysPerWeek = d) else current
                }
                "startWithSuggestions" -> {
                    val flag = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()
                        ?: return current
                    current.copy(startWithSuggestions = flag)
                }
                "restAlertsEnabled" -> {
                    val flag = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()
                        ?: return current
                    current.copy(restAlertsEnabled = if (flag) null else false)
                }
                "anchorHeavyBarbellFirst" -> {
                    val flag = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()
                        ?: return current
                    current.copy(anchorHeavyBarbellFirst = if (flag) null else false)
                }
                else -> current
            }
            "exercise_pref", "exercise" -> {
                val ex = Exercise.entries.firstOrNull { it.rawValue == prefKey } ?: return current
                val raw = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return current
                val pref = Preference.entries.firstOrNull { it.rawValue == raw } ?: return current
                current.copy(preferences = current.preferences + (ex to pref))
            }
            "exercise_note" -> {
                val ex = Exercise.entries.firstOrNull { it.rawValue == prefKey } ?: return current
                val note = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return current
                val notes = (current.preferenceNotes ?: emptyMap()).toMutableMap()
                if (note.isBlank()) notes.remove(ex) else notes[ex] = note
                current.copy(preferenceNotes = notes.ifEmpty { null })
            }
            "loading_scheme" -> {
                val ex = Exercise.entries.firstOrNull { it.rawValue == prefKey } ?: return current
                val scheme = HearthJson.decodeFromJsonElement(LoadingScheme.serializer(), value)
                val map = (current.loadingSchemes ?: emptyMap()) + (ex to scheme)
                current.copy(loadingSchemes = map)
            }
            "weekly_goal" -> {
                val group = TrainingGroup.splitGroups.firstOrNull { it.rawValue == prefKey } ?: return current
                val target = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
                    ?: return current
                if (target in 1..100) current.copy(weeklyGoal = current.weeklyGoal + (group to target)) else current
            }
            "paused_day" -> {
                val method = TrainingMethod.entries.firstOrNull { it.rawValue == prefKey } ?: return current
                val raw = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return current
                val splitVal = Split.entries.firstOrNull { it.rawValue == raw } ?: return current
                if (splitVal in method.days) {
                    current.copy(pausedDays = (current.pausedDays ?: emptyMap()) + (method to splitVal))
                } else {
                    current
                }
            }
            "recovery_override" -> {
                val muscle = Muscle.entries.firstOrNull { it.rawValue == prefKey } ?: return current
                val ov = HearthJson.decodeFromJsonElement(ManualRecoveryOverride.serializer(), value)
                if (ov.isValid) {
                    current.copy(recoveryOverrides = (current.recoveryOverrides ?: emptyMap()) + (muscle to ov))
                } else {
                    current
                }
            }
            "strength_profile" -> {
                val profile = HearthJson.decodeFromJsonElement(StrengthProfile.serializer(), value)
                if (profile.isValid) current.copy(strengthProfile = profile) else current
            }
            "coach_priority" -> {
                val priority = HearthJson.decodeFromJsonElement(CoachPriority.serializer(), value)
                if (priority.isValid) current.copy(coachPriority = priority) else current
            }
            else -> current
        }
    }.getOrDefault(current)

    private fun applySyncedPreferenceDeletion(
        current: TrainingLog,
        scope: String,
        prefKey: String,
    ): TrainingLog = when (scope) {
        "setting" -> when (prefKey) {
            "selectedGymID" -> if (current.active == null) current.copy(selectedGymID = null) else current
            "defaultSplit", "default_split" -> current.copy(defaultSplit = Split.full)
            "minutes" -> current.copy(minutes = 30)
            "variability" -> current.copy(variability = null)
            "goal" -> current.copy(goal = null)
            "trainingDaysPerWeek" -> current.copy(trainingDaysPerWeek = null)
            "startWithSuggestions" -> current.copy(startWithSuggestions = null)
            "restAlertsEnabled" -> current.copy(restAlertsEnabled = null)
            "anchorHeavyBarbellFirst" -> current.copy(anchorHeavyBarbellFirst = null)
            else -> current
        }
        "exercise_pref", "exercise" -> {
            val ex = Exercise.entries.firstOrNull { it.rawValue == prefKey } ?: return current
            if (ex !in current.preferences) current else current.copy(preferences = current.preferences - ex)
        }
        "exercise_note" -> {
            val ex = Exercise.entries.firstOrNull { it.rawValue == prefKey } ?: return current
            val existing = current.preferenceNotes ?: return current
            if (ex !in existing) current else current.copy(preferenceNotes = (existing - ex).ifEmpty { null })
        }
        "loading_scheme" -> {
            val ex = Exercise.entries.firstOrNull { it.rawValue == prefKey } ?: return current
            val existing = current.loadingSchemes ?: return current
            if (ex !in existing) current else current.copy(loadingSchemes = (existing - ex).ifEmpty { null })
        }
        "weekly_goal" -> {
            val group = TrainingGroup.splitGroups.firstOrNull { it.rawValue == prefKey } ?: return current
            if (current.weeklyGoal[group] == 12) current else current.copy(weeklyGoal = current.weeklyGoal + (group to 12))
        }
        "paused_day" -> {
            val method = TrainingMethod.entries.firstOrNull { it.rawValue == prefKey } ?: return current
            val existing = current.pausedDays ?: return current
            if (method !in existing) current else current.copy(pausedDays = (existing - method).ifEmpty { null })
        }
        "recovery_override" -> {
            val muscle = Muscle.entries.firstOrNull { it.rawValue == prefKey } ?: return current
            val existing = current.recoveryOverrides ?: return current
            if (muscle !in existing) current else current.copy(recoveryOverrides = (existing - muscle).ifEmpty { null })
        }
        "strength_profile" -> current.copy(strengthProfile = null)
        "coach_priority" -> current.copy(coachPriority = null)
        else -> current
    }

    fun canUseLighterPlan(readiness: Int?, day: LocalDate): Boolean =
        readiness in 0..54 && day == today() && followsRotation && canReplanForHealth &&
            !loadFailed && completedSummarySessionID == null && split != Split.light && exercises.isNotEmpty()

    /** Explicit Today action only. Recheck the live draft, even after a preview. */
    fun useLighterPlan(readiness: Int?, day: LocalDate): Boolean {
        if (!canUseLighterPlan(readiness, day)) return false
        val original = LighterSwap(day, split, exercises, minutes)
        val gym = log.gym ?: return false
        if (log.planner(gym, Split.light, minutes, now(), recoveryActivities).exercises().isEmpty()) return false
        switchTo(Split.light)
        lighterSwap = original
        bumpRevision()
        return true
    }

    val canUndoLighterPlan: Boolean
        get() = lighterSwap?.day == today() && split == Split.light && canReplanForHealth

    fun undoLighterPlan(): Boolean {
        val original = lighterSwap ?: return false
        if (!canUndoLighterPlan) return false
        lighterSwap = null
        split = original.split
        exercises = original.lifts
        minutes = original.minutes
        followsRotation = true
        updateSuggestions()
        bumpRevision()
        return true
    }

    fun expireLighterPlan() {
        val applied = lighterSwap ?: return
        if (applied.day != today() && canReplanForHealth) resetDraft()
    }

    fun resumeRotation() {
        switchTo(nextDay)
        followsRotation = true
        bumpRevision()
    }

    fun switchTo(value: Split) {
        if (log.dayPlanOverride != null && log.active == null && !loadFailed) {
            clearDayPlanOverride()
        }
        lighterSwap = null
        completedSummarySessionID = null
        followsRotation = false
        minutes = log.minutes
        if (isReplay || (value == Split.light) != (split == Split.light)) {
            loads = emptyMap()
        }
        isReplay = false
        activeRoutineName = null
        replaySourceID = null
        routineSets = LinkedHashMap()
        routineUnconfirmed = LinkedHashSet()
        draftSupersets = emptyMap()
        draftCustomized = false
        split = value
        held = emptySet()
        refresh()
    }

    fun setDuration(minutes: Int) {
        if (log.active != null || minutes !in setOf(20, 30, 45, 60) || minutes == this.minutes) return
        previousLineup = null
        if (hasCustomizedDraft) {
            // A time limit can change rest, never the chosen lifts or rotation.
            this.minutes = minutes
            draftCustomized = true
            bumpRevision()
        } else if (save { it.copy(minutes = minutes) }) {
            this.minutes = minutes
            refresh()
        }
    }

    fun setLoadingScheme(scheme: LoadingScheme, forExercise: Exercise): Boolean {
        if (!save { it.withLoadingScheme(scheme, forExercise) }) return false
        previousLineup = null
        routineSets.remove(forExercise)
        routineUnconfirmed.remove(forExercise)
        updateSuggestions()
        bumpRevision()
        return true
    }

    fun setGoal(goal: TrainingGoal): Boolean {
        if (!save { it.withGoal(goal) }) return false
        updateSuggestions()
        bumpRevision()
        return true
    }

    fun setPreference(
        preference: Preference,
        forExercise: Exercise,
        note: String? = null,
        keepOrder: Boolean = false,
    ): Boolean {
        val previous = log.preferences[forExercise] ?: Preference.neutral
        if (!save { it.withPreference(preference, forExercise, note) }) return false
        if (previous == preference || log.active != null) return true
        if (hasCustomizedDraft) {
            // Ratings affect the next plan. Excluding a lift removes only that
            // lift, and Undo must never bring it back into a different lineup.
            if (preference != Preference.excluded) return true
            previousLineup = null
            if (forExercise !in exercises) {
                bumpRevision()
                return true
            }
            if (exercises.size > 1) return removeDraftExercise(forExercise)
            if (isReplay) {
                resetDraft()
                return true
            }
        }
        if (!keepOrder || preference == Preference.excluded || previous == Preference.excluded) {
            refresh()
        } else {
            bumpRevision()
        }
        return true
    }

    private fun rememberLineup(label: String) {
        previousLineup = LineupChange(
            label = label,
            minutes = minutes,
            exercises = exercises,
            held = held,
            variation = variation,
            customized = draftCustomized,
            sets = routineSets.toMap(),
            unconfirmed = routineUnconfirmed.toSet(),
            supersets = draftSupersets,
        )
    }

    fun undoLineupChange() {
        val previous = previousLineup ?: return
        if (log.active != null) return
        minutes = previous.minutes
        exercises = previous.exercises
        held = previous.held
        variation = previous.variation
        draftCustomized = previous.customized
        routineSets = previous.sets.toMutableMap()
        routineUnconfirmed = previous.unconfirmed.toMutableSet()
        draftSupersets = previous.supersets
        previousLineup = null
        updateSuggestions()
        bumpRevision()
    }

    fun replace(old: Exercise, withAlternative: Exercise) {
        val index = exercises.indexOf(old)
        if (index < 0 || planner?.replacements(old, exercises)?.contains(withAlternative) != true) return
        rememberLineup("Swapped for today")
        val updated = exercises.toMutableList()
        updated[index] = withAlternative
        exercises = updated
        routineSets.remove(old)
        routineUnconfirmed.remove(old)
        val removedSuperset = draftSupersets[old]
        if (removedSuperset != null) {
            draftSupersets = draftSupersets.filter { (key, id) -> key != old && id != removedSuperset }
        }
        draftCustomized = true
        if (old in held) {
            held = (held - old) + withAlternative
        }
        updateSuggestions()
        bumpRevision()
    }

    fun toggleHold(lift: Exercise) {
        if (lift !in exercises) return
        previousLineup = null
        held = if (lift in held) held - lift else held + lift
        bumpRevision()
    }

    private val keptSlots: Map<Int, Exercise>
        get() {
            val map = LinkedHashMap<Int, Exercise>()
            exercises.forEachIndexed { index, lift ->
                if (lift in held) map[index] = lift
            }
            return map
        }

    fun shuffle() {
        val currentPlanner = planner ?: return
        val fixed = keptSlots
        var nextVariation = variation
        repeat(currentPlanner.candidates.size) {
            nextVariation += 1
            val candidates = currentPlanner.exercises(variation = nextVariation, keeping = fixed)
            if (candidates != exercises) {
                rememberLineup(if (held.isEmpty()) "New mix for today" else "Kept your pinned lifts")
                variation = nextVariation
                exercises = candidates
                held = held.intersect(exercises.toSet())
                draftSupersets = emptyMap()
                draftCustomized = true
                updateSuggestions()
                bumpRevision()
                return
            }
        }
        // A strong preference or recent training can otherwise make every
        // rotation identical. Let the explicit Mix action change an open slot.
        for (lift in exercises.asReversed()) {
            if (lift !in held) {
                val other = currentPlanner.replacements(lift, exercises).firstOrNull()
                if (other != null) {
                    replace(lift, other)
                    return
                }
            }
        }
        _message = if (held.isEmpty()) {
            "No other combination fits this gym and split."
        } else {
            "Release a held lift to mix in another exercise."
        }
        bumpRevision()
    }

    private fun refresh() {
        previousLineup = null
        priorGym = null
        variation = 0
        isReplay = false
        activeRoutineName = null
        replaySourceID = null
        routineSets = LinkedHashMap()
        routineUnconfirmed = LinkedHashSet()
        draftSupersets = emptyMap()
        pendingHealthReplan = false
        exercises = plannedLineup
        held = held.intersect(exercises.toSet())
        updateSuggestions()
        bumpRevision()
    }

    private fun resetDraft() {
        lighterSwap = null
        isReplay = false
        activeRoutineName = null
        replaySourceID = null
        routineSets = LinkedHashMap()
        routineUnconfirmed = LinkedHashSet()
        draftSupersets = emptyMap()
        draftCustomized = false
        pendingHealthReplan = false
        loads = emptyMap()
        held = emptySet()
        minutes = log.minutes
        followsRotation = true
        split = nextDay
        refresh()
    }

    private fun updateSuggestions() {
        val next = LinkedHashMap<Exercise, WeightSuggestion>()
        val gym = log.gym
        if (gym != null) {
            val timestamp = now()
            for (lift in exercises) {
                val suggestion = log.suggestion(
                    lift,
                    gym,
                    light = split == Split.light,
                    preserving = routineSets[lift],
                    at = timestamp,
                )
                if (suggestion != null) {
                    next[lift] = suggestion
                }
            }
        }
        suggestions = next
    }

    fun useWeights(values: Map<Exercise, Double>) {
        val gym = log.gym ?: return
        val updatedLoads = loads.toMutableMap()
        var changed = false
        for ((exercise, value) in values) {
            if (gym.allowsLoad(value, exercise)) {
                previousLineup = null
                updatedLoads[exercise] = value
                draftCustomized = true
                changed = true
            }
        }
        if (changed) {
            loads = updatedLoads
            bumpRevision()
        }
    }

    /**
     * Only stage a draft. The current gym, saved split, original session and
     * defaults stay untouched, even when this is a partial workout.
     */
    fun replay(session: TrainingSession): Boolean {
        val gym = log.gym ?: return false
        if (log.active != null || log.history.none { it.id == session.id }) return false
        val draft = SessionReplay(session, gym, log.preferences)
        if (draft.exercises.isEmpty()) return false
        completedSummarySessionID = null
        exercises = draft.exercises
        loads = draft.loads
        isReplay = true
        activeRoutineName = null
        previousLineup = null
        priorGym = null
        replaySourceID = session.id
        routineSets = LinkedHashMap()
        routineUnconfirmed = LinkedHashSet()
        draftSupersets = draft.supersetIDs
        draftCustomized = true
        split = session.plan.split
        minutes = session.plan.minutes
        held = emptySet()
        variation = 0
        updateSuggestions()
        bumpRevision()
        return true
    }

    fun saveCurrentDraftAsRoutine(
        name: String,
        pinned: Set<Exercise>? = null,
        defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
    ): Boolean {
        val routine = draftRoutine(name = name, pinned = pinned, defaultMode = defaultMode) ?: return false
        return save { it.savingRoutine(routine) }
    }

    private fun draftRoutine(
        name: String,
        pinned: Set<Exercise>? = null,
        defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
    ): SavedRoutine? {
        val gym = log.gym ?: return null
        if (exercises.isEmpty()) return null
        val unconfirmed = LinkedHashSet<Exercise>()
        val rawLifts = exercises.mapNotNull { exercise ->
            // Omit automatically generated dumbbell hero warm-ups when saving base
            // routine sets (preserving intentionally authored warm-ups in routineSets);
            // hero warm-ups are regenerated during adaptation/preview based on Slot 1.
            val exact = preview(exercise, includeHeroWarmup = false)
            val base: PlannedLift? = if (exact != null) {
                exact
            } else {
                val range = gym.range(exercise)
                if (range != null) {
                    unconfirmed.add(exercise)
                    val custom = routineSets[exercise]
                    if (custom != null) {
                        PlannedLift(
                            exercise = exercise,
                            sets = custom.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) },
                        )
                    } else {
                        val fallback = runCatching {
                            PlannedLift.build(
                                exercise,
                                gym,
                                range.minimum,
                                split == Split.light,
                                scheme = log.loadingScheme(exercise),
                                history = log.history,
                                goal = log.effectiveGoal,
                                heroWarmup = false,
                            )
                        }.getOrNull()
                        val template = fallback?.sets
                            ?: listOf(SetTarget(load = 0.0, reps = if (split == Split.light) 6 else 10))
                        PlannedLift(
                            exercise = exercise,
                            sets = template.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) },
                        )
                    }
                } else {
                    runCatching {
                        PlannedLift.build(
                            exercise,
                            gym,
                            null,
                            split == Split.light,
                            scheme = log.loadingScheme(exercise),
                            history = log.history,
                            goal = log.effectiveGoal,
                        )
                    }.getOrNull()
                }
            }
            base?.copy(supersetID = draftSupersets[exercise])
        }
        val lifts = normalizeSupersetPairs(rawLifts)
        if (lifts.size != exercises.size) return null
        return SavedRoutine.from(
            name = name,
            lifts = lifts,
            gym = gym,
            split = split,
            minutes = minutes,
            pinned = pinned ?: held,
            unconfirmedWeights = unconfirmed,
            defaultMode = defaultMode,
            updatedAt = now(),
        )
    }

    fun saveSessionAsRoutine(
        session: TrainingSession,
        name: String,
        pinned: Set<Exercise> = emptySet(),
        defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
    ): Boolean {
        if (log.history.none { it.id == session.id }) return false
        val routine = SavedRoutine.from(
            name = name,
            session = session,
            pinned = pinned,
            defaultMode = defaultMode,
            updatedAt = now(),
        )
        return save { it.savingRoutine(routine) }
    }

    fun updateRoutine(routine: SavedRoutine): Boolean {
        val updated = routine.copy(updatedAt = now())
        return save { it.savingRoutine(updated) }
    }

    fun deleteRoutine(id: UUID): Boolean = save { it.deletingRoutine(id) }

    fun recoverySnapshot(): Map<Muscle, Int> =
        log.recovery(now(), recoveryActivities)

    fun adaptRoutine(
        routine: SavedRoutine,
        mode: RoutineReloadMode,
        overrides: Map<UUID, Exercise> = emptyMap(),
        recovery: Map<Muscle, Int>? = null,
    ): RoutineAdaptation? {
        val gym = log.gym ?: return null
        return RoutineAdapter.adapt(
            routine,
            gym,
            log,
            mode,
            overrides = overrides,
            recovery = recovery ?: recoverySnapshot(),
            at = now(),
        )
    }

    /**
     * Stage an approved routine adaptation onto Today without modifying the saved routine,
     * active workout, training split rotation, or workout history.
     */
    fun applyRoutine(adaptation: RoutineAdaptation): Boolean {
        if (adaptation.targetGym != log.gym) return false
        return stage(adaptation, changingGym = false)
    }

    fun applyGymChange(change: GymChange, adaptation: RoutineAdaptation): Boolean {
        if (change.source != log.gym ||
            change.target != adaptation.targetGym ||
            change.draft != adaptation.routine ||
            split != change.draft.split ||
            minutes != change.draft.minutes
        ) {
            return false
        }
        val current = draftRoutine(name = activeRoutineName ?: split.rawValue) ?: return false
        if (!current.hasSameLineup(change.original)) return false
        if (!stage(adaptation, changingGym = true)) return false
        draftRoutine(name = change.original.name)?.let { adapted ->
            priorGym = PriorGymState(change.source.id, change.original, adapted)
        }
        return true
    }

    private fun stage(adaptation: RoutineAdaptation, changingGym: Boolean): Boolean {
        if (log.active != null) return false
        val gym = adaptation.targetGym
        val seen = LinkedHashSet<Exercise>()
        val rawPlanned = mutableListOf<PlannedLift>()
        val confirmedLoads = LinkedHashMap<Exercise, Double>()
        val unconfirmed = LinkedHashSet<Exercise>()
        val baseRoutineSets = LinkedHashMap<Exercise, List<SetTarget>>()

        for (lift in adaptation.lifts) {
            val exercise = lift.exercise
            if (exercise == null) {
                if (lift.sets.isNotEmpty() || lift.topLoad != null) return false
                continue
            }
            if (lift.sets.isEmpty() ||
                !seen.add(exercise) ||
                !gym.supports(exercise) ||
                log.preferences[exercise] == Preference.excluded ||
                (adaptation.routine.split == Split.light && exercise.heavy)
            ) {
                return false
            }
            for (set in lift.sets) {
                if (set.reps !in 1..999 || !gym.allowsLoad(set.load, exercise)) {
                    return false
                }
            }
            val topLoad = lift.topLoad
            if (topLoad != null) {
                if (!gym.allowsLoad(topLoad, exercise)) return false
                confirmedLoads[exercise] = topLoad
            } else if (lift.original.weightUnconfirmed == true) {
                unconfirmed.add(exercise)
            }
            // Keep base sets without an auto-generated dumbbell hero warm-up so
            // hero warm-ups reconcile cleanly in both directions on reorder, while
            // preserving intentionally saved warm-ups verbatim.
            val wasGeneratedHeroWarmup = exercise.isDumbbellHero &&
                lift.original.sets.none { it.isWarmup } &&
                lift.sets.any { it.isWarmup }
            baseRoutineSets[exercise] = if (wasGeneratedHeroWarmup) {
                lift.sets.filterNot { it.isWarmup }
            } else {
                lift.sets
            }
            rawPlanned.add(
                PlannedLift(
                    exercise = exercise,
                    sets = lift.sets,
                    supersetID = lift.original.supersetID,
                ),
            )
        }
        if (rawPlanned.isEmpty()) return false
        val planned = normalizeSupersetPairs(rawPlanned)
        // Validate every row before persisting a gym. A failed write leaves the draft alone.
        if (changingGym && !save { it.savingGym(gym) }) return false

        completedSummarySessionID = null
        exercises = planned.map { it.exercise }
        loads = confirmedLoads
        routineSets = baseRoutineSets
        routineUnconfirmed = unconfirmed
        draftSupersets = planned.mapNotNull { lift ->
            lift.supersetID?.let { lift.exercise to it }
        }.toMap()
        held = adaptation.keptPinned
        previousLineup = null
        priorGym = null
        if (!changingGym) {
            isReplay = true
            activeRoutineName = adaptation.routine.name
            replaySourceID = null
        }
        draftCustomized = true
        split = adaptation.routine.split
        minutes = adaptation.routine.minutes
        variation = 0
        updateSuggestions()
        bumpRevision()
        return true
    }

    val eligibleDraftAdditions: List<Exercise>
        get() {
            val gym = log.gym ?: return emptyList()
            val existing = exercises.toSet()
            return Exercise.entries.filter { lift ->
                lift !in existing &&
                    gym.supports(lift) &&
                    log.preferences[lift] != Preference.excluded &&
                    !(split == Split.light && lift.heavy)
            }
        }

    fun addDraftExercise(exercise: Exercise, topLoad: Double? = null): Boolean {
        val gym = log.gym ?: return false
        if (log.active != null || exercise !in eligibleDraftAdditions) return false
        if (topLoad != null) {
            if (!gym.allowsLoad(topLoad, exercise)) {
                _message = TrainingError.invalidLoad.errorDescription
                bumpRevision()
                return false
            }
            loads = loads + (exercise to topLoad)
        }
        previousLineup = null
        exercises = exercises + exercise
        draftCustomized = true
        updateSuggestions()
        bumpRevision()
        return true
    }

    fun removeDraftExercise(exercise: Exercise): Boolean {
        if (log.active != null || exercises.size <= 1) return false
        val index = exercises.indexOf(exercise)
        if (index < 0) return false
        previousLineup = null
        exercises = exercises.toMutableList().apply { removeAt(index) }
        routineSets.remove(exercise)
        routineUnconfirmed.remove(exercise)
        loads = loads - exercise
        held = held - exercise
        val removedSuperset = draftSupersets[exercise]
        if (removedSuperset != null) {
            draftSupersets = draftSupersets.filter { (key, id) -> key != exercise && id != removedSuperset }
        }
        draftCustomized = true
        updateSuggestions()
        bumpRevision()
        return true
    }

    /**
     * A pair moves as one block, even when the lifter taps its second row.
     */
    fun draftGroup(containing: Exercise): List<Exercise> {
        val id = draftSupersets[containing] ?: return listOf(containing)
        return exercises.filter { draftSupersets[it] == id }
    }

    fun moveDraftExercise(from: Int, to: Int): Boolean {
        if (log.active != null ||
            from !in exercises.indices ||
            to !in exercises.indices ||
            from == to
        ) {
            return false
        }
        val moving = draftGroup(exercises[from])
        val target = draftGroup(exercises[to])
        val remaining = exercises.filter { it !in moving }.toMutableList()
        val anchor = remaining.indexOfFirst { it in target }
        if (anchor < 0) return false
        val insertion = if (from < to) anchor + target.size else anchor
        remaining.addAll(insertion, moving)
        val label = if (moving.size == 2) {
            "Superset moved to the top"
        } else {
            "${exercises[from].title} is first"
        }
        rememberLineup(if (insertion == 0) label else "Reordered lifts")
        exercises = remaining
        draftCustomized = true
        bumpRevision()
        return true
    }

    fun saveCustomRoutine(
        name: String,
        split: Split,
        minutes: Int,
        exercises: List<Exercise>,
        pinned: Set<Exercise> = emptySet(),
        defaultMode: RoutineReloadMode = RoutineReloadMode.adapt,
    ): SavedRoutine? {
        val gym = log.gym ?: return null
        if (exercises.isEmpty() ||
            exercises.toSet().size != exercises.size ||
            !exercises.all { gym.supports(it) && !(split == Split.light && it.heavy) }
        ) {
            return null
        }
        val light = split == Split.light
        val unconfirmed = LinkedHashSet<Exercise>()
        val lifts = exercises.mapNotNull { exercise ->
            val range = gym.range(exercise)
            if (range != null) {
                unconfirmed.add(exercise)
                val fallback = runCatching {
                    PlannedLift.build(
                        exercise,
                        gym,
                        range.minimum,
                        light,
                        scheme = log.loadingScheme(exercise),
                        history = log.history,
                        goal = log.effectiveGoal,
                        heroWarmup = Planner.usesDumbbellHeroWarmup(exercise, exercises, split),
                    )
                }.getOrNull()
                val template = fallback?.sets
                    ?: listOf(SetTarget(load = 0.0, reps = if (light) 6 else 10))
                PlannedLift(
                    exercise = exercise,
                    sets = template.map { SetTarget(load = 0.0, reps = it.reps, isWarmup = it.isWarmup) },
                )
            } else {
                runCatching {
                    PlannedLift.build(
                        exercise,
                        gym,
                        null,
                        light,
                        scheme = log.loadingScheme(exercise),
                        history = log.history,
                        goal = log.effectiveGoal,
                    )
                }.getOrNull()
            }
        }
        if (lifts.size != exercises.size) return null
        val routine = SavedRoutine.from(
            name = name,
            lifts = lifts,
            gym = gym,
            split = split,
            minutes = minutes,
            pinned = pinned.intersect(exercises.toSet()),
            unconfirmedWeights = unconfirmed,
            defaultMode = defaultMode,
            updatedAt = now(),
        )
        if (!routine.isValid || !save { it.savingRoutine(routine) }) return null
        return routine
    }

    fun start() {
        if (lighterSwap != null && lighterSwap?.day != today() && canReplanForHealth) {
            expireLighterPlan()
            return
        }
        val currentPlanner = planner ?: return
        val gym = log.gym ?: return
        try {
            val hasOutOfSplit = !currentPlanner.candidates.toSet().containsAll(exercises)
            val plan: WorkoutPlan = if (routineSets.isEmpty() && !isReplay && !hasOutOfSplit && draftSupersets.isEmpty()) {
                val resolvedLoads = exercises.mapNotNull { lift ->
                    proposedLoad(lift)?.let { lift to it }
                }.toMap()
                currentPlanner.makePlan(
                    exercises = exercises,
                    loads = resolvedLoads,
                    schemes = log.loadingSchemes ?: emptyMap(),
                    history = log.history,
                    goal = log.effectiveGoal,
                )
            } else {
                val rawLifts = exercises.map { exercise ->
                    if (!gym.supports(exercise) ||
                        log.preferences[exercise] == Preference.excluded ||
                        (split == Split.light && exercise.heavy)
                    ) {
                        throw TrainingException(TrainingError.unsupported)
                    }
                    val lift = preview(exercise) ?: PlannedLift.build(
                        exercise,
                        gym,
                        proposedLoad(exercise),
                        split == Split.light,
                        scheme = log.loadingScheme(exercise),
                        history = log.history,
                        goal = log.effectiveGoal,
                        heroWarmup = Planner.usesDumbbellHeroWarmup(exercise, exercises, split),
                    )
                    lift.copy(supersetID = draftSupersets[exercise])
                }
                if (rawLifts.isEmpty()) throw TrainingException(TrainingError.emptyPlan)
                val lifts = normalizeSupersetPairs(rawLifts)
                val isCustom = !isReplay && (hasOutOfSplit || routineSets.isNotEmpty() || draftSupersets.isNotEmpty())
                WorkoutPlan(
                    gym = gym,
                    split = split,
                    minutes = minutes,
                    lifts = lifts,
                    isReplay = if (isReplay) true else null,
                    isCustom = if (isCustom) true else null,
                )
            }
            beginPlan(plan)
        } catch (e: Exception) {
            _message = e.message
            bumpRevision()
        }
    }

    fun startEmpty(): Boolean {
        val gym = log.gym ?: return false
        if (log.active != null) return false
        return beginPlan(WorkoutPlan(gym, Split.full, log.minutes, emptyList(), isCustom = true))
    }

    private fun beginPlan(plan: WorkoutPlan): Boolean {
        if (!save { it.beginning(plan, now()) }) return false
        // Starting from a guide can remove Today and its sheet together.
        completedSummarySessionID = null
        draftSheetCount = 0
        pendingHealthReplan = false
        bumpRevision()
        return true
    }

    fun end(showSummary: Boolean = false) {
        val activeID = log.active?.id
        val hasLogged = log.active?.completed?.isNotEmpty() == true
        if (save { it.ending(now()) }) {
            resetDraft()
            if (showSummary && hasLogged && activeID != null && log.history.any { it.id == activeID }) {
                completedSummarySessionID = activeID
                bumpRevision()
            }
        }
    }

    val eligibleActiveAdditions: List<Exercise>
        get() {
            val active = log.active ?: return emptyList()
            val existing = active.plan.lifts.map { it.exercise }.toSet()
            return Exercise.entries.filter { lift ->
                lift !in existing &&
                    active.plan.gym.supports(lift) &&
                    log.preferences[lift] != Preference.excluded &&
                    !(active.plan.split == Split.light && lift.heavy)
            }
        }

    fun addActiveLift(exercise: Exercise, topLoad: Double? = null, replacing: Exercise? = null): Boolean {
        val active = log.active ?: return false
        val gym = active.plan.gym
        val resolvedLoad: Double? = if (gym.range(exercise) != null) {
            if (topLoad == null) {
                _message = TrainingError.invalidLoad.errorDescription
                bumpRevision()
                return false
            }
            topLoad
        } else {
            topLoad ?: 0.0
        }
        return try {
            val lift = PlannedLift.build(
                exercise,
                gym,
                resolvedLoad,
                active.plan.split == Split.light,
                scheme = log.loadingScheme(exercise),
                history = log.history,
                goal = log.effectiveGoal,
            )
            save { log ->
                if (replacing == null) log.addingActiveLift(lift)
                else {
                    val current = log.active?.takeIf { it.id == active.id }
                        ?: throw TrainingException(TrainingError.staleSet)
                    if (log.preferences[exercise] == Preference.excluded) throw TrainingException(TrainingError.unsupported)
                    log.copy(active = current.swappingLift(replacing, lift))
                }
            }
        } catch (e: Exception) {
            _message = e.message
            bumpRevision()
            false
        }
    }

    fun removeActiveLift(at: Int): Boolean = save { it.removingActiveLift(at) }

    fun moveActiveLift(from: Int, to: Int): Boolean = save { it.movingActiveLift(from, to) }

    fun toggleActiveSuperset(at: Int): Boolean = save { it.togglingActiveSuperset(at) }

    val csvExport: String get() = CSVExporter.export(log)

    val jsonExport: String get() = String(LocalLog.encode(log), Charsets.UTF_8)

    fun inspectImport(from: File): LogImportPreview {
        if (from.length() > LogImportPreview.maxImportBytes.toLong()) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        val data = from.inputStream().use { input ->
            readUpTo(input, LogImportPreview.maxImportBytes + 1)
        }
        if (data.size > LogImportPreview.maxImportBytes) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        return LogImportPreview.inspect(data)
    }

    fun inspectImport(input: InputStream): LogImportPreview {
        val data = readUpTo(input, LogImportPreview.maxImportBytes + 1)
        if (data.size > LogImportPreview.maxImportBytes) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        return LogImportPreview.inspect(data)
    }

    fun inspectImport(data: ByteArray): LogImportPreview {
        if (data.size > LogImportPreview.maxImportBytes) {
            throw TrainingException(TrainingError.incompatibleFile)
        }
        return LogImportPreview.inspect(data)
    }

    fun applyImport(preview: LogImportPreview): Boolean {
        if (log.active != null) {
            _message = TrainingError.active.errorDescription
            bumpRevision()
            return false
        }
        // Restoring a backup must never opt this device into Health access.
        val imported = preview.log.copy(health = null)
        if (!save { imported }) return false
        completedSummarySessionID = null
        clearHealthData()
        resetDraft()
        return true
    }

    fun replayOnboarding(): Boolean {
        if (log.active != null) {
            _message = TrainingError.active.errorDescription
            bumpRevision()
            return false
        }
        if (!save { it.beginningSetup() }) return false
        completedSummarySessionID = null
        resetDraft()
        return true
    }

    private fun clearHealthData() {
        health.invalidateForLogReplacement()
        try {
            ImportedReviews.erase(logURL)
        } catch (_: Exception) {
            _message = "The log was replaced, but the old health reviews couldn’t be erased. Unlock your device and try again."
            bumpRevision()
        }
    }

    fun resetAllLocalData(): Boolean {
        if (log.active != null) {
            _message = TrainingError.active.errorDescription
            bumpRevision()
            return false
        }
        if (!save { TrainingLog() }) return false
        completedSummarySessionID = null
        clearHealthData()
        resetDraft()
        return true
    }

    // --- Coach Extensions ---

    val coachDate: Instant get() = now()

    private val plannedLineup: List<Exercise>
        get() {
            val currentPlanner = planner ?: return emptyList()
            val fixedSlots = keptSlots
            val generated = currentPlanner.exercises(keeping = fixedSlots)
            val priority = log.coachPriority ?: return generated
            if (priority.split != split ||
                priority.exercise in held ||
                priority.exercise !in currentPlanner.candidates ||
                generated.firstOrNull() == priority.exercise
            ) {
                return generated
            }
            val slot = generated.indices.firstOrNull { it > 0 && fixedSlots[it] == null }
                ?: return generated
            // Leave the opening lift and pins in place. Move a later accessory
            // forward without reranking the rest of the session.
            val from = generated.indexOf(priority.exercise)
            if (from >= 0) {
                val reordered = generated.toMutableList()
                val free = (slot..from).filter { fixedSlots[it] == null }
                for (pair in free.zipWithNext().asReversed()) {
                    val tmp = reordered[pair.first]
                    reordered[pair.first] = reordered[pair.second]
                    reordered[pair.second] = tmp
                }
                return reordered
            }
            val fixed = fixedSlots.toMutableMap()
            generated.firstOrNull()?.let { fixed[0] = it }
            fixed[slot] = priority.exercise
            return currentPlanner.exercises(keeping = fixed)
        }

    fun savePriority(priority: CoachPriority?): Boolean {
        if (priority != null) {
            if (!priority.isValid || log.preferences[priority.exercise] == Preference.excluded) {
                return false
            }
        }
        if (!save { it.copy(coachPriority = priority) }) return false
        if (log.active == null && !hasCustomizedDraft) refresh()
        return true
    }

    fun applyCoachPlan(reviewed: CoachPlan) {
        if (coachPlan(reviewed.request) != reviewed || routineSets.isNotEmpty()) {
            throw TrainingException(TrainingError.staleSet)
        }
        rememberLineup("Adjusted for today")
        exercises = reviewed.exercises
        minutes = reviewed.request.minutes
        draftCustomized = true
        updateSuggestions()
        bumpRevision()
    }

    fun startTravel(draft: TravelDraft): Boolean {
        if (split != draft.planner.split || minutes != draft.planner.minutes) {
            throw TrainingException(TrainingError.staleSet)
        }
        val plan = draft.plan(log)
        if (!save { it.beginTravel(plan, draft.home, now()) }) return false
        completedSummarySessionID = null
        draftSheetCount = 0
        pendingHealthReplan = false
        bumpRevision()
        return true
    }

    private companion object {
        val PREFERRED_QUICK_LOG_BODYWEIGHT_EXERCISES: List<Exercise> = listOf(
            Exercise.pushUp,
            Exercise.squat,
            Exercise.lunge,
            Exercise.pikePushUp,
            Exercise.closeGripPushUp,
            Exercise.gluteBridge,
            Exercise.kneePushUp,
            Exercise.wallPushUp,
        )

        fun normalizeSupersetPairs(lifts: List<PlannedLift>): List<PlannedLift> {
            val mutable = lifts.toMutableList()
            val seen = LinkedHashSet<UUID>()
            var i = 0
            while (i < mutable.size) {
                val id = mutable[i].supersetID
                if (id != null) {
                    if (seen.add(id) &&
                        i + 1 < mutable.size &&
                        mutable[i + 1].supersetID == id &&
                        mutable[i].hasCanonicalWarmups &&
                        mutable[i + 1].hasCanonicalWarmups
                    ) {
                        i += 2
                    } else {
                        for (j in mutable.indices) {
                            if (mutable[j].supersetID == id) {
                                mutable[j] = mutable[j].copy(supersetID = null)
                            }
                        }
                        i += 1
                    }
                } else {
                    i += 1
                }
            }
            return mutable
        }

        fun readUpTo(input: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (total < maxBytes) {
                val toRead = minOf(buffer.size, maxBytes - total)
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
            return out.toByteArray()
        }
    }
}
