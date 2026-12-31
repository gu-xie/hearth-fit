//! Axum HTTP routes for Mac vault Google account linking, local confirmation, phone enrollment
//! approval/denial, paired-phone v2 E2EE delegated approval/revocation, and control-plane
//! intake/replacement callbacks.

use crate::account::{AccountError, IncomingEnrollmentRequest};
use crate::control_plane::ControlPlaneError;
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
use serde::Deserialize;

const VAULT_LINK_TOKEN_HEADER: &str = "x-hearthfit-vault-link-token";

pub fn owner_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/account/status", get(get_account_status))
        .route("/api/v1/account/link/init", post(post_account_link_init))
        .route("/api/v1/account/link/poll", post(post_account_link_poll))
        .route("/api/v1/account/link/cancel", post(post_account_link_cancel))
        .route("/api/v1/account/confirm", post(post_account_confirm))
        .route(
            "/api/v1/account/enrollments/{request_id}/approve",
            post(post_approve_enrollment),
        )
        .route(
            "/api/v1/account/enrollments/{request_id}/deny",
            post(post_deny_enrollment),
        )
        .route("/api/v1/account/unlink", post(post_account_unlink))
        .route(
            "/api/v1/account/sign-out-everywhere",
            post(post_sign_out_everywhere),
        )
        .route(
            "/api/v1/account/revocations/drain",
            post(post_drain_revocations),
        )
}

/// Control-plane-authenticated routes (reachable over the outbound control-plane tunnel when
/// presenting the vault's own Keychain-stored link credential, or locally with owner auth).
pub fn control_plane_routes() -> Router<AppState> {
    Router::new()
        .route(
            "/api/v1/account/enrollments/request",
            post(post_incoming_enrollment_request),
        )
        .route(
            "/api/v1/account/enrollments/{request_id}/result",
            post(post_fetch_enrollment_result),
        )
        .route(
            "/api/v1/account/remote/vault-replaced",
            post(post_remote_vault_replaced),
        )
        .route(
            "/api/v1/account/remote/vault-unlinked",
            post(post_remote_vault_unlinked),
        )
        .route(
            "/api/v1/account/remote/sign-out-everywhere",
            post(post_remote_sign_out_everywhere),
        )
        .route(
            "/api/v1/account/remote/device-sign-out",
            post(post_remote_device_sign_out),
        )
}

/// Mandatory v2 E2EE device-authenticated account routes for already paired phones
/// (spec §8.3 step 2 & 5, §8.4).
pub fn device_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/sync/account/attach", post(device_attach_account))
        .route(
            "/api/v1/sync/account/pending-enrollments",
            get(device_list_pending_enrollments),
        )
        .route(
            "/api/v1/sync/account/enrollments/{request_id}/decision",
            post(device_decide_enrollment),
        )
        .route(
            "/api/v1/sync/account/devices/{device_id}/revoke",
            post(device_revoke_peer_or_self),
        )
}

