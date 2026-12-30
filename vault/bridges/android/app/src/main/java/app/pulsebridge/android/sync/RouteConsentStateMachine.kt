package app.pulsebridge.android.sync

/**
 * Privacy-locked Stage-2 GPS consent state machine for Android Health Connect `ExerciseRouteRequestContract()`.
 * - Route map & coordinates remain concealed before explicit Allow AND after Cancel/Denied.
 * - Attaching updates both pending route count and workout state atomically (no stale background notice).
 */
enum class RouteConsentState {
    PENDING_APPROVAL,
    SYSTEM_DIALOG_OPEN,
    DENIED_CONCEALED,
    SENDING_E2EE,
    ATTACHED_COMPLETE,
}

data class PendingRouteUiModel(
    val workoutId: String,
    val title: String,
    val state: RouteConsentState = RouteConsentState.PENDING_APPROVAL,
) {
    val shouldRevealRoutePreview: Boolean
        get() = state == RouteConsentState.SENDING_E2EE || state == RouteConsentState.ATTACHED_COMPLETE

    val pendingApprovalCount: Int
        get() = if (state == RouteConsentState.ATTACHED_COMPLETE) 0 else 1

    fun openSystemConsent(): PendingRouteUiModel =
        copy(state = RouteConsentState.SYSTEM_DIALOG_OPEN)

    fun onSystemConsentDenied(): PendingRouteUiModel =
        copy(state = RouteConsentState.DENIED_CONCEALED)

    fun onSystemConsentAllowed(): PendingRouteUiModel =
        copy(state = RouteConsentState.SENDING_E2EE)

    fun onVaultRouteAttached(): PendingRouteUiModel =
        copy(state = RouteConsentState.ATTACHED_COMPLETE)
}
