//! Through the production SQLCipher migrations, ingest, triage and writer.
use anyhow::Result;
use chrono::DateTime;
use hearth_dedupe::{Ecosystem, RecordKey, TriageAction};
use pulsebridge_core::{
    canonical_triage::{
        ingest_canonical_health_batch, submit_canonical_triage_decision,
        CanonicalTriageSubmitRequest,
    },
    canonical_v1::{refresh, snapshot_hash},
    db::{Database, MasterKey},
    dedupe_bridge::get_canonical_revision,
};
use rusqlite::params;
use serde_json::{json, Value};

fn ms(t: &str) -> i64 {
    DateTime::parse_from_rfc3339(t).unwrap().timestamp_millis()
}
fn db() -> Result<Database> {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([12; 32]))?;
    db.conn().execute_batch("INSERT INTO training_preferences VALUES('global','reporting_time_zone','\"America/Chicago\"','vault','fixture',1,'now')")?;
    refresh(&mut db, ms("2026-11-01T17:00:00Z"))?;
    Ok(db)
}
fn put(db: &mut Database, eco: &str, v: Value) -> Result<()> {
    ingest_canonical_health_batch(db, eco, eco, &serde_json::from_value(v)?)?;
    Ok(())
}
fn read(db: &Database, kind: &str, id: &str) -> Value {
    let s:String=db.conn().query_row("SELECT data_json FROM canonical_v1_records WHERE kind=?1 AND id=?2 AND valid_to IS NULL",[kind,id],|r|r.get(0)).unwrap();
    serde_json::from_str(&s).unwrap()
}
fn rev(db: &Database) -> i64 {
    db.conn()
        .query_row("SELECT revision FROM canonical_v1_meta", [], |r| r.get(0))
        .unwrap()
}
fn activity(id: &str, start: &str, end: &str, count: i64) -> Value {
    json!({"origin_record_id":id,"metric_type":"steps","start_time":start,"end_time":end,"int_value":count})
}
fn sleep(id: &str, wake: i64, hours: i64) -> Value {
    json!({"origin_record_id":id,"start_ms":wake-hours*3600000,"end_ms":wake,"asleep_duration_ms":hours*3600000})
}

#[test]
fn overlapping_totals_and_both_repeated_hours_survive_moves_and_deletes() -> Result<()> {
    let mut db = db()?;
    let (a, b, c) = (
        "2026-11-01T06:00:00Z",
        "2026-11-01T07:00:00Z",
        "2026-11-01T08:00:00Z",
    );
    put(
        &mut db,
        "ios",
        json!({"activity_samples":[activity("x",a,c,101),activity("y",a,b,60)]}),
    )?;
    // The finer interval covers the first bucket, the second keeps its 50.
    assert_eq!(read(&db, "day", "2026-11-01")["steps"], 110);
    put(
        &mut db,
        "android",
        json!({"activity_samples":[activity("x",a,b,80),activity("z",b,"2026-11-01T07:15:00Z",400)]}),
    )?;
    let before = rev(&db);
    assert_eq!(read(&db, "day", "2026-11-01")["steps"], 130);
    let mut moved = activity("x", "2026-10-30T12:00:00Z", "2026-10-30T13:00:00Z", 90);
    moved["source_revision"] = json!(2);
    put(&mut db, "android", json!({"activity_samples":[moved]}))?;
    assert_eq!(read(&db, "day", "2026-11-01")["steps"], 110);
    assert_eq!(read(&db, "day", "2026-10-30")["strain_milli"], 90);
    let pinned:i64=db.conn().query_row("SELECT json_extract(vault_unpack(data_json),'$.steps') FROM canonical_v1_records WHERE kind='day' AND id='2026-11-01' AND revision<=?1 AND valid_to>?1",[before],|r|r.get(0))?;
    assert_eq!(pinned, 130);
    put(
        &mut db,
        "android",
        json!({"activity_samples":[{"origin_record_id":"x","metric_type":"steps","source_revision":3,"is_deleted":true}]}),
    )?;
    assert!(db.conn().query_row("SELECT data_json IS NULL AND replaced_by IS NULL FROM canonical_v1_records WHERE kind='day' AND id='2026-10-30' AND valid_to IS NULL",[],|r|r.get::<_,bool>(0))?);
    assert_eq!(
        db.conn().query_row(
            "SELECT count(*) FROM raw_activity_samples WHERE origin_record_id='x'",
            [],
            |r| r.get::<_, i64>(0)
        )?,
        2
    );
    Ok(())
}

