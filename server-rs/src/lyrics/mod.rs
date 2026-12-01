//! Lyrics vertical slice: YTM ATV timed lyrics + LRCLIB fallback with LRC
//! parsing. 1:1 ports of `server/src/slices/lyrics/{service,lrclib-client,
//! ytm-timed-lyrics}.js`.

pub mod lrclib;
pub mod ytm_timed;

pub use lrclib::LrclibClient;
pub use ytm_timed::YouTubeMusicTimedLyricsProvider;

use std::sync::Arc;
use std::time::Duration;

use serde_json::{json, Value};

use crate::util::{LruCache, SingleFlight};

#[derive(Clone)]
pub struct LyricsService {
    client: Arc<LrclibClient>,
    cache: Arc<std::sync::Mutex<LruCache<Value>>>,
    single_flight: SingleFlight<Value>,
    ytm_provider: Arc<YouTubeMusicTimedLyricsProvider>,
}

impl Default for LyricsService {
    fn default() -> Self {
        Self::new()
    }
}

impl LyricsService {
    pub fn new() -> Self {
        Self {
            client: Arc::new(LrclibClient::new()),
            cache: Arc::new(std::sync::Mutex::new(LruCache::new(
                500,
                Duration::from_secs(300),
            ))),
            single_flight: SingleFlight::default(),
            ytm_provider: Arc::new(YouTubeMusicTimedLyricsProvider::new()),
        }
    }

    pub async fn get_lyrics(
        &self,
        track: Option<&str>,
        artist: Option<&str>,
        duration: Option<&str>,
    ) -> Result<Value, String> {
        if track.is_none() && artist.is_none() {
            return Err("track or artist query param required".to_string());
        }

        let track_s = track.unwrap_or("").trim().to_lowercase();
        let artist_s = artist.unwrap_or("").trim().to_lowercase();
        let cache_key = format!("lyrics:{}:{}", track_s, artist_s);

        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                return Ok(cached.clone());
            }
        }

        let sf = self.single_flight.clone();
        let cache = self.cache.clone();
        let provider = self.ytm_provider.clone();
        let lrclib = self.client.clone();
        let track = track.map(String::from);
        let artist = artist.map(String::from);
        let duration = duration.map(String::from);
        let key = cache_key.clone();

        let result = sf
            .do_call(key, move || {
                let provider = provider.clone();
                let lrclib = lrclib.clone();
                let cache = cache.clone();
                let track = track.clone();
                let artist = artist.clone();
                let duration = duration.clone();
                async move {
                    let duration_seconds = duration
                        .as_deref()
                        .and_then(|d| d.parse::<u64>().ok());

                    // 1. Server-owned YTM ATV timed-lyrics lane.
                    if let Ok(lrc) = provider
                        .get_timed_lyrics(track.as_deref(), artist.as_deref(), duration_seconds)
                        .await
                    {
                        if let Some(lrc) = lrc {
                            let card = json!({
                                "status": "TIMED_LYRICS",
                                "syncedLyrics": lrc,
                                "source": "ytm-atv",
                                "evidence": { "vector": "ytm-atv-tokenless" },
                            });
                            let mapped = map_delivery_card(&card);
                            if mapped
                                .get("error")
                                .and_then(|e| e.as_bool())
                                .unwrap_or(true)
                                != true
                            {
                                cache_result(&cache, &track, &artist, mapped.clone());
                                return mapped;
                            }
                        }
                    }

                    // 2. LRCLIB lane.
                    let data = lrclib
                        .fetch_lyrics(track.as_deref(), artist.as_deref(), duration.as_deref())
                        .await;
                    let mapped = map_lyrics(&data);
                    cache_result(&cache, &track, &artist, mapped.clone());
                    mapped
                }
            })
            .await;
        Ok((*result).clone())
    }
}

fn cache_result(
    cache: &Arc<std::sync::Mutex<LruCache<Value>>>,
    track: &Option<String>,
    artist: &Option<String>,
    value: Value,
) {
    let mut cache = cache.lock().unwrap_or_else(|e| e.into_inner());
    cache.set(
        format!(
            "lyrics:{}:{}",
            track.as_deref().unwrap_or("").trim().to_lowercase(),
            artist.as_deref().unwrap_or("").trim().to_lowercase()
        ),
        value,
        Duration::from_millis(7 * 86_400_000), // 7 days TTL
    );
}

/// Parse an LRC line: `[mm:ss.xx] words` -> (total_ms, words).
pub fn parse_lrc_line(line: &str) -> Option<(u64, String)> {
    // \[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\](.*)
    let re = regex::Regex::new(r"\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\](.*)").unwrap();
    let caps = re.captures(line)?;
    let min: u64 = caps.get(1)?.as_str().parse().ok()?;
    let sec: u64 = caps.get(2)?.as_str().parse().ok()?;
    let frac = caps.get(3).map(|m| m.as_str()).unwrap_or("0");
    let ms: u64 = if frac.len() == 2 {
        frac.parse::<u64>().unwrap_or(0) * 10
    } else {
        frac.parse::<u64>().unwrap_or(0)
    };
    let words = caps.get(4)?.as_str().trim().to_string();
    if words.is_empty() {
        return None;
    }
    Some(((min * 60 + sec) * 1000 + ms, words))
}

