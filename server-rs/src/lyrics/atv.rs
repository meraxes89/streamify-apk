//! Port of `server/src/slices/lyrics/ytm-timed-lyrics.js` — the
//! tokenless YTM ATV timed-lyrics vector.
//!
//! Speaks the YouTube Music internal InnerTube API with the public
//! Android Music client key (clientName 21, clientVersion 7.21.50):
//!
//! * `POST /youtubei/v1/search` — song candidates
//! * `POST /youtubei/v1/next`   — `MPLYt_*` lyric browseId
//! * `POST /youtubei/v1/browse` — `timedLyricsData`
//!
//! Returns LRC text (`[mm:ss.xx] lyric`), timed to the actual audio
//! stream.

use std::time::Duration;

use serde_json::{json, Value};

const DEFAULT_API_KEY: &str = "AIzaSyC1xlRQImGslL28Q8HqTqD_o-w-r2Q_Z4";
const DEFAULT_UA: &str = "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14)";
const SEARCH_PARAMS_SONGS_ATV: &str = "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D";

fn android_music_context() -> Value {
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

async fn post(http: &reqwest::Client, endpoint: &str, payload: Value) -> Option<Value> {
    let url = format!("{endpoint}?key={DEFAULT_API_KEY}&prettyPrint=false");
    let res = http
        .post(&url)
        .header("content-type", "application/json")
        .header("user-agent", DEFAULT_UA)
        .header("x-youtube-client-name", "21")
        .header("x-youtube-client-version", "7.21.50")
        .timeout(Duration::from_millis(8000))
        .json(&payload)
        .send()
        .await
        .ok()?;
    if !res.status().is_success() {
        return None;
    }
    res.json::<Value>().await.ok()
}

/// Port of `getTimedLyrics` — explicit videoId goes direct; otherwise two
/// ranked search passes.
pub async fn get_timed_lyrics(
    http: &reqwest::Client,
    title: Option<&str>,
    artist: Option<&str>,
    video_id: Option<&str>,
    duration_seconds: Option<u64>,
) -> Option<String> {
    let safe_title = clean_title(title.unwrap_or(""));
    if safe_title.is_empty() {
        return None;
    }
    let safe_artist = clean_artist(artist.unwrap_or(""));

    if let Some(video_id) = video_id {
        return find_timed_lyrics(http, video_id).await;
    }

    let query = format!("{safe_title} {safe_artist}").trim().to_string();
    let mut tried: Vec<String> = Vec::new();

    // Pass 1: single search sweep, ranked candidates.
    let first = search_candidates(http, &query, &safe_title, &safe_artist, duration_seconds).await;
    if let Some(lrc) = try_candidates(http, &first, &mut tried, 5).await {
        return Some(lrc);
    }

    // Pass 2: retry & merge, try the remaining candidates.
    let second = search_candidates(http, &query, &safe_title, &safe_artist, duration_seconds).await;
    let merged = merge_candidates(&first, &second);
    let remaining: Vec<Candidate> = merged
        .into_iter()
        .filter(|c| !tried.contains(&c.vid))
        .collect();
    try_candidates(http, &remaining, &mut tried, 5).await
}

async fn try_candidates(
    http: &reqwest::Client,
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
        if let Some(lrc) = find_timed_lyrics(http, &cand.vid).await {
            return Some(lrc);
        }
    }
    None
}

async fn search_candidates(
    http: &reqwest::Client,
    query: &str,
    safe_title: &str,
    safe_artist: &str,
    duration_seconds: Option<u64>,
) -> Vec<Candidate> {
    let payload = json!({
        "context": android_music_context(),
        "query": query,
        "params": SEARCH_PARAMS_SONGS_ATV,
    });
    let search = post(http, "https://music.youtube.com/youtubei/v1/search", payload).await;
    match search {
        Some(search) => rank_candidates(
            collect_candidates(&search),
            safe_title,
            safe_artist,
            duration_seconds,
        ),
        None => Vec::new(),
    }
}

