//! Telemetry support: the tokio "event loop lag" monitor (equivalent of
//! Node's `monitorEventLoopDelay`), process memory sampling, and the
//! status shapes of the Node allocation pool / upstream pool / page
//! cache that feed `/api/health`.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::Duration;

/// Runtime-lag monitor: a background task measures how late its periodic
/// ticks fire (scheduler pressure) and keeps a bounded histogram.
///
/// This is the moral equivalent of Node's `monitorEventLoopDelay({resolution: 10})`
/// — p50/p90/p99 feed `/api/health.eventLoopLagMs` and the prefetch
/// preemption heuristic.
pub struct EventLoopLag {
    samples: Mutex<Vec<f64>>,
    capacity: usize,
    period_ms: u64,
    stop: AtomicBool,
    count: AtomicU64,
}

impl EventLoopLag {
    /// Start the monitor with the given tick resolution in milliseconds.
    pub fn start(period_ms: u64) -> std::sync::Arc<Self> {
        let mon = std::sync::Arc::new(Self {
            samples: Mutex::new(Vec::with_capacity(1024)),
            capacity: 1024,
            period_ms,
            stop: AtomicBool::new(false),
            count: AtomicU64::new(0),
        });
        let task_mon = mon.clone();
        tokio::spawn(async move {
            let period = Duration::from_millis(task_mon.period_ms);
            let mut ticker = tokio::time::interval(period);
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            // First tick fires immediately; skip it for warm-up.
            ticker.tick().await;
            let mut last = tokio::time::Instant::now();
            loop {
                ticker.tick().await;
                let now = tokio::time::Instant::now();
                let target = last + period;
                let late = if now > target {
                    (now - target).as_secs_f64() * 1000.0
                } else {
                    0.0
                };
                last = now;
                task_mon.push(late);
                if task_mon.stop.load(Ordering::Relaxed) {
                    break;
                }
            }
        });
        mon
    }

    fn push(&self, v: f64) {
        self.count.fetch_add(1, Ordering::Relaxed);
        let mut samples = self.samples.lock().unwrap();
        if samples.len() >= self.capacity {
            // Ring behavior: drop the oldest half to bound memory.
            let keep = self.capacity / 2;
            let len = samples.len();
            samples.drain(0..len - keep);
        }
        samples.push(v);
    }

    fn sorted_snapshot(&self) -> Vec<f64> {
        let mut s = self.samples.lock().unwrap().clone();
        s.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
        s
    }

    fn percentile(&self, p: f64) -> f64 {
        let s = self.sorted_snapshot();
        if s.is_empty() {
            return 0.0;
        }
        let idx = ((p / 100.0) * (s.len() - 1) as f64).round() as usize;
        s[idx.min(s.len() - 1)]
    }

    pub fn percentile_50_ms(&self) -> f64 {
        self.percentile(50.0)
    }

    pub fn percentile_90_ms(&self) -> f64 {
        self.percentile(90.0)
    }

    pub fn percentile_99_ms(&self) -> f64 {
        self.percentile(99.0)
    }

    /// JSON shape of Node's `eventLoopLagMs` health field.
    pub fn health_json(&self) -> serde_json::Value {
        let s = self.sorted_snapshot();
        let (min, max, mean) = if s.is_empty() {
            (0.0, 0.0, 0.0)
        } else {
            let min = s[0];
            let max = *s.last().unwrap();
            let mean = s.iter().sum::<f64>() / s.len() as f64;
            (min, max, mean)
        };
        let r2 = |v: f64| (v * 100.0).round() / 100.0;
        serde_json::json!({
            "min": r2(min),
            "max": r2(max),
            "mean": r2(mean),
            "p50": r2(self.percentile_50_ms()),
            "p90": r2(self.percentile_90_ms()),
            "p99": r2(self.percentile_99_ms()),
        })
    }

    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }

    pub fn sample_count(&self) -> u64 {
        self.count.load(Ordering::Relaxed)
    }
}

/// Process memory usage (the `process.memoryUsage()` shape).
pub fn memory_usage() -> serde_json::Value {
    let (rss, heap) = read_proc_memory();
    serde_json::json!({
        "rss": rss,
        "heapTotal": heap,
        "heapUsed": heap,
        "external": 0,
        "arrayBuffers": 0,
    })
}

/// (rss, heap-ish) in bytes from /proc/self/status.
fn read_proc_memory() -> (u64, u64) {
    #[cfg(unix)]
    {
        if let Ok(status) = std::fs::read_to_string("/proc/self/status") {
            let mut rss = 0u64;
            for line in status.lines() {
                if let Some(rest) = line.strip_prefix("VmRSS:") {
                    if let Some(kib) = rest.trim().split_whitespace().next() {
                        rss = kib.parse::<u64>().unwrap_or(0) * 1024;
                    }
                }
            }
            return (rss, rss);
        }
    }
    (0, 0)
}

/// Port of `server/src/lib/buffer-pool.js` — SlotBufferPool.
///
/// In Rust the broadcast fan-out uses refcounted `Bytes` (zero-copy by
/// construction), so the pool primarily exists to keep the health
/// telemetry shape and exercise the same elastic-slot governance as the
/// Node tier governor.
pub struct SlotBufferPool {
    slot_size: usize,
    max_slots: usize,
    inner: Mutex<PoolInner>,
}

#[derive(Default)]
struct PoolInner {
    active_slots: usize,
    free: Vec<usize>,
    rc: Vec<i32>,
    acquired: u64,
    released: u64,
    fallback_allocations: u64,
}

impl Default for SlotBufferPool {
    fn default() -> Self {
        Self::new(64 * 1024, 64, 64)
    }
}

