package app.hearthfit.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import app.hearthfit.android.platform.HealthV5ReminderTime
import app.hearthfit.android.platform.MorningNotificationScheduler
import app.hearthfit.android.ui.health.AndroidTrainingSyncController
import app.hearthfit.android.ui.health.BedtimeGoalSheet
import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.Decision
import app.hearthfit.android.ui.health.EffortReviewBottomSheet
import app.hearthfit.android.ui.health.HealthColors
import app.hearthfit.android.ui.health.HealthLayout
import app.hearthfit.android.ui.health.HealthPage
import app.hearthfit.android.ui.health.HealthSession
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.HealthV5Copy
import app.hearthfit.android.ui.health.HealthV5Screen
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.TrainingSyncTrigger
import app.hearthfit.android.ui.health.UnifiedWorkout
import app.hearthfit.android.ui.health.VaultChoice
import app.hearthfit.android.ui.health.VaultConflict
import app.hearthfit.android.ui.health.VaultConflictInbox
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.health.WhyBottomSheet
import app.hearthfit.android.ui.health.formatVaultConflictChoice
import app.hearthfit.android.ui.health.resolveTriagePairIds
import app.hearthfit.android.ui.health.reviewWorkout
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

internal const val EVENING_START_HOUR: Int = 18

internal fun defaultDayPhase(clock: Clock = Clock.systemDefaultZone()): DayPhase =
    if (LocalTime.now(clock).hour >= EVENING_START_HOUR) DayPhase.Evening else DayPhase.Morning

internal fun millisUntilNextDayPhaseBoundary(clock: Clock = Clock.systemDefaultZone()): Long {
    val now = ZonedDateTime.now(clock)
    val nextBoundary = if (now.hour < EVENING_START_HOUR) {
        now.toLocalDate().atTime(EVENING_START_HOUR, 0).atZone(now.zone)
    } else {
        now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
    }
    return Duration.between(now.toInstant(), nextBoundary.toInstant()).toMillis().coerceAtLeast(1L)
}

internal fun syncLiveClockState(
    current: HealthV5UiState,
    clock: Clock = Clock.systemDefaultZone(),
): HealthV5UiState {
    val liveDate = LocalDate.now(clock)
    val livePhase = if (current.showPostWorkoutSummary) {
        DayPhase.PostWorkout
    } else {
        defaultDayPhase(clock)
    }
    return if (current.dayPhase == livePhase && current.scoreDate == liveDate) {
        current
    } else {
        current.copy(
            dayPhase = livePhase,
            scoreDate = liveDate,
        )
    }
}

internal fun applyOpenTodayMorning(
    current: HealthV5UiState,
    clock: Clock = Clock.systemDefaultZone(),
    pinnedFixturePhase: DayPhase? = null,
): HealthV5UiState {
    val resolvedPhase = pinnedFixturePhase?.takeIf { it != DayPhase.PostWorkout }
        ?: defaultDayPhase(clock)
    return current.copy(
        dayPhase = resolvedPhase,
        showPostWorkoutSummary = false,
        showBedtimeSheet = false,
        activeWhyTopic = null,
        workoutExpanded = false,
    )
}

internal suspend fun runLiveClockSyncLoop(
    clock: Clock,
    updateState: ((HealthV5UiState) -> HealthV5UiState) -> Unit,
) {
    while (true) {
        updateState { syncLiveClockState(it, clock) }
        delay(millisUntilNextDayPhaseBoundary(clock))
    }
}

