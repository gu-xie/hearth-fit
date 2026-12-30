package app.hearthfit.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.live.LiveCoachSheet
import app.hearthfit.android.live.LiveSettingsSheet
import app.hearthfit.android.ui.health.CanonicalFeedSource
import app.hearthfit.android.ui.health.CanonicalVaultFeedParser
import app.hearthfit.android.ui.health.CanonicalVaultHealthRepository
import app.hearthfit.android.ui.health.HealthColors
import app.hearthfit.android.ui.health.HealthLayout
import app.hearthfit.android.ui.health.HealthScreen
import app.hearthfit.android.ui.health.HealthSession
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.HealthV2UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.UnifiedConflict
import app.hearthfit.android.ui.health.UnifiedConflictChoice
import app.hearthfit.android.ui.health.UnifiedConflictInbox
import app.hearthfit.android.ui.health.VaultChoice
import app.hearthfit.android.ui.health.VaultConflict
import app.hearthfit.android.ui.health.VaultConflictInbox
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.health.formatVaultConflictChoice
import app.hearthfit.android.ui.health.trends90
import app.hearthfit.android.ui.journal.JournalView
import app.hearthfit.android.ui.motion.MovementLibrary
import app.hearthfit.android.ui.motion.RoutinePreviewSheet
import app.hearthfit.android.ui.muscles.MusclesView
import app.hearthfit.android.ui.settings.HealthSettingsSheet
import app.hearthfit.android.ui.settings.SettingsSheet
import app.hearthfit.android.ui.setup.WelcomeView
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DialogPrivacyHost
import app.hearthfit.android.ui.theme.LocalPrivacyConcealed
import app.hearthfit.android.ui.theme.LocalPrivacySecureFlag
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PrivacyShieldContent
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.today.WorkoutView
import app.hearthfit.android.ui.week.WeekView
import app.hearthfit.android.ui.workout.ActiveWorkoutView
import app.hearthfit.android.ui.workout.WorkoutSummarySheet
import app.hearthfit.core.Exercise
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.MovementPlaybackState
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.WorkoutStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

