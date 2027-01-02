package app.hearthfit.android.ui.health

import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.platform.HealthHistorySync
import app.hearthfit.android.platform.HistoryProgress
import app.hearthfit.android.platform.historyTypes
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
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
    val paused: Boolean = false,
    val run: SyncRun? = null,
    val failure: SyncFailure? = null,
    val result: RefreshResult? = null,
    val background: Boolean = false,
    val queuedTypes: Set<String> = emptySet(),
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
    private var generation = 0L
    private var retry: Job? = null
    private var attempts = 0
    private val foreground = MutableStateFlow(true)

    @Synchronized
    fun setForeground(value: Boolean) {
        foreground.value = value
        mutableState.value = state.value.copy(background = !value)
    }

    private suspend fun awaitForeground() {
        app.imports.awaitScreen()
        foreground.first { it }
    }

    @Synchronized
    fun pending(key: String, types: Set<String>, error: Throwable? = null) {
        if (current?.vaultPublicKeyHex != key || error is CancellationException) return
        val previous = state.value
        // A foreground import can fail independently of the history pass. Record the
        // outage alongside the pending types so it never flashes a waiting chip.
        val transient = error?.takeIf { it.isTransientSyncFailure() }
        mutableState.value = previous.copy(
            queuedTypes = types,
            failure = if (transient == null) previous.failure
                else previous.failure.failed(transient, System.currentTimeMillis()),
        )
        if (transient != null && job?.isActive != true) scheduleRetry(generation)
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
        if (!force && job?.isActive == true) return
        retry?.cancel()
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
                    if (state.value.queuedTypes.isNotEmpty()) scheduleRetry(ticket)
                    val now = System.currentTimeMillis()
                    mutableState.value = state.value.copy(
                        run = null, failure = null, paused = false, successAtMs = now,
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
                        failure = failure, paused = failure.visible(now),
                        result = if (requested) RefreshResult(now, null) else state.value.result,
                        run = state.value.run?.copy(indexingSince = null),
                    )
                    scheduleRetry(ticket)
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
        val cached = cache.timeline(identity)
        active(ticket) {
            mutableState.value = state.value.copy(
                paired = true, consented = consented, days = cached.days,
                syncedAtMs = state.value.syncedAtMs ?: cached.syncedAtMs, background = !foreground.value,
                queuedTypes = if (consented) state.value.queuedTypes else emptySet(),
            )
        }
        val http = transport.newBuilder().addInterceptor { chain ->
            active(ticket) {
                if (app.vaultCredentialsStore.loadOrNull() != credentials) {
                    throw IOException("History credentials changed")
                }
                if (chain.request().method == "POST" && !local.allowsUpload(key)) {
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
        var readError: Exception? = null
        if (consented && adapter.available) {
            try {
                val granted = adapter.getGrantedPermissions()
                val limited = HealthConnectReadSet.READ_HEALTH_DATA_HISTORY !in granted
                val types = historyTypes(granted, adapter.detectFeatureSupport())
                active(ticket) {
                    mutableState.value = state.value.copy(limited = limited, needsReadAccess = types.isEmpty())
                }
                if (types.isNotEmpty()) updateRun { it.copy(indexingSince = null) }
                else if (state.value.run?.manual == true) throw SecurityException()
                if (state.value.queuedTypes.isNotEmpty()) app.syncPendingLocalHealthToVault()?.getOrThrow()
                var lastSent = -1
                HealthHistorySync(
                    source = adapter.historySource(),
                    awaitScreen = ::awaitForeground,
                    allowed = { local.allowsUpload(key) },
                    persist = { checkpoint -> active(ticket) { cache.save(identity, checkpoint) } },
                    upload = { batch ->
                        val ack = client.uploadHealthBatch(batch).getOrThrow()
                        val count = batch.rawWorkouts.size + ack.acceptedSleep + ack.acceptedHrv +
                            ack.acceptedRhr + ack.acceptedHeartRate + ack.acceptedVitals +
                            ack.acceptedBody + ack.acceptedActivity
                        active(ticket) {
                            attempts = 0
                            mutableState.value = state.value.copy(failure = null, paused = false)
                        }
                        updateRun { it.acknowledged(count, System.currentTimeMillis()) }
                    },
                    onWindow = { done, total, type ->
                        updateRun {
                            it.copy(completed = done, total = total, activeType = type,
                                indexingSince = if (type == null) System.currentTimeMillis() else null)
                        }
                    },
                    progress = { progress ->
                        active(ticket) { mutableState.value = state.value.copy(progress = progress) }
                        val percent = progress.completed * 100 / progress.total
                        if (percent > lastSent || progress.finished) {
                            try {
                                client.reportHistory(progress)
                                lastSent = percent
                            } catch (_: IOException) {
                                // A hub outage must not roll back a Vault acknowledgement.
                            }
                        }
                    },
                    zone = zone,
                ).run(cache.checkpoint(identity), types, limited, now)
            } catch (error: Exception) {
                if (error is CancellationException || error is VaultSyncRevokedException) throw error
                readError = error
            }
        }
        currentCoroutineContext().ensureActive()
        awaitForeground()
        client.readMergedHistory(
            cached, now.atZone(zone).toLocalDate(), app.healthSession.currentGoalMinutes, zone,
            awaitScreen = {
                awaitForeground()
                // Once the feed answers, the following downloads aren't final indexing.
                if (state.value.run?.indexingSince != null) updateRun { it.copy(indexingSince = null) }
            },
        ) {
            active(ticket) {
                cache.save(identity, it)
                mutableState.value = state.value.copy(days = it.days, syncedAtMs = it.syncedAtMs)
            }
        }
        readError?.let { throw it }
    }

    private val VaultSyncCredentials.identity: String get() = "$deviceId/$vaultPublicKeyHex"
}
