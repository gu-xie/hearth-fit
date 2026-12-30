//! In-process Axum router dispatch for `TunnelHttpRequestFrame`.
//! Enforces:
//! - Unspoofable `x-pulsebridge-relayed: 1` marker so Axum enforces mandatory E2EE over Cloudflare relay.
//! - Rejects unbounded SSE endpoints (`/api/v1/events`) over HTTP-over-WS frames (events use `sse_event` frames).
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

fn json_error_frame(request_id: String, status: u16, msg: &str) -> TunnelHttpResponseFrame {
    TunnelHttpResponseFrame {
        kind: "http_response".to_string(),
        request_id,
        status,
        headers: BTreeMap::from([("content-type".to_string(), "application/json".to_string())]),
        body_base64: BASE64.encode(format!(r#"{{"error":"{msg}"}}"#)),
    }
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

    let method = match Method::from_bytes(frame.method.as_bytes()) {
        Ok(m) => m,
        Err(_) => return json_error_frame(request_id, 400, "invalid HTTP method"),
    };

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

    let mut builder = Request::builder().method(method).uri(&uri).header("host", "127.0.0.1");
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
