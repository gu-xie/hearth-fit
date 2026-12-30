package app.hearthfit.android.ui.today

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.core.Split
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.TrainingMethod
import kotlinx.coroutines.delay

/**
 * Day, split and schedule changes can all replace the same Today draft.
 */
@Composable
fun <T> ConfirmDraftReplacementDialog(
    pending: T?,
    confirmTitle: (T) -> String,
    onDismiss: () -> Unit,
    onConfirm: (T) -> Unit,
) {
    if (pending == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Brand.surface,
        titleContentColor = Brand.text,
        textContentColor = Brand.secondary,
        shape = PlateShape(12.dp),
        title = {
            Text(
                text = "Change today’s workout?",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        },
        text = {
            Text(
                text = "This replaces today’s edits. Your saved routines and history stay unchanged.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val value = pending
                    onDismiss()
                    onConfirm(value)
                },
                modifier = Modifier.testTag("confirmDraftReplace"),
            ) {
                Text(
                    text = confirmTitle(pending),
                    color = Brand.danger,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancelDraftReplace"),
            ) {
                Text(
                    text = "Keep current workout",
                    color = Brand.accent,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
    )
}

/**
 * The three colors always read push, pull, legs. Spacing groups them by day.
 */
@Composable
fun SplitMark(
    method: TrainingMethod,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    spread: Float = 1f,
) {
    Row(
        modifier = modifier
            .width((28f * scale).dp)
            .clearAndSetSemantics {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrainingGroup.splitGroups.forEach { group ->
            val separate = method == TrainingMethod.pushPullLegs ||
                (method == TrainingMethod.upperLower && group == TrainingGroup.legs)
            val leadingPad = if (group == TrainingGroup.push) {
                0.dp
            } else {
                ((1.5f + if (separate) 4f * spread else 0f) * scale).dp
            }
            Box(
                modifier = Modifier
                    .padding(start = leadingPad)
                    .size(width = (5f * scale).dp, height = (18f * scale).dp)
                    .background(
                        color = Brand.color(group),
                        shape = PlateShape((2.5f * scale).dp),
                    ),
            )
        }
    }
}

@Composable
fun MethodButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val method = store.log.method

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .testTag("trainingMethod")
            .semantics(mergeDescendants = true) {
                contentDescription = "Training split"
                stateDescription = method.rawValue
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SplitMark(method = method)
        Text(
            text = method.rawValue,
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.35).sp,
            ),
            color = Brand.text,
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MethodPickerView(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f
    val reduceMotion = isReduceMotionEnabled()
    var appeared by remember { mutableStateOf(false) }
    var pendingMethod by remember { mutableStateOf<TrainingMethod?>(null) }

    LaunchedEffect(Unit) {
        if (!reduceMotion) delay(100)
        appeared = true
    }

    val animatedSpread by animateFloatAsState(
        targetValue = if (appeared || reduceMotion) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessLow,
        ),
        label = "splitMarkSpread",
    )

    fun choose(method: TrainingMethod) {
        if (store.chooseMethod(method)) onDismiss()
    }

    fun description(method: TrainingMethod): String {
        val next = store.nextDay(method)
        return when (method) {
            TrainingMethod.fullBody -> "Train your whole body each session."
            TrainingMethod.pushPullLegs -> "Rotate through three days. ${next.shortTitle} is next."
            TrainingMethod.upperLower -> "Alternate two days. ${next.shortTitle} is next."
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Brand.canvas,
        contentColor = Brand.text,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("methodPicker.cancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Training split",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.width(64.dp))
            }
            Rule()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Choose how you train across sessions. You can switch anytime without losing your place.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.secondary,
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    Rule()
                    TrainingMethod.entries.forEach { method ->
                        val isSelected = store.log.method == method
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 64.dp)
                                .testTag("method.${method.name}")
                                .semantics(mergeDescendants = true) {
                                    selected = isSelected
                                    role = Role.Button
                                }
                                .clickable(role = Role.Button) {
                                    when {
                                        isSelected -> onDismiss()
                                        store.hasCustomizedDraft -> pendingMethod = method
                                        else -> choose(method)
                                    }
                                }
                                .padding(vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!largeType) {
                                SplitMark(
                                    method = method,
                                    scale = 1.5f,
                                    spread = animatedSpread,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = method.rawValue,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = description(method),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                            Icon(
                                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                                contentDescription = null,
                                tint = if (isSelected) Brand.accent else Brand.control,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Rule()
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Autorenew,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(16.dp),
                    )
                    Text(
                        text = if (store.log.health?.importWorkouts == true && store.log.health?.useForRecovery == true) {
                            "Log a work set or label a workout in Journal to guide the next day."
                        } else {
                            "Save at least one work set to advance to the next day."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }
    }

    ConfirmDraftReplacementDialog(
        pending = pendingMethod,
        confirmTitle = { "Switch to ${it.rawValue}" },
        onDismiss = { pendingMethod = null },
        onConfirm = ::choose,
    )
}

/**
 * Only show days that belong to the selected routine. The moving plate
 * follows today's choice. It doesn't move the saved rotation by itself.
 */
@Composable
fun DayTrack(
    onSelect: (Split) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val reduceMotion = isReduceMotionEnabled()
    val fontScale = LocalDensity.current.fontScale
    val largeType = fontScale > 1.3f
    val compactIcons = fontScale <= 1.15f
    val haptics = LocalHapticFeedback.current
    val days = store.log.method.days
    val selectedIndex = if (store.isReplay) -1 else days.indexOf(store.split)

    val containerShape = remember { PlateShape(9.dp) }
    val tabShape = remember { PlateShape(7.dp) }

    if (largeType) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(containerShape)
                .background(Brand.surface, containerShape)
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            days.forEach { day ->
                val current = store.split == day && !store.isReplay
                val tint = Brand.color(day.groups[0])
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .clip(tabShape)
                        .background(if (current) tint else Brand.surface, tabShape)
                        .testTag("today.split.${day.rawValue}")
                        .semantics(mergeDescendants = true) {
                            contentDescription = day.rawValue
                            selected = current
                            role = Role.Tab
                        }
                        .clickable(role = Role.Tab) {
                            if (!current) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(day)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = day.shortTitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (current) Brand.onAccent else Brand.secondary,
                    )
                }
            }
        }
    } else {
        val spacing = 4.dp
        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .clip(containerShape)
                .background(Brand.surface, containerShape)
                .padding(3.dp),
        ) {
            val count = days.size.coerceAtLeast(1)
            val tabWidth = (maxWidth - spacing * (count - 1)) / count
            val targetOffset = if (selectedIndex >= 0) {
                (tabWidth + spacing) * selectedIndex
            } else {
                0.dp
            }
            val animatedOffset by animateDpAsState(
                targetValue = targetOffset,
                animationSpec = if (reduceMotion) snap() else spring(
                    dampingRatio = 0.82f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "dayTrackOffset",
            )
            val targetTint = if (selectedIndex in days.indices) {
                Brand.color(days[selectedIndex].groups[0])
            } else {
                Brand.accent
            }
            val animatedTint by animateColorAsState(
                targetValue = targetTint,
                animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMediumLow),
                label = "dayTrackTint",
            )

            if (selectedIndex >= 0) {
                Box(
                    modifier = Modifier
                        .offset(x = animatedOffset)
                        .width(tabWidth)
                        .height(44.dp)
                        .background(animatedTint, tabShape),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                days.forEach { day ->
                    val current = store.split == day && !store.isReplay
                    val tint = Brand.color(day.groups[0])
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(tabShape)
                            .testTag("today.split.${day.rawValue}")
                            .semantics(mergeDescendants = true) {
                                contentDescription = day.rawValue
                                selected = current
                                role = Role.Tab
                            }
                            .clickable(role = Role.Tab) {
                                if (!current) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(day)
                                }
                            },
                        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (compactIcons) {
                            Box(
                                modifier = Modifier
                                    .size(width = 5.dp, height = 17.dp)
                                    .background(
                                        color = if (current) Brand.onAccent else tint,
                                        shape = PlateShape(2.dp),
                                    ),
                            )
                        }
                        Text(
                            text = day.shortTitle,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (current) Brand.onAccent else Brand.secondary,
                        )
                    }
                }
            }
        }
    }
}
