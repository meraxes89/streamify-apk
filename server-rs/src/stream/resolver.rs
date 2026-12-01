//! StreamResolver: resolves audio descriptors for videoIds via the
//! persona ladder. 1:1 port of `server/src/slices/stream/resolver.js` with
//! the resilient plane delegated to `innertube-rs` (its embedded QuickJS
//! decipherer replaces the Node cipher/parser worker clients):
//!
//! 1. In-memory LRU cache, then SQLite (across seeks/restarts).
//! 2. Single-flight per videoId.
//! 3. Fast Plane: mobile personas (ANDROID / IOS / VISIONOS / ANDROID_VR) —
//!    tokenless direct progressive URLs (identical JSON payloads and
//!    headers to the Node server).
//! 4. Resilient Plane (elite audio): `innertube-rs` —
//!    `get_music_streaming_data` (YTMUSIC, container `webm` -> Opus itag
//!    251, ~48 kHz 140-160 kbps), falling back to `get_video_info`
//!    selection (AAC itag 140). Signature decipher + n-token solving +
//!    PO-token append handled by innertube-rs; PO tokens minted via the
//!    feature-gated rustypipe-botguard attest client when available.
//! 5. SABR fallback descriptors when only `serverAbrStreamingUrl` exists.

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::Duration;

use serde_json::{json, Value};

use crate::stream::cache_entry::now_millis;
use crate::stream::health_mgr::ClientHealthManager;
use crate::stream::store::{StoredDescriptor, StreamStore};
use crate::util::{LruCache, SingleFlight};

pub const GAPI_ENDPOINT: &str = "https://youtubei.googleapis.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false";

/// One format row from a player response (used by the MPD manifest).
#[derive(Debug, Clone, Default)]
pub struct FormatInfo {
    pub itag: u64,
    pub mime_type: String,
    pub bitrate: u64,
    pub audio_sample_rate: Option<String>,
    pub last_modified: Option<u64>,
}

/// Resolved stream descriptor — 1:1 with the Node descriptor shape.
#[derive(Debug, Clone, Default)]
pub struct Descriptor {
    pub video_id: String,
    pub target_url: String,
    pub itag: i64,
    pub mime_type: String,
    pub content_length: Option<u64>,
    pub duration_ms: Option<i64>,
    pub title: String,
    pub artist: String,
    pub client: String,
    pub plane: String,
    pub timing_ms: u64,
    pub expires_at: u64,
    /// Extra formats for the DASH MPD (innertube lane only).
    pub formats: Vec<FormatInfo>,
    pub server_abr_streaming_url: Option<String>,
    pub video_playback_ustreamer_config: Option<String>,
    pub is_sabr: bool,
    pub po_token: Option<String>,
    pub bitrate_bps: Option<u64>,
    /// Telemetry: resolved-from cache.
    pub cached: bool,
}

#[derive(Debug, Clone)]
pub struct Persona {
    pub name: String,
    pub number: String,
    pub version: String,
    pub ua: String,
    pub extra: Value,
    pub plane: String,
}

fn default_fast_personas() -> Vec<Persona> {
    yt_identity::default_fast_ladder()
        .into_iter()
        .map(|p| Persona {
            name: p.name,
            number: p.number,
            version: p.version,
            ua: p.ua,
            extra: p.extra,
            plane: p.plane,
        })
        .collect()
}

fn default_resilient_personas() -> Vec<Persona> {
    vec![Persona {
        name: "WEB_REMIX".into(),
        number: "67".into(),
        version: "1.20240101.01.00".into(),
        ua: "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:134.0) Gecko/20100101 Firefox/134.0".into(),
        extra: json!({
            "clientName": "WEB_REMIX",
            "clientVersion": "1.20240101.01.00",
            "gl": "IN",
            "hl": "en"
        }),
        plane: "resilient".into(),
    }]
}

/// Selective player-response extraction (the Rust equivalent of the Node
/// `parser-client.js` worker): only the fields the resolver needs.
#[derive(Debug, Clone, Default)]
pub struct ExtractedPlayer {
    pub visitor_data: Option<String>,
    pub playability_status: Option<String>,
    pub playability_reason: Option<String>,
    pub video_id: Option<String>,
    pub title: Option<String>,
    pub author: Option<String>,
    pub length_seconds: Option<u64>,
    pub formats: Vec<RawFormat>,
    pub server_abr_streaming_url: Option<String>,
    pub video_playback_ustreamer_config: Option<String>,
}

#[derive(Debug, Clone, Default)]
pub struct RawFormat {
    pub itag: u64,
    pub url: Option<String>,
    pub signature_cipher: Option<String>,
    pub cipher: Option<String>,
    pub mime_type: String,
    pub bitrate: Option<u64>,
    pub content_length: Option<u64>,
    pub approx_duration_ms: Option<i64>,
    pub audio_sample_rate: Option<String>,
    pub last_modified: Option<u64>,
}

impl ExtractedPlayer {
    pub fn from_value(v: &Value) -> Self {
        let mut out = Self {
            visitor_data: v
                .get("visitorData")
                .and_then(|x| x.as_str())
                .map(String::from),
            ..Default::default()
        };
        if let Some(ps) = v.get("playabilityStatus") {
            out.playability_status = ps.get("status").and_then(|x| x.as_str()).map(String::from);
            out.playability_reason = ps.get("reason").and_then(|x| x.as_str()).map(String::from);
        }
        if let Some(vd) = v.get("videoDetails") {
            out.video_id = vd.get("videoId").and_then(|x| x.as_str()).map(String::from);
            out.title = vd.get("title").and_then(|x| x.as_str()).map(String::from);
            out.author = vd.get("author").and_then(|x| x.as_str()).map(String::from);
            out.length_seconds = vd
                .get("lengthSeconds")
                .and_then(|x| x.as_str())
                .and_then(|x| x.parse::<u64>().ok());
        }
        if let Some(sd) = v.get("streamingData") {
            out.server_abr_streaming_url = sd
                .get("serverAbrStreamingUrl")
                .and_then(|x| x.as_str())
                .map(String::from);
            out.video_playback_ustreamer_config = sd
                .get("videoPlaybackUstreamerConfig")
                .and_then(|x| x.as_str())
                .map(String::from);
            for key in ["adaptiveFormats", "formats"] {
                if let Some(arr) = sd.get(key).and_then(|x| x.as_array()) {
                    for f in arr {
                        out.formats.push(RawFormat {
                            itag: f.get("itag").and_then(|x| x.as_u64()).unwrap_or(0),
                            url: f.get("url").and_then(|x| x.as_str()).map(String::from),
                            signature_cipher: f
                                .get("signatureCipher")
                                .and_then(|x| x.as_str())
                                .map(String::from),
                            cipher: f.get("cipher").and_then(|x| x.as_str()).map(String::from),
                            mime_type: f
                                .get("mimeType")
                                .and_then(|x| x.as_str())
                                .unwrap_or("")
                                .to_string(),
                            bitrate: f.get("bitrate").and_then(|x| x.as_u64()),
                            content_length: f
                                .get("contentLength")
                                .and_then(|x| x.as_str())
                                .and_then(|x| x.parse::<u64>().ok()),
                            approx_duration_ms: f
                                .get("approxDurationMs")
                                .and_then(|x| x.as_str())
                                .and_then(|x| x.parse::<i64>().ok()),
                            audio_sample_rate: f
                                .get("audioSampleRate")
                                .and_then(|x| x.as_str())
                                .map(String::from),
                            last_modified: f
                                .get("lastModified")
                                .and_then(|x| x.as_str())
                                .and_then(|x| x.parse::<u64>().ok()),
                        });
                    }
                }
            }
        }
        out
    }

