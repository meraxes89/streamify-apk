//! Optional Room PIN authentication. 1:1 port of
//! `server/src/slices/auth/routes.js`: constant-time PIN comparison,
//! per-IP rate limiting (10 attempts / 60 s), HttpOnly + SameSite=Strict
//! cookie (`streamify_pin`, Path=/api, 30 days), plus Bearer and
//! x-room-pin header support.

use std::collections::HashMap;
use std::time::{Duration, Instant};

use axum::extract::{Request, State};
use axum::http::{header, HeaderValue, StatusCode};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use serde_json::json;

/// Constant-time comparison (length check + XOR fold) mirroring the Node
/// `constantTimeEquals` semantics.
pub fn constant_time_equals(a: &str, b: &str) -> bool {
    let a = a.as_bytes();
    let b = b.as_bytes();
    if a.len() != b.len() {
        return false;
    }
    let mut diff: u8 = 0;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub struct AuthConfig {
    pin: Option<String>,
}

impl AuthConfig {
    pub fn from_env() -> Self {
        let pin = std::env::var("ROOM_PIN")
            .or_else(|_| std::env::var("STREAMIFY_PIN"))
            .map(|v| v.trim().to_string())
            .unwrap_or_default();
        Self {
            pin: if pin.is_empty() { None } else { Some(pin) },
        }
    }

    pub fn pin(&self) -> Option<&str> {
        self.pin.as_deref()
    }
}

#[derive(Default)]
pub struct RateLimiter {
    attempts: HashMap<String, (Instant, u32)>,
}

const RATE_WINDOW: Duration = Duration::from_secs(60);
const MAX_ATTEMPTS: u32 = 10;
/// Bound the table so a flood of distinct client IPs cannot grow it forever.
const MAX_TRACKED_IPS: usize = 1024;

impl RateLimiter {
    /// Check + count an attempt; returns false when the limit is exceeded.
    pub fn record_attempt(&mut self, ip: &str) -> bool {
        let now = Instant::now();
        match self.attempts.get_mut(ip) {
            Some(record) if now.duration_since(record.0) < RATE_WINDOW => {
                if record.1 >= MAX_ATTEMPTS {
                    return false;
                }
                record.1 += 1;
                true
            }
            _ => {
                if self.attempts.len() >= MAX_TRACKED_IPS {
                    self.attempts
                        .retain(|_, (at, _)| now.duration_since(*at) < RATE_WINDOW);
                }
                if self.attempts.len() >= MAX_TRACKED_IPS {
                    if let Some(oldest_ip) = self
                        .attempts
                        .iter()
                        .min_by_key(|(_, (at, _))| *at)
                        .map(|(k, _)| k.clone())
                    {
                        self.attempts.remove(&oldest_ip);
                    }
                }
                self.attempts.insert(ip.to_string(), (now, 1));
                true
            }
        }
    }

    /// Clear the record on success (mirrors `attemptsByIp.delete(ip)`).
    pub fn clear(&mut self, ip: &str) {
        self.attempts.remove(ip);
    }
}

fn parse_cookie_pin(cookie_header: &str) -> String {
    cookie_header
        .split(';')
        .map(|p| p.trim())
        .find_map(|p| p.strip_prefix("streamify_pin="))
        .map(|v| v.to_string())
        .unwrap_or_default()
}

/// Auth middleware: protects all /api/* routes except health, capabilities,
/// auth/join (and the room WS sync path, which the Node server upgrades
/// outside the Fastify hook pipeline).
pub async fn auth_middleware(
    State(state): State<crate::state::SharedAppState>,
    req: Request,
    next: Next,
) -> Response {
    let Some(pin) = state.auth.pin() else {
        // No PIN configured: development mode (open access).
        return next.run(req).await;
    };

    let path = req.uri().path();
    let exempt = !path.starts_with("/api/")
        || path.starts_with("/api/health")
        || path.starts_with("/api/capabilities")
        || path.starts_with("/api/auth/join")
        // Raw WS upgrades bypass Fastify hooks in the Node server; the axum
        // WS route must stay reachable without a PIN to preserve that
        // behavior.
        || (path.starts_with("/api/room/") && path.ends_with("/sync"));
    if exempt {
        return next.run(req).await;
    }

    let headers = req.headers();
    let cookie_pin = headers
        .get(header::COOKIE)
        .and_then(|v| v.to_str().ok())
        .map(parse_cookie_pin)
        .unwrap_or_default();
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
        return (
            StatusCode::UNAUTHORIZED,
            axum::Json(json!({
                "error": true,
                "message": "Authentication required. Submit Room PIN to /api/auth/join",
            })),
        )
            .into_response();
    }

    next.run(req).await
}

/// Set-Cookie header value (Node parity: raw value, no attribute quoting).
pub fn pin_cookie_header(pin: &str) -> Option<HeaderValue> {
    let value = format!(
        "streamify_pin={}; Path=/api; HttpOnly; SameSite=Strict; Max-Age=2592000",
        pin
    );
    HeaderValue::from_str(&value).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn constant_time_equality() {
        assert!(constant_time_equals("1234", "1234"));
        assert!(!constant_time_equals("1234", "1235"));
        assert!(!constant_time_equals("1234", "12345"));
        assert!(!constant_time_equals("", "1234"));
        assert!(constant_time_equals("", ""));
    }

    #[test]
    fn cookie_parsing() {
        assert_eq!(
            parse_cookie_pin("session=x; streamify_pin=9999; other=1"),
            "9999"
        );
        assert_eq!(parse_cookie_pin("streamify_pin="), "");
        assert_eq!(parse_cookie_pin("unrelated=1"), "");
    }

    #[test]
    fn rate_limit_window() {
        let mut limiter = RateLimiter::default();
        for i in 0..10 {
            assert!(limiter.record_attempt("1.2.3.4"), "attempt {} should pass", i);
        }
        assert!(!limiter.record_attempt("1.2.3.4")); // 11th blocked
        assert!(limiter.record_attempt("5.6.7.8")); // per-IP isolation
        limiter.clear("1.2.3.4");
        assert!(limiter.record_attempt("1.2.3.4"));
    }

    #[test]
    fn rate_limit_table_is_bounded() {
        let mut limiter = RateLimiter::default();
        for i in 0..5_000 {
            limiter.record_attempt(&format!("10.0.{}.{}", i / 256, i % 256));
        }
        assert!(limiter.attempts.len() <= MAX_TRACKED_IPS);
    }

    #[test]
    fn cookie_header_value() {
        let hv = pin_cookie_header("abc").unwrap();
        assert_eq!(
            hv.to_str().unwrap(),
            "streamify_pin=abc; Path=/api; HttpOnly; SameSite=Strict; Max-Age=2592000"
        );
    }
}
