//! LRU cache with per-entry TTL. 1:1 port of `server/src/lib/cache.js`
//! (`LruCache`): touch-on-get refresh, evict-oldest on overflow, expired
//! entries removed lazily on read.

use std::collections::HashMap;
use std::time::{Duration, Instant};

#[derive(Debug)]
struct Entry<V> {
    value: V,
    expires_at: Instant,
}

#[derive(Debug)]
pub struct LruCache<V> {
    max_items: usize,
    default_ttl: Duration,
    map: HashMap<String, Entry<V>>,
    /// Insertion/last-access ordering (front = oldest).
    order: Vec<String>,
}

impl<V> LruCache<V> {
    pub fn new(max_items: usize, default_ttl: Duration) -> Self {
        Self {
            max_items: max_items.max(1),
            default_ttl,
            map: HashMap::new(),
            order: Vec::new(),
        }
    }

    pub fn get(&mut self, key: &str) -> Option<&V> {
        let expired = match self.map.get(key) {
            None => return None,
            Some(entry) => Instant::now() > entry.expires_at,
        };
        if expired {
            self.remove_key(key);
            return None;
        }
        // Refresh LRU position.
        if let Some(pos) = self.order.iter().position(|k| k == key) {
            let k = self.order.remove(pos);
            self.order.push(k);
        }
        self.map.get(key).map(|e| &e.value)
    }

    pub fn set(&mut self, key: impl Into<String>, value: V, ttl: Duration) {
        let key = key.into();
        if self.map.contains_key(&key) {
            self.remove_key(&key);
        } else if self.map.len() >= self.max_items {
            // Evict oldest (first key in ordering).
            if let Some(oldest) = self.order.first().cloned() {
                self.remove_key(&oldest);
            }
        }
        self.order.push(key.clone());
        self.map.insert(
            key,
            Entry {
                value,
                expires_at: Instant::now() + ttl,
            },
        );
    }

    pub fn has(&mut self, key: &str) -> bool {
        self.get(key).is_some()
    }

    pub fn delete(&mut self, key: &str) -> bool {
        self.remove_key(key)
    }

    pub fn clear(&mut self) {
        self.map.clear();
        self.order.clear();
    }

    pub fn len(&self) -> usize {
        self.map.len()
    }

    pub fn is_empty(&self) -> bool {
        self.map.is_empty()
    }

    fn remove_key(&mut self, key: &str) -> bool {
        let existed = self.map.remove(key).is_some();
        if let Some(pos) = self.order.iter().position(|k| k == key) {
            self.order.remove(pos);
        }
        existed
    }
}

impl<V> Default for LruCache<V> {
    fn default() -> Self {
        Self::new(500, Duration::from_secs(300))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn lru_get_set_roundtrip() {
        let mut cache: LruCache<u32> = LruCache::new(10, Duration::from_secs(60));
        cache.set("a", 1, Duration::from_secs(60));
        assert_eq!(cache.get("a"), Some(&1));
        assert_eq!(cache.get("missing"), None);
    }

    #[tokio::test]
    async fn lru_ttl_expiry() {
        let mut cache: LruCache<u32> = LruCache::new(10, Duration::from_secs(60));
        cache.set("a", 1, Duration::from_millis(20));
        assert_eq!(cache.get("a"), Some(&1));
        tokio::time::sleep(Duration::from_millis(40)).await;
        assert_eq!(cache.get("a"), None);
        assert_eq!(cache.len(), 0); // removed lazily
    }

    #[tokio::test]
    async fn lru_evicts_oldest_on_overflow() {
        let mut cache: LruCache<u32> = LruCache::new(2, Duration::from_secs(60));
        cache.set("a", 1, Duration::from_secs(60));
        cache.set("b", 2, Duration::from_secs(60));
        // Touch "a" so "b" becomes the LRU entry.
        assert_eq!(cache.get("a"), Some(&1));
        cache.set("c", 3, Duration::from_secs(60));
        assert_eq!(cache.get("b"), None);
        assert_eq!(cache.get("a"), Some(&1));
        assert_eq!(cache.get("c"), Some(&3));
        assert_eq!(cache.len(), 2);
    }

    #[tokio::test]
    async fn lru_delete_and_clear() {
        let mut cache: LruCache<u32> = LruCache::new(10, Duration::from_secs(60));
        cache.set("a", 1, Duration::from_secs(60));
        assert!(cache.delete("a"));
        assert!(!cache.delete("a"));
        cache.set("b", 2, Duration::from_secs(60));
        cache.clear();
        assert_eq!(cache.len(), 0);
    }
}
