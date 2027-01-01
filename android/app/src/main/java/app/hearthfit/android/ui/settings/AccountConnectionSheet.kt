package app.hearthfit.android.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.account.AccountConnectionManager
import app.hearthfit.android.account.AccountConnectionUiState
import app.hearthfit.android.account.AccountDeviceView
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.account.ChromeCustomTabsAuthLauncher
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalOnboardingV2Store
import app.hearthfit.android.ui.onboarding.OnboardingV2Path
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.tabular
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountConnectionSheet(
    manager: AccountConnectionManager,
    onDismiss: () -> Unit,
) {
    val state by manager.state.collectAsState()
    val liveAccess = LocalLiveAccess.current
    val aiKeyLinkNotice by liveAccess.linkNoticeFlow.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onboardingStore = LocalOnboardingV2Store.current
    val onboardingState = onboardingStore?.state?.collectAsState()?.value
    val app = context.applicationContext as? HearthFitApplication
    val isOfflineLinkingLater = onboardingState?.chosenPath == OnboardingV2Path.Offline && !state.isSignedIn
    var offlineHealthGranted by remember(app, isOfflineLinkingLater) { mutableStateOf(false) }
    LaunchedEffect(app, isOfflineLinkingLater) {
        if (isOfflineLinkingLater) offlineHealthGranted = withContext(Dispatchers.IO) {
            runCatching { app?.localHealthStore?.snapshotData()?.consent?.localReadEnabled }.getOrNull() == true
        }
    }

    var alsoSyncOfflineHealth by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmSignOutEverywhere by remember { mutableStateOf(false) }
    var confirmUnlinkVault by remember { mutableStateOf(false) }

    LaunchedEffect(manager) {
        manager.refreshAccountStatus()
    }

    AccountConnectionSheetContent(
        state = state,
        aiKeyLinkNotice = aiKeyLinkNotice,
        isOfflineLinkingLater = isOfflineLinkingLater,
        offlineHealthGranted = offlineHealthGranted,
        alsoSyncOfflineHealth = alsoSyncOfflineHealth,
        onToggleAlsoSyncOfflineHealth = { alsoSyncOfflineHealth = it },
        onDismiss = onDismiss,
        onRefresh = { scope.launch { manager.refreshAccountStatus() } },
        onConnectAgain = { scope.launch { manager.connectAgain() } },
        onSignInWithGoogle = {
            scope.launch {
                if (isOfflineLinkingLater && offlineHealthGranted && alsoSyncOfflineHealth) {
                    withContext(Dispatchers.IO) {
                        app?.localHealthStore?.grantPendingAccountVaultUploadConsent(expectedVaultPubkeyHex = null)
                    }
                }
                manager.startGoogleSignIn(ChromeCustomTabsAuthLauncher(context))
            }
        },
        onRequestSignOut = { confirmSignOut = true },
        onRequestSignOutEverywhere = { confirmSignOutEverywhere = true },
        onRequestUnlinkVault = { confirmUnlinkVault = true },
        onDisconnectManualVault = { manager.disconnectManualVaultLocally() },
        onConfirmSwitchVault = { scope.launch { manager.confirmSwitchToNewVault() } },
        onRetryApproval = { vault ->
            scope.launch { manager.requestApprovalForVault(vault) }
        },
        onRevokeDevice = { device -> scope.launch { manager.revokeOtherDevice(device.deviceId) } },
    )

    if (confirmSignOut) {
        val unsynced = state.unsyncedLocalChangeCount
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            containerColor = Brand.surface,
            title = { Text("Sign out on this phone?", color = Brand.text) },
            text = {
                val body = buildString {
                    if (unsynced > 0) {
                        append(
                            "You have $unsynced unsynced local ${if (unsynced == 1) "change" else "changes"}. ",
                        )
                    }
                    append(
                        "Signing out revokes this phone’s vault pairing when reachable, deletes its account session and vault credentials, and stops sync. Your local workouts and health data stay on this phone and will never upload to another account or vault without your action.",
                    )
                }
                Text(body, color = Brand.secondary)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = false
                        scope.launch {
                            manager.signOut()
                            onboardingStore?.enterOfflineModeAfterSignOut()
                        }
                    },
                    modifier = Modifier.testTag("account.confirmSignOut"),
                ) {
                    Text("Sign out", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) {
                    Text("Cancel", color = Brand.accent)
                }
            },
        )
    }

    if (confirmSignOutEverywhere) {
        AlertDialog(
            onDismissRequest = { confirmSignOutEverywhere = false },
            containerColor = Brand.surface,
            title = { Text("Sign out everywhere?", color = Brand.text) },
            text = {
                Text(
                    "This ends all web and phone sessions for your Hearth Fit account and marks all account-linked phones for revocation at your Mac vault. Manually paired phones are unaffected. Local data stays on each device.",
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOutEverywhere = false
                        scope.launch { manager.signOutEverywhere() }
                    },
                    modifier = Modifier.testTag("account.confirmSignOutEverywhere"),
                ) {
                    Text("Sign out everywhere", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOutEverywhere = false }) {
                    Text("Cancel", color = Brand.accent)
                }
            },
        )
    }

    if (confirmUnlinkVault) {
        AlertDialog(
            onDismissRequest = { confirmUnlinkVault = false },
            containerColor = Brand.surface,
            title = { Text("Unlink Mac vault?", color = Brand.text) },
            text = {
                Text(
                    "Automatic discovery will stop and the web dashboard will show no data. Account-linked phones will stop syncing and will need to pair again. Existing phone and Mac vault data stays where it is.",
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUnlinkVault = false
                        scope.launch { manager.unlinkVault() }
                    },
                    modifier = Modifier.testTag("account.confirmUnlinkVault"),
                ) {
                    Text("Unlink vault", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlinkVault = false }) {
                    Text("Cancel", color = Brand.accent)
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountConnectionSheetContent(
    state: AccountConnectionUiState,
    aiKeyLinkNotice: String? = null,
    isOfflineLinkingLater: Boolean = false,
    offlineHealthGranted: Boolean = false,
    alsoSyncOfflineHealth: Boolean = false,
    onToggleAlsoSyncOfflineHealth: (Boolean) -> Unit = {},
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onConnectAgain: () -> Unit = {},
    onSignInWithGoogle: () -> Unit,
    onRequestSignOut: () -> Unit,
    onRequestSignOutEverywhere: () -> Unit,
    onRequestUnlinkVault: () -> Unit,
    onDisconnectManualVault: () -> Unit,
    onConfirmSwitchVault: () -> Unit,
    onRetryApproval: (app.hearthfit.android.account.VaultSummary) -> Unit,
    onRevokeDevice: (AccountDeviceView) -> Unit,
) {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brand.canvas),
        containerColor = Brand.canvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Account & Mac Vault",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.busy,
                        modifier = Modifier.testTag("account.refresh"),
                    ) {
                        if (state.busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Brand.accent,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh account status",
                                tint = Brand.accent,
                            )
                        }
                    }
                },
                actions = {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("account.done"),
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
            state.revokedNotice?.let { notice ->
                NoticeBanner(
                    icon = Icons.Rounded.WarningAmber,
                    tint = Brand.danger,
                    title = "Phone revoked",
                    message = notice,
                    testTag = "account.revokedBanner",
                )
                if (state.isSignedIn) {
                    MainActionButton(
                        text = "Connect again",
                        onClick = onConnectAgain,
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().testTag("account.connectAgain"),
                    )
                }
            }

            state.errorMessage?.let { err ->
                NoticeBanner(
                    icon = Icons.Rounded.ErrorOutline,
                    tint = Brand.danger,
                    title = "Account notice",
                    message = err,
                    testTag = "account.errorBanner",
                )
            }

            state.statusMessage?.let { msg ->
                NoticeBanner(
                    icon = Icons.Rounded.CheckCircle,
                    tint = Brand.success,
                    title = "Updated",
                    message = msg,
                    testTag = "account.statusBanner",
                )
            }

            aiKeyLinkNotice?.let { notice ->
                NoticeBanner(
                    icon = Icons.Outlined.Key,
                    tint = Brand.accent,
                    title = "Live Coach",
                    message = notice,
                    testTag = "account.aiKeyVaultWinsNotice",
                )
            }

            // Section 1: Google Account
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IndexLabel("Google account")
                Panel(padding = 14.dp) {
                    val user = state.signedInUser
                    if (user == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = "Automatic Mac Vault discovery",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Brand.text,
                            )
                            Text(
                                text = if (isOfflineLinkingLater) {
                                    "Your workouts and settings sync to your Mac vault with end-to-end encryption. If two phones edit the same field, the latest edit wins. Your vault keeps the other value in history."
                                } else {
                                    "Sign in with the Google account you use on your Mac. This phone will find your vault and start encrypted sync automatically."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Brand.secondary,
                                modifier = Modifier.testTag(
                                    if (isOfflineLinkingLater) "account.offlineLinkNotice" else "account.signInHint",
                                ),
                            )
                            if (isOfflineLinkingLater && offlineHealthGranted) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onToggleAlsoSyncOfflineHealth(!alsoSyncOfflineHealth) }
                                        .testTag("account.alsoSyncOfflineHealth"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Checkbox(
                                        checked = alsoSyncOfflineHealth,
                                        onCheckedChange = onToggleAlsoSyncOfflineHealth,
                                    )
                                    Text(
                                        text = "Also sync the health data you’ve allowed.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.text,
                                    )
                                }
                            }
                            MainActionButton(
                                text = "Sign in with Google",
                                onClick = onSignInWithGoogle,
                                enabled = !state.busy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("account.signInGoogle"),
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = if (state.sessionExpired) Brand.caution else Brand.success,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = user.displayName.ifBlank { "Hearth Fit account" },
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = Brand.text,
                                    )
                                    Text(
                                        text = user.email,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Brand.secondary,
                                        modifier = Modifier.testTag("account.userEmail"),
                                    )
                                }
                            }

                            if (state.sessionExpired) {
                                Text(
                                    text = "Session expired. Your encrypted vault sync still works — sign in again to manage your account.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.caution,
                                    modifier = Modifier.testTag("account.sessionExpiredNotice"),
                                )
                                MainActionButton(
                                    text = "Sign in again with Google",
                                    onClick = onSignInWithGoogle,
                                    enabled = !state.busy,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("account.reSignInGoogle"),
                                )
                            }

                            Rule()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(
                                    onClick = onRequestSignOut,
                                    enabled = !state.busy,
                                    modifier = Modifier.testTag("account.signOut"),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.Logout,
                                        contentDescription = null,
                                        tint = Brand.danger,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text("Sign out", color = Brand.danger, fontWeight = FontWeight.Medium)
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                if (!state.sessionExpired) {
                                    TextButton(
                                        onClick = onRequestSignOutEverywhere,
                                        enabled = !state.busy,
                                        modifier = Modifier.testTag("account.signOutEverywhere"),
                                    ) {
                                        Text(
                                            "Sign out everywhere",
                                            color = Brand.secondary,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Section 2: Mac Vault Discovery & Pairing State
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IndexLabel("Mac Vault")
                when (val phase = state.phase) {
                    is AccountPairingPhase.VaultChangedConfirmation -> {
                        VaultChangedConfirmationCard(
                            phase = phase,
                            busy = state.busy,
                            onConfirmSwitch = onConfirmSwitchVault,
                        )
                    }

                    is AccountPairingPhase.NoVaultLinked -> {
                        Panel(padding = 14.dp, modifier = Modifier.testTag("account.noVaultLinked")) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Waiting for your Mac vault",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "Set it up at app.hearthfit.app with the same Google account. This phone will connect automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    TextButton(
                                        onClick = onRefresh,
                                        enabled = !state.busy,
                                        modifier = Modifier.testTag("account.checkAgain"),
                                    ) {
                                        Text("Check again", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }

                    is AccountPairingPhase.ApprovalDenied -> {
                        Panel(padding = 14.dp, modifier = Modifier.testTag("account.approvalDenied")) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Connection declined",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.danger,
                                )
                                Text(
                                    text = "${phase.vault.deviceName} declined this pairing request. This phone remains unpaired and no health data was sent.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                MainActionButton(
                                    text = "Try again",
                                    onClick = { onRetryApproval(phase.vault) },
                                    enabled = !state.busy,
                                    modifier = Modifier.testTag("account.retryApproval"),
                                )
                            }
                        }
                    }

                    is AccountPairingPhase.ApprovalExpired -> {
                        Panel(padding = 14.dp, modifier = Modifier.testTag("account.approvalExpired")) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Connection timed out",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.caution,
                                )
                                Text(
                                    text = "Make sure Hearth Fit Vault is open on your Mac. Your data is still on this phone.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                MainActionButton(
                                    text = "Try again",
                                    onClick = { onRetryApproval(phase.vault) },
                                    enabled = !state.busy,
                                    modifier = Modifier.testTag("account.retryApproval"),
                                )
                            }
                        }
                    }

                    is AccountPairingPhase.AwaitingApproval,
                    AccountPairingPhase.AwaitingBrowserCallback,
                    AccountPairingPhase.ExchangingCode,
                    AccountPairingPhase.DiscoveringVault,
                    AccountPairingPhase.CompletingEnrollment,
                    -> {
                        val statusLabel = when (phase) {
                            is AccountPairingPhase.AwaitingApproval ->
                                if (phase.vaultReachable) "Connecting securely to ${phase.vault.deviceName}…"
                                else "Your Mac vault is offline. Open Hearth Fit Vault on your Mac to connect automatically."
                            AccountPairingPhase.AwaitingBrowserCallback ->
                                "Waiting for Google sign-in in Chrome Custom Tabs…"
                            AccountPairingPhase.ExchangingCode ->
                                "Completing secure sign-in…"
                            AccountPairingPhase.DiscoveringVault ->
                                "Looking for your linked Mac vault…"
                            AccountPairingPhase.CompletingEnrollment ->
                                "Verifying end-to-end encrypted vault key…"
                            else -> ""
                        }
                        Panel(padding = 14.dp) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = Brand.accent,
                                )
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Brand.text,
                                )
                            }
                        }
                    }

                    AccountPairingPhase.Paired,
                    AccountPairingPhase.Idle,
                    -> {
                        val paired = state.pairedVault
                        if (paired != null) {
                            Panel(padding = 14.dp, modifier = Modifier.testTag("account.pairedVaultCard")) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Shield,
                                            contentDescription = null,
                                            tint = Brand.success,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = paired.vaultName ?: "Paired Mac Vault",
                                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = Brand.text,
                                            )
                                            Text(
                                                text = "End-to-end encrypted (E2EE v2) · Key ${paired.vaultFingerprint}",
                                                style = MaterialTheme.typography.bodySmall.tabular,
                                                color = Brand.secondary,
                                                modifier = Modifier.testTag("account.vaultFingerprint"),
                                            )
                                        }
                                    }

                                    if (state.unsyncedLocalChangeCount > 0) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Sync,
                                                contentDescription = null,
                                                tint = Brand.caution,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = "${state.unsyncedLocalChangeCount} local ${if (state.unsyncedLocalChangeCount == 1) "change" else "changes"} queued for sync",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Brand.caution,
                                            )
                                        }
                                    }

                                    Rule()

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (state.isSignedIn && !state.sessionExpired && paired.accountLinked) {
                                            TextButton(
                                                onClick = onRequestUnlinkVault,
                                                enabled = !state.busy,
                                                modifier = Modifier.testTag("account.unlinkVault"),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.LinkOff,
                                                    contentDescription = null,
                                                    tint = Brand.danger,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.size(6.dp))
                                                Text("Unlink vault", color = Brand.danger, fontWeight = FontWeight.Medium)
                                            }
                                        } else if (!paired.accountLinked) {
                                            TextButton(
                                                onClick = onDisconnectManualVault,
                                                enabled = !state.busy,
                                                modifier = Modifier.testTag("account.disconnectManualVault"),
                                            ) {
                                                Text("Disconnect vault", color = Brand.danger, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Panel(padding = 14.dp) {
                                Text(
                                    text = "No Mac vault connected yet. Sign in with the same Google account on both devices.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }
                }
            }

            // Section 3: Other Account-Linked Devices (paired phone remote revocation — spec §8.4)
            val otherDevices = remember(state.accountDevices, state.deviceId) {
                state.accountDevices.filter {
                    it.deviceId != state.deviceId && it.status == "active" && it.revokedAt == null
                }
            }
            if (state.isPaired && otherDevices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Other linked phones")
                    Panel(padding = 0.dp) {
                        otherDevices.forEachIndexed { idx, device ->
                            if (idx > 0) Rule()
                            LinkedPhoneRow(device, state.busy, onRevokeDevice)
                        }
                    }
                }
            }

        }
    }
}

