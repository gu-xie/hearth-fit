package app.hearthfit.android.ui.workout

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.R
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.LiveCoachRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.RatingControls
import app.hearthfit.android.ui.components.SetDiagram
import app.hearthfit.android.ui.components.SteelBar
import app.hearthfit.android.ui.components.description
import app.hearthfit.android.ui.motion.ActiveMovement
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.ActionBar
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DuoSplitPane
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.TrainingPage
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.BarbellPreparation
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.LoggedSet
import app.hearthfit.core.MovementPlaybackState
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.PlannedLift
import app.hearthfit.core.Preference
import app.hearthfit.core.PriorSet
import app.hearthfit.core.RestAlertAuthorization
import app.hearthfit.core.SetAdjustment
import app.hearthfit.core.SetPosition
import app.hearthfit.core.SetTarget
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.barbellPreparation
import app.hearthfit.core.loadLabel
import app.hearthfit.core.notes
import app.hearthfit.core.previousWorkSet
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.round

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveWorkoutView(session: TrainingSession) {
    WorkoutScreenAwake()

    val store = LocalWorkoutStore.current
    val liveAccess = LocalLiveAccess.current
    val actions = LocalAppActions.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reduceMotion = isReduceMotionEnabled()
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val largeType = fontScale > 1.3f

    rememberStoreRevision(store)
    val liveConfigured by liveAccess.configuredFlow.collectAsState()
    val restAlertState by store.restAlerts.state.collectAsState()

    var confirmEnd by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<SetEdit?>(null) }
    var swapTarget by remember { mutableStateOf<Exercise?>(null) }
    var showingPlan by remember { mutableStateOf(false) }
    var pendingPlayback by remember { mutableStateOf<MovementPlaybackState?>(null) }
    var adjustment by remember { mutableStateOf<SetAdjustment?>(null) }
    var previousCompletedCount by remember(session.id) { mutableIntStateOf(session.completed.size) }
    var pageHeightDp by remember { mutableStateOf(0.dp) }

    fun targetFor(position: SetPosition): SetTarget =
        adjustment?.target(position) ?: position.target

    val currentSession by rememberUpdatedState(session)
    val currentAdjustment by rememberUpdatedState(adjustment)
    val currentEditor by rememberUpdatedState(editor)

    fun savePendingAdjustment() {
        val adj = currentAdjustment ?: return
        val position = currentSession.next ?: return
        if (currentEditor != null || !adj.matches(position) || store.log.active?.next != position) return
        val set = adj.target(position)
        if (store.save { it.preparingNext(position, load = set.load, reps = set.reps) }) {
            adjustment = null
        }
    }

    // Clear stale adjustments when the active set advances
    LaunchedEffect(session.next) {
        if (adjustment?.matches(session.next) == false) {
            adjustment = null
        }
    }

    // Haptic feedback when a set is logged
    LaunchedEffect(session.completed.size) {
        if (session.completed.size > previousCompletedCount) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        previousCompletedCount = session.completed.size
    }

    // Persist unlogged stepper edits if the app backgrounds or leaves composition
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                savePendingAdjustment()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            savePendingAdjustment()
        }
    }

    fun setLabel(lift: PlannedLift, set: SetTarget, position: SetPosition): String =
        if (set.isWarmup) {
            "Warm-up ${position.set + 1} of ${lift.warmups}"
        } else {
            "Work set ${position.set + 1 - lift.warmups} of ${lift.workingSets}"
        }

    fun loggedSets(forLift: PlannedLift): List<LoggedSet> =
        session.completed.filter { it.exercise == forLift.exercise }

    fun actualsForDiagram(lift: PlannedLift, position: SetPosition): List<SetTarget> {
        val completedForLift = loggedSets(lift)
        return lift.sets.indices.map { i ->
            when {
                i < completedForLift.size -> completedForLift[i].actual
                i == position.set -> targetFor(position)
                else -> session.effectiveTarget(lift = position.lift, set = i)
            }
        }
    }

    fun lastLoggedLabel(last: LoggedSet): String {
        val count = session.completed.count {
            it.exercise == last.exercise && it.actual.isWarmup == last.actual.isWarmup
        }
        return if (last.actual.isWarmup) "Warm-up $count" else "Work set $count"
    }

    val isResting = session.next != null && session.restUntil != null
    val restingExercise = if (largeType && session.restUntil != null) session.next?.exercise else null

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
    ) {
        val viewportWidth = maxWidth
        val viewportHeight = maxHeight
        val isWideViewport = viewportWidth >= 720.dp && !largeType
        val compact = viewportHeight <= 720.dp && viewportWidth < 720.dp && !largeType

        val headerContent: @Composable () -> Unit = {
            ActiveWorkoutHeader(
                session = session,
                liveConfigured = liveConfigured && store.log.strengthProfile?.age != StrengthProfile.AgeBand.under18,
                restingExercise = restingExercise,
                compact = compact,
                largeType = largeType,
                narrowPhone = viewportWidth < 380.dp,
                reduceMotion = reduceMotion,
                stationNotes = session.next?.takeIf { it.set == 0 }?.let { store.log.notes(it.exercise) }.orEmpty(),
                showFitnessReminder = store.fitnessReminder && session.completed.isEmpty(),
                onOpenLiveCoach = {
                    actions.openLiveCoach(
                        LiveCoachRequest(editedTarget = session.next?.let { it to targetFor(it) }),
                    )
                },
                onUndo = { store.save { it.undoing() } },
                onOpenPlan = { showingPlan = true },
                onEnd = { confirmEnd = true },
            )
        }

        if (session.plan.isEmptyCustom) {
            EmptyWorkout(
                startedAt = session.startedAt,
                onAdd = { showingPlan = true },
                onEnd = { confirmEnd = true },
            )
            return@BoxWithConstraints
        }

        Column(modifier = Modifier.fillMaxSize()) {
            val nextPosition = session.next
            if (nextPosition != null) {
                val lift = session.plan.lifts[nextPosition.lift]
                val set = targetFor(nextPosition)

                DuoSplitPane(
                    modifier = Modifier
                        .weight(1f)
                        .onSizeChanged { measured ->
                            pageHeightDp = with(density) { measured.height.toDp() }
                        },
                    spacing = if (compact) 6.dp else 10.dp,
                    leadingFraction = 0.45f,
                    header = { _ -> headerContent() },
                    leading = { wide ->
                        val budgetedStageWidth = stageWidthFor(
                            session = session,
                            position = nextPosition,
                            pageHeight = pageHeightDp,
                            wide = wide,
                            compact = compact,
                            largeType = largeType,
                            fontScale = fontScale,
                            showFitnessReminder = store.fitnessReminder,
                        )
                        ActiveLeadingPane(
                            session = session,
                            lift = lift,
                            position = nextPosition,
                            maxStageWidth = budgetedStageWidth,
                            compact = compact,
                            isResting = isResting,
                            hideTitleForAccessibilityRest = restingExercise != null,
                            onSwap = {
                                swapTarget = lift.exercise
                                showingPlan = true
                            },
                            covered = showingPlan || editor != null || confirmEnd,
                            syncedPlayback = pendingPlayback,
                            onConsumeSyncedPlayback = { pendingPlayback = null },
                            onExpandGuide = { playback ->
                                val plan = session.plan
                                val routine = MovementRoutine.from(
                                    lifts = plan.lifts,
                                    split = plan.split,
                                    minutes = plan.minutes,
                                    focus = lift.exercise,
                                    restUntil = session.restUntil,
                                    unit = plan.gym.unit,
                                )
                                if (routine != null) {
                                    actions.openGuide(
                                        GuideRequest(
                                            routine = routine,
                                            initialPlayback = playback,
                                            onPlaybackChange = { returned ->
                                                if (session.next?.exercise == returned.exercise) {
                                                    pendingPlayback = returned
                                                }
                                            },
                                        ),
                                    )
                                }
                            },
                        )
                    },
                    trailing = { wide ->
                        ActiveTrailingPane(
                            session = session,
                            lift = lift,
                            set = set,
                            position = nextPosition,
                            setLabel = setLabel(lift, set, nextPosition),
                            actuals = actualsForDiagram(lift, nextPosition),
                            completedForLift = loggedSets(lift).size,
                            priorSet = store.log.previousWorkSet(session),
                            wide = wide,
                            compact = compact,
                            largeType = largeType,
                            onTargetAdjusted = { updated ->
                                adjustment = SetAdjustment.create(nextPosition, updated)
                            },
                            onOpenEditSet = {
                                editor = SetEdit(
                                    action = SetEdit.Action.Log(nextPosition, set),
                                    label = setLabel(lift, set, nextPosition),
                                )
                            },
                            onEditLastSet = { last ->
                                editor = SetEdit(
                                    action = SetEdit.Action.Correct(session.id, last),
                                    label = lastLoggedLabel(last),
                                )
                            },
                            onMatchPrevious = { priorTarget ->
                                adjustment = SetAdjustment.create(nextPosition, priorTarget)
                            },
                            onOpenPlan = { showingPlan = true },
                        )
                    },
                )
            } else {
                TrainingPage(
                    modifier = Modifier.weight(1f),
                    spacing = 14.dp,
                    usesColumns = false,
                ) {
                    headerContent()
                    ActiveCompletionSection(
                        session = session,
                        recap = store.recap(session),
                        showNextSplit = session.plan.isReplay != true &&
                            session.plan.split.method == store.log.method &&
                            store.log.method.days.size > 1,
                        nextSplitTitle = store.log.method.after(session.plan.split).shortTitle,
                        showFitnessReminder = store.fitnessReminder,
                        preferences = store.log.preferences,
                        largeType = largeType,
                        lastLabelFor = ::lastLoggedLabel,
                        onEditLastSet = { last ->
                            editor = SetEdit(
                                action = SetEdit.Action.Correct(session.id, last),
                                label = lastLoggedLabel(last),
                            )
                        },
                        onRateExercise = { exercise, pref ->
                            store.setPreference(pref, exercise, keepOrder = true)
                        },
                    )
                }
            }

            // Pinned Rest timer panel + primary ActionBar dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brand.canvas),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val restDeadline = session.restUntil
                if (nextPosition != null && restDeadline != null) {
                    val lift = session.plan.lifts[nextPosition.lift]
                    val set = targetFor(nextPosition)
                    val detailText = if (largeType && set.load == 0.0) {
                        set.description(session.plan.gym.unit)
                    } else {
                        set.description(lift.exercise, session.plan.gym.unit)
                    }
                    val canRequestAlerts = store.log.effectiveRestAlertsEnabled &&
                        restAlertState.status == RestAlertAuthorization.notDetermined
                    RestingCard(
                        startedAt = session.restStartedAt ?: session.completed.lastOrNull()?.loggedAt,
                        until = restDeadline,
                        viewportHeight = viewportHeight,
                        wide = isWideViewport,
                        largeType = largeType,
                        reduceMotion = reduceMotion,
                        nextTitle = lift.exercise.title,
                        nextDetail = detailText,
                        nextSet = setLabel(lift, set, nextPosition),
                        barbellPrep = session.barbellPreparation(set.load),
                        barbellLoadFraction = barbellLoadingFraction(session, lift.exercise, set.load),
                        canRequestAlerts = canRequestAlerts,
                        onRequestAlerts = {
                            store.requestRestNotifications()
                        },
                        onPrepareNext = {
                            editor = SetEdit(
                                action = SetEdit.Action.Prepare(nextPosition, set),
                                label = setLabel(lift, set, nextPosition),
                            )
                        },
                        onAdjustRest = { delta -> store.adjustRest(delta) },
                        onSkipRest = { store.skipRest() },
                        onExpired = { store.expireRestIfNeeded() },
                    )
                }

                ActionBar(
                    summary = {
                        val lastLogged = session.completed.lastOrNull()
                        when {
                            isResting && lastLogged != null -> {
                                LoggedSetButton(
                                    set = lastLogged,
                                    unit = session.plan.gym.unit,
                                    label = lastLoggedLabel(lastLogged),
                                    compact = true,
                                    onEdit = {
                                        editor = SetEdit(
                                            action = SetEdit.Action.Correct(session.id, lastLogged),
                                            label = lastLoggedLabel(lastLogged),
                                        )
                                    },
                                )
                            }

                            nextPosition != null -> {
                                val lift = session.plan.lifts[nextPosition.lift]
                                val nextSet = targetFor(nextPosition)
                                Text(
                                    text = nextSet.description(lift.exercise, session.plan.gym.unit),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
                                    color = Brand.text,
                                    modifier = Modifier.testTag("currentTarget"),
                                )
                            }

                            else -> {
                                Text(
                                    text = session.plan.gym.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    },
                    action = {
                        if (nextPosition != null) {
                            val lift = session.plan.lifts[nextPosition.lift]
                            val set = targetFor(nextPosition)
                            val valueDesc = set.description(lift.exercise, session.plan.gym.unit)
                            if (isResting) {
                                SoftActionButton(
                                    text = "Log next set",
                                    onClick = {
                                        store.save { it.recording(nextPosition, load = set.load, reps = set.reps) }
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 112.dp)
                                        .testTag("active.logSet")
                                        .semantics { stateDescription = valueDesc },
                                )
                            } else {
                                MainActionButton(
                                    onClick = {
                                        store.save { it.recording(nextPosition, load = set.load, reps = set.reps) }
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 112.dp)
                                        .testTag("active.logSet")
                                        .semantics { stateDescription = valueDesc },
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text("Log set")
                                    }
                                }
                            }
                        } else {
                            MainActionButton(
                                text = "Finish workout",
                                onClick = { store.end(showSummary = false) },
                                modifier = Modifier.testTag("active.finish"),
                            )
                        }
                    },
                )
            }
        }
    }

    // Active Plan Editor Sheet
    if (showingPlan) {
        fun closePlan() {
            showingPlan = false
            swapTarget = null
        }
        ModalBottomSheet(
            onDismissRequest = ::closePlan,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            ActivePlanSheet(initialSwap = swapTarget, onDismiss = ::closePlan)
        }
    }

    // Edit / Adjust / Correct Set Sheet
    val activeEditor = editor
    if (activeEditor != null) {
        ModalBottomSheet(
            onDismissRequest = { editor = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Brand.canvas,
            contentColor = Brand.text,
        ) {
            EditSetView(
                edit = activeEditor,
                gym = session.plan.gym,
                onPrepared = { adjustment = null },
                onDismiss = { editor = null },
            )
        }
    }

    // Finish early / End workout confirmation dialog
    if (confirmEnd) {
        val baseMessage = if (session.completed.isEmpty()) {
            "No sets have been logged."
        } else {
            "Keep your completed sets and skip the rest."
        }
        val endMessage = if (store.fitnessReminder) {
            "$baseMessage If you started a fitness tracker workout, end it there too."
        } else {
            baseMessage
        }
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            containerColor = Brand.surface,
            titleContentColor = Brand.text,
            textContentColor = Brand.secondary,
            title = { Text("End workout?") },
            text = { Text(endMessage) },
            confirmButton = {
                if (session.completed.isEmpty()) {
                    TextButton(
                        onClick = {
                            confirmEnd = false
                            store.end(showSummary = false)
                        },
                        modifier = Modifier.testTag("active.confirmDiscard"),
                    ) {
                        Text("Discard empty workout", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    TextButton(
                        onClick = {
                            confirmEnd = false
                            store.end(showSummary = true)
                        },
                        modifier = Modifier.testTag("active.confirmSave"),
                    ) {
                        Text("Save logged sets", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmEnd = false },
                    modifier = Modifier.testTag("active.keepTraining"),
                ) {
                    Text("Keep training", color = Brand.secondary)
                }
            },
        )
    }
}

@Composable
private fun EmptyWorkout(startedAt: Instant, onAdd: () -> Unit, onEnd: () -> Unit) {
    var seconds by remember(startedAt) { mutableStateOf(0L) }
    LaunchedEffect(startedAt) {
        while (true) {
            seconds = Duration.between(startedAt, Instant.now()).seconds.coerceAtLeast(0)
            delay(1_000)
        }
    }
    TrainingPage(usesColumns = false) { _ ->
        Text("Empty workout", style = MaterialTheme.typography.headlineSmall, color = Brand.text)
        Text(
            "%d:%02d".format(seconds / 60, seconds % 60),
            style = MaterialTheme.typography.displaySmall.tabular,
            color = Brand.text,
            modifier = Modifier.testTag("active.elapsed"),
        )
        MainActionButton(
            text = "Add exercise",
            onClick = onAdd,
            modifier = Modifier.fillMaxWidth().testTag("active.addFirst"),
        )
        TextButton(onClick = onEnd, modifier = Modifier.testTag("active.end")) {
            Text("End workout", color = Brand.danger)
        }
    }
}

@Composable
private fun ActiveWorkoutHeader(
    session: TrainingSession,
    liveConfigured: Boolean,
    restingExercise: Exercise?,
    compact: Boolean,
    largeType: Boolean,
    narrowPhone: Boolean,
    reduceMotion: Boolean,
    stationNotes: List<app.hearthfit.core.StationNote>,
    showFitnessReminder: Boolean,
    onOpenLiveCoach: () -> Unit,
    onUndo: () -> Unit,
    onOpenPlan: () -> Unit,
    onEnd: () -> Unit,
) {
    val stacked = largeType || (liveConfigured && narrowPhone)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
    ) {
        val progressText: @Composable () -> Unit = {
            Text(
                text = "${session.completed.size} of ${session.plan.totalSets} sets",
                style = MaterialTheme.typography.bodySmall.tabular,
                color = Brand.secondary,
                modifier = Modifier.testTag("sessionProgress"),
            )
        }

        val leadingIdentity: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (liveConfigured) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(PlateShape(cut = 6.dp))
                            .background(Brand.raised, PlateShape(cut = 6.dp))
                            .testTag("active.liveCoach")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Open Live Coach"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button, onClick = onOpenLiveCoach),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_hearth_mark),
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(22.dp),
                    )
                }

                if (restingExercise != null) {
                    Text(
                        text = restingExercise.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                        modifier = Modifier
                            .testTag("restExercise")
                            .semantics { heading() },
                    )
                } else {
                    Text(
                        text = session.plan.split.rawValue,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                }
            }
        }

        val actionControls: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (largeType) 12.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (session.completed.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("active.undo")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Undo last set"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button, onClick = onUndo),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Undo,
                            contentDescription = null,
                            tint = Brand.text,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (session.next != null) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .testTag("active.plan")
                            .clickable(role = Role.Button, onClick = onOpenPlan)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Plan",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .testTag("active.end")
                            .clickable(role = Role.Button, onClick = onEnd)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "End",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                        )
                    }
                }
            }
        }

        if (stacked) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    leadingIdentity()
                    Spacer(modifier = Modifier.weight(1f))
                    if (!largeType) progressText()
                }
                if (largeType) progressText()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    actionControls()
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leadingIdentity()
                progressText()
                Spacer(modifier = Modifier.weight(1f))
                actionControls()
            }
        }

        // Lift progress strip
        val segmentShape = remember { PlateShape(cut = 2.dp) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            session.plan.lifts.forEach { lift ->
                val logged = session.completed.count { it.exercise == lift.exercise }
                val targetFraction = (logged.toFloat() / max(1, lift.sets.size).toFloat()).coerceIn(0f, 1f)
                val animatedFraction by animateFloatAsState(
                    targetValue = targetFraction,
                    animationSpec = if (reduceMotion) {
                        snap()
                    } else {
                        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
                    },
                    label = "liftProgress_${lift.exercise.rawValue}",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(segmentShape)
                        .background(Brand.separator, segmentShape),
                ) {
                    if (animatedFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedFraction)
                                .fillMaxHeight()
                                .background(Brand.color(lift.exercise.muscle.group), segmentShape),
                        )
                    }
                }
            }
        }

        // Station notes banner (seat & grip memory for machine exercises)
        stationNotes.forEach { note ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("stationNote.${note.exercise.rawValue}"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bookmark,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "${note.station} · Seat ${note.seat} · ${note.grip.rawValue} grip",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.accent,
                )
            }
        }

        // Fitness tracking reminder before first logged set
        if (showFitnessReminder) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("active.fitnessReminder"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Watch,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Start Strength Training on your watch or fitness app to track your session.",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = Brand.accent,
                )
            }
        }
    }
}

