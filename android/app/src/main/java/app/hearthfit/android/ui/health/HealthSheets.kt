package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import kotlin.math.roundToInt

private const val DEFAULT_WORKOUT_EFFORT = 5
private const val SHEET_MIN_SLEEP_GOAL = 360
private const val SHEET_MAX_SLEEP_GOAL = 600
private const val SHEET_SLEEP_GOAL_STEP = 30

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
 * Shared Bedtime & Single Global Sleep Goal bottom sheet (used by both Today Day Rail and Health).
 * Displays calculated bedtime, plain-language wake-time basis, and a single global sleep target
 * (6.0h–10.0h in 0.5h steps, default 8.0h — no weekday/weekend split).
 */
@Composable
internal fun BedtimeGoalSheet(
    state: HealthV5UiState,
    onDismiss: () -> Unit,
    onSetSleepGoalMinutes: (Int) -> Unit,
) {
    val colors = rememberHealthColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftGoalMinutes by rememberSaveable(state.core.goalMinutes) {
        mutableIntStateOf(snapGoalToHalfHour(state.core.goalMinutes))
    }

    val previewBedtime = remember(
        state.core.missingPermission,
        state.wakeMinuteOfDay,
        state.travelNotice,
        draftGoalMinutes,
    ) {
        when {
            state.overnight != null -> HealthV5Copy.computeBedtimeLabel(state.overnight.wake, draftGoalMinutes)
            state.core.missingPermission -> null
            state.travelNotice != null -> state.travelNotice.bedtimeLabel(state.wakeMinuteOfDay, draftGoalMinutes)
            else -> HealthV5Copy.computeBedtimeLabel(state.wakeMinuteOfDay, draftGoalMinutes)
        } ?: state.resolvedBedtimeLabel
    }
    val goalHoursLabel = formatHalfHourGoal(draftGoalMinutes)
    val totalSteps = ((SHEET_MAX_SLEEP_GOAL - SHEET_MIN_SLEEP_GOAL) / SHEET_SLEEP_GOAL_STEP) - 1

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
                .testTag("health.bedtimeSheet")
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
                        text = "Bedtime & sleep goal",
                        color = Brand.accent,
                    )
                    Text(
                        text = "Target bedtime",
                        style = HealthType.metricMd,
                        color = Brand.text,
                    )
                    Text(
                        text = state.bedtimeSurfaceSubtitle,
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
                        .testTag("health.bedtimeSheet.close"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close bedtime sheet",
                        tint = Brand.text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Calculated bedtime preview card
            val previewShape = remember { RoundedCornerShape(HealthLayout.radiusMd) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(previewShape)
                    .background(Brand.raised, previewShape)
                    .border(HealthLayout.hairline, Brand.separator, previewShape)
                    .padding(HealthLayout.space4),
                verticalArrangement = Arrangement.spacedBy(HealthLayout.space2),
            ) {
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    Text(
                        text = "Aim for",
                        style = HealthType.sectionHeading,
                        color = Brand.text,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    BedtimeTokenPill(
                        timeText = previewBedtime ?: "–",
                        testTag = "health.bedtimeSheet.time",
                    )
                }
                val wakeDetail = buildString {
                    state.wakeTimeLabel?.takeIf { it.isNotBlank() }?.let {
                        append("Wake time $it · ")
                    }
                    append("Sleep goal $goalHoursLabel")
                }
                Text(
                    text = wakeDetail,
                    style = HealthType.captionTabular,
                    color = Brand.secondary,
                )
            }

            // Single global editable sleep goal (6.0h–10.0h in 0.5h steps)
            Column(
                modifier = Modifier.fillMaxWidth(),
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
                            text = "Sleep goal",
                            style = HealthType.sectionHeading,
                            color = Brand.text,
                        )
                        Text(
                            text = "One target across all days (no weekday or weekend split)",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                    }
                    Text(
                        text = goalHoursLabel,
                        style = HealthType.metricMd,
                        color = Brand.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag("health.bedtimeSheet.goalValue"),
                    )
                }

                Slider(
                    value = draftGoalMinutes.toFloat(),
                    onValueChange = { raw ->
                        val steps = ((raw - SHEET_MIN_SLEEP_GOAL) / SHEET_SLEEP_GOAL_STEP.toFloat()).roundToInt()
                        draftGoalMinutes = (SHEET_MIN_SLEEP_GOAL + steps * SHEET_SLEEP_GOAL_STEP)
                            .coerceIn(SHEET_MIN_SLEEP_GOAL, SHEET_MAX_SLEEP_GOAL)
                    },
                    valueRange = SHEET_MIN_SLEEP_GOAL.toFloat()..SHEET_MAX_SLEEP_GOAL.toFloat(),
                    steps = totalSteps,
                    colors = SliderDefaults.colors(
                        thumbColor = Brand.accent,
                        activeTrackColor = Brand.accent,
                        inactiveTrackColor = colors.scale.track,
                        activeTickColor = Brand.canvas.copy(alpha = 0.35f),
                        inactiveTickColor = colors.scale.tick,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("health.bedtimeSheet.slider"),
                )

                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                    ActionChip(
                        text = "-30 min",
                        onClick = {
                            draftGoalMinutes = (draftGoalMinutes - SHEET_SLEEP_GOAL_STEP)
                                .coerceAtLeast(SHEET_MIN_SLEEP_GOAL)
                        },
                        style = ActionChipStyle.Secondary,
                        enabled = draftGoalMinutes > SHEET_MIN_SLEEP_GOAL,
                        testTag = "health.bedtimeSheet.minus",
                    )
                    ActionChip(
                        text = "+30 min",
                        onClick = {
                            draftGoalMinutes = (draftGoalMinutes + SHEET_SLEEP_GOAL_STEP)
                                .coerceAtMost(SHEET_MAX_SLEEP_GOAL)
                        },
                        style = ActionChipStyle.Secondary,
                        enabled = draftGoalMinutes < SHEET_MAX_SLEEP_GOAL,
                        testTag = "health.bedtimeSheet.plus",
                    )
                    ActionChip(
                        text = "Reset 8.0h",
                        onClick = { draftGoalMinutes = DEFAULT_SLEEP_GOAL },
                        style = ActionChipStyle.Outlined,
                        enabled = draftGoalMinutes != DEFAULT_SLEEP_GOAL,
                        testTag = "health.bedtimeSheet.reset",
                    )
                }
            }

            Rule()

            WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space2) {
                ActionChip(
                    text = "Save",
                    onClick = {
                        onSetSleepGoalMinutes(draftGoalMinutes)
                        onDismiss()
                    },
                    style = ActionChipStyle.Primary,
                    testTag = "health.bedtimeSheet.save",
                )
                ActionChip(
                    text = "Cancel",
                    onClick = onDismiss,
                    style = ActionChipStyle.Outlined,
                    testTag = "health.bedtimeSheet.cancel",
                )
            }

            Text(
                text = HealthV5Copy.TRAINING_DISCLAIMER,
                style = HealthType.caption,
                color = Brand.secondary,
            )
        }
    }
}

