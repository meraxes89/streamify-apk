//! CatalogService: SWR home feed, pre-serialized search/next/browse caches,
//! suggestion caching, and the debounced Top-1 suggestion pre-warm.
//! 1:1 port of `server/src/slices/catalog/service.js`.

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::{json, Value};

use crate::catalog::mappers;
use crate::catalog::playlist_scraper::PlaylistScraperService;
use crate::catalog::ytm_client::YtmClient;
use crate::util::{CancelToken, LruCache, SingleFlight};

/// Cached entry: mapped data + pre-serialized UTF-8 buffer (P2 zero-copy
/// serving parity with the Node rawBuf path).
#[derive(Clone, Default)]
pub struct CachedResponse {
    pub data: Value,
    pub raw_buf: Vec<u8>,
    pub created_at: u64,
}

impl CachedResponse {
    fn from_value(v: Value) -> Self {
        let raw_buf = serde_json::to_vec(&v).unwrap_or_default();
        Self {
            data: v,
            raw_buf,
            created_at: crate::stream::cache_entry::now_millis(),
        }
    }
}

#[derive(Clone)]
pub struct CatalogService {
    client: Arc<YtmClient>,
    cache: Arc<Mutex<LruCache<CachedResponse>>>,
    playlist_scraper: Arc<PlaylistScraperService>,
    single_flight: SingleFlight<CachedResponse>,
    suggest_single_flight: SingleFlight<Vec<String>>,
    /// Per-client pre-warm cancellation map (P2 debounced Top-1 pre-warm).
    suggest_warm_controllers: Arc<Mutex<HashMap<String, CancelToken>>>,
    active_suggest_warms: Arc<AtomicUsize>,
}

impl Default for CatalogService {
    fn default() -> Self {
        Self::new()
    }
}

impl CatalogService {
    pub fn new() -> Self {
        Self {
            client: Arc::new(YtmClient::new()),
            cache: Arc::new(Mutex::new(LruCache::new(1000, Duration::from_secs(300)))),
            playlist_scraper: Arc::new(PlaylistScraperService::new()),
            single_flight: SingleFlight::default(),
            suggest_single_flight: SingleFlight::default(),
            suggest_warm_controllers: Arc::new(Mutex::new(HashMap::new())),
            active_suggest_warms: Arc::new(AtomicUsize::new(0)),
        }
    }

    pub fn latest_search_telemetry(&self) -> Option<Value> {
        self.client
            .latest_search_telemetry
            .lock()
            .unwrap()
            .as_ref()
            .map(|t| serde_json::to_value(t).unwrap_or(Value::Null))
    }

