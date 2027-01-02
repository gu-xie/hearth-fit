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

// Replay the published transfers into the reader's committed view. The file
// checked by Chrome is generated by the production projection, never by the
// expected hash oracle. No private fixture identifiers may cross this boundary.
#[test]
fn canonical_web_wire() -> Result<()> {
    let db = Database::open_in_memory(&MasterKey::from_bytes([17; 32]))?;
    let conn = db.conn();
    conn.execute_batch("DELETE FROM canonical_v1_records;")?;
    let mut cache = Cache::new("synthetic".into())
        .with_display_units(true)
        .with_canonical(true);
    let mut transfers = json!({});
    let mut workout_keys = BTreeSet::new();
    for (operation, raw, now) in [
        (
            "snapshot",
            include_str!("../../../../../docs/sync/fixtures/canonical-v1/snapshot.json"),
            1793552400000_i64,
        ),
        (
            "changes",
            include_str!("../../../../../docs/sync/fixtures/canonical-v1/changes.json"),
            1793638800000,
        ),
    ] {
        let pages: Value = serde_json::from_str(raw)?;
        let first = &pages[0]["response"];
        let zone = first["reporting_time_zone"].as_str().unwrap();
        let revision = first["revision"].as_i64().unwrap();
        conn.execute(
            "UPDATE canonical_v1_meta SET revision=?1, reporting_time_zone=?2 WHERE id=1",
            params![revision, zone],
        )?;
        for page in pages.as_array().unwrap() {
            for row in page["response"]["records"].as_array().unwrap() {
                let kind = row["kind"].as_str().unwrap();
                let id = row["id"].as_str().unwrap();
                let rev = row["revision"].as_i64().unwrap();
                conn.execute("UPDATE canonical_v1_records SET valid_to=?3 WHERE kind=?1 AND id=?2 AND valid_to IS NULL",params![kind,id,rev])?;
                conn.execute("INSERT INTO canonical_v1_records(kind,id,revision,data_json) VALUES(?1,?2,?3,?4)",
                    params![kind,id,rev,(!row["data"].is_null()).then(||row["data"].to_string())])?;
            }
        }
        let mut report = cache.read(&db, now, 840, Some(&Selector::Overview {}), None)?;
        assert_eq!(report["vault_revision"], revision);
        assert_eq!(report["canonical"]["today"]["date"], report["through"]);
        let sleep = cache.read(&db, now, 840, None, Some("latest"))?;
        assert_eq!(sleep["vault_revision"], revision);
        assert_eq!(sleep["sleep_date"], "2026-11-01");
        assert_eq!(sleep["sleep_night"]["asleep_ms"], 28_800_000);
        assert_eq!(sleep["sleep_night"]["start_zone_offset_sec"], -18_000);
        assert_eq!(sleep["sleep_night"]["end_zone_offset_sec"], -21_600);
        let trends = cache.read(&db, now, -720, None, Some("trends"))?;
        let last = if operation == "snapshot" { 89 } else { 88 };
        assert_eq!(trends["sleep_trends"][last]["wake"], 360);
        assert_eq!(trends["sleep_trends"][last]["zone_changed"], true);
        // The browser replaces the initial previews with the complete pages.
        report["days"] = json!([]);
        report["workouts"] = json!([]);
        let range = Range {
            from: serde_json::from_value(report["from"].clone())?,
            through: serde_json::from_value(report["through"].clone())?,
            page: 0,
        };
        let mut wire = json!({"overview":report});
        for selector in [
            Selector::Daily(range.clone()),
            Selector::Workouts(range.clone()),
            Selector::Cardio(range.clone()),
            Selector::Strength(range),
        ] {
            let page = cache.read(&db, now + 600_000, -720, Some(&selector), None)?;
            let kind = page["kind"].as_str().unwrap().to_owned();
            assert_eq!(page["vault_revision"], revision);
            wire[kind] = page;
        }
        for w in wire["workouts"]["workouts"].as_array().unwrap().clone() {
            let key = w["key"].as_str().unwrap().to_owned();
            let detail = cache.read(
                &db,
                now,
                0,
                Some(&Selector::Workout { key: key.clone() }),
                None,
            )?;
            assert_eq!(detail["workout"], w);
            workout_keys.insert(key.clone());
            wire[key] = detail;
        }
        for private in [
            "origin_record_id",
            "device_id",
            "review_ids",
            "Pull / café",
            "d-h",
            "d-b",
        ] {
            assert!(!wire.to_string().contains(private));
        }
        if let Some(dir) = std::env::var_os("CANONICAL_QA_EXPORT") {
            export_qa(&db, operation, now, std::path::Path::new(&dir))?;
        }
        transfers[operation] = json!({"wire":wire,
            "inputs":cache.projection.as_ref().unwrap().canonical.as_ref().unwrap().inputs});
    }
    // Exercise real scoped keys above, then use clearly synthetic identifiers
    // in the checked-in fixture. Keep each key consistent across both transfers,
    // including the detail map and the test-only pre-redaction inputs.
    let mut fixture = serde_json::to_string(&transfers)?;
    for (i, key) in workout_keys.iter().enumerate() {
        fixture = fixture.replace(key, &format!("wk_{:032}", i + 1));
    }
    let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../../contracts/web-canonical-v1.json");
    if std::env::var_os("UPDATE_WEB_CANONICAL_FIXTURE").is_some() {
        std::fs::write(&path, format!("{fixture}\n"))?;
    }
    let expected: Value = serde_json::from_str(&std::fs::read_to_string(path)?)?;
    assert_eq!(expected, serde_json::from_str::<Value>(&fixture)?);
    Ok(())
}

