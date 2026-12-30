package app.hearthfit.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.FitRowOrColumn
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.platePath
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.Exercise
import app.hearthfit.core.SetTarget
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.formatLoadLabel
import kotlin.math.max
import kotlin.math.min

fun SetTarget.description(unit: WeightUnit): String =
    if (load > 0) {
        "${load.formatLoadLabel()} ${unit.rawValue} × $reps"
    } else {
        "$reps ${if (reps == 1) "rep" else "reps"}"
    }

fun SetTarget.description(exercise: Exercise, unit: WeightUnit): String =
    if (exercise.offersAddedWeight || (exercise.allowsAddedWeight && load > 1e-7)) {
        "${exercise.loadDisplay(load, unit)} × $reps"
    } else {
        description(unit)
    }

/**
 * One plate per set, in lifting order. Bar height is the relative load.
 * Inspecting a plate never advances or edits the workout.
 */
@Composable
fun SetDiagram(
    sets: List<SetTarget>,
    unit: WeightUnit,
    modifier: Modifier = Modifier,
    completed: Int = 0,
    active: Boolean = false,
    tint: Color = Brand.accent,
    exercise: Exercise? = null,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    val reduceMotion = isReduceMotionEnabled()
    var inspected by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(completed, sets) {
        inspected = null
    }

    val warmups = remember(sets) { sets.count { it.isWarmup } }
    val peak = remember(sets) { sets.maxOfOrNull { it.load } ?: 0.0 }
    val cursor = inspected ?: if (active) completed else null

    fun setLabel(index: Int): String {
        val title = if (index < warmups) "Warm-up ${index + 1}" else "Set ${index + 1 - warmups}"
        return when {
            index < completed -> "$title · Logged"
            active && index == completed -> "$title · Current"
            else -> title
        }
    }

    fun setDescription(set: SetTarget): String =
        exercise?.let { set.description(it, unit) } ?: set.description(unit)

    fun loadText(load: Double): String {
        if (exercise?.allowsAddedWeight == true) {
            return if (load == 0.0) "BW" else "+${load.formatLoadLabel()}"
        }
        return load.formatLoadLabel()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (largeType) {
            sets.forEachIndexed { index, set ->
                val textColor = when {
                    cursor == index -> tint
                    index < completed -> Brand.success
                    else -> Brand.text
                }
                val style = MaterialTheme.typography.bodySmall.copy(color = textColor)
                FitRowOrColumn(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 3.dp,
                    leading = { Text(setLabel(index), style = style) },
                    trailing = { Text(setDescription(set), style = style.tabular) },
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val inspectedIndex = inspected
                if (inspectedIndex != null && inspectedIndex in sets.indices) {
                    Text(
                        text = setLabel(inspectedIndex),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = tint,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = setDescription(sets[inspectedIndex]),
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = Brand.text,
                    )
                } else {
                    if (warmups > 0) {
                        LegendKey(
                            text = "$warmups warm-up${if (warmups == 1) "" else "s"}",
                            color = Brand.control,
                        )
                    }
                    if (sets.size > warmups) {
                        LegendKey(
                            text = "${sets.size - warmups} work",
                            color = tint,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IndexLabel(if (peak > 0.0) "${unit.rawValue} × reps" else "reps")
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                if (peak > 0.0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(49.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Rule(modifier = Modifier.alpha(0.55f))
                        Rule(modifier = Modifier.alpha(0.55f))
                        Rule(modifier = Modifier.alpha(0.55f))
                        Rule()
                    }
                }

                val peakReps = remember(sets) { sets.maxOfOrNull { it.reps } ?: 1 }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    sets.forEachIndexed { index, set ->
                        val focus = cursor == index
                        val done = index < completed
                        val barColor = when {
                            done -> Brand.success
                            focus -> Brand.accent
                            set.isWarmup -> Brand.control
                            else -> tint
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp)
                                .testTag("plate.$index")
                                .semantics(mergeDescendants = true) {
                                    contentDescription = setLabel(index)
                                    stateDescription = setDescription(set)
                                    selected = focus
                                    role = Role.Button
                                    onClick(label = "Inspect this set") {
                                        inspected = if (inspected == index) null else index
                                        true
                                    }
                                }
                                .clickable(role = Role.Button) {
                                    inspected = if (inspected == index) null else index
                                },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (peak > 0.0) {
                                    val barHeight = (8.0 + 40.0 * set.load / peak).dp
                                    val fillAlpha = if (focus || (!active && !set.isWarmup)) 1f else 0.25f
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(49.dp),
                                        contentAlignment = Alignment.BottomCenter,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .widthIn(max = 29.dp)
                                                .fillMaxWidth(0.76f)
                                                .height(barHeight),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Canvas(modifier = Modifier.fillMaxSize()) {
                                                val path = platePath(
                                                    left = 0f,
                                                    top = 0f,
                                                    width = size.width,
                                                    height = size.height,
                                                    cutPx = 4.dp.toPx(),
                                                )
                                                drawPath(path = path, color = barColor.copy(alpha = fillAlpha))
                                                drawPath(
                                                    path = path,
                                                    color = barColor,
                                                    style = Stroke(width = 1.dp.toPx()),
                                                )
                                            }
                                            if (done) {
                                                androidx.compose.animation.AnimatedVisibility(
                                                    visible = true,
                                                    enter = if (reduceMotion) fadeIn() else scaleIn() + fadeIn(),
                                                    exit = if (reduceMotion) fadeOut() else scaleOut() + fadeOut(),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = barColor,
                                                        modifier = Modifier.size(11.dp),
                                                    )
                                                }
                                            } else if (focus) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(Brand.onAccent),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = loadText(set.load),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp,
                                        ).tabular,
                                        color = if (focus) Brand.accent else Brand.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Clip,
                                    )
                                } else {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (done) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = Brand.success,
                                                modifier = Modifier.size(11.dp),
                                            )
                                        }
                                        Text(
                                            text = "Set ${index + 1}",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = Brand.text,
                                            maxLines = 1,
                                        )
                                    }
                                    RepMarks(
                                        reps = set.reps,
                                        peak = peakReps,
                                        tint = when {
                                            done -> Brand.success
                                            focus -> Brand.accent
                                            else -> tint
                                        },
                                        filled = done || focus || !active,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }

                                Text(
                                    text = if (peak > 0.0) "×${set.reps}" else setDescription(set),
                                    style = MaterialTheme.typography.labelSmall.tabular,
                                    color = if (focus) Brand.accent else Brand.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Clip,
                                )
                            }

                            if (focus) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .background(Brand.accent, PlateShape(2.dp)),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendKey(
    text: String,
    color: Color,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 8.dp, height = 11.dp)
                .background(color, PlateShape(2.dp)),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Brand.secondary,
        )
    }
}

