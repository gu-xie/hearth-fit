//! Device-authenticated, mandatory sender-authenticated v2 E2EE HTTP routes for the
//! canonical phone feed (§9), §11 local health summaries, read-only health ingest
//! (sleep, HRV, RHR), and serialized canonical triage decisions + conflict resolution.
//!
//! Security invariants:
//! - Mounted ONLY on the phone sync router (`sync_routes`), NEVER on `owner_routes` or dashboard paths.
//! - Rejects any request carrying `x-pulsebridge-owner-token` or using the owner token as Bearer (`403 dashboard_path_forbidden`).
//! - Fails closed (`403 missing_device_pubkey`) if the enrolled device lacks a verified X25519 public key.
//! - Requires sender-authenticated v2 E2EE (`application/vnd.pulsebridge.e2ee+json`) on ALL POST requests (both LAN and relay; rejects plaintext with `415 e2ee_required`).
//! - ALWAYS seals success responses as Vault-authenticated v2 E2EE envelopes (NEVER returns plaintext JSON).

use crate::routes::{authenticate_device, json_err, reject_plaintext_e2ee_headers, AuthedDevice};
use crate::state::AppState;
use axum::body::Bytes;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{Duration, NaiveDate, Utc};
use pulsebridge_core::canonical_triage::{
    build_canonical_feed, build_canonical_trends, ingest_canonical_health_batch,
    resolve_canonical_triage_conflict, submit_canonical_triage_decision,
    CanonicalHealthIngestRequest, CanonicalTriageSubmitRequest,
    ResolveCanonicalTriageConflictRequest, DEFAULT_TRENDS_DAYS, MAX_TRENDS_DAYS,
    MAX_TZ_OFFSET_MINUTES, MIN_TZ_OFFSET_MINUTES,
};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, E2eeEnvelope,
};
use pulsebridge_core::health_read_set_store::{
    build_canonical_health_hrv, build_canonical_health_rhr, build_canonical_health_sleep,
    build_debug_health_inventory,
};
use pulsebridge_core::health_summary::{date_from_timestamp_ms, DEFAULT_SLEEP_GOAL_HOURS};
use serde::{Deserialize, Serialize};

const E2EE_CONTENT_TYPE: &str = "application/vnd.pulsebridge.e2ee+json";

pub fn device_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/sync/canonical/feed", get(canonical_feed_get))
        .route("/api/v1/sync/canonical/trends", get(canonical_trends_get))
        .route("/api/v1/sync/canonical/triage", post(canonical_triage_post))
        .route(
            "/api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve",
            post(canonical_triage_resolve_post),
        )
        .route("/api/v1/sync/canonical/daily", post(daily_preview_post))
        .route("/api/v1/sync/canonical/health", post(canonical_health_post))
        .route(
            "/api/v1/sync/canonical/health/sleep",
            get(canonical_health_sleep_get),
        )
        .route(
            "/api/v1/sync/canonical/health/hrv",
            get(canonical_health_hrv_get),
        )
        .route(
            "/api/v1/sync/canonical/health/rhr",
            get(canonical_health_rhr_get),
        )
        .route(
            "/api/v1/sync/canonical/debug/health-inventory",
            get(canonical_debug_health_inventory_get),
        )
}

fn reject_dashboard_or_owner_access(state: &AppState, headers: &HeaderMap) -> Result<(), Response> {
    if headers.contains_key("x-pulsebridge-owner-token") {
        return Err(json_err(
            StatusCode::FORBIDDEN,
            "dashboard_path_forbidden",
            "Canonical phone feed cannot be accessed with owner/dashboard credentials",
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
                "Canonical phone feed cannot be accessed with owner/dashboard credentials",
            ));
        }
    }
    Ok(())
}

fn authenticate_canonical_device(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(AuthedDevice, String), Response> {
    reject_dashboard_or_owner_access(state, headers)?;
    let dev = authenticate_device(state, headers)?;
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
            "Enrolled device must have a verified X25519 public key for canonical E2EE sync",
        ));
    };
    Ok((dev, pubkey))
}

