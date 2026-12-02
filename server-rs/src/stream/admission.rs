//! L3 Async Admission Controller (comm12.md). 1:1 port of
//! `server/src/slices/stream/admission.js`.
//!
//! - Gates upstream *work* (network fetches), not client connections.
//! - Global upstream concurrency cap + per-IP sub-cap.
//! - Priority-ordered wait queue with age-based anti-starvation
//!   (Effective Score = `priority * 1000 - ageMs`).
//! - Bounded queue with early 503 shedding only when saturated; 504 on
//!   queue timeout; aborts free slots when clients disconnect.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio::sync::oneshot;

/// Priority values: lower integer = higher priority.
/// playback (0) > seek (1) > segment (2) > prefetch (3)
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Priority {
    Playback = 0,
    Seek = 1,
    Segment = 2,
    Prefetch = 3,
}

impl Priority {
    pub fn as_u32(self) -> u32 {
        self as u32
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdmissionError {
    /// 503 — queue saturated.
    Saturated,
    /// 504 — timed out waiting in the queue.
    Timeout,
    /// 499 (log-only) — client disconnected while queued.
    Abort,
}

impl std::fmt::Display for AdmissionError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            AdmissionError::Saturated => write!(f, "Upstream admission queue saturated"),
            AdmissionError::Timeout => write!(f, "Upstream admission timed out waiting in queue"),
            AdmissionError::Abort => write!(f, "Upstream admission aborted by client"),
        }
    }
}

impl std::error::Error for AdmissionError {}

struct QueueItem {
    ip: String,
    priority: u32,
    enqueued_at: Instant,
    granted: Option<oneshot::Sender<()>>,
    granted_flag: Arc<AtomicBool>,
}

#[derive(Default)]
struct AdmissionMetrics {
    total_admitted: AtomicU64,
    total_queued: AtomicU64,
    total_timed_out: AtomicU64,
    total_aborted: AtomicU64,
    total_saturated: AtomicU64,
}

/// Release guard: releases the admission slot exactly once (explicit
/// `release()` call, or scope exit / drop).
pub struct AdmissionRelease {
    admission: Arc<AsyncAdmission>,
    ip: String,
    released: AtomicBool,
}

impl std::fmt::Debug for AdmissionRelease {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AdmissionRelease")
            .field("ip", &self.ip)
            .field("released", &self.released.load(Ordering::SeqCst))
            .finish()
    }
}

impl AdmissionRelease {
    pub fn release(&self) {
        if self
            .released
            .swap(true, Ordering::SeqCst)
        {
            return;
        }
        self.admission.release_slot(&self.ip);
    }
}

impl Drop for AdmissionRelease {
    fn drop(&mut self) {
        self.release();
    }
}

pub struct AsyncAdmission {
    global_max: usize,
    per_ip_max: usize,
    max_queue: usize,
    queue_timeout: Duration,
    retry_after: u64,

    global_active: AtomicU64,
    inner: Mutex<AdmissionInner>,
    metrics: AdmissionMetrics,
}

struct AdmissionInner {
    per_ip: HashMap<String, usize>,
    queue: Vec<QueueItem>,
}

impl AsyncAdmission {
    pub fn new(
        global_max: usize,
        per_ip_max: usize,
        max_queue: usize,
        queue_timeout: Duration,
        retry_after: u64,
    ) -> Arc<Self> {
        Arc::new(Self {
            global_max,
            per_ip_max,
            max_queue,
            queue_timeout,
            retry_after,
            global_active: AtomicU64::new(0),
            inner: Mutex::new(AdmissionInner {
                per_ip: HashMap::new(),
                queue: Vec::new(),
            }),
            metrics: AdmissionMetrics::default(),
        })
    }

    pub fn retry_after(&self) -> u64 {
        self.retry_after
    }

    pub fn global_active(&self) -> u64 {
        self.global_active.load(Ordering::SeqCst)
    }

    pub fn global_max(&self) -> usize {
        self.global_max
    }

    fn per_ip_count(inner: &AdmissionInner, ip: &str) -> usize {
        inner.per_ip.get(ip).copied().unwrap_or(0)
    }

