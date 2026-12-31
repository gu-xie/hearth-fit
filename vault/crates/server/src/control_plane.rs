//! Thin HTTP/HTTPS client for the Hearth Fit account control plane (`app.hearthfit.app`),
//! aligned 1:1 with `docs/ACCOUNT_API.md` and `cloud/src/contract.ts`.

use http::{Method, Request, StatusCode};
use http_body_util::{BodyExt, Full};
use hyper::body::Bytes;
use hyper_util::rt::TokioIo;
use rustls::pki_types::ServerName;
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use std::time::Duration;
use thiserror::Error;
use tokio::net::TcpStream;
use tokio_rustls::TlsConnector;
use url::Url;

pub const DEFAULT_CONTROL_PLANE_URL: &str = "https://app.hearthfit.app";
const DEFAULT_HTTP_TIMEOUT: Duration = Duration::from_secs(10);
const MAX_RESPONSE_BYTES: usize = 2 * 1024 * 1024;

#[derive(Debug, Error)]
pub enum ControlPlaneError {
    #[error("control plane unreachable: {0}")]
    Unreachable(String),
    #[error("vault link was replaced or revoked on the control plane: {0}")]
    VaultReplaced(String),
    #[error("link code expired: {0}")]
    Expired(String),
    #[error("control plane HTTP {status}: {message}")]
    HttpStatus {
        status: u16,
        code: Option<String>,
        message: String,
    },
    #[error("invalid control plane response: {0}")]
    InvalidResponse(String),
}

impl ControlPlaneError {
    pub fn is_offline(&self) -> bool {
        matches!(self, Self::Unreachable(_))
    }

    pub fn is_vault_replaced(&self) -> bool {
        matches!(self, Self::VaultReplaced(_))
    }
}

/// `POST /api/v1/vaults/pair/init` request (`docs/ACCOUNT_API.md` §5.1).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultLinkInitRequest {
    pub device_name: String,
    /// Standard base64-encoded 32-byte X25519 public key.
    pub vault_pubkey_x25519: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub relay_url: Option<String>,
    pub os: String,
    pub app_version: String,
}

/// `POST /api/v1/vaults/pair/init` response (`docs/ACCOUNT_API.md` §5.1).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultLinkInitResponse {
    pub code: String,
    #[serde(alias = "poll_secret")]
    pub poll_token: String,
    pub expires_at: String,
    #[serde(default)]
    pub poll_interval_seconds: Option<u64>,
    #[serde(default, alias = "verify_url", alias = "link_url")]
    pub verification_url: Option<String>,
    #[serde(default)]
    pub vault_pubkey_fingerprint: Option<String>,
}

/// `POST /api/v1/vaults/pair/poll` request (`docs/ACCOUNT_API.md` §5.4).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultLinkPollRequest {
    pub poll_token: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ControlPlaneVaultSummary {
    pub id: String,
    #[serde(default)]
    pub device_name: Option<String>,
    #[serde(default)]
    pub relay_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ControlPlaneAccountInfo {
    #[serde(default)]
    pub user_id: Option<String>,
    #[serde(alias = "sub")]
    pub google_sub: String,
    pub email: String,
    #[serde(default)]
    pub display_name: Option<String>,
}

/// `POST /api/v1/vaults/pair/poll` response (`docs/ACCOUNT_API.md` §5.4).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultLinkPollResponse {
    pub status: String, // "pending" | "linked" | "confirmed" | "expired"
    #[serde(default)]
    pub expires_at: Option<String>,
    #[serde(default)]
    pub vault_id: Option<String>,
    #[serde(default)]
    pub vault: Option<ControlPlaneVaultSummary>,
    #[serde(default, alias = "link_credential", alias = "link_token")]
    pub vault_token: Option<String>,
    #[serde(default)]
    pub account: Option<ControlPlaneAccountInfo>,
    #[serde(default)]
    pub google_sub: Option<String>,
    #[serde(default)]
    pub email: Option<String>,
    #[serde(default)]
    pub display_name: Option<String>,
    #[serde(default, alias = "tunnel_url", alias = "ws_url")]
    pub relay_ws_url: Option<String>,
}

