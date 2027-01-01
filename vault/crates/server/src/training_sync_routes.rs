//! HTTP routes for serialized Hearth Fit training sync, delta pull, and conflict
//! inspection / resolution (mandatory sender-authenticated v2 E2EE for devices on
//! both LAN and relay; separate owner-authenticated dashboard routes for `/api/v1/conflicts`).

use crate::routes::{
    authenticate_mandatory_e2ee_device, decode_mandatory_e2ee_v2, encode_mandatory_e2ee_v2,
    json_err, reject_plaintext_e2ee_headers,
};
use crate::state::AppState;
use axum::body::Bytes;
use axum::extract::{Path, Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use pulsebridge_core::db::Database;
use pulsebridge_core::sync_conflicts::{
    list_conflicts, pull_training_delta, push_training_batch_with_edits, resolve_conflict,
    ConflictListFilter, ResolveConflictRequest, TrainingSyncPushRequest,
};
use pulsebridge_reconcile::dedupe_bridge::sync_vault_to_dedupe_engine;
use pulsebridge_reconcile::engine::SyncEngine;
use rusqlite::params;
use serde::Deserialize;

pub fn device_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/sync/training/push", post(training_sync_push))
        .route("/api/v1/sync/training/pull", get(training_sync_pull))
        .route("/api/v1/sync/conflicts", get(device_list_conflicts))
        .route(
            "/api/v1/sync/conflicts/{conflict_id}/resolve",
            post(device_resolve_conflict),
        )
}

pub fn owner_routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/conflicts", get(owner_list_conflicts))
        .route(
            "/api/v1/conflicts/{conflict_id}/resolve",
            post(owner_resolve_conflict),
        )
}

/// Applies the reconcile-side triage effect (`workout_pairs` / `manual_unpair_rules`)
/// when both referenced `raw_workouts` exist in the vault.
pub(crate) fn apply_reconcile_triage_if_workouts_exist(
    db: &mut Database,
    ios_workout_id: &str,
    android_workout_id: &str,
    decision: &str,
) -> anyhow::Result<()> {
    let both_exist: i64 = db.conn().query_row(
        "SELECT count(*) FROM raw_workouts WHERE id IN (?1, ?2)",
        params![ios_workout_id, android_workout_id],
        |r| r.get(0),
    )?;
    if both_exist == 2 {
        SyncEngine::resolve_triage(db, ios_workout_id, android_workout_id, decision)?;
    }
    Ok(())
}

fn map_resolve_error(err: anyhow::Error) -> Response {
    let msg = err.to_string();
    if msg.starts_with("conflict_not_found") {
        json_err(StatusCode::NOT_FOUND, "conflict_not_found", msg)
    } else if msg.starts_with("conflict_already_resolved") {
        json_err(StatusCode::CONFLICT, "conflict_already_resolved", msg)
    } else {
        json_err(StatusCode::BAD_REQUEST, "conflict_resolve_failed", msg)
    }
}

#[derive(Deserialize)]
struct PhoneTrainingBatch {
    #[serde(flatten)]
    request: TrainingSyncPushRequest,
    #[serde(default)]
    field_edits: pulsebridge_core::sync_conflicts::FieldEdits,
    client_clock: Option<String>,
}

async fn training_sync_push(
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
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let req: PhoneTrainingBatch = match decode_mandatory_e2ee_v2(
        &state,
        &dev,
        &peer_pub,
        &headers,
        "POST",
        "/api/v1/sync/training/push",
        &body,
    ) {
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

    match push_training_batch_with_edits(
        &mut db, &dev.device_id, dev.ecosystem.as_str(), &req.request, &req.field_edits, req.client_clock.as_deref(),
    ) {
        Ok(resp) => {
            for td in &resp.applied_triage_decisions {
                if let Err(e) = apply_reconcile_triage_if_workouts_exist(
                    &mut db,
                    &td.ios_workout_id,
                    &td.android_workout_id,
                    &td.decision,
                ) {
                    return json_err(
                        StatusCode::INTERNAL_SERVER_ERROR,
                        "triage_reconcile_failed",
                        e.to_string(),
                    );
                }
            }
            if let Err(e) = sync_vault_to_dedupe_engine(&mut db) {
                return json_err(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "dedupe_sync_failed",
                    e.to_string(),
                );
            }
            let _ = db.append_audit(
                if resp.conflicts.is_empty() { "ok" } else { "warn" },
                "training_sync",
                &format!(
                    "{} pushed training batch {} -> rev {} ({} outcomes, {} conflicts)",
                    dev.device_id,
                    resp.batch_id,
                    resp.vault_revision,
                    resp.outcomes.len(),
                    resp.conflicts.len()
                ),
            );
            state.emit_event(
                "training_sync_completed",
                serde_json::json!({
                    "device_id": dev.device_id,
                    "vault_revision": resp.vault_revision,
                    "conflicts": resp.conflicts.len(),
                }),
            );
            if !resp.conflicts.is_empty() {
                state.emit_event(
                    "sync_conflict_created",
                    serde_json::json!({
                        "device_id": dev.device_id,
                        "vault_revision": resp.vault_revision,
                        "count": resp.conflicts.len(),
                    }),
                );
            }
            encode_mandatory_e2ee_v2(
                &state,
                &dev,
                &peer_pub,
                "POST",
                "/api/v1/sync/training/push",
                &resp,
            )
        }
        Err(e) => json_err(StatusCode::BAD_REQUEST, "training_push_failed", e.to_string()),
    }
}

#[derive(Deserialize)]
struct TrainingPullQuery {
    #[serde(default)]
    since_revision: i64,
}

async fn training_sync_pull(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<TrainingPullQuery>,
) -> Response {
    if state.is_paused() {
        return json_err(
            StatusCode::SERVICE_UNAVAILABLE,
            "vault_paused",
            "Vault sync is paused",
        );
    }
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }

    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };

    match pull_training_delta(&db, q.since_revision) {
        Ok(resp) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/training/pull",
            &resp,
        ),
        Err(e) => json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "training_pull_failed",
            e.to_string(),
        ),
    }
}

