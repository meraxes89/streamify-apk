//! P1 Wi-Fi Bufferbloat Pacing (comm8.md Phase 1/2). 1:1 port of
//! `server/src/slices/stream/pacer.js`:
//!
//! - 2-phase token bucket: 256 KiB instant burst (zero TTFA), then steady
//!   state at 1.75x bitrate capped by the 64 KiB token ceiling.
//! - 16 KiB A-MPDU-aligned write quantum in steady state.
//! - Shared-tick pacing wheel: one global 100 ms tick wakes all paced
//!   streams (lets ARM cores enter low-power C-states; prevents per-stream
//!   timer churn).

use std::pin::Pin;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll, Waker};
use std::time::{Duration, Instant};

use futures::Stream;

pub const TICK_MS: u64 = 100;
/// 256 KiB instant playback burst (comm8.md Phase 1).
pub const BURST_TOKENS: u64 = 256 * 1024;
/// 64 KiB steady-state token ceiling.
pub const MAX_STEADY_TOKENS: u64 = 64 * 1024;
/// 16 KiB A-MPDU aligned frame quantum (comm8.md Phase 2).
pub const WRITE_QUANTUM: u64 = 16 * 1024;

struct WheelInner {
    wakers: Mutex<Vec<Waker>>,
    streams: AtomicUsize,
}

/// Shared-tick pacing wheel: a single global 100 ms ticker that wakes every
/// registered paced stream. Auto-stops when no streams are registered.
pub struct PacingWheel {
    tick_ms: u64,
    inner: Arc<WheelInner>,
}

impl PacingWheel {
    pub fn new() -> Arc<Self> {
        Arc::new(Self::start())
    }

    fn start() -> Self {
        let inner = Arc::new(WheelInner {
            wakers: Mutex::new(Vec::new()),
            streams: AtomicUsize::new(0),
        });
        let wheel = Self { tick_ms: TICK_MS, inner: inner.clone() };
        tokio::spawn(async move {
            let mut next = tokio::time::Instant::now();
            loop {
                next += Duration::from_millis(TICK_MS);
                tokio::time::sleep_until(next).await;
                if inner.streams.load(Ordering::SeqCst) == 0 {
                    // Park: nothing registered; check again shortly. Resync
                    // next, otherwise it drifts into the past and every
                    // tick wakes in a tight loop once streams come back.
                    tokio::time::sleep(Duration::from_millis(200)).await;
                    next = tokio::time::Instant::now();
                    continue;
                }
                let wakers: Vec<Waker> = {
                    let mut guard = inner.wakers.lock().unwrap_or_else(|e| e.into_inner());
                    std::mem::take(&mut *guard)
                };
                for w in wakers {
                    w.wake();
                }
            }
        });
        wheel
    }

    pub fn tick_ms(&self) -> u64 {
        self.tick_ms
    }

    fn register(&self, waker: Waker) {
        self.inner
            .wakers
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .push(waker);
    }

    fn stream_added(&self) {
        self.inner.streams.fetch_add(1, Ordering::SeqCst);
    }

    fn stream_removed(&self) {
        self.inner.streams.fetch_sub(1, Ordering::SeqCst);
    }
}

impl Default for PacingWheel {
    fn default() -> Self {
        Self::start()
    }
}

/// Pure token-bucket logic, factored out for unit testing (mirrors the
/// numeric behavior of `PacedStreamTransform.tryFlush`/`onTick`).
#[derive(Debug, Clone)]
pub struct PacerState {
    tokens: u64,
    is_burst_phase: bool,
    bytes_per_sec: u64,
    last_replenish: Instant,
}

impl PacerState {
    pub fn new(bitrate_bps: u64) -> Self {
        let bitrate = if bitrate_bps == 0 { 160_000 } else { bitrate_bps };
        Self {
            tokens: BURST_TOKENS,
            is_burst_phase: true,
            // Phase 2: steady state (1.75x bitrate), 32 KiB/s floor.
            bytes_per_sec: ((bitrate / 8) * 7 / 4).max(32_768),
            last_replenish: Instant::now(),
        }
    }

    pub fn tokens(&self) -> u64 {
        self.tokens
    }

    pub fn is_burst_phase(&self) -> bool {
        self.is_burst_phase
    }