fn decode_mandatory_e2ee_v2<T: serde::de::DeserializeOwned>(
    state: &AppState,
    dev: &AuthedDevice,
    expected_sender_pub: &str,
    headers: &HeaderMap,
    method: &str,
    path: &str,
    body: &Bytes,
) -> Result<T, Response> {
    let is_e2ee = headers
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|ct| ct.starts_with(E2EE_CONTENT_TYPE));
    if !is_e2ee {
        return Err(json_err(
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "e2ee_required",
            "Authenticated v2 E2EE envelope (application/vnd.pulsebridge.e2ee+json) is mandatory on canonical sync endpoints",
        ));
    }

    let env: E2eeEnvelope = serde_json::from_slice(body)
        .map_err(|e| json_err(StatusCode::BAD_REQUEST, "bad_envelope", e.to_string()))?;
    if env.version != 2 {
        return Err(json_err(
            StatusCode::BAD_REQUEST,
            "e2ee_v2_required",
            format!(
                "Canonical sync requires E2EE envelope v2, got v{}",
                env.version
            ),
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
    let plain = crate::batch_codec::decode(path, plain)
        .map_err(|_| json_err(StatusCode::BAD_REQUEST, "invalid_batch", "Invalid compressed batch"))?;
    serde_json::from_slice(&plain)
        .map_err(|e| json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()))
}

fn encode_mandatory_e2ee_v2<T: Serialize>(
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
            "Failed to serialize canonical response for E2EE",
        );
    };
    match seal_authenticated_envelope(
        &state.e2ee,
        peer_pubkey,
        &dev.device_id,
        method,
        path,
        &bytes,
    ) {
        Ok(env) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, E2EE_CONTENT_TYPE)],
            Json(env),
        )
            .into_response(),
        Err(_) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "e2ee_seal_failed",
            "Failed to seal canonical E2EE response envelope",
        ),
    }
}

#[derive(Deserialize, Default)]
struct CanonicalFeedQuery {
    #[serde(default)]
    date: Option<String>,
    #[serde(default)]
    tz_offset_minutes: Option<i32>,
    #[serde(default)]
    sleep_goal_hours: Option<f64>,
}

async fn canonical_feed_get(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<CanonicalFeedQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let target_date = match q.date.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(raw) => match NaiveDate::parse_from_str(raw, "%Y-%m-%d") {
            Ok(d) => d,
            Err(_) => {
                return json_err(
                    StatusCode::BAD_REQUEST,
                    "invalid_date",
                    "Query parameter 'date' must be formatted as YYYY-MM-DD",
                );
            }
        },
        None => Utc::now().date_naive(),
    };
    let tz_offset_minutes = q.tz_offset_minutes.unwrap_or(0);
    let sleep_goal_hours = match q.sleep_goal_hours {
        Some(v) if !v.is_finite() || v <= 0.0 => {
            return json_err(
                StatusCode::BAD_REQUEST,
                "invalid_sleep_goal",
                "Query parameter 'sleep_goal_hours' must be a finite positive number",
            );
        }
        Some(v) => v,
        None => DEFAULT_SLEEP_GOAL_HOURS,
    };

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match build_canonical_feed(&db, target_date, tz_offset_minutes, sleep_goal_hours) {
        Ok(feed) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/canonical/feed",
            &feed,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "canonical_feed_failed",
            e.to_string(),
        ),
    }
}

#[derive(Deserialize, Default)]
struct CanonicalRangeQuery {
    #[serde(default)]
    from: Option<String>,
    #[serde(default)]
    through: Option<String>,
    #[serde(default)]
    days: Option<i64>,
    #[serde(default)]
    tz_offset_minutes: Option<i32>,
    #[serde(default)]
    sleep_goal_hours: Option<f64>,
}

