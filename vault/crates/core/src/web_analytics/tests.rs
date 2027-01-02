use super::*;
use crate::db::MasterKey;
use crate::dedupe_bridge::{
    load_dedupe_snapshot, save_dedupe_snapshot, sync_vault_to_dedupe_engine,
};
use hearth_dedupe::{RecordKey, SleepSession};
use rusqlite::params;

const NOW: i64 = 1_798_675_200_000; // 2026-12-31 00:00 UTC

fn fixture() -> Result<Database> {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([19; 32]))?;
    db.conn().execute_batch(r#"
        INSERT INTO raw_workouts (id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,
          title,start_time,end_time,start_zone_offset_sec,elapsed_duration_sec,active_duration_sec,reported_distance_m,
          route_status,ingested_at,originating_app,device_kind) VALUES
          ('run','ios','aaaa1111-aaaa-aaaa-aaaa-aaaaaaaaaaaa','private-watch','running','running',
           'private-title','2026-12-30T01:00:00Z','2026-12-30T01:31:00Z',-21600,1860,1800,2000,'complete','now','private-app','watch');
        INSERT INTO workout_streams(workout_id,hr_samples_json,gps_points_json,splits_json,pause_intervals_json,updated_at)
        VALUES ('run','[{"offset_sec":0,"bpm":145},{"offset_sec":300,"bpm":172}]',
          '[{"offset_sec":0,"lat":0,"lon":0},{"offset_sec":300,"lat":0,"lon":0.005},
            {"offset_sec":600,"lat":0,"lon":0.010},{"offset_sec":1800,"lat":0,"lon":0.018}]',
          '[{"distance_m":1000,"duration_sec":900},{"distance_m":1000,"duration_sec":900}]','[[20,80]]','now');
        INSERT INTO training_workouts(id,status,gym_id,split,minutes,plan_json,started_at,finished_at,
          source_platform,source_device_id,origin_record_id,updated_at)
        VALUES ('private-lift','completed','private-gym','Push',45,'{"gym":{"unit":"kg"}}',
          '2026-12-29T10:00:00Z','2026-12-29T10:45:00Z','ios','private-phone','private-record','now');
        INSERT INTO training_sets(id,workout_id,completed_index,exercise,load,reps,is_warmup,logged_at,source_platform,source_device_id,updated_at)
        VALUES ('private-set','private-lift',0,'shoulderPress',10,5,1,'2026-12-29T10:10:00Z','ios','private-phone','now'),
               ('private-set2','private-lift',1,'shoulderPress',20,10,0,'2026-12-29T10:20:00Z','ios','private-phone','now');
        INSERT INTO training_reviews(review_id,target_kind,training_workout_id,effort,notes,feelings_json,source_platform,source_device_id,updated_at)
        VALUES ('private-review','training_workout','private-lift',7,'private-notes','{"private":true}','ios','private-phone','now');
        INSERT INTO training_day_plan_overrides(date,kind,source_platform,source_device_id,updated_at)
        VALUES ('2026-12-30','cardio','ios','private-phone','now');
        INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,start_time,end_time,int_value,ingested_at)
        VALUES ('private-step','ios','private-step','private-watch','watch','steps','2026-12-29T10:00:00Z','2026-12-29T11:00:00Z',4000,'now');
        INSERT INTO raw_hrv_samples(id,ecosystem,origin_record_id,device_id,method,recorded_date,recorded_at_ms,value_ms,updated_at)
        VALUES ('private-hrv','ios','private-hrv','private-watch','private-method','2026-12-29',1798542000000,55,'now');
    "#)?;
    sync_vault_to_dedupe_engine(&mut db)?;
    Ok(db)
}

