//! Port of `server/src/slices/stream/coalescer.js` — the L2 Upstream
//! Coalescer.
//!
//! * Multiple concurrent client requests for the same content window
//!   coalesce onto a single upstream leader fetch.
//! * Followers attach to the leader's first-block readiness without
//!   consuming an admission permit.
//! * Refcounted: when all listeners disconnect before the block is
//!   cached, the upstream fetch is aborted (mobile bandwidth / quota).

use std::collections::HashMap;
use std::future::Future;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, Weak};

use futures::future::Shared;
use futures::FutureExt;
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;

use super::admission::{AdmissionError, AsyncAdmission, Priority};
use super::cache::SparseBlockCache;
use super::{BLOCK_EMPTY, BLOCK_PRESENT, BLOCK_SIZE};
use super::StreamDescriptor;

type ReadyFuture = Shared<Pin<Box<dyn Future<Output = Result<(), CoalesceError>> + Send>>>;

#[derive(Debug, Clone)]
pub enum CoalesceError {
    Saturated,
    Timeout,
    Aborted,
    Upstream(String),
}

impl From<AdmissionError> for CoalesceError {
    fn from(e: AdmissionError) -> Self {
        match e {
            AdmissionError::Saturated => CoalesceError::Saturated,
            AdmissionError::Timeout => CoalesceError::Timeout,
            AdmissionError::Aborted => CoalesceError::Aborted,
        }
    }
}

struct CoalMetrics {
    total_leaders: AtomicU64,
    total_followers: AtomicU64,
    total_aborts: AtomicU64,
}

struct CoalescerInner {
    cache: Arc<SparseBlockCache>,
    admission: Arc<AsyncAdmission>,
    inflight: Mutex<HashMap<String, Arc<CoalEntry>>>,
    metrics: CoalMetrics,
}

/// L2 Upstream Coalescer.
pub struct StreamCoalescer {
    inner: Arc<CoalescerInner>,
}

struct CoalEntry {
    key: String,
    refcount: AtomicI64,
    cached: AtomicBool,
    /// Aborts the leader's admission wait + upstream fetch when all
    /// followers disconnect before the block is cached.
    cancel: CancellationToken,
    ready: ReadyFuture,
}

impl CoalEntry {
    fn ready(&self) -> ReadyFuture {
        self.ready.clone()
    }
}

/// The handle returned from `join()`: `ready` resolves once the target
/// block has landed in the cache. Drop releases the follower refcount.
pub struct CoalHandle {
    entry: Arc<CoalEntry>,
    coalescer: Weak<CoalescerInner>,
    pub is_leader: bool,
}

impl CoalHandle {
    pub async fn ready(&self) -> Result<(), CoalesceError> {
        self.entry.ready().await
    }
}

impl Drop for CoalHandle {
    fn drop(&mut self) {
        let n = self.entry.refcount.fetch_sub(1, Ordering::SeqCst) - 1;
        if n <= 0 && !self.entry.cached.load(Ordering::SeqCst) {
            if let Some(inner) = self.coalescer.upgrade() {
                inner.metrics.total_aborts.fetch_add(1, Ordering::Relaxed);
            }
            self.entry.cancel.cancel();
        }
    }
}

impl StreamCoalescer {
    pub fn new(cache: Arc<SparseBlockCache>, admission: Arc<AsyncAdmission>) -> Self {
        Self {
            inner: Arc::new(CoalescerInner {
                cache,
                admission,
                inflight: Mutex::new(HashMap::new()),
                metrics: CoalMetrics {
                    total_leaders: AtomicU64::new(0),
                    total_followers: AtomicU64::new(0),
                    total_aborts: AtomicU64::new(0),
                },
            }),
        }
    }

