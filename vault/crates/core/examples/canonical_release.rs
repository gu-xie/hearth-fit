//! Volume fixture at the v1 publication boundary. Distinct live records, not raw events.
//! The separate New Year test exercises the writer, dedupe, edits and tombstones.
use anyhow::{ensure, Result};
use chrono::{Days, NaiveDate};
use pulsebridge_core::{
    canonical_v1::snapshot_hash,
    db::{Database, MasterKey},
};
use rusqlite::params;
use serde_json::json;
use std::io::{Read, Write};
use std::time::Instant;

const DAYS: u64 = 24_000;
const PER_DAY: u64 = 199;
const REVISION: i64 = 242;

fn main() -> Result<()> {
    let root = tempfile::tempdir()?;
    let path = root.path().join("volume.db");
    let key = MasterKey::from_bytes([42; 32]);
    let mut db = Database::open_file(&path, &key)?;
    let today = NaiveDate::from_ymd_opt(2027, 1, 1).unwrap();
    let start = Instant::now();
    db.conn()
        .execute_batch("DELETE FROM canonical_v1_records")?;
    for day in 0..DAYS {
        let date = today - Days::new(DAYS - day - 1);
        let tx = db.conn_mut().transaction()?;
        {
            let mut insert = tx.prepare_cached("INSERT INTO canonical_v1_records(kind,id,revision,reporting_date,data_json) VALUES(?1,?2,?3,?4,?5)")?;
            let mut efforts = Vec::new();
            for i in 0..PER_DAY {
                let id = format!("w{:07}", day * PER_DAY + i);
                let start = date
                    .and_hms_opt(0, 0, 0)
                    .unwrap()
                    .and_utc()
                    .timestamp_millis()
                    + i as i64 * 300_000;
                let data = json!({"date":date,"start_ms":start,"end_ms":start+60000,"active_ms":60000,
                    "title":"Walk","subtype":"walking","sets":[],"review_ids":[],"effort":2,
                    "effort_method":"auto_met","distance_mm":null,"active_energy_mkcal":null,
                    "sources":[{"ecosystem":"health_connect","origin_record_id":id,"device_id":"synthetic","revision":1}],
                    "hr":{"sample_count":0,"mean_bpm":null,"peak_bpm":null,"ecosystems":[]}});
                insert.execute(params!["workout", id, REVISION, date, data.to_string()])?;
                efforts.push(json!({"id":id,"effort":2}));
            }
            let data = json!({"date":date,"steps":8200,"distance_mm":null,"active_energy_mkcal":null,
                "sleep":null,"hrv_milli_ms":null,"hrv_method":null,"rhr_milli_bpm":null,"readiness":null,
                "strain_milli":8200+400*PER_DAY,"workout_efforts":efforts,"source_counts":{"health_connect":PER_DAY}});
            insert.execute(params!["day", date, REVISION, date, data.to_string()])?;
        }
        tx.commit()?;
    }
    let tx = db.conn_mut().transaction()?;
    tx.execute("INSERT INTO canonical_v1_records(kind,id,revision,data_json) VALUES('sources','all',?1,?2)",
        params![REVISION,json!({"source_counts":{"health_connect":DAYS*PER_DAY}}).to_string()])?;
    tx.execute("INSERT INTO canonical_v1_records(kind,id,revision,reporting_date,data_json) VALUES('today','today',?1,?2,?3)",
        params![REVISION,today,json!({"date":today,"steps":8200,"sleep":null,"readiness":null,"message":"No sleep recorded last night","strain_milli":8200+400*PER_DAY}).to_string()])?;
    tx.execute(
        "UPDATE canonical_v1_meta SET revision=?1, reporting_time_zone='UTC',today=?2",
        params![REVISION, today],
    )?;
    tx.commit()?;
    drop(db);
    let db = Database::open_file_readonly(&path, &key)?;
    let (records,bytes):(u64,u64)=db.conn().query_row("SELECT COUNT(*), SUM(length(CAST(data_json AS BLOB))) FROM canonical_v1_records WHERE valid_to IS NULL AND data_json IS NOT NULL",[],|r|Ok((r.get(0)?,r.get(1)?)))?;
    ensure!(records == DAYS * (1 + PER_DAY) + 2);
    eprintln!(
        "Reopened {records} records, {bytes} payload bytes in {:.2}s",
        start.elapsed().as_secs_f64()
    );
    if let Some(file) = std::env::var_os("CANONICAL_VOLUME_ROWS") {
        use std::io::BufWriter;
        let mut out = BufWriter::new(std::fs::File::create_new(file)?);
        writeln!(
            out,
            "{}",
            json!({"version":1,"role":"vault","revision":REVISION,
            "reporting_time_zone":"UTC","reporting_date":today})
        )?;
        let mut stmt = db.conn().prepare(
            "SELECT kind,id,data_json FROM canonical_v1_records
             WHERE valid_to IS NULL AND data_json IS NOT NULL ORDER BY kind,id",
        )?;
        let mut cursor = stmt.query([])?;
        while let Some(row) = cursor.next()? {
            writeln!(
                out,
                r#"{{"record":{{"kind":{},"id":{},"data":{}}}}}"#,
                json!(row.get::<_, String>(0)?),
                json!(row.get::<_, String>(1)?),
                row.get::<_, String>(2)?
            )?;
        }
        out.flush()?;
    }
    let hash = snapshot_hash(&db)?;
    drop(db);
    let pages = concurrent_reads(&path, &key, today)?;
    println!(
        "{}",
        json!({"pages_ns":pages,"records":records,"payload_bytes":bytes,"revision":REVISION,"reporting_time_zone":"UTC","reporting_date":today,"snapshot":hash})
    );
    Ok(())
}

