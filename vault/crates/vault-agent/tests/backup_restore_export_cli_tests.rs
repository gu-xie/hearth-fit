use hearth_dedupe::{
    Ecosystem as DedupeEcosystem, RecordKey, SleepStageKind, SleepStageSegment, TriageAction,
    WorkoutReview,
};
use pulsebridge_core::db::{Database, MasterKey, LATEST_SCHEMA_VERSION};
use pulsebridge_core::dedupe_bridge::{sync_vault_to_dedupe_engine, SqlCipherDedupeStore};
use pulsebridge_core::export::{FullVaultExport, FULL_EXPORT_FORMAT_VERSION, FULL_EXPORT_KIND};
use pulsebridge_core::vault::EncryptedSqlVault;
use rusqlite::params;
use serde_json::json;
use std::fs;
use std::path::Path;
use std::process::Command;
use std::sync::{Arc, Mutex};

const SENTINEL_API_TOKEN_HASH_IOS: &str = "sha256:synthetic_cli_ios_token_hash_1111111111111111";
const SENTINEL_API_TOKEN_HASH_AND: &str = "sha256:synthetic_cli_and_token_hash_2222222222222222";
const SENTINEL_E2EE_PUBKEY_IOS: &str =
    "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
const SENTINEL_PAIRING_CODE_HASH: &str = "sha256:synthetic_cli_pairing_code_hash_3333333333333333";
const SENTINEL_SECRET_KEY: &str = "vault.synthetic_cli_secret";
const SENTINEL_SECRET_PLAINTEXT: &str = "SYNTHETIC_CLI_SECRET_MUST_NEVER_LEAK_777777";
const SENTINEL_RELAY_TOKEN: &str = "synthetic-relay-token-must-never-be-backed-up";

const PLAINTEXT_WORKOUT_TITLE: &str = "Synthetic Dawn Tempo Run";
const PLAINTEXT_EXERCISE_NAME: &str = "Synthetic Barbell Incline Press";
const PLAINTEXT_REVIEW_NOTE: &str = "Synthetic legs felt fresh after tempo progression";

fn vault_bin() -> &'static str {
    env!("CARGO_BIN_EXE_pulsebridge-vault")
}