@Composable
private fun ActiveLeadingPane(
    session: TrainingSession,
    lift: PlannedLift,
    position: SetPosition,
    maxStageWidth: Dp,
    compact: Boolean,
    isResting: Boolean,
    hideTitleForAccessibilityRest: Boolean,
    onSwap: () -> Unit,
    covered: Boolean,
    syncedPlayback: MovementPlaybackState?,
    onConsumeSyncedPlayback: () -> Unit,
    onExpandGuide: (MovementPlaybackState) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact || isResting) 6.dp else 12.dp),
    ) {
        if (!hideTitleForAccessibilityRest) {
            val number = position.lift + 1
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "$number. ${lift.exercise.title}",
                        style = (if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall).copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp,
                        ),
                        color = Brand.text,
                        modifier = Modifier.semantics {
                            contentDescription = "Exercise $number of ${session.plan.lifts.size}, ${lift.exercise.title}"
                            heading()
                        },
                    )
                    Text(
                        text = "${lift.exercise.equipmentLabel} · ${lift.exercise.muscle.rawValue}",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Brand.secondary,
                    )
                }
                if (session.canSwapLift(position.lift)) {
                    TextButton(onClick = onSwap, modifier = Modifier.testTag("active.swap")) {
                        Text("Swap", color = Brand.accent)
                    }
                }
            }
        }

        val roundLabel = session.plan.supersetRoundLabel(position)
        if (roundLabel != null) {
            val partnerTitle = session.plan.supersetPartner(position.lift)
                ?.let { session.plan.lifts[it].exercise.title }
            val badgeText = if (partnerTitle != null) "$roundLabel · with $partnerTitle" else roundLabel
            val badgeShape = remember { PlateShape(cut = 5.dp) }
            Row(
                modifier = Modifier
                    .clip(badgeShape)
                    .background(Brand.accent, badgeShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .testTag("supersetRoundBadge")
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = null,
                    tint = Brand.onAccent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.onAccent,
                )
            }
        }

        ActiveMovement(
            exercise = lift.exercise,
            covered = covered,
            syncedPlayback = syncedPlayback,
            onConsumeSyncedPlayback = onConsumeSyncedPlayback,
            maxStageWidth = maxStageWidth,
            compact = compact || isResting,
            onExpand = onExpandGuide,
        )
    }
}

