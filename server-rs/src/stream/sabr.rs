//! SabrEngine: YouTube Universal Media Pipe (UMP) / SABR streaming engine +
//! dynamic DASH MPD manifest generation. 1:1 port of
//! `server/src/slices/stream/sabr-engine.js`.

use std::collections::{HashMap, HashSet};
use std::pin::Pin;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use bytes::Bytes;
use futures::stream::Stream;
use futures::StreamExt;

use yt_transport::is_allowed_media_url;

use crate::stream::resolver::{Descriptor, FormatInfo};
use crate::stream::sabr_ump::{
    decode_sabr_context_update, decode_sabr_error, decode_sabr_redirect,
    decode_sabr_sending_policy, ump_part, DecodedFormatInit, DecodedMediaHeader,
    DecodedNextRequestPolicy, SabrBufferedRange, UmpFrameParser,
};

pub type SabrByteStream = Pin<Box<dyn Stream<Item = Result<Bytes, std::io::Error>> + Send>>;

pub struct SabrStreamOptions {
    pub video_id: String,
    pub server_abr_streaming_url: String,
    pub video_playback_ustreamer_config: String,
    pub formats: Vec<FormatInfo>,
    pub po_token: Option<String>,
    pub client_name: i32,
    pub client_version: String,
}

pub struct SabrStreamHandle {
    pub stream: SabrByteStream,
    pub itag: u32,
    pub mime_type: String,
}

struct ActiveStreamGuard(Arc<AtomicU64>);

