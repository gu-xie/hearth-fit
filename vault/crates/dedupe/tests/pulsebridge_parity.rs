#[cfg(feature = "sqlite")]
use hearth_dedupe::SqliteStore;
use hearth_dedupe::{
    allocate_integer_largest_remainder, effective_subtype, evaluate_pair,
    normalize_apple_health_subtype, normalize_health_connect_subtype, parse_rfc3339_to_ms,
    reconcile_passive_intervals, subtype_compatibility, DedupeEngine, DedupeError, DeleteOutcome,
    DeviceKind, DevicePriorityPolicy, Ecosystem, HearthFitSessionMeta, IngestOutcome,
    LateDataPatch, MemoryStore, OrphanedReviewStatus, PairVerdict, PassiveIntervalSample,
    PassiveMetricKind, PassiveSampleValue, RecordKey, SourceAttribution, SourceWorkoutRecord,
    SubtypeCompatibility, SyncBatch, TriageAction, TriageReason, TriageStatus, WorkoutMetrics,
    WorkoutReview, WorkoutSubtype, INSTANTANEOUS_HR_WINDOW_MS,
};
use std::collections::BTreeSet;

fn ts(rfc3339: &str) -> i64 {
    parse_rfc3339_to_ms(rfc3339).expect("valid synthetic RFC3339 timestamp")
}

fn attr(
    ecosystem: Ecosystem,
    app: Option<&str>,
    device_id: Option<&str>,
    device_kind: DeviceKind,
) -> SourceAttribution {
    SourceAttribution::new(
        ecosystem,
        app.map(str::to_string),
        device_id.map(str::to_string),
        device_kind,
    )
}

fn make_record(
    ecosystem: Ecosystem,
    id: &str,
    subtype: WorkoutSubtype,
    start_rfc: &str,
    end_rfc: &str,
    attribution: SourceAttribution,
    metrics: WorkoutMetrics,
) -> SourceWorkoutRecord {
    SourceWorkoutRecord {
        key: RecordKey::new(ecosystem, id),
        revision: 1,
        title: Some(format!("Parity {id}")),
        subtype,
        start_ms: ts(start_rfc),
        end_ms: ts(end_rfc),
        tz_offset_minutes: Some(0),
        attribution,
        metrics,
        hearth_fit: None,
        healthkit_uuid: None,
        contains_new_user_edit: false,
    }
}

fn assert_approx(actual: f64, expected: f64) {
    assert!(
        (actual - expected).abs() < 1e-6,
        "expected {expected}, got {actual}"
    );
}

// ============================================================================
// Legacy Test 1: mapping.rs — preserves Hearth Fit strength subtypes
// ============================================================================

#[test]
fn legacy_01_preserves_hearth_fit_strength_subtypes_and_all_canonical_mappings() {
    // Apple Health normalization preserves all 3 distinct strength subtypes
    assert_eq!(
        normalize_apple_health_subtype("HKWorkoutActivityTypeTraditionalStrengthTraining"),
        WorkoutSubtype::TraditionalStrength
    );
    assert_eq!(
        normalize_apple_health_subtype("traditional_strength_training"),
        WorkoutSubtype::TraditionalStrength
    );
    assert_eq!(
        normalize_apple_health_subtype("HKWorkoutActivityTypeFunctionalStrengthTraining"),
        WorkoutSubtype::FunctionalStrength
    );
    assert_eq!(
        normalize_apple_health_subtype("functional_strength_training"),
        WorkoutSubtype::FunctionalStrength
    );
    assert_eq!(
        normalize_apple_health_subtype("HKWorkoutActivityTypeCoreTraining"),
        WorkoutSubtype::CoreTraining
    );
    assert_eq!(
        normalize_apple_health_subtype("core_training"),
        WorkoutSubtype::CoreTraining
    );

    // Health Connect normalization preserves all 3 distinct strength subtypes
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_WEIGHTLIFTING"),
        WorkoutSubtype::TraditionalStrength
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_STRENGTH_TRAINING"),
        WorkoutSubtype::TraditionalStrength
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_CALISTHENICS"),
        WorkoutSubtype::FunctionalStrength
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_CORE_TRAINING"),
        WorkoutSubtype::CoreTraining
    );

    // Core-only Hearth Fit session maps to effective_subtype == CoreTraining
    let mut core_session = make_record(
        Ecosystem::HearthFit,
        "hf-core-only",
        WorkoutSubtype::TraditionalStrength,
        "2026-07-01T08:00:00Z",
        "2026-07-01T08:30:00Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics::default(),
    );
    core_session.hearth_fit = Some(HearthFitSessionMeta {
        session_id: "sess-core-1".to_string(),
        completed_sets: Vec::new(),
        is_core_only: true,
    });
    assert_eq!(
        effective_subtype(&core_session),
        WorkoutSubtype::CoreTraining
    );

    // Verify canonical coverage across cardio, mind-body, and fallback Other
    assert_eq!(
        normalize_apple_health_subtype("running"),
        WorkoutSubtype::RunningOutdoor
    );
    assert_eq!(
        normalize_apple_health_subtype("treadmill"),
        WorkoutSubtype::RunningIndoor
    );
    assert_eq!(
        normalize_apple_health_subtype("cycling"),
        WorkoutSubtype::CyclingOutdoor
    );
    assert_eq!(
        normalize_apple_health_subtype("indoor_cycling"),
        WorkoutSubtype::CyclingIndoor
    );
    assert_eq!(
        normalize_apple_health_subtype("swimming_pool"),
        WorkoutSubtype::SwimmingIndoor
    );
    assert_eq!(
        normalize_apple_health_subtype("swimming_open_water"),
        WorkoutSubtype::SwimmingOutdoor
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_RUNNING_TREADMILL"),
        WorkoutSubtype::RunningIndoor
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_BIKING_STATIONARY"),
        WorkoutSubtype::CyclingIndoor
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_ROWING_MACHINE"),
        WorkoutSubtype::Rowing
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_STRETCHING"),
        WorkoutSubtype::Flexibility
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING"),
        WorkoutSubtype::Hiit
    );
    assert_eq!(
        normalize_apple_health_subtype("unrecognized_activity_xyz"),
        WorkoutSubtype::Other
    );
    assert_eq!(
        normalize_health_connect_subtype("EXERCISE_TYPE_UNKNOWN_XYZ"),
        WorkoutSubtype::Other
    );
}