fn parse_range_query(q: &CanonicalRangeQuery) -> Result<(NaiveDate, NaiveDate, i32, f64), Response> {
    let tz_offset_minutes = match q.tz_offset_minutes {
        Some(v) if !(MIN_TZ_OFFSET_MINUTES..=MAX_TZ_OFFSET_MINUTES).contains(&v) => {
            return Err(json_err(
                StatusCode::BAD_REQUEST,
                "invalid_tz_offset",
                "Query parameter 'tz_offset_minutes' must be between -840 and 840",
            ));
        }
        Some(v) => v,
        None => 0,
    };

    let sleep_goal_hours = match q.sleep_goal_hours {
        Some(v) if !v.is_finite() || v <= 0.0 => {
            return Err(json_err(
                StatusCode::BAD_REQUEST,
                "invalid_sleep_goal",
                "Query parameter 'sleep_goal_hours' must be a finite positive number",
            ));
        }
        Some(v) => v,
        None => DEFAULT_SLEEP_GOAL_HOURS,
    };

    let through = match q
        .through
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(raw) => match NaiveDate::parse_from_str(raw, "%Y-%m-%d") {
            Ok(d) => d,
            Err(_) => {
                return Err(json_err(
                    StatusCode::BAD_REQUEST,
                    "invalid_date",
                    "Query parameter 'through' must be formatted as YYYY-MM-DD",
                ));
            }
        },
        None => date_from_timestamp_ms(Utc::now().timestamp_millis(), tz_offset_minutes),
    };

    if let Some(days) = q.days {
        if !(1..=MAX_TRENDS_DAYS).contains(&days) {
            return Err(json_err(
                StatusCode::BAD_REQUEST,
                "invalid_date_range",
                "Query parameter 'days' must be between 1 and 90",
            ));
        }
    }

    let from = match q.from.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(raw) => {
            let parsed = match NaiveDate::parse_from_str(raw, "%Y-%m-%d") {
                Ok(d) => d,
                Err(_) => {
                    return Err(json_err(
                        StatusCode::BAD_REQUEST,
                        "invalid_date",
                        "Query parameter 'from' must be formatted as YYYY-MM-DD",
                    ));
                }
            };
            if parsed > through {
                return Err(json_err(
                    StatusCode::BAD_REQUEST,
                    "invalid_date_range",
                    "Query parameter 'from' must be on or before 'through'",
                ));
            }
            let span = (through - parsed).num_days() + 1;
            if !(1..=MAX_TRENDS_DAYS).contains(&span) {
                return Err(json_err(
                    StatusCode::BAD_REQUEST,
                    "invalid_date_range",
                    "Requested date range must be between 1 and 90 inclusive days",
                ));
            }
            if let Some(req_days) = q.days {
                if req_days != span {
                    return Err(json_err(
                        StatusCode::BAD_REQUEST,
                        "invalid_date_range",
                        "Query parameter 'days' must match the inclusive span of 'from' and 'through'",
                    ));
                }
            }
            parsed
        }
        None => {
            let span = q.days.unwrap_or(DEFAULT_TRENDS_DAYS);
            through - Duration::days(span - 1)
        }
    };

    Ok((from, through, tz_offset_minutes, sleep_goal_hours))
}

async fn canonical_trends_get(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<CanonicalRangeQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }

    let (from, through, tz_offset_minutes, sleep_goal_hours) = match parse_range_query(&q) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match build_canonical_trends(&db, from, through, tz_offset_minutes, sleep_goal_hours) {
        Ok(trends) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/canonical/trends",
            &trends,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "canonical_trends_failed",
            e.to_string(),
        ),
    }
}

async fn canonical_health_sleep_get(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<CanonicalRangeQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }

    let (from, through, tz_offset_minutes, sleep_goal_hours) = match parse_range_query(&q) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match build_canonical_health_sleep(&db, from, through, tz_offset_minutes, sleep_goal_hours) {
        Ok(payload) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/canonical/health/sleep",
            &payload,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "canonical_health_sleep_failed",
            e.to_string(),
        ),
    }
}

async fn canonical_health_hrv_get(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<CanonicalRangeQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }

    let (from, through, tz_offset_minutes, _) = match parse_range_query(&q) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match build_canonical_health_hrv(&db, from, through, tz_offset_minutes) {
        Ok(payload) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/canonical/health/hrv",
            &payload,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "canonical_health_hrv_failed",
            e.to_string(),
        ),
    }
}

async fn canonical_health_rhr_get(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<CanonicalRangeQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }

    let (from, through, tz_offset_minutes, _) = match parse_range_query(&q) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match build_canonical_health_rhr(&db, from, through, tz_offset_minutes) {
        Ok(payload) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/canonical/health/rhr",
            &payload,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "canonical_health_rhr_failed",
            e.to_string(),
        ),
    }
}

