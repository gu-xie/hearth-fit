use hearth_dedupe::{
    Ecosystem as DedupeEcosystem, OrphanedReviewStatus, RecordKey, SleepStageKind,
    SleepStageSegment, TriageAction, TriageStatus, WorkoutReview,
};
use pulsebridge_core::backup::{
    create_encrypted_vault_backup, restore_encrypted_vault_backup, BackupManifest,
};
use pulsebridge_core::canonical_triage::{
    ingest_canonical_health_batch, CanonicalHealthIngestRequest, CanonicalHrvIngestItem,
    CanonicalRhrIngestItem, CanonicalSleepIngestItem,
};
use pulsebridge_core::db::{Database, MasterKey, LATEST_SCHEMA_VERSION};
use pulsebridge_core::dedupe_bridge::{
    get_canonical_revision, get_canonical_triage_items, get_canonical_workouts,
    get_reconciled_passive, get_reconciled_sleep, load_dedupe_snapshot,
    sync_vault_to_dedupe_engine, SqlCipherDedupeStore,
};
use pulsebridge_core::export::{
    export_full_vault, write_full_vault_export, write_full_vault_export_with_options,
    FullVaultExport, FULL_EXPORT_FORMAT_VERSION, FULL_EXPORT_KIND,
};
use pulsebridge_core::vault::EncryptedSqlVault;
use rusqlite::params;
use serde_json::json;
use std::fs;
use std::path::Path;
use std::sync::{Arc, Mutex};

const SENTINEL_API_TOKEN_HASH_IOS: &str =
    "sha256:synthetic_ios_api_token_hash_secret_1111111111111111";
const SENTINEL_API_TOKEN_HASH_AND: &str =
    "sha256:synthetic_android_api_token_hash_secret_2222222222222222";
const SENTINEL_E2EE_PUBKEY_IOS: &str =
    "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
const SENTINEL_PAIRING_CODE_HASH: &str =
    "sha256:synthetic_pairing_code_hash_secret_3333333333333333";
const SENTINEL_SECRET_KEY: &str = "vault.synthetic_relay_credential";
const SENTINEL_SECRET_PLAINTEXT: &str = "SYNTHETIC_SECRET_VALUE_MUST_NEVER_LEAK_987654321";

const PLAINTEXT_WORKOUT_TITLE: &str = "Synthetic Dawn Tempo Run";
const PLAINTEXT_EXERCISE_NAME: &str = "Synthetic Barbell Incline Press";
const PLAINTEXT_REVIEW_NOTE: &str = "Synthetic legs felt fresh after tempo progression";

