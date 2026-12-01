//! External playlist scraper (Spotify embed / Apple Music hydration data).
//! 1:1 port of `server/src/slices/catalog/playlist-scraper.js`.

use std::sync::Arc;
use std::time::Duration;

use serde_json::{json, Value};

use crate::util::{LruCache, SingleFlight};

const USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

/// ISO-8601 duration (`PT1H2M3S`) -> seconds.
pub fn parse_duration_iso(d: &str) -> u64 {
    // PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?
    let re = regex::Regex::new(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?").unwrap();
    let Some(caps) = re.captures(d) else { return 0 };
    let hr: u64 = caps.get(1).and_then(|m| m.as_str().parse().ok()).unwrap_or(0);
    let min: u64 = caps.get(2).and_then(|m| m.as_str().parse().ok()).unwrap_or(0);
    let sec: u64 = caps.get(3).and_then(|m| m.as_str().parse().ok()).unwrap_or(0);
    hr * 3600 + min * 60 + sec
}

#[derive(Clone)]
pub struct PlaylistScraperService {
    cache: Arc<std::sync::Mutex<LruCache<Value>>>,
    single_flight: SingleFlight<Value>,
}

impl Default for PlaylistScraperService {
    fn default() -> Self {
        Self::new()
    }
}

impl PlaylistScraperService {
    pub fn new() -> Self {
        Self {
            cache: Arc::new(std::sync::Mutex::new(LruCache::new(
                200,
                Duration::from_millis(1_800_000),
            ))),
            single_flight: SingleFlight::default(),
        }
    }

    pub async fn scrape(&self, url: &str) -> Result<Value, String> {
        let trimmed = url.trim().to_string();
        if trimmed.is_empty() {
            return Err("URL is required".to_string());
        }

        let cache_key = format!("playlist_scrape:{}", trimmed);
        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                return Ok(cached.clone());
            }
        }

        let sf = self.single_flight.clone();
        let key = cache_key.clone();
        let scraper_cache = self.cache.clone();
        let target = trimmed.clone();
        let result = sf
            .do_call(key, move || {
                let target = target.clone();
                async move {
                    let result = if target.contains("spotify.com") || target.starts_with("spotify:") {
                        scrape_spotify(&target).await
                    } else if target.contains("music.apple.com") {
                        scrape_apple_music(&target).await
                    } else {
                        Err(
                            "Unsupported playlist URL. Please provide a Spotify or Apple Music link."
                                .to_string(),
                        )
                    };
                    match result {
                        Ok(v) => {
                            let mut cache =
                                scraper_cache.lock().unwrap_or_else(|e| e.into_inner());
                            cache.set(
                                format!("playlist_scrape:{}", target),
                                v.clone(),
                                Duration::from_millis(1_800_000),
                            );
                            v
                        }
                        Err(_) => {
                            // Error sentinel (never cached): callers re-scrape.
                            serde_json::json!({ "__scrape_error__": true })
                        }
                    }
                }
            })
            .await;

        if result.get("__scrape_error__").and_then(|v| v.as_bool()).unwrap_or(false) {
            // Re-run to surface the concrete error to this caller.
            if trimmed.contains("spotify.com") || trimmed.starts_with("spotify:") {
                scrape_spotify(&trimmed).await
            } else if trimmed.contains("music.apple.com") {
                scrape_apple_music(&trimmed).await
            } else {
                Err(
                    "Unsupported playlist URL. Please provide a Spotify or Apple Music link."
                        .to_string(),
                )
            }
        } else {
            Ok((*result).clone())
        }
    }
}

async fn fetch_html(url: &str, accept: &str) -> Result<String, String> {
    let res = crate::platform::upstream_client()
        .get(url)
        .header(reqwest::header::USER_AGENT, USER_AGENT)
        .header(reqwest::header::ACCEPT, accept)
        .timeout(Duration::from_secs(15))
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !res.status().is_success() {
        return Err(format!("HTTP {}", res.status().as_u16()));
    }
    res.text().await.map_err(|e| e.to_string())
}

fn spotify_extract_id(url: &str) -> Option<(String, String)> {
    let item_type = if url.contains("album/") || url.starts_with("spotify:album:") {
        "album"
    } else if url.contains("track/") || url.starts_with("spotify:track:") {
        "track"
    } else {
        "playlist"
    };

    let id = if let Some(rest) = url.split("playlist/").nth(1) {
        Some(rest.split('?').next().unwrap_or("").split('/').next().unwrap_or(""))
    } else if let Some(rest) = url.split("album/").nth(1) {
        Some(rest.split('?').next().unwrap_or("").split('/').next().unwrap_or(""))
    } else if let Some(rest) = url.split("track/").nth(1) {
        Some(rest.split('?').next().unwrap_or("").split('/').next().unwrap_or(""))
    } else if let Some(rest) = url.strip_prefix("spotify:playlist:") {
        Some(rest)
    } else if let Some(rest) = url.strip_prefix("spotify:album:") {
        Some(rest)
    } else if let Some(rest) = url.strip_prefix("spotify:track:") {
        Some(rest)
    } else {
        None
    };
    id.filter(|s| !s.is_empty()).map(|id| (item_type.to_string(), id.to_string()))
}

