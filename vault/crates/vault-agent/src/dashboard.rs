//! One outbound, read-only channel for the linked account. No HTTP dispatch,
//! owner credential, event stream or access to the phone sync router.
use anyhow::{ensure, Result};
use chrono::Utc;
use futures_util::{SinkExt, StreamExt};
#[cfg(not(feature = "analytics-v2"))]
mod legacy;
#[cfg(not(feature = "analytics-v2"))]
use legacy::summary;
#[cfg(feature = "analytics-v2")]
use pulsebridge_core::web_analytics::{Cache, Selector};
use pulsebridge_server::{
    account::AccountTunnelDesiredConfig,
    state::{AppState, SseEvent},
};
use serde::Deserialize;
use serde_json::{json, Value};
#[cfg(any(test, feature = "analytics-v2"))]
use std::sync::{Arc, Mutex};
use std::time::Duration as Wait;
use tokio_tungstenite::{
    connect_async,
    tungstenite::{client::IntoClientRequest, Message},
};

#[derive(Clone, Deserialize)]
#[serde(deny_unknown_fields)]
struct Read {
    id: String,
    offset: i32,
    night: Option<String>,
    #[cfg(feature = "analytics-v2")]
    analytics: Option<Selector>,
}

impl Read {
    fn same_projection(&self, other: &Self) -> bool {
        #[cfg(feature = "analytics-v2")]
        if self.analytics != other.analytics {
            return false;
        }
        self.offset == other.offset && self.night == other.night
    }
}

pub(crate) fn linked(state: &AppState, cfg: &AccountTunnelDesiredConfig) -> bool {
    matches!(state.account.desired_tunnel_config(), Ok(Some(current))
        if current.vault_id == cfg.vault_id && current.link_token == cfg.link_token)
}

const PING: Wait = Wait::from_secs(25);
const DEADLINE: Wait = Wait::from_secs(75);
const IO_TIMEOUT: Wait = Wait::from_secs(10);

#[cfg(not(feature = "analytics-v2"))]
#[derive(Clone)]
struct ReportState;
#[cfg(feature = "analytics-v2")]
type ReportState = Mutex<Cache>;

fn read_report(state: &AppState, projections: &ReportState, request: Read) -> Result<Value> {
    if state.is_paused() {
        return Ok(Value::Null);
    }
    #[cfg(feature = "analytics-v2")]
    {
        let now = Utc::now().timestamp_millis();
        let due = {
            let reader = state
                .dashboard_db
                .try_lock()
                .map_err(|_| anyhow::anyhow!("reader busy"))?;
            projections
                .lock()
                .map_err(|_| anyhow::anyhow!("projection unavailable"))?
                .needs_publication(&reader, now)?
        };
        if due {
            let mut writer = state
                .db
                .lock()
                .map_err(|_| anyhow::anyhow!("writer unavailable"))?;
            pulsebridge_core::canonical_v1::refresh(&mut writer, now)?;
        }
    }
    let db = state
        .dashboard_db
        .try_lock()
        .map_err(|_| anyhow::anyhow!("reader busy"))?;
    // Pin the WAL snapshot for the entire projection, including fallback dates.
    // Dropping the deferred transaction releases it even on an early return.
    let _snapshot = db.conn().unchecked_transaction()?;
    #[cfg(not(feature = "analytics-v2"))]
    {
        let _ = projections;
        summary(
            &db,
            pulsebridge_core::health_summary::date_from_timestamp_ms(
                Utc::now().timestamp_millis(),
                request.offset,
            ),
            request.offset,
            request.night.as_deref(),
        )
    }
    #[cfg(feature = "analytics-v2")]
    projections
        .lock()
        .map_err(|_| anyhow::anyhow!("projection unavailable"))?
        .read(
            &db,
            Utc::now().timestamp_millis(),
            request.offset,
            request.analytics.as_ref(),
            request.night.as_deref(),
        )
}

