//! The stream vertical slice (port of `server/src/slices/stream/`).
//!
//! Four-layer pipeline (mirrors `comm12.md` and the Node implementation):
//!
//! 1. **L1 `cache`** — `SparseBlockCache`: 256 KiB disk-backed blocks.
//!    Cache hits consume zero admission permits and serve `<= 256 KiB`
//!    directly.
//! 2. **L2 `coalescer`** — single-flight deduplication for cold misses.
//! 3. **L3 `admission`** — priority-queued semaphore
//!    (playback > seek > segment > prefetch; global + per-IP caps).
//! 4. **L4 per-client streaming** — independent range readers +
//!    `pacer` (token bucket) + `watchdog` (throttle eviction).

pub mod admission;
pub mod cache;
pub mod coalescer;
pub mod gateway;
pub mod health;
pub mod pacer;
pub mod prefetch;
pub mod resolver;
pub mod routes;
pub mod sabr;
pub mod store;
pub mod stream_watch;
pub mod watchdog;

pub const BLOCK_SIZE: u64 = 256 * 1024;
pub const BLOCK_SHIFT: u64 = 18;

pub const BLOCK_EMPTY: u8 = 0;
pub const BLOCK_FETCHING: u8 = 1;
pub const BLOCK_PRESENT: u8 = 2;

/// Resolved audio descriptor (port of the object built by
/// `StreamResolver._buildAndStoreDescriptor`).
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StreamDescriptor {
    pub video_id: String,
    pub target_url: String,
    pub itag: u32,
    pub mime_type: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub content_length: Option<u64>,
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    pub client: String,
    pub plane: String,
    pub timing_ms: u64,
    /// Epoch-milliseconds expiry (from the upstream `expire` URL param).
    pub expires_at: i64,
    /// Internal (pacer input); never serialized — Node descriptors
    /// carried no bitrate field.
    #[serde(skip)]
    pub bitrate_bps: Option<u64>,
    #[serde(default)]
    pub is_sabr: bool,
    /// Present only on SQLite-store hits (parity with Node store rows).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cached: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cached_at: Option<i64>,
}

impl StreamDescriptor {
    pub fn cache_key(&self) -> String {
        format!("{}_{}", self.video_id, self.itag)
    }
}
