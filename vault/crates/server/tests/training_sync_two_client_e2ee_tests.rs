use axum::body::Body;
use axum::http::{header, Method, Request, StatusCode};
use http_body_util::BodyExt;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, seal_envelope, sha256_hex,
    E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::sync_conflicts::{
    preference_entity_id, triage_pair_key, ConflictKind, ConflictListResponse,
    ConflictResolutionChoice, ConflictStatus, DayPlanOverrideRecord,
    DayPlanOverrideUpsertPayload, GymRecord, GymUpsertPayload, MutationOutcomeStatus,
    PreferenceRecord, PreferenceUpsertPayload, ResolveConflictRequest, ResolveConflictResponse,
    ReviewRecord, ReviewUpsertPayload, RoutineRecord, RoutineUpsertPayload, SetRecord,
    SetUpsertPayload, SyncConflict, TrainingMutationOp, TrainingSyncMutation,
    TrainingSyncPullResponse, TrainingSyncPushRequest, TrainingSyncPushResponse,
    TriageDecisionPayload, TriageDecisionRecord, WorkoutRecord, WorkoutUpsertPayload,
};
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use rusqlite::params;
use serde::de::DeserializeOwned;
use serde::Serialize;
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use tower::ServiceExt;

const E2EE_CT: &str = "application/vnd.pulsebridge.e2ee+json";

async fn read_json(resp: axum::response::Response) -> Value {
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    serde_json::from_slice(&bytes).unwrap()
}

/// Simulated mobile phone replica maintaining local state across all 8 canonical
/// training entity types plus tombstones and open conflicts, speaking strictly
/// mandatory sender-authenticated v2 E2EE over HTTP.
struct SimulatedPhoneClient {
    device_id: String,
    token: String,
    keypair: E2eeKeypair,
    vault_pub: String,
    relayed: bool,
    last_pulled_revision: i64,
    gyms: BTreeMap<String, GymRecord>,
    routines: BTreeMap<String, RoutineRecord>,
    workouts: BTreeMap<String, WorkoutRecord>,
    sets: BTreeMap<String, SetRecord>,
    reviews: BTreeMap<String, ReviewRecord>,
    preferences: BTreeMap<String, PreferenceRecord>,
    triage_decisions: BTreeMap<String, TriageDecisionRecord>,
    day_plan_overrides: BTreeMap<String, DayPlanOverrideRecord>,
    tombstones: BTreeMap<(String, String), i64>,
    open_conflicts: BTreeMap<String, SyncConflict>,
}

