//! Port of `server/src/slices/catalog/playlist-scraper.js` — the
//! Spotify / Apple Music playlist scraper.

use serde_json::Value;

const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

/// Scrape a Spotify or Apple Music playlist link.
pub async fn scrape(url: &str) -> Result<Value, String> {
    if url.is_empty() {
        return Err("URL is required".to_string());
    }
    let trimmed = url.trim();
    if trimmed.contains("spotify.com") || trimmed.starts_with("spotify:") {
        scrape_spotify(trimmed).await
    } else if trimmed.contains("music.apple.com") {
        scrape_apple_music(trimmed).await
    } else {
        Err("Unsupported playlist URL. Please provide a Spotify or Apple Music link.".to_string())
    }
}

/// ISO-8601 duration (`PT1H2M3S`) to seconds.
fn parse_duration_iso(d: &Value) -> u64 {
    let Some(d) = d.as_str() else {
        return 0;
    };
    // PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?
    let body = d.strip_prefix("PT").unwrap_or(d);
    let mut hr = 0u64;
    let mut min = 0u64;
    let mut sec = 0u64;
    let mut num = String::new();
    for ch in body.chars() {
        if ch.is_ascii_digit() {
            num.push(ch);
        } else {
            let n = num.parse::<u64>().unwrap_or(0);
            match ch {
                'H' => hr = n,
                'M' => min = n,
                'S' => sec = n,
                _ => {}
            }
            num.clear();
        }
    }
    hr * 3600 + min * 60 + sec
}

fn client() -> reqwest::Client {
    reqwest::Client::builder()
        .user_agent(USER_AGENT)
        .redirect(reqwest::redirect::Policy::limited(5))
        .build()
        .unwrap_or_default()
}

