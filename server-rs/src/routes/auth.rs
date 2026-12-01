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

    let now = std::time::Instant::now();
    let allowed = {
        let mut limiter = state
            .auth_rate_limiter
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let record = limiter.record_attempt(&ip);
        let _ = now;
        record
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

fn client_ip(
    state: &SharedAppState,
    addr: &SocketAddr,
    req: &axum::http::Request<axum::body::Body>,
) -> String {
    if state.trust_proxy() {
        if let Some(cf) = req
            .headers()
            .get("cf-connecting-ip")
            .and_then(|v| v.to_str().ok())
        {
            return cf.to_string();
        }
    }
    req.headers()
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.split(',').next())
        .map(|v| v.trim().to_string())
        .unwrap_or_else(|| addr.ip().to_string())
}