/// Populates a synthetic Schema v5 vault database containing every single vault data type.
fn seed_comprehensive_v5_vault(db_path: &Path, master_key: &MasterKey) {
    let mut db = Database::open_file(db_path, master_key).expect("open v5 vault db");
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);

    let now = "2026-12-30T20:00:00Z";

    // 1. Enrolled devices (with api_token_hash & e2ee_public_key_hex that MUST NOT be exported)
    //    and a pairing session (also MUST NOT be exported).
    db.conn()
        .execute(
            "INSERT INTO devices (
                id, ecosystem, device_tier, display_name, watch_name, hardware_match_hints,
                api_token_hash, e2ee_public_key_hex, revoked_at, last_ack_at, created_at
             ) VALUES
                ('watch_alpha', 'ios', 'watch', 'Synthetic Watch Alpha', 'Watch Alpha S1',
                 '{\"model\":\"watch_alpha_gen1\"}', ?1, ?2, NULL, ?4, ?4),
                ('watch_beta', 'android', 'watch', 'Synthetic Watch Beta', 'Watch Beta G2',
                 '{\"model\":\"watch_beta_gen2\"}', ?3, NULL, NULL, ?4, ?4),
                ('phone_ios_1', 'ios', 'phone', 'Synthetic iOS Phone', NULL,
                 '{\"family\":\"phone\"}', NULL, NULL, NULL, ?4, ?4),
                ('phone_and_1', 'android', 'phone', 'Synthetic Android Phone', NULL,
                 '{\"family\":\"phone\"}', NULL, NULL, '2026-12-20T00:00:00Z', ?4, ?4)",
            params![
                SENTINEL_API_TOKEN_HASH_IOS,
                SENTINEL_E2EE_PUBKEY_IOS,
                SENTINEL_API_TOKEN_HASH_AND,
                now
            ],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO pairing_sessions (
                code_hash, device_name_hint, vault_public_key_hex, expires_at, consumed_at, created_at
             ) VALUES (?1, 'Synthetic Phone Hint', ?2, '2026-12-31T00:00:00Z', NULL, ?3)",
            params![SENTINEL_PAIRING_CODE_HASH, SENTINEL_E2EE_PUBKEY_IOS, now],
        )
        .unwrap();

    // 2. Append-only policy_versions history (2 versions).
    db.conn()
        .execute(
            "INSERT INTO policy_versions (version, primary_watch_id, effective_from, created_at, note)
             VALUES
                (1, 'watch_beta', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'Initial synthetic primary watch'),
                (2, 'watch_alpha', '2026-06-01T00:00:00Z', '2026-06-01T00:00:00Z', 'Switched primary watch to Watch Alpha')",
            [],
        )
        .unwrap();

    // 3. Raw workouts across multiple ecosystems, devices, apps, route statuses, and soft-delete:
    //    - Pair A (auto-matched run, later given manual primary): w_ios_run_1 & w_and_run_1
    //    - Pair B (HealthKit strength workout linked to Hearth Fit session): w_ios_strength_1
    //    - Pair C (triage candidate with start diff > 15m and review-only subtype): w_ios_triage_1 & w_and_triage_1
    //    - Pair D (auto-matched cycling pair later split / keep-separate): w_ios_cycle_1 & w_and_cycle_1
    //    - Workout E (will receive a review then be deleted in dedupe_engine -> orphaned review): w_ios_orphan_1
    //    - Workout F (soft-deleted raw workout): w_and_deleted_1
    db.conn()
        .execute(
            "INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, originating_app, device_kind,
                raw_activity_type, canonical_subtype, is_indoor, title, start_time, end_time,
                start_zone_offset_sec, end_zone_offset_sec, elapsed_duration_sec, active_duration_sec,
                reported_distance_m, gps_distance_m, active_calories_kcal, total_calories_kcal,
                avg_hr_bpm, max_hr_bpm, elevation_gain_m, route_status, route_revision,
                source_route_revision, sync_version, source_revision, is_deleted, ingested_at
             ) VALUES
                ('w_ios_run_1', 'ios', '11111111-1111-4111-8111-111111111101', 'watch_alpha', 'Synthetic Workout App', 'watch_or_wearable',
                 'running', 'running', 0, ?1, '2026-12-30T07:00:00Z', '2026-12-30T07:40:00Z',
                 -28800, -28800, 2400, 2360, 8000.0, 7985.5, 540.0, 620.0,
                 152.5, 178.0, 85.2, 'complete', 2, 2, 2, 2, 0, ?2),
                ('w_and_run_1', 'android', 'hc-run-001', 'watch_beta', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_RUNNING', 'running', 0, ?1, '2026-12-30T07:01:00Z', '2026-12-30T07:41:00Z',
                 -28800, -28800, 2400, 2380, 8040.0, 8010.0, 535.0, 615.0,
                 151.0, 176.0, 82.0, 'pending_foreground_consent', 1, 1, 1, 1, 0, ?2),
                ('w_ios_strength_1', 'ios', '11111111-1111-4111-8111-111111111102', 'watch_alpha', 'Synthetic Workout App', 'watch_or_wearable',
                 'traditionalStrengthTraining', 'strength_training', 1, 'Synthetic Upper Strength',
                 '2026-12-30T10:01:00Z', '2026-12-30T10:44:00Z',
                 -28800, -28800, 2580, 2500, NULL, NULL, 310.0, 390.0,
                 124.0, 156.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_ios_triage_1', 'ios', '11111111-1111-4111-8111-111111111103', 'watch_alpha', 'Synthetic Workout App', 'watch_or_wearable',
                 'running', 'running', 0, 'Synthetic Midday Jog',
                 '2026-12-30T12:00:00Z', '2026-12-30T12:40:00Z',
                 -28800, -28800, 2400, 2400, 4800.0, NULL, 320.0, 380.0,
                 140.0, 160.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_and_triage_1', 'android', 'hc-triage-001', 'watch_beta', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_WALKING', 'walking', 0, 'Synthetic Midday Walk',
                 '2026-12-30T12:18:00Z', '2026-12-30T13:00:00Z',
                 -28800, -28800, 2520, 2520, 3200.0, NULL, 210.0, 260.0,
                 112.0, 128.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_ios_cycle_1', 'ios', '11111111-1111-4111-8111-111111111104', 'watch_alpha', 'Synthetic Workout App', 'watch_or_wearable',
                 'cycling', 'cycling', 1, 'Synthetic Indoor Ride A',
                 '2026-12-30T15:00:00Z', '2026-12-30T15:35:00Z',
                 -28800, -28800, 2100, 2100, 12000.0, NULL, 410.0, 470.0,
                 145.0, 168.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_and_cycle_1', 'android', 'hc-cycle-001', 'watch_beta', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_BIKING_STATIONARY', 'cycling', 1, 'Synthetic Indoor Ride B',
                 '2026-12-30T15:00:30Z', '2026-12-30T15:35:30Z',
                 -28800, -28800, 2100, 2100, 11900.0, NULL, 405.0, 465.0,
                 144.0, 167.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_ios_orphan_1', 'ios', '11111111-1111-4111-8111-111111111105', 'watch_alpha', 'Synthetic Workout App', 'watch_or_wearable',
                 'yoga', 'yoga', 1, 'Synthetic Evening Mobility',
                 '2026-12-30T17:00:00Z', '2026-12-30T17:30:00Z',
                 -28800, -28800, 1800, 1800, NULL, NULL, 95.0, 130.0,
                 96.0, 112.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_and_deleted_1', 'android', 'hc-del-001', 'watch_beta', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_WALKING', 'walking', 0, 'Synthetic Deleted Stroll',
                 '2026-12-30T18:00:00Z', '2026-12-30T18:15:00Z',
                 -28800, -28800, 900, 900, 1100.0, NULL, 65.0, 85.0,
                 98.0, 110.0, NULL, 'none', 0, 0, 1, 2, 1, ?2)",
            params![PLAINTEXT_WORKOUT_TITLE, now],
        )
        .unwrap();

    // 4. Workout streams (HR samples, GPS points, splits, pause intervals).
    let hr_stream = json!([
        {"t": "2026-12-30T07:05:00Z", "bpm": 146.0},
        {"t": "2026-12-30T07:20:00Z", "bpm": 158.0},
        {"t": "2026-12-30T07:35:00Z", "bpm": 164.0}
    ])
    .to_string();
    let gps_stream = json!([
        {"t": "2026-12-30T07:00:00Z", "lat": 37.7749, "lon": -122.4194, "alt_m": 12.0},
        {"t": "2026-12-30T07:20:00Z", "lat": 37.7810, "lon": -122.4110, "alt_m": 28.5}
    ])
    .to_string();
    let splits_stream = json!([
        {"split": 1, "distance_m": 1000.0, "duration_sec": 298},
        {"split": 2, "distance_m": 1000.0, "duration_sec": 295}
    ])
    .to_string();
    let pauses_stream = json!([
        {"start": "2026-12-30T07:18:00Z", "end": "2026-12-30T07:18:40Z"}
    ])
    .to_string();
    db.conn()
        .execute(
            "INSERT INTO workout_streams (
                workout_id, hr_samples_json, gps_points_json, splits_json,
                pause_intervals_json, route_revision, stream_sha256, updated_at
             ) VALUES ('w_ios_run_1', ?1, ?2, ?3, ?4, 2, 'synthetic_stream_sha256_run1', ?5)",
            params![hr_stream, gps_stream, splits_stream, pauses_stream, now],
        )
        .unwrap();

    // 5. Passive activity samples (steps, active_calories_kcal, distance_walk_run_m) & raw HR samples.
    db.conn()
        .execute(
            "INSERT INTO raw_activity_samples (
                id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                start_time, end_time, start_zone_offset_sec, end_zone_offset_sec, tz_name,
                int_value, real_value, recording_method, source_revision, is_deleted, ingested_at
             ) VALUES
                ('act_steps_ios', 'ios', 'hk-steps-001', 'watch_alpha', 'watch', 'steps',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 720, NULL, 'active_watch', 1, 0, ?1),
                ('act_steps_and', 'android', 'hc-steps-001', 'watch_beta', 'watch', 'steps',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 690, NULL, 'active_watch', 1, 0, ?1),
                ('act_kcal_ios', 'ios', 'hk-kcal-001', 'watch_alpha', 'watch', 'active_calories_kcal',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 NULL, 48.5, 'active_watch', 1, 0, ?1),
                ('act_dist_ios', 'ios', 'hk-dist-001', 'watch_alpha', 'watch', 'distance_walk_run_m',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 NULL, 560.25, 'active_watch', 1, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_hr_samples (
                id, ecosystem, origin_record_id, workout_origin_id, device_id,
                sample_time, bpm, is_deleted, ingested_at
             ) VALUES
                ('hr_ios_1', 'ios', 'hk-hr-001', NULL, 'watch_alpha', '2026-12-30T09:05:00Z', 68.5, 0, ?1),
                ('hr_and_1', 'android', 'hc-hr-001', NULL, 'watch_beta', '2026-12-30T09:10:00Z', 70.0, 0, ?1)",
            [now],
        )
        .unwrap();

    // 6. Sleep sessions: overlapping night sleep (staged watch_alpha beats unstaged watch_beta) + afternoon nap.
    let night_stages = serde_json::to_string(&vec![
        SleepStageSegment {
            start_ms: 1_798_588_800_000,
            end_ms: 1_798_596_000_000,
            stage: SleepStageKind::Deep,
        },
        SleepStageSegment {
            start_ms: 1_798_596_000_000,
            end_ms: 1_798_606_800_000,
            stage: SleepStageKind::Core,
        },
        SleepStageSegment {
            start_ms: 1_798_606_800_000,
            end_ms: 1_798_614_000_000,
            stage: SleepStageKind::Rem,
        },
    ])
    .unwrap();
    db.conn()
        .execute(
            "INSERT INTO raw_sleep_sessions (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                start_ms, end_ms, asleep_duration_ms, in_bed_duration_ms, stages_json,
                source_revision, is_deleted, updated_at
             ) VALUES
                ('sl_night_ios', 'ios', 'hk-sleep-night-1', 'watch_alpha', 'watch_or_wearable', 'Synthetic Health',
                 1798588800000, 1798614000000, 24000000, 25200000, ?1, 3, 0, ?2),
                ('sl_night_and', 'android', 'hc-sleep-night-1', 'watch_beta', 'watch_or_wearable', 'Synthetic Tracker',
                 1798589100000, 1798613700000, 23400000, NULL, '[]', 2, 0, ?2),
                ('sl_nap_ios', 'ios', 'hk-sleep-nap-1', 'watch_alpha', 'watch_or_wearable', 'Synthetic Health',
                 1798639200000, 1798641900000, 2400000, 2700000, '[]', 1, 0, ?2)",
            params![night_stages, now],
        )
        .unwrap();

    // 7. Multi-method / multi-device HRV (rmssd + sdnn) and RHR samples with Schema v6
    //    `source_revision` values plus `health_sample_tombstones` for sleep, HRV, and RHR.
    db.conn()
        .execute(
            "INSERT INTO raw_hrv_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                method, recorded_date, recorded_at_ms, value_ms, source_revision, is_deleted, updated_at
             ) VALUES
                ('hrv_sdnn_ios', 'ios', 'hk-hrv-1', 'watch_alpha', 'watch_or_wearable', 'Synthetic Health',
                 'sdnn', '2026-12-30', 1798614600000, 64.2, 4, 0, ?1),
                ('hrv_rmssd_and', 'android', 'hc-hrv-1', 'watch_beta', 'watch_or_wearable', 'Synthetic Tracker',
                 'rmssd', '2026-12-30', 1798614900000, 52.8, 2, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_rhr_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                recorded_date, recorded_at_ms, bpm, source_revision, is_deleted, updated_at
             ) VALUES
                ('rhr_ios_1', 'ios', 'hk-rhr-1', 'watch_alpha', 'watch_or_wearable', 'Synthetic Health',
                 '2026-12-30', 1798615200000, 51.0, 5, 0, ?1),
                ('rhr_and_1', 'android', 'hc-rhr-1', 'watch_beta', 'watch_or_wearable', 'Synthetic Tracker',
                 '2026-12-30', 1798615500000, 52.5, 2, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_vital_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                metric_type, value_kind, value, secondary_value, unit, recorded_date,
                recorded_at_ms, end_at_ms, zone_offset_sec, tz_name, recording_method,
                metadata_json, source_revision, is_deleted, updated_at
             ) VALUES
                ('vit_skin_ios', 'ios', 'hk-skin-1', 'watch_alpha', 'watch_or_wearable', 'Synthetic Health',
                 'skin_temperature', 'delta', -0.25, NULL, 'degC', '2026-12-30',
                 1798614000000, NULL, -28800, 'America/Los_Angeles', 'auto', '{}', 2, 0, ?1),
                ('vit_spo2_and', 'android', 'hc-spo2-1', 'watch_beta', 'watch_or_wearable', 'Synthetic Tracker',
                 'oxygen_saturation', 'point', 98.0, NULL, 'percent', '2026-12-30',
                 1798614200000, NULL, -28800, 'America/Los_Angeles', 'auto', '{}', 1, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_body_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                metric_type, value_kind, value, secondary_value, unit, recorded_date,
                recorded_at_ms, zone_offset_sec, tz_name, recording_method,
                metadata_json, source_revision, is_deleted, updated_at
             ) VALUES
                ('body_wt_ios', 'ios', 'hk-wt-1', 'phone_ios_1', 'phone', 'Synthetic Scale',
                 'body_mass', 'point', 72.4, NULL, 'kg', '2026-12-30',
                 1798616000000, -28800, 'America/Los_Angeles', 'auto', '{}', 3, 0, ?1),
                ('body_bp_and', 'android', 'hc-bp-1', 'phone_and_1', 'phone', 'Synthetic Cuff',
                 'blood_pressure', 'paired', 118.0, 76.0, 'mmHg', '2026-12-30',
                 1798616100000, -28800, 'America/Los_Angeles', 'auto', '{}', 2, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO health_sample_tombstones (
                ecosystem, entity_type, origin_record_id, revision, deleted_at
             ) VALUES
                ('ios', 'sleep', 'hk-sleep-deleted-1', 4, ?1),
                ('ios', 'hrv', 'hk-hrv-deleted-1', 3, ?1),
                ('android', 'rhr', 'hc-rhr-deleted-1', 2, ?1),
                ('android', 'vital', 'oxygen_saturation:hc-spo2-deleted-1', 2, ?1),
                ('ios', 'body', 'body_mass:hk-wt-deleted-1', 2, ?1)",
            [now],
        )
        .unwrap();

    // 8. Hearth Fit training data: gyms, routines, workouts (completed + active), sets, preferences,
    //    reviews (training + imported), and healthkit_workout_links.
    db.conn()
        .execute(
            "INSERT INTO training_gyms (
                id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                single_dumbbell, bar_plates_json, bar_plate_pairs_json, use_plate_increments,
                custom_ranges_json, source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES (
                'gym_synth_1', 'Synthetic Garage Gym', 'lb', '[\"barbell\",\"dumbbells\",\"bench\"]',
                '{\"min\":45,\"max\":315,\"step\":5}', '{\"min\":10,\"max\":90,\"step\":5}',
                0, '[45,25,10,5,2.5]', '{\"45\":2,\"25\":1,\"10\":2}', 1,
                '{\"kettlebell\":{\"min\":20,\"max\":60,\"step\":10}}',
                'ios', 'phone_ios_1', 2, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_routines (
                id, name, split, minutes, unit, source_gym_name, default_mode, lifts_json,
                source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES (
                'routine_synth_1', 'Synthetic Upper Push', 'Upper', 45, 'lb', 'Synthetic Garage Gym',
                'adapt', '[{\"exercise\":\"Synthetic Barbell Incline Press\",\"sets\":3,\"reps\":8}]',
                'ios', 'phone_ios_1', 1, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_workouts (
                id, status, gym_id, split, minutes, plan_json, started_at, finished_at,
                prepared_set_json, rest_started_at, rest_until, source_platform, source_device_id,
                origin_record_id, revision, is_deleted, updated_at
             ) VALUES
                ('tw_completed_1', 'completed', 'gym_synth_1', 'Upper', 45,
                 '{\"gym\":{\"unit\":\"lb\"},\"blocks\":[{\"exercise\":\"Synthetic Barbell Incline Press\"}]}',
                 '2026-12-30T10:00:00Z', '2026-12-30T10:45:00Z', NULL, NULL, NULL,
                 'ios', 'phone_ios_1', 'hf-workout-001', 2, 0, ?1),
                ('tw_active_1', 'active', 'gym_synth_1', 'Lower', 40,
                 '{\"gym\":{\"unit\":\"lb\"},\"blocks\":[{\"exercise\":\"Synthetic Goblet Squat\"}]}',
                 '2026-12-30T19:30:00Z', NULL,
                 '{\"exercise\":\"Synthetic Goblet Squat\",\"load\":60,\"reps\":10}',
                 '2026-12-30T19:35:00Z', '2026-12-30T19:37:00Z',
                 'android', 'phone_and_1', 'hf-workout-002', 1, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_sets (
                id, workout_id, completed_index, exercise, load, reps, is_warmup,
                reps_in_reserve, logged_at, source_platform, source_device_id, revision,
                is_deleted, updated_at
             ) VALUES
                ('tset_1', 'tw_completed_1', 0, ?1, 95.0, 10, 1, 4, '2026-12-30T10:06:00Z',
                 'ios', 'phone_ios_1', 1, 0, ?2),
                ('tset_2', 'tw_completed_1', 1, ?1, 155.0, 8, 0, 2, '2026-12-30T10:12:00Z',
                 'ios', 'phone_ios_1', 1, 0, ?2)",
            params![PLAINTEXT_EXERCISE_NAME, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_preferences (
                scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
             ) VALUES
                ('global', 'default_rest_seconds', '120', 'ios', 'phone_ios_1', 1, ?1),
                ('global', 'preferred_unit', '\"lb\"', 'ios', 'phone_ios_1', 1, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_reviews (
                review_id, target_kind, training_workout_id, ecosystem, external_workout_id,
                review_namespace, opaque_key_hash, split, custom_muscles_json, effort,
                feelings_json, notes, source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES
                ('rev_strength_1', 'training_workout', 'tw_completed_1', NULL, NULL,
                 'ns-synth-1', NULL, 'Upper', '[\"chest\",\"shoulders\"]', 4,
                 '{\"pump\":4,\"energy\":5}', ?1, 'ios', 'phone_ios_1', 1, 0, ?2),
                ('rev_imported_run_1', 'imported_workout', NULL, 'ios', '11111111-1111-4111-8111-111111111101',
                 'ns-synth-1', 'opaque_hash_run_1', 'Cardio', '[\"calves\"]', 3,
                 '{\"recovery\":4}', 'Synthetic steady aerobic cadence', 'ios', 'phone_ios_1', 1, 0, ?2)",
            params![PLAINTEXT_REVIEW_NOTE, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO healthkit_workout_links (
                ecosystem, external_workout_id, canonical_workout_id, raw_workout_id,
                training_workout_id, link_source, created_at, updated_at
             ) VALUES (
                'ios', '11111111-1111-4111-8111-111111111102', 'cw_strength_legacy',
                'w_ios_strength_1', 'tw_completed_1', 'migration_v3', ?1, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_day_plan_overrides (
                date, kind, source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES ('2026-12-30', 'cardio', 'ios', 'phone_ios_1', 1, 0, ?1)",
            [now],
        )
        .unwrap();

    // 9. Reconciliation, triage, conflict, mirror & tombstone SQL tables.
    db.conn()
        .execute(
            "INSERT INTO workout_pairs (
                id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio,
                overlap_b_ratio, reason, created_at, updated_at
             ) VALUES
                ('pair_run_1', 'w_ios_run_1', 'w_and_run_1', 'auto_matched', 0.975, 0.975, 'high overlap run', ?1, ?1),
                ('pair_triage_1', 'w_ios_triage_1', 'w_and_triage_1', 'needs_review', 0.55, 0.52, 'start diff exceeded', ?1, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO manual_unpair_rules (ios_workout_id, android_workout_id, reason, created_at)
             VALUES ('w_ios_cycle_1', 'w_and_cycle_1', 'user confirmed separate sessions', ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO comparison_reports (
                pair_id, algo_version, ios_sync_version, android_sync_version, route_revision,
                summary_json, hr_analysis_json, gps_analysis_json, splits_json, computed_at
             ) VALUES (
                'pair_run_1', 'v1.2', 2, 1, 2,
                '{\"distance_delta_m\":40.0}', '{\"avg_hr_delta_bpm\":1.5}',
                '{\"hausdorff_m\":6.2}', '[{\"split\":1,\"delta_sec\":2}]', ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO sync_targets (
                id, entity_type, canonical_id, target_ecosystem, desired_state, desired_revision,
                applied_revision, content_hash, state, updated_at
             ) VALUES (
                'st_run_1', 'workout', 'w_ios_run_1', 'android', 'upsert', 2, 2,
                'hash_target_run_1', 'synced', ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO mirror_components (
                id, target_id, component_kind, sync_identifier, destination_record_type,
                destination_local_id, desired_revision, applied_revision, content_hash,
                is_deleted, updated_at
             ) VALUES (
                'mc_run_1', 'st_run_1', 'workout', 'pb:workout:w_ios_run_1:android',
                'ExerciseSessionRecord', 'hc-mirror-run-001', 2, 2, 'hash_mc_run_1', 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO tombstones (
                ecosystem, entity_type, origin_record_id, classification, revision, deleted_at
             ) VALUES (
                'android', 'workout', 'hc-del-001', 'source_deletion', 2, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_tombstones (
                entity_type, entity_id, deleted_revision, deleted_by_device_id,
                pre_delete_snapshot_json, deleted_at
             ) VALUES (
                'training_routine', 'routine_deleted_1', 3, 'phone_ios_1',
                '{\"id\":\"routine_deleted_1\",\"name\":\"Synthetic Retired Split\"}', ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO triage_decision_log (
                pair_key, ios_workout_id, android_workout_id, decision, vault_revision,
                decided_by_device_id, updated_at
             ) VALUES (
                'w_ios_cycle_1|w_and_cycle_1', 'w_ios_cycle_1', 'w_and_cycle_1', 'keep_separate',
                4, 'phone_ios_1', ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO sync_conflicts (
                conflict_id, entity_type, entity_id, field_name, conflict_kind, base_revision,
                accepted_revision, accepted_value_json, accepted_by_device_id,
                incoming_value_json, incoming_by_device_id, incoming_mutation_id, status,
                resolved_value_json, resolved_by_device_id, resolved_revision, created_at, resolved_at
             ) VALUES (
                'sc_open_1', 'training_workout', 'tw_completed_1', 'split', 'concurrent_field_edit',
                1, 2, '\"Upper\"', 'phone_ios_1', '\"Push\"', 'phone_and_1', 'mut_and_001',
                'open', NULL, NULL, NULL, ?1, NULL
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO canonical_triage_decisions (
                target_key, decision_id, action_json, decided_by_device_id, base_revision,
                applied_revision, status, decided_at, updated_at
             ) VALUES (
                'pair:cycle_1', 'dec-001', '{\"KeepSeparate\":{\"keys\":[]}}',
                'phone_ios_1', 1, 2, 'applied', ?1, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO canonical_triage_conflicts (
                conflict_id, target_key, base_revision,
                proposal_a_device_id, proposal_a_mutation_id, proposal_a_action_json, proposal_a_decided_at,
                proposal_b_device_id, proposal_b_mutation_id, proposal_b_action_json, proposal_b_decided_at,
                status, resolved_action_json, resolved_by_device_id, created_revision,
                resolved_revision, created_at, resolved_at
             ) VALUES (
                'ctc_open_1', 'pair:triage_1', 1,
                'phone_ios_1', 'cmut_a_1', '{\"KeepSeparate\":{\"keys\":[]}}', ?1,
                'phone_and_1', 'cmut_b_1', '{\"Merge\":{\"keys\":[],\"manual_primary\":null}}', ?1,
                'open', NULL, NULL, 2, NULL, ?1, NULL
             )",
            [now],
        )
        .unwrap();

    // 10. Sync Vault tables into `hearth_dedupe` engine, then exercise manual primary,
    //     keep-separate split, and orphaned review retention inside `dedupe_engine_state`.
    let sync_summary = sync_vault_to_dedupe_engine(&mut db).expect("sync vault to dedupe engine");
    assert!(sync_summary.state_changed);
    assert!(sync_summary.canonical_workout_count >= 5);
    assert_eq!(sync_summary.unresolved_triage_count, 1);

    {
        let store = SqlCipherDedupeStore::new(db.conn());
        let mut engine = hearth_dedupe::DedupeEngine::new(store).expect("load dedupe engine");

        // 10a. Set manual primary on the auto-matched run canonical workout.
        let run_ios_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "11111111-1111-4111-8111-111111111101",
        );
        let run_and_key = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-run-001");
        let run_cid = engine
            .canonical_workouts()
            .iter()
            .find(|cw| {
                cw.source_keys.contains(&run_ios_key) && cw.source_keys.contains(&run_and_key)
            })
            .expect("auto-matched run canonical workout")
            .id
            .clone();
        engine
            .apply_triage_action(TriageAction::SetManualPrimary {
                canonical_id: run_cid,
                primary_key: run_and_key,
            })
            .expect("set manual primary");

        // 10b. Split the auto-matched indoor cycling pair -> records keep_separate_pairs & decision_log.
        let cycle_ios_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "11111111-1111-4111-8111-111111111104",
        );
        let cycle_and_key = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-cycle-001");
        let cycle_cid = engine
            .canonical_workouts()
            .iter()
            .find(|cw| {
                cw.source_keys.contains(&cycle_ios_key) && cw.source_keys.contains(&cycle_and_key)
            })
            .expect("auto-matched cycling canonical workout")
            .id
            .clone();
        engine
            .apply_triage_action(TriageAction::Split {
                canonical_id: cycle_cid,
            })
            .expect("split cycling pair into keep-separate");

        // 10c. Attach a review to w_ios_orphan_1, then delete w_ios_orphan_1 so the review becomes orphaned.
        let orphan_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "11111111-1111-4111-8111-111111111105",
        );
        let orphan_cid = engine
            .canonical_workouts()
            .iter()
            .find(|cw| cw.source_keys.contains(&orphan_key))
            .expect("orphan candidate canonical workout")
            .id
            .clone();
        engine
            .attach_review(WorkoutReview {
                review_id: "rev_orphan_1".to_string(),
                linked_canonical_id: Some(orphan_cid),
                linked_healthkit_uuid: Some("11111111-1111-4111-8111-111111111105".to_string()),
                effort: Some(2),
                focus: Some("Mobility".to_string()),
                notes: Some("Synthetic orphaned mobility note".to_string()),
            })
            .expect("attach review before deleting source");
        engine
            .delete_source_record(&orphan_key, 1_798_662_000_000, 2)
            .expect("delete source to produce orphaned review");
    }

    // 11. Store an encrypted secret in `secrets` table via EncryptedSqlVault.
    drop(db);
    let shared_db = Arc::new(Mutex::new(
        Database::open_file(db_path, master_key).expect("reopen db for secret vault"),
    ));
    let secret_vault = EncryptedSqlVault::new(shared_db, master_key).expect("init secret vault");
    secret_vault
        .set(SENTINEL_SECRET_KEY, SENTINEL_SECRET_PLAINTEXT)
        .expect("store encrypted secret");
}

fn normalized_for_comparison(mut export: FullVaultExport) -> FullVaultExport {
    export.exported_at = "NORMALIZED".to_string();
    export
}

#[test]
fn full_vault_export_covers_all_data_types_and_excludes_all_secrets() {
    let tmp = tempfile::tempdir().unwrap();
    let db_path = tmp.path().join("live").join("pulsebridge.db");
    let export_path = tmp.path().join("exports").join("full_vault_export.json");
    let master_key = MasterKey::from_bytes([0x4A; 32]);

    seed_comprehensive_v5_vault(&db_path, &master_key);

    let db = Database::open_file(&db_path, &master_key).unwrap();

    // Capture raw encrypted secret nonce/ciphertext hex to confirm it never appears in export JSON.
    let (secret_nonce, secret_ct): (Vec<u8>, Vec<u8>) = db
        .conn()
        .query_row(
            "SELECT nonce, ciphertext FROM secrets WHERE key = ?1",
            [SENTINEL_SECRET_KEY],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .unwrap();

    let exported = write_full_vault_export(&db, &export_path).expect("write full vault export");
    assert_eq!(exported.format_version, FULL_EXPORT_FORMAT_VERSION);
    assert_eq!(exported.export_kind, FULL_EXPORT_KIND);
    assert_eq!(exported.schema_version, LATEST_SCHEMA_VERSION);
    assert!(exported.canonical_revision >= 4);

    // Check 0600 permissions on exported plaintext JSON file on Unix.
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = fs::metadata(&export_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600, "full export JSON must have 0600 permissions");
    }

    // Verify JSON deserializes cleanly and round-trips identically (including dedupe_engine_state).
    let raw_json = fs::read_to_string(&export_path).unwrap();
    let parsed: FullVaultExport =
        serde_json::from_str(&raw_json).expect("deserialize FullVaultExport from pretty JSON");
    assert_eq!(parsed, exported);

    // Verify EVERY single vault data type is populated and matches expected counts & fields.
    assert_eq!(exported.devices.len(), 4);
    assert_eq!(exported.policy_versions.len(), 2);
    assert!(exported.canonical_workouts.len() >= 5);
    assert!(exported.reconciled_passive_intervals.len() >= 4);
    assert_eq!(exported.reconciled_sleep_sessions.len(), 2);
    assert_eq!(exported.canonical_triage_items.len(), 1);
    assert_eq!(
        exported.canonical_triage_items[0].status,
        TriageStatus::Unresolved
    );
    assert_eq!(exported.orphaned_reviews.len(), 1);
    assert_eq!(
        exported.orphaned_reviews[0].review.review_id,
        "rev_orphan_1"
    );
    assert_eq!(
        exported.orphaned_reviews[0].status,
        OrphanedReviewStatus::PromptKeepOrDelete
    );

    assert_eq!(exported.raw_workouts.len(), 9);
    assert!(exported.raw_workouts.iter().any(|w| w.is_deleted));
    let run_raw = exported
        .raw_workouts
        .iter()
        .find(|w| w.id == "w_ios_run_1")
        .unwrap();
    assert_eq!(
        run_raw.originating_app.as_deref(),
        Some("Synthetic Workout App")
    );
    assert_eq!(run_raw.device_kind, "watch_or_wearable");
    assert_eq!(run_raw.route_status, "complete");
    assert_eq!(run_raw.route_revision, 2);

    assert_eq!(exported.workout_streams.len(), 1);
    assert_eq!(
        exported.workout_streams[0]
            .hr_samples
            .as_array()
            .unwrap()
            .len(),
        3
    );
    assert_eq!(
        exported.workout_streams[0]
            .gps_points
            .as_array()
            .unwrap()
            .len(),
        2
    );
    assert_eq!(exported.raw_activity_samples.len(), 4);
    assert_eq!(exported.raw_hr_samples.len(), 2);
    assert_eq!(exported.raw_sleep_sessions.len(), 3);
    assert!(exported
        .raw_sleep_sessions
        .iter()
        .any(|s| s.origin_record_id == "hk-sleep-night-1" && s.source_revision == 3));
    assert_eq!(exported.raw_hrv_samples.len(), 2);
    assert!(exported
        .raw_hrv_samples
        .iter()
        .any(|s| s.method == "rmssd" && s.device_id == "watch_beta" && s.source_revision == 2));
    assert!(exported
        .raw_hrv_samples
        .iter()
        .any(|s| s.method == "sdnn" && s.device_id == "watch_alpha" && s.source_revision == 4));
    assert_eq!(exported.raw_rhr_samples.len(), 2);
    assert!(exported
        .raw_rhr_samples
        .iter()
        .any(|s| s.origin_record_id == "hk-rhr-1" && s.source_revision == 5));
    assert!(exported
        .raw_rhr_samples
        .iter()
        .any(|s| s.origin_record_id == "hc-rhr-1" && s.source_revision == 2));
    assert_eq!(exported.raw_vital_samples.len(), 2);
    assert!(exported
        .raw_vital_samples
        .iter()
        .any(|s| s.metric_type == "skin_temperature" && s.value_kind == "delta"));
    assert_eq!(exported.raw_body_samples.len(), 2);
    assert!(exported
        .raw_body_samples
        .iter()
        .any(|s| s.metric_type == "blood_pressure" && s.secondary_value == Some(76.0)));

    assert_eq!(exported.training_gyms.len(), 1);
    assert_eq!(exported.training_routines.len(), 1);
    assert_eq!(exported.training_workouts.len(), 2);
    assert_eq!(exported.training_sets.len(), 2);
    assert_eq!(exported.training_preferences.len(), 2);
    assert_eq!(exported.training_reviews.len(), 2);
    assert_eq!(exported.healthkit_workout_links.len(), 1);
    assert_eq!(exported.training_day_plan_overrides.len(), 1);
    assert_eq!(exported.training_day_plan_overrides[0].date, "2026-12-30");
    assert_eq!(exported.training_day_plan_overrides[0].kind, "cardio");

    // Verify dedupe_engine_state carries manual primary, keep-separate pairs, decision log,
    // orphaned review, and tombstone cleanly through JSON serialization.
    assert_eq!(exported.dedupe_engine_state.auto_manual_primaries.len(), 1);
    assert_eq!(exported.dedupe_engine_state.keep_separate_pairs.len(), 1);
    assert_eq!(exported.dedupe_engine_state.decision_log.len(), 2);
    assert_eq!(exported.dedupe_engine_state.orphaned_reviews.len(), 1);
    assert!(exported.dedupe_engine_state.tombstones.len() >= 2);
    assert!(exported
        .canonical_workouts
        .iter()
        .any(|cw| cw.manual_primary.is_some()));

    assert_eq!(exported.workout_pairs.len(), 2);
    assert_eq!(exported.manual_unpair_rules.len(), 1);
    assert_eq!(exported.comparison_reports.len(), 1);
    assert_eq!(exported.mirror_components.len(), 1);
    assert_eq!(exported.tombstones.len(), 1);
    assert_eq!(exported.training_tombstones.len(), 1);
    assert_eq!(
        exported.training_tombstones[0].entity_type,
        "training_routine"
    );
    assert_eq!(
        exported.training_tombstones[0].entity_id,
        "routine_deleted_1"
    );
    assert_eq!(exported.training_tombstones[0].deleted_revision, 3);
    assert_eq!(
        exported.training_tombstones[0].pre_delete_snapshot["name"],
        "Synthetic Retired Split"
    );
    assert_eq!(exported.counts.get("training_tombstones"), Some(&1));
    assert_eq!(exported.health_sample_tombstones.len(), 5);
    assert_eq!(exported.counts.get("health_sample_tombstones"), Some(&5));
    assert!(exported.health_sample_tombstones.iter().any(|t| {
        t.ecosystem == "ios"
            && t.entity_type == "sleep"
            && t.origin_record_id == "hk-sleep-deleted-1"
            && t.revision == 4
    }));
    assert!(exported.health_sample_tombstones.iter().any(|t| {
        t.ecosystem == "ios"
            && t.entity_type == "hrv"
            && t.origin_record_id == "hk-hrv-deleted-1"
            && t.revision == 3
    }));
    assert!(exported.health_sample_tombstones.iter().any(|t| {
        t.ecosystem == "android"
            && t.entity_type == "rhr"
            && t.origin_record_id == "hc-rhr-deleted-1"
            && t.revision == 2
    }));
    assert_eq!(exported.canonical_triage_decisions.len(), 1);
    assert_eq!(exported.canonical_triage_conflicts.len(), 1);
    assert_eq!(exported.triage_decision_log.len(), 1);
    assert_eq!(exported.sync_conflicts.len(), 1);

    // Counts map matches every non-zero section.
    for (section, count) in &exported.counts {
        assert!(*count > 0, "expected non-zero export count for '{section}'");
    }

    // Security check: ZERO occurrences of master key, api_token_hash, e2ee pubkey,
    // pairing session secrets, or encrypted secrets plaintext/ciphertext in exported JSON!
    assert!(!raw_json.contains(&master_key.to_hex()));
    assert!(!raw_json.contains(SENTINEL_API_TOKEN_HASH_IOS));
    assert!(!raw_json.contains(SENTINEL_API_TOKEN_HASH_AND));
    assert!(!raw_json.contains("api_token_hash"));
    assert!(!raw_json.contains(SENTINEL_E2EE_PUBKEY_IOS));
    assert!(!raw_json.contains(SENTINEL_PAIRING_CODE_HASH));
    assert!(!raw_json.contains(SENTINEL_SECRET_KEY));
    assert!(!raw_json.contains(SENTINEL_SECRET_PLAINTEXT));
    assert!(!raw_json.contains(&hex::encode(&secret_ct)));
    assert!(!raw_json.contains(&hex::encode(&secret_nonce)));
}

#[test]
fn encrypted_vault_backup_and_clean_vault_restore_reproduce_identical_vault_state() {
    let tmp = tempfile::tempdir().unwrap();
    let live_db_path = tmp.path().join("live").join("pulsebridge.db");
    let backup_dir = tmp.path().join("backup");
    let clean_db_path = tmp.path().join("clean_vault").join("pulsebridge.db");
    let master_key = MasterKey::from_bytes([0x5B; 32]);
    let wrong_key = MasterKey::from_bytes([0x99; 32]);

    seed_comprehensive_v5_vault(&live_db_path, &master_key);

    // Capture source vault views and full export before backup.
    let (
        src_canonical_workouts,
        src_reconciled_passive,
        src_reconciled_sleep,
        src_triage_items,
        src_orphaned_reviews,
        src_canonical_rev,
        src_full_export,
    ) = {
        let src_db = Database::open_file(&live_db_path, &master_key).unwrap();
        let workouts = get_canonical_workouts(&src_db).unwrap();
        let passive = get_reconciled_passive(&src_db).unwrap();
        let sleep = get_reconciled_sleep(&src_db).unwrap();
        let triage = get_canonical_triage_items(&src_db).unwrap();
        let orphaned = load_dedupe_snapshot(&src_db).unwrap().orphaned_reviews;
        let rev = get_canonical_revision(&src_db).unwrap();
        let export = export_full_vault(&src_db).unwrap();
        (workouts, passive, sleep, triage, orphaned, rev, export)
    };

    // 1. Create encrypted vault backup.
    let manifest = create_encrypted_vault_backup(&live_db_path, &master_key, &backup_dir)
        .expect("create encrypted vault backup");
    assert_eq!(
        manifest.pre_migration_state.schema_version,
        LATEST_SCHEMA_VERSION
    );
    assert_eq!(
        manifest
            .pre_migration_state
            .tables
            .get("health_sample_tombstones")
            .map(|d| d.row_count),
        Some(5)
    );
    assert_eq!(
        manifest
            .pre_migration_state
            .tables
            .get("raw_vital_samples")
            .map(|d| d.row_count),
        Some(2)
    );
    assert_eq!(
        manifest
            .pre_migration_state
            .tables
            .get("raw_body_samples")
            .map(|d| d.row_count),
        Some(2)
    );
    assert!(manifest.phone_snapshots.is_empty());

    let backup_db_path = backup_dir.join("pulsebridge.db");
    let manifest_path = backup_dir.join("backup_manifest.json");
    assert!(backup_db_path.exists());
    assert!(manifest_path.exists());

    // Verify 0600 permissions on both pulsebridge.db and backup_manifest.json on Unix.
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let db_mode = fs::metadata(&backup_db_path).unwrap().permissions().mode() & 0o777;
        let mf_mode = fs::metadata(&manifest_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(db_mode, 0o600, "backup pulsebridge.db must have 0600 perms");
        assert_eq!(mf_mode, 0o600, "backup_manifest.json must have 0600 perms");
    }

    // Verify backup DB is encrypted: wrong MasterKey fails and plaintext health strings do not
    // appear anywhere in the raw backup DB bytes or manifest.
    assert!(Database::open_file_readonly(&backup_db_path, &wrong_key).is_err());
    let raw_backup_db_bytes = fs::read(&backup_db_path).unwrap();
    let raw_manifest_text = fs::read_to_string(&manifest_path).unwrap();
    for sensitive in [
        PLAINTEXT_WORKOUT_TITLE,
        PLAINTEXT_EXERCISE_NAME,
        PLAINTEXT_REVIEW_NOTE,
        SENTINEL_SECRET_PLAINTEXT,
        &master_key.to_hex(),
    ] {
        assert!(
            !raw_backup_db_bytes
                .windows(sensitive.len())
                .any(|w| w == sensitive.as_bytes()),
            "raw encrypted backup DB must not contain plaintext '{sensitive}'"
        );
        assert!(
            !raw_manifest_text.contains(sensitive),
            "backup manifest must not contain '{sensitive}'"
        );
    }

    // 2. Restore onto a brand-new clean vault directory.
    let report = restore_encrypted_vault_backup(&backup_dir, &clean_db_path, &master_key, false)
        .expect("restore encrypted backup onto clean vault");
    assert_eq!(report.restored_schema_version, LATEST_SCHEMA_VERSION);
    assert_eq!(report.restored_phone_snapshots, 0);
    assert_eq!(report.restored_state, manifest.pre_migration_state);

    // 3. Refuses to overwrite existing target DB when allow_overwrite == false.
    let overwrite_err =
        restore_encrypted_vault_backup(&backup_dir, &clean_db_path, &master_key, false)
            .expect_err("must refuse overwrite when allow_overwrite=false");
    assert!(
        overwrite_err.to_string().contains("already exists"),
        "unexpected overwrite error: {overwrite_err}"
    );

    // 4. Open restored clean vault and verify EXACT reproduction of every view, export, and secret.
    {
        let restored_db = Database::open_file(&clean_db_path, &master_key).unwrap();
        assert_eq!(
            get_canonical_workouts(&restored_db).unwrap(),
            src_canonical_workouts
        );
        assert_eq!(
            get_reconciled_passive(&restored_db).unwrap(),
            src_reconciled_passive
        );
        assert_eq!(
            get_reconciled_sleep(&restored_db).unwrap(),
            src_reconciled_sleep
        );
        assert_eq!(
            get_canonical_triage_items(&restored_db).unwrap(),
            src_triage_items
        );
        assert_eq!(
            load_dedupe_snapshot(&restored_db).unwrap().orphaned_reviews,
            src_orphaned_reviews
        );
        assert_eq!(
            get_canonical_revision(&restored_db).unwrap(),
            src_canonical_rev
        );

        let restored_export = export_full_vault(&restored_db).unwrap();
        assert_eq!(
            normalized_for_comparison(restored_export.clone()),
            normalized_for_comparison(src_full_export)
        );
        assert_eq!(restored_export.schema_version, LATEST_SCHEMA_VERSION);
        assert_eq!(restored_export.health_sample_tombstones.len(), 5);
        assert_eq!(restored_export.raw_vital_samples.len(), 2);
        assert_eq!(restored_export.raw_body_samples.len(), 2);
        assert!(restored_export
            .raw_hrv_samples
            .iter()
            .any(|s| s.origin_record_id == "hk-hrv-1" && s.source_revision == 4));
        assert!(restored_export
            .raw_rhr_samples
            .iter()
            .any(|s| s.origin_record_id == "hk-rhr-1" && s.source_revision == 5));
    }

    // Verify Schema v6 revision guards and tombstones remain enforced on the restored clean vault:
    // stale lower-revision uploads are ignored and tombstoned samples cannot resurrect.
    {
        let mut restored_db = Database::open_file(&clean_db_path, &master_key).unwrap();
        let ios_replay = ingest_canonical_health_batch(
            &mut restored_db,
            "ios",
            "watch_alpha",
            &CanonicalHealthIngestRequest {
                batch_id: Some("post-restore-ios-stale-and-tombstoned".to_string()),
                sleep_sessions: vec![
                    CanonicalSleepIngestItem {
                        origin_record_id: "hk-sleep-night-1".to_string(),
                        device_id: Some("watch_alpha".to_string()),
                        device_kind: Some("watch_or_wearable".to_string()),
                        originating_app: Some("Synthetic Health".to_string()),
                        start_ms: 1_798_588_800_000,
                        end_ms: 1_798_614_000_000,
                        asleep_duration_ms: 10_000_000,
                        in_bed_duration_ms: None,
                        stages: Vec::new(),
                        source_revision: Some(2), // stale vs restored rev 3
                        is_deleted: false,
                        ..Default::default()
                    },
                    CanonicalSleepIngestItem {
                        origin_record_id: "hk-sleep-deleted-1".to_string(),
                        device_id: Some("watch_alpha".to_string()),
                        device_kind: Some("watch_or_wearable".to_string()),
                        originating_app: Some("Synthetic Health".to_string()),
                        start_ms: 1_798_500_000_000,
                        end_ms: 1_798_520_000_000,
                        asleep_duration_ms: 18_000_000,
                        in_bed_duration_ms: None,
                        stages: Vec::new(),
                        source_revision: Some(99), // tombstoned at rev 4
                        is_deleted: false,
                        ..Default::default()
                    },
                ],
                hrv_samples: vec![
                    CanonicalHrvIngestItem {
                        origin_record_id: "hk-hrv-1".to_string(),
                        device_id: Some("watch_alpha".to_string()),
                        device_kind: Some("watch_or_wearable".to_string()),
                        originating_app: Some("Synthetic Health".to_string()),
                        method: "sdnn".to_string(),
                        recorded_date: "2026-12-30".to_string(),
                        recorded_at_ms: 1_798_614_600_000,
                        value_ms: 12.3,
                        source_revision: Some(3), // stale vs restored rev 4
                        is_deleted: false,
                    },
                    CanonicalHrvIngestItem {
                        origin_record_id: "hk-hrv-deleted-1".to_string(),
                        device_id: Some("watch_alpha".to_string()),
                        device_kind: Some("watch_or_wearable".to_string()),
                        originating_app: Some("Synthetic Health".to_string()),
                        method: "sdnn".to_string(),
                        recorded_date: "2026-12-30".to_string(),
                        recorded_at_ms: 1_798_614_700_000,
                        value_ms: 70.0,
                        source_revision: Some(99), // tombstoned at rev 3
                        is_deleted: false,
                    },
                ],
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "hk-rhr-1".to_string(),
                    device_id: Some("watch_alpha".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Synthetic Health".to_string()),
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_615_200_000,
                    bpm: 88.0,
                    source_revision: Some(4), // stale vs restored rev 5
                    is_deleted: false,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(ios_replay.accepted_sleep, 0);
        assert_eq!(ios_replay.accepted_hrv, 0);
        assert_eq!(ios_replay.accepted_rhr, 0);
        assert_eq!(ios_replay.ignored_stale, 3);
        assert_eq!(ios_replay.blocked_tombstoned, 2);

        let android_replay = ingest_canonical_health_batch(
            &mut restored_db,
            "android",
            "watch_beta",
            &CanonicalHealthIngestRequest {
                batch_id: Some("post-restore-android-tombstoned-rhr".to_string()),
                sleep_sessions: Vec::new(),
                hrv_samples: Vec::new(),
                rhr_samples: vec![CanonicalRhrIngestItem {
                    origin_record_id: "hc-rhr-deleted-1".to_string(),
                    device_id: Some("watch_beta".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Synthetic Tracker".to_string()),
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_615_600_000,
                    bpm: 55.0,
                    source_revision: Some(99), // tombstoned at rev 2
                    is_deleted: false,
                }],
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(android_replay.accepted_rhr, 0);
        assert_eq!(android_replay.blocked_tombstoned, 1);
    }

    // Verify encrypted secret is intact and readable via EncryptedSqlVault on the restored vault.
    {
        let shared_restored = Arc::new(Mutex::new(
            Database::open_file(&clean_db_path, &master_key).unwrap(),
        ));
        let restored_secret_vault = EncryptedSqlVault::new(shared_restored, &master_key).unwrap();
        let secret_val = restored_secret_vault
            .get(SENTINEL_SECRET_KEY)
            .unwrap()
            .expect("secret must survive backup/restore");
        assert_eq!(secret_val.as_str(), SENTINEL_SECRET_PLAINTEXT);
    }

    // Explicit overwrite succeeds when allow_overwrite == true.
    let overwrite_ok =
        restore_encrypted_vault_backup(&backup_dir, &clean_db_path, &master_key, true)
            .expect("allow_overwrite=true should succeed");
    assert_eq!(overwrite_ok.restored_state, manifest.pre_migration_state);
}

#[test]
fn tampered_backup_db_manifest_or_wrong_key_fails_closed_without_creating_or_altering_target() {
    let tmp = tempfile::tempdir().unwrap();
    let live_db_path = tmp.path().join("live").join("pulsebridge.db");
    let backup_dir = tmp.path().join("backup");
    let master_key = MasterKey::from_bytes([0x6C; 32]);
    let wrong_key = MasterKey::from_bytes([0x7D; 32]);

    seed_comprehensive_v5_vault(&live_db_path, &master_key);
    create_encrypted_vault_backup(&live_db_path, &master_key, &backup_dir).unwrap();

    // Case 1: Wrong MasterKey on clean target -> fails closed, does not create target DB.
    let wrong_key_target = tmp.path().join("target_wrong_key").join("pulsebridge.db");
    assert!(
        restore_encrypted_vault_backup(&backup_dir, &wrong_key_target, &wrong_key, false).is_err()
    );
    assert!(!wrong_key_target.exists());

    // Case 2: Tampered backup DB bytes -> fails closed on both clean target and existing target.
    let tampered_db_dir = tmp.path().join("backup_tampered_db");
    fs::create_dir_all(&tampered_db_dir).unwrap();
    let mut db_bytes = fs::read(backup_dir.join("pulsebridge.db")).unwrap();
    let flip_idx = db_bytes.len() / 2;
    db_bytes[flip_idx] ^= 0xFF;
    fs::write(tampered_db_dir.join("pulsebridge.db"), &db_bytes).unwrap();
    fs::copy(
        backup_dir.join("backup_manifest.json"),
        tampered_db_dir.join("backup_manifest.json"),
    )
    .unwrap();

    let clean_target_db_tamper = tmp.path().join("target_db_tamper").join("pulsebridge.db");
    assert!(restore_encrypted_vault_backup(
        &tampered_db_dir,
        &clean_target_db_tamper,
        &master_key,
        false
    )
    .is_err());
    assert!(!clean_target_db_tamper.exists());

    // Also verify an existing target DB is untouched even with allow_overwrite == true.
    let existing_target = tmp.path().join("existing_target").join("pulsebridge.db");
    fs::create_dir_all(existing_target.parent().unwrap()).unwrap();
    let sentinel_bytes = b"ORIGINAL_UNTOUCHED_TARGET_DB_BYTES";
    fs::write(&existing_target, sentinel_bytes).unwrap();
    assert!(
        restore_encrypted_vault_backup(&tampered_db_dir, &existing_target, &master_key, true)
            .is_err()
    );
    assert_eq!(fs::read(&existing_target).unwrap(), sentinel_bytes);

    // Case 3: Tampered manifest (altered table row count / digest) -> fails closed.
    let tampered_mf_dir = tmp.path().join("backup_tampered_manifest");
    fs::create_dir_all(&tampered_mf_dir).unwrap();
    fs::copy(
        backup_dir.join("pulsebridge.db"),
        tampered_mf_dir.join("pulsebridge.db"),
    )
    .unwrap();
    let mut manifest: BackupManifest =
        serde_json::from_slice(&fs::read(backup_dir.join("backup_manifest.json")).unwrap())
            .unwrap();
    manifest
        .pre_migration_state
        .tables
        .get_mut("raw_workouts")
        .unwrap()
        .row_count += 1;
    fs::write(
        tampered_mf_dir.join("backup_manifest.json"),
        serde_json::to_vec_pretty(&manifest).unwrap(),
    )
    .unwrap();

    let clean_target_mf_tamper = tmp.path().join("target_mf_tamper").join("pulsebridge.db");
    assert!(restore_encrypted_vault_backup(
        &tampered_mf_dir,
        &clean_target_mf_tamper,
        &master_key,
        false
    )
    .is_err());
    assert!(!clean_target_mf_tamper.exists());

    assert!(
        restore_encrypted_vault_backup(&tampered_mf_dir, &existing_target, &master_key, true)
            .is_err()
    );
    assert_eq!(fs::read(&existing_target).unwrap(), sentinel_bytes);
}

#[test]
fn write_full_vault_export_sets_0600_and_refuses_silent_overwrite_until_confirmed() {
    let tmp = tempfile::tempdir().unwrap();
    let db_path = tmp.path().join("live").join("pulsebridge.db");
    let export_path = tmp.path().join("exports").join("vault_export.json");
    let master_key = MasterKey::from_bytes([0x4B; 32]);

    seed_comprehensive_v5_vault(&db_path, &master_key);
    let db = Database::open_file(&db_path, &master_key).unwrap();

    // 1. Fresh write succeeds with 0600 permissions on Unix.
    let first = write_full_vault_export(&db, &export_path).expect("initial full export");
    assert_eq!(first.format_version, FULL_EXPORT_FORMAT_VERSION);
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = fs::metadata(&export_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
    }

    // 2. Replace contents with a sentinel and verify default `write_full_vault_export` refuses to
    //    silently overwrite the existing file (leaving sentinel untouched and no staging files).
    let sentinel = b"PREEXISTING_EXPORT_MUST_NOT_BE_CLOBBERED\n";
    fs::write(&export_path, sentinel).unwrap();

    let err = write_full_vault_export(&db, &export_path)
        .expect_err("must refuse silent overwrite of existing export");
    assert!(
        err.to_string().contains("already exists"),
        "unexpected overwrite refusal message: {err}"
    );
    assert_eq!(fs::read(&export_path).unwrap(), sentinel);

    let err_explicit_false = write_full_vault_export_with_options(&db, &export_path, false)
        .expect_err("allow_overwrite=false must refuse overwrite");
    assert!(err_explicit_false.to_string().contains("already exists"));
    assert_eq!(fs::read(&export_path).unwrap(), sentinel);

    // 3. Explicit confirmation (`allow_overwrite = true`) overwrites atomically with 0600 perms.
    let overwritten = write_full_vault_export_with_options(&db, &export_path, true)
        .expect("explicit overwrite should succeed");
    assert_eq!(overwritten.export_kind, FULL_EXPORT_KIND);
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = fs::metadata(&export_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
    }
    let parsed: FullVaultExport =
        serde_json::from_str(&fs::read_to_string(&export_path).unwrap()).unwrap();
    assert_eq!(parsed, overwritten);

    // No stray staging files left in the export directory.
    let entries: Vec<_> = fs::read_dir(export_path.parent().unwrap())
        .unwrap()
        .map(|e| e.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    assert_eq!(entries, vec!["vault_export.json".to_string()]);
}