// ============================================================================
// Legacy Test 2: mapping.rs — never auto-pairs Other or Run+Walk
// ============================================================================

#[test]
fn legacy_02_never_auto_pairs_other_or_run_walk_and_enforces_compatibility_matrix() {
    // Other is strictly Incompatible with everything, including itself.
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::Other, WorkoutSubtype::Other),
        SubtypeCompatibility::Incompatible
    );
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::Other, WorkoutSubtype::RunningOutdoor),
        SubtypeCompatibility::Incompatible
    );
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::TraditionalStrength, WorkoutSubtype::Other),
        SubtypeCompatibility::Incompatible
    );

    // Running + Walking/Hiking is ReviewOnly, never AutoCompatible.
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::RunningOutdoor, WorkoutSubtype::Walking),
        SubtypeCompatibility::ReviewOnly
    );
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::RunningIndoor, WorkoutSubtype::Hiking),
        SubtypeCompatibility::ReviewOnly
    );

    // CoreTraining is ReviewOnly with Traditional/Functional Strength (never AutoCompatible).
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::TraditionalStrength,
            WorkoutSubtype::CoreTraining
        ),
        SubtypeCompatibility::ReviewOnly
    );
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::FunctionalStrength,
            WorkoutSubtype::CoreTraining
        ),
        SubtypeCompatibility::ReviewOnly
    );
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::TraditionalStrength,
            WorkoutSubtype::FunctionalStrength
        ),
        SubtypeCompatibility::AutoCompatible
    );

    // Yoga with Pilates/Flexibility -> ReviewOnly.
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::Yoga, WorkoutSubtype::Pilates),
        SubtypeCompatibility::ReviewOnly
    );
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::Yoga, WorkoutSubtype::Flexibility),
        SubtypeCompatibility::ReviewOnly
    );

    // AutoCompatible indoor/outdoor pairs & Walking/Hiking.
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::RunningOutdoor,
            WorkoutSubtype::RunningIndoor
        ),
        SubtypeCompatibility::AutoCompatible
    );
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::CyclingOutdoor,
            WorkoutSubtype::CyclingIndoor
        ),
        SubtypeCompatibility::AutoCompatible
    );
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::SwimmingOutdoor,
            WorkoutSubtype::SwimmingIndoor
        ),
        SubtypeCompatibility::AutoCompatible
    );
    assert_eq!(
        subtype_compatibility(WorkoutSubtype::Walking, WorkoutSubtype::Hiking),
        SubtypeCompatibility::AutoCompatible
    );

    // Unrelated types -> Incompatible.
    assert_eq!(
        subtype_compatibility(
            WorkoutSubtype::SwimmingIndoor,
            WorkoutSubtype::CyclingOutdoor
        ),
        SubtypeCompatibility::Incompatible
    );
}

// ============================================================================
// Legacy Test 3: pairing.rs — containment cooldown held for review
// ============================================================================

#[test]
fn legacy_03_containment_cooldown_held_for_review_not_auto_paired() {
    // 52-minute run + 14-minute cooldown walk overlapping the tail.
    let run = make_record(
        Ecosystem::AppleHealth,
        "containment-run-52m",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-02T07:00:00Z",
        "2026-07-02T07:52:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            distance_meters: Some(9_200.0),
            ..WorkoutMetrics::default()
        },
    );
    let cooldown = make_record(
        Ecosystem::HealthConnect,
        "containment-walk-14m",
        WorkoutSubtype::Walking,
        "2026-07-02T07:38:00Z",
        "2026-07-02T07:52:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Tracker"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(1_100.0),
            ..WorkoutMetrics::default()
        },
    );

    let verdict = evaluate_pair(&run, &cooldown, &BTreeSet::new());
    match verdict {
        PairVerdict::NeedsReview { stats, reasons } => {
            assert!(stats.ratio_b > 0.99);
            assert!(stats.ratio_a < 0.30);
            assert!(reasons.contains(&TriageReason::OverlapBelowAutoThreshold));
            assert!(reasons.contains(&TriageReason::DurationRatioBelowThreshold));
        }
        other => panic!("expected NeedsReview for containment cooldown, got {other:?}"),
    }

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(run).expect("ingest run");
    engine.upsert_record(cooldown).expect("ingest cooldown");

    // Must remain 2 separate canonical workouts and enter triage.
    assert_eq!(engine.canonical_workouts().len(), 2);
    assert_eq!(engine.unresolved_triage_items().len(), 1);
}