@Composable
internal fun RootView(
    store: WorkoutStore,
    liveAccess: LiveAccess,
    onRequestHealthPermissions: (Boolean, (Boolean) -> Unit) -> Unit = { _, onResult -> onResult(false) },
    onRequestNotificationPermission: ((Boolean) -> Unit) -> Unit = { onResult -> onResult(false) },
    onExportJsonBackup: () -> Unit = {},
    onExportCsvSets: () -> Unit = {},
    onPickImportJson: ((ByteArray) -> Unit) -> Unit = {},
    onShareText: (String, String) -> Unit = { _, _ -> },
    openTodaySignal: Int = 0,
    launchSignal: Int = 0,
    launchTab: AppTab = AppTab.Today,
    openHealthSettingsSignal: Int = 0,
    healthSession: HealthSession? = null,
    useApplicationHealthSession: Boolean = true,
    canonicalFeedSource: CanonicalFeedSource? = null,
    trendRepository: VaultHealthRepository? = null,
    conflictInbox: VaultConflictInbox? = null,
    unifiedConflictInbox: UnifiedConflictInbox? = null,
    initialHealthUi: HealthV2UiState? = null,
    healthLaunchSignal: Int = 0,
    onSecureWindowChange: (Boolean) -> Unit = {},
) {
    rememberStoreRevision(store)

    val liveConfigured by liveAccess.configuredFlow.collectAsState()
    val healthState by store.health.state.collectAsState()

    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val effectiveHealthSession = remember(healthSession, useApplicationHealthSession, initialHealthUi, context) {
        when {
            healthSession != null -> healthSession
            !useApplicationHealthSession || initialHealthUi != null -> null
            else -> (context.applicationContext as? HearthFitApplication)?.healthSession
        }
    }

    var selectedTab by rememberSaveable { mutableStateOf(launchTab) }
    var healthUi by remember { mutableStateOf(initialHealthUi ?: HealthV2UiState()) }

    val effectiveTrendRepository = remember(trendRepository, canonicalFeedSource) {
        trendRepository ?: canonicalFeedSource?.let { source ->
            CanonicalVaultHealthRepository(
                source = source,
                sleepGoalProvider = { healthUi.core.goalMinutes },
            )
        }
    }

    var guideRequest by remember { mutableStateOf<GuideRequest?>(null) }
    var liveCoachRequest by remember { mutableStateOf<LiveCoachRequest?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showHealthSettings by remember { mutableStateOf(false) }
    var showLiveSettings by remember { mutableStateOf(false) }

    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val isForeground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    val hasSensitiveData = liveConfigured ||
        store.log.health?.importWorkouts == true ||
        healthState.workouts.isNotEmpty() ||
        liveCoachRequest != null ||
        showLiveSettings

    val shouldConcealDetails = !isForeground && hasSensitiveData

    fun refreshHealthIfEnabled() {
        if (store.loadFailed || store.log.health?.importWorkouts != true) return
        scope.launch { store.health.refresh(store) }
    }

    suspend fun refreshCanonicalFeed(date: LocalDate, sleepGoalMinutes: Int) {
        val source = canonicalFeedSource ?: return
        if (healthUi.sessionLoadError != null) return
        val payload = runCatching { source.fetchFeedJson(date, sleepGoalMinutes) }.getOrNull() ?: return
        val snapshot = runCatching { CanonicalVaultFeedParser.parse(payload, date) }.getOrNull() ?: return
        val session = effectiveHealthSession
        val updatedCore = if (session != null) {
            runCatching {
                session.update { current ->
                    current.copy(day = snapshot.day, offline = false).resync(snapshot.workouts)
                }
            }.getOrNull() ?: return
        } else {
            healthUi.core.copy(day = snapshot.day, offline = false).resync(snapshot.workouts)
        }
        healthUi = healthUi.copy(
            core = updatedCore,
            feedMeta = snapshot.meta,
            vaultConnected = true,
            sessionLoadError = null,
        )
    }

    fun handleForegroundSync() {
        liveAccess.refresh()
        if (!store.expireRestIfNeeded()) {
            store.syncRestActivity()
        }
        store.expireLighterPlan()
        store.replanForHealth()
        refreshHealthIfEnabled()
        if (canonicalFeedSource != null &&
            initialHealthUi == null &&
            !healthUi.core.offline &&
            healthUi.core.previous == null
        ) {
            scope.launch {
                refreshCanonicalFeed(healthUi.scoreDate, healthUi.core.goalMinutes)
            }
        }
        conflictInbox?.let { inbox ->
            scope.launch {
                runCatching { inbox.refresh() }
                    .onSuccess {
                        healthUi = healthUi.copy(vaultConflicts = inbox.conflicts.value)
                    }
                    .onFailure { error ->
                        healthUi = healthUi.copy(
                            conflictError = error.message ?: "Couldn't refresh vault conflicts.",
                        )
                    }
            }
        }
        unifiedConflictInbox?.let { inbox ->
            scope.launch {
                runCatching { inbox.refresh() }
                    .onSuccess {
                        healthUi = healthUi.copy(unifiedConflicts = inbox.conflicts.value)
                    }
                    .onFailure { error ->
                        healthUi = healthUi.copy(
                            unifiedConflicts = inbox.conflicts.value,
                            conflictError = error.message ?: "Couldn't refresh vault conflicts.",
                        )
                    }
            }
        }
    }

    LaunchedEffect(hasSensitiveData) {
        onSecureWindowChange(hasSensitiveData)
    }

    LaunchedEffect(openTodaySignal) {
        if (openTodaySignal > 0) {
            selectedTab = AppTab.Today
        }
    }

    LaunchedEffect(launchSignal, healthLaunchSignal) {
        if (launchSignal > 0) {
            selectedTab = launchTab
            if (launchTab == AppTab.Health && initialHealthUi == null && healthLaunchSignal == 0) {
                healthUi = healthUi.copy(
                    showTrends = false,
                    activeWhyTopic = null,
                    core = healthUi.core.home(),
                )
            }
        }
        if (healthLaunchSignal > 0 && initialHealthUi != null) {
            healthUi = initialHealthUi
        }
    }

    LaunchedEffect(openHealthSettingsSignal) {
        if (openHealthSettingsSignal > 0) {
            showHealthSettings = true
        }
    }

    // Load persisted #26 Health decisions when bound to HealthSession.
    LaunchedEffect(effectiveHealthSession, initialHealthUi) {
        if (initialHealthUi != null || effectiveHealthSession == null) return@LaunchedEffect
        runCatching { effectiveHealthSession.state() }
            .onSuccess { loaded ->
                healthUi = healthUi.copy(core = loaded, sessionLoadError = null)
            }
            .onFailure { error ->
                healthUi = healthUi.copy(
                    sessionLoadError = error.message ?: "Couldn't load saved Health decisions.",
                )
            }
    }

    // Fetch #32 canonical feed when bound and no pre-seeded day is present (skip when offline).
    LaunchedEffect(canonicalFeedSource, healthUi.scoreDate, healthLaunchSignal) {
        if (canonicalFeedSource == null || healthUi.core.day != null || healthUi.core.offline) {
            return@LaunchedEffect
        }
        refreshCanonicalFeed(healthUi.scoreDate, healthUi.core.goalMinutes)
    }

    // Load 90-day trends strictly from a bound VaultHealthRepository (never fabricated in release).
    LaunchedEffect(effectiveTrendRepository, healthUi.scoreDate, healthLaunchSignal) {
        val repo = effectiveTrendRepository ?: return@LaunchedEffect
        if (healthUi.trendPoints.isNotEmpty()) return@LaunchedEffect
        healthUi = healthUi.copy(trendLoading = true, trendError = null)
        runCatching { repo.trends90(healthUi.scoreDate) }
            .onSuccess { points ->
                healthUi = healthUi.copy(
                    trendPoints = points,
                    trendLoading = false,
                    trendError = null,
                )
            }
            .onFailure { error ->
                healthUi = healthUi.copy(
                    trendLoading = false,
                    trendError = error.message ?: "Couldn't load vault trends.",
                )
            }
    }

    // Observe #24 VaultConflictInbox open conflicts and refresh on bind.
    LaunchedEffect(conflictInbox) {
        val inbox = conflictInbox ?: return@LaunchedEffect
        launch {
            inbox.conflicts.collect { openConflicts ->
                healthUi = healthUi.copy(vaultConflicts = openConflicts)
            }
        }
        runCatching { inbox.refresh() }
            .onFailure { error ->
                healthUi = healthUi.copy(
                    conflictError = error.message ?: "Couldn't refresh vault conflicts.",
                )
            }
    }

    // Observe unified #24 + #32 UnifiedConflictInbox open conflicts and refresh on bind.
    LaunchedEffect(unifiedConflictInbox) {
        val inbox = unifiedConflictInbox ?: return@LaunchedEffect
        launch {
            inbox.conflicts.collect { openConflicts ->
                healthUi = healthUi.copy(unifiedConflicts = openConflicts)
            }
        }
        runCatching { inbox.refresh() }
            .onFailure { error ->
                healthUi = healthUi.copy(
                    unifiedConflicts = inbox.conflicts.value,
                    conflictError = error.message ?: "Couldn't refresh vault conflicts.",
                )
            }
    }

    val onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit = { transform ->
        if (healthUi.sessionLoadError == null) {
            val previousGoalMinutes = healthUi.core.goalMinutes
            val session = effectiveHealthSession
            if (session != null) {
                scope.launch {
                    runCatching { session.update(transform) }
                        .onSuccess { updated ->
                            healthUi = healthUi.copy(core = updated, sessionLoadError = null)
                            if (updated.goalMinutes != previousGoalMinutes &&
                                canonicalFeedSource != null &&
                                !updated.offline
                            ) {
                                refreshCanonicalFeed(healthUi.scoreDate, updated.goalMinutes)
                            }
                        }
                        .onFailure { error ->
                            healthUi = healthUi.withToast(
                                error.message ?: "Couldn't save Health decision.",
                            )
                        }
                }
            } else {
                val updated = transform(healthUi.core)
                healthUi = healthUi.copy(core = updated)
                if (updated.goalMinutes != previousGoalMinutes &&
                    canonicalFeedSource != null &&
                    !updated.offline
                ) {
                    scope.launch {
                        refreshCanonicalFeed(healthUi.scoreDate, updated.goalMinutes)
                    }
                }
            }
        }
    }

    val onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit = { conflict, choice ->
        val inbox = conflictInbox
        if (inbox == null) {
            healthUi = healthUi.copy(conflictError = "Vault conflict inbox is not connected.")
        } else {
            scope.launch {
                healthUi = healthUi.copy(
                    resolvingConflictId = conflict.id,
                    conflictError = null,
                )
                runCatching { inbox.resolve(conflict, choice) }
                    .onSuccess {
                        val chosenLabel = when (choice) {
                            VaultChoice.KeepAccepted ->
                                "${conflict.acceptedDevice}: ${formatVaultConflictChoice(conflict.accepted)}"
                            VaultChoice.ApplyIncoming ->
                                "${conflict.incomingDevice}: ${formatVaultConflictChoice(conflict.incoming)}"
                        }
                        healthUi = healthUi.copy(
                            vaultConflicts = inbox.conflicts.value,
                            resolvingConflictId = null,
                            conflictError = null,
                            toastMessage = "Resolved conflict ($chosenLabel)",
                        )
                    }
                    .onFailure { error ->
                        runCatching { inbox.refresh() }
                        healthUi = healthUi.copy(
                            vaultConflicts = inbox.conflicts.value,
                            resolvingConflictId = null,
                            conflictError = error.message
                                ?: "Couldn't resolve conflict. Both decisions remain preserved.",
                        )
                    }
            }
        }
    }

    val onResolveUnifiedConflict: (UnifiedConflict, UnifiedConflictChoice) -> Unit = { conflict, choice ->
        val inbox = unifiedConflictInbox
        if (inbox == null) {
            healthUi = healthUi.copy(conflictError = "Vault conflict inbox is not connected.")
        } else {
            scope.launch {
                healthUi = healthUi.copy(
                    resolvingConflictId = conflict.id,
                    conflictError = null,
                )
                runCatching { inbox.resolve(conflict, choice) }
                    .onSuccess {
                        val chosenOption = when (choice) {
                            UnifiedConflictChoice.First -> conflict.first
                            UnifiedConflictChoice.Second -> conflict.second
                        }
                        healthUi = healthUi.copy(
                            unifiedConflicts = inbox.conflicts.value,
                            resolvingConflictId = null,
                            conflictError = null,
                            toastMessage = "Resolved conflict (${chosenOption.deviceId}: ${chosenOption.label})",
                        )
                        if (canonicalFeedSource != null && initialHealthUi == null && !healthUi.core.offline) {
                            refreshCanonicalFeed(healthUi.scoreDate, healthUi.core.goalMinutes)
                        }
                    }
                    .onFailure { error ->
                        runCatching { inbox.refresh() }
                        healthUi = healthUi.copy(
                            unifiedConflicts = inbox.conflicts.value,
                            resolvingConflictId = null,
                            conflictError = error.message
                                ?: "Couldn't resolve conflict. Both decisions remain preserved.",
                        )
                    }
            }
        }
    }

    val onRefreshConflicts: () -> Unit = {
        scope.launch {
            var errorMessage: String? = null
            conflictInbox?.let { inbox ->
                runCatching { inbox.refresh() }
                    .onSuccess {
                        healthUi = healthUi.copy(vaultConflicts = inbox.conflicts.value)
                    }
                    .onFailure { error ->
                        errorMessage = error.message ?: "Couldn't refresh vault conflicts."
                    }
            }
            unifiedConflictInbox?.let { inbox ->
                runCatching { inbox.refresh() }
                    .onSuccess {
                        healthUi = healthUi.copy(unifiedConflicts = inbox.conflicts.value)
                    }
                    .onFailure { error ->
                        healthUi = healthUi.copy(unifiedConflicts = inbox.conflicts.value)
                        errorMessage = error.message ?: "Couldn't refresh vault conflicts."
                    }
            }
            healthUi = healthUi.copy(conflictError = errorMessage)
        }
    }

    // Keep the rest deadline independent of the selected tab and any open sheet,
    // but only run in-app expiration while resumed so backgrounded compositions
    // never clear restUntil early and cancel Android's inexact completion alarm.
    val restUntil = store.log.active?.restUntil
    LaunchedEffect(restUntil, isForeground) {
        if (!isForeground) return@LaunchedEffect
        val deadline = restUntil ?: return@LaunchedEffect
        val remainingMs = Duration.between(Instant.now(), deadline).toMillis()
        if (remainingMs > 0L) {
            delay(remainingMs)
        }
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        if (!store.expireRestIfNeeded()) return@LaunchedEffect
        if (remainingMs > 0L && store.log.effectiveRestAlertsEnabled) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    // Initial foreground sync + ongoing ON_RESUME synchronization.
    LaunchedEffect(store, liveAccess) {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            handleForegroundSync()
        }
    }

    DisposableEffect(lifecycleOwner, store, liveAccess) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                handleForegroundSync()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Refresh Health workouts when a session finishes or when opening Journal.
    LaunchedEffect(store.log.history.firstOrNull()?.id) {
        refreshHealthIfEnabled()
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == AppTab.Journal) {
            refreshHealthIfEnabled()
        }
    }

    val actions = remember(
        context,
        onRequestHealthPermissions,
        onRequestNotificationPermission,
        onExportJsonBackup,
        onExportCsvSets,
        onPickImportJson,
        onShareText,
    ) {
        object : AppActions {
            override val guideVisible: Boolean get() = guideRequest != null

            override fun selectTab(tab: AppTab) {
                selectedTab = tab
            }

            override fun openGuide(request: GuideRequest) {
                guideRequest = request
            }

            override fun openLiveCoach(request: LiveCoachRequest) {
                liveCoachRequest = request
            }

            override fun openSettings() {
                showSettings = true
            }

            override fun openHealthSettings() {
                showHealthSettings = true
            }

            override fun openLiveSettings() {
                showLiveSettings = true
            }

            override fun requestHealthPermissions(includeMetrics: Boolean, onResult: (Boolean) -> Unit) {
                onRequestHealthPermissions(includeMetrics, onResult)
            }

            override fun requestNotificationPermission(onResult: (Boolean) -> Unit) {
                onRequestNotificationPermission(onResult)
            }

            override fun exportJsonBackup() {
                onExportJsonBackup()
            }

            override fun exportCsvSets() {
                onExportCsvSets()
            }

            override fun pickImportJson(onBytes: (ByteArray) -> Unit) {
                onPickImportJson(onBytes)
            }

            override fun shareText(title: String, text: String) {
                onShareText(title, text)
            }

            override fun guideFor(exercise: Exercise): MovementGuide? =
                MovementLibrary.guide(context, exercise)
        }
    }

    CompositionLocalProvider(
        LocalWorkoutStore provides store,
        LocalLiveAccess provides liveAccess,
        LocalAppActions provides actions,
        LocalPrivacyConcealed provides shouldConcealDetails,
        LocalPrivacySecureFlag provides hasSensitiveData,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas),
        ) {
            val gym = store.log.gym
            when {
                store.loadFailed -> {
                    LoadFailureScreen(onRetry = { store.reload() })
                }

                gym == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brand.canvas)
                            .systemBarsPadding(),
                    ) {
                        WelcomeView()
                    }
                }

                else -> {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        containerColor = Brand.canvas,
                        bottomBar = {
                            HearthBottomBar(
                                selectedTab = selectedTab,
                                unresolved = healthUi.core.unresolved,
                                onSelectTab = { selectedTab = it },
                                hasUnresolvedConflict = healthUi.hasAnyConflict,
                                badgeText = healthUi.badgeText,
                            )
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .consumeWindowInsets(innerPadding),
                        ) {
                            when (selectedTab) {
                                AppTab.Today -> {
                                    val activeSession = store.log.active
                                    val summarySession = store.completedSummarySession
                                    when {
                                        activeSession != null -> ActiveWorkoutView(session = activeSession)
                                        summarySession != null -> WorkoutSummarySheet(session = summarySession)
                                        else -> WorkoutView(
                                            gym = gym,
                                            healthUi = healthUi,
                                            onCoreChange = onCoreChange,
                                        )
                                    }
                                }

                                AppTab.Week -> WeekView()

                                AppTab.Muscles -> MusclesView()

                                AppTab.Journal -> JournalView(
                                    onOpenToday = { selectedTab = AppTab.Today },
                                )

                                AppTab.Health -> HealthScreen(
                                    state = healthUi,
                                    onUiChange = { nextUi ->
                                        healthUi = nextUi.copy(
                                            core = healthUi.core,
                                            vaultConflicts = healthUi.vaultConflicts,
                                            unifiedConflicts = healthUi.unifiedConflicts,
                                            feedMeta = healthUi.feedMeta,
                                            vaultConnected = healthUi.vaultConnected,
                                            sessionLoadError = healthUi.sessionLoadError,
                                            resolvingConflictId = healthUi.resolvingConflictId,
                                            conflictError = healthUi.conflictError,
                                            trendPoints = healthUi.trendPoints,
                                            trendLoading = healthUi.trendLoading,
                                            trendError = healthUi.trendError,
                                        )
                                    },
                                    onCoreChange = onCoreChange,
                                    onPermissions = { showHealthSettings = true },
                                    onOpenToday = { previewLighter ->
                                        if (previewLighter) {
                                            onCoreChange { it.previewLighter() }
                                        }
                                        selectedTab = AppTab.Today
                                    },
                                    onResolveVaultConflict = onResolveVaultConflict,
                                    onResolveUnifiedConflict = onResolveUnifiedConflict,
                                    onRefreshConflicts = onRefreshConflicts,
                                )
                            }
                        }
                    }
                }
            }

            // Layered full-screen modal sheets so Settings can open Health/Live settings,
            // Live Coach can open Guide previews, and PrivacyShieldOverlay covers everything.
            if (showSettings) {
                FullScreenSheetContainer(onDismiss = { showSettings = false }) {
                    SettingsSheet(onDismiss = { showSettings = false })
                }
            }

            if (showHealthSettings) {
                FullScreenSheetContainer(onDismiss = { showHealthSettings = false }) {
                    HealthSettingsSheet(onDismiss = { showHealthSettings = false })
                }
            }

            if (showLiveSettings) {
                FullScreenSheetContainer(onDismiss = { showLiveSettings = false }) {
                    LiveSettingsSheet(onDismiss = { showLiveSettings = false })
                }
            }

            liveCoachRequest?.let { request ->
                val effectiveRequest = remember(request) {
                    if (request.onOpenGuideClip != null) {
                        request
                    } else {
                        request.copy(
                            onOpenGuideClip = { clip ->
                                guideRequest = GuideRequest(
                                    routine = MovementRoutine(clip.exercise),
                                    initialPlayback = MovementPlaybackState(
                                        exercise = clip.exercise,
                                        seconds = clip.start,
                                        angle = clip.angle,
                                        halfSpeed = clip.halfSpeed,
                                        playing = true,
                                    ),
                                )
                            },
                        )
                    }
                }
                FullScreenSheetContainer(onDismiss = { liveCoachRequest = null }) {
                    LiveCoachSheet(
                        request = effectiveRequest,
                        onDismiss = { liveCoachRequest = null },
                    )
                }
            }

            guideRequest?.let { request ->
                FullScreenSheetContainer(onDismiss = { guideRequest = null }) {
                    RoutinePreviewSheet(
                        request = request,
                        onDismiss = { guideRequest = null },
                    )
                }
            }

            if (shouldConcealDetails) {
                PrivacyShieldContent()
            }
        }

        val errorMessage = store.message
        if (errorMessage != null) {
            AlertDialog(
                onDismissRequest = { store.message = null },
                title = {
                    Text(
                        text = "Hearth Fit",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                },
                text = {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.secondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { store.message = null }) {
                        Text("OK", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                    }
                },
                containerColor = Brand.surface,
            )
        }
    }
}

