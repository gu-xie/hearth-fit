//! Synthetic RC fixtures through real ingest, reconciliation and the phone read model.
use chrono::{DateTime, Duration, NaiveDate};
use pulsebridge_core::{
    canonical_triage::ingest_canonical_health_batch,
    db::{Database, MasterKey, LATEST_SCHEMA_VERSION},
    health_read_set_store::{build_canonical_health_sleep, CanonicalHealthSleepResponse},
};
use serde_json::{json, Value};

const M: i64 = 60_000;
const D: i64 = 1440 * M;
fn day() -> NaiveDate {
    NaiveDate::from_ymd_opt(2026, 5, 15).unwrap()
}
fn wake() -> i64 {
    day()
        .and_hms_opt(7, 0, 0)
        .unwrap()
        .and_utc()
        .timestamp_millis()
}
fn db() -> Database {
    Database::open_in_memory(&MasterKey::from_bytes([17; 32])).unwrap()
}
fn put(db: &mut Database, platform: &str, data: Value) {
    ingest_canonical_health_batch(
        db,
        platform,
        "synthetic",
        &serde_json::from_value(data).unwrap(),
    )
    .unwrap();
}
fn segment(a: i64, b: i64, stage: &str) -> Value {
    json!({"stage":stage,"start_ms":a,"end_ms":b})
}
fn night(id: &str, end: i64, minutes: i64, stage: &str) -> Value {
    let start = end - minutes * M;
    let stages = if stage.is_empty() {
        vec![]
    } else {
        vec![segment(start, end, stage)]
    };
    json!({"origin_record_id":id,"device_id":"fixture","device_kind":"watch",
        "start_ms":start,"end_ms":end,"asleep_duration_ms":minutes*M,"stages":stages,"source_revision":1})
}
fn read(db: &Database, n: i64) -> CanonicalHealthSleepResponse {
    build_canonical_health_sleep(db, day() - Duration::days(n - 1), day(), 0, 8.).unwrap()
}
fn main(db: &Database) -> Value {
    serde_json::to_value(read(db, 1).days.pop().unwrap().main_sleep.unwrap()).unwrap()
}

#[test]
fn full_night_shared_fixture() {
    let mut db = db();
    let a = wake() - 480 * M;
    let mut s = night("full", a + 490 * M, 490, "");
    s["asleep_duration_ms"] = json!(440 * M);
    s["in_bed_duration_ms"] = json!(550 * M);
    s["start_zone_offset_sec"] = json!(0);
    s["end_zone_offset_sec"] = json!(0);
    s["stages"] = json!([
        (0, 10, "awake"),
        (10, 220, "core"),
        (220, 280, "deep"),
        (280, 300, "rem"),
        (300, 340, "awake"),
        (340, 490, "rem")
    ]
    .map(|(x, y, k)| segment(a + x * M, a + y * M, k)));
    put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    let response = read(&db, 1);
    let r = response.days[0]
        .main_sleep
        .as_ref()
        .unwrap()
        .report
        .as_ref()
        .unwrap();
    assert_eq!(
        (
            r.window_ms,
            r.totals_ms["awake"],
            r.awakenings.as_ref().unwrap().len()
        ),
        (490 * M, 50 * M, 1)
    );
    assert_eq!(r.continuity_percent.unwrap().round(), 90.);
    assert_eq!(r.efficiency_percent, Some(80.));
    assert_eq!(r.goal_percent, Some(92));
    assert_eq!(
        r.headline.as_deref(),
        Some("Solid sleep with a long morning pause")
    );
    assert_eq!(r.asleep_percent["core"], 100. * 210. / 440.);
    let mut fixture = serde_json::to_value(response).unwrap();
    fixture.as_object_mut().unwrap().remove("vault_revision");
    assert_eq!(
        fixture,
        serde_json::from_str::<Value>(include_str!("../../../contracts/sleep-v2-night.json"))
            .unwrap()
    );
}

