use crate::account::AccountLinkPhase;
use crate::account_routes::{
    control_plane_routes as account_control_plane_routes, device_routes as account_device_routes,
    map_account_error, owner_routes as account_owner_routes,
};
use crate::ai_keys_routes::{
    device_routes as ai_keys_device_routes, owner_routes as ai_keys_owner_routes,
};
use crate::canonical_feed_routes::device_routes as canonical_device_routes;
use crate::reports::{Report, ReportError};
use crate::state::AppState;
use crate::training_sync_routes::{
    apply_reconcile_triage_if_workouts_exist, device_routes as training_device_routes,
    owner_routes as training_owner_routes,
};
use axum::body::Bytes;
use axum::extract::{Path, Query, Request, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode};
use axum::middleware::{self, Next};
use axum::response::sse::{Event, KeepAlive, Sse};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Duration, NaiveDate, Utc};
use futures_util::stream::Stream;
use hearth_dedupe::TriageStatus;
use pulsebridge_compare::{compute_gps_comparison, compute_hr_agreement};
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::{
    generate_pairing_code, generate_token_hex, normalize_pairing_code,
    open_authenticated_envelope, seal_authenticated_envelope, sha256_hex, E2eeEnvelope,
};
use pulsebridge_core::export::export_full_vault;
use pulsebridge_core::sync_conflicts::apply_triage_decision_with_revision;
use pulsebridge_core::types::{Ecosystem, GpsPoint, HrSamplePoint};
use pulsebridge_reconcile::cutover::{read_cutover_status, CutoverStatus};
use pulsebridge_reconcile::dedupe_bridge::{
    get_canonical_daily_totals, get_canonical_revision, get_canonical_triage_items,
    get_canonical_workouts,
};
use pulsebridge_reconcile::engine::{
    AckRequest, PushBatchRequest, RouteAttachRequest, SyncEngine,
};
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::convert::Infallible;
use tower_http::cors::CorsLayer;
use tower_http::services::{ServeDir, ServeFile};
use tower_http::set_header::SetResponseHeaderLayer;

const E2EE_CONTENT_TYPE: &str = "application/vnd.pulsebridge.e2ee+json";

async fn require_owner_auth(
    State(state): State<AppState>,
    req: Request,
    next: Next,
) -> Response {
    let bearer = req
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "));
    let explicit = req
        .headers()
        .get("x-pulsebridge-owner-token")
        .and_then(|v| v.to_str().ok());
    let candidate = explicit.or(bearer);
    match candidate {
        Some(tok) if state.verify_owner_token(tok) => next.run(req).await,
        _ => json_err(
            StatusCode::UNAUTHORIZED,
            "owner_auth_required",
            "Owner authentication token required",
        ),
    }
}

async fn track_upload(State(state): State<AppState>, req: Request, next: Next) -> Response {
    let _upload = if req.method() == axum::http::Method::POST {
        Some(state.sync_activity.upload().await)
    } else {
        None
    };
    next.run(req).await
}

fn device_sync_routes(state: &AppState) -> Router<AppState> {
    Router::new()
        .route("/api/v1/sync/push", post(sync_push))
        .route("/api/v1/sync/pull", get(sync_pull))
        .route("/api/v1/sync/ack", post(sync_ack))
        .route("/api/v1/workouts/{origin_id}/route", post(attach_route))
        .merge(training_device_routes())
        .merge(canonical_device_routes())
        .merge(crate::replication::routes())
        .merge(account_device_routes())
        .merge(ai_keys_device_routes())
        .layer(middleware::from_fn_with_state(state.clone(), track_upload))
}

/// Dedicated in-process router. No HTTP header can opt a LAN request into relay authentication.
pub fn phone_relay_router(mut state: AppState) -> Router {
    state.phone_relay = true;
    device_sync_routes(&state).with_state(state)
}

pub fn build_router(state: AppState) -> Router {
    let allowed_origins: Vec<HeaderValue> = [
        "http://127.0.0.1:5173",
        "http://localhost:5173",
        "http://127.0.0.1:8787",
        "http://localhost:8787",
    ]
    .into_iter()
    .filter_map(|o| HeaderValue::from_str(o).ok())
    .collect();

    let cors = CorsLayer::new()
        .allow_origin(allowed_origins)
        .allow_methods([Method::GET, Method::POST, Method::DELETE, Method::OPTIONS])
        .allow_headers([
            header::AUTHORIZATION,
            header::CONTENT_TYPE,
            header::HeaderName::from_static("x-pulsebridge-owner-token"),
            header::HeaderName::from_static("x-pulsebridge-e2ee"),
            header::HeaderName::from_static("x-hearthfit-vault-link-token"),
        ]);

    // 1. Public health & one-time code pairing completion
    let public_routes = Router::new()
        .route("/healthz", get(healthz))
        .route("/api/v1/healthz", get(healthz))
        .route("/api/v1/devices/pair/complete", post(pair_complete))
        // Old QR links must not fall through to the dashboard SPA.
        .route("/vault/pair", axum::routing::any(retired_pairing))
        .route("/vault/pair/{*path}", axum::routing::any(retired_pairing));

    // 2. Phone sync router (device Bearer token + mandatory v2 authenticated E2EE over relay;
    //    training sync/conflict routes, canonical feed/triage/health routes, and account
    //    delegated routes enforce mandatory v2 E2EE everywhere on both LAN and relay and reject
    //    dashboard/owner auth)
    let sync_routes = device_sync_routes(&state);

    // 3. Owner admin & unified dashboard router (strictly guarded by require_owner_auth)
    let owner_routes = Router::new()
        .route("/api/v1/devices", get(list_devices))
        .route("/api/v1/devices/pair/init", post(pair_init))
        .route("/api/v1/account/link/init", post(retired_pairing))
        .route("/api/v1/account/link/poll", post(retired_pairing))
        .route("/api/v1/devices/{id}/revoke", post(revoke_device))
        .route("/api/v1/overview", get(get_overview))
        .route("/api/v1/triage", get(get_triage))
        .route("/api/v1/triage/decision", post(post_triage_decision))
        .route("/api/v1/comparisons", get(list_comparisons))
        .route("/api/v1/comparisons/{pair_id}", get(get_comparison_detail))
        .route("/api/v1/comparisons/{pair_id}/unpair", post(unpair_comparison))
        .route("/api/v1/comparisons/restore", post(restore_comparison_pair))
        .route("/api/v1/audit", get(get_audit))
        .route("/api/v1/policy", get(get_policy).post(post_policy))
        .route("/api/v1/vault/pause", post(post_vault_pause))
        .route("/api/v1/export/full", post(post_export_full))
        .route("/api/v1/diagnostics", get(get_diagnostics))
        .route("/api/v1/events", get(sse_events))
        .merge(training_owner_routes())
        .merge(account_owner_routes())
        .merge(ai_keys_owner_routes())
        .layer(middleware::from_fn_with_state(
            state.clone(),
            require_owner_auth,
        ));

    let api = Router::new()
        .merge(public_routes)
        .merge(sync_routes)
        .merge(owner_routes)
        .merge(account_control_plane_routes())
        .layer(SetResponseHeaderLayer::overriding(
            header::CACHE_CONTROL,
            HeaderValue::from_static("no-store"),
        ))
        .layer(cors)
        .with_state(state.clone());

    if let Some(ref static_dir) = state.static_dir {
        let index_html = static_dir.join("index.html");
        api.fallback_service(ServeDir::new(static_dir).fallback(ServeFile::new(index_html)))
    } else {
        api
    }
}

pub(crate) fn json_err(status: StatusCode, code: &str, message: impl Into<String>) -> Response {
    (
        status,
        Json(serde_json::json!({ "error": message.into(), "code": code })),
    )
        .into_response()
}

pub(crate) struct AuthedDevice {
    pub(crate) pairing_digest: String,
    pub(crate) device_id: String,
    pub(crate) ecosystem: Ecosystem,
    pub(crate) e2ee_pubkey_hex: Option<String>,
}

pub(crate) fn device_bearer(headers: &HeaderMap) -> Result<&str, Response> {
    headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| json_err(StatusCode::UNAUTHORIZED, "missing_token", "Bearer token required"))
}