#[test]
fn canonical_publication_updates_daily_detail_and_zones_together() -> Result<()> {
    let mut db = fixture()?;
    db.conn().execute_batch(r#"
        INSERT INTO training_preferences VALUES('global','reporting_time_zone','"America/Chicago"','vault','fixture',1,'now');
        INSERT INTO raw_hr_samples(id,ecosystem,origin_record_id,device_id,sample_time,bpm,ingested_at)
        VALUES ('cross','android','cross','other','2026-12-30T01:01:00Z',190,'now'),
               ('end','android','end','other','2026-12-30T01:31:00Z',210,'now');
    "#)?;
    let mut cache = Cache::new("test".into())
        .with_display_units(true)
        .with_canonical(true);
    assert!(cache.needs_publication(&db, NOW)?);
    let revision = crate::canonical_v1::refresh(&mut db, NOW)?;
    assert!(!cache.needs_publication(&db, NOW)?);
    let read = Selector::Overview {};
    let overview = cache.read(&db, NOW, 840, Some(&read), None)?;
    assert_eq!(overview["vault_revision"], revision);
    assert_eq!(overview["through"], "2026-12-30");
    assert_eq!(cache.next_transition(), Some(NOW + 6 * 3_600_000));
    let run = &overview["workouts"][0];
    assert_eq!(run["date"], "2026-12-29");
    assert_eq!(run["hr_sources"], json!(["Apple Health", "Health Connect"]));
    assert_eq!(run["hr_samples"], 3);
    assert_eq!(run["avg"], 169);
    assert_eq!(run["peak"], 190);
    let workout = Selector::Workout {
        key: run["key"].as_str().unwrap().into(),
    };
    let detail = cache.read(&db, NOW + 600_000, -720, Some(&workout), None)?;
    assert_eq!(&detail["workout"], run);
    let cardio = &detail["cardio"];
    assert_eq!(cardio["hr"].as_array().unwrap().len(), 3);
    assert_eq!(cardio["hr"][1]["bpm"], 190.);
    assert_eq!(
        cardio["zones"]
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v.as_f64().unwrap())
            .sum::<f64>(),
        1860.
    );
    let key = cache.projection.as_ref().unwrap().entries.as_ptr();
    let same = cache.read(&db, NOW + 900_000, -720, Some(&read), None)?;
    assert_eq!(cache.projection.as_ref().unwrap().entries.as_ptr(), key);
    assert_eq!(same["vault_revision"], revision);
    db.conn()
        .execute("UPDATE raw_hr_samples SET bpm=130 WHERE id='cross'", [])?;
    let edited = crate::canonical_v1::refresh(&mut db, NOW + 900_000)?;
    assert!(edited > revision);
    let latest = cache.read(&db, NOW + 900_000, 0, Some(&workout), None)?;
    assert_eq!(latest["vault_revision"], edited);
    assert_eq!(latest["workout"]["peak"], 172);
    assert_eq!(latest["cardio"]["hr"][1]["bpm"], 130.);
    assert!(cache.needs_publication(&db, NOW + 6 * 3_600_000)?);
    Ok(())
}