async fn find_timed_lyrics(http: &reqwest::Client, video_id: &str) -> Option<String> {
    let next = post(
        http,
        "https://music.youtube.com/youtubei/v1/next",
        json!({
            "context": android_music_context(),
            "videoId": video_id,
            "isAudioOnly": true
        }),
    )
    .await?;

    let mut lyric_browse_id: Option<String> = None;
    let tabs = [
        next.pointer("/contents/singleColumnMusicWatchNextResultsRenderer/tabbedRenderer/watchNextTabbedResultsRenderer/tabs"),
        next.pointer("/contents/twoColumnBrowseResultsRenderer/tabs"),
    ];
    for tabs in tabs.iter().flatten() {
        if let Some(tab_array) = tabs.as_array() {
            for tab in tab_array {
                let endpoint = tab
                    .pointer("/tabRenderer/endpoint")
                    .cloned()
                    .unwrap_or(Value::Null);
                let browse_id = endpoint
                    .pointer("/browseEndpoint/browseId")
                    .and_then(Value::as_str)
                    .or_else(|| endpoint.get("browseId").and_then(Value::as_str))
                    .map(str::to_string);
                let title = tab
                    .pointer("/tabRenderer/title")
                    .and_then(Value::as_str)
                    .map(str::to_string);
                let is_lyric_tab = title
                    .as_deref()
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
    }
    let lyric_browse_id = lyric_browse_id?;

    let browse = post(
        http,
        "https://music.youtube.com/youtubei/v1/browse",
        json!({
            "context": android_music_context(),
            "browseId": lyric_browse_id,
        }),
    )
    .await?;

    let timed_data = find_key(&browse, "timedLyricsData")?;
    let items = timed_data.as_array()?;
    if items.is_empty() {
        return None;
    }

    let mut lines: Vec<String> = Vec::new();
    for item in items {
        let start_ms_str = item.pointer("/cueRange/startTimeMilliseconds");
        let start_ms = match start_ms_str {
            Some(Value::String(s)) => s.parse::<u64>().unwrap_or(0),
            Some(Value::Number(n)) => n.as_u64().unwrap_or(0),
            _ => 0,
        };
        let text = match item.get("lyricLine") {
            Some(Value::String(s)) => s.clone(),
            _ => continue,
        };
        let cleaned = text.trim().trim_end_matches('"').trim().to_string();
        // Drop YTM placeholder cues (bare music symbols like ♪).
        if cleaned.is_empty() || is_placeholder_cue(&cleaned) {
            continue;
        }
        let mm = start_ms / 60000;
        let ss = (start_ms % 60000) / 1000;
        let xx = (start_ms % 1000) / 10;
        lines.push(format!("[{mm:02}:{ss:02}.{xx:02}]{cleaned}"));
    }
    let lrc = lines.join("\n").trim().to_string();
    if lrc.is_empty() {
        None
    } else {
        Some(lrc)
    }
}

fn is_placeholder_cue(text: &str) -> bool {
    text.chars().all(|c| c.is_whitespace() || "♪♫♬".contains(c))
}

// ---------------------------------------------------------------------------
// Candidate collection & ranking (pure logic, unit tested)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq)]
pub struct Candidate {
    pub vid: String,
    pub title_text: Option<String>,
    pub artist_text: Option<String>,
    pub duration_ms: Option<u64>,
    pub source: &'static str,
}

/// Port of `_collectCandidates`: musicCardShelfRenderer top card,
/// musicShelfRenderer items, and a full-JSON `videoId` regex sweep —
/// merged (dedup, insertion order).
pub fn collect_candidates(search: &Value) -> Vec<Candidate> {
    let mut out: Vec<Candidate> = Vec::new();
    let mut seen: std::collections::HashSet<String> = std::collections::HashSet::new();

    macro_rules! add {
        ($vid:expr, $title:expr, $artist:expr, $dur:expr, $source:expr) => {
            if let Some(vid) = $vid {
                let vid: String = vid;
                if vid.len() == 11
                    && vid
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
                    && !seen.contains(&vid)
                {
                    seen.insert(vid.clone());
                    out.push(Candidate {
                        vid,
                        title_text: $title,
                        artist_text: $artist,
                        duration_ms: $dur,
                        source: $source,
                    });
                }
            }
        };
    }

    // Top card.
    if let Some(top) = find_key(search, "musicCardShelfRenderer") {
        let vid = top
            .pointer("/onTap/watchEndpoint/videoId")
            .and_then(Value::as_str)
            .map(str::to_string);
        add!(vid, None, None, None, "topCard");
    }

    // Shelf items.
    if let Some(shelf) = find_key(search, "musicShelfRenderer") {
        if let Some(contents) = shelf.get("contents").and_then(Value::as_array) {
            for item in contents {
                let renderer = item
                    .get("musicResponsiveListItemRenderer")
                    .or_else(|| item.get("musicTwoColumnItemRenderer"));
                let Some(renderer) = renderer else { continue };
                let vid = renderer
                    .pointer("/playlistItemData/videoId")
                    .or_else(|| renderer.pointer("/navigationEndpoint/watchEndpoint/videoId"))
                    .or_else(|| renderer.pointer("/doubleTapEndpoint/watchEndpoint/videoId"))
                    .and_then(Value::as_str)
                    .map(str::to_string);
                let title_text = runs_text(renderer.get("title"));
                let sub = runs_text(renderer.get("subtitle"));
                let artist_text = renderer
                    .pointer("/playlistItemData/artists")
                    .and_then(Value::as_array)
                    .map(|artists| {
                        artists
                            .iter()
                            .filter_map(|a| a.get("name").and_then(Value::as_str))
                            .collect::<Vec<_>>()
                            .join(", ")
                    })
                    .or(sub.clone());
                let duration_ms = parse_duration_ms(sub.as_deref())
                    .or_else(|| renderer.pointer("/playlistItemData/durationMs").and_then(Value::as_u64));
                add!(vid, title_text, artist_text, duration_ms, "shelf");
            }
        }
    }

    // Full-JSON regex sweep (merged, not only when the shelf is empty).
    if let Ok(serialized) = serde_json::to_string(search) {
        let re = regex::Regex::new("\"videoId\"\\s*:\\s*\"([a-zA-Z0-9_-]{11})\"").unwrap();
        for m in re.captures_iter(&serialized) {
            let vid = m.get(1).map(|x| x.as_str().to_string());
            add!(vid, None, None, None, "sweep");
        }
    }

    out
}

/// Port of `_rankCandidates`: title match + artist match + duration
/// proximity + shelf metadata, stable.
pub fn rank_candidates(
    candidates: Vec<Candidate>,
    safe_title: &str,
    safe_artist: &str,
    duration_seconds: Option<u64>,
) -> Vec<Candidate> {
    let title_n = norm(safe_title);
    let artist_n = norm(safe_artist);
    let target_ms = duration_seconds.map(|d| d * 1000);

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
            if let (Some(target), Some(dur)) = (target_ms, c.duration_ms) {
                if target.abs_diff(dur) <= 5000 {
                    score += 2.0;
                }
            }
            match c.source {
                "topCard" => score += 1.0,
                "shelf" => score += 1.0, // shelf items carry metadata
                _ => {}
            }
            score -= idx as f64 * 0.001; // stable ordering
            (c, score)
        })
        .collect();
    scored.sort_by(|x, y| y.1.partial_cmp(&x.1).unwrap_or(std::cmp::Ordering::Equal));
    scored.into_iter().map(|(c, _)| c).collect()
}

