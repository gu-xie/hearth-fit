//! Regression checks on operations, independent of CPU speed and the OS file cache.
use anyhow::Result;
use chrono::{Duration, NaiveDate};
use pulsebridge_core::{
    canonical_triage::{build_canonical_trends, ingest_canonical_health_batch, overview_activity},
    db::{Database, MasterKey, LATEST_SCHEMA_VERSION},
    health_read_set_store::{
        build_canonical_health_hrv, build_canonical_health_rhr, build_canonical_health_sleep,
    },
};
use std::sync::{
    atomic::{AtomicUsize, Ordering},
    Arc,
};

fn day() -> NaiveDate {
    NaiveDate::from_ymd_opt(2026, 1, 1).unwrap()
}

fn read_cost(db: &Database) -> Result<usize> {
    let calls = Arc::new(AtomicUsize::new(0));
    let count = calls.clone();
    db.conn().progress_handler(
        100,
        Some(move || {
            count.fetch_add(1, Ordering::Relaxed);
            false
        }),
    );
    let from = day() - Duration::days(89);
    let trends = build_canonical_trends(db, from, day(), 0, 8.)?;
    let sleep = build_canonical_health_sleep(db, from, day(), 0, 8.)?;
    build_canonical_health_hrv(db, from, day(), 0)?;
    build_canonical_health_rhr(db, from, day(), 0)?;
    db.conn().progress_handler(0, None::<fn() -> bool>);
    assert_eq!(trends.days.last().unwrap().steps, Some(0));
    assert_eq!(trends.days[88].steps, None);
    assert_eq!(
        sleep
            .days
            .last()
            .unwrap()
            .main_sleep
            .as_ref()
            .unwrap()
            .asleep_duration_ms,
        28_800_000
    );
    Ok(calls.load(Ordering::Relaxed))
}

#[test]
fn historical_samples_do_not_increase_page_work_after_upgrade() -> Result<()> {
    let mut db = Database::open_in_memory_up_to_version(&MasterKey::from_bytes([1; 32]), 11)?;
    let end = day()
        .and_hms_opt(7, 0, 0)
        .unwrap()
        .and_utc()
        .timestamp_millis();
    ingest_canonical_health_batch(
        &mut db,
        "ios",
        "watch",
        &serde_json::from_value(serde_json::json!({
            "sleep_sessions":[{"origin_record_id":"night","start_ms":end-28_800_000,
                "end_ms":end,"asleep_duration_ms":28_800_000}]
        }))?,
    )?;
    db.conn().execute_batch(
        "INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,
            metric_type,start_time,end_time,int_value,ingested_at,is_deleted) VALUES
         ('zero','ios','zero','watch','watch','steps','2025-12-31T23:01:00-03:00','2025-12-31T23:02:00-03:00',0,'now',0),
         ('del','ios','parent','watch','watch','steps','2021-01-01T00:00:00Z','2021-01-01T01:00:00Z',20,'now',1),
         ('child','ios','parent:steps:0','watch','watch','steps','2026-01-01T08:00:00Z','2026-01-01T08:30:00Z',50,'now',0);"
    )?;
    db.apply_migrations_up_to(LATEST_SCHEMA_VERSION)?;
    let before = read_cost(&db)?;
    db.conn().execute_batch(
        "CREATE TEMP TABLE old AS WITH RECURSIVE r(n) AS
         (VALUES(1) UNION ALL SELECT n+1 FROM r WHERE n<10000) SELECT n FROM r;
         INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,
             metric_type,start_time,end_time,int_value,ingested_at,is_deleted)
         SELECT n,'android',n,'b','watch','steps','2020-01-01T01:00:00Z','2020-01-01T01:05:00Z',0,'now',n%2 FROM old;
         INSERT INTO raw_vital_samples(id,ecosystem,origin_record_id,device_id,metric_type,value,unit,recorded_date,recorded_at_ms,updated_at)
         SELECT n,'ios',n,'a','respiratory_rate',16,'rpm','2020-01-01',1577836800000+n,'now' FROM old;
         INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,title,
             start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at)
         SELECT n,'ios',n,'a','running','running','Run','2020-01-01T01:00:00Z','2020-01-01T01:05:00Z',300,300,'none','now' FROM old;"
    )?;
    let after = read_cost(&db)?;
    // Allow B-tree depth and statement rounding, never a walk of 10,000 old rows.
    assert!(
        after <= before + 10,
        "hundreds of VM operations: {before} -> {after}"
    );
    Ok(())
}

#[test]
fn long_interval_starting_before_padding_still_participates_in_splits() -> Result<()> {
    let db = Database::open_in_memory(&MasterKey::from_bytes([2; 32]))?;
    db.conn().execute_batch(
        "INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,
             metric_type,start_time,end_time,int_value,ingested_at) VALUES
         ('long','ios','long','watch','watch','steps','2025-12-28T00:00:00Z','2026-01-02T00:00:00Z',500,'now'),
         ('short','android','short','phone','phone','steps','2026-01-01T00:00:00Z','2026-01-02T00:00:00Z',20,'now');"
    )?;
    let totals = overview_activity(&db, day(), 0)?;
    assert_eq!(
        (totals.steps, totals.apple_steps, totals.android_steps),
        (Some(100), 100, 0)
    );
    Ok(())
}
