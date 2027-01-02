package app.hearthfit.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hearthfit.android.ui.health.DayPhase
import app.hearthfit.android.ui.health.EdgeDayMode
import app.hearthfit.android.ui.health.HealthMotion
import app.hearthfit.android.ui.health.HealthV5UiState
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.DialogPrivacyHost
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tint
import app.hearthfit.android.ui.today.WeightSetupView
import app.hearthfit.core.SessionReplay
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.WeekActivity
import app.hearthfit.core.WorkoutStore
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private val ButtonSize = 56.dp
private val ButtonMargin = 16.dp
internal val StartWorkoutClearance = ButtonSize + ButtonMargin * 2

internal fun HealthV5UiState.hasPlannedWorkout(store: WorkoutStore): Boolean {
    // A strength draft also exists behind a rest day or a watch-only cardio plan.
    if (store.activeDayPlanOverride != null || store.exercises.isEmpty()) return false
    if (edgeDayMode == EdgeDayMode.RestDay || missedWorkoutMovedToTomorrow) return false
    if (edgeDayMode == EdgeDayMode.TwoWorkouts ||
        dayPhase == DayPhase.Evening && canonicalWorkouts.isNotEmpty()
    ) return false
    return store.hasCustomizedDraft || store.log.history.none {
        it.finishedAt?.atZone(ZoneId.systemDefault())?.toLocalDate() == scoreDate
    }
}

private enum class StartStep { Planned, Quick, Weights }

@Composable
internal fun StartWorkoutEntry(
    healthUi: HealthV5UiState,
    modifier: Modifier,
    onStarted: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val gym = store.log.gym ?: return
    var step by remember(store, gym) { mutableStateOf<StartStep?>(null) }
    val current = step
    if (current == null) {
        // Dialogs and modal sheets own focus in separate windows.
        if (LocalWindowInfo.current.isWindowFocused && !WindowInsets.isImeVisible) {
            StartButton(modifier) {
                if (store.log.active == null) {
                    step = if (healthUi.hasPlannedWorkout(store)) StartStep.Planned else StartStep.Quick
                }
            }
        }
        return
    }

    DisposableEffect(store) {
        store.beginDraftSheet()
        onDispose { store.endDraftSheet() }
    }

    fun confirm(prepare: () -> Boolean = { true }) {
        if (store.log.active != null || step != current || !prepare()) return
        if (store.needsWeights) {
            step = StartStep.Weights
            return
        }
        store.start()
        if (store.log.active != null) {
            step = null
            onStarted()
        }
    }

    when (current) {
        StartStep.Weights -> WeightSetupView(gym, onDismiss = { step = StartStep.Planned })
        StartStep.Planned, StartStep.Quick -> StartSheet(
            title = if (current == StartStep.Planned) "Start workout" else "Quick start",
            onDismiss = { step = null },
        ) {
            if (current == StartStep.Planned) {
                PlannedWorkout(store, onStart = { confirm() }, onChoose = { step = StartStep.Quick })
            } else {
                QuickStart(
                    store = store,
                    today = healthUi.scoreDate,
                    onRecommended = {
                        confirm {
                            store.resumeRotation()
                            store.exercises.isNotEmpty()
                        }
                    },
                    onRepeat = { confirm { store.replay(it) } },
                    onEmpty = { if (step == current && store.startEmpty()) onStarted() },
                )
            }
        }
    }
}

