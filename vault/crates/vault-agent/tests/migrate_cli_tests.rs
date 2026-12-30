use pulsebridge_core::backup::capture_vault_state_snapshot;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::migration::{imported_review_lookup_key, APPLE_REFERENCE_EPOCH_SECONDS};
use serde_json::json;
use std::fs;
use std::path::Path;
use std::process::Command;

const HK_RUN_UUID: &str = "33333333-3333-4333-8333-333333333333";
const IOS_NS: &str = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

fn vault_bin() -> &'static str {
    env!("CARGO_BIN_EXE_pulsebridge-vault")
}

fn seed_v2_vault(data_dir: &Path) -> MasterKey {
    fs::create_dir_all(data_dir).unwrap();
    let key = MasterKey::from_bytes([0x61; 32]);
    let key_path = data_dir.join("master.key");
    fs::write(&key_path, key.to_hex()).unwrap();

    let db_path = data_dir.join("pulsebridge.db");
    let db = Database::open_file_up_to_version(&db_path, &key, 2).unwrap();
    let now = "2026-01-15T12:00:00Z";
    db.conn()
        .execute(
            "INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                route_status, route_revision, source_route_revision, ingested_at
             ) VALUES (
                'rw_cli_run', 'ios', ?2, 'ios-test-phone-1', 'running', 'running',
                'CLI Synthetic Run', '2026-01-14T07:00:00Z', '2026-01-14T07:35:00Z',
                2100, 2100, 'none', 0, 0, ?1
             )",
            [now, HK_RUN_UUID.to_uppercase().as_str()],
        )
        .unwrap();
    key
}

fn write_synthetic_phone_exports(phone_dir: &Path) -> (std::path::PathBuf, std::path::PathBuf, std::path::PathBuf) {
    fs::create_dir_all(phone_dir).unwrap();
    let ios_training = phone_dir.join("ios_training.json");
    let ios_reviews = phone_dir.join(format!("{}.json", IOS_NS.to_uppercase()));
    let android_training = phone_dir.join("android_training.json");

    let start_ref = 1_768_381_200.0 - APPLE_REFERENCE_EPOCH_SECONDS;
    let end_ref = 1_768_383_000.0 - APPLE_REFERENCE_EPOCH_SECONDS;

    let ios_json = json!({
        "version": 1,
        "gyms": [{
            "id": "10000000-0000-4000-8000-000000000010",
            "name": "CLI Synthetic Gym",
            "equipment": ["barbell", "bench", "rack"],
            "unit": "lb",
            "bar": { "minimum": 45.0, "increment": 5.0, "maximum": 315.0 },
            "dumbbell": { "minimum": 5.0, "increment": 5.0, "maximum": 50.0 }
        }],
        "selectedGymID": "10000000-0000-4000-8000-000000000010",
        "defaultSplit": "Push",
        "minutes": 30,
        "health": {
            "importWorkouts": true,
            "useForRecovery": true,
            "reviewStoreID": IOS_NS.to_uppercase()
        },
        "preferences": ["benchPress", "Preferred"],
        "weeklyGoal": ["Push", 12, "Pull", 12, "Legs", 12],
        "history": [{
            "id": "30000000-0000-4000-8000-000000000010",
            "plan": {
                "gym": {
                    "id": "10000000-0000-4000-8000-000000000010",
                    "name": "CLI Synthetic Gym",
                    "equipment": ["barbell", "bench", "rack"],
                    "unit": "lb",
                    "bar": { "minimum": 45.0, "increment": 5.0, "maximum": 315.0 },
                    "dumbbell": { "minimum": 5.0, "increment": 5.0, "maximum": 50.0 }
                },
                "split": "Push",
                "minutes": 30,
                "lifts": [{
                    "exercise": "benchPress",
                    "sets": [{ "load": 165.0, "reps": 5, "isWarmup": false }]
                }]
            },
            "startedAt": start_ref,
            "finishedAt": end_ref,
            "completed": [{
                "exercise": "benchPress",
                "actual": { "load": 165.0, "reps": 5, "isWarmup": false },
                "repsInReserve": 2,
                "loggedAt": start_ref + 300.0
            }]
        }]
    });
    fs::write(&ios_training, serde_json::to_string_pretty(&ios_json).unwrap()).unwrap();

    let run_key = imported_review_lookup_key(IOS_NS, HK_RUN_UUID);
    let ios_rev_json = json!({
        run_key: {
            "customMuscles": ["Quads"],
            "effort": 7,
            "feelings": ["Quads", "Fine"],
            "notes": "CLI imported run review."
        }
    });
    fs::write(&ios_reviews, serde_json::to_string_pretty(&ios_rev_json).unwrap()).unwrap();

    let android_json = json!({
        "version": 1,
        "gyms": [{
            "id": "10000000-0000-4000-8000-000000000020",
            "name": "CLI Android Gym",
            "equipment": ["dumbbells"],
            "unit": "kg",
            "bar": { "minimum": 20.0, "increment": 2.5, "maximum": 140.0 },
            "dumbbell": { "minimum": 2.5, "increment": 2.5, "maximum": 30.0 }
        }],
        "preferences": { "dumbbellRow": "Preferred" },
        "weeklyGoal": { "Push": 12, "Pull": 12, "Legs": 12 },
        "history": []
    });
    fs::write(
        &android_training,
        serde_json::to_string_pretty(&android_json).unwrap(),
    )
    .unwrap();

    (ios_training, ios_reviews, android_training)
}