#[test]
fn stages_unknown_unspecified_clipping_ties_gaps_efficiency_and_goal() {
    for (mins, goal) in [(480, 100), (360, 75), (540, 100)] {
        let mut db = db();
        put(
            &mut db,
            "ios",
            json!({"sleep_sessions":[night("a",wake(),mins,"unspecified")]}),
        );
        let s = main(&db);
        let r = &s["report"];
        assert_eq!(r["goal_percent"], goal);
        assert_eq!(r["detailed"], false);
        assert!(r["totals_ms"]["deep"].is_null() && r["totals_ms"]["awake"].is_null());
        assert!(r["efficiency_percent"].is_null());
        assert_eq!(r["continuity_percent"], 100.);
    }
    let mut db = db();
    let mut s = night("band", wake(), 480, "");
    put(&mut db, "android", json!({"sleep_sessions":[s]}));
    assert_eq!(main(&db)["report"]["headline"], "Estimated sleep: 8h 0m");
    let a = wake() - 480 * M;
    s["source_revision"] = json!(2);
    s["asleep_duration_ms"] = json!(390 * M);
    s["in_bed_duration_ms"] = json!(360 * M);
    s["stages"] = json!([segment(a-M,a+400*M,"unspecified"),
        segment(a+20*M,a+120*M,"core"),segment(a+20*M,a+60*M,"deep"),segment(a+60*M,a+130*M,"rem"),
        {"stage":"unspecified","unknown":true,"start_ms":a+400*M,"end_ms":wake()+M}]);
    put(&mut db, "android", json!({"sleep_sessions":[s]}));
    let session = main(&db);
    assert_eq!(session["stages"][4]["stage"], "unknown");
    let r = &session["report"];
    assert_eq!(
        r["totals_ms"],
        json!({"core":100*M,"rem":10*M,"unspecified":290*M,"unknown":80*M})
    );
    assert_eq!(r["partial"], true);
    assert_eq!(r["efficiency_reason"], "Time in bed inconsistent");
    assert!(r["continuity_percent"].is_null() && r["efficiency_percent"].is_null());
    assert_eq!(session["asleep_duration_ms"], 390 * M);
    let mut bed = night("bed", wake() - D, 480, "");
    bed["asleep_duration_ms"] = json!(0);
    bed["in_bed_duration_ms"] = json!(480 * M);
    put(&mut db, "ios", json!({"sleep_sessions":[bed]}));
    assert!(read(&db, 2).days[0].main_sleep.is_none());
}

#[test]
fn history_selected_day_quartiles_replay_correction_tombstone_and_late_sync() {
    let mut db = db();
    assert_eq!(read(&db, 1).days[0].headline, "No overnight sleep recorded");
    let mut sessions = vec![
        night("excluded", wake() - 31 * D, 300, "core"),
        night("selected", wake(), 480, "core"),
        night("nap", wake() + 420 * M, 30, "deep"),
    ];
    for i in 1..=6 {
        sessions.push(night(&format!("n{i}"), wake() - i * D, 420 + i, "core"));
    }
    let batch = json!({"sleep_sessions":sessions});
    put(&mut db, "ios", batch.clone());
    let before = read(&db, 7);
    put(&mut db, "ios", batch);
    assert_eq!(read(&db, 7), before);
    let c = &main(&db)["report"]["comparisons"]["asleep_ms"];
    assert_eq!(c["count"], 6);
    assert!(c["mean"].is_null());
    for i in 7..=30 {
        put(
            &mut db,
            "ios",
            json!({"sleep_sessions":[night(&format!("n{i}"),wake()-i*D,420+i,"core")]}),
        );
        if i == 7 {
            let c = &main(&db)["report"]["comparisons"]["asleep_ms"];
            assert_eq!(c["count"], 7);
            assert_eq!(c["mean"], 424. * M as f64);
            assert_eq!(c["p25"], 422.5 * M as f64);
            assert_eq!(c["p75"], 425.5 * M as f64);
        }
    }
    assert_eq!(main(&db)["report"]["comparisons"]["core_ms"]["count"], 30);
    for n in [7, 30, 90] {
        let feed = read(&db, n);
        assert_eq!(feed.days.len(), n as usize);
        assert_eq!(feed.latest_completed, Some(day()));
        assert_eq!(feed.schedule.unwrap().wake_variation_minutes, Some(0.));
        if n == 90 {
            assert!(feed.days[0].main_sleep.is_none());
        }
    }
    let mut edit = night("n1", wake() - D, 481, "unspecified");
    edit["source_revision"] = json!(2);
    put(&mut db, "ios", json!({"sleep_sessions":[edit]}));
    let c = &main(&db)["report"]["comparisons"];
    assert_eq!(c["core_ms"]["count"], 29);
    assert_eq!(c["asleep_ms"]["mean"], 437.5 * M as f64);
    for id in ["n1", "selected"] {
        put(
            &mut db,
            "ios",
            json!({"sleep_sessions":[{"origin_record_id":id,"start_ms":0,"end_ms":0,"asleep_duration_ms":0,"source_revision":3,"is_deleted":true}]}),
        );
        if id == "n1" {
            assert_eq!(main(&db)["report"]["comparisons"]["asleep_ms"]["count"], 29);
        }
    }
    let feed = read(&db, 7);
    assert_eq!(feed.latest_completed, Some(day() - Duration::days(2)));
    assert_eq!(feed.days[6].naps.len(), 1);
    assert!(feed.days[6].main_sleep.is_none());
    assert_eq!(
        feed.days[4]
            .main_sleep
            .as_ref()
            .unwrap()
            .report
            .as_ref()
            .unwrap()
            .totals_ms["core"],
        422 * M
    );
}