// ============================================================================
// Legacy Test 4: pairing.rs — dual-recorded sprint auto-pairs & manual unpair
// ============================================================================

#[test]
fn legacy_04_dual_recorded_sprint_auto_pairs_and_respects_manual_unpair_and_undo() {
    let sprint_a = make_record(
        Ecosystem::AppleHealth,
        "sprint-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-03T08:00:00Z",
        "2026-07-03T08:25:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 150,
            distance_meters: Some(4_500.0),
            ..WorkoutMetrics::default()
        },
    );
    let sprint_b = make_record(
        Ecosystem::HealthConnect,
        "sprint-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-03T08:01:30Z",
        "2026-07-03T08:26:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(4_480.0),
            active_energy_kcal: Some(310.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(sprint_a.clone()).expect("ingest a");
    engine.upsert_record(sprint_b.clone()).expect("ingest b");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cid = engine.canonical_workouts()[0].id.clone();

    // Manual unpair via Split suppresses re-merging even on bumped-revision replay.
    let split_dec = engine
        .apply_triage_action(TriageAction::Split { canonical_id: cid })
        .expect("split sprint");
    assert_eq!(engine.canonical_workouts().len(), 2);

    let mut sprint_b_v2 = sprint_b.clone();
    sprint_b_v2.revision = 2;
    sprint_b_v2.metrics.active_energy_kcal = Some(315.0);
    engine.upsert_record(sprint_b_v2).expect("replay b v2");
    assert_eq!(engine.canonical_workouts().len(), 2);

    // Reversible Undo restores the auto-merged pair.
    engine
        .apply_triage_action(TriageAction::Undo {
            decision_id: split_dec,
        })
        .expect("undo split");
    assert_eq!(engine.canonical_workouts().len(), 1);
}

// ============================================================================
// Legacy Test 5: intervals.rs — 1,001-step split conservation & watch-first
// ============================================================================

#[test]
fn legacy_05_ten_minute_interval_conserves_1001_integer_steps_and_watch_first() {
    // Direct largest-remainder check: 1,001 split evenly across [300, 300] -> [501, 500].
    assert_eq!(
        allocate_integer_largest_remainder(1_001, &[300, 300]),
        vec![501, 500]
    );

    let mut policy = DevicePriorityPolicy::new();
    policy.append_version(ts("2026-07-04T00:00:00Z"), Some("watch-alpha".to_string()));

    // Primary watch records 1,001 steps over 10 minutes [08:00, 08:10).
    let primary_watch_steps = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, "steps-watch-a"),
        metric: PassiveMetricKind::Steps,
        start_ms: ts("2026-07-04T08:00:00Z"),
        end_ms: ts("2026-07-04T08:10:00Z"),
        value: PassiveSampleValue::Integer(1_001),
        attribution: attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
    };
    // Secondary wearable overlaps the second half [08:05, 08:10), forcing a midpoint cut.
    let secondary_watch_steps = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::HealthConnect, "steps-watch-b"),
        metric: PassiveMetricKind::Steps,
        start_ms: ts("2026-07-04T08:05:00Z"),
        end_ms: ts("2026-07-04T08:10:00Z"),
        value: PassiveSampleValue::Integer(480),
        attribution: attr(
            Ecosystem::HealthConnect,
            Some("Watch B"),
            Some("watch-beta"),
            DeviceKind::WatchOrWearable,
        ),
    };

    let reconciled =
        reconcile_passive_intervals(&[primary_watch_steps, secondary_watch_steps], &policy);
    assert_eq!(reconciled.len(), 2);
    assert_eq!(reconciled[0].int_value, Some(501));
    assert_eq!(reconciled[1].int_value, Some(500));
    assert_eq!(
        reconciled.iter().filter_map(|r| r.int_value).sum::<i64>(),
        1_001
    );
    assert!(reconciled[0].is_estimated);
    assert!(reconciled[1].is_estimated);
    for slice in &reconciled {
        assert_eq!(
            slice.source_attribution.device_id.as_deref(),
            Some("watch-alpha")
        );
    }
}

// ============================================================================
// Legacy Test 6: intervals.rs — phone steps after watch removal preserved
// ============================================================================

#[test]
fn legacy_06_phone_steps_after_watch_removal_are_preserved() {
    let policy = DevicePriorityPolicy::new();

    // Watch worn [09:00, 09:10) with 600 steps; phone records [09:00, 09:20) with 1,000 steps.
    let watch = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, "steps-w-6"),
        metric: PassiveMetricKind::Steps,
        start_ms: ts("2026-07-05T09:00:00Z"),
        end_ms: ts("2026-07-05T09:10:00Z"),
        value: PassiveSampleValue::Integer(600),
        attribution: attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
    };
    let phone = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, "steps-p-6"),
        metric: PassiveMetricKind::Steps,
        start_ms: ts("2026-07-05T09:00:00Z"),
        end_ms: ts("2026-07-05T09:20:00Z"),
        value: PassiveSampleValue::Integer(1_000),
        attribution: attr(
            Ecosystem::AppleHealth,
            Some("Phone A"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
    };

    let reconciled = reconcile_passive_intervals(&[watch, phone], &policy);
    assert_eq!(reconciled.len(), 2);

    // [09:00, 09:10): watch wins with 600 steps
    assert_eq!(reconciled[0].start_ms, ts("2026-07-05T09:00:00Z"));
    assert_eq!(reconciled[0].end_ms, ts("2026-07-05T09:10:00Z"));
    assert_eq!(reconciled[0].int_value, Some(600));
    assert_eq!(
        reconciled[0].source_attribution.device_kind,
        DeviceKind::WatchOrWearable
    );

    // [09:10, 09:20): after watch removal, phone preserves remaining 500 steps
    assert_eq!(reconciled[1].start_ms, ts("2026-07-05T09:10:00Z"));
    assert_eq!(reconciled[1].end_ms, ts("2026-07-05T09:20:00Z"));
    assert_eq!(reconciled[1].int_value, Some(500));
    assert_eq!(
        reconciled[1].source_attribution.device_kind,
        DeviceKind::Phone
    );
}

