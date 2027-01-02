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
    val days: List<MergedDay> = emptyList(),
)

/** One application-scoped job per pairing. A response in flight at unlink cannot repopulate
 * the cache or revoke a replacement device. Foreground and network events coalesce. */
internal class HistoryController(private val app: HearthFitApplication) {
    private val transport = OkHttpClient()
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
    private var generation = 0L
    private var retry: Job? = null
    private var attempts = 0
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
        if (credentials == null || (current != null && current?.identity != credentials.identity)) {
            mutableState.value = HistoryState()
            cache.clear()
        }
        attempts = 0
        current = credentials
        job = null
        refresh()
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
        awaitForeground()
        val identity = credentials.identity
        val key = credentials.vaultPublicKeyHex
        val local = app.localHealthStore
        val consented = local.resolvePendingConsentForPairing(key)
        var cached = cache.timeline(identity)
        active(ticket) {
            mutableState.value = state.value.copy(
                paired = true, consented = consented, days = cached.days,
                syncedAtMs = state.value.syncedAtMs ?: cached.syncedAtMs, background = !foreground.value,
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
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val adapter = app.healthConnectAdapter
        suspend fun download(recentOnly: Boolean) {
            currentCoroutineContext().ensureActive()
            awaitForeground()
            active(ticket) { check(state.value.queuedTypes.isEmpty()) }
            client.readMergedHistory(
                cached, now.atZone(zone).toLocalDate(), app.healthSession.currentGoalMinutes, zone,
                recentOnly = recentOnly,
                awaitScreen = {
                    awaitForeground()
                    active(ticket) { check(state.value.queuedTypes.isEmpty()) }
                    if (state.value.run?.indexingSince != null) updateRun { it.copy(indexingSince = null) }
                },
            ) {
                active(ticket) {
                    cache.save(identity, it)
                    cached = it
                    mutableState.value = state.value.copy(days = it.days, syncedAtMs = it.syncedAtMs)
                }
            }
        }

        if (consented && adapter.available) {
            val granted = adapter.getGrantedPermissions()
            val limited = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY !in granted
            val types = historyTypes(granted, adapter.detectFeatureSupport())
            active(ticket) {
                mutableState.value = state.value.copy(limited = limited, needsReadAccess = types.isEmpty())
            }
            if (types.isNotEmpty()) updateRun { it.copy(indexingSince = null) }
            else if (state.value.run?.manual == true) throw SecurityException()
            var uploaded = false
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
                    if ((uploaded || interrupted) && state.value.queuedTypes.isEmpty()) download(recentOnly = true)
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
        download(recentOnly = false)
    }

    private val VaultSyncCredentials.identity: String get() = "$deviceId/$vaultPublicKeyHex"
}