#[test]
fn cli_migrate_idempotent_rerun_and_verified_rollback() {
    let tmp = tempfile::tempdir().unwrap();
    let data_dir = tmp.path().join("vault_data");
    let phone_dir = tmp.path().join("phone_exports");
    let backup_dir = tmp.path().join("migration_backup");

    let key = seed_v2_vault(&data_dir);
    let (ios_training, ios_reviews, android_training) = write_synthetic_phone_exports(&phone_dir);

    let orig_ios_bytes = fs::read(&ios_training).unwrap();
    let orig_reviews_bytes = fs::read(&ios_reviews).unwrap();
    let orig_android_bytes = fs::read(&android_training).unwrap();

    let pre_state = {
        let db = Database::open_file_up_to_version(&data_dir.join("pulsebridge.db"), &key, 0)
            .unwrap();
        capture_vault_state_snapshot(&db).unwrap()
    };
    assert_eq!(pre_state.schema_version, 2);

    // 1. Run `pulsebridge-vault migrate` (takes encrypted backup + upgrades v2 -> v3 + imports iOS/Android).
    let out1 = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "migrate",
            "--data-dir",
            data_dir.to_str().unwrap(),
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--ios-training",
            ios_training.to_str().unwrap(),
            "--ios-reviews",
            ios_reviews.to_str().unwrap(),
            "--ios-device-id",
            "ios-test-phone-1",
            "--android-training",
            android_training.to_str().unwrap(),
            "--android-device-id",
            "android-test-phone-1",
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        out1.status.success(),
        "migrate failed: stderr={}",
        String::from_utf8_lossy(&out1.stderr)
    );
    let payload1: serde_json::Value = serde_json::from_slice(&out1.stdout).unwrap();
    assert_eq!(payload1["migration"]["from_schema_version"], 2);
    assert_eq!(
        payload1["migration"]["to_schema_version"],
        pulsebridge_core::db::LATEST_SCHEMA_VERSION
    );
    assert_eq!(payload1["migration"]["gyms"]["inserted"], 2);
    assert_eq!(payload1["migration"]["workouts"]["inserted"], 1);
    assert_eq!(payload1["migration"]["sets"]["inserted"], 1);
    assert_eq!(payload1["migration"]["resolved_imported_reviews"], 1);
    assert!(backup_dir.join("backup_manifest.json").exists());
    assert!(backup_dir.join("pulsebridge.db").exists());
    assert!(!backup_dir.join("master.key").exists());

    // 2. Second CLI migrate run with same inputs creates 0 duplicates.
    let out2 = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "migrate",
            "--data-dir",
            data_dir.to_str().unwrap(),
            "--skip-backup",
            "--ios-training",
            ios_training.to_str().unwrap(),
            "--ios-reviews",
            ios_reviews.to_str().unwrap(),
            "--ios-device-id",
            "ios-test-phone-1",
            "--android-training",
            android_training.to_str().unwrap(),
            "--android-device-id",
            "android-test-phone-1",
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        out2.status.success(),
        "idempotent migrate rerun failed: stderr={}",
        String::from_utf8_lossy(&out2.stderr)
    );
    let payload2: serde_json::Value = serde_json::from_slice(&out2.stdout).unwrap();
    assert_eq!(payload2["migration"]["gyms"]["inserted"], 0);
    assert_eq!(payload2["migration"]["workouts"]["inserted"], 0);
    assert_eq!(payload2["migration"]["sets"]["inserted"], 0);
    assert_eq!(payload2["migration"]["reviews"]["inserted"], 0);
    assert_eq!(payload2["migration"]["preferences"]["inserted"], 0);
    assert_eq!(payload2["migration"]["healthkit_links"]["inserted"], 0);

    // 3. Mutate live phone files, then run `pulsebridge-vault rollback`.
    fs::write(&ios_training, b"{\"corrupted\": true}").unwrap();
    fs::write(&android_training, b"{}").unwrap();

    let out_rb = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "rollback",
            "--data-dir",
            data_dir.to_str().unwrap(),
            "--backup-dir",
            backup_dir.to_str().unwrap(),
            "--json",
        ])
        .output()
        .unwrap();
    assert!(
        out_rb.status.success(),
        "rollback failed: stderr={}",
        String::from_utf8_lossy(&out_rb.stderr)
    );
    let rb_payload: serde_json::Value = serde_json::from_slice(&out_rb.stdout).unwrap();
    assert_eq!(rb_payload["restored_schema_version"], 2);
    assert_eq!(rb_payload["restored_phone_snapshots"], 3);

    // Verify exact DB schema v2 + digests and byte-identical phone snapshots.
    let restored_db =
        Database::open_file_up_to_version(&data_dir.join("pulsebridge.db"), &key, 0).unwrap();
    assert_eq!(restored_db.schema_version().unwrap(), 2);
    assert_eq!(capture_vault_state_snapshot(&restored_db).unwrap(), pre_state);
    assert_eq!(fs::read(&ios_training).unwrap(), orig_ios_bytes);
    assert_eq!(fs::read(&ios_reviews).unwrap(), orig_reviews_bytes);
    assert_eq!(fs::read(&android_training).unwrap(), orig_android_bytes);

    // 4. Tampered backup must fail closed (non-zero exit).
    let enc_file = backup_dir.join("snapshots/ios-training.enc");
    let mut bytes = fs::read(&enc_file).unwrap();
    bytes[0] ^= 0xFF;
    fs::write(&enc_file, &bytes).unwrap();

    let out_bad = Command::new(vault_bin())
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .args([
            "rollback",
            "--data-dir",
            data_dir.to_str().unwrap(),
            "--backup-dir",
            backup_dir.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(!out_bad.status.success());
}
