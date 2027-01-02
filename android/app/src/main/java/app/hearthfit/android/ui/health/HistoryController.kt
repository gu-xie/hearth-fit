package app.hearthfit.android.ui.health

import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.platform.HealthConnectIncrementalSyncResult
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.platform.HealthHistorySync
import app.hearthfit.android.platform.HistoryProgress
import app.hearthfit.android.platform.IngestCounts
import app.hearthfit.android.platform.historyTypes
import app.hearthfit.android.platform.verifiedFor
import app.hearthfit.core.HealthConnectTypeStatus
import app.hearthfit.core.TrainingSyncQueueStore
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

internal data class HistoryState(
    val paired: Boolean = false,
    val consented: Boolean = false,
    val limited: Boolean = false,
    val needsReadAccess: Boolean = false,
    val progress: HistoryProgress? = null,
    val lastImportEnd: Int? = null,
    val paused: Boolean = false,
    val run: SyncRun? = null,
    val failure: SyncFailure? = null,
    val result: RefreshResult? = null,
    val background: Boolean = false,
    val queuedTypes: Set<String> = emptySet(),
    val failedTypes: Set<String> = emptySet(),
    val readErrors: Set<String> = emptySet(),
    val localInvalid: Int = 0,
    val pendingInvalid: Int = 0,
    val outsideGrant: Int = 0,
    val receipts: Map<String, IngestCounts> = emptyMap(),
    val syncedAtMs: Long? = null,
    val successAtMs: Long? = null,
    val replica: CanonicalReplica? = null,
    val home: ReplicaHome? = null,
    val publication: Long = 0,
    val days: List<MergedDay> = emptyList(),
)

/** One application-scoped job per pairing. A response in flight at unlink cannot repopulate
 * the cache or revoke a replacement device. Foreground and network events coalesce. */
internal class HistoryController(private val app: HearthFitApplication) {
    private val files = ReplicaFiles(app)
    private val transport by lazy { OkHttpClient() }
    private val cache = HistoryCache(File(app.noBackupFilesDir, "hearthfit/merged-history"))
    private val mutableState = MutableStateFlow(HistoryState())
    val state = mutableState.asStateFlow()
    private var current: VaultSyncCredentials? = null
    private var job: Job? = null
    private var reporter: HistoryReporter? = null

    private fun releaseReporter(code: Int) {
        val stream = reporter ?: return
        stream.end(code)
        mutableState.value = state.value.copy(lastImportEnd = stream.outcome)
        reporter = null
    }
    @Volatile private var generation = 0L
    private var trainingQueue: TrainingSyncQueueStore? = null
    private var retry: Job? = null
    private var attempts = 0
    private var awaitingPull = false
    private val refreshChanges = AtomicBoolean()
    private val foreground = MutableStateFlow(true)

    @Synchronized
    fun setForeground(value: Boolean) {
        if (!value) releaseReporter(HistoryEnd.CANCELLED)
        foreground.value = value
        mutableState.value = state.value.copy(background = !value)
    }

    private suspend fun awaitForeground() {
        app.imports.awaitScreen()
        foreground.first { it }
    }

    @Synchronized
    fun importFailed() {
        mutableState.value = state.value.copy(readErrors = setOf("health_connect"))
    }

    @Synchronized
    fun recordImport(result: HealthConnectIncrementalSyncResult) {
        mutableState.value = state.value.copy(
            readErrors = result.summaries.filter { it.status == HealthConnectTypeStatus.ReadError }
                .map { it.typeKey }.toSet(),
            localInvalid = result.invalid.values.sum(),
        )
    }

    @Synchronized
    fun pending(
        key: String, types: Set<String>, error: Throwable? = null, outsideGrant: Int = 0, invalid: Int = 0,
    ) {
        if (current?.vaultPublicKeyHex != key || error is CancellationException) return
        val previous = state.value
        mutableState.value = previous.copy(
            queuedTypes = if (error == null) types else previous.queuedTypes + types,
            pendingInvalid = invalid,
            outsideGrant = outsideGrant,
            paused = error != null || previous.failedTypes.isNotEmpty(),
        )
    }

