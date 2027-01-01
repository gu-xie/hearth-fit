//! Outbound connection loop from the Mac vault to the Hearth Fit account control plane
//! (`https://app.hearthfit.app`, aligned with `docs/ACCOUNT_API.md` §5–§7).
//!
//! Runs alongside the existing legacy `VaultRelayDO` tunnel without disrupting already-paired
//! phones:
//! - Over outbound HTTPS, performs periodic `/api/v1/vaults/self/heartbeat`, pulls pending phone
//!   approval requests (`/api/v1/vaults/self/approval-requests`) computing `match_code` locally,
//!   enforces & ACKs remote revocations (`/api/v1/vaults/self/revocations`), and drains offline-
//!   queued local device revocations (`/api/v1/vaults/self/devices/:deviceId/revoked`).
//! - On `401 vault_revoked` (or a `vault_replaced` frame when an optional control-plane WS URL is
//!   configured), immediately clears the local link, deletes the Keychain credential, and revokes
//!   account-linked phones while preserving manually paired phones and all local health data.

use crate::dispatch::dispatch_tunnel_request;
use crate::protocol::TunnelHttpRequestFrame;
use anyhow::Result;
use axum::Router;
use futures_util::{SinkExt, StreamExt};
use pulsebridge_server::account::{AccountTunnelDesiredConfig, IncomingEnrollmentRequest};
use pulsebridge_server::state::AppState;
use serde::Deserialize;
use std::time::Duration;
use tokio::sync::{mpsc, watch};
use tokio_tungstenite::connect_async_with_config;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::{Error as WsError, Message};

const CONTROL_PLANE_POLL_INTERVAL: Duration = Duration::from_secs(3);

#[derive(Debug, Deserialize)]
struct ControlPlaneFrameEnvelope {
    #[serde(rename = "type")]
    kind: String,
}

#[derive(Debug, Deserialize)]
struct WsEnrollmentRequestFrame {
    #[serde(default)]
    frame_id: Option<String>,
    request_id: String,
    device_id: String,
    platform: String,
    display_name: String,
    #[serde(default)]
    watch_name: Option<String>,
    device_pubkey_x25519: String,
    account_sub: String,
    #[serde(default)]
    session_id: Option<String>,
    #[serde(default)]
    expires_at: Option<String>,
}

#[derive(Debug, Deserialize)]
struct WsEnrollmentFetchFrame {
    #[serde(default)]
    frame_id: Option<String>,
    request_id: String,
    device_pubkey_x25519: String,
}

#[derive(Debug, Deserialize)]
struct WsVaultReplacedFrame {
    #[serde(default)]
    reason: Option<String>,
}

#[derive(Debug, Deserialize)]
struct WsDeviceSignOutFrame {
    device_id: String,
    #[serde(default)]
    reason: Option<String>,
}

/// Runs the outbound control-plane loop until `shutdown_rx` becomes `true`.
/// Automatically activates when the vault link is locally confirmed on the Mac, and
/// cleanly disconnects when unlinked, replaced, or switched to LAN-only mode.
pub async fn run_account_tunnel_with_shutdown(
    router: Router,
    state: AppState,
    shutdown_rx: watch::Receiver<bool>,
) {
    // select! polls branches on the same task. A synchronous phone handler
    // used to stall both the discovery heartbeat and dashboard pongs.
    // Dropping the set cancels all siblings, including on outer cancellation.
    let mut tasks = tokio::task::JoinSet::new();
    let dashboard = state.clone();
    let phone = state.clone();
    tasks.spawn(async move { crate::dashboard::run(&dashboard).await });
    tasks.spawn(async move { crate::phone_relay::run(&phone).await });
    tasks.spawn(control_loop(router, state, shutdown_rx));
    tasks.join_next().await;
    tasks.shutdown().await;
}