// ============================================================================
// Legacy Test 7: intervals.rs — intensive HR never divided, averages, 1s point
// ============================================================================

#[test]
fn legacy_07_heart_rate_never_divided_averages_same_device_and_expands_1s_point() {
    let policy = DevicePriorityPolicy::new();
    let watch_attr = attr(
        Ecosystem::AppleHealth,
        Some("Watch A"),
        Some("watch-alpha"),
        DeviceKind::WatchOrWearable,
    );

    // Two overlapping same-device HR intervals: [10:00, 10:10) @ 120 BPM and [10:05, 10:10) @ 130 BPM.
    // Plus an instantaneous point sample at 10:15:00 @ 142 BPM.
    let hr_a = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, "hr-7-a"),
        metric: PassiveMetricKind::HeartRateBpm,
        start_ms: ts("2026-07-06T10:00:00Z"),
        end_ms: ts("2026-07-06T10:10:00Z"),
        value: PassiveSampleValue::Float(120.0),
        attribution: watch_attr.clone(),
    };
    let hr_b = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, "hr-7-b"),
        metric: PassiveMetricKind::HeartRateBpm,
        start_ms: ts("2026-07-06T10:05:00Z"),
        end_ms: ts("2026-07-06T10:10:00Z"),
        value: PassiveSampleValue::Float(130.0),
        attribution: watch_attr.clone(),
    };
    let hr_point = PassiveIntervalSample {
        key: RecordKey::new(Ecosystem::AppleHealth, "hr-7-point"),
        metric: PassiveMetricKind::HeartRateBpm,
        start_ms: ts("2026-07-06T10:15:00Z"),
        end_ms: ts("2026-07-06T10:15:00Z"),
        value: PassiveSampleValue::Float(142.0),
        attribution: watch_attr,
    };

    let reconciled = reconcile_passive_intervals(&[hr_a, hr_b, hr_point], &policy);
    assert_eq!(reconciled.len(), 3);

    // [10:00, 10:05): NOT divided across split -> stays 120.0 BPM
    assert_eq!(reconciled[0].start_ms, ts("2026-07-06T10:00:00Z"));
    assert_eq!(reconciled[0].end_ms, ts("2026-07-06T10:05:00Z"));
    assert_approx(reconciled[0].real_value.expect("hr bpm"), 120.0);

    // [10:05, 10:10): averaged (120 + 130) / 2 = 125.0 BPM (never summed to 250)
    assert_eq!(reconciled[1].start_ms, ts("2026-07-06T10:05:00Z"));
    assert_eq!(reconciled[1].end_ms, ts("2026-07-06T10:10:00Z"));
    assert_approx(reconciled[1].real_value.expect("hr bpm"), 125.0);

    // Instantaneous point expanded to 1-second window [10:15:00, 10:15:01) @ 142.0 BPM
    assert_eq!(reconciled[2].start_ms, ts("2026-07-06T10:15:00Z"));
    assert_eq!(
        reconciled[2].end_ms,
        ts("2026-07-06T10:15:00Z") + INSTANTANEOUS_HR_WINDOW_MS
    );
    assert_approx(reconciled[2].real_value.expect("hr bpm"), 142.0);
}

// ============================================================================
// Legacy Test 8: engine.rs — late-arrival convergence & stable canonical ID
// ============================================================================

#[test]
fn legacy_08_late_arrival_converges_order_independently_with_stable_canonical_id() {
    let phone_first = make_record(
        Ecosystem::HealthConnect,
        "late-8-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-07T07:00:00Z",
        "2026-07-07T07:35:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_000.0),
            active_energy_kcal: Some(410.0),
            ..WorkoutMetrics::default()
        },
    );
    let watch_late = make_record(
        Ecosystem::AppleHealth,
        "late-8-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-07T07:00:20Z",
        "2026-07-07T07:35:10Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 220,
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 180,
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine
        .upsert_record(phone_first.clone())
        .expect("ingest phone first");
    assert_eq!(engine.canonical_workouts().len(), 1);
    let cid_initial = engine.canonical_workouts()[0].id.clone();
    assert_eq!(engine.canonical_workouts()[0].primary_key, phone_first.key);

    // Late-arriving richer watch converges into the same canonical workout and promotes primary.
    engine
        .upsert_record(watch_late.clone())
        .expect("ingest watch late");
    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.id, cid_initial);
    assert_eq!(cw.primary_key, watch_late.key);
    assert_eq!(cw.source_keys.len(), 2);
    assert_approx(
        cw.distance_meters.as_ref().expect("gap-filled dist").value,
        6_000.0,
    );
}

