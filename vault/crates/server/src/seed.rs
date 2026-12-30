use anyhow::Result;
use chrono::Utc;
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::{sha256_hex, E2eeKeypair};
use pulsebridge_core::types::{DeviceTier, Ecosystem, GpsPoint, HrSamplePoint, MetricType, RouteStatus};
use pulsebridge_reconcile::engine::{
    PushActivitySample, PushBatchRequest, PushWorkout, SyncEngine,
};
use rusqlite::params;

/// Seeds the canonical Wednesday, December 30, 2026 demo dataset covering all 3 user scenarios
/// (Scenario 1: Pixel+Fitbit midday switch -> Apple Health & Hearth Fit; Scenario 2: Apple Watch -> Google Health;
/// Scenario 3: Simultaneous dual-wear Morning Sprint Intervals + 10:15-10:30 minute-by-minute walk).
pub fn seed_canonical_scenario(db: &mut Database) -> Result<()> {
    let existing_workouts: i64 = db
        .conn()
        .query_row("SELECT count(*) FROM raw_workouts", [], |r| r.get(0))?;
    if existing_workouts > 0 {
        return Ok(());
    }

    let now = Utc::now().to_rfc3339();
    let ios_kp = E2eeKeypair::generate();
    let and_kp = E2eeKeypair::generate();

    // Register devices
    db.conn().execute(
        "INSERT OR REPLACE INTO devices (id, ecosystem, device_tier, display_name, watch_name, api_token_hash, e2ee_public_key_hex, last_ack_at, created_at)
         VALUES
           ('iphone_duo','ios','phone','iPhone Duo','Apple Watch Ultra 3',?1,?2,'2026-12-30T20:40:00Z',?5),
           ('pixel_phone','android','phone','Google Pixel','Fitbit Air',?3,?4,'2026-12-30T20:38:00Z',?5)",
        params![
            sha256_hex(b"demo-ios-token"),
            ios_kp.public_hex(),
            sha256_hex(b"demo-android-token"),
            and_kp.public_hex(),
            now
        ],
    )?;

    // Immutable policy history: Policy v1 (Fitbit Air, Dec 14) -> Policy v2 (Apple Watch Ultra 3, Dec 28)
    db.conn().execute("DELETE FROM policy_versions", [])?;
    db.conn().execute(
        "INSERT INTO policy_versions (version, primary_watch_id, effective_from, created_at, note)
         VALUES
           (1, 'fitbit_air', '2026-12-14T06:00:00Z', '2026-12-14T06:00:00Z', 'Initial Fitbit Air test week'),
           (2, 'apple_watch_ultra_3', '2026-12-28T06:00:00Z', '2026-12-28T06:00:00Z', 'Primary watch set to Apple Watch Ultra 3')",
        [],
    )?;

    // 1 Hz sprint HR & synthetic park GPS points
    let (apple_hr, fitbit_hr, _) = pulsebridge_compare::canonical_sprint_hr_fixture();
    let apple_hr_pts: Vec<HrSamplePoint> = apple_hr
        .iter()
        .enumerate()
        .filter_map(|(i, v)| v.map(|bpm| HrSamplePoint { offset_sec: i as i64, bpm }))
        .collect();
    let fitbit_hr_pts: Vec<HrSamplePoint> = fitbit_hr
        .iter()
        .enumerate()
        .filter_map(|(i, v)| v.map(|bpm| HrSamplePoint { offset_sec: i as i64, bpm }))
        .collect();

    let mut apple_gps = Vec::new();
    let mut fitbit_gps = Vec::new();
    for k in 0..80 {
        let theta = (k as f64 / 80.0) * std::f64::consts::TAU * 2.0;
        let lat = 41.8800 + 0.0022 * theta.sin();
        let lon = -87.6300 + 0.0045 * theta.cos();
        apple_gps.push(GpsPoint {
            offset_sec: (k as f64) * 31.6,
            lat,
            lon,
            alt_m: Some(182.0 + 3.5 * theta.sin()),
            horiz_acc_m: Some(4.0),
            speed_mps: Some(3.18),
        });
        fitbit_gps.push(GpsPoint {
            offset_sec: (k as f64) * 31.6,
            lat: lat + 0.00003 * (theta * 1.5).cos(),
            lon: lon + 0.00004 * (theta * 1.2).sin(),
            alt_m: Some(181.2 + 3.2 * theta.sin()),
            horiz_acc_m: Some(5.2),
            speed_mps: Some(3.23),
        });
    }

    // Dual-wear minute-by-minute walk samples (10:15-10:30 CST = 16:15-16:30 UTC)
    let walk_apple_steps: [i64; 15] = [82, 92, 96, 98, 95, 100, 102, 97, 94, 99, 101, 96, 93, 91, 84];
    let walk_fitbit_steps: [i64; 15] = [79, 90, 94, 95, 93, 98, 99, 95, 92, 97, 98, 95, 91, 88, 82];

    let mut ios_samples = vec![
        // Morning Sprint steps (07:12-07:54 CST = 13:12-13:54 UTC): 6,140
        PushActivitySample {
            origin_record_id: "hk-steps-sprint".to_string(),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: "2026-12-30T13:12:00Z".to_string(),
            end_time: "2026-12-30T13:54:15Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: Some(6140),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        },
        // Uncovered morning Apple Watch steps (07:55-10:15 CST & 10:30-12:00 CST): 240 + 160 = 400
        PushActivitySample {
            origin_record_id: "hk-steps-am-1".to_string(),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: "2026-12-30T13:55:00Z".to_string(),
            end_time: "2026-12-30T16:15:00Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: Some(240),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        },
        PushActivitySample {
            origin_record_id: "hk-steps-am-2".to_string(),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: "2026-12-30T16:30:00Z".to_string(),
            end_time: "2026-12-30T18:00:00Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: Some(160),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        },
        // Active energy for walk (118 kcal) + run (584 kcal) = 702 kcal
        PushActivitySample {
            origin_record_id: "hk-kcal-walk".to_string(),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::ActiveCaloriesKcal,
            start_time: "2026-12-30T16:15:00Z".to_string(),
            end_time: "2026-12-30T16:30:00Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: None,
            real_value: Some(118.0),
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        },
    ];

    let mut and_samples = vec![
        // Afternoon Fitbit Air gap-fill (12:15-14:35 CST = 18:15-20:35 UTC): 3,460 steps
        PushActivitySample {
            origin_record_id: "hc-steps-pm".to_string(),
            device_id: "fitbit_air".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: "2026-12-30T18:15:00Z".to_string(),
            end_time: "2026-12-30T20:35:00Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: Some(3460),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        },
    ];

    for (m, (&as_val, &fs_val)) in walk_apple_steps
        .iter()
        .zip(walk_fitbit_steps.iter())
        .enumerate()
    {
        let mm = 15 + m;
        let next_mm = 16 + m;
        let st = format!("2026-12-30T16:{mm:02}:00Z");
        let et = format!("2026-12-30T16:{next_mm:02}:00Z");
        ios_samples.push(PushActivitySample {
            origin_record_id: format!("hk-walk-min-{m:02}"),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: st.clone(),
            end_time: et.clone(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: Some(as_val),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        });
        and_samples.push(PushActivitySample {
            origin_record_id: format!("hc-walk-min-{m:02}"),
            device_id: "fitbit_air".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: st,
            end_time: et,
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            tz_name: Some("America/Chicago".to_string()),
            int_value: Some(fs_val),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        });
    }

    // Push iOS batch (Morning Sprint Intervals, Yesterday Tempo Run, Yesterday Evening Run)
    let ios_batch = PushBatchRequest {
        batch_id: "seed-ios-001".to_string(),
        pushed_at: "2026-12-30T20:40:00Z".to_string(),
        activity_samples: ios_samples,
        workouts: vec![
            PushWorkout {
                origin_record_id: "hk-sprint-20261230".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                raw_activity_type: "running".to_string(),
                is_indoor: false,
                title: "Morning Sprint Intervals".to_string(),
                start_time: "2026-12-30T13:12:00Z".to_string(),
                end_time: "2026-12-30T13:54:15Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 2535,
                active_duration_sec: 2535,
                reported_distance_m: Some(8050.0),
                gps_distance_m: Some(8010.0),
                active_calories_kcal: Some(584.0),
                total_calories_kcal: None,
                avg_hr_bpm: Some(152.0),
                max_hr_bpm: Some(186.0),
                elevation_gain_m: Some(42.0),
                route_status: RouteStatus::Complete,
                route_revision: 1,
                source_revision: 1,
                hr_samples: apple_hr_pts,
                gps_points: apple_gps,
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
            PushWorkout {
                origin_record_id: "hk-tempo-20261229".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                raw_activity_type: "running".to_string(),
                is_indoor: false,
                title: "Tempo Run".to_string(),
                start_time: "2026-12-29T13:30:00Z".to_string(),
                end_time: "2026-12-29T14:08:40Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 2320,
                active_duration_sec: 2320,
                reported_distance_m: Some(7420.0),
                gps_distance_m: Some(7390.0),
                active_calories_kcal: Some(518.0),
                total_calories_kcal: None,
                avg_hr_bpm: Some(158.0),
                max_hr_bpm: Some(176.0),
                elevation_gain_m: Some(36.0),
                route_status: RouteStatus::Complete,
                route_revision: 1,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
            PushWorkout {
                origin_record_id: "hk-evening-run-20261229".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                raw_activity_type: "running".to_string(),
                is_indoor: false,
                title: "Evening Endurance Run".to_string(),
                start_time: "2026-12-30T00:24:00Z".to_string(), // Dec 29 18:24 CST
                end_time: "2026-12-30T01:16:00Z".to_string(),   // Dec 29 19:16 CST (52m)
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 3120,
                active_duration_sec: 3120,
                reported_distance_m: Some(9200.0),
                gps_distance_m: Some(9160.0),
                active_calories_kcal: Some(645.0),
                total_calories_kcal: None,
                avg_hr_bpm: Some(149.0),
                max_hr_bpm: Some(171.0),
                elevation_gain_m: Some(48.0),
                route_status: RouteStatus::Complete,
                route_revision: 1,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
        ],
        deletions: vec![],
    };
    SyncEngine::push_batch(db, "iphone_duo", Ecosystem::Ios, &ios_batch)?;

    // Push Android batch (Dual Sprint, Lunch Walk pending GPS, Upper Body Strength, Evening Cooldown Walk)
    let and_batch = PushBatchRequest {
        batch_id: "seed-and-001".to_string(),
        pushed_at: "2026-12-30T20:38:00Z".to_string(),
        activity_samples: and_samples,
        workouts: vec![
            PushWorkout {
                origin_record_id: "hc-sprint-20261230".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                is_indoor: false,
                title: "Morning Sprint Intervals".to_string(),
                start_time: "2026-12-30T13:12:04Z".to_string(),
                end_time: "2026-12-30T13:54:19Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 2535,
                active_duration_sec: 2535,
                reported_distance_m: Some(8190.0),
                gps_distance_m: Some(8120.0),
                active_calories_kcal: None, // Honest H1/M7: Google Health reports total calories only
                total_calories_kcal: Some(642.0),
                avg_hr_bpm: Some(150.0),
                max_hr_bpm: Some(181.0),
                elevation_gain_m: Some(39.0),
                route_status: RouteStatus::Complete,
                route_revision: 1,
                source_revision: 1,
                hr_samples: fitbit_hr_pts,
                gps_points: fitbit_gps,
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
            PushWorkout {
                origin_record_id: "hc-lunch-walk-20261230".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                is_indoor: false,
                title: "Lunch Neighborhood Walk".to_string(),
                start_time: "2026-12-30T18:20:00Z".to_string(), // 12:20 CST
                end_time: "2026-12-30T18:48:00Z".to_string(),   // 12:48 CST
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 1680,
                active_duration_sec: 1680,
                reported_distance_m: Some(2140.0),
                gps_distance_m: None,
                active_calories_kcal: None,
                total_calories_kcal: Some(156.0),
                avg_hr_bpm: Some(106.0),
                max_hr_bpm: Some(118.0),
                elevation_gain_m: None,
                route_status: RouteStatus::PendingForegroundConsent,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
            PushWorkout {
                origin_record_id: "hc-strength-20261229".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_WEIGHTLIFTING".to_string(),
                is_indoor: true,
                title: "Upper Body Strength".to_string(),
                start_time: "2026-12-29T22:05:00Z".to_string(), // Dec 29 16:05 CST (distinct from Evening Endurance Run)
                end_time: "2026-12-29T22:53:00Z".to_string(),   // Dec 29 16:53 CST
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 2880,
                active_duration_sec: 2880,
                reported_distance_m: None,
                gps_distance_m: None,
                active_calories_kcal: None,
                total_calories_kcal: Some(285.0),
                avg_hr_bpm: Some(132.0),
                max_hr_bpm: Some(165.0),
                elevation_gain_m: None,
                route_status: RouteStatus::None,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
            PushWorkout {
                origin_record_id: "hc-cooldown-20261229".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                is_indoor: false,
                title: "Evening Cooldown Walk".to_string(),
                start_time: "2026-12-30T01:02:00Z".to_string(), // Dec 29 19:02 CST
                end_time: "2026-12-30T01:16:00Z".to_string(),   // Dec 29 19:16 CST (14m inside 52m run!)
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 840,
                active_duration_sec: 840,
                reported_distance_m: Some(1120.0),
                gps_distance_m: None,
                active_calories_kcal: None,
                total_calories_kcal: Some(68.0),
                avg_hr_bpm: Some(102.0),
                max_hr_bpm: Some(112.0),
                elevation_gain_m: None,
                route_status: RouteStatus::None,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
                originating_app: None,
                device_kind: Some("watch_or_wearable".to_string()),
            },
        ],
        deletions: vec![],
    };
    SyncEngine::push_batch(db, "pixel_phone", Ecosystem::Android, &and_batch)?;

    db.append_audit(
        "ok",
        "sync",
        "Google Pixel ACK · Fitbit Air +3,460 steps · Gap-filled to Apple Health",
    )?;
    db.append_audit(
        "ok",
        "sync",
        "iPhone Duo reconciliation · Apple Watch +400 uncovered steps · Gap-filled to Health Connect · 7,560 dual-wear steps suppressed",
    )?;
    db.append_audit(
        "warn",
        "route",
        "Lunch Neighborhood Walk synced to Apple Health · GPS route awaiting foreground approval on Pixel",
    )?;
    Ok(())
}
