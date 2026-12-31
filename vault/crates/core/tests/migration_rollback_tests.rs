use pulsebridge_core::backup::{
    capture_vault_state_snapshot, create_encrypted_migration_backup,
    restore_encrypted_migration_backup, PhoneSnapshotSpec, TableDigest,
};
use pulsebridge_core::db::{Database, MasterKey, LATEST_SCHEMA_VERSION};
use pulsebridge_core::dedupe_bridge::{
    get_canonical_revision, get_canonical_workouts, load_dedupe_snapshot,
    sync_vault_to_dedupe_engine,
};
use pulsebridge_core::migration::{
    deterministic_legacy_set_id, imported_review_lookup_key, migrate_vault_and_hearthfit_snapshots,
    ExplicitWorkoutLink, MigrationInput, PhoneTrainingExport, APPLE_REFERENCE_EPOCH_SECONDS,
};
use pulsebridge_core::sync_conflicts::{
    current_vault_revision, pull_training_delta, push_training_batch, resolve_conflict,
    ConflictKind, ConflictResolutionChoice, DayPlanOverrideUpsertPayload, MutationOutcomeStatus,
    ResolveConflictRequest, TrainingMutationOp, TrainingSyncMutation, TrainingSyncPushRequest,
};
use pulsebridge_core::vault::EncryptedSqlVault;
use hearth_dedupe::{Ecosystem as DedupeEcosystem, RecordKey};
use serde_json::json;
use std::collections::BTreeMap;
use std::fs;
use std::path::Path;
use std::sync::{Arc, Mutex};

const HK_STRENGTH_UUID: &str = "11111111-1111-4111-8111-111111111111";
const HC_STRENGTH_UUID: &str = "22222222-2222-4222-8222-222222222222";
const HK_RUN_UUID: &str = "33333333-3333-4333-8333-333333333333";
const HC_RIDE_UUID: &str = "44444444-4444-4444-8444-444444444444";

const IOS_REVIEW_NAMESPACE: &str = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const ANDROID_REVIEW_NAMESPACE: &str = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

const GYM_SHARED_ID: &str = "10000000-0000-4000-8000-000000000001";
const GYM_IOS_HOME_ID: &str = "10000000-0000-4000-8000-000000000002";
const GYM_ANDROID_TRAVEL_ID: &str = "10000000-0000-4000-8000-000000000003";

const ROUTINE_IOS_ID: &str = "20000000-0000-4000-8000-000000000001";
const ROUTINE_ANDROID_ID: &str = "20000000-0000-4000-8000-000000000002";

const WORKOUT_IOS_COMPLETED_ID: &str = "30000000-0000-4000-8000-000000000001";
const WORKOUT_IOS_ACTIVE_ID: &str = "30000000-0000-4000-8000-000000000002";
const WORKOUT_ANDROID_COMPLETED_ID: &str = "30000000-0000-4000-8000-000000000003";

const SET_IOS_EXPLICIT_ID: &str = "40000000-0000-4000-8000-000000000001";
const SET_ANDROID_EXPLICIT_ID: &str = "40000000-0000-4000-8000-000000000002";

fn apple_ref(rfc3339: &str) -> f64 {
    let dt = chrono::DateTime::parse_from_rfc3339(rfc3339)
        .unwrap()
        .with_timezone(&chrono::Utc);
    (dt.timestamp() as f64 + dt.timestamp_subsec_nanos() as f64 / 1e9)
        - APPLE_REFERENCE_EPOCH_SECONDS
}