pub(crate) fn authenticate_device(state: &AppState, headers: &HeaderMap) -> Result<AuthedDevice, Response> {
    let auth = device_bearer(headers)?;
    let db = state
        .db
        .lock()
        .map_err(|_| json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed"))?;
    authenticate_device_on(state, auth, &db)
}

// For reads and health decode only. Health always reauthorizes on the
// locked writer. Other mutations keep their original writer-side check.
fn authenticate_read_device(state: &AppState, headers: &HeaderMap) -> Result<AuthedDevice, Response> {
    let auth = device_bearer(headers)?;
    let db = state
        .auth_db
        .lock()
        .map_err(|_| json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed"))?;
    authenticate_device_on(state, auth, &db)
}

pub(crate) fn authenticate_device_on(
    state: &AppState,
    auth: &str,
    db: &pulsebridge_core::db::Database,
) -> Result<AuthedDevice, Response> {
    let hash = if state.phone_relay {
        // A vault has only a handful of devices. Resolve the scoped bearer against local
        // token digests without persisting an additional usable secret or trusting an ID.
        let digest = || -> rusqlite::Result<Option<String>> {
            let mut stmt = db.conn().prepare("SELECT api_token_hash FROM devices WHERE api_token_hash IS NOT NULL")?;
            for row in stmt.query_map([], |r| r.get::<_, String>(0))? {
                let hash = row?;
                if crate::account::constant_time_hash_eq(&crate::account::relay_bearer(&hash), auth) {
                    return Ok(Some(hash));
                }
            }
            Ok(None)
        };
        digest().ok().flatten().ok_or_else(|| json_err(
            StatusCode::UNAUTHORIZED, "invalid_token", "Unknown relay credential"
        ))?
    } else {
        sha256_hex(auth.trim().as_bytes())
    };
    let row: Option<(String, String, Option<String>, Option<String>)> = db
        .conn()
        .query_row(
            "SELECT id, ecosystem, e2ee_public_key_hex, revoked_at FROM devices WHERE api_token_hash = ?1",
            [&hash],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()
        .map_err(|e| json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;

    let Some((device_id, eco_s, pubkey, revoked_at)) = row else {
        return Err(json_err(StatusCode::UNAUTHORIZED, "invalid_token", "Unknown device token"));
    };
    if revoked_at.is_some() {
        return Err(json_err(
            StatusCode::FORBIDDEN,
            "device_revoked",
            "Device access has been revoked; re-pair in PulseBridge Vault",
        ));
    }
    let ecosystem = Ecosystem::parse(&eco_s)
        .ok_or_else(|| json_err(StatusCode::INTERNAL_SERVER_ERROR, "bad_eco", "Invalid device ecosystem"))?;
    Ok(AuthedDevice {
        pairing_digest: hash,
        device_id,
        ecosystem,
        e2ee_pubkey_hex: pubkey,
    })
}

pub(crate) fn is_relayed_request(headers: &HeaderMap) -> bool {
    headers
        .get("x-pulsebridge-relayed")
        .and_then(|v| v.to_str().ok())
        == Some("1")
}

pub(crate) fn reject_dashboard_or_owner_access(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(), Response> {
    if headers.contains_key("x-pulsebridge-owner-token") {
        return Err(json_err(
            StatusCode::FORBIDDEN,
            "dashboard_path_forbidden",
            "Device sync endpoints cannot be accessed with owner/dashboard credentials",
        ));
    }
    if let Some(bearer) = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
    {
        if state.verify_owner_token(bearer.trim()) {
            return Err(json_err(
                StatusCode::FORBIDDEN,
                "dashboard_path_forbidden",
                "Device sync endpoints cannot be accessed with owner/dashboard credentials",
            ));
        }
    }
    Ok(())
}

pub(crate) fn authenticate_mandatory_e2ee_device(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(AuthedDevice, String), Response> {
    reject_dashboard_or_owner_access(state, headers)?;
    require_device_key(authenticate_device(state, headers)?)
}

pub(crate) fn authenticate_read_e2ee_device(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(AuthedDevice, String), Response> {
    reject_dashboard_or_owner_access(state, headers)?;
    require_device_key(authenticate_read_device(state, headers)?)
}

fn require_device_key(dev: AuthedDevice) -> Result<(AuthedDevice, String), Response> {
    let Some(pubkey) = dev
        .e2ee_pubkey_hex
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
    else {
        return Err(json_err(
            StatusCode::FORBIDDEN,
            "missing_device_pubkey",
            "Enrolled device must have a verified X25519 public key for mandatory v2 E2EE sync",
        ));
    };
    Ok((dev, pubkey))
}

fn is_e2ee_media_type(raw: &str) -> bool {
    raw.split(';')
        .next()
        .map(str::trim)
        .is_some_and(|mt| mt.eq_ignore_ascii_case(E2EE_CONTENT_TYPE))
}

pub(crate) fn reject_plaintext_e2ee_headers(headers: &HeaderMap) -> Result<(), Response> {
    if let Some(raw) = headers.get("x-pulsebridge-e2ee").and_then(|v| v.to_str().ok()) {
        let trimmed = raw.trim();
        if trimmed != "1" && !trimmed.eq_ignore_ascii_case("true") {
            return Err(json_err(
                StatusCode::UNSUPPORTED_MEDIA_TYPE,
                "e2ee_required",
                "Authenticated v2 E2EE is mandatory on training sync endpoints and cannot be disabled",
            ));
        }
    }
    if let Some(accept) = headers.get(header::ACCEPT).and_then(|v| v.to_str().ok()) {
        let trimmed = accept.trim();
        if !trimmed.is_empty() {
            let allows_e2ee = trimmed.split(',').any(|part| {
                let mt = part.split(';').next().map(str::trim).unwrap_or("");
                mt.eq_ignore_ascii_case(E2EE_CONTENT_TYPE)
                    || mt == "*/*"
                    || mt.eq_ignore_ascii_case("application/*")
            });
            if !allows_e2ee {
                return Err(json_err(
                    StatusCode::UNSUPPORTED_MEDIA_TYPE,
                    "e2ee_required",
                    "Authenticated v2 E2EE response (application/vnd.pulsebridge.e2ee+json) is mandatory",
                ));
            }
        }
    }
    Ok(())
}

pub(crate) fn decode_mandatory_e2ee_v2<T: serde::de::DeserializeOwned>(
    state: &AppState,
    dev: &AuthedDevice,
    expected_sender_pub: &str,
    headers: &HeaderMap,
    method: &str,
    path: &str,
    body: &Bytes,
) -> Result<T, Response> {
    reject_plaintext_e2ee_headers(headers)?;
    let is_e2ee = headers
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(is_e2ee_media_type);
    if !is_e2ee {
        return Err(json_err(
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "e2ee_required",
            "Authenticated v2 E2EE envelope (application/vnd.pulsebridge.e2ee+json) is mandatory",
        ));
    }

    let env: E2eeEnvelope = serde_json::from_slice(body)
        .map_err(|e| json_err(StatusCode::BAD_REQUEST, "bad_envelope", e.to_string()))?;
    if env.version != 2 {
        return Err(json_err(
            StatusCode::BAD_REQUEST,
            "e2ee_v2_required",
            format!("Sync requires E2EE envelope v2, got v{}", env.version),
        ));
    }
    if env.device_id != dev.device_id {
        return Err(json_err(
            StatusCode::FORBIDDEN,
            "device_mismatch",
            "Envelope device_id does not match authenticated token",
        ));
    }
    let plain = open_authenticated_envelope(&state.e2ee, expected_sender_pub, method, path, &env)
        .map_err(|e| {
            json_err(
                StatusCode::BAD_REQUEST,
                "e2ee_decrypt_failed",
                e.to_string(),
            )
        })?;
    serde_json::from_slice(&plain)
        .map_err(|e| json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()))
}

pub(crate) fn encode_mandatory_e2ee_v2<T: Serialize>(
    state: &AppState,
    dev: &AuthedDevice,
    peer_pubkey: &str,
    method: &str,
    path: &str,
    payload: &T,
) -> Response {
    let Ok(bytes) = serde_json::to_vec(payload) else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "e2ee_serialize_failed",
            "Failed to serialize response payload for E2EE",
        );
    };
    seal_response(state, dev, peer_pubkey, method, path, &bytes)
}

pub(crate) async fn seal_phone_report(
    state: AppState,
    headers: HeaderMap,
    device: AuthedDevice,
    path: &'static str,
    bytes: Bytes,
) -> Response {
    // A device can be revoked or re-paired while a shared read is running.
    // Only the projection is shared. Seal a fresh envelope per authorized request.
    tokio::task::spawn_blocking(move || {
        if state.is_paused() {
            return json_err(StatusCode::SERVICE_UNAVAILABLE, "vault_paused", "Vault sync is paused");
        }
        let (current, peer) = match authenticate_read_e2ee_device(&state, &headers) {
            Ok(auth) => auth,
            Err(response) => return response,
        };
        if current.pairing_digest != device.pairing_digest
            || current.device_id != device.device_id
            || current.e2ee_pubkey_hex != device.e2ee_pubkey_hex
            || current.ecosystem != device.ecosystem
        {
            return json_err(StatusCode::FORBIDDEN, "device_changed", "Pairing changed");
        }
        seal_response(&state, &current, &peer, "GET", path, &bytes)
    })
    .await
    .unwrap_or_else(|_| json_err(StatusCode::INTERNAL_SERVER_ERROR, "report_failed", "Report unavailable"))
}

fn seal_response(
    state: &AppState,
    dev: &AuthedDevice,
    peer_pubkey: &str,
    method: &str,
    path: &str,
    bytes: &[u8],
) -> Response {
    match seal_authenticated_envelope(&state.e2ee, peer_pubkey, &dev.device_id, method, path, bytes)
    {
        Ok(env) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, E2EE_CONTENT_TYPE)],
            Json(env),
        )
            .into_response(),
        Err(_) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "e2ee_seal_failed",
            "Failed to seal E2EE response envelope",
        ),
    }
}

