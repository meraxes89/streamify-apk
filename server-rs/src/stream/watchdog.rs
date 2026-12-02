//! StreamWatchdog: real-time throughput monitor (comm9.1.md Phase 1).
//! Detects YouTube's silent attestation enforcement (~50 kbps throttle) and
//! signals the health ladder to demote the responsible client persona +
//! evicts the cached resolver URL. 1:1 port of
//! `server/src/slices/stream/watchdog.js`.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio::sync::mpsc;

/// 65 kbps ceiling (YouTube throttles to ~50-55 kbps).
pub const THROTTLE_THRESHOLD_BPS: f64 = 65_000.0;
/// Must sustain the throttle for 2 consecutive windows to trigger.
pub const CONSECUTIVE_WINDOWS_REQUIRED: u32 = 2;
/// Sample every 1 second.
pub const SAMPLE_INTERVAL_MS: u64 = 1000;

struct WatchedStream {
    client_name: String,
    video_id: String,
    bytes_transferred: u64,
    last_bytes: u64,
    consecutive_throttles: u32,
    started_at: Instant,
}

#[derive(Debug, Clone)]
pub struct ThrottleEvent {
    pub stream_id: String,
    pub client_name: String,
    pub video_id: String,
    pub bps: f64,
}

type Subscriber = mpsc::UnboundedSender<ThrottleEvent>;
type HealthHook = Box<dyn Fn(&str) + Send + Sync>;

pub struct StreamWatchdog {
    throttle_bps: f64,
    sample_interval_ms: u64,
    streams: Arc<Mutex<HashMap<String, WatchedStream>>>,
    total_throttles_detected: Arc<AtomicU64>,
    subscribers: Arc<Mutex<Vec<Subscriber>>>,
    health_hook: Arc<Mutex<Option<HealthHook>>>,
}

