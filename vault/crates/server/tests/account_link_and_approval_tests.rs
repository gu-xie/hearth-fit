//! Integration tests for Mac vault Google account linking, local confirmation, phone enrollment
//! approval/denial/expiry, paired-phone v2 E2EE delegated approval/revocation, offline revocation
//! and retry drain, existing-phone upgrade (0 duplicates), vault replacement, unlink, sign-out
//! everywhere, and LAN-only / manual 5-minute fallback (issue #69 spec §8 & §13, aligned with
//! `docs/ACCOUNT_API.md`).

use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::{HeaderMap, Method, Request, StatusCode};
use axum::routing::{get, post};
use axum::{Json, Router};
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use chrono::{Duration, Utc};
use http_body_util::BodyExt;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::types::RouteStatus;
use pulsebridge_reconcile::engine::{PushBatchRequest, PushWorkout};
use pulsebridge_server::account::{
    compute_enrollment_matching_code, open_enrollment_on_phone, open_enrollment_wire_on_phone,
    AccountCredentialStore, AccountError, AccountLinkPhase, InMemoryCredentialStore,
    IncomingEnrollmentRequest,
};
use pulsebridge_server::control_plane::SealedEnrollmentWire;
use pulsebridge_server::{build_router, AppState};
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};
use tokio::net::TcpListener;
use tower::ServiceExt;

#[derive(Default)]
struct MockControlPlaneState {
    registrations: Vec<Value>,
    heartbeat: Value,
    vault_revoked: bool,
    vault_id: String,
    vault_token: String,
    google_sub: String,
    email: String,
    pending_requests_to_serve: Vec<Value>,
    pending_revocations_to_serve: Vec<Value>,
    approvals_received: Vec<Value>,
    denials_received: Vec<Value>,
    revocations_received: Vec<Value>,
    revocation_acks_received: Vec<String>,
    unlink_calls: usize,
    logout_everywhere_calls: usize,
}

fn check_vault_bearer(st: &MockControlPlaneState, headers: &HeaderMap) -> Result<(), (StatusCode, Json<Value>)> {
    if st.vault_revoked {
        // Match PR #75 `requireVaultBearer` exact error envelope on revoked/replaced vault token.
        return Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({ "code": "vault_auth_required", "error": "invalid or revoked vault bearer token" })),
        ));
    }
    let auth = headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    if auth != format!("Bearer {}", st.vault_token) {
        return Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({ "code": "vault_auth_required", "error": "Invalid vault token" })),
        ));
    }
    Ok(())
}

async fn spawn_mock_control_plane(
    mock_state: Arc<Mutex<MockControlPlaneState>>,
) -> (String, tokio::task::JoinHandle<()>) {
    let app = Router::new()
        .route(
            "/api/v1/vaults/register",
            post(|State(st): State<Arc<Mutex<MockControlPlaneState>>>, Json(body): Json<Value>| async move {
                let mut g = st.lock().unwrap();
                g.registrations.push(body);
                Json(json!({
                    "status": "linked", "vault_token": g.vault_token, "vault": { "id": g.vault_id },
                    "account": { "google_sub": g.google_sub, "email": g.email }
                }))
            }),
        )
        .route(
            "/api/v1/vaults/self/heartbeat",
            post(|State(st): State<Arc<Mutex<MockControlPlaneState>>>, headers: HeaderMap, Json(body): Json<Value>| async move {
                let mut g = st.lock().unwrap();
                g.heartbeat = body;
                if let Err(err) = check_vault_bearer(&g, &headers) {
                    return err;
                }
                (
                    StatusCode::OK,
                    Json(json!({
                        "ok": true,
                        "vault_id": g.vault_id,
                        "account": {
                            "user_id": "usr-test-001",
                            "google_sub": g.google_sub,
                            "email": g.email,
                        },
                        "progress": {"completed":10,"total":50,"finished":false},
                        "pending_approval_count": g.pending_requests_to_serve.len(),
                        "pending_revocation_count": g.pending_revocations_to_serve.len(),
                    })),
                )
            }),
        )
        .route(
            "/api/v1/vaults/self/approval-requests",
            get(|State(st): State<Arc<Mutex<MockControlPlaneState>>>, headers: HeaderMap| async move {
                let g = st.lock().unwrap();
                if let Err(err) = check_vault_bearer(&g, &headers) {
                    return err;
                }
                (
                    StatusCode::OK,
                    Json(json!({ "requests": g.pending_requests_to_serve })),
                )
            }),
        )
        .route(
            "/api/v1/vaults/self/approval-requests/{request_id}/approve",
            post(
                |State(st): State<Arc<Mutex<MockControlPlaneState>>>,
                 headers: HeaderMap,
                 Path(_request_id): Path<String>,
                 Json(body): Json<Value>| async move {
                    let mut g = st.lock().unwrap();
                    if let Err(err) = check_vault_bearer(&g, &headers) {
                        return err;
                    }
                    // Enforce docs/ACCOUNT_API.md §6.4: reject raw device_token field.
                    if body.get("device_token").is_some() {
                        return (
                            StatusCode::BAD_REQUEST,
                            Json(json!({ "code": "raw_token_forbidden", "error": "raw device_token forbidden" })),
                        );
                    }
                    g.approvals_received.push(body);
                    (StatusCode::OK, Json(json!({ "ok": true, "status": "approved" })))
                },
            ),
        )
        .route(
            "/api/v1/vaults/self/approval-requests/{request_id}/deny",
            post(
                |State(st): State<Arc<Mutex<MockControlPlaneState>>>,
                 headers: HeaderMap,
                 Path(_request_id): Path<String>,
                 Json(body): Json<Value>| async move {
                    let mut g = st.lock().unwrap();
                    if let Err(err) = check_vault_bearer(&g, &headers) {
                        return err;
                    }
                    g.denials_received.push(body);
                    (StatusCode::OK, Json(json!({ "ok": true, "status": "denied" })))
                },
            ),
        )
        .route(
            "/api/v1/vaults/self/devices/{device_id}/revoked",
            post(
                |State(st): State<Arc<Mutex<MockControlPlaneState>>>,
                 headers: HeaderMap,
                 Path(_device_id): Path<String>,
                 Json(body): Json<Value>| async move {
                    let mut g = st.lock().unwrap();
                    if let Err(err) = check_vault_bearer(&g, &headers) {
                        return err;
                    }
                    g.revocations_received.push(body);
                    (StatusCode::OK, Json(json!({ "ok": true, "revoked_sessions": 1 })))
                },
            ),
        )
        .route(
            "/api/v1/vaults/self/revocations",
            get(|State(st): State<Arc<Mutex<MockControlPlaneState>>>, headers: HeaderMap| async move {
                let g = st.lock().unwrap();
                if let Err(err) = check_vault_bearer(&g, &headers) {
                    return err;
                }
                (
                    StatusCode::OK,
                    Json(json!({ "revocations": g.pending_revocations_to_serve })),
                )
            }),
        )
        .route(
            "/api/v1/vaults/self/revocations/{device_id}/ack",
            post(
                |State(st): State<Arc<Mutex<MockControlPlaneState>>>,
                 headers: HeaderMap,
                 Path(device_id): Path<String>,
                 Json(_body): Json<Value>| async move {
                    let mut g = st.lock().unwrap();
                    if let Err(err) = check_vault_bearer(&g, &headers) {
                        return err;
                    }
                    g.revocation_acks_received.push(device_id);
                    (StatusCode::OK, Json(json!({ "ok": true })))
                },
            ),
        )
        .route(
            "/api/v1/vaults/self/unlink",
            post(|State(st): State<Arc<Mutex<MockControlPlaneState>>>, headers: HeaderMap, Json(_body): Json<Value>| async move {
                let mut g = st.lock().unwrap();
                if let Err(err) = check_vault_bearer(&g, &headers) {
                    return err;
                }
                g.unlink_calls += 1;
                (StatusCode::OK, Json(json!({ "ok": true })))
            }),
        )
        .route(
            "/api/v1/auth/logout-everywhere",
            post(|State(st): State<Arc<Mutex<MockControlPlaneState>>>, headers: HeaderMap, Json(body): Json<Value>| async move {
                let mut g = st.lock().unwrap();
                if let Err(err) = check_vault_bearer(&g, &headers) {
                    return err;
                }
                assert_eq!(body["confirm"], true);
                g.logout_everywhere_calls += 1;
                (StatusCode::OK, Json(json!({ "ok": true, "revoked_sessions": 2, "revoked_devices": 1 })))
            }),
        )
        .with_state(mock_state);

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let handle = tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    (format!("http://{addr}"), handle)
}

