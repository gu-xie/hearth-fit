use hearth_dedupe::{
    parse_rfc3339_to_ms, DedupeEngine, DeviceKind, Ecosystem, HearthFitSessionMeta, IngestOutcome,
    LoggedSet, MemoryStore, RecordKey, SourceAttribution, SourceWorkoutRecord, TimestampMs,
    TriageKind, TriageReason, TriageStatus, WorkoutMetrics, WorkoutSubtype,
};

fn ts(rfc3339: &str) -> TimestampMs {
    parse_rfc3339_to_ms(rfc3339).expect("valid synthetic RFC3339 timestamp")
}

fn watch_alpha_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::AppleHealth,
        Some("Watch Workouts".to_string()),
        Some("watch-alpha".to_string()),
        DeviceKind::WatchOrWearable,
    )
}

fn phone_ios_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::AppleHealth,
        Some("Phone Fitness".to_string()),
        Some("phone-ios".to_string()),
        DeviceKind::Phone,
    )
}

fn phone_android_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::HealthConnect,
        Some("Android Fitness".to_string()),
        Some("phone-android".to_string()),
        DeviceKind::Phone,
    )
}

fn wearable_beta_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::HealthConnect,
        Some("Tracker Companion".to_string()),
        Some("wearable-beta".to_string()),
        DeviceKind::WatchOrWearable,
    )
}

fn bike_studio_attr(ecosystem: Ecosystem) -> SourceAttribution {
    SourceAttribution::new(
        ecosystem,
        Some("Studio Bike".to_string()),
        Some("bike-studio".to_string()),
        DeviceKind::ConnectedEquipment,
    )
}

fn app_local_attr() -> SourceAttribution {
    SourceAttribution::new(
        Ecosystem::HearthFit,
        Some("Hearth Fit".to_string()),
        Some("app-local".to_string()),
        DeviceKind::Phone,
    )
}

fn build_record(
    origin_id: &str,
    subtype: WorkoutSubtype,
    start: &str,
    end: &str,
    attribution: SourceAttribution,
) -> SourceWorkoutRecord {
    SourceWorkoutRecord {
        key: RecordKey::new(attribution.ecosystem, origin_id),
        revision: 1,
        title: None,
        subtype,
        start_ms: ts(start),
        end_ms: ts(end),
        tz_offset_minutes: Some(0),
        attribution,
        metrics: WorkoutMetrics::default(),
        hearth_fit: None,
        healthkit_uuid: None,
        contains_new_user_edit: false,
    }
}

fn build_local_session(
    origin_id: &str,
    subtype: WorkoutSubtype,
    start: &str,
    end: &str,
    is_core_only: bool,
) -> SourceWorkoutRecord {
    let mut rec = build_record(origin_id, subtype, start, end, app_local_attr());
    rec.hearth_fit = Some(HearthFitSessionMeta {
        session_id: format!("session-{origin_id}"),
        completed_sets: vec![LoggedSet {
            set_id: format!("set-{origin_id}-1"),
            exercise: if is_core_only {
                "Plank Hold".to_string()
            } else {
                "Back Squat".to_string()
            },
            reps: 10,
            weight_kg: if is_core_only { None } else { Some(80.0) },
        }],
        is_core_only,
    });
    rec
}

fn new_engine() -> DedupeEngine<MemoryStore> {
    DedupeEngine::new(MemoryStore::new()).expect("memory engine initializes")
}

fn assert_single_merged_workout(engine: &DedupeEngine<MemoryStore>, expected_keys: &[RecordKey]) {
    assert!(
        engine.unresolved_triage_items().is_empty(),
        "expected no unresolved triage items, found: {:?}",
        engine.unresolved_triage_items()
    );
    let canonical = engine.canonical_workouts();
    assert_eq!(
        canonical.len(),
        1,
        "expected 1 canonical workout, got {}",
        canonical.len()
    );
    let workout = &canonical[0];
    assert!(!workout.possible_duplicate);
    assert_eq!(workout.source_keys.len(), expected_keys.len());
    for key in expected_keys {
        assert!(
            workout.source_keys.contains(key),
            "canonical workout missing expected key {key:?}"
        );
    }
}