@Composable
private fun FullScreenSheetContainer(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val hostInsets = androidx.compose.foundation.layout.WindowInsets.systemBars
        .asPaddingValues()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
        ),
    ) {
        DialogPrivacyHost(fullScreen = true) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brand.canvas)
                    .padding(hostInsets),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {},
                    color = Brand.canvas,
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
internal fun HearthBottomBar(
    selectedTab: AppTab,
    unresolved: Int = 0,
    onSelectTab: (AppTab) -> Unit,
    hasUnresolvedConflict: Boolean = false,
    badgeText: String? = when {
        hasUnresolvedConflict -> "!"
        unresolved > 0 -> unresolved.toString()
        else -> null
    },
) {
    val brand = Brand.colors
    val colors = remember(brand) { HealthColors(brand) }
    val badgeContainer = if (hasUnresolvedConflict) Brand.danger else Brand.caution
    val badgeContent = when {
        hasUnresolvedConflict -> Brand.onAccent
        brand.isDark -> colors.onCaution
        else -> Brand.onAccent
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.m3NavBg),
    ) {
        Rule()
        NavigationBar(
            containerColor = colors.m3NavBg,
            contentColor = Brand.text,
            tonalElevation = 0.dp,
        ) {
            AppTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onSelectTab(tab) },
                    icon = {
                        Box(
                            modifier = Modifier
                                .size(HealthLayout.indicatorWidth, HealthLayout.indicatorHeight)
                                .background(
                                    if (isSelected) colors.m3PillBg else Color.Transparent,
                                    HealthLayout.pill,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            BadgedBox(
                                badge = {
                                    if (tab == AppTab.Health && !badgeText.isNullOrBlank()) {
                                        Badge(
                                            containerColor = badgeContainer,
                                            contentColor = badgeContent,
                                            modifier = Modifier.testTag("tab.health.badge"),
                                        ) {
                                            Text(
                                                text = badgeText,
                                                style = HealthType.microLabel.copy(fontWeight = FontWeight.Bold),
                                            )
                                        }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = tab.iconVector(),
                                    contentDescription = null,
                                )
                            }
                        }
                    },
                    label = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            maxLines = 1,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = colors.m3PillFg,
                        selectedTextColor = colors.m3PillFg,
                        indicatorColor = Color.Transparent,
                        unselectedIconColor = Brand.secondary,
                        unselectedTextColor = Brand.secondary,
                    ),
                    modifier = Modifier.testTag(tab.testTag()),
                )
            }
        }
    }
}

private fun AppTab.iconVector(): ImageVector = when (this) {
    AppTab.Today -> Icons.Rounded.FitnessCenter
    AppTab.Week -> Icons.Rounded.CalendarMonth
    AppTab.Muscles -> Icons.Rounded.AccessibilityNew
    AppTab.Journal -> Icons.AutoMirrored.Rounded.MenuBook
    AppTab.Health -> Icons.Rounded.Favorite
}

private fun AppTab.testTag(): String = when (this) {
    AppTab.Today -> "tab.today"
    AppTab.Week -> "tab.week"
    AppTab.Muscles -> "tab.muscles"
    AppTab.Journal -> "tab.journal"
    AppTab.Health -> "tab.health"
}

@Composable
private fun LoadFailureScreen(
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .systemBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = Brand.caution,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = "Couldn’t open your log",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Brand.text,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Your file is unchanged. Try again before recording a workout.",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
                textAlign = TextAlign.Center,
            )
            MainActionButton(
                text = "Try again",
                onClick = onRetry,
                modifier = Modifier.testTag("retryLoadLog"),
            )
        }
    }
}
