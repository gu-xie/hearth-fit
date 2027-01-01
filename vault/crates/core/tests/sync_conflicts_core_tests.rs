use pulsebridge_core::db::{Database, MasterKey, LATEST_SCHEMA_VERSION};
use pulsebridge_core::sync_conflicts::{
    apply_triage_decision_with_revision, current_vault_revision, list_conflicts,
    pull_training_delta, push_training_batch, resolve_conflict, ConflictKind, ConflictListFilter,
    ConflictResolutionChoice, ConflictStatus, DayPlanOverrideUpsertPayload, GymUpsertPayload,
    MutationOutcomeStatus, PreferenceUpsertPayload, ResolveConflictRequest, ReviewUpsertPayload,
    RoutineUpsertPayload, SetUpsertPayload, TrainingMutationOp, TrainingSyncMutation,
    TrainingSyncPushRequest, TriageDecisionPayload, WorkoutUpsertPayload,
};
use serde_json::json;

fn open_test_db() -> Database {
    let key = MasterKey::from_bytes([0x23; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    assert_eq!(db.schema_version().unwrap(), LATEST_SCHEMA_VERSION);
    db
}

fn sample_workout_upsert(id: &str, split: &str) -> WorkoutUpsertPayload {
    WorkoutUpsertPayload {
        id: id.to_string(),
        status: Some("active".to_string()),
        gym_id: Some("gym-1".to_string()),
        split: Some(split.to_string()),
        minutes: Some(45),
        plan: Some(json!({ "split": split, "lifts": [] })),
        started_at: Some("2026-12-30T10:00:00Z".to_string()),
        finished_at: Some(None),
        prepared_set: Some(None),
        rest_started_at: Some(None),
        rest_until: Some(None),
        origin_record_id: Some(id.to_string()),
    }
}

fn sample_set_upsert(
    id: &str,
    workout_id: &str,
    completed_index: i64,
    exercise: &str,
    load: f64,
    reps: i64,
    rir: Option<i64>,
) -> SetUpsertPayload {
    SetUpsertPayload {
        id: id.to_string(),
        workout_id: workout_id.to_string(),
        completed_index: Some(completed_index),
        exercise: Some(exercise.to_string()),
        load: Some(load),
        reps: Some(reps),
        is_warmup: Some(false),
        reps_in_reserve: Some(rir),
        logged_at: Some("2026-12-30T10:05:00Z".to_string()),
    }
}

#[test]
fn offline_distinct_sets_union_cleanly_by_stable_set_id_with_zero_conflicts() {
    let mut db = open_test_db();

    // Seed shared workout at rev 1.
    let seed_resp = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "batch-seed-1".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "mut-seed-w1".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertWorkout(sample_workout_upsert("w-union-1", "Push")),
            }],
        },
    )
    .unwrap();
    assert_eq!(seed_resp.vault_revision, 1);
    assert!(seed_resp.conflicts.is_empty());

    // Both phones go offline at base_revision = 1 and log distinct sets (even same completed_index).
    let ios_resp = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "batch-ios-offline".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "mut-ios-set-1".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                    "set-ios-1",
                    "w-union-1",
                    0,
                    "benchPress",
                    185.0,
                    5,
                    Some(2),
                )),
            }],
        },
    )
    .unwrap();
    assert_eq!(ios_resp.vault_revision, 2);
    assert_eq!(ios_resp.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(ios_resp.conflicts.is_empty());

    let and_resp = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "batch-and-offline".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "mut-and-set-1".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                    "set-and-1",
                    "w-union-1",
                    0,
                    "inclineDumbbellPress",
                    70.0,
                    8,
                    Some(1),
                )),
            }],
        },
    )
    .unwrap();
    assert_eq!(and_resp.vault_revision, 3);
    assert_eq!(and_resp.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(and_resp.conflicts.is_empty());

    // Pull returns BOTH sets with 0 conflicts.
    let pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull.current_revision, 3);
    assert_eq!(pull.sets.len(), 2);
    let set_ids: Vec<&str> = pull.sets.iter().map(|s| s.id.as_str()).collect();
    assert!(set_ids.contains(&"set-ios-1"));
    assert!(set_ids.contains(&"set-and-1"));
    assert!(pull.open_conflicts.is_empty());
}

