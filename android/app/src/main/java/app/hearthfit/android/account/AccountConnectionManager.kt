package app.hearthfit.android.account

import android.net.Uri
import android.os.Build
import app.hearthfit.android.BuildConfig
import app.hearthfit.android.ui.health.PhoneE2eeKeyStore
import app.hearthfit.android.ui.health.VaultSyncCredentials
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

private const val REVOKED_NOTICE = "This phone was removed from your account. Local workouts are still here."
private const val MAX_PENDING_AUTH_AGE_MS = 10 * 60 * 1000L // 10 minutes

internal object AccountDiscoveryRetryPolicy {
    const val INITIAL_BACKOFF_SECONDS: Int = 2
    const val MAX_BACKOFF_SECONDS: Int = 60
    const val MAX_AUTOMATIC_RENEWALS: Int = 3

    fun backoffSeconds(attempt: Int, baseSeconds: Int = INITIAL_BACKOFF_SECONDS): Int {
        val clampedBase = baseSeconds.coerceAtLeast(1)
        val exponent = (attempt - 1).coerceIn(0, 5)
        return (clampedBase * (1 shl exponent)).coerceAtMost(MAX_BACKOFF_SECONDS)
    }
}

internal data class PairedVaultSummary(
    val deviceId: String,
    val baseUrl: String,
    val vaultId: String?,
    val vaultName: String?,
    val vaultPubkeyHex: String,
    val vaultFingerprint: String,
    val accountLinked: Boolean,
)

internal sealed interface AccountPairingPhase {
    data object Idle : AccountPairingPhase
    data object AwaitingBrowserCallback : AccountPairingPhase
    data object ExchangingCode : AccountPairingPhase
    data object DiscoveringVault : AccountPairingPhase

    data class NoVaultLinked(
        val wasPreviouslyLinked: Boolean = false,
    ) : AccountPairingPhase

    data class VaultChangedConfirmation(
        val currentVaultFingerprint: String,
        val currentVaultName: String?,
        val newVault: VaultSummary,
        val newVaultFingerprint: String,
        val unsyncedChangeCount: Int,
    ) : AccountPairingPhase

    data class AwaitingApproval(
        val requestId: String,
        val vault: VaultSummary,
        val vaultFingerprint: String,
        val matchCode: String,
        val expiresAt: String,
        val pollIntervalSeconds: Int,
        val vaultReachable: Boolean,
    ) : AccountPairingPhase

    data class ApprovalDenied(
        val vault: VaultSummary,
    ) : AccountPairingPhase

    data class ApprovalExpired(
        val vault: VaultSummary,
    ) : AccountPairingPhase

    data object CompletingEnrollment : AccountPairingPhase
    data object Paired : AccountPairingPhase
}

internal data class AccountConnectionUiState(
    val signedInUser: AccountUserView? = null,
    val sessionExpired: Boolean = false,
    val deviceId: String = "",
    val pairedVault: PairedVaultSummary? = null,
    val discoveredVault: VaultSummary? = null,
    val phase: AccountPairingPhase = AccountPairingPhase.Idle,
    val pendingPeerApprovals: List<VaultPendingEnrollmentView> = emptyList(),
    val accountDevices: List<AccountDeviceView> = emptyList(),
    val unsyncedLocalChangeCount: Int = 0,
    val revokedNotice: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val busy: Boolean = false,
) {
    val isSignedIn: Boolean get() = signedInUser != null
    val isPaired: Boolean get() = pairedVault != null
}

/**
 * Application-scoped state machine coordinating Android Google sign-in (brokered Chrome Custom
 * Tabs + PKCE S256), automatic Mac Vault discovery, v2 E2EE sealed enrollment,
 * revocation, sign-out, vault replacement, and unlinking.
 *
 * Security & offline invariants:
 * - Performs ZERO network calls at cold launch and never triggers a modal at launch.
 * - Offline workout logging works without signing in.
 * - Account session expiry never stops an already-paired phone's E2EE v2 sync.
 * - Never logs session tokens, PKCE verifiers, device tokens, private keys, or health values.
 */
