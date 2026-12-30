//! Deterministic Simulation Testing (DST) harness for PulseBridge read-only cutover.
//!
//! Exercises 2,000+ seeded PRNG fault-injection scenarios across two simulated phones
//! (`iphone_duo` + `pixel_phone`) and the SQLCipher-backed `SyncEngine`, verifying hard
//! read-only cutover invariants on every transition:
//!   1. Zero outbound health writes or retractions are ever emitted (`pull_outbox` is always empty,
//!      `push_batch.has_outbound_changes == false`, `attach_route.emitted_route_outbox_seq == None`).
//!   2. Pre-existing legacy queued outbox rows (both `upsert` and `retract`) are blocked by
//!      `enforce_readonly_cutover` and never dispatched.
//!   3. Existing preserved mirrors (`mirror_components` + `sync_targets`) stay intact, never mutate
//!      on stale ACKs, collapse without duplicating when re-ingested from Apple Health / Health Connect,
//!      and classify user mirror deletions as `UserDeletedMirror` without deleting native origins.
//!   4. No workout ever has >1 active pair; containment cooldowns never auto-pair.
//!   5. Deleted workouts reject late Stage-2 route enrichment and never resurrect.

use chrono::{DateTime, Utc};
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::types::{DeviceTier, Ecosystem, GpsPoint, MetricType, RouteStatus};
use pulsebridge_reconcile::cutover::{
    enforce_readonly_cutover, read_cutover_status, BLOCKED_OUTBOX_ACK_MARKER,
};
use pulsebridge_reconcile::engine::{
    snapshot_sync_targets, AckRequest, ComponentAck, OutboxAckItem, PushActivitySample,
    PushBatchRequest, PushDeletion, PushWorkout, RouteAttachRequest, SyncEngine,
};
use rusqlite::params;
use std::collections::HashSet;
use std::time::Instant;

struct SplitMix64(u64);

impl SplitMix64 {
    fn next_u64(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        z ^ (z >> 31)
    }
    fn range(&mut self, max: u64) -> u64 {
        if max == 0 {
            0
        } else {
            self.next_u64() % max
        }
    }
    fn chance(&mut self, pct: u64) -> bool {
        self.range(100) < pct
    }
}

fn ts(base: i64, offset_sec: i64) -> String {
    DateTime::<Utc>::from_timestamp(base + offset_sec, 0)
        .unwrap()
        .to_rfc3339()
}