#[test]
fn concurrent_same_field_edits_across_all_entity_types_keep_first_and_retain_both_values() {
    let mut db = open_test_db();

    // Seed all 7 entity types at rev 1.
    let seed = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "batch-all-seed".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "m-seed-gym".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertGym(GymUpsertPayload {
                        id: "gym-1".to_string(),
                        name: Some("Iron Club".to_string()),
                        unit: Some("lb".to_string()),
                        equipment: Some(json!(["barbell", "bench"])),
                        bar_range: Some(json!({"minimum": 45.0, "increment": 5.0, "maximum": 315.0})),
                        dumbbell_range: Some(json!({"minimum": 5.0, "increment": 5.0, "maximum": 80.0})),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "m-seed-routine".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                        id: "routine-1".to_string(),
                        name: Some("Push Power".to_string()),
                        split: Some("Push".to_string()),
                        minutes: Some(45),
                        unit: Some("lb".to_string()),
                        lifts: Some(json!([])),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "m-seed-workout".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(sample_workout_upsert("w-1", "Push")),
                },
                TrainingSyncMutation {
                    mutation_id: "m-seed-set".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                        "s-1",
                        "w-1",
                        0,
                        "benchPress",
                        185.0,
                        5,
                        Some(2),
                    )),
                },
                TrainingSyncMutation {
                    mutation_id: "m-seed-pref".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "default_split".to_string(),
                        value: json!("Push"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "m-seed-review".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                        review_id: "rev-1".to_string(),
                        target_kind: Some("training_workout".to_string()),
                        training_workout_id: Some(Some("w-1".to_string())),
                        effort: Some(Some(7)),
                        notes: Some("Baseline review".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "m-seed-triage".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                        ios_workout_id: "rw_ios_99".to_string(),
                        android_workout_id: "rw_and_99".to_string(),
                        decision: "undo".to_string(),
                    }),
                },
            ],
        },
    )
    .unwrap();
    assert_eq!(seed.vault_revision, 1);

    // Phone A edits one field on each of the 7 entities from base_revision = 1 -> accepted at rev 2.
    let phone_a = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "batch-phone-a-edits".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "ma-gym".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertGym(GymUpsertPayload {
                        id: "gym-1".to_string(),
                        name: Some("Iron Club North".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ma-routine".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                        id: "routine-1".to_string(),
                        minutes: Some(60),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ma-workout".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                        id: "w-1".to_string(),
                        split: Some("Upper".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ma-set".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "s-1".to_string(),
                        workout_id: "w-1".to_string(),
                        load: Some(195.0),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ma-pref".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "default_split".to_string(),
                        value: json!("Pull"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ma-review".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                        review_id: "rev-1".to_string(),
                        notes: Some("Strong top set on iOS".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ma-triage".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                        ios_workout_id: "rw_ios_99".to_string(),
                        android_workout_id: "rw_and_99".to_string(),
                        decision: "pair".to_string(),
                    }),
                },
            ],
        },
    )
    .unwrap();
    assert_eq!(phone_a.vault_revision, 2);
    assert!(phone_a.conflicts.is_empty());

    // Phone B concurrently edits the exact same 7 fields from base_revision = 1 -> all 7 conflict!
    let phone_b = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "batch-phone-b-edits".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "mb-gym".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertGym(GymUpsertPayload {
                        id: "gym-1".to_string(),
                        name: Some("Iron Club South".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "mb-routine".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                        id: "routine-1".to_string(),
                        minutes: Some(30),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "mb-workout".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                        id: "w-1".to_string(),
                        split: Some("Full Body".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "mb-set".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "s-1".to_string(),
                        workout_id: "w-1".to_string(),
                        load: Some(205.0),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "mb-pref".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "default_split".to_string(),
                        value: json!("Legs"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "mb-review".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                        review_id: "rev-1".to_string(),
                        notes: Some("Fatigued finish on Android".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "mb-triage".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                        ios_workout_id: "rw_ios_99".to_string(),
                        android_workout_id: "rw_and_99".to_string(),
                        decision: "keep_separate".to_string(),
                    }),
                },
            ],
        },
    )
    .unwrap();

    assert_eq!(phone_b.vault_revision, 3);
    assert_eq!(phone_b.conflicts.len(), 1);
    assert!(phone_b
        .outcomes
        .iter()
        .all(|o| o.status == MutationOutcomeStatus::Conflicted));

    // Verify ALL 7 first-accepted values stayed live and ALL 7 conflicts retain BOTH values.
    let pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull.gyms[0].name, "Iron Club North");
    assert_eq!(pull.routines[0].minutes, 60);
    assert_eq!(pull.workouts[0].split, "Upper");
    assert_eq!(pull.sets[0].load, 195.0);
    assert_eq!(pull.preferences[0].value, json!("Pull"));
    assert_eq!(pull.reviews[0].notes, "Strong top set on iOS");
    assert_eq!(pull.triage_decisions[0].decision, "pair");
    assert_eq!(pull.open_conflicts.len(), 1);
    assert_eq!(pull.resolved_conflicts.len(), 6);
    assert!(pull.resolved_conflicts.iter().all(|c| c.status == ConflictStatus::ResolvedKeepAccepted));

    let set_conflict = pull
        .resolved_conflicts
        .iter()
        .find(|c| c.entity_type == "set")
        .unwrap();
    assert_eq!(set_conflict.conflict_kind, ConflictKind::ConcurrentFieldEdit);
    assert_eq!(set_conflict.field_name, "load");
    assert_eq!(set_conflict.base_revision, 1);
    assert_eq!(set_conflict.accepted_revision, 2);
    assert_eq!(set_conflict.accepted_value, json!(195.0));
    assert_eq!(set_conflict.accepted_by_device_id, "ios-phone-1");
    assert_eq!(set_conflict.incoming_value, json!(205.0));
    assert_eq!(set_conflict.incoming_by_device_id, "android-phone-1");
    assert_eq!(set_conflict.status, ConflictStatus::ResolvedKeepAccepted);

    let triage_conflict = pull
        .open_conflicts
        .iter()
        .find(|c| c.entity_type == "triage_decision")
        .unwrap();
    assert_eq!(triage_conflict.accepted_value, json!("pair"));
    assert_eq!(triage_conflict.incoming_value, json!("keep_separate"));
}

