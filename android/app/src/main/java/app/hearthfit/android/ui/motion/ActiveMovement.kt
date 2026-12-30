package app.hearthfit.android.ui.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.core.Exercise
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.MovementPlaybackState
import app.hearthfit.core.MovementPlaybackTracker

/**
 * Inline movement guide embedded directly inside Active Workout or Exercise details.
 * Playback, rest, and set logging use independent clocks so pausing a demo never
 * pauses a workout or starts a set.
 */
@Composable
fun ActiveMovement(
    exercise: Exercise,
    covered: Boolean,
    syncedPlayback: MovementPlaybackState?,
    onConsumeSyncedPlayback: () -> Unit,
    modifier: Modifier = Modifier,
    maxStageWidth: Dp = 378.dp,
    compact: Boolean = false,
    expandIdentifier: String = "previewActive",
    onDisappearState: ((MovementPlaybackState) -> Unit)? = null,
    onExpand: (MovementPlaybackState) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reduced = isReduceMotionEnabled()

    val guide = remember(exercise) { MovementLibrary.guide(context, exercise) }
    val clock = guide?.clock ?: MovementGuide.Timing.symmetric
    val stageTint = MovementStagePalette.tint(exercise.muscle.group)
    val traceTint = MovementStagePalette.traceTint(exercise.muscle.group)

    val player = remember { MovementPlayer(context) }
    val tracker = remember { MovementPlaybackTracker() }
    var angle by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(true) }
    var loadedExercise by remember { mutableStateOf<Exercise?>(null) }
    var lastConsumedPlayback by remember { mutableStateOf<MovementPlaybackState?>(null) }

    val active = resumed && !covered

    val currentExercise by rememberUpdatedState(exercise)
    val currentOnDisappear by rememberUpdatedState(onDisappearState)

    fun snapshotPlayback(): MovementPlaybackState = tracker.playbackState(
        exercise = currentExercise,
        seconds = player.seconds,
        angle = angle,
        halfSpeed = player.halfSpeed,
        playerPlaying = player.playing,
        playerFailed = player.failed,
    )

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(player) {
        player.onClipEnded = {
            if (tracker.handleClipEnded()) {
                player.seek(0.0)
            } else {
                player.setPlaying(false)
                player.seek(0.0)
            }
        }
        onDispose {
            if (!player.failed) {
                currentOnDisappear?.invoke(snapshotPlayback())
            }
            player.release()
        }
    }

    // Initial load and exercise switches
    LaunchedEffect(exercise) {
        val isInitialLoad = loadedExercise == null
        loadedExercise = exercise
        val restored = syncedPlayback?.takeIf { it.exercise == exercise && it != lastConsumedPlayback }
        if (isInitialLoad && restored != null) {
            lastConsumedPlayback = restored
            onConsumeSyncedPlayback()
            val nextAngle = if (restored.angle == 1) 1 else 0
            angle = nextAngle
            player.setHalfSpeed(restored.halfSpeed)
            tracker.restore(restored)
            player.setActive(active)
            val restoredPlaying = restored.playing
            when {
                restored.autoPaused -> player.setPlaying(false)
                restoredPlaying != null -> player.setPlaying(restoredPlaying && !reduced)
                else -> player.setPlaying(tracker.shouldAutoPlay && !reduced)
            }
            player.load(guide, angle = nextAngle, atSeconds = restored.seconds)
        } else {
            angle = 0
            if (syncedPlayback != null) {
                lastConsumedPlayback = syncedPlayback
                onConsumeSyncedPlayback()
            }
            tracker.resetForNewExercise()
            player.setActive(active)
            player.setPlaying(tracker.shouldAutoPlay && !reduced)
            player.load(guide, angle = 0, atSeconds = 0.0)
        }
    }

    // Sync returning from full-screen preview onto the same exercise
    LaunchedEffect(syncedPlayback) {
        val updated = syncedPlayback ?: return@LaunchedEffect
        if (loadedExercise != exercise || updated == lastConsumedPlayback) return@LaunchedEffect
        lastConsumedPlayback = updated
        onConsumeSyncedPlayback()
        if (updated.exercise != exercise) return@LaunchedEffect
        val nextAngle = if (updated.angle == 1) 1 else 0
        val needsReload = angle != nextAngle ||
            clock.frame(at = player.seconds) != clock.frame(at = updated.seconds)
        angle = nextAngle
        player.setHalfSpeed(updated.halfSpeed)
        tracker.restore(updated)
        val updatedPlaying = updated.playing
        when {
            updated.autoPaused -> player.setPlaying(false)
            updatedPlaying != null -> player.setPlaying(updatedPlaying)
        }
        if (needsReload) {
            player.load(guide, angle = nextAngle, atSeconds = updated.seconds)
        }
    }

    LaunchedEffect(active) {
        player.setActive(active)
    }

    LaunchedEffect(reduced) {
        if (reduced) {
            tracker.userSetPlaying(false)
            player.setPlaying(false)
        }
    }

    // Vsync-synced position polling while playing so MotionPath & cues track every frame.
    LaunchedEffect(player.advancing, guide) {
        if (!player.advancing) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            player.pollPosition()
        }
    }

    val time = player.currentSeconds
    val position = guide?.position(at = time)
    val progress = (time / clock.duration).toFloat().coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = maxStageWidth)
                    .fillMaxWidth()
                    .stageViewportFrame(),
            ) {
                MovementFilm(
                    exercise = exercise,
                    player = player,
                    angle = angle,
                    showPath = true,
                    timeSeconds = time,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (guide != null && position != null && !player.failed) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clip(CircleShape)
                            .background(MovementStagePalette.darkGlassFill, CircleShape)
                            .border(0.75.dp, MovementStagePalette.darkGlassStroke, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                            .clearAndSetSemantics {},
                    ) {
                        IndexLabel(text = guide.phaseLabel(position), tint = stageTint)
                    }
                }

                StageIconButton(
                    icon = Icons.Rounded.OpenInFull,
                    label = "Expand ${exercise.title}",
                    tag = expandIdentifier,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp),
                    onClick = { onExpand(snapshotPlayback()) },
                )

                if (guide != null && !player.failed) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StageIconButton(
                            icon = if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            label = if (player.playing) "Pause demo" else "Play demo",
                            tag = "inlinePlay",
                            onClick = {
                                val next = !player.playing
                                tracker.userSetPlaying(next)
                                player.setPlaying(next)
                            },
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("inlineSpeed")
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Demo speed"
                                    stateDescription = if (player.halfSpeed) "Half speed" else "Normal speed"
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) { player.changeSpeed() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MovementStagePalette.darkGlassFill, CircleShape)
                                    .border(
                                        width = 0.75.dp,
                                        color = if (player.halfSpeed) {
                                            stageTint.copy(alpha = 0.65f)
                                        } else {
                                            MovementStagePalette.darkGlassStroke
                                        },
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (player.halfSpeed) "½×" else "1×",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (player.halfSpeed) stageTint else Color.White,
                                )
                            }
                        }
                        StageIconButton(
                            icon = Icons.Rounded.Cameraswitch,
                            label = "Change demo angle",
                            tag = "inlineAngle",
                            stateDesc = guide.angles.getOrNull(angle),
                            onClick = {
                                val currentTime = player.seconds
                                angle = 1 - angle
                                player.load(guide, angle = angle, atSeconds = currentTime)
                            },
                        )
                    }
                }

                // Bottom progress bar track
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 5.dp)
                        .height(2.5.dp)
                        .clip(CircleShape)
                        .background(MovementStagePalette.progressTrack, CircleShape)
                        .clearAndSetSemantics {},
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(traceTint, CircleShape),
                    )
                }
            }
        }

        if (guide != null) {
            // Reserve both cue line heights so controls below never shift when phases change.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("inlineGuide.${exercise.rawValue}")
                    .clearAndSetSemantics {
                        contentDescription = guide.cues.joinToString(" ")
                    },
                contentAlignment = Alignment.TopStart,
            ) {
                guide.cues.forEachIndexed { idx, cueText ->
                    Text(
                        text = cueText,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = Brand.text,
                        modifier = Modifier.alpha(if (idx == (position?.cue ?: 0)) 1f else 0f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StageIconButton(
    icon: ImageVector,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    stateDesc: String? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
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
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MovementStagePalette.darkGlassFill, CircleShape)
                .border(0.75.dp, MovementStagePalette.darkGlassStroke, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