/// Builds a genuine Vault v0.2.0 (`schema_version = 2`) SQLCipher database populated with
/// devices, raw workouts, active + review-held workout pairs, manual unpair rules, sync targets,
/// mirror components, tombstones, and an encrypted secret.
fn seed_v0_2_0_vault_db(db_path: &Path, key: &MasterKey) {
    let db = Database::open_file_up_to_version(db_path, key, 2).unwrap();
    assert_eq!(db.schema_version().unwrap(), 2);

    let now = "2026-01-15T12:00:00Z";
    db.conn()
        .execute(
            "INSERT INTO devices (id, ecosystem, device_tier, display_name, created_at)
             VALUES ('ios-test-phone-1', 'ios', 'phone', 'Synthetic iOS Phone', ?1),
                    ('android-test-phone-1', 'android', 'phone', 'Synthetic Android Phone', ?1)",
            [now],
        )
        .unwrap();

    // Strength workouts (paired iOS <-> Android) overlapping WORKOUT_IOS_COMPLETED_ID,
    // plus a standalone iOS HealthKit run and Android Health Connect ride.
    db.conn()
        .execute(
            "INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                title, start_time, end_time, elapsed_duration_sec, active_duration_sec,
                route_status, route_revision, source_route_revision, ingested_at
             ) VALUES
                ('rw_ios_strength', 'ios', ?2, 'ios-test-phone-1', 'traditionalStrengthTraining', 'strength_training',
                 'Upper Strength', '2026-01-10T10:01:00Z', '2026-01-10T10:44:00Z', 2580, 2580, 'none', 0, 0, ?1),
                ('rw_and_strength', 'android', ?3, 'android-test-phone-1', 'WEIGHTLIFTING', 'strength_training',
                 'Upper Strength', '2026-01-10T10:02:00Z', '2026-01-10T10:43:00Z', 2460, 2460, 'none', 0, 0, ?1),
                ('rw_ios_run', 'ios', ?4, 'ios-test-phone-1', 'running', 'running',
                 'Morning Tempo Run', '2026-01-11T07:00:00Z', '2026-01-11T07:40:00Z', 2400, 2400, 'complete', 2, 2, ?1),
                ('rw_and_ride', 'android', ?5, 'android-test-phone-1', 'BIKING', 'cycling',
                 'Park Loop Ride', '2026-01-12T08:00:00Z', '2026-01-12T08:50:00Z', 3000, 3000, 'complete', 1, 1, ?1)",
            rusqlite::params![
                now,
                HK_STRENGTH_UUID.to_uppercase(),
                HC_STRENGTH_UUID.to_uppercase(),
                HK_RUN_UUID.to_uppercase(),
                HC_RIDE_UUID.to_uppercase(),
            ],
        )
        .unwrap();

    // Triage decisions: one auto_matched pair, one needs_review pair, and one manual_unpair_rule.
    db.conn()
        .execute(
            "INSERT INTO workout_pairs (id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio, overlap_b_ratio, reason, created_at, updated_at)
             VALUES ('pair_strength_1', 'rw_ios_strength', 'rw_and_strength', 'auto_matched', 0.96, 0.98, 'high overlap', ?1, ?1),
                    ('pair_review_1', 'rw_ios_run', 'rw_and_ride', 'needs_review', 0.15, 0.12, 'triage candidate', ?1, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO manual_unpair_rules (ios_workout_id, android_workout_id, reason, created_at)
             VALUES ('rw_ios_run', 'rw_and_ride', 'user confirmed distinct sessions', ?1)",
            [now],
        )
        .unwrap();

    // Mirror mappings (sync_targets + mirror_components) and tombstones.
    db.conn()
        .execute(
            "INSERT INTO sync_targets (id, entity_type, canonical_id, target_ecosystem, desired_state, desired_revision, applied_revision, content_hash, state, updated_at)
             VALUES ('st_1', 'workout', 'rw_ios_run', 'android', 'upsert', 2, 2, 'hash_run_v2', 'synced', ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO mirror_components (id, target_id, component_kind, sync_identifier, destination_record_type, destination_local_id, desired_revision, applied_revision, content_hash, is_deleted, updated_at)
             VALUES ('mc_1', 'st_1', 'workout', 'pb:workout:rw_ios_run:android', 'ExerciseSessionRecord', 'hc-mirror-run-99', 2, 2, 'hash_run_v2', 0, ?1)",
            [now],
        )
        .unwrap();

    db.conn()
        .execute(
            "INSERT INTO tombstones (ecosystem, entity_type, origin_record_id, classification, revision, deleted_at)
             VALUES ('android', 'workout', 'hc-deleted-mirror-77', 'user_deleted_mirror', 1, ?1),
                    ('ios', 'activity_sample', 'hk-deleted-steps-12', 'source_deletion', 1, ?1)",
            [now],
        )
        .unwrap();

    // Encrypted secret row in v0.2.0 secrets table.
    let shared = Arc::new(Mutex::new(db));
    let vault = EncryptedSqlVault::new(shared.clone(), key).unwrap();
    vault.set("vault.synthetic_token", "synthetic-secret-value-42").unwrap();
}

/// Synthetic iOS Hearth Fit v1 JSON using Swift Codable conventions:
/// - Apple Reference Epoch floats for all Dates
/// - Flat alternating JSON arrays for enum-keyed & Double-keyed maps
/// - Uppercase UUID strings
fn build_ios_training_json() -> String {
    let gym_shared = json!({
        "id": GYM_SHARED_ID.to_uppercase(),
        "name": "Synthetic Iron Club",
        "equipment": ["barbell", "bench", "rack", "dumbbells", "lowCable", "chestPressMachine"],
        "unit": "lb",
        "bar": { "minimum": 45.0, "increment": 5.0, "maximum": 315.0 },
        "dumbbell": { "minimum": 5.0, "increment": 5.0, "maximum": 80.0 },
        "barPlates": [45.0, 25.0, 10.0, 5.0, 2.5],
        "barPlatePairs": [45.0, 2, 25.0, 2, 10.0, 2, 5.0, 2, 2.5, 2],
        "usePlateIncrements": true,
        "customRanges": [
            "lowCable", { "minimum": 10.0, "increment": 5.0, "maximum": 150.0 }
        ]
    });

    let gym_home = json!({
        "id": GYM_IOS_HOME_ID.to_uppercase(),
        "name": "Synthetic Home Rack",
        "equipment": ["dumbbells"],
        "unit": "lb",
        "bar": { "minimum": 45.0, "increment": 5.0, "maximum": 225.0 },
        "dumbbell": { "minimum": 10.0, "increment": 5.0, "maximum": 50.0, "available": [10.0, 20.0, 35.0, 50.0] },
        "singleDumbbell": true
    });

    let log = json!({
        "version": 1,
        "gyms": [gym_shared, gym_home],
        "selectedGymID": GYM_SHARED_ID.to_uppercase(),
        "defaultSplit": "Push",
        "pausedDays": ["Upper / Lower", "Upper body"],
        "strengthProfile": {
            "experience": "Training regularly",
            "age": "18–39",
            "sex": "Male",
            "references": ["benchPress", { "load": 185.0, "unit": "lb", "reps": 5 }],
            "preferredName": "SyntheticLifter"
        },
        "health": {
            "importWorkouts": true,
            "useForRecovery": true,
            "includeMetrics": true,
            "remindToTrack": false,
            "reviewStoreID": IOS_REVIEW_NAMESPACE.to_uppercase()
        },
        "routines": [
            {
                "id": ROUTINE_IOS_ID.to_uppercase(),
                "name": "Push Power A",
                "split": "Push",
                "minutes": 45,
                "unit": "lb",
                "sourceGymName": "Synthetic Iron Club",
                "defaultMode": "adapt",
                "updatedAt": apple_ref("2026-01-09T18:00:00Z"),
                "lifts": [
                    {
                        "id": "50000000-0000-4000-8000-000000000001",
                        "exercise": "benchPress",
                        "pinned": true,
                        "sets": [
                            { "load": 135.0, "reps": 5, "isWarmup": true },
                            { "load": 185.0, "reps": 5, "isWarmup": false }
                        ]
                    }
                ]
            }
        ],
        "minutes": 45,
        "preferences": ["benchPress", "Preferred", "backSquat", "Less often"],
        "preferenceNotes": ["benchPress", "Pause 1s on chest"],
        "loadingSchemes": ["benchPress", "topSetBackOff"],
        "recoveryOverrides": [
            "Chest", { "value": 65, "setAt": apple_ref("2026-01-11T09:00:00Z") }
        ],
        "variability": "balanced",
        "goal": "strength",
        "trainingDaysPerWeek": 4,
        "startWithSuggestions": true,
        "restAlertsEnabled": true,
        "anchorHeavyBarbellFirst": true,
        "coachPriority": { "split": "Push", "exercise": "benchPress" },
        "stationNotes": [
            {
                "gymID": GYM_SHARED_ID.to_uppercase(),
                "exercise": "machineChestPress",
                "station": "Converging Press 2",
                "seat": 4,
                "grip": "middle"
            }
        ],
        "weeklyGoal": ["Push", 14, "Pull", 14, "Legs", 12],
        "history": [
            {
                "id": WORKOUT_IOS_COMPLETED_ID.to_uppercase(),
                "plan": {
                    "gym": gym_shared,
                    "split": "Push",
                    "minutes": 45,
                    "lifts": [
                        {
                            "exercise": "benchPress",
                            "sets": [
                                { "load": 135.0, "reps": 5, "isWarmup": true },
                                { "load": 185.0, "reps": 5, "isWarmup": false }
                            ]
                        }
                    ]
                },
                "startedAt": apple_ref("2026-01-10T10:00:00Z"),
                "finishedAt": apple_ref("2026-01-10T10:45:00Z"),
                "completed": [
                    {
                        "id": SET_IOS_EXPLICIT_ID.to_uppercase(),
                        "exercise": "benchPress",
                        "actual": { "load": 135.0, "reps": 5, "isWarmup": true },
                        "loggedAt": apple_ref("2026-01-10T10:05:00Z")
                    },
                    {
                        "exercise": "benchPress",
                        "actual": { "load": 185.0, "reps": 5, "isWarmup": false },
                        "repsInReserve": 2,
                        "loggedAt": apple_ref("2026-01-10T10:12:00Z")
                    }
                ],
                "review": {
                    "split": "Push",
                    "customMuscles": [],
                    "effort": 8,
                    "feelings": ["Chest", "Sore", "Shoulders", "Fine"],
                    "notes": "Strong bar speed on top set."
                }
            }
        ],
        "active": {
            "id": WORKOUT_IOS_ACTIVE_ID.to_uppercase(),
            "plan": {
                "gym": gym_shared,
                "split": "Pull",
                "minutes": 30,
                "lifts": [
                    {
                        "exercise": "barbellRow",
                        "sets": [
                            { "load": 135.0, "reps": 8, "isWarmup": false },
                            { "load": 135.0, "reps": 8, "isWarmup": false }
                        ]
                    }
                ]
            },
            "startedAt": apple_ref("2026-01-15T11:30:00Z"),
            "completed": [
                {
                    "exercise": "barbellRow",
                    "actual": { "load": 135.0, "reps": 8, "isWarmup": false },
                    "repsInReserve": 3,
                    "loggedAt": apple_ref("2026-01-15T11:35:00Z")
                }
            ],
            "preparedSet": {
                "workout": WORKOUT_IOS_ACTIVE_ID.to_uppercase(),
                "exercise": "barbellRow",
                "set": 1,
                "load": 140.0,
                "reps": 8
            },
            "restStartedAt": apple_ref("2026-01-15T11:35:00Z"),
            "restUntil": apple_ref("2026-01-15T11:37:00Z")
        }
    });
    serde_json::to_string_pretty(&log).unwrap()
}

fn build_ios_imported_reviews_json() -> String {
    let run_key = imported_review_lookup_key(IOS_REVIEW_NAMESPACE, HK_RUN_UUID);
    let unmatched_key = imported_review_lookup_key(
        IOS_REVIEW_NAMESPACE,
        "99999999-9999-4999-8999-999999999999",
    );
    let reviews = json!({
        run_key: {
            "customMuscles": ["Quads", "Calves"],
            "effort": 7,
            "feelings": ["Quads", "Sore", "Calves", "Fine"],
            "notes": "Steady aerobic tempo run."
        },
        unmatched_key: {
            "customMuscles": ["Core"],
            "effort": 6,
            "feelings": ["Core", "Fine"],
            "notes": "Unmatched external review preserved losslessly."
        }
    });
    serde_json::to_string_pretty(&reviews).unwrap()
}

/// Synthetic Android Hearth Fit v1 JSON exercising standard JSON objects + ISO-8601 string dates.
fn build_android_training_json() -> String {
    let gym_shared = json!({
        "id": GYM_SHARED_ID,
        "name": "Synthetic Iron Club",
        "equipment": ["barbell", "bench", "rack", "dumbbells", "lowCable", "chestPressMachine"],
        "unit": "lb",
        "bar": { "minimum": 45.0, "increment": 5.0, "maximum": 315.0 },
        "dumbbell": { "minimum": 5.0, "increment": 5.0, "maximum": 80.0 },
        "barPlates": [45.0, 25.0, 10.0, 5.0, 2.5],
        "barPlatePairs": { "45.0": 2, "25.0": 2, "10.0": 2, "5.0": 2, "2.5": 2 },
        "usePlateIncrements": true,
        "customRanges": {
            "lowCable": { "minimum": 10.0, "increment": 5.0, "maximum": 150.0 }
        }
    });

    let gym_travel = json!({
        "id": GYM_ANDROID_TRAVEL_ID,
        "name": "Synthetic Hotel Gym",
        "equipment": ["dumbbells", "pullUpBar"],
        "unit": "kg",
        "bar": { "minimum": 20.0, "increment": 2.5, "maximum": 140.0 },
        "dumbbell": { "minimum": 2.5, "increment": 2.5, "maximum": 30.0 }
    });

    let log = json!({
        "version": 1,
        "gyms": [gym_shared, gym_travel],
        "health": {
            "importWorkouts": true,
            "useForRecovery": true,
            "includeMetrics": false,
            "reviewStoreID": ANDROID_REVIEW_NAMESPACE
        },
        "routines": [
            {
                "id": ROUTINE_ANDROID_ID,
                "name": "Travel Pull Express",
                "split": "Pull",
                "minutes": 30,
                "unit": "kg",
                "sourceGymName": "Synthetic Hotel Gym",
                "defaultMode": "updateWeights",
                "updatedAt": "2026-01-12T16:30:00Z",
                "lifts": [
                    {
                        "id": "50000000-0000-4000-8000-000000000002",
                        "exercise": "dumbbellRow",
                        "pinned": false,
                        "sets": [
                            { "load": 25.0, "reps": 10, "isWarmup": false }
                        ]
                    }
                ]
            }
        ],
        "preferences": { "dumbbellRow": "Preferred" },
        "preferenceNotes": { "dumbbellRow": "Use straps on final set" },
        "loadingSchemes": { "dumbbellRow": "doubleProgression" },
        "weeklyGoal": { "Push": 14, "Pull": 14, "Legs": 12 },
        "stationNotes": [
            {
                "gymID": GYM_SHARED_ID,
                "exercise": "latPulldown",
                "station": "Stack 3",
                "seat": 2,
                "grip": "wide"
            }
        ],
        "history": [
            {
                "id": WORKOUT_ANDROID_COMPLETED_ID,
                "plan": {
                    "gym": gym_travel,
                    "split": "Pull",
                    "minutes": 30,
                    "lifts": [
                        {
                            "exercise": "dumbbellRow",
                            "sets": [
                                { "load": 25.0, "reps": 10, "isWarmup": false }
                            ]
                        }
                    ]
                },
                "startedAt": "2026-01-13T17:00:00Z",
                "finishedAt": "2026-01-13T17:28:00Z",
                "completed": [
                    {
                        "id": SET_ANDROID_EXPLICIT_ID,
                        "exercise": "dumbbellRow",
                        "actual": { "load": 25.0, "reps": 10, "isWarmup": false },
                        "repsInReserve": 1,
                        "loggedAt": "2026-01-13T17:10:00Z"
                    }
                ],
                "review": {
                    "split": "Pull",
                    "customMuscles": [],
                    "effort": 7,
                    "feelings": { "Back": "Fine" },
                    "notes": "Quick hotel pull session."
                }
            }
        ]
    });
    serde_json::to_string_pretty(&log).unwrap()
}

fn build_android_imported_reviews_json() -> String {
    let ride_key = imported_review_lookup_key(ANDROID_REVIEW_NAMESPACE, HC_RIDE_UUID);
    let reviews = json!({
        ride_key: {
            "customMuscles": ["Quads", "Glutes"],
            "effort": 6,
            "feelings": { "Quads": "Fine" },
            "notes": "Easy cadence endurance ride."
        }
    });
    serde_json::to_string_pretty(&reviews).unwrap()
}

fn build_migration_input() -> MigrationInput {
    MigrationInput {
        exports: vec![
            PhoneTrainingExport {
                platform: "ios".to_string(),
                device_id: "ios-test-phone-1".to_string(),
                training_log_json: build_ios_training_json(),
                imported_reviews_json: Some(build_ios_imported_reviews_json()),
                review_namespace: None, // inferred from health.reviewStoreID
            },
            PhoneTrainingExport {
                platform: "android".to_string(),
                device_id: "android-test-phone-1".to_string(),
                training_log_json: build_android_training_json(),
                imported_reviews_json: Some(build_android_imported_reviews_json()),
                review_namespace: None, // inferred from health.reviewStoreID
            },
        ],
        explicit_links: vec![ExplicitWorkoutLink {
            ecosystem: "ios".to_string(),
            external_workout_id: HK_RUN_UUID.to_uppercase(),
            canonical_workout_id: Some("rw_ios_run".to_string()),
            raw_workout_id: Some("rw_ios_run".to_string()),
            training_workout_id: None,
            link_source: "explicit_healthkit_link".to_string(),
        }],
    }
}

fn collect_all_files_recursively(dir: &Path, out: &mut Vec<std::path::PathBuf>) {
    for entry in fs::read_dir(dir).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            collect_all_files_recursively(&path, out);
        } else {
            out.push(path);
        }
    }
}

