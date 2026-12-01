//! Port of `server/src/slices/lyrics/*` — LRCLIB + the server-owned
//! tokenless YTM ATV timed-lyrics lane, with the exact response shapes
//! from `service.js`.

pub mod atv;
pub mod lrclib;

use std::sync::Arc;
use std::time::Duration;

use axum::extract::{Query, State};
use axum::http::{header, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{json, Value};

use crate::lru::{LruCache, SingleFlight};
use crate::state::AppState;

/// Lyrics service with a 500-entry / 7-day cache.
pub struct LyricsService {
    http: reqwest::Client,
    lrclib: lrclib::LrclibClient,
    cache: Arc<LruCache<Arc<String>>>,
    single_flight: SingleFlight<Arc<String>>,
}

impl LyricsService {
    pub fn new(http: reqwest::Client) -> Self {
        Self {
            lrclib: lrclib::LrclibClient::new(http.clone()),
            http,
            cache: Arc::new(LruCache::new(500, Duration::from_secs(300))),
            single_flight: SingleFlight::new(),
        }
    }

    pub async fn get_lyrics(
        &self,
        track: Option<&str>,
        artist: Option<&str>,
        duration: Option<&str>,
    ) -> Arc<String> {
        let track_s = track.unwrap_or("");
        let artist_s = artist.unwrap_or("");
        let cache_key = format!(
            "lyrics:{}:{}",
            track_s.trim().to_lowercase(),
            artist_s.trim().to_lowercase()
        );
        if let Some(cached) = self.cache.get(&cache_key) {
            return cached;
        }

        let key = cache_key.clone();
        let cache = self.cache.clone();
        let lrclib = self.lrclib.clone();
        let atv_http = self.http.clone();
        let track_s = track_s.to_string();
        let artist_s = artist_s.to_string();
        let duration_s = duration.unwrap_or("").to_string();
        self.single_flight
            .call(&cache_key, async move {
                let body = resolve_source(
                    &atv_http,
                    &lrclib,
                    &track_s,
                    &artist_s,
                    &duration_s,
                )
                .await;
                let entry = Arc::new(body);
                cache.set(&key, entry.clone(), Duration::from_millis(7 * 86_400_000)); // 7 days
                entry
            })
            .await
    }
}

async fn resolve_source(
    http: &reqwest::Client,
    lrclib: &lrclib::LrclibClient,
    track: &str,
    artist: &str,
    duration: &str,
) -> String {
    // 1. Server-owned YouTube Music ATV timed-lyrics lane (tokenless).
    let duration_seconds = duration.trim().parse::<u64>().ok();
    if let Some(lrc) = atv::get_timed_lyrics(
        http,
        Some(track),
        Some(artist),
        None,
        duration_seconds,
    )
    .await
    {
        let mapped = map_delivery_card(json!({
            "status": "TIMED_LYRICS",
            "syncedLyrics": lrc,
            "source": "ytm-atv",
            "evidence": { "vector": "ytm-atv-tokenless" },
        }));
        if mapped
            .get("error")
            .and_then(Value::as_bool)
            .unwrap_or(true)
            == false
        {
            return serde_json::to_string(&mapped).unwrap_or_default();
        }
    }

    // 2. LRCLIB delivery lane.
    let data = lrclib.fetch_lyrics(track, artist, duration).await;
    let mapped = map_lyrics(data.as_ref());
    serde_json::to_string(&mapped).unwrap_or_default()
}

/// Port of `#mapDeliveryCard`.
pub fn map_delivery_card(card: Value) -> Value {
    let status = card.get("status").and_then(Value::as_str).unwrap_or("");
    if status != "TIMED_LYRICS" && status != "PLAIN_LYRICS" {
        return json!({ "error": true, "syncType": null, "lines": null });
    }

    if let Some(synced) = card.get("syncedLyrics").and_then(Value::as_str) {
        let parsed: Vec<crate::lyrics::LrcLine> =
            parse_lrc_lines(synced).into_iter().filter(|l| !l.words.is_empty()).collect();
        let lines: Vec<Value> = parsed
            .iter()
            .enumerate()
            .map(|(i, line)| {
                let end_ms = parsed
                    .get(i + 1)
                    .map(|next| next.time_ms)
                    .unwrap_or(line.time_ms + 4000);
                json!({
                    "startTimeMs": line.time_ms.to_string(),
                    "endTimeMs": end_ms.to_string(),
                    "syllables": null,
                    "words": line.words,
                })
            })
            .collect();
        let sync_type = if status == "TIMED_LYRICS" {
            "LINE_SYNCED"
        } else {
            "UNSYNCED"
        };
        return json!({
            "error": false,
            "syncType": sync_type,
            "lines": lines,
            "source": card.get("source").cloned().unwrap_or(Value::Null),
            "status": status,
            "evidence": card.get("evidence").cloned().unwrap_or(Value::Null),
        });
    }

    let plain_lines: Vec<Value> = card
        .get("plainLyrics")
        .and_then(Value::as_str)
        .unwrap_or("")
        .split('\n')
        .map(|line| {
            json!({
                "startTimeMs": "0",
                "endTimeMs": "0",
                "syllables": null,
                "words": line.trim(),
            })
        })
        .filter(|l| l["words"].as_str().map(|w| !w.is_empty()).unwrap_or(false))
        .collect();

    if plain_lines.is_empty() {
        return json!({ "error": true, "syncType": null, "lines": null });
    }

    json!({
        "error": false,
        "syncType": "UNSYNCED",
        "lines": plain_lines,
        "source": card.get("source").cloned().unwrap_or(Value::Null),
        "status": status,
        "evidence": card.get("evidence").cloned().unwrap_or(Value::Null),
    })
}

/// Port of `#mapLyrics` (LRCLIB result shape).
pub fn map_lyrics(data: Option<&Value>) -> Value {
    let Some(data) = data else {
        return json!({ "error": true, "syncType": null, "lines": null });
    };
    let has_synced = data
        .get("syncedLyrics")
        .and_then(Value::as_str)
        .map(|s| !s.is_empty())
        .unwrap_or(false);
    let has_plain = data
        .get("plainLyrics")
        .and_then(Value::as_str)
        .map(|s| !s.is_empty())
        .unwrap_or(false);
    if !has_synced && !has_plain {
        return json!({ "error": true, "syncType": null, "lines": null });
    }

    if let Some(synced) = data.get("syncedLyrics").and_then(Value::as_str) {
        let parsed = parse_lrc_lines(synced);
        let lines: Vec<Value> = parsed
            .iter()
            .enumerate()
            .map(|(i, line)| {
                let end_ms = parsed
                    .get(i + 1)
                    .map(|next| next.time_ms)
                    .unwrap_or(line.time_ms + 4000);
                json!({
                    "startTimeMs": line.time_ms.to_string(),
                    "endTimeMs": end_ms.to_string(),
                    "syllables": null,
                    "words": line.words,
                })
            })
            .collect();
        return json!({
            "error": false,
            "syncType": "LINE_SYNCED",
            "lines": lines,
        });
    }

    let plain_lines: Vec<Value> = data
        .get("plainLyrics")
        .and_then(Value::as_str)
        .unwrap_or("")
        .split('\n')
        .map(|line| {
            json!({
                "startTimeMs": "0",
                "endTimeMs": "0",
                "syllables": null,
                "words": line.trim(),
            })
        })
        .filter(|l| l["words"].as_str().map(|w| !w.is_empty()).unwrap_or(false))
        .collect();

    json!({
        "error": false,
        "syncType": "UNSYNCED",
        "lines": plain_lines,
    })
}

#[derive(Debug, Clone)]
pub struct LrcLine {
    pub time_ms: u64,
    pub words: String,
}

/// Parse LRC `[mm:ss.xx] words` lines (the Node `timeRegex`).
pub fn parse_lrc_lines(synced: &str) -> Vec<LrcLine> {
    let re = regex::Regex::new(r"\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\](.*)").unwrap();
    let mut parsed: Vec<LrcLine> = Vec::new();
    for line in synced.split('\n') {
        if let Some(m) = re.captures(line) {
            let min: u64 = m.get(1).and_then(|x| x.as_str().parse().ok()).unwrap_or(0);
            let sec: u64 = m.get(2).and_then(|x| x.as_str().parse().ok()).unwrap_or(0);
            let frac = m.get(3).map(|x| x.as_str()).unwrap_or("0");
            let ms: u64 = if frac.len() == 2 {
                frac.parse::<u64>().unwrap_or(0) * 10
            } else {
                frac.parse::<u64>().unwrap_or(0)
            };
            let total_ms = (min * 60 + sec) * 1000 + ms;
            let words = m.get(4).map(|x| x.as_str().trim()).unwrap_or("");
            parsed.push(LrcLine {
                time_ms: total_ms,
                words: words.to_string(),
            });
        }
    }
    parsed
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lrc_line_parsing() {
        // Node's regex (\d{2,3} fraction) does not match 1-digit
        // fractions — the line is skipped entirely.
        let lines = parse_lrc_lines(
            "[00:12.34]First line\n[01:02.00]Second\nno timestamp\n[00:12.5]skipped",
        );
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].time_ms, 12_340);
        assert_eq!(lines[0].words, "First line");
        assert_eq!(lines[1].time_ms, 62_000);
        // 3-digit fractions are used verbatim as milliseconds.
        let lines = parse_lrc_lines("[00:12.345]x");
        assert_eq!(lines[0].time_ms, 12_345);
    }

    #[test]
    fn map_lyrics_synced_shape() {
        let data = json!({
            "syncedLyrics": "[00:10.00]a\n[00:20.00]b",
            "plainLyrics": "a\nb",
        });
        let v = map_lyrics(Some(&data));
        assert_eq!(v["error"], json!(false));
        assert_eq!(v["syncType"], json!("LINE_SYNCED"));
        let lines = v["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0]["startTimeMs"], json!("10000"));
        assert_eq!(lines[0]["endTimeMs"], json!("20000"));
        assert_eq!(lines[1]["endTimeMs"], json!("24000")); // +4s tail
        assert_eq!(lines[0]["syllables"], Value::Null);
    }

    #[test]
    fn map_lyrics_plain_shape() {
        let data = json!({ "plainLyrics": "l1\n\nl2" });
        let v = map_lyrics(Some(&data));
        assert_eq!(v["error"], json!(false));
        assert_eq!(v["syncType"], json!("UNSYNCED"));
        let lines = v["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 2); // blank filtered
        assert_eq!(lines[0]["startTimeMs"], json!("0"));
    }

    #[test]
    fn map_lyrics_empty() {
        assert_eq!(
            map_lyrics(None),
            json!({ "error": true, "syncType": null, "lines": null })
        );
        let data = json!({ "syncedLyrics": null, "plainLyrics": null });
        assert_eq!(map_lyrics(Some(&data))["error"], json!(true));
    }

    #[test]
    fn delivery_card_ytm_atv_shape() {
        let card = json!({
            "status": "TIMED_LYRICS",
            "syncedLyrics": "[00:05.10]hello",
            "source": "ytm-atv",
            "evidence": { "vector": "ytm-atv-tokenless" },
        });
        let v = map_delivery_card(card);
        assert_eq!(v["error"], json!(false));
        assert_eq!(v["syncType"], json!("LINE_SYNCED"));
        assert_eq!(v["source"], json!("ytm-atv"));
        assert_eq!(v["status"], json!("TIMED_LYRICS"));
        assert_eq!(v["lines"][0]["startTimeMs"], json!("5100"));
        // Node's delivery-card variant skips empty-word lines (the
        // empty-plain check only applies to plainLyrics; a synced card
        // with all-empty words yields an empty, non-error response).
        let card = json!({ "status": "TIMED_LYRICS", "syncedLyrics": "[00:05.10]  " });
        let v = map_delivery_card(card);
        assert_eq!(v["error"], json!(false));
        assert_eq!(v["lines"].as_array().map(Vec::len), Some(0));
    }
}

/// `GET /api/yt/lyrics?track=&artist=&duration=`
pub async fn lyrics_route(
    State(state): State<AppState>,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let track = params.get("track").map(String::as_str);
    let artist = params.get("artist").map(String::as_str);
    let duration = params.get("duration").map(String::as_str);
    if track.is_none() && artist.is_none() {
        return (
            StatusCode::BAD_REQUEST,
            axum::Json(json!({
                "error": true,
                "message": "track or artist query param required"
            })),
        )
            .into_response();
    }
    let body = state.lyrics.get_lyrics(track, artist, duration).await;
    let mut response = body.to_string().into_response();
    if let Ok(v) = HeaderValue::from_str("application/json; charset=utf-8") {
        response.headers_mut().insert(header::CONTENT_TYPE, v);
    }
    response
}
