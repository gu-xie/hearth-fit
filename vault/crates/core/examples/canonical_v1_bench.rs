//! cargo run --release -p pulsebridge-core --example canonical_v1_bench
//! Fresh SQLCipher handles, real projection, v2 seal/open and JSON decode.
//! Excludes network, HTTP routing, cursor sealing and replica disk writes.
use anyhow::{ensure, Result};
use chrono::{Days, NaiveDate};
use pulsebridge_core::{
    canonical_v1::refresh,
    db::{Database, MasterKey},
    e2ee::{open_authenticated_envelope, seal_authenticated_envelope, E2eeKeypair},
};
use rusqlite::{params, Rows};
use serde_json::{json, Value};
use std::time::Instant;

const DAYS: u64 = 10000;
const PATH: &str = "/api/v1/sync/canonical/v1/snapshot";
struct Transport {
    vault: E2eeKeypair,
    phone: E2eeKeypair,
}
impl Transport {
    fn page(&self, mut rows: Rows<'_>, rev: i64) -> Result<Vec<Value>> {
        let mut records = vec![];
        while let Some(row) = rows.next()? {
            let data: Value = serde_json::from_str(&row.get::<_, String>(3)?)?;
            records.push(
                json!({"kind":row.get::<_,String>(0)?,"id":row.get::<_,String>(1)?,
                "revision":row.get::<_,i64>(2)?,"data":data,"replaced_by":null}),
            );
        }
        let bytes = serde_json::to_vec(
            &json!({"version":1,"revision":rev,"reporting_time_zone":"UTC","records":records,
            "next_cursor":null,"changes_cursor":"synthetic"}),
        )?;
        let envelope = seal_authenticated_envelope(
            &self.vault,
            &self.phone.public_hex(),
            "fixture",
            "GET",
            PATH,
            &bytes,
        )?;
        let wire = serde_json::to_vec(&envelope)?;
        let decoded = open_authenticated_envelope(
            &self.phone,
            &self.vault.public_hex(),
            "GET",
            PATH,
            &serde_json::from_slice(&wire)?,
        )?;
        let mut page: Value = serde_json::from_slice(&decoded)?;
        ensure!(page["revision"] == rev);
        Ok(serde_json::from_value(page["records"].take())?)
    }
}

fn main() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let path = dir.path().join("synthetic.db");
    let key = MasterKey::from_bytes([87; 32]);
    let first = NaiveDate::from_ymd_opt(1999, 1, 1).unwrap();
    let mut db = Database::open_file(&path, &key)?;
    let tx = db.conn_mut().transaction()?;
    tx.execute_batch("INSERT INTO training_preferences VALUES('global','reporting_time_zone','\"UTC\"','vault','fixture',1,'now')")?;
    for i in 0..DAYS {
        let day = first + Days::new(i);
        for eco in ["ios", "android"] {
            tx.prepare_cached("INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,start_time,end_time,int_value,ingested_at)
                VALUES(?1,?2,?1,?2,'watch','steps',?3||'T08:00:00Z',?3||'T09:00:00Z',?4,'now')")?
                .execute(params![format!("{eco}-{i}"),eco,day,1000+i%5000])?;
        }
        if i % 10 == 0 {
            tx.prepare_cached("INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at)
                VALUES(?1,'ios',?1,'ios','running','running','Run',?2||'T08:00:00Z',?2||'T09:00:00Z',3600,3300,'none','now')")?.execute(params![format!("w{i}"),day])?;
        }
    }
    tx.commit()?;
    let rev = refresh(&mut db, 1_800_000_000_000)?;
    drop(db);
    let transport = Transport {
        vault: E2eeKeypair::generate(),
        phone: E2eeKeypair::generate(),
    };
    let start = Instant::now();
    let db = Database::open_file_readonly(&path, &key)?;
    let mut query=db.conn().prepare("SELECT kind,id,revision,vault_unpack(data_json) FROM canonical_v1_records
        WHERE (kind,id)>(?1,?2) AND revision<=?3 AND (valid_to IS NULL OR valid_to>?3) AND data_json IS NOT NULL ORDER BY kind,id LIMIT 256")?;
    let mut count = 0;
    let mut cursor = (String::new(), String::new());
    loop {
        let rows = transport.page(query.query(params![cursor.0, cursor.1, rev])?, rev)?;
        for row in &rows {
            let key = (
                row["kind"].as_str().unwrap().to_owned(),
                row["id"].as_str().unwrap().to_owned(),
            );
            ensure!(key > cursor);
            cursor = key;
        }
        count += rows.len();
        if rows.len() < 256 {
            break;
        }
    }
    let elapsed = start.elapsed().as_secs_f64();
    ensure!(count == DAYS as usize + 1002);
    drop(query);
    drop(db);
    let mut times = vec![];
    for i in 0..100 {
        let date = first + Days::new(i * 97);
        let start = Instant::now();
        let db = Database::open_file_readonly(&path, &key)?;
        let mut stmt=db.conn().prepare("SELECT kind,id,revision,vault_unpack(data_json) FROM canonical_v1_records WHERE reporting_date BETWEEN ?1 AND ?2
            AND valid_to IS NULL AND data_json IS NOT NULL ORDER BY reporting_date,kind,id")?;
        let rows = transport.page(stmt.query(params![date, date + Days::new(89)])?, rev)?;
        times.push(start.elapsed().as_secs_f64() * 1000.);
        ensure!(rows.len() == 99);
    }
    times.sort_by(f64::total_cmp);
    let rate = count as f64 / elapsed;
    println!(
        "{count} records in {elapsed:.3}s = {rate:.0} records/s. 90 days x 100, p95 {:.2} ms",
        times[94]
    );
    ensure!(rate >= 5000. && times[94] < 500.);
    Ok(())
}
