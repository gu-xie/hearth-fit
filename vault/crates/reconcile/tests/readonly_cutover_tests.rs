use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::types::{DeviceTier, Ecosystem, GpsPoint, MetricType, RouteStatus};
use pulsebridge_reconcile::cutover::{
    enforce_readonly_cutover, lookup_mirrored_canonical_id, read_cutover_status,
    BLOCKED_OUTBOX_ACK_MARKER, READONLY_CUTOVER_VERSION,
};
use pulsebridge_reconcile::engine::{
    snapshot_sync_targets, AckRequest, ComponentAck, OutboxAckItem, PushActivitySample,
    PushBatchRequest, PushDeletion, PushWorkout, RouteAttachRequest, SyncEngine,
};
use rusqlite::params;

fn make_workout(
    origin_id: &str,
    device_id: &str,
    raw_type: &str,
    title: &str,
    start: &str,
    end: &str,
    route_status: RouteStatus,
) -> PushWorkout {
    let dur = (chrono::DateTime::parse_from_rfc3339(end).unwrap().timestamp()
        - chrono::DateTime::parse_from_rfc3339(start).unwrap().timestamp())
    .max(1);
    PushWorkout {
        origin_record_id: origin_id.to_string(),
        device_id: device_id.to_string(),
        raw_activity_type: raw_type.to_string(),
        is_indoor: false,
        title: title.to_string(),
        start_time: start.to_string(),
        end_time: end.to_string(),
        start_zone_offset_sec: -21600,
        end_zone_offset_sec: -21600,
        elapsed_duration_sec: dur,
        active_duration_sec: dur,
        reported_distance_m: Some(4200.0),
        gps_distance_m: None,
        active_calories_kcal: Some(320.0),
        total_calories_kcal: Some(360.0),
        avg_hr_bpm: Some(144.0),
        max_hr_bpm: Some(172.0),
        elevation_gain_m: Some(25.0),
        route_status,
        route_revision: if route_status == RouteStatus::Complete { 1 } else { 0 },
        source_revision: 1,
        hr_samples: vec![],
        gps_points: vec![],
        pause_intervals: vec![],
        originating_app: None,
        device_kind: None,
    }
}