#[test]
fn criterion_06_iphone_and_watch_apple_health_runs_merge() {
    let mut engine = new_engine();
    let phone = build_record(
        "ah-phone-run-1",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:00:00Z",
        "2026-06-15T11:00:00Z",
        phone_ios_attr(),
    );
    let watch = build_record(
        "ah-watch-run-1",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:03:00Z",
        "2026-06-15T11:03:00Z",
        watch_alpha_attr(),
    );

    assert_eq!(
        engine.upsert_record(phone.clone()).unwrap(),
        IngestOutcome::Inserted
    );
    assert_eq!(
        engine.upsert_record(watch.clone()).unwrap(),
        IngestOutcome::Inserted
    );

    assert_single_merged_workout(&engine, &[phone.key, watch.key]);
}

#[test]
fn criterion_07_iphone_and_android_phone_walks_merge() {
    let mut engine = new_engine();
    let ios = build_record(
        "ah-phone-walk-1",
        WorkoutSubtype::Walking,
        "2026-06-15T10:00:00Z",
        "2026-06-15T11:00:00Z",
        phone_ios_attr(),
    );
    let android = build_record(
        "hc-phone-walk-1",
        WorkoutSubtype::Walking,
        "2026-06-15T10:05:00Z",
        "2026-06-15T11:02:00Z",
        phone_android_attr(),
    );

    engine.upsert_record(ios.clone()).unwrap();
    engine.upsert_record(android.clone()).unwrap();

    assert_single_merged_workout(&engine, &[ios.key, android.key]);
}

#[test]
fn criterion_08_iphone_and_indoor_cycling_equipment_merge() {
    let mut engine = new_engine();
    let ios = build_record(
        "ah-phone-spin-1",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:45:00Z",
        phone_ios_attr(),
    );
    let bike = build_record(
        "ah-bike-spin-1",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-15T10:02:00Z",
        "2026-06-15T10:46:00Z",
        bike_studio_attr(Ecosystem::AppleHealth),
    );

    engine.upsert_record(ios.clone()).unwrap();
    engine.upsert_record(bike.clone()).unwrap();

    assert_single_merged_workout(&engine, &[ios.key, bike.key]);
}

#[test]
fn criterion_09_watch_and_health_connect_strength_merge_for_phone_and_wearable() {
    // Run 1: Watch + Android phone on Health Connect
    {
        let mut engine = new_engine();
        let watch = build_record(
            "ah-watch-strength-1",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        );
        let android = build_record(
            "hc-phone-strength-1",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:04:00Z",
            "2026-06-15T11:04:00Z",
            phone_android_attr(),
        );

        engine.upsert_record(watch.clone()).unwrap();
        engine.upsert_record(android.clone()).unwrap();

        assert_single_merged_workout(&engine, &[watch.key, android.key]);
    }

    // Run 2: Watch + wearable tracker on Health Connect
    {
        let mut engine = new_engine();
        let watch = build_record(
            "ah-watch-strength-2",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        );
        let wearable = build_record(
            "hc-wearable-strength-2",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:04:00Z",
            "2026-06-15T11:04:00Z",
            wearable_beta_attr(),
        );

        engine.upsert_record(watch.clone()).unwrap();
        engine.upsert_record(wearable.clone()).unwrap();

        assert_single_merged_workout(&engine, &[watch.key, wearable.key]);
    }
}

#[test]
fn criterion_10_watch_outdoor_cycling_and_indoor_stationary_cycling_merge() {
    let mut engine = new_engine();
    let watch = build_record(
        "ah-watch-cycle-1",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:45:00Z",
        watch_alpha_attr(),
    );
    let bike = build_record(
        "ah-bike-cycle-1",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-15T10:01:00Z",
        "2026-06-15T10:45:00Z",
        bike_studio_attr(Ecosystem::AppleHealth),
    );

    engine.upsert_record(watch.clone()).unwrap();
    engine.upsert_record(bike.clone()).unwrap();

    assert_single_merged_workout(&engine, &[watch.key, bike.key]);
}