/**
 * Instant (<180ms) local transparency bottom sheet rendered when tapping any `Why?` or
 * `Why no score yet?` trigger across Today and Health.
 */
@Composable
internal fun WhyBottomSheet(
    state: HealthV5UiState,
    topic: WhyTopic,
    onDismiss: () -> Unit,
) {
    val colors = rememberHealthColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val breakdown = remember(state, topic) { state.whyBreakdown(topic) }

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
                        text = "How this is calculated",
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
                        contentDescription = "Close explanation",
                        tint = Brand.text,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (topic == WhyTopic.Readiness && state.readinessScore == null && state.firstWeek != null) {
                InfoBanner(
                    message = HealthV5Copy.FIRST_WEEK_WAIT_EXPLAINER,
                    tone = HealthTone.Info,
                )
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

            WrapRow(
                spacing = HealthLayout.space3,
                lineSpacing = HealthLayout.space2,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = breakdown.footer,
                    style = HealthType.caption,
                    color = Brand.secondary,
                    modifier = Modifier.align(Alignment.CenterVertically),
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
 * Shared 1–10 Effort Review bottom sheet ("How hard did it feel?") with live
 * Daily Activity Load recalculation and >= 48dp touch targets.
 */
@Composable
internal fun EffortReviewBottomSheet(
    state: HealthV5UiState,
    workout: UnifiedWorkout,
    onDismiss: () -> Unit,
    onSaveEffort: (Set<String>, Int) -> Unit,
) {
    val colors = rememberHealthColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val workoutKey = remember(workout.ids) { workout.ids.sorted().joinToString("|") }
    var selectedEffort by rememberSaveable(workoutKey, workout.reviewedEffort) {
        mutableIntStateOf(workout.effort)
    }

    val currentDailyLoad = state.core.metrics?.strain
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
                        text = "How hard did it feel?",
                        color = Brand.accent,
                    )
                    Text(
                        text = workout.title,
                        style = HealthType.metricMd,
                        color = Brand.text,
                    )
                    val subtitle = buildList {
                        activeMinutes?.let { add("${it} min active") }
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
                WrapRow(spacing = HealthLayout.space2, lineSpacing = HealthLayout.space1) {
                    Text(
                        text = "$selectedEffort/10",
                        style = HealthType.sectionHeading.copy(fontFeatureSettings = "tnum"),
                        color = Brand.text,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    Text(
                        text = effortDescriptor(selectedEffort),
                        style = HealthType.sub,
                        color = Brand.secondary,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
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
                if (activeMinutes != null && previewWorkoutLoad != null) {
                    Text(
                        text = "${activeMinutes} min × $selectedEffort ÷ 5 = +${formatSheetDecimal(previewWorkoutLoad)} load",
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
                if (previewDailyLoad != null) {
                    Rule()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Updated daily activity load",
                            style = HealthType.caption,
                            color = Brand.secondary,
                        )
                        Text(
                            text = "${formatSheetDecimal(previewDailyLoad)} load",
                            style = HealthType.bodyTabular.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                            maxLines = 1,
                            softWrap = false,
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
                HealthIndexLabel(text = "Select perceived effort (1–10)")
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
                    text = "Save",
                    onClick = {
                        onSaveEffort(workout.ids, selectedEffort)
                        onDismiss()
                    },
                    style = ActionChipStyle.Primary,
                    testTag = "health.effort.save",
                )
                ActionChip(
                    text = "Reset to 5/10",
                    onClick = {
                        onSaveEffort(workout.ids, DEFAULT_WORKOUT_EFFORT)
                        onDismiss()
                    },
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
                text = "Unreviewed workouts default to 5/10 · Raw additive scale · ${HealthV5Copy.TRAINING_DISCLAIMER}",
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
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

private fun snapGoalToHalfHour(minutes: Int): Int {
    val clamped = minutes.coerceIn(SHEET_MIN_SLEEP_GOAL, SHEET_MAX_SLEEP_GOAL)
    val steps = ((clamped - SHEET_MIN_SLEEP_GOAL) / SHEET_SLEEP_GOAL_STEP.toFloat()).roundToInt()
    return (SHEET_MIN_SLEEP_GOAL + steps * SHEET_SLEEP_GOAL_STEP)
        .coerceIn(SHEET_MIN_SLEEP_GOAL, SHEET_MAX_SLEEP_GOAL)
}

private fun formatHalfHourGoal(minutes: Int): String =
    String.format(Locale.US, "%.1fh", minutes / 60.0)

private fun formatSheetDecimal(value: Double): String =
    String.format(Locale.US, "%.1f", value)