/**
 * For bodyweight work each notch is a repetition. Long sets share a continuous
 * relative bar so the notches never turn into visual noise.
 */
@Composable
private fun RepMarks(
    reps: Int,
    peak: Int,
    tint: Color,
    filled: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .widthIn(max = 110.dp)
            .fillMaxWidth()
            .height(17.dp)
            .clearAndSetSemantics {},
    ) {
        val notches = peak <= 20
        val slot = size.width / max(1, peak).toFloat()
        val gap = min(3.dp.toPx(), slot * 0.22f)
        val cutPx = 2.dp.toPx()
        val strokePx = 0.7.dp.toPx()
        val top = 0.5.dp.toPx()
        val barHeight = (size.height - 1.dp.toPx()).coerceAtLeast(1f)
        val count = if (notches) reps else 1

        for (index in 0 until count) {
            val width = (if (notches) slot - gap else reps * slot).coerceAtLeast(1f)
            val path = platePath(
                left = index * slot,
                top = top,
                width = width,
                height = barHeight,
                cutPx = cutPx,
            )
            drawPath(path = path, color = tint.copy(alpha = if (filled) 1f else 0.2f))
            if (!filled) {
                drawPath(path = path, color = tint, style = Stroke(width = strokePx))
            }
        }
    }
}

/**
 * A miniature record of completed sets in the journal. Height follows load
 * (or reps for an unweighted lift); gaps mark changes of exercise.
 */
@Composable
fun SessionTrace(
    session: TrainingSession,
    modifier: Modifier = Modifier,
) {
    val colors = Brand.colors
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(24.dp)
            .clearAndSetSemantics {},
    ) {
        val logged = session.completed
        if (logged.isEmpty()) return@Canvas

        val amounts = logged.map { if (it.actual.load > 0.0) it.actual.load else it.actual.reps.toDouble() }
        val high = (amounts.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val gaps = logged.map { it.exercise }.toSet().size - 1
        val step = min(9.dp.toPx(), size.width / max(1, logged.size + gaps).toFloat())
        val minBarHeight = 4.dp.toPx()
        val cutPx = 2.dp.toPx()
        var x = 0f

        logged.forEachIndexed { index, set ->
            if (index > 0 && set.exercise != logged[index - 1].exercise) {
                x += step
            }
            val barHeight = minBarHeight + ((size.height - minBarHeight) * (amounts[index] / high).toFloat())
            val barWidth = max(1f, step * 0.72f)
            val path = platePath(
                left = x,
                top = size.height - barHeight,
                width = barWidth,
                height = barHeight,
                cutPx = cutPx,
            )
            val ink = if (set.actual.isWarmup) {
                colors.control
            } else {
                colors.colorFor(set.exercise.muscle.group)
            }
            drawPath(path = path, color = ink)
            x += step
        }
    }
}