#[test]
fn criterion_11_health_connect_and_connected_equipment_stationary_cycling_merge() {
    // Run 1: Android phone on Health Connect + connected equipment
    {
        let mut engine = new_engine();
        let android = build_record(
            "hc-phone-bike-1",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:45:00Z",
            phone_android_attr(),
        );
        let bike = build_record(
            "hc-equip-bike-1",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:03:00Z",
            "2026-06-15T10:47:00Z",
            bike_studio_attr(Ecosystem::HealthConnect),
        );

        engine.upsert_record(android.clone()).unwrap();
        engine.upsert_record(bike.clone()).unwrap();

        assert_single_merged_workout(&engine, &[android.key, bike.key]);
    }

    // Run 2: Wearable tracker on Health Connect + connected equipment
    {
        let mut engine = new_engine();
        let wearable = build_record(
            "hc-wearable-bike-2",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:45:00Z",
            wearable_beta_attr(),
        );
        let bike = build_record(
            "hc-equip-bike-2",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:03:00Z",
            "2026-06-15T10:47:00Z",
            bike_studio_attr(Ecosystem::HealthConnect),
        );

        engine.upsert_record(wearable.clone()).unwrap();
        engine.upsert_record(bike.clone()).unwrap();

        assert_single_merged_workout(&engine, &[wearable.key, bike.key]);
    }
}

#[test]
fn criterion_12_four_source_strength_and_four_source_cycling_cliques_merge() {
    // Case A: 4-source strength (Watch + iPhone + Android + local Hearth Fit)
    {
        let mut engine = new_engine();
        let watch = build_record(
            "ah-watch-str-4",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        );
        let ios = build_record(
            "ah-phone-str-4",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:01:00Z",
            "2026-06-15T11:02:00Z",
            phone_ios_attr(),
        );
        let android = build_record(
            "hc-phone-str-4",
            WorkoutSubtype::FunctionalStrength,
            "2026-06-15T10:03:00Z",
            "2026-06-15T11:04:00Z",
            phone_android_attr(),
        );
        let local = build_local_session(
            "hf-local-str-4",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:05:00Z",
            "2026-06-15T11:05:00Z",
            false,
        );

        for rec in [&watch, &ios, &android, &local] {
            engine.upsert_record(rec.clone()).unwrap();
        }

        assert_single_merged_workout(&engine, &[watch.key, ios.key, android.key, local.key]);
    }

    // Case B: 4-source cycling (connected bike + Watch + iPhone + Android)
    {
        let mut engine = new_engine();
        let bike = build_record(
            "hc-bike-cyc-4",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            bike_studio_attr(Ecosystem::HealthConnect),
        );
        let watch = build_record(
            "ah-watch-cyc-4",
            WorkoutSubtype::CyclingOutdoor,
            "2026-06-15T10:01:00Z",
            "2026-06-15T11:02:00Z",
            watch_alpha_attr(),
        );
        let ios = build_record(
            "ah-phone-cyc-4",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:03:00Z",
            "2026-06-15T11:04:00Z",
            phone_ios_attr(),
        );
        let android = build_record(
            "hc-phone-cyc-4",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:05:00Z",
            "2026-06-15T11:05:00Z",
            phone_android_attr(),
        );

        for rec in [&bike, &watch, &ios, &android] {
            engine.upsert_record(rec.clone()).unwrap();
        }

        assert_single_merged_workout(&engine, &[bike.key, watch.key, ios.key, android.key]);
    }
}