    /// Joins an inflight window or leads a new upstream fetch.
    pub fn join(
        &self,
        desc: &StreamDescriptor,
        start_block: u64,
        priority: Priority,
        client_ip: &str,
        _client_signal: &CancellationToken,
    ) -> CoalHandle {
        let key = format!("{}_{}_{}", desc.video_id, desc.itag, start_block);
        let mut inflight = self.inner.inflight.lock().unwrap();
        let (entry, is_leader) = match inflight.get(&key) {
            Some(existing) => {
                self.inner
                    .metrics
                    .total_followers
                    .fetch_add(1, Ordering::Relaxed);
                (existing.clone(), false)
            }
            None => {
                self.inner
                    .metrics
                    .total_leaders
                    .fetch_add(1, Ordering::Relaxed);
                let entry = self.lead(&key, desc, start_block, priority, client_ip);
                inflight.insert(key.clone(), entry.clone());
                (entry, true)
            }
        };
        drop(inflight);

        entry.refcount.fetch_add(1, Ordering::SeqCst);

        CoalHandle {
            entry,
            coalescer: Arc::downgrade(&self.inner),
            is_leader,
        }
    }

    fn lead(
        &self,
        key: &str,
        desc: &StreamDescriptor,
        start_block: u64,
        priority: Priority,
        client_ip: &str,
    ) -> Arc<CoalEntry> {
        let (ready_tx, ready_rx) = oneshot::channel::<Result<(), CoalesceError>>();
        let ready: ReadyFuture = async move {
            ready_rx
                .await
                .unwrap_or_else(|_| Err(CoalesceError::Aborted))
        }
        .boxed()
        .shared();

        let entry = Arc::new(CoalEntry {
            key: key.to_string(),
            refcount: AtomicI64::new(0),
            cached: AtomicBool::new(false),
            cancel: CancellationToken::new(),
            ready: ready.clone(),
        });

        let inner = self.inner.clone();
        let entry_for_task = entry.clone();
        let desc = desc.clone();
        let client_ip = client_ip.to_string();
        let cancel = entry.cancel.clone();
        tokio::spawn(async move {
            // L3: only the unique cold leader acquires an admission slot.
            let permit = match inner
                .admission
                .acquire(&client_ip, priority, &cancel)
                .await
            {
                Ok(permit) => permit,
                Err(err) => {
                    let _ = ready_tx.send(Err(err.into()));
                    // finally: remove from the inflight map.
                    inner.inflight.lock().unwrap().remove(&entry_for_task.key);
                    return;
                }
            };

            // Check whether the blocks are already present.
            let track_entry = inner.cache.get_entry(&desc);
            if track_entry.block_state(start_block as usize) == BLOCK_PRESENT {
                entry_for_task.cached.store(true, Ordering::SeqCst);
                let _ = ready_tx.send(Ok(()));
                inner.inflight.lock().unwrap().remove(&entry_for_task.key);
                return; // permit released on drop
            }

            // Start the upstream fetch window via the cache (4 blocks).
            let active_fetch = track_entry
                .get_active_fetch(start_block)
                .unwrap_or_else(|| track_entry.start_fetch_window(&desc, start_block, 4));

            // Hook abort propagation.
            {
                let fetch = active_fetch.clone();
                let cancel = cancel.clone();
                tokio::spawn(async move {
                    cancel.cancelled().await;
                    fetch.abort("All coalesced followers disconnected");
                });
            }

            // Wait for the first block watermark to be written to cache.
            let first_block_target = (start_block + 1) * BLOCK_SIZE;
            match active_fetch.wait_for(first_block_target, &cancel).await {
                Ok(()) => {
                    entry_for_task.cached.store(true, Ordering::SeqCst);
                    let _ = ready_tx.send(Ok(()));
                }
                Err(err) => {
                    if active_fetch.written_offset() > start_block * BLOCK_SIZE {
                        // Partial data arrived; we can start serving.
                        entry_for_task.cached.store(true, Ordering::SeqCst);
                        let _ = ready_tx.send(Ok(()));
                    } else {
                        let _ = ready_tx.send(Err(CoalesceError::Upstream(err)));
                    }
                }
            }

            // Await the fetch window completion (permit held until then).
            let _ = active_fetch.wait_for(u64::MAX, &cancel).await;

            // finally: release admission (permit drop) + map cleanup.
            drop(permit);
            inner.inflight.lock().unwrap().remove(&entry_for_task.key);
        });

        entry
    }

