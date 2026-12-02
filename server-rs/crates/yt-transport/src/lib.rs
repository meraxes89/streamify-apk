//! Transport profiles and HTTP client pools.
//!
//! Separates `youtubei/v1/player` (which requires HTTP/1.1 `undici_parity` to
//! avoid HTTP/2 ALPN + lowercase header fingerprinting) from high-throughput
//! googlevideo media streaming (`media_fast`).

use std::time::Duration;

use reqwest::header::{HeaderMap, HeaderName, HeaderValue};
use reqwest::Client;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Alpn {
    Http1Only,
    H2,
    Auto,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Casing {
    TitleCase,
    LowerCase,
}

#[derive(Debug, Clone)]
pub struct TransportProfile {
    pub name: &'static str,
    pub alpn: Alpn,
    pub header_order: Vec<&'static str>,
    pub casing: Casing,
    pub accept_encoding: &'static str,
    pub timeout_ms: u64,
}

impl TransportProfile {
    /// Matches Node `undici` Agent defaults: HTTP/1.1 only, no `zstd`,
    /// explicit header ordering and casing.
    pub fn undici_parity() -> Self {
        Self {
            name: "undici_parity",
            alpn: Alpn::Http1Only,
            header_order: vec![
                "Content-Type",
                "User-Agent",
                "x-youtube-client-name",
                "x-youtube-client-version",
                "x-goog-visitor-id",
                "Accept",
                "Accept-Encoding",
            ],
            casing: Casing::TitleCase,
            accept_encoding: "gzip, deflate, br",
            timeout_ms: 8_000,
        }
    }

    /// High-throughput profile for googlevideo media CDN & range probes.
    pub fn media_fast() -> Self {
        Self {
            name: "media_fast",
            alpn: Alpn::Auto,
            header_order: vec!["User-Agent", "Range", "Accept", "Accept-Encoding"],
            casing: Casing::LowerCase,
            accept_encoding: "gzip, deflate, br",
            timeout_ms: 8_000,
        }
    }
}

#[derive(Debug, Clone)]
pub struct ProbeOutcome {
    pub status: u16,
    pub content_type: String,
    pub content_length: Option<u64>,
    pub bytes_read: usize,
    pub initial_bytes: Option<Vec<u8>>,
    pub ok: bool,
    pub reason: Option<String>,
}

/// Bound media handle: encapsulates a resolved `.googlevideo.com` URL,
/// persona `User-Agent`, and the `TransportClient` pool that resolved it.
/// Intentionally exposes NO `.url()` accessor so media requests cannot escape
/// their transport/identity binding.
#[derive(Clone)]
pub struct MediaHandle {
    url: String,
    ua: String,
    transport: TransportClient,
    content_length: Option<u64>,
    initial_chunk: Option<Vec<u8>>,
}

impl MediaHandle {
    pub fn from_resolved(
        url: String,
        ua: String,
        transport: TransportClient,
        content_length: Option<u64>,
        initial_chunk: Option<Vec<u8>>,
    ) -> Result<Self, String> {
        let parsed = reqwest::Url::parse(&url).map_err(|_| "Invalid stream target".to_string())?;
        let host_ok = parsed
            .host_str()
            .is_some_and(|h| h.ends_with(".googlevideo.com"));
        if !host_ok {
            return Err("Forbidden upstream domain".to_string());
        }
        Ok(Self {
            url,
            ua,
            transport,
            content_length: content_length.filter(|&n| n > 0),
            initial_chunk,
        })
    }

    pub fn content_length(&self) -> Option<u64> {
        self.content_length
    }

    pub fn initial_chunk(&self) -> Option<&[u8]> {
        self.initial_chunk.as_deref()
    }

    pub async fn fetch_range(
        &self,
        start: u64,
        end: u64,
        timeout: Duration,
    ) -> Result<reqwest::Response, String> {
        self.transport
            .inner()
            .get(&self.url)
            .timeout(timeout)
            .header("Range", format!("bytes={start}-{end}"))
            .header("User-Agent", &self.ua)
            .send()
            .await
            .map_err(|e| format!("upstream request failed: {e}"))
    }

    /// Resolve `content_length` via a minimal `Range: bytes=0-0` GET (never `HEAD`)
    /// if the player response and initial probe did not supply it.
    pub async fn ensure_content_length(&mut self) -> Option<u64> {
        if let Some(len) = self.content_length {
            return Some(len);
        }
        let res = self.fetch_range(0, 0, Duration::from_secs(3)).await.ok()?;
        let total = res
            .headers()
            .get(reqwest::header::CONTENT_RANGE)
            .and_then(|v| v.to_str().ok())
            .and_then(|cr| cr.rsplit('/').next())
            .and_then(|total| total.parse::<u64>().ok());
        if total.is_some() {
            self.content_length = total;
        }
        total
    }
}

/// Configured `reqwest::Client` bound to a `TransportProfile`.
#[derive(Debug, Clone)]
pub struct TransportClient {
    profile: TransportProfile,
    client: Client,
}

impl TransportClient {
    pub fn new(profile: TransportProfile) -> Result<Self, String> {
        let mut builder = Client::builder()
            .pool_idle_timeout(Duration::from_secs(60))
            .pool_max_idle_per_host(8)
            .timeout(Duration::from_millis(profile.timeout_ms));

        match profile.alpn {
            Alpn::Http1Only => {
                builder = builder.http1_only();
            }
            Alpn::H2 => {
                builder = builder.http2_prior_knowledge();
            }
            Alpn::Auto => {}
        }

        let client = builder
            .build()
            .map_err(|e| format!("transport client build failed: {e}"))?;

        Ok(Self { profile, client })
    }

    pub fn profile(&self) -> &TransportProfile {
        &self.profile
    }

    pub fn inner(&self) -> &Client {
        &self.client
    }

    /// Build an ordered `HeaderMap` following `self.profile.header_order`.
    pub fn build_headers(&self, pairs: &[(&str, &str)]) -> HeaderMap {
        let mut map = HeaderMap::new();
        // Insert in configured profile order first.
        for &ordered_key in &self.profile.header_order {
            if let Some((_, val)) = pairs
                .iter()
                .find(|(k, _)| k.eq_ignore_ascii_case(ordered_key))
            {
                if let (Ok(name), Ok(hval)) = (
                    HeaderName::from_bytes(ordered_key.as_bytes()),
                    HeaderValue::from_str(val),
                ) {
                    map.insert(name, hval);
                }
            }
        }
        // Append any remaining headers not in `header_order`.
        for &(k, v) in pairs {
            if self
                .profile
                .header_order
                .iter()
                .any(|ok| ok.eq_ignore_ascii_case(k))
            {
                continue;
            }
            if let (Ok(name), Ok(hval)) = (
                HeaderName::from_bytes(k.as_bytes()),
                HeaderValue::from_str(v),
            ) {
                map.insert(name, hval);
            }
        }
        map
    }

    /// Send an HTTP POST with JSON body using this profile's ALPN & headers.
    pub async fn post_json(
        &self,
        url: &str,
        headers: &[(&str, &str)],
        body_bytes: Vec<u8>,
    ) -> Result<(u16, String), String> {
        let mut all_headers: Vec<(&str, &str)> = headers.to_vec();
        if !all_headers
            .iter()
            .any(|(k, _)| k.eq_ignore_ascii_case("accept-encoding"))
        {
            all_headers.push(("Accept-Encoding", self.profile.accept_encoding));
        }
        let header_map = self.build_headers(&all_headers);
        let res = self
            .client
            .post(url)
            .headers(header_map)
            .body(body_bytes)
            .send()
            .await
            .map_err(|e| format!("transport post failed: {e}"))?;

        let status = res.status().as_u16();
        let text = res
            .text()
            .await
            .map_err(|e| format!("transport body read failed: {e}"))?;
        Ok((status, text))
    }

    /// Send an HTTP GET and return `(status, text)` using this profile's ALPN & headers.
    pub async fn get_text(
        &self,
        url: &str,
        headers: &[(&str, &str)],
        timeout: Duration,
    ) -> Result<(u16, String), String> {
        let mut all_headers: Vec<(&str, &str)> = headers.to_vec();
        if !all_headers
            .iter()
            .any(|(k, _)| k.eq_ignore_ascii_case("accept-encoding"))
        {
            all_headers.push(("Accept-Encoding", self.profile.accept_encoding));
        }
        let header_map = self.build_headers(&all_headers);
        let res = self
            .client
            .get(url)
            .timeout(timeout)
            .headers(header_map)
            .send()
            .await
            .map_err(|e| format!("transport get failed: {e}"))?;
        let status = res.status().as_u16();
        let text = res
            .text()
            .await
            .map_err(|e| format!("transport body read failed: {e}"))?;
        Ok((status, text))
    }

    /// Probe a resolved media URL with `Range: bytes=0-65535` to verify it
    /// returns `206`/`200` audio bytes rather than an HTML error or `403`.
    pub async fn probe_range(&self, url: &str, ua: Option<&str>) -> ProbeOutcome {
        let mut req = self.client.get(url).header("Range", "bytes=0-65535");
        if let Some(agent) = ua {
            req = req.header("User-Agent", agent);
        }
        let res = match req.timeout(Duration::from_secs(5)).send().await {
            Ok(r) => r,
            Err(e) => {
                return ProbeOutcome {
                    status: 0,
                    content_type: String::new(),
                    content_length: None,
                    bytes_read: 0,
                    initial_bytes: None,
                    ok: false,
                    reason: Some(format!("probe request error: {e}")),
                };
            }
        };

        let status = res.status().as_u16();
        let content_type = res
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string();

        let content_length = res
            .headers()
            .get(reqwest::header::CONTENT_RANGE)
            .and_then(|v| v.to_str().ok())
            .and_then(|cr| cr.rsplit('/').next())
            .and_then(|total| total.parse::<u64>().ok())
            .or_else(|| {
                res.headers()
                    .get(reqwest::header::CONTENT_LENGTH)
                    .and_then(|v| v.to_str().ok())
                    .and_then(|cl| cl.parse::<u64>().ok())
            });

        if status != 200 && status != 206 {
            return ProbeOutcome {
                status,
                content_type,
                content_length,
                bytes_read: 0,
                initial_bytes: None,
                ok: false,
                reason: Some(format!("probe unexpected status {status}")),
            };
        }

        if content_type.contains("text/html") {
            return ProbeOutcome {
                status,
                content_type,
                content_length,
                bytes_read: 0,
                initial_bytes: None,
                ok: false,
                reason: Some("probe returned text/html".to_string()),
            };
        }

        match res.bytes().await {
            Ok(b) => {
                let len = b.len();
                let looks_html = b.starts_with(b"<!DOCTYPE") || b.starts_with(b"<html");
                if len == 0 || looks_html {
                    ProbeOutcome {
                        status,
                        content_type,
                        content_length,
                        bytes_read: len,
                        initial_bytes: None,
                        ok: false,
                        reason: Some(if len == 0 {
                            "probe returned empty body".to_string()
                        } else {
                            "probe body starts with HTML".to_string()
                        }),
                    }
                } else {
                    ProbeOutcome {
                        status,
                        content_type,
                        content_length,
                        bytes_read: len,
                        initial_bytes: Some(b.to_vec()),
                        ok: true,
                        reason: None,
                    }
                }
            }
            Err(e) => ProbeOutcome {
                status,
                content_type,
                content_length,
                bytes_read: 0,
                initial_bytes: None,
                ok: false,
                reason: Some(format!("probe read failed: {e}")),
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn undici_parity_uses_http1_only() {
        let p = TransportProfile::undici_parity();
        assert_eq!(p.alpn, Alpn::Http1Only);
        assert_eq!(p.casing, Casing::TitleCase);
        assert!(!p.accept_encoding.contains("zstd"));
        let client = TransportClient::new(p).expect("client");
        assert_eq!(client.profile().name, "undici_parity");
    }

    #[test]
    fn build_headers_preserves_profile_order() {
        let client = TransportClient::new(TransportProfile::undici_parity()).unwrap();
        let map = client.build_headers(&[
            ("x-goog-visitor-id", "Cgtest"),
            ("Content-Type", "application/json"),
            ("User-Agent", "Mozilla/5.0"),
        ]);
        let keys: Vec<&str> = map.keys().map(|k| k.as_str()).collect();
        assert_eq!(
            keys,
            vec!["content-type", "user-agent", "x-goog-visitor-id"]
        );
    }
}
