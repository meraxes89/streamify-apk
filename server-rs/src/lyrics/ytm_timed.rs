//! YouTubeMusicTimedLyricsProvider — tokenless YTM ATV timed-lyrics vector.
//! 1:1 port of `server/src/slices/lyrics/ytm-timed-lyrics.js`: the public
//! Android Music client key (clientName 21, 7.21.50), search -> next (MPLYt_
//! browseId) -> browse (timedLyricsData), merged with a full-JSON videoId
//! regex sweep and stable ranking.

use std::time::Duration;

use serde_json::{json, Value};

const DEFAULT_API_KEY: &str = "AIzaSyC1xlRQImGslL28Q8HqTqD_o-w-r2Q_Z4";
const DEFAULT_UA: &str = "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14)";
const SEARCH_PARAMS_SONGS_ATV: &str = "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D";

#[derive(Debug, Clone)]
struct Candidate {
    vid: String,
    title_text: Option<String>,
    artist_text: Option<String>,
    duration_ms: Option<u64>,
    source: &'static str,
}

pub struct YouTubeMusicTimedLyricsProvider {
    timeout_ms: u64,
}

impl Default for YouTubeMusicTimedLyricsProvider {
    fn default() -> Self {
        Self::new()
    }
}

impl YouTubeMusicTimedLyricsProvider {
    pub fn new() -> Self {
        Self { timeout_ms: 4000 }
    }

    fn client_context() -> Value {
        json!({
            "client": {
                "clientName": "ANDROID_MUSIC",
                "clientVersion": "7.21.50",
                "androidSdkVersion": 34,
                "hl": "en",
                "gl": "US"
            }
        })
    }

    async fn post(&self, endpoint: &str, payload: Value) -> Option<Value> {
        let url = format!("{}?key={}&prettyPrint=false", endpoint, DEFAULT_API_KEY);
        let res = crate::platform::upstream_client()
            .post(&url)
            .timeout(Duration::from_millis(self.timeout_ms))
            .header("content-type", "application/json")
            .header("user-agent", DEFAULT_UA)
            .header("x-youtube-client-name", "21")
            .header("x-youtube-client-version", "7.21.50")
            .json(&payload)
            .send()
            .await
            .ok()?;
        if !res.status().is_success() {
            return None;
        }
        res.json::<Value>().await.ok()
    }

