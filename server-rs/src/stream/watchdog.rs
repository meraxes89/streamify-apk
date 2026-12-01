//! Port of `server/src/slices/stream/watchdog.js` — the P1 attestation
//! throttle watchdog.
//!
//! Detects YouTube's silent attestation enforcement (~50 kbps throttle):
//! after a 1.5 s TCP ramp-up grace, two consecutive 1 s windows below
//! 65 kbps trigger a `throttled` event which (a) demotes the responsible
//! client persona in the health ladder and (b) evicts the cached
//! resolved URL so the next request escalates the ladder.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// 65 kbps ceiling (YouTube throttles to ~50-55 kbps).
pub const THROTTLE_THRESHOLD_BPS: f64 = 65_000.0;
/// Must sustain the throttle for 2 consecutive windows.
pub const CONSECUTIVE_WINDOWS_REQUIRED: u32 = 2;
/// Sample every 1 second.
pub const SAMPLE_INTERVAL_MS: u64 = 1000;

struct WatchedStream {
    client_name: String,
    video_id: String,
    bytes_transferred: AtomicU64,
    last_bytes: AtomicU64,
    consecutive_throttles: AtomicU32,
    started_at: Mutex<Instant>,
}

struct WatchdogInner {
    throttle_bps: f64,
    sample_interval_ms: u64,
    streams: Mutex<HashMap<String, Arc<WatchedStream>>>,
    timer_running: AtomicBool,
    health_manager: Option<Arc<crate::stream::health::ClientHealthManager>>,
    /// Wired by the gateway: evicts the resolver cache for the video.
    on_throttled: Mutex<Option<Box<dyn Fn(&str) + Send + Sync>>>,
    total_throttles: AtomicU64,
}

impl WatchdogInner {
    fn sample_pass(&self, total: &AtomicU64) {
        let streams: Vec<Arc<WatchedStream>> = {
            let guard = self.streams.lock().unwrap();
            guard.values().cloned().collect()
        };
        let now = Instant::now();
        for s in streams {
            let age_ms = {
                let started = *s.started_at.lock().unwrap();
                now.duration_since(started).as_millis() as u64
            };
            if age_ms < 1500 {
                // Skip the first 1.5 s (initial TCP ramp-up).
                let cur = s.bytes_transferred.load(Ordering::Relaxed);
                s.last_bytes.store(cur, Ordering::Relaxed);
                continue;
            }
            let cur = s.bytes_transferred.load(Ordering::Relaxed);
            let prev = s.last_bytes.load(Ordering::Relaxed);
            let delta_bytes = cur.saturating_sub(prev);
            s.last_bytes.store(cur, Ordering::Relaxed);

            // Instantaneous bitrate in bits per second.
            let bps = (delta_bytes as f64 * 8.0 * 1000.0) / self.sample_interval_ms as f64;

            if bps > 0.0 && bps <= self.throttle_bps {
                let windows = s.consecutive_throttles.fetch_add(1, Ordering::Relaxed) + 1;
                if windows >= CONSECUTIVE_WINDOWS_REQUIRED {
                    // Attestation throttle detected!
                    total.fetch_add(1, Ordering::Relaxed);
                    if let Some(health) = &self.health_manager {
                        health.record_throttle(&s.client_name);
                    }
                    if let Ok(cb) = self.on_throttled.lock() {
                        if let Some(f) = cb.as_ref() {
                            f(&s.video_id);
                        }
                    }
                    // Reset the counter so we don't spam alerts.
                    s.consecutive_throttles.store(0, Ordering::Relaxed);
                }
            } else {
                s.consecutive_throttles.store(0, Ordering::Relaxed);
            }
        }
    }
}

/// Real-time throughput monitor (port of `StreamWatchdog`).
pub struct StreamWatchdog {
    inner: Arc<WatchdogInner>,
}

impl StreamWatchdog {
    pub fn new(health_manager: Option<Arc<crate::stream::health::ClientHealthManager>>) -> Self {
        Self {
            inner: Arc::new(WatchdogInner {
                throttle_bps: THROTTLE_THRESHOLD_BPS,
                sample_interval_ms: SAMPLE_INTERVAL_MS,
                streams: Mutex::new(HashMap::new()),
                timer_running: AtomicBool::new(false),
                health_manager,
                on_throttled: Mutex::new(None),
                total_throttles: AtomicU64::new(0),
            }),
        }
    }

    pub fn on_throttled(&self, f: Box<dyn Fn(&str) + Send + Sync>) {
        *self.inner.on_throttled.lock().unwrap() = Some(f);
    }

    pub fn total_throttles_detected(&self) -> u64 {
        self.inner.total_throttles.load(Ordering::Relaxed)
    }