impl SlotBufferPool {
    pub fn new(slot_size: usize, num_slots: usize, max_slots: usize) -> Self {
        let max_slots = num_slots.max(max_slots);
        let mut free = Vec::with_capacity(num_slots);
        for i in 0..num_slots {
            free.push(i);
        }
        Self {
            slot_size,
            max_slots,
            inner: Mutex::new(PoolInner {
                active_slots: num_slots,
                free,
                rc: vec![0; max_slots],
                acquired: 0,
                released: 0,
                fallback_allocations: 0,
            }),
        }
    }

    /// Dynamically adjust active slot capacity (elastic tiering).
    pub fn set_active_slots(&self, target_slots: usize) {
        let mut inner = self.inner.lock().unwrap();
        let clamped = target_slots.clamp(1, self.max_slots);
        if clamped == inner.active_slots {
            return;
        }
        if clamped > inner.active_slots {
            for i in inner.active_slots..clamped {
                if inner.rc[i] == 0 && !inner.free.contains(&i) {
                    inner.free.push(i);
                }
            }
        } else {
            inner.free.retain(|idx| *idx < clamped);
        }
        inner.active_slots = clamped;
    }

    /// Acquire a slot index; `-1` when exhausted (fallback allocation).
    pub fn acquire(&self) -> i32 {
        let mut inner = self.inner.lock().unwrap();
        match inner.free.pop() {
            Some(idx) => {
                inner.rc[idx] = 1;
                inner.acquired += 1;
                idx as i32
            }
            None => {
                inner.fallback_allocations += 1;
                -1
            }
        }
    }

    pub fn retain(&self, idx: i32) {
        if idx >= 0 {
            let mut inner = self.inner.lock().unwrap();
            let i = idx as usize;
            if i < self.max_slots {
                inner.rc[i] += 1;
            }
        }
    }

    pub fn release(&self, idx: i32) {
        if idx >= 0 {
            let mut inner = self.inner.lock().unwrap();
            let i = idx as usize;
            if i < self.max_slots {
                inner.rc[i] -= 1;
                if inner.rc[i] == 0 {
                    if i < inner.active_slots {
                        inner.free.push(i);
                    }
                    inner.released += 1;
                }
            }
        }
    }

    /// Port of `getStatus()`.
    pub fn get_status(&self) -> serde_json::Value {
        let inner = self.inner.lock().unwrap();
        serde_json::json!({
            "slotSize": self.slot_size,
            "numSlots": inner.active_slots,
            "maxSlots": self.max_slots,
            "availableSlots": inner.free.len(),
            "totalResidencyBytes": self.max_slots * self.slot_size,
            "activeResidencyBytes": inner.active_slots * self.slot_size,
            "acquiredCount": inner.acquired,
            "releasedCount": inner.released,
            "fallbackCount": inner.fallback_allocations,
        })
    }
}

/// Port of `server/src/platform/upstream-pool.js` `getUpstreamPoolStatus()`.
/// The reqwest client pool provides the same keep-alive semantics.
pub fn upstream_pool_status() -> serde_json::Value {
    serde_json::json!({
        "isConfigured": true,
        "keepAliveTimeoutMs": 60_000,
        "keepAliveMaxTimeoutMs": 600_000,
        "maxConnectionsPerOrigin": 8,
        "h2Allowed": true,
        "dnsCacheActive": true,
        "youtubeiPoolReady": true,
    })
}

/// Port of `server/src/platform/page-cache.js` `getStatus()`.
pub fn page_cache_status() -> serde_json::Value {
    serde_json::json!({
        "isSupported": cfg!(unix),
        "platform": std::env::consts::OS,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn lag_monitor_collects_and_reports_percentiles() {
        let mon = EventLoopLag::start(10);
        // Let a few ticks land.
        tokio::time::sleep(Duration::from_millis(150)).await;
        assert!(mon.sample_count() >= 5, "collected {}", mon.sample_count());
        let health = mon.health_json();
        for key in ["min", "max", "mean", "p50", "p90", "p99"] {
            assert!(health.get(key).is_some(), "missing {key}");
        }
        assert!(mon.percentile_99_ms() >= 0.0);
        mon.stop();
    }

    #[tokio::test]
    async fn buffer_pool_acquire_release_status() {
        let pool = SlotBufferPool::new(64 * 1024, 4, 4);
        let s1 = pool.acquire();
        assert!(s1 >= 0);
        let status = pool.get_status();
        assert_eq!(status["numSlots"], serde_json::json!(4));
        assert_eq!(status["availableSlots"], serde_json::json!(3));
        pool.release(s1);
        assert_eq!(pool.get_status()["availableSlots"], serde_json::json!(4));
        assert_eq!(pool.get_status()["acquiredCount"], serde_json::json!(1));
        assert_eq!(pool.get_status()["releasedCount"], serde_json::json!(1));
    }

    #[tokio::test]
    async fn buffer_pool_exhaustion_falls_back() {
        let pool = SlotBufferPool::new(1024, 2, 2);
        let _a = pool.acquire();
        let _b = pool.acquire();
        let c = pool.acquire();
        assert_eq!(c, -1);
        assert_eq!(pool.get_status()["fallbackCount"], serde_json::json!(1));
    }

    #[tokio::test]
    async fn buffer_pool_elastic_resize() {
        let pool = SlotBufferPool::new(1024, 8, 16);
        pool.set_active_slots(16);
        assert_eq!(pool.get_status()["numSlots"], serde_json::json!(16));
        pool.set_active_slots(4);
        assert_eq!(pool.get_status()["numSlots"], serde_json::json!(4));
    }

    #[test]
    fn memory_usage_has_rss() {
        let m = memory_usage();
        assert!(m.get("rss").is_some());
        assert!(m.get("heapTotal").is_some());
    }
}
