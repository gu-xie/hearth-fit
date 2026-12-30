package app.hearthfit.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID
import kotlin.math.min

/**
 * Legacy save preferences and pending IDs are intentionally ignored on
 * decode. No version of this client can submit workouts to Health Connect / Apple Health.
 */
@Serializable
data class HealthSettings(
    val importWorkouts: Boolean = false,
    val useForRecovery: Boolean = true,
    val includeMetrics: Boolean? = null,
    val remindToTrack: Boolean? = null,
    @Serializable(with = UuidSerializer::class)
    val reviewStoreID: UUID? = null,
)

data class HealthWorkout(
    val id: UUID,
    val title: String,
    val activity: Activity,
    val source: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val duration: Double,
    val distanceMeters: Double? = null,
    val kilocalories: Double? = null,
    val fromHearthFit: Boolean = false,
    val averageHeartRate: Double? = null,
    val maximumHeartRate: Double? = null,
    val effortScore: Double? = null,
    val review: WorkoutReview? = null,
) {
    /**
     * These are product estimates for planning, never measured readiness.
     */
    enum class Activity {
        run,
        walk,
        ride,
        swim,
        row,
        legs,
        upper,
        mixed,
        strength,
        core,
        other;

        val symbol: String
            get() = when (this) {
                run -> "figure.run"
                walk -> "figure.walk"
                ride -> "bicycle"
                swim -> "figure.pool.swim"
                row -> "figure.rower"
                legs -> "figure.stair.stepper"
                upper -> "figure.hand.cycling"
                mixed -> "figure.mixed.cardio"
                strength -> "figure.strengthtraining.traditional"
                core -> "figure.core.training"
                other -> "figure.cooldown"
            }

        val muscles: List<Muscle>
            get() = when (this) {
                run, walk, legs -> listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves)
                ride -> listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings)
                swim -> listOf(Muscle.shoulders, Muscle.back, Muscle.triceps, Muscle.chest, Muscle.quads)
                row -> listOf(Muscle.back, Muscle.biceps, Muscle.quads, Muscle.glutes, Muscle.hamstrings)
                upper -> listOf(Muscle.shoulders, Muscle.triceps, Muscle.biceps, Muscle.back)
                mixed -> Muscle.entries.toList()
                core -> listOf(Muscle.core)
                strength, other -> emptyList()
            }

        val pointsPerHour: Double
            get() = when (this) {
                run -> 30.0
                walk -> 8.0
                ride, swim, row, upper, legs -> 20.0
                mixed -> 12.0
                strength, core -> 24.0
                other -> 0.0
            }
    }

    val muscles: List<Muscle>
        get() {
            val focus = review?.muscles.orEmpty()
            val trained = if (focus.isEmpty()) activity.muscles else focus
            return Muscle.entries.filter { muscle ->
                trained.contains(muscle) || review?.feelings?.containsKey(muscle) == true
            }
        }

    fun impact(at: Instant): Double {
        if (muscles.isEmpty()) return 0.0
        val rate = if (review?.focusTitle == null) activity.pointsPerHour else Activity.strength.pointsPerHour
        val points = rate * duration / 3600.0 * (review?.effortFactor ?: 1.0)
        return min(40.0, points) * WorkoutReview.remaining(since = endedAt, at = at)
    }

    fun recoveryPoints(at: Instant): Map<Muscle, Double> {
        val remaining = WorkoutReview.remaining(since = endedAt, at = at)
        if (remaining <= 0.0) return emptyMap()
        val score = impact(at = at)
        val focus = review?.muscles.orEmpty()
        val affected = if (focus.isEmpty()) activity.muscles else focus
        val points = LinkedHashMap<Muscle, Double>(affected.size)
        for (muscle in affected) {
            points[muscle] = score
        }
        review?.applyFeelings(points, remaining = remaining)
        return points
    }

    fun removingMetrics(): HealthWorkout = copy(
        kilocalories = null,
        averageHeartRate = null,
        maximumHeartRate = null,
        effortScore = null,
    )

    companion object {
        fun visible(workouts: List<HealthWorkout>, at: Instant): List<HealthWorkout> {
            val seen = HashSet<UUID>()
            return workouts.filter {
                !it.fromHearthFit &&
                    !it.startedAt.isAfter(it.endedAt) &&
                    !it.endedAt.isAfter(at) &&
                    it.duration.isFiniteDouble() &&
                    it.duration > 0.0 &&
                    seen.add(it.id)
            }.sortedByDescending { it.startedAt }
        }
    }
}

enum class HealthScope {
    read,
    metrics,
}

/**
 * Reports whether a request would show a permission prompt. It deliberately
 * doesn't reveal whether someone granted or declined a read permission.
 */
enum class WorkoutReadPrompt {
    needed,
    unnecessary,
    unknown,
}

