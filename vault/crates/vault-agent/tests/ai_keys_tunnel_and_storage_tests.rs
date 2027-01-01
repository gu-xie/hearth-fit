//! Relay tunnel, SQLCipher isolation, encrypted backup exclusion, and full export
//! zero-leak tests for `VaultAiKeyStore` + `dispatch_tunnel_request` (issue #90).

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use pulsebridge_core::db::Database;
use pulsebridge_core::e2ee::{
    open_authenticated_envelope, seal_authenticated_envelope, sha256_hex, E2eeEnvelope, E2eeKeypair,
};
use pulsebridge_core::export::export_full_vault;
use pulsebridge_server::control_plane::DEFAULT_CONTROL_PLANE_URL;
use pulsebridge_server::{build_router, AppState};
use pulsebridge_vault::dispatch::dispatch_tunnel_request;
use pulsebridge_vault::protocol::TunnelHttpRequestFrame;
use pulsebridge_vault::storage::{VaultAiKeyStore, VaultConfig, VaultPaths};
use std::collections::BTreeMap;
use std::fs;
use std::sync::Arc;

const E2EE_CT: &str = "application/vnd.pulsebridge.e2ee+json";
const FAKE_RELAY_TEST_KEY: &str = "FAKE_TEST_GEMINI_KEY_RELAY_TUNNEL_9876";

