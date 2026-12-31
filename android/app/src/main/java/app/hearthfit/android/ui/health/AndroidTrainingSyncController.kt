package app.hearthfit.android.ui.health

import app.hearthfit.android.BuildConfig
import app.hearthfit.core.TrainingSyncConflictRecord
import app.hearthfit.core.TrainingSyncCoordinator
import app.hearthfit.core.TrainingSyncTransport
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

internal enum class TrainingSyncTrigger {
    Launch,
    ForegroundStart,
    ForegroundResume,
    LocalChange,
    Reconnect,
    ConflictResolved,
    Manual,
}

/**
 * Application-scoped controller wiring [WorkoutStore], the disk-persisted [TrainingSyncCoordinator],
 * [VaultTrainingSyncClient], and [UnifiedConflictInbox] into real Android app launch,
 * foreground return, local edits, and network reconnects.
 *
 * When unpaired (`transport == null`), all sync triggers are zero-network no-ops so the app stays
 * 100% offline-first.
 */
internal class AndroidTrainingSyncController(
    private val store: WorkoutStore,
    val queueFile: File,
    private val transport: TrainingSyncTransport?,
    private val conflictInbox: UnifiedConflictInbox?,
    private val scope: CoroutineScope,
    private val now: () -> Instant = { Instant.now() },
    private val localChangeDebounceMs: Long = 250L,
    private val applyOnStoreThread: suspend (() -> Unit) -> Unit = { block -> block() },
) {
    val isConfigured: Boolean
        get() = transport != null

    val coordinator: TrainingSyncCoordinator? = transport?.let { activeTransport ->
        TrainingSyncCoordinator(
            store = store,
            transport = activeTransport,
            queueFile = queueFile,
            now = now,
            onLocalChangeQueued = { onLocalMutationQueued() },
            applyOnStoreThread = applyOnStoreThread,
        )
    }

    private val runLock = Mutex()
    private val triggerStateLock = Any()
    private var syncRunning = false
    private var syncPending = false
    private var localDebounceJob: Job? = null

    private val _openConflicts = MutableStateFlow<List<UnifiedConflict>>(emptyList())
    val openConflicts: StateFlow<List<UnifiedConflict>> = _openConflicts.asStateFlow()

    private val _openVaultConflicts = MutableStateFlow<List<VaultConflict>>(emptyList())
    val openVaultConflicts: StateFlow<List<VaultConflict>> = _openVaultConflicts.asStateFlow()

    private val _conflictError = MutableStateFlow<String?>(null)
    val conflictError: StateFlow<String?> = _conflictError.asStateFlow()

    private val _lastSyncedRevision = MutableStateFlow(coordinator?.lastSyncedRevision ?: 0L)
    val lastSyncedRevision: StateFlow<Long> = _lastSyncedRevision.asStateFlow()

    private val _lastSyncedAt = MutableStateFlow<Instant?>(null)
    val lastSyncedAt: StateFlow<Instant?> = _lastSyncedAt.asStateFlow()

    private val _pendingMutationCount = MutableStateFlow(coordinator?.queueStore?.totalQueuedCount ?: 0)
    val pendingMutationCount: StateFlow<Int> = _pendingMutationCount.asStateFlow()

    private val _lastTrigger = MutableStateFlow<TrainingSyncTrigger?>(null)
    val lastTrigger: StateFlow<TrainingSyncTrigger?> = _lastTrigger.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    private fun onLocalMutationQueued() {
        _pendingMutationCount.value = coordinator?.queueStore?.totalQueuedCount ?: 0
        if (!isConfigured) return
        synchronized(triggerStateLock) {
            localDebounceJob?.cancel()
            localDebounceJob = scope.launch(Dispatchers.IO) {
                if (localChangeDebounceMs > 0L) {
                    delay(localChangeDebounceMs)
                }
                syncNow(TrainingSyncTrigger.LocalChange)
            }
        }
    }

    /**
     * Fires a coalesced asynchronous sync pass on [scope] (`Dispatchers.IO`).
     */
    fun triggerSyncAsync(trigger: TrainingSyncTrigger): Job? {
        if (!isConfigured) return null
        return scope.launch(Dispatchers.IO) {
            syncNow(trigger)
        }
    }

    /**
     * Runs a serialized single-flight training sync + conflict inbox refresh.
     * Overlapping triggers coalesce into at most one follow-up pass so no foreground or
     * local-edit event is ever dropped while avoiding redundant parallel HTTP requests.
     */
    suspend fun syncNow(trigger: TrainingSyncTrigger): Result<Long> {
        val activeCoordinator = coordinator ?: return Result.success(0L)
        synchronized(triggerStateLock) {
            if (syncRunning) {
                syncPending = true
                return Result.success(_lastSyncedRevision.value)
            }
            syncRunning = true
        }

        var lastResult: Result<Long> = Result.success(_lastSyncedRevision.value)
        var activeTrigger = trigger
        try {
            while (true) {
                lastResult = runLock.withLock {
                    _lastTrigger.value = activeTrigger
                    val syncOutcome = runCatching { activeCoordinator.sync() }
                    _pendingMutationCount.value = activeCoordinator.queueStore.totalQueuedCount

                    syncOutcome.onSuccess { rev ->
                        _lastSyncedRevision.value = rev
                        _lastSyncedAt.value = now()
                        _syncError.value = null
                    }.onFailure { err ->
                        _syncError.value = err.message ?: "Training sync failed"
                    }

                    // Always attempt conflict inbox refresh when configured. When refresh succeeds,
                    // the inbox is authoritative for open conflicts; only fall back to push/pull
                    // conflict records when no inbox is configured or refresh failed.
                    var inboxError: String? = null
                    var inboxRefreshedAuthoritatively = false
                    conflictInbox?.let { inbox ->
                        runCatching { inbox.refresh() }
                            .onSuccess { inboxRefreshedAuthoritatively = true }
                            .onFailure { err ->
                                inboxError = err.message ?: "Couldn't refresh vault conflicts."
                            }
                    }
                    publishConflicts(
                        inboxItems = conflictInbox?.conflicts?.value.orEmpty(),
                        syncItems = if (inboxRefreshedAuthoritatively) emptyList() else activeCoordinator.openConflicts.value,
                        errorMessage = inboxError,
                    )

                    syncOutcome
                }

                val shouldRepeat = synchronized(triggerStateLock) {
                    if (syncPending) {
                        syncPending = false
                        activeTrigger = TrainingSyncTrigger.LocalChange
                        true
                    } else {
                        syncRunning = false
                        false
                    }
                }
                if (!shouldRepeat) break
            }
        } catch (t: Throwable) {
            synchronized(triggerStateLock) {
                syncRunning = false
                syncPending = false
            }
            throw t
        }
        return lastResult
    }

    /**
     * Resolves an open Vault conflict (either triage decision or training field / day-plan override)
     * and immediately pulls the resolved authoritative state into [WorkoutStore].
     */
    suspend fun resolveVaultConflict(
        conflict: VaultConflict,
        choice: VaultChoice,
    ): Result<UnifiedConflict> {
        val inbox = conflictInbox
            ?: return Result.failure(IllegalStateException("Vault conflict inbox is not connected."))
        val target = _openConflicts.value.firstOrNull { it.id == conflict.id }
            ?: inbox.conflicts.value.firstOrNull { it.id == conflict.id }
            ?: return Result.failure(IllegalArgumentException("Open conflict not found: ${conflict.id}"))
        val unifiedChoice = when (choice) {
            VaultChoice.KeepAccepted -> UnifiedConflictChoice.First
            VaultChoice.ApplyIncoming -> UnifiedConflictChoice.Second
        }
        val result = runCatching { inbox.resolve(target, unifiedChoice) }
        result.onSuccess {
            coordinator?.markConflictResolved(conflict.id)
            publishConflicts(
                inboxItems = inbox.conflicts.value,
                syncItems = emptyList(),
                errorMessage = null,
            )
            // Pull resolved state back into WorkoutStore immediately.
            syncNow(TrainingSyncTrigger.ConflictResolved)
        }.onFailure { err ->
            runCatching { inbox.refresh() }
            publishConflicts(
                inboxItems = inbox.conflicts.value,
                syncItems = coordinator?.openConflicts?.value.orEmpty(),
                errorMessage = err.message ?: "Couldn't resolve conflict. Both decisions remain preserved.",
            )
        }
        return result
    }

    fun enqueueTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: String,
    ) {
        coordinator?.enqueueTriageDecision(
            iosWorkoutId = iosWorkoutId,
            androidWorkoutId = androidWorkoutId,
            decision = decision,
        )
    }

    fun close() {
        synchronized(triggerStateLock) {
            localDebounceJob?.cancel()
            localDebounceJob = null
        }
        coordinator?.detachFromStore()
    }

    private fun publishConflicts(
        inboxItems: List<UnifiedConflict>,
        syncItems: List<TrainingSyncConflictRecord>,
        errorMessage: String?,
    ) {
        val merged = LinkedHashMap<String, UnifiedConflict>()
        for (item in inboxItems) {
            merged[item.id] = item
        }
        for (record in syncItems) {
            if (record.status == "open" && !merged.containsKey(record.conflictId)) {
                merged[record.conflictId] = record.toUnifiedConflict()
            }
        }
        val unifiedList = merged.values.toList()
        _openConflicts.value = unifiedList
        _openVaultConflicts.value = unifiedList.map { it.toVaultConflictProjection() }
        _conflictError.value = if (unifiedList.isNotEmpty() && errorMessage == null) null else errorMessage
    }

    companion object {
        fun fromCredentials(
            store: WorkoutStore,
            queueFile: File,
            credentials: VaultSyncCredentials?,
            keyStoreProvider: () -> PhoneE2eeKeyStore,
            scope: CoroutineScope,
            httpClient: OkHttpClient = OkHttpClient(),
            now: () -> Instant = { Instant.now() },
            applyOnStoreThread: suspend (() -> Unit) -> Unit = { block -> block() },
        ): AndroidTrainingSyncController {
            if (credentials == null || !credentials.isValid) {
                return AndroidTrainingSyncController(
                    store = store,
                    queueFile = queueFile,
                    transport = null,
                    conflictInbox = null,
                    scope = scope,
                    now = now,
                    applyOnStoreThread = applyOnStoreThread,
                )
            }

            val baseUrl = credentials.baseUrl.toHttpUrl()
            val allowLoopback = BuildConfig.DEBUG && credentials.allowDebugLoopbackHttp
            validateVaultBaseUrl(baseUrl, allowDebugLoopbackHttp = allowLoopback)

            val codec: CanonicalE2eeCodec = if (BuildConfig.DEBUG && !credentials.debugPrivateKeyHex.isNullOrBlank()) {
                PulseBridgeE2eeV2Codec(
                    localKeypair = E2eeKeypair.fromSecretHex(credentials.debugPrivateKeyHex),
                    peerPublicKeyHex = credentials.vaultPublicKeyHex,
                    deviceId = credentials.deviceId,
                )
            } else {
                PulseBridgeE2eeV2Codec(
                    keyStore = keyStoreProvider(),
                    peerPublicKeyHex = credentials.vaultPublicKeyHex,
                    deviceId = credentials.deviceId,
                )
            }

            val tokenProvider = { credentials.deviceToken }
            val trainingClient = VaultTrainingSyncClient(
                base = baseUrl,
                deviceToken = tokenProvider,
                e2eeCodec = codec,
                client = httpClient,
                allowDebugLoopbackHttp = allowLoopback,
            )
            val triageInbox = VaultConflictInbox(
                base = baseUrl,
                deviceToken = tokenProvider,
                e2eeCodec = codec,
                client = httpClient,
                allowDebugLoopbackHttp = allowLoopback,
            )
            val trainingFieldTransport = HttpTrainingFieldConflictTransport(
                base = baseUrl,
                deviceToken = tokenProvider,
                e2eeCodec = codec,
                client = httpClient,
                allowDebugLoopbackHttp = allowLoopback,
            )
            val unifiedInbox = UnifiedConflictInbox(
                syncInbox = triageInbox,
                trainingTransport = trainingFieldTransport,
            )

            return AndroidTrainingSyncController(
                store = store,
                queueFile = queueFile,
                transport = trainingClient,
                conflictInbox = unifiedInbox,
                scope = scope,
                now = now,
                applyOnStoreThread = applyOnStoreThread,
            )
        }
    }
}