// No event payload leaves the Mac. A lagged receiver also invalidates: one
// fresh authenticated overview covers every intervening commit.
async fn invalidated(events: &mut Option<tokio::sync::broadcast::Receiver<SseEvent>>) {
    use tokio::sync::broadcast::error::RecvError;
    if let Some(rx) = events {
        loop {
            match rx.recv().await {
                Ok(event)
                    if matches!(
                        event.event.as_str(),
                        "canonical_health_ingested"
                            | "canonical_triage_updated"
                            | "canonical_triage_conflict_resolved"
                            | "sync_completed"
                            | "training_sync_completed"
                            | "sync_conflict_resolved"
                            | "route_attached"
                            | "triage_updated"
                            | "policy_updated"
                            | "vault_pause_changed"
                            | "device_paired"
                            | "device_revoked"
                            | "pair_updated"
                    ) =>
                {
                    return
                }
                Ok(_) => continue,
                Err(RecvError::Lagged(_)) => return,
                Err(RecvError::Closed) => break,
            }
        }
    }
    std::future::pending().await
}

async fn session<S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin>(
    mut ws: tokio_tungstenite::WebSocketStream<S>,
    mut events: Option<tokio::sync::broadcast::Receiver<SseEvent>>,
    active: impl Fn() -> bool,
    paused: impl Fn() -> bool,
    project: impl Fn(Read) -> Result<(Value, Option<i64>)> + Clone + Send + 'static,
) -> Result<()> {
    use tokio::time::{interval, sleep_until, timeout, Instant, MissedTickBehavior};
    let mut heartbeat = interval(PING);
    heartbeat.set_missed_tick_behavior(MissedTickBehavior::Skip);
    let mut deadline = Instant::now() + DEADLINE;
    let mut transition = None;
    let mut jobs = tokio::task::JoinSet::new();
    let mut current: Option<Read> = None;
    let mut ids = Vec::new();
    loop {
        let reply = tokio::select! {
            biased;
            _ = sleep_until(deadline) => {
                tracing::warn!("dashboard pong deadline exceeded");
                anyhow::bail!("dashboard pong timeout");
            }
            _ = heartbeat.tick() => {
                if !active() { break; }
                timeout(IO_TIMEOUT,ws.send(Message::Ping(Vec::new().into()))).await??;
                continue;
            }
            done = jobs.join_next(), if !jobs.is_empty() => {
                let result: Result<(Value, Option<i64>)> = done.expect("nonempty report set")?;
                let report = result.map(|(value, next)| {
                    transition = next.map(|ms| {
                        let remaining = ms.saturating_sub(Utc::now().timestamp_millis());
                        Instant::now() + Wait::from_millis(remaining.max(0) as u64)
                    });
                    value
                });
                current = None;
                for id in ids.drain(..) {
                    if !active() { return Ok(()); }
                    let reply = match &report {
                        _ if paused() => json!({"id":id,"state":"paused"}),
                        Ok(Value::Null) => json!({"id":id,"state":"paused"}),
                        Ok(report) => json!({"id":id,"state":"online","report":report}),
                        Err(_) => json!({"id":id,"state":"offline"}),
                    };
                    timeout(IO_TIMEOUT, ws.send(Message::Text(reply.to_string().into()))).await??;
                }
                continue;
            }
            // A single notification at civil midnight or the next wake.
            _ = sleep_until(transition.unwrap_or(deadline)), if transition.is_some() => {
                transition = None;
                if !active() { break; }
                json!({"type":"changed"})
            }
            _ = invalidated(&mut events) => {
                if !active() { break; }
                json!({"type":"changed"})
            }
            data = ws.next() => {
                let Some(message) = data else { break };
                match message? {
                    Message::Pong(_) => { deadline = Instant::now() + DEADLINE; continue; }
                    Message::Close(frame) => {
                        tracing::info!(code = ?frame.map(|f| u16::from(f.code)), "dashboard socket closed");
                        let _ = timeout(IO_TIMEOUT,ws.flush()).await;
                        break;
                    }
                    Message::Text(text) => {
                        ensure!(text.len() < 384);
                        let read: Read = serde_json::from_str(&text)?;
                        ensure!(read.id.len() == 36 && (-720..=840).contains(&read.offset));
                        #[cfg(feature = "analytics-v2")]
                        if let Some(selector) = &read.analytics {
                            ensure!(selector.valid() && read.night.is_none());
                        }
                        if !active() { break; }
                        // Only share identical projections on this linked socket.
                        // Do not queue unrelated work behind a slow refresh.
                        if let Some(request) = &current {
                            if request.same_projection(&read) && ids.len() < 12
                            {
                                ids.push(read.id);
                                continue;
                            }
                            json!({"id":read.id,"state":"offline"})
                        } else {
                            ids.push(read.id.clone());
                            current = Some(read.clone());
                            let project = project.clone();
                            jobs.spawn_blocking(move || project(read));
                            continue;
                        }
                    }
                    _ => continue,
                }
            }
        };
        timeout(IO_TIMEOUT, ws.send(Message::Text(reply.to_string().into()))).await??;
    }
    Ok(())
}

