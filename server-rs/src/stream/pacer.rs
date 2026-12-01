//! Port of `server/src/slices/stream/pacer.js` — L4 Wi-Fi bufferbloat
//! pacing.
//!
//! * 2-phase token bucket: 256 KiB instant playback burst, then a steady
//!   1.75x-bitrate trickle capped at 64 KiB.
//! * 16 KiB A-MPDU-aligned write quanta.
//! * Shared-tick pacing wheel: a single global 100 ms tick feeds every
//!   paced stream (no per-stream timers) and auto-stops when idle.

use std::collections::HashMap;
use std::io;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll};
use std::time::Duration;

use bytes::Bytes;
use futures::{Stream, StreamExt};
use futures::task::AtomicWaker;

pub const TICK_MS: u64 = 100;
/// 256 KiB instant playback burst (comm8.md Phase 1).
pub const BURST_TOKENS: i64 = 256 * 1024;
/// 64 KiB steady-state token ceiling.
pub const MAX_STEADY_TOKENS: i64 = 64 * 1024;
/// 16 KiB A-MPDU aligned frame quantum (comm8.md Phase 2).
pub const WRITE_QUANTUM: i64 = 16 * 1024;
/// Backpressure release threshold (Node drains the transform callback
/// below 64 KiB buffered).
const BUFFER_RELEASE_BYTES: usize = 64 * 1024;

/// Per-stream pacing state shared with the wheel.
struct PacerShared {
    tokens: AtomicI64,
    is_burst: AtomicBool,
    waker: AtomicWaker,
    tokens_per_tick: i64,
}

impl PacerShared {
    fn new(bitrate_bps: u64) -> Arc<Self> {
        // Phase 2 steady state: 1.75x bitrate, floor 32 KiB/s.
        let bytes_per_sec = (((bitrate_bps / 8) as f64 * 1.75).ceil() as u64).max(32_768);
        let tokens_per_tick = ((bytes_per_sec * TICK_MS + 999) / 1000).max(1) as i64;
        Arc::new(Self {
            tokens: AtomicI64::new(BURST_TOKENS),
            is_burst: AtomicBool::new(true),
            waker: AtomicWaker::new(),
            tokens_per_tick,
        })
    }
}

struct WheelInner {
    tick_ms: u64,
    streams: Mutex<HashMap<u64, Arc<PacerShared>>>,
    running: AtomicBool,
    next_id: AtomicU64,
}

/// Shared-Tick Pacing Wheel (comm8.md Problem 4 / P1): a single global
/// coalesced pacing tick; auto-stops when 0 streams are registered.
pub struct PacingWheel {
    inner: Arc<WheelInner>,
}

impl Default for PacingWheel {
    fn default() -> Self {
        Self::new(TICK_MS)
    }
}

impl PacingWheel {
    pub fn new(tick_ms: u64) -> Self {
        Self {
            inner: Arc::new(WheelInner {
                tick_ms,
                streams: Mutex::new(HashMap::new()),
                running: AtomicBool::new(false),
                next_id: AtomicU64::new(1),
            }),
        }
    }

    fn register(&self, shared: Arc<PacerShared>) -> u64 {
        let id = self.inner.next_id.fetch_add(1, Ordering::Relaxed);
        let should_spawn;
        {
            let mut streams = self.inner.streams.lock().unwrap();
            streams.insert(id, shared);
            should_spawn = !self.inner.running.swap(true, Ordering::SeqCst);
        }
        if should_spawn {
            let inner = self.inner.clone();
            tokio::spawn(async move {
                let mut interval = tokio::time::interval(Duration::from_millis(inner.tick_ms));
                interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
                loop {
                    interval.tick().await;
                    let snapshot: Vec<Arc<PacerShared>> = {
                        let mut streams = inner.streams.lock().unwrap();
                        if streams.is_empty() {
                            // Stop the wheel while nothing is registered.
                            inner.running.store(false, Ordering::SeqCst);
                            break;
                        }
                        streams.values().cloned().collect()
                    };
                    for s in snapshot {
                        // Replenish tokens up to the steady-state ceiling.
                        if !s.is_burst.load(Ordering::Relaxed) {
                            let now = s.tokens.load(Ordering::Relaxed) + s.tokens_per_tick;
                            s.tokens.store(now.min(MAX_STEADY_TOKENS), Ordering::Relaxed);
                        }
                        s.waker.wake();
                    }
                }
            });
        }
        id
    }

