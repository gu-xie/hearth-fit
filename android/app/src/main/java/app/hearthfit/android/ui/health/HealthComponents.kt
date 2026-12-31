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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.platePath
import java.util.Locale
import kotlin.math.abs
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
        text = text,
        style = HealthType.indexLabel,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * Chronological Day Rail stop with left time spine & node.
 * At high font scales (`fontScale >= 1.5f` / Android 200%), automatically reflows
 * the time header above the content column along a slim left rail so horizontal
 * overflow stays strictly 0dp.
 */
@Composable
internal fun DayRailStop(
    timeLabel: String,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    isMuted: Boolean = false,
    showTopLine: Boolean = true,
    showBottomLine: Boolean = true,
    nodeColor: Color = Color.Unspecified,
    accessibilityLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = rememberHealthColors()
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val resolvedNodeColor = when {
        nodeColor != Color.Unspecified -> nodeColor
        isMuted -> colors.dayRail.nodeMuted
        else -> colors.dayRail.node
    }
    val railColor = colors.dayRail.rail
    val canvasColor = Brand.canvas

    val rootModifier = modifier
        .fillMaxWidth()
        .then(
            if (!accessibilityLabel.isNullOrBlank()) {
                Modifier.semantics { contentDescription = accessibilityLabel }
            } else {
                Modifier
            },
        )

    if (highFontScale) {
        // Single-column reflow for 200% font scale: slim rail gutter on left, time above content.
        Row(
            modifier = rootModifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            verticalAlignment = Alignment.Top,
        ) {
            Canvas(
                modifier = Modifier
                    .width(16.dp)
                    .fillMaxHeight()
                    .clearAndSetSemantics {},
            ) {
                val centerX = size.width / 2f
                val nodeCenterY = 12.dp.toPx()
                val radius = (HealthLayout.dayRailNodeSize / 2).toPx()
                val stroke = HealthLayout.dayRailStrokeWidth.toPx()

                if (showTopLine && nodeCenterY > radius) {
                    drawLine(
                        color = railColor,
                        start = Offset(centerX, 0f),
                        end = Offset(centerX, nodeCenterY - radius),
                        strokeWidth = stroke,
                    )
                }
                if (showBottomLine && size.height > nodeCenterY + radius) {
                    drawLine(
                        color = railColor,
                        start = Offset(centerX, nodeCenterY + radius),
                        end = Offset(centerX, size.height),
                        strokeWidth = stroke,
                    )
                }
                if (isActive) {
                    drawCircle(
                        color = resolvedNodeColor.copy(alpha = 0.22f),
                        radius = radius + 3.dp.toPx(),
                        center = Offset(centerX, nodeCenterY),
                    )
                    drawCircle(
                        color = resolvedNodeColor,
                        radius = radius,
                        center = Offset(centerX, nodeCenterY),
                    )
                } else {
                    drawCircle(
                        color = canvasColor,
                        radius = radius,
                        center = Offset(centerX, nodeCenterY),
                    )
                    drawCircle(
                        color = resolvedNodeColor,
                        radius = radius,
                        center = Offset(centerX, nodeCenterY),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = HealthLayout.space3),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Text(
                    text = timeLabel.replace('\n', ' '),
                    style = HealthType.badgeLabel,
                    color = if (isActive) resolvedNodeColor else Brand.secondary,
                )
                content()
            }
        }
    } else {
        // Default two-column Day Rail: left time + spine, right stop content.
        Row(
            modifier = rootModifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            verticalAlignment = Alignment.Top,
        ) {
            Row(
                modifier = Modifier
                    .width(HealthLayout.dayRailColumnWidth)
                    .fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = timeLabel,
                    style = HealthType.captionTabular.copy(
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (isActive) resolvedNodeColor else Brand.secondary,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = 2.dp),
                )
                Canvas(
                    modifier = Modifier
                        .width(16.dp)
                        .fillMaxHeight()
                        .clearAndSetSemantics {},
                ) {
                    val centerX = size.width / 2f
                    val nodeCenterY = 11.dp.toPx()
                    val radius = (HealthLayout.dayRailNodeSize / 2).toPx()
                    val stroke = HealthLayout.dayRailStrokeWidth.toPx()

                    if (showTopLine && nodeCenterY > radius) {
                        drawLine(
                            color = railColor,
                            start = Offset(centerX, 0f),
                            end = Offset(centerX, nodeCenterY - radius),
                            strokeWidth = stroke,
                        )
                    }
                    if (showBottomLine && size.height > nodeCenterY + radius) {
                        drawLine(
                            color = railColor,
                            start = Offset(centerX, nodeCenterY + radius),
                            end = Offset(centerX, size.height),
                            strokeWidth = stroke,
                        )
                    }
                    if (isActive) {
                        drawCircle(
                            color = resolvedNodeColor.copy(alpha = 0.22f),
                            radius = radius + 3.dp.toPx(),
                            center = Offset(centerX, nodeCenterY),
                        )
                        drawCircle(
                            color = resolvedNodeColor,
                            radius = radius,
                            center = Offset(centerX, nodeCenterY),
                        )
                    } else {
                        drawCircle(
                            color = canvasColor,
                            radius = radius,
                            center = Offset(centerX, nodeCenterY),
                        )
                        drawCircle(
                            color = resolvedNodeColor,
                            radius = radius,
                            center = Offset(centerX, nodeCenterY),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = HealthLayout.space3),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                content()
            }
        }
    }
}

/**
 * Live `NOW` horizontal rule with glowing pill/node on the Day Rail (`7:45 AM`, `8:55 AM`, `9:10 PM`).
 */
@Composable
internal fun NowTimeDivider(
    timeLabel: String,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    nowLabel: String = "NOW",
) {
    val colors = rememberHealthColors()
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val compactTime = remember(timeLabel) {
        timeLabel.replace(" AM", "", ignoreCase = true).replace(" PM", "", ignoreCase = true).trim()
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 28.dp)
            .semantics(mergeDescendants = true) { contentDescription = accessibilityLabel },
        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (highFontScale) {
            Canvas(
                modifier = Modifier
                    .size(16.dp)
                    .clearAndSetSemantics {},
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = colors.dayRail.nowHalo, radius = 8.dp.toPx(), center = center)
                drawCircle(color = colors.dayRail.now, radius = 4.5.dp.toPx(), center = center)
            }
            Text(
                text = "$compactTime $nowLabel",
                style = HealthType.badgeLabel,
                color = colors.dayRail.now,
                maxLines = 2,
            )
        } else {
            Row(
                modifier = Modifier.width(HealthLayout.dayRailColumnWidth),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = compactTime,
                    style = HealthType.badgeLabel,
                    color = colors.dayRail.now,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Canvas(
                    modifier = Modifier
                        .size(16.dp)
                        .clearAndSetSemantics {},
                ) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(color = colors.dayRail.nowHalo, radius = 8.dp.toPx(), center = center)
                    drawCircle(color = colors.dayRail.now, radius = 4.5.dp.toPx(), center = center)
                }
            }
            Text(
                text = nowLabel,
                style = HealthType.badgeLabel,
                color = colors.dayRail.now,
                maxLines = 1,
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.5.dp)
                .background(colors.dayRail.nowLine)
                .clearAndSetSemantics {},
        )
    }
}

