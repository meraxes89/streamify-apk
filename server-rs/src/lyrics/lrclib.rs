//! LRCLIB client. 1:1 port of `server/src/slices/lyrics/lrclib-client.js`.

use std::time::Duration;

use serde_json::Value;

const USER_AGENT: &str = "Streamify/2.6.0 (https://github.com/maxrave-dev/SimpMusic)";

pub struct LrclibClient {
    timeout_ms: u64,
}

impl Default for LrclibClient {
    fn default() -> Self {
        Self::new()
    }
}

impl LrclibClient {
    pub fn new() -> Self {
        Self { timeout_ms: 6000 }
    }

    /// Clean the track title (remove parenthesized / bracketed noise) and
    /// the artist (first comma/&-separated entry).
    fn clean_inputs(track: Option<&str>, artist: Option<&str>) -> (String, String) {
        let raw_track = track.unwrap_or("");
        let track_re = regex::Regex::new(r"\s*\(.*?\)\s*|\s*\[.*?\]\s*").unwrap();
        let clean_track = track_re.replace_all(raw_track, " ").trim().to_string();

        let raw_artist = artist.unwrap_or("");
        let first = raw_artist
            .split([',', '&'])
            .next()
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| raw_artist.trim());
        (clean_track, first.to_string())
    }

    pub async fn fetch_lyrics(
        &self,
        track: Option<&str>,
        artist: Option<&str>,
        duration: Option<&str>,
    ) -> Value {
        let (clean_track, clean_artist) = Self::clean_inputs(track, artist);
        let dur_sec: u64 = duration.and_then(|d| d.parse().ok()).unwrap_or(0);

        let enc = crate::util::encode_uri_component;
        let track_param = if clean_track.is_empty() {
            track.unwrap_or("").to_string()
        } else {
            clean_track.clone()
        };
        let artist_param = if clean_artist.is_empty() {
            artist.unwrap_or("").to_string()
        } else {
            clean_artist.clone()
        };

        let mut get_url = format!(
            "https://lrclib.net/api/get?track_name={}&artist_name={}",
            enc(&track_param),
            enc(&artist_param)
        );
        if dur_sec > 0 {
            get_url.push_str(&format!("&duration={}", dur_sec));
        }

        let client = crate::platform::upstream_client();
        // 1. Direct get.
        if let Ok(resp) = client
            .get(&get_url)
            .header(reqwest::header::USER_AGENT, USER_AGENT)
            .timeout(Duration::from_millis(self.timeout_ms))
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(data) = resp.json::<Value>().await {
                    let has = data
                        .get("syncedLyrics")
                        .and_then(|v| v.as_str())
                        .is_some()
                        || data
                            .get("plainLyrics")
                            .and_then(|v| v.as_str())
                            .is_some();
                    if has {
                        return data;
                    }
                }
            }
        }

        // 2. Search fallback.
        let query = format!("{} {}", track_param, artist_param);
        let search_url = format!("https://lrclib.net/api/search?q={}", enc(query.trim()));
        if let Ok(resp) = client
            .get(&search_url)
            .header(reqwest::header::USER_AGENT, USER_AGENT)
            .timeout(Duration::from_millis(self.timeout_ms))
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(search_data) = resp.json::<Value>().await {
                    if let Some(arr) = search_data.as_array() {
                        if !arr.is_empty() {
                            let best = arr
                                .iter()
                                .find(|item| {
                                    item.get("syncedLyrics")
                                        .and_then(|v| v.as_str())
                                        .map(|s| !s.is_empty())
                                        .unwrap_or(false)
                                })
                                .or_else(|| arr.first());
                            if let Some(best) = best {
                                return best.clone();
                            }
                        }
                    }
                }
            }
        }

        Value::Null
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleans_inputs() {
        let (t, a) = LrclibClient::clean_inputs(
            Some("Yellow (Remastered) [Live]"),
            Some("Coldplay, The Bee Gees & Friends"),
        );
        assert_eq!(t, "Yellow");
        assert_eq!(a, "Coldplay");
    }

    #[tokio::test]
    async fn fetch_lyrics_never_panics() {
        let client = LrclibClient::new();
        // Offline -> null; on a networked machine the API may answer — the
        // contract is that the call always resolves without panicking.
        let _ = client
            .fetch_lyrics(Some("xqz-nonexistent-track"), Some("yqz-nonexistent-artist"), None)
            .await;
    }
}
