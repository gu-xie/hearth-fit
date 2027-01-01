//! Mac Vault Google account linking, phone enrollment approval, offline-resilient revocation,
//! vault replacement, and unlink state machine (spec §8.1, §8.3–§8.5, §9, §12, §13),
//! aligned with `docs/ACCOUNT_API.md`.

use crate::control_plane::{
    ControlPlaneClient, ControlPlaneError, DeviceRevokedReport, SealedEnrollmentWire,
    VaultApproveRequestBody, VaultHeartbeatRequest, VaultLinkInitRequest, VaultLinkPollRequest,
    DEFAULT_CONTROL_PLANE_URL,
};
use anyhow::{anyhow, bail, Result};
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use chrono::{DateTime, Duration, Utc};
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::{
    generate_token_hex, normalize_pairing_code, open_authenticated_envelope,
    seal_authenticated_envelope, sha256_hex, E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::types::Ecosystem;
use pulsebridge_core::vault::EncryptedSqlVault;
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, RwLock};
use thiserror::Error;
use tokio::sync::watch;
use zeroize::Zeroizing;

const SECRET_KEY_LINK_STATE: &str = "account.link_state";
const SECRET_KEY_PENDING_ENROLLMENTS: &str = "account.pending_enrollments";
const SECRET_KEY_LINKED_DEVICES: &str = "account.linked_devices";
const SECRET_KEY_PENDING_REVOCATIONS: &str = "account.pending_revocations";

const MAX_LINK_CODE_TTL_SECS: i64 = 600; // 10 minutes (spec §8.1)
const MAX_ENROLLMENT_TTL_SECS: i64 = 600; // 10 minutes (spec §8.3)
const ENROLLMENT_RETRY_WINDOW_SECS: i64 = 600; // 10 minutes retryable sealed result (spec §12)
const MAX_STORED_ENROLLMENTS: usize = 32;

/// Abstraction over macOS Keychain (or mode-0600 file fallback / in-memory test store)
/// for storing the one-time control-plane vault link credential.
pub trait AccountCredentialStore: Send + Sync {
    fn load_account_link_token(&self) -> Result<Option<Zeroizing<String>>>;
    /// Persists the link credential. Returns `true` when stored in macOS Keychain.
    fn save_account_link_token(&self, token: &str) -> Result<bool>;
    fn delete_account_link_token(&self) -> Result<()>;
}

#[derive(Default)]
pub struct InMemoryCredentialStore {
    token: RwLock<Option<Zeroizing<String>>>,
}

impl InMemoryCredentialStore {
    pub fn new() -> Self {
        Self::default()
    }
}

impl AccountCredentialStore for InMemoryCredentialStore {
    fn load_account_link_token(&self) -> Result<Option<Zeroizing<String>>> {
        let guard = self
            .token
            .read()
            .map_err(|_| anyhow!("credential store lock poisoned"))?;
        Ok(guard.clone())
    }

    fn save_account_link_token(&self, token: &str) -> Result<bool> {
        let trimmed = token.trim().to_string();
        if trimmed.is_empty() {
            bail!("account link token must not be empty");
        }
        let mut guard = self
            .token
            .write()
            .map_err(|_| anyhow!("credential store lock poisoned"))?;
        *guard = Some(Zeroizing::new(trimmed));
        Ok(false)
    }

    fn delete_account_link_token(&self) -> Result<()> {
        let mut guard = self
            .token
            .write()
            .map_err(|_| anyhow!("credential store lock poisoned"))?;
        *guard = None;
        Ok(())
    }
}

