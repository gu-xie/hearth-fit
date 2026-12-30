package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.WrapRow
import java.util.Locale
import kotlin.math.abs

private const val DEFAULT_WORKOUT_EFFORT = 5

internal fun effortDescriptor(effort: Int): String = when (effort) {
    1 -> "Very light"
    2 -> "Light recovery"
    3 -> "Easy steady"
    4 -> "Controlled"
    5 -> "Moderate (default)"
    6 -> "Moderately hard"
    7 -> "Hard working"
    8 -> "Very hard"
    9 -> "Near max"
    10 -> "All-out max"
    else -> "Moderate (default)"
}

/**
 * Instant (<180ms) local transparency bottom sheet rendered when tapping any `WHY?` pill.
 * Displays real local inputs, baselines, deltas, weights, and source devices from [HealthV2WhyBreakdown].
 */
@Composable
internal fun WhyBottomSheet(
    breakdown: HealthV2WhyBreakdown,
    onDismiss: () -> Unit,
) {
    val colors = rememberHealthColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Brand.surface,
        contentColor = Brand.text,
        scrimColor = colors.scrim,
        shape = RoundedCornerShape(topStart = HealthLayout.radiusXl, topEnd = HealthLayout.radiusXl),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = Brand.separator)
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("health.whySheet")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HealthLayout.space5)
                .padding(bottom = HealthLayout.space5)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space4),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                ) {
                    HealthIndexLabel(
                        text = "WHY? · LOCAL BREAKDOWN",
                        color = Brand.accent,
                    )
                    Text(
                        text = breakdown.title,
                        style = HealthType.metricMd,
                        color = Brand.text,
                    )
                    Text(
                        text = breakdown.subtitle,
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(HealthLayout.minTouchTarget)
                        .clip(CircleShape)
                        .background(Brand.raised, CircleShape)
                        .testTag("health.whySheet.close"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close breakdown",
                        tint = Brand.text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space3),
            ) {
                breakdown.rows.forEachIndexed { index, row ->
                    if (index > 0) {
                        Rule()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = row.label,
                                style = HealthType.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Text(
                                text = row.detail,
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        }
                        Text(
                            text = row.value,
                            style = HealthType.bodyTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.text,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }

            Rule()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = breakdown.footer,
                    style = HealthType.caption,
                    color = Brand.secondary,
                    modifier = Modifier.weight(1f),
                )
                ActionChip(
                    text = "Done",
                    onClick = onDismiss,
                    style = ActionChipStyle.Primary,
                    testTag = "health.whySheet.done",
                )
            }
        }
    }
}

/**
 * Interactive 1–10 Effort Review bottom sheet with live linear load & daily total recalculation.
 * Default effort is 5/10 until explicitly reviewed; persisted through #26's [HealthViewState.review].
 */
