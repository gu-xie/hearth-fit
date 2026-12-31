/**
 * Hearth Fit Account Control Plane — Shared API Contract Types (`app.hearthfit.app`).
 *
 * This module defines the wire contract shared across:
 * - Cloudflare Worker (`cloud/`)
 * - Mac Vault Rust client (reference mirror)
 * - iOS / iPhone Duo Swift client (reference mirror)
 * - Android Kotlin client (reference mirror)
 * - Web Dashboard (#66)
 *
 * Security invariants:
 * - Zero health values ever cross this contract.
 * - Sessions and vault tokens are opaque secrets returned once at issuance and
 *   stored server-side only as SHA-256 hex digests.
 * - Phone enrollment credentials are sealed end-to-end (v2 E2EE) by the Mac
 *   Vault to the phone's X25519 public key; the control plane never sees raw
 *   device tokens or phone private keys.
 */

export type SessionKind = "web" | "mobile";
export type VaultOs = "macos" | "linux" | "windows";
export type PhoneEcosystem = "ios" | "android";

export type ApprovalRequestStatus =
  | "pending"
  | "approved"
  | "denied"
  | "expired"
  | "completed";

export type ApprovalActor = "vault" | "paired_device";

export type AccountDeviceStatus = "active" | "revoked";

export type DeviceEnrollmentMode = "account_approved" | "attached_existing";

export type RevocationSource =
  | "vault"
  | "account_session"
  | "phone_sign_out"
  | "logout_everywhere"
  | "vault_replaced"
  | "vault_unlinked";

/** Standard error envelope returned by all `/api/v1/*` error responses. */
export interface ApiErrorResponse {
  error: string;
  code: string;
  existing_vault?: {
    id: string;
    device_name: string;
    vault_pubkey_fingerprint: string;
  };
}

/** Public user profile keyed by Google `sub`. */
export interface AccountUserView {
  id: string;
  google_sub: string;
  email: string;
  display_name: string;
  avatar_url: string | null;
  created_at: string;
  updated_at: string;
  last_login_at: string | null;
}

/** Summary of an active session (never includes raw token or token hash). */
export interface SessionSummary {
  id: string;
  kind: SessionKind;
  platform: string | null;
  device_id: string | null;
  device_name: string | null;
  created_at: string;
  expires_at: string;
  is_current: boolean;
}

/** `GET /healthz` */
export interface HealthzResponse {
  status: "ok" | "error";
  service: "hearth-fit-account";
  version: string;
  public_url: string;
  db: "ok" | "unconfigured" | "error";
  error?: string;
}

/** `GET /api/v1/meta` */
export interface AccountMetaResponse {
  name: "Hearth Fit Account";
  version: string;
  public_url: string;
  auth_mode: "google_oauth";
  single_account: true;
  oauth_scopes: ["openid", "email", "profile"];
  mobile_redirect_uris: readonly string[];
  session_ttl_days: number;
  mobile_code_ttl_seconds: number;
  vault_pair_code_ttl_seconds: number;
  approval_request_ttl_seconds: number;
}

/** `GET /api/v1/auth/status` */
export interface AuthStatusResponse {
  auth_mode: "google_oauth";
  google_configured: boolean;
  allowlist_configured: boolean;
  public_url: string;
  authenticated: boolean;
  session_id: string | null;
  session_kind: SessionKind | null;
  current_user: AccountUserView | null;
}

/** `GET /api/v1/auth/me` */
export interface AuthMeResponse {
  user: AccountUserView;
  session: {
    id: string;
    kind: SessionKind;
    expires_at: string;
  };
}

/** `POST /api/v1/auth/mobile/exchange` request body. */
export interface MobileExchangeRequest {
  code: string;
  code_verifier: string;
  redirect_uri: string;
  device_id?: string;
  platform?: PhoneEcosystem;
  device_name?: string;
}

/** `POST /api/v1/auth/mobile/exchange` response body. */
export interface MobileExchangeResponse {
  session_token: string;
  session_id: string;
  expires_at: string;
  user: AccountUserView;
}

/** `GET /api/v1/auth/sessions` response body. */
export interface ListSessionsResponse {
  sessions: SessionSummary[];
}

/** `POST /api/v1/auth/logout` response body. */
export interface LogoutResponse {
  ok: true;
}

/** `POST /api/v1/auth/logout-everywhere` request body. */
export interface LogoutEverywhereRequest {
  confirm: true;
}

/** `POST /api/v1/auth/logout-everywhere` response body. */
export interface LogoutEverywhereResponse {
  ok: true;
  revoked_sessions: number;
  revoked_devices: number;
}

// ============================================================================
// Mac Vault Linking & Discovery
// ============================================================================