fn seed_comprehensive_v5_vault_dir(data_dir: &Path, master_key: &MasterKey) {
    fs::create_dir_all(data_dir).unwrap();
    fs::write(data_dir.join("master.key"), master_key.to_hex()).unwrap();
    fs::write(data_dir.join("relay.token"), SENTINEL_RELAY_TOKEN).unwrap();
    fs::write(
        data_dir.join("vault.json"),
        serde_json::to_string_pretty(&json!({
            "local_port": 8787,
            "relay_url": null,
            "device_name": "Synthetic Vault Host",
            "theme": "dark"
        }))
        .unwrap(),
    )
    .unwrap();

    let db_path = data_dir.join("pulsebridge.db");
    let mut db = Database::open_file(&db_path, master_key).expect("open v5 vault db");
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);
    let now = "2026-12-30T20:00:00Z";

    // 1. Enrolled devices + pairing session (token hashes & pubkeys must never be exported).
    db.conn()
        .execute(
            "INSERT INTO devices (
                id, ecosystem, device_tier, display_name, watch_name, hardware_match_hints,
                api_token_hash, e2ee_public_key_hex, revoked_at, last_ack_at, created_at
             ) VALUES
                ('watch_cli_ios', 'ios', 'watch', 'Synthetic Watch Alpha', 'Watch Alpha S1',
                 '{\"model\":\"watch_alpha\"}', ?1, ?2, NULL, ?4, ?4),
                ('watch_cli_and', 'android', 'watch', 'Synthetic Watch Beta', 'Watch Beta G2',
                 '{\"model\":\"watch_beta\"}', ?3, NULL, NULL, ?4, ?4),
                ('phone_cli_ios', 'ios', 'phone', 'Synthetic iOS Phone', NULL,
                 '{\"family\":\"phone\"}', NULL, NULL, NULL, ?4, ?4),
                ('phone_cli_and', 'android', 'phone', 'Synthetic Android Phone', NULL,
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

    // 2. Policy versions.
    db.conn()
        .execute(
            "INSERT INTO policy_versions (version, primary_watch_id, effective_from, created_at, note)
             VALUES
                (1, 'watch_cli_and', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'Initial primary'),
                (2, 'watch_cli_ios', '2026-06-01T00:00:00Z', '2026-06-01T00:00:00Z', 'Updated primary')",
            [],
        )
        .unwrap();

    // 3. Raw workouts covering auto-matched pair, strength link, triage candidate, cycling split,
    //    orphaned-review target, and soft-deleted workout.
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
                ('w_cli_ios_run', 'ios', '11111111-1111-4111-8111-111111111101', 'watch_cli_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'running', 'running', 0, ?1, '2026-12-30T07:00:00Z', '2026-12-30T07:40:00Z',
                 -28800, -28800, 2400, 2360, 8000.0, 7985.5, 540.0, 620.0,
                 152.5, 178.0, 85.2, 'complete', 2, 2, 2, 2, 0, ?2),
                ('w_cli_and_run', 'android', 'hc-cli-run-1', 'watch_cli_and', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_RUNNING', 'running', 0, ?1, '2026-12-30T07:01:00Z', '2026-12-30T07:41:00Z',
                 -28800, -28800, 2400, 2380, 8040.0, 8010.0, 535.0, 615.0,
                 151.0, 176.0, 82.0, 'pending_foreground_consent', 1, 1, 1, 1, 0, ?2),
                ('w_cli_ios_strength', 'ios', '11111111-1111-4111-8111-111111111102', 'watch_cli_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'traditionalStrengthTraining', 'strength_training', 1, 'Synthetic Upper Strength',
                 '2026-12-30T10:01:00Z', '2026-12-30T10:44:00Z',
                 -28800, -28800, 2580, 2500, NULL, NULL, 310.0, 390.0,
                 124.0, 156.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_cli_ios_triage', 'ios', '11111111-1111-4111-8111-111111111103', 'watch_cli_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'running', 'running', 0, 'Synthetic Midday Jog',
                 '2026-12-30T12:00:00Z', '2026-12-30T12:40:00Z',
                 -28800, -28800, 2400, 2400, 4800.0, NULL, 320.0, 380.0,
                 140.0, 160.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_cli_and_triage', 'android', 'hc-cli-triage-1', 'watch_cli_and', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_WALKING', 'walking', 0, 'Synthetic Midday Walk',
                 '2026-12-30T12:18:00Z', '2026-12-30T13:00:00Z',
                 -28800, -28800, 2520, 2520, 3200.0, NULL, 210.0, 260.0,
                 112.0, 128.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_cli_ios_cycle', 'ios', '11111111-1111-4111-8111-111111111104', 'watch_cli_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'cycling', 'cycling', 1, 'Synthetic Indoor Ride A',
                 '2026-12-30T15:00:00Z', '2026-12-30T15:35:00Z',
                 -28800, -28800, 2100, 2100, 12000.0, NULL, 410.0, 470.0,
                 145.0, 168.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_cli_and_cycle', 'android', 'hc-cli-cycle-1', 'watch_cli_and', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_BIKING_STATIONARY', 'cycling', 1, 'Synthetic Indoor Ride B',
                 '2026-12-30T15:00:30Z', '2026-12-30T15:35:30Z',
                 -28800, -28800, 2100, 2100, 11900.0, NULL, 405.0, 465.0,
                 144.0, 167.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_cli_ios_orphan', 'ios', '11111111-1111-4111-8111-111111111105', 'watch_cli_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'yoga', 'yoga', 1, 'Synthetic Evening Mobility',
                 '2026-12-30T17:00:00Z', '2026-12-30T17:30:00Z',
                 -28800, -28800, 1800, 1800, NULL, NULL, 95.0, 130.0,
                 96.0, 112.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_cli_and_deleted', 'android', 'hc-cli-del-1', 'watch_cli_and', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_WALKING', 'walking', 0, 'Synthetic Deleted Stroll',
                 '2026-12-30T18:00:00Z', '2026-12-30T18:15:00Z',
                 -28800, -28800, 900, 900, 1100.0, NULL, 65.0, 85.0,
                 98.0, 110.0, NULL, 'none', 0, 0, 1, 2, 1, ?2)",
            params![PLAINTEXT_WORKOUT_TITLE, now],
        )
        .unwrap();

    // 4. Workout streams.
    db.conn()
        .execute(
            "INSERT INTO workout_streams (
                workout_id, hr_samples_json, gps_points_json, splits_json,
                pause_intervals_json, route_revision, stream_sha256, updated_at
             ) VALUES (
                'w_cli_ios_run',
                '[{\"t\":\"2026-12-30T07:05:00Z\",\"bpm\":146.0},{\"t\":\"2026-12-30T07:20:00Z\",\"bpm\":158.0}]',
                '[{\"t\":\"2026-12-30T07:00:00Z\",\"lat\":37.7749,\"lon\":-122.4194,\"alt_m\":12.0}]',
                '[{\"split\":1,\"distance_m\":1000.0,\"duration_sec\":298}]',
                '[{\"start\":\"2026-12-30T07:18:00Z\",\"end\":\"2026-12-30T07:18:40Z\"}]',
                2, 'synthetic_cli_stream_sha', ?1
             )",
            [now],
        )
        .unwrap();

    // 5. Passive activity samples + raw HR samples.
    db.conn()
        .execute(
            "INSERT INTO raw_activity_samples (
                id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                start_time, end_time, start_zone_offset_sec, end_zone_offset_sec, tz_name,
                int_value, real_value, recording_method, source_revision, is_deleted, ingested_at
             ) VALUES
                ('act_cli_steps_ios', 'ios', 'hk-cli-steps-1', 'watch_cli_ios', 'watch', 'steps',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 720, NULL, 'active_watch', 1, 0, ?1),
                ('act_cli_steps_and', 'android', 'hc-cli-steps-1', 'watch_cli_and', 'watch', 'steps',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 690, NULL, 'active_watch', 1, 0, ?1),
                ('act_cli_kcal_ios', 'ios', 'hk-cli-kcal-1', 'watch_cli_ios', 'watch', 'active_calories_kcal',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 NULL, 48.5, 'active_watch', 1, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_hr_samples (
                id, ecosystem, origin_record_id, workout_origin_id, device_id,
                sample_time, bpm, is_deleted, ingested_at
             ) VALUES ('hr_cli_1', 'ios', 'hk-cli-hr-1', NULL, 'watch_cli_ios', '2026-12-30T09:05:00Z', 68.5, 0, ?1)",
            [now],
        )
        .unwrap();

    // 6. Sleep sessions (overlapping staged night sleep + nap).
    let stages = serde_json::to_string(&vec![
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
    ])
    .unwrap();
    db.conn()
        .execute(
            "INSERT INTO raw_sleep_sessions (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                start_ms, end_ms, asleep_duration_ms, in_bed_duration_ms, stages_json,
                source_revision, is_deleted, updated_at
             ) VALUES
                ('sl_cli_night_ios', 'ios', 'hk-cli-sleep-night', 'watch_cli_ios', 'watch_or_wearable', 'Synthetic Health',
                 1798588800000, 1798614000000, 24000000, 25200000, ?1, 3, 0, ?2),
                ('sl_cli_night_and', 'android', 'hc-cli-sleep-night', 'watch_cli_and', 'watch_or_wearable', 'Synthetic Tracker',
                 1798589100000, 1798613700000, 23400000, NULL, '[]', 2, 0, ?2),
                ('sl_cli_nap_ios', 'ios', 'hk-cli-sleep-nap', 'watch_cli_ios', 'watch_or_wearable', 'Synthetic Health',
                 1798639200000, 1798641900000, 2400000, 2700000, '[]', 1, 0, ?2)",
            params![stages, now],
        )
        .unwrap();

    // 7. HRV (sdnn + rmssd) & RHR with Schema v6 `source_revision` + `health_sample_tombstones`.
    db.conn()
        .execute(
            "INSERT INTO raw_hrv_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                method, recorded_date, recorded_at_ms, value_ms, source_revision, is_deleted, updated_at
             ) VALUES
                ('hrv_cli_sdnn', 'ios', 'hk-cli-hrv-1', 'watch_cli_ios', 'watch_or_wearable', 'Synthetic Health',
                 'sdnn', '2026-12-30', 1798614600000, 64.2, 4, 0, ?1),
                ('hrv_cli_rmssd', 'android', 'hc-cli-hrv-1', 'watch_cli_and', 'watch_or_wearable', 'Synthetic Tracker',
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
                ('rhr_cli_ios', 'ios', 'hk-cli-rhr-1', 'watch_cli_ios', 'watch_or_wearable', 'Synthetic Health',
                 '2026-12-30', 1798615200000, 51.0, 5, 0, ?1),
                ('rhr_cli_and', 'android', 'hc-cli-rhr-1', 'watch_cli_and', 'watch_or_wearable', 'Synthetic Tracker',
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
             ) VALUES (
                'vit_cli_1', 'ios', 'hk-cli-rr-1', 'watch_cli_ios', 'watch_or_wearable', 'Synthetic Health',
                'respiratory_rate', 'point', 14.5, NULL, 'breaths/min', '2026-12-30',
                1798615600000, NULL, -28800, 'America/Los_Angeles', 'auto', '{}', 2, 0, ?1
             )",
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
             ) VALUES (
                'body_cli_1', 'android', 'hc-cli-wt-1', 'phone_cli_and', 'phone', 'Synthetic Scale',
                'body_mass', 'point', 71.8, NULL, 'kg', '2026-12-30',
                1798615700000, -28800, 'America/Los_Angeles', 'auto', '{}', 2, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO health_sample_tombstones (
                ecosystem, entity_type, origin_record_id, revision, deleted_at
             ) VALUES
                ('ios', 'sleep', 'hk-cli-sleep-del-1', 4, ?1),
                ('ios', 'hrv', 'hk-cli-hrv-del-1', 3, ?1),
                ('android', 'rhr', 'hc-cli-rhr-del-1', 2, ?1)",
            [now],
        )
        .unwrap();

    // 8. Hearth Fit training logs, gyms, routines, sets, preferences, reviews, links.
    db.conn()
        .execute(
            "INSERT INTO training_gyms (
                id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES (
                'gym_cli_1', 'Synthetic Garage Gym', 'lb', '[\"barbell\",\"dumbbells\",\"bench\"]',
                '{\"min\":45,\"max\":315,\"step\":5}', '{\"min\":10,\"max\":90,\"step\":5}',
                'ios', 'phone_cli_ios', 2, 0, ?1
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
                'routine_cli_1', 'Synthetic Upper Push', 'Upper', 45, 'lb', 'Synthetic Garage Gym',
                'adapt', '[{\"exercise\":\"Synthetic Barbell Incline Press\",\"sets\":3,\"reps\":8}]',
                'ios', 'phone_cli_ios', 1, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_workouts (
                id, status, gym_id, split, minutes, plan_json, started_at, finished_at,
                source_platform, source_device_id, origin_record_id, revision, is_deleted, updated_at
             ) VALUES (
                'tw_cli_1', 'completed', 'gym_cli_1', 'Upper', 45, '{\"blocks\":[]}',
                '2026-12-30T10:00:00Z', '2026-12-30T10:45:00Z',
                'ios', 'phone_cli_ios', 'hf-cli-workout-1', 2, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_sets (
                id, workout_id, completed_index, exercise, load, reps, is_warmup,
                reps_in_reserve, logged_at, source_platform, source_device_id, revision,
                is_deleted, updated_at
             ) VALUES (
                'tset_cli_1', 'tw_cli_1', 0, ?1, 155.0, 8, 0, 2, '2026-12-30T10:12:00Z',
                'ios', 'phone_cli_ios', 1, 0, ?2
             )",
            params![PLAINTEXT_EXERCISE_NAME, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_preferences (
                scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
             ) VALUES ('global', 'default_rest_seconds', '120', 'ios', 'phone_cli_ios', 1, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_reviews (
                review_id, target_kind, training_workout_id, split, custom_muscles_json,
                effort, feelings_json, notes, source_platform, source_device_id, revision,
                is_deleted, updated_at
             ) VALUES (
                'rev_cli_1', 'training_workout', 'tw_cli_1', 'Upper', '[\"chest\"]',
                4, '{\"energy\":5}', ?1, 'ios', 'phone_cli_ios', 1, 0, ?2
             )",
            params![PLAINTEXT_REVIEW_NOTE, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO healthkit_workout_links (
                ecosystem, external_workout_id, canonical_workout_id, raw_workout_id,
                training_workout_id, link_source, created_at, updated_at
             ) VALUES (
                'ios', '11111111-1111-4111-8111-111111111102', 'cw_cli_strength',
                'w_cli_ios_strength', 'tw_cli_1', 'migration_v3', ?1, ?1
             )",
            [now],
        )
        .unwrap();

    // 9. Triage, conflicts, comparisons, mirrors, and tombstones.
    db.conn()
        .execute(
            "INSERT INTO workout_pairs (
                id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio,
                overlap_b_ratio, reason, created_at, updated_at
             ) VALUES
                ('pair_cli_run', 'w_cli_ios_run', 'w_cli_and_run', 'auto_matched', 0.975, 0.975, 'high overlap', ?1, ?1),
                ('pair_cli_triage', 'w_cli_ios_triage', 'w_cli_and_triage', 'needs_review', 0.55, 0.52, 'start diff', ?1, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO manual_unpair_rules (ios_workout_id, android_workout_id, reason, created_at)
             VALUES ('w_cli_ios_cycle', 'w_cli_and_cycle', 'user kept separate', ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO comparison_reports (
                pair_id, algo_version, ios_sync_version, android_sync_version, route_revision,
                summary_json, hr_analysis_json, gps_analysis_json, splits_json, computed_at
             ) VALUES (
                'pair_cli_run', 'v1.2', 2, 1, 2,
                '{\"distance_delta_m\":40.0}', '{\"avg_hr_delta_bpm\":1.5}',
                '{\"hausdorff_m\":6.2}', '[]', ?1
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
                'st_cli_1', 'workout', 'w_cli_ios_run', 'android', 'upsert', 2, 2,
                'hash_st_cli_1', 'synced', ?1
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
                'mc_cli_1', 'st_cli_1', 'workout', 'pb:workout:w_cli_ios_run:android',
                'ExerciseSessionRecord', 'hc-cli-mirror-1', 2, 2, 'hash_mc_cli_1', 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO tombstones (
                ecosystem, entity_type, origin_record_id, classification, revision, deleted_at
             ) VALUES ('android', 'workout', 'hc-cli-del-1', 'source_deletion', 2, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO canonical_triage_decisions (
                target_key, decision_id, action_json, decided_by_device_id, base_revision,
                applied_revision, status, decided_at, updated_at
             ) VALUES (
                'pair:cli_cycle', 'dec-cli-1', '{\"KeepSeparate\":{\"keys\":[]}}',
                'phone_cli_ios', 1, 2, 'applied', ?1, ?1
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
                'ctc_cli_1', 'pair:cli_triage', 1,
                'phone_cli_ios', 'cmut_a', '{\"KeepSeparate\":{\"keys\":[]}}', ?1,
                'phone_cli_and', 'cmut_b', '{\"Merge\":{\"keys\":[],\"manual_primary\":null}}', ?1,
                'open', NULL, NULL, 2, NULL, ?1, NULL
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
                'w_cli_ios_cycle|w_cli_and_cycle', 'w_cli_ios_cycle', 'w_cli_and_cycle',
                'keep_separate', 4, 'phone_cli_ios', ?1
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
                'sc_cli_1', 'training_workout', 'tw_cli_1', 'split', 'concurrent_field_edit',
                1, 2, '\"Upper\"', 'phone_cli_ios', '\"Push\"', 'phone_cli_and', 'mut_and_cli_1',
                'open', NULL, NULL, NULL, ?1, NULL
             )",
            [now],
        )
        .unwrap();

    // 10. Sync dedupe engine and exercise manual primary, keep-separate split, and orphaned review.
    let sync_summary = sync_vault_to_dedupe_engine(&mut db).expect("sync vault to dedupe");
    assert!(sync_summary.canonical_workout_count >= 5);
    assert_eq!(sync_summary.unresolved_triage_count, 1);

    {
        let store = SqlCipherDedupeStore::new(db.conn());
        let mut engine = hearth_dedupe::DedupeEngine::new(store).expect("load dedupe engine");

        let run_ios_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "11111111-1111-4111-8111-111111111101",
        );
        let run_and_key = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-cli-run-1");
        let run_cid = engine
            .canonical_workouts()
            .iter()
            .find(|cw| {
                cw.source_keys.contains(&run_ios_key) && cw.source_keys.contains(&run_and_key)
            })
            .expect("auto-matched run")
            .id
            .clone();
        engine
            .apply_triage_action(TriageAction::SetManualPrimary {
                canonical_id: run_cid,
                primary_key: run_and_key,
            })
            .expect("set manual primary");

        let cycle_ios_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "11111111-1111-4111-8111-111111111104",
        );
        let cycle_and_key = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-cli-cycle-1");
        let cycle_cid = engine
            .canonical_workouts()
            .iter()
            .find(|cw| {
                cw.source_keys.contains(&cycle_ios_key) && cw.source_keys.contains(&cycle_and_key)
            })
            .expect("auto-matched cycling pair")
            .id
            .clone();
        engine
            .apply_triage_action(TriageAction::Split {
                canonical_id: cycle_cid,
            })
            .expect("split cycling pair");

        let orphan_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "11111111-1111-4111-8111-111111111105",
        );
        let orphan_cid = engine
            .canonical_workouts()
            .iter()
            .find(|cw| cw.source_keys.contains(&orphan_key))
            .expect("orphan workout")
            .id
            .clone();
        engine
            .attach_review(WorkoutReview {
                review_id: "rev_cli_orphan".to_string(),
                linked_canonical_id: Some(orphan_cid),
                linked_healthkit_uuid: Some("11111111-1111-4111-8111-111111111105".to_string()),
                effort: Some(2),
                focus: Some("Mobility".to_string()),
                notes: Some("Synthetic orphaned mobility note".to_string()),
            })
            .expect("attach review");
        engine
            .delete_source_record(&orphan_key, 1_798_662_000_000, 2)
            .expect("delete source to orphan review");
    }

    // 11. Store an encrypted secret in `secrets` table.
    drop(db);
    let shared_db = Arc::new(Mutex::new(
        Database::open_file(&db_path, master_key).expect("reopen db for secrets"),
    ));
    let secret_vault = EncryptedSqlVault::new(shared_db, master_key).expect("init secret vault");
    secret_vault
        .set(SENTINEL_SECRET_KEY, SENTINEL_SECRET_PLAINTEXT)
        .expect("store encrypted secret");
}

fn normalized_export(mut export: FullVaultExport) -> FullVaultExport {
    export.exported_at = "NORMALIZED".to_string();
    export
}

fn normalized_json(mut value: serde_json::Value) -> serde_json::Value {
    if let Some(obj) = value.as_object_mut() {
        obj.insert(
            "exported_at".to_string(),
            serde_json::Value::String("NORMALIZED".to_string()),
        );
    }
    value
}

#[test]
fn cli_export_backup_restore_clean_vault_roundtrip_is_identical_and_excludes_secrets() {
    let tmp = tempfile::tempdir().unwrap();
    let src_dir = tmp.path().join("src_vault");
    let backup_dir = tmp.path().join("vault_backup");
    let clean_dir = tmp.path().join("clean_restored_vault");
    let occupied_dir = tmp.path().join("occupied_vault");
    let export1_path = tmp.path().join("exports").join("export1.json");
    let export2_path = tmp.path().join("exports").join("export2.json");
    let key_file = tmp.path().join("offline_recovery.key");
    let wrong_key_file = tmp.path().join("wrong_recovery.key");

    let master_key = MasterKey::from_bytes([0x6D; 32]);
    let wrong_key = MasterKey::from_bytes([0x99; 32]);
    seed_comprehensive_v5_vault_dir(&src_dir, &master_key);
    fs::write(&key_file, format!("{}\n", master_key.to_hex())).unwrap();
    fs::write(&wrong_key_file, format!("{}\n", wrong_key.to_hex())).unwrap();

    // 0. Usage output lists backup, restore, and export.
    let help_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .arg("--help")
        .output()
        .unwrap();
    assert!(help_out.status.success());
    let help_text = String::from_utf8_lossy(&help_out.stdout);
    assert!(help_text.contains("pulsebridge-vault backup"));
    assert!(help_text.contains("pulsebridge-vault restore"));
    assert!(help_text.contains("pulsebridge-vault export"));

    // 1. `pulsebridge-vault export --data-dir <src> --out <export1.json> --json`
    let exp1_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "export",
            "--data-dir",
            src_dir.to_str().unwrap(),
            "--out",
            export1_path.to_str().unwrap(),
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        exp1_out.status.success(),
        "export1 failed: stderr={}",
        String::from_utf8_lossy(&exp1_out.stderr)
    );
    let exp1_stdout = String::from_utf8(exp1_out.stdout).unwrap();
    let exp1_summary: serde_json::Value = serde_json::from_str(&exp1_stdout).unwrap();
    assert_eq!(exp1_summary["format_version"], FULL_EXPORT_FORMAT_VERSION);
    assert_eq!(exp1_summary["export_kind"], FULL_EXPORT_KIND);
    assert_eq!(exp1_summary["schema_version"], LATEST_SCHEMA_VERSION);
    assert_eq!(exp1_summary["counts"]["raw_workouts"], 9);
    assert_eq!(exp1_summary["counts"]["raw_sleep_sessions"], 3);
    assert_eq!(exp1_summary["counts"]["raw_hrv_samples"], 2);
    assert_eq!(exp1_summary["counts"]["raw_rhr_samples"], 2);
    assert_eq!(exp1_summary["counts"]["raw_vital_samples"], 1);
    assert_eq!(exp1_summary["counts"]["raw_body_samples"], 1);
    assert_eq!(exp1_summary["counts"]["health_sample_tombstones"], 3);

    // Stdout MUST be counts-only with ZERO health data, titles, GPS coordinates, or secrets.
    for forbidden in [
        PLAINTEXT_WORKOUT_TITLE,
        PLAINTEXT_EXERCISE_NAME,
        PLAINTEXT_REVIEW_NOTE,
        "37.7749",
        "-122.4194",
        SENTINEL_SECRET_PLAINTEXT,
        SENTINEL_RELAY_TOKEN,
        master_key.to_hex().as_str(),
    ] {
        assert!(
            !exp1_stdout.contains(forbidden),
            "CLI export stdout leaked sensitive content: {forbidden}"
        );
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = fs::metadata(&export1_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
    }

    let export1_raw = fs::read_to_string(&export1_path).unwrap();
    for forbidden in [
        master_key.to_hex().as_str(),
        SENTINEL_RELAY_TOKEN,
        SENTINEL_API_TOKEN_HASH_IOS,
        SENTINEL_API_TOKEN_HASH_AND,
        SENTINEL_E2EE_PUBKEY_IOS,
        SENTINEL_PAIRING_CODE_HASH,
        SENTINEL_SECRET_KEY,
        SENTINEL_SECRET_PLAINTEXT,
        "api_token_hash",
        "e2ee_public_key_hex",
        "pairing_sessions",
    ] {
        assert!(
            !export1_raw.contains(forbidden),
            "export1.json must never contain secrets or keys: {forbidden}"
        );
    }

    // 2. `pulsebridge-vault backup --data-dir <src> --out <backup_dir> --json`
    let bak_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "backup",
            "--data-dir",
            src_dir.to_str().unwrap(),
            "--out",
            backup_dir.to_str().unwrap(),
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        bak_out.status.success(),
        "backup failed: stderr={}",
        String::from_utf8_lossy(&bak_out.stderr)
    );
    let bak_stdout = String::from_utf8(bak_out.stdout).unwrap();
    let bak_json: serde_json::Value = serde_json::from_str(&bak_stdout).unwrap();
    assert_eq!(bak_json["schema_version"], LATEST_SCHEMA_VERSION);
    assert_eq!(bak_json["config_copied"], true);
    assert!(bak_json["table_count"].as_u64().unwrap() > 0);
    assert!(backup_dir.join("pulsebridge.db").exists());
    assert!(backup_dir.join("backup_manifest.json").exists());
    assert!(backup_dir.join("vault.json").exists());
    assert!(!backup_dir.join("master.key").exists());
    assert!(!backup_dir.join("relay.token").exists());

    // Backup DB on disk must be encrypted (zero plaintext SQLite header or health titles).
    let backup_db_bytes = fs::read(backup_dir.join("pulsebridge.db")).unwrap();
    assert!(!backup_db_bytes.starts_with(b"SQLite format 3\0"));
    assert!(
        !backup_db_bytes
            .windows(PLAINTEXT_WORKOUT_TITLE.len())
            .any(|w| w == PLAINTEXT_WORKOUT_TITLE.as_bytes()),
        "encrypted backup database must not contain plaintext workout title"
    );

    // 3a. Restore without any key onto an empty dir MUST fail clearly without creating master.key.
    let missing_key_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            clean_dir.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!missing_key_out.status.success());
    assert!(!clean_dir.join("pulsebridge.db").exists());
    assert!(!clean_dir.join("master.key").exists());

    // 3b. Restore with wrong recovery key MUST fail closed without mutating clean_dir.
    let bad_key_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            clean_dir.to_str().unwrap(),
            "--recovery-key-file",
            wrong_key_file.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!bad_key_out.status.success());
    assert!(!clean_dir.join("pulsebridge.db").exists());
    assert!(!clean_dir.join("master.key").exists());

    // 3c. Tampered backup DB MUST fail closed without creating target DB or master.key.
    let tampered_dir = tmp.path().join("tampered_backup");
    fs::create_dir_all(&tampered_dir).unwrap();
    fs::copy(
        backup_dir.join("backup_manifest.json"),
        tampered_dir.join("backup_manifest.json"),
    )
    .unwrap();
    let mut tampered_bytes = fs::read(backup_dir.join("pulsebridge.db")).unwrap();
    tampered_bytes[16] ^= 0xFF;
    fs::write(tampered_dir.join("pulsebridge.db"), &tampered_bytes).unwrap();
    let tampered_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            tampered_dir.to_str().unwrap(),
            "--data-dir",
            clean_dir.to_str().unwrap(),
            "--recovery-key-file",
            key_file.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!tampered_out.status.success());
    assert!(!clean_dir.join("pulsebridge.db").exists());
    assert!(!clean_dir.join("master.key").exists());

    // 3d. Restore onto an existing DB without `--force` MUST fail and preserve existing DB.
    fs::create_dir_all(&occupied_dir).unwrap();
    fs::write(occupied_dir.join("master.key"), master_key.to_hex()).unwrap();
    {
        let existing_db =
            Database::open_file(&occupied_dir.join("pulsebridge.db"), &master_key).unwrap();
        existing_db
            .append_audit("ok", "sentinel", "preexisting-vault-marker")
            .unwrap();
    }
    let no_force_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            occupied_dir.to_str().unwrap(),
            "--recovery-key-file",
            key_file.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!no_force_out.status.success());
    {
        let still_existing =
            Database::open_file(&occupied_dir.join("pulsebridge.db"), &master_key).unwrap();
        let marker: String = still_existing
            .conn()
            .query_row(
                "SELECT message FROM audit_log WHERE category = 'sentinel' LIMIT 1",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(marker, "preexisting-vault-marker");
    }

    // With `--force`, overwriting occupied_dir succeeds.
    let force_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            occupied_dir.to_str().unwrap(),
            "--recovery-key-file",
            key_file.to_str().unwrap(),
            "--force",
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        force_out.status.success(),
        "forced restore failed: stderr={}",
        String::from_utf8_lossy(&force_out.stderr)
    );

    // 3c. Clean-vault restore: `pulsebridge-vault restore --backup-dir <backup_dir> --data-dir <clean_dir> --recovery-key-file <key_file> --json`
    let restore_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            clean_dir.to_str().unwrap(),
            "--recovery-key-file",
            key_file.to_str().unwrap(),
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        restore_out.status.success(),
        "clean restore failed: stderr={}",
        String::from_utf8_lossy(&restore_out.stderr)
    );
    let restore_json: serde_json::Value = serde_json::from_slice(&restore_out.stdout).unwrap();
    assert_eq!(
        restore_json["restored_schema_version"],
        LATEST_SCHEMA_VERSION
    );
    assert_eq!(restore_json["config_restored"], true);
    assert!(restore_json["verified_tables"].as_u64().unwrap() > 0);
    assert!(clean_dir.join("pulsebridge.db").exists());
    assert!(clean_dir.join("vault.json").exists());
    assert!(clean_dir.join("master.key").exists());
    assert!(!clean_dir.join("relay.token").exists());

    // 4. `pulsebridge-vault export --data-dir <clean_dir> --out <export2.json> --json`
    let exp2_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "export",
            "--data-dir",
            clean_dir.to_str().unwrap(),
            "--out",
            export2_path.to_str().unwrap(),
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        exp2_out.status.success(),
        "export2 failed: stderr={}",
        String::from_utf8_lossy(&exp2_out.stderr)
    );

    // 5. Assert export1.json and export2.json (ignoring exported_at) are 100% IDENTICAL across all data types!
    let export2_raw = fs::read_to_string(&export2_path).unwrap();
    let export1_val: serde_json::Value = serde_json::from_str(&export1_raw).unwrap();
    let export2_val: serde_json::Value = serde_json::from_str(&export2_raw).unwrap();
    assert_eq!(normalized_json(export1_val), normalized_json(export2_val));

    let export1: FullVaultExport = serde_json::from_str(&export1_raw).unwrap();
    let export2: FullVaultExport = serde_json::from_str(&export2_raw).unwrap();
    assert_eq!(
        normalized_export(export1.clone()),
        normalized_export(export2)
    );

    // Confirm every required domain is non-empty in the verified roundtrip snapshot.
    assert!(!export1.canonical_workouts.is_empty());
    assert!(!export1.reconciled_passive_intervals.is_empty());
    assert_eq!(export1.reconciled_sleep_sessions.len(), 2); // night sleep + nap
    assert!(!export1.canonical_triage_items.is_empty());
    assert_eq!(export1.orphaned_reviews.len(), 1);
    assert_eq!(export1.raw_workouts.len(), 9);
    assert_eq!(export1.workout_streams.len(), 1);
    assert_eq!(export1.raw_activity_samples.len(), 3);
    assert_eq!(export1.raw_hr_samples.len(), 1);
    assert_eq!(export1.raw_sleep_sessions.len(), 3);
    assert!(export1
        .raw_sleep_sessions
        .iter()
        .any(|s| s.origin_record_id == "hk-cli-sleep-night" && s.source_revision == 3));
    assert_eq!(export1.raw_hrv_samples.len(), 2);
    assert!(export1
        .raw_hrv_samples
        .iter()
        .any(|s| s.origin_record_id == "hk-cli-hrv-1" && s.source_revision == 4));
    assert_eq!(export1.raw_rhr_samples.len(), 2);
    assert!(export1
        .raw_rhr_samples
        .iter()
        .any(|s| s.origin_record_id == "hk-cli-rhr-1" && s.source_revision == 5));
    assert_eq!(export1.training_gyms.len(), 1);
    assert_eq!(export1.training_routines.len(), 1);
    assert_eq!(export1.training_workouts.len(), 1);
    assert_eq!(export1.training_sets.len(), 1);
    assert_eq!(export1.training_preferences.len(), 1);
    assert_eq!(export1.training_reviews.len(), 1);
    assert_eq!(export1.healthkit_workout_links.len(), 1);
    assert_eq!(export1.workout_pairs.len(), 2);
    assert_eq!(export1.manual_unpair_rules.len(), 1);
    assert_eq!(export1.comparison_reports.len(), 1);
    assert_eq!(export1.mirror_components.len(), 1);
    assert_eq!(export1.tombstones.len(), 1);
    assert_eq!(export1.health_sample_tombstones.len(), 3);
    assert_eq!(export1.canonical_triage_decisions.len(), 1);
    assert_eq!(export1.canonical_triage_conflicts.len(), 1);
    assert_eq!(export1.triage_decision_log.len(), 1);
    assert_eq!(export1.sync_conflicts.len(), 1);
}

