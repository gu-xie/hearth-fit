package app.hearthfit.android.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.live.LiveAccess
import app.hearthfit.android.ui.LocalAppActions
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalOnboardingV2Store
import app.hearthfit.android.ui.LocalWorkoutStore
import app.hearthfit.android.ui.components.EquipmentGlyph
import app.hearthfit.android.ui.components.RatingControls
import app.hearthfit.android.ui.components.displayLabel
import app.hearthfit.android.ui.motion.WatchExerciseButton
import app.hearthfit.android.ui.rememberStoreRevision
import app.hearthfit.android.ui.setup.StrengthProfileSheet
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.LocalAppAppearanceStore
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SectionHeading
import app.hearthfit.android.ui.theme.WrapRow
import app.hearthfit.android.ui.theme.tabular
import app.hearthfit.android.ui.week.MethodPickerSheet
import app.hearthfit.android.ui.week.SplitMark
import app.hearthfit.core.Equipment
import app.hearthfit.core.Exercise
import app.hearthfit.core.GenerationVariability
import app.hearthfit.core.Gym
import app.hearthfit.core.HealthConnectAvailability
import app.hearthfit.core.HealthConnectFailureKind
import app.hearthfit.core.LoadRange
import app.hearthfit.core.WorkoutReadPrompt
import app.hearthfit.core.LoadingScheme
import app.hearthfit.core.LogImportPreview
import app.hearthfit.core.Preference
import app.hearthfit.core.RestActivityStatus
import app.hearthfit.core.RestAlertAuthorization
import app.hearthfit.core.TrainingError
import app.hearthfit.core.TrainingGoal
import app.hearthfit.core.TrainingGroup
import app.hearthfit.core.TrainingLog
import app.hearthfit.core.graphemeCount
import app.hearthfit.core.TrainingSetup
import app.hearthfit.core.WeightUnit
import app.hearthfit.core.defaultScheme
import app.hearthfit.core.formatLoadLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    val liveAccess = LocalLiveAccess.current
    val actions = LocalAppActions.current
    val onboardingStore = LocalOnboardingV2Store.current
    val context = LocalContext.current
    rememberStoreRevision(store)

    val liveConfigured by liveAccess.configuredFlow.collectAsState()
    val liveCacheExpired by liveAccess.isCacheExpiredFlow.collectAsState()
    val liveMetadata by liveAccess.metadataFlow.collectAsState()
    val restAlertState by store.restAlerts.state.collectAsState()
    val restActivityState by store.restActivity.state.collectAsState()
    val healthState by store.health.state.collectAsState()
    val accountManager = remember(context) {
        (context.applicationContext as? HearthFitApplication)?.accountConnectionManager
    }
    val accountState = accountManager?.state?.collectAsState()?.value

    var showMethodPicker by remember { mutableStateOf(false) }
    var showDaysMenu by remember { mutableStateOf(false) }
    var pendingDays by remember { mutableStateOf<Int?>(null) }
    var showStrengthProfile by remember { mutableStateOf(false) }
    var showPreferences by remember { mutableStateOf(false) }
    var editingGym by remember { mutableStateOf<Gym?>(null) }
    var pendingImport by remember { mutableStateOf<LogImportPreview?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var confirmResetAll by remember { mutableStateOf(false) }

    val hasActive = store.log.active != null
    val currentDays = store.log.trainingDaysPerWeek ?: store.log.method.days.size

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(Brand.canvas),
            containerColor = Brand.canvas,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "Training settings",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("settings.done"),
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
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                AppearanceSettingsSection()

                LocalAppAppearanceStore.current?.let { preferences ->
                    val blocked by preferences.blockScreenshots.collectAsState()
                    Panel(padding = 0.dp) {
                        SettingsToggleRow(
                            title = "Block screenshots",
                            checked = blocked,
                            tag = "settings.blockScreenshots",
                            onCheckedChange = preferences::setBlockScreenshots,
                        )
                    }
                }

                // Section 0: Account & Mac Vault
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Account & Mac Vault")
                    Panel(padding = 0.dp) {
                        val accountStatusLabel = when {
                            accountState == null -> "Set up"
                            accountState.pendingPeerApprovals.isNotEmpty() ->
                                "${accountState.pendingPeerApprovals.size} to approve"
                            accountState.phase is AccountPairingPhase.AwaitingApproval -> "Waiting for approval"
                            accountState.phase is AccountPairingPhase.VaultChangedConfirmation -> "Vault changed"
                            accountState.sessionExpired -> "Sign in again"
                            accountState.isPaired && accountState.isSignedIn ->
                                accountState.pairedVault?.vaultName ?: "Connected"
                            accountState.isPaired -> "Paired manually"
                            accountState.phase is AccountPairingPhase.NoVaultLinked -> "Link Mac first"
                            accountState.isSignedIn -> accountState.signedInUser?.email ?: "Signed in"
                            else -> "Not signed in"
                        }
                        SettingsNavRow(
                            icon = Icons.Rounded.AccountCircle,
                            title = "Account & Mac Vault",
                            trailingText = accountStatusLabel,
                            tag = "settings.vaultAccount",
                            onClick = { actions.openVaultAccount() },
                        )
                        if (accountState == null || !accountState.isSignedIn) {
                            Rule()
                            SettingsActionRow(
                                icon = Icons.Rounded.AccountCircle,
                                title = "Sign in with Google",
                                tint = Brand.accent,
                                tag = "settings.signInGoogle",
                                onClick = { actions.startGoogleSignIn() },
                            )
                        }
                    }
                    Text(
                        text = "Sign in with Google to find your linked Mac vault automatically with end-to-end encryption. Offline workouts and manual pairing still work without signing in.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                // Section 1: Training
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Training")
                    Panel(padding = 0.dp) {
                        // Training split
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .testTag("settingsMethod")
                                .clickable(enabled = !hasActive, role = Role.Button) {
                                    showMethodPicker = true
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SplitMark(method = store.log.method)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = store.log.method.rawValue,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "Training split · Next up is ${store.nextDay.shortTitle.lowercase()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = Brand.secondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        Rule()

                        // Days per week
                        Box(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .alpha(if (hasActive) 0.5f else 1f)
                                    .testTag("trainingDays")
                                    .clickable(enabled = !hasActive, role = Role.Button) {
                                        showDaysMenu = true
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Days per week",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "$currentDays · ${TrainingSetup.method(currentDays).rawValue}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.accent,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showDaysMenu,
                                onDismissRequest = { showDaysMenu = false },
                                containerColor = Brand.surface,
                            ) {
                                TrainingSetup.dayOptions.forEach { days ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "$days · ${TrainingSetup.method(days).rawValue}",
                                                color = if (days == currentDays) Brand.accent else Brand.text,
                                                fontWeight = if (days == currentDays) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            showDaysMenu = false
                                            if (store.hasCustomizedDraft &&
                                                TrainingSetup.method(days) != store.log.method
                                            ) {
                                                pendingDays = days
                                            } else {
                                                store.setTrainingDays(days)
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        Rule()

                        // Strength profile
                        SettingsNavRow(
                            icon = Icons.Rounded.FitnessCenter,
                            title = "Strength profile",
                            trailingText = if (store.log.strengthProfile == null) "Optional" else null,
                            tag = "strengthProfile",
                            onClick = { showStrengthProfile = true },
                        )

                        Rule()

                        // Exercise preferences
                        SettingsNavRow(
                            icon = Icons.Outlined.ThumbUp,
                            title = "Exercise preferences",
                            trailingText = null,
                            tag = "settings.preferences",
                            onClick = { showPreferences = true },
                        )

                        Rule()

                        // Training goal
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Training goal",
                                style = MaterialTheme.typography.bodyLarge,
                                color = Brand.text,
                            )
                            SingleChoiceSegmentedButtonRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("goalPicker"),
                            ) {
                                TrainingGoal.entries.forEachIndexed { idx, goal ->
                                    SegmentedButton(
                                        selected = store.log.effectiveGoal == goal,
                                        onClick = { store.setGoal(goal) },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = idx,
                                            count = TrainingGoal.entries.size,
                                        ),
                                        colors = SegmentedButtonDefaults.colors(
                                            activeContainerColor = Brand.accent,
                                            activeContentColor = Brand.onAccent,
                                            inactiveContainerColor = Brand.raised,
                                            inactiveContentColor = Brand.text,
                                            activeBorderColor = Brand.accent,
                                            inactiveBorderColor = Brand.separator,
                                        ),
                                    ) {
                                        Text(goal.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }

                        Rule()

                        // Workout variety
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Workout variety",
                                style = MaterialTheme.typography.bodyLarge,
                                color = Brand.text,
                            )
                            val currentVariety = store.log.variability ?: GenerationVariability.balanced
                            SingleChoiceSegmentedButtonRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("variabilityPicker"),
                            ) {
                                GenerationVariability.entries.forEachIndexed { idx, option ->
                                    SegmentedButton(
                                        selected = currentVariety == option,
                                        onClick = { store.setVariability(option) },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = idx,
                                            count = GenerationVariability.entries.size,
                                        ),
                                        colors = SegmentedButtonDefaults.colors(
                                            activeContainerColor = Brand.accent,
                                            activeContentColor = Brand.onAccent,
                                            inactiveContainerColor = Brand.raised,
                                            inactiveContentColor = Brand.text,
                                            activeBorderColor = Brand.accent,
                                            inactiveBorderColor = Brand.separator,
                                        ),
                                    ) {
                                        Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }

                        Rule()

                        // Start with shown weights
                        SettingsToggleRow(
                            title = "Start with shown weights",
                            checked = store.log.startWithSuggestions == true,
                            tag = "startWithSuggestions",
                            onCheckedChange = { value ->
                                store.save { it.copy(startWithSuggestions = value) }
                            },
                        )

                        Rule()

                        // Anchor heavy barbell first
                        SettingsToggleRow(
                            title = "Anchor heavy barbell first",
                            checked = store.log.effectiveAnchorHeavyBarbellFirst,
                            tag = "anchorHeavyBarbellFirst",
                            onCheckedChange = { store.setAnchorHeavyBarbellFirst(it) },
                        )
                    }

                    val anchorNote = if (store.log.effectiveAnchorHeavyBarbellFirst) {
                        "Regular sessions start with a heavy barbell lift when your gym, exclusions and time allow."
                    } else {
                        "Barbell anchor is off — plans order lifts by preferences and muscle recovery."
                    }
                    val varietySummary = (store.log.variability ?: GenerationVariability.balanced).summary
                    Text(
                        text = "${store.log.effectiveGoal.summary}. $varietySummary. $anchorNote",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                // Section 2: Live Coach
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Panel(padding = 0.dp) {
                        SettingsNavRow(
                            icon = Icons.Rounded.GraphicEq,
                            title = "Live Coach",
                            trailingText = when {
                                liveCacheExpired -> "Reconnect vault"
                                liveConfigured && !liveMetadata.last4.isNullOrEmpty() -> "Set · ••••${liveMetadata.last4}"
                                liveConfigured -> "Key saved"
                                else -> "Off"
                            },
                            tag = "liveSettings",
                            onClick = { actions.openLiveSettings() },
                        )
                    }
                    Text(
                        text = "Optional voice controls with your own Google Gemini key.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                // Section 3: Gym profiles
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Gym profiles")
                    Panel(padding = 0.dp) {
                        store.log.gyms.forEachIndexed { idx, gym ->
                            if (idx > 0) Rule()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .testTag("settings.gym.${gym.name}")
                                    .clickable(enabled = !hasActive, role = Role.Button) {
                                        editingGym = gym
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = gym.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Brand.text,
                                    modifier = Modifier.weight(1f),
                                )
                                if (gym.id == store.log.selectedGymID) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Active gym",
                                        tint = Brand.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Brand.secondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Rule()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .alpha(if (hasActive) 0.5f else 1f)
                                .testTag("settings.addGym")
                                .clickable(enabled = !hasActive, role = Role.Button) {
                                    editingGym = Gym(name = "", equipment = emptySet())
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Add gym",
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                color = Brand.accent,
                            )
                        }
                    }
                }

                // Section 4: Rest timer
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Rest timer")
                    Panel(padding = 0.dp) {
                        SettingsToggleRow(
                            title = "Rest completion alert",
                            checked = store.log.effectiveRestAlertsEnabled,
                            tag = "restAlertsToggle",
                            onCheckedChange = { store.setRestAlertsEnabled(it) },
                        )
                        if (store.log.effectiveRestAlertsEnabled &&
                            restAlertState.status == RestAlertAuthorization.notDetermined
                        ) {
                            Rule()
                            SettingsActionRow(
                                icon = Icons.Outlined.NotificationsActive,
                                title = "Allow rest notifications",
                                tint = Brand.accent,
                                tag = "allowRestNotifications",
                                onClick = {
                                    store.requestRestNotifications()
                                },
                            )
                        }
                        if (restActivityState.status == RestActivityStatus.disabledByUser) {
                            Rule()
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Live rest notifications are turned off for Hearth Fit in Android Settings.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                TextButton(onClick = { openNotificationSettings(context) }) {
                                    Text("Open Settings", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                                }
                            }
                        }
                        if (store.log.effectiveRestAlertsEnabled &&
                            restAlertState.status == RestAlertAuthorization.denied
                        ) {
                            Rule()
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Notifications are turned off for Hearth Fit in Android Settings.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                TextButton(onClick = { openNotificationSettings(context) }) {
                                    Text("Open Settings", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                                }
                            }
                        }
                    }
                    Text(
                        text = "Get a tap when rest ends in the app. Allow notifications for an alert when your phone is locked or you’re in another app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                // Section 5: Your data
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Your data")
                    Panel(padding = 0.dp) {
                        val hcDiagnostics = healthState.diagnostics
                        val healthSummary = when {
                            store.health.availability == HealthConnectAvailability.UpdateRequired -> "Update required"
                            store.health.availability == HealthConnectAvailability.NotInstalled -> "Not installed"
                            store.health.availability == HealthConnectAvailability.Error -> "Read error"
                            healthState.readingIssue != null ||
                                hcDiagnostics.failureKind == HealthConnectFailureKind.ReadError -> "Read error"
                            store.log.health?.importWorkouts == true &&
                                (hcDiagnostics.failureKind == HealthConnectFailureKind.PermissionMissing ||
                                    healthState.readPrompt == WorkoutReadPrompt.needed) -> "Permission needed"
                            store.log.health?.importWorkouts == true -> "${healthState.workouts.size} imported"
                            hcDiagnostics.grantedPermissions.isNotEmpty() -> "${healthState.workouts.size} imported"
                            else -> "Off"
                        }
                        SettingsNavRow(
                            icon = Icons.Rounded.Favorite,
                            title = "Health Connect",
                            trailingText = healthSummary,
                            tag = "settings.healthConnect",
                            onClick = { actions.openHealthSettings() },
                        )
                        Rule()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = Brand.secondary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Saved on this device",
                                style = MaterialTheme.typography.bodyLarge,
                                color = Brand.text,
                            )
                        }
                        Rule()
                        SettingsActionRow(
                            icon = Icons.Rounded.Upload,
                            title = "Export training log as JSON",
                            tint = Brand.accent,
                            tag = "settings.exportJson",
                            onClick = { actions.exportJsonBackup() },
                        )
                        Rule()
                        SettingsActionRow(
                            icon = Icons.Rounded.TableChart,
                            title = "Export sets (CSV)",
                            tint = Brand.accent,
                            tag = "settings.exportCsv",
                            onClick = { actions.exportCsvSets() },
                        )
                        Rule()
                        SettingsActionRow(
                            icon = Icons.Rounded.Download,
                            title = "Import training log (JSON)",
                            tint = Brand.accent,
                            enabled = !hasActive,
                            tag = "settings.importJson",
                            onClick = {
                                actions.pickImportJson { bytes ->
                                    try {
                                        pendingImport = store.inspectImport(bytes)
                                    } catch (e: Throwable) {
                                        importError = e.message
                                            ?: TrainingError.incompatibleFile.errorDescription
                                    }
                                }
                            },
                        )
                    }
                    Text(
                        text = if (hasActive) {
                            "Finish your active workout before importing. CSV exports include local sets only."
                        } else {
                            "Exports exclude Health Connect workouts and their private reviews."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                // Section 6: Training setup & reset
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Training setup & reset")
                    Panel(padding = 0.dp) {
                        SettingsActionRow(
                            icon = Icons.Rounded.Replay,
                            title = "Customize training",
                            tint = Brand.accent,
                            enabled = !hasActive,
                            tag = "settings.customizeTraining",
                            onClick = {
                                onDismiss()
                                actions.openCustomizeTraining()
                            },
                        )
                        Rule()
                        SettingsActionRow(
                            icon = Icons.Outlined.DeleteOutline,
                            title = "Reset app & clear local data",
                            tint = Brand.danger,
                            enabled = !hasActive,
                            tag = "settings.reset",
                            onClick = { confirmResetAll = true },
                        )
                    }
                    Text(
                        text = "Customize training edits your profile, schedule, gym, and strength benchmarks while keeping your workouts and account state. Resetting erases all local data on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }

        if (showPreferences) {
            Surface(modifier = Modifier.fillMaxSize(), color = Brand.canvas) {
                ExercisePreferencesSheet(
                    onDismiss = { showPreferences = false },
                    onCloseAll = {
                        showPreferences = false
                        onDismiss()
                    },
                )
            }
        }

        val gymToEdit = editingGym
        if (gymToEdit != null) {
            Surface(modifier = Modifier.fillMaxSize(), color = Brand.canvas) {
                SettingsGymEditorSheet(
                    initialGym = gymToEdit,
                    onDismiss = { editingGym = null },
                )
            }
        }

        val preview = pendingImport
        if (preview != null) {
            Surface(modifier = Modifier.fillMaxSize(), color = Brand.canvas) {
                ImportPreviewSheet(
                    preview = preview,
                    onDismiss = { pendingImport = null },
                )
            }
        }
    }

    if (showMethodPicker) {
        MethodPickerSheet(onDismiss = { showMethodPicker = false })
    }

    val daysToConfirm = pendingDays
    if (daysToConfirm != null) {
        AlertDialog(
            onDismissRequest = { pendingDays = null },
            containerColor = Brand.surface,
            title = { Text("Change today’s workout?", color = Brand.text) },
            text = {
                Text(
                    "This replaces today’s edits. Your saved routines and history stay unchanged.",
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDays = null
                        store.setTrainingDays(daysToConfirm)
                    },
                ) {
                    Text(
                        "Switch to ${TrainingSetup.method(daysToConfirm).rawValue}",
                        color = Brand.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDays = null }) {
                    Text("Keep current workout", color = Brand.accent)
                }
            },
        )
    }

    if (showStrengthProfile) {
        StrengthProfileSheet(onDismiss = { showStrengthProfile = false })
    }

    val err = importError
    if (err != null) {
        AlertDialog(
            onDismissRequest = { importError = null },
            containerColor = Brand.surface,
            title = { Text("Couldn’t import log", color = Brand.text) },
            text = { Text(err, color = Brand.secondary) },
            confirmButton = {
                TextButton(onClick = { importError = null }) {
                    Text("OK", color = Brand.accent)
                }
            },
        )
    }

    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            containerColor = Brand.surface,
            title = { Text("Reset app & clear local data?", color = Brand.text) },
            text = {
                Text(
                    "This erases local workouts, reviews, gyms, routines, settings and the Live Coach key on this device. Health Connect stays unchanged.",
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmResetAll = false
                        LiveAccess.clearAll(context)
                        val removed = liveAccess.forget()
                        liveAccess.refresh()
                        if (!removed) {
                            store.message = "Couldn’t remove your Live key. Unlock this device and try again."
                            return@TextButton
                        }
                        if (store.resetAllLocalData()) {
                            onboardingStore?.resetForAppReset()
                            onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("confirmResetAllData"),
                ) {
                    Text("Reset everything", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) {
                    Text("Cancel", color = Brand.accent)
                }
            },
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    trailingText: String?,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Brand.accent,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        if (trailingText != null) {
            Text(
                text = trailingText,
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = Brand.secondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    tint: Color,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = tint,
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = Brand.text,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Brand.onAccent,
                checkedTrackColor = Brand.accent,
            ),
            modifier = Modifier.testTag(tag),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportPreviewSheet(
    preview: LogImportPreview,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    var replaceError by remember { mutableStateOf<String?>(null) }

    BackHandler(onBack = onDismiss)
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .systemBarsPadding(),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Import training log",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    navigationIcon = {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("cancelImport"),
                        ) {
                            Text("Cancel", color = Brand.secondary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Brand.canvas,
                        titleContentColor = Brand.text,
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
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                IndexLabel("Backup summary")
                Panel(padding = 0.dp) {
                    SummaryRow("Gyms", preview.gymCount.toString())
                    Rule()
                    SummaryRow("Workouts", preview.workoutCount.toString())
                    Rule()
                    SummaryRow("Logged sets", preview.setCount.toString())
                    Rule()
                    SummaryRow("Saved routines", preview.routineCount.toString())
                    Rule()
                    SummaryRow("Preferences", preview.preferenceCount.toString())
                    Rule()
                    SummaryRow("Strength profile", if (preview.hasStrengthProfile) "Included" else "None")
                    if (preview.hasActiveWorkout) {
                        Rule()
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FitnessCenter,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Includes an active workout that will resume on Today.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                            )
                        }
                    }
                }

                Text(
                    text = "Importing replaces your current local log. Export a backup first if you want to keep your current data. Import clears private reviews of Health Connect workouts and turns off Health Connect access in Hearth Fit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                val shape = remember { PlateShape(8.dp) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 46.dp)
                        .testTag("confirmImport")
                        .clip(shape)
                        .background(Brand.danger, shape)
                        .clickable(role = Role.Button) {
                            if (store.applyImport(preview)) {
                                onDismiss()
                            } else {
                                replaceError = store.message ?: "Couldn’t replace your local log."
                            }
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Replace local log",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.onAccent,
                    )
                }
            }
        }

    val err = replaceError
    if (err != null) {
        AlertDialog(
            onDismissRequest = { replaceError = null },
            containerColor = Brand.surface,
            title = { Text("Couldn’t import log", color = Brand.text) },
            text = { Text(err, color = Brand.secondary) },
            confirmButton = {
                TextButton(onClick = { replaceError = null }) {
                    Text("OK", color = Brand.accent)
                }
            },
        )
    }
}

@Composable
private fun SummaryRow(title: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = Brand.text, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge.tabular, color = Brand.secondary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExercisePreferencesSheet(
    onDismiss: () -> Unit,
    onCloseAll: () -> Unit = onDismiss,
) {
    val store = LocalWorkoutStore.current
    val actions = LocalAppActions.current
    rememberStoreRevision(store)
    val largeType = LocalDensity.current.fontScale > 1.3f

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<Preference?>(null) }
    var selectedExercise by remember { mutableStateOf<Exercise?>(null) }

    val matches = remember(store.log.preferences, search, filter) {
        Exercise.entries.filter { lift ->
            val pref = store.log.preferences[lift] ?: Preference.neutral
            (filter == null || filter == pref) && lift.matchesLibrarySearch(search)
        }
    }

    BackHandler(onBack = onDismiss)
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .systemBarsPadding()
            .imePadding(),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Exercise preferences",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    navigationIcon = {
                        TextButton(onClick = onDismiss) {
                            Text("Back", color = Brand.accent)
                        }
                    },
                    actions = {
                        TextButton(onClick = onCloseAll) {
                            Text("Done", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Brand.canvas,
                        titleContentColor = Brand.text,
                    ),
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = search,
                            onValueChange = { search = it },
                            placeholder = {
                                Text("Exercise, muscle or equipment", color = Brand.secondary)
                            },
                            leadingIcon = {
                                Icon(Icons.Rounded.Search, contentDescription = null, tint = Brand.secondary)
                            },
                            trailingIcon = if (search.isNotEmpty()) {
                                {
                                    IconButton(onClick = { search = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = Brand.secondary)
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Brand.surface,
                                unfocusedContainerColor = Brand.surface,
                                focusedBorderColor = Brand.accent,
                                unfocusedBorderColor = Brand.separator,
                                focusedTextColor = Brand.text,
                                unfocusedTextColor = Brand.text,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("preferences.search"),
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .testTag("filterRatings"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val options = listOf(
                                null to "All exercises",
                                Preference.preferred to Preference.preferred.displayLabel,
                                Preference.less to Preference.less.displayLabel,
                                Preference.excluded to "Excluded",
                                Preference.neutral to Preference.neutral.displayLabel,
                            )
                            options.forEach { (pref, label) ->
                                FilterChip(
                                    selected = filter == pref,
                                    onClick = { filter = pref },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Brand.accent,
                                        selectedLabelColor = Brand.onAccent,
                                        containerColor = Brand.surface,
                                        labelColor = Brand.text,
                                    ),
                                )
                            }
                        }

                        Text(
                            text = "Tap a picture to watch a rep. Thumbs change how often a lift appears. Tap the name to add a note, change loading scheme, or exclude it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                }

                if (matches.isEmpty()) {
                    item {
                        Text(
                            text = "No exercises match this search or filter.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.secondary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }

                TrainingGroup.entries.forEach { group ->
                    val lifts = matches.filter { it.muscle.group == group }
                    if (lifts.isNotEmpty()) {
                        item(key = "header_${group.rawValue}") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IndexLabel(group.rawValue, tint = Brand.color(group))
                                Rule(modifier = Modifier.weight(1f))
                            }
                        }

                        items(lifts, key = { it.rawValue }) { lift ->
                            val current = store.log.preferences[lift] ?: Preference.neutral
                            val note = store.log.preferenceNotes?.get(lift)
                            val customScheme = store.log.loadingSchemes?.get(lift)

                            Panel(padding = 10.dp) {
                                val controls: @Composable () -> Unit = {
                                    if (current == Preference.excluded) {
                                        TextButton(
                                            onClick = { store.setPreference(Preference.neutral, lift) },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 44.dp)
                                                .testTag("restore.${lift.rawValue}"),
                                        ) {
                                            Text("Restore", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                                        }
                                    } else {
                                        RatingControls(
                                            exercise = lift,
                                            current = current,
                                            onChange = { store.setPreference(it, lift) },
                                        )
                                    }
                                }

                                val titleBlock: @Composable (Modifier) -> Unit = { mod ->
                                    Column(
                                        modifier = mod
                                            .defaultMinSize(minHeight = 44.dp)
                                            .testTag("preferenceEditor.${lift.rawValue}")
                                            .clickable(role = Role.Button) { selectedExercise = lift },
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = lift.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                color = Brand.text,
                                            )
                                            if (lift.isCore) {
                                                val tint = Brand.color(lift.muscle.group)
                                                Text(
                                                    text = "Core",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = tint,
                                                    modifier = Modifier
                                                        .background(tint.copy(alpha = 0.14f), PlateShape(3.dp))
                                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (customScheme != null) {
                                            Text(
                                                text = customScheme.label,
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                                color = Brand.accent,
                                            )
                                        }
                                        if (note != null) {
                                            Text(
                                                text = note,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Brand.secondary,
                                            )
                                        }
                                    }
                                }

                                if (largeType) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            WatchExerciseButton(exercise = lift) {
                                                actions.openExerciseGuide(lift)
                                            }
                                            titleBlock(Modifier.weight(1f))
                                        }
                                        controls()
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        WatchExerciseButton(exercise = lift) {
                                            actions.openExerciseGuide(lift)
                                        }
                                        titleBlock(Modifier.weight(1f))
                                        controls()
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.size(16.dp)) }
            }
        }

    val editing = selectedExercise
    if (editing != null) {
        ExercisePreferenceEditorSheet(
            exercise = editing,
            onDismiss = { selectedExercise = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExercisePreferenceEditorSheet(
    exercise: Exercise,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    rememberStoreRevision(store)
    val current = store.log.preferences[exercise] ?: Preference.neutral
    val originalNote = store.log.preferenceNotes?.get(exercise) ?: ""
    val currentScheme = store.log.loadingScheme(exercise)
    val defaultScheme = exercise.defaultScheme(forGoal = store.log.effectiveGoal)

    var note by remember(exercise, originalNote) { mutableStateOf(originalNote) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun savePreference(pref: Preference) {
        if (store.setPreference(pref, exercise, note)) {
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Brand.canvas,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Brand.separator) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = exercise.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) {
                    Text("Close", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                }
            }

            // Preference & note
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IndexLabel("Preference · ${current.displayLabel}")
                Panel(padding = 12.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        RatingControls(
                            exercise = exercise,
                            current = current,
                            labeled = true,
                            onChange = { pref ->
                                if (note.graphemeCount() <= TrainingLog.noteLimit) {
                                    savePreference(pref)
                                }
                            },
                        )
                        OutlinedTextField(
                            value = note,
                            onValueChange = { note = it },
                            placeholder = { Text("Note (optional)", color = Brand.secondary) },
                            minLines = 1,
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Brand.canvas,
                                unfocusedContainerColor = Brand.canvas,
                                focusedBorderColor = Brand.accent,
                                unfocusedBorderColor = Brand.separator,
                                focusedTextColor = Brand.text,
                                unfocusedTextColor = Brand.text,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("preferenceNote"),
                        )
                        if (note.graphemeCount() > TrainingLog.noteLimit) {
                            Text(
                                text = TrainingError.noteTooLong.errorDescription,
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.danger,
                            )
                        } else if (note != originalNote) {
                            TextButton(
                                onClick = { savePreference(current) },
                                modifier = Modifier.testTag("savePreferenceNote"),
                            ) {
                                Text("Save note", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                            }
                        }
                    }
                }
                Text(
                    text = if (current == Preference.excluded) {
                        "Excluded from all new plans. Tap Exclude again to restore."
                    } else {
                        "Tap again to clear. Exclude keeps it out of future plans."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }

            // Per-exercise loading scheme override
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IndexLabel("Loading scheme")
                Panel(padding = 0.dp) {
                    LoadingScheme.entries.forEachIndexed { idx, scheme ->
                        if (idx > 0) Rule()
                        val selected = currentScheme == scheme
                        val isDefault = scheme == defaultScheme
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("loadingScheme.${scheme.rawValue}")
                                .clickable(role = Role.Button) {
                                    store.setLoadingScheme(scheme, exercise)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = scheme.label,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                    )
                                    if (isDefault) {
                                        Text(
                                            text = "Default",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Brand.secondary,
                                        )
                                    }
                                }
                                Text(
                                    text = scheme.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                            Icon(
                                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                                contentDescription = null,
                                tint = if (selected) Brand.accent else Brand.control,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsGymEditorSheet(
    initialGym: Gym,
    onDismiss: () -> Unit,
) {
    val store = LocalWorkoutStore.current
    var gym by remember(initialGym) { mutableStateOf(initialGym) }
    var otherUnits by remember(initialGym) { mutableStateOf<Gym?>(null) }
    var presetsOpen by remember { mutableStateOf(false) }
    var editingInventory by remember { mutableStateOf<Equipment?>(null) }

    val availableCount = remember(gym, store.log.preferences) {
        Exercise.entries.count { gym.supports(it) && store.log.preferences[it] != Preference.excluded }
    }
    val tileShape = remember { PlateShape(7.dp) }

    fun switchUnits(unit: WeightUnit) {
        if (unit == gym.unit) return
        val previous = gym
        var next = gym.withSwitchedUnit(unit)
        val saved = otherUnits
        if (saved != null && saved.unit == unit) {
            next = next.restoringRanges(saved)
        }
        gym = next
        otherUnits = previous
    }

    BackHandler(onBack = onDismiss)
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas)
            .systemBarsPadding()
            .imePadding(),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Equipment",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                    navigationIcon = {
                        TextButton(onClick = onDismiss) {
                            Text("Cancel", color = Brand.secondary)
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                val cleaned = gym.copy(name = gym.name.trim())
                                val change = store.gymChange(cleaned)
                                val saved = if (change != null) {
                                    store.applyGymChange(change, change.preview(store.log))
                                } else {
                                    store.choose(cleaned)
                                }
                                if (saved) onDismiss()
                            },
                            enabled = gym.isValid,
                            modifier = Modifier.testTag("saveGym"),
                        ) {
                            Text(
                                text = "Save",
                                fontWeight = FontWeight.SemiBold,
                                color = if (gym.isValid) Brand.accent else Brand.control,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Brand.canvas,
                        titleContentColor = Brand.text,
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
                // Name + units
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = gym.name,
                            onValueChange = { gym = gym.copy(name = it) },
                            placeholder = { Text("Gym name", color = Brand.secondary) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Brand.surface,
                                unfocusedContainerColor = Brand.surface,
                                focusedBorderColor = Brand.accent,
                                unfocusedBorderColor = Brand.separator,
                                focusedTextColor = Brand.text,
                                unfocusedTextColor = Brand.text,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("gymNameField"),
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.width(120.dp)) {
                            WeightUnit.entries.forEachIndexed { idx, unit ->
                                SegmentedButton(
                                    selected = gym.unit == unit,
                                    onClick = { switchUnits(unit) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = idx,
                                        count = WeightUnit.entries.size,
                                    ),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = Brand.accent,
                                        activeContentColor = Brand.onAccent,
                                        inactiveContainerColor = Brand.surface,
                                        inactiveContentColor = Brand.text,
                                        activeBorderColor = Brand.accent,
                                        inactiveBorderColor = Brand.separator,
                                    ),
                                ) {
                                    Text(unit.rawValue)
                                }
                            }
                        }
                    }
                    Text(
                        text = if (otherUnits == null) {
                            "Select what you have. Tap the weights on a selected item to fine-tune them."
                        } else {
                            "Check the weights in ${gym.unit.rawValue} before saving. Switch back to restore your previous values."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                }

                // Count + presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "$availableCount exercises",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold).tabular,
                            color = Brand.text,
                            modifier = Modifier.testTag("availableExercises"),
                        )
                        Text(
                            text = if (gym.equipment.isEmpty()) "Bodyweight only" else "${gym.equipment.size} selected + bodyweight",
                            style = MaterialTheme.typography.bodySmall,
                            color = Brand.secondary,
                        )
                    }
                    Box {
                        TextButton(
                            onClick = { presetsOpen = true },
                            modifier = Modifier.testTag("gymPresets"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Layers,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Presets", fontWeight = FontWeight.SemiBold, color = Brand.accent)
                        }
                        DropdownMenu(
                            expanded = presetsOpen,
                            onDismissRequest = { presetsOpen = false },
                            containerColor = Brand.surface,
                        ) {
                            val presets = listOf(
                                "Full gym" to Equipment.entries.toSet(),
                                "Home gym" to setOf(
                                    Equipment.dumbbells,
                                    Equipment.bench,
                                    Equipment.kettlebell,
                                    Equipment.resistanceBand,
                                ),
                                "Barbell setup" to setOf(
                                    Equipment.barbell,
                                    Equipment.rack,
                                    Equipment.bench,
                                    Equipment.pullUpBar,
                                ),
                                "Bodyweight only" to emptySet(),
                            )
                            presets.forEach { (label, items) ->
                                DropdownMenuItem(
                                    text = { Text(label, color = Brand.text) },
                                    onClick = {
                                        gym = gym.copy(equipment = items)
                                        presetsOpen = false
                                    },
                                )
                            }
                        }
                    }
                }

                GymEquipmentGroup(
                    title = "Free weights",
                    items = listOf(
                        Equipment.dumbbells,
                        Equipment.barbell,
                        Equipment.kettlebell,
                        Equipment.bench,
                        Equipment.rack,
                        Equipment.pullUpBar,
                        Equipment.dipBar,
                    ),
                    gym = gym,
                    tileShape = tileShape,
                    onToggle = { item ->
                        gym = gym.copy(
                            equipment = if (item in gym.equipment) gym.equipment - item else gym.equipment + item,
                        )
                    },
                    onEditInventory = { editingInventory = it },
                )

                GymEquipmentGroup(
                    title = "Bands & cables",
                    items = listOf(Equipment.resistanceBand, Equipment.lowCable, Equipment.highCable),
                    note = "Choose both cables for an adjustable pulley with a straight bar.",
                    gym = gym,
                    tileShape = tileShape,
                    onToggle = { item ->
                        gym = gym.copy(
                            equipment = if (item in gym.equipment) gym.equipment - item else gym.equipment + item,
                        )
                    },
                    onEditInventory = { editingInventory = it },
                )

                GymEquipmentGroup(
                    title = "Upper body machines",
                    items = listOf(
                        Equipment.chestPressMachine,
                        Equipment.latPulldownMachine,
                        Equipment.rowMachine,
                    ),
                    gym = gym,
                    tileShape = tileShape,
                    onToggle = { item ->
                        gym = gym.copy(
                            equipment = if (item in gym.equipment) gym.equipment - item else gym.equipment + item,
                        )
                    },
                    onEditInventory = { editingInventory = it },
                )

                GymEquipmentGroup(
                    title = "Lower body machines",
                    items = listOf(
                        Equipment.legPressMachine,
                        Equipment.legExtensionMachine,
                        Equipment.legCurlMachine,
                    ),
                    gym = gym,
                    tileShape = tileShape,
                    onToggle = { item ->
                        gym = gym.copy(
                            equipment = if (item in gym.equipment) gym.equipment - item else gym.equipment + item,
                        )
                    },
                    onEditInventory = { editingInventory = it },
                )

                Text(
                    text = "Saving selects this gym. Your past workouts keep their equipment and weights.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }

    val inventoryItem = editingInventory
    if (inventoryItem != null) {
        GymInventoryDialog(
            item = inventoryItem,
            gym = gym,
            onSave = { updated ->
                gym = updated
                editingInventory = null
            },
            onDismiss = { editingInventory = null },
        )
    }
}

@Composable
private fun GymEquipmentGroup(
    title: String,
    items: List<Equipment>,
    gym: Gym,
    tileShape: PlateShape,
    onToggle: (Equipment) -> Unit,
    onEditInventory: (Equipment) -> Unit,
    note: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeading(title)
            Spacer(modifier = Modifier.weight(1f))
            IndexLabel("${items.count { it in gym.equipment }} / ${items.size}")
        }
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = Brand.secondary)
        }
        items.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { item ->
                    val on = item in gym.equipment
                    val tint = if (on) Brand.accent else Brand.secondary
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(tileShape)
                            .background(if (on) Brand.accent.copy(alpha = 0.085f) else Brand.surface, tileShape)
                            .border(
                                width = 1.dp,
                                color = if (on) Brand.accent.copy(alpha = 0.65f) else Brand.separator,
                                shape = tileShape,
                            ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Checkbox) { onToggle(item) }
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                            ) {
                                EquipmentGlyph(item = item, color = tint, modifier = Modifier.size(32.dp))
                                Spacer(modifier = Modifier.weight(1f))
                                Icon(
                                    imageVector = if (on) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                        }
                        val rawRange = if (on) gym.inventory(item) else null
                        if (rawRange != null) {
                            val range = if (item == Equipment.barbell) gym.barbellRange else rawRange
                            Rule()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .testTag("inventory.${item.rawValue}")
                                    .clickable(role = Role.Button) { onEditInventory(item) }
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val summary = range.shortSummary(gym.unit)
                                Text(
                                    text = if (item == Equipment.dumbbells && gym.singleDumbbell == true) {
                                        "1 · $summary"
                                    } else {
                                        summary
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular,
                                    color = Brand.accent,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Brand.accent,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun GymInventoryDialog(
    item: Equipment,
    gym: Gym,
    onSave: (Gym) -> Unit,
    onDismiss: () -> Unit,
) {
    val currentRange = gym.inventory(item) ?: return
    var minText by remember(item, currentRange) { mutableStateOf(currentRange.minimum.formatLoadLabel()) }
    var incText by remember(item, currentRange) { mutableStateOf(currentRange.increment.formatLoadLabel()) }
    var maxText by remember(item, currentRange) { mutableStateOf(currentRange.maximum.formatLoadLabel()) }
    var singleDumbbell by remember(gym) { mutableStateOf(gym.singleDumbbell == true) }
    var selectedPlates by remember(gym) { mutableStateOf(gym.effectiveBarPlates.toSet()) }

    val parsedMin = minText.trim().toDoubleOrNull()
    val parsedInc = incText.trim().toDoubleOrNull()
    val parsedMax = maxText.trim().toDoubleOrNull()
    val candidateRange = if (parsedMin != null && parsedInc != null && parsedMax != null) {
        LoadRange(minimum = parsedMin, increment = parsedInc, maximum = parsedMax)
    } else {
        null
    }
    val platesValid = item != Equipment.barbell || selectedPlates.isNotEmpty()
    val valid = candidateRange?.isValid == true && platesValid

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Brand.surface,
        title = { Text("${item.label} (${gym.unit.rawValue})", color = Brand.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = minText,
                    onValueChange = { minText = it },
                    label = { Text(if (item == Equipment.barbell) "Bar weight" else "Minimum") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = incText,
                    onValueChange = { incText = it },
                    label = { Text("Increment") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = maxText,
                    onValueChange = { maxText = it },
                    label = { Text("Maximum") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (item == Equipment.dumbbells) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Single dumbbell only", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(
                            checked = singleDumbbell,
                            onCheckedChange = { singleDumbbell = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Brand.onAccent,
                                checkedTrackColor = Brand.accent,
                            ),
                        )
                    }
                }
                if (item == Equipment.barbell) {
                    Text("Plates per side", style = MaterialTheme.typography.labelMedium, color = Brand.secondary)
                    WrapRow(spacing = 6.dp, lineSpacing = 6.dp) {
                        Gym.selectableBarPlates(gym.unit).forEach { plate ->
                            val active = plate in selectedPlates
                            FilterChip(
                                selected = active,
                                onClick = {
                                    selectedPlates = if (active) selectedPlates - plate else selectedPlates + plate
                                },
                                label = { Text(plate.formatLoadLabel()) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Brand.accent,
                                    selectedLabelColor = Brand.onAccent,
                                ),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val range = candidateRange ?: return@TextButton
                    var updated = gym.withInventory(range, item)
                    if (item == Equipment.dumbbells) {
                        updated = updated.copy(singleDumbbell = if (singleDumbbell) true else null)
                    }
                    if (item == Equipment.barbell) {
                        val normalized = Gym.normalizeBarPlates(selectedPlates.toList())
                        updated = updated.copy(barPlates = normalized, barPlatePairs = null)
                    }
                    if (updated.isValid) onSave(updated)
                },
                enabled = valid,
            ) {
                Text("Save", fontWeight = FontWeight.SemiBold, color = if (valid) Brand.accent else Brand.control)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Brand.secondary)
            }
        },
    )
}

private fun LoadRange.shortSummary(unit: WeightUnit): String {
    val upper = load(lastIndex)
    val label = if (lastIndex == 0) {
        minimum.formatLoadLabel()
    } else {
        "${minimum.formatLoadLabel()}–${upper.formatLoadLabel()}"
    }
    return "$label ${unit.rawValue}"
}

private fun openNotificationSettings(context: Context) {
    val opened = runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    if (!opened) {
        runCatching {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        }
    }
}
