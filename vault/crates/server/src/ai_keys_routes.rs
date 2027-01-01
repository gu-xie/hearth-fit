//! HTTP routes for Mac Vault AI provider keys (issue #90).
//!
//! - Owner / Web Dashboard routes (`/api/v1/ai-keys*`): guarded by `require_owner_auth`;
//!   NEVER return raw API keys (only provider, configured, last4, updated_at, revision).
//! - Paired-phone device routes (`/api/v1/sync/ai-keys*`): strictly guarded by mandatory
//!   sender-authenticated v2 E2EE (Noise-IK dual-DH + XChaCha20-Poly1305) on BOTH LAN
//!   and relay, rejecting plaintext requests, owner tokens, and revoked devices.

use crate::ai_keys::{AiKeyError, AiKeyMetadata, AiKeySaveOutcome, AiKeySecretRecord};
use crate::routes::{
    authenticate_mandatory_e2ee_device, decode_mandatory_e2ee_v2, encode_mandatory_e2ee_v2,
    json_err, reject_plaintext_e2ee_headers,
};
use crate::state::AppState;
use axum::body::Bytes;
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::Utc;
use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

pub fn owner_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/ai-keys", get(owner_list_ai_keys))
        .route(
            "/api/v1/ai-keys/{provider}",
            post(owner_save_ai_key).delete(owner_delete_ai_key),
        )
        .route(
            "/api/v1/ai-keys/{provider}/delete",
            post(owner_delete_ai_key),
        )
}

pub fn device_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/sync/ai-keys", get(device_fetch_ai_keys))
        .route("/api/v1/sync/ai-keys/{provider}", post(device_save_ai_key))
        .route(
            "/api/v1/sync/ai-keys/{provider}/delete",
            post(device_delete_ai_key),
        )
}

fn map_ai_key_error(err: AiKeyError) -> Response {
    match err {
        AiKeyError::InvalidProvider(msg) => {
            json_err(StatusCode::BAD_REQUEST, "invalid_provider", msg)
        }
        AiKeyError::InvalidApiKey => json_err(
            StatusCode::BAD_REQUEST,
            "invalid_api_key",
            err.to_string(),
        ),
        AiKeyError::Store(_) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "ai_key_store_error",
            "Could not access vault AI key store",
        ),
    }
}

fn record_sanitized_audit(state: &AppState, message: &str) {
    if let Ok(db) = state.db.lock() {
        let _ = db.append_audit("ok", "ai_keys", message);
    }
}

fn emit_ai_key_metadata_event(state: &AppState, meta: &AiKeyMetadata) {
    state.emit_event(
        "ai_keys_changed",
        serde_json::json!({
            "provider": meta.provider,
            "configured": meta.configured,
            "last4": meta.last4,
            "updated_at": meta.updated_at,
            "revision": meta.revision,
        }),
    );
}

// ---------- Owner / Web Dashboard routes (NEVER return raw keys) ----------

#[derive(Serialize)]
struct OwnerListAiKeysResponse {
    providers: Vec<AiKeyMetadata>,
}

async fn owner_list_ai_keys(State(state): State<AppState>) -> Response {
    match state.ai_keys.list_metadata() {
        Ok(providers) => Json(OwnerListAiKeysResponse { providers }).into_response(),
        Err(err) => map_ai_key_error(err),
    }
}

#[derive(Deserialize)]
struct OwnerSaveAiKeyRequest {
    api_key: String,
}

#[derive(Serialize)]
struct OwnerSaveAiKeyResponse {
    ok: bool,
    provider: AiKeyMetadata,
}

async fn owner_save_ai_key(
    State(state): State<AppState>,
    Path(provider): Path<String>,
    Json(req): Json<OwnerSaveAiKeyRequest>,
) -> Response {
    let raw_key = Zeroizing::new(req.api_key);
    match state.ai_keys.save_key(&provider, raw_key.as_str(), false) {
        Ok(AiKeySaveOutcome::Stored(rec)) | Ok(AiKeySaveOutcome::VaultWins(rec)) => {
            record_sanitized_audit(
                &state,
                &format!("Vault owner updated AI provider key ({})", rec.metadata.provider),
            );
            emit_ai_key_metadata_event(&state, &rec.metadata);
            Json(OwnerSaveAiKeyResponse {
                ok: true,
                provider: rec.metadata,
            })
            .into_response()
        }
        Err(err) => map_ai_key_error(err),
    }
}

async fn owner_delete_ai_key(
    State(state): State<AppState>,
    Path(provider): Path<String>,
) -> Response {
    match state.ai_keys.delete_key(&provider) {
        Ok(meta) => {
            record_sanitized_audit(
                &state,
                &format!("Vault owner removed AI provider key ({})", meta.provider),
            );
            emit_ai_key_metadata_event(&state, &meta);
            Json(OwnerSaveAiKeyResponse {
                ok: true,
                provider: meta,
            })
            .into_response()
        }
        Err(err) => map_ai_key_error(err),
    }
}

