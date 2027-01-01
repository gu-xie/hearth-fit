//! One outbound, read-only channel for the linked account. No HTTP dispatch,
//! owner credential, event stream or access to the phone sync router.
use anyhow::{ensure, Result};
use chrono::{Duration, NaiveDate, Utc};
use futures_util::{SinkExt, StreamExt};
use pulsebridge_core::{
    canonical_triage::{
        build_canonical_feed, build_canonical_trends, CanonicalTrendDay,
        CanonicalTrendMetricBaseline,
    },
    db::Database,
    health_summary::{date_from_timestamp_ms, DEFAULT_SLEEP_GOAL_HOURS},
};
use pulsebridge_server::{account::AccountTunnelDesiredConfig, state::AppState};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{collections::BTreeMap, time::Duration as Wait};
use tokio_tungstenite::{
    connect_async,
    tungstenite::{client::IntoClientRequest, Message},
};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Read {
    id: String,
    offset: i32,
    night: Option<String>,
}

// Map each (device, method) to a response-local series number. Never expose
// source record keys, reviews, routes or the full feed. Preserve canonical display labels.
fn summary(db: &Database, today: NaiveDate, offset: i32, night: Option<&str>) -> Result<Value> {
    // A phone-only preference cannot be inferred by the vault. Use the synced
    // goal when available and the canonical client default otherwise.
    let minutes: Option<String> = db.conn().query_row(
        "SELECT (SELECT value_json FROM training_preferences
          WHERE pref_key = 'sleep_goal_minutes' ORDER BY revision DESC LIMIT 1)",
        [],
        |row| row.get(0),
    )?;
    let goal = minutes
        .and_then(|m| m.parse::<f64>().ok())
        .filter(|m| (360.0..=600.0).contains(m))
        .map_or(DEFAULT_SLEEP_GOAL_HOURS, |m| m / 60.0);
    let feed = build_canonical_feed(db, today, offset, goal)?;
    let trends = build_canonical_trends(db, today - Duration::days(89), today, offset, goal)?;
    ensure!(feed.vault_revision == trends.vault_revision);
    let mut series = BTreeMap::new();
    let mut index = |device: &str, method: &str| {
        let next = series.len();
        *series
            .entry((device.to_owned(), method.to_owned()))
            .or_insert(next)
    };
    // Attribute the latest completed readings to their actual sources even
    // before today's first sync. Share one feed per distinct fallback date.
    let mut summaries = BTreeMap::from([(today, feed.health_summary)]);
    let mut latest = |matches: fn(&CanonicalTrendDay) -> bool| -> Result<NaiveDate> {
        let date = trends
            .days
            .iter()
            .rev()
            .find(|d| matches(d))
            .map_or(today, |d| d.date);
        if let std::collections::btree_map::Entry::Vacant(slot) = summaries.entry(date) {
            slot.insert(build_canonical_feed(db, date, offset, goal)?.health_summary);
        }
        Ok(date)
    };
    let resting_date = latest(|d| d.resting_bpm.is_some())?;
    let readiness_date = latest(|d| d.readiness.is_some())?;
    let hrv_date = latest(|d| !d.hrv.is_empty())?;
    let now = Utc::now().timestamp_millis();
    let today_complete = summaries[&today]
        .sleep
        .last_night
        .as_ref()
        .is_some_and(|s| s.end_ms <= now);
    let sleep_date = match night {
        None | Some("trends") => None,
        Some("latest") => trends
            .days
            .iter()
            .rev()
            .find(|d| d.sleep_minutes.is_some() && (d.date != today || today_complete))
            .map(|d| d.date),
        Some(raw) => {
            let date = NaiveDate::parse_from_str(raw, "%Y-%m-%d")?;
            ensure!((today - Duration::days(89)..=today).contains(&date));
            Some(date)
        }
    };
    let selected = summaries[&hrv_date]
        .hrv
        .selected
        .as_ref()
        .map(|h| index(&h.device_id, &h.method));
    let days: Vec<_> = trends.days.iter().map(|d| {
        let hrv: Vec<_> = d.hrv.iter().map(|h| json!({
            "series":index(&h.device_id,&h.method), "method":h.method, "source":h.source_label, "value":h.value_ms
        })).collect();
        let sleep = if d.date != today || today_complete { d.sleep_minutes } else { None };
        json!({"date":d.date, "readiness":d.readiness,"sleep":sleep,"strain":d.strain,
               "hrv":hrv,"resting":d.resting_bpm,"steps":d.steps})
    }).collect();
    let b = trends.baselines;
    let hrv: Vec<_> = b.hrv.iter().map(|h| json!({
        "series":index(&h.device_id,&h.method),"median":h.median_ms,"days_needed":h.days_needed
    })).collect();
    let steps: Vec<_> = trends
        .days
        .iter()
        .filter(|d| d.date >= b.from && d.date <= b.through)
        .filter_map(|d| d.steps.map(|n| n as f64))
        .collect();
    let workouts: Vec<_> = feed
        .canonical_workouts
        .iter()
        .map(|w| {
            let mut sources = vec![w.primary_source_label.as_str()];
            for metric in [
                &w.distance_meters,
                &w.active_energy_kcal,
                &w.avg_hr_bpm,
                &w.max_hr_bpm,
                &w.elevation_gain_meters,
            ]
            .into_iter()
            .flatten()
            {
                if !sources.contains(&metric.source_label.as_str()) {
                    sources.push(&metric.source_label);
                }
            }
            json!({"activity":w.subtype,"start":w.start_ms,"duration":w.duration_ms,
            "sources":sources,"possible_duplicate":w.possible_duplicate,
            "distance":w.distance_meters.as_ref().map(|x|x.value),
            "energy":w.active_energy_kcal.as_ref().map(|x|x.value),
            "avg":w.avg_hr_bpm.as_ref().map(|x|x.value),
            "peak":w.max_hr_bpm.as_ref().map(|x|x.value),
            "gain":w.elevation_gain_meters.as_ref().map(|x|x.value)})
        })
        .collect();
    let health = &summaries[&today];
    let labels = &summaries[&readiness_date].readiness.sources;
    let readiness: std::collections::BTreeSet<_> =
        [&labels.hrv, &labels.rhr].into_iter().flatten().collect();
    let mut report = json!({"vault_revision":feed.vault_revision,"days":days,"workouts":workouts,
        "selected":selected, "sources":{"readiness":readiness,"resting":summaries[&resting_date].resting_hr.sources,
        "strain":health.strain.sources,"steps":health.daily_activity.sources},
        "baselines":{"readiness":b.readiness,"strain":b.strain,"resting":b.resting_bpm,
                     "hrv":hrv,"steps":CanonicalTrendMetricBaseline::from_samples(&steps)}});
    if let Some(selection) = night {
        let (revision, sleep) = pulsebridge_core::sleep_report::dashboard_sleep(
            db,
            sleep_date.unwrap_or(today),
            offset,
            goal,
            now,
            selection == "trends",
        )?;
        ensure!(revision == feed.vault_revision);
        for (key, value) in sleep {
            report[key] = value;
        }
    }
    Ok(report)
}

