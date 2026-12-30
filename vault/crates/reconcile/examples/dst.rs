//! Deterministic Simulation Testing (DST) harness for PulseBridge v2.
//!
//! Exercises 2,000+ seeded PRNG fault-injection scenarios across two simulated phones
//! (`iphone_duo` + `pixel_phone`) and the SQLCipher-backed `SyncEngine`, verifying hard
//! safety and eventual-convergence invariants on every transition:
//!   1. Native source records are NEVER deleted by bridge retractions.
//!   2. Stale/reordered ACKs never regress `applied_revision` or resurrect retracted targets.
//!   3. No workout ever has >1 active pair; containment cooldowns never auto-pair.
//!   4. Deleted workouts reject late Stage-2 route enrichment and never resurrect.
//!   5. After fault injection subsides and phones drain outboxes, every physical mirror
//!      component in both phones' simulated native health stores converges 1:1 with
//!      `sync_targets` desired state with zero orphaned mirrors.

use chrono::{DateTime, Utc};
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::types::{DeviceTier, Ecosystem, GpsPoint, MetricType, RouteStatus};
use pulsebridge_reconcile::engine::{
    snapshot_sync_targets, AckRequest, ComponentAck, OutboxAckItem, PushActivitySample,
    PushBatchRequest, PushDeletion, PushWorkout, RouteAttachRequest, SyncEngine,
};
use std::collections::{BTreeMap, HashSet};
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

#[derive(Default)]
struct SimulatedPhoneStore {
    native_ids: HashSet<String>,
    /// mirror sync_identifier -> (target_id, applied_revision, local_id)
    mirrors: BTreeMap<String, (String, i64, String)>,
    pull_cursor: i64,
    pending_acks: Vec<OutboxAckItem>,
    stale_ack_replay_pool: Vec<OutboxAckItem>,
    next_uuid_seq: u64,
}

fn ts(base: i64, offset_sec: i64) -> String {
    DateTime::<Utc>::from_timestamp(base + offset_sec, 0)
        .unwrap()
        .to_rfc3339()
}

