use axum::body::Body;
use axum::http::{header, Method, Request, StatusCode};
use hearth_dedupe::{
    Ecosystem as DedupeEcosystem, RecordKey, SleepStageKind, SleepStageSegment, TriageAction,
    WorkoutReview,
};
use http_body_util::BodyExt;
use pulsebridge_core::db::{Database, MasterKey, LATEST_SCHEMA_VERSION};
use pulsebridge_core::dedupe_bridge::{sync_vault_to_dedupe_engine, SqlCipherDedupeStore};
use pulsebridge_core::e2ee::{sha256_hex, E2eeKeypair};
use pulsebridge_core::export::{FullVaultExport, FULL_EXPORT_FORMAT_VERSION, FULL_EXPORT_KIND};
use pulsebridge_server::{build_router, AppState};
use rusqlite::params;
use serde_json::json;
use tower::ServiceExt;

const SENTINEL_API_TOKEN_HASH_IOS: &str = "sha256:synthetic_srv_ios_token_hash_1111111111111111";
const SENTINEL_API_TOKEN_HASH_AND: &str = "sha256:synthetic_srv_and_token_hash_2222222222222222";
const SENTINEL_E2EE_PUBKEY_IOS: &str =
    "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff";
const SENTINEL_PAIRING_CODE_HASH: &str = "sha256:synthetic_srv_pairing_code_hash_3333333333333333";
const SENTINEL_SECRET_KEY: &str = "vault.synthetic_server_secret";
const SENTINEL_SECRET_PLAINTEXT: &str = "SYNTHETIC_SERVER_SECRET_DO_NOT_EXPORT_424242";

const PLAINTEXT_WORKOUT_TITLE: &str = "Synthetic Harbor Tempo Run";
const PLAINTEXT_EXERCISE_NAME: &str = "Synthetic Dumbbell Row";
const PLAINTEXT_REVIEW_NOTE: &str = "Synthetic steady aerobic effort along trail";

