#[cfg(feature = "sqlite")]
use hearth_dedupe::SqliteStore;
use hearth_dedupe::{
    compare_member_priority, parse_rfc3339_to_ms, score_record, AttributedValue, CanonicalWorkout,
    CanonicalWorkoutId, DedupeEngine, DedupeError, DeleteOutcome, DeviceKind, Ecosystem,
    HearthFitSessionMeta, IngestOutcome, LateDataPatch, LoggedSet, MemoryStore,
    OrphanedReviewStatus, RecordKey, RichnessBreakdown, SourceAttribution, SourceWorkoutRecord,
    SyncBatch, TriageAction, TriageKind, TriageReason, TriageStatus, WorkoutMetrics, WorkoutReview,
    WorkoutSubtype,
};
use std::cmp::Ordering;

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
        title: Some(format!("Synthetic {id}")),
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

fn sample_sets() -> Vec<LoggedSet> {
    vec![
        LoggedSet {
            set_id: "set-01".to_string(),
            exercise: "Back Squat".to_string(),
            reps: 5,
            weight_kg: Some(100.0),
        },
        LoggedSet {
            set_id: "set-02".to_string(),
            exercise: "Back Squat".to_string(),
            reps: 5,
            weight_kg: Some(100.0),
        },
    ]
}

fn assert_approx(actual: f64, expected: f64) {
    assert!(
        (actual - expected).abs() < 1e-6,
        "expected {expected}, got {actual}"
    );
}

#[derive(Debug, PartialEq)]
struct NormalizedWorkoutView {
    source_keys: Vec<RecordKey>,
    primary_key: RecordKey,
    primary_source_label: String,
    subtype: WorkoutSubtype,
    start_ms: i64,
    end_ms: i64,
    duration_ms: i64,
    richness: RichnessBreakdown,
    distance_meters: Option<AttributedValue<f64>>,
    active_energy_kcal: Option<AttributedValue<f64>>,
    avg_hr_bpm: Option<AttributedValue<f64>>,
    max_hr_bpm: Option<AttributedValue<f64>>,
    hr_series_count: Option<AttributedValue<u32>>,
    gps_route_points: Option<AttributedValue<u32>>,
    elevation_gain_meters: Option<AttributedValue<f64>>,
    has_splits: Option<AttributedValue<bool>>,
    has_pause_intervals: Option<AttributedValue<bool>>,
    attached_sets: Vec<LoggedSet>,
}

fn normalize_views(workouts: &[CanonicalWorkout]) -> Vec<NormalizedWorkoutView> {
    let mut views: Vec<NormalizedWorkoutView> = workouts
        .iter()
        .map(|w| NormalizedWorkoutView {
            source_keys: w.source_keys.clone(),
            primary_key: w.primary_key.clone(),
            primary_source_label: w.primary_source_label.clone(),
            subtype: w.subtype,
            start_ms: w.start_ms,
            end_ms: w.end_ms,
            duration_ms: w.duration_ms,
            richness: w.richness_breakdown,
            distance_meters: w.distance_meters.clone(),
            active_energy_kcal: w.active_energy_kcal.clone(),
            avg_hr_bpm: w.avg_hr_bpm.clone(),
            max_hr_bpm: w.max_hr_bpm.clone(),
            hr_series_count: w.hr_series_count.clone(),
            gps_route_points: w.gps_route_points.clone(),
            elevation_gain_meters: w.elevation_gain_meters.clone(),
            has_splits: w.has_splits.clone(),
            has_pause_intervals: w.has_pause_intervals.clone(),
            attached_sets: w.attached_sets.clone(),
        })
        .collect();
    views.sort_by(|a, b| a.source_keys.cmp(&b.source_keys));
    views
}

fn generate_permutations<T: Clone>(items: &[T]) -> Vec<Vec<T>> {
    if items.len() <= 1 {
        return vec![items.to_vec()];
    }
    let mut out = Vec::new();
    for i in 0..items.len() {
        let mut rest = items.to_vec();
        let head = rest.remove(i);
        for mut perm in generate_permutations(&rest) {
            perm.insert(0, head.clone());
            out.push(perm);
        }
    }
    out
}

// ============================================================================
// Acceptance Criterion 18: Fixed Richness Score
// ============================================================================

#[test]
fn criterion_18a_strength_hearth_fit_sets_beat_watch_hr_and_energy() {
    let mut local = make_record(
        Ecosystem::HearthFit,
        "hf-strength-1",
        WorkoutSubtype::TraditionalStrength,
        "2026-06-10T08:00:00Z",
        "2026-06-10T08:45:00Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics::default(),
    );
    local.hearth_fit = Some(HearthFitSessionMeta {
        session_id: "sess-18a".to_string(),
        completed_sets: sample_sets(),
        is_core_only: false,
    });

    let watch = make_record(
        Ecosystem::AppleHealth,
        "ah-watch-strength-1",
        WorkoutSubtype::TraditionalStrength,
        "2026-06-10T08:01:00Z",
        "2026-06-10T08:46:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Workout"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 180,
            avg_hr_bpm: Some(124.0),
            active_energy_kcal: Some(310.0),
            ..WorkoutMetrics::default()
        },
    );

    let local_score = score_record(&local);
    let watch_score = score_record(&watch);
    assert_eq!(local_score.hearth_fit_sets_pts, 5);
    assert_eq!(local_score.total, 5);
    assert_eq!(watch_score.hr_series_pts, 3);
    assert_eq!(watch_score.hr_summary_pts, 0);
    assert_eq!(watch_score.active_energy_pts, 1);
    assert_eq!(watch_score.total, 4);

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(watch.clone()).expect("ingest watch");
    engine.upsert_record(local.clone()).expect("ingest local");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.primary_key, local.key);
    assert_eq!(cw.richness_breakdown.total, 5);
    assert_eq!(cw.attached_sets.len(), 2);
    // Watch metrics are gap-filled with watch attribution.
    let energy = cw
        .active_energy_kcal
        .as_ref()
        .expect("gap-filled active energy");
    assert_approx(energy.value, 310.0);
    assert_eq!(energy.source_key, watch.key);
}

#[test]
fn criterion_18b_strength_watch_with_pauses_wins_tie_and_preserves_sets_once() {
    let mut local = make_record(
        Ecosystem::HearthFit,
        "hf-strength-2",
        WorkoutSubtype::TraditionalStrength,
        "2026-06-10T09:00:00Z",
        "2026-06-10T09:45:00Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics::default(),
    );
    local.hearth_fit = Some(HearthFitSessionMeta {
        session_id: "sess-18b".to_string(),
        completed_sets: sample_sets(),
        is_core_only: false,
    });

    let watch = make_record(
        Ecosystem::AppleHealth,
        "ah-watch-strength-2",
        WorkoutSubtype::TraditionalStrength,
        "2026-06-10T09:00:30Z",
        "2026-06-10T09:45:30Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Workout"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 200,
            avg_hr_bpm: Some(128.0),
            active_energy_kcal: Some(325.0),
            has_pause_intervals: true,
            ..WorkoutMetrics::default()
        },
    );

    assert_eq!(score_record(&local).total, 5);
    assert_eq!(score_record(&watch).total, 5);
    assert_eq!(score_record(&watch).extras_pts, 1);

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(local.clone()).expect("ingest local");
    engine.upsert_record(watch.clone()).expect("ingest watch");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.primary_key, watch.key);
    assert_eq!(cw.richness_breakdown.total, 5);
    // Hearth Fit sets remain attached and counted exactly once.
    assert_eq!(cw.attached_sets.len(), 2);
    assert_eq!(cw.attached_sets[0].set_id, "set-01");
    assert_eq!(cw.attached_sets[1].set_id, "set-02");
}

#[test]
fn criterion_18c_indoor_cardio_equipment_beats_android_phone() {
    let equipment = make_record(
        Ecosystem::AppleHealth,
        "eq-ride-1",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-10T10:00:00Z",
        "2026-06-10T10:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Trainer Studio"),
            Some("trainer-bike-1"),
            DeviceKind::ConnectedEquipment,
        ),
        WorkoutMetrics {
            hr_series_count: 240,
            avg_hr_bpm: Some(148.0),
            distance_meters: Some(18_500.0),
            active_energy_kcal: Some(460.0),
            ..WorkoutMetrics::default()
        },
    );

    let android_phone = make_record(
        Ecosystem::HealthConnect,
        "hc-phone-ride-1",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-10T10:00:15Z",
        "2026-06-10T10:40:10Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Ride Tracker"),
            Some("android-phone-1"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(18_200.0),
            active_energy_kcal: Some(440.0),
            ..WorkoutMetrics::default()
        },
    );

    assert_eq!(score_record(&equipment).total, 6);
    assert_eq!(score_record(&android_phone).total, 3);

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine
        .upsert_record(android_phone.clone())
        .expect("ingest android phone");
    engine
        .upsert_record(equipment.clone())
        .expect("ingest equipment");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.primary_key, equipment.key);
    assert_eq!(cw.richness_breakdown.total, 6);
    assert_approx(
        cw.distance_meters.as_ref().expect("distance").value,
        18_500.0,
    );
}

