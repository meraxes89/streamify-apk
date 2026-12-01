//! Port of `server/src/slices/catalog/service.js` — SWR caching,
//! pre-serialized JSON responses, debounced top-1 suggestion pre-warm.

pub mod mappers;
pub mod playlist;
pub mod routes;

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio_util::sync::CancellationToken;

use crate::lru::{LruCache, SingleFlight};
use crate::stream::resolver::InnertubeProvider;

/// A cached, pre-serialized JSON response body (Node's `rawBuf` P2
/// optimization: serve the exact UTF-8 buffer directly).
pub struct CachedJson {
    pub body: String,
    pub created_at: Instant,
}

impl CachedJson {
    fn empty_array() -> Arc<Self> {
        Arc::new(Self {
            body: "[]".to_string(),
            created_at: Instant::now(),
        })
    }
}

pub struct CatalogService {
    provider: Arc<InnertubeProvider>,
    cache: Arc<LruCache<Arc<CachedJson>>>,
    single_flight: SingleFlight<Result<Arc<CachedJson>, String>>,
    suggest_cache: Arc<LruCache<Arc<Vec<String>>>>,
    suggest_flight: SingleFlight<Result<Arc<Vec<String>>, String>>,
    playlist_cache: Arc<LruCache<Arc<String>>>,
    playlist_flight: SingleFlight<Result<Arc<String>, String>>,
    /// Per-client pre-warm cancellation (P2 debounced top-1 pre-warm).
    warm_controllers: Arc<Mutex<HashMap<String, CancellationToken>>>,
    active_warms: Arc<AtomicUsize>,
    latest_search_telemetry: Arc<Mutex<Option<serde_json::Value>>>,
}

impl CatalogService {
    pub fn new(provider: Arc<InnertubeProvider>, _http: reqwest::Client) -> Self {
        Self {
            provider,
            cache: Arc::new(LruCache::new(1000, Duration::from_secs(300))),
            single_flight: SingleFlight::new(),
            suggest_cache: Arc::new(LruCache::new(1000, Duration::from_secs(300))),
            suggest_flight: SingleFlight::new(),
            playlist_cache: Arc::new(LruCache::new(200, Duration::from_secs(300))),
            playlist_flight: SingleFlight::new(),
            warm_controllers: Arc::new(Mutex::new(HashMap::new())),
            active_warms: Arc::new(AtomicUsize::new(0)),
            latest_search_telemetry: Arc::new(Mutex::new(None)),
        }
    }

    pub fn latest_search_telemetry(&self) -> Option<serde_json::Value> {
        self.latest_search_telemetry.lock().unwrap().clone()
    }

    /// P2 SWR: stale-while-revalidate home feed.
    ///
    /// Serves the cached pre-serialized body for up to 30 minutes;
    /// revalidates in the background whenever the age is between 3 and
    /// 30 minutes.
    pub async fn get_home(&self, gl: &str, base_url: &str) -> Result<Arc<CachedJson>, String> {
        let cache_key = format!("home:{gl}:{base_url}");

        if let Some(cached) = self.cache.get(&cache_key) {
            let age = cached.created_at.elapsed().as_millis() as u64;
            // Background revalidation if stale (3..30 min), never blocking.
            if (180_000..1_800_000).contains(&age) {
                let provider = self.provider.clone();
                let cache = self.cache.clone();
                let sf = self.single_flight.clone();
                let gl = gl.to_string();
                let base_url = base_url.to_string();
                let entry_key = cache_key.clone();
                let key = format!("swr:{cache_key}");
                // Own everything inside the spawned future (no borrows
                // escaping into the 'static task).
                tokio::spawn(async move {
                    let _ = sf
                        .call(&key, async move {
                            if let Ok(entry) = fetch_home(provider, &gl, &base_url).await {
                                cache.set(&entry_key, entry, Duration::from_millis(1_800_000));
                            }
                            Ok::<Arc<CachedJson>, String>(Arc::new(CachedJson {
                                body: String::new(),
                                created_at: Instant::now(),
                            }))
                        })
                        .await;
                });
            }
            return Ok(cached);
        }

        let provider = self.provider.clone();
        let cache = self.cache.clone();
        let gl = gl.to_string();
        let base_url = base_url.to_string();
        let key = cache_key.clone();
        self.single_flight
            .call(&cache_key, async move {
                let entry = fetch_home(provider, &gl, &base_url).await?;
                cache.set(&key, entry.clone(), Duration::from_millis(1_800_000)); // 30 min SWR TTL
                Ok(entry)
            })
            .await
    }