    fn unregister(&self, id: u64) {
        self.inner.streams.lock().unwrap().remove(&id);
    }

    #[cfg(test)]
    fn tick_all_for_test(&self) {
        let snapshot: Vec<Arc<PacerShared>> =
            self.inner.streams.lock().unwrap().values().cloned().collect();
        for s in snapshot {
            if !s.is_burst.load(Ordering::Relaxed) {
                let now = s.tokens.load(Ordering::Relaxed) + s.tokens_per_tick;
                s.tokens.store(now.min(MAX_STEADY_TOKENS), Ordering::Relaxed);
            }
            s.waker.wake();
        }
    }
}

/// Bitrate-aware 2-phase token-bucket stream (port of
/// `PacedStreamTransform`).
pub struct PacedStream<S> {
    inner: S,
    shared: Arc<PacerShared>,
    wheel: Arc<WheelInner>,
    registration_id: u64,
    buffer: Vec<Bytes>,
    buffered_bytes: usize,
    /// Inner stream exhausted; drain the remainder.
    ending: bool,
}

impl<S> PacedStream<S>
where
    S: Stream<Item = io::Result<Bytes>> + Unpin + Send,
{
    fn slice_buffer(&mut self, size: usize) -> Bytes {
        if size >= self.buffered_bytes {
            let full = self.concat_buffer();
            return full;
        }
        let mut needed = size;
        let mut parts: Vec<Bytes> = Vec::new();
        while !self.buffer.is_empty() && needed > 0 {
            let head = self.buffer.remove(0);
            if head.len() <= needed {
                needed -= head.len();
                parts.push(head);
            } else {
                parts.push(head.slice(0..needed));
                self.buffer.insert(0, head.slice(needed..));
                needed = 0;
            }
        }
        self.buffered_bytes -= size;
        let mut out = BytesMutHolder::concat(parts);
        out.truncate(size);
        out
    }

    fn concat_buffer(&mut self) -> Bytes {
        let parts = std::mem::take(&mut self.buffer);
        self.buffered_bytes = 0;
        BytesMutHolder::concat(parts)
    }

    fn try_emit(&mut self) -> Option<io::Result<Bytes>> {
        if self.buffered_bytes == 0 {
            return None;
        }
        let tokens = self.shared.tokens.load(Ordering::Relaxed);
        let is_burst = self.shared.is_burst.load(Ordering::Relaxed);

        if is_burst && tokens > 0 {
            // Burst phase: push immediately up to available tokens.
            let to_send = (self.buffered_bytes as i64).min(tokens) as usize;
            let chunk = self.slice_buffer(to_send);
            let new_tokens = tokens - to_send as i64;
            self.shared.tokens.store(new_tokens, Ordering::Relaxed);
            if new_tokens <= 0 {
                self.shared.is_burst.store(false, Ordering::Relaxed);
                self.shared.tokens.store(0, Ordering::Relaxed);
            }
            return Some(Ok(chunk));
        } else if is_burst {
            self.shared.is_burst.store(false, Ordering::Relaxed);
            self.shared.tokens.store(0, Ordering::Relaxed);
        }

        // Steady state: write once tokens >= WRITE_QUANTUM, or drain the
        // remainder while ending.
        let is_ending = self.ending;
        if tokens >= WRITE_QUANTUM || (is_ending && tokens > 0) {
            let to_send = if is_ending {
                (self.buffered_bytes as i64).min(tokens) as usize
            } else {
                (self.buffered_bytes as i64)
                    .min(WRITE_QUANTUM)
                    .min(tokens) as usize
            };
            if to_send > 0 {
                let chunk = self.slice_buffer(to_send);
                self.shared
                    .tokens
                    .store(tokens - to_send as i64, Ordering::Relaxed);
                return Some(Ok(chunk));
            }
        }
        None
    }
}