private fun stageWidthFor(
    session: TrainingSession,
    position: SetPosition,
    pageHeight: Dp,
    wide: Boolean,
    compact: Boolean,
    largeType: Boolean,
    fontScale: Float,
    showFitnessReminder: Boolean,
): Dp {
    val maximum = if (wide) 460.dp else 378.dp
    if (pageHeight <= 0.dp || largeType) return maximum
    val paired = session.plan.supersetRoundLabel(position) != null
    if (session.restUntil != null) {
        // Leave room for the header, lift title, and movement cue above the pinned rest dock
        // so the studio viewport keeps crisp rounded bottom corners without clipping.
        var reserved = if (compact) 152.dp else 188.dp
        if (paired) reserved += 36.dp
        if (fontScale > 1.05f) reserved += 38.dp
        val budgeted = ((pageHeight - reserved).value * 1.2f).dp
        return budgeted.coerceIn(172.dp, maximum)
    }
    if (!wide && (compact || session.completed.isNotEmpty())) {
        var reserved = if (compact) 289.dp else 324.dp
        if (Equipment.barbell in position.exercise.gear) reserved += if (compact) 32.dp else 40.dp
        if (session.completed.isNotEmpty()) reserved += if (compact) 29.dp else 48.dp
        if (paired) reserved += 36.dp
        if (showFitnessReminder && session.completed.isEmpty()) reserved += 40.dp
        if (fontScale > 1.05f) reserved += 42.dp
        val budgeted = ((pageHeight - reserved).value * 1.2f).dp
        return budgeted.coerceIn(224.dp, maximum)
    }
    return maximum
}