fn seed_comprehensive_v5_db(master_key: &MasterKey) -> Database {
    let mut db = Database::open_in_memory(master_key).expect("open in-memory v5 db");
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);
    let now = "2026-12-30T20:00:00Z";

    db.conn()
        .execute(
            "INSERT INTO devices (
                id, ecosystem, device_tier, display_name, watch_name, hardware_match_hints,
                api_token_hash, e2ee_public_key_hex, revoked_at, last_ack_at, created_at
             ) VALUES
                ('watch_srv_ios', 'ios', 'watch', 'Synthetic Watch Alpha', 'Watch Alpha S1',
                 '{\"model\":\"watch_alpha\"}', ?1, ?2, NULL, ?4, ?4),
                ('watch_srv_and', 'android', 'watch', 'Synthetic Watch Beta', 'Watch Beta G2',
                 '{\"model\":\"watch_beta\"}', ?3, NULL, NULL, ?4, ?4)",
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

    db.conn()
        .execute(
            "INSERT INTO policy_versions (version, primary_watch_id, effective_from, created_at, note)
             VALUES
                (1, 'watch_srv_and', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'Initial primary'),
                (2, 'watch_srv_ios', '2026-06-01T00:00:00Z', '2026-06-01T00:00:00Z', 'Updated primary')",
            [],
        )
        .unwrap();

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
                ('w_srv_ios_run', 'ios', '22222222-2222-4222-8222-222222222201', 'watch_srv_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'running', 'running', 0, ?1, '2026-12-30T07:00:00Z', '2026-12-30T07:40:00Z',
                 -28800, -28800, 2400, 2360, 8000.0, 7990.0, 540.0, 620.0,
                 152.5, 178.0, 85.2, 'complete', 2, 2, 2, 2, 0, ?2),
                ('w_srv_and_run', 'android', 'hc-srv-run-1', 'watch_srv_and', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_RUNNING', 'running', 0, ?1, '2026-12-30T07:01:00Z', '2026-12-30T07:41:00Z',
                 -28800, -28800, 2400, 2380, 8040.0, 8010.0, 535.0, 615.0,
                 151.0, 176.0, 82.0, 'complete', 1, 1, 1, 1, 0, ?2),
                ('w_srv_ios_triage', 'ios', '22222222-2222-4222-8222-222222222202', 'watch_srv_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'running', 'running', 0, 'Synthetic Midday Jog', '2026-12-30T12:00:00Z', '2026-12-30T12:40:00Z',
                 -28800, -28800, 2400, 2400, 4800.0, NULL, 320.0, 380.0,
                 140.0, 160.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_srv_and_triage', 'android', 'hc-srv-triage-1', 'watch_srv_and', 'Synthetic Tracker', 'watch_or_wearable',
                 'EXERCISE_TYPE_WALKING', 'walking', 0, 'Synthetic Midday Walk', '2026-12-30T12:18:00Z', '2026-12-30T13:00:00Z',
                 -28800, -28800, 2520, 2520, 3200.0, NULL, 210.0, 260.0,
                 112.0, 128.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_srv_ios_strength', 'ios', '22222222-2222-4222-8222-222222222203', 'watch_srv_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'traditionalStrengthTraining', 'strength_training', 1, 'Synthetic Strength',
                 '2026-12-30T10:01:00Z', '2026-12-30T10:44:00Z',
                 -28800, -28800, 2580, 2500, NULL, NULL, 310.0, 390.0,
                 124.0, 156.0, NULL, 'none', 0, 0, 1, 1, 0, ?2),
                ('w_srv_ios_orphan', 'ios', '22222222-2222-4222-8222-222222222204', 'watch_srv_ios', 'Synthetic Workout App', 'watch_or_wearable',
                 'yoga', 'yoga', 1, 'Synthetic Evening Yoga', '2026-12-30T17:00:00Z', '2026-12-30T17:30:00Z',
                 -28800, -28800, 1800, 1800, NULL, NULL, 95.0, 130.0,
                 96.0, 112.0, NULL, 'none', 0, 0, 1, 1, 0, ?2)",
            params![PLAINTEXT_WORKOUT_TITLE, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO workout_streams (
                workout_id, hr_samples_json, gps_points_json, splits_json,
                pause_intervals_json, route_revision, stream_sha256, updated_at
             ) VALUES (
                'w_srv_ios_run',
                '[{\"t\":\"2026-12-30T07:10:00Z\",\"bpm\":152.5}]',
                '[{\"t\":\"2026-12-30T07:00:00Z\",\"lat\":37.7749,\"lon\":-122.4194,\"alt_m\":12.0}]',
                '[{\"split\":1,\"distance_m\":1000.0,\"duration_sec\":298}]',
                '[]', 2, 'synthetic_srv_stream_sha', ?1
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
             ) VALUES
                ('act_srv_steps_1', 'ios', 'hk-srv-steps-1', 'watch_srv_ios', 'watch', 'steps',
                 '2026-12-30T09:00:00Z', '2026-12-30T09:15:00Z', -28800, -28800, 'America/Los_Angeles',
                 720, NULL, 'active_watch', 1, 0, ?1),
                ('act_srv_kcal_1', 'ios', 'hk-srv-kcal-1', 'watch_srv_ios', 'watch', 'active_calories_kcal',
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
             ) VALUES ('hr_srv_1', 'ios', 'hk-srv-hr-1', NULL, 'watch_srv_ios', '2026-12-30T09:05:00Z', 68.5, 0, ?1)",
            [now],
        )
        .unwrap();

    let stages = serde_json::to_string(&vec![SleepStageSegment {
        start_ms: 1_798_588_800_000,
        end_ms: 1_798_596_000_000,
        stage: SleepStageKind::Deep,
    }])
    .unwrap();
    db.conn()
        .execute(
            "INSERT INTO raw_sleep_sessions (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                start_ms, end_ms, asleep_duration_ms, in_bed_duration_ms, stages_json,
                source_revision, is_deleted, updated_at
             ) VALUES (
                'sl_srv_1', 'ios', 'hk-srv-sleep-1', 'watch_srv_ios', 'watch_or_wearable', 'Synthetic Health',
                1798588800000, 1798614000000, 24000000, 25200000, ?1, 3, 0, ?2
             )",
            params![stages, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_hrv_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                method, recorded_date, recorded_at_ms, value_ms, source_revision, is_deleted, updated_at
             ) VALUES
                ('hrv_srv_sdnn', 'ios', 'hk-srv-hrv-1', 'watch_srv_ios', 'watch_or_wearable', 'Synthetic Health',
                 'sdnn', '2026-12-30', 1798614600000, 64.2, 4, 0, ?1),
                ('hrv_srv_rmssd', 'android', 'hc-srv-hrv-1', 'watch_srv_and', 'watch_or_wearable', 'Synthetic Tracker',
                 'rmssd', '2026-12-30', 1798614900000, 52.8, 2, 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO raw_rhr_samples (
                id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                recorded_date, recorded_at_ms, bpm, source_revision, is_deleted, updated_at
             ) VALUES (
                'rhr_srv_1', 'ios', 'hk-srv-rhr-1', 'watch_srv_ios', 'watch_or_wearable', 'Synthetic Health',
                '2026-12-30', 1798615200000, 51.0, 5, 0, ?1
             )",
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
                'vit_srv_1', 'ios', 'hk-srv-spo2-1', 'watch_srv_ios', 'watch_or_wearable', 'Synthetic Health',
                'oxygen_saturation', 'point', 98.4, NULL, 'percent', '2026-12-30',
                1798615300000, NULL, -28800, 'America/Los_Angeles', 'auto', '{}', 2, 0, ?1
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
                'body_srv_1', 'ios', 'hk-srv-wt-1', 'watch_srv_ios', 'watch_or_wearable', 'Synthetic Health',
                'body_mass', 'point', 73.1, NULL, 'kg', '2026-12-30',
                1798615400000, -28800, 'America/Los_Angeles', 'auto', '{}', 2, 0, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO health_sample_tombstones (
                ecosystem, entity_type, origin_record_id, revision, deleted_at
             ) VALUES
                ('ios', 'sleep', 'hk-srv-sleep-del-1', 2, ?1),
                ('android', 'hrv', 'hc-srv-hrv-del-1', 3, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_gyms (
                id, name, unit, equipment_json, bar_range_json, dumbbell_range_json,
                source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES (
                'gym_srv_1', 'Synthetic Lab Gym', 'lb', '[\"barbell\",\"dumbbells\"]',
                '{\"min\":45,\"max\":315,\"step\":5}', '{\"min\":10,\"max\":90,\"step\":5}',
                'ios', 'watch_srv_ios', 1, 0, ?1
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
                'routine_srv_1', 'Synthetic Pull', 'Pull', 40, 'lb', 'Synthetic Lab Gym',
                'adapt', '[{\"exercise\":\"Synthetic Dumbbell Row\",\"sets\":3,\"reps\":10}]',
                'ios', 'watch_srv_ios', 1, 0, ?1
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
                'tw_srv_1', 'completed', 'gym_srv_1', 'Pull', 40, '{\"blocks\":[]}',
                '2026-12-30T10:00:00Z', '2026-12-30T10:40:00Z',
                'ios', 'watch_srv_ios', 'hf-srv-w-1', 1, 0, ?1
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
                'tset_srv_1', 'tw_srv_1', 0, ?1, 65.0, 10, 0, 2, '2026-12-30T10:15:00Z',
                'ios', 'watch_srv_ios', 1, 0, ?2
             )",
            params![PLAINTEXT_EXERCISE_NAME, now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO training_preferences (
                scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
             ) VALUES ('global', 'preferred_unit', '\"lb\"', 'ios', 'watch_srv_ios', 1, ?1)",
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
                'rev_srv_1', 'training_workout', 'tw_srv_1', 'Pull', '[\"back\"]',
                4, '{\"energy\":4}', ?1, 'ios', 'watch_srv_ios', 1, 0, ?2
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
                'ios', '22222222-2222-4222-8222-222222222203', 'cw_srv_strength',
                'w_srv_ios_strength', 'tw_srv_1', 'migration_v3', ?1, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO workout_pairs (
                id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio,
                overlap_b_ratio, reason, created_at, updated_at
             ) VALUES (
                'pair_srv_run', 'w_srv_ios_run', 'w_srv_and_run', 'auto_matched', 0.97, 0.97,
                'high overlap run', ?1, ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO manual_unpair_rules (ios_workout_id, android_workout_id, reason, created_at)
             VALUES ('w_srv_ios_triage', 'w_srv_and_triage', 'separate workouts', ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO comparison_reports (
                pair_id, algo_version, ios_sync_version, android_sync_version, route_revision,
                summary_json, hr_analysis_json, gps_analysis_json, splits_json, computed_at
             ) VALUES (
                'pair_srv_run', 'v1.2', 2, 1, 2,
                '{\"distance_delta_m\":40.0}', '{\"avg_hr_delta_bpm\":1.5}',
                '{\"hausdorff_m\":5.0}', '[]', ?1
             )",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO tombstones (
                ecosystem, entity_type, origin_record_id, classification, revision, deleted_at
             ) VALUES ('android', 'workout', 'hc-srv-del-1', 'source_deletion', 2, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO canonical_triage_decisions (
                target_key, decision_id, action_json, decided_by_device_id, base_revision,
                applied_revision, status, decided_at, updated_at
             ) VALUES (
                'pair:srv_1', 'dec-srv-1', '{\"KeepSeparate\":{\"keys\":[]}}',
                'watch_srv_ios', 1, 2, 'applied', ?1, ?1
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
                'ctc_srv_1', 'pair:srv_triage', 1,
                'watch_srv_ios', 'mut_a', '{\"KeepSeparate\":{\"keys\":[]}}', ?1,
                'watch_srv_and', 'mut_b', '{\"Merge\":{\"keys\":[],\"manual_primary\":null}}', ?1,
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
                'w_srv_ios_triage|w_srv_and_triage', 'w_srv_ios_triage', 'w_srv_and_triage',
                'keep_separate', 3, 'watch_srv_ios', ?1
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
                'sc_srv_1', 'training_workout', 'tw_srv_1', 'split', 'concurrent_field_edit',
                1, 2, '\"Pull\"', 'watch_srv_ios', '\"Upper\"', 'watch_srv_and', 'mut_and_1',
                'open', NULL, NULL, NULL, ?1, NULL
             )",
            [now],
        )
        .unwrap();

    // Sync Vault into dedupe engine and produce manual primary + orphaned review state.
    sync_vault_to_dedupe_engine(&mut db).expect("sync vault to dedupe engine");
    {
        let store = SqlCipherDedupeStore::new(db.conn());
        let mut engine = hearth_dedupe::DedupeEngine::new(store).expect("load dedupe engine");
        let run_ios_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "22222222-2222-4222-8222-222222222201",
        );
        let run_and_key = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-srv-run-1");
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

        let orphan_key = RecordKey::new(
            DedupeEcosystem::AppleHealth,
            "22222222-2222-4222-8222-222222222204",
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
                review_id: "rev_srv_orphan".to_string(),
                linked_canonical_id: Some(orphan_cid),
                linked_healthkit_uuid: Some("22222222-2222-4222-8222-222222222204".to_string()),
                effort: Some(3),
                focus: Some("Mobility".to_string()),
                notes: Some("Synthetic orphaned mobility review".to_string()),
            })
            .expect("attach review");
        engine
            .delete_source_record(&orphan_key, 1_798_662_000_000, 2)
            .expect("orphan review via source deletion");
    }

    db
}

async fn read_body_string(resp: axum::response::Response) -> String {
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    String::from_utf8(bytes.to_vec()).unwrap()
}

async fn pair_test_device(app: &axum::Router, owner_tok: &str) -> String {
    let init_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/init")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(init_resp.status(), StatusCode::OK);
    let init_json: serde_json::Value =
        serde_json::from_str(&read_body_string(init_resp).await).unwrap();
    let code = init_json["code"].as_str().unwrap();

    let kp = E2eeKeypair::generate();
    let comp_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    json!({
                        "code": code,
                        "device_id": "phone_sync_test",
                        "ecosystem": "ios",
                        "display_name": "Synthetic Test Phone",
                        "watch_name": null,
                        "device_pubkey_x25519": kp.public_hex()
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(comp_resp.status(), StatusCode::OK);
    let comp_json: serde_json::Value =
        serde_json::from_str(&read_body_string(comp_resp).await).unwrap();
    comp_json["device_token"].as_str().unwrap().to_string()
}

#[tokio::test]
async fn export_full_requires_owner_auth_rejects_device_token_returns_no_store_and_audits_counts_only(
) {
    let master_key = MasterKey::from_bytes([0x5B; 32]);
    let db = seed_comprehensive_v5_db(&master_key);
    let state = AppState::new(db, &master_key, None, None, false).unwrap();
    state
        .vault
        .set(SENTINEL_SECRET_KEY, SENTINEL_SECRET_PLAINTEXT)
        .unwrap();
    let owner_tok = state.owner_token.clone();
    let e2ee_secret_hex = state.e2ee.secret_hex();
    let app = build_router(state.clone());

    let device_tok = pair_test_device(&app, &owner_tok).await;
    let device_tok_hash = sha256_hex(device_tok.as_bytes());

    // 1. Unauthenticated POST /api/v1/export/full MUST return 401.
    let unauth_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/export/full")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(unauth_resp.status(), StatusCode::UNAUTHORIZED);
    let unauth_json: serde_json::Value =
        serde_json::from_str(&read_body_string(unauth_resp).await).unwrap();
    assert_eq!(unauth_json["code"], "owner_auth_required");

    // 2. Device Bearer token MUST be rejected with 401 (never mounted on sync/device routes).
    let dev_bearer_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/export/full")
                .header(header::AUTHORIZATION, format!("Bearer {device_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(dev_bearer_resp.status(), StatusCode::UNAUTHORIZED);
    let dev_bearer_json: serde_json::Value =
        serde_json::from_str(&read_body_string(dev_bearer_resp).await).unwrap();
    assert_eq!(dev_bearer_json["code"], "owner_auth_required");

    // 3. Device token in x-pulsebridge-owner-token header MUST also be rejected with 401.
    let dev_header_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/export/full")
                .header("x-pulsebridge-owner-token", &device_tok)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(dev_header_resp.status(), StatusCode::UNAUTHORIZED);

    // 4. GET /api/v1/export/full MUST NOT be exposed (POST-only).
    let get_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/export/full")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(get_resp.status(), StatusCode::METHOD_NOT_ALLOWED);

    // 5. Authorized owner POST /api/v1/export/full succeeds with Cache-Control: no-store.
    let ok_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/export/full")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(ok_resp.status(), StatusCode::OK);
    assert_eq!(
        ok_resp
            .headers()
            .get(header::CACHE_CONTROL)
            .and_then(|v| v.to_str().ok()),
        Some("no-store")
    );

    let raw_body = read_body_string(ok_resp).await;
    let exported: FullVaultExport = serde_json::from_str(&raw_body).expect("parse FullVaultExport");

    assert_eq!(exported.format_version, FULL_EXPORT_FORMAT_VERSION);
    assert_eq!(exported.export_kind, FULL_EXPORT_KIND);
    assert_eq!(exported.schema_version, LATEST_SCHEMA_VERSION);

    // Verify all vault data types are exported.
    assert!(!exported.canonical_workouts.is_empty());
    assert!(!exported.reconciled_passive_intervals.is_empty());
    assert!(!exported.reconciled_sleep_sessions.is_empty());
    assert!(!exported.canonical_triage_items.is_empty());
    assert_eq!(exported.orphaned_reviews.len(), 1);

    assert_eq!(exported.raw_workouts.len(), 6);
    assert_eq!(exported.workout_streams.len(), 1);
    assert_eq!(exported.raw_activity_samples.len(), 2);
    assert_eq!(exported.raw_hr_samples.len(), 1);
    assert_eq!(exported.raw_sleep_sessions.len(), 1);
    assert_eq!(exported.raw_sleep_sessions[0].source_revision, 3);
    assert_eq!(exported.raw_hrv_samples.len(), 2);
    assert!(exported
        .raw_hrv_samples
        .iter()
        .any(|s| s.origin_record_id == "hk-srv-hrv-1" && s.source_revision == 4));
    assert_eq!(exported.raw_rhr_samples.len(), 1);
    assert_eq!(exported.raw_rhr_samples[0].source_revision, 5);
    assert_eq!(exported.raw_vital_samples.len(), 1);
    assert_eq!(exported.raw_vital_samples[0].metric_type, "oxygen_saturation");
    assert_eq!(exported.raw_body_samples.len(), 1);
    assert_eq!(exported.raw_body_samples[0].metric_type, "body_mass");

    assert_eq!(exported.training_gyms.len(), 1);
    assert_eq!(exported.training_routines.len(), 1);
    assert_eq!(exported.training_workouts.len(), 1);
    assert_eq!(exported.training_sets.len(), 1);
    assert_eq!(exported.training_preferences.len(), 1);
    assert_eq!(exported.training_reviews.len(), 1);
    assert_eq!(exported.healthkit_workout_links.len(), 1);

    assert_eq!(exported.devices.len(), 3); // 2 seeded watches + 1 paired phone
    assert_eq!(exported.policy_versions.len(), 2);
    assert_eq!(exported.workout_pairs.len(), 1);
    assert_eq!(exported.manual_unpair_rules.len(), 1);
    assert_eq!(exported.comparison_reports.len(), 1);
    assert_eq!(exported.tombstones.len(), 1);
    assert_eq!(exported.health_sample_tombstones.len(), 2);
    assert_eq!(exported.counts.get("health_sample_tombstones"), Some(&2));
    assert_eq!(exported.canonical_triage_decisions.len(), 1);
    assert_eq!(exported.canonical_triage_conflicts.len(), 1);
    assert_eq!(exported.triage_decision_log.len(), 1);
    assert_eq!(exported.sync_conflicts.len(), 1);

    // Verify ZERO secrets, tokens, key material, or pairing hashes appear anywhere in export JSON.
    for forbidden in [
        owner_tok.as_str(),
        device_tok.as_str(),
        device_tok_hash.as_str(),
        e2ee_secret_hex.as_str(),
        master_key.to_hex().as_str(),
        SENTINEL_API_TOKEN_HASH_IOS,
        SENTINEL_API_TOKEN_HASH_AND,
        SENTINEL_E2EE_PUBKEY_IOS,
        SENTINEL_PAIRING_CODE_HASH,
        SENTINEL_SECRET_KEY,
        SENTINEL_SECRET_PLAINTEXT,
        "vault.x25519_priv",
        "vault.owner_token",
        "api_token_hash",
        "e2ee_public_key_hex",
        "pairing_sessions",
    ] {
        assert!(
            !raw_body.contains(forbidden),
            "export payload must never contain sensitive token/secret material: {forbidden}"
        );
    }

    // 6. Verify x-pulsebridge-owner-token header also works and produces counts-only audit logs.
    let ok_header_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/export/full")
                .header("x-pulsebridge-owner-token", &owner_tok)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(ok_header_resp.status(), StatusCode::OK);
    assert_eq!(
        ok_header_resp
            .headers()
            .get(header::CACHE_CONTROL)
            .and_then(|v| v.to_str().ok()),
        Some("no-store")
    );

    // 7. Verify counts-only audit_log entries contain ZERO health values, titles, or GPS coordinates.
    let audit_messages: Vec<(String, String, String)> = {
        let db = state.db.lock().unwrap();
        let mut stmt = db
            .conn()
            .prepare(
                "SELECT level, category, message FROM audit_log
                 WHERE category = 'export'
                 ORDER BY id ASC",
            )
            .unwrap();
        stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))
            .unwrap()
            .map(|r| r.unwrap())
            .collect()
    };
    assert_eq!(audit_messages.len(), 2);
    let expected_msg = format!(
        "User-initiated full vault export ({} canonical workouts, {} raw workouts, {} sleep, {} HRV, {} RHR)",
        exported.canonical_workouts.len(),
        exported.raw_workouts.len(),
        exported.raw_sleep_sessions.len(),
        exported.raw_hrv_samples.len(),
        exported.raw_rhr_samples.len(),
    );
    for (level, category, msg) in &audit_messages {
        assert_eq!(level, "ok");
        assert_eq!(category, "export");
        assert_eq!(msg, &expected_msg);
        for leaked in [
            PLAINTEXT_WORKOUT_TITLE,
            PLAINTEXT_EXERCISE_NAME,
            PLAINTEXT_REVIEW_NOTE,
            "37.7749",
            "-122.4194",
            "152.5",
            "64.2",
            "52.8",
            "51.0",
            "98.4",
            "73.1",
            SENTINEL_SECRET_PLAINTEXT,
            owner_tok.as_str(),
        ] {
            assert!(
                !msg.contains(leaked),
                "audit_log export entry must not leak health values or secrets: {leaked}"
            );
        }
    }
}
