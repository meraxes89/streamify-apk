//! L2 Upstream Coalescer (comm12.md). 1:1 port of
//! `server/src/slices/stream/coalescer.js`.
//!
//! - Multiple concurrent client requests for the same content window
//!   coalesce onto a single upstream leader fetch.
//! - Followers attach to the leader's first-block readiness without
//!   consuming an admission permit.
//! - Refcounted: when all listeners disconnect before the block is cached,
//!   the upstream fetch is aborted (mobile bandwidth / quota preservation).

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use tokio::sync::watch;

use crate::stream::admission::{AdmissionError, AsyncAdmission, Priority};
use crate::stream::cache::SparseBlockCache;
use crate::stream::cache_entry::{ActiveFetch, BLOCK_SIZE};
use crate::stream::resolver::Descriptor;
use crate::util::CancelToken;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CoalPhase {
    Pending,
    Ready,
    Failed(String),
}

#[derive(Debug, Clone)]
struct CoalPhaseHolder {
    phase: CoalPhase,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CoalescerError {
    Saturated,
    Timeout,
    Abort,
    Upstream(String),
}

impl From<AdmissionError> for CoalescerError {
    fn from(err: AdmissionError) -> Self {
        match err {
            AdmissionError::Saturated => CoalescerError::Saturated,
            AdmissionError::Timeout => CoalescerError::Timeout,
            AdmissionError::Abort => CoalescerError::Abort,
        }
    }
}

impl CoalescerError {
    pub fn message(&self) -> String {
        match self {
            CoalescerError::Saturated => "Upstream admission queue saturated".into(),
            CoalescerError::Timeout => "Gateway timeout waiting for upstream admission".into(),
            CoalescerError::Abort => "Aborted".into(),
            CoalescerError::Upstream(m) => m.clone(),
        }
    }
}

struct CoalescerMetrics {
    total_leaders: AtomicU64,
    total_followers: AtomicU64,
    total_aborts: AtomicU64,
}

pub struct CoalEntry {
    pub key: String,
    refcount: AtomicI64,
    cached: AtomicBool,
    /// Cancels the leader task (admission acquire + fetch window abort).
    leader_cancel: CancelToken,
    phase_tx: watch::Sender<Arc<CoalPhaseHolder>>,
    /// Set when the leader's fetch window is fully done, not at first-block Ready.
    settled: AtomicBool,
}

impl CoalEntry {
    pub fn is_cached(&self) -> bool {
        self.cached.load(Ordering::SeqCst)
    }

    fn subscribe(&self) -> watch::Receiver<Arc<CoalPhaseHolder>> {
        self.phase_tx.subscribe()
    }

    fn resolve_ready(&self) {
        self.cached.store(true, Ordering::SeqCst);
        let _ = self
            .phase_tx
            .send(Arc::new(CoalPhaseHolder { phase: CoalPhase::Ready }));
    }

    fn reject(&self, msg: String) {
        let _ = self
            .phase_tx
            .send(Arc::new(CoalPhaseHolder {
                phase: CoalPhase::Failed(msg),
            }));
    }

    /// Follower-facing wait: resolves when the first block lands in cache
    /// (Ready), or propagates the leader failure.
    pub async fn ready(&self) -> Result<(), CoalescerError> {
        let mut rx = self.subscribe();
        loop {
            let phase = rx.borrow().phase.clone();
            match phase {
                CoalPhase::Ready => return Ok(()),
                CoalPhase::Failed(msg) => return Err(CoalescerError::Upstream(msg)),
                CoalPhase::Pending => {}
            }
            if rx.changed().await.is_err() {
                return Err(CoalescerError::Upstream(
                    "coalesced leader dropped".to_string(),
                ));
            }
        }
    }

    /// Resolves when this entry reaches a terminal phase (Ready or Failed).
    pub async fn wait_terminal(&self) -> CoalPhase {
        let mut rx = self.subscribe();
        loop {
            let phase = rx.borrow().phase.clone();
            match phase {
                CoalPhase::Pending => {}
                other => return other,
            }
            if rx.changed().await.is_err() {
                return CoalPhase::Failed("phase channel closed".into());
            }
        }
    }

    fn mark_settled(&self) {
        self.settled.store(true, Ordering::SeqCst);
    }

    /// Cleanup waits for full fetch completion; Ready alone is too early.
    async fn wait_settled_flag(&self) {
        while !self.settled.load(Ordering::SeqCst) {
            tokio::time::sleep(Duration::from_millis(25)).await;
        }
    }

