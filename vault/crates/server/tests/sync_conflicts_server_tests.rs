use axum::body::Body;
use axum::http::{Method, Request, StatusCode};
use http_body_util::BodyExt;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::sync_conflicts::{
    ConflictKind, ConflictListResponse, ConflictResolutionChoice, ConflictStatus,
    MutationOutcomeStatus, ResolveConflictRequest, ResolveConflictResponse, ReviewUpsertPayload,
    SetUpsertPayload, TrainingMutationOp, TrainingSyncMutation, TrainingSyncPullResponse,
    TrainingSyncPushRequest, TrainingSyncPushResponse, TriageDecisionPayload,
    WorkoutUpsertPayload,
};
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use serde_json::{json, Value};
use tower::ServiceExt;

struct PairedPhone {
    device_id: String,
    token: String,
    keypair: E2eeKeypair,
    vault_pub: String,
}

async fn read_json(resp: axum::response::Response) -> Value {
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    serde_json::from_slice(&bytes).unwrap()
}

async fn pair_phone(
    app: &axum::Router,
    owner_token: &str,
    device_id: &str,
    ecosystem: &str,
    display_name: &str,
) -> PairedPhone {
    let init_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/init")
                .header("authorization", format!("Bearer {owner_token}"))
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "device_name_hint": display_name }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(init_resp.status(), StatusCode::OK);
    let init_json = read_json(init_resp).await;
    let code = init_json["code"].as_str().unwrap().to_string();
    let vault_pub = init_json["vault_pubkey_x25519"].as_str().unwrap().to_string();

    let kp = E2eeKeypair::generate();
    let comp_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "code": code,
                        "device_id": device_id,
                        "ecosystem": ecosystem,
                        "display_name": display_name,
                        "device_pubkey_x25519": kp.public_hex(),
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(comp_resp.status(), StatusCode::OK);
    let comp_json = read_json(comp_resp).await;
    PairedPhone {
        device_id: device_id.to_string(),
        token: comp_json["device_token"].as_str().unwrap().to_string(),
        keypair: kp,
        vault_pub,
    }
}

async fn e2ee_post<Req: serde::Serialize, Resp: serde::de::DeserializeOwned>(
    app: &axum::Router,
    phone: &PairedPhone,
    path: &str,
    payload: &Req,
) -> Resp {
    let env = seal_authenticated_envelope(
        &phone.keypair,
        &phone.vault_pub,
        &phone.device_id,
        "POST",
        path,
        &serde_json::to_vec(payload).unwrap(),
    )
    .unwrap();
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(path)
                .header("authorization", format!("Bearer {}", phone.token))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(serde_json::to_string(&env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK, "POST {path} failed");
    let resp_env: E2eeEnvelope = serde_json::from_value(read_json(resp).await).unwrap();
    let plain = open_authenticated_envelope(
        &phone.keypair,
        &phone.vault_pub,
        "POST",
        path,
        &resp_env,
    )
    .unwrap();
    serde_json::from_slice(&plain).unwrap()
}

async fn e2ee_get<Resp: serde::de::DeserializeOwned>(
    app: &axum::Router,
    phone: &PairedPhone,
    uri: &str,
    aad_path: &str,
) -> Resp {
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(uri)
                .header("authorization", format!("Bearer {}", phone.token))
                .header("x-pulsebridge-relayed", "1")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK, "GET {uri} failed");
    let resp_env: E2eeEnvelope = serde_json::from_value(read_json(resp).await).unwrap();
    let plain = open_authenticated_envelope(
        &phone.keypair,
        &phone.vault_pub,
        "GET",
        aad_path,
        &resp_env,
    )
    .unwrap();
    serde_json::from_slice(&plain).unwrap()
}