#[test]
fn criterion_18d_outdoor_cardio_watch_hr_and_gps_beats_phone_gps_and_distance() {
    let watch_run = make_record(
        Ecosystem::HealthConnect,
        "hc-watch-run-1",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T11:00:00Z",
        "2026-06-10T11:35:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Wear Run"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 350,
            avg_hr_bpm: Some(156.0),
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 180,
            gps_route_revision: 1,
            gps_route_hash: Some("route-watch-18d".to_string()),
            ..WorkoutMetrics::default()
        },
    );

    let phone_run = make_record(
        Ecosystem::AppleHealth,
        "ah-phone-run-1",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T11:00:20Z",
        "2026-06-10T11:35:15Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Phone Run App"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 160,
            gps_route_revision: 1,
            gps_route_hash: Some("route-phone-18d".to_string()),
            distance_meters: Some(6_400.0),
            ..WorkoutMetrics::default()
        },
    );

    assert_eq!(score_record(&watch_run).total, 7);
    assert_eq!(score_record(&phone_run).total, 6);

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine
        .upsert_record(phone_run.clone())
        .expect("ingest phone");
    engine
        .upsert_record(watch_run.clone())
        .expect("ingest watch");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.primary_key, watch_run.key);
    assert_eq!(cw.richness_breakdown.total, 7);
    // Distance is missing on watch_run and gap-fills from phone_run.
    let dist = cw.distance_meters.as_ref().expect("gap-filled distance");
    assert_approx(dist.value, 6_400.0);
    assert_eq!(dist.source_key, phone_run.key);
}

#[test]
fn criterion_18e_missing_fields_total_energy_and_unconsented_or_empty_gps_score_zero() {
    let base_attr = attr(
        Ecosystem::AppleHealth,
        Some("Generic Logger"),
        Some("phone-alpha"),
        DeviceKind::Phone,
    );

    // Empty metrics -> 0
    let empty = make_record(
        Ecosystem::AppleHealth,
        "empty-1",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T12:00:00Z",
        "2026-06-10T12:30:00Z",
        base_attr.clone(),
        WorkoutMetrics::default(),
    );
    assert_eq!(score_record(&empty).total, 0);

    // total_energy_kcal alone -> 0 and never substitutes for active_energy_kcal
    let total_only = make_record(
        Ecosystem::AppleHealth,
        "total-energy-only",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T13:00:00Z",
        "2026-06-10T13:30:00Z",
        base_attr.clone(),
        WorkoutMetrics {
            total_energy_kcal: Some(520.0),
            active_energy_kcal: None,
            distance_meters: Some(0.0),
            avg_hr_bpm: Some(-5.0),
            max_hr_bpm: Some(f64::NAN),
            ..WorkoutMetrics::default()
        },
    );
    let score_total_only = score_record(&total_only);
    assert_eq!(score_total_only.active_energy_pts, 0);
    assert_eq!(score_total_only.distance_pts, 0);
    assert_eq!(score_total_only.hr_summary_pts, 0);
    assert_eq!(score_total_only.total, 0);

    // Verify canonical workout also never substitutes total_energy_kcal for active_energy_kcal
    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(total_only).expect("ingest total_only");
    assert_eq!(engine.canonical_workouts()[0].active_energy_kcal, None);
    let totals =
        engine.compute_daily_totals(ts("2026-06-10T00:00:00Z"), ts("2026-06-11T00:00:00Z"));
    assert_approx(totals.total_active_energy_kcal, 0.0);

    // GPS without consent -> 0
    let no_consent = make_record(
        Ecosystem::AppleHealth,
        "gps-no-consent",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T14:00:00Z",
        "2026-06-10T14:30:00Z",
        base_attr.clone(),
        WorkoutMetrics {
            gps_route_completed: true,
            gps_route_consent: false,
            gps_route_points: 250,
            ..WorkoutMetrics::default()
        },
    );
    assert_eq!(score_record(&no_consent).gps_route_pts, 0);
    assert_eq!(score_record(&no_consent).total, 0);

    // GPS with consent + completed but 0 points -> 0
    let zero_points = make_record(
        Ecosystem::AppleHealth,
        "gps-zero-points",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T15:00:00Z",
        "2026-06-10T15:30:00Z",
        base_attr.clone(),
        WorkoutMetrics {
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 0,
            ..WorkoutMetrics::default()
        },
    );
    assert_eq!(score_record(&zero_points).gps_route_pts, 0);
    assert_eq!(score_record(&zero_points).total, 0);

    // GPS with consent + points but not completed -> 0
    let incomplete_gps = make_record(
        Ecosystem::AppleHealth,
        "gps-incomplete",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T16:00:00Z",
        "2026-06-10T16:30:00Z",
        base_attr.clone(),
        WorkoutMetrics {
            gps_route_completed: false,
            gps_route_consent: true,
            gps_route_points: 180,
            ..WorkoutMetrics::default()
        },
    );
    assert_eq!(score_record(&incomplete_gps).gps_route_pts, 0);
    assert_eq!(score_record(&incomplete_gps).total, 0);

    // Multiple extras cap at 1 point; HR summary is 1 when no series.
    let summary_and_extras = make_record(
        Ecosystem::AppleHealth,
        "summary-extras",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-10T17:00:00Z",
        "2026-06-10T17:30:00Z",
        base_attr,
        WorkoutMetrics {
            hr_series_count: 0,
            avg_hr_bpm: Some(140.0),
            max_hr_bpm: Some(168.0),
            has_splits: true,
            has_elevation: true,
            elevation_gain_meters: Some(95.0),
            has_pause_intervals: true,
            ..WorkoutMetrics::default()
        },
    );
    let bd = score_record(&summary_and_extras);
    assert_eq!(bd.hr_series_pts, 0);
    assert_eq!(bd.hr_summary_pts, 1);
    assert_eq!(bd.extras_pts, 1);
    assert_eq!(bd.total, 2);
}

// ============================================================================
// Acceptance Criterion 19: Tie-Breakers & Upload-Order Invariance
// ============================================================================