#[test]
fn distinct_field_concurrent_edits_merge_cleanly_and_mixed_edits_produce_partial_conflict() {
    let mut db = open_test_db();

    push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "b-init".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "m-w".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(sample_workout_upsert("w-m", "Push")),
                },
                TrainingSyncMutation {
                    mutation_id: "m-s".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                        "s-m",
                        "w-m",
                        0,
                        "benchPress",
                        185.0,
                        5,
                        Some(2),
                    )),
                },
            ],
        },
    )
    .unwrap();

    // Phone A edits load -> rev 2.
    let r2 = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "b-a-load".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-a-load".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-m".to_string(),
                    workout_id: "w-m".to_string(),
                    load: Some(195.0),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(r2.vault_revision, 2);

    // Phone B concurrently edits reps from base_revision = 1 -> merges cleanly at rev 3 with 0 conflicts!
    let r3 = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-b-reps".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-b-reps".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-m".to_string(),
                    workout_id: "w-m".to_string(),
                    reps: Some(6),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(r3.vault_revision, 3);
    assert!(r3.conflicts.is_empty());
    assert_eq!(r3.outcomes[0].status, MutationOutcomeStatus::Applied);

    // Full snapshot with changed_fields = ["reps_in_reserve"] does not falsely conflict on stale load!
    let r4 = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-b-rir".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-b-rir".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: Some(vec!["reps_in_reserve".to_string()]),
                op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                    "s-m",
                    "w-m",
                    0,
                    "benchPress",
                    185.0, // stale load ignored because changed_fields only lists reps_in_reserve
                    5,
                    Some(1),
                )),
            }],
        },
    )
    .unwrap();
    assert_eq!(r4.vault_revision, 4);
    assert!(r4.conflicts.is_empty());

    // Mixed concurrent mutation: Phone A edits load -> 200.0 (rev 5); Phone B from base 4 edits BOTH load (210.0) & is_warmup (true).
    push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "b-a-load-2".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-a-load-2".to_string(),
                base_revision: 4,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-m".to_string(),
                    workout_id: "w-m".to_string(),
                    load: Some(200.0),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();

    let mixed = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-b-mixed".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-b-mixed".to_string(),
                base_revision: 4,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-m".to_string(),
                    workout_id: "w-m".to_string(),
                    load: Some(210.0),
                    is_warmup: Some(true),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(mixed.outcomes[0].status, MutationOutcomeStatus::PartialConflict);
    assert_eq!(mixed.outcomes[0].applied_fields, vec!["is_warmup".to_string()]);
    assert!(mixed.conflicts.is_empty());
    let delta = pull_training_delta(&db, 0).unwrap();
    assert!(delta.open_conflicts.is_empty());
    assert_eq!(delta.resolved_conflicts[0].field_name, "load");

    let pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull.sets[0].load, 200.0);
    assert_eq!(pull.sets[0].reps, 6);
    assert_eq!(pull.sets[0].reps_in_reserve, Some(1));
    assert!(pull.sets[0].is_warmup);
}

#[test]
fn deletion_tombstone_protects_against_stale_noops_edits_and_new_offline_sets() {
    let mut db = open_test_db();

    // Rev 1: create workout w-del + set s-del-1.
    push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "b-del-seed".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "m-del-w".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(sample_workout_upsert("w-del", "Legs")),
                },
                TrainingSyncMutation {
                    mutation_id: "m-del-s".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                        "s-del-1",
                        "w-del",
                        0,
                        "backSquat",
                        225.0,
                        5,
                        Some(2),
                    )),
                },
            ],
        },
    )
    .unwrap();

    // Rev 2: Phone A deletes workout w-del (cascades tombstone to s-del-1).
    let del_resp = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "b-del-exec".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-del-exec".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::DeleteWorkout {
                    id: "w-del".to_string(),
                },
            }],
        },
    )
    .unwrap();
    assert_eq!(del_resp.vault_revision, 2);
    assert_eq!(del_resp.outcomes[0].status, MutationOutcomeStatus::Deleted);

    // 1. Stale no-op update matching pre-delete snapshot -> rejected silently with 0 conflicts.
    let noop_resp = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-stale-noop".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-stale-noop".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-del-1".to_string(),
                    workout_id: "w-del".to_string(),
                    load: Some(225.0), // identical to pre-delete snapshot
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(noop_resp.vault_revision, 2); // No revision bump for rejected no-op!
    assert_eq!(
        noop_resp.outcomes[0].status,
        MutationOutcomeStatus::RejectedTombstoneNoOp
    );
    assert!(noop_resp.conflicts.is_empty());

    // 2. Stale user edit on deleted set (load changed to 245.0) -> NOT resurrected, surfaced as conflict!
    let edit_resp = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-stale-edit".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-stale-edit".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-del-1".to_string(),
                    workout_id: "w-del".to_string(),
                    load: Some(245.0),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(edit_resp.outcomes[0].status, MutationOutcomeStatus::Conflicted);
    assert_eq!(edit_resp.conflicts.len(), 1);
    assert_eq!(
        edit_resp.conflicts[0].conflict_kind,
        ConflictKind::StaleUpdateOnDeletedEntity
    );
    assert_eq!(edit_resp.conflicts[0].accepted_value["deleted"], json!(true));
    assert_eq!(
        edit_resp.conflicts[0].accepted_value["pre_delete_snapshot"]["load"],
        json!(225.0)
    );
    assert_eq!(edit_resp.conflicts[0].incoming_value["load"], json!(245.0));

    // 3. Brand-new offline set added to deleted workout -> NOT inserted, surfaced as conflict!
    let new_set_resp = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-stale-new-set".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-stale-new-set".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                    "s-del-offline-2",
                    "w-del",
                    1,
                    "romanianDeadlift",
                    185.0,
                    8,
                    Some(2),
                )),
            }],
        },
    )
    .unwrap();
    assert_eq!(
        new_set_resp.outcomes[0].status,
        MutationOutcomeStatus::Conflicted
    );
    assert_eq!(new_set_resp.conflicts.len(), 1);
    assert_eq!(
        new_set_resp.conflicts[0].conflict_kind,
        ConflictKind::StaleUpdateOnDeletedEntity
    );
    assert_eq!(
        new_set_resp.conflicts[0].accepted_value["parent_entity_id"],
        json!("w-del")
    );
    assert_eq!(
        new_set_resp.conflicts[0].incoming_value["id"],
        json!("s-del-offline-2")
    );

    // Live tables STILL have 0 workouts and 0 sets (never resurrected!).
    let pull = pull_training_delta(&db, 0).unwrap();
    assert!(pull.workouts.is_empty());
    assert!(pull.sets.is_empty());
    assert_eq!(pull.tombstones.len(), 2); // w-del + s-del-1
    assert_eq!(pull.open_conflicts.len(), 2);

    // Explicitly resolving the offline-set conflict with ApplyIncoming resurrects parent workout + offline set.
    let res = resolve_conflict(
        &mut db,
        &new_set_resp.conflicts[0].conflict_id,
        "android-phone-1",
        "android",
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::ApplyIncoming,
            custom_value: None,
        },
    )
    .unwrap();
    assert_eq!(res.conflict.status, ConflictStatus::ResolvedApplyIncoming);
    let after_res = pull_training_delta(&db, 0).unwrap();
    assert_eq!(after_res.workouts.len(), 1);
    assert_eq!(after_res.sets.len(), 1);
    assert_eq!(after_res.sets[0].id, "s-del-offline-2");
}

