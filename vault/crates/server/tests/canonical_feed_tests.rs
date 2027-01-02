use axum::body::Body;
use axum::http::{header, Method, Request, StatusCode};
use chrono::{Duration, NaiveDate};
use hearth_dedupe::{
    Ecosystem as DedupeEcosystem, RecordKey, SleepStageKind, SleepStageSegment, TriageAction,
    TriageStatus,
};
use http_body_util::BodyExt;
use pulsebridge_core::canonical_triage::{
    CanonicalActivityIngestItem, CanonicalBodyIngestItem, CanonicalFeedResponse,
    CanonicalHealthIngestRequest, CanonicalHealthIngestResponse, CanonicalHeartRateIngestItem,
    CanonicalHrvIngestItem, CanonicalRhrIngestItem, CanonicalSleepIngestItem,
    CanonicalTrendsResponse, CanonicalTriageConflictStatus, CanonicalTriageResolutionChoice,
    CanonicalTriageSubmitOutcome, CanonicalTriageSubmitRequest, CanonicalTriageSubmitResponse,
    CanonicalVitalIngestItem, ResolveCanonicalTriageConflictRequest,
    ResolveCanonicalTriageConflictResponse,
};
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, seal_envelope, sha256_hex,
    E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::health_read_set::HealthReadType;
use pulsebridge_core::health_read_set_store::{
    CanonicalDebugHealthInventoryResponse, CanonicalHealthHrvResponse, CanonicalHealthRhrResponse,
    CanonicalHealthSleepResponse,
};
use pulsebridge_core::health_summary::{
    ReadinessStatus, HRV_METHOD_RMSSD, HRV_METHOD_SDNN, REASON_HRV_BASELINE_INSUFFICIENT,
    REASON_HRV_MISSING, REASON_RHR_BASELINE_INSUFFICIENT, REASON_RHR_MISSING,
    REASON_SLEEP_BASELINE_INSUFFICIENT, REASON_SLEEP_MISSING,
};
use pulsebridge_core::types::{DeviceTier, MetricType, RouteStatus};
use pulsebridge_core::{VaultHrvComponentScore, VaultReadinessComponents};
use pulsebridge_reconcile::engine::{PushActivitySample, PushBatchRequest, PushWorkout};
use pulsebridge_server::{build_router, AppState};
use rusqlite::params;
use serde::de::DeserializeOwned;
use serde::Serialize;
use tower::ServiceExt;

const E2EE_CT: &str = "application/vnd.pulsebridge.e2ee+json";

struct EnrolledPhone {
    device_id: String,
    token: String,
    keypair: E2eeKeypair,
}

async fn read_json_value(resp: axum::response::Response) -> serde_json::Value {
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    serde_json::from_slice(&bytes).unwrap()
}