fn require_control_plane_or_owner_auth(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<(), Response> {
    if let Some(link_tok) = headers
        .get(VAULT_LINK_TOKEN_HEADER)
        .and_then(|v| v.to_str().ok())
    {
        if state.account.verify_link_token(link_tok) {
            return Ok(());
        }
    }
    if let Some(owner_tok) = headers
        .get("x-pulsebridge-owner-token")
        .and_then(|v| v.to_str().ok())
    {
        if state.verify_owner_token(owner_tok) {
            return Ok(());
        }
    }
    if let Some(bearer) = headers
        .get(axum::http::header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
    {
        if state.account.verify_link_token(bearer) || state.verify_owner_token(bearer) {
            return Ok(());
        }
    }
    Err(json_err(
        StatusCode::UNAUTHORIZED,
        "vault_link_auth_required",
        "Control-plane vault link credential required",
    ))
}

pub(crate) fn map_account_error(err: AccountError) -> Response {
    match err {
        AccountError::LanOnlyMode => json_err(
            StatusCode::PRECONDITION_FAILED,
            "lan_only_mode",
            err.to_string(),
        ),
        AccountError::NotLinked => {
            json_err(StatusCode::PRECONDITION_FAILED, "not_linked", err.to_string())
        }
        AccountError::AlreadyLinked => {
            json_err(StatusCode::CONFLICT, "already_linked", err.to_string())
        }
        AccountError::NoPendingLink => {
            json_err(StatusCode::NOT_FOUND, "no_pending_link", err.to_string())
        }
        AccountError::LocalConfirmationRequired => json_err(
            StatusCode::FORBIDDEN,
            "local_confirmation_required",
            err.to_string(),
        ),
        AccountError::AccountMismatch(msg) => {
            json_err(StatusCode::FORBIDDEN, "account_mismatch", msg)
        }
        AccountError::LinkCodeExpired => {
            json_err(StatusCode::GONE, "link_code_expired", err.to_string())
        }
        AccountError::EnrollmentNotFound => json_err(
            StatusCode::NOT_FOUND,
            "enrollment_not_found",
            err.to_string(),
        ),
        AccountError::EnrollmentExpired => {
            json_err(StatusCode::GONE, "enrollment_expired", err.to_string())
        }
        AccountError::EnrollmentAlreadyDecided(st) => json_err(
            StatusCode::CONFLICT,
            "enrollment_already_decided",
            format!("Enrollment request already decided ({st})"),
        ),
        AccountError::MatchingCodeMismatch => json_err(
            StatusCode::BAD_REQUEST,
            "matching_code_mismatch",
            err.to_string(),
        ),
        AccountError::DeviceAlreadyEnrolled => json_err(
            StatusCode::CONFLICT,
            "device_already_enrolled",
            err.to_string(),
        ),
        AccountError::DeviceNotFound => {
            json_err(StatusCode::NOT_FOUND, "not_found", err.to_string())
        }
        AccountError::InvalidInput(msg) => {
            json_err(StatusCode::BAD_REQUEST, "invalid_input", msg)
        }
        AccountError::ControlPlane(cp) => match cp {
            ControlPlaneError::Unreachable(msg) => json_err(
                StatusCode::SERVICE_UNAVAILABLE,
                "control_plane_offline",
                msg,
            ),
            ControlPlaneError::VaultReplaced(msg) => {
                json_err(StatusCode::GONE, "vault_replaced", msg)
            }
            ControlPlaneError::Expired(msg) => json_err(StatusCode::GONE, "code_expired", msg),
            ControlPlaneError::HttpStatus {
                status,
                code,
                message,
            } => json_err(
                StatusCode::from_u16(status).unwrap_or(StatusCode::BAD_GATEWAY),
                code.as_deref().unwrap_or("control_plane_error"),
                message,
            ),
            ControlPlaneError::InvalidResponse(msg) => json_err(
                StatusCode::BAD_GATEWAY,
                "invalid_control_plane_response",
                msg,
            ),
        },
        AccountError::Internal(e) => {
            json_err(StatusCode::INTERNAL_SERVER_ERROR, "internal_error", e.to_string())
        }
    }
}

async fn get_account_status(State(state): State<AppState>) -> Response {
    match state.account.status() {
        Ok(st) => Json(st).into_response(),
        Err(e) => json_err(StatusCode::INTERNAL_SERVER_ERROR, "account_status_error", e.to_string()),
    }
}

async fn post_account_link_init(State(state): State<AppState>) -> Response {
    match state.account.start_link().await {
        Ok(res) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "phase": "pending_link" }),
            );
            Json(res).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

async fn post_account_link_poll(State(state): State<AppState>) -> Response {
    match state.account.poll_link_once().await {
        Ok(outcome) => {
            if matches!(
                outcome,
                crate::account::PollLinkOutcome::AwaitingLocalConfirmation { .. }
                    | crate::account::PollLinkOutcome::Expired
            ) {
                state.emit_event(
                    "account_state_changed",
                    serde_json::json!({ "event": "poll_transition" }),
                );
            }
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

async fn post_account_link_cancel(State(state): State<AppState>) -> Response {
    match state.account.cancel_pending_link() {
        Ok(()) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "phase": "unlinked" }),
            );
            Json(serde_json::json!({ "ok": true })).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize, Default)]
struct ConfirmAccountReq {
    #[serde(default)]
    expected_google_sub: Option<String>,
    #[serde(default)]
    expected_email: Option<String>,
}

async fn post_account_confirm(
    State(state): State<AppState>,
    body: Bytes,
) -> Response {
    let req: ConfirmAccountReq = if body.is_empty() {
        ConfirmAccountReq::default()
    } else {
        match serde_json::from_slice(&body) {
            Ok(v) => v,
            Err(e) => return json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()),
        }
    };
    match state.account.confirm_local_link(
        req.expected_google_sub.as_deref(),
        req.expected_email.as_deref(),
    ) {
        Ok(account) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "phase": "active" }),
            );
            Json(serde_json::json!({ "ok": true, "account": account })).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize, Default)]
struct ApproveEnrollmentReq {
    #[serde(default)]
    matching_code: Option<String>,
}

async fn post_approve_enrollment(
    State(state): State<AppState>,
    Path(request_id): Path<String>,
    body: Bytes,
) -> Response {
    let req: ApproveEnrollmentReq = if body.is_empty() {
        ApproveEnrollmentReq::default()
    } else {
        match serde_json::from_slice(&body) {
            Ok(v) => v,
            Err(e) => return json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()),
        }
    };
    match state
        .account
        .approve_enrollment(&request_id, req.matching_code.as_deref(), "mac_vault")
        .await
    {
        Ok(outcome) => {
            state.emit_event(
                "device_paired",
                serde_json::json!({ "device_id": outcome.device_id, "via": "account_approved" }),
            );
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "event": "enrollment_approved", "request_id": outcome.request_id }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize, Default)]
struct DenyEnrollmentReq {
    #[serde(default)]
    reason: Option<String>,
}

