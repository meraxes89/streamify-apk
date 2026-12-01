//! SabrEngine: DASH MPD manifest generation + telemetry. 1:1 port of the
//! manifest + status surface of `server/src/slices/stream/sabr-engine.js`.
//!
//! The Node engine's byte-streaming half (googlevideo `SabrStream`, the
//! UMP/SABR binary protocol) is **not** ported in this PR: the Rust
//! resolver's fast + innertube planes resolve progressive audio URLs for
//! every observable path of the API contract, and descriptors with
//! `is_sabr` (no progressive formats anywhere) are served a 502 with a
//! clear message instead of a raw UMP byte stream. See ADR-016
//! (Consequences) for the follow-up plan.

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use crate::stream::resolver::Descriptor;

pub struct SabrEngine {
    total_sabr_streams: AtomicU64,
    total_segments_remuxed: AtomicU64,
}

impl SabrEngine {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            total_sabr_streams: AtomicU64::new(0),
            total_segments_remuxed: AtomicU64::new(0),
        })
    }

    /// Record a SABR stream attempt (health telemetry parity).
    pub fn record_stream(&self) {
        self.total_sabr_streams.fetch_add(1, Ordering::SeqCst);
    }

    pub fn record_segment(&self, n: u64) {
        self.total_segments_remuxed.fetch_add(n, Ordering::SeqCst);
    }

    /// Determine whether a player response requires SABR streaming
    /// (kept for descriptor-level parity checks).
    pub fn is_sabr_required(desc: &Descriptor) -> bool {
        desc.is_sabr
    }

    /// Generate the dynamic DASH MPD XML manifest for Media3 / Shaka /
    /// CMP players — byte-for-byte the Node template.
    pub fn generate_dash_mpd(
        &self,
        video_id: &str,
        duration_sec: f64,
        formats: &[crate::stream::resolver::FormatInfo],
        base_url: &str,
    ) -> String {
        let audio_formats: Vec<&crate::stream::resolver::FormatInfo> = formats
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

            representations_xml.push_str(&format!(
                "\n      <Representation id=\"{}\" mimeType=\"{}\" codecs=\"{}\" bandwidth=\"{}\" audioSamplingRate=\"{}\">\n        <AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"2\"/>\n        <BaseURL>{}/api/stream/{}?itag={}</BaseURL>\n      </Representation>",
                f.itag, mime, codecs, bitrate, sample_rate, base_url, video_id, f.itag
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
            "activeStreams": 0,
            "totalSabrStreams": self.total_sabr_streams.load(Ordering::SeqCst),
            "totalSegmentsRemuxed": self.total_segments_remuxed.load(Ordering::SeqCst),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::stream::resolver::FormatInfo;

    #[test]
    fn generates_mpd_with_opus_representation() {
        let engine = SabrEngine::new();
        let formats = vec![FormatInfo {
            itag: 251,
            mime_type: "audio/webm; codecs=\"opus\"".into(),
            bitrate: 142_000,
            audio_sample_rate: Some("48000".into()),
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
    fn aac_fallback_shape() {
        let engine = SabrEngine::new();
        let formats = vec![FormatInfo {
            itag: 140,
            mime_type: "audio/mp4; codecs=\"mp4a.40.2\"".into(),
            bitrate: 0,
            audio_sample_rate: None,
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