#[test]
fn migrate_v0_2_0_vault_with_ios_and_android_snapshots_is_lossless_and_idempotent() {
    let tmp = tempfile::tempdir().unwrap();
    let db_path = tmp.path().join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x42; 32]);

    seed_v0_2_0_vault_db(&db_path, &key);

    // Capture exact v0.2.0 pre-migration table digests so we can prove zero mutation of v0.2.0 data.
    let pre_snapshot = {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(db.schema_version().unwrap(), 2);
        capture_vault_state_snapshot(&db).unwrap()
    };
    assert!(!pre_snapshot.tables.contains_key("training_workouts"));

    let input = build_migration_input();

    // Run 1: Upgrade v2 -> v3 and import both iOS & Android Hearth Fit snapshots.
    let mut db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    let report1 = migrate_vault_and_hearthfit_snapshots(&mut db, &input).unwrap();
    assert_eq!(report1.from_schema_version, 2);
    assert_eq!(report1.to_schema_version, LATEST_SCHEMA_VERSION);
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);

    // Verify counts on Run 1:
    // 3 unique gyms (shared deduplicated cleanly across iOS & Android + iOS home + Android travel)
    assert_eq!(report1.gyms.inserted, 3);
    assert_eq!(report1.gyms.updated, 0);
    // 2 routines
    assert_eq!(report1.routines.inserted, 2);
    // 3 workouts (iOS completed + iOS active + Android completed)
    assert_eq!(report1.workouts.inserted, 3);
    // 4 sets (2 in iOS completed [1 explicit, 1 legacy UUIDv5] + 1 in iOS active [legacy UUIDv5] + 1 in Android completed)
    assert_eq!(report1.sets.inserted, 4);
    assert_eq!(report1.legacy_sets_assigned_uuidv5, 2);
    // 5 reviews (2 session-attached + 2 resolved imported reviews + 1 unresolved opaque imported review)
    assert_eq!(report1.reviews.inserted, 5);
    assert_eq!(report1.resolved_imported_reviews, 2);
    assert_eq!(report1.unresolved_imported_reviews, 1);
    // 4 HealthKit / Health Connect links covering all 4 raw_workouts
    assert_eq!(report1.healthkit_links.inserted, 4);

    // Verify deterministic UUIDv5 legacy set ID matches helper.
    let expected_legacy_id = deterministic_legacy_set_id(
        WORKOUT_IOS_COMPLETED_ID,
        1,
        "benchPress",
        "2026-01-10T10:12:00Z",
        false,
    );
    let (legacy_load, legacy_reps, legacy_rir): (f64, i64, Option<i64>) = db
        .conn()
        .query_row(
            "SELECT load, reps, reps_in_reserve FROM training_sets WHERE id = ?1",
            [&expected_legacy_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .unwrap();
    assert_eq!(legacy_load, 185.0);
    assert_eq!(legacy_reps, 5);
    assert_eq!(legacy_rir, Some(2));

    // Verify HealthKit strength UUID linked to BOTH paired canonical workout ID AND local training_workout_id.
    let (hk_canonical, hk_raw, hk_training): (String, Option<String>, Option<String>) = db
        .conn()
        .query_row(
            "SELECT canonical_workout_id, raw_workout_id, training_workout_id
             FROM healthkit_workout_links
             WHERE ecosystem = 'ios' AND external_workout_id = ?1",
            [HK_STRENGTH_UUID],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .unwrap();
    assert_eq!(hk_canonical, "pair_strength_1");
    assert_eq!(hk_raw.as_deref(), Some("rw_ios_strength"));
    assert_eq!(hk_training.as_deref(), Some(WORKOUT_IOS_COMPLETED_ID));

    // Verify paired Android Health Connect strength UUID ALSO links to the same canonical + training workout.
    let (hc_canonical, hc_raw, hc_training): (String, Option<String>, Option<String>) = db
        .conn()
        .query_row(
            "SELECT canonical_workout_id, raw_workout_id, training_workout_id
             FROM healthkit_workout_links
             WHERE ecosystem = 'android' AND external_workout_id = ?1",
            [HC_STRENGTH_UUID],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .unwrap();
    assert_eq!(hc_canonical, "pair_strength_1");
    assert_eq!(hc_raw.as_deref(), Some("rw_and_strength"));
    assert_eq!(hc_training.as_deref(), Some(WORKOUT_IOS_COMPLETED_ID));

    // Verify resolved ImportedReviews for iOS run & Android ride + preserved unresolved opaque review.
    let run_notes: String = db
        .conn()
        .query_row(
            "SELECT notes FROM training_reviews WHERE ecosystem = 'ios' AND external_workout_id = ?1",
            [HK_RUN_UUID],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(run_notes, "Steady aerobic tempo run.");

    let ride_notes: String = db
        .conn()
        .query_row(
            "SELECT notes FROM training_reviews WHERE ecosystem = 'android' AND external_workout_id = ?1",
            [HC_RIDE_UUID],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(ride_notes, "Easy cadence endurance ride.");

    let opaque_count: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM training_reviews WHERE target_kind = 'imported_workout' AND external_workout_id IS NULL",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(opaque_count, 1);

    // Verify all preference scopes were preserved (both iOS & Android health_settings + station_notes).
    let pref_scopes: BTreeMap<String, i64> = {
        let mut stmt = db
            .conn()
            .prepare("SELECT scope, count(*) FROM training_preferences GROUP BY scope")
            .unwrap();
        stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)))
            .unwrap()
            .map(Result::unwrap)
            .collect()
    };
    assert_eq!(pref_scopes.get("health_settings"), Some(&2));
    assert_eq!(pref_scopes.get("station_notes"), Some(&2));
    assert_eq!(pref_scopes.get("exercise_pref"), Some(&3));
    assert_eq!(pref_scopes.get("exercise_note"), Some(&2));
    assert_eq!(pref_scopes.get("loading_scheme"), Some(&2));
    assert_eq!(pref_scopes.get("weekly_goal"), Some(&3));
    assert_eq!(pref_scopes.get("paused_day"), Some(&1));
    assert_eq!(pref_scopes.get("recovery_override"), Some(&1));
    assert_eq!(pref_scopes.get("strength_profile"), Some(&1));
    assert_eq!(pref_scopes.get("coach_priority"), Some(&1));
    assert!(pref_scopes.get("setting").copied().unwrap_or(0) >= 8);

    // Verify 100% verbatim preservation of all unchanged v0.2.0 tables, and lossless additive
    // schema v5 upgrade of `raw_workouts` (row count & original rows intact, new columns defaulted).
    let post_run1 = capture_vault_state_snapshot(&db).unwrap();
    for table in [
        "devices",
        "workout_pairs",
        "manual_unpair_rules",
        "sync_targets",
        "mirror_components",
        "tombstones",
        "secrets",
    ] {
        assert_eq!(
            post_run1.tables.get(table),
            pre_snapshot.tables.get(table),
            "v0.2.0 table '{table}' must be preserved verbatim during migration"
        );
    }
    assert_eq!(
        post_run1.tables.get("raw_workouts").unwrap().row_count,
        pre_snapshot.tables.get("raw_workouts").unwrap().row_count,
        "raw_workouts row count must be preserved verbatim during v2->v5 migration"
    );
    let default_v5_cols: i64 = db
        .conn()
        .query_row(
            "SELECT count(*) FROM raw_workouts WHERE originating_app IS NULL AND device_kind = 'unknown'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(default_v5_cols, 4);

    // Run 2 (Idempotency): Re-running with the exact same inputs creates 0 duplicates and 0 updates.
    let report2 = migrate_vault_and_hearthfit_snapshots(&mut db, &input).unwrap();
    assert_eq!(report2.from_schema_version, LATEST_SCHEMA_VERSION);
    assert_eq!(report2.to_schema_version, LATEST_SCHEMA_VERSION);
    assert_eq!(report2.total_inserted(), 0, "second run must insert 0 rows");
    assert_eq!(report2.total_updated(), 0, "second run must update 0 rows");
    assert_eq!(report2.total_unchanged(), report1.total_inserted());

    let post_run2 = capture_vault_state_snapshot(&db).unwrap();
    for table in [
        "raw_workouts",
        "dedupe_engine_state",
        "training_gyms",
        "training_routines",
        "training_workouts",
        "training_sets",
        "training_preferences",
        "training_reviews",
        "healthkit_workout_links",
    ] {
        let d1: &TableDigest = post_run1.tables.get(table).unwrap();
        let d2: &TableDigest = post_run2.tables.get(table).unwrap();
        assert_eq!(
            d1, d2,
            "table '{table}' must have identical row counts and field digests after idempotent 2nd run"
        );
    }
    assert_eq!(post_run2.tables.get("migration_runs").unwrap().row_count, 1);
}

#[test]
fn encrypted_backup_and_verified_rollback_restores_exact_v0_2_0_state() {
    let tmp = tempfile::tempdir().unwrap();
    let live_dir = tmp.path().join("live_vault");
    let phones_dir = tmp.path().join("phones");
    let backup_dir = tmp.path().join("backup_out");
    fs::create_dir_all(&live_dir).unwrap();
    fs::create_dir_all(&phones_dir).unwrap();

    let db_path = live_dir.join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x77; 32]);
    let key_hex = key.to_hex();

    // Place plaintext key files in live_dir to verify backup NEVER copies them.
    fs::write(live_dir.join("master.key"), &key_hex).unwrap();
    fs::write(live_dir.join("relay.token"), "synthetic-relay-token-xyz").unwrap();

    seed_v0_2_0_vault_db(&db_path, &key);

    // Write live phone export files.
    let ios_training_path = phones_dir.join("ios_training.json");
    let ios_reviews_path = phones_dir.join(format!("{}.json", IOS_REVIEW_NAMESPACE.to_uppercase()));
    let android_training_path = phones_dir.join("android_training.json");
    let android_reviews_path =
        phones_dir.join(format!("{}.json", ANDROID_REVIEW_NAMESPACE.to_uppercase()));

    let orig_ios_training = build_ios_training_json();
    let orig_ios_reviews = build_ios_imported_reviews_json();
    let orig_android_training = build_android_training_json();
    let orig_android_reviews = build_android_imported_reviews_json();

    fs::write(&ios_training_path, &orig_ios_training).unwrap();
    fs::write(&ios_reviews_path, &orig_ios_reviews).unwrap();
    fs::write(&android_training_path, &orig_android_training).unwrap();
    fs::write(&android_reviews_path, &orig_android_reviews).unwrap();

    let phone_specs = vec![
        PhoneSnapshotSpec {
            id: "ios-training".to_string(),
            platform: "ios".to_string(),
            kind: "training_log".to_string(),
            source_path: ios_training_path.clone(),
        },
        PhoneSnapshotSpec {
            id: "ios-reviews".to_string(),
            platform: "ios".to_string(),
            kind: "imported_reviews".to_string(),
            source_path: ios_reviews_path.clone(),
        },
        PhoneSnapshotSpec {
            id: "android-training".to_string(),
            platform: "android".to_string(),
            kind: "training_log".to_string(),
            source_path: android_training_path.clone(),
        },
        PhoneSnapshotSpec {
            id: "android-reviews".to_string(),
            platform: "android".to_string(),
            kind: "imported_reviews".to_string(),
            source_path: android_reviews_path.clone(),
        },
    ];

    // Refuses backing up into live directory.
    assert!(create_encrypted_migration_backup(&db_path, &key, &live_dir, &phone_specs).is_err());

    let pre_state = {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        capture_vault_state_snapshot(&db).unwrap()
    };
    assert_eq!(pre_state.schema_version, 2);

    // Create encrypted pre-migration backup.
    let manifest =
        create_encrypted_migration_backup(&db_path, &key, &backup_dir, &phone_specs).unwrap();
    assert_eq!(manifest.pre_migration_state, pre_state);
    assert_eq!(manifest.phone_snapshots.len(), 4);

    // Verify ZERO plaintext keys and ZERO unencrypted health/training data anywhere in backup_dir.
    assert!(!backup_dir.join("master.key").exists());
    assert!(!backup_dir.join("relay.token").exists());

    let mut all_backup_files = Vec::new();
    collect_all_files_recursively(&backup_dir, &mut all_backup_files);
    assert_eq!(all_backup_files.len(), 6); // pulsebridge.db + backup_manifest.json + 4 .enc files

    let forbidden_plaintexts = [
        key_hex.as_str(),
        "synthetic-relay-token-xyz",
        "Synthetic Iron Club",
        "Strong bar speed on top set.",
        "Steady aerobic tempo run.",
        "Easy cadence endurance ride.",
        "SyntheticLifter",
        "Morning Tempo Run",
    ];
    for file_path in &all_backup_files {
        let raw = fs::read(file_path).unwrap();
        let lossy = String::from_utf8_lossy(&raw);
        for needle in &forbidden_plaintexts {
            assert!(
                !lossy.contains(needle),
                "backup file {} leaked plaintext sentinel '{}'",
                file_path.display(),
                needle
            );
        }
    }

    // Perform full migration (schema v2 -> latest) and simulate subsequent mutations on live DB & phones.
    {
        let mut db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        let report = migrate_vault_and_hearthfit_snapshots(&mut db, &build_migration_input()).unwrap();
        assert_eq!(report.to_schema_version, LATEST_SCHEMA_VERSION);
        db.append_audit("info", "post-migrate", "post-migration write")
            .unwrap();
    }
    fs::write(&ios_training_path, "{\"mutated\": true}").unwrap();
    fs::write(&android_reviews_path, "{}").unwrap();

    // Verify live DB is at latest schema version prior to rollback.
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);
    }

    // Execute rollback.
    let rollback = restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).unwrap();
    assert_eq!(rollback.restored_schema_version, 2);
    assert_eq!(rollback.restored_phone_snapshots, 4);
    assert_eq!(rollback.restored_state, pre_state);

    // Re-open live DB without auto-migrating and assert exact v0.2.0 restoration.
    let restored_db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    assert_eq!(restored_db.schema_version().unwrap(), 2);
    let restored_state = capture_vault_state_snapshot(&restored_db).unwrap();
    assert_eq!(restored_state, pre_state);
    assert!(!restored_state.tables.contains_key("training_workouts"));

    // Assert restored secret still decrypts cleanly.
    let shared = Arc::new(Mutex::new(restored_db));
    let vault = EncryptedSqlVault::new(shared, &key).unwrap();
    assert_eq!(
        vault
            .get("vault.synthetic_token")
            .unwrap()
            .unwrap()
            .as_str(),
        "synthetic-secret-value-42"
    );

    // Assert every phone file is byte-for-byte identical to pre-migration snapshot.
    assert_eq!(fs::read_to_string(&ios_training_path).unwrap(), orig_ios_training);
    assert_eq!(fs::read_to_string(&ios_reviews_path).unwrap(), orig_ios_reviews);
    assert_eq!(
        fs::read_to_string(&android_training_path).unwrap(),
        orig_android_training
    );
    assert_eq!(
        fs::read_to_string(&android_reviews_path).unwrap(),
        orig_android_reviews
    );
}