#[test]
fn walking_history_is_rest_in_daily_week_overview_and_suggestions() -> Result<()> {
    let vectors: Value =
        serde_json::from_str(include_str!("../../../../contracts/week-day-kind.json"))?;
    let cases = vectors["cases"].as_array().unwrap();
    let suggestion = &vectors["suggestion"];
    let history = suggestion["history"].as_array().unwrap();
    let today = date_from_timestamp_ms(NOW, 0);
    let first = today - Duration::days(30);
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([19; 32]))?;
    // Leave a gap so only the dedicated suggestion history is in the last 14 days.
    let examples = cases
        .iter()
        .enumerate()
        .map(|(i, case)| (first + Duration::days(i as i64), case));
    let recent = history.iter().rev().enumerate().map(|(i, id)| {
        (
            today - Duration::days(i as i64),
            cases.iter().find(|c| c["id"] == *id).unwrap(),
        )
    });
    for (date, case) in examples.chain(recent) {
        db.conn().execute("INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,start_time,end_time,int_value,ingested_at)
            VALUES (?1,'ios',?1,'watch','watch','steps',?2,?3,?4,'now')",
            params![date.to_string(),format!("{date}T06:00:00Z"),format!("{date}T07:00:00Z"),case["steps"].as_i64()])?;
        for (j, w) in case["workouts"].as_array().unwrap().iter().enumerate() {
            let start = date.and_hms_opt(8 + j as u32 * 2, 0, 0).unwrap().and_utc();
            let seconds = w["durationSeconds"].as_i64().unwrap();
            let end = start + Duration::seconds(seconds);
            db.conn().execute("INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,
                title,start_time,end_time,elapsed_duration_sec,active_duration_sec,reported_distance_m,active_calories_kcal,route_status,ingested_at)
                VALUES (?1,'ios',?1,'watch',?2,?2,'synthetic',?3,?4,?5,?5,?6,123,'none','now')",
                params![format!("{date}-{j}"), w["activity"].as_str(), start.to_rfc3339(), end.to_rfc3339(), seconds, w["distanceMeters"].as_f64()])?;
        }
    }
    sync_vault_to_dedupe_engine(&mut db)?;
    db.conn().execute_batch("PRAGMA query_only=ON")?;
    let mut cache = Cache::new("synthetic".into());
    let mut read = |selector| cache.read(&db, NOW + 12 * 3_600_000, 0, Some(&selector), None);
    let range = Range {
        from: first,
        through: today,
        page: 0,
    };
    let daily = read(Selector::Daily(range.clone()))?;
    let overview = read(Selector::Overview {})?;
    for (i, case) in cases.iter().enumerate() {
        let day = &daily["days"][i];
        assert_eq!(day["kind"], case["kind"], "{}", case["id"]);
        assert_eq!(day["steps"], case["steps"]);
        assert_eq!(overview["days"][59 + i], *day);
    }
    assert_eq!(daily["days"][0]["strain"], 15.);
    let walk = &daily["days"][1];
    assert_eq!(walk["strain"], 24.); // 30 minutes at effort 2 plus 12k steps
    assert_eq!(walk["cardio"], 24.);
    let recent = Range {
        from: today - Duration::days(history.len() as i64 - 1),
        ..range
    };
    let week = read(Selector::Week(recent.clone()))?;
    assert_eq!(week["weeks"][0]["rest"], history.len());
    assert_eq!(week["weeks"][0]["workouts"], 2);
    assert_eq!(overview["tomorrow"], suggestion["tomorrow"]);
    assert_eq!(daily["days"][30]["tomorrow"], suggestion["tomorrow"]);
    let workouts = read(Selector::Workouts(recent))?;
    let rows = &workouts["workouts"];
    assert_eq!(rows[1]["activity"], "walking");
    assert_eq!(rows[1]["energy"], 123.);
    assert_eq!(rows[1]["strain"], 12.);
    let detail = read(Selector::Workout {
        key: rows[0]["key"].as_str().unwrap().into(),
    })?;
    assert_eq!(detail["tomorrow"], suggestion["tomorrow"]);
    Ok(())
}