@Composable
private fun ActiveTrailingPane(
    session: TrainingSession,
    lift: PlannedLift,
    set: SetTarget,
    position: SetPosition,
    setLabel: String,
    actuals: List<SetTarget>,
    completedForLift: Int,
    priorSet: PriorSet?,
    wide: Boolean,
    compact: Boolean,
    largeType: Boolean,
    onTargetAdjusted: (SetTarget) -> Unit,
    onOpenEditSet: () -> Unit,
    onEditLastSet: (LoggedSet) -> Unit,
    onMatchPrevious: (SetTarget) -> Unit,
    onOpenPlan: () -> Unit,
) {
    val gym = session.plan.gym
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        // Plate-change bar callout (with SteelBar visualization) when not shown inside Rest dock
        if (session.restUntil == null || largeType) {
            val prep = session.barbellPreparation(set.load)
            if (prep != null) {
                LoadChangeCallout(
                    prep = prep,
                    loadingFraction = barbellLoadingFraction(session, lift.exercise, set.load),
                    compact = false,
                )
            }
        }

        // Current set header + "Edit or add effort" + Weight & Rep steppers
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val editEffortButton: @Composable () -> Unit = {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("active.editSet")
                        .clickable(role = Role.Button, onClick = onOpenEditSet),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Edit or add effort",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Brand.accent,
                    )
                }
            }

            if (largeType) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = setLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                    editEffortButton()
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = setLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    editEffortButton()
                }
            }

            val weightStepper: (@Composable (Modifier) -> Unit)? = run {
                val range = gym.range(lift.exercise)
                when {
                    range != null -> {
                        val currentIndex = range.indexAtOrBelow(set.load);
                        @Composable { mod: Modifier ->
                            StepperCard(
                                label = "weight",
                                header = "WEIGHT · ${gym.unit.rawValue}",
                                displayValue = range.load(currentIndex).loadLabel,
                                canLower = currentIndex > 0,
                                canRaise = currentIndex < range.lastIndex,
                                decreaseTag = "active.decreaseWeight",
                                increaseTag = "active.increaseWeight",
                                modifier = mod,
                                onChange = { delta ->
                                    val nextIdx = (currentIndex + delta).coerceIn(0, range.lastIndex)
                                    if (nextIdx != currentIndex) {
                                        onTargetAdjusted(set.copy(load = range.load(nextIdx)))
                                    }
                                },
                            )
                        }
                    }

                    lift.exercise.offersAddedWeight || set.load > 1e-7 -> {
                        val step = gym.addedWeightStep
                        val maxStep = round(gym.addedWeightMaximum / step).toInt()
                        val currentStep = round(set.load / step).toInt().coerceIn(0, maxStep)
                        val displayVal = if (currentStep == 0) {
                            "BW"
                        } else {
                            "+${(currentStep * step).loadLabel}"
                        };
                        @Composable { mod: Modifier ->
                            StepperCard(
                                label = "weight",
                                header = "ADDED · ${gym.unit.rawValue}",
                                displayValue = displayVal,
                                canLower = currentStep > 0,
                                canRaise = currentStep < maxStep,
                                decreaseTag = "active.decreaseWeight",
                                increaseTag = "active.increaseWeight",
                                modifier = mod,
                                onChange = { delta ->
                                    val nextStep = (currentStep + delta).coerceIn(0, maxStep)
                                    if (nextStep != currentStep) {
                                        val raw = round(nextStep * step * 100.0) / 100.0
                                        val clamped = raw.coerceIn(0.0, gym.addedWeightMaximum)
                                        onTargetAdjusted(set.copy(load = clamped))
                                    }
                                },
                            )
                        }
                    }

                    else -> null
                }
            }

            val repStepper: @Composable (Modifier) -> Unit = { mod ->
                StepperCard(
                    label = "reps",
                    header = "REPS",
                    displayValue = set.reps.toString(),
                    canLower = set.reps > 1,
                    canRaise = set.reps < 999,
                    decreaseTag = "active.decreaseReps",
                    increaseTag = "active.increaseReps",
                    modifier = mod,
                    onChange = { delta ->
                        val nextReps = (set.reps + delta).coerceIn(1, 999)
                        if (nextReps != set.reps) {
                            onTargetAdjusted(set.copy(reps = nextReps))
                        }
                    },
                )
            }

            if (largeType || weightStepper == null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    weightStepper?.invoke(Modifier.fillMaxWidth())
                    repStepper(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    weightStepper(Modifier.weight(1f))
                    repStepper(Modifier.weight(1f))
                }
            }
        }

        // Last logged set button when not resting
        if (session.restUntil == null) {
            val last = session.completed.lastOrNull()
            if (last != null) {
                val number = session.completed.count {
                    it.exercise == last.exercise && it.actual.isWarmup == last.actual.isWarmup
                }
                val label = if (last.actual.isWarmup) "Warm-up $number" else "Work set $number"
                LoggedSetButton(
                    set = last,
                    unit = gym.unit,
                    label = label,
                    compact = false,
                    onEdit = { onEditLastSet(last) },
                )
            }
        }

        // Previous work set comparison + "Match" action
        if (priorSet != null) {
            val dateFmt = remember {
                DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).withZone(ZoneId.systemDefault())
            }
            val dateText = dateFmt.format(priorSet.date)
            val valueText = priorSet.target.description(lift.exercise, priorSet.unit)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Last time · $dateText · $valueText",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = Brand.secondary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lastTime"),
                )
                if (priorSet.canMatch && set != priorSet.target) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .testTag("active.matchPrevious")
                            .clickable(role = Role.Button) { onMatchPrevious(priorSet.target) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Match",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }
            }
        }

        Rule()

        SetDiagram(
            sets = actuals,
            unit = gym.unit,
            completed = completedForLift,
            active = true,
            tint = Brand.color(lift.exercise.muscle.group),
            exercise = lift.exercise,
        )

        if (wide) {
            UpNextWideCard(
                session = session,
                afterPosition = position,
                onOpenPlan = onOpenPlan,
            )
        } else {
            val nextDifferent = remember(session, position) {
                nextDifferentLift(session, position)
            }
            if (nextDifferent != null) {
                Rule()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SubdirectoryArrowRight,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Next lift · ${nextDifferent.title}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepperCard(
    label: String,
    header: String,
    displayValue: String,
    canLower: Boolean,
    canRaise: Boolean,
    decreaseTag: String,
    increaseTag: String,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    val shape = remember { PlateShape(cut = 8.dp) }
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .clip(shape)
            .background(Brand.surface, shape)
            .border(0.75.dp, Brand.separator, shape),
    ) {
        IndexLabel(
            text = header,
            modifier = Modifier
                .padding(top = 6.dp)
                .padding(horizontal = 10.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 52.dp)
                    .alpha(if (canLower) 1f else 0.38f)
                    .testTag(decreaseTag)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Decrease $label"
                        role = Role.Button
                    }
                    .clickable(enabled = canLower, role = Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onChange(-1)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
            }

            Text(
                text = displayValue,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold).tabular,
                color = Brand.text,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier
                    .weight(1f)
                    .testTag("wheel.$label"),
            )

            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 52.dp)
                    .alpha(if (canRaise) 1f else 0.38f)
                    .testTag(increaseTag)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Increase $label"
                        role = Role.Button
                    }
                    .clickable(enabled = canRaise, role = Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onChange(1)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun LoadChangeCallout(
    prep: BarbellPreparation,
    loadingFraction: Float?,
    compact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loadingFraction != null) {
            SteelBar(
                loading = loadingFraction,
                modifier = Modifier
                    .width(if (compact) 74.dp else 94.dp)
                    .height(if (compact) 26.dp else 32.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = prep.change,
                style = (if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium).copy(
                    fontWeight = FontWeight.SemiBold,
                ).tabular,
                color = Brand.accent,
                modifier = Modifier.testTag("active.barChange"),
            )
            prep.breakdown?.let { breakdown ->
                Text(
                    text = breakdown,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium).tabular,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("barPlateBreakdown"),
                )
            }
        }
    }
}