impl VaultLinkPollResponse {
    pub fn resolved_vault_id(&self) -> Option<String> {
        self.vault
            .as_ref()
            .map(|v| v.id.trim().to_string())
            .filter(|s| !s.is_empty())
            .or_else(|| {
                self.vault_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string)
            })
    }

    pub fn resolved_account(&self) -> Option<ControlPlaneAccountInfo> {
        if let Some(ref acct) = self.account {
            return Some(acct.clone());
        }
        let sub = self.google_sub.as_ref()?.trim().to_string();
        let email = self.email.as_ref()?.trim().to_string();
        if sub.is_empty() || email.is_empty() {
            return None;
        }
        Some(ControlPlaneAccountInfo {
            user_id: None,
            google_sub: sub,
            email,
            display_name: self.display_name.clone(),
        })
    }
}

/// `POST /api/v1/vaults/self/heartbeat` request (`docs/ACCOUNT_API.md` §5.5).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultHeartbeatRequest {
    pub device_name: String,
    pub app_version: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub relay_url: Option<String>,
}

/// `POST /api/v1/vaults/self/heartbeat` response (`docs/ACCOUNT_API.md` §5.5).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultHeartbeatResponse {
    pub ok: bool,
    #[serde(default)]
    pub vault_id: Option<String>,
    #[serde(default)]
    pub account: Option<ControlPlaneAccountInfo>,
    #[serde(default, alias = "pending_approval_requests")]
    pub pending_approval_count: Option<usize>,
    #[serde(default, alias = "pending_revocations")]
    pub pending_revocation_count: Option<usize>,
}

/// `GET /api/v1/vaults/self/approval-requests` item (`docs/ACCOUNT_API.md` §6.4).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ControlPlanePendingApprovalRequest {
    pub request_id: String,
    pub device_id: String,
    pub ecosystem: String,
    pub display_name: String,
    pub device_pubkey_x25519: String,
    #[serde(default)]
    pub device_pubkey_fingerprint: Option<String>,
    #[serde(default)]
    pub match_code: Option<String>,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub expires_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultListApprovalRequestsResponse {
    #[serde(default)]
    pub requests: Vec<ControlPlanePendingApprovalRequest>,
}

/// Vault-sealed v2 E2EE enrollment envelope matching `SealedEnrollmentEnvelope` (`docs/ACCOUNT_API.md` §6.4).
/// Never contains a plaintext `device_token` field.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SealedEnrollmentWire {
    pub version: u8,
    /// Standard base64-encoded 32-byte X25519 public key of the approving Mac Vault.
    pub vault_pubkey_x25519: String,
    pub ephemeral_pubkey_b64: String,
    pub nonce_b64: String,
    pub ciphertext_b64: String,
}

/// `POST /api/v1/vaults/self/approval-requests/:requestId/approve` request (`docs/ACCOUNT_API.md` §6.4).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultApproveRequestBody {
    pub approved_by: String, // "vault" | "paired_device"
    #[serde(skip_serializing_if = "Option::is_none")]
    pub approving_device_id: Option<String>,
    pub sealed_enrollment: SealedEnrollmentWire,
}

/// `POST /api/v1/vaults/self/approval-requests/:requestId/deny` request (`docs/ACCOUNT_API.md` §6.4).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultDenyRequestBody {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

/// `POST /api/v1/vaults/self/devices/:deviceId/revoked` request (`docs/ACCOUNT_API.md` §6.6).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceRevokedReport {
    pub device_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub session_id: Option<String>,
    pub revoked_at: String,
    pub reason: String,
}