    /// Elite audio selection (Node policy): Opus 160 kbps (251) -> AAC
    /// 128 kbps (140) -> any audio/*; with a URL (direct) preferred.
    pub fn select_elite(&self, require_url: bool) -> Option<&RawFormat> {
        let has_url = |f: &&RawFormat| f.url.is_some() || !require_url;
        self.formats
            .iter()
            .filter(|f| f.itag == 251)
            .filter(|f| has_url(&f) || f.signature_cipher.is_some() || f.cipher.is_some())
            .find(|f| f.url.is_some() || !require_url)
            .or_else(|| {
                self.formats
                    .iter()
                    .filter(|f| f.itag == 140 && f.url.is_some())
                    .next()
            })
            .or_else(|| {
                self.formats
                    .iter()
                    .filter(|f| f.mime_type.starts_with("audio/") && f.url.is_some())
                    .next()
            })
    }
}

pub struct StreamResolver {
    cache: Arc<ResolverLru>,
    store: Arc<StreamStore>,
    attest: Arc<crate::stream::attest::AttestClient>,
    health_manager: Arc<ClientHealthManager>,
    single_flight: SingleFlight<Descriptor>,
    personas: RwLock<(Vec<Persona>, Vec<Persona>)>,
    ladder_path: std::path::PathBuf,
    fast_lane: Arc<yt_resolve::FastLaneResolver>,
    traces: Mutex<LruCache<yt_resolve::ResolveTrace>>,
    /// Total throttles detected (mirrored from the watchdog hook).
    pub resolved_count: AtomicU64,
}

/// LRU of descriptors (Node: LruCache maxItems 500, TTL from expire param).
pub struct ResolverLru {
    inner: Mutex<LruCache<Descriptor>>,
}

impl ResolverLru {
    fn len(&self) -> usize {
        self.inner.lock().unwrap_or_else(|e| e.into_inner()).len()
    }
}

impl StreamResolver {
    pub fn new(
        store: Arc<StreamStore>,
        attest: Arc<crate::stream::attest::AttestClient>,
        health_manager: Arc<ClientHealthManager>,
        ladder_path: Option<std::path::PathBuf>,
    ) -> Arc<Self> {
        let ladder_path = ladder_path.unwrap_or_else(|| {
            std::env::current_dir()
                .unwrap_or_else(|_| std::path::PathBuf::from("."))
                .join("ladder.json")
        });
        let fast_lane = Arc::new(
            yt_resolve::FastLaneResolver::new(yt_resolve::ResolvePolicy::default())
                .expect("fast lane transport init"),
        );
        let resolver = Arc::new(Self {
            cache: Arc::new(ResolverLru {
                inner: Mutex::new(LruCache::new(500, Duration::from_secs(300))),
            }),
            store,
            attest,
            health_manager,
            single_flight: SingleFlight::default(),
            personas: RwLock::new((default_fast_personas(), default_resilient_personas())),
            ladder_path,
            fast_lane,
            traces: Mutex::new(LruCache::new(200, Duration::from_secs(3600))),
            resolved_count: AtomicU64::new(0),
        });
        resolver.load_ladder();
        resolver
    }

    fn load_ladder(&self) {
        let Ok(raw) = std::fs::read_to_string(&self.ladder_path) else {
            return;
        };
        let Ok(parsed) = serde_json::from_str::<Value>(&raw) else {
            return;
        };
        let parse_personas = |v: Option<&Value>, plane_fallback: &str| -> Option<Vec<Persona>> {
            let arr = v?.as_array()?;
            let list: Vec<Persona> = arr
                .iter()
                .filter_map(|p| {
                    Some(Persona {
                        name: p.get("name")?.as_str()?.to_string(),
                        number: p.get("number")?.as_str()?.to_string(),
                        version: p.get("version")?.as_str()?.to_string(),
                        ua: p.get("ua")?.as_str()?.to_string(),
                        extra: p.get("extra").cloned().unwrap_or(Value::Null),
                        plane: p
                            .get("plane")
                            .and_then(|x| x.as_str())
                            .unwrap_or(plane_fallback)
                            .to_string(),
                    })
                })
                .collect();
            if list.is_empty() {
                None
            } else {
                Some(list)
            }
        };
        if let Some(fast) = parse_personas(parsed.get("clients"), "fast") {
            if let Some(resilient) = parse_personas(parsed.get("resilientClients"), "resilient") {
                *self.personas.write().unwrap() = (fast, resilient);
            }
        }
    }

    pub fn cache_len(&self) -> usize {
        self.cache.len()
    }

    pub fn health_manager(&self) -> Arc<ClientHealthManager> {
        self.health_manager.clone()
    }

    pub fn get_visitor_data(&self) -> Option<String> {
        self.store.get_visitor("default")
    }

    /// Evict resolved URL for videoId (watchdog throttle hook).
    pub fn evict(&self, video_id: &str) {
        if video_id.is_empty() {
            return;
        }
        self.cache
            .inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .delete(video_id);
        self.store.delete_resolved_url(video_id);
    }

