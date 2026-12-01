//! Port of `server/src/slices/stream/resolver.js` — the multi-plane
//! YouTube audio resolver.
//!
//! Node resolves through a ladder of raw InnerTube client personas
//! (ANDROID/IOS/VISIONOS/ANDROID_VR → WEB_REMIX). This port uses the
//! mandated **innertube-rs 0.12.0** client instead, keeping the same
//! elite-audio policy and the same two-plane escalation:
//!
//! * **Fast plane (YTMUSIC)**: `get_music_streaming_data` with
//!   `container: "webm"` → Opus itag 251 (48 kHz, ~140-160 kbps).
//! * **Fallback plane (WEB player)**: `get_video_info` for
//!   playability/metadata + itag 140 (AAC 128 kbps) via
//!   `get_streaming_data`.
//!
//! Descriptor caching (in-memory LRU + SQLite) carries over verbatim,
//! including the `expire` URL-param parsing and the 60 s floor TTL.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};

use innertube_rs::{
    FormatFilter, FormatType, GetVideoInfoOptions, Innertube, PlayerResponse, QualityPreference,
    SessionOptions, StreamingFormat,
};
use tokio::sync::Mutex;

use super::health::ClientHealthManager;
use super::store::StreamStore;
use super::StreamDescriptor;
use crate::lru::{LruCache, SingleFlight};

/// Shared, lazily-created innertube clients keyed by `gl` region.
/// The default client is created at boot and inserted here.
pub struct InnertubeProvider {
    clients: Mutex<HashMap<String, Arc<Innertube>>>,
}

impl InnertubeProvider {
    pub fn new() -> Self {
        Self {
            clients: Mutex::new(HashMap::new()),
        }
    }

    pub async fn insert(&self, gl: &str, client: Arc<Innertube>) {
        self.clients.lock().await.insert(gl.to_string(), client);
    }

    /// Get (or create) the innertube client for a region.
    pub async fn get(&self, gl: &str) -> Result<Arc<Innertube>, String> {
        let mut clients = self.clients.lock().await;
        if let Some(existing) = clients.get(gl) {
            return Ok(existing.clone());
        }
        let client = Innertube::with_options(SessionOptions {
            lang: Some("en".to_string()),
            location: Some(gl.to_string()),
            ..Default::default()
        })
        .await
        .map_err(|e| format!("innertube session bootstrap failed: {e}"))?;
        let client = Arc::new(client);
        clients.insert(gl.to_string(), client.clone());
        Ok(client)
    }
}

impl Default for InnertubeProvider {
    fn default() -> Self {
        Self::new()
    }
}

/// The stream resolver (port of `StreamResolver`).
pub struct StreamResolver {
    provider: Arc<InnertubeProvider>,
    cache: Arc<LruCache<StreamDescriptor>>,
    store: Arc<StreamStore>,
    single_flight: SingleFlight<Result<StreamDescriptor, String>>,
    health: Arc<ClientHealthManager>,
}

impl StreamResolver {
    pub fn new(
        provider: Arc<InnertubeProvider>,
        store: Arc<StreamStore>,
        health: Arc<ClientHealthManager>,
    ) -> Self {
        Self {
            provider,
            cache: Arc::new(LruCache::new(500, Duration::from_secs(300))),
            store,
            single_flight: SingleFlight::new(),
            health,
        }
    }

    pub fn cache_size(&self) -> usize {
        self.cache.size()
    }

    pub fn health_manager(&self) -> &Arc<ClientHealthManager> {
        &self.health
    }

    /// Evict a cached URL (used by the throttle watchdog to force ladder
    /// escalation).
    pub fn evict(&self, video_id: &str) {
        if video_id.is_empty() {
            return;
        }
        self.cache.delete(video_id);
        self.store.delete_resolved_url(video_id);
    }