#[test]
fn batch_idempotency_conflict_resolution_and_triage_revisioning_work_end_to_end() {
    let mut db = open_test_db();

    let req = TrainingSyncPushRequest {
        batch_id: "idemp-batch-1".to_string(),
        client_sent_at: None,
        mutations: vec![
            TrainingSyncMutation {
                mutation_id: "m-w".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertWorkout(sample_workout_upsert("w-r", "Pull")),
            },
            TrainingSyncMutation {
                mutation_id: "m-s".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(sample_set_upsert(
                    "s-r",
                    "w-r",
                    0,
                    "barbellRow",
                    155.0,
                    8,
                    Some(2),
                )),
            },
        ],
    };

    let first = push_training_batch(&mut db, "ios-phone-1", "ios", &req).unwrap();
    assert!(!first.idempotent_replay);
    assert_eq!(first.vault_revision, 1);

    // Replaying exact same batch_id returns cached response without advancing revision.
    let replay = push_training_batch(&mut db, "ios-phone-1", "ios", &req).unwrap();
    assert!(replay.idempotent_replay);
    assert_eq!(replay.vault_revision, 1);
    assert_eq!(current_vault_revision(&db).unwrap(), 1);

    // Create a conflict on s-r.load and resolve with Custom = 170.0.
    push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "b-e1".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-e1".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-r".to_string(),
                    workout_id: "w-r".to_string(),
                    load: Some(165.0),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();

    let conf_resp = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "b-e2".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-e2".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "s-r".to_string(),
                    workout_id: "w-r".to_string(),
                    load: Some(175.0),
                    ..Default::default()
                }),
            }],
        },
    )
    .unwrap();
    assert!(conf_resp.conflicts.is_empty());
    let cid = conf_resp.outcomes[0].conflict_ids[0].clone();
    // Recreate a legacy open row to exercise the manual resolution API.
    db.conn().execute(
        "UPDATE sync_conflicts SET status='open', resolved_value_json=NULL,
         resolved_revision=NULL, resolved_by_device_id=NULL, resolved_at=NULL WHERE conflict_id=?1",
        [&cid],
    ).unwrap();

    let resolved = resolve_conflict(
        &mut db,
        &cid,
        "vault_owner",
        "vault",
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::Custom,
            custom_value: Some(json!(170.0)),
        },
    )
    .unwrap();
    assert_eq!(resolved.conflict.status, ConflictStatus::ResolvedCustom);
    assert_eq!(resolved.conflict.resolved_value, Some(json!(170.0)));

    // Second resolve attempt on already-resolved conflict must fail.
    let err = resolve_conflict(
        &mut db,
        &cid,
        "vault_owner",
        "vault",
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::KeepAccepted,
            custom_value: None,
        },
    )
    .unwrap_err();
    assert!(err.to_string().contains("conflict_already_resolved"));

    let open_list = list_conflicts(
        &db,
        &ConflictListFilter {
            status: Some("open".to_string()),
            ..Default::default()
        },
    )
    .unwrap();
    assert_eq!(open_list.open_count, 0);
    assert!(open_list.conflicts.is_empty());

    // Standalone apply_triage_decision_with_revision detects concurrent triage edits.
    let rev_before = current_vault_revision(&db).unwrap();
    let t1 = apply_triage_decision_with_revision(
        &mut db,
        "ios_w1",
        "and_w1",
        "pair",
        Some(rev_before),
        Some("tm-1"),
        "ios-phone-1",
    )
    .unwrap();
    assert!(t1.applied);
    assert!(t1.conflict.is_none());

    let t2 = apply_triage_decision_with_revision(
        &mut db,
        "ios_w1",
        "and_w1",
        "keep_separate",
        Some(rev_before),
        Some("tm-2"),
        "android-phone-1",
    )
    .unwrap();
    assert!(!t2.applied);
    assert_eq!(t2.accepted_decision, "pair");
    let tc = t2.conflict.unwrap();
    assert_eq!(tc.accepted_value, json!("pair"));
    assert_eq!(tc.incoming_value, json!("keep_separate"));
}

