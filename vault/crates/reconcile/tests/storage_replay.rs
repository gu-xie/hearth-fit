//! Exercise the actual SQLCipher writers, including triggers and receipts.
//! Row counts alone would miss an UPDATE or a delete followed by an INSERT.
use anyhow::Result;
use pulsebridge_core::{
    canonical_triage::{ingest_canonical_health_batch, CanonicalHealthIngestRequest},
    db::{Database, MasterKey},
    types::Ecosystem,
};
use pulsebridge_reconcile::engine::{PushBatchRequest, SyncEngine};
use serde_json::json;

fn versions(db: &Database) -> Result<(i64, i64, i64)> {
    Ok(db.conn().query_row(
        "SELECT revision, (SELECT count(*) FROM canonical_v1_source_history),
         (SELECT count(*) FROM canonical_v1_records) FROM canonical_v1_meta WHERE id=1",
        [],
        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
    )?)
}

fn legacy() -> Result<PushBatchRequest> {
    Ok(serde_json::from_value(json!({
        "batch_id":"first", "pushed_at":"2026-10-01T10:00:00Z",
        "workouts":[{"origin_record_id":"run","device_id":"watch","raw_activity_type":"running",
            "title":"Run","start_time":"2026-10-01T07:00:00Z","end_time":"2026-10-01T08:00:00Z",
            "elapsed_duration_sec":3600,"active_duration_sec":3600,"route_status":"none",
            "hr_samples":[{"offset_sec":10,"bpm":135.0}]}],
        "activity_samples":[
            {"origin_record_id":"steps-a","device_id":"watch","device_tier":"watch","metric_type":"steps",
             "start_time":"2026-10-01T10:00:00Z","end_time":"2026-10-01T11:00:00Z","int_value":500},
            {"origin_record_id":"steps-b","device_id":"watch","device_tier":"watch","metric_type":"steps",
             "start_time":"2026-10-01T11:00:00Z","end_time":"2026-10-01T12:00:00Z","int_value":550}]
    }))?)
}

fn push(db: &mut Database, req: &PushBatchRequest) -> Result<()> {
    let result = SyncEngine::push_batch(db, "phone", Ecosystem::Ios, req)?;
    assert_eq!(result.accepted_workouts, req.workouts.len());
    assert_eq!(result.accepted_samples, req.activity_samples.len());
    Ok(())
}

#[test]
fn fresh_batch_ids_never_rewrite_workouts_streams_or_intervals() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let file = dir.path().join("test.db");
    let key = MasterKey::from_bytes([7; 32]);
    let mut req = legacy()?;
    let mut db = Database::open_file(&file, &key)?;
    push(&mut db, &req)?;
    assert_eq!(versions(&db)?.1, 0, "initial backfill is not a source edit");
    drop(db);
    let mut db = Database::open_file(&file, &key)?;
    db.conn().execute_batch(
        "CREATE TEMP TABLE interval_writes(id TEXT);
         CREATE TEMP TRIGGER track_u AFTER UPDATE ON canonical_intervals
            BEGIN INSERT INTO interval_writes VALUES (new.id); END;
         CREATE TEMP TRIGGER track_i AFTER INSERT ON canonical_intervals
            BEGIN INSERT INTO interval_writes VALUES (new.id); END;
         CREATE TEMP TRIGGER track_d AFTER DELETE ON canonical_intervals
            BEGIN INSERT INTO interval_writes VALUES (old.id); END;
         PRAGMA wal_checkpoint(TRUNCATE);",
    )?;
    let initial = versions(&db)?;
    let before = db.conn().total_changes();
    for i in 0..10 {
        req.batch_id = format!("fresh-{i}");
        push(&mut db, &req)?;
    }
    assert_eq!(db.conn().total_changes(), before);
    assert_eq!(versions(&db)?, initial);
    assert_eq!(dir.path().join("test.db-wal").metadata()?.len(), 0);
    req.batch_id = "title".into();
    req.workouts[0].title = "Evening run".into();
    push(&mut db, &req)?;
    assert_eq!(versions(&db)?.1, 1);
    req.batch_id = "stream".into();
    req.workouts[0].hr_samples[0].bpm = 150.;
    push(&mut db, &req)?;
    assert_eq!(versions(&db)?.1, 2);
    let avg: f64 = db
        .conn()
        .query_row("SELECT avg_hr_bpm FROM raw_workouts", [], |r| r.get(0))?;
    assert_eq!(avg, 150.);
    req.batch_id = "steps".into();
    req.activity_samples[1].int_value = Some(600);
    push(&mut db, &req)?;
    assert_eq!(versions(&db)?.1, 3);
    let writes: i64 = db
        .conn()
        .query_row("SELECT count(*) FROM interval_writes", [], |r| r.get(0))?;
    assert_eq!(writes, 1, "only the changed interval was written");
    let before = db.conn().total_changes();
    req.batch_id = "again".into();
    push(&mut db, &req)?;
    assert_eq!(db.conn().total_changes(), before);
    Ok(())
}