#[test]
fn rollback_on_projection_failure_leaves_both_layers_unchanged() -> Result<()> {
    let mut db = db()?;
    let before = (rev(&db), snapshot_hash(&db)?);
    db.conn().execute_batch("CREATE TRIGGER fail_write BEFORE INSERT ON canonical_v1_records WHEN NEW.kind='day' BEGIN SELECT raise(ABORT,'injected failure'); END")?;
    assert!(put(&mut db,"ios",json!({"activity_samples":[activity("rollback","2026-05-01T01:00:00Z","2026-05-01T02:00:00Z",90)]})).is_err());
    assert_eq!(before, (rev(&db), snapshot_hash(&db)?));
    assert_eq!(
        db.conn()
            .query_row("SELECT count(*) FROM raw_activity_samples", [], |r| r
                .get::<_, i64>(0))?,
        0
    );
    Ok(())
}

#[test]
fn last_night_and_recovery_use_wake_zone_and_historical_baseline() -> Result<()> {
    let mut db = db()?;
    let end = ms("2026-11-01T12:00:00Z");
    let mut nights = vec![];
    let mut hrv = vec![];
    let mut rhr = vec![];
    for i in 0..8 {
        let t = end - i * 86400000;
        let id = format!("n{i}");
        nights.push(sleep(&id, t, 8));
        // An uploader's local date is not the reporting date.
        hrv.push(json!({"origin_record_id":format!("h{i}"),"recorded_at_ms":t,"recorded_date":"2026-10-01","value_ms":40,"method":"rmssd"}));
        rhr.push(json!({"origin_record_id":format!("r{i}"),"recorded_at_ms":t,"recorded_date":"2026-10-01","bpm":60}));
    }
    nights[0]["stages"] = json!([{"start_ms":end-28800000,"end_ms":end,"stage":"core"}]);
    put(
        &mut db,
        "android",
        json!({"sleep_sessions":nights,"hrv_samples":hrv,"rhr_samples":rhr}),
    )?;
    put(
        &mut db,
        "ios",
        json!({"sleep_sessions":[sleep("n0",end,9),sleep("nap",end+3600000,1)]}),
    )?;
    refresh(&mut db, end)?;
    let today = read(&db, "today", "today");
    assert_eq!(today["sleep"]["ecosystem"], "health_connect");
    assert_eq!(today["sleep"]["stages"][0]["stage"], "core");
    assert_eq!(today["readiness"], 83);
    let mut deleted = hrv[7].clone();
    deleted["source_revision"] = json!(2);
    deleted["is_deleted"] = json!(true);
    put(&mut db, "android", json!({"hrv_samples":[deleted]}))?;
    assert_eq!(read(&db, "day", "2026-11-01")["readiness"], Value::Null);
    refresh(&mut db, end + 86400000)?;
    let empty = read(&db, "today", "today");
    assert_eq!(empty["message"], "No sleep recorded last night");
    assert!(empty["sleep"].is_null() && empty["readiness"].is_null());
    assert_eq!(refresh(&mut db, end + 86400001)?, rev(&db));
    Ok(())
}

#[test]
fn future_sleep_appears_only_on_completion_and_zone_change_rekeys_days() -> Result<()> {
    let mut db = db()?;
    let end = ms("2032-06-01T12:00:00Z");
    put(
        &mut db,
        "android",
        json!({"sleep_sessions":[sleep("wake",end,8)],"activity_samples":[activity("s","2032-06-01T02:00:00Z","2032-06-01T03:00:00Z",5)]}),
    )?;
    refresh(&mut db, end - 1)?;
    assert!(read(&db, "today", "today")["sleep"].is_null());
    let before = rev(&db);
    assert!(refresh(&mut db, end)? > before);
    assert_eq!(read(&db, "today", "today")["sleep"]["end_ms"], end);
    assert_eq!(read(&db, "day", "2032-05-31")["steps"], 5);
    db.conn()
        .execute_batch("UPDATE training_preferences SET value_json='\"UTC\"',revision=2")?;
    refresh(&mut db, end)?;
    assert_eq!(read(&db, "today", "today")["steps"], 5);
    Ok(())
}

