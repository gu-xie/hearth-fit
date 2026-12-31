package app.hearthfit.android.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal const val DEFAULT_ACCOUNT_CONTROL_PLANE_URL = "https://app.hearthfit.app"
internal const val ANDROID_AUTH_REDIRECT_URI = "app.hearthfit.android://auth/callback"
internal const val HEARTHFIT_AUTH_REDIRECT_URI = "hearthfit://auth/callback"

@Serializable
internal data class ApiErrorEnvelope(
    val error: String = "",
    val code: String = "",
)

@Serializable
internal data class AccountUserView(
    val id: String,
    @SerialName("google_sub") val googleSub: String,
    val email: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("last_login_at") val lastLoginAt: String? = null,
)

@Serializable
internal data class AuthStatusResponse(
    @SerialName("auth_mode") val authMode: String = "google_oauth",
    @SerialName("google_configured") val googleConfigured: Boolean = false,
    @SerialName("allowlist_configured") val allowlistConfigured: Boolean = false,
    @SerialName("public_url") val publicUrl: String = DEFAULT_ACCOUNT_CONTROL_PLANE_URL,
    val authenticated: Boolean = false,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("session_kind") val sessionKind: String? = null,
    @SerialName("current_user") val currentUser: AccountUserView? = null,
)

@Serializable
internal data class MobileExchangeRequest(
    val code: String,
    @SerialName("code_verifier") val codeVerifier: String,
    @SerialName("redirect_uri") val redirectUri: String,
    @SerialName("device_id") val deviceId: String? = null,
    val platform: String = "android",
    @SerialName("device_name") val deviceName: String? = null,
)

@Serializable
internal data class MobileExchangeResponse(
    @SerialName("session_token") val sessionToken: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("expires_at") val expiresAt: String,
    val user: AccountUserView,
)

@Serializable
internal data class LogoutResponse(
    val ok: Boolean = true,
)

@Serializable
internal data class LogoutEverywhereRequest(
    val confirm: Boolean = true,
)

@Serializable
internal data class LogoutEverywhereResponse(
    val ok: Boolean = true,
    @SerialName("revoked_sessions") val revokedSessions: Int = 0,
    @SerialName("revoked_devices") val revokedDevices: Int = 0,
)

