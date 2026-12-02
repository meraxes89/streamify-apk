//! POST /api/auth/join. 1:1 port of the Node join route: per-IP rate
//! limiting (10/60 s), body-or-query PIN, HttpOnly cookie on success.

use axum::extract::{ConnectInfo, State};
use axum::http::{header, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::{json, Value};
use std::net::SocketAddr;

use crate::auth::constant_time_equals;
use crate::state::SharedAppState;
use crate::util::parse_query;

pub async fn join(
    State(state): State<SharedAppState>,
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    req: axum::http::Request<axum::body::Body>,
) -> Response {
    let Some(pin) = state.auth.pin().map(String::from) else {
        // No PIN configured: development mode — the Node server never
        // registers the route, so its not-found handler answers.
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "Not Found" })),
        )
            .into_response();
    };

    // Extract everything needed from `req` (headers, uri) before consuming
    // its body.
    let ip = client_ip(&state, &addr, &req);
    let query = parse_query(req.uri().query());
    let content_type_is_json = req
        .headers()
        .get(axum::http::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(|v| v.contains("application/json"))
        .unwrap_or(false);
    let body: Value = if content_type_is_json {
        let bytes = axum::body::to_bytes(req.into_body(), 1 << 20)
            .await
            .unwrap_or_default();
        serde_json::from_slice(&bytes).unwrap_or(Value::Null)
    } else {
        // Consume the empty body so `req` is fully owned afterwards.
        let _ = axum::body::to_bytes(req.into_body(), 0).await;
        Value::Null
    };

    let allowed = {
        let mut limiter = state
            .auth_rate_limiter
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        limiter.record_attempt(&ip)
    };
    if !allowed {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({
                "error": true,
                "message": "Too many authentication attempts. Try again later.",
            })),
        )
            .into_response();
    }

    let body_pin = body
        .get("pin")
        .and_then(|p| p.as_str())
        .map(String::from)
        .unwrap_or_default();
    let query_pin = query.get("pin").cloned().unwrap_or_default();
    let input_pin = if !body_pin.is_empty() {
        body_pin
    } else {
        query_pin
    };

    if !constant_time_equals(input_pin.trim(), &pin) {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": true, "message": "Invalid Room PIN" })),
        )
            .into_response();
    }

    // Success: clear the rate-limit record, set the cookie.
    {
        let mut limiter = state
            .auth_rate_limiter
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        limiter.clear(&ip);
    }

    let mut response = (
        StatusCode::OK,
        Json(json!({ "ok": true, "status": "authenticated" })),
    )
        .into_response();
    if let Some(cookie) = crate::auth::pin_cookie_header(&pin) {
        response
            .headers_mut()
            .insert(header::SET_COOKIE, cookie);
    }
    response
}

/// Pick the client IP used for the PIN rate limit. Forwarded headers are
/// trusted only when the proxy is explicitly trusted; otherwise they are
/// attacker-controlled and would let one caller use unlimited buckets.
fn resolve_client_ip(
    trust_proxy: bool,
    cf_ip: Option<&str>,
    forwarded_for: Option<&str>,
    peer_ip: &str,
) -> String {
    if trust_proxy {
        if let Some(cf) = cf_ip {
            let cf = cf.trim();
            if !cf.is_empty() {
                return cf.to_string();
            }
        }
        if let Some(first) = forwarded_for.and_then(|v| v.split(',').next()) {
            let first = first.trim();
            if !first.is_empty() {
                return first.to_string();
            }
        }
    }
    peer_ip.to_string()
}

fn client_ip(
    state: &SharedAppState,
    addr: &SocketAddr,
    req: &axum::http::Request<axum::body::Body>,
) -> String {
    let header = |name: &str| {
        req.headers()
            .get(name)
            .and_then(|v| v.to_str().ok())
            .map(String::from)
    };
    let cf = header("cf-connecting-ip");
    let xff = header("x-forwarded-for");
    resolve_client_ip(
        state.trust_proxy(),
        cf.as_deref(),
        xff.as_deref(),
        &addr.ip().to_string(),
    )
}

#[cfg(test)]
mod tests {
    use super::resolve_client_ip;

    #[test]
    fn forwarded_headers_are_ignored_without_a_trusted_proxy() {
        assert_eq!(
            resolve_client_ip(false, Some("1.1.1.1"), Some("2.2.2.2"), "9.9.9.9"),
            "9.9.9.9"
        );
    }

    #[test]
    fn forwarded_headers_are_used_with_a_trusted_proxy() {
        assert_eq!(
            resolve_client_ip(true, Some("1.1.1.1"), Some("2.2.2.2"), "9.9.9.9"),
            "1.1.1.1"
        );
        assert_eq!(
            resolve_client_ip(true, None, Some("2.2.2.2, 3.3.3.3"), "9.9.9.9"),
            "2.2.2.2"
        );
    }
}