async fn serve(state: &AppState, cfg: AccountTunnelDesiredConfig) -> Result<()> {
    let client = state.account.client();
    let Some(host) = client.base_url().strip_prefix("https://") else {
        return Ok(());
    };
    let mut request = format!(
        "wss://{}/api/v1/vaults/self/web",
        host.trim_end_matches('/')
    )
    .into_client_request()?;
    let mut auth = http::HeaderValue::from_str(&format!("Bearer {}", cfg.link_token.as_str()))?;
    auth.set_sensitive(true);
    request.headers_mut().insert("authorization", auth);
    #[cfg(feature = "analytics-v2")]
    request
        .headers_mut()
        .insert("X-Analytics-Version", http::HeaderValue::from_static("2"));
    let (ws, _response) = tokio::time::timeout(IO_TIMEOUT, connect_async(request)).await??;
    #[cfg(feature = "analytics-v2")]
    let units = _response
        .headers()
        .get("X-Analytics-Units")
        .is_some_and(|v| v == "1");
    #[cfg(feature = "analytics-v2")]
    let canonical = _response
        .headers()
        .get("X-Analytics-Canonical")
        .is_some_and(|v| v == "1");
    let reader = state.clone();
    #[cfg(not(feature = "analytics-v2"))]
    let cache = ReportState;
    #[cfg(feature = "analytics-v2")]
    let cache = Arc::new(Mutex::new(
        Cache::new(cfg.vault_id.clone())
            .with_display_units(units)
            .with_canonical(canonical),
    ));
    session(
        ws,
        Some(state.events_tx.subscribe()),
        || linked(state, &cfg),
        || state.is_paused(),
        move |r| {
            let report = read_report(&reader, &cache, r)?;
            #[cfg(feature = "analytics-v2")]
            let next = if report.is_null() {
                None
            } else {
                cache
                    .lock()
                    .map_err(|_| anyhow::anyhow!("projection unavailable"))?
                    .next_transition()
            };
            #[cfg(not(feature = "analytics-v2"))]
            let next = None;
            Ok((report, next))
        },
    )
    .await
}

fn retry_delay(previous: u64, elapsed: Wait) -> u64 {
    if elapsed >= DEADLINE {
        1
    } else {
        (previous * 2).clamp(1, 15)
    }
}