impl Drop for ActiveStreamGuard {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

pub struct SabrEngine {
    active_streams: Arc<AtomicU64>,
    total_sabr_streams: AtomicU64,
    total_segments_remuxed: Arc<AtomicU64>,
}

/// Escape the five predefined XML entities so interpolated values cannot
/// inject markup.
fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

impl SabrEngine {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            active_streams: Arc::new(AtomicU64::new(0)),
            total_sabr_streams: AtomicU64::new(0),
            total_segments_remuxed: Arc::new(AtomicU64::new(0)),
        })
    }

    /// Record a SABR stream attempt (health telemetry parity).
    pub fn record_stream(&self) {
        self.total_sabr_streams.fetch_add(1, Ordering::SeqCst);
    }

    pub fn record_segment(&self, n: u64) {
        self.total_segments_remuxed.fetch_add(n, Ordering::SeqCst);
    }

    /// Determine whether a player response requires SABR streaming.
    pub fn is_sabr_required(desc: &Descriptor) -> bool {
        desc.is_sabr
    }

    /// Create a continuous async byte stream from a SABR UMP upstream session.
    pub fn create_stream(&self, opts: SabrStreamOptions) -> SabrStreamHandle {
        // Select best audio format: Opus (251) preferred over AAC (140).
        let selected = opts
            .formats
            .iter()
            .find(|f| f.itag == 251)
            .or_else(|| opts.formats.iter().find(|f| f.itag == 140))
            .or_else(|| {
                opts.formats
                    .iter()
                    .find(|f| f.mime_type.starts_with("audio/"))
            })
            .or_else(|| opts.formats.first())
            .cloned()
            .unwrap_or_else(|| FormatInfo {
                itag: 251,
                mime_type: "audio/webm; codecs=\"opus\"".to_string(),
                bitrate: 160_000,
                audio_sample_rate: Some("48000".to_string()),
                last_modified: None,
            });

        let itag: u32 = if selected.itag == 0 {
            251
        } else {
            selected.itag as u32
        };
        let is_opus = selected.mime_type.contains("opus") || itag == 251;
        let mime_type = if is_opus {
            "audio/webm; codecs=\"opus\"".to_string()
        } else {
            "audio/mp4; codecs=\"mp4a.40.2\"".to_string()
        };

        self.total_sabr_streams.fetch_add(1, Ordering::SeqCst);
        self.active_streams.fetch_add(1, Ordering::SeqCst);

        let active_guard = ActiveStreamGuard(self.active_streams.clone());
        let segments_counter = self.total_segments_remuxed.clone();

        let stream = Box::pin(async_stream::try_stream! {
            let _guard = active_guard;
            let client = crate::platform::upstream_client();
            let mut streaming_url = url::Url::parse(&opts.server_abr_streaming_url)
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidInput, e.to_string()))?;

            let trimmed_cfg = opts.video_playback_ustreamer_config.trim();
            let ustreamer_cfg = {
                let decoded = yt_sabr::decode_ustreamer_config(trimmed_cfg);
                if decoded.is_empty() { None } else { Some(decoded) }
            };
            let po_token_bytes = opts.po_token.as_deref().map(|s| s.as_bytes().to_vec());

            let format_id = yt_sabr::proto::FormatId {
                itag: Some(itag as i32),
                last_modified: selected.last_modified,
                xtags: None,
            };

            let mut playback_cookie: Option<Vec<u8>> = None;
            let mut sabr_contexts: HashMap<i32, Vec<u8>> = HashMap::new();
            let mut active_context_types: HashSet<i32> = HashSet::new();
            let mut initialized = false;
            let mut end_segment_num: Option<i64> = None;
            let mut buffered_range: Option<SabrBufferedRange> = None;
            let mut player_time_ms: i64 = 0;
            let mut request_num: u64 = 0;
            let mut retries: u32 = 0;

            loop {
                streaming_url
                    .query_pairs_mut()
                    .clear()
                    .extend_pairs(
                        url::Url::parse(&opts.server_abr_streaming_url)
                            .ok()
                            .map(|u| {
                                u.query_pairs()
                                    .filter(|(k, _)| k != "rn")
                                    .map(|(k, v)| (k.into_owned(), v.into_owned()))
                                    .collect::<Vec<_>>()
                            })
                            .unwrap_or_default(),
                    )
                    .append_pair("rn", &request_num.to_string());
                request_num += 1;

                let mut active_entries = Vec::new();
                let mut unsent_types = Vec::new();
                for (&ctx_type, val) in &sabr_contexts {
                    if active_context_types.contains(&ctx_type) {
                        active_entries.push(yt_sabr::proto::SabrContextEntry {
                            r#type: Some(ctx_type),
                            value: Some(val.clone()),
                        });
                    } else {
                        unsent_types.push(ctx_type);
                    }
                }

                let init_formats = if initialized {
                    Vec::new()
                } else {
                    vec![format_id.clone()]
                };
                let selected_audio = vec![format_id.clone()];
                let buffered_ranges: Vec<yt_sabr::proto::BufferedRange> = buffered_range
                    .as_ref()
                    .map(|br| {
                        vec![yt_sabr::proto::BufferedRange {
                            format_id: Some(yt_sabr::proto::FormatId {
                                itag: Some(br.format_id.itag),
                                last_modified: Some(br.format_id.last_modified),
                                xtags: br.format_id.xtags.clone(),
                            }),
                            start_time_ms: Some(br.start_time_ms),
                            duration_ms: Some(br.duration_ms),
                            start_segment_index: Some(br.start_segment_index),
                            end_segment_index: Some(br.end_segment_index),
                            time_range: None,
                        }]
                    })
                    .unwrap_or_default();

                let body = yt_sabr::encode_abr_request(&yt_sabr::proto::VideoPlaybackAbrRequest {
                    client_abr_state: Some(yt_sabr::proto::ClientAbrState {
                        bandwidth_estimate: Some(5_000_000),
                        player_time_ms: Some(player_time_ms),
                        playback_rate: Some(1.0),
                        enabled_track_types_bitfield: Some(1),
                        ..Default::default()
                    }),
                    initialization_format_ids: init_formats,
                    buffered_ranges,
                    video_playback_ustreamer_config: ustreamer_cfg.clone(),
                    selected_audio_format_ids: selected_audio,
                    streamer_context: Some(yt_sabr::proto::StreamerContext {
                        client_info: Some(yt_sabr::proto::ClientInfo {
                            client_name: Some(opts.client_name),
                            client_version: Some(opts.client_version.clone()),
                            ..Default::default()
                        }),
                        po_token: po_token_bytes.clone(),
                        playback_cookie: playback_cookie.clone(),
                        sabr_contexts: active_entries,
                        unsent_sabr_contexts: unsent_types,
                        ..Default::default()
                    }),
                    ..Default::default()
                });

                let resp = client
                    .post(streaming_url.clone())
                    .header("content-type", "application/x-protobuf")
                    .header("accept-encoding", "identity")
                    .header("accept", "application/vnd.yt-ump")
                    .body(body)
                    .send()
                    .await
                    .map_err(|e| std::io::Error::other(format!("SABR request failed: {e}")))?;

                if !resp.status().is_success() {
                    let st = resp.status();
                    eprintln!("[sabr] upstream HTTP {} for {}", st, opts.video_id);
                    if retries < 2 && (st.as_u16() == 403 || st.as_u16() >= 500) {
                        retries += 1;
                        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
                        continue;
                    }
                    Err(std::io::Error::other(format!(
                        "SABR upstream returned HTTP {st}"
                    )))?;
                }

                let mut parser = UmpFrameParser::default();
                let mut headers_by_id: HashMap<u32, DecodedMediaHeader> = HashMap::new();
                let mut chunks_by_id: HashMap<u32, Vec<u8>> = HashMap::new();
                let mut emitted_segments_this_turn = 0u64;
                let mut backoff_ms: i32 = 0;
                let mut redirected = false;
                let mut should_stop = false;

                let mut byte_stream = resp.bytes_stream();
                while let Some(chunk_res) = byte_stream.next().await {
                    let chunk = chunk_res
                        .map_err(|e| std::io::Error::other(format!("SABR read error: {e}")))?;
                    parser.push(&chunk);

                    while let Some((part_type, payload)) = parser.next_part() {
                        match part_type {
                            ump_part::FORMAT_INITIALIZATION_METADATA => {
                                let meta = DecodedFormatInit::decode(&payload);
                                if meta.end_segment_num.is_some() {
                                    end_segment_num = meta.end_segment_num;
                                }
                                initialized = true;
                            }
                            ump_part::MEDIA_HEADER => {
                                let hdr = DecodedMediaHeader::decode(&payload);
                                if hdr.video_id.is_empty() || hdr.video_id == opts.video_id {
                                    let hid = hdr.header_id;
                                    headers_by_id.insert(hid, hdr);
                                    chunks_by_id.entry(hid).or_default();
                                }
                            }
                            ump_part::MEDIA => {
                                if let Some((&hid, rest)) = payload.split_first() {
                                    if let Some(buf) = chunks_by_id.get_mut(&u32::from(hid)) {
                                        buf.extend_from_slice(rest);
                                    }
                                }
                            }
                            ump_part::MEDIA_END => {
                                if let Some(&hid) = payload.first() {
                                    let hid_u32 = u32::from(hid);
                                    if let (Some(hdr), Some(seg_bytes)) = (
                                        headers_by_id.remove(&hid_u32),
                                        chunks_by_id.remove(&hid_u32),
                                    ) {
                                        if !seg_bytes.is_empty() {
                                            emitted_segments_this_turn += 1;
                                            segments_counter.fetch_add(1, Ordering::SeqCst);
                                            if !hdr.is_init_seg {
                                                player_time_ms = hdr.start_ms + hdr.duration_ms;
                                                let br = buffered_range.get_or_insert_with(|| {
                                                    SabrBufferedRange {
                                                        format_id: hdr
                                                            .format_id
                                                            .clone()
                                                            .unwrap_or_else(|| {
                                                                crate::stream::sabr_ump::SabrFormatId {
                                                                    itag: format_id.itag.unwrap_or(itag as i32),
                                                                    last_modified: format_id.last_modified.unwrap_or(0),
                                                                    xtags: None,
                                                                }
                                                            }),
                                                        start_time_ms: hdr.start_ms,
                                                        duration_ms: 0,
                                                        start_segment_index: hdr.segment_num,
                                                        end_segment_index: hdr.segment_num,
                                                        timescale: 1000,
                                                        start_ticks: hdr.start_ms,
                                                        duration_ticks: 0,
                                                    }
                                                });
                                                br.end_segment_index = hdr.segment_num;
                                                br.duration_ms =
                                                    (hdr.start_ms + hdr.duration_ms) - br.start_time_ms;
                                                br.duration_ticks = br.duration_ms;
                                                if let Some(end_seg) = end_segment_num {
                                                    if i64::from(hdr.segment_num) >= end_seg {
                                                        should_stop = true;
                                                    }
                                                }
                                            }
                                            yield Bytes::from(seg_bytes);
                                        }
                                    }
                                }
                            }
                            ump_part::NEXT_REQUEST_POLICY => {
                                let policy = DecodedNextRequestPolicy::decode(&payload);
                                if policy.playback_cookie.is_some() {
                                    playback_cookie = policy.playback_cookie;
                                }
                                backoff_ms = policy.backoff_time_ms;
                            }
                            ump_part::SABR_REDIRECT => {
                                // A redirect carries po_token and the playback
                                // cookie in the next POST body. Only a CDN
                                // host may receive them, and redirects must
                                // consume the retry budget so a stream of
                                // redirects cannot keep the loop alive.
                                if let Some(new_url) = decode_sabr_redirect(&payload) {
                                    if is_allowed_media_url(&new_url) {
                                        if let Ok(parsed) = url::Url::parse(&new_url) {
                                            streaming_url = parsed;
                                            redirected = true;
                                            if retries >= 2 {
                                                should_stop = true;
                                            } else {
                                                retries += 1;
                                            }
                                        }
                                    } else {
                                        eprintln!("[sabr] redirect to a disallowed host ignored");
                                    }
                                }
                            }
                            ump_part::SABR_CONTEXT_UPDATE => {
                                if let Some((ctx_type, val, send_default)) =
                                    decode_sabr_context_update(&payload)
                                {
                                    sabr_contexts.insert(ctx_type, val);
                                    if send_default {
                                        active_context_types.insert(ctx_type);
                                    }
                                }
                            }
                            ump_part::SABR_CONTEXT_SENDING_POLICY => {
                                let (start, stop, discard) = decode_sabr_sending_policy(&payload);
                                for t in start {
                                    active_context_types.insert(t);
                                }
                                for t in stop {
                                    active_context_types.remove(&t);
                                }
                                for t in discard {
                                    active_context_types.remove(&t);
                                    sabr_contexts.remove(&t);
                                }
                            }
                            ump_part::SABR_ERROR => {
                                let (err_type, code) = decode_sabr_error(&payload);
                                eprintln!(
                                    "[sabr] SABR_ERROR ({}, code={}) for {}",
                                    err_type, code, opts.video_id
                                );
                                Err(std::io::Error::other(format!(
                                    "SABR error ({err_type}, code={code})"
                                )))?;
                            }
                            ump_part::RELOAD_PLAYER_RESPONSE => {
                                eprintln!("[sabr] RELOAD_PLAYER_RESPONSE for {}", opts.video_id);
                                should_stop = true;
                            }
                            _ => {}
                        }
                    }
                    if parser.is_failed() {
                        return Err(std::io::Error::other(
                            "UMP part exceeded the size limit",
                        ))?;
                    }
                }

                if should_stop {
                    break;
                }
                if !redirected && emitted_segments_this_turn == 0 {
                    if retries < 2 && backoff_ms > 0 {
                        retries += 1;
                        tokio::time::sleep(std::time::Duration::from_millis(
                            (backoff_ms as u64).min(2000),
                        ))
                        .await;
                        continue;
                    }
                    break;
                }
                if backoff_ms > 0 {
                    tokio::time::sleep(std::time::Duration::from_millis(
                        (backoff_ms as u64).min(1500),
                    ))
                    .await;
                }
            }
        });

        SabrStreamHandle {
            stream,
            itag,
            mime_type,
        }
    }

    /// Generate the dynamic DASH MPD XML manifest for Media3 / Shaka /
    /// CMP players — byte-for-byte the Node template.
    pub fn generate_dash_mpd(
        &self,
        video_id: &str,
        duration_sec: f64,
        formats: &[FormatInfo],
        base_url: &str,
    ) -> String {
        let audio_formats: Vec<&FormatInfo> = formats
            .iter()
            .filter(|f| f.mime_type.starts_with("audio/"))
            .collect();
        let duration_iso = format!("PT{}S", duration_sec.floor() as u64);

        let mut representations_xml = String::new();
        for f in audio_formats {
            let is_opus = f.mime_type.contains("opus");
            let codecs = if is_opus { "opus" } else { "mp4a.40.2" };
            let mime = if is_opus { "audio/webm" } else { "audio/mp4" };
            let bitrate = if f.bitrate > 0 {
                f.bitrate
            } else if is_opus {
                160_000
            } else {
                128_000
            };
            let sample_rate = f
                .audio_sample_rate
                .clone()
                .unwrap_or_else(|| "48000".to_string());

            // Escape user/upstream-controlled values so they cannot inject XML.
            let safe_base = xml_escape(base_url);
            let safe_vid = xml_escape(video_id);
            let safe_sample_rate = xml_escape(&sample_rate);
            representations_xml.push_str(&format!(
                "\n      <Representation id=\"{}\" mimeType=\"{}\" codecs=\"{}\" bandwidth=\"{}\" audioSamplingRate=\"{}\">\n        <AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"2\"/>\n        <BaseURL>{}/api/stream/{}?itag={}</BaseURL>\n      </Representation>",
                f.itag, mime, codecs, bitrate, safe_sample_rate, safe_base, safe_vid, f.itag
            ));
        }

        format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\"\n     profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\"\n     type=\"static\"\n     mediaPresentationDuration=\"{}\"\n     minBufferTime=\"PT1.5S\">\n  <Period id=\"0\" start=\"PT0S\">\n    <AdaptationSet id=\"0\" contentType=\"audio\" subsegmentAlignment=\"true\">{}\n    </AdaptationSet>\n  </Period>\n</MPD>",
            duration_iso, representations_xml
        )
        .trim()
        .to_string()
    }

    pub fn get_status(&self) -> serde_json::Value {
        serde_json::json!({
            "activeStreams": self.active_streams.load(Ordering::SeqCst),
            "totalSabrStreams": self.total_sabr_streams.load(Ordering::SeqCst),
            "totalSegmentsRemuxed": self.total_segments_remuxed.load(Ordering::SeqCst),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generates_mpd_with_opus_representation() {
        let engine = SabrEngine::new();
        let formats = vec![FormatInfo {
            itag: 251,
            mime_type: "audio/webm; codecs=\"opus\"".into(),
            bitrate: 142_000,
            audio_sample_rate: Some("48000".into()),
            last_modified: None,
        }];
        let mpd = engine.generate_dash_mpd("H3Kzh6RrnMc", 212.4, &formats, "http://localhost:3000");
        assert!(mpd.starts_with("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
        assert!(mpd.contains("mediaPresentationDuration=\"PT212S\""));
        assert!(mpd.contains("<Representation id=\"251\" mimeType=\"audio/webm\" codecs=\"opus\""));
        assert!(mpd.contains("bandwidth=\"142000\""));
        assert!(mpd.contains("audioSamplingRate=\"48000\""));
        assert!(mpd.contains("http://localhost:3000/api/stream/H3Kzh6RrnMc?itag=251"));
        assert!(mpd.ends_with("</MPD>"));
    }

    #[test]
    fn mpd_escapes_interpolated_values() {
        let engine = SabrEngine::new();
        let formats = vec![FormatInfo {
            itag: 251,
            mime_type: "audio/webm".into(),
            bitrate: 1,
            audio_sample_rate: None,
            last_modified: None,
        }];
        let mpd = engine.generate_dash_mpd("a\"><x>", 1.0, &formats, "http://x/?a=\"&b=<");
        assert!(!mpd.contains("<x>"), "injected tag leaked: {mpd}");
        assert!(mpd.contains("&quot;"), "quote not escaped");
    }

    #[test]
    fn aac_fallback_shape() {
        let engine = SabrEngine::new();
        let formats = vec![FormatInfo {
            itag: 140,
            mime_type: "audio/mp4; codecs=\"mp4a.40.2\"".into(),
            bitrate: 0,
            audio_sample_rate: None,
            last_modified: None,
        }];
        let mpd = engine.generate_dash_mpd("vid", 180.0, &formats, "");
        assert!(mpd.contains("mimeType=\"audio/mp4\" codecs=\"mp4a.40.2\""));
        assert!(mpd.contains("bandwidth=\"128000\""));
        assert!(mpd.contains("audioSamplingRate=\"48000\""));
    }

    #[test]
    fn status_shape() {
        let engine = SabrEngine::new();
        engine.record_stream();
        let s = engine.get_status();
        assert_eq!(s["totalSabrStreams"], serde_json::json!(1));
        assert_eq!(s["totalSegmentsRemuxed"], serde_json::json!(0));
    }
}
