package app.hearthfit.android.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hearthfit.android.HearthFitApplication
import app.hearthfit.android.account.AccountConnectionManager
import app.hearthfit.android.account.AccountConnectionUiState
import app.hearthfit.android.account.AccountDeviceView
import app.hearthfit.android.account.AccountPairingPhase
import app.hearthfit.android.account.ChromeCustomTabsAuthLauncher
import app.hearthfit.android.account.VaultPendingEnrollmentView
import app.hearthfit.android.ui.LocalLiveAccess
import app.hearthfit.android.ui.LocalOnboardingV2Store
import app.hearthfit.android.ui.onboarding.OnboardingV2Path
import app.hearthfit.android.ui.theme.Brand
import app.hearthfit.android.ui.theme.IndexLabel
import app.hearthfit.android.ui.theme.MainActionButton
import app.hearthfit.android.ui.theme.Panel
import app.hearthfit.android.ui.theme.PlateShape
import app.hearthfit.android.ui.theme.Rule
import app.hearthfit.android.ui.theme.SecureScreenEffect
import app.hearthfit.android.ui.theme.tabular
import kotlinx.coroutines.launch

/**
 * Full-screen sheet for Google account sign-in, automatic Mac Vault discovery,
 * approval matching codes, paired-phone peer approvals, revocation, sign-out,
 * vault switching, unlinking, and manual QR/code fallback (spec §8 & §13).
 *
 * Screenshot policy:
 * - Foreground screenshots are allowed on the normal Account & Vault overview.
 * - `FLAG_SECURE` is applied ONLY via [SecureScreenEffect] while a pairing code
 *   or approval matching code screen is mounted (awaiting approval, peer approval
 *   cards showing matching codes, or manual pairing code entry).
 */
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
    val localHealthStore = (context.applicationContext as? HearthFitApplication)?.localHealthStore
    val isOfflineLinkingLater = onboardingState?.chosenPath == OnboardingV2Path.Offline && !state.isSignedIn
    val offlineHealthGranted = remember(localHealthStore, isOfflineLinkingLater) {
        localHealthStore?.snapshotData()?.consent?.localReadEnabled == true
    }

    var showManualPairing by remember { mutableStateOf(false) }
    var alsoSyncOfflineHealth by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmSignOutEverywhere by remember { mutableStateOf(false) }
    var confirmUnlinkVault by remember { mutableStateOf(false) }
    var pendingRevokeDevice by remember { mutableStateOf<AccountDeviceView?>(null) }

    LaunchedEffect(manager) {
        manager.refreshAccountStatus()
    }

    AccountConnectionSheetContent(
        state = state,
        aiKeyLinkNotice = aiKeyLinkNotice,
        showManualPairing = showManualPairing,
        isOfflineLinkingLater = isOfflineLinkingLater,
        offlineHealthGranted = offlineHealthGranted,
        alsoSyncOfflineHealth = alsoSyncOfflineHealth,
        onToggleAlsoSyncOfflineHealth = { alsoSyncOfflineHealth = it },
        onToggleManualPairing = { showManualPairing = !showManualPairing },
        onDismiss = onDismiss,
        onRefresh = { scope.launch { manager.refreshAccountStatus() } },
        onSignInWithGoogle = {
            if (isOfflineLinkingLater && offlineHealthGranted && alsoSyncOfflineHealth) {
                localHealthStore?.grantPendingAccountVaultUploadConsent(expectedVaultPubkeyHex = null)
            }
            manager.startGoogleSignIn(ChromeCustomTabsAuthLauncher(context))
        },
        onRequestSignOut = { confirmSignOut = true },
        onRequestSignOutEverywhere = { confirmSignOutEverywhere = true },
        onRequestUnlinkVault = { confirmUnlinkVault = true },
        onDisconnectManualVault = { manager.disconnectManualVaultLocally() },
        onConfirmSwitchVault = { scope.launch { manager.confirmSwitchToNewVault() } },
        onCheckApprovalNow = { scope.launch { manager.pollApprovalOnce() } },
        onCancelApproval = { manager.cancelPendingApproval() },
        onRetryApproval = { vault ->
            scope.launch { manager.requestApprovalForVault(vault) }
        },
        onApprovePeer = { req ->
            scope.launch { manager.decidePeerEnrollment(req.requestId, approve = true, matchingCode = req.matchingCode) }
        },
        onDenyPeer = { req ->
            scope.launch { manager.decidePeerEnrollment(req.requestId, approve = false, matchingCode = null) }
        },
        onRequestRevokeDevice = { device -> pendingRevokeDevice = device },
        onParseQrPayload = { raw -> manager.parseManualQrPayload(raw) },
        onSubmitManualPair = { url, code, pubkey ->
            scope.launch {
                val ok = manager.pairManually(url, code, pubkey)
                if (ok) {
                    showManualPairing = false
                }
            }
        },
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

    val revokeTarget = pendingRevokeDevice
    if (revokeTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingRevokeDevice = null },
            containerColor = Brand.surface,
            title = { Text("Revoke ${revokeTarget.displayName.ifBlank { revokeTarget.deviceId }}?", color = Brand.text) },
            text = {
                Text(
                    "This sends an encrypted revocation to your Mac vault. Its next sync will fail, its account session will end, and signing in again will require a new approval.",
                    color = Brand.secondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRevokeDevice = null
                        scope.launch { manager.revokeOtherDevice(revokeTarget.deviceId) }
                    },
                    modifier = Modifier.testTag("account.confirmRevokeDevice"),
                ) {
                    Text("Revoke phone", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRevokeDevice = null }) {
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
    showManualPairing: Boolean,
    isOfflineLinkingLater: Boolean = false,
    offlineHealthGranted: Boolean = false,
    alsoSyncOfflineHealth: Boolean = false,
    onToggleAlsoSyncOfflineHealth: (Boolean) -> Unit = {},
    onToggleManualPairing: () -> Unit,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSignInWithGoogle: () -> Unit,
    onRequestSignOut: () -> Unit,
    onRequestSignOutEverywhere: () -> Unit,
    onRequestUnlinkVault: () -> Unit,
    onDisconnectManualVault: () -> Unit,
    onConfirmSwitchVault: () -> Unit,
    onCheckApprovalNow: () -> Unit,
    onCancelApproval: () -> Unit,
    onRetryApproval: (app.hearthfit.android.account.VaultSummary) -> Unit,
    onApprovePeer: (VaultPendingEnrollmentView) -> Unit,
    onDenyPeer: (VaultPendingEnrollmentView) -> Unit,
    onRequestRevokeDevice: (AccountDeviceView) -> Unit,
    onParseQrPayload: (String) -> app.hearthfit.android.account.ManualPairingQrPayload?,
    onSubmitManualPair: (url: String, code: String, expectedPubkey: String?) -> Unit,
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
                                    "Your workouts and settings on this phone will sync, end-to-end encrypted, to your Mac vault."
                                } else {
                                    "Sign in with Google using Chrome Custom Tabs to find your linked Mac vault automatically and enroll with end-to-end encryption. Offline workouts and manual pairing work without signing in."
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
                                    text = "Session expired. Your encrypted vault sync still works — sign in again to manage your account or approve new phones.",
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
                    is AccountPairingPhase.AwaitingApproval -> {
                        AwaitingApprovalSecureCard(
                            phase = phase,
                            busy = state.busy,
                            onCheckNow = onCheckApprovalNow,
                            onCancel = onCancelApproval,
                        )
                    }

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
                                    text = "Link your Mac vault first",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "Open Hearth Fit on your Mac, choose “Link to Google account”, and confirm in your browser. Then check again here — or use manual QR/code pairing below.",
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
                                    TextButton(
                                        onClick = onToggleManualPairing,
                                        modifier = Modifier.testTag("account.noVaultManualPair"),
                                    ) {
                                        Text("Manual pairing", color = Brand.secondary, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }

                    is AccountPairingPhase.VaultLanOnlyNoRelay -> {
                        Panel(padding = 14.dp, modifier = Modifier.testTag("account.lanOnlyVault")) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Automatic pairing needs the relay",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "${phase.vault.deviceName} is currently set to LAN/Tailscale only. Hearth Fit won’t enable the relay automatically — pair manually over LAN/Tailscale below, or turn on relay sync on your Mac.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                TextButton(onClick = onToggleManualPairing) {
                                    Text("Use manual pairing", color = Brand.accent, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    is AccountPairingPhase.ApprovalDenied -> {
                        Panel(padding = 14.dp, modifier = Modifier.testTag("account.approvalDenied")) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Approval denied",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.danger,
                                )
                                Text(
                                    text = "${phase.vault.deviceName} declined this pairing request. This phone remains unpaired and no health data was sent.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                MainActionButton(
                                    text = "Request approval again",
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
                                    text = "Approval request expired",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Brand.caution,
                                )
                                Text(
                                    text = "The 10-minute approval window ended before it was approved. This phone remains unpaired and no health data was sent.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                                MainActionButton(
                                    text = "Send new approval request",
                                    onClick = { onRetryApproval(phase.vault) },
                                    enabled = !state.busy,
                                    modifier = Modifier.testTag("account.retryApproval"),
                                )
                            }
                        }
                    }

                    AccountPairingPhase.AwaitingBrowserCallback,
                    AccountPairingPhase.ExchangingCode,
                    AccountPairingPhase.DiscoveringVault,
                    AccountPairingPhase.CompletingEnrollment,
                    -> {
                        val statusLabel = when (phase) {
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
                                    text = "Not paired with a Mac vault yet. Sign in with Google above for automatic discovery, or use manual QR/code pairing below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                        }
                    }
                }
            }

            // Section 3: Pending Approvals from Other Phones (paired phones can approve — spec §8.3 step 5)
            if (state.pendingPeerApprovals.isNotEmpty()) {
                PendingPeerApprovalsSecureSection(
                    requests = state.pendingPeerApprovals,
                    busy = state.busy,
                    onApprove = onApprovePeer,
                    onDeny = onDenyPeer,
                )
            }

            // Section 4: Other Account-Linked Devices (paired phone remote revocation — spec §8.4)
            val otherDevices = remember(state.accountDevices, state.deviceId) {
                state.accountDevices.filter { it.deviceId != state.deviceId }
            }
            if (state.isPaired && otherDevices.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IndexLabel("Other linked phones")
                    Panel(padding = 0.dp) {
                        otherDevices.forEachIndexed { idx, device ->
                            if (idx > 0) Rule()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Devices,
                                    contentDescription = null,
                                    tint = Brand.secondary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.displayName.ifBlank { device.deviceId },
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Brand.text,
                                    )
                                    Text(
                                        text = "${device.ecosystem.uppercase()} · Key ${device.devicePubkeyFingerprint}",
                                        style = MaterialTheme.typography.bodySmall.tabular,
                                        color = Brand.secondary,
                                    )
                                }
                                TextButton(
                                    onClick = { onRequestRevokeDevice(device) },
                                    enabled = !state.busy,
                                    modifier = Modifier.testTag("account.revoke.${device.deviceId}"),
                                ) {
                                    Text("Revoke", color = Brand.danger, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            // Section 5: Manual QR / Code Pairing Fallback (spec §6, §13 criterion 11)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IndexLabel("Manual fallback")
                Panel(padding = 14.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 40.dp)
                                .clickable(onClick = onToggleManualPairing)
                                .testTag("account.manualPairingToggle"),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Key,
                                contentDescription = null,
                                tint = Brand.accent,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Manual QR or pairing code",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    color = Brand.text,
                                )
                                Text(
                                    text = "Pair directly over LAN, Tailscale, or relay without a Google account.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Brand.secondary,
                                )
                            }
                            Text(
                                text = if (showManualPairing) "Hide" else "Open",
                                style = MaterialTheme.typography.labelLarge,
                                color = Brand.accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        if (showManualPairing) {
                            Rule()
                            ManualPairingSecurePanel(
                                busy = state.busy,
                                onParseQrPayload = onParseQrPayload,
                                onSubmit = onSubmitManualPair,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Displays the locally computed 6-digit pairing matching code (`XXX-XXX`) while waiting for
 * approval on the Mac vault or an already paired phone.
 *
 * Applies `FLAG_SECURE` strictly while mounted via [SecureScreenEffect] (Android screenshot policy).
 */
@Composable
internal fun AwaitingApprovalSecureCard(
    phase: AccountPairingPhase.AwaitingApproval,
    busy: Boolean,
    onCheckNow: () -> Unit,
    onCancel: () -> Unit,
) {
    SecureScreenEffect(enabled = true)

    Panel(padding = 16.dp, modifier = Modifier.testTag("account.awaitingApprovalCard")) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Approve on ${phase.vault.deviceName}",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Brand.text,
            )

            if (!phase.vaultReachable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PlateShape(cut = 6.dp))
                        .background(Brand.raised)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = Brand.caution,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Can’t reach your Mac vault right now. This request stays pending until it expires — wake your Mac or approve from a paired phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.caution,
                        modifier = Modifier.testTag("account.vaultOfflineNotice"),
                    )
                }
            }

            Text(
                text = "Confirm that this 6-digit security code matches the code shown on your Mac vault or paired phone:",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(PlateShape(cut = 8.dp))
                    .background(Brand.raised)
                    .border(1.dp, Brand.accent, PlateShape(cut = 8.dp))
                    .padding(vertical = 16.dp, horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = phase.matchCode,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 3.sp,
                        ).tabular,
                        color = Brand.accent,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("account.matchCode"),
                    )
                    Text(
                        text = "Vault key ${phase.vaultFingerprint}",
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = Brand.secondary,
                    )
                }
            }

            Text(
                text = "No health data is sent until approved. Screenshots are paused while this pairing code is visible.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.secondary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onCheckNow,
                    enabled = !busy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("account.checkApprovalNow"),
                ) {
                    Text("Check now", color = Brand.accent)
                }
                TextButton(
                    onClick = onCancel,
                    enabled = !busy,
                    modifier = Modifier.testTag("account.cancelApproval"),
                ) {
                    Text("Cancel", color = Brand.secondary)
                }
            }
        }
    }
}