@Composable
private fun SoftActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val shape = remember { PlateShape(cut = 9.dp) }
    Box(
        modifier = modifier
            .then(if (largeType) Modifier.fillMaxWidth() else Modifier)
            .defaultMinSize(minHeight = 46.dp)
            .clip(shape)
            .background(Brand.surface, shape)
            .border(
                width = 1.2.dp,
                color = if (enabled) Brand.accent.copy(alpha = 0.65f) else Brand.separator,
                shape = shape,
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 17.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) Brand.accent else Brand.secondary,
        )
    }
}

@Composable
private fun RestingCard(
    startedAt: Instant?,
    until: Instant,
    viewportHeight: Dp,
    wide: Boolean,
    largeType: Boolean,
    reduceMotion: Boolean,
    nextTitle: String,
    nextDetail: String,
    nextSet: String,
    barbellPrep: BarbellPreparation?,
    barbellLoadFraction: Float?,
    canRequestAlerts: Boolean,
    onRequestAlerts: () -> Unit,
    onPrepareNext: () -> Unit,
    onAdjustRest: (Int) -> Unit,
    onSkipRest: () -> Unit,
    onExpired: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var now by remember(until) { mutableStateOf(Instant.now()) }
    val currentOnExpired by rememberUpdatedState(onExpired)

    LaunchedEffect(until, isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (true) {
            val currentNow = Instant.now()
            now = currentNow
            if (!until.isAfter(currentNow)) {
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    currentOnExpired()
                }
                break
            }
            delay(1000L)
        }
    }

    val rawSeconds = Duration.between(now, until).toMillis().toDouble() / 1000.0
    val remainingExact = rawSeconds.coerceIn(0.0, 86_400.0)
    val remaining = ceil(remainingExact).toInt().coerceAtLeast(0)
    val startInstant = startedAt ?: now
    val totalSeconds = max(1.0, Duration.between(startInstant, until).toMillis().toDouble() / 1000.0)
    val targetProgress = (remainingExact / totalSeconds).toFloat().coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 900),
        label = "restProgress",
    )

    val tint = Brand.accent
    val cardShape = remember { PlateShape(cut = 16.dp) }
    val trackShape = remember { PlateShape(cut = 3.dp) }
    val prepShape = remember { PlateShape(cut = 8.dp) }

    val alertButton: @Composable () -> Unit = {
        if (canRequestAlerts) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .testTag("active.restAlert")
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Alert me when rest ends"
                        role = Role.Button
                    }
                    .clickable(role = Role.Button, onClick = onRequestAlerts)
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Notifications,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                if (!largeType) {
                    Text(
                        text = "Alert me",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                }
            }
        }
    }

    val statusHeader: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Timer,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
            IndexLabel("Resting", tint = Brand.text)
            Spacer(modifier = Modifier.weight(1f))
            alertButton()
        }
    }

    val countdownHero: @Composable (Int, Boolean) -> Unit = { fontSizeSp, leading ->
        Text(
            text = String.format(Locale.US, "%d:%02d", remaining / 60, remaining % 60),
            style = if (largeType) {
                MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold).tabular
            } else {
                MaterialTheme.typography.displaySmall.copy(
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp + 4).sp,
                    fontWeight = FontWeight.Bold,
                ).tabular
            },
            color = tint,
            maxLines = 1,
            textAlign = if (leading) TextAlign.Start else TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("active.restTime"),
        )
    }

    val progressTrack: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (largeType) 5.dp else 8.dp)
                .clip(trackShape)
                .background(Brand.separator, trackShape)
                .clearAndSetSemantics {},
        ) {
            if (animatedProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedProgress)
                        .fillMaxHeight()
                        .background(tint, trackShape),
                )
            }
        }
    }

    val prepareButton: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .testTag("active.adjustNextSet")
                .semantics(mergeDescendants = true) {
                    contentDescription = "Adjust next set"
                    stateDescription = "$nextTitle, $nextSet, $nextDetail"
                    role = Role.Button
                }
                .clickable(role = Role.Button, onClick = onPrepareNext)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (largeType) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(
                    text = "Adjust",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }
    }

    val upNextPrepCard: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(prepShape)
                .background(Brand.raised, prepShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IndexLabel("Up next · $nextTitle", tint = Brand.secondary)
                    Text(
                        text = nextDetail,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                        color = Brand.text,
                        modifier = Modifier.testTag("currentTarget"),
                    )
                    Text(
                        text = nextSet,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
                prepareButton()
            }
            if (barbellPrep != null) {
                Rule()
                LoadChangeCallout(
                    prep = barbellPrep,
                    loadingFraction = barbellLoadFraction,
                    compact = true,
                )
            }
        }
    }

    val controlsDeck: @Composable () -> Unit = {
        val btnShape = remember { PlateShape(cut = 8.dp) }
        val btnHeight = if (largeType) 44.dp else 48.dp
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(if (largeType) 6.dp else 10.dp),
        ) {
            RestAdjustButton(
                title = "-15s",
                label = "Subtract 15 seconds",
                tag = "active.restMinus15",
                height = btnHeight,
                largeType = largeType,
                shape = btnShape,
                modifier = Modifier.weight(1f),
                onClick = { onAdjustRest(-TrainingSession.restAdjustmentStep) },
            )
            RestAdjustButton(
                title = "+15s",
                label = "Add 15 seconds",
                tag = "active.restPlus15",
                height = btnHeight,
                largeType = largeType,
                shape = btnShape,
                modifier = Modifier.weight(1f),
                onClick = { onAdjustRest(TrainingSession.restAdjustmentStep) },
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = btnHeight)
                    .clip(btnShape)
                    .background(tint, btnShape)
                    .testTag("active.restSkip")
                    .clickable(role = Role.Button, onClick = onSkipRest)
                    .padding(horizontal = if (largeType) 8.dp else 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (largeType) "Skip" else "Skip rest",
                    style = (if (largeType) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium).copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Brand.onAccent,
                    maxLines = 1,
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .widthIn(max = 1180.dp)
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp)
            .testTag("restingBanner"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(Brand.surface, cardShape)
                .border(1.6.dp, tint, cardShape),
        ) {
            // Top accent bar
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .height(3.dp)
                    .background(tint)
                    .clearAndSetSemantics {},
            )

            if (wide && !largeType) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        statusHeader()
                        countdownHero(56, false)
                        progressTrack()
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        upNextPrepCard()
                        controlsDeck()
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (largeType) 14.dp else 18.dp,
                            vertical = if (largeType) 10.dp else 14.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (largeType) 8.dp else 10.dp),
                ) {
                    if (largeType || viewportHeight <= 720.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Timer,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(18.dp),
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                countdownHero(46, true)
                            }
                            alertButton()
                        }
                    } else {
                        statusHeader()
                        countdownHero(54, false)
                    }
                    progressTrack()
                    if (largeType) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Next · $nextDetail",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = Brand.text,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("currentTarget"),
                            )
                            prepareButton()
                        }
                    } else {
                        upNextPrepCard()
                    }
                    controlsDeck()
                }
            }
        }
    }
}