#[test]
fn day_plan_override_two_device_lifecycle_cross_day_and_validation() {
    let mut db = open_test_db();

    // 1. Device A (iOS) sets Cardio override for 2026-06-15 -> rev 1.
    let push_a1 = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "dpo-batch-a1".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-m-a1".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-15".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(push_a1.vault_revision, 1);
    assert_eq!(push_a1.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(push_a1.conflicts.is_empty());

    // Device B (Android) pulls since_revision = 0 and receives Cardio for 2026-06-15.
    let pull_b1 = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull_b1.current_revision, 1);
    assert_eq!(pull_b1.day_plan_overrides.len(), 1);
    assert_eq!(pull_b1.day_plan_overrides[0].date, "2026-06-15");
    assert_eq!(pull_b1.day_plan_overrides[0].kind, "cardio");
    assert_eq!(pull_b1.day_plan_overrides[0].source_device_id, "ios-phone-1");
    assert_eq!(pull_b1.day_plan_overrides[0].revision, 1);
    assert!(pull_b1.tombstones.is_empty());

    // 2. Device B switches 2026-06-15 to Rest at base_revision = 1 -> rev 2.
    let push_b2 = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "dpo-batch-b2".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-m-b2".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-15".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(push_b2.vault_revision, 2);
    assert_eq!(push_b2.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(push_b2.conflicts.is_empty());

    // Device A pulls delta since_revision = 1 and receives Rest.
    let pull_a2 = pull_training_delta(&db, 1).unwrap();
    assert_eq!(pull_a2.current_revision, 2);
    assert_eq!(pull_a2.day_plan_overrides.len(), 1);
    assert_eq!(pull_a2.day_plan_overrides[0].kind, "rest");
    assert_eq!(
        pull_a2.day_plan_overrides[0].source_device_id,
        "android-phone-1"
    );

    // 3. Device A clears (switches back to strength) via DeleteDayPlanOverride -> rev 3 tombstone.
    let push_a3 = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "dpo-batch-a3".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-m-a3".to_string(),
                base_revision: 2,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::DeleteDayPlanOverride {
                    date: "2026-06-15".to_string(),
                },
            }],
        },
    )
    .unwrap();
    assert_eq!(push_a3.vault_revision, 3);
    assert_eq!(push_a3.outcomes[0].status, MutationOutcomeStatus::Deleted);

    // Device B pulls since_revision = 2: active day_plan_overrides is empty and tombstone is emitted.
    let pull_b3 = pull_training_delta(&db, 2).unwrap();
    assert_eq!(pull_b3.current_revision, 3);
    assert!(pull_b3.day_plan_overrides.is_empty());
    assert_eq!(pull_b3.tombstones.len(), 1);
    assert_eq!(pull_b3.tombstones[0].entity_type, "day_plan_override");
    assert_eq!(pull_b3.tombstones[0].entity_id, "2026-06-15");
    assert_eq!(pull_b3.tombstones[0].deleted_revision, 3);
    assert_eq!(
        pull_b3.tombstones[0].pre_delete_snapshot,
        json!({ "date": "2026-06-15", "kind": "rest" })
    );

    // Full pull since_revision = 0 also omits deleted row and exposes tombstone.
    let full_pull_at_3 = pull_training_delta(&db, 0).unwrap();
    assert!(full_pull_at_3.day_plan_overrides.is_empty());
    assert_eq!(full_pull_at_3.tombstones.len(), 1);

    // 4. Device B observes clear (base_revision = 3) and re-sets Cardio on 2026-06-15 -> rev 4.
    let push_b4 = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "dpo-batch-b4".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-m-b4".to_string(),
                base_revision: 3,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-15".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(push_b4.vault_revision, 4);
    assert_eq!(push_b4.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(push_b4.conflicts.is_empty());

    // 5. Cross-day independence: Device A sets Rest for next day 2026-06-16 even from stale base_revision = 3.
    let push_a5 = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "dpo-batch-a5".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-m-a5".to_string(),
                base_revision: 3,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-16".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(push_a5.vault_revision, 5);
    assert_eq!(push_a5.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(push_a5.conflicts.is_empty());

    let full_pull_at_5 = pull_training_delta(&db, 0).unwrap();
    assert_eq!(full_pull_at_5.day_plan_overrides.len(), 2);
    assert_eq!(full_pull_at_5.day_plan_overrides[0].date, "2026-06-15");
    assert_eq!(full_pull_at_5.day_plan_overrides[0].kind, "cardio");
    assert_eq!(full_pull_at_5.day_plan_overrides[1].date, "2026-06-16");
    assert_eq!(full_pull_at_5.day_plan_overrides[1].kind, "rest");
    assert!(full_pull_at_5.tombstones.is_empty());

    // 6. Strict validation rejects invalid Gregorian dates and unsupported kinds.
    for bad_date in ["2026-02-29", "2026-6-15", "1969-12-31", "not-a-date", "2026-04-31"] {
        assert!(
            push_training_batch(
                &mut db,
                "ios-phone-1",
                "ios",
                &TrainingSyncPushRequest {
                    batch_id: format!("bad-date-{bad_date}"),
                    client_sent_at: None,
                    mutations: vec![TrainingSyncMutation {
                        mutation_id: format!("m-bad-date-{bad_date}"),
                        base_revision: 5,
                        has_user_edit: true,
                        changed_fields: None,
                        op: TrainingMutationOp::UpsertDayPlanOverride(
                            DayPlanOverrideUpsertPayload {
                                date: bad_date.to_string(),
                                day_plan_kind: "cardio".to_string(),
                            },
                        ),
                    }],
                },
            )
            .is_err(),
            "date '{bad_date}' must be rejected"
        );
    }
    for bad_kind in ["strength", "Cardio", ""] {
        assert!(
            push_training_batch(
                &mut db,
                "ios-phone-1",
                "ios",
                &TrainingSyncPushRequest {
                    batch_id: format!("bad-kind-{bad_kind}"),
                    client_sent_at: None,
                    mutations: vec![TrainingSyncMutation {
                        mutation_id: format!("m-bad-kind-{bad_kind}"),
                        base_revision: 5,
                        has_user_edit: true,
                        changed_fields: None,
                        op: TrainingMutationOp::UpsertDayPlanOverride(
                            DayPlanOverrideUpsertPayload {
                                date: "2026-06-17".to_string(),
                                day_plan_kind: bad_kind.to_string(),
                            },
                        ),
                    }],
                },
            )
            .is_err(),
            "kind '{bad_kind}' must be rejected"
        );
    }
}

#[test]
fn day_plan_override_concurrent_edit_and_stale_tombstone_conflicts() {
    let mut db = open_test_db();

    // Seed 2026-06-20 = cardio at rev 1.
    let seed = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "dpo-conf-seed".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-conf-m0".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-20".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(seed.vault_revision, 1);

    // Concurrent offline edit: iOS sets 2026-06-20 = rest at rev 2, then Android (stale base_revision = 1)
    // tries to set 2026-06-20 = cardio -> ConcurrentFieldEdit conflict on field "kind".
    let ios_edit = pulsebridge_core::sync_conflicts::push_training_batch_with_edits(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "dpo-conf-ios".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-conf-m1".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-20".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
        &std::collections::BTreeMap::from([(
            "dpo-conf-m1".into(),
            std::collections::BTreeMap::from([("*".into(), "2026-06-20T12:01:00Z".into())]),
        )]),
        None,
    )
    .unwrap();
    assert_eq!(ios_edit.vault_revision, 2);

    let and_edit = pulsebridge_core::sync_conflicts::push_training_batch_with_edits(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "dpo-conf-and".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-conf-m2".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-20".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            }],
        },
        &std::collections::BTreeMap::from([(
            "dpo-conf-m2".into(),
            std::collections::BTreeMap::from([("*".into(), "2026-06-20T12:02:00Z".into())]),
        )]),
        None,
    )
    .unwrap();
    assert_eq!(and_edit.outcomes[0].status, MutationOutcomeStatus::Applied);
    assert!(and_edit.conflicts.is_empty());
    let after_res = pull_training_delta(&db, 0).unwrap();
    let conf = &after_res.resolved_conflicts[0];
    assert_eq!(conf.status, ConflictStatus::ResolvedApplyIncoming);
    assert_eq!(conf.entity_type, "day_plan_override");
    assert_eq!(conf.entity_id, "2026-06-20");
    assert_eq!(conf.field_name, "kind");
    assert_eq!(conf.conflict_kind, ConflictKind::ConcurrentFieldEdit);
    assert_eq!(conf.accepted_value, json!("rest"));
    assert_eq!(conf.incoming_value, json!("cardio"));

    assert_eq!(after_res.day_plan_overrides[0].kind, "cardio");
    assert!(after_res.open_conflicts.is_empty());

    // Now iOS deletes (clears) 2026-06-20 -> tombstone at rev_del.
    let rev_before_del = after_res.current_revision;
    let del_resp = push_training_batch(
        &mut db,
        "ios-phone-1",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "dpo-conf-del".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-conf-m3".to_string(),
                base_revision: rev_before_del,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::DeleteDayPlanOverride {
                    date: "2026-06-20".to_string(),
                },
            }],
        },
    )
    .unwrap();
    assert_eq!(del_resp.outcomes[0].status, MutationOutcomeStatus::Deleted);

    // Stale offline Android sync carrying unchanged value ("cardio") is RejectedTombstoneNoOp (never resurrects!).
    let stale_noop = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "dpo-stale-noop".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-conf-m4".to_string(),
                base_revision: rev_before_del,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-20".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(
        stale_noop.outcomes[0].status,
        MutationOutcomeStatus::RejectedTombstoneNoOp
    );
    assert!(stale_noop.conflicts.is_empty());

    // Stale offline Android user edit changing to "rest" records StaleUpdateOnDeletedEntity conflict (never silently resurrects!).
    let stale_edit = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "dpo-stale-edit".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "dpo-conf-m5".to_string(),
                base_revision: rev_before_del,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-20".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(
        stale_edit.outcomes[0].status,
        MutationOutcomeStatus::Conflicted
    );
    assert_eq!(stale_edit.conflicts.len(), 1);
    let tomb_conf = &stale_edit.conflicts[0];
    assert_eq!(tomb_conf.conflict_kind, ConflictKind::StaleUpdateOnDeletedEntity);
    assert!(pull_training_delta(&db, 0).unwrap().day_plan_overrides.is_empty());

    // Explicit resolution ApplyIncoming resurrects 2026-06-20 with "rest" and clears tombstone.
    let res2 = resolve_conflict(
        &mut db,
        &tomb_conf.conflict_id,
        "vault_owner",
        "vault",
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::ApplyIncoming,
            custom_value: None,
        },
    )
    .unwrap();
    assert_eq!(res2.conflict.status, ConflictStatus::ResolvedApplyIncoming);
    let final_pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(final_pull.day_plan_overrides.len(), 1);
    assert_eq!(final_pull.day_plan_overrides[0].date, "2026-06-20");
    assert_eq!(final_pull.day_plan_overrides[0].kind, "rest");
    assert!(final_pull.tombstones.is_empty());
}

