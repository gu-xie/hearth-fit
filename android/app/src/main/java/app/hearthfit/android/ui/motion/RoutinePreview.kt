package app.hearthfit.android.ui.motion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.R
import app.hearthfit.android.ui.GuideRequest
import app.hearthfit.android.ui.theme.ActionBar
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.HearthSignature
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.MovementPlaybackTracker
import app.hearthfit.core.MovementRoutine
import app.hearthfit.core.WorkoutPlan
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * A superset partner's warm-ups may precede the first lift's work sets.
 */
val WorkoutPlan.firstGuidedLift: Exercise?
    get() = orderedSetSlots().firstOrNull()?.let { lifts[it.lift].exercise }

val MovementRoutine.Item.prescription: String
    get() {
        val first = workReps.firstOrNull() ?: return id.equipmentLabel
        return if (workReps.all { it == first }) {
            "${workReps.size} × $first reps"
        } else {
            "${workReps.size} sets · ${workReps.joinToString(", ")} reps"
        }
    }

/**
 * Full-screen interactive Movement Guide & Routine Preview with horizontal filmstrip,
 * timed phase pill & cue text, segmented rep scrubber, Play/Pause, 0.5x/1x speed,
 * camera angle switching, path overlay toggle, live rest countdown banner,
 * Reduce Motion awareness, and optional "Start workout" action bar.
 */