async fn canonical_debug_health_inventory_get(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }
    if !state.debug_health_inventory_enabled {
        return json_err(
            StatusCode::NOT_FOUND,
            "debug_endpoint_disabled",
            "Debug health inventory endpoint is disabled",
        );
    }

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match build_debug_health_inventory(&db) {
        Ok(payload) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/canonical/debug/health-inventory",
            &payload,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "canonical_debug_inventory_failed",
            e.to_string(),
        ),
    }
}

async fn canonical_triage_post(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let path = "/api/v1/sync/canonical/triage";
    let req: CanonicalTriageSubmitRequest =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };

    let Ok(mut db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match submit_canonical_triage_decision(&mut db, &dev.device_id, &req) {
        Ok(resp) => {
            let _ = db.append_audit(
                if resp.conflict.is_some() {
                    "warn"
                } else {
                    "ok"
                },
                "canonical_triage",
                &format!(
                    "{} submitted canonical triage mutation {} -> {:?} (rev {})",
                    dev.device_id, resp.mutation_id, resp.outcome, resp.vault_revision
                ),
            );
            state.emit_event(
                "canonical_triage_updated",
                serde_json::json!({
                    "device_id": dev.device_id,
                    "outcome": resp.outcome,
                    "vault_revision": resp.vault_revision,
                    "conflict_id": resp.conflict.as_ref().map(|c| c.conflict_id.clone()),
                }),
            );
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", path, &resp)
        }
        Err(e) => {
            let msg = e.to_string();
            let status =
                if msg.starts_with("stale_revision") || msg.starts_with("mutation_id_conflict") {
                    StatusCode::CONFLICT
                } else {
                    StatusCode::BAD_REQUEST
                };
            json_err(status, "canonical_triage_failed", msg)
        }
    }
}

async fn canonical_triage_resolve_post(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(conflict_id): Path<String>,
    body: Bytes,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let path = format!("/api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve");
    let req: ResolveCanonicalTriageConflictRequest =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", &path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };

    let Ok(mut db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match resolve_canonical_triage_conflict(&mut db, &conflict_id, &dev.device_id, &req) {
        Ok(resp) => {
            let _ = db.append_audit(
                "info",
                "canonical_triage",
                &format!(
                    "{} resolved canonical triage conflict {} ({:?}) -> rev {}",
                    dev.device_id, conflict_id, resp.conflict.status, resp.vault_revision
                ),
            );
            state.emit_event(
                "canonical_triage_conflict_resolved",
                serde_json::json!({
                    "device_id": dev.device_id,
                    "conflict_id": conflict_id,
                    "status": resp.conflict.status,
                    "vault_revision": resp.vault_revision,
                }),
            );
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &resp)
        }
        Err(e) => {
            let msg = e.to_string();
            let (status, code) = if msg.starts_with("conflict_not_found") {
                (StatusCode::NOT_FOUND, "conflict_not_found")
            } else if msg.starts_with("conflict_already_resolved") {
                (StatusCode::CONFLICT, "conflict_already_resolved")
            } else {
                (StatusCode::BAD_REQUEST, "canonical_triage_resolve_failed")
            };
            json_err(status, code, msg)
        }
    }
}

async fn daily_preview_post(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_canonical_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };

    let path = "/api/v1/sync/canonical/daily";
    let req: Vec<pulsebridge_core::daily_preview::DailyPreview> =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };

    let Ok(mut db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    if pulsebridge_core::daily_preview::replace(&mut db, &dev.device_id, &req).is_err() {
        return json_err(StatusCode::BAD_REQUEST, "invalid_preview", "Invalid daily preview");
    }
    drop(db);
    encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", path, &serde_json::json!({"accepted_days":req.len()}))
}

