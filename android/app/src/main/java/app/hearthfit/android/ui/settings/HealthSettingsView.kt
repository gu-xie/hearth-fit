package app.hearthfit.android.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.platform.HealthConnectReadSet
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalOnboardingV2Store
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.journal.SetupStrengthReview
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectDiagnostics
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.HealthConnectTypeStatus
import app.hearthfit.core.HealthScope
import app.hearthfit.core.HealthSettings
import app.hearthfit.core.TrainingMethod
import app.hearthfit.core.WorkoutReadPrompt
import app.hearthfit.core.formatHealthConnectFailure
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal const val ACTION_MANAGE_HEALTH_PERMISSIONS =
    "android.health.connect.action.MANAGE_HEALTH_PERMISSIONS"

internal data class HealthConnectPermissionSummary(
    val grantedCount: Int,
    val requestedCount: Int,
    val missingCount: Int,
) {
    val isKnown: Boolean get() = requestedCount > 0
    val allGranted: Boolean get() = isKnown && grantedCount == requestedCount
    val noneGranted: Boolean get() = isKnown && grantedCount == 0
    val partiallyGranted: Boolean get() = isKnown && grantedCount in 1 until requestedCount
}

internal sealed interface HealthConnectAccessCardState {
    data object Hidden : HealthConnectAccessCardState
    data object FullAskCard : HealthConnectAccessCardState
    data class PartialRow(val grantedCount: Int, val requestedCount: Int) : HealthConnectAccessCardState
}

internal fun summarizeHealthConnectPermissions(
    diagnostics: HealthConnectDiagnostics,
): HealthConnectPermissionSummary {
    val requested = diagnostics.requestedPermissions
    if (requested.isEmpty()) {
        return HealthConnectPermissionSummary(
            grantedCount = 0,
            requestedCount = 0,
            missingCount = 0,
        )
    }
    val grantedCount = requested.count { it in diagnostics.grantedPermissions }
    val missingCount = (requested.size - grantedCount).coerceAtLeast(0)
    return HealthConnectPermissionSummary(
        grantedCount = grantedCount,
        requestedCount = requested.size,
        missingCount = missingCount,
    )
}