pub(crate) fn linked(state: &AppState, cfg: &AccountTunnelDesiredConfig) -> bool {
    matches!(state.account.desired_tunnel_config(), Ok(Some(current))
        if current.vault_id == cfg.vault_id && current.link_token == cfg.link_token)
}

const PING: Wait = Wait::from_secs(25);
const DEADLINE: Wait = Wait::from_secs(75);
const IO_TIMEOUT: Wait = Wait::from_secs(10);

fn read_report(state: &AppState, request: Read) -> Result<Value> {
    if state.is_paused() {
        return Ok(Value::Null);
    }
    let db = state
        .dashboard_db
        .try_lock()
        .map_err(|_| anyhow::anyhow!("reader busy"))?;
    // Pin the WAL snapshot for the entire projection, including fallback dates.
    // Dropping the deferred transaction releases it even on an early return.
    let _snapshot = db.conn().unchecked_transaction()?;
    summary(
        &db,
        date_from_timestamp_ms(Utc::now().timestamp_millis(), request.offset),
        request.offset,
        request.night.as_deref(),
    )
}

async fn session<S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin>(
    mut ws: tokio_tungstenite::WebSocketStream<S>,
    active: impl Fn() -> bool,
    paused: impl Fn() -> bool,
    project: impl Fn(Read) -> Result<Value> + Clone + Send + 'static,
) -> Result<()> {
    use tokio::time::{interval, sleep_until, timeout, Instant, MissedTickBehavior};
    let mut heartbeat = interval(PING);
    heartbeat.set_missed_tick_behavior(MissedTickBehavior::Skip);
    let mut deadline = Instant::now() + DEADLINE;
    let mut jobs = tokio::task::JoinSet::new();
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
                let (id, report): (String,Result<Value>) = done.expect("nonempty report set")?;
                if !active() { break; }
                match report {
                    _ if paused() => json!({"id":id,"state":"paused"}),
                    Ok(Value::Null) => json!({"id":id,"state":"paused"}),
                    Ok(report) => json!({"id":id,"state":"online","report":report}),
                    Err(_) => json!({"id":id,"state":"offline"}),
                }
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
                        ensure!(text.len() < 128);
                        let read: Read = serde_json::from_str(&text)?;
                        ensure!(read.id.len() == 36 && (-720..=840).contains(&read.offset));
                        if !active() { break; }
                        if jobs.is_empty() {
                            let project = project.clone();
                            jobs.spawn_blocking(move || (read.id.clone(), project(read)));
                            continue;
                        }
                        // Never queue another expensive projection behind an
                        // expired browser request. The relay coalesces duplicates.
                        json!({"id":read.id,"state":"offline"})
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
    let (ws, _) = tokio::time::timeout(IO_TIMEOUT, connect_async(request)).await??;
    let reader = state.clone();
    session(
        ws,
        || linked(state, &cfg),
        || state.is_paused(),
        move |r| read_report(&reader, r),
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
    use pulsebridge_core::db::MasterKey;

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
            };
            let report = read_report(&state, read).unwrap();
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
        let task = tokio::spawn(session(ws, || true, || false, |_| Ok(Value::Null)));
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
        let task = tokio::spawn(session(ws, || true, || false, |_| Ok(json!({}))));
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
            || true,
            move || flag.load(Ordering::SeqCst),
            move |_| {
                tx.blocking_send(()).unwrap();
                wait.lock()
                    .unwrap()
                    .recv_timeout(Wait::from_secs(5))
                    .unwrap();
                Ok(json!({}))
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
        assert_eq!(
            web["workouts"][0]["sources"][0],
            phone.canonical_workouts[0].primary_source_label
        );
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
        assert_eq!(daily["strain"], health.strain.daily_load.unwrap());
        assert_eq!(daily["resting"], health.resting_hr.latest_bpm.unwrap());
        assert_eq!(daily["steps"], health.daily_activity.steps.unwrap());
        assert_eq!(
            web["sources"]["steps"],
            json!(health.daily_activity.sources)
        );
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
        assert_eq!(hrv["source"], selected.source_label);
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