    fn cached_descriptor(&self, video_id: &str) -> Option<Descriptor> {
        // 1. In-memory LRU.
        {
            let mut lru = self.cache.inner.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(desc) = lru.get(video_id) {
                return Some(desc.clone());
            }
        }
        // 2. SQLite store across seeks / restarts.
        if let Some(stored) = self.store.get_resolved_url(video_id, 60_000) {
            let remaining_ttl = (stored.expires_at as i64 - now_millis() as i64).max(60_000);
            let desc = stored_to_descriptor(stored);
            let mut lru = self.cache.inner.lock().unwrap_or_else(|e| e.into_inner());
            lru.set(
                video_id,
                desc.clone(),
                Duration::from_millis(remaining_ttl as u64),
            );
            return Some(desc);
        }
        None
    }

    /// Resolve audio descriptor for videoId (coalesced via single-flight).
    pub async fn resolve(self: &Arc<Self>, video_id: &str) -> Result<Descriptor, String> {
        if video_id.is_empty() {
            return Err("videoId required".to_string());
        }

        if let Some(cached) = self.cached_descriptor(video_id) {
            return Ok(cached);
        }

        let sf = self.single_flight.clone();
        let key = video_id.to_string();
        let resolver = self.clone();
        let vid = video_id.to_string();
        let desc = sf
            .do_call(key, move || {
                let resolver = resolver.clone();
                let vid = vid.clone();
                async move {
                    // Re-check caches inside the single-flight barrier.
                    if let Some(cached) = resolver.cached_descriptor(&vid) {
                        return cached;
                    }
                    match resolver.resolve_cold(&vid).await {
                        Ok(desc) => {
                            resolver.resolved_count.fetch_add(1, Ordering::SeqCst);
                            desc
                        }
                        Err(err) => {
                            // Wrap the error into a descriptor-shaped error:
                            // single-flight shares successes only, so encode
                            // failures via a poison sentinel and re-raise.
                            Descriptor {
                                video_id: format!("__error__:{}", err),
                                ..Default::default()
                            }
                        }
                    }
                }
            })
            .await;

        if desc.video_id.starts_with("__error__:") {
            let msg = desc.video_id.trim_start_matches("__error__:").to_string();
            // Remove the poisoned entry from any accidental cache write.
            return Err(msg);
        }
        Ok((*desc).clone())
    }

    pub fn last_trace(&self, video_id: &str) -> Option<yt_resolve::ResolveTrace> {
        let mut guard = self.traces.lock().unwrap_or_else(|e| e.into_inner());
        guard.get(video_id).cloned()
    }

    fn record_trace(&self, trace: yt_resolve::ResolveTrace) {
        let vid = trace.video_id.clone();
        let mut guard = self.traces.lock().unwrap_or_else(|e| e.into_inner());
        guard.set(vid, trace, Duration::from_secs(3600));
    }

    fn sync_health_from_trace(&self, trace: &yt_resolve::ResolveTrace) {
        for att in &trace.attempts {
            match att.outcome_class.as_str() {
                "direct" => {
                    self.health_manager
                        .record_success(&att.persona, att.elapsed_ms as f64);
                }
                "bot_check" | "probe_failed" => {
                    self.health_manager.record_error(&att.persona, 403);
                }
                "http_error" => {
                    let code = att.http_status.unwrap_or(500);
                    self.health_manager.record_error(&att.persona, code);
                }
                "network_error" | "json_error" => {
                    self.health_manager.record_error(&att.persona, 500);
                }
                _ => {}
            }
        }
    }