    /// Leader-side: wait for the whole fetch window to settle (25 ms poll
    /// fallback mirrors the Node checkDone loop).
    async fn wait_settled(&self, fetch: &ActiveFetch, cancel: &CancelToken) {
        loop {
            if fetch.is_done() {
                return;
            }
            if cancel.is_cancelled() {
                return;
            }
            tokio::select! {
                _ = fetch.settled() => return,
                _ = cancel.cancelled() => return,
                _ = tokio::time::sleep(Duration::from_millis(25)) => {
                    // Poll fallback (Node 25 ms checkDone loop).
                }
            }
        }
    }
}

pub struct StreamCoalescer {
    cache: Arc<SparseBlockCache>,
    admission: Arc<AsyncAdmission>,
    inflight: Arc<Mutex<HashMap<String, Arc<CoalEntry>>>>,
    metrics: Arc<CoalescerMetrics>,
}

impl StreamCoalescer {
    pub fn new(cache: Arc<SparseBlockCache>, admission: Arc<AsyncAdmission>) -> Arc<Self> {
        Arc::new(Self {
            cache,
            admission,
            inflight: Arc::new(Mutex::new(HashMap::new())),
            metrics: Arc::new(CoalescerMetrics {
                total_leaders: AtomicU64::new(0),
                total_followers: AtomicU64::new(0),
                total_aborts: AtomicU64::new(0),
            }),
        })
    }

    /// Joins an inflight window or leads a new upstream fetch.
    ///
    /// Returns the entry (await `.ready()` for first-block readiness) and a
    /// guard that decrements the follower refcount on drop.
    pub fn join(
        &self,
        desc: &Descriptor,
        start_block: u64,
        priority: Priority,
        client_ip: &str,
        signal: CancelToken,
    ) -> (Arc<CoalEntry>, FollowerGuard) {
        let key = format!("{}_{}_{}", desc.video_id, desc.itag, start_block);

        let entry = {
            let mut inflight = self.inflight.lock().unwrap_or_else(|e| e.into_inner());
            match inflight.get(&key) {
                Some(existing) => {
                    self.metrics.total_followers.fetch_add(1, Ordering::SeqCst);
                    existing.clone()
                }
                None => {
                    self.metrics.total_leaders.fetch_add(1, Ordering::SeqCst);
                    let entry =
                        self.spawn_leader(key.clone(), desc, start_block, priority, client_ip);
                    inflight.insert(key, entry.clone());
                    entry
                }
            }
        };

        entry.refcount.fetch_add(1, Ordering::SeqCst);

        let guard = FollowerGuard {
            entry: entry.clone(),
            metrics: self.metrics.clone(),
        };

        // Refcount is decremented only by FollowerGuard::drop. A second
        // decrement from a signal watcher double-counted aborts and could
        // cancel a leader while another follower was still waiting.
        let _ = signal;

        (entry, guard)
    }