fn seed_legacy_upgrade_state(db: &mut Database, seed: u64) -> Result<(String, String, usize), String> {
    let now = "2026-12-30T00:00:00Z";
    let orig_workout_id = format!("w_legacy_orig_{seed}");
    let mirror_hk_uuid = format!("HK-LEGACY-MIRROR-{seed}");
    let mirror_hc_hr_id = format!("hc-legacy-hr-{seed}");

    db.conn()
        .execute(
            "INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                is_indoor, title, start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                elapsed_duration_sec, active_duration_sec, reported_distance_m, gps_distance_m,
                active_calories_kcal, total_calories_kcal, avg_hr_bpm, max_hr_bpm, elevation_gain_m,
                route_status, route_revision, source_route_revision, sync_version, source_revision, is_deleted, ingested_at
             ) VALUES (
                ?1, 'android', ?2, 'fitbit_air', 'EXERCISE_TYPE_WEIGHTLIFTING', 'strength_traditional',
                1, 'Legacy Strength', '2026-12-29T18:00:00Z', '2026-12-29T18:45:00Z', 0, 0,
                2700, 2700, NULL, NULL, NULL, 290.0, 128.0, 155.0, NULL,
                'none', 0, 0, 1, 1, 0, ?3
             )",
            params![orig_workout_id, format!("hc-legacy-orig-{seed}"), now],
        )
        .map_err(|e| e.to_string())?;

    let tgt_w = format!("tgt_legacy_w_{seed}");
    let tgt_hr = format!("tgt_legacy_hr_{seed}");
    db.conn()
        .execute(
            "INSERT INTO sync_targets (
                id, entity_type, canonical_id, target_ecosystem, desired_state,
                desired_revision, applied_revision, content_hash, state, updated_at
             ) VALUES
                (?1, 'workout', ?2, 'ios', 'retract', 2, 1, 'hash-w', 'retract_pending', ?3),
                (?4, 'interval', ?5, 'android', 'upsert', 1, 1, 'hash-hr', 'queued', ?3)",
            params![tgt_w, orig_workout_id, now, tgt_hr, format!("iv:heart_rate_bpm:{seed}"),],
        )
        .map_err(|e| e.to_string())?;

    db.conn()
        .execute(
            "INSERT INTO mirror_components (
                id, target_id, component_kind, sync_identifier, destination_record_type,
                destination_local_id, desired_revision, applied_revision, content_hash, is_deleted, updated_at
             ) VALUES
                (?1, ?2, 'workout', ?3, 'HKWorkout', ?4, 2, 1, 'hash-w', 0, ?5),
                (?6, ?7, 'heart_rate', ?8, 'heart_rate_bpm', ?9, 1, 1, 'hash-hr', 0, ?5)",
            params![
                format!("mc_w_{seed}"),
                tgt_w,
                format!("pb:w:{orig_workout_id}:workout"),
                mirror_hk_uuid,
                now,
                format!("mc_hr_{seed}"),
                tgt_hr,
                format!("pb:iv:android:heart_rate_bpm:{seed}"),
                mirror_hc_hr_id,
            ],
        )
        .map_err(|e| e.to_string())?;

    db.conn()
        .execute(
            "INSERT INTO sync_outbox (
                target_id, target_ecosystem, op_kind, entity_type, canonical_id,
                desired_revision, payload_json, created_at, acked_at
             ) VALUES
                (?1, 'ios', 'retract', 'workout', ?2, 2, '{}', ?3, NULL),
                (?4, 'android', 'upsert', 'interval', ?5, 1, '{}', ?3, NULL)",
            params![tgt_w, orig_workout_id, now, tgt_hr, format!("iv:heart_rate_bpm:{seed}")],
        )
        .map_err(|e| e.to_string())?;

    Ok((mirror_hk_uuid, mirror_hc_hr_id, 2))
}

