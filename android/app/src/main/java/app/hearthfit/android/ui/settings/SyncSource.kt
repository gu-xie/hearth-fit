package app.hearthfit.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.ui.health.*
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.isReduceMotionEnabled
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.HealthConnectTypeStatus
import app.hearthfit.core.HealthConnectTypeSummary
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val typeNames = linkedMapOf(
    "exercise_session" to SyncCopy.workouts, "sleep_session" to SyncCopy.sleep,
    "heart_rate" to SyncCopy.heartRate, "hrv_rmssd" to SyncCopy.hrv,
    "resting_heart_rate" to SyncCopy.restingHeartRate, "steps" to SyncCopy.steps,
    "active_calories" to SyncCopy.activeEnergy, "distance" to SyncCopy.distance,
)

internal data class TypeRow(val name: String, val value: String, val label: String)

internal fun typeRows(
    diagnostics: HealthConnectDiagnostics,
    summaries: List<HealthConnectTypeSummary>,
    status: SyncStatus,
    today: LocalDate = LocalDate.now(),
): List<TypeRow> {
    val inventory = summaries.associateBy { it.typeKey }
    val formatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    val order = typeNames.keys.toList()
    return HealthConnectReadSet.SHIP_LIST_TYPES.filter {
        !it.requiresForegroundConsent && it.typeKey != "steps_cadence"
    }.sortedBy { order.indexOf(it.typeKey).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }.map { type ->
        val summary = inventory[type.typeKey]
        val label = when {
            type.recordClass == null || summary?.featureAvailable == false ||
                (diagnostics.requestedPermissions.isNotEmpty() && type.permission !in diagnostics.requestedPermissions) ->
                SyncCopy.unavailable
            type.permission !in diagnostics.grantedPermissions -> SyncCopy.permissionOff
            type.typeKey == status.activeType -> SyncCopy.syncing
            type.typeKey in status.queuedTypes || summary?.status == HealthConnectTypeStatus.ReadError -> SyncCopy.waiting
            summary == null || summary.recordCount == 0 -> SyncCopy.noData
            else -> SyncCopy.upToDate
        }
        val date = summary?.lastDate
        val value = if (summary == null || summary.recordCount == 0 || date == null ||
            label == SyncCopy.permissionOff || label == SyncCopy.unavailable) SyncCopy.missing
        else SyncCopy.recordsThrough(summary.recordCount.toLong().grouped(),
            if (date == today) SyncCopy.today else date.format(formatter))
        TypeRow(typeNames[type.typeKey] ?: type.displayName, value, label)
    }
}

@Composable
internal fun SyncSource(
    modifier: Modifier,
    rows: List<TypeRow>,
    canRefresh: Boolean,
    onRefresh: () -> Unit,
    access: @Composable () -> Unit,
    settings: @Composable () -> Unit,
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    val status = LocalSyncStatus.current
    val duration = if (isReduceMotionEnabled()) 0 else 180
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= HealthLayout.duoBreakpoint
        val controls: @Composable () -> Unit = {
            SyncPanel { SyncBlock() }
            SyncPanel {
                Row(Modifier.fillMaxWidth().testTag("sync.refresh")
                    .clickable(enabled = canRefresh, role = Role.Button) { confirm = true }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(SyncCopy.refreshAction, style = syncBody, color = if (canRefresh) Brand.text else Brand.secondary)
                        Text(SyncCopy.refreshHint, style = syncDetail, color = Brand.secondary)
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Brand.secondary)
                }
                access()
            }
        }
        val data: @Composable () -> Unit = {
            if (rows.isNotEmpty()) {
                Text(SyncCopy.dataByType, style = syncBody.copy(fontSize = 17.sp, lineHeight = 22.sp), color = Brand.text)
                SyncPanel {
                    rows.forEachIndexed { index, item ->
                        if (index > 0) Rule()
                        SyncTypeRow(item.name, item.value, item.label)
                    }
                }
            }
        }
        Row(Modifier.fillMaxSize().then(if (confirm) Modifier.clearAndSetSemantics {} else Modifier)) {
            val pane = Modifier.weight(1f).fillMaxHeight()
            Column(pane.verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = 80.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                controls()
                if (!wide) data()
                settings()
                status.diagnostics?.let { SyncDetails(it) }
            }
            if (wide) {
                Spacer(Modifier.fillMaxHeight().width(1.dp).background(Brand.separator))
                Column(pane.verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = 80.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) { data() }
            }
        }
        if (confirm) {
            BackHandler { confirm = false }
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.5f))
                .clickable { confirm = false }.clearAndSetSemantics {})
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = confirm, modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(duration)) { it }, exit = slideOutVertically(tween(duration)) { it },
        ) {
            Column(Modifier.fillMaxWidth().background(Brand.surface, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(SyncCopy.refreshConfirm, style = syncBody.copy(fontSize = 17.sp), color = Brand.text)
                Text(SyncCopy.refreshBody, style = syncBody, color = Brand.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ confirm = false }, Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(SyncCopy.cancel, color = Brand.text)
                    }
                    Button({ confirm = false; onRefresh() }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = canRefresh) {
                        Text(SyncCopy.refresh)
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncDetails(diagnostics: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SyncPanel {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(SyncCopy.details, style = syncBody, color = Brand.secondary, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, null, tint = Brand.secondary)
        }
        if (expanded) Text(diagnostics, style = syncDetail.copy(fontFamily = FontFamily.Monospace),
            color = Brand.secondary, modifier = Modifier.padding(16.dp))
    }
}