    private fun scheduleRetry(ticket: Long) {
        if (retry?.isActive == true) return
        val wait = syncRetryDelay(attempts++)
        retry = app.applicationScope.launch {
            delay(wait)
            active(ticket) { refresh() }
        }
    }

    @Synchronized
    fun refreshVaultData() {
        if (!state.value.consented || state.value.run?.manual == true) return
        refresh(force = true, manual = true)
    }

    @Synchronized
    fun configure(credentials: VaultSyncCredentials?) {
        releaseReporter(if (credentials == null) HistoryEnd.CANCELLED else HistoryEnd.SUPERSEDED)
        job?.cancel()
        retry?.cancel()
        generation++
        trainingQueue = null
        awaitingPull = false
        if (credentials == null || current?.replicaId != credentials.replicaId) {
            mutableState.value = HistoryState()
            if (credentials == null || current != null) cache.clear()
        }
        if (credentials == null) {
            if (app.vaultCredentialsStore.loadOrNull(includePaused = true)?.syncPaused == true) files.close()
            else files.unlink()
        } else {
            mutableState.value = state.value.copy(paired = true)
        }
        attempts = 0
        current = credentials
        job = null
        refresh()
    }

    private fun openReplica(credentials: VaultSyncCredentials, ticket: Long): CanonicalReplica {
        if (ticket != generation) throw CancellationException("History session ended")
        state.value.replica?.let { return it }
        // Serialize key ownership with unlink, without holding the foreground
        // lifecycle monitor across JNI loading, Keystore or database open.
        val replica = synchronized(files) {
            if (ticket != generation) throw CancellationException("History session ended")
            CanonicalReplica(files.connect(credentials))
        }
        val initial = replica.readHome()
        active(ticket) {
            if (state.value.replica != null) return@active
            val changed = trainingQueue?.let {
                replica.pendingTraining(it, app.store.log, credentials.deviceId)
            } == true
            mutableState.value = state.value.copy(
                replica = replica, syncedAtMs = replica.position().publishedMs,
                home = if (changed) replica.readHome() else initial,
            )
        }
        return state.value.replica ?: throw CancellationException("History session ended")
    }

    private fun publish(replica: CanonicalReplica) {
        mutableState.value = state.value.copy(
            home = replica.readHome(), publication = state.value.publication + 1,
        )
    }

    @Synchronized
    fun localTraining(credentials: VaultSyncCredentials) {
        if (credentials != current) return
        val queue = app.trainingSyncController.coordinator?.queueStore ?: return
        trainingQueue = queue
        val replica = state.value.replica ?: return
        if (replica.pendingTraining(queue, app.store.log, credentials.deviceId)) publish(replica)
    }

    @Synchronized
    fun localHealth(key: String, batch: app.hearthfit.android.platform.HealthConnectVaultSyncBatch) {
        if (key != current?.vaultPublicKeyHex || (batch.rawWorkouts.isEmpty() && batch.tombstones.isEmpty())) return
        val replica = state.value.replica ?: openReplica(requireNotNull(current), generation)
        replica.pendingHealth(batch)
        publish(replica)
    }

    // An upload can finish during a pinned pull. Fold acknowledgements before
    // the next request into that pull, and only follow up if one raced it.
    @Synchronized
    fun uploaded(credentials: VaultSyncCredentials) {
        if (credentials != current) return
        awaitingPull = true
        if (job?.isActive != true) refresh()
    }