async fn post_deny_enrollment(
    State(state): State<AppState>,
    Path(request_id): Path<String>,
    body: Bytes,
) -> Response {
    let req: DenyEnrollmentReq = if body.is_empty() {
        DenyEnrollmentReq::default()
    } else {
        match serde_json::from_slice(&body) {
            Ok(v) => v,
            Err(e) => return json_err(StatusCode::BAD_REQUEST, "invalid_json", e.to_string()),
        }
    };
    match state
        .account
        .deny_enrollment(&request_id, "mac_vault", req.reason.as_deref())
        .await
    {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "event": "enrollment_denied", "request_id": outcome.request_id }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize)]
struct ConfirmActionReq {
    #[serde(default)]
    confirm: bool,
}

async fn post_account_unlink(
    State(state): State<AppState>,
    Json(req): Json<ConfirmActionReq>,
) -> Response {
    if !req.confirm {
        return json_err(
            StatusCode::BAD_REQUEST,
            "confirmation_required",
            "Explicit confirmation (confirm: true) is required to unlink Google account",
        );
    }
    match state.account.unlink(true).await {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "phase": "unlinked" }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

async fn post_sign_out_everywhere(
    State(state): State<AppState>,
    Json(req): Json<ConfirmActionReq>,
) -> Response {
    if !req.confirm {
        return json_err(
            StatusCode::BAD_REQUEST,
            "confirmation_required",
            "Explicit confirmation (confirm: true) is required to sign out everywhere",
        );
    }
    match state.account.sign_out_everywhere(true).await {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "event": "sign_out_everywhere" }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

async fn post_drain_revocations(State(state): State<AppState>) -> Response {
    match state.account.drain_pending_revocations().await {
        Ok(delivered) => Json(serde_json::json!({ "ok": true, "delivered": delivered })).into_response(),
        Err(e) => json_err(StatusCode::INTERNAL_SERVER_ERROR, "drain_error", e.to_string()),
    }
}

// ---------- Control-plane-authenticated intake / remote lifecycle routes ----------

async fn post_incoming_enrollment_request(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<IncomingEnrollmentRequest>,
) -> Response {
    if let Err(resp) = require_control_plane_or_owner_auth(&state, &headers) {
        return resp;
    }
    match state.account.receive_enrollment_request(req) {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "event": "enrollment_requested" }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize)]
struct FetchResultReq {
    device_pubkey_x25519: String,
}

async fn post_fetch_enrollment_result(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(request_id): Path<String>,
    Json(req): Json<FetchResultReq>,
) -> Response {
    if let Err(resp) = require_control_plane_or_owner_auth(&state, &headers) {
        return resp;
    }
    match state
        .account
        .fetch_enrollment_result(&request_id, &req.device_pubkey_x25519)
    {
        Ok(lookup) => Json(lookup).into_response(),
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize, Default)]
struct RemoteReasonReq {
    #[serde(default)]
    reason: Option<String>,
}

async fn post_remote_vault_replaced(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if let Err(resp) = require_control_plane_or_owner_auth(&state, &headers) {
        return resp;
    }
    let req: RemoteReasonReq = serde_json::from_slice(&body).unwrap_or_default();
    let reason = req
        .reason
        .unwrap_or_else(|| "Primary vault replaced on account".to_string());
    match state.account.handle_remote_vault_replaced(&reason) {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "phase": "replaced" }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

async fn post_remote_vault_unlinked(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = require_control_plane_or_owner_auth(&state, &headers) {
        return resp;
    }
    match state.account.unlink(false).await {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "phase": "unlinked" }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

async fn post_remote_sign_out_everywhere(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = require_control_plane_or_owner_auth(&state, &headers) {
        return resp;
    }
    match state.account.sign_out_everywhere(false).await {
        Ok(outcome) => {
            state.emit_event(
                "account_state_changed",
                serde_json::json!({ "event": "sign_out_everywhere" }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

#[derive(Deserialize)]
struct RemoteDeviceSignOutReq {
    device_id: String,
    #[serde(default)]
    reason: Option<String>,
}

async fn post_remote_device_sign_out(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<RemoteDeviceSignOutReq>,
) -> Response {
    if let Err(resp) = require_control_plane_or_owner_auth(&state, &headers) {
        return resp;
    }
    let reason = req.reason.as_deref().unwrap_or("phone_sign_out");
    match state
        .account
        .revoke_device_with_account_sync(&req.device_id, reason, "phone_sign_out")
        .await
    {
        Ok(outcome) => {
            state.emit_event(
                "device_revoked",
                serde_json::json!({ "device_id": outcome.device_id }),
            );
            Json(outcome).into_response()
        }
        Err(e) => map_account_error(e),
    }
}

// ---------- Mandatory v2 E2EE device routes (already-paired phones) ----------

#[derive(Deserialize, Default)]
struct DeviceAttachAccountReq {
    #[serde(default)]
    account_sub: Option<String>,
    #[serde(default)]
    session_id: Option<String>,
}

async fn device_attach_account(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let req: DeviceAttachAccountReq = match decode_mandatory_e2ee_v2(
        &state,
        &dev,
        &peer_pub,
        &headers,
        "POST",
        "/api/v1/sync/account/attach",
        &body,
    ) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    match state.account.attach_existing_paired_device(
        &dev.device_id,
        req.account_sub.as_deref(),
        req.session_id,
    ) {
        Ok(outcome) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "POST",
            "/api/v1/sync/account/attach",
            &outcome,
        ),
        Err(e) => map_account_error(e),
    }
}

async fn device_list_pending_enrollments(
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
    match state.account.status() {
        Ok(st) => {
            let payload = serde_json::json!({
                "pending_enrollments": st.pending_enrollments,
                "vault_pubkey_x25519": st.vault_pubkey_x25519,
            });
            encode_mandatory_e2ee_v2(
                &state,
                &dev,
                &peer_pub,
                "GET",
                "/api/v1/sync/account/pending-enrollments",
                &payload,
            )
        }
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "account_status_error",
            e.to_string(),
        ),
    }
}

#[derive(Deserialize)]
struct PairedPhoneDecisionReq {
    decision: String, // "approve" | "deny"
    #[serde(default)]
    matching_code: Option<String>,
    #[serde(default)]
    reason: Option<String>,
}

async fn device_decide_enrollment(
    State(state): State<AppState>,
    Path(request_id): Path<String>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let path = format!("/api/v1/sync/account/enrollments/{request_id}/decision");
    let req: PairedPhoneDecisionReq =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", &path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };

    let actor = format!("paired_phone:{}", dev.device_id);
    match req.decision.trim().to_ascii_lowercase().as_str() {
        "approve" | "approved" => {
            let Some(ref code) = req.matching_code else {
                return json_err(
                    StatusCode::BAD_REQUEST,
                    "matching_code_required",
                    "Paired-phone approval must include matching_code",
                );
            };
            match state
                .account
                .approve_enrollment(&request_id, Some(code), &actor)
                .await
            {
                Ok(outcome) => {
                    state.emit_event(
                        "device_paired",
                        serde_json::json!({ "device_id": outcome.device_id, "via": actor }),
                    );
                    state.emit_event(
                        "account_state_changed",
                        serde_json::json!({ "event": "enrollment_approved", "request_id": outcome.request_id }),
                    );
                    encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &outcome)
                }
                Err(e) => map_account_error(e),
            }
        }
        "deny" | "denied" => match state
            .account
            .deny_enrollment(&request_id, &actor, req.reason.as_deref())
            .await
        {
            Ok(outcome) => {
                state.emit_event(
                    "account_state_changed",
                    serde_json::json!({ "event": "enrollment_denied", "request_id": outcome.request_id }),
                );
                encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &outcome)
            }
            Err(e) => map_account_error(e),
        },
        _ => json_err(
            StatusCode::BAD_REQUEST,
            "invalid_decision",
            "decision must be 'approve' or 'deny'",
        ),
    }
}

#[derive(Deserialize, Default)]
struct PairedPhoneRevokeReq {
    #[serde(default)]
    reason: Option<String>,
}

async fn device_revoke_peer_or_self(
    State(state): State<AppState>,
    Path(target_device_id): Path<String>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let path = format!("/api/v1/sync/account/devices/{target_device_id}/revoke");
    let req: PairedPhoneRevokeReq =
        match decode_mandatory_e2ee_v2(&state, &dev, &peer_pub, &headers, "POST", &path, &body) {
            Ok(v) => v,
            Err(resp) => return resp,
        };
    let reason = req.reason.as_deref().unwrap_or(if target_device_id == dev.device_id {
        "phone_sign_out"
    } else {
        "revoked_by_paired_phone"
    });
    let actor = format!("paired_phone:{}", dev.device_id);
    match state
        .account
        .revoke_device_with_account_sync(&target_device_id, reason, &actor)
        .await
    {
        Ok(outcome) => {
            state.emit_event(
                "device_revoked",
                serde_json::json!({ "device_id": outcome.device_id }),
            );
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &outcome)
        }
        Err(e) => map_account_error(e),
    }
}
