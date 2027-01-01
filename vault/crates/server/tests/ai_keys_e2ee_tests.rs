//! End-to-end tests for Mac Vault AI provider key sync over mandatory E2EE v2 (issue #90).
//!
//! Verifies:
//! - Rule 2: upload-if-absent, vault-wins when both have a key, neither configured.
//! - Rule 4: rotating or removing a key on the vault updates a second paired phone on next sync.
//! - Rule 5: revoking a phone rejects subsequent AI key sync with HTTP 403 `device_revoked`.
//! - Rule 7: owner/web dashboard endpoints never return the raw API key (metadata only).
//! - Non-goals / leak prevention: raw key never appears in plaintext E2EE wire traffic,
//!   SQLCipher database tables, diagnostics/audit logs, SSE events, or full vault JSON export.

use axum::body::Body;
use axum::http::{Method, Request, StatusCode};
use http_body_util::BodyExt;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, sha256_hex, E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::export::export_full_vault;
use pulsebridge_server::{build_router, AppState};
use serde_json::Value;
use tower::ServiceExt;

const E2EE_CT: &str = "application/vnd.pulsebridge.e2ee+json";
const FAKE_KEY_PHONE1: &str = "FAKE_TEST_GEMINI_KEY_PHONE_ONE_1111";
const FAKE_KEY_PHONE2: &str = "FAKE_TEST_GEMINI_KEY_PHONE_TWO_2222";
const FAKE_KEY_VAULT_ROTATED: &str = "FAKE_TEST_GEMINI_KEY_VAULT_ROT_3333";

struct EnrolledPhone {
    device_id: String,
    token: String,
    keypair: E2eeKeypair,
}

fn enroll_phone(db: &Database, device_id: &str, ecosystem: &str) -> EnrolledPhone {
    let keypair = E2eeKeypair::generate();
    let token = format!("tok_{device_id}_synthetic");
    db.conn()
        .execute(
            "INSERT INTO devices (id, ecosystem, device_tier, display_name, api_token_hash, e2ee_public_key_hex, created_at)
             VALUES (?1, ?2, 'phone', ?1, ?3, ?4, '2026-12-31T00:00:00Z')",
            [
                device_id,
                ecosystem,
                &sha256_hex(token.as_bytes()),
                &keypair.public_hex(),
            ],
        )
        .unwrap();
    EnrolledPhone {
        device_id: device_id.to_string(),
        token,
        keypair,
    }
}

async fn read_body_bytes(resp: axum::response::Response) -> Vec<u8> {
    resp.into_body().collect().await.unwrap().to_bytes().to_vec()
}

async fn e2ee_get_ai_keys(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
) -> (StatusCode, Vec<u8>, Option<Value>) {
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/ai-keys")
                .header("authorization", format!("Bearer {}", phone.token))
                .header("x-pulsebridge-e2ee", "1")
                .header("accept", E2EE_CT)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let raw = read_body_bytes(resp).await;
    if status == StatusCode::OK {
        let env: E2eeEnvelope = serde_json::from_slice(&raw).unwrap();
        let plain = open_authenticated_envelope(
            &phone.keypair,
            vault_pub,
            "GET",
            "/api/v1/sync/ai-keys",
            &env,
        )
        .unwrap();
        let parsed: Value = serde_json::from_slice(&plain).unwrap();
        (status, raw, Some(parsed))
    } else {
        (status, raw, None)
    }
}

async fn e2ee_post_ai_key(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    provider: &str,
    payload: &Value,
) -> (StatusCode, Vec<u8>, Vec<u8>, Option<Value>) {
    let path = format!("/api/v1/sync/ai-keys/{provider}");
    let env = seal_authenticated_envelope(
        &phone.keypair,
        vault_pub,
        &phone.device_id,
        "POST",
        &path,
        &serde_json::to_vec(payload).unwrap(),
    )
    .unwrap();
    let wire_req = serde_json::to_vec(&env).unwrap();
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(&path)
                .header("authorization", format!("Bearer {}", phone.token))
                .header("x-pulsebridge-e2ee", "1")
                .header("content-type", E2EE_CT)
                .header("accept", E2EE_CT)
                .body(Body::from(wire_req.clone()))
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let wire_resp = read_body_bytes(resp).await;
    if status == StatusCode::OK {
        let resp_env: E2eeEnvelope = serde_json::from_slice(&wire_resp).unwrap();
        let plain =
            open_authenticated_envelope(&phone.keypair, vault_pub, "POST", &path, &resp_env)
                .unwrap();
        let parsed: Value = serde_json::from_slice(&plain).unwrap();
        (status, wire_req, wire_resp, Some(parsed))
    } else {
        (status, wire_req, wire_resp, None)
    }
}

