package app.hearthfit.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import app.hearthfit.android.account.AccountConnectionManager
import app.hearthfit.android.account.ChromeCustomTabsAuthLauncher
import app.hearthfit.android.platform.HealthConnectV1Permissions
import app.hearthfit.android.platform.RestTimerBridge
import app.hearthfit.android.ui.AppTab
import app.hearthfit.android.ui.RootView
import app.hearthfit.android.ui.health.HealthV5DebugProvider
import app.hearthfit.android.ui.health.HealthV5LaunchBundle
import app.hearthfit.android.ui.health.TrainingSyncTrigger
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.theme.AppAppearanceStore
import app.hearthfit.android.ui.theme.DarkHearthColors
import app.hearthfit.android.ui.theme.HearthFitTheme
import app.hearthfit.android.ui.theme.LightHearthColors
import app.hearthfit.android.ui.theme.LocalAppAppearanceStore
import app.hearthfit.android.ui.theme.LocalSecureWindowController
import app.hearthfit.android.ui.theme.SecureWindowController
import app.hearthfit.core.LogImportPreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID

/**
 * Selects the active 90-day [VaultHealthRepository] for [RootView].
 *
 * Release builds (`!isDebugBuild`) ALWAYS use the paired Vault repository (or `null` when
 * unpaired) and NEVER read debug fixtures, even if a debug repository is passed.
 * Debug builds use [debugTrendRepository] ONLY when an explicit debug health launch override
 * is active (`hasDebugHealthOverride`).
 */
internal fun resolveRootTrendRepository(
    isDebugBuild: Boolean,
    hasDebugHealthOverride: Boolean,
    debugTrendRepository: VaultHealthRepository?,
    vaultTrendRepository: VaultHealthRepository?,
): VaultHealthRepository? = if (isDebugBuild && hasDebugHealthOverride) {
    debugTrendRepository
} else {
    vaultTrendRepository
}

class MainActivity : ComponentActivity() {

    private val hearthApp: HearthFitApplication
        get() = application as HearthFitApplication

    private var openTodaySignal by mutableIntStateOf(0)
    private var openTodayMorningSignal by mutableIntStateOf(0)
    private var launchTab by mutableStateOf(AppTab.Today)
    private var launchSignal by mutableIntStateOf(0)
    private var openHealthSettingsSignal by mutableIntStateOf(0)
    private var openVaultAccountSignal by mutableIntStateOf(0)
    private var debugHealthBundle by mutableStateOf<HealthV5LaunchBundle?>(null)
    private var hasDebugHealthOverride by mutableStateOf(false)
    private var healthLaunchSignal by mutableIntStateOf(0)
    private var debugFontScaleOverride by mutableStateOf<Float?>(null)
    private var appearanceOverride by mutableStateOf<Boolean?>(null)
    private var storeEpoch by mutableIntStateOf(0)

    private val isResumed = MutableStateFlow(false)

    private var pendingHealthDeferred: CompletableDeferred<Set<String>>? = null
    private var pendingHealthCallback: ((Boolean) -> Unit)? = null
    private var pendingHealthRequested: Set<String> = emptySet()

    private var pendingNotificationDeferred: CompletableDeferred<Boolean>? = null
    private var pendingNotificationCallback: ((Boolean) -> Unit)? = null

    private var pendingImportCallback: ((ByteArray) -> Unit)? = null
    private val secureWindowController by lazy { SecureWindowController { applySecureWindowFlag(hearthApp.appearanceStore.blockScreenshots.value) } }

