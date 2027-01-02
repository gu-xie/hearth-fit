//! cargo run --release -p pulsebridge-core --example report_reads -- 20
//! Synthetic SQLCipher only. Cold = new read-only connection (not a flushed OS
//! file system). Warm = repeat on that connection. Include JSON encoding.
use anyhow::Result;
use chrono::{Duration, NaiveDate};
use pulsebridge_core::{
    canonical_triage::build_canonical_trends,
    db::{Database, MasterKey},
    dedupe_bridge::sync_vault_to_dedupe_engine,
    health_read_set_store::build_canonical_health_sleep,
};
use sha2::{Digest, Sha256};
use std::{path::Path, time::Instant};

fn seed(db: &mut Database) -> Result<()> {
    let tx = db.conn_mut().transaction()?;
    tx.execute_batch(
        "CREATE TEMP TABLE days AS WITH RECURSIVE d(n) AS
         (VALUES(0) UNION ALL SELECT n+1 FROM d WHERE n<1199)
         SELECT n, unixepoch('2022-01-01')+86400*n AS t FROM d;
         CREATE TEMP TABLE minutes AS WITH RECURSIVE m(i) AS
         (VALUES(0) UNION ALL SELECT i+1 FROM m WHERE i<1439) SELECT i FROM m;
         CREATE TEMP TABLE sources(platform,shift);
         INSERT INTO sources VALUES ('ios',0),('android',30);
         INSERT INTO devices(id,ecosystem,device_tier,display_name,created_at)
         SELECT platform,platform,'watch',platform,'2022-01-01T00:00:00Z' FROM sources;
         INSERT INTO raw_hr_samples(id,ecosystem,origin_record_id,device_id,device_kind,sample_time,bpm,ingested_at)
         SELECT platform||t||'-'||i,platform,t||'-'||i,platform,'watch',
           strftime('%Y-%m-%dT%H:%M:%SZ',t+60*i+shift,'unixepoch'),60+i%25,'2025-04-15T00:00:00Z'
         FROM days CROSS JOIN minutes CROSS JOIN sources;
         WITH metrics(k) AS (VALUES('steps'),('distance_walk_run_m'),('active_calories_kcal'))
         INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,
          start_time,end_time,int_value,real_value,ingested_at)
         SELECT platform||k||t||'-'||i,platform,k||t||'-'||i,platform,'watch',k,
           strftime('%Y-%m-%dT%H:%M:%SZ',t+60*i+shift,'unixepoch'),
           strftime('%Y-%m-%dT%H:%M:%SZ',t+60*i+shift+300,'unixepoch'),
           CASE WHEN k='steps' THEN i%113 END,
           CASE WHEN k!='steps' THEN (i%20)*0.25 END,'2025-04-15T00:00:00Z'
         FROM days CROSS JOIN minutes CROSS JOIN sources CROSS JOIN metrics
         WHERE i>=420 AND i<1320 AND i%5=0;
         INSERT INTO raw_sleep_sessions(id,ecosystem,origin_record_id,device_id,device_kind,
           start_ms,end_ms,asleep_duration_ms,stages_json,updated_at)
         SELECT platform||n,platform,n,platform,'watch',(t-3600+shift)*1000,(t+25200)*1000,
           (28800-shift)*1000,(SELECT json_group_array(json_object('start_ms',(t-3600+shift+i*900)*1000,
           'end_ms',(t-2700+i*900)*1000,'stage',CASE i%3 WHEN 0 THEN 'deep' WHEN 1 THEN 'core' ELSE 'rem' END))
           FROM minutes WHERE i<32),'2025-04-15T00:00:00Z' FROM days CROSS JOIN sources;
         INSERT INTO raw_hrv_samples(id,ecosystem,origin_record_id,device_id,device_kind,method,recorded_date,recorded_at_ms,value_ms,updated_at)
         SELECT platform||n,platform,n,platform,'watch',CASE shift WHEN 0 THEN 'sdnn' ELSE 'rmssd' END,
           date(t,'unixepoch'),(t+7200)*1000,40+n%10,'2025-04-15T00:00:00Z' FROM days CROSS JOIN sources;
         INSERT INTO raw_rhr_samples(id,ecosystem,origin_record_id,device_id,device_kind,recorded_date,recorded_at_ms,bpm,updated_at)
         SELECT platform||n,platform,n,platform,'watch',date(t,'unixepoch'),(t+3600)*1000,56+n%7,'2025-04-15T00:00:00Z'
         FROM days CROSS JOIN sources;
         INSERT INTO raw_vital_samples(id,ecosystem,origin_record_id,device_id,device_kind,metric_type,value,unit,recorded_date,recorded_at_ms,updated_at)
         SELECT platform||t||'-'||i,platform,t||'-'||i,platform,'watch','respiratory_rate',15,'rpm',
           date(t,'unixepoch'),(t+i*60)*1000,'2025-04-15T00:00:00Z'
         FROM days CROSS JOIN sources CROSS JOIN minutes WHERE i%60=0;
         INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at)
         SELECT platform||n,platform,n,platform,'running','running','Run',
           strftime('%Y-%m-%dT12:00:00Z',t,'unixepoch'),strftime('%Y-%m-%dT12:30:00Z',t,'unixepoch'),
           1800,1700,'none','2025-04-15T00:00:00Z' FROM days CROSS JOIN sources WHERE n%4=0;"
    )?;
    tx.commit()?;
    sync_vault_to_dedupe_engine(db)?;
    db.conn().execute_batch("PRAGMA wal_checkpoint(TRUNCATE)")?;
    Ok(())
}