@Composable
fun RoutinePreviewSheet(
    request: GuideRequest,
    onDismiss: () -> Unit,
) {
    val routine = request.routine
    val items = routine.items
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reduced = isReduceMotionEnabled()
    val largeType = LocalDensity.current.fontScale > 1.3f

    val initialIndex = routine.startIndex.coerceIn(0, items.lastIndex)
    val matchingInitial = remember(request) {
        request.initialPlayback?.takeIf { it.exercise == items[initialIndex].id }
    }
    val firstLift = items.first().id
    val multiple = items.size > 1

    val player = remember { MovementPlayer(context) }
    val tracker = remember { MovementPlaybackTracker() }
    var index by remember(routine.id) { mutableIntStateOf(initialIndex) }
    var alternate by remember(routine.id) { mutableStateOf(matchingInitial?.angle == 1) }
    var showPath by remember(routine.id) { mutableStateOf(true) }
    var replay by remember(routine.id) { mutableStateOf(routine.focusOne) }
    var status by remember { mutableStateOf<String?>(null) }
    var reportedClose by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(true) }

    val item = items[index.coerceIn(0, items.lastIndex)]
    val guide = remember(item.id) { MovementLibrary.guide(context, item.id) }
    val clock = guide?.clock ?: MovementGuide.Timing.symmetric
    val angle = if (alternate) 1 else 0
    val itemTint = Brand.color(item.id.muscle.group)
    val stageTint = MovementStagePalette.tint(item.id.muscle.group)

    val currentItem by rememberUpdatedState(item)
    val currentAngle by rememberUpdatedState(angle)
    val currentReplay by rememberUpdatedState(replay)
    val currentIndex by rememberUpdatedState(index)
    val currentOnPlaybackChange by rememberUpdatedState(request.onPlaybackChange)

    fun reportClose() {
        if (reportedClose) return
        reportedClose = true
        val state = tracker.playbackState(
            exercise = currentItem.id,
            seconds = player.seconds,
            angle = currentAngle,
            halfSpeed = player.halfSpeed,
            playerPlaying = player.playing,
            playerFailed = player.failed,
        )
        currentOnPlaybackChange?.invoke(state)
    }

    fun selectLift(destination: Int) {
        status = null
        tracker.resetForNewExercise()
        val wrapped = ((destination % items.size) + items.size) % items.size
        index = wrapped
        val targetGuide = MovementLibrary.guide(context, items[wrapped].id)
        player.load(targetGuide, angle = currentAngle, atSeconds = 0.0)
    }

    fun togglePlayback() {
        if (player.failed) {
            player.load(guide, angle = angle, atSeconds = 0.0)
        }
        if (!player.failed) {
            val next = !player.playing
            tracker.userSetPlaying(next)
            player.setPlaying(next)
        }
    }

    BackHandler {
        reportClose()
        onDismiss()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(player) {
        player.onClipEnded = {
            if (currentReplay) {
                if (tracker.handleClipEnded()) {
                    player.seek(0.0)
                } else {
                    player.setPlaying(false)
                    player.seek(0.0)
                }
            } else {
                tracker.resetForNewExercise()
                selectLift(currentIndex + 1)
            }
        }
        onDispose {
            reportClose()
            player.release()
        }
    }

    // Initial load honoring Reduce Motion (starts paused when Reduce Motion is enabled)
    LaunchedEffect(routine.id) {
        if (matchingInitial != null) {
            tracker.restore(matchingInitial)
            if (matchingInitial.autoPaused) {
                player.setPlaying(false)
            } else {
                player.setPlaying(matchingInitial.playing ?: !reduced)
            }
        } else {
            tracker.restart()
            player.setPlaying(!reduced)
        }
        player.setActive(resumed)
        player.setHalfSpeed(matchingInitial?.halfSpeed == true)
        player.load(guide, angle = angle, atSeconds = matchingInitial?.seconds ?: 0.0)
    }

    LaunchedEffect(resumed) {
        player.setActive(resumed)
    }

    LaunchedEffect(reduced) {
        if (reduced) {
            tracker.userSetPlaying(false)
            player.setPlaying(false)
        }
    }

    LaunchedEffect(player.advancing, guide) {
        if (!player.advancing) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            player.pollPosition()
        }
    }

    LaunchedEffect(status) {
        if (status != null) {
            delay(1000L)
            status = null
        }
    }

    // Live 1-second rest ticker when preview is opened during an active rest countdown
    var restRemaining by remember(routine.restUntil) {
        mutableIntStateOf(computeRemainingSeconds(routine.restUntil))
    }
    LaunchedEffect(routine.restUntil) {
        val end = routine.restUntil ?: return@LaunchedEffect
        while (true) {
            val remaining = computeRemainingSeconds(end)
            restRemaining = remaining
            if (remaining <= 0) break
            delay(1000L)
        }
    }

    val time = player.currentSeconds
    val position = guide?.position(at = time)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .statusBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Header
        Row(
            modifier = Modifier
                .widthIn(max = 960.dp)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (largeType) {
                HearthSignature(scale = 0.8f)
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_hearth_mark),
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(24.dp),
                )
                RoutineHeaderSummary(routine = routine, multiple = multiple)
            }
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .testTag("closePreview")
                    .clickable(role = Role.Button) {
                        reportClose()
                        onDismiss()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Done",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                )
            }
        }

        // Main adaptive content area
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val wide = (maxWidth >= 720.dp || (maxWidth > 600.dp && maxHeight < 440.dp)) && !largeType
            val compact = maxHeight < 645.dp && !largeType

            val filmBlock: @Composable (Modifier) -> Unit = { filmMod ->
                Column(modifier = filmMod) {
                    PreviewStageViewport(
                        item = item,
                        guide = guide,
                        player = player,
                        angle = angle,
                        alternate = alternate,
                        showPath = showPath,
                        timeSeconds = time,
                        stageTint = stageTint,
                        index = index,
                        totalItems = items.size,
                        status = status,
                        onTogglePlayback = ::togglePlayback,
                        onToggleAngle = {
                            if (guide != null) {
                                val currentPos = player.seconds
                                alternate = !alternate
                                val nextAngle = if (alternate) 1 else 0
                                player.load(guide, angle = nextAngle, atSeconds = currentPos)
                                status = "${guide.angles.getOrElse(nextAngle) { "" }} view"
                            }
                        },
                        onTogglePath = {
                            showPath = !showPath
                            status = if (showPath) "Path on" else "Path off"
                        },
                    )
                    SegmentedRepScrubber(
                        clock = clock,
                        timeSeconds = time,
                        tint = itemTint,
                        phaseLabel = if (guide != null && position != null) {
                            guide.phaseLabel(position)
                        } else {
                            "Progress"
                        },
                        onScrub = { seconds, finished -> player.scrub(seconds, finished) },
                    )
                }
            }

            val notesBlock: @Composable () -> Unit = {
                PreviewNotesColumn(
                    routine = routine,
                    item = item,
                    items = items,
                    index = index,
                    guide = guide,
                    position = position,
                    itemTint = itemTint,
                    player = player,
                    multiple = multiple,
                    replay = replay,
                    compact = compact,
                    largeType = largeType,
                    reduced = reduced,
                    restRemaining = restRemaining,
                    onToggleSpeed = {
                        player.changeSpeed()
                        status = if (player.halfSpeed) "Half speed" else "Normal speed"
                    },
                    onPrevious = { selectLift(index - 1) },
                    onTogglePlay = ::togglePlayback,
                    onNext = { selectLift(index + 1) },
                    onToggleRepeat = {
                        replay = !replay
                        tracker.restart()
                        status = if (replay) "Repeat this lift" else "Play all lifts"
                    },
                    onRestartRep = {
                        tracker.restart()
                        player.seek(0.0)
                    },
                    onSelectLift = ::selectLift,
                )
            }

            if (wide) {
                val contentWidth = min(maxWidth.value, 960f)
                val filmWidth = min(contentWidth * 0.48f, max(190f, (maxHeight.value - 48f) * 1.2f)).dp
                Row(
                    modifier = Modifier
                        .widthIn(max = 960.dp)
                        .fillMaxSize()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    filmBlock(Modifier.width(filmWidth))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 6.dp),
                    ) {
                        notesBlock()
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 540.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = if (compact) 4.dp else 8.dp),
                    ) {
                        filmBlock(Modifier.fillMaxWidth())
                        notesBlock()
                    }
                }
            }
        }

        // Optional "Start workout" footer bar
        val startAction = request.onStartWorkout
        if (startAction != null) {
            ActionBar(
                summary = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Start with",
                            style = MaterialTheme.typography.labelSmall,
                            color = Brand.secondary,
                        )
                        Text(
                            text = firstLift.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                            modifier = Modifier.testTag("previewFirstLift"),
                        )
                    }
                },
                action = {
                    MainActionButton(
                        text = "Start workout",
                        onClick = {
                            if (!reportedClose) {
                                player.setPlaying(false)
                                startAction()
                                reportClose()
                                onDismiss()
                            }
                        },
                        modifier = Modifier.testTag("previewStart"),
                    )
                },
            )
        }
    }
}