    /// Resolve the audio descriptor for a video. Caches in the LRU and
    /// SQLite store; coalesces concurrent requests per videoId.
    pub async fn resolve(&self, video_id: &str) -> Result<StreamDescriptor, String> {
        if video_id.is_empty() {
            return Err("videoId required".to_string());
        }

        // Phase 2 Check 1: in-memory LRU cache.
        if let Some(cached) = self.cache.get(video_id) {
            return Ok(cached);
        }

        // Phase 2 Check 2: SQLite store across seeks / restarts.
        if let Some(cached) = self.store.get_resolved_url(video_id, 60_000) {
            let remaining_ttl = (cached.expires_at - crate::util::epoch_ms()).max(60_000);
            self.cache.set(
                video_id,
                cached.clone(),
                Duration::from_millis(remaining_ttl as u64),
            );
            return Ok(cached);
        }

        // Coalesce concurrent requests per videoId.
        let provider = self.provider.clone();
        let store = self.store.clone();
        let health = self.health.clone();
        let cache = self.cache.clone();
        let vid = video_id.to_string();
        self.single_flight
            .call(video_id, async move {
                // Re-check the caches inside the single-flight barrier.
                if let Some(hit) = cache.get(&vid) {
                    return Ok(hit);
                }
                if let Some(hit) = store.get_resolved_url(&vid, 60_000) {
                    return Ok(hit);
                }
                resolve_cold(provider, store, health, cache, &vid).await
            })
            .await
    }
}

/// The persona escalation ladder (port of the Node `DEFAULT_CLIENTS`
/// ordering: mobile personas are tokenless and resist datacenter
/// bot-checks far better than WEB).
const PERSONA_LADDER: [&str; 5] = ["ANDROID", "IOS", "VISIONOS", "ANDROID_VR", "WEB"];

/// Cold resolution: YTMUSIC Opus fast plane → persona ladder fallback.
///
/// * Plane 1 (mandated): YTMUSIC `get_music_streaming_data` with
///   `container: "webm"` → Opus itag 251.
/// * Plane 2: the Node ladder personas ANDROID → IOS → VISIONOS →
///   ANDROID_VR → WEB via per-client player fetches (`get_basic_info`
///   with a client override), selecting itag 251 → 140 → any audio and
///   deciphering the progressive URL with the QuickJS engine.
async fn resolve_cold(
    provider: Arc<InnertubeProvider>,
    store: Arc<StreamStore>,
    health: Arc<ClientHealthManager>,
    cache: Arc<LruCache<StreamDescriptor>>,
    video_id: &str,
) -> Result<StreamDescriptor, String> {
    let innertube = provider.get("IN").await?;
    let t0 = Instant::now();

    // Fire the elite music query and the metadata player query together.
    let webm_filter = FormatFilter {
        format_type: FormatType::AudioOnly,
        quality: QualityPreference::Highest,
        container: Some("webm".to_string()),
    };
    let (music_fmt_res, info_res) = tokio::join!(
        innertube.get_music_streaming_data(video_id, &webm_filter),
        innertube.get_video_info(video_id)
    );

    // Plane 1: Fast plane (YTMUSIC, Opus 251).
    if let Ok(fmt) = music_fmt_res {
        let timing_ms = t0.elapsed().as_millis() as u64;
        let meta = info_res.ok();
        let desc = build_descriptor(&fmt, meta.as_ref(), "YTMUSIC", "fast", timing_ms, video_id);
        health.record_success("YTMUSIC", timing_ms as f64);
        store.set_resolved_url(&desc);
        remember(&cache, &desc);
        return Ok(desc);
    }
    health.record_error("YTMUSIC", 500);

    // Plane 2: persona ladder (mobile personas first — they resist the
    // datacenter "Sign in to confirm you're not a bot" wall that WEB
    // clients hit).
    let mut last_reason = String::new();
    for persona in PERSONA_LADDER {
        let options = GetVideoInfoOptions {
            client: Some(persona.to_string()),
            ..Default::default()
        };
        let info = match innertube.get_basic_info(video_id, Some(&options)).await {
            Ok(info) => info,
            Err(err) => {
                health.record_error(persona, 500);
                last_reason = format!("{persona}: {err}");
                continue;
            }
        };
        let response = &info.player_response;
        if response.playability_status.status != "OK" {
            let reason = response
                .playability_status
                .reason
                .clone()
                .unwrap_or_else(|| format!("Playability {}", response.playability_status.status));
            health.record_error(persona, 403);
            last_reason = format!("{persona}: {reason}");
            continue;
        }

        // Select elite audio: itag 251 (Opus) → itag 140 (AAC) → any audio.
        let audio_filter = FormatFilter {
            format_type: FormatType::AudioOnly,
            quality: QualityPreference::Highest,
            container: None,
        };
        let selected = innertube_rs::endpoints::player::select_format(response, &audio_filter)
            .ok()
            .map(|f| f.clone());

        let Some(mut format) = selected else {
            health.record_error(persona, 500);
            last_reason = format!("{persona}: no audio formats");
            continue;
        };

        // Decipher the progressive URL with the QuickJS engine.
        match innertube_rs::endpoints::player::resolve_stream_url_full(
            &format,
            &innertube.player.decipherer,
            None,
            None,
        ) {
            Ok(url) => {
                let timing_ms = t0.elapsed().as_millis() as u64;
                format.url = Some(url);
                format.signature_cipher = None;
                format.cipher = None;
                let desc = build_descriptor(
                    &format,
                    Some(response),
                    persona,
                    "resilient",
                    timing_ms,
                    video_id,
                );
                health.record_success(persona, timing_ms as f64);
                store.set_resolved_url(&desc);
                remember(&cache, &desc);
                return Ok(desc);
            }
            Err(err) => {
                health.record_error(persona, 500);
                last_reason = format!("{persona}: {err}");
                continue;
            }
        }
    }

    Err(format!(
        "No playable stream found across ladder planes for {video_id} ({last_reason})"
    ))
}

