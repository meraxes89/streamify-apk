//! Port of `server/src/slices/auth/routes.js` — optional Room PIN
//! authentication.
//!
//! * `POST /api/auth/join`: constant-time PIN comparison, per-IP rate
//!   limiting (10 attempts / 60 s), `HttpOnly; SameSite=Strict` cookie
//!   (`streamify_pin`, Path=/api, 30 days), plus Bearer / `x-room-pin`
//!   header support on every other protected route.
//! * All `/api/*` routes except `/api/health`, `/api/capabilities` and
//!   `/api/auth/join` are protected when a PIN is configured.
//! * WebSocket room-sync upgrades bypass the hook exactly like the Node
//!   raw-server upgrade handler (Fastify hooks do not run for upgrades).

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::Instant;

use axum::body::Bytes;
use axum::extract::State;
use axum::http::{header, HeaderValue, Method, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;

use crate::state::AppState;
use crate::util::constant_time_equals;

const RATE_WINDOW_MS: u64 = 60_000;
const MAX_ATTEMPTS: u32 = 10;
const COOKIE_MAX_AGE_SECS: u64 = 2_592_000; // 30 days

#[derive(Default)]
pub struct AuthState {
    attempts_by_ip: Mutex<HashMap<String, (Instant /*window_start*/, u32 /*count*/)>>,
}

impl AuthState {
    pub fn new() -> Self {
        Self::default()
    }

    /// Returns `Ok(())` when the attempt is allowed, or the remaining
    /// status for a rate-limited request.
    fn consume_attempt(&self, ip: &str) -> Result<(), StatusCode> {
        let mut map = self.attempts_by_ip.lock().unwrap();
        let now = Instant::now();
        match map.get_mut(ip) {
            Some((window_start, count))
                if (now.duration_since(*window_start).as_millis() as u64) < RATE_WINDOW_MS =>
            {
                if *count >= MAX_ATTEMPTS {
                    Err(StatusCode::TOO_MANY_REQUESTS)
                } else {
                    *count += 1;
                    Ok(())
                }
            }
            _ => {
                map.insert(ip.to_string(), (now, 1));
                Ok(())
            }
        }
    }

    fn clear_attempts(&self, ip: &str) {
        self.attempts_by_ip.lock().unwrap().remove(ip);
    }
}

/// Extract the PIN from a JSON body `{ "pin": ... }` or the `?pin=` query.
fn extract_pin(body: &[u8], content_type: Option<&HeaderValue>, query_pin: Option<&str>) -> String {
    let is_json = content_type
        .and_then(|v| v.to_str().ok())
        .map(|v| v.to_ascii_lowercase().contains("application/json"))
        .unwrap_or(false);
    if is_json {
        if let Ok(value) = serde_json::from_slice::<serde_json::Value>(body) {
            if let Some(pin) = value.get("pin").and_then(|p| p.as_str()) {
                return pin.trim().to_string();
            }
            // Non-string pins are stringified like Node's String(body.pin).
            if let Some(pin) = value.get("pin") {
                return plain_stringify(pin);
            }
        }
    }
    query_pin.unwrap_or("").trim().to_string()
}

/// `String(x)` semantics for the small set of JSON types a PIN could be.
fn plain_stringify(v: &serde_json::Value) -> String {
    match v {
        serde_json::Value::String(s) => s.clone(),
        serde_json::Value::Number(n) => n.to_string(),
        serde_json::Value::Bool(b) => b.to_string(),
        serde_json::Value::Null => String::new(),
        other => other.to_string(),
    }
}

/// `POST /api/auth/join` (only registered when a PIN is configured).
pub async fn join(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
    remote: Option<axum::extract::Extension<crate::state::RemoteAddr>>,
    query: axum::extract::Query<std::collections::HashMap<String, String>>,
    body: Bytes,
) -> Response {
    let Some(room_pin) = state.config.room_pin.clone() else {
        return not_found();
    };

    let ip = state.client_ip(&headers, remote.map(|r| r.0.0));
    if state.auth.consume_attempt(&ip).is_err() {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(serde_json::json!({
                "error": true,
                "message": "Too many authentication attempts. Try again later."
            })),
        )
            .into_response();
    }

    let content_type = headers.get(header::CONTENT_TYPE).cloned();
    let input_pin = extract_pin(&body, content_type.as_ref(), query.get("pin").map(String::as_str));

    if !constant_time_equals(&input_pin, &room_pin) {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({
                "error": true,
                "message": "Invalid Room PIN"
            })),
        )
            .into_response();
    }

    state.auth.clear_attempts(&ip);

    let cookie = format!(
        "streamify_pin={room_pin}; Path=/api; HttpOnly; SameSite=Strict; Max-Age={COOKIE_MAX_AGE_SECS}"
    );
    let mut response = Json(serde_json::json!({
        "ok": true,
        "status": "authenticated",
    }))
    .into_response();
    if let Ok(value) = HeaderValue::from_str(&cookie) {
        response
            .headers_mut()
            .insert(header::SET_COOKIE, value);
    }
    response
}

