package app.hearthfit.android.ui.onboarding

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class OnboardingV2Path(val wireValue: String) {
    Google("google"),
    Offline("offline"),
    ;

    companion object {
        fun fromWire(raw: String?): OnboardingV2Path? =
            entries.firstOrNull { it.wireValue == raw }
    }
}

enum class OnboardingV2Step(val wireValue: String) {
    Choice("choice"),
    VaultConnection("vault_connection"),
    HealthPermissions("health_permissions"),
    ;

    companion object {
        fun fromWire(raw: String?): OnboardingV2Step =
            entries.firstOrNull { it.wireValue == raw } ?: Choice
    }
}

sealed interface OnboardingV2Screen1Notice {
    val title: String
    val body: String
    val primaryRetryLabel: String

    data object Cancelled : OnboardingV2Screen1Notice {
        override val title = "Sign-in cancelled."
        override val body = "You can try Google again or use offline with no account."
        override val primaryRetryLabel = "Try Google again"
    }

    data object AccountNotAllowed : OnboardingV2Screen1Notice {
        override val title = "This Google account doesn’t have access to Hearth Fit."
        override val body = "Try another account or use offline."
        override val primaryRetryLabel = "Try another account"
    }

    data object NoNetwork : OnboardingV2Screen1Notice {
        override val title = "Sign-in needs a connection."
        override val body = "Reconnect and retry, or start offline now and link Google later in Settings."
        override val primaryRetryLabel = "Retry"
    }

    data class Error(val detail: String) : OnboardingV2Screen1Notice {
        override val title = "Couldn’t complete Google sign-in."
        override val body = detail
        override val primaryRetryLabel = "Retry"
    }
}

data class OnboardingV2UiState(
    val hasCompletedOnboarding: Boolean = false,
    val chosenPath: OnboardingV2Path? = null,
    val step: OnboardingV2Step = OnboardingV2Step.Choice,
    val isExistingUserUpgrade: Boolean = false,
    val upgradeLinkCardDismissed: Boolean = false,
    val pendingApprovalCardDismissed: Boolean = false,
    val lastPendingRequestId: String? = null,
    val screen1Notice: OnboardingV2Screen1Notice? = null,
    val isVaultPaired: Boolean = false,
    val isGoogleAccountLinked: Boolean = false,
    val isGoogleSignedIn: Boolean = false,
) {
    val shouldPresentOnboarding: Boolean
        get() = !hasCompletedOnboarding

    /**
     * Suppresses all Google/vault connection prompts on Today and Health when offline
     * (spec §9 criterion 8).
     */
    val shouldSuppressConnectionPrompts: Boolean
        get() = chosenPath == OnboardingV2Path.Offline && !isVaultPaired && !isGoogleSignedIn

    /**
     * One-time dismissible "Link Google" card on Today ONLY for existing manually-paired users
     * upgrading to onboarding v2 (spec §9 criteria 22 & 23).
     */
    val shouldShowUpgradeLinkGoogleCard: Boolean
        get() = hasCompletedOnboarding &&
            isExistingUserUpgrade &&
            isVaultPaired &&
            !isGoogleAccountLinked &&
            !isGoogleSignedIn &&
            !upgradeLinkCardDismissed

    val stepPillText: String
        get() = when {
            chosenPath == OnboardingV2Path.Google && step == OnboardingV2Step.VaultConnection ->
                "Step 2 of 3"
            chosenPath == OnboardingV2Path.Google && step == OnboardingV2Step.HealthPermissions ->
                "Step 3 of 3 · Skippable"
            chosenPath == OnboardingV2Path.Offline && step == OnboardingV2Step.HealthPermissions ->
                "Step 2 of 2 · Skippable"
            else -> ""
        }
}

/**
 * Persisted Onboarding v2 state machine for Android (1:1 parity with iOS `OnboardingV2Store`).
 *
 * Persists every step immediately to [SharedPreferences] before external browser/permission
 * transitions so Android Activity recreation never loses onboarding progress.
 */