#[test]
fn criterion_19_tie_breaker_cascade_watch_policy_start_and_stable_key() {
    let tied_metrics = WorkoutMetrics {
        distance_meters: Some(5_000.0),
        active_energy_kcal: Some(320.0),
        ..WorkoutMetrics::default()
    };

    // 1. Watch beats Phone, ConnectedEquipment, and Unknown at identical richness (3).
    let watch = make_record(
        Ecosystem::AppleHealth,
        "z-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-11T08:02:00Z",
        "2026-06-11T08:32:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch App"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        tied_metrics.clone(),
    );
    let phone = make_record(
        Ecosystem::HealthConnect,
        "a-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-11T08:00:00Z",
        "2026-06-11T08:30:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone App"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        tied_metrics.clone(),
    );
    let equip = make_record(
        Ecosystem::AppleHealth,
        "a-equip",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-11T08:00:00Z",
        "2026-06-11T08:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Treadmill App"),
            Some("treadmill-1"),
            DeviceKind::ConnectedEquipment,
        ),
        tied_metrics.clone(),
    );
    let unknown = make_record(
        Ecosystem::HealthConnect,
        "a-unknown",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-11T08:00:00Z",
        "2026-06-11T08:30:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Third Party"),
            None,
            DeviceKind::Unknown,
        ),
        tied_metrics.clone(),
    );

    assert_eq!(
        compare_member_priority(&watch, &phone, None, None),
        Ordering::Less
    );
    assert_eq!(
        compare_member_priority(&watch, &equip, None, None),
        Ordering::Less
    );
    assert_eq!(
        compare_member_priority(&watch, &unknown, None, None),
        Ordering::Less
    );

    // 2. Active primary watch at workout start time beats secondary watch (even if later start).
    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine
        .set_primary_watch(ts("2026-06-01T00:00:00Z"), Some("watch-alpha".to_string()))
        .expect("policy v1");
    engine
        .set_primary_watch(ts("2026-06-15T00:00:00Z"), Some("watch-beta".to_string()))
        .expect("policy v2");

    // Workout on June 11 -> watch-alpha is primary watch
    let w_alpha_early = make_record(
        Ecosystem::AppleHealth,
        "w-alpha-june11",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-11T09:01:00Z",
        "2026-06-11T09:31:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        tied_metrics.clone(),
    );
    let w_beta_early = make_record(
        Ecosystem::HealthConnect,
        "w-beta-june11",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-11T09:00:00Z",
        "2026-06-11T09:30:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Watch B"),
            Some("watch-beta"),
            DeviceKind::WatchOrWearable,
        ),
        tied_metrics.clone(),
    );
    engine
        .upsert_record(w_beta_early)
        .expect("ingest beta june11");
    engine
        .upsert_record(w_alpha_early.clone())
        .expect("ingest alpha june11");

    // Workout on June 16 -> watch-beta is primary watch
    let w_alpha_late = make_record(
        Ecosystem::AppleHealth,
        "w-alpha-june16",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-16T09:00:00Z",
        "2026-06-16T09:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        tied_metrics.clone(),
    );
    let w_beta_late = make_record(
        Ecosystem::HealthConnect,
        "w-beta-june16",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-16T09:01:00Z",
        "2026-06-16T09:31:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Watch B"),
            Some("watch-beta"),
            DeviceKind::WatchOrWearable,
        ),
        tied_metrics.clone(),
    );
    engine
        .upsert_record(w_alpha_late)
        .expect("ingest alpha june16");
    engine
        .upsert_record(w_beta_late.clone())
        .expect("ingest beta june16");

    assert_eq!(engine.canonical_workouts().len(), 2);
    assert_eq!(
        engine.canonical_workouts()[0].primary_key,
        w_alpha_early.key
    );
    assert_eq!(engine.canonical_workouts()[1].primary_key, w_beta_late.key);

    // 3. Earlier start time breaks ties when device tier and policy status match.
    let earlier = make_record(
        Ecosystem::HealthConnect,
        "z-earlier",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-12T08:00:00Z",
        "2026-06-12T08:30:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone A"),
            Some("phone-a"),
            DeviceKind::Phone,
        ),
        tied_metrics.clone(),
    );
    let later = make_record(
        Ecosystem::AppleHealth,
        "a-later",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-12T08:00:30Z",
        "2026-06-12T08:30:30Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Phone B"),
            Some("phone-b"),
            DeviceKind::Phone,
        ),
        tied_metrics.clone(),
    );
    assert_eq!(
        compare_member_priority(&earlier, &later, None, None),
        Ordering::Less
    );

    // 4. Lexicographically smallest stable_key() breaks remaining ties.
    let key_small = make_record(
        Ecosystem::AppleHealth,
        "id-001",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-12T10:00:00Z",
        "2026-06-12T10:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Phone A"),
            Some("phone-a"),
            DeviceKind::Phone,
        ),
        tied_metrics.clone(),
    );
    let key_large = make_record(
        Ecosystem::HealthConnect,
        "id-001",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-12T10:00:00Z",
        "2026-06-12T10:30:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone B"),
            Some("phone-b"),
            DeviceKind::Phone,
        ),
        tied_metrics,
    );
    assert!(key_small.key.stable_key() < key_large.key.stable_key());
    assert_eq!(
        compare_member_priority(&key_small, &key_large, None, None),
        Ordering::Less
    );
}

#[test]
fn criterion_19_manual_primary_overrides_all_automatic_tie_breakers_and_richness() {
    let rich_watch = make_record(
        Ecosystem::AppleHealth,
        "rich-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-12T07:00:00Z",
        "2026-06-12T07:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 300,
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 200,
            distance_meters: Some(7_000.0),
            active_energy_kcal: Some(480.0),
            ..WorkoutMetrics::default()
        },
    );
    let lean_phone = make_record(
        Ecosystem::HealthConnect,
        "lean-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-12T07:01:00Z",
        "2026-06-12T07:41:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Lean Tracker"),
            Some("phone-beta"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(450.0),
            ..WorkoutMetrics::default()
        },
    );

    assert_eq!(
        compare_member_priority(
            &lean_phone,
            &rich_watch,
            Some(&lean_phone.key),
            Some("watch-alpha"),
        ),
        Ordering::Less
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine
        .set_primary_watch(ts("2026-06-01T00:00:00Z"), Some("watch-alpha".to_string()))
        .expect("set policy");
    engine
        .upsert_record(rich_watch.clone())
        .expect("ingest watch");
    engine
        .upsert_record(lean_phone.clone())
        .expect("ingest phone");

    let cid = engine.canonical_workouts()[0].id.clone();
    assert_eq!(engine.canonical_workouts()[0].primary_key, rich_watch.key);

    engine
        .apply_triage_action(TriageAction::SetManualPrimary {
            canonical_id: cid,
            primary_key: lean_phone.key.clone(),
        })
        .expect("set manual primary");

    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.primary_key, lean_phone.key);
    assert_eq!(cw.manual_primary.as_ref(), Some(&lean_phone.key));
    // Primary's active energy (450) wins; missing HR/GPS/distance gap-fill from rich_watch.
    assert_approx(cw.active_energy_kcal.as_ref().expect("energy").value, 450.0);
    assert_eq!(
        cw.distance_meters.as_ref().expect("distance").source_key,
        rich_watch.key
    );
}

#[test]
fn criterion_19_upload_order_invariance_all_6_permutations_for_3_sources() {
    let s1 = make_record(
        Ecosystem::AppleHealth,
        "perm3-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-13T07:00:00Z",
        "2026-06-13T07:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Alpha"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 250,
            avg_hr_bpm: Some(152.0),
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 180,
            ..WorkoutMetrics::default()
        },
    );
    let s2 = make_record(
        Ecosystem::HealthConnect,
        "perm3-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-13T07:01:00Z",
        "2026-06-13T07:41:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_500.0),
            active_energy_kcal: Some(430.0),
            ..WorkoutMetrics::default()
        },
    );
    let s3 = make_record(
        Ecosystem::HearthFit,
        "perm3-hf",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-13T07:00:30Z",
        "2026-06-13T07:40:20Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-beta"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            has_splits: true,
            elevation_gain_meters: Some(115.0),
            has_elevation: true,
            ..WorkoutMetrics::default()
        },
    );

    let perms = generate_permutations(&[s1, s2, s3]);
    assert_eq!(perms.len(), 6);

    let mut baseline: Option<Vec<NormalizedWorkoutView>> = None;
    for perm in perms {
        let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
        for rec in perm {
            engine.upsert_record(rec).expect("upsert");
        }
        assert_eq!(engine.canonical_workouts().len(), 1);
        assert_eq!(engine.canonical_workouts()[0].source_keys.len(), 3);
        let view = normalize_views(engine.canonical_workouts());
        if let Some(ref base) = baseline {
            assert_eq!(&view, base, "3-source permutation diverged");
        } else {
            baseline = Some(view);
        }
    }
}

#[test]
fn criterion_19_upload_order_invariance_all_24_permutations_for_4_sources() {
    let s1 = make_record(
        Ecosystem::AppleHealth,
        "perm4-watch-a",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-14T08:00:00Z",
        "2026-06-14T09:00:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 400,
            avg_hr_bpm: Some(145.0),
            max_hr_bpm: Some(176.0),
            ..WorkoutMetrics::default()
        },
    );
    let s2 = make_record(
        Ecosystem::HealthConnect,
        "perm4-watch-b",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-14T08:01:00Z",
        "2026-06-14T09:01:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Watch B"),
            Some("watch-beta"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 320,
            ..WorkoutMetrics::default()
        },
    );
    let s3 = make_record(
        Ecosystem::AppleHealth,
        "perm4-computer",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-14T08:00:30Z",
        "2026-06-14T09:00:30Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Cycle Computer"),
            Some("head-unit-1"),
            DeviceKind::ConnectedEquipment,
        ),
        WorkoutMetrics {
            distance_meters: Some(28_400.0),
            elevation_gain_meters: Some(340.0),
            has_elevation: true,
            ..WorkoutMetrics::default()
        },
    );
    let s4 = make_record(
        Ecosystem::HearthFit,
        "perm4-hf",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-14T08:02:00Z",
        "2026-06-14T09:01:30Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(710.0),
            has_pause_intervals: true,
            ..WorkoutMetrics::default()
        },
    );

    let perms = generate_permutations(&[s1, s2, s3, s4]);
    assert_eq!(perms.len(), 24);

    let mut baseline: Option<Vec<NormalizedWorkoutView>> = None;
    for perm in perms {
        let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
        engine
            .set_primary_watch(ts("2026-06-01T00:00:00Z"), Some("watch-beta".to_string()))
            .expect("set policy");
        for rec in perm {
            engine.upsert_record(rec).expect("upsert");
        }
        assert_eq!(engine.canonical_workouts().len(), 1);
        assert_eq!(engine.canonical_workouts()[0].source_keys.len(), 4);
        let view = normalize_views(engine.canonical_workouts());
        if let Some(ref base) = baseline {
            assert_eq!(&view, base, "4-source permutation diverged");
        } else {
            baseline = Some(view);
        }
    }
}