    fn spawn_leader(
        &self,
        key: String,
        desc: &Descriptor,
        start_block: u64,
        priority: Priority,
        client_ip: &str,
    ) -> Arc<CoalEntry> {
        let client_ip = client_ip.to_string();
        let (phase_tx, _phase_rx) = watch::channel(Arc::new(CoalPhaseHolder {
            phase: CoalPhase::Pending,
        }));
        let entry = Arc::new(CoalEntry {
            key,
            refcount: AtomicI64::new(0),
            cached: AtomicBool::new(false),
            leader_cancel: CancelToken::new(),
            phase_tx,
            settled: AtomicBool::new(false),
        });

        // Cleanup: keep the inflight key until the whole fetch window is
        // done, otherwise a second client can become a second leader and
        // acquire another admission permit while the first is still fetching.
        {
            let inflight = self.inflight.clone();
            let key = entry.key.clone();
            let entry_c = entry.clone();
            tokio::spawn(async move {
                entry_c.wait_settled_flag().await;
                inflight
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(&key);
            });
        }

        let cache = self.cache.clone();
        let admission = self.admission.clone();
        let desc = desc.clone();
        let leader_cancel = entry.leader_cancel.clone();
        let entry2 = entry.clone();

        tokio::spawn(async move {
            // Marks the entry settled on every exit path, including errors
            // and cancellation, so the inflight key is always released.
            let _settled_guard = SettledGuard(entry2.clone());
            // L3: only the unique cold leader acquires an admission slot.
            let release = match admission
                .acquire(&client_ip, priority, leader_cancel.clone())
                .await
            {
                Ok(r) => r,
                Err(err) => {
                    entry2.reject(err.to_string());
                    return;
                }
            };

            // Check if the track entry already has the start block present.
            let track_entry = cache.get_entry(&desc);
            if track_entry.block_state_at(start_block) == crate::stream::cache_entry::BLOCK_PRESENT
            {
                entry2.resolve_ready();
                drop(release);
                return;
            }

            // Start (or join) the upstream fetch window via the cache.
            let existing = {
                let fetches = track_entry
                    .active_fetches
                    .lock()
                    .unwrap_or_else(|e| e.into_inner());
                fetches.get(&start_block).cloned()
            };
            let active_fetch = match existing {
                Some(f) => f,
                None => track_entry.start_fetch_window(&desc, start_block, 4),
            };

            // Hook abort propagation from leader cancellation.
            {
                let fetch_cancel = active_fetch.cancel.clone();
                let lc = leader_cancel.clone();
                tokio::spawn(async move {
                    lc.cancelled().await;
                    fetch_cancel.cancel();
                });
            }

            // Wait for the first block watermark to be written to cache.
            let first_block_target = (start_block + 1) * BLOCK_SIZE;
            match active_fetch
                .wait_for(first_block_target, &leader_cancel)
                .await
            {
                Ok(()) => {
                    entry2.resolve_ready();
                }
                Err(err) => {
                    // Partial data is not enough: serving it would truncate
                    // the client's advertised Content-Length.
                    entry2.reject(err.to_string());
                }
            }

            // Await the fetch window completion: the leader holds the
            // admission permit for the whole window (Node leader semantics).
            entry2.wait_settled(&active_fetch, &leader_cancel).await;

            drop(release);
        });

        entry
    }

    pub fn get_metrics(&self) -> serde_json::Value {
        let inflight_len = self.inflight.lock().unwrap_or_else(|e| e.into_inner()).len();
        let leaders = self.metrics.total_leaders.load(Ordering::SeqCst);
        let followers = self.metrics.total_followers.load(Ordering::SeqCst);
        serde_json::json!({
            "inflightCount": inflight_len,
            "totalLeaders": leaders,
            "totalFollowers": followers,
            "totalAborts": self.metrics.total_aborts.load(Ordering::SeqCst),
            "coalesceRatio": if leaders > 0 {
                crate::util::round2(followers as f64 / leaders as f64)
            } else {
                0.0
            },
        })
    }
}

/// Marks the coalesced entry as settled when the leader task exits.
struct SettledGuard(Arc<CoalEntry>);

impl Drop for SettledGuard {
    fn drop(&mut self) {
        self.0.mark_settled();
    }
}

/// Decrements the follower refcount when dropped (client disconnect or
/// handler completion).
pub struct FollowerGuard {
    entry: Arc<CoalEntry>,
    metrics: Arc<CoalescerMetrics>,
}

impl Drop for FollowerGuard {
    fn drop(&mut self) {
        let rc = self.entry.refcount.fetch_sub(1, Ordering::SeqCst) - 1;
        if rc <= 0 && !self.entry.is_cached() {
            self.metrics.total_aborts.fetch_add(1, Ordering::SeqCst);
            self.entry.leader_cancel.cancel();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Structural compile checks for the error mapping.
    #[test]
    fn error_mapping() {
        let e: CoalescerError = AdmissionError::Saturated.into();
        assert_eq!(e, CoalescerError::Saturated);
        assert_eq!(e.message(), "Upstream admission queue saturated");
        let e2: CoalescerError = AdmissionError::Timeout.into();
        assert_eq!(e2.message(), "Gateway timeout waiting for upstream admission");
    }

    #[test]
    fn metrics_shape() {
        let cache = SparseBlockCache::new(tempfile::tempdir().unwrap(), 512);
        let admission = AsyncAdmission::new(6, 4, 64, Duration::from_secs(8), 2);
        let coalescer = StreamCoalescer::new(cache, admission);
        let m = coalescer.get_metrics();
        assert_eq!(m["inflightCount"], serde_json::json!(0));
        assert_eq!(m["totalLeaders"], serde_json::json!(0));
        assert_eq!(m["coalesceRatio"], serde_json::json!(0.0));
    }
}