internal class AccountConnectionManager(
    private val sessionStore: AccountSessionStore,
    private val keyStoreProvider: () -> PhoneE2eeKeyStore,
    private val controlPlaneClient: AccountControlPlaneClient,
    private val vaultCredentialsProvider: () -> VaultSyncCredentials?,
    private val applyVaultCredentials: (VaultSyncCredentials?) -> Unit,
    private val pauseVaultSyncWithoutDeletingKeys: () -> Unit,
    private val unsyncedCountProvider: () -> Int,
    private val scope: CoroutineScope,
    private val vaultDeviceClientFactory: (VaultSyncCredentials) -> VaultAccountDeviceClient = { creds ->
        VaultAccountDeviceClient.fromCredentials(
            credentials = creds,
            keyStoreProvider = keyStoreProvider,
            client = OkHttpClient(),
        )
    },
    private val deviceDisplayNameProvider: () -> String = ::defaultAndroidDeviceDisplayName,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
    private val onVaultLinked: suspend (VaultSyncCredentials) -> Unit = {},
    private val onVaultUnlinked: () -> Unit = {},
) {
    private val _state = MutableStateFlow(AccountConnectionUiState())
    val state: StateFlow<AccountConnectionUiState> = _state.asStateFlow()

    private var approvalPollJob: Job? = null
    private var discoveryRetryJob: Job? = null
    private var activeDiscoveryJob: Job? = null
    private val pollMutex = Mutex()
    private val discoveryMutex = Mutex()
    private var isAppForeground: Boolean = false
    private var isNetworkAvailable: Boolean = true
    private var autoRetrySuppressedByKeyMismatch: Boolean = false

    @Volatile
    var consecutiveDiscoveryFailures: Int = 0
        private set

    @Volatile
    var consecutivePollFailures: Int = 0
        private set

    @Volatile
    var automaticRenewalCount: Int = 0
        private set

    init {
        restoreLocalState()
    }

    /** Entry point for onboarding v2 (#84) or external link flows to run post-link hooks. */
    suspend fun notifyVaultLinked(credentials: VaultSyncCredentials) {
        onVaultLinked(credentials)
    }

    /** Alias entry point for onboarding v2 (#84). */
    suspend fun onPaired(credentials: VaultSyncCredentials) {
        onVaultLinked(credentials)
    }

    /**
     * Rehydrates persisted Keystore session and existing paired vault metadata without
     * making any network requests.
     */
    fun restoreLocalState() {
        val existingCreds = runCatching { vaultCredentialsProvider() }.getOrNull()
        val deviceId = runCatching {
            sessionStore.getOrCreateDeviceId(existingCreds?.deviceId)
        }.getOrDefault(existingCreds?.deviceId ?: "android-local")

        val sessionResult = runCatching { sessionStore.loadSessionOrNull() }
        val session = sessionResult.getOrNull()
        val loadError = sessionResult.exceptionOrNull()?.let {
            "Couldn’t unlock saved account session. Sign in again to reconnect your account."
        }

        val pairedSummary = existingCreds?.takeUnless { it.syncPaused }?.toPairedVaultSummary(session)
        val initialPhase = when {
            pairedSummary != null -> AccountPairingPhase.Paired
            else -> AccountPairingPhase.Idle
        }

        _state.value = AccountConnectionUiState(
            signedInUser = session?.user,
            sessionExpired = false,
            deviceId = deviceId,
            pairedVault = pairedSummary,
            phase = initialPhase,
            revokedNotice = REVOKED_NOTICE.takeIf { sessionStore.requiresReconnect },
            unsyncedLocalChangeCount = runCatching { unsyncedCountProvider() }.getOrDefault(0),
            errorMessage = loadError ?: if (existingCreds?.syncPaused == true) {
                "Vault sync is paused. Review your vault in Account settings."
            } else null,
            busy = false,
        )
    }

    /**
     * Starts brokered Google OIDC sign-in via Chrome Custom Tabs (`docs/ACCOUNT_API.md` §4.4).
     * Returns the constructed HTTPS URL on success, or `null` if launching Custom Tabs failed.
     */
    fun startGoogleSignIn(browserLauncher: BrowserAuthLauncher): String? {
        cancelApprovalPolling()
        cancelDiscoveryRetries()
        automaticRenewalCount = 0
        consecutiveDiscoveryFailures = 0
        consecutivePollFailures = 0
        autoRetrySuppressedByKeyMismatch = false
        val verifier = AccountCrypto.generatePkceVerifier()
        val challenge = AccountCrypto.computePkceS256Challenge(verifier)
        val stateParam = AccountCrypto.generateOAuthState()
        val redirectUri = ANDROID_AUTH_REDIRECT_URI

        val pending = PendingMobileAuthRequest(
            state = stateParam,
            codeVerifier = verifier,
            redirectUri = redirectUri,
            createdAtEpochMs = nowMs(),
        )
        runCatching { sessionStore.savePendingAuth(pending) }.onFailure { err ->
            _state.update {
                it.copy(
                    errorMessage = "Couldn’t prepare secure sign-in state: ${err.message ?: "Keystore error"}",
                    busy = false,
                )
            }
            return null
        }

        val startUrl = controlPlaneClient.buildMobileStartUrl(
            codeChallenge = challenge,
            state = stateParam,
            redirectUri = redirectUri,
            deviceName = deviceDisplayNameProvider(),
        ).toString()

        val launched = browserLauncher.launch(startUrl)
        if (!launched) {
            sessionStore.clearPendingAuth()
            _state.update {
                it.copy(
                    errorMessage = "Couldn’t open Chrome Custom Tabs or a system browser for Google sign-in.",
                    busy = false,
                )
            }
            return null
        }

        _state.update {
            it.copy(
                phase = AccountPairingPhase.AwaitingBrowserCallback,
                errorMessage = null,
                statusMessage = null,
                revokedNotice = null,
                busy = false,
            )
        }
        return startUrl
    }

    /**
     * Handles the OAuth callback deep link (`app.hearthfit.android://auth/callback` or
     * `hearthfit://auth/callback`), validates `state` in constant time, rejects any token in
     * the URL, exchanges the single-use 2-minute code + PKCE verifier, stores the session
     * in Android Keystore, and immediately discovers the linked Mac Vault.
     */
    suspend fun handleAuthCallbackUri(uri: Uri): Boolean {
        if (!isAuthCallbackUri(uri)) return false

        // Spec criterion 4: No session token may ever appear in a redirect URL.
        if (!uri.getQueryParameter("session_token").isNullOrBlank() ||
            !uri.getQueryParameter("access_token").isNullOrBlank()
        ) {
            sessionStore.clearPendingAuth()
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    errorMessage = "Rejected unsafe sign-in redirect containing a raw token.",
                    busy = false,
                )
            }
            return false
        }

        val pending = sessionStore.loadPendingAuthOrNull()
        sessionStore.clearPendingAuth()
        if (pending == null) {
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    errorMessage = "Sign-in session expired or wasn’t started from this app. Try signing in again.",
                    busy = false,
                )
            }
            return false
        }

        val ageMs = nowMs() - pending.createdAtEpochMs
        if (ageMs < 0L || ageMs > MAX_PENDING_AUTH_AGE_MS) {
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    errorMessage = "Sign-in took too long and expired. Please try again.",
                    busy = false,
                )
            }
            return false
        }

        val returnedState = uri.getQueryParameter("state")?.trim().orEmpty()
        if (returnedState.isEmpty() || !AccountCrypto.constantTimeEquals(returnedState, pending.state)) {
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    errorMessage = "Sign-in verification failed (state mismatch). Please try again.",
                    busy = false,
                )
            }
            return false
        }

        val authError = uri.getQueryParameter("error")?.trim()?.takeIf { it.isNotEmpty() }
        if (authError != null) {
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    errorMessage = mapMobileAuthError(authError),
                    busy = false,
                )
            }
            return false
        }

        val code = uri.getQueryParameter("code")?.trim().orEmpty()
        if (code.isEmpty()) {
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    errorMessage = "Google sign-in didn’t finish. Please try again.",
                    busy = false,
                )
            }
            return false
        }

        val existingCreds = runCatching { vaultCredentialsProvider() }.getOrNull()
        val deviceId = sessionStore.getOrCreateDeviceId(existingCreds?.deviceId)
        val displayName = deviceDisplayNameProvider()

        _state.update {
            it.copy(
                phase = AccountPairingPhase.ExchangingCode,
                busy = true,
                errorMessage = null,
                statusMessage = null,
                revokedNotice = null,
            )
        }

        val exchangeResult = runCatching {
            controlPlaneClient.exchangeMobileCode(
                MobileExchangeRequest(
                    code = code,
                    codeVerifier = pending.codeVerifier,
                    redirectUri = pending.redirectUri,
                    deviceId = deviceId,
                    platform = "android",
                    deviceName = displayName,
                ),
            )
        }

        val exchanged = exchangeResult.getOrElse { err ->
            if (err is CancellationException) throw err
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    busy = false,
                    errorMessage = friendlyError(err, "Couldn’t complete Google sign-in."),
                )
            }
            return false
        }

        val existingSession = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
        val stored = StoredAccountSession(
            sessionToken = exchanged.sessionToken,
            sessionId = exchanged.sessionId,
            expiresAt = exchanged.expiresAt,
            user = exchanged.user,
            deviceId = deviceId,
            linkedVaultId = existingSession?.linkedVaultId,
            linkedVaultName = existingSession?.linkedVaultName,
            linkedVaultPubkeyHex = existingSession?.linkedVaultPubkeyHex,
        )
        runCatching { sessionStore.saveSession(stored) }.onFailure { err ->
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    busy = false,
                    errorMessage = "Couldn’t save account session in Android Keystore: ${err.message ?: "Keystore error"}",
                )
            }
            return false
        }

        _state.update {
            it.copy(
                signedInUser = stored.user,
                sessionExpired = false,
                deviceId = deviceId,
                pairedVault = existingCreds?.toPairedVaultSummary(stored),
                unsyncedLocalChangeCount = runCatching { unsyncedCountProvider() }.getOrDefault(0),
                errorMessage = null,
            )
        }

        if (sessionStore.requiresReconnect) {
            _state.update { it.copy(phase = AccountPairingPhase.Idle, busy = false, revokedNotice = REVOKED_NOTICE) }
        } else {
            discoverAndReconcileVault()
        }
        return true
    }

    suspend fun connectAgain() {
        if (!_state.value.isSignedIn || !sessionStore.requiresReconnect) return
        if (!sessionStore.allowReconnect()) {
            _state.update { it.copy(errorMessage = "Couldn’t reconnect. Try again.") }
            return
        }
        _state.update { it.copy(revokedNotice = null) }
        discoverAndReconcileVault()
    }

    private fun isAutoRetryBlocked(): Boolean {
        val st = _state.value
        if (st.sessionExpired || st.isPaired || st.revokedNotice != null || autoRetrySuppressedByKeyMismatch) {
            return true
        }
        return when (st.phase) {
            is AccountPairingPhase.ApprovalDenied,
            is AccountPairingPhase.VaultChangedConfirmation,
            is AccountPairingPhase.Paired,
            -> true
            else -> false
        }
    }

    private fun isPendingApprovalExpired(waiting: AccountPairingPhase.AwaitingApproval): Boolean {
        val expiresAtMs = runCatching { java.time.Instant.parse(waiting.expiresAt).toEpochMilli() }.getOrNull()
            ?: return false
        return nowMs() >= expiresAtMs
    }

    fun cancelDiscoveryRetries() {
        discoveryRetryJob?.cancel()
        discoveryRetryJob = null
    }

    private fun cancelAllDiscoveryWork() {
        cancelDiscoveryRetries()
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = null
    }

    suspend fun waitForDiscoveryRetry() {
        activeDiscoveryJob?.join()
        discoveryRetryJob?.join()
    }

    private fun launchForegroundDiscovery(block: suspend () -> Unit) {
        cancelDiscoveryRetries()
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = scope.launch { block() }
    }

    private fun scheduleDiscoveryRetryIfEligible() {
        val st = _state.value
        if (!isAppForeground || !isNetworkAvailable || !st.isSignedIn || isAutoRetryBlocked()) return
        if (st.phase is AccountPairingPhase.AwaitingApproval) return
        cancelDiscoveryRetries()
        val attempt = consecutiveDiscoveryFailures.coerceAtLeast(1)
        val delaySeconds = if (st.phase is AccountPairingPhase.ApprovalExpired) 30
            else AccountDiscoveryRetryPolicy.backoffSeconds(attempt).coerceAtMost(30)
        discoveryRetryJob = scope.launch {
            sleepMs(delaySeconds * 1000L)
            // Detach handle before running discovery so cancelDiscoveryRetries() never self-cancels.
            discoveryRetryJob = null
            if (!isAppForeground || !isNetworkAvailable || !_state.value.isSignedIn || isAutoRetryBlocked()) {
                return@launch
            }
            discoverAndReconcileVault()
        }
    }

    /**
     * Called when the Android activity returns to the foreground (`ON_RESUME`).
     * Performs zero network calls when signed out or already paired.
     * Reuses any unexpired pending approval request (keeping its matching code), renews expired
     * requests up to [AccountDiscoveryRetryPolicy.MAX_AUTOMATIC_RENEWALS] times, or retries
     * discovery immediately when signed in and unpaired.
     */
    fun onAppForegrounded() {
        isAppForeground = true
        val st = _state.value
        if (!st.isSignedIn || isAutoRetryBlocked() || !isNetworkAvailable) return

        when (val phase = st.phase) {
            is AccountPairingPhase.AwaitingApproval -> {
                if (approvalPollJob?.isActive != true) {
                    startApprovalPolling(phase.pollIntervalSeconds, pollImmediately = true)
                }
            }

            is AccountPairingPhase.ApprovalExpired -> {
                if (automaticRenewalCount < AccountDiscoveryRetryPolicy.MAX_AUTOMATIC_RENEWALS) {
                    launchForegroundDiscovery { handleExpiredApprovalForRenewal(phase.vault) }
                } else {
                    scheduleDiscoveryRetryIfEligible()
                }
            }

            else -> {
                launchForegroundDiscovery { discoverAndReconcileVault() }
            }
        }
    }

    /**
     * Called when the Android activity leaves the foreground (`ON_PAUSE`).
     * Pauses polling and discovery retry timers without discarding an unexpired approval request.
     */
    fun onAppBackgrounded() {
        isAppForeground = false
        cancelAllDiscoveryWork()
        cancelApprovalPolling()
    }

    /**
     * Called by `ConnectivityManager.NetworkCallback.onLost` when network drops.
     */
    fun onNetworkLost() {
        isNetworkAvailable = false
        cancelAllDiscoveryWork()
    }

    /**
     * Called by `ConnectivityManager.NetworkCallback.onAvailable` when connectivity returns.
     * Resets backoff and retries discovery (or immediately polls an unexpired request) within 5s.
     */
    fun onNetworkAvailable() {
        val wasOffline = !isNetworkAvailable
        isNetworkAvailable = true
        val st = _state.value
        if (!isAppForeground || !st.isSignedIn || isAutoRetryBlocked()) return

        val shouldRetry = wasOffline ||
            consecutiveDiscoveryFailures > 0 ||
            consecutivePollFailures > 0 ||
            st.phase is AccountPairingPhase.NoVaultLinked ||
            st.phase is AccountPairingPhase.Idle
        if (!shouldRetry) return

        consecutiveDiscoveryFailures = 0
        consecutivePollFailures = 0

        when (val phase = st.phase) {
            is AccountPairingPhase.AwaitingApproval -> {
                // Reuse existing pending request & matching code; poll server immediately
                // (server is authoritative for pending/approved/expired including the 5-min claim window).
                startApprovalPolling(phase.pollIntervalSeconds, pollImmediately = true)
            }

            is AccountPairingPhase.ApprovalExpired -> {
                if (automaticRenewalCount < AccountDiscoveryRetryPolicy.MAX_AUTOMATIC_RENEWALS) {
                    launchForegroundDiscovery { handleExpiredApprovalForRenewal(phase.vault) }
                } else {
                    scheduleDiscoveryRetryIfEligible()
                }
            }

            else -> {
                launchForegroundDiscovery { discoverAndReconcileVault() }
            }
        }
    }

    private suspend fun handleExpiredApprovalForRenewal(vault: VaultSummary) {
        if (!_state.value.isSignedIn || isAutoRetryBlocked()) return
        if (automaticRenewalCount >= AccountDiscoveryRetryPolicy.MAX_AUTOMATIC_RENEWALS) {
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.ApprovalExpired(vault),
                    busy = false,
                )
            }
            return
        }
        automaticRenewalCount += 1
        requestApprovalForVault(vault, isAutomaticRenewal = true)
    }

    /**
     * Refreshes account vault discovery, pending peer approvals, and device list.
     * Safe to invoke when opening Settings / Vault Account screen.
     */
    suspend fun refreshAccountStatus() {
        if (_state.value.busy) return
        val unsynced = runCatching { unsyncedCountProvider() }.getOrDefault(0)
        val existingCreds = runCatching { vaultCredentialsProvider() }.getOrNull()
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()

        _state.update {
            it.copy(
                signedInUser = session?.user,
                pairedVault = existingCreds?.takeUnless { it.syncPaused }?.toPairedVaultSummary(session),
                unsyncedLocalChangeCount = unsynced,
            )
        }

        if (session != null) {
            val activePhase = _state.value.phase
            if (activePhase is AccountPairingPhase.AwaitingApproval) {
                pollApprovalOnce()
            } else if (activePhase !is AccountPairingPhase.VaultChangedConfirmation) {
                discoverAndReconcileVault()
            }
        } else if (existingCreds != null && !existingCreds.syncPaused) {
            refreshPairedVaultPeerState(existingCreds, sessionToken = null)
        }
    }

    /**
     * Discovers the account's primary vault (`GET /api/v1/vaults/primary`) and reconciles
     * against any existing local pairing (spec §8.3, §8.5, §13 criteria 7, 10, 14, 15).
     */
    suspend fun discoverAndReconcileVault() = discoveryMutex.withLock {
        discoverPrimaryVault()
    }

    private suspend fun discoverPrimaryVault() {
        if (sessionStore.requiresReconnect) return
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
        if (session == null) {
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    busy = false,
                )
            }
            return
        }

        // Preserve any existing pending approval request (at most 1 pending request per phone).
        val activeWaiting = _state.value.phase as? AccountPairingPhase.AwaitingApproval
        if (activeWaiting != null) {
            if (isAppForeground && approvalPollJob?.isActive != true) {
                startApprovalPolling(activeWaiting.pollIntervalSeconds, pollImmediately = true)
            }
            return
        }

        val existingCreds = runCatching { vaultCredentialsProvider() }.getOrNull()
        val unsynced = runCatching { unsyncedCountProvider() }.getOrDefault(0)
        _state.update {
            it.copy(
                phase = if (existingCreds != null) it.phase else AccountPairingPhase.DiscoveringVault,
                unsyncedLocalChangeCount = unsynced,
                busy = true,
                errorMessage = null,
            )
        }

        val discoveryResult = runCatching {
            controlPlaneClient.getPrimaryVault(session.sessionToken)
        }
        val primaryResp = discoveryResult.getOrElse { err ->
            if (err is CancellationException) throw err
            if (err is AccountApiException && err.isUnauthorized) {
                cancelDiscoveryRetries()
                handleExpiredOrRevokedAccountSession(existingCreds)
            } else {
                _state.update {
                    it.copy(
                        phase = fallbackIdleOrPairedPhase(),
                        busy = false,
                        errorMessage = friendlyError(err, "Couldn’t reach Hearth Fit account service."),
                    )
                }
                if (existingCreds == null) {
                    consecutiveDiscoveryFailures += 1
                    scheduleDiscoveryRetryIfEligible()
                }
            }
            return
        }

        if (sessionStore.loadSessionOrNull()?.sessionId != session.sessionId || sessionStore.requiresReconnect) return
        val discovered = primaryResp.vault
        if (discovered == null) {
            handleNoLinkedVault(session, existingCreds)
            if (!_state.value.isPaired) {
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            return
        }

        consecutiveDiscoveryFailures = 0
        cancelDiscoveryRetries()

        val discoveredPubkeyHex = runCatching {
            AccountCrypto.normalizeX25519PubkeyHex(discovered.vaultPubkeyX25519)
        }.getOrElse {
            autoRetrySuppressedByKeyMismatch = true
            _state.update {
                it.copy(
                    phase = fallbackIdleOrPairedPhase(),
                    busy = false,
                    errorMessage = "Account returned an invalid vault public key.",
                )
            }
            return
        }
        val discoveredFingerprint = AccountCrypto.computePublicKeyFingerprint(discoveredPubkeyHex)

        if (existingCreds != null) {
            val pinnedHex = runCatching {
                AccountCrypto.normalizeX25519PubkeyHex(existingCreds.vaultPublicKeyHex)
            }.getOrNull()

            val previousVaultId = existingCreds.accountVaultId ?: session.linkedVaultId
            if ((previousVaultId == null || previousVaultId == discovered.id) &&
                pinnedHex != null && AccountCrypto.constantTimeEquals(pinnedHex, discoveredPubkeyHex)
            ) {
                // Spec §8.3 step 2 & criterion 10: Already paired with the SAME vault key.
                // Keep existing device token, device_id, and X25519 keys untouched; attach account.
                attachExistingPairedPhone(session, existingCreds, discovered, discoveredPubkeyHex)
                return
            }

            // Spec §8.5 step 4 & criterion 14: Account now uses a DIFFERENT vault.
            // Stop syncing to the old vault immediately, keep pinned vault key until owner confirms,
            // warn about unsynced changes, and never switch automatically.
            cancelApprovalPolling()
            pauseVaultSyncWithoutDeletingKeys()
            if (previousVaultId == discovered.id) {
                autoRetrySuppressedByKeyMismatch = true
                _state.update {
                    it.copy(
                        phase = AccountPairingPhase.Idle,
                        busy = false,
                        statusMessage = null,
                        errorMessage = "Your vault’s security key changed. Sync is paused. Check your Mac vault before reconnecting.",
                    )
                }
                return
            }
            val oldFingerprint = pinnedHex?.let(AccountCrypto::computePublicKeyFingerprint) ?: "Unknown"
            _state.update {
                it.copy(
                    discoveredVault = discovered,
                    phase = AccountPairingPhase.VaultChangedConfirmation(
                        currentVaultFingerprint = oldFingerprint,
                        currentVaultName = session.linkedVaultName,
                        newVault = discovered,
                        newVaultFingerprint = discoveredFingerprint,
                        unsyncedChangeCount = runCatching { unsyncedCountProvider() }.getOrDefault(0),
                    ),
                    busy = false,
                    errorMessage = null,
                    statusMessage = null,
                )
            }
            return
        }

        requestApprovalForVault(discovered)
    }

    /**
     * Explicit owner confirmation to leave the old vault and request approval on the new
     * primary vault (spec §8.5 step 4, §13 criterion 14). Local data is preserved.
     */
    suspend fun confirmSwitchToNewVault() {
        val currentPhase = _state.value.phase as? AccountPairingPhase.VaultChangedConfirmation ?: return
        cancelApprovalPolling()
        applyVaultCredentials(null)
        onVaultUnlinked()
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
        if (session != null) {
            runCatching {
                sessionStore.saveSession(
                    session.copy(
                        linkedVaultId = null,
                        linkedVaultName = null,
                        linkedVaultPubkeyHex = null,
                    ),
                )
            }
        }
        _state.update {
            it.copy(
                pairedVault = null,
                pendingPeerApprovals = emptyList(),
                errorMessage = null,
                statusMessage = null,
            )
        }
        requestApprovalForVault(currentPhase.newVault)
    }

    /**
     * Submits a new phone approval request for [vault], locally computes and verifies the
     * key binding without displaying a code, and begins polling until approved, denied, or expired.
     */
    suspend fun requestApprovalForVault(
        vault: VaultSummary,
        isAutomaticRenewal: Boolean = false,
    ) {
        if (sessionStore.requiresReconnect) return
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
        if (session == null) {
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Sign in with Google to connect to your vault.",
                )
            }
            return
        }

        // Reuse an active pending request for the same vault instead of creating a duplicate.
        if (!isAutomaticRenewal) {
            val existing = _state.value.phase as? AccountPairingPhase.AwaitingApproval
            if (existing != null && existing.vault.id == vault.id) {
                if (approvalPollJob?.isActive != true) {
                    startApprovalPolling(existing.pollIntervalSeconds)
                }
                return
            }
            automaticRenewalCount = 0
            autoRetrySuppressedByKeyMismatch = false
        }

        cancelOtherApprovalPolling()
        cancelDiscoveryRetries()
        consecutivePollFailures = 0
        _state.update {
            it.copy(
                discoveredVault = vault,
                busy = true,
                errorMessage = null,
                statusMessage = null,
                revokedNotice = null,
            )
        }

        val deviceId = sessionStore.getOrCreateDeviceId(session.deviceId)
        val phonePubkeyB64 = runCatching {
            val pubHex = keyStoreProvider().publicKeyHex()
            AccountCrypto.encodeX25519PubkeyBase64(pubHex)
        }.getOrElse { err ->
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Couldn’t access device E2EE key in Android Keystore: ${err.message ?: "Keystore error"}",
                )
            }
            return
        }

        val createResult = runCatching {
            controlPlaneClient.createApprovalRequest(
                sessionToken = session.sessionToken,
                body = CreateApprovalRequestBody(
                    vaultId = vault.id,
                    deviceId = deviceId,
                    ecosystem = "android",
                    displayName = deviceDisplayNameProvider(),
                    devicePubkeyX25519 = phonePubkeyB64,
                ),
            )
        }

        val created = createResult.getOrElse { err ->
            if (err is CancellationException) throw err
            if (err is AccountApiException && err.isUnauthorized) {
                handleExpiredOrRevokedAccountSession(null)
            } else if (err is AccountApiException && err.isNoVaultLinked) {
                _state.update {
                    it.copy(
                        discoveredVault = null,
                        phase = AccountPairingPhase.NoVaultLinked(wasPreviouslyLinked = false),
                        busy = false,
                        errorMessage = null,
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        phase = AccountPairingPhase.Idle,
                        busy = false,
                        errorMessage = friendlyError(err, "Couldn’t connect to the vault. We’ll retry automatically."),
                    )
                }
            }
            if (err !is AccountApiException || err.isNoVaultLinked || err.isVaultMismatch || err.statusCode >= 500) {
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            return
        }

        val expectedVaultHex = runCatching {
            AccountCrypto.normalizeX25519PubkeyHex(vault.vaultPubkeyX25519)
        }.getOrNull()
        val returnedVaultHex = runCatching {
            AccountCrypto.normalizeX25519PubkeyHex(created.vaultPubkeyX25519)
        }.getOrNull()
        if (created.vaultId != vault.id || expectedVaultHex == null || returnedVaultHex == null ||
            !AccountCrypto.constantTimeEquals(expectedVaultHex, returnedVaultHex)
        ) {
            autoRetrySuppressedByKeyMismatch = true
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Your vault key changed unexpectedly. Check your Mac and try again.",
                )
            }
            return
        }

        // Spec §8.3 step 4, §13 criterion 8: ALWAYS compute match_code locally from own keys.
        val localMatchCode = AccountCrypto.computePairingMatchCode(
            requestId = created.requestId,
            deviceId = deviceId,
            devicePubkey = phonePubkeyB64,
            vaultPubkey = vault.vaultPubkeyX25519,
        )
        if (created.matchCode.isNotBlank() &&
            AccountCrypto.normalizeCodeDigits(localMatchCode) != AccountCrypto.normalizeCodeDigits(created.matchCode)
        ) {
            autoRetrySuppressedByKeyMismatch = true
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Couldn’t verify the connection to your Mac. Check your vault and try again.",
                )
            }
            return
        }

        val vaultFingerprint = AccountCrypto.computePublicKeyFingerprint(expectedVaultHex)
        val pollSeconds = created.pollIntervalSeconds.coerceIn(1, 30)
        _state.update {
            it.copy(
                discoveredVault = vault,
                phase = AccountPairingPhase.AwaitingApproval(
                    requestId = created.requestId,
                    vault = vault,
                    vaultFingerprint = vaultFingerprint,
                    matchCode = localMatchCode,
                    expiresAt = created.expiresAt,
                    pollIntervalSeconds = pollSeconds,
                    vaultReachable = vault.online,
                ),
                busy = false,
                errorMessage = null,
            )
        }
        startApprovalPolling(pollSeconds)
    }

    /**
     * Polls the current pending approval request once. Exposed for deterministic unit tests
     * as well as the manual "Check now" button.
     */
    suspend fun pollApprovalOnce() = pollMutex.withLock {
        val waiting = _state.value.phase as? AccountPairingPhase.AwaitingApproval ?: return@withLock
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull() ?: return@withLock

        val pollResult = runCatching {
            controlPlaneClient.pollApprovalRequest(session.sessionToken, waiting.requestId)
        }
        val poll = pollResult.getOrElse { err ->
            if (err is CancellationException) throw err
            if (err is AccountApiException && err.isUnauthorized) {
                cancelApprovalPolling()
                cancelDiscoveryRetries()
                handleExpiredOrRevokedAccountSession(null)
            } else {
                consecutivePollFailures += 1
                _state.update {
                    it.copy(errorMessage = friendlyError(err, "Can’t reach Hearth Fit account service."))
                }
            }
            return@withLock
        }
        consecutivePollFailures = 0

        // Re-verify this request is still the active pending request after suspension.
        val currentWaiting = _state.value.phase as? AccountPairingPhase.AwaitingApproval
        if (currentWaiting == null || currentWaiting.requestId != waiting.requestId) {
            return@withLock
        }

        if (poll.requestId != waiting.requestId || poll.vaultId != waiting.vault.id) {
            autoRetrySuppressedByKeyMismatch = true
            cancelOtherApprovalPolling()
            _state.update { it.copy(phase = AccountPairingPhase.Idle, errorMessage = "Unexpected vault response. Try signing in again.") }
            return@withLock
        }

        when (poll.status.lowercase()) {
            "pending" -> {
                // Keep waiting until approval, denial, or expiry. No token or health data received.
                _state.update { it.copy(errorMessage = null) }
            }

            "denied" -> {
                cancelApprovalPolling()
                cancelDiscoveryRetries()
                _state.update {
                    it.copy(
                        phase = AccountPairingPhase.ApprovalDenied(waiting.vault),
                        errorMessage = null,
                        statusMessage = null,
                        busy = false,
                    )
                }
            }

            "expired" -> {
                cancelOtherApprovalPolling()
                _state.update {
                    it.copy(
                        phase = AccountPairingPhase.ApprovalExpired(waiting.vault),
                        errorMessage = null,
                        statusMessage = null,
                        busy = false,
                    )
                }
                if (isAppForeground && automaticRenewalCount < AccountDiscoveryRetryPolicy.MAX_AUTOMATIC_RENEWALS) {
                    handleExpiredApprovalForRenewal(waiting.vault)
                } else {
                    // After a long outage, recheck the primary and its key before retrying.
                    scheduleDiscoveryRetryIfEligible()
                }
            }

            "approved" -> {
                val sealed = poll.sealedEnrollment
                if (sealed == null) {
                    _state.update {
                        it.copy(
                            errorMessage = "The vault has not sent encrypted credentials yet.",
                        )
                    }
                    return@withLock
                }
                // The poller itself must finish the durable save, ACK and post-link work.
                cancelOtherApprovalPolling()
                completeSealedEnrollment(waiting, session, sealed)
            }

            "completed" -> {
                cancelApprovalPolling()
                val existingCreds = runCatching { vaultCredentialsProvider() }.getOrNull()
                if (existingCreds != null) {
                    _state.update {
                        it.copy(
                            pairedVault = existingCreds.toPairedVaultSummary(session),
                            phase = AccountPairingPhase.Paired,
                            busy = false,
                            errorMessage = null,
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            phase = AccountPairingPhase.ApprovalExpired(waiting.vault),
                            busy = false,
                            errorMessage = "The connection timed out before credentials were saved. Please try again.",
                        )
                    }
                }
            }
        }
    }

    fun cancelPendingApproval() {
        cancelApprovalPolling()
        cancelDiscoveryRetries()
        _state.update {
            it.copy(
                phase = fallbackIdleOrPairedPhase(),
                busy = false,
                errorMessage = null,
            )
        }
    }

    /**
     * Approves or denies another phone's pending enrollment request via an E2EE v2 signed
     * request directly to the paired Mac Vault (spec §8.3 step 5, §13 criteria 7 & 8).
     */
    suspend fun decidePeerEnrollment(
        requestId: String,
        approve: Boolean,
        matchingCode: String?,
    ): Boolean {
        val creds = runCatching { vaultCredentialsProvider() }.getOrNull() ?: return false
        _state.update { it.copy(busy = true, errorMessage = null, statusMessage = null) }

        val result = runCatching {
            val client = vaultDeviceClientFactory(creds)
            client.decideEnrollment(
                requestId = requestId,
                approve = approve,
                matchingCode = if (approve) matchingCode else null,
            )
        }
        return result.fold(
            onSuccess = {
                val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
                _state.update {
                    it.copy(
                        pendingPeerApprovals = it.pendingPeerApprovals.filterNot { req ->
                            req.requestId == requestId
                        },
                        statusMessage = if (approve) {
                            "Phone connected."
                        } else {
                            "Phone request denied."
                        },
                        busy = false,
                    )
                }
                refreshPairedVaultPeerState(creds, session?.sessionToken)
                true
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                if (err is VaultDeviceHttpException && err.isRevokedOrUnauthorized) {
                    handleRevokedByVault()
                } else {
                    _state.update {
                        it.copy(
                            busy = false,
                            errorMessage = friendlyError(err, "Couldn’t send approval decision to Mac vault."),
                        )
                    }
                }
                false
            },
        )
    }

    /**
     * Requests revocation of another phone through an authenticated E2EE v2 request to the
     * paired Mac Vault so a lost phone can be cut off away from the Mac (spec §8.4).
     */
    suspend fun revokeOtherDevice(targetDeviceId: String): Boolean {
        val creds = runCatching { vaultCredentialsProvider() }.getOrNull() ?: return false
        if (targetDeviceId == creds.deviceId) return false

        _state.update { it.copy(busy = true, errorMessage = null, statusMessage = null) }
        val result = runCatching {
            vaultDeviceClientFactory(creds).revokeDevice(
                targetDeviceId = targetDeviceId,
                reason = "revoked_by_paired_phone",
            )
        }
        return result.fold(
            onSuccess = {
                val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
                _state.update {
                    it.copy(
                        accountDevices = it.accountDevices.filterNot { d -> d.deviceId == targetDeviceId },
                        statusMessage = "Device revoked. Its next sync will fail and its account session was ended.",
                        busy = false,
                    )
                }
                refreshPairedVaultPeerState(creds, session?.sessionToken)
                true
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                if (err is VaultDeviceHttpException && err.isRevokedOrUnauthorized) {
                    handleRevokedByVault()
                } else {
                    _state.update {
                        it.copy(
                            busy = false,
                            errorMessage = friendlyError(err, "Couldn’t revoke device on Mac vault."),
                        )
                    }
                }
                false
            },
        )
    }

    /**
     * Signs out on this phone (spec §8.4, §13 criterion 13):
     * - Best-effort revokes this phone at the Mac Vault (E2EE v2) and control plane, and ends the session.
     * - Always deletes local account session + vault credentials and stops sync, even offline.
     * - Keeps all local workouts, gyms, routines, and health data intact on this phone.
     */
    suspend fun signOut() {
        cancelApprovalPolling()
        cancelAllDiscoveryWork()
        consecutiveDiscoveryFailures = 0
        consecutivePollFailures = 0
        automaticRenewalCount = 0
        autoRetrySuppressedByKeyMismatch = false
        _state.update { it.copy(busy = true, errorMessage = null, statusMessage = null) }

        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull()
        val creds = runCatching { vaultCredentialsProvider() }.getOrNull()
        val deviceId = creds?.deviceId ?: session?.deviceId

        var vaultRevoked = false
        if (creds != null) {
            vaultRevoked = runCatching {
                vaultDeviceClientFactory(creds).revokeDevice(
                    targetDeviceId = creds.deviceId,
                    reason = "phone_sign_out",
                )
                true
            }.getOrDefault(false)
        }

        var controlPlaneRevoked = false
        if (session != null) {
            if (!deviceId.isNullOrBlank()) {
                controlPlaneRevoked = runCatching {
                    controlPlaneClient.revokeDevice(
                        sessionToken = session.sessionToken,
                        deviceId = deviceId,
                        reason = "phone_sign_out",
                    )
                    true
                }.getOrDefault(false)
            }
            val logoutOk = runCatching {
                controlPlaneClient.logout(session.sessionToken)
                true
            }.getOrDefault(false)
            controlPlaneRevoked = controlPlaneRevoked || logoutOk
        }

        // Always clear local credentials & account session, keeping all local health/workout data.
        sessionStore.clearPendingAuth()
        sessionStore.clearSession()
        applyVaultCredentials(null)
        onVaultUnlinked()

        val remoteNeeded = creds != null || session != null
        val offlineWarning = if (remoteNeeded && !vaultRevoked && !controlPlaneRevoked) {
            "Signed out on this phone and stopped sync. Your local workouts stay on this phone. Couldn’t reach your Mac vault or account server — revoke this phone on your Mac if needed."
        } else {
            "Signed out and stopped sync. Your local workouts and health data stay on this phone."
        }

        _state.update {
            it.copy(
                signedInUser = null,
                sessionExpired = false,
                pairedVault = null,
                discoveredVault = null,
                phase = AccountPairingPhase.Idle,
                pendingPeerApprovals = emptyList(),
                accountDevices = emptyList(),
                unsyncedLocalChangeCount = runCatching { unsyncedCountProvider() }.getOrDefault(0),
                revokedNotice = null,
                statusMessage = offlineWarning,
                errorMessage = null,
                busy = false,
            )
        }
    }

    /**
     * Ends all web and phone sessions and marks all account-linked phones for revocation at
     * the vault (spec §8.4, §13 criterion 13). Manually paired phones remain unaffected.
     */
    suspend fun signOutEverywhere(): Boolean {
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull() ?: return false
        cancelApprovalPolling()
        cancelAllDiscoveryWork()
        _state.update { it.copy(busy = true, errorMessage = null, statusMessage = null) }

        val result = runCatching {
            controlPlaneClient.logoutEverywhere(session.sessionToken)
        }
        return result.fold(
            onSuccess = { resp ->
                val creds = runCatching { vaultCredentialsProvider() }.getOrNull()
                if (creds != null) {
                    runCatching {
                        vaultDeviceClientFactory(creds).revokeDevice(
                            targetDeviceId = creds.deviceId,
                            reason = "logout_everywhere",
                        )
                    }
                }
                sessionStore.clearPendingAuth()
                sessionStore.clearSession()
                applyVaultCredentials(null)
                onVaultUnlinked()
                _state.update {
                    it.copy(
                        signedInUser = null,
                        sessionExpired = false,
                        pairedVault = null,
                        discoveredVault = null,
                        phase = AccountPairingPhase.Idle,
                        pendingPeerApprovals = emptyList(),
                        accountDevices = emptyList(),
                        statusMessage = "Signed out everywhere (${resp.revokedSessions} sessions ended, ${resp.revokedDevices} account-linked devices revoked). Local data stays on this phone.",
                        errorMessage = null,
                        busy = false,
                    )
                }
                true
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                _state.update {
                    it.copy(
                        busy = false,
                        errorMessage = friendlyError(err, "Couldn’t sign out everywhere."),
                    )
                }
                false
            },
        )
    }

    /**
     * Unlinks the primary Mac Vault from the Google account (spec §8.5 step 6, §13 criterion 15).
     */
    suspend fun unlinkVault(): Boolean {
        val session = runCatching { sessionStore.loadSessionOrNull() }.getOrNull() ?: return false
        val vaultId = _state.value.discoveredVault?.id
            ?: _state.value.pairedVault?.vaultId
            ?: session.linkedVaultId
            ?: return false

        cancelApprovalPolling()
        _state.update { it.copy(busy = true, errorMessage = null, statusMessage = null) }

        val result = runCatching {
            controlPlaneClient.unlinkVault(session.sessionToken, vaultId)
        }
        return result.fold(
            onSuccess = {
                applyVaultCredentials(null)
                onVaultUnlinked()
                runCatching {
                    sessionStore.saveSession(
                        session.copy(
                            linkedVaultId = null,
                            linkedVaultName = null,
                            linkedVaultPubkeyHex = null,
                        ),
                    )
                }
                _state.update {
                    it.copy(
                        pairedVault = null,
                        discoveredVault = null,
                        phase = AccountPairingPhase.NoVaultLinked(wasPreviouslyLinked = true),
                        pendingPeerApprovals = emptyList(),
                        accountDevices = emptyList(),
                        statusMessage = "Vault unlinked. Automatic discovery stopped and account-linked phones will need to pair again. Existing data stays where it is.",
                        errorMessage = null,
                        busy = false,
                    )
                }
                true
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                _state.update {
                    it.copy(
                        busy = false,
                        errorMessage = friendlyError(err, "Couldn’t unlink Mac vault."),
                    )
                }
                false
            },
        )
    }

    /** Disconnects a manually paired vault locally without deleting workout/health data. */
    fun disconnectManualVaultLocally() {
        cancelApprovalPolling()
        applyVaultCredentials(null)
        onVaultUnlinked()
        _state.update {
            it.copy(
                pairedVault = null,
                pendingPeerApprovals = emptyList(),
                phase = AccountPairingPhase.Idle,
                statusMessage = "Disconnected from Mac vault. Your local workouts stay on this phone.",
                errorMessage = null,
            )
        }
    }

    fun dismissBannerMessages() {
        _state.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    /**
     * Called when sync or vault communication reports `401` / `403 device_revoked`.
     * Stops sync and requires a fresh sign-in followed by an explicit reconnect.
     */
    fun handleRevokedByVault() {
        cancelApprovalPolling()
        cancelAllDiscoveryWork()
        runCatching { sessionStore.requireReconnect() }
        sessionStore.clearSession()
        sessionStore.clearPendingAuth()
        applyVaultCredentials(null)
        onVaultUnlinked()
        _state.update {
            it.copy(
                signedInUser = null,
                pairedVault = null,
                discoveredVault = null,
                pendingPeerApprovals = emptyList(),
                accountDevices = emptyList(),
                phase = AccountPairingPhase.Idle,
                revokedNotice = REVOKED_NOTICE,
                statusMessage = null,
                errorMessage = null,
                busy = false,
            )
        }
    }

    /** A relay route change is distinct from a transient offline Mac or a revoked device. */
    fun handleVaultRoutingChange(statusCode: Int) {
        if (statusCode == 410) {
            applyVaultCredentials(null)
            onVaultUnlinked()
            sessionStore.loadSessionOrNull()?.let {
                sessionStore.saveSession(it.copy(linkedVaultId = null, linkedVaultName = null, linkedVaultPubkeyHex = null))
            }
            _state.update {
                it.copy(
                    pairedVault = null,
                    discoveredVault = null,
                    phase = AccountPairingPhase.NoVaultLinked(wasPreviouslyLinked = true),
                    statusMessage = "Your Mac vault was unlinked. Local workouts stay on this phone.",
                    busy = false,
                )
            }
            scheduleDiscoveryRetryIfEligible()
        } else if (statusCode == 409) {
            pauseVaultSyncWithoutDeletingKeys()
            _state.update {
                it.copy(
                    pairedVault = null,
                    phase = AccountPairingPhase.Idle,
                    statusMessage = "Your account now uses a different vault. Review it in Account settings.",
                    busy = false,
                )
            }
            if (_state.value.isSignedIn) launchForegroundDiscovery { discoverAndReconcileVault() }
        }
    }

    fun close() {
        cancelApprovalPolling()
        cancelAllDiscoveryWork()
    }

    private suspend fun attachExistingPairedPhone(
        session: StoredAccountSession,
        existingCreds: VaultSyncCredentials,
        discovered: VaultSummary,
        discoveredPubkeyHex: String,
    ) {
        val phonePubkeyB64 = runCatching {
            val localHex = if (BuildConfig.DEBUG && !existingCreds.debugPrivateKeyHex.isNullOrBlank()) {
                app.hearthfit.android.ui.health.E2eeKeypair.fromSecretHex(existingCreds.debugPrivateKeyHex).publicHex()
            } else {
                keyStoreProvider().publicKeyHex()
            }
            AccountCrypto.encodeX25519PubkeyBase64(localHex)
        }.getOrElse { err ->
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Paired,
                    busy = false,
                    errorMessage = "Couldn’t read device public key: ${err.message ?: "Keystore error"}",
                )
            }
            return
        }

        val attachResult = runCatching {
            controlPlaneClient.attachExistingDevice(
                sessionToken = session.sessionToken,
                body = AttachExistingDeviceRequest(
                    vaultId = discovered.id,
                    deviceId = existingCreds.deviceId,
                    ecosystem = "android",
                    displayName = deviceDisplayNameProvider(),
                    devicePubkeyX25519 = phonePubkeyB64,
                ),
            )
        }
        attachResult.onFailure { err ->
            if (err is CancellationException) throw err
            _state.update {
                it.copy(
                    discoveredVault = discovered,
                    pairedVault = existingCreds.toPairedVaultSummary(session),
                    phase = AccountPairingPhase.Paired,
                    busy = false,
                    errorMessage = friendlyError(err, "Couldn’t attach existing pairing to your account."),
                )
            }
            return
        }

        if (existingCreds.syncPaused || existingCreds.accountVaultId == null) {
            applyVaultCredentials(existingCreds.copy(syncPaused = false, accountVaultId = discovered.id))
        }
        // Best-effort attach on Mac Vault over E2EE v2 so Mac Vault knows this device is account-linked.
        runCatching {
            vaultDeviceClientFactory(existingCreds).attachAccount(
                accountSub = session.user.googleSub,
                sessionId = session.sessionId,
            )
        }

        val updatedSession = session.copy(
            deviceId = existingCreds.deviceId,
            linkedVaultId = discovered.id,
            linkedVaultName = discovered.deviceName,
            linkedVaultPubkeyHex = discoveredPubkeyHex,
        )
        runCatching { sessionStore.saveSession(updatedSession) }

        _state.update {
            it.copy(
                deviceId = existingCreds.deviceId,
                discoveredVault = discovered,
                pairedVault = existingCreds.toPairedVaultSummary(updatedSession),
                phase = AccountPairingPhase.Paired,
                statusMessage = "Account attached to your existing vault pairing. Keys and queued changes were kept.",
                errorMessage = null,
                busy = false,
            )
        }

        refreshPairedVaultPeerState(existingCreds, updatedSession.sessionToken)
        onVaultLinked(existingCreds)
    }

    private suspend fun completeSealedEnrollment(
        waiting: AccountPairingPhase.AwaitingApproval,
        session: StoredAccountSession,
        sealedWire: SealedEnrollmentWire,
    ) {
        _state.update { it.copy(phase = AccountPairingPhase.CompletingEnrollment, busy = true) }

        val deviceId = sessionStore.getOrCreateDeviceId(session.deviceId)
        val unsealResult = runCatching {
            val phoneKeypair = keyStoreProvider().getOrCreateKeypair()
            try {
                AccountCrypto.openSealedEnrollment(
                    phoneKeypair = phoneKeypair,
                    expectedVaultPubkey = waiting.vault.vaultPubkeyX25519,
                    requestId = waiting.requestId,
                    deviceId = deviceId,
                    expectedMatchCode = waiting.matchCode,
                    wire = sealedWire,
                )
            } finally {
                phoneKeypair.destroy()
            }
        }

        val payload = unsealResult.getOrElse { err ->
            val msg = if (err is GeneralSecurityException) {
                "Rejected vault enrollment: ${err.message ?: "E2EE verification failed"}"
            } else {
                friendlyError(err, "Couldn’t verify encrypted vault credentials.")
            }
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = msg,
                )
            }
            return
        }

        // Pin the authenticated key and vault id. Only the trusted account origin
        // determines the destination. Ignore any legacy relay URL in the payload.
        if (payload.vaultId?.let { it != waiting.vault.id } == true ||
            !VaultSyncCredentials.isAccountVaultId(waiting.vault.id)
        ) {
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Couldn’t verify the sync destination. Check your Mac vault and try again.",
                )
            }
            return
        }

        val vaultPubkeyHex = AccountCrypto.normalizeX25519PubkeyHex(payload.vaultPubkeyX25519)
        val credentials = VaultSyncCredentials(
            accountVaultId = waiting.vault.id,
            deviceId = deviceId,
            deviceToken = payload.deviceToken,
            vaultPublicKeyHex = vaultPubkeyHex,
        )

        runCatching { applyVaultCredentials(credentials) }.onFailure { err ->
            _state.update {
                it.copy(
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Couldn’t save vault credentials: ${err.message ?: "storage error"}",
                )
            }
            return
        }

        val updatedSession = session.copy(
            deviceId = deviceId,
            linkedVaultId = waiting.vault.id,
            linkedVaultName = waiting.vault.deviceName,
            linkedVaultPubkeyHex = vaultPubkeyHex,
        )
        runCatching { sessionStore.saveSession(updatedSession) }

        // Scrub sealed ciphertext from control plane once credentials are durably stored.
        runCatching {
            controlPlaneClient.ackApprovalRequest(updatedSession.sessionToken, waiting.requestId)
        }

        _state.update {
            it.copy(
                deviceId = deviceId,
                pairedVault = credentials.toPairedVaultSummary(updatedSession),
                phase = AccountPairingPhase.Paired,
                statusMessage = "Connected to ${waiting.vault.deviceName}. Sync is end-to-end encrypted.",
                errorMessage = null,
                busy = false,
            )
        }

        refreshPairedVaultPeerState(credentials, updatedSession.sessionToken)
        onVaultLinked(credentials)
    }

    private suspend fun refreshPairedVaultPeerState(
        creds: VaultSyncCredentials,
        sessionToken: String?,
    ) {
        val pendingResult = runCatching {
            vaultDeviceClientFactory(creds).listPendingEnrollments()
        }
        pendingResult.onSuccess { resp ->
            _state.update { it.copy(pendingPeerApprovals = resp.pendingEnrollments) }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            if (err is VaultDeviceHttpException && err.isRevokedOrUnauthorized) {
                handleRevokedByVault()
                return
            }
        }

        if (!sessionToken.isNullOrBlank()) {
            runCatching { controlPlaneClient.listDevices(sessionToken) }
                .onSuccess { resp ->
                    _state.update {
                        it.copy(accountDevices = resp.devices.filter { d -> d.status == "active" })
                    }
                }
        }
    }

    private fun handleExpiredOrRevokedAccountSession(existingCreds: VaultSyncCredentials?) {
        if (existingCreds != null) {
            // Spec §8.4: Account session expiry does NOT stop an approved phone's E2EE v2 sync.
            _state.update {
                it.copy(
                    sessionExpired = true,
                    phase = AccountPairingPhase.Paired,
                    busy = false,
                    errorMessage = "Your Google account session expired. Sign in again to manage your account. Your encrypted vault sync keeps working.",
                )
            }
        } else {
            sessionStore.clearSession()
            _state.update {
                it.copy(
                    signedInUser = null,
                    sessionExpired = true,
                    phase = AccountPairingPhase.Idle,
                    busy = false,
                    errorMessage = "Your Google account session expired. Sign in again to discover your Mac vault.",
                )
            }
        }
    }

    private fun handleNoLinkedVault(
        session: StoredAccountSession,
        existingCreds: VaultSyncCredentials?,
    ) {
        val wasLinkedToAccountVault = !session.linkedVaultId.isNullOrBlank() &&
            existingCreds != null &&
            session.linkedVaultPubkeyHex != null &&
            AccountCrypto.constantTimeEquals(
                AccountCrypto.normalizeX25519PubkeyHex(existingCreds.vaultPublicKeyHex),
                session.linkedVaultPubkeyHex,
            )

        if (wasLinkedToAccountVault) {
            applyVaultCredentials(null)
            onVaultUnlinked()
            runCatching {
                sessionStore.saveSession(
                    session.copy(
                        linkedVaultId = null,
                        linkedVaultName = null,
                        linkedVaultPubkeyHex = null,
                    ),
                )
            }
            _state.update {
                it.copy(
                    pairedVault = null,
                    discoveredVault = null,
                    pendingPeerApprovals = emptyList(),
                    phase = AccountPairingPhase.NoVaultLinked(wasPreviouslyLinked = true),
                    busy = false,
                    statusMessage = "Your Mac vault was unlinked. Local workouts stay on this phone.",
                    errorMessage = null,
                )
            }
            return
        }

        _state.update {
            it.copy(
                discoveredVault = null,
                phase = if (existingCreds != null) {
                    AccountPairingPhase.Paired
                } else {
                    AccountPairingPhase.NoVaultLinked(wasPreviouslyLinked = false)
                },
                busy = false,
                errorMessage = null,
            )
        }
    }

    private fun startApprovalPolling(
        pollIntervalSeconds: Int,
        pollImmediately: Boolean = false,
    ) {
        cancelApprovalPolling()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val myJob = kotlin.coroutines.coroutineContext[Job]
            var first = true
            while (approvalPollJob === myJob && _state.value.phase is AccountPairingPhase.AwaitingApproval) {
                if (!(first && pollImmediately)) {
                    val waitSec = if (consecutivePollFailures > 0) {
                        AccountDiscoveryRetryPolicy.backoffSeconds(
                            attempt = consecutivePollFailures,
                            baseSeconds = pollIntervalSeconds,
                        )
                    } else {
                        pollIntervalSeconds
                    }
                    sleepMs(waitSec * 1000L)
                }
                first = false
                if (approvalPollJob !== myJob || _state.value.phase !is AccountPairingPhase.AwaitingApproval) break
                pollApprovalOnce()
            }
        }
        approvalPollJob = job
        job.start()
    }

    private suspend fun cancelOtherApprovalPolling() {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        val job = approvalPollJob
        approvalPollJob = null
        if (job != null && job !== currentJob) {
            job.cancel()
        }
    }

    private fun cancelApprovalPolling() {
        approvalPollJob?.cancel()
        approvalPollJob = null
    }

    private fun fallbackIdleOrPairedPhase(): AccountPairingPhase =
        if (runCatching { vaultCredentialsProvider() }.getOrNull() != null) {
            AccountPairingPhase.Paired
        } else {
            AccountPairingPhase.Idle
        }

    private fun VaultSyncCredentials.toPairedVaultSummary(
        session: StoredAccountSession?,
    ): PairedVaultSummary {
        val normHex = runCatching {
            AccountCrypto.normalizeX25519PubkeyHex(vaultPublicKeyHex)
        }.getOrDefault(vaultPublicKeyHex)
        val fp = runCatching {
            AccountCrypto.computePublicKeyFingerprint(normHex)
        }.getOrDefault(normHex.take(8).uppercase())
        val matchesLinked = session?.linkedVaultPubkeyHex != null &&
            AccountCrypto.constantTimeEquals(normHex, session.linkedVaultPubkeyHex)
        return PairedVaultSummary(
            deviceId = deviceId,
            baseUrl = baseUrl,
            vaultId = if (matchesLinked) session?.linkedVaultId else null,
            vaultName = if (matchesLinked) session?.linkedVaultName else null,
            vaultPubkeyHex = normHex,
            vaultFingerprint = fp,
            accountLinked = matchesLinked,
        )
    }

    companion object {
        fun isAuthCallbackUri(uri: Uri?): Boolean {
            if (uri == null) return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase() ?: return false
            val path = uri.path?.trimEnd('/')?.lowercase().orEmpty()
            val schemeAllowed = scheme == "app.hearthfit.android" || scheme == "hearthfit"
            return schemeAllowed && host == "auth" && path == "/callback"
        }

        internal fun mapMobileAuthError(errorCode: String): String = when (errorCode.lowercase()) {
            "account_not_allowed" ->
                "This Google account isn’t allowed to access this Hearth Fit vault."
            "allowlist_unconfigured" ->
                "Account sign-in is disabled because the server allowlist isn’t configured."
            "oauth_unconfigured" ->
                "Google sign-in isn’t configured on the account server yet."
            "email_unverified" ->
                "Your Google account email must be verified before signing in."
            "access_denied" ->
                "Google sign-in was cancelled."
            "invalid_state" ->
                "Sign-in security verification failed. Please try signing in again."
            else ->
                "Google sign-in failed ($errorCode). Please try again."
        }

        private fun friendlyError(err: Throwable, fallback: String): String = when (err) {
            is AccountApiException -> err.message.ifBlank { fallback }
            is VaultDeviceHttpException -> err.message.ifBlank { fallback }
            is IOException -> err.message?.takeIf { it.isNotBlank() } ?: fallback
            else -> err.message?.takeIf { it.isNotBlank() } ?: fallback
        }

        private fun defaultAndroidDeviceDisplayName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
            val combined = when {
                model.isEmpty() && manufacturer.isEmpty() -> "Android Phone"
                model.isEmpty() -> manufacturer
                manufacturer.isEmpty() -> model
                model.startsWith(manufacturer, ignoreCase = true) -> model
                else -> "$manufacturer $model"
            }
            return combined.take(80)
        }
    }
}