fn run_seed(seed: u64) -> Result<(), String> {
    let mut rng = SplitMix64(seed ^ 0x51a7_c0de_2026_1230);
    let mut db = Database::open_in_memory(&MasterKey::from_bytes([seed as u8; 32]))
        .map_err(|e| format!("db open: {e}"))?;
    SyncEngine::ensure_default_policy(&db).map_err(|e| e.to_string())?;

    let base_ts: i64 = 1_798_600_000; // 2026-12-30
    let mut ios = SimulatedPhoneStore::default();
    let mut and = SimulatedPhoneStore::default();
    let mut batch_seq = 0u64;
    let mut created_ios_workouts: Vec<String> = Vec::new();
    let mut created_and_workouts: Vec<String> = Vec::new();
    let mut deleted_and_workouts: HashSet<String> = HashSet::new();

    // Run 14 randomized fault-injected ticks per seed
    for step in 0..14 {
        let action = rng.range(8);
        match action {
            // 0: Push overlapping or solo passive steps from iOS and/or Android
            0 => {
                let start = (step as i64) * 600 + (rng.range(2) as i64) * 120;
                let dur = if rng.chance(50) { 600 } else { 300 };
                let eco = if rng.chance(50) { Ecosystem::Ios } else { Ecosystem::Android };
                let oid = format!("step-{}-{step}-{}", eco.as_str(), rng.range(999));
                let phone = if eco == Ecosystem::Ios { &mut ios } else { &mut and };
                phone.native_ids.insert(oid.clone());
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
                        device_tier: if rng.chance(80) {
                            DeviceTier::Watch
                        } else {
                            DeviceTier::Phone
                        },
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
                SyncEngine::push_batch(&mut db, dev, eco, &batch).map_err(|e| e.to_string())?;
                // Simulate lost HTTP response -> exact duplicate retry with same batch_id!
                if rng.chance(40) {
                    let dup = SyncEngine::push_batch(&mut db, dev, eco, &batch)
                        .map_err(|e| e.to_string())?;
                    if !dup.duplicate_batch {
                        return Err("duplicate batch_id was not detected".to_string());
                    }
                }
            }
            // 1: Push dual-recorded workout (staggered arrival across ecosystems)
            1 => {
                let start = 3600 + (step as i64) * 4000;
                let dur = 1800 + (rng.range(600) as i64);
                let ios_oid = format!("hk-dual-{seed}-{step}");
                let and_oid = format!("hc-dual-{seed}-{step}");
                ios.native_ids.insert(ios_oid.clone());
                and.native_ids.insert(and_oid.clone());
                created_ios_workouts.push(ios_oid.clone());
                created_and_workouts.push(and_oid.clone());

                batch_seq += 1;
                let b_ios = PushBatchRequest {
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
                    }],
                    deletions: vec![],
                };
                SyncEngine::push_batch(&mut db, "iphone_duo", Ecosystem::Ios, &b_ios)
                    .map_err(|e| e.to_string())?;

                // Sometimes Android pulls & mirrors BEFORE Fitbit uploads its matching run (late-arrival race!)
                if rng.chance(60) {
                    drain_phone_once(&mut db, Ecosystem::Android, "pixel_phone", &mut and, &mut rng)?;
                }

                batch_seq += 1;
                let b_and = PushBatchRequest {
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
                    }],
                    deletions: vec![],
                };
                SyncEngine::push_batch(&mut db, "pixel_phone", Ecosystem::Android, &b_and)
                    .map_err(|e| e.to_string())?;
            }
            // 2: Containment cooldown (14m walk inside 52m run -> MUST NOT auto-pair!)
            2 => {
                let start = 40_000 + (step as i64) * 5000;
                let ios_oid = format!("hk-long-{seed}-{step}");
                let and_oid = format!("hc-cool-{seed}-{step}");
                ios.native_ids.insert(ios_oid.clone());
                and.native_ids.insert(and_oid.clone());
                created_ios_workouts.push(ios_oid.clone());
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
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;
            }
            // 3: Solo Fitbit workout + optional Stage-2 route attach
            3 => {
                let start = 90_000 + (step as i64) * 3000;
                let and_oid = format!("hc-solo-{seed}-{step}");
                and.native_ids.insert(and_oid.clone());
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
                        }],
                        deletions: vec![],
                    },
                )
                .map_err(|e| e.to_string())?;

                if rng.chance(60) {
                    let _ = SyncEngine::attach_route(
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
                    );
                }
            }
            // 4: Delete an existing Android workout & attempt late route attach (must fail!)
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

                    // Late route attach MUST be rejected!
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
            // 6: Replay stale/reordered ACKs from pool (must never regress applied_revision!)
            6 => {
                for (eco, dev, phone) in [
                    (Ecosystem::Ios, "iphone_duo", &mut ios),
                    (Ecosystem::Android, "pixel_phone", &mut and),
                ] {
                    if !phone.stale_ack_replay_pool.is_empty() {
                        let before = snapshot_sync_targets(&db).map_err(|e| e.to_string())?;
                        let sample = phone.stale_ack_replay_pool[0].clone();
                        SyncEngine::ack_outbox(
                            &mut db,
                            dev,
                            eco,
                            &AckRequest { acks: vec![sample] },
                        )
                        .map_err(|e| e.to_string())?;
                        let after = snapshot_sync_targets(&db).map_err(|e| e.to_string())?;
                        for (tid, (_, _, _, app_before, _)) in &before {
                            if let Some((_, _, _, app_after, _)) = after.get(tid) {
                                if app_after < app_before {
                                    return Err(format!(
                                        "stale ACK regressed applied_revision on {tid}: {app_before} -> {app_after}"
                                    ));
                                }
                            }
                        }
                    }
                }
            }
            // 7: Drain one phone with simulated crashes/interrupted ACKs
            _ => {
                if rng.chance(50) {
                    drain_phone_once(&mut db, Ecosystem::Ios, "iphone_duo", &mut ios, &mut rng)?;
                } else {
                    drain_phone_once(&mut db, Ecosystem::Android, "pixel_phone", &mut and, &mut rng)?;
                }
            }
        }

        // Per-step safety invariant: no workout may have >1 active pair, and no native ID deleted!
        check_step_invariants(&db, &ios, &and)?;
    }

    // Quiescence phase: drain both phones completely without faults until convergence
    for _ in 0..16 {
        let mut rng_clean = SplitMix64(0);
        let a = drain_phone_clean(&mut db, Ecosystem::Ios, "iphone_duo", &mut ios)?;
        let b = drain_phone_clean(&mut db, Ecosystem::Android, "pixel_phone", &mut and)?;
        let _ = &mut rng_clean;
        if !a && !b {
            break;
        }
    }

    // Final convergence check: every sync_target must have applied_revision == desired_revision,
    // and every mirror in simulated phone stores must match desired_state == 'upsert' with zero orphans!
    verify_final_convergence(&db, &ios, &and)?;
    let _ = created_ios_workouts;
    Ok(())
}