#[test]
fn pull_and_push_reconcile_prefixed_legacy_rows_exceeding_vault_revision_state() {
    let mut db = open_test_db();

    // Simulate a pre-fix legacy DB where an imported override has revision = 1 while
    // vault_revision_state.current_revision was left at 0.
    db.conn()
        .execute(
            "INSERT INTO training_day_plan_overrides (
                date, kind, source_platform, source_device_id, revision, is_deleted, updated_at
             ) VALUES ('2026-06-25', 'cardio', 'ios', 'legacy-ios', 1, 0, '2026-06-25T08:00:00Z')",
            [],
        )
        .unwrap();

    // Defense-in-depth: pull_training_delta must report current_revision >= max(row.revision)
    // so clients never observe record.revision > current_revision.
    let pull0 = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull0.current_revision, 1);
    assert_eq!(pull0.day_plan_overrides.len(), 1);
    assert_eq!(pull0.day_plan_overrides[0].revision, 1);

    // Stale client at base_revision = 0 must trigger a conflict (not silently overwrite)
    // and allocate monotonic revision 2.
    let stale_push = push_training_batch(
        &mut db,
        "android-phone-1",
        "android",
        &TrainingSyncPushRequest {
            batch_id: "legacy-reconcile-stale".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "m-legacy-stale".to_string(),
                base_revision: 0,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-06-25".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            }],
        },
    )
    .unwrap();
    assert_eq!(stale_push.vault_revision, 2);
    assert_eq!(
        stale_push.outcomes[0].status,
        MutationOutcomeStatus::Conflicted
    );
    assert!(stale_push.conflicts.is_empty());
    let delta = pull_training_delta(&db, 1).unwrap();
    assert!(delta.open_conflicts.is_empty());
    assert_eq!(delta.day_plan_overrides[0].kind, "cardio");
    let history = &delta.resolved_conflicts[0];
    assert_eq!(history.conflict_kind, ConflictKind::ConcurrentFieldEdit);
    assert_eq!(history.accepted_value, json!("cardio"));
    assert_eq!(history.incoming_value, json!("rest"));
}