#[test]
fn mixed_health_replay_is_read_only_and_each_correction_archives_once() -> Result<()> {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([8; 32]))?;
    let at = 1_790_856_000_000_i64;
    let mut input = json!({
        "sleep_sessions":[{"origin_record_id":"s","start_ms":at-28800000,"end_ms":at,"asleep_duration_ms":28000000}],
        "hrv_samples":[{"origin_record_id":"h","recorded_at_ms":at,"recorded_date":"2026-10-01","method":"rmssd","value_ms":45}],
        "rhr_samples":[{"origin_record_id":"r","recorded_at_ms":at,"recorded_date":"2026-10-01","bpm":55}],
        "heart_rate_samples":[{"origin_record_id":"p","sample_time":"2026-10-01T10:00:00Z","bpm":124}],
        "vital_samples":[{"origin_record_id":"v","metric_type":"respiratory_rate","recorded_date":"2026-10-01","recorded_at_ms":at,"value":15}],
        "body_samples":[{"origin_record_id":"b","metric_type":"weight","recorded_date":"2026-10-01","recorded_at_ms":at,"value":75}],
        "activity_samples":[{"origin_record_id":"a","metric_type":"steps","start_time":"2026-10-01T10:00:00Z","end_time":"2026-10-01T10:01:00Z","int_value":25}]
    });
    let ingest = |db: &mut Database, input: &serde_json::Value| {
        let req: CanonicalHealthIngestRequest = serde_json::from_value(input.clone())?;
        ingest_canonical_health_batch(db, "ios", "watch", &req)
    };
    let mut receipt = ingest(&mut db, &input)?;
    for (family, field, value) in [
        ("sleep_sessions", "asleep_duration_ms", 27000000),
        ("hrv_samples", "value_ms", 51),
        ("rhr_samples", "bpm", 56),
        ("heart_rate_samples", "bpm", 126),
        ("vital_samples", "value", 16),
        ("body_samples", "value", 76),
        ("activity_samples", "int_value", 26),
    ] {
        let before = versions(&db)?;
        let rows = db.conn().total_changes();
        input["batch_id"] = json!(format!("replay-{family}"));
        assert_eq!(ingest(&mut db, &input)?, receipt);
        assert_eq!(db.conn().total_changes(), rows);
        assert_eq!(versions(&db)?, before);
        input[family][0][field] = json!(value);
        receipt = ingest(&mut db, &input)?;
        let after = versions(&db)?;
        assert_eq!(after.0, before.0 + 1, "{family}");
        assert_eq!(after.1, before.1 + 1, "{family}");
    }
    for family in input.as_object_mut().unwrap().values_mut() {
        if let Some(items) = family.as_array_mut() {
            items[0]["is_deleted"] = json!(true);
        }
    }
    ingest(&mut db, &input)?;
    let rows = db.conn().total_changes();
    ingest(&mut db, &input)?;
    assert_eq!(db.conn().total_changes(), rows);
    Ok(())
}

#[test]
fn upgrading_an_existing_vault_preserves_history_and_derived_values() -> Result<()> {
    let mut db = Database::open_in_memory_up_to_version(&MasterKey::from_bytes([9; 32]), 13)?;
    SyncEngine::ensure_default_policy(&db)?;
    db.conn().execute_batch(
        "INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,
         canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,
         avg_hr_bpm,max_hr_bpm,route_status,ingested_at,cardio_backfill_version)
         VALUES ('legacy','ios','run','watch','running','running','Original',
         '2026-10-01T07:00:00Z','2026-10-01T08:00:00Z',3600,3600,135,135,'none','now',1);
         UPDATE raw_workouts SET title='Run';
         INSERT INTO workout_streams(workout_id,updated_at) VALUES ('legacy','now');",
    )?;
    let before = versions(&db)?;
    assert_eq!(before.1, 1);
    db.apply_migrations_up_to(14)?;
    db.apply_migrations_up_to(14)?;
    assert_eq!(versions(&db)?, before);
    let mut req = legacy()?;
    req.activity_samples.clear();
    req.workouts[0].hr_samples.clear();
    let rows = db.conn().total_changes();
    push(&mut db, &req)?;
    assert_eq!(db.conn().total_changes(), rows);
    req.workouts[0].avg_hr_bpm = Some(140.);
    req.batch_id = "correction".into();
    push(&mut db, &req)?;
    assert_eq!(versions(&db)?.1, 2);
    let rows = db.conn().total_changes();
    req.batch_id = "repeat-correction".into();
    push(&mut db, &req)?;
    assert_eq!(db.conn().total_changes(), rows);
    Ok(())
}