/** `POST /api/v1/vaults/pair/init` request body (sent by unauthenticated Mac Vault). */
export interface VaultPairInitRequest {
  device_name: string;
  /** Standard base64-encoded 32-byte X25519 public key. */
  vault_pubkey_x25519: string;
  /** Optional HTTPS relay base URL if relay sync is enabled on the vault. */
  relay_url?: string | null;
  os?: VaultOs;
  app_version?: string;
}

/** `POST /api/v1/vaults/pair/init` response body (201 Created). */
export interface VaultPairInitResponse {
  /** 8-character code formatted `XXXX-XXXX` (10-minute TTL, single-use). */
  code: string;
  /** Opaque secret used by the vault to poll `/pair/poll`. */
  poll_token: string;
  /** Browser URL the vault opens so the owner can review and explicitly confirm. */
  verification_url: string;
  /** Deterministic fingerprint `XXXX-XXXX` of `vault_pubkey_x25519`. */
  vault_pubkey_fingerprint: string;
  expires_at: string;
  poll_interval_seconds: number;
}

/** `GET /api/v1/vaults/pair/preview?code=XXXX-XXXX` response body. */
export interface VaultPairPreviewResponse {
  code_normalized: string;
  device_name: string;
  os: VaultOs;
  app_version: string;
  vault_pubkey_x25519: string;
  vault_pubkey_fingerprint: string;
  relay_url: string | null;
  expires_at: string;
  existing_primary_vault: {
    id: string;
    device_name: string;
    vault_pubkey_fingerprint: string;
    created_at: string;
  } | null;
}

/** `POST /api/v1/vaults/pair/confirm` request body (requires signed-in session). */
export interface VaultPairConfirmRequest {
  code: string;
  device_name?: string;
  replace_primary?: boolean;
  expected_primary_vault_id?: string;
}

/** Vault metadata stored by the control plane (no health data, no token hash). */
export interface VaultSummary {
  id: string;
  device_name: string;
  os: VaultOs;
  app_version: string;
  vault_pubkey_x25519: string;
  vault_pubkey_fingerprint: string;
  relay_url: string | null;
  is_primary: boolean;
  online: boolean;
  last_seen_at: string | null;
  revoked_at: string | null;
  created_at: string;
}

/** `POST /api/v1/vaults/pair/confirm` response body. */
export interface VaultPairConfirmResponse {
  ok: true;
  vault: VaultSummary;
  replaced_vault_id: string | null;
}

/** `POST /api/v1/vaults/pair/poll` request body. */
export interface VaultPairPollRequest {
  poll_token: string;
}

/** `POST /api/v1/vaults/pair/poll` response body (pending or linked). */
export type VaultPairPollResponse =
  | { status: "pending" }
  | {
      status: "linked";
      /** Returned ONCE; stored by the Mac Vault in macOS Keychain. */
      vault_token: string;
      vault: VaultSummary;
      account: {
        user_id: string;
        google_sub: string;
        email: string;
        display_name: string;
      };
    };

/** `GET /api/v1/vaults/primary` response body. */
export interface PrimaryVaultResponse {
  vault: VaultSummary | null;
  reason?: "no_vault_linked";
}

/** `GET /api/v1/vaults` response body. */
export interface ListVaultsResponse {
  vaults: VaultSummary[];
}

/** `POST /api/v1/vaults/self/heartbeat` request body (Vault Bearer auth). */
export interface VaultHeartbeatRequest {
  device_name?: string;
  app_version?: string;
  relay_url?: string | null;
}

/** `POST /api/v1/vaults/self/heartbeat` response body. */
export interface VaultHeartbeatResponse {
  ok: true;
  vault_id: string;
  account: {
    user_id: string;
    google_sub: string;
    email: string;
  };
  pending_approval_count: number;
  pending_revocation_count: number;
}

/** `POST /api/v1/vaults/self/unlink` and `DELETE /api/v1/vaults/:id` response body. */
export interface VaultUnlinkResponse {
  ok: true;
  unlinked_vault_id: string;
  revoked_devices: number;
}

// ============================================================================
// Phone Discovery, Approval Requests, Sealing & Revocation
// ============================================================================

/**
 * Vault-sealed enrollment payload encrypted to the phone's `device_pubkey_x25519`
 * using the PulseBridge v2 E2EE cipher (Noise-IK X25519 + XChaCha20-Poly1305).
 * Plaintext inside `ciphertext_b64`:
 * `{ "device_token": "...", "vault_pubkey_x25519": "...", "relay_url": "..." | null }`.
 * The control plane stores and forwards this opaque ciphertext only.
 */
export interface SealedEnrollmentEnvelope {
  version: 2;
  vault_pubkey_x25519: string;
  ephemeral_pubkey_b64: string;
  nonce_b64: string;
  ciphertext_b64: string;
}