    /// Replenish tokens from elapsed wall time, capped at the steady
    /// ceiling (only outside the burst phase — mirrors `onTick`).
    pub fn replenish(&mut self) {
        if self.is_burst_phase {
            return;
        }
        let elapsed = self.last_replenish.elapsed().as_millis() as u64;
        self.last_replenish = Instant::now();
        let add = self.bytes_per_sec * elapsed / 1000;
        self.tokens = (self.tokens + add).min(MAX_STEADY_TOKENS);
    }

    /// Decide how many bytes to release for the given buffered amount.
    /// Returns 0 when the caller must wait for the next tick.
    pub fn release(&mut self, buffered: u64, is_ending: bool) -> u64 {
        if self.is_burst_phase {
            if self.tokens > 0 {
                let to_send = buffered.min(self.tokens);
                self.tokens -= to_send;
                if self.tokens == 0 {
                    self.is_burst_phase = false;
                }
                return to_send;
            }
            self.is_burst_phase = false;
        }

        // Steady state: write once tokens >= WRITE_QUANTUM (or any tokens
        // while ending).
        if self.tokens >= WRITE_QUANTUM || (is_ending && self.tokens > 0) {
            let to_send = if is_ending {
                buffered.min(self.tokens)
            } else {
                buffered.min(WRITE_QUANTUM).min(self.tokens)
            };
            self.tokens -= to_send;
            return to_send;
        }
        0
    }
}

/// Paced byte stream: wraps an inner byte stream with the 2-phase token
/// bucket. Poll-driven equivalent of `PacedStreamTransform`.
pub struct PacedStream<S>
where
    S: Stream<Item = std::io::Result<bytes::Bytes>>,
{
    inner: Pin<Box<S>>,
    state: PacerState,
    buffer: Vec<bytes::Bytes>,
    buffered_bytes: u64,
    inner_done: bool,
    wheel: Arc<PacingWheel>,
    signal: crate::util::CancelToken,
    registered: bool,
    emitted: u64,
}

impl<S> PacedStream<S>
where
    S: Stream<Item = std::io::Result<bytes::Bytes>>,
{
    pub fn new(inner: S, bitrate_bps: u64, wheel: Arc<PacingWheel>, signal: crate::util::CancelToken) -> Self {
        wheel.stream_added();
        Self {
            inner: Box::pin(inner),
            state: PacerState::new(bitrate_bps),
            buffer: Vec::new(),
            buffered_bytes: 0,
            inner_done: false,
            wheel,
            signal,
            registered: false,
            emitted: 0,
        }
    }

    fn take_from_buffer(&mut self, size: u64) -> bytes::Bytes {
        let mut remaining = size as usize;
        let mut parts: Vec<bytes::Bytes> = Vec::new();
        while remaining > 0 && !self.buffer.is_empty() {
            let mut head = self.buffer.remove(0);
            if head.len() <= remaining {
                remaining -= head.len();
                parts.push(head);
            } else {
                let split = head.split_to(remaining);
                remaining = 0;
                parts.push(split);
                self.buffer.insert(0, head);
            }
        }
        self.buffered_bytes = self.buffered_bytes.saturating_sub(size);
        let mut out = bytes::BytesMut::new();
        for p in parts {
            out.extend_from_slice(&p);
        }
        bytes::Bytes::from(out)
    }

    fn try_flush(&mut self) -> Option<bytes::Bytes> {
        let is_ending = self.inner_done;
        if self.buffered_bytes > 0 {
            let to_send = self.state.release(self.buffered_bytes, is_ending);
            if to_send == 0 {
                return None;
            }
            let chunk = self.take_from_buffer(to_send);
            self.emitted += chunk.len() as u64;
            return Some(chunk);
        }
        None
    }
}

impl<S> Drop for PacedStream<S>
where
    S: Stream<Item = std::io::Result<bytes::Bytes>>,
{
    fn drop(&mut self) {
        self.wheel.stream_removed();
    }
}