    async fn resolve_cold(self: &Arc<Self>, video_id: &str) -> Result<Descriptor, String> {
        let (fast, _resilient) = {
            let guard = self.personas.read().unwrap();
            guard.clone()
        };

        let ranked = self.health_manager.rank_by_name(
            fast.into_iter().map(|p| (p.name.clone(), p)).collect(),
        );
        let specs: Vec<yt_identity::PersonaSpec> = ranked
            .into_iter()
            .map(|p| yt_identity::PersonaSpec {
                name: p.name,
                number: p.number,
                version: p.version,
                ua: p.ua,
                extra: p.extra,
                plane: p.plane,
            })
            .collect();

        let current_visitor = self.get_visitor_data();
        let store = self.store.clone();
        let lane_res = self
            .fast_lane
            .resolve_fast_lane(video_id, specs, current_visitor.clone(), move |vd| {
                store.set_visitor("default", vd, 24 * 3600 * 1000);
            })
            .await;

        match lane_res {
            Ok(yt_resolve::ResolvedLaneOutput::Direct {
                data,
                expires_at_ms,
                timing_ms,
                trace,
                ..
            }) => {
                self.sync_health_from_trace(&trace);
                self.record_trace(trace);

                let target_url = data.selected.url.clone().unwrap_or_default();
                let is_opus = data.selected.mime_type.contains("opus");
                let mime = if data.selected.mime_type.starts_with("audio/") {
                    data.selected.mime_type.clone()
                } else if is_opus {
                    "audio/webm; codecs=\"opus\"".to_string()
                } else {
                    "audio/mp4; codecs=\"mp4a.40.2\"".to_string()
                };

                let desc = Descriptor {
                    video_id: data
                        .meta
                        .video_id
                        .clone()
                        .unwrap_or_else(|| video_id.to_string()),
                    target_url: target_url.clone(),
                    itag: data.selected.itag as i64,
                    mime_type: mime.clone(),
                    content_length: data.selected.content_length,
                    duration_ms: data.meta.duration_ms.or(data.selected.approx_duration_ms),
                    title: data.meta.title,
                    artist: data.meta.artist,
                    client: data.persona,
                    plane: "fast".to_string(),
                    timing_ms,
                    expires_at: expires_at_ms,
                    bitrate_bps: data.selected.bitrate,
                    ..Default::default()
                };

                let stored = StoredDescriptor {
                    video_id: desc.video_id.clone(),
                    itag: desc.itag,
                    target_url,
                    expires_at: desc.expires_at as i64,
                    client: desc.client.clone(),
                    mime_type: Some(mime),
                    duration_ms: desc.duration_ms,
                    content_length: desc.content_length.map(|n| n as i64),
                    title: Some(desc.title.clone()),
                    artist: Some(desc.artist.clone()),
                    plane: "fast".to_string(),
                    is_sabr: false,
                };
                self.store.set_resolved_url(&stored);
                let ttl_ms = (desc.expires_at as i64 - now_millis() as i64).max(60_000) as u64;
                {
                    let mut lru = self.cache.inner.lock().unwrap_or_else(|e| e.into_inner());
                    lru.set(&desc.video_id, desc.clone(), Duration::from_millis(ttl_ms));
                }
                Ok(desc)
            }
            Ok(yt_resolve::ResolvedLaneOutput::SabrOnly {
                data,
                timing_ms,
                trace,
            }) => {
                self.sync_health_from_trace(&trace);
                self.record_trace(trace);

                // Only try innertube-rs if it is already initialized (zero 5s stall).
                if crate::stream::innertube_lane::global_lane().is_ready().await {
                    if let Ok(desc) = self
                        .try_innertube_lane(video_id, current_visitor.as_deref())
                        .await
                    {
                        return Ok(desc);
                    }
                }

                let audio_formats: Vec<FormatInfo> = data
                    .audio_formats
                    .into_iter()
                    .map(|f| FormatInfo {
                        itag: f.itag,
                        mime_type: f.mime_type,
                        bitrate: f.bitrate.unwrap_or(160_000),
                        audio_sample_rate: f.audio_sample_rate,
                        last_modified: f.last_modified,
                    })
                    .collect();

                Ok(Descriptor {
                    video_id: video_id.to_string(),
                    target_url: data.server_abr_streaming_url.clone(),
                    server_abr_streaming_url: Some(data.server_abr_streaming_url),
                    video_playback_ustreamer_config: Some(data.video_playback_ustreamer_config),
                    formats: audio_formats,
                    itag: 251,
                    mime_type: "audio/webm; codecs=\"opus\"".into(),
                    duration_ms: data.meta.duration_ms,
                    title: data.meta.title,
                    artist: data.meta.artist,
                    client: data.persona,
                    plane: "sabr".into(),
                    is_sabr: true,
                    po_token: None,
                    timing_ms,
                    expires_at: now_millis() + 5 * 3600 * 1000,
                    ..Default::default()
                })
            }
            Ok(yt_resolve::ResolvedLaneOutput::Cipher {
                persona,
                server_abr_streaming_url,
                video_playback_ustreamer_config,
                formats,
                title,
                artist,
                duration_ms,
                timing_ms,
                trace,
            }) => {
                self.sync_health_from_trace(&trace);
                self.record_trace(trace);

                if crate::stream::innertube_lane::global_lane().is_ready().await {
                    if let Ok(desc) = self
                        .try_innertube_lane(video_id, current_visitor.as_deref())
                        .await
                    {
                        return Ok(desc);
                    }
                }

                if let Some(abr_url) = server_abr_streaming_url {
                    let audio_formats: Vec<FormatInfo> = formats
                        .into_iter()
                        .map(|f| FormatInfo {
                            itag: f.itag,
                            mime_type: f.mime_type,
                            bitrate: f.bitrate.unwrap_or(160_000),
                            audio_sample_rate: f.audio_sample_rate,
                            last_modified: f.last_modified,
                        })
                        .collect();
                    return Ok(Descriptor {
                        video_id: video_id.to_string(),
                        target_url: abr_url.clone(),
                        server_abr_streaming_url: Some(abr_url),
                        video_playback_ustreamer_config,
                        formats: audio_formats,
                        itag: 251,
                        mime_type: "audio/webm; codecs=\"opus\"".into(),
                        duration_ms,
                        title,
                        artist,
                        client: persona,
                        plane: "sabr".into(),
                        is_sabr: true,
                        po_token: None,
                        timing_ms,
                        expires_at: now_millis() + 5 * 3600 * 1000,
                        ..Default::default()
                    });
                }

                Err(format!(
                    "Ciphered formats require JS sandbox (Phase 2) for {video_id}"
                ))
            }
            Err(err) => {
                let trace = err.trace().clone();
                self.sync_health_from_trace(&trace);
                self.record_trace(trace);

                // Terminal errors short-circuit immediately without touching innertube-rs.
                if err.is_terminal() {
                    return Err(err.message());
                }

                if crate::stream::innertube_lane::global_lane().is_ready().await {
                    if let Ok(desc) = self
                        .try_innertube_lane(video_id, current_visitor.as_deref())
                        .await
                    {
                        return Ok(desc);
                    }
                }

                Err(err.message())
            }
        }
    }