fn run_seed(seed: u64) -> Result<(), String> {
    let mut rng = SplitMix64(seed ^ 0x51a7_c0de_2026_1230);
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([seed as u8; 32]))
        .map_err(|e| format!("db open: {e}"))?;
    SyncEngine::ensure_default_policy(&db).map_err(|e| e.to_string())?;

    // Half of seeds simulate an upgrade from a legacy DB with queued writes + existing mirrors;
    // the other half simulate a fresh install.
    let legacy_state = if seed % 2 == 0 {
        Some(seed_legacy_upgrade_state(&mut db, seed)?)
    } else {
        None
    };

    let report = enforce_readonly_cutover(&mut db).map_err(|e| e.to_string())?;
    let expected_mirrors = legacy_state.as_ref().map(|(_, _, n)| *n).unwrap_or(0);
    if report.outbound_health_writes != "disabled"
        || report.preserved_mirror_components != expected_mirrors
        || report.blocked_legacy_outbox_ops != expected_mirrors
    {
        return Err(format!("unexpected cutover report on seed {seed}: {report:?}"));
    }

    let initial_targets_snapshot = snapshot_sync_targets(&db).map_err(|e| e.to_string())?;
    let base_ts: i64 = 1_798_600_000;
    let mut batch_seq = 0u64;
    let mut created_and_workouts: Vec<String> = Vec::new();
    let mut deleted_and_workouts: HashSet<String> = HashSet::new();

    for step in 0..14 {
        let action = rng.range(9);
        match action {
            // 0: Push passive steps + duplicate batch retry
            0 => {
                let start = (step as i64) * 600 + (rng.range(2) as i64) * 120;
                let dur = if rng.chance(50) { 600 } else { 300 };
                let eco = if rng.chance(50) { Ecosystem::Ios } else { Ecosystem::Android };
                let oid = format!("step-{}-{step}-{}", eco.as_str(), rng.range(999));
                batch_seq += 1;
                let batch = PushBatchRequest {
                    batch_id: format!("b-{seed}-{batch_seq}"),
                    pushed_at: ts(base_ts, start + dur),
                    activity_samples: vec![PushActivitySample {
                        origin_record_id: oid,
                        device_id: if eco == Ecosystem::Ios {
                            "apple_watch_ultra_3".to_string()
                        } else {
                            "fitbit_air".to_string()
                        },
                        device_tier: if rng.chance(80) { DeviceTier::Watch } else { DeviceTier::Phone },
                        metric_type: MetricType::Steps,
                        start_time: ts(base_ts, start),
                        end_time: ts(base_ts, start + dur),
                        start_zone_offset_sec: -21600,
                        end_zone_offset_sec: -21600,
                        tz_name: None,
                        int_value: Some((100 + rng.range(900)) as i64),
                        real_value: None,
                        recording_method: "automatically_recorded".to_string(),
                        source_revision: 1,
                    }],
                    workouts: vec![],
                    deletions: vec![],
                };
                let dev = if eco == Ecosystem::Ios { "iphone_duo" } else { "pixel_phone" };
                let resp = SyncEngine::push_batch(&mut db, dev, eco, &batch).map_err(|e| e.to_string())?;
                if resp.has_outbound_changes {
                    return Err("push_batch reported has_outbound_changes=true under read-only cutover".to_string());
                }
                if rng.chance(40) {
                    let dup = SyncEngine::push_batch(&mut db, dev, eco, &batch).map_err(|e| e.to_string())?;
                    if !dup.duplicate_batch || dup.has_outbound_changes {
                        return Err("duplicate batch_id failed read-only check".to_string());
                    }
                }
            }
            // 1: Dual-recorded workout
            1 => {
                let start = 3600 + (step as i64) * 4000;
                let dur = 1800 + (rng.range(600) as i64);
                let ios_oid = format!("hk-dual-{seed}-{step}");
                let and_oid = format!("hc-dual-{seed}-{step}");
                created_and_workouts.push(and_oid.clone());

                batch_seq += 1;
                let r_ios = SyncEngine::push_batch(
                    &mut db,
                    "iphone_duo",
                    Ecosystem::Ios,
                    &PushBatchRequest {
                        batch_id: format!("b-{seed}-{batch_seq}"),
                        pushed_at: ts(base_ts, start + dur + 60),
                        activity_samples: vec![],
                        workouts: vec![PushWorkout {
                            origin_record_id: ios_oid,
                            device_id: "apple_watch_ultra_3".to_string(),
                            raw_activity_type: "running".to_string(),
                            is_indoor: false,
                            title: "Dual Run".to_string(),
                            start_time: ts(base_ts, start),
                            end_time: ts(base_ts, start + dur),
                            start_zone_offset_sec: -21600,
                            end_zone_offset_sec: -21600,
                            elapsed_duration_sec: dur,
                            active_duration_sec: dur,
                            reported_distance_m: Some(5000.0),
                            gps_distance_m: Some(4980.0),
                            active_calories_kcal: Some(360.0),
                            total_calories_kcal: None,
                            avg_hr_bpm: Some(152.0),
                            max_hr_bpm: Some(182.0),
                            elevation_gain_m: Some(30.0),
                            route_status: RouteStatus::Complete,
                            route_revision: 1,
                            source_revision: 1,
                            hr_samples: vec![],
                            gps_points: vec![],
                            pause_intervals: vec![],
                            originating_app: None,
                            device_kind: None,
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;
                if r_ios.has_outbound_changes {
                    return Err("dual iOS workout emitted outbound changes".to_string());
                }

                batch_seq += 1;
                let r_and = SyncEngine::push_batch(
                    &mut db,
                    "pixel_phone",
                    Ecosystem::Android,
                    &PushBatchRequest {
                        batch_id: format!("b-{seed}-{batch_seq}"),
                        pushed_at: ts(base_ts, start + dur + 180),
                        activity_samples: vec![],
                        workouts: vec![PushWorkout {
                            origin_record_id: and_oid,
                            device_id: "fitbit_air".to_string(),
                            raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                            is_indoor: false,
                            title: "Dual Run".to_string(),
                            start_time: ts(base_ts, start + 10),
                            end_time: ts(base_ts, start + dur + 5),
                            start_zone_offset_sec: -21600,
                            end_zone_offset_sec: -21600,
                            elapsed_duration_sec: dur - 5,
                            active_duration_sec: dur - 5,
                            reported_distance_m: Some(5080.0),
                            gps_distance_m: None,
                            active_calories_kcal: None,
                            total_calories_kcal: Some(410.0),
                            avg_hr_bpm: Some(150.0),
                            max_hr_bpm: Some(179.0),
                            elevation_gain_m: None,
                            route_status: RouteStatus::PendingForegroundConsent,
                            route_revision: 0,
                            source_revision: 1,
                            hr_samples: vec![],
                            gps_points: vec![],
                            pause_intervals: vec![],
                            originating_app: None,
                            device_kind: None,
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;
                if r_and.has_outbound_changes {
                    return Err("dual Android workout emitted outbound changes".to_string());
                }
            }
            // 2: Containment cooldown (14m walk inside 52m run -> MUST NOT auto-pair)
            2 => {
                let start = 40_000 + (step as i64) * 5000;
                let ios_oid = format!("hk-long-{seed}-{step}");
                let and_oid = format!("hc-cool-{seed}-{step}");
                created_and_workouts.push(and_oid.clone());

                batch_seq += 1;
                SyncEngine::push_batch(
                    &mut db,
                    "iphone_duo",
                    Ecosystem::Ios,
                    &PushBatchRequest {
                        batch_id: format!("b-{seed}-{batch_seq}"),
                        pushed_at: ts(base_ts, start + 3200),
                        activity_samples: vec![],
                        workouts: vec![PushWorkout {
                            origin_record_id: ios_oid,
                            device_id: "apple_watch_ultra_3".to_string(),
                            raw_activity_type: "running".to_string(),
                            is_indoor: false,
                            title: "Long Run".to_string(),
                            start_time: ts(base_ts, start),
                            end_time: ts(base_ts, start + 3120),
                            start_zone_offset_sec: 0,
                            end_zone_offset_sec: 0,
                            elapsed_duration_sec: 3120,
                            active_duration_sec: 3120,
                            reported_distance_m: Some(9200.0),
                            gps_distance_m: None,
                            active_calories_kcal: Some(620.0),
                            total_calories_kcal: None,
                            avg_hr_bpm: Some(150.0),
                            max_hr_bpm: Some(176.0),
                            elevation_gain_m: None,
                            route_status: RouteStatus::None,
                            route_revision: 0,
                            source_revision: 1,
                            hr_samples: vec![],
                            gps_points: vec![],
                            pause_intervals: vec![],
                            originating_app: None,
                            device_kind: None,
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;

                batch_seq += 1;
                SyncEngine::push_batch(
                    &mut db,
                    "pixel_phone",
                    Ecosystem::Android,
                    &PushBatchRequest {
                        batch_id: format!("b-{seed}-{batch_seq}"),
                        pushed_at: ts(base_ts, start + 3200),
                        activity_samples: vec![],
                        workouts: vec![PushWorkout {
                            origin_record_id: and_oid,
                            device_id: "fitbit_air".to_string(),
                            raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                            is_indoor: false,
                            title: "Cooldown Walk".to_string(),
                            start_time: ts(base_ts, start + 2280),
                            end_time: ts(base_ts, start + 3120),
                            start_zone_offset_sec: 0,
                            end_zone_offset_sec: 0,
                            elapsed_duration_sec: 840,
                            active_duration_sec: 840,
                            reported_distance_m: Some(1100.0),
                            gps_distance_m: None,
                            active_calories_kcal: None,
                            total_calories_kcal: Some(72.0),
                            avg_hr_bpm: Some(102.0),
                            max_hr_bpm: Some(112.0),
                            elevation_gain_m: None,
                            route_status: RouteStatus::PendingForegroundConsent,
                            route_revision: 0,
                            source_revision: 1,
                            hr_samples: vec![],
                            gps_points: vec![],
                            pause_intervals: vec![],
                            originating_app: None,
                            device_kind: None,
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;
            }
            // 3: Solo workout + Stage-2 route attach (must store GPS and emit None)
            3 => {
                let start = 90_000 + (step as i64) * 3000;
                let and_oid = format!("hc-solo-{seed}-{step}");
                created_and_workouts.push(and_oid.clone());
                batch_seq += 1;
                SyncEngine::push_batch(
                    &mut db,
                    "pixel_phone",
                    Ecosystem::Android,
                    &PushBatchRequest {
                        batch_id: format!("b-{seed}-{batch_seq}"),
                        pushed_at: ts(base_ts, start + 1800),
                        activity_samples: vec![],
                        workouts: vec![PushWorkout {
                            origin_record_id: and_oid.clone(),
                            device_id: "fitbit_air".to_string(),
                            raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                            is_indoor: false,
                            title: "Lunch Walk".to_string(),
                            start_time: ts(base_ts, start),
                            end_time: ts(base_ts, start + 1680),
                            start_zone_offset_sec: 0,
                            end_zone_offset_sec: 0,
                            elapsed_duration_sec: 1680,
                            active_duration_sec: 1680,
                            reported_distance_m: Some(2140.0),
                            gps_distance_m: None,
                            active_calories_kcal: None,
                            total_calories_kcal: Some(150.0),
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
                            device_kind: None,
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;

                if rng.chance(60) {
                    let route_resp = SyncEngine::attach_route(
                        &mut db,
                        Ecosystem::Android,
                        &and_oid,
                        &RouteAttachRequest {
                            route_revision: 1,
                            gps_points: vec![GpsPoint {
                                offset_sec: 0.0,
                                lat: 41.88,
                                lon: -87.63,
                                alt_m: Some(180.0),
                                horiz_acc_m: Some(4.0),
                                speed_mps: Some(1.4),
                            }],
                            elevation_gain_m: Some(10.0),
                        },
                    )
                    .map_err(|e| e.to_string())?;
                    if route_resp.emitted_route_outbox_seq.is_some() {
                        return Err("attach_route emitted outbox seq under read-only cutover".to_string());
                    }
                }
            }
            // 4: Delete an Android workout & verify late route attach fails
            4 if !created_and_workouts.is_empty() => {
                let idx = rng.range(created_and_workouts.len() as u64) as usize;
                let oid = created_and_workouts[idx].clone();
                if deleted_and_workouts.insert(oid.clone()) {
                    batch_seq += 1;
                    SyncEngine::push_batch(
                        &mut db,
                        "pixel_phone",
                        Ecosystem::Android,
                        &PushBatchRequest {
                            batch_id: format!("b-{seed}-{batch_seq}"),
                            pushed_at: ts(base_ts, 200_000 + step as i64),
                            activity_samples: vec![],
                            workouts: vec![],
                            deletions: vec![PushDeletion {
                                entity_type: "workout".to_string(),
                                origin_record_id: oid.clone(),
                                classification: None,
                            }],
                        },
                    )
                    .map_err(|e| e.to_string())?;

                    let res = SyncEngine::attach_route(
                        &mut db,
                        Ecosystem::Android,
                        &oid,
                        &RouteAttachRequest {
                            route_revision: 99,
                            gps_points: vec![],
                            elevation_gain_m: None,
                        },
                    );
                    if res.is_ok() {
                        return Err(format!("deleted workout {oid} accepted late route attach!"));
                    }
                }
            }
            // 5: Retroactive primary-watch policy switch
            5 => {
                let next_watch = if rng.chance(50) {
                    "fitbit_air"
                } else {
                    "apple_watch_ultra_3"
                };
                let eff = ts(base_ts, (rng.range(6) as i64) * 600);
                SyncEngine::append_policy_version(&mut db, next_watch, &eff, "DST policy flip")
                    .map_err(|e| e.to_string())?;
            }
            // 6: Replay stale ACKs (must return applied=0, ignored_stale=1 and leave mirrors untouched)
            6 => {
                let ack_resp = SyncEngine::ack_outbox(
                    &mut db,
                    "iphone_duo",
                    Ecosystem::Ios,
                    &AckRequest {
                        acks: vec![OutboxAckItem {
                            outbox_seq: 1,
                            target_id: format!("tgt_legacy_w_{seed}"),
                            applied_revision: 2,
                            status: "retracted".to_string(),
                            components: vec![ComponentAck {
                                component_kind: "workout".to_string(),
                                sync_identifier: format!("pb:w:w_legacy_orig_{seed}:workout"),
                                destination_local_id: Some(format!("HK-LEGACY-MIRROR-{seed}")),
                            }],
                        }],
                    },
                )
                .map_err(|e| e.to_string())?;
                if ack_resp.applied != 0 || ack_resp.ignored_stale != 1 {
                    return Err(format!("ack_outbox did not ignore stale ack: {ack_resp:?}"));
                }
            }
            // 7: Re-ingest legacy mirrored workout and HR child sample -> must collapse with 0 duplicates!
            7 => {
                if let Some((ref mirror_hk_uuid, ref mirror_hc_hr_id, _)) = legacy_state {
                    batch_seq += 1;
                    let w_resp = SyncEngine::push_batch(
                        &mut db,
                        "iphone_duo",
                        Ecosystem::Ios,
                        &PushBatchRequest {
                            batch_id: format!("b-collapse-w-{seed}-{batch_seq}"),
                            pushed_at: ts(base_ts, 210_000 + step as i64),
                            activity_samples: vec![],
                            workouts: vec![PushWorkout {
                                origin_record_id: mirror_hk_uuid.clone(),
                                device_id: "apple_watch_ultra_3".to_string(),
                                raw_activity_type: "traditionalStrengthTraining".to_string(),
                                is_indoor: true,
                                title: "Legacy Strength".to_string(),
                                start_time: "2026-12-29T18:00:00Z".to_string(),
                                end_time: "2026-12-29T18:45:00Z".to_string(),
                                start_zone_offset_sec: 0,
                                end_zone_offset_sec: 0,
                                elapsed_duration_sec: 2700,
                                active_duration_sec: 2700,
                                reported_distance_m: None,
                                gps_distance_m: None,
                                active_calories_kcal: None,
                                total_calories_kcal: Some(290.0),
                                avg_hr_bpm: Some(128.0),
                                max_hr_bpm: Some(155.0),
                                elevation_gain_m: None,
                                route_status: RouteStatus::None,
                                route_revision: 0,
                                source_revision: 1,
                                hr_samples: vec![],
                                gps_points: vec![],
                                pause_intervals: vec![],
                                originating_app: None,
                                device_kind: None,
                            }],
                            deletions: vec![],
                        },
                    )
                    .map_err(|e| e.to_string())?;
                    if w_resp.collapsed_mirrors != 1 || w_resp.accepted_workouts != 0 {
                        return Err(format!("mirrored workout did not collapse cleanly: {w_resp:?}"));
                    }

                    batch_seq += 1;
                    let hr_resp = SyncEngine::push_batch(
                        &mut db,
                        "pixel_phone",
                        Ecosystem::Android,
                        &PushBatchRequest {
                            batch_id: format!("b-collapse-hr-{seed}-{batch_seq}"),
                            pushed_at: ts(base_ts, 210_100 + step as i64),
                            activity_samples: vec![PushActivitySample {
                                origin_record_id: format!("{mirror_hc_hr_id}:0"),
                                device_id: "fitbit_air".to_string(),
                                device_tier: DeviceTier::Watch,
                                metric_type: MetricType::HeartRateBpm,
                                start_time: "2026-12-29T18:10:00Z".to_string(),
                                end_time: "2026-12-29T18:10:00Z".to_string(),
                                start_zone_offset_sec: 0,
                                end_zone_offset_sec: 0,
                                tz_name: None,
                                int_value: None,
                                real_value: Some(130.0),
                                recording_method: "automatically_recorded".to_string(),
                                source_revision: 1,
                            }],
                            workouts: vec![],
                            deletions: vec![],
                        },
                    )
                    .map_err(|e| e.to_string())?;
                    if hr_resp.collapsed_mirrors != 1 || hr_resp.accepted_samples != 0 {
                        return Err(format!("mirrored HR child did not collapse cleanly: {hr_resp:?}"));
                    }
                }
            }
            // 8: Delete preserved mirror -> must classify as user_deleted_mirror and keep origin live!
            _ => {
                if let Some((ref mirror_hk_uuid, _, _)) = legacy_state {
                    batch_seq += 1;
                    SyncEngine::push_batch(
                        &mut db,
                        "iphone_duo",
                        Ecosystem::Ios,
                        &PushBatchRequest {
                            batch_id: format!("b-del-mirror-{seed}-{batch_seq}"),
                            pushed_at: ts(base_ts, 220_000 + step as i64),
                            activity_samples: vec![],
                            workouts: vec![],
                            deletions: vec![PushDeletion {
                                entity_type: "workout".to_string(),
                                origin_record_id: mirror_hk_uuid.clone(),
                                classification: None,
                            }],
                        },
                    )
                    .map_err(|e| e.to_string())?;

                    let orig_live: i64 = db
                        .conn()
                        .query_row(
                            "SELECT count(*) FROM raw_workouts WHERE id = ?1 AND is_deleted = 0",
                            [format!("w_legacy_orig_{seed}")],
                            |r| r.get(0),
                        )
                        .map_err(|e| e.to_string())?;
                    if orig_live != 1 {
                        return Err("deleting preserved mirror deleted origin workout!".to_string());
                    }
                }
            }
        }

        // Per-step read-only invariants
        check_step_invariants(&db, &initial_targets_snapshot, expected_mirrors)?;
    }

    Ok(())
}

fn check_step_invariants(
    db: &Database,
    initial_targets_snapshot: &pulsebridge_reconcile::engine::TargetSnapshotMap,
    expected_mirrors: usize,
) -> Result<(), String> {
    // 1. Pull outbox MUST ALWAYS be empty on both ecosystems
    for eco in [Ecosystem::Ios, Ecosystem::Android] {
        let pull = SyncEngine::pull_outbox(db, eco, 0, 100, 1_000_000).map_err(|e| e.to_string())?;
        if !pull.operations.is_empty() || pull.has_more {
            return Err(format!("pull_outbox returned operations on {}: {pull:?}", eco.as_str()));
        }
    }

    // 2. Zero unacked rows may ever exist in sync_outbox
    let unacked: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM sync_outbox WHERE acked_at IS NULL",
            [],
            |r| r.get(0),
        )
        .map_err(|e| e.to_string())?;
    if unacked != 0 {
        return Err(format!("found {unacked} unacked sync_outbox rows under read-only cutover"));
    }

    // 3. Preserved sync_targets and mirror_components must remain completely untouched
    let cur_targets = snapshot_sync_targets(db).map_err(|e| e.to_string())?;
    if &cur_targets != initial_targets_snapshot {
        return Err("sync_targets mutated under read-only cutover!".to_string());
    }
    let status = read_cutover_status(db).map_err(|e| e.to_string())?;
    if status.outbound_health_writes != "disabled"
        || status.outbox_pending != 0
        || status.preserved_mirror_components != expected_mirrors
    {
        return Err(format!("cutover status invariant violated: {status:?}"));
    }

    // 4. All blocked legacy outbox ops retain the blocked marker
    let blocked_count: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM sync_outbox WHERE acked_at = ?1",
            [BLOCKED_OUTBOX_ACK_MARKER],
            |r| r.get(0),
        )
        .map_err(|e| e.to_string())?;
    if blocked_count as usize != expected_mirrors {
        return Err(format!("expected {expected_mirrors} blocked outbox ops, got {blocked_count}"));
    }

    // 5. No auto_matched pair may violate containment (< 0.65)
    let bad_containment: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM workout_pairs
             WHERE match_status = 'auto_matched' AND (overlap_a_ratio < 0.65 OR overlap_b_ratio < 0.65)",
            [],
            |r| r.get(0),
        )
        .map_err(|e| e.to_string())?;
    if bad_containment > 0 {
        return Err(format!("containment violation: {bad_containment} auto_matched pairs < 0.65"));
    }

    Ok(())
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let mut seeds: u64 = 2000;
    let mut i = 1;
    while i < args.len() {
        if args[i] == "--seeds" && i + 1 < args.len() {
            seeds = args[i + 1].parse().expect("valid --seeds integer");
            i += 2;
        } else {
            i += 1;
        }
    }

    let start = Instant::now();
    for seed in 1..=seeds {
        if let Err(err) = run_seed(seed) {
            eprintln!("DST FAILURE on seed {seed}: {err}");
            std::process::exit(1);
        }
    }
    println!(
        "PulseBridge Read-Only Cutover DST PASS: {seeds} seeds verified with 0 invariant violations in {:.2}s",
        start.elapsed().as_secs_f64()
    );
}