// ============================================================================
// Acceptance Criterion 20: Totals & Gap-Fill Attribution
// ============================================================================

#[test]
fn criterion_20_merged_group_counted_once_in_daily_totals() {
    let watch = make_record(
        Ecosystem::AppleHealth,
        "tot-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T07:00:00Z",
        "2026-06-15T07:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 180,
            distance_meters: Some(5_000.0),
            active_energy_kcal: Some(360.0),
            ..WorkoutMetrics::default()
        },
    );
    let phone = make_record(
        Ecosystem::HealthConnect,
        "tot-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-15T07:00:10Z",
        "2026-06-15T07:30:05Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_150.0),
            active_energy_kcal: Some(390.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(watch).expect("ingest watch");
    engine.upsert_record(phone).expect("ingest phone");

    let totals =
        engine.compute_daily_totals(ts("2026-06-15T00:00:00Z"), ts("2026-06-16T00:00:00Z"));
    assert_eq!(totals.workout_count, 1);
    assert_eq!(totals.total_duration_ms, 30 * 60 * 1_000);
    // Primary's values are counted ONCE, never summed (not 10,150 m or 750 kcal).
    assert_approx(totals.total_distance_meters, 5_000.0);
    assert_approx(totals.total_active_energy_kcal, 360.0);
    assert!(!totals.may_include_duplicates);
    assert!(totals.unresolved_triage_ids.is_empty());
}

#[test]
fn criterion_20_gap_fill_attributes_missing_primary_fields_to_next_highest_members() {
    // Watch (score 7): HR series + GPS route, missing distance, active energy, elevation
    let watch = make_record(
        Ecosystem::AppleHealth,
        "gf-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-16T07:00:00Z",
        "2026-06-16T07:45:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 300,
            avg_hr_bpm: Some(155.0),
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 220,
            ..WorkoutMetrics::default()
        },
    );
    // Equipment (score 3): distance + active energy (beats phone's score 2)
    let equip = make_record(
        Ecosystem::HealthConnect,
        "gf-equip",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-16T07:00:30Z",
        "2026-06-16T07:45:20Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Footpod Hub"),
            Some("pod-01"),
            DeviceKind::ConnectedEquipment,
        ),
        WorkoutMetrics {
            distance_meters: Some(8_200.0),
            active_energy_kcal: Some(540.0),
            ..WorkoutMetrics::default()
        },
    );
    // Phone (score 2): active energy (lower priority) + elevation + splits
    let phone = make_record(
        Ecosystem::HearthFit,
        "gf-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-16T07:01:00Z",
        "2026-06-16T07:45:40Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(510.0),
            has_elevation: true,
            elevation_gain_meters: Some(145.0),
            has_splits: true,
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(phone.clone()).expect("ingest phone");
    engine.upsert_record(equip.clone()).expect("ingest equip");
    engine.upsert_record(watch.clone()).expect("ingest watch");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.primary_key, watch.key);
    assert_eq!(cw.primary_source_label, "Watch Pro (watch-alpha)");

    // HR & GPS come from primary (watch)
    let hr = cw.hr_series_count.as_ref().expect("hr_series_count");
    assert_eq!(hr.value, 300);
    assert_eq!(hr.source_key, watch.key);
    assert_eq!(hr.source_label, "Watch Pro (watch-alpha)");

    // Distance & active energy come from next-highest member (equip)
    let dist = cw.distance_meters.as_ref().expect("distance");
    assert_approx(dist.value, 8_200.0);
    assert_eq!(dist.source_key, equip.key);
    assert_eq!(dist.source_label, "Footpod Hub (pod-01)");

    let energy = cw.active_energy_kcal.as_ref().expect("active energy");
    assert_approx(energy.value, 540.0);
    assert_eq!(energy.source_key, equip.key);
    assert_eq!(energy.source_label, "Footpod Hub (pod-01)");

    // Elevation & splits are missing on watch & equip, so they gap-fill from phone
    let elev = cw.elevation_gain_meters.as_ref().expect("elevation");
    assert_approx(elev.value, 145.0);
    assert_eq!(elev.source_key, phone.key);
    assert_eq!(elev.source_label, "Hearth Fit (phone-alpha)");

    let splits = cw.has_splits.as_ref().expect("splits");
    assert!(splits.value);
    assert_eq!(splits.source_key, phone.key);
    assert_eq!(splits.source_label, "Hearth Fit (phone-alpha)");
}

#[test]
fn criterion_20_unresolved_triage_sets_may_include_duplicates_and_lists_ids() {
    // Run + Walk overlapping -> ReviewOnly triage item
    let run = make_record(
        Ecosystem::AppleHealth,
        "tri-run",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-17T08:00:00Z",
        "2026-06-17T08:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_000.0),
            active_energy_kcal: Some(420.0),
            ..WorkoutMetrics::default()
        },
    );
    let walk = make_record(
        Ecosystem::HealthConnect,
        "tri-walk",
        WorkoutSubtype::Walking,
        "2026-06-17T08:01:00Z",
        "2026-06-17T08:41:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Tracker"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_800.0),
            active_energy_kcal: Some(390.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(run.clone()).expect("ingest run");
    engine.upsert_record(walk.clone()).expect("ingest walk");

    let unresolved = engine.unresolved_triage_items();
    assert_eq!(unresolved.len(), 1);
    let triage_id = unresolved[0].id.clone();

    let totals =
        engine.compute_daily_totals(ts("2026-06-17T00:00:00Z"), ts("2026-06-18T00:00:00Z"));
    assert_eq!(totals.workout_count, 2);
    assert!(totals.may_include_duplicates);
    assert_eq!(totals.unresolved_triage_ids, vec![triage_id]);

    // Resolving via KeepSeparate clears duplicate warning.
    engine
        .apply_triage_action(TriageAction::KeepSeparate {
            keys: vec![run.key, walk.key],
        })
        .expect("keep separate");
    let totals_after =
        engine.compute_daily_totals(ts("2026-06-17T00:00:00Z"), ts("2026-06-18T00:00:00Z"));
    assert!(!totals_after.may_include_duplicates);
    assert!(totals_after.unresolved_triage_ids.is_empty());
}

// ============================================================================
// Acceptance Criterion 21: Triage Decisions + SQLite Persistence
// ============================================================================