internal suspend fun reloadTrends(
    repository: VaultHealthRepository?,
    scoreDate: LocalDate,
    updateState: ((HealthV5UiState) -> HealthV5UiState) -> Unit,
): Boolean {
    val repo = repository ?: return false
    updateState { it.copy(trendLoading = true, trendError = null) }
    return runCatching { repo.trends90(scoreDate) }
        .fold(
            onSuccess = { points ->
                updateState { current ->
                    if (current.scoreDate != scoreDate) {
                        current
                    } else {
                        current.copy(
                            trendPoints = points,
                            trendLoading = false,
                            trendError = null,
                        )
                    }
                }
                true
            },
            onFailure = { error ->
                if (error is CancellationException) throw error
                updateState { current ->
                    if (current.scoreDate != scoreDate) {
                        current
                    } else {
                        current.copy(
                            trendLoading = false,
                            trendError = error.message ?: "Couldn't load vault trends.",
                        )
                    }
                }
                false
            },
        )
}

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
    openTodayMorningSignal: Int = 0,
    launchSignal: Int = 0,
    launchTab: AppTab = AppTab.Today,
    openHealthSettingsSignal: Int = 0,
    healthSession: HealthSession? = null,
    useApplicationHealthSession: Boolean = true,
    trendRepository: VaultHealthRepository? = null,
    conflictInbox: VaultConflictInbox? = null,
    trainingSyncController: AndroidTrainingSyncController? = null,
    initialHealthUi: HealthV5UiState? = null,
    healthLaunchSignal: Int = 0,
    onSecureWindowChange: (Boolean) -> Unit = {},
    clock: Clock = Clock.systemDefaultZone(),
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

    val morningScheduler = remember(context) { MorningNotificationScheduler.create(context) }

    var selectedTab by rememberSaveable { mutableStateOf(launchTab) }
    var healthUi by remember {
        mutableStateOf(
            initialHealthUi ?: HealthV5UiState(
                scoreDate = LocalDate.now(clock),
                dayPhase = defaultDayPhase(clock),
                reminderPrompt = morningScheduler.initialPromptState(),
            ),
        )
    }
    var trendRefreshSignal by remember { mutableIntStateOf(0) }
    var pausedSinceLastResume by remember { mutableStateOf(false) }
    var previousSelectedTab by remember { mutableStateOf(selectedTab) }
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

    fun handleForegroundSync(refreshTrends: Boolean = true) {
        liveAccess.refresh()
        if (initialHealthUi == null) {
            healthUi = syncLiveClockState(healthUi, clock)
        }
        if (!store.expireRestIfNeeded()) {
            store.syncRestActivity()
        }
        store.expireLighterPlan()
        store.replanForHealth()
        refreshHealthIfEnabled()
        trainingSyncController?.triggerSyncAsync(TrainingSyncTrigger.ForegroundResume)
        if (refreshTrends && trendRepository != null) {
            trendRefreshSignal += 1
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
    }

    LaunchedEffect(hasSensitiveData) {
        onSecureWindowChange(hasSensitiveData)
    }

    // Keep dayPhase and scoreDate tracking the live clock across 18:00 and midnight boundaries.
    LaunchedEffect(clock, initialHealthUi, isForeground) {
        if (initialHealthUi != null || !isForeground) return@LaunchedEffect
        runLiveClockSyncLoop(clock) { transform ->
            healthUi = transform(healthUi)
        }
    }

    LaunchedEffect(openTodaySignal) {
        if (openTodaySignal > 0) {
            selectedTab = AppTab.Today
        }
    }

    LaunchedEffect(openTodayMorningSignal) {
        if (openTodayMorningSignal > 0) {
            selectedTab = AppTab.Today
            healthUi = applyOpenTodayMorning(
                current = healthUi,
                clock = clock,
                pinnedFixturePhase = initialHealthUi?.dayPhase,
            )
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

    // Deliver the local-only "Your day is ready" morning reminder once overnight readiness arrives.
    LaunchedEffect(healthUi.readinessScore, healthUi.scoreDate, initialHealthUi) {
        if (healthUi.readinessScore != null && initialHealthUi == null) {
            morningScheduler.notifyIfDayReadyToday(healthUi.scoreDate)
        }
    }

    // Load 90-day trends strictly from a bound VaultHealthRepository (never fabricated in release).
    LaunchedEffect(trendRepository, healthUi.scoreDate, healthLaunchSignal, trendRefreshSignal) {
        reloadTrends(
            repository = trendRepository,
            scoreDate = healthUi.scoreDate,
        ) { transform ->
            healthUi = transform(healthUi)
        }
    }

    // Observe #24 VaultConflictInbox open conflicts and refresh on bind.
    LaunchedEffect(conflictInbox, trainingSyncController) {
        if (conflictInbox != null) {
            launch {
                conflictInbox.conflicts.collect { openConflicts ->
                    healthUi = healthUi.copy(vaultConflicts = openConflicts)
                }
            }
            runCatching { conflictInbox.refresh() }
                .onFailure { error ->
                    healthUi = healthUi.copy(
                        conflictError = error.message ?: "Couldn't refresh vault conflicts.",
                    )
                }
        } else if (trainingSyncController != null) {
            launch {
                trainingSyncController.openVaultConflicts.collect { openConflicts ->
                    healthUi = healthUi.copy(
                        vaultConflicts = openConflicts,
                        vaultConnected = trainingSyncController.isConfigured,
                    )
                }
            }
            launch {
                trainingSyncController.conflictError.collect { err ->
                    healthUi = healthUi.copy(conflictError = err)
                }
            }
            launch {
                trainingSyncController.syncError.collect { err ->
                    healthUi = healthUi.copy(syncError = err)
                }
            }
            launch {
                trainingSyncController.lastSyncedAt.collect { syncedAt ->
                    healthUi = healthUi.copy(
                        vaultConnected = trainingSyncController.isConfigured,
                        lastSyncedLabel = syncedAt?.let { "Synced" } ?: healthUi.lastSyncedLabel,
                    )
                }
            }
        }
    }

    // Apply pulled Vault triage decisions from WorkoutStore into HealthViewState without echoing back.
    val syncedTriageDecisions = store.log.triageDecisions
    LaunchedEffect(syncedTriageDecisions) {
        val decisions = syncedTriageDecisions ?: return@LaunchedEffect
        if (decisions.isEmpty() || healthUi.sessionLoadError != null) return@LaunchedEffect
        val session = effectiveHealthSession
        if (session != null) {
            runCatching { session.update { it.applySyncedTriageDecisions(decisions) } }
                .onSuccess { updated ->
                    healthUi = healthUi.copy(core = updated)
                }
        } else {
            healthUi = healthUi.copy(core = healthUi.core.applySyncedTriageDecisions(decisions))
        }
    }

    val onUiChange: (HealthV5UiState) -> Unit = { nextUi ->
        val effectiveDayPhase = when {
            initialHealthUi != null -> nextUi.dayPhase
            nextUi.showPostWorkoutSummary -> DayPhase.PostWorkout
            else -> defaultDayPhase(clock)
        }
        healthUi = nextUi.copy(
            dayPhase = effectiveDayPhase,
            core = healthUi.core,
            vaultConflicts = healthUi.vaultConflicts,
            sessionLoadError = healthUi.sessionLoadError,
            resolvingConflictId = healthUi.resolvingConflictId,
            conflictError = healthUi.conflictError,
            syncError = healthUi.syncError,
            trendPoints = healthUi.trendPoints,
            trendLoading = healthUi.trendLoading,
            trendError = healthUi.trendError,
        )
    }

    val onTriageDecision: (UnifiedWorkout, String) -> Unit = { workout, decision ->
        val pair = resolveTriagePairIds(workout, store.log.triageDecisions)
        if (pair != null) {
            val (iosId, androidId) = pair
            val controller = trainingSyncController
            if (controller != null) {
                controller.enqueueTriageDecision(
                    iosWorkoutId = iosId,
                    androidWorkoutId = androidId,
                    decision = decision,
                )
            } else {
                store.recordTriageDecision(
                    iosWorkoutId = iosId,
                    androidWorkoutId = androidId,
                    decision = decision,
                )
            }
        }
    }

    val onUndoTriage: () -> Unit = {
        val currentRoute = healthUi.core.route
        val previousRoute = healthUi.core.previous
        if (previousRoute != null) {
            val allPairIds = currentRoute.edits.keys + previousRoute.edits.keys
            for (ids in allPairIds) {
                val curEdit = currentRoute.edits[ids]
                val prevEdit = previousRoute.edits[ids]
                if (curEdit?.decision != prevEdit?.decision) {
                    val pair = resolveTriagePairIds(
                        ids = ids,
                        workouts = previousRoute.workouts + currentRoute.workouts,
                        existingDecisions = store.log.triageDecisions,
                    )
                    if (pair != null) {
                        val nextDecision = when (prevEdit?.decision) {
                            is Decision.Merge -> "pair"
                            Decision.Separate -> "keep_separate"
                            null -> "undo"
                        }
                        val controller = trainingSyncController
                        if (controller != null) {
                            controller.enqueueTriageDecision(pair.first, pair.second, nextDecision)
                        } else {
                            store.recordTriageDecision(pair.first, pair.second, nextDecision)
                        }
                    }
                }
            }
        }
    }

    val onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit = { transform ->
        if (healthUi.sessionLoadError == null) {
            val session = effectiveHealthSession
            if (session != null) {
                scope.launch {
                    runCatching { session.update(transform) }
                        .onSuccess { updated ->
                            healthUi = healthUi.copy(core = updated, sessionLoadError = null)
                        }
                        .onFailure { error ->
                            healthUi = healthUi.withToast(
                                error.message ?: "Couldn't save Health decision.",
                            )
                        }
                }
            } else {
                healthUi = healthUi.copy(core = transform(healthUi.core))
            }
        }
    }

    val onEnableMorningReminder: (HealthV5ReminderTime) -> Unit = { selectedTime ->
        onRequestNotificationPermission { _ -> }
        morningScheduler.enable(selectedTime)
        onUiChange(
            healthUi.selectReminderBackupTime(selectedTime.displayLabel).enableReminder(),
        )
    }

    val onDismissMorningReminder: () -> Unit = {
        morningScheduler.dismissPrompt()
        onUiChange(healthUi.dismissReminder())
    }

    val onResolveVaultConflict: (VaultConflict, VaultChoice) -> Unit = { conflict, choice ->
        val inbox = conflictInbox
        val syncController = trainingSyncController
        if (inbox == null && syncController == null) {
            healthUi = healthUi.copy(conflictError = "Vault conflict inbox is not connected.")
        } else {
            scope.launch {
                healthUi = healthUi.copy(
                    resolvingConflictId = conflict.id,
                    conflictError = null,
                )
                val chosenLabel = when (choice) {
                    VaultChoice.KeepAccepted ->
                        "${conflict.acceptedDevice}: ${formatVaultConflictChoice(conflict.accepted)}"
                    VaultChoice.ApplyIncoming ->
                        "${conflict.incomingDevice}: ${formatVaultConflictChoice(conflict.incoming)}"
                }
                if (inbox != null) {
                    runCatching { inbox.resolve(conflict, choice) }
                        .onSuccess {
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
                } else if (syncController != null) {
                    syncController.resolveVaultConflict(conflict, choice)
                        .onSuccess {
                            healthUi = healthUi.copy(
                                vaultConflicts = syncController.openVaultConflicts.value,
                                resolvingConflictId = null,
                                conflictError = null,
                                toastMessage = "Resolved conflict ($chosenLabel)",
                            )
                        }
                        .onFailure { error ->
                            healthUi = healthUi.copy(
                                vaultConflicts = syncController.openVaultConflicts.value,
                                resolvingConflictId = null,
                                conflictError = error.message
                                    ?: "Couldn't resolve conflict. Both decisions remain preserved.",
                            )
                        }
                }
            }
        }
    }

    val onRefreshConflicts: () -> Unit = {
        if (trendRepository != null) {
            trendRefreshSignal += 1
        }
        val inbox = conflictInbox
        val syncController = trainingSyncController
        if (inbox != null) {
            scope.launch {
                runCatching { inbox.refresh() }
                    .onSuccess {
                        healthUi = healthUi.copy(
                            vaultConflicts = inbox.conflicts.value,
                            conflictError = null,
                        )
                    }
                    .onFailure { error ->
                        healthUi = healthUi.copy(
                            conflictError = error.message ?: "Couldn't refresh vault conflicts.",
                        )
                    }
            }
        } else if (syncController != null) {
            scope.launch {
                syncController.syncNow(TrainingSyncTrigger.Manual)
            }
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
            handleForegroundSync(refreshTrends = false)
        }
    }

    DisposableEffect(lifecycleOwner, store, liveAccess) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> pausedSinceLastResume = true
                Lifecycle.Event.ON_RESUME -> {
                    handleForegroundSync(refreshTrends = pausedSinceLastResume)
                    pausedSinceLastResume = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Refresh Health workouts when a session finishes or when opening Journal/Health.
    LaunchedEffect(store.log.history.firstOrNull()?.id) {
        refreshHealthIfEnabled()
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == AppTab.Journal) {
            refreshHealthIfEnabled()
        }
        if (selectedTab == AppTab.Health && previousSelectedTab != AppTab.Health && trendRepository != null) {
            trendRefreshSignal += 1
        }
        previousSelectedTab = selectedTab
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
                                unresolved = healthUi.totalOpenAlerts,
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
                                        activeSession != null -> {
                                            Column(modifier = Modifier.fillMaxSize()) {
                                                val restExpiryIssue = store.restExpiryIssue
                                                if (restExpiryIssue != null) {
                                                    RestExpiryIssueBanner(
                                                        message = restExpiryIssue,
                                                        onRetry = { store.expireRestIfNeeded() },
                                                    )
                                                }
                                                Box(modifier = Modifier.weight(1f)) {
                                                    ActiveWorkoutView(session = activeSession)
                                                }
                                            }
                                        }
                                        summarySession != null -> WorkoutSummarySheet(session = summarySession)
                                        else -> WorkoutView(
                                            gym = gym,
                                            healthUi = healthUi,
                                            onUiChange = onUiChange,
                                            onCoreChange = onCoreChange,
                                            onResolveVaultConflict = onResolveVaultConflict,
                                            onTriageDecision = onTriageDecision,
                                            onUndoTriage = onUndoTriage,
                                            onEnableMorningReminder = onEnableMorningReminder,
                                            onDismissMorningReminder = onDismissMorningReminder,
                                            onOpenBodyDetails = {
                                                onCoreChange { it.home() }
                                                onUiChange(healthUi.closeTrends())
                                                selectedTab = AppTab.Health
                                            },
                                            onOpenReviewQueue = {
                                                onCoreChange { it.navigate(HealthPage.Inbox) }
                                                onUiChange(healthUi.closeTrends())
                                                selectedTab = AppTab.Health
                                            },
                                        )
                                    }
                                }

                                AppTab.Week -> WeekView()

                                AppTab.Muscles -> MusclesView()

                                AppTab.Journal -> JournalView(
                                    onOpenToday = { selectedTab = AppTab.Today },
                                )

                                AppTab.Health -> HealthV5Screen(
                                    state = healthUi,
                                    onUiChange = onUiChange,
                                    onCoreChange = onCoreChange,
                                    onPermissions = { showHealthSettings = true },
                                    onResolveVaultConflict = onResolveVaultConflict,
                                    onRefreshConflicts = onRefreshConflicts,
                                    onTriageDecision = onTriageDecision,
                                    onUndoTriage = onUndoTriage,
                                )
                            }
                        }
                    }

                    // Shared v5 modal sheets accessible from Today Day Rail
                    if (selectedTab == AppTab.Today) {
                        if (healthUi.showBedtimeSheet) {
                            BedtimeGoalSheet(
                                state = healthUi,
                                onDismiss = { onUiChange(healthUi.dismissBedtimeSheet()) },
                                onSetSleepGoalMinutes = { minutes ->
                                    onCoreChange { it.setGoal(minutes) }
                                    val updatedBedtime = HealthV5Copy.computeBedtimeLabel(
                                        wakeMinuteOfDay = healthUi.wakeMinuteOfDay,
                                        sleepGoalMinutes = minutes,
                                        tzShiftHours = healthUi.travelNotice?.offsetHours ?: 0,
                                    )
                                    onUiChange(
                                        healthUi.dismissBedtimeSheet()
                                            .copy(bedtimeTimeLabel = updatedBedtime)
                                            .withToast("Sleep goal updated"),
                                    )
                                },
                            )
                        }
                        healthUi.activeWhyTopic?.let { topic ->
                            WhyBottomSheet(
                                state = healthUi,
                                topic = topic,
                                onDismiss = { onUiChange(healthUi.dismissWhy()) },
                            )
                        }
                        healthUi.effortReviewWorkout?.let { workout ->
                            EffortReviewBottomSheet(
                                state = healthUi,
                                workout = workout,
                                onDismiss = { onUiChange(healthUi.dismissEffortReview()) },
                                onSaveEffort = { ids, effort ->
                                    onCoreChange { it.reviewWorkout(ids, effort) }
                                    onUiChange(
                                        healthUi.dismissEffortReview()
                                            .withToast("${workout.title} effort saved ($effort/10)"),
                                    )
                                },
                            )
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
private fun RestExpiryIssueBanner(
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brand.surface)
            .testTag("rest.expiryIssue"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = Brand.caution,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.text,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) {
                Text(
                    text = "Retry",
                    color = Brand.accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Rule()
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
    val compactIconsOnly = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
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
                                                style = HealthType.badgeLabel.copy(fontWeight = FontWeight.Bold),
                                            )
                                        }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = tab.iconVector(),
                                    contentDescription = if (compactIconsOnly) tab.label else null,
                                )
                            }
                        }
                    },
                    label = if (compactIconsOnly) {
                        null
                    } else {
                        {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                            )
                        }
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = colors.m3PillFg,
                        selectedTextColor = colors.m3PillFg,
                        indicatorColor = Color.Transparent,
                        unselectedIconColor = Brand.secondary,
                        unselectedTextColor = Brand.secondary,
                    ),
                    modifier = Modifier
                        .testTag(tab.testTag())
                        .then(
                            if (compactIconsOnly) {
                                Modifier.semantics { contentDescription = tab.label }
                            } else {
                                Modifier
                            },
                        ),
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
