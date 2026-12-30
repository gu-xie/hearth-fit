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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/**
 * Privacy-safe local notification payload scheduled when a rest countdown completes.
 * Never include user name, strength profile, gym name, Health data, or notes.
 */
data class RestAlertSnapshot(
    val sessionID: UUID,
    val fireAt: Instant,
    val title: String,
    val body: String,
) {
    companion object {
        fun make(session: TrainingSession?, at: Instant): RestAlertSnapshot? {
            if (session == null || session.finishedAt != null) return null
            val position = session.next ?: return null
            val restUntil = session.restUntil ?: return null
            if (!restUntil.isAfter(at)) return null

            val lift = session.plan.lifts[position.lift]
            val target = lift.sets[position.set]
            val nextSetLabel = if (target.isWarmup) {
                "Warm-up ${position.set + 1} of ${lift.warmups}"
            } else {
                "Work set ${position.set + 1 - lift.warmups} of ${lift.workingSets}"
            }
            return RestAlertSnapshot(
                sessionID = session.id,
                fireAt = restUntil,
                title = "Rest complete",
                body = "${lift.exercise.title} · $nextSetLabel",
            )
        }
    }
}

enum class RestAlertAuthorization {
    notDetermined,
    authorized,
    denied,
    unsupported,
}

interface RestAlertClient {
    suspend fun authorizationStatus(): RestAlertAuthorization
    suspend fun requestAuthorization(): Boolean
    suspend fun schedule(snapshot: RestAlertSnapshot, now: Instant)
    suspend fun cancelAll()

    /**
     * Called instead of [cancelAll] when a previously scheduled alert naturally reaches
     * `fireAt <= now` while rest alerts remain enabled and authorized. Defaults to a no-op
     * so inexact OS alarms and already-delivered completion notifications are preserved.
     */
    suspend fun onNaturalExpiry(snapshot: RestAlertSnapshot) {}
}

data class RestAlertState(
    val status: RestAlertAuthorization,
    val scheduledSnapshot: RestAlertSnapshot? = null,
)

/**
 * Serializes local rest-complete notification transitions so rapid log, adjust,
 * skip, undo, and finish actions never race or leave stale pending alerts behind.
 */
class RestAlertCoordinator(
    private val client: RestAlertClient? = null,
    private val now: () -> Instant = { Instant.now() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private data class PendingRequest(
        val snapshot: RestAlertSnapshot?,
        val expiredSnapshot: RestAlertSnapshot?,
        val enabled: Boolean,
    )

    private val lock = Any()
    private val _state = MutableStateFlow(
        RestAlertState(
            status = if (client == null) {
                RestAlertAuthorization.unsupported
            } else {
                RestAlertAuthorization.notDetermined
            },
            scheduledSnapshot = null,
        ),
    )

    val state: StateFlow<RestAlertState> = _state.asStateFlow()
    val status: RestAlertAuthorization get() = _state.value.status
    val scheduledSnapshot: RestAlertSnapshot? get() = _state.value.scheduledSnapshot

    private var pending: PendingRequest? = null
    private var promptRequested: Boolean = false
    private var hasReconciledOnce: Boolean = false
    private var drainJob: Job? = null

    fun reconcile(
        session: TrainingSession?,
        enabled: Boolean,
        at: Instant,
        requestPermissionIfNeeded: Boolean = false,
    ) {
        val snapshot = if (enabled) RestAlertSnapshot.make(session = session, at = at) else null
        val expiredSnapshot = if (enabled && snapshot == null && session != null &&
            session.finishedAt == null && session.next != null &&
            session.restUntil != null && !session.restUntil.isAfter(at)
        ) {
            RestAlertSnapshot.make(session = session, at = session.restUntil.minusMillis(1))
        } else {
            null
        }
        var jobToStart: Job? = null
        synchronized(lock) {
            // Keep an explicit tap through timer updates while the OS checks status.
            // Switching alerts off cancels it, even if the toggle is turned back on.
            promptRequested = enabled && (promptRequested || requestPermissionIfNeeded)
            pending = PendingRequest(
                snapshot = snapshot,
                expiredSnapshot = expiredSnapshot,
                enabled = enabled,
            )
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
                val request: PendingRequest
                synchronized(lock) {
                    val next = pending
                    if (next == null) {
                        if (drainJob === myJob) {
                            drainJob = null
                        }
                        return
                    }
                    pending = null
                    request = next
                }
                apply(request)
            }
        } finally {
            var restartJob: Job? = null
            synchronized(lock) {
                if (drainJob === myJob) {
                    drainJob = null
                    if (pending != null && scope.isActive) {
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

    private suspend fun apply(request: PendingRequest) {
        val activeClient = client
        if (activeClient == null) {
            _state.value = RestAlertState(
                status = RestAlertAuthorization.unsupported,
                scheduledSnapshot = null,
            )
            return
        }

        // Always refresh authorization status so returning from system Settings clears stale
        // .denied warnings even when no rest countdown is active.
        var auth = activeClient.authorizationStatus()
        _state.update { it.copy(status = auth) }

        val shouldPrompt = synchronized(lock) {
            if (pending != null) return
            // Settings can request permission even before the first countdown.
            val prompt = promptRequested && auth == RestAlertAuthorization.notDetermined
            promptRequested = false
            prompt
        }

        if (shouldPrompt) {
            activeClient.requestAuthorization()
            auth = activeClient.authorizationStatus()
            _state.update { it.copy(status = auth) }
            if (synchronized(lock) { pending != null }) return
        }

        val currentNow = now()
        val prev = scheduledSnapshot
        val isColdStart = !hasReconciledOnce
        hasReconciledOnce = true
        val snapshot = request.snapshot
        if (!request.enabled || snapshot == null || auth != RestAlertAuthorization.authorized) {
            val expiredPrev = if (request.enabled &&
                auth == RestAlertAuthorization.authorized &&
                snapshot == null
            ) {
                when {
                    prev != null && !prev.fireAt.isAfter(currentNow) -> prev
                    isColdStart && !shouldPrompt && prev == null && request.expiredSnapshot != null ->
                        request.expiredSnapshot
                    else -> null
                }
            } else {
                null
            }
            if (expiredPrev != null) {
                activeClient.onNaturalExpiry(expiredPrev)
            } else {
                activeClient.cancelAll()
            }
            _state.update { it.copy(scheduledSnapshot = null) }
            return
        }

        if (!snapshot.fireAt.isAfter(currentNow)) {
            if (prev == snapshot || (isColdStart && !shouldPrompt && prev == null)) {
                activeClient.onNaturalExpiry(snapshot)
            } else {
                activeClient.cancelAll()
            }
            _state.update { it.copy(scheduledSnapshot = null) }
            return
        }

        if (scheduledSnapshot == snapshot) {
            return
        }

        try {
            activeClient.schedule(snapshot, now = currentNow)
            _state.update { it.copy(scheduledSnapshot = snapshot) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _state.update { it.copy(scheduledSnapshot = null) }
        }
    }
}