// Isolate Vault-side latency from full-pull and phone measurements. A new
// read-only connection, a real overlapping writer, v2 seal/open and decode
// are all inside the interval. Never count this as a durable phone commit.
fn concurrent_reads(path: &std::path::Path, key: &MasterKey, today: NaiveDate) -> Result<Vec<u64>> {
    use pulsebridge_core::{
        canonical_triage::{
            ingest_canonical_health_batch, CanonicalBodyIngestItem, CanonicalHealthIngestRequest,
        },
        e2ee::{open_authenticated_envelope, seal_authenticated_envelope, E2eeKeypair},
    };
    let mut writer = Database::open_file(path, key)?;
    let phone = E2eeKeypair::generate();
    let vault = E2eeKeypair::generate();
    let route = "/api/v1/sync/canonical/v1/snapshot";
    let mut bridge = None;
    if std::env::var_os("CANONICAL_PHONE_PAGES").is_some() {
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0))?;
        println!("{}", listener.local_addr()?.port());
        std::io::stdout().flush()?;
        let (mut socket, _) = listener.accept()?;
        let mut public = [0; 64];
        socket.read_exact(&mut public)?;
        socket.write_all(vault.public_hex().as_bytes())?;
        bridge = Some((socket, String::from_utf8(public.to_vec())?));
    }
    let mut samples = Vec::new();
    for n in 0..20 {
        let through = today - Days::new(1 + n * 1000);
        let from = through - Days::new(89);
        let batch = CanonicalHealthIngestRequest {
            body_samples: vec![CanonicalBodyIngestItem {
                origin_record_id: format!("synthetic-{n}"),
                metric_type: "blood_pressure".into(),
                value_kind: Some("paired".into()),
                value: 118.,
                secondary_value: Some(76.),
                recorded_date: "2026-12-30".into(),
                recorded_at_ms: 1_798_619_000_000 + n as i64,
                source_revision: Some(1),
                ..Default::default()
            }],
            ..Default::default()
        };
        if let Some((socket, _)) = bridge.as_mut() {
            let mut index = [0];
            socket.read_exact(&mut index)?;
            ensure!(index[0] as u64 == n);
        }
        let start = Instant::now();
        std::thread::scope(|scope| -> Result<()> {
            let worker = scope.spawn(|| {
                ingest_canonical_health_batch(&mut writer, "android", "synthetic", &batch)
            });
            let db = Database::open_file_readonly(path, key)?;
            let mut q=db.conn().prepare("SELECT kind,id,revision,data_json FROM canonical_v1_records
                WHERE reporting_date BETWEEN ?1 AND ?2 AND valid_to IS NULL AND data_json IS NOT NULL
                ORDER BY reporting_date,kind,id")?;
            let mut rows = q.query(params![from, through])?;
            let mut records = Vec::new();
            while let Some(r) = rows.next()? {
                records.push(json!({"kind":r.get::<_,String>(0)?,"id":r.get::<_,String>(1)?,"revision":r.get::<_,i64>(2)?,
                    "data":serde_json::from_str::<serde_json::Value>(&r.get::<_,String>(3)?)?,"replaced_by":null}));
            }
            if let Some((socket, recipient)) = bridge.as_mut() {
                ensure!(records.len() == 90 * (PER_DAY + 1) as usize);
                records.push(
                    json!({"kind":"sources","id":"all","revision":REVISION,"replaced_by":null,
                    "data":{"source_counts":{"health_connect":90*PER_DAY}}}),
                );
                records.push(
                    json!({"kind":"today","id":"today","revision":REVISION,"replaced_by":null,
                    "data":{"date":through,"steps":8200,"strain_milli":8200+400*PER_DAY,
                    "sleep":null,"readiness":null,"message":"No sleep recorded last night"}}),
                );
                records.sort_unstable_by(|a, b| {
                    (a["kind"].as_str(), a["id"].as_str())
                        .cmp(&(b["kind"].as_str(), b["id"].as_str()))
                });
                // Pack the complete range at the production transfer granularity.
                let mut page = Vec::new();
                let mut bytes = 0;
                let mut index = 0;
                let mut send = |items: &[serde_json::Value], next: Option<usize>| -> Result<()> {
                    let body = serde_json::to_vec(
                        &json!({"version":1,"revision":REVISION,"reporting_time_zone":"UTC",
                        "records":items,"next_cursor":next.map(|i|format!("sample-{i}")),
                        "changes_cursor":next.is_none().then_some("synthetic")}),
                    )?;
                    let sealed = serde_json::to_vec(&seal_authenticated_envelope(
                        &vault,
                        recipient,
                        "synthetic",
                        "GET",
                        route,
                        &body,
                    )?)?;
                    socket.write_all(&u32::try_from(sealed.len())?.to_be_bytes())?;
                    socket.write_all(&sealed)?;
                    Ok(())
                };
                for record in records {
                    let size = serde_json::to_vec(&record)?.len();
                    if !page.is_empty() && bytes + size > 1024 * 1024 {
                        index += 1;
                        send(&page, Some(index))?;
                        page.clear();
                        bytes = 0;
                    }
                    bytes += size;
                    page.push(record);
                }
                ensure!(worker.join().unwrap()?.accepted_body == 1);
                send(&page, None)?;
                return Ok(());
            }
            let payload = serde_json::to_vec(
                &json!({"version":1,"revision":REVISION,"reporting_time_zone":"UTC",
                "records":records,"next_cursor":null,"changes_cursor":"synthetic"}),
            )?;
            let wire = serde_json::to_vec(&seal_authenticated_envelope(
                &vault,
                &phone.public_hex(),
                "synthetic",
                "GET",
                route,
                &payload,
            )?)?;
            let plain = open_authenticated_envelope(
                &phone,
                &vault.public_hex(),
                "GET",
                route,
                &serde_json::from_slice(&wire)?,
            )?;
            let page: serde_json::Value = serde_json::from_slice(&plain)?;
            ensure!(page["records"].as_array().unwrap().len() == 90 * (PER_DAY + 1) as usize);
            ensure!(worker.join().unwrap()?.accepted_body == 1);
            Ok(())
        })?;
        samples.push(start.elapsed().as_nanos() as u64);
    }
    Ok(samples)
}