    private val healthPermissionLauncher = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { granted ->
        val deferred = pendingHealthDeferred
        pendingHealthDeferred = null

        val callback = pendingHealthCallback
        val requested = pendingHealthRequested
        pendingHealthCallback = null
        pendingHealthRequested = emptySet()

        // Wait until Activity.onResume() has completed before re-reading granted permissions
        // or reading Health Connect records so Android 14+ foreground-only reads never race
        // onActivityResult and fail with SecurityException.
        lifecycleScope.launch {
            isResumed.first { it }
            val actualGranted = runCatching {
                hearthApp.healthConnectAdapter.getGrantedPermissions()
            }.getOrElse { granted }
            deferred?.complete(actualGranted)
            if (callback != null) {
                val hasReadAccess = requested.isNotEmpty() &&
                    (HealthConnectV1Permissions.READ_EXERCISE in actualGranted || requested.all { it in actualGranted })
                callback.invoke(hasReadAccess)
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingNotificationDeferred?.complete(granted)
        pendingNotificationDeferred = null

        val callback = pendingNotificationCallback
        pendingNotificationCallback = null
        callback?.invoke(granted)
    }

    private val exportJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val payload = hearthApp.store.jsonExport.toByteArray(Charsets.UTF_8)
                contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(payload)
                    stream.flush()
                } ?: error("Couldn’t open export destination.")
            }
            if (result.isFailure) {
                withContext(Dispatchers.Main) {
                    hearthApp.store.message = "Couldn’t export training log."
                }
            }
        }
    }

    private val exportCsvLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val payload = hearthApp.store.csvExport.toByteArray(Charsets.UTF_8)
                contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(payload)
                    stream.flush()
                } ?: error("Couldn’t open export destination.")
            }
            if (result.isFailure) {
                withContext(Dispatchers.Main) {
                    hearthApp.store.message = "Couldn’t export sets CSV."
                }
            }
        }
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val callback = pendingImportCallback
        pendingImportCallback = null
        if (uri == null || callback == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    readUpTo(input, LogImportPreview.maxImportBytes + 1)
                } ?: error("Couldn’t read selected file.")
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { bytes ->
                    callback(bytes)
                }.onFailure {
                    hearthApp.store.message = "Couldn’t read the selected file."
                }
            }
        }
    }

    internal var appliedSystemBarDarkTheme: Boolean? = null
        private set

    private fun applySystemBarsAndWindowBackground(darkTheme: Boolean) {
        val barStyle = if (darkTheme) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = barStyle,
            navigationBarStyle = barStyle,
        )
        val canvasArgb = (if (darkTheme) DarkHearthColors else LightHearthColors).canvas.toArgb()
        window.setBackgroundDrawable(ColorDrawable(canvasArgb))
        appliedSystemBarDarkTheme = darkTheme
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hide task thumbnails independently of the optional foreground capture policy.
        lifecycleScope.launch {
            hearthApp.appearanceStore.blockScreenshots.collect { applySecureWindowFlag(it) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }

        bindPlatformRequesters()
        handleLaunchIntent(intent)

        // Apply the resolved canvas background and bar icon contrast before the first frame
        // renders so there is no flash of the wrong theme on launch.
        val initialDark = appearanceOverride ?: hearthApp.appearanceStore.appearance.value.resolvesDark(
            AppAppearanceStore.isConfigurationDark(resources.configuration),
        )
        applySystemBarsAndWindowBackground(initialDark)

        setContent {
            val epoch = storeEpoch
            val activeStore = hearthApp.store
            val activeLiveAccess = hearthApp.liveAccess
            val activeSyncController by hearthApp.trainingSyncControllerFlow.collectAsState()
            val selectedAppearance by hearthApp.appearanceStore.appearance.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val fixture = if (BuildConfig.DEBUG && assets.list("")?.contains("fixtures.js") == true) {
                intent.getStringExtra("cardio")
            } else null
            val darkTheme = fixture?.let { !it.contains("light") } ?: appearanceOverride ?: selectedAppearance.resolvesDark(systemDark)

            SideEffect {
                applySystemBarsAndWindowBackground(darkTheme)
            }

            val baseDensity = LocalDensity.current
            val effectiveDensity = if (BuildConfig.DEBUG && debugFontScaleOverride != null) {
                Density(
                    density = baseDensity.density,
                    fontScale = debugFontScaleOverride!!,
                )
            } else {
                baseDensity
            }

            CompositionLocalProvider(
                LocalDensity provides effectiveDensity,
                LocalSecureWindowController provides secureWindowController,
                LocalAppAppearanceStore provides hearthApp.appearanceStore,
            ) {
                HearthFitTheme(darkTheme = darkTheme) {
                    // Reference epoch so test intent switches recompose cleanly.
                    if (epoch >= 0) {
                        val resolvedSyncController = activeSyncController ?: hearthApp.trainingSyncController
                        val useDebugHealth = BuildConfig.DEBUG && hasDebugHealthOverride
                        val resolvedTrendRepository = resolveRootTrendRepository(
                            isDebugBuild = BuildConfig.DEBUG,
                            hasDebugHealthOverride = hasDebugHealthOverride,
                            debugTrendRepository = debugHealthBundle?.trendRepository,
                            vaultTrendRepository = resolvedSyncController.trendRepository,
                        )
                        if (fixture != null && BuildConfig.DEBUG) {
                            app.hearthfit.android.ui.CardioFixture(fixture)
                        } else {
                            RootView(
                                store = activeStore,
                                liveAccess = activeLiveAccess,
                                onRequestHealthPermissions = ::requestHealthPermissions,
                                onRequestNotificationPermission = ::requestNotificationPermission,
                                onExportJsonBackup = ::exportJsonBackup,
                                onExportCsvSets = ::exportCsvSets,
                                onPickImportJson = ::pickImportJson,
                                onShareText = ::shareText,
                                onStartGoogleSignIn = ::startGoogleSignIn,
                                openTodaySignal = openTodaySignal,
                                openTodayMorningSignal = openTodayMorningSignal,
                                launchSignal = launchSignal,
                                launchTab = launchTab,
                                openHealthSettingsSignal = openHealthSettingsSignal,
                                openVaultAccountSignal = openVaultAccountSignal,
                                useApplicationHealthSession = !useDebugHealth,
                                trendRepository = resolvedTrendRepository,
                                conflictInbox = if (useDebugHealth) debugHealthBundle?.conflictInbox else null,
                                trainingSyncController = if (!useDebugHealth) {
                                    resolvedSyncController
                                } else {
                                    null
                                },
                                initialHealthUi = if (useDebugHealth) debugHealthBundle?.uiState else null,
                                healthLaunchSignal = healthLaunchSignal,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A sign-in callback is a single-use delivery, not a new launch state.
        // Keep the original intent when Android recreates this activity.
        if (!AccountConnectionManager.isAuthCallbackUri(intent.data)) setIntent(intent)
        handleLaunchIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        hearthApp.onForegroundSync(TrainingSyncTrigger.ForegroundStart)
    }

    override fun onResume() {
        super.onResume()
        isResumed.value = true
        RestTimerBridge.isAppForeground = true
        hearthApp.onForegroundSync(TrainingSyncTrigger.ForegroundResume)
        lifecycleScope.launch {
            hearthApp.store.health.refreshStatusOnResume(hearthApp.store)
        }
    }

    override fun onPause() {
        isResumed.value = false
        RestTimerBridge.isAppForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        hearthApp.healthConnectAdapter.bindPermissionRequester(null)
        hearthApp.restAlertClient.bindPermissionRequester(null)
        pendingHealthDeferred?.complete(emptySet())
        pendingHealthDeferred = null
        pendingHealthCallback = null
        pendingNotificationDeferred?.complete(false)
        pendingNotificationDeferred = null
        pendingNotificationCallback = null
        pendingImportCallback = null
        super.onDestroy()
    }

    private fun bindPlatformRequesters() {
        hearthApp.healthConnectAdapter.bindPermissionRequester { requested ->
            val deferred = CompletableDeferred<Set<String>>()
            withContext(Dispatchers.Main.immediate) {
                pendingHealthDeferred?.complete(emptySet())
                pendingHealthDeferred = deferred
                healthPermissionLauncher.launch(requested)
            }
            deferred.await()
        }

        hearthApp.restAlertClient.bindPermissionRequester {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()
            } else if (ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                true
            } else {
                val deferred = CompletableDeferred<Boolean>()
                withContext(Dispatchers.Main.immediate) {
                    pendingNotificationDeferred?.complete(false)
                    pendingNotificationDeferred = deferred
                    runCatching {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }.onFailure {
                        if (pendingNotificationDeferred === deferred) {
                            pendingNotificationDeferred = null
                        }
                        deferred.complete(false)
                    }
                }
                deferred.await()
            }
        }
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent == null) return

        val previousStore = hearthApp.store
        hearthApp.configureForLaunchIntent(intent)
        if (hearthApp.store !== previousStore) {
            storeEpoch += 1
        }

        if (BuildConfig.DEBUG) {
            val testStoreKey = intent.getStringExtra(HearthFitApplication.EXTRA_UI_TEST_STORE)
            val hasTestStore = testStoreKey != null && runCatching { UUID.fromString(testStoreKey) }.isSuccess
            val rawAppearance = intent.getStringExtra(HearthFitApplication.EXTRA_TEST_APPEARANCE)
            if (hasTestStore || rawAppearance != null) {
                appearanceOverride = when (rawAppearance?.lowercase(Locale.ROOT)) {
                    "light" -> false
                    "dark" -> true
                    else -> if (hasTestStore) null else appearanceOverride
                }
            }

            val rawFontScale = intent.getFloatExtra(EXTRA_FONT_SCALE, 0f).takeIf { it > 0f }
                ?: intent.getStringExtra(EXTRA_FONT_SCALE)?.trim()?.toFloatOrNull()?.takeIf { it > 0f }
            if (rawFontScale != null) {
                debugFontScaleOverride = rawFontScale.coerceIn(0.85f, 3.0f)
            } else if (hasTestStore) {
                debugFontScaleOverride = null
            }
        }

        HealthV5DebugProvider.parseLaunchConfig(intent)?.let { debugConfig ->
            debugConfig.darkThemeOverride?.let { appearanceOverride = it }
            if (debugConfig.seedGym) {
                val beforeSeed = hearthApp.store
                HealthV5DebugProvider.seedDebugGymIfNeeded(this, hearthApp.store)
                if (hearthApp.store !== beforeSeed) {
                    storeEpoch += 1
                }
            }
            if (debugConfig.hasHealthOverrides) {
                hasDebugHealthOverride = true
                lifecycleScope.launch {
                    val bundle = HealthV5DebugProvider.createLaunchState(debugConfig)
                    if (bundle != null) {
                        debugHealthBundle = bundle
                        healthLaunchSignal += 1
                    }
                }
            }
            parseDebugTab(debugConfig.tabName)?.let { targetTab ->
                launchTab = targetTab
                launchSignal += 1
            }
        }

        val dataUri = intent.data
        if (AccountConnectionManager.isAuthCallbackUri(dataUri)) {
            // A consumed callback must not run again after activity recreation.
            intent.data = null
            if (!hearthApp.onboardingStore.current.shouldPresentOnboarding) openVaultAccountSignal += 1
            hearthApp.applicationScope.launch {
                hearthApp.accountConnectionManager.handleAuthCallbackUri(dataUri!!)
            }
            return
        }

        val scheme = dataUri?.scheme
        val openActiveExtra = intent.getBooleanExtra(EXTRA_OPEN_ACTIVE_WORKOUT, false)
        if (scheme == "hearthfit" || openActiveExtra) {
            val host = dataUri?.host?.lowercase(Locale.ROOT)
            val mode = dataUri?.getQueryParameter("mode")?.lowercase(Locale.ROOT)
            when {
                !openActiveExtra && host == "health" -> {
                    launchTab = AppTab.Health
                    launchSignal += 1
                }
                !openActiveExtra && host == "today" && mode == "morning" -> {
                    launchTab = AppTab.Today
                    launchSignal += 1
                    openTodayMorningSignal += 1
                }
                else -> {
                    launchTab = AppTab.Today
                    launchSignal += 1
                    openTodaySignal += 1
                }
            }
        }

        when (intent.action) {
            ACTION_SHOW_PERMISSIONS_RATIONALE,
            ACTION_VIEW_PERMISSION_USAGE -> {
                openHealthSettingsSignal += 1
            }
        }
    }

    private fun requestHealthPermissions(includeMetrics: Boolean, onResult: (Boolean) -> Unit) {
        if (!hearthApp.healthConnectAdapter.available) {
            lifecycleScope.launch {
                hearthApp.store.health.refreshStatusOnResume(hearthApp.store)
            }
            onResult(false)
            return
        }
        val requested = hearthApp.healthConnectAdapter.requestedPermissions()
        pendingHealthRequested = requested
        pendingHealthCallback = onResult
        healthPermissionLauncher.launch(requested)
    }

    private fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult(NotificationManagerCompat.from(this).areNotificationsEnabled())
            return
        }
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            onResult(NotificationManagerCompat.from(this).areNotificationsEnabled())
            return
        }
        pendingNotificationCallback = onResult
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun exportJsonBackup() {
        runCatching {
            exportJsonLauncher.launch("hearth-fit-training-log.json")
        }.onFailure {
            hearthApp.store.message = "Couldn’t open the file saver on this device."
        }
    }

    private fun exportCsvSets() {
        runCatching {
            exportCsvLauncher.launch("Hearth Fit Sets.csv")
        }.onFailure {
            hearthApp.store.message = "Couldn’t open the file saver on this device."
        }
    }

    private fun pickImportJson(onBytes: (ByteArray) -> Unit) {
        pendingImportCallback = onBytes
        runCatching {
            importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }.onFailure {
            pendingImportCallback = null
            hearthApp.store.message = "Couldn’t open the file picker on this device."
        }
    }

    private fun shareText(title: String, text: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            startActivity(Intent.createChooser(shareIntent, title))
        }
    }

    private fun startGoogleSignIn() {
        hearthApp.accountConnectionManager.startGoogleSignIn(ChromeCustomTabsAuthLauncher(this))
    }

    private fun parseDebugTab(raw: String?): AppTab? =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "today" -> AppTab.Today
            "week" -> AppTab.Week
            "muscles" -> AppTab.Muscles
            "journal" -> AppTab.Journal
            "health" -> AppTab.Health
            else -> null
        }

    private fun applySecureWindowFlag(secure: Boolean) {
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    companion object {
        const val EXTRA_OPEN_ACTIVE_WORKOUT = "extra_open_active_workout"
        const val EXTRA_FONT_SCALE = "extra_font_scale"
        private const val ACTION_SHOW_PERMISSIONS_RATIONALE =
            "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE"
        private const val ACTION_VIEW_PERMISSION_USAGE =
            "android.intent.action.VIEW_PERMISSION_USAGE"

        private fun readUpTo(input: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (total < maxBytes) {
                val toRead = minOf(buffer.size, maxBytes - total)
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
            return out.toByteArray()
        }
    }
}
