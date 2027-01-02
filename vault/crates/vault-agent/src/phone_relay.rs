//! Outbound phone transport, intentionally separate from the browser dashboard.
//! Accept only device sync traffic and never forward plaintext responses or error bodies.
use crate::{
    dispatch::dispatch_tunnel_request,
    protocol::{TunnelHttpRequestFrame, TunnelHttpResponseFrame},
};
use anyhow::{ensure, Result};
use axum::Router;
use futures_util::{SinkExt, StreamExt};
use pulsebridge_server::{account::AccountTunnelDesiredConfig, AppState};
use std::time::Duration;
use tokio_tungstenite::{
    connect_async_with_config,
    tungstenite::{client::IntoClientRequest, protocol::WebSocketConfig, Message},
};

const MEDIA_TYPE: &str = "application/vnd.pulsebridge.e2ee+json";

fn encrypted(content_type: Option<&String>) -> bool {
    content_type
        .and_then(|v| v.split(';').next())
        .is_some_and(|v| v.trim().eq_ignore_ascii_case(MEDIA_TYPE))
}

async fn dispatch(router: &Router, mut frame: TunnelHttpRequestFrame) -> TunnelHttpResponseFrame {
    let mut rejected = TunnelHttpResponseFrame {
        kind: "http_response".into(),
        request_id: frame.request_id.clone(),
        status: 403,
        headers: Default::default(),
        body_base64: String::new(),
    };
    let route = frame.method == "POST"
        && frame.path.starts_with("/api/v1/workouts/")
        && frame.path.ends_with("/route")
        && frame.path.split('/').count() == 6;
    if frame.kind != "http_request"
        || !(route || frame.path.starts_with("/api/v1/sync/"))
        || frame.path.contains(['?', '#', '\\'])
        || frame.path.contains("..")
        || !matches!(frame.method.as_str(), "GET" | "POST")
        || frame
            .headers
            .keys()
            .any(|k| k.eq_ignore_ascii_case("x-pulsebridge-owner-token"))
        || !frame
            .headers
            .get("authorization")
            .is_some_and(|v| v.starts_with("Bearer "))
    {
        return rejected;
    }
    if (frame.method == "POST" && !encrypted(frame.headers.get("content-type")))
        || (frame.method == "GET" && !frame.body_base64.is_empty())
    {
        rejected.status = 415;
        return rejected;
    }
    frame.headers.retain(|k, _| {
        matches!(
            k.as_str(),
            "authorization" | "content-type" | "accept" | "x-pulsebridge-e2ee"
        )
    });
    let mut response = dispatch_tunnel_request(router.clone(), frame).await;
    if !(200..300).contains(&response.status) || !encrypted(response.headers.get("content-type")) {
        rejected.status = if response.status >= 400 {
            response.status
        } else {
            502
        };
        return rejected;
    }
    response.headers.retain(|k, _| k == "content-type");
    response
}

async fn serve(state: &AppState, router: &Router, cfg: AccountTunnelDesiredConfig) -> Result<()> {
    let client = state.account.client();
    let Some(host) = client.base_url().strip_prefix("https://") else {
        return Ok(());
    };
    let mut request = format!("wss://{host}/api/v1/vaults/self/phone").into_client_request()?;
    request.headers_mut().insert(
        "authorization",
        format!("Bearer {}", cfg.link_token.as_str()).parse()?,
    );
    let config = WebSocketConfig::default()
        .max_frame_size(Some(24 << 20))
        .max_message_size(Some(24 << 20));
    let (ws, _) = connect_async_with_config(request, Some(config), false).await?;
    session(ws, router, || {
        matches!(state.account.desired_tunnel_config(), Ok(Some(ref now))
            if now.vault_id == cfg.vault_id && now.link_token == cfg.link_token)
    })
    .await
}

async fn session<S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin>(
    mut ws: tokio_tungstenite::WebSocketStream<S>,
    router: &Router,
    active: impl Fn() -> bool,
) -> Result<()> {
    let mut heartbeat = tokio::time::interval(Duration::from_secs(25));
    // Limit buffered frames and keep ping handling independent of SQL and
    // envelope work. Responses are correlated by request_id, never FIFO.
    // The relay permits 12 outstanding requests. Keep four slots available
    // for uploads even if every report is still waiting for the same scan.
    let mut jobs = tokio::task::JoinSet::<Result<String>>::new();
    let mut reports = tokio::task::JoinSet::<Result<String>>::new();
    let mut last_frame = tokio::time::Instant::now();
    loop {
        let message = tokio::select! {
            _ = heartbeat.tick() => {
                ensure!(last_frame.elapsed() < Duration::from_secs(75));
                ws.send(Message::Ping(Vec::new().into())).await?;
                continue;
            },
            completed = jobs.join_next(), if !jobs.is_empty() => {
                if let Some(response) = completed {
                    ws.send(Message::Text(response??.into())).await?;
                }
                continue;
            }
            Some(response) = reports.join_next(), if !reports.is_empty() => {
                ws.send(Message::Text(response??.into())).await?;
                continue;
            }
            data = ws.next(), if jobs.len() < 4 => match data { Some(msg) => msg?, None => break },
        };
        last_frame = tokio::time::Instant::now();
        if message.is_close() {
            break;
        }
        if let Message::Text(text) = message {
            ensure!(active());
            let frame: TunnelHttpRequestFrame =
                tokio::task::spawn_blocking(move || serde_json::from_str(&text)).await??;
            let queue = if frame.method == "GET" && frame.path != "/api/v1/sync/pull" {
                if reports.len() >= 8 {
                    let busy = TunnelHttpResponseFrame {
                        kind: "http_response".into(),
                        request_id: frame.request_id,
                        status: 429,
                        headers: Default::default(),
                        body_base64: String::new(),
                    };
                    ws.send(Message::Text(serde_json::to_string(&busy)?.into()))
                        .await?;
                    continue;
                }
                &mut reports
            } else {
                &mut jobs
            };
            let router = router.clone();
            let runtime = tokio::runtime::Handle::current();
            queue.spawn_blocking(move || {
                let response = runtime.block_on(dispatch(&router, frame));
                Ok(serde_json::to_string(&response)?)
            });
        }
    }
    Ok(())
}

