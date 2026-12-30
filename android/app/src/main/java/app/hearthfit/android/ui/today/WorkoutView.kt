package app.hearthfit.android.ui.today

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Adjust
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Eco
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.LiveCoachRequest
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.RatingControls
import app.hearthfit.android.ui.components.description
import app.hearthfit.android.ui.health.ActionChip
import app.hearthfit.android.ui.health.ActionChipStyle
import app.hearthfit.android.ui.health.ChamferedPlate
import app.hearthfit.android.ui.health.HealthIndexLabel
import app.hearthfit.android.ui.health.HealthLayout
import app.hearthfit.android.ui.health.HealthType
import app.hearthfit.android.ui.health.HealthV2UiState
import app.hearthfit.android.ui.health.HealthViewState
import app.hearthfit.android.ui.health.rememberHealthColors
import app.hearthfit.android.ui.motion.MovementThumbnail
import app.hearthfit.android.ui.setup.reason
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DuoSplitPane
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.HearthSignature
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.Gym
import app.hearthfit.core.GymChange
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.Muscle
import app.hearthfit.core.PlannedLift
import app.hearthfit.core.Preference
import app.hearthfit.core.SetTarget
import app.hearthfit.core.Split
import app.hearthfit.core.StrengthProfile
import app.hearthfit.core.WeightSuggestion
import app.hearthfit.core.WorkoutTiming
import app.hearthfit.core.defaultScheme
import app.hearthfit.core.loadLabel
import app.hearthfit.core.planner
import app.hearthfit.core.tier
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

private sealed class DayChange {
    data class Day(val split: Split) : DayChange()
    data object Scheduled : DayChange()
}

private sealed class WorkoutSheet {
    data object Reason : WorkoutSheet()
    data object Duration : WorkoutSheet()
    data class ChangeGym(val change: GymChange) : WorkoutSheet()
    data object Method : WorkoutSheet()
    data object Timing : WorkoutSheet()
    data object Weights : WorkoutSheet()
    data object Plates : WorkoutSheet()
    data object EquipmentEditor : WorkoutSheet()
    data object NewGym : WorkoutSheet()
    data object Routines : WorkoutSheet()
    data object SaveRoutine : WorkoutSheet()
    data object AddExercise : WorkoutSheet()
    data class ExerciseDetail(val lift: Exercise, val swap: Boolean = false) : WorkoutSheet()

