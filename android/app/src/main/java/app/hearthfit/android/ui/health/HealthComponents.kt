package app.hearthfit.android.ui.health

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.platePath
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Single data point for [TrendLineChart]. A `null` [value] represents a calendar
 * gap (missing day) and renders as a clean path break rather than a fabricated zero.
 */
@Immutable
internal data class ChartPoint(
    val label: String,
    val value: Double?,
)

/**
 * Visual variant for [ActionChip].
 */
internal enum class ActionChipStyle {
    Primary,
    Caution,
    Tonal,
    Secondary,
    Outlined,
}

@Composable
internal fun HealthIndexLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Brand.secondary,
) {
    Text(
        text = text.uppercase(Locale.US),
        style = HealthType.indexLabel,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Compact surface tile for Readiness factor inputs (HRV / RHR / Sleep) and
 * Strength-Aware Strain sub-totals (Strength / Cardio / Steps).
 */
@Composable
internal fun HealthMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = Brand.text,
    dotColor: Color? = null,
    supporting: String? = null,
    containerColor: Color = Brand.raised,
) {
    val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    Column(
        modifier = modifier
            .clip(shape)
            .background(containerColor, shape)
            .border(HealthLayout.hairline, Brand.separator.copy(alpha = 0.65f), shape)
            .padding(horizontal = HealthLayout.space3, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(dotColor)
                        .clearAndSetSemantics {},
                )
            }
            Text(
                text = label,
                style = HealthType.microLabel,
                color = Brand.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!supporting.isNullOrBlank()) {
            Text(
                text = supporting,
                style = HealthType.captionTabular,
                color = Brand.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Chamfered Blue Steel surface plate with uniform 1dp opposing-corner chamfer border.
 */
@Composable
internal fun ChamferedPlate(
    modifier: Modifier = Modifier,
    cut: Dp = HealthLayout.chamferMd,
    containerColor: Color = Brand.surface,
    borderColor: Color = Color.Unspecified,
    tone: HealthTone? = null,
    borderWidth: Dp = HealthLayout.hairline,
    contentPadding: PaddingValues = PaddingValues(HealthLayout.space4),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(HealthLayout.space2),
    testTag: String? = null,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = rememberHealthColors()
    val resolvedBorder = when {
        borderColor != Color.Unspecified -> borderColor
        tone != null -> colors.toneColors(tone).border
        else -> Brand.separator
    }
    val resolvedContainer = if (containerColor.alpha < 1f) {
        containerColor.compositeOver(Brand.surface)
    } else {
        containerColor
    }
    val outerShape = remember(cut) { PlateShape(cut) }
    val innerCut = remember(cut, borderWidth) {
        (cut - borderWidth * 0.586f).coerceAtLeast(0.dp)
    }
    val innerShape = remember(innerCut) { PlateShape(innerCut) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val outerModifier = modifier
        .fillMaxWidth()
        .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
        .then(if (onClick != null) Modifier.defaultMinSize(minHeight = HealthLayout.minTouchTarget) else Modifier)
        .alpha(if (pressed && onClick != null) 0.90f else 1f)
        .clip(outerShape)
        .background(resolvedBorder, outerShape)
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
            } else {
                Modifier
            },
        )
        .then(
            if (contentDescription != null) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        )
        .padding(borderWidth)

    Box(modifier = outerModifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(innerShape)
                .background(resolvedContainer, innerShape)
                .padding(contentPadding),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}

/**
 * Calibrated horizontal baseline vernier showing scale ticks, 28-day IQR range band,
 * dashed 28-day median tick, and a precision cursor marker with glow and ring.
 * Zero circular gauges or rings.
 */
@Composable
internal fun HorizonVernierBand(
    value: Float?,
    iqrLow: Float,
    iqrHigh: Float,
    median: Float,
    accentColor: Color,
    modifier: Modifier = Modifier,
    minValue: Float = 0f,
    maxValue: Float = 100f,
    showLabels: Boolean = true,
    showQuarterTicks: Boolean = true,
    showIqrBand: Boolean = true,
    iqrLabel: String? = "28D IQR ${iqrLow.roundToInt()}–${iqrHigh.roundToInt()}",
    accessibilityLabel: String? = null,
) {
    val colors = rememberHealthColors()
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    val span = (maxValue - minValue).coerceAtLeast(1f)
    val targetFraction = value?.let { ((it - minValue) / span).coerceIn(0f, 1f) } ?: 0f
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = HealthMotion.transition(reduced, HealthMotion.standard),
        label = "HorizonVernierCursor",
    )
    val iqrLowFrac = ((iqrLow - minValue) / span).coerceIn(0f, 1f)
    val iqrHighFrac = ((iqrHigh - minValue) / span).coerceIn(iqrLowFrac, 1f)
    val medianFrac = ((median - minValue) / span).coerceIn(0f, 1f)
    val iqrMidFrac = (iqrLowFrac + iqrHighFrac) / 2f

    val description = accessibilityLabel ?: buildString {
        if (value != null) {
            append("Readiness ${value.roundToInt()} out of ${maxValue.roundToInt()}. ")
        } else {
            append("Readiness unavailable. ")
        }
        append("28-day range ${iqrLow.roundToInt()} to ${iqrHigh.roundToInt()}, median ${median.roundToInt()}.")
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (showLabels && !iqrLabel.isNullOrBlank()) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp),
            ) {
                val approxLabelWidth = (iqrLabel.length * 6.2f).dp
                val rawX = maxWidth * iqrMidFrac - approxLabelWidth / 2
                val clampedX = rawX.coerceIn(0.dp, (maxWidth - approxLabelWidth).coerceAtLeast(0.dp))
                Text(
                    text = iqrLabel,
                    style = HealthType.microLabel,
                    color = Brand.secondary,
                    maxLines = 1,
                    modifier = Modifier.offset(x = clampedX),
                )
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clearAndSetSemantics {},
        ) {
            val horizontalPad = 6.dp.toPx()
            val trackLeft = horizontalPad
            val trackWidth = (size.width - horizontalPad * 2).coerceAtLeast(1f)
            val trackTop = 9.dp.toPx()
            val trackHeight = 16.dp.toPx()
            val trackBottom = trackTop + trackHeight
            val cutPx = 4.dp.toPx()

            val trackPath = platePath(
                left = trackLeft,
                top = trackTop,
                width = trackWidth,
                height = trackHeight,
                cutPx = cutPx,
            )

            // Chamfered rail background
            drawPath(path = trackPath, color = colors.horizon.track)

            // Subtle progress fill up to cursor inside chamfered track
            if (value != null && animatedFraction > 0f) {
                clipPath(trackPath) {
                    drawRect(
                        color = accentColor.copy(alpha = 0.17f),
                        topLeft = Offset(trackLeft, trackTop),
                        size = Size(trackWidth * animatedFraction, trackHeight),
                    )
                }
            }

            // Track outline
            drawPath(
                path = trackPath,
                color = colors.horizon.trackBorder,
                style = Stroke(width = 1.dp.toPx()),
            )

            // 28-day IQR band (fill + border)
            if (showIqrBand) {
                val iqrLeft = trackLeft + trackWidth * iqrLowFrac
                val iqrWidth = (trackWidth * (iqrHighFrac - iqrLowFrac)).coerceAtLeast(2.dp.toPx())
                val iqrPad = 1.5.dp.toPx()
                drawRect(
                    color = colors.horizon.iqrFill,
                    topLeft = Offset(iqrLeft, trackTop - iqrPad),
                    size = Size(iqrWidth, trackHeight + iqrPad * 2),
                )
                drawRect(
                    color = colors.horizon.iqrBorder,
                    topLeft = Offset(iqrLeft, trackTop - iqrPad),
                    size = Size(iqrWidth, trackHeight + iqrPad * 2),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            // Calibrated minor & major scale ticks beneath track
            val minorStepCount = 20
            val tickTop = trackBottom + 4.dp.toPx()
            val minorHeight = 4.dp.toPx()
            val majorHeight = 7.dp.toPx()
            for (step in 0..minorStepCount) {
                val frac = step.toFloat() / minorStepCount.toFloat()
                val isMajor = if (showQuarterTicks) step % 5 == 0 else step % 10 == 0
                val x = trackLeft + trackWidth * frac
                drawLine(
                    color = if (isMajor) colors.horizon.tickMajor else colors.horizon.tick,
                    start = Offset(x, tickTop),
                    end = Offset(x, tickTop + if (isMajor) majorHeight else minorHeight),
                    strokeWidth = if (isMajor) 1.4.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Dashed 28-day median reference tick
            if (showIqrBand) {
                val medianX = trackLeft + trackWidth * medianFrac
                val dashPx = 2.5.dp.toPx()
                drawLine(
                    color = colors.horizon.median,
                    start = Offset(medianX, trackTop - 3.dp.toPx()),
                    end = Offset(medianX, trackBottom + 3.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx), 0f),
                )
            }

            // Precision cursor marker (glow + vertical needle + diamond cap with ring)
            if (value != null) {
                val cursorX = trackLeft + trackWidth * animatedFraction
                drawLine(
                    color = accentColor.copy(alpha = 0.24f),
                    start = Offset(cursorX, trackTop - 4.dp.toPx()),
                    end = Offset(cursorX, trackBottom + 4.dp.toPx()),
                    strokeWidth = 7.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = accentColor,
                    start = Offset(cursorX, trackTop - 3.dp.toPx()),
                    end = Offset(cursorX, trackBottom + 3.dp.toPx()),
                    strokeWidth = 2.6.dp.toPx(),
                    cap = StrokeCap.Round,
                )

                val diamondHalfW = 4.5.dp.toPx()
                val diamondTop = trackTop - 8.dp.toPx()
                val diamondMidY = trackTop - 3.dp.toPx()
                val diamondBottom = trackTop + 2.dp.toPx()
                val diamond = Path().apply {
                    moveTo(cursorX, diamondTop)
                    lineTo(cursorX + diamondHalfW, diamondMidY)
                    lineTo(cursorX, diamondBottom)
                    lineTo(cursorX - diamondHalfW, diamondMidY)
                    close()
                }
                drawPath(path = diamond, color = accentColor)
                drawPath(
                    path = diamond,
                    color = colors.horizon.cursorRing,
                    style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Miter),
                )
            }
        }

        if (showLabels) {
            val mid = (minValue + maxValue) / 2f
            val q1 = minValue + span * 0.25f
            val q3 = minValue + span * 0.75f
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(minValue.roundToInt().toString(), style = HealthType.microLabel, color = Brand.secondary)
                if (showQuarterTicks) {
                    Text(q1.roundToInt().toString(), style = HealthType.microLabel, color = Brand.secondary)
                }
                Text(mid.roundToInt().toString(), style = HealthType.microLabel, color = Brand.secondary)
                if (showQuarterTicks) {
                    Text(q3.roundToInt().toString(), style = HealthType.microLabel, color = Brand.secondary)
                }
                Text(maxValue.roundToInt().toString(), style = HealthType.microLabel, color = Brand.secondary)
            }
        }
    }
}

/**
 * 7-segment horizontal calibration rail for the `<7d` building-baseline state.
 */
@Composable
internal fun CalibrationRail(
    collectedNights: Int,
    modifier: Modifier = Modifier,
    totalNights: Int = 7,
    showHeader: Boolean = true,
    headerLabel: String? = null,
    dayPrefix: String = "D",
) {
    val colors = rememberHealthColors()
    val safeTotal = totalNights.coerceAtLeast(1)
    val clamped = collectedNights.coerceIn(0, safeTotal)
    val resolvedHeader = headerLabel ?: "BASELINE CALIBRATION RAIL · $clamped/$safeTotal NIGHTS"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Baseline calibration: $clamped of $safeTotal nights collected"
            },
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        if (showHeader) {
            HealthIndexLabel(text = resolvedHeader, color = Brand.secondary)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (index in 1..safeTotal) {
                val filled = index <= clamped
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clearAndSetSemantics {},
                    ) {
                        val corner = CornerRadius(3.5.dp.toPx(), 3.5.dp.toPx())
                        if (filled) {
                            drawRoundRect(
                                color = colors.brand.accent,
                                cornerRadius = corner,
                            )
                        } else {
                            drawRoundRect(
                                color = colors.horizon.track,
                                cornerRadius = corner,
                            )
                            val dash = 3.dp.toPx()
                            drawRoundRect(
                                color = colors.horizon.tick,
                                cornerRadius = corner,
                                style = Stroke(
                                    width = 1.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash), 0f),
                                ),
                            )
                        }
                    }
                    Text(
                        text = "$dayPrefix$index",
                        style = HealthType.microLabel,
                        color = if (filled) Brand.text else Brand.secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Segmented linear strain bar separating Strength (blue), Cardio (purple), and Steps (green)
 * with a crisp vertical 7-day average baseline marker.
 */
@Composable
internal fun StrengthAwareStrainBar(
    strengthLoad: Float,
    cardioLoad: Float,
    stepsLoad: Float,
    modifier: Modifier = Modifier,
    sevenDayAvg: Float? = null,
    scaleMax: Float? = null,
    avgLabel: String? = sevenDayAvg?.let { "7d avg ${formatOneDecimal(it)}" },
    showLegend: Boolean = true,
    strengthLabel: String? = null,
    cardioLabel: String? = null,
    stepsLabel: String? = null,
) {
    val colors = rememberHealthColors()
    val safeStrength = strengthLoad.coerceAtLeast(0f)
    val safeCardio = cardioLoad.coerceAtLeast(0f)
    val safeSteps = stepsLoad.coerceAtLeast(0f)
    val total = safeStrength + safeCardio + safeSteps
    val computedMax = (scaleMax ?: (maxOf(total, sevenDayAvg ?: 0f, 100f) * 1.15f)).coerceAtLeast(1f)
    val avgFrac = sevenDayAvg?.let { (it / computedMax).coerceIn(0f, 1f) }

    val resolvedStrengthLabel = strengthLabel ?: "Strength ${formatOneDecimal(safeStrength)}"
    val resolvedCardioLabel = cardioLabel ?: "Cardio ${formatOneDecimal(safeCardio)}"
    val resolvedStepsLabel = stepsLabel ?: "Steps ${formatOneDecimal(safeSteps)}"

    val accessibilityText = buildString {
        append("Daily load ${formatOneDecimal(total)}. ")
        append("$resolvedStrengthLabel, $resolvedCardioLabel, $resolvedStepsLabel.")
        if (sevenDayAvg != null) {
            append(" 7-day average ${formatOneDecimal(sevenDayAvg)}.")
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = accessibilityText },
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (avgFrac != null && !avgLabel.isNullOrBlank()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(15.dp),
                ) {
                    val approxWidth = (avgLabel.length * 6.2f).dp
                    val rawX = maxWidth * avgFrac - approxWidth / 2
                    val clampedX = rawX.coerceIn(0.dp, (maxWidth - approxWidth).coerceAtLeast(0.dp))
                    Text(
                        text = avgLabel,
                        style = HealthType.microLabel,
                        color = Brand.secondary,
                        maxLines = 1,
                        modifier = Modifier.offset(x = clampedX),
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(20.dp)
                    .clearAndSetSemantics {},
            ) {
                val barTop = 4.dp.toPx()
                val barHeight = 12.dp.toPx()
                val cutPx = HealthLayout.chamferXs.toPx()
                val barPath = platePath(
                    left = 0f,
                    top = barTop,
                    width = size.width,
                    height = barHeight,
                    cutPx = cutPx,
                )

                drawPath(path = barPath, color = colors.strainTrack)

                val gapPx = 2.dp.toPx()
                val segments = listOf(
                    safeStrength to colors.strainStrength,
                    safeCardio to colors.strainCardio,
                    safeSteps to colors.strainSteps,
                ).filter { it.first > 0f }

                clipPath(barPath) {
                    var cursorX = 0f
                    segments.forEachIndexed { idx, (amount, color) ->
                        val widthPx = (amount / computedMax).coerceIn(0f, 1f) * size.width
                        val drawWidth = (widthPx - if (idx < segments.lastIndex) gapPx else 0f).coerceAtLeast(0f)
                        if (drawWidth > 0f) {
                            drawRect(
                                color = color,
                                topLeft = Offset(cursorX, barTop),
                                size = Size(drawWidth, barHeight),
                            )
                        }
                        cursorX += widthPx
                    }
                }

                // Crisp vertical 7-day average baseline marker
                if (avgFrac != null) {
                    val markerX = (avgFrac * size.width).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
                    drawLine(
                        color = colors.horizon.cursorRing,
                        start = Offset(markerX, 1.dp.toPx()),
                        end = Offset(markerX, size.height - 1.dp.toPx()),
                        strokeWidth = 4.dp.toPx(),
                        cap = StrokeCap.Square,
                    )
                    drawLine(
                        color = colors.strainBaseline,
                        start = Offset(markerX, 1.dp.toPx()),
                        end = Offset(markerX, size.height - 1.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Square,
                    )
                }
            }
        }

        if (showLegend) {
            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
                LegendChip(color = colors.strainStrength, label = resolvedStrengthLabel)
                LegendChip(color = colors.strainCardio, label = resolvedCardioLabel)
                LegendChip(color = colors.strainSteps, label = resolvedStepsLabel)
            }
        }
    }
}

/**
 * Proportional horizontal sleep stages bar (Deep / Core / REM / Awake) with legend chips.
 */
@Composable
internal fun SleepStagesBar(
    deepMinutes: Int,
    coreMinutes: Int,
    remMinutes: Int,
    awakeMinutes: Int,
    modifier: Modifier = Modifier,
    showLegend: Boolean = true,
    barHeight: Dp = 10.dp,
    deepLabel: String? = null,
    coreLabel: String? = null,
    remLabel: String? = null,
    awakeLabel: String? = null,
) {
    val colors = rememberHealthColors()
    val safeDeep = deepMinutes.coerceAtLeast(0)
    val safeCore = coreMinutes.coerceAtLeast(0)
    val safeRem = remMinutes.coerceAtLeast(0)
    val safeAwake = awakeMinutes.coerceAtLeast(0)
    val total = safeDeep + safeCore + safeRem + safeAwake

    val resolvedDeep = deepLabel ?: "Deep ${formatDurationMinutes(safeDeep)}"
    val resolvedCore = coreLabel ?: "Core ${formatDurationMinutes(safeCore)}"
    val resolvedRem = remLabel ?: "REM ${formatDurationMinutes(safeRem)}"
    val resolvedAwake = awakeLabel ?: "Awake ${formatDurationMinutes(safeAwake)}"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Sleep stages: $resolvedDeep, $resolvedCore, $resolvedRem, $resolvedAwake"
            },
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .clearAndSetSemantics {},
        ) {
            val radius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            drawRoundRect(color = colors.strainTrack, cornerRadius = radius)
            if (total > 0) {
                val gapPx = 2.dp.toPx()
                val stages = listOf(
                    safeDeep to colors.sleepDeep,
                    safeCore to colors.sleepCore,
                    safeRem to colors.sleepRem,
                    safeAwake to colors.sleepAwake,
                ).filter { it.first > 0 }
                val totalGap = gapPx * (stages.size - 1).coerceAtLeast(0)
                val availableWidth = (size.width - totalGap).coerceAtLeast(0f)
                var x = 0f
                stages.forEachIndexed { idx, (minutes, color) ->
                    val segWidth = (minutes.toFloat() / total.toFloat()) * availableWidth
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, 0f),
                        size = Size(segWidth, size.height),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    )
                    x += segWidth + if (idx < stages.lastIndex) gapPx else 0f
                }
            }
        }

        if (showLegend) {
            WrapRow(spacing = HealthLayout.space3, lineSpacing = HealthLayout.space1) {
                LegendChip(color = colors.sleepDeep, label = resolvedDeep)
                LegendChip(color = colors.sleepCore, label = resolvedCore)
                LegendChip(color = colors.sleepRem, label = resolvedRem)
                LegendChip(color = colors.sleepAwake, label = resolvedAwake)
            }
        }
    }
}

