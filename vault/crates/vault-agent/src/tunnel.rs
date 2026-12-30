//! Outbound persistent TLS WebSocket tunnel to Cloudflare `VaultRelayDO`.

use crate::dispatch::dispatch_tunnel_request;
use crate::protocol::{TunnelHttpRequestFrame, TunnelSseEventFrame};
use anyhow::Result;
use axum::Router;
use futures_util::{SinkExt, StreamExt};
use pulsebridge_server::state::{AppState, SseEvent};
use std::time::{Duration, Instant};
use tokio::sync::{broadcast, mpsc, watch};
use tokio_tungstenite::connect_async_with_config;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::Message;

pub async fn run_tunnel_with_shutdown(
    tunnel_url: String,
    relay_token: String,
    router: Router,
    state: AppState,
    mut shutdown_rx: watch::Receiver<bool>,
) {
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();
    let mut backoff_secs = 1u64;
    loop {
        if *shutdown_rx.borrow() {
            set_relay_mode(&state, "paused", Some(&tunnel_url), None);
            return;
        }
        set_relay_mode(&state, "connecting", Some(&tunnel_url), None);
        tracing::info!(url = %tunnel_url, "connecting to PulseBridge VaultRelayDO");

        match run_single_connection(
            &tunnel_url,
            &relay_token,
            router.clone(),
            &state,
            state.events_tx.subscribe(),
            &mut shutdown_rx,
        )
        .await
        {
            Ok(()) => {
                if *shutdown_rx.borrow() {
                    return;
                }
                backoff_secs = 1;
            }
            Err(err) => {
                tracing::warn!(error = %err, "vault relay disconnected");
            }
        }

        set_relay_mode(&state, "reconnecting", Some(&tunnel_url), None);
        tokio::select! {
            _ = tokio::time::sleep(Duration::from_secs(backoff_secs)) => {}
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    return;
                }
            }
        }
        backoff_secs = (backoff_secs * 2).min(30);
    }
}

fn set_relay_mode(state: &AppState, mode: &str, url: Option<&str>, latency_ms: Option<u64>) {
    if let Ok(mut guard) = state.relay_status.write() {
        guard.mode = mode.to_string();
        guard.relay_url = url.map(String::from);
        guard.latency_ms = latency_ms;
    }
}

async fn run_single_connection(
    tunnel_url: &str,
    relay_token: &str,
    router: Router,
    state: &AppState,
    mut events_rx: broadcast::Receiver<SseEvent>,
    shutdown_rx: &mut watch::Receiver<bool>,
) -> Result<()> {
    let mut req = tunnel_url.into_client_request()?;
    req.headers_mut().insert(
        http::header::AUTHORIZATION,
        http::HeaderValue::from_str(&format!("Bearer {relay_token}"))?,
    );
    req.headers_mut().insert(
        http::header::HeaderName::from_static("x-pulsebridge-vault-version"),
        http::HeaderValue::from_str(env!("CARGO_PKG_VERSION"))?,
    );

    let t0 = Instant::now();
    let config = WebSocketConfig::default().max_frame_size(Some(24 << 20));
    let (ws_stream, _) = tokio::select! {
        res = connect_async_with_config(req, Some(config), false) => res?,
        _ = shutdown_rx.changed() => return Ok(()),
    };
    let connect_ms = t0.elapsed().as_millis() as u64;
    set_relay_mode(state, "connected", Some(tunnel_url), Some(connect_ms));
    tracing::info!(latency_ms = connect_ms, "connected to PulseBridge VaultRelayDO");

    let (mut ws_write, mut ws_read) = ws_stream.split();
    let (out_tx, mut out_rx) = mpsc::unbounded_channel::<Message>();

    let sse_out = out_tx.clone();
    let sse_task = tokio::spawn(async move {
        while let Ok(evt) = events_rx.recv().await {
            let frame = TunnelSseEventFrame {
                kind: "sse_event".to_string(),
                event: evt.event,
                data: evt.data,
                timestamp: evt.timestamp,
            };
            if let Ok(text) = serde_json::to_string(&frame) {
                if sse_out.send(Message::Text(text.into())).is_err() {
                    break;
                }
            }
        }
    });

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

    loop {
        let next_msg = tokio::select! {
            msg = ws_read.next() => msg,
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
                continue;
            }
        };
        let Some(msg) = next_msg else { break };
        match msg? {
            Message::Text(text) => {
                if text.as_str() == "pong" {
                    continue;
                }
                if let Ok(frame) = serde_json::from_str::<TunnelHttpRequestFrame>(&text) {
                    if frame.kind == "http_request" {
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
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    sse_task.abort();
    ping_task.abort();
    write_task.abort();
    Ok(())
}
