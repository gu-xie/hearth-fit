package app.hearthfit.android.ui.motion

import android.view.LayoutInflater
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.hearthfit.android.R
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.core.Exercise
import app.hearthfit.core.MovementGuide
import app.hearthfit.core.TrainingGroup

/**
 * The composited films and cover PNGs share one studio floor color in both appearances.
 */
object MovementStagePalette {
    val studioBackdrop: Color = Color(0xFFC8CDD3)
    val darkGlassFill: Color = Color(0xFF121C2E).copy(alpha = 0.80f)
    val darkGlassStroke: Color = Color.Black.copy(alpha = 0.15f)
    val progressTrack: Color = Color.White.copy(alpha = 0.50f)
    val thumbnailShadow: Color = Color.Black.copy(alpha = 0.10f)

    fun shadowColor(isDark: Boolean): Color =
        if (isDark) Color.Black.copy(alpha = 0.32f) else Color(0xFF0A121F).copy(alpha = 0.10f)

    /** Luminous accents for labels and icons seated inside dark frosted pills. */
    fun tint(group: TrainingGroup): Color = when (group) {
        TrainingGroup.push -> Color(0xFF69CEFF)
        TrainingGroup.pull -> Color(0xFFBCA6FF)
        TrainingGroup.legs -> Color(0xFFFFB47E)
        TrainingGroup.core -> Color(0xFF72DDB6)
    }

    /** Same high-contrast dark ink on the studio floor and progress track in either appearance. */
    fun traceTint(group: TrainingGroup): Color = when (group) {
        TrainingGroup.push -> Color(0xFF0964BB)
        TrainingGroup.pull -> Color(0xFF6851B7)
        TrainingGroup.legs -> Color(0xFF9E511C)
        TrainingGroup.core -> Color(0xFF0A7156)
    }
}

/**
 * Only the surrounding border and shadow adapt to light/dark theme; the studio
 * interior always matches the composited `#C8CDD3` backdrop.
 */
fun Modifier.stageViewportFrame(cornerRadius: Dp = 16.dp): Modifier = composed {
    val isDark = Brand.isDark
    val separator = Brand.separator
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    this
        .shadow(
            elevation = if (isDark) 6.dp else 4.dp,
            shape = shape,
            ambientColor = MovementStagePalette.shadowColor(isDark),
            spotColor = MovementStagePalette.shadowColor(isDark),
        )
        .clip(shape)
        .background(MovementStagePalette.studioBackdrop, shape)
        .border(
            width = 0.75.dp,
            color = separator.copy(alpha = if (isDark) 0.75f else 0.90f),
            shape = shape,
        )
}

