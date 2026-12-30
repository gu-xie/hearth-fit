package app.hearthfit.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/**
 * Privacy-safe rest countdown data shared with the ongoing notification / lock screen.
 * Never include user name, strength profile, gym name, Health data, or notes.
 */
data class RestActivitySnapshot(
    val sessionID: UUID,
    val restToken: String,
    val restStartedAt: Instant,
    val restEndsAt: Instant,
    val nextExerciseTitle: String,
    val nextSetLabel: String,
    val supersetRoundLabel: String?,
    val completedSets: Int,
    val totalSets: Int,
    val group: TrainingGroup,
) {
    companion object {
        fun make(session: TrainingSession?, at: Instant): RestActivitySnapshot? {
            if (session == null || session.finishedAt != null) return null
            val position = session.next ?: return null
            val restUntil = session.restUntil ?: return null
            val restToken = session.currentRestToken ?: return null
            if (!restUntil.isAfter(at)) return null

            val lift = session.plan.lifts[position.lift]
            val target = lift.sets[position.set]
            val nextSetLabel = if (target.isWarmup) {
                "Warm-up ${position.set + 1} of ${lift.warmups}"
            } else {
                "Work set ${position.set + 1 - lift.warmups} of ${lift.workingSets}"
            }
            val candidateStart = session.restStartedAt
                ?: session.completed.lastOrNull()?.loggedAt
                ?: at
            val startedAt = if (candidateStart.isBefore(restUntil)) candidateStart else restUntil

            return RestActivitySnapshot(
                sessionID = session.id,
                restToken = restToken,
                restStartedAt = startedAt,
                restEndsAt = restUntil,
                nextExerciseTitle = lift.exercise.title,
                nextSetLabel = nextSetLabel,
                supersetRoundLabel = session.plan.supersetRoundLabel(position),
                completedSets = session.completed.size,
                totalSets = session.plan.totalSets,
                group = lift.exercise.muscle.group,
            )
        }
    }
}

enum class RestActivityStatus {
    idle,
    active,
    disabledByUser,
    unsupported,
    unavailable,
}

data class RestActivityRecord(
    val id: String,
    val sessionID: UUID,
    val snapshot: RestActivitySnapshot?,
)

interface RestActivityClient {
    val isSupported: Boolean
    val areActivitiesEnabled: Boolean
    fun existingActivities(): List<RestActivityRecord>
    suspend fun start(snapshot: RestActivitySnapshot): String
    suspend fun update(id: String, snapshot: RestActivitySnapshot)
    suspend fun end(id: String)
}

data class RestActivityState(
    val status: RestActivityStatus,
    val activeSnapshot: RestActivitySnapshot? = null,
)

/**
 * Serializes live rest activity transitions so rapid log, adjust, skip, and undo
 * actions cannot race out of order or leave orphaned activities behind.
 */
class RestActivityCoordinator(
    private val client: RestActivityClient? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val lock = Any()
    private val _state = MutableStateFlow(
        RestActivityState(
            status = when {
                client == null || !client.isSupported -> RestActivityStatus.unsupported
                !client.areActivitiesEnabled -> RestActivityStatus.disabledByUser
                else -> RestActivityStatus.idle
            },
            activeSnapshot = null,
        ),
    )

    val state: StateFlow<RestActivityState> = _state.asStateFlow()
    val status: RestActivityStatus get() = _state.value.status
    val activeSnapshot: RestActivitySnapshot? get() = _state.value.activeSnapshot

    private var pendingSnapshot: RestActivitySnapshot? = null
    private var hasPending: Boolean = false
    private var drainJob: Job? = null

    fun reconcile(session: TrainingSession?, at: Instant) {
        val snapshot = RestActivitySnapshot.make(session = session, at = at)
        var jobToStart: Job? = null
        synchronized(lock) {
            pendingSnapshot = snapshot
            hasPending = true
            if (drainJob == null) {
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    drain()
                }
                drainJob = job
                jobToStart = job
            }
        }
        jobToStart?.start()
    }

    suspend fun flush() {
        while (true) {
            val job = synchronized(lock) { drainJob } ?: return
            job.join()
        }
    }

    private suspend fun drain() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val desired: RestActivitySnapshot?
                synchronized(lock) {
                    if (!hasPending) {
                        if (drainJob === myJob) {
                            drainJob = null
                        }
                        return
                    }
                    desired = pendingSnapshot
                    pendingSnapshot = null
                    hasPending = false
                }
                apply(desired)
            }
        } finally {
            var restartJob: Job? = null
            synchronized(lock) {
                if (drainJob === myJob) {
                    drainJob = null
                    if (hasPending && scope.isActive) {
                        val job = scope.launch(start = CoroutineStart.LAZY) {
                            drain()
                        }
                        drainJob = job
                        restartJob = job
                    }
                }
            }
            restartJob?.start()
        }
    }

    private suspend fun apply(desired: RestActivitySnapshot?) {
        val activeClient = client
        if (activeClient == null) {
            _state.value = RestActivityState(
                status = RestActivityStatus.unsupported,
                activeSnapshot = null,
            )
            return
        }

        val existing = activeClient.existingActivities()
        if (desired == null) {
            for (record in existing) {
                activeClient.end(record.id)
            }
            val nextStatus = when {
                !activeClient.isSupported -> RestActivityStatus.unsupported
                !activeClient.areActivitiesEnabled -> RestActivityStatus.disabledByUser
                else -> RestActivityStatus.idle
            }
            _state.value = RestActivityState(status = nextStatus, activeSnapshot = null)
            return
        }

        for (record in existing) {
            if (record.sessionID != desired.sessionID) {
                activeClient.end(record.id)
            }
        }

        val matching = existing.filter { it.sessionID == desired.sessionID }
        val primary = matching.firstOrNull()
        if (primary != null) {
            for (duplicate in matching.drop(1)) {
                activeClient.end(duplicate.id)
            }
            if (primary.snapshot == desired) {
                val nextStatus = when {
                    !activeClient.isSupported -> RestActivityStatus.unsupported
                    !activeClient.areActivitiesEnabled -> RestActivityStatus.disabledByUser
                    else -> RestActivityStatus.active
                }
                _state.value = RestActivityState(status = nextStatus, activeSnapshot = desired)
                return
            }
            try {
                activeClient.update(primary.id, desired)
                _state.value = RestActivityState(
                    status = RestActivityStatus.active,
                    activeSnapshot = desired,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                activeClient.end(primary.id)
                startFresh(desired, activeClient)
            }
        } else {
            startFresh(desired, activeClient)
        }
    }

    private suspend fun startFresh(snapshot: RestActivitySnapshot, activeClient: RestActivityClient) {
        if (!activeClient.isSupported) {
            _state.value = RestActivityState(
                status = RestActivityStatus.unsupported,
                activeSnapshot = null,
            )
            return
        }
        if (!activeClient.areActivitiesEnabled) {
            _state.value = RestActivityState(
                status = RestActivityStatus.disabledByUser,
                activeSnapshot = null,
            )
            return
        }
        try {
            activeClient.start(snapshot)
            _state.value = RestActivityState(
                status = RestActivityStatus.active,
                activeSnapshot = snapshot,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _state.value = RestActivityState(
                status = RestActivityStatus.unavailable,
                activeSnapshot = null,
            )
        }
    }
}