@Composable
internal fun LinkedPhoneRow(device: AccountDeviceView, busy: Boolean, onRevoke: (AccountDeviceView) -> Unit) {
    var confirming by remember(device.id, device.deviceId) { mutableStateOf(false) }
    val model = device.displayName.ifBlank { if (device.ecosystem == "ios") "iPhone" else "Android phone" }
    val id = "Device ID …${device.deviceId.takeLast(4)}"
    val lastSeen = device.lastSeenAt?.let { raw ->
        runCatching {
            val date = Instant.parse(raw).atZone(ZoneId.systemDefault())
            "Last seen " + date.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
        }.getOrNull()
    } ?: "Last seen unavailable"

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Devices, contentDescription = null, tint = Brand.secondary, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(model, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Brand.text)
            Text("$id · $lastSeen", style = MaterialTheme.typography.bodySmall, color = Brand.secondary)
            Text(
                "${device.ecosystem.uppercase()} · Key ${device.devicePubkeyFingerprint}",
                style = MaterialTheme.typography.bodySmall.tabular,
                color = Brand.secondary,
            )
        }
        Box {
            TextButton(
                onClick = { confirming = true },
                enabled = !busy,
                modifier = Modifier.testTag("account.revoke.${device.deviceId}"),
            ) {
                Text("Revoke", color = Brand.danger, fontWeight = FontWeight.SemiBold)
            }
            DropdownMenu(
                expanded = confirming,
                onDismissRequest = { confirming = false },
                containerColor = Brand.surface,
                modifier = Modifier.width(300.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Revoke $model?", color = Brand.text, style = MaterialTheme.typography.titleMedium)
                    Text(id, color = Brand.text)
                    Text(lastSeen, color = Brand.text)
                    if (device.devicePubkeyFingerprint.isNotBlank()) {
                        Text("Key ${device.devicePubkeyFingerprint}", color = Brand.secondary)
                    }
                    Text("The selected phone will stop syncing. Sign in again on that phone to reconnect.", color = Brand.secondary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { confirming = false }) { Text("Cancel", color = Brand.accent) }
                        TextButton(
                            onClick = {
                                confirming = false
                                onRevoke(device)
                            },
                            enabled = !busy,
                            modifier = Modifier.testTag("account.confirmRevokeDevice"),
                        ) {
                            Text("Revoke phone", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultChangedConfirmationCard(
    phase: AccountPairingPhase.VaultChangedConfirmation,
    busy: Boolean,
    onConfirmSwitch: () -> Unit,
) {
    Panel(padding = 14.dp, modifier = Modifier.testTag("account.vaultChangedCard")) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = Brand.caution,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Your account now uses a different vault.",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
            }
            Text(
                text = buildString {
                    append("Sync to your previous vault (${phase.currentVaultName ?: phase.currentVaultFingerprint}) has been paused. ")
                    append("Your account’s primary vault is now ${phase.newVault.deviceName} (${phase.newVaultFingerprint}). ")
                    if (phase.unsyncedChangeCount > 0) {
                        append(
                            "You have ${phase.unsyncedChangeCount} unsynced local ${if (phase.unsyncedChangeCount == 1) "change" else "changes"}; nothing will be sent to the new vault until you confirm the switch.",
                        )
                    } else {
                        append("Confirm below to connect to this vault.")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )
            MainActionButton(
                text = "Switch to ${phase.newVault.deviceName}",
                onClick = onConfirmSwitch,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("account.confirmSwitchVault"),
            )
        }
    }
}

@Composable
private fun NoticeBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    title: String,
    message: String,
    testTag: String,
) {
    Panel(padding = 12.dp, modifier = Modifier.testTag(testTag)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Brand.text,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.secondary,
                )
            }
        }
    }
}
