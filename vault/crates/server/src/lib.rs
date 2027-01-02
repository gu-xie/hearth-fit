mod batch_codec;
pub mod account;
pub mod account_routes;
pub mod ai_keys;
pub mod ai_keys_routes;
pub mod canonical_feed_routes;
pub mod control_plane;
mod replication;
mod reports;
pub mod routes;
pub mod seed;
pub mod state;
pub mod training_sync_routes;

pub use routes::build_router;
pub use seed::seed_canonical_scenario;
pub use state::AppState;

#[cfg(test)]
mod tests {
    use super::*;
    use axum::body::Body;
    use axum::http::{Method, Request, StatusCode};
    use http_body_util::BodyExt;
    use pulsebridge_core::db::{Database, MasterKey};
    use pulsebridge_core::e2ee::{
        open_authenticated_envelope, seal_authenticated_envelope, E2eeKeypair,
    };
    use pulsebridge_core::types::{Ecosystem, RouteStatus};
    use pulsebridge_reconcile::engine::{PushBatchRequest, PushWorkout};
    use tower::ServiceExt;

    async fn read_json(resp: axum::response::Response) -> serde_json::Value {
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        serde_json::from_slice(&bytes).unwrap()
    }

    #[tokio::test]
    async fn enforces_owner_auth_v2_authenticated_e2ee_relay_policy_and_device_revocation() {
        let key = MasterKey::from_bytes([0x44u8; 32]);
        let mut db = Database::open_in_memory(&key).unwrap();
        seed_canonical_scenario(&mut db).unwrap();
        let state = AppState::new(db, &key, None, None, false).unwrap();
        let owner_tok = state.owner_token.clone();
        let app = build_router(state);

        // Unauthenticated dashboard/admin routes MUST return 401!
        let unauth_ov = app
            .clone()
            .oneshot(Request::builder().uri("/api/v1/overview?date=2026-12-30").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(unauth_ov.status(), StatusCode::UNAUTHORIZED);

        // 1. Authenticated overview verifies canonical totals (11,420 steps = 7,960 Apple + 3,460 Fitbit)
        let ov_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/overview?date=2026-12-30")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(ov_resp.status(), StatusCode::OK);
        let ov = read_json(ov_resp).await;
        assert_eq!(ov["unified"]["steps"], 11420);
        assert_eq!(ov["unified"]["apple_steps"], 7960);
        assert_eq!(ov["unified"]["fitbit_steps"], 3460);
        assert_eq!(ov["counts"]["pending_gps"], 1);
        assert_eq!(ov["counts"]["needs_review"], 1);
        assert_eq!(ov["counts"]["active_pairs"], 1);
        assert!(ov["canonical_revision"].as_i64().unwrap_or(0) >= 1);
        assert_eq!(ov["counts"]["canonical_workouts"], 2);
        assert_eq!(ov["canonical_workouts"].as_array().unwrap().len(), 2);
        assert_eq!(ov["canonical_daily_totals"]["workout_count"], 2);

        // /api/v1/triage returns both M1 pairs and hearth-dedupe canonical triage items
        let triage_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/triage")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(triage_resp.status(), StatusCode::OK);
        let triage = read_json(triage_resp).await;
        assert!(triage["canonical_revision"].as_i64().unwrap_or(0) >= 1);
        assert!(triage["canonical_triage_items"].is_array());

        // 2. Pair a new device via authenticated /pair/init -> /pair/complete
        let init_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/devices/pair/init")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"device_name_hint":"Pixel Test"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(init_resp.status(), StatusCode::OK);
        let init_json = read_json(init_resp).await;
        let code = init_json["code"].as_str().unwrap().to_string();
        let vault_pub = init_json["vault_pubkey_x25519"].as_str().unwrap().to_string();

        let phone_kp = E2eeKeypair::generate();
        let comp_body = serde_json::json!({
            "code": code,
            "device_id": "pixel_test",
            "ecosystem": "android",
            "display_name": "Pixel Test",
            "watch_name": "Fitbit Air",
            "device_pubkey_x25519": phone_kp.public_hex()
        });
        let comp_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/devices/pair/complete")
                    .header("content-type", "application/json")
                    .body(Body::from(comp_body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(comp_resp.status(), StatusCode::OK);
        let comp_json = read_json(comp_resp).await;
        let device_token = comp_json["device_token"].as_str().unwrap().to_string();

        // Overwriting an active device_id with a new pairing code MUST return 409 Conflict!
        let init2 = read_json(
            app.clone()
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
                .unwrap(),
        )
        .await;
        let overwrite_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/devices/pair/complete")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "code": init2["code"].as_str().unwrap(),
                            "device_id": "pixel_test",
                            "ecosystem": "android",
                            "display_name": "Hijack Attempt",
                            "device_pubkey_x25519": E2eeKeypair::generate().public_hex()
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(overwrite_resp.status(), StatusCode::CONFLICT);

        // Relayed plaintext push MUST be rejected with 415 Unsupported Media Type!
        let push_req = PushBatchRequest {
            batch_id: "e2ee-batch-1".to_string(),
            pushed_at: "2026-12-30T21:00:00Z".to_string(),
            activity_samples: vec![],
            workouts: vec![PushWorkout {
                origin_record_id: "hc-e2ee-walk-1".to_string(),
                device_id: "fitbit_air".to_string(),
                raw_activity_type: "EXERCISE_TYPE_WALKING".to_string(),
                is_indoor: false,
                title: "Encrypted Walk".to_string(),
                start_time: "2026-12-30T20:45:00Z".to_string(),
                end_time: "2026-12-30T20:59:00Z".to_string(),
                start_zone_offset_sec: -21600,
                end_zone_offset_sec: -21600,
                elapsed_duration_sec: 840,
                active_duration_sec: 840,
                reported_distance_m: Some(1200.0),
                gps_distance_m: None,
                active_calories_kcal: None,
                total_calories_kcal: Some(85.0),
                avg_hr_bpm: Some(104.0),
                max_hr_bpm: Some(115.0),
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
        let relayed_plain = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/sync/push")
                    .header("authorization", format!("Bearer {device_token}"))
                    .header("content-type", "application/json")
                    .header("x-pulsebridge-relayed", "1")
                    .body(Body::from(serde_json::to_vec(&push_req).unwrap()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(relayed_plain.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);

        // Forged v2 envelope signed by a rogue key MUST fail authentication!
        let rogue_kp = E2eeKeypair::generate();
        let forged_env = seal_authenticated_envelope(
            &rogue_kp,
            &vault_pub,
            "pixel_test",
            "POST",
            "/api/v1/sync/push",
            &serde_json::to_vec(&push_req).unwrap(),
        )
        .unwrap();
        let forged_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/sync/push")
                    .header("authorization", format!("Bearer {device_token}"))
                    .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                    .header("x-pulsebridge-relayed", "1")
                    .body(Body::from(serde_json::to_string(&forged_env).unwrap()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(forged_resp.status(), StatusCode::BAD_REQUEST);

        // 3. Genuine sender-authenticated v2 E2EE push succeeds & returns Vault-authenticated v2 response!
        let env = seal_authenticated_envelope(
            &phone_kp,
            &vault_pub,
            "pixel_test",
            "POST",
            "/api/v1/sync/push",
            &serde_json::to_vec(&push_req).unwrap(),
        )
        .unwrap();
        let push_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/sync/push")
                    .header("authorization", format!("Bearer {device_token}"))
                    .header("content-type", "application/vnd.pulsebridge.e2ee+json")
                    .header("x-pulsebridge-relayed", "1")
                    .body(Body::from(serde_json::to_string(&env).unwrap()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(push_resp.status(), StatusCode::OK);
        let resp_env: pulsebridge_core::e2ee::E2eeEnvelope =
            serde_json::from_value(read_json(push_resp).await).unwrap();
        let plain =
            open_authenticated_envelope(&phone_kp, &vault_pub, "POST", "/api/v1/sync/push", &resp_env)
                .unwrap();
        let parsed: serde_json::Value = serde_json::from_slice(&plain).unwrap();
        assert_eq!(parsed["accepted_workouts"], 1);

        // 4. Revoke device -> subsequent pull MUST be forbidden (403)!
        let rev_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/devices/pixel_test/revoke")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(rev_resp.status(), StatusCode::OK);

        let blocked = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/sync/pull?after_seq=0")
                    .header("authorization", format!("Bearer {device_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(blocked.status(), StatusCode::FORBIDDEN);
        let _ = Ecosystem::Android;
    }

    #[tokio::test]
    async fn overview_date_window_handles_mixed_rfc3339_offsets_and_exact_boundaries() {
        let key = MasterKey::from_bytes([0x55u8; 32]);
        let db = Database::open_in_memory(&key).unwrap();
        // Insert three distance_walk_run_m intervals with mixed RFC3339 representations:
        // 1. Exact inclusive start with `+00:00`: 2026-12-30T06:00:00+00:00 (MUST be included: 400m)
        // 2. Offset-equivalent time in CST (`-06:00`): 2026-12-30T01:00:00-06:00 = 07:00Z (MUST be included: 600m)
        // 3. Exact exclusive end with `+00:00`: 2026-12-31T06:00:00+00:00 (MUST be excluded: 999m)
        db.conn()
            .execute(
                "INSERT INTO canonical_intervals (
                    id, metric_type, start_time, end_time, policy_version,
                    winning_ecosystem, winning_device_id, int_value, real_value,
                    is_estimated, coverage_ios, coverage_android, export_ios, export_android, updated_at
                 ) VALUES
                   ('iv1','distance_walk_run_m','2026-12-30T06:00:00+00:00','2026-12-30T06:10:00+00:00',2,'ios','apple_watch_ultra_3',NULL,400.0,0,1,0,'none','gap_fill','2026-12-30T06:10:00Z'),
                   ('iv2','distance_walk_run_m','2026-12-30T01:00:00-06:00','2026-12-30T01:10:00-06:00',2,'ios','apple_watch_ultra_3',NULL,600.0,0,1,0,'none','gap_fill','2026-12-30T07:10:00Z'),
                   ('iv3','distance_walk_run_m','2026-12-31T06:00:00+00:00','2026-12-31T06:10:00+00:00',2,'ios','apple_watch_ultra_3',NULL,999.0,0,1,0,'none','gap_fill','2026-12-31T06:10:00Z')",
                [],
            )
            .unwrap();
        // Also verify /api/v1/audit uses temporal julianday comparison across +00:00, -06:00, and Z!
        db.conn()
            .execute(
                "INSERT INTO raw_activity_samples (
                    id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                    start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                    int_value, real_value, recording_method, source_revision, is_deleted, ingested_at
                 ) VALUES
                   ('s1','ios','o1','apple_watch_ultra_3','watch','steps','2026-12-30T16:15:00+00:00','2026-12-30T16:16:00+00:00',-21600,-21600,82,NULL,'automatically_recorded',1,0,'2026-12-30T16:16:00Z'),
                   ('s2','android','o2','fitbit_air','watch','steps','2026-12-30T10:16:00-06:00','2026-12-30T10:17:00-06:00',-21600,-21600,79,NULL,'automatically_recorded',1,0,'2026-12-30T16:17:00Z'),
                   ('s3','ios','o3','apple_watch_ultra_3','watch','steps','2026-12-30T16:29:00Z','2026-12-30T16:30:00Z',-21600,-21600,84,NULL,'automatically_recorded',1,0,'2026-12-30T16:30:00Z')",
                [],
            )
            .unwrap();
        let state = AppState::new(db, &key, None, None, false).unwrap();
        let owner_tok = state.owner_token.clone();
        let app = build_router(state);

        let ov = read_json(
            app.clone()
                .oneshot(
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
        // Exact 400m + 600m = 1.0 km (NOT 2.0 km and NOT 0.0 km!)
        assert_eq!(ov["unified"]["distance_km"], 1.0);

        let aud = read_json(
            app.oneshot(
                Request::builder()
                    .uri("/api/v1/audit")
                    .header("authorization", format!("Bearer {owner_tok}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap(),
        )
        .await;
        assert_eq!(aud["date"], "2026-12-30");
        assert_eq!(aud["raw_dual_minutes"].as_array().unwrap().len(), 3);
    }

    #[tokio::test]
    async fn audit_selects_minute_readings_for_the_requested_reporting_day() {
        let key = MasterKey::from_bytes([0x55u8; 32]);
        let db = Database::open_in_memory(&key).unwrap();
        let insert = |id: &str, start: &str, minutes: i64, deleted: bool| {
            let end = chrono::DateTime::parse_from_rfc3339(start).unwrap()
                + chrono::Duration::minutes(minutes);
            db.conn()
                .execute(
                    "INSERT INTO raw_activity_samples (
                        id, ecosystem, origin_record_id, device_id, device_tier, metric_type,
                        start_time, end_time, start_zone_offset_sec, end_zone_offset_sec,
                        int_value, recording_method, source_revision, is_deleted, ingested_at
                     ) VALUES (?1,'ios',?1,'watch','watch','steps',?2,?3,-21600,-21600,
                               42,'automatically_recorded',1,?4,?3)",
                    rusqlite::params![id, start, end.to_rfc3339(), deleted],
                )
                .unwrap();
        };
        insert("before", "2027-01-01T05:59:00Z", 1, false);
        insert("first", "2027-01-01T00:00:00-06:00", 1, false);
        // Apple Health sends quantity samples as real values.
        db.conn()
            .execute(
                "UPDATE raw_activity_samples SET int_value=NULL, real_value=92.0 WHERE id='first'",
                [],
            )
            .unwrap();
        insert("aggregate", "2027-01-01T07:00:00Z", 120, false);
        insert("deleted", "2027-01-01T08:00:00Z", 1, true);
        insert("last", "2027-01-02T05:59:00+00:00", 1, false);
        insert("after", "2027-01-02T06:00:00Z", 1, false);
        let state = AppState::new(db, &key, None, None, false).unwrap();
        let owner = state.owner_token.clone();
        let app = build_router(state);
        let audit = |date: &str| {
            app.clone().oneshot(
                Request::builder()
                    .uri(format!("/api/v1/audit?date={date}"))
                    .header("authorization", format!("Bearer {owner}"))
                    .body(Body::empty())
                    .unwrap(),
            )
        };
        // Both requests are pending together. Only reports for the same day can share a result.
        let (result, empty) = tokio::join!(audit("2027-01-01"), audit("2027-01-03"));
        let result = read_json(result.unwrap()).await;
        let rows = result["raw_dual_minutes"].as_array().unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0]["steps"], 92);
        assert_eq!(rows[1]["steps"], 42);
        assert_eq!(rows[0]["start_time"], "2027-01-01T00:00:00-06:00");
        assert_eq!(rows[1]["start_time"], "2027-01-02T05:59:00+00:00");
        assert_eq!(result["date"], "2027-01-01");
        let empty = read_json(empty.unwrap()).await;
        assert_eq!(empty["date"], "2027-01-03");
        assert_eq!(empty["raw_dual_minutes"], serde_json::json!([]));
        assert_eq!(
            audit("2027-02-30").await.unwrap().status(),
            StatusCode::BAD_REQUEST
        );
    }
}