#[test]
fn rollback_fails_closed_on_wrong_key_or_tampered_backup_without_mutating_live_db() {
    let tmp = tempfile::tempdir().unwrap();
    let live_dir = tmp.path().join("live");
    let phones_dir = tmp.path().join("phones");
    let backup_dir = tmp.path().join("backup");
    fs::create_dir_all(&live_dir).unwrap();
    fs::create_dir_all(&phones_dir).unwrap();

    let db_path = live_dir.join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x33; 32]);
    let wrong_key = MasterKey::from_bytes([0x99; 32]);

    seed_v0_2_0_vault_db(&db_path, &key);
    let ios_path = phones_dir.join("ios_training.json");
    fs::write(&ios_path, build_ios_training_json()).unwrap();

    let specs = vec![PhoneSnapshotSpec {
        id: "ios-training".to_string(),
        platform: "ios".to_string(),
        kind: "training_log".to_string(),
        source_path: ios_path.clone(),
    }];
    create_encrypted_migration_backup(&db_path, &key, &backup_dir, &specs).unwrap();

    // Upgrade live DB to v3 and mutate phone file so we can prove failed rollbacks never touch them.
    {
        let mut db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        migrate_vault_and_hearthfit_snapshots(&mut db, &build_migration_input()).unwrap();
    }
    let live_v3_state = {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        capture_vault_state_snapshot(&db).unwrap()
    };
    assert_eq!(live_v3_state.schema_version, LATEST_SCHEMA_VERSION);
    let mutated_phone = "{\"live_after_migration\": true}";
    fs::write(&ios_path, mutated_phone).unwrap();

    // 1. Wrong key fails closed without mutating live DB or phone file.
    assert!(restore_encrypted_migration_backup(&backup_dir, &db_path, &wrong_key, None).is_err());
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(capture_vault_state_snapshot(&db).unwrap(), live_v3_state);
    }
    assert_eq!(fs::read_to_string(&ios_path).unwrap(), mutated_phone);

    // 2. Tampering 1 byte in sealed phone ciphertext fails closed.
    let enc_path = backup_dir.join("snapshots/ios-training.enc");
    let orig_enc = fs::read(&enc_path).unwrap();
    let mut tampered_enc = orig_enc.clone();
    let last_idx = tampered_enc.len() - 1;
    tampered_enc[last_idx] ^= 0x01;
    fs::write(&enc_path, &tampered_enc).unwrap();

    assert!(restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).is_err());
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(capture_vault_state_snapshot(&db).unwrap(), live_v3_state);
    }
    assert_eq!(fs::read_to_string(&ios_path).unwrap(), mutated_phone);

    // 3. Even if manifest ciphertext_sha256 is forged to match tampered ciphertext, XChaCha20-Poly1305 AEAD fails closed!
    let manifest_path = backup_dir.join("backup_manifest.json");
    let orig_manifest_raw = fs::read_to_string(&manifest_path).unwrap();
    let mut manifest_val: serde_json::Value = serde_json::from_str(&orig_manifest_raw).unwrap();
    use sha2::{Digest, Sha256};
    let forged_sha = hex::encode(Sha256::digest(&tampered_enc));
    manifest_val["phone_snapshots"][0]["ciphertext_sha256"] = serde_json::Value::String(forged_sha);
    fs::write(
        &manifest_path,
        serde_json::to_string_pretty(&manifest_val).unwrap(),
    )
    .unwrap();

    let err = restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).unwrap_err();
    assert!(
        err.to_string().contains("decrypt") || err.to_string().contains("authenticate"),
        "expected AEAD decrypt failure, got: {err}"
    );
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(capture_vault_state_snapshot(&db).unwrap(), live_v3_state);
    }

    // Restore valid phone .enc + manifest, then tamper backup SQLCipher DB file.
    fs::write(&enc_path, &orig_enc).unwrap();
    fs::write(&manifest_path, &orig_manifest_raw).unwrap();

    let bak_db_path = backup_dir.join("pulsebridge.db");
    let mut tampered_db = fs::read(&bak_db_path).unwrap();
    tampered_db[64] ^= 0xFF;
    fs::write(&bak_db_path, &tampered_db).unwrap();

    assert!(restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).is_err());
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(capture_vault_state_snapshot(&db).unwrap(), live_v3_state);
    }
}