@Composable
private fun LegendChip(
    color: Color,
    label: String,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color)
                .clearAndSetSemantics {},
        )
        Text(
            text = label,
            style = HealthType.captionTabular,
            color = Brand.secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 7d / 30d / 90d Clarity Trend line chart with shaded 28-day IQR reference band,
 * dashed median line, optional goal line, clean axis labels, and dot markers.
 * Null [ChartPoint.value] entries render as clean path breaks (never fabricated zeros).
 */
@Composable
internal fun TrendLineChart(
    points: List<ChartPoint>,
    iqrLow: Float?,
    iqrHigh: Float?,
    median: Float?,
    lineColor: Color,
    modifier: Modifier = Modifier,
    medianLabel: String? = null,
    goalValue: Float? = null,
    goalLabel: String? = null,
    chartHeight: Dp = 112.dp,
    showAllDots: Boolean = true,
    emptyLabel: String = "No data in this window",
    accessibilityLabel: String? = null,
) {
    val colors = rememberHealthColors()
    val nonNullValues = remember(points) { points.mapNotNull { it.value?.toFloat() } }
    val hasData = nonNullValues.isNotEmpty()
    val hasIqr = iqrLow != null && iqrHigh != null
    val allValues = buildList {
        addAll(nonNullValues)
        if (iqrLow != null) add(iqrLow)
        if (iqrHigh != null) add(iqrHigh)
        if (median != null) add(median)
        if (goalValue != null) add(goalValue)
    }
    val rawMin = allValues.minOrNull() ?: 0f
    val rawMax = allValues.maxOrNull() ?: 100f
    val range = (rawMax - rawMin).coerceAtLeast(1f)
    val pad = range * 0.16f
    val domainMin = rawMin - pad
    val domainMax = rawMax + pad
    val domainSpan = (domainMax - domainMin).coerceAtLeast(1f)

    val resolvedMedianLabel = when {
        medianLabel != null -> medianLabel
        median != null -> formatCompactNumber(median)
        else -> "—"
    }
    val maxAxisLabels = remember(points) {
        if (points.size > 14 && points.any { it.label.length > 4 }) 5 else 7
    }
    val xLabels = remember(points, maxAxisLabels) { selectAxisLabels(points, maxLabels = maxAxisLabels) }
    val latestPoint = remember(points) { points.lastOrNull { it.value != null } }
    val description = accessibilityLabel ?: buildString {
        if (!hasData) {
            append("Trend chart with no recorded data in this window.")
        } else {
            append("Trend chart with ${nonNullValues.size} of ${points.size} days recorded")
            if (latestPoint?.value != null) {
                append(", latest ${formatCompactNumber(latestPoint.value.toFloat())} at ${latestPoint.label}")
            }
            if (median != null) {
                append(", 28-day median $resolvedMedianLabel")
            }
            if (iqrLow != null && iqrHigh != null) {
                append(", IQR ${formatCompactNumber(iqrLow)} to ${formatCompactNumber(iqrHigh)}")
            }
            append(".")
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
    ) {
        if (!goalLabel.isNullOrBlank() && goalValue != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = goalLabel,
                    style = HealthType.microLabel,
                    color = Brand.caution,
                    maxLines = 1,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left median reference label aligned vertically with median line
            BoxWithConstraints(
                modifier = Modifier
                    .width(34.dp)
                    .height(chartHeight),
            ) {
                val medianNorm = if (median != null) {
                    1f - ((median - domainMin) / domainSpan).coerceIn(0f, 1f)
                } else {
                    0.5f
                }
                val offsetY = (maxHeight * medianNorm - 7.dp).coerceIn(0.dp, (maxHeight - 14.dp).coerceAtLeast(0.dp))
                Text(
                    text = resolvedMedianLabel,
                    style = HealthType.microLabel,
                    color = Brand.secondary,
                    maxLines = 1,
                    modifier = Modifier.offset(y = offsetY),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(chartHeight),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(chartHeight)
                        .clearAndSetSemantics {},
                ) {
                    val insetX = 6.dp.toPx()
                    val insetY = 8.dp.toPx()
                    val plotW = (size.width - insetX * 2).coerceAtLeast(1f)
                    val plotH = (size.height - insetY * 2).coerceAtLeast(1f)

                    fun yFor(v: Float): Float {
                        val norm = ((v - domainMin) / domainSpan).coerceIn(0f, 1f)
                        return insetY + (1f - norm) * plotH
                    }

                    // Shaded 28-day IQR reference band (or subtle empty plot frame)
                    if (hasIqr) {
                        val iqrTopY = yFor(iqrHigh!!)
                        val iqrBottomY = yFor(iqrLow!!)
                        val iqrHeight = (iqrBottomY - iqrTopY).coerceAtLeast(2.dp.toPx())
                        drawRect(
                            color = colors.baselineBand,
                            topLeft = Offset(insetX, iqrTopY),
                            size = Size(plotW, iqrHeight),
                        )
                        drawRect(
                            color = colors.baselineBandStroke,
                            topLeft = Offset(insetX, iqrTopY),
                            size = Size(plotW, iqrHeight),
                            style = Stroke(width = 0.8.dp.toPx()),
                        )
                    } else if (!hasData) {
                        drawRoundRect(
                            color = colors.horizon.track.copy(alpha = 0.55f),
                            topLeft = Offset(insetX, insetY),
                            size = Size(plotW, plotH),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }

                    // Optional goal reference line (e.g., Sleep 8.0h goal)
                    if (goalValue != null) {
                        val goalY = yFor(goalValue)
                        val dash = 3.dp.toPx()
                        drawLine(
                            color = colors.brand.caution.copy(alpha = 0.85f),
                            start = Offset(insetX, goalY),
                            end = Offset(insetX + plotW, goalY),
                            strokeWidth = 1.2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash), 0f),
                        )
                    }

                    // Dashed 28-day median line
                    if (median != null) {
                        val medianY = yFor(median)
                        val medDash = 3.dp.toPx()
                        drawLine(
                            color = colors.horizon.median.copy(alpha = 0.65f),
                            start = Offset(insetX, medianY),
                            end = Offset(insetX + plotW, medianY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(medDash, medDash), 0f),
                        )
                    }

                    // Gap-aware polylines & dot markers
                    if (hasData) {
                        val slotOffsets: List<Offset?> = points.mapIndexed { idx, pt ->
                            pt.value?.let { v ->
                                val xFrac = if (points.size == 1) 0.5f else idx.toFloat() / (points.size - 1).toFloat()
                                Offset(insetX + plotW * xFrac, yFor(v.toFloat()))
                            }
                        }

                        // Build contiguous non-null runs so null days produce clean breaks
                        val runs = mutableListOf<List<Pair<Int, Offset>>>()
                        var currentRun = mutableListOf<Pair<Int, Offset>>()
                        slotOffsets.forEachIndexed { idx, offset ->
                            if (offset != null) {
                                currentRun.add(idx to offset)
                            } else if (currentRun.isNotEmpty()) {
                                runs.add(currentRun)
                                currentRun = mutableListOf()
                            }
                        }
                        if (currentRun.isNotEmpty()) {
                            runs.add(currentRun)
                        }

                        runs.forEach { run ->
                            if (run.size >= 2) {
                                val linePath = Path().apply {
                                    moveTo(run.first().second.x, run.first().second.y)
                                    for (i in 1 until run.size) {
                                        lineTo(run[i].second.x, run[i].second.y)
                                    }
                                }
                                drawPath(
                                    path = linePath,
                                    color = lineColor,
                                    style = Stroke(
                                        width = 2.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    ),
                                )
                            }
                        }

                        val latestIndex = slotOffsets.indexOfLast { it != null }
                        val drawIntermediateDots = showAllDots && nonNullValues.size <= 16
                        runs.forEach { run ->
                            val isIsolated = run.size == 1
                            run.forEach { (idx, offset) ->
                                if (idx != latestIndex && (drawIntermediateDots || isIsolated)) {
                                    drawCircle(
                                        color = colors.brand.surface,
                                        radius = 3.dp.toPx(),
                                        center = offset,
                                    )
                                    drawCircle(
                                        color = lineColor,
                                        radius = 3.dp.toPx(),
                                        center = offset,
                                        style = Stroke(width = 1.8.dp.toPx()),
                                    )
                                }
                            }
                        }

                        // Highlighted latest non-null point
                        val latest = slotOffsets.getOrNull(latestIndex)
                        if (latest != null) {
                            drawCircle(
                                color = lineColor.copy(alpha = 0.24f),
                                radius = 8.dp.toPx(),
                                center = latest,
                            )
                            drawCircle(
                                color = lineColor,
                                radius = 4.5.dp.toPx(),
                                center = latest,
                            )
                        }
                    }
                }

                if (!hasData && emptyLabel.isNotBlank()) {
                    Text(
                        text = emptyLabel,
                        style = HealthType.microLabel,
                        color = Brand.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (xLabels.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 42.dp, end = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                xLabels.forEach { label ->
                    Text(
                        text = label,
                        style = HealthType.microLabel,
                        color = Brand.secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Compact status pill/badge (`Ready`, `Vault synced`, `Below baseline`, `Pick 1 decision`).
 * When [onClick] is provided, maintains an accessible >=48dp minimum touch target.
 */
@Composable
internal fun HealthStatusPill(
    text: String,
    modifier: Modifier = Modifier,
    tone: HealthTone = HealthTone.Neutral,
    showDot: Boolean = false,
    pillShape: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    testTag: String? = null,
) {
    val colors = rememberHealthColors()
    val toneColors = colors.toneColors(tone)
    val shape = if (pillShape) HealthLayout.pill else RoundedCornerShape(HealthLayout.radiusXs)

    val outerModifier = modifier
        .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
        .then(
            if (onClick != null) {
                Modifier
                    .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onClick)
            } else {
                Modifier
            },
        )
        .then(
            if (contentDescription != null) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        )

    Box(modifier = outerModifier, contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .clip(shape)
                .background(toneColors.surface, shape)
                .border(HealthLayout.hairline, toneColors.border, shape)
                .padding(horizontal = HealthLayout.space2, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(HealthLayout.pill)
                        .background(toneColors.foreground)
                        .clearAndSetSemantics {},
                )
            }
            Text(
                text = text,
                style = HealthType.microLabel,
                color = toneColors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Signature chamfered `WHY?` pill opening local transparent math breakdowns (<180ms).
 * Preserves compact visual geometry inside a >=48dp accessible touch target.
 */
@Composable
internal fun WhyPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "WHY?",
    contentDescription: String = "Explain how this value is calculated",
    testTag: String? = null,
) {
    val outerShape = remember { PlateShape(HealthLayout.chamferXs) }
    val innerShape = remember { PlateShape((HealthLayout.chamferXs - 0.6.dp).coerceAtLeast(0.dp)) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    Box(
        modifier = modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .defaultMinSize(minWidth = HealthLayout.minTouchTarget, minHeight = HealthLayout.minTouchTarget)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .alpha(if (pressed) 0.78f else 1f)
                .clip(outerShape)
                .background(if (pressed) Brand.accent else Brand.separator, outerShape)
                .padding(HealthLayout.hairline),
        ) {
            Box(
                modifier = Modifier
                    .clip(innerShape)
                    .background(Brand.raised, innerShape)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label.uppercase(Locale.US),
                    style = HealthType.microLabel,
                    color = if (pressed) Brand.accent else Brand.secondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Interactive Material 3 / Blue Steel action chip with guaranteed >=48dp touch height.
 */
@Composable
internal fun ActionChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ActionChipStyle = ActionChipStyle.Secondary,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    testTag: String? = null,
) {
    val colors = rememberHealthColors()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val isChamfered = style == ActionChipStyle.Primary ||
        style == ActionChipStyle.Caution ||
        style == ActionChipStyle.Secondary
    val shape = remember(isChamfered) {
        if (isChamfered) PlateShape(HealthLayout.chamferSm) else HealthLayout.pill
    }
    val containerColor = when {
        !enabled -> Brand.raised
        style == ActionChipStyle.Primary -> Brand.accent
        style == ActionChipStyle.Caution -> Brand.caution
        style == ActionChipStyle.Tonal -> colors.m3PrimaryContainer
        style == ActionChipStyle.Secondary -> Brand.raised
        else -> colors.m3SurfaceContainerLow
    }
    val contentColor = when {
        !enabled -> Brand.secondary
        style == ActionChipStyle.Primary -> Brand.onAccent
        style == ActionChipStyle.Caution -> colors.onCaution
        style == ActionChipStyle.Tonal -> colors.m3OnPrimaryContainer
        style == ActionChipStyle.Secondary -> Brand.text
        else -> Brand.accent
    }
    val borderColor = when {
        !enabled -> Brand.separator
        style == ActionChipStyle.Secondary -> Brand.separator
        style == ActionChipStyle.Outlined -> colors.info.border
        else -> Color.Transparent
    }

    Box(
        modifier = modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val visualModifier = Modifier
            .alpha(if (pressed && enabled) 0.80f else 1f)
            .then(
                if (borderColor != Color.Transparent) {
                    if (isChamfered) {
                        Modifier
                            .clip(shape)
                            .background(borderColor, shape)
                            .padding(HealthLayout.hairline)
                    } else {
                        Modifier
                            .clip(shape)
                            .border(HealthLayout.hairline, borderColor, shape)
                    }
                } else {
                    Modifier.clip(shape)
                },
            )
            .background(containerColor, shape)
            .padding(horizontal = 14.dp, vertical = 9.dp)

        Row(
            modifier = visualModifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = text,
                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * Calm, accessible informational / warning / conflict / success banner.
 */
@Composable
internal fun InfoBanner(
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    tone: HealthTone = HealthTone.Info,
    leadingIcon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    chamfered: Boolean = false,
    testTag: String? = null,
) {
    val colors = rememberHealthColors()
    val toneColors = colors.toneColors(tone)
    val isAlert = tone == HealthTone.Caution || tone == HealthTone.Danger

    val bodyContent: @Composable ColumnScope.() -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            verticalAlignment = Alignment.Top,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = toneColors.foreground,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
            ) {
                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                        color = toneColors.foreground,
                    )
                }
                Text(
                    text = message,
                    style = HealthType.caption,
                    color = Brand.text,
                )
            }
            if (onDismiss != null) {
                Box(
                    modifier = Modifier
                        .size(HealthLayout.minTouchTarget)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = "Dismiss banner" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                ActionChip(
                    text = actionLabel,
                    onClick = onAction,
                    style = when (tone) {
                        HealthTone.Caution -> ActionChipStyle.Caution
                        HealthTone.Info -> ActionChipStyle.Tonal
                        else -> ActionChipStyle.Secondary
                    },
                )
            }
        }
    }

    val semanticsModifier = modifier
        .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
        .then(
            if (isAlert) {
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            } else {
                Modifier
            },
        )

    if (chamfered) {
        ChamferedPlate(
            modifier = semanticsModifier,
            cut = HealthLayout.chamferMd,
            containerColor = toneColors.surface,
            borderColor = toneColors.border,
            contentPadding = PaddingValues(HealthLayout.space3),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            content = bodyContent,
        )
    } else {
        val shape = remember { RoundedCornerShape(HealthLayout.radiusMd) }
        Column(
            modifier = semanticsModifier
                .fillMaxWidth()
                .clip(shape)
                .background(toneColors.surface, shape)
                .border(HealthLayout.hairline, toneColors.border, shape)
                .padding(HealthLayout.space3),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            content = bodyContent,
        )
    }
}

/**
 * Clean segmented option selector for `7d | 30d | 90d` trends, `SDNN | RMSSD` HRV methods, etc.
 */
@Composable
internal fun <T> SegmentedOptionRow(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    labelFor: (T) -> String,
    modifier: Modifier = Modifier,
    equalWidth: Boolean = false,
    testTagPrefix: String? = null,
) {
    val colors = rememberHealthColors()
    val containerShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    val itemShape = remember { RoundedCornerShape(6.dp) }

    Row(
        modifier = modifier
            .clip(containerShape)
            .background(colors.m3SurfaceContainer, containerShape)
            .border(HealthLayout.hairline, Brand.separator, containerShape)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val label = labelFor(option)
            Box(
                modifier = Modifier
                    .then(if (equalWidth) Modifier.weight(1f) else Modifier)
                    .then(
                        if (testTagPrefix != null) {
                            Modifier.testTag("$testTagPrefix.$label")
                        } else {
                            Modifier
                        },
                    )
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(itemShape)
                    .background(
                        if (isSelected) colors.m3PrimaryContainer else Color.Transparent,
                        itemShape,
                    )
                    .then(
                        if (isSelected) {
                            Modifier.border(HealthLayout.hairline, colors.info.border, itemShape)
                        } else {
                            Modifier
                        },
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.Tab,
                        onClick = { onSelect(option) },
                    )
                    .padding(horizontal = HealthLayout.space3, vertical = HealthLayout.space2),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = HealthType.subTabular.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (isSelected) colors.m3OnPrimaryContainer else Brand.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Collapsed-by-default disclosure row (e.g. "Why this source?") for keeping
 * deterministic richness scoring hidden behind plain-language summaries.
 */
@Composable
internal fun ExpandableDisclosure(
    title: String = "Why this source?",
    modifier: Modifier = Modifier,
    trailingHint: String? = null,
    initiallyExpanded: Boolean = false,
    containerColor: Color = Brand.canvas,
    testTag: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = HealthMotion.transition(reduced, HealthMotion.micro),
        label = "DisclosureChevron",
    )
    val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clip(shape)
            .background(containerColor, shape)
            .border(HealthLayout.hairline, Brand.separator, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(horizontal = HealthLayout.space3, vertical = HealthLayout.space2),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = HealthType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!trailingHint.isNullOrBlank() && !expanded) {
                    Text(
                        text = trailingHint,
                        style = HealthType.caption,
                        color = Brand.secondary,
                        maxLines = 1,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Brand.secondary,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(chevronRotation),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(
                animationSpec = HealthMotion.transition(reduced, HealthMotion.standard),
            ) + fadeIn(animationSpec = HealthMotion.transition(reduced, HealthMotion.micro)),
            exit = shrinkVertically(
                animationSpec = HealthMotion.transition(reduced, HealthMotion.standard),
            ) + fadeOut(animationSpec = HealthMotion.transition(reduced, HealthMotion.micro)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = HealthLayout.space3,
                        end = HealthLayout.space3,
                        bottom = HealthLayout.space3,
                    ),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
                content = content,
            )
        }
    }
}

private fun formatOneDecimal(value: Float): String =
    String.format(Locale.US, "%.1f", value)

private fun formatCompactNumber(value: Float): String {
    val rounded = value.roundToInt().toFloat()
    return if (kotlin.math.abs(value - rounded) < 0.05f) {
        rounded.toInt().toString()
    } else {
        String.format(Locale.US, "%.1f", value)
    }
}

private fun formatDurationMinutes(minutes: Int): String {
    val safe = minutes.coerceAtLeast(0)
    val h = safe / 60
    val m = safe % 60
    return if (h > 0) "${h}h ${String.format(Locale.US, "%02d", m)}m" else "${m}m"
}

private fun selectAxisLabels(points: List<ChartPoint>, maxLabels: Int): List<String> {
    if (points.isEmpty()) return emptyList()
    if (points.size <= maxLabels) return points.map { it.label }
    val count = maxLabels.coerceAtLeast(2)
    val lastIdx = points.lastIndex
    return List(count) { i ->
        val idx = ((i.toFloat() / (count - 1).toFloat()) * lastIdx).roundToInt().coerceIn(0, lastIdx)
        points[idx].label
    }
}