fn merge_candidates(a: &[Candidate], b: &[Candidate]) -> Vec<Candidate> {
    let mut seen = std::collections::HashSet::new();
    let mut out = Vec::new();
    for c in a.iter().chain(b.iter()) {
        if !seen.contains(&c.vid) {
            seen.insert(c.vid.clone());
            out.push(c.clone());
        }
    }
    out
}

// ---------------------------------------------------------------------------
// Pure helpers (ports of the module functions)
// ---------------------------------------------------------------------------

/// Port of `cleanTitle`.
pub fn clean_title(raw_title: &str) -> String {
    if raw_title.is_empty() {
        return String::new();
    }
    let mut title = raw_title.to_string();
    for delim in [" – ", " — ", " - ", " // ", " | "] {
        if title.contains(delim) {
            let parts: Vec<&str> = title.split(delim).collect();
            if parts.len() == 2 {
                title = parts[0].trim().to_string();
            }
        }
    }
    let noise = regex::Regex::new(
        r#"(?i)\((?:official|audio|video|remastered|remaster|radio edit|edit|deluxe|version|feat\.|feat|ft\.|with|bonus|live|acoustic|anniversary|lyrics|lyric video|hd|4k|mv|topic|vevo).*?\)|\[.*?\]"#,
    )
    .unwrap();
    title = noise.replace_all(&title, "").trim().to_string();
    title
}