#[test]
fn fresh_install_cutover_is_idempotent_and_emits_zero_outbound_ops() {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([0x11u8; 32])).unwrap();

    let first = enforce_readonly_cutover(&mut db).unwrap();
    assert_eq!(first.outbound_health_writes, "disabled");
    assert_eq!(first.cutover_version, READONLY_CUTOVER_VERSION);
    assert!(!first.already_enforced);
    assert_eq!(first.newly_blocked_outbox_ops, 0);
    assert_eq!(first.blocked_legacy_outbox_ops, 0);
    assert_eq!(first.preserved_mirror_components, 0);
    assert_eq!(first.preserved_sync_targets, 0);

    let second = enforce_readonly_cutover(&mut db).unwrap();
    assert!(second.already_enforced);
    assert_eq!(second.newly_blocked_outbox_ops, 0);

    // Push workouts + steps from both ecosystems -> pairing and canonical_intervals still compute,
    // while ZERO rows are ever inserted into sync_targets, mirror_components, or sync_outbox.
    let push_ios = SyncEngine::push_batch(
        &mut db,
        "iphone_duo",
        Ecosystem::Ios,
        &PushBatchRequest {
            batch_id: "fresh-ios-1".to_string(),
            pushed_at: "2026-12-30T15:00:00Z".to_string(),
            activity_samples: vec![PushActivitySample {
                origin_record_id: "hk-steps-fresh".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: "2026-12-30T14:00:00Z".to_string(),
                end_time: "2026-12-30T14:15:00Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                tz_name: Some("America/Chicago".to_string()),
                int_value: Some(1250),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            }],
            workouts: vec![make_workout(
                "hk-fresh-run",
                "apple_watch_ultra_3",
                "running",
                "Fresh Morning Run",
                "2026-12-30T13:00:00Z",
                "2026-12-30T13:30:00Z",
                RouteStatus::Complete,
            )],
            deletions: vec![],
        },
    )
    .unwrap();
    assert_eq!(push_ios.accepted_samples, 1);
    assert_eq!(push_ios.accepted_workouts, 1);
    assert_eq!(push_ios.collapsed_mirrors, 0);
    assert!(!push_ios.has_outbound_changes);

    let push_and = SyncEngine::push_batch(
        &mut db,
        "pixel_phone",
        Ecosystem::Android,
        &PushBatchRequest {
            batch_id: "fresh-and-1".to_string(),
            pushed_at: "2026-12-30T15:05:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![
                make_workout(
                    "hc-fresh-run",
                    "fitbit_air",
                    "EXERCISE_TYPE_RUNNING",
                    "Fresh Morning Run",
                    "2026-12-30T13:00:05Z",
                    "2026-12-30T13:30:02Z",
                    RouteStatus::PendingForegroundConsent,
                ),
                make_workout(
                    "hc-solo-walk",
                    "fitbit_air",
                    "EXERCISE_TYPE_WALKING",
                    "Solo Walk",
                    "2026-12-30T16:00:00Z",
                    "2026-12-30T16:20:00Z",
                    RouteStatus::PendingForegroundConsent,
                ),
            ],
            deletions: vec![],
        },
    )
    .unwrap();
    assert_eq!(push_and.active_pairs, 1);
    assert!(!push_and.has_outbound_changes);

    // Stage-2 route attachment persists GPS in workout_streams without emitting route outbox ops.
    let route_res = SyncEngine::attach_route(
        &mut db,
        Ecosystem::Android,
        "hc-solo-walk",
        &RouteAttachRequest {
            route_revision: 1,
            gps_points: vec![
                GpsPoint {
                    offset_sec: 0.0,
                    lat: 41.881,
                    lon: -87.632,
                    alt_m: Some(180.0),
                    horiz_acc_m: Some(4.0),
                    speed_mps: Some(1.5),
                },
                GpsPoint {
                    offset_sec: 120.0,
                    lat: 41.883,
                    lon: -87.630,
                    alt_m: Some(182.0),
                    horiz_acc_m: Some(4.0),
                    speed_mps: Some(1.6),
                },
            ],
            elevation_gain_m: Some(14.0),
        },
    )
    .unwrap();
    assert_eq!(route_res.emitted_route_outbox_seq, None);

    let stored_gps: String = db
        .conn()
        .query_row(
            "SELECT gps_points_json FROM workout_streams WHERE workout_id = ?1",
            [&route_res.workout_id],
            |r| r.get(0),
        )
        .unwrap();
    assert!(stored_gps.contains("41.881"));

    // Pull outbox is strictly empty on both ecosystems, and sync_outbox / sync_targets remain empty.
    for eco in [Ecosystem::Ios, Ecosystem::Android] {
        let pull = SyncEngine::pull_outbox(&db, eco, 0, 100, 1_000_000).unwrap();
        assert!(pull.operations.is_empty());
        assert!(!pull.has_more);
        assert_eq!(pull.next_seq, 0);
    }

    let outbox_count: i64 = db
        .conn()
        .query_row("SELECT count(*) FROM sync_outbox", [], |r| r.get(0))
        .unwrap();
    let targets_count: i64 = db
        .conn()
        .query_row("SELECT count(*) FROM sync_targets", [], |r| r.get(0))
        .unwrap();
    let canonical_steps: i64 = db
        .conn()
        .query_row(
            "SELECT COALESCE(SUM(int_value), 0) FROM canonical_intervals WHERE metric_type = 'steps'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(outbox_count, 0);
    assert_eq!(targets_count, 0);
    assert_eq!(canonical_steps, 1250);
}