#[derive(Debug, Error)]
pub enum AccountError {
    #[error("Vault is in LAN/Tailscale-only mode; automatic pairing requires the relay. Use manual 5-minute pairing instead.")]
    LanOnlyMode,
    #[error("Vault is not linked to a Google account")]
    NotLinked,
    #[error("Vault is already linked to a Google account; unlink first")]
    AlreadyLinked,
    #[error("No pending Google account link in progress")]
    NoPendingLink,
    #[error("Local account confirmation on the Mac is required before automatic phone requests are enabled")]
    LocalConfirmationRequired,
    #[error("Account mismatch: {0}")]
    AccountMismatch(String),
    #[error("Pending link code expired; start linking again")]
    LinkCodeExpired,
    #[error("Enrollment request not found")]
    EnrollmentNotFound,
    #[error("Enrollment request expired")]
    EnrollmentExpired,
    #[error("Enrollment request already decided ({0})")]
    EnrollmentAlreadyDecided(String),
    #[error("Matching key code does not match the pending enrollment request")]
    MatchingCodeMismatch,
    #[error("Device ID is already actively paired with a different public key")]
    DeviceAlreadyEnrolled,
    #[error("Device not found")]
    DeviceNotFound,
    #[error("Invalid input: {0}")]
    InvalidInput(String),
    #[error("Control plane error: {0}")]
    ControlPlane(#[from] ControlPlaneError),
    #[error("Internal error: {0}")]
    Internal(#[from] anyhow::Error),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AccountLinkPhase {
    Unlinked,
    PendingLink,
    AwaitingLocalConfirmation,
    Active,
    Replaced,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingVaultLink {
    pub code: String,
    pub poll_secret: String,
    pub verify_url: String,
    pub vault_name: String,
    pub expires_at: String,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkedAccountInfo {
    pub vault_id: String,
    pub google_sub: String,
    pub email: String,
    #[serde(default)]
    pub display_name: Option<String>,
    #[serde(default)]
    pub relay_ws_url: Option<String>,
    pub linked_at: String,
    pub local_confirmed: bool,
    #[serde(default)]
    pub local_confirmed_at: Option<String>,
    pub auto_phone_requests_enabled: bool,
    #[serde(default)]
    pub stored_in_keychain: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AccountLinkState {
    pub phase: AccountLinkPhase,
    #[serde(default)]
    pub pending_link: Option<PendingVaultLink>,
    #[serde(default)]
    pub linked: Option<LinkedAccountInfo>,
    #[serde(default)]
    pub replaced_at: Option<String>,
    #[serde(default)]
    pub replaced_reason: Option<String>,
}

impl Default for AccountLinkState {
    fn default() -> Self {
        Self {
            phase: AccountLinkPhase::Unlinked,
            pending_link: None,
            linked: None,
            replaced_at: None,
            replaced_reason: None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum EnrollmentStatus {
    Pending,
    Approved,
    Denied,
    Expired,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingPhoneEnrollment {
    pub request_id: String,
    pub device_id: String,
    pub ecosystem: Ecosystem,
    pub platform: String,
    pub display_name: String,
    #[serde(default)]
    pub watch_name: Option<String>,
    pub device_pubkey_x25519: String,
    pub device_pubkey_fingerprint: String,
    pub matching_code: String,
    pub account_sub: String,
    #[serde(default)]
    pub session_id: Option<String>,
    pub status: EnrollmentStatus,
    pub created_at: String,
    pub expires_at: String,
    #[serde(default)]
    pub decided_at: Option<String>,
    #[serde(default)]
    pub decided_by: Option<String>,
    /// Sealed v2 E2EE enrollment payload (contains device token encrypted strictly to phone's X25519 pubkey).
    #[serde(default)]
    pub sealed_enrollment: Option<E2eeEnvelope>,
    #[serde(default)]
    pub result_expires_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SealedEnrollmentPayload {
    pub request_id: String,
    pub device_id: String,
    pub device_token: String,
    pub vault_pubkey_x25519: String,
    #[serde(default)]
    pub relay_url: Option<String>,
    pub vault_id: String,
    pub matching_code: String,
    pub approved_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AccountLinkedDevice {
    pub device_id: String,
    pub account_sub: String,
    #[serde(default)]
    pub session_id: Option<String>,
    pub linked_at: String,
    pub enrollment_method: String, // "account_approved" | "existing_device_attached"
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingRevocationReport {
    pub device_id: String,
    #[serde(default)]
    pub session_id: Option<String>,
    pub revoked_at: String,
    pub reason: String,
    #[serde(default)]
    pub attempts: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct IncomingEnrollmentRequest {
    pub request_id: String,
    pub device_id: String,
    pub platform: String,
    pub display_name: String,
    #[serde(default)]
    pub watch_name: Option<String>,
    pub device_pubkey_x25519: String,
    pub account_sub: String,
    #[serde(default)]
    pub session_id: Option<String>,
    #[serde(default)]
    pub expires_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingLinkPublicView {
    pub code: String,
    pub verify_url: String,
    pub vault_name: String,
    pub expires_at: String,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingEnrollmentPublicView {
    pub request_id: String,
    pub device_id: String,
    pub ecosystem: Ecosystem,
    pub platform: String,
    pub display_name: String,
    pub watch_name: Option<String>,
    pub device_pubkey_fingerprint: String,
    pub matching_code: String,
    pub status: EnrollmentStatus,
    pub created_at: String,
    pub expires_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AccountStatusResponse {
    pub phase: AccountLinkPhase,
    pub lan_only: bool,
    pub control_plane_url: String,
    pub control_plane_connection: String,
    pub vault_name: String,
    pub vault_pubkey_x25519: String,
    pub vault_key_fingerprint: String,
    pub pending_link: Option<PendingLinkPublicView>,
    pub linked_account: Option<LinkedAccountInfo>,
    pub pending_enrollments: Vec<PendingEnrollmentPublicView>,
    pub pending_revocations_count: usize,
    pub account_linked_device_ids: Vec<String>,
    pub replaced_at: Option<String>,
    pub replaced_reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StartLinkResult {
    pub code: String,
    pub verify_url: String,
    pub expires_at: String,
    pub vault_key_fingerprint: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum PollLinkOutcome {
    Pending {
        code: String,
        expires_at: String,
    },
    Expired,
    AwaitingLocalConfirmation {
        account: LinkedAccountInfo,
    },
    AlreadyLinked {
        account: LinkedAccountInfo,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum EnrollmentIntakeOutcome {
    Pending {
        request_id: String,
        matching_code: String,
        vault_pubkey_x25519: String,
        expires_at: String,
    },
    AlreadyPaired {
        device_id: String,
        vault_id: String,
        vault_pubkey_x25519: String,
        account_attached: bool,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ApproveEnrollmentOutcome {
    pub request_id: String,
    pub device_id: String,
    pub matching_code: String,
    pub approved_at: String,
    pub sealed_enrollment: E2eeEnvelope,
    pub control_plane_notified: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DenyEnrollmentOutcome {
    pub request_id: String,
    pub device_id: String,
    pub denied_at: String,
    pub control_plane_notified: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum EnrollmentResultLookup {
    Pending {
        matching_code: String,
        expires_at: String,
    },
    Approved {
        device_id: String,
        matching_code: String,
        sealed_enrollment: E2eeEnvelope,
    },
    Denied,
    Expired,
    NotFound,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AttachExistingDeviceOutcome {
    pub ok: bool,
    pub already_paired: bool,
    pub device_id: String,
    pub vault_id: String,
    pub vault_pubkey_x25519: String,
    pub account_attached: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RevokeDeviceOutcome {
    pub ok: bool,
    pub device_id: String,
    pub revoked_at: String,
    pub was_account_linked: bool,
    pub control_plane_notified: bool,
    pub queued_for_retry: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UnlinkOutcome {
    pub ok: bool,
    pub phase: AccountLinkPhase,
    pub revoked_account_devices: Vec<String>,
    pub preserved_manual_devices: usize,
    pub control_plane_notified: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SignOutEverywhereOutcome {
    pub ok: bool,
    pub revoked_account_devices: Vec<String>,
    pub preserved_manual_devices: usize,
    pub control_plane_notified: bool,
    pub queued_for_retry: usize,
}

#[derive(Debug, Clone)]
pub struct AccountTunnelDesiredConfig {
    pub ws_url: Option<String>,
    pub vault_id: String,
    pub link_token: Zeroizing<String>,
}

#[derive(Debug, Clone, Default)]
pub struct ControlPlaneSyncSummary {
    pub new_approval_requests: usize,
    pub applied_remote_revocations: usize,
    pub drained_local_revocations: usize,
    pub vault_replaced: bool,
}

/// Decodes a 32-byte X25519 public key from either 64-char hex or canonical 44-char standard base64.
pub fn decode_x25519_pubkey_bytes(raw: &str) -> Result<[u8; 32]> {
    let trimmed = raw.trim();
    if trimmed.len() == 64 {
        if let Ok(bytes) = hex::decode(trimmed) {
            if bytes.len() == 32 {
                let mut arr = [0u8; 32];
                arr.copy_from_slice(&bytes);
                return Ok(arr);
            }
        }
    }
    if let Ok(bytes) = BASE64.decode(trimmed) {
        if bytes.len() == 32 {
            let mut arr = [0u8; 32];
            arr.copy_from_slice(&bytes);
            return Ok(arr);
        }
    }
    bail!("X25519 public key must be 32 bytes encoded as 64-char hex or standard base64")
}

/// Validates a 32-byte X25519 public key (hex or base64) and returns canonical lowercase 64-char hex.
pub fn normalize_x25519_pubkey_hex(raw: &str) -> Result<String> {
    let bytes = decode_x25519_pubkey_bytes(raw)?;
    Ok(hex::encode(bytes))
}

/// Validates a 32-byte X25519 public key (hex or base64) and returns canonical standard base64 (44 chars).
pub fn encode_x25519_pubkey_b64(raw: &str) -> Result<String> {
    let bytes = decode_x25519_pubkey_bytes(raw)?;
    Ok(BASE64.encode(bytes))
}

/// Deterministic public key fingerprint (`XXXX-XXXX`, uppercase hex of `SHA-256("hearthfit-pubkey-fp-v1:" || raw_bytes)[0..4]`)
/// matching `docs/ACCOUNT_API.md` §2.1 across TypeScript, Rust, Swift, and Kotlin.
pub fn compute_vault_key_fingerprint(pubkey: &str) -> Result<String> {
    let raw = decode_x25519_pubkey_bytes(pubkey)?;
    let mut hasher = Sha256::new();
    hasher.update(b"hearthfit-pubkey-fp-v1:");
    hasher.update(raw);
    let digest = hasher.finalize();
    let hex_prefix = hex::encode_upper(&digest[..4]);
    Ok(format!("{}-{}", &hex_prefix[..4], &hex_prefix[4..]))
}

/// Deterministic 6-digit matching code (`XXX-XXX`) derived from `(request_id, device_id, phone_pubkey_b64, vault_pubkey_b64)`,
/// matching `docs/ACCOUNT_API.md` §2.2 across TypeScript, Rust, Swift, and Kotlin.
/// Changing `request_id`, `device_id`, `phone_pubkey`, or `vault_pubkey` changes the code (spec §13 criterion 8).
pub fn compute_enrollment_matching_code(
    request_id: &str,
    device_id: &str,
    phone_pubkey: &str,
    vault_pubkey: &str,
) -> Result<String> {
    let req_id = request_id.trim();
    let dev_id = device_id.trim();
    if req_id.is_empty() || dev_id.is_empty() {
        bail!("request_id and device_id must not be empty");
    }
    let phone_b64 = encode_x25519_pubkey_b64(phone_pubkey)?;
    let vault_b64 = encode_x25519_pubkey_b64(vault_pubkey)?;

    let mut hasher = Sha256::new();
    hasher.update(b"hearthfit-pair-match-v1\n");
    hasher.update(req_id.as_bytes());
    hasher.update(b"\n");
    hasher.update(dev_id.as_bytes());
    hasher.update(b"\n");
    hasher.update(phone_b64.as_bytes());
    hasher.update(b"\n");
    hasher.update(vault_b64.as_bytes());
    let digest = hasher.finalize();
    let n = (((digest[0] as u32) << 16) | ((digest[1] as u32) << 8) | (digest[2] as u32)) % 1_000_000;
    Ok(format!("{:03}-{:03}", n / 1000, n % 1000))
}

pub fn enrollment_completion_path(request_id: &str) -> String {
    format!("/api/v1/account/enrollments/{request_id}/complete")
}

/// Seals the newly minted device token & vault public key to the phone's X25519 public key
/// using sender-authenticated v2 E2EE (Noise-IK dual-DH + XChaCha20-Poly1305) so neither the
/// control plane nor the relay can read the raw token or forge an enrollment (spec §8.3 step 7, §13 criterion 9).
pub fn seal_enrollment_for_phone(
    vault_e2ee: &E2eeKeypair,
    phone_pubkey: &str,
    payload: &SealedEnrollmentPayload,
) -> Result<E2eeEnvelope> {
    let phone_norm = normalize_x25519_pubkey_hex(phone_pubkey)?;
    let plaintext = serde_json::to_vec(payload)?;
    let path = enrollment_completion_path(&payload.request_id);
    seal_authenticated_envelope(
        vault_e2ee,
        &phone_norm,
        &payload.device_id,
        "POST",
        &path,
        &plaintext,
    )
}

/// Converts a local `E2eeEnvelope` to the `docs/ACCOUNT_API.md` §6.4 `SealedEnrollmentWire` shape.
pub fn to_sealed_enrollment_wire(
    vault_e2ee: &E2eeKeypair,
    envelope: &E2eeEnvelope,
) -> SealedEnrollmentWire {
    SealedEnrollmentWire {
        version: envelope.version,
        vault_pubkey_x25519: BASE64.encode(vault_e2ee.public_bytes()),
        ephemeral_pubkey_b64: envelope.ephemeral_pubkey_b64.clone(),
        nonce_b64: envelope.nonce_b64.clone(),
        ciphertext_b64: envelope.ciphertext_b64.clone(),
    }
}

/// Opens and verifies a sealed enrollment envelope on the phone side.
pub fn open_enrollment_on_phone(
    phone_e2ee: &E2eeKeypair,
    vault_pubkey: &str,
    request_id: &str,
    envelope: &E2eeEnvelope,
) -> Result<SealedEnrollmentPayload> {
    let vault_norm = normalize_x25519_pubkey_hex(vault_pubkey)?;
    let path = enrollment_completion_path(request_id);
    let plaintext = open_authenticated_envelope(phone_e2ee, &vault_norm, "POST", &path, envelope)?;
    let payload: SealedEnrollmentPayload = serde_json::from_slice(&plaintext)?;
    if payload.request_id != request_id {
        bail!("sealed enrollment request_id mismatch");
    }
    if normalize_x25519_pubkey_hex(&payload.vault_pubkey_x25519)? != vault_norm {
        bail!("sealed enrollment vault public key mismatch");
    }
    Ok(payload)
}

/// Opens a `SealedEnrollmentWire` received from the control plane on the phone side.
pub fn open_enrollment_wire_on_phone(
    phone_e2ee: &E2eeKeypair,
    expected_vault_pubkey: &str,
    request_id: &str,
    device_id: &str,
    wire: &SealedEnrollmentWire,
) -> Result<SealedEnrollmentPayload> {
    if normalize_x25519_pubkey_hex(&wire.vault_pubkey_x25519)?
        != normalize_x25519_pubkey_hex(expected_vault_pubkey)?
    {
        bail!("wire vault_pubkey_x25519 does not match expected vault key");
    }
    let env = E2eeEnvelope {
        version: wire.version,
        device_id: device_id.to_string(),
        ephemeral_pubkey_b64: wire.ephemeral_pubkey_b64.clone(),
        nonce_b64: wire.nonce_b64.clone(),
        ciphertext_b64: wire.ciphertext_b64.clone(),
    };
    open_enrollment_on_phone(phone_e2ee, expected_vault_pubkey, request_id, &env)
}

fn parse_platform_to_ecosystem(platform: &str) -> Result<Ecosystem> {
    match platform.trim().to_ascii_lowercase().as_str() {
        "ios" | "iphone" | "iphone_duo" | "iphone-duo" | "duo" => Ok(Ecosystem::Ios),
        "android" | "pixel" => Ok(Ecosystem::Android),
        other => bail!("unsupported phone platform: {other}"),
    }
}

fn parse_rfc3339(raw: &str) -> Option<DateTime<Utc>> {
    DateTime::parse_from_rfc3339(raw)
        .ok()
        .map(|dt| dt.with_timezone(&Utc))
}

fn is_expired_at(expires_at: &str, now: DateTime<Utc>) -> bool {
    parse_rfc3339(expires_at).is_none_or(|dt| dt <= now)
}

fn constant_time_hash_eq(a: &str, b: &str) -> bool {
    let ah = sha256_hex(a.trim().as_bytes());
    let bh = sha256_hex(b.trim().as_bytes());
    let ab = ah.as_bytes();
    let bb = bh.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

#[derive(Clone)]
pub struct AccountLinkService {
    db: Arc<Mutex<Database>>,
    vault: Arc<EncryptedSqlVault>,
    e2ee: E2eeKeypair,
    credential_store: Arc<dyn AccountCredentialStore>,
    control_plane: Arc<RwLock<ControlPlaneClient>>,
    vault_name: Arc<RwLock<String>>,
    lan_only: Arc<RwLock<bool>>,
    connection_status: Arc<RwLock<String>>,
    version: String,
    tunnel_signal_tx: watch::Sender<u64>,
}

impl AccountLinkService {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        db: Arc<Mutex<Database>>,
        vault: Arc<EncryptedSqlVault>,
        e2ee: E2eeKeypair,
        credential_store: Arc<dyn AccountCredentialStore>,
        control_plane_url: String,
        vault_name: String,
        lan_only: bool,
        version: String,
    ) -> Self {
        let (tunnel_signal_tx, _) = watch::channel(0u64);
        let resolved_url = if control_plane_url.trim().is_empty() {
            DEFAULT_CONTROL_PLANE_URL.to_string()
        } else {
            control_plane_url
        };
        Self {
            db,
            vault,
            e2ee,
            credential_store,
            control_plane: Arc::new(RwLock::new(ControlPlaneClient::new(resolved_url))),
            vault_name: Arc::new(RwLock::new(vault_name)),
            lan_only: Arc::new(RwLock::new(lan_only)),
            connection_status: Arc::new(RwLock::new("disconnected".to_string())),
            version,
            tunnel_signal_tx,
        }
    }

    pub fn subscribe_tunnel_signal(&self) -> watch::Receiver<u64> {
        self.tunnel_signal_tx.subscribe()
    }

    fn notify_tunnel_changed(&self) {
        let next = self.tunnel_signal_tx.borrow().wrapping_add(1);
        let _ = self.tunnel_signal_tx.send(next);
    }

    pub fn set_control_plane_url(&self, url: impl Into<String>) {
        if let Ok(mut guard) = self.control_plane.write() {
            *guard = ControlPlaneClient::new(url);
        }
        self.notify_tunnel_changed();
    }

    pub fn set_lan_only(&self, lan_only: bool) {
        if let Ok(mut guard) = self.lan_only.write() {
            *guard = lan_only;
        }
        self.notify_tunnel_changed();
    }

    pub fn is_lan_only(&self) -> bool {
        self.lan_only.read().map(|v| *v).unwrap_or(false)
    }

    pub fn set_connection_status(&self, status: impl Into<String>) {
        if let Ok(mut guard) = self.connection_status.write() {
            *guard = status.into();
        }
    }

    pub fn connection_status(&self) -> String {
        self.connection_status
            .read()
            .map(|s| s.clone())
            .unwrap_or_else(|_| "disconnected".to_string())
    }

    pub fn client(&self) -> ControlPlaneClient {
        self.control_plane
            .read()
            .map(|c| c.clone())
            .unwrap_or_else(|_| ControlPlaneClient::new(DEFAULT_CONTROL_PLANE_URL))
    }

    pub fn vault_name(&self) -> String {
        self.vault_name
            .read()
            .map(|s| s.clone())
            .unwrap_or_else(|_| "Hearth Fit Vault".to_string())
    }

    pub fn verify_link_token(&self, candidate: &str) -> bool {
        let Ok(Some(stored)) = self.credential_store.load_account_link_token() else {
            return false;
        };
        constant_time_hash_eq(candidate, stored.as_str())
    }

    /// Returns desired outbound control-plane connection config if the vault is linked, locally
    /// confirmed, not in LAN-only mode, and holds a valid link credential in Keychain/store.
    pub fn desired_tunnel_config(&self) -> Result<Option<AccountTunnelDesiredConfig>> {
        if self.is_lan_only() {
            return Ok(None);
        }
        let state = self.load_link_state()?;
        if state.phase != AccountLinkPhase::Active {
            return Ok(None);
        }
        let Some(linked) = state.linked else {
            return Ok(None);
        };
        if !linked.local_confirmed || !linked.auto_phone_requests_enabled {
            return Ok(None);
        }
        let Some(token) = self.credential_store.load_account_link_token()? else {
            return Ok(None);
        };
        let ws_url = self.client().derive_ws_url(linked.relay_ws_url.as_deref());
        Ok(Some(AccountTunnelDesiredConfig {
            ws_url,
            vault_id: linked.vault_id,
            link_token: token,
        }))
    }

    pub fn load_link_state(&self) -> Result<AccountLinkState> {
        let Some(raw) = self.vault.get(SECRET_KEY_LINK_STATE)? else {
            return Ok(AccountLinkState::default());
        };
        Ok(serde_json::from_str(raw.as_str())?)
    }

    fn save_link_state(&self, state: &AccountLinkState) -> Result<()> {
        let raw = serde_json::to_string(state)?;
        self.vault.set(SECRET_KEY_LINK_STATE, &raw)?;
        Ok(())
    }

    pub fn load_enrollments(&self) -> Result<Vec<PendingPhoneEnrollment>> {
        let Some(raw) = self.vault.get(SECRET_KEY_PENDING_ENROLLMENTS)? else {
            return Ok(Vec::new());
        };
        Ok(serde_json::from_str(raw.as_str())?)
    }

    fn save_enrollments(&self, enrollments: &[PendingPhoneEnrollment]) -> Result<()> {
        let raw = serde_json::to_string(enrollments)?;
        self.vault.set(SECRET_KEY_PENDING_ENROLLMENTS, &raw)?;
        Ok(())
    }

    pub fn load_linked_devices(&self) -> Result<BTreeMap<String, AccountLinkedDevice>> {
        let Some(raw) = self.vault.get(SECRET_KEY_LINKED_DEVICES)? else {
            return Ok(BTreeMap::new());
        };
        Ok(serde_json::from_str(raw.as_str())?)
    }

    fn save_linked_devices(&self, devices: &BTreeMap<String, AccountLinkedDevice>) -> Result<()> {
        let raw = serde_json::to_string(devices)?;
        self.vault.set(SECRET_KEY_LINKED_DEVICES, &raw)?;
        Ok(())
    }

    pub fn load_pending_revocations(&self) -> Result<Vec<PendingRevocationReport>> {
        let Some(raw) = self.vault.get(SECRET_KEY_PENDING_REVOCATIONS)? else {
            return Ok(Vec::new());
        };
        Ok(serde_json::from_str(raw.as_str())?)
    }

    fn save_pending_revocations(&self, reports: &[PendingRevocationReport]) -> Result<()> {
        let raw = serde_json::to_string(reports)?;
        self.vault.set(SECRET_KEY_PENDING_REVOCATIONS, &raw)?;
        Ok(())
    }

    fn expire_stale_state(
        &self,
        now: DateTime<Utc>,
    ) -> Result<(AccountLinkState, Vec<PendingPhoneEnrollment>)> {
        let mut link_state = self.load_link_state()?;
        if link_state.phase == AccountLinkPhase::PendingLink {
            let expired = link_state
                .pending_link
                .as_ref()
                .is_none_or(|p| is_expired_at(&p.expires_at, now));
            if expired {
                link_state.phase = AccountLinkPhase::Unlinked;
                link_state.pending_link = None;
                self.save_link_state(&link_state)?;
            }
        }

        let mut enrollments = self.load_enrollments()?;
        let mut changed = false;
        for item in &mut enrollments {
            if item.status == EnrollmentStatus::Pending && is_expired_at(&item.expires_at, now) {
                item.status = EnrollmentStatus::Expired;
                item.decided_at = Some(now.to_rfc3339());
                changed = true;
            }
            if item.sealed_enrollment.is_some()
                && item
                    .result_expires_at
                    .as_deref()
                    .is_some_and(|exp| is_expired_at(exp, now))
            {
                item.sealed_enrollment = None;
                changed = true;
            }
        }
        if enrollments.len() > MAX_STORED_ENROLLMENTS {
            let drop_count = enrollments.len() - MAX_STORED_ENROLLMENTS;
            enrollments.drain(0..drop_count);
            changed = true;
        }
        if changed {
            self.save_enrollments(&enrollments)?;
        }

        Ok((link_state, enrollments))
    }

    pub fn status(&self) -> Result<AccountStatusResponse> {
        self.status_at(Utc::now())
    }

    pub fn status_at(&self, now: DateTime<Utc>) -> Result<AccountStatusResponse> {
        let (link_state, enrollments) = self.expire_stale_state(now)?;
        let linked_devices = self.load_linked_devices()?;
        let pending_revocations = self.load_pending_revocations()?;
        let vault_pubkey = self.e2ee.public_hex();
        let fingerprint = compute_vault_key_fingerprint(&vault_pubkey)?;

        let pending_enrollments = enrollments
            .into_iter()
            .filter(|e| e.status == EnrollmentStatus::Pending)
            .map(|e| PendingEnrollmentPublicView {
                request_id: e.request_id,
                device_id: e.device_id,
                ecosystem: e.ecosystem,
                platform: e.platform,
                display_name: e.display_name,
                watch_name: e.watch_name,
                device_pubkey_fingerprint: e.device_pubkey_fingerprint,
                matching_code: e.matching_code,
                status: e.status,
                created_at: e.created_at,
                expires_at: e.expires_at,
            })
            .collect();

        let pending_link = link_state.pending_link.map(|p| PendingLinkPublicView {
            code: p.code,
            verify_url: p.verify_url,
            vault_name: p.vault_name,
            expires_at: p.expires_at,
            created_at: p.created_at,
        });

        Ok(AccountStatusResponse {
            phase: link_state.phase,
            lan_only: self.is_lan_only(),
            control_plane_url: self.client().base_url().to_string(),
            control_plane_connection: self.connection_status(),
            vault_name: self.vault_name(),
            vault_pubkey_x25519: vault_pubkey,
            vault_key_fingerprint: fingerprint,
            pending_link,
            linked_account: link_state.linked,
            pending_enrollments,
            pending_revocations_count: pending_revocations.len(),
            account_linked_device_ids: linked_devices.keys().cloned().collect(),
            replaced_at: link_state.replaced_at,
            replaced_reason: link_state.replaced_reason,
        })
    }

    pub fn is_device_account_linked(&self, device_id: &str) -> bool {
        self.load_linked_devices()
            .map(|m| m.contains_key(device_id))
            .unwrap_or(false)
    }

    /// Initiates Mac vault linking (`docs/ACCOUNT_API.md` §5.1, spec §8.1 steps 1–2):
    /// requests an 8-character code valid for at most 10 minutes from the control plane
    /// and prepares the `app.hearthfit.app` verification URL.
    pub async fn start_link(&self) -> Result<StartLinkResult, AccountError> {
        if self.is_lan_only() {
            return Err(AccountError::LanOnlyMode);
        }
        let now = Utc::now();
        let (current, _) = self.expire_stale_state(now)?;
        if matches!(
            current.phase,
            AccountLinkPhase::Active | AccountLinkPhase::AwaitingLocalConfirmation
        ) {
            return Err(AccountError::AlreadyLinked);
        }

        let vault_pubkey_b64 = BASE64.encode(self.e2ee.public_bytes());
        let fingerprint = compute_vault_key_fingerprint(&vault_pubkey_b64)?;
        let vault_name = self.vault_name();
        let client = self.client();
        let os = if cfg!(target_os = "macos") {
            "macos"
        } else if cfg!(target_os = "windows") {
            "windows"
        } else {
            "linux"
        };

        let resp = client
            .init_vault_link(&VaultLinkInitRequest {
                device_name: vault_name.clone(),
                vault_pubkey_x25519: vault_pubkey_b64,
                relay_url: None,
                os: os.to_string(),
                app_version: self.version.clone(),
            })
            .await?;

        let norm_code = normalize_pairing_code(&resp.code);
        if norm_code.len() != 8 {
            return Err(AccountError::ControlPlane(
                ControlPlaneError::InvalidResponse(
                    "control plane returned a link code that is not 8 characters".to_string(),
                ),
            ));
        }
        let formatted_code = format!("{}-{}", &norm_code[..4], &norm_code[4..]);
        if resp.poll_token.trim().is_empty() {
            return Err(AccountError::ControlPlane(
                ControlPlaneError::InvalidResponse(
                    "control plane omitted poll_token".to_string(),
                ),
            ));
        }

        let max_exp = now + Duration::seconds(MAX_LINK_CODE_TTL_SECS);
        let effective_exp = parse_rfc3339(&resp.expires_at)
            .map(|dt| dt.min(max_exp))
            .unwrap_or(max_exp);
        let expires_at = effective_exp.to_rfc3339();
        let verify_url =
            client.derive_verify_url(&formatted_code, resp.verification_url.as_deref());

        let next_state = AccountLinkState {
            phase: AccountLinkPhase::PendingLink,
            pending_link: Some(PendingVaultLink {
                code: formatted_code.clone(),
                poll_secret: resp.poll_token,
                verify_url: verify_url.clone(),
                vault_name,
                expires_at: expires_at.clone(),
                created_at: now.to_rfc3339(),
            }),
            linked: None,
            replaced_at: None,
            replaced_reason: None,
        };
        self.save_link_state(&next_state)?;
        if let Ok(db) = self.db.lock() {
            let _ = db.append_audit(
                "info",
                "account",
                "Started Google account link flow (8-char code issued; awaiting browser confirmation)",
            );
        }

        Ok(StartLinkResult {
            code: formatted_code,
            verify_url,
            expires_at,
            vault_key_fingerprint: fingerprint,
        })
    }

    /// Polls the control plane once for completion of an in-progress link code (`docs/ACCOUNT_API.md` §5.4).
    /// When linked, persists the one-time `vault_token` in macOS Keychain (or mode-0600 store),
    /// records the linked Google `sub`/email locally, and enters `AwaitingLocalConfirmation`
    /// without enabling automatic phone requests until the owner confirms locally on the Mac.
    pub async fn poll_link_once(&self) -> Result<PollLinkOutcome, AccountError> {
        let now = Utc::now();
        let (state, _) = self.expire_stale_state(now)?;
        if let Some(ref linked) = state.linked {
            if state.phase == AccountLinkPhase::Active {
                return Ok(PollLinkOutcome::AlreadyLinked {
                    account: linked.clone(),
                });
            }
            if state.phase == AccountLinkPhase::AwaitingLocalConfirmation {
                return Ok(PollLinkOutcome::AwaitingLocalConfirmation {
                    account: linked.clone(),
                });
            }
        }
        let Some(pending) = state.pending_link.clone() else {
            return Err(AccountError::NoPendingLink);
        };
        if is_expired_at(&pending.expires_at, now) {
            self.save_link_state(&AccountLinkState::default())?;
            return Ok(PollLinkOutcome::Expired);
        }

        let client = self.client();
        let poll_res = client
            .poll_vault_link(&VaultLinkPollRequest {
                poll_token: pending.poll_secret.clone(),
            })
            .await;

        // A first-run window or the tray can cancel or replace the code while
        // the browser check is in flight. Never revive a superseded link.
        let latest = self.load_link_state()?;
        if latest.pending_link.as_ref().map(|link| &link.poll_secret) != Some(&pending.poll_secret) {
            return Err(AccountError::NoPendingLink);
        }
        let resp = match poll_res {
            Ok(r) => r,
            Err(ControlPlaneError::Expired(_)) => {
                self.save_link_state(&AccountLinkState::default())?;
                return Ok(PollLinkOutcome::Expired);
            }
            Err(err) => return Err(AccountError::ControlPlane(err)),
        };

        match resp.status.trim().to_ascii_lowercase().as_str() {
            "pending" => Ok(PollLinkOutcome::Pending {
                code: pending.code,
                expires_at: resp.expires_at.unwrap_or(pending.expires_at),
            }),
            "expired" | "cancelled" | "denied" => {
                self.save_link_state(&AccountLinkState::default())?;
                Ok(PollLinkOutcome::Expired)
            }
            "linked" | "confirmed" => {
                let vault_token = resp
                    .vault_token
                    .clone()
                    .map(|s| Zeroizing::new(s.trim().to_string()))
                    .filter(|s| !s.is_empty())
                    .ok_or_else(|| {
                        AccountError::ControlPlane(ControlPlaneError::InvalidResponse(
                            "control plane confirmed link without vault_token".to_string(),
                        ))
                    })?;
                let acct = resp.resolved_account().ok_or_else(|| {
                    AccountError::ControlPlane(ControlPlaneError::InvalidResponse(
                        "control plane confirmed link without Google sub/email".to_string(),
                    ))
                })?;
                let vault_id = resp
                    .resolved_vault_id()
                    .unwrap_or_else(|| format!("vault-{}", uuid::Uuid::new_v4()));

                let stored_in_keychain = self
                    .credential_store
                    .save_account_link_token(vault_token.as_str())?;

                let linked_info = LinkedAccountInfo {
                    vault_id,
                    google_sub: acct.google_sub,
                    email: acct.email,
                    display_name: acct.display_name,
                    relay_ws_url: resp.relay_ws_url,
                    linked_at: now.to_rfc3339(),
                    local_confirmed: false,
                    local_confirmed_at: None,
                    auto_phone_requests_enabled: false,
                    stored_in_keychain,
                };

                let next = AccountLinkState {
                    phase: AccountLinkPhase::AwaitingLocalConfirmation,
                    pending_link: None,
                    linked: Some(linked_info.clone()),
                    replaced_at: None,
                    replaced_reason: None,
                };
                self.save_link_state(&next)?;

                if let Ok(db) = self.db.lock() {
                    let _ = db.append_audit(
                        "info",
                        "account",
                        "Received one-time vault link credential (stored securely); awaiting local Mac confirmation before enabling automatic phone pairing",
                    );
                }
                Ok(PollLinkOutcome::AwaitingLocalConfirmation {
                    account: linked_info,
                })
            }
            other => Err(AccountError::ControlPlane(
                ControlPlaneError::InvalidResponse(format!("unexpected poll status: {other}")),
            )),
        }
    }

    pub fn cancel_pending_link(&self) -> Result<(), AccountError> {
        let state = self.load_link_state()?;
        if state.phase == AccountLinkPhase::PendingLink {
            self.save_link_state(&AccountLinkState::default())?;
        }
        Ok(())
    }

    /// Local confirmation on the Mac (spec §8.1 step 4) before enabling automatic phone requests
    /// and starting the outbound control-plane connection.
    pub fn confirm_local_link(
        &self,
        expected_google_sub: Option<&str>,
        expected_email: Option<&str>,
    ) -> Result<LinkedAccountInfo, AccountError> {
        if self.is_lan_only() {
            return Err(AccountError::LanOnlyMode);
        }
        let mut state = self.load_link_state()?;
        let Some(ref mut linked) = state.linked else {
            return Err(AccountError::NotLinked);
        };
        if state.phase != AccountLinkPhase::AwaitingLocalConfirmation
            && state.phase != AccountLinkPhase::Active
        {
            return Err(AccountError::NotLinked);
        }
        if let Some(sub) = expected_google_sub {
            if sub.trim() != linked.google_sub {
                return Err(AccountError::AccountMismatch(
                    "expected_google_sub does not match linked account".to_string(),
                ));
            }
        }
        if let Some(email) = expected_email {
            if !email.trim().eq_ignore_ascii_case(&linked.email) {
                return Err(AccountError::AccountMismatch(
                    "expected_email does not match linked account".to_string(),
                ));
            }
        }
        if self.credential_store.load_account_link_token()?.is_none() {
            return Err(AccountError::Internal(anyhow!(
                "missing stored link credential; please link again"
            )));
        }

        let now = Utc::now().to_rfc3339();
        linked.local_confirmed = true;
        linked.local_confirmed_at = Some(now);
        linked.auto_phone_requests_enabled = true;
        let out = linked.clone();
        state.phase = AccountLinkPhase::Active;
        self.save_link_state(&state)?;

        if let Ok(db) = self.db.lock() {
            let _ = db.append_audit(
                "ok",
                "account",
                "Confirmed linked Google account locally on Mac; automatic phone enrollment requests enabled",
            );
        }
        self.notify_tunnel_changed();
        Ok(out)
    }

    /// Outbound HTTPS control-plane sync cycle (`docs/ACCOUNT_API.md` §5.5, §6.4, §6.6, §7):
    /// sends heartbeat, pulls pending phone approval requests (computing `match_code` locally),
    /// enforces remote revocations + ACKs them, and drains offline-queued local revocations.
    /// On `401 vault_revoked` / `VaultReplaced`, immediately clears local link and revokes account-linked phones.
    pub async fn sync_with_control_plane_once(&self) -> Result<ControlPlaneSyncSummary, ControlPlaneError> {
        let Ok(Some(cfg)) = self.desired_tunnel_config() else {
            return Ok(ControlPlaneSyncSummary::default());
        };
        let client = self.client();
        let mut summary = ControlPlaneSyncSummary::default();

        // 1. Heartbeat (detects vault replacement/unlink immediately via 401 vault_revoked).
        let hb_res = client
            .heartbeat(
                cfg.link_token.as_str(),
                &VaultHeartbeatRequest {
                    device_name: self.vault_name(),
                    app_version: self.version.clone(),
                    relay_url: None,
                },
            )
            .await;
        if let Err(err) = hb_res {
            if err.is_vault_replaced() {
                let _ = self.handle_remote_vault_replaced(&err.to_string());
                summary.vault_replaced = true;
                return Ok(summary);
            }
            return Err(err);
        }

        // 2. Pull pending phone approval requests and compute `match_code` locally (never trusting control plane).
        let linked_sub = self
            .load_link_state()
            .ok()
            .and_then(|s| s.linked.map(|l| l.google_sub))
            .unwrap_or_default();
        match client.list_approval_requests(cfg.link_token.as_str()).await {
            Ok(requests) => {
                let existing_ids: std::collections::HashSet<String> = self
                    .load_enrollments()
                    .unwrap_or_default()
                    .into_iter()
                    .map(|e| e.request_id)
                    .collect();
                for req in requests {
                    let is_new = !existing_ids.contains(&req.request_id);
                    let intake = IncomingEnrollmentRequest {
                        request_id: req.request_id,
                        device_id: req.device_id,
                        platform: req.ecosystem,
                        display_name: req.display_name,
                        watch_name: None,
                        device_pubkey_x25519: req.device_pubkey_x25519,
                        account_sub: linked_sub.clone(),
                        session_id: None,
                        expires_at: req.expires_at,
                    };
                    if self.receive_enrollment_request(intake).is_ok() && is_new {
                        summary.new_approval_requests += 1;
                    }
                }
            }
            Err(err) if err.is_vault_replaced() => {
                let _ = self.handle_remote_vault_replaced(&err.to_string());
                summary.vault_replaced = true;
                return Ok(summary);
            }
            Err(err) => return Err(err),
        }

        // 3. Pull remote revocations (logout_everywhere, phone_sign_out, account_session) and enforce locally.
        match client
            .list_pending_revocations(cfg.link_token.as_str())
            .await
        {
            Ok(revocations) => {
                for rev in revocations {
                    let source = rev
                        .revocation_source
                        .as_deref()
                        .unwrap_or("control_plane_revocation");
                    let _ = self
                        .revoke_device_local_only(&rev.device_id, source, "control_plane");
                    if client
                        .ack_revocation(&rev.device_id, cfg.link_token.as_str())
                        .await
                        .is_ok()
                    {
                        summary.applied_remote_revocations += 1;
                    }
                }
            }
            Err(err) if err.is_vault_replaced() => {
                let _ = self.handle_remote_vault_replaced(&err.to_string());
                summary.vault_replaced = true;
                return Ok(summary);
            }
            Err(err) => return Err(err),
        }

        // 4. Drain offline-queued local device revocations to the control plane.
        if let Ok(drained) = self.drain_pending_revocations().await {
            summary.drained_local_revocations = drained;
        }

        Ok(summary)
    }

    /// Processes an incoming phone enrollment request forwarded by the control plane (spec §8.3).
    pub fn receive_enrollment_request(
        &self,
        req: IncomingEnrollmentRequest,
    ) -> Result<EnrollmentIntakeOutcome, AccountError> {
        self.receive_enrollment_request_at(req, Utc::now())
    }

    pub fn receive_enrollment_request_at(
        &self,
        req: IncomingEnrollmentRequest,
        now: DateTime<Utc>,
    ) -> Result<EnrollmentIntakeOutcome, AccountError> {
        let (state, mut enrollments) = self.expire_stale_state(now)?;
        let Some(ref linked) = state.linked else {
            return Err(AccountError::NotLinked);
        };
        if state.phase == AccountLinkPhase::AwaitingLocalConfirmation
            || !linked.local_confirmed
            || !linked.auto_phone_requests_enabled
        {
            return Err(AccountError::LocalConfirmationRequired);
        }
        if state.phase != AccountLinkPhase::Active {
            return Err(AccountError::NotLinked);
        }
        if !req.account_sub.trim().is_empty() && req.account_sub.trim() != linked.google_sub {
            return Err(AccountError::AccountMismatch(
                "enrollment request account_sub does not match linked account".to_string(),
            ));
        }

        let request_id = req.request_id.trim().to_string();
        let device_id = req.device_id.trim().to_string();
        let display_name = req.display_name.trim().to_string();
        if request_id.is_empty() || device_id.is_empty() || display_name.is_empty() {
            return Err(AccountError::InvalidInput(
                "request_id, device_id, and display_name are required".to_string(),
            ));
        }
        let ecosystem = parse_platform_to_ecosystem(&req.platform)
            .map_err(|e| AccountError::InvalidInput(e.to_string()))?;
        let phone_pubkey_hex = normalize_x25519_pubkey_hex(&req.device_pubkey_x25519)
            .map_err(|e| AccountError::InvalidInput(e.to_string()))?;
        let vault_pubkey_hex = self.e2ee.public_hex();

        // Check existing device table for already-paired upgrade vs active device hijack (spec §8.3 step 2 & 6, §13 criterion 10).
        let existing_active_pubkey: Option<Option<String>> = {
            let db = self
                .db
                .lock()
                .map_err(|_| AccountError::Internal(anyhow!("DB lock poisoned")))?;
            db.conn()
                .query_row(
                    "SELECT e2ee_public_key_hex FROM devices WHERE id = ?1 AND revoked_at IS NULL",
                    [&device_id],
                    |r| r.get::<_, Option<String>>(0),
                )
                .optional()
                .map_err(|e| AccountError::Internal(e.into()))?
        };

        if let Some(active_pubkey_opt) = existing_active_pubkey {
            let same_key = active_pubkey_opt
                .as_deref()
                .and_then(|k| normalize_x25519_pubkey_hex(k).ok())
                .is_some_and(|k| k == phone_pubkey_hex);
            if same_key {
                let mut linked_devs = self.load_linked_devices()?;
                linked_devs
                    .entry(device_id.clone())
                    .or_insert_with(|| AccountLinkedDevice {
                        device_id: device_id.clone(),
                        account_sub: linked.google_sub.clone(),
                        session_id: req.session_id.clone(),
                        linked_at: now.to_rfc3339(),
                        enrollment_method: "existing_device_attached".to_string(),
                    });
                self.save_linked_devices(&linked_devs)?;
                if let Ok(db) = self.db.lock() {
                    let _ = db.append_audit(
                        "ok",
                        "account",
                        &format!(
                            "Attached Google account to already-paired device {device_id} (0 duplicate devices)"
                        ),
                    );
                }
                return Ok(EnrollmentIntakeOutcome::AlreadyPaired {
                    device_id,
                    vault_id: linked.vault_id.clone(),
                    vault_pubkey_x25519: vault_pubkey_hex,
                    account_attached: true,
                });
            }
            return Err(AccountError::DeviceAlreadyEnrolled);
        }

        let matching_code = compute_enrollment_matching_code(
            &request_id,
            &device_id,
            &phone_pubkey_hex,
            &vault_pubkey_hex,
        )?;
        let device_pubkey_fingerprint = compute_vault_key_fingerprint(&phone_pubkey_hex)?;

        // Idempotent retry of the exact same pending request.
        if let Some(existing) = enrollments.iter().find(|e| e.request_id == request_id) {
            if existing.status == EnrollmentStatus::Pending
                && existing.device_id == device_id
                && existing.device_pubkey_x25519 == phone_pubkey_hex
            {
                return Ok(EnrollmentIntakeOutcome::Pending {
                    request_id: existing.request_id.clone(),
                    matching_code: existing.matching_code.clone(),
                    vault_pubkey_x25519: vault_pubkey_hex,
                    expires_at: existing.expires_at.clone(),
                });
            }
            return Err(AccountError::EnrollmentAlreadyDecided(format!(
                "{:?}",
                existing.status
            )));
        }

        let max_exp = now + Duration::seconds(MAX_ENROLLMENT_TTL_SECS);
        let effective_exp = req
            .expires_at
            .as_deref()
            .and_then(parse_rfc3339)
            .map(|dt| dt.min(max_exp))
            .unwrap_or(max_exp);
        if effective_exp <= now {
            return Err(AccountError::EnrollmentExpired);
        }

        let expires_at = effective_exp.to_rfc3339();
        enrollments.push(PendingPhoneEnrollment {
            request_id: request_id.clone(),
            device_id: device_id.clone(),
            ecosystem,
            platform: req.platform.trim().to_string(),
            display_name: display_name.clone(),
            watch_name: req.watch_name,
            device_pubkey_x25519: phone_pubkey_hex,
            device_pubkey_fingerprint,
            matching_code: matching_code.clone(),
            account_sub: linked.google_sub.clone(),
            session_id: req.session_id,
            status: EnrollmentStatus::Pending,
            created_at: now.to_rfc3339(),
            expires_at: expires_at.clone(),
            decided_at: None,
            decided_by: None,
            sealed_enrollment: None,
            result_expires_at: None,
        });
        if enrollments.len() > MAX_STORED_ENROLLMENTS {
            let drop_count = enrollments.len() - MAX_STORED_ENROLLMENTS;
            enrollments.drain(0..drop_count);
        }
        self.save_enrollments(&enrollments)?;

        if let Ok(db) = self.db.lock() {
            let _ = db.append_audit(
                "info",
                "account",
                &format!(
                    "Pending phone enrollment request for {} ({}) — awaiting local approval",
                    display_name,
                    ecosystem.as_str()
                ),
            );
        }

        Ok(EnrollmentIntakeOutcome::Pending {
            request_id,
            matching_code,
            vault_pubkey_x25519: vault_pubkey_hex,
            expires_at,
        })
    }

    /// Approves a pending phone enrollment request (from the Mac vault menu/web UI or from an
    /// active paired phone via v2 E2EE), mints a 256-bit device token, seals it to the phone's
    /// X25519 key, and reports the sealed result to the control plane (`docs/ACCOUNT_API.md` §6.4).
    pub async fn approve_enrollment(
        &self,
        request_id: &str,
        expected_matching_code: Option<&str>,
        approved_by: &str,
    ) -> Result<ApproveEnrollmentOutcome, AccountError> {
        self.approve_enrollment_at(request_id, expected_matching_code, approved_by, Utc::now())
            .await
    }

    pub async fn approve_enrollment_at(
        &self,
        request_id: &str,
        expected_matching_code: Option<&str>,
        approved_by: &str,
        now: DateTime<Utc>,
    ) -> Result<ApproveEnrollmentOutcome, AccountError> {
        let (state, mut enrollments) = self.expire_stale_state(now)?;
        let Some(ref linked) = state.linked else {
            return Err(AccountError::NotLinked);
        };
        if state.phase != AccountLinkPhase::Active || !linked.local_confirmed {
            return Err(AccountError::LocalConfirmationRequired);
        }

        let idx = enrollments
            .iter()
            .position(|e| e.request_id == request_id)
            .ok_or(AccountError::EnrollmentNotFound)?;

        let item_status = enrollments[idx].status;
        if item_status == EnrollmentStatus::Expired {
            return Err(AccountError::EnrollmentExpired);
        }
        if item_status != EnrollmentStatus::Pending {
            return Err(AccountError::EnrollmentAlreadyDecided(format!(
                "{item_status:?}"
            )));
        }
        if is_expired_at(&enrollments[idx].expires_at, now) {
            enrollments[idx].status = EnrollmentStatus::Expired;
            enrollments[idx].decided_at = Some(now.to_rfc3339());
            self.save_enrollments(&enrollments)?;
            return Err(AccountError::EnrollmentExpired);
        }

        if let Some(expected_code) = expected_matching_code {
            if normalize_pairing_code(expected_code)
                != normalize_pairing_code(&enrollments[idx].matching_code)
            {
                return Err(AccountError::MatchingCodeMismatch);
            }
        }

        let target = enrollments[idx].clone();
        let now_iso = now.to_rfc3339();
        let raw_token = Zeroizing::new(generate_token_hex());
        let token_hash = sha256_hex(raw_token.as_bytes());
        let vault_pubkey = self.e2ee.public_hex();

        {
            let db = self
                .db
                .lock()
                .map_err(|_| AccountError::Internal(anyhow!("DB lock poisoned")))?;
            let existing_active: bool = db
                .conn()
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM devices WHERE id = ?1 AND revoked_at IS NULL)",
                    [&target.device_id],
                    |r| r.get(0),
                )
                .map_err(|e| AccountError::Internal(e.into()))?;
            if existing_active {
                return Err(AccountError::DeviceAlreadyEnrolled);
            }

            db.conn()
                .execute(
                    "INSERT INTO devices (id, ecosystem, device_tier, display_name, watch_name, api_token_hash, e2ee_public_key_hex, revoked_at, last_ack_at, created_at)
                     VALUES (?1, ?2, 'phone', ?3, ?4, ?5, ?6, NULL, ?7, ?7)
                     ON CONFLICT(id) DO UPDATE SET
                        ecosystem = excluded.ecosystem,
                        display_name = excluded.display_name,
                        watch_name = excluded.watch_name,
                        api_token_hash = excluded.api_token_hash,
                        e2ee_public_key_hex = excluded.e2ee_public_key_hex,
                        revoked_at = NULL,
                        last_ack_at = excluded.last_ack_at",
                    params![
                        target.device_id,
                        target.ecosystem.as_str(),
                        target.display_name,
                        target.watch_name,
                        token_hash,
                        target.device_pubkey_x25519,
                        now_iso,
                    ],
                )
                .map_err(|e| AccountError::Internal(e.into()))?;
            let _ = db.append_audit(
                "ok",
                "pairing",
                &format!(
                    "Approved account-linked phone {} ({}) via {}",
                    target.display_name,
                    target.ecosystem.as_str(),
                    approved_by
                ),
            );
        }

        // Seal device token + vault pubkey strictly to the phone's X25519 key (never send raw token!).
        let sealed_payload = SealedEnrollmentPayload {
            request_id: target.request_id.clone(),
            device_id: target.device_id.clone(),
            device_token: raw_token.to_string(),
            vault_pubkey_x25519: vault_pubkey,
            relay_url: linked.relay_ws_url.clone(),
            vault_id: linked.vault_id.clone(),
            matching_code: target.matching_code.clone(),
            approved_at: now_iso.clone(),
        };
        let sealed_enrollment =
            seal_enrollment_for_phone(&self.e2ee, &target.device_pubkey_x25519, &sealed_payload)?;
        drop(sealed_payload);
        drop(raw_token);

        let result_expires_at = (now + Duration::seconds(ENROLLMENT_RETRY_WINDOW_SECS)).to_rfc3339();
        enrollments[idx].status = EnrollmentStatus::Approved;
        enrollments[idx].decided_at = Some(now_iso.clone());
        enrollments[idx].decided_by = Some(approved_by.to_string());
        enrollments[idx].sealed_enrollment = Some(sealed_enrollment.clone());
        enrollments[idx].result_expires_at = Some(result_expires_at);
        self.save_enrollments(&enrollments)?;

        let mut linked_devs = self.load_linked_devices()?;
        linked_devs.insert(
            target.device_id.clone(),
            AccountLinkedDevice {
                device_id: target.device_id.clone(),
                account_sub: linked.google_sub.clone(),
                session_id: target.session_id.clone(),
                linked_at: now_iso.clone(),
                enrollment_method: "account_approved".to_string(),
            },
        );
        self.save_linked_devices(&linked_devs)?;

        // Map actor to docs/ACCOUNT_API.md §6.4 (`"vault"` or `"paired_device"` + `approving_device_id`).
        let (wire_actor, approving_device_id) = match approved_by.strip_prefix("paired_phone:") {
            Some(dev_id) => ("paired_device".to_string(), Some(dev_id.to_string())),
            None => ("vault".to_string(), None),
        };
        let sealed_wire = to_sealed_enrollment_wire(&self.e2ee, &sealed_enrollment);

        let control_plane_notified = match self.credential_store.load_account_link_token()? {
            Some(link_token) => {
                let body = VaultApproveRequestBody {
                    approved_by: wire_actor,
                    approving_device_id,
                    sealed_enrollment: sealed_wire,
                };
                match self
                    .client()
                    .approve_request(&target.request_id, link_token.as_str(), &body)
                    .await
                {
                    Ok(()) => true,
                    Err(ControlPlaneError::VaultReplaced(msg)) => {
                        let _ = self.handle_remote_vault_replaced(&msg);
                        false
                    }
                    Err(err) => {
                        tracing::warn!(error = %err, request_id = %target.request_id, "failed to report enrollment approval to control plane");
                        false
                    }
                }
            }
            None => false,
        };

        Ok(ApproveEnrollmentOutcome {
            request_id: target.request_id,
            device_id: target.device_id,
            matching_code: target.matching_code,
            approved_at: now_iso,
            sealed_enrollment,
            control_plane_notified,
        })
    }

    /// Denies a pending phone enrollment request; enrolls nothing in `devices` (spec §8.3, §13 criterion 7).
    pub async fn deny_enrollment(
        &self,
        request_id: &str,
        denied_by: &str,
        reason: Option<&str>,
    ) -> Result<DenyEnrollmentOutcome, AccountError> {
        let now = Utc::now();
        let (state, mut enrollments) = self.expire_stale_state(now)?;
        let idx = enrollments
            .iter()
            .position(|e| e.request_id == request_id)
            .ok_or(AccountError::EnrollmentNotFound)?;

        if enrollments[idx].status == EnrollmentStatus::Expired {
            return Err(AccountError::EnrollmentExpired);
        }
        if enrollments[idx].status != EnrollmentStatus::Pending {
            return Err(AccountError::EnrollmentAlreadyDecided(format!(
                "{:?}",
                enrollments[idx].status
            )));
        }

        let now_iso = now.to_rfc3339();
        let device_id = enrollments[idx].device_id.clone();
        let display_name = enrollments[idx].display_name.clone();
        enrollments[idx].status = EnrollmentStatus::Denied;
        enrollments[idx].decided_at = Some(now_iso.clone());
        enrollments[idx].decided_by = Some(denied_by.to_string());
        enrollments[idx].sealed_enrollment = None;
        self.save_enrollments(&enrollments)?;

        if let Ok(db) = self.db.lock() {
            let _ = db.append_audit(
                "warn",
                "account",
                &format!("Denied phone enrollment request for {display_name} ({device_id})"),
            );
        }

        let control_plane_notified = match (
            state.linked.as_ref(),
            self.credential_store.load_account_link_token()?,
        ) {
            (Some(_), Some(link_token)) => match self
                .client()
                .deny_request(request_id, link_token.as_str(), reason)
                .await
            {
                Ok(()) => true,
                Err(ControlPlaneError::VaultReplaced(msg)) => {
                    let _ = self.handle_remote_vault_replaced(&msg);
                    false
                }
                Err(err) => {
                    tracing::warn!(error = %err, %request_id, "failed to report enrollment denial to control plane");
                    false
                }
            },
            _ => false,
        };

        Ok(DenyEnrollmentOutcome {
            request_id: request_id.to_string(),
            device_id,
            denied_at: now_iso,
            control_plane_notified,
        })
    }

    /// Retryable lookup for a phone whose connection dropped during enrollment completion (spec §12).
    pub fn fetch_enrollment_result(
        &self,
        request_id: &str,
        device_pubkey: &str,
    ) -> Result<EnrollmentResultLookup, AccountError> {
        let now = Utc::now();
        let (_, enrollments) = self.expire_stale_state(now)?;
        let Some(entry) = enrollments.into_iter().find(|e| e.request_id == request_id) else {
            return Ok(EnrollmentResultLookup::NotFound);
        };
        let norm_pub = normalize_x25519_pubkey_hex(device_pubkey)
            .map_err(|e| AccountError::InvalidInput(e.to_string()))?;
        if entry.device_pubkey_x25519 != norm_pub {
            return Err(AccountError::MatchingCodeMismatch);
        }
        match entry.status {
            EnrollmentStatus::Pending => Ok(EnrollmentResultLookup::Pending {
                matching_code: entry.matching_code,
                expires_at: entry.expires_at,
            }),
            EnrollmentStatus::Approved => match entry.sealed_enrollment {
                Some(sealed_enrollment) => Ok(EnrollmentResultLookup::Approved {
                    device_id: entry.device_id,
                    matching_code: entry.matching_code,
                    sealed_enrollment,
                }),
                None => Ok(EnrollmentResultLookup::Expired),
            },
            EnrollmentStatus::Denied => Ok(EnrollmentResultLookup::Denied),
            EnrollmentStatus::Expired => Ok(EnrollmentResultLookup::Expired),
        }
    }

    /// Attaches the linked Google account to an already-paired phone authenticated with its existing
    /// v2 E2EE key and device Bearer token (spec §8.3 step 2, §13 criterion 10 — 0 duplicates).
    pub fn attach_existing_paired_device(
        &self,
        device_id: &str,
        expected_account_sub: Option<&str>,
        session_id: Option<String>,
    ) -> Result<AttachExistingDeviceOutcome, AccountError> {
        let state = self.load_link_state()?;
        let Some(ref linked) = state.linked else {
            return Err(AccountError::NotLinked);
        };
        if state.phase != AccountLinkPhase::Active || !linked.local_confirmed {
            return Err(AccountError::LocalConfirmationRequired);
        }
        if let Some(sub) = expected_account_sub {
            if sub.trim() != linked.google_sub {
                return Err(AccountError::AccountMismatch(
                    "phone account_sub does not match vault linked account".to_string(),
                ));
            }
        }

        let exists_active: bool = {
            let db = self
                .db
                .lock()
                .map_err(|_| AccountError::Internal(anyhow!("DB lock poisoned")))?;
            db.conn()
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM devices WHERE id = ?1 AND revoked_at IS NULL)",
                    [device_id],
                    |r| r.get(0),
                )
                .map_err(|e| AccountError::Internal(e.into()))?
        };
        if !exists_active {
            return Err(AccountError::DeviceNotFound);
        }

        let mut linked_devs = self.load_linked_devices()?;
        linked_devs.insert(
            device_id.to_string(),
            AccountLinkedDevice {
                device_id: device_id.to_string(),
                account_sub: linked.google_sub.clone(),
                session_id,
                linked_at: Utc::now().to_rfc3339(),
                enrollment_method: "existing_device_attached".to_string(),
            },
        );
        self.save_linked_devices(&linked_devs)?;

        Ok(AttachExistingDeviceOutcome {
            ok: true,
            already_paired: true,
            device_id: device_id.to_string(),
            vault_id: linked.vault_id.clone(),
            vault_pubkey_x25519: self.e2ee.public_hex(),
            account_attached: true,
        })
    }

    fn revoke_device_local_only(
        &self,
        device_id: &str,
        reason: &str,
        revoked_by: &str,
    ) -> Result<(String, Option<AccountLinkedDevice>), AccountError> {
        let now_iso = Utc::now().to_rfc3339();
        {
            let db = self
                .db
                .lock()
                .map_err(|_| AccountError::Internal(anyhow!("DB lock poisoned")))?;
            let updated = db
                .conn()
                .execute(
                    "UPDATE devices SET revoked_at = ?1, e2ee_public_key_hex = NULL WHERE id = ?2",
                    params![now_iso, device_id],
                )
                .map_err(|e| AccountError::Internal(e.into()))?;
            if updated == 0 {
                return Err(AccountError::DeviceNotFound);
            }
            let _ = db.append_audit(
                "warn",
                "security",
                &format!(
                    "Revoked device {device_id} (by {revoked_by}, reason={reason}) — future sync blocked; existing health records remain intact"
                ),
            );
        }

        let mut linked_devs = self.load_linked_devices()?;
        let removed_link = linked_devs.remove(device_id);
        if removed_link.is_some() {
            self.save_linked_devices(&linked_devs)?;
        }

        let mut enrollments = self.load_enrollments()?;
        let mut enroll_changed = false;
        for e in &mut enrollments {
            if e.device_id == device_id && e.status == EnrollmentStatus::Pending {
                e.status = EnrollmentStatus::Denied;
                e.decided_at = Some(now_iso.clone());
                e.decided_by = Some(revoked_by.to_string());
                enroll_changed = true;
            }
        }
        if enroll_changed {
            self.save_enrollments(&enrollments)?;
        }

        Ok((now_iso, removed_link))
    }

    /// Revokes a device locally immediately (blocks its next sync even if the control plane is
    /// offline), removes it from `account.linked_devices`, and reports session revocation to the
    /// control plane — queuing for retry whenever unreachable (spec §8.4, §13 criterion 12).
    pub async fn revoke_device_with_account_sync(
        &self,
        device_id: &str,
        reason: &str,
        revoked_by: &str,
    ) -> Result<RevokeDeviceOutcome, AccountError> {
        let (now_iso, removed_link) = self.revoke_device_local_only(device_id, reason, revoked_by)?;
        let was_account_linked = removed_link.is_some();

        let mut control_plane_notified = false;
        let mut queued_for_retry = false;

        let link_state = self.load_link_state()?;
        if was_account_linked && link_state.phase == AccountLinkPhase::Active {
            let report = PendingRevocationReport {
                device_id: device_id.to_string(),
                session_id: removed_link.and_then(|d| d.session_id),
                revoked_at: now_iso.clone(),
                reason: reason.to_string(),
                attempts: 0,
            };

            let sent = self.try_send_revocation_report(&report).await;
            if sent {
                control_plane_notified = true;
            } else {
                let mut queue = self.load_pending_revocations()?;
                queue.retain(|r| r.device_id != device_id);
                queue.push(report);
                self.save_pending_revocations(&queue)?;
                queued_for_retry = true;
            }
        }

        Ok(RevokeDeviceOutcome {
            ok: true,
            device_id: device_id.to_string(),
            revoked_at: now_iso,
            was_account_linked,
            control_plane_notified,
            queued_for_retry,
        })
    }

    async fn try_send_revocation_report(&self, report: &PendingRevocationReport) -> bool {
        let Ok(Some(link_token)) = self.credential_store.load_account_link_token() else {
            return false;
        };
        let wire = DeviceRevokedReport {
            device_id: report.device_id.clone(),
            session_id: report.session_id.clone(),
            revoked_at: report.revoked_at.clone(),
            reason: report.reason.clone(),
        };
        match self
            .client()
            .report_device_revoked(&report.device_id, link_token.as_str(), &wire)
            .await
        {
            Ok(()) => true,
            Err(ControlPlaneError::VaultReplaced(msg)) => {
                let _ = self.handle_remote_vault_replaced(&msg);
                false
            }
            Err(err) => {
                tracing::warn!(
                    error = %err,
                    device_id = %report.device_id,
                    "control plane unreachable for revocation report; will retry"
                );
                false
            }
        }
    }

    /// Retries any offline-queued device revocation reports against the control plane.
    pub async fn drain_pending_revocations(&self) -> Result<usize> {
        let link_state = self.load_link_state()?;
        if link_state.phase != AccountLinkPhase::Active {
            return Ok(0);
        }
        let queue = self.load_pending_revocations()?;
        if queue.is_empty() {
            return Ok(0);
        }
        let mut remaining = Vec::new();
        let mut delivered = 0usize;
        for mut item in queue {
            if self.try_send_revocation_report(&item).await {
                delivered += 1;
            } else {
                item.attempts = item.attempts.saturating_add(1);
                remaining.push(item);
            }
        }
        self.save_pending_revocations(&remaining)?;
        Ok(delivered)
    }

    fn revoke_all_account_linked_devices_locally(
        &self,
        reason: &str,
    ) -> Result<(Vec<String>, usize, Vec<PendingRevocationReport>)> {
        let now_iso = Utc::now().to_rfc3339();
        let linked_devs = self.load_linked_devices()?;
        let mut revoked_ids = Vec::new();
        let mut reports = Vec::new();

        {
            let db = self.db.lock().map_err(|_| anyhow!("DB lock poisoned"))?;
            for (device_id, meta) in &linked_devs {
                let updated = db.conn().execute(
                    "UPDATE devices SET revoked_at = ?1, e2ee_public_key_hex = NULL WHERE id = ?2 AND revoked_at IS NULL",
                    params![now_iso, device_id],
                )?;
                if updated > 0 {
                    revoked_ids.push(device_id.clone());
                    reports.push(PendingRevocationReport {
                        device_id: device_id.clone(),
                        session_id: meta.session_id.clone(),
                        revoked_at: now_iso.clone(),
                        reason: reason.to_string(),
                        attempts: 0,
                    });
                }
            }
            if !revoked_ids.is_empty() {
                let _ = db.append_audit(
                    "warn",
                    "account",
                    &format!(
                        "Revoked {} account-linked phone(s) ({reason}); manually paired phones and local health data preserved",
                        revoked_ids.len()
                    ),
                );
            }
        }

        let preserved_manual_devices: usize = {
            let db = self.db.lock().map_err(|_| anyhow!("DB lock poisoned"))?;
            db.conn()
                .query_row(
                    "SELECT count(*) FROM devices WHERE revoked_at IS NULL",
                    [],
                    |r| r.get::<_, i64>(0),
                )
                .unwrap_or(0)
                .max(0) as usize
        };

        self.save_linked_devices(&BTreeMap::new())?;
        Ok((revoked_ids, preserved_manual_devices, reports))
    }

    /// Unlinks the Mac vault from the Google account (`docs/ACCOUNT_API.md` §5.5, spec §8.5 step 6, §13 criterion 15).
    pub async fn unlink(&self, notify_control_plane: bool) -> Result<UnlinkOutcome, AccountError> {
        let state = self.load_link_state()?;
        let mut control_plane_notified = false;
        if notify_control_plane {
            if let (Some(_), Ok(Some(link_token))) = (
                state.linked.as_ref(),
                self.credential_store.load_account_link_token(),
            ) {
                if self.client().unlink_vault(link_token.as_str()).await.is_ok() {
                    control_plane_notified = true;
                }
            }
        }

        let (revoked_account_devices, preserved_manual_devices, _) =
            self.revoke_all_account_linked_devices_locally("vault_unlinked")?;

        let _ = self.credential_store.delete_account_link_token();
        self.save_enrollments(&[])?;
        self.save_pending_revocations(&[])?;
        self.save_link_state(&AccountLinkState::default())?;
        self.set_connection_status("disconnected");
        self.notify_tunnel_changed();

        if let Ok(db) = self.db.lock() {
            let _ = db.append_audit(
                "warn",
                "account",
                "Unlinked Mac vault from Google account; local health data preserved",
            );
        }

        Ok(UnlinkOutcome {
            ok: true,
            phase: AccountLinkPhase::Unlinked,
            revoked_account_devices,
            preserved_manual_devices,
            control_plane_notified,
        })
    }

    /// Handles control-plane notification that another Mac vault replaced this vault as primary
    /// (spec §8.5 steps 2–3, §13 criterion 14). Keeps all local health data intact, deletes the
    /// revoked link credential, clears the account link, and revokes account-linked phones.
    pub fn handle_remote_vault_replaced(&self, reason: &str) -> Result<UnlinkOutcome, AccountError> {
        let (revoked_account_devices, preserved_manual_devices, _) =
            self.revoke_all_account_linked_devices_locally("vault_replaced")?;

        let _ = self.credential_store.delete_account_link_token();
        self.save_enrollments(&[])?;
        self.save_pending_revocations(&[])?;
        let now = Utc::now().to_rfc3339();
        self.save_link_state(&AccountLinkState {
            phase: AccountLinkPhase::Replaced,
            pending_link: None,
            linked: None,
            replaced_at: Some(now),
            replaced_reason: Some(reason.to_string()),
        })?;
        self.set_connection_status("disconnected");
        self.notify_tunnel_changed();

        if let Ok(db) = self.db.lock() {
            let _ = db.append_audit(
                "warn",
                "account",
                "Another Mac vault replaced this vault as primary; cleared account link and revoked account-linked phones while preserving all local health data",
            );
        }

        Ok(UnlinkOutcome {
            ok: true,
            phase: AccountLinkPhase::Replaced,
            revoked_account_devices,
            preserved_manual_devices,
            control_plane_notified: true,
        })
    }

    /// Signs out all sessions everywhere (`docs/ACCOUNT_API.md` §4.7, spec §8.4, §13 criterion 13).
    pub async fn sign_out_everywhere(
        &self,
        notify_control_plane: bool,
    ) -> Result<SignOutEverywhereOutcome, AccountError> {
        let state = self.load_link_state()?;
        if state.phase != AccountLinkPhase::Active {
            return Err(AccountError::NotLinked);
        }

        let (revoked_account_devices, preserved_manual_devices, reports) =
            self.revoke_all_account_linked_devices_locally("sign_out_everywhere")?;

        self.save_enrollments(&[])?;

        let mut control_plane_notified = false;
        let mut queued_for_retry = 0usize;
        if notify_control_plane {
            if let (Some(_), Ok(Some(link_token))) = (
                state.linked.as_ref(),
                self.credential_store.load_account_link_token(),
            ) {
                match self.client().sign_out_everywhere(link_token.as_str()).await {
                    Ok(()) => control_plane_notified = true,
                    Err(ControlPlaneError::VaultReplaced(msg)) => {
                        let _ = self.handle_remote_vault_replaced(&msg);
                    }
                    Err(err) => {
                        tracing::warn!(error = %err, "control plane unreachable during sign-out-everywhere; queuing device revocations");
                    }
                }
            }
        }

        if !control_plane_notified && !reports.is_empty() {
            let mut queue = self.load_pending_revocations()?;
            for r in reports {
                queue.retain(|existing| existing.device_id != r.device_id);
                queue.push(r);
            }
            queued_for_retry = queue.len();
            self.save_pending_revocations(&queue)?;
        }

        Ok(SignOutEverywhereOutcome {
            ok: true,
            revoked_account_devices,
            preserved_manual_devices,
            control_plane_notified,
            queued_for_retry,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_account_api_contract_fingerprint_and_match_code_test_vectors() {
        // docs/ACCOUNT_API.md §2.1 test vectors
        let key_11_b64 = "ERERERERERERERERERERERERERERERERERERERERERE=";
        let key_22_b64 = "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI=";
        let key_11_hex = "11".repeat(32);
        let key_22_hex = "22".repeat(32);

        assert_eq!(compute_vault_key_fingerprint(key_11_b64).unwrap(), "0230-5F7B");
        assert_eq!(compute_vault_key_fingerprint(&key_11_hex).unwrap(), "0230-5F7B");
        assert_eq!(compute_vault_key_fingerprint(key_22_b64).unwrap(), "32AF-5AFE");
        assert_eq!(compute_vault_key_fingerprint(&key_22_hex).unwrap(), "32AF-5AFE");

        // docs/ACCOUNT_API.md §2.2 test vector
        let code = compute_enrollment_matching_code(
            "par-000000000000000000000001",
            "iphone-test-1",
            key_22_b64,
            key_11_b64,
        )
        .unwrap();
        assert_eq!(code, "707-216");

        // Hex input produces the exact same canonical match_code as base64 input.
        let code_hex = compute_enrollment_matching_code(
            "par-000000000000000000000001",
            "iphone-test-1",
            &key_22_hex,
            &key_11_hex,
        )
        .unwrap();
        assert_eq!(code_hex, "707-216");
    }
}