#[test]
fn criterion_21_merge_set_manual_primary_keep_separate_split_and_undo_preserve_sources() {
    // Part A: Merge + SetManualPrimary + Undo on ReviewOnly pair
    let run = make_record(
        Ecosystem::AppleHealth,
        "act-run",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-18T07:00:00Z",
        "2026-06-18T07:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 180,
            distance_meters: Some(5_000.0),
            ..WorkoutMetrics::default()
        },
    );
    let walk = make_record(
        Ecosystem::HealthConnect,
        "act-walk",
        WorkoutSubtype::Walking,
        "2026-06-18T07:00:30Z",
        "2026-06-18T07:30:30Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone App"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(260.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(run.clone()).expect("ingest run");
    engine.upsert_record(walk.clone()).expect("ingest walk");
    assert_eq!(engine.canonical_workouts().len(), 2);

    // Merge into manual group
    let dec_merge = engine
        .apply_triage_action(TriageAction::Merge {
            keys: vec![run.key.clone(), walk.key.clone()],
            manual_primary: None,
        })
        .expect("merge");
    assert_eq!(engine.canonical_workouts().len(), 1);
    assert!(engine.canonical_workouts()[0].is_manual_group);
    assert_eq!(engine.canonical_workouts()[0].primary_key, run.key);
    assert!(engine.source_record(&run.key).is_some());
    assert!(engine.source_record(&walk.key).is_some());

    // SetManualPrimary to walk
    let cid = engine.canonical_workouts()[0].id.clone();
    let dec_primary = engine
        .apply_triage_action(TriageAction::SetManualPrimary {
            canonical_id: cid.clone(),
            primary_key: walk.key.clone(),
        })
        .expect("set manual primary");
    assert_eq!(engine.canonical_workouts()[0].primary_key, walk.key);

    // Undo SetManualPrimary -> reverts primary to run
    engine
        .apply_triage_action(TriageAction::Undo {
            decision_id: dec_primary,
        })
        .expect("undo primary");
    assert_eq!(engine.canonical_workouts()[0].primary_key, run.key);

    // Undo Merge -> reverts to 2 separate workouts, both source records intact
    engine
        .apply_triage_action(TriageAction::Undo {
            decision_id: dec_merge,
        })
        .expect("undo merge");
    assert_eq!(engine.canonical_workouts().len(), 2);
    assert!(engine.source_record(&run.key).is_some());
    assert!(engine.source_record(&walk.key).is_some());

    // Part B: Auto-merged pair -> Split -> Undo -> KeepSeparate -> Undo
    let auto_a = make_record(
        Ecosystem::AppleHealth,
        "act-auto-a",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-18T12:00:00Z",
        "2026-06-18T12:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 200,
            ..WorkoutMetrics::default()
        },
    );
    let auto_b = make_record(
        Ecosystem::HealthConnect,
        "act-auto-b",
        WorkoutSubtype::CyclingIndoor,
        "2026-06-18T12:00:10Z",
        "2026-06-18T12:40:15Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Trainer App"),
            Some("trainer-1"),
            DeviceKind::ConnectedEquipment,
        ),
        WorkoutMetrics {
            distance_meters: Some(15_000.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine2 = DedupeEngine::new(MemoryStore::new()).expect("engine2 init");
    engine2.upsert_record(auto_a.clone()).expect("ingest a");
    engine2.upsert_record(auto_b.clone()).expect("ingest b");
    assert_eq!(engine2.canonical_workouts().len(), 1);
    let auto_cid = engine2.canonical_workouts()[0].id.clone();

    let dec_split = engine2
        .apply_triage_action(TriageAction::Split {
            canonical_id: auto_cid,
        })
        .expect("split");
    assert_eq!(engine2.canonical_workouts().len(), 2);
    assert!(engine2.source_record(&auto_a.key).is_some());
    assert!(engine2.source_record(&auto_b.key).is_some());

    // Undo split -> re-merges automatically
    engine2
        .apply_triage_action(TriageAction::Undo {
            decision_id: dec_split,
        })
        .expect("undo split");
    assert_eq!(engine2.canonical_workouts().len(), 1);

    // KeepSeparate -> separates them cleanly without deleting source records
    let dec_sep = engine2
        .apply_triage_action(TriageAction::KeepSeparate {
            keys: vec![auto_a.key.clone(), auto_b.key.clone()],
        })
        .expect("keep separate");
    assert_eq!(engine2.canonical_workouts().len(), 2);
    assert!(engine2.unresolved_triage_items().is_empty());
    assert!(engine2.source_record(&auto_a.key).is_some());
    assert!(engine2.source_record(&auto_b.key).is_some());

    // Undo KeepSeparate -> re-merges again
    engine2
        .apply_triage_action(TriageAction::Undo {
            decision_id: dec_sep,
        })
        .expect("undo keep separate");
    assert_eq!(engine2.canonical_workouts().len(), 1);
}

#[test]
fn criterion_21_conflict_with_existing_manual_group_preserves_group_and_creates_triage_item() {
    let rec_a = make_record(
        Ecosystem::AppleHealth,
        "mgc-a",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-19T08:00:00Z",
        "2026-06-19T08:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 240,
            ..WorkoutMetrics::default()
        },
    );
    let rec_b = make_record(
        Ecosystem::HealthConnect,
        "mgc-b",
        WorkoutSubtype::Walking,
        "2026-06-19T08:01:00Z",
        "2026-06-19T08:41:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone B"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_200.0),
            ..WorkoutMetrics::default()
        },
    );
    let rec_c = make_record(
        Ecosystem::HearthFit,
        "mgc-c",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-19T08:00:30Z",
        "2026-06-19T08:40:30Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-beta"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(410.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(rec_a.clone()).expect("ingest a");
    engine.upsert_record(rec_b.clone()).expect("ingest b");
    engine
        .apply_triage_action(TriageAction::Merge {
            keys: vec![rec_a.key.clone(), rec_b.key.clone()],
            manual_primary: Some(rec_a.key.clone()),
        })
        .expect("manual merge a+b");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let manual_cid = engine.canonical_workouts()[0].id.clone();

    // New overlapping record C conflicts with existing manual group {A, B}.
    engine.upsert_record(rec_c.clone()).expect("ingest c");

    // Manual group {A, B} must remain intact and C must NOT silently merge into it.
    assert_eq!(engine.canonical_workouts().len(), 2);
    let mg = engine
        .canonical_workouts()
        .iter()
        .find(|w| w.id == manual_cid)
        .expect("manual group preserved");
    assert!(mg.is_manual_group);
    assert_eq!(mg.source_keys, vec![rec_a.key.clone(), rec_b.key.clone()]);
    assert!(mg.possible_duplicate);

    let c_cw = engine
        .canonical_workouts()
        .iter()
        .find(|w| w.source_keys == vec![rec_c.key.clone()])
        .expect("conflicting record C held separately");
    assert!(c_cw.possible_duplicate);

    let conflict_triage = engine
        .unresolved_triage_items()
        .into_iter()
        .find(|t| t.kind == TriageKind::ManualGroupConflict)
        .expect("ManualGroupConflict triage item created");
    assert!(conflict_triage
        .reasons
        .contains(&TriageReason::ConflictsWithManualGroup));
    assert_eq!(conflict_triage.status, TriageStatus::Unresolved);
}

#[cfg(feature = "sqlite")]
#[test]
fn criterion_21_keep_separate_and_split_persist_across_replay_and_sqlite_restart() {
    let dir = tempfile::tempdir().expect("tempdir");
    let db_path = dir.path().join("dedupe_c21.sqlite");

    // Pair 1 (for Split)
    let split_a = make_record(
        Ecosystem::AppleHealth,
        "sql-split-a",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-20T07:00:00Z",
        "2026-06-20T07:35:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 200,
            ..WorkoutMetrics::default()
        },
    );
    let split_b = make_record(
        Ecosystem::HealthConnect,
        "sql-split-b",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-20T07:00:20Z",
        "2026-06-20T07:35:15Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone B"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_500.0),
            ..WorkoutMetrics::default()
        },
    );

    // Pair 2 (for KeepSeparate)
    let sep_a = make_record(
        Ecosystem::AppleHealth,
        "sql-sep-a",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-20T15:00:00Z",
        "2026-06-20T15:45:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch A"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 260,
            ..WorkoutMetrics::default()
        },
    );
    let sep_b = make_record(
        Ecosystem::HealthConnect,
        "sql-sep-b",
        WorkoutSubtype::CyclingOutdoor,
        "2026-06-20T15:00:15Z",
        "2026-06-20T15:45:10Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone B"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(21_000.0),
            ..WorkoutMetrics::default()
        },
    );

    {
        let store = SqliteStore::open(&db_path).expect("open sqlite");
        let mut engine = DedupeEngine::new(store).expect("engine init");
        engine
            .upsert_record(split_a.clone())
            .expect("ingest split_a");
        engine
            .upsert_record(split_b.clone())
            .expect("ingest split_b");
        engine.upsert_record(sep_a.clone()).expect("ingest sep_a");
        engine.upsert_record(sep_b.clone()).expect("ingest sep_b");

        assert_eq!(engine.canonical_workouts().len(), 2);
        let split_cid = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys.contains(&split_a.key))
            .expect("split group")
            .id
            .clone();

        engine
            .apply_triage_action(TriageAction::Split {
                canonical_id: split_cid,
            })
            .expect("split pair 1");
        engine
            .apply_triage_action(TriageAction::KeepSeparate {
                keys: vec![sep_a.key.clone(), sep_b.key.clone()],
            })
            .expect("keep separate pair 2");

        assert_eq!(engine.canonical_workouts().len(), 4);
    }

    // Reopen from disk and replay bumped-revision uploads -> must NOT merge again.
    {
        let store = SqliteStore::open(&db_path).expect("reopen sqlite");
        let mut engine = DedupeEngine::new(store).expect("reload engine");
        assert_eq!(engine.canonical_workouts().len(), 4);

        for mut rec in [split_a, split_b, sep_a, sep_b] {
            rec.revision = 2;
            rec.metrics.active_energy_kcal = Some(300.0);
            engine.upsert_record(rec).expect("replay bumped revision");
        }
        assert_eq!(
            engine.canonical_workouts().len(),
            4,
            "Split and KeepSeparate overrides must survive SQLite restart and upload replay"
        );
        assert!(engine.unresolved_triage_items().is_empty());
    }
}