#[test]
fn fresh_phone_untouched_defaults_never_overwrite_populated_vault_or_create_conflicts() {
    let mut db = open_test_db();

    // 1. Existing phone populates the vault with real gym, preferences, and workout history.
    let seed = push_training_batch(
        &mut db,
        "ios-existing",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "existing-vault-seed".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "ex-gym".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertGym(GymUpsertPayload {
                        id: "gym-garage".to_string(),
                        name: Some("Garage Gym".to_string()),
                        unit: Some("kg".to_string()),
                        equipment: Some(json!(["barbell", "dumbbells"])),
                        bar_range: Some(json!({"minimum": 20.0, "increment": 2.5, "maximum": 200.0})),
                        dumbbell_range: Some(json!({"minimum": 2.5, "increment": 2.5, "maximum": 40.0})),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ex-pref-gym".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "selectedGymID".to_string(),
                        value: json!("gym-garage"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ex-pref-mins".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "minutes".to_string(),
                        value: json!(45),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ex-pref-split".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "defaultSplit".to_string(),
                        value: json!("push"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "ex-pref-goal".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "goal".to_string(),
                        value: json!("strength"),
                    }),
                },
            ],
        },
    )
    .unwrap();
    let populated_rev = seed.vault_revision;
    assert_eq!(populated_rev, 1);

    // 2. Fresh phone enrolls at base_revision = 0 and sends untouched default settings
    //    (has_user_edit: false) alongside a default "Full gym" and default preferences.
    let fresh_defaults = push_training_batch(
        &mut db,
        "ios-fresh-phone",
        "ios",
        &TrainingSyncPushRequest {
            batch_id: "fresh-phone-defaults".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "fresh-gym".to_string(),
                    base_revision: 0,
                    has_user_edit: false,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertGym(GymUpsertPayload {
                        id: "gym-fresh-full-default".to_string(),
                        name: Some("Full gym".to_string()),
                        unit: Some("lb".to_string()),
                        equipment: Some(json!(["barbell", "bench", "rack", "dumbbells"])),
                        bar_range: Some(json!({"minimum": 45.0, "increment": 5.0, "maximum": 315.0})),
                        dumbbell_range: Some(json!({"minimum": 5.0, "increment": 5.0, "maximum": 50.0})),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "fresh-pref-gym".to_string(),
                    base_revision: 0,
                    has_user_edit: false,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "selectedGymID".to_string(),
                        value: json!("gym-fresh-full-default"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "fresh-pref-mins".to_string(),
                    base_revision: 0,
                    has_user_edit: false,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "minutes".to_string(),
                        value: json!(30),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "fresh-pref-split".to_string(),
                    base_revision: 0,
                    has_user_edit: false,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "defaultSplit".to_string(),
                        value: json!("full"),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "fresh-pref-unset".to_string(),
                    base_revision: 0,
                    has_user_edit: false,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                        scope: "setting".to_string(),
                        pref_key: "variability".to_string(),
                        value: json!("balanced"),
                    }),
                },
            ],
        },
    )
    .unwrap();

    // Untouched defaults MUST be ignored as NoOp with zero conflicts and zero vault mutation.
    assert!(
        fresh_defaults.conflicts.is_empty(),
        "untouched defaults must never create sync conflicts, got: {:?}",
        fresh_defaults.conflicts
    );
    for outcome in &fresh_defaults.outcomes {
        assert_eq!(
            outcome.status,
            MutationOutcomeStatus::NoOp,
            "untouched default {} should be NoOp",
            outcome.entity_id
        );
    }
    assert_eq!(fresh_defaults.vault_revision, populated_rev);

    // Pull full vault state and verify existing gym & preferences are untouched.
    let pull = pull_training_delta(&db, 0).unwrap();
    assert_eq!(pull.gyms.len(), 1);
    assert_eq!(pull.gyms[0].id, "gym-garage");
    assert_eq!(pull.gyms[0].name, "Garage Gym");
    assert!(pull.open_conflicts.is_empty());

    let prefs: std::collections::BTreeMap<(String, String), serde_json::Value> = pull
        .preferences
        .iter()
        .map(|p| ((p.scope.clone(), p.pref_key.clone()), p.value.clone()))
        .collect();
    assert_eq!(
        prefs.get(&("setting".to_string(), "selectedGymID".to_string())),
        Some(&json!("gym-garage"))
    );
    assert_eq!(
        prefs.get(&("setting".to_string(), "minutes".to_string())),
        Some(&json!(45))
    );
    assert_eq!(
        prefs.get(&("setting".to_string(), "defaultSplit".to_string())),
        Some(&json!("push"))
    );
    assert_eq!(
        prefs.get(&("setting".to_string(), "goal".to_string())),
        Some(&json!("strength"))
    );
    assert!(
        !prefs.contains_key(&("setting".to_string(), "variability".to_string())),
        "untouched default preference must not be inserted into a populated vault"
    );
}

