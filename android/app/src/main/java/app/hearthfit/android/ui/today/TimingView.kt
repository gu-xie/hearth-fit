package app.hearthfit.android.ui.today

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Schedule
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.WorkoutTiming
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.max

@Composable
fun TimeSummary(
    timing: WorkoutTiming,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val count = store.exercises.count()
    val work = "${timing.workSets} work set${if (timing.workSets == 1) "" else "s"}"
    val warm = if (timing.warmups > 0) {
        " · ${timing.warmups} warm-up${if (timing.warmups == 1) "" else "s"}"
    } else {
        ""
    }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .testTag("today.timeSummary")
            .semantics(mergeDescendants = true) {
                role = Role.Button
            }
            .clickable(role = Role.Button, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$count ${if (count == 1) "lift" else "lifts"}",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                ).tabular,
                color = Brand.text,
            )
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = work + warm,
            style = MaterialTheme.typography.bodySmall.tabular,
            color = Brand.secondary,
            modifier = Modifier.testTag("timingCounts"),
        )
        if (!store.isReplay && (store.hasCustomizedDraft || timing.estimatedMinutes > store.minutes)) {
            Text(
                text = "Est. ${timing.estimatedMinutes} min",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium).tabular,
                color = if (timing.estimatedMinutes > store.minutes) Brand.caution else Brand.secondary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DraftDurationSheet(
    initialMinutes: Int,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    var minutes by remember(initialMinutes) { mutableIntStateOf(initialMinutes) }
    val timing = store.timing(minutes)
    val fits = timing.estimatedMinutes <= minutes
    val options = remember { listOf(20, 30, 45, 60) }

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
                    modifier = Modifier.testTag("draftDuration.cancel"),
                ) {
                    Text("Cancel", color = Brand.accent)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Time available today",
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
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(
                    text = "Keep ${store.activeRoutineName ?: store.split.rawValue} and adjust the time for today only.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.secondary,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PlateShape(9.dp))
                        .background(Brand.surface, PlateShape(9.dp))
                        .padding(3.dp)
                        .testTag("draftDuration"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    options.forEach { value ->
                        val isSelected = value == minutes
                        val shape = PlateShape(7.dp)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(shape)
                                .background(if (isSelected) Brand.accent else Brand.surface, shape)
                                .testTag("draftDuration.$value")
                                .semantics {
                                    selected = isSelected
                                    role = Role.Tab
                                }
                                .clickable(role = Role.Tab) { minutes = value },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "$value min",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = if (isSelected) Brand.onAccent else Brand.text,
                            )
                        }
                    }
                }

                Panel(padding = 16.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (fits) Icons.Rounded.CheckCircle else Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = if (fits) Brand.success else Brand.caution,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = if (fits) "Fits in $minutes minutes" else "${timing.estimatedMinutes - minutes} min over budget",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = if (fits) Brand.success else Brand.caution,
                            )
                        }
                        Text(
                            text = "About ${timing.estimatedMinutes} min for all ${timing.workSets + timing.warmups} sets, including rest and setup.",
                            style = MaterialTheme.typography.bodyMedium.tabular,
                            color = Brand.secondary,
                        )
                        if (!fits) {
                            Text(
                                text = "No lifts will be removed. Choose more time or edit your plan on Today.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                            )
                        }
                        if (store.isReplay) {
                            Text(
                                text = "${store.nextDay.shortTitle} stays next in your rotation.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                            )
                        }
                    }
                }

                MainActionButton(
                    text = "Use $minutes min today",
                    onClick = {
                        store.setDuration(minutes)
                        onDismiss()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("applyDuration"),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimingView(
    timing: WorkoutTiming,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val reduceMotion = isReduceMotionEnabled()
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!reduceMotion) delay(120)
        visible = true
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
                Spacer(modifier = Modifier.width(64.dp))
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Time estimate",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("timing.done"),
                ) {
                    Text("Done", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                }
            }
            Rule()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = "~${timing.estimatedMinutes} min",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold).tabular,
                        color = Brand.text,
                    )
                    Text(
                        text = "of ${store.minutes} min",
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        color = Brand.secondary,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
                Rule()
                TimingBarRow(
                    name = "${timing.workSets} work sets",
                    seconds = timing.workSeconds,
                    totalSeconds = timing.seconds,
                    color = Brand.accent,
                    visible = visible || reduceMotion,
                    reduceMotion = reduceMotion,
                )
                if (timing.warmups > 0) {
                    TimingBarRow(
                        name = "${timing.warmups} warm-up${if (timing.warmups == 1) "" else "s"}",
                        seconds = timing.warmupSeconds,
                        totalSeconds = timing.seconds,
                        color = Brand.control,
                        visible = visible || reduceMotion,
                        reduceMotion = reduceMotion,
                    )
                }
                TimingBarRow(
                    name = "Between sets",
                    seconds = timing.restSeconds,
                    totalSeconds = timing.seconds,
                    color = Brand.color(TrainingGroup.pull),
                    visible = visible || reduceMotion,
                    reduceMotion = reduceMotion,
                )
                TimingBarRow(
                    name = "Setup & changes",
                    seconds = timing.setupSeconds,
                    totalSeconds = timing.seconds,
                    color = Brand.color(TrainingGroup.legs),
                    visible = visible || reduceMotion,
                    reduceMotion = reduceMotion,
                )
                Rule()
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = "About ${WorkoutTiming.secondsPerRep} seconds a rep and a minute to set up each lift.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                    if (store.exercises.any { !it.heavy }) {
                        Text(
                            text = "Allow ${timing.regularRest} seconds between regular sets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                    if (timing.warmups > 0) {
                        Text(
                            text = "Rest ${WorkoutTiming.warmupRest} seconds after warm-ups and 2½ minutes between heavy work sets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                    if (store.needsWeights) {
                        Text(
                            text = "Review your weights for the final warm-up count.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                    if (timing.estimatedMinutes > store.minutes) {
                        Text(
                            text = "This plan runs over. Swap a barbell lift or allow more time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.caution,
                        )
                    } else {
                        Text(
                            text = "Take more rest whenever you need it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimingBarRow(
    name: String,
    seconds: Int,
    totalSeconds: Int,
    color: Color,
    visible: Boolean,
    reduceMotion: Boolean,
) {
    val targetFraction = (seconds.toFloat() / max(1, totalSeconds).toFloat()).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = if (visible) targetFraction else 0f,
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 420),
        label = "timingBar_$name",
    )
    val formatted = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    val barShape = remember { PlateShape(3.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$name, ${seconds / 60} minutes and ${seconds % 60} seconds"
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Brand.text,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = formatted,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
                color = Brand.text,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(barShape)
                .background(Brand.separator, barShape),
        ) {
            if (animatedFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedFraction)
                        .fillMaxHeight()
                        .background(color, barShape),
                )
            }
        }
    }
}