async fn e2ee_delete_ai_key(
    app: &axum::Router,
    phone: &EnrolledPhone,
    vault_pub: &str,
    provider: &str,
) -> (StatusCode, Option<Value>) {
    let path = format!("/api/v1/sync/ai-keys/{provider}/delete");
    let env = seal_authenticated_envelope(
        &phone.keypair,
        vault_pub,
        &phone.device_id,
        "POST",
        &path,
        b"{}",
    )
    .unwrap();
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(&path)
                .header("authorization", format!("Bearer {}", phone.token))
                .header("x-pulsebridge-e2ee", "1")
                .header("content-type", E2EE_CT)
                .header("accept", E2EE_CT)
                .body(Body::from(serde_json::to_vec(&env).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let wire_resp = read_body_bytes(resp).await;
    if status == StatusCode::OK {
        let resp_env: E2eeEnvelope = serde_json::from_slice(&wire_resp).unwrap();
        let plain =
            open_authenticated_envelope(&phone.keypair, vault_pub, "POST", &path, &resp_env)
                .unwrap();
        (status, Some(serde_json::from_slice(&plain).unwrap()))
    } else {
        (status, None)
    }
}

#[tokio::test]
async fn ai_keys_e2ee_link_rules_rotation_revocation_and_zero_plaintext_leaks() {
    let key = MasterKey::from_bytes([0x61; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let phone1 = enroll_phone(&db, "iphone_primary", "ios");
    let phone2 = enroll_phone(&db, "pixel_secondary", "android");

    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let mut sse_rx = state.events_tx.subscribe();
    let app = build_router(state.clone());

    // 1. Neither has a key initially.
    let (status, _, initial_fetch) = e2ee_get_ai_keys(&app, &phone1, &vault_pub).await;
    assert_eq!(status, StatusCode::OK);
    let gemini = &initial_fetch.unwrap()["providers"][0];
    assert_eq!(gemini["provider"], "gemini");
    assert_eq!(gemini["configured"], false);
    assert!(gemini.get("api_key").is_none());

    // 2. Rule 2a: Phone 1 has a key, vault has none -> upload with if_absent=true -> stored.
    let (status, wire_req, wire_resp, save_resp) = e2ee_post_ai_key(
        &app,
        &phone1,
        &vault_pub,
        "gemini",
        &serde_json::json!({ "api_key": FAKE_KEY_PHONE1, "if_absent": true }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    // Ciphertext wire traffic must NEVER contain the plaintext fake key!
    assert!(!String::from_utf8_lossy(&wire_req).contains(FAKE_KEY_PHONE1));
    assert!(!String::from_utf8_lossy(&wire_resp).contains(FAKE_KEY_PHONE1));

    let save_json = save_resp.unwrap();
    assert_eq!(save_json["outcome"], "stored");
    assert_eq!(save_json["api_key"], FAKE_KEY_PHONE1);
    assert_eq!(save_json["last4"], "1111");

    // Verify SSE event emitted metadata ONLY (never raw key).
    let evt = sse_rx.try_recv().unwrap();
    assert_eq!(evt.event, "ai_keys_changed");
    assert!(!evt.data.to_string().contains(FAKE_KEY_PHONE1));
    assert_eq!(evt.data["last4"], "1111");

    // 3. Rule 2b: Phone 2 also has its own key -> upload with if_absent=true -> vault_wins!
    let (status, wire_req2, wire_resp2, conflict_resp) = e2ee_post_ai_key(
        &app,
        &phone2,
        &vault_pub,
        "gemini",
        &serde_json::json!({ "api_key": FAKE_KEY_PHONE2, "if_absent": true }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert!(!String::from_utf8_lossy(&wire_req2).contains(FAKE_KEY_PHONE2));
    assert!(!String::from_utf8_lossy(&wire_resp2).contains(FAKE_KEY_PHONE1));
    let conflict_json = conflict_resp.unwrap();
    assert_eq!(conflict_json["outcome"], "vault_wins");
    assert_eq!(conflict_json["api_key"], FAKE_KEY_PHONE1);
    assert_eq!(conflict_json["last4"], "1111");

    // 4. Rule 7: Web dashboard owner GET /api/v1/ai-keys NEVER receives the raw key.
    let dash_get = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/ai-keys")
                .header("authorization", format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(dash_get.status(), StatusCode::OK);
    let dash_raw = String::from_utf8(read_body_bytes(dash_get).await).unwrap();
    assert!(!dash_raw.contains(FAKE_KEY_PHONE1));
    let dash_json: Value = serde_json::from_str(&dash_raw).unwrap();
    assert_eq!(dash_json["providers"][0]["configured"], true);
    assert_eq!(dash_json["providers"][0]["last4"], "1111");
    assert!(dash_json["providers"][0]["updated_at"].is_string());
    assert!(dash_json["providers"][0].get("api_key").is_none());

    // 5. Rule 4: Rotating key on the vault updates Phone 2 on its next sync.
    let rotate_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/ai-keys/gemini")
                .header("authorization", format!("Bearer {owner_tok}"))
                .header("content-type", "application/json")
                .body(Body::from(
                    serde_json::json!({ "api_key": FAKE_KEY_VAULT_ROTATED }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(rotate_resp.status(), StatusCode::OK);
    let rotate_raw = String::from_utf8(read_body_bytes(rotate_resp).await).unwrap();
    assert!(!rotate_raw.contains(FAKE_KEY_VAULT_ROTATED));

    let (status, wire_get2, fetch2) = e2ee_get_ai_keys(&app, &phone2, &vault_pub).await;
    assert_eq!(status, StatusCode::OK);
    assert!(!String::from_utf8_lossy(&wire_get2).contains(FAKE_KEY_VAULT_ROTATED));
    let fetched_item = &fetch2.unwrap()["providers"][0];
    assert_eq!(fetched_item["configured"], true);
    assert_eq!(fetched_item["api_key"], FAKE_KEY_VAULT_ROTATED);
    assert_eq!(fetched_item["last4"], "3333");

    // 6. Rule 5: Revoking Phone 2 blocks its next AI key sync with 403 `device_revoked`.
    let revoke_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/devices/pixel_secondary/revoke")
                .header("authorization", format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(revoke_resp.status(), StatusCode::OK);

    let (revoked_status, revoked_body, _) = e2ee_get_ai_keys(&app, &phone2, &vault_pub).await;
    assert_eq!(revoked_status, StatusCode::FORBIDDEN);
    assert!(String::from_utf8_lossy(&revoked_body).contains("device_revoked"));

    // 7. Rule 4 removal from paired Phone 1 clears vault key.
    let (del_status, del_json) = e2ee_delete_ai_key(&app, &phone1, &vault_pub, "gemini").await;
    assert_eq!(del_status, StatusCode::OK);
    assert_eq!(del_json.unwrap()["configured"], false);

    let (after_del_status, _, after_del_fetch) = e2ee_get_ai_keys(&app, &phone1, &vault_pub).await;
    assert_eq!(after_del_status, StatusCode::OK);
    assert_eq!(after_del_fetch.unwrap()["providers"][0]["configured"], false);

    // 8. Verify zero plaintext leakage in diagnostics, SQLCipher tables, and full vault JSON export.
    let diag_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/v1/diagnostics")
                .header("authorization", format!("Bearer {owner_tok}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(diag_resp.status(), StatusCode::OK);
    let diag_raw = String::from_utf8(read_body_bytes(diag_resp).await).unwrap();

    let export_raw = {
        let db_guard = state.db.lock().unwrap();
        let secrets_count: i64 = db_guard
            .conn()
            .query_row(
                "SELECT count(*) FROM secrets WHERE key LIKE '%ai%' OR key LIKE '%gemini%'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(secrets_count, 0, "AI keys must never be stored in SQLCipher secrets table");
        serde_json::to_string(&export_full_vault(&db_guard).unwrap()).unwrap()
    };

    for fake in [FAKE_KEY_PHONE1, FAKE_KEY_PHONE2, FAKE_KEY_VAULT_ROTATED] {
        assert!(!diag_raw.contains(fake), "diagnostics leaked AI key");
        assert!(!export_raw.contains(fake), "full vault export leaked AI key");
    }
}

#[tokio::test]
async fn ai_keys_device_routes_reject_plaintext_owner_tokens_and_forged_envelopes() {
    let key = MasterKey::from_bytes([0x62; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let phone = enroll_phone(&db, "iphone_security", "ios");
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let app = build_router(state);

    // Plaintext POST rejected with 415
    let plain_post = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/ai-keys/gemini")
                .header("authorization", format!("Bearer {}", phone.token))
                .header("content-type", "application/json")
                .body(Body::from(
                    serde_json::json!({ "api_key": FAKE_KEY_PHONE1 }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(plain_post.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);

    // Plaintext GET (Accept: application/json) rejected with 415
    let plain_get = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/ai-keys")
                .header("authorization", format!("Bearer {}", phone.token))
                .header("accept", "application/json")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(plain_get.status(), StatusCode::UNSUPPORTED_MEDIA_TYPE);

    // Owner token on device route rejected with 403
    let owner_on_device = app
        .clone()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/sync/ai-keys")
                .header("authorization", format!("Bearer {owner_tok}"))
                .header("x-pulsebridge-e2ee", "1")
                .header("accept", E2EE_CT)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(owner_on_device.status(), StatusCode::FORBIDDEN);

    // Forged envelope signed by rogue keypair rejected with 400
    let rogue = E2eeKeypair::generate();
    let forged = seal_authenticated_envelope(
        &rogue,
        &vault_pub,
        &phone.device_id,
        "POST",
        "/api/v1/sync/ai-keys/gemini",
        &serde_json::to_vec(&serde_json::json!({ "api_key": FAKE_KEY_PHONE1 })).unwrap(),
    )
    .unwrap();
    let forged_resp = app
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/sync/ai-keys/gemini")
                .header("authorization", format!("Bearer {}", phone.token))
                .header("content-type", E2EE_CT)
                .header("accept", E2EE_CT)
                .body(Body::from(serde_json::to_vec(&forged).unwrap()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(forged_resp.status(), StatusCode::BAD_REQUEST);
}