internal fun resolveHealthConnectAccessCardState(
    available: Boolean,
    diagnostics: HealthConnectDiagnostics,
    askCardDismissed: Boolean,
): HealthConnectAccessCardState {
    if (!available || diagnostics.availability != HealthConnectAvailability.Available) {
        return HealthConnectAccessCardState.Hidden
    }
    val summary = summarizeHealthConnectPermissions(diagnostics)
    return when {
        !summary.isKnown -> HealthConnectAccessCardState.Hidden
        summary.allGranted -> HealthConnectAccessCardState.Hidden
        summary.partiallyGranted -> HealthConnectAccessCardState.PartialRow(
            grantedCount = summary.grantedCount,
            requestedCount = summary.requestedCount,
        )
        summary.noneGranted -> if (askCardDismissed) {
            HealthConnectAccessCardState.Hidden
        } else {
            HealthConnectAccessCardState.FullAskCard
        }
        else -> HealthConnectAccessCardState.Hidden
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthSettingsSheet(
    onDismiss: () -> Unit,
    onOpenHealthConnectPermissions: (() -> Unit)? = null,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val connection = store.health
    val diagnostics = healthState.diagnostics
    val availability = connection.availability
    val settings = store.log.health ?: HealthSettings()
    var askCardDismissed by rememberSaveable { mutableStateOf(false) }

    val openPermissionsScreen: () -> Unit = {
        if (onOpenHealthConnectPermissions != null) {
            onOpenHealthConnectPermissions()
        } else {
            openHealthConnectPermissions(context)
        }
    }

    val permissionSummary = summarizeHealthConnectPermissions(diagnostics)
    val accessCardState = resolveHealthConnectAccessCardState(
        available = connection.available,
        diagnostics = diagnostics,
        askCardDismissed = askCardDismissed,
    )

    DisposableEffect(lifecycleOwner, connection, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    connection.refreshStatusOnResume(store)
                    if (BuildConfig.DEBUG) {
                        connection.refreshTypeSummaries()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val dateTimeFormatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
    }
    val dateOnlyFormatter = remember {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
        containerColor = Brand.canvas,
        topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "Health Connect",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    navigationIcon = {
                        if (connection.available && settings.importWorkouts) {
                            IconButton(
                                onClick = { scope.launch { connection.refresh(store) } },
                                enabled = !healthState.busy,
                                modifier = Modifier.testTag("syncHealth"),
                            ) {
                                if (healthState.busy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Brand.accent,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Refresh workouts",
                                        tint = Brand.accent,
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("closeHealth"),
                        ) {
                            Text("Done", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Brand.canvas,
                        titleContentColor = Brand.text,
                        actionIconContentColor = Brand.accent,
                    ),
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (accessCardState) {
                    HealthConnectAccessCardState.Hidden -> Unit

                    HealthConnectAccessCardState.FullAskCard -> {
                        // Permission rationale ask card (shown only when 0 of M requested permissions are granted)
                        Panel(
                            padding = 14.dp,
                            modifier = Modifier.testTag("healthRationaleCard"),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Favorite,
                                        contentDescription = null,
                                        tint = Brand.accent,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = "Let Hearth Fit read your health data",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                        modifier = Modifier.testTag("healthRationaleTitle"),
                                    )
                                }
                                val onboardingState = LocalOnboardingV2Store.current?.state?.collectAsState()?.value
                                val isOfflineOnly = onboardingState?.shouldSuppressConnectionPrompts == true
                                Text(
                                    text = if (isOfflineOnly) {
                                        "Hearth Fit reads your workouts, sleep, heart rate, HRV, resting heart rate, breathing rate, blood oxygen, wrist temperature, VO2 max, activity, blood pressure, and body measurements from Health Connect. Data stays on this phone. Nothing is sent to a vault. Hearth Fit never writes to Health Connect."
                                    } else {
                                        "Hearth Fit reads your workouts, sleep, heart rate, HRV, resting heart rate, breathing rate, blood oxygen, wrist temperature, VO2 max, activity, blood pressure, and body measurements from Health Connect. Data stays on this phone and syncs end-to-end to your Mac vault once paired and approved. Hearth Fit never writes to Health Connect."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.secondary,
                                    modifier = Modifier.testTag("healthRationaleBody"),
                                )
                                Rule()
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = {
                                            scope.launch { connection.set(HealthScope.read, true, store) }
                                        },
                                        enabled = !healthState.busy,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("healthRationaleContinue"),
                                    ) {
                                        Text(
                                            text = "Continue",
                                            fontWeight = FontWeight.SemiBold,
                                            color = Brand.accent,
                                        )
                                    }
                                    TextButton(
                                        onClick = { askCardDismissed = true },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("healthRationaleNotNow"),
                                    ) {
                                        Text(
                                            text = "Not now",
                                            fontWeight = FontWeight.Medium,
                                            color = Brand.secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is HealthConnectAccessCardState.PartialRow -> {
                        Panel(
                            padding = 14.dp,
                            modifier = Modifier.testTag("healthPermissionsPartialRow"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Favorite,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "${accessCardState.grantedCount} of ${accessCardState.requestedCount} allowed",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular,
                                    color = Brand.text,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("healthPermissionsPartialCount"),
                                )
                                TextButton(
                                    onClick = openPermissionsScreen,
                                    enabled = !healthState.busy,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("healthPermissionsPartialReview"),
                                ) {
                                    Text(
                                        text = "Review",
                                        fontWeight = FontWeight.SemiBold,
                                        color = Brand.accent,
                                    )
                                }
                            }
                        }
                    }
                }

                if (connection.available) {
                    // Section 1: Track with your fitness app + reminder
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FitnessCenter,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = "Track with your fitness app",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                            }
                            Text(
                                text = "Record your workout in Google Fit, Pixel Watch, Samsung Health, or any app connected to Health Connect. Log your sets here. Hearth Fit never writes to Health Connect.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Brand.secondary,
                            )
                            Rule()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Remind me to track",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = settings.remindToTrack != false,
                                    onCheckedChange = { connection.setReminder(it, store) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Brand.onAccent,
                                        checkedTrackColor = Brand.accent,
                                    ),
                                    modifier = Modifier.testTag("healthReminder"),
                                )
                            }
                        }
                    }

                    // Section 2: From Health Connect (read-only import, metrics, recovery)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("From Health Connect")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 44.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Import workout history",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = settings.importWorkouts,
                                        enabled = !(healthState.busy && !settings.importWorkouts),
                                        onCheckedChange = { enabled ->
                                            scope.launch { connection.set(HealthScope.read, enabled, store) }
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Brand.onAccent,
                                            checkedTrackColor = Brand.accent,
                                        ),
                                        modifier = Modifier.testTag("healthImport"),
                                    )
                                }

                                if (settings.importWorkouts) {
                                    if (healthState.readPrompt == WorkoutReadPrompt.needed) {
                                        Rule()
                                        TextButton(
                                            onClick = {
                                                scope.launch { connection.set(HealthScope.read, true, store) }
                                            },
                                            enabled = !healthState.busy,
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("healthRequestAgain"),
                                        ) {
                                            Text(
                                                text = "Connect / Review workout access",
                                                fontWeight = FontWeight.SemiBold,
                                                color = Brand.accent,
                                            )
                                        }
                                    }

                                    Rule()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Text(
                                                text = "Workout metrics",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                color = Brand.text,
                                            )
                                            Text(
                                                text = "Show heart rate and active energy when shared.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Brand.secondary,
                                            )
                                        }
                                        Switch(
                                            checked = settings.includeMetrics == true,
                                            enabled = !(healthState.busy && settings.includeMetrics != true),
                                            onCheckedChange = { enabled ->
                                                scope.launch { connection.set(HealthScope.metrics, enabled, store) }
                                            },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Brand.onAccent,
                                                checkedTrackColor = Brand.accent,
                                            ),
                                            modifier = Modifier.testTag("healthMetrics"),
                                        )
                                    }

                                    Rule()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Text(
                                                text = "Use for recovery",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                color = Brand.text,
                                            )
                                            Text(
                                                text = "Use activity for muscle estimates. Training days you label in Journal also guide which workout comes next.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Brand.secondary,
                                            )
                                        }
                                        Switch(
                                            checked = settings.useForRecovery,
                                            onCheckedChange = { connection.setRecovery(it, store) },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Brand.onAccent,
                                                checkedTrackColor = Brand.accent,
                                            ),
                                            modifier = Modifier.testTag("healthRecovery"),
                                        )
                                    }
                                }

                                val primaryIssue = healthState.readingIssue ?: diagnostics.inlineReason
                                primaryIssue?.let { IssueRow(it, testTag = "healthInlineIssue") }
                                healthState.metricsIssue?.takeIf { it != primaryIssue }?.let { IssueRow(it) }
                                healthState.reviewIssue?.takeIf { it != primaryIssue }?.let { IssueRow(it) }
                            }
                        }
                        Text(
                            text = if (settings.importWorkouts) {
                                "Pull down in Journal or tap Refresh to check for new workouts. Turning import off hides Health Connect workouts and their reviews."
                            } else {
                                "Bring your workouts into Journal to add a training day, rate effort and mark sore muscles."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }

                    // Section 2b: Read-only 26-permission breakdown
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Read permissions")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                val granted = diagnostics.grantedPermissions
                                val requested = diagnostics.requestedPermissions
                                val allPermissions = HealthConnectReadSet.ALL_26_READ_PERMISSIONS.toList()
                                val summaryText = if (permissionSummary.isKnown) {
                                    "${permissionSummary.grantedCount} of ${permissionSummary.requestedCount}"
                                } else {
                                    "Checking…"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("healthPermissionsSummary"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Granted",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = summaryText,
                                        style = MaterialTheme.typography.bodyMedium.tabular,
                                        color = if (permissionSummary.allGranted) Brand.success else Brand.secondary,
                                        modifier = Modifier.testTag("healthPermissionsSummaryCount"),
                                    )
                                }
                                Rule()
                                allPermissions.forEach { permission ->
                                    val isRoute = permission == HealthConnectReadSet.READ_EXERCISE_ROUTES
                                    val isGranted = permission in granted
                                    val isUnavailable = !isRoute &&
                                        !isGranted &&
                                        requested.isNotEmpty() &&
                                        permission !in requested
                                    val statusText = when {
                                        isRoute -> "Foreground consent per workout"
                                        isGranted -> "Granted"
                                        isUnavailable -> "Unavailable on device"
                                        else -> "Permission off"
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = if (isGranted) {
                                                Icons.Rounded.CheckCircle
                                            } else {
                                                Icons.Rounded.RadioButtonUnchecked
                                            },
                                            contentDescription = statusText,
                                            tint = if (isGranted) Brand.success else Brand.secondary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = HealthConnectReadSet.displayName(permission),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = statusText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isGranted) Brand.success else Brand.secondary,
                                        )
                                    }
                                }
                                if (permissionSummary.missingCount > 0) {
                                    Rule()
                                    TextButton(
                                        onClick = {
                                            if (permissionSummary.partiallyGranted) {
                                                openPermissionsScreen()
                                            } else {
                                                scope.launch { connection.set(HealthScope.read, true, store) }
                                            }
                                        },
                                        enabled = !healthState.busy,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("healthGrantPermissions"),
                                    ) {
                                        Text(
                                            text = if (permissionSummary.partiallyGranted) {
                                                "Review permissions"
                                            } else {
                                                "Grant read permissions"
                                            },
                                            fontWeight = FontWeight.SemiBold,
                                            color = Brand.accent,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Section 2c: Debug-only Health Connect Data View (Issue #68 criterion 6; zero health values logged)
                    if (BuildConfig.DEBUG) {
                        val summaries = healthState.typeSummaries
                        val localDateFormatter = remember {
                            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel("Health Connect data (debug)")
                            Panel(
                                padding = 14.dp,
                                modifier = Modifier.testTag("healthDebugDataView"),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val withDataCount = summaries.count {
                                            it.status == HealthConnectTypeStatus.Granted && it.recordCount > 0
                                        }
                                        Text(
                                            text = if (summaries.isEmpty()) {
                                                "Data inventory"
                                            } else {
                                                "$withDataCount of ${summaries.size} types with data"
                                            },
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Brand.text,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = {
                                                scope.launch { connection.refreshTypeSummaries() }
                                            },
                                            enabled = !healthState.busy,
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("healthDebugRefreshInventory"),
                                        ) {
                                            Text(
                                                text = "Refresh data inventory",
                                                fontWeight = FontWeight.SemiBold,
                                                color = Brand.accent,
                                            )
                                        }
                                    }
                                    if (summaries.isEmpty()) {
                                        Rule()
                                        Text(
                                            text = "No data inventory loaded yet. Tap Refresh data inventory.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                        )
                                    } else {
                                        summaries.forEach { summary ->
                                            Rule()
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("healthDebugType.${summary.typeKey}"),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = summary.displayName,
                                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                                        color = Brand.text,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Text(
                                                        text = summary.statusLabel,
                                                        style = MaterialTheme.typography.labelSmall.tabular,
                                                        color = when {
                                                            summary.status == HealthConnectTypeStatus.Granted && summary.recordCount > 0 -> Brand.success
                                                            summary.status == HealthConnectTypeStatus.ReadError -> Brand.caution
                                                            else -> Brand.secondary
                                                        },
                                                    )
                                                }
                                                val dateRange = formatDebugDateRange(
                                                    first = summary.firstDate,
                                                    last = summary.lastDate,
                                                    formatter = localDateFormatter,
                                                )
                                                if (dateRange != null) {
                                                    Text(
                                                        text = dateRange,
                                                        style = MaterialTheme.typography.labelSmall.tabular,
                                                        color = Brand.secondary,
                                                    )
                                                }
                                                if (summary.sources.isNotEmpty()) {
                                                    Text(
                                                        text = "Sources: ${summary.sources.joinToString(", ")}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = Brand.secondary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Section 3: Workout history status
                    val lastRead = healthState.lastRead
                    if (settings.importWorkouts && lastRead != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            IndexLabel("Workout history")
                            Panel(padding = 14.dp) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val count = healthState.workouts.size
                                    val hasReadFailure = healthState.readingIssue != null ||
                                        diagnostics.failureKind == HealthConnectFailureKind.ReadError ||
                                        diagnostics.failureKind == HealthConnectFailureKind.PermissionMissing
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("healthImportedCount"),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Imported", style = MaterialTheme.typography.bodyMedium, color = Brand.text)
                                        Spacer(modifier = Modifier.weight(1f))
                                        Text(
                                            text = when {
                                                hasReadFailure -> "Read error"
                                                count == 0 -> "Connected · 0 workouts found"
                                                else -> "$count ${if (count == 1) "workout" else "workouts"}"
                                            },
                                            style = MaterialTheme.typography.bodyMedium.tabular,
                                            color = if (hasReadFailure) Brand.caution else Brand.secondary,
                                        )
                                    }
                                    Rule()
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Last checked", style = MaterialTheme.typography.bodyMedium, color = Brand.text)
                                        Spacer(modifier = Modifier.weight(1f))
                                        Text(
                                            text = dateTimeFormatter.format(lastRead),
                                            style = MaterialTheme.typography.bodyMedium.tabular,
                                            color = Brand.secondary,
                                        )
                                    }
                                    val first = healthState.earliestReadDate
                                    if (diagnostics.historyPermissionMissing) {
                                        Rule()
                                        Text(
                                            text = formatHealthConnectFailure(HealthConnectFailureKind.HistoryPermissionMissing),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.caution,
                                            modifier = Modifier.testTag("healthReadLimit"),
                                        )
                                    } else if (first != null) {
                                        Rule()
                                        Text(
                                            text = "Reading workouts since ${dateOnlyFormatter.format(first)}. Check Health Connect permissions to adjust historical access.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                            modifier = Modifier.testTag("healthReadLimit"),
                                        )
                                    }
                                    if (healthState.workouts.isEmpty() && !hasReadFailure) {
                                        Rule()
                                        Text(
                                            text = "Connected · 0 workouts found in the readable window.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Brand.secondary,
                                            modifier = Modifier.testTag("healthNoWorkouts"),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Section 4: Privacy & access
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        IndexLabel("Privacy & access")
                        Panel(padding = 14.dp) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Health Connect workouts stay in memory. Your reviews of imported workouts stay on this device. Both are excluded from exports.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                Rule()
                                Text(
                                    text = "To change access, open Health Connect in Android Settings → App permissions → Hearth Fit.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                TextButton(
                                    onClick = { openHealthConnectSettings(context) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("openHealthConnectSettings"),
                                ) {
                                    Text(
                                        text = "Open Health Connect settings",
                                        fontWeight = FontWeight.SemiBold,
                                        color = Brand.accent,
                                    )
                                }
                            }
                        }
                    }
                } else if (availability == HealthConnectAvailability.UpdateRequired) {
                    Panel(
                        padding = 14.dp,
                        modifier = Modifier.testTag("healthUpdateRequired"),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    tint = Brand.caution,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = diagnostics.inlineReason
                                        ?: formatHealthConnectFailure(HealthConnectFailureKind.UpdateRequired),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.text,
                                )
                            }
                            TextButton(
                                onClick = { openHealthConnectPlayStore(context) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("openHealthConnectUpdate"),
                            ) {
                                Text(
                                    text = "Update Health Connect",
                                    fontWeight = FontWeight.SemiBold,
                                    color = Brand.accent,
                                )
                            }
                        }
                    }
                } else {
                    Panel(padding = 14.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = if (availability == HealthConnectAvailability.Error) {
                                        Icons.Outlined.ErrorOutline
                                    } else {
                                        Icons.Outlined.Info
                                    },
                                    contentDescription = null,
                                    tint = if (availability == HealthConnectAvailability.Error) Brand.caution else Brand.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = if (availability == HealthConnectAvailability.Error) {
                                        diagnostics.inlineReason ?: "Health Connect client initialization failed."
                                    } else {
                                        "Health Connect is not installed or unavailable on this device. You can still log every set in Hearth Fit."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.text,
                                    modifier = Modifier.testTag("healthInlineIssue"),
                                )
                            }
                            if (availability == HealthConnectAvailability.Error) {
                                TextButton(
                                    onClick = { openHealthConnectSettings(context) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 44.dp)
                                        .testTag("openHealthConnectSettings"),
                                ) {
                                    Text(
                                        text = "Open Health Connect settings",
                                        fontWeight = FontWeight.SemiBold,
                                        color = Brand.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
}

@Composable
private fun IssueRow(
    message: String,
    testTag: String? = null,
) {
    Rule()
    Row(
        modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = Brand.caution,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = Brand.caution,
        )
    }
}

/**
 * Keep access optional. A successful request doesn't tell us whether there are
 * any workouts we can read.
 */
@Composable
fun SetupHealthCheck(
    method: TrainingMethod,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()
    val scope = rememberCoroutineScope()
    val largeType = LocalDensity.current.fontScale > 1.3f
    val lifecycleOwner = LocalLifecycleOwner.current

    val connection = store.health
    val enabled = store.log.health?.importWorkouts == true
    val needsAction = !enabled || healthState.readPrompt == WorkoutReadPrompt.needed

    DisposableEffect(lifecycleOwner, connection, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { connection.checkSetupAccess(store) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        scope.launch { connection.checkSetupAccess(store) }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val dateOnlyFormatter = remember {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
    }

    val readingIssue = healthState.readingIssue
    val reviewIssue = healthState.reviewIssue
    val statusText = when {
        healthState.busy -> "Checking workout access…"
        readingIssue != null -> readingIssue
        !enabled -> when (healthState.readPrompt) {
            WorkoutReadPrompt.needed -> "Optional · Android will ask to read workouts"
            WorkoutReadPrompt.unnecessary -> "Import is off · No new prompt expected"
            else -> "Optional · Read workouts from Health Connect"
        }
        healthState.readPrompt == WorkoutReadPrompt.needed -> "Review workout access to resume import"
        healthState.lastRead == null -> "Workout access hasn’t been checked yet"
        healthState.workouts.isEmpty() -> "No workouts visible"
        else -> {
            val count = healthState.workouts.size
            "$count ${if (count == 1) "workout" else "workouts"} visible · Read only"
        }
    }

    val detailText = when {
        enabled && !needsAction && !healthState.busy && (healthState.workouts.isEmpty() || readingIssue != null) ->
            "Your history may be empty or access may be off. Check Health Connect → App permissions → Hearth Fit. You can finish setup either way."
        enabled && reviewIssue != null -> reviewIssue
        enabled && healthState.workouts.isNotEmpty() ->
            if (store.log.health?.useForRecovery == false) {
                "Review workouts in Journal. Using them for planning is off in Options."
            } else {
                "Use your training days to guide the plan. You can edit reviews in Journal."
            }
        else -> "Record in Google Fit, Pixel Watch, Samsung Health, or any Health Connect app. Hearth Fit only reads workouts. You can connect later."
    }

    if (connection.available) {
        Panel(padding = 14.dp, modifier = modifier) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Health Connect",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    if (healthState.busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Brand.accent,
                        )
                    }
                }

                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = Brand.text,
                    modifier = Modifier.testTag("setup.healthStatus"),
                )

                val first: Instant? = healthState.earliestReadDate
                if (enabled && first != null && healthState.readingIssue == null) {
                    Text(
                        text = "History starts ${dateOnlyFormatter.format(first)}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.text,
                        modifier = Modifier.testTag("setup.healthLimit"),
                    )
                }

                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                    modifier = Modifier.testTag("setup.healthDetail"),
                )

                val actionButton: @Composable () -> Unit = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                if (needsAction) {
                                    connection.set(HealthScope.read, true, store)
                                } else {
                                    connection.checkSetupAccess(store)
                                }
                            }
                        },
                        enabled = !healthState.busy,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 44.dp)
                            .testTag("setup.healthAction"),
                    ) {
                        Icon(
                            imageVector = if (needsAction) Icons.Rounded.AddCircleOutline else Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = Brand.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (needsAction) {
                                if (enabled) "Review access" else "Connect"
                            } else {
                                "Check again"
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Brand.accent,
                        )
                    }
                }

                if (largeType) {
                    Column {
                        actionButton()
                        HealthButton(compact = true, showOptions = true)
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        actionButton()
                        HealthButton(compact = true, showOptions = true)
                    }
                }

                val workout = store.setupStrengthWorkout
                if (workout != null) {
                    Rule()
                    SetupStrengthReview(workout = workout, method = method)
                }
            }
        }
    } else {
        Row(
            modifier = modifier.testTag("setup.healthUnavailable"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = Brand.secondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Health Connect is unavailable. You can still log every set.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
    }
}

@Composable
fun HealthButton(
    compact: Boolean = false,
    showOptions: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val healthState by store.health.state.collectAsState()

    val diagnostics = healthState.diagnostics
    val subtitle = when {
        store.health.availability == HealthConnectAvailability.UpdateRequired -> "Update required"
        store.health.availability == HealthConnectAvailability.NotInstalled -> "Not installed"
        store.health.availability == HealthConnectAvailability.Error -> "Read error"
        healthState.readingIssue != null ||
            healthState.reviewIssue != null ||
            diagnostics.failureKind == HealthConnectFailureKind.ReadError -> "Read error"
        store.log.health?.importWorkouts == true &&
            (diagnostics.failureKind == HealthConnectFailureKind.PermissionMissing ||
                healthState.readPrompt == WorkoutReadPrompt.needed) -> "Permission missing"
        store.log.health?.importWorkouts == true -> {
            val count = healthState.workouts.size
            if (count == 0) "Connected · 0 workouts found" else "$count imported · Read only"
        }
        diagnostics.grantedPermissions.isNotEmpty() -> {
            val count = healthState.workouts.size
            if (count == 0) "Connected · 0 workouts found" else "$count imported · Read only"
        }
        else -> "Import workouts to review in Journal"
    }

    val handleClick: () -> Unit = {
        if (onClick != null) {
            onClick()
        } else {
            actions.openHealthSettings()
        }
    }

    if (compact) {
        TextButton(
            onClick = handleClick,
            modifier = modifier
                .defaultMinSize(minHeight = 44.dp)
                .testTag("healthConnectButton"),
        ) {
            Icon(
                imageVector = if (showOptions) Icons.Rounded.Tune else Icons.Rounded.Favorite,
                contentDescription = null,
                tint = Brand.accent,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (showOptions) "Options" else "Health Connect",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.accent,
            )
        }
    } else {
        val iconShape = remember { PlateShape(7.dp) }
        Panel(
            modifier = modifier
                .testTag("healthConnectButton")
                .clickable(role = Role.Button, onClick = handleClick),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(iconShape)
                        .background(Brand.accent.copy(alpha = 0.12f), iconShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = Brand.accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "Health Connect",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }
                if (healthState.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Brand.accent,
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = Brand.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private fun formatDebugDateRange(
    first: LocalDate?,
    last: LocalDate?,
    formatter: DateTimeFormatter,
): String? = when {
    first != null && last != null && first != last ->
        "${formatter.format(first)} – ${formatter.format(last)}"
    first != null -> formatter.format(first)
    last != null -> formatter.format(last)
    else -> null
}

private fun openHealthConnectPlayStore(context: Context) {
    val opened = runCatching {
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=com.google.android.apps.healthdata"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(marketIntent)
        true
    }.getOrDefault(false)

    if (!opened) {
        runCatching {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
        }
    }
}

internal fun buildHealthConnectPermissionsIntent(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Intent = if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    Intent(ACTION_MANAGE_HEALTH_PERMISSIONS).apply {
        putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
} else {
    Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS).apply {
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

internal fun openHealthConnectPermissions(context: Context) {
    val opened = runCatching {
        context.startActivity(buildHealthConnectPermissionsIntent(context))
        true
    }.getOrDefault(false)

    if (!opened) {
        openHealthConnectSettings(context)
    }
}

private fun openHealthConnectSettings(context: Context) {
    val opened = runCatching {
        val intent = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    if (!opened) {
        runCatching {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(fallback)
        }
    }
}