impl<S> Stream for PacedStream<S>
where
    S: Stream<Item = std::io::Result<bytes::Bytes>>,
{
    type Item = std::io::Result<bytes::Bytes>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        let this = &mut *self;
        if this.signal.is_cancelled() {
            return Poll::Ready(None);
        }

        // Pull from the inner stream while the buffer is below the 64 KiB
        // backpressure threshold (Node releases transform backpressure
        // below 64 KiB).
        while !this.inner_done && this.buffered_bytes < 64 * 1024 {
            match this.inner.as_mut().poll_next(cx) {
                Poll::Ready(Some(Ok(chunk))) => {
                    if !chunk.is_empty() {
                        this.buffered_bytes += chunk.len() as u64;
                        this.buffer.push(chunk);
                    }
                }
                Poll::Ready(Some(Err(err))) => {
                    // Drain any already-parsed buffered data first, then
                    // propagate the error.
                    if let Some(chunk) = this.try_flush() {
                        return Poll::Ready(Some(Ok(chunk)));
                    }
                    return Poll::Ready(Some(Err(err)));
                }
                Poll::Ready(None) => {
                    this.inner_done = true;
                    break;
                }
                Poll::Pending => break,
            }
        }

        // Replenish tokens from elapsed time, then attempt a flush.
        this.state.replenish();
        if let Some(chunk) = this.try_flush() {
            return Poll::Ready(Some(Ok(chunk)));
        }

        // Ending with a drained buffer: complete.
        if this.inner_done && this.buffered_bytes == 0 {
            return Poll::Ready(None);
        }

        // Out of tokens: wait for the next shared wheel tick.
        this.wheel.register(cx.waker().clone());
        Poll::Pending
    }
}

/// Zero-byte pacing gate (`Governor`). Owns NO bytes — yields permission to
/// emit `n` bytes according to the 2-phase token bucket so `Reassembly`
/// remains the sole custodian of bytes.
pub struct Governor {
    state: PacerState,
    wheel: Arc<PacingWheel>,
    signal: crate::util::CancelToken,
}

impl Governor {
    pub fn new(bitrate_bps: u64, wheel: Arc<PacingWheel>, signal: crate::util::CancelToken) -> Self {
        Self {
            state: PacerState::new(bitrate_bps),
            wheel,
            signal,
        }
    }

    /// Wait until the token bucket permits emitting `n` bytes.
    /// Returns `false` if cancelled.
    pub async fn permit(&mut self, n: usize) -> bool {
        if n == 0 {
            return true;
        }
        let mut remaining = n as u64;
        while remaining > 0 {
            if self.signal.is_cancelled() {
                return false;
            }
            self.state.replenish();
            let allowed = self.state.release(remaining, false);
            if allowed > 0 {
                remaining = remaining.saturating_sub(allowed);
                if remaining == 0 {
                    return true;
                }
            }
            let sleep_ms = self.wheel.tick_ms().max(10);
            tokio::select! {
                _ = self.signal.cancelled() => return false,
                _ = tokio::time::sleep(Duration::from_millis(sleep_ms)) => {}
            }
        }
        true
    }
}

/// Gateway integration helper with media-aware pacing bypass
/// (comm11.md Pillar D: pacing reserved for bulk/video; audio streams get
/// the 2-phase pacing by default like the Node gateway applies).
#[derive(Clone)]
pub struct StreamPacer {
    wheel: Arc<PacingWheel>,
    default_policy: String,
}

impl StreamPacer {
    pub fn new() -> Self {
        Self {
            wheel: PacingWheel::new(),
            default_policy: "standard".to_string(),
        }
    }

    pub fn wheel(&self) -> Arc<PacingWheel> {
        self.wheel.clone()
    }

    /// Determine whether pacing applies. The Node default (`forcePacing:
    /// true` at the gateway call site) paces every large stream.
    pub fn should_pace(&self, media: Option<&str>, is_bulk: Option<bool>, pacing_policy: Option<&str>, force_pacing: bool) -> bool {
        if force_pacing {
            return true;
        }
        let policy = pacing_policy.unwrap_or(&self.default_policy);
        if policy == "off" {
            return false;
        }
        let media = media.unwrap_or("");
        if media == "loopback" || media == "wired" {
            return false;
        }
        if let Some(is_bulk) = is_bulk {
            if !is_bulk {
                return false;
            }
        }
        true
    }

    /// Wrap a byte stream with the pacing transform.
    pub fn pace<S>(&self, stream: S, bitrate_bps: u64, signal: crate::util::CancelToken) -> PacedStream<S>
    where
        S: Stream<Item = std::io::Result<bytes::Bytes>>,
    {
        PacedStream::new(stream, bitrate_bps, self.wheel.clone(), signal)
    }

    /// Create a zero-byte `Governor` gate for a single response stream.
    pub fn governor(&self, bitrate_bps: u64, signal: crate::util::CancelToken) -> Governor {
        Governor::new(bitrate_bps, self.wheel.clone(), signal)
    }

    pub fn close(&self) {
        // The wheel task parks itself when no streams are registered.
    }
}