#[test]
fn criterion_12_five_sources_peloton_both_stores_watch_iphone_pixel_and_larger_n() {
    let peloton_attr = |ecosystem: Ecosystem| {
        SourceAttribution::new(
            ecosystem,
            Some("Peloton".to_string()),
            Some("peloton-bike-1".to_string()),
            DeviceKind::ConnectedEquipment,
        )
    };
    let pixel_attr = || {
        SourceAttribution::new(
            Ecosystem::HealthConnect,
            Some("Pixel Fitness".to_string()),
            Some("pixel-phone".to_string()),
            DeviceKind::Phone,
        )
    };

    // Case A: 5 sources (Peloton via Apple Health + Peloton via Health Connect + Watch + iPhone + Pixel)
    // within the 15-minute window -> 1 canonical workout containing all 5 sources.
    {
        let mut engine = new_engine();
        let peloton_ah = build_record(
            "ah-peloton-ride-5",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:45:00Z",
            peloton_attr(Ecosystem::AppleHealth),
        );
        let peloton_hc = build_record(
            "hc-peloton-ride-5",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:00:30Z",
            "2026-06-15T10:45:30Z",
            peloton_attr(Ecosystem::HealthConnect),
        );
        let watch = build_record(
            "ah-watch-ride-5",
            WorkoutSubtype::CyclingOutdoor,
            "2026-06-15T10:02:00Z",
            "2026-06-15T10:47:00Z",
            watch_alpha_attr(),
        );
        let iphone = build_record(
            "ah-iphone-ride-5",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:04:00Z",
            "2026-06-15T10:48:00Z",
            phone_ios_attr(),
        );
        let pixel = build_record(
            "hc-pixel-ride-5",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-15T10:06:00Z",
            "2026-06-15T10:50:00Z",
            pixel_attr(),
        );

        for rec in [&peloton_ah, &peloton_hc, &watch, &iphone, &pixel] {
            engine.upsert_record(rec.clone()).unwrap();
        }

        assert_single_merged_workout(
            &engine,
            &[
                peloton_ah.key,
                peloton_hc.key,
                watch.key,
                iphone.key,
                pixel.key,
            ],
        );
    }

    // Case B: Larger N (7 distinct sources) all pairwise matching -> 1 canonical workout with all 7 sources.
    {
        let mut engine = new_engine();
        let records = [
            build_record(
                "n7-peloton-ah",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-16T10:00:00Z",
                "2026-06-16T11:00:00Z",
                peloton_attr(Ecosystem::AppleHealth),
            ),
            build_record(
                "n7-peloton-hc",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-16T10:01:00Z",
                "2026-06-16T11:01:00Z",
                peloton_attr(Ecosystem::HealthConnect),
            ),
            build_record(
                "n7-watch-ah",
                WorkoutSubtype::CyclingOutdoor,
                "2026-06-16T10:02:00Z",
                "2026-06-16T11:02:00Z",
                watch_alpha_attr(),
            ),
            build_record(
                "n7-iphone-ah",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-16T10:03:00Z",
                "2026-06-16T11:03:00Z",
                phone_ios_attr(),
            ),
            build_record(
                "n7-pixel-hc",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-16T10:04:00Z",
                "2026-06-16T11:04:00Z",
                pixel_attr(),
            ),
            build_record(
                "n7-wearable-hc",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-16T10:05:00Z",
                "2026-06-16T11:05:00Z",
                wearable_beta_attr(),
            ),
            build_record(
                "n7-local-hf",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-16T10:06:00Z",
                "2026-06-16T11:06:00Z",
                app_local_attr(),
            ),
        ];

        for rec in &records {
            engine.upsert_record(rec.clone()).unwrap();
        }

        let expected_keys: Vec<RecordKey> = records.iter().map(|r| r.key.clone()).collect();
        assert_single_merged_workout(&engine, &expected_keys);
    }

    // Case C: 6-source group with 1 failing pair (r1 at 10:00-11:00 vs r6 at 10:16-11:16 -> 16m > 15m;
    // all other 14 pairs auto-match) -> 0 auto-merges, 6 separate workouts + 1 FailedClique triage item.
    {
        let mut engine = new_engine();
        let records = [
            build_record(
                "n6-fail-1",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-17T10:00:00Z",
                "2026-06-17T11:00:00Z",
                peloton_attr(Ecosystem::AppleHealth),
            ),
            build_record(
                "n6-fail-2",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-17T10:04:00Z",
                "2026-06-17T11:04:00Z",
                peloton_attr(Ecosystem::HealthConnect),
            ),
            build_record(
                "n6-fail-3",
                WorkoutSubtype::CyclingOutdoor,
                "2026-06-17T10:06:00Z",
                "2026-06-17T11:06:00Z",
                watch_alpha_attr(),
            ),
            build_record(
                "n6-fail-4",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-17T10:08:00Z",
                "2026-06-17T11:08:00Z",
                phone_ios_attr(),
            ),
            build_record(
                "n6-fail-5",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-17T10:12:00Z",
                "2026-06-17T11:12:00Z",
                pixel_attr(),
            ),
            build_record(
                "n6-fail-6",
                WorkoutSubtype::CyclingIndoor,
                "2026-06-17T10:16:00Z",
                "2026-06-17T11:16:00Z",
                wearable_beta_attr(),
            ),
        ];

        for rec in &records {
            engine.upsert_record(rec.clone()).unwrap();
        }

        let canonical = engine.canonical_workouts();
        assert_eq!(
            canonical.len(),
            6,
            "6-source group with 1 failing pair must not partially auto-merge"
        );
        assert!(canonical
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));

        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::FailedClique);
        assert_eq!(triage[0].status, TriageStatus::Unresolved);
        assert!(triage[0].reasons.contains(&TriageReason::FailedClique));
        assert!(triage[0].reasons.contains(&TriageReason::StartDiffExceeded));
        assert!(triage[0].reasons.contains(&TriageReason::EndDiffExceeded));
        assert_eq!(triage[0].record_keys.len(), 6);
        for rec in &records {
            assert!(
                triage[0].record_keys.contains(&rec.key),
                "FailedClique triage item missing key {:?}",
                rec.key
            );
        }
    }
}