    async fn find_timed_lyrics(&self, video_id: &str) -> Option<String> {
        let next = self
            .post(
                "https://music.youtube.com/youtubei/v1/next",
                json!({
                    "context": Self::client_context(),
                    "videoId": video_id,
                    "isAudioOnly": true
                }),
            )
            .await?;

        // Find the lyric tab's MPLYt_* browseId.
        let mut lyric_browse_id: Option<String> = None;
        let tabs = next
            .pointer("/contents/singleColumnMusicWatchNextResultsRenderer/tabbedRenderer/watchNextTabbedResultsRenderer/tabs")
            .and_then(|t| t.as_array())
            .cloned()
            .or_else(|| {
                next.pointer("/contents/twoColumnBrowseResultsRenderer/tabs")
                    .and_then(|t| t.as_array())
                    .cloned()
            });
        if let Some(tabs) = tabs {
            for tab in &tabs {
                let tr = tab.get("tabRenderer");
                let endpoint = tr.and_then(|t| t.get("endpoint"));
                let browse_id = endpoint
                    .and_then(|e| {
                        e.get("browseEndpoint")
                            .and_then(|b| b.get("browseId"))
                            .and_then(|v| v.as_str())
                            .map(String::from)
                            .or_else(|| {
                                e.get("browseId")
                                    .and_then(|v| v.as_str())
                                    .map(String::from)
                            })
                    });
                let title = tr
                    .and_then(|t| t.get("title"))
                    .and_then(|t| t.as_str());
                let is_lyric_tab = title
                    .map(|t| t.to_uppercase().contains("LYRIC"))
                    .unwrap_or(false)
                    || browse_id
                        .as_deref()
                        .map(|b| b.starts_with("MPLYt_"))
                        .unwrap_or(false);
                if is_lyric_tab {
                    lyric_browse_id = browse_id;
                    break;
                }
            }
        }
        let lyric_browse_id = lyric_browse_id?;

        let browse = self
            .post(
                "https://music.youtube.com/youtubei/v1/browse",
                json!({
                    "context": Self::client_context(),
                    "browseId": lyric_browse_id
                }),
            )
            .await?;
        let timed_data = find_key(&browse, "timedLyricsData")?;
        let Some(arr) = timed_data.as_array() else {
            return None;
        };
        if arr.is_empty() {
            return None;
        }

        let music_note_re =
            regex::Regex::new(r"^[\s♪♫♬]+$").unwrap();
        let trailing_quote_re = regex::Regex::new(r#""+$"#).unwrap();

        let mut lines: Vec<String> = Vec::new();
        for item in arr {
            let start_ms = item
                .pointer("/cueRange/startTimeMilliseconds")
                .and_then(|v| {
                    v.as_str()
                        .and_then(|s| s.parse::<u64>().ok())
                        .or_else(|| v.as_u64())
                })
                .unwrap_or(0);
            let Some(text) = item.get("lyricLine").and_then(|t| t.as_str()) else {
                continue;
            };
            let cleaned = trailing_quote_re.replace_all(text.trim(), "").trim().to_string();
            if cleaned.is_empty() || music_note_re.is_match(&cleaned) {
                continue;
            }
            let mm = start_ms / 60000;
            let ss = (start_ms % 60000) / 1000;
            let xx = (start_ms % 1000) / 10;
            lines.push(format!(
                "[{:02}:{:02}.{:02}]{}",
                mm, ss, xx, cleaned
            ));
        }
        let lrc = lines.join("\n").trim().to_string();
        if lrc.is_empty() {
            None
        } else {
            Some(lrc)
        }
    }

    pub async fn get_timed_lyrics(
        &self,
        title: Option<&str>,
        artist: Option<&str>,
        duration_seconds: Option<u64>,
    ) -> Result<Option<String>, String> {
        let safe_title = clean_title(title.unwrap_or(""));
        if safe_title.is_empty() {
            return Ok(None);
        }
        let safe_artist = clean_artist(artist.unwrap_or(""));

        let query = format!("{} {}", safe_title, safe_artist).trim().to_string();

        let first = self
            .search_candidates_async(&query, &safe_title, &safe_artist, duration_seconds)
            .await;
        let mut tried: Vec<String> = Vec::new();
        if let Some(lrc) = self.try_candidates(&first, &mut tried, 5).await {
            return Ok(Some(lrc));
        }

        // Pass 2: search is non-deterministic — retry & merge.
        let second = self
            .search_candidates_async(&query, &safe_title, &safe_artist, duration_seconds)
            .await;
        let merged = merge_candidates(&first, &second);
        let remaining: Vec<Candidate> = merged
            .into_iter()
            .filter(|c| !tried.contains(&c.vid))
            .collect();
        if let Some(lrc) = self.try_candidates(&remaining, &mut tried, 5).await {
            return Ok(Some(lrc));
        }
        Ok(None)
    }

    async fn try_candidates(
        &self,
        candidates: &[Candidate],
        tried: &mut Vec<String>,
        max: usize,
    ) -> Option<String> {
        let mut n = 0;
        for cand in candidates {
            if n >= max {
                break;
            }
            if tried.contains(&cand.vid) {
                continue;
            }
            tried.push(cand.vid.clone());
            n += 1;
            if let Some(lrc) = self.find_timed_lyrics(&cand.vid).await {
                return Some(lrc);
            }
        }
        None
    }

    async fn search_candidates_async(
        &self,
        query: &str,
        safe_title: &str,
        safe_artist: &str,
        duration_seconds: Option<u64>,
    ) -> Vec<Candidate> {
        let search = self
            .post(
                "https://music.youtube.com/youtubei/v1/search",
                json!({
                    "context": Self::client_context(),
                    "query": query,
                    "params": SEARCH_PARAMS_SONGS_ATV
                }),
            )
            .await;
        match search {
            Some(v) => {
                let collected = collect_candidates(&v);
                rank_candidates(collected, safe_title, safe_artist, duration_seconds)
            }
            None => Vec::new(),
        }
    }

    pub(crate) fn collect_candidates_from_search(search: &Value) -> Vec<Candidate> {
        collect_candidates(search)
    }

    pub(crate) fn rank_candidates(
        candidates: Vec<Candidate>,
        safe_title: &str,
        safe_artist: &str,
        duration_seconds: Option<u64>,
    ) -> Vec<Candidate> {
        rank_candidates(candidates, safe_title, safe_artist, duration_seconds)
    }
}

/// `cleanTitle`: strip delimiter suffixes + noise parens/brackets.
pub fn clean_title(raw_title: &str) -> String {
    if raw_title.is_empty() {
        return String::new();
    }
    let mut title = raw_title.to_string();
    for delim in [" – ", " — ", " - ", " // ", " | "] {
        if let Some(idx) = title.find(delim) {
            let parts: Vec<&str> = title.split(delim).collect();
            if parts.len() == 2 {
                title = parts[0].trim().to_string();
            }
            let _ = idx;
        }
    }
    let noise_re = regex::Regex::new(r"(?i)\((?:official|audio|video|remastered|remaster|radio edit|edit|deluxe|version|feat\.|feat|ft\.|with|bonus|live|acoustic|anniversary|lyrics|lyric video|hd|4k|mv|topic|vevo).*?\)|\[.*?\]").unwrap();
    noise_re.replace_all(&title, "").trim().to_string()
}

/// `cleanArtist`.
pub fn clean_artist(raw_artist: &str) -> String {
    let topic_re = regex::Regex::new(r"(?i)(\s*-\s*Topic|\s*VEVO|\s*Official)").unwrap();
    let feat_re = regex::Regex::new(r"(?i)(feat\.|ft\.).*").unwrap();
    let cleaned = feat_re
        .replace_all(&topic_re.replace_all(raw_artist, ""), "")
        .to_string();
    let first = cleaned.split(',').next().unwrap_or("").trim().to_string();
    if first.is_empty() {
        raw_artist.trim().to_string()
    } else {
        first
    }
}

fn runs_text_v(node: Option<&Value>) -> String {
    let Some(node) = node else {
        return String::new();
    };
    if let Some(runs) = node.get("runs").and_then(|r| r.as_array()) {
        return runs
            .iter()
            .filter_map(|r| r.get("text").and_then(|t| t.as_str()))
            .collect::<Vec<&str>>()
            .join("");
    }
    node.get("text")
        .and_then(|t| t.as_str())
        .unwrap_or("")
        .to_string()
}

fn parse_duration_ms(sub: &str) -> Option<u64> {
    // (\d+):(\d{2})
    let re = regex::Regex::new(r"(\d+):(\d{2})").unwrap();
    let caps = re.captures(sub)?;
    let min: u64 = caps.get(1)?.as_str().parse().ok()?;
    let sec: u64 = caps.get(2)?.as_str().parse().ok()?;
    Some((min * 60 + sec) * 1000)
}

fn collect_candidates(search: &Value) -> Vec<Candidate> {
    let mut out: Vec<Candidate> = Vec::new();
    let mut seen: Vec<String> = Vec::new();

    // Top card.
    if let Some(top) = find_key(search, "musicCardShelfRenderer") {
        let vid = top
            .pointer("/onTap/watchEndpoint/videoId")
            .and_then(|v| v.as_str())
            .map(String::from);
        if let Some(vid) = vid {
            add_candidate(
                &mut out,
                &mut seen,
                vid,
                None,
                None,
                None,
                "topCard",
            );
        }
    }

    // Shelf items.
    if let Some(shelf) = find_key(search, "musicShelfRenderer") {
        if let Some(contents) = shelf.get("contents").and_then(|c| c.as_array()) {
            for item in contents {
                let renderer = item
                    .get("musicResponsiveListItemRenderer")
                    .or_else(|| item.get("musicTwoColumnItemRenderer"));
                let Some(renderer) = renderer else { continue };
                let vid = renderer
                    .pointer("/playlistItemData/videoId")
                    .or_else(|| renderer.pointer("/navigationEndpoint/watchEndpoint/videoId"))
                    .or_else(|| renderer.pointer("/doubleTapEndpoint/watchEndpoint/videoId"))
                    .and_then(|v| v.as_str())
                    .map(String::from);
                let title_text = Some(runs_text_v(renderer.get("title")));
                let sub = runs_text_v(renderer.get("subtitle"));
                let artist_text = renderer
                    .pointer("/playlistItemData/artists")
                    .and_then(|a| a.as_array())
                    .map(|list| {
                        list.iter()
                            .filter_map(|x| x.get("name").and_then(|n| n.as_str()))
                            .collect::<Vec<&str>>()
                            .join(", ")
                    })
                    .filter(|s| !s.is_empty())
                    .or(Some(sub.clone()));
                let duration_ms = parse_duration_ms(&sub)
                    .or(renderer
                        .pointer("/playlistItemData/durationMs")
                        .and_then(|v| v.as_u64()));
                if let Some(vid) = vid {
                    add_candidate(
                        &mut out,
                        &mut seen,
                        vid,
                        title_text,
                        artist_text,
                        duration_ms,
                        "shelf",
                    );
                }
            }
        }
    }

    // Full-JSON regex sweep (merged, not only when the shelf is empty).
    let text = serde_json::to_string(search).unwrap_or_default();
    let re = regex::Regex::new(r#""videoId"\s*:\s*"([a-zA-Z0-9_-]{11})""#).unwrap();
    for caps in re.captures_iter(&text) {
        let vid = caps.get(1).unwrap().as_str().to_string();
        add_candidate(&mut out, &mut seen, vid, None, None, None, "sweep");
    }

    out
}

#[allow(clippy::too_many_arguments)]
fn add_candidate(
    out: &mut Vec<Candidate>,
    seen: &mut Vec<String>,
    vid: String,
    title_text: Option<String>,
    artist_text: Option<String>,
    duration_ms: Option<u64>,
    source: &'static str,
) {
    let vid_re = regex::Regex::new(r"^[a-zA-Z0-9_-]{11}$").unwrap();
    if !vid_re.is_match(&vid) || seen.contains(&vid) {
        return;
    }
    seen.push(vid.clone());
    out.push(Candidate {
        vid,
        title_text,
        artist_text,
        duration_ms,
        source,
    });
}

fn merge_candidates(a: &[Candidate], b: &[Candidate]) -> Vec<Candidate> {
    let mut seen: Vec<String> = Vec::new();
    let mut out: Vec<Candidate> = Vec::new();
    for c in a.iter().chain(b.iter()) {
        if !seen.contains(&c.vid) {
            seen.push(c.vid.clone());
            out.push(c.clone());
        }
    }
    out
}

fn norm(s: &str) -> String {
    let re = regex::Regex::new(r"[^a-z0-9\s]").unwrap();
    let lower = s.to_lowercase();
    let replaced = re.replace_all(&lower, " ");
    let squashed: Vec<&str> = replaced.split_whitespace().collect();
    squashed.join(" ")
}

fn rank_candidates(
    candidates: Vec<Candidate>,
    safe_title: &str,
    safe_artist: &str,
    duration_seconds: Option<u64>,
) -> Vec<Candidate> {
    let title_n = norm(safe_title);
    let artist_n = norm(safe_artist);
    let target_ms = duration_seconds.map(|s| s * 1000);

    let mut scored: Vec<(Candidate, f64)> = candidates
        .into_iter()
        .enumerate()
        .map(|(idx, c)| {
            let mut score = 0.0f64;
            let t = norm(c.title_text.as_deref().unwrap_or(""));
            let a = norm(c.artist_text.as_deref().unwrap_or(""));
            if !title_n.is_empty() && !t.is_empty() && (t.contains(&title_n) || title_n.contains(&t)) {
                score += 3.0;
            }
            if !artist_n.is_empty() && !a.is_empty() && a.contains(&artist_n) {
                score += 2.0;
            }
            if let (Some(target), Some(ms)) = (target_ms, c.duration_ms) {
                if target.abs_diff(ms) <= 5000 {
                    score += 2.0;
                }
            }
            match c.source {
                "topCard" => score += 1.0,
                "shelf" => score += 1.0,
                _ => {}
            }
            score -= idx as f64 * 0.001;
            (c, score)
        })
        .collect();

    scored.sort_by(|x, y| {
        y.1.partial_cmp(&x.1)
            .unwrap_or(std::cmp::Ordering::Equal)
    });
    scored.into_iter().map(|(c, _)| c).collect()
}

/// Depth-first recursive key search (`findKey`).
pub fn find_key<'a>(node: &'a Value, key: &str) -> Option<&'a Value> {
    match node {
        Value::Object(map) => {
            if let Some(v) = map.get(key) {
                return Some(v);
            }
            for v in map.values() {
                if let Some(hit) = find_key(v, key) {
                    return Some(hit);
                }
            }
            None
        }
        Value::Array(arr) => {
            for item in arr {
                if let Some(hit) = find_key(item, key) {
                    return Some(hit);
                }
            }
            None
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleans_titles() {
        assert_eq!(clean_title("Yellow - Topic"), "Yellow");
        assert_eq!(clean_title("Yellow (Remastered)"), "Yellow");
        assert_eq!(clean_title("Some Song [Official Video]"), "Some Song");
        assert_eq!(clean_title("Plain Title"), "Plain Title");
    }

    #[test]
    fn cleans_artists() {
        assert_eq!(clean_artist("Coldplay - Topic"), "Coldplay");
        assert_eq!(clean_artist("Artist A feat. Someone"), "Artist A");
        assert_eq!(clean_artist("A, B, C"), "A");
    }

    #[test]
    fn find_key_recursion() {
        let v = json!({ "a": { "b": [ { "timedLyricsData": [ { "lyricLine": "x" } ] } ] } });
        let found = find_key(&v, "timedLyricsData").unwrap();
        assert!(found.is_array());
        assert!(find_key(&v, "missing").is_none());
    }

    #[test]
    fn collect_and_rank_candidates() {
        let search = json!({
            "musicShelfRenderer": {
                "contents": [
                    { "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "AAAAAAAAAAA" },
                        "title": { "runs": [ { "text": "Yellow" } ] },
                        "subtitle": { "runs": [ { "text": "Coldplay • 4:29" } ] }
                    } },
                    { "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "BBBBBBBBBBB" },
                        "title": { "runs": [ { "text": "Unrelated" } ] },
                        "subtitle": { "runs": [ { "text": "Someone • 3:00" } ] }
                    } }
                ]
            },
            "extra": { "videoId": "CCCCCCCCCC0" }
        });
        let collected = collect_candidates(&search);
        // Sweep adds CCCCCCCCCC0.
        assert!(collected.len() >= 2);
        let ranked = rank_candidates(collected, "Yellow", "Coldplay", Some(269));
        assert_eq!(ranked[0].vid, "AAAAAAAAAAA");
        assert!(ranked[0].duration_ms.is_some());
    }

    #[test]
    fn duration_ms_parse() {
        assert_eq!(parse_duration_ms("Coldplay • 4:29"), Some(269_000));
        assert_eq!(parse_duration_ms("no time"), None);
    }

    #[test]
    fn norm_strings() {
        assert_eq!(norm("Cold-play!"), "cold play");
    }
}