@Composable
fun MovementThumbnail(
    exercise: Exercise,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bitmap = remember(exercise) { MovementLibrary.coverBitmap(context, exercise) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier
                .background(MovementStagePalette.studioBackdrop)
                .clearAndSetSemantics {},
        )
    } else {
        Box(
            modifier = modifier
                .aspectRatio(1.2f)
                .background(MovementStagePalette.studioBackdrop)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.FitnessCenter,
                contentDescription = null,
                tint = Color.Black.copy(alpha = 0.50f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * A separate hit target lets someone inspect an exercise without choosing it.
 */
@Composable
fun WatchExerciseButton(
    exercise: Exercise,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val tag = "watch.${exercise.rawValue}"
    if (compact) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .testTag(tag)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Preview ${exercise.title}"
                    role = Role.Button
                }
                .clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayCircle,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(26.dp),
            )
        }
    } else {
        val shape = remember { RoundedCornerShape(8.dp) }
        Box(
            modifier = Modifier
                .size(width = 52.dp, height = 44.dp)
                .testTag(tag)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Preview ${exercise.title}"
                    role = Role.Button
                }
                .shadow(
                    elevation = 2.dp,
                    shape = shape,
                    ambientColor = MovementStagePalette.thumbnailShadow,
                    spotColor = MovementStagePalette.thumbnailShadow,
                )
                .clip(shape)
                .background(MovementStagePalette.studioBackdrop, shape)
                .border(0.75.dp, Brand.separator.copy(alpha = 0.85f), shape)
                .clickable(role = Role.Button, onClick = onClick),
        ) {
            MovementThumbnail(
                exercise = exercise,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(2.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(MovementStagePalette.darkGlassFill, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

/**
 * Projects the normalized landmark path(s) for the current phase over the 6:5 film:
 * white-haloed dashed full path, solid traced segment, endpoint dots, and a layered
 * current-position cursor.
 */
@Composable
fun MotionPath(
    tracks: List<List<MovementGuide.Point>>,
    position: MovementGuide.Position,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier.clearAndSetSemantics {},
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val dashEffect = PathEffect.dashPathEffect(
            intervals = floatArrayOf(3.dp.toPx(), 5.dp.toPx()),
            phase = 0f,
        )
        val haloAllStroke = Stroke(width = 3.0.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val dashedAllStroke = Stroke(
            width = 1.6.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = dashEffect,
        )
        val haloTraceStroke = Stroke(width = 4.0.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val colorTraceStroke = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

        val endOuterR = 3.4.dp.toPx()
        val endInnerR = 2.2.dp.toPx()
        val cursorShadowR = 6.6.dp.toPx()
        val cursorHaloR = 5.6.dp.toPx()
        val cursorBodyR = 4.2.dp.toPx()
        val cursorCoreR = 1.8.dp.toPx()

        for (track in tracks) {
            // Only draw this stroke. Joining two sides would trace a line across
            // the body at the instant the working limb changes.
            val slice = position.path.mapNotNull { idx -> track.getOrNull(idx) }
            if (slice.isEmpty()) continue

            val points = slice.map { pt ->
                Offset((pt.x * size.width).toFloat(), (pt.y * size.height).toFloat())
            }
            val sample = position.sample.coerceIn(0, points.lastIndex)

            val allPath = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (i in 1 until points.size) {
                    lineTo(points[i].x, points[i].y)
                }
            }
            drawPath(path = allPath, color = Color.White.copy(alpha = 0.78f), style = haloAllStroke)
            drawPath(path = allPath, color = Color.Black.copy(alpha = 0.42f), style = dashedAllStroke)

            val returning = position.cue == 1 && position.path.first > 0
            val traceStart = if (returning) sample else 0
            val traceEnd = if (returning) points.lastIndex else sample
            if (traceStart <= traceEnd) {
                val tracePath = Path().apply {
                    moveTo(points[traceStart].x, points[traceStart].y)
                    for (i in (traceStart + 1)..traceEnd) {
                        lineTo(points[i].x, points[i].y)
                    }
                }
                drawPath(path = tracePath, color = Color.White.copy(alpha = 0.82f), style = haloTraceStroke)
                drawPath(path = tracePath, color = tint, style = colorTraceStroke)
            }

            // Endpoint dots
            for (endpoint in listOf(points.first(), points.last())) {
                drawCircle(color = Color.White.copy(alpha = 0.92f), radius = endOuterR, center = endpoint)
                drawCircle(color = tint, radius = endInnerR, center = endpoint)
            }

            // Layered current-position cursor
            val current = points[sample]
            drawCircle(color = Color.Black.copy(alpha = 0.22f), radius = cursorShadowR, center = current)
            drawCircle(color = Color.White.copy(alpha = 0.95f), radius = cursorHaloR, center = current)
            drawCircle(color = tint, radius = cursorBodyR, center = current)
            drawCircle(color = Color.White, radius = cursorCoreR, center = current)
        }
    }
}

/**
 * Fits the video and its projected landmark path to identical 6:5 (`1.2f`) bounds.
 * Covers the player with the bundled PNG thumbnail on `#C8CDD3` until the first frame
 * is rendered to avoid any black shutter flash.
 */
@OptIn(UnstableApi::class)
@Composable
fun MovementFilm(
    exercise: Exercise,
    player: MovementPlayer,
    angle: Int,
    showPath: Boolean,
    timeSeconds: Double,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val guide = remember(exercise) { MovementLibrary.guide(context, exercise) }
    val traceTint = MovementStagePalette.traceTint(exercise.muscle.group)
    val backdropArgb = remember { MovementStagePalette.studioBackdrop.toArgb() }

    Box(
        modifier = modifier
            .aspectRatio(1.2f)
            .background(MovementStagePalette.studioBackdrop),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .clearAndSetSemantics {},
            factory = { viewContext ->
                (LayoutInflater.from(viewContext).inflate(
                    R.layout.movement_player_view,
                    null,
                    false,
                ) as PlayerView).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(backdropArgb)
                    setBackgroundColor(backdropArgb)
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    this.player = player.exoPlayer
                }
            },
            update = { view ->
                if (view.player !== player.exoPlayer) {
                    view.player = player.exoPlayer
                }
            },
            onRelease = { view ->
                view.player = null
            },
        )

        if (!player.ready) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MovementStagePalette.studioBackdrop),
                contentAlignment = Alignment.Center,
            ) {
                MovementThumbnail(
                    exercise = exercise,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (showPath && player.ready && guide != null) {
            val safeAngle = if (angle in guide.tracks.indices) angle else 0
            MotionPath(
                tracks = guide.tracks[safeAngle],
                position = guide.position(at = timeSeconds),
                tint = traceTint,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (player.failed) {
            Text(
                text = "This demo is unavailable.",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Color.White,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MovementStagePalette.darkGlassFill, CircleShape)
                    .border(0.75.dp, MovementStagePalette.darkGlassStroke, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}