#[tokio::test]
async fn dual_phone_e2ee_offline_union_concurrent_conflicts_and_resolution_propagation() {
    let key = MasterKey::from_bytes([0x61; 32]);
    let mut db = Database::open_in_memory(&key).unwrap();
    seed_canonical_scenario(&mut db).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_token = state.owner_token.clone();
    let app = build_router(state);

    let ios_phone = pair_phone(&app, &owner_token, "ios-phone-1", "ios", "Synthetic iOS Phone").await;
    let and_phone = pair_phone(
        &app,
        &owner_token,
        "android-phone-1",
        "android",
        "Synthetic Android Phone",
    )
    .await;

    // Fetch the seeded needs_review triage pair IDs from /api/v1/triage.
    let triage_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/triage")
                .header("authorization", format!("Bearer {owner_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(triage_resp.status(), StatusCode::OK);
    let triage_json = read_json(triage_resp).await;
    let review_pair = triage_json["pairs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["match_status"] == "needs_review")
        .unwrap();
    let triage_ios_id = review_pair["ios_workout_id"].as_str().unwrap().to_string();
    let triage_and_id = review_pair["android_workout_id"].as_str().unwrap().to_string();

    // Relayed plaintext training push MUST be rejected with 415 Unsupported Media Type!
    let plain_relayed = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/training/push")
                .header("authorization", format!("Bearer {}", ios_phone.token))
                .header("content-type", "application/json")
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(
                    json!({ "batch_id": "b-plain", "mutations": [] }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(plain_relayed.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);

    // Owner /api/v1/conflicts MUST reject unauthenticated access with 401!
    let unauth_conflicts = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/conflicts")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(unauth_conflicts.status(), StatusCode::UNAUTHORIZED);

    // 1. Seed shared workout + base set + review from ios-phone-1 over E2EE -> rev 1.
    let seed_resp: TrainingSyncPushResponse = e2ee_post(
        &app,
        &ios_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "http-seed-1".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "hm-w1".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                        id: "w-http-1".to_string(),
                        status: Some("active".to_string()),
                        gym_id: Some("gym-http-1".to_string()),
                        split: Some("Push".to_string()),
                        minutes: Some(45),
                        plan: Some(json!({"split": "Push"})),
                        started_at: Some("2026-12-30T14:00:00Z".to_string()),
                        origin_record_id: Some("w-http-1".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "hm-s-base".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "set-base-1".to_string(),
                        workout_id: "w-http-1".to_string(),
                        completed_index: Some(0),
                        exercise: Some("benchPress".to_string()),
                        load: Some(185.0),
                        reps: Some(5),
                        is_warmup: Some(false),
                        reps_in_reserve: Some(Some(2)),
                        logged_at: Some("2026-12-30T14:05:00Z".to_string()),
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "hm-rev-1".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                        review_id: "review-http-1".to_string(),
                        target_kind: Some("training_workout".to_string()),
                        training_workout_id: Some(Some("w-http-1".to_string())),
                        effort: Some(Some(7)),
                        notes: Some("Initial notes".to_string()),
                        ..Default::default()
                    }),
                },
            ],
        },
    )
    .await;
    assert_eq!(seed_resp.vault_revision, 1);
    assert!(seed_resp.conflicts.is_empty());

    // 2. Offline distinct set union: BOTH phones log different sets from base_revision = 1.
    let ios_offline: TrainingSyncPushResponse = e2ee_post(
        &app,
        &ios_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "http-ios-offline".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "hm-set-ios".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "set-ios-offline".to_string(),
                    workout_id: "w-http-1".to_string(),
                    completed_index: Some(1),
                    exercise: Some("benchPress".to_string()),
                    load: Some(195.0),
                    reps: Some(5),
                    is_warmup: Some(false),
                    reps_in_reserve: Some(Some(1)),
                    logged_at: Some("2026-12-30T14:10:00Z".to_string()),
                }),
            }],
        },
    )
    .await;
    assert_eq!(ios_offline.vault_revision, 2);
    assert!(ios_offline.conflicts.is_empty());

    let and_offline: TrainingSyncPushResponse = e2ee_post(
        &app,
        &and_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "http-and-offline".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "hm-set-and".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "set-and-offline".to_string(),
                    workout_id: "w-http-1".to_string(),
                    completed_index: Some(1),
                    exercise: Some("overheadPress".to_string()),
                    load: Some(115.0),
                    reps: Some(6),
                    is_warmup: Some(false),
                    reps_in_reserve: Some(Some(2)),
                    logged_at: Some("2026-12-30T14:11:00Z".to_string()),
                }),
            }],
        },
    )
    .await;
    assert_eq!(and_offline.vault_revision, 3);
    assert!(and_offline.conflicts.is_empty());

    // Both phones pull and verify all 3 sets exist with 0 conflicts.
    let ios_pull_1: TrainingSyncPullResponse = e2ee_get(
        &app,
        &ios_phone,
        "/api/v1/sync/training/pull?since_revision=0",
        "/api/v1/sync/training/pull",
    )
    .await;
    let and_pull_1: TrainingSyncPullResponse = e2ee_get(
        &app,
        &and_phone,
        "/api/v1/sync/training/pull?since_revision=0",
        "/api/v1/sync/training/pull",
    )
    .await;
    assert_eq!(ios_pull_1.current_revision, 3);
    assert_eq!(and_pull_1.current_revision, 3);
    assert_eq!(ios_pull_1.sets.len(), 3);
    assert_eq!(and_pull_1.sets.len(), 3);
    assert!(ios_pull_1.open_conflicts.is_empty());

    // 3. Concurrent same-field edits from base_revision = 3 on set.load, review.notes, and triage_decision!
    let ios_edit: TrainingSyncPushResponse = e2ee_post(
        &app,
        &ios_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "http-ios-concurrent".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "hm-c-ios-set".to_string(),
                    base_revision: 3,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "set-base-1".to_string(),
                        workout_id: "w-http-1".to_string(),
                        load: Some(205.0),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "hm-c-ios-rev".to_string(),
                    base_revision: 3,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                        review_id: "review-http-1".to_string(),
                        notes: Some("iOS accepted review note".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "hm-c-ios-triage".to_string(),
                    base_revision: 3,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                        ios_workout_id: triage_ios_id.clone(),
                        android_workout_id: triage_and_id.clone(),
                        decision: "pair".to_string(),
                    }),
                },
            ],
        },
    )
    .await;
    assert_eq!(ios_edit.vault_revision, 4);
    assert!(ios_edit.conflicts.is_empty());

    let and_edit: TrainingSyncPushResponse = e2ee_post(
        &app,
        &and_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "http-and-concurrent".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "hm-c-and-set".to_string(),
                    base_revision: 3,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "set-base-1".to_string(),
                        workout_id: "w-http-1".to_string(),
                        load: Some(215.0),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "hm-c-and-rev".to_string(),
                    base_revision: 3,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                        review_id: "review-http-1".to_string(),
                        notes: Some("Android competing review note".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "hm-c-and-triage".to_string(),
                    base_revision: 3,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                        ios_workout_id: triage_ios_id.clone(),
                        android_workout_id: triage_and_id.clone(),
                        decision: "keep_separate".to_string(),
                    }),
                },
            ],
        },
    )
    .await;
    assert_eq!(and_edit.vault_revision, 5);
    assert_eq!(and_edit.conflicts.len(), 3);

    // BOTH phones pull /api/v1/sync/training/pull AND /api/v1/sync/conflicts over E2EE
    // and observe the EXACT SAME accepted state + 3 open conflicts with BOTH values retained!
    let ios_pull_2: TrainingSyncPullResponse = e2ee_get(
        &app,
        &ios_phone,
        "/api/v1/sync/training/pull?since_revision=3",
        "/api/v1/sync/training/pull",
    )
    .await;
    let and_pull_2: TrainingSyncPullResponse = e2ee_get(
        &app,
        &and_phone,
        "/api/v1/sync/training/pull?since_revision=3",
        "/api/v1/sync/training/pull",
    )
    .await;
    assert_eq!(ios_pull_2.current_revision, 5);
    assert_eq!(and_pull_2.current_revision, 5);
    assert_eq!(ios_pull_2.open_conflicts.len(), 3);
    assert_eq!(and_pull_2.open_conflicts.len(), 3);

    let ios_conf_ids: Vec<&str> = ios_pull_2
        .open_conflicts
        .iter()
        .map(|c| c.conflict_id.as_str())
        .collect();
    let and_conf_ids: Vec<&str> = and_pull_2
        .open_conflicts
        .iter()
        .map(|c| c.conflict_id.as_str())
        .collect();
    assert_eq!(ios_conf_ids, and_conf_ids);

    // Verify accepted values remained iOS's first-accepted edits.
    assert_eq!(ios_pull_2.sets[0].load, 205.0);
    assert_eq!(and_pull_2.sets[0].load, 205.0);
    assert_eq!(ios_pull_2.reviews[0].notes, "iOS accepted review note");
    assert_eq!(and_pull_2.reviews[0].notes, "iOS accepted review note");
    assert_eq!(ios_pull_2.triage_decisions[0].decision, "pair");
    assert_eq!(and_pull_2.triage_decisions[0].decision, "pair");

    // Verify /api/v1/sync/conflicts on both phones AND owner /api/v1/conflicts all report the same 3 conflicts.
    let ios_clist: ConflictListResponse = e2ee_get(
        &app,
        &ios_phone,
        "/api/v1/sync/conflicts?status=open",
        "/api/v1/sync/conflicts",
    )
    .await;
    let and_clist: ConflictListResponse = e2ee_get(
        &app,
        &and_phone,
        "/api/v1/sync/conflicts?status=open",
        "/api/v1/sync/conflicts",
    )
    .await;
    assert_eq!(ios_clist.open_count, 3);
    assert_eq!(and_clist.open_count, 3);

    let owner_clist_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/conflicts?status=open")
                .header("authorization", format!("Bearer {owner_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_clist_resp.status(), StatusCode::OK);
    let owner_clist: ConflictListResponse =
        serde_json::from_value(read_json(owner_clist_resp).await).unwrap();
    assert_eq!(owner_clist.open_count, 3);

    // 4. Resolve all 3 conflicts (device custom, owner apply_incoming on triage, device keep_accepted)
    // and verify propagation to BOTH phones!
    let set_cid = owner_clist
        .conflicts
        .iter()
        .find(|c| c.entity_type == "set")
        .unwrap()
        .conflict_id
        .clone();
    let rev_cid = owner_clist
        .conflicts
        .iter()
        .find(|c| c.entity_type == "review")
        .unwrap()
        .conflict_id
        .clone();
    let triage_cid = owner_clist
        .conflicts
        .iter()
        .find(|c| c.entity_type == "triage_decision")
        .unwrap()
        .conflict_id
        .clone();

    let set_resolve_path = format!("/api/v1/sync/conflicts/{set_cid}/resolve");
    let set_res: ResolveConflictResponse = e2ee_post(
        &app,
        &and_phone,
        &set_resolve_path,
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::Custom,
            custom_value: Some(json!(210.0)),
        },
    )
    .await;
    assert_eq!(set_res.conflict.status, ConflictStatus::ResolvedCustom);
    assert_eq!(set_res.vault_revision, 6);

    let owner_triage_resolve = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(format!("/api/v1/conflicts/{triage_cid}/resolve"))
                .header("authorization", format!("Bearer {owner_token}"))
                .header("content-type", "application/json")
                .body(Body::from(
                    serde_json::to_string(&ResolveConflictRequest {
                        choice: ConflictResolutionChoice::ApplyIncoming,
                        custom_value: None,
                    })
                    .unwrap(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_triage_resolve.status(), StatusCode::OK);
    let owner_triage_res: ResolveConflictResponse =
        serde_json::from_value(read_json(owner_triage_resolve).await).unwrap();
    assert_eq!(
        owner_triage_res.conflict.status,
        ConflictStatus::ResolvedApplyIncoming
    );
    assert_eq!(owner_triage_res.vault_revision, 7);

    let rev_resolve_path = format!("/api/v1/sync/conflicts/{rev_cid}/resolve");
    let rev_res: ResolveConflictResponse = e2ee_post(
        &app,
        &ios_phone,
        &rev_resolve_path,
        &ResolveConflictRequest {
            choice: ConflictResolutionChoice::KeepAccepted,
            custom_value: None,
        },
    )
    .await;
    assert_eq!(rev_res.conflict.status, ConflictStatus::ResolvedKeepAccepted);
    assert_eq!(rev_res.vault_revision, 8);

    // Both phones pull since rev 5 and observe the exact resolved state + 0 open conflicts!
    let ios_final: TrainingSyncPullResponse = e2ee_get(
        &app,
        &ios_phone,
        "/api/v1/sync/training/pull?since_revision=5",
        "/api/v1/sync/training/pull",
    )
    .await;
    let and_final: TrainingSyncPullResponse = e2ee_get(
        &app,
        &and_phone,
        "/api/v1/sync/training/pull?since_revision=5",
        "/api/v1/sync/training/pull",
    )
    .await;
    assert_eq!(ios_final.current_revision, 8);
    assert_eq!(and_final.current_revision, 8);
    assert!(ios_final.open_conflicts.is_empty());
    assert!(and_final.open_conflicts.is_empty());
    assert_eq!(ios_final.resolved_conflicts.len(), 3);
    assert_eq!(and_final.resolved_conflicts.len(), 3);
    assert_eq!(ios_final.sets[0].load, 210.0);
    assert_eq!(and_final.sets[0].load, 210.0);
    assert_eq!(ios_final.triage_decisions[0].decision, "keep_separate");
    assert_eq!(and_final.triage_decisions[0].decision, "keep_separate");
}

#[tokio::test]
async fn dual_phone_e2ee_tombstone_protection_and_owner_triage_endpoint_conflict() {
    let key = MasterKey::from_bytes([0x62; 32]);
    let mut db = Database::open_in_memory(&key).unwrap();
    seed_canonical_scenario(&mut db).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_token = state.owner_token.clone();
    let app = build_router(state);

    let ios_phone = pair_phone(&app, &owner_token, "ios-phone-1", "ios", "Synthetic iOS Phone").await;
    let and_phone = pair_phone(
        &app,
        &owner_token,
        "android-phone-1",
        "android",
        "Synthetic Android Phone",
    )
    .await;

    // Rev 1: create workout + set.
    let r1: TrainingSyncPushResponse = e2ee_post(
        &app,
        &ios_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "tomb-seed".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "tm-w".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                        id: "w-tomb-1".to_string(),
                        status: Some("completed".to_string()),
                        gym_id: Some("gym-1".to_string()),
                        split: Some("Legs".to_string()),
                        minutes: Some(50),
                        plan: Some(json!({})),
                        started_at: Some("2026-12-30T15:00:00Z".to_string()),
                        origin_record_id: Some("w-tomb-1".to_string()),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "tm-s".to_string(),
                    base_revision: 0,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "s-tomb-1".to_string(),
                        workout_id: "w-tomb-1".to_string(),
                        completed_index: Some(0),
                        exercise: Some("backSquat".to_string()),
                        load: Some(275.0),
                        reps: Some(5),
                        is_warmup: Some(false),
                        reps_in_reserve: Some(Some(2)),
                        logged_at: Some("2026-12-30T15:10:00Z".to_string()),
                    }),
                },
            ],
        },
    )
    .await;
    assert_eq!(r1.vault_revision, 1);

    // Rev 2: ios-phone-1 deletes w-tomb-1.
    let r2: TrainingSyncPushResponse = e2ee_post(
        &app,
        &ios_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "tomb-delete".to_string(),
            client_sent_at: None,
            mutations: vec![TrainingSyncMutation {
                mutation_id: "tm-del".to_string(),
                base_revision: 1,
                has_user_edit: true,
                changed_fields: None,
                op: TrainingMutationOp::DeleteWorkout {
                    id: "w-tomb-1".to_string(),
                },
            }],
        },
    )
    .await;
    assert_eq!(r2.vault_revision, 2);
    assert_eq!(r2.outcomes[0].status, MutationOutcomeStatus::Deleted);

    // Stale no-op + stale user edit + new offline set on deleted workout from android-phone-1 (base = 1).
    let r3: TrainingSyncPushResponse = e2ee_post(
        &app,
        &and_phone,
        "/api/v1/sync/training/push",
        &TrainingSyncPushRequest {
            batch_id: "tomb-stale-batch".to_string(),
            client_sent_at: None,
            mutations: vec![
                TrainingSyncMutation {
                    mutation_id: "tm-stale-noop".to_string(),
                    base_revision: 1,
                    has_user_edit: false,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "s-tomb-1".to_string(),
                        workout_id: "w-tomb-1".to_string(),
                        load: Some(275.0),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "tm-stale-edit".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "s-tomb-1".to_string(),
                        workout_id: "w-tomb-1".to_string(),
                        load: Some(315.0),
                        ..Default::default()
                    }),
                },
                TrainingSyncMutation {
                    mutation_id: "tm-stale-offline-set".to_string(),
                    base_revision: 1,
                    has_user_edit: true,
                    changed_fields: None,
                    op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "s-tomb-offline-new".to_string(),
                        workout_id: "w-tomb-1".to_string(),
                        completed_index: Some(1),
                        exercise: Some("legPress".to_string()),
                        load: Some(360.0),
                        reps: Some(10),
                        is_warmup: Some(false),
                        reps_in_reserve: Some(Some(1)),
                        logged_at: Some("2026-12-30T15:20:00Z".to_string()),
                    }),
                },
            ],
        },
    )
    .await;
    assert_eq!(r3.outcomes[0].status, MutationOutcomeStatus::RejectedTombstoneNoOp);
    assert_eq!(r3.outcomes[1].status, MutationOutcomeStatus::Conflicted);
    assert_eq!(r3.outcomes[2].status, MutationOutcomeStatus::Conflicted);
    assert_eq!(r3.conflicts.len(), 2);
    assert!(r3
        .conflicts
        .iter()
        .all(|c| c.conflict_kind == ConflictKind::StaleUpdateOnDeletedEntity));

    // Both phones pull and confirm deletion was NOT resurrected and BOTH conflicts are visible!
    let ios_pull: TrainingSyncPullResponse = e2ee_get(
        &app,
        &ios_phone,
        "/api/v1/sync/training/pull?since_revision=0",
        "/api/v1/sync/training/pull",
    )
    .await;
    let and_pull: TrainingSyncPullResponse = e2ee_get(
        &app,
        &and_phone,
        "/api/v1/sync/training/pull?since_revision=0",
        "/api/v1/sync/training/pull",
    )
    .await;
    assert!(ios_pull.workouts.is_empty());
    assert!(ios_pull.sets.is_empty());
    assert!(and_pull.workouts.is_empty());
    assert!(and_pull.sets.is_empty());
    assert_eq!(ios_pull.open_conflicts.len(), 2);
    assert_eq!(and_pull.open_conflicts.len(), 2);

    // Owner POST /api/v1/triage/decision serialized revisioning + concurrent conflict detection.
    let triage_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/triage")
                .header("authorization", format!("Bearer {owner_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let triage_json = read_json(triage_resp).await;
    let pair = triage_json["pairs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["match_status"] == "needs_review")
        .unwrap();
    let ios_wid = pair["ios_workout_id"].as_str().unwrap().to_string();
    let and_wid = pair["android_workout_id"].as_str().unwrap().to_string();

    let base_rev = ios_pull.current_revision;
    let first_triage = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/triage/decision")
                .header("authorization", format!("Bearer {owner_token}"))
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "ios_workout_id": ios_wid,
                        "android_workout_id": and_wid,
                        "decision": "pair",
                        "base_revision": base_rev,
                        "mutation_id": "owner-triage-1",
                        "device_id": "ios-phone-1"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(first_triage.status(), StatusCode::OK);
    let first_json = read_json(first_triage).await;
    assert_eq!(first_json["ok"], true);
    assert_eq!(first_json["applied"], true);
    assert_eq!(first_json["vault_revision"], base_rev + 1);

    // Competing triage decision from the same base_revision MUST return 409 Conflict with both values!
    let second_triage = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/triage/decision")
                .header("authorization", format!("Bearer {owner_token}"))
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "ios_workout_id": ios_wid,
                        "android_workout_id": and_wid,
                        "decision": "keep_separate",
                        "base_revision": base_rev,
                        "mutation_id": "owner-triage-2",
                        "device_id": "android-phone-1"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(second_triage.status(), StatusCode::CONFLICT);
    let second_json = read_json(second_triage).await;
    assert_eq!(second_json["applied"], false);
    assert_eq!(second_json["decision"], "pair");
    assert_eq!(second_json["conflict"]["accepted_value"], "pair");
    assert_eq!(second_json["conflict"]["incoming_value"], "keep_separate");

    // Legacy caller omitting base_revision still succeeds and advances revision.
    let legacy_triage = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/triage/decision")
                .header("authorization", format!("Bearer {owner_token}"))
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "ios_workout_id": ios_wid,
                        "android_workout_id": and_wid,
                        "decision": "undo"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(legacy_triage.status(), StatusCode::OK);
    let legacy_json = read_json(legacy_triage).await;
    assert_eq!(legacy_json["ok"], true);
    assert_eq!(legacy_json["decision"], "undo");
}