#[test]
fn overlap_winner_owns_offsets_suppression_and_split_gap_in_both_orders() {
    for reverse in [false, true] {
        for (watch, band, winner) in [
            ("core", "", "Apple Watch"),
            ("", "deep", "Android wearable"),
            ("core", "deep", "Android wearable"),
        ] {
            let mut db = db();
            let mut a = night("watch", wake(), 480, watch);
            let mut b = night("band", wake(), 480, band);
            a["asleep_duration_ms"] = json!(440 * M);
            a["start_zone_offset_sec"] = json!(0);
            b["start_zone_offset_sec"] = json!(3600);
            let mut batches = [("ios", a), ("android", b)];
            if reverse {
                batches.reverse();
            }
            for (platform, s) in batches {
                put(&mut db, platform, json!({"sleep_sessions":[s]}));
            }
            let ios = winner == "Apple Watch";
            put(
                &mut db,
                if ios { "ios" } else { "android" },
                json!({"sleep_sessions":[
                night("split",wake()+90*M,30,"core"),night("nap",wake()+450*M,30,"deep")]}),
            );
            let feed = read(&db, 1);
            let s = feed.days[0].main_sleep.as_ref().unwrap();
            let r = s.report.as_ref().unwrap();
            assert_eq!(r.source, winner);
            assert_eq!(s.start_zone_offset_sec, if ios { 0 } else { 3600 });
            assert_eq!(r.goal_percent, Some(if ios { 92 } else { 100 }));
            assert_eq!(r.other_recordings.len(), 1);
            assert_eq!(
                r.other_recordings[0].selection_reason,
                if watch.is_empty() || band.is_empty() {
                    "Recorded sleep stages"
                } else {
                    "More recorded time asleep"
                }
            );
            assert_eq!(
                r.other_recordings[0].asleep_ms,
                if ios { 480 * M } else { 440 * M }
            );
            let naps = &feed.days[0].naps;
            assert_eq!(naps.len(), 2);
            assert_eq!(naps[0].report.as_ref().unwrap().split_gap_ms, Some(60 * M));
            assert_eq!(naps[1].report.as_ref().unwrap().split_gap_ms, None);
        }
    }
}

#[test]
fn utc_missing_and_dst_use_elapsed_not_wall_time() {
    let mut db = db();
    for (i, (a, b, h)) in [(-6, -5, 8), (-5, -6, 10), (0, 0, 9)]
        .into_iter()
        .enumerate()
    {
        let mut s = night(
            &format!("dst{i}"),
            wake() - i as i64 * D - b * 60 * M,
            h * 60,
            "core",
        );
        s["start_zone_offset_sec"] = json!(a * 3600);
        s["end_zone_offset_sec"] = json!(b * 3600);
        put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    }
    put(
        &mut db,
        "ios",
        json!({"sleep_sessions":[night("missing",wake()-3*D,480,"deep")]}),
    );
    let feed =
        build_canonical_health_sleep(&db, day() - Duration::days(3), day(), -240, 8.).unwrap();
    assert_eq!(feed.schedule.unwrap().count, 2);
    for (i, d) in feed.days.iter().enumerate() {
        let s = d.main_sleep.as_ref().unwrap();
        assert_eq!(
            s.report.as_ref().unwrap().window_ms,
            [8, 9, 10, 8][i] * 60 * M
        );
        assert_eq!(s.start_offset_supplied, i != 0);
        assert_eq!(s.end_offset_supplied, i != 0);
        if i == 0 {
            assert_eq!(s.start_zone_offset_sec, -14400);
        } else {
            assert_eq!(
                (s.start_ms + i64::from(s.start_zone_offset_sec) * 1000).rem_euclid(D),
                22 * 60 * M
            );
            assert_eq!(
                (s.end_ms + i64::from(s.end_zone_offset_sec) * 1000).rem_euclid(D),
                7 * 60 * M
            );
        }
    }
}

