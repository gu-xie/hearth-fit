//! Integration test for the outbound connection to the Hearth Fit control plane
//! (`account_tunnel.rs`), verifying Keychain/0600 link token auth, incoming phone enrollment
//! request intake with matching key code (`docs/ACCOUNT_API.md` §2.2), and remote vault
//! replacement cleanup.

use axum::routing::post;
use axum::{Json, Router};
use chrono::{Duration, Utc};
use futures_util::{SinkExt, StreamExt};
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::E2eeKeypair;
use pulsebridge_server::account::{compute_enrollment_matching_code, AccountLinkPhase};
use pulsebridge_server::{build_router, AppState};
use pulsebridge_vault::account_tunnel::run_account_tunnel_with_shutdown;
use pulsebridge_vault::storage::VaultPaths;
use serde_json::{json, Value};
use std::sync::Arc;
use tokio::net::TcpListener;
use tokio::sync::{oneshot, watch};
use tokio_tungstenite::accept_hdr_async;
use tokio_tungstenite::tungstenite::handshake::server::{ErrorResponse, Request, Response};
use tokio_tungstenite::tungstenite::Message;

#[tokio::test]
async fn outbound_account_tunnel_handles_enrollment_and_remote_replacement() {
    let phone_kp = E2eeKeypair::generate();
    let phone_pubkey_hex = phone_kp.public_hex();
    let (ack_tx, ack_rx) = oneshot::channel::<Value>();
    let (replace_tx, replace_rx) = oneshot::channel::<()>();

    // 1. Mock WebSocket control-plane listener (verifies Bearer link credential + X-HearthFit-Vault-Id).
    let ws_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let ws_addr = ws_listener.local_addr().unwrap();
    let ws_url = format!("ws://{ws_addr}/api/v1/vaults/connect");

    let ws_handle = tokio::spawn(async move {
        let (stream, _) = ws_listener.accept().await.unwrap();
        let ws_stream = accept_hdr_async(stream, |req: &Request, resp: Response| {
            let auth = req
                .headers()
                .get("authorization")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("");
            let vault_id = req
                .headers()
                .get("x-hearthfit-vault-id")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("");
            if auth != "Bearer test-ws-cred-aaaa" || vault_id != "vault-ws-01" {
                let err_resp = ErrorResponse::new(Some("unauthorized".to_string()));
                return Err(err_resp);
            }
            Ok(resp)
        })
        .await
        .unwrap();

        let (mut ws_write, mut ws_read) = ws_stream.split();
        let enroll_frame = json!({
            "type": "enrollment_request",
            "frame_id": "f-1",
            "request_id": "req-ws-phone-1",
            "device_id": "ios_ws_phone_1",
            "platform": "ios",
            "display_name": "WS Test iPhone",
            "device_pubkey_x25519": phone_pubkey_hex,
            "account_sub": "google-sub-ws-001",
            "session_id": "sess-ws-1"
        });
        ws_write
            .send(Message::Text(enroll_frame.to_string().into()))
            .await
            .unwrap();

        while let Some(Ok(msg)) = ws_read.next().await {
            if let Message::Text(text) = msg {
                if let Ok(val) = serde_json::from_str::<Value>(&text) {
                    if val["type"] == "enrollment_ack" {
                        let _ = ack_tx.send(val);
                        break;
                    }
                }
            }
        }

        let _ = replace_rx.await;
        let _ = ws_write
            .send(Message::Text(
                json!({
                    "type": "vault_replaced",
                    "reason": "Replaced by another Mac"
                })
                .to_string()
                .into(),
            ))
            .await;
    });

    // 2. Mock HTTP control-plane listener for /pair/init and /pair/poll (`docs/ACCOUNT_API.md` §5).
    let http_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let http_addr = http_listener.local_addr().unwrap();
    let base_url = format!("http://{http_addr}");

    let ws_url_for_poll = ws_url.clone();
    let cp_router = Router::new()
        .route(
            "/api/v1/vaults/pair/init",
            post(|| async move {
                Json(json!({
                    "code": "WXYZ-2345",
                    "poll_token": "test-ws-poll-aaaa",
                    "verification_url": "https://app.hearthfit.app/vault/pair?code=WXYZ-2345",
                    "expires_at": (Utc::now() + Duration::minutes(10)).to_rfc3339(),
                }))
            }),
        )
        .route(
            "/api/v1/vaults/pair/poll",
            post(move || {
                let ws_u = ws_url_for_poll.clone();
                async move {
                    Json(json!({
                        "status": "linked",
                        "vault_token": "test-ws-cred-aaaa",
                        "relay_ws_url": ws_u,
                        "vault": {
                            "id": "vault-ws-01",
                            "device_name": "WS Test Vault"
                        },
                        "account": {
                            "user_id": "usr-ws-001",
                            "google_sub": "google-sub-ws-001",
                            "email": "vault-test@example.com"
                        }
                    }))
                }
            }),
        );

    let cp_handle = tokio::spawn(async move {
        let _ = axum::serve(http_listener, cp_router).await;
    });

    // 3. Spin up vault state + outbound account tunnel.
    let tmp = tempfile::tempdir().unwrap();
    let paths = VaultPaths::new(tmp.path().to_path_buf());
    paths.ensure_dir().unwrap();
    let (master_key, _, _) = paths.load_or_create_master_key().unwrap();
    let db = Database::open_file(&paths.db_path, &master_key).unwrap();
    let state = AppState::with_account_config(
        db,
        &master_key,
        Some(paths.db_path.clone()),
        None,
        false,
        Arc::new(paths.clone()),
        base_url,
        "WS Test Vault".to_string(),
        false,
    )
    .unwrap();
    let router = build_router(state.clone());

    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let tunnel_handle = tokio::spawn(run_account_tunnel_with_shutdown(
        router,
        state.clone(),
        shutdown_rx,
    ));

    // Link, poll, and confirm locally -> persists token in 0600 store and activates outbound tunnel!
    let _ = state.account.start_link().await.unwrap();
    let _ = state.account.poll_link_once().await.unwrap();
    assert!(paths.account_link_token_path.exists());
    let _ = state.account.confirm_local_link(None, None).unwrap();

    // Wait for mock control plane to receive enrollment_ack over the outbound WebSocket.
    let ack = tokio::time::timeout(std::time::Duration::from_secs(5), ack_rx)
        .await
        .expect("timed out waiting for enrollment_ack")
        .unwrap();
    let expected_code = compute_enrollment_matching_code(
        "req-ws-phone-1",
        "ios_ws_phone_1",
        &phone_kp.public_hex(),
        &state.e2ee.public_hex(),
    )
    .unwrap();
    assert_eq!(ack["ok"], true);
    assert_eq!(ack["result"]["status"], "pending");
    assert_eq!(ack["result"]["matching_code"], expected_code);

    // Vault status now surfaces the pending phone enrollment for one-tap approval.
    let status = state.account.status().unwrap();
    assert_eq!(status.pending_enrollments.len(), 1);
    assert_eq!(status.pending_enrollments[0].matching_code, expected_code);

    // Trigger remote vault replacement over WS -> clears link & deletes stored credential!
    let _ = replace_tx.send(());
    let mut replaced = false;
    for _ in 0..40 {
        if state.account.status().unwrap().phase == AccountLinkPhase::Replaced {
            replaced = true;
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
    }
    assert!(
        replaced,
        "vault should transition to Replaced on remote vault_replaced frame"
    );
    assert!(
        !paths.account_link_token_path.exists(),
        "stored account link token must be deleted on vault replacement"
    );

    let _ = shutdown_tx.send(true);
    let _ = tokio::time::timeout(std::time::Duration::from_secs(2), tunnel_handle).await;
    ws_handle.abort();
    cp_handle.abort();
}