/// Port of `cleanArtist`.
pub fn clean_artist(raw_artist: &str) -> String {
    if raw_artist.is_empty() {
        return String::new();
    }
    let topic = regex::Regex::new(r"(?i)(\s*-\s*Topic|\s*VEVO|\s*Official)").unwrap();
    let feat = regex::Regex::new(r"(?i)(feat\.|ft\.).*").unwrap();
    let no_topic = topic.replace_all(raw_artist, "");
    let artist = feat.replace_all(&no_topic, "");
    let first = artist.split(',').next().unwrap_or("").trim().to_string();
    if first.is_empty() {
        raw_artist.trim().to_string()
    } else {
        first
    }
}

/// Port of `findKey`: depth-first recursive key lookup.
pub fn find_key<'a>(node: &'a Value, key: &str) -> Option<&'a Value> {
    match node {
        Value::Object(map) => {
            if let Some(hit) = map.get(key) {
                return Some(hit);
            }
            for (_k, v) in map {
                if let Some(hit) = find_key(v, key) {
                    return Some(hit);
                }
            }
            None
        }
        Value::Array(items) => {
            for item in items {
                if let Some(hit) = find_key(item, key) {
                    return Some(hit);
                }
            }
            None
        }
        _ => None,
    }
}

fn runs_text(node: Option<&Value>) -> Option<String> {
    let node = node?;
    match node {
        Value::String(s) => Some(s.clone()),
        Value::Object(obj) => {
            if let Some(runs) = obj.get("runs").and_then(Value::as_array) {
                Some(
                    runs.iter()
                        .map(|r| r.get("text").and_then(Value::as_str).unwrap_or(""))
                        .collect::<Vec<_>>()
                        .join(""),
                )
            } else {
                obj.get("text").and_then(Value::as_str).map(str::to_string)
            }
        }
        _ => None,
    }
}

/// Port of `norm`.
pub fn norm(s: &str) -> String {
    let lowered = s.to_lowercase();
    let cleaned: String = lowered
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c.is_whitespace() { c } else { ' ' })
        .collect();
    let collapsed = regex::Regex::new(r"\s+").unwrap().replace_all(&cleaned, " ");
    collapsed.trim().to_string()
}