#[test]
fn criterion_13_same_connected_bike_across_stores_merges_and_replays_idempotently() {
    let mut engine = new_engine();
    let ah_bike = build_record(
        "ah-studio-ride-001",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:45:00Z",
        bike_studio_attr(Ecosystem::AppleHealth),
    );
    let hc_bike = build_record(
        "hc-studio-ride-999",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-15T10:00:00Z",
        "2026-06-15T10:45:00Z",
        bike_studio_attr(Ecosystem::HealthConnect),
    );

    assert_eq!(
        engine.upsert_record(ah_bike.clone()).unwrap(),
        IngestOutcome::Inserted
    );
    assert_eq!(
        engine.upsert_record(hc_bike.clone()).unwrap(),
        IngestOutcome::Inserted
    );
    assert_single_merged_workout(&engine, &[ah_bike.key.clone(), hc_bike.key.clone()]);

    for _ in 0..3 {
        assert_eq!(
            engine.upsert_record(ah_bike.clone()).unwrap(),
            IngestOutcome::IgnoredIdempotent
        );
        assert_eq!(
            engine.upsert_record(hc_bike.clone()).unwrap(),
            IngestOutcome::IgnoredIdempotent
        );
        assert_single_merged_workout(&engine, &[ah_bike.key.clone(), hc_bike.key.clone()]);
    }
}

#[test]
fn criterion_14_exact_fifteen_minute_window_boundaries() {
    // 14a: 10:00-12:00 and 10:15-12:15 (exact 15:00 start & end diff) -> auto-merge
    {
        let mut engine = new_engine();
        let a = build_record(
            "run-a-14a",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T12:00:00Z",
            watch_alpha_attr(),
        );
        let b = build_record(
            "run-b-14a",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:15:00Z",
            "2026-06-15T12:15:00Z",
            phone_ios_attr(),
        );
        engine.upsert_record(a.clone()).unwrap();
        engine.upsert_record(b.clone()).unwrap();
        assert_single_merged_workout(&engine, &[a.key, b.key]);
    }

    // 14b: 10:00-12:00 and 10:15:01-12:15:01 -> stay separate + 1 triage item (StartDiffExceeded, EndDiffExceeded)
    {
        let mut engine = new_engine();
        let a = build_record(
            "run-a-14b",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T12:00:00Z",
            watch_alpha_attr(),
        );
        let b = build_record(
            "run-b-14b",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:15:01Z",
            "2026-06-15T12:15:01Z",
            phone_ios_attr(),
        );
        engine.upsert_record(a).unwrap();
        engine.upsert_record(b).unwrap();

        assert_eq!(engine.canonical_workouts().len(), 2);
        assert!(engine
            .canonical_workouts()
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));
        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::PairReview);
        assert_eq!(triage[0].status, TriageStatus::Unresolved);
        assert!(triage[0].reasons.contains(&TriageReason::StartDiffExceeded));
        assert!(triage[0].reasons.contains(&TriageReason::EndDiffExceeded));
    }

    // 14c: 10:00-12:00 and 10:00-11:45 (exact 15:00 end diff) -> auto-merge
    {
        let mut engine = new_engine();
        let a = build_record(
            "run-a-14c",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T12:00:00Z",
            watch_alpha_attr(),
        );
        let b = build_record(
            "run-b-14c",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:45:00Z",
            phone_ios_attr(),
        );
        engine.upsert_record(a.clone()).unwrap();
        engine.upsert_record(b.clone()).unwrap();
        assert_single_merged_workout(&engine, &[a.key, b.key]);
    }

    // 14d: 10:00-12:00 and 10:00-11:44:59 (15:01 end diff) -> stay separate + triage EndDiffExceeded
    {
        let mut engine = new_engine();
        let a = build_record(
            "run-a-14d",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T12:00:00Z",
            watch_alpha_attr(),
        );
        let b = build_record(
            "run-b-14d",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:44:59Z",
            phone_ios_attr(),
        );
        engine.upsert_record(a).unwrap();
        engine.upsert_record(b).unwrap();

        assert_eq!(engine.canonical_workouts().len(), 2);
        assert!(engine
            .canonical_workouts()
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));
        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::PairReview);
        assert!(triage[0].reasons.contains(&TriageReason::EndDiffExceeded));
        assert!(!triage[0].reasons.contains(&TriageReason::StartDiffExceeded));
    }
}

