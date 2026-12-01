//! Port of `server/src/slices/thumb/*` — the allowlist-guarded thumbnail
//! proxy.
//!
//! SSRF hardening (1:1 with `allowlist.js` + `service.js`):
//! * protocol must be http/https;
//! * hostname must equal or be a subdomain of googleusercontent.com,
//!   ggpht.com, ytimg.com, or youtube.com;
//! * loopback / private-IP hostnames are blocked;
//! * redirects are refused (`redirect: 'error'`).

use std::time::Duration;

use axum::body::Bytes;
use axum::extract::{Query, State};
use axum::http::{header, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};

use crate::state::AppState;

const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36";
const MAX_BYTES: usize = 2 * 1024 * 1024; // 2 MB cap

const ALLOWED_DOMAINS: [&str; 4] = [
    "googleusercontent.com",
    "ggpht.com",
    "ytimg.com",
    "youtube.com",
];

/// Port of `isAllowedThumbnailUrl`.
pub fn is_allowed_thumbnail_url(url_string: &str) -> bool {
    let Ok(parsed) = url::Url::parse(url_string) else {
        return false;
    };
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    // Node's `new URL(...).hostname` returns IPv6 literals without brackets.
    let hostname = host
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_lowercase();
    // Block loopback / local IP ranges (verbatim Node behavior, including
    // the over-broad `172.*` block).
    if hostname == "localhost"
        || hostname == "127.0.0.1"
        || hostname == "::1"
        || hostname.starts_with("192.168.")
        || hostname.starts_with("10.")
        || hostname.starts_with("172.")
    {
        return false;
    }
    ALLOWED_DOMAINS
        .iter()
        .any(|domain| hostname == *domain || hostname.ends_with(&format!(".{domain}")))
}

#[derive(Debug)]
pub struct ThumbError {
    pub status_code: StatusCode,
    pub message: String,
}

impl ThumbError {
    fn new(status: StatusCode, message: &str) -> Self {
        Self {
            status_code: status,
            message: message.to_string(),
        }
    }
}

pub struct ThumbService {
    client: reqwest::Client,
    timeout: Duration,
}

impl ThumbService {
    pub fn new(http: reqwest::Client) -> Self {
        // `redirect: 'error'` — a separate client refusing redirects to
        // harden against SSRF via redirect chains.
        let no_redirect = reqwest::Client::builder()
            .user_agent(USER_AGENT)
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .unwrap_or(http);
        Self {
            client: no_redirect,
            timeout: Duration::from_millis(6000),
        }
    }

    pub async fn fetch_thumbnail(&self, raw_url: &str) -> Result<(String, Bytes), ThumbError> {
        if raw_url.is_empty() {
            return Err(ThumbError::new(StatusCode::BAD_REQUEST, "url parameter required"));
        }
        if !is_allowed_thumbnail_url(raw_url) {
            return Err(ThumbError::new(
                StatusCode::FORBIDDEN,
                "Thumbnail domain not allowed",
            ));
        }

        let res = self
            .client
            .get(raw_url)
            .timeout(self.timeout)
            .send()
            .await
            .map_err(|err| {
                // Refused redirects surface as reqwest errors; map to the
                // Node `redirect: 'error'` behavior message.
                let message = if err.is_redirect() {
                    "Failed to fetch image upstream: 3xx redirect refused".to_string()
                } else {
                    format!("request failed: {err}")
                };
                ThumbError::new(StatusCode::INTERNAL_SERVER_ERROR, &message)
            })?;

        // Policy::none() hands us the 3xx response instead of following it.
        if res.status().is_redirection() {
            return Err(ThumbError::new(
                StatusCode::INTERNAL_SERVER_ERROR,
                "Failed to fetch image upstream: 3xx redirect refused",
            ));
        }

        let status = res.status();
        if !status.is_success() {
            let status_code =
                StatusCode::from_u16(status.as_u16()).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR);
            return Err(ThumbError::new(
                status_code,
                &format!("Failed to fetch image upstream: {}", status.as_u16()),
            ));
        }

