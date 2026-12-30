use axum::body::Body;
use axum::http::{Method, Request, StatusCode};
use http_body_util::BodyExt;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::types::{GpsPoint, RouteStatus};
use pulsebridge_reconcile::engine::{
    AckRequest, ComponentAck, OutboxAckItem, PushBatchRequest, PushDeletion, PushWorkout,
    RouteAttachRequest,
};
use pulsebridge_server::{build_router, AppState};
use tower::ServiceExt;

async fn read_json(resp: axum::response::Response) -> serde_json::Value {
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    serde_json::from_slice(&bytes).unwrap()
}

async fn pair_device(
    app: &axum::Router,
    owner_tok: &str,
    device_id: &str,
    ecosystem: &str,
    display_name: &str,
    kp: &E2eeKeypair,
) -> (String, String) {
    let init_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/init")
                .header("authorization", format!("Bearer {owner_tok}"))
                .header("content-type", "application/json")
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(init_resp.status(), StatusCode::OK);
    let init_json = read_json(init_resp).await;
    let code = init_json["code"].as_str().unwrap().to_string();
    let vault_pub = init_json["vault_pubkey_x25519"].as_str().unwrap().to_string();

    let comp_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header("content-type", "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "code": code,
                        "device_id": device_id,
                        "ecosystem": ecosystem,
                        "display_name": display_name,
                        "watch_name": "Synthetic Watch",
                        "device_pubkey_x25519": kp.public_hex()
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(comp_resp.status(), StatusCode::OK);
    let comp_json = read_json(comp_resp).await;
    (
        comp_json["device_token"].as_str().unwrap().to_string(),
        vault_pub,
    )
}

#[tokio::test]
async fn fresh_install_reports_readonly_cutover_and_returns_empty_outbox() {
    let key = MasterKey::from_bytes([0x31u8; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    // 1. /api/v1/healthz and /api/v1/diagnostics report read-only status
    let health = read_json(
        app.clone()
            .oneshot(Request::builder().uri("/api/v1/healthz").body(Body::empty()).unwrap())
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(health["outbound_health_writes"], "disabled");
    assert_eq!(health["outbox_pending"], 0);
    assert_eq!(health["blocked_legacy_outbox_ops"], 0);
    assert_eq!(health["preserved_mirror_components"], 0);

    let diag = read_json(
        app.clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/diagnostics")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(diag["outbound_health_writes"], "disabled");
    assert_eq!(diag["outbox_pending"], 0);
    assert_eq!(diag["blocked_legacy_outbox_ops"], 0);
    assert_eq!(diag["preserved_mirror_components"], 0);

    // 2. Pair Android device, push workout, attach Stage-2 route -> 0 outbound ops
    let and_kp = E2eeKeypair::generate();
    let (and_tok, _vault_pub) = pair_device(
        &app,
        &owner_tok,
        "pixel_readonly",
        "android",
        "Pixel Readonly",
        &and_kp,
    )
    .await;

    let push_req = PushBatchRequest {
        batch_id: "srv-fresh-1".to_string(),
        pushed_at: "2026-12-30T19:00:00Z".to_string(),
        activity_samples: vec![],
        workouts: vec![PushWorkout {
            origin_record_id: "hc-srv-walk-1".to_string(),
            device_id: "fitbit_air".to_string(),
            raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
            is_indoor: false,
            title: "Fresh Walk".to_string(),
            start_time: "2026-12-30T18:20:00Z".to_string(),
            end_time: "2026-12-30T18:48:00Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            elapsed_duration_sec: 1680,
            active_duration_sec: 1680,
            reported_distance_m: Some(2140.0),
            gps_distance_m: None,
            active_calories_kcal: None,
            total_calories_kcal: Some(156.0),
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
    };

    let push_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {and_tok}"))
                .header("content-type", "application/json")
                .body(Body::from(serde_json::to_vec(&push_req).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(push_resp.status(), StatusCode::OK);
    let push_json = read_json(push_resp).await;
    assert_eq!(push_json["accepted_workouts"], 1);
    assert_eq!(push_json["collapsed_mirrors"], 0);
    assert_eq!(push_json["has_outbound_changes"], false);

    let route_req = RouteAttachRequest {
        route_revision: 1,
        gps_points: vec![GpsPoint {
            offset_sec: 0.0,
            lat: 41.88,
            lon: -87.63,
            alt_m: Some(180.0),
            horiz_acc_m: Some(4.0),
            speed_mps: Some(1.4),
        }],
        elevation_gain_m: Some(12.0),
    };
    let route_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/workouts/hc-srv-walk-1/route")
                .header("authorization", format!("Bearer {and_tok}"))
                .header("content-type", "application/json")
                .body(Body::from(serde_json::to_vec(&route_req).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(route_resp.status(), StatusCode::OK);
    let route_json = read_json(route_resp).await;
    assert!(route_json["emitted_route_outbox_seq"].is_null());

    // Pull outbox returns empty array
    let pull_resp = app
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/pull?after_seq=0")
                .header("authorization", format!("Bearer {and_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(pull_resp.status(), StatusCode::OK);
    let pull_json = read_json(pull_resp).await;
    assert_eq!(pull_json["operations"], serde_json::json!([]));
    assert_eq!(pull_json["has_more"], false);
}

#[tokio::test]
async fn upgrade_with_queued_writes_blocks_outbox_preserves_mirrors_and_collapses_rereads() {
    let key = MasterKey::from_bytes([0x32u8; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let now = "2026-12-30T18:00:00Z";

    // Pre-seed legacy v0.2.0 state BEFORE AppState::new runs cutover:
    // - Original Android workout in `raw_workouts`
    // - Preserved iOS mirror component (`HK-MIRROR-SRV-1`)
    // - Pending queued `upsert` AND `retract` ops in `sync_outbox`
    db.conn()
        .execute(
            "INSERT INTO raw_workouts (
                id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype,
                is_indoor, title, start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                elapsed_duration_sec, active_duration_sec, reported_distance_m, gps_distance_m,
                active_calories_kcal, total_calories_kcal, avg_hr_bpm, max_hr_bpm, elevation_gain_m,
                route_status, route_revision, source_route_revision, sync_version, source_revision, is_deleted, ingested_at
             ) VALUES (
                'w_srv_orig_1', 'android', 'hc-srv-orig-1', 'fitbit_air',
                'EXERCISE_TYPE_WEIGHTLIFTING', 'strength_traditional', 1, 'Legacy Mirror Strength',
                '2026-12-30T15:00:00Z', '2026-12-30T15:45:00Z', -21600, -21600,
                2700, 2700, NULL, NULL, NULL, 310.0, 130.0, 160.0, NULL,
                'none', 0, 0, 1, 1, 0, ?1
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
                ('tgt_srv_1', 'workout', 'w_srv_orig_1', 'ios', 'retract', 2, 1, 'h1', 'retract_pending', ?1),
                ('tgt_srv_2', 'interval', 'iv:steps:1:2', 'android', 'upsert', 1, 0, 'h2', 'queued', ?1)",
            [now],
        )
        .unwrap();
    db.conn()
        .execute(
            "INSERT INTO mirror_components (
                id, target_id, component_kind, sync_identifier, destination_record_type,
                destination_local_id, desired_revision, applied_revision, content_hash, is_deleted, updated_at
             ) VALUES
                ('mc_srv_1', 'tgt_srv_1', 'workout', 'pb:w:w_srv_orig_1:workout', 'HKWorkout', 'HK-MIRROR-SRV-1', 2, 1, 'h1', 0, ?1),
                ('mc_srv_2', 'tgt_srv_2', 'steps', 'pb:iv:android:steps:1:2', 'steps', 'hc-mirror-steps-1', 1, 0, 'h2', 0, ?1)",
            [now],
        )
        .unwrap();
    db.conn()
        .execute(
            "INSERT INTO sync_outbox (
                target_id, target_ecosystem, op_kind, entity_type, canonical_id,
                desired_revision, payload_json, created_at, acked_at
             ) VALUES
                ('tgt_srv_1', 'ios', 'retract', 'workout', 'w_srv_orig_1', 2, '{}', ?1, NULL),
                ('tgt_srv_2', 'android', 'upsert', 'interval', 'iv:steps:1:2', 1, '{}', ?1, NULL)",
            [now],
        )
        .unwrap();

    // AppState::new MUST run enforce_readonly_cutover automatically!
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    // 1. Both /api/v1/healthz and /api/v1/diagnostics report blocked legacy ops & preserved mirrors
    let health = read_json(
        app.clone()
            .oneshot(Request::builder().uri("/api/v1/healthz").body(Body::empty()).unwrap())
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(health["outbound_health_writes"], "disabled");
    assert_eq!(health["outbox_pending"], 0);
    assert_eq!(health["blocked_legacy_outbox_ops"], 2);
    assert_eq!(health["preserved_mirror_components"], 2);

    let diag = read_json(
        app.clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/diagnostics")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(diag["outbound_health_writes"], "disabled");
    assert_eq!(diag["outbox_pending"], 0);
    assert_eq!(diag["blocked_legacy_outbox_ops"], 2);
    assert_eq!(diag["preserved_mirror_components"], 2);

    // 2. Pair iOS device -> E2EE v2 pull returns 0 operations; ACK ignores stale ack without mutating mirrors
    let ios_kp = E2eeKeypair::generate();
    let (ios_tok, vault_pub) = pair_device(
        &app,
        &owner_tok,
        "iphone_upgrade",
        "ios",
        "iPhone Upgrade",
        &ios_kp,
    )
    .await;

    let pull_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/pull?after_seq=0")
                .header("authorization", format!("Bearer {ios_tok}"))
                .header("x-pulsebridge-e2ee", "1")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(pull_resp.status(), StatusCode::OK);
    let pull_env: E2eeEnvelope = serde_json::from_value(read_json(pull_resp).await).unwrap();
    let pull_plain =
        open_authenticated_envelope(&ios_kp, &vault_pub, "GET", "/api/v1/sync/pull", &pull_env)
            .unwrap();
    let pull_json: serde_json::Value = serde_json::from_slice(&pull_plain).unwrap();
    assert_eq!(pull_json["operations"], serde_json::json!([]));
    assert_eq!(pull_json["has_more"], false);

    let ack_req = AckRequest {
        acks: vec![OutboxAckItem {
            outbox_seq: 1,
            target_id: "tgt_srv_1".to_string(),
            applied_revision: 2,
            status: "retracted".to_string(),
            components: vec![ComponentAck {
                component_kind: "workout".to_string(),
                sync_identifier: "pb:w:w_srv_orig_1:workout".to_string(),
                destination_local_id: Some("HK-MIRROR-SRV-1".to_string()),
            }],
        }],
    };
    let ack_env = seal_authenticated_envelope(
        &ios_kp,
        &vault_pub,
        "iphone_upgrade",
        "POST",
        "/api/v1/sync/ack",
        &serde_json::to_vec(&ack_req).unwrap(),
    )
    .unwrap();
    let ack_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/ack")
                .header("authorization", format!("Bearer {ios_tok}"))
                .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                .body(Body::from(serde_json::to_string(&ack_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(ack_resp.status(), StatusCode::OK);
    let ack_resp_env: E2eeEnvelope = serde_json::from_value(read_json(ack_resp).await).unwrap();
    let ack_plain =
        open_authenticated_envelope(&ios_kp, &vault_pub, "POST", "/api/v1/sync/ack", &ack_resp_env)
            .unwrap();
    let ack_json: serde_json::Value = serde_json::from_slice(&ack_plain).unwrap();
    assert_eq!(ack_json["applied"], 0);
    assert_eq!(ack_json["ignored_stale"], 1);

    // 3. Re-ingesting the preserved iOS mirror collapses into original with 0 duplicate workouts!
    let reread_req = PushBatchRequest {
        batch_id: "srv-reread-mirror".to_string(),
        pushed_at: "2026-12-30T19:00:00Z".to_string(),
        activity_samples: vec![],
        workouts: vec![PushWorkout {
            origin_record_id: "HK-MIRROR-SRV-1".to_string(),
            device_id: "apple_watch_ultra_3".to_string(),
            raw_activity_type: "traditionalStrengthTraining".to_string(),
            is_indoor: true,
            title: "Legacy Mirror Strength".to_string(),
            start_time: "2026-12-30T15:00:00Z".to_string(),
            end_time: "2026-12-30T15:45:00Z".to_string(),
            start_zone_offset_sec: -21600,
            end_zone_offset_sec: -21600,
            elapsed_duration_sec: 2700,
            active_duration_sec: 2700,
            reported_distance_m: None,
            gps_distance_m: None,
            active_calories_kcal: None,
            total_calories_kcal: Some(310.0),
            avg_hr_bpm: Some(130.0),
            max_hr_bpm: Some(160.0),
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
    };
    let reread_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {ios_tok}"))
                .header("content-type", "application/json")
                .body(Body::from(serde_json::to_vec(&reread_req).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(reread_resp.status(), StatusCode::OK);
    let reread_json = read_json(reread_resp).await;
    assert_eq!(reread_json["collapsed_mirrors"], 1);
    assert_eq!(reread_json["accepted_workouts"], 0);

    // 4. User deleting preserved mirror never deletes origin workout in /api/v1/overview
    let del_req = PushBatchRequest {
        batch_id: "srv-del-mirror".to_string(),
        pushed_at: "2026-12-30T19:05:00Z".to_string(),
        activity_samples: vec![],
        workouts: vec![],
        deletions: vec![PushDeletion {
            entity_type: "workout".to_string(),
            origin_record_id: "HK-MIRROR-SRV-1".to_string(),
            classification: None,
        }],
    };
    let del_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/push")
                .header("authorization", format!("Bearer {ios_tok}"))
                .header("content-type", "application/json")
                .body(Body::from(serde_json::to_vec(&del_req).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(del_resp.status(), StatusCode::OK);

    let ov = read_json(
        app.oneshot(
            Request::builder()
                .uri("/api/v1/overview?date=2026-12-30")
                .header("authorization", format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap(),
    )
    .await;
    let workouts = ov["workouts"].as_array().unwrap();
    assert_eq!(workouts.len(), 1);
    assert_eq!(workouts[0]["id"], "w_srv_orig_1");
}