// ============================================================================
// Legacy Test 9: engine.rs — route attach after deletion rejected & never resurrects
// ============================================================================

#[test]
fn legacy_09_route_attach_after_deletion_rejected_and_never_resurrects() {
    let run = make_record(
        Ecosystem::AppleHealth,
        "del-route-9",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-08T07:00:00Z",
        "2026-07-08T07:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 180,
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(run.clone()).expect("ingest");
    engine
        .delete_source_record(&run.key, ts("2026-07-08T08:00:00Z"), 2)
        .expect("delete");
    assert!(engine.canonical_workouts().is_empty());

    let err = engine
        .attach_late_data(
            &run.key,
            LateDataPatch {
                gps_route_completed: Some(true),
                gps_route_consent: Some(true),
                gps_route_points: Some(150),
                gps_route_revision: Some(1),
                gps_route_hash: Some("hash-9".to_string()),
                ..LateDataPatch::default()
            },
        )
        .expect_err("route attach after deletion must fail");
    assert_eq!(err, DedupeError::BlockedByTombstone(run.key.clone()));
    assert!(engine.canonical_workouts().is_empty());
    assert!(engine.source_record(&run.key).is_none());
}

#[cfg(feature = "sqlite")]
#[test]
fn legacy_09_sqlite_restart_preserves_tombstone_against_route_attach_and_replay() {
    let dir = tempfile::tempdir().expect("tempdir");
    let db_path = dir.path().join("legacy_09.sqlite");

    let run = make_record(
        Ecosystem::AppleHealth,
        "del-route-9-sql",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-08T09:00:00Z",
        "2026-07-08T09:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 150,
            ..WorkoutMetrics::default()
        },
    );

    {
        let store = SqliteStore::open(&db_path).expect("open sqlite");
        let mut engine = DedupeEngine::new(store).expect("engine init");
        engine.upsert_record(run.clone()).expect("ingest");
        engine
            .delete_source_record(&run.key, ts("2026-07-08T10:00:00Z"), 2)
            .expect("delete");
    }

    {
        let store = SqliteStore::open(&db_path).expect("reopen sqlite");
        let mut engine = DedupeEngine::new(store).expect("reload engine");
        assert!(engine.canonical_workouts().is_empty());

        let err = engine
            .attach_late_data(
                &run.key,
                LateDataPatch {
                    gps_route_completed: Some(true),
                    gps_route_consent: Some(true),
                    gps_route_points: Some(180),
                    gps_route_revision: Some(1),
                    gps_route_hash: Some("hash-9-sql".to_string()),
                    ..LateDataPatch::default()
                },
            )
            .expect_err("route attach after SQLite restart must still fail");
        assert_eq!(err, DedupeError::BlockedByTombstone(run.key.clone()));

        let mut replay = run.clone();
        replay.revision = 5;
        let outcome = engine.upsert_record(replay).expect("replay");
        assert_eq!(
            outcome,
            IngestOutcome::BlockedByTombstone {
                conflict_recorded: false
            }
        );
        assert!(engine.canonical_workouts().is_empty());
    }
}

// ============================================================================
// Legacy Test 10: engine.rs — monotonic source revision & idempotent batch replay
// ============================================================================

#[test]
fn legacy_10_monotonic_source_revision_and_idempotent_batch_replay() {
    let mut rec_v2 = make_record(
        Ecosystem::AppleHealth,
        "rev-10-a",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-09T07:00:00Z",
        "2026-07-09T07:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_200.0),
            active_energy_kcal: Some(360.0),
            ..WorkoutMetrics::default()
        },
    );
    rec_v2.revision = 2;

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    let batch = SyncBatch {
        batch_id: Some("batch-10-001".to_string()),
        ecosystem: Some(Ecosystem::AppleHealth),
        records: vec![rec_v2.clone()],
        permission_revoked: false,
        explicit_deletions: Vec::new(),
    };
    let report1 = engine.ingest_sync_batch(batch.clone()).expect("batch 1");
    assert!(!report1.duplicate_batch_ignored);
    assert_eq!(report1.outcomes.len(), 1);
    assert_eq!(report1.outcomes[0].1, IngestOutcome::Inserted);

    // Replaying exact batch ID is idempotently ignored.
    let report2 = engine.ingest_sync_batch(batch).expect("batch replay");
    assert!(report2.duplicate_batch_ignored);

    // Stale revision (rev 1 < rev 2) is cleanly ignored without regressing metrics.
    let mut stale_v1 = rec_v2.clone();
    stale_v1.revision = 1;
    stale_v1.metrics.distance_meters = Some(1_000.0);
    let stale_out = engine.upsert_record(stale_v1).expect("stale rev 1");
    assert_eq!(stale_out, IngestOutcome::IgnoredIdempotent);
    assert_approx(
        engine.canonical_workouts()[0]
            .distance_meters
            .as_ref()
            .expect("distance")
            .value,
        5_200.0,
    );

    // Valid newer revision (rev 3) succeeds.
    let mut newer_v3 = rec_v2;
    newer_v3.revision = 3;
    newer_v3.metrics.distance_meters = Some(5_350.0);
    let v3_out = engine.upsert_record(newer_v3).expect("rev 3");
    assert_eq!(v3_out, IngestOutcome::Updated);
    assert_approx(
        engine.canonical_workouts()[0]
            .distance_meters
            .as_ref()
            .expect("distance")
            .value,
        5_350.0,
    );
}