#[test]
fn cli_export_refuses_overwrite_without_force_and_restore_protects_existing_master_key() {
    let tmp = tempfile::tempdir().unwrap();
    let src_dir = tmp.path().join("src_vault");
    let backup_dir = tmp.path().join("backup");
    let key_only_dir = tmp.path().join("key_only_vault");
    let export_path = tmp.path().join("exports").join("export.json");
    let recovery_key_file = tmp.path().join("recovery.key");

    let master_key = MasterKey::from_bytes([0x7E; 32]);
    let other_stored_key = MasterKey::from_bytes([0x8F; 32]);
    seed_comprehensive_v5_vault_dir(&src_dir, &master_key);
    fs::write(&recovery_key_file, format!("{}\n", master_key.to_hex())).unwrap();

    // 1. Export to an existing file without `--force` MUST fail and keep the existing file intact.
    fs::create_dir_all(export_path.parent().unwrap()).unwrap();
    let existing_sentinel = b"EXISTING_EXPORT_SENTINEL_CONTENT\n";
    fs::write(&export_path, existing_sentinel).unwrap();

    let no_force_export = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "export",
            "--data-dir",
            src_dir.to_str().unwrap(),
            "--out",
            export_path.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!no_force_export.status.success());
    assert_eq!(fs::read(&export_path).unwrap(), existing_sentinel);

    // Export with `--force` succeeds and enforces 0600 permissions on Unix.
    let force_export = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "export",
            "--data-dir",
            src_dir.to_str().unwrap(),
            "--out",
            export_path.to_str().unwrap(),
            "--force",
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        force_export.status.success(),
        "forced export failed: stderr={}",
        String::from_utf8_lossy(&force_export.stderr)
    );
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = fs::metadata(&export_path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
    }
    let parsed: FullVaultExport =
        serde_json::from_str(&fs::read_to_string(&export_path).unwrap()).unwrap();
    assert_eq!(parsed.format_version, FULL_EXPORT_FORMAT_VERSION);

    // 2. Create encrypted backup, then test recovery-key restore onto a directory that has an
    //    existing `master.key` (and no `pulsebridge.db`).
    let bak_out = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "backup",
            "--data-dir",
            src_dir.to_str().unwrap(),
            "--out",
            backup_dir.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(bak_out.status.success());

    fs::create_dir_all(&key_only_dir).unwrap();
    fs::write(key_only_dir.join("master.key"), other_stored_key.to_hex()).unwrap();

    // Without `--force`, recovery-key restore MUST fail without overwriting `master.key` or
    // creating `pulsebridge.db`.
    let no_force_restore = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            key_only_dir.to_str().unwrap(),
            "--recovery-key-file",
            recovery_key_file.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!no_force_restore.status.success());
    assert_eq!(
        fs::read_to_string(key_only_dir.join("master.key"))
            .unwrap()
            .trim(),
        other_stored_key.to_hex()
    );
    assert!(!key_only_dir.join("pulsebridge.db").exists());

    // With `--force`, recovery-key restore succeeds, updates `master.key` with 0600 permissions,
    // and restores the verified encrypted database.
    let force_restore = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "restore",
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--data-dir",
            key_only_dir.to_str().unwrap(),
            "--recovery-key-file",
            recovery_key_file.to_str().unwrap(),
            "--force",
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        force_restore.status.success(),
        "forced restore onto key-only dir failed: stderr={}",
        String::from_utf8_lossy(&force_restore.stderr)
    );
    assert!(key_only_dir.join("pulsebridge.db").exists());
    assert_eq!(
        fs::read_to_string(key_only_dir.join("master.key"))
            .unwrap()
            .trim(),
        master_key.to_hex()
    );
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = fs::metadata(key_only_dir.join("master.key"))
            .unwrap()
            .permissions()
            .mode()
            & 0o777;
        assert_eq!(mode, 0o600);
    }
}