fn lines_from_lrc(lrc: &str) -> Option<Vec<Value>> {
    let mut parsed: Vec<(u64, String)> = Vec::new();
    for line in lrc.split('\n') {
        if let Some((ms, words)) = parse_lrc_line(line) {
            parsed.push((ms, words));
        }
    }
    if parsed.is_empty() {
        return None;
    }
    let mut lines: Vec<Value> = Vec::new();
    for (i, (ms, words)) in parsed.iter().enumerate() {
        let end_ms = parsed
            .get(i + 1)
            .map(|(next_ms, _)| *next_ms)
            .unwrap_or(ms + 4000);
        lines.push(json!({
            "startTimeMs": ms.to_string(),
            "endTimeMs": end_ms.to_string(),
            "syllables": Value::Null,
            "words": words,
        }));
    }
    Some(lines)
}

fn plain_lines(text: &str) -> Vec<Value> {
    text.split('\n')
        .map(|line| {
            json!({
                "startTimeMs": "0",
                "endTimeMs": "0",
                "syllables": Value::Null,
                "words": line.trim(),
            })
        })
        .filter(|l| {
            l.get("words")
                .and_then(|w| w.as_str())
                .map(|w| !w.is_empty())
                .unwrap_or(false)
        })
        .collect()
}

/// `#mapDeliveryCard`.
pub fn map_delivery_card(card: &Value) -> Value {
    let status = card.get("status").and_then(|s| s.as_str()).unwrap_or("");
    if status != "TIMED_LYRICS" && status != "PLAIN_LYRICS" {
        return json!({ "error": true, "syncType": Value::Null, "lines": Value::Null });
    }

    let synced = card.get("syncedLyrics").and_then(|s| s.as_str());
    if let Some(lrc) = synced {
        if let Some(lines) = lines_from_lrc(lrc) {
            return json!({
                "error": false,
                "syncType": if status == "TIMED_LYRICS" { "LINE_SYNCED" } else { "UNSYNCED" },
                "lines": lines,
                "source": card.get("source").cloned().unwrap_or(Value::Null),
                "status": status,
                "evidence": card.get("evidence").cloned().unwrap_or(Value::Null),
            });
        }
    }

    let plain = card
        .get("plainLyrics")
        .and_then(|p| p.as_str())
        .unwrap_or("");
    let lines = plain_lines(plain);
    if lines.is_empty() {
        return json!({ "error": true, "syncType": Value::Null, "lines": Value::Null });
    }
    json!({
        "error": false,
        "syncType": "UNSYNCED",
        "lines": lines,
        "source": card.get("source").cloned().unwrap_or(Value::Null),
        "status": status,
        "evidence": card.get("evidence").cloned().unwrap_or(Value::Null),
    })
}

/// `#mapLyrics` (LRCLIB payload).
pub fn map_lyrics(data: &Value) -> Value {
    let synced = data.get("syncedLyrics").and_then(|s| s.as_str());
    let plain = data.get("plainLyrics").and_then(|s| s.as_str());
    if synced.is_none() && plain.is_none() {
        return json!({
            "error": true,
            "syncType": Value::Null,
            "lines": Value::Null,
        });
    }

    if let Some(lrc) = synced {
        if let Some(lines) = lines_from_lrc(lrc) {
            return json!({
                "error": false,
                "syncType": "LINE_SYNCED",
                "lines": lines,
            });
        }
    }

    let text = plain.unwrap_or("");
    let lines = plain_lines(text);
    json!({
        "error": false,
        "syncType": "UNSYNCED",
        "lines": lines,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_lrc_lines() {
        let (ms, words) = parse_lrc_line("[00:12.34]Hello world").unwrap();
        assert_eq!(ms, 12_340);
        assert_eq!(words, "Hello world");

        let (ms, _) = parse_lrc_line("[01:02:03]").unwrap();
        assert_eq!((ms, parse_lrc_line("[01:02:03]").is_none()), (0, true));

        let (ms, _) = parse_lrc_line("[03:25.5]x").unwrap();
        assert_eq!(ms, 205_050); // .5 -> 500ms (2-digit x10)
    }

    #[test]
    fn maps_synced_lrc_to_lines() {
        let data = json!({
            "syncedLyrics": "[00:10.00]First\n[00:20.00]Second\n",
        });
        let out = map_lyrics(&data);
        assert_eq!(out["error"], false);
        assert_eq!(out["syncType"], "LINE_SYNCED");
        let lines = out["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0]["startTimeMs"], "10000");
        assert_eq!(lines[0]["endTimeMs"], "20000");
        assert_eq!(lines[0]["words"], "First");
        assert_eq!(lines[1]["endTimeMs"], "24000"); // +4s tail
    }

    #[test]
    fn maps_plain_lyrics() {
        let data = json!({ "plainLyrics": "line one\n\nline two" });
        let out = map_lyrics(&data);
        assert_eq!(out["syncType"], "UNSYNCED");
        let lines = out["lines"].as_array().unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0]["words"], "line one");
    }

    #[test]
    fn empty_data_maps_error() {
        let out = map_lyrics(&json!({}));
        assert_eq!(out["error"], true);
        assert_eq!(out["lines"], Value::Null);
    }

    #[test]
    fn delivery_card_timed() {
        let card = json!({
            "status": "TIMED_LYRICS",
            "syncedLyrics": "[00:01.00]A",
            "source": "ytm-atv",
        });
        let out = map_delivery_card(&card);
        assert_eq!(out["error"], false);
        assert_eq!(out["syncType"], "LINE_SYNCED");
        assert_eq!(out["source"], "ytm-atv");
    }
}