#[test]
fn criterion_15_near_misses_stay_separate_with_no_triage() {
    fn assert_two_clean_separate(a: SourceWorkoutRecord, b: SourceWorkoutRecord, label: &str) {
        let mut engine = new_engine();
        engine.upsert_record(a).unwrap();
        engine.upsert_record(b).unwrap();

        assert_eq!(
            engine.canonical_workouts().len(),
            2,
            "{label}: expected 2 separate canonical workouts"
        );
        assert!(
            engine
                .canonical_workouts()
                .iter()
                .all(|w| !w.possible_duplicate && w.source_keys.len() == 1),
            "{label}: expected possible_duplicate == false and singleton groups"
        );
        assert!(
            engine.unresolved_triage_items().is_empty(),
            "{label}: expected 0 triage items, found {:?}",
            engine.unresolved_triage_items()
        );
    }

    // 15a: Back-to-back runs 10:00-10:10 and 10:10-10:20
    assert_two_clean_separate(
        build_record(
            "15a-run-1",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:10:00Z",
            watch_alpha_attr(),
        ),
        build_record(
            "15a-run-2",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:10:00Z",
            "2026-06-15T10:20:00Z",
            phone_ios_attr(),
        ),
        "15a back-to-back runs",
    );

    // 15b: Low overlap runs 10:00-10:20 and 10:14-10:34 (6 min = 30% overlap)
    assert_two_clean_separate(
        build_record(
            "15b-run-1",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:20:00Z",
            watch_alpha_attr(),
        ),
        build_record(
            "15b-run-2",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:14:00Z",
            "2026-06-15T10:34:00Z",
            phone_ios_attr(),
        ),
        "15b low overlap runs",
    );

    // 15c: Incompatible types cycling + traditional strength both 10:00-11:00
    assert_two_clean_separate(
        build_record(
            "15c-cycle",
            WorkoutSubtype::CyclingOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        ),
        build_record(
            "15c-strength",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            phone_android_attr(),
        ),
        "15c incompatible types",
    );

    // 15d: Same type, different times: runs 08:00-09:00 and 18:00-19:00
    assert_two_clean_separate(
        build_record(
            "15d-morning",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T08:00:00Z",
            "2026-06-15T09:00:00Z",
            watch_alpha_attr(),
        ),
        build_record(
            "15d-evening",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T18:00:00Z",
            "2026-06-15T19:00:00Z",
            phone_ios_attr(),
        ),
        "15d same type different times",
    );

    // 15e: Two Other workouts both 10:00-11:00
    assert_two_clean_separate(
        build_record(
            "15e-other-1",
            WorkoutSubtype::Other,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        ),
        build_record(
            "15e-other-2",
            WorkoutSubtype::Other,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            phone_android_attr(),
        ),
        "15e two Other workouts",
    );

    // 15f: Identical local clock times 10:00-11:00 in time zones 3 hours apart (-04:00 vs -07:00)
    let mut east = build_record(
        "15f-tz-east",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:00:00-04:00",
        "2026-06-15T11:00:00-04:00",
        watch_alpha_attr(),
    );
    east.tz_offset_minutes = Some(-240);
    let mut west = build_record(
        "15f-tz-west",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:00:00-07:00",
        "2026-06-15T11:00:00-07:00",
        phone_android_attr(),
    );
    west.tz_offset_minutes = Some(-420);
    assert_eq!(west.start_ms - east.start_ms, 3 * 3600 * 1_000);
    assert_two_clean_separate(east, west, "15f timezone offset 3h apart");
}