/** `POST /api/v1/devices/approval-requests` request body (Phone Bearer auth). */
export interface CreateApprovalRequestBody {
  vault_id: string;
  device_id: string;
  ecosystem: PhoneEcosystem;
  display_name: string;
  /** Standard base64-encoded 32-byte X25519 public key. */
  device_pubkey_x25519: string;
}

/** `POST /api/v1/devices/approval-requests` response body (201 Created). */
export interface CreateApprovalRequestResponse {
  request_id: string;
  vault_id: string;
  vault_pubkey_x25519: string;
  status: "pending";
  /** Deterministic 6-digit matching code (`XXX-XXX`) derived from request + both keys. */
  match_code: string;
  expires_at: string;
  poll_interval_seconds: number;
}

/** `GET /api/v1/devices/approval-requests/:requestId` response body (Phone Bearer auth). */
export interface PollApprovalRequestResponse {
  request_id: string;
  vault_id: string;
  status: ApprovalRequestStatus;
  match_code: string;
  expires_at: string;
  approved_at: string | null;
  approved_by: ApprovalActor | null;
  /** Populated ONLY when `status === "approved"` and before phone ack / claim expiry. */
  sealed_enrollment: SealedEnrollmentEnvelope | null;
}

/** `POST /api/v1/devices/approval-requests/:requestId/ack` response body. */
export interface AckApprovalRequestResponse {
  ok: true;
  request_id: string;
  status: "completed";
}

/** Pending phone approval request delivered to the Mac Vault. */
export interface VaultPendingApprovalRequest {
  request_id: string;
  device_id: string;
  ecosystem: PhoneEcosystem;
  display_name: string;
  device_pubkey_x25519: string;
  device_pubkey_fingerprint: string;
  match_code: string;
  created_at: string;
  expires_at: string;
}

/** `GET /api/v1/vaults/self/approval-requests` response body (Vault Bearer auth). */
export interface VaultListApprovalRequestsResponse {
  requests: VaultPendingApprovalRequest[];
}

/** `POST /api/v1/vaults/self/approval-requests/:requestId/approve` request body (Vault Bearer auth). */
export interface VaultApproveRequestBody {
  approved_by: ApprovalActor;
  approving_device_id?: string | null;
  sealed_enrollment: SealedEnrollmentEnvelope;
}

/** `POST /api/v1/vaults/self/approval-requests/:requestId/approve` response body. */
export interface VaultApproveRequestResponse {
  ok: true;
  request_id: string;
  status: "approved";
  device: AccountDeviceView;
}

/** `POST /api/v1/vaults/self/approval-requests/:requestId/deny` response body. */
export interface VaultDenyRequestResponse {
  ok: true;
  request_id: string;
  status: "denied";
}

/** `POST /api/v1/devices/attach` request body for already-paired phones upgrading to Google sign-in. */
export interface AttachExistingDeviceRequest {
  vault_id: string;
  device_id: string;
  ecosystem: PhoneEcosystem;
  display_name: string;
  device_pubkey_x25519: string;
}

/** `POST /api/v1/devices/attach` response body. */
export interface AttachExistingDeviceResponse {
  ok: true;
  device: AccountDeviceView;
}

/** Account-linked device metadata view. */
export interface AccountDeviceView {
  id: string;
  vault_id: string;
  device_id: string;
  ecosystem: PhoneEcosystem;
  display_name: string;
  device_pubkey_x25519: string;
  device_pubkey_fingerprint: string;
  enrollment_mode: DeviceEnrollmentMode;
  status: AccountDeviceStatus;
  created_at: string;
  revoked_at: string | null;
  revocation_source: RevocationSource | null;
  vault_revocation_acked_at: string | null;
}

/** `GET /api/v1/devices` response body. */
export interface ListDevicesResponse {
  devices: AccountDeviceView[];
}

/** `POST /api/v1/devices/:deviceId/revoke` optional request body. */
export interface RevokeDeviceRequest {
  reason?: "account_session" | "phone_sign_out";
}

/** `POST /api/v1/devices/:deviceId/revoke` and `POST /api/v1/vaults/self/devices/:deviceId/revoked` response body. */
export interface RevokeDeviceResponse {
  ok: true;
  device_id: string;
  revoked_sessions: number;
}

/** Pending revocation instruction queued for the Mac Vault. */
export interface VaultPendingRevocation {
  device_id: string;
  revoked_at: string;
  revocation_source: RevocationSource;
}

/** `GET /api/v1/vaults/self/revocations` response body (Vault Bearer auth). */
export interface VaultListRevocationsResponse {
  revocations: VaultPendingRevocation[];
}

/** `POST /api/v1/vaults/self/revocations/:deviceId/ack` response body. */
export interface VaultAckRevocationResponse {
  ok: true;
  device_id: string;
}