#[test]
fn invalid_hearthfit_inputs_fail_closed_without_upgrading_schema() {
    let tmp = tempfile::tempdir().unwrap();
    let db_path = tmp.path().join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x55; 32]);
    seed_v0_2_0_vault_db(&db_path, &key);

    let mut db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    assert_eq!(db.schema_version().unwrap(), 2);

    // Unsupported version fails before touching schema.
    let bad_version = MigrationInput {
        exports: vec![PhoneTrainingExport {
            platform: "ios".to_string(),
            device_id: "ios-test-phone-1".to_string(),
            training_log_json: r#"{"version": 99, "gyms": []}"#.to_string(),
            imported_reviews_json: None,
            review_namespace: None,
        }],
        explicit_links: Vec::new(),
    };
    assert!(migrate_vault_and_hearthfit_snapshots(&mut db, &bad_version).is_err());
    assert_eq!(db.schema_version().unwrap(), 2);

    // Odd-length Swift alternating map fails cleanly.
    let bad_swift_map = MigrationInput {
        exports: vec![PhoneTrainingExport {
            platform: "ios".to_string(),
            device_id: "ios-test-phone-1".to_string(),
            training_log_json: r#"{"version": 1, "gyms": [], "preferences": ["benchPress"]}"#
                .to_string(),
            imported_reviews_json: None,
            review_namespace: None,
        }],
        explicit_links: Vec::new(),
    };
    assert!(migrate_vault_and_hearthfit_snapshots(&mut db, &bad_swift_map).is_err());
    assert_eq!(db.schema_version().unwrap(), 2);
}

#[test]
fn v2_to_v5_migration_populates_hearth_dedupe_canonical_workouts_is_idempotent_and_rolls_back_to_v2()
{
    let tmp = tempfile::tempdir().unwrap();
    let live_dir = tmp.path().join("live_v5");
    let phones_dir = tmp.path().join("phones_v5");
    let backup_dir = tmp.path().join("backup_v5");
    fs::create_dir_all(&live_dir).unwrap();
    fs::create_dir_all(&phones_dir).unwrap();

    let db_path = live_dir.join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x88; 32]);
    seed_v0_2_0_vault_db(&db_path, &key);

    let ios_training_path = phones_dir.join("ios_training.json");
    let ios_reviews_path = phones_dir.join(format!("{}.json", IOS_REVIEW_NAMESPACE.to_uppercase()));
    fs::write(&ios_training_path, build_ios_training_json()).unwrap();
    fs::write(&ios_reviews_path, build_ios_imported_reviews_json()).unwrap();

    let phone_specs = vec![
        PhoneSnapshotSpec {
            id: "ios-training".to_string(),
            platform: "ios".to_string(),
            kind: "training_log".to_string(),
            source_path: ios_training_path.clone(),
        },
        PhoneSnapshotSpec {
            id: "ios-reviews".to_string(),
            platform: "ios".to_string(),
            kind: "imported_reviews".to_string(),
            source_path: ios_reviews_path.clone(),
        },
    ];

    let pre_v2_state = {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(db.schema_version().unwrap(), 2);
        capture_vault_state_snapshot(&db).unwrap()
    };

    create_encrypted_migration_backup(&db_path, &key, &backup_dir, &phone_specs).unwrap();

    // Upgrade v2 -> v5 and import iOS + Android Hearth Fit data.
    let input = build_migration_input();
    let mut db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    let report1 = migrate_vault_and_hearthfit_snapshots(&mut db, &input).unwrap();
    assert_eq!(report1.from_schema_version, 2);
    assert_eq!(report1.to_schema_version, LATEST_SCHEMA_VERSION);
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);

    // Verify all Schema v5/v6 tables exist.
    let v5_snap1 = capture_vault_state_snapshot(&db).unwrap();
    for table in [
        "dedupe_engine_state",
        "raw_sleep_sessions",
        "raw_hrv_samples",
        "raw_rhr_samples",
        "health_sample_tombstones",
        "canonical_triage_decisions",
        "canonical_triage_conflicts",
        "canonical_triage_mutations",
    ] {
        assert!(
            v5_snap1.tables.contains_key(table),
            "expected v5/v6 table '{table}' to exist after migration"
        );
    }

    // Verify hearth-dedupe populated canonical workouts, legacy links, mirrors, reviews, and tombstones.
    let rev1 = get_canonical_revision(&db).unwrap();
    assert!(rev1 >= 1, "expected canonical_revision >= 1 after migration");

    let canonical = get_canonical_workouts(&db).unwrap();
    // 4 canonical workouts:
    //  1) 3-source merged strength session (HearthFit + AppleHealth + HealthConnect via legacy link)
    //  2) Standalone AppleHealth run (with resolved ImportedReview)
    //  3) Standalone HealthConnect ride (with resolved ImportedReview)
    //  4) Standalone HearthFit Android completed session (with attached set + review)
    assert_eq!(canonical.len(), 4);

    let hf_ios_key = RecordKey::new(DedupeEcosystem::HearthFit, WORKOUT_IOS_COMPLETED_ID);
    let hk_strength_key = RecordKey::new(
        DedupeEcosystem::AppleHealth,
        HK_STRENGTH_UUID.to_uppercase(),
    );
    let hc_strength_key = RecordKey::new(
        DedupeEcosystem::HealthConnect,
        HC_STRENGTH_UUID.to_uppercase(),
    );
    let merged_strength = canonical
        .iter()
        .find(|cw| cw.source_keys.contains(&hf_ios_key))
        .expect("merged Hearth Fit strength workout must exist");
    assert_eq!(merged_strength.source_keys.len(), 3);
    assert!(merged_strength.source_keys.contains(&hk_strength_key));
    assert!(merged_strength.source_keys.contains(&hc_strength_key));
    assert_eq!(
        merged_strength.primary_key, hf_ios_key,
        "Hearth Fit record with completed sets must win primary richness"
    );
    assert_eq!(merged_strength.attached_sets.len(), 2);
    assert_eq!(merged_strength.attached_reviews.len(), 1);
    assert_eq!(
        merged_strength.attached_reviews[0].notes.as_deref(),
        Some("Strong bar speed on top set.")
    );

    let hk_run_key = RecordKey::new(DedupeEcosystem::AppleHealth, HK_RUN_UUID.to_uppercase());
    let run_cw = canonical
        .iter()
        .find(|cw| cw.source_keys.contains(&hk_run_key))
        .expect("Apple Health run must exist");
    assert_eq!(run_cw.attached_reviews.len(), 1);
    assert_eq!(
        run_cw.attached_reviews[0].notes.as_deref(),
        Some("Steady aerobic tempo run.")
    );

    let hc_ride_key = RecordKey::new(DedupeEcosystem::HealthConnect, HC_RIDE_UUID.to_uppercase());
    let ride_cw = canonical
        .iter()
        .find(|cw| cw.source_keys.contains(&hc_ride_key))
        .expect("Health Connect ride must exist");
    assert_eq!(ride_cw.attached_reviews.len(), 1);
    assert_eq!(
        ride_cw.attached_reviews[0].notes.as_deref(),
        Some("Easy cadence endurance ride.")
    );

    // Verify legacy mirror mapping (`hc-mirror-run-99` -> `HK_RUN_UUID`) and passive tombstone preserved.
    let engine_snap = load_dedupe_snapshot(&db).unwrap();
    assert_eq!(
        engine_snap
            .mirror_map
            .get(&RecordKey::new(
                DedupeEcosystem::HealthConnect,
                "hc-mirror-run-99"
            )),
        Some(&hk_run_key)
    );
    assert!(engine_snap.passive_tombstones.iter().any(|t| {
        t.ecosystem == DedupeEcosystem::AppleHealth && t.origin_prefix == "hk-deleted-steps-12"
    }));

    // Re-running migration & dedupe sync must be 100% idempotent.
    let report2 = migrate_vault_and_hearthfit_snapshots(&mut db, &input).unwrap();
    assert_eq!(report2.total_inserted(), 0);
    assert_eq!(report2.total_updated(), 0);
    let sync2 = sync_vault_to_dedupe_engine(&mut db).unwrap();
    assert!(!sync2.state_changed);
    assert_eq!(sync2.canonical_revision, rev1);
    assert_eq!(get_canonical_workouts(&db).unwrap(), canonical);
    let v5_snap2 = capture_vault_state_snapshot(&db).unwrap();
    assert_eq!(
        v5_snap2.tables.get("dedupe_engine_state"),
        v5_snap1.tables.get("dedupe_engine_state")
    );
    drop(db);

    // Roll back to v2 and verify identical pre-migration state.
    let rollback = restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).unwrap();
    assert_eq!(rollback.restored_schema_version, 2);
    assert_eq!(rollback.restored_state, pre_v2_state);

    let restored_db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    assert_eq!(restored_db.schema_version().unwrap(), 2);
    let restored_snap = capture_vault_state_snapshot(&restored_db).unwrap();
    assert_eq!(restored_snap, pre_v2_state);
    assert!(!restored_snap.tables.contains_key("dedupe_engine_state"));
}