impl<S> Drop for PacedStream<S> {
    fn drop(&mut self) {
        let mut streams = self.wheel.streams.lock().unwrap();
        streams.remove(&self.registration_id);
    }
}

impl<S> Stream for PacedStream<S>
where
    S: Stream<Item = io::Result<Bytes>> + Unpin + Send,
{
    type Item = io::Result<Bytes>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        // Wheel wakeups drive token replenishment.
        self.shared.waker.register(cx.waker());

        loop {
            // Backpressure: only pull the inner stream while the buffer is
            // below the release threshold.
            while !self.ending && self.buffered_bytes < BUFFER_RELEASE_BYTES {
                match self.inner.poll_next_unpin(cx) {
                    Poll::Ready(Some(Ok(chunk))) => {
                        self.buffered_bytes += chunk.len();
                        self.buffer.push(chunk);
                    }
                    Poll::Ready(Some(Err(err))) => {
                        self.buffer.clear();
                        self.buffered_bytes = 0;
                        return Poll::Ready(Some(Err(err)));
                    }
                    Poll::Ready(None) => {
                        self.ending = true;
                        break;
                    }
                    Poll::Pending => break,
                }
            }

            if let Some(item) = self.try_emit() {
                if self.buffered_bytes == 0 && self.ending {
                    // Drained: end the stream after this chunk.
                    return Poll::Ready(Some(item.map_err(|e| e)));
                }
                return Poll::Ready(Some(item));
            }

            if self.ending && self.buffered_bytes == 0 {
                // Nothing buffered and the inner stream is exhausted.
                return Poll::Ready(None);
            }

            // Waiting on tokens (wheel tick) or more inner data.
            return Poll::Pending;
        }
    }
}

/// Small helper to concatenate owned byte parts.
struct BytesMutHolder;

impl BytesMutHolder {
    fn concat(mut parts: Vec<Bytes>) -> Bytes {
        if parts.is_empty() {
            return Bytes::new();
        }
        if parts.len() == 1 {
            return parts.remove(0);
        }
        let total: usize = parts.iter().map(|p| p.len()).sum();
        let mut out = bytes::BytesMut::with_capacity(total);
        for p in parts {
            out.extend_from_slice(&p);
        }
        out.freeze()
    }
}

/// Gateway integration helper (port of `StreamPacer`).
pub struct StreamPacer {
    wheel: PacingWheel,
}

impl Default for StreamPacer {
    fn default() -> Self {
        Self {
            wheel: PacingWheel::new(TICK_MS),
        }
    }
}

impl StreamPacer {
    pub fn new() -> Self {
        Self::default()
    }

    /// Apply bitrate pacing (the gateway only paces ranges > 256 KiB —
    /// probes bypass entirely, mirroring `isProbeOrSmallRange`).
    pub fn pace<S>(&self, stream: S, bitrate_bps: u64) -> PacedStream<S>
    where
        S: Stream<Item = io::Result<Bytes>> + Unpin + Send + 'static,
    {
        let shared = PacerShared::new(bitrate_bps.max(1));
        let registration_id = self.wheel.register(shared.clone());
        PacedStream {
            inner: stream,
            shared,
            wheel: self.wheel.inner.clone(),
            registration_id,
            buffer: Vec::new(),
            buffered_bytes: 0,
            ending: false,
        }
    }

    pub fn wheel(&self) -> &PacingWheel {
        &self.wheel
    }

    pub fn close(&self) {
        self.wheel.inner.streams.lock().unwrap().clear();
    }
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use futures::channel::mpsc;
    use std::io;

    fn immediate_stream(chunks: Vec<Bytes>) -> impl Stream<Item = io::Result<Bytes>> + Unpin {
        futures::stream::iter(chunks.into_iter().map(Ok).collect::<Vec<_>>())
    }

