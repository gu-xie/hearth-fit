package app.hearthfit.android.ui.health

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import java.time.Clock
import kotlinx.coroutines.delay

internal val LocalSyncStatus = compositionLocalOf { SyncStatus() }
internal val syncBody = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
internal val syncDetail = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFeatureSettings = "tnum")

@Composable
internal fun rememberSyncStatus(
    history: HistoryState?,
    controller: AndroidTrainingSyncController?,
    clock: Clock,
): SyncStatus {
    val state = history ?: HistoryState()
    val success = controller?.lastSyncedAt?.collectAsState()?.value
    val failure = controller?.failure?.collectAsState()?.value
    val pending = controller?.pendingMutationCount?.collectAsState()?.value ?: 0
    val latest = controller?.latestEdit?.collectAsState()?.value == true
    val saved = controller?.savedChoices?.collectAsState()?.value.orEmpty()
    var now by remember(clock) { mutableLongStateOf(clock.millis()) }
    LaunchedEffect(clock, state.run?.started, state.result, state.failure, failure, success, state.syncedAtMs, state.successAtMs) {
        while (true) {
            now = clock.millis()
            val next = listOfNotNull(
                state.run?.started?.plus(3000), state.result?.at?.plus(4000),
                state.failure?.since?.plus(QUIET_MS), failure?.since?.plus(QUIET_MS),
                (state.successAtMs ?: state.syncedAtMs)?.plus(QUIET_MS), success?.toEpochMilli()?.plus(QUIET_MS),
            ).filter { it > now }.minOrNull()
            val cadence = if (state.run != null) 1000L else 60_000L
            delay(next?.let { minOf(it - now, cadence) } ?: cadence)
        }
    }
    return syncStatus(state, now, success, failure, pending > 0, latest, saved)
}

@Composable
internal fun SyncPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(Brand.surface).border(1.dp, Brand.separator, shape),
        content = content)
}

@Composable
private fun StatusIcon(title: String, modifier: Modifier = Modifier) {
    val icon = when (title) {
        SyncCopy.upToDate -> Icons.Rounded.Check
        SyncCopy.vault -> Icons.Rounded.Computer
        SyncCopy.relay, SyncCopy.refreshFailed -> Icons.Rounded.CloudOff
        SyncCopy.permissionOff -> Icons.Rounded.Block
        SyncCopy.noData -> Icons.Rounded.Remove
        SyncCopy.unavailable -> Icons.Rounded.Info
        SyncCopy.background -> Icons.Rounded.Pause
        SyncCopy.syncing, SyncCopy.syncingTitle, SyncCopy.preparing -> Icons.Rounded.Sync
        else -> Icons.Rounded.Schedule
    }
    Icon(icon, contentDescription = null, tint = statusColor(title), modifier = modifier.size(16.dp))
}

@Composable
private fun statusColor(title: String) = when (title) {
    SyncCopy.upToDate -> Brand.success
    SyncCopy.relay, SyncCopy.vault, SyncCopy.permissionOff, SyncCopy.refreshFailed -> Brand.caution
    else -> Brand.secondary
}

@Composable
internal fun SyncDateRow(date: String, reviewCount: Int, onOpen: () -> Unit, tag: String) {
    val status = LocalSyncStatus.current
    val label = if (reviewCount > 0) SyncCopy.reviewCount(reviewCount.toString()) else status.chip
    val duration = if (isReduceMotionEnabled()) 0 else 150
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(date, style = syncDetail, color = Brand.secondary, modifier = Modifier.weight(1f))
        AnimatedVisibility(label != null, enter = fadeIn(tween(duration)), exit = fadeOut(tween(duration)),
            modifier = Modifier.widthIn(max = 220.dp)) {
            val tint = if (reviewCount > 0 || status.caution) Brand.caution else Brand.secondary
            Box(Modifier.heightIn(min = 44.dp).testTag(tag).clickable(role = Role.Button, onClick = onOpen),
                contentAlignment = Alignment.Center) {
                Row(Modifier.background(tint.copy(alpha = 0.10f), RoundedCornerShape(24.dp))
                    .heightIn(min = 24.dp).padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (reviewCount == 0) StatusIcon(label.orEmpty())
                    Text(label.orEmpty(), style = syncDetail.copy(fontSize = 12.sp), color = tint)
                }
            }
        }
    }
}

@Composable
internal fun SyncBlock(onOpen: (() -> Unit)? = null) {
    val status = LocalSyncStatus.current
    val modifier = if (onOpen == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen)
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onOpen == null) {
                Box(Modifier.size(32.dp).background(statusColor(status.title).copy(alpha = 0.1f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center) { StatusIcon(status.title) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (onOpen != null) Text(SyncCopy.sync, style = syncBody, color = Brand.text)
                Text(status.title, style = if (onOpen == null) syncBody else syncDetail,
                    color = if (onOpen == null && !status.caution && status.title != SyncCopy.upToDate) Brand.text
                        else statusColor(status.title))
                status.detail?.let { Text(it, style = syncDetail, color = Brand.secondary) }
            }
            if (onOpen != null) {
                StatusIcon(status.title)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Brand.secondary)
            }
        }
        status.fraction?.let { value ->
            val progress by animateFloatAsState(value, tween(if (isReduceMotionEnabled()) 0 else 180,
                easing = LinearOutSlowInEasing), label = "Sync progress")
            Box(Modifier.fillMaxWidth().height(3.dp).background(Brand.separator)) {
                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Brand.accent))
            }
        }
    }
}

@Composable
internal fun SyncOverview(count: Int, onOpen: () -> Unit, onReview: () -> Unit) {
    SyncPanel {
        SyncBlock(onOpen)
        Rule()
        Column(Modifier.fillMaxWidth().testTag("health.inboxCard").clickable(role = Role.Button, onClick = onReview)
            .padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(SyncCopy.review, style = syncBody, color = Brand.text)
            Text(if (count > 0) SyncCopy.reviewCount(count.toString()) else SyncCopy.nothingToReview,
                style = syncDetail, color = if (count > 0) Brand.caution else Brand.secondary)
        }
    }
}

@Composable
internal fun SyncTypeRow(name: String, value: String, label: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(name, style = syncBody, color = Brand.text)
            Text(value, style = syncDetail, color = Brand.secondary)
        }
        Row(Modifier.widthIn(max = 134.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            StatusIcon(label)
            Text(label, style = syncDetail, color = statusColor(label))
        }
    }
}