    #[allow(dead_code)]
    async fn try_fast_persona(
        &self,
        spec: &Persona,
        video_id: &str,
        visitor_data: Option<&str>,
        sabr_fallback: &mut Option<Descriptor>,
    ) -> Result<Descriptor, String> {
        let t0 = std::time::Instant::now();

        let mut client_context = json!({
            "clientName": spec.name,
            "clientVersion": spec.version,
            "gl": "IN",
            "hl": "en",
            "userAgent": spec.ua,
        });
        if let Some(extra) = spec.extra.as_object() {
            for (k, v) in extra {
                client_context
                    .as_object_mut()
                    .expect("client context is object")
                    .insert(k.clone(), v.clone());
            }
        }
        if let Some(vd) = visitor_data {
            client_context
                .as_object_mut()
                .unwrap()
                .insert("visitorData".into(), json!(vd));
        }

        let body = json!({
            "contentCheckOk": true,
            "context": { "client": client_context },
            "racyCheckOk": true,
            "videoId": video_id,
        });

        let mut headers = reqwest::header::HeaderMap::new();
        let _ = headers.insert(reqwest::header::CONTENT_TYPE, "application/json".parse().unwrap());
        let _ = headers.insert(
            reqwest::header::USER_AGENT,
            spec.ua.parse().unwrap(),
        );
        let _ = headers.insert(
            reqwest::header::HeaderName::from_static("x-youtube-client-name"),
            spec.number.parse().unwrap(),
        );
        let _ = headers.insert(
            reqwest::header::HeaderName::from_static("x-youtube-client-version"),
            spec.version.parse().unwrap(),
        );
        if let Some(vd) = visitor_data {
            let _ = headers.insert(
                reqwest::header::HeaderName::from_static("x-goog-visitor-id"),
                vd.parse().unwrap(),
            );
        }

        let client = crate::platform::upstream_client();
        let res = client
            .post(GAPI_ENDPOINT)
            .timeout(Duration::from_secs(8))
            .headers(headers)
            .json(&body)
            .send()
            .await
            .map_err(|e| {
                self.health_manager.record_error(&spec.name, 500);
                e.to_string()
            })?;

        if !res.status().is_success() {
            self.health_manager.record_error(&spec.name, res.status().as_u16());
            return Err(format!(
                "YTM upstream player responded with status {}",
                res.status().as_u16()
            ));
        }

        let raw: Value = res.json().await.map_err(|e| {
            self.health_manager.record_error(&spec.name, 500);
            e.to_string()
        })?;
        let t1 = std::time::Instant::now();
        let timing_ms = t1.duration_since(t0).as_millis() as u64;

        let extracted = ExtractedPlayer::from_value(&raw);

        // Opportunistic visitorData persistence (comm13.md L0/L4).
        if let Some(vd) = &extracted.visitor_data {
            self.store
                .set_visitor("default", vd, 24 * 3600 * 1000);
        }

        let playability = extracted.playability_status.as_deref().unwrap_or("");
        if playability != "OK" {
            self.health_manager.record_error(&spec.name, 403);
            return Err(extracted
                .playability_reason
                .clone()
                .unwrap_or_else(|| format!("Playability {}", playability)));
        }

        // Strict elite audio-only policy: Opus 160 kbps (251) -> AAC 128
        // kbps (140) -> pure audio/*, all with direct URLs on the fast
        // plane.
        let selected = extracted.select_elite(true);
        if let Some(sel) = selected {
            if let Some(url) = &sel.url {
                let desc = self.build_and_store_descriptor(
                    &extracted,
                    sel.itag as i64,
                    url,
                    &sel.mime_type,
                    sel.content_length,
                    sel.approx_duration_ms,
                    &spec.name,
                    "fast",
                    timing_ms,
                    sel.bitrate,
                    sel.audio_sample_rate.clone(),
                );
                return Ok(desc);
            }
        }

        // SABR-only response: remember it as the last-resort descriptor
        // (the Node resolver builds this only after all direct-URL attempts
        // fail, in the resilient plane) and keep walking the ladder.
        if extracted.formats.iter().all(|f| f.url.is_none()) {
            if let Some(abr_url) = extracted.server_abr_streaming_url.clone() {
                let audio_formats: Vec<FormatInfo> = extracted
                    .formats
                    .iter()
                    .filter(|f| f.mime_type.starts_with("audio/"))
                    .map(|f| FormatInfo {
                        itag: f.itag,
                        mime_type: f.mime_type.clone(),
                        bitrate: f.bitrate.unwrap_or(160_000),
                        audio_sample_rate: f.audio_sample_rate.clone(),
                        last_modified: f.last_modified,
                    })
                    .collect();
                let duration_ms = extracted
                    .length_seconds
                    .map(|s| (s * 1000) as i64)
                    .unwrap_or(0);
                let desc = Descriptor {
                    video_id: video_id.to_string(),
                    target_url: abr_url.clone(),
                    server_abr_streaming_url: Some(abr_url.clone()),
                    video_playback_ustreamer_config: extracted
                        .video_playback_ustreamer_config
                        .clone(),
                    formats: audio_formats,
                    itag: 251,
                    mime_type: "audio/webm; codecs=\"opus\"".into(),
                    duration_ms: Some(duration_ms),
                    title: extracted.title.clone().unwrap_or_default(),
                    artist: extracted.author.clone().unwrap_or_default(),
                    client: spec.name.clone(),
                    plane: "sabr".into(),
                    is_sabr: true,
                    po_token: None,
                    timing_ms,
                    expires_at: now_millis() + 5 * 3600 * 1000,
                    ..Default::default()
                };
                *sabr_fallback = Some(desc);
            }
        }

        Err(format!("no direct format via {} (playability OK)", spec.name))
    }