#[derive(Deserialize, Default)]
struct ConflictListQuery {
    #[serde(default)]
    status: Option<String>,
    #[serde(default)]
    entity_type: Option<String>,
    #[serde(default)]
    entity_id: Option<String>,
}

impl ConflictListQuery {
    fn into_filter(self) -> ConflictListFilter {
        ConflictListFilter {
            status: self.status,
            entity_type: self.entity_type,
            entity_id: self.entity_id,
        }
    }
}

async fn device_list_conflicts(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<ConflictListQuery>,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    if let Err(resp) = reject_plaintext_e2ee_headers(&headers) {
        return resp;
    }
    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };
    match list_conflicts(&db, &q.into_filter()) {
        Ok(resp) => encode_mandatory_e2ee_v2(
            &state,
            &dev,
            &peer_pub,
            "GET",
            "/api/v1/sync/conflicts",
            &resp,
        ),
        Err(e) => json_err(StatusCode::BAD_REQUEST, "conflicts_query_failed", e.to_string()),
    }
}

async fn device_resolve_conflict(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(conflict_id): Path<String>,
    body: Bytes,
) -> Response {
    let (dev, peer_pub) = match authenticate_mandatory_e2ee_device(&state, &headers) {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let path = format!("/api/v1/sync/conflicts/{conflict_id}/resolve");
    let req: ResolveConflictRequest =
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
    match resolve_conflict(
        &mut db,
        &conflict_id,
        &dev.device_id,
        dev.ecosystem.as_str(),
        &req,
    ) {
        Ok(resp) => {
            if let Some(ref td) = resp.applied_triage {
                if let Err(e) = apply_reconcile_triage_if_workouts_exist(
                    &mut db,
                    &td.ios_workout_id,
                    &td.android_workout_id,
                    &td.decision,
                ) {
                    return json_err(
                        StatusCode::INTERNAL_SERVER_ERROR,
                        "triage_reconcile_failed",
                        e.to_string(),
                    );
                }
            }
            if let Err(e) = sync_vault_to_dedupe_engine(&mut db) {
                return json_err(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "dedupe_sync_failed",
                    e.to_string(),
                );
            }
            let _ = db.append_audit(
                "info",
                "conflict",
                &format!(
                    "{} resolved conflict {} ({:?}) -> rev {}",
                    dev.device_id, conflict_id, resp.conflict.status, resp.vault_revision
                ),
            );
            state.emit_event(
                "sync_conflict_resolved",
                serde_json::json!({
                    "conflict_id": conflict_id,
                    "vault_revision": resp.vault_revision,
                    "status": resp.conflict.status,
                }),
            );
            encode_mandatory_e2ee_v2(&state, &dev, &peer_pub, "POST", &path, &resp)
        }
        Err(e) => map_resolve_error(e),
    }
}

async fn owner_list_conflicts(
    State(state): State<AppState>,
    Query(q): Query<ConflictListQuery>,
) -> impl IntoResponse {
    let Ok(db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };
    match list_conflicts(&db, &q.into_filter()) {
        Ok(resp) => Json(resp).into_response(),
        Err(e) => json_err(StatusCode::BAD_REQUEST, "conflicts_query_failed", e.to_string()),
    }
}

async fn owner_resolve_conflict(
    State(state): State<AppState>,
    Path(conflict_id): Path<String>,
    Json(req): Json<ResolveConflictRequest>,
) -> impl IntoResponse {
    let Ok(mut db) = state.db.lock() else {
        return json_err(
            StatusCode::INTERNAL_SERVER_ERROR,
            "lock_error",
            "DB lock failed",
        );
    };
    match resolve_conflict(&mut db, &conflict_id, "vault_owner", "vault", &req) {
        Ok(resp) => {
            if let Some(ref td) = resp.applied_triage {
                if let Err(e) = apply_reconcile_triage_if_workouts_exist(
                    &mut db,
                    &td.ios_workout_id,
                    &td.android_workout_id,
                    &td.decision,
                ) {
                    return json_err(
                        StatusCode::INTERNAL_SERVER_ERROR,
                        "triage_reconcile_failed",
                        e.to_string(),
                    );
                }
            }
            if let Err(e) = sync_vault_to_dedupe_engine(&mut db) {
                return json_err(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "dedupe_sync_failed",
                    e.to_string(),
                );
            }
            let _ = db.append_audit(
                "info",
                "conflict",
                &format!(
                    "Owner resolved conflict {} ({:?}) -> rev {}",
                    conflict_id, resp.conflict.status, resp.vault_revision
                ),
            );
            state.emit_event(
                "sync_conflict_resolved",
                serde_json::json!({
                    "conflict_id": conflict_id,
                    "vault_revision": resp.vault_revision,
                    "status": resp.conflict.status,
                }),
            );
            Json(resp).into_response()
        }
        Err(e) => map_resolve_error(e),
    }
}