/**
 * Color-blind-safe readiness badge pairing shape + text + WCAG 2.1 AA color:
 * `▲ High`, `● Steady`, `▼ Lower`, `○ Building`, `○ No score`.
 */
@Composable
internal fun ColorBlindReadinessBadge(
    band: ReadinessBand,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    val colors = rememberHealthColors()
    val bandColors = colors.readinessColors(band)
    val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }

    Box(
        modifier = modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clip(shape)
            .background(bandColors.surface.compositeOver(Brand.surface), shape)
            .border(HealthLayout.hairline, bandColors.border, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = band.badgeText,
            style = HealthType.badgeLabel,
            color = bandColors.foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Health v5 labeled horizontal readiness gauge (zero circular rings/gauges).
 * Renders `Usual {low}–{high}` ONLY when real baseline bounds are provided,
 * major scale ticks `0`, `50`, `100`, numeric value marker above the cursor,
 * an empty/waiting track when `score == null`, and exact TalkBack semantics.
 */
@Composable
internal fun LabeledReadinessGauge(
    score: Int?,
    band: ReadinessBand,
    usualLow: Int?,
    usualHigh: Int?,
    usualMidpoint: Int?,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    minValue: Int = 0,
    maxValue: Int = 100,
    emptyTrackMessage: String? = null,
) {
    val colors = rememberHealthColors()
    val bandColors = colors.readinessColors(band)
    val reduced = LocalInspectionMode.current || isReduceMotionEnabled()
    val span = (maxValue - minValue).coerceAtLeast(1).toFloat()
    val targetFraction = score?.let { ((it - minValue) / span).coerceIn(0f, 1f) } ?: 0f
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = HealthMotion.transition(reduced, HealthMotion.standard),
        label = "ReadinessGaugeCursor",
    )
    val hasUsualRange = usualLow != null && usualHigh != null
    val lowFrac = usualLow?.let { ((it - minValue) / span).coerceIn(0f, 1f) } ?: 0f
    val highFrac = usualHigh?.let { ((it - minValue) / span).coerceIn(lowFrac, 1f) } ?: 0f
    val midFrac = usualMidpoint?.let { ((it - minValue) / span).coerceIn(0f, 1f) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = accessibilityLabel },
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
    ) {
        if (hasUsualRange || score != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (hasUsualRange) "Usual $usualLow–$usualHigh" else "",
                    style = HealthType.captionTabular,
                    color = Brand.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (score != null) {
                    Text(
                        text = score.toString(),
                        style = HealthType.badgeLabel,
                        color = Brand.text,
                        maxLines = 1,
                    )
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clearAndSetSemantics {},
        ) {
            val horizontalPad = 6.dp.toPx()
            val trackLeft = horizontalPad
            val trackWidth = (size.width - horizontalPad * 2).coerceAtLeast(1f)
            val trackTop = 8.dp.toPx()
            val trackHeight = 14.dp.toPx()
            val trackBottom = trackTop + trackHeight
            val cutPx = 4.dp.toPx()

            val trackPath = platePath(
                left = trackLeft,
                top = trackTop,
                width = trackWidth,
                height = trackHeight,
                cutPx = cutPx,
            )

            drawPath(path = trackPath, color = colors.scale.track)

            if (score != null && animatedFraction > 0f) {
                clipPath(trackPath) {
                    drawRect(
                        color = bandColors.foreground.copy(alpha = 0.17f),
                        topLeft = Offset(trackLeft, trackTop),
                        size = Size(trackWidth * animatedFraction, trackHeight),
                    )
                }
            }

            drawPath(
                path = trackPath,
                color = colors.scale.trackBorder,
                style = Stroke(width = 1.dp.toPx()),
            )

            if (hasUsualRange) {
                val iqrLeft = trackLeft + trackWidth * lowFrac
                val iqrWidth = (trackWidth * (highFrac - lowFrac)).coerceAtLeast(2.dp.toPx())
                val iqrPad = 1.5.dp.toPx()
                drawRect(
                    color = colors.scale.usualRangeFill,
                    topLeft = Offset(iqrLeft, trackTop - iqrPad),
                    size = Size(iqrWidth, trackHeight + iqrPad * 2),
                )
                drawRect(
                    color = colors.scale.usualRangeBorder,
                    topLeft = Offset(iqrLeft, trackTop - iqrPad),
                    size = Size(iqrWidth, trackHeight + iqrPad * 2),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            // Major & minor scale ticks beneath track (0, 50, 100 emphasized)
            val minorStepCount = 10
            val tickTop = trackBottom + 4.dp.toPx()
            val minorHeight = 4.dp.toPx()
            val majorHeight = 7.dp.toPx()
            for (step in 0..minorStepCount) {
                val frac = step.toFloat() / minorStepCount.toFloat()
                val isMajor = step == 0 || step == 5 || step == 10
                val x = trackLeft + trackWidth * frac
                drawLine(
                    color = if (isMajor) colors.scale.tickMajor else colors.scale.tick,
                    start = Offset(x, tickTop),
                    end = Offset(x, tickTop + if (isMajor) majorHeight else minorHeight),
                    strokeWidth = if (isMajor) 1.4.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            if (midFrac != null) {
                val medianX = trackLeft + trackWidth * midFrac
                val dashPx = 2.5.dp.toPx()
                drawLine(
                    color = colors.scale.usualMidpoint,
                    start = Offset(medianX, trackTop - 3.dp.toPx()),
                    end = Offset(medianX, trackBottom + 3.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx), 0f),
                )
            }

            if (score != null) {
                val cursorX = trackLeft + trackWidth * animatedFraction
                drawLine(
                    color = bandColors.foreground.copy(alpha = 0.24f),
                    start = Offset(cursorX, trackTop - 4.dp.toPx()),
                    end = Offset(cursorX, trackBottom + 4.dp.toPx()),
                    strokeWidth = 7.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = bandColors.foreground,
                    start = Offset(cursorX, trackTop - 3.dp.toPx()),
                    end = Offset(cursorX, trackBottom + 3.dp.toPx()),
                    strokeWidth = 2.6.dp.toPx(),
                    cap = StrokeCap.Round,
                )

                val diamondHalfW = 4.5.dp.toPx()
                val diamondTop = trackTop - 7.dp.toPx()
                val diamondMidY = trackTop - 2.dp.toPx()
                val diamondBottom = trackTop + 3.dp.toPx()
                val diamond = Path().apply {
                    moveTo(cursorX, diamondTop)
                    lineTo(cursorX + diamondHalfW, diamondMidY)
                    lineTo(cursorX, diamondBottom)
                    lineTo(cursorX - diamondHalfW, diamondMidY)
                    close()
                }
                drawPath(path = diamond, color = bandColors.foreground)
                drawPath(
                    path = diamond,
                    color = colors.scale.cursorRing,
                    style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Miter),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val midValue = (minValue + maxValue) / 2
            Text(minValue.toString(), style = HealthType.captionTabular, color = Brand.secondary)
            Text(midValue.toString(), style = HealthType.captionTabular, color = Brand.secondary)
            Text(maxValue.toString(), style = HealthType.captionTabular, color = Brand.secondary)
        }

        if (score == null && !emptyTrackMessage.isNullOrBlank()) {
            Text(
                text = emptyTrackMessage,
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

/**
 * First-week 7-block horizontal progress bar (`N of 7 nights`) with optional one-time
 * `Baseline ready` pill when night 7 arrives. Zero fake scores or colored readiness rings.
 */
@Composable
internal fun FirstWeekProgressBar(
    recordedNights: Int,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    totalNights: Int = 7,
    readyBannerText: String? = null,
    captionText: String? = null,
) {
    val colors = rememberHealthColors()
    val safeTotal = totalNights.coerceAtLeast(1)
    val clamped = recordedNights.coerceIn(0, safeTotal)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = accessibilityLabel },
        verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (night in 1..safeTotal) {
                val filled = night <= clamped
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(12.dp)
                        .clearAndSetSemantics {},
                ) {
                    val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    if (filled) {
                        drawRoundRect(
                            color = colors.nightFilled,
                            cornerRadius = corner,
                        )
                    } else {
                        drawRoundRect(
                            color = colors.nightEmpty,
                            cornerRadius = corner,
                        )
                        drawRoundRect(
                            color = colors.nightEmptyBorder,
                            cornerRadius = corner,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    }
                }
            }
        }

        WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
            Text(
                text = "$clamped of $safeTotal nights",
                style = HealthType.captionTabular.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )
            if (!readyBannerText.isNullOrBlank()) {
                HealthStatusPill(
                    text = readyBannerText,
                    tone = HealthTone.Success,
                )
            }
        }

        if (!captionText.isNullOrBlank()) {
            Text(
                text = captionText,
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

/**
 * Highlighted purple-tinted bedtime token pill (`11:02 pm` or `—`).
 * Maintains >= 48dp accessible touch target when interactive.
 */
@Composable
internal fun BedtimeTokenPill(
    timeText: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    testTag: String? = null,
) {
    val colors = rememberHealthColors()
    val shape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    val fillColor = colors.dayRail.bedtimeTokenBg.compositeOver(Brand.surface)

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
            if (!contentDescription.isNullOrBlank()) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        )

    Box(modifier = outerModifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .clip(shape)
                .background(fillColor, shape)
                .border(HealthLayout.hairline, colors.dayRail.bedtimeTokenBorder, shape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = timeText,
                style = HealthType.subTabular.copy(fontWeight = FontWeight.SemiBold),
                color = colors.dayRail.bedtimeTokenFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Compact surface tile for overnight signal inputs and activity load sub-totals.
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
                style = HealthType.indexLabel,
                color = Brand.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
            color = valueColor,
            maxLines = 2,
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
 * Composites translucent [containerColor] over [Brand.surface] so tinted plates stay crisp.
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
            if (!contentDescription.isNullOrBlank()) {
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
 * Raw additive daily activity load bar separating Lifting (blue), Cardio (purple), and Steps (green)
 * with a crisp vertical 7-day average reference marker. Raw linear additive scale (never rescaled to 0–21).
 */
@Composable
internal fun DailyActivityLoadBar(
    liftingLoad: Float,
    cardioLoad: Float,
    stepsLoad: Float,
    modifier: Modifier = Modifier,
    sevenDayAvg: Float? = null,
    scaleMax: Float? = null,
    avgLabel: String? = sevenDayAvg?.let { "7-day avg ${formatOneDecimal(it)}" },
    showLegend: Boolean = true,
    liftingLabel: String? = null,
    cardioLabel: String? = null,
    stepsLabel: String? = null,
) {
    val colors = rememberHealthColors()
    val safeLifting = liftingLoad.coerceAtLeast(0f)
    val safeCardio = cardioLoad.coerceAtLeast(0f)
    val safeSteps = stepsLoad.coerceAtLeast(0f)
    val total = safeLifting + safeCardio + safeSteps
    val computedMax = (scaleMax ?: (maxOf(total, sevenDayAvg ?: 0f, 100f) * 1.15f)).coerceAtLeast(1f)
    val avgFrac = sevenDayAvg?.let { (it / computedMax).coerceIn(0f, 1f) }

    val resolvedLiftingLabel = liftingLabel ?: "Lifting ${formatOneDecimal(safeLifting)}"
    val resolvedCardioLabel = cardioLabel ?: "Cardio ${formatOneDecimal(safeCardio)}"
    val resolvedStepsLabel = stepsLabel ?: "Steps ${formatOneDecimal(safeSteps)}"

    val accessibilityText = buildString {
        append("Daily activity load ${formatOneDecimal(total)}. ")
        append("$resolvedLiftingLabel, $resolvedCardioLabel, $resolvedStepsLabel.")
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        text = avgLabel,
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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

                drawPath(path = barPath, color = colors.dailyActivityLoad.track)

                val gapPx = 2.dp.toPx()
                val segments = listOf(
                    safeLifting to colors.dailyActivityLoad.lifting,
                    safeCardio to colors.dailyActivityLoad.cardio,
                    safeSteps to colors.dailyActivityLoad.steps,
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

                if (avgFrac != null) {
                    val markerX = (avgFrac * size.width).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
                    drawLine(
                        color = colors.scale.cursorRing,
                        start = Offset(markerX, 1.dp.toPx()),
                        end = Offset(markerX, size.height - 1.dp.toPx()),
                        strokeWidth = 4.dp.toPx(),
                        cap = StrokeCap.Square,
                    )
                    drawLine(
                        color = colors.dailyActivityLoad.averageMarker,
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
                LegendChip(color = colors.dailyActivityLoad.lifting, label = resolvedLiftingLabel)
                LegendChip(color = colors.dailyActivityLoad.cardio, label = resolvedCardioLabel)
                LegendChip(color = colors.dailyActivityLoad.steps, label = resolvedStepsLabel)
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
            drawRoundRect(color = colors.dailyActivityLoad.track, cornerRadius = radius)
            if (total > 0) {
                val gapPx = 2.dp.toPx()
                val stages = listOf(
                    safeDeep to colors.sleep.deep,
                    safeCore to colors.sleep.core,
                    safeRem to colors.sleep.rem,
                    safeAwake to colors.sleep.awake,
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
                LegendChip(color = colors.sleep.deep, label = resolvedDeep)
                LegendChip(color = colors.sleep.core, label = resolvedCore)
                LegendChip(color = colors.sleep.rem, label = resolvedRem)
                LegendChip(color = colors.sleep.awake, label = resolvedAwake)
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
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 7D / 30D / 90D trend line chart with shaded 28-day usual-range band,
 * dashed midpoint line, optional goal line, clean axis labels, and dot markers.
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
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val maxAxisLabels = remember(points, highFontScale) {
        when {
            highFontScale -> 3
            points.size > 14 && points.any { it.label.length > 4 } -> 5
            else -> 7
        }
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
                append(", usual midpoint $resolvedMedianLabel")
            }
            if (iqrLow != null && iqrHigh != null) {
                append(", usual range ${formatCompactNumber(iqrLow)} to ${formatCompactNumber(iqrHigh)}")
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
                    style = HealthType.captionTabular,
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
            BoxWithConstraints(
                modifier = Modifier
                    .width(40.dp)
                    .height(chartHeight),
            ) {
                val medianNorm = if (median != null) {
                    1f - ((median - domainMin) / domainSpan).coerceIn(0f, 1f)
                } else {
                    0.5f
                }
                val offsetY = (maxHeight * medianNorm - 8.dp).coerceIn(0.dp, (maxHeight - 17.dp).coerceAtLeast(0.dp))
                Text(
                    text = resolvedMedianLabel,
                    style = HealthType.captionTabular,
                    color = Brand.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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

                    if (hasIqr) {
                        val iqrTopY = yFor(iqrHigh!!)
                        val iqrBottomY = yFor(iqrLow!!)
                        val iqrHeight = (iqrBottomY - iqrTopY).coerceAtLeast(2.dp.toPx())
                        drawRect(
                            color = colors.heart.usualRangeBand,
                            topLeft = Offset(insetX, iqrTopY),
                            size = Size(plotW, iqrHeight),
                        )
                        drawRect(
                            color = colors.heart.usualRangeStroke,
                            topLeft = Offset(insetX, iqrTopY),
                            size = Size(plotW, iqrHeight),
                            style = Stroke(width = 0.8.dp.toPx()),
                        )
                    } else if (!hasData) {
                        drawRoundRect(
                            color = colors.scale.track.copy(alpha = 0.55f),
                            topLeft = Offset(insetX, insetY),
                            size = Size(plotW, plotH),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }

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

                    if (median != null) {
                        val medianY = yFor(median)
                        val medDash = 3.dp.toPx()
                        drawLine(
                            color = colors.scale.usualMidpoint.copy(alpha = 0.65f),
                            start = Offset(insetX, medianY),
                            end = Offset(insetX + plotW, medianY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(medDash, medDash), 0f),
                        )
                    }

                    if (hasData) {
                        val slotOffsets: List<Offset?> = points.mapIndexed { idx, pt ->
                            pt.value?.let { v ->
                                val xFrac = if (points.size == 1) 0.5f else idx.toFloat() / (points.size - 1).toFloat()
                                Offset(insetX + plotW * xFrac, yFor(v.toFloat()))
                            }
                        }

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
                        style = HealthType.caption,
                        color = Brand.secondary,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = HealthLayout.space2),
                    )
                }
            }
        }

        if (xLabels.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 48.dp, end = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                xLabels.forEach { label ->
                    Text(
                        text = label,
                        style = HealthType.captionTabular,
                        color = Brand.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Compact status pill/badge with >= 12sp typography and >= 48dp accessible touch target when clickable.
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
    val shape = if (pillShape) HealthLayout.pill else RoundedCornerShape(HealthLayout.radiusSm)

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
            if (!contentDescription.isNullOrBlank()) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        )

    Box(modifier = outerModifier, contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .clip(shape)
                .background(toneColors.surface.compositeOver(Brand.surface), shape)
                .border(HealthLayout.hairline, toneColors.border, shape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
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
                style = HealthType.badgeLabel,
                color = toneColors.foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Quiet explanation trigger supporting `"Why?"`, `"Why 82?"`, and `"Why no score yet?"`
 * with a >= 48dp accessible touch target and >= 12sp typography.
 */
@Composable
internal fun WhyPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Why?",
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
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = HealthType.badgeLabel,
                    color = if (pressed) Brand.accent else Brand.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Interactive Material 3 / Blue Steel action chip with guaranteed >= 48dp touch height,
 * generous >= 16dp horizontal padding, and clean multi-line reflow at 200% font scale.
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
            .padding(horizontal = HealthLayout.space4, vertical = 10.dp)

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
                maxLines = 2,
                textAlign = TextAlign.Center,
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
                        .semantics { contentDescription = "Close notice" },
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
                .background(toneColors.surface.compositeOver(Brand.surface), shape)
                .border(HealthLayout.hairline, toneColors.border, shape)
                .padding(HealthLayout.space3),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            content = bodyContent,
        )
    }
}

/**
 * Clean segmented option selector for `7D | 30D | 90D`, `SDNN | RMSSD`, etc.
 * Automatically wraps into a multi-row flow at high font scales (`>= 1.5f`) so
 * horizontal overflow stays strictly 0dp.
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
    val highFontScale = LocalDensity.current.fontScale >= HealthLayout.highFontScaleThreshold
    val containerShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }
    val itemShape = remember { RoundedCornerShape(6.dp) }

    @Composable
    fun SegmentItem(option: T, itemModifier: Modifier) {
        val isSelected = option == selected
        val label = labelFor(option)
        Box(
            modifier = itemModifier
                .then(
                    if (testTagPrefix != null) {
                        Modifier.testTag("$testTagPrefix.$label")
                    } else {
                        Modifier
                    },
                )
                .defaultMinSize(minHeight = 44.dp)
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
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (highFontScale) {
        WrapRow(
            modifier = modifier
                .clip(containerShape)
                .background(colors.m3SurfaceContainer, containerShape)
                .border(HealthLayout.hairline, Brand.separator, containerShape)
                .padding(4.dp)
                .selectableGroup(),
            spacing = 4.dp,
            lineSpacing = 4.dp,
        ) {
            options.forEach { option ->
                SegmentItem(option = option, itemModifier = Modifier)
            }
        }
    } else {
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
                SegmentItem(
                    option = option,
                    itemModifier = if (equalWidth) Modifier.weight(1f) else Modifier,
                )
            }
        }
    }
}

/**
 * Collapsed-by-default disclosure row (e.g. "Why this source?") for keeping
 * richness scoring hidden behind plain-language summaries.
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
                style = HealthType.sub.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.secondary,
                maxLines = 2,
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
    return if (abs(value - rounded) < 0.05f) {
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