impl SimulatedPhoneClient {
    async fn pair(
        app: &axum::Router,
        owner_token: &str,
        device_id: &str,
        ecosystem: &str,
        display_name: &str,
        relayed: bool,
    ) -> Self {
        let init_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/v1/devices/pair/init")
                    .header(header::AUTHORIZATION, format!("Bearer {owner_token}"))
                    .header(header::CONTENT_TYPE, "application/json")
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
                        json!({
                            "code": code,
                            "device_id": device_id,
                            "ecosystem": ecosystem,
                            "display_name": display_name,
                            "device_pubkey_x25519": keypair.public_hex(),
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(comp_resp.status(), StatusCode::OK);
        let comp_json = read_json(comp_resp).await;
        Self {
            device_id: device_id.to_string(),
            token: comp_json["device_token"].as_str().unwrap().to_string(),
            keypair,
            vault_pub,
            relayed,
            last_pulled_revision: 0,
            gyms: BTreeMap::new(),
            routines: BTreeMap::new(),
            workouts: BTreeMap::new(),
            sets: BTreeMap::new(),
            reviews: BTreeMap::new(),
            preferences: BTreeMap::new(),
            triage_decisions: BTreeMap::new(),
            day_plan_overrides: BTreeMap::new(),
            tombstones: BTreeMap::new(),
            open_conflicts: BTreeMap::new(),
        }
    }

    async fn post_e2ee<Req: Serialize, Resp: DeserializeOwned>(
        &self,
        app: &axum::Router,
        path: &str,
        payload: &Req,
    ) -> Resp {
        let env = seal_authenticated_envelope(
            &self.keypair,
            &self.vault_pub,
            &self.device_id,
            "POST",
            path,
            &serde_json::to_vec(payload).unwrap(),
        )
        .unwrap();
        let mut builder = Request::builder()
            .method(Method::POST)
            .uri(path)
            .header(header::AUTHORIZATION, format!("Bearer {}", self.token))
            .header(header::CONTENT_TYPE, E2EE_CT)
            .header(header::ACCEPT, E2EE_CT)
            .header("x-pulsebridge-e2ee", "1");
        if self.relayed {
            builder = builder.header("x-pulsebridge-relayed", "1");
        }
        let resp = app
            .clone()
            .oneshot(builder.body(Body::from(serde_json::to_string(&env).unwrap())).unwrap())
            .await
            .unwrap();
        let status = resp.status();
        let ct = resp
            .headers()
            .get(header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string();
        assert_eq!(status, StatusCode::OK, "POST {path} failed with {status}");
        assert!(
            ct.starts_with(E2EE_CT),
            "POST {path} must return v2 E2EE content-type, got '{ct}'"
        );
        let resp_env: E2eeEnvelope = serde_json::from_value(read_json(resp).await).unwrap();
        assert_eq!(resp_env.version, 2);
        let plain =
            open_authenticated_envelope(&self.keypair, &self.vault_pub, "POST", path, &resp_env)
                .unwrap();
        serde_json::from_slice(&plain).unwrap()
    }

    async fn get_e2ee<Resp: DeserializeOwned>(
        &self,
        app: &axum::Router,
        uri: &str,
        aad_path: &str,
    ) -> Resp {
        let mut builder = Request::builder()
            .method(Method::GET)
            .uri(uri)
            .header(header::AUTHORIZATION, format!("Bearer {}", self.token))
            .header(header::ACCEPT, E2EE_CT)
            .header("x-pulsebridge-e2ee", "1");
        if self.relayed {
            builder = builder.header("x-pulsebridge-relayed", "1");
        }
        let resp = app
            .clone()
            .oneshot(builder.body(Body::empty()).unwrap())
            .await
            .unwrap();
        let status = resp.status();
        let ct = resp
            .headers()
            .get(header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string();
        assert_eq!(status, StatusCode::OK, "GET {uri} failed with {status}");
        assert!(
            ct.starts_with(E2EE_CT),
            "GET {uri} must return v2 E2EE content-type, got '{ct}'"
        );
        let resp_env: E2eeEnvelope = serde_json::from_value(read_json(resp).await).unwrap();
        assert_eq!(resp_env.version, 2);
        let plain = open_authenticated_envelope(
            &self.keypair,
            &self.vault_pub,
            "GET",
            aad_path,
            &resp_env,
        )
        .unwrap();
        serde_json::from_slice(&plain).unwrap()
    }

    async fn push(
        &self,
        app: &axum::Router,
        req: &TrainingSyncPushRequest,
    ) -> TrainingSyncPushResponse {
        self.post_e2ee(app, "/api/v1/sync/training/push", req).await
    }

    async fn list_conflicts(
        &self,
        app: &axum::Router,
        status: &str,
    ) -> ConflictListResponse {
        self.get_e2ee(
            app,
            &format!("/api/v1/sync/conflicts?status={status}"),
            "/api/v1/sync/conflicts",
        )
        .await
    }

    async fn resolve_conflict(
        &self,
        app: &axum::Router,
        conflict_id: &str,
        req: &ResolveConflictRequest,
    ) -> ResolveConflictResponse {
        self.post_e2ee(
            app,
            &format!("/api/v1/sync/conflicts/{conflict_id}/resolve"),
            req,
        )
        .await
    }

    async fn pull_raw(&self, app: &axum::Router, since_revision: i64) -> TrainingSyncPullResponse {
        self.get_e2ee(
            app,
            &format!("/api/v1/sync/training/pull?since_revision={since_revision}"),
            "/api/v1/sync/training/pull",
        )
        .await
    }

    /// Pulls incremental training deltas over v2 E2EE and applies every entity update,
    /// every tombstone type, and the open conflict set to local replica state.
    async fn pull_and_apply(&mut self, app: &axum::Router) -> TrainingSyncPullResponse {
        let delta = self.pull_raw(app, self.last_pulled_revision).await;

        for tomb in &delta.tombstones {
            let key = (tomb.entity_type.clone(), tomb.entity_id.clone());
            let prev = self.tombstones.get(&key).copied().unwrap_or(0);
            if tomb.deleted_revision >= prev {
                self.tombstones.insert(key, tomb.deleted_revision);
            }
            match tomb.entity_type.as_str() {
                "gym" => {
                    self.gyms.remove(&tomb.entity_id);
                }
                "routine" => {
                    self.routines.remove(&tomb.entity_id);
                }
                "workout" => {
                    self.workouts.remove(&tomb.entity_id);
                }
                "set" => {
                    self.sets.remove(&tomb.entity_id);
                }
                "preference" => {
                    self.preferences.remove(&tomb.entity_id);
                }
                "review" => {
                    self.reviews.remove(&tomb.entity_id);
                }
                "day_plan_override" => {
                    self.day_plan_overrides.remove(&tomb.entity_id);
                }
                other => panic!("unexpected tombstone entity_type: {other}"),
            }
        }

        for gym in &delta.gyms {
            if self.is_tombstoned_at_or_after("gym", &gym.id, gym.revision) {
                continue;
            }
            self.gyms.insert(gym.id.clone(), gym.clone());
        }
        for routine in &delta.routines {
            if self.is_tombstoned_at_or_after("routine", &routine.id, routine.revision) {
                continue;
            }
            self.routines.insert(routine.id.clone(), routine.clone());
        }
        for workout in &delta.workouts {
            if self.is_tombstoned_at_or_after("workout", &workout.id, workout.revision) {
                continue;
            }
            self.workouts.insert(workout.id.clone(), workout.clone());
        }
        for set in &delta.sets {
            if self.is_tombstoned_at_or_after("set", &set.id, set.revision) {
                continue;
            }
            self.sets.insert(set.id.clone(), set.clone());
        }
        for review in &delta.reviews {
            if self.is_tombstoned_at_or_after("review", &review.review_id, review.revision) {
                continue;
            }
            self.reviews.insert(review.review_id.clone(), review.clone());
        }
        for pref in &delta.preferences {
            let eid = preference_entity_id(&pref.scope, &pref.pref_key);
            if self.is_tombstoned_at_or_after("preference", &eid, pref.revision) {
                continue;
            }
            self.tombstones.remove(&("preference".to_string(), eid.clone()));
            self.preferences.insert(eid, pref.clone());
        }
        for td in &delta.triage_decisions {
            self.triage_decisions
                .insert(td.pair_key.clone(), td.clone());
        }
        for dpo in &delta.day_plan_overrides {
            if self.is_tombstoned_at_or_after("day_plan_override", &dpo.date, dpo.revision) {
                continue;
            }
            self.tombstones
                .remove(&("day_plan_override".to_string(), dpo.date.clone()));
            self.day_plan_overrides.insert(dpo.date.clone(), dpo.clone());
        }

        self.open_conflicts = delta
            .open_conflicts
            .iter()
            .map(|c| (c.conflict_id.clone(), c.clone()))
            .collect();
        self.last_pulled_revision = delta.current_revision;
        delta
    }

    fn is_tombstoned_at_or_after(&self, entity_type: &str, entity_id: &str, rev: i64) -> bool {
        self.tombstones
            .get(&(entity_type.to_string(), entity_id.to_string()))
            .is_some_and(|&deleted_rev| deleted_rev >= rev)
    }

    fn canonical_snapshot(&self) -> Value {
        json!({
            "revision": self.last_pulled_revision,
            "gyms": self.gyms.iter().map(|(k, v)| (k.clone(), json!({
                "name": v.name, "unit": v.unit, "equipment": v.equipment, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "routines": self.routines.iter().map(|(k, v)| (k.clone(), json!({
                "name": v.name, "split": v.split, "minutes": v.minutes, "unit": v.unit, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "workouts": self.workouts.iter().map(|(k, v)| (k.clone(), json!({
                "status": v.status, "gym_id": v.gym_id, "split": v.split, "minutes": v.minutes, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "sets": self.sets.iter().map(|(k, v)| (k.clone(), json!({
                "workout_id": v.workout_id, "exercise": v.exercise, "load": v.load, "reps": v.reps, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "reviews": self.reviews.iter().map(|(k, v)| (k.clone(), json!({
                "target_kind": v.target_kind, "effort": v.effort, "notes": v.notes, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "preferences": self.preferences.iter().map(|(k, v)| (k.clone(), json!({
                "scope": v.scope, "pref_key": v.pref_key, "value": v.value, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "triage_decisions": self.triage_decisions.iter().map(|(k, v)| (k.clone(), json!({
                "ios_workout_id": v.ios_workout_id, "android_workout_id": v.android_workout_id,
                "decision": v.decision, "vault_revision": v.vault_revision
            }))).collect::<BTreeMap<_, _>>(),
            "day_plan_overrides": self.day_plan_overrides.iter().map(|(k, v)| (k.clone(), json!({
                "date": v.date, "kind": v.kind, "revision": v.revision
            }))).collect::<BTreeMap<_, _>>(),
            "open_conflict_ids": self.open_conflicts.keys().cloned().collect::<Vec<_>>(),
        })
    }
}

fn mut_op(id: &str, base_revision: i64, op: TrainingMutationOp) -> TrainingSyncMutation {
    TrainingSyncMutation {
        mutation_id: id.to_string(),
        base_revision,
        has_user_edit: true,
        changed_fields: None,
        op,
    }
}

#[tokio::test]
async fn training_sync_and_conflict_endpoints_reject_plaintext_and_require_mandatory_v2_e2ee() {
    let key = MasterKey::from_bytes([0x71; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_token = state.owner_token.clone();
    let db_handle = state.db.clone();
    let app = build_router(state);

    let phone = SimulatedPhoneClient::pair(
        &app,
        &owner_token,
        "ios-sec-phone",
        "ios",
        "Security iPhone",
        false,
    )
    .await;

    // 1. Plaintext POST /api/v1/sync/training/push MUST be rejected with 415 e2ee_required on BOTH LAN and relay!
    for relayed in [false, true] {
        let mut builder = Request::builder()
            .method(Method::POST)
            .uri("/api/v1/sync/training/push")
            .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
            .header(header::CONTENT_TYPE, "application/json");
        if relayed {
            builder = builder.header("x-pulsebridge-relayed", "1");
        }
        let resp = app
            .clone()
            .oneshot(
                builder
                    .body(Body::from(
                        json!({ "batch_id": "b-plain", "mutations": [] }).to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(
            resp.status(),
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "plaintext training push (relayed={relayed}) must fail with 415"
        );
        assert_eq!(read_json(resp).await["code"], "e2ee_required");
    }

    // Missing Content-Type on POST /api/v1/sync/training/push also fails with 415 e2ee_required.
    let no_ct = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/training/push")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .body(Body::from(
                    json!({ "batch_id": "b-no-ct", "mutations": [] }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(no_ct.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);
    assert_eq!(read_json(no_ct).await["code"], "e2ee_required");

    // 2. Plaintext POST /api/v1/sync/conflicts/{id}/resolve MUST be rejected with 415 e2ee_required on BOTH LAN and relay!
    for relayed in [false, true] {
        let mut builder = Request::builder()
            .method(Method::POST)
            .uri("/api/v1/sync/conflicts/conf_dummy/resolve")
            .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
            .header(header::CONTENT_TYPE, "application/json");
        if relayed {
            builder = builder.header("x-pulsebridge-relayed", "1");
        }
        let resp = app
            .clone()
            .oneshot(
                builder
                    .body(Body::from(json!({ "choice": "keep_accepted" }).to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(
            resp.status(),
            StatusCode::UNSUPPORTED_MEDIA_TYPE,
            "plaintext conflict resolve (relayed={relayed}) must fail with 415"
        );
        assert_eq!(read_json(resp).await["code"], "e2ee_required");
    }

    // 3. Unauthenticated v1 E2EE envelope MUST be rejected with 400 e2ee_v2_required on push and resolve!
    let v1_push = seal_envelope(
        &phone.vault_pub,
        &phone.device_id,
        "POST",
        "/api/v1/sync/training/push",
        br#"{"batch_id":"b-v1","mutations":[]}"#,
    )
    .unwrap();
    let v1_push_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/training/push")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .body(Body::from(serde_json::to_string(&v1_push).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(v1_push_resp.status(), StatusCode::BAD_REQUEST);
    assert_eq!(read_json(v1_push_resp).await["code"], "e2ee_v2_required");

    let v1_resolve = seal_envelope(
        &phone.vault_pub,
        &phone.device_id,
        "POST",
        "/api/v1/sync/conflicts/conf_dummy/resolve",
        br#"{"choice":"keep_accepted"}"#,
    )
    .unwrap();
    let v1_resolve_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/conflicts/conf_dummy/resolve")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .body(Body::from(serde_json::to_string(&v1_resolve).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(v1_resolve_resp.status(), StatusCode::BAD_REQUEST);
    assert_eq!(read_json(v1_resolve_resp).await["code"], "e2ee_v2_required");

    // 4. Forged v2 envelope signed by a rogue keypair MUST fail with 400 e2ee_decrypt_failed!
    let rogue_kp = E2eeKeypair::generate();
    let forged = seal_authenticated_envelope(
        &rogue_kp,
        &phone.vault_pub,
        &phone.device_id,
        "POST",
        "/api/v1/sync/training/push",
        br#"{"batch_id":"b-forged","mutations":[]}"#,
    )
    .unwrap();
    let forged_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/training/push")
                .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                .header(header::CONTENT_TYPE, E2EE_CT)
                .body(Body::from(serde_json::to_string(&forged).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(forged_resp.status(), StatusCode::BAD_REQUEST);
    assert_eq!(read_json(forged_resp).await["code"], "e2ee_decrypt_failed");

    // 5. GET /api/v1/sync/training/pull and GET /api/v1/sync/conflicts:
    //    - Reject explicit plaintext opt-out (`x-pulsebridge-e2ee: 0`/`false` or `Accept: application/json`) with 415 e2ee_required.
    //    - Even a bare LAN GET (without `x-pulsebridge-e2ee` or `x-pulsebridge-relayed`) ALWAYS seals as v2 E2EE, NEVER plaintext JSON!
    for (uri, aad_path) in [
        (
            "/api/v1/sync/training/pull?since_revision=0",
            "/api/v1/sync/training/pull",
        ),
        ("/api/v1/sync/conflicts?status=open", "/api/v1/sync/conflicts"),
    ] {
        let opt_out = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri(uri)
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                    .header("x-pulsebridge-e2ee", "0")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(opt_out.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);
        assert_eq!(read_json(opt_out).await["code"], "e2ee_required");

        let plain_accept = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri(uri)
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                    .header(header::ACCEPT, "application/json")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(plain_accept.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);
        assert_eq!(read_json(plain_accept).await["code"], "e2ee_required");

        let bare_lan_get = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri(uri)
                    .header(header::AUTHORIZATION, format!("Bearer {}", phone.token))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(bare_lan_get.status(), StatusCode::OK);
        let ct = bare_lan_get
            .headers()
            .get(header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("");
        assert!(
            ct.starts_with(E2EE_CT),
            "bare LAN GET {uri} must ALWAYS return v2 E2EE, got '{ct}'"
        );
        let env: E2eeEnvelope = serde_json::from_value(read_json(bare_lan_get).await).unwrap();
        assert_eq!(env.version, 2);
        let decrypted = open_authenticated_envelope(
            &phone.keypair,
            &phone.vault_pub,
            "GET",
            aad_path,
            &env,
        )
        .unwrap();
        assert!(!decrypted.is_empty());
    }

    // 6. Enrolled device without X25519 pubkey fails closed with 403 missing_device_pubkey on ALL 4 endpoints.
    let no_key_token = "tok_training_no_pubkey";
    {
        let db = db_handle.lock().unwrap();
        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, api_token_hash, e2ee_public_key_hex, created_at)
                 VALUES ('dev_no_pubkey', 'android', 'phone', 'Legacy No-Key', ?1, NULL, '2026-08-01T00:00:00Z')",
                params![sha256_hex(no_key_token.as_bytes())],
            )
            .unwrap();
    }
    for (method, uri) in [
        (Method::POST, "/api/v1/sync/training/push"),
        (Method::GET, "/api/v1/sync/training/pull?since_revision=0"),
        (Method::GET, "/api/v1/sync/conflicts?status=open"),
        (Method::POST, "/api/v1/sync/conflicts/conf_1/resolve"),
    ] {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(method)
                    .uri(uri)
                    .header(header::AUTHORIZATION, format!("Bearer {no_key_token}"))
                    .header(header::CONTENT_TYPE, E2EE_CT)
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::FORBIDDEN);
        assert_eq!(read_json(resp).await["code"], "missing_device_pubkey");
    }

    // 7. Owner/dashboard credentials MUST be rejected with 403 dashboard_path_forbidden on device training endpoints.
    for (method, uri) in [
        (Method::POST, "/api/v1/sync/training/push"),
        (Method::GET, "/api/v1/sync/training/pull?since_revision=0"),
        (Method::GET, "/api/v1/sync/conflicts?status=open"),
        (Method::POST, "/api/v1/sync/conflicts/conf_1/resolve"),
    ] {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method(method)
                    .uri(uri)
                    .header(header::AUTHORIZATION, format!("Bearer {owner_token}"))
                    .header(header::CONTENT_TYPE, E2EE_CT)
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::FORBIDDEN);
        assert_eq!(read_json(resp).await["code"], "dashboard_path_forbidden");
    }
}

#[tokio::test]
async fn two_client_e2ee_offline_edits_kill_replay_conflicts_and_every_tombstone_type() {
    let key = MasterKey::from_bytes([0x72; 32]);
    let mut db = Database::open_in_memory(&key).unwrap();
    seed_canonical_scenario(&mut db).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_token = state.owner_token.clone();
    let app = build_router(state);

    // Pair two simulated phones: iOS over LAN (no relay header!) and Android over Cloudflare relay.
    let mut ios = SimulatedPhoneClient::pair(
        &app,
        &owner_token,
        "sim-ios-phone",
        "ios",
        "Simulated iPhone",
        false,
    )
    .await;
    let mut android = SimulatedPhoneClient::pair(
        &app,
        &owner_token,
        "sim-android-phone",
        "android",
        "Simulated Android",
        true,
    )
    .await;

    // Fetch a real seeded triage pair plus synthetic pairs for testing.
    let triage_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/triage")
                .header(header::AUTHORIZATION, format!("Bearer {owner_token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let triage_json = read_json(triage_resp).await;
    let seeded_pair = triage_json["pairs"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["match_status"] == "needs_review")
        .unwrap();
    let seeded_triage_ios = seeded_pair["ios_workout_id"].as_str().unwrap().to_string();
    let seeded_triage_and = seeded_pair["android_workout_id"]
        .as_str()
        .unwrap()
        .to_string();

    // =========================================================================
    // PHASE A: Seed shared baseline covering all 8 canonical entity types
    // =========================================================================
    let seed_resp = ios
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "two-client-seed-1".to_string(),
                client_sent_at: Some("2026-09-01T07:00:00Z".to_string()),
                mutations: vec![
                    mut_op(
                        "seed-gym-shared",
                        0,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-shared".to_string(),
                            name: Some("Home Rack".to_string()),
                            unit: Some("lb".to_string()),
                            equipment: Some(json!(["barbell", "dumbbells"])),
                            bar_range: Some(json!({"min": 45, "max": 315})),
                            dumbbell_range: Some(json!({"min": 10, "max": 80})),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "seed-routine-shared",
                        0,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-shared".to_string(),
                            name: Some("Upper A".to_string()),
                            split: Some("Upper".to_string()),
                            minutes: Some(45),
                            unit: Some("lb".to_string()),
                            default_mode: Some("adapt".to_string()),
                            lifts: Some(json!([{"exercise": "benchPress", "sets": 3}])),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "seed-workout-shared",
                        0,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-shared".to_string(),
                            status: Some("active".to_string()),
                            gym_id: Some("gym-shared".to_string()),
                            split: Some("Upper".to_string()),
                            minutes: Some(45),
                            plan: Some(json!({"split": "Upper"})),
                            started_at: Some("2026-09-01T07:00:00Z".to_string()),
                            origin_record_id: Some("workout-shared".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "seed-set-shared",
                        0,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-shared".to_string(),
                            workout_id: "workout-shared".to_string(),
                            completed_index: Some(0),
                            exercise: Some("benchPress".to_string()),
                            load: Some(185.0),
                            reps: Some(8),
                            is_warmup: Some(false),
                            reps_in_reserve: Some(Some(2)),
                            logged_at: Some("2026-09-01T07:05:00Z".to_string()),
                        }),
                    ),
                    mut_op(
                        "seed-review-shared",
                        0,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-shared".to_string(),
                            target_kind: Some("training_workout".to_string()),
                            training_workout_id: Some(Some("workout-shared".to_string())),
                            effort: Some(Some(7)),
                            notes: Some("Baseline notes".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "seed-pref-shared",
                        0,
                        TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                            scope: "global".to_string(),
                            pref_key: "rest_timer_sec".to_string(),
                            value: json!(120),
                        }),
                    ),
                    mut_op(
                        "seed-triage-shared",
                        0,
                        TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                            ios_workout_id: seeded_triage_ios.clone(),
                            android_workout_id: seeded_triage_and.clone(),
                            decision: "undo".to_string(),
                        }),
                    ),
                    mut_op(
                        "seed-dpo-shared",
                        0,
                        TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                            date: "2026-09-01".to_string(),
                            day_plan_kind: "cardio".to_string(),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert_eq!(seed_resp.vault_revision, 1);
    assert!(seed_resp.conflicts.is_empty());

    ios.pull_and_apply(&app).await;
    android.pull_and_apply(&app).await;
    assert_eq!(ios.canonical_snapshot(), android.canonical_snapshot());
    let rev_base = ios.last_pulled_revision;

    // =========================================================================
    // PHASE B: Offline edits on BOTH phones across ALL 8 entity types
    // =========================================================================
    let ios_offline = ios
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "two-client-ios-offline".to_string(),
                client_sent_at: Some("2026-09-01T08:00:00Z".to_string()),
                mutations: vec![
                    // Gym: create new + edit shared.name
                    mut_op(
                        "ios-off-gym-new",
                        rev_base,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-ios-offline".to_string(),
                            name: Some("Travel Gym".to_string()),
                            unit: Some("lb".to_string()),
                            equipment: Some(json!(["dumbbells"])),
                            bar_range: Some(json!({"min": 45, "max": 225})),
                            dumbbell_range: Some(json!({"min": 5, "max": 50})),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "ios-off-gym-edit",
                        rev_base,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-shared".to_string(),
                            name: Some("Garage Rack".to_string()),
                            ..Default::default()
                        }),
                    ),
                    // Routine: create new + edit shared.minutes
                    mut_op(
                        "ios-off-routine-new",
                        rev_base,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-ios-offline".to_string(),
                            name: Some("Lower A".to_string()),
                            split: Some("Lower".to_string()),
                            minutes: Some(50),
                            unit: Some("lb".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "ios-off-routine-edit",
                        rev_base,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-shared".to_string(),
                            minutes: Some(55),
                            ..Default::default()
                        }),
                    ),
                    // Workout: create new + edit shared.minutes
                    mut_op(
                        "ios-off-workout-new",
                        rev_base,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-ios-offline".to_string(),
                            status: Some("completed".to_string()),
                            gym_id: Some("gym-ios-offline".to_string()),
                            split: Some("Pull".to_string()),
                            minutes: Some(40),
                            plan: Some(json!({"split": "Pull"})),
                            started_at: Some("2026-09-01T08:00:00Z".to_string()),
                            finished_at: Some(Some("2026-09-01T08:40:00Z".to_string())),
                            origin_record_id: Some("workout-ios-offline".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "ios-off-workout-edit",
                        rev_base,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-shared".to_string(),
                            minutes: Some(50),
                            ..Default::default()
                        }),
                    ),
                    // Set: add distinct set to shared workout + edit shared.reps
                    mut_op(
                        "ios-off-set-new",
                        rev_base,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-ios-offline".to_string(),
                            workout_id: "workout-shared".to_string(),
                            completed_index: Some(1),
                            exercise: Some("benchPress".to_string()),
                            load: Some(195.0),
                            reps: Some(6),
                            is_warmup: Some(false),
                            reps_in_reserve: Some(Some(1)),
                            logged_at: Some("2026-09-01T08:10:00Z".to_string()),
                        }),
                    ),
                    mut_op(
                        "ios-off-set-edit",
                        rev_base,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-shared".to_string(),
                            workout_id: "workout-shared".to_string(),
                            reps: Some(9),
                            ..Default::default()
                        }),
                    ),
                    // Review: add new imported-workout review + edit shared.effort
                    mut_op(
                        "ios-off-review-new",
                        rev_base,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-ios-offline".to_string(),
                            target_kind: Some("imported_workout".to_string()),
                            ecosystem: Some(Some("ios".to_string())),
                            external_workout_id: Some(Some("hk-ext-1".to_string())),
                            effort: Some(Some(8)),
                            notes: Some("Solid iOS offline review".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "ios-off-review-edit",
                        rev_base,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-shared".to_string(),
                            effort: Some(Some(8)),
                            ..Default::default()
                        }),
                    ),
                    // Preference: new iOS pref
                    mut_op(
                        "ios-off-pref",
                        rev_base,
                        TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                            scope: "global".to_string(),
                            pref_key: "ios_auto_timer".to_string(),
                            value: json!(true),
                        }),
                    ),
                    // Triage decision: new pair A
                    mut_op(
                        "ios-off-triage",
                        rev_base,
                        TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                            ios_workout_id: "ios-pair-a".to_string(),
                            android_workout_id: "and-pair-a".to_string(),
                            decision: "pair".to_string(),
                        }),
                    ),
                    // Day-plan override: new date
                    mut_op(
                        "ios-off-dpo",
                        rev_base,
                        TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                            date: "2026-09-02".to_string(),
                            day_plan_kind: "rest".to_string(),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert!(ios_offline.conflicts.is_empty());

    // Android also pushes offline edits from the SAME rev_base (disjoint fields + distinct entities).
    let and_offline = android
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "two-client-and-offline".to_string(),
                client_sent_at: Some("2026-09-01T08:05:00Z".to_string()),
                mutations: vec![
                    // Gym: create new + edit shared.unit (disjoint from shared.name!)
                    mut_op(
                        "and-off-gym-new",
                        rev_base,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-and-offline".to_string(),
                            name: Some("Hotel Gym".to_string()),
                            unit: Some("kg".to_string()),
                            equipment: Some(json!(["cables"])),
                            bar_range: Some(json!({"min": 20, "max": 140})),
                            dumbbell_range: Some(json!({"min": 2, "max": 30})),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "and-off-gym-edit",
                        rev_base,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-shared".to_string(),
                            unit: Some("kg".to_string()),
                            ..Default::default()
                        }),
                    ),
                    // Routine: create new + edit shared.name (disjoint from shared.minutes!)
                    mut_op(
                        "and-off-routine-new",
                        rev_base,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-and-offline".to_string(),
                            name: Some("Full Body".to_string()),
                            split: Some("Full".to_string()),
                            minutes: Some(60),
                            unit: Some("kg".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "and-off-routine-edit",
                        rev_base,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-shared".to_string(),
                            name: Some("Upper Hypertrophy".to_string()),
                            ..Default::default()
                        }),
                    ),
                    // Workout: create new + edit shared.split (disjoint from shared.minutes!)
                    mut_op(
                        "and-off-workout-new",
                        rev_base,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-and-offline".to_string(),
                            status: Some("completed".to_string()),
                            gym_id: Some("gym-and-offline".to_string()),
                            split: Some("Legs".to_string()),
                            minutes: Some(55),
                            plan: Some(json!({"split": "Legs"})),
                            started_at: Some("2026-09-01T09:00:00Z".to_string()),
                            finished_at: Some(Some("2026-09-01T09:55:00Z".to_string())),
                            origin_record_id: Some("workout-and-offline".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "and-off-workout-edit",
                        rev_base,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-shared".to_string(),
                            split: Some("Push".to_string()),
                            ..Default::default()
                        }),
                    ),
                    // Set: add distinct set to shared workout + edit shared.load (disjoint from shared.reps!)
                    mut_op(
                        "and-off-set-new",
                        rev_base,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-and-offline".to_string(),
                            workout_id: "workout-shared".to_string(),
                            completed_index: Some(2),
                            exercise: Some("overheadPress".to_string()),
                            load: Some(115.0),
                            reps: Some(6),
                            is_warmup: Some(false),
                            reps_in_reserve: Some(Some(2)),
                            logged_at: Some("2026-09-01T08:12:00Z".to_string()),
                        }),
                    ),
                    mut_op(
                        "and-off-set-edit",
                        rev_base,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-shared".to_string(),
                            workout_id: "workout-shared".to_string(),
                            load: Some(190.0),
                            ..Default::default()
                        }),
                    ),
                    // Review: add new + edit shared.notes (disjoint from shared.effort!)
                    mut_op(
                        "and-off-review-new",
                        rev_base,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-and-offline".to_string(),
                            target_kind: Some("training_workout".to_string()),
                            training_workout_id: Some(Some("workout-and-offline".to_string())),
                            effort: Some(Some(9)),
                            notes: Some("Tough leg day".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "and-off-review-edit",
                        rev_base,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-shared".to_string(),
                            notes: Some("Android updated notes".to_string()),
                            ..Default::default()
                        }),
                    ),
                    // Preference: new Android pref
                    mut_op(
                        "and-off-pref",
                        rev_base,
                        TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                            scope: "global".to_string(),
                            pref_key: "android_haptics".to_string(),
                            value: json!("strong"),
                        }),
                    ),
                    // Triage decision: new pair B
                    mut_op(
                        "and-off-triage",
                        rev_base,
                        TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                            ios_workout_id: "ios-pair-b".to_string(),
                            android_workout_id: "and-pair-b".to_string(),
                            decision: "keep_separate".to_string(),
                        }),
                    ),
                    // Day-plan override: new date
                    mut_op(
                        "and-off-dpo",
                        rev_base,
                        TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                            date: "2026-09-03".to_string(),
                            day_plan_kind: "cardio".to_string(),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert!(
        and_offline.conflicts.is_empty(),
        "disjoint offline edits must merge with zero conflicts"
    );

    ios.pull_and_apply(&app).await;
    android.pull_and_apply(&app).await;
    assert_eq!(ios.canonical_snapshot(), android.canonical_snapshot());
    // Verify disjoint merges landed on BOTH clients.
    assert_eq!(ios.gyms["gym-shared"].name, "Garage Rack");
    assert_eq!(ios.gyms["gym-shared"].unit, "kg");
    assert_eq!(ios.routines["routine-shared"].name, "Upper Hypertrophy");
    assert_eq!(ios.routines["routine-shared"].minutes, 55);
    assert_eq!(ios.workouts["workout-shared"].split, "Push");
    assert_eq!(ios.workouts["workout-shared"].minutes, 50);
    assert_eq!(ios.sets["set-shared"].load, 190.0);
    assert_eq!(ios.sets["set-shared"].reps, 9);
    assert_eq!(ios.reviews["review-shared"].effort, Some(8));
    assert_eq!(ios.reviews["review-shared"].notes, "Android updated notes");
    assert_eq!(ios.gyms.len(), 3);
    assert_eq!(ios.routines.len(), 3);
    assert_eq!(ios.workouts.len(), 3);
    assert_eq!(ios.sets.len(), 3);
    assert_eq!(ios.reviews.len(), 3);
    assert_eq!(ios.preferences.len(), 3);
    assert_eq!(ios.triage_decisions.len(), 3);
    assert_eq!(ios.day_plan_overrides.len(), 3);

    // =========================================================================
    // PHASE C: Kill and replay with NO duplicates + follow-up edits
    // =========================================================================
    let rev_before_kill = ios.last_pulled_revision;
    let interrupted_batch = TrainingSyncPushRequest {
        batch_id: "kill-replay-batch-1".to_string(),
        client_sent_at: Some("2026-09-01T10:00:00Z".to_string()),
        mutations: vec![
            mut_op(
                "m-kill-set-1",
                rev_before_kill,
                TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "set-replay-1".to_string(),
                    workout_id: "workout-shared".to_string(),
                    completed_index: Some(3),
                    exercise: Some("inclineBench".to_string()),
                    load: Some(155.0),
                    reps: Some(10),
                    is_warmup: Some(false),
                    reps_in_reserve: Some(Some(2)),
                    logged_at: Some("2026-09-01T10:00:00Z".to_string()),
                }),
            ),
            mut_op(
                "m-kill-routine-1",
                rev_before_kill,
                TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                    id: "routine-replay-1".to_string(),
                    name: Some("Kill Replay Routine".to_string()),
                    split: Some("Arms".to_string()),
                    minutes: Some(35),
                    unit: Some("lb".to_string()),
                    ..Default::default()
                }),
            ),
            mut_op(
                "m-kill-pref-1",
                rev_before_kill,
                TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                    scope: "global".to_string(),
                    pref_key: "replay_marker".to_string(),
                    value: json!("v1"),
                }),
            ),
        ],
    };

    let first_attempt = ios.push(&app, &interrupted_batch).await;
    assert!(!first_attempt.idempotent_replay);
    assert_eq!(first_attempt.vault_revision, rev_before_kill + 1);
    assert!(first_attempt.conflicts.is_empty());

    // Simulate process kill before iOS records the ACK: replay exact same batch_id + mutation_ids twice!
    let replay_1 = ios.push(&app, &interrupted_batch).await;
    let replay_2 = ios.push(&app, &interrupted_batch).await;
    assert!(replay_1.idempotent_replay);
    assert!(replay_2.idempotent_replay);
    assert_eq!(replay_1.vault_revision, first_attempt.vault_revision);
    assert_eq!(replay_2.vault_revision, first_attempt.vault_revision);
    assert_eq!(replay_1.outcomes.len(), first_attempt.outcomes.len());

    // Follow-up edit after replay succeeds cleanly with no duplicates!
    let followup_resp = ios
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "post-kill-followup-1".to_string(),
                client_sent_at: Some("2026-09-01T10:02:00Z".to_string()),
                mutations: vec![
                    mut_op(
                        "m-followup-edit-set",
                        replay_2.vault_revision,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-replay-1".to_string(),
                            workout_id: "workout-shared".to_string(),
                            load: Some(165.0),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "m-followup-add-set",
                        replay_2.vault_revision,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-replay-2".to_string(),
                            workout_id: "workout-shared".to_string(),
                            completed_index: Some(4),
                            exercise: Some("inclineBench".to_string()),
                            load: Some(165.0),
                            reps: Some(8),
                            is_warmup: Some(false),
                            reps_in_reserve: Some(Some(1)),
                            logged_at: Some("2026-09-01T10:02:00Z".to_string()),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert!(!followup_resp.idempotent_replay);
    assert_eq!(followup_resp.vault_revision, first_attempt.vault_revision + 1);
    assert!(followup_resp.conflicts.is_empty());

    // Verify full pull has ZERO duplicate sets/routines/prefs and both clients converge.
    let full_check = android.pull_raw(&app, 0).await;
    let set_ids: BTreeSet<&str> = full_check.sets.iter().map(|s| s.id.as_str()).collect();
    assert_eq!(full_check.sets.len(), set_ids.len());
    assert_eq!(full_check.sets.len(), 5);
    assert_eq!(full_check.routines.len(), 4);

    ios.pull_and_apply(&app).await;
    android.pull_and_apply(&app).await;
    assert_eq!(ios.canonical_snapshot(), android.canonical_snapshot());
    assert_eq!(android.sets["set-replay-1"].load, 165.0);
    assert!(android.sets.contains_key("set-replay-2"));

    // =========================================================================
    // PHASE D: Conflicts surfacing on BOTH clients & resolving cleanly on BOTH
    // =========================================================================
    let rev_pre_conflict = ios.last_pulled_revision;

    // iOS pushes first across all 8 entity types.
    let ios_conf_push = ios
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "conf-ios-batch".to_string(),
                client_sent_at: None,
                mutations: vec![
                    mut_op(
                        "c-ios-gym",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-shared".to_string(),
                            name: Some("iOS Gym Name".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-ios-routine",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-shared".to_string(),
                            minutes: Some(60),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-ios-workout",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-shared".to_string(),
                            split: Some("Upper Push".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-ios-set",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-shared".to_string(),
                            workout_id: "workout-shared".to_string(),
                            load: Some(200.0),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-ios-review",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-shared".to_string(),
                            notes: Some("iOS conflict notes".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-ios-pref",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                            scope: "global".to_string(),
                            pref_key: "rest_timer_sec".to_string(),
                            value: json!(150),
                        }),
                    ),
                    mut_op(
                        "c-ios-triage",
                        rev_pre_conflict,
                        TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                            ios_workout_id: seeded_triage_ios.clone(),
                            android_workout_id: seeded_triage_and.clone(),
                            decision: "pair".to_string(),
                        }),
                    ),
                    mut_op(
                        "c-ios-dpo",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                            date: "2026-09-01".to_string(),
                            day_plan_kind: "rest".to_string(),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert!(ios_conf_push.conflicts.is_empty());

    // Android pushes competing edits to the EXACT same fields from stale rev_pre_conflict.
    let and_conf_push = android
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "conf-and-batch".to_string(),
                client_sent_at: None,
                mutations: vec![
                    mut_op(
                        "c-and-gym",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertGym(GymUpsertPayload {
                            id: "gym-shared".to_string(),
                            name: Some("Android Gym Name".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-and-routine",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                            id: "routine-shared".to_string(),
                            minutes: Some(70),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-and-workout",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                            id: "workout-shared".to_string(),
                            split: Some("Upper Pull".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-and-set",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertSet(SetUpsertPayload {
                            id: "set-shared".to_string(),
                            workout_id: "workout-shared".to_string(),
                            load: Some(215.0),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-and-review",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                            review_id: "review-shared".to_string(),
                            notes: Some("Android conflict notes".to_string()),
                            ..Default::default()
                        }),
                    ),
                    mut_op(
                        "c-and-pref",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                            scope: "global".to_string(),
                            pref_key: "rest_timer_sec".to_string(),
                            value: json!(180),
                        }),
                    ),
                    mut_op(
                        "c-and-triage",
                        rev_pre_conflict,
                        TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                            ios_workout_id: seeded_triage_ios.clone(),
                            android_workout_id: seeded_triage_and.clone(),
                            decision: "keep_separate".to_string(),
                        }),
                    ),
                    mut_op(
                        "c-and-dpo",
                        rev_pre_conflict,
                        TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                            date: "2026-09-01".to_string(),
                            day_plan_kind: "cardio".to_string(),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert_eq!(and_conf_push.conflicts.len(), 7);
    assert!(and_conf_push
        .conflicts
        .iter()
        .all(|c| c.conflict_kind == ConflictKind::ConcurrentFieldEdit));

    // Both clients pull AND list conflicts -> BOTH observe all 7 identical open conflicts!
    ios.pull_and_apply(&app).await;
    android.pull_and_apply(&app).await;
    assert_eq!(ios.open_conflicts.len(), 7);
    assert_eq!(android.open_conflicts.len(), 7);
    assert_eq!(
        ios.open_conflicts.keys().collect::<Vec<_>>(),
        android.open_conflicts.keys().collect::<Vec<_>>()
    );

    let ios_clist = ios.list_conflicts(&app, "open").await;
    let and_clist = android.list_conflicts(&app, "open").await;
    assert_eq!(ios_clist.open_count, 7);
    assert_eq!(and_clist.open_count, 7);

    // Resolve conflicts from BOTH clients using KeepAccepted, ApplyIncoming, and Custom!
    let find_cid = |etype: &str| -> String {
        ios_clist
            .conflicts
            .iter()
            .find(|c| c.entity_type == etype)
            .unwrap()
            .conflict_id
            .clone()
    };

    // iOS resolves gym (KeepAccepted), routine (ApplyIncoming), workout (Custom), set (Custom).
    let r_gym = ios
        .resolve_conflict(
            &app,
            &find_cid("gym"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::KeepAccepted,
                custom_value: None,
            },
        )
        .await;
    assert_eq!(r_gym.conflict.status, ConflictStatus::ResolvedKeepAccepted);

    let r_routine = ios
        .resolve_conflict(
            &app,
            &find_cid("routine"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::ApplyIncoming,
                custom_value: None,
            },
        )
        .await;
    assert_eq!(
        r_routine.conflict.status,
        ConflictStatus::ResolvedApplyIncoming
    );

    let r_workout = ios
        .resolve_conflict(
            &app,
            &find_cid("workout"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::Custom,
                custom_value: Some(json!("Full Upper")),
            },
        )
        .await;
    assert_eq!(r_workout.conflict.status, ConflictStatus::ResolvedCustom);

    let r_set = ios
        .resolve_conflict(
            &app,
            &find_cid("set"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::Custom,
                custom_value: Some(json!(207.5)),
            },
        )
        .await;
    assert_eq!(r_set.conflict.status, ConflictStatus::ResolvedCustom);

    // Android resolves review (ApplyIncoming), triage_decision (ApplyIncoming), day_plan_override (KeepAccepted).
    let r_review = android
        .resolve_conflict(
            &app,
            &find_cid("review"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::ApplyIncoming,
                custom_value: None,
            },
        )
        .await;
    assert_eq!(
        r_review.conflict.status,
        ConflictStatus::ResolvedApplyIncoming
    );

    let r_triage = android
        .resolve_conflict(
            &app,
            &find_cid("triage_decision"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::ApplyIncoming,
                custom_value: None,
            },
        )
        .await;
    assert_eq!(
        r_triage.conflict.status,
        ConflictStatus::ResolvedApplyIncoming
    );

    let r_dpo = android
        .resolve_conflict(
            &app,
            &find_cid("day_plan_override"),
            &ResolveConflictRequest {
                choice: ConflictResolutionChoice::KeepAccepted,
                custom_value: None,
            },
        )
        .await;
    assert_eq!(r_dpo.conflict.status, ConflictStatus::ResolvedKeepAccepted);

    // Both clients pull and confirm 0 open conflicts and exact resolved convergence!
    let ios_res_delta = ios.pull_and_apply(&app).await;
    let and_res_delta = android.pull_and_apply(&app).await;
    assert!(ios_res_delta.open_conflicts.is_empty());
    assert!(and_res_delta.open_conflicts.is_empty());
    assert_eq!(ios_res_delta.resolved_conflicts.len(), 7);
    assert_eq!(and_res_delta.resolved_conflicts.len(), 7);
    assert_eq!(ios.list_conflicts(&app, "open").await.open_count, 0);
    assert_eq!(android.list_conflicts(&app, "open").await.open_count, 0);
    assert_eq!(ios.canonical_snapshot(), android.canonical_snapshot());

    assert_eq!(android.gyms["gym-shared"].name, "iOS Gym Name");
    assert_eq!(android.routines["routine-shared"].minutes, 70);
    assert_eq!(android.workouts["workout-shared"].split, "Full Upper");
    assert_eq!(android.sets["set-shared"].load, 207.5);
    assert_eq!(android.reviews["review-shared"].notes, "Android conflict notes");
    assert_eq!(
        android.preferences[&preference_entity_id("global", "rest_timer_sec")].value,
        json!(150)
    );
    assert_eq!(
        android.triage_decisions[&triage_pair_key(&seeded_triage_ios, &seeded_triage_and)]
            .decision,
        "keep_separate"
    );
    assert_eq!(android.day_plan_overrides["2026-09-01"].kind, "rest");

    // =========================================================================
    // PHASE E: EVERY tombstone type supported by training sync propagates and
    // stays deleted (never resurrecting)
    // =========================================================================
    // Seed a dedicated child set on `workout-and-offline` so deleting `workout-and-offline`
    // also proves cascade tombstoning of child sets + child review (`review-and-offline`).
    let rev_pre_cascade_seed = ios.last_pulled_revision;
    let cascade_seed = ios
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "tomb-cascade-seed".to_string(),
                client_sent_at: None,
                mutations: vec![mut_op(
                    "m-cascade-child-set",
                    rev_pre_cascade_seed,
                    TrainingMutationOp::UpsertSet(SetUpsertPayload {
                        id: "set-cascade-child".to_string(),
                        workout_id: "workout-and-offline".to_string(),
                        completed_index: Some(0),
                        exercise: Some("backSquat".to_string()),
                        load: Some(265.0),
                        reps: Some(5),
                        is_warmup: Some(false),
                        reps_in_reserve: Some(Some(2)),
                        logged_at: Some("2026-09-01T11:00:00Z".to_string()),
                    }),
                )],
            },
        )
        .await;
    assert!(cascade_seed.conflicts.is_empty());

    ios.pull_and_apply(&app).await;
    android.pull_and_apply(&app).await;
    let rev_pre_delete = ios.last_pulled_revision;

    // iOS deletes ALL 7 tombstonable training entity types (+ triage_decision "undo").
    let del_push = ios
        .push(
            &app,
            &TrainingSyncPushRequest {
                batch_id: "delete-all-7-tombstone-types".to_string(),
                client_sent_at: Some("2026-09-01T12:00:00Z".to_string()),
                mutations: vec![
                    mut_op(
                        "del-gym",
                        rev_pre_delete,
                        TrainingMutationOp::DeleteGym {
                            id: "gym-ios-offline".to_string(),
                        },
                    ),
                    mut_op(
                        "del-routine",
                        rev_pre_delete,
                        TrainingMutationOp::DeleteRoutine {
                            id: "routine-ios-offline".to_string(),
                        },
                    ),
                    mut_op(
                        "del-set",
                        rev_pre_delete,
                        TrainingMutationOp::DeleteSet {
                            id: "set-ios-offline".to_string(),
                        },
                    ),
                    mut_op(
                        "del-review",
                        rev_pre_delete,
                        TrainingMutationOp::DeleteReview {
                            review_id: "review-ios-offline".to_string(),
                        },
                    ),
                    mut_op(
                        "del-workout",
                        rev_pre_delete,
                        TrainingMutationOp::DeleteWorkout {
                            id: "workout-and-offline".to_string(),
                        },
                    ),
                    mut_op(
                        "del-pref",
                        rev_pre_delete,
                        TrainingMutationOp::DeletePreference {
                            scope: "global".to_string(),
                            pref_key: "ios_auto_timer".to_string(),
                        },
                    ),
                    mut_op(
                        "del-dpo",
                        rev_pre_delete,
                        TrainingMutationOp::DeleteDayPlanOverride {
                            date: "2026-09-02".to_string(),
                        },
                    ),
                    mut_op(
                        "undo-triage",
                        rev_pre_delete,
                        TrainingMutationOp::TriageDecision(TriageDecisionPayload {
                            ios_workout_id: "ios-pair-a".to_string(),
                            android_workout_id: "and-pair-a".to_string(),
                            decision: "undo".to_string(),
                        }),
                    ),
                ],
            },
        )
        .await;
    assert_eq!(del_push.outcomes.len(), 8);
    for outcome in &del_push.outcomes[..7] {
        assert_eq!(
            outcome.status,
            MutationOutcomeStatus::Deleted,
            "expected Deleted for {}:{}",
            outcome.entity_type,
            outcome.entity_id
        );
    }
    assert_eq!(del_push.outcomes[7].status, MutationOutcomeStatus::Applied);

    // Receiving client (Android) pulls incrementally and receives ALL 7 tombstone types
    // (plus cascaded child set + review from workout deletion) and deletes every single one locally!
    let and_tomb_delta = android.pull_and_apply(&app).await;
    let tomb_types: BTreeSet<&str> = and_tomb_delta
        .tombstones
        .iter()
        .map(|t| t.entity_type.as_str())
        .collect();
    let expected_tomb_types: BTreeSet<&str> = [
        "gym",
        "routine",
        "workout",
        "set",
        "preference",
        "review",
        "day_plan_override",
    ]
    .into_iter()
    .collect();
    assert_eq!(
        tomb_types, expected_tomb_types,
        "every tombstonable training entity type must propagate to the receiving client"
    );
    // Verify workout cascade tombstones also propagated for child set and child review!
    assert!(and_tomb_delta
        .tombstones
        .iter()
        .any(|t| t.entity_type == "set" && t.entity_id == "set-cascade-child"));
    assert!(and_tomb_delta
        .tombstones
        .iter()
        .any(|t| t.entity_type == "review" && t.entity_id == "review-and-offline"));

    // Verify Android local replica removed every deleted entity and applied triage undo.
    assert!(!android.gyms.contains_key("gym-ios-offline"));
    assert!(!android.routines.contains_key("routine-ios-offline"));
    assert!(!android.sets.contains_key("set-ios-offline"));
    assert!(!android.sets.contains_key("set-cascade-child"));
    assert!(!android.reviews.contains_key("review-ios-offline"));
    assert!(!android.reviews.contains_key("review-and-offline"));
    assert!(!android.workouts.contains_key("workout-and-offline"));
    assert!(!android
        .preferences
        .contains_key(&preference_entity_id("global", "ios_auto_timer")));
    assert!(!android.day_plan_overrides.contains_key("2026-09-02"));
    assert_eq!(
        android.triage_decisions[&triage_pair_key("ios-pair-a", "and-pair-a")].decision,
        "undo"
    );

    // 1. Stale background replay (has_user_edit: false, base_revision = rev_pre_delete)
    //    for EVERY ONE of the 7 tombstoned types MUST return RejectedTombstoneNoOp and NEVER resurrect!
    let stale_noop_batch = TrainingSyncPushRequest {
        batch_id: "stale-noop-all-7".to_string(),
        client_sent_at: None,
        mutations: vec![
            TrainingSyncMutation {
                mutation_id: "sn-gym".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertGym(GymUpsertPayload {
                    id: "gym-ios-offline".to_string(),
                    name: Some("Travel Gym".to_string()),
                    ..Default::default()
                }),
            },
            TrainingSyncMutation {
                mutation_id: "sn-routine".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                    id: "routine-ios-offline".to_string(),
                    name: Some("Lower A".to_string()),
                    ..Default::default()
                }),
            },
            TrainingSyncMutation {
                mutation_id: "sn-workout".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                    id: "workout-and-offline".to_string(),
                    split: Some("Legs".to_string()),
                    ..Default::default()
                }),
            },
            TrainingSyncMutation {
                mutation_id: "sn-set".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "set-ios-offline".to_string(),
                    workout_id: "workout-shared".to_string(),
                    load: Some(195.0),
                    ..Default::default()
                }),
            },
            TrainingSyncMutation {
                mutation_id: "sn-pref".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                    scope: "global".to_string(),
                    pref_key: "ios_auto_timer".to_string(),
                    value: json!(true),
                }),
            },
            TrainingSyncMutation {
                mutation_id: "sn-review".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                    review_id: "review-ios-offline".to_string(),
                    notes: Some("Solid iOS offline review".to_string()),
                    ..Default::default()
                }),
            },
            TrainingSyncMutation {
                mutation_id: "sn-dpo".to_string(),
                base_revision: rev_pre_delete,
                has_user_edit: false,
                changed_fields: None,
                op: TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-09-02".to_string(),
                    day_plan_kind: "rest".to_string(),
                }),
            },
        ],
    };
    let stale_noop_resp = android.push(&app, &stale_noop_batch).await;
    assert_eq!(stale_noop_resp.outcomes.len(), 7);
    assert!(stale_noop_resp.conflicts.is_empty());
    for o in &stale_noop_resp.outcomes {
        assert_eq!(
            o.status,
            MutationOutcomeStatus::RejectedTombstoneNoOp,
            "stale no-op on deleted {}:{} must be rejected",
            o.entity_type,
            o.entity_id
        );
    }

    // 2. Stale offline USER EDIT (has_user_edit: true, base_revision = rev_pre_delete)
    //    for EVERY ONE of the 7 tombstoned types MUST NOT silently resurrect — it must
    //    surface `StaleUpdateOnDeletedEntity` conflicts and keep every entity deleted!
    let stale_edit_batch = TrainingSyncPushRequest {
        batch_id: "stale-edit-all-7".to_string(),
        client_sent_at: None,
        mutations: vec![
            mut_op(
                "se-gym",
                rev_pre_delete,
                TrainingMutationOp::UpsertGym(GymUpsertPayload {
                    id: "gym-ios-offline".to_string(),
                    name: Some("Edited Deleted Gym".to_string()),
                    ..Default::default()
                }),
            ),
            mut_op(
                "se-routine",
                rev_pre_delete,
                TrainingMutationOp::UpsertRoutine(RoutineUpsertPayload {
                    id: "routine-ios-offline".to_string(),
                    name: Some("Edited Deleted Routine".to_string()),
                    ..Default::default()
                }),
            ),
            mut_op(
                "se-workout",
                rev_pre_delete,
                TrainingMutationOp::UpsertWorkout(WorkoutUpsertPayload {
                    id: "workout-and-offline".to_string(),
                    split: Some("Edited Deleted Workout".to_string()),
                    ..Default::default()
                }),
            ),
            mut_op(
                "se-set",
                rev_pre_delete,
                TrainingMutationOp::UpsertSet(SetUpsertPayload {
                    id: "set-ios-offline".to_string(),
                    workout_id: "workout-shared".to_string(),
                    load: Some(225.0),
                    ..Default::default()
                }),
            ),
            mut_op(
                "se-pref",
                rev_pre_delete,
                TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
                    scope: "global".to_string(),
                    pref_key: "ios_auto_timer".to_string(),
                    value: json!(false),
                }),
            ),
            mut_op(
                "se-review",
                rev_pre_delete,
                TrainingMutationOp::UpsertReview(ReviewUpsertPayload {
                    review_id: "review-ios-offline".to_string(),
                    notes: Some("Edited deleted review".to_string()),
                    ..Default::default()
                }),
            ),
            mut_op(
                "se-dpo",
                rev_pre_delete,
                TrainingMutationOp::UpsertDayPlanOverride(DayPlanOverrideUpsertPayload {
                    date: "2026-09-02".to_string(),
                    day_plan_kind: "cardio".to_string(),
                }),
            ),
        ],
    };
    let stale_edit_resp = android.push(&app, &stale_edit_batch).await;
    assert_eq!(stale_edit_resp.conflicts.len(), 6);
    assert!(stale_edit_resp
        .conflicts
        .iter()
        .all(|c| c.conflict_kind == ConflictKind::StaleUpdateOnDeletedEntity));

    // Resolve all 6 tombstone conflicts with KeepAccepted (keep deleted).
    for c in &stale_edit_resp.conflicts {
        let res = ios
            .resolve_conflict(
                &app,
                &c.conflict_id,
                &ResolveConflictRequest {
                    choice: ConflictResolutionChoice::KeepAccepted,
                    custom_value: None,
                },
            )
            .await;
        assert_eq!(res.conflict.status, ConflictStatus::ResolvedKeepAccepted);
    }

    // Both clients pull incrementally AND verify a full pull from revision 0:
    // NONE of the 7 deleted entities (nor cascaded children) ever resurrected!
    ios.pull_and_apply(&app).await;
    android.pull_and_apply(&app).await;
    assert_eq!(ios.canonical_snapshot(), android.canonical_snapshot());
    assert!(ios.open_conflicts.is_empty());
    assert!(android.open_conflicts.is_empty());

    let full_ios = ios.pull_raw(&app, 0).await;
    let full_and = android.pull_raw(&app, 0).await;
    assert_eq!(full_ios.current_revision, full_and.current_revision);
    assert!(full_ios.open_conflicts.is_empty());
    assert!(full_and.open_conflicts.is_empty());

    // Confirm deleted entities are absent from live records on full pull.
    assert!(!full_ios.gyms.iter().any(|g| g.id == "gym-ios-offline"));
    assert!(!full_ios
        .routines
        .iter()
        .any(|r| r.id == "routine-ios-offline"));
    assert!(!full_ios
        .workouts
        .iter()
        .any(|w| w.id == "workout-and-offline"));
    assert!(!full_ios
        .sets
        .iter()
        .any(|s| s.id == "set-ios-offline" || s.id == "set-cascade-child"));
    assert!(!full_ios
        .reviews
        .iter()
        .any(|r| r.review_id == "review-ios-offline" || r.review_id == "review-and-offline"));
    assert!(!full_ios
        .preferences
        .iter()
        .any(|p| p.scope == "global" && p.pref_key == "ios_auto_timer"));
    assert!(!full_ios
        .day_plan_overrides
        .iter()
        .any(|d| d.date == "2026-09-02"));

    // Confirm all 7 tombstone types remain persisted on the server.
    let persisted_tomb_types: BTreeSet<&str> = full_ios
        .tombstones
        .iter()
        .map(|t| t.entity_type.as_str())
        .collect();
    assert_eq!(persisted_tomb_types, expected_tomb_types);
}