impl StreamWatchdog {
    /// Create the watchdog and start its 1 s sampling task.
    pub fn new() -> Arc<Self> {
        let watchdog = Arc::new(Self {
            throttle_bps: THROTTLE_THRESHOLD_BPS,
            sample_interval_ms: SAMPLE_INTERVAL_MS,
            streams: Arc::new(Mutex::new(HashMap::new())),
            total_throttles_detected: Arc::new(AtomicU64::new(0)),
            subscribers: Arc::new(Mutex::new(Vec::new())),
            health_hook: Arc::new(Mutex::new(None)),
        });

        let streams = watchdog.streams.clone();
        let total = watchdog.total_throttles_detected.clone();
        let subscribers = watchdog.subscribers.clone();
        let health_hook = watchdog.health_hook.clone();
        let throttle_bps = watchdog.throttle_bps;
        let interval_ms = watchdog.sample_interval_ms;

        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(interval_ms)).await;
                let now = Instant::now();
                let mut throttled: Vec<ThrottleEvent> = Vec::new();
                {
                    let mut guard = streams.lock().unwrap_or_else(|e| e.into_inner());
                    for (stream_id, s) in guard.iter_mut() {
                        let age_ms = now.duration_since(s.started_at).as_millis() as u64;
                        if age_ms < 1500 {
                            // Skip the first 1.5 s for initial TCP ramp-up.
                            s.last_bytes = s.bytes_transferred;
                            continue;
                        }
                        let delta = s.bytes_transferred.saturating_sub(s.last_bytes);
                        s.last_bytes = s.bytes_transferred;
                        // Instantaneous bitrate in bits per second.
                        let bps = delta as f64 * 8.0 * 1000.0 / interval_ms as f64;
                        if bps > 0.0 && bps <= throttle_bps {
                            s.consecutive_throttles += 1;
                            if s.consecutive_throttles >= CONSECUTIVE_WINDOWS_REQUIRED {
                                total.fetch_add(1, Ordering::SeqCst);
                                throttled.push(ThrottleEvent {
                                    stream_id: stream_id.clone(),
                                    client_name: s.client_name.clone(),
                                    video_id: s.video_id.clone(),
                                    bps,
                                });
                                // Reset so we don't spam alerts on the same
                                // stream.
                                s.consecutive_throttles = 0;
                            }
                        } else {
                            s.consecutive_throttles = 0;
                        }
                    }
                }
                if throttled.is_empty() {
                    continue;
                }
                // Fan out to health ladder + eviction subscribers.
                for ev in &throttled {
                    if let Some(hook) = health_hook
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .as_ref()
                    {
                        hook(&ev.client_name);
                    }
                }
                let mut subs = subscribers.lock().unwrap_or_else(|e| e.into_inner());
                subs.retain(|tx| {
                    let mut alive = true;
                    for ev in &throttled {
                        if tx.send(ev.clone()).is_err() {
                            alive = false;
                        }
                    }
                    alive
                });
            }
        });

        watchdog
    }

    /// Install the health-manager throttle recorder (`recordThrottle`).
    pub fn set_health_hook(&self, hook: impl Fn(&str) + Send + Sync + 'static) {
        *self.health_hook.lock().unwrap_or_else(|e| e.into_inner()) = Some(Box::new(hook));
    }

    /// Subscribe to throttle events; the gateway wires this to
    /// `resolver.evict(videoId)`.
    pub fn subscribe(&self) -> mpsc::UnboundedReceiver<ThrottleEvent> {
        let (tx, rx) = mpsc::unbounded_channel();
        self.subscribers
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .push(tx);
        rx
    }

    /// Registers a stream for throughput monitoring.
    pub fn watch(&self, stream_id: &str, client_name: &str, video_id: &str) {
        self.streams
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(
                stream_id.to_string(),
                WatchedStream {
                    client_name: client_name.to_string(),
                    video_id: video_id.to_string(),
                    bytes_transferred: 0,
                    last_bytes: 0,
                    consecutive_throttles: 0,
                    started_at: Instant::now(),
                },
            );
    }

    /// Records bytes transferred for a watched stream.
    pub fn record_bytes(&self, stream_id: &str, bytes: u64) {
        if let Some(s) = self
            .streams
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get_mut(stream_id)
        {
            s.bytes_transferred += bytes;
        }
    }

    /// Unregisters a completed or closed stream.
    pub fn unwatch(&self, stream_id: &str) {
        self.streams
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(stream_id);
    }

    pub fn total_throttles_detected(&self) -> u64 {
        self.total_throttles_detected.load(Ordering::SeqCst)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn detects_sustained_throttle_after_grace_period() {
        let watchdog = StreamWatchdog::new();
        let mut rx = watchdog.subscribe();
        watchdog.watch("s1", "ANDROID", "vidX");

        // Simulate 2.2 seconds of ~50 kbps (6.25 KB/s -> 6250 B/s windows).
        for _ in 0..4 {
            tokio::time::sleep(Duration::from_millis(1050)).await;
            watchdog.record_bytes("s1", 6250);
        }
        let ev = tokio::time::timeout(Duration::from_secs(3), rx.recv()).await;
        assert!(ev.is_ok(), "expected a throttle event");
        let ev = ev.unwrap().unwrap();
        assert_eq!(ev.client_name, "ANDROID");
        assert_eq!(ev.video_id, "vidX");
        assert!(ev.bps <= THROTTLE_THRESHOLD_BPS);
        assert_eq!(watchdog.total_throttles_detected(), 1);
        watchdog.unwatch("s1");
    }

    #[tokio::test]
    async fn fast_streams_do_not_trigger() {
        let watchdog = StreamWatchdog::new();
        let mut rx = watchdog.subscribe();
        watchdog.watch("s2", "IOS", "vidY");
        // 500 kbps sustained.
        for _ in 0..4 {
            tokio::time::sleep(Duration::from_millis(1050)).await;
            watchdog.record_bytes("s2", 62_500);
        }
        let ev = tokio::time::timeout(Duration::from_millis(500), rx.recv()).await;
        assert!(ev.is_err(), "no throttle expected for a fast stream");
        assert_eq!(watchdog.total_throttles_detected(), 0);
    }
}
