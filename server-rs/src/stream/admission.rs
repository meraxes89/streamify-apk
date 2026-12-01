//! Port of `server/src/slices/stream/admission.js` — the L3 Async Admission
//! Controller.
//!
//! * Gates upstream *work* (network fetches), not client connections.
//! * Global cap + per-IP sub-cap, priority-ordered wait queue with
//!   age-based anti-starvation (`score = priority * 1000 - age_ms`).
//! * Bounded queue → early 503 shedding (`SaturatedError`), queue timeout →
//!   504 (`TimeoutError`), client abort frees the slot (`AbortError`).

use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;

/// Priorities: lower value = higher priority.
/// playback (0) > seek (1) > segment (2) > prefetch (3)
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Priority {
    Playback = 0,
    Seek = 1,
    Segment = 2,
    Prefetch = 3,
}

impl Priority {
    pub fn as_i64(self) -> i64 {
        self as i64
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdmissionError {
    Saturated,
    Timeout,
    Aborted,
}

impl AdmissionError {
    pub fn message(&self) -> &'static str {
        match self {
            AdmissionError::Saturated => "Upstream admission queue saturated",
            AdmissionError::Timeout => "Upstream admission timed out waiting in queue",
            AdmissionError::Aborted => "Upstream admission aborted by client",
        }
    }
}

struct Waiter {
    id: u64,
    ip: String,
    priority: Priority,
    enqueued_at: Instant,
    granted: Arc<AtomicBool>,
    tx: oneshot::Sender<()>,
}

#[derive(Default)]
struct AdmMetrics {
    total_admitted: u64,
    total_queued: u64,
    total_timed_out: u64,
    total_aborted: u64,
    total_saturated: u64,
}

struct AdmState {
    global_active: usize,
    per_ip: HashMap<String, usize>,
    queue: VecDeque<Waiter>,
    metrics: AdmMetrics,
}

struct Inner {
    global_max: usize,
    per_ip_max: usize,
    max_queue: usize,
    /// Queue timeout in milliseconds (mutable via `with_queue_timeout`).
    queue_timeout_ms: AtomicU64,
    retry_after_secs: u64,
    state: Mutex<AdmState>,
    next_waiter_id: AtomicU64,
}

/// L3 Async Admission Controller.
pub struct AsyncAdmission {
    inner: Arc<Inner>,
}

/// A held admission permit. Released exactly once on drop (the Rust
/// equivalent of the JS `release()` closure).
pub struct AdmissionPermit {
    inner: Arc<Inner>,
    ip: String,
}

impl AdmissionPermit {
    /// The `Retry-After` advertised to clients on saturation.
    pub fn retry_after(&self) -> u64 {
        self.inner.retry_after_secs
    }
}

impl Drop for AdmissionPermit {
    fn drop(&mut self) {
        release(&self.inner, &self.ip);
    }
}

impl AsyncAdmission {
    /// Port of the `createApp` wiring:
    /// `new AsyncAdmission({ globalMax: profile.maxStreams, perIpMax: 4 })`.
    pub fn new(global_max: usize, per_ip_max: usize) -> Self {
        Self {
            inner: Arc::new(Inner {
                global_max,
                per_ip_max,
                max_queue: 64,
                queue_timeout_ms: AtomicU64::new(8000),
                retry_after_secs: 2,
                state: Mutex::new(AdmState {
                    global_active: 0,
                    per_ip: HashMap::new(),
                    queue: VecDeque::new(),
                    metrics: AdmMetrics::default(),
                }),
                next_waiter_id: AtomicU64::new(1),
            }),
        }
    }

    /// Test seam: Node default is 8 s.
    pub fn with_queue_timeout(&self, timeout: Duration) {
        self.inner
            .queue_timeout_ms
            .store(timeout.as_millis() as u64, Ordering::SeqCst);
    }

    fn queue_timeout(&self) -> Duration {
        Duration::from_millis(self.inner.queue_timeout_ms.load(Ordering::SeqCst))
    }

    pub fn global_max(&self) -> usize {
        self.inner.global_max
    }

    pub fn retry_after(&self) -> u64 {
        self.inner.retry_after_secs
    }

    pub fn global_active(&self) -> usize {
        self.inner.state.lock().unwrap().global_active
    }

