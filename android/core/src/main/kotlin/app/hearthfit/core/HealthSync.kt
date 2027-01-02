package app.hearthfit.core

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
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
    val maxHeartRateBpm: Int? = null,
    val ageYears: Int? = null,
    val distanceUnit: DistanceUnit? = null,
    val cardioBackfillVersion: Int? = null,
)

@Serializable
data class HealthWorkout(
    @Serializable(with = UuidSerializer::class)
    val id: UUID,
    val title: String,
    val activity: Activity,
    val source: String,
    @Serializable(with = InstantSerializer::class)
    val startedAt: Instant,
    @Serializable(with = InstantSerializer::class)
    val endedAt: Instant,
    val duration: Double,
    val distanceMeters: Double? = null,
    val kilocalories: Double? = null,
    val fromHearthFit: Boolean = false,
    val averageHeartRate: Double? = null,
    val maximumHeartRate: Double? = null,
    val heartRateZones: List<HeartRateZoneBucket>? = null,
    val effortScore: Double? = null,
    val review: WorkoutReview? = null,
    val elevationGainMeters: Double? = null,
    val rawSource: String? = null,
    val caloriesKind: CaloriesKind? = null,
    val caloriesLabel: String? = null,
    val autoRating: WorkoutAutoRating? = null,
    val indoor: Boolean = false,
    // Health Connect groups hikes, stairs and elliptical workouts under legs.
    val hiking: Boolean? = null,
) {
    /**
     * These are product estimates for planning, never measured readiness.
     */
    @Serializable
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

        val isCardio: Boolean
            get() = when (this) {
                run, walk, ride, swim, row, legs, upper, mixed -> true
                strength, core, other -> false
            }

        val muscles: List<Muscle>
            get() = when (this) {
                run, walk, legs -> listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves)
                ride -> listOf(Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.calves)
                swim -> listOf(Muscle.shoulders, Muscle.back, Muscle.triceps, Muscle.chest, Muscle.core, Muscle.quads)
                row -> listOf(Muscle.back, Muscle.biceps, Muscle.quads, Muscle.glutes, Muscle.hamstrings, Muscle.core)
                upper -> listOf(Muscle.shoulders, Muscle.triceps, Muscle.biceps, Muscle.back, Muscle.core)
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

    val effectiveEffortFactor: Double
        get() = when {
            review?.effort != null -> review.effortFactor
            autoRating != null -> autoRating.effortFactor
            else -> 1.0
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
        val points = rate * duration / 3600.0 * effectiveEffortFactor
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
        caloriesKind = null,
        caloriesLabel = null,
        averageHeartRate = null,
        maximumHeartRate = null,
        heartRateZones = null,
        effortScore = null,
        autoRating = null,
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

enum class HealthConnectAvailability {
    Available,
    UpdateRequired,
    NotInstalled,
    Error,
}

enum class HealthConnectFailureKind {
    NotInstalled,
    UpdateRequired,
    PermissionMissing,
    HistoryPermissionMissing,
    ReadError,
}

data class HealthConnectDiagnostics(
    val availability: HealthConnectAvailability = HealthConnectAvailability.NotInstalled,
    val grantedPermissions: Set<String> = emptySet(),
    val requestedPermissions: Set<String> = emptySet(),
    val missingPermissionLabels: List<String> = emptyList(),
    val historyPermissionMissing: Boolean = false,
    val failureKind: HealthConnectFailureKind? = null,
    val failureDetail: String? = null,
    val inlineReason: String? = null,
)

class HealthConnectReadException(
    val kind: HealthConnectFailureKind,
    val missingPermissionLabels: List<String> = emptyList(),
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

fun formatMissingPermissionReason(missingLabels: List<String>): String =
    if (missingLabels.isEmpty()) {
        "Health Connect read permission is missing."
    } else {
        "Health Connect permission missing for: ${missingLabels.joinToString(", ")}."
    }

fun formatHealthConnectFailure(
    kind: HealthConnectFailureKind,
    missingLabels: List<String> = emptyList(),
    detail: String? = null,
): String = when (kind) {
    HealthConnectFailureKind.NotInstalled ->
        "Health Connect is not installed or unavailable on this device."
    HealthConnectFailureKind.UpdateRequired ->
        "Health Connect update required before Hearth Fit can read records."
    HealthConnectFailureKind.PermissionMissing ->
        formatMissingPermissionReason(missingLabels)
    HealthConnectFailureKind.HistoryPermissionMissing ->
        "Health Connect history permission (>30 days) is off — showing the last 30 days."
    HealthConnectFailureKind.ReadError ->
        detail?.trim()?.takeIf { it.isNotEmpty() } ?: "Health Connect read failed."
}

fun classifyThrowable(t: Throwable): Pair<HealthConnectFailureKind, String> {
    if (t is HealthConnectReadException) {
        val reason = formatHealthConnectFailure(
            kind = t.kind,
            missingLabels = t.missingPermissionLabels,
            detail = t.message,
        )
        return t.kind to reason
    }
    val typeName = t::class.simpleName?.takeIf { it.isNotBlank() } ?: "Error"
    val cleanMessage = t.message
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.take(180)
        .orEmpty()
    val detail = if (cleanMessage.isNotEmpty()) {
        "Health Connect read failed ($typeName): $cleanMessage"
    } else {
        "Health Connect read failed ($typeName)."
    }
    return HealthConnectFailureKind.ReadError to detail
}

private const val READ_EXERCISE_PERMISSION_STRING = "android.permission.health.READ_EXERCISE"

private fun availabilityDiagnostics(
    availability: HealthConnectAvailability,
    detail: String? = null,
): HealthConnectDiagnostics = when (availability) {
    HealthConnectAvailability.Available -> HealthConnectDiagnostics(
        availability = HealthConnectAvailability.Available,
    )
    HealthConnectAvailability.UpdateRequired -> HealthConnectDiagnostics(
        availability = HealthConnectAvailability.UpdateRequired,
        failureKind = HealthConnectFailureKind.UpdateRequired,
        failureDetail = detail,
        inlineReason = formatHealthConnectFailure(HealthConnectFailureKind.UpdateRequired),
    )
    HealthConnectAvailability.NotInstalled -> HealthConnectDiagnostics(
        availability = HealthConnectAvailability.NotInstalled,
        failureKind = HealthConnectFailureKind.NotInstalled,
        failureDetail = detail,
        inlineReason = formatHealthConnectFailure(HealthConnectFailureKind.NotInstalled),
    )
    HealthConnectAvailability.Error -> HealthConnectDiagnostics(
        availability = HealthConnectAvailability.Error,
        failureKind = HealthConnectFailureKind.ReadError,
        failureDetail = detail,
        inlineReason = formatHealthConnectFailure(
            kind = HealthConnectFailureKind.ReadError,
            detail = detail ?: "Health Connect client initialization failed.",
        ),
    )
}

enum class HealthConnectTypeStatus {
    Granted,
    PermissionOff,
    FeatureUnavailable,
    ReadError,
}

data class HealthConnectTypeSummary(
    val typeKey: String,
    val displayName: String,
    val permission: String,
    val permissionGranted: Boolean,
    val featureAvailable: Boolean,
    val recordCount: Int,
    val firstDate: LocalDate? = null,
    val lastDate: LocalDate? = null,
    val sources: List<String> = emptyList(),
    val status: HealthConnectTypeStatus = HealthConnectTypeStatus.PermissionOff,
    val errorReason: String? = null,
) {
    val statusLabel: String
        get() = when (status) {
            HealthConnectTypeStatus.FeatureUnavailable -> "Unavailable on device"
            HealthConnectTypeStatus.PermissionOff -> "Permission off"
            HealthConnectTypeStatus.ReadError -> errorReason ?: "Read error"
            HealthConnectTypeStatus.Granted -> when (recordCount) {
                0 -> "No data"
                1 -> "1 record"
                else -> "$recordCount records"
            }
        }
}

interface WorkoutHealthClient {
    /** Platform readers can confine diagnostics, imports, and review-file reads to a worker. */
    val importContext: CoroutineContext get() = EmptyCoroutineContext
    val uiContext: CoroutineContext get() = EmptyCoroutineContext
    val available: Boolean
    val earliestReadDate: Instant?
        get() = null

    fun sdkAvailability(): HealthConnectAvailability =
        if (available) HealthConnectAvailability.Available else HealthConnectAvailability.NotInstalled

    fun sdkAvailabilityDetail(): String? = null

    suspend fun inspectDiagnostics(includeMetrics: Boolean = true): HealthConnectDiagnostics =
        availabilityDiagnostics(sdkAvailability(), sdkAvailabilityDetail())

    suspend fun readTypeSummaries(): List<HealthConnectTypeSummary> = emptyList()

    suspend fun workoutReadPrompt(): WorkoutReadPrompt = WorkoutReadPrompt.unknown
    suspend fun authorize(includeMetrics: Boolean)
    suspend fun workouts(includeMetrics: Boolean): List<HealthWorkout>
    suspend fun cardioDetailSamples(
        workout: HealthWorkout,
        includeMetrics: Boolean = true,
    ): CardioWorkoutSamples = CardioWorkoutSamples()
}

data class HealthSyncState(
    val workouts: List<HealthWorkout> = emptyList(),
    val suppressed: List<HealthWorkout> = emptyList(),
    val lastRead: Instant? = null,
    val earliestReadDate: Instant? = null,
    val readPrompt: WorkoutReadPrompt? = null,
    val readingIssue: String? = null,
    val metricsIssue: String? = null,
    val reviewIssue: String? = null,
    val busy: Boolean = false,
    val diagnostics: HealthConnectDiagnostics = HealthConnectDiagnostics(),
    val typeSummaries: List<HealthConnectTypeSummary> = emptyList(),
)

class HealthSync(
    private val client: WorkoutHealthClient? = null,
    private val now: () -> Instant = { Instant.now() },
) {
    private val _state = MutableStateFlow(
        HealthSyncState(
            diagnostics = initialDiagnostics(client),
        ),
    )
    val state: StateFlow<HealthSyncState> = _state.asStateFlow()

    val workouts: List<HealthWorkout> get() = _state.value.workouts
    val lastRead: Instant? get() = _state.value.lastRead
    val earliestReadDate: Instant? get() = _state.value.earliestReadDate
    val readPrompt: WorkoutReadPrompt? get() = _state.value.readPrompt
    val readingIssue: String? get() = _state.value.readingIssue
    val metricsIssue: String? get() = _state.value.metricsIssue
    val reviewIssue: String? get() = _state.value.reviewIssue
    val busy: Boolean get() = _state.value.busy
    val diagnostics: HealthConnectDiagnostics get() = _state.value.diagnostics
    val typeSummaries: List<HealthConnectTypeSummary> get() = _state.value.typeSummaries
    val availability: HealthConnectAvailability
        get() = client?.sdkAvailability() ?: HealthConnectAvailability.NotInstalled
    val available: Boolean get() = client?.available == true

    fun updateTypeSummaries(summaries: List<HealthConnectTypeSummary>) {
        _state.update { it.copy(typeSummaries = summaries) }
    }

    suspend fun refreshTypeSummaries(): List<HealthConnectTypeSummary> =
        withContext(importContext) { refreshTypeSummariesOnWorker() }

    private suspend fun refreshTypeSummariesOnWorker(): List<HealthConnectTypeSummary> {
        val activeClient = client ?: return emptyList()
        val summaries = try {
            activeClient.readTypeSummaries()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        _state.update { it.copy(typeSummaries = summaries) }
        return summaries
    }

    private val importContext get() = client?.importContext ?: EmptyCoroutineContext
    @Volatile private var refreshRequested: Boolean = false
    @Volatile private var generation: Int = 0

    private fun initialDiagnostics(activeClient: WorkoutHealthClient?): HealthConnectDiagnostics =
        if (activeClient == null) {
            availabilityDiagnostics(HealthConnectAvailability.NotInstalled)
        } else {
            availabilityDiagnostics(activeClient.sdkAvailability(), activeClient.sdkAvailabilityDetail())
        }

    private suspend fun inspectClientDiagnostics(
        activeClient: WorkoutHealthClient,
        includeMetrics: Boolean,
    ): HealthConnectDiagnostics = try {
        activeClient.inspectDiagnostics(includeMetrics)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        val (kind, detail) = classifyThrowable(t)
        val missing = (t as? HealthConnectReadException)?.missingPermissionLabels.orEmpty()
        HealthConnectDiagnostics(
            availability = activeClient.sdkAvailability(),
            missingPermissionLabels = missing,
            failureKind = kind,
            failureDetail = detail,
            inlineReason = formatHealthConnectFailure(kind, missing, detail),
        )
    }

    /**
     * Before opt-in, only check whether the OS would need to ask. Returning
     * lifters who already enabled import get a fresh read of the visible data.
     */
    suspend fun checkSetupAccess(store: WorkoutStore) =
        withContext(importContext) { checkSetupAccessOnWorker(store) }

    private suspend fun checkSetupAccessOnWorker(store: WorkoutStore) {
        if (store.loadFailed) return
        val activeClient = client
        if (activeClient == null) {
            _state.update { it.copy(diagnostics = availabilityDiagnostics(HealthConnectAvailability.NotInstalled)) }
            return
        }
        val includeMetrics = store.log.health?.includeMetrics != false
        val diag = inspectClientDiagnostics(activeClient, includeMetrics)
        _state.update { it.copy(diagnostics = diag) }
        if (!activeClient.available) return
        if (store.log.health?.importWorkouts == true) {
            if (!busy) refresh(store)
            return
        }
        if (busy) return
        val run = generation
        _state.update { it.copy(busy = true) }
        val prompt = try {
            activeClient.workoutReadPrompt()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val (kind, detail) = classifyThrowable(t)
            val missing = (t as? HealthConnectReadException)?.missingPermissionLabels.orEmpty()
            val reason = formatHealthConnectFailure(kind, missing, detail)
            _state.update {
                it.copy(
                    diagnostics = diag.copy(
                        failureKind = kind,
                        failureDetail = detail,
                        inlineReason = reason,
                    ),
                )
            }
            WorkoutReadPrompt.unknown
        } finally {
            _state.update { it.copy(busy = false) }
        }
        if (run != generation || store.log.health?.importWorkouts == true) return
        _state.update { it.copy(readPrompt = prompt) }
    }

    /**
     * Always re-reads SDK availability and granted Health Connect permissions on Activity ON_RESUME,
     * and refreshes records immediately whenever workout import is enabled OR READ_EXERCISE has been
     * granted directly in Android Settings -> Health Connect.
     */
    suspend fun refreshStatusOnResume(store: WorkoutStore, readWorkouts: Boolean = true) =
        withContext(importContext) { refreshStatusOnResumeOnWorker(store, readWorkouts) }

    private suspend fun refreshStatusOnResumeOnWorker(store: WorkoutStore, readWorkouts: Boolean) {
        if (store.loadFailed) return
        val activeClient = client
        if (activeClient == null) {
            _state.update { it.copy(diagnostics = availabilityDiagnostics(HealthConnectAvailability.NotInstalled)) }
            return
        }
        val includeMetrics = store.log.health?.includeMetrics != false
        val diag = inspectClientDiagnostics(activeClient, includeMetrics)
        if (!activeClient.available) {
            _state.update { current ->
                current.copy(
                    diagnostics = diag,
                    readingIssue = if (store.log.health?.importWorkouts == true) diag.inlineReason else current.readingIssue,
                )
            }
            return
        }

        val prompt = try {
            activeClient.workoutReadPrompt()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            WorkoutReadPrompt.unknown
        }
        _state.update { current ->
            current.copy(
                readPrompt = prompt,
                diagnostics = diag,
                readingIssue = if (diag.failureKind == null) null else current.readingIssue,
            )
        }

        // Paired screens need permission diagnostics only. The incremental
        // ingestion pipeline already owns provider reads for these workouts.
        if (!readWorkouts) return
        val importEnabled = store.log.health?.importWorkouts == true
        val exerciseGrantedInOs = READ_EXERCISE_PERMISSION_STRING in diag.grantedPermissions
        if (importEnabled) {
            if (!busy) refresh(store)
        } else if (exerciseGrantedInOs && !busy) {
            readGrantedRecordsWithoutEnablingImport(store, activeClient, includeMetrics)
        }
    }

    private suspend fun readGrantedRecordsWithoutEnablingImport(
        store: WorkoutStore,
        activeClient: WorkoutHealthClient,
        includeMetrics: Boolean,
    ) {
        val run = generation
        _state.update { it.copy(busy = true) }
        try {
            val snapshot = activeClient.workouts(includeMetrics = includeMetrics)
            if (run != generation) return
            val timestamp = now()
            val visible = HealthWorkout.visible(snapshot, at = timestamp)
            val (attached, loadedReviewIssue) = withReviews(visible, store, includeMetrics)
            val earliest = activeClient.earliestReadDate
            val postDiag = inspectClientDiagnostics(activeClient, includeMetrics)
            _state.update { current ->
                current.withDecisions(attached, store).copy(
                    earliestReadDate = earliest,
                    lastRead = timestamp,
                    readingIssue = null,
                    reviewIssue = loadedReviewIssue,
                    diagnostics = postDiag,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (run != generation) return
            val (kind, detail) = classifyThrowable(t)
            val missing = (t as? HealthConnectReadException)?.missingPermissionLabels.orEmpty()
            val reason = formatHealthConnectFailure(kind, missing, detail)
            _state.update { current ->
                current.copy(
                    readingIssue = reason,
                    diagnostics = current.diagnostics.copy(
                        failureKind = kind,
                        failureDetail = detail,
                        inlineReason = reason,
                        missingPermissionLabels = if (missing.isNotEmpty()) missing else current.diagnostics.missingPermissionLabels,
                    ),
                )
            }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    suspend fun set(scope: HealthScope, enabled: Boolean, store: WorkoutStore) =
        withContext(importContext) { setOnWorker(scope, enabled, store) }

    private suspend fun setOnWorker(scope: HealthScope, enabled: Boolean, store: WorkoutStore) {
        if (store.loadFailed || (busy && enabled)) return
        if (scope != HealthScope.read && store.log.health?.importWorkouts != true) return
        if (enabled) {
            val activeClient = client
            if (activeClient == null) {
                val diag = availabilityDiagnostics(HealthConnectAvailability.NotInstalled)
                _state.update {
                    it.copy(
                        diagnostics = diag,
                        readingIssue = if (scope == HealthScope.read) diag.inlineReason else it.readingIssue,
                        metricsIssue = if (scope == HealthScope.metrics) diag.inlineReason else it.metricsIssue,
                    )
                }
                return
            }
            if (!activeClient.available) {
                val diag = inspectClientDiagnostics(activeClient, includeMetrics = true)
                _state.update {
                    it.copy(
                        diagnostics = diag,
                        readingIssue = if (scope == HealthScope.read) diag.inlineReason else it.readingIssue,
                        metricsIssue = if (scope == HealthScope.metrics) diag.inlineReason else it.metricsIssue,
                    )
                }
                return
            }
            val run = generation
            _state.update { it.copy(busy = true) }
            try {
                activeClient.authorize(
                    includeMetrics = scope == HealthScope.metrics ||
                        store.log.health?.includeMetrics == true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (run == generation) {
                    val (kind, detail) = classifyThrowable(t)
                    val missing = (t as? HealthConnectReadException)?.missingPermissionLabels.orEmpty()
                    val reason = formatHealthConnectFailure(kind, missing, detail)
                    val freshDiag = inspectClientDiagnostics(activeClient, includeMetrics = true)
                    val updatedDiag = freshDiag.copy(
                        failureKind = kind,
                        failureDetail = detail,
                        inlineReason = reason,
                        missingPermissionLabels = if (missing.isNotEmpty()) missing else freshDiag.missingPermissionLabels,
                    )
                    if (scope == HealthScope.metrics) {
                        _state.update {
                            it.copy(
                                metricsIssue = reason,
                                diagnostics = updatedDiag,
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                readingIssue = reason,
                                diagnostics = updatedDiag,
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
            withContext(client?.uiContext ?: EmptyCoroutineContext) { store.replanForHealth() }
        } else {
            generation += 1
            _state.update { current ->
                current.copy(workouts = current.workouts.map { it.removingMetrics() },
                    suppressed = current.suppressed.map { it.removingMetrics() })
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
                suppressed = emptyList(),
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
                suppressed = emptyList(),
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

    fun editWorkout(id: UUID, edits: ImportedWorkoutUserEdits?, store: WorkoutStore): Boolean {
        if (store.loadFailed || store.log.health?.importWorkouts != true) return false
        val index = workouts.indexOfFirst { it.id == id }
        if (index < 0) return false
        if (edits != null && !edits.isValid) return false

        val existingNamespace = store.log.health?.reviewStoreID
        val namespace = existingNamespace ?: UUID.randomUUID()
        if (existingNamespace == null) {
            val saved = store.save { log ->
                val health = log.health ?: return@save log
                log.copy(health = health.copy(reviewStoreID = namespace))
            }
            if (!saved) return false
        }

        val file = ImportedWorkoutEditsStore(logFile = store.logURL, namespace = namespace)
        return try {
            // Editing or clearing metadata must not reset an explicit import choice.
            val value = (edits ?: ImportedWorkoutUserEdits())
                .copy(decision = file.load()[file.key(id)]?.decision)
                .takeUnless { it.isEmpty }
            file.save(value, id)
            _state.update { current ->
                val updated = current.workouts.toMutableList()
                val liveIndex = if (index < updated.size && updated[index].id == id) {
                    index
                } else {
                    updated.indexOfFirst { it.id == id }
                }
                if (liveIndex >= 0 && value != null) {
                    updated[liveIndex] = CardioWorkoutBackfill.applyUserEdits(value, updated[liveIndex])
                }
                current.copy(workouts = updated, reviewIssue = null)
            }
            store.replanForHealth()
            true
        } catch (_: Throwable) {
            _state.update {
                it.copy(
                    reviewIssue = "Couldn’t save your workout edits. Unlock your phone and try again.",
                )
            }
            false
        }
    }

    /**
     * Seeds already-imported workouts (for example from a persisted snapshot or
     * regression fixture) so the next [refresh] backfills them in place.
     */
    fun seedStoredWorkouts(stored: List<HealthWorkout>) {
        _state.update { it.copy(workouts = stored, suppressed = emptyList()) }
    }

    private fun HealthSyncState.withDecisions(rows: List<HealthWorkout>, store: WorkoutStore): HealthSyncState {
        val namespace = store.log.health?.reviewStoreID ?: return copy(workouts = rows, suppressed = emptyList())
        val file = ImportedWorkoutEditsStore(store.logURL, namespace)
        val visible = ImportDecision.counted(rows, file.load(), file::key)
        val ids = visible.mapTo(mutableSetOf()) { it.id }
        return copy(workouts = visible, suppressed = rows.filterNot { it.id in ids })
    }

    suspend fun reportSamples(workout: HealthWorkout, metrics: Boolean): CardioWorkoutSamples {
        check(workouts.any { it.id == workout.id })
        return checkNotNull(client).cardioDetailSamples(workout, metrics)
    }

    fun reportPair(w: HealthWorkout, store: WorkoutStore): Pair<HealthWorkout?, ImportDecision.Choice?> {
        val (edits, file) = loadUserEdits(store)
        if (file != null) {
            val id = file.key(w.id)
            for (other in (workouts + state.value.suppressed).filter(w::overlaps)) {
                val peer = file.key(other.id)
                if (edits[peer]?.decision?.deleted == true) continue
                if (edits[id]?.decision?.peer == peer) return other to edits[id]?.decision?.choice
                if (edits[peer]?.decision?.peer == id) {
                    val c = edits[peer]?.decision?.choice
                    return other to when (c) {
                        ImportDecision.Choice.first -> ImportDecision.Choice.second
                        ImportDecision.Choice.second -> ImportDecision.Choice.first
                        else -> c
                    }
                }
            }
        }
        return workouts.firstOrNull(w::overlaps) to null
    }

    fun decide(
        w: HealthWorkout, store: WorkoutStore, peer: HealthWorkout? = null,
        choice: ImportDecision.Choice? = null, deleted: Boolean? = null,
    ): Boolean {
        val rows = (workouts + state.value.suppressed).sortedByDescending { it.startedAt }
        if (store.log.health?.importWorkouts != true || rows.none { it.id == w.id }) return false
        val namespace = store.log.health?.reviewStoreID ?: UUID.randomUUID()
        if (store.log.health?.reviewStoreID == null &&
            !store.save { it.copy(health = it.health?.copy(reviewStoreID = namespace)) }) return false
        val file = ImportedWorkoutEditsStore(store.logURL, namespace)
        return try {
            val edits = file.load()
            val reverse = deleted == null && peer != null && edits[file.key(peer.id)]?.decision?.peer == file.key(w.id)
            val owner = if (reverse) peer ?: w else w
            val edit = edits[file.key(owner.id)] ?: ImportedWorkoutUserEdits()
            val decision = when {
                deleted != null -> (edit.decision ?: ImportDecision()).copy(deleted = deleted)
                peer != null && w.overlaps(peer) && rows.any { it.id == peer.id } ->
                    choice?.let { ImportDecision(peer = file.key(peer.id), choice = it) }
                else -> return false
            }
            file.save(edit.copy(decision = decision?.takeUnless { it == ImportDecision() }), owner.id)
            _state.update { it.withDecisions(rows, store) }
            store.replanForHealth()
            true
        } catch (_: Exception) { false }
    }

    private fun loadUserEdits(
        store: WorkoutStore,
    ): Pair<Map<String, ImportedWorkoutUserEdits>, ImportedWorkoutEditsStore?> {
        val namespace = store.log.health?.reviewStoreID ?: return emptyMap<String, ImportedWorkoutUserEdits>() to null
        val file = ImportedWorkoutEditsStore(logFile = store.logURL, namespace = namespace)
        val loaded = runCatching { file.load() }.getOrDefault(emptyMap())
        return loaded to file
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
        val (withLoadedReviews, reviewError) = try {
            val reviews = file.load()
            if (reviews.isEmpty()) {
                base to null
            } else {
                base.map { workout -> workout.copy(review = reviews[file.key(workout.id)]) } to null
            }
        } catch (_: Throwable) {
            base to "Couldn’t read your workout reviews. Unlock your phone and refresh."
        }
        val editsFile = ImportedWorkoutEditsStore(logFile = store.logURL, namespace = namespace)
        val edits = runCatching { editsFile.load() }.getOrDefault(emptyMap())
        val finalList = if (edits.isEmpty()) {
            withLoadedReviews
        } else {
            withLoadedReviews.map { workout ->
                val workoutEdits = edits[editsFile.key(workout.id)]
                CardioWorkoutBackfill.applyUserEdits(workoutEdits, workout)
            }
        }
        return finalList to reviewError
    }

    /**
     * A foreground event, pull to refresh and just-finished session can
     * overlap. Coalesce refreshes and discard results for an old log or scope.
     */
    suspend fun refresh(store: WorkoutStore) =
        withContext(importContext) { refreshOnWorker(store) }

    private suspend fun refreshOnWorker(store: WorkoutStore) {
        if (store.loadFailed || store.log.health?.importWorkouts != true) {
            return
        }
        val activeClient = client
        if (activeClient == null) {
            val diag = availabilityDiagnostics(HealthConnectAvailability.NotInstalled)
            _state.update {
                it.copy(
                    diagnostics = diag,
                    readingIssue = diag.inlineReason,
                )
            }
            return
        }
        if (!activeClient.available) {
            val diag = inspectClientDiagnostics(activeClient, includeMetrics = store.log.health?.includeMetrics == true)
            _state.update {
                it.copy(
                    diagnostics = diag,
                    readingIssue = diag.inlineReason,
                )
            }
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
                val preDiag = inspectClientDiagnostics(activeClient, includeMetrics = metrics)
                val prompt = try {
                    activeClient.workoutReadPrompt()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    WorkoutReadPrompt.unknown
                }
                if (run != generation || store.log.health?.importWorkouts != true) continue
                _state.update { it.copy(readPrompt = prompt, diagnostics = preDiag) }
                if (prompt == WorkoutReadPrompt.needed) {
                    // A restored preference or reset permission isn't consent.
                    val missingLabels = preDiag.missingPermissionLabels.ifEmpty { listOf("Workouts") }
                    val missingReason = formatMissingPermissionReason(missingLabels)
                    clearSnapshot()
                    _state.update { current ->
                        current.copy(
                            readingIssue = missingReason,
                            diagnostics = preDiag.copy(
                                missingPermissionLabels = missingLabels,
                                failureKind = HealthConnectFailureKind.PermissionMissing,
                                inlineReason = missingReason,
                            ),
                        )
                    }
                    withContext(activeClient.uiContext) { store.replanForHealth() }
                    continue
                }
                try {
                    val snapshot = activeClient.workouts(includeMetrics = metrics)
                    if (run != generation || store.log.health?.importWorkouts != true) continue
                    val timestamp = now()
                    val visible = HealthWorkout.visible(snapshot, at = timestamp)
                    val previousById = workouts.associateBy { it.id }
                    val (attached, loadedReviewIssue) = withReviews(visible, store, metrics)
                    var merged = if (metrics) {
                        attached.map { workout ->
                            if (workout.heartRateZones == null) {
                                val priorZones = previousById[workout.id]?.heartRateZones
                                if (priorZones != null) workout.copy(heartRateZones = priorZones) else workout
                            } else {
                                workout
                            }
                        }
                    } else {
                        attached
                    }

                    // One-time automatic cardio backfill for already-imported workouts (#87 follow-up).
                    val currentBackfillVersion = store.log.health?.cardioBackfillVersion ?: 0
                    if (currentBackfillVersion < CardioWorkoutBackfill.CURRENT_VERSION) {
                        val (editsMap, editsFile) = loadUserEdits(store)
                        val userEditsById = buildMap<UUID, ImportedWorkoutUserEdits> {
                            if (editsFile != null) {
                                for (workout in merged) {
                                    editsMap[editsFile.key(workout.id)]?.let { put(workout.id, it) }
                                }
                            }
                        }
                        val maxHR = ResolvedMaxHeartRate.resolve(
                            healthSettings = store.log.health,
                            strengthProfile = store.log.strengthProfile,
                        )
                        val migration = CardioWorkoutBackfill.migrateStoredWorkouts(
                            stored = merged,
                            currentVersion = currentBackfillVersion,
                            includeMetrics = metrics,
                            maxHeartRate = maxHR,
                            userEditsByID = userEditsById,
                            samplesProvider = { workout ->
                                activeClient.cardioDetailSamples(workout = workout, includeMetrics = metrics)
                            },
                        )
                        if (run != generation || store.log.health?.importWorkouts != true) continue
                        merged = migration.workouts
                        if (migration.completedVersion > currentBackfillVersion) {
                            store.save { log ->
                                val health = log.health ?: HealthSettings()
                                log.copy(health = health.copy(cardioBackfillVersion = migration.completedVersion))
                            }
                        }
                    }

                    val earliest = activeClient.earliestReadDate
                    val postDiag = inspectClientDiagnostics(activeClient, includeMetrics = metrics)
                    _state.update { current ->
                        current.withDecisions(merged, store).copy(
                            earliestReadDate = earliest,
                            lastRead = timestamp,
                            readingIssue = null,
                            reviewIssue = loadedReviewIssue,
                            diagnostics = postDiag,
                        )
                    }
                    withContext(activeClient.uiContext) { store.replanForHealth() }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (run != generation || store.log.health?.importWorkouts != true) continue
                    val (kind, detail) = classifyThrowable(t)
                    val missing = (t as? HealthConnectReadException)?.missingPermissionLabels.orEmpty()
                    val reason = formatHealthConnectFailure(kind, missing, detail)
                    _state.update { current ->
                        current.copy(
                            readingIssue = reason,
                            diagnostics = current.diagnostics.copy(
                                failureKind = kind,
                                failureDetail = detail,
                                inlineReason = reason,
                                missingPermissionLabels = if (missing.isNotEmpty()) missing else current.diagnostics.missingPermissionLabels,
                            ),
                        )
                    }
                    withContext(activeClient.uiContext) { store.replanForHealth() }
                }
            } while (refreshRequested)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }
}