#[test]
fn v6_to_v7_day_plan_override_migration_and_rollback_preserves_exact_state() {
    let tmp = tempfile::tempdir().unwrap();
    let live_dir = tmp.path().join("live_v6");
    let backup_dir = tmp.path().join("backup_v6");
    fs::create_dir_all(&live_dir).unwrap();

    let db_path = live_dir.join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x67; 32]);

    // 1. Create a genuine schema v6 database populated with pre-existing training data.
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 6).unwrap();
        assert_eq!(db.schema_version().unwrap(), 6);
        let now = "2026-06-15T10:00:00Z";
        db.conn()
            .execute(
                "INSERT INTO training_preferences (
                    scope, pref_key, value_json, source_platform, source_device_id, revision, updated_at
                 ) VALUES ('setting', 'defaultSplit', '\"Push\"', 'ios', 'ios-v6-phone', 1, ?1)",
                [now],
            )
            .unwrap();
    }

    let pre_v6_state = {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(db.schema_version().unwrap(), 6);
        capture_vault_state_snapshot(&db).unwrap()
    };
    assert!(
        !pre_v6_state
            .tables
            .contains_key("training_day_plan_overrides"),
        "schema v6 database must not contain training_day_plan_overrides"
    );

    // 2. Create encrypted pre-migration backup of schema v6 state.
    let manifest = create_encrypted_migration_backup(&db_path, &key, &backup_dir, &[]).unwrap();
    assert_eq!(manifest.pre_migration_state, pre_v6_state);

    // 3. Upgrade v6 -> v7 and migrate a Hearth Fit v1 snapshot containing dayPlanOverride.
    let mut ios_val: serde_json::Value = serde_json::from_str(&build_ios_training_json()).unwrap();
    ios_val["dayPlanOverride"] = json!({
        "date": "2026-06-15",
        "kind": "cardio"
    });
    let input = MigrationInput {
        exports: vec![PhoneTrainingExport {
            platform: "ios".to_string(),
            device_id: "ios-test-phone-1".to_string(),
            training_log_json: serde_json::to_string(&ios_val).unwrap(),
            imported_reviews_json: None,
            review_namespace: None,
        }],
        explicit_links: Vec::new(),
    };

    let mut db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    let report1 = migrate_vault_and_hearthfit_snapshots(&mut db, &input).unwrap();
    assert_eq!(report1.from_schema_version, 6);
    assert_eq!(report1.to_schema_version, LATEST_SCHEMA_VERSION);
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);
    assert_eq!(report1.day_plan_overrides.inserted, 1);

    let (kind, platform, device_id, rev, is_deleted): (String, String, String, i64, i64) = db
        .conn()
        .query_row(
            "SELECT kind, source_platform, source_device_id, revision, is_deleted
             FROM training_day_plan_overrides WHERE date = '2026-06-15'",
            [],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
        )
        .unwrap();
    assert_eq!(kind, "cardio");
    assert_eq!(platform, "ios");
    assert_eq!(device_id, "ios-test-phone-1");
    // Pre-existing v6 training_preferences row had revision = 1, so monotonic global
    // revision allocation assigns revision = 2 and advances vault_revision_state to 2.
    assert_eq!(rev, 2);
    assert_eq!(current_vault_revision(&db).unwrap(), 2);
    assert_eq!(is_deleted, 0);

    let pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull.current_revision, 2);
    assert_eq!(pull.day_plan_overrides.len(), 1);
    assert_eq!(pull.day_plan_overrides[0].date, "2026-06-15");
    assert_eq!(pull.day_plan_overrides[0].revision, 2);

    // SQLite CHECK constraints reject invalid kind or malformed date format.
    assert!(db
        .conn()
        .execute(
            "INSERT INTO training_day_plan_overrides
             (date, kind, source_platform, source_device_id, revision, is_deleted, updated_at)
             VALUES ('2026-06-16', 'strength', 'ios', 'ios-1', 1, 0, '2026-06-16T00:00:00Z')",
            [],
        )
        .is_err());
    assert!(db
        .conn()
        .execute(
            "INSERT INTO training_day_plan_overrides
             (date, kind, source_platform, source_device_id, revision, is_deleted, updated_at)
             VALUES ('2026/06/16', 'rest', 'ios', 'ios-1', 1, 0, '2026-06-16T00:00:00Z')",
            [],
        )
        .is_err());

    // Idempotent 2nd run inserts/updates 0 day_plan_overrides.
    let report2 = migrate_vault_and_hearthfit_snapshots(&mut db, &input).unwrap();
    assert_eq!(report2.day_plan_overrides.inserted, 0);
    assert_eq!(report2.day_plan_overrides.updated, 0);
    assert_eq!(report2.day_plan_overrides.unchanged, 1);
    drop(db);

    // 4. Verified rollback restores exact pre-migration schema v6 database.
    let rollback = restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).unwrap();
    assert_eq!(rollback.restored_schema_version, 6);
    assert_eq!(rollback.restored_state, pre_v6_state);

    let restored_db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
    assert_eq!(restored_db.schema_version().unwrap(), 6);
    let restored_snap = capture_vault_state_snapshot(&restored_db).unwrap();
    assert_eq!(restored_snap, pre_v6_state);
    assert!(
        !restored_snap
            .tables
            .contains_key("training_day_plan_overrides"),
        "rolled-back schema v6 database must not contain training_day_plan_overrides"
    );
}