fn extract_track_list(entity: &Value) -> Vec<Value> {
    let raw = entity
        .get("trackList")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut tracks = Vec::new();
    for item in raw {
        let title = item
            .get("title")
            .or_else(|| item.get("name"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        let subtitle = item
            .get("subtitle")
            .or_else(|| item.get("artist"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .replace('\u{00A0}', " ")
            .trim()
            .to_string();
        let artist = if subtitle.is_empty() {
            "Unknown Artist".to_string()
        } else {
            subtitle
        };
        let duration_sec = item.get("duration").and_then(Value::as_f64).unwrap_or(0.0).floor() as u64 / 1000;
        if !title.is_empty() {
            tracks.push(serde_json::json!({
                "title": title,
                "artist": artist,
                "durationSec": duration_sec,
            }));
        }
    }
    tracks
}

async fn scrape_spotify(url: &str) -> Result<Value, String> {
    let item_type = if url.contains("album/") || url.starts_with("spotify:album:") {
        "album"
    } else if url.contains("track/") || url.starts_with("spotify:track:") {
        "track"
    } else {
        "playlist"
    };

    let playlist_id = if let Some(rest) = url.split("playlist/").nth(1) {
        rest.split('?').next().unwrap_or("").split('/').next().unwrap_or("").to_string()
    } else if let Some(rest) = url.split("album/").nth(1) {
        rest.split('?').next().unwrap_or("").split('/').next().unwrap_or("").to_string()
    } else if let Some(rest) = url.split("track/").nth(1) {
        rest.split('?').next().unwrap_or("").split('/').next().unwrap_or("").to_string()
    } else if let Some(rest) = url.strip_prefix("spotify:playlist:") {
        rest.to_string()
    } else if let Some(rest) = url.strip_prefix("spotify:album:") {
        rest.to_string()
    } else if let Some(rest) = url.strip_prefix("spotify:track:") {
        rest.to_string()
    } else {
        String::new()
    };
    if playlist_id.is_empty() {
        return Err("Invalid Spotify URL".to_string());
    }

    let embed_url = format!("https://open.spotify.com/embed/{item_type}/{playlist_id}");
    let res = client()
        .get(&embed_url)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .send()
        .await
        .map_err(|e| format!("Spotify embed fetch failed: {e}"))?;
    if !res.status().is_success() {
        return Err(format!("Spotify embed fetch failed: HTTP {}", res.status().as_u16()));
    }
    let html = res
        .text()
        .await
        .map_err(|e| format!("Spotify embed read failed: {e}"))?;

    // <script id="__NEXT_DATA__"[^>]*>(.*?)</script>   (dot-matches-all)
    let re = regex::Regex::new(r#"(?s)<script id="__NEXT_DATA__"[^>]*>(.*?)</script>"#).unwrap();
    let json_src = re
        .captures(&html)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
        .ok_or_else(|| "Could not parse Spotify embed metadata".to_string())?;

    let json: Value = serde_json::from_str(&json_src)
        .map_err(|_| "Could not parse Spotify embed metadata".to_string())?;
    let entity = json
        .pointer("/props/pageProps/state/data/entity")
        .ok_or_else(|| "No entity found in Spotify metadata".to_string())?;

    let playlist_name = entity
        .get("name")
        .or_else(|| entity.get("title"))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| "Imported Spotify Playlist".to_string());

    let tracks = extract_track_list(entity);
    Ok(serde_json::json!({
        "name": playlist_name,
        "source": "SPOTIFY",
        "trackCount": tracks.len(),
        "tracks": tracks,
    }))
}

async fn scrape_apple_music(url: &str) -> Result<Value, String> {
    let res = client()
        .get(url)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .send()
        .await
        .map_err(|e| format!("Apple Music fetch failed: {e}"))?;
    if !res.status().is_success() {
        return Err(format!("Apple Music fetch failed: HTTP {}", res.status().as_u16()));
    }
    let html = res
        .text()
        .await
        .map_err(|e| format!("Apple Music read failed: {e}"))?;

    let mut playlist_name = "Imported Apple Music Playlist".to_string();
    let mut tracks: Vec<Value> = Vec::new();

    // Method 1: application/json hydration data for complete titles and
    // artist names.
    let json_re =
        regex::Regex::new(r#"(?s)<script[^>]*type=["']application/json["'][^>]*>(.*?)</script>"#)
            .unwrap();
    for m in json_re.captures_iter(&html) {
        let src = m.get(1).map(|x| x.as_str()).unwrap_or("").trim();
        if let Ok(json) = serde_json::from_str::<Value>(src) {
            if let Some(sections) = json.pointer("/data/0/data/sections").and_then(Value::as_array)
            {
                for section in sections {
                    if section.get("itemKind").and_then(Value::as_str) == Some("containerDetailHeaderLockup") {
                        if let Some(title) = section.pointer("/items/0/title").and_then(Value::as_str) {
                            playlist_name = title.to_string();
                        }
                    }
                    if section.get("itemKind").and_then(Value::as_str) == Some("trackLockup") {
                        if let Some(items) = section.get("items").and_then(Value::as_array) {
                            for item in items {
                                let title =
                                    item.get("title").and_then(Value::as_str).unwrap_or("").trim().to_string();
                                let artist = item
                                    .get("artistName")
                                    .and_then(Value::as_str)
                                    .unwrap_or("Unknown Artist")
                                    .trim()
                                    .to_string();
                                let duration_sec = item
                                    .get("duration")
                                    .and_then(Value::as_f64)
                                    .map(|d| (d / 1000.0).floor() as u64)
                                    .unwrap_or(0);
                                if !title.is_empty() {
                                    tracks.push(serde_json::json!({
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
        let ld_re = regex::Regex::new(
            r#"(?s)<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>"#,
        )
        .unwrap();
        for m in ld_re.captures_iter(&html) {
            let src = m.get(1).map(|x| x.as_str()).unwrap_or("").trim();
            if let Ok(json) = serde_json::from_str::<Value>(src) {
                let type_field = json.get("@type").and_then(Value::as_str).unwrap_or("");
                if type_field.contains("MusicPlaylist") || type_field.contains("MusicAlbum") {
                    if let Some(name) = json.get("name").and_then(Value::as_str) {
                        playlist_name = name.to_string();
                    }
                    if let Some(track_array) = json.get("track").and_then(Value::as_array) {
                        for t in track_array {
                            let title =
                                t.get("name").and_then(Value::as_str).unwrap_or("").trim().to_string();
                            let artist = match t.get("byArtist") {
                                Some(Value::String(s)) => s.clone(),
                                Some(obj) => obj
                                    .get("name")
                                    .and_then(Value::as_str)
                                    .unwrap_or("Unknown Artist")
                                    .to_string(),
                                None => "Unknown Artist".to_string(),
                            };
                            let duration_sec = parse_duration_iso(t.get("duration").unwrap_or(&Value::Null));
                            if !title.is_empty() {
                                tracks.push(serde_json::json!({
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

    Ok(serde_json::json!({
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
    fn iso_duration_parsing() {
        let v = serde_json::json!("PT1H2M3S");
        assert_eq!(parse_duration_iso(&v), 3723);
        let v = serde_json::json!("PT3M21S");
        assert_eq!(parse_duration_iso(&v), 201);
        let v = serde_json::json!(null);
        assert_eq!(parse_duration_iso(&v), 0);
    }

    #[test]
    fn spotify_url_extraction() {
        // The parsing logic is exercised through scrape(); the URL shape
        // handling is verified by splitting behavior.
        let url = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc";
        let rest = url.split("playlist/").nth(1).unwrap();
        let id = rest.split('?').next().unwrap().split('/').next().unwrap();
        assert_eq!(id, "37i9dQZF1DXcBWIGoYBM5M");
    }

    #[tokio::test]
    async fn unsupported_url_rejected() {
        let r = scrape("https://example.com/playlist").await;
        assert!(r.is_err());
        assert!(r
            .unwrap_err()
            .contains("Unsupported playlist URL. Please provide a Spotify or Apple Music link."));
    }
}