async fn control_loop(router: Router, state: AppState, mut shutdown_rx: watch::Receiver<bool>) {
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();
    let mut signal_rx = state.account.subscribe_tunnel_signal();
    let mut backoff_secs = 1u64;

    loop {
        if *shutdown_rx.borrow() {
            state.account.set_connection_status("disconnected");
            return;
        }

        let desired = match state.account.desired_tunnel_config() {
            Ok(cfg) => cfg,
            Err(err) => {
                tracing::warn!(error = %err, "failed to load desired account tunnel config");
                None
            }
        };

        let Some(cfg) = desired else {
            state.account.set_connection_status("disconnected");
            backoff_secs = 1;
            tokio::select! {
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() {
                        return;
                    }
                }
                _ = signal_rx.changed() => {}
            }
            continue;
        };

        // If an explicit WebSocket tunnel URL was supplied by the control plane, hold the WS tunnel;
        // otherwise run the outbound HTTPS heartbeat/approval/revocation sync loop (`docs/ACCOUNT_API.md` §7).
        if let Some(ref ws_url) = cfg.ws_url {
            state.account.set_connection_status("connecting");
            tracing::info!(%ws_url, vault_id = %cfg.vault_id, "connecting outbound WebSocket to Hearth Fit control plane");
            match run_single_ws_connection(
                ws_url,
                &cfg,
                router.clone(),
                &state,
                &mut signal_rx,
                &mut shutdown_rx,
            )
            .await
            {
                Ok(ConnectionOutcome::CleanStop) => {
                    backoff_secs = 1;
                    continue;
                }
                Ok(ConnectionOutcome::RevokedOrReplaced(reason)) => {
                    tracing::warn!(%reason, "control plane revoked or replaced this vault; clearing local account link");
                    let _ = state.account.handle_remote_vault_replaced(&reason);
                    state.emit_event(
                        "account_state_changed",
                        serde_json::json!({ "phase": "replaced" }),
                    );
                    backoff_secs = 1;
                    continue;
                }
                Err(err) => {
                    tracing::warn!(error = %err, "account control-plane WebSocket disconnected");
                }
            }
            state.account.set_connection_status("reconnecting");
            tokio::select! {
                _ = tokio::time::sleep(Duration::from_secs(backoff_secs)) => {}
                _ = signal_rx.changed() => { backoff_secs = 1; }
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() {
                        state.account.set_connection_status("disconnected");
                        return;
                    }
                }
            }
            backoff_secs = (backoff_secs * 2).min(30);
        } else {
            match state.account.sync_with_control_plane_once().await {
                Ok(summary) => {
                    backoff_secs = 1;
                    if summary.vault_replaced {
                        state.emit_event(
                            "account_state_changed",
                            serde_json::json!({ "phase": "replaced" }),
                        );
                        continue;
                    }
                    state.account.set_connection_status("connected");
                    for id in summary.linked_phones {
                        state.emit_event("device_paired", serde_json::json!({ "device_id": id, "via": "account" }));
                    }
                    if summary.new_approval_requests > 0 || summary.applied_remote_revocations > 0 {
                        state.emit_event(
                            "account_state_changed",
                            serde_json::json!({
                                "new_approval_requests": summary.new_approval_requests,
                                "applied_remote_revocations": summary.applied_remote_revocations,
                            }),
                        );
                    }
                    tokio::select! {
                        _ = tokio::time::sleep(CONTROL_PLANE_POLL_INTERVAL) => {}
                        _ = signal_rx.changed() => {}
                        _ = shutdown_rx.changed() => {
                            if *shutdown_rx.borrow() {
                                state.account.set_connection_status("disconnected");
                                return;
                            }
                        }
                    }
                }
                Err(err) => {
                    tracing::warn!(error = %err, "control plane HTTPS sync failed; will retry");
                    state.account.set_connection_status("reconnecting");
                    tokio::select! {
                        _ = tokio::time::sleep(Duration::from_secs(backoff_secs)) => {}
                        _ = signal_rx.changed() => { backoff_secs = 1; }
                        _ = shutdown_rx.changed() => {
                            if *shutdown_rx.borrow() {
                                state.account.set_connection_status("disconnected");
                                return;
                            }
                        }
                    }
                    backoff_secs = (backoff_secs * 2).min(30);
                }
            }
        }
    }
}