async fn enroll_phone(
    app: &axum::Router,
    owner_token: &str,
    device_id: &str,
    ecosystem: &str,
    display_name: &str,
    watch_name: &str,
) -> (EnrolledPhone, String) {
    let init_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/init")
                .header(header::AUTHORIZATION, format!("Bearer {owner_token}"))
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({ "device_name_hint": display_name }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(init_resp.status(), StatusCode::OK);
    let init_json = read_json_value(init_resp).await;
    let code = init_json["code"].as_str().unwrap().to_string();
    let vault_pub = init_json["vault_pubkey_x25519"]
        .as_str()
        .unwrap()
        .to_string();

    let keypair = E2eeKeypair::generate();
    let comp_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pair/complete")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "code": code,
                        "device_id": device_id,
                        "ecosystem": ecosystem,
                        "display_name": display_name,
                        "watch_name": watch_name,
                        "device_pubkey_x25519": keypair.public_hex(),
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(comp_resp.status(), StatusCode::OK);
    let comp_json = read_json_value(comp_resp).await;
    let token = comp_json["device_token"].as_str().unwrap().to_string();

    (
        EnrolledPhone {
            device_id: device_id.to_string(),
            token,
            keypair,
        },
        vault_pub,
    )
}

async fn e2ee_post<Req: Serialize, Resp: DeserializeOwned>(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    path: &str,
    payload: &Req,
) -> (StatusCode, Resp) {
    let env = seal_authenticated_envelope(
        &phone.keypair,
        vault_pub,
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
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(serde_json::to_string(&env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let ct = resp
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_string();
    assert!(
        ct.starts_with(E2EE_CT),
        "expected E2EE content-type on {path}, got '{ct}' (status {status})"
    );
    let resp_env: E2eeEnvelope = serde_json::from_value(read_json_value(resp).await).unwrap();
    assert_eq!(resp_env.version, 2);
    let plain =
        open_authenticated_envelope(&phone.keypair, vault_pub, "POST", path, &resp_env).unwrap();
    let parsed: Resp = serde_json::from_slice(&plain).unwrap();
    (status, parsed)
}

async fn e2ee_get_canonical_feed_raw(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    query: &str,
) -> (E2eeEnvelope, serde_json::Value) {
    let uri = if query.is_empty() {
        "/api/v1/sync/canonical/feed".to_string()
    } else {
        format!("/api/v1/sync/canonical/feed?{query}")
    };
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(&uri)
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK);
    let ct = resp
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    assert!(
        ct.starts_with(E2EE_CT),
        "GET /api/v1/sync/canonical/feed MUST always return E2EE v2, got '{ct}'"
    );
    let env: E2eeEnvelope = serde_json::from_value(read_json_value(resp).await).unwrap();
    assert_eq!(env.version, 2);
    let plain = open_authenticated_envelope(
        &phone.keypair,
        vault_pub,
        "GET",
        "/api/v1/sync/canonical/feed",
        &env,
    )
    .unwrap();
    let val: serde_json::Value = serde_json::from_slice(&plain).unwrap();
    (env, val)
}

async fn e2ee_get_canonical_feed(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    query: &str,
) -> (E2eeEnvelope, CanonicalFeedResponse) {
    let (env, val) = e2ee_get_canonical_feed_raw(app, phone, vault_pub, query).await;
    let feed: CanonicalFeedResponse = serde_json::from_value(val).unwrap();
    (env, feed)
}

async fn e2ee_get_canonical_trends_raw(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    query: &str,
) -> (E2eeEnvelope, serde_json::Value) {
    let uri = if query.is_empty() {
        "/api/v1/sync/canonical/trends".to_string()
    } else {
        format!("/api/v1/sync/canonical/trends?{query}")
    };
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(&uri)
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header("x-pulsebridge-e2ee", "1")
                .header(header::ACCEPT, E2EE_CT)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK);
    assert_eq!(
        resp.headers()
            .get(header::CACHE_CONTROL)
            .and_then(|v| v.to_str().ok()),
        Some("no-store")
    );
    let ct = resp
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    assert!(
        ct.starts_with(E2EE_CT),
        "GET /api/v1/sync/canonical/trends MUST always return E2EE v2, got '{ct}'"
    );
    let env: E2eeEnvelope = serde_json::from_value(read_json_value(resp).await).unwrap();
    assert_eq!(env.version, 2);
    let plain = open_authenticated_envelope(
        &phone.keypair,
        vault_pub,
        "GET",
        "/api/v1/sync/canonical/trends",
        &env,
    )
    .unwrap();
    let val: serde_json::Value = serde_json::from_slice(&plain).unwrap();
    (env, val)
}

async fn e2ee_get_canonical_trends(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    query: &str,
) -> (E2eeEnvelope, CanonicalTrendsResponse) {
    let (env, val) = e2ee_get_canonical_trends_raw(app, phone, vault_pub, query).await;
    let trends: CanonicalTrendsResponse = serde_json::from_value(val).unwrap();
    (env, trends)
}

fn day_ts_ms(date: NaiveDate, hour: u32) -> i64 {
    date.and_hms_opt(hour, 0, 0)
        .unwrap()
        .and_utc()
        .timestamp_millis()
}

#[tokio::test]
async fn two_phones_receive_identical_e2ee_canonical_workouts_health_summary_and_triage() {
    let key = MasterKey::from_bytes([0x61; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    db.conn()
        .execute(
            "INSERT INTO policy_versions (primary_watch_id, effective_from, created_at, note)
             VALUES ('watch_ios_1', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'Primary watch')",
            [],
        )
        .unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let db_handle = state.db.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "phone_ios_1",
        "ios",
        "Synthetic iPhone",
        "Watch iOS",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_tok,
        "phone_and_1",
        "android",
        "Synthetic Android",
        "Watch Android",
    )
    .await;

    let target = NaiveDate::from_ymd_opt(2026, 6, 29).unwrap();

    // 1. Both phones push overlapping multi-source run + overlapping passive steps via E2EE /api/v1/sync/push.
    let ios_push = PushBatchRequest {
        batch_id: "ios-batch-1".to_string(),
        pushed_at: "2026-06-29T18:00:00Z".to_string(),
        activity_samples: vec![
            PushActivitySample {
                origin_record_id: "hk-steps-1".to_string(),
                device_id: "watch_ios_1".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: "2026-06-29T08:00:00Z".to_string(),
                end_time: "2026-06-29T09:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: Some(6_000),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
            PushActivitySample {
                origin_record_id: "hk-dist-1".to_string(),
                device_id: "watch_ios_1".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::DistanceWalkRunM,
                start_time: "2026-06-29T08:00:00Z".to_string(),
                end_time: "2026-06-29T09:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: None,
                real_value: Some(8_000.0),
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
        ],
        workouts: vec![PushWorkout {
            origin_record_id: "hk-run-1".to_string(),
            device_id: "watch_ios_1".to_string(),
            originating_app: Some("Workout App".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            raw_activity_type: "running".to_string(),
            is_indoor: false,
            title: "Morning Run".to_string(),
            start_time: "2026-06-29T07:00:00Z".to_string(),
            end_time: "2026-06-29T07:45:00Z".to_string(),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            elapsed_duration_sec: 2700,
            active_duration_sec: 2700,
            reported_distance_m: Some(8_000.0),
            gps_distance_m: None,
            active_calories_kcal: Some(540.0),
            total_calories_kcal: Some(610.0),
            avg_hr_bpm: Some(152.0),
            max_hr_bpm: Some(171.0),
            elevation_gain_m: Some(60.0),
            route_status: RouteStatus::Complete,
            route_revision: 1,
            source_revision: 1,
            hr_samples: vec![],
            gps_points: vec![],
            pause_intervals: vec![],
        }],
        deletions: vec![],
    };
    let (s1, _): (StatusCode, serde_json::Value) =
        e2ee_post(&app, &phone_ios, &vault_pub, "/api/v1/sync/push", &ios_push).await;
    assert_eq!(s1, StatusCode::OK);

    let and_push = PushBatchRequest {
        batch_id: "and-batch-1".to_string(),
        pushed_at: "2026-06-29T18:01:00Z".to_string(),
        activity_samples: vec![PushActivitySample {
            origin_record_id: "hc-steps-1".to_string(),
            device_id: "watch_and_1".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: "2026-06-29T08:00:00Z".to_string(),
            end_time: "2026-06-29T09:00:00Z".to_string(),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            tz_name: None,
            int_value: Some(5_900),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        }],
        workouts: vec![PushWorkout {
            origin_record_id: "hc-run-1".to_string(),
            device_id: "watch_and_1".to_string(),
            originating_app: Some("Tracker App".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
            is_indoor: false,
            title: "Morning Run".to_string(),
            start_time: "2026-06-29T06:58:00Z".to_string(),
            end_time: "2026-06-29T07:43:00Z".to_string(),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            elapsed_duration_sec: 2700,
            active_duration_sec: 2700,
            reported_distance_m: Some(8_050.0),
            gps_distance_m: None,
            active_calories_kcal: None,
            total_calories_kcal: Some(590.0),
            avg_hr_bpm: Some(150.0),
            max_hr_bpm: Some(168.0),
            elevation_gain_m: None,
            route_status: RouteStatus::None,
            route_revision: 0,
            source_revision: 1,
            hr_samples: vec![],
            gps_points: vec![],
            pause_intervals: vec![],
        }],
        deletions: vec![],
    };
    let (s2, _): (StatusCode, serde_json::Value) =
        e2ee_post(&app, &phone_and, &vault_pub, "/api/v1/sync/push", &and_push).await;
    assert_eq!(s2, StatusCode::OK);

    // At UTC-07 Android starts two minutes before midnight. The richer iOS
    // workout wins at midnight, but the bound must include both sources.
    let (_, before_health) =
        e2ee_get_canonical_feed(&app, &phone_and, &vault_pub, "tz_offset_minutes=-420").await;
    assert_eq!(before_health.canonical_workouts.len(), 1);
    assert_eq!(
        before_health.canonical_workouts[0].start_ms,
        day_ts_ms(target, 7)
    );
    assert_eq!(before_health.earliest_history_date, target.pred_opt());

    // 2. Both phones ingest read-only sleep, HRV (SDNN on iOS watch, RMSSD on Android watch — Criterion 30),
    //    and RHR across 28 baseline days + target day via mandatory E2EE POST /api/v1/sync/canonical/health!
    let mut ios_hrv = Vec::new();
    let mut ios_rhr = Vec::new();
    let mut and_hrv = Vec::new();
    for offset in 0..=28 {
        let d = target - Duration::days(offset);
        let ds = d.format("%Y-%m-%d").to_string();
        let ts = day_ts_ms(d, 6);
        ios_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("hk-hrv-{offset}"),
            device_id: Some("watch_ios_1".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: ts,
            value_ms: if offset == 0 { 66.0 } else { 60.0 },
            source_revision: Some(1),
            is_deleted: false,
        });
        ios_rhr.push(CanonicalRhrIngestItem {
            origin_record_id: format!("hk-rhr-{offset}"),
            device_id: Some("watch_ios_1".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            recorded_date: ds.clone(),
            recorded_at_ms: ts,
            bpm: if offset == 0 { 57.0 } else { 60.0 },
            source_revision: Some(1),
            is_deleted: false,
        });
        and_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("hc-hrv-{offset}"),
            device_id: Some("watch_and_1".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Tracker".to_string()),
            method: HRV_METHOD_RMSSD.to_string(),
            recorded_date: ds,
            recorded_at_ms: ts,
            value_ms: 88.0,
            source_revision: Some(1),
            is_deleted: false,
        });
    }

    // Seed target day's sleep + 7 prior baseline days so sleep meets the 7-day minimum for Ready readiness.
    let mut ios_sleep = Vec::new();
    for offset in 0..=7 {
        let d = target - Duration::days(offset);
        let sleep_start = day_ts_ms(d - Duration::days(1), 22);
        let sleep_end = sleep_start + 8 * 3_600_000;
        ios_sleep.push(CanonicalSleepIngestItem {
            origin_record_id: if offset == 0 {
                "hk-sleep-today".to_string()
            } else {
                format!("hk-sleep-prior-{offset}")
            },
            device_id: Some("watch_ios_1".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            start_ms: sleep_start,
            end_ms: sleep_end,
            asleep_duration_ms: 25_920_000, // 7.2h -> sleep score 90.0
            in_bed_duration_ms: Some(28_800_000), // 8.0h -> efficiency 0.90
            stages: vec![
                SleepStageSegment {
                    start_ms: sleep_start,
                    end_ms: sleep_start + 7_200_000,
                    stage: SleepStageKind::Deep,
                },
                SleepStageSegment {
                    start_ms: sleep_start + 7_200_000,
                    end_ms: sleep_end,
                    stage: SleepStageKind::Core,
                },
            ],
            source_revision: Some(1),
            is_deleted: false,
            ..Default::default()
        });
    }
    let ios_health_req = CanonicalHealthIngestRequest {
        batch_id: Some("ios-health-1".to_string()),
        sleep_sessions: ios_sleep,
        hrv_samples: ios_hrv,
        rhr_samples: ios_rhr,
        ..Default::default()
    };
    let (sh1, h_resp_1): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &ios_health_req,
    )
    .await;
    assert_eq!(sh1, StatusCode::OK);
    assert!(h_resp_1.read_only_health);
    assert_eq!(h_resp_1.accepted_sleep, 8);
    assert_eq!(h_resp_1.accepted_hrv, 29);
    assert_eq!(h_resp_1.accepted_rhr, 29);
    assert_eq!(h_resp_1.ignored_stale, 0);
    assert_eq!(h_resp_1.blocked_tombstoned, 0);

    let and_health_req = CanonicalHealthIngestRequest {
        batch_id: Some("and-health-1".to_string()),
        sleep_sessions: vec![],
        hrv_samples: and_hrv,
        rhr_samples: vec![],
        ..Default::default()
    };
    let (sh2, h_resp_2): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &and_health_req,
    )
    .await;
    assert_eq!(sh2, StatusCode::OK);
    assert!(h_resp_2.read_only_health);
    assert_eq!(h_resp_2.accepted_hrv, 29);

    // 3. Both phones fetch GET /api/v1/sync/canonical/feed -> decrypt with their own keypairs.
    let (env_ios, feed_ios) =
        e2ee_get_canonical_feed(&app, &phone_ios, &vault_pub, "date=2026-06-29").await;
    let (env_and, feed_and) =
        e2ee_get_canonical_feed(&app, &phone_and, &vault_pub, "date=2026-06-29").await;

    // Cross-phone decryption MUST fail (each envelope is encrypted for its own enrolled device!).
    assert!(open_authenticated_envelope(
        &phone_and.keypair,
        &vault_pub,
        "GET",
        "/api/v1/sync/canonical/feed",
        &env_ios,
    )
    .is_err());
    assert!(open_authenticated_envelope(
        &phone_ios.keypair,
        &vault_pub,
        "GET",
        "/api/v1/sync/canonical/feed",
        &env_and,
    )
    .is_err());

    // Decrypted canonical payloads MUST be identical for both phones!
    assert_eq!(
        serde_json::to_value(&feed_ios).unwrap(),
        serde_json::to_value(&feed_and).unwrap()
    );
    assert!(feed_ios.read_only_health);
    assert_eq!(
        feed_ios.earliest_history_date,
        Some(target - Duration::days(28))
    );
    assert_eq!(feed_ios.canonical_workouts.len(), 1);
    assert_eq!(feed_ios.canonical_workouts[0].source_keys.len(), 2);

    // Verify Criterion 28 & 30 health summary inside canonical feed:
    // HRV: watch_ios_1 (sdnn) = 66 vs baseline 60 => 85.0
    // RHR: watch_ios_1 = 57 vs baseline 60 => 85.0
    // Sleep: 7.2h / 8.0h => 90.0
    // Readiness = 0.4*85 + 0.3*85 + 0.3*90 = 86.5
    assert_eq!(
        feed_ios.health_summary.readiness.status,
        ReadinessStatus::Ready
    );
    assert!(feed_ios.health_summary.readiness.is_estimate);
    assert!(
        (feed_ios.health_summary.readiness.score.unwrap() - 86.5).abs() < 1e-6,
        "unexpected readiness: {:?}",
        feed_ios.health_summary.readiness.score
    );
    // Criterion 30: two strictly separate HRV baselines (sdnn on watch_ios_1 vs rmssd on watch_and_1)
    assert_eq!(feed_ios.health_summary.hrv.baselines.len(), 2);
    let sdnn_b = feed_ios
        .health_summary
        .hrv
        .baselines
        .iter()
        .find(|b| b.method == "sdnn" && b.device_id == "watch_ios_1")
        .unwrap();
    let rmssd_b = feed_ios
        .health_summary
        .hrv
        .baselines
        .iter()
        .find(|b| b.method == "rmssd" && b.device_id == "watch_and_1")
        .unwrap();
    assert!((sdnn_b.baseline_median_ms.unwrap() - 60.0).abs() < 1e-6);
    assert!((rmssd_b.baseline_median_ms.unwrap() - 88.0).abs() < 1e-6);

    // Precomputed VaultReadinessComponents delivered identically to both phones:
    // HRV scores are separated strictly per (device_id, method) and sorted by (device_id, method).
    let rc_ios: &VaultReadinessComponents = &feed_ios.health_summary.readiness_components;
    let rc_and: &VaultReadinessComponents = &feed_and.health_summary.readiness_components;
    assert_eq!(rc_ios, rc_and);
    assert!(rc_ios.is_estimate);
    assert_eq!(rc_ios.resting_score, Some(85));
    assert!((rc_ios.resting_raw_score.unwrap() - 85.0).abs() < 1e-6);
    assert_eq!(rc_ios.resting_baseline_days, 28);
    assert_eq!(
        rc_ios.resting_source_device_id.as_deref(),
        Some("watch_ios_1")
    );
    assert_eq!(rc_ios.sleep_score, Some(90));
    assert!((rc_ios.sleep_raw_score.unwrap() - 90.0).abs() < 1e-6);
    assert_eq!(rc_ios.hrv_scores.len(), 2);
    assert_eq!(
        rc_ios.hrv_scores[0],
        VaultHrvComponentScore {
            device_id: "watch_and_1".to_string(),
            method: HRV_METHOD_RMSSD.to_string(),
            score: 75,
            raw_score: 75.0,
            baseline_days: 28,
            baseline_ms: 88.0,
            last_night_ms: 88.0,
        }
    );
    assert_eq!(
        rc_ios.hrv_scores[1],
        VaultHrvComponentScore {
            device_id: "watch_ios_1".to_string(),
            method: HRV_METHOD_SDNN.to_string(),
            score: 85,
            raw_score: 85.0,
            baseline_days: 28,
            baseline_ms: 60.0,
            last_night_ms: 66.0,
        }
    );

    // Daily activity: watch_ios_1 won overlapping steps (6000, NOT 11900!)
    assert_eq!(feed_ios.health_summary.daily_activity.steps, Some(6_000));
    assert!(
        !feed_ios
            .health_summary
            .daily_activity
            .may_include_duplicates
    );
    // Strain: 45m * 5/5 + 6000/1000 = 51.0
    assert!((feed_ios.health_summary.strain.daily_load.unwrap() - 51.0).abs() < 1e-6);

    // Verify 0 outbound health writes (`sync_outbox` remains completely empty).
    let outbox_count: i64 = db_handle
        .lock()
        .unwrap()
        .conn()
        .query_row("SELECT count(*) FROM sync_outbox", [], |r| r.get(0))
        .unwrap();
    assert_eq!(outbox_count, 0);
}

#[tokio::test]
async fn both_phones_page_a_year_of_merged_history_after_replayed_backfills() {
    let key = MasterKey::from_bytes([0x62; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner = state.owner_token.clone();
    let db = state.db.clone();
    let app = build_router(state);
    let (apple, vault_pub) =
        enroll_phone(&app, &owner, "history-ios", "ios", "iOS", "Watch A").await;
    let (android, _) = enroll_phone(
        &app,
        &owner,
        "history-android",
        "android",
        "Android",
        "Watch B",
    )
    .await;
    let (_, empty) = e2ee_get_canonical_feed_raw(&app, &android, &vault_pub, "").await;
    assert_eq!(
        empty.get("earliest_history_date"),
        Some(&serde_json::Value::Null)
    );

    let first = NaiveDate::from_ymd_opt(2025, 1, 1).unwrap();
    let last = first + Duration::days(364);
    // Upload the recent week first. Identical origin IDs across ecosystems are distinct
    // records, but the longer Android sleep wins each of the seven overlaps.
    for (phone, days, hours) in [(&android, 7, 8), (&apple, 365, 7)] {
        let mut request = CanonicalHealthIngestRequest::default();
        for offset in 0..days {
            let date = last - Duration::days(offset);
            let end_ms = day_ts_ms(date, 6);
            request.sleep_sessions.push(CanonicalSleepIngestItem {
                origin_record_id: format!("night-{date}"),
                start_ms: end_ms - 8 * 3_600_000,
                end_ms,
                asleep_duration_ms: hours * 3_600_000,
                ..Default::default()
            });
        }
        for attempt in 0..2 {
            request.batch_id = Some(format!("{}-{attempt}", phone.device_id));
            let (status, _): (_, CanonicalHealthIngestResponse) = e2ee_post(
                &app,
                phone,
                &vault_pub,
                "/api/v1/sync/canonical/health",
                &request,
            )
            .await;
            assert_eq!(status, StatusCode::OK);
        }
    }
    let stored: i64 = db
        .lock()
        .unwrap()
        .conn()
        .query_row(
            "SELECT COUNT(*) FROM raw_sleep_sessions WHERE is_deleted = 0",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(stored, 365 + 7);

    for phone in [&apple, &android] {
        let (_, feed) =
            e2ee_get_canonical_feed_raw(&app, phone, &vault_pub, "date=2025-12-31").await;
        assert_eq!(feed["earliest_history_date"], "2025-01-01");
        let (_, west) =
            e2ee_get_canonical_feed(&app, phone, &vault_pub, "tz_offset_minutes=-420").await;
        assert_eq!(west.earliest_history_date, first.pred_opt());
    }

    // Walk backwards in bounded pages. The final five-day page is entirely outside
    // the newest 90 days and must still contain every wake day.
    let mut through = last;
    while through >= first {
        let from = first.max(through - Duration::days(89));
        let query = format!("from={from}&through={through}");
        let sleep_path = "/api/v1/sync/canonical/health/sleep";
        let (_, trends) = e2ee_get_canonical_trends(&app, &apple, &vault_pub, &query).await;
        let (_, android_trends) =
            e2ee_get_canonical_trends(&app, &android, &vault_pub, &query).await;
        let (_, sleep) = e2ee_get_typed::<CanonicalHealthSleepResponse>(
            &app, &apple, &vault_pub, sleep_path, &query,
        )
        .await;
        let (_, android_sleep) = e2ee_get_typed::<CanonicalHealthSleepResponse>(
            &app, &android, &vault_pub, sleep_path, &query,
        )
        .await;
        assert_eq!(trends, android_trends);
        assert_eq!(sleep, android_sleep);
        assert_eq!(trends.days.len(), (through - from).num_days() as usize + 1);
        assert_eq!(sleep.days.len(), trends.days.len());
        for (index, (day, night)) in trends.days.iter().zip(&sleep.days).enumerate() {
            let date = from + Duration::days(index as i64);
            let minutes = if (last - date).num_days() < 7 {
                480
            } else {
                420
            };
            assert_eq!(day.date, date);
            assert_eq!(night.date, date);
            assert_eq!(day.sleep_minutes, Some(minutes));
            assert_eq!(
                night.main_sleep.as_ref().unwrap().asleep_duration_ms,
                i64::from(minutes) * 60_000
            );
            assert!(night.naps.is_empty());
        }
        through = from.pred_opt().unwrap();
    }
}

#[tokio::test]
async fn canonical_feed_enforces_mandatory_e2ee_rejects_dashboard_owner_auth_revoked_and_missing_pubkey(
) {
    let key = MasterKey::from_bytes([0x62; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let db_handle = state.db.clone();
    let app = build_router(state);

    let (phone, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "phone_sec_1",
        "ios",
        "Security Test Phone",
        "Watch",
    )
    .await;

    // 1. Reject x-pulsebridge-owner-token even alongside a valid device Bearer token!
    let owner_hdr_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/canonical/feed")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header("x-pulsebridge-owner-token", &owner_tok)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_hdr_resp.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(owner_hdr_resp).await["code"],
        "dashboard_path_forbidden"
    );

    // 2. Reject owner token passed as Authorization: Bearer!
    let owner_bearer_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/canonical/feed")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_bearer_resp.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(owner_bearer_resp).await["code"],
        "dashboard_path_forbidden"
    );

    // 3. Reject plaintext POST on LAN (no relay header!) with 415 e2ee_required.
    let plain_post = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/canonical/health")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    r#"{"sleep_sessions":[],"hrv_samples":[],"rhr_samples":[]}"#,
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(plain_post.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);
    assert_eq!(read_json_value(plain_post).await["code"], "e2ee_required");

    // 4. Reject v1 unauthenticated envelope (v2 sender-authenticated E2EE is mandatory).
    let v1_env = seal_envelope(
        &vault_pub,
        &phone.device_id,
        "POST",
        "/api/v1/sync/canonical/health",
        b"{}",
    )
    .unwrap();
    let v1_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/canonical/health")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .body(Body::from(serde_json::to_string(&v1_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(v1_resp.status(), StatusCode::BAD_REQUEST);
    assert_eq!(read_json_value(v1_resp).await["code"], "e2ee_v2_required");

    // 5. Reject forged v2 envelope signed by a rogue keypair.
    let rogue_kp = E2eeKeypair::generate();
    let forged_env = seal_authenticated_envelope(
        &rogue_kp,
        &vault_pub,
        &phone.device_id,
        "POST",
        "/api/v1/sync/canonical/health",
        b"{}",
    )
    .unwrap();
    let forged_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/canonical/health")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .body(Body::from(serde_json::to_string(&forged_env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(forged_resp.status(), StatusCode::BAD_REQUEST);
    assert_eq!(
        read_json_value(forged_resp).await["code"],
        "e2ee_decrypt_failed"
    );

    // 6. Fail closed (403 missing_device_pubkey) if an enrolled device has no X25519 pubkey!
    let no_key_token = "tok_no_pubkey_device";
    {
        let db = db_handle.lock().unwrap();
        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, api_token_hash, e2ee_public_key_hex, created_at)
                 VALUES ('dev_no_key', 'ios', 'phone', 'Legacy No-Key Phone', ?1, NULL, '2026-06-29T00:00:00Z')",
                params![sha256_hex(no_key_token.as_bytes())],
            )
            .unwrap();
    }
    let no_key_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/canonical/feed")
                .header(header::AUTHORIZATION, format!("Bearer {no_key_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(no_key_resp.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(no_key_resp).await["code"],
        "missing_device_pubkey"
    );

    // 7. Revoked device is rejected with 403 device_revoked.
    let revoke_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(format!("/api/v1/devices/{}/revoke", phone.device_id))
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(revoke_resp.status(), StatusCode::OK);

    let revoked_feed = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/canonical/feed")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(revoked_feed.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(revoked_feed).await["code"],
        "device_revoked"
    );

    // 8. Canonical feed is NEVER mounted on owner/dashboard paths.
    let dash_path_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/canonical/feed")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(dash_path_resp.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn offline_triage_conflict_neither_decision_wins_and_both_phones_see_and_resolve_it() {
    let key = MasterKey::from_bytes([0x63; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let db_handle = state.db.clone();
    let app = build_router(state);

    let (phone_a, vault_pub) =
        enroll_phone(&app, &owner_tok, "phone_a_ios", "ios", "Phone A", "Watch A").await;
    let (phone_b, _) = enroll_phone(
        &app,
        &owner_tok,
        "phone_b_and",
        "android",
        "Phone B",
        "Watch B",
    )
    .await;

    // Seed two NeedsReview pairs (start times 20 minutes apart > 15m auto window, >50% overlap):
    // Pair 1: Morning Run (will experience concurrent offline triage conflict)
    // Pair 2: Evening Ride (unrelated decision that MUST survive surgical Undo of Pair 1!)
    let ios_push = PushBatchRequest {
        batch_id: "triage-ios-1".to_string(),
        pushed_at: "2026-06-29T20:00:00Z".to_string(),
        activity_samples: vec![],
        workouts: vec![
            PushWorkout {
                origin_record_id: "hk-triage-run-1".to_string(),
                device_id: "watch_a".to_string(),
                originating_app: Some("Workout App".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                raw_activity_type: "running".to_string(),
                is_indoor: false,
                title: "Morning Run".to_string(),
                start_time: "2026-06-29T07:00:00Z".to_string(),
                end_time: "2026-06-29T08:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                elapsed_duration_sec: 3600,
                active_duration_sec: 3600,
                reported_distance_m: Some(10_000.0),
                gps_distance_m: None,
                active_calories_kcal: Some(640.0),
                total_calories_kcal: Some(710.0),
                avg_hr_bpm: Some(152.0),
                max_hr_bpm: Some(170.0),
                elevation_gain_m: None,
                route_status: RouteStatus::None,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
            },
            PushWorkout {
                origin_record_id: "hk-triage-ride-2".to_string(),
                device_id: "watch_a".to_string(),
                originating_app: Some("Workout App".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                raw_activity_type: "cycling".to_string(),
                is_indoor: false,
                title: "Evening Ride".to_string(),
                start_time: "2026-06-29T17:00:00Z".to_string(),
                end_time: "2026-06-29T18:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                elapsed_duration_sec: 3600,
                active_duration_sec: 3600,
                reported_distance_m: Some(25_000.0),
                gps_distance_m: None,
                active_calories_kcal: Some(700.0),
                total_calories_kcal: Some(760.0),
                avg_hr_bpm: Some(140.0),
                max_hr_bpm: Some(160.0),
                elevation_gain_m: None,
                route_status: RouteStatus::None,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
            },
        ],
        deletions: vec![],
    };
    let (sp1, _): (StatusCode, serde_json::Value) =
        e2ee_post(&app, &phone_a, &vault_pub, "/api/v1/sync/push", &ios_push).await;
    assert_eq!(sp1, StatusCode::OK);

    let and_push = PushBatchRequest {
        batch_id: "triage-and-1".to_string(),
        pushed_at: "2026-06-29T20:01:00Z".to_string(),
        activity_samples: vec![],
        workouts: vec![
            PushWorkout {
                origin_record_id: "hc-triage-run-1".to_string(),
                device_id: "watch_b".to_string(),
                originating_app: Some("Tracker App".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                raw_activity_type: "EXERCISE_TYPE_RUNNING".to_string(),
                is_indoor: false,
                title: "Morning Run".to_string(),
                start_time: "2026-06-29T07:20:00Z".to_string(),
                end_time: "2026-06-29T08:20:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                elapsed_duration_sec: 3600,
                active_duration_sec: 3600,
                reported_distance_m: Some(9_900.0),
                gps_distance_m: None,
                active_calories_kcal: Some(620.0),
                total_calories_kcal: Some(690.0),
                avg_hr_bpm: Some(150.0),
                max_hr_bpm: Some(168.0),
                elevation_gain_m: None,
                route_status: RouteStatus::None,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
            },
            PushWorkout {
                origin_record_id: "hc-triage-ride-2".to_string(),
                device_id: "watch_b".to_string(),
                originating_app: Some("Tracker App".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                raw_activity_type: "EXERCISE_TYPE_BIKING".to_string(),
                is_indoor: false,
                title: "Evening Ride".to_string(),
                start_time: "2026-06-29T17:20:00Z".to_string(),
                end_time: "2026-06-29T18:20:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                elapsed_duration_sec: 3600,
                active_duration_sec: 3600,
                reported_distance_m: Some(24_800.0),
                gps_distance_m: None,
                active_calories_kcal: Some(690.0),
                total_calories_kcal: Some(750.0),
                avg_hr_bpm: Some(138.0),
                max_hr_bpm: Some(158.0),
                elevation_gain_m: None,
                route_status: RouteStatus::None,
                route_revision: 0,
                source_revision: 1,
                hr_samples: vec![],
                gps_points: vec![],
                pause_intervals: vec![],
            },
        ],
        deletions: vec![],
    };
    let (sp2, _): (StatusCode, serde_json::Value) =
        e2ee_post(&app, &phone_b, &vault_pub, "/api/v1/sync/push", &and_push).await;
    assert_eq!(sp2, StatusCode::OK);

    // Both phones sync at `base_rev`: 4 separate workouts, 2 unresolved triage items.
    let (_, initial_feed_a) =
        e2ee_get_canonical_feed(&app, &phone_a, &vault_pub, "date=2026-06-29").await;
    let (_, initial_feed_b) =
        e2ee_get_canonical_feed(&app, &phone_b, &vault_pub, "date=2026-06-29").await;
    assert_eq!(initial_feed_a.vault_revision, initial_feed_b.vault_revision);
    assert_eq!(initial_feed_a.canonical_workouts.len(), 4);
    assert_eq!(
        initial_feed_a
            .triage_items
            .iter()
            .filter(|t| t.status == TriageStatus::Unresolved)
            .count(),
        2
    );
    assert!(
        initial_feed_a
            .health_summary
            .daily_activity
            .may_include_duplicates
    );
    let base_rev = initial_feed_a.vault_revision;

    let k_run_ios = RecordKey::new(DedupeEcosystem::AppleHealth, "hk-triage-run-1");
    let k_run_and = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-triage-run-1");
    let k_ride_ios = RecordKey::new(DedupeEcosystem::AppleHealth, "hk-triage-ride-2");
    let k_ride_and = RecordKey::new(DedupeEcosystem::HealthConnect, "hc-triage-ride-2");

    // Phone A (offline at base_rev) submits Merge on Pair 1 -> tentatively applied.
    let (st_a1, resp_a1): (StatusCode, CanonicalTriageSubmitResponse) = e2ee_post(
        &app,
        &phone_a,
        &vault_pub,
        "/api/v1/sync/canonical/triage",
        &CanonicalTriageSubmitRequest {
            mutation_id: "phone-a-merge-run".to_string(),
            base_revision: base_rev,
            action: TriageAction::Merge {
                keys: vec![k_run_ios.clone(), k_run_and.clone()],
                manual_primary: None,
            },
            decided_at: Some("2026-06-29T20:10:00Z".to_string()),
        },
    )
    .await;
    assert_eq!(st_a1, StatusCode::OK);
    assert_eq!(resp_a1.outcome, CanonicalTriageSubmitOutcome::Applied);

    // Phone A also merges unrelated Pair 2!
    let (st_a2, resp_a2): (StatusCode, CanonicalTriageSubmitResponse) = e2ee_post(
        &app,
        &phone_a,
        &vault_pub,
        "/api/v1/sync/canonical/triage",
        &CanonicalTriageSubmitRequest {
            mutation_id: "phone-a-merge-ride".to_string(),
            base_revision: resp_a1.vault_revision,
            action: TriageAction::Merge {
                keys: vec![k_ride_ios.clone(), k_ride_and.clone()],
                manual_primary: None,
            },
            decided_at: Some("2026-06-29T20:11:00Z".to_string()),
        },
    )
    .await;
    assert_eq!(st_a2, StatusCode::OK);
    assert_eq!(resp_a2.outcome, CanonicalTriageSubmitOutcome::Applied);

    // Phone B (offline at base_rev!) submits KeepSeparate on Pair 1!
    let (st_b1, resp_b1): (StatusCode, CanonicalTriageSubmitResponse) = e2ee_post(
        &app,
        &phone_b,
        &vault_pub,
        "/api/v1/sync/canonical/triage",
        &CanonicalTriageSubmitRequest {
            mutation_id: "phone-b-keep-separate-run".to_string(),
            base_revision: base_rev,
            action: TriageAction::KeepSeparate {
                keys: vec![k_run_ios.clone(), k_run_and.clone()],
            },
            decided_at: Some("2026-06-29T20:12:00Z".to_string()),
        },
    )
    .await;
    assert_eq!(st_b1, StatusCode::OK);
    assert_eq!(
        resp_b1.outcome,
        CanonicalTriageSubmitOutcome::ConflictDetected
    );
    let conflict = resp_b1.conflict.expect("open conflict must be returned");
    assert_eq!(conflict.status, CanonicalTriageConflictStatus::Open);
    assert_eq!(conflict.proposal_a.device_id, "phone_a_ios");
    assert_eq!(conflict.proposal_b.device_id, "phone_b_and");

    // Verify NEITHER decision won automatically, and BOTH phones receive identical E2EE feeds
    // showing Pair 1 separate & unresolved in triage, Pair 2 still merged, and the open conflict!
    let (_, conflict_feed_a) =
        e2ee_get_canonical_feed(&app, &phone_a, &vault_pub, "date=2026-06-29").await;
    let (_, conflict_feed_b) =
        e2ee_get_canonical_feed(&app, &phone_b, &vault_pub, "date=2026-06-29").await;
    assert_eq!(
        serde_json::to_value(&conflict_feed_a).unwrap(),
        serde_json::to_value(&conflict_feed_b).unwrap()
    );
    assert_eq!(conflict_feed_a.canonical_workouts.len(), 3);
    assert_eq!(conflict_feed_a.triage_conflicts.len(), 1);
    assert_eq!(
        conflict_feed_a.triage_conflicts[0].status,
        CanonicalTriageConflictStatus::Open
    );
    let unresolved_now: Vec<_> = conflict_feed_a
        .triage_items
        .iter()
        .filter(|t| t.status == TriageStatus::Unresolved)
        .collect();
    assert_eq!(unresolved_now.len(), 1);
    assert!(unresolved_now[0].record_keys.contains(&k_run_ios));
    assert!(unresolved_now[0].record_keys.contains(&k_run_and));

    // Explicitly resolve on Phone B with `apply_second` (`KeepSeparate`).
    let resolve_path = format!(
        "/api/v1/sync/canonical/triage/conflicts/{}/resolve",
        conflict.conflict_id
    );
    let (st_res, res_resp): (StatusCode, ResolveCanonicalTriageConflictResponse) = e2ee_post(
        &app,
        &phone_b,
        &vault_pub,
        &resolve_path,
        &ResolveCanonicalTriageConflictRequest {
            mutation_id: Some("resolve-b-1".to_string()),
            choice: CanonicalTriageResolutionChoice::ApplySecond,
            decided_at: Some("2026-06-29T20:15:00Z".to_string()),
        },
    )
    .await;
    assert_eq!(st_res, StatusCode::OK);
    assert_eq!(
        res_resp.conflict.status,
        CanonicalTriageConflictStatus::ResolvedSecond
    );

    // Both phones now see identical settled state: Pair 1 explicitly kept separate (0 unresolved triage),
    // Pair 2 still merged, conflict resolved_second, original records untouched, 0 outbound writes!
    let (_, final_feed_a) =
        e2ee_get_canonical_feed(&app, &phone_a, &vault_pub, "date=2026-06-29").await;
    let (_, final_feed_b) =
        e2ee_get_canonical_feed(&app, &phone_b, &vault_pub, "date=2026-06-29").await;
    assert_eq!(
        serde_json::to_value(&final_feed_a).unwrap(),
        serde_json::to_value(&final_feed_b).unwrap()
    );
    assert_eq!(final_feed_a.canonical_workouts.len(), 3);
    assert_eq!(
        final_feed_a
            .triage_items
            .iter()
            .filter(|t| t.status == TriageStatus::Unresolved)
            .count(),
        0
    );
    assert!(
        !final_feed_a
            .health_summary
            .daily_activity
            .may_include_duplicates
    );
    assert_eq!(
        final_feed_a.triage_conflicts[0].status,
        CanonicalTriageConflictStatus::ResolvedSecond
    );

    let (raw_count, outbox_count): (i64, i64) = {
        let db = db_handle.lock().unwrap();
        let raw = db
            .conn()
            .query_row(
                "SELECT count(*) FROM raw_workouts WHERE is_deleted = 0",
                [],
                |r| r.get(0),
            )
            .unwrap();
        let outbox = db
            .conn()
            .query_row("SELECT count(*) FROM sync_outbox", [], |r| r.get(0))
            .unwrap();
        (raw, outbox)
    };
    assert_eq!(raw_count, 4);
    assert_eq!(outbox_count, 0);
}

#[tokio::test]
async fn canonical_feed_nap_only_day_returns_null_last_night_and_sleep_missing_with_local_tz() {
    let key = MasterKey::from_bytes([0x65; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "phone_nap_ios",
        "ios",
        "Synthetic iPhone Nap",
        "Watch iOS Nap",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_tok,
        "phone_nap_and",
        "android",
        "Synthetic Android Nap",
        "Watch Android Nap",
    )
    .await;

    let target = NaiveDate::from_ymd_opt(2026, 7, 15).unwrap();
    let tz_offset_minutes: i32 = -360; // UTC-06:00
    let local_ts = |d: NaiveDate, h: u32, m: u32, s: u32| -> i64 {
        (d.and_hms_opt(h, m, s).unwrap() - Duration::minutes(i64::from(tz_offset_minutes)))
            .and_utc()
            .timestamp_millis()
    };

    // Seed valid 7-day HRV, RHR, and prior qualifying overnight sleep baselines + today's HRV/RHR.
    let mut hrv_samples = Vec::new();
    let mut rhr_samples = Vec::new();
    let mut sleep_sessions = Vec::new();
    for offset in 0..=7 {
        let d = target - Duration::days(offset);
        let ds = d.format("%Y-%m-%d").to_string();
        let ts = local_ts(d, 6, 0, 0);
        hrv_samples.push(CanonicalHrvIngestItem {
            origin_record_id: format!("nap-hrv-{offset}"),
            device_id: Some("watch_ios_nap".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: ts,
            value_ms: 60.0,
            source_revision: Some(1),
            is_deleted: false,
        });
        rhr_samples.push(CanonicalRhrIngestItem {
            origin_record_id: format!("nap-rhr-{offset}"),
            device_id: Some("watch_ios_nap".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            recorded_date: ds,
            recorded_at_ms: ts,
            bpm: 60.0,
            source_revision: Some(1),
            is_deleted: false,
        });
        if offset >= 1 {
            let end_ms = local_ts(d, 7, 0, 0);
            sleep_sessions.push(CanonicalSleepIngestItem {
                origin_record_id: format!("nap-prior-sleep-{offset}"),
                device_id: Some("watch_ios_nap".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Health".to_string()),
                start_ms: end_ms - 8 * 3_600_000,
                end_ms,
                asleep_duration_ms: 8 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            });
        }
    }

    // Target day has ONLY two non-overlapping afternoon naps (neither qualifies as "Last night"):
    // 1. 13:05..14:35 local (1.5h, both < 3h and ends after 13:00)
    // 2. 15:00..19:00 local (4.0h >= 3h, but ends after 13:00)
    let nap1_start = local_ts(target, 13, 5, 0);
    let nap1_end = local_ts(target, 14, 35, 0);
    let nap2_start = local_ts(target, 15, 0, 0);
    let nap2_end = local_ts(target, 19, 0, 0);
    sleep_sessions.push(CanonicalSleepIngestItem {
        origin_record_id: "nap-today-short".to_string(),
        device_id: Some("watch_ios_nap".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Health".to_string()),
        start_ms: nap1_start,
        end_ms: nap1_end,
        asleep_duration_ms: 5_400_000,
        in_bed_duration_ms: Some(5_400_000),
        stages: vec![],
        source_revision: Some(1),
        is_deleted: false,
        ..Default::default()
    });
    sleep_sessions.push(CanonicalSleepIngestItem {
        origin_record_id: "nap-today-long".to_string(),
        device_id: Some("watch_ios_nap".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Health".to_string()),
        start_ms: nap2_start,
        end_ms: nap2_end,
        asleep_duration_ms: 4 * 3_600_000,
        in_bed_duration_ms: Some(4 * 3_600_000),
        stages: vec![],
        source_revision: Some(1),
        is_deleted: false,
        ..Default::default()
    });

    let (st_ing, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("nap-only-batch".to_string()),
            sleep_sessions,
            hrv_samples,
            rhr_samples,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_ing, StatusCode::OK);

    // 1. Both phones fetch E2EE canonical feed at tz_offset_minutes=-360 -> identical nap-only payload.
    let query = format!("date=2026-07-15&tz_offset_minutes={tz_offset_minutes}");
    let (_, feed_ios) = e2ee_get_canonical_feed(&app, &phone_ios, &vault_pub, &query).await;
    let (_, feed_and) = e2ee_get_canonical_feed(&app, &phone_and, &vault_pub, &query).await;
    let json_ios = serde_json::to_value(&feed_ios).unwrap();
    let json_and = serde_json::to_value(&feed_and).unwrap();
    assert_eq!(json_ios, json_and);

    assert!(json_ios["health_summary"]["sleep"]["last_night"].is_null());
    assert!(json_ios["health_summary"]["readiness"]["score"].is_null());
    assert!(feed_ios.health_summary.sleep.last_night.is_none());
    assert_eq!(feed_ios.health_summary.sleep.naps.len(), 2);
    assert_eq!(feed_ios.health_summary.sleep.sleep_baseline_days, 7);
    assert_eq!(feed_ios.health_summary.readiness.score, None);
    assert_eq!(
        feed_ios.health_summary.readiness.status,
        ReadinessStatus::NotEnoughData
    );
    assert_eq!(
        feed_ios.health_summary.readiness.components.sleep_score,
        None
    );
    assert_eq!(
        feed_ios.health_summary.readiness_components.sleep_score,
        None
    );
    assert_eq!(
        feed_ios.health_summary.readiness.missing_reasons,
        vec!["sleep_missing".to_string()]
    );

    // 2. Ingest a 6.0h session ending at exact 13:00:00 local (-06:00) == 19:00:00 UTC.
    //    At tz_offset_minutes=-360 BOTH phones now see Ready readiness and keep the 2 naps separate;
    //    at tz_offset_minutes=0 (UTC, where 19:00 > 13:00) it does NOT qualify!
    let qual_end = local_ts(target, 13, 0, 0);
    let (st_ing2, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("qual-local-1300-batch".to_string()),
            sleep_sessions: vec![CanonicalSleepIngestItem {
                origin_record_id: "overnight-local-1300".to_string(),
                device_id: Some("watch_ios_nap".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Health".to_string()),
                start_ms: qual_end - 6 * 3_600_000,
                end_ms: qual_end,
                asleep_duration_ms: 6 * 3_600_000,
                in_bed_duration_ms: Some(6 * 3_600_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            }],
            hrv_samples: vec![],
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_ing2, StatusCode::OK);

    let (_, ready_ios) = e2ee_get_canonical_feed(&app, &phone_ios, &vault_pub, &query).await;
    let (_, ready_and) = e2ee_get_canonical_feed(&app, &phone_and, &vault_pub, &query).await;
    assert_eq!(
        serde_json::to_value(&ready_ios).unwrap(),
        serde_json::to_value(&ready_and).unwrap()
    );
    assert_eq!(
        ready_ios
            .health_summary
            .sleep
            .last_night
            .as_ref()
            .unwrap()
            .asleep_duration_ms,
        6 * 3_600_000
    );
    assert_eq!(ready_ios.health_summary.sleep.naps.len(), 2);
    assert_eq!(
        ready_ios.health_summary.readiness.status,
        ReadinessStatus::Ready
    );
    assert!((ready_ios.health_summary.readiness.score.unwrap() - 75.0).abs() < 1e-6);
    assert_eq!(
        ready_ios.health_summary.readiness_components.sleep_score,
        Some(75)
    );

    let (_, utc_feed) = e2ee_get_canonical_feed(
        &app,
        &phone_ios,
        &vault_pub,
        "date=2026-07-15&tz_offset_minutes=0",
    )
    .await;
    assert!(utc_feed.health_summary.sleep.last_night.is_none());
    assert_eq!(
        utc_feed.health_summary.readiness.missing_reasons,
        vec!["sleep_missing".to_string()]
    );
}

#[tokio::test]
async fn canonical_feed_readiness_components_enforce_seven_day_minimum_independently_for_both_phones(
) {
    let key = MasterKey::from_bytes([0x64; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "phone_rc_ios",
        "ios",
        "Synthetic iPhone RC",
        "Watch iOS RC",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_tok,
        "phone_rc_and",
        "android",
        "Synthetic Android RC",
        "Watch Android RC",
    )
    .await;

    let target = NaiveDate::from_ymd_opt(2026, 7, 20).unwrap();

    // iOS watch ingests:
    // - 7 baseline days + today of SDNN -> eligible! (60 ms baseline, 66 ms today -> 85)
    // - 6 baseline days + today of RHR  -> ineligible (< 7 days) -> resting_score MUST be None!
    let mut ios_hrv = Vec::new();
    let mut ios_rhr = Vec::new();
    for offset in 0..=7 {
        let d = target - Duration::days(offset);
        let ds = d.format("%Y-%m-%d").to_string();
        let ts = day_ts_ms(d, 6);
        ios_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("rc-ios-sdnn-{offset}"),
            device_id: Some("watch_ios_rc".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            method: "SDNN".to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: ts,
            value_ms: if offset == 0 { 66.0 } else { 60.0 },
            source_revision: Some(1),
            is_deleted: false,
        });
        if offset <= 6 {
            ios_rhr.push(CanonicalRhrIngestItem {
                origin_record_id: format!("rc-ios-rhr-{offset}"),
                device_id: Some("watch_ios_rc".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Health".to_string()),
                recorded_date: ds,
                recorded_at_ms: ts,
                bpm: if offset == 0 { 57.0 } else { 60.0 },
                source_revision: Some(1),
                is_deleted: false,
            });
        }
    }

    let (sh1, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("rc-ios-health".to_string()),
            sleep_sessions: vec![],
            hrv_samples: ios_hrv,
            rhr_samples: ios_rhr,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(sh1, StatusCode::OK);

    // Android watch ingests only 6 baseline days + today of RMSSD -> MUST NOT appear in hrv_scores!
    let mut and_hrv = Vec::new();
    for offset in 0..=6 {
        let d = target - Duration::days(offset);
        and_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("rc-and-rmssd-{offset}"),
            device_id: Some("watch_and_rc".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Tracker".to_string()),
            method: HRV_METHOD_RMSSD.to_string(),
            recorded_date: d.format("%Y-%m-%d").to_string(),
            recorded_at_ms: day_ts_ms(d, 6),
            value_ms: 82.0,
            source_revision: Some(1),
            is_deleted: false,
        });
    }
    let (sh2, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("rc-and-health".to_string()),
            sleep_sessions: vec![],
            hrv_samples: and_hrv,
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(sh2, StatusCode::OK);

    let (_, feed_ios) =
        e2ee_get_canonical_feed(&app, &phone_ios, &vault_pub, "date=2026-07-20").await;
    let (_, feed_and) =
        e2ee_get_canonical_feed(&app, &phone_and, &vault_pub, "date=2026-07-20").await;
    assert_eq!(
        feed_ios.health_summary.readiness_components,
        feed_and.health_summary.readiness_components
    );

    let rc = &feed_ios.health_summary.readiness_components;
    assert!(rc.is_estimate);
    assert_eq!(rc.hrv_scores.len(), 1);
    assert_eq!(rc.hrv_scores[0].device_id, "watch_ios_rc");
    assert_eq!(rc.hrv_scores[0].method, "sdnn");
    assert_eq!(rc.hrv_scores[0].score, 85);
    assert_eq!(rc.hrv_scores[0].baseline_days, 7);
    assert_eq!(rc.resting_score, None);
    assert_eq!(rc.resting_raw_score, None);
    assert_eq!(rc.resting_baseline_days, 6);
    assert_eq!(rc.resting_source_device_id.as_deref(), Some("watch_ios_rc"));
    assert_eq!(rc.sleep_score, None);
    assert_eq!(rc.sleep_raw_score, None);
    assert_eq!(
        feed_ios.health_summary.readiness.status,
        ReadinessStatus::NotEnoughData
    );
    assert_eq!(feed_ios.health_summary.readiness.score, None);
    assert_eq!(
        feed_ios.health_summary.readiness.missing_reasons,
        vec![
            REASON_SLEEP_MISSING.to_string(),
            REASON_HRV_BASELINE_INSUFFICIENT.to_string(),
            REASON_RHR_BASELINE_INSUFFICIENT.to_string(),
        ]
    );
}

#[tokio::test]
async fn canonical_feed_sleep_goal_validation_in_bed_only_and_wire_contract() {
    let key = MasterKey::from_bytes([0x65; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    db.conn()
        .execute(
            "INSERT INTO policy_versions (primary_watch_id, effective_from, created_at, note)
             VALUES ('watch_c28_ios', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', 'Primary watch')",
            [],
        )
        .unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "phone_c28_ios",
        "ios",
        "Synthetic iOS C28",
        "Watch C28 iOS",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_tok,
        "phone_c28_and",
        "android",
        "Synthetic Android C28",
        "Watch C28 Android",
    )
    .await;

    // 1. Invalid sleep_goal_hours (0 and -2) MUST return 400 invalid_sleep_goal
    for bad_q in [
        "date=2026-08-25&sleep_goal_hours=0",
        "date=2026-08-25&sleep_goal_hours=-2",
    ] {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri(format!("/api/v1/sync/canonical/feed?{bad_q}"))
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone_ios.token))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::BAD_REQUEST);
        let body = read_json_value(resp).await;
        assert_eq!(body["code"], "invalid_sleep_goal");
    }

    let target = NaiveDate::from_ymd_opt(2026, 8, 25).unwrap();
    let sleep_start = day_ts_ms(target - Duration::days(1), 22);

    // 2. Seed HRV/RHR baselines on exact [day-28..=day-22] (7 days) + day-29 extreme outlier,
    //    6 prior sleep days on [day-27..=day-22] + excluded day-29 sleep,
    //    AND an in-bed-only sleep record on target (asleep_duration_ms == 0, in_bed_duration_ms == 8h).
    let mut sleep_sessions = Vec::new();
    let mut hrv_samples = Vec::new();
    let mut rhr_samples = Vec::new();
    for offset in 22..=28 {
        let d = target - Duration::days(offset);
        let ds = d.format("%Y-%m-%d").to_string();
        let ts = day_ts_ms(d, 6);
        if offset <= 27 {
            let s = day_ts_ms(d - Duration::days(1), 22);
            sleep_sessions.push(CanonicalSleepIngestItem {
                origin_record_id: format!("c28-sleep-prior-{offset}"),
                device_id: Some("watch_c28_ios".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Watch".to_string()),
                start_ms: s,
                end_ms: s + 8 * 3_600_000,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            });
        }
        hrv_samples.push(CanonicalHrvIngestItem {
            origin_record_id: format!("c28-hrv-{offset}"),
            device_id: Some("watch_c28_ios".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: ts,
            value_ms: 50.0,
            source_revision: Some(1),
            is_deleted: false,
        });
        rhr_samples.push(CanonicalRhrIngestItem {
            origin_record_id: format!("c28-rhr-{offset}"),
            device_id: Some("watch_c28_ios".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Health".to_string()),
            recorded_date: ds,
            recorded_at_ms: ts,
            bpm: 60.0,
            source_revision: Some(1),
            is_deleted: false,
        });
    }
    // day-29 extreme outliers (MUST be excluded from sleep, HRV, and RHR baselines!)
    let d29 = target - Duration::days(29);
    let s29 = day_ts_ms(d29 - Duration::days(1), 22);
    sleep_sessions.push(CanonicalSleepIngestItem {
        origin_record_id: "c28-sleep-d29".to_string(),
        device_id: Some("watch_c28_ios".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Watch".to_string()),
        start_ms: s29,
        end_ms: s29 + 8 * 3_600_000,
        asleep_duration_ms: 7 * 3_600_000,
        in_bed_duration_ms: Some(8 * 3_600_000),
        stages: vec![],
        source_revision: Some(1),
        is_deleted: false,
        ..Default::default()
    });
    hrv_samples.push(CanonicalHrvIngestItem {
        origin_record_id: "c28-hrv-d29".to_string(),
        device_id: Some("watch_c28_ios".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Health".to_string()),
        method: HRV_METHOD_SDNN.to_string(),
        recorded_date: d29.format("%Y-%m-%d").to_string(),
        recorded_at_ms: day_ts_ms(d29, 6),
        value_ms: 999.0,
        source_revision: Some(1),
        is_deleted: false,
    });
    rhr_samples.push(CanonicalRhrIngestItem {
        origin_record_id: "c28-rhr-d29".to_string(),
        device_id: Some("watch_c28_ios".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Health".to_string()),
        recorded_date: d29.format("%Y-%m-%d").to_string(),
        recorded_at_ms: day_ts_ms(d29, 6),
        bpm: 220.0,
        source_revision: Some(1),
        is_deleted: false,
    });
    // Today readings: HRV 55.0 ms (score 85.0), RHR 57.0 bpm (score 85.0)
    // plus an earlier today sample check on a separate date to test today-outlier exclusion below.
    hrv_samples.push(CanonicalHrvIngestItem {
        origin_record_id: "c28-hrv-today".to_string(),
        device_id: Some("watch_c28_ios".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Health".to_string()),
        method: HRV_METHOD_SDNN.to_string(),
        recorded_date: target.format("%Y-%m-%d").to_string(),
        recorded_at_ms: day_ts_ms(target, 6),
        value_ms: 55.0,
        source_revision: Some(1),
        is_deleted: false,
    });
    rhr_samples.push(CanonicalRhrIngestItem {
        origin_record_id: "c28-rhr-today".to_string(),
        device_id: Some("watch_c28_ios".to_string()),
        device_kind: Some("watch_or_wearable".to_string()),
        originating_app: Some("Health".to_string()),
        recorded_date: target.format("%Y-%m-%d").to_string(),
        recorded_at_ms: day_ts_ms(target, 6),
        bpm: 57.0,
        source_revision: Some(1),
        is_deleted: false,
    });
    sleep_sessions.push(CanonicalSleepIngestItem {
        origin_record_id: "c28-sleep-inbed-only".to_string(),
        device_id: Some("phone_c28_ios".to_string()),
        device_kind: Some("phone".to_string()),
        originating_app: Some("Health".to_string()),
        start_ms: sleep_start,
        end_ms: sleep_start + 8 * 3_600_000,
        asleep_duration_ms: 0,
        in_bed_duration_ms: Some(8 * 3_600_000),
        stages: vec![],
        source_revision: Some(1),
        is_deleted: false,
        ..Default::default()
    });

    let (st_inbed, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("c28-inbed-batch".to_string()),
            sleep_sessions,
            hrv_samples,
            rhr_samples,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_inbed, StatusCode::OK);

    // In-bed-only sleep MUST produce sleep_missing (never fabricated 8h asleep!) and verify wire JSON keys.
    let (_, raw_inbed_ios) = e2ee_get_canonical_feed_raw(
        &app,
        &phone_ios,
        &vault_pub,
        "date=2026-08-25&sleep_goal_hours=7.5",
    )
    .await;
    let (_, raw_inbed_and) = e2ee_get_canonical_feed_raw(
        &app,
        &phone_and,
        &vault_pub,
        "date=2026-08-25&sleep_goal_hours=7.5",
    )
    .await;
    assert_eq!(
        raw_inbed_ios["health_summary"],
        raw_inbed_and["health_summary"]
    );

    let hs_inbed = &raw_inbed_ios["health_summary"];
    assert_eq!(hs_inbed["date"], "2026-08-25");
    assert_eq!(hs_inbed["readiness"]["status"], "not_enough_data");
    assert!(hs_inbed["readiness"]["score"].is_null());
    assert_eq!(
        hs_inbed["readiness"]["missing_reasons"],
        serde_json::json!([REASON_SLEEP_MISSING])
    );
    assert!(hs_inbed["readiness"]["components"]["sleep_score"].is_null());
    assert_eq!(hs_inbed["readiness"]["components"]["hrv_score"], 85.0);
    assert_eq!(hs_inbed["readiness"]["components"]["rhr_score"], 85.0);
    assert_eq!(hs_inbed["readiness"]["inputs"]["sleep_goal_hours"], 7.5);
    assert_eq!(hs_inbed["readiness"]["inputs"]["sleep_baseline_days"], 6);
    assert_eq!(
        hs_inbed["readiness"]["inputs"]["hrv_device_id"],
        "watch_c28_ios"
    );
    assert_eq!(hs_inbed["readiness"]["inputs"]["hrv_method"], "sdnn");
    assert_eq!(hs_inbed["readiness"]["inputs"]["hrv_baseline_days"], 7);
    assert_eq!(hs_inbed["readiness"]["inputs"]["rhr_baseline_days"], 7);
    assert_eq!(hs_inbed["readiness"]["inputs"]["hrv_baseline_ms"], 50.0);
    assert_eq!(hs_inbed["readiness"]["inputs"]["rhr_baseline_bpm"], 60.0);
    assert!(hs_inbed["readiness_components"]["sleep_score"].is_null());
    assert_eq!(hs_inbed["readiness_components"]["sleep_baseline_days"], 6);
    assert_eq!(hs_inbed["readiness_components"]["resting_score"], 85);
    assert_eq!(
        hs_inbed["readiness_components"]["hrv_scores"][0]["score"],
        85
    );

    // 3a. Ingest actual 6h asleep / 8h in-bed watch sleep on target, while only 6 prior sleep days
    //     exist in [day-28..=day-1] (day-29 excluded!) -> MUST gate on sleep_baseline_insufficient!
    let (st_sleep, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("c28-real-sleep".to_string()),
            sleep_sessions: vec![CanonicalSleepIngestItem {
                origin_record_id: "c28-sleep-watch".to_string(),
                device_id: Some("watch_c28_ios".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Watch".to_string()),
                start_ms: sleep_start,
                end_ms: sleep_start + 8 * 3_600_000,
                asleep_duration_ms: 6 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            }],
            hrv_samples: vec![],
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_sleep, StatusCode::OK);

    let (_, raw_sleep_insuff) = e2ee_get_canonical_feed_raw(
        &app,
        &phone_ios,
        &vault_pub,
        "date=2026-08-25&sleep_goal_hours=7.5",
    )
    .await;
    let hs_sleep_insuff = &raw_sleep_insuff["health_summary"];
    assert_eq!(hs_sleep_insuff["readiness"]["status"], "not_enough_data");
    assert!(hs_sleep_insuff["readiness"]["score"].is_null());
    assert_eq!(
        hs_sleep_insuff["readiness"]["missing_reasons"],
        serde_json::json!([REASON_SLEEP_BASELINE_INSUFFICIENT])
    );
    assert_eq!(
        hs_sleep_insuff["readiness"]["inputs"]["sleep_baseline_days"],
        6
    );
    assert!(hs_sleep_insuff["readiness"]["components"]["sleep_score"].is_null());
    assert!(hs_sleep_insuff["readiness_components"]["sleep_score"].is_null());

    // 3b. Ingest the 7th prior sleep day on exact inclusive boundary day-28 -> now Ready!
    //     With ?sleep_goal_hours=7.5: sleep_score = 100 * 6 / 7.5 = 80.0, HRV = 85.0, RHR = 85.0
    //     -> readiness = 0.4*85 + 0.3*85 + 0.3*80 = 83.5.
    let d28 = target - Duration::days(28);
    let s28 = day_ts_ms(d28 - Duration::days(1), 22);
    let (st_sleep_d28, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("c28-sleep-day28".to_string()),
            sleep_sessions: vec![CanonicalSleepIngestItem {
                origin_record_id: "c28-sleep-prior-28".to_string(),
                device_id: Some("watch_c28_ios".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Watch".to_string()),
                start_ms: s28,
                end_ms: s28 + 8 * 3_600_000,
                asleep_duration_ms: 7 * 3_600_000,
                in_bed_duration_ms: Some(8 * 3_600_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            }],
            hrv_samples: vec![],
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_sleep_d28, StatusCode::OK);

    let (_, raw_ready_ios) = e2ee_get_canonical_feed_raw(
        &app,
        &phone_ios,
        &vault_pub,
        "date=2026-08-25&sleep_goal_hours=7.5",
    )
    .await;
    let (_, raw_ready_and) = e2ee_get_canonical_feed_raw(
        &app,
        &phone_and,
        &vault_pub,
        "date=2026-08-25&sleep_goal_hours=7.5",
    )
    .await;
    assert_eq!(
        raw_ready_ios["health_summary"],
        raw_ready_and["health_summary"]
    );

    let hs_ready = &raw_ready_ios["health_summary"];
    assert_eq!(hs_ready["date"], "2026-08-25");
    assert_eq!(hs_ready["readiness"]["status"], "ready");
    assert!((hs_ready["readiness"]["score"].as_f64().unwrap() - 83.5).abs() < 1e-9);
    assert_eq!(
        hs_ready["readiness"]["missing_reasons"],
        serde_json::json!([])
    );
    assert!(
        (hs_ready["readiness"]["components"]["sleep_score"]
            .as_f64()
            .unwrap()
            - 80.0)
            .abs()
            < 1e-9
    );
    assert!(
        (hs_ready["readiness"]["components"]["hrv_score"]
            .as_f64()
            .unwrap()
            - 85.0)
            .abs()
            < 1e-9
    );
    assert!(
        (hs_ready["readiness"]["components"]["rhr_score"]
            .as_f64()
            .unwrap()
            - 85.0)
            .abs()
            < 1e-9
    );
    assert_eq!(hs_ready["readiness"]["inputs"]["sleep_goal_hours"], 7.5);
    assert_eq!(hs_ready["readiness"]["inputs"]["sleep_baseline_days"], 7);
    assert_eq!(hs_ready["readiness_components"]["sleep_score"], 80);
    assert_eq!(hs_ready["readiness_components"]["sleep_baseline_days"], 7);
    assert_eq!(hs_ready["readiness_components"]["resting_score"], 85);
    assert_eq!(
        hs_ready["readiness_components"]["hrv_scores"][0]["score"],
        85
    );

    // 4. Query next day (2026-08-26): the old day-28 (2026-07-28) falls out to day-29,
    //    AND 2026-08-26 itself has no today sleep/HRV/RHR, while 2026-08-25 becomes day-1 (still 7d
    //    window!) -> missing_reasons == [sleep_missing, hrv_missing, rhr_missing].
    //    Also ingest extreme today outliers (500ms HRV, 180bpm RHR) on 2026-08-26 and verify
    //    baseline stays 50.0ms / 60.0bpm (today excluded from baseline!).
    let target_next = NaiveDate::from_ymd_opt(2026, 8, 26).unwrap();
    let (_, raw_missing_next) =
        e2ee_get_canonical_feed_raw(&app, &phone_ios, &vault_pub, "date=2026-08-26").await;
    assert_eq!(
        raw_missing_next["health_summary"]["readiness"]["missing_reasons"],
        serde_json::json!([REASON_SLEEP_MISSING, REASON_HRV_MISSING, REASON_RHR_MISSING,])
    );

    let (st_out, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("c28-today-outliers".to_string()),
            sleep_sessions: vec![],
            hrv_samples: vec![CanonicalHrvIngestItem {
                origin_record_id: "c28-hrv-next-outlier".to_string(),
                device_id: Some("watch_c28_ios".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Health".to_string()),
                method: HRV_METHOD_SDNN.to_string(),
                recorded_date: target_next.format("%Y-%m-%d").to_string(),
                recorded_at_ms: day_ts_ms(target_next, 6),
                value_ms: 500.0,
                source_revision: Some(1),
                is_deleted: false,
            }],
            rhr_samples: vec![CanonicalRhrIngestItem {
                origin_record_id: "c28-rhr-next-outlier".to_string(),
                device_id: Some("watch_c28_ios".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Health".to_string()),
                recorded_date: target_next.format("%Y-%m-%d").to_string(),
                recorded_at_ms: day_ts_ms(target_next, 6),
                bpm: 180.0,
                source_revision: Some(1),
                is_deleted: false,
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_out, StatusCode::OK);

    let (_, raw_next_outlier) =
        e2ee_get_canonical_feed_raw(&app, &phone_ios, &vault_pub, "date=2026-08-26").await;
    // Baseline window for 2026-08-26 is [2026-07-29..=2026-08-25]:
    // 6 days @ 50.0 (2026-07-29..=2026-08-03) + 1 day @ 55.0 (2026-08-25) = 7 days, median = 50.0!
    // Today's 500.0 ms HRV & 180.0 bpm RHR MUST NOT enter the baseline!
    assert_eq!(
        raw_next_outlier["health_summary"]["readiness"]["inputs"]["hrv_baseline_days"],
        7
    );
    assert_eq!(
        raw_next_outlier["health_summary"]["readiness"]["inputs"]["hrv_baseline_ms"],
        50.0
    );
    assert_eq!(
        raw_next_outlier["health_summary"]["readiness"]["inputs"]["rhr_baseline_days"],
        7
    );
    assert_eq!(
        raw_next_outlier["health_summary"]["readiness"]["inputs"]["rhr_baseline_bpm"],
        60.0
    );
    assert_eq!(
        raw_next_outlier["health_summary"]["readiness"]["components"]["hrv_score"],
        100.0
    );
    assert_eq!(
        raw_next_outlier["health_summary"]["readiness"]["components"]["rhr_score"],
        0.0
    );
}

#[tokio::test]
async fn canonical_trends_enforces_auth_e2ee_and_query_validation() {
    let key = MasterKey::from_bytes([0x91; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state.clone());

    let (phone, _vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "iphone_trends_sec",
        "ios",
        "iPhone Trends Sec",
        "Watch",
    )
    .await;

    // 1. Missing bearer -> 401 missing_token.
    let no_auth = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(no_auth.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(read_json_value(no_auth).await["code"], "missing_token");

    // 2. Invalid bearer -> 401 invalid_token.
    let bad_auth = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .header(header::AUTHORIZATION, "Bearer invalid-device-token")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(bad_auth.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(read_json_value(bad_auth).await["code"], "invalid_token");

    // 3. Owner token via header or Bearer -> 403 dashboard_path_forbidden.
    let owner_hdr = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header("x-pulsebridge-owner-token", &owner_tok)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_hdr.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(owner_hdr).await["code"],
        "dashboard_path_forbidden"
    );

    let owner_bearer = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_bearer.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(owner_bearer).await["code"],
        "dashboard_path_forbidden"
    );

    // 4. Explicit plaintext opt-outs -> 415 e2ee_required.
    for (hdr_name, hdr_val) in [
        ("x-pulsebridge-e2ee", "0"),
        ("x-pulsebridge-e2ee", "false"),
        ("accept", "application/json"),
    ] {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                    .header(hdr_name, hdr_val)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);
        assert_eq!(read_json_value(resp).await["code"], "e2ee_required");
    }

    // 5. Device lacking enrolled X25519 pubkey -> 403 missing_device_pubkey.
    let no_pub_token = "trends-no-pubkey-tok";
    {
        let db = state.db.lock().unwrap();
        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, api_token_hash, e2ee_public_key_hex, created_at)
                 VALUES ('legacy_no_pub', 'ios', 'phone', 'Legacy', ?1, NULL, '2026-12-30T00:00:00Z')",
                [sha256_hex(no_pub_token.as_bytes())],
            )
            .unwrap();
    }
    let no_pub_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .header(header::AUTHORIZATION, format!("Bearer {no_pub_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(no_pub_resp.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(no_pub_resp).await["code"],
        "missing_device_pubkey"
    );

    // 6. Query parameter validation errors.
    for (bad_query, expected_code) in [
        ("through=not-a-date", "invalid_date"),
        ("from=2026-13-40&through=2026-12-30", "invalid_date"),
        ("from=2026-12-31&through=2026-12-30", "invalid_date_range"),
        ("from=2026-10-01&through=2026-12-30", "invalid_date_range"),
        ("through=2026-12-30&days=0", "invalid_date_range"),
        ("through=2026-12-30&days=91", "invalid_date_range"),
        (
            "from=2026-12-24&through=2026-12-30&days=30",
            "invalid_date_range",
        ),
        (
            "through=2026-12-30&tz_offset_minutes=-841",
            "invalid_tz_offset",
        ),
        (
            "through=2026-12-30&tz_offset_minutes=841",
            "invalid_tz_offset",
        ),
        (
            "through=2026-12-30&sleep_goal_hours=0",
            "invalid_sleep_goal",
        ),
        (
            "through=2026-12-30&sleep_goal_hours=-2",
            "invalid_sleep_goal",
        ),
    ] {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/api/v1/sync/canonical/trends?{bad_query}"))
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                    .header("x-pulsebridge-e2ee", "1")
                    .header(header::ACCEPT, E2EE_CT)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(
            resp.status(),
            StatusCode::BAD_REQUEST,
            "query '{bad_query}' should fail with 400"
        );
        assert_eq!(
            read_json_value(resp).await["code"],
            expected_code,
            "query '{bad_query}' should return code '{expected_code}'"
        );
    }

    // 7. Vault paused -> 503 vault_paused.
    state.set_paused(true);
    let paused_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(paused_resp.status(), StatusCode::SERVICE_UNAVAILABLE);
    assert_eq!(read_json_value(paused_resp).await["code"], "vault_paused");
    state.set_paused(false);

    // 8. Revoked device -> 403 device_revoked.
    let revoke = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(format!("/api/v1/devices/{}/revoke", phone.device_id))
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(revoke.status(), StatusCode::OK);

    let revoked_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/sync/canonical/trends?through=2026-12-30")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(revoked_resp.status(), StatusCode::FORBIDDEN);
    assert_eq!(
        read_json_value(revoked_resp).await["code"],
        "device_revoked"
    );

    // 9. Dashboard-like /api/v1/canonical/trends route MUST NOT exist.
    let dash_path = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/canonical/trends")
                .header(header::AUTHORIZATION, format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(dash_path.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn canonical_trends_empty_vault_and_window_filtering_and_ordering() {
    let key = MasterKey::from_bytes([0x92; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    let (phone, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "android_trends_empty",
        "android",
        "Pixel Trends",
        "Fitbit",
    )
    .await;

    // Default 90-day window ending 2026-12-30 -> 2026-10-02..=2026-12-30.
    let (_, empty_90) =
        e2ee_get_canonical_trends(&app, &phone, &vault_pub, "through=2026-12-30").await;
    assert!(empty_90.read_only_health);
    assert!(empty_90.is_estimate);
    assert_eq!(empty_90.from, NaiveDate::from_ymd_opt(2026, 10, 2).unwrap());
    assert_eq!(
        empty_90.through,
        NaiveDate::from_ymd_opt(2026, 12, 30).unwrap()
    );
    assert_eq!(empty_90.baselines.window_days, 28);
    assert_eq!(empty_90.baselines.min_days, 7);
    assert_eq!(
        empty_90.baselines.from,
        NaiveDate::from_ymd_opt(2026, 12, 2).unwrap()
    );
    assert_eq!(
        empty_90.baselines.through,
        NaiveDate::from_ymd_opt(2026, 12, 29).unwrap()
    );
    for b in [
        &empty_90.baselines.readiness,
        &empty_90.baselines.sleep_minutes,
        &empty_90.baselines.strain,
        &empty_90.baselines.resting_bpm,
    ] {
        assert_eq!(b.median, None);
        assert_eq!(b.days_count, 0);
        assert_eq!(b.min_days, 7);
        assert_eq!(b.days_needed, 7);
    }
    assert!(empty_90.baselines.hrv.is_empty());
    assert_eq!(empty_90.days.len(), 90);
    for (idx, day) in empty_90.days.iter().enumerate() {
        let expected_date = empty_90.from + Duration::days(idx as i64);
        assert_eq!(day.date, expected_date);
        assert_eq!(day.readiness, None);
        assert_eq!(day.sleep_minutes, None);
        assert_eq!(day.strain, None);
        assert!(day.hrv.is_empty());
        assert_eq!(day.resting_bpm, None);
        assert_eq!(day.steps, None);
        assert_eq!(day.distance_km, None);
        assert_eq!(day.active_kcal, None);
    }

    // Explicit `days=7` window.
    let (_, d7) =
        e2ee_get_canonical_trends(&app, &phone, &vault_pub, "through=2026-12-30&days=7").await;
    assert_eq!(d7.days.len(), 7);
    assert_eq!(d7.from, NaiveDate::from_ymd_opt(2026, 12, 24).unwrap());
    assert_eq!(d7.through, NaiveDate::from_ymd_opt(2026, 12, 30).unwrap());

    // Explicit `from` + `through` + matching `days`.
    let (_, d30) = e2ee_get_canonical_trends(
        &app,
        &phone,
        &vault_pub,
        "from=2026-12-01&through=2026-12-30&days=30",
    )
    .await;
    assert_eq!(d30.days.len(), 30);
    assert_eq!(d30.days.first().unwrap().date, d30.from);
    assert_eq!(d30.days.last().unwrap().date, d30.through);

    // Single-day range (`from == through`).
    let (_, d1) = e2ee_get_canonical_trends(
        &app,
        &phone,
        &vault_pub,
        "from=2026-12-30&through=2026-12-30",
    )
    .await;
    assert_eq!(d1.days.len(), 1);
    assert_eq!(
        d1.days[0].date,
        NaiveDate::from_ymd_opt(2026, 12, 30).unwrap()
    );
}

#[tokio::test]
async fn canonical_trends_roundtrip_from_health_ingest_and_push_matches_canonical_feed() {
    let key = MasterKey::from_bytes([0x93; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "iphone_trends_rt",
        "ios",
        "iPhone Trends",
        "Apple Watch Ultra 3",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_tok,
        "pixel_trends_rt",
        "android",
        "Pixel Trends",
        "Fitbit Air",
    )
    .await;

    // Seed 8 consecutive days (2026-12-20..=2026-12-27):
    // - Days 20..=26 establish a 7-day baseline (readiness must remain null on days 20..=26).
    // - Day 27 has 7 prior baseline days + today's readings -> real §11 readiness score matching feed!
    // - Day 28 has measured 0 steps/distance/kcal (no sleep/HRV/RHR) -> 0 stays 0/0.0, strain=0.0.
    // - Day 29 & Day 30 (through) are sparse/empty gap days -> all null & hrv=[].
    let first_day = NaiveDate::from_ymd_opt(2026, 12, 20).unwrap();
    let ready_day = NaiveDate::from_ymd_opt(2026, 12, 27).unwrap();
    let zero_day = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap();
    let through_day = NaiveDate::from_ymd_opt(2026, 12, 30).unwrap();

    let mut ios_sleep = Vec::new();
    let mut ios_hrv = Vec::new();
    let mut ios_rhr = Vec::new();
    let mut and_hrv = Vec::new();

    for offset in 0..8 {
        let d = first_day + Duration::days(offset);
        let wake_ms = day_ts_ms(d, 7);
        let asleep_ms = if d == ready_day {
            (7 * 60 + 30) * 60_000 // 450 min
        } else {
            8 * 3_600_000 // 480 min
        };
        ios_sleep.push(CanonicalSleepIngestItem {
            origin_record_id: format!("rt-sleep-{d}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch".to_string()),
            start_ms: wake_ms - asleep_ms,
            end_ms: wake_ms,
            asleep_duration_ms: asleep_ms,
            in_bed_duration_ms: Some(asleep_ms + 30 * 60_000),
            stages: vec![],
            source_revision: Some(1),
            is_deleted: false,
            ..Default::default()
        });
        // Add a 45-minute afternoon nap on ready_day; it MUST NOT be added to sleep_minutes!
        if d == ready_day {
            let nap_start = day_ts_ms(d, 14);
            ios_sleep.push(CanonicalSleepIngestItem {
                origin_record_id: "rt-nap-ready".to_string(),
                device_id: Some("apple_watch_ultra_3".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch".to_string()),
                start_ms: nap_start,
                end_ms: nap_start + 45 * 60_000,
                asleep_duration_ms: 45 * 60_000,
                in_bed_duration_ms: Some(50 * 60_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
                ..Default::default()
            });
        }
        ios_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("rt-hrv-sdnn-{d}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: d.format("%Y-%m-%d").to_string(),
            recorded_at_ms: wake_ms,
            value_ms: if d == ready_day { 66.0 } else { 60.0 },
            source_revision: Some(1),
            is_deleted: false,
        });
        ios_rhr.push(CanonicalRhrIngestItem {
            origin_record_id: format!("rt-rhr-{d}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch".to_string()),
            recorded_date: d.format("%Y-%m-%d").to_string(),
            recorded_at_ms: wake_ms,
            bpm: if d == ready_day { 51.0 } else { 54.0 },
            source_revision: Some(1),
            is_deleted: false,
        });
        and_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("rt-hrv-rmssd-{d}"),
            device_id: Some("fitbit_air".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Fitbit".to_string()),
            method: HRV_METHOD_RMSSD.to_string(),
            recorded_date: d.format("%Y-%m-%d").to_string(),
            recorded_at_ms: wake_ms,
            value_ms: if d == ready_day { 74.0 } else { 70.0 },
            source_revision: Some(1),
            is_deleted: false,
        });
    }

    let (st_ios, resp_ios): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("rt-ios-health".to_string()),
            sleep_sessions: ios_sleep,
            hrv_samples: ios_hrv,
            rhr_samples: ios_rhr,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_ios, StatusCode::OK);
    assert_eq!(resp_ios.accepted_sleep, 9);
    assert_eq!(resp_ios.accepted_hrv, 8);
    assert_eq!(resp_ios.accepted_rhr, 8);

    let (st_and, resp_and): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("rt-and-health".to_string()),
            sleep_sessions: vec![],
            hrv_samples: and_hrv,
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_and, StatusCode::OK);
    assert_eq!(resp_and.accepted_hrv, 8);

    // Push passive activity (ready_day with steps/distance/kcal + workout, zero_day with measured 0s).
    let push_batch = PushBatchRequest {
        batch_id: "rt-push-activity".to_string(),
        pushed_at: "2026-12-28T22:00:00Z".to_string(),
        activity_samples: vec![
            PushActivitySample {
                origin_record_id: "rt-steps-ready".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: "2026-12-27T10:00:00Z".to_string(),
                end_time: "2026-12-27T11:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: Some(9420),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
            PushActivitySample {
                origin_record_id: "rt-dist-ready".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::DistanceWalkRunM,
                start_time: "2026-12-27T10:00:00Z".to_string(),
                end_time: "2026-12-27T11:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: None,
                real_value: Some(7250.0),
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
            PushActivitySample {
                origin_record_id: "rt-kcal-ready".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::ActiveCaloriesKcal,
                start_time: "2026-12-27T10:00:00Z".to_string(),
                end_time: "2026-12-27T11:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: None,
                real_value: Some(540.0),
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
            PushActivitySample {
                origin_record_id: "rt-steps-zero".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: "2026-12-28T10:00:00Z".to_string(),
                end_time: "2026-12-28T11:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: Some(0),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
            PushActivitySample {
                origin_record_id: "rt-dist-zero".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::DistanceWalkRunM,
                start_time: "2026-12-28T10:00:00Z".to_string(),
                end_time: "2026-12-28T11:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: None,
                real_value: Some(0.0),
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
            PushActivitySample {
                origin_record_id: "rt-kcal-zero".to_string(),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::ActiveCaloriesKcal,
                start_time: "2026-12-28T10:00:00Z".to_string(),
                end_time: "2026-12-28T11:00:00Z".to_string(),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: None,
                real_value: Some(0.0),
                recording_method: "automatically_recorded".to_string(),
                source_revision: 1,
            },
        ],
        workouts: vec![PushWorkout {
            origin_record_id: "rt-workout-ready".to_string(),
            device_id: "apple_watch_ultra_3".to_string(),
            raw_activity_type: "running".to_string(),
            is_indoor: false,
            title: "Tempo Run".to_string(),
            start_time: "2026-12-27T12:00:00Z".to_string(),
            end_time: "2026-12-27T12:30:00Z".to_string(),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            elapsed_duration_sec: 1800,
            active_duration_sec: 1800,
            reported_distance_m: Some(5000.0),
            gps_distance_m: None,
            active_calories_kcal: Some(320.0),
            total_calories_kcal: Some(360.0),
            avg_hr_bpm: Some(150.0),
            max_hr_bpm: Some(168.0),
            elevation_gain_m: None,
            route_status: RouteStatus::None,
            route_revision: 0,
            source_revision: 1,
            hr_samples: vec![],
            gps_points: vec![],
            pause_intervals: vec![],
            originating_app: Some("Workout".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
        }],
        deletions: vec![],
    };
    let (st_push, _): (StatusCode, serde_json::Value) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/push",
        &push_batch,
    )
    .await;
    assert_eq!(st_push, StatusCode::OK);

    // Both enrolled devices fetch the 90-day trends window and receive identical canonical payloads.
    let (_, trends_ios) =
        e2ee_get_canonical_trends(&app, &phone_ios, &vault_pub, "through=2026-12-30").await;
    let (_, trends_and) =
        e2ee_get_canonical_trends(&app, &phone_and, &vault_pub, "through=2026-12-30").await;
    assert_eq!(trends_ios, trends_and);
    assert_eq!(trends_ios.days.len(), 90);
    assert_eq!(
        trends_ios.from,
        NaiveDate::from_ymd_opt(2026, 10, 2).unwrap()
    );
    assert_eq!(trends_ios.through, through_day);

    // Compare ready_day against GET /api/v1/sync/canonical/feed?date=2026-12-27.
    let (_, feed_ready) =
        e2ee_get_canonical_feed(&app, &phone_ios, &vault_pub, "date=2026-12-27").await;
    assert_eq!(
        feed_ready.health_summary.readiness.status,
        ReadinessStatus::Ready
    );
    let expected_ready_score = feed_ready.health_summary.readiness.score.unwrap().round() as i32;

    // Days 20..=26 lack 7 prior baseline days -> readiness MUST be null, raw metrics present.
    for offset in 0..7 {
        let d = first_day + Duration::days(offset);
        let entry = trends_ios.days.iter().find(|x| x.date == d).unwrap();
        assert_eq!(entry.readiness, None, "day {d} has < 7 prior baseline days");
        assert_eq!(entry.sleep_minutes, Some(480));
        assert_eq!(entry.resting_bpm, Some(54.0));
        assert_eq!(entry.hrv.len(), 2);
    }

    // ready_day (2026-12-27): readiness matches feed, nap NOT summed (450m, not 495m),
    // strain = 30m * 5/5 + 9420/1000 = 39.42, HRV strictly separated.
    let ready_entry = trends_ios
        .days
        .iter()
        .find(|x| x.date == ready_day)
        .unwrap();
    assert_eq!(ready_entry.readiness, Some(expected_ready_score));
    assert_eq!(ready_entry.sleep_minutes, Some(450));
    assert!((ready_entry.strain.unwrap() - 39.42).abs() < 1e-9);
    assert_eq!(ready_entry.resting_bpm, Some(51.0));
    assert_eq!(ready_entry.steps, Some(9420));
    assert!((ready_entry.distance_km.unwrap() - 7.25).abs() < 1e-9);
    assert!((ready_entry.active_kcal.unwrap() - 540.0).abs() < 1e-9);
    assert_eq!(ready_entry.hrv.len(), 2);
    assert_eq!(ready_entry.hrv[0].device_id, "apple_watch_ultra_3");
    assert_eq!(ready_entry.hrv[0].method, "sdnn");
    assert_eq!(ready_entry.hrv[0].value_ms, 66.0);
    assert_eq!(ready_entry.hrv[1].device_id, "fitbit_air");
    assert_eq!(ready_entry.hrv[1].method, "rmssd");
    assert_eq!(ready_entry.hrv[1].value_ms, 74.0);

    // zero_day (2026-12-28): measured 0 stays 0 / 0.0; missing vitals stay null.
    let zero_entry = trends_ios.days.iter().find(|x| x.date == zero_day).unwrap();
    assert_eq!(zero_entry.steps, Some(0));
    assert_eq!(zero_entry.distance_km, Some(0.0));
    assert_eq!(zero_entry.active_kcal, Some(0.0));
    assert_eq!(zero_entry.strain, Some(0.0));
    assert_eq!(zero_entry.readiness, None);
    assert_eq!(zero_entry.sleep_minutes, None);
    assert!(zero_entry.hrv.is_empty());
    assert_eq!(zero_entry.resting_bpm, None);

    // Sparse gap days (2026-12-29, 2026-12-30): all null & empty HRV.
    for gap_day in [NaiveDate::from_ymd_opt(2026, 12, 29).unwrap(), through_day] {
        let gap = trends_ios.days.iter().find(|x| x.date == gap_day).unwrap();
        assert_eq!(gap.readiness, None);
        assert_eq!(gap.sleep_minutes, None);
        assert_eq!(gap.strain, None);
        assert!(gap.hrv.is_empty());
        assert_eq!(gap.resting_bpm, None);
        assert_eq!(gap.steps, None);
        assert_eq!(gap.distance_km, None);
        assert_eq!(gap.active_kcal, None);
    }

    // Deleting ready_day's RHR sample via canonical health ingest removes RHR and invalidates
    // readiness on ready_day in subsequent trends reads.
    let (st_del, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("rt-del-rhr".to_string()),
            sleep_sessions: vec![],
            hrv_samples: vec![],
            rhr_samples: vec![CanonicalRhrIngestItem {
                origin_record_id: format!("rt-rhr-{ready_day}"),
                device_id: Some("apple_watch_ultra_3".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch".to_string()),
                recorded_date: ready_day.format("%Y-%m-%d").to_string(),
                recorded_at_ms: day_ts_ms(ready_day, 7),
                bpm: 51.0,
                source_revision: Some(2),
                is_deleted: true,
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_del, StatusCode::OK);

    let (_, trends_after_del) = e2ee_get_canonical_trends(
        &app,
        &phone_ios,
        &vault_pub,
        "from=2026-12-27&through=2026-12-27",
    )
    .await;
    assert_eq!(trends_after_del.days.len(), 1);
    assert_eq!(trends_after_del.days[0].resting_bpm, None);
    assert_eq!(trends_after_del.days[0].readiness, None);
    assert_eq!(trends_after_del.days[0].sleep_minutes, Some(450));
}

#[tokio::test]
async fn canonical_trends_baselines_e2ee_parity_min_days_exclusion_and_hrv_separation() {
    let key = MasterKey::from_bytes([0x94; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_tok,
        "iphone_bl_e2ee",
        "ios",
        "iPhone Baselines",
        "Apple Watch Ultra 3",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_tok,
        "pixel_bl_e2ee",
        "android",
        "Pixel Baselines",
        "Fitbit Air",
    )
    .await;

    let through = NaiveDate::from_ymd_opt(2026, 12, 30).unwrap();

    // Phase 1: Seed 6 prior days (through - 6 ..= through - 1) PLUS `through` (today) = 7 total days.
    // Because `through` is strictly excluded from `[through - 28, through - 1]`, EVERY baseline MUST
    // still be `median: null`, `days_count: 6`, `days_needed: 1` (and readiness `0` / `7`).
    let mut phase1_ios_sleep = Vec::new();
    let mut phase1_ios_hrv = Vec::new();
    let mut phase1_ios_rhr = Vec::new();
    let mut phase1_and_hrv = Vec::new();
    let mut phase1_steps = Vec::new();

    for offset in 0..=6 {
        let d = through - Duration::days(offset);
        let ds = d.format("%Y-%m-%d").to_string();
        let wake_ms = day_ts_ms(d, 7);
        let asleep_ms = (440 + offset * 5) * 60_000;
        phase1_ios_sleep.push(CanonicalSleepIngestItem {
            origin_record_id: format!("e2e-bl-sleep-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch".to_string()),
            start_ms: wake_ms - asleep_ms,
            end_ms: wake_ms,
            asleep_duration_ms: asleep_ms,
            in_bed_duration_ms: Some(asleep_ms + 20 * 60_000),
            stages: vec![],
            source_revision: Some(1),
            is_deleted: false,
            ..Default::default()
        });
        phase1_ios_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("e2e-bl-hrv-ultra-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch Ultra 3".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            value_ms: 58.0 + offset as f64,
            source_revision: Some(1),
            is_deleted: false,
        });
        // Second SDNN device only recorded on 3 prior days + today -> stays < 7 even in Phase 2!
        if offset <= 3 {
            phase1_ios_hrv.push(CanonicalHrvIngestItem {
                origin_record_id: format!("e2e-bl-hrv-s10-{ds}"),
                device_id: Some("apple_watch_s10".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch S10".to_string()),
                method: HRV_METHOD_SDNN.to_string(),
                recorded_date: ds.clone(),
                recorded_at_ms: wake_ms,
                value_ms: 44.0,
                source_revision: Some(1),
                is_deleted: false,
            });
        }
        phase1_ios_rhr.push(CanonicalRhrIngestItem {
            origin_record_id: format!("e2e-bl-rhr-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch Ultra 3".to_string()),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            bpm: 52.0 + offset as f64,
            source_revision: Some(1),
            is_deleted: false,
        });
        phase1_and_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("e2e-bl-hrv-fitbit-{ds}"),
            device_id: Some("fitbit_air".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Fitbit".to_string()),
            method: HRV_METHOD_RMSSD.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            value_ms: 74.0 + offset as f64,
            source_revision: Some(1),
            is_deleted: false,
        });
        phase1_steps.push(PushActivitySample {
            origin_record_id: format!("e2e-bl-steps-{ds}"),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: format!("{ds}T10:00:00Z"),
            end_time: format!("{ds}T11:00:00Z"),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            tz_name: None,
            int_value: Some(8_000 + offset * 500),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        });
    }

    let (st1, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("e2e-bl-p1-ios".to_string()),
            sleep_sessions: phase1_ios_sleep,
            hrv_samples: phase1_ios_hrv,
            rhr_samples: phase1_ios_rhr,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st1, StatusCode::OK);
    let (st2, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("e2e-bl-p1-and".to_string()),
            sleep_sessions: vec![],
            hrv_samples: phase1_and_hrv,
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st2, StatusCode::OK);
    let (st3, _): (StatusCode, serde_json::Value) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/push",
        &PushBatchRequest {
            batch_id: "e2e-bl-p1-steps".to_string(),
            pushed_at: "2026-12-30T12:00:00Z".to_string(),
            activity_samples: phase1_steps,
            workouts: vec![],
            deletions: vec![],
        },
    )
    .await;
    assert_eq!(st3, StatusCode::OK);

    let (_, tr_p1) =
        e2ee_get_canonical_trends(&app, &phone_ios, &vault_pub, "through=2026-12-30&days=30").await;
    assert_eq!(tr_p1.baselines.sleep_minutes.median, None);
    assert_eq!(tr_p1.baselines.sleep_minutes.days_count, 6);
    assert_eq!(tr_p1.baselines.sleep_minutes.days_needed, 1);
    assert_eq!(tr_p1.baselines.strain.median, None);
    assert_eq!(tr_p1.baselines.strain.days_count, 6);
    assert_eq!(tr_p1.baselines.strain.days_needed, 1);
    assert_eq!(tr_p1.baselines.resting_bpm.median, None);
    assert_eq!(tr_p1.baselines.resting_bpm.days_count, 6);
    assert_eq!(tr_p1.baselines.resting_bpm.days_needed, 1);
    assert_eq!(tr_p1.baselines.readiness.median, None);
    assert_eq!(tr_p1.baselines.readiness.days_count, 0);
    assert_eq!(tr_p1.baselines.readiness.days_needed, 7);
    assert_eq!(tr_p1.baselines.hrv.len(), 3);
    assert!(tr_p1.baselines.hrv.iter().all(|h| h.median_ms.is_none()));
    let s10_p1 = tr_p1
        .baselines
        .hrv
        .iter()
        .find(|h| h.device_id == "apple_watch_s10" && h.method == "sdnn")
        .unwrap();
    assert_eq!(s10_p1.days_count, 3);
    assert_eq!(s10_p1.days_needed, 4);

    // Phase 2: Seed prior days 7..=14 so Sleep, Strain, RHR, (ultra_3, sdnn), and (fitbit_air, rmssd)
    // reach 14 prior days, and Readiness reaches 7 prior Ready days (through - 7 ..= through - 1).
    let mut phase2_ios_sleep = Vec::new();
    let mut phase2_ios_hrv = Vec::new();
    let mut phase2_ios_rhr = Vec::new();
    let mut phase2_and_hrv = Vec::new();
    let mut phase2_steps = Vec::new();
    for offset in 7..=14 {
        let d = through - Duration::days(offset);
        let ds = d.format("%Y-%m-%d").to_string();
        let wake_ms = day_ts_ms(d, 7);
        phase2_ios_sleep.push(CanonicalSleepIngestItem {
            origin_record_id: format!("e2e-bl-sleep-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch".to_string()),
            start_ms: wake_ms - 460 * 60_000,
            end_ms: wake_ms,
            asleep_duration_ms: 460 * 60_000,
            in_bed_duration_ms: Some(480 * 60_000),
            stages: vec![],
            source_revision: Some(1),
            is_deleted: false,
            ..Default::default()
        });
        phase2_ios_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("e2e-bl-hrv-ultra-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch Ultra 3".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            value_ms: 62.0,
            source_revision: Some(1),
            is_deleted: false,
        });
        phase2_ios_rhr.push(CanonicalRhrIngestItem {
            origin_record_id: format!("e2e-bl-rhr-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Watch Ultra 3".to_string()),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            bpm: 55.0,
            source_revision: Some(1),
            is_deleted: false,
        });
        phase2_and_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("e2e-bl-hrv-fitbit-{ds}"),
            device_id: Some("fitbit_air".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Fitbit".to_string()),
            method: HRV_METHOD_RMSSD.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            value_ms: 78.0,
            source_revision: Some(1),
            is_deleted: false,
        });
        phase2_steps.push(PushActivitySample {
            origin_record_id: format!("e2e-bl-steps-{ds}"),
            device_id: "apple_watch_ultra_3".to_string(),
            device_tier: DeviceTier::Watch,
            metric_type: MetricType::Steps,
            start_time: format!("{ds}T10:00:00Z"),
            end_time: format!("{ds}T11:00:00Z"),
            start_zone_offset_sec: 0,
            end_zone_offset_sec: 0,
            tz_name: None,
            int_value: Some(9_000),
            real_value: None,
            recording_method: "automatically_recorded".to_string(),
            source_revision: 1,
        });
    }

    let (st4, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("e2e-bl-p2-ios".to_string()),
            sleep_sessions: phase2_ios_sleep,
            hrv_samples: phase2_ios_hrv,
            rhr_samples: phase2_ios_rhr,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st4, StatusCode::OK);
    let (st5, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("e2e-bl-p2-and".to_string()),
            sleep_sessions: vec![],
            hrv_samples: phase2_and_hrv,
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st5, StatusCode::OK);
    let (st6, _): (StatusCode, serde_json::Value) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/push",
        &PushBatchRequest {
            batch_id: "e2e-bl-p2-steps".to_string(),
            pushed_at: "2026-12-30T12:05:00Z".to_string(),
            activity_samples: phase2_steps,
            workouts: vec![],
            deletions: vec![],
        },
    )
    .await;
    assert_eq!(st6, StatusCode::OK);

    // Fetch trends on both phones + canonical feed for `through`.
    let (_, tr_ios_90) =
        e2ee_get_canonical_trends(&app, &phone_ios, &vault_pub, "through=2026-12-30&days=90").await;
    let (_, tr_and_90) =
        e2ee_get_canonical_trends(&app, &phone_and, &vault_pub, "through=2026-12-30&days=90").await;
    let (_, tr_ios_7) =
        e2ee_get_canonical_trends(&app, &phone_ios, &vault_pub, "through=2026-12-30&days=7").await;
    let (_, feed_through) =
        e2ee_get_canonical_feed(&app, &phone_ios, &vault_pub, "date=2026-12-30").await;

    assert_eq!(tr_ios_90, tr_and_90);
    assert_eq!(tr_ios_90.baselines, tr_ios_7.baselines);

    // Verify exact §11 parity with canonical feed and expected medians.
    assert_eq!(tr_ios_90.baselines.readiness.days_count, 7);
    assert_eq!(tr_ios_90.baselines.readiness.days_needed, 0);
    assert!(tr_ios_90.baselines.readiness.median.is_some());

    assert_eq!(
        tr_ios_90.baselines.sleep_minutes.days_count,
        feed_through.health_summary.sleep.sleep_baseline_days
    );
    assert_eq!(tr_ios_90.baselines.sleep_minutes.days_count, 14);
    assert!((tr_ios_90.baselines.sleep_minutes.median.unwrap() - 460.0).abs() < 1e-9);

    assert_eq!(tr_ios_90.baselines.strain.days_count, 14);
    assert!((tr_ios_90.baselines.strain.median.unwrap() - 9.0).abs() < 1e-9);

    assert_eq!(
        tr_ios_90.baselines.resting_bpm.median,
        feed_through.health_summary.resting_hr.baseline_median_bpm
    );
    assert_eq!(
        tr_ios_90.baselines.resting_bpm.days_count,
        feed_through.health_summary.resting_hr.baseline_days
    );

    // Strictly separated HRV baselines: apple_watch_s10 (sdnn, 3d -> null),
    // apple_watch_ultra_3 (sdnn, 14d -> 62.0), fitbit_air (rmssd, 14d -> 78.0).
    assert_eq!(tr_ios_90.baselines.hrv.len(), 3);
    assert_eq!(tr_ios_90.baselines.hrv[0].device_id, "apple_watch_s10");
    assert_eq!(tr_ios_90.baselines.hrv[0].method, "sdnn");
    assert_eq!(tr_ios_90.baselines.hrv[0].median_ms, None);
    assert_eq!(tr_ios_90.baselines.hrv[0].days_count, 3);
    assert_eq!(tr_ios_90.baselines.hrv[0].days_needed, 4);

    assert_eq!(tr_ios_90.baselines.hrv[1].device_id, "apple_watch_ultra_3");
    assert_eq!(tr_ios_90.baselines.hrv[1].method, "sdnn");
    assert_eq!(tr_ios_90.baselines.hrv[1].days_count, 14);
    assert_eq!(tr_ios_90.baselines.hrv[1].days_needed, 0);
    assert!((tr_ios_90.baselines.hrv[1].median_ms.unwrap() - 62.0).abs() < 1e-9);

    assert_eq!(tr_ios_90.baselines.hrv[2].device_id, "fitbit_air");
    assert_eq!(tr_ios_90.baselines.hrv[2].method, "rmssd");
    assert_eq!(tr_ios_90.baselines.hrv[2].days_count, 14);
    assert_eq!(tr_ios_90.baselines.hrv[2].days_needed, 0);
    assert!((tr_ios_90.baselines.hrv[2].median_ms.unwrap() - 78.0).abs() < 1e-9);

    for b in &tr_ios_90.baselines.hrv {
        let feed_series = feed_through
            .health_summary
            .hrv
            .baselines
            .iter()
            .find(|s| s.device_id == b.device_id && s.method == b.method)
            .unwrap();
        assert_eq!(b.median_ms, feed_series.baseline_median_ms);
        assert_eq!(b.days_count, feed_series.baseline_days);
    }

    // Phase 3: Mutate EVERY reading on `through` (today) via HTTP E2EE ingest + push ->
    // verify `baselines` does NOT change by even a bit while `days.last()` updates!
    let before_baselines = tr_ios_90.baselines.clone();
    let ds_today = through.format("%Y-%m-%d").to_string();
    let wake_today = day_ts_ms(through, 7);
    let (st7, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("e2e-bl-mutate-today-ios".to_string()),
            sleep_sessions: vec![CanonicalSleepIngestItem {
                origin_record_id: format!("e2e-bl-sleep-{ds_today}"),
                device_id: Some("apple_watch_ultra_3".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch".to_string()),
                start_ms: wake_today - 200 * 60_000,
                end_ms: wake_today,
                asleep_duration_ms: 200 * 60_000,
                in_bed_duration_ms: Some(220 * 60_000),
                stages: vec![],
                source_revision: Some(2),
                is_deleted: false,
                ..Default::default()
            }],
            hrv_samples: vec![
                CanonicalHrvIngestItem {
                    origin_record_id: format!("e2e-bl-hrv-ultra-{ds_today}"),
                    device_id: Some("apple_watch_ultra_3".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Apple Watch Ultra 3".to_string()),
                    method: HRV_METHOD_SDNN.to_string(),
                    recorded_date: ds_today.clone(),
                    recorded_at_ms: wake_today,
                    value_ms: 195.0,
                    source_revision: Some(2),
                    is_deleted: false,
                },
                CanonicalHrvIngestItem {
                    origin_record_id: format!("e2e-bl-hrv-s10-{ds_today}"),
                    device_id: Some("apple_watch_s10".to_string()),
                    device_kind: Some("watch_or_wearable".to_string()),
                    originating_app: Some("Apple Watch S10".to_string()),
                    method: HRV_METHOD_SDNN.to_string(),
                    recorded_date: ds_today.clone(),
                    recorded_at_ms: wake_today,
                    value_ms: 150.0,
                    source_revision: Some(2),
                    is_deleted: false,
                },
            ],
            rhr_samples: vec![CanonicalRhrIngestItem {
                origin_record_id: format!("e2e-bl-rhr-{ds_today}"),
                device_id: Some("apple_watch_ultra_3".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Watch Ultra 3".to_string()),
                recorded_date: ds_today.clone(),
                recorded_at_ms: wake_today,
                bpm: 92.0,
                source_revision: Some(2),
                is_deleted: false,
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st7, StatusCode::OK);
    let (st8, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            batch_id: Some("e2e-bl-mutate-today-and".to_string()),
            sleep_sessions: vec![],
            hrv_samples: vec![CanonicalHrvIngestItem {
                origin_record_id: format!("e2e-bl-hrv-fitbit-{ds_today}"),
                device_id: Some("fitbit_air".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Fitbit".to_string()),
                method: HRV_METHOD_RMSSD.to_string(),
                recorded_date: ds_today.clone(),
                recorded_at_ms: wake_today,
                value_ms: 18.0,
                source_revision: Some(2),
                is_deleted: false,
            }],
            rhr_samples: vec![],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st8, StatusCode::OK);
    let (st9, _): (StatusCode, serde_json::Value) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/push",
        &PushBatchRequest {
            batch_id: "e2e-bl-mutate-today-steps".to_string(),
            pushed_at: "2026-12-30T13:00:00Z".to_string(),
            activity_samples: vec![PushActivitySample {
                origin_record_id: format!("e2e-bl-steps-{ds_today}"),
                device_id: "apple_watch_ultra_3".to_string(),
                device_tier: DeviceTier::Watch,
                metric_type: MetricType::Steps,
                start_time: format!("{ds_today}T10:00:00Z"),
                end_time: format!("{ds_today}T11:00:00Z"),
                start_zone_offset_sec: 0,
                end_zone_offset_sec: 0,
                tz_name: None,
                int_value: Some(45_000),
                real_value: None,
                recording_method: "automatically_recorded".to_string(),
                source_revision: 2,
            }],
            workouts: vec![],
            deletions: vec![],
        },
    )
    .await;
    assert_eq!(st9, StatusCode::OK);

    let (_, tr_after) =
        e2ee_get_canonical_trends(&app, &phone_ios, &vault_pub, "through=2026-12-30&days=90").await;
    assert_eq!(
        tr_after.baselines, before_baselines,
        "mutating `through` (today) MUST NOT change any 28-day baseline"
    );
    let today_slot = tr_after.days.last().unwrap();
    assert_eq!(today_slot.date, through);
    assert_eq!(today_slot.sleep_minutes, Some(200));
    assert_eq!(today_slot.resting_bpm, Some(92.0));
    assert!((today_slot.strain.unwrap() - 45.0).abs() < 1e-9);
}

async fn e2ee_get_typed<T: DeserializeOwned>(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    path: &str,
    query: &str,
) -> (E2eeEnvelope, T) {
    let uri = if query.is_empty() {
        path.to_string()
    } else {
        format!("{path}?{query}")
    };
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(&uri)
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header("x-pulsebridge-e2ee", "1")
                .header(header::ACCEPT, E2EE_CT)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK, "GET {uri} failed");
    let ct = resp
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    assert!(ct.starts_with(E2EE_CT), "expected E2EE content-type on {uri}");
    let env: E2eeEnvelope = serde_json::from_value(read_json_value(resp).await).unwrap();
    assert_eq!(env.version, 2);
    let plain = open_authenticated_envelope(&phone.keypair, vault_pub, "GET", path, &env).unwrap();
    let parsed: T = serde_json::from_slice(&plain).unwrap();
    (env, parsed)
}

async fn e2ee_post_expect_error(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    path: &str,
    payload: &impl Serialize,
) -> (StatusCode, serde_json::Value) {
    let env = seal_authenticated_envelope(
        &phone.keypair,
        vault_pub,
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
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .header("x-pulsebridge-relayed", "1")
                .body(Body::from(serde_json::to_string(&env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let val = read_json_value(resp).await;
    (status, val)
}

#[tokio::test]
async fn health_read_set_extended_ingest_idempotency_tombstones_deferred_rejection_and_zero_log_leaks(
) {
    let key = MasterKey::from_bytes([0x81; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false)
        .unwrap()
        .with_debug_health_inventory(true);
    let owner_token = state.owner_token.clone();
    let app = build_router(state.clone());

    let (phone_ios, vault_pub) = enroll_phone(
        &app,
        &owner_token,
        "iphone_readset_1",
        "ios",
        "Synthetic iPhone",
        "Synthetic Watch Ultra",
    )
    .await;
    let (phone_and, _) = enroll_phone(
        &app,
        &owner_token,
        "pixel_readset_1",
        "android",
        "Synthetic Pixel",
        "Synthetic Watch Air",
    )
    .await;

    // 1. Ingest every extended family (vitals incl. skin_temp nightly + negative delta, body incl.
    //    paired + split blood pressure, extended activity incl. measured 0, HR, sleep with tz offsets, HRV SDNN/RMSSD).
    let ios_req = CanonicalHealthIngestRequest {
        batch_id: Some("rs-ios-1".to_string()),
        sleep_sessions: vec![CanonicalSleepIngestItem {
            origin_record_id: "hk-rs-sleep-1".to_string(),
            device_id: Some("watch_ultra".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            start_ms: 1_798_588_800_000,
            end_ms: 1_798_617_600_000,
            start_zone_offset_sec: Some(-21600),
            end_zone_offset_sec: Some(-21600),
            tz_name: Some("America/Chicago".to_string()),
            asleep_duration_ms: 27_000_000,
            in_bed_duration_ms: Some(28_800_000),
            stages: vec![SleepStageSegment {
                start_ms: 1_798_588_800_000,
                end_ms: 1_798_600_000_000,
                stage: SleepStageKind::Deep,
            }],
            source_revision: Some(2),
            is_deleted: false,
        }],
        hrv_samples: vec![CanonicalHrvIngestItem {
            origin_record_id: "hk-rs-hrv-sdnn-1".to_string(),
            device_id: Some("watch_ultra".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_617_700_000,
            value_ms: 68.75,
            source_revision: Some(2),
            is_deleted: false,
        }],
        rhr_samples: vec![CanonicalRhrIngestItem {
            origin_record_id: "hk-rs-rhr-1".to_string(),
            device_id: Some("watch_ultra".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_617_800_000,
            bpm: 49.5,
            source_revision: Some(2),
            is_deleted: false,
        }],
        heart_rate_samples: vec![CanonicalHeartRateIngestItem {
            origin_record_id: "hk-rs-hr-1".to_string(),
            device_id: Some("watch_ultra".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            sample_time: "2026-12-30T08:15:00Z".to_string(),
            bpm: 64.25,
            zone_offset_sec: Some(-21600),
            tz_name: Some("America/Chicago".to_string()),
            source_revision: Some(2),
            ..Default::default()
        }],
        vital_samples: vec![
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-skin-1".to_string(),
                metric_type: "skin_temperature".to_string(),
                value_kind: Some("nightly_value".to_string()),
                value: 36.15,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_900_000,
                device_id: Some("watch_ultra".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Health".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-skin-1".to_string(),
                metric_type: "skin_temperature".to_string(),
                value_kind: Some("delta".to_string()),
                value: -0.35,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_900_000,
                device_id: Some("watch_ultra".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Health".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-spo2-1".to_string(),
                metric_type: "oxygen_saturation".to_string(),
                value: 98.5,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_000_000,
                device_id: Some("watch_ultra".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-rr-1".to_string(),
                metric_type: "respiratory_rate".to_string(),
                value: 14.2,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_100_000,
                device_id: Some("watch_ultra".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-btemp-1".to_string(),
                metric_type: "body_temperature".to_string(),
                value: 36.8,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_200_000,
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-vo2-1".to_string(),
                metric_type: "vo2_max".to_string(),
                value: 53.4,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_300_000,
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-hrr-1".to_string(),
                metric_type: "heart_rate_recovery_one_minute".to_string(),
                value: 32.0,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_400_000,
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-eff-1".to_string(),
                metric_type: "workout_effort_score".to_string(),
                value: 7.0,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_500_000,
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-est-eff-1".to_string(),
                metric_type: "estimated_workout_effort_score".to_string(),
                value: 6.5,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_600_000,
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-bp-sys-1".to_string(),
                metric_type: "blood_pressure_systolic".to_string(),
                value: 119.0,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_700_000,
                device_id: Some("iphone_readset_1".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalVitalIngestItem {
                origin_record_id: "hk-rs-bp-dia-1".to_string(),
                metric_type: "blood_pressure_diastolic".to_string(),
                value: 77.0,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_700_000,
                device_id: Some("iphone_readset_1".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
        ],
        body_samples: vec![
            CanonicalBodyIngestItem {
                origin_record_id: "hk-rs-wt-1".to_string(),
                metric_type: "body_mass".to_string(),
                value: 74.2,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_800_000,
                device_id: Some("iphone_readset_1".to_string()),
                originating_app: Some("Synthetic Scale".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalBodyIngestItem {
                origin_record_id: "hk-rs-bf-1".to_string(),
                metric_type: "body_fat_percentage".to_string(),
                value: 16.4,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_850_000,
                device_id: Some("iphone_readset_1".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalBodyIngestItem {
                origin_record_id: "hk-rs-lbm-1".to_string(),
                metric_type: "lean_body_mass".to_string(),
                value: 62.0,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_618_900_000,
                device_id: Some("iphone_readset_1".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
        ],
        activity_samples: vec![
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-steps-0".to_string(),
                metric_type: "steps".to_string(),
                start_time: "2026-12-30T09:00:00Z".to_string(),
                end_time: "2026-12-30T09:15:00Z".to_string(),
                int_value: Some(0),
                device_id: Some("watch_ultra".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-active-1".to_string(),
                metric_type: "active_energy_burned".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(122.5),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-basal-1".to_string(),
                metric_type: "basal_energy_burned".to_string(),
                start_time: "2026-12-30T09:00:00Z".to_string(),
                end_time: "2026-12-30T10:00:00Z".to_string(),
                real_value: Some(71.5),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-dist-1".to_string(),
                metric_type: "distance".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(1450.0),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-flights-1".to_string(),
                metric_type: "flights_climbed".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                int_value: Some(6),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-exmin-1".to_string(),
                metric_type: "activity_intensity".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(15.0),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-spd-1".to_string(),
                metric_type: "speed".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(3.4),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-pwr-1".to_string(),
                metric_type: "power".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(245.0),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hk-rs-cad-1".to_string(),
                metric_type: "cycling_cadence".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(88.0),
                device_id: Some("watch_ultra".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
        ],
    };

    let (st, resp): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &ios_req,
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(resp.accepted_sleep, 1);
    assert_eq!(resp.accepted_hrv, 1);
    assert_eq!(resp.accepted_rhr, 1);
    assert_eq!(resp.accepted_heart_rate, 1);
    assert_eq!(resp.accepted_vitals, 11);
    assert_eq!(resp.accepted_body, 3);
    assert_eq!(resp.accepted_activity, 9);
    assert_eq!(resp.ignored_stale, 0);
    assert_eq!(resp.blocked_tombstoned, 0);

    // Android ingest with paired BloodPressureRecord in body_samples, total_calories_burned,
    // elevation_gained, multi-sample HeartRateRecord (same origin_record_id, 2 timestamps), and RMSSD HRV.
    let and_req = CanonicalHealthIngestRequest {
        batch_id: Some("rs-and-1".to_string()),
        hrv_samples: vec![CanonicalHrvIngestItem {
            origin_record_id: "hc-rs-hrv-rmssd-1".to_string(),
            device_id: Some("watch_air".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Synthetic Tracker".to_string()),
            method: HRV_METHOD_RMSSD.to_string(),
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_617_750_000,
            value_ms: 54.5,
            source_revision: Some(2),
            is_deleted: false,
        }],
        heart_rate_samples: vec![
            CanonicalHeartRateIngestItem {
                origin_record_id: "hc-rs-hr-series-1".to_string(),
                device_id: Some("watch_air".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Synthetic Tracker".to_string()),
                sample_time: "2026-12-30T08:15:00Z".to_string(),
                bpm: 66.0,
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalHeartRateIngestItem {
                origin_record_id: "hc-rs-hr-series-1".to_string(),
                device_id: Some("watch_air".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Synthetic Tracker".to_string()),
                sample_time: "2026-12-30T08:16:00Z".to_string(),
                bpm: 67.0,
                source_revision: Some(2),
                ..Default::default()
            },
        ],
        body_samples: vec![CanonicalBodyIngestItem {
            origin_record_id: "hc-rs-bp-paired-1".to_string(),
            metric_type: "blood_pressure".to_string(),
            value_kind: Some("paired".to_string()),
            value: 118.0,
            secondary_value: Some(76.0),
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_619_000_000,
            device_id: Some("pixel_readset_1".to_string()),
            originating_app: Some("Synthetic Cuff".to_string()),
            source_revision: Some(2),
            ..Default::default()
        }],
        activity_samples: vec![
            CanonicalActivityIngestItem {
                origin_record_id: "hc-rs-total-cal-1".to_string(),
                metric_type: "total_calories_burned".to_string(),
                start_time: "2026-12-30T09:00:00Z".to_string(),
                end_time: "2026-12-30T10:00:00Z".to_string(),
                real_value: Some(195.0),
                device_id: Some("watch_air".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
            CanonicalActivityIngestItem {
                origin_record_id: "hc-rs-elev-1".to_string(),
                metric_type: "elevation_gained".to_string(),
                start_time: "2026-12-30T09:15:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(42.5),
                device_id: Some("watch_air".to_string()),
                source_revision: Some(2),
                ..Default::default()
            },
        ],
        ..Default::default()
    };
    let (st_and, resp_and): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &and_req,
    )
    .await;
    assert_eq!(st_and, StatusCode::OK);
    assert_eq!(resp_and.accepted_heart_rate, 2);
    assert_eq!(resp_and.accepted_body, 1);
    assert_eq!(resp_and.accepted_activity, 2);

    // A corrected timestamp must update a pre-upgrade activity row in
    // place even though new primary keys include the sample minute.
    state.db.lock().unwrap().conn().execute(
        "UPDATE raw_activity_samples SET id='act:ios:hk-rs-steps-0',
         start_time='2026-12-29T09:00:00Z' WHERE origin_record_id='hk-rs-steps-0'",
        [],
    ).unwrap();
    // 2. Idempotent replay produces ZERO duplicate rows!
    let (st_rep, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &ios_req,
    )
    .await;
    assert_eq!(st_rep, StatusCode::OK);
    {
        let db = state.db.lock().unwrap();
        let corrected: i64 = db.conn().query_row(
            "SELECT COUNT(*) FROM raw_activity_samples WHERE id='act:ios:hk-rs-steps-0'
             AND start_time='2026-12-30T09:00:00Z'",
            [],
            |r| r.get(0),
        ).unwrap();
        assert_eq!(corrected, 1);
        let vitals_cnt: i64 = db
            .conn()
            .query_row("SELECT COUNT(*) FROM raw_vital_samples WHERE is_deleted = 0", [], |r| r.get(0))
            .unwrap();
        let body_cnt: i64 = db
            .conn()
            .query_row("SELECT COUNT(*) FROM raw_body_samples WHERE is_deleted = 0", [], |r| r.get(0))
            .unwrap();
        let hr_cnt: i64 = db
            .conn()
            .query_row("SELECT COUNT(*) FROM raw_hr_samples WHERE is_deleted = 0", [], |r| r.get(0))
            .unwrap();
        let act_cnt: i64 = db
            .conn()
            .query_row("SELECT COUNT(*) FROM raw_activity_samples WHERE is_deleted = 0", [], |r| r.get(0))
            .unwrap();
        assert_eq!(vitals_cnt, 11);
        assert_eq!(body_cnt, 4);
        assert_eq!(hr_cnt, 3);
        assert_eq!(act_cnt, 11);
    }

    // 3. Stale source_revision (rev=1 < existing rev=2) is ignored across all new families!
    let stale_req = CanonicalHealthIngestRequest {
        heart_rate_samples: vec![CanonicalHeartRateIngestItem {
            origin_record_id: "hk-rs-hr-1".to_string(),
            sample_time: "2026-12-30T08:15:00Z".to_string(),
            bpm: 99.0,
            source_revision: Some(1),
            ..Default::default()
        }],
        vital_samples: vec![CanonicalVitalIngestItem {
            origin_record_id: "hk-rs-spo2-1".to_string(),
            metric_type: "oxygen_saturation".to_string(),
            value: 91.0,
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_618_000_000,
            source_revision: Some(1),
            ..Default::default()
        }],
        body_samples: vec![CanonicalBodyIngestItem {
            origin_record_id: "hk-rs-wt-1".to_string(),
            metric_type: "body_mass".to_string(),
            value: 80.0,
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_618_800_000,
            source_revision: Some(1),
            ..Default::default()
        }],
        activity_samples: vec![CanonicalActivityIngestItem {
            origin_record_id: "hk-rs-active-1".to_string(),
            metric_type: "active_energy_burned".to_string(),
            start_time: "2026-12-30T09:15:00Z".to_string(),
            end_time: "2026-12-30T09:30:00Z".to_string(),
            real_value: Some(999.0),
            source_revision: Some(1),
            ..Default::default()
        }],
        ..Default::default()
    };
    let (st_stale, resp_stale): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &stale_req,
    )
    .await;
    assert_eq!(st_stale, StatusCode::OK);
    assert_eq!(resp_stale.ignored_stale, 4);
    assert_eq!(resp_stale.accepted_heart_rate, 0);
    assert_eq!(resp_stale.accepted_vitals, 0);
    assert_eq!(resp_stale.accepted_body, 0);
    assert_eq!(resp_stale.accepted_activity, 0);

    // 4. Tombstone deletion across heart_rate, vital, body, activity blocks later resurrection!
    let del_req = CanonicalHealthIngestRequest {
        heart_rate_samples: vec![CanonicalHeartRateIngestItem {
            origin_record_id: "hk-rs-hr-1".to_string(),
            sample_time: "2026-12-30T08:15:00Z".to_string(),
            source_revision: Some(3),
            is_deleted: true,
            ..Default::default()
        }],
        vital_samples: vec![CanonicalVitalIngestItem {
            origin_record_id: "hk-rs-spo2-1".to_string(),
            metric_type: "oxygen_saturation".to_string(),
            source_revision: Some(3),
            is_deleted: true,
            ..Default::default()
        }],
        body_samples: vec![CanonicalBodyIngestItem {
            origin_record_id: "hk-rs-wt-1".to_string(),
            metric_type: "body_mass".to_string(),
            source_revision: Some(3),
            is_deleted: true,
            ..Default::default()
        }],
        activity_samples: vec![CanonicalActivityIngestItem {
            origin_record_id: "hk-rs-active-1".to_string(),
            metric_type: "active_energy_burned".to_string(),
            source_revision: Some(3),
            is_deleted: true,
            ..Default::default()
        }],
        ..Default::default()
    };
    let (st_del, resp_del): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &del_req,
    )
    .await;
    assert_eq!(st_del, StatusCode::OK);
    assert_eq!(resp_del.accepted_heart_rate, 1);
    assert_eq!(resp_del.accepted_vitals, 1);
    assert_eq!(resp_del.accepted_body, 1);
    assert_eq!(resp_del.accepted_activity, 1);

    let resurrect_req = CanonicalHealthIngestRequest {
        heart_rate_samples: vec![CanonicalHeartRateIngestItem {
            origin_record_id: "hk-rs-hr-1".to_string(),
            sample_time: "2026-12-30T08:15:00Z".to_string(),
            bpm: 70.0,
            source_revision: Some(9),
            ..Default::default()
        }],
        vital_samples: vec![CanonicalVitalIngestItem {
            origin_record_id: "hk-rs-spo2-1".to_string(),
            metric_type: "oxygen_saturation".to_string(),
            value: 99.0,
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_618_000_000,
            source_revision: Some(9),
            ..Default::default()
        }],
        body_samples: vec![CanonicalBodyIngestItem {
            origin_record_id: "hk-rs-wt-1".to_string(),
            metric_type: "body_mass".to_string(),
            value: 74.0,
            recorded_date: "2026-12-30".to_string(),
            recorded_at_ms: 1_798_618_800_000,
            source_revision: Some(9),
            ..Default::default()
        }],
        activity_samples: vec![CanonicalActivityIngestItem {
            origin_record_id: "hk-rs-active-1".to_string(),
            metric_type: "active_energy_burned".to_string(),
            start_time: "2026-12-30T09:15:00Z".to_string(),
            end_time: "2026-12-30T09:30:00Z".to_string(),
            real_value: Some(130.0),
            source_revision: Some(9),
            ..Default::default()
        }],
        ..Default::default()
    };
    let (st_res, resp_res): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &resurrect_req,
    )
    .await;
    assert_eq!(st_res, StatusCode::OK);
    assert_eq!(resp_res.blocked_tombstoned, 4);

    // 5. Deferred/excluded v1.1 metrics MUST be rejected with 400 deferred_metric_excluded & 0 rows mutated!
    for forbidden in [
        "nutrition",
        "hydration",
        "water",
        "caffeine",
        "blood_glucose",
        "dietaryWater",
        "height",
        "basal_metabolic_rate",
        "mindfulness",
        "clinical_records",
    ] {
        let bad_req = CanonicalHealthIngestRequest {
            vital_samples: vec![CanonicalVitalIngestItem {
                origin_record_id: format!("bad-{forbidden}"),
                metric_type: forbidden.to_string(),
                value: 123.45,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_619_999_000,
                ..Default::default()
            }],
            ..Default::default()
        };
        let (st_bad, err_json) = e2ee_post_expect_error(
            &app,
            &phone_ios,
            &vault_pub,
            "/api/v1/sync/canonical/health",
            &bad_req,
        )
        .await;
        assert_eq!(st_bad, StatusCode::BAD_REQUEST, "expected 400 for {forbidden}");
        assert_eq!(err_json["code"], "deferred_metric_excluded");
        let err_text = err_json.to_string();
        assert!(
            !err_text.contains("123.45"),
            "error response must never leak health values"
        );
    }

    // 6. Log-leak audit: verify audit_log contains ZERO raw health measurements!
    let audit_msgs: Vec<String> = {
        let db = state.db.lock().unwrap();
        let mut stmt = db
            .conn()
            .prepare("SELECT message FROM audit_log WHERE category = 'canonical_health'")
            .unwrap();
        stmt.query_map([], |r| r.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect()
    };
    assert!(!audit_msgs.is_empty());
    let joined = audit_msgs.join("\n");
    for secret_val in [
        "68.75", "49.5", "64.25", "36.15", "-0.35", "98.5", "14.2", "53.4", "74.2", "16.4",
        "118", "119", "122.5", "1450", "245", "54.5",
    ] {
        assert!(
            !joined.contains(secret_val),
            "audit_log leaked health value '{secret_val}': {joined}"
        );
    }
}

#[tokio::test]
async fn debug_health_inventory_gating_and_full_29_type_parity() {
    let key = MasterKey::from_bytes([0x82; 32]);

    // A. Disabled state MUST return 404 debug_endpoint_disabled (fail-closed in release).
    {
        let db = Database::open_in_memory(&key).unwrap();
        let state = AppState::new(db, &key, None, None, false)
            .unwrap()
            .with_debug_health_inventory(false);
        let owner_token = state.owner_token.clone();
        let app = build_router(state);
        let (phone_ios, _) =
            enroll_phone(&app, &owner_token, "iphone_dbg_off", "ios", "iPhone", "Watch").await;

        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri("/api/v1/sync/canonical/debug/health-inventory")
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone_ios.token))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::NOT_FOUND);
        let err = read_json_value(resp).await;
        assert_eq!(err["code"], "debug_endpoint_disabled");

        // Owner token must ALWAYS be rejected with 403 on canonical routes.
        let owner_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri("/api/v1/sync/canonical/debug/health-inventory")
                    .header(header::AUTHORIZATION, format!("Bearer {owner_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(owner_resp.status(), StatusCode::FORBIDDEN);
    }

    // B. Enabled state lists all 29 contract types with exact counts, per-device provenance,
    //    null date bounds for 0-count types (never 0), and ZERO raw health values!
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false)
        .unwrap()
        .with_debug_health_inventory(true);
    let owner_token = state.owner_token.clone();
    let app = build_router(state);
    let (phone_ios, vault_pub) =
        enroll_phone(&app, &owner_token, "iphone_dbg_on", "ios", "iPhone", "Ultra").await;
    let (phone_and, _) =
        enroll_phone(&app, &owner_token, "pixel_dbg_on", "android", "Pixel", "Air").await;

    let (st1, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            hrv_samples: vec![CanonicalHrvIngestItem {
                origin_record_id: "dbg-hrv-sdnn".to_string(),
                device_id: Some("ultra_watch".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Health".to_string()),
                method: HRV_METHOD_SDNN.to_string(),
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_600_000,
                value_ms: 71.25,
                source_revision: Some(1),
                is_deleted: false,
            }],
            vital_samples: vec![CanonicalVitalIngestItem {
                origin_record_id: "dbg-skin-1".to_string(),
                metric_type: "skin_temperature".to_string(),
                value_kind: Some("delta".to_string()),
                value: -0.42,
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_700_000,
                device_id: Some("ultra_watch".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Health".to_string()),
                ..Default::default()
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st1, StatusCode::OK);

    let (st2, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            hrv_samples: vec![CanonicalHrvIngestItem {
                origin_record_id: "dbg-hrv-rmssd".to_string(),
                device_id: Some("air_watch".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Synthetic Tracker".to_string()),
                method: HRV_METHOD_RMSSD.to_string(),
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_800_000,
                value_ms: 53.75,
                source_revision: Some(1),
                is_deleted: false,
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st2, StatusCode::OK);

    let (_, inv): (E2eeEnvelope, CanonicalDebugHealthInventoryResponse) = e2ee_get_typed(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/debug/health-inventory",
        "",
    )
    .await;

    assert_eq!(inv.types.len(), HealthReadType::ALL.len());
    assert_eq!(inv.types.len(), 29);
    assert_eq!(inv.schema_version, pulsebridge_core::db::LATEST_SCHEMA_VERSION);
    assert_eq!(inv.contract_schema_version, 1);

    let hrv_entry = inv.types.iter().find(|t| t.id == HealthReadType::Hrv).unwrap();
    assert_eq!(hrv_entry.total_count, 2);
    assert_eq!(hrv_entry.per_device.len(), 2);
    assert!(hrv_entry
        .per_device
        .iter()
        .any(|d| d.device_id == "ultra_watch" && d.method.as_deref() == Some("sdnn")));
    assert!(hrv_entry
        .per_device
        .iter()
        .any(|d| d.device_id == "air_watch" && d.method.as_deref() == Some("rmssd")));

    let skin_entry = inv
        .types
        .iter()
        .find(|t| t.id == HealthReadType::SkinTemperature)
        .unwrap();
    assert_eq!(skin_entry.total_count, 1);
    assert!(skin_entry.first_recorded_at.is_some());

    // 0-count types MUST have total_count == 0 and None (null) for first/last recorded timestamps.
    let vo2_entry = inv
        .types
        .iter()
        .find(|t| t.id == HealthReadType::Vo2Max)
        .unwrap();
    assert_eq!(vo2_entry.total_count, 0);
    assert!(vo2_entry.first_recorded_at.is_none());
    assert!(vo2_entry.last_recorded_at.is_none());
    assert!(vo2_entry.per_device.is_empty());

    // Inventory payload MUST NOT contain raw health measurements!
    let raw_inv_json = serde_json::to_string(&inv).unwrap();
    for forbidden_val in ["71.25", "53.75", "-0.42"] {
        assert!(!raw_inv_json.contains(forbidden_val));
    }
}

#[tokio::test]
async fn phase_b_health_sleep_hrv_rhr_endpoints_preserve_s11_baselines_and_separate_hrv_methods() {
    let key = MasterKey::from_bytes([0x83; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_token = state.owner_token.clone();
    let app = build_router(state);

    let (phone_ios, vault_pub) =
        enroll_phone(&app, &owner_token, "iphone_pb", "ios", "iPhone", "Ultra 3").await;
    let (phone_and, _) =
        enroll_phone(&app, &owner_token, "pixel_pb", "android", "Pixel", "Watch Air").await;

    // Seed 8 prior days (2026-12-22..=2026-12-29) + target day (2026-12-30) so §11 7-day baselines are active!
    let base_day = NaiveDate::from_ymd_opt(2026, 12, 22).unwrap();
    let mut ios_sleep = Vec::new();
    let mut ios_hrv = Vec::new();
    let mut ios_rhr = Vec::new();
    let mut and_hrv = Vec::new();

    for i in 0..9i64 {
        let d = base_day + Duration::days(i);
        let ds = d.format("%Y-%m-%d").to_string();
        let wake_ms = d.and_hms_opt(7, 0, 0).unwrap().and_utc().timestamp_millis();
        let start_ms = wake_ms - 8 * 3_600_000;
        let asleep_ms = (7 * 60 + 30 + (i % 3) * 10) * 60_000;

        ios_sleep.push(CanonicalSleepIngestItem {
            origin_record_id: format!("pb-sleep-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            start_ms,
            end_ms: wake_ms,
            start_zone_offset_sec: Some(-21600),
            end_zone_offset_sec: Some(-21600),
            tz_name: Some("America/Chicago".to_string()),
            asleep_duration_ms: asleep_ms,
            in_bed_duration_ms: Some(8 * 3_600_000),
            stages: vec![
                SleepStageSegment {
                    start_ms,
                    end_ms: start_ms + 2 * 3_600_000,
                    stage: SleepStageKind::Deep,
                },
                SleepStageSegment {
                    start_ms: start_ms + 2 * 3_600_000,
                    end_ms: start_ms + 5 * 3_600_000,
                    stage: SleepStageKind::Core,
                },
                SleepStageSegment {
                    start_ms: start_ms + 5 * 3_600_000,
                    end_ms: wake_ms,
                    stage: SleepStageKind::Rem,
                },
            ],
            source_revision: Some(1),
            is_deleted: false,
        });

        // Add an afternoon nap on 2026-12-30 (must stay separate from main_sleep!).
        if i == 8 {
            let nap_start = d.and_hms_opt(14, 0, 0).unwrap().and_utc().timestamp_millis();
            let nap_end = d.and_hms_opt(14, 45, 0).unwrap().and_utc().timestamp_millis();
            ios_sleep.push(CanonicalSleepIngestItem {
                origin_record_id: format!("pb-nap-{ds}"),
                device_id: Some("apple_watch_ultra_3".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Apple Health".to_string()),
                start_ms: nap_start,
                end_ms: nap_end,
                start_zone_offset_sec: Some(-21600),
                end_zone_offset_sec: Some(-21600),
                tz_name: Some("America/Chicago".to_string()),
                asleep_duration_ms: 45 * 60_000,
                in_bed_duration_ms: Some(45 * 60_000),
                stages: vec![],
                source_revision: Some(1),
                is_deleted: false,
            });
        }

        // SDNN from Ultra 3 (8 prior days -> active baseline)
        ios_hrv.push(CanonicalHrvIngestItem {
            origin_record_id: format!("pb-hrv-sdnn-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            method: HRV_METHOD_SDNN.to_string(),
            recorded_date: ds.clone(),
            recorded_at_ms: wake_ms,
            value_ms: 60.0 + i as f64,
            source_revision: Some(1),
            is_deleted: false,
        });

        // RMSSD from Android watch (only 5 prior days + today -> < 7 days, baseline MUST be None!)
        if i >= 3 {
            and_hrv.push(CanonicalHrvIngestItem {
                origin_record_id: format!("pb-hrv-rmssd-{ds}"),
                device_id: Some("fitbit_air".to_string()),
                device_kind: Some("watch_or_wearable".to_string()),
                originating_app: Some("Synthetic Tracker".to_string()),
                method: HRV_METHOD_RMSSD.to_string(),
                recorded_date: ds.clone(),
                recorded_at_ms: wake_ms + 60_000,
                value_ms: 42.0 + i as f64,
                source_revision: Some(1),
                is_deleted: false,
            });
        }

        ios_rhr.push(CanonicalRhrIngestItem {
            origin_record_id: format!("pb-rhr-{ds}"),
            device_id: Some("apple_watch_ultra_3".to_string()),
            device_kind: Some("watch_or_wearable".to_string()),
            originating_app: Some("Apple Health".to_string()),
            recorded_date: ds,
            recorded_at_ms: wake_ms + 120_000,
            bpm: 50.0 + (i % 3) as f64,
            source_revision: Some(1),
            is_deleted: false,
        });
    }

    let (st_i, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            sleep_sessions: ios_sleep,
            hrv_samples: ios_hrv,
            rhr_samples: ios_rhr,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_i, StatusCode::OK);

    let (st_a, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            hrv_samples: and_hrv,
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_a, StatusCode::OK);

    // Fetch existing §11 trends endpoint for exact baseline cross-check!
    let (_, trends) =
        e2ee_get_canonical_trends(&app, &phone_ios, &vault_pub, "through=2026-12-30&days=7").await;

    // 1. /api/v1/sync/canonical/health/sleep
    let (_, sleep_resp): (E2eeEnvelope, CanonicalHealthSleepResponse) = e2ee_get_typed(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health/sleep",
        "through=2026-12-30&days=7&tz_offset_minutes=0",
    )
    .await;
    assert_eq!(sleep_resp.days.len(), 7);
    assert_eq!(sleep_resp.baseline.days_count, 8);
    assert_eq!(sleep_resp.baseline.days_needed, 0);
    assert_eq!(
        sleep_resp.baseline.median_asleep_minutes,
        trends.baselines.sleep_minutes.median
    );
    let last_sleep_day = sleep_resp.days.last().unwrap();
    let main_sleep = last_sleep_day.main_sleep.as_ref().unwrap();
    assert_eq!(main_sleep.start_zone_offset_sec, -21600);
    assert_eq!(main_sleep.tz_name.as_deref(), Some("America/Chicago"));
    assert!(main_sleep.stage_totals_ms.is_some());
    assert!(main_sleep.efficiency.is_some());
    assert_eq!(last_sleep_day.naps.len(), 1);

    // 2. /api/v1/sync/canonical/health/hrv (SDNN vs RMSSD strictly separate!)
    let (_, hrv_resp): (E2eeEnvelope, CanonicalHealthHrvResponse) = e2ee_get_typed(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health/hrv",
        "through=2026-12-30&days=7",
    )
    .await;
    assert_eq!(hrv_resp.series.len(), 2);
    let sdnn = hrv_resp
        .series
        .iter()
        .find(|s| s.method == "sdnn" && s.device_id == "apple_watch_ultra_3")
        .unwrap();
    let rmssd = hrv_resp
        .series
        .iter()
        .find(|s| s.method == "rmssd" && s.device_id == "fitbit_air")
        .unwrap();
    assert_eq!(sdnn.baseline_days, 8);
    assert!(sdnn.baseline_median_ms.is_some());
    assert_eq!(rmssd.baseline_days, 5);
    assert!(
        rmssd.baseline_median_ms.is_none(),
        "RMSSD has <7 baseline days and MUST NOT merge with SDNN"
    );
    assert_eq!(rmssd.days_needed, 2);

    // Cross-check SDNN median matches §11 trends baseline byte-for-byte.
    let trends_sdnn = trends
        .baselines
        .hrv
        .iter()
        .find(|h| h.method == "sdnn" && h.device_id == "apple_watch_ultra_3")
        .unwrap();
    assert_eq!(sdnn.baseline_median_ms, trends_sdnn.median_ms);

    // 3. /api/v1/sync/canonical/health/rhr
    let (_, rhr_resp): (E2eeEnvelope, CanonicalHealthRhrResponse) = e2ee_get_typed(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health/rhr",
        "through=2026-12-30&days=7",
    )
    .await;
    assert_eq!(rhr_resp.days.len(), 7);
    assert_eq!(rhr_resp.baseline.days_count, 8);
    assert_eq!(
        rhr_resp.baseline.median_bpm,
        trends.baselines.resting_bpm.median
    );
    let last_rhr = rhr_resp.days.last().unwrap();
    assert!(last_rhr.selected_bpm.is_some());
    assert_eq!(last_rhr.samples.len(), 1);
}

#[tokio::test]
async fn record_level_deletion_soft_deletes_paired_bp_and_skin_temp_delta_and_activity_tombstones_isolate_ecosystems(
) {
    let key = MasterKey::from_bytes([0x84; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false)
        .unwrap()
        .with_debug_health_inventory(true);
    let owner_token = state.owner_token.clone();
    let app = build_router(state.clone());

    let (phone_ios, vault_pub) =
        enroll_phone(&app, &owner_token, "iphone_del_1", "ios", "iPhone", "Ultra").await;
    let (phone_and, _) =
        enroll_phone(&app, &owner_token, "pixel_del_1", "android", "Pixel", "Air").await;

    // 1. Ingest skin_temperature (both nightly_value & delta sharing one origin_record_id) and
    //    paired blood_pressure (in both raw_vital_samples and raw_body_samples), plus an iOS
    //    steps record sharing an origin_record_id with a bare Android tombstone to test ecosystem isolation.
    let (st_seed_and, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            vital_samples: vec![
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-skin-rec-1".to_string(),
                    metric_type: "skin_temperature".to_string(),
                    value_kind: Some("nightly_value".to_string()),
                    value: 36.2,
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_617_600_000,
                    source_revision: Some(2),
                    ..Default::default()
                },
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-skin-rec-1".to_string(),
                    metric_type: "skin_temperature".to_string(),
                    value_kind: Some("delta".to_string()),
                    value: -0.3,
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_617_600_000,
                    source_revision: Some(3),
                    ..Default::default()
                },
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-bp-vital-1".to_string(),
                    metric_type: "blood_pressure".to_string(),
                    value_kind: Some("paired".to_string()),
                    value: 120.0,
                    secondary_value: Some(80.0),
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_617_700_000,
                    source_revision: Some(2),
                    ..Default::default()
                },
            ],
            body_samples: vec![CanonicalBodyIngestItem {
                origin_record_id: "hc-bp-body-1".to_string(),
                metric_type: "blood_pressure".to_string(),
                value_kind: Some("paired".to_string()),
                value: 118.0,
                secondary_value: Some(76.0),
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_800_000,
                source_revision: Some(2),
                ..Default::default()
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_seed_and, StatusCode::OK);

    // 2. Send Health Connect DeletionChange-style deletions (`value_kind: None, secondary_value: None`),
    //    PLUS a delete-before-insert activity tombstone for `elevation_gained`!
    let (st_del, resp_del): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            vital_samples: vec![
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-skin-rec-1".to_string(),
                    metric_type: "skin_temperature".to_string(),
                    value_kind: None,
                    secondary_value: None,
                    source_revision: Some(1),
                    is_deleted: true,
                    ..Default::default()
                },
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-bp-vital-1".to_string(),
                    metric_type: "blood_pressure".to_string(),
                    value_kind: None,
                    secondary_value: None,
                    source_revision: Some(1),
                    is_deleted: true,
                    ..Default::default()
                },
            ],
            body_samples: vec![CanonicalBodyIngestItem {
                origin_record_id: "hc-bp-body-1".to_string(),
                metric_type: "blood_pressure".to_string(),
                value_kind: None,
                secondary_value: None,
                source_revision: Some(1),
                is_deleted: true,
                ..Default::default()
            }],
            activity_samples: vec![CanonicalActivityIngestItem {
                origin_record_id: "hc-elev-deleted-before-insert".to_string(),
                metric_type: "elevation_gained".to_string(),
                source_revision: Some(2),
                is_deleted: true,
                ..Default::default()
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_del, StatusCode::OK);
    assert_eq!(resp_del.accepted_vitals, 2);
    assert_eq!(resp_del.accepted_body, 1);
    assert_eq!(resp_del.accepted_activity, 1);

    // Verify ZERO live rows remain for skin_temperature (nightly + delta) and paired blood_pressure.
    {
        let db = state.db.lock().unwrap();
        let live_vitals: i64 = db
            .conn()
            .query_row(
                "SELECT COUNT(*) FROM raw_vital_samples WHERE is_deleted = 0",
                [],
                |r| r.get(0),
            )
            .unwrap();
        let live_body: i64 = db
            .conn()
            .query_row(
                "SELECT COUNT(*) FROM raw_body_samples WHERE is_deleted = 0",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(live_vitals, 0, "record-level delete must soft-delete nightly + delta + paired vital BP");
        assert_eq!(live_body, 0, "record-level delete must soft-delete paired body BP");
    }

    // 3. Replaying skin_temperature delta, paired BP (vital & body), and deleted-before-insert
    //    elevation_gained MUST all be blocked by tombstones (even at higher revisions)!
    let (st_res, resp_res): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_and,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            vital_samples: vec![
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-skin-rec-1".to_string(),
                    metric_type: "skin_temperature".to_string(),
                    value_kind: Some("delta".to_string()),
                    value: -0.25,
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_617_600_000,
                    source_revision: Some(10),
                    ..Default::default()
                },
                CanonicalVitalIngestItem {
                    origin_record_id: "hc-bp-vital-1".to_string(),
                    metric_type: "blood_pressure".to_string(),
                    value_kind: Some("paired".to_string()),
                    value: 121.0,
                    secondary_value: Some(81.0),
                    recorded_date: "2026-12-30".to_string(),
                    recorded_at_ms: 1_798_617_700_000,
                    source_revision: Some(10),
                    ..Default::default()
                },
            ],
            body_samples: vec![CanonicalBodyIngestItem {
                origin_record_id: "hc-bp-body-1".to_string(),
                metric_type: "blood_pressure".to_string(),
                value_kind: Some("paired".to_string()),
                value: 119.0,
                secondary_value: Some(77.0),
                recorded_date: "2026-12-30".to_string(),
                recorded_at_ms: 1_798_617_800_000,
                source_revision: Some(10),
                ..Default::default()
            }],
            activity_samples: vec![CanonicalActivityIngestItem {
                origin_record_id: "hc-elev-deleted-before-insert".to_string(),
                metric_type: "elevation_gained".to_string(),
                start_time: "2026-12-30T09:00:00Z".to_string(),
                end_time: "2026-12-30T09:30:00Z".to_string(),
                real_value: Some(50.0),
                source_revision: Some(10),
                ..Default::default()
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_res, StatusCode::OK);
    assert_eq!(resp_res.blocked_tombstoned, 4);
    assert_eq!(resp_res.accepted_vitals, 0);
    assert_eq!(resp_res.accepted_body, 0);
    assert_eq!(resp_res.accepted_activity, 0);

    // 4. Ecosystem isolation for bare legacy activity tombstones in debug health inventory:
    //    Seed an iOS `steps` row with origin_record_id `shared-legacy-id`, and a bare legacy
    //    Android activity tombstone with the same `shared-legacy-id` (and NO Android row).
    //    The Android tombstone MUST NOT misattribute to iOS `steps`!
    let (st_ios_steps, _): (StatusCode, CanonicalHealthIngestResponse) = e2ee_post(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/health",
        &CanonicalHealthIngestRequest {
            activity_samples: vec![CanonicalActivityIngestItem {
                origin_record_id: "shared-legacy-id".to_string(),
                metric_type: "steps".to_string(),
                start_time: "2026-12-30T10:00:00Z".to_string(),
                end_time: "2026-12-30T10:15:00Z".to_string(),
                int_value: Some(500),
                ..Default::default()
            }],
            ..Default::default()
        },
    )
    .await;
    assert_eq!(st_ios_steps, StatusCode::OK);
    {
        let db = state.db.lock().unwrap();
        db.conn()
            .execute(
                "INSERT INTO health_sample_tombstones (ecosystem, entity_type, origin_record_id, revision, deleted_at)
                 VALUES ('android', 'activity', 'shared-legacy-id', 1, '2026-12-30T11:00:00Z')",
                [],
            )
            .unwrap();
    }

    let (_, inv): (E2eeEnvelope, CanonicalDebugHealthInventoryResponse) = e2ee_get_typed(
        &app,
        &phone_ios,
        &vault_pub,
        "/api/v1/sync/canonical/debug/health-inventory",
        "",
    )
    .await;
    let elev = inv
        .types
        .iter()
        .find(|t| t.id == HealthReadType::ElevationGained)
        .unwrap();
    assert_eq!(
        elev.tombstone_count, 1,
        "delete-before-insert activity tombstone must increment exact metric tombstone_count"
    );
    let steps = inv
        .types
        .iter()
        .find(|t| t.id == HealthReadType::Steps)
        .unwrap();
    assert_eq!(steps.total_count, 1);
    assert_eq!(
        steps.tombstone_count, 0,
        "Android bare activity tombstone must never match an iOS row on origin_record_id collision"
    );
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn encrypted_ingest_page_comparison() {
    use futures_util::{stream, StreamExt};
    use std::io::Write;
    let compare = std::env::var_os("HEARTH_INGEST_COMPARE").is_some();
    let runs: &[(usize, usize)] = if compare {
        &[(250, 1), (2000, 1), (4000, 1), (4000, 4)]
    } else {
        &[(4000, 4)]
    };
    for &(size, lanes) in runs {
        let key = MasterKey::from_bytes([31; 32]);
        let db = Database::open_in_memory(&key).unwrap();
        let state = AppState::new(db, &key, None, None, false).unwrap();
        let app = build_router(state.clone());
        let (phone, vault) = enroll_phone(
            &app,
            &state.owner_token,
            "fixture",
            "ios",
            "Fixture",
            "Watch",
        )
        .await;
        let path = "/api/v1/sync/canonical/health";
        let mut pages = Vec::new();
        for start in (0..16000).step_by(size) {
            let req = CanonicalHealthIngestRequest {
                batch_id: Some(format!("bulk-v1/{start}")),
                heart_rate_samples: (start..start + size)
                    .map(|i| CanonicalHeartRateIngestItem {
                        origin_record_id: format!("synthetic-{i}"),
                        sample_time: chrono::DateTime::from_timestamp(1_700_000_000 + i as i64, 0)
                            .unwrap()
                            .to_rfc3339(),
                        bpm: 75.,
                        ..Default::default()
                    })
                    .collect(),
                ..Default::default()
            };
            let plain = serde_json::to_vec(&req).unwrap();
            let mut frame = b"HFZ1".to_vec();
            frame.extend_from_slice(&(plain.len() as u32).to_be_bytes());
            let mut encoder =
                flate2::write::DeflateEncoder::new(frame, flate2::Compression::fast());
            encoder.write_all(&plain).unwrap();
            let wire = seal_authenticated_envelope(
                &phone.keypair,
                &vault,
                &phone.device_id,
                "POST",
                path,
                &encoder.finish().unwrap(),
            )
            .unwrap();
            pages.push(
                Request::post(path)
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                    .header(header::CONTENT_TYPE, E2EE_CT)
                    .body(Body::from(serde_json::to_vec(&wire).unwrap()))
                    .unwrap(),
            );
        }
        let start = std::time::Instant::now();
        let mut responses = stream::iter(pages)
            .map(|request| app.clone().oneshot(request))
            .buffer_unordered(lanes);
        let mut receipts = 0;
        while let Some(response) = responses.next().await {
            let response = response.unwrap();
            assert_eq!(response.status(), StatusCode::OK);
            let env: E2eeEnvelope =
                serde_json::from_value(read_json_value(response).await).unwrap();
            let decoded =
                open_authenticated_envelope(&phone.keypair, &vault, "POST", path, &env).unwrap();
            let reply: CanonicalHealthIngestResponse = serde_json::from_slice(&decoded).unwrap();
            assert_eq!(reply.accepted_heart_rate, size);
            receipts += 1;
        }
        let elapsed = start.elapsed();
        assert_eq!(receipts * size, 16000);
        let count: usize = state
            .db
            .lock()
            .unwrap()
            .conn()
            .query_row("SELECT COUNT(*) FROM raw_hr_samples", [], |r| r.get(0))
            .unwrap();
        assert_eq!(count, 16000);
        println!(
            "page={size} lanes={lanes} receipts={receipts} elapsed_ms={} rows/s={:.0}",
            elapsed.as_millis(),
            count as f64 / elapsed.as_secs_f64()
        );
    }
}

#[tokio::test]
async fn overview_matches_encrypted_trends_for_canonical_phone_activity() {
    for (ecosystem, source) in [("ios", "apple_steps"), ("android", "fitbit_steps")] {
        let key = MasterKey::from_bytes([0x45; 32]);
        let db = Database::open_in_memory(&key).unwrap();
        let state = AppState::new(db, &key, None, None, false).unwrap();
        let owner = state.owner_token.clone();
        let app = build_router(state);
        let (phone, vault) = enroll_phone(&app, &owner, "phone", ecosystem, "Phone", "Watch").await;
        let mut batch = serde_json::json!({
            "batch_id":"canonical-activity",
            "activity_samples":[
                {"origin_record_id":"steps","metric_type":"steps","device_tier":"watch",
                 "start_time":"2027-01-02T00:03:00Z","end_time":"2027-01-02T00:06:00Z","int_value":279},
                {"origin_record_id":"duplicate","metric_type":"steps","device_tier":"phone","device_id":"secondary",
                 "start_time":"2027-01-01T18:03:00-06:00","end_time":"2027-01-01T18:06:00-06:00","int_value":100},
                {"origin_record_id":"distance","metric_type":"distance",
                 "start_time":"2027-01-02T00:03:00Z","end_time":"2027-01-02T00:06:00Z","real_value":231.0},
                {"origin_record_id":"energy","metric_type":"active_energy_burned",
                 "start_time":"2027-01-02T00:03:00Z","end_time":"2027-01-02T00:06:00Z","real_value":18.0},
                {"origin_record_id":"tomorrow","metric_type":"steps",
                 "start_time":"2027-01-02T06:00:00Z","end_time":"2027-01-02T06:01:00Z","int_value":900}
            ]
        });
        if ecosystem == "ios" {
            let watch = &mut batch["activity_samples"][0];
            watch.as_object_mut().unwrap().remove("int_value");
            watch["real_value"] = serde_json::json!(279.0);
        }
        let (status, receipt): (_, CanonicalHealthIngestResponse) = e2ee_post(
            &app,
            &phone,
            &vault,
            "/api/v1/sync/canonical/health",
            &batch,
        )
        .await;
        assert_eq!(status, StatusCode::OK);
        assert_eq!(receipt.accepted_activity, 5);
        let (_, trends) = e2ee_get_canonical_trends(
            &app,
            &phone,
            &vault,
            "through=2027-01-01&days=1&tz_offset_minutes=-360",
        )
        .await;
        let day = &trends.days[0];
        assert_eq!(day.steps, Some(279));
        assert_eq!(day.distance_km, Some(0.231));
        assert_eq!(day.active_kcal, Some(18.0));
        let response = app
            .oneshot(
                Request::builder()
                    .uri("/api/v1/overview?date=2027-01-01")
                    .header(header::AUTHORIZATION, format!("Bearer {owner}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        let overview = read_json_value(response).await;
        let totals = &overview["unified"];
        assert_eq!(totals["steps"], day.steps.unwrap(), "{ecosystem}");
        assert_eq!(totals[source], day.steps.unwrap());
        assert_eq!(totals["distance_km"], day.distance_km.unwrap());
        assert_eq!(totals["active_kcal"], day.active_kcal.unwrap() as i64);
    }
}

#[tokio::test]
async fn new_year_health_connect_nights_survive_interleaved_imports_and_vault_restart() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("synthetic.db");
    let key = MasterKey::from_bytes([0x34; 32]);
    let open = || {
        let db = Database::open_file(&path, &key).unwrap();
        AppState::new(db, &key, None, None, false).unwrap()
    };
    let state = open();
    let owner = state.owner_token.clone();
    let app = build_router(state);
    let (hc, public) = enroll_phone(&app, &owner, "qa-hc", "android", "Android", "B").await;
    let (hk, _) = enroll_phone(&app, &owner, "qa-hk", "ios", "iOS", "A").await;
    let first = NaiveDate::from_ymd_opt(2026, 12, 29).unwrap();
    let mut android = CanonicalHealthIngestRequest::default();
    let mut apple = CanonicalHealthIngestRequest::default();
    for offset in 0..4 {
        let day = first + Duration::days(offset);
        let end = day_ts_ms(day, 12); // 06:00 America/Chicago
        let start = end - 8 * 3_600_000;
        let night = CanonicalSleepIngestItem {
            origin_record_id: format!("night-{day}"),
            start_ms: start,
            end_ms: end,
            asleep_duration_ms: end - start,
            start_zone_offset_sec: Some(-21600),
            end_zone_offset_sec: Some(-21600),
            tz_name: Some("America/Chicago".into()),
            source_revision: Some(1),
            ..Default::default()
        };
        // Deliberately collide origin IDs. Only the Android row carries stages.
        apple.sleep_sessions.push(CanonicalSleepIngestItem {
            start_ms: start + 3_600_000,
            asleep_duration_ms: 7 * 3_600_000,
            ..night.clone()
        });
        android.sleep_sessions.push(CanonicalSleepIngestItem {
            stages: vec![
                SleepStageSegment {
                    start_ms: start,
                    end_ms: start + 7_200_000,
                    stage: SleepStageKind::Deep,
                },
                SleepStageSegment {
                    start_ms: start + 7_200_000,
                    end_ms: end,
                    stage: SleepStageKind::Core,
                },
            ],
            ..night
        });
        android.hrv_samples.push(CanonicalHrvIngestItem {
            origin_record_id: format!("hrv-{day}"),
            recorded_at_ms: end,
            recorded_date: day.to_string(),
            method: HRV_METHOD_RMSSD.into(),
            value_ms: 48.0,
            source_revision: Some(1),
            device_id: None,
            device_kind: None,
            originating_app: None,
            is_deleted: false,
        });
        android.rhr_samples.push(CanonicalRhrIngestItem {
            origin_record_id: format!("rhr-{day}"),
            recorded_at_ms: end,
            recorded_date: day.to_string(),
            bpm: 58.0,
            source_revision: Some(1),
            device_id: None,
            device_kind: None,
            originating_app: None,
            is_deleted: false,
        });
    }
    let mut edit = apple.clone();
    edit.sleep_sessions.truncate(2);
    edit.sleep_sessions[0].source_revision = Some(2);
    edit.sleep_sessions[0].asleep_duration_ms -= 600_000;
    edit.sleep_sessions[1].source_revision = Some(2);
    edit.sleep_sessions[1].is_deleted = true;
    let mut revision = 0;
    for (index, (phone, batch)) in [
        (&hc, &android),
        (&hk, &apple),
        (&hc, &android),
        (&hk, &edit),
        (&hk, &apple),
    ]
    .into_iter()
    .enumerate()
    {
        let mut payload = batch.clone();
        payload.batch_id = Some(format!("qa-{index}"));
        let (status, ack): (_, CanonicalHealthIngestResponse) = e2ee_post(
            &app,
            phone,
            &public,
            "/api/v1/sync/canonical/health",
            &payload,
        )
        .await;
        assert_eq!(status, StatusCode::OK);
        assert!(ack.vault_revision >= revision);
        revision = ack.vault_revision;
        match index {
            0 => assert_eq!(
                (ack.accepted_sleep, ack.accepted_hrv, ack.accepted_rhr),
                (4, 4, 4)
            ),
            4 => assert_eq!((ack.ignored_stale, ack.blocked_tombstoned), (1, 1)),
            _ => {}
        }
    }
    drop(app);
    let state = open();
    {
        let db = state.db.lock().unwrap();
        let counts: (i64, i64, i64, i64) = db
            .conn()
            .query_row(
                "SELECT count(*), sum(is_deleted), sum(stages_json != '[]' AND is_deleted=0),
             sum(source_revision=2 AND is_deleted=0 AND asleep_duration_ms=24600000)
             FROM raw_sleep_sessions",
                [],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .unwrap();
        assert_eq!(counts, (8, 1, 4, 1));
    }
    let app = build_router(state);
    let query = "from=2026-12-29&through=2027-01-01&tz_offset_minutes=-360";
    for phone in [&hc, &hk] {
        let (_, nights) = e2ee_get_typed::<CanonicalHealthSleepResponse>(
            &app,
            phone,
            &public,
            "/api/v1/sync/canonical/health/sleep",
            query,
        )
        .await;
        assert_eq!(nights.vault_revision, revision);
        assert_eq!(nights.days.len(), 4);
        for (day, expected) in nights.days.iter().zip(&android.sleep_sessions) {
            let selected = day.main_sleep.as_ref().unwrap();
            assert_eq!(selected.end_ms, expected.end_ms);
            assert_eq!(selected.asleep_duration_ms, expected.asleep_duration_ms);
            assert_eq!(selected.stages.len(), 2);
        }
        let (_, hrv) = e2ee_get_typed::<CanonicalHealthHrvResponse>(
            &app,
            phone,
            &public,
            "/api/v1/sync/canonical/health/hrv",
            query,
        )
        .await;
        assert_eq!(hrv.series.len(), 1);
        assert_eq!(hrv.series[0].daily.len(), 4);
        let (_, rhr) = e2ee_get_typed::<CanonicalHealthRhrResponse>(
            &app,
            phone,
            &public,
            "/api/v1/sync/canonical/health/rhr",
            query,
        )
        .await;
        assert_eq!(rhr.days.len(), 4);
        assert!(rhr.days.iter().all(|day| day.selected_bpm == Some(58.0)));
        for date in ["2027-01-02", "2027-01-03"] {
            let (_, feed) = e2ee_get_canonical_feed(
                &app,
                phone,
                &public,
                &format!("date={date}&tz_offset_minutes=-360"),
            )
            .await;
            assert!(feed.health_summary.sleep.last_night.is_none());
            assert!(feed
                .health_summary
                .readiness
                .components
                .sleep_score
                .is_none());
        }
    }
}

// Invoked explicitly in the Android job. The SQL assertion also fails if Gradle
// skips the test. The pairing exists in memory for this one child process only.
#[tokio::test]
#[ignore = "requires Android SDK and Gradle"]
async fn health_connect_provider_to_vault() {
    let key = MasterKey::from_bytes([0x47; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner = state.owner_token.clone();
    let db = state.db.clone();
    let app = build_router(state);
    let (android, public) = enroll_phone(&app, &owner, "qa-hc", "android", "Android", "B").await;
    let (ios, _) = enroll_phone(&app, &owner, "qa-hk", "ios", "iOS", "A").await;
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let router = app.clone();
    let server = tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
    let vault_key = public.clone();
    let status = tokio::task::spawn_blocking(move || {
        std::process::Command::new("./gradlew")
            .current_dir(concat!(env!("CARGO_MANIFEST_DIR"), "/../../../android"))
            .args([
                "--no-daemon",
                "--max-workers=2",
                "-Pkotlin.compiler.execution.strategy=in-process",
                ":app:testDebugUnitTest",
                "--tests",
                "*CanonicalProviderTest",
            ])
            .env("HEARTH_QA_PORT", port.to_string())
            .env("HEARTH_QA_PUBLIC", vault_key)
            .env("HEARTH_QA_PHONE", android.keypair.secret_hex())
            .env("HEARTH_QA_DEVICE", android.token)
            .status()
            .unwrap()
    })
    .await
    .unwrap();
    server.abort();
    assert!(status.success());
    let raw: i64 = db
        .lock()
        .unwrap()
        .conn()
        .query_row(
            "SELECT count(*) FROM raw_sleep_sessions WHERE origin_record_id='night-2027-01-01'
         AND is_deleted=0 AND asleep_duration_ms=28800000 AND stages_json!='[]'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(raw, 1);
    let (_, nights) = e2ee_get_typed::<CanonicalHealthSleepResponse>(
        &app,
        &ios,
        &public,
        "/api/v1/sync/canonical/health/sleep",
        "from=2027-01-01&through=2027-01-01&tz_offset_minutes=-360",
    )
    .await;
    let night = nights.days[0].main_sleep.as_ref().unwrap();
    assert_eq!(night.asleep_duration_ms, 28_800_000);
    assert_eq!(night.stages.len(), 2);

    // Exercise the Swift cache decoder and the actual web report allowlist on
    // this upload. Only the synthetic responses cross the process boundary.
    let web = pulsebridge_core::web_analytics::Cache::new("qa".into())
        .read(
            &db.lock().unwrap(),
            night.end_ms + 60_000,
            -360,
            None,
            Some("2027-01-01"),
        )
        .unwrap();
    let mut child = std::process::Command::new("bash")
        .arg("scripts/qa/canonical/trace.sh")
        .current_dir(concat!(env!("CARGO_MANIFEST_DIR"), "/../../.."))
        .stdin(std::process::Stdio::piped())
        .spawn()
        .unwrap();
    serde_json::to_writer(
        child.stdin.take().unwrap(),
        &serde_json::json!({
            "phone": nights,
            "web": web,
        }),
    )
    .unwrap();
    assert!(child.wait().unwrap().success());
}