@Composable
private fun RoutineHeaderSummary(
    routine: MovementRoutine,
    multiple: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = routine.split?.rawValue ?: "Exercise preview",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Brand.text,
        )
        routine.minutes?.let { minutes ->
            val liftWord = if (multiple) "lifts" else "lift"
            Text(
                text = "$minutes min · ${routine.items.size} $liftWord · ${routine.workSets} work sets",
                style = MaterialTheme.typography.labelSmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun PreviewStageViewport(
    item: MovementRoutine.Item,
    guide: MovementGuide?,
    player: MovementPlayer,
    angle: Int,
    alternate: Boolean,
    showPath: Boolean,
    timeSeconds: Double,
    stageTint: Color,
    index: Int,
    totalItems: Int,
    status: String?,
    onTogglePlayback: () -> Unit,
    onToggleAngle: () -> Unit,
    onTogglePath: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .stageViewportFrame(),
    ) {
        MovementFilm(
            exercise = item.id,
            player = player,
            angle = angle,
            showPath = showPath,
            timeSeconds = timeSeconds,
            modifier = Modifier.fillMaxWidth(),
        )

        // Tap anywhere on the stage to play/pause; corner controls layered above take priority.
        Box(
            modifier = Modifier
                .matchParentSize()
                .clearAndSetSemantics {}
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTogglePlayback,
                ),
        )

        if (totalItems > 1) {
            Text(
                text = "Lift ${index + 1} of $totalItems",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold).tabular,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(CircleShape)
                    .background(MovementStagePalette.darkGlassFill, CircleShape)
                    .border(0.75.dp, MovementStagePalette.darkGlassStroke, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .testTag("liftCount"),
            )
        }

        if (status != null) {
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(CircleShape)
                    .background(MovementStagePalette.darkGlassFill, CircleShape)
                    .border(0.75.dp, MovementStagePalette.darkGlassStroke, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }

        if (guide != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PreviewOverlayToggle(
                    icon = Icons.Rounded.Cameraswitch,
                    label = "Change angle",
                    tag = "viewAngle",
                    active = alternate,
                    tint = stageTint,
                    valueDesc = guide.angles.getOrElse(angle) { "Default" },
                    onClick = onToggleAngle,
                )
                Spacer(modifier = Modifier.weight(1f))
                PreviewOverlayToggle(
                    icon = Icons.Rounded.Route,
                    label = "Movement path",
                    tag = "pathToggle",
                    active = showPath,
                    tint = stageTint,
                    valueDesc = if (showPath) "On" else "Off",
                    onClick = onTogglePath,
                )
            }
        }
    }
}