#[test]
fn canonical_sleep_keeps_published_night_and_adds_only_nonoverlapping_naps() -> Result<()> {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([18; 32]))?;
    let date = date_from_timestamp_ms(NOW, 0);
    let hour = 3_600_000;
    let wake = NOW + 7 * hour;
    let nap = NOW + 14 * hour;
    crate::canonical_triage::ingest_canonical_health_batch(
        &mut db,
        "ios",
        "watch",
        &serde_json::from_value(json!({"sleep_sessions": [
            {"origin_record_id": "overlap", "start_ms": wake - 9 * hour,
             "end_ms": wake, "asleep_duration_ms": 9 * hour},
            {"origin_record_id": "nap", "start_ms": nap, "end_ms": nap + hour,
             "asleep_duration_ms": hour}
        ]}))?,
    )?;
    let days = BTreeMap::from([(
        date,
        json!({"sleep": {"start_ms": wake - 8 * hour, "end_ms": wake,
            "asleep_ms": 8 * hour, "ecosystem": "health_connect", "stages": []}}),
    )]);
    let report = crate::sleep_report::canonical_sleep(
        &db,
        &days,
        chrono_tz::UTC,
        date,
        8.0,
        nap + hour,
        false,
    )?;
    assert_eq!(report["sleep_night"]["asleep_ms"], 8 * hour);
    assert_eq!(report["sleep_naps"].as_array().unwrap().len(), 1);
    assert_eq!(report["sleep_naps"][0]["start_ms"], nap);
    Ok(())
}

fn export_qa(db: &Database, name: &str, now: i64, directory: &std::path::Path) -> Result<()> {
    let mut cache = Cache::new("synthetic".into())
        .with_display_units(true)
        .with_canonical(true);
    let mut overview = cache.read(db, now, 0, Some(&Selector::Overview {}), None)?;
    let revision = overview["vault_revision"].as_i64().unwrap();
    let range = Range {
        from: serde_json::from_value(overview["from"].clone())?,
        through: serde_json::from_value(overview["through"].clone())?,
        page: 0,
    };
    overview["days"] = json!([]);
    overview["workouts"] = json!([]);
    let mut wire = json!({"overview":overview});
    for selector in [
        Selector::Daily(range.clone()),
        Selector::Workouts(range.clone()),
        Selector::Strength(range.clone()),
        Selector::Cardio(range.clone()),
    ] {
        let page = cache.read(db, now, 0, Some(&selector), None)?;
        let key = page["kind"].as_str().unwrap().to_owned();
        let mut next = page["next"].as_u64();
        wire[&key] = page;
        while let Some(index) = next {
            let request = serde_json::from_value(
                json!({"kind":key,"from":range.from,"through":range.through,"page":index}),
            )?;
            let more = cache.read(db, now, 0, Some(&request), None)?;
            next = more["next"].as_u64();
            wire[format!("{key}-{index}")] = more;
        }
    }
    for w in wire["workouts"]["workouts"].as_array().unwrap().clone() {
        let key = w["key"].as_str().unwrap().to_owned();
        wire[&key] = cache.read(
            db,
            now,
            0,
            Some(&Selector::Workout { key: key.clone() }),
            None,
        )?;
    }
    let inputs = &cache
        .projection
        .as_ref()
        .unwrap()
        .canonical
        .as_ref()
        .unwrap()
        .inputs;
    let mut rows = Vec::new();
    let mut stmt=db.conn().prepare("SELECT kind,id,revision,data_json FROM canonical_v1_records WHERE valid_to IS NULL AND data_json IS NOT NULL ORDER BY kind,id")?;
    let mut cursor = stmt.query([])?;
    while let Some(r) = cursor.next()? {
        rows.push(json!({"kind":r.get::<_,String>(0)?,"id":r.get::<_,String>(1)?,"revision":r.get::<_,i64>(2)?,
            "data":serde_json::from_str::<Value>(&r.get::<_,String>(3)?)?,"replaced_by":null}));
    }
    let zone = &wire["overview"]["canonical"]["reporting_time_zone"];
    let date = &wire["overview"]["through"];
    let page = json!({"version":1,"revision":revision,"records":rows,"reporting_time_zone":zone,"next_cursor":null,"changes_cursor":"synthetic"});
    std::fs::write(
        directory.join(format!("{name}.json")),
        serde_json::to_vec(&json!([{"cursor":null,"response":page}]))?,
    )?;
    std::fs::write(
        directory.join(format!("wire-{name}.json")),
        serde_json::to_vec(&json!({"inputs":inputs,"wire":wire}))?,
    )?;
    std::fs::write(
        directory.join(format!("vault-{name}.json")),
        serde_json::to_vec(
            &json!({"version":1,"revision":revision,"reporting_date":date,"reporting_time_zone":zone,"records":rows}),
        )?,
    )?;
    Ok(())
}