pub(crate) fn decode_maybe_e2ee<T: serde::de::DeserializeOwned>(
    state: &AppState,
    dev: &AuthedDevice,
    headers: &HeaderMap,
    method: &str,
    path: &str,
    body: &Bytes,
) -> Result<(T, bool), Response> {
    let relayed = is_relayed_request(headers);
    let is_e2ee = headers
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|ct| ct.starts_with(E2EE_CONTENT_TYPE));

    // Never allow plaintext sync submissions over the Cloudflare relay.
    if relayed && !is_e2ee {
        return Err(json_err(
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "e2ee_required",
            "Authenticated v2 E2EE envelope (application/vnd.pulsebridge.e2ee+json) is mandatory over relay",
        ));
    }

    if is_e2ee {
        let Some(ref expected_sender_pub) = dev.e2ee_pubkey_hex else {
            return Err(json_err(
                StatusCode::FORBIDDEN,
                "missing_device_pubkey",
                "Enrolled device has no verified X25519 public key",
            ));
        };
        let env: E2eeEnvelope = serde_json::from_slice(body)
            .map_err(|e| json_err(StatusCode::BAD_REQUEST, "bad_envelope", e.to_string()))?;
        if env.device_id != dev.device_id {
            return Err(json_err(
                StatusCode::FORBIDDEN,
                "device_mismatch",
                "Envelope device_id does not match authenticated token",
            ));
        }
        // Strictly verify sender-authenticated dual-DH v2 envelope against enrolled device pubkey.
        let plain = open_authenticated_envelope(&state.e2ee, expected_sender_pub, method, path, &env)
            .map_err(|e| json_err(StatusCode::BAD_REQUEST, "e2ee_decrypt_failed", e.to_string()))?;
        let plain = crate::batch_codec::decode(path, plain)
            .map_err(|_| json_err(StatusCode::BAD_REQUEST, "invalid_batch", "Invalid compressed batch"))?;
        let parsed: T = serde_json::from_slice(&plain)
            .map_err(|e| json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()))?;
        Ok((parsed, true))
    } else {
        let parsed: T = serde_json::from_slice(body)
            .map_err(|e| json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()))?;
        Ok((parsed, false))
    }
}

pub(crate) fn encode_maybe_e2ee<T: Serialize>(
    state: &AppState,
    dev: &AuthedDevice,
    require_e2ee: bool,
    method: &str,
    path: &str,
    payload: &T,
) -> Response {
    if require_e2ee {
        let Some(ref peer_pub) = dev.e2ee_pubkey_hex else {
            // Fail closed — never fall back to plaintext JSON!
            return json_err(
                StatusCode::INTERNAL_SERVER_ERROR,
                "e2ee_seal_failed",
                "Cannot seal E2EE response: missing enrolled device public key",
            );
        };
        let Ok(bytes) = serde_json::to_vec(payload) else {
            return json_err(
                StatusCode::INTERNAL_SERVER_ERROR,
                "e2ee_serialize_failed",
                "Failed to serialize response payload for E2EE",
            );
        };
        match seal_authenticated_envelope(&state.e2ee, peer_pub, &dev.device_id, method, path, &bytes)
        {
            Ok(env) => (
                StatusCode::OK,
                [(header::CONTENT_TYPE, E2EE_CONTENT_TYPE)],
                Json(env),
            )
                .into_response(),
            Err(_) => json_err(
                StatusCode::INTERNAL_SERVER_ERROR,
                "e2ee_seal_failed",
                "Failed to seal E2EE response envelope",
            ),
        }
    } else {
        Json(payload).into_response()
    }
}

async fn healthz(State(state): State<AppState>) -> impl IntoResponse {
    let relay = state
        .relay_status
        .read()
        .map(|r| r.clone())
        .unwrap_or_default();
    let cutover = state
        .status_db
        .lock()
        .ok()
        .and_then(|db| read_cutover_status(&db).ok())
        .unwrap_or(CutoverStatus {
            outbound_health_writes: "disabled".to_string(),
            outbox_pending: 0,
            blocked_legacy_outbox_ops: 0,
            preserved_mirror_components: 0,
            preserved_sync_targets: 0,
        });
    Json(serde_json::json!({
        "ok": true,
        "service": "pulsebridge-vault",
        "version": state.version,
        "vault_pubkey_x25519": state.e2ee.public_hex(),
        "paused": state.is_paused(),
        "db_size_bytes": state.db_size_bytes(),
        "keychain_active": state.keychain_active,
        "outbound_health_writes": cutover.outbound_health_writes,
        "outbox_pending": cutover.outbox_pending,
        "blocked_legacy_outbox_ops": cutover.blocked_legacy_outbox_ops,
        "preserved_mirror_components": cutover.preserved_mirror_components,
        "relay": relay,
    }))
}

#[derive(Deserialize)]
struct PairInitReq {
    #[serde(default = "default_device_hint")]
    device_name_hint: String,
}

fn default_device_hint() -> String {
    "New Mobile Device".to_string()
}

pub(crate) async fn retired_pairing() -> Response {
    manual_pairing_retired()
}

pub(crate) fn manual_pairing_retired() -> Response {
    json_err(
        StatusCode::GONE,
        "manual_pairing_retired",
        "Sign in with the same Google account on your phone and Mac to link automatically.",
    )
}

// Keep the same lock through issuance or completion so a concurrent Google
// handoff cannot commit between the link check and the device/session write.
fn manual_pairing_db(state: &AppState) -> Result<std::sync::MutexGuard<'_, Database>, Response> {
    let db = state.db.lock().map_err(|_| {
        json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed")
    })?;
    let link = state.account.load_link_state_with_db(&db).map_err(|_| {
        json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "link_state_unavailable",
            "Cannot verify account link",
        )
    })?;
    if link.phase != AccountLinkPhase::Unlinked || link.linked.is_some() {
        return Err(manual_pairing_retired());
    }
    Ok(db)
}

async fn pair_init(
    State(state): State<AppState>,
    Json(req): Json<PairInitReq>,
) -> impl IntoResponse {
    let db = match manual_pairing_db(&state) {
        Ok(db) => db,
        Err(response) => return response,
    };
    let code = generate_pairing_code();
    let code_hash = sha256_hex(normalize_pairing_code(&code).as_bytes());
    let now = Utc::now();
    let expires_at = (now + Duration::minutes(5)).to_rfc3339();
    let vault_pub = state.e2ee.public_hex();

    if let Err(e) = db.conn().execute(
        "INSERT INTO pairing_sessions (code_hash, device_name_hint, vault_public_key_hex, expires_at, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![code_hash, req.device_name_hint, vault_pub, expires_at, now.to_rfc3339()],
    ) {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string());
    }

    Json(serde_json::json!({
        "code": code,
        "expires_at": expires_at,
        "expires_in_sec": 300,
        "vault_pubkey_x25519": vault_pub,
    }))
    .into_response()
}

#[derive(Deserialize)]
struct PairCompleteReq {
    code: String,
    device_id: String,
    ecosystem: Ecosystem,
    display_name: String,
    watch_name: Option<String>,
    device_pubkey_x25519: String,
}

async fn pair_complete(
    State(state): State<AppState>,
    Json(req): Json<PairCompleteReq>,
) -> impl IntoResponse {
    let db = match manual_pairing_db(&state) {
        Ok(db) => db,
        Err(response) => return response,
    };
    let norm = normalize_pairing_code(&req.code);
    if norm.len() != 8 {
        return json_err(StatusCode::BAD_REQUEST, "invalid_code", "Pairing code must be 8 characters");
    }
    let code_hash = sha256_hex(norm.as_bytes());
    let now = Utc::now();

    let session: Option<(String, Option<String>)> = db
        .conn()
        .query_row(
            "SELECT expires_at, consumed_at FROM pairing_sessions WHERE code_hash = ?1",
            [&code_hash],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .unwrap_or(None);

    let Some((expires_at, consumed_at)) = session else {
        return json_err(StatusCode::NOT_FOUND, "code_mismatch", "Pairing code does not match Mac mini");
    };
    if consumed_at.is_some() {
        return json_err(StatusCode::CONFLICT, "code_consumed", "Pairing code already used");
    }
    if chrono::DateTime::parse_from_rfc3339(&expires_at)
        .map(|dt| dt < now)
        .unwrap_or(true)
    {
        return json_err(StatusCode::GONE, "code_expired", "Pairing code expired");
    }

    // Refuse to overwrite an already-active (non-revoked) device identity.
    let existing_active: bool = db
        .conn()
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM devices WHERE id = ?1 AND revoked_at IS NULL)",
            [&req.device_id],
            |r| r.get(0),
        )
        .unwrap_or(false);
    if existing_active {
        return json_err(
            StatusCode::CONFLICT,
            "device_already_enrolled",
            "Device ID is already active; revoke it in PulseBridge Vault before re-enrolling",
        );
    }

    let raw_token = generate_token_hex();
    let token_hash = sha256_hex(raw_token.as_bytes());
    let now_iso = now.to_rfc3339();

    let tx = match db.conn().unchecked_transaction() {
        Ok(tx) => tx,
        Err(e) => return json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()),
    };
    if let Err(e) = tx.execute(
        "UPDATE pairing_sessions SET consumed_at = ?1 WHERE code_hash = ?2",
        params![now_iso, code_hash],
    ) {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string());
    }
    if let Err(e) = tx.execute(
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
            req.device_id,
            req.ecosystem.as_str(),
            req.display_name,
            req.watch_name,
            token_hash,
            req.device_pubkey_x25519,
            now_iso
        ],
    ) {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string());
    }
    if let Err(e) = pulsebridge_core::canonical_v1::commit_devices(tx) {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string());
    }
    let _ = db.append_audit(
        "ok",
        "pairing",
        &format!("Paired {} ({}) via X25519 key exchange", req.display_name, req.ecosystem.as_str()),
    );
    state.emit_event(
        "device_paired",
        serde_json::json!({ "device_id": req.device_id, "ecosystem": req.ecosystem }),
    );

    Json(serde_json::json!({
        "device_id": req.device_id,
        "device_token": raw_token,
        "vault_pubkey_x25519": state.e2ee.public_hex(),
    }))
    .into_response()
}