    /// Resilient plane via innertube-rs:
    /// 1. `get_music_streaming_data` (YTMUSIC, container webm) -> Opus 251.
    /// 2. Fallback: full `get_video_info` + elite selection + deciphered URL.
    async fn try_innertube_lane(
        &self,
        video_id: &str,
        visitor_data: Option<&str>,
    ) -> Result<Descriptor, String> {
        let lane = crate::stream::innertube_lane::global_lane();
        let yt = lane.get().await?;

        // Get or mint a content-bound PO token (best-effort).
        let po_token = match self.store.get_po_token(video_id) {
            Some(t) => {
                eprintln!("[resolver] using stored po-token for {}", video_id);
                Some(t)
            }
            None => {
                // WEB-client po-tokens are visitor-bound (GVS); prefer the
                // resolver's visitor data, then the innertube session's
                // (`yt.session.context.client.visitor_data`), then the videoId.
                let session_visitor: Option<String> = yt
                    .session
                    .context
                    .client
                    .visitor_data
                    .clone();
                let ident = visitor_data
                    .map(String::from)
                    .or(session_visitor)
                    .unwrap_or_else(|| video_id.to_string());
                match tokio::time::timeout(
                    std::time::Duration::from_secs(20),
                    self.attest.mint_po_token(&ident),
                )
                .await
                {
                    Ok(inner) => match inner {
                        Ok(minted) => {
                            let ttl = if minted.ttl_secs > 0 {
                                minted.ttl_secs
                            } else {
                                21_600
                            };
                            self.store.set_po_token(video_id, &minted.token, ttl);
                            Some(minted.token)
                        }
                        Err(err) => {
                            eprintln!(
                                "[resolver] po-token mint failed for {}: {}",
                                video_id, err
                            );
                            None
                        }
                    },
                    Err(_) => {
                        eprintln!("[resolver] po-token mint timed out for {}", video_id);
                        None
                    }
                }
            }
        };

        let t0 = std::time::Instant::now();

        // PO-token player path (the only lane that works from datacenter
        // IPs): attach serviceIntegrityDimensions.poToken to the player
        // request for the WEB_REMIX/YTMUSIC client (Node resilient-plane
        // parity), then ANDROID, then fall through to the tokenless paths.
        if let Some(ref pot) = po_token {
            eprintln!("[resolver] trying po-token player lane for {}", video_id);
            for client_name in ["YTMUSIC", "ANDROID"] {
                let opts = innertube_rs::GetVideoInfoOptions {
                    client: Some(client_name.to_string()),
                    po_token: Some(pot.clone()),
                    ..Default::default()
                };
                let info = match tokio::time::timeout(
                    std::time::Duration::from_secs(15),
                    yt.get_basic_info(video_id, Some(&opts)),
                )
                .await
                {
                    Ok(Ok(info)) => Some(info),
                    Ok(Err(err)) => {
                        eprintln!(
                            "[resolver] po-token player ({}): request error: {}",
                            client_name, err
                        );
                        None
                    }
                    Err(_) => {
                        eprintln!(
                            "[resolver] po-token player ({}): timed out",
                            client_name
                        );
                        None
                    }
                };
                if let Some(info) = info {
                    let pr = &info.player_response;
                    if pr.playability_status.status.as_str() == "OK" {
                        if let Some(sd) = &pr.streaming_data {
                            let mut formats: Vec<RawFormat> = Vec::new();
                            for f in sd.adaptive_formats.as_slice() {
                                formats.push(innertube_fmt_to_raw(f));
                            }
                            for f in sd.formats.as_slice() {
                                formats.push(innertube_fmt_to_raw(f));
                            }
                            let pick = formats
                                .iter()
                                .find(|f| f.itag == 251)
                                .or_else(|| formats.iter().find(|f| f.itag == 140))
                                .or_else(|| {
                                    formats
                                        .iter()
                                        .find(|f| f.mime_type.starts_with("audio/"))
                                });
                            if let Some(sel) = pick {
                                let stream_fmt = raw_to_innertube_fmt(sel);
                                if let Ok(url) =
                                    innertube_rs::endpoints::player::resolve_stream_url_full(
                                        &stream_fmt,
                                        &yt.player.decipherer,
                                        Some(pot.as_str()),
                                        None,
                                    )
                                {
                                    let video_details = pr.video_details.as_ref();
                                    let duration_ms = video_details
                                        .and_then(|d| d.length_seconds.parse::<i64>().ok())
                                        .map(|s| s * 1000);
                                    let desc = self.build_and_store_descriptor_fields(
                                        video_id,
                                        sel.itag as i64,
                                        &url,
                                        &sel.mime_type,
                                        sel.content_length,
                                        duration_ms,
                                        video_details.map(|d| d.title.as_str()).unwrap_or(""),
                                        video_details.map(|d| d.author.as_str()).unwrap_or(""),
                                        "WEB_REMIX",
                                        "resilient",
                                        t0.elapsed().as_millis() as u64,
                                        sel.bitrate,
                                        sel.audio_sample_rate.clone(),
                                        parse_expire_unix_ms(&url)
                                            .unwrap_or_else(|| now_millis() + 5 * 3600 * 1000),
                                        Some(pot.clone()),
                                        Vec::new(),
                                        None,
                                        None,
                                    );
                                    self.health_manager
                                        .record_success("WEB_REMIX", t0.elapsed().as_millis() as f64);
                                    return Ok(desc);
                                }
                            }
                        }
                    } else {
                        eprintln!(
                            "[resolver] po-token player ({}): playability {} ({})",
                            client_name,
                            pr.playability_status.status,
                            pr.playability_status.reason.as_deref().unwrap_or("-")
                        );
                    }
                }
            }
        }

        // Preferred path (task spec): YTMUSIC streaming data with webm
        // container -> Opus itag 251.
        let filter = innertube_rs::FormatFilter {
            format_type: innertube_rs::FormatType::AudioOnly,
            quality: innertube_rs::QualityPreference::Highest,
            container: Some("webm".to_string()),
        };
        let music_fmt = tokio::time::timeout(
            std::time::Duration::from_secs(15),
            yt.get_music_streaming_data(video_id, &filter),
        )
        .await
        .ok()
        .and_then(Result::ok);

        // Full player response for descriptor details (title/author/duration).
        let info = tokio::time::timeout(
            std::time::Duration::from_secs(15),
            yt.get_video_info(video_id),
        )
        .await
        .ok()
        .and_then(Result::ok);
        let timing_ms = std::time::Instant::now().duration_since(t0).as_millis() as u64;

        let video_details = info.as_ref().and_then(|i| i.video_details.as_ref());

        if let Some(fmt) = &music_fmt {
            if let Some(url) = &fmt.url {
                let content_length = fmt
                    .content_length
                    .as_deref()
                    .and_then(|s| s.parse::<u64>().ok());
                let duration_ms = fmt
                    .approx_duration_ms
                    .as_deref()
                    .and_then(|s| s.parse::<i64>().ok())
                    .or_else(|| video_details.map(|d| d.length_seconds.parse::<i64>().ok()).flatten());
                let desc = self.build_and_store_descriptor_fields(
                    video_id,
                    fmt.itag as i64,
                    url,
                    &fmt.mime_type,
                    content_length,
                    duration_ms,
                    video_details.map(|d| d.title.as_str()).unwrap_or(""),
                    video_details.map(|d| d.author.as_str()).unwrap_or(""),
                    "WEB_REMIX",
                    "resilient",
                    timing_ms,
                    Some(fmt.bitrate),
                    Some(fmt.audio_sample_rate.clone().unwrap_or_else(|| "48000".into())),
                    parse_expire_unix_ms(url).unwrap_or_else(|| now_millis() + 5 * 3600 * 1000),
                    po_token.clone(),
                    Vec::new(),
                    None,
                    None,
                );
                self.health_manager
                    .record_success("WEB_REMIX", timing_ms as f64);
                return Ok(desc);
            }
        }

        // Fallback: elite selection over the full player response with the
        // innertube decipherer resolving the final URL (sig + n-token +
        // PO-token append).
        if let Some(info) = &info {
            let pr = info;
            let playability = pr.playability_status.status.as_str();
            if playability == "OK" {
                if let Some(sd) = &pr.streaming_data {
                    let mut formats: Vec<RawFormat> = Vec::new();
                    for f in sd.adaptive_formats.as_slice() {
                        formats.push(innertube_fmt_to_raw(f));
                    }
                    for f in sd.formats.as_slice() {
                        formats.push(innertube_fmt_to_raw(f));
                    }
                    let extracted = ExtractedPlayer {
                        visitor_data: None,
                        playability_status: Some("OK".into()),
                        playability_reason: None,
                        video_id: video_details.map(|d| d.video_id.clone()),
                        title: video_details.map(|d| d.title.clone()),
                        author: video_details.map(|d| d.author.clone()),
                        length_seconds: video_details
                            .and_then(|d| d.length_seconds.parse::<u64>().ok()),
                        formats,
                        server_abr_streaming_url: None,
                        video_playback_ustreamer_config: None,
                    };

                    // 251 -> 140 -> audio/* (Node resilient-plane order).
                    let pick = extracted
                        .formats
                        .iter()
                        .find(|f| f.itag == 251)
                        .or_else(|| extracted.formats.iter().find(|f| f.itag == 140))
                        .or_else(|| {
                            extracted
                                .formats
                                .iter()
                                .find(|f| f.mime_type.starts_with("audio/"))
                        });

                    if let Some(sel) = pick {
                        let stream_fmt = raw_to_innertube_fmt(sel);
                        if let Ok(url) = innertube_rs::endpoints::player::resolve_stream_url(
                            &stream_fmt,
                            &yt.player.decipherer,
                        ) {
                            let desc = self.build_and_store_descriptor(
                                &extracted,
                                sel.itag as i64,
                                &url,
                                &sel.mime_type,
                                sel.content_length,
                                sel.approx_duration_ms,
                                "WEB_REMIX",
                                "resilient",
                                timing_ms,
                                sel.bitrate,
                                sel.audio_sample_rate.clone(),
                            );
                            self.health_manager
                                .record_success("WEB_REMIX", timing_ms as f64);
                            return Ok(desc);
                        }
                    }
                }
            } else {
                self.health_manager.record_error("WEB_REMIX", 403);
                return Err(extracted_playability_reason(pr));
            }
        }

        eprintln!("[resolver] innertube lane failed for {}", video_id);
        Err("innertube lane could not resolve a stream".to_string())
    }