fn default_mock_state() -> Arc<Mutex<MockControlPlaneState>> {
    Arc::new(Mutex::new(MockControlPlaneState {
        vault_revoked: false,
        vault_id: "vault-primary-01".to_string(),
        vault_token: "test-vault-cred-aaaa".to_string(),
        google_sub: "google-sub-test-001".to_string(),
        email: "owner@example.com".to_string(),
        ..Default::default()
    }))
}

fn make_test_state(control_plane_url: String, lan_only: bool) -> (AppState, Arc<InMemoryCredentialStore>) {
    let key = MasterKey::from_bytes([0x33u8; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let cred_store = Arc::new(InMemoryCredentialStore::new());
    let state = AppState::with_account_config(
        db,
        &key,
        None,
        None,
        false,
        cred_store.clone(),
        control_plane_url,
        "Mac mini Synthetic Vault".to_string(),
        lan_only,
    )
    .unwrap();
    (state, cred_store)
}

async fn read_json(resp: axum::response::Response) -> Value {
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    serde_json::from_slice(&bytes).unwrap()
}

async fn owner_post(app: &Router, owner_tok: &str, uri: &str, body: Value) -> (StatusCode, Value) {
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(uri)
                .header("authorization", format!("Bearer {owner_tok}"))
                .header("content-type", "application/json")
                .body(Body::from(body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    (status, read_json(resp).await)
}

async fn owner_get(app: &Router, owner_tok: &str, uri: &str) -> (StatusCode, Value) {
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(uri)
                .header("authorization", format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    (status, read_json(resp).await)
}

#[test]
fn connection_changes_refresh_the_tray_without_restarting_tunnels() {
    let (state, _) = make_test_state("http://127.0.0.1:8787".into(), false);
    let tunnel = state.account.subscribe_tunnel_signal();
    let mut tray = state.account.subscribe_connection_status();
    let agent = state.account.clone();
    assert_eq!(state.account.connection_status(), "disconnected");
    for status in ["connected", "reconnecting", "connected", "disconnected"] {
        agent.set_connection_status(status);
        assert!(tray.has_changed().unwrap());
        assert_eq!(tray.borrow_and_update().as_str(), status);
        assert_eq!(state.account.status().unwrap().control_plane_connection, status);
        agent.set_connection_status(status);
        assert!(!tray.has_changed().unwrap());
        assert!(!tunnel.has_changed().unwrap());
    }
    drop(tray);
    agent.set_connection_status("connected");
    assert_eq!(state.account.connection_status(), "connected");
}

#[tokio::test]
async fn cancelling_google_sign_in_retires_the_attempt() {
    let (state, _) = make_test_state("http://127.0.0.1:8787".into(), false);
    let previous = state.account.start_google_sign_in(false).await.unwrap();
    state.account.cancel_google_sign_in();
    assert!(state.account.pending_google_url().is_none());
    let next = state.account.start_google_sign_in(false).await.unwrap();
    assert_ne!(previous, next);
    tokio::task::yield_now().await;
    assert_eq!(state.account.pending_google_url(), Some(next));
    assert_eq!(state.account.status().unwrap().phase, AccountLinkPhase::Unlinked);
    assert!(state.account.desired_tunnel_config().unwrap().is_none());
    state.account.cancel_google_sign_in();
}

fn restore_legacy_link(
    state: &AppState,
    credentials: &InMemoryCredentialStore,
    mock: &Arc<Mutex<MockControlPlaneState>>,
    confirmed: bool,
) {
    // An encrypted 0.2.1 link survives even though its old registration routes are gone.
    let g = mock.lock().unwrap();
    credentials.save_account_link_token(&g.vault_token).unwrap();
    state.vault.set("account.link_state", &json!({
        "phase":"awaiting_local_confirmation",
        "linked":{
            "vault_id":g.vault_id, "google_sub":g.google_sub, "email":g.email,
            "linked_at": Utc::now().to_rfc3339(), "local_confirmed":false,
            "auto_phone_requests_enabled":false
        }
    }).to_string()).unwrap();
    if confirmed {
        let linked = state.account.confirm_local_link(Some(&g.google_sub), Some(&g.email)).unwrap();
        assert!(linked.local_confirmed && linked.auto_phone_requests_enabled);
    }
}

#[tokio::test]
async fn discovery_heartbeat_and_status_complete_while_the_writer_is_held() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("vault.db");
    let key = MasterKey::from_bytes([33; 32]);
    let db = Database::open_file(&path, &key).unwrap();
    let mock = default_mock_state();
    let (url, server) = spawn_mock_control_plane(mock.clone()).await;
    let credentials = Arc::new(InMemoryCredentialStore::new());
    let state = AppState::with_account_config(
        db, &key, Some(path), None, false, credentials.clone(),
        url, "Test Mac".into(), false,
    ).unwrap();
    restore_legacy_link(&state, &credentials, &mock, true);
    let writer = state.db.clone();
    let (started, ready) = tokio::sync::oneshot::channel();
    let (release, wait) = std::sync::mpsc::channel();
    let held = tokio::task::spawn_blocking(move || {
        let _db = writer.lock().unwrap();
        started.send(()).unwrap();
        wait.recv_timeout(std::time::Duration::from_secs(5)).is_ok()
    });
    ready.await.unwrap();
    state.account.sync_with_control_plane_once().await.unwrap();
    assert!(mock.lock().unwrap().heartbeat.is_object());
    let status = state.account.status().unwrap();
    assert_eq!(status.progress.unwrap().completed, 10);
    release.send(()).unwrap();
    assert!(held.await.unwrap());
    server.abort();
}

fn sample_push_batch(batch_id: &str, origin_id: &str) -> PushBatchRequest {
    PushBatchRequest {
        batch_id: batch_id.to_string(),
        pushed_at: "2026-12-30T21:00:00Z".to_string(),
        activity_samples: vec![],
        workouts: vec![PushWorkout {
            origin_record_id: origin_id.to_string(),
            device_id: "watch_synthetic".to_string(),
            raw_activity_type: "running".to_string(),
            is_indoor: false,
            title: "Synthetic Run".to_string(),
            start_time: "2026-12-30T20:00:00Z".to_string(),
            end_time: "2026-12-30T20:30:00Z".to_string(),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            elapsed_duration_sec: 1800,
            active_duration_sec: 1800,
            reported_distance_m: Some(5000.0),
            gps_distance_m: None,
            active_calories_kcal: Some(320.0),
            total_calories_kcal: Some(360.0),
            avg_hr_bpm: Some(148.0),
            max_hr_bpm: Some(170.0),
            elevation_gain_m: None,
            route_status: RouteStatus::None,
            route_revision: 0,
            source_revision: 1,
            hr_samples: vec![],
            gps_points: vec![],
            pause_intervals: vec![],
            originating_app: None,
            device_kind: None,
        }],
        deletions: vec![],
    }
}

#[tokio::test]
async fn mac_vault_link_local_confirmation_gate_and_sealed_phone_approval() {
    let mock_state = default_mock_state();
    let (cp_url, cp_handle) = spawn_mock_control_plane(mock_state.clone()).await;
    let (state, cred_store) = make_test_state(cp_url, false);
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let app = build_router(state.clone());

    restore_legacy_link(&state, &cred_store, &mock_state, false);

    // Link credential is stored securely in credential store (macOS Keychain in production) and NEVER leaked in status JSON.
    assert_eq!(
        cred_store.load_account_link_token().unwrap().unwrap().as_str(),
        "test-vault-cred-aaaa"
    );
    let (st, status_before_confirm) = owner_get(&app, &owner_tok, "/api/v1/account/status").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(status_before_confirm["phase"], "awaiting_local_confirmation");
    assert!(!status_before_confirm.to_string().contains("test-vault-cred-aaaa"));
    assert!(!status_before_confirm.to_string().contains("test-poll-aaaa"));

    // Local confirmation is still required for requests received by the account service.
    let phone_kp = E2eeKeypair::generate();
    let phone_pub_b64 = BASE64.encode(phone_kp.public_bytes());
    let enroll_req = json!({
        "request_id": "req-phone-1",
        "device_id": "iphone_new_1",
        "platform": "ios",
        "display_name": "Synthetic iPhone",
        "device_pubkey_x25519": phone_pub_b64,
        "account_sub": "google-sub-test-001",
        "session_id": "sess-phone-1"
    });
    assert!(matches!(
        state.account.receive_enrollment_request(serde_json::from_value(enroll_req.clone()).unwrap()),
        Err(AccountError::LocalConfirmationRequired)
    ));

    // 3. Confirm account locally on Mac -> activates automatic phone requests.
    let (st, _) = owner_post(
        &app,
        &owner_tok,
        "/api/v1/account/confirm",
        json!({ "expected_email": "owner@example.com" }),
    )
    .await;
    assert_eq!(st, StatusCode::OK);

    // 4. Matching key code checks (spec criterion 8 & docs/ACCOUNT_API.md §2.2):
    //    deterministic, same across base64/hex, changes when either key or request changes.
    let expected_code = compute_enrollment_matching_code(
        "req-phone-1",
        "iphone_new_1",
        &phone_pub_b64,
        &vault_pub,
    )
    .unwrap();
    let other_phone_kp = E2eeKeypair::generate();
    let other_vault_kp = E2eeKeypair::generate();
    assert_ne!(
        expected_code,
        compute_enrollment_matching_code(
            "req-phone-1",
            "iphone_new_1",
            &other_phone_kp.public_hex(),
            &vault_pub
        )
        .unwrap()
    );
    assert_ne!(
        expected_code,
        compute_enrollment_matching_code(
            "req-phone-1",
            "iphone_new_1",
            &phone_kp.public_hex(),
            &other_vault_kp.public_hex()
        )
        .unwrap()
    );
    assert_ne!(
        expected_code,
        compute_enrollment_matching_code(
            "req-phone-2",
            "iphone_new_1",
            &phone_kp.public_hex(),
            &vault_pub
        )
        .unwrap()
    );

    // 5. Outbound HTTPS sync pulls pending approval request from control plane and computes match_code locally!
    mock_state.lock().unwrap().pending_requests_to_serve.push(json!({
        "request_id": "req-phone-1",
        "device_id": "iphone_new_1",
        "ecosystem": "ios",
        "display_name": "Synthetic iPhone",
        "device_pubkey_x25519": phone_pub_b64,
        // Intentionally tamper control-plane match_code to prove Mac vault NEVER trusts control plane's match_code!
        "match_code": "000-000",
        "expires_at": (Utc::now() + Duration::minutes(10)).to_rfc3339()
    }));
    let sync_summary = state.account.sync_with_control_plane_once().await.unwrap();
    assert_eq!(sync_summary.new_approval_requests, 1);

    let status_pending = state.account.status().unwrap();
    let progress = status_pending.progress.unwrap();
    assert_eq!((progress.completed, progress.total), (10, 50));
    assert_eq!(status_pending.pending_enrollments.len(), 1);
    assert_eq!(status_pending.pending_enrollments[0].matching_code, expected_code);

    // Before approval, zero devices are enrolled.
    let (_, devs_before) = owner_get(&app, &owner_tok, "/api/v1/devices").await;
    assert_eq!(devs_before["devices"].as_array().unwrap().len(), 0);

    // Neither owner-authorized intake nor a matching code can authorize a new phone.
    for (path, body) in [
        ("/api/v1/account/enrollments/request", enroll_req),
        ("/api/v1/account/enrollments/req-phone-1/approve", json!({ "matching_code": expected_code })),
    ] {
        let (status, refused) = owner_post(&app, &owner_tok, path, body).await;
        assert_eq!(status, StatusCode::GONE);
        assert_eq!(refused["code"], "manual_pairing_retired");
        assert!(refused.get("sealed_enrollment").is_none());
    }
    assert!(mock_state.lock().unwrap().approvals_received.is_empty());
    assert_eq!(owner_get(&app, &owner_tok, "/api/v1/devices").await.1, devs_before);

    // The live same-account poll can still complete the enrollment.
    {
        let mut mock = mock_state.lock().unwrap();
        let request = &mut mock.pending_requests_to_serve[0];
        request["auto_approve"] = json!(true);
        request["account_sub"] = json!("google-sub-test-001");
        request["session_id"] = json!("sess-phone-1");
    }
    let sync = state.account.sync_with_control_plane_once().await.unwrap();
    assert_eq!(sync.linked_phones, ["iphone_new_1"]);

    // Verify control plane received ONLY the SealedEnrollmentWire (0 raw device tokens!).
    let approvals = mock_state.lock().unwrap().approvals_received.clone();
    assert_eq!(approvals.len(), 1);
    let cp_report = &approvals[0];
    assert_eq!(cp_report["approved_by"], "vault");
    let wire_env: SealedEnrollmentWire =
        serde_json::from_value(cp_report["sealed_enrollment"].clone()).unwrap();

    // Phone opens the sealed enrollment wire envelope and verifies vault pubkey.
    let opened = open_enrollment_wire_on_phone(
        &phone_kp,
        &vault_pub,
        "req-phone-1",
        "iphone_new_1",
        &wire_env,
    )
    .expect("phone must open sealed wire enrollment");
    assert_eq!(opened.device_id, "iphone_new_1");
    assert_eq!(opened.vault_pubkey_x25519, vault_pub);
    assert_eq!(opened.matching_code, expected_code);
    assert!(
        !cp_report.to_string().contains(&opened.device_token),
        "raw device token must NEVER appear in control plane traffic"
    );

    // Retryable completion lookup (spec §12) returns identical sealed result without duplicating the device.
    let retry_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/account/enrollments/req-phone-1/result")
                .header("x-hearthfit-vault-link-token", "test-vault-cred-aaaa")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "device_pubkey_x25519": phone_pub_b64 }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(retry_resp.status(), StatusCode::OK);
    let retry_json = read_json(retry_resp).await;
    assert_eq!(retry_json["status"], "approved");

    // Phone immediately syncs over relayed v2 E2EE using its unsealed device token.
    let push_req = sample_push_batch("batch-account-1", "hk-run-1");
    let env = seal_authenticated_envelope(
        &phone_kp,
        &vault_pub,
        "iphone_new_1",
        "POST",
        "/api/v1/sync/push",
        &serde_json::to_vec(&push_req).unwrap(),
    )
    .unwrap();
    let sync_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {}", opened.device_token))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(serde_json::to_vec(&env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(sync_resp.status(), StatusCode::OK);

    cp_handle.abort();
}

#[tokio::test]
async fn enrollment_deny_and_expire_enroll_nothing() {
    let mock_state = default_mock_state();
    let (cp_url, cp_handle) = spawn_mock_control_plane(mock_state.clone()).await;
    let (state, cred_store) = make_test_state(cp_url, false);
    let owner_tok = state.owner_token.clone();
    let app = build_router(state.clone());

    restore_legacy_link(&state, &cred_store, &mock_state, true);

    // 3. Denied enrollment request enrolls nothing.
    let denied_phone_kp = E2eeKeypair::generate();
    state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-deny-1".to_string(),
            device_id: "pixel_denied".to_string(),
            platform: "android".to_string(),
            display_name: "Denied Pixel".to_string(),
            watch_name: None,
            device_pubkey_x25519: denied_phone_kp.public_hex(),
            account_sub: "google-sub-test-001".to_string(),
            session_id: Some("sess-deny-1".to_string()),
            expires_at: None,
        })
        .unwrap();

    let (st, deny_json) = owner_post(
        &app,
        &owner_tok,
        "/api/v1/account/enrollments/req-deny-1/deny",
        json!({ "reason": "owner_denied" }),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(deny_json["control_plane_notified"], true);
    assert_eq!(mock_state.lock().unwrap().denials_received.len(), 1);

    // The account service must also reject an already denied request.
    assert!(matches!(
        state.account.approve_enrollment("req-deny-1", None, "account").await,
        Err(AccountError::EnrollmentAlreadyDecided(_))
    ));
    let (_, devs) = owner_get(&app, &owner_tok, "/api/v1/devices").await;
    assert_eq!(devs["devices"].as_array().unwrap().len(), 0);

    // 4. Expired enrollment request (after 10 minutes) enrolls nothing!
    let exp_phone_kp = E2eeKeypair::generate();
    let t0 = Utc::now();
    state
        .account
        .receive_enrollment_request_at(
            IncomingEnrollmentRequest {
                request_id: "req-expire-1".to_string(),
                device_id: "pixel_expired".to_string(),
                platform: "android".to_string(),
                display_name: "Expired Pixel".to_string(),
                watch_name: None,
                device_pubkey_x25519: exp_phone_kp.public_hex(),
                account_sub: "google-sub-test-001".to_string(),
                session_id: None,
                expires_at: None,
            },
            t0,
        )
        .unwrap();

    let exp_err = state
        .account
        .approve_enrollment_at("req-expire-1", None, "mac_vault", t0 + Duration::minutes(11))
        .await
        .expect_err("expired enrollment must fail");
    assert!(matches!(exp_err, AccountError::EnrollmentExpired));

    let (_, devs_after_exp) = owner_get(&app, &owner_tok, "/api/v1/devices").await;
    assert_eq!(devs_after_exp["devices"].as_array().unwrap().len(), 0);

    cp_handle.abort();
}

#[tokio::test]
async fn paired_phone_cannot_enroll_a_peer_but_can_still_revoke_it() {
    let mock_state = default_mock_state();
    let (cp_url, cp_handle) = spawn_mock_control_plane(mock_state.clone()).await;
    let (state, cred_store) = make_test_state(cp_url, false);
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let app = build_router(state.clone());

    // Pair Phone 1 (approver) via manual pairing.
    let (_, init_json) = owner_post(&app, &owner_tok, "/api/v1/devices/pair/init", json!({})).await;
    let phone1_kp = E2eeKeypair::generate();
    let comp_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "code": init_json["code"],
                        "device_id": "iphone_primary",
                        "ecosystem": "ios",
                        "display_name": "Primary iPhone",
                        "device_pubkey_x25519": phone1_kp.public_hex()
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(comp_resp.status(), StatusCode::OK);
    let phone1_token = read_json(comp_resp).await["device_token"]
        .as_str()
        .unwrap()
        .to_string();

    restore_legacy_link(&state, &cred_store, &mock_state, true);

    // New Phone 2 requests enrollment.
    let phone2_kp = E2eeKeypair::generate();
    let intake = state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-phone-2".to_string(),
            device_id: "iphone_duo_2".to_string(),
            platform: "iphone_duo".to_string(),
            display_name: "iPhone Duo".to_string(),
            watch_name: None,
            device_pubkey_x25519: phone2_kp.public_hex(),
            account_sub: "google-sub-test-001".to_string(),
            session_id: Some("sess-duo-2".to_string()),
            expires_at: None,
        })
        .unwrap();
    let matching_code = match intake {
        pulsebridge_server::account::EnrollmentIntakeOutcome::Pending { matching_code, .. } => {
            matching_code
        }
        other => panic!("expected Pending, got {other:?}"),
    };

    let decision_path = "/api/v1/sync/account/enrollments/req-phone-2/decision";
    let decision_body = json!({
        "decision": "approve",
        "matching_code": matching_code
    });

    // 1. Plaintext control-plane request WITHOUT v2 E2EE signature MUST be rejected (415).
    let plain_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(decision_path)
                .header("authorization", format!("Bearer {phone1_token}"))
                .header("content-type", "application/json")
                .body(Body::from(decision_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(plain_resp.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);

    // 2. Forged v2 E2EE envelope signed by a rogue key MUST fail authentication (400).
    let rogue_kp = E2eeKeypair::generate();
    let forged_env = seal_authenticated_envelope(
        &rogue_kp,
        &vault_pub,
        "iphone_primary",
        "POST",
        decision_path,
        &serde_json::to_vec(&decision_body).unwrap(),
    )
    .unwrap();
    let forged_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(decision_path)
                .header("authorization", format!("Bearer {phone1_token}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .body(Body::from(serde_json::to_vec(&forged_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(forged_resp.status(), StatusCode::BAD_REQUEST);

    // 3. Even an authentic decision from an existing phone cannot mint a token.
    let valid_env = seal_authenticated_envelope(
        &phone1_kp,
        &vault_pub,
        "iphone_primary",
        "POST",
        decision_path,
        &serde_json::to_vec(&decision_body).unwrap(),
    )
    .unwrap();
    let refused = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(decision_path)
                .header("authorization", format!("Bearer {phone1_token}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .body(Body::from(serde_json::to_vec(&valid_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(refused.status(), StatusCode::GONE);
    assert_eq!(read_json(refused).await["code"], "manual_pairing_retired");
    assert!(mock_state.lock().unwrap().approvals_received.is_empty());

    mock_state.lock().unwrap().pending_requests_to_serve.push(json!({
        "request_id": "req-phone-2", "device_id": "iphone_duo_2",
        "ecosystem": "ios", "display_name": "iPhone Duo",
        "device_pubkey_x25519": phone2_kp.public_hex(),
        "auto_approve": true, "account_sub": "google-sub-test-001", "session_id": "sess-duo-2",
        "expires_at": (Utc::now() + Duration::minutes(2)).to_rfc3339()
    }));
    let sync = state.account.sync_with_control_plane_once().await.unwrap();
    assert_eq!(sync.linked_phones, ["iphone_duo_2"]);

    // 4. Paired Phone 1 can also revoke Phone 2 remotely via v2 E2EE (spec §8.4).
    let revoke_path = "/api/v1/sync/account/devices/iphone_duo_2/revoke";
    let revoke_env = seal_authenticated_envelope(
        &phone1_kp,
        &vault_pub,
        "iphone_primary",
        "POST",
        revoke_path,
        br#"{"reason":"lost_phone"}"#,
    )
    .unwrap();
    let rev_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(revoke_path)
                .header("authorization", format!("Bearer {phone1_token}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .body(Body::from(serde_json::to_vec(&revoke_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(rev_resp.status(), StatusCode::OK);

    cp_handle.abort();
}

#[tokio::test]
async fn revoke_works_locally_when_control_plane_offline_and_drains_on_reconnect() {
    let mock_state = default_mock_state();
    let (cp_url, cp_handle) = spawn_mock_control_plane(mock_state.clone()).await;
    let (state, cred_store) = make_test_state(cp_url, false);
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let app = build_router(state.clone());

    restore_legacy_link(&state, &cred_store, &mock_state, true);

    let phone_kp = E2eeKeypair::generate();
    state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-offline-rev".to_string(),
            device_id: "pixel_offline_rev".to_string(),
            platform: "android".to_string(),
            display_name: "Pixel Offline Test".to_string(),
            watch_name: None,
            device_pubkey_x25519: phone_kp.public_hex(),
            account_sub: "google-sub-test-001".to_string(),
            session_id: Some("sess-pixel-9".to_string()),
            expires_at: None,
        })
        .unwrap();
    let approved = state
        .account
        .approve_enrollment("req-offline-rev", None, "mac_vault")
        .await
        .unwrap();
    let opened =
        open_enrollment_on_phone(&phone_kp, &vault_pub, "req-offline-rev", &approved.sealed_enrollment)
            .unwrap();

    // Shut down control plane and point to an unreachable closed port (simulating offline!).
    cp_handle.abort();
    let dead_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let dead_addr = dead_listener.local_addr().unwrap();
    drop(dead_listener);
    state
        .account
        .set_control_plane_url(format!("http://{dead_addr}"));

    // Revoke phone while control plane is offline -> MUST succeed locally and queue retry!
    let (st, rev_json) = owner_post(
        &app,
        &owner_tok,
        "/api/v1/devices/pixel_offline_rev/revoke",
        json!({}),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(rev_json["ok"], true);
    assert_eq!(rev_json["was_account_linked"], true);
    assert_eq!(rev_json["control_plane_notified"], false);
    assert_eq!(rev_json["queued_for_retry"], true);
    assert_eq!(state.account.status().unwrap().pending_revocations_count, 1);

    // Revoked phone's very next sync MUST immediately fail with 403 device_revoked!
    let blocked = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/pull?after_seq=0")
                .header("authorization", format!("Bearer {}", opened.device_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(blocked.status(), StatusCode::FORBIDDEN);

    // After revocation, signing in again MUST require a new approval (NEVER auto-enroll!).
    let re_intake = state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-re-enroll-after-revoke".to_string(),
            device_id: "pixel_offline_rev".to_string(),
            platform: "android".to_string(),
            display_name: "Pixel Offline Test".to_string(),
            watch_name: None,
            device_pubkey_x25519: phone_kp.public_hex(),
            account_sub: "google-sub-test-001".to_string(),
            session_id: Some("sess-pixel-10".to_string()),
            expires_at: None,
        })
        .unwrap();
    assert!(matches!(
        re_intake,
        pulsebridge_server::account::EnrollmentIntakeOutcome::Pending { .. }
    ));

    // Control plane comes back online -> sync drains queued revocation!
    let (cp_url2, cp_handle2) = spawn_mock_control_plane(mock_state.clone()).await;
    state.account.set_control_plane_url(cp_url2);
    let sync = state.account.sync_with_control_plane_once().await.unwrap();
    assert_eq!(sync.drained_local_revocations, 1);
    assert_eq!(state.account.status().unwrap().pending_revocations_count, 0);
    let revocations = mock_state.lock().unwrap().revocations_received.clone();
    assert_eq!(revocations.len(), 1);
    assert_eq!(revocations[0]["device_id"], "pixel_offline_rev");
    assert_eq!(revocations[0]["session_id"], "sess-pixel-9");

    cp_handle2.abort();
}

#[tokio::test]
async fn legacy_claims_are_gone_and_an_unreadable_link_never_allows_pairing() {
    let (state, _) = make_test_state("http://127.0.0.1:8787".into(), false);
    let app = build_router(state.clone());
    for path in ["/vault/pair?code=ABCD-2345", "/vault/pair/claim"] {
        let (status, body) = owner_get(&app, &state.owner_token, path).await;
        assert_eq!(status, StatusCode::GONE);
        assert_eq!(body["code"], "manual_pairing_retired");
    }
    for path in ["/api/v1/account/link/init", "/api/v1/account/link/poll"] {
        let (status, body) = owner_post(&app, &state.owner_token, path, json!({})).await;
        assert_eq!(status, StatusCode::GONE);
        assert_eq!(body["code"], "manual_pairing_retired");
    }
    state.vault.set("account.link_state", "invalid").unwrap();
    let (status, body) = owner_post(&app, &state.owner_token, "/api/v1/devices/pair/init", json!({})).await;
    assert_eq!(status, StatusCode::INTERNAL_SERVER_ERROR);
    assert_eq!(body["code"], "link_state_unavailable");
}

#[tokio::test]
async fn existing_paired_phone_upgrade_preserves_sync_and_retires_manual_pairing() {
    let mock_state = default_mock_state();
    let (cp_url, cp_handle) = spawn_mock_control_plane(mock_state.clone()).await;
    let (state, cred_store) = make_test_state(cp_url, false);
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let app = build_router(state.clone());

    // 1. Pair an existing phone BEFORE Google account linking using the legacy 5-minute manual code.
    let (_, init_json) = owner_post(&app, &owner_tok, "/api/v1/devices/pair/init", json!({})).await;
    let existing_kp = E2eeKeypair::generate();
    let comp_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "code": init_json["code"],
                        "device_id": "iphone_legacy_1",
                        "ecosystem": "ios",
                        "display_name": "Existing Paired iPhone",
                        "device_pubkey_x25519": existing_kp.public_hex()
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(comp_resp.status(), StatusCode::OK);
    let existing_token = read_json(comp_resp).await["device_token"]
        .as_str()
        .unwrap()
        .to_string();

    // Push a workout before upgrade so we verify zero data loss.
    let push1 = sample_push_batch("legacy-batch-1", "hk-legacy-1");
    let env1 = seal_authenticated_envelope(
        &existing_kp,
        &vault_pub,
        "iphone_legacy_1",
        "POST",
        "/api/v1/sync/push",
        &serde_json::to_vec(&push1).unwrap(),
    )
    .unwrap();
    let p1_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {existing_token}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(serde_json::to_vec(&env1).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(p1_resp.status(), StatusCode::OK);

    // Hold a real, unexpired code across the transition. Refusing only init
    // would still let this phone join after the Google handoff.
    let init = "/api/v1/devices/pair/init";
    let (status, pending) = owner_post(&app, &owner_tok, init, json!({})).await;
    assert_eq!(status, StatusCode::OK);
    restore_legacy_link(&state, &cred_store, &mock_state, true);

    let (status, refused) = owner_post(&app, &owner_tok, init, json!({})).await;
    assert_eq!(status, StatusCode::GONE);
    assert_eq!(refused["code"], "manual_pairing_retired");
    assert!(refused.get("vault_pubkey_x25519").is_none());
    let completion = app.clone().oneshot(
        Request::post("/api/v1/devices/pair/complete")
            .header("content-type", "application/json")
            .body(Body::from(json!({
                "code": pending["code"],
                "device_id": "new_phone",
                "ecosystem": "ios",
                "display_name": "New Phone",
                "device_pubkey_x25519": E2eeKeypair::generate().public_hex()
            }).to_string())).unwrap(),
    ).await.unwrap();
    assert_eq!(completion.status(), StatusCode::GONE);
    let refused = read_json(completion).await;
    assert_eq!(refused["code"], "manual_pairing_retired");
    assert!(refused.get("device_token").is_none());
    {
        let db = state.db.lock().unwrap();
        let counts: (i64, i64) = db.conn().query_row(
            "SELECT (SELECT COUNT(*) FROM devices), (SELECT COUNT(*) FROM pairing_sessions WHERE consumed_at IS NULL)",
            [], |row| Ok((row.get(0)?, row.get(1)?)),
        ).unwrap();
        assert_eq!(counts, (1, 1));
    }
    assert_eq!(owner_get(&app, &existing_token, "/api/v1/sync/pull?since=0").await.0, StatusCode::OK);

    // The first heartbeat publishes the old phone's scoped route before it signs in.
    // The database, phone credential and pinned key stay unchanged.
    state.account.sync_with_control_plane_once().await.unwrap();
    use pulsebridge_core::e2ee::sha256_hex;
    let digest = sha256_hex(existing_token.as_bytes());
    let bearer = sha256_hex(format!("hearthfit-relay-v1:{digest}").as_bytes());
    assert_eq!(mock_state.lock().unwrap().heartbeat["relay_devices"], json!([{
        "device_id": "iphone_legacy_1", "bearer_hash": sha256_hex(bearer.as_bytes())
    }]));
    let legacy_pull = pulsebridge_server::routes::phone_relay_router(state.clone())
        .oneshot(Request::builder()
            .uri("/api/v1/sync/training/pull?since_revision=0")
            .header("authorization", format!("Bearer {bearer}"))
            .body(Body::empty()).unwrap()).await.unwrap();
    assert_eq!(legacy_pull.status(), StatusCode::OK);
    let encrypted: E2eeEnvelope = serde_json::from_value(read_json(legacy_pull).await).unwrap();
    open_authenticated_envelope(&existing_kp, &vault_pub, "GET", "/api/v1/sync/training/pull", &encrypted).unwrap();

    // 3. Existing phone upgrades via v2 E2EE `/api/v1/sync/account/attach` -> 0 duplicates, keeps existing key/token!
    let attach_env = seal_authenticated_envelope(
        &existing_kp,
        &vault_pub,
        "iphone_legacy_1",
        "POST",
        "/api/v1/sync/account/attach",
        br#"{"account_sub":"google-sub-test-001","session_id":"sess-upgraded-1"}"#,
    )
    .unwrap();
    let attach_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/account/attach")
                .header("authorization", format!("Bearer {existing_token}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .body(Body::from(serde_json::to_vec(&attach_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(attach_resp.status(), StatusCode::OK);
    let attach_resp_env: E2eeEnvelope =
        serde_json::from_value(read_json(attach_resp).await).unwrap();
    let attach_plain = open_authenticated_envelope(
        &existing_kp,
        &vault_pub,
        "POST",
        "/api/v1/sync/account/attach",
        &attach_resp_env,
    )
    .unwrap();
    let attach_json: Value = serde_json::from_slice(&attach_plain).unwrap();
    assert_eq!(attach_json["already_paired"], true);
    assert_eq!(attach_json["account_attached"], true);

    // Also verify intake path for same device_id + same pubkey (even in base64!) returns AlreadyPaired with 0 duplicates!
    let intake = state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-upgrade-dup-check".to_string(),
            device_id: "iphone_legacy_1".to_string(),
            platform: "ios".to_string(),
            display_name: "Existing Paired iPhone".to_string(),
            watch_name: None,
            device_pubkey_x25519: BASE64.encode(existing_kp.public_bytes()),
            account_sub: "google-sub-test-001".to_string(),
            session_id: Some("sess-upgraded-1".to_string()),
            expires_at: None,
        })
        .unwrap();
    assert!(matches!(
        intake,
        pulsebridge_server::account::EnrollmentIntakeOutcome::AlreadyPaired { .. }
    ));

    // Hijack attempt (same active device_id with DIFFERENT pubkey) MUST be rejected!
    let hijack_err = state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-hijack".to_string(),
            device_id: "iphone_legacy_1".to_string(),
            platform: "ios".to_string(),
            display_name: "Hijack Phone".to_string(),
            watch_name: None,
            device_pubkey_x25519: E2eeKeypair::generate().public_hex(),
            account_sub: "google-sub-test-001".to_string(),
            session_id: None,
            expires_at: None,
        })
        .expect_err("different pubkey for active device_id must fail");
    assert!(matches!(hijack_err, AccountError::DeviceAlreadyEnrolled));

    // Verify exactly 1 device in DB (0 duplicates), marked account_linked, and existing token STILL works!
    let (_, devs) = owner_get(&app, &owner_tok, "/api/v1/devices").await;
    let dev_arr = devs["devices"].as_array().unwrap();
    assert_eq!(dev_arr.len(), 1);
    assert_eq!(dev_arr[0]["id"], "iphone_legacy_1");
    assert_eq!(dev_arr[0]["account_linked"], true);

    let push2 = sample_push_batch("legacy-batch-2", "hk-legacy-2");
    let env2 = seal_authenticated_envelope(
        &existing_kp,
        &vault_pub,
        "iphone_legacy_1",
        "POST",
        "/api/v1/sync/push",
        &serde_json::to_vec(&push2).unwrap(),
    )
    .unwrap();
    let p2_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {existing_token}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(serde_json::to_vec(&env2).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(p2_resp.status(), StatusCode::OK);

    cp_handle.abort();
}

#[tokio::test]
async fn sign_out_everywhere_vault_replacement_unlink_and_lan_only_preserve_manual_phones_and_data() {
    let mock_state = default_mock_state();
    let (cp_url, cp_handle) = spawn_mock_control_plane(mock_state.clone()).await;
    let (state, cred_store) = make_test_state(cp_url.clone(), false);
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let app = build_router(state.clone());

    // 1. Pair 1 manual phone (never linked to Google account) and 1 account-linked phone.
    let (_, init_json) = owner_post(&app, &owner_tok, "/api/v1/devices/pair/init", json!({})).await;
    let manual_kp = E2eeKeypair::generate();
    let manual_comp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "code": init_json["code"],
                        "device_id": "manual_phone",
                        "ecosystem": "android",
                        "display_name": "Manual Phone",
                        "device_pubkey_x25519": manual_kp.public_hex()
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    let manual_token = read_json(manual_comp).await["device_token"]
        .as_str()
        .unwrap()
        .to_string();

    restore_legacy_link(&state, &cred_store, &mock_state, true);

    let acct_kp = E2eeKeypair::generate();
    state
        .account
        .receive_enrollment_request(IncomingEnrollmentRequest {
            request_id: "req-acct-phone".to_string(),
            device_id: "account_phone".to_string(),
            platform: "ios".to_string(),
            display_name: "Account Phone".to_string(),
            watch_name: None,
            device_pubkey_x25519: acct_kp.public_hex(),
            account_sub: "google-sub-test-001".to_string(),
            session_id: Some("sess-acct-1".to_string()),
            expires_at: None,
        })
        .unwrap();
    let approved = state
        .account
        .approve_enrollment("req-acct-phone", None, "mac_vault")
        .await
        .unwrap();
    let acct_opened =
        open_enrollment_on_phone(&acct_kp, &vault_pub, "req-acct-phone", &approved.sealed_enrollment)
            .unwrap();

    // Push a workout so we verify zero vault data deletion across sign-out, replacement, and unlink!
    let env = seal_authenticated_envelope(
        &acct_kp,
        &vault_pub,
        "account_phone",
        "POST",
        "/api/v1/sync/push",
        &serde_json::to_vec(&sample_push_batch("b-keep-data", "hk-keep-1")).unwrap(),
    )
    .unwrap();
    let push_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {}", acct_opened.device_token))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .body(Body::from(serde_json::to_vec(&env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(push_resp.status(), StatusCode::OK);

    // 2. Sign out everywhere requires explicit confirmation; revokes account_phone, keeps manual_phone & vault link!
    let (st, _) = owner_post(
        &app,
        &owner_tok,
        "/api/v1/account/sign-out-everywhere",
        json!({ "confirm": false }),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST);

    let (st, soe) = owner_post(
        &app,
        &owner_tok,
        "/api/v1/account/sign-out-everywhere",
        json!({ "confirm": true }),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(soe["revoked_account_devices"], json!(["account_phone"]));
    assert_eq!(soe["preserved_manual_devices"], 1);
    assert_eq!(state.account.status().unwrap().phase, AccountLinkPhase::Active);
    assert_eq!(mock_state.lock().unwrap().logout_everywhere_calls, 1);

    // Account phone is now blocked (403); manual phone still works (200)!
    let acct_blocked = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/pull?after_seq=0")
                .header("authorization", format!("Bearer {}", acct_opened.device_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(acct_blocked.status(), StatusCode::FORBIDDEN);
    let manual_ok = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/pull?after_seq=0")
                .header("authorization", format!("Bearer {manual_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(manual_ok.status(), StatusCode::OK);

    // 3. Vault replacement detected via outbound heartbeat 401 vault_revoked!
    mock_state.lock().unwrap().vault_revoked = true;
    let sync = state.account.sync_with_control_plane_once().await.unwrap();
    assert!(sync.vault_replaced);
    assert_eq!(state.account.status().unwrap().phase, AccountLinkPhase::Replaced);
    assert!(cred_store.load_account_link_token().unwrap().is_none());

    // Local workout data MUST remain intact!
    let workout_count: i64 = state
        .db
        .lock()
        .unwrap()
        .conn()
        .query_row("SELECT count(*) FROM raw_workouts", [], |r| r.get(0))
        .unwrap();
    assert_eq!(workout_count, 1);

    // 4. Re-link and test explicit local Unlink.
    {
        let mut g = mock_state.lock().unwrap();
        g.vault_revoked = false;
    }
    restore_legacy_link(&state, &cred_store, &mock_state, true);
    let (st, _) = owner_post(&app, &owner_tok, "/api/v1/account/unlink", json!({ "confirm": false })).await;
    assert_eq!(st, StatusCode::BAD_REQUEST);
    let (st, unlink_json) =
        owner_post(&app, &owner_tok, "/api/v1/account/unlink", json!({ "confirm": true })).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(unlink_json["phase"], "unlinked");
    assert!(cred_store.load_account_link_token().unwrap().is_none());
    assert_eq!(mock_state.lock().unwrap().unlink_calls, 1);

    // 5. LAN/Tailscale-only mode refuses automatic account linking while manual 5-min pairing still works!
    let (lan_state, _) = make_test_state(cp_url, true);
    let lan_owner = lan_state.owner_token.clone();
    let lan_app = build_router(lan_state);
    let (st, lan_err) = owner_post(&lan_app, &lan_owner, "/api/v1/account/google/start", json!({})).await;
    assert_eq!(st, StatusCode::PRECONDITION_FAILED);
    assert_eq!(lan_err["code"], "lan_only_mode");
    let (st, manual_init) =
        owner_post(&lan_app, &lan_owner, "/api/v1/devices/pair/init", json!({})).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(manual_init["code"].as_str().unwrap().len(), 9);

    cp_handle.abort();
}

#[tokio::test]
async fn google_pkce_to_automatic_enrollment_and_encrypted_relay_pull() {
    use base64::engine::general_purpose::URL_SAFE_NO_PAD;
    use pulsebridge_core::e2ee::sha256_hex;
    use sha2::{Digest, Sha256};
    use url::Url;
    let mock = default_mock_state();
    let (url, server) = spawn_mock_control_plane(mock.clone()).await;
    let (state, _) = make_test_state(url, false);
    let start = Url::parse(&state.account.start_google_sign_in(false).await.unwrap()).unwrap();
    let args: std::collections::HashMap<_, _> = start.query_pairs().into_owned().collect();
    assert_eq!(args["platform"], "macos");
    assert_eq!(args["code_challenge_method"], "S256");
    assert!(!args.contains_key("code_verifier"));
    let redirect = Url::parse(&args["redirect_uri"]).unwrap();
    assert_eq!(redirect.host_str(), Some("127.0.0.1"));
    let redirect = &redirect;
    let callback = |nonce: String| async move {
        let tcp = tokio::net::TcpStream::connect(redirect.authority()).await.unwrap();
        let (mut sender, conn) = hyper::client::conn::http1::handshake(hyper_util::rt::TokioIo::new(tcp)).await.unwrap();
        tokio::spawn(conn);
        let req = Request::builder().uri(format!("/callback?code=synthetic&state={nonce}"))
            .header("host", redirect.authority()).body(Body::empty()).unwrap();
        sender.send_request(req).await.unwrap().status()
    };
    assert_eq!(callback("invalid".into()).await, StatusCode::BAD_REQUEST);
    assert!(mock.lock().unwrap().registrations.is_empty());
    let mut signal = state.account.subscribe_tunnel_signal();
    assert_eq!(callback(args["state"].clone()).await, StatusCode::OK);
    tokio::time::timeout(std::time::Duration::from_secs(5), signal.changed()).await.unwrap().unwrap();
    assert_eq!(state.account.status().unwrap().phase, AccountLinkPhase::Active);
    let registration = mock.lock().unwrap().registrations[0].clone();
    assert_eq!(registration["redirect_uri"], args["redirect_uri"]);
    assert_eq!(registration["vault_pubkey_x25519"], BASE64.encode(state.e2ee.public_bytes()));
    assert_eq!(args["code_challenge"], URL_SAFE_NO_PAD.encode(Sha256::digest(
        registration["code_verifier"].as_str().unwrap().as_bytes()
    )));
    let phone = E2eeKeypair::generate();
    let subject = mock.lock().unwrap().google_sub.clone();
    let valid = json!({
        "request_id":"qa-auto","device_id":"qa-phone","session_id":"qa-session",
        "ecosystem":"ios","display_name":"Staging phone",
        "device_pubkey_x25519":BASE64.encode(phone.public_bytes()),
        "auto_approve":true, "account_sub":subject,
        "expires_at":(Utc::now() + Duration::minutes(2)).to_rfc3339(),
    });
    for (key, bad) in [("account_sub", json!("other")), ("session_id", Value::Null),
                       ("expires_at", json!("2020-01-01T00:00:00Z"))] {
        let mut invalid = valid.clone();
        invalid[key] = bad;
        mock.lock().unwrap().pending_requests_to_serve = vec![invalid];
        assert!(state.account.sync_with_control_plane_once().await.unwrap().linked_phones.is_empty());
        assert!(!state.account.is_device_account_linked("qa-phone"));
    }
    mock.lock().unwrap().pending_requests_to_serve = vec![valid.clone()];
    assert_eq!(state.account.sync_with_control_plane_once().await.unwrap().linked_phones, ["qa-phone"]);
    let approval = mock.lock().unwrap().approvals_received[0].clone();
    let wire: SealedEnrollmentWire = serde_json::from_value(approval["sealed_enrollment"].clone()).unwrap();
    let opened = open_enrollment_wire_on_phone(&phone, &state.e2ee.public_hex(), "qa-auto", "qa-phone", &wire).unwrap();
    assert!(opened.relay_url.is_none());
    let digest = sha256_hex(opened.device_token.as_bytes());
    let bearer = sha256_hex(format!("hearthfit-relay-v1:{digest}").as_bytes());
    assert_eq!(approval["relay_bearer_hash"], sha256_hex(bearer.as_bytes()));
    assert!(!approval.to_string().contains(&opened.device_token));

    // A lost response retries the original ciphertext. A different key cannot replace this binding.
    state.account.sync_with_control_plane_once().await.unwrap();
    assert_eq!(mock.lock().unwrap().approvals_received[1], approval);
    let mut substitution = valid;
    substitution["request_id"] = json!("other");
    substitution["device_pubkey_x25519"] = json!(BASE64.encode(E2eeKeypair::generate().public_bytes()));
    mock.lock().unwrap().pending_requests_to_serve = vec![substitution];
    state.account.sync_with_control_plane_once().await.unwrap();
    assert_eq!(mock.lock().unwrap().approvals_received.len(), 2);
    let heartbeat = mock.lock().unwrap().heartbeat.clone();
    assert_eq!(heartbeat["relay_devices"][0]["bearer_hash"], approval["relay_bearer_hash"]);
    assert!(!heartbeat.to_string().contains(&digest));
    assert!(!heartbeat.to_string().contains(&bearer));
    let relay = pulsebridge_server::routes::phone_relay_router(state.clone());
    let get = |token: &str| Request::builder()
        .uri("/api/v1/sync/training/pull?since_revision=0")
        .header("authorization", format!("Bearer {token}"))
        .header("x-pulsebridge-relayed", "1")
        .body(Body::empty()).unwrap();
    let response = relay.clone().oneshot(get(&bearer)).await.unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.headers()["content-type"], "application/vnd.pulsebridge.e2ee+json");
    let envelope: E2eeEnvelope = serde_json::from_value(read_json(response).await).unwrap();
    let plain = open_authenticated_envelope(&phone, &state.e2ee.public_hex(), "GET", "/api/v1/sync/training/pull", &envelope).unwrap();
    assert!(serde_json::from_slice::<Value>(&plain).unwrap()["workouts"].is_array());
    for credential in [&digest, &opened.device_token] {
        assert_eq!(relay.clone().oneshot(get(credential)).await.unwrap().status(), StatusCode::UNAUTHORIZED);
    }
    assert_eq!(build_router(state.clone()).oneshot(get(&bearer)).await.unwrap().status(), StatusCode::UNAUTHORIZED);
    state.account.revoke_device_with_account_sync("qa-phone", "removed", "mac_vault").await.unwrap();
    assert_eq!(relay.oneshot(get(&bearer)).await.unwrap().status(), StatusCode::FORBIDDEN);
    server.abort();
}
