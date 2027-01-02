package app.hearthfit.android.ui.health

import app.hearthfit.android.BuildConfig
import app.hearthfit.core.TrainingSyncConflictRecord
import app.hearthfit.core.TrainingSyncCoordinator
import app.hearthfit.core.TrainingSyncQueueStore
import app.hearthfit.core.TrainingSyncTransport
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

internal fun syncRetryDelay(attempt: Int): Long {
    if (attempt < 4) return 5_000L shl attempt.coerceAtLeast(0)
    return kotlin.random.Random.nextLong(30_000L, 60_001L)
}

internal enum class TrainingSyncTrigger {
    Launch,
    Paired,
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
 * pairing, foreground return, local edits, and network reconnects.
 *
 * - When unpaired (`transport == null`), all sync triggers are zero-network no-ops so the app stays
 *   100% offline-first; if the phone was previously paired (`queueFile.exists()`), local commits
 *   made while unpaired mark the queue for reseed so nothing is lost on re-pairing.
 * - Fails closed on corrupt/wrong-schema queues or write errors without crashing launch or
 *   popping modal dialogs, exposing the error inline via [syncError].
 */
internal class AndroidTrainingSyncController(
    private val store: WorkoutStore,
    val queueFile: File,
    private val transport: TrainingSyncTransport?,
    private val conflictInbox: UnifiedConflictInbox?,
    val trendRepository: VaultHealthRepository? = null,
    private val scope: CoroutineScope,
    private val now: () -> Instant = { Instant.now() },
    private val localChangeDebounceMs: Long = 250L,
    private val applyOnStoreThread: suspend (() -> Unit) -> Unit = { block -> block() },
    val vaultIdentity: String? = null,
    private val initialError: String? = null,
    private val queueStoreOverride: TrainingSyncQueueStore? = null,
    private val onSyncSucceeded: (suspend () -> Unit)? = null,
    private val onDeviceRevoked: (() -> Unit)? = null,
    private val onVaultRoutingChanged: ((Int) -> Unit)? = null,
    private val localDeviceId: String? = null,
    private val choiceStore: ReviewChoiceStore? = null,
    private val retryDelayMs: (Int) -> Long = ::syncRetryDelay,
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
            vaultIdentity = vaultIdentity,
            queueStoreOverride = queueStoreOverride,
        )
    }

    private val runLock = Mutex()
    private val triggerStateLock = Any()
    private var syncRunning = false
    private var syncPending = false
    private var activeWaiters = ArrayList<CompletableDeferred<Result<Long>>>()
    private var pendingWaiters = ArrayList<CompletableDeferred<Result<Long>>>()
    private var localDebounceJob: Job? = null
    private var offlineRetry: Job? = null
    private var retryAttempt = 0
    private val _failure = MutableStateFlow<SyncFailure?>(null)
    val failure = _failure.asStateFlow()
    private val _latestEdit = MutableStateFlow(false)
    val latestEdit = _latestEdit.asStateFlow()
    private val _savedChoices = MutableStateFlow<Set<String>>(emptySet())
    val savedChoices = _savedChoices.asStateFlow()
    private var choicesRestored = false
    private val pendingChoices = java.util.concurrent.ConcurrentHashMap<String, UnifiedConflictChoice>()
    @Volatile private var closed = false
    private var queueErrorCollectorJob: Job? = null

    private val _openConflicts = MutableStateFlow<List<UnifiedConflict>>(emptyList())
    val openConflicts: StateFlow<List<UnifiedConflict>> = _openConflicts.asStateFlow()

    private val _openVaultConflicts = MutableStateFlow<List<VaultConflict>>(emptyList())
    val openVaultConflicts: StateFlow<List<VaultConflict>> = _openVaultConflicts.asStateFlow()

    private val _conflictError = MutableStateFlow<String?>(null)
    val conflictError: StateFlow<String?> = _conflictError.asStateFlow()

    private val _lastSyncedRevision = MutableStateFlow(coordinator?.lastSyncedRevision ?: 0L)
    val lastSyncedRevision: StateFlow<Long> = _lastSyncedRevision.asStateFlow()

    private val _lastSyncedAt = MutableStateFlow(
        coordinator?.queueStore?.state?.lastSyncedAt?.let { runCatching { Instant.parse(it) }.getOrNull() },
    )
    val lastSyncedAt: StateFlow<Instant?> = _lastSyncedAt.asStateFlow()

    private val _pendingMutationCount = MutableStateFlow(coordinator?.queueStore?.totalQueuedCount ?: 0)
    val pendingMutationCount: StateFlow<Int> = _pendingMutationCount.asStateFlow()

    private val _lastTrigger = MutableStateFlow<TrainingSyncTrigger?>(null)
    val lastTrigger: StateFlow<TrainingSyncTrigger?> = _lastTrigger.asStateFlow()

    private val _syncError = MutableStateFlow(initialError ?: coordinator?.queueStore?.queueError?.message)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    init {
        if (coordinator != null) {
            queueErrorCollectorJob = scope.launch(Dispatchers.IO) {
                coordinator.queueError.collect { err ->
                    if (err != null) {
                        _syncError.value = err.message
                        if (err.isTransientWriteError) scheduleRetry()
                    }
                }
            }
        } else if (initialError == null) {
            // Unpaired mode: zero-network no-op, never create queueFile on a never-paired device.
            // If queueFile already exists from a prior pairing, mark it for reseed on local edits
            // so edits/deletions made while unpaired upload on re-pairing.
            store.onLogCommitted = { before, after ->
                if (queueFile.exists()) {
                    runCatching {
                        val existingQueue = TrainingSyncQueueStore(queueFile, now = now)
                        if (!existingQueue.isFailedClosed) {
                            existingQueue.recordOfflineEdits(before, after)
                        }
                    }
                }
            }
        }
    }

    var onUploaded: (() -> Unit)? = null
    var onQueued: (() -> Unit)? = null

    private fun onLocalMutationQueued() {
        onQueued?.invoke()
        val qStore = coordinator?.queueStore
        _pendingMutationCount.value = qStore?.totalQueuedCount ?: 0
        qStore?.queueError?.let { err ->
            _syncError.value = err.message
            return
        }
        if (!isConfigured) return
        synchronized(triggerStateLock) {
            localDebounceJob?.cancel()
            localDebounceJob = scope.launch(Dispatchers.IO) {
                if (localChangeDebounceMs > 0L) {
                    delay(localChangeDebounceMs)
                }
                triggerSyncAsync(TrainingSyncTrigger.LocalChange)
            }
        }
    }

    /**
     * Fires a coalesced asynchronous sync pass on [scope] (`Dispatchers.IO`).
     */
    fun triggerSyncAsync(trigger: TrainingSyncTrigger): Job? {
        if (!isConfigured || closed) return null
        return scope.launch(Dispatchers.IO) {
            syncNow(trigger)
        }
    }

    /**
     * Runs a serialized single-flight training sync + conflict inbox refresh.
     * Overlapping triggers coalesce into at most one follow-up pass so no foreground or
     * local-edit event is ever dropped while avoiding redundant parallel HTTP requests.
     */
    suspend fun syncNow(trigger: TrainingSyncTrigger): Result<Long> =
        withContext(Dispatchers.IO) { syncOnWorker(trigger) }

    private suspend fun syncOnWorker(trigger: TrainingSyncTrigger): Result<Long> {
        val activeCoordinator = coordinator
        if (activeCoordinator == null) {
            val errMsg = initialError
            return if (errMsg != null) {
                _syncError.value = errMsg
                Result.failure(IllegalStateException(errMsg))
            } else {
                Result.success(0L)
            }
        }
        val waiter: CompletableDeferred<Result<Long>>? = synchronized(triggerStateLock) {
            if (syncRunning) {
                syncPending = true
                CompletableDeferred<Result<Long>>().also { pendingWaiters.add(it) }
            } else {
                syncRunning = true
                null
            }
        }
        if (waiter != null) {
            return waiter.await()
        }

        var lastResult: Result<Long> = Result.success(_lastSyncedRevision.value)
        var activeTrigger = trigger
        try {
            while (true) {
                lastResult = runLock.withLock {
                    _lastTrigger.value = activeTrigger
                    val hadEdits = activeCoordinator.queueStore.totalQueuedCount > 0
                    val syncOutcome = runCatching { activeCoordinator.sync() }
                    _pendingMutationCount.value = activeCoordinator.queueStore.totalQueuedCount

                    syncOutcome.onSuccess { rev ->
                        if (hadEdits) onUploaded?.invoke()
                        _lastSyncedRevision.value = rev
                        _lastSyncedAt.value = now()
                        _failure.value = null
                        _syncError.value = activeCoordinator.queueStore.queueError?.message
                        val needsRetry = refreshConflicts(activeCoordinator)
                        if (needsRetry) scheduleRetry() else clearRetry()
                        runCatching { onSyncSucceeded?.invoke() }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        val queueError = activeCoordinator.queueStore.queueError
                        when {
                            queueError != null -> {
                                _syncError.value = queueError.message
                                if (queueError.isTransientWriteError) scheduleRetry()
                            }
                            err is VaultSyncRevokedException -> onDeviceRevoked?.invoke()
                            err is VaultSyncRoutingException -> onVaultRoutingChanged?.invoke(err.statusCode)
                            else -> {
                                _failure.value = _failure.value.failed(err, now().toEpochMilli())
                                _syncError.value = null
                                scheduleRetry()
                            }
                        }
                    }

                    syncOutcome
                }

                val toComplete: List<CompletableDeferred<Result<Long>>>
                val shouldRepeat = synchronized(triggerStateLock) {
                    toComplete = activeWaiters
                    activeWaiters = ArrayList()
                    if (syncPending) {
                        syncPending = false
                        activeWaiters.addAll(pendingWaiters)
                        pendingWaiters.clear()
                        activeTrigger = TrainingSyncTrigger.LocalChange
                        true
                    } else {
                        syncRunning = false
                        false
                    }
                }
                for (deferred in toComplete) {
                    deferred.complete(lastResult)
                }
                if (!shouldRepeat) break
            }
        } catch (t: Throwable) {
            val stranded: List<CompletableDeferred<Result<Long>>> = synchronized(triggerStateLock) {
                syncRunning = false
                syncPending = false
                val all = ArrayList<CompletableDeferred<Result<Long>>>(activeWaiters.size + pendingWaiters.size)
                all.addAll(activeWaiters)
                all.addAll(pendingWaiters)
                activeWaiters.clear()
                pendingWaiters.clear()
                all
            }
            for (deferred in stranded) {
                deferred.complete(Result.failure(t))
            }
            throw t
        }
        return lastResult
    }

    @Synchronized
    private fun savePending() {
        if (closed) return
        val snapshot = pendingChoices.toMap()
        _savedChoices.value = snapshot.keys
        choiceStore?.write(snapshot)
    }

    private fun scheduleRetry() = synchronized(triggerStateLock) {
        if (closed || offlineRetry?.isActive == true) return@synchronized
        val wait = retryDelayMs(retryAttempt++)
        offlineRetry = scope.launch(Dispatchers.IO) {
            delay(wait)
            synchronized(triggerStateLock) { offlineRetry = null }
            triggerSyncAsync(TrainingSyncTrigger.Reconnect)
        }
    }

    private fun clearRetry() = synchronized(triggerStateLock) {
        offlineRetry?.cancel()
        offlineRetry = null
        retryAttempt = 0
    }

    // Inbox maintenance is independent of the committed push/pull. A failed refresh or
    // resolution must never quarantine the queue or turn a successful sync into a pause.
    private suspend fun refreshConflicts(active: TrainingSyncCoordinator): Boolean {
        val inbox = conflictInbox
        if (inbox == null) {
            publishConflicts(emptyList(), active.openConflicts.value, null)
            return false
        }
        var retry = false
        try {
            inbox.refresh(active.openConflicts.value)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A partial refresh may contain previously resolved items. Trust the pull.
            publishConflicts(emptyList(), active.openConflicts.value, null)
            return true
        }
        if (closed) return false
        val open = inbox.conflicts.value.map { it.id }.toSet()
        if (choiceStore != null && !choicesRestored) {
            choiceStore.read().forEach { (id, choice) -> pendingChoices.putIfAbsent(id, choice) }
            choicesRestored = true
        }
        pendingChoices.keys.retainAll(open)
        savePending()
        for (item in inbox.conflicts.value) {
            if (closed) break
            // New vaults settle fields by edit time before returning a delta.
            // Older vaults have no edit clock. Preserve the accepted field/tombstone.
            val choice = pendingChoices[item.id] ?: if (item.kind == ConflictKind.TrainingField) {
                UnifiedConflictChoice.First
            } else continue
            try {
                inbox.resolve(item, choice)
                active.markConflictResolved(item.id)
                if (item.kind == ConflictKind.TrainingField) _latestEdit.value = true
                if (pendingChoices.remove(item.id) != null) savePending()
                if (choice == UnifiedConflictChoice.Second || item.kind != ConflictKind.TrainingField) {
                    triggerSyncAsync(TrainingSyncTrigger.ConflictResolved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // This includes a 409 when another phone resolved it first. Re-read on retry.
                retry = true
                break
            }
        }
        publishConflicts(inbox.conflicts.value, emptyList(), null)
        return retry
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
            if (err.isTransientSyncFailure()) {
                pendingChoices[target.id] = unifiedChoice
                savePending()
                scheduleRetry()
            } else {
                triggerSyncAsync(TrainingSyncTrigger.Reconnect)
            }
        }
        return result
    }

    /**
     * Records a triage decision (`pair` | `keep_separate` | `undo`) locally (surviving unpaired
     * edits) and, when paired, durably enqueues it and triggers a debounced upload.
     */
    fun enqueueTriageDecision(
        iosWorkoutId: String,
        androidWorkoutId: String,
        decision: String,
    ) {
        val activeCoordinator = coordinator
        if (activeCoordinator == null) {
            store.recordTriageDecision(
                iosWorkoutId = iosWorkoutId,
                androidWorkoutId = androidWorkoutId,
                decision = decision,
            )
            return
        }
        activeCoordinator.enqueueTriageDecision(
            iosWorkoutId = iosWorkoutId,
            androidWorkoutId = androidWorkoutId,
            decision = decision,
        )
        _pendingMutationCount.value = activeCoordinator.queueStore.totalQueuedCount
        activeCoordinator.queueStore.queueError?.let { _syncError.value = it.message }
    }

    fun close() {
        synchronized(triggerStateLock) {
            closed = true
            offlineRetry?.cancel()
            offlineRetry = null
            localDebounceJob?.cancel()
            localDebounceJob = null
        }
        queueErrorCollectorJob?.cancel()
        queueErrorCollectorJob = null
        if (coordinator != null) {
            coordinator.detachFromStore()
        } else if (initialError == null) {
            store.onLogCommitted = null
        }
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
        val unifiedList = merged.values.filter { it.kind != ConflictKind.TrainingField }
        _openConflicts.value = unifiedList
        _openVaultConflicts.value = unifiedList.map { it.toVaultConflictProjection(localDeviceId) }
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
            localChangeDebounceMs: Long = 250L,
            applyOnStoreThread: suspend (() -> Unit) -> Unit = { block -> block() },
            queueStoreOverride: TrainingSyncQueueStore? = null,
            sleepGoalMinutesProvider: () -> Int = { DEFAULT_SLEEP_GOAL },
            zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
            onSyncSucceeded: (suspend () -> Unit)? = null,
            onDeviceRevoked: (() -> Unit)? = null,
            onVaultRoutingChanged: ((Int) -> Unit)? = null,
        ): AndroidTrainingSyncController {
            if (credentials == null || !credentials.isValid) {
                return AndroidTrainingSyncController(
                    store = store,
                    queueFile = queueFile,
                    transport = null,
                    conflictInbox = null,
                    trendRepository = null,
                    scope = scope,
                    now = now,
                    localChangeDebounceMs = localChangeDebounceMs,
                    applyOnStoreThread = applyOnStoreThread,
                )
            }

            return runCatching {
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

                val tokenProvider = { credentials.relayBearer }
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
                val trendsClient = VaultTrendsClient(
                    base = baseUrl,
                    deviceToken = tokenProvider,
                    e2eeCodec = codec,
                    client = httpClient,
                    allowDebugLoopbackHttp = allowLoopback,
                    sleepGoalMinutesProvider = sleepGoalMinutesProvider,
                    zoneIdProvider = zoneIdProvider,
                )

                AndroidTrainingSyncController(
                    store = store,
                    queueFile = queueFile,
                    transport = trainingClient,
                    conflictInbox = unifiedInbox,
                    trendRepository = trendsClient,
                    scope = scope,
                    now = now,
                    localChangeDebounceMs = localChangeDebounceMs,
                    applyOnStoreThread = applyOnStoreThread,
                    vaultIdentity = credentials.queueIdentity,
                    localDeviceId = credentials.deviceId,
                    choiceStore = ReviewChoiceStore(File(queueFile.path + ".choices"), credentials.queueIdentity),
                    queueStoreOverride = queueStoreOverride,
                    onSyncSucceeded = onSyncSucceeded,
                    onDeviceRevoked = onDeviceRevoked,
                    onVaultRoutingChanged = onVaultRoutingChanged,
                )
            }.getOrElse { err ->
                AndroidTrainingSyncController(
                    store = store,
                    queueFile = queueFile,
                    transport = null,
                    conflictInbox = null,
                    trendRepository = null,
                    scope = scope,
                    now = now,
                    localChangeDebounceMs = localChangeDebounceMs,
                    applyOnStoreThread = applyOnStoreThread,
                    initialError = err.message ?: "Couldn't initialize Vault training sync.",
                )
            }
        }
    }
}

