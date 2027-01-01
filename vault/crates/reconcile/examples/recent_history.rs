//! Exercise the recent-report critical path on a disposable SQLCipher file.
use chrono::{Duration, Utc};
use pulsebridge_core::{
    canonical_triage::{build_canonical_trends, ingest_canonical_health_batch},
    daily_preview::{replace, DailyPreview},
    db::{Database, MasterKey},
    types::Ecosystem,
};
use pulsebridge_reconcile::engine::SyncEngine;
use serde_json::json;
use std::time::Instant;

fn main() -> anyhow::Result<()> {
    let dir = tempfile::tempdir()?;
    let mut db = Database::open_file(
        &dir.path().join("fixture.db"),
        &MasterKey::from_bytes([7; 32]),
    )?;
    db.conn().execute_batch("INSERT INTO devices(id,ecosystem,device_tier,display_name,created_at) VALUES ('bench','ios','watch','Fixture','now')")?;
    let now = Utc::now().date_naive();
    let start = Instant::now();
    let mut previews = Vec::new();
    let mut workouts = Vec::new();
    let mut nights = Vec::new();
    for offset in 0..90 {
        let day = now - Duration::days(offset);
        let noon = day.and_hms_opt(12, 0, 0).unwrap().and_utc();
        for metric in ["steps", "active_energy_burned", "distance"] {
            previews.push(DailyPreview {
                day,
                metric: metric.into(),
                value: 100.,
            });
        }
        workouts.push(json!({
            "origin_record_id":format!("workout-{offset}"), "device_id":"bench","title":"Fixture",
            "raw_activity_type":"walking","start_time":noon.to_rfc3339(),"end_time":(noon+Duration::minutes(30)).to_rfc3339(),
            "elapsed_duration_sec":1800,"active_duration_sec":1800,"route_status":"none"
        }));
        nights.push(json!({
            "origin_record_id":format!("sleep-{offset}"),"device_id":"bench",
            "start_ms":(noon-Duration::hours(12)).timestamp_millis(),
            "end_ms":(noon-Duration::hours(4)).timestamp_millis(),"asleep_duration_ms":28800000
        }));
    }
    replace(&mut db, "bench", &previews)?;
    let req = serde_json::from_value(
        json!({"batch_id":"fixture","pushed_at":Utc::now().to_rfc3339(),"workouts":workouts}),
    )?;
    let receipt = SyncEngine::push_batch(&mut db, "bench", Ecosystem::Ios, &req)?;
    assert_eq!(receipt.accepted_workouts, 90);
    let req = serde_json::from_value(json!({"sleep_sessions":nights}))?;
    let receipt = ingest_canonical_health_batch(&mut db, "ios", "bench", &req)?;
    assert_eq!(receipt.accepted_sleep, 90);
    let report = build_canonical_trends(&db, now - Duration::days(89), now, 0, 8.0)?;
    assert_eq!(report.days.len(), 90);
    assert!(report
        .days
        .iter()
        .all(|d| d.steps.is_some() && d.sleep_minutes.is_some()));
    println!(
        "90 daily reports, 90 workouts and 90 nights in {:?}",
        start.elapsed()
    );
    Ok(())
}
