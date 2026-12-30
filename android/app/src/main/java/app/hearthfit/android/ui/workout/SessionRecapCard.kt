package app.hearthfit.android.ui.workout

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowCircleUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Verified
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.components.description
import app.hearthfit.android.ui.motion.MovementThumbnail
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.SessionMilestone
import app.hearthfit.core.SessionRecap
import app.hearthfit.core.TrainingSession
import app.hearthfit.core.WorkoutExportFormatter
import app.hearthfit.core.WorkoutExportOptions
import app.hearthfit.core.isFiniteDouble
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

@Composable
fun SessionRecapCard(
    session: TrainingSession,
    recap: SessionRecap,
    modifier: Modifier = Modifier,
) {
    val largeType = LocalDensity.current.fontScale > 1.3f
    var showsSets by remember(session.id) { mutableStateOf(false) }
    var showsGoals by remember(session.id) { mutableStateOf(false) }
    var showsRewards by remember(session.id) { mutableStateOf(false) }

    val visibleMilestones = remember(recap) { recap.milestones.take(5) }
    val visibleGrowth = remember(recap) { recap.liftGrowth.take(4) }
    val lifts = remember(session) {
        val performed = session.completed.map { it.exercise }.toSet()
        session.plan.lifts.map { it.exercise }.filter { it in performed }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("sessionRecap"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Logged work summary panel
        Panel(padding = 16.dp) {
            val warmups = session.completed.size - recap.workingSets
            val countLabel = "${recap.workingSets} work set${if (recap.workingSets == 1) "" else "s"}"
            val total = session.completed.size

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val firstLift = lifts.firstOrNull()
                    if (firstLift != null && !largeType) {
                        MovementThumbnail(
                            exercise = firstLift,
                            modifier = Modifier
                                .size(width = 60.dp, height = 50.dp)
                                .clip(PlateShape(cut = 7.dp)),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = if (lifts.size == 1) lifts[0].title else "${lifts.size} lifts",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.4).sp,
                            ),
                            color = Brand.text,
                        )
                        Text(
                            text = if (warmups == 0) {
                                countLabel
                            } else {
                                "$warmups warm-up${if (warmups == 1) "" else "s"} · $countLabel"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }

                Rule()

                val firstWorkSet = session.workingSets.firstOrNull()
                val primaryMetric: @Composable () -> Unit = {
                    if (recap.workingSets == 1 && firstWorkSet != null) {
                        RecapMetric(
                            label = "Work set",
                            value = firstWorkSet.actual.description(firstWorkSet.exercise, recap.unit),
                        )
                    } else {
                        RecapMetric(label = "Work reps", value = recap.totalReps.toString())
                    }
                }
                val hasVolume = recap.totalVolume > 0.0 && recap.totalVolume.isFiniteDouble()
                val volumeMetric: @Composable () -> Unit = {
                    if (hasVolume) {
                        RecapMetric(
                            label = "Work volume",
                            value = "${formatRecapVolume(recap.totalVolume)} ${recap.unit.rawValue}",
                        )
                    }
                }

                if (largeType) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        primaryMetric()
                        volumeMetric()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        primaryMetric()
                        if (hasVolume) {
                            Spacer(modifier = Modifier.weight(1f))
                            volumeMetric()
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .testTag("recapSets")
                        .clickable(role = Role.Button) { showsSets = !showsSets },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when {
                            showsSets -> "Hide sets"
                            total == 1 -> "View set"
                            else -> "View all $total sets"
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.accent,
                    )
                    Icon(
                        imageVector = if (showsSets) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }

                if (showsSets) {
                    session.completed.forEachIndexed { index, entry ->
                        Rule()
                        val setTitleBlock: @Composable () -> Unit = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (lifts.size > 1) {
                                    Text(
                                        text = entry.exercise.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                    )
                                }
                                Text(
                                    text = "${index + 1} · ${if (entry.actual.isWarmup) "Warm-up" else "Work set"}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.secondary,
                                )
                            }
                        }
                        val setValueBlock: @Composable () -> Unit = {
                            Text(
                                text = entry.actual.description(entry.exercise, recap.unit),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
                                color = Brand.text,
                            )
                        }
                        if (largeType) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("loggedSet.$index")
                                    .semantics(mergeDescendants = true) {},
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                setTitleBlock()
                                setValueBlock()
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("loggedSet.$index")
                                    .semantics(mergeDescendants = true) {},
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(modifier = Modifier.weight(1f)) { setTitleBlock() }
                                setValueBlock()
                            }
                        }
                    }
                }
            }
        }

        // Strength score card
        if (recap.strengthScoreAfter > 0) {
            val delta = recap.strengthScoreDelta
            val shape = remember { PlateShape(cut = 9.dp) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Brand.raised, shape)
                    .padding(14.dp)
                    .testTag("recapStrength")
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (delta == null) "First strength score" else "Strength score",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = recap.strengthScoreAfter.toString(),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold).tabular,
                        color = Brand.text,
                    )
                }
                if (delta != null) {
                    Text(
                        text = when {
                            delta == 0 -> "Unchanged since your last workout"
                            delta > 0 -> "+$delta pts since your last workout"
                            else -> "$delta pts since your last workout"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (delta > 0) Brand.success else Brand.secondary,
                    )
                } else {
                    Text(
                        text = "Your baseline for future comparisons.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }

        // Weekly muscle-group target bars
        if (recap.groupProgress.isNotEmpty()) {
            val segShape = remember { PlateShape(cut = 2.dp) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recap.groupProgress.forEach { item ->
                    val barColor = if (item.metGoal) Brand.success else Brand.color(item.group)
                    val segments = max(1, min(24, item.goalSets))
                    val progress = item.afterSets.toDouble() / max(1, item.goalSets).toDouble() * segments.toDouble()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("weeklyRecap.${item.group.rawValue}")
                            .clickable(role = Role.Button) { showsGoals = !showsGoals },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${item.group.rawValue} this week",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = "${item.afterSets} of ${item.goalSets} work sets",
                                style = MaterialTheme.typography.bodySmall.tabular,
                                color = Brand.secondary,
                            )
                            Icon(
                                imageVector = if (item.metGoal) Icons.Rounded.CheckCircle else Icons.Rounded.Info,
                                contentDescription = null,
                                tint = if (item.metGoal) Brand.success else Brand.secondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (segIdx in 0 until segments) {
                                val fill = (progress - segIdx.toDouble()).toFloat().coerceIn(0f, 1f)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(segShape)
                                        .background(Brand.separator, segShape),
                                ) {
                                    if (fill > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(fill)
                                                .fillMaxHeight()
                                                .background(barColor, segShape),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (showsGoals) {
                    Text(
                        text = "Only work sets count toward weekly goals. Your warm-ups stay in the log.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
            }
        }

        // Rewards & milestones disclosure
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .clickable(role = Role.Button) { showsRewards = !showsRewards },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = recap.headlineReward,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.accent,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (showsRewards) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = Brand.accent,
                    modifier = Modifier.size(20.dp),
                )
            }

            if (showsRewards) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val volDelta = recap.volumeDeltaPercent
                    if (volDelta != null && volDelta.isFiniteDouble()) {
                        val sign = if (volDelta > 0.0) "+" else ""
                        val pct = volDelta.roundToLong()
                        Text(
                            text = "Work volume $sign$pct% vs last ${session.plan.split.shortTitle} workout.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.text,
                        )
                    }

                    if (visibleMilestones.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel("Rewards & milestones")
                            visibleMilestones.forEachIndexed { index, milestone ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("recapMilestone.$index")
                                        .semantics(mergeDescendants = true) {},
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        imageVector = milestoneIcon(milestone.kind),
                                        contentDescription = null,
                                        tint = milestoneTint(milestone.kind),
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(18.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = milestone.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Brand.text,
                                        )
                                        Text(
                                            text = milestone.detail,
                                            style = MaterialTheme.typography.bodySmall.tabular,
                                            color = Brand.secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (visibleGrowth.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            IndexLabel("Lift growth vs last session")
                            visibleGrowth.forEach { entry ->
                                val titleBlock: @Composable () -> Unit = {
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(
                                            text = entry.exercise.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.text,
                                        )
                                        Text(
                                            text = entry.headline,
                                            style = MaterialTheme.typography.labelSmall.tabular,
                                            color = Brand.secondary,
                                        )
                                    }
                                }
                                val deltaText: @Composable () -> Unit = {
                                    Text(
                                        text = entry.deltaLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                        color = if (entry.improved) Brand.success else Brand.secondary,
                                    )
                                }
                                if (largeType) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics(mergeDescendants = true) {},
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        titleBlock()
                                        deltaText()
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics(mergeDescendants = true) {},
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(modifier = Modifier.weight(1f)) { titleBlock() }
                                        deltaText()
                                    }
                                }
                            }
                        }
                    }

                    // Adaptation / recovery science note
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MonitorHeart,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(16.dp),
                        )
                        Text(
                            text = recap.adaptationNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun WorkoutExportActions(
    session: TrainingSession,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val actions = LocalAppActions.current
    val largeType = LocalDensity.current.fontScale > 1.3f

    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000L)
            copied = false
        }
    }

    val shape = remember { PlateShape(cut = 7.dp) }

    val copyButton: @Composable (Modifier) -> Unit = { btnMod ->
        Row(
            modifier = btnMod
                .defaultMinSize(minHeight = 44.dp)
                .clip(shape)
                .background(if (copied) Brand.success else Brand.accent, shape)
                .testTag("copyForBevel")
                .clickable(role = Role.Button) {
                    val doc = WorkoutExportFormatter.format(session, WorkoutExportOptions())
                    clipboard.setText(AnnotatedString(doc.plainText))
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    copied = true
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = null,
                tint = Brand.onAccent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = if (copied) "Copied" else "Copy for Bevel",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.onAccent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    val shareButton: @Composable (Modifier) -> Unit = { btnMod ->
        Row(
            modifier = btnMod
                .defaultMinSize(minHeight = 44.dp)
                .clip(shape)
                .background(Brand.surface, shape)
                .border(0.9.dp, Brand.separator, shape)
                .testTag("exportWorkout")
                .clickable(role = Role.Button) {
                    val doc = WorkoutExportFormatter.format(session, WorkoutExportOptions())
                    actions.shareText(doc.title, doc.plainText)
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Share log",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (largeType) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            copyButton(Modifier.fillMaxWidth())
            shareButton(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            copyButton(Modifier.weight(1f))
            shareButton(Modifier.weight(1f))
        }
    }
}

@Composable
private fun RecapMetric(
    label: String,
    value: String,
) {
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IndexLabel(label)
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular,
            color = Brand.text,
        )
    }
}

private fun milestoneIcon(kind: SessionMilestone.Kind): ImageVector = when (kind) {
    SessionMilestone.Kind.e1rmPR,
    SessionMilestone.Kind.loadPR,
    SessionMilestone.Kind.repPR,
    -> Icons.Rounded.EmojiEvents

    SessionMilestone.Kind.unlockedProgress -> Icons.Rounded.ArrowCircleUp
    SessionMilestone.Kind.weeklyGoalHit -> Icons.Rounded.Verified
    SessionMilestone.Kind.streak -> Icons.Rounded.LocalFireDepartment
    SessionMilestone.Kind.firstBaseline -> Icons.Rounded.Flag
}

@Composable
private fun milestoneTint(kind: SessionMilestone.Kind): Color = when (kind) {
    SessionMilestone.Kind.e1rmPR,
    SessionMilestone.Kind.loadPR,
    SessionMilestone.Kind.repPR,
    SessionMilestone.Kind.weeklyGoalHit,
    -> Brand.success

    SessionMilestone.Kind.unlockedProgress,
    SessionMilestone.Kind.streak,
    -> Brand.accent

    SessionMilestone.Kind.firstBaseline -> Brand.secondary
}

private fun formatRecapVolume(volume: Double): String {
    val formatter = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        maximumFractionDigits = 2
        minimumFractionDigits = 0
        isGroupingUsed = true
    }
    return formatter.format(volume)
}

internal fun formatWorkoutDuration(seconds: Double): String {
    if (!seconds.isFiniteDouble() || seconds < 60.0) return "<1 min"
    val minutes = min(1_000_000_000_000.0, seconds / 60.0).toLong()
    if (minutes < 60L) return "$minutes min"
    val hrs = minutes / 60L
    val rem = minutes % 60L
    return if (rem == 0L) "$hrs hr" else "${hrs}h ${rem}m"
}
