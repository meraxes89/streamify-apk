//! Port of `server/src/slices/lyrics/lrclib-client.js`.

use serde_json::Value;

const USER_AGENT: &str = "Streamify/2.6.0 (https://github.com/maxrave-dev/SimpMusic)";

#[derive(Clone)]
pub struct LrclibClient {
    http: reqwest::Client,
    timeout_secs: u64,
}

impl LrclibClient {
    pub fn new(http: reqwest::Client) -> Self {
        Self {
            http,
            timeout_secs: 6,
        }
    }

    /// Cleaned `track_name` / `artist_name` GET, then a `/api/search`
    /// fallback. Returns the raw LRCLIB JSON record.
    pub async fn fetch_lyrics(
        &self,
        track: &str,
        artist: &str,
        duration: &str,
    ) -> Option<Value> {
        let clean_track = clean_track_name(track, track);
        let clean_artist = clean_artist_name(artist);

        let dur_sec: u64 = duration.trim().parse().ok().unwrap_or(0);

        let mut get_url = format!(
            "https://lrclib.net/api/get?track_name={}&artist_name={}",
            urlencode(&clean_track),
            urlencode(&clean_artist)
        );
        if dur_sec > 0 {
            get_url.push_str(&format!("&duration={dur_sec}"));
        }

        // Primary: exact /api/get.
        if let Ok(resp) = self
            .http
            .get(&get_url)
            .header("User-Agent", USER_AGENT)
            .timeout(std::time::Duration::from_secs(self.timeout_secs))
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(data) = resp.json::<Value>().await {
                    let has_lyrics = data
                        .get("syncedLyrics")
                        .and_then(Value::as_str)
                        .is_some()
                        || data.get("plainLyrics").and_then(Value::as_str).is_some();
                    if has_lyrics {
                        return Some(data);
                    }
                }
            }
        }

        // Fallback: search query.
        let query = format!("{clean_track} {clean_artist}");
        let search_url = format!("https://lrclib.net/api/search?q={}", urlencode(&query));
        if let Ok(resp) = self
            .http
            .get(&search_url)
            .header("User-Agent", USER_AGENT)
            .timeout(std::time::Duration::from_secs(self.timeout_secs))
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(search_data) = resp.json::<Vec<Value>>().await {
                    if !search_data.is_empty() {
                        // First entry with synced lyrics, else the first.
                        return search_data
                            .iter()
                            .find(|item| {
                                item.get("syncedLyrics").and_then(Value::as_str).is_some()
                            })
                            .or_else(|| search_data.first())
                            .cloned();
                    }
                }
            }
        }

        None
    }
}

fn urlencode(s: &str) -> String {
    percent_encoding::utf8_percent_encode(s, percent_encoding::NON_ALPHANUMERIC).to_string()
}

/// `track.replace(/\s*\(.*?\)\s*/g, ' ').replace(/\s*\[.*?\]\s*/g, ' ').trim()`
fn clean_track_name(clean: &str, fallback: &str) -> String {
    let paren = regex::Regex::new(r"\s*\(.*?\)\s*").unwrap();
    let bracket = regex::Regex::new(r"\s*\[.*?\]\s*").unwrap();
    let out = bracket
        .replace_all(&paren.replace_all(clean, " "), " ")
        .trim()
        .to_string();
    if out.is_empty() {
        fallback.trim().to_string()
    } else {
        out
    }
}

/// `artist.split(/[,&]/)[0].trim() || artist.trim()`
fn clean_artist_name(artist: &str) -> String {
    let first = artist
        .split(|c| c == ',' || c == '&')
        .next()
        .unwrap_or("")
        .trim()
        .to_string();
    if first.is_empty() {
        artist.trim().to_string()
    } else {
        first
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn track_cleaning_strips_parentheticals() {
        assert_eq!(clean_track_name("Yellow (Remastered)", "x"), "Yellow");
        assert_eq!(clean_track_name("Yellow [Live]", "x"), "Yellow");
        assert_eq!(
            clean_track_name("Song (feat. X) [2020 Mix]", "x"),
            "Song"
        );
    }

    #[test]
    fn artist_cleaning_takes_first() {
        assert_eq!(clean_artist_name("Coldplay, Beyonce & Jay"), "Coldplay");
        assert_eq!(clean_artist_name("Coldplay"), "Coldplay");
        assert_eq!(clean_artist_name(""), "");
    }
}