#[test]
fn shared_contract_covers_every_read_kind_without_private_fields() -> Result<()> {
    let db = fixture()?;
    db.conn().execute_batch("PRAGMA query_only=ON")?;
    let mut cache = Cache::new("private-vault".into());
    let mut read = |value: Value| -> Result<Value> {
        let selector = serde_json::from_value(value)?;
        cache.read(&db, NOW, 0, Some(&selector), None)
    };
    let mut cases = vec![];
    let mut overview = read(json!({"kind":"overview"}))?;
    assert_eq!(overview["days"].as_array().unwrap().len(), 90);
    assert_eq!(overview["total"], 2);
    // The relay fixture needs just one representative day, not 89 empty rows.
    overview["days"] = json!([overview["days"][87]]);
    cases.push(overview);
    for kind in ["daily", "week", "strength", "cardio", "workouts"] {
        let report =
            read(json!({"kind":kind,"from":"2026-12-29","through":"2026-12-31","page":0}))?;
        assert!(!report.to_string().contains("\"lat\""));
        cases.push(report);
    }
    let daily = &cases[1]["days"];
    assert_eq!(daily[0]["kind"], "mixed");
    assert_eq!(daily[1]["kind"], "planned");
    assert_eq!(daily[2]["kind"], "missing");
    assert_eq!(daily[0]["strain"], 85.); // 63 reviewed + 18 TRIMP + 4 steps
    assert_eq!(cases[2]["weeks"][0]["volume"], 400.);
    let workouts = cases[5]["workouts"].clone();
    assert_eq!(workouts[0]["date"], "2026-12-29");
    assert_eq!(workouts[0]["duration"], 1_800_000);
    assert_eq!(workouts[0]["effort_method"], "auto_hr");
    assert_eq!(workouts[1]["effort_method"], "review");
    for w in workouts.as_array().unwrap() {
        let detail = read(json!({"kind":"workout","key":w["key"]}))?;
        assert_eq!(detail["workout"], *w);
        cases.push(detail);
    }
    assert_eq!(cases[6]["cardio"]["route"].as_array().unwrap().len(), 2);
    assert_eq!(cases[6]["before"], 63);
    assert_eq!(cases[7]["sets"][0]["warmup"], true);
    assert_eq!(cases[7]["workout"]["volume"], 400.);
    let wire = serde_json::to_string(&cases)?;
    for text in [
        "private",
        "aaaa1111",
        "notes",
        "device_id",
        "feelings",
        "source_key",
        "token",
        "triage",
        "uuid",
    ] {
        assert!(!wire.contains(text));
    }
    // Use obviously synthetic, deterministic identifiers in the shared fixture.
    let mut fixture = serde_json::to_string_pretty(&cases)?;
    for (i, row) in workouts.as_array().unwrap().iter().enumerate() {
        fixture = fixture.replace(
            row["key"].as_str().unwrap(),
            &format!("wk_{}", i.to_string().repeat(32)),
        );
    }
    assert_eq!(
        fixture,
        include_str!("../../../../contracts/analytics-v2.json").trim_end()
    );
    Ok(())
}

#[test]
fn closed_selectors_and_stable_scoped_keys() -> Result<()> {
    for raw in [
        json!({"kind":"overview","path":"/"}),
        json!({"kind":"workout","key":"private"}),
        json!({"kind":"daily","from":"2026-01-02","through":"2026-01-01","page":0}),
        json!({"kind":"week","from":"2026-01-02","through":"2026-01-03","page":0,"token":1}),
        json!({"kind":"export"}),
    ] {
        assert!(!serde_json::from_value::<Selector>(raw).is_ok_and(|s| s.valid()));
    }
    let db = fixture()?;
    let key = |scope: &str| -> Result<Value> {
        Ok(
            Cache::new(scope.into()).read(&db, NOW, 0, Some(&Selector::Overview {}), None)?
                ["workouts"][0]["key"]
                .clone(),
        )
    };
    assert_eq!(key("a")?, key("a")?);
    assert_ne!(key("a")?, key("b")?);
    Ok(())
}

