package app.hearthfit.android

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.hearthfit.android.account.AccountConnectionManager
import app.hearthfit.android.account.AccountControlPlaneClient
import app.hearthfit.android.account.AccountSessionStore
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.live.VaultAiKeysClient
import app.hearthfit.android.ui.theme.AppAppearanceStore
import app.hearthfit.android.ui.health.AndroidTrainingSyncController
import app.hearthfit.android.ui.health.HealthSession
import app.hearthfit.android.ui.health.HistoryController
import app.hearthfit.android.ui.health.PhoneE2eeKeyStore
import app.hearthfit.android.ui.health.TrainingSyncTrigger
import app.hearthfit.android.ui.health.VaultDebugLaunchConfig
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.health.VaultHealthUploadClient
import app.hearthfit.android.ui.health.VaultSyncCredentials
import app.hearthfit.android.ui.health.VaultSyncRevokedException
import app.hearthfit.android.ui.health.VaultSyncCredentialsStore
import app.hearthfit.android.ui.onboarding.OnboardingV2Store
import app.hearthfit.android.platform.DisabledRestActivityClient
import app.hearthfit.android.platform.FixtureHealthClient
import app.hearthfit.android.platform.HealthConnectAdapter
import app.hearthfit.android.platform.HealthConnectVaultSyncBatch
import app.hearthfit.android.platform.ImportGate
import app.hearthfit.android.platform.InvalidHealthRecords
import app.hearthfit.android.platform.LocalHealthConnectStore
import app.hearthfit.android.platform.LocalHealthSyncOutcome
import app.hearthfit.android.platform.MorningNotificationScheduler
import app.hearthfit.android.platform.RestActivityAndroidClient
import app.hearthfit.android.platform.RestAlertAndroidClient
import app.hearthfit.android.platform.RestTimerBridge
import app.hearthfit.android.platform.permittedHistory
import app.hearthfit.core.LocalLog
import app.hearthfit.core.RestActivityClient
import app.hearthfit.core.RestAlertClient
import app.hearthfit.core.WorkoutHealthClient
import app.hearthfit.core.WorkoutStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class HearthFitApplication : Application() {

    internal val healthSession by lazy {
        HealthSession(File(noBackupFilesDir, "health/decisions-v1.json"))
    }

    internal val imports = ImportGate()
    private val foregroundRequests = Channel<TrainingSyncTrigger>(Channel.CONFLATED)

    internal val history by lazy { HistoryController(this) }

    internal val localHealthStore by lazy {
        LocalHealthConnectStore(this).also { store ->
            store.onConsentChanged = { history.refresh(force = true) }
        }
    }

    internal val appearanceStore by lazy {
        AppAppearanceStore(this)
    }

    internal val onboardingStore by lazy {
        OnboardingV2Store.create(this)
    }

    internal val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Keep local mutation writes ordered with queue initialization and replacement.
    internal val syncWrites = CoroutineScope(applicationScope.coroutineContext + Dispatchers.IO.limitedParallelism(1))

    internal val vaultCredentialsStore by lazy {
        VaultSyncCredentialsStore(File(noBackupFilesDir, "hearthfit/vault-credentials-v1.json"), defaultSyncQueueFile())
    }

    internal val phoneE2eeKeyStore by lazy {
        PhoneE2eeKeyStore(this)
    }

    internal val accountSessionStore by lazy {
        AccountSessionStore(this)
    }

    internal val accountControlPlaneClient by lazy {
        AccountControlPlaneClient()
    }

    internal val accountConnectionManager by lazy {
        AccountConnectionManager(
            sessionStore = accountSessionStore,
            keyStoreProvider = { phoneE2eeKeyStore },
            controlPlaneClient = accountControlPlaneClient,
            vaultCredentialsProvider = { vaultCredentialsStore.loadOrNull(includePaused = true) },
            applyVaultCredentials = { creds -> configureVaultCredentials(creds) },
            pauseVaultSyncWithoutDeletingKeys = { pauseVaultSyncKeepingKeys() },
            unsyncedCountProvider = {
                if (::trainingSyncController.isInitialized) {
                    trainingSyncController.pendingMutationCount.value
                } else {
                    0
                }
            },
            scope = applicationScope,
            onVaultLinked = { creds ->
                if (::liveAccess.isInitialized) {
                    liveAccess.onVaultLinked(creds)
                }
            },
            onVaultUnlinked = {
                if (::liveAccess.isInitialized) {
                    liveAccess.clearVaultCache()
                }
            },
        )
    }

    @Volatile
    internal lateinit var trainingSyncController: AndroidTrainingSyncController
        private set

    private val _trainingSyncControllerFlow = MutableStateFlow<AndroidTrainingSyncController?>(null)
    internal val trainingSyncControllerFlow: StateFlow<AndroidTrainingSyncController?> =
        _trainingSyncControllerFlow.asStateFlow()

    internal val trendRepository: VaultHealthRepository?
        get() = if (::trainingSyncController.isInitialized) trainingSyncController.trendRepository else null

    internal val healthUploadClient: VaultHealthUploadClient?
        get() = VaultHealthUploadClient.fromCredentialsStore(
            credentialsStore = vaultCredentialsStore,
            keyStore = phoneE2eeKeyStore,
        )

    internal fun persistHealthPage(batch: HealthConnectVaultSyncBatch) {
        val key = vaultCredentialsStore.loadOrNull()?.takeIf { it.isValid }?.vaultPublicKeyHex
        localHealthStore.ingest(batch, pairedVaultPubkeyHex = key)
        if (key != null) history.localHealth(key, batch)
    }

    internal suspend fun syncPendingLocalHealthToVault(): Result<LocalHealthSyncOutcome>? {
        val creds = vaultCredentialsStore.loadOrNull()?.takeIf { it.isValid } ?: return null
        val key = creds.vaultPublicKeyHex
        return try {
            val client = healthUploadClient ?: return null
            var invalid = 0
            localHealthStore.syncPendingToVault(
                vaultPubkeyHex = key,
                awaitScreen = imports::awaitScreen,
                filter = ::permittedPending,
                onFailure = { type, error ->
                    if (error is InvalidHealthRecords) invalid += error.count
                    history.pending(key, setOf(type), error, invalid = invalid)
                },
                uploadBatch = { part ->
                    check(vaultCredentialsStore.loadOrNull() == creds && localHealthStore.allowsUpload(key))
                    client.uploadHealthBatch(part)
                },
            ).onSuccess {
                history.pending(key, emptySet(), outsideGrant = it.outsideGrant)
                if (it.uploadedRecordCount > 0) history.uploaded(creds)
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (error is VaultSyncRevokedException && vaultCredentialsStore.loadOrNull() == creds) {
                accountConnectionManager.handleRevokedByVault()
            } else {
                history.pending(key, setOf("health_connect"), error)
            }
            Result.failure(error)
        }
    }

    private suspend fun permittedPending(batch: HealthConnectVaultSyncBatch) =
        batch.permittedHistory(
            healthConnectAdapter.getGrantedPermissions(),
            healthConnectAdapter.detectFeatureSupport(),
        )

    private var connectivityCallbackRegistered = false

    lateinit var healthConnectAdapter: HealthConnectAdapter
        private set

    lateinit var restActivityClient: RestActivityAndroidClient
        private set

    lateinit var restAlertClient: RestAlertAndroidClient
        private set

    @Volatile
    lateinit var liveAccess: LiveAccess
        private set

    @Volatile
    lateinit var store: WorkoutStore
        private set

    @Volatile
    private var activeLogFile: File = File("")

    @Volatile
    private var activeTestSignature: String? = null

    @Volatile
    private var activeDebugVaultCredentials: VaultSyncCredentials? = null

    override fun onCreate() {
        super.onCreate()
        imports.observe(this)
        healthConnectAdapter = HealthConnectAdapter(this)
        restActivityClient = RestActivityAndroidClient(this)
        restAlertClient = RestAlertAndroidClient(this)
        activeLogFile = defaultLogFile()
        liveAccess = LiveAccess(this)
        bindLiveAccessToVault(liveAccess)
        store = WorkoutStore(
            file = LocalLog(activeLogFile),
            syncWrites = syncWrites,
            healthClient = healthConnectAdapter,
            restActivityClient = restActivityClient,
            restAlertClient = restAlertClient,
        )
        val initialCreds = VaultDebugLaunchConfig.resolveAndPersist(null, activeLogFile)
            ?: vaultCredentialsStore.loadOrNull()
        // Account restoration opens its own Keystore entries and creates the HTTP
        // client. Start it alongside local history instead of doing both in Compose.
        applicationScope.launch { accountConnectionManager }
        wireTrainingSync(
            credentials = initialCreds,
            queueFile = defaultSyncQueueFile(),
        )
        val hasExistingTraining = store.log.gym != null ||
            store.log.selectedGymID != null ||
            store.log.setupGymID != null ||
            store.log.history.isNotEmpty() ||
            store.log.active != null
        val savedSession = runCatching { accountSessionStore.loadSessionOrNull() }.getOrNull()
        onboardingStore.reconcileLaunchState(
            hasExistingTrainingData = hasExistingTraining,
            isPaired = initialCreds != null && initialCreds.isValid,
            isAccountLinked = !savedSession?.linkedVaultId.isNullOrBlank(),
            isSignedIn = savedSession != null,
        )
        applicationScope.launch {
            for (request in foregroundRequests) {
                imports.awaitScreen()
                // Fold the network callback and activity return into one refresh.
                delay(150)
                imports.awaitScreen()
                try {
                    refreshForeground(foregroundRequests.tryReceive().getOrNull() ?: request)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A transient keystore / storage failure must not kill the request consumer.
                    android.util.Log.w("ForegroundSync", "Refresh unavailable")
                }
            }
        }
        registerReconnectCallback()
        wireRestTimerBridge()
        runCatching { MorningNotificationScheduler.create(this).rescheduleIfEnabled() }
    }

    internal fun onForegroundSync(trigger: TrainingSyncTrigger) {
        foregroundRequests.trySend(trigger)
    }

    private fun refreshForeground(trigger: TrainingSyncTrigger) {
        liveAccess.refresh()
        history.refresh()
        val controller = trainingSyncControllerFlow.value ?: return
        if (!controller.isConfigured) {
            val newlyPaired = VaultDebugLaunchConfig.resolveAndPersist(null, activeLogFile)
                ?: vaultCredentialsStore.loadOrNull()
            if (newlyPaired != null && newlyPaired.isValid && controller === trainingSyncController) {
                wireTrainingSync(
                    credentials = newlyPaired,
                    queueFile = activeQueueFile(),
                    trigger = TrainingSyncTrigger.Paired,
                )
                return
            }
        }
        controller.triggerSyncAsync(trigger)
    }

    internal fun configureVaultCredentials(credentials: VaultSyncCredentials?) {
        activeDebugVaultCredentials = null
        if (credentials == null) {
            vaultCredentialsStore.clear()
            if (::liveAccess.isInitialized) {
                liveAccess.clearVaultCache()
            }
        } else {
            vaultCredentialsStore.save(credentials)
            if (::liveAccess.isInitialized) {
                liveAccess.refresh()
            }
        }
        wireTrainingSync(
            credentials = credentials,
            queueFile = activeQueueFile(),
            trigger = if (credentials != null) TrainingSyncTrigger.Paired else TrainingSyncTrigger.Launch,
        )
        if (credentials != null && credentials.isValid) {
            applicationScope.launch {
                runCatching { syncPendingLocalHealthToVault() }
            }
        }
    }

    /**
     * Stops active sync without removing pinned vault credentials from disk
     * (used when the account switches to a different vault and waits for explicit owner confirmation).
     */
    internal fun pauseVaultSyncKeepingKeys() {
        activeDebugVaultCredentials = null
        vaultCredentialsStore.loadOrNull()?.let { vaultCredentialsStore.save(it.copy(syncPaused = true)) }
        wireTrainingSync(
            credentials = null,
            queueFile = activeQueueFile(),
            trigger = TrainingSyncTrigger.Launch,
        )
    }

    private fun activeQueueFile(): File = if (activeLogFile == defaultLogFile()) {
        defaultSyncQueueFile()
    } else {
        File("${activeLogFile.path}.sync-queue.json")
    }

    /**
     * Applies isolated UI-test launch extras in debug builds only.
     * Preserves the existing store across configuration changes when the launch signature matches.
     */
    fun configureForLaunchIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return

        val rawTestKey = intent.getStringExtra(EXTRA_UI_TEST_STORE)
        val validTestKey = rawTestKey?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
        val healthMode = intent.getStringExtra(EXTRA_TEST_HEALTH)
        val liveActivityMode = intent.getStringExtra(EXTRA_TEST_LIVE_ACTIVITY)
        val restAlertsMode = intent.getStringExtra(EXTRA_TEST_REST_ALERTS)
        val hasVaultExtras = VaultDebugLaunchConfig.hasVaultExtras(intent)

        if (validTestKey == null && liveActivityMode != "disabled" && !hasVaultExtras) return

        val signature = listOf(
            validTestKey.orEmpty(),
            healthMode.orEmpty(),
            liveActivityMode.orEmpty(),
            restAlertsMode.orEmpty(),
            VaultDebugLaunchConfig.signatureFragment(intent),
        ).joinToString("|")
        if (signature == activeTestSignature) return

        val logFile = if (validTestKey != null) {
            File(filesDir, "UITests/$validTestKey.json")
        } else {
            defaultLogFile()
        }

        val resolvedLiveAccess = if (validTestKey != null) {
            LiveAccess(this, account = "uitest-$validTestKey")
        } else {
            LiveAccess(this)
        }

        val resolvedHealthClient: WorkoutHealthClient? = if (validTestKey != null) {
            when (healthMode) {
                "fixture" -> FixtureHealthClient()
                "fixture-core" -> FixtureHealthClient.coreFixture()
                "real", "emulator" -> healthConnectAdapter
                else -> null
            }
        } else {
            healthConnectAdapter
        }

        val resolvedRestActivityClient: RestActivityClient = if (liveActivityMode == "disabled") {
            DisabledRestActivityClient()
        } else {
            restActivityClient
        }

        val resolvedRestAlertClient: RestAlertClient? = if (validTestKey != null) {
            if (restAlertsMode == "enabled" || restAlertsMode == "emulator") {
                restAlertClient
            } else {
                null
            }
        } else {
            restAlertClient
        }

        val resolvedVaultCreds = VaultDebugLaunchConfig.resolveAndPersist(intent, logFile)
            ?: vaultCredentialsStore.loadOrNull()
        activeDebugVaultCredentials = if (BuildConfig.DEBUG) resolvedVaultCreds else null
        val resolvedQueueFile = if (validTestKey != null) {
            File("${logFile.path}.sync-queue.json")
        } else {
            defaultSyncQueueFile()
        }

        activeTestSignature = signature
        activeLogFile = logFile
        liveAccess = resolvedLiveAccess
        bindLiveAccessToVault(liveAccess)
        store = WorkoutStore(
            file = LocalLog(logFile),
            syncWrites = syncWrites,
            healthClient = resolvedHealthClient,
            restActivityClient = resolvedRestActivityClient,
            restAlertClient = resolvedRestAlertClient,
        )
        wireTrainingSync(
            credentials = resolvedVaultCreds,
            queueFile = resolvedQueueFile,
        )
        wireRestTimerBridge()
        runCatching { MorningNotificationScheduler.create(this).rescheduleIfEnabled() }
    }

    /**
     * Allows instrumented UI tests to inject custom isolated store and live-access instances.
     */
    fun overrideForTesting(
        testStore: WorkoutStore,
        testLiveAccess: LiveAccess = liveAccess,
        signature: String = "manual-${UUID.randomUUID()}",
    ) {
        if (!BuildConfig.DEBUG) return
        activeTestSignature = signature
        activeLogFile = testStore.logFile
        liveAccess = testLiveAccess
        bindLiveAccessToVault(liveAccess)
        store = testStore
        val resolvedVaultCreds = VaultDebugLaunchConfig.resolveAndPersist(null, activeLogFile)
            ?: activeDebugVaultCredentials
            ?: vaultCredentialsStore.loadOrNull()
        wireTrainingSync(
            credentials = resolvedVaultCreds,
            queueFile = File("${activeLogFile.path}.sync-queue.json"),
        )
        wireRestTimerBridge()
        runCatching { MorningNotificationScheduler.create(this).rescheduleIfEnabled() }
    }

    private fun defaultLogFile(): File = File(filesDir, "HearthFit/training.json")

    private fun defaultSyncQueueFile(): File = File(noBackupFilesDir, "hearthfit/training-sync-queue-v1.json")

    private fun wireTrainingSync(
        credentials: VaultSyncCredentials?,
        queueFile: File,
        trigger: TrainingSyncTrigger = TrainingSyncTrigger.Launch,
    ) {
        val target = store
        syncWrites.launch {
            if (target !== store) return@launch
            if (::trainingSyncController.isInitialized) {
                trainingSyncController.close()
            }
            // Open local history in parallel with the independent upload transports.
            history.configure(credentials)
            trainingSyncController = AndroidTrainingSyncController.fromCredentials(
                store = target,
                queueFile = queueFile,
                credentials = credentials,
                keyStoreProvider = { phoneE2eeKeyStore },
                scope = applicationScope,
                applyOnStoreThread = { publish ->
                    withContext(Dispatchers.Main.immediate) { publish() }
                },
                sleepGoalMinutesProvider = { healthSession.currentGoalMinutes },
                onSyncSucceeded = {
                    if (::liveAccess.isInitialized) {
                        liveAccess.syncWithVault()
                    }
                },
                onDeviceRevoked = {
                    if (credentials == vaultCredentialsStore.loadOrNull()) {
                        accountConnectionManager.handleRevokedByVault()
                    }
                },
                onVaultRoutingChanged = { status ->
                    if (credentials == vaultCredentialsStore.loadOrNull()) {
                        accountConnectionManager.handleVaultRoutingChange(status)
                    }
                },
            )
            if (credentials != null) {
                trainingSyncController.onUploaded = { history.uploaded(credentials) }
                trainingSyncController.onQueued = { history.localTraining(credentials) }
                history.localTraining(credentials)
            }
            _trainingSyncControllerFlow.value = trainingSyncController
            trainingSyncController.triggerSyncAsync(trigger)
        }
    }

    private fun bindLiveAccessToVault(target: LiveAccess) {
        target.bindVaultSync(
            credentialsProvider = {
                activeDebugVaultCredentials ?: vaultCredentialsStore.loadOrNull()
            },
            transportFactory = { creds ->
                VaultAiKeysClient.fromCredentials(
                    credentials = creds,
                    keyStoreProvider = { phoneE2eeKeyStore },
                )
            },
            onDeviceRevoked = {
                accountConnectionManager.handleRevokedByVault()
            },
        )
    }

    private fun registerReconnectCallback() {
        if (connectivityCallbackRegistered) return
        runCatching {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    private var validated: Network? = null

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                            if (validated == network) validated = null
                            return
                        }
                        if (validated == network) return
                        validated = network
                        onForegroundSync(TrainingSyncTrigger.Reconnect)
                        accountConnectionManager.onNetworkAvailable()
                    }

                    override fun onLost(network: Network) {
                        if (validated == network) validated = null
                        accountConnectionManager.onNetworkLost()
                    }
                },
            )
            connectivityCallbackRegistered = true
        }
    }

    private fun wireRestTimerBridge() {
        RestTimerBridge.logFileProvider = { activeLogFile }
        RestTimerBridge.activeRestProvider = {
            if (store.loadFailed) {
                null
            } else {
                store.log.active?.let { active ->
                    RestTimerBridge.ActiveRestState(
                        sessionID = active.id.toString(),
                        restUntilMillis = active.restUntil?.toEpochMilli(),
                        restAlertsEnabled = store.log.effectiveRestAlertsEnabled,
                    )
                }
            }
        }
        RestTimerBridge.adjustRest = { seconds, sessionID, restToken ->
            store.adjustRestFromIntent(by = seconds, sessionID = sessionID, restToken = restToken)
        }
        RestTimerBridge.skipRest = { sessionID, restToken ->
            store.skipRestFromIntent(sessionID = sessionID, restToken = restToken)
        }
    }

    companion object {
        const val EXTRA_UI_TEST_STORE = "HEARTH_UI_TEST_STORE"
        const val EXTRA_TEST_HEALTH = "HEARTH_TEST_HEALTH"
        const val EXTRA_TEST_LIVE_ACTIVITY = "HEARTH_TEST_LIVE_ACTIVITY"
        const val EXTRA_TEST_REST_ALERTS = "HEARTH_TEST_REST_ALERTS"
        const val EXTRA_TEST_APPEARANCE = "HEARTH_TEST_APPEARANCE"
    }
}