#[tokio::test]
async fn relay_tunnel_traffic_sqlcipher_db_backups_and_exports_never_contain_plaintext_ai_key() {
    let dir = tempfile::tempdir().unwrap();
    let paths = VaultPaths::new(dir.path().to_path_buf());
    paths.ensure_dir().unwrap();
    paths.save_config(&VaultConfig::default()).unwrap();
    let (master_key, _, _) = paths.load_or_create_master_key().unwrap();

    let db = Database::open_file(&paths.db_path, &master_key).unwrap();
    let phone_kp = E2eeKeypair::generate();
    let phone_token = "relay_test_phone_token";
    db.conn()
        .execute(
            "INSERT INTO devices (id, ecosystem, device_tier, display_name, api_token_hash, e2ee_public_key_hex, created_at)
             VALUES ('relay_phone_1', 'ios', 'phone', 'Relay Phone', ?1, ?2, '2026-12-31T00:00:00Z')",
            [sha256_hex(phone_token.as_bytes()), phone_kp.public_hex()],
        )
        .unwrap();

    let state = AppState::with_account_config(
        db,
        &master_key,
        Some(paths.db_path.clone()),
        None,
        false,
        Arc::new(paths.clone()),
        DEFAULT_CONTROL_PLANE_URL.to_string(),
        "Test Mac Vault".to_string(),
        false,
    )
    .unwrap()
    .with_ai_key_store(Arc::new(VaultAiKeyStore::new(paths.clone())));
    let owner_tok = state.owner_token.clone();
    let vault_pub = state.e2ee.public_hex();
    let router = build_router(state.clone());

    // 1. Tunnel rejects plaintext POST on /api/v1/sync/ai-keys/gemini with 415.
    let plain_resp = dispatch_tunnel_request(
        router.clone(),
        TunnelHttpRequestFrame {
            kind: "http_request".to_string(),
            request_id: "req-plain-ai".to_string(),
            method: "POST".to_string(),
            path: "/api/v1/sync/ai-keys/gemini".to_string(),
            query: String::new(),
            headers: BTreeMap::from([
                ("authorization".to_string(), format!("Bearer {phone_token}")),
                ("content-type".to_string(), "application/json".to_string()),
            ]),
            body_base64: BASE64.encode(
                serde_json::json!({ "api_key": FAKE_RELAY_TEST_KEY }).to_string(),
            ),
        },
    )
    .await;
    assert_eq!(plain_resp.status, 415);

    // 2. Tunnel rejects owner token on /api/v1/sync/ai-keys with 403.
    let owner_hdr_resp = dispatch_tunnel_request(
        router.clone(),
        TunnelHttpRequestFrame {
            kind: "http_request".to_string(),
            request_id: "req-owner-ai".to_string(),
            method: "GET".to_string(),
            path: "/api/v1/sync/ai-keys".to_string(),
            query: String::new(),
            headers: BTreeMap::from([
                ("authorization".to_string(), format!("Bearer {phone_token}")),
                ("x-pulsebridge-owner-token".to_string(), owner_tok),
            ]),
            body_base64: String::new(),
        },
    )
    .await;
    assert_eq!(owner_hdr_resp.status, 403);

    // 3. Valid v2 E2EE POST through relay tunnel stores key in VaultAiKeyStore (outside SQLCipher).
    let req_env = seal_authenticated_envelope(
        &phone_kp,
        &vault_pub,
        "relay_phone_1",
        "POST",
        "/api/v1/sync/ai-keys/gemini",
        &serde_json::to_vec(&serde_json::json!({
            "api_key": FAKE_RELAY_TEST_KEY,
            "if_absent": true
        }))
        .unwrap(),
    )
    .unwrap();
    let req_frame = TunnelHttpRequestFrame {
        kind: "http_request".to_string(),
        request_id: "req-save-ai".to_string(),
        method: "POST".to_string(),
        path: "/api/v1/sync/ai-keys/gemini".to_string(),
        query: String::new(),
        headers: BTreeMap::from([
            ("authorization".to_string(), format!("Bearer {phone_token}")),
            ("x-pulsebridge-e2ee".to_string(), "1".to_string()),
            ("content-type".to_string(), E2EE_CT.to_string()),
            ("accept".to_string(), E2EE_CT.to_string()),
        ]),
        body_base64: BASE64.encode(serde_json::to_vec(&req_env).unwrap()),
    };
    let req_frame_json = serde_json::to_string(&req_frame).unwrap();
    assert!(
        !req_frame_json.contains(FAKE_RELAY_TEST_KEY),
        "plaintext AI key must never appear in relay request frame"
    );

    let save_frame = dispatch_tunnel_request(router.clone(), req_frame).await;
    assert_eq!(save_frame.status, 200);
    let save_frame_json = serde_json::to_string(&save_frame).unwrap();
    let save_body_decoded = BASE64.decode(&save_frame.body_base64).unwrap();
    assert!(!save_frame_json.contains(FAKE_RELAY_TEST_KEY));
    assert!(!String::from_utf8_lossy(&save_body_decoded).contains(FAKE_RELAY_TEST_KEY));

    let save_resp_env: E2eeEnvelope = serde_json::from_slice(&save_body_decoded).unwrap();
    let save_plain = open_authenticated_envelope(
        &phone_kp,
        &vault_pub,
        "POST",
        "/api/v1/sync/ai-keys/gemini",
        &save_resp_env,
    )
    .unwrap();
    let save_parsed: serde_json::Value = serde_json::from_slice(&save_plain).unwrap();
    assert_eq!(save_parsed["outcome"], "stored");
    assert_eq!(save_parsed["api_key"], FAKE_RELAY_TEST_KEY);
    assert_eq!(save_parsed["last4"], "9876");

    // 4. Valid v2 E2EE GET through relay tunnel returns encrypted key, zero plaintext in relay frame.
    let get_frame = dispatch_tunnel_request(
        router,
        TunnelHttpRequestFrame {
            kind: "http_request".to_string(),
            request_id: "req-get-ai".to_string(),
            method: "GET".to_string(),
            path: "/api/v1/sync/ai-keys".to_string(),
            query: String::new(),
            headers: BTreeMap::from([
                ("authorization".to_string(), format!("Bearer {phone_token}")),
                ("x-pulsebridge-e2ee".to_string(), "1".to_string()),
                ("accept".to_string(), E2EE_CT.to_string()),
            ]),
            body_base64: String::new(),
        },
    )
    .await;
    assert_eq!(get_frame.status, 200);
    let get_body_decoded = BASE64.decode(&get_frame.body_base64).unwrap();
    assert!(!String::from_utf8_lossy(&get_body_decoded).contains(FAKE_RELAY_TEST_KEY));

    // 5. Inspect on-disk artifacts:
    // - ai_keys_meta.json contains ONLY metadata (never the key!)
    let meta_raw = fs::read_to_string(paths.root.join("ai_keys_meta.json")).unwrap();
    assert!(!meta_raw.contains(FAKE_RELAY_TEST_KEY));
    assert!(meta_raw.contains("9876"));

    // - pulsebridge.db raw bytes NEVER contain the key
    let db_bytes = fs::read(&paths.db_path).unwrap();
    assert!(
        !String::from_utf8_lossy(&db_bytes).contains(FAKE_RELAY_TEST_KEY),
        "SQLCipher DB file must never contain AI key"
    );

    // - Encrypted vault backup strictly excludes AI key files and metadata
    let bak_dir = tempfile::tempdir().unwrap();
    paths.backup_encrypted_vault(bak_dir.path()).unwrap();
    assert!(!bak_dir.path().join("ai_keys").exists());
    assert!(!bak_dir.path().join("ai_keys_meta.json").exists());
    for entry in fs::read_dir(bak_dir.path()).unwrap() {
        let path = entry.unwrap().path();
        if path.is_file() {
            let bytes = fs::read(&path).unwrap();
            assert!(
                !String::from_utf8_lossy(&bytes).contains(FAKE_RELAY_TEST_KEY),
                "Backup file {} must never contain AI key",
                path.display()
            );
        }
    }

    // - Full vault JSON export NEVER contains the key
    let export_json = {
        let db_guard = state.db.lock().unwrap();
        serde_json::to_string(&export_full_vault(&db_guard).unwrap()).unwrap()
    };
    assert!(!export_json.contains(FAKE_RELAY_TEST_KEY));
}