    #[tokio::test]
    async fn burst_phase_passes_first_256k_immediately() {
        // 512 KiB of data, huge token supply — burst sends up to 256 KiB.
        let data: Vec<Bytes> = (0..8).map(|_| Bytes::from(vec![0u8; 64 * 1024])).collect();
        let total = data.iter().map(|c| c.len()).sum::<usize>();
        let pacer = StreamPacer::new();
        let stream = immediate_stream(data);
        let mut paced = pacer.pace(stream, 160_000);

        let mut got = 0usize;
        while let Some(chunk) = paced.next().await {
            got += chunk.unwrap().len();
            if got >= BURST_TOKENS as usize {
                break;
            }
        }
        // The first 256 KiB burst is available immediately.
        assert_eq!(got, BURST_TOKENS as usize);
        // Steady state is now throttled: the next read should NOT resolve
        // until tokens replenish (the wheel is not ticking here).
        let mut paced = Box::pin(paced);
        match futures::poll!(paced.next()) {
            Poll::Pending => {}
            Poll::Ready(Some(Ok(_))) => panic!("steady-state must wait for tokens"),
            other => panic!("unexpected {other:?}"),
        }
    }

    #[tokio::test]
    async fn steady_state_writes_quantum_per_tick() {
        let data: Vec<Bytes> = (0..64).map(|_| Bytes::from(vec![1u8; 16 * 1024])).collect();
        let pacer = StreamPacer::new();
        let mut paced = pacer.pace(immediate_stream(data), 160_000);

        // Drain the burst.
        let mut got = 0usize;
        while got < BURST_TOKENS as usize {
            let chunk = paced.next().await.unwrap().unwrap();
            got += chunk.len();
        }
        assert_eq!(got, BURST_TOKENS as usize);

        // tokens_per_tick for 160 kbps: bytes/sec = ceil(160000/8 * 1.75) = 35000 → 3500 B/tick.
        // (test floor: max(32768, ...) = 35000 → tokens_per_tick 3500)
        // A wheel tick replenishes 3500 tokens (< 16 KiB quantum → no emit yet).
        pacer.wheel().tick_all_for_test();
        match futures::poll!(paced.next()) {
            Poll::Pending => {}
            other => panic!("3500 tokens < 16384 quantum, expected pending: {other:?}"),
        }
        // Simulate enough ticks (16384/3500 ≈ 5) to cross the quantum.
        for _ in 0..5 {
            pacer.wheel().tick_all_for_test();
        }
        let chunk = paced.next().await.unwrap().unwrap();
        assert!(chunk.len() <= WRITE_QUANTUM as usize, "quantum-capped write");
    }

    #[tokio::test]
    async fn ending_stream_drains_remainder() {
        // 256 KiB + 4 KiB: burst covers 256 KiB, the tail drains in steady.
        let data: Vec<Bytes> = vec![
            Bytes::from(vec![0u8; 256 * 1024]),
            Bytes::from(vec![2u8; 4 * 1024]),
        ];
        let pacer = StreamPacer::new();
        let mut paced = pacer.pace(immediate_stream(data), 32_000);

        let mut total = 0usize;
        while let Some(chunk) = paced.next().await {
            total += chunk.unwrap().len();
        }
        assert_eq!(total, 256 * 1024 + 4 * 1024);
    }

    #[tokio::test]
    async fn token_math_matches_node_formula() {
        let shared = PacerShared::new(160_000);
        // bytes/sec = max(32768, ceil(160000/8 * 1.75)) = 35000
        // tokens/tick = ceil(35000 * 100 / 1000) = 3500
        assert_eq!(shared.tokens_per_tick, 3500);
        assert_eq!(shared.tokens.load(Ordering::Relaxed), BURST_TOKENS);

        let shared2 = PacerShared::new(8_000); // tiny bitrate → floor
        assert_eq!(shared2.tokens_per_tick, 3277); // ceil(32768 * 100 / 1000)
    }

    #[tokio::test]
    async fn wheel_registers_and_unregisters() {
        let data: Vec<Bytes> = vec![Bytes::from(vec![0u8; 4096])];
        let pacer = StreamPacer::new();
        let stream = immediate_stream(data);
        let mut paced = Box::pin(pacer.pace(stream, 160_000));
        // Consume everything; the stream ends and the registration drops
        // with it.
        while paced.next().await.is_some() {}
        drop(paced);
        assert!(pacer.wheel.inner.streams.lock().unwrap().is_empty());
    }

    #[allow(dead_code)]
    fn _mpsc_import_marker(_: mpsc::Sender<()>) {}
}