    #[allow(clippy::too_many_arguments)]
    fn build_and_store_descriptor(
        &self,
        extracted: &ExtractedPlayer,
        itag: i64,
        url: &str,
        mime: &str,
        content_length: Option<u64>,
        approx_duration_ms: Option<i64>,
        client: &str,
        plane: &str,
        timing_ms: u64,
        bitrate: Option<u64>,
        audio_sample_rate: Option<String>,
    ) -> Descriptor {
        let duration_ms = approx_duration_ms
            .or_else(|| extracted.length_seconds.map(|s| (s * 1000) as i64));
        let title = extracted.title.clone().unwrap_or_default();
        let artist = extracted.author.clone().unwrap_or_default();

        // Parse expire from URL if available; else default to 5 hours.
        let expires_at = parse_expire_unix_ms(url).unwrap_or_else(|| now_millis() + 5 * 3600 * 1000);

        self.build_and_store_descriptor_fields(
            &extracted
                .video_id
                .clone()
                .unwrap_or_default(),
            itag,
            url,
            mime,
            content_length,
            duration_ms,
            &title,
            &artist,
            client,
            plane,
            timing_ms,
            bitrate,
            audio_sample_rate,
            expires_at,
            None,
            Vec::new(),
            None,
            None,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn build_and_store_descriptor_fields(
        &self,
        video_id: &str,
        itag: i64,
        url: &str,
        mime: &str,
        content_length: Option<u64>,
        duration_ms: Option<i64>,
        title: &str,
        artist: &str,
        client: &str,
        plane: &str,
        timing_ms: u64,
        bitrate: Option<u64>,
        audio_sample_rate: Option<String>,
        expires_at: u64,
        po_token: Option<String>,
        formats: Vec<FormatInfo>,
        server_abr: Option<String>,
        ustreamer: Option<String>,
    ) -> Descriptor {
        let is_opus = mime.contains("opus");
        let final_mime = if mime.starts_with("audio/") {
            mime.to_string()
        } else if is_opus {
            "audio/webm; codecs=\"opus\"".to_string()
        } else {
            "audio/mp4; codecs=\"mp4a.40.2\"".to_string()
        };

        let mut all_formats = formats;
        if all_formats.is_empty() {
            all_formats.push(FormatInfo {
                itag: itag as u64,
                mime_type: final_mime.clone(),
                bitrate: bitrate.unwrap_or(160_000),
                audio_sample_rate: audio_sample_rate
                    .or_else(|| Some("48000".to_string())),
                last_modified: None,
            });
        }

        let descriptor = Descriptor {
            video_id: video_id.to_string(),
            target_url: url.to_string(),
            itag,
            mime_type: final_mime,
            content_length,
            duration_ms,
            title: title.to_string(),
            artist: artist.to_string(),
            client: client.to_string(),
            plane: plane.to_string(),
            timing_ms,
            expires_at,
            formats: all_formats,
            server_abr_streaming_url: server_abr,
            video_playback_ustreamer_config: ustreamer,
            is_sabr: false,
            po_token,
            bitrate_bps: bitrate,
            cached: false,
        };

        // Promotion on successful resolution.
        self.health_manager
            .record_success(client, timing_ms as f64);

        // Persist in SQLite store and in-memory cache.
        self.store.set_resolved_url(&descriptor_to_stored(&descriptor));
        let ttl_ms = (expires_at as i64 - now_millis() as i64).max(60_000) as u64;
        let mut lru = self.cache.inner.lock().unwrap_or_else(|e| e.into_inner());
        lru.set(video_id, descriptor.clone(), Duration::from_millis(ttl_ms));
        descriptor
    }

    pub fn close(&self) {
        self.store.close();
    }
}

fn extracted_playability_reason(pr: &innertube_rs::PlayerResponse) -> String {
    pr.playability_status
        .reason
        .clone()
        .unwrap_or_else(|| "Playability not OK".into())
}

fn stored_to_descriptor(stored: StoredDescriptor) -> Descriptor {
    let target_clone = stored.target_url.clone();
    let is_sabr = stored.is_sabr;
    Descriptor {
        video_id: stored.video_id,
        target_url: stored.target_url,
        itag: stored.itag,
        mime_type: stored.mime_type.unwrap_or_else(|| "audio/webm; codecs=\"opus\"".into()),
        content_length: stored.content_length.map(|v| v as u64),
        duration_ms: stored.duration_ms,
        title: stored.title.unwrap_or_default(),
        artist: stored.artist.unwrap_or_default(),
        client: stored.client,
        plane: stored.plane,
        timing_ms: 0,
        expires_at: stored.expires_at as u64,
        formats: Vec::new(),
        server_abr_streaming_url: if is_sabr { Some(target_clone) } else { None },
        video_playback_ustreamer_config: None,
        is_sabr: stored.is_sabr,
        po_token: None,
        bitrate_bps: None,
        cached: true,
    }
}

fn descriptor_to_stored(desc: &Descriptor) -> StoredDescriptor {
    StoredDescriptor {
        video_id: desc.video_id.clone(),
        itag: desc.itag,
        target_url: desc.target_url.clone(),
        expires_at: desc.expires_at as i64,
        client: desc.client.clone(),
        mime_type: Some(desc.mime_type.clone()),
        duration_ms: desc.duration_ms,
        content_length: desc.content_length.map(|v| v as i64),
        title: Some(desc.title.clone()),
        artist: Some(desc.artist.clone()),
        plane: desc.plane.clone(),
        is_sabr: desc.is_sabr,
    }
}

fn parse_expire_unix_ms(url: &str) -> Option<u64> {
    let parsed = url::Url::parse(url).ok()?;
    let exp = parsed.query_pairs().find(|(k, _)| k == "expire")?;
    exp.1.parse::<u64>().ok().map(|s| s * 1000)
}

fn innertube_fmt_to_raw(f: &innertube_rs::StreamingFormat) -> RawFormat {
    RawFormat {
        itag: f.itag as u64,
        url: f.url.clone(),
        signature_cipher: f.signature_cipher.clone(),
        cipher: f.cipher.clone(),
        mime_type: f.mime_type.clone(),
        bitrate: Some(f.bitrate),
        content_length: f
            .content_length
            .as_deref()
            .and_then(|s| s.parse::<u64>().ok()),
        approx_duration_ms: f
            .approx_duration_ms
            .as_deref()
            .and_then(|s| s.parse::<i64>().ok()),
        audio_sample_rate: f.audio_sample_rate.clone(),
        last_modified: None,
    }
}

fn raw_to_innertube_fmt(r: &RawFormat) -> innertube_rs::StreamingFormat {
    innertube_rs::StreamingFormat {
        itag: r.itag as u32,
        url: r.url.clone(),
        signature_cipher: r.signature_cipher.clone(),
        cipher: r.cipher.clone(),
        mime_type: r.mime_type.clone(),
        bitrate: r.bitrate.unwrap_or(0),
        width: None,
        height: None,
        quality_label: None,
        audio_quality: None,
        approx_duration_ms: r.approx_duration_ms.map(|v| v.to_string()),
        audio_sample_rate: r.audio_sample_rate.clone(),
        audio_channels: None,
        content_length: r.content_length.map(|v| v.to_string()),
        average_bitrate: None,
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
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_expire_from_url() {
        let url = "https://rr3---sn-x.googlevideo.com/videoplayback?expire=1735689600&ip=1.2.3.4";
        assert_eq!(parse_expire_unix_ms(url), Some(1_735_689_600_000));
        assert_eq!(parse_expire_unix_ms("https://example.com/nope"), None);
    }

    #[test]
    fn elite_selection_prefers_251_then_140_then_audio() {
        let mut extracted = ExtractedPlayer::default();
        extracted.formats.push(RawFormat {
            itag: 140,
            url: Some("https://x/140".into()),
            mime_type: "audio/mp4".into(),
            ..Default::default()
        });
        extracted.formats.push(RawFormat {
            itag: 251,
            url: Some("https://x/251".into()),
            mime_type: "audio/webm".into(),
            ..Default::default()
        });
        let sel = extracted.select_elite(true).unwrap();
        assert_eq!(sel.itag, 251);

        extracted.formats.retain(|f| f.itag != 251);
        let sel = extracted.select_elite(true).unwrap();
        assert_eq!(sel.itag, 140);

        extracted.formats.retain(|f| f.itag != 140);
        extracted.formats.push(RawFormat {
            itag: 250,
            url: Some("https://x/250".into()),
            mime_type: "audio/webm".into(),
            ..Default::default()
        });
        let sel = extracted.select_elite(true).unwrap();
        assert_eq!(sel.itag, 250);
    }

    #[test]
    fn descriptor_roundtrips_store_shape() {
        let desc = Descriptor {
            video_id: "v".into(),
            target_url: "https://g/videoplayback?expire=9999999999".into(),
            itag: 251,
            mime_type: "audio/webm".into(),
            content_length: Some(123),
            duration_ms: Some(1),
            title: "t".into(),
            artist: "a".into(),
            client: "ANDROID".into(),
            plane: "fast".into(),
            timing_ms: 0,
            expires_at: 123,
            ..Default::default()
        };
        let stored = descriptor_to_stored(&desc);
        let back = stored_to_descriptor(stored);
        assert_eq!(back.video_id, "v");
        assert_eq!(back.itag, 251);
        assert_eq!(back.title, "t");
    }

    #[test]
    fn extracts_player_fields() {
        let raw: Value = serde_json::from_str(
            r#"{
              "visitorData": "vd-1",
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "videoId": "abc", "title": "Song", "author": "Art", "lengthSeconds": "212" },
              "streamingData": {
                "adaptiveFormats": [
                  { "itag": 251, "url": "https://u/251", "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 142000, "contentLength": "3500000", "approxDurationMs": "212000" }
                ]
              }
            }"#,
        )
        .unwrap();
        let ex = ExtractedPlayer::from_value(&raw);
        assert_eq!(ex.visitor_data.as_deref(), Some("vd-1"));
        assert_eq!(ex.playability_status.as_deref(), Some("OK"));
        assert_eq!(ex.title.as_deref(), Some("Song"));
        assert_eq!(ex.length_seconds, Some(212));
        assert_eq!(ex.formats.len(), 1);
        assert_eq!(ex.formats[0].content_length, Some(3_500_000));
        let sel = ex.select_elite(true).unwrap();
        assert_eq!(sel.itag, 251);
    }

    #[test]
    fn fast_personas_shape() {
        let (fast, resilient) = (default_fast_personas(), default_resilient_personas());
        assert_eq!(fast.len(), 4);
        assert_eq!(resilient.len(), 1);
        assert_eq!(fast[0].name, "ANDROID");
        assert_eq!(fast[0].number, "3");
        assert_eq!(resilient[0].name, "WEB_REMIX");
    }
}