#[test]
fn criterion_16_overlapping_review_cases_flagged_for_triage() {
    // 16a: Run 10:00-10:52 + walk 10:38-10:52 (cooldown overlap)
    {
        let mut engine = new_engine();
        let run = build_record(
            "16a-run",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:52:00Z",
            watch_alpha_attr(),
        );
        let walk = build_record(
            "16a-walk",
            WorkoutSubtype::Walking,
            "2026-06-15T10:38:00Z",
            "2026-06-15T10:52:00Z",
            phone_ios_attr(),
        );
        engine.upsert_record(run).unwrap();
        engine.upsert_record(walk).unwrap();

        assert_eq!(engine.canonical_workouts().len(), 2);
        assert!(engine
            .canonical_workouts()
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));
        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::PairReview);
        assert!(triage[0].reasons.contains(&TriageReason::SubtypeReviewOnly));
        assert!(triage[0]
            .reasons
            .contains(&TriageReason::OverlapBelowAutoThreshold));
        assert!(triage[0]
            .reasons
            .contains(&TriageReason::DurationRatioBelowThreshold));
    }

    // 16b: Run 10:00-10:52 containing shorter run 10:05-10:25
    {
        let mut engine = new_engine();
        let long_run = build_record(
            "16b-run-long",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:52:00Z",
            watch_alpha_attr(),
        );
        let short_run = build_record(
            "16b-run-short",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:05:00Z",
            "2026-06-15T10:25:00Z",
            phone_ios_attr(),
        );
        engine.upsert_record(long_run).unwrap();
        engine.upsert_record(short_run).unwrap();

        assert_eq!(engine.canonical_workouts().len(), 2);
        assert!(engine
            .canonical_workouts()
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));
        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::PairReview);
        assert!(triage[0]
            .reasons
            .contains(&TriageReason::OverlapBelowAutoThreshold));
        assert!(triage[0]
            .reasons
            .contains(&TriageReason::DurationRatioBelowThreshold));
        assert!(triage[0].reasons.contains(&TriageReason::EndDiffExceeded));
    }

    // 16c: Two different run IDs from the same watch in Apple Health, both 10:00-11:00
    {
        let mut engine = new_engine();
        let run1 = build_record(
            "16c-watch-run-1",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        );
        let run2 = build_record(
            "16c-watch-run-2",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-15T10:00:00Z",
            "2026-06-15T11:00:00Z",
            watch_alpha_attr(),
        );
        engine.upsert_record(run1).unwrap();
        engine.upsert_record(run2).unwrap();

        assert_eq!(engine.canonical_workouts().len(), 2);
        assert!(engine
            .canonical_workouts()
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));
        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::PairReview);
        assert_eq!(triage[0].reasons, vec![TriageReason::SameSource]);
    }
}

#[test]
fn criterion_17_chaining_three_sources_rejected_without_partial_merge() {
    let mut engine = new_engine();
    let run_a = build_record(
        "17-chain-a",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:00:00Z",
        "2026-06-15T11:00:00Z",
        watch_alpha_attr(),
    );
    let run_b = build_record(
        "17-chain-b",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:12:00Z",
        "2026-06-15T11:12:00Z",
        phone_ios_attr(),
    );
    let run_c = build_record(
        "17-chain-c",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T10:24:00Z",
        "2026-06-15T11:24:00Z",
        phone_android_attr(),
    );

    engine.upsert_record(run_a.clone()).unwrap();
    engine.upsert_record(run_b.clone()).unwrap();
    engine.upsert_record(run_c.clone()).unwrap();

    // No partial auto-merge: all 3 remain separate with possible_duplicate == true
    let canonical = engine.canonical_workouts();
    assert_eq!(canonical.len(), 3);
    assert!(canonical
        .iter()
        .all(|w| w.possible_duplicate && w.source_keys.len() == 1));

    let triage = engine.unresolved_triage_items();
    assert_eq!(triage.len(), 1);
    assert_eq!(triage[0].kind, TriageKind::FailedClique);
    assert_eq!(triage[0].status, TriageStatus::Unresolved);
    assert!(triage[0].reasons.contains(&TriageReason::FailedClique));
    assert_eq!(triage[0].record_keys.len(), 3);
    assert!(triage[0].record_keys.contains(&run_a.key));
    assert!(triage[0].record_keys.contains(&run_b.key));
    assert!(triage[0].record_keys.contains(&run_c.key));
}

