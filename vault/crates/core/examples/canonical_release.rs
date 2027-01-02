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
    // Measure all three files while the writer still owns the WAL and SHM.
    // Closing the last handle first can silently remove both sidecars.
    let checkpoint = db
        .conn()
        .query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, i64>(1)?,
                r.get::<_, i64>(2)?,
            ))
        })?;
    ensure!(checkpoint == (0, 0, 0), "checkpoint busy or incomplete");
    let main = path.metadata()?.len();
    let wal = path.with_extension("db-wal").metadata()?.len();
    let shm = path.with_extension("db-shm").metadata()?.len();
    let total = main + wal + shm;
    let disk = json!({"db_bytes":main,"wal_bytes":wal,"shm_bytes":shm,"total_bytes":total});
    eprintln!("Post-TRUNCATE {disk}");
    ensure!(wal == 0 && shm > 0 && main > 0);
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
    let plan = db
        .conn()
        .prepare(
            "EXPLAIN QUERY PLAN SELECT kind,id,revision,data_json FROM canonical_v1_records
        WHERE reporting_date BETWEEN ?1 AND ?2 AND valid_to IS NULL AND data_json IS NOT NULL
        ORDER BY reporting_date,kind,id",
        )?
        .query_map(params![today - Days::new(89), today], |row| {
            row.get::<_, String>(3)
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    eprintln!("90-day query plan: {plan:?}");
    let hash = snapshot_hash(&db)?;
    drop(db);
    let pages = concurrent_reads(&path, &key, today)?;
    println!(
        "{}",
        json!({"storage":disk,"concurrent_imports":if pages.is_empty() { 1 } else { pages.len() },"pages_ns":pages,"records":records,"payload_bytes":bytes,"revision":REVISION,"reporting_time_zone":"UTC","reporting_date":today,"snapshot":hash})
    );
    Ok(())
}

// Isolate Vault-side latency from full-pull and phone measurements. A new
// read-only connection, a real overlapping writer, v2 seal/open and decode
// are all inside the interval. Never count this as a durable phone commit.
fn concurrent_reads(path: &std::path::Path, key: &MasterKey, today: NaiveDate) -> Result<Vec<u64>> {
    use pulsebridge_core::{
        canonical_triage::ingest_canonical_health_batch,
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
    if let Some((socket, recipient)) = bridge.as_mut() {
        let mut op = [0];
        socket.read_exact(&mut op)?;
        if op[0] == 255 {
            full_pull(path, key, &mut writer, socket, &vault, recipient)?;
            return Ok(Vec::new());
        }
        ensure!(op[0] == 0);
    }
    let mut samples = Vec::new();
    for n in 0..20 {
        let through = today - Days::new(1 + n * 1000);
        let from = through - Days::new(89);
        let batch = batch(n);
        if let Some((socket, _)) = bridge.as_mut().filter(|_| n != 0) {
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
            // Match the server's RawValue path. Do not materialize the JSON
            // tree or clone it into a second tree just to size a frame.
            let mut records = Vec::new();
            while let Some(r) = rows.next()? {
                records.push((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, i64>(2)?,
                    r.get::<_, String>(3)?,
                ));
            }
            ensure!(records.len() == 90 * (PER_DAY + 1) as usize);
            if let Some((socket, recipient)) = bridge.as_mut() {
                records.push((
                    "sources".into(),
                    "all".into(),
                    REVISION,
                    json!({"source_counts":{"health_connect":90*PER_DAY}}).to_string(),
                ));
                records.push((
                    "today".into(),
                    "today".into(),
                    REVISION,
                    json!({"date":through,"steps":8200,"strain_milli":8200+400*PER_DAY,
                    "sleep":null,"readiness":null,"message":"No sleep recorded last night"})
                    .to_string(),
                ));
                records.sort_unstable_by(|a, b| (&a.0, &a.1).cmp(&(&b.0, &b.1)));
                let mut stream = Snapshot::new(socket, &vault, recipient);
                for (kind, id, revision, data) in records {
                    stream.push(&kind, &id, revision, &data)?;
                }
                ensure!(worker.join().unwrap()?.accepted_body == 1);
                stream.flush(true)?;
                return Ok(());
            }
            let mut payload = header();
            for (kind, id, revision, data) in records {
                append(&mut payload, &kind, &id, revision, &data)?;
            }
            finish(&mut payload, None);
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

fn header() -> Vec<u8> {
    br#"{"version":1,"revision":242,"reporting_time_zone":"UTC","records":["#.to_vec()
}

fn append(buf: &mut Vec<u8>, kind: &str, id: &str, revision: i64, data: &str) -> Result<()> {
    if buf.last() != Some(&b'[') {
        buf.push(b',');
    }
    write!(
        buf,
        r#"{{"revision":{revision},"kind":{},"id":{},"data":{data},"replaced_by":null}}"#,
        serde_json::to_string(kind)?,
        serde_json::to_string(id)?
    )?;
    Ok(())
}

fn finish(buf: &mut Vec<u8>, next: Option<usize>) {
    match next {
        Some(index) => write!(
            buf,
            r#"],"next_cursor":"sample-{index}","changes_cursor":null}}"#
        )
        .unwrap(),
        None => buf.extend_from_slice(br#"],"next_cursor":null,"changes_cursor":"synthetic"}"#),
    }
}

use pulsebridge_core::e2ee::E2eeKeypair;
struct Snapshot<'a> {
    socket: &'a mut std::net::TcpStream,
    vault: &'a E2eeKeypair,
    recipient: &'a str,
    frame: Vec<u8>,
    zlib: bool,
    index: usize,
}

impl<'a> Snapshot<'a> {
    fn new(
        socket: &'a mut std::net::TcpStream,
        vault: &'a E2eeKeypair,
        recipient: &'a str,
    ) -> Self {
        Self {
            socket,
            vault,
            recipient,
            frame: header(),
            zlib: std::env::var_os("CANONICAL_ANDROID_ENCODING").is_some(),
            index: 0,
        }
    }

    fn push(&mut self, kind: &str, id: &str, revision: i64, data: &str) -> Result<()> {
        let before = self.frame.len();
        append(&mut self.frame, kind, id, revision, data)?;
        if self.frame.len() > 1024 * 1024 && self.frame[before] == b',' {
            let tail = self.frame.split_off(before);
            self.flush(false)?;
            self.frame.extend_from_slice(&tail[1..]);
        }
        Ok(())
    }

    fn flush(&mut self, terminal: bool) -> Result<()> {
        self.index += 1;
        finish(&mut self.frame, (!terminal).then_some(self.index));
        let body = pulsebridge_core::canonical_v1::encode_page(
            std::mem::replace(&mut self.frame, header()),
            self.zlib,
        );
        let sealed = serde_json::to_vec(&pulsebridge_core::e2ee::seal_authenticated_envelope(
            self.vault,
            self.recipient,
            "synthetic",
            "GET",
            "/api/v1/sync/canonical/v1/snapshot",
            &body,
        )?)?;
        self.socket
            .write_all(&u32::try_from(sealed.len())?.to_be_bytes())?;
        self.socket.write_all(&sealed)?;
        Ok(())
    }
}

use pulsebridge_core::canonical_triage::{CanonicalBodyIngestItem, CanonicalHealthIngestRequest};

fn batch(n: u64) -> CanonicalHealthIngestRequest {
    CanonicalHealthIngestRequest {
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
    }
}

// Snapshot the original version intervals even when ingestion changes today's
// projection. Commit a real body import before delivering the terminal frame.
fn full_pull(
    path: &std::path::Path,
    key: &MasterKey,
    writer: &mut Database,
    socket: &mut std::net::TcpStream,
    vault: &E2eeKeypair,
    recipient: &str,
) -> Result<()> {
    use pulsebridge_core::canonical_triage::ingest_canonical_health_batch;
    let db = Database::open_file_readonly(path, key)?;
    let mut q = db.conn().prepare(
        "SELECT kind,id,revision,vault_unpack(data_json) FROM canonical_v1_records
        WHERE revision<=?1 AND (valid_to IS NULL OR valid_to>?1) AND data_json IS NOT NULL
        ORDER BY kind,id",
    )?;
    let mut rows = q.query([REVISION])?;
    std::thread::scope(|scope| -> Result<()> {
        let worker = scope.spawn(|| -> Result<()> {
            let before = writer.conn().total_changes();
            let receipt =
                ingest_canonical_health_batch(writer, "android", "synthetic", &batch(DAYS))?;
            ensure!(receipt.accepted_body == 1 && writer.conn().total_changes() > before);
            Ok(())
        });
        let mut stream = Snapshot::new(socket, vault, recipient);
        let mut count = 0;
        while let Some(r) = rows.next()? {
            stream.push(
                r.get_ref(0)?.as_str()?,
                r.get_ref(1)?.as_str()?,
                r.get(2)?,
                r.get_ref(3)?.as_str()?,
            )?;
            count += 1;
        }
        ensure!(count == DAYS * (PER_DAY + 1) + 2);
        worker.join().unwrap()?;
        stream.flush(true)?;
        Ok(())
    })?;
    // Drain changes caused by the concurrent import (including any rollover)
    // before closing and reopening the phone for the unchanged request.
    let mut checkpoint = REVISION;
    for op in [253u8, 254] {
        let mut request = [0u8; 9];
        socket.read_exact(&mut request)?;
        ensure!(request[0] == op && request[1..] == checkpoint.to_be_bytes());
        let before = writer.conn().total_changes();
        let head =
            pulsebridge_core::canonical_v1::refresh(writer, chrono::Utc::now().timestamp_millis())?;
        if op == 254 {
            ensure!(head == checkpoint && writer.conn().total_changes() == before);
        }
        let mut query = writer.conn().prepare(
            "SELECT revision,kind,id,vault_unpack(data_json),replaced_by FROM canonical_v1_records
            WHERE revision>?1 AND revision<=?2 ORDER BY revision,kind,id",
        )?;
        let mut changes = Vec::new();
        let mut events = query.query(params![checkpoint, head])?;
        while let Some(r) = events.next()? {
            changes.push(json!({"revision":r.get::<_,i64>(0)?, "kind":r.get::<_,String>(1)?,
                "id":r.get::<_,String>(2)?, "data":serde_json::from_str::<serde_json::Value>(r.get_ref(3)?.as_str_or_null()?.unwrap_or("null"))?,
                "replaced_by":r.get::<_,Option<String>>(4)?}));
        }
        let body = serde_json::to_vec(
            &json!({"version":1,"reporting_time_zone":"UTC","revision":head,
            "records":changes,"next_cursor":null,"changes_cursor":format!("checkpoint-{head}")}),
        )?;
        let body = pulsebridge_core::canonical_v1::encode_page(
            body,
            std::env::var_os("CANONICAL_ANDROID_ENCODING").is_some(),
        );
        let wire = serde_json::to_vec(&pulsebridge_core::e2ee::seal_authenticated_envelope(
            vault,
            recipient,
            "synthetic",
            "GET",
            "/api/v1/sync/canonical/v1/changes",
            &body,
        )?)?;
        socket.write_all(&u32::try_from(wire.len())?.to_be_bytes())?;
        socket.write_all(&wire)?;
        eprintln!(
            "change probe {op}: {head}, {} mutations, {} envelope bytes",
            changes.len(),
            wire.len()
        );
        checkpoint = head;
    }
    Ok(())
}