    @Synchronized
    fun refresh(force: Boolean = false, manual: Boolean = false) {
        val credentials = current ?: return
        if (!force && job?.isActive == true) {
            refreshChanges.set(true)
            return
        }
        refreshChanges.set(false)
        retry?.cancel()
        releaseReporter(HistoryEnd.SUPERSEDED)
        job?.cancel()
        val ticket = ++generation
        val previous = state.value
        val requested = manual || (!force && previous.run?.manual == true)
        var run = previous.run?.takeIf { !force && previous.failure != null }
            ?: SyncRun(System.currentTimeMillis(), manual = requested)
        if (manual) mutableState.value = previous.copy(run = run, result = null)
        job = app.applicationScope.launch {
            try {
                sync(credentials, ticket) { update ->
                    active(ticket) {
                        run = update(run)
                        if (state.value.failure == null || requested) {
                            mutableState.value = state.value.copy(run = run)
                        }
                    }
                }
                active(ticket) {
                    attempts = 0
                    check(state.value.queuedTypes.isEmpty())
                    val now = System.currentTimeMillis()
                    mutableState.value = state.value.copy(
                        run = null, failure = null, failedTypes = emptySet(), paused = false, successAtMs = now,
                        result = if (requested) RefreshResult(now, run.records) else state.value.result,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: VaultSyncRevokedException) {
                active(ticket) { app.accountConnectionManager.handleRevokedByVault() }
            } catch (error: Exception) {
                active(ticket) {
                    val now = System.currentTimeMillis()
                    val failure = state.value.failure.failed(error, now)
                    mutableState.value = state.value.copy(
                        failure = failure, paused = state.value.paused || failure.visible(now),
                        result = if (requested) RefreshResult(now, null) else state.value.result,
                        run = if (requested) null else state.value.run?.copy(indexingSince = null),
                    )
                    if (error.isTransientSyncFailure()) scheduleRetry(ticket)
                }
            }
        }.also { running ->
            running.invokeOnCompletion {
                synchronized(this@HistoryController) {
                    if (ticket == generation && awaitingPull && state.value.failure == null) refresh()
                }
            }
        }
    }

    @Synchronized
    private fun active(ticket: Long, block: () -> Unit) {
        if (ticket != generation) throw CancellationException("History session ended")
        block()
    }

    private suspend fun sync(
        credentials: VaultSyncCredentials,
        ticket: Long,
        updateRun: ((SyncRun) -> SyncRun) -> Unit,
    ) {
        val replica = openReplica(credentials, ticket)
        awaitForeground()
        val identity = credentials.identity
        val key = credentials.vaultPublicKeyHex
        val local = app.localHealthStore
        val consented = local.resolvePendingConsentForPairing(key)
        active(ticket) {
            mutableState.value = state.value.copy(
                paired = true, consented = consented,
                background = !foreground.value,
                queuedTypes = if (consented) state.value.queuedTypes else emptySet(),
                receipts = if (consented) state.value.receipts else emptyMap(),
            )
        }
        val http = transport.newBuilder().addInterceptor { chain ->
            synchronized(this) {
                // OkHttp also executes the WebSocket handshake asynchronously.
                if (generation != ticket || app.vaultCredentialsStore.loadOrNull() != credentials) {
                    throw IOException("History credentials changed")
                }
                if ((chain.request().method == "POST" || chain.request().url.encodedPath.endsWith("/history-progress")) &&
                    !local.allowsUpload(key)) {
                    throw IOException("Health upload disabled")
                }
            }
            chain.proceed(chain.request())
        }.build()
        val client = requireNotNull(VaultHealthUploadClient.fromCredentialsStore(
            app.vaultCredentialsStore, app.phoneE2eeKeyStore, http,
        ))
        suspend fun pull() {
            active(ticket) { awaitingPull = false }
            val before = replica.position()
            replica.pull { request ->
                awaitForeground()
                client.replicaPage(request)
            }
            val after = replica.position()
            active(ticket) {
                val changed = before.revision != after.revision || before.zone != after.zone
                if (changed) publish(replica)
                mutableState.value = state.value.copy(syncedAtMs = after.publishedMs)
            }
        }
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val adapter = app.healthConnectAdapter
        var pulled = false
        var uploaded = false
        if (consented && adapter.available) {
            val granted = adapter.getGrantedPermissions()
            val limited = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY !in granted
            val types = historyTypes(granted, adapter.detectFeatureSupport())
            active(ticket) {
                mutableState.value = state.value.copy(limited = limited, needsReadAccess = types.isEmpty())
            }
            if (types.isNotEmpty()) updateRun { it.copy(indexingSince = null) }
            else if (state.value.run?.manual == true) throw SecurityException()
            var needsFlush = state.value.queuedTypes.isNotEmpty()
            val saved = cache.checkpoint(identity)
            // A process may have stopped after the final recent receipt but
            // before the merged page was saved.
            var interrupted = saved.cursors.values.any { !it.scanned }
            active(ticket) { mutableState.value = state.value.copy(receipts = saved.cursors.mapValues { it.value.counts }) }
            var checkpoint: HistoryProgress? = null
            fun publish(progress: HistoryProgress) {
                if (!foreground.value || !local.allowsUpload(key)) return
                val stream = reporter ?: HistoryReporter(client::openHistoryStream).also { reporter = it }
                try {
                    stream.report(progress)
                } catch (_: IOException) {
                    // A hub failure cannot undo a locally persisted receipt.
                }
            }
            val history = HealthHistorySync(
                source = adapter.historySource(),
                awaitScreen = {
                    awaitForeground()
                    active(ticket) {
                        // The scan may resume within the same day. Reclaim
                        // ownership even if the counter has not advanced.
                        if (reporter == null) checkpoint?.let(::publish)
                    }
                },
                allowed = { local.allowsUpload(key) },
                persist = { checkpoint ->
                    active(ticket) {
                        cache.save(identity, checkpoint)
                        mutableState.value = state.value.copy(receipts = checkpoint.cursors.mapValues { it.value.counts })
                    }
                },
                upload = { batch ->
                    val ack = client.uploadHealthBatch(batch).getOrThrow()
                    val count = ack.verifiedFor(batch).accepted.toInt()
                    uploaded = true
                    updateRun { it.acknowledged(count, System.currentTimeMillis()) }
                    ack
                },
                onFailure = { type, _ ->
                    active(ticket) {
                        mutableState.value = state.value.copy(failedTypes = state.value.failedTypes + type, paused = true)
                    }
                },
                refreshRequested = { refreshChanges.getAndSet(false) },
                recentReady = {
                    if (needsFlush) {
                        needsFlush = false
                        app.syncPendingLocalHealthToVault()?.getOrThrow()
                    }
                    if ((!pulled || uploaded || interrupted) && state.value.queuedTypes.isEmpty()) {
                        pull()
                        pulled = true
                    }
                    interrupted = false
                    uploaded = false
                },
                onWindow = { done, total, type ->
                    updateRun {
                        it.copy(completed = done, total = total, activeType = type,
                            indexingSince = if (type == null) System.currentTimeMillis() else null)
                    }
                },
                progress = { progress ->
                    active(ticket) {
                        mutableState.value = state.value.copy(progress = progress)
                        checkpoint = progress
                        publish(progress)
                    }
                },
                zone = zone,
            )
            var outcome = HistoryEnd.INCOMPLETE
            try {
                history.run(saved, types, limited, now)
            } catch (failure: Exception) {
                outcome = HistoryEnd.failure(failure)
                throw failure
            } finally {
                // A finished receipt already closed the stream. A bare
                // return without that receipt must never claim completion.
                synchronized(this) {
                    if (ticket == generation) releaseReporter(outcome)
                }
            }
        }
        if (!pulled || uploaded) pull()
    }

    private val VaultSyncCredentials.identity: String get() = "$deviceId/$vaultPublicKeyHex"
}