// ============================================================================
// Legacy Test 11: engine.rs — late route attach preserves IDs & respects NeedsReview hold
// ============================================================================

#[test]
fn legacy_11_late_route_attach_preserves_ids_and_does_not_bypass_needs_review_hold() {
    // Run + Walk overlapping -> held in NeedsReview (not auto-merged).
    let mut run = make_record(
        Ecosystem::AppleHealth,
        "hold-11-run",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-10T07:00:00Z",
        "2026-07-10T07:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 240,
            ..WorkoutMetrics::default()
        },
    );
    run.healthkit_uuid = Some("HK-HOLD-11".to_string());

    let walk = make_record(
        Ecosystem::HealthConnect,
        "hold-11-walk",
        WorkoutSubtype::Walking,
        "2026-07-10T07:01:00Z",
        "2026-07-10T07:41:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Tracker"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_100.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(run.clone()).expect("ingest run");
    engine.upsert_record(walk.clone()).expect("ingest walk");

    assert_eq!(engine.canonical_workouts().len(), 2);
    assert_eq!(engine.unresolved_triage_items().len(), 1);
    let run_cid = engine
        .canonical_workouts()
        .iter()
        .find(|w| w.source_keys == vec![run.key.clone()])
        .expect("run canonical")
        .id
        .clone();

    engine
        .attach_review(WorkoutReview {
            review_id: "rev-hold-11".to_string(),
            linked_canonical_id: Some(run_cid.clone()),
            linked_healthkit_uuid: Some("HK-HOLD-11".to_string()),
            effort: Some(6),
            focus: None,
            notes: Some("Keep hold".to_string()),
        })
        .expect("attach review");

    let returned_cid = engine
        .attach_late_data(
            &run.key,
            LateDataPatch {
                gps_route_completed: Some(true),
                gps_route_consent: Some(true),
                gps_route_points: Some(200),
                gps_route_revision: Some(1),
                gps_route_hash: Some("hash-hold-11".to_string()),
                ..LateDataPatch::default()
            },
        )
        .expect("attach late route");

    assert_eq!(returned_cid, run_cid);
    // Must still remain 2 separate workouts with unresolved NeedsReview triage item.
    assert_eq!(engine.canonical_workouts().len(), 2);
    assert_eq!(engine.unresolved_triage_items().len(), 1);
    assert_eq!(
        engine.unresolved_triage_items()[0].status,
        TriageStatus::Unresolved
    );

    let run_cw = engine
        .canonical_workouts()
        .iter()
        .find(|w| w.id == run_cid)
        .expect("run canonical preserved");
    assert_eq!(run_cw.healthkit_uuids, vec!["HK-HOLD-11".to_string()]);
    assert_eq!(run_cw.attached_reviews.len(), 1);
    assert_eq!(run_cw.gps_route_points.as_ref().expect("gps").value, 200);
    assert!(run_cw.possible_duplicate);
}

// ============================================================================
// Legacy Test 12: engine.rs — HR prefix deletion <id>:<idx> & before-ingestion
// ============================================================================

#[test]
fn legacy_12_hr_prefix_deletion_matches_children_same_batch_and_before_ingestion() {
    let watch_attr = attr(
        Ecosystem::AppleHealth,
        Some("Watch A"),
        Some("watch-alpha"),
        DeviceKind::WatchOrWearable,
    );
    let hc_attr = attr(
        Ecosystem::HealthConnect,
        Some("Watch B"),
        Some("watch-beta"),
        DeviceKind::WatchOrWearable,
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");

    // Ingest parent-derived children hr-1:0, hr-1:1, sibling hr-10:0, and other ecosystem hr-1:0.
    let mk_hr = |eco, id: &str, start, end, bpm, a| PassiveIntervalSample {
        key: RecordKey::new(eco, id),
        metric: PassiveMetricKind::HeartRateBpm,
        start_ms: ts(start),
        end_ms: ts(end),
        value: PassiveSampleValue::Float(bpm),
        attribution: a,
    };

    engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::AppleHealth,
            "hr-1:0",
            "2026-07-11T08:00:00Z",
            "2026-07-11T08:01:00Z",
            110.0,
            watch_attr.clone(),
        ))
        .expect("hr-1:0");
    engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::AppleHealth,
            "hr-1:1",
            "2026-07-11T08:01:00Z",
            "2026-07-11T08:02:00Z",
            115.0,
            watch_attr.clone(),
        ))
        .expect("hr-1:1");
    engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::AppleHealth,
            "hr-10:0",
            "2026-07-11T08:05:00Z",
            "2026-07-11T08:06:00Z",
            122.0,
            watch_attr.clone(),
        ))
        .expect("hr-10:0");
    engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::HealthConnect,
            "hr-1:0",
            "2026-07-11T08:10:00Z",
            "2026-07-11T08:11:00Z",
            130.0,
            hc_attr,
        ))
        .expect("hc hr-1:0");

    // Prefix deletion for AppleHealth "hr-1" removes hr-1:0 and hr-1:1 ONLY (not hr-10:0 or HealthConnect).
    let removed = engine
        .delete_passive_by_prefix(Ecosystem::AppleHealth, "hr-1", ts("2026-07-11T09:00:00Z"))
        .expect("delete prefix hr-1");
    assert_eq!(removed, 2);

    // Same-cycle / late child arrival for hr-1:2 is blocked by the tombstone.
    let late_child = engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::AppleHealth,
            "hr-1:2",
            "2026-07-11T08:02:00Z",
            "2026-07-11T08:03:00Z",
            118.0,
            watch_attr.clone(),
        ))
        .expect("late child");
    assert_eq!(
        late_child,
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );

    // Deletion-before-ingestion: deleting prefix "hr_pre" before samples arrive blocks children
    // and does NOT act as a SQL `_` wildcard against "hrXpre:0".
    let pre_removed = engine
        .delete_passive_by_prefix(Ecosystem::AppleHealth, "hr_pre", ts("2026-07-11T09:05:00Z"))
        .expect("delete before ingest");
    assert_eq!(pre_removed, 0);

    let blocked_pre = engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::AppleHealth,
            "hr_pre:0",
            "2026-07-11T08:20:00Z",
            "2026-07-11T08:21:00Z",
            125.0,
            watch_attr.clone(),
        ))
        .expect("blocked pre-deleted child");
    assert_eq!(
        blocked_pre,
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );

    let wildcard_safe = engine
        .upsert_passive_sample(mk_hr(
            Ecosystem::AppleHealth,
            "hrXpre:0",
            "2026-07-11T08:25:00Z",
            "2026-07-11T08:26:00Z",
            128.0,
            watch_attr,
        ))
        .expect("wildcard-safe insert");
    assert_eq!(wildcard_safe, IngestOutcome::Inserted);

    // Active reconciled slices should be: hr-10:0 (122), hc hr-1:0 (130), hrXpre:0 (128).
    let reconciled = engine.reconcile_passive();
    assert_eq!(reconciled.len(), 3);
    assert_approx(reconciled[0].real_value.expect("bpm"), 122.0);
    assert_approx(reconciled[1].real_value.expect("bpm"), 130.0);
    assert_approx(reconciled[2].real_value.expect("bpm"), 128.0);
}