#[tokio::test]
async fn offline_field_edits_survive_clock_skew_and_replay_without_review() {
    let key = MasterKey::from_bytes([0x54; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner = state.owner_token.clone();
    let app = build_router(state);
    let ios = SimulatedPhoneClient::pair(&app, &owner, "ios-a", "ios", "iPhone Duo", false).await;
    let pixel =
        SimulatedPhoneClient::pair(&app, &owner, "android-b", "android", "Pixel", true).await;
    let path = "/api/v1/sync/training/push";
    // Both changes precede sync. The faster phone clock is six hours ahead, but
    // that phone edited the name earlier and the setting later. Delivery order
    // cannot decide either field.
    for (phone, id, sample, gym_edit, setting_edit) in [
        (
            &ios,
            "a",
            "2026-06-15T12:00:00Z",
            "2026-06-15T11:59:00Z",
            "2026-06-15T11:40:00Z",
        ),
        (
            &pixel,
            "b",
            "2026-06-15T18:00:00Z",
            "2026-06-15T17:45:00Z",
            "2026-06-15T17:58:00Z",
        ),
    ] {
        let batch = json!({
            "batch_id":id, "client_clock":sample,
            "field_edits":{"gym":{"name":gym_edit}, "pref":{"value":setting_edit}},
            "mutations":[
                {"mutation_id":"gym","base_revision":0,"op":{"kind":"upsert_gym","id":"shared",
                 "name":id,"unit":"lb","equipment":[],"bar_range":{},"dumbbell_range":{}}},
                {"mutation_id":"pref","base_revision":0,"op":{"kind":"upsert_preference",
                 "scope":"strength_profile","pref_key":"default","value":{"fixture":id}}}
            ]
        });
        for replay in [false, true] {
            let response: TrainingSyncPushResponse = phone.post_e2ee(&app, path, &batch).await;
            assert_eq!(response.idempotent_replay, replay);
            assert!(response.conflicts.is_empty());
        }
    }
    for phone in [&ios, &pixel] {
        let delta = phone.pull_raw(&app, 1).await;
        assert_eq!(delta.gyms[0].name, "a");
        assert_eq!(delta.preferences[0].value["fixture"], "b");
        assert!(delta.open_conflicts.is_empty());
        assert_eq!(delta.resolved_conflicts.len(), 2);
        assert_eq!(phone.list_conflicts(&app, "open").await.open_count, 0);
    }
}