impl Default for StreamPacer {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn burst_phase_releases_up_to_256kib_instantly() {
        let mut p = PacerState::new(160_000);
        assert!(p.is_burst_phase());
        let n = p.release(300 * 1024, false);
        assert_eq!(n, 256 * 1024);
        assert!(!p.is_burst_phase());
        // Burst exhausted: steady state requires quantum-sized tokens.
        assert_eq!(p.release(64 * 1024, false), 0);
    }

    #[test]
    fn steady_state_respects_quantum() {
        let mut p = PacerState::new(160_000);
        // burn the burst
        let _ = p.release(256 * 1024, false);
        assert_eq!(p.release(1024, false), 0);
        // Tokens replenish with time (160kbps * 1.75 / 8 = 35000 B/s);
        // simulate one 100ms tick of replenishment.
        p.last_replenish = Instant::now() - Duration::from_millis(100);
        p.replenish();
        // ~3500 tokens < 16 KiB quantum -> still no release.
        assert_eq!(p.release(64 * 1024, false), 0);
        // Simulate 500ms of replenishment: 17.5KiB > quantum.
        p.last_replenish = Instant::now() - Duration::from_millis(500);
        p.replenish();
        let n = p.release(64 * 1024, false);
        assert_eq!(n, 16 * 1024);
        // Token ceiling is 64 KiB.
        p.last_replenish = Instant::now() - Duration::from_secs(10);
        p.replenish();
        assert!(p.tokens() <= 64 * 1024);
    }

    #[test]
    fn ending_releases_any_available_tokens() {
        let mut p = PacerState::new(160_000);
        let _ = p.release(256 * 1024, false);
        p.last_replenish = Instant::now() - Duration::from_millis(100);
        p.replenish();
        let n = p.release(1024, true);
        assert!(n > 0 && n <= 1024);
    }

    #[test]
    fn bytes_per_sec_uses_1_75x_bitrate_with_floor() {
        let p = PacerState::new(160_000);
        assert_eq!(p.bytes_per_sec, 35_000);
        let low = PacerState::new(8_000);
        assert_eq!(low.bytes_per_sec, 32_768);
        let zero = PacerState::new(0);
        assert_eq!(zero.bytes_per_sec, 35_000); // defaults to 160kbps
    }

    #[tokio::test]
    async fn paced_stream_bursts_first_chunk_then_waits() {
        use futures::StreamExt;
        let wheel = PacingWheel::new();
        let signal = crate::util::CancelToken::new();
        let data = bytes::Bytes::from(vec![7u8; 64 * 1024]);
        let src = futures::stream::iter(vec![
            Ok::<_, std::io::Error>(data.clone()),
            Ok(data),
        ]);
        let paced = PacedStream::new(src, 160_000, wheel, signal);
        tokio::pin!(paced);
        // First read: burst tokens cover the full 64 KiB.
        let first = tokio::time::timeout(Duration::from_millis(500), paced.next()).await;
        let chunk = first.expect("first chunk within burst").unwrap().unwrap();
        assert_eq!(chunk.len(), 64 * 1024);
        // Second chunk: also within the 256 KiB burst.
        let second = tokio::time::timeout(Duration::from_millis(500), paced.next()).await;
        let chunk2 = second.expect("second chunk within burst").unwrap().unwrap();
        assert_eq!(chunk2.len(), 64 * 1024);
        // Stream completes.
        let third = tokio::time::timeout(Duration::from_millis(500), paced.next()).await;
        assert!(third.unwrap().is_none());
    }

    #[tokio::test]
    async fn paced_stream_conserves_bytes_when_splitting_large_chunks() {
        use futures::StreamExt;
        let wheel = PacingWheel::new();
        let signal = crate::util::CancelToken::new();
        // Two 256 KiB chunks = 512 KiB total (exceeds 256 KiB burst, forcing splits).
        let c1 = bytes::Bytes::from(vec![0xAAu8; 256 * 1024]);
        let c2 = bytes::Bytes::from(vec![0xBBu8; 256 * 1024]);
        let src = futures::stream::iter(vec![Ok::<_, std::io::Error>(c1), Ok(c2)]);
        // High bitrate so steady-state replenishment completes quickly in test.
        let paced = PacedStream::new(src, 10_000_000, wheel, signal);
        tokio::pin!(paced);
        let mut total = 0usize;
        while let Some(item) = paced.next().await {
            total += item.unwrap().len();
        }
        assert_eq!(total, 512 * 1024);
    }
}