interface WorkoutHealthClient {
    val available: Boolean
    val earliestReadDate: Instant?
        get() = null

    suspend fun workoutReadPrompt(): WorkoutReadPrompt = WorkoutReadPrompt.unknown
    suspend fun authorize(includeMetrics: Boolean)
    suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout>
}

data class HealthSyncState(
    val workouts: List<HealthWorkout> = emptyList(),
    val lastRead: Instant? = null,
    val earliestReadDate: Instant? = null,
    val readPrompt: WorkoutReadPrompt? = null,
    val readingIssue: String? = null,
    val metricsIssue: String? = null,
    val reviewIssue: String? = null,
    val busy: Boolean = false,
)

class HealthSync(
    private val client: WorkoutHealthClient? = null,
    private val now: () -> Instant = { Instant.now() },
) {
    private val _state = MutableStateFlow(HealthSyncState())
    val state: StateFlow<HealthSyncState> = _state.asStateFlow()

    val workouts: List<HealthWorkout> get() = _state.value.workouts
    val lastRead: Instant? get() = _state.value.lastRead
    val earliestReadDate: Instant? get() = _state.value.earliestReadDate
    val readPrompt: WorkoutReadPrompt? get() = _state.value.readPrompt
    val readingIssue: String? get() = _state.value.readingIssue
    val metricsIssue: String? get() = _state.value.metricsIssue
    val reviewIssue: String? get() = _state.value.reviewIssue
    val busy: Boolean get() = _state.value.busy
    val available: Boolean get() = client?.available == true

    private var refreshRequested: Boolean = false
    private var generation: Int = 0

    /**
     * Before opt-in, only check whether the OS would need to ask. Returning
     * lifters who already enabled import get a fresh read of the visible data.
     */
    suspend fun checkSetupAccess(store: WorkoutStore) {
        val activeClient = client
        if (store.loadFailed || activeClient == null || !activeClient.available) return
        if (store.log.health?.importWorkouts == true) {
            if (!busy) refresh(store)
            return
        }
        if (busy) return
        val run = generation
        _state.update { it.copy(busy = true) }
        val prompt = try {
            activeClient.workoutReadPrompt()
        } finally {
            _state.update { it.copy(busy = false) }
        }
        if (run != generation || store.log.health?.importWorkouts == true) return
        _state.update { it.copy(readPrompt = prompt) }
    }

    suspend fun set(scope: HealthScope, enabled: Boolean, store: WorkoutStore) {
        if (store.loadFailed || (busy && enabled)) return
        if (scope != HealthScope.read && store.log.health?.importWorkouts != true) return
        if (enabled) {
            val activeClient = client
            if (activeClient == null || !activeClient.available) return
            val run = generation
            _state.update { it.copy(busy = true) }
            try {
                activeClient.authorize(
                    includeMetrics = scope == HealthScope.metrics ||
                        store.log.health?.includeMetrics == true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (run == generation) {
                    if (scope == HealthScope.metrics) {
                        _state.update {
                            it.copy(
                                metricsIssue = "Couldn’t request workout metrics. You can still read workouts.",
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                readingIssue = "Couldn’t request access. Try again on your phone.",
                            )
                        }
                    }
                }
                return
            } finally {
                _state.update { it.copy(busy = false) }
            }
            if (run != generation) return
        }

        val saved = store.save { log ->
            val current = log.health ?: HealthSettings()
            val updated = when (scope) {
                HealthScope.read -> current.copy(
                    importWorkouts = enabled,
                    includeMetrics = if (!enabled) null else current.includeMetrics,
                )

                HealthScope.metrics -> current.copy(includeMetrics = enabled)
            }
            log.copy(health = updated)
        }
        if (!saved) return

        _state.update { current ->
            current.copy(
                readingIssue = if (scope == HealthScope.read) null else current.readingIssue,
                metricsIssue = null,
            )
        }

        if (enabled) {
            refresh(store)
        } else if (scope == HealthScope.read) {
            invalidateForLogReplacement()
            store.replanForHealth()
        } else {
            generation += 1
            _state.update { current ->
                current.copy(workouts = current.workouts.map { it.removingMetrics() })
            }
        }
    }

    fun setReminder(enabled: Boolean, store: WorkoutStore) {
        store.save { log ->
            val settings = (log.health ?: HealthSettings()).copy(remindToTrack = enabled)
            log.copy(health = settings)
        }
    }

    fun setRecovery(enabled: Boolean, store: WorkoutStore) {
        val saved = store.save { log ->
            val health = log.health ?: return@save log
            log.copy(health = health.copy(useForRecovery = enabled))
        }
        if (saved) {
            store.replanForHealth()
        }
    }

    fun invalidateForLogReplacement() {
        generation += 1
        refreshRequested = false
        _state.update { current ->
            current.copy(
                readPrompt = null,
                workouts = emptyList(),
                lastRead = null,
                earliestReadDate = null,
                readingIssue = null,
                metricsIssue = null,
                reviewIssue = null,
            )
        }
    }

    private fun clearSnapshot() {
        _state.update { current ->
            current.copy(
                workouts = emptyList(),
                lastRead = null,
                earliestReadDate = null,
                readingIssue = null,
                metricsIssue = null,
                reviewIssue = null,
            )
        }
    }

    fun reviewWorkout(id: UUID, review: WorkoutReview?, store: WorkoutStore): Boolean {
        if (store.loadFailed || store.log.health?.importWorkouts != true) return false
        val index = workouts.indexOfFirst { it.id == id }
        if (index < 0) return false
        if (review != null && !review.isValid) return false

        val existingNamespace = store.log.health?.reviewStoreID
        val namespace = existingNamespace ?: UUID.randomUUID()
        if (existingNamespace == null) {
            val saved = store.save { log ->
                val health = log.health ?: return@save log
                log.copy(health = health.copy(reviewStoreID = namespace))
            }
            if (!saved) return false
        }

        val file = ImportedReviews(logFile = store.logURL, namespace = namespace)
        val value = if (review?.isEmpty == true) null else review
        return try {
            file.save(value, id)
            _state.update { current ->
                val updated = current.workouts.toMutableList()
                val liveIndex = if (index < updated.size && updated[index].id == id) {
                    index
                } else {
                    updated.indexOfFirst { it.id == id }
                }
                if (liveIndex >= 0) {
                    updated[liveIndex] = updated[liveIndex].copy(review = value)
                }
                current.copy(workouts = updated, reviewIssue = null)
            }
            store.replanForHealth()
            true
        } catch (_: Throwable) {
            _state.update {
                it.copy(
                    reviewIssue = "Couldn’t save your workout review. Unlock your phone and try again.",
                )
            }
            false
        }
    }

    private fun withReviews(
        snapshot: List<HealthWorkout>,
        store: WorkoutStore,
        metrics: Boolean,
    ): Pair<List<HealthWorkout>, String?> {
        val base = snapshot.map { workout ->
            val stripped = workout.copy(review = null)
            if (metrics) stripped else stripped.removingMetrics()
        }
        val namespace = store.log.health?.reviewStoreID ?: return base to null
        val file = ImportedReviews(logFile = store.logURL, namespace = namespace)
        return try {
            val reviews = file.load()
            if (reviews.isEmpty()) {
                base to null
            } else {
                base.map { workout -> workout.copy(review = reviews[file.key(workout.id)]) } to null
            }
        } catch (_: Throwable) {
            base to "Couldn’t read your workout reviews. Unlock your phone and refresh."
        }
    }

    /**
     * A foreground event, pull to refresh and just-finished session can
     * overlap. Coalesce refreshes and discard results for an old log or scope.
     */
    suspend fun refresh(store: WorkoutStore) {
        val activeClient = client
        if (store.loadFailed || store.log.health?.importWorkouts != true ||
            activeClient == null || !activeClient.available
        ) {
            return
        }
        if (busy) {
            refreshRequested = true
            return
        }
        _state.update { it.copy(busy = true) }
        try {
            do {
                val run = generation
                refreshRequested = false
                val settings = store.log.health
                if (settings == null || !settings.importWorkouts) return
                val metrics = settings.includeMetrics == true
                val prompt = activeClient.workoutReadPrompt()
                if (run != generation || store.log.health?.importWorkouts != true) continue
                _state.update { it.copy(readPrompt = prompt) }
                if (prompt == WorkoutReadPrompt.needed) {
                    // A restored preference or reset permission isn't consent.
                    clearSnapshot()
                    store.replanForHealth()
                    continue
                }
                try {
                    val snapshot = activeClient.workouts(includeMetrics = metrics)
                    if (run != generation || store.log.health?.importWorkouts != true) continue
                    val timestamp = now()
                    val visible = HealthWorkout.visible(snapshot, at = timestamp)
                    val (attached, loadedReviewIssue) = withReviews(visible, store, metrics)
                    val earliest = activeClient.earliestReadDate
                    _state.update { current ->
                        current.copy(
                            workouts = attached,
                            earliestReadDate = earliest,
                            lastRead = timestamp,
                            readingIssue = null,
                            reviewIssue = loadedReviewIssue,
                        )
                    }
                    store.replanForHealth()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (run != generation || store.log.health?.importWorkouts != true) continue
                    _state.update {
                        it.copy(
                            readingIssue = "Couldn’t refresh your workout history. Unlock your phone and try again.",
                        )
                    }
                    store.replanForHealth()
                }
            } while (refreshRequested)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }
}