#[test]
fn legacy_reimport_preserves_deleted_overrides_and_tombstones() {
    let key = MasterKey::from_bytes([0x68; 32]);
    let mut db = Database::open_in_memory(&key).unwrap();

    // 1. Fresh legacy import with a day-plan override, gym, workout, set, and preferences.
    let mut ios_val: serde_json::Value = serde_json::from_str(&build_ios_training_json()).unwrap();
    ios_val["dayPlanOverride"] = json!({
        "date": "2026-06-15",
        "kind": "cardio"
    });
    let initial_input = MigrationInput {
        exports: vec![PhoneTrainingExport {
            platform: "ios".to_string(),
            device_id: "ios-test-phone-1".to_string(),
            training_log_json: serde_json::to_string(&ios_val).unwrap(),
            imported_reviews_json: None,
            review_namespace: None,
        }],
        explicit_links: Vec::new(),
    };

    let rep1 = migrate_vault_and_hearthfit_snapshots(&mut db, &initial_input).unwrap();
    assert_eq!(rep1.day_plan_overrides.inserted, 1);
    assert_eq!(current_vault_revision(&db).unwrap(), 1);

    let pull1 = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull1.current_revision, 1);
    assert_eq!(pull1.day_plan_overrides.len(), 1);
    assert_eq!(pull1.day_plan_overrides[0].revision, 1);
    assert!(pull1.workouts.iter().all(|w| w.revision == 1));
    assert!(pull1.sets.iter().all(|s| s.revision == 1));

    // Idempotent re-run must not advance vault_revision_state.
    let rep_noop = migrate_vault_and_hearthfit_snapshots(&mut db, &initial_input).unwrap();
    assert_eq!(rep_noop.total_inserted(), 0);
    assert_eq!(rep_noop.total_updated(), 0);
    assert_eq!(current_vault_revision(&db).unwrap(), 1);

    // 2. Delete:
    //    - existing override 2026-06-15 (sets is_deleted = 1 + tombstone),
    //    - never-inserted override 2026-06-16 (tombstone-only without table row),
    //    - completed workout (cascades child sets + review tombstones),
    //    - preference setting:defaultSplit.
    let del_resp = push_training_batch(
        &mut db,
        "ios-test-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "del-before-reimport".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "m-del-dpo-15".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::DeleteDayPlanOverride {
                        date: "2026-06-15".to_string(),
                    },
                },
                TrainingSyncMutation {
                    mutation_id: "m-del-dpo-16".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::DeleteDayPlanOverride {
                        date: "2026-06-16".to_string(),
                    },
                },
                TrainingSyncMutation {
                    mutation_id: "m-del-workout".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::DeleteWorkout {
                        id: WORKOUT_IOS_COMPLETED_ID.to_string(),
                    },
                },
                TrainingSyncMutation {
                    mutation_id: "m-del-pref".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::DeletePreference {
                        scope: "setting".to_string(),
                        pref_key: "defaultSplit".to_string(),
                    },
                },
            ],
        },
    )
    .unwrap();
    assert_eq!(del_resp.vault_revision, 2);

    // Also simulate a row with is_deleted = 1 and NO training_tombstones row (2026-06-18).
    db.conn()
        .execute(
            "INSERT INTO training_day_plan_overrides (
                date, kind, source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES ('2026-06-18', 'rest', 'ios', 'ios-test-phone-1', 2, 1, '2026-06-18T00:00:00Z')",
            [],
        )
        .unwrap();

    // 3. Re-run legacy import containing ALL deleted overrides/entities (no new rows):
    //    must resurrect ZERO rows and must NOT advance vault_revision_state.
    let mut export_16 = serde_json::from_str::<serde_json::Value>(&build_ios_training_json()).unwrap();
    export_16["dayPlanOverride"] = json!({ "date": "2026-06-16", "kind": "rest" });
    let mut export_18 = serde_json::from_str::<serde_json::Value>(&build_ios_training_json()).unwrap();
    export_18["dayPlanOverride"] = json!({ "date": "2026-06-18", "kind": "cardio" });

    let reimport_deleted_only = MigrationInput {
        exports: vec![
            PhoneTrainingExport {
                platform: "ios".to_string(),
                device_id: "ios-test-phone-1".to_string(),
                training_log_json: serde_json::to_string(&ios_val).unwrap(),
                imported_reviews_json: None,
                review_namespace: None,
            },
            PhoneTrainingExport {
                platform: "ios".to_string(),
                device_id: "ios-test-phone-1".to_string(),
                training_log_json: serde_json::to_string(&export_16).unwrap(),
                imported_reviews_json: None,
                review_namespace: None,
            },
            PhoneTrainingExport {
                platform: "ios".to_string(),
                device_id: "ios-test-phone-1".to_string(),
                training_log_json: serde_json::to_string(&export_18).unwrap(),
                imported_reviews_json: None,
                review_namespace: None,
            },
        ],
        explicit_links: Vec::new(),
    };
    let rep2 = migrate_vault_and_hearthfit_snapshots(&mut db, &reimport_deleted_only).unwrap();
    assert_eq!(rep2.total_inserted(), 0);
    assert_eq!(rep2.total_updated(), 0);
    assert_eq!(rep2.day_plan_overrides.inserted, 0);
    assert_eq!(rep2.day_plan_overrides.updated, 0);
    assert_eq!(rep2.day_plan_overrides.unchanged, 3);
    assert_eq!(rep2.workouts.inserted, 0);
    assert_eq!(rep2.workouts.updated, 0);
    assert_eq!(rep2.sets.inserted, 0);
    assert_eq!(rep2.sets.updated, 0);
    assert_eq!(current_vault_revision(&db).unwrap(), 2);

    // 4. Re-run legacy import adding ONE brand-new override (2026-06-19 = rest) alongside
    //    the deleted 2026-06-15 -> only 2026-06-19 is inserted at monotonic global rev 3.
    let mut export_19 = serde_json::from_str::<serde_json::Value>(&build_ios_training_json()).unwrap();
    export_19["dayPlanOverride"] = json!({ "date": "2026-06-19", "kind": "rest" });
    let reimport_with_new = MigrationInput {
        exports: vec![
            PhoneTrainingExport {
                platform: "ios".to_string(),
                device_id: "ios-test-phone-1".to_string(),
                training_log_json: serde_json::to_string(&ios_val).unwrap(),
                imported_reviews_json: None,
                review_namespace: None,
            },
            PhoneTrainingExport {
                platform: "ios".to_string(),
                device_id: "ios-test-phone-1".to_string(),
                training_log_json: serde_json::to_string(&export_19).unwrap(),
                imported_reviews_json: None,
                review_namespace: None,
            },
        ],
        explicit_links: Vec::new(),
    };
    let rep3 = migrate_vault_and_hearthfit_snapshots(&mut db, &reimport_with_new).unwrap();
    assert_eq!(rep3.day_plan_overrides.inserted, 1);
    assert_eq!(rep3.day_plan_overrides.updated, 0);
    assert_eq!(rep3.day_plan_overrides.unchanged, 1);
    assert_eq!(current_vault_revision(&db).unwrap(), 3);

    // Incremental pull since rev 2 observes ONLY the new 2026-06-19 override at rev 3.
    let inc_pull = pull_training_delta(&db, 2).unwrap();
    assert_eq!(inc_pull.current_revision, 3);
    assert_eq!(inc_pull.day_plan_overrides.len(), 1);
    assert_eq!(inc_pull.day_plan_overrides[0].date, "2026-06-19");
    assert_eq!(inc_pull.day_plan_overrides[0].kind, "rest");
    assert_eq!(inc_pull.day_plan_overrides[0].revision, 3);

    // Full pull since rev 0 confirms deleted overrides, workout, sets, and preference stayed deleted.
    let full_pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(full_pull.day_plan_overrides.len(), 1);
    assert_eq!(full_pull.day_plan_overrides[0].date, "2026-06-19");
    assert!(!full_pull
        .workouts
        .iter()
        .any(|w| w.id == WORKOUT_IOS_COMPLETED_ID));
    assert!(!full_pull
        .sets
        .iter()
        .any(|s| s.workout_id == WORKOUT_IOS_COMPLETED_ID));
    assert!(!full_pull
        .preferences
        .iter()
        .any(|p| p.scope == "setting" && p.pref_key == "defaultSplit"));
    assert!(full_pull
        .tombstones
        .iter()
        .any(|t| t.entity_type == "day_plan_override" && t.entity_id == "2026-06-15"));
    assert!(full_pull
        .tombstones
        .iter()
        .any(|t| t.entity_type == "day_plan_override" && t.entity_id == "2026-06-16"));

    // Verify 2026-06-15 and 2026-06-18 remained is_deleted = 1 in SQLite.
    for date in ["2026-06-15", "2026-06-18"] {
        let is_deleted: i64 = db
            .conn()
            .query_row(
                "SELECT is_deleted FROM training_day_plan_overrides WHERE date = ?1",
                [date],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(is_deleted, 1, "date {date} must stay soft-deleted");
    }
}

