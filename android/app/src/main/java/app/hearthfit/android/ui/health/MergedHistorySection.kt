package app.hearthfit.android.ui.health

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.ui.settings.openHealthConnectPermissions
import app.hearthfit.android.ui.theme.Brand
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun MergedHistorySection() {
    val context = LocalContext.current
    val app = context.applicationContext as? HearthFitApplication ?: return
    val state by app.history.state.collectAsState()
    if (!state.paired) return
    val scope = rememberCoroutineScope()
    HistoryCard(
        state = state,
        retry = { app.applicationScope.launch { app.history.refresh(force = true) } },
        changeConsent = { enabled ->
            scope.launch(Dispatchers.IO) {
                val key = app.vaultCredentialsStore.loadOrNull()?.vaultPublicKeyHex ?: return@launch
                if (enabled) {
                    app.localHealthStore.grantPendingAccountVaultUploadConsent(key)
                    runCatching { app.syncPendingLocalHealthToVault() }
                } else {
                    app.localHealthStore.grantLocalReadOnlyOfflineConsent()
                }
            }
        },
        requestHistory = {
            scope.launch {
                val adapter = app.healthConnectAdapter
                if (state.needsReadAccess || !adapter.isHistoryFeatureSupported() ||
                    runCatching { adapter.requestHistoryAccess() }.isFailure
                ) openHealthConnectPermissions(context)
                app.applicationScope.launch { app.history.refresh(force = true) }
            }
        },
    )
}

@Composable
internal fun HistoryCard(
    state: HistoryState,
    retry: () -> Unit,
    changeConsent: (Boolean) -> Unit,
    requestHistory: () -> Unit,
) {
    var showHistory by remember { mutableStateOf(false) }
    val status = LocalSyncStatus.current.title
    ActionChip("View history", { showHistory = true }, testTag = "health.history")
    if (state.consented) ActionChip(SyncCopy.stop, { changeConsent(false) })
    if (state.needsReadAccess) {
        InfoBanner(
            message = "Choose which Health Connect records to sync.",
            actionLabel = "Review permissions",
            onAction = requestHistory,
        )
    } else if (state.limited) {
        InfoBanner(
            message = "Allow history access to sync older Health Connect data",
            actionLabel = "Allow history access",
            onAction = requestHistory,
            tone = HealthTone.Caution,
            testTag = "health.history.permission",
        )
    }
    if (!state.consented) {
        InfoBanner(
            message = "Send past and future Health Connect records you allow to your linked Vault with end-to-end encryption.",
            actionLabel = "Enable health uploads",
            onAction = { changeConsent(true) },
            testTag = "health.history.consent",
        )
    }
    if (!showHistory) return
    val view = replicaView(ReplicaScreen.Snapshot, state = state)
    val days = remember(view, state.days) {
        if (state.replica == null || view == null) state.days else view.timeline()
    }
    val zone = view?.zone ?: ZoneId.systemDefault()
    ModalBottomSheet(
        onDismissRequest = { showHistory = false },
        containerColor = Brand.canvas,
        contentColor = Brand.text,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f).testTag("health.history.timeline"),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Health history", style = MaterialTheme.typography.headlineSmall)
                Text(status, color = Brand.secondary)
            }
            if (state.paused) item { ActionChip("Retry sync", retry) }
            items(days, key = { it.date }) { day -> HistoryDayRow(day, zone) }
            if (days.isEmpty()) item { Text("No days saved yet.", color = Brand.secondary) }
        }
    }
}


private fun durationLabel(ms: Long) = formatDetailDuration((ms / 60_000).toInt())

@Composable
private fun HistoryDayRow(day: MergedDay, zone: ZoneId) {
    fun timeLabel(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    Column(
        modifier = Modifier.fillMaxWidth().background(Brand.surface, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            LocalDate.parse(day.date).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)),
            style = MaterialTheme.typography.titleMedium,
        )
        day.summary?.let {
            val metrics = listOfNotNull(
                it.readiness?.let { score -> "Readiness $score" },
                it.sleepMinutes?.let { minutes -> "Sleep ${formatDetailDuration(minutes)}" },
                it.strain?.let { load -> "Strain %.1f".format(Locale.getDefault(), load) },
                it.restingBpm?.let { bpm -> "Resting $bpm bpm" },
                it.steps?.let { count -> "%,d steps".format(count) },
                it.distanceKm?.let { km -> "%.2f km".format(km) },
                it.activeKcal?.let { kcal -> "$kcal active kcal" },
            )
            if (metrics.isNotEmpty()) Text(metrics.joinToString(" · "), color = Brand.secondary)
            for ((key, value) in it.hrv) {
                val source = it.hrvSourceLabels[key]?.let { label -> " · $label" }.orEmpty()
                Text("HRV ${key.method} · $value ms$source", color = Brand.secondary)
            }
        }
        day.sleep?.let { sleep ->
            for (session in listOfNotNull(sleep.mainSleep) + sleep.naps) {
                val kind = if (session == sleep.mainSleep) "Sleep" else "Nap"
                Text("$kind · ${timeLabel(session.startMs)} – ${timeLabel(session.endMs)} · ${durationLabel(session.asleepDurationMs)}")
            }
        }
        for (workout in day.workouts) {
            val title = workout.title?.takeIf(String::isNotBlank)
                ?: workout.subtype.replace('_', ' ').replaceFirstChar { it.uppercase() }
            Text("$title · ${timeLabel(workout.startMs)} · ${durationLabel(workout.durationMs)}")
            val details = listOfNotNull(
                workout.source.takeIf(String::isNotBlank),
                workout.distance?.let { "%.2f km".format(it.value / 1000) },
                workout.energy?.let { "%.0f kcal".format(it.value) },
                "Possible duplicate".takeIf { workout.possibleDuplicate },
            )
            if (details.isNotEmpty()) Text(details.joinToString(" · "), color = Brand.secondary)
        }
    }
}