    /// P2: pre-serialized UTF-8 buffered warm search responses.
    pub async fn search_songs(
        &self,
        query: &str,
        gl: &str,
        base_url: &str,
    ) -> Result<Arc<CachedJson>, String> {
        if query.trim().is_empty() {
            return Ok(CachedJson::empty_array());
        }
        let clean_query = query.trim().to_lowercase();
        let cache_key = format!("search:{clean_query}:{gl}:{base_url}");
        if let Some(cached) = self.cache.get(&cache_key) {
            return Ok(cached);
        }

        let provider = self.provider.clone();
        let gl = gl.to_string();
        let base_url = base_url.to_string();
        let cache = self.cache.clone();
        let telemetry = self.latest_search_telemetry.clone();
        let key = cache_key.clone();
        self.single_flight
            .call(&cache_key, async move {
                let t0 = Instant::now();
                let innertube = provider.get(&gl).await?;
                let results = innertube
                    .search_music(&clean_query, Some(innertube_rs::MusicSearchFilter::Songs))
                    .await
                    .map_err(|e| e.to_string())?;
                let elapsed = t0.elapsed().as_millis() as u64;

                let mapped = mappers::map_search_results(&results, &base_url);
                let body = serde_json::to_string(&mapped).unwrap_or_else(|_| "[]".into());
                let entry = Arc::new(CachedJson {
                    body,
                    created_at: Instant::now(),
                });

                // P2 telemetry instrumentation.
                *telemetry.lock().unwrap() = Some(serde_json::json!({
                    "ttfbMs": elapsed,
                    "downloadMs": 0,
                    "wireBytes": entry.body.len(),
                    "contentEncoding": "identity",
                    "jsonParseMs": 0,
                    "timestamp": crate::util::epoch_ms(),
                }));

                cache.set(&key, entry.clone(), Duration::from_millis(600_000)); // 10 min TTL
                Ok(entry)
            })
            .await
    }

    pub async fn get_next(
        &self,
        video_id: Option<&str>,
        playlist_id: Option<&str>,
        continuation: Option<&str>,
        gl: &str,
        base_url: &str,
    ) -> Result<Arc<CachedJson>, String> {
        let resolved_playlist_id = playlist_id
            .map(str::to_string)
            .or_else(|| video_id.map(|v| format!("RDAMVM{v}")));

        let cache_key = if let Some(cont) = continuation {
            format!("next:cont:{cont}:{base_url}")
        } else {
            format!(
                "next:root:{}:{}:{gl}:{base_url}",
                video_id.unwrap_or(""),
                resolved_playlist_id.as_deref().unwrap_or("")
            )
        };

        if let Some(cached) = self.cache.get(&cache_key) {
            return Ok(cached);
        }

        let provider = self.provider.clone();
        let gl = gl.to_string();
        let base_url = base_url.to_string();
        let video_id = video_id.map(str::to_string);
        let playlist_id = resolved_playlist_id;
        let continuation = continuation.map(str::to_string);
        let cache = self.cache.clone();
        let key = cache_key.clone();
        self.single_flight
            .call(&cache_key, async move {
                let innertube = provider.get(&gl).await?;
                let mapped = if let Some(video_id) = video_id.as_deref() {
                    let page = innertube
                        .get_music_radio_page(video_id, continuation.as_deref())
                        .await
                        .map_err(|e| e.to_string())?;
                    mappers::map_watch_page(&page, &base_url)
                } else if let Some(playlist_id) = playlist_id.as_deref() {
                    let page = innertube
                        .get_music_shuffled_playlist_page(playlist_id, continuation.as_deref())
                        .await
                        .map_err(|e| e.to_string())?;
                    mappers::map_watch_page(&page, &base_url)
                } else {
                    serde_json::json!({ "tracks": [], "continuation": null })
                };
                let body = serde_json::to_string(&mapped).unwrap_or_default();
                let entry = Arc::new(CachedJson {
                    body,
                    created_at: Instant::now(),
                });
                let ttl = if continuation.is_some() { 600_000 } else { 300_000 };
                cache.set(&key, entry.clone(), Duration::from_millis(ttl));
                Ok(entry)
            })
            .await
    }

    pub async fn browse(
        &self,
        browse_id: &str,
        gl: &str,
        base_url: &str,
    ) -> Result<Arc<CachedJson>, String> {
        if browse_id.is_empty() {
            return Err("browseId required".to_string());
        }
        let cache_key = format!("browse:{browse_id}:{gl}:{base_url}");
        if let Some(cached) = self.cache.get(&cache_key) {
            return Ok(cached);
        }

        let provider = self.provider.clone();
        let gl = gl.to_string();
        let base_url = base_url.to_string();
        let browse_id = browse_id.to_string();
        let cache = self.cache.clone();
        let key = cache_key.clone();
        self.single_flight
            .call(&cache_key, async move {
                let innertube = provider.get(&gl).await?;
                let mapped = if browse_id.starts_with("UC") {
                    let page = innertube
                        .get_music_artist(&browse_id)
                        .await
                        .map_err(|e| e.to_string())?;
                    mappers::map_browse_artist(&page, &browse_id, &base_url)
                } else if browse_id.starts_with("MPRE") {
                    let view = innertube
                        .get_music_album(&browse_id)
                        .await
                        .map_err(|e| e.to_string())?;
                    mappers::map_browse_album(&view, &base_url)
                } else {
                    let view = innertube
                        .get_music_playlist_details(&browse_id)
                        .await
                        .map_err(|e| e.to_string())?;
                    mappers::map_browse_playlist(&view, &base_url)
                };
                let body = serde_json::to_string(&mapped).unwrap_or_default();
                let entry = Arc::new(CachedJson {
                    body,
                    created_at: Instant::now(),
                });
                cache.set(&key, entry.clone(), Duration::from_millis(900_000)); // 15 min TTL
                Ok(entry)
            })
            .await
    }