#[test]
fn core_training_auto_match_triage_and_legacy_link_preservation() {
    // Case 1: Local Hearth Fit with is_core_only == true auto-matches imported CoreTraining
    {
        let mut engine = new_engine();
        let local_core = build_local_session(
            "hf-core-1",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:30:00Z",
            true,
        );
        let imported_core = build_record(
            "ah-core-1",
            WorkoutSubtype::CoreTraining,
            "2026-06-15T10:01:00Z",
            "2026-06-15T10:31:00Z",
            watch_alpha_attr(),
        );

        engine.upsert_record(local_core.clone()).unwrap();
        engine.upsert_record(imported_core.clone()).unwrap();

        assert_single_merged_workout(&engine, &[local_core.key, imported_core.key]);
    }

    // Case 2: Imported CoreTraining + TraditionalStrength goes to triage (SubtypeReviewOnly)
    {
        let mut engine = new_engine();
        let imported_core = build_record(
            "ah-core-2",
            WorkoutSubtype::CoreTraining,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:45:00Z",
            watch_alpha_attr(),
        );
        let imported_strength = build_record(
            "hc-strength-2",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:02:00Z",
            "2026-06-15T10:46:00Z",
            wearable_beta_attr(),
        );

        engine.upsert_record(imported_core).unwrap();
        engine.upsert_record(imported_strength).unwrap();

        assert_eq!(engine.canonical_workouts().len(), 2);
        assert!(engine
            .canonical_workouts()
            .iter()
            .all(|w| w.possible_duplicate && w.source_keys.len() == 1));
        let triage = engine.unresolved_triage_items();
        assert_eq!(triage.len(), 1);
        assert_eq!(triage[0].kind, TriageKind::PairReview);
        assert!(triage[0].reasons.contains(&TriageReason::SubtypeReviewOnly));
    }

    // Case 3: Preserved legacy link via import_legacy_link stays intact even when CoreTraining + TraditionalStrength would otherwise triage
    {
        let mut engine = new_engine();
        let local_strength = build_local_session(
            "hf-legacy-1",
            WorkoutSubtype::TraditionalStrength,
            "2026-06-15T10:00:00Z",
            "2026-06-15T10:45:00Z",
            false,
        );
        let imported_core = build_record(
            "ah-legacy-core-1",
            WorkoutSubtype::CoreTraining,
            "2026-06-15T10:01:00Z",
            "2026-06-15T10:44:00Z",
            watch_alpha_attr(),
        );

        engine.upsert_record(local_strength.clone()).unwrap();
        engine.upsert_record(imported_core.clone()).unwrap();
        assert_eq!(engine.canonical_workouts().len(), 2);

        let canonical_id = engine
            .import_legacy_link(local_strength.key.clone(), imported_core.key.clone())
            .expect("legacy link import succeeds");

        assert_eq!(engine.canonical_workouts().len(), 1);
        assert_eq!(engine.canonical_workouts()[0].id, canonical_id);
        assert!(engine.canonical_workouts()[0].is_manual_group);
        assert_eq!(engine.canonical_workouts()[0].source_keys.len(), 2);
        assert!(engine.unresolved_triage_items().is_empty());

        // Replaying uploads keeps the legacy link intact with the same canonical ID
        assert_eq!(
            engine.upsert_record(local_strength).unwrap(),
            IngestOutcome::IgnoredIdempotent
        );
        assert_eq!(
            engine.upsert_record(imported_core).unwrap(),
            IngestOutcome::IgnoredIdempotent
        );
        assert_eq!(engine.canonical_workouts().len(), 1);
        assert_eq!(engine.canonical_workouts()[0].id, canonical_id);
        assert!(engine.unresolved_triage_items().is_empty());
    }
}