#[test]
fn criterion_21_undo_reverts_only_target_decision_and_preserves_later_unrelated_decisions() {
    let build_three_groups = || {
        // Group 1: Auto-matching run pair (will receive Decision 1: KeepSeparate).
        let g1_watch = make_record(
            Ecosystem::AppleHealth,
            "undo-g1-watch",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-25T07:00:00Z",
            "2026-06-25T07:40:00Z",
            attr(
                Ecosystem::AppleHealth,
                Some("Watch Alpha"),
                Some("watch-alpha"),
                DeviceKind::WatchOrWearable,
            ),
            WorkoutMetrics {
                hr_series_count: 240,
                distance_meters: Some(6_400.0),
                ..WorkoutMetrics::default()
            },
        );
        let g1_phone = make_record(
            Ecosystem::HealthConnect,
            "undo-g1-phone",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-25T07:00:20Z",
            "2026-06-25T07:40:15Z",
            attr(
                Ecosystem::HealthConnect,
                Some("Phone Beta"),
                Some("phone-beta"),
                DeviceKind::Phone,
            ),
            WorkoutMetrics {
                distance_meters: Some(6_350.0),
                ..WorkoutMetrics::default()
            },
        );

        // Group 2: Review-only Run + Walk pair (will receive later unrelated Decision 2: Merge).
        let g2_run = make_record(
            Ecosystem::AppleHealth,
            "undo-g2-run",
            WorkoutSubtype::RunningOutdoor,
            "2026-06-25T12:00:00Z",
            "2026-06-25T12:35:00Z",
            attr(
                Ecosystem::AppleHealth,
                Some("Watch Alpha"),
                Some("watch-alpha"),
                DeviceKind::WatchOrWearable,
            ),
            WorkoutMetrics {
                hr_series_count: 210,
                distance_meters: Some(5_000.0),
                ..WorkoutMetrics::default()
            },
        );
        let g2_walk = make_record(
            Ecosystem::HealthConnect,
            "undo-g2-walk",
            WorkoutSubtype::Walking,
            "2026-06-25T12:00:30Z",
            "2026-06-25T12:35:20Z",
            attr(
                Ecosystem::HealthConnect,
                Some("Phone Beta"),
                Some("phone-beta"),
                DeviceKind::Phone,
            ),
            WorkoutMetrics {
                active_energy_kcal: Some(280.0),
                ..WorkoutMetrics::default()
            },
        );

        // Group 3: Auto-matching indoor cycling pair (will receive later unrelated Decision 3: SetManualPrimary).
        let g3_equip = make_record(
            Ecosystem::AppleHealth,
            "undo-g3-equip",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-25T17:00:00Z",
            "2026-06-25T17:45:00Z",
            attr(
                Ecosystem::AppleHealth,
                Some("Trainer Studio"),
                Some("trainer-1"),
                DeviceKind::ConnectedEquipment,
            ),
            WorkoutMetrics {
                hr_series_count: 270,
                distance_meters: Some(18_000.0),
                active_energy_kcal: Some(460.0),
                ..WorkoutMetrics::default()
            },
        );
        let g3_phone = make_record(
            Ecosystem::HealthConnect,
            "undo-g3-phone",
            WorkoutSubtype::CyclingIndoor,
            "2026-06-25T17:00:10Z",
            "2026-06-25T17:45:10Z",
            attr(
                Ecosystem::HealthConnect,
                Some("Phone Beta"),
                Some("phone-beta"),
                DeviceKind::Phone,
            ),
            WorkoutMetrics {
                active_energy_kcal: Some(440.0),
                ..WorkoutMetrics::default()
            },
        );

        (g1_watch, g1_phone, g2_run, g2_walk, g3_equip, g3_phone)
    };

    let assert_post_undo_state = |engine: &DedupeEngine<MemoryStore>,
                                  g1_watch: &SourceWorkoutRecord,
                                  g1_phone: &SourceWorkoutRecord,
                                  g2_run: &SourceWorkoutRecord,
                                  g2_walk: &SourceWorkoutRecord,
                                  g3_equip: &SourceWorkoutRecord,
                                  g3_phone: &SourceWorkoutRecord| {
        assert_eq!(
            engine.canonical_workouts().len(),
            3,
            "Group 1 should re-merge while Group 2 manual merge and Group 3 remain intact"
        );
        assert!(engine.unresolved_triage_items().is_empty());

        // Group 1: Decision 1 (KeepSeparate) was reverted -> auto-merged again.
        let cw1 = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys.contains(&g1_watch.key))
            .expect("group 1 canonical workout");
        assert!(!cw1.is_manual_group);
        assert!(!cw1.possible_duplicate);
        assert_eq!(cw1.source_keys.len(), 2);
        assert!(cw1.source_keys.contains(&g1_phone.key));

        // Group 2: Later unrelated Decision 2 (Merge with manual_primary) survived intact.
        let cw2 = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys.contains(&g2_run.key))
            .expect("group 2 canonical workout");
        assert!(cw2.is_manual_group);
        assert!(!cw2.possible_duplicate);
        assert_eq!(cw2.source_keys.len(), 2);
        assert!(cw2.source_keys.contains(&g2_walk.key));
        assert_eq!(cw2.primary_key, g2_walk.key);
        assert_eq!(cw2.manual_primary.as_ref(), Some(&g2_walk.key));

        // Group 3: Later unrelated Decision 3 (SetManualPrimary) survived intact.
        let cw3 = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys.contains(&g3_equip.key))
            .expect("group 3 canonical workout");
        assert!(!cw3.is_manual_group);
        assert_eq!(cw3.source_keys.len(), 2);
        assert!(cw3.source_keys.contains(&g3_phone.key));
        assert_eq!(cw3.primary_key, g3_phone.key);
        assert_eq!(cw3.manual_primary.as_ref(), Some(&g3_phone.key));
    };

    // Part A (MemoryStore): d1 = KeepSeparate(g1), d2 = Merge(g2), d3 = SetManualPrimary(g3),
    // then Undo(d1) reverts ONLY d1 while preserving d2 and d3.
    {
        let (g1_watch, g1_phone, g2_run, g2_walk, g3_equip, g3_phone) = build_three_groups();
        let mut engine = DedupeEngine::new(MemoryStore::new()).expect("memory engine init");
        for rec in [
            &g1_watch, &g1_phone, &g2_run, &g2_walk, &g3_equip, &g3_phone,
        ] {
            engine.upsert_record(rec.clone()).expect("ingest record");
        }

        // Initially: g1 (1 merged) + g2 (2 separate) + g3 (1 merged) = 4 canonical workouts.
        assert_eq!(engine.canonical_workouts().len(), 4);
        let g3_cid = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys.contains(&g3_equip.key))
            .expect("group 3 canonical")
            .id
            .clone();
        assert_eq!(
            engine
                .canonical_workouts()
                .iter()
                .find(|w| w.id == g3_cid)
                .expect("group 3")
                .primary_key,
            g3_equip.key
        );

        let d1 = engine
            .apply_triage_action(TriageAction::KeepSeparate {
                keys: vec![g1_watch.key.clone(), g1_phone.key.clone()],
            })
            .expect("d1 keep separate on group 1");
        let _d2 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![g2_run.key.clone(), g2_walk.key.clone()],
                manual_primary: Some(g2_walk.key.clone()),
            })
            .expect("d2 merge on group 2");
        let _d3 = engine
            .apply_triage_action(TriageAction::SetManualPrimary {
                canonical_id: g3_cid,
                primary_key: g3_phone.key.clone(),
            })
            .expect("d3 set manual primary on group 3");

        // Before Undo: g1 (2 separate) + g2 (1 merged) + g3 (1 merged) = 4 canonical workouts.
        assert_eq!(engine.canonical_workouts().len(), 4);
        assert!(engine.unresolved_triage_items().is_empty());

        engine
            .apply_triage_action(TriageAction::Undo { decision_id: d1 })
            .expect("undo d1 only");

        assert_post_undo_state(
            &engine, &g1_watch, &g1_phone, &g2_run, &g2_walk, &g3_equip, &g3_phone,
        );
    }

    // Part B (MemoryStore): d1 = Merge(g2), d2 = KeepSeparate(g1), then Undo(d1) reverts ONLY
    // the Merge on g2 while preserving KeepSeparate on g1.
    {
        let (g1_watch, g1_phone, g2_run, g2_walk, _, _) = build_three_groups();
        let mut engine = DedupeEngine::new(MemoryStore::new()).expect("memory engine init");
        for rec in [&g1_watch, &g1_phone, &g2_run, &g2_walk] {
            engine.upsert_record(rec.clone()).expect("ingest record");
        }

        let d1 = engine
            .apply_triage_action(TriageAction::Merge {
                keys: vec![g2_run.key.clone(), g2_walk.key.clone()],
                manual_primary: None,
            })
            .expect("d1 merge on group 2");
        let _d2 = engine
            .apply_triage_action(TriageAction::KeepSeparate {
                keys: vec![g1_watch.key.clone(), g1_phone.key.clone()],
            })
            .expect("d2 keep separate on group 1");

        // Before Undo: g1 (2 separate) + g2 (1 merged) = 3 canonical workouts.
        assert_eq!(engine.canonical_workouts().len(), 3);
        assert!(engine.unresolved_triage_items().is_empty());

        engine
            .apply_triage_action(TriageAction::Undo { decision_id: d1 })
            .expect("undo d1 merge only");

        // After Undo(d1): g2 reverts to 2 separate review workouts (1 unresolved triage item),
        // while g1 stays kept separate (2 separate non-duplicate workouts, NOT in triage).
        assert_eq!(engine.canonical_workouts().len(), 4);
        let g1_a = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys == vec![g1_watch.key.clone()])
            .expect("g1_watch stays separate");
        let g1_b = engine
            .canonical_workouts()
            .iter()
            .find(|w| w.source_keys == vec![g1_phone.key.clone()])
            .expect("g1_phone stays separate");
        assert!(!g1_a.possible_duplicate);
        assert!(!g1_b.possible_duplicate);

        let unresolved = engine.unresolved_triage_items();
        assert_eq!(unresolved.len(), 1);
        assert!(unresolved[0].record_keys.contains(&g2_run.key));
        assert!(unresolved[0].record_keys.contains(&g2_walk.key));
    }

    // Part C (SqliteStore): Verify surgical Undo and survival of later unrelated decisions persist
    // across SqliteStore close/reopen restart and subsequent upload replay.
    #[cfg(feature = "sqlite")]
    {
        let dir = tempfile::tempdir().expect("tempdir for surgical undo sqlite test");
        let db_path = dir.path().join("dedupe_c21_surgical_undo.sqlite");
        let (g1_watch, g1_phone, g2_run, g2_walk, g3_equip, g3_phone) = build_three_groups();

        let d1 = {
            let store = SqliteStore::open(&db_path).expect("open sqlite");
            let mut engine = DedupeEngine::new(store).expect("sqlite engine init");
            for rec in [
                &g1_watch, &g1_phone, &g2_run, &g2_walk, &g3_equip, &g3_phone,
            ] {
                engine.upsert_record(rec.clone()).expect("ingest record");
            }

            let g3_cid = engine
                .canonical_workouts()
                .iter()
                .find(|w| w.source_keys.contains(&g3_equip.key))
                .expect("group 3 canonical")
                .id
                .clone();

            let d1 = engine
                .apply_triage_action(TriageAction::KeepSeparate {
                    keys: vec![g1_watch.key.clone(), g1_phone.key.clone()],
                })
                .expect("d1 keep separate on group 1");
            engine
                .apply_triage_action(TriageAction::Merge {
                    keys: vec![g2_run.key.clone(), g2_walk.key.clone()],
                    manual_primary: Some(g2_walk.key.clone()),
                })
                .expect("d2 merge on group 2");
            engine
                .apply_triage_action(TriageAction::SetManualPrimary {
                    canonical_id: g3_cid,
                    primary_key: g3_phone.key.clone(),
                })
                .expect("d3 set manual primary on group 3");

            engine
                .apply_triage_action(TriageAction::Undo {
                    decision_id: d1.clone(),
                })
                .expect("undo d1 before restart");

            assert_eq!(engine.canonical_workouts().len(), 3);
            assert!(engine.unresolved_triage_items().is_empty());
            d1
        };

        // Close and reopen SqliteStore: verify d1 remains undone while d2 and d3 survive intact.
        {
            let store = SqliteStore::open(&db_path).expect("reopen sqlite");
            let mut engine = DedupeEngine::new(store).expect("reload sqlite engine");

            assert_eq!(engine.canonical_workouts().len(), 3);
            assert!(engine.unresolved_triage_items().is_empty());

            let cw1 = engine
                .canonical_workouts()
                .iter()
                .find(|w| w.source_keys.contains(&g1_watch.key))
                .expect("group 1 merged after restart");
            assert!(!cw1.is_manual_group);
            assert_eq!(cw1.source_keys.len(), 2);
            assert!(cw1.source_keys.contains(&g1_phone.key));

            let cw2 = engine
                .canonical_workouts()
                .iter()
                .find(|w| w.source_keys.contains(&g2_run.key))
                .expect("group 2 manual merge survives restart");
            assert!(cw2.is_manual_group);
            assert_eq!(cw2.source_keys.len(), 2);
            assert!(cw2.source_keys.contains(&g2_walk.key));
            assert_eq!(cw2.primary_key, g2_walk.key);
            assert_eq!(cw2.manual_primary.as_ref(), Some(&g2_walk.key));

            let cw3 = engine
                .canonical_workouts()
                .iter()
                .find(|w| w.source_keys.contains(&g3_equip.key))
                .expect("group 3 manual primary survives restart");
            assert!(!cw3.is_manual_group);
            assert_eq!(cw3.source_keys.len(), 2);
            assert!(cw3.source_keys.contains(&g3_phone.key));
            assert_eq!(cw3.primary_key, g3_phone.key);
            assert_eq!(cw3.manual_primary.as_ref(), Some(&g3_phone.key));

            // Re-undoing d1 after restart must be rejected.
            assert!(
                engine
                    .apply_triage_action(TriageAction::Undo { decision_id: d1 })
                    .is_err(),
                "already-undone decision must remain rejected after SQLite restart"
            );

            // Replaying bumped-revision uploads must preserve d2 and d3 while keeping g1 merged.
            for mut rec in [g1_watch, g1_phone, g2_run, g2_walk, g3_equip, g3_phone] {
                rec.revision = 2;
                engine.upsert_record(rec).expect("replay bumped revision");
            }
            assert_eq!(engine.canonical_workouts().len(), 3);
            assert!(engine.unresolved_triage_items().is_empty());
        }
    }
}