    /// Telemetry (port of `getMetrics()`).
    pub fn get_metrics(&self) -> CoalescerMetrics {
        let total_leaders = self.inner.metrics.total_leaders.load(Ordering::Relaxed);
        let total_followers = self.inner.metrics.total_followers.load(Ordering::Relaxed);
        let coalesce_ratio = if total_leaders > 0 {
            ((total_followers as f64 / total_leaders as f64) * 100.0).round() / 100.0
        } else {
            0.0
        };
        CoalescerMetrics {
            inflight_count: self.inner.inflight.lock().unwrap().len(),
            total_leaders,
            total_followers,
            total_aborts: self.inner.metrics.total_aborts.load(Ordering::Relaxed),
            coalesce_ratio,
        }
    }
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CoalescerMetrics {
    pub inflight_count: usize,
    pub total_leaders: u64,
    pub total_followers: u64,
    pub total_aborts: u64,
    pub coalesce_ratio: f64,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::stream::admission::Priority;

    fn make_cache() -> (tempfile::TempDir, Arc<SparseBlockCache>) {
        let tmp = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
        (tmp, cache)
    }

    fn desc_for(video_id: &str) -> StreamDescriptor {
        StreamDescriptor {
            video_id: video_id.to_string(),
            target_url: "https://rr.example.googlevideo.com/videoplayback".to_string(),
            itag: 251,
            mime_type: "audio/webm".to_string(),
            content_length: Some(BLOCK_SIZE * 4),
            duration_ms: 1000,
            title: "t".into(),
            artist: "a".into(),
            client: "TEST".into(),
            plane: "fast".into(),
            timing_ms: 1,
            expires_at: crate::util::epoch_ms() + 3_600_000,
            bitrate_bps: Some(160_000),
            is_sabr: false,
            cached: None,
            cached_at: None,
        }
    }

    #[tokio::test]
    async fn join_is_single_flight_for_same_block() {
        let (_tmp, cache) = make_cache();
        let admission = Arc::new(AsyncAdmission::new(8, 4));
        let coalescer = StreamCoalescer::new(cache.clone(), admission);
        let desc = desc_for("coal1");
        let tok = CancellationToken::new();

        // Pre-mark block 0 PRESENT so the leader resolves instantly.
        cache
            .get_entry(&desc)
            .set_block_states_for_test(vec![BLOCK_PRESENT, BLOCK_EMPTY, BLOCK_EMPTY, BLOCK_EMPTY]);

        let h1 = coalescer.join(&desc, 0, Priority::Playback, "1.1.1.1", &tok);
        assert!(h1.is_leader);
        let h2 = coalescer.join(&desc, 0, Priority::Seek, "2.2.2.2", &tok);
        assert!(!h2.is_leader);
        let h3 = coalescer.join(&desc, 0, Priority::Prefetch, "3.3.3.3", &tok);
        assert!(!h3.is_leader);

        h1.ready().await.expect("leader ready");
        h2.ready().await.expect("follower 1 ready");
        h3.ready().await.expect("follower 2 ready");

        let m = coalescer.get_metrics();
        assert_eq!(m.total_leaders, 1);
        assert_eq!(m.total_followers, 2);
        assert_eq!(m.total_aborts, 0);
    }

    #[tokio::test]
    async fn different_blocks_are_separate_flights() {
        let (_tmp, cache) = make_cache();
        let admission = Arc::new(AsyncAdmission::new(8, 4));
        let coalescer = StreamCoalescer::new(cache.clone(), admission);
        let desc = desc_for("coal2");
        let tok = CancellationToken::new();

        cache
            .get_entry(&desc)
            .set_block_states_for_test(vec![BLOCK_PRESENT; 4]);

        let h1 = coalescer.join(&desc, 0, Priority::Playback, "ip", &tok);
        let h2 = coalescer.join(&desc, 1, Priority::Playback, "ip", &tok);
        assert!(h1.is_leader);
        assert!(h2.is_leader);
        h1.ready().await.unwrap();
        h2.ready().await.unwrap();
        assert_eq!(coalescer.get_metrics().total_leaders, 2);
    }
}
