//! This socket has no router, URL, version, file or channel commands.
use super::{Handle, Request, Status};
use crate::dashboard::linked;
use anyhow::{ensure, Result};
use futures_util::{SinkExt, StreamExt};
use pulsebridge_server::{account::AccountTunnelDesiredConfig, AppState};
use serde::Deserialize;
use serde_json::json;
use std::time::Duration;
use tokio::time::{interval, sleep, timeout, Instant};
use tokio_tungstenite::{
    connect_async_with_config,
    tungstenite::{client::IntoClientRequest, protocol::WebSocketConfig, Message},
};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Trigger {
    #[serde(rename = "type")]
    kind: String,
}

fn trigger(text: &str) -> bool {
    text.trim_start().starts_with('{')
        && matches!(serde_json::from_str::<Trigger>(text),Ok(cmd) if cmd.kind=="trigger_update")
}

fn report(status: &Status) -> String {
    json!({"type":"update_status","channel":status.channel,
        "available_version":status.available.as_ref().filter(|_| !status.busy),"current_version":super::CURRENT})
    .to_string()
}

async fn serve(
    state: &AppState,
    handle: &mut Handle,
    cfg: AccountTunnelDesiredConfig,
) -> Result<()> {
    let client = state.account.client();
    let Some(host) = client.base_url().strip_prefix("https://") else {
        return Ok(());
    };
    let mut req = format!(
        "wss://{}/api/v1/vaults/self/updates",
        host.trim_end_matches('/')
    )
    .into_client_request()?;
    let mut auth = http::HeaderValue::from_str(&format!("Bearer {}", cfg.link_token.as_str()))?;
    auth.set_sensitive(true);
    req.headers_mut().insert("authorization", auth);
    let limits = WebSocketConfig::default()
        .max_message_size(Some(256))
        .max_frame_size(Some(256));
    let (ws, _) = timeout(
        Duration::from_secs(15),
        connect_async_with_config(req, Some(limits), false),
    )
    .await??;
    session(ws, handle, &cfg, || linked(state, &cfg)).await
}

async fn session<S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin>(
    mut ws: tokio_tungstenite::WebSocketStream<S>,
    handle: &mut Handle,
    cfg: &AccountTunnelDesiredConfig,
    active: impl Fn() -> bool,
) -> Result<()> {
    let mut heartbeat = interval(Duration::from_secs(25));
    let mut last_frame = Instant::now();
    let mut sent = String::new();
    loop {
        ensure!(active());
        let next = report(&handle.status.borrow_and_update());
        if sent != next {
            ws.send(Message::Text(next.clone().into())).await?;
            sent = next;
        }
        tokio::select! {
            changed=handle.status.changed()=>changed?,
            _=heartbeat.tick()=>{
                ensure!(last_frame.elapsed()<Duration::from_secs(75));
                ws.send(Message::Ping(Vec::new().into())).await?;
            }
            data=ws.next()=>{
                let Some(data)=data else {break};
                last_frame=Instant::now();
                match data? {
                    Message::Close(_)=>break,
                    Message::Text(text) if trigger(&text) && active()=>{
                        handle.request(Request::Install(Some(cfg.clone())));
                    }
                    _=>{}
                }
            }
        }
    }
    Ok(())
}

pub(super) async fn run(state: AppState, mut handle: Handle) {
    let mut signal = state.account.subscribe_tunnel_signal();
    loop {
        if let Ok(Some(cfg)) = state.account.desired_tunnel_config() {
            tokio::select! {
                _=serve(&state,&mut handle,cfg)=>{},
                _=signal.changed()=>continue,
            }
        }
        tokio::select! {
            _=sleep(Duration::from_secs(5))=>{},
            result=signal.changed()=>if result.is_err() {return},
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::update::{Channel, CURRENT};
    #[tokio::test]
    async fn socket_reports_changes_and_stops_accepting_triggers_on_unlink() {
        use std::sync::{
            atomic::{AtomicBool, Ordering},
            Arc,
        };
        use tokio::sync::{mpsc, watch};
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let (a, b) = tokio::io::duplex(4096);
        let client = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut server = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let (tx, status) = watch::channel(Status {
            channel: Channel::Stable,
            available: None,
            busy: false,
            label: String::new(),
        });
        let (requests, mut rx) = mpsc::channel(1);
        let active = Arc::new(AtomicBool::new(true));
        let linked = active.clone();
        let task = tokio::spawn(async move {
            let cfg = AccountTunnelDesiredConfig {
                ws_url: None,
                vault_id: "fixture".into(),
                link_token: Default::default(),
            };
            session(client, &mut Handle { status, requests }, &cfg, || {
                linked.load(Ordering::SeqCst)
            })
            .await
        });
        timeout(Duration::from_secs(3),async {
            for version in [None,Some("1.2.3".to_string())] {
                if version.is_some() {tx.send_modify(|s|s.available=version.clone());}
                loop {
                    if let Message::Text(text)=server.next().await.unwrap().unwrap() {
                        assert_eq!(text.as_str(),report(&tx.borrow()));
                        break;
                    }
                }
            }
            let cmd=Message::Text(r#"{"type":"trigger_update"}"#.into());
            server.send(cmd.clone()).await.unwrap();
            assert!(matches!(rx.recv().await,Some(Request::Install(Some(cfg))) if cfg.vault_id=="fixture"));
            active.store(false,Ordering::SeqCst);
            server.send(cmd).await.unwrap();
            assert!(task.await.unwrap().is_err());
            assert!(rx.recv().await.is_none());
        }).await.unwrap();
    }

    #[test]
    fn only_a_bare_trigger_and_minimal_status() {
        assert!(trigger(r#"{"type":"trigger_update"}"#));
        for bad in [
            r#"{"type":"trigger_update","url":"https://example.com"}"#,
            r#"{"type":"trigger_update","version":"9.9.9"}"#,
            r#"{"type":"trigger_update","channel":"stable"}"#,
            r#"{"type":"trigger_update","type":"trigger_update"}"#,
            r#"{"type":"install"}"#,
            r#"["trigger_update"]"#,
            "invalid",
        ] {
            assert!(!trigger(bad), "{bad}");
        }
        let mut status = Status {
            channel: Channel::PreRelease,
            available: None,
            busy: false,
            label: "internal".into(),
        };
        for (channel, wire, available) in [
            (Channel::PreRelease, "pre-release", None),
            (Channel::Stable, "stable", Some("1.2.3".to_string())),
        ] {
            status.channel = channel;
            status.available = available.clone();
            assert_eq!(
                serde_json::from_str::<serde_json::Value>(&report(&status)).unwrap(),
                json!({
                    "type":"update_status","current_version":CURRENT,"available_version":available,"channel":wire
                })
            );
        }
    }
}