// Generate the dedupe state in one batch. Replaying each individual historical
// edit would benchmark fixture setup instead of the actual read path.
#[test]
fn three_year_history_is_complete_and_paged() -> Result<()> {
    let db = fixture()?;
    let mut snapshot = load_dedupe_snapshot(&db)?;
    let run = snapshot
        .source_records
        .values()
        .find(|w| w.key.ecosystem == Ecosystem::AppleHealth)
        .unwrap()
        .clone();
    let today = date_from_timestamp_ms(NOW, 0);
    let first = today - Duration::days(1095);
    for day in 0..1096 {
        let date = first + Duration::days(day);
        let wake = date
            .and_hms_opt(7, 0, 0)
            .unwrap()
            .and_utc()
            .timestamp_millis();
        let id = format!("private-{day}");
        let mut w = run.clone();
        w.key = RecordKey::new(Ecosystem::AppleHealth, &id);
        w.healthkit_uuid = Some(id.clone());
        w.start_ms = wake + 3_600_000;
        w.end_ms = w.start_ms + 1_800_000;
        w.tz_offset_minutes = Some(0);
        snapshot.sleep_sessions.insert(
            w.key.clone(),
            SleepSession {
                key: w.key.clone(),
                start_ms: wake - 28_800_000,
                end_ms: wake,
                asleep_duration_ms: 28_800_000,
                in_bed_duration_ms: None,
                stages: vec![],
                attribution: w.attribution.clone(),
            },
        );
        snapshot.source_records.insert(w.key.clone(), w);
        let start = format!("{date}T08:00:00Z");
        let end = format!("{date}T08:30:00Z");
        db.conn().execute("INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,
            title,start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at)
            VALUES (?1,'ios',?1,'private-watch','running','running','private',?2,?3,1800,1800,'complete','now')",
            params![id,start,end])?;
        db.conn().execute("INSERT INTO workout_streams(workout_id,hr_samples_json,gps_points_json,splits_json,updated_at)
            SELECT ?1,hr_samples_json,gps_points_json,splits_json,'now' FROM workout_streams WHERE workout_id='run'",[&id])?;
        db.conn().execute("INSERT INTO raw_hrv_samples(id,ecosystem,origin_record_id,device_id,method,recorded_date,recorded_at_ms,value_ms,updated_at)
            VALUES (?1,'ios',?1,'private-watch','sdnn',?2,?3,60,'now')",params![id,date,wake])?;
        db.conn().execute("INSERT INTO raw_rhr_samples(id,ecosystem,origin_record_id,device_id,recorded_date,recorded_at_ms,bpm,updated_at)
            VALUES (?1,'ios',?1,'private-watch',?2,?3,55,'now')",params![id,date,wake])?;
        db.conn().execute("INSERT INTO raw_activity_samples(id,ecosystem,origin_record_id,device_id,device_tier,metric_type,start_time,end_time,int_value,ingested_at)
            VALUES (?1,'ios',?1,'private-watch','watch','steps',?2,?3,5000,'now')",params![id,start,end])?;
    }
    save_dedupe_snapshot(&db, &snapshot)?;
    db.conn().execute_batch("PRAGMA query_only=ON")?;
    let mut cache = Cache::new("fixture".into());
    let mut read = |selector: &Selector| -> Result<Value> {
        let start = std::time::Instant::now();
        let report = cache.read(&db, NOW + 12 * 3_600_000, 0, Some(selector), None)?;
        let elapsed = start.elapsed();
        let size = serde_json::to_vec(&report)?.len();
        eprintln!("{} {size} bytes {elapsed:?}", report["kind"]);
        assert!(size < 2_000_000);
        Ok(report)
    };
    let overview = read(&Selector::Overview {})?;
    assert_eq!(overview["from"], json!(first));
    assert_eq!(overview["total"], 1098);
    assert_eq!(overview["days"][89]["readiness"], 83);
    let mut keys = BTreeSet::new();
    let mut dates = vec![];
    for kind in ["workouts", "daily", "week", "cardio", "strength"] {
        let mut page = 0;
        loop {
            let selector = serde_json::from_value(
                json!({"kind":kind,"from":first,"through":today,"page":page}),
            )?;
            let report = read(&selector)?;
            if kind == "workouts" {
                for row in report["workouts"].as_array().unwrap() {
                    assert!(keys.insert(row["key"].as_str().unwrap().to_owned()));
                }
            } else if kind == "daily" {
                for row in report["days"].as_array().unwrap() {
                    dates.push(row["date"].clone());
                }
            }
            if report["next"].is_null() {
                break;
            }
            page += 1;
            assert_eq!(report["next"], page);
        }
    }
    assert_eq!(keys.len(), 1098);
    assert_eq!(
        dates,
        first
            .iter_days()
            .take(1096)
            .map(|date| json!(date))
            .collect::<Vec<_>>()
    );
    let detail = read(&Selector::Workout {
        key: overview["workouts"][0]["key"].as_str().unwrap().into(),
    })?;
    assert_eq!(detail["cardio"]["route_status"], "complete");
    if std::env::var_os("ANALYTICS_BENCH").is_some() {
        let mut times = [vec![], vec![], vec![]];
        for _ in 0..20 {
            let mut cold = Cache::new("fixture".into());
            for (i, selector) in [
                Selector::Overview {},
                Selector::Workouts(Range {
                    from: first,
                    through: today,
                    page: 0,
                }),
                Selector::Workout {
                    key: overview["workouts"][0]["key"].as_str().unwrap().into(),
                },
            ]
            .iter()
            .enumerate()
            {
                let start = std::time::Instant::now();
                let report = cold.read(&db, NOW + 12 * 3_600_000, 0, Some(selector), None)?;
                times[i].push(start.elapsed());
                assert!(serde_json::to_vec(&report)?.len() < 2_000_000);
            }
        }
        for (kind, mut samples) in ["cold overview", "index", "detail"].into_iter().zip(times) {
            samples.sort();
            eprintln!("{kind} p75 over 20 reads {:?}", samples[14]);
        }
    }
    Ok(())
}

#[test]
fn cache_invalidates_on_noncanonical_change_and_revision() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let path = dir.path().join("fixture.db");
    let key = MasterKey::from_bytes([11; 32]);
    let writer = Database::open_file(&path, &key)?;
    let reader = Database::open_file_readonly(&path, &key)?;
    let mut cache = Cache::new("fixture".into());
    let overview = Selector::Overview {};
    let initial = cache.read(&reader, NOW, 0, Some(&overview), None)?;
    assert_eq!(initial["sleep_goal_minutes"], 480);
    writer.conn().execute_batch(r#"
        INSERT INTO training_preferences VALUES ('global','sleep_goal_minutes','510','ios','private',1,'now');
        INSERT INTO training_preferences VALUES ('strength_profile','default','{"age":"40–59","preferredName":"private"}','ios','private',1,'now');
    "#)?;
    let updated = cache.read(&reader, NOW, 0, Some(&overview), None)?;
    assert_eq!(initial["vault_revision"], updated["vault_revision"]);
    assert_eq!(updated["sleep_goal_minutes"], 510);
    assert_eq!(cache.projection.as_ref().unwrap().max_hr, 170);
    assert!(!updated.to_string().contains("private"));
    let mut snapshot = load_dedupe_snapshot(&writer)?;
    snapshot.processed_batch_ids.insert("fixture-batch".into());
    let (revision, changed) = save_dedupe_snapshot(&writer, &snapshot)?;
    assert!(changed);
    let revised = cache.read(&reader, NOW, 0, Some(&overview), None)?;
    assert_eq!(revised["vault_revision"], revision);
    assert!(cache
        .read(&reader, NOW, 0, Some(&overview), Some("latest"))
        .is_err());
    Ok(())
}

#[test]
fn units_follow_selected_gym_without_exposing_preferences() -> Result<()> {
    let db = fixture()?;
    let mut cache = Cache::new("synthetic".into()).with_display_units(true);
    let overview = Selector::Overview {};
    let mut read = || cache.read(&db, NOW, 0, Some(&overview), None);
    assert_eq!(
        read()?["display_units"],
        json!({"weight":null,"distance":null})
    );
    db.conn().execute_batch(r#"
        INSERT INTO training_gyms(id,name,unit,bar_range_json,dumbbell_range_json,source_platform,source_device_id,updated_at)
        VALUES ('private-a','private','kg','{}','{}','ios','private','now'),
               ('private-b','private','lb','{}','{}','android','private','now');
        INSERT INTO training_preferences VALUES ('setting','selectedGymID','"PRIVATE-B"','ios','private',1,'now');
    "#)?;
    assert_eq!(
        read()?["display_units"],
        json!({"weight":"lb","distance":null})
    );
    db.conn().execute_batch(r#"
        INSERT INTO training_preferences VALUES ('health_settings','ios','{"distanceUnit":"kilometers","reviewStoreID":"private"}','ios','private',2,'now');
    "#)?;
    let report = read()?;
    assert_eq!(
        report["display_units"],
        json!({"weight":"lb","distance":"km"})
    );
    assert!(!report.to_string().contains("private"));
    db.conn().execute_batch(r#"
        UPDATE training_preferences SET value_json='"private-a"' WHERE scope='setting';
        UPDATE training_preferences SET value_json='{"distanceUnit":"private"}' WHERE scope='health_settings';
    "#)?;
    assert_eq!(
        read()?["display_units"],
        json!({"weight":"kg","distance":null})
    );
    db.conn()
        .execute("UPDATE training_gyms SET is_deleted=1", [])?;
    assert_eq!(read()?["display_units"]["weight"], Value::Null);
    let old = Cache::new("synthetic".into()).read(&db, NOW, 0, Some(&overview), None)?;
    assert!(old.get("display_units").is_none());
    Ok(())
}