/// Port of `parseDurationMs` — `(\d+):(\d{2})` from a subtitle string.
pub fn parse_duration_ms(sub: Option<&str>) -> Option<u64> {
    let sub = sub?;
    let re = regex::Regex::new(r"(\d+):(\d{2})").unwrap();
    let m = re.captures(sub)?;
    let minutes: u64 = m.get(1)?.as_str().parse().ok()?;
    let seconds: u64 = m.get(2)?.as_str().parse().ok()?;
    Some((minutes * 60 + seconds) * 1000)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clean_title_strips_noise() {
        assert_eq!(clean_title("Yellow"), "Yellow");
        assert_eq!(clean_title("Yellow (Official Audio)"), "Yellow");
        assert_eq!(clean_title("Yellow [Live]"), "Yellow");
        assert_eq!(clean_title("Artist - Yellow"), "Artist"); // split on " - "
        assert_eq!(clean_title("Yellow (Lyric Video) [HD]"), "Yellow");
        assert_eq!(clean_title(""), "");
    }

    #[test]
    fn clean_artist_strips_topic_and_feat() {
        assert_eq!(clean_artist("Coldplay - Topic"), "Coldplay");
        assert_eq!(clean_artist("ColdplayVEVO"), "Coldplay");
        assert_eq!(clean_artist("Coldplay feat. Someone"), "Coldplay");
        assert_eq!(clean_artist("A, B"), "A");
        assert_eq!(clean_artist(""), "");
    }

    #[test]
    fn norm_lowers_and_collapses() {
        assert_eq!(norm("Hello, World!"), "hello world");
        assert_eq!(norm("  Multiple   Spaces  "), "Multiple Spaces".to_lowercase());
    }

    #[test]
    fn parse_duration_ms_from_subtitle() {
        assert_eq!(
            parse_duration_ms(Some("Coldplay • 4:29 • Album")),
            Some(269_000)
        );
        assert_eq!(parse_duration_ms(Some("no duration")), None);
        assert_eq!(parse_duration_ms(None), None);
    }

    #[test]
    fn find_key_recurses() {
        let v = json!({ "a": { "b": [ { "timedLyricsData": [1, 2] } ] } });
        assert_eq!(find_key(&v, "timedLyricsData"), Some(&json!([1, 2])));
        assert_eq!(find_key(&v, "missing"), None);
    }

    fn candidate(vid: &str, title: &str, artist: &str, dur: Option<u64>, source: &'static str) -> Candidate {
        Candidate {
            vid: vid.to_string(),
            title_text: Some(title.to_string()),
            artist_text: Some(artist.to_string()),
            duration_ms: dur,
            source,
        }
    }

    #[test]
    fn rank_prefers_exact_title_artist_duration() {
        let cands = vec![
            candidate("AAAAAAAAAAA", "Unrelated Song", "Someone", Some(180_000), "shelf"),
            candidate("BBBBBBBBBBB", "Yellow", "Coldplay", Some(269_000), "shelf"),
            candidate("CCCCCCCCCCC", "Yellow (Live)", "Coldplay", None, "sweep"),
        ];
        let ranked = rank_candidates(cands, "Yellow", "Coldplay", Some(269));
        assert_eq!(ranked[0].vid, "BBBBBBBBBBB");
    }

    #[test]
    fn collect_candidates_from_shelf_and_sweep() {
        let search = json!({
            "contents": {
                "sectionListRenderer": {
                    "contents": [{
                        "musicShelfRenderer": {
                            "contents": [
                                { "musicResponsiveListItemRenderer": {
                                    "playlistItemData": { "videoId": "H3Kzh6RrnMc" },
                                    "title": { "runs": [ { "text": "Yellow" } ] },
                                    "subtitle": { "runs": [ { "text": "Coldplay" }, { "text": " • " }, { "text": "4:29" } ] }
                                }}
                            ]
                        }
                    }]
                },
                "extra": { "videoId": "ZZZZZZZZZZZ" }
            }
        });
        let cands = collect_candidates(&search);
        assert!(cands.iter().any(|c| c.vid == "H3Kzh6RrnMc" && c.source == "shelf"));
        // Sweep adds ids found anywhere in the JSON.
        assert!(cands.iter().any(|c| c.vid == "ZZZZZZZZZZZ" && c.source == "sweep"));
        // Shelf candidates carry title/artist/duration metadata.
        let shelf = cands.iter().find(|c| c.source == "shelf").unwrap();
        assert_eq!(shelf.title_text.as_deref(), Some("Yellow"));
        assert_eq!(shelf.duration_ms, Some(269_000));
    }

    #[test]
    fn placeholder_cues() {
        assert!(is_placeholder_cue("♪"));
        assert!(is_placeholder_cue(" ♫ "));
        assert!(!is_placeholder_cue("real lyric"));
    }
}