    /// P2 SWR: Stale-While-Revalidate home feed. Cached entry served
    /// instantly; background revalidation when 3 min < age < 30 min.
    pub async fn get_home(&self, gl: &str) -> CachedResponse {
        let cache_key = format!("home:{}:", gl);
        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                let age = crate::stream::cache_entry::now_millis()
                    .saturating_sub(cached.created_at);
                if (180_000..1_800_000).contains(&age) {
                    // Background revalidation (single-flight).
                    let sf = self.single_flight.clone();
                    let key = format!("swr:{}", cache_key);
                    let client = self.client.clone();
                    let cache2 = self.cache.clone();
                    let gl = gl.to_string();
                    let sf_key = key.clone();
                    tokio::spawn(async move {
                        let fresh = sf
                            .do_call(sf_key, move || {
                                let client = client.clone();
                                let gl = gl.clone();
                                let cache2 = cache2.clone();
                                async move {
                                    if let Ok(raw) = client.get_home(&gl).await {
                                        let mapped = mappers::map_home_sections(&raw, "");
                                        let entry = CachedResponse::from_value(mapped);
                                        let mut cache =
                                            cache2.lock().unwrap_or_else(|e| e.into_inner());
                                        cache.set(
                                            format!("home:{}:", gl),
                                            entry,
                                            Duration::from_millis(1_800_000),
                                        );
                                    }
                                    // Sentinel result for the swr key.
                                    CachedResponse::from_value(json!(null))
                                }
                            })
                            .await;
                        let _ = fresh;
                    });
                }
                return cached.clone();
            }
        }

        let sf = self.single_flight.clone();
        let client = self.client.clone();
        let cache = self.cache.clone();
        let gl = gl.to_string();
        let key = cache_key.clone();
        let entry = sf
            .do_call(key, move || {
                let client = client.clone();
                let gl = gl.clone();
                let cache = cache.clone();
                async move {
                    let raw = match client.get_home(&gl).await {
                        Ok(v) => v,
                        Err(err) => {
                            // Error sentinel: callers map to a 500.
                            return CachedResponse::from_value(json!({ "__error__": err }));
                        }
                    };
                    let mapped = mappers::map_home_sections(&raw, "");
                    let entry = CachedResponse::from_value(mapped);
                    let mut cache = cache.lock().unwrap_or_else(|e| e.into_inner());
                    cache.set(
                        format!("home:{}:", gl),
                        entry.clone(),
                        Duration::from_millis(1_800_000), // 30 min SWR TTL
                    );
                    entry
                }
            })
            .await;
        (*entry).clone()
    }

    pub async fn search_songs(&self, query: &str, gl: &str, signal: Option<CancelToken>) -> CachedResponse {
        if query.trim().is_empty() {
            return CachedResponse::from_value(Value::Array(Vec::new()));
        }
        let clean_query = query.trim().to_lowercase();
        let cache_key = format!("search:{}:{}:", clean_query, gl);

        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                return cached.clone();
            }
        }

        let sf = self.single_flight.clone();
        let client = self.client.clone();
        let cache = self.cache.clone();
        let q = clean_query.clone();
        let gl2 = gl.to_string();
        let key = cache_key.clone();
        let cancel = signal.unwrap_or_default();
        let entry = sf
            .do_call(key, move || {
                let client = client.clone();
                let q = q.clone();
                let gl = gl2.clone();
                let cache = cache.clone();
                let cancel = cancel.clone();
                async move {
                    if cancel.is_cancelled() {
                        return CachedResponse::from_value(json!({ "__error__": "aborted" }));
                    }
                    let raw = match client.search_songs(&q, &gl).await {
                        Ok(v) => v,
                        Err(err) => {
                            return CachedResponse::from_value(json!({ "__error__": err }));
                        }
                    };
                    let mapped = mappers::map_search_results(&raw, "");
                    let entry = CachedResponse::from_value(mapped);
                    let mut cache = cache.lock().unwrap_or_else(|e| e.into_inner());
                    cache.set(
                        format!("search:{}:{}:", q, gl),
                        entry.clone(),
                        Duration::from_millis(600_000), // 10 min TTL
                    );
                    entry
                }
            })
            .await;
        (*entry).clone()
    }

    pub async fn get_next(
        &self,
        video_id: Option<&str>,
        playlist_id: Option<&str>,
        continuation: Option<&str>,
        gl: &str,
    ) -> CachedResponse {
        let resolved_playlist_id = playlist_id
            .map(String::from)
            .or_else(|| video_id.map(|v| format!("RDAMVM{}", v)));

        let cache_key = if let Some(cont) = continuation {
            format!("next:cont:{}:", cont)
        } else {
            format!(
                "next:root:{}:{}:{}:",
                video_id.unwrap_or(""),
                resolved_playlist_id.as_deref().unwrap_or(""),
                gl
            )
        };

        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                return cached.clone();
            }
        }

        let sf = self.single_flight.clone();
        let client = self.client.clone();
        let cache = self.cache.clone();
        let vid = video_id.map(String::from);
        let pid = resolved_playlist_id;
        let cont = continuation.map(String::from);
        let gl2 = gl.to_string();
        let key = cache_key.clone();
        let entry = sf
            .do_call(key, move || {
                let client = client.clone();
                let cache = cache.clone();
                let vid = vid.clone();
                let pid = pid.clone();
                let cont = cont.clone();
                let gl = gl2.clone();
                async move {
                    let raw = match client
                        .get_next(vid.as_deref(), pid.as_deref(), cont.as_deref(), &gl)
                        .await
                    {
                        Ok(v) => v,
                        Err(err) => {
                            return CachedResponse::from_value(json!({ "__error__": err }));
                        }
                    };
                    let is_cont = cont.is_some();
                    let mapped = mappers::map_next_queue(&raw, is_cont, "");
                    let entry = CachedResponse::from_value(mapped);
                    let ttl = if is_cont { 600_000 } else { 300_000 };
                    let mut cache = cache.lock().unwrap_or_else(|e| e.into_inner());
                    let k = if let Some(c) = cont.as_deref() {
                        format!("next:cont:{}:", c)
                    } else {
                        format!(
                            "next:root:{}:{}:{}:",
                            vid.as_deref().unwrap_or(""),
                            pid.as_deref().unwrap_or(""),
                            gl
                        )
                    };
                    cache.set(k, entry.clone(), Duration::from_millis(ttl));
                    entry
                }
            })
            .await;
        (*entry).clone()
    }

    pub async fn browse(&self, browse_id: &str, gl: &str) -> Result<CachedResponse, String> {
        if browse_id.is_empty() {
            return Err("browseId required".to_string());
        }
        let cache_key = format!("browse:{}:{}:", browse_id, gl);
        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                return Ok(cached.clone());
            }
        }

        let sf = self.single_flight.clone();
        let client = self.client.clone();
        let cache = self.cache.clone();
        let bid = browse_id.to_string();
        let gl2 = gl.to_string();
        let key = cache_key.clone();
        let entry = sf
            .do_call(key, move || {
                let client = client.clone();
                let cache = cache.clone();
                let bid = bid.clone();
                let gl = gl2.clone();
                async move {
                    let raw = match client.browse(&bid, &gl).await {
                        Ok(v) => v,
                        Err(err) => {
                            return CachedResponse::from_value(json!({ "__error__": err }));
                        }
                    };
                    let mapped = mappers::map_browse_result(&raw, &bid, "");
                    let entry = CachedResponse::from_value(mapped);
                    let mut cache = cache.lock().unwrap_or_else(|e| e.into_inner());
                    cache.set(
                        format!("browse:{}:{}:", bid, gl),
                        entry.clone(),
                        Duration::from_millis(900_000), // 15 min TTL
                    );
                    entry
                }
            })
            .await;
        Ok((*entry).clone())
    }

    pub async fn get_suggestions(&self, query: &str) -> Vec<String> {
        if query.trim().is_empty() {
            return Vec::new();
        }
        let cache_key = format!("suggest:{}", query.trim().to_lowercase());
        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = cache.get(&cache_key) {
                if let Some(list) = cached.data.as_array() {
                    return list
                        .iter()
                        .filter_map(|v| v.as_str().map(String::from))
                        .collect();
                }
            }
        }

        let sf = self.suggest_single_flight.clone();
        let client = self.client.clone();
        let cache = self.cache.clone();
        let q = query.to_string();
        let key = cache_key.clone();
        let list = sf
            .do_call(key, move || {
                let client = client.clone();
                let cache = cache.clone();
                let q = q.clone();
                async move {
                    let list = client.get_suggestions(&q).await;
                    let value = serde_json::Value::Array(
                        list.iter()
                            .map(|s| serde_json::Value::String(s.clone()))
                            .collect(),
                    );
                    let mut cache = cache.lock().unwrap_or_else(|e| e.into_inner());
                    cache.set(
                        format!("suggest:{}", q.trim().to_lowercase()),
                        CachedResponse::from_value(value),
                        Duration::from_millis(86_400_000), // 24h TTL
                    );
                    list
                }
            })
            .await;
        list.as_ref().clone()
    }

    /// P2: Debounced Top-1 Suggestion Pre-Warm with per-client cancellation
    /// and a strict concurrency cap of 2.
    pub fn prewarm_top_suggestion(&self, top_query: &str, client_ip: &str, gl: &str) {
        if top_query.is_empty() {
            return;
        }

        // 1. Abort the previous pending pre-warm for this client.
        {
            let mut controllers = self
                .suggest_warm_controllers
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if let Some(prev) = controllers.insert(client_ip.to_string(), CancelToken::new()) {
                prev.cancel();
            }
        }

        // 2. Strict concurrency cap of 2 to prevent upstream 429s.
        if self.active_suggest_warms.load(Ordering::SeqCst) >= 2 {
            return;
        }
        self.active_suggest_warms.fetch_add(1, Ordering::SeqCst);

        let service = self.clone();
        let top_query = top_query.to_string();
        let client_ip = client_ip.to_string();
        let gl = gl.to_string();
        tokio::spawn(async move {
            let controller = {
                let controllers = service
                    .suggest_warm_controllers
                    .lock()
                    .unwrap_or_else(|e| e.into_inner());
                controllers.get(&client_ip).cloned()
            };
            let signal = controller.unwrap_or_default();
            let _ = service.search_songs(&top_query, &gl, Some(signal)).await;
            service
                .active_suggest_warms
                .fetch_sub(1, Ordering::SeqCst);
            let mut controllers = service
                .suggest_warm_controllers
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            controllers.remove(&client_ip);
        });
    }

    pub async fn scrape_playlist(&self, url: &str) -> Result<Value, String> {
        self.playlist_scraper.scrape(url).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn empty_search_returns_empty_array() {
        let service = CatalogService::new();
        let res = service.search_songs("   ", "IN", None).await;
        assert!(res.data.as_array().unwrap().is_empty());
        assert_eq!(res.raw_buf, b"[]".to_vec());
    }

    #[tokio::test]
    async fn empty_suggestions() {
        let service = CatalogService::new();
        assert!(service.get_suggestions("").await.is_empty());
        assert!(service.get_suggestions("   ").await.is_empty());
    }

    #[tokio::test]
    async fn browse_requires_id() {
        let service = CatalogService::new();
        assert!(service.browse("", "IN").await.is_err());
    }

    #[test]
    fn cached_response_serializes() {
        let entry = CachedResponse::from_value(json!({ "items": [] }));
        assert_eq!(entry.raw_buf, br#"{"items":[]}"#.to_vec());
    }
}
