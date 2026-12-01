//! Port of `server/src/lib/cache.js` (LruCache) and
//! `server/src/lib/single-flight.js` (SingleFlight).

use indexmap::IndexMap;
use std::collections::HashMap;
use std::future::Future;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use futures::future::{BoxFuture, Shared};
use futures::FutureExt;

/// Lightweight bounded LRU cache with TTL support.
///
/// Mirrors `LruCache` semantics: `get` refreshes recency, expired entries
/// return `None` (and are dropped), `set` evicts the oldest entry when the
/// item cap is reached.
pub struct LruCache<T> {
    inner: Mutex<LruInner<T>>,
}

struct LruInner<T> {
    max_items: usize,
    default_ttl: Duration,
    // IndexMap preserves insertion order; most-recent is moved to the back.
    map: IndexMap<String, (T, Instant /* expires_at */)>,
}

impl<T> LruCache<T> {
    pub fn new(max_items: usize, default_ttl: Duration) -> Self {
        Self {
            inner: Mutex::new(LruInner {
                max_items: max_items.max(1),
                default_ttl,
                map: IndexMap::new(),
            }),
        }
    }

    pub fn get(&self, key: &str) -> Option<T>
    where
        T: Clone,
    {
        let mut guard = self.inner.lock().unwrap();
        let idx = guard.map.get_index_of(key)?;
        {
            let (_, (value, expires_at)) = guard.map.get_index(idx).unwrap();
            if Instant::now() > *expires_at {
                guard.map.shift_remove_index(idx);
                return None;
            }
        }
        let (_, (value, _)) = guard.map.get_index(idx).unwrap();
        let value = value.clone();
        // Refresh LRU position (move to the back, order-preserving).
        let len = guard.map.len();
        guard.map.move_index(idx, len - 1);
        Some(value)
    }

    pub fn set(&self, key: &str, value: T, ttl: Duration) {
        let mut guard = self.inner.lock().unwrap();
        if guard.map.shift_remove(key).is_none() && guard.map.len() >= guard.max_items {
            // Evict oldest (front of the map).
            guard.map.shift_remove_index(0);
        }
        guard
            .map
            .insert(key.to_string(), (value, Instant::now() + ttl));
    }

    pub fn delete(&self, key: &str) -> bool {
        self.inner.lock().unwrap().map.shift_remove(key).is_some()
    }

    pub fn clear(&self) {
        self.inner.lock().unwrap().map.clear();
    }

    pub fn size(&self) -> usize {
        self.inner.lock().unwrap().map.len()
    }
}

impl<T> Default for LruCache<T> {
    fn default() -> Self {
        Self::new(500, Duration::from_secs(300))
    }
}

type SharedMap<T> = Arc<Mutex<HashMap<String, Shared<BoxFuture<'static, T>>>>>;

/// Single-flight request coalescer.
///
/// Duplicate concurrent calls for the same key share a single execution —
/// including its error — exactly like the Node `SingleFlight` (the stored
/// future is `futures::future::Shared`, every joiner gets a clone of the
/// result and the map entry is removed once the leader completes).
pub struct SingleFlight<T> {
    inflight: SharedMap<T>,
}

impl<T> Clone for SingleFlight<T> {
    fn clone(&self) -> Self {
        Self {
            inflight: self.inflight.clone(),
        }
    }
}

impl<T> Default for SingleFlight<T> {
    fn default() -> Self {
        Self {
            inflight: Arc::new(Mutex::new(HashMap::new())),
        }
    }
}

impl<T> SingleFlight<T>
where
    T: Clone + Send + Sync + 'static,
{
    pub fn new() -> Self {
        Self::default()
    }

    pub async fn call<F>(&self, key: &str, f: F) -> T
    where
        F: Future<Output = T> + Send + 'static,
    {
        // The guard must never share a scope with an await point (the
        // async fn's future has to be `Send`), so the shared future is
        // selected inside this block and the ONLY await is outside it.
        let shared: Shared<BoxFuture<'static, T>> = {
            let mut guard = self.inflight.lock().unwrap();
            if let Some(existing) = guard.get(key) {
                existing.clone()
            } else {
                let map = self.inflight.clone();
                let key_owned = key.to_string();
                let wrapped = async move {
                    let out = f.await;
                    // finally: remove the in-flight entry.
                    if let Ok(mut m) = map.try_lock() {
                        m.remove(&key_owned);
                    }
                    out
                }
                .boxed()
                .shared();
                guard.insert(key.to_string(), wrapped.clone());
                wrapped
            }
        };
        shared.await
    }

    pub fn size(&self) -> usize {
        self.inflight.lock().unwrap().len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn lru_evicts_oldest_and_respects_ttl() {
        let cache: LruCache<u32> = LruCache::new(2, Duration::from_secs(100));
        cache.set("a", 1, Duration::from_secs(100));
        cache.set("b", 2, Duration::from_secs(100));
        assert_eq!(cache.get("a"), Some(1)); // refresh a
        cache.set("c", 3, Duration::from_secs(100)); // evicts b
        assert_eq!(cache.get("b"), None);
        assert_eq!(cache.get("a"), Some(1));
        assert_eq!(cache.get("c"), Some(3));
        assert_eq!(cache.size(), 2);
    }

    #[tokio::test]
    async fn lru_ttl_expiry() {
        let cache: LruCache<u32> = LruCache::new(4, Duration::from_secs(100));
        cache.set("x", 9, Duration::from_millis(0));
        assert_eq!(cache.get("x"), None);
    }

    #[tokio::test]
    async fn single_flight_coalesces() {
        let sf: SingleFlight<Arc<u32>> = SingleFlight::new();
        let counter = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let mut handles = Vec::new();
        for _ in 0..8 {
            let sf = sf.clone_inflight_hack();
            let counter = counter.clone();
            handles.push(tokio::spawn(async move {
                sf.call("k", async move {
                    counter.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    tokio::time::sleep(std::time::Duration::from_millis(50)).await;
                    Arc::new(7u32)
                })
                .await
            }));
        }
        for h in handles {
            assert_eq!(*h.await.unwrap(), 7);
        }
        assert_eq!(counter.load(std::sync::atomic::Ordering::SeqCst), 1);
        assert_eq!(sf.size(), 0);
    }

    // Small helper so the test can share the underlying map across tasks.
    trait CloneInflight {
        fn clone_inflight_hack(&self) -> SingleFlight<Arc<u32>>;
    }
    impl CloneInflight for SingleFlight<Arc<u32>> {
        fn clone_inflight_hack(&self) -> SingleFlight<Arc<u32>> {
            Self {
                inflight: self.inflight.clone(),
            }
        }
    }
}