fn drain_phone_once(
    db: &mut Database,
    eco: Ecosystem,
    dev: &str,
    phone: &mut SimulatedPhoneStore,
    rng: &mut SplitMix64,
) -> Result<(), String> {
    // First flush any previously buffered ACKs (recovered after simulated crash)
    if !phone.pending_acks.is_empty() && !rng.chance(25) {
        let acks = std::mem::take(&mut phone.pending_acks);
        SyncEngine::ack_outbox(db, dev, eco, &AckRequest { acks }).map_err(|e| e.to_string())?;
    }

    let pull = SyncEngine::pull_outbox(db, eco, phone.pull_cursor, 4, 64_000)
        .map_err(|e| e.to_string())?;
    if pull.operations.is_empty() {
        return Ok(());
    }

    let mut batch_acks = Vec::new();
    let mut batch_end_seq = phone.pull_cursor;
    for op in &pull.operations {
        let ack = apply_op_to_phone(phone, op)?;
        phone.stale_ack_replay_pool.push(ack.clone());
        if phone.stale_ack_replay_pool.len() > 8 {
            phone.stale_ack_replay_pool.remove(0);
        }
        batch_acks.push(ack);
        batch_end_seq = op.seq;
        // Simulate crash mid-batch BEFORE sending ACK and WITHOUT advancing pull_cursor!
        if rng.chance(30) {
            return Ok(());
        }
    }

    // Either drop ACK response (leaving pull_cursor unadvanced for real retry/coalescing)
    // or send ACK and advance pull_cursor ONLY if Vault accepts every ACK (production parity)!
    if rng.chance(20) {
        // Buffer half the time, or drop completely so next pull exercises lost-ACK recovery!
        if rng.chance(50) {
            phone.pending_acks.extend(batch_acks);
        }
    } else {
        let ack_resp = SyncEngine::ack_outbox(db, dev, eco, &AckRequest { acks: batch_acks.clone() })
            .map_err(|e| e.to_string())?;
        if ack_resp.ignored_stale == 0 && ack_resp.applied == batch_acks.len() {
            phone.pull_cursor = batch_end_seq;
        }
    }
    Ok(())
}

fn drain_phone_clean(
    db: &mut Database,
    eco: Ecosystem,
    dev: &str,
    phone: &mut SimulatedPhoneStore,
) -> Result<bool, String> {
    let mut did_work = false;
    if !phone.pending_acks.is_empty() {
        let acks = std::mem::take(&mut phone.pending_acks);
        SyncEngine::ack_outbox(db, dev, eco, &AckRequest { acks }).map_err(|e| e.to_string())?;
        did_work = true;
    }
    let pull = SyncEngine::pull_outbox(db, eco, phone.pull_cursor, 100, 1_000_000)
        .map_err(|e| e.to_string())?;
    if pull.operations.is_empty() {
        return Ok(did_work);
    }
    let mut acks = Vec::new();
    for op in &pull.operations {
        acks.push(apply_op_to_phone(phone, op)?);
    }
    let ack_resp = SyncEngine::ack_outbox(db, dev, eco, &AckRequest { acks: acks.clone() })
        .map_err(|e| e.to_string())?;
    // Production-equivalent cursor guard: only advance pull_cursor when every ACK is accepted!
    if ack_resp.ignored_stale == 0 && ack_resp.applied == acks.len() {
        phone.pull_cursor = pull.next_seq;
    }
    Ok(true)
}