@Composable
private fun PreviewOverlayToggle(
    icon: ImageVector,
    label: String,
    tag: String,
    active: Boolean,
    tint: Color,
    valueDesc: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = valueDesc
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MovementStagePalette.darkGlassFill, CircleShape)
                .border(
                    width = 0.75.dp,
                    color = if (active) tint.copy(alpha = 0.65f) else MovementStagePalette.darkGlassStroke,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) tint else Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SegmentedRepScrubber(
    clock: MovementGuide.Timing,
    timeSeconds: Double,
    tint: Color,
    phaseLabel: String,
    onScrub: (seconds: Double, finished: Boolean) -> Unit,
) {
    val duration = clock.duration
    val percent = ((timeSeconds / duration) * 100.0).toInt().coerceIn(0, 100)
    var trackWidthPx by remember { mutableIntStateOf(1) }
    val currentDuration by rememberUpdatedState(duration)
    val currentOnScrub by rememberUpdatedState(onScrub)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .testTag("previewSeek")
            .semantics(mergeDescendants = true) {
                contentDescription = "Rep progress"
                stateDescription = "$phaseLabel, $percent percent"
            }
            .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
            .pointerInput(clock) {
                detectTapGestures { offset ->
                    val fraction = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                    currentOnScrub(fraction.toDouble() * currentDuration, true)
                }
            }
            .pointerInput(clock) {
                var lastX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        lastX = offset.x
                        val fraction = (lastX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        currentOnScrub(fraction.toDouble() * currentDuration, false)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        lastX = change.position.x
                        val fraction = (lastX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        currentOnScrub(fraction.toDouble() * currentDuration, false)
                    },
                    onDragEnd = {
                        val fraction = (lastX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        currentOnScrub(fraction.toDouble() * currentDuration, true)
                    },
                    onDragCancel = {
                        val fraction = (lastX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        currentOnScrub(fraction.toDouble() * currentDuration, true)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val segmentShape = remember { PlateShape(2.dp) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            var prefixFrames = 0
            clock.frames.forEach { length ->
                val start = prefixFrames.toDouble()
                prefixFrames += length
                val portion = (((timeSeconds * clock.fps.toDouble()) - start) / length.toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .weight(length.toFloat().coerceAtLeast(1f))
                        .height(5.dp)
                        .clip(segmentShape)
                        .background(Brand.raised, segmentShape),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(portion)
                            .fillMaxHeight()
                            .background(tint, segmentShape),
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewNotesColumn(
    routine: MovementRoutine,
    item: MovementRoutine.Item,
    items: List<MovementRoutine.Item>,
    index: Int,
    guide: MovementGuide?,
    position: MovementGuide.Position?,
    itemTint: Color,
    player: MovementPlayer,
    multiple: Boolean,
    replay: Boolean,
    compact: Boolean,
    largeType: Boolean,
    reduced: Boolean,
    restRemaining: Int,
    onToggleSpeed: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleRepeat: () -> Unit,
    onRestartRep: () -> Unit,
    onSelectLift: (Int) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (largeType) {
            PreviewExerciseTitle(item.id.title)
            PreviewTransportBar(
                player = player,
                multiple = multiple,
                replay = replay,
                modifier = Modifier.padding(vertical = 12.dp),
                onToggleSpeed = onToggleSpeed,
                onPrevious = onPrevious,
                onTogglePlay = onTogglePlay,
                onNext = onNext,
                onToggleRepeat = onToggleRepeat,
                onRestartRep = onRestartRep,
            )
            PreviewPrescription(item = item, itemTint = itemTint, largeType = true)
            if (guide != null) {
                guide.phase.indices.forEach { i ->
                    Column(
                        modifier = Modifier
                            .padding(vertical = 10.dp)
                            .semantics(mergeDescendants = true) {},
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = guide.phase[i],
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = itemTint,
                        )
                        Text(
                            text = guide.cues[i],
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        } else {
            PreviewPrescription(item = item, itemTint = itemTint, largeType = false)
            PreviewExerciseTitle(
                title = item.id.title,
                modifier = Modifier.padding(vertical = if (compact) 4.dp else 8.dp),
            )
            if (guide != null && position != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("previewCue")
                        .clearAndSetSemantics {
                            contentDescription = "${guide.phase[0]}. ${guide.cues[0]} ${guide.phase[1]}. ${guide.cues[1]}"
                        },
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = guide.phaseLabel(position),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = itemTint,
                    )
                    Text(
                        text = guide.cues[position.cue],
                        style = MaterialTheme.typography.bodyMedium,
                        color = Brand.secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            PreviewTransportBar(
                player = player,
                multiple = multiple,
                replay = replay,
                modifier = Modifier.padding(vertical = if (compact) 4.dp else 10.dp),
                onToggleSpeed = onToggleSpeed,
                onPrevious = onPrevious,
                onTogglePlay = onTogglePlay,
                onNext = onNext,
                onToggleRepeat = onToggleRepeat,
                onRestartRep = onRestartRep,
            )
        }

        if (multiple) {
            PreviewFilmstrip(
                items = items,
                selectedIndex = index,
                reduced = reduced,
                onSelect = onSelectLift,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        PreviewFooter(
            routine = routine,
            item = item,
            items = items,
            index = index,
            multiple = multiple,
            replay = replay,
            largeType = largeType,
            restRemaining = restRemaining,
            modifier = Modifier.padding(top = if (compact) 8.dp else 12.dp),
        )

        if (largeType) {
            Rule(modifier = Modifier.padding(vertical = 16.dp))
            RoutineHeaderSummary(routine = routine, multiple = multiple)
        }
    }
}

@Composable
private fun PreviewExerciseTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
        ),
        color = Brand.text,
        modifier = modifier
            .testTag("previewTitle")
            .semantics { heading() },
    )
}

@Composable
private fun PreviewPrescription(
    item: MovementRoutine.Item,
    itemTint: Color,
    largeType: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val muscleTag: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 5.dp, height = 13.dp)
                        .background(itemTint, PlateShape(2.dp)),
                )
                IndexLabel(text = item.id.muscle.rawValue, tint = itemTint)
            }
        }
        val setsText: @Composable () -> Unit = {
            Text(
                text = item.prescription,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.secondary,
                modifier = Modifier.testTag("previewSets"),
            )
        }
        if (largeType) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                muscleTag()
                setsText()
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                muscleTag()
                setsText()
            }
        }

        val unit = item.unit
        val targets = item.targets
        if (unit != null && targets != null && targets.isNotEmpty() && targets.any { it.load > 0.0 }) {
            val first = targets.first()
            val top = targets.filterNot { it.isWarmup }.maxOfOrNull { it.load } ?: 0.0
            val startLabel = if (first.isWarmup) "Warm up" else "Start"
            val each = if (item.id.perHand) " each" else ""
            val weight = item.id.loadDisplay(first.load, unit)
            val heaviest = if (top > first.load) " · Top ${item.id.loadDisplay(top, unit)}$each" else ""
            Text(
                text = "$startLabel · $weight$each × ${first.reps}$heaviest",
                style = MaterialTheme.typography.bodySmall.tabular,
                color = Brand.secondary,
                modifier = Modifier.testTag("previewLoad"),
            )
        } else if (unit != null && targets == null) {
            Text(
                text = "Choose a weight before starting.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.caution,
                modifier = Modifier.testTag("previewNeedsWeight"),
            )
        }
    }
}

@Composable
private fun PreviewTransportBar(
    player: MovementPlayer,
    multiple: Boolean,
    replay: Boolean,
    modifier: Modifier = Modifier,
    onToggleSpeed: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleRepeat: () -> Unit,
    onRestartRep: () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .testTag("speedToggle")
                .semantics(mergeDescendants = true) {
                    contentDescription = "Playback speed"
                    stateDescription = if (player.halfSpeed) "Half speed" else "Normal speed"
                    role = Role.Button
                }
                .clickable(role = Role.Button, onClick = onToggleSpeed),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (player.halfSpeed) "0.5×" else "1×",
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold).tabular,
                color = if (player.halfSpeed) Brand.accent else Brand.secondary,
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (multiple) {
            TransportIconButton(
                icon = Icons.Rounded.SkipPrevious,
                label = "Previous lift",
                tag = "previousPreview",
                tint = Brand.text,
                onClick = onPrevious,
            )
            Spacer(modifier = Modifier.weight(1f))
        }

        val playLabel = when {
            player.failed -> "Retry"
            player.playing -> "Pause"
            else -> "Play"
        }
        val playIcon = when {
            player.failed -> Icons.Rounded.Refresh
            player.playing -> Icons.Rounded.Pause
            else -> Icons.Rounded.PlayArrow
        }
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(Brand.accent, CircleShape)
                .testTag("playPreview")
                .semantics(mergeDescendants = true) {
                    contentDescription = playLabel
                    role = Role.Button
                }
                .clickable(role = Role.Button, onClick = onTogglePlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = playIcon,
                contentDescription = null,
                tint = Brand.onAccent,
                modifier = Modifier.size(30.dp),
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (multiple) {
            TransportIconButton(
                icon = Icons.Rounded.SkipNext,
                label = "Next lift",
                tag = "nextPreview",
                tint = Brand.text,
                onClick = onNext,
            )
            Spacer(modifier = Modifier.weight(1f))
            TransportIconButton(
                icon = Icons.Rounded.RepeatOne,
                label = "Repeat this lift",
                tag = "repeatPreview",
                tint = if (replay) Brand.accent else Brand.secondary,
                stateDesc = if (replay) "On" else "Off",
                onClick = onToggleRepeat,
            )
        } else {
            TransportIconButton(
                icon = Icons.Rounded.SkipPrevious,
                label = "Back to start of rep",
                tag = "restartPreview",
                tint = Brand.text,
                onClick = onRestartRep,
            )
        }
    }
}

@Composable
private fun TransportIconButton(
    icon: ImageVector,
    label: String,
    tag: String,
    tint: Color,
    stateDesc: String? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                if (stateDesc != null) stateDescription = stateDesc
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(26.dp),
        )
    }
}

@Composable
private fun PreviewFilmstrip(
    items: List<MovementRoutine.Item>,
    selectedIndex: Int,
    reduced: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(selectedIndex) {
        if (reduced) {
            listState.scrollToItem(selectedIndex)
        } else {
            listState.animateScrollToItem(selectedIndex)
        }
    }

    val thumbShape = remember { RoundedCornerShape(8.dp) }
    val barShape = remember { PlateShape(2.dp) }

    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        itemsIndexed(items, key = { i, item -> "${item.id.rawValue}_$i" }) { i, clip ->
            val isSelected = i == selectedIndex
            val clipTint = Brand.color(clip.id.muscle.group)
            Column(
                modifier = Modifier
                    .width(74.dp)
                    .padding(1.dp)
                    .testTag("demo.${clip.id.rawValue}")
                    .semantics(mergeDescendants = true) {
                        contentDescription = clip.id.title
                        selected = isSelected
                        role = Role.Button
                    }
                    .clickable(role = Role.Button) { onSelect(i) },
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.2f)
                        .shadow(
                            elevation = 2.dp,
                            shape = thumbShape,
                            ambientColor = MovementStagePalette.thumbnailShadow,
                            spotColor = MovementStagePalette.thumbnailShadow,
                        )
                        .clip(thumbShape)
                        .background(MovementStagePalette.studioBackdrop, thumbShape)
                        .border(
                            width = if (isSelected) 2.dp else 0.75.dp,
                            color = if (isSelected) clipTint else Brand.separator.copy(alpha = 0.85f),
                            shape = thumbShape,
                        ),
                ) {
                    MovementThumbnail(
                        exercise = clip.id,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!isSelected) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.10f)),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(clipTint.copy(alpha = if (isSelected) 1f else 0.62f), barShape),
                )
            }
        }
    }
}

