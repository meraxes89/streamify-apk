//! YtmClient: raw InnerTube POSTs to `music.youtube.com` with the
//! WEB_REMIX client and the suggestqueries endpoint. 1:1 port of
//! `server/src/slices/catalog/ytm-client.js` (identical payloads, headers,
//! timeouts, and search telemetry).

use std::sync::Mutex;
use std::time::{Duration, Instant};

use serde_json::{json, Value};

pub const INNERTUBE_CLIENT_VERSION: &str = "1.20240401.01.00";
pub const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36";

#[derive(Debug, Clone, Default, serde::Serialize)]
pub struct SearchTelemetry {
    pub ttfb_ms: u64,
    pub download_ms: u64,
    pub wire_bytes: usize,
    pub content_encoding: String,
    pub json_parse_ms: f64,
    pub timestamp: u64,
}

pub struct YtmClient {
    timeout_ms: u64,
    pub latest_search_telemetry: Mutex<Option<SearchTelemetry>>,
}

impl Default for YtmClient {
    fn default() -> Self {
        Self::new()
    }
}

impl YtmClient {
    pub fn new() -> Self {
        Self {
            timeout_ms: 8000,
            latest_search_telemetry: Mutex::new(None),
        }
    }

    async fn post(&self, endpoint: &str, payload: Value) -> Result<Value, String> {
        let client = crate::platform::upstream_client();
        let t0 = Instant::now();

        let res = client
            .post(format!(
                "https://music.youtube.com/youtubei/v1/{}?prettyPrint=false",
                endpoint
            ))
            .timeout(Duration::from_millis(self.timeout_ms))
            .header(reqwest::header::CONTENT_TYPE, "application/json")
            .header(reqwest::header::USER_AGENT, USER_AGENT)
            .header(reqwest::header::ACCEPT_ENCODING, "gzip, deflate, br")
            .json(&payload)
            .send()
            .await
            .map_err(|e| e.to_string())?;

        let ttfb_ms = t0.elapsed().as_millis() as u64;
        let status = res.status().as_u16();
        if !(200..300).contains(&status) {
            return Err(format!(
                "YTM upstream {} responded with status {}",
                endpoint, status
            ));
        }

        let content_encoding = res
            .headers()
            .get(reqwest::header::CONTENT_ENCODING)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("identity")
            .to_string();

        let text = res.text().await.map_err(|e| e.to_string())?;
        let t1 = Instant::now();
        let parse_start = Instant::now();
        let data: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
        let parse_ms = parse_start.elapsed().as_secs_f64() * 1000.0;

        // P2 telemetry instrumentation (search endpoint only).
        if endpoint == "search" {
            *self.latest_search_telemetry.lock().unwrap() = Some(SearchTelemetry {
                ttfb_ms,
                download_ms: (t1 - t0).as_millis() as u64 - ttfb_ms,
                wire_bytes: text.len(),
                content_encoding,
                json_parse_ms: (parse_ms * 100.0).round() / 100.0,
                timestamp: crate::stream::cache_entry::now_millis(),
            });
        }

        Ok(data)
    }

    fn context(gl: &str) -> Value {
        json!({
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": INNERTUBE_CLIENT_VERSION,
                "hl": "en",
                "gl": gl,
            }
        })
    }

    pub async fn get_home(&self, gl: &str) -> Result<Value, String> {
        self.post(
            "browse",
            json!({
                "context": Self::context(gl),
                "browseId": "FEmusic_home",
            }),
        )
        .await
    }

    pub async fn search_songs(&self, query: &str, gl: &str) -> Result<Value, String> {
        self.post(
            "search",
            json!({
                "context": Self::context(gl),
                "query": query,
                "params": "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D",
            }),
        )
        .await
    }

    pub async fn get_next(
        &self,
        video_id: Option<&str>,
        playlist_id: Option<&str>,
        continuation: Option<&str>,
        gl: &str,
    ) -> Result<Value, String> {
        let mut payload = json!({
            "context": Self::context(gl),
            "isAudioOnly": true,
        });
        if let Some(v) = video_id {
            payload["videoId"] = json!(v);
        }
        if let Some(p) = playlist_id {
            payload["playlistId"] = json!(p);
        }
        if let Some(c) = continuation {
            payload["continuation"] = json!(c);
        }
        self.post("next", payload).await
    }

    pub async fn browse(&self, browse_id: &str, gl: &str) -> Result<Value, String> {
        self.post(
            "browse",
            json!({
                "context": Self::context(gl),
                "browseId": browse_id,
            }),
        )
        .await
    }

    /// Suggestions via the `suggestqueries-clients6` JSONP endpoint.
    pub async fn get_suggestions(&self, query: &str) -> Vec<String> {
        let encoded = crate::util::encode_uri_component(query);
        let url = format!(
            "https://suggestqueries-clients6.youtube.com/complete/search?client=youtube&hl=en&gl=US&q={}&ds=yt",
            encoded
        );
        let client = crate::platform::upstream_client();
        let Ok(res) = client
            .get(&url)
            .timeout(Duration::from_millis(self.timeout_ms))
            .header(reqwest::header::USER_AGENT, USER_AGENT)
            .header(reqwest::header::ACCEPT_ENCODING, "gzip, deflate, br")
            .send()
            .await
        else {
            return Vec::new();
        };
        if !res.status().is_success() {
            return Vec::new();
        }
        let Ok(text) = res.text().await else {
            return Vec::new();
        };
        parse_suggest_jsonp(&text)
    }
}

/// Parse the JSONP suggestion payload:
/// `window.google.ac.h([...],[["coldplay",0],...])` -> suggestion strings.
pub fn parse_suggest_jsonp(text: &str) -> Vec<String> {
    // ^[^(]*\((.*)\);?$
    let trimmed = text.trim();
    let open = match trimmed.find('(') {
        Some(i) => i,
        None => return Vec::new(),
    };
    let close = match trimmed.rfind(')') {
        Some(i) => i,
        None => return Vec::new(),
    };
    if close < open {
        return Vec::new();
    }
    let body = &trimmed[open + 1..close];
    let Ok(parsed) = serde_json::from_str::<Value>(body) else {
        return Vec::new();
    };
    let Some(list) = parsed.get(1).and_then(|v| v.as_array()) else {
        return Vec::new();
    };
    list.iter()
        .filter_map(|item| {
            item.get(0)
                .and_then(|v| v.as_str())
                .map(String::from)
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_suggestions_jsonp() {
        let payload = r#"window.google.ac.h(["cold",[["coldplay",0],["coldplay yellow",0],["coldplay songs",0]]])"#;
        let out = parse_suggest_jsonp(payload);
        assert_eq!(
            out,
            vec!["coldplay".to_string(), "coldplay yellow".to_string(), "coldplay songs".to_string()]
        );
    }

    #[test]
    fn suggest_parse_garbage_returns_empty() {
        assert!(parse_suggest_jsonp("").is_empty());
        assert!(parse_suggest_jsonp("no parens at all").is_empty());
        assert!(parse_suggest_jsonp("f(not json)").is_empty());
    }

    #[test]
    fn suggest_parse_with_trailing_semicolon() {
        let payload = r#"window.google.ac.h(["q",[["queen",0]]]);"#;
        let out = parse_suggest_jsonp(payload);
        assert_eq!(out, vec!["queen".to_string()]);
    }
}