pub async fn run(state: &AppState) {
    let router = pulsebridge_server::routes::phone_relay_router(state.clone());
    let mut signal = state.account.subscribe_tunnel_signal();
    loop {
        if let Ok(Some(cfg)) = state.account.desired_tunnel_config() {
            tokio::select! {
                _ = serve(state,&router,cfg) => {},
                _ = signal.changed() => continue,
            }
            tokio::select! {
                _ = tokio::time::sleep(Duration::from_secs(3)) => {},
                _ = signal.changed() => {},
            }
        } else if signal.changed().await.is_err() {
            return;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::routing::get;
    use std::collections::BTreeMap;

    #[tokio::test]
    async fn slow_reports_leave_room_for_upload_and_auth_frames() {
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let (a, b) = tokio::io::duplex(16384);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let report = "/api/v1/sync/canonical/trends";
        let health = "/api/v1/sync/canonical/health";
        let pull = "/api/v1/sync/pull";
        let ok = || async { ([("content-type", MEDIA_TYPE)], "fixture") };
        let (release, wait) = tokio::sync::watch::channel(false);
        let router = Router::new()
            .route(
                report,
                get(move || {
                    let mut wait = wait.clone();
                    async move {
                        let _ = wait.changed().await;
                        ok().await
                    }
                }),
            )
            .route(health, axum::routing::post(ok))
            .route(pull, get(ok));
        let task = tokio::spawn(async move { session(ws, &router, || true).await });
        for (i, path) in [
            report, report, report, report, report, report, report, report, pull, health,
        ]
        .into_iter()
        .enumerate()
        {
            let frame = TunnelHttpRequestFrame {
                kind: "http_request".into(),
                request_id: i.to_string(),
                method: if path == health { "POST" } else { "GET" }.into(),
                path: path.into(),
                query: String::new(),
                headers: BTreeMap::from([
                    ("authorization".into(), "Bearer synthetic".into()),
                    ("content-type".into(), MEDIA_TYPE.into()),
                ]),
                body_base64: String::new(),
            };
            peer.send(Message::Text(serde_json::to_string(&frame).unwrap().into()))
                .await
                .unwrap();
        }
        tokio::time::timeout(Duration::from_secs(2), async {
            let mut ids = Vec::new();
            while ids.len() < 2 {
                if let Message::Text(text) = peer.next().await.unwrap().unwrap() {
                    let reply: TunnelHttpResponseFrame = serde_json::from_str(&text).unwrap();
                    assert_eq!(reply.status, 200);
                    ids.push(reply.request_id);
                }
            }
            ids.sort();
            assert_eq!(ids, ["8", "9"]);
        })
        .await
        .unwrap();
        release.send(true).unwrap();
        peer.close(None).await.unwrap();
        task.await.unwrap().unwrap();
    }

    #[tokio::test]
    async fn phone_transport_never_returns_plaintext_and_rejects_owner_and_pairing_requests() {
        let path = "/api/v1/sync/pull";
        let router = Router::new().route(path, get(|| async { "local-only plaintext" }));
        let request = TunnelHttpRequestFrame {
            kind: "http_request".into(),
            request_id: "synthetic".into(),
            method: "GET".into(),
            path: path.into(),
            query: "?since=0".into(),
            headers: BTreeMap::from([("authorization".into(), "Bearer synthetic".into())]),
            body_base64: String::new(),
        };
        let response = dispatch(&router, request.clone()).await;
        assert_eq!(response.status, 502);
        assert!(response.body_base64.is_empty() && response.headers.is_empty());

        for path in [
            "/api/v1/devices/pair/complete",
            "/api/v1/devices",
            "/api/v1/account/google/start",
        ] {
            let mut frame = request.clone();
            frame.path = path.into();
            assert_eq!(dispatch(&router, frame).await.status, 403);
        }
        let mut frame = request.clone();
        frame
            .headers
            .insert("X-Pulsebridge-Owner-Token".into(), "owner".into());
        assert_eq!(dispatch(&router, frame).await.status, 403);
        let mut frame = request.clone();
        frame.method = "POST".into();
        frame
            .headers
            .insert("content-type".into(), "application/json".into());
        assert_eq!(dispatch(&router, frame).await.status, 415);
        let mut frame = request;
        frame.path = "/api/v1/sync/missing".into();
        let response = dispatch(&router, frame).await;
        assert_eq!(response.status, 404);
        assert!(response.body_base64.is_empty() && response.headers.is_empty());
    }
}

#[cfg(test)]
mod benchmark;