// ============================================================================
// Acceptance Criterion 22: Late Data & Deletions
// ============================================================================

#[test]
fn criterion_22_late_consented_gps_promotes_winner_preserving_id_healthkit_uuid_and_review() {
    // Initially: phone has distance (2) + active energy (1) = 3; watch has HR summary (1) + active energy (1) = 2.
    // Phone starts as primary; late consented GPS route on watch boosts watch to 6 -> watch promoted!
    let mut watch = make_record(
        Ecosystem::AppleHealth,
        "hk-uuid-late-22",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-21T07:00:00Z",
        "2026-06-21T07:35:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            avg_hr_bpm: Some(150.0),
            active_energy_kcal: Some(410.0),
            ..WorkoutMetrics::default()
        },
    );
    watch.healthkit_uuid = Some("HK-UUID-PRESERVED-22".to_string());

    let phone = make_record(
        Ecosystem::HealthConnect,
        "hc-phone-late-22",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-21T07:00:15Z",
        "2026-06-21T07:35:10Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_100.0),
            active_energy_kcal: Some(400.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(watch.clone()).expect("ingest watch");
    engine.upsert_record(phone.clone()).expect("ingest phone");

    assert_eq!(engine.canonical_workouts().len(), 1);
    let cid_before: CanonicalWorkoutId = engine.canonical_workouts()[0].id.clone();
    assert_eq!(engine.canonical_workouts()[0].primary_key, phone.key);
    assert_eq!(
        engine.canonical_workouts()[0].healthkit_uuids,
        vec!["HK-UUID-PRESERVED-22".to_string()]
    );

    engine
        .attach_review(WorkoutReview {
            review_id: "rev-22-late".to_string(),
            linked_canonical_id: Some(cid_before.clone()),
            linked_healthkit_uuid: Some("HK-UUID-PRESERVED-22".to_string()),
            effort: Some(7),
            focus: Some("Tempo".to_string()),
            notes: Some("Felt steady".to_string()),
        })
        .expect("attach review");

    let cid_after = engine
        .attach_late_data(
            &watch.key,
            LateDataPatch {
                gps_route_completed: Some(true),
                gps_route_consent: Some(true),
                gps_route_points: Some(210),
                gps_route_revision: Some(1),
                gps_route_hash: Some("gps-hash-22".to_string()),
                ..LateDataPatch::default()
            },
        )
        .expect("attach late GPS route");

    assert_eq!(cid_after, cid_before);
    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.id, cid_before);
    assert_eq!(cw.primary_key, watch.key);
    assert_eq!(cw.richness_breakdown.total, 6);
    assert_eq!(cw.healthkit_uuids, vec!["HK-UUID-PRESERVED-22".to_string()]);
    assert_eq!(cw.attached_reviews.len(), 1);
    assert_eq!(cw.attached_reviews[0].review_id, "rev-22-late");
}

