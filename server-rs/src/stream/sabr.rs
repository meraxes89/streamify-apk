//! Port of `server/src/slices/stream/sabr-engine.js` (the DASH MPD
//! generation half). The Node SABR byte-stream path (googlevideo's UMP
//! protocol) is not ported: the innertube-rs resolver always yields
//! progressive itag-251/140 URLs for music content, so the descriptor is
//! never `isSabr`. See ADR-016 ("Known gaps").

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;

/// Audio format entry used when generating the DASH manifest.
#[derive(Debug, Clone)]
pub struct AudioFormat {
    pub itag: u32,
    pub mime_type: String,
    pub bitrate: u64,
    pub audio_sample_rate: Option<String>,
}

impl AudioFormat {
    pub fn from_descriptor(desc: &super::StreamDescriptor) -> Vec<Self> {
        vec![Self {
            itag: if desc.itag == 0 { 251 } else { desc.itag },
            mime_type: desc.mime_type.clone(),
            bitrate: desc.bitrate_bps.unwrap_or(160_000),
            audio_sample_rate: None,
        }]
    }
}

/// L4 SABR/DASH manifest engine (port of `SabrEngine`).
pub struct SabrEngine {
    metrics: Mutex<SabrMetrics>,
}

#[derive(Default)]
struct SabrMetrics {
    total_sabr_streams: AtomicU64,
    total_segments_remuxed: AtomicU64,
}

impl Default for SabrEngine {
    fn default() -> Self {
        Self::new()
    }
}

impl SabrEngine {
    pub fn new() -> Self {
        Self {
            metrics: Mutex::new(SabrMetrics::default()),
        }
    }

    /// Generate a dynamic DASH MPD XML manifest for media3 / Shaka
    /// players (port of `generateDashMpd`).
    pub fn generate_dash_mpd(
        &self,
        video_id: &str,
        duration_sec: f64,
        formats: &[AudioFormat],
        base_url: &str,
    ) -> String {
        let audio_formats: Vec<&AudioFormat> =
            formats.iter().filter(|f| f.mime_type.starts_with("audio/")).collect();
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
            let sample_rate = f.audio_sample_rate.clone().unwrap_or_else(|| "48000".to_string());

            representations_xml.push_str(&format!(
                "
      <Representation id=\"{}\" mimeType=\"{}\" codecs=\"{}\" bandwidth=\"{}\" audioSamplingRate=\"{}\">
        <AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"2\"/>
        <BaseURL>{}/api/stream/{}?itag={}</BaseURL>
      </Representation>",
                f.itag, mime, codecs, bitrate, sample_rate, base_url, video_id, f.itag
            ));
        }

        format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>
<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\"
     profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\"
     type=\"static\"
     mediaPresentationDuration=\"{}\"
     minBufferTime=\"PT1.5S\">
  <Period id=\"0\" start=\"PT0S\">
    <AdaptationSet id=\"0\" contentType=\"audio\" subsegmentAlignment=\"true\">{}
    </AdaptationSet>
  </Period>
</MPD>",
            duration_iso, representations_xml
        )
        .trim()
        .to_string()
    }

    pub fn record_stream_started(&self) {
        self.metrics
            .lock()
            .unwrap()
            .total_sabr_streams
            .fetch_add(1, Ordering::Relaxed);
    }

    pub fn record_segment(&self) {
        self.metrics
            .lock()
            .unwrap()
            .total_segments_remuxed
            .fetch_add(1, Ordering::Relaxed);
    }

    /// Port of `getStatus()`.
    pub fn get_status(&self) -> serde_json::Value {
        let m = self.metrics.lock().unwrap();
        serde_json::json!({
            "activeStreams": 0,
            "totalSabrStreams": m.total_sabr_streams.load(Ordering::Relaxed),
            "totalSegmentsRemuxed": m.total_segments_remuxed.load(Ordering::Relaxed),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generates_mpd_with_opus_representation() {
        let engine = SabrEngine::new();
        let formats = vec![AudioFormat {
            itag: 251,
            mime_type: "audio/webm; codecs=\"opus\"".into(),
            bitrate: 160_000,
            audio_sample_rate: Some("48000".into()),
        }];
        let mpd = engine.generate_dash_mpd("H3Kzh6RrnMc", 180.4, &formats, "http://x:3000");
        assert!(mpd.starts_with("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
        assert!(mpd.contains("mediaPresentationDuration=\"PT180S\""));
        assert!(mpd.contains("<Representation id=\"251\""));
        assert!(mpd.contains("codecs=\"opus\""));
        assert!(mpd.contains("mimeType=\"audio/webm\""));
        assert!(mpd.contains("audioSamplingRate=\"48000\""));
        assert!(mpd.contains("<BaseURL>http://x:3000/api/stream/H3Kzh6RrnMc?itag=251</BaseURL>"));
        assert!(mpd.contains("<AdaptationSet id=\"0\" contentType=\"audio\" subsegmentAlignment=\"true\">"));
    }

    #[test]
    fn aac_falls_back_to_mp4_codecs() {
        let engine = SabrEngine::new();
        let formats = vec![AudioFormat {
            itag: 140,
            mime_type: "audio/mp4; codecs=\"mp4a.40.2\"".into(),
            bitrate: 0,
            audio_sample_rate: None,
        }];
        let mpd = engine.generate_dash_mpd("vid", 60.0, &formats, "");
        assert!(mpd.contains("codecs=\"mp4a.40.2\""));
        assert!(mpd.contains("mimeType=\"audio/mp4\""));
        assert!(mpd.contains("bandwidth=\"128000\""));
    }

    #[test]
    fn status_shape() {
        let engine = SabrEngine::new();
        engine.record_stream_started();
        engine.record_segment();
        let s = engine.get_status();
        assert_eq!(s["totalSabrStreams"], serde_json::json!(1));
        assert_eq!(s["totalSegmentsRemuxed"], serde_json::json!(1));
        assert_eq!(s["activeStreams"], serde_json::json!(0));
    }
}