async fn scrape_spotify(url: &str) -> Result<Value, String> {
    let Some((item_type, playlist_id)) = spotify_extract_id(url) else {
        return Err("Invalid Spotify URL".to_string());
    };

    let embed_url = format!("https://open.spotify.com/embed/{}/{}", item_type, playlist_id);
    let html = fetch_html(&embed_url, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .await
        .map_err(|e| format!("Spotify embed fetch failed: {}", e))?;

    // <script id="__NEXT_DATA__"[^>]*>(.*?)</script> (dotall)
    let re = regex::Regex::new(r#"(?s)<script id="__NEXT_DATA__"[^>]*>(.*?)</script>"#).unwrap();
    let Some(caps) = re.captures(&html) else {
        return Err("Could not parse Spotify embed metadata".to_string());
    };
    let json: Value = serde_json::from_str(caps.get(1).unwrap().as_str())
        .map_err(|e| format!("Spotify metadata JSON error: {}", e))?;

    let entity = json
        .pointer("/props/pageProps/state/data/entity")
        .ok_or_else(|| "No entity found in Spotify metadata".to_string())?;

    let playlist_name = entity
        .get("name")
        .or_else(|| entity.get("title"))
        .and_then(|v| v.as_str())
        .unwrap_or("Imported Spotify Playlist");

    let mut tracks: Vec<Value> = Vec::new();
    if let Some(list) = entity.get("trackList").and_then(|v| v.as_array()) {
        for item in list {
            let title = item
                .get("title")
                .or_else(|| item.get("name"))
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let subtitle = item
                .get("subtitle")
                .or_else(|| item.get("artist"))
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .replace('\u{00A0}', " ")
                .trim()
                .to_string();
            let artist = if subtitle.is_empty() {
                "Unknown Artist".to_string()
            } else {
                subtitle
            };
            let duration_sec = (item.get("duration").and_then(|v| v.as_u64()).unwrap_or(0) / 1000) as u64;
            if !title.is_empty() {
                tracks.push(json!({
                    "title": title,
                    "artist": artist,
                    "durationSec": duration_sec,
                }));
            }
        }
    }

    Ok(json!({
        "name": playlist_name,
        "source": "SPOTIFY",
        "trackCount": tracks.len(),
        "tracks": tracks,
    }))
}

async fn scrape_apple_music(url: &str) -> Result<Value, String> {
    let html = fetch_html(url, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .await
        .map_err(|e| format!("Apple Music fetch failed: {}", e))?;

    let mut playlist_name = "Imported Apple Music Playlist".to_string();
    let mut tracks: Vec<Value> = Vec::new();

    // Method 1: application/json hydration data.
    let re = regex::Regex::new(
        r#"(?s)<script[^>]*type=["']application/json["'][^>]*>(.*?)</script>"#,
    )
    .unwrap();
    for caps in re.captures_iter(&html) {
        let body = caps.get(1).unwrap().as_str().trim();
        if let Ok(json) = serde_json::from_str::<Value>(body) {
            if let Some(sections) = json.pointer("/data/0/data/sections").and_then(|v| v.as_array()) {
                for s in sections {
                    if s.get("itemKind").and_then(|k| k.as_str()) == Some("containerDetailHeaderLockup") {
                        if let Some(t) = s
                            .pointer("/items/0/title")
                            .and_then(|v| v.as_str())
                        {
                            playlist_name = t.to_string();
                        }
                    }
                    if s.get("itemKind").and_then(|k| k.as_str()) == Some("trackLockup") {
                        if let Some(items) = s.get("items").and_then(|v| v.as_array()) {
                            for it in items {
                                let title = it
                                    .get("title")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("")
                                    .trim()
                                    .to_string();
                                let artist = it
                                    .get("artistName")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("Unknown Artist")
                                    .trim()
                                    .to_string();
                                let duration_sec = it
                                    .get("duration")
                                    .and_then(|v| v.as_f64())
                                    .map(|d| (d / 1000.0).floor() as u64)
                                    .unwrap_or(0);
                                if !title.is_empty() {
                                    tracks.push(json!({
                                        "title": title,
                                        "artist": artist,
                                        "durationSec": duration_sec,
                                    }));
                                }
                            }
                        }
                    }
                }
            }
            if !tracks.is_empty() {
                break;
            }
        }
    }

    // Method 2: Schema.org MusicPlaylist / MusicAlbum fallback.
    if tracks.is_empty() {
        let re = regex::Regex::new(
            r#"(?s)<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>"#,
        )
        .unwrap();
        for caps in re.captures_iter(&html) {
            let body = caps.get(1).unwrap().as_str().trim();
            if let Ok(json) = serde_json::from_str::<Value>(body) {
                let type_str = json.get("@type").and_then(|v| v.as_str()).unwrap_or("");
                if type_str.contains("MusicPlaylist") || type_str.contains("MusicAlbum") {
                    if let Some(name) = json.get("name").and_then(|v| v.as_str()) {
                        if !name.is_empty() {
                            playlist_name = name.to_string();
                        }
                    }
                    if let Some(arr) = json.get("track").and_then(|v| v.as_array()) {
                        for t in arr {
                            let title = t
                                .get("name")
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .trim()
                                .to_string();
                            let artist = match t.get("byArtist") {
                                Some(Value::String(s)) => s.clone(),
                                Some(obj) => obj
                                    .get("name")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("Unknown Artist")
                                    .to_string(),
                                None => "Unknown Artist".to_string(),
                            };
                            let duration_sec = parse_duration_iso(
                                t.get("duration").and_then(|v| v.as_str()).unwrap_or(""),
                            );
                            if !title.is_empty() {
                                tracks.push(json!({
                                    "title": title,
                                    "artist": artist.trim(),
                                    "durationSec": duration_sec,
                                }));
                            }
                        }
                    }
                    if !tracks.is_empty() {
                        break;
                    }
                }
            }
        }
    }

    if tracks.is_empty() {
        return Err("Failed to extract tracks from Apple Music link. Ensure the playlist is public.".to_string());
    }

    Ok(json!({
        "name": playlist_name,
        "source": "APPLE_MUSIC",
        "trackCount": tracks.len(),
        "tracks": tracks,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn iso_duration() {
        assert_eq!(parse_duration_iso("PT1H2M3S"), 3723);
        assert_eq!(parse_duration_iso("PT4M29S"), 269);
        assert_eq!(parse_duration_iso(""), 0);
        assert_eq!(parse_duration_iso("garbage"), 0);
    }

    #[test]
    fn spotify_url_extraction() {
        let (t, id) = spotify_extract_id("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc").unwrap();
        assert_eq!((t.as_str(), id.as_str()), ("playlist", "37i9dQZF1DXcBWIGoYBM5M"));
        let (t, id) = spotify_extract_id("https://open.spotify.com/album/1DFixLWuPkv3KT3TnV35m3").unwrap();
        assert_eq!((t.as_str(), id.as_str()), ("album", "1DFixLWuPkv3KT3TnV35m3"));
        let (t, id) = spotify_extract_id("spotify:playlist:xyz").unwrap();
        assert_eq!((t.as_str(), id.as_str()), ("playlist", "xyz"));
        assert!(spotify_extract_id("https://example.com/nope").is_none());
    }

    #[test]
    fn spotify_embed_parse() {
        let entity = json!({
            "name": "My Playlist",
            "trackList": [
                { "title": "Song A", "subtitle": "Artist A", "duration": 210000 },
                { "title": "Song B", "artist": "Artist\u{00A0}B", "duration": 189000 }
            ]
        });
        let payload = json!({ "props": { "pageProps": { "state": { "data": { "entity": entity } } } } });
        let html = format!(
            "<html><script id=\"__NEXT_DATA__\" type=\"application/json\">{}</script></html>",
            payload
        );
        let re = regex::Regex::new(r#"(?s)<script id="__NEXT_DATA__"[^>]*>(.*?)</script>"#).unwrap();
        let caps = re.captures(&html).unwrap();
        let parsed: Value = serde_json::from_str(caps.get(1).unwrap().as_str()).unwrap();
        let ent = parsed.pointer("/props/pageProps/state/data/entity").unwrap();
        assert_eq!(ent["name"], "My Playlist");
        assert_eq!(ent["trackList"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn apple_music_json_hydration_parse() {
        let hydration = json!({
            "data": [ { "data": { "sections": [
                { "itemKind": "containerDetailHeaderLockup", "items": [ { "title": "Chill Mix" } ] },
                { "itemKind": "trackLockup", "items": [
                    { "title": "Track 1", "artistName": "Someone", "duration": 200000 },
                    { "title": "Track 2", "artistName": "Else", "duration": 180000 }
                ] }
            ] } } ]
        });
        let html = format!(
            "<html><script type=\"application/json\">{}</script></html>",
            hydration
        );
        let re = regex::Regex::new(
            r#"(?s)<script[^>]*type=["']application/json["'][^>]*>(.*?)</script>"#,
        )
        .unwrap();
        let caps = re.captures(&html).unwrap();
        let parsed: Value = serde_json::from_str(caps.get(1).unwrap().as_str()).unwrap();
        let sections = parsed.pointer("/data/0/data/sections").unwrap();
        assert_eq!(sections.as_array().unwrap().len(), 2);
    }
}