@Composable
internal fun EffortReviewBottomSheet(
    workout: UnifiedWorkout,
    currentDailyLoad: Double?,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = rememberHealthColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val workoutKey = remember(workout.ids) { workout.ids.sorted().joinToString("|") }
    var selectedEffort by rememberSaveable(workoutKey, workout.reviewedEffort) {
        mutableIntStateOf(workout.effort)
    }

    val activeMinutes = workout.minutesSource?.activeMinutes
    val currentWorkoutLoad = workout.load
    val previewWorkoutLoad = activeMinutes?.let { it * selectedEffort / 5.0 }
    val delta = if (previewWorkoutLoad != null && currentWorkoutLoad != null) {
        previewWorkoutLoad - currentWorkoutLoad
    } else {
        null
    }
    val previewDailyLoad = if (currentDailyLoad != null && delta != null) {
        currentDailyLoad + delta
    } else {
        null
    }
    val deltaText = when {
        delta == null -> null
        abs(delta) < 0.05 -> "No change"
        delta > 0 -> "+${formatSheetDecimal(delta)} vs current"
        else -> "${formatSheetDecimal(delta)} vs current"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Brand.surface,
        contentColor = Brand.text,
        scrimColor = colors.scrim,
        shape = RoundedCornerShape(topStart = HealthLayout.radiusXl, topEnd = HealthLayout.radiusXl),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = Brand.separator)
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("health.effortSheet")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HealthLayout.space5)
                .padding(bottom = HealthLayout.space5)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(HealthLayout.space4),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(HealthLayout.space3),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(HealthLayout.space1),
                ) {
                    HealthIndexLabel(
                        text = "EFFORT REVIEW · LINEAR STRAIN",
                        color = Brand.accent,
                    )
                    Text(
                        text = workout.title,
                        style = HealthType.metricMd,
                        color = Brand.text,
                    )
                    val subtitle = buildList {
                        activeMinutes?.let { add("${it}m active") }
                        add(workout.primary.source)
                    }.joinToString(" · ")
                    Text(
                        text = subtitle,
                        style = HealthType.caption,
                        color = Brand.secondary,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(HealthLayout.minTouchTarget)
                        .clip(CircleShape)
                        .background(Brand.raised, CircleShape)
                        .testTag("health.effortSheet.close"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close effort review",
                        tint = Brand.text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            val previewShape = remember { RoundedCornerShape(HealthLayout.radiusMd) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(previewShape)
                    .background(Brand.raised, previewShape)
                    .border(HealthLayout.hairline, Brand.separator, previewShape)
                    .padding(HealthLayout.space3),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "$selectedEffort/10 · ${effortDescriptor(selectedEffort)}",
                            style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                            color = Brand.text,
                        )
                        if (activeMinutes != null && previewWorkoutLoad != null) {
                            Text(
                                text = "${activeMinutes}m × $selectedEffort / 5 = +${formatSheetDecimal(previewWorkoutLoad)} load",
                                style = HealthType.captionTabular,
                                color = Brand.secondary,
                            )
                        } else {
                            Text(
                                text = "Active minutes unavailable — effort saved for sync",
                                style = HealthType.caption,
                                color = Brand.secondary,
                            )
                        }
                    }
                    if (deltaText != null && delta != null) {
                        HealthStatusPill(
                            text = deltaText,
                            tone = when {
                                abs(delta) < 0.05 -> HealthTone.Neutral
                                delta > 0 -> HealthTone.Info
                                else -> HealthTone.Success
                            },
                        )
                    }
                }
                if (previewDailyLoad != null) {
                    Rule()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Updated daily linear load",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                        Text(
                            text = "${formatSheetDecimal(previewDailyLoad)} load",
                            style = HealthType.bodyTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                HealthIndexLabel(text = "SELECT PERCEIVED EFFORT (1–10)")
                EffortScaleRow(
                    values = (1..5).toList(),
                    selected = selectedEffort,
                    onSelect = { selectedEffort = it },
                )
                EffortScaleRow(
                    values = (6..10).toList(),
                    selected = selectedEffort,
                    onSelect = { selectedEffort = it },
                )
            }

            WrapRow(
                spacing = HealthLayout.space2,
                lineSpacing = HealthLayout.space2,
            ) {
                ActionChip(
                    text = "Save effort",
                    onClick = { onSave(selectedEffort) },
                    style = ActionChipStyle.Primary,
                    testTag = "health.effort.save",
                )
                ActionChip(
                    text = "Reset to 5/10",
                    onClick = { onSave(DEFAULT_WORKOUT_EFFORT) },
                    style = ActionChipStyle.Secondary,
                    enabled = workout.reviewedEffort != null || selectedEffort != DEFAULT_WORKOUT_EFFORT,
                    testTag = "health.effort.reset",
                )
                ActionChip(
                    text = "Cancel",
                    onClick = onDismiss,
                    style = ActionChipStyle.Outlined,
                    testTag = "health.effort.cancel",
                )
            }

            Text(
                text = "Unreviewed workouts default to 5/10 · Raw linear additive scale · Training estimate · Not medical advice",
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
private fun EffortScaleRow(
    values: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = rememberHealthColors()
    val itemShape = remember { RoundedCornerShape(HealthLayout.radiusSm) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HealthLayout.space2),
    ) {
        values.forEach { value ->
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = HealthLayout.minTouchTarget)
                    .testTag("health.effort.$value")
                    .clip(itemShape)
                    .background(
                        if (isSelected) colors.m3PrimaryContainer else Brand.raised,
                        itemShape,
                    )
                    .border(
                        width = if (isSelected) 1.5.dp else HealthLayout.hairline,
                        color = if (isSelected) Brand.accent else Brand.separator,
                        shape = itemShape,
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelect(value) },
                    )
                    .semantics {
                        contentDescription = "Effort $value out of 10, ${effortDescriptor(value)}"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = value.toString(),
                    style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                    color = if (isSelected) colors.m3OnPrimaryContainer else Brand.text,
                )
            }
        }
    }
}

private fun formatSheetDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)