async fn list_devices(State(state): State<AppState>) -> impl IntoResponse {
    let linked_device_ids: std::collections::BTreeSet<String> = state
        .account
        .load_linked_devices()
        .map(|m| m.into_keys().collect())
        .unwrap_or_default();

    let Ok(db) = state.status_db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    let mut stmt = match db.conn().prepare(
        "SELECT id, ecosystem, device_tier, display_name, watch_name, e2ee_public_key_hex, revoked_at, last_ack_at, created_at
         FROM devices ORDER BY ecosystem DESC, id ASC",
    ) {
        Ok(s) => s,
        Err(e) => return json_err(StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()),
    };
    let devices: Vec<serde_json::Value> = stmt
        .query_map([], |r| {
            let id: String = r.get(0)?;
            let revoked: Option<String> = r.get(6)?;
            let pubkey: Option<String> = r.get(5)?;
            let account_linked = linked_device_ids.contains(&id);
            Ok(serde_json::json!({
                "id": id,
                "ecosystem": r.get::<_, String>(1)?,
                "device_tier": r.get::<_, String>(2)?,
                "display_name": r.get::<_, String>(3)?,
                "watch_name": r.get::<_, Option<String>>(4)?,
                "key_verified": pubkey.is_some() && revoked.is_none(),
                "revoked": revoked.is_some(),
                "revoked_at": revoked,
                "last_ack_at": r.get::<_, Option<String>>(7)?,
                "account_linked": account_linked,
                "linked_at": r.get::<_, String>(8)?,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    let active_keys = devices
        .iter()
        .filter(|d| d["key_verified"].as_bool() == Some(true))
        .count();

    Json(serde_json::json!({
        "devices": devices,
        "verified_keys_count": active_keys,
        "vault_pubkey_x25519": state.e2ee.public_hex(),
    }))
    .into_response()
}

async fn revoke_device(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> impl IntoResponse {
    match state
        .account
        .revoke_device_with_account_sync(&id, "owner_revoked", "mac_vault")
        .await
    {
        Ok(outcome) => {
            state.emit_event("device_revoked", serde_json::json!({ "device_id": outcome.device_id }));
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "event": "device_revoked", "device_id": outcome.device_id }),
            );
            Json(outcome).into_response()
        }
        Err(err) => map_account_error(err),
    }
}

async fn sync_push(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if state.is_paused() {
        return json_err(StatusCode::SERVICE_UNAVAILABLE, "vault_paused", "Vault sync is paused");
    }
    let dev = match authenticate_device(&state, &headers) {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    let (req, was_e2ee): (PushBatchRequest, bool) = match decode_maybe_e2ee(
        &state,
        &dev,
        &headers,
        "POST",
        "/api/v1/sync/push",
        &body,
    ) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    let before = db.conn().total_changes();
    match SyncEngine::push_batch(&mut db, &dev.device_id, dev.ecosystem, &req) {
        Ok(resp) => {
            if db.conn().total_changes() != before {
                let _ = db.append_audit(
                    "ok",
                    "sync",
                    &format!(
                        "{} pushed {} samples, {} workouts, {} deletions",
                        dev.device_id, resp.accepted_samples, resp.accepted_workouts, resp.processed_deletions
                    ),
                );
                state.emit_event("sync_completed", serde_json::json!({ "device_id": dev.device_id }));
            }
            encode_maybe_e2ee(
                &state,
                &dev,
                was_e2ee || is_relayed_request(&headers),
                "POST",
                "/api/v1/sync/push",
                &resp,
            )
        }
        Err(e) => json_err(StatusCode::BAD_REQUEST, "push_failed", e.to_string()),
    }
}

#[derive(Deserialize)]
struct PullQuery {
    #[serde(default)]
    after_seq: i64,
    #[serde(default = "default_max_items")]
    max_items: usize,
    #[serde(default = "default_max_bytes")]
    max_bytes: usize,
}

fn default_max_items() -> usize {
    100
}
fn default_max_bytes() -> usize {
    2 * 1024 * 1024
}

async fn sync_pull(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<PullQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(StatusCode::SERVICE_UNAVAILABLE, "vault_paused", "Vault sync is paused");
    }
    let dev = match authenticate_read_device(&state, &headers) {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    let want_e2ee = is_relayed_request(&headers)
        || headers
            .get("x-pulsebridge-e2ee")
            .and_then(|v| v.to_str().ok())
            .is_some_and(|s| s == "1" || s.eq_ignore_ascii_case("true"));

    let Ok(db) = state.status_db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    match SyncEngine::pull_outbox(&db, dev.ecosystem, q.after_seq, q.max_items, q.max_bytes) {
        Ok(resp) => encode_maybe_e2ee(&state, &dev, want_e2ee, "GET", "/api/v1/sync/pull", &resp),
        Err(e) => json_err(StatusCode::INTERNAL_SERVER_ERROR, "pull_failed", e.to_string()),
    }
}

async fn sync_ack(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let dev = match authenticate_device(&state, &headers) {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    let (req, was_e2ee): (AckRequest, bool) = match decode_maybe_e2ee(
        &state,
        &dev,
        &headers,
        "POST",
        "/api/v1/sync/ack",
        &body,
    ) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    match SyncEngine::ack_outbox(&mut db, &dev.device_id, dev.ecosystem, &req) {
        Ok(resp) => encode_maybe_e2ee(
            &state,
            &dev,
            was_e2ee || is_relayed_request(&headers),
            "POST",
            "/api/v1/sync/ack",
            &resp,
        ),
        Err(e) => json_err(StatusCode::BAD_REQUEST, "ack_failed", e.to_string()),
    }
}

async fn attach_route(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(origin_id): Path<String>,
    body: Bytes,
) -> Response {
    let dev = match authenticate_device(&state, &headers) {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    let path = format!("/api/v1/workouts/{origin_id}/route");
    let (req, was_e2ee): (RouteAttachRequest, bool) =
        match decode_maybe_e2ee(&state, &dev, &headers, "POST", &path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };

    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    match SyncEngine::attach_route(&mut db, dev.ecosystem, &origin_id, &req) {
        Ok(resp) => {
            let _ = db.append_audit(
                "ok",
                "route",
                &format!("Stage-2 GPS route attached for {origin_id} (rev {}) · parent UUID preserved", resp.route_revision),
            );
            state.emit_event("route_attached", serde_json::json!({ "workout_id": resp.workout_id }));
            encode_maybe_e2ee(
                &state,
                &dev,
                was_e2ee || is_relayed_request(&headers),
                "POST",
                &path,
                &resp,
            )
        }
        Err(e) => {
            let msg = e.to_string();
            let status = if msg.starts_with("workout_deleted") || msg.starts_with("stale_route") {
                StatusCode::CONFLICT
            } else if msg.starts_with("workout_not_found") {
                StatusCode::NOT_FOUND
            } else {
                StatusCode::BAD_REQUEST
            };
            json_err(status, "route_attach_failed", msg)
        }
    }
}

#[derive(Deserialize)]
struct ReportingDayQuery {
    #[serde(default)]
    date: Option<String>,
}

impl ReportingDayQuery {
    fn reporting_date(self) -> String {
        // Older dashboards omit the audit date. Keep their seeded day deterministic.
        self.date.unwrap_or_else(|| "2026-12-30".to_string())
    }
}

const REPORT_OFFSET_MINUTES: i32 = -360;

fn day_utc_window(date_str: &str) -> Option<(NaiveDate, String, String)> {
    // Local CST (UTC-6) day window for the requested YYYY-MM-DD date.
    let day = NaiveDate::parse_from_str(date_str, "%Y-%m-%d").ok()?;
    let start = day.and_hms_opt(0, 0, 0)?
        .checked_sub_signed(Duration::minutes(REPORT_OFFSET_MINUTES.into()))?;
    let end = start.checked_add_signed(Duration::hours(24))?;
    Some((
        day,
        format!("{}Z", start.format("%Y-%m-%dT%H:%M:%S")),
        format!("{}Z", end.format("%Y-%m-%dT%H:%M:%S")),
    ))
}

async fn get_overview(
    State(state): State<AppState>,
    Query(q): Query<ReportingDayQuery>,
) -> impl IntoResponse {
    let req_date = q.reporting_date();
    state.owner_reports.dashboard(Report::Overview(req_date.clone()), move |db| {
        get_overview_report(db, req_date)
    }).await
}

fn get_overview_report(db: &Database, req_date: String) -> Result<serde_json::Value, ReportError> {
    let (date, day_start, day_end) = day_utc_window(&req_date)
        .unwrap_or_else(|| day_utc_window("2026-12-30").expect("valid demo day"));

    // Canonical phone imports update raw samples without materializing the
    // older interval table. Prefer the Trends projection per metric, including
    // measured zeros. Older interval-only stores still need a fallback.
    let activity = pulsebridge_core::canonical_triage::overview_activity(db, date, REPORT_OFFSET_MINUTES)
        .map_err(|_| ReportError(
            StatusCode::INTERNAL_SERVER_ERROR, "report_failed", "Activity unavailable".into(),
        ))?;
    let (total_steps, apple_steps, fitbit_steps) = if let Some(steps) = activity.steps {
        (steps, activity.apple_steps, activity.android_steps)
    } else {
        db.conn().query_row(
            "SELECT COALESCE(SUM(int_value), 0),
                    COALESCE(SUM(int_value) FILTER (WHERE winning_ecosystem = 'ios'), 0),
                    COALESCE(SUM(int_value) FILTER (WHERE winning_ecosystem = 'android'), 0)
             FROM canonical_intervals WHERE metric_type = 'steps'
               AND julianday(start_time) >= julianday(?1) AND julianday(start_time) < julianday(?2)",
            params![&day_start, &day_end],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        ).unwrap_or_default()
    };

    // Query exact canonical distance metric names using parsed temporal comparison (julianday) so
    // equivalent RFC3339 timestamps (`Z`, `+00:00`, `-06:00`) always compare accurately!
    let interval_dist_m: f64 = db
        .conn()
        .query_row(
            "SELECT COALESCE(SUM(real_value), 0.0) FROM canonical_intervals
             WHERE metric_type IN ('distance_walk_run_m', 'distance_cycling_m', 'distance_swimming_m')
               AND julianday(start_time) >= julianday(?1) AND julianday(start_time) < julianday(?2)",
            params![&day_start, &day_end],
            |r| r.get(0),
        )
        .unwrap_or(0.0);
    let workout_dist_m: f64 = db
        .conn()
        .query_row(
            "SELECT COALESCE(SUM(w.reported_distance_m), 0.0) FROM raw_workouts w
             WHERE w.is_deleted = 0
               AND julianday(w.start_time) >= julianday(?1) AND julianday(w.start_time) < julianday(?2)
               AND NOT EXISTS (
                 SELECT 1 FROM workout_pairs p
                 WHERE p.android_workout_id = w.id AND p.match_status IN ('auto_matched', 'manual_paired')
               )",
            params![&day_start, &day_end],
            |r| r.get(0),
        )
        .unwrap_or(0.0);
    let distance_km = activity.distance_meters.map(|m| m / 1000.0).unwrap_or_else(|| {
        let meters = if interval_dist_m > 0.0 { interval_dist_m } else { workout_dist_m };
        (meters / 10.0).round() / 100.0
    });

    let active_kcal_workouts: f64 = db
        .conn()
        .query_row(
            "SELECT COALESCE(SUM(active_calories_kcal), 0.0) FROM raw_workouts
             WHERE is_deleted = 0
               AND julianday(start_time) >= julianday(?1) AND julianday(start_time) < julianday(?2)
               AND active_calories_kcal IS NOT NULL",
            params![&day_start, &day_end],
            |r| r.get(0),
        )
        .unwrap_or(0.0);
    let active_kcal_passive: f64 = db
        .conn()
        .query_row(
            "SELECT COALESCE(SUM(real_value), 0.0) FROM canonical_intervals
             WHERE metric_type = 'active_calories_kcal'
               AND julianday(start_time) >= julianday(?1) AND julianday(start_time) < julianday(?2)",
            params![&day_start, &day_end],
            |r| r.get(0),
        )
        .unwrap_or(0.0);
    let android_missing_active_kcal: bool = db
        .conn()
        .query_row(
            "SELECT EXISTS(
               SELECT 1 FROM raw_workouts
               WHERE is_deleted = 0 AND ecosystem = 'android' AND active_calories_kcal IS NULL
                 AND julianday(start_time) >= julianday(?1) AND julianday(start_time) < julianday(?2)
             )",
            params![&day_start, &day_end],
            |r| r.get(0),
        )
        .unwrap_or(false);

    let pending_gps: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM raw_workouts WHERE is_deleted = 0 AND route_status = 'pending_foreground_consent'",
            [],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let needs_review: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM workout_pairs WHERE match_status = 'needs_review'",
            [],
            |r| r.get(0),
        )
        .unwrap_or(0);
    let active_pairs: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM workout_pairs WHERE match_status IN ('auto_matched', 'manual_paired')",
            [],
            |r| r.get(0),
        )
        .unwrap_or(0);

    let mut wstmt = db
        .conn()
        .prepare(
            "SELECT w.id, w.ecosystem, w.origin_record_id, w.device_id, w.canonical_subtype, w.title,
                    w.start_time, w.end_time, w.active_duration_sec, w.reported_distance_m,
                    w.active_calories_kcal, w.total_calories_kcal, w.avg_hr_bpm, w.max_hr_bpm, w.route_status,
                    (SELECT match_status FROM workout_pairs p WHERE p.ios_workout_id = w.id OR p.android_workout_id = w.id LIMIT 1) AS pair_status,
                    (SELECT id FROM workout_pairs p WHERE p.ios_workout_id = w.id OR p.android_workout_id = w.id LIMIT 1) AS pair_id,
                    w.source_display_name, w.resolved_calories_kcal, w.calories_kind, w.calories_label, w.hr_zones_json
             FROM raw_workouts w
             WHERE w.is_deleted = 0
               AND julianday(w.start_time) >= julianday(?1) AND julianday(w.start_time) < julianday(?2)
             ORDER BY w.start_time DESC",
        )
        .unwrap();
    let workouts: Vec<serde_json::Value> = wstmt
        .query_map(params![&day_start, &day_end], |r| {
            let hr_zones_val: serde_json::Value = r
                .get::<_, Option<String>>(21)?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or(serde_json::Value::Null);
            Ok(serde_json::json!({
                "id": r.get::<_, String>(0)?,
                "ecosystem": r.get::<_, String>(1)?,
                "origin_record_id": r.get::<_, String>(2)?,
                "device_id": r.get::<_, String>(3)?,
                "canonical_subtype": r.get::<_, String>(4)?,
                "title": r.get::<_, String>(5)?,
                "start_time": r.get::<_, String>(6)?,
                "end_time": r.get::<_, String>(7)?,
                "active_duration_sec": r.get::<_, i64>(8)?,
                "reported_distance_m": r.get::<_, Option<f64>>(9)?,
                "active_calories_kcal": r.get::<_, Option<f64>>(10)?,
                "total_calories_kcal": r.get::<_, Option<f64>>(11)?,
                "avg_hr_bpm": r.get::<_, Option<f64>>(12)?,
                "max_hr_bpm": r.get::<_, Option<f64>>(13)?,
                "route_status": r.get::<_, String>(14)?,
                "pair_status": r.get::<_, Option<String>>(15)?,
                "pair_id": r.get::<_, Option<String>>(16)?,
                "source_display_name": r.get::<_, Option<String>>(17)?,
                "resolved_calories_kcal": r.get::<_, Option<f64>>(18)?,
                "calories_kind": r.get::<_, Option<String>>(19)?,
                "calories_label": r.get::<_, Option<String>>(20)?,
                "hr_zones": hr_zones_val,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    let (policy_version, primary_watch_id): (i64, String) = db
        .conn()
        .query_row(
            "SELECT version, primary_watch_id FROM policy_versions ORDER BY version DESC LIMIT 1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .unwrap_or((2, "apple_watch_ultra_3".to_string()));

    let day_start_ms = DateTime::parse_from_rfc3339(&day_start)
        .map(|dt| dt.timestamp_millis())
        .unwrap_or(0);
    let day_end_ms = DateTime::parse_from_rfc3339(&day_end)
        .map(|dt| dt.timestamp_millis())
        .unwrap_or(i64::MAX);
    let canonical_revision = get_canonical_revision(db).unwrap_or(0);
    let canonical_workouts: Vec<_> = get_canonical_workouts(db)
        .unwrap_or_default()
        .into_iter()
        .filter(|cw| cw.start_ms >= day_start_ms && cw.start_ms < day_end_ms)
        .collect();
    let canonical_daily_totals =
        get_canonical_daily_totals(db, day_start_ms, day_end_ms).unwrap_or_default();
    let canonical_triage_unresolved = get_canonical_triage_items(db)
        .unwrap_or_default()
        .into_iter()
        .filter(|item| item.status == TriageStatus::Unresolved)
        .count();

    Ok(serde_json::json!({
        "date": req_date,
        "unified": {
            "steps": total_steps,
            "apple_steps": apple_steps,
            "fitbit_steps": fitbit_steps,
            "distance_km": distance_km,
            "active_kcal": activity.active_energy_kcal.unwrap_or(active_kcal_workouts + active_kcal_passive).round() as i64,
            "active_kcal_partial_coverage": android_missing_active_kcal,
            "active_kcal_note": if android_missing_active_kcal {
                "Active energy reflects Apple Watch intervals only · Fitbit active energy unavailable from Google Health"
            } else {
                "Full active energy coverage across recorded workouts"
            }
        },
        "policy": {
            "version": policy_version,
            "primary_watch_id": primary_watch_id
        },
        "counts": {
            "pending_gps": pending_gps,
            "needs_review": needs_review,
            "active_pairs": active_pairs,
            "canonical_workouts": canonical_workouts.len(),
            "canonical_triage_unresolved": canonical_triage_unresolved
        },
        "canonical_revision": canonical_revision,
        "canonical_daily_totals": canonical_daily_totals,
        "canonical_workouts": canonical_workouts,
        "workouts": workouts,
    }))
}

async fn get_triage(State(state): State<AppState>) -> impl IntoResponse {
    state.owner_reports.dashboard(Report::Triage, get_triage_report).await
}

fn get_triage_report(db: &Database) -> Result<serde_json::Value, ReportError> {
    let mut stmt = db
        .conn()
        .prepare(
            "SELECT id, ios_workout_id, android_workout_id, match_status,
                    overlap_a_ratio, overlap_b_ratio, reason,
                    ios_title, ios_start_time, ios_dur,
                    and_title, and_start_time, and_dur
             FROM (
               SELECT p.id, p.ios_workout_id, p.android_workout_id, p.match_status,
                      p.overlap_a_ratio, p.overlap_b_ratio, p.reason,
                      wi.title AS ios_title, wi.start_time AS ios_start_time, wi.active_duration_sec AS ios_dur,
                      wa.title AS and_title, wa.start_time AS and_start_time, wa.active_duration_sec AS and_dur,
                      CASE p.match_status WHEN 'needs_review' THEN 0 ELSE 2 END AS sort_rank
               FROM workout_pairs p
               JOIN raw_workouts wi ON wi.id = p.ios_workout_id
               JOIN raw_workouts wa ON wa.id = p.android_workout_id
               UNION ALL
               SELECT 'sep_' || r.ios_workout_id || '_' || r.android_workout_id AS id,
                      r.ios_workout_id, r.android_workout_id, 'rejected_separate' AS match_status,
                      0.27 AS overlap_a_ratio, 1.0 AS overlap_b_ratio, r.reason,
                      wi.title AS ios_title, wi.start_time AS ios_start_time, wi.active_duration_sec AS ios_dur,
                      wa.title AS and_title, wa.start_time AS and_start_time, wa.active_duration_sec AS and_dur,
                      1 AS sort_rank
               FROM manual_unpair_rules r
               JOIN raw_workouts wi ON wi.id = r.ios_workout_id
               JOIN raw_workouts wa ON wa.id = r.android_workout_id
               WHERE NOT EXISTS (
                 SELECT 1 FROM workout_pairs p2
                 WHERE p2.ios_workout_id = r.ios_workout_id AND p2.android_workout_id = r.android_workout_id
               )
             )
             ORDER BY sort_rank ASC, and_start_time DESC",
        )
        .unwrap();
    let pairs: Vec<serde_json::Value> = stmt
        .query_map([], |r| {
            Ok(serde_json::json!({
                "pair_id": r.get::<_, String>(0)?,
                "ios_workout_id": r.get::<_, String>(1)?,
                "android_workout_id": r.get::<_, String>(2)?,
                "match_status": r.get::<_, String>(3)?,
                "overlap_ios_ratio": r.get::<_, f64>(4)?,
                "overlap_android_ratio": r.get::<_, f64>(5)?,
                "reason": r.get::<_, String>(6)?,
                "ios_title": r.get::<_, String>(7)?,
                "ios_start_time": r.get::<_, String>(8)?,
                "ios_duration_sec": r.get::<_, i64>(9)?,
                "android_title": r.get::<_, String>(10)?,
                "android_start_time": r.get::<_, String>(11)?,
                "android_duration_sec": r.get::<_, i64>(12)?,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    let needs_review = pairs
        .iter()
        .filter(|p| p["match_status"].as_str() == Some("needs_review"))
        .count();

    let canonical_revision = get_canonical_revision(db).unwrap_or(0);
    let canonical_triage_items = get_canonical_triage_items(db).unwrap_or_default();
    let canonical_unresolved_count = canonical_triage_items
        .iter()
        .filter(|item| item.status == TriageStatus::Unresolved)
        .count();

    Ok(serde_json::json!({
        "needs_review_count": needs_review,
        "pairs": pairs,
        "canonical_revision": canonical_revision,
        "canonical_unresolved_count": canonical_unresolved_count,
        "canonical_triage_items": canonical_triage_items
    }))
}

#[derive(Deserialize)]
struct TriageDecisionReq {
    ios_workout_id: String,
    android_workout_id: String,
    decision: String, // "keep_separate" | "pair" | "undo"
    #[serde(default)]
    base_revision: Option<i64>,
    #[serde(default)]
    mutation_id: Option<String>,
    #[serde(default)]
    device_id: Option<String>,
}

async fn post_triage_decision(
    State(state): State<AppState>,
    Json(req): Json<TriageDecisionReq>,
) -> impl IntoResponse {
    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    let actor = req.device_id.as_deref().unwrap_or("vault_owner");
    let result = match apply_triage_decision_with_revision(
        &mut db,
        &req.ios_workout_id,
        &req.android_workout_id,
        &req.decision,
        req.base_revision,
        req.mutation_id.as_deref(),
        actor,
    ) {
        Ok(r) => r,
        Err(e) => return json_err(StatusCode::BAD_REQUEST, "triage_failed", e.to_string()),
    };

    if !result.applied {
        let _ = db.append_audit(
            "warn",
            "triage",
            &format!(
                "Concurrent triage decision '{}' conflicted with accepted '{}' at rev {}",
                req.decision, result.accepted_decision, result.vault_revision
            ),
        );
        state.emit_event(
            "sync_conflict_created",
            serde_json::json!({
                "entity_type": "triage_decision",
                "vault_revision": result.vault_revision,
            }),
        );
        return (
            StatusCode::CONFLICT,
            Json(serde_json::json!({
                "ok": false,
                "applied": false,
                "code": "triage_conflict",
                "decision": result.accepted_decision,
                "vault_revision": result.vault_revision,
                "conflict": result.conflict,
            })),
        )
            .into_response();
    }

    if let Err(e) = apply_reconcile_triage_if_workouts_exist(
        &mut db,
        &req.ios_workout_id,
        &req.android_workout_id,
        &req.decision,
    ) {
        return json_err(StatusCode::BAD_REQUEST, "triage_failed", e.to_string());
    }
    let _ = db.append_audit(
        "info",
        "triage",
        &format!(
            "Triage decision '{}' applied at rev {}",
            req.decision, result.vault_revision
        ),
    );
    state.emit_event(
        "triage_updated",
        serde_json::json!({
            "decision": req.decision,
            "vault_revision": result.vault_revision,
        }),
    );
    Json(serde_json::json!({
        "ok": true,
        "applied": true,
        "decision": req.decision,
        "vault_revision": result.vault_revision,
        "conflict": serde_json::Value::Null,
    }))
    .into_response()
}

async fn list_comparisons(State(state): State<AppState>) -> impl IntoResponse {
    state.owner_reports.dashboard(Report::Comparisons, list_comparisons_report).await
}

fn list_comparisons_report(db: &Database) -> Result<serde_json::Value, ReportError> {
    let mut stmt = db
        .conn()
        .prepare(
            "SELECT p.id, p.ios_workout_id, p.android_workout_id, p.match_status,
                    wi.title, wi.start_time, wi.active_duration_sec,
                    wi.reported_distance_m, wi.gps_distance_m, wi.avg_hr_bpm, wi.max_hr_bpm, wi.active_calories_kcal,
                    wa.reported_distance_m, wa.gps_distance_m, wa.avg_hr_bpm, wa.max_hr_bpm, wa.active_calories_kcal, wa.total_calories_kcal
             FROM workout_pairs p
             JOIN raw_workouts wi ON wi.id = p.ios_workout_id
             JOIN raw_workouts wa ON wa.id = p.android_workout_id
             WHERE p.match_status IN ('auto_matched', 'manual_paired')
             ORDER BY wi.start_time DESC",
        )
        .unwrap();
    let items: Vec<serde_json::Value> = stmt
        .query_map([], |r| {
            Ok(serde_json::json!({
                "pair_id": r.get::<_, String>(0)?,
                "ios_workout_id": r.get::<_, String>(1)?,
                "android_workout_id": r.get::<_, String>(2)?,
                "match_status": r.get::<_, String>(3)?,
                "title": r.get::<_, String>(4)?,
                "start_time": r.get::<_, String>(5)?,
                "duration_sec": r.get::<_, i64>(6)?,
                "apple": {
                    "reported_distance_m": r.get::<_, Option<f64>>(7)?,
                    "gps_distance_m": r.get::<_, Option<f64>>(8)?,
                    "avg_hr_bpm": r.get::<_, Option<f64>>(9)?,
                    "max_hr_bpm": r.get::<_, Option<f64>>(10)?,
                    "active_calories_kcal": r.get::<_, Option<f64>>(11)?,
                    "total_calories_kcal": serde_json::Value::Null
                },
                "fitbit": {
                    "reported_distance_m": r.get::<_, Option<f64>>(12)?,
                    "gps_distance_m": r.get::<_, Option<f64>>(13)?,
                    "avg_hr_bpm": r.get::<_, Option<f64>>(14)?,
                    "max_hr_bpm": r.get::<_, Option<f64>>(15)?,
                    "active_calories_kcal": r.get::<_, Option<f64>>(16)?,
                    "total_calories_kcal": r.get::<_, Option<f64>>(17)?
                }
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    Ok(serde_json::json!({ "comparisons": items }))
}

struct ComparisonRow {
    ios_workout_id: String,
    android_workout_id: String,
    title: String,
    start_time: String,
    active_duration_sec: i64,
    ios_hr_json: String,
    ios_gps_json: String,
    android_hr_json: String,
    android_gps_json: String,
}

async fn get_comparison_detail(
    State(state): State<AppState>,
    Path(pair_id): Path<String>,
) -> impl IntoResponse {
    state.owner_reports.dashboard(Report::Comparison(pair_id.clone()), move |db| {
        get_comparison_detail_report(db, pair_id)
    }).await
}

fn get_comparison_detail_report(db: &Database, pair_id: String) -> Result<serde_json::Value, ReportError> {
    let row: Option<ComparisonRow> = db
        .conn()
        .query_row(
            "SELECT p.ios_workout_id, p.android_workout_id, wi.title, wi.start_time, wi.active_duration_sec,
                    si.hr_samples_json, si.gps_points_json, sa.hr_samples_json, sa.gps_points_json
             FROM workout_pairs p
             JOIN raw_workouts wi ON wi.id = p.ios_workout_id
             JOIN workout_streams si ON si.workout_id = wi.id
             JOIN raw_workouts wa ON wa.id = p.android_workout_id
             JOIN workout_streams sa ON sa.workout_id = wa.id
             WHERE p.id = ?1",
            [&pair_id],
            |r| {
                Ok(ComparisonRow {
                    ios_workout_id: r.get(0)?,
                    android_workout_id: r.get(1)?,
                    title: r.get(2)?,
                    start_time: r.get(3)?,
                    active_duration_sec: r.get(4)?,
                    ios_hr_json: r.get(5)?,
                    ios_gps_json: r.get(6)?,
                    android_hr_json: r.get(7)?,
                    android_gps_json: r.get(8)?,
                })
            },
        )
        .optional()
        .unwrap_or(None);

    let Some(ComparisonRow {
        ios_workout_id: ios_id,
        android_workout_id: and_id,
        title,
        start_time,
        active_duration_sec: dur_sec,
        ios_hr_json: a_hr_s,
        ios_gps_json: a_gps_s,
        android_hr_json: f_hr_s,
        android_gps_json: f_gps_s,
    }) = row
    else {
        return Err(ReportError(StatusCode::NOT_FOUND, "not_found", "Comparison pair not found".into()));
    };

    let a_hr_pts: Vec<HrSamplePoint> = serde_json::from_str(&a_hr_s).unwrap_or_default();
    let f_hr_pts: Vec<HrSamplePoint> = serde_json::from_str(&f_hr_s).unwrap_or_default();
    let a_gps_pts: Vec<GpsPoint> = serde_json::from_str(&a_gps_s).unwrap_or_default();
    let f_gps_pts: Vec<GpsPoint> = serde_json::from_str(&f_gps_s).unwrap_or_default();

    // Never fabricate missing HR streams with demo fixtures — compute strictly from stored samples.
    let n = dur_sec.max(1) as usize;
    let mut a_grid = vec![None; n];
    let mut f_grid = vec![None; n];
    for p in &a_hr_pts {
        if p.offset_sec >= 0 && (p.offset_sec as usize) < n {
            a_grid[p.offset_sec as usize] = Some(p.bpm);
        }
    }
    for p in &f_hr_pts {
        if p.offset_sec >= 0 && (p.offset_sec as usize) < n {
            f_grid[p.offset_sec as usize] = Some(p.bpm);
        }
    }
    let exclusions: Vec<serde_json::Value> = Vec::new();

    let hr_stats = compute_hr_agreement(&a_grid, &f_grid);
    let gps_stats = compute_gps_comparison(&a_gps_pts, &f_gps_pts, 2.5, 25.0);

    // Derive genuine segment splits directly from stored 1 Hz HR & GPS tracks (H8).
    let num_splits = if a_gps_pts.len() >= 8 { 8usize } else { (n / 300).clamp(1, 8) };
    let seg_len = (n / num_splits).max(1);
    let mut splits = Vec::with_capacity(num_splits);
    for idx in 0..num_splits {
        let s0 = idx * seg_len;
        let s1 = if idx + 1 == num_splits { n } else { ((idx + 1) * seg_len).min(n) };
        let a_vals: Vec<f64> = a_grid[s0..s1].iter().filter_map(|v| *v).collect();
        let f_vals: Vec<f64> = f_grid[s0..s1].iter().filter_map(|v| *v).collect();
        let hr_a = (!a_vals.is_empty()).then(|| (a_vals.iter().sum::<f64>() / a_vals.len() as f64).round() as i64);
        let hr_f = (!f_vals.is_empty()).then(|| (f_vals.iter().sum::<f64>() / f_vals.len() as f64).round() as i64);
        let pt_idx = if !a_gps_pts.is_empty() {
            ((idx * a_gps_pts.len()) / num_splits).min(a_gps_pts.len() - 1)
        } else {
            0
        };
        let a_pt = a_gps_pts.get(pt_idx);
        let f_pt = f_gps_pts.get(pt_idx);
        let drift_m = match (a_pt, f_pt) {
            (Some(ap), Some(fp)) => {
                let dlat = (ap.lat - fp.lat) * 111_320.0;
                let dlon = (ap.lon - fp.lon) * 111_320.0 * ap.lat.to_radians().cos();
                ((dlat * dlat + dlon * dlon).sqrt() * 10.0).round() / 10.0
            }
            _ => 0.0,
        };
        splits.push(serde_json::json!({
            "segment": idx + 1,
            "start_sec": s0,
            "end_sec": s1,
            "apple_hr_bpm": hr_a,
            "fitbit_hr_bpm": hr_f,
            "drift_m": drift_m,
            "lat": a_pt.map(|p| p.lat),
            "lon": a_pt.map(|p| p.lon),
        }));
    }

    // Downsample 1 Hz grid to ~250 points for crisp UI chart rendering while keeping exact 1 Hz ramp slice.
    let stride = (a_grid.len() / 240).max(1);
    let trace: Vec<serde_json::Value> = (0..a_grid.len())
        .step_by(stride)
        .map(|t| {
            serde_json::json!({
                "t": t,
                "apple_bpm": a_grid[t].map(|v| (v * 10.0).round() / 10.0),
                "fitbit_bpm": f_grid[t].map(|v| (v * 10.0).round() / 10.0),
            })
        })
        .collect();

    let ramp_start = 1265.min(a_grid.len());
    let ramp_end = 1306.min(a_grid.len());
    let ramp_1hz: Vec<serde_json::Value> = (ramp_start..ramp_end)
        .map(|t| {
            serde_json::json!({
                "t": t,
                "apple_bpm": a_grid[t].map(|v| (v * 10.0).round() / 10.0),
                "fitbit_bpm": f_grid[t].map(|v| (v * 10.0).round() / 10.0),
            })
        })
        .collect();

    Ok(serde_json::json!({
        "pair_id": pair_id,
        "ios_workout_id": ios_id,
        "android_workout_id": and_id,
        "title": title,
        "start_time": start_time,
        "duration_sec": dur_sec,
        "hr_stats": hr_stats,
        "gps_stats": gps_stats,
        "exclusions": exclusions,
        "hr_trace": trace,
        "ramp_1hz": ramp_1hz,
        "splits": splits,
        "apple_gps": a_gps_pts,
        "fitbit_gps": f_gps_pts,
    }))
}

async fn unpair_comparison(
    State(state): State<AppState>,
    Path(pair_id): Path<String>,
) -> impl IntoResponse {
    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    if let Err(e) = SyncEngine::unpair_workout(&mut db, &pair_id, "Unpaired in Comparison Studio") {
        return json_err(StatusCode::NOT_FOUND, "unpair_failed", e.to_string());
    }
    let _ = db.append_audit(
        "info",
        "pairing",
        &format!("Unpaired {pair_id} · cross-sync queued (reversible via Undo)"),
    );
    state.emit_event("pair_updated", serde_json::json!({ "pair_id": pair_id, "unpaired": true }));
    Json(serde_json::json!({ "ok": true, "unpaired": true })).into_response()
}

#[derive(Deserialize)]
struct RestorePairReq {
    ios_workout_id: String,
    android_workout_id: String,
}

async fn restore_comparison_pair(
    State(state): State<AppState>,
    Json(req): Json<RestorePairReq>,
) -> impl IntoResponse {
    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    match SyncEngine::manual_pair(&mut db, &req.ios_workout_id, &req.android_workout_id) {
        Ok(pair_id) => {
            state.emit_event("pair_updated", serde_json::json!({ "pair_id": pair_id, "unpaired": false }));
            Json(serde_json::json!({ "ok": true, "pair_id": pair_id })).into_response()
        }
        Err(e) => json_err(StatusCode::BAD_REQUEST, "restore_failed", e.to_string()),
    }
}

async fn get_audit(
    State(state): State<AppState>,
    Query(q): Query<ReportingDayQuery>,
) -> impl IntoResponse {
    let date = q.reporting_date();
    let Some((_, day_start, day_end)) = day_utc_window(&date) else {
        return json_err(
            StatusCode::BAD_REQUEST,
            "invalid_date",
            "Expected YYYY-MM-DD",
        );
    };

    state
        .owner_reports
        .dashboard(Report::Audit(date.clone()), move |db| {
            get_audit_report(db, &date, &day_start, &day_end)
        })
        .await
}

fn get_audit_report(
    db: &Database,
    date: &str,
    day_start: &str,
    day_end: &str,
) -> Result<serde_json::Value, ReportError> {
    let mut stmt = db
        .conn()
        .prepare(
            "SELECT id, metric_type, start_time, end_time, policy_version, winning_ecosystem,
                    winning_device_id, int_value, real_value, is_estimated,
                    coverage_ios, coverage_android, export_ios, export_android
             FROM canonical_intervals ORDER BY start_time ASC",
        )
        .unwrap();
    let intervals: Vec<serde_json::Value> = stmt
        .query_map([], |r| {
            Ok(serde_json::json!({
                "id": r.get::<_, String>(0)?,
                "metric_type": r.get::<_, String>(1)?,
                "start_time": r.get::<_, String>(2)?,
                "end_time": r.get::<_, String>(3)?,
                "policy_version": r.get::<_, i64>(4)?,
                "winning_ecosystem": r.get::<_, String>(5)?,
                "winning_device_id": r.get::<_, String>(6)?,
                "int_value": r.get::<_, Option<i64>>(7)?,
                "real_value": r.get::<_, Option<f64>>(8)?,
                "is_estimated": r.get::<_, i64>(9)? != 0,
                "coverage_ios": r.get::<_, i64>(10)? != 0,
                "coverage_android": r.get::<_, i64>(11)? != 0,
                "export_ios": r.get::<_, String>(12)?,
                "export_android": r.get::<_, String>(13)?,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    // Group by start minute in the dashboard. Never attribute a whole workout or
    // multi-minute step aggregate to a single minute.
    let mut rstmt = db
        .conn()
        .prepare(
            "SELECT start_time, end_time, ecosystem, device_id,
                    COALESCE(int_value, CAST(ROUND(real_value) AS INTEGER))
             FROM raw_activity_samples
             WHERE is_deleted = 0 AND metric_type = 'steps'
               AND julianday(start_time) >= julianday(?1) AND julianday(start_time) < julianday(?2)
               AND julianday(end_time) BETWEEN julianday(start_time) AND julianday(start_time, '+1 minute')
             ORDER BY julianday(start_time) ASC, ecosystem DESC, id",
        )
        .unwrap();
    let raw_dual_minutes: Vec<serde_json::Value> = rstmt
        .query_map(params![day_start, day_end], |r| {
            Ok(serde_json::json!({
                "start_time": r.get::<_, String>(0)?,
                "end_time": r.get::<_, String>(1)?,
                "ecosystem": r.get::<_, String>(2)?,
                "device_id": r.get::<_, String>(3)?,
                "steps": r.get::<_, Option<i64>>(4)?,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    Ok(serde_json::json!({
        "intervals": intervals,
        "date": date,
        "raw_dual_minutes": raw_dual_minutes
    }))
}

async fn get_policy(State(state): State<AppState>) -> impl IntoResponse {
    state.owner_reports.dashboard(Report::Policy, get_policy_report).await
}

fn get_policy_report(db: &Database) -> Result<serde_json::Value, ReportError> {
    let mut stmt = db
        .conn()
        .prepare(
            "SELECT version, primary_watch_id, effective_from, created_at, note
             FROM policy_versions ORDER BY version DESC",
        )
        .unwrap();
    let history: Vec<serde_json::Value> = stmt
        .query_map([], |r| {
            Ok(serde_json::json!({
                "version": r.get::<_, i64>(0)?,
                "primary_watch_id": r.get::<_, String>(1)?,
                "effective_from": r.get::<_, String>(2)?,
                "created_at": r.get::<_, String>(3)?,
                "note": r.get::<_, String>(4)?,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    Ok(serde_json::json!({
        "current": history.first().cloned(),
        "history": history
    }))
}

#[derive(Deserialize)]
struct AppendPolicyReq {
    primary_watch_id: String,
    #[serde(default)]
    effective_from: Option<String>,
    #[serde(default)]
    note: String,
}

async fn post_policy(
    State(state): State<AppState>,
    Json(req): Json<AppendPolicyReq>,
) -> impl IntoResponse {
    let eff = req
        .effective_from
        .unwrap_or_else(|| Utc::now().to_rfc3339());
    let Ok(mut db) = state.db.lock() else {
        return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
    };
    match SyncEngine::append_policy_version(&mut db, &req.primary_watch_id, &eff, &req.note) {
        Ok(version) => {
            let _ = db.append_audit(
                "info",
                "policy",
                &format!("Appended Policy v{version} · primary watch = {}", req.primary_watch_id),
            );
            state.emit_event(
                "policy_updated",
                serde_json::json!({ "version": version, "primary_watch_id": req.primary_watch_id }),
            );
            Json(serde_json::json!({
                "version": version,
                "primary_watch_id": req.primary_watch_id,
                "effective_from": eff,
            }))
            .into_response()
        }
        Err(e) => json_err(StatusCode::BAD_REQUEST, "policy_failed", e.to_string()),
    }
}

#[derive(Deserialize)]
struct PauseReq {
    paused: bool,
}

async fn post_vault_pause(
    State(state): State<AppState>,
    Json(req): Json<PauseReq>,
) -> impl IntoResponse {
    state.set_paused(req.paused);
    if let Ok(db) = state.db.lock() {
        let _ = db.append_audit(
            "info",
            "vault",
            if req.paused {
                "Vault sync paused by user"
            } else {
                "Vault sync resumed"
            },
        );
    }
    Json(serde_json::json!({ "paused": req.paused }))
}

async fn post_export_full(State(state): State<AppState>) -> Response {
    let result = state.owner_reports.snapshot(|db| {
        export_full_vault(db).map_err(|e| {
            ReportError(StatusCode::INTERNAL_SERVER_ERROR, "export_failed", e.to_string())
        })
    }).await;
    match result {
        Ok(exported) => {
            // Release the read snapshot before taking the writer for the audit.
            let Ok(db) = state.db.lock() else {
                return json_err(StatusCode::INTERNAL_SERVER_ERROR, "lock_error", "DB lock failed");
            };
            let _ = db.append_audit(
                "ok",
                "export",
                &format!(
                    "User-initiated full vault export ({} canonical workouts, {} raw workouts, {} sleep, {} HRV, {} RHR)",
                    exported.canonical_workouts.len(),
                    exported.raw_workouts.len(),
                    exported.raw_sleep_sessions.len(),
                    exported.raw_hrv_samples.len(),
                    exported.raw_rhr_samples.len(),
                ),
            );
            drop(db);
            (
                StatusCode::OK,
                [(header::CACHE_CONTROL, HeaderValue::from_static("no-store"))],
                Json(exported),
            )
                .into_response()
        }
        Err(error) => error.into_response(),
    }
}

async fn get_diagnostics(State(state): State<AppState>) -> impl IntoResponse {
    state.owner_reports.dashboard(Report::Diagnostics, get_diagnostics_report).await
}

fn get_diagnostics_report(db: &Database) -> Result<serde_json::Value, ReportError> {
    let mut stmt = db
        .conn()
        .prepare("SELECT id, level, category, message, created_at FROM audit_log ORDER BY id DESC LIMIT 100")
        .unwrap();
    let logs: Vec<serde_json::Value> = stmt
        .query_map([], |r| {
            Ok(serde_json::json!({
                "id": r.get::<_, i64>(0)?,
                "level": r.get::<_, String>(1)?,
                "category": r.get::<_, String>(2)?,
                "message": r.get::<_, String>(3)?,
                "created_at": r.get::<_, String>(4)?,
            }))
        })
        .map(|rows| rows.filter_map(|r| r.ok()).collect())
        .unwrap_or_default();

    let cutover = read_cutover_status(db).unwrap_or(CutoverStatus {
        outbound_health_writes: "disabled".to_string(),
        outbox_pending: 0,
        blocked_legacy_outbox_ops: 0,
        preserved_mirror_components: 0,
        preserved_sync_targets: 0,
    });

    Ok(serde_json::json!({
        "sensitive_values_hidden": true,
        "outbound_health_writes": cutover.outbound_health_writes,
        "outbox_pending": cutover.outbox_pending,
        "blocked_legacy_outbox_ops": cutover.blocked_legacy_outbox_ops,
        "preserved_mirror_components": cutover.preserved_mirror_components,
        "logs": logs
    }))
}

async fn sse_events(
    State(state): State<AppState>,
) -> Sse<impl Stream<Item = Result<Event, Infallible>>> {
    let mut rx = state.events_tx.subscribe();
    let stream = async_stream_events(rx.resubscribe());
    let _ = &mut rx;
    Sse::new(stream).keep_alive(KeepAlive::default())
}

fn async_stream_events(
    rx: tokio::sync::broadcast::Receiver<crate::state::SseEvent>,
) -> impl Stream<Item = Result<Event, Infallible>> {
    futures_util::stream::unfold(rx, |mut rx| async move {
        loop {
            match rx.recv().await {
                Ok(evt) => {
                    let data = serde_json::to_string(&evt.data).unwrap_or_else(|_| "{}".to_string());
                    let item = Ok(Event::default().event(evt.event).data(data));
                    return Some((item, rx));
                }
                Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                Err(tokio::sync::broadcast::error::RecvError::Closed) => return None,
            }
        }
    })
}