pub async fn run(state: &AppState) {
    let mut signal = state.account.subscribe_tunnel_signal();
    let mut delay = 0;
    loop {
        match state.account.desired_tunnel_config() {
            Ok(Some(cfg)) => {
                let start = tokio::time::Instant::now();
                tokio::select! {
                    _ = serve(state,cfg) => {},
                    _ = signal.changed() => { delay = 0; continue; },
                }
                delay = retry_delay(delay, start.elapsed());
            }
            Ok(None) => {
                if signal.changed().await.is_err() {
                    return;
                }
                delay = 0;
                continue;
            }
            Err(_) => delay = retry_delay(delay, Wait::ZERO),
        }
        tracing::info!(retry_seconds = delay, "dashboard reconnect scheduled");
        tokio::select! {
            _ = tokio::time::sleep(Wait::from_secs(delay)) => {},
            _ = signal.changed() => delay = 0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::{Duration, NaiveDate};
    use pulsebridge_core::db::{Database, MasterKey};

    #[cfg(feature = "analytics-v2")]
    fn summary(db: &Database, today: NaiveDate, offset: i32, night: Option<&str>) -> Result<Value> {
        let now = today
            .and_hms_opt(23, 59, 59)
            .unwrap()
            .and_utc()
            .timestamp_millis();
        Cache::new("fixture".into()).read(db, now, offset, None, night)
    }

    #[cfg(not(feature = "analytics-v2"))]
    #[test]
    fn hotfix_rejects_analytics_v2_selectors() {
        let mut request = json!({"id":"a".repeat(36), "offset":0});
        assert!(serde_json::from_value::<Read>(request.clone()).is_ok());
        request["analytics"] = json!({"kind":"overview"});
        assert!(serde_json::from_value::<Read>(request).is_err());
    }

    #[test]
    fn file_vault_serves_a_committed_report_and_status_during_an_open_write() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("vault.db");
        let key = MasterKey::from_bytes([81; 32]);
        let db = Database::open_file(&path, &key).unwrap();
        let state = AppState::new(db, &key, Some(path), None, false).unwrap();
        let writer_db = state.db.clone();
        let writer = writer_db.lock().unwrap();
        let mode: String = writer
            .conn()
            .query_row("PRAGMA journal_mode", [], |r| r.get(0))
            .unwrap();
        assert_eq!(mode, "wal");
        let tx = writer.conn().unchecked_transaction().unwrap();
        tx.execute("UPDATE dedupe_engine_state SET canonical_revision=9999", [])
            .unwrap();
        // A separate OS thread holds the writer mutex and transaction for the
        // entire read. Neither a lock wait nor an uncommitted value is acceptable.
        let (tx_done, rx) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            let status = state.account.status().is_ok();
            let read = Read {
                id: String::new(),
                offset: 0,
                night: None,
                #[cfg(feature = "analytics-v2")]
                analytics: None,
            };
            #[cfg(feature = "analytics-v2")]
            let report = read_report(
                &state,
                &Mutex::new(Cache::new("fixture".into()).with_canonical(true)),
                read,
            )
            .unwrap();
            #[cfg(not(feature = "analytics-v2"))]
            let report = read_report(&state, &ReportState, read).unwrap();
            let reader = state.dashboard_db.lock().unwrap();
            let readonly = reader
                .conn()
                .execute("DELETE FROM dedupe_engine_state", [])
                .is_err();
            tx_done.send((status, report, readonly)).unwrap();
        });
        let (status, report, readonly) = rx.recv_timeout(Wait::from_secs(4)).unwrap();
        assert!(status && readonly);
        assert_ne!(report["vault_revision"], 9999);
        assert_eq!(report["days"].as_array().unwrap().len(), 90);
        tx.rollback().unwrap();
    }

    #[tokio::test(start_paused = true)]
    async fn silent_peer_times_out_and_a_new_connection_answers() {
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let mut delay = 0;
        for expected in [1, 2, 4, 8, 15, 15] {
            delay = retry_delay(delay, Wait::ZERO);
            assert_eq!(delay, expected);
        }
        assert_eq!(retry_delay(delay, DEADLINE), 1);
        let (a, b) = tokio::io::duplex(4096);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let task = tokio::spawn(session(
            ws,
            None,
            || true,
            || false,
            |_| Ok((Value::Null, None)),
        ));
        assert!(peer.next().await.unwrap().unwrap().is_ping());
        // Deliberately never flush tungstenite's automatic pong.
        tokio::time::advance(DEADLINE - Wait::from_secs(1)).await;
        tokio::task::yield_now().await;
        assert!(!task.is_finished());
        tokio::time::advance(Wait::from_secs(1)).await;
        assert_eq!(
            task.await.unwrap().unwrap_err().to_string(),
            "dashboard pong timeout"
        );

        let (a, b) = tokio::io::duplex(4096);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let task = tokio::spawn(session(
            ws,
            None,
            || true,
            || false,
            |_| Ok((json!({}), None)),
        ));
        for _ in 0..6 {
            assert!(peer.next().await.unwrap().unwrap().is_ping());
            peer.flush().await.unwrap();
        }
        tokio::time::resume();
        let request = json!({"id":"00000000-0000-0000-0000-000000000001","offset":0});
        peer.send(Message::Text(request.to_string().into()))
            .await
            .unwrap();
        let response = peer.next().await.unwrap().unwrap().into_text().unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(&response).unwrap()["state"],
            "online"
        );
        peer.close(None).await.unwrap();
        task.await.unwrap().unwrap();
    }

    #[tokio::test]
    async fn a_civil_transition_invalidates_once_without_a_write() {
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let (a, b) = tokio::io::duplex(4096);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let task = tokio::spawn(session(
            ws,
            None,
            || true,
            || false,
            |_| Ok((json!({}), Some(Utc::now().timestamp_millis()))),
        ));
        assert!(peer.next().await.unwrap().unwrap().is_ping());
        let request = json!({"id":"0".repeat(36),"offset":0});
        peer.send(Message::Text(request.to_string().into()))
            .await
            .unwrap();
        let report = peer.next().await.unwrap().unwrap().into_text().unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(&report).unwrap()["state"],
            "online"
        );
        assert_eq!(
            peer.next().await.unwrap().unwrap().into_text().unwrap(),
            r#"{"type":"changed"}"#
        );
        tokio::time::pause();
        tokio::time::advance(PING).await;
        assert!(peer.next().await.unwrap().unwrap().is_ping());
        peer.close(None).await.unwrap();
        task.await.unwrap().unwrap();
    }

    #[tokio::test]
    async fn dashboard_invalidations_never_forward_event_payloads() {
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let (a, b) = tokio::io::duplex(4096);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let (tx, rx) = tokio::sync::broadcast::channel(8);
        let task = tokio::spawn(session(
            ws,
            Some(rx),
            || true,
            || false,
            |_| Ok((Value::Null, None)),
        ));
        assert!(peer.next().await.unwrap().unwrap().is_ping());
        tx.send(SseEvent {
            event: "training_sync_completed".into(),
            data: json!({"private":"never relay"}),
            timestamp: String::new(),
        })
        .unwrap();
        assert_eq!(
            peer.next().await.unwrap().unwrap().into_text().unwrap(),
            r#"{"type":"changed"}"#
        );
        peer.close(None).await.unwrap();
        task.await.unwrap().unwrap();
    }

    #[tokio::test]
    async fn duplicate_requests_share_only_matching_projections() {
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let (a, b) = tokio::io::duplex(4096);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let (release, wait) = std::sync::mpsc::channel();
        let wait = Arc::new(Mutex::new(wait));
        let task = tokio::spawn(session(
            ws,
            None,
            || true,
            || false,
            move |_| {
                wait.lock()
                    .unwrap()
                    .recv_timeout(Wait::from_secs(5))
                    .unwrap();
                Ok((json!({"fixture":true}), None))
            },
        ));
        assert!(peer.next().await.unwrap().unwrap().is_ping());
        for (id, offset) in [(1, 0), (2, 0), (3, 60)] {
            let request = json!({"id":format!("{id:036}"), "offset":offset});
            #[cfg(feature = "analytics-v2")]
            let request =
                json!({"id":request["id"], "offset":offset, "analytics":{"kind":"overview"}});
            peer.send(Message::Text(request.to_string().into()))
                .await
                .unwrap();
        }
        // The different offset is rejected immediately, proving both matching
        // requests arrived before the first projection completed.
        let response = peer.next().await.unwrap().unwrap().into_text().unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(&response).unwrap(),
            json!({"id":format!("{:036}", 3),"state":"offline"})
        );
        release.send(()).unwrap();
        for id in 1..=2 {
            let response = peer.next().await.unwrap().unwrap().into_text().unwrap();
            assert_eq!(
                serde_json::from_str::<Value>(&response).unwrap(),
                json!({"id":format!("{id:036}"),"state":"online","report":{"fixture":true}})
            );
        }
        peer.close(None).await.unwrap();
        task.await.unwrap().unwrap();
    }

    #[tokio::test]
    async fn report_generation_does_not_block_the_heartbeat_or_bypass_pause() {
        use std::sync::{
            atomic::{AtomicBool, Ordering},
            Arc,
        };
        use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};
        let (a, b) = tokio::io::duplex(4096);
        let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
        let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
        let paused = Arc::new(AtomicBool::new(false));
        let flag = paused.clone();
        let (tx, mut started) = tokio::sync::mpsc::channel(1);
        let (release, wait) = std::sync::mpsc::channel();
        let wait = Arc::new(std::sync::Mutex::new(wait));
        let task = tokio::spawn(session(
            ws,
            None,
            || true,
            move || flag.load(Ordering::SeqCst),
            move |_| {
                tx.blocking_send(()).unwrap();
                wait.lock()
                    .unwrap()
                    .recv_timeout(Wait::from_secs(5))
                    .unwrap();
                Ok((json!({}), None))
            },
        ));
        assert!(peer.next().await.unwrap().unwrap().is_ping());
        let request = json!({"id":"00000000-0000-0000-0000-000000000001","offset":0});
        peer.send(Message::Text(request.to_string().into()))
            .await
            .unwrap();
        started.recv().await.unwrap();
        tokio::time::pause();
        for _ in 0..5 {
            tokio::time::advance(PING).await;
            assert!(peer.next().await.unwrap().unwrap().is_ping());
            peer.flush().await.unwrap();
            tokio::task::yield_now().await;
        }
        tokio::time::resume();
        paused.store(true, Ordering::SeqCst);
        release.send(()).unwrap();
        let response = peer.next().await.unwrap().unwrap().into_text().unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(&response).unwrap(),
            json!({"id":request["id"],"state":"paused"})
        );
        peer.close(None).await.unwrap();
        task.await.unwrap().unwrap();
    }

    #[test]
    fn snapshot_is_read_only_and_never_dispatches_browser_commands() {
        let db = Database::open_in_memory(&MasterKey::from_bytes([27; 32])).unwrap();
        let date = NaiveDate::from_ymd_opt(2026, 10, 15).unwrap();
        db.conn().execute_batch("PRAGMA query_only=ON").unwrap();
        let report = summary(&db, date, 0, None).unwrap();
        assert_eq!(report["days"].as_array().unwrap().len(), 90);
        assert_eq!(report["workouts"], json!([]));
        assert_eq!(report["baselines"]["steps"]["days_needed"], 7);
        assert!(report["days"][89]["readiness"].is_null());
        assert!(
            serde_json::from_value::<Read>(json!({"id":"a","offset":0,"path":"/export"})).is_err()
        );
    }
    #[test]
    fn same_revision_as_phone_feed_without_raw_records_or_writes() {
        use pulsebridge_core::canonical_triage::*;
        use pulsebridge_core::dedupe_bridge::sync_vault_to_dedupe_engine;

        let mut db = Database::open_in_memory(&MasterKey::from_bytes([17; 32])).unwrap();
        let today = NaiveDate::from_ymd_opt(2026, 10, 15).unwrap();
        db.conn()
            .execute_batch(
                "
            INSERT INTO devices (id, ecosystem, device_tier, display_name, created_at)
            VALUES ('watch', 'ios', 'watch', 'Watch', '2026-10-15T10:00:00Z');
            INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                is_indoor, title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                reported_distance_m, active_calories_kcal, avg_hr_bpm, route_status, route_revision,
                source_route_revision, ingested_at, originating_app, device_kind
            ) VALUES ('one','ios','private-key','watch','running','running',0,'private-title',
                '2026-10-15T08:00:00Z','2026-10-15T09:00:00Z',3600,3600,10000,620,152,
                'none',0,0,'2026-10-15T10:00:00Z','Health App','watch_or_wearable');
        ",
            )
            .unwrap();
        sync_vault_to_dedupe_engine(&mut db).unwrap();
        db.conn()
            .execute_batch(
                "INSERT INTO training_preferences
            VALUES ('global','sleep_goal_minutes','540','ios','phone',1,'2026-10-15T08:00:00Z')",
            )
            .unwrap();
        let mut batch = CanonicalHealthIngestRequest::default();
        batch.activity_samples.push(CanonicalActivityIngestItem {
            origin_record_id: "steps-1".into(),
            metric_type: "steps".into(),
            start_time: "2026-10-15T08:00:00Z".into(),
            end_time: "2026-10-15T09:00:00Z".into(),
            int_value: Some(4210),
            device_id: Some("watch".into()),
            ..Default::default()
        });
        for n in 0..9 {
            let day = today - Duration::days(n);
            let wake = day
                .and_hms_opt(7, 0, 0)
                .unwrap()
                .and_utc()
                .timestamp_millis();
            batch.sleep_sessions.push(CanonicalSleepIngestItem {
                origin_record_id: format!("sleep-{day}"),
                device_id: Some("watch".into()),
                start_ms: wake - 28_800_000,
                end_ms: wake,
                asleep_duration_ms: 28_800_000,
                ..Default::default()
            });
            for (method, value) in [("sdnn", 61.), ("rmssd", 73.)] {
                batch.hrv_samples.push(CanonicalHrvIngestItem {
                    origin_record_id: format!("{method}-{day}"),
                    device_id: Some("watch".into()),
                    device_kind: Some("watch_or_wearable".into()),
                    originating_app: Some("Watch".into()),
                    method: method.into(),
                    recorded_date: day.to_string(),
                    recorded_at_ms: wake,
                    value_ms: value,
                    source_revision: Some(1),
                    is_deleted: false,
                });
            }
            batch.rhr_samples.push(CanonicalRhrIngestItem {
                origin_record_id: format!("rest-{day}"),
                device_id: Some("watch".into()),
                device_kind: Some("watch_or_wearable".into()),
                originating_app: Some("Watch".into()),
                recorded_date: day.to_string(),
                recorded_at_ms: wake,
                bpm: 56.,
                source_revision: Some(1),
                is_deleted: false,
            });
        }
        ingest_canonical_health_batch(&mut db, "ios", "phone", &batch).unwrap();
        db.conn().execute_batch("PRAGMA query_only=ON").unwrap();
        let phone = build_canonical_feed(&db, today, 0, 9.0).unwrap();
        let web = summary(&db, today, 0, Some("latest")).unwrap();
        let wake = today
            .and_hms_opt(7, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();
        let night = &web["sleep_night"];
        assert_eq!(night["start_ms"], wake - 28_800_000);
        assert_eq!(night["end_ms"], wake);
        assert_eq!(
            night["stages"],
            json!([{"start_ms":wake-28_800_000,"end_ms":wake,"stage":"unknown"}])
        );
        assert_eq!(night["headline"], "Short sleep");
        assert_eq!(night["comparisons"]["asleep_ms"]["count"], 8);
        assert_eq!(web["sleep_goal_minutes"], 540.);
        assert_eq!(web["sleep_date"], "2026-10-15");
        assert!(night.get("vitals").is_none());
        assert!(night.get("tz_name").is_none());
        let schedule = summary(&db, today, 0, Some("trends")).unwrap();
        assert!(schedule.get("sleep_night").is_none());
        assert_eq!(schedule["sleep_trends"][89]["wake"], 420);
        assert!(!schedule.to_string().contains("stages"));
        assert!(web["sources"].get("sleep").is_none());
        assert!(web["baselines"].get("sleep").is_none());
        assert_eq!(
            summary(&db, today, 0, Some("2026-10-14")).unwrap()["sleep_night"]["end_ms"],
            wake - 86_400_000
        );
        assert_eq!(web["vault_revision"], phone.vault_revision);
        assert_eq!(
            web["workouts"].as_array().unwrap().len(),
            phone.canonical_workouts.len()
        );
        #[cfg(feature = "analytics-v2")]
        {
            assert_eq!(web["workouts"][0]["sources"][0], "Apple Watch");
        }
        #[cfg(not(feature = "analytics-v2"))]
        {
            assert_eq!(
                web["workouts"][0]["sources"][0],
                phone.canonical_workouts[0].primary_source_label
            );
        }
        assert_eq!(web["workouts"][0]["distance"], 10000.);
        let health = phone.health_summary;
        let daily = &web["days"][89];
        assert_eq!(
            daily["readiness"],
            health.readiness.score.unwrap().round() as i32
        );
        assert_eq!(
            daily["sleep"],
            health.sleep.last_night.unwrap().asleep_duration_ms / 60000
        );
        #[cfg(feature = "analytics-v2")]
        {
            // 60 minutes at 152 bpm (zone 4) gives TRIMP 240, effort 8.
            assert_eq!(daily["strain"], 96. + 4.210);
        }
        #[cfg(not(feature = "analytics-v2"))]
        {
            assert_eq!(daily["strain"], health.strain.daily_load.unwrap());
        }
        assert_eq!(daily["resting"], health.resting_hr.latest_bpm.unwrap());
        assert_eq!(daily["steps"], health.daily_activity.steps.unwrap());
        #[cfg(feature = "analytics-v2")]
        {
            assert_eq!(web["sources"]["steps"], json!(["Health"]));
        }
        #[cfg(not(feature = "analytics-v2"))]
        {
            assert_eq!(
                web["sources"]["steps"],
                json!(health.daily_activity.sources)
            );
        }
        assert_eq!(daily["hrv"].as_array().unwrap().len(), 2);
        let hrv = daily["hrv"]
            .as_array()
            .unwrap()
            .iter()
            .find(|h| h["series"] == web["selected"])
            .unwrap();
        let tomorrow = summary(&db, today + Duration::days(1), 0, None).unwrap();
        assert!(tomorrow.get("sleep_night").is_none());
        assert_eq!(tomorrow["selected"], web["selected"]);
        assert_eq!(tomorrow["sources"]["resting"], web["sources"]["resting"]);
        let selected = health.hrv.selected.unwrap();
        assert_eq!(hrv["value"], selected.value_ms);
        #[cfg(feature = "analytics-v2")]
        {
            assert_eq!(hrv["source"], "Wearable");
            assert!(!web.to_string().contains("(watch)"));
        }
        #[cfg(not(feature = "analytics-v2"))]
        {
            assert_eq!(hrv["source"], selected.source_label);
        }
        for field in [
            "private-key",
            "private-title",
            "gps",
            "route",
            "device_id",
            "triage",
            "token",
            "review",
        ] {
            assert!(!web.to_string().contains(field));
        }
    }
}
