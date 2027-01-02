package app.hearthfit.android.ui

import app.hearthfit.android.ui.health.LocalSources
import app.hearthfit.android.ui.health.sourceSummary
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
import androidx.compose.runtime.rememberUpdatedState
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
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.live.LiveCoachSheet
import app.hearthfit.android.live.LiveSettingsSheet
import app.hearthfit.android.platform.HealthConnectReadFailure
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.platform.HealthV5ReminderTime
import app.hearthfit.android.platform.LocalHealthConnectSnapshot
import app.hearthfit.android.platform.MorningNotificationScheduler
import app.hearthfit.android.platform.buildLocalHealthConnectSnapshot
import app.hearthfit.android.ui.health.LocalSyncStatus
import app.hearthfit.android.ui.health.LocalHistory
import app.hearthfit.android.ui.health.LocalReplica
import app.hearthfit.android.ui.health.replicaHome
import app.hearthfit.android.ui.health.health
import app.hearthfit.android.ui.health.rememberSyncStatus
import app.hearthfit.android.ui.health.syncAge
import app.hearthfit.android.ui.health.AndroidTrainingSyncController
import app.hearthfit.android.ui.health.BedtimeGoalSheet
import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.Decision
import app.hearthfit.android.ui.health.EffortReviewBottomSheet
import app.hearthfit.android.ui.health.FirstWeekState
import app.hearthfit.android.ui.health.HealthColors
import app.hearthfit.android.ui.health.HealthDay
import app.hearthfit.android.ui.health.HealthLayout
import app.hearthfit.android.ui.health.HealthPage
import app.hearthfit.android.ui.health.HealthSession
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.HealthV5FeedMeta
import app.hearthfit.android.ui.health.HealthV5Screen
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.health.LocalOpenSleep
import app.hearthfit.android.ui.health.SleepDetail
import app.hearthfit.android.ui.health.localSleepDays
import app.hearthfit.android.ui.health.sleepNights
import app.hearthfit.android.ui.health.forToday
import app.hearthfit.android.ui.today.rememberTodayTime
import app.hearthfit.android.ui.onboarding.OnboardingV2FlowView
import app.hearthfit.android.ui.onboarding.OnboardingV2Path
import app.hearthfit.android.ui.onboarding.OnboardingV2Store
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.TrainingSyncTrigger
import app.hearthfit.android.ui.health.UnifiedWorkout
import app.hearthfit.android.ui.health.VaultChoice
import app.hearthfit.android.ui.health.VaultConflict
import app.hearthfit.android.ui.health.VaultConflictInbox
import app.hearthfit.android.ui.health.VaultHealthRepository
import app.hearthfit.android.ui.health.WhyBottomSheet
import app.hearthfit.android.ui.health.resolveTriagePairIds
import app.hearthfit.android.ui.health.reviewWorkout
import app.hearthfit.android.ui.health.trends90WithBaselines
import app.hearthfit.android.ui.journal.JournalView
import app.hearthfit.android.ui.motion.MovementLibrary
import app.hearthfit.android.ui.motion.RoutinePreviewSheet
import app.hearthfit.android.ui.muscles.MusclesView
import app.hearthfit.android.ui.settings.AccountConnectionSheet
import app.hearthfit.android.ui.settings.HealthSettingsSheet
import app.hearthfit.android.ui.settings.SettingsSheet
import app.hearthfit.android.ui.setup.WelcomeView
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DialogPrivacyHost
import app.hearthfit.android.ui.theme.LocalPrivacyConcealed
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PrivacyShieldContent
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.today.WorkoutView
import app.hearthfit.android.ui.today.rememberDeviceClock
import app.hearthfit.android.ui.week.WeekView
import app.hearthfit.android.ui.workout.ActiveWorkoutView
import app.hearthfit.android.ui.workout.WorkoutSummarySheet
import app.hearthfit.core.Exercise
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.MovementPlaybackState
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.WorkoutStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.hearthfit.android.ui.health.VaultHttpException
import app.hearthfit.android.ui.health.isTransientSyncFailure
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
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

internal data class StoredHealthDaySnapshot(
    val date: LocalDate,
    val day: HealthDay?,
    val feedMeta: HealthV5FeedMeta? = null,
    val wakeTimeLabel: String? = null,
    val wakeMinuteOfDay: Int? = null,
    val bedtimeTimeLabel: String? = null,
    val firstWeek: FirstWeekState? = null,
)