async fn canonical_health_post(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    if let Err(response) = reject_dashboard_or_owner_access(&state, &headers) {
        return response;
    }
    if let Err(response) = crate::routes::device_bearer(&headers) {
        return response;
    }

    // Share this budget between LAN and relay. Never queue an unbounded
    // number of decoded pages, even if a caller times out or disconnects.
    let Ok(slot) = state.decode_slots.clone().try_acquire_owned() else {
        return busy();
    };
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(2);
    let decoder = state.clone();
    let decoded = tokio::task::spawn_blocking(move || {
        let (device, peer) = authenticate_canonical_device(&decoder, &headers)?;
        let req: CanonicalHealthIngestRequest = decode_mandatory_e2ee_v2(
            &decoder, &device, &peer, &headers, "POST", HEALTH_PATH, &body,
        )?;
        Ok::<_, Response>((slot, headers, device, peer, req))
    });
    let (slot, headers, device, peer, req) = match tokio::time::timeout_at(deadline, decoded).await {
        Ok(Ok(Ok(decoded))) => decoded,
        Ok(Ok(Err(response))) => return response,
        _ => return busy(),
    };
    let Ok(Ok(permit)) = tokio::time::timeout_at(deadline, state.ingest_gate.clone().acquire_owned()).await
    else {
        return busy();
    };
    // Leave a scheduling gap for interactive requests between transactions.
    tokio::time::sleep(std::time::Duration::from_millis(25)).await;
    tokio::task::spawn_blocking(move || {
        let _permits = (slot, permit);
        ingest_health(state, headers, device, peer, req)
    })
    .await
    .unwrap_or_else(|_| json_err(StatusCode::INTERNAL_SERVER_ERROR, "ingest_failed", "Unable to sync batch"))
}

const HEALTH_PATH: &str = "/api/v1/sync/canonical/health";

fn busy() -> Response {
    json_err(StatusCode::SERVICE_UNAVAILABLE, "vault_busy", "Retry sync shortly")
}

