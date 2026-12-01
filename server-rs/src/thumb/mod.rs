//! Thumbnail proxy vertical slice with the SSRF allowlist. 1:1 ports of
//! `server/src/slices/thumb/{allowlist,service,routes}.js`.

use std::time::Duration;

pub const ALLOWED_DOMAINS: [&str; 4] = [
    "googleusercontent.com",
    "ggpht.com",
    "ytimg.com",
    "youtube.com",
];

const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36";
/// 2 MB cap.
const MAX_BYTES: usize = 2 * 1024 * 1024;

/// `isAllowedThumbnailUrl`: protocol allowlist (http/https), loopback /
/// private IP blocking, and the domain allowlist.
pub fn is_allowed_thumbnail_url(url_string: Option<&str>) -> bool {
    let Some(url_string) = url_string else { return false };
    let Ok(parsed) = url::Url::parse(url_string) else {
        return false;
    };
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return false;
    }
    let Some(hostname) = parsed.host_str() else {
        return false;
    };
    let hostname = hostname.trim_matches(|c| c == '[' || c == ']').to_lowercase();

    // Block loopback / local IP ranges.
    if hostname == "localhost"
        || hostname == "127.0.0.1"
        || hostname == "::1"
        || hostname.starts_with("192.168.")
        || hostname.starts_with("10.")
        || hostname.starts_with("172.")
    {
        return false;
    }

    // Also block literal IPv4/IPv6 hosts (an IP literal can never be a
    // suffix of an allowed domain).
    if is_ip_literal(&hostname) {
        return false;
    }

    ALLOWED_DOMAINS
        .iter()
        .any(|domain| hostname == *domain || hostname.ends_with(&format!(".{}", domain)))
}

fn is_ip_literal(hostname: &str) -> bool {
    if hostname.parse::<std::net::Ipv4Addr>().is_ok() {
        return true;
    }
    // IPv6 literals in URLs keep their colons after bracket-stripping.
    if hostname.contains(':') && hostname.parse::<std::net::Ipv6Addr>().is_ok() {
        return true;
    }
    false
}

pub struct ThumbFetchResult {
    pub content_type: String,
    pub buffer: bytes::Bytes,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ThumbError {
    NotAllowed,
    UpstreamStatus(u16),
    NotAnImage,
    TooLarge,
    Network(String),
}

impl ThumbError {
    pub fn status_code(&self) -> u16 {
        match self {
            ThumbError::NotAllowed => 403,
            ThumbError::UpstreamStatus(s) => *s,
            ThumbError::NotAnImage => 415,
            ThumbError::TooLarge => 413,
            ThumbError::Network(_) => 502,
        }
    }

    pub fn message(&self) -> String {
        match self {
            ThumbError::NotAllowed => "Thumbnail domain not allowed".into(),
            ThumbError::UpstreamStatus(s) => format!("Failed to fetch image upstream: {}", s),
            ThumbError::NotAnImage => "Upstream response is not an image".into(),
            ThumbError::TooLarge => "Image exceeds 2MB limit".into(),
            ThumbError::Network(m) => m.clone(),
        }
    }
}

static THUMB_CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();

fn thumb_client() -> &'static reqwest::Client {
    THUMB_CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(USER_AGENT)
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_millis(6000))
            .build()
            .expect("thumb client construction")
    })
}

pub struct ThumbService {
    timeout_ms: u64,
}

impl Default for ThumbService {
    fn default() -> Self {
        Self::new()
    }
}

impl ThumbService {
    pub fn new() -> Self {
        Self { timeout_ms: 6000 }
    }

    pub async fn fetch_thumbnail(&self, raw_url: &str) -> Result<ThumbFetchResult, ThumbError> {
        if !is_allowed_thumbnail_url(Some(raw_url)) {
            return Err(ThumbError::NotAllowed);
        }

        // Harden against SSRF redirects: the module-level no-redirect
        // client turns any redirect into an upstream error.
        let res = thumb_client()
            .get(raw_url)
            .header(reqwest::header::USER_AGENT, USER_AGENT)
            .send()
            .await
            .map_err(|e| ThumbError::Network(e.to_string()))?;

        if !res.status().is_success() {
            return Err(ThumbError::UpstreamStatus(res.status().as_u16()));
        }

        let content_type = res
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("image/jpeg")
            .to_string();
        if !content_type.starts_with("image/") {
            return Err(ThumbError::NotAnImage);
        }
        let buffer = res
            .bytes()
            .await
            .map_err(|e| ThumbError::Network(e.to_string()))?;
        if buffer.len() > MAX_BYTES {
            return Err(ThumbError::TooLarge);
        }

        Ok(ThumbFetchResult {
            content_type,
            buffer,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allows_youtube_image_hosts() {
        for url in [
            "https://i.ytimg.com/vi/H3Kzh6RrnMc/hqdefault.jpg",
            "https://lh3.googleusercontent.com/a/some-thumb",
            "https://yt3.ggpht.com/ytc/xyz",
            "https://img.youtube.com/vi/x/1.jpg",
            "http://i.ytimg.com/vi/x/0.jpg",
        ] {
            assert!(is_allowed_thumbnail_url(Some(url)), "should allow {}", url);
        }
    }

    #[test]
    fn blocks_disallowed_hosts() {
        for url in [
            "https://evil.example.com/img.jpg",
            "https://googleusercontent.com.evil.com/img.jpg",
            "ftp://i.ytimg.com/x.jpg",
            "javascript:alert(1)",
            "",
        ] {
            assert!(!is_allowed_thumbnail_url(Some(url)), "should block {:?}", url);
        }
        assert!(!is_allowed_thumbnail_url(None));
    }

    #[test]
    fn blocks_loopback_and_private() {
        for url in [
            "https://localhost/img.jpg",
            "https://127.0.0.1/img.jpg",
            "https://[::1]/img.jpg",
            "https://192.168.1.1/img.jpg",
            "https://10.0.0.5/img.jpg",
            "https://172.16.0.1/img.jpg",
            "https://i.ytimg.com.192.168.1.1/x.jpg",
        ] {
            assert!(
                !is_allowed_thumbnail_url(Some(url)),
                "should block {:?}",
                url
            );
        }
    }

    #[test]
    fn blocks_ip_literals_not_matching_domains() {
        // An IPv4 literal is never an allowed hostname suffix.
        assert!(!is_allowed_thumbnail_url(Some("https://93.184.216.34/img.jpg")));
        // IPv6 literal.
        assert!(!is_allowed_thumbnail_url(Some("https://[2606:2800:220:1:248:1893:25c8:1946]/x.jpg")));
    }

    #[test]
    fn error_status_mapping() {
        assert_eq!(ThumbError::NotAllowed.status_code(), 403);
        assert_eq!(ThumbError::NotAnImage.status_code(), 415);
        assert_eq!(ThumbError::TooLarge.status_code(), 413);
        assert_eq!(ThumbError::UpstreamStatus(404).status_code(), 404);
    }
}