    val locksDraft: Boolean
        get() = when (this) {
            Weights, Plates, is ExerciseDetail, Routines, SaveRoutine, AddExercise, Duration,
            is ChangeGym, NewGym, EquipmentEditor -> true
            else -> false
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkoutView(
    gym: Gym,
    healthUi: HealthV2UiState = HealthV2UiState(),
    onCoreChange: ((HealthViewState) -> HealthViewState) -> Unit = {},
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    val liveAccess = LocalLiveAccess.current
    val snapshot by store.state.collectAsState()
    val liveConfigured by liveAccess.configuredFlow.collectAsState()

    val fontScale = LocalDensity.current.fontScale
    val largeType = fontScale > 1.3f
    val compactText = fontScale <= 1.15f
    val reduceMotion = isReduceMotionEnabled()
    val haptics = LocalHapticFeedback.current

    var sheet by remember { mutableStateOf<WorkoutSheet?>(null) }
    var draftSheetLocked by remember { mutableStateOf(false) }
    var editingPlan by remember { mutableStateOf(false) }
    var pendingDay by remember { mutableStateOf<DayChange?>(null) }
    var rating by remember { mutableStateOf(false) }
    var spotlight by remember { mutableStateOf<Exercise?>(null) }
    var previousExercises by remember { mutableStateOf(store.exercises) }

    val locksDraft = sheet?.locksDraft == true
    LaunchedEffect(locksDraft) {
        if (locksDraft != draftSheetLocked) {
            draftSheetLocked = locksDraft
            if (locksDraft) store.beginDraftSheet() else store.endDraftSheet()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (draftSheetLocked) {
                draftSheetLocked = false
                store.endDraftSheet()
            }
        }
    }

    LaunchedEffect(store.exercises) {
        val next = store.exercises
        val reordered = previousExercises.toSet() == next.toSet()
        if (!reordered) editingPlan = false
        rating = false
        if (reordered || spotlight !in next) {
            spotlight = next.firstOrNull()
        }
        previousExercises = next
    }

    LaunchedEffect(store.split) {
        rating = false
    }

    val method = store.log.method
    val oneOff = store.isReplay || store.split.method == null
    val upcoming = store.upcomingDays.drop(1).firstOrNull() ?: store.nextDay
    val spotlightLift = if (spotlight != null && spotlight in store.exercises) {
        spotlight
    } else {
        store.exercises.firstOrNull()
    }
    val targetMuscles = remember(store.exercises, store.split) {
        val fromLineup = store.exercises.map { it.muscle }.distinct()
        if (fromLineup.isNotEmpty()) {
            fromLineup
        } else {
            val allowed = store.split.groups.toSet()
            Muscle.entries.filter { it.group in allowed }
        }
    }

    fun loadDay(change: DayChange) {
        when (change) {
            is DayChange.Day -> store.switchTo(change.split)
            DayChange.Scheduled -> store.resumeRotation()
        }
    }

    fun chooseDay(change: DayChange) {
        if (change is DayChange.Day && !store.isReplay && change.split == store.split) return
        if (store.hasCustomizedDraft) pendingDay = change else loadDay(change)
    }

    fun openGuide(focus: Exercise? = null) {
        val routine = store.movementRoutine(focus) ?: focus?.let { MovementRoutine(it) } ?: return
        actions.openGuide(
            GuideRequest(
                routine = routine,
                onStartWorkout = if (store.needsWeights) null else {
                    { store.start() }
                },
            ),
        )
    }

    val reasonText = remember(
        store.exercises,
        store.isReplay,
        snapshot.held,
        store.split,
        store.log.preferences,
        store.log.effectiveAnchorHeavyBarbellFirst,
        store.recoveryActivities,
    ) {
        val first = store.exercises.firstOrNull() ?: return@remember ""
        when {
            store.isReplay ->
                "The time limit is yours to set. The estimate includes your sets, setup and rest. Changing the limit keeps today’s lineup and your regular rotation."
            snapshot.held.isNotEmpty() ->
                "Pinned lifts stay in place when you mix. Tap a pin to release it."
            store.split == Split.light ->
                "Two shorter sets per lift today. Your rotation stays in place."
            store.log.preferences[first] == Preference.preferred ->
                "${first.title} leads because you gave it a thumbs-up."
            else -> {
                val level = store.log.recovery(Instant.now(), store.recoveryActivities)[first.muscle]
                when {
                    level != null ->
                        "${first.title} first. Your ${first.muscle.rawValue.lowercase()} recovery estimate is $level%."
                    store.split != Split.light && store.log.effectiveAnchorHeavyBarbellFirst && first.heavy ->
                        "${first.title} anchors today’s workout as your primary barbell lift."
                    store.split == Split.fresh ->
                        "Your least recently trained muscles get priority today."
                    else ->
                        "Pin a lift to keep it when you mix. Tap a lift to swap it."
                }
            }
        }
    }

    val subtotal: String? = when {
        snapshot.held.isNotEmpty() -> "${snapshot.held.size} pinned"
        method.days.size > 1 -> "Next · ${upcoming.shortTitle}"
        else -> null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            DuoSplitPane(
                spacing = 8.dp,
                leadingFraction = 0.45f,
                header = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            HearthSignature(scale = 0.77f)
                            store.log.strengthProfile?.preferredName?.let { name ->
                                Text(
                                    text = "Hi, $name",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("today.greeting"),
                                )
                            }
                        }

                        if (liveConfigured && store.log.strengthProfile?.age != StrengthProfile.AgeBand.under18) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("today.liveCoach")
                                    .semantics {
                                        contentDescription = "Live Coach"
                                        role = Role.Button
                                    }
                                    .clickable(role = Role.Button) {
                                        actions.openLiveCoach(LiveCoachRequest())
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                .testTag("today.routines")
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Routines"
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) { sheet = WorkoutSheet.Routines }
                                .padding(horizontal = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (store.savedRoutines.isEmpty()) {
                                    Icons.Outlined.BookmarkBorder
                                } else {
                                    Icons.Rounded.Bookmark
                                },
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(20.dp),
                            )
                            if (compactText) {
                                Text(
                                    text = "Routines",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.accent,
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("today.settings")
                                .semantics {
                                    contentDescription = "Training settings"
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) { actions.openSettings() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = Brand.text,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                },
                leading = { wide ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val readinessScore = healthUi.readinessScore
                        val scoreDate = healthUi.scoreDate
                        val canUseLighter = store.canUseLighterPlan(readinessScore, scoreDate)
                        val canUndoLighter = store.canUndoLighterPlan
                        val showTodayCall =
                            (healthUi.core.suggestLighterDay && readinessScore != null) || canUndoLighter

                        if (showTodayCall) {
                            val previewExpanded = healthUi.core.lighterPreview && !canUndoLighter
                            val lighterPreview = remember(
                                snapshot.revision,
                                gym,
                                store.minutes,
                                previewExpanded,
                            ) {
                                if (previewExpanded) {
                                    store.log.planner(
                                        gym = gym,
                                        split = Split.light,
                                        minutes = store.minutes,
                                        at = store.coachDate,
                                        including = store.recoveryActivities,
                                    ).exercises()
                                } else {
                                    emptyList()
                                }
                            }
                            TodayLighterCallCard(
                                readinessScore = readinessScore,
                                canUseLighter = canUseLighter,
                                canUndoLighter = canUndoLighter,
                                previewExpanded = previewExpanded,
                                plannedDayLabel = store.nextDay.shortTitle,
                                lighterPreview = lighterPreview,
                                onTogglePreview = {
                                    if (previewExpanded) {
                                        onCoreChange { it.copy(lighterPreview = false) }
                                    } else {
                                        onCoreChange { it.previewLighter() }
                                    }
                                },
                                onUseLighterPlan = {
                                    store.useLighterPlan(readinessScore, scoreDate)
                                },
                                onKeepPlanned = {
                                    onCoreChange { it.keepPlanned() }
                                },
                                onUndoLighterPlan = {
                                    store.undoLighterPlan()
                                },
                            )
                        }

                        val priority = store.log.coachPriority
                        if (priority != null && priority.split == store.split && !store.isReplay) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Next ${priority.split.shortTitle} · ${priority.exercise.title}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { store.savePriority(null) }) {
                                    Text("Clear", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (method.days.size == 1 && !oneOff) {
                                MethodControlsRow(
                                    oneOff = oneOff,
                                    onOpenMethod = { sheet = WorkoutSheet.Method },
                                    onChooseDay = ::chooseDay,
                                )
                            }

                            if (oneOff) {
                                OneOffHeader(
                                    split = store.split,
                                    isReplay = store.isReplay,
                                    activeRoutineName = store.activeRoutineName,
                                    nextDayShort = store.nextDay.shortTitle,
                                    largeType = largeType,
                                    onReturn = { chooseDay(DayChange.Scheduled) },
                                )
                            } else if (method.days.size > 1) {
                                DayTrack(onSelect = { chooseDay(DayChange.Day(it)) })
                                store.rotation(method)?.let { rotation ->
                                    Row(
                                        modifier = Modifier
                                            .padding(vertical = 4.dp)
                                            .testTag("today.rotation"),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Book,
                                            contentDescription = null,
                                            tint = Brand.secondary,
                                            modifier = Modifier
                                                .padding(top = 1.dp)
                                                .size(15.dp),
                                        )
                                        Text(
                                            text = rotation.reason,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                    }
                                }
                            }

                            // Gym / Duration / Edit plan bar
                            TodayControlsRow(
                                gym = gym,
                                gyms = store.log.gyms,
                                minutes = store.minutes,
                                hasCustomizedDraft = store.hasCustomizedDraft,
                                editingPlan = editingPlan,
                                onSelectGym = { target ->
                                    val change = store.gymChange(target)
                                    if (change != null) {
                                        sheet = WorkoutSheet.ChangeGym(change)
                                    } else {
                                        store.choose(target)
                                    }
                                },
                                onOpenPlates = { sheet = WorkoutSheet.Plates },
                                onOpenEquipment = { sheet = WorkoutSheet.EquipmentEditor },
                                onOpenNewGym = { sheet = WorkoutSheet.NewGym },
                                onOpenDurationSheet = { sheet = WorkoutSheet.Duration },
                                onSetDuration = { store.setDuration(it) },
                                onToggleEdit = {
                                    if (rating) rating = false
                                    editingPlan = !editingPlan
                                },
                            )

                            if (editingPlan) {
                                Panel(padding = 10.dp) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (method.days.size > 1 || oneOff) {
                                            MethodControlsRow(
                                                oneOff = oneOff,
                                                onOpenMethod = { sheet = WorkoutSheet.Method },
                                                onChooseDay = ::chooseDay,
                                            )
                                        }
                                        WrapRow(spacing = 16.dp, lineSpacing = 2.dp) {
                                            PlanActionItem(
                                                label = "Equipment",
                                                icon = Icons.Rounded.FitnessCenter,
                                                onClick = { sheet = WorkoutSheet.EquipmentEditor },
                                                tag = "today.editEquipment",
                                            )
                                            if (!store.needsWeights && store.exercises.any { gym.range(it) != null }) {
                                                PlanActionItem(
                                                    label = "Weights",
                                                    icon = null,
                                                    onClick = { sheet = WorkoutSheet.Weights },
                                                    tag = "today.editDraftWeights",
                                                )
                                            }
                                            if (store.exercises.isNotEmpty()) {
                                                PlanActionItem(
                                                    label = if (rating) "Done rating" else "Rate",
                                                    icon = if (rating) Icons.Rounded.Check else Icons.Rounded.ThumbUp,
                                                    onClick = { rating = !rating },
                                                    tag = "today.rateLifts",
                                                )
                                                PlanActionItem(
                                                    label = "Add",
                                                    icon = Icons.Rounded.Add,
                                                    enabled = store.eligibleDraftAdditions.isNotEmpty(),
                                                    onClick = { sheet = WorkoutSheet.AddExercise },
                                                    tag = "today.addDraftExercise",
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (wide && store.exercises.isNotEmpty()) {
                            TargetReadinessStrip(
                                targetMuscles = targetMuscles,
                                recovery = store.log.recovery(Instant.now(), store.recoveryActivities),
                            )
                            spotlightLift?.let { lift ->
                                SpotlightCard(
                                    lift = lift,
                                    index = store.exercises.indexOf(lift).coerceAtLeast(0),
                                    totalCount = store.exercises.size,
                                    subtitle = exerciseSubtitle(
                                        lift = lift,
                                        plan = store.preview(lift),
                                        gym = gym,
                                    ),
                                    onPrevious = {
                                        val idx = store.exercises.indexOf(lift).coerceAtLeast(0)
                                        val prev = (idx - 1 + store.exercises.size) % store.exercises.size
                                        spotlight = store.exercises[prev]
                                    },
                                    onNext = {
                                        val idx = store.exercises.indexOf(lift).coerceAtLeast(0)
                                        val next = (idx + 1) % store.exercises.size
                                        spotlight = store.exercises[next]
                                    },
                                    onExpand = { openGuide(focus = lift) },
                                    onCustomize = { sheet = WorkoutSheet.ExerciseDetail(lift) },
                                )
                            }
                        }
                    }
                },
                trailing = { wide ->
                    if (store.exercises.isEmpty()) {
                        Panel(padding = 20.dp) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FitnessCenter,
                                    contentDescription = null,
                                    tint = Brand.secondary,
                                    modifier = Modifier.size(32.dp),
                                )
                                Text(
                                    text = "No matching exercises",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "Try another training day or review your equipment and exclusions.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.secondary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (store.eligibleDraftAdditions.isNotEmpty()) {
                                        TextButton(
                                            onClick = { sheet = WorkoutSheet.AddExercise },
                                            modifier = Modifier.testTag("today.addDraftExercise"),
                                        ) {
                                            Text("Add exercise", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    TextButton(onClick = { actions.openSettings() }) {
                                        Text("Review settings", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            // Summary + Mix lifts
                            val timing = store.timing
                            FitRowOrColumn(
                                modifier = Modifier.padding(bottom = 9.dp),
                                horizontalSpacing = 6.dp,
                                verticalSpacing = 4.dp,
                                leading = {
                                    if (timing != null) {
                                        TimeSummary(
                                            timing = timing,
                                            onClick = { sheet = WorkoutSheet.Timing },
                                        )
                                    }
                                },
                                trailing = {
                                    if (!rating) {
                                        val allHeld = snapshot.held.size == store.exercises.size
                                        val mixShape = PlateShape(8.dp)
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .clip(mixShape)
                                                .background(Brand.raised, mixShape)
                                                .testTag("today.mix")
                                                .clickable(enabled = !allHeld, role = Role.Button) {
                                                    store.shuffle()
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Shuffle,
                                                contentDescription = null,
                                                tint = if (allHeld) Brand.secondary else Brand.accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = if (snapshot.held.isEmpty()) "Mix lifts" else "Mix unpinned",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (allHeld) Brand.secondary else Brand.accent,
                                            )
                                        }
                                    }
                                },
                            )

                            if (rating) {
                                Text(
                                    text = "More often or less often. Tap again to clear. Changes apply the next time you mix or plan.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                    modifier = Modifier.padding(bottom = 10.dp),
                                )
                            }

                            // Exercise lineup card
                            val cardShape = PlateShape(11.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(cardShape)
                                    .background(Brand.surface, cardShape)
                                    .padding(start = 12.dp, end = 4.dp),
                            ) {
                                store.exercises.forEachIndexed { index, lift ->
                                    if (index > 0) Rule()
                                    TodayExerciseRow(
                                        exercise = lift,
                                        held = lift in snapshot.held,
                                        gym = gym,
                                        wide = wide,
                                        rating = rating,
                                        editingPlan = editingPlan,
                                        isSpotlighted = wide && !rating && spotlightLift == lift,
                                        largeType = largeType,
                                        reduceMotion = reduceMotion,
                                        onTap = {
                                            spotlight = lift
                                            sheet = WorkoutSheet.ExerciseDetail(lift)
                                        },
                                        onSwap = { sheet = WorkoutSheet.ExerciseDetail(lift, swap = true) },
                                        onToggleHold = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            store.toggleHold(lift)
                                        },
                                        onMakeFirst = {
                                            val idx = store.exercises.indexOf(lift)
                                            if (idx > 0) store.moveDraftExercise(idx, 0)
                                        },
                                    )
                                }
                            }

                            if (!rating) {
                                if (gym.barPlates == null && store.exercises.any { Equipment.barbell in it.gear }) {
                                    Box(modifier = Modifier.padding(top = 8.dp)) {
                                        PlateInventoryPrompt(
                                            gym = gym,
                                            onEdit = { sheet = WorkoutSheet.Plates },
                                        )
                                    }
                                }

                                if (store.isReplay && timing != null) {
                                    RoutineTimingCallout(
                                        timing = timing,
                                        budgetMinutes = store.minutes,
                                        nextDayShort = store.nextDay.shortTitle,
                                    )
                                    Row(
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 44.dp)
                                            .clickable(role = Role.Button) { sheet = WorkoutSheet.Duration }
                                            .padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Schedule,
                                            contentDescription = null,
                                            tint = Brand.accent,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = "Change time",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.accent,
                                        )
                                    }
                                } else if (subtotal != null) {
                                    Text(
                                        text = subtotal,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.secondary,
                                        modifier = Modifier
                                            .padding(top = 8.dp)
                                            .testTag("nextDay"),
                                    )
                                }

                                FitRowOrColumn(
                                    modifier = Modifier.padding(top = 4.dp),
                                    horizontalSpacing = 12.dp,
                                    verticalSpacing = 2.dp,
                                    leading = {
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("today.saveRoutine")
                                                .clickable(
                                                    enabled = store.canSaveCurrentDraftAsRoutine,
                                                    role = Role.Button,
                                                ) { sheet = WorkoutSheet.SaveRoutine }
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.BookmarkBorder,
                                                contentDescription = null,
                                                tint = if (store.canSaveCurrentDraftAsRoutine) Brand.accent else Brand.secondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = "Save routine",
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (store.canSaveCurrentDraftAsRoutine) Brand.accent else Brand.secondary,
                                            )
                                        }
                                    },
                                    trailing = {
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("today.whyPlan")
                                                .clickable(role = Role.Button) { sheet = WorkoutSheet.Reason }
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = if (store.isReplay) "How this works" else "Why this plan?",
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.accent,
                                            )
                                            Icon(
                                                imageVector = Icons.Outlined.Info,
                                                contentDescription = null,
                                                tint = Brand.accent,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                },
            )
        }

        // Fixed Undo banner (handles both lighter-plan swap and regular lineup changes)
        val canUndoLighter = store.canUndoLighterPlan
        val fixedUndoLabel = if (canUndoLighter) "Using lighter plan for today" else store.lineupChangeLabel
        fixedUndoLabel?.let { label ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brand.canvas),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 4.dp)
                        .clip(PlateShape(8.dp))
                        .background(Brand.raised, PlateShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.text,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            if (canUndoLighter) {
                                store.undoLighterPlan()
                            } else {
                                store.undoLineupChange()
                            }
                        },
                        modifier = Modifier.testTag("today.undoLineupChange"),
                    ) {
                        Text("Undo", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Fixed bottom Guide + Start workout bar
        if (store.exercises.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brand.canvas),
                contentAlignment = Alignment.Center,
            ) {
                val guideShape = PlateShape(10.dp)
                val guideButton: @Composable (Modifier) -> Unit = { mod ->
                    Row(
                        modifier = mod
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(guideShape)
                            .background(Brand.raised, guideShape)
                            .testTag("today.guide")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Preview routine"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { openGuide() }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayCircleOutline,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Guide",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = Brand.accent,
                        )
                    }
                }

                val startButton: @Composable (Modifier) -> Unit = { mod ->
                    MainActionButton(
                        onClick = {
                            if (store.needsWeights) {
                                sheet = WorkoutSheet.Weights
                            } else {
                                store.start()
                            }
                        },
                        modifier = mod
                            .defaultMinSize(minHeight = 52.dp)
                            .testTag("today.startWorkout"),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (store.needsWeights) "Review weights" else "Start workout")
                            if (compactText) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 16.dp),
                ) {
                    if (largeType) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            guideButton(Modifier.fillMaxWidth())
                            startButton(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            guideButton(Modifier)
                            startButton(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }

    // Confirm draft replacement when switching days
    ConfirmDraftReplacementDialog(
        pending = pendingDay,
        confirmTitle = { change ->
            when (change) {
                is DayChange.Day -> "Load ${change.split.rawValue}"
                DayChange.Scheduled -> "Use scheduled ${store.nextDay.shortTitle}"
            }
        },
        onDismiss = { pendingDay = null },
        onConfirm = ::loadDay,
    )

    // Active sheet dispatcher
    when (val active = sheet) {
        null -> Unit
        WorkoutSheet.Reason -> {
            val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { sheet = null },
                sheetState = modalState,
                containerColor = Brand.canvas,
                contentColor = Brand.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    SectionHeading(if (store.isReplay) "How this works" else "Why this plan?")
                    Text(
                        text = reasonText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.text,
                    )
                    TargetReadinessStrip(
                        targetMuscles = targetMuscles,
                        recovery = store.log.recovery(Instant.now(), store.recoveryActivities),
                    )
                    MainActionButton(
                        text = "Done",
                        onClick = { sheet = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        WorkoutSheet.Duration -> {
            DraftDurationSheet(
                initialMinutes = store.minutes,
                onDismiss = { sheet = null },
            )
        }
        is WorkoutSheet.ChangeGym -> {
            RoutineAdaptSheet(
                change = active.change,
                onDismiss = { sheet = null },
            )
        }
        WorkoutSheet.Method -> {
            MethodPickerView(onDismiss = { sheet = null })
        }
        WorkoutSheet.Timing -> {
            store.timing?.let { currentTiming ->
                TimingView(timing = currentTiming, onDismiss = { sheet = null })
            } ?: run { sheet = null }
        }
        WorkoutSheet.Weights -> {
            WeightSetupView(gym = gym, onDismiss = { sheet = null })
        }
        WorkoutSheet.Plates -> {
            InventoryEditor(
                item = Equipment.barbell,
                gym = gym,
                onDismiss = { sheet = null },
                onApply = { updated ->
                    val change = store.gymChange(updated)
                    if (change != null) {
                        sheet = WorkoutSheet.ChangeGym(change)
                    } else if (store.choose(updated)) {
                        sheet = null
                    }
                },
            )
        }
        WorkoutSheet.EquipmentEditor -> {
            GymEditorSheet(gym = gym, onDismiss = { sheet = null })
        }
        WorkoutSheet.NewGym -> {
            GymEditorSheet(
                gym = Gym(name = "", equipment = emptySet(), unit = gym.unit),
                onDismiss = { sheet = null },
            )
        }
        WorkoutSheet.Routines -> {
            RoutinesView(onDismiss = { sheet = null })
        }
        WorkoutSheet.SaveRoutine -> {
            SaveRoutineSheet(
                initialName = "${store.split.shortTitle} routine",
                lifts = store.exercises,
                initialPinned = snapshot.held,
                onSave = { name, pinned, mode ->
                    store.saveCurrentDraftAsRoutine(name = name, pinned = pinned, defaultMode = mode)
                },
                onDismiss = { sheet = null },
            )
        }
        WorkoutSheet.AddExercise -> {
            val candidates = Exercise.entries.filter {
                gym.supports(it) &&
                    store.log.preferences[it] != Preference.excluded &&
                    !(store.split == Split.light && it.heavy)
            }
            AddExerciseSheet(
                exercises = candidates,
                selected = store.exercises.toSet(),
                gym = gym,
                light = store.split == Split.light,
                canRemoveLast = false,
                onAdd = { store.addDraftExercise(it) },
                onRemove = { store.removeDraftExercise(it) },
                onDismiss = { sheet = null },
            )
        }
        is WorkoutSheet.ExerciseDetail -> {
            ExerciseView(
                gym = gym,
                exercise = active.lift,
                startInSwaps = active.swap,
                onDismiss = { sheet = null },
            )
        }
    }
}

@Composable
private fun TodayLighterCallCard(
    readinessScore: Int?,
    canUseLighter: Boolean,
    canUndoLighter: Boolean,
    previewExpanded: Boolean,
    plannedDayLabel: String,
    lighterPreview: List<Exercise>,
    onTogglePreview: () -> Unit,
    onUseLighterPlan: () -> Unit,
    onKeepPlanned: () -> Unit,
    onUndoLighterPlan: () -> Unit,
) {
    val colors = rememberHealthColors()
    val scorePrefix = readinessScore?.let { "Readiness $it · " }.orEmpty()
    val headline = if (canUndoLighter) {
        "Lighter plan active"
    } else {
        "${scorePrefix}Lighter option suggested"
    }

    ChamferedPlate(
        cut = HealthLayout.chamferMd,
        containerColor = colors.cautionTone.surface,
        borderColor = colors.cautionTone.border,
        contentPadding = PaddingValues(HealthLayout.space4),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        testTag = "today.callCard",
    ) {
        HealthIndexLabel(
            text = "TODAY'S CALL · NON-BINDING",
            color = Brand.caution,
        )

        Text(
            text = headline,
            style = HealthType.sectionHeading,
            color = Brand.text,
        )

        when {
            canUndoLighter -> {
                Text(
                    text = "Using a lighter plan for today. Tap Undo to restore your planned $plannedDayLabel draft.",
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            }

            canUseLighter -> {
                Text(
                    text = "Your planned workout draft is never modified automatically.",
                    style = HealthType.sub,
                    color = Brand.secondary,
                )
            }

            else -> {
                Text(
                    text = "Active workouts, confirmed drafts, and manual day selections are never altered automatically.",
                    style = HealthType.sub,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("today.lighterCallProtectedNote"),
                )
            }
        }

        if (previewExpanded && !canUndoLighter && lighterPreview.isNotEmpty()) {
            val previewShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(previewShape)
                    .background(Brand.surface, previewShape)
                    .border(HealthLayout.hairline, Brand.separator, previewShape)
                    .padding(HealthLayout.space3)
                    .testTag("today.lighterPreviewList"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HealthIndexLabel(
                    text = "LIGHTER PLAN PREVIEW · 2 SHORTER SETS PER LIFT",
                    color = Brand.secondary,
                )
                lighterPreview.forEachIndexed { index, lift ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = String.format(Locale.US, "%02d", index + 1),
                            style = HealthType.microLabel,
                            color = Brand.caution,
                        )
                        Text(
                            text = lift.title,
                            style = HealthType.sub.copy(fontWeight = FontWeight.Medium),
                            color = Brand.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = lift.muscle.rawValue,
                            style = HealthType.caption,
                            color = Brand.secondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        WrapRow(
            spacing = HealthLayout.space2,
            lineSpacing = HealthLayout.space2,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (canUndoLighter) {
                ActionChip(
                    text = "Undo",
                    onClick = onUndoLighterPlan,
                    style = ActionChipStyle.Caution,
                    testTag = "today.undoLighterPlan",
                )
            } else {
                if (canUseLighter) {
                    ActionChip(
                        text = "Use lighter plan",
                        onClick = onUseLighterPlan,
                        style = ActionChipStyle.Caution,
                        enabled = true,
                        testTag = "today.useLighterPlan",
                    )
                }
                ActionChip(
                    text = if (previewExpanded) "Hide preview" else "Preview lighter option",
                    onClick = onTogglePreview,
                    style = ActionChipStyle.Secondary,
                    testTag = "today.previewLighterPlan",
                )
                ActionChip(
                    text = "Keep planned",
                    onClick = onKeepPlanned,
                    style = ActionChipStyle.Secondary,
                    testTag = "today.keepPlanned",
                )
            }
        }
    }
}

@Composable
private fun MethodControlsRow(
    oneOff: Boolean,
    onOpenMethod: () -> Unit,
    onChooseDay: (DayChange) -> Unit,
) {
    var modeMenuOpen by remember { mutableStateOf(false) }

    FitRowOrColumn(
        horizontalSpacing = 10.dp,
        verticalSpacing = 0.dp,
        leading = { MethodButton(onClick = onOpenMethod) },
        trailing = {
            Box {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("sessionMode")
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Today's mode"
                            role = Role.DropdownList
                        }
                        .clickable(role = Role.DropdownList) { modeMenuOpen = true },
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (oneOff) "One-off" else "Standard",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.secondary,
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                DropdownMenu(
                    expanded = modeMenuOpen,
                    onDismissRequest = { modeMenuOpen = false },
                    containerColor = Brand.surface,
                ) {
                    DropdownMenuItem(
                        text = { Text("Standard", color = Brand.text) },
                        leadingIcon = { Icon(Icons.Rounded.FitnessCenter, null, tint = Brand.accent, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            modeMenuOpen = false
                            onChooseDay(DayChange.Scheduled)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Fresh muscles", color = Brand.text) },
                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, tint = Brand.accent, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            modeMenuOpen = false
                            onChooseDay(DayChange.Day(Split.fresh))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Light day", color = Brand.text) },
                        leadingIcon = { Icon(Icons.Rounded.Eco, null, tint = Brand.success, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            modeMenuOpen = false
                            onChooseDay(DayChange.Day(Split.light))
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun OneOffHeader(
    split: Split,
    isReplay: Boolean,
    activeRoutineName: String?,
    nextDayShort: String,
    largeType: Boolean,
    onReturn: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val labelContent: @Composable () -> Unit = {
            if (activeRoutineName != null) {
                IndexLabel("Saved routine")
            } else {
                Text(
                    text = if (isReplay) "${split.rawValue} · From journal" else split.rawValue,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            }
        }
        val returnButton: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = 44.dp)
                    .testTag("today.returnToPlan")
                    .clickable(role = Role.Button, onClick = onReturn),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "Back to $nextDayShort",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }
        if (largeType) {
            labelContent()
            returnButton()
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) { labelContent() }
                returnButton()
            }
        }
        if (activeRoutineName != null) {
            Text(
                text = activeRoutineName,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp,
                ),
                color = Brand.text,
                modifier = Modifier.testTag("routineProvenance"),
            )
        }
    }
}

@Composable
private fun TodayControlsRow(
    gym: Gym,
    gyms: List<Gym>,
    minutes: Int,
    hasCustomizedDraft: Boolean,
    editingPlan: Boolean,
    onSelectGym: (Gym) -> Unit,
    onOpenPlates: () -> Unit,
    onOpenEquipment: () -> Unit,
    onOpenNewGym: () -> Unit,
    onOpenDurationSheet: () -> Unit,
    onSetDuration: (Int) -> Unit,
    onToggleEdit: () -> Unit,
) {
    var gymMenuOpen by remember { mutableStateOf(false) }
    var durationMenuOpen by remember { mutableStateOf(false) }

    val gymControl: @Composable () -> Unit = {
        Box {
            InlineControlChip(
                title = gym.name,
                icon = Icons.Rounded.LocationOn,
                onClick = { gymMenuOpen = true },
                modifier = Modifier.testTag("today.gym"),
            )
            DropdownMenu(
                expanded = gymMenuOpen,
                onDismissRequest = { gymMenuOpen = false },
                containerColor = Brand.surface,
            ) {
                gyms.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = option.name,
                                color = if (option.id == gym.id) Brand.accent else Brand.text,
                                fontWeight = if (option.id == gym.id) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            gymMenuOpen = false
                            onSelectGym(option)
                        },
                    )
                }
                HorizontalDivider(color = Brand.separator)
                if (Equipment.barbell in gym.equipment) {
                    DropdownMenuItem(
                        text = { Text("Barbell plates", color = Brand.text) },
                        leadingIcon = { Icon(Icons.Outlined.Adjust, null, tint = Brand.accent, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            gymMenuOpen = false
                            onOpenPlates()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Edit equipment", color = Brand.text) },
                    leadingIcon = { Icon(Icons.Rounded.Tune, null, tint = Brand.accent, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        gymMenuOpen = false
                        onOpenEquipment()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Add gym", color = Brand.text) },
                    leadingIcon = { Icon(Icons.Rounded.Add, null, tint = Brand.accent, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        gymMenuOpen = false
                        onOpenNewGym()
                    },
                )
            }
        }
    }

    val durationControl: @Composable () -> Unit = {
        if (hasCustomizedDraft) {
            InlineControlChip(
                title = "$minutes min",
                icon = Icons.Rounded.Schedule,
                onClick = onOpenDurationSheet,
                modifier = Modifier.testTag("today.duration"),
            )
        } else {
            Box {
                InlineControlChip(
                    title = "$minutes min",
                    icon = Icons.Rounded.Schedule,
                    onClick = { durationMenuOpen = true },
                    modifier = Modifier.testTag("today.duration"),
                )
                DropdownMenu(
                    expanded = durationMenuOpen,
                    onDismissRequest = { durationMenuOpen = false },
                    containerColor = Brand.surface,
                ) {
                    listOf(20, 30, 45, 60).forEach { value ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "$value min",
                                    color = if (value == minutes) Brand.accent else Brand.text,
                                    fontWeight = if (value == minutes) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            onClick = {
                                durationMenuOpen = false
                                onSetDuration(value)
                            },
                        )
                    }
                }
            }
        }
    }

    val editControl: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .testTag("today.editPlan")
                .clickable(role = Role.Button, onClick = onToggleEdit),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (editingPlan) Icons.Rounded.Check else Icons.Rounded.Tune,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = if (editingPlan) "Done" else "Edit plan",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
            )
        }
    }

    WrapRow(
        modifier = Modifier.fillMaxWidth(),
        spacing = 14.dp,
        lineSpacing = 0.dp,
    ) {
        gymControl()
        durationControl()
        editControl()
    }
}

@Composable
private fun InlineControlChip(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
            color = Brand.text,
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun PlanActionItem(
    label: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    tag: String,
    enabled: Boolean = true,
) {
    val color = if (enabled) Brand.accent else Brand.secondary
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
    }
}

@Composable
private fun TargetReadinessStrip(
    targetMuscles: List<Muscle>,
    recovery: Map<Muscle, Int>,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IndexLabel("Target muscles", tint = Brand.secondary)
        WrapRow(spacing = 5.dp, lineSpacing = 5.dp) {
            targetMuscles.forEach { muscle ->
                val pct = recovery[muscle]
                val tint = when {
                    pct == null -> Brand.secondary
                    pct >= 80 -> Brand.success
                    pct >= 50 -> Brand.caution
                    else -> Brand.danger
                }
                val shape = PlateShape(5.dp)
                Row(
                    modifier = Modifier
                        .clip(shape)
                        .background(Brand.surface, shape)
                        .border(0.7.dp, tint.copy(alpha = 0.35f), shape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(tint),
                    )
                    Text(
                        text = muscle.rawValue,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Text(
                        text = pct?.let { "$it%" } ?: "–",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                        color = tint,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpotlightCard(
    lift: Exercise,
    index: Int,
    totalCount: Int,
    subtitle: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
    onCustomize: () -> Unit,
) {
    val tint = Brand.color(lift.muscle.group)
    val cardShape = remember { PlateShape(10.dp) }
    val buttonShape = remember { PlateShape(6.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Brand.surface, cardShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IndexLabel(String.format(Locale.US, "%02d", index + 1), tint = tint)
            Text(
                text = lift.title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                ),
                color = Brand.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (totalCount > 1) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(buttonShape)
                        .background(Brand.raised, buttonShape)
                        .testTag("spotlightPrev")
                        .semantics {
                            contentDescription = "Previous movement"
                            role = Role.Button
                        }
                        .clickable(role = Role.Button, onClick = onPrevious),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.ChevronLeft, null, tint = Brand.accent, modifier = Modifier.size(18.dp))
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(buttonShape)
                        .background(Brand.raised, buttonShape)
                        .testTag("spotlightNext")
                        .semantics {
                            contentDescription = "Next movement"
                            role = Role.Button
                        }
                        .clickable(role = Role.Button, onClick = onNext),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.ChevronRight, null, tint = Brand.accent, modifier = Modifier.size(18.dp))
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(PlateShape(8.dp))
                .testTag("spotlightExpand")
                .clickable(role = Role.Button, onClick = onExpand),
        ) {
            MovementThumbnail(
                exercise = lift,
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(buttonShape)
                    .background(Brand.accent, buttonShape)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Brand.onAccent, modifier = Modifier.size(15.dp))
                Text(
                    text = "Watch",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.onAccent,
                )
            }
        }

        WrapRow(spacing = 6.dp, lineSpacing = 6.dp) {
            SpotlightChip(lift.muscle.rawValue, tint)
            SpotlightChip(lift.tier.rawValue, Brand.accent)
            SpotlightChip(lift.equipmentLabel, Brand.secondary)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium).tabular,
                color = Brand.secondary,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = 44.dp)
                    .clip(buttonShape)
                    .background(Brand.raised, buttonShape)
                    .testTag("spotlightCustomize")
                    .clickable(role = Role.Button, onClick = onCustomize)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Customize",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }
    }
}

@Composable
private fun SpotlightChip(text: String, tint: Color) {
    val shape = remember { PlateShape(4.dp) }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = Brand.text,
        modifier = Modifier
            .clip(shape)
            .background(Brand.raised, shape)
            .border(0.7.dp, tint.copy(alpha = 0.45f), shape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun RoutineTimingCallout(
    timing: WorkoutTiming,
    budgetMinutes: Int,
    nextDayShort: String,
) {
    val fits = timing.estimatedMinutes <= budgetMinutes
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Estimated time",
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.secondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${timing.estimatedMinutes} min",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                color = Brand.text,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(PlateShape(9.dp))
                .background(Brand.raised, PlateShape(9.dp))
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (fits) Icons.Rounded.CheckCircle else Icons.Rounded.Schedule,
                contentDescription = null,
                tint = if (fits) Brand.success else Brand.caution,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (fits) {
                        "Fits your $budgetMinutes minutes"
                    } else {
                        "${timing.estimatedMinutes - budgetMinutes} min over budget"
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                    color = Brand.text,
                )
                Text(
                    text = "$nextDayShort stays next in your rotation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }
}

@Composable
private fun TodayExerciseRow(
    exercise: Exercise,
    held: Boolean,
    gym: Gym,
    wide: Boolean,
    rating: Boolean,
    editingPlan: Boolean,
    isSpotlighted: Boolean,
    largeType: Boolean,
    reduceMotion: Boolean,
    onTap: () -> Unit,
    onSwap: () -> Unit,
    onToggleHold: () -> Unit,
    onMakeFirst: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val plan = store.preview(exercise)
    val preference = store.log.preferences[exercise] ?: Preference.neutral
    val tint = Brand.color(exercise.muscle.group)

    val pinRotation by animateFloatAsState(
        targetValue = if (held) 0f else 15f,
        animationSpec = if (reduceMotion) snap() else spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pinRotation",
    )

    val progressNote: String? = remember(store.isReplay, store.loads, store.suggestions, exercise, gym) {
        if (store.isReplay || store.loads[exercise] != null || gym.range(exercise) == null) return@remember null
        val suggestion = store.suggestions[exercise] ?: return@remember null
        if (suggestion.change != WeightSuggestion.Change.progress) return@remember null
        val basis = suggestion.basis as? WeightSuggestion.Basis.History ?: return@remember null
        val load = suggestion.load ?: return@remember null
        if (load <= basis.reference.load || basis.reference.unit != gym.unit) return@remember null
        val each = if (exercise.perHand) " each" else ""
        "Up from ${basis.reference.load.loadLabel} ${gym.unit.rawValue}$each after two full sessions."
    }

    val targetText = rowTargetText(exercise, plan, gym)

    val mainContent: @Composable (Modifier) -> Unit = { mod ->
        Row(
            modifier = mod
                .defaultMinSize(minHeight = 46.dp)
                .testTag("today.exercise.${exercise.rawValue}")
                .clickable(role = Role.Button, onClick = onTap),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!largeType && !editingPlan) {
                MovementThumbnail(
                    exercise = exercise,
                    modifier = Modifier
                        .size(width = 58.dp, height = 48.dp)
                        .clip(PlateShape(6.dp)),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = exercise.title,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                        ),
                        color = Brand.text,
                    )
                    if (!rating && preference != Preference.neutral) {
                        Icon(
                            imageVector = if (preference == Preference.less) Icons.Rounded.ThumbDown else Icons.Rounded.ThumbUp,
                            contentDescription = preference.rawValue,
                            tint = if (preference == Preference.less) Brand.caution else tint,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                Text(
                    text = targetText,
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = Brand.secondary,
                )
                if (progressNote != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NorthEast,
                            contentDescription = null,
                            tint = Brand.success,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = progressNote,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = Brand.success,
                        )
                    }
                }
            }
        }
    }

    val trailingControls: @Composable () -> Unit = {
        if (rating) {
            RatingControls(
                exercise = exercise,
                current = preference,
                onChange = { value ->
                    store.setPreference(value, exercise, keepOrder = true)
                },
            )
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!editingPlan) {
                    TextButton(onClick = onSwap, modifier = Modifier.testTag("today.swap.${exercise.rawValue}")) {
                        Text("Swap", color = Brand.accent)
                    }
                }
                if (editingPlan && store.exercises.size > 1) {
                    val group = store.draftGroup(exercise)
                    val paired = group.size == 2
                    if (group.firstOrNull() == store.exercises.firstOrNull()) {
                        Text(
                            text = if (paired) "First pair" else "First",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = Brand.secondary,
                            modifier = Modifier.padding(horizontal = 9.dp),
                        )
                    } else {
                        val chipShape = PlateShape(7.dp)
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(chipShape)
                                .background(Brand.raised, chipShape)
                                .testTag("today.makeFirst.${exercise.rawValue}")
                                .semantics(mergeDescendants = true) {
                                    contentDescription = if (paired) {
                                        "Move ${group.joinToString(" and ") { it.title }} to the top together"
                                    } else {
                                        "Make ${exercise.title} first"
                                    }
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button, onClick = onMakeFirst)
                                .padding(horizontal = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (paired) Icons.Rounded.Link else Icons.Rounded.VerticalAlignTop,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = if (paired) "Pair to top" else "Make first",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.accent,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("today.hold.${exercise.rawValue}")
                        .semantics {
                            contentDescription = (if (held) "Release " else "Hold ") + exercise.title
                            role = Role.Button
                        }
                        .clickable(role = Role.Button, onClick = onToggleHold),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (held) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
                        contentDescription = null,
                        tint = if (held) Brand.accent else Brand.secondary,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer(rotationZ = pinRotation),
                    )
                }
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isSpotlighted) {
                    Modifier
                        .background(Brand.raised.copy(alpha = 0.45f), PlateShape(6.dp))
                        .padding(horizontal = 4.dp)
                } else {
                    Modifier
                },
            )
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSpotlighted) {
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(width = 3.dp, height = 40.dp)
                    .background(tint, PlateShape(1.dp)),
            )
        }
        if (largeType) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                mainContent(Modifier.fillMaxWidth())
                trailingControls()
            }
        } else {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                mainContent(Modifier.weight(1f))
                trailingControls()
            }
        }
    }
}

@Composable
private fun rowTargetText(
    exercise: Exercise,
    plan: PlannedLift?,
    gym: Gym,
): String {
    val store = LocalWorkoutStore.current
    if (plan != null && exercise.heavy) {
        val first = plan.sets.firstOrNull()
        val top = plan.sets.filterNot { it.isWarmup }.maxOfOrNull { it.load }
        if (first != null && first.isWarmup && top != null &&
            store.log.loadingScheme(exercise) == exercise.defaultScheme
        ) {
            if (first.load == top) {
                return "${top.loadLabel} ${gym.unit.rawValue} · ${plan.workingSets} work set${if (plan.workingSets == 1) "" else "s"}"
            }
            return "First ${first.description(exercise, gym.unit)} · Up to ${top.loadLabel} ${gym.unit.rawValue}"
        }
    }
    return exerciseSubtitle(exercise, plan, gym)
}

@Composable
private fun exerciseSubtitle(
    lift: Exercise,
    plan: PlannedLift?,
    gym: Gym,
): String {
    val store = LocalWorkoutStore.current
    val unit = gym.unit.rawValue + if (lift.perHand) " each" else ""
    val muscleLabel = lift.muscle.rawValue
    val scheme = store.log.loadingScheme(lift)
    val schemeSuffix = if (scheme != lift.defaultScheme) " · ${scheme.label}" else ""

    fun isStandardHeavy(working: List<SetTarget>): Boolean {
        if (!lift.heavy || working.map { it.reps } != listOf(5, 4, 3)) return false
        val top = working.lastOrNull()?.load ?: return false
        val standard = runCatching {
            PlannedLift.build(lift, gym, top, false)
        }.getOrNull() ?: return false
        return standard.sets.filterNot { it.isWarmup } == working
    }

    fun setsLabel(working: List<SetTarget>, standardHeavy: Boolean): String {
        val workReps = working.map { it.reps }
        return when {
            standardHeavy -> "3 sets"
            workReps.isNotEmpty() && workReps.all { it == workReps.first() } ->
                "${workReps.size} × ${workReps.first()}"
            workReps.isNotEmpty() ->
                "${workReps.joinToString(", ")} reps"
            lift.heavy -> "3 sets"
            store.split == Split.light -> "2 × 6"
            else -> "3 × 10"
        }
    }

    if (plan != null) {
        val working = plan.sets.filterNot { it.isWarmup }
        val workLoads = working.map { it.load }
        val standardHeavy = isStandardHeavy(working)
        val sets = setsLabel(working, standardHeavy)
        val warmupPrefix = if (!lift.heavy && plan.warmups > 0) {
            "${plan.warmups} warm-up${if (plan.warmups == 1) "" else "s"} · "
        } else {
            ""
        }
        val maxLoad = workLoads.maxOrNull()
        if (maxLoad != null && maxLoad == 0.0) {
            return "$warmupPrefix$muscleLabel · $sets$schemeSuffix"
        }
        if (lift.allowsAddedWeight && maxLoad != null && maxLoad > 0.0) {
            return "$warmupPrefix$sets · ${lift.loadDisplay(maxLoad, gym.unit)}$schemeSuffix"
        }
        val firstLoad = workLoads.firstOrNull()
        if (!standardHeavy && firstLoad != null && workLoads.size > 1 &&
            !workLoads.all { abs(it - firstLoad) < 1e-6 }
        ) {
            val seq = workLoads.joinToString(", ") { it.loadLabel }
            return "$warmupPrefix$sets · $seq $unit$schemeSuffix"
        }
        val weight = workLoads.lastOrNull() ?: plan.sets.lastOrNull()?.load
            ?: return "$warmupPrefix$sets · Choose weight$schemeSuffix"
        if (weight == 0.0) return "$warmupPrefix$muscleLabel · $sets$schemeSuffix"
        val prefix = if (lift.heavy) "Up to " else ""
        return "$warmupPrefix$sets · $prefix${weight.loadLabel} $unit$schemeSuffix"
    }

    val previewTop = store.suggestions[lift]?.load ?: gym.range(lift)?.minimum ?: 0.0
    val estimated = store.preview(lift, previewTop)
    val estWorking = estimated?.sets?.filterNot { it.isWarmup } ?: emptyList()
    val estWarmupPrefix = if (!lift.heavy && (estimated?.warmups ?: 0) > 0) {
        "${estimated!!.warmups} warm-up${if (estimated.warmups == 1) "" else "s"} · "
    } else {
        ""
    }
    val estStandardHeavy = isStandardHeavy(estWorking)
    val sets = setsLabel(estWorking, estStandardHeavy)
    val weight = store.suggestions[lift]?.load ?: return "$estWarmupPrefix$sets · Choose weight$schemeSuffix"
    if (weight == 0.0) return "$estWarmupPrefix$muscleLabel · $sets$schemeSuffix"
    return "$estWarmupPrefix$sets · Try ${weight.loadLabel} $unit$schemeSuffix"
}