fn ingest_health(
    state: AppState,
    headers: HeaderMap,
    dev: AuthedDevice,
    peer_pub: String,
    req: CanonicalHealthIngestRequest,
) -> Response {
    let path = HEALTH_PATH;
    let Ok(mut db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    if state.is_paused() {
        return json_err(StatusCode::SERVICE_UNAVAILABLE, "vault_paused", "Vault sync is paused");
    }
    // Pairing may have changed while this page was decrypting or queued.
    // Recheck on the actual writer without releasing its lock before commit.
    let auth = match crate::routes::device_bearer(&headers) {
        Ok(auth) => auth,
        Err(response) => return response,
    };
    match crate::routes::authenticate_device_on(&state, auth, &db) {
        Ok(current) if current.device_id == dev.device_id
            && current.e2ee_pubkey_hex.as_deref() == Some(peer_pub.as_str())
            && current.ecosystem.as_str() == dev.ecosystem.as_str() => {}
        Ok(_) => return json_err(StatusCode::FORBIDDEN, "device_changed", "Pairing changed"),
        Err(response) => return response,
    }

    // A multi-million-row index sort can outlast the relay deadline. Keep
    // the primary connection available for reports. An authenticated poll
    // sees completion only after the atomic swap has committed.
    use std::sync::atomic::Ordering;
    let finishing = req.batch_id.as_deref() == Some("finish-bulk-v1");
    let needs_origin = !req.heart_rate_samples.is_empty()
        && (req.heart_rate_samples.iter().any(|item| item.is_deleted)
            || !req.batch_id.as_deref().is_some_and(|id| id.starts_with("bulk-v1/")));
    if finishing || needs_origin {
        if let Some(writer) = state.index_writer.clone() {
            let pending = match db.bulk_index_pending() {
                Ok(pending) => pending,
                Err(_) => {
                    return json_err(
                        StatusCode::SERVICE_UNAVAILABLE,
                        "index_status",
                        "Retry later",
                    )
                }
            };
            if pending && !state.indexing.swap(true, Ordering::AcqRel) {
                let running = state.indexing.clone();
                tokio::task::spawn_blocking(move || {
                    if let Ok(mut db) = writer.lock() {
                        let _ = db.finish_bulk_index();
                    }
                    running.store(false, Ordering::Release);
                });
            }
            if finishing {
                drop(db);
                return encode_mandatory_e2ee_v2(
                    &state, &dev, &peer_pub, "POST", path,
                    &serde_json::json!({"read_only_health":true,"index_pending":pending}),
                );
            }
            if pending {
                return json_err(StatusCode::SERVICE_UNAVAILABLE, "index_busy", "Retry later");
            }
        }
    }
    if state.indexing.load(Ordering::Acquire) {
        return json_err(StatusCode::SERVICE_UNAVAILABLE, "index_busy", "Retry later");
    }

    match ingest_canonical_health_batch(&mut db, dev.ecosystem.as_str(), &dev.device_id, &req) {
        Ok(resp) => {
            let _ = db.append_audit(
                "ok",
                "canonical_health",
                &format!(
                    "{} ingested read-only health batch (sleep={}, hrv={}, rhr={}, hr={}, vitals={}, body={}, activity={}, stale={}, tombstoned={}) -> rev {}",
                    dev.device_id,
                    resp.accepted_sleep,
                    resp.accepted_hrv,
                    resp.accepted_rhr,
                    resp.accepted_heart_rate,
                    resp.accepted_vitals,
                    resp.accepted_body,
                    resp.accepted_activity,
                    resp.ignored_stale,
                    resp.blocked_tombstoned,
                    resp.vault_revision
                ),
            );
            state.emit_event(
                "canonical_health_ingested",
                serde_json::json!({
                    "device_id": dev.device_id,
                    "vault_revision": resp.vault_revision,
                    "sleep": resp.accepted_sleep,
                    "hrv": resp.accepted_hrv,
                    "rhr": resp.accepted_rhr,
                    "heart_rate": resp.accepted_heart_rate,
                    "vitals": resp.accepted_vitals,
                    "body": resp.accepted_body,
                    "activity": resp.accepted_activity,
                }),
            );
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", path, &resp)
        }
        Err(e) => {
            let msg = e.to_string();
            let code = if msg.starts_with("deferred_metric_excluded") {
                "deferred_metric_excluded"
            } else if msg.starts_with("invalid_metric_type") {
                "invalid_metric_type"
            } else {
                "canonical_health_ingest_failed"
            };
            json_err(StatusCode::BAD_REQUEST, code, msg)
        }
    }
}

#[cfg(test)]
mod admission_tests {
    use super::*;
    use pulsebridge_core::db::{Database, MasterKey};
    use pulsebridge_core::e2ee::{sha256_hex, E2eeKeypair};

    #[tokio::test]
    async fn admission_is_bounded_and_rechecks_revocation_before_writing() {
        let key = MasterKey::from_bytes([7; 32]);
        let db = Database::open_in_memory(&key).unwrap();
        let public = E2eeKeypair::generate().public_hex();
        db.conn().execute(
            "INSERT INTO devices (id, ecosystem, device_tier, display_name, watch_name,
             api_token_hash, e2ee_public_key_hex, created_at)
             VALUES ('test','ios','phone','Fixture','Fixture',?1,?2,datetime('now'))",
            rusqlite::params![sha256_hex(b"test-fixture"), public],
        ).unwrap();
        let state = AppState::new(db, &key, None, None, false).unwrap();
        let mut headers = HeaderMap::new();
        headers.insert(header::AUTHORIZATION, "Bearer test-fixture".parse().unwrap());
        let (dev, peer) = authenticate_canonical_device(&state, &headers).unwrap();
        let slots = state.decode_slots.clone().try_acquire_many_owned(4).unwrap();
        let unauth = canonical_health_post(State(state.clone()), HeaderMap::new(), Bytes::new()).await;
        assert_eq!(unauth.status(), StatusCode::UNAUTHORIZED);
        let overflow = canonical_health_post(State(state.clone()), headers.clone(), Bytes::new()).await;
        assert_eq!(overflow.status(), StatusCode::SERVICE_UNAVAILABLE);
        drop(slots);
        let writer = state.ingest_gate.clone().try_acquire_owned().unwrap();
        assert!(state.ingest_gate.clone().try_acquire_owned().is_err());
        state.db.lock().unwrap().conn().execute(
            "UPDATE devices SET revoked_at=datetime('now') WHERE id='test'", [],
        ).unwrap();
        let response = ingest_health(state, headers, dev, peer, Default::default());
        assert_eq!(response.status(), StatusCode::FORBIDDEN);
        drop(writer);
    }
}