    /// Acquires an upstream work slot. Returns a permit guard (released on
    /// drop) or the typed admission error.
    pub async fn acquire(
        &self,
        ip: &str,
        priority: Priority,
        signal: &CancellationToken,
    ) -> Result<AdmissionPermit, AdmissionError> {
        let ip = ip.to_string();
        if signal.is_cancelled() {
            // Port of Node: throws AbortError without touching the counters.
            return Err(AdmissionError::Aborted);
        }

        // Fast-path: slot available under the global cap & per-IP sub-cap.
        {
            let mut st = self.inner.state.lock().unwrap();
            if st.global_active < self.inner.global_max
                && eligible(&st, &ip, self.inner.per_ip_max)
            {
                take(&mut st, &ip);
                return Ok(AdmissionPermit {
                    inner: self.inner.clone(),
                    ip,
                });
            }
            // Saturated check: only now reject (503).
            if st.queue.len() >= self.inner.max_queue {
                st.metrics.total_saturated += 1;
                return Err(AdmissionError::Saturated);
            }
            st.metrics.total_queued += 1;
        }

        // Slow path: wait in the priority queue.
        let (tx, mut rx) = oneshot::channel::<()>();
        let waiter_id = self.inner.next_waiter_id.fetch_add(1, Ordering::Relaxed);
        let granted = Arc::new(AtomicBool::new(false));
        {
            let mut st = self.inner.state.lock().unwrap();
            insert_waiter(
                &mut st.queue,
                Waiter {
                    id: waiter_id,
                    ip: ip.clone(),
                    priority,
                    enqueued_at: Instant::now(),
                    granted: granted.clone(),
                    tx,
                },
            );
        }

        let deadline = tokio::time::Instant::from_std(Instant::now() + self.queue_timeout());
        tokio::select! {
            res = &mut rx => {
                match res {
                    Ok(()) => Ok(AdmissionPermit { inner: self.inner.clone(), ip }),
                    // tx dropped without granting: the server is releasing the
                    // waiter — treat as aborted (mirrors a rejected promise).
                    Err(_) => Err(AdmissionError::Aborted),
                }
            }
            _ = tokio::time::sleep_until(deadline) => {
                settle_waiter(&self.inner, waiter_id, granted, &ip, AdmissionError::Timeout, rx).await
            }
            _ = signal.cancelled() => {
                settle_waiter(&self.inner, waiter_id, granted, &ip, AdmissionError::Aborted, rx).await
            }
        }
    }