/**
 * Displays pending enrollment requests from other phones so an already-paired Android phone
 * can verify the matching code and approve or deny via E2EE v2 (spec §8.3 step 5).
 *
 * Applies `FLAG_SECURE` strictly while mounted via [SecureScreenEffect].
 */
@Composable
internal fun PendingPeerApprovalsSecureSection(
    requests: List<VaultPendingEnrollmentView>,
    busy: Boolean,
    onApprove: (VaultPendingEnrollmentView) -> Unit,
    onDeny: (VaultPendingEnrollmentView) -> Unit,
) {
    SecureScreenEffect(enabled = true)

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.testTag("account.peerApprovalsSection"),
    ) {
        IndexLabel("Approve new phone")
        requests.forEach { req ->
            Panel(padding = 14.dp, modifier = Modifier.testTag("account.peerApproval.${req.requestId}")) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "${req.displayName} (${req.platform.ifBlank { req.ecosystem }})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Brand.text,
                    )
                    Text(
                        text = "Verify the matching code on the new phone before approving:",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.secondary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(PlateShape(cut = 6.dp))
                            .background(Brand.raised)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = req.matchingCode,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp,
                            ).tabular,
                            color = Brand.accent,
                            modifier = Modifier.testTag("account.peerMatchCode.${req.requestId}"),
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (req.devicePubkeyFingerprint.isNotBlank()) {
                            Text(
                                text = req.devicePubkeyFingerprint,
                                style = MaterialTheme.typography.labelSmall.tabular,
                                color = Brand.secondary,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MainActionButton(
                            text = "Approve",
                            onClick = { onApprove(req) },
                            enabled = !busy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("account.approvePeer.${req.requestId}"),
                        )
                        OutlinedButton(
                            onClick = { onDeny(req) },
                            enabled = !busy,
                            modifier = Modifier.testTag("account.denyPeer.${req.requestId}"),
                        ) {
                            Text("Deny", color = Brand.danger)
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
                            "You have ${phase.unsyncedChangeCount} unsynced local ${if (phase.unsyncedChangeCount == 1) "change" else "changes"}; nothing will be sent to the new vault until you confirm and approve pairing.",
                        )
                    } else {
                        append("Confirm below to enroll with the new vault with approval.")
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

/**
 * Manual pairing code & QR payload entry panel.
 * Applies `FLAG_SECURE` strictly while mounted via [SecureScreenEffect].
 */
@Composable
internal fun ManualPairingSecurePanel(
    busy: Boolean,
    onParseQrPayload: (String) -> app.hearthfit.android.account.ManualPairingQrPayload?,
    onSubmit: (url: String, code: String, expectedPubkey: String?) -> Unit,
) {
    SecureScreenEffect(enabled = true)

    var qrText by remember { mutableStateOf("") }
    var vaultUrl by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var expectedPubkey by remember { mutableStateOf<String?>(null) }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("account.manualPairingPanel"),
    ) {
        OutlinedTextField(
            value = qrText,
            onValueChange = { raw ->
                qrText = raw
                val parsed = onParseQrPayload(raw)
                if (parsed != null) {
                    parsed.resolvedUrl()?.let { vaultUrl = it }
                    pairingCode = parsed.code
                    expectedPubkey = parsed.vaultPubkeyX25519
                }
            },
            label = { Text("Paste Mac Vault QR payload (optional)") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Brand.accent,
                unfocusedBorderColor = Brand.separator,
                focusedTextColor = Brand.text,
                unfocusedTextColor = Brand.text,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("account.manualQrInput"),
        )
        OutlinedTextField(
            value = vaultUrl,
            onValueChange = { vaultUrl = it },
            label = { Text("Mac Vault HTTPS URL") },
            placeholder = { Text("https://relay.hearthfit.app") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Brand.accent,
                unfocusedBorderColor = Brand.separator,
                focusedTextColor = Brand.text,
                unfocusedTextColor = Brand.text,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("account.manualUrlInput"),
        )
        OutlinedTextField(
            value = pairingCode,
            onValueChange = { pairingCode = it },
            label = { Text("8-character pairing code (XXXX-XXXX)") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Brand.accent,
                unfocusedBorderColor = Brand.separator,
                focusedTextColor = Brand.text,
                unfocusedTextColor = Brand.text,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("account.manualCodeInput"),
        )
        MainActionButton(
            text = "Pair manually",
            onClick = { onSubmit(vaultUrl.trim(), pairingCode.trim(), expectedPubkey) },
            enabled = !busy && vaultUrl.isNotBlank() && pairingCode.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("account.manualPairSubmit"),
        )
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