@Serializable
internal data class VaultSummary(
    val id: String,
    @SerialName("device_name") val deviceName: String,
    val os: String = "macos",
    @SerialName("app_version") val appVersion: String = "",
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String,
    @SerialName("vault_pubkey_fingerprint") val vaultPubkeyFingerprint: String = "",
    @SerialName("relay_url") val relayUrl: String? = null,
    @SerialName("is_primary") val isPrimary: Boolean = true,
    val online: Boolean = false,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
internal data class PrimaryVaultResponse(
    val vault: VaultSummary? = null,
    val reason: String? = null,
)

@Serializable
internal data class VaultUnlinkResponse(
    val ok: Boolean = true,
    @SerialName("unlinked_vault_id") val unlinkedVaultId: String = "",
    @SerialName("revoked_devices") val revokedDevices: Int = 0,
)

@Serializable
internal data class SealedEnrollmentWire(
    val version: Int,
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String,
    @SerialName("ephemeral_pubkey_b64") val ephemeralPubkeyB64: String,
    @SerialName("nonce_b64") val nonceB64: String,
    @SerialName("ciphertext_b64") val ciphertextB64: String,
)

@Serializable
internal data class SealedEnrollmentPayload(
    @SerialName("request_id") val requestId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("device_token") val deviceToken: String,
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String,
    @SerialName("relay_url") val relayUrl: String? = null,
    @SerialName("vault_id") val vaultId: String? = null,
    @SerialName("matching_code") val matchingCode: String? = null,
    @SerialName("approved_at") val approvedAt: String? = null,
)

@Serializable
internal data class CreateApprovalRequestBody(
    @SerialName("vault_id") val vaultId: String,
    @SerialName("device_id") val deviceId: String,
    val ecosystem: String = "android",
    @SerialName("display_name") val displayName: String,
    @SerialName("device_pubkey_x25519") val devicePubkeyX25519: String,
)

@Serializable
internal data class CreateApprovalRequestResponse(
    @SerialName("request_id") val requestId: String,
    @SerialName("vault_id") val vaultId: String,
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String,
    val status: String,
    @SerialName("match_code") val matchCode: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("poll_interval_seconds") val pollIntervalSeconds: Int = 2,
)

@Serializable
internal data class PollApprovalRequestResponse(
    @SerialName("request_id") val requestId: String,
    @SerialName("vault_id") val vaultId: String,
    val status: String,
    @SerialName("match_code") val matchCode: String = "",
    @SerialName("expires_at") val expiresAt: String = "",
    @SerialName("approved_at") val approvedAt: String? = null,
    @SerialName("approved_by") val approvedBy: String? = null,
    @SerialName("sealed_enrollment") val sealedEnrollment: SealedEnrollmentWire? = null,
)

@Serializable
internal data class AckApprovalRequestResponse(
    val ok: Boolean = true,
    @SerialName("request_id") val requestId: String = "",
    val status: String = "completed",
)

@Serializable
internal data class AttachExistingDeviceRequest(
    @SerialName("vault_id") val vaultId: String,
    @SerialName("device_id") val deviceId: String,
    val ecosystem: String = "android",
    @SerialName("display_name") val displayName: String,
    @SerialName("device_pubkey_x25519") val devicePubkeyX25519: String,
)

@Serializable
internal data class AccountDeviceView(
    val id: String = "",
    @SerialName("vault_id") val vaultId: String = "",
    @SerialName("device_id") val deviceId: String,
    val ecosystem: String = "android",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("device_pubkey_x25519") val devicePubkeyX25519: String = "",
    @SerialName("device_pubkey_fingerprint") val devicePubkeyFingerprint: String = "",
    @SerialName("enrollment_mode") val enrollmentMode: String = "account_approved",
    val status: String = "active",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("revocation_source") val revocationSource: String? = null,
    @SerialName("vault_revocation_acked_at") val vaultRevocationAckedAt: String? = null,
)

@Serializable
internal data class AttachExistingDeviceResponse(
    val ok: Boolean = true,
    val device: AccountDeviceView,
)

@Serializable
internal data class ListDevicesResponse(
    val devices: List<AccountDeviceView> = emptyList(),
)

@Serializable
internal data class RevokeDeviceRequest(
    val reason: String = "phone_sign_out",
)

@Serializable
internal data class RevokeDeviceResponse(
    val ok: Boolean = true,
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("revoked_sessions") val revokedSessions: Int = 0,
)

// ============================================================================
// Mac Vault Paired-Phone Mandatory v2 E2EE Account Routes
// (matches `vault/crates/server/src/account_routes.rs` & `account.rs`)
// ============================================================================

@Serializable
internal data class VaultAttachAccountRequest(
    @SerialName("account_sub") val accountSub: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
)

@Serializable
internal data class VaultAttachAccountOutcome(
    val ok: Boolean = true,
    @SerialName("already_paired") val alreadyPaired: Boolean = true,
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("vault_id") val vaultId: String = "",
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String = "",
    @SerialName("account_attached") val accountAttached: Boolean = true,
)

@Serializable
internal data class VaultPendingEnrollmentView(
    @SerialName("request_id") val requestId: String,
    @SerialName("device_id") val deviceId: String,
    val ecosystem: String = "android",
    val platform: String = "",
    @SerialName("display_name") val displayName: String,
    @SerialName("watch_name") val watchName: String? = null,
    @SerialName("device_pubkey_fingerprint") val devicePubkeyFingerprint: String = "",
    @SerialName("matching_code") val matchingCode: String,
    val status: String = "pending",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("expires_at") val expiresAt: String = "",
)

@Serializable
internal data class VaultPendingEnrollmentsResponse(
    @SerialName("pending_enrollments") val pendingEnrollments: List<VaultPendingEnrollmentView> = emptyList(),
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String = "",
)

@Serializable
internal data class PairedPhoneDecisionRequest(
    val decision: String, // "approve" | "deny"
    @SerialName("matching_code") val matchingCode: String? = null,
    val reason: String? = null,
)

@Serializable
internal data class PairedPhoneDecisionOutcome(
    @SerialName("request_id") val requestId: String = "",
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("matching_code") val matchingCode: String? = null,
    @SerialName("approved_at") val approvedAt: String? = null,
    @SerialName("denied_at") val deniedAt: String? = null,
    @SerialName("control_plane_notified") val controlPlaneNotified: Boolean = false,
)

@Serializable
internal data class PairedPhoneRevokeRequest(
    val reason: String? = null,
)

@Serializable
internal data class PairedPhoneRevokeOutcome(
    val ok: Boolean = true,
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("revoked_at") val revokedAt: String = "",
    @SerialName("was_account_linked") val wasAccountLinked: Boolean = false,
    @SerialName("control_plane_notified") val controlPlaneNotified: Boolean = false,
    @SerialName("queued_for_retry") val queuedForRetry: Boolean = false,
)

// ============================================================================
// Manual Fallback Pairing (spec §6, §13 criterion 11)
// ============================================================================

@Serializable
internal data class ManualPairingQrPayload(
    @SerialName("relay_url") val relayUrl: String? = null,
    @SerialName("base_url") val baseUrl: String? = null,
    val url: String? = null,
    val code: String,
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String? = null,
) {
    fun resolvedUrl(): String? =
        listOf(relayUrl, baseUrl, url).firstOrNull { !it.isNullOrBlank() }?.trim()
}

@Serializable
internal data class ManualPairCompleteRequest(
    val code: String,
    @SerialName("device_id") val deviceId: String,
    val ecosystem: String = "android",
    @SerialName("display_name") val displayName: String,
    @SerialName("device_pubkey_x25519") val devicePubkeyX25519: String,
)

@Serializable
internal data class ManualPairCompleteResponse(
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_token") val deviceToken: String,
    @SerialName("vault_pubkey_x25519") val vaultPubkeyX25519: String,
)

// ============================================================================
// Persisted Keystore-Backed Session & OAuth State
// ============================================================================

@Serializable
internal data class StoredAccountSession(
    @SerialName("session_token") val sessionToken: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("expires_at") val expiresAt: String,
    val user: AccountUserView,
    @SerialName("device_id") val deviceId: String,
    @SerialName("linked_vault_id") val linkedVaultId: String? = null,
    @SerialName("linked_vault_name") val linkedVaultName: String? = null,
    @SerialName("linked_vault_pubkey_hex") val linkedVaultPubkeyHex: String? = null,
)

@Serializable
internal data class PendingMobileAuthRequest(
    val state: String,
    @SerialName("code_verifier") val codeVerifier: String,
    @SerialName("redirect_uri") val redirectUri: String,
    @SerialName("created_at_epoch_ms") val createdAtEpochMs: Long,
)