@Composable
private fun RestAdjustButton(
    title: String,
    label: String,
    tag: String,
    height: Dp,
    largeType: Boolean,
    shape: PlateShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = height)
            .clip(shape)
            .background(Brand.raised, shape)
            .border(0.9.dp, Brand.separator, shape)
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (largeType) 4.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = (if (largeType) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium).copy(
                fontWeight = FontWeight.SemiBold,
            ).tabular,
            color = Brand.accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun UpNextWideCard(
    session: TrainingSession,
    afterPosition: SetPosition,
    onOpenPlan: () -> Unit,
) {
    val upcoming = remember(session, afterPosition) {
        upcomingLiftIndices(session, afterPosition, limit = 3)
    }
    if (upcoming.isEmpty()) return

    val cardShape = remember { PlateShape(cut = 10.dp) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Brand.surface, cardShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IndexLabel("Up next", tint = Brand.secondary)
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 32.dp)
                    .clickable(role = Role.Button, onClick = onOpenPlan),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = "Plan",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }
        upcoming.forEachIndexed { offset, liftIndex ->
            val upcomingLift = session.plan.lifts[liftIndex]
            val tint = Brand.color(upcomingLift.exercise.muscle.group)
            val isSuperset = session.plan.supersetPartner(liftIndex) != null
            if (offset > 0) Rule()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IndexLabel(String.format(Locale.US, "%02d", liftIndex + 1), tint = tint)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = upcomingLift.exercise.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isSuperset) {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = "Superset",
                                tint = Brand.accent,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                    val setWord = if (upcomingLift.workingSets == 1) "set" else "sets"
                    Text(
                        text = "${upcomingLift.workingSets} work $setWord · ${upcomingLift.exercise.muscle.rawValue}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Brand.secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveCompletionSection(
    session: TrainingSession,
    recap: app.hearthfit.core.SessionRecap,
    showNextSplit: Boolean,
    nextSplitTitle: String,
    showFitnessReminder: Boolean,
    preferences: Map<Exercise, Preference>,
    largeType: Boolean,
    lastLabelFor: (LoggedSet) -> String,
    onEditLastSet: (LoggedSet) -> Unit,
    onRateExercise: (Exercise, Preference) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = Brand.success,
                modifier = Modifier.size(26.dp),
            )
            Text(
                text = "All sets logged",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Brand.success,
            )
        }

        val lastLogged = session.completed.lastOrNull()
        if (lastLogged != null) {
            LoggedSetButton(
                set = lastLogged,
                unit = session.plan.gym.unit,
                label = lastLabelFor(lastLogged),
                compact = false,
                onEdit = { onEditLastSet(lastLogged) },
            )
        }

        SessionRecapCard(session = session, recap = recap)

        if (session.completed.isNotEmpty()) {
            WorkoutExportActions(session = session)
        }

        if (showNextSplit) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Up next · $nextSplitTitle",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = Brand.accent,
                )
            }
        }

        if (showFitnessReminder) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Watch,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "End your watch or fitness workout, then rate the session in Journal.",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = Brand.accent,
                )
            }
        }

        Text(
            text = "Rate lifts for future workouts. Tap again to clear.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.secondary,
        )

        session.plan.lifts.forEach { lift ->
            Rule()
            val workWord = if (lift.workingSets == 1) "work set" else "work sets"
            val info: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = lift.exercise.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Text(
                        text = "${lift.workingSets} $workWord",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
            val controls: @Composable () -> Unit = {
                RatingControls(
                    exercise = lift.exercise,
                    current = preferences[lift.exercise] ?: Preference.neutral,
                ) { pref ->
                    onRateExercise(lift.exercise, pref)
                }
            }
            if (largeType) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    info(Modifier.fillMaxWidth())
                    controls()
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    info(Modifier.weight(1f))
                    controls()
                }
            }
        }
    }
}