enum ConnectionOutcome {
    CleanStop,
    RevokedOrReplaced(String),
}

async fn run_single_ws_connection(
    ws_url: &str,
    cfg: &AccountTunnelDesiredConfig,
    router: Router,
    state: &AppState,
    signal_rx: &mut watch::Receiver<u64>,
    shutdown_rx: &mut watch::Receiver<bool>,
) -> Result<ConnectionOutcome> {
    let mut req = ws_url.into_client_request()?;
    req.headers_mut().insert(
        http::header::AUTHORIZATION,
        http::HeaderValue::from_str(&format!("Bearer {}", cfg.link_token.as_str()))?,
    );
    req.headers_mut().insert(
        http::header::HeaderName::from_static("x-hearthfit-vault-id"),
        http::HeaderValue::from_str(&cfg.vault_id)?,
    );
    req.headers_mut().insert(
        http::header::HeaderName::from_static("x-pulsebridge-vault-version"),
        http::HeaderValue::from_str(env!("CARGO_PKG_VERSION"))?,
    );

    let ws_cfg = WebSocketConfig::default().max_frame_size(Some(24 << 20));
    let connect_res = tokio::select! {
        res = connect_async_with_config(req, Some(ws_cfg), false) => res,
        _ = signal_rx.changed() => return Ok(ConnectionOutcome::CleanStop),
        _ = shutdown_rx.changed() => return Ok(ConnectionOutcome::CleanStop),
    };

    let (ws_stream, _) = match connect_res {
        Ok(ok) => ok,
        Err(WsError::Http(resp)) if matches!(resp.status().as_u16(), 401 | 410) => {
            return Ok(ConnectionOutcome::RevokedOrReplaced(format!(
                "Control plane rejected vault credential (HTTP {})",
                resp.status().as_u16()
            )));
        }
        Err(err) => return Err(err.into()),
    };

    state.account.set_connection_status("connected");
    tracing::info!(vault_id = %cfg.vault_id, "connected to Hearth Fit control plane");

    // Immediately drain any device revocations that occurred while offline.
    let drain_state = state.clone();
    tokio::spawn(async move {
        if let Ok(delivered) = drain_state.account.drain_pending_revocations().await {
            if delivered > 0 {
                tracing::info!(
                    delivered,
                    "flushed offline-queued device revocations to control plane"
                );
            }
        }
    });

    let (mut ws_write, mut ws_read) = ws_stream.split();
    let (out_tx, mut out_rx) = mpsc::unbounded_channel::<Message>();

    let ping_out = out_tx.clone();
    let ping_task = tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(25));
        loop {
            interval.tick().await;
            if ping_out.send(Message::Text("ping".into())).is_err() {
                break;
            }
        }
    });

    let write_task = tokio::spawn(async move {
        while let Some(msg) = out_rx.recv().await {
            if ws_write.send(msg).await.is_err() {
                break;
            }
        }
    });

    let mut outcome = ConnectionOutcome::CleanStop;

    loop {
        let next_msg = tokio::select! {
            msg = ws_read.next() => msg,
            _ = signal_rx.changed() => break,
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
                continue;
            }
        };

        let Some(msg) = next_msg else {
            break;
        };

        match msg? {
            Message::Text(text) => {
                let raw = text.as_str();
                if raw == "pong" {
                    continue;
                }
                if raw == "ping" {
                    let _ = out_tx.send(Message::Text("pong".into()));
                    continue;
                }
                let Ok(env) = serde_json::from_str::<ControlPlaneFrameEnvelope>(raw) else {
                    continue;
                };
                match env.kind.as_str() {
                    "http_request" => {
                        if let Ok(frame) = serde_json::from_str::<TunnelHttpRequestFrame>(raw) {
                            let r = router.clone();
                            let tx = out_tx.clone();
                            tokio::spawn(async move {
                                let resp = dispatch_tunnel_request(r, frame).await;
                                if let Ok(encoded) = serde_json::to_string(&resp) {
                                    let _ = tx.send(Message::Text(encoded.into()));
                                }
                            });
                        }
                    }
                    "enrollment_request" => {
                        if let Ok(frame) = serde_json::from_str::<WsEnrollmentRequestFrame>(raw) {
                            let req = IncomingEnrollmentRequest {
                                request_id: frame.request_id.clone(),
                                device_id: frame.device_id,
                                platform: frame.platform,
                                display_name: frame.display_name,
                                watch_name: frame.watch_name,
                                device_pubkey_x25519: frame.device_pubkey_x25519,
                                account_sub: frame.account_sub,
                                session_id: frame.session_id,
                                expires_at: frame.expires_at,
                            };
                            let ack = match state.account.receive_enrollment_request(req) {
                                Ok(intake) => {
                                    state.emit_event(
                                        "account_state_changed",
                                        serde_json::json!({
                                            "event": "enrollment_requested",
                                            "request_id": frame.request_id,
                                        }),
                                    );
                                    serde_json::json!({
                                        "type": "enrollment_ack",
                                        "frame_id": frame.frame_id,
                                        "request_id": frame.request_id,
                                        "ok": true,
                                        "result": intake,
                                    })
                                }
                                Err(err) => serde_json::json!({
                                    "type": "enrollment_ack",
                                    "frame_id": frame.frame_id,
                                    "request_id": frame.request_id,
                                    "ok": false,
                                    "error": err.to_string(),
                                }),
                            };
                            if let Ok(encoded) = serde_json::to_string(&ack) {
                                let _ = out_tx.send(Message::Text(encoded.into()));
                            }
                        }
                    }
                    "enrollment_fetch_result" => {
                        if let Ok(frame) = serde_json::from_str::<WsEnrollmentFetchFrame>(raw) {
                            let resp = match state.account.fetch_enrollment_result(
                                &frame.request_id,
                                &frame.device_pubkey_x25519,
                            ) {
                                Ok(lookup) => serde_json::json!({
                                    "type": "enrollment_result",
                                    "frame_id": frame.frame_id,
                                    "request_id": frame.request_id,
                                    "ok": true,
                                    "result": lookup,
                                }),
                                Err(err) => serde_json::json!({
                                    "type": "enrollment_result",
                                    "frame_id": frame.frame_id,
                                    "request_id": frame.request_id,
                                    "ok": false,
                                    "error": err.to_string(),
                                }),
                            };
                            if let Ok(encoded) = serde_json::to_string(&resp) {
                                let _ = out_tx.send(Message::Text(encoded.into()));
                            }
                        }
                    }
                    "vault_replaced" => {
                        let reason = serde_json::from_str::<WsVaultReplacedFrame>(raw)
                            .ok()
                            .and_then(|f| f.reason)
                            .unwrap_or_else(|| "Primary vault replaced on account".to_string());
                        outcome = ConnectionOutcome::RevokedOrReplaced(reason);
                        break;
                    }
                    "vault_unlinked" => {
                        let _ = state.account.unlink(false).await;
                        state.emit_event(
                            "account_state_changed",
                            serde_json::json!({ "phase": "unlinked" }),
                        );
                        outcome = ConnectionOutcome::CleanStop;
                        break;
                    }
                    "sign_out_everywhere" => {
                        let _ = state.account.sign_out_everywhere(false).await;
                        state.emit_event(
                            "account_state_changed",
                            serde_json::json!({ "event": "sign_out_everywhere" }),
                        );
                    }
                    "device_sign_out" => {
                        if let Ok(frame) = serde_json::from_str::<WsDeviceSignOutFrame>(raw) {
                            let reason = frame.reason.as_deref().unwrap_or("phone_sign_out");
                            if state
                                .account
                                .revoke_device_with_account_sync(
                                    &frame.device_id,
                                    reason,
                                    "phone_sign_out",
                                )
                                .await
                                .is_ok()
                            {
                                state.emit_event(
                                    "device_revoked",
                                    serde_json::json!({ "device_id": frame.device_id }),
                                );
                            }
                        }
                    }
                    _ => {}
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    ping_task.abort();
    write_task.abort();
    Ok(outcome)
}