#[test]
fn offline_preferences_use_edit_time_in_both_delivery_orders_and_clean_legacy_inbox() {
    use pulsebridge_core::sync_conflicts::push_training_batch_with_edits;
    use std::collections::BTreeMap;

    for tied in [false, true] {
        let winner = if tied { "ios" } else { "android" };
        for order in [["ios", "android"], ["android", "ios"]] {
            let mut db = open_test_db();
            for phone in order {
                let edit = if !tied && phone == "ios" {
                    "2026-12-30T10:01:00Z"
                } else {
                    "2026-12-30T10:02:00Z"
                };
                let batch = TrainingSyncPushRequest {
                    batch_id: phone.into(),
                    client_sent_at: None,
                    mutations: vec![TrainingSyncMutation {
                        mutation_id: phone.into(),
                        base_revision: 0,
                        has_user_edit: true,
                        changed_fields: None,
                        op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                            scope: "strength_profile".into(),
                            pref_key: "default".into(),
                            value: json!({"fixture":phone}),
                        }),
                    }],
                };
                let edits = BTreeMap::from([(
                    phone.into(),
                    BTreeMap::from([("value".into(), edit.into())]),
                )]);
                for replay in [false, true] {
                    let result =
                        push_training_batch_with_edits(&mut db, phone, phone, &batch, &edits, None)
                            .unwrap();
                    assert_eq!(result.idempotent_replay, replay);
                    assert!(result.conflicts.is_empty());
                }
            }
            for since in [0, 1] {
                let pull = pull_training_delta(&db, since).unwrap();
                assert!(pull.open_conflicts.is_empty());
                assert_eq!(pull.preferences[0].value, json!({"fixture":winner}));
                let history = &pull.resolved_conflicts[0];
                assert_eq!(history.accepted_value["fixture"], order[0]);
                assert_eq!(history.incoming_value["fixture"], order[1]);
                assert_eq!(history.resolved_value.as_ref().unwrap()["fixture"], winner);
            }

            // Simulate an old vault with an open row and a phone already at its high-water mark.
            db.conn()
                .execute(
                    "UPDATE sync_conflicts SET status='open',resolved_revision=NULL",
                    [],
                )
                .unwrap();
            let before = current_vault_revision(&db).unwrap();
            let migrated = pull_training_delta(&db, before).unwrap();
            assert!(migrated.open_conflicts.is_empty());
            assert_eq!(migrated.resolved_conflicts.len(), 1);
            assert_eq!(migrated.preferences[0].value["fixture"], winner);
            assert_eq!(
                pull_training_delta(&db, migrated.current_revision)
                    .unwrap()
                    .current_revision,
                migrated.current_revision
            );
        }
    }
}

#[test]
fn deleted_gym_selection_is_removed_even_on_a_pull_only_upgrade() {
    let db = open_test_db();
    db.conn().execute(
        "INSERT INTO training_preferences(scope,pref_key,value_json,source_platform,source_device_id,revision,updated_at)
         VALUES ('setting','selectedGymID','\"missing\"','android','fixture',1,'2026-12-30T10:00:00Z')", [],
    ).unwrap();
    let delta = pull_training_delta(&db, 1).unwrap();
    assert!(delta.preferences.is_empty());
    assert_eq!(delta.tombstones[0].entity_id, "setting:selectedGymID");
    assert!(delta.open_conflicts.is_empty());
}

#[test]
fn upgrading_sleep_v2_settles_unclocked_fields_once_but_keeps_ambiguous_matches() {
    let key = MasterKey::from_bytes([0x26; 32]);
    let dir = tempfile::tempdir().unwrap();
    let file = dir.path().join("synthetic.db");
    let old = Database::open_file_up_to_version(&file, &key, 10).unwrap();
    old.conn().execute_batch(
        "INSERT INTO training_day_plan_overrides
         (date,kind,source_platform,source_device_id,revision,is_deleted,updated_at)
         VALUES ('2026-12-30','rest','ios','a',1,0,'2026-12-30T00:00:00Z');
         UPDATE vault_revision_state SET current_revision=1;",
    ).unwrap();
    for (ty, id, field) in [
        ("day_plan_override", "2026-12-30", "kind"),
        ("preference", "strength_profile:default", "value"),
        ("triage_decision", "pair", "decision"),
    ] {
        old.conn().execute(
            "INSERT INTO sync_conflicts
             (conflict_id,entity_type,entity_id,field_name,conflict_kind,base_revision,
              accepted_revision,accepted_value_json,accepted_by_device_id,incoming_value_json,
              incoming_by_device_id,incoming_mutation_id,created_at)
             VALUES (?1,?1,?2,?3,'concurrent_field_edit',0,1,'1','a','2','b',?1,'2026-12-30T00:00:00Z')",
            [ty, id, field],
        ).unwrap();
    }
    drop(old);
    for _ in 0..2 {
        let db = Database::open_file(&file, &key).unwrap();
        let delta = pull_training_delta(&db, 1).unwrap();
        assert_eq!(delta.current_revision, 2);
        assert_eq!(delta.day_plan_overrides[0].kind, "rest");
        assert_eq!(delta.resolved_conflicts.len(), 2);
        assert_eq!(delta.open_conflicts.len(), 1);
        assert_eq!(delta.open_conflicts[0].entity_type, "triage_decision");
    }
}