/// `GET /api/v1/vaults/self/revocations` item (`docs/ACCOUNT_API.md` §6.6).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ControlPlanePendingRevocation {
    pub device_id: String,
    pub revoked_at: String,
    #[serde(default)]
    pub revocation_source: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultListRevocationsResponse {
    #[serde(default)]
    pub revocations: Vec<ControlPlanePendingRevocation>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct ErrorEnvelope {
    #[serde(default)]
    code: Option<String>,
    #[serde(default)]
    error: Option<String>,
    #[serde(default)]
    message: Option<String>,
}

#[derive(Debug, Clone)]
pub struct ControlPlaneClient {
    base_url: String,
    timeout: Duration,
}

impl ControlPlaneClient {
    pub fn new(base_url: impl Into<String>) -> Self {
        let trimmed = base_url.into().trim().trim_end_matches('/').to_string();
        let resolved = if trimmed.is_empty() {
            DEFAULT_CONTROL_PLANE_URL.to_string()
        } else {
            trimmed
        };
        Self {
            base_url: resolved,
            timeout: DEFAULT_HTTP_TIMEOUT,
        }
    }

    pub fn with_timeout(mut self, timeout: Duration) -> Self {
        self.timeout = timeout;
        self
    }

    pub fn base_url(&self) -> &str {
        &self.base_url
    }

    pub fn derive_verify_url(&self, code: &str, explicit: Option<&str>) -> String {
        if let Some(raw) = explicit {
            if let Ok(parsed) = Url::parse(raw) {
                if matches!(parsed.scheme(), "https" | "http") {
                    return parsed.to_string();
                }
            }
        }
        format!("{}/vault/pair?code={}", self.base_url, code)
    }

    pub fn derive_ws_url(&self, explicit: Option<&str>) -> Option<String> {
        explicit
            .map(str::trim)
            .filter(|s| s.starts_with("wss://") || s.starts_with("ws://"))
            .map(str::to_string)
    }

    pub async fn init_vault_link(
        &self,
        req: &VaultLinkInitRequest,
    ) -> Result<VaultLinkInitResponse, ControlPlaneError> {
        self.post_json("/api/v1/vaults/pair/init", None, req).await
    }

    pub async fn poll_vault_link(
        &self,
        req: &VaultLinkPollRequest,
    ) -> Result<VaultLinkPollResponse, ControlPlaneError> {
        match self.post_json("/api/v1/vaults/pair/poll", None, req).await {
            Ok(resp) => Ok(resp),
            // Per docs/ACCOUNT_API.md §5.4: 404 means unknown, expired, or already consumed.
            Err(ControlPlaneError::HttpStatus { status: 404, message, .. }) => {
                Err(ControlPlaneError::Expired(message))
            }
            Err(other) => Err(other),
        }
    }

    pub async fn heartbeat(
        &self,
        vault_token: &str,
        req: &VaultHeartbeatRequest,
    ) -> Result<VaultHeartbeatResponse, ControlPlaneError> {
        self.post_json("/api/v1/vaults/self/heartbeat", Some(vault_token), req)
            .await
    }

    pub async fn list_approval_requests(
        &self,
        vault_token: &str,
    ) -> Result<Vec<ControlPlanePendingApprovalRequest>, ControlPlaneError> {
        let resp: VaultListApprovalRequestsResponse = self
            .get_json("/api/v1/vaults/self/approval-requests", Some(vault_token))
            .await?;
        Ok(resp.requests)
    }

    pub async fn approve_request(
        &self,
        request_id: &str,
        vault_token: &str,
        body: &VaultApproveRequestBody,
    ) -> Result<(), ControlPlaneError> {
        let path = format!("/api/v1/vaults/self/approval-requests/{request_id}/approve");
        let _: serde_json::Value = self.post_json(&path, Some(vault_token), body).await?;
        Ok(())
    }

    pub async fn deny_request(
        &self,
        request_id: &str,
        vault_token: &str,
        reason: Option<&str>,
    ) -> Result<(), ControlPlaneError> {
        let path = format!("/api/v1/vaults/self/approval-requests/{request_id}/deny");
        let body = VaultDenyRequestBody {
            reason: reason.map(str::to_string),
        };
        let _: serde_json::Value = self.post_json(&path, Some(vault_token), &body).await?;
        Ok(())
    }

    pub async fn report_device_revoked(
        &self,
        device_id: &str,
        vault_token: &str,
        report: &DeviceRevokedReport,
    ) -> Result<(), ControlPlaneError> {
        let path = format!("/api/v1/vaults/self/devices/{device_id}/revoked");
        let _: serde_json::Value = self.post_json(&path, Some(vault_token), report).await?;
        Ok(())
    }

    pub async fn list_pending_revocations(
        &self,
        vault_token: &str,
    ) -> Result<Vec<ControlPlanePendingRevocation>, ControlPlaneError> {
        let resp: VaultListRevocationsResponse = self
            .get_json("/api/v1/vaults/self/revocations", Some(vault_token))
            .await?;
        Ok(resp.revocations)
    }

    pub async fn ack_revocation(
        &self,
        device_id: &str,
        vault_token: &str,
    ) -> Result<(), ControlPlaneError> {
        let path = format!("/api/v1/vaults/self/revocations/{device_id}/ack");
        let body = serde_json::json!({});
        let _: serde_json::Value = self.post_json(&path, Some(vault_token), &body).await?;
        Ok(())
    }

    pub async fn unlink_vault(&self, vault_token: &str) -> Result<(), ControlPlaneError> {
        let body = serde_json::json!({});
        let _: serde_json::Value = self
            .post_json("/api/v1/vaults/self/unlink", Some(vault_token), &body)
            .await?;
        Ok(())
    }

    pub async fn sign_out_everywhere(&self, vault_token: &str) -> Result<(), ControlPlaneError> {
        let body = serde_json::json!({ "confirm": true });
        let _: serde_json::Value = self
            .post_json("/api/v1/auth/logout-everywhere", Some(vault_token), &body)
            .await?;
        Ok(())
    }

    async fn get_json<Resp: for<'de> Deserialize<'de>>(
        &self,
        path: &str,
        bearer_token: Option<&str>,
    ) -> Result<Resp, ControlPlaneError> {
        self.request_json(Method::GET, path, bearer_token, Vec::new())
            .await
    }

    async fn post_json<Req: Serialize, Resp: for<'de> Deserialize<'de>>(
        &self,
        path: &str,
        bearer_token: Option<&str>,
        payload: &Req,
    ) -> Result<Resp, ControlPlaneError> {
        let body_bytes = serde_json::to_vec(payload)
            .map_err(|e| ControlPlaneError::InvalidResponse(e.to_string()))?;
        self.request_json(Method::POST, path, bearer_token, body_bytes)
            .await
    }

    async fn request_json<Resp: for<'de> Deserialize<'de>>(
        &self,
        method: Method,
        path: &str,
        bearer_token: Option<&str>,
        body_bytes: Vec<u8>,
    ) -> Result<Resp, ControlPlaneError> {
        let full_url = format!("{}{}", self.base_url, path);
        let parsed = Url::parse(&full_url)
            .map_err(|e| ControlPlaneError::Unreachable(format!("invalid URL {full_url}: {e}")))?;

        let (status, resp_bytes) = tokio::time::timeout(
            self.timeout,
            send_http1_request(&parsed, method, bearer_token, body_bytes),
        )
        .await
        .map_err(|_| ControlPlaneError::Unreachable("request timed out".to_string()))??;

        if status.is_success() {
            if resp_bytes.is_empty() {
                return serde_json::from_slice(b"{}")
                    .map_err(|e| ControlPlaneError::InvalidResponse(e.to_string()));
            }
            return serde_json::from_slice(&resp_bytes)
                .map_err(|e| ControlPlaneError::InvalidResponse(e.to_string()));
        }

        let err_env = serde_json::from_slice::<ErrorEnvelope>(&resp_bytes).ok();
        let code = err_env.as_ref().and_then(|e| e.code.clone());
        let message = err_env
            .as_ref()
            .and_then(|e| e.error.clone().or_else(|| e.message.clone()))
            .unwrap_or_else(|| {
                String::from_utf8_lossy(&resp_bytes)
                    .chars()
                    .take(240)
                    .collect()
            });

        if is_vault_replaced_error(status, code.as_deref(), bearer_token.is_some()) {
            return Err(ControlPlaneError::VaultReplaced(message));
        }
        if status == StatusCode::GONE || code.as_deref() == Some("code_expired") {
            return Err(ControlPlaneError::Expired(message));
        }

        Err(ControlPlaneError::HttpStatus {
            status: status.as_u16(),
            code,
            message,
        })
    }
}

fn is_vault_replaced_error(
    status: StatusCode,
    code: Option<&str>,
    authenticated_vault_call: bool,
) -> bool {
    if matches!(
        code,
        Some("vault_replaced" | "vault_revoked" | "link_revoked" | "vault_unlinked")
    ) {
        return true;
    }
    // `requireVaultBearer` in the control plane returns HTTP 401 with `code: "vault_auth_required"`
    // when a vault bearer token has been revoked or replaced by a new primary vault.
    status == StatusCode::UNAUTHORIZED
        && authenticated_vault_call
        && matches!(code, None | Some("vault_auth_required"))
}

async fn send_http1_request(
    url: &Url,
    method: Method,
    bearer_token: Option<&str>,
    body_bytes: Vec<u8>,
) -> Result<(StatusCode, Bytes), ControlPlaneError> {
    let scheme = url.scheme();
    let host = url
        .host_str()
        .ok_or_else(|| ControlPlaneError::Unreachable("URL missing host".to_string()))?;
    let port = url
        .port_or_known_default()
        .ok_or_else(|| ControlPlaneError::Unreachable("URL missing port".to_string()))?;
    let authority = match url.port() {
        Some(p) => format!("{host}:{p}"),
        None => host.to_string(),
    };
    let path_and_query = match url.query() {
        Some(q) => format!("{}?{q}", url.path()),
        None => url.path().to_string(),
    };

    let mut req_builder = Request::builder()
        .method(method.clone())
        .uri(&path_and_query)
        .header(http::header::HOST, &authority)
        .header(http::header::ACCEPT, "application/json")
        .header(
            http::header::USER_AGENT,
            concat!("hearthfit-vault/", env!("CARGO_PKG_VERSION")),
        );
    if method != Method::GET {
        req_builder = req_builder.header(http::header::CONTENT_TYPE, "application/json");
    }
    if let Some(tok) = bearer_token {
        req_builder = req_builder.header(http::header::AUTHORIZATION, format!("Bearer {tok}"));
    }
    let req = req_builder
        .body(Full::new(Bytes::from(body_bytes)))
        .map_err(|e| ControlPlaneError::InvalidResponse(e.to_string()))?;

    let tcp = TcpStream::connect((host, port))
        .await
        .map_err(|e| ControlPlaneError::Unreachable(format!("connect {host}:{port}: {e}")))?;

    match scheme {
        "http" => {
            let io = TokioIo::new(tcp);
            let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
                .await
                .map_err(|e| ControlPlaneError::Unreachable(format!("http handshake: {e}")))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });
            let resp = sender
                .send_request(req)
                .await
                .map_err(|e| ControlPlaneError::Unreachable(format!("http request: {e}")))?;
            collect_response(resp).await
        }
        "https" => {
            let mut root_store = rustls::RootCertStore::empty();
            root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
            #[allow(deprecated)]
            let provider = Arc::new(rustls::crypto::ring::default_provider());
            let tls_cfg = rustls::ClientConfig::builder_with_provider(provider)
                .with_safe_default_protocol_versions()
                .map_err(|e| ControlPlaneError::Unreachable(format!("TLS config: {e}")))?
                .with_root_certificates(root_store)
                .with_no_client_auth();
            let connector = TlsConnector::from(Arc::new(tls_cfg));
            let server_name = ServerName::try_from(host.to_string())
                .map_err(|e| ControlPlaneError::Unreachable(format!("invalid TLS host: {e}")))?;
            let tls_stream = connector
                .connect(server_name, tcp)
                .await
                .map_err(|e| ControlPlaneError::Unreachable(format!("TLS connect: {e}")))?;
            let io = TokioIo::new(tls_stream);
            let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
                .await
                .map_err(|e| ControlPlaneError::Unreachable(format!("https handshake: {e}")))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });
            let resp = sender
                .send_request(req)
                .await
                .map_err(|e| ControlPlaneError::Unreachable(format!("https request: {e}")))?;
            collect_response(resp).await
        }
        other => Err(ControlPlaneError::Unreachable(format!(
            "unsupported scheme: {other}"
        ))),
    }
}

async fn collect_response(
    resp: hyper::Response<hyper::body::Incoming>,
) -> Result<(StatusCode, Bytes), ControlPlaneError> {
    let status = resp.status();
    let limited = http_body_util::Limited::new(resp.into_body(), MAX_RESPONSE_BYTES);
    let bytes = limited
        .collect()
        .await
        .map_err(|e| ControlPlaneError::InvalidResponse(format!("reading response body: {e}")))?
        .to_bytes();
    Ok((status, bytes))
}