#[test]
fn criterion_22_deleting_primary_recomputes_winner_preserving_id_and_reviews() {
    let watch = make_record(
        Ecosystem::AppleHealth,
        "del-prim-watch",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-22T07:00:00Z",
        "2026-06-22T07:40:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 240,
            gps_route_completed: true,
            gps_route_consent: true,
            gps_route_points: 180,
            ..WorkoutMetrics::default()
        },
    );
    let phone = make_record(
        Ecosystem::HealthConnect,
        "del-prim-phone",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-22T07:00:20Z",
        "2026-06-22T07:40:10Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Phone Run"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            distance_meters: Some(6_800.0),
            active_energy_kcal: Some(460.0),
            ..WorkoutMetrics::default()
        },
    );
    let tracker = make_record(
        Ecosystem::HearthFit,
        "del-prim-hf",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-22T07:00:30Z",
        "2026-06-22T07:40:20Z",
        attr(
            Ecosystem::HearthFit,
            Some("Hearth Fit"),
            Some("phone-beta"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(440.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(watch.clone()).expect("ingest watch");
    engine.upsert_record(phone.clone()).expect("ingest phone");
    engine
        .upsert_record(tracker.clone())
        .expect("ingest tracker");

    let cid = engine.canonical_workouts()[0].id.clone();
    assert_eq!(engine.canonical_workouts()[0].primary_key, watch.key);

    engine
        .attach_review(WorkoutReview {
            review_id: "rev-del-primary".to_string(),
            linked_canonical_id: Some(cid.clone()),
            linked_healthkit_uuid: None,
            effort: Some(8),
            focus: Some("Endurance".to_string()),
            notes: None,
        })
        .expect("attach review");

    let outcome = engine
        .delete_source_record(&watch.key, ts("2026-06-22T08:00:00Z"), 2)
        .expect("delete primary watch");

    assert_eq!(
        outcome,
        DeleteOutcome::GroupRecomputed {
            canonical_id: cid.clone(),
            new_primary: phone.key.clone(),
        }
    );
    assert_eq!(engine.canonical_workouts().len(), 1);
    let cw = &engine.canonical_workouts()[0];
    assert_eq!(cw.id, cid);
    assert_eq!(cw.primary_key, phone.key);
    assert_eq!(cw.source_keys, vec![phone.key, tracker.key]);
    assert_eq!(cw.attached_reviews.len(), 1);
    assert_eq!(cw.attached_reviews[0].review_id, "rev-del-primary");
}

#[test]
fn criterion_22_deleting_all_sources_tombstones_and_retains_orphaned_review_lifecycle() {
    let mut rec = make_record(
        Ecosystem::AppleHealth,
        "del-all-1",
        WorkoutSubtype::TraditionalStrength,
        "2026-06-23T08:00:00Z",
        "2026-06-23T08:45:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            hr_series_count: 150,
            active_energy_kcal: Some(290.0),
            ..WorkoutMetrics::default()
        },
    );
    rec.healthkit_uuid = Some("HK-DEL-ALL-1".to_string());

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(rec.clone()).expect("ingest");
    let cid = engine.canonical_workouts()[0].id.clone();

    engine
        .attach_review(WorkoutReview {
            review_id: "rev-keep".to_string(),
            linked_canonical_id: Some(cid.clone()),
            linked_healthkit_uuid: Some("HK-DEL-ALL-1".to_string()),
            effort: Some(9),
            focus: Some("Heavy".to_string()),
            notes: Some("Keep privately".to_string()),
        })
        .expect("attach rev-keep");
    engine
        .attach_review(WorkoutReview {
            review_id: "rev-drop".to_string(),
            linked_canonical_id: Some(cid.clone()),
            linked_healthkit_uuid: None,
            effort: Some(5),
            focus: None,
            notes: Some("Delete when asked".to_string()),
        })
        .expect("attach rev-drop");

    let outcome = engine
        .delete_source_record(&rec.key, ts("2026-06-23T09:00:00Z"), 2)
        .expect("delete only source");

    match outcome {
        DeleteOutcome::CanonicalRemoved {
            canonical_id,
            mut orphaned_review_ids,
        } => {
            assert_eq!(canonical_id, cid);
            orphaned_review_ids.sort();
            assert_eq!(
                orphaned_review_ids,
                vec!["rev-drop".to_string(), "rev-keep".to_string()]
            );
        }
        other => panic!("expected CanonicalRemoved, got {other:?}"),
    }

    assert!(engine.canonical_workouts().is_empty());
    assert_eq!(engine.orphaned_reviews().len(), 2);
    for orph in engine.orphaned_reviews() {
        assert_eq!(orph.status, OrphanedReviewStatus::PromptKeepOrDelete);
    }

    // Delayed retry must NOT resurrect tombstoned record.
    let mut delayed = rec.clone();
    delayed.revision = 5;
    let retry_outcome = engine.upsert_record(delayed).expect("delayed retry");
    assert_eq!(
        retry_outcome,
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: false
        }
    );
    assert!(engine.canonical_workouts().is_empty());

    // Delayed retry with contains_new_user_edit records a conflict without resurrecting.
    let mut edited_retry = rec.clone();
    edited_retry.revision = 6;
    edited_retry.contains_new_user_edit = true;
    let conflict_outcome = engine
        .upsert_record(edited_retry)
        .expect("edited delayed retry");
    assert_eq!(
        conflict_outcome,
        IngestOutcome::BlockedByTombstone {
            conflict_recorded: true
        }
    );
    assert_eq!(engine.conflicts().len(), 1);
    assert!(engine.canonical_workouts().is_empty());

    // Late data attachment on tombstoned record is rejected.
    let late_err = engine
        .attach_late_data(
            &rec.key,
            LateDataPatch {
                hr_series_count: Some(200),
                ..LateDataPatch::default()
            },
        )
        .expect_err("late data on tombstoned record must fail");
    assert_eq!(late_err, DedupeError::BlockedByTombstone(rec.key));

    // Resolve orphaned reviews: keep one privately, delete the other.
    engine
        .resolve_orphaned_review("rev-keep", true)
        .expect("keep rev-keep");
    engine
        .resolve_orphaned_review("rev-drop", false)
        .expect("delete rev-drop");

    assert_eq!(engine.orphaned_reviews().len(), 1);
    assert_eq!(engine.orphaned_reviews()[0].review.review_id, "rev-keep");
    assert_eq!(
        engine.orphaned_reviews()[0].status,
        OrphanedReviewStatus::KeptPrivately
    );
}

#[test]
fn criterion_22_empty_sync_batch_and_permission_revoked_delete_nothing() {
    let rec_a = make_record(
        Ecosystem::AppleHealth,
        "keep-alive-a",
        WorkoutSubtype::RunningOutdoor,
        "2026-06-24T07:00:00Z",
        "2026-06-24T07:30:00Z",
        attr(
            Ecosystem::AppleHealth,
            Some("Watch Pro"),
            Some("watch-alpha"),
            DeviceKind::WatchOrWearable,
        ),
        WorkoutMetrics {
            distance_meters: Some(5_000.0),
            ..WorkoutMetrics::default()
        },
    );
    let rec_b = make_record(
        Ecosystem::HealthConnect,
        "keep-alive-b",
        WorkoutSubtype::Yoga,
        "2026-06-24T18:00:00Z",
        "2026-06-24T18:45:00Z",
        attr(
            Ecosystem::HealthConnect,
            Some("Yoga Studio"),
            Some("phone-alpha"),
            DeviceKind::Phone,
        ),
        WorkoutMetrics {
            active_energy_kcal: Some(160.0),
            ..WorkoutMetrics::default()
        },
    );

    let mut engine = DedupeEngine::new(MemoryStore::new()).expect("engine init");
    engine.upsert_record(rec_a.clone()).expect("ingest a");
    engine.upsert_record(rec_b.clone()).expect("ingest b");
    assert_eq!(engine.canonical_workouts().len(), 2);

    // Empty SyncBatch must delete nothing.
    let empty_report = engine
        .ingest_sync_batch(SyncBatch {
            batch_id: Some("batch-empty-1".to_string()),
            ecosystem: Some(Ecosystem::AppleHealth),
            records: Vec::new(),
            permission_revoked: false,
            explicit_deletions: Vec::new(),
        })
        .expect("ingest empty batch");
    assert_eq!(empty_report.deletions_applied, 0);
    assert_eq!(engine.canonical_workouts().len(), 2);
    assert!(engine.source_record(&rec_a.key).is_some());
    assert!(engine.source_record(&rec_b.key).is_some());

    // Permission-revoked SyncBatch must delete nothing.
    let revoked_report = engine
        .ingest_sync_batch(SyncBatch {
            batch_id: Some("batch-revoked-1".to_string()),
            ecosystem: Some(Ecosystem::HealthConnect),
            records: Vec::new(),
            permission_revoked: true,
            explicit_deletions: Vec::new(),
        })
        .expect("ingest revoked batch");
    assert_eq!(revoked_report.deletions_applied, 0);
    assert_eq!(engine.canonical_workouts().len(), 2);
    assert!(engine.source_record(&rec_a.key).is_some());
    assert!(engine.source_record(&rec_b.key).is_some());
}