    /// Registers a stream for throughput monitoring.
    pub fn watch(&self, stream_id: &str, client_name: &str, video_id: &str) {
        let should_spawn;
        {
            let mut streams = self.inner.streams.lock().unwrap();
            streams.insert(
                stream_id.to_string(),
                Arc::new(WatchedStream {
                    client_name: client_name.to_string(),
                    video_id: video_id.to_string(),
                    bytes_transferred: AtomicU64::new(0),
                    last_bytes: AtomicU64::new(0),
                    consecutive_throttles: AtomicU32::new(0),
                    started_at: Mutex::new(Instant::now()),
                }),
            );
            should_spawn = !self.inner.timer_running.swap(true, Ordering::SeqCst);
        }
        if should_spawn {
            let inner = self.inner.clone();
            tokio::spawn(async move {
                let mut interval =
                    tokio::time::interval(Duration::from_millis(inner.sample_interval_ms));
                interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
                loop {
                    interval.tick().await;
                    let empty = {
                        let streams = inner.streams.lock().unwrap();
                        if streams.is_empty() {
                            inner.timer_running.store(false, Ordering::SeqCst);
                            true
                        } else {
                            false
                        }
                    };
                    if empty {
                        break;
                    }
                    inner.sample_pass(&inner.total_throttles);
                }
            });
        }
    }

    /// Records bytes transferred for a watched stream.
    pub fn record_bytes(&self, stream_id: &str, bytes: u64) {
        let streams = self.inner.streams.lock().unwrap();
        if let Some(s) = streams.get(stream_id) {
            s.bytes_transferred.fetch_add(bytes, Ordering::Relaxed);
        }
    }

    /// Unregisters a completed or closed stream.
    pub fn unwatch(&self, stream_id: &str) {
        self.inner.streams.lock().unwrap().remove(stream_id);
    }

    /// One manual sampling pass (test seam).
    pub fn sample_once(&self) {
        self.inner.sample_pass(&self.inner.total_throttles);
    }

    /// Test seam: number of currently watched streams.
    #[cfg(test)]
    pub fn watched_count_for_test(&self) -> usize {
        self.inner.streams.lock().unwrap().len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn age_stream(wd: &StreamWatchdog, id: &str) {
        let streams = wd.inner.streams.lock().unwrap();
        let s = streams.get(id).unwrap();
        *s.started_at.lock().unwrap() = Instant::now() - Duration::from_millis(3000);
    }

    #[tokio::test]
    async fn two_consecutive_windows_trigger_throttle() {
        let health = Arc::new(crate::stream::health::ClientHealthManager::new());
        let wd = StreamWatchdog::new(Some(health.clone()));
        wd.watch("s1", "ANDROID", "vidT");
        age_stream(&wd, "s1");

        // Window 1: ~50 kbps (6250 bytes/s → below the 65 kbps ceiling).
        wd.record_bytes("s1", 6250);
        wd.sample_once();
        assert_eq!(wd.total_throttles_detected(), 0);

        // Window 2: still throttled → triggers.
        wd.record_bytes("s1", 6250);
        wd.sample_once();
        assert_eq!(wd.total_throttles_detected(), 1);

        // Health manager recorded the throttle.
        let t = health.get_telemetry();
        assert_eq!(t["ANDROID"]["throttles"], serde_json::json!(1));
    }

    #[tokio::test]
    async fn fast_stream_resets_counter() {
        let wd = StreamWatchdog::new(None);
        wd.watch("s2", "IOS", "vidF");
        age_stream(&wd, "s2");
        // Slow window then a fast window: no trigger.
        wd.record_bytes("s2", 6000);
        wd.sample_once();
        wd.record_bytes("s2", 1_000_000);
        wd.sample_once();
        wd.record_bytes("s2", 6000);
        wd.sample_once();
        assert_eq!(wd.total_throttles_detected(), 0);
    }

    #[tokio::test]
    async fn on_throttled_callback_invoked() {
        let wd = StreamWatchdog::new(None);
        let hits = Arc::new(AtomicU64::new(0));
        let hits2 = hits.clone();
        wd.on_throttled(Box::new(move |video_id: &str| {
            assert_eq!(video_id, "vidC");
            hits2.fetch_add(1, Ordering::Relaxed);
        }));
        wd.watch("s3", "WEB", "vidC");
        age_stream(&wd, "s3");
        wd.record_bytes("s3", 6000);
        wd.sample_once();
        wd.record_bytes("s3", 6000);
        wd.sample_once();
        assert_eq!(hits.load(Ordering::Relaxed), 1);
    }

    #[tokio::test]
    async fn rampup_window_is_skipped() {
        let wd = StreamWatchdog::new(None);
        wd.watch("s4", "IOS", "vidR");
        // Age is ~0 — the sampler must skip and NOT count throttle windows.
        wd.record_bytes("s4", 100);
        wd.sample_once();
        wd.record_bytes("s4", 100);
        wd.sample_once();
        assert_eq!(wd.total_throttles_detected(), 0);
    }
}
