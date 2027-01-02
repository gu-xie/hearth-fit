//! Run via npm run bench:replication in cloud/. Miniflare hosts the real
//! Worker, D1 and phone Durable Object. Pipes bridge its WebSocket to session.
use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use chrono::NaiveDate;
use pulsebridge_core::{
    canonical_triage::ingest_canonical_health_batch,
    canonical_v1,
    db::{Database, MasterKey},
    e2ee::{open_authenticated_envelope, sha256_hex, E2eeKeypair},
};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};
use std::{path::Path, process::Stdio, time::Instant};
use tokio::{
    io::{AsyncBufReadExt, AsyncWriteExt, BufReader},
    process::Command,
};
use tokio_tungstenite::{tungstenite::protocol::Role, WebSocketStream};

const DAYS: i64 = 10000;
const EXPECTED: i64 = DAYS + DAYS / 5 + 2;
const SAMPLES: usize = 20;

fn date(i: i64) -> NaiveDate {
    NaiveDate::from_ymd_opt(1995, 1, 1).unwrap() + chrono::Duration::days(i)
}

// Populate raw history once. Only the core writer creates canonical records.
fn seed(db: &mut Database) -> Result<i64> {
    let tx = db.conn_mut().transaction()?;
    tx.execute_batch(r#"INSERT INTO training_preferences VALUES('global','reporting_time_zone','"UTC"','vault','fixture',1,'now')"#)?;
    for i in 0..DAYS {
        tx.prepare_cached("INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,start_time,end_time,int_value,ingested_at)
            VALUES(?1,'ios',?1,'fixture','watch','steps',?2||'T08:00:00Z',?2||'T09:00:00Z',?3,'now')")?
            .execute(params![format!("activity-{i}"),date(i),1000+i])?;
        if i % 5 == 0 {
            tx.prepare_cached("INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at)
                VALUES(?1,'ios',?1,'fixture','running','running','Run',?2||'T08:00:00Z',?2||'T09:00:00Z',3600,3300,'none','now')")?
                .execute(params![format!("workout-{i}"),date(i)])?;
        }
    }
    tx.commit()?;
    canonical_v1::refresh(db, chrono::Utc::now().timestamp_millis())
}

fn ingest(state: &AppState, round: usize) -> Result<()> {
    let samples: Vec<_> = (0..90)
        .map(|i| {
            let day = date(i);
            json!({"origin_record_id":format!("activity-{i}"),"metric_type":"steps",
            "start_time":format!("{day}T08:00:00Z"),"end_time":format!("{day}T09:00:00Z"),
            "int_value":8000+round,"source_revision":2+round})
        })
        .collect();
    let request = serde_json::from_value(json!({"activity_samples":samples}))?;
    let response =
        ingest_canonical_health_batch(&mut state.db.lock().unwrap(), "ios", "fixture", &request)?;
    ensure!(response.accepted_activity == 90);
    Ok(())
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires Miniflare, run npm run bench:replication from cloud"]
async fn canonical_relay_benchmark() -> Result<()> {
    let temp = tempfile::tempdir()?;
    let key = MasterKey::from_bytes([41; 32]);
    let phone = E2eeKeypair::generate();
    let db = Database::open_file(&temp.path().join("synthetic.db"), &key)?;
    let state = AppState::new(db, &key, None, None, false)?;
    let digest = sha256_hex(b"synthetic pairing");
    let initial = {
        let mut db = state.db.lock().unwrap();
        db.conn().execute("INSERT INTO devices(id,ecosystem,device_tier,display_name,api_token_hash,e2ee_public_key_hex,created_at)
        VALUES('fixture','ios','phone','Fixture',?1,?2,'2026-01-01T00:00:00Z')",params![digest,phone.public_hex()])?;
        seed(&mut db)?
    };
    let replica = temp.path().join("phone.db");
    Connection::open(&replica)?.execute_batch(
        "CREATE TABLE records(kind TEXT,id TEXT,row_json TEXT,PRIMARY KEY(kind,id));
        CREATE TABLE checkpoint(id INTEGER PRIMARY KEY,cursor TEXT);",
    )?;
    let router = pulsebridge_server::routes::phone_relay_router(state.clone());
    let (a, b) = tokio::io::duplex(65536);
    let ws = WebSocketStream::from_raw_socket(a, Role::Client, None).await;
    let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
    let agent = tokio::spawn(async move { session(ws, &router, || true).await });
    let mut worker = Command::new("node")
        .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../cloud"))
        .arg(".wrangler/replicationRelay.mjs")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .kill_on_drop(true)
        .spawn()?;
    let mut send = worker.stdin.take().unwrap();
    let mut receive = BufReader::new(worker.stdout.take().unwrap()).lines();
    let setup = json!({"credential":sha256_hex(format!("hearthfit-relay-v1:{digest}").as_bytes()),
        "vaultKey":STANDARD.encode(state.e2ee.public_bytes()),"phoneKey":STANDARD.encode(phone.public_bytes())});
    send.write_all(format!("{setup}\n").as_bytes()).await?;
    ensure!(receive.next_line().await?.as_deref() == Some("ready"));
    let mut latencies = vec![];
    let mut full_bytes = 0;
    let mut full_tunnel_bytes = 0;
    // During each measured transfer publish the next 90-day edit after
    // the server has pinned this page. Drain the final edit before relaunch.
    for round in 0..=SAMPLES + 2 {
        let started = Instant::now();
        let mut client = Connection::open(&replica)?;
        let tx = client.transaction()?;
        let mut token: Option<String> = tx
            .query_row("SELECT cursor FROM checkpoint WHERE id=1", [], |r| r.get(0))
            .optional()?;
        let path = if round == 0 {
            "/api/v1/sync/canonical/v1/snapshot"
        } else {
            "/api/v1/sync/canonical/v1/changes"
        };
        let mut bytes = 0;
        let mut tunnel_bytes = 0;
        let mut count = 0;
        let mut pages = 0;
        let mut write = None;
        loop {
            let url = match token {
                Some(t) => format!("{path}?cursor={t}"),
                None => path.to_owned(),
            };
            send.write_all(format!("{url}\n").as_bytes()).await?;
            let frame = receive
                .next_line()
                .await?
                .ok_or_else(|| anyhow::anyhow!("relay disconnected"))?;
            tunnel_bytes += frame.len();
            peer.send(Message::Text(frame.into())).await?;
            while let Some(msg) = peer.next().await {
                if let Message::Text(response) = msg? {
                    if pages == 0 && round <= SAMPLES {
                        let vault = state.clone();
                        write = Some(tokio::task::spawn_blocking(move || ingest(&vault, round)));
                    }
                    tunnel_bytes += response.len();
                    send.write_all(response.as_bytes()).await?;
                    send.write_all(b"\n").await?;
                    break;
                }
            }
            let body = receive
                .next_line()
                .await?
                .ok_or_else(|| anyhow::anyhow!("relay failed"))?;
            bytes += body.len() + "/phone".len() + url.len();
            let plain = open_authenticated_envelope(
                &phone,
                &state.e2ee.public_hex(),
                "GET",
                path,
                &serde_json::from_str(&body)?,
            )?;
            let page: Value = serde_json::from_slice(&plain)?;
            ensure!(page["revision"] == initial + round.min(SAMPLES + 1) as i64);
            pages += 1;
            {
                let mut apply = tx.prepare("INSERT OR REPLACE INTO records VALUES(?1,?2,?3)")?;
                for record in page["records"].as_array().unwrap() {
                    if round > 0 {
                        ensure!(record["kind"] == "day" && record["data"]["steps"] == 7999 + round);
                    }
                    apply.execute(params![
                        record["kind"].as_str(),
                        record["id"].as_str(),
                        record.to_string()
                    ])?;
                    count += 1;
                }
            }
            token = page["next_cursor"].as_str().map(str::to_owned);
            if token.is_none() {
                tx.execute(
                    "INSERT OR REPLACE INTO checkpoint VALUES(1,?1)",
                    [page["changes_cursor"].as_str().unwrap()],
                )?;
                break;
            }
        }
        tx.commit()?;
        drop(client);
        let stored: i64 =
            Connection::open(&replica)?
                .query_row("SELECT count(*) FROM records", [], |r| r.get(0))?;
        ensure!(stored == EXPECTED);
        // Stop at durable reopen. The competing writer may still be busy
        // after the phone has finished. Join it before starting the next pull.
        let elapsed = started.elapsed();
        if let Some(writer) = write {
            writer.await??;
        }
        if round == 0 {
            ensure!(count == stored && pages > 1);
            full_bytes = bytes;
            full_tunnel_bytes = tunnel_bytes;
            let rate = count as f64 / elapsed.as_secs_f64();
            println!(
                "cold {count} rows, {pages} pages, {bytes} bytes in {elapsed:?}, {rate:.0} rows/s"
            );
            println!(
                "including concurrent writer {:?}, {tunnel_bytes} tunnel bytes",
                started.elapsed()
            );
            ensure!(rate >= 5000.);
        } else if round <= SAMPLES + 1 {
            ensure!(count == 90 && pages == 1);
            if round <= SAMPLES {
                latencies.push(elapsed);
            }
        } else {
            latencies.sort();
            let p95 = latencies[(SAMPLES * 95).div_ceil(100) - 1];
            println!("90 days, {SAMPLES} samples, p95 {p95:?}");
            println!(
                "unchanged {count} rows, {bytes} bytes, {:.5}% of full",
                100. * bytes as f64 / full_bytes as f64
            );
            println!(
                "unchanged {tunnel_bytes} tunnel bytes, {:.5}% of full",
                100. * tunnel_bytes as f64 / full_tunnel_bytes as f64
            );
            ensure!(tunnel_bytes * 100 <= full_tunnel_bytes);
            ensure!(p95 < Duration::from_millis(500) && count == 0 && bytes * 100 <= full_bytes);
        }
    }
    drop(send);
    ensure!(worker.wait().await?.success());
    peer.close(None).await?;
    agent.await??;
    Ok(())
}