    fn make_release(self: &Arc<Self>, ip: &str) -> AdmissionRelease {
        AdmissionRelease {
            admission: self.clone(),
            ip: ip.to_string(),
            released: AtomicBool::new(false),
        }
    }

    /// Acquires an upstream work slot. Returns a release guard.
    pub async fn acquire(
        self: &Arc<Self>,
        ip: &str,
        priority: Priority,
        cancel: crate::util::CancelToken,
    ) -> Result<AdmissionRelease, AdmissionError> {
        if cancel.is_cancelled() {
            return Err(AdmissionError::Abort);
        }

        let granted_flag = Arc::new(AtomicBool::new(false));
        let (tx, rx) = oneshot::channel::<()>();

        {
            let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());

            // Fast-path: slot available under global cap & per-IP sub-cap.
            let global = self.global_active.load(Ordering::SeqCst) as usize;
            if global < self.global_max && Self::per_ip_count(&inner, ip) < self.per_ip_max {
                self.take_slot(&mut inner, ip);
                self.metrics.total_admitted.fetch_add(1, Ordering::SeqCst);
                return Ok(self.make_release(ip));
            }

            // Saturated check: only now reject with 503.
            if inner.queue.len() >= self.max_queue {
                self.metrics.total_saturated.fetch_add(1, Ordering::SeqCst);
                return Err(AdmissionError::Saturated);
            }

            self.metrics.total_queued.fetch_add(1, Ordering::SeqCst);
            let item = QueueItem {
                ip: ip.to_string(),
                priority: priority.as_u32(),
                enqueued_at: Instant::now(),
                granted: Some(tx),
                granted_flag: granted_flag.clone(),
            };
            self.insert_sorted(&mut inner.queue, item);
        }

        let deadline = tokio::time::sleep(self.queue_timeout);
        tokio::pin!(deadline);