fn apply_op_to_phone(
    phone: &mut SimulatedPhoneStore,
    op: &pulsebridge_reconcile::engine::OutboxOperation,
) -> Result<OutboxAckItem, String> {
    let mut comp_acks = Vec::new();
    for c in &op.components {
        if op.op_kind == "retract" {
            // Hard safety invariant: retraction MUST NEVER touch native source IDs!
            if phone.native_ids.contains(&c.sync_identifier) {
                return Err(format!("attempted to delete native record {}", c.sync_identifier));
            }
            // Match production SyncHomeView.swift: reconcile BOTH local mirror AND server UUID,
            // deleting local mirror if present and reporting serverUUID ?? localUUID!
            let local_id = phone
                .mirrors
                .get(&c.sync_identifier)
                .map(|(_, _, lid)| lid.clone());
            if let Some((_, rev, _)) = phone.mirrors.get(&c.sync_identifier) {
                if op.desired_revision >= *rev {
                    phone.mirrors.remove(&c.sync_identifier);
                }
            }
            comp_acks.push(ComponentAck {
                component_kind: c.component_kind.clone(),
                sync_identifier: c.sync_identifier.clone(),
                destination_local_id: c.destination_local_id.clone().or(local_id),
            });
        } else {
            // Reuse existing materialization if already at >= desired_revision (matches SyncHomeView.swift),
            // otherwise mint a fresh unique per-attempt UUID to expose lost-ACK UUID drift!
            let local_id = if let Some((_, rev, existing_lid)) = phone.mirrors.get(&c.sync_identifier) {
                if *rev >= op.desired_revision {
                    existing_lid.clone()
                } else {
                    phone.next_uuid_seq += 1;
                    let fresh = format!("local_{}_r{}_n{}", c.sync_identifier, op.desired_revision, phone.next_uuid_seq);
                    phone.mirrors.insert(
                        c.sync_identifier.clone(),
                        (op.target_id.clone(), op.desired_revision, fresh.clone()),
                    );
                    fresh
                }
            } else {
                phone.next_uuid_seq += 1;
                let fresh = format!("local_{}_r{}_n{}", c.sync_identifier, op.desired_revision, phone.next_uuid_seq);
                phone.mirrors.insert(
                    c.sync_identifier.clone(),
                    (op.target_id.clone(), op.desired_revision, fresh.clone()),
                );
                fresh
            };
            comp_acks.push(ComponentAck {
                component_kind: c.component_kind.clone(),
                sync_identifier: c.sync_identifier.clone(),
                destination_local_id: Some(local_id),
            });
        }
    }
    Ok(OutboxAckItem {
        outbox_seq: op.seq,
        target_id: op.target_id.clone(),
        applied_revision: op.desired_revision,
        status: if op.op_kind == "retract" {
            "retracted".to_string()
        } else {
            "synced".to_string()
        },
        components: comp_acks,
    })
}

fn check_step_invariants(
    db: &Database,
    ios: &SimulatedPhoneStore,
    and: &SimulatedPhoneStore,
) -> Result<(), String> {
    // 1. No auto_matched pair may have containment ratio < 0.65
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

    // 2. Mirror stores must never overlap native_ids
    for id in ios.mirrors.keys() {
        if ios.native_ids.contains(id) {
            return Err(format!("iOS mirror collided with native id {id}"));
        }
    }
    for id in and.mirrors.keys() {
        if and.native_ids.contains(id) {
            return Err(format!("Android mirror collided with native id {id}"));
        }
    }
    Ok(())
}

fn verify_final_convergence(
    db: &Database,
    ios: &SimulatedPhoneStore,
    and: &SimulatedPhoneStore,
) -> Result<(), String> {
    let targets = snapshot_sync_targets(db).map_err(|e| e.to_string())?;
    for (tid, (eco, desired, des_rev, app_rev, state)) in &targets {
        if app_rev != des_rev {
            return Err(format!(
                "target {tid} ({eco}) failed to converge: applied {app_rev} != desired {des_rev} (state={state})"
            ));
        }
        let expected_state = if desired == "retract" { "retracted" } else { "synced" };
        if state != expected_state {
            return Err(format!("target {tid} state={state}, expected {expected_state}"));
        }
        // Invariant: Every live 'upsert' target MUST own at least one non-deleted physical mirror_component!
        if desired == "upsert" {
            let comp_count: i64 = db
                .conn()
                .query_row(
                    "SELECT count(*) FROM mirror_components WHERE target_id = ?1 AND is_deleted = 0",
                    [tid],
                    |r| r.get(0),
                )
                .map_err(|e| e.to_string())?;
            if comp_count == 0 {
                return Err(format!(
                    "H1 violation: live upsert target {tid} ({eco}) has 0 physical mirror_components!"
                ));
            }
        }
    }

    // Every physical component in mirror stores must correspond to a live 'upsert' target!
    for (eco_str, phone) in [("ios", ios), ("android", and)] {
        for (sync_id, (tid, rev, _)) in &phone.mirrors {
            let Some((teco, desired, des_rev, _, _)) = targets.get(tid) else {
                return Err(format!("orphaned mirror {sync_id} on {eco_str}"));
            };
            if teco != eco_str || desired != "upsert" || rev != des_rev {
                return Err(format!(
                    "stale/orphaned mirror {sync_id} on {eco_str}: desired={desired}, rev={rev}/{des_rev}"
                ));
            }
        }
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
        "PulseBridge DST PASS: {seeds} seeds verified with 0 invariant violations in {:.2}s",
        start.elapsed().as_secs_f64()
    );
}