@Composable
private fun StartButton(modifier: Modifier, onClick: () -> Unit) {
    val reduced = isReduceMotionEnabled()
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(reduced) { progress.animateTo(1f, HealthMotion.transition(reduced, 150)) }
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.padding(ButtonMargin).size(ButtonSize)
            .graphicsLayer {
                alpha = progress.value
                scaleX = 0.9f + progress.value * 0.1f
                scaleY = scaleX
            }
            .semantics { contentDescription = "Start workout" }
            .testTag("startWorkout.fab"),
        shape = CircleShape,
        containerColor = Brand.accent,
        contentColor = Brand.onAccent,
    ) {
        val ink = Brand.onAccent
        Canvas(Modifier.size(24.dp)) {
            val play = Path().apply {
                moveTo(6.dp.toPx(), 4.dp.toPx())
                lineTo(20.dp.toPx(), 12.dp.toPx())
                lineTo(6.dp.toPx(), 20.dp.toPx())
                close()
            }
            drawPath(play, ink, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun StartSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = isReduceMotionEnabled()
    val bars = WindowInsets.systemBars.asPaddingValues()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val progress = remember { Animatable(if (reduced) 1f else 0f) }
        LaunchedEffect(reduced) { progress.animateTo(1f, HealthMotion.transition(reduced)) }
        val density = LocalDensity.current
        var drag by remember { mutableFloatStateOf(0f) }
        fun finishDrag(velocity: Float) {
            if (with(density) { drag > 64.dp.toPx() || velocity > 900.dp.toPx() }) onDismiss()
            else drag = 0f
        }

        // Hand a downward pull to the sheet only after the list reaches its top.
        val pullToDismiss = remember(density, onDismiss) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                    drag += available.y
                    return Offset(0f, available.y)
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (drag == 0f) return Velocity.Zero
                    finishDrag(available.y)
                    return available
                }
            }
        }
        DialogPrivacyHost(fullScreen = true) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = progress.value }
                    .background(Color.Black.copy(alpha = 0.48f))
                    .clickable(interactionSource = null, indication = null, onClickLabel = "Dismiss", onClick = onDismiss),
            )
            Box(Modifier.fillMaxSize().padding(top = bars.calculateTopPadding()), contentAlignment = Alignment.BottomCenter) {
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = Brand.surface,
                    modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                        .semantics { paneTitle = title }
                        .graphicsLayer { translationY = size.height * (1f - progress.value) + drag }
                        .nestedScroll(pullToDismiss)
                        .draggable(
                            state = rememberDraggableState { drag = (drag + it).coerceAtLeast(0f) },
                            orientation = Orientation.Vertical,
                            onDragStopped = { finishDrag(it) },
                        ),
                ) {
                    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = bars.calculateBottomPadding() + 12.dp)) {
                        Box(
                            Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)
                                .size(36.dp, 4.dp).background(Brand.separator, CircleShape),
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { SectionHeading(title) }
                            IconButton(onClick = onDismiss, modifier = Modifier.testTag("startWorkout.close")) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Brand.secondary)
                            }
                        }
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.PlannedWorkout(store: WorkoutStore, onStart: () -> Unit, onChoose: () -> Unit) {
    val activity = WeekActivity.from(store.split)
    val title = store.activeRoutineName ?: store.split.rawValue
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        Text(
            "${activity.glyph} $title",
            modifier = Modifier.background(activity.tint.copy(alpha = 0.12f), CircleShape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.titleMedium,
            color = activity.tint,
        )
        Text(
            "${store.exercises.size} exercises · ${store.minutes} min · ${store.log.gym?.name}",
            color = Brand.secondary,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 10.dp),
        )
        for (exercise in store.exercises) {
            Rule()
            val preview = store.preview(exercise) ?: store.log.gym?.range(exercise)?.let {
                // Show the prescription only. An unconfirmed load still requires review.
                store.preview(exercise, store.suggestions[exercise]?.load ?: it.minimum)
            }
            val sets = preview?.sets.orEmpty().filterNot { it.isWarmup }
            val reps = sets.map { it.reps }.distinct()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(exercise.title, Modifier.weight(1f), color = Brand.text)
                if (sets.isNotEmpty()) {
                    val range = if (reps.size == 1) reps.single().toString() else "${reps.min()}–${reps.max()}"
                    Text("${sets.size} × $range", color = Brand.secondary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    MainActionButton(
        text = if (store.needsWeights) "Review weights" else "Start",
        modifier = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("startWorkout.confirm"),
        enabled = store.exercises.isNotEmpty(),
        onClick = onStart,
    )
    TextButton(onClick = onChoose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("Choose something else", color = Brand.secondary)
    }
}

@Composable
private fun QuickStart(
    store: WorkoutStore,
    today: LocalDate,
    onRecommended: () -> Unit,
    onRepeat: (TrainingSession) -> Unit,
    onEmpty: () -> Unit,
) {
    val gym = store.log.gym ?: return
    val next = store.nextDay
    val activity = WeekActivity.from(next)
    val recent = remember(store.log.history) { store.log.history.sortedByDescending { it.finishedAt }.take(3) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        StartOption(onClick = onRecommended) {
            Column(Modifier.weight(1f)) {
                Text("Recommended", color = Brand.secondary, style = MaterialTheme.typography.bodySmall)
                Text("${activity.glyph} ${next.rawValue}", color = activity.tint, fontWeight = FontWeight.SemiBold)
            }
        }
        if (recent.isNotEmpty()) {
            Text("Repeat", color = Brand.secondary, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 12.dp))
            for (session in recent) {
                val kind = WeekActivity.from(session.plan.split)
                val available = SessionReplay(session, gym, store.log.preferences).exercises.isNotEmpty()
                val date = session.startedAt.atZone(ZoneId.systemDefault()).toLocalDate()
                val age = when (val days = ChronoUnit.DAYS.between(date, today).coerceAtLeast(0)) {
                    0L -> "Today"
                    1L -> "Yesterday"
                    else -> "$days days ago"
                }
                StartOption(enabled = available, onClick = { onRepeat(session) }) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = kind.tint, fontWeight = FontWeight.SemiBold)) {
                                append("${kind.glyph} ${session.plan.split.rawValue}")
                            }
                            append(" · " + if (available) age else "Unavailable at this gym")
                        },
                        color = Brand.secondary,
                    )
                }
            }
        }
        StartOption(onClick = onEmpty) {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = Brand.text)
            Text("Empty workout", Modifier.padding(start = 10.dp), color = Brand.text)
        }
        Text(
            "Record it on your watch or Peloton — it'll merge here",
            color = Brand.secondary,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 12.dp),
        )
    }
}

@Composable
private fun StartOption(
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
    Rule()
}
