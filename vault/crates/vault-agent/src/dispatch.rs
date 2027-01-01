//! In-process Axum router dispatch for `TunnelHttpRequestFrame`.
//! Enforces:
//! - Unspoofable `x-pulsebridge-relayed: 1` marker so Axum enforces mandatory E2EE over Cloudflare relay.
//! - Rejects unbounded SSE endpoints (`/api/v1/events`) over HTTP-over-WS frames (events stay local).
//! - Enforces a strict 20-second timeout and 16 MiB body cap so no abandoned request can leak Vault tasks.

use crate::protocol::{TunnelHttpRequestFrame, TunnelHttpResponseFrame};
use axum::body::Body;
use axum::Router;
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use http::header::{HeaderName, HeaderValue};
use http::{Method, Request};
use http_body_util::{BodyExt, Limited};
use std::collections::BTreeMap;
use std::time::Duration;
use tower::ServiceExt;

const MAX_TUNNEL_RESPONSE_BYTES: usize = 16 * 1024 * 1024;
const TUNNEL_DISPATCH_TIMEOUT: Duration = Duration::from_secs(20);
const E2EE_CONTENT_TYPE: &str = "application/vnd.pulsebridge.e2ee+json";

fn json_error_frame(request_id: String, status: u16, msg: &str) -> TunnelHttpResponseFrame {
    TunnelHttpResponseFrame {
        kind: "http_response".to_string(),
        request_id,
        status,
        headers: BTreeMap::from([("content-type".to_string(), "application/json".to_string())]),
        body_base64: BASE64.encode(format!(r#"{{"error":"{msg}"}}"#)),
    }
}

fn is_forbidden_dashboard_canonical_path(path: &str) -> bool {
    let lower = path.to_ascii_lowercase();
    lower == "/api/v1/canonical"
        || lower.starts_with("/api/v1/canonical/")
        || lower == "/api/v1/dashboard/canonical"
        || lower.starts_with("/api/v1/dashboard/canonical/")
}

fn is_canonical_sync_path(path: &str) -> bool {
    path == "/api/v1/sync/canonical" || path.starts_with("/api/v1/sync/canonical/")
}

fn is_ai_keys_sync_path(path: &str) -> bool {
    path == "/api/v1/sync/ai-keys" || path.starts_with("/api/v1/sync/ai-keys/")
}

pub async fn dispatch_tunnel_request(
    router: Router,
    frame: TunnelHttpRequestFrame,
) -> TunnelHttpResponseFrame {
    let request_id = frame.request_id.clone();

    // Prevent infinite SSE streams from leaking unbounded tasks inside tunnel dispatch (H11).
    if frame.path == "/api/v1/events" || frame.path.starts_with("/api/v1/events/") {
        return json_error_frame(
            request_id,
            501,
            "SSE over HTTP-tunnel disabled; live events stream via WebSocket sse_event frames",
        );
    }

    // The old owner-token dashboard remains LAN/Tailscale only.
    if !(frame.path.starts_with("/api/v1/sync/")
        || matches!(
            frame.path.as_str(),
            "/healthz" | "/api/v1/healthz" | "/api/v1/devices/pair/complete"
        )
        || (frame.path.starts_with("/api/v1/workouts/")
            && frame.path.ends_with("/route")
            && frame.path.split('/').count() == 6))
    {
        return json_error_frame(request_id, 403, "Remote owner access is disabled");
    }

    // Canonical phone feed must NEVER traverse dashboard/owner paths.
    if is_forbidden_dashboard_canonical_path(&frame.path) {
        return json_error_frame(
            request_id,
            403,
            "Canonical phone feed is isolated from dashboard paths",
        );
    }

    let method = match Method::from_bytes(frame.method.as_bytes()) {
        Ok(m) => m,
        Err(_) => return json_error_frame(request_id, 400, "invalid HTTP method"),
    };

    // Defense-in-depth enforcement on `/api/v1/sync/canonical/*` and `/api/v1/sync/ai-keys*`
    // inside tunnel dispatch: reject owner/dashboard tokens and reject plaintext mutations
    // before entering Axum.
    if is_canonical_sync_path(&frame.path) || is_ai_keys_sync_path(&frame.path) {
        if frame
            .headers
            .keys()
            .any(|k| k.eq_ignore_ascii_case("x-pulsebridge-owner-token"))
        {
            return json_error_frame(
                request_id,
                403,
                "Device sync routes reject owner/dashboard tokens",
            );
        }
        if matches!(
            method,
            Method::POST | Method::PUT | Method::PATCH | Method::DELETE
        ) {
            let has_e2ee_ct = frame.headers.iter().any(|(k, v)| {
                k.eq_ignore_ascii_case("content-type") && v.starts_with(E2EE_CONTENT_TYPE)
            });
            if !has_e2ee_ct {
                return json_error_frame(
                    request_id,
                    415,
                    "Mandatory v2 E2EE envelope required on device sync routes",
                );
            }
        }
    }

    let uri = if frame.query.is_empty() {
        frame.path.clone()
    } else if frame.query.starts_with('?') {
        format!("{}{}", frame.path, frame.query)
    } else {
        format!("{}?{}", frame.path, frame.query)
    };

    let body_bytes = if frame.body_base64.is_empty() {
        Vec::new()
    } else {
        match BASE64.decode(&frame.body_base64) {
            Ok(b) => b,
            Err(_) => return json_error_frame(request_id, 400, "invalid base64 body"),
        }
    };

    let mut builder = Request::builder()
        .method(method)
        .uri(&uri)
        .header("host", "127.0.0.1");
    for (k, v) in &frame.headers {
        let lower = k.to_ascii_lowercase();
        // Strip host/origin and any spoofed internal relay marker.
        if lower == "host" || lower == "origin" || lower == "x-pulsebridge-relayed" {
            continue;
        }
        if let (Ok(name), Ok(val)) = (
            HeaderName::from_bytes(lower.as_bytes()),
            HeaderValue::from_str(v),
        ) {
            builder = builder.header(name, val);
        }
    }
    // Inject trusted marker so Axum enforces mandatory E2EE on relayed sync endpoints (C2).
    builder = builder.header("x-pulsebridge-relayed", "1");

    let Ok(req) = builder.body(Body::from(body_bytes)) else {
        return json_error_frame(request_id, 500, "failed to construct request");
    };

    let dispatch_future = async move {
        let Ok(resp) = router.oneshot(req).await;
        let status = resp.status().as_u16();
        let mut out_headers = BTreeMap::new();
        for (name, val) in resp.headers() {
            if let Ok(s) = val.to_str() {
                out_headers.insert(name.as_str().to_ascii_lowercase(), s.to_string());
            }
        }
        let limited = Limited::new(resp.into_body(), MAX_TUNNEL_RESPONSE_BYTES);
        match limited.collect().await {
            Ok(c) => Ok((status, out_headers, c.to_bytes())),
            Err(_) => Err((502u16, "response body read failed or exceeded 16 MiB limit")),
        }
    };

    match tokio::time::timeout(TUNNEL_DISPATCH_TIMEOUT, dispatch_future).await {
        Ok(Ok((status, out_headers, collected))) => TunnelHttpResponseFrame {
            kind: "http_response".to_string(),
            request_id,
            status,
            headers: out_headers,
            body_base64: BASE64.encode(&collected),
        },
        Ok(Err((status, msg))) => json_error_frame(request_id, status, msg),
        Err(_) => json_error_frame(request_id, 504, "vault local dispatch timeout"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn owner_and_admin_routes_never_reach_the_local_router_from_a_relay() {
        for path in [
            "/api/v1/overview",
            "/api/v1/export/full",
            "/api/v1/pause",
            "/api/v1/devices",
            "/api/v1/policy",
            "/api/v1/triage",
            "/api/v1/workouts",
        ] {
            let response = dispatch_tunnel_request(
                Router::new(),
                TunnelHttpRequestFrame {
                    kind: "http_request".into(),
                    request_id: "test".into(),
                    method: "GET".into(),
                    path: path.into(),
                    query: String::new(),
                    body_base64: String::new(),
                    headers: BTreeMap::from([("x-pulsebridge-owner-token".into(), "local".into())]),
                },
            )
            .await;
            assert_eq!(response.status, 403);
        }
    }
    use pulsebridge_core::canonical_triage::{
        CanonicalFeedResponse, CanonicalHealthIngestRequest, CanonicalHealthIngestResponse,
    };
    use pulsebridge_core::db::{Database, MasterKey};
    use pulsebridge_core::e2ee::{
        open_authenticated_envelope, seal_authenticated_envelope, sha256_hex, E2eeEnvelope,
        E2eeKeypair,
    };
    use pulsebridge_server::{build_router, AppState};

    #[tokio::test]
    async fn dispatch_tunnel_request_enforces_mandatory_e2ee_and_blocks_dashboard_canonical_paths()
    {
        let key = MasterKey::from_bytes([0x77; 32]);
        let db = Database::open_in_memory(&key).unwrap();
        let phone_kp = E2eeKeypair::generate();
        let phone_token = "tunnel_device_token_1";
        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, api_token_hash, e2ee_public_key_hex, created_at)
                 VALUES ('tunnel_phone_1', 'ios', 'phone', 'Tunnel Phone', ?1, ?2, '2026-06-29T00:00:00Z')",
                [sha256_hex(phone_token.as_bytes()), phone_kp.public_hex()],
            )
            .unwrap();

        let state = AppState::new(db, &key, None, None, false).unwrap();
        let owner_tok = state.owner_token.clone();
        let vault_pub = state.e2ee.public_hex();
        let router = build_router(state);

        // 1. Forbidden dashboard canonical paths MUST return 403.
        for bad_path in ["/api/v1/canonical/feed", "/api/v1/dashboard/canonical/feed"] {
            let resp = dispatch_tunnel_request(
                router.clone(),
                TunnelHttpRequestFrame {
                    kind: "http_request".to_string(),
                    request_id: "req-dash".to_string(),
                    method: "GET".to_string(),
                    path: bad_path.to_string(),
                    query: String::new(),
                    headers: BTreeMap::from([(
                        "authorization".to_string(),
                        format!("Bearer {owner_tok}"),
                    )]),
                    body_base64: String::new(),
                },
            )
            .await;
            assert_eq!(resp.status, 403);
        }

        // 2. Canonical sync path with x-pulsebridge-owner-token MUST return 403.
        let owner_hdr_resp = dispatch_tunnel_request(
            router.clone(),
            TunnelHttpRequestFrame {
                kind: "http_request".to_string(),
                request_id: "req-owner-hdr".to_string(),
                method: "GET".to_string(),
                path: "/api/v1/sync/canonical/feed".to_string(),
                query: "date=2026-06-29".to_string(),
                headers: BTreeMap::from([
                    ("authorization".to_string(), format!("Bearer {phone_token}")),
                    ("x-pulsebridge-owner-token".to_string(), owner_tok.clone()),
                ]),
                body_base64: String::new(),
            },
        )
        .await;
        assert_eq!(owner_hdr_resp.status, 403);

        // 3. Plaintext POST to /api/v1/sync/canonical/triage MUST return 415.
        let plain_post_resp = dispatch_tunnel_request(
            router.clone(),
            TunnelHttpRequestFrame {
                kind: "http_request".to_string(),
                request_id: "req-plain".to_string(),
                method: "POST".to_string(),
                path: "/api/v1/sync/canonical/triage".to_string(),
                query: String::new(),
                headers: BTreeMap::from([
                    ("authorization".to_string(), format!("Bearer {phone_token}")),
                    ("content-type".to_string(), "application/json".to_string()),
                ]),
                body_base64: BASE64.encode(b"{}"),
            },
        )
        .await;
        assert_eq!(plain_post_resp.status, 415);

        // 4. Valid authenticated GET /api/v1/sync/canonical/feed returns v2 E2EE envelope.
        let feed_resp = dispatch_tunnel_request(
            router.clone(),
            TunnelHttpRequestFrame {
                kind: "http_request".to_string(),
                request_id: "req-feed".to_string(),
                method: "GET".to_string(),
                path: "/api/v1/sync/canonical/feed".to_string(),
                query: "date=2026-06-29".to_string(),
                headers: BTreeMap::from([(
                    "authorization".to_string(),
                    format!("Bearer {phone_token}"),
                )]),
                body_base64: String::new(),
            },
        )
        .await;
        assert_eq!(feed_resp.status, 200);
        assert!(feed_resp
            .headers
            .get("content-type")
            .is_some_and(|ct| ct.starts_with(E2EE_CONTENT_TYPE)));
        let env: E2eeEnvelope =
            serde_json::from_slice(&BASE64.decode(&feed_resp.body_base64).unwrap()).unwrap();
        let plain = open_authenticated_envelope(
            &phone_kp,
            &vault_pub,
            "GET",
            "/api/v1/sync/canonical/feed",
            &env,
        )
        .unwrap();
        let feed: CanonicalFeedResponse = serde_json::from_slice(&plain).unwrap();
        assert!(feed.read_only_health);

        // 5. Valid v2 E2EE POST /api/v1/sync/canonical/health succeeds & returns v2 E2EE response.
        let req_env = seal_authenticated_envelope(
            &phone_kp,
            &vault_pub,
            "tunnel_phone_1",
            "POST",
            "/api/v1/sync/canonical/health",
            &serde_json::to_vec(&CanonicalHealthIngestRequest::default()).unwrap(),
        )
        .unwrap();
        let health_resp = dispatch_tunnel_request(
            router,
            TunnelHttpRequestFrame {
                kind: "http_request".to_string(),
                request_id: "req-health".to_string(),
                method: "POST".to_string(),
                path: "/api/v1/sync/canonical/health".to_string(),
                query: String::new(),
                headers: BTreeMap::from([
                    ("authorization".to_string(), format!("Bearer {phone_token}")),
                    ("content-type".to_string(), E2EE_CONTENT_TYPE.to_string()),
                ]),
                body_base64: BASE64.encode(serde_json::to_vec(&req_env).unwrap()),
            },
        )
        .await;
        assert_eq!(health_resp.status, 200);
        let resp_env: E2eeEnvelope =
            serde_json::from_slice(&BASE64.decode(&health_resp.body_base64).unwrap()).unwrap();
        let resp_plain = open_authenticated_envelope(
            &phone_kp,
            &vault_pub,
            "POST",
            "/api/v1/sync/canonical/health",
            &resp_env,
        )
        .unwrap();
        let parsed: CanonicalHealthIngestResponse = serde_json::from_slice(&resp_plain).unwrap();
        assert!(parsed.read_only_health);
    }
}