class OnboardingV2Store(
    private val prefs: SharedPreferences,
) {
    private val _state = MutableStateFlow(loadPersistedState())
    val state: StateFlow<OnboardingV2UiState> = _state.asStateFlow()

    val current: OnboardingV2UiState get() = _state.value

    private fun loadPersistedState(): OnboardingV2UiState = OnboardingV2UiState(
        hasCompletedOnboarding = prefs.getBoolean(KEY_COMPLETED, false),
        chosenPath = OnboardingV2Path.fromWire(prefs.getString(KEY_PATH, null)),
        step = OnboardingV2Step.fromWire(prefs.getString(KEY_STEP, null)),
        isExistingUserUpgrade = prefs.getBoolean(KEY_EXISTING_UPGRADE, false),
        upgradeLinkCardDismissed = prefs.getBoolean(KEY_UPGRADE_DISMISSED, false),
        pendingApprovalCardDismissed = prefs.getBoolean(KEY_PENDING_DISMISSED, false),
        lastPendingRequestId = prefs.getString(KEY_LAST_PENDING_REQ, null),
    )

    fun reconcileLaunchState(
        hasExistingTrainingData: Boolean,
        isPaired: Boolean,
        isAccountLinked: Boolean,
        isSignedIn: Boolean,
    ) {
        _state.update { cur ->
            var next = cur.copy(
                isVaultPaired = isPaired,
                isGoogleAccountLinked = isAccountLinked,
                isGoogleSignedIn = isSignedIn,
            )
            // A pairing or restore can finish during the Google flow. Only classify
            // installs that have never chosen a v2 path as upgrades.
            if (!next.hasCompletedOnboarding && next.chosenPath == null && (hasExistingTrainingData || isPaired)) {
                val upgradedPath = when {
                    isAccountLinked || isSignedIn -> OnboardingV2Path.Google
                    !isPaired -> OnboardingV2Path.Offline
                    else -> next.chosenPath
                }
                next = next.copy(
                    hasCompletedOnboarding = true,
                    isExistingUserUpgrade = true,
                    chosenPath = upgradedPath,
                )
            }
            if (isAccountLinked && !next.upgradeLinkCardDismissed) {
                next = next.copy(upgradeLinkCardDismissed = true)
            }
            next
        }
        persist(_state.value)
    }

    fun updateConnectionState(
        isPaired: Boolean,
        isAccountLinked: Boolean,
        isSignedIn: Boolean,
        pendingRequestId: String?,
        errorMessage: String? = null,
    ) {
        _state.update { cur ->
            var next = cur.copy(
                isVaultPaired = isPaired,
                isGoogleAccountLinked = isAccountLinked,
                isGoogleSignedIn = isSignedIn,
            )
            if (isAccountLinked && !next.upgradeLinkCardDismissed) {
                next = next.copy(upgradeLinkCardDismissed = true)
            }
            if (!pendingRequestId.isNullOrBlank() && pendingRequestId != next.lastPendingRequestId) {
                next = next.copy(
                    lastPendingRequestId = pendingRequestId,
                    pendingApprovalCardDismissed = false,
                )
            } else if (isPaired) {
                next = next.copy(
                    lastPendingRequestId = null,
                    pendingApprovalCardDismissed = false,
                )
            }
            if (!next.hasCompletedOnboarding &&
                next.chosenPath == OnboardingV2Path.Google &&
                next.step == OnboardingV2Step.Choice
            ) {
                if (isSignedIn) {
                    next = next.copy(
                        step = OnboardingV2Step.VaultConnection,
                        screen1Notice = null,
                    )
                } else if (!errorMessage.isNullOrBlank()) {
                    next = next.copy(screen1Notice = classifySignInError(errorMessage))
                }
            }
            next
        }
        persist(_state.value)
    }

    fun prepareForGoogleSignIn() {
        _state.update {
            it.copy(
                chosenPath = OnboardingV2Path.Google,
                step = OnboardingV2Step.Choice,
                screen1Notice = null,
            )
        }
        persist(_state.value)
    }

    fun handleGoogleSignInSucceeded() {
        _state.update {
            it.copy(
                chosenPath = OnboardingV2Path.Google,
                step = OnboardingV2Step.VaultConnection,
                screen1Notice = null,
            )
        }
        persist(_state.value)
    }

    fun handleGoogleSignInError(message: String?) {
        _state.update {
            it.copy(
                step = OnboardingV2Step.Choice,
                screen1Notice = classifySignInError(message),
            )
        }
        persist(_state.value)
    }

    fun chooseOffline() {
        _state.update {
            it.copy(
                chosenPath = OnboardingV2Path.Offline,
                step = OnboardingV2Step.HealthPermissions,
                screen1Notice = null,
            )
        }
        persist(_state.value)
    }

    fun advanceFromVaultConnection() {
        _state.update { it.copy(step = OnboardingV2Step.HealthPermissions) }
        persist(_state.value)
    }

    /**
     * Returns true if back navigation was consumed inside onboarding, or false if on Screen 1
     * (so system Back leaves the app without deleting any data).
     */
    fun goBack(): Boolean {
        val cur = _state.value
        val previousStep = when (cur.step) {
            OnboardingV2Step.Choice -> return false
            OnboardingV2Step.VaultConnection -> OnboardingV2Step.Choice
            OnboardingV2Step.HealthPermissions ->
                if (cur.chosenPath == OnboardingV2Path.Google) {
                    OnboardingV2Step.VaultConnection
                } else {
                    OnboardingV2Step.Choice
                }
        }
        _state.update { it.copy(step = previousStep) }
        persist(_state.value)
        return true
    }

    fun completeOnboarding() {
        _state.update {
            it.copy(
                hasCompletedOnboarding = true,
                screen1Notice = null,
            )
        }
        persist(_state.value)
    }

    fun dismissUpgradeLinkGoogleCard() {
        _state.update { it.copy(upgradeLinkCardDismissed = true) }
        persist(_state.value)
    }

    fun dismissPendingApprovalCard() {
        _state.update { it.copy(pendingApprovalCardDismissed = true) }
        persist(_state.value)
    }

    /** Spec §8 Sign-out: go to Today in offline mode without repeating onboarding or showing prompts. */
    fun enterOfflineModeAfterSignOut() {
        _state.update {
            it.copy(
                hasCompletedOnboarding = true,
                chosenPath = OnboardingV2Path.Offline,
                isVaultPaired = false,
                isGoogleAccountLinked = false,
                isGoogleSignedIn = false,
                pendingApprovalCardDismissed = false,
                lastPendingRequestId = null,
            )
        }
        persist(_state.value)
    }

    fun resetForAppReset() {
        _state.value = OnboardingV2UiState()
        prefs.edit().clear().apply()
    }

    private fun persist(st: OnboardingV2UiState) {
        prefs.edit()
            .putBoolean(KEY_COMPLETED, st.hasCompletedOnboarding)
            .putString(KEY_PATH, st.chosenPath?.wireValue)
            .putString(KEY_STEP, st.step.wireValue)
            .putBoolean(KEY_EXISTING_UPGRADE, st.isExistingUserUpgrade)
            .putBoolean(KEY_UPGRADE_DISMISSED, st.upgradeLinkCardDismissed)
            .putBoolean(KEY_PENDING_DISMISSED, st.pendingApprovalCardDismissed)
            .putString(KEY_LAST_PENDING_REQ, st.lastPendingRequestId)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "hearthfit_onboarding_v2"
        private const val KEY_COMPLETED = "completed"
        private const val KEY_PATH = "chosen_path"
        private const val KEY_STEP = "step"
        private const val KEY_EXISTING_UPGRADE = "is_existing_upgrade"
        private const val KEY_UPGRADE_DISMISSED = "upgrade_card_dismissed"
        private const val KEY_PENDING_DISMISSED = "pending_approval_dismissed"
        private const val KEY_LAST_PENDING_REQ = "last_pending_request_id"

        fun create(context: Context): OnboardingV2Store =
            OnboardingV2Store(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        internal fun classifySignInError(message: String?): OnboardingV2Screen1Notice {
            val raw = message.orEmpty().lowercase()
            return when {
                raw.contains("not allowed") || raw.contains("account_not_allowed") || raw.contains("doesn't have access") ->
                    OnboardingV2Screen1Notice.AccountNotAllowed
                raw.contains("cancel") ->
                    OnboardingV2Screen1Notice.Cancelled
                raw.contains("offline") || raw.contains("network") || raw.contains("internet") ||
                    raw.contains("connect") || raw.contains("unreachable") ->
                    OnboardingV2Screen1Notice.NoNetwork
                else -> {
                    val trimmed = message?.trim().orEmpty()
                    OnboardingV2Screen1Notice.Error(
                        trimmed.ifEmpty { "Try another account or use offline." },
                    )
                }
            }
        }
    }
}