private fun barbellLoadingFraction(session: TrainingSession, exercise: Exercise, load: Double): Float? {
    if (Equipment.barbell !in exercise.gear) return null
    val bar = session.plan.gym.bar
    val span = max(1.0, bar.maximum - bar.minimum)
    return ((load - bar.minimum) / span).toFloat().coerceIn(0f, 1f)
}

private fun upcomingLiftIndices(session: TrainingSession, afterPosition: SetPosition, limit: Int): List<Int> {
    val slots = session.plan.orderedSetSlots()
    val start = session.completed.size + 1
    if (start >= slots.size) return emptyList()
    val seen = HashSet<Int>().apply { add(afterPosition.lift) }
    val result = mutableListOf<Int>()
    for (idx in start until slots.size) {
        val liftIdx = slots[idx].lift
        if (seen.add(liftIdx)) {
            result.add(liftIdx)
            if (result.size == limit) break
        }
    }
    return result
}

private fun nextDifferentLift(session: TrainingSession, afterPosition: SetPosition): Exercise? {
    val slots = session.plan.orderedSetSlots()
    val start = session.completed.size + 1
    if (start >= slots.size) return null
    val current = session.plan.lifts[afterPosition.lift].exercise
    for (idx in start until slots.size) {
        val candidate = session.plan.lifts[slots[idx].lift].exercise
        if (candidate != current) return candidate
    }
    return null
}