private fun UnifiedConflict.toVaultConflictProjection(localId: String?): VaultConflict = VaultConflict(
    id = id,
    pair = "Duplicate workout decision",
    accepted = first.label,
    incoming = second.label,
    acceptedDevice = first.deviceId,
    incomingDevice = second.deviceId,
    acceptedName = syncConflict?.acceptedName ?: android.os.Build.MODEL.takeIf { first.deviceId == localId },
    incomingName = syncConflict?.incomingName ?: android.os.Build.MODEL.takeIf { second.deviceId == localId },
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
            rawSummary = summarizeConflictValue(acceptedValue),
            timestamp = createdAt,
        ),
        second = ConflictOption(
            deviceId = incomingByDeviceId,
            label = summarizeConflictValue(incomingValue),
            rawSummary = summarizeConflictValue(incomingValue),
            timestamp = createdAt,
        ),
        syncConflict = if (kind == ConflictKind.SyncConflict) VaultConflict(
            conflictId, entityId, summarizeConflictValue(acceptedValue), summarizeConflictValue(incomingValue),
            acceptedByDeviceId, incomingByDeviceId, status, acceptedDeviceName, incomingDeviceName,
        ) else null,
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
        "pair", "Merge" -> "Merge"
        "keep_separate", "Keep separate" -> "Keep separate"
        "undo" -> "Undo"
        else -> raw.ifEmpty { "Empty" }
    }
    else -> element.toString()
}