// ---------- Mandatory v2 E2EE Device Sync Routes ----------

#[derive(Serialize)]
struct DeviceAiKeyItem {
    provider: String,
    display_name: String,
    configured: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    api_key: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    last4: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    updated_at: Option<String>,
    revision: u64,
}

impl From<AiKeySecretRecord> for DeviceAiKeyItem {
    fn from(rec: AiKeySecretRecord) -> Self {
        Self {
            provider: rec.metadata.provider,
            display_name: rec.metadata.display_name,
            configured: rec.metadata.configured,
            api_key: rec.api_key.map(|k| k.to_string()),
            last4: rec.metadata.last4,
            updated_at: rec.metadata.updated_at,
            revision: rec.metadata.revision,
        }
    }
}

#[derive(Serialize)]
struct DeviceFetchAiKeysResponse {
    vault_pubkey_x25519: String,
    synced_at: String,
    providers: Vec<DeviceAiKeyItem>,
}

async fn device_fetch_ai_keys(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    match state.ai_keys.list_secrets() {
        Ok(records) => {
            let resp = DeviceFetchAiKeysResponse {
                vault_pubkey_x25519: state.e2ee.public_hex(),
                synced_at: Utc::now().to_rfc3339(),
                providers: records.into_iter().map(DeviceAiKeyItem::from).collect(),
            };
            encode_mandatory_e2ee_v2(
                &state,
                &dev,
                &peer_pub,
                "GET",
                "/api/v1/sync/ai-keys",
                &resp,
            )
        }
        Err(err) => map_ai_key_error(err),
    }
}

#[derive(Deserialize)]
struct DeviceSaveAiKeyRequest {
    api_key: String,
    #[serde(default)]
    if_absent: bool,
}

#[derive(Serialize)]
struct DeviceSaveAiKeyResponse {
    outcome: String, // "stored" | "vault_wins"
    provider: String,
    display_name: String,
    configured: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    api_key: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    last4: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    updated_at: Option<String>,
    revision: u64,
    synced_at: String,
}

async fn device_save_ai_key(
    State(state): State<AppState>,
    Path(provider): Path<String>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let path = format!("/api/v1/sync/ai-keys/{provider}");
    let req: DeviceSaveAiKeyRequest =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", &path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };
    let raw_key = Zeroizing::new(req.api_key);
    match state
        .ai_keys
        .save_key(&provider, raw_key.as_str(), req.if_absent)
    {
        Ok(outcome) => {
            let (outcome_label, rec) = match outcome {
                AiKeySaveOutcome::Stored(rec) => {
                    record_sanitized_audit(
                        &state,
                        &format!(
                            "{} updated AI provider key ({})",
                            dev.device_id, rec.metadata.provider
                        ),
                    );
                    emit_ai_key_metadata_event(&state, &rec.metadata);
                    ("stored", rec)
                }
                AiKeySaveOutcome::VaultWins(rec) => ("vault_wins", rec),
            };
            let resp = DeviceSaveAiKeyResponse {
                outcome: outcome_label.to_string(),
                provider: rec.metadata.provider,
                display_name: rec.metadata.display_name,
                configured: rec.metadata.configured,
                api_key: rec.api_key.map(|k| k.to_string()),
                last4: rec.metadata.last4,
                updated_at: rec.metadata.updated_at,
                revision: rec.metadata.revision,
                synced_at: Utc::now().to_rfc3339(),
            };
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &resp)
        }
        Err(err) => map_ai_key_error(err),
    }
}

#[derive(Deserialize, Default)]
struct DeviceDeleteAiKeyRequest {}

#[derive(Serialize)]
struct DeviceDeleteAiKeyResponse {
    outcome: String, // "deleted"
    provider: String,
    display_name: String,
    configured: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    last4: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    updated_at: Option<String>,
    revision: u64,
    synced_at: String,
}

async fn device_delete_ai_key(
    State(state): State<AppState>,
    Path(provider): Path<String>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let path = format!("/api/v1/sync/ai-keys/{provider}/delete");
    let _req: DeviceDeleteAiKeyRequest =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", &path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };
    match state.ai_keys.delete_key(&provider) {
        Ok(meta) => {
            record_sanitized_audit(
                &state,
                &format!("{} removed AI provider key ({})", dev.device_id, meta.provider),
            );
            emit_ai_key_metadata_event(&state, &meta);
            let resp = DeviceDeleteAiKeyResponse {
                outcome: "deleted".to_string(),
                provider: meta.provider,
                display_name: meta.display_name,
                configured: meta.configured,
                last4: meta.last4,
                updated_at: meta.updated_at,
                revision: meta.revision,
                synced_at: Utc::now().to_rfc3339(),
            };
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &resp)
        }
        Err(err) => map_ai_key_error(err),
    }
}