#[test]
fn upgrade_blocks_queued_upserts_and_retractions_preserves_mirrors_and_collapses_rereads() {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([0x22u8; 32])).unwrap();
    let now = "2026-12-29T20:00:00Z";

    // Seed a realistic pre-cutover v0.2.0 database:
    // - Original Android strength workout mirrored to Apple Health (`HK-MIRROR-STRENGTH-1`)
    // - Original iOS HR interval mirrored to Health Connect (`hc-mirror-hr-1`)
    // - Pending queued `upsert` AND pending queued `retract` rows in `sync_outbox` (`acked_at IS NULL`)
    db.conn()
        .execute(
            "INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                is_indoor, title, start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                elapsed_duration_sec, active_duration_sec, reported_distance_m, gps_distance_m,
                active_calories_kcal, total_calories_kcal, avg_hr_bpm, max_hr_bpm, elevation_gain_m,
                route_status, route_revision, source_route_revision, sync_version, source_revision, is_deleted, ingested_at
             ) VALUES (
                'w_orig_strength', 'android', 'hc-orig-strength-1', 'fitbit_air',
                'EXERCISE_TYPE_WEIGHTLIFTING', 'strength_traditional', 1, 'Upper Body Strength',
                '2026-12-29T18:00:00Z', '2026-12-29T18:48:00Z', -21600, -21600,
                2880, 2880, NULL, NULL, NULL, 285.0, 132.0, 165.0, NULL,
                'none', 0, 0, 1, 1, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_activity_samples (
                id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                start_time, end_time, start_zone_offset_sec, end_zone_offset_sec, tz_name,
                int_value, real_value, recording_method, source_revision, is_deleted, ingested_at
             ) VALUES (
                'as_orig_hr', 'ios', 'hk-orig-hr-1', 'apple_watch_ultra_3', 'watch', 'heart_rate_bpm',
                '2026-12-29T18:05:00Z', '2026-12-29T18:05:00Z', -21600, -21600, 'America/Chicago',
                NULL, 134.0, 'automatically_recorded', 1, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO sync_targets (
                id, entity_type, canonical_id, target_ecosystem, desired_state,
                desired_revision, applied_revision, content_hash, state, updated_at
             ) VALUES
                ('tgt_w_mirror', 'workout', 'w_orig_strength', 'ios', 'retract', 2, 1, 'h-w', 'retract_pending', ?1),
                ('tgt_hr_mirror', 'interval', 'iv:heart_rate_bpm:1798567500:1798567500', 'android', 'upsert', 2, 1, 'h-hr', 'queued', ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO mirror_components (
                id, target_id, component_kind, sync_identifier, destination_record_type,
                destination_local_id, desired_revision, applied_revision, content_hash, is_deleted, updated_at
             ) VALUES
                ('mc_w_1', 'tgt_w_mirror', 'workout', 'pb:w:w_orig_strength:workout', 'HKWorkout', 'HK-MIRROR-STRENGTH-1', 2, 1, 'h-w', 0, ?1),
                ('mc_hr_1', 'tgt_hr_mirror', 'heart_rate', 'pb:iv:android:heart_rate_bpm:1798567500:1798567500', 'heart_rate_bpm', 'hc-mirror-hr-1', 2, 1, 'h-hr', 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO sync_outbox (
                target_id, target_ecosystem, op_kind, entity_type, canonical_id,
                desired_revision, payload_json, created_at, acked_at
             ) VALUES
                ('tgt_w_mirror', 'ios', 'retract', 'workout', 'w_orig_strength', 2, '{\"reason\":\"legacy_retract\"}', ?1, NULL),
                ('tgt_hr_mirror', 'android', 'upsert', 'interval', 'iv:heart_rate_bpm:1798567500:1798567500', 2, '{\"real_value\":134.0}', ?1, NULL)",
            [now],
        )
        .unwrap();

    // 1. Run cutover on upgraded DB
    let report = enforce_readonly_cutover(&mut db).unwrap();
    assert_eq!(report.outbound_health_writes, "disabled");
    assert_eq!(report.newly_blocked_outbox_ops, 2);
    assert_eq!(report.blocked_legacy_outbox_ops, 2);
    assert_eq!(report.preserved_mirror_components, 2);
    assert_eq!(report.preserved_sync_targets, 2);
    assert!(!report.already_enforced);

    // Every previously queued outbox op (both upsert & retract) is marked blocked!
    let markers: Vec<String> = {
        let mut stmt = db
            .conn()
            .prepare("SELECT acked_at FROM sync_outbox ORDER BY seq ASC")
            .unwrap();
        stmt.query_map([], |r| r.get(0))
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap()
    };
    assert_eq!(
        markers,
        vec![
            BLOCKED_OUTBOX_ACK_MARKER.to_string(),
            BLOCKED_OUTBOX_ACK_MARKER.to_string(),
        ]
    );

    // 2. Direct mirror identity lookups resolve exact IDs AND `<id>:<idx>` HR children
    {
        let tx = db.conn_mut().transaction().unwrap();
        assert_eq!(
            lookup_mirrored_canonical_id(&tx, Ecosystem::Ios, "HK-MIRROR-STRENGTH-1").unwrap(),
            Some("w_orig_strength".to_string())
        );
        assert_eq!(
            lookup_mirrored_canonical_id(&tx, Ecosystem::Android, "hc-mirror-hr-1:0").unwrap(),
            Some("iv:heart_rate_bpm:1798567500:1798567500".to_string())
        );
        assert_eq!(
            lookup_mirrored_canonical_id(&tx, Ecosystem::Android, "hc-mirror-hr-1:17").unwrap(),
            Some("iv:heart_rate_bpm:1798567500:1798567500".to_string())
        );
        assert_eq!(
            lookup_mirrored_canonical_id(&tx, Ecosystem::Ios, "hk-native-unrelated").unwrap(),
            None
        );
    }

    // 3. pull_outbox returns 0 operations on both ecosystems; ack_outbox ignores stale ACKs without mutating mirrors
    let targets_before = snapshot_sync_targets(&db).unwrap();
    for eco in [Ecosystem::Ios, Ecosystem::Android] {
        let pull = SyncEngine::pull_outbox(&db, eco, 0, 100, 1_000_000).unwrap();
        assert!(pull.operations.is_empty());
        assert!(!pull.has_more);
    }

    let stale_ack = SyncEngine::ack_outbox(
        &mut db,
        "iphone_duo",
        Ecosystem::Ios,
        &AckRequest {
            acks: vec![OutboxAckItem {
                outbox_seq: 1,
                target_id: "tgt_w_mirror".to_string(),
                applied_revision: 2,
                status: "retracted".to_string(),
                components: vec![ComponentAck {
                    component_kind: "workout".to_string(),
                    sync_identifier: "pb:w:w_orig_strength:workout".to_string(),
                    destination_local_id: Some("HK-MIRROR-STRENGTH-1".to_string()),
                }],
            }],
        },
    )
    .unwrap();
    assert_eq!(stale_ack.applied, 0);
    assert_eq!(stale_ack.ignored_stale, 1);
    assert_eq!(snapshot_sync_targets(&db).unwrap(), targets_before);

    // 4. Re-reading the mirrored Apple Health workout and mirrored Health Connect HR children
    //    collapses into originals with ZERO duplicate rows!
    let reread_ios = SyncEngine::push_batch(
        &mut db,
        "iphone_duo",
        Ecosystem::Ios,
        &PushBatchRequest {
            batch_id: "upgrade-reread-ios".to_string(),
            pushed_at: "2026-12-30T10:00:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![make_workout(
                "HK-MIRROR-STRENGTH-1",
                "apple_watch_ultra_3",
                "traditionalStrengthTraining",
                "Upper Body Strength",
                "2026-12-29T18:00:00Z",
                "2026-12-29T18:48:00Z",
                RouteStatus::None,
            )],
            deletions: vec![],
        },
    )
    .unwrap();
    assert_eq!(reread_ios.collapsed_mirrors, 1);
    assert_eq!(reread_ios.accepted_workouts, 0);
    assert!(!reread_ios.has_outbound_changes);

    let reread_and = SyncEngine::push_batch(
        &mut db,
        "pixel_phone",
        Ecosystem::Android,
        &PushBatchRequest {
            batch_id: "upgrade-reread-and".to_string(),
            pushed_at: "2026-12-30T10:01:00Z".to_string(),
            activity_samples: vec![
                PushActivitySample {
                    origin_record_id: "hc-mirror-hr-1:0".to_string(),
                    device_id: "fitbit_air".to_string(),
                    device_tier: DeviceTier::Watch,
                    metric_type: MetricType::HeartRateBpm,
                    start_time: "2026-12-29T18:05:00Z".to_string(),
                    end_time: "2026-12-29T18:05:00Z".to_string(),
                    start_zone_offset_sec: -21600,
                    end_zone_offset_sec: -21600,
                    tz_name: None,
                    int_value: None,
                    real_value: Some(134.0),
                    recording_method: "automatically_recorded".to_string(),
                    source_revision: 1,
                },
                PushActivitySample {
                    origin_record_id: "hc-mirror-hr-1:1".to_string(),
                    device_id: "fitbit_air".to_string(),
                    device_tier: DeviceTier::Watch,
                    metric_type: MetricType::HeartRateBpm,
                    start_time: "2026-12-29T18:05:05Z".to_string(),
                    end_time: "2026-12-29T18:05:05Z".to_string(),
                    start_zone_offset_sec: -21600,
                    end_zone_offset_sec: -21600,
                    tz_name: None,
                    int_value: None,
                    real_value: Some(136.0),
                    recording_method: "automatically_recorded".to_string(),
                    source_revision: 1,
                },
            ],
            workouts: vec![],
            deletions: vec![],
        },
    )
    .unwrap();
    assert_eq!(reread_and.collapsed_mirrors, 2);
    assert_eq!(reread_and.accepted_samples, 0);

    let total_workouts: i64 = db
        .conn()
        .query_row("SELECT count(*) FROM raw_workouts WHERE is_deleted = 0", [], |r| r.get(0))
        .unwrap();
    let total_hr_samples: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM raw_activity_samples WHERE is_deleted = 0 AND metric_type = 'heart_rate_bpm'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(total_workouts, 1, "mirrored workout must collapse into original with 0 duplicates");
    assert_eq!(total_hr_samples, 1, "mirrored HR children must collapse with 0 duplicates");

    // 5. User deleting the preserved mirror on iOS classifies as `user_deleted_mirror`
    //    and NEVER deletes the origin workout on Android!
    SyncEngine::push_batch(
        &mut db,
        "iphone_duo",
        Ecosystem::Ios,
        &PushBatchRequest {
            batch_id: "upgrade-user-del-mirror".to_string(),
            pushed_at: "2026-12-30T10:05:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![],
            deletions: vec![PushDeletion {
                entity_type: "workout".to_string(),
                origin_record_id: "HK-MIRROR-STRENGTH-1".to_string(),
                classification: None,
            }],
        },
    )
    .unwrap();

    let del_class: String = db
        .conn()
        .query_row(
            "SELECT classification FROM tombstones
             WHERE ecosystem = 'ios' AND entity_type = 'workout' AND origin_record_id = 'HK-MIRROR-STRENGTH-1'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(del_class, "user_deleted_mirror");

    let origin_still_live: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM raw_workouts WHERE id = 'w_orig_strength' AND is_deleted = 0",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(origin_still_live, 1, "deleting preserved mirror must NEVER delete origin workout");

    // Verify status report reflects zero pending outbox ops and all preserved mirrors intact.
    let status = read_cutover_status(&db).unwrap();
    assert_eq!(status.outbound_health_writes, "disabled");
    assert_eq!(status.outbox_pending, 0);
    assert_eq!(status.blocked_legacy_outbox_ops, 2);
    assert_eq!(status.preserved_mirror_components, 2);
    assert_eq!(status.preserved_sync_targets, 2);
    let _ = params![1];
}