    pub async fn get_suggestions(&self, query: &str) -> Result<Arc<Vec<String>>, String> {
        if query.trim().is_empty() {
            return Ok(Arc::new(Vec::new()));
        }
        let cache_key = format!("suggest:{}", query.trim().to_lowercase());
        if let Some(cached) = self.suggest_cache.get(&cache_key) {
            return Ok(cached);
        }
        let provider = self.provider.clone();
        let key = cache_key.clone();
        let cache = self.suggest_cache.clone();
        let query = query.to_string();
        self.suggest_flight
            .call(&cache_key, async move {
                let innertube = provider.get("IN").await?;
                let result = innertube
                    .get_search_suggestions(&query, false)
                    .await
                    .map_err(|e| e.to_string())?;
                let list = Arc::new(result.suggestions);
                cache.set(&key, list.clone(), Duration::from_millis(86_400_000)); // 24h TTL
                Ok(list)
            })
            .await
    }

    /// P2: Debounced Top-1 Suggestion Pre-Warm with per-client
    /// cancellation. Fires a single-flight background search for the top
    /// suggestion only.
    pub fn prewarm_top_suggestion(&self, top_query: &str, client_ip: &str, gl: &str) {
        if top_query.is_empty() {
            return;
        }
        // 1. Abort the previous pending pre-warm for this client.
        let prev = self
            .warm_controllers
            .lock()
            .unwrap()
            .insert(client_ip.to_string(), CancellationToken::new());
        if let Some(prev) = prev {
            prev.cancel();
        }
        // 2. Strict concurrency cap of 2 (upstream 429 protection).
        if self.active_warms.load(Ordering::SeqCst) >= 2 {
            return;
        }
        self.active_warms.fetch_add(1, Ordering::SeqCst);

        let provider = self.provider.clone();
        let gl = gl.to_string();
        let top_query = top_query.to_string();
        let controllers = self.warm_controllers.clone();
        let active = self.active_warms.clone();
        let client_ip = client_ip.to_string();
        tokio::spawn(async move {
            let controller = controllers.lock().unwrap().get(&client_ip).cloned();
            let fut = search_for_prewarm(&provider, &top_query, &gl);
            let result = match controller {
                Some(cancel) => tokio::select! {
                    _ = cancel.cancelled() => Err("prewarm cancelled".to_string()),
                    r = fut => r,
                },
                None => fut.await,
            };
            let _ = result;
            active.fetch_sub(1, Ordering::SeqCst);
            controllers.lock().unwrap().remove(&client_ip);
        });
    }

    /// Scrapes external playlists (Spotify, Apple Music) and caches.
    pub async fn scrape_playlist(&self, url: &str) -> Result<Arc<String>, String> {
        let trimmed = url.trim();
        let cache_key = format!("playlist_scrape:{trimmed}");
        if let Some(cached) = self.playlist_cache.get(&cache_key) {
            return Ok(cached);
        }
        let url = trimmed.to_string();
        let cache = self.playlist_cache.clone();
        let key = cache_key.clone();
        self.playlist_flight
            .call(&cache_key, async move {
                let result = playlist::scrape(&url).await?;
                let body = serde_json::to_string(&result).unwrap_or_default();
                let entry = Arc::new(body);
                cache.set(&key, entry.clone(), Duration::from_millis(1_800_000)); // 30 min TTL
                Ok(entry)
            })
            .await
    }
}

async fn fetch_home(
    provider: Arc<InnertubeProvider>,
    gl: &str,
    base_url: &str,
) -> Result<Arc<CachedJson>, String> {
    let innertube = provider.get(gl).await?;
    let feed = innertube
        .get_music_home()
        .await
        .map_err(|e| e.to_string())?;
    let mapped = mappers::map_home_sections(&feed, base_url);
    let body = serde_json::to_string(&mapped).unwrap_or_default();
    Ok(Arc::new(CachedJson {
        body,
        created_at: Instant::now(),
    }))
}

async fn search_for_prewarm(
    provider: &Arc<InnertubeProvider>,
    query: &str,
    gl: &str,
) -> Result<serde_json::Value, String> {
    let innertube = provider.get(gl).await?;
    let results = innertube
        .search_music(&query.to_lowercase(), Some(innertube_rs::MusicSearchFilter::Songs))
        .await
        .map_err(|e| e.to_string())?;
    Ok(mappers::map_search_results(&results, ""))
}