internal fun syncLiveClockState(
    current: HealthV5UiState,
    clock: Clock = Clock.systemDefaultZone(),
): HealthV5UiState {
    val liveDate = LocalDate.now(clock)
    val dayChanged = current.scoreDate != liveDate
    val livePhase = if (!dayChanged && current.showPostWorkoutSummary) {
        DayPhase.PostWorkout
    } else {
        defaultDayPhase(clock)
    }
    if (!dayChanged) {
        return if (current.dayPhase == livePhase) {
            current
        } else {
            current.copy(dayPhase = livePhase)
        }
    }
    // Midnight / calendar-day rollover: immediately clear stale prior-day observations so
    // yesterday's snapshot can never be displayed or labeled as current before reload completes.
    return current.copy(
        core = current.core.copy(
            day = null,
            suggestionDismissed = false,
            lighterPreview = false,
        ),
        scoreDate = liveDate,
        dayPhase = livePhase,
        firstWeek = null,
        wakeTimeLabel = null,
        wakeMinuteOfDay = null,
        bedtimeTimeLabel = null,
        workoutExpanded = false,
        secondWorkout = null,
        missedWorkoutMovedToTomorrow = false,
        tomorrowPreview = null,
        showPostWorkoutSummary = false,
        postWorkoutUndoMergeDone = false,
        feedMeta = current.feedMeta?.takeIf { it.date == liveDate },
    )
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

internal suspend fun reloadStoredHealthDay(
    scoreDate: LocalDate,
    healthSession: HealthSession?,
    loadStoredDay: (suspend (LocalDate) -> StoredHealthDaySnapshot?)? = null,
    reloadSessionFromDisk: Boolean = false,
    updateState: ((HealthV5UiState) -> HealthV5UiState) -> Unit,
): Boolean {
    val loadedCore: HealthViewState? = if (healthSession != null) {
        runCatching {
            if (reloadSessionFromDisk) healthSession.reload() else healthSession.state()
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            updateState { current ->
                if (current.scoreDate != scoreDate) {
                    current
                } else {
                    current.copy(
                        sessionLoadError = error.message ?: "Couldn't load saved Health decisions.",
                    )
                }
            }
            return false
        }
    } else {
        null
    }

    val snapshot: StoredHealthDaySnapshot? = if (loadStoredDay != null) {
        runCatching { loadStoredDay(scoreDate) }
            .getOrElse { error ->
                if (error is CancellationException) throw error
                updateState { current ->
                    if (current.scoreDate != scoreDate) {
                        current
                    } else {
                        val nextCore = (loadedCore ?: current.core).copy(
                            day = null,
                            missingPermission = current.core.missingPermission,
                            offline = current.core.offline,
                        )
                        current.copy(
                            core = nextCore,
                            feedMeta = current.feedMeta?.takeIf { it.date == scoreDate },
                            wakeTimeLabel = null,
                            wakeMinuteOfDay = null,
                            bedtimeTimeLabel = null,
                            firstWeek = null,
                            sessionLoadError = null,
                        )
                    }
                }
                return false
            }
            ?.takeIf { it.date == scoreDate }
    } else {
        null
    }

    if (healthSession != null && loadStoredDay != null) {
        runCatching {
            healthSession.update { it.copy(day = snapshot?.day) }
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    updateState { current ->
        if (current.scoreDate != scoreDate) {
            current
        } else {
            val baseCore = loadedCore ?: current.core
            val nextDay = if (loadStoredDay != null) snapshot?.day else baseCore.day
            val nextCore = baseCore.copy(
                day = nextDay,
                missingPermission = current.core.missingPermission,
                offline = current.core.offline,
            )
            if (loadStoredDay != null) {
                current.copy(
                    core = nextCore,
                    feedMeta = snapshot?.feedMeta?.takeIf { it.date == scoreDate },
                    wakeTimeLabel = snapshot?.wakeTimeLabel,
                    wakeMinuteOfDay = snapshot?.wakeMinuteOfDay,
                    bedtimeTimeLabel = snapshot?.bedtimeTimeLabel,
                    firstWeek = snapshot?.firstWeek,
                    sessionLoadError = null,
                )
            } else {
                current.copy(
                    core = nextCore,
                    feedMeta = current.feedMeta?.takeIf { it.date == scoreDate },
                    sessionLoadError = null,
                )
            }
        }
    }
    return true
}

internal suspend fun runLiveClockSyncLoop(
    clock: Clock,
    onDateChanged: (suspend (LocalDate) -> Unit)? = null,
    updateState: ((HealthV5UiState) -> HealthV5UiState) -> Unit,
) {
    while (true) {
        var changedToDate: LocalDate? = null
        updateState { current ->
            val next = syncLiveClockState(current, clock)
            if (next.scoreDate != current.scoreDate) {
                changedToDate = next.scoreDate
            }
            next
        }
        changedToDate?.let { newDate ->
            onDateChanged?.invoke(newDate)
        }
        delay(millisUntilNextDayPhaseBoundary(clock))
    }
}

internal fun lastSyncAge(last: Instant?, current: Instant): String? {
    return syncAge(Duration.between(last ?: return null, current).toMillis())?.let { "$it ago" }
}

// MainActivity requests a training pull on resume. Its completion refreshes the paired
// repository even when the training revision is unchanged. Standalone repositories have no pull.
internal fun refreshTrendsOnResume(
    repository: VaultHealthRepository?,
    controller: AndroidTrainingSyncController?,
): Boolean = repository != null && repository !== controller?.trendRepository

internal suspend fun reloadTrends(
    repository: VaultHealthRepository?,
    scoreDate: LocalDate,
    clearWhenUnbound: Boolean = false,
    updateState: ((HealthV5UiState) -> HealthV5UiState) -> Unit,
): Boolean {
    val repo = repository
    if (repo == null) {
        if (clearWhenUnbound) {
            updateState { current ->
                if (current.trendPoints.isEmpty() && current.trendBaselines == null && !current.trendLoading && current.trendError == null) {
                    current
                } else {
                    current.copy(
                        trendPoints = emptyList(),
                        trendBaselines = null,
                        trendLoading = false,
                        trendError = null,
                    )
                }
            }
        }
        return false
    }
    updateState { it.copy(trendLoading = true, trendError = null) }
    return runCatching { withContext(Dispatchers.IO) { repo.trends90WithBaselines(scoreDate) } }
        .fold(
            onSuccess = { result ->
                updateState { current ->
                    if (current.scoreDate != scoreDate) {
                        current
                    } else {
                        current.copy(
                            trendPoints = result.points,
                            trendBaselines = result.baselines,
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
                            trendError = if (error.isTransientSyncFailure()) null else "Couldn’t load saved trends.",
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
    onStartGoogleSignIn: () -> Unit = {},
    openTodaySignal: Int = 0,
    openTodayMorningSignal: Int = 0,
    launchSignal: Int = 0,
    launchTab: AppTab = AppTab.Today,
    openHealthSettingsSignal: Int = 0,
    openVaultAccountSignal: Int = 0,
    healthSession: HealthSession? = null,
    useApplicationHealthSession: Boolean = true,
    loadStoredHealthDay: (suspend (LocalDate) -> StoredHealthDaySnapshot?)? = null,
    trendRepository: VaultHealthRepository? = null,
    conflictInbox: VaultConflictInbox? = null,
    trainingSyncController: AndroidTrainingSyncController? = null,
    initialHealthUi: HealthV5UiState? = null,
    healthLaunchSignal: Int = 0,
    clock: Clock = rememberDeviceClock(),
) {
    rememberStoreRevision(store)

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
    val appInstance = context.applicationContext as? HearthFitApplication
    val onboardingStore = remember(appInstance, context) {
        appInstance?.onboardingStore ?: OnboardingV2Store.create(context)
    }
    val onboardingState by onboardingStore.state.collectAsState()
    val accountState by (appInstance?.accountConnectionManager?.state
        ?: remember { kotlinx.coroutines.flow.MutableStateFlow(app.hearthfit.android.account.AccountConnectionUiState()) })
        .collectAsState()
    var showCustomizeTraining by rememberSaveable { mutableStateOf(false) }
    var isRequestingOnboardingHealth by remember { mutableStateOf(false) }

    LaunchedEffect(onboardingStore, store.log.gym, store.log.history.size, store.log.active, accountState) {
        val hasExisting = store.log.gym != null ||
            store.log.selectedGymID != null ||
            store.log.setupGymID != null ||
            store.log.history.isNotEmpty() ||
            store.log.active != null
        onboardingStore.reconcileLaunchState(
            hasExistingTrainingData = hasExisting,
            isPaired = accountState.isPaired,
            isAccountLinked = accountState.pairedVault?.accountLinked == true,
            isSignedIn = accountState.isSignedIn,
        )
        val pendingReqId = (accountState.phase as? app.hearthfit.android.account.AccountPairingPhase.AwaitingApproval)?.requestId
        onboardingStore.updateConnectionState(
            isPaired = accountState.isPaired,
            isAccountLinked = accountState.pairedVault?.accountLinked == true,
            isSignedIn = accountState.isSignedIn,
            pendingRequestId = pendingReqId,
            errorMessage = accountState.errorMessage,
        )
    }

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
    var sleepEntry by rememberSaveable { mutableStateOf<String?>(null) }
    var localSleepRevision by remember { mutableIntStateOf(0) }
    val sleepApp = (context.applicationContext as? HearthFitApplication)?.takeIf { initialHealthUi == null }
    val history = sleepApp?.history?.state?.collectAsState()?.value
    val home = replicaHome(history, selectedTab == AppTab.Health || sleepEntry != null)
    if (home != null) {
        androidx.activity.compose.ReportDrawnWhen { home.today.today != null }
    }
    val reportingClock = home?.today?.zone?.let(clock::withZone) ?: clock
    val paired = home != null || (initialHealthUi == null && trainingSyncController?.isConfigured == true)
    LaunchedEffect(clock.zone, history?.paired, history?.days, history?.syncedAtMs, history?.paused, localSleepRevision,
        healthUi.scoreDate, healthUi.core.goalMinutes, healthState.diagnostics.grantedPermissions) {
        if (paired || sleepApp == null || history == null) return@LaunchedEffect
        val goal = healthUi.core.goalMinutes
        val today = healthUi.scoreDate
        val now = Instant.now(clock)
        val granted = healthState.diagnostics.grantedPermissions
        val (book, skin) = withContext(Dispatchers.IO) {
            val adapter = sleepApp.healthConnectAdapter
            val supportsSkin = adapter.available && adapter.detectFeatureSupport().skinTemperature
            val days = when {
                HealthConnectReadSet.READ_SLEEP in granted -> {
                    val local = sleepApp.localHealthStore
                    val permitted = HealthConnectReadSet.SHIP_LIST_TYPES.filter { it.permission in granted }.map { it.typeKey }.toSet()
                    runCatching {
                        local.sleepSessions().localSleepDays(now, goal, clock.zone) { start, end, consume ->
                            local.sleepSignals(start, end, permitted, consume)
                        }.takeIf { it.isNotEmpty() || localSleepRevision > 0 }
                    }.getOrNull()
                }
                else -> null
            }
            days?.let { sleepNights(it, today, now.toEpochMilli(), goal, history.syncedAtMs, history.paused) } to supportsSkin
        }
        healthUi = healthUi.copy(sleepNights = book, skinTemperatureSupported = skin)
    }
    var trendRefreshSignal by remember { mutableIntStateOf(0) }
    var hasLoadedHealthDay by remember { mutableStateOf(false) }
    var localHealthConnectSnapshot by remember { mutableStateOf<LocalHealthConnectSnapshot?>(null) }
    var lastVaultIdentity by remember { mutableStateOf<String?>(null) }
    var pausedSinceLastResume by remember { mutableStateOf(false) }
    var previousSelectedTab by remember { mutableStateOf(selectedTab) }
    var guideRequest by remember { mutableStateOf<GuideRequest?>(null) }
    var liveCoachRequest by remember { mutableStateOf<LiveCoachRequest?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showHealthSettings by remember { mutableStateOf(false) }
    var showLiveSettings by remember { mutableStateOf(false) }
    var showVaultAccount by remember { mutableStateOf(false) }

    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val isForeground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    // Also cover older Android versions without the Recents-only API.
    val shouldConcealDetails = !isForeground

    fun refreshHealthIfEnabled() {
        if (paired) return
        if (store.loadFailed || store.log.health?.importWorkouts != true) return
        scope.launch { store.health.refresh(store) }
    }

    fun syncHealthConnectPhaseAAndB(referenceDate: LocalDate = healthUi.scoreDate) {
        if (initialHealthUi != null || store.loadFailed) return
        val app = context.applicationContext as? HearthFitApplication ?: return
        val goal = healthUi.core.goalMinutes
        app.imports.launchIncremental(scope) {
            val adapter = app.healthConnectAdapter
            if (adapter.sdkAvailability() != HealthConnectAvailability.Available) return@launchIncremental
            val granted = try {
                adapter.getGrantedPermissions()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.history.importFailed()
                return@launchIncremental
            }
            if (granted.none { it in HealthConnectReadSet.ALL_26_READ_PERMISSIONS }) return@launchIncremental

            // Phase A: incremental read -> persist into LocalHealthConnectStore (so unpaired reads
            // power offline readiness and survive until pairing) -> E2EE Vault upload when paired & consented.
            val syncResult = try {
                adapter.syncIncrementalToVaultPayload(
                    now = Instant.now(clock),
                    recentReady = {
                        withContext(Dispatchers.Main.immediate) { localSleepRevision++ }
                        app.history.refresh()
                    },
                    persist = app::persistHealthPage,
                )
            } catch (partial: HealthConnectReadFailure) {
                partial.result
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.history.importFailed()
                return@launchIncremental
            }
            store.health.updateTypeSummaries(syncResult.summaries)
            app.history.recordImport(syncResult)
            withContext(Dispatchers.Main.immediate) { localSleepRevision++ }
            app.imports.awaitScreen()
            // The uploader publishes failures immediately. Keep local readings
            // available offline and only refresh merged history after success.
            app.syncPendingLocalHealthToVault()

            if (app.history.state.value.paired || paired) return@launchIncremental
            // Phase B: real-device Sleep, HRV (RMSSD), RHR, Steps snapshot (including local §11 readiness
            // from LocalHealthConnectStore when unpaired, or fallback windowed read).
            app.imports.awaitScreen()
            val storeSnapshot = runCatching {
                app.localHealthStore.buildLocalSnapshot(
                    referenceDate = referenceDate,
                    sleepGoalMinutes = goal,
                    zoneId = ZoneId.systemDefault(),
                )
            }.getOrNull() ?: return@launchIncremental
            if (storeSnapshot.todayDay != null || storeSnapshot.trendDays.isNotEmpty()) {
                withContext(Dispatchers.Main.immediate) {
                    localHealthConnectSnapshot = storeSnapshot
                    healthUi = healthUi.withLocalHealthConnectSnapshot(storeSnapshot)
                }
                return@launchIncremental
            }

            val hasPhaseBSignalPermission =
                HealthConnectReadSet.READ_SLEEP in granted ||
                    HealthConnectReadSet.READ_HEART_RATE_VARIABILITY in granted ||
                    HealthConnectReadSet.READ_RESTING_HEART_RATE in granted ||
                    HealthConnectReadSet.READ_STEPS in granted
            if (!hasPhaseBSignalPermission) return@launchIncremental

            val nowInstant = Instant.now(clock)
            val signals = runCatching {
                adapter.readV1HealthSignals(
                    since = nowInstant.minus(Duration.ofDays(30)),
                    now = nowInstant,
                )
            }.getOrNull() ?: return@launchIncremental

            val stepsByDate = signals.totalSteps
                ?.takeIf { it > 0L }
                ?.let { mapOf(referenceDate to it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
                .orEmpty()
            val snapshot = buildLocalHealthConnectSnapshot(
                sleepSessions = signals.sleepSessions,
                hrvRmssdSamples = signals.hrvRmssdSamples,
                rhrSamples = signals.restingHeartRateSamples,
                stepsByDate = stepsByDate,
                referenceDate = referenceDate,
                zoneId = ZoneId.systemDefault(),
            )
            withContext(Dispatchers.Main.immediate) {
                localHealthConnectSnapshot = snapshot
                healthUi = healthUi.withLocalHealthConnectSnapshot(snapshot)
            }
        }
    }

    fun handleForegroundSync(refreshTrends: Boolean = true) {
        if (initialHealthUi == null) {
            healthUi = syncLiveClockState(healthUi, clock)
        }
        store.syncRestActivity()
        store.expireLighterPlan()
        store.replanForHealth()
        if (!store.loadFailed) {
            scope.launch { store.health.refreshStatusOnResume(store, readWorkouts = !paired) }
            syncHealthConnectPhaseAAndB()
        }
        if (refreshTrends && trendRepository != null) {
            trendRefreshSignal += 1
        }
        conflictInbox?.let { inbox ->
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { inbox.refresh() } }
                    .onSuccess {
                        healthUi = healthUi.copy(vaultConflicts = inbox.conflicts.value)
                    }
                    .onFailure { error ->
                        healthUi = healthUi.copy(
                            conflictError = if (error.isTransientSyncFailure()) null else "Couldn’t refresh choices.",
                        )
                    }
            }
        }
    }

    // Bridge live Health Connect diagnostics into HealthV5UiState without clobbering test-injected initialHealthUi.
    val importWorkoutsEnabled = store.log.health?.importWorkouts == true
    LaunchedEffect(
        healthState.diagnostics,
        healthState.readingIssue,
        importWorkoutsEnabled,
        initialHealthUi,
    ) {
        if (initialHealthUi != null) return@LaunchedEffect
        val liveDiag = healthState.diagnostics
        val shouldSurfaceLiveDiagnostics = importWorkoutsEnabled ||
            healthState.readingIssue != null ||
            liveDiag.grantedPermissions.isNotEmpty() ||
            liveDiag.availability == HealthConnectAvailability.UpdateRequired ||
            liveDiag.availability == HealthConnectAvailability.Error
        val targetDiagnostics = if (shouldSurfaceLiveDiagnostics) liveDiag else HealthConnectDiagnostics()
        if (healthUi.healthConnectDiagnostics != targetDiagnostics) {
            healthUi = healthUi.copy(healthConnectDiagnostics = targetDiagnostics)
        }
    }

    // Re-run Phase A upload + Phase B local snapshot after post-grant permission updates or day rollover.
    LaunchedEffect(healthState.diagnostics.grantedPermissions, healthUi.scoreDate, initialHealthUi) {
        if (initialHealthUi != null) return@LaunchedEffect
        if (healthState.diagnostics.grantedPermissions.isNotEmpty()) {
            syncHealthConnectPhaseAAndB(referenceDate = healthUi.scoreDate)
        }
    }
    // Keep dayPhase and scoreDate tracking the live clock across 18:00 and midnight boundaries.
    // On midnight rollover in foreground, also expire previous-day workout plans and refresh Health data;
    // the scoreDate-keyed effects below reload HealthSession, stored day data, and 90-day Vault trends.
    LaunchedEffect(reportingClock, initialHealthUi, isForeground) {
        if (initialHealthUi != null || !isForeground) return@LaunchedEffect
        runLiveClockSyncLoop(
            clock = reportingClock,
            onDateChanged = {
                store.expireLighterPlan()
                store.replanForHealth()
                refreshHealthIfEnabled()
            },
        ) { transform ->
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

    LaunchedEffect(openVaultAccountSignal) {
        if (openVaultAccountSignal > 0 && !onboardingState.shouldPresentOnboarding) {
            showVaultAccount = true
        }
    }

    // Load persisted #26 Health decisions and stored current-day health data on bind and whenever
    // scoreDate advances across midnight (whether in foreground or after resuming past midnight).
    LaunchedEffect(paired, effectiveHealthSession, loadStoredHealthDay, initialHealthUi, healthUi.scoreDate) {
        if (paired) {
            // Only the local goal is a preference. Observations belong to the replica.
            val goal = runCatching { effectiveHealthSession?.state()?.goalMinutes }.getOrNull()
            if (goal != null) healthUi = healthUi.copy(core = healthUi.core.setGoal(goal))
            return@LaunchedEffect
        }
        if (initialHealthUi != null) return@LaunchedEffect
        if (effectiveHealthSession == null && loadStoredHealthDay == null) return@LaunchedEffect
        val reloadFromDisk = hasLoadedHealthDay
        reloadStoredHealthDay(
            scoreDate = healthUi.scoreDate,
            healthSession = effectiveHealthSession,
            loadStoredDay = loadStoredHealthDay,
            reloadSessionFromDisk = reloadFromDisk,
        ) { transform ->
            healthUi = transform(healthUi)
        }
        localHealthConnectSnapshot?.let { snapshot ->
            healthUi = healthUi.withLocalHealthConnectSnapshot(snapshot)
        }
        hasLoadedHealthDay = true
    }

    // Deliver the local-only "Your day is ready" morning reminder once overnight readiness arrives.
    LaunchedEffect(healthUi.readinessScore, healthUi.scoreDate, initialHealthUi) {
        if (healthUi.readinessScore != null && initialHealthUi == null) {
            morningScheduler.notifyIfDayReadyToday(healthUi.scoreDate)
        }
    }

    // Load 90-day trends strictly from a bound VaultHealthRepository (never fabricated in release).
    LaunchedEffect(
        trendRepository,
        healthUi.scoreDate,
        healthUi.core.goalMinutes,
        healthLaunchSignal,
        trendRefreshSignal, paired,
    ) {
        if (paired) return@LaunchedEffect
        reloadTrends(
            repository = trendRepository,
            scoreDate = healthUi.scoreDate,
            clearWhenUnbound = initialHealthUi == null,
        ) { transform ->
            healthUi = transform(healthUi)
        }
        if (initialHealthUi == null) {
            localHealthConnectSnapshot?.let { snapshot ->
                healthUi = healthUi.withLocalHealthConnectSnapshot(snapshot)
            }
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
            runCatching { withContext(Dispatchers.IO) { conflictInbox.refresh() } }
                .onFailure { error ->
                    healthUi = healthUi.copy(
                        conflictError = if (error.isTransientSyncFailure()) null else "Couldn’t refresh choices.",
                    )
                }
        } else if (trainingSyncController != null) {
            val currentIdentity = trainingSyncController.vaultIdentity
            val switchedVault = initialHealthUi == null &&
                lastVaultIdentity != null &&
                lastVaultIdentity != currentIdentity
            lastVaultIdentity = currentIdentity
            healthUi = healthUi.copy(
                vaultConnected = trainingSyncController.isConfigured,
                lastSyncedLabel = if (trainingSyncController.isConfigured && !switchedVault) healthUi.lastSyncedLabel else null,
                trendPoints = if (switchedVault) emptyList() else healthUi.trendPoints,
                trendBaselines = if (switchedVault) null else healthUi.trendBaselines,
                trendError = if (switchedVault) null else healthUi.trendError,
            )
            launch {
                while (true) {
                    delay(60_000)
                    healthUi = healthUi.copy(
                        lastSyncedLabel = lastSyncAge(trainingSyncController.lastSyncedAt.value, clock.instant()),
                    )
                }
            }
            var previousSyncAt = trainingSyncController.lastSyncedAt.value
            launch {
                trainingSyncController.openVaultConflicts.collect { openConflicts ->
                    healthUi = healthUi.copy(
                        vaultConflicts = openConflicts,
                        vaultConnected = trainingSyncController.isConfigured,
                    )
                }
            }
            launch {
                trainingSyncController.savedChoices.collect { ids ->
                    healthUi = healthUi.copy(savedChoiceIds = ids)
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
                        lastSyncedLabel = lastSyncAge(syncedAt, clock.instant()),
                    )
                    if (syncedAt != null && syncedAt != previousSyncAt && initialHealthUi == null && trendRepository != null) {
                        trendRefreshSignal += 1
                    }
                    previousSyncAt = syncedAt
                }
            }
        }
    }

    // Apply pulled Vault triage decisions from WorkoutStore into HealthViewState without echoing back.
    val syncedTriageDecisions = store.log.triageDecisions
    LaunchedEffect(syncedTriageDecisions, paired) {
        if (paired) return@LaunchedEffect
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

    val displayedHealth = remember(home, healthUi, history?.paused, history?.syncedAtMs, reportingClock) {
        home?.today?.health(healthUi, home.calendar, home.week, reportingClock.instant(),
            history?.syncedAtMs, history?.paused == true) ?: healthUi
    }

    val onUiChange: (HealthV5UiState) -> Unit = { nextUi ->
        val effectiveDayPhase = when {
            initialHealthUi != null -> nextUi.dayPhase
            nextUi.showPostWorkoutSummary -> DayPhase.PostWorkout
            else -> defaultDayPhase(clock)
        }
        healthUi = nextUi.copy(
            overnight = null,
            wakeMinuteOfDay = healthUi.wakeMinuteOfDay,
            wakeTimeLabel = healthUi.wakeTimeLabel,
            dayPhase = effectiveDayPhase,
            core = healthUi.core,
            vaultConflicts = healthUi.vaultConflicts,
            savedChoiceIds = healthUi.savedChoiceIds,
            sessionLoadError = healthUi.sessionLoadError,
            resolvingConflictId = healthUi.resolvingConflictId,
            conflictError = healthUi.conflictError,
            syncError = healthUi.syncError,
            healthConnectDiagnostics = healthUi.healthConnectDiagnostics,
            trendPoints = healthUi.trendPoints,
            trendBaselines = healthUi.trendBaselines,
            trendLoading = healthUi.trendLoading,
            trendError = healthUi.trendError,
        )
    }

    fun enqueueTriage(iosId: String, androidId: String, decision: String) {
        val controller = trainingSyncController
        (appInstance?.syncWrites ?: scope).launch {
            if (controller != null) {
                controller.enqueueTriageDecision(iosId, androidId, decision)
            } else {
                store.recordTriageDecision(iosId, androidId, decision)
            }
        }
    }

    val onTriageDecision: (UnifiedWorkout, String) -> Unit = { workout, decision ->
        resolveTriagePairIds(workout, store.log.triageDecisions)?.let { pair ->
            enqueueTriage(pair.first, pair.second, decision)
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
                        enqueueTriage(pair.first, pair.second, nextDecision)
                    }
                }
            }
        }
    }

    val onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit = { transform ->
        if (paired) {
            val next = transform(displayedHealth.core)
            healthUi = healthUi.copy(core = next)
            if (next.goalMinutes != displayedHealth.core.goalMinutes) {
                scope.launch { effectiveHealthSession?.update { it.setGoal(next.goalMinutes) } }
            }
        } else if (healthUi.sessionLoadError == null) {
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
                if (inbox != null) {
                    runCatching { withContext(Dispatchers.IO) { inbox.resolve(conflict, choice) } }
                        .onSuccess {
                            healthUi = healthUi.copy(
                                vaultConflicts = inbox.conflicts.value,
                                resolvingConflictId = null,
                                conflictError = null,
                            )
                        }
                        .onFailure { error ->
                            runCatching { withContext(Dispatchers.IO) { inbox.refresh() } }
                            healthUi = healthUi.copy(
                                vaultConflicts = inbox.conflicts.value,
                                resolvingConflictId = null,
                                conflictError = if (error.isTransientSyncFailure() ||
                                    (error is VaultHttpException && error.status == 409)
                                ) null else "Couldn’t save this choice.",
                            )
                        }
                } else if (syncController != null) {
                    withContext(Dispatchers.IO) { syncController.resolveVaultConflict(conflict, choice) }
                        .onSuccess {
                            healthUi = healthUi.copy(
                                vaultConflicts = syncController.openVaultConflicts.value,
                                resolvingConflictId = null,
                                conflictError = null,
                            )
                        }
                        .onFailure { error ->
                            healthUi = healthUi.copy(
                                vaultConflicts = syncController.openVaultConflicts.value,
                                resolvingConflictId = null,
                                conflictError = if (error.isTransientSyncFailure() ||
                                    (error is VaultHttpException && error.status == 409)
                                ) null else "Couldn’t save this choice.",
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
                runCatching { withContext(Dispatchers.IO) { inbox.refresh() } }
                    .onSuccess {
                        healthUi = healthUi.copy(
                            vaultConflicts = inbox.conflicts.value,
                            conflictError = null,
                        )
                    }
                    .onFailure { error ->
                        healthUi = healthUi.copy(
                            conflictError = if (error.isTransientSyncFailure()) null else "Couldn’t refresh choices.",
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
        if (!withContext(Dispatchers.IO) { store.expireRestIfNeeded() }) return@LaunchedEffect
        if (remainingMs > 0L && store.log.effectiveRestAlertsEnabled) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    // Pairing can change without replacing the lifecycle observer.
    val onResumeSync by rememberUpdatedState {
        handleForegroundSync(
            refreshTrends = pausedSinceLastResume && refreshTrendsOnResume(trendRepository, trainingSyncController),
        )
    }
    // LifecycleRegistry delivers ON_RESUME immediately when attaching to a resumed owner.
    DisposableEffect(lifecycleOwner, store, liveAccess) {
        val observer = LifecycleEventObserver { _, event ->
            val app = context.applicationContext as? HearthFitApplication
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    pausedSinceLastResume = true
                    app?.accountConnectionManager?.onAppBackgrounded()
                }
                Lifecycle.Event.ON_RESUME -> {
                    onResumeSync()
                    app?.accountConnectionManager?.onAppForegrounded()
                    pausedSinceLastResume = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Refresh Health workouts when a session finishes or when opening Journal/Health.
    val latestSession = store.log.history.firstOrNull()?.id
    var previousSession by remember(store) { mutableStateOf(latestSession) }
    LaunchedEffect(latestSession) {
        if (previousSession != latestSession) refreshHealthIfEnabled()
        previousSession = latestSession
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
        onStartGoogleSignIn,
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

            override fun openVaultAccount() {
                showVaultAccount = true
            }

            override fun openCustomizeTraining() {
                showCustomizeTraining = true
            }

            override fun startGoogleSignIn() {
                onStartGoogleSignIn()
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
        LocalHistory provides history,
        LocalSources provides home?.today?.sourceSummary,
        LocalReplica provides home?.week,
        LocalSyncStatus provides rememberSyncStatus(history, trainingSyncController, clock),
        LocalWorkoutStore provides store,
        LocalLiveAccess provides liveAccess,
        LocalAppActions provides actions,
        LocalOpenSleep provides { date -> sleepEntry = date?.toString() ?: "latest" },
        LocalPrivacyConcealed provides shouldConcealDetails,
        LocalOnboardingV2Store provides onboardingStore,
    ) {
        val mainContent: @Composable () -> Unit = {
            val gym = store.log.gym
            when {
                store.loadFailed -> {
                    LoadFailureScreen(onRetry = { store.reload() })
                }

                onboardingState.shouldPresentOnboarding -> {
                    OnboardingV2FlowView(
                        state = onboardingState,
                        accountState = accountState,
                        healthAvailability = store.health.availability,
                        isRequestingHealth = isRequestingOnboardingHealth,
                        onContinueWithGoogle = {
                            onboardingStore.prepareForGoogleSignIn()
                            onStartGoogleSignIn()
                        },
                        onUseOffline = {
                            onboardingStore.chooseOffline()
                        },
                        onBack = {
                            onboardingStore.goBack()
                        },
                        onContinueFromVault = {
                            onboardingStore.advanceFromVaultConnection()
                        },
                        onContinueHealth = {
                            if (!isRequestingOnboardingHealth) {
                                isRequestingOnboardingHealth = true
                                val isGoogle = onboardingState.chosenPath == OnboardingV2Path.Google
                                val expectedPubkey = accountState.discoveredVault?.vaultPubkeyX25519?.let {
                                    runCatching { app.hearthfit.android.account.AccountCrypto.normalizeX25519PubkeyHex(it) }.getOrNull()
                                }
                                onRequestHealthPermissions(true) { granted ->
                                    isRequestingOnboardingHealth = false
                                    if (granted) {
                                        appInstance?.applicationScope?.launch {
                                            val localStore = appInstance.localHealthStore
                                            if (isGoogle) {
                                                localStore.grantPendingAccountVaultUploadConsent(expectedPubkey)
                                            } else {
                                                localStore.grantLocalReadOnlyOfflineConsent()
                                            }
                                        }
                                    }
                                    store.applyFreshInstallDefaults()
                                    selectedTab = AppTab.Today
                                    onboardingStore.completeOnboarding()
                                    refreshHealthIfEnabled()
                                }
                            }
                        },
                        onSkipHealth = {
                            store.applyFreshInstallDefaults()
                            selectedTab = AppTab.Today
                            onboardingStore.completeOnboarding()
                        },
                        onInstallOrUpdateHealthConnect = {
                            val playIntent = android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("market://details?id=com.google.android.apps.healthdata"),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(playIntent) }
                        },
                    )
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
                                unresolved = displayedHealth.totalOpenAlerts,
                                onSelectTab = { selectedTab = it },
                                badgeText = displayedHealth.badgeText,
                            )
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .consumeWindowInsets(innerPadding),
                        ) {
                            // Inline detail screens share the tab window. Each tab only places
                            // this slot on its main surface, below any dialog windows.
                            val startButton: @Composable () -> Unit = {
                                if (store.log.active == null && isForeground) {
                                    StartWorkoutEntry(
                                        healthUi = healthUi,
                                        modifier = Modifier.align(Alignment.BottomEnd),
                                        onStarted = { selectedTab = AppTab.Today },
                                    )
                                }
                            }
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
                                            startButton = startButton,
                                            clock = reportingClock,
                                            gym = gym,
                                            healthUi = displayedHealth,
                                            onUiChange = onUiChange,
                                            onCoreChange = onCoreChange,
                                            onResolveVaultConflict = onResolveVaultConflict,
                                            onTriageDecision = onTriageDecision,
                                            onUndoTriage = onUndoTriage,
                                            onEnableMorningReminder = onEnableMorningReminder,
                                            onDismissMorningReminder = onDismissMorningReminder,
                                            onOpenBodyDetails = {
                                                onCoreChange { it.home() }
                                                onUiChange(displayedHealth.closeTrends())
                                                selectedTab = AppTab.Health
                                            },
                                            onOpenReviewQueue = {
                                                onCoreChange { it.navigate(HealthPage.Inbox) }
                                                onUiChange(displayedHealth.closeTrends())
                                                selectedTab = AppTab.Health
                                            },
                                        )
                                    }
                                }

                                AppTab.Week -> {
                                    WeekView(displayedHealth, reportingClock) { handleForegroundSync() }
                                    startButton()
                                }

                                AppTab.Muscles -> MusclesView(startButton)

                                AppTab.Journal -> JournalView(
                                    startButton = startButton,
                                    onOpenToday = { selectedTab = AppTab.Today },
                                )

                                AppTab.Health -> HealthV5Screen(
                                    state = displayedHealth,
                                    onUiChange = onUiChange,
                                    onCoreChange = onCoreChange,
                                    onPermissions = { showHealthSettings = true },
                                    onSignInWithGoogle = { actions.startGoogleSignIn() },
                                    onResolveVaultConflict = onResolveVaultConflict,
                                    onRefreshConflicts = onRefreshConflicts,
                                    onTriageDecision = onTriageDecision,
                                    onUndoTriage = onUndoTriage,
                                )
                            }
                            if (selectedTab == AppTab.Health && !healthUi.canGoBack) startButton()
                        }
                    }

                    // Shared v5 modal sheets accessible from Today Day Rail
                    if (selectedTab == AppTab.Today) {
                        if (displayedHealth.showBedtimeSheet) {
                            val time = rememberTodayTime(reportingClock)
                            BedtimeGoalSheet(
                                state = displayedHealth.forToday(time.instant, time.zone),
                                onDismiss = { onUiChange(healthUi.dismissBedtimeSheet()) },
                                onSetSleepGoalMinutes = { minutes ->
                                    onCoreChange { it.setGoal(minutes) }
                                    onUiChange(healthUi.dismissBedtimeSheet().withToast("Sleep goal updated"))
                                },
                            )
                        }
                        displayedHealth.activeWhyTopic?.let { topic ->
                            WhyBottomSheet(
                                state = displayedHealth,
                                topic = topic,
                                onDismiss = { onUiChange(displayedHealth.dismissWhy()) },
                            )
                        }
                        displayedHealth.effortReviewWorkout?.let { workout ->
                            EffortReviewBottomSheet(
                                state = displayedHealth,
                                workout = workout,
                                onDismiss = { onUiChange(displayedHealth.dismissEffortReview()) },
                                onSaveEffort = { ids, effort ->
                                    onCoreChange { it.reviewWorkout(ids, effort) }
                                    onUiChange(
                                        displayedHealth.dismissEffortReview()
                                            .withToast("${workout.title} effort saved ($effort/10)"),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas),
        ) {
            CardioHost(store, displayedHealth, mainContent)
            sleepEntry?.let { entry ->
                FullScreenSheetContainer(onDismiss = { sleepEntry = null }) {
                    val time = rememberTodayTime(reportingClock)
                    SleepDetail(
                        state = displayedHealth.forToday(time.instant, time.zone),
                        entry = selectedTab.name,
                        initialDate = entry.takeUnless { it == "latest" },
                        onBack = { sleepEntry = null },
                        onPermissions = { showHealthSettings = true },
                        onGoal = { minutes -> onCoreChange { it.setGoal(minutes) } },
                    )
                }
            }

            // Layered full-screen modal sheets so Settings can open Health/Live settings,
            // Live Coach can open Guide previews, and PrivacyShieldOverlay covers everything.
            if (showSettings) {
                FullScreenSheetContainer(onDismiss = { showSettings = false }) {
                    SettingsSheet(onDismiss = { showSettings = false })
                }
            }

            if (showCustomizeTraining) {
                FullScreenSheetContainer(onDismiss = { showCustomizeTraining = false }) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brand.canvas)
                            .systemBarsPadding(),
                    ) {
                        WelcomeView(onFinished = { showCustomizeTraining = false })
                    }
                }
            }

            if (showHealthSettings) {
                FullScreenSheetContainer(onDismiss = { showHealthSettings = false }) {
                    HealthSettingsSheet(
                        onDismiss = { showHealthSettings = false },
                        onRefreshVault = if (history?.consented == true && history.run?.manual != true)
                            appInstance?.history?.let { it::refreshVaultData } else null,
                    )
                }
            }

            if (showLiveSettings) {
                FullScreenSheetContainer(onDismiss = { showLiveSettings = false }) {
                    LiveSettingsSheet(onDismiss = { showLiveSettings = false })
                }
            }

            if (showVaultAccount) {
                val accountManager = (context.applicationContext as? HearthFitApplication)?.accountConnectionManager
                if (accountManager != null) {
                    FullScreenSheetContainer(onDismiss = { showVaultAccount = false }) {
                        AccountConnectionSheet(
                            manager = accountManager,
                            onDismiss = { showVaultAccount = false },
                        )
                    }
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
    val blocked = app.hearthfit.android.ui.theme.LocalAppAppearanceStore.current
        ?.blockScreenshots?.collectAsState()?.value == true
    val hostInsets = androidx.compose.foundation.layout.WindowInsets.systemBars
        .asPaddingValues()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            securePolicy = if (blocked) androidx.compose.ui.window.SecureFlagPolicy.SecureOn
                else androidx.compose.ui.window.SecureFlagPolicy.SecureOff,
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
    badgeText: String? = when {
        unresolved > 0 -> unresolved.toString()
        else -> null
    },
) {
    val brand = Brand.colors
    val colors = remember(brand) { HealthColors(brand) }
    val compactIconsOnly = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val badgeContainer = Brand.caution
    val badgeContent = when {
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