#[test]
fn vault_migration_numbers_are_unique_and_match_the_ledger() {
    // Version 2 is implemented entirely in Rust.
    let mut versions = vec![2_i64];
    for entry in std::fs::read_dir(concat!(env!("CARGO_MANIFEST_DIR"), "/migrations")).unwrap() {
        let path = entry.unwrap().path();
        if path.extension().is_some_and(|ext| ext == "sql") {
            let name = path.file_name().unwrap().to_str().unwrap();
            versions.push(name.split_once('_').unwrap().0.parse().unwrap());
        }
    }
    versions.sort_unstable();
    assert_eq!(versions, (1..=LATEST_SCHEMA_VERSION).collect::<Vec<_>>());
}

#[test]
fn fresh_and_v9_repeat_migration_without_changing_rows_or_pairing() {
    const PRODUCTION_SCHEMA: i64 = 9;
    for version in [PRODUCTION_SCHEMA, LATEST_SCHEMA_VERSION] {
        let tmp = tempfile::tempdir().unwrap();
        let file = tmp.path().join("fixture.db");
        let key = MasterKey::from_bytes([23; 32]);
        let db = Database::open_file_up_to_version(&file, &key, version).unwrap();
        db.conn().execute_batch("INSERT INTO devices(id,ecosystem,device_tier,display_name,created_at)
            VALUES('fixture','ios','watch','Synthetic','2026-01-01');
            INSERT INTO raw_sleep_sessions(id,ecosystem,origin_record_id,device_id,start_ms,end_ms,asleep_duration_ms,updated_at)
            VALUES('night','ios','sleep','fixture',1000,5000,4000,'2026-01-01');").unwrap();
        drop(db);
        let db = Database::open_file(&file, &key).unwrap();
        assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);
        let versions = db
            .conn()
            .prepare("SELECT version FROM schema_migrations ORDER BY version")
            .unwrap()
            .query_map([], |r| r.get::<_, i64>(0))
            .unwrap()
            .collect::<Result<Vec<_>, _>>()
            .unwrap();
        assert_eq!(versions, (1..=LATEST_SCHEMA_VERSION).collect::<Vec<_>>());
        let before = db.conn().total_changes();
        for _ in 0..2 {
            db.apply_migrations_up_to(LATEST_SCHEMA_VERSION).unwrap();
            assert_eq!(db.conn().total_changes(), before);
            let rows:i64=db.conn().query_row("SELECT count(*) FROM raw_sleep_sessions s JOIN devices d ON d.id=s.device_id
                WHERE s.asleep_duration_ms=4000 AND s.start_offset_supplied IS NULL AND s.end_offset_supplied IS NULL",[],|r|r.get(0)).unwrap();
            assert_eq!(rows, 1);
        }
    }
}

fn vital(id: &str, metric: &str, kind: &str, t: i64, v: f64) -> Value {
    json!({"origin_record_id":id,"device_id":"fixture","device_kind":"watch","metric_type":metric,
        "value_kind":kind,"recorded_at_ms":t,"recorded_date":day(),"value":v})
}
#[test]
fn vitals_half_open_source_priority_hrv_methods_and_independent_missing_rows() {
    let mut db = db();
    let a = wake() - 480 * M;
    let hr = |i: i64, value: i64| {
        json!({"origin_record_id":format!("p{i}"),"device_id":"fixture","device_kind":"watch",
        "sample_time":DateTime::from_timestamp_millis(a+i*M).unwrap().to_rfc3339(),"bpm":value})
    };
    let hrv = |id: &str, device: &str, method: &str, value: i64| {
        json!({"origin_record_id":id,"device_id":device,
        "method":method,"recorded_at_ms":a+M,"recorded_date":day(),"value_ms":value})
    };
    put(
        &mut db,
        "ios",
        json!({"sleep_sessions":[night("watch",wake(),480,"deep")],
        "heart_rate_samples":[hr(-1,99),hr(0,48),hr(4,54),hr(24,60),hr(480,110)],
        "hrv_samples":[hrv("a","fixture","sdnn",40),hrv("b","fixture","sdnn",60),
            hrv("c","other","sdnn",99),hrv("d","other","sdnn",99),hrv("e","other","sdnn",99),
            hrv("f","other","rmssd",30),hrv("g","other","rmssd",50),hrv("h","third","rmssd",90)],
        "vital_samples":[vital("sat","oxygen_saturation","point",a,98.),vital("sat2","oxygen_saturation","point",a+M,96.),
            vital("resp","respiratory_rate","point",a,14.),vital("body","body_temperature","point",a,37.)]}),
    );
    let v = &main(&db)["report"]["vitals"]["readings"];
    assert_eq!(v["heart_rate"]["minimum"], 48.);
    assert_eq!(v["heart_rate"]["maximum"], 60.);
    assert_eq!(v["heart_rate"]["value"], 54.);
    assert_eq!(
        v["heart_rate"]["series"],
        json!([{"start_ms":a,"mean":51.,"break_before":false},
        {"start_ms":a+20*M,"mean":60.,"break_before":true}])
    );
    assert_eq!(v["sdnn"]["value"], 50.);
    assert_eq!(v["rmssd"]["value"], 40.);
    assert_eq!(v["rmssd"]["fallback"], true);
    assert_eq!(v["sdnn"]["source"], "Apple Watch");
    assert_eq!(v["oxygen_saturation"]["value"], 97.);
    assert_eq!(v["respiratory_rate"]["value"], 14.);
    assert!(v["skin_temperature"].is_null());
    for (key, sql) in [
        ("heart_rate", "UPDATE raw_hr_samples SET is_deleted=1"),
        (
            "sdnn",
            "UPDATE raw_hrv_samples SET is_deleted=1 WHERE method='sdnn'",
        ),
        (
            "rmssd",
            "UPDATE raw_hrv_samples SET is_deleted=1 WHERE method='rmssd'",
        ),
        (
            "oxygen_saturation",
            "UPDATE raw_vital_samples SET is_deleted=1 WHERE metric_type='oxygen_saturation'",
        ),
        (
            "respiratory_rate",
            "UPDATE raw_vital_samples SET is_deleted=1 WHERE metric_type='respiratory_rate'",
        ),
    ] {
        db.conn().execute_batch("SAVEPOINT sparse").unwrap();
        db.conn().execute_batch(sql).unwrap();
        let result = &main(&db)["report"]["vitals"];
        assert!(result["missing"][key].is_string());
        assert_eq!(result["readings"].as_object().unwrap().len(), 4);
        db.conn()
            .execute_batch("ROLLBACK TO sparse; RELEASE sparse")
            .unwrap();
    }
}
#[test]
fn temperature_uses_prior_same_device_or_record_specific_delta() {
    let mut db = db();
    for i in 0..=7 {
        let t = wake() - i * D;
        let mut wrist = vital(
            &format!("w{i}"),
            "skin_temperature",
            "nightly_value",
            t - 500 * M,
            if i == 0 { 36.5 } else { 36. },
        );
        wrist["end_at_ms"] = json!(t + M);
        put(
            &mut db,
            "ios",
            json!({"sleep_sessions":[night(&format!("n{i}"),t,480,"core")],"vital_samples":[wrist]}),
        );
        let r = &main(&db)["report"]["vitals"];
        if i < 7 {
            assert!(r["readings"]["skin_temperature"].is_null());
        } else {
            assert_eq!(r["readings"]["skin_temperature"]["value"], 0.5);
        }
    }
    let mut baseline = vital(
        "record:baseline",
        "skin_temperature",
        "nightly_value",
        wake() - 120 * M,
        34.,
    );
    baseline["end_at_ms"] = json!(wake());
    put(
        &mut db,
        "android",
        json!({"vital_samples":[baseline,vital("record:delta:0","skin_temperature","delta",wake()-M,0.5),
        vital("record:delta:1","skin_temperature","delta",wake()-2*M,-0.25)]}),
    );
    db.conn()
        .execute(
            "UPDATE raw_vital_samples SET is_deleted=1 WHERE ecosystem='ios'",
            [],
        )
        .unwrap();
    let r = &main(&db)["report"]["vitals"]["readings"]["skin_temperature"];
    assert_eq!(r["value"], 0.125);
    assert_eq!(r["kind"], "skin_change_from_baseline");
    db.conn().execute("UPDATE raw_vital_samples SET origin_record_id='unrelated:baseline' WHERE origin_record_id='record:baseline'",[]).unwrap();
    assert_eq!(
        main(&db)["report"]["vitals"]["readings"]["skin_temperature"]["kind"],
        "recorded_skin_change"
    );
}

#[test]
fn offset_only_correction_invalidates_report_but_replay_does_not() {
    let mut db = db();
    let mut s = night("fixture", wake(), 480, "deep");
    put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    let first = read(&db, 1);
    s["end_zone_offset_sec"] = json!(0);
    s["source_revision"] = json!(2);
    put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    let updated = read(&db, 1);
    assert!(updated.vault_revision > first.vault_revision);
    let night = updated.days[0].main_sleep.as_ref().unwrap();
    assert!(!night.start_offset_supplied && night.end_offset_supplied);
    put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    assert_eq!(read(&db, 1), updated);
}

#[test]
fn schedule_wraps_midnight_and_excludes_changed_zones() {
    let mut db = db();
    for (i, minutes) in [0, 5, -5, 10, -10, 15, -15, 120].into_iter().enumerate() {
        let mut s = night(
            &format!("onset{i}"),
            wake() - i as i64 * D,
            420 - minutes,
            "core",
        );
        s["start_zone_offset_sec"] = json!(0);
        s["end_zone_offset_sec"] = json!(if i == 7 { 3600 } else { 0 });
        put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    }
    assert!(read(&db, 6)
        .schedule
        .unwrap()
        .onset_variation_minutes
        .is_none());
    let schedule = read(&db, 8).schedule.unwrap();
    assert_eq!(schedule.count, 7);
    assert_eq!(schedule.onset_variation_minutes, Some(10.));
    assert_eq!(schedule.wake_variation_minutes, Some(0.));
}

#[test]
fn coverage_boundary_real_gaps_and_contiguous_awakenings() {
    let mut db = db();
    let a = wake() - 500 * M;
    let mut s = night("coverage", wake(), 500, "");
    s["asleep_duration_ms"] = json!(430 * M);
    s["stages"] = json!([
        segment(a, a + 100 * M, "deep"),
        segment(a + 100 * M, a + 108 * M, "awake"),
        segment(a + 108 * M, a + 120 * M, "awake"),
        segment(a + 170 * M, wake(), "core")
    ]);
    put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    let r = &main(&db)["report"];
    assert_eq!(r["totals_ms"]["unknown"], 50 * M);
    assert_eq!(
        r["awakenings"],
        json!([segment(a + 100 * M, a + 120 * M, "awake")])
    );
    assert!(r["continuity_percent"].is_number());
    assert_eq!(r["partial"], false);
    s["stages"][3]["start_ms"] = json!(a + 171 * M);
    s["source_revision"] = json!(2);
    put(&mut db, "ios", json!({"sleep_sessions":[s]}));
    let r = &main(&db)["report"];
    assert!(r["continuity_percent"].is_null());
    assert_eq!(r["partial"], false);
}

#[test]
fn baseline_counts_only_observed_detailed_stages_and_compares_source_identity() {
    let mut db = db();
    let mut rows = vec![night("selected", wake(), 480, "rem")];
    for i in 1..=8 {
        if i == 4 {
            continue;
        }
        let mut s = night(
            &format!("prev{i}"),
            wake() - i * D,
            400,
            if i == 8 { "unspecified" } else { "rem" },
        );
        s["device_id"] = json!("other");
        rows.push(s);
    }
    put(&mut db, "ios", json!({"sleep_sessions":rows}));
    let report = &main(&db)["report"];
    assert_eq!(report["different_source_majority"], true);
    assert_eq!(report["comparisons"]["asleep_ms"]["mean"], 400. * M as f64);
    assert_eq!(report["comparisons"]["rem_ms"]["count"], 6);
    assert!(report["comparisons"]["rem_ms"]["mean"].is_null());
    assert_eq!(report["comparisons"]["deep_ms"]["count"], 0);
}