#[test]
fn new_year_release_projection() -> Result<()> {
    use crate::canonical_triage::ingest_canonical_health_batch;
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([71; 32]))?;
    db.conn().execute_batch(r#"INSERT INTO training_preferences VALUES('global','reporting_time_zone','"America/Chicago"','vault','fixture',1,'now')"#)?;
    let mut apple = Vec::new();
    let mut android = Vec::new();
    let mut import = |eco: &str, body: Value| -> Result<()> {
        ingest_canonical_health_batch(&mut db, eco, eco, &serde_json::from_value(body)?)?;
        Ok(())
    };
    for day in ["2026-12-29", "2026-12-30", "2026-12-31", "2027-01-01"] {
        let end =
            chrono::DateTime::parse_from_rfc3339(&format!("{day}T12:00:00Z"))?.timestamp_millis();
        let mut night = json!({"origin_record_id":format!("night-{day}"),"source_revision":1,
            "start_ms":end-28_800_000,"end_ms":end,"asleep_duration_ms":28_800_000,"stages":[
            {"start_ms":end-28_800_000,"end_ms":end-21_600_000,"stage":"deep"},
            {"start_ms":end-21_600_000,"end_ms":end,"stage":"core"}]});
        import(
            "android",
            json!({"sleep_sessions":[night],
            "hrv_samples":[{"origin_record_id":format!("hrv-{day}"),"method":"rmssd","recorded_date":day,"recorded_at_ms":end,"value_ms":48}],
            "rhr_samples":[{"origin_record_id":format!("rhr-{day}"),"recorded_date":day,"recorded_at_ms":end,"bpm":58}]}),
        )?;
        android.push(night.clone());
        night["start_ms"] = json!(end - 25_200_000);
        night["asleep_duration_ms"] = json!(25_200_000);
        night["stages"] = json!([]);
        import("ios", json!({"sleep_sessions":[night]}))?;
        apple.push(night);
    }
    let mut edits = apple[..2].to_vec();
    edits[0]["source_revision"] = json!(2);
    edits[0]["asleep_duration_ms"] = json!(24_600_000);
    edits[1]["source_revision"] = json!(2);
    edits[1]["is_deleted"] = json!(true);
    for (eco, nights) in [("ios", edits), ("ios", apple), ("android", android)] {
        import(eco, json!({"sleep_sessions":nights}))?;
    }
    for (eco, count) in [("ios", 750), ("android", 950)] {
        import(
            eco,
            json!({"activity_samples":[{"origin_record_id":"steps","metric_type":"steps","int_value":count,
            "start_time":"2027-01-01T14:00:00Z","end_time":"2027-01-01T15:00:00Z"}]}),
        )?;
    }
    for (eco, id, date) in [
        ("ios", "old", "2025-12-01"),
        ("ios", "year", "2026-06-01"),
        ("ios", "apple_health", "2026-12-30"),
        ("android", "health_connect", "2026-12-29"),
        ("ios", "shared", "2026-12-31"),
        ("android", "shared", "2026-12-31"),
    ] {
        db.conn().execute("INSERT INTO raw_workouts(id,ecosystem,origin_record_id,device_id,raw_activity_type,canonical_subtype,title,start_time,end_time,elapsed_duration_sec,active_duration_sec,route_status,ingested_at)
            VALUES(?1,?2,?3,?2,'running','running','Run',?4||'T16:00:00Z',?4||'T17:00:00Z',3600,3600,'none','now')",params![format!("{eco}-{id}"),eco,id,date])?;
    }
    db.conn().execute_batch(r#"
        INSERT INTO training_workouts(id,status,gym_id,split,minutes,plan_json,started_at,finished_at,source_platform,source_device_id,origin_record_id,updated_at)
        VALUES ('lift','completed','gym','Pull',60,'{"gym":{"unit":"kg"}}','2027-01-01T16:00:00Z','2027-01-01T17:00:00Z','ios','phone','lift','now');
        INSERT INTO training_sets(id,workout_id,completed_index,exercise,load,reps,logged_at,source_platform,source_device_id,updated_at)
        VALUES ('set','lift',0,'Row',30,8,'2027-01-01T16:10:00Z','ios','phone','now');
        INSERT INTO raw_hr_samples(id,ecosystem,origin_record_id,device_id,sample_time,bpm,ingested_at)
        VALUES ('a','android','hr','android','2027-01-01T16:15:00Z',110,'now'),('b','ios','hr','ios','2027-01-01T16:45:00Z',130,'now')"#)?;
    let mut last = 0;
    for (name, time) in [
        ("new_year", "2027-01-02T05:59:59Z"),
        ("midnight", "2027-01-02T06:00:00Z"),
        ("stale", "2027-01-03T00:00:01Z"),
    ] {
        let now = chrono::DateTime::parse_from_rfc3339(time)?.timestamp_millis();
        let rev = crate::canonical_v1::refresh(&mut db, now)?;
        assert!(rev >= last && (name != "midnight" || rev > last));
        last = rev;
        let tmp = tempfile::tempdir()?;
        let dir = std::env::var_os("CANONICAL_QA_EXPORT")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|| tmp.path().to_owned());
        export_qa(&db, name, now, &dir)?;
    }
    Ok(())
}

// Partition only the synthetic test input, by complete reporting day.
// Each row still runs through the production allowlist and detail selector.
// The browser model rejoins these scoped keys with pre-redaction inputs.
#[test]
#[ignore = "requires the full synthetic volume export"]
fn canonical_web_volume() -> Result<()> {
    use std::io::{BufRead, BufReader, BufWriter, Write};
    use std::process::{Command, Stdio};
    let dir =
        std::path::PathBuf::from(std::env::var_os("CANONICAL_WEB_VOLUME").context("evidence")?);
    let mut reader = Command::new("gzip")
        .arg("-dc")
        .arg(dir.join("vault.jsonl.gz"))
        .stdout(Stdio::piped())
        .spawn()?;
    let mut lines = BufReader::new(reader.stdout.take().unwrap()).lines();
    let header: Value = serde_json::from_str(&lines.next().context("header")??)?;
    ensure!(
        header["revision"] == 242
            && header["reporting_time_zone"] == "UTC"
            && header["reporting_date"] == "2027-01-01"
            && header["role"] == "vault"
    );
    let output = std::fs::File::create_new(dir.join("web-wire.jsonl.gz"))?;
    let mut writer = Command::new("gzip")
        .arg("-1")
        .stdin(Stdio::piped())
        .stdout(output)
        .spawn()?;
    let mut out = BufWriter::new(writer.stdin.take().unwrap());
    let db = Database::open_in_memory(&MasterKey::from_bytes([31; 32]))?;
    db.conn().execute(
        "UPDATE canonical_v1_meta SET reporting_time_zone='UTC',revision=242",
        [],
    )?;
    let mut statement = db
        .conn()
        .prepare("SELECT value->>'$.kind',value->>'$.id',value->'$.data' FROM json_each(?)")?;
    let mut partition = Vec::new();
    let mut days = BTreeMap::new();
    let mut singletons = Vec::new();
    let mut date = String::new();
    let mut count = 0;
    let mut publish = |items: &mut Vec<Value>| -> Result<()> {
        let input = serde_json::to_string(items)?;
        let mut view = canonical::from_rows(&db, "synthetic", 242, statement.query([input])?)?;
        let day = view.day(view.first);
        let mut workouts = Vec::new();
        for index in 0..view.entries.len() {
            let key = view.entries[index].row["key"].as_str().unwrap().to_owned();
            let mut detail = view.report(&db, &Selector::Workout { key })?;
            ensure!(
                detail["workout"] == view.entries[index].row
                    && detail["sets"].as_array().unwrap().is_empty()
            );
            workouts.push(detail["workout"].take());
        }
        let history = view.canonical.as_ref().unwrap();
        writeln!(
            out,
            "{}",
            json!({"canonical":history.overview, "day":day,
            "workouts":workouts, "inputs":history.inputs,"revision":view.revision})
        )?;
        items.clear();
        Ok(())
    };
    for line in lines {
        let mut item: Value = serde_json::from_str(&line?)?;
        let row = item["record"].take();
        count += 1;
        match row["kind"].as_str() {
            Some("day") => {
                ensure!(days
                    .insert(row["id"].as_str().unwrap().to_owned(), row.to_string())
                    .is_none());
            }
            Some("today" | "sources") => singletons.push(row),
            Some("workout") => {
                let next = row["data"]["date"].as_str().unwrap();
                if date != next {
                    if !partition.is_empty() {
                        publish(&mut partition)?;
                    }
                    date = next.to_owned();
                    partition.extend(singletons.iter().cloned());
                    partition.push(serde_json::from_str(
                        &days.remove(next).context("missing reporting day")?,
                    )?);
                }
                partition.push(row);
            }
            _ => anyhow::bail!("bad volume key"),
        }
    }
    publish(&mut partition)?;
    ensure!(count == 4_800_002 && days.is_empty() && reader.wait()?.success());
    drop(out);
    ensure!(writer.wait()?.success());
    Ok(())
}
