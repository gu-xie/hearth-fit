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
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

internal data class HistoryState(
    val paired: Boolean = false,
    val consented: Boolean = false,
    val limited: Boolean = false,
    val needsReadAccess: Boolean = false,
    val progress: HistoryProgress? = null,
    val paused: Boolean = false,
    val pauseReason: String? = null,
    val syncedAtMs: Long? = null,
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
    private var blockedSince: Instant? = null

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
        blockedSince = null
        current = credentials
        job = null
        refresh()
    }

    @Synchronized
    fun refresh(force: Boolean = false) {
        val credentials = current ?: return
        if (!force && job?.isActive == true) return
        retry?.cancel()
        job?.cancel()
        val ticket = ++generation
        job = app.applicationScope.launch {
            try {
                sync(credentials, ticket)
                active(ticket) { attempts = 0; blockedSince = null }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: VaultSyncRevokedException) {
                active(ticket) { app.accountConnectionManager.handleRevokedByVault() }
            } catch (error: Exception) {
                active(ticket) {
                    val now = Instant.now()
                    blockedSince = if (error.isTransientSyncFailure()) null else blockedSince ?: now
                    val sustained = blockedSince?.plusSeconds(900)?.let { !now.isBefore(it) } == true
                    val reason = if (!sustained) null else when (error) {
                        is VaultHttpException, is VaultProtocolException -> error.message
                        is SecurityException -> "Health Connect access is unavailable"
                        else -> "Could not validate the saved history or vault response"
                    }
                    mutableState.value = state.value.copy(paused = sustained, pauseReason = reason)
                    val wait = syncRetryDelay(attempts++)
                    retry = app.applicationScope.launch {
                        delay(wait)
                        active(ticket) { refresh() }
                    }
                }
            }
        }
    }

    @Synchronized
    private fun active(ticket: Long, block: () -> Unit) {
        if (ticket != generation) throw CancellationException("History session ended")
        block()
    }

    private suspend fun sync(credentials: VaultSyncCredentials, ticket: Long) {
        app.imports.awaitScreen()
        val identity = credentials.identity
        val key = credentials.vaultPublicKeyHex
        val local = app.localHealthStore
        val consented = local.resolvePendingConsentForPairing(key)
        val cached = cache.timeline(identity)
        active(ticket) {
            mutableState.value = HistoryState(paired = true, consented = consented, days = cached.days, syncedAtMs = cached.syncedAtMs)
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
                var lastSent = -1
                HealthHistorySync(
                    source = adapter.historySource(),
                    awaitScreen = app.imports::awaitScreen,
                    allowed = { local.allowsUpload(key) },
                    persist = { checkpoint -> active(ticket) { cache.save(identity, checkpoint) } },
                    upload = { batch -> client.uploadHealthBatch(batch).getOrThrow() },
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
        app.imports.awaitScreen()
        client.readMergedHistory(
            cached, now.atZone(zone).toLocalDate(), app.healthSession.currentGoalMinutes, zone,
            awaitScreen = app.imports::awaitScreen,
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