    /// Telemetry (port of `getMetrics()`).
    pub fn get_metrics(&self) -> AdmissionMetrics {
        let st = self.inner.state.lock().unwrap();
        AdmissionMetrics {
            global_active: st.global_active,
            global_max: self.inner.global_max,
            queue_depth: st.queue.len(),
            max_queue: self.inner.max_queue,
            unique_ips: st.per_ip.len(),
            total_admitted: st.metrics.total_admitted,
            total_queued: st.metrics.total_queued,
            total_timed_out: st.metrics.total_timed_out,
            total_aborted: st.metrics.total_aborted,
            total_saturated: st.metrics.total_saturated,
        }
    }
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AdmissionMetrics {
    pub global_active: usize,
    pub global_max: usize,
    pub queue_depth: usize,
    pub max_queue: usize,
    pub unique_ips: usize,
    pub total_admitted: u64,
    pub total_queued: u64,
    pub total_timed_out: u64,
    pub total_aborted: u64,
    pub total_saturated: u64,
}

fn eligible(st: &AdmState, ip: &str, per_ip_max: usize) -> bool {
    st.per_ip.get(ip).copied().unwrap_or(0) < per_ip_max
}

fn take(st: &mut AdmState, ip: &str) {
    st.global_active += 1;
    st.metrics.total_admitted += 1;
    *st.per_ip.entry(ip.to_string()).or_insert(0) += 1;
}

/// Priority queue insertion with age-based boost to prevent starvation.
/// Effective score = `priority * 1000 - age_ms` (lower score served first).
fn insert_waiter(queue: &mut VecDeque<Waiter>, item: Waiter) {
    let now = Instant::now();
    let item_score = item.priority.as_i64() * 1000 - elapsed_ms(item.enqueued_at, now);
    let mut idx = queue.len();
    for (i, q) in queue.iter().enumerate() {
        let q_score = q.priority.as_i64() * 1000 - elapsed_ms(q.enqueued_at, now);
        if item_score < q_score {
            idx = i;
            break;
        }
    }
    queue.insert(idx, item);
}

fn elapsed_ms(t: Instant, now: Instant) -> i64 {
    now.checked_duration_since(t).map(|d| d.as_millis() as i64).unwrap_or(0)
}

/// Release a permit: decrement counts and admit the next eligible waiter.
/// Grant (`tx.send`) happens under the state lock so a concurrent
/// timeout/abort on the very same waiter can observe the grant atomically.
fn release(inner: &Arc<Inner>, ip: &str) {
    let granted_tx = {
        let mut st = inner.state.lock().unwrap();
        let n = st.per_ip.get(ip).copied().unwrap_or(1) - 1;
        if n == 0 {
            st.per_ip.remove(ip); // Map cleanup: eliminate memory leaks
        } else {
            st.per_ip.insert(ip.to_string(), n);
        }
        st.global_active = st.global_active.saturating_sub(1);

        // Admit the first waiter whose IP is still eligible.
        let pos = st
            .queue
            .iter()
            .position(|w| eligible(&st, &w.ip, inner.per_ip_max));
        match pos.and_then(|p| st.queue.remove(p)) {
            Some(mut w) => {
                take(&mut st, &w.ip);
                w.granted.store(true, Ordering::SeqCst);
                Some((w.ip.clone(), w.tx))
            }
            None => None,
        }
    };

    if let Some((_waker_ip, tx)) = granted_tx {
        // Waking the permit holder is non-blocking (oneshot buffer).
        let _ = tx.send(());
    }
}

/// Settle a waiter whose timeout or client-abort fired. If it was granted
/// concurrently (raced with a `release`), honor the grant instead of
/// leaking the permit.
async fn settle_waiter(
    inner: &Arc<Inner>,
    waiter_id: u64,
    granted: Arc<AtomicBool>,
    ip: &str,
    err: AdmissionError,
    rx: oneshot::Receiver<()>,
) -> Result<AdmissionPermit, AdmissionError> {
    let removed = {
        let mut st = inner.state.lock().unwrap();
        let pos = st.queue.iter().position(|w| w.id == waiter_id);
        match pos.map(|p| st.queue.remove(p)) {
            Some(_) => {
                match err {
                    AdmissionError::Timeout => st.metrics.total_timed_out += 1,
                    AdmissionError::Aborted => st.metrics.total_aborted += 1,
                    AdmissionError::Saturated => {}
                }
                true
            }
            None => false, // not in the queue — maybe granted concurrently
        }
    };

    if removed {
        return Err(err);
    }

    if granted.load(Ordering::SeqCst) {
        // We were granted between our deadline firing and this check; the
        // grant sent (or is about to send) on our channel.
        let _ = rx.await;
        return Ok(AdmissionPermit {
            inner: inner.clone(),
            ip: ip.to_string(),
        });
    }

    // Abandoned while queued (extremely unlikely; keep Node semantics of a
    // rejected promise).
    Err(err)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    fn admission(global: usize, per_ip: usize) -> Arc<AsyncAdmission> {
        Arc::new(AsyncAdmission::new(global, per_ip))
    }

    #[tokio::test]
    async fn fast_path_admits_under_caps() {
        let adm = admission(2, 4);
        let tok = CancellationToken::new();
        let p1 = adm.acquire("1.1.1.1", Priority::Playback, &tok).await.unwrap();
        let p2 = adm.acquire("1.1.1.1", Priority::Playback, &tok).await.unwrap();
        let m = adm.get_metrics();
        assert_eq!(m.global_active, 2);
        assert_eq!(m.total_admitted, 2);
        drop(p1);
        drop(p2);
        assert_eq!(adm.get_metrics().global_active, 0);
        // Per-IP map cleans up to zero entries.
        assert_eq!(adm.get_metrics().unique_ips, 0);
    }

    #[tokio::test]
    async fn global_cap_queues_then_admits_on_release() {
        let adm = admission(1, 4);
        let tok = CancellationToken::new();
        let holder = adm.acquire("a", Priority::Playback, &tok).await.unwrap();
        let adm2 = adm.clone();
        let tok2 = tok.clone();
        let h = tokio::spawn(async move {
            adm2.acquire("b", Priority::Playback, &tok2).await.unwrap()
        });
        tokio::time::sleep(Duration::from_millis(30)).await;
        assert_eq!(adm.get_metrics().queue_depth, 1);
        assert_eq!(adm.get_metrics().total_queued, 1);
        drop(holder);
        let permit = tokio::time::timeout(Duration::from_secs(2), h)
            .await
            .expect("queued waiter admitted")
            .unwrap();
        assert_eq!(adm.get_metrics().global_active, 1);
        drop(permit);
    }

    #[tokio::test]
    async fn per_ip_cap_blocks_until_release() {
        let adm = admission(10, 1);
        let tok = CancellationToken::new();
        let a = adm.acquire("ipA", Priority::Playback, &tok).await.unwrap();
        let adm2 = adm.clone();
        let tok2 = tok.clone();
        let h = tokio::spawn(async move {
            adm2.acquire("ipA", Priority::Playback, &tok2).await.unwrap()
        });
        tokio::time::sleep(Duration::from_millis(30)).await;
        // ipA is at the per-IP cap; the request queues even though the
        // global cap has room.
        assert_eq!(adm.get_metrics().queue_depth, 1);
        // A different IP still goes through.
        let b = adm.acquire("ipB", Priority::Playback, &tok).await.unwrap();
        drop(b);
        drop(a);
        let _permit = tokio::time::timeout(Duration::from_secs(2), h)
            .await
            .unwrap()
            .unwrap();
    }

    #[tokio::test]
    async fn saturation_returns_saturated_error() {
        let adm = admission(0, 4);
        adm.with_queue_timeout(Duration::from_secs(10));
        let tok = CancellationToken::new();
        // Fill the queue with live waiters.
        let mut handles = Vec::new();
        for _ in 0..64 {
            let adm2 = adm.clone();
            let tok2 = tok.clone();
            handles.push(tokio::spawn(async move {
                adm2.acquire("x", Priority::Playback, &tok2).await
            }));
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
        assert_eq!(adm.get_metrics().queue_depth, 64);
        // The 65th must saturate.
        let r = adm.acquire("x", Priority::Playback, &tok).await;
        assert!(matches!(r, Err(AdmissionError::Saturated)));
        assert_eq!(adm.get_metrics().total_saturated, 1);
        tok.cancel();
        for h in handles {
            let _ = h.await;
        }
    }

    #[tokio::test]
    async fn queue_timeout_returns_timeout_error() {
        let adm = admission(0, 4);
        adm.with_queue_timeout(Duration::from_millis(80));
        let tok = CancellationToken::new();
        let r = adm.acquire("x", Priority::Playback, &tok).await;
        assert!(matches!(r, Err(AdmissionError::Timeout)));
        assert_eq!(adm.get_metrics().total_timed_out, 1);
        assert_eq!(adm.get_metrics().queue_depth, 0);
    }

    #[tokio::test]
    async fn cancel_frees_queue_slot() {
        let adm = admission(0, 4);
        adm.with_queue_timeout(Duration::from_secs(10));
        let tok = CancellationToken::new();
        let adm2 = adm.clone();
        let tok2 = tok.clone();
        let h = tokio::spawn(async move {
            adm2.acquire("x", Priority::Playback, &tok2).await
        });
        tokio::time::sleep(Duration::from_millis(30)).await;
        tok.cancel();
        let r = h.await.unwrap();
        assert!(matches!(r, Err(AdmissionError::Aborted)));
        assert_eq!(adm.get_metrics().queue_depth, 0);
        assert_eq!(adm.get_metrics().total_aborted, 1);
    }

    #[tokio::test]
    async fn priority_ordering_playback_beats_prefetch() {
        let adm = admission(1, 4);
        let tok = CancellationToken::new();
        let holder = adm.acquire("h", Priority::Playback, &tok).await.unwrap();

        // Queue a prefetch first, then a playback request.
        let adm_pref = adm.clone();
        let tok_pref = tok.clone();
        let pref = tokio::spawn(async move {
            adm_pref.acquire("p", Priority::Prefetch, &tok_pref).await.unwrap()
        });
        tokio::time::sleep(Duration::from_millis(20)).await;
        let adm_play = adm.clone();
        let tok_play = tok.clone();
        let play = tokio::spawn(async move {
            adm_play.acquire("q", Priority::Playback, &tok_play).await.unwrap()
        });
        tokio::time::sleep(Duration::from_millis(20)).await;
        drop(holder);

        // The playback waiter must be granted before the prefetch waiter.
        let first = tokio::time::timeout(Duration::from_secs(2), play)
            .await
            .unwrap()
            .unwrap();
        // Once 'first' is held, the prefetch is still queued (capacity 1).
        assert_eq!(adm.get_metrics().queue_depth, 1);
        drop(first);
        let _second = tokio::time::timeout(Duration::from_secs(2), pref)
            .await
            .unwrap()
            .unwrap();
    }

    #[test]
    fn priority_values() {
        assert_eq!(Priority::Playback.as_i64(), 0);
        assert_eq!(Priority::Seek.as_i64(), 1);
        assert_eq!(Priority::Segment.as_i64(), 2);
        assert_eq!(Priority::Prefetch.as_i64(), 3);
    }
}