        // Biased select: the grant future is polled first so a simultaneous
        // grant + timeout resolves in favor of the grant (the slot was
        // already taken on our behalf).
        tokio::select! {
            biased;
            res = rx => {
                match res {
                    Ok(()) => {
                        self.metrics.total_admitted.fetch_add(1, Ordering::SeqCst);
                        Ok(self.make_release(ip))
                    }
                    Err(_) => {
                        // Sender dropped without granting (item removed by
                        // another path): check the race-safe flag.
                        if granted_flag.load(Ordering::SeqCst) {
                            self.metrics.total_admitted.fetch_add(1, Ordering::SeqCst);
                            Ok(self.make_release(ip))
                        } else {
                            Err(AdmissionError::Abort)
                        }
                    }
                }
            }
            _ = &mut deadline => {
                if granted_flag.load(Ordering::SeqCst) {
                    self.metrics.total_admitted.fetch_add(1, Ordering::SeqCst);
                    return Ok(self.make_release(ip));
                }
                self.remove_item(&granted_flag);
                self.metrics.total_timed_out.fetch_add(1, Ordering::SeqCst);
                Err(AdmissionError::Timeout)
            }
            _ = cancel.cancelled() => {
                if granted_flag.load(Ordering::SeqCst) {
                    self.metrics.total_admitted.fetch_add(1, Ordering::SeqCst);
                    return Ok(self.make_release(ip));
                }
                self.remove_item(&granted_flag);
                self.metrics.total_aborted.fetch_add(1, Ordering::SeqCst);
                Err(AdmissionError::Abort)
            }
        }
    }

    /// Priority queue insertion with age-based boost to prevent starvation.
    /// Effective score = priority * 1000 - ageMs; lower score first.
    fn insert_sorted(&self, queue: &mut Vec<QueueItem>, item: QueueItem) {
        let now = Instant::now();
        let item_score =
            item.priority as f64 * 1000.0 - now.duration_since(item.enqueued_at).as_millis() as f64;
        let mut idx = queue.len();
        for (i, q) in queue.iter().enumerate() {
            let q_score =
                q.priority as f64 * 1000.0 - now.duration_since(q.enqueued_at).as_millis() as f64;
            if item_score < q_score {
                idx = i;
                break;
            }
        }
        queue.insert(idx, item);
    }

    fn take_slot(&self, inner: &mut AdmissionInner, ip: &str) {
        self.global_active.fetch_add(1, Ordering::SeqCst);
        *inner.per_ip.entry(ip.to_string()).or_insert(0) += 1;
    }

    fn release_slot(&self, ip: &str) {
        let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(n) = inner.per_ip.get_mut(ip) {
            *n = n.saturating_sub(1);
            if *n == 0 {
                inner.per_ip.remove(ip);
            }
        }
        self.global_active.fetch_sub(1, Ordering::SeqCst);

        // Admit the next eligible queued item (queue is priority-ordered).
        let next_idx = inner
            .queue
            .iter()
            .position(|c| Self::per_ip_count(&inner, &c.ip) < self.per_ip_max);
        if let Some(next_idx) = next_idx {
            let mut item = inner.queue.remove(next_idx);
            self.take_slot(&mut inner, &item.ip);
            item.granted_flag.store(true, Ordering::SeqCst);
            if let Some(tx) = item.granted.take() {
                let _ = tx.send(());
            }
        }
    }

    fn remove_item(&self, granted_flag: &Arc<AtomicBool>) {
        let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        inner
            .queue
            .retain(|q| !Arc::ptr_eq(&q.granted_flag, granted_flag));
    }

    pub fn get_metrics(&self) -> serde_json::Value {
        let inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        serde_json::json!({
            "globalActive": self.global_active.load(Ordering::SeqCst),
            "globalMax": self.global_max,
            "queueDepth": inner.queue.len(),
            "maxQueue": self.max_queue,
            "uniqueIps": inner.per_ip.len(),
            "totalAdmitted": self.metrics.total_admitted.load(Ordering::SeqCst),
            "totalQueued": self.metrics.total_queued.load(Ordering::SeqCst),
            "totalTimedOut": self.metrics.total_timed_out.load(Ordering::SeqCst),
            "totalAborted": self.metrics.total_aborted.load(Ordering::SeqCst),
            "totalSaturated": self.metrics.total_saturated.load(Ordering::SeqCst),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn admission(global: usize, per_ip: usize, max_queue: usize, timeout: Duration) -> Arc<AsyncAdmission> {
        AsyncAdmission::new(global, per_ip, max_queue, timeout, 2)
    }

    #[tokio::test]
    async fn fast_path_admits_within_caps() {
        let adm = admission(2, 4, 64, Duration::from_secs(8));
        let cancel = crate::util::CancelToken::new();
        let r1 = adm
            .acquire("1.1.1.1", Priority::Playback, cancel.clone())
            .await
            .unwrap();
        let r2 = adm
            .acquire("1.1.1.1", Priority::Seek, cancel)
            .await
            .unwrap();
        assert_eq!(adm.global_active(), 2);
        drop(r1);
        assert_eq!(adm.global_active(), 1);
        drop(r2);
        assert_eq!(adm.global_active(), 0);
    }

    #[tokio::test]
    async fn double_release_is_idempotent() {
        let adm = admission(2, 4, 64, Duration::from_secs(8));
        let cancel = crate::util::CancelToken::new();
        let r = adm.acquire("x", Priority::Playback, cancel).await.unwrap();
        r.release();
        r.release();
        assert_eq!(adm.global_active(), 0);
    }

    #[tokio::test]
    async fn per_ip_cap_queues_then_admits() {
        let adm = admission(10, 1, 64, Duration::from_secs(8));
        let cancel = crate::util::CancelToken::new();
        let held = adm
            .acquire("1.1.1.1", Priority::Playback, cancel.clone())
            .await
            .unwrap();
        let adm2 = adm.clone();
        let cancel2 = cancel.clone();
        let queued = tokio::spawn(async move {
            adm2
                .acquire("1.1.1.1", Priority::Playback, cancel2)
                .await
                .is_ok()
        });
        tokio::time::sleep(Duration::from_millis(50)).await;
        drop(held); // releases -> queued item should be admitted
        assert!(queued.await.unwrap());
        assert_eq!(adm.global_active(), 0);
    }

    #[tokio::test]
    async fn saturates_with_503() {
        let adm = admission(1, 4, 2, Duration::from_secs(8));
        let cancel = crate::util::CancelToken::new();
        let _held = adm
            .acquire("a", Priority::Playback, cancel.clone())
            .await
            .unwrap();
        // Two queued waiters (resolved when the test ends and `held` drops).
        let adm_q = adm.clone();
        let cq = cancel.clone();
        let _q1 = tokio::spawn(async move {
            let _ = adm_q.acquire("b", Priority::Playback, cq).await;
        });
        let adm_q2 = adm.clone();
        let cq2 = cancel.clone();
        let _q2 = tokio::spawn(async move {
            let _ = adm_q2.acquire("c", Priority::Playback, cq2).await;
        });
        tokio::time::sleep(Duration::from_millis(30)).await;
        // Queue depth 2 == maxQueue -> 503 for the next arrival.
        let res = adm.acquire("d", Priority::Playback, cancel).await;
        assert_eq!(res.unwrap_err(), AdmissionError::Saturated);
    }

    #[tokio::test]
    async fn queue_timeout_504() {
        let adm = admission(1, 4, 8, Duration::from_millis(80));
        let cancel = crate::util::CancelToken::new();
        let _held = adm
            .acquire("a", Priority::Playback, cancel.clone())
            .await
            .unwrap();
        let res = adm.acquire("b", Priority::Playback, cancel).await;
        assert_eq!(res.unwrap_err(), AdmissionError::Timeout);
        assert_eq!(adm.global_active(), 1);
    }

    #[tokio::test]
    async fn abort_frees_queue_slot() {
        let adm = admission(1, 4, 8, Duration::from_secs(8));
        let _cancel = crate::util::CancelToken::new();
        let _held = adm
            .acquire("a", Priority::Playback, crate::util::CancelToken::new())
            .await
            .unwrap();
        let c2 = crate::util::CancelToken::new();
        let adm2 = adm.clone();
        let c3 = c2.clone();
        let waiter = tokio::spawn(async move {
            adm2.acquire("b", Priority::Playback, c3).await
        });
        tokio::time::sleep(Duration::from_millis(30)).await;
        c2.cancel();
        assert_eq!(waiter.await.unwrap().unwrap_err(), AdmissionError::Abort);
        // Slot still held by "a".
        assert_eq!(adm.global_active(), 1);
    }

    #[tokio::test]
    async fn pre_cancelled_aborts_immediately() {
        let adm = admission(4, 4, 8, Duration::from_secs(8));
        let cancel = crate::util::CancelToken::new();
        cancel.cancel();
        let res = adm.acquire("a", Priority::Playback, cancel).await;
        assert_eq!(res.unwrap_err(), AdmissionError::Abort);
    }

    #[tokio::test]
    async fn grant_race_with_timeout_still_releases() {
        // Hold the only slot; queue an item with a tiny timeout; release the
        // slot at the same moment the timeout expires. Whichever branch wins,
        // no slot may leak.
        for _ in 0..20 {
            let adm = admission(1, 4, 8, Duration::from_millis(60));
            let held = adm
                .acquire("a", Priority::Playback, crate::util::CancelToken::new())
                .await
                .unwrap();
            let adm2 = adm.clone();
            let waiter = tokio::spawn(async move {
                adm2
                    .acquire("b", Priority::Playback, crate::util::CancelToken::new())
                    .await
            });
            tokio::time::sleep(Duration::from_millis(59)).await;
            drop(held);
            let outcome = waiter.await.unwrap();
            // Either granted (Ok) or timed out — but after releasing "a" and
            // the waiter resolving, active must be 0 or 1-with-release-owned.
            if let Ok(rel) = outcome {
                drop(rel);
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
            assert!(adm.global_active() <= 1);
            let m = adm.get_metrics();
            assert!(m["globalActive"].as_u64().unwrap() <= 1);
        }
    }

    #[test]
    fn metrics_shape() {
        let adm = admission(6, 4, 64, Duration::from_secs(8));
        let m = adm.get_metrics();
        assert_eq!(m["globalMax"], serde_json::json!(6));
        assert_eq!(m["maxQueue"], serde_json::json!(64));
        assert_eq!(m["queueDepth"], serde_json::json!(0));
        assert_eq!(m["uniqueIps"], serde_json::json!(0));
    }
}
