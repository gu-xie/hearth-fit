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
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material3.AlertDialog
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
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.live.LiveCoachSheet
import app.hearthfit.android.live.LiveSettingsSheet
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

@Composable
fun RootView(
    store: WorkoutStore,
    liveAccess: LiveAccess,
    onRequestHealthPermissions: (Boolean, (Boolean) -> Unit) -> Unit = { _, onResult -> onResult(false) },
    onRequestNotificationPermission: ((Boolean) -> Unit) -> Unit = { onResult -> onResult(false) },
    onExportJsonBackup: () -> Unit = {},
    onExportCsvSets: () -> Unit = {},
    onPickImportJson: ((ByteArray) -> Unit) -> Unit = {},
    onShareText: (String, String) -> Unit = { _, _ -> },
    openTodaySignal: Int = 0,
    openHealthSettingsSignal: Int = 0,
    onSecureWindowChange: (Boolean) -> Unit = {},
) {
    rememberStoreRevision(store)

    val liveConfigured by liveAccess.configuredFlow.collectAsState()
    val healthState by store.health.state.collectAsState()

    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableStateOf(AppTab.Today) }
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

    fun handleForegroundSync() {
        liveAccess.refresh()
        if (!store.expireRestIfNeeded()) {
            store.syncRestActivity()
        }
        store.replanForHealth()
        refreshHealthIfEnabled()
    }

    LaunchedEffect(hasSensitiveData) {
        onSecureWindowChange(hasSensitiveData)
    }

    LaunchedEffect(openTodaySignal) {
        if (openTodaySignal > 0) {
            selectedTab = AppTab.Today
        }
    }

    LaunchedEffect(openHealthSettingsSignal) {
        if (openHealthSettingsSignal > 0) {
            showHealthSettings = true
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
                                onSelectTab = { selectedTab = it },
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
                                        else -> WorkoutView(gym = gym)
                                    }
                                }

                                AppTab.Week -> WeekView()

                                AppTab.Muscles -> MusclesView()

                                AppTab.Journal -> JournalView(
                                    onOpenToday = { selectedTab = AppTab.Today },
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
private fun HearthBottomBar(
    selectedTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Rule()
        NavigationBar(
            containerColor = Brand.surface,
            contentColor = Brand.text,
            tonalElevation = 0.dp,
        ) {
            AppTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onSelectTab(tab) },
                    icon = {
                        Icon(
                            imageVector = tab.iconVector(),
                            contentDescription = null,
                        )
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
                        selectedIconColor = Brand.accent,
                        selectedTextColor = Brand.accent,
                        indicatorColor = Brand.accent.copy(alpha = 0.14f),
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
}

private fun AppTab.testTag(): String = when (this) {
    AppTab.Today -> "tab.today"
    AppTab.Week -> "tab.week"
    AppTab.Muscles -> "tab.muscles"
    AppTab.Journal -> "tab.journal"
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