@Composable
private fun PreviewFooter(
    routine: MovementRoutine,
    item: MovementRoutine.Item,
    items: List<MovementRoutine.Item>,
    index: Int,
    multiple: Boolean,
    replay: Boolean,
    largeType: Boolean,
    restRemaining: Int,
    modifier: Modifier = Modifier,
) {
    val leading: @Composable () -> Unit = {
        when {
            routine.restUntil != null -> {
                if (restRemaining > 0) {
                    Text(
                        text = "Rest · ${formatClock(restRemaining)} left",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = Brand.accent,
                        modifier = Modifier.testTag("previewRest"),
                    )
                }
            }

            multiple -> {
                val nextTitle = items[(index + 1) % items.size].id.title
                Text(
                    text = if (replay) "Repeating this lift" else "Next · $nextTitle",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            else -> {
                Text(
                    text = "Drag the progress bar to inspect a rep.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }

    val trailing: @Composable () -> Unit = {
        val restSeconds = item.rest
        when {
            routine.restUntil != null -> {
                Text(
                    text = if (replay) "Repeating this lift" else "Playing all lifts",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            restSeconds != null -> {
                Text(
                    text = "${formatClock(restSeconds)} rest",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("previewPlanRest"),
                )
            }
        }
    }

    if (largeType) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            leading()
            trailing()
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading()
            Spacer(modifier = Modifier.weight(1f))
            trailing()
        }
    }
}

private fun computeRemainingSeconds(until: Instant?): Int {
    if (until == null) return 0
    val rawMs = Duration.between(Instant.now(), until).toMillis()
    if (rawMs <= 0L) return 0
    return ceil(rawMs.toDouble() / 1000.0).toInt().coerceAtLeast(0)
}

private fun formatClock(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", safe / 60, safe % 60)
}