#[test]
fn legacy_import_after_sync_assigns_monotonic_global_revisions_and_detects_conflicts() {
    let key = MasterKey::from_bytes([0x69; 32]);
    let mut db = Database::open_in_memory(&key).unwrap();

    // 1. Advance vault_revision_state to rev 2 via live sync pushes.
    let p1 = push_training_batch(
        &mut db,
        "ios-live-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "sync-pre-import-1".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-pre-1".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-07-01".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(p1.vault_revision, 1);

    let p2 = push_training_batch(
        &mut db,
        "android-live-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "sync-pre-import-2".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-pre-2".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-07-01".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(p2.vault_revision, 2);

    // 2. Run legacy import introducing a new override (2026-07-02 = cardio), workouts, sets,
    //    gyms, routines, preferences, AND updating 2026-07-01 -> cardio.
    let mut snap_a: serde_json::Value = serde_json::from_str(&build_ios_training_json()).unwrap();
    snap_a["dayPlanOverride"] = json!({ "date": "2026-07-02", "kind": "cardio" });
    let mut snap_b: serde_json::Value = serde_json::from_str(&build_ios_training_json()).unwrap();
    snap_b["dayPlanOverride"] = json!({ "date": "2026-07-01", "kind": "cardio" });

    let import_rep = migrate_vault_and_hearthfit_snapshots(
        &mut db,
        &MigrationInput {
            exports: vec![
                PhoneTrainingExport {
                    platform: "ios".to_string(),
                    device_id: "ios-legacy".to_string(),
                    training_log_json: serde_json::to_string(&snap_a).unwrap(),
                    imported_reviews_json: None,
                    review_namespace: None,
                },
                PhoneTrainingExport {
                    platform: "android".to_string(),
                    device_id: "android-legacy".to_string(),
                    training_log_json: serde_json::to_string(&snap_b).unwrap(),
                    imported_reviews_json: None,
                    review_namespace: None,
                },
            ],
            explicit_links: Vec::new(),
        },
    )
    .unwrap();
    assert_eq!(import_rep.day_plan_overrides.inserted, 1);
    assert_eq!(import_rep.day_plan_overrides.updated, 1);
    assert_eq!(current_vault_revision(&db).unwrap(), 3);

    // 3. Incremental pull since rev 2 MUST observe ALL newly imported and updated rows at rev 3.
    let delta = pull_training_delta(&db, 2).unwrap();
    assert_eq!(delta.current_revision, 3);
    assert_eq!(delta.day_plan_overrides.len(), 2);
    assert!(delta.day_plan_overrides.iter().all(|o| o.revision == 3));
    assert!(!delta.workouts.is_empty());
    assert!(delta.workouts.iter().all(|w| w.revision == 3));
    assert!(!delta.sets.is_empty());
    assert!(delta.sets.iter().all(|s| s.revision == 3));
    assert!(!delta.gyms.is_empty());
    assert!(delta.gyms.iter().all(|g| g.revision == 3));

    // 4. Stale client (base_revision = 2, unaware of rev 3 import) pushing a conflicting edit
    //    on EITHER the newly imported 2026-07-02 OR the migration-updated 2026-07-01 MUST
    //    trigger ConcurrentFieldEdit conflict instead of silently overwriting.
    let stale_push = push_training_batch(
        &mut db,
        "android-live-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "stale-after-import".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "m-stale-02".to_string(),
                    base_revision: 2,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                        date: "2026-07-02".to_string(),
                        day_plan_kind: "rest".to_string(),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "m-stale-01".to_string(),
                    base_revision: 2,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                        date: "2026-07-01".to_string(),
                        day_plan_kind: "rest".to_string(),
                    }),
                },
            ],
        },
    )
    .unwrap();
    assert_eq!(stale_push.conflicts.len(), 2);
    assert!(stale_push
        .outcomes
        .iter()
        .all(|o| o.status == MutationOutcomeStatus::Conflicted));
    assert!(stale_push
        .conflicts
        .iter()
        .all(|c| c.conflict_kind == ConflictKind::ConcurrentFieldEdit));

    // Resolve one conflict and confirm synced client at current_revision can subsequently update cleanly.
    let res = resolve_conflict(
        &mut db,
        &stale_push.conflicts[0].conflict_id,
        "ios-live-1",
        "ios",
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::KeepAccepted,
            custom_value: None,
        },
    )
    .unwrap();
    let rev_after_res = res.vault_revision;
    let fresh_push = push_training_batch(
        &mut db,
        "ios-live-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "fresh-after-import".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-fresh-02".to_string(),
                base_revision: rev_after_res,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-07-02".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(
        fresh_push.outcomes[0].status,
        MutationOutcomeStatus::Applied
    );
    assert!(fresh_push.conflicts.is_empty());
}

#[test]
fn v7_to_v8_health_read_set_migration_rebuilds_tombstones_and_rollback_preserves_exact_state() {
    let tmp = tempfile::tempdir().unwrap();
    let live_dir = tmp.path().join("live_v7");
    let backup_dir = tmp.path().join("backup_v7");
    fs::create_dir_all(&live_dir).unwrap();

    let db_path = live_dir.join("pulsebridge.db");
    let key = MasterKey::from_bytes([0x78; 32]);
    let now = "2026-12-30T10:00:00Z";

    // 1. Seed a genuine Schema v7 database with pre-existing sleep/HRV/RHR tombstones and raw rows.
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 7).unwrap();
        assert_eq!(db.schema_version().unwrap(), 7);
        db.conn()
            .execute(
                "INSERT INTO health_sample_tombstones (ecosystem, entity_type, origin_record_id, revision, deleted_at)
                 VALUES
                    ('ios', 'sleep', 'hk-v7-sleep-del', 3, ?1),
                    ('android', 'hrv', 'hc-v7-hrv-del', 2, ?1),
                    ('ios', 'rhr', 'hk-v7-rhr-del', 4, ?1)",
                [now],
            )
            .unwrap();
        db.conn()
            .execute(
                "INSERT INTO raw_sleep_sessions (
                    id, ecosystem, origin_record_id, device_id, device_kind, originating_app,
                    start_ms, end_ms, asleep_duration_ms, in_bed_duration_ms, stages_json,
                    source_revision, is_deleted, updated_at
                 ) VALUES (
                    'sl_v7_1', 'ios', 'hk-v7-sl-1', 'watch_ios', 'watch_or_wearable', 'Health',
                    1798588800000, 1798614000000, 24000000, 25200000, '[]', 2, 0, ?1
                 )",
                [now],
            )
            .unwrap();
        db.conn()
            .execute(
                "INSERT INTO raw_hr_samples (
                    id, ecosystem, origin_record_id, workout_origin_id, device_id,
                    sample_time, bpm, is_deleted, ingested_at
                 ) VALUES ('hr_v7_1', 'ios', 'hk-v7-hr-1', NULL, 'watch_ios', '2026-12-30T08:00:00Z', 65.0, 0, ?1)",
                [now],
            )
            .unwrap();
        // Schema v7 must reject v8 tombstone entity types before migration.
        assert!(db
            .conn()
            .execute(
                "INSERT INTO health_sample_tombstones (ecosystem, entity_type, origin_record_id, revision, deleted_at)
                 VALUES ('ios', 'vital', 'oxygen_saturation:hk-v7-spo2', 1, ?1)",
                [now],
            )
            .is_err());
    }

    let pre_v7_state = {
        let db = Database::open_file_up_to_version(&db_path, &key, 0).unwrap();
        assert_eq!(db.schema_version().unwrap(), 7);
        capture_vault_state_snapshot(&db).unwrap()
    };
    assert!(!pre_v7_state.tables.contains_key("raw_vital_samples"));
    assert!(!pre_v7_state.tables.contains_key("raw_body_samples"));

    // 2. Capture encrypted pre-migration backup of schema v7.
    let manifest = create_encrypted_migration_backup(&db_path, &key, &backup_dir, &[]).unwrap();
    assert_eq!(manifest.pre_migration_state, pre_v7_state);

    // 3. Upgrade v7 -> v8 and verify preservation + expanded schema capabilities.
    {
        let db = Database::open_file_up_to_version(&db_path, &key, 8).unwrap();
        assert_eq!(db.schema_version().unwrap(), 8);
        const { assert!(LATEST_SCHEMA_VERSION >= 8) };

        let preserved_tombstones: i64 = db
            .conn()
            .query_row("SELECT COUNT(*) FROM health_sample_tombstones", [], |r| r.get(0))
            .unwrap();
        assert_eq!(preserved_tombstones, 3);

        // Expanded tombstone CHECK accepts all new families and still rejects unknown/deferred ones.
        for family in ["heart_rate", "vital", "body", "activity"] {
            db.conn()
                .execute(
                    "INSERT INTO health_sample_tombstones (ecosystem, entity_type, origin_record_id, revision, deleted_at)
                     VALUES ('android', ?1, ?2, 1, ?3)",
                    rusqlite::params![family, format!("hc-v8-{family}-del"), now],
                )
                .unwrap();
        }
        assert!(db
            .conn()
            .execute(
                "INSERT INTO health_sample_tombstones (ecosystem, entity_type, origin_record_id, revision, deleted_at)
                 VALUES ('android', 'nutrition', 'hc-v8-nutr-del', 1, ?1)",
                [now],
            )
            .is_err());

        // New raw_vital_samples & raw_body_samples tables and extended columns work cleanly.
        db.conn()
            .execute(
                "INSERT INTO raw_vital_samples (
                    id, ecosystem, origin_record_id, device_id, metric_type, value_kind,
                    value, unit, recorded_date, recorded_at_ms, updated_at
                 ) VALUES (
                    'vit_v8_1', 'ios', 'hk-v8-skin-1', 'watch_ios', 'skin_temperature', 'delta',
                    -0.3, 'degC', '2026-12-30', 1798614000000, ?1
                 )",
                [now],
            )
            .unwrap();
        db.conn()
            .execute(
                "INSERT INTO raw_body_samples (
                    id, ecosystem, origin_record_id, device_id, metric_type, value_kind,
                    value, secondary_value, unit, recorded_date, recorded_at_ms, updated_at
                 ) VALUES (
                    'body_v8_1', 'android', 'hc-v8-bp-1', 'phone_and', 'blood_pressure', 'paired',
                    118.0, 76.0, 'mmHg', '2026-12-30', 1798614100000, ?1
                 )",
                [now],
            )
            .unwrap();
        let sleep_zone: i32 = db
            .conn()
            .query_row(
                "SELECT start_zone_offset_sec FROM raw_sleep_sessions WHERE id = 'sl_v7_1'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(sleep_zone, 0);
    }

    // 4. Verified rollback restores exact pre-migration schema v7 database.
    let rollback = restore_encrypted_migration_backup(&backup_dir, &db_path, &key, None).unwrap();
    assert_eq!(rollback.restored_schema_version, 7);
    assert_eq!(rollback.restored_state, pre_v7_state);
}
