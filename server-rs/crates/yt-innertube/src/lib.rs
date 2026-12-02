//! Owned InnerTube request builder and typed `PlayerOutcome` classifier.
//!
//! Enforces `Session` coherence on every player request and maps YouTube's
//! `playabilityStatus` + `streamingData` into an explicit routing taxonomy:
//! `Direct | Cipher | SabrOnly | BotCheck | Terminal`.

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use yt_identity::Session;

pub const GAPI_ENDPOINT: &str =
    "https://youtubei.googleapis.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false";

#[derive(Debug, Clone)]
pub struct BuiltPlayerRequest {
    pub url: &'static str,
    pub headers: Vec<(String, String)>,
    pub body_bytes: Vec<u8>,
}

impl BuiltPlayerRequest {
    pub fn header_pairs(&self) -> Vec<(&str, &str)> {
        self.headers
            .iter()
            .map(|(k, v)| (k.as_str(), v.as_str()))
            .collect()
    }
}

pub struct PlayerRequest;

impl PlayerRequest {
    /// Construct a player request strictly from a coherent `Session`.
    pub fn build(
        session: &Session,
        video_id: &str,
        po_token: Option<&str>,
    ) -> Result<BuiltPlayerRequest, String> {
        let mut client_context = json!({
            "clientName": session.persona.name,
            "clientVersion": session.persona.version,
            "gl": session.gl,
            "hl": session.hl,
            "userAgent": session.persona.ua,
        });

        if let Some(extra) = session.persona.extra.as_object() {
            if let Some(obj) = client_context.as_object_mut() {
                for (k, v) in extra {
                    obj.insert(k.clone(), v.clone());
                }
            }
        }
        if let Some(vd) = &session.visitor_data {
            if let Some(obj) = client_context.as_object_mut() {
                obj.insert("visitorData".into(), json!(vd.as_str()));
            }
        }
        if let Some(token) = po_token {
            if let Some(obj) = client_context.as_object_mut() {
                obj.insert(
                    "serviceIntegrityDimensions".into(),
                    json!({ "poToken": token }),
                );
            }
        }

        let body = json!({
            "contentCheckOk": true,
            "context": { "client": client_context },
            "racyCheckOk": true,
            "videoId": video_id,
        });

        let mut headers = vec![
            ("Content-Type".to_string(), "application/json".to_string()),
            ("User-Agent".to_string(), session.persona.ua.clone()),
            (
                "x-youtube-client-name".to_string(),
                session.persona.number.clone(),
            ),
            (
                "x-youtube-client-version".to_string(),
                session.persona.version.clone(),
            ),
            ("Accept".to_string(), "application/json".to_string()),
        ];

        let header_vd = session.visitor_data.as_ref().map(|v| v.as_str());
        if let Some(vd) = header_vd {
            headers.push(("x-goog-visitor-id".to_string(), vd.to_string()));
        }

        // Assert identity coherence before returning.
        let body_cn = body["context"]["client"]["clientName"]
            .as_str()
            .unwrap_or("");
        let body_cv = body["context"]["client"]["clientVersion"]
            .as_str()
            .unwrap_or("");
        let body_vd = body["context"]["client"]["visitorData"].as_str();
        session.check_coherence(
            body_cn,
            body_cv,
            &session.persona.number,
            &session.persona.version,
            &session.persona.ua,
            body_vd,
            header_vd,
        )?;

        let body_bytes =
            serde_json::to_vec(&body).map_err(|e| format!("serialize player body: {e}"))?;

        Ok(BuiltPlayerRequest {
            url: GAPI_ENDPOINT,
            headers,
            body_bytes,
        })
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct AudioFormat {
    pub itag: u64,
    pub mime_type: String,
    pub url: Option<String>,
    pub signature_cipher: Option<String>,
    pub content_length: Option<u64>,
    pub approx_duration_ms: Option<i64>,
    pub bitrate: Option<u64>,
    pub audio_sample_rate: Option<String>,
    pub last_modified: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum TerminalReason {
    Unavailable,
    Private,
    GeoBlock,
    AgeGate,
    Drm,
    LiveUnsupported,
    NotFound,
}

impl TerminalReason {
    pub fn as_str(&self) -> &'static str {
        match self {
            TerminalReason::Unavailable => "unavailable",
            TerminalReason::Private => "private",
            TerminalReason::GeoBlock => "geo_block",
            TerminalReason::AgeGate => "age_gate",
            TerminalReason::Drm => "drm",
            TerminalReason::LiveUnsupported => "live_unsupported",
            TerminalReason::NotFound => "not_found",
        }
    }
}

#[derive(Debug, Clone)]
pub struct PlayerMetadata {
    pub video_id: Option<String>,
    pub title: String,
    pub artist: String,
    pub duration_ms: Option<i64>,
    pub visitor_data: Option<String>,
}

#[derive(Debug, Clone)]
pub struct DirectPlayerData {
    pub meta: PlayerMetadata,
    pub selected: AudioFormat,
    pub all_audio: Vec<AudioFormat>,
    pub persona: String,
}

#[derive(Debug, Clone)]
pub struct CipherPlayerData {
    pub meta: PlayerMetadata,
    pub selected: AudioFormat,
    pub all_audio: Vec<AudioFormat>,
    pub server_abr_streaming_url: Option<String>,
    pub video_playback_ustreamer_config: Option<String>,
    pub persona: String,
}

#[derive(Debug, Clone)]
pub struct SabrPlayerData {
    pub meta: PlayerMetadata,
    pub server_abr_streaming_url: String,
    pub video_playback_ustreamer_config: String,
    pub audio_formats: Vec<AudioFormat>,
    pub persona: String,
}

#[derive(Debug, Clone)]
pub enum PlayerOutcome {
    Direct(DirectPlayerData),
    Cipher(CipherPlayerData),
    SabrOnly(SabrPlayerData),
    BotCheck { persona: String, reason: String },
    Terminal { reason: TerminalReason, message: String },
}

fn parse_formats(raw: &Value) -> Vec<AudioFormat> {
    let mut out = Vec::new();
    for key in ["adaptiveFormats", "formats"] {
        if let Some(arr) = raw["streamingData"][key].as_array() {
            for f in arr {
                let mime = f["mimeType"].as_str().unwrap_or("").to_string();
                if !mime.starts_with("audio/") {
                    continue;
                }
                let itag = f["itag"].as_u64().unwrap_or(0);
                let url = f["url"].as_str().map(String::from);
                let signature_cipher = f["signatureCipher"]
                    .as_str()
                    .or_else(|| f["cipher"].as_str())
                    .map(String::from);
                let content_length = f["contentLength"]
                    .as_str()
                    .and_then(|s| s.parse::<u64>().ok())
                    .or_else(|| f["contentLength"].as_u64());
                let approx_duration_ms = f["approxDurationMs"]
                    .as_str()
                    .and_then(|s| s.parse::<i64>().ok())
                    .or_else(|| f["approxDurationMs"].as_i64());
                let bitrate = f["bitrate"].as_u64();
                let audio_sample_rate = f["audioSampleRate"].as_str().map(String::from);
                let last_modified = f["lastModified"]
                    .as_str()
                    .and_then(|s| s.parse::<u64>().ok())
                    .or_else(|| f["lastModified"].as_u64());
                out.push(AudioFormat {
                    itag,
                    mime_type: mime,
                    url,
                    signature_cipher,
                    content_length,
                    approx_duration_ms,
                    bitrate,
                    audio_sample_rate,
                    last_modified,
                });
            }
        }
    }
    out
}

/// Select elite audio format: Opus (251) -> AAC (140) -> any `audio/*`.
pub fn select_elite_audio(formats: &[AudioFormat], require_direct_url: bool) -> Option<AudioFormat> {
    let pred = |f: &&AudioFormat| !require_direct_url || f.url.is_some();
    formats
        .iter()
        .find(|f| f.itag == 251 && pred(f))
        .or_else(|| formats.iter().find(|f| f.itag == 140 && pred(f)))
        .or_else(|| formats.iter().find(|f| pred(f)))
        .cloned()
}

/// Classify a raw `/youtubei/v1/player` JSON response into `PlayerOutcome`.
pub fn classify_player_response(raw: &Value, persona: &str) -> PlayerOutcome {
    let visitor_data = raw["responseContext"]["visitorData"]
        .as_str()
        .map(String::from);
    let length_secs = raw["videoDetails"]["lengthSeconds"]
        .as_str()
        .and_then(|s| s.parse::<i64>().ok())
        .or_else(|| raw["videoDetails"]["lengthSeconds"].as_i64());

    let meta = PlayerMetadata {
        video_id: raw["videoDetails"]["videoId"].as_str().map(String::from),
        title: raw["videoDetails"]["title"]
            .as_str()
            .unwrap_or("")
            .to_string(),
        artist: raw["videoDetails"]["author"]
            .as_str()
            .unwrap_or("")
            .to_string(),
        duration_ms: length_secs.map(|s| s * 1000),
        visitor_data,
    };

    let status = raw["playabilityStatus"]["status"].as_str().unwrap_or("");
    let reason_str = raw["playabilityStatus"]["reason"]
        .as_str()
        .or_else(|| {
            raw["playabilityStatus"]["errorScreen"]["playerErrorMessageRenderer"]["reason"]
                ["simpleText"]
                .as_str()
        })
        .unwrap_or("")
        .to_string();
    let lower = reason_str.to_ascii_lowercase();

    if status != "OK" {
        if lower.contains("not a bot")
            || lower.contains("confirm you're not a bot")
            || lower.contains("confirm you\u{2019}re not a bot")
        {
            return PlayerOutcome::BotCheck {
                persona: persona.to_string(),
                reason: reason_str,
            };
        }
        if lower.contains("private video") {
            return PlayerOutcome::Terminal {
                reason: TerminalReason::Private,
                message: reason_str,
            };
        }
        if lower.contains("country") || lower.contains("not available in your") {
            return PlayerOutcome::Terminal {
                reason: TerminalReason::GeoBlock,
                message: reason_str,
            };
        }
        if lower.contains("confirm your age") || lower.contains("age-restricted") {
            return PlayerOutcome::Terminal {
                reason: TerminalReason::AgeGate,
                message: reason_str,
            };
        }
        if status == "LIVE_STREAM_OFFLINE" || lower.contains("live event") {
            return PlayerOutcome::Terminal {
                reason: TerminalReason::LiveUnsupported,
                message: reason_str,
            };
        }
        if lower.contains("drm") || lower.contains("widevine") {
            return PlayerOutcome::Terminal {
                reason: TerminalReason::Drm,
                message: reason_str,
            };
        }
        if status == "ERROR"
            || lower.contains("video unavailable")
            || lower.contains("this video is not available")
            || lower.contains("page needs to be reloaded")
        {
            return PlayerOutcome::Terminal {
                reason: TerminalReason::Unavailable,
                message: if reason_str.is_empty() {
                    format!("Playability {status}")
                } else {
                    reason_str
                },
            };
        }
        // Other non-OK (e.g., UNPLAYABLE on a specific mobile client): treat as
        // persona-level BotCheck/escalation rather than terminal unless explicit.
        return PlayerOutcome::BotCheck {
            persona: persona.to_string(),
            reason: if reason_str.is_empty() {
                format!("Playability {status}")
            } else {
                reason_str
            },
        };
    }

    if raw["videoDetails"]["isLive"].as_bool() == Some(true) {
        return PlayerOutcome::Terminal {
            reason: TerminalReason::LiveUnsupported,
            message: "Live streams are not supported".to_string(),
        };
    }

    let audio_formats = parse_formats(raw);
    if let Some(direct) = select_elite_audio(&audio_formats, true) {
        return PlayerOutcome::Direct(DirectPlayerData {
            meta,
            selected: direct,
            all_audio: audio_formats,
            persona: persona.to_string(),
        });
    }

    let abr_url = raw["streamingData"]["serverAbrStreamingUrl"]
        .as_str()
        .map(String::from);
    let ustreamer = raw["streamingData"]["videoPlaybackUstreamerConfig"]
        .as_str()
        .unwrap_or("")
        .to_string();

    if let Some(cipher_fmt) = select_elite_audio(&audio_formats, false) {
        if cipher_fmt.signature_cipher.is_some() {
            return PlayerOutcome::Cipher(CipherPlayerData {
                meta,
                selected: cipher_fmt,
                all_audio: audio_formats,
                server_abr_streaming_url: abr_url,
                video_playback_ustreamer_config: if ustreamer.is_empty() {
                    None
                } else {
                    Some(ustreamer)
                },
                persona: persona.to_string(),
            });
        }
    }

    if let Some(server_abr_streaming_url) = abr_url {
        if !ustreamer.is_empty() {
            return PlayerOutcome::SabrOnly(SabrPlayerData {
                meta,
                server_abr_streaming_url,
                video_playback_ustreamer_config: ustreamer,
                audio_formats,
                persona: persona.to_string(),
            });
        }
    }

    PlayerOutcome::BotCheck {
        persona: persona.to_string(),
        reason: "playability OK but no direct, cipher, or SABR audio formats".to_string(),
    }
}

/// Extract expiration timestamp in epoch milliseconds from a googlevideo URL's
/// `expire` query parameter, minus a 60s safety margin.
pub fn extract_expire_ms(raw_url: &str, now_ms: u64) -> u64 {
    const DEFAULT_TTL_MS: u64 = 5 * 3600 * 1000;
    const SAFETY_MARGIN_MS: u64 = 60_000;

    if let Ok(parsed) = url::Url::parse(raw_url) {
        for (k, v) in parsed.query_pairs() {
            if k == "expire" {
                if let Ok(secs) = v.parse::<u64>() {
                    let exp_ms = secs.saturating_mul(1000);
                    return exp_ms
                        .saturating_sub(SAFETY_MARGIN_MS)
                        .max(now_ms + SAFETY_MARGIN_MS);
                }
            }
        }
    }
    now_ms + DEFAULT_TTL_MS
}

#[cfg(test)]
mod tests {
    use super::*;
    use yt_identity::{default_fast_ladder, VisitorData};
    use yt_transport::TransportProfile;

    #[test]
    fn player_request_build_enforces_coherence() {
        let persona = default_fast_ladder().into_iter().next().unwrap();
        let sess = Session::new(
            persona,
            Some(VisitorData("Cgabc".into())),
            TransportProfile::undici_parity(),
        );
        let built = PlayerRequest::build(&sess, "dQw4w9WgXcQ", None).expect("coherent");
        assert_eq!(built.url, GAPI_ENDPOINT);
        let body: Value = serde_json::from_slice(&built.body_bytes).unwrap();
        assert_eq!(body["context"]["client"]["clientName"], "VISIONOS");
        assert_eq!(body["context"]["client"]["visitorData"], "Cgabc");
    }

    #[test]
    fn classify_sabr_only_is_not_a_failure() {
        let raw = json!({
            "playabilityStatus": { "status": "OK" },
            "videoDetails": { "videoId": "7nVctvQVz0U", "title": "T", "author": "A", "lengthSeconds": "200" },
            "streamingData": {
                "serverAbrStreamingUrl": "https://rr1---sn.googlevideo.com/videoplayback?...",
                "videoPlaybackUstreamerConfig": "CgIIAQ==",
                "adaptiveFormats": [
                    { "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 140000 }
                ]
            }
        });
        match classify_player_response(&raw, "ANDROID") {
            PlayerOutcome::SabrOnly(s) => {
                assert_eq!(s.persona, "ANDROID");
                assert_eq!(s.audio_formats.len(), 1);
            }
            other => panic!("expected SabrOnly, got {other:?}"),
        }
    }

    #[test]
    fn classify_bot_check_and_terminal() {
        let bot = json!({
            "playabilityStatus": { "status": "LOGIN_REQUIRED", "reason": "Sign in to confirm you're not a bot" }
        });
        assert!(matches!(
            classify_player_response(&bot, "VISIONOS"),
            PlayerOutcome::BotCheck { .. }
        ));

        let unavail = json!({
            "playabilityStatus": { "status": "ERROR", "reason": "The page needs to be reloaded." }
        });
        assert!(matches!(
            classify_player_response(&unavail, "VISIONOS"),
            PlayerOutcome::Terminal {
                reason: TerminalReason::Unavailable,
                ..
            }
        ));
    }

    #[test]
    fn extract_expire_ms_applies_safety_margin() {
        let now = 1_700_000_000_000u64;
        let url = "https://rr1.googlevideo.com/videoplayback?expire=1700010000&itag=251";
        let exp = extract_expire_ms(url, now);
        assert_eq!(exp, 1_700_010_000_000 - 60_000);
    }
}