fn seed_pair(db: &mut Database) -> Result<Vec<RecordKey>> {
    db.conn().execute_batch("INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at) VALUES
        ('a','ios','a','one','running','running','Run','2026-10-01T12:00:00Z','2026-10-01T13:00:00Z',3600,3300,'none','now'),
        ('b','android','b','two','EXERCISE_TYPE_RUNNING','running','Run','2026-10-01T12:20:00Z','2026-10-01T13:20:00Z',3600,3000,'none','now')")?;
    refresh(db, ms("2026-11-01T17:00:00Z"))?;
    Ok(vec![
        RecordKey::new(Ecosystem::AppleHealth, "a"),
        RecordKey::new(Ecosystem::HealthConnect, "b"),
    ])
}
fn decide(db: &mut Database, action: TriageAction) -> Result<()> {
    let base_revision = get_canonical_revision(db)?;
    submit_canonical_triage_decision(
        db,
        "one",
        &CanonicalTriageSubmitRequest {
            mutation_id: "m".into(),
            base_revision,
            action,
            decided_at: None,
        },
    )?;
    Ok(())
}
fn ids(db: &Database) -> Result<Vec<String>> {
    let mut stmt=db.conn().prepare("SELECT id FROM canonical_v1_records WHERE kind='workout' AND valid_to IS NULL AND data_json IS NOT NULL ORDER BY id")?;
    let ids = stmt
        .query_map([], |r| r.get(0))?
        .collect::<rusqlite::Result<_>>()?;
    Ok(ids)
}
#[test]
fn merged_identity_replaces_old_key_and_hr_can_come_from_another_device() -> Result<()> {
    let mut db = db()?;
    let keys = seed_pair(&mut db)?;
    let old = ids(&db)?;
    assert_eq!(old.len(), 2);
    decide(
        &mut db,
        TriageAction::Merge {
            keys,
            manual_primary: None,
        },
    )?;
    let live = ids(&db)?;
    assert_eq!(live.len(), 1);
    let survivor = &live[0];
    assert_eq!(db.conn().query_row("SELECT replaced_by FROM canonical_v1_records WHERE kind='workout' AND valid_to IS NULL AND data_json IS NULL",[],|r|r.get::<_,String>(0))?,*survivor);
    put(
        &mut db,
        "android",
        json!({"heart_rate_samples":[{"origin_record_id":"p","sample_time":"2026-10-01T12:30:00Z","bpm":144}]}),
    )?;
    let data = read(&db, "workout", survivor);
    assert_eq!(data["sources"].as_array().unwrap().len(), 2);
    assert_eq!(data["hr"]["mean_bpm"], 144);
    assert_eq!(data["hr"]["ecosystems"], json!(["health_connect"]));
    assert_eq!(
        read(&db, "sources", "all")["source_counts"],
        json!({"apple_health":1,"health_connect":1})
    );
    Ok(())
}
#[test]
fn keep_separate_survives_late_auto_match_and_policy_edit() -> Result<()> {
    let mut db = db()?;
    let keys = seed_pair(&mut db)?;
    decide(&mut db, TriageAction::KeepSeparate { keys })?;
    let before = ids(&db)?;
    db.conn().execute_batch("UPDATE raw_workouts SET start_time='2026-10-01T12:00:00Z',end_time='2026-10-01T13:00:00Z',source_revision=2 WHERE id='b';
        INSERT INTO policy_versions(primary_watch_id,effective_from,created_at) VALUES('two','2026-01-01T00:00:00Z','now')")?;
    let previous = rev(&db);
    assert!(refresh(&mut db, ms("2026-11-02T12:00:00Z"))? > previous);
    assert_eq!(ids(&db)?, before);
    assert_eq!(before.len(), 2);
    Ok(())
}
#[test]
fn normalized_sql_hash_matches_both_contract_vectors() -> Result<()> {
    let expected: Value = serde_json::from_str(include_str!(
        "../../../../docs/sync/fixtures/canonical-v1/expected.json"
    ))?;
    let db = db()?;
    db.conn().execute("DELETE FROM canonical_v1_records", [])?;
    for (mode, raw) in [
        (
            "snapshot",
            include_str!("../../../../docs/sync/fixtures/canonical-v1/snapshot.json"),
        ),
        (
            "changes",
            include_str!("../../../../docs/sync/fixtures/canonical-v1/changes.json"),
        ),
    ] {
        let exchanges: Vec<Value> = serde_json::from_str(raw)?;
        for page in exchanges {
            for row in page["response"]["records"].as_array().unwrap() {
                let kind = row["kind"].as_str();
                let key = row["id"].as_str();
                db.conn().execute("UPDATE canonical_v1_records SET valid_to=?3 WHERE kind=?1 AND id=?2 AND valid_to IS NULL",
                    params![kind,key,row["revision"].as_i64()])?;
                db.conn().execute("INSERT INTO canonical_v1_records(kind,id,revision,data_json,replaced_by) VALUES(?1,?2,?3,?4,?5)",
                    params![kind,key,row["revision"].as_i64(),(!row["data"].is_null()).then(||row["data"].to_string()),row["replaced_by"].as_str()])?;
            }
        }
        assert_eq!(
            snapshot_hash(&db)?,
            expected[mode]["screens"]["snapshot"]["sha256"]
        );
    }
    Ok(())
}

#[test]
fn migration_and_late_review_deletion_keep_native_sets_and_cross_platform_hr() -> Result<()> {
    let mut db = Database::open_in_memory_up_to_version(&MasterKey::from_bytes([23; 32]), 11)?;
    db.conn().execute_batch(r#"
        INSERT INTO training_preferences VALUES('global','reporting_time_zone','"UTC"','vault','fixture',1,'now');
        INSERT INTO training_workouts(id,status,gym_id,split,minutes,plan_json,started_at,finished_at,
             source_platform,source_device_id,origin_record_id,updated_at)
        VALUES ('lift','completed','gym','Push',45,'{"gym":{"unit":"kg"}}',
             '2026-09-01T10:00:00Z','2026-09-01T10:45:00Z','ios','phone','native','now');
        INSERT INTO training_sets(id,workout_id,completed_index,exercise,load,reps,logged_at,source_platform,source_device_id,updated_at)
        VALUES ('set','lift',0,'row',22.5,10,'2026-09-01T10:10:00Z','ios','phone','now');
        INSERT INTO training_reviews(review_id,target_kind,training_workout_id,effort,source_platform,source_device_id,updated_at)
        VALUES ('review','training_workout','lift',7,'ios','phone','now');
        INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,start_time,end_time,int_value,ingested_at)
        VALUES ('s','ios','s','one','watch','steps','2026-09-01T09:00:00Z','2026-09-01T10:00:00Z',4000,'now')"#)?;
    db.apply_migrations_up_to(12)?;
    assert_eq!(db.schema_version()?, 12);
    assert!(!db.conn().query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='canonical_v1_meta')",
        [],
        |row| row.get::<_, bool>(0),
    )?);
    db.apply_migrations_up_to(13)?;
    let id = ids(&db)?.remove(0);
    let original = read(&db, "workout", &id);
    assert_eq!(original["effort"], 7);
    assert_eq!(original["sets"][0]["weight_g"], 22500);
    assert_eq!(read(&db, "day", "2026-09-01")["strain_milli"], 67000);
    let before = rev(&db);
    db.apply_migrations_up_to(13)?;
    assert_eq!(before, rev(&db));
    put(
        &mut db,
        "android",
        json!({"heart_rate_samples":[
        {"origin_record_id":"a","sample_time":"2026-09-01T10:00:00Z","bpm":100},
        {"origin_record_id":"b","sample_time":"2026-09-01T10:10:00Z","bpm":140},
        {"origin_record_id":"c","sample_time":"2026-09-01T10:45:00Z","bpm":200},
        {"origin_record_id":"d","sample_time":"2026-09-01T10:11:00Z","bpm":180,"workout_origin_id":"unrelated"}]}),
    )?;
    assert_eq!(
        read(&db, "workout", &id)["hr"],
        json!({"sample_count":2,"mean_bpm":120,"peak_bpm":140,"ecosystems":["health_connect"]})
    );
    db.conn().execute_batch("UPDATE training_reviews SET is_deleted=1,revision=2; UPDATE training_sets SET reps=9,revision=2;")?;
    refresh(&mut db, ms("2026-09-02T12:00:00Z"))?;
    let edited = read(&db, "workout", &id);
    assert_eq!(edited["effort_method"], "auto_sets");
    assert_eq!(edited["review_ids"], json!([]));
    assert_eq!(edited["sets"][0]["reps"], 9);
    Ok(())
}