        let content_type = res
            .headers()
            .get(header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("image/jpeg")
            .to_string();
        if !content_type.starts_with("image/") {
            return Err(ThumbError::new(
                StatusCode::UNSUPPORTED_MEDIA_TYPE,
                "Upstream response is not an image",
            ));
        }

        let buffer = res
            .bytes()
            .await
            .map_err(|err| ThumbError::new(StatusCode::INTERNAL_SERVER_ERROR, &format!("read body: {err}")))?;
        if buffer.len() > MAX_BYTES {
            return Err(ThumbError::new(
                StatusCode::PAYLOAD_TOO_LARGE,
                "Image exceeds 2MB limit",
            ));
        }

        Ok((content_type, buffer))
    }
}

/// `GET /api/yt/thumb?url=...`
pub async fn thumb_route(
    State(state): State<AppState>,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let Some(raw_url) = params.get("url") else {
        return (StatusCode::BAD_REQUEST, "url parameter required").into_response();
    };

    match state.thumb.fetch_thumbnail(raw_url).await {
        Ok((content_type, buffer)) => {
            let mut response = buffer.into_response();
            let headers = response.headers_mut();
            if let Ok(v) = HeaderValue::from_str(&content_type) {
                headers.insert(header::CONTENT_TYPE, v);
            }
            headers.insert(
                header::CACHE_CONTROL,
                HeaderValue::from_static("public, max-age=86400, no-transform"),
            );
            headers.insert(
                header::ACCESS_CONTROL_ALLOW_ORIGIN,
                HeaderValue::from_static("*"),
            );
            response
        }
        Err(err) => (err.status_code, err.message).into_response(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allowlist_accepts_youtube_hosts() {
        assert!(is_allowed_thumbnail_url(
            "https://i.ytimg.com/vi/H3Kzh6RrnMc/hqdefault.jpg"
        ));
        assert!(is_allowed_thumbnail_url(
            "https://yt3.googleusercontent.com/x/y/z"
        ));
        assert!(is_allowed_thumbnail_url("https://lh3.ggpht.com/a/b.png"));
        assert!(is_allowed_thumbnail_url("https://music.youtube.com/img.png"));
        assert!(is_allowed_thumbnail_url("http://i.ytimg.com/a.jpg"));
    }

    #[test]
    fn allowlist_rejects_non_youtube_hosts() {
        assert!(!is_allowed_thumbnail_url("https://evil.com/a.jpg"));
        assert!(!is_allowed_thumbnail_url("https://evil.googleusercontent.com.evil.com/a.jpg"));
        assert!(!is_allowed_thumbnail_url("ftp://i.ytimg.com/a.jpg"));
        assert!(!is_allowed_thumbnail_url("not a url"));
        assert!(!is_allowed_thumbnail_url(""));
    }

    #[test]
    fn allowlist_rejects_loopback_and_private() {
        assert!(!is_allowed_thumbnail_url("http://localhost:3000/a.jpg"));
        assert!(!is_allowed_thumbnail_url("http://127.0.0.1/a.jpg"));
        assert!(!is_allowed_thumbnail_url("http://[::1]/a.jpg"));
        assert!(!is_allowed_thumbnail_url("http://192.168.1.5/a.jpg"));
        assert!(!is_allowed_thumbnail_url("http://10.0.0.2/a.jpg"));
        assert!(!is_allowed_thumbnail_url("http://172.16.0.9/a.jpg"));
        // 172.* is blocked wholesale (Node parity), even public 172.x.
        assert!(!is_allowed_thumbnail_url("http://172.217.0.10/a.jpg"));
    }

    #[test]
    fn subdomain_and_exact_match() {
        assert!(is_allowed_thumbnail_url("https://ytimg.com/a.jpg"));
        assert!(is_allowed_thumbnail_url("https://i9.ytimg.com/a.jpg"));
        // lookalike suffix that is NOT a subdomain boundary:
        assert!(!is_allowed_thumbnail_url("https://sytimg.com/a.jpg"));
        assert!(!is_allowed_thumbnail_url("https://ytimg.com.evil.net/a.jpg"));
    }
}