// ============================================================================
// Legacy Test 13: engine.rs — revision superseding & route attach idempotency vs conflict
// ============================================================================

#[test]
fn legacy_13_source_revision_superseding_and_route_attach_idempotency_vs_conflict() {
    let rec_v1 = make_record(
        Ecosystem::AppleHealth,
        "sup-13",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-12T07:00:00Z",
        "2026-07-12T07:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            distance_meters: Some(4_800.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(rec_v1.clone()).expect("ingest rev 1");
    assert_eq!(engine.canonical_workouts()[0].richness_breakdown.total, 2);

    // Supersede rev 1 -> rev 2 with richer metrics.
    let mut rec_v2 = rec_v1.clone();
    rec_v2.revision = 2;
    rec_v2.metrics.distance_meters = Some(5_050.0);
    rec_v2.metrics.hr_series_count = 180;
    assert_eq!(
        engine.upsert_record(rec_v2).expect("update rev 2"),
        IngestOutcome::Updated
    );
    assert_eq!(engine.canonical_workouts()[0].richness_breakdown.total, 5);
    assert_approx(
        engine.canonical_workouts()[0]
            .distance_meters
            .as_ref()
            .expect("distance")
            .value,
        5_050.0,
    );

    // Attach GPS route at rev 1.
    let patch_v1 = LateDataPatch {
        gps_route_completed: Some(true),
        gps_route_consent: Some(true),
        gps_route_points: Some(180),
        gps_route_revision: Some(1),
        gps_route_hash: Some("route-hash-v1".to_string()),
        ..LateDataPatch::default()
    };
    let cid1 = engine
        .attach_late_data(&rec_v1.key, patch_v1.clone())
        .expect("route attach rev 1");

    // Exact idempotent retry at same route revision succeeds.
    let cid2 = engine
        .attach_late_data(&rec_v1.key, patch_v1)
        .expect("idempotent route retry");
    assert_eq!(cid1, cid2);

    // Conflicting GPS payload at the SAME revision is rejected as StaleRevision.
    let conflicting_same_rev = LateDataPatch {
        gps_route_completed: Some(true),
        gps_route_consent: Some(true),
        gps_route_points: Some(195),
        gps_route_revision: Some(1),
        gps_route_hash: Some("route-hash-conflict".to_string()),
        ..LateDataPatch::default()
    };
    let err = engine
        .attach_late_data(&rec_v1.key, conflicting_same_rev)
        .expect_err("conflicting same-revision GPS must fail");
    assert!(matches!(err, DedupeError::StaleRevision { .. }));
    assert_eq!(
        engine.canonical_workouts()[0]
            .gps_route_points
            .as_ref()
            .expect("gps")
            .value,
        180
    );
}

// ============================================================================
// Legacy Test 14: engine.rs — create-then-delete leaves tombstones & orphaned review
// ============================================================================

#[test]
fn legacy_14_create_then_delete_leaves_tombstones_and_orphaned_review_prompt() {
    let rec = make_record(
        Ecosystem::AppleHealth,
        "ctd-14",
        WorkoutSubtype::Rowing,
        "2026-07-13T07:00:00Z",
        "2026-07-13T07:25:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Rower Pro"),
            Some("rower-01"),
            DeviceKind::ConnectedEquipment,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_000.0),
            active_energy_kcal: Some(290.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    let first = engine.upsert_record(rec.clone()).expect("create");
    assert_eq!(first, IngestOutcome::Inserted);
    // Exact replay is idempotent.
    let replay = engine.upsert_record(rec.clone()).expect("replay");
    assert_eq!(replay, IngestOutcome::IgnoredIdempotent);

    let cid = engine.canonical_workouts()[0].id.clone();
    engine
        .attach_review(WorkoutReview {
            review_id: "rev-14".to_string(),
            linked_canonical_id: Some(cid.clone()),
            linked_healthkit_uuid: None,
            effort: Some(8),
            focus: Some("5K Row".to_string()),
            notes: None,
        })
        .expect("attach review");

    let del = engine
        .delete_source_record(&rec.key, ts("2026-07-13T08:00:00Z"), 2)
        .expect("delete");
    assert_eq!(
        del,
        DeleteOutcome::CanonicalRemoved {
            canonical_id: cid,
            orphaned_review_ids: vec!["rev-14".to_string()],
        }
    );
    assert!(engine.canonical_workouts().is_empty());
    assert!(engine.source_record(&rec.key).is_none());
    assert_eq!(engine.orphaned_reviews().len(), 1);
    assert_eq!(
        engine.orphaned_reviews()[0].status,
        OrphanedReviewStatus::PromptKeepOrDelete
    );

    // Tombstone blocks subsequent ingest.
    let blocked = engine.upsert_record(rec).expect("post-delete replay");
    assert_eq!(
        blocked,
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );
    assert!(engine.canonical_workouts().is_empty());
}

// ============================================================================
// Legacy Test 15: engine.rs — metric removal & monotonic inline GPS revision
// ============================================================================

#[test]
fn legacy_15_metric_removal_reevaluates_richness_and_inline_gps_bumps_revision_monotonically() {
    let mut watch = make_record(
        Ecosystem::AppleHealth,
        "rem-15-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-14T07:00:00Z",
        "2026-07-14T07:35:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 210,
            distance_meters: Some(6_100.0),
            active_energy_kcal: Some(420.0),
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 150,
            gps_route_revision: 1,
            gps_route_hash: Some("inline-gps-v1".to_string()),
            ..WorkoutMetrics::default()
        },
    );
    watch.healthkit_uuid = Some("HK-UUID-15".to_string());

    let phone = make_record(
        Ecosystem::HealthConnect,
        "rem-15-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-07-14T07:00:15Z",
        "2026-07-14T07:35:10Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_950.0),
            active_energy_kcal: Some(400.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(watch.clone()).expect("ingest watch");
    engine.upsert_record(phone.clone()).expect("ingest phone");

    let cid_initial = engine.canonical_workouts()[0].id.clone();
    assert_eq!(engine.canonical_workouts()[0].primary_key, watch.key);
    assert_eq!(engine.canonical_workouts()[0].richness_breakdown.total, 10);
    assert_eq!(
        engine.canonical_workouts()[0]
            .distance_meters
            .as_ref()
            .expect("distance")
            .source_key,
        watch.key
    );

    // (a) Update watch removing distance_meters -> richness drops 10 -> 8, distance cleanly gap-fills from phone.
    let mut watch_v2 = watch.clone();
    watch_v2.revision = 2;
    watch_v2.metrics.distance_meters = None;
    engine
        .upsert_record(watch_v2.clone())
        .expect("remove watch distance");
    let cw2 = &engine.canonical_workouts()[0];
    assert_eq!(cw2.id, cid_initial);
    assert_eq!(cw2.primary_key, watch.key);
    assert_eq!(cw2.richness_breakdown.total, 8);
    let dist_after = cw2.distance_meters.as_ref().expect("gap-filled distance");
    assert_approx(dist_after.value, 5_950.0);
    assert_eq!(dist_after.source_key, phone.key);

    // (b) Repeated changed inline GPS payloads at unchanged external gps_route_revision == 1
    // monotonically increment internal gps_route_revision (1 -> 2 -> 3) while preserving canonical/HK IDs.
    let mut watch_v3 = watch_v2.clone();
    watch_v3.revision = 3;
    watch_v3.metrics.gps_route_revision = 1;
    watch_v3.metrics.gps_route_points = 175;
    watch_v3.metrics.gps_route_hash = Some("inline-gps-v2".to_string());
    engine
        .upsert_record(watch_v3.clone())
        .expect("inline gps 2");
    let rev_after_2 = engine
        .source_record(&watch.key)
        .expect("watch record")
        .metrics
        .gps_route_revision;
    assert!(
        rev_after_2 >= 2,
        "expected revision >= 2, got {rev_after_2}"
    );

    let mut watch_v4 = watch_v3;
    watch_v4.revision = 4;
    watch_v4.metrics.gps_route_revision = 1;
    watch_v4.metrics.gps_route_points = 190;
    watch_v4.metrics.gps_route_hash = Some("inline-gps-v3".to_string());
    engine.upsert_record(watch_v4).expect("inline gps 3");
    let rev_after_3 = engine
        .source_record(&watch.key)
        .expect("watch record")
        .metrics
        .gps_route_revision;
    assert!(
        rev_after_3 > rev_after_2,
        "expected monotonic revision increase: {rev_after_2} -> {rev_after_3}"
    );

    let cw_final = &engine.canonical_workouts()[0];
    assert_eq!(cw_final.id, cid_initial);
    assert_eq!(cw_final.healthkit_uuids, vec!["HK-UUID-15".to_string()]);
    assert_eq!(cw_final.gps_route_points.as_ref().expect("gps").value, 190);
}