fn remember(cache: &Arc<LruCache<StreamDescriptor>>, desc: &StreamDescriptor) {
    let ttl_ms = (desc.expires_at - crate::util::epoch_ms()).max(60_000);
    cache.set(
        &desc.video_id,
        desc.clone(),
        Duration::from_millis(ttl_ms as u64),
    );
}

/// Build the descriptor (port of `_buildAndStoreDescriptor`).
fn build_descriptor(
    fmt: &StreamingFormat,
    meta: Option<&PlayerResponse>,
    client: &str,
    plane: &str,
    timing_ms: u64,
    requested_video_id: &str,
) -> StreamDescriptor {
    let is_opus = fmt.mime_type.contains("opus");
    let mime = if fmt.mime_type.starts_with("audio/") {
        fmt.mime_type.clone()
    } else if is_opus {
        "audio/webm; codecs=\"opus\"".to_string()
    } else {
        "audio/mp4; codecs=\"mp4a.40.2\"".to_string()
    };

    let mut title = String::new();
    let mut artist = String::new();
    let mut duration_ms = 0u64;
    let mut video_id = requested_video_id.to_string();
    if let Some(details) = meta.and_then(|m| m.video_details.as_ref()) {
        if !details.title.is_empty() {
            title = details.title.clone();
        }
        if !details.author.is_empty() {
            artist = details.author.clone();
        }
        duration_ms = details
            .length_seconds
            .parse::<u64>()
            .unwrap_or(0)
            .saturating_mul(1000);
        if !details.video_id.is_empty() {
            video_id = details.video_id.clone();
        }
    }
    // Duration fallback from the format's approxDurationMs.
    if duration_ms == 0 {
        duration_ms = fmt
            .approx_duration_ms
            .as_deref()
            .and_then(|d| d.parse::<u64>().ok())
            .unwrap_or(0);
    }

    // Parse `expire` from the URL if available, else default to 5 hours.
    let mut expires_at = crate::util::epoch_ms() + 5 * 3600 * 1000;
    if let Some(url) = &fmt.url {
        if let Ok(parsed) = url::Url::parse(url) {
            if let Some(exp) = parsed
                .query_pairs()
                .find(|(k, _)| k == "expire")
                .and_then(|(_, v)| v.parse::<i64>().ok())
            {
                expires_at = exp * 1000;
            }
        }
    }

    StreamDescriptor {
        video_id,
        target_url: fmt.url.clone().unwrap_or_default(),
        itag: fmt.itag,
        mime_type: mime,
        content_length: fmt
            .content_length
            .as_deref()
            .and_then(|c| c.parse::<u64>().ok()),
        duration_ms,
        title,
        artist,
        client: client.to_string(),
        plane: plane.to_string(),
        timing_ms,
        expires_at,
        bitrate_bps: Some(fmt.average_bitrate.unwrap_or(fmt.bitrate)),
        is_sabr: false,
        cached: None,
        cached_at: None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn descriptor_shape() {
        let fmt = StreamingFormat {
            itag: 251,
            url: Some("https://rr.example.googlevideo.com/videoplayback?expire=4102444800".into()),
            signature_cipher: None,
            cipher: None,
            mime_type: "audio/webm; codecs=\"opus\"".into(),
            bitrate: 160_000,
            width: None,
            height: None,
            quality_label: None,
            audio_quality: None,
            approx_duration_ms: Some("210000".into()),
            audio_sample_rate: Some("48000".into()),
            audio_channels: Some(2),
            content_length: Some("3000000".into()),
            average_bitrate: Some(140_000),
            audio_bitrate: None,
            audio_track: None,
            xtags: None,
            is_drc: None,
            is_vb: None,
            index_range: None,
            init_range: None,
            target_duration_sec: None,
            is_type_otf: None,
            color_info: None,
            fps: None,
            drm_families: None,
            drm_track_type: None,
        };
        let desc = build_descriptor(&fmt, None, "YTMUSIC", "fast", 128, "H3Kzh6RrnMc");
        assert_eq!(desc.itag, 251);
        assert_eq!(desc.video_id, "H3Kzh6RrnMc");
        assert_eq!(desc.mime_type, "audio/webm; codecs=\"opus\"");
        assert_eq!(desc.content_length, Some(3_000_000));
        assert_eq!(desc.duration_ms, 210_000);
        assert_eq!(desc.expires_at, 4102444800 * 1000); // from ?expire=
        assert_eq!(desc.bitrate_bps, Some(140_000));
        assert_eq!(desc.plane, "fast");
    }

    #[tokio::test]
    async fn resolve_rejects_empty_video_id() {
        let resolver = StreamResolver::new(
            Arc::new(InnertubeProvider::new()),
            Arc::new(StreamStore::new(None, true)),
            Arc::new(ClientHealthManager::new()),
        );
        let err = resolver.resolve("").await.unwrap_err();
        assert!(err.contains("videoId required"));
    }

    #[tokio::test]
    async fn store_hit_is_promoted_to_mem_cache() {
        let store = Arc::new(StreamStore::new(None, true));
        let resolver = StreamResolver::new(
            Arc::new(InnertubeProvider::new()),
            store.clone(),
            Arc::new(ClientHealthManager::new()),
        );
        let desc = build_test_desc("vidHit");
        store.set_resolved_url(&desc);
        // Store hit — no network, straight promotion to the LRU.
        let got = resolver.resolve("vidHit").await.unwrap();
        assert_eq!(got.video_id, "vidHit");
        assert_eq!(resolver.cache_size(), 1);
        // Second call hits the memory cache.
        let got2 = resolver.resolve("vidHit").await.unwrap();
        assert_eq!(got2.video_id, "vidHit");
    }

    #[tokio::test]
    async fn evict_clears_store_and_cache() {
        let store = Arc::new(StreamStore::new(None, true));
        let resolver = StreamResolver::new(
            Arc::new(InnertubeProvider::new()),
            store.clone(),
            Arc::new(ClientHealthManager::new()),
        );
        let desc = build_test_desc("vidE");
        store.set_resolved_url(&desc);
        assert!(store.get_resolved_url("vidE", 60_000).is_some());
        resolver.cache.set("vidE", desc.clone(), Duration::from_secs(60));
        resolver.evict("vidE");
        assert!(store.get_resolved_url("vidE", 0).is_none());
        assert_eq!(resolver.cache_size(), 0);
    }

    fn build_test_desc(video_id: &str) -> StreamDescriptor {
        StreamDescriptor {
            video_id: video_id.into(),
            target_url: "https://rr.example.googlevideo.com/x?expire=9999999999".into(),
            itag: 140,
            mime_type: "audio/mp4".into(),
            content_length: Some(1000),
            duration_ms: 1000,
            title: String::new(),
            artist: String::new(),
            client: "WEB".into(),
            plane: "resilient".into(),
            timing_ms: 1,
            expires_at: crate::util::epoch_ms() + 3_600_000,
            bitrate_bps: Some(128_000),
            is_sabr: false,
            cached: None,
            cached_at: None,
        }
    }
}