private fun UnifiedConflict.toVaultConflictProjection(): VaultConflict = VaultConflict(
    id = id,
    pair = targetKey,
    accepted = first.label,
    incoming = second.label,
    acceptedDevice = first.deviceId,
    incomingDevice = second.deviceId,
    status = "open",
)

private fun TrainingSyncConflictRecord.toUnifiedConflict(): UnifiedConflict {
    val kind = if (entityType == "triage_decision") {
        ConflictKind.SyncConflict
    } else {
        ConflictKind.TrainingField
    }
    return UnifiedConflict(
        id = conflictId,
        kind = kind,
        targetKey = if (entityType == "triage_decision") entityId else "$entityType:$entityId.$fieldName",
        first = ConflictOption(
            deviceId = acceptedByDeviceId,
            label = summarizeConflictValue(acceptedValue),
            rawSummary = acceptedValue.toString(),
            timestamp = createdAt,
        ),
        second = ConflictOption(
            deviceId = incomingByDeviceId,
            label = summarizeConflictValue(incomingValue),
            rawSummary = incomingValue.toString(),
            timestamp = createdAt,
        ),
        entityType = entityType,
        fieldName = fieldName,
        conflictReason = conflictKind,
    )
}

private fun summarizeConflictValue(element: JsonElement): String = when (element) {
    is JsonNull -> "Cleared"
    is JsonPrimitive -> when (val raw = element.contentOrNull.orEmpty().trim()) {
        "cardio" -> "Cardio"
        "rest" -> "Rest"
        "pair" -> "Merge"
        "keep_separate" -> "Keep separate"
        else -> raw.ifEmpty { "Empty" }
    }
    else -> element.toString()
}