// SQLite reports wall time up to the final step, including row decoding.
// Keep SQL text and values out of the output.
fn phase(sql: &str, elapsed: std::time::Duration) {
    if elapsed.as_millis() == 0 {
        return;
    }
    let phase = if sql.contains("raw_activity_samples") {
        if sql.contains("is_deleted=1") {
            "activity deletions"
        } else if sql.contains("int_value = 0") {
            "activity zeros"
        } else {
            "activity rows"
        }
    } else if sql.contains("raw_hr_samples") {
        "heart rate"
    } else if sql.contains("raw_vital_samples") {
        "night vitals"
    } else if sql.contains("dedupe_engine_state") {
        "snapshot SQL"
    } else {
        "other SQL"
    };
    println!("  {phase} {elapsed:?}");
}

fn measure(
    path: &Path,
    key: &MasterKey,
    runs: usize,
    name: &str,
    read: impl Fn(&Database) -> Result<Vec<u8>>,
) -> Result<()> {
    let mut times = [vec![], vec![]];
    let mut digest = None;
    for run in 0..runs {
        let start = Instant::now();
        let mut db = Database::open_file_readonly(path, key)?;
        if run == 0 {
            db.conn_mut().profile(Some(phase));
        }
        for (index, samples) in times.iter_mut().enumerate() {
            let start = if index == 0 { start } else { Instant::now() };
            let snapshot = db.conn().unchecked_transaction()?;
            let result = read(&db)?;
            drop(snapshot);
            samples.push(start.elapsed().as_secs_f64() * 1000.);
            let hash = hex::encode(Sha256::digest(&result));
            assert_eq!(&hash, digest.get_or_insert_with(|| hash.clone()));
        }
    }
    println!("{name} sha256={}", digest.unwrap());
    for (kind, mut samples) in ["cold", "warm"].into_iter().zip(times) {
        samples.sort_by(f64::total_cmp);
        println!(
            "{name} {kind} n={runs} median={:.2}ms p95={:.2}ms",
            samples[(runs - 1) / 2],
            samples[(runs * 95).div_ceil(100) - 1]
        );
    }
    Ok(())
}

fn main() -> Result<()> {
    let runs = std::env::args()
        .nth(1)
        .unwrap_or_else(|| "20".into())
        .parse::<usize>()?;
    assert!(runs > 0);
    let temp = tempfile::tempdir()?;
    let path = temp.path().join("synthetic.db");
    let key = MasterKey::from_bytes(rand::random());
    let mut db = Database::open_file(&path, &key)?;
    let start = Instant::now();
    seed(&mut db)?;
    println!("seeded 4,817,400 records in {:?}", start.elapsed());
    let through = NaiveDate::from_ymd_opt(2022, 1, 1).unwrap() + Duration::days(1199);
    let from = through - Duration::days(89);
    measure(&path, &key, runs, "Trends", |db| {
        let page = build_canonical_trends(db, from, through, 0, 8.)?;
        assert_eq!(page.days.len(), 90);
        assert!(page
            .days
            .iter()
            .all(|d| d.steps.is_some() && d.sleep_minutes.is_some() && d.readiness.is_some()));
        Ok(serde_json::to_vec(&page)?)
    })?;
    measure(&path, &key, runs, "Sleep", |db| {
        let page = build_canonical_health_sleep(db, from, through, 0, 8.)?;
        assert_eq!(page.days.len(), 90);
        assert!(page.days.iter().all(|d| d.main_sleep.is_some()));
        Ok(serde_json::to_vec(&page)?)
    })
}