#[test]
fn legacy_keep_separate_blocks_automatic_remerge() -> Result<()> {
    let mut db = db()?;
    seed_pair(&mut db)?;
    db.conn().execute_batch("UPDATE raw_workouts SET start_time='2026-10-01T12:00:00Z',end_time='2026-10-01T13:00:00Z',source_revision=2 WHERE id='b'")?;
    let now = ms("2026-11-02T12:00:00Z");
    refresh(&mut db, now)?;
    assert_eq!(ids(&db)?.len(), 1);
    db.conn()
        .execute_batch("INSERT INTO manual_unpair_rules VALUES('a','b','separate','now')")?;
    refresh(&mut db, now)?;
    assert_eq!(ids(&db)?.len(), 2);
    db.conn()
        .execute_batch("UPDATE raw_workouts SET source_revision=3 WHERE id='a'")?;
    refresh(&mut db, now)?;
    assert_eq!(ids(&db)?.len(), 2);
    Ok(())
}

#[test]
fn seeded_page_moves_deletions_and_faults_converge_with_a_rebuild() -> Result<()> {
    use rand::{Rng, SeedableRng};
    let now = ms("2026-12-01T12:00:00Z");
    for seed in 0..4 {
        let mut rng = rand::rngs::StdRng::seed_from_u64(seed);
        let mut db = db()?;
        refresh(&mut db, now)?;
        for step in 1..=24 {
            let slot = rng.gen_range(0..6);
            let platform = if rng.gen_bool(0.5) { "ios" } else { "android" };
            let hour = rng.gen_range(0..=22);
            let day = rng.gen_range(1..=28);
            let mut sample = activity(
                &format!("s{slot}"),
                &format!("2026-10-{day:02}T{hour:02}:00:00Z"),
                &format!("2026-10-{day:02}T{:02}:00:00Z", hour + 1),
                rng.gen_range(0..2000),
            );
            sample["source_revision"] = json!(step);
            sample["is_deleted"] = json!(rng.gen_bool(0.12));
            let fault = rng.gen_bool(0.2);
            let before = snapshot_hash(&db)?;
            if fault {
                db.conn().execute_batch("CREATE TRIGGER fail_meta BEFORE UPDATE ON canonical_v1_meta BEGIN SELECT raise(ABORT,'fault'); END")?;
            }
            let result = put(&mut db, platform, json!({"activity_samples":[sample]}));
            if fault {
                db.conn().execute_batch("DROP TRIGGER fail_meta")?;
                assert_eq!(snapshot_hash(&db)?, before);
            } else {
                result?;
            }
            refresh(&mut db, now)?;
            let incremental = snapshot_hash(&db)?;
            db.conn()
                .execute_batch("INSERT INTO canonical_v1_dirty VALUES('all','','')")?;
            refresh(&mut db, now)?;
            assert_eq!(incremental, snapshot_hash(&db)?, "seed {seed} step {step}");
            assert!(!db.conn().query_row("SELECT EXISTS(SELECT 1 FROM canonical_v1_records a JOIN canonical_v1_records b
                ON a.kind=b.kind AND a.id=b.id AND a.revision<b.revision WHERE a.valid_to IS NULL OR a.valid_to>b.revision)",[],|r|r.get::<_,bool>(0))?);
        }
    }
    Ok(())
}

#[test]
fn source_provenance_distinguishes_replay_edit_and_tombstone() -> Result<()> {
    let mut db = db()?;
    let mut a = activity("a", "2026-10-01T06:00:00Z", "2026-10-01T07:00:00Z", 77);
    put(&mut db, "ios", json!({"activity_samples":[a]}))?;
    let original = rev(&db);
    put(&mut db, "ios", json!({"activity_samples":[a]}))?;
    assert_eq!(rev(&db), original);
    a["source_revision"] = json!(2);
    a["int_value"] = json!(99);
    put(&mut db, "ios", json!({"activity_samples":[a]}))?;
    a["is_deleted"] = json!(true);
    a["source_revision"] = json!(3);
    put(&mut db, "ios", json!({"activity_samples":[a]}))?;
    let mut q=db.conn().prepare("SELECT source_revision,json_extract(vault_unpack(old_json),'$.int_value') FROM canonical_v1_source_history WHERE family='raw_activity_samples' ORDER BY sequence")?;
    let history = q
        .query_map([], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)?)))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    assert_eq!(history, vec![(1, 77), (2, 99)]);
    assert_eq!(
        db.conn().query_row(
            "SELECT source_revision FROM raw_activity_samples WHERE is_deleted=1",
            [],
            |r| r.get::<_, i64>(0)
        )?,
        3
    );
    Ok(())
}