fn not_found() -> Response {
    (
        StatusCode::NOT_FOUND,
        Json(serde_json::json!({ "error": "Not Found" })),
    )
        .into_response()
}

/// Extract the cookie value for `streamify_pin` from a Cookie header.
fn cookie_pin(headers: &axum::http::HeaderMap) -> String {
    let raw = headers
        .get(header::COOKIE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    for part in raw.split(';') {
        let part = part.trim();
        if let Some(value) = part.strip_prefix("streamify_pin=") {
            return value.to_string();
        }
    }
    String::new()
}

/// The `onRequest` auth hook (port of the Fastify hook in `authPlugin`).
///
/// Returns `Err(response)` for a rejected request.
pub fn check_auth(
    pin: &str,
    method: &Method,
    uri_path: &str,
    headers: &axum::http::HeaderMap,
    is_ws_upgrade: bool,
) -> Result<(), Response> {
    // Allow static assets, health, capabilities, and auth endpoints.
    if !uri_path.starts_with("/api/")
        || uri_path.starts_with("/api/health")
        || uri_path.starts_with("/api/capabilities")
        || uri_path.starts_with("/api/auth/join")
    {
        return Ok(());
    }

    // Raw WebSocket upgrades bypass Fastify hooks in the Node server
    // (the room sync handler lives on `fastify.server`'s 'upgrade'
    // event), so they must pass here too.
    if is_ws_upgrade {
        return Ok(());
    }
    let _ = method;

    let cookie_pin = cookie_pin(headers);
    let has_pin_cookie = constant_time_equals(&cookie_pin, pin);

    let auth_header = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    let bearer_pin = auth_header.strip_prefix("Bearer ").unwrap_or("");
    let header_pin = headers
        .get("x-room-pin")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    let has_pin_header =
        constant_time_equals(bearer_pin, pin) || constant_time_equals(header_pin, pin);

    if !has_pin_cookie && !has_pin_header {
        return Err((
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({
                "error": true,
                "message": "Authentication required. Submit Room PIN to /api/auth/join"
            })),
        )
            .into_response());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    fn headers_with(cookie: Option<&str>, bearer: Option<&str>, pin: Option<&str>) -> axum::http::HeaderMap {
        let mut h = axum::http::HeaderMap::new();
        if let Some(c) = cookie {
            h.insert(header::COOKIE, HeaderValue::from_str(c).unwrap());
        }
        if let Some(b) = bearer {
            h.insert(header::AUTHORIZATION, HeaderValue::from_str(b).unwrap());
        }
        if let Some(p) = pin {
            h.insert("x-room-pin", HeaderValue::from_str(p).unwrap());
        }
        h
    }

    #[test]
    fn constant_time_pin_compare() {
        assert!(constant_time_equals("4321", "4321"));
        assert!(!constant_time_equals("4321", "1234"));
    }

    #[test]
    fn auth_allows_public_paths() {
        let h = axum::http::HeaderMap::new();
        for path in ["/", "/index.html", "/api/health", "/api/capabilities", "/api/auth/join"] {
            assert!(check_auth("secret", &Method::GET, path, &h, false).is_ok(), "{path}");
        }
    }

    #[test]
    fn auth_blocks_unauthenticated_api() {
        let h = axum::http::HeaderMap::new();
        let res = check_auth("secret", &Method::GET, "/api/yt/search?q=x", &h, false);
        assert!(res.is_err());
        let resp = res.unwrap_err();
        assert_eq!(resp.status(), StatusCode::UNAUTHORIZED);
    }

    #[test]
    fn auth_accepts_cookie_bearer_and_header() {
        assert!(
            check_auth(
                "secret",
                &Method::GET,
                "/api/yt/search",
                &headers_with(Some("streamify_pin=secret"), None, None),
                false
            )
            .is_ok()
        );
        assert!(
            check_auth(
                "secret",
                &Method::GET,
                "/api/yt/search",
                &headers_with(None, Some("Bearer secret"), None),
                false
            )
            .is_ok()
        );
        assert!(
            check_auth(
                "secret",
                &Method::GET,
                "/api/yt/search",
                &headers_with(None, None, Some("secret")),
                false
            )
            .is_ok()
        );
    }

    #[test]
    fn auth_rejects_wrong_pin() {
        assert!(
            check_auth(
                "secret",
                &Method::GET,
                "/api/yt/search",
                &headers_with(Some("streamify_pin=wrong"), None, None),
                false
            )
            .is_err()
        );
    }

    #[test]
    fn auth_allows_ws_room_upgrade() {
        let mut h = headers_with(None, None, None);
        h.insert(header::UPGRADE, HeaderValue::from_static("websocket"));
        h.insert(header::CONNECTION, HeaderValue::from_static("Upgrade"));
        assert!(check_auth("secret", &Method::GET, "/api/room/abc/sync", &h, true).is_ok());
    }

    #[test]
    fn auth_non_api_paths_open() {
        let h = axum::http::HeaderMap::new();
        assert!(check_auth("secret", &Method::GET, "/app.js", &h, false).is_ok());
    }

    #[test]
    fn rate_limit_window() {
        let auth = AuthState::new();
        for _ in 0..10 {
            assert!(auth.consume_attempt("9.9.9.9").is_ok());
        }
        assert_eq!(auth.consume_attempt("9.9.9.9"), Err(StatusCode::TOO_MANY_REQUESTS));
        // Different IP is unaffected.
        assert!(auth.consume_attempt("8.8.8.8").is_ok());
        // Successful auth clears the window.
        auth.clear_attempts("8.8.8.8");
        assert!(auth.consume_attempt("8.8.8.8").is_ok());
    }

    #[tokio::test]
    async fn expired_window_resets() {
        let auth = AuthState::new();
        let mut map = auth.attempts_by_ip.lock().unwrap();
        map.insert("7.7.7.7".to_string(), (Instant::now() - Duration::from_millis(70_000), 10));
        drop(map);
        assert!(auth.consume_attempt("7.7.7.7").is_ok());
    }

    #[test]
    fn pin_extraction_body_and_query() {
        let ct = HeaderValue::from_static("application/json");
        let body = br#"{"pin": " 1234 "}"#;
        assert_eq!(extract_pin(body, Some(&ct), None), "1234");
        assert_eq!(extract_pin(b"", Some(&ct), Some("9999")), "9999");
        assert_eq!(extract_pin(b"{}", Some(&ct), None), "");
        // Non-JSON content type falls back to the query.
        let plain = HeaderValue::from_static("text/plain");
        assert_eq!(extract_pin(b"pin=1", Some(&plain), Some("4321")), "4321");
        // Numeric pin stringified.
        assert_eq!(extract_pin(br#"{"pin": 4321}"#, Some(&ct), None), "4321");
    }
}
