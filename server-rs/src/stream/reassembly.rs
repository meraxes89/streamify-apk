//! Single-custodian byte reassembly and single-upstream-stream fanout.
//!
//! Every chunk carries its absolute byte offset (`yt_transport::Segment`).
//! `Reassembly` is the sole owner of un-emitted bytes for a client response:
//! termination (`Complete` / `Truncated`) is unobservable while contiguous
//! payload remains in `pending`, making dropped-buffer bugs unrepresentable.

use std::collections::{BTreeMap, HashMap};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use bytes::Bytes;
use tokio::sync::watch;

use crate::stream::cache_entry::TrackEntry;
use crate::util::CancelToken;
use yt_transport::{MediaHandle, OpenedMediaStream, Segment};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ReadState {
    NeedMore,
    Complete,
    Truncated { expected: u64, actual: u64 },
    Failed(String),
}

/// Offset-keyed, overlap-tolerant, idempotent byte custodian for `[start, end]`.
#[derive(Debug)]
pub struct Reassembly {
    start: u64,
    cursor: u64,
    end: u64,
    pending: BTreeMap<u64, Bytes>,
    sealed: bool,
    error: Option<String>,
}

impl Reassembly {
    pub fn new(start: u64, end: u64) -> Self {
        Self {
            start,
            cursor: start,
            end,
            pending: BTreeMap::new(),
            sealed: false,
            error: None,
        }
    }

    pub fn start(&self) -> u64 {
        self.start
    }

    pub fn cursor(&self) -> u64 {
        self.cursor
    }

    pub fn end(&self) -> u64 {
        self.end
    }

    pub fn expected(&self) -> u64 {
        if self.end >= self.start {
            self.end - self.start + 1
        } else {
            0
        }
    }

    pub fn emitted(&self) -> u64 {
        self.cursor.saturating_sub(self.start)
    }

    /// Ingest an offset-tagged segment. Idempotent and overlap-tolerant.
    pub fn ingest(&mut self, seg: Segment) {
        if seg.bytes.is_empty() || self.cursor > self.end {
            return;
        }
        let seg_start = seg.offset;
        let seg_end = seg_start.saturating_add(seg.bytes.len() as u64);
        if seg_end <= self.cursor || seg_start > self.end {
            return;
        }

        // Trim any prefix already emitted.
        let (key, bytes) = if seg_start < self.cursor {
            let skip = (self.cursor - seg_start) as usize;
            (self.cursor, seg.bytes.slice(skip..))
        } else {
            (seg_start, seg.bytes)
        };

        // Trim any suffix past `self.end`.
        let max_len = (self.end - key + 1) as usize;
        let bytes = if bytes.len() > max_len {
            bytes.slice(..max_len)
        } else {
            bytes
        };
        if bytes.is_empty() {
            return;
        }

        match self.pending.get(&key) {
            Some(existing) if existing.len() >= bytes.len() => {}
            _ => {
                self.pending.insert(key, bytes);
            }
        }
    }

    pub fn seal(&mut self) {
        self.sealed = true;
    }

    pub fn fail(&mut self, err: String) {
        if self.error.is_none() {
            self.error = Some(err);
        }
    }

    /// Pop the next contiguous slice starting at `self.cursor`.
    pub fn next_contiguous(&mut self) -> Option<Bytes> {
        while self.cursor <= self.end {
            let first_key = *self.pending.keys().next()?;
            if first_key > self.cursor {
                return None;
            }
            let seg = self.pending.remove(&first_key)?;
            let seg_end = first_key.saturating_add(seg.len() as u64);
            if seg_end <= self.cursor {
                continue;
            }
            let slice = if first_key < self.cursor {
                seg.slice((self.cursor - first_key) as usize..)
            } else {
                seg
            };
            let remaining = (self.end - self.cursor + 1) as usize;
            let out = if slice.len() > remaining {
                slice.slice(..remaining)
            } else {
                slice
            };
            self.cursor += out.len() as u64;
            return Some(out);
        }
        self.pending.clear();
        None
    }

    fn has_contiguous_pending(&self) -> bool {
        if self.cursor > self.end {
            return false;
        }
        for (&k, v) in &self.pending {
            if k > self.cursor {
                return false;
            }
            if k.saturating_add(v.len() as u64) > self.cursor {
                return true;
            }
        }
        false
    }

    /// Observe stream termination ONLY when no contiguous payload is pending.
    pub fn state(&self) -> ReadState {
        if self.cursor > self.end {
            return ReadState::Complete;
        }
        if self.has_contiguous_pending() {
            return ReadState::NeedMore;
        }
        if let Some(err) = &self.error {
            return ReadState::Failed(err.clone());
        }
        if self.sealed {
            return ReadState::Truncated {
                expected: self.expected(),
                actual: self.emitted(),
            };
        }
        ReadState::NeedMore
    }
}

#[derive(Debug, Default)]
struct UpstreamBuffer {
    segments: Vec<Segment>,
    sealed: bool,
    error: Option<String>,
    total_length: Option<u64>,
}

/// Single open-ended upstream stream per track range, fanning out offset-tagged
/// segments to all active `Reassembly` readers and writing behind to disk cache.
/// Keep at most ~8 MiB of 64 KiB segments in RAM. Older bytes are already on
/// the sparse disk cache, so only readers that have passed them matter.
const MAX_BUFFERED_SEGMENTS: usize = 128;
/// A reader that has not drained for this long is treated as gone.
const READER_IDLE: Duration = Duration::from_secs(10);

pub struct SharedUpstreamStream {
    pub start_offset: u64,
    buf: Mutex<UpstreamBuffer>,
    ver_tx: watch::Sender<u64>,
    pub cancel: CancelToken,
    next_reader_id: AtomicU64,
    /// reader id -> (next segment index, last drain time)
    readers: Mutex<HashMap<u64, (usize, Instant)>>,
}

impl SharedUpstreamStream {
    pub fn start(
        start_offset: u64,
        media: MediaHandle,
        entry: Option<Arc<TrackEntry>>,
    ) -> Arc<Self> {
        let (ver_tx, _ver_rx) = watch::channel(0u64);
        let shared = Arc::new(Self {
            start_offset,
            buf: Mutex::new(UpstreamBuffer::default()),
            ver_tx,
            cancel: CancelToken::new(),
            next_reader_id: AtomicU64::new(0),
            readers: Mutex::new(HashMap::new()),
        });

        let s = shared.clone();
        tokio::spawn(async move {
            let mut stream: OpenedMediaStream = match media.open_stream_from(start_offset).await {
                Ok(opened) => opened,
                Err(err) => {
                    {
                        let mut g = s.buf.lock().unwrap_or_else(|e| e.into_inner());
                        g.error = Some(err);
                    }
                    s.ver_tx.send_modify(|v| *v += 1);
                    return;
                }
            };

            if let Some(total) = stream.content_length {
                {
                    let mut g = s.buf.lock().unwrap_or_else(|e| e.into_inner());
                    g.total_length = Some(total);
                }
                if let Some(ref e) = entry {
                    if e.total_length() == 0 {
                        e.set_total_length(total);
                    }
                }
            }

            while let Some(item) = stream.next_segment().await {
                if s.cancel.is_cancelled() {
                    break;
                }
                match item {
                    Ok(seg) => {
                        if let Some(ref e) = entry {
                            let end = seg.offset + seg.bytes.len() as u64;
                            let _ = e.write_at(seg.bytes.to_vec(), seg.offset).await;
                            e.update_present_blocks(seg.offset, end);
                        }
                        {
                            let mut g = s.buf.lock().unwrap_or_else(|e| e.into_inner());
                            g.segments.push(seg);
                        }
                        s.ver_tx.send_modify(|v| *v += 1);
                    }
                    Err(err) => {
                        {
                            let mut g = s.buf.lock().unwrap_or_else(|e| e.into_inner());
                            g.error = Some(err);
                        }
                        s.ver_tx.send_modify(|v| *v += 1);
                        return;
                    }
                }
            }

            if let Some(ref e) = entry {
                e.save_index_debounced();
            }
            {
                let mut g = s.buf.lock().unwrap_or_else(|e| e.into_inner());
                g.sealed = true;
            }
            s.ver_tx.send_modify(|v| *v += 1);
        });

        shared
    }

    pub fn subscribe(&self) -> watch::Receiver<u64> {
        self.ver_tx.subscribe()
    }

    /// Register a reader before it starts draining. The id replaces a local
    /// segment index so the buffer can be pruned without invalidating readers.
    pub fn attach_reader(&self) -> (u64, watch::Receiver<u64>) {
        let id = self.next_reader_id.fetch_add(1, Ordering::SeqCst);
        self.readers
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(id, (0, Instant::now()));
        (id, self.ver_tx.subscribe())
    }

    /// Snapshot new segments for this reader and prune bytes all live readers
    /// have already consumed. Stale readers are dropped after [READER_IDLE].
    pub fn drain_into(&self, reader_id: u64, reassembly: &mut Reassembly) {
        let mut readers = self.readers.lock().unwrap_or_else(|e| e.into_inner());
        let mut g = self.buf.lock().unwrap_or_else(|e| e.into_inner());
        {
            let reader = readers.entry(reader_id).or_insert((0, Instant::now()));
            reader.1 = Instant::now();
            let mut idx = reader.0;
            while idx < g.segments.len() {
                reassembly.ingest(g.segments[idx].clone());
                idx += 1;
            }
            reader.0 = idx;
        }
        readers.retain(|_, (_, at)| at.elapsed() < READER_IDLE);
        let min_idx = readers
            .values()
            .map(|(idx, _)| *idx)
            .min()
            .unwrap_or(g.segments.len());
        if min_idx > 0 && g.segments.len() > MAX_BUFFERED_SEGMENTS {
            g.segments.drain(..min_idx);
            for (idx, _) in readers.values_mut() {
                *idx -= min_idx;
            }
        }
        if let Some(ref err) = g.error {
            reassembly.fail(err.clone());
        } else if g.sealed {
            reassembly.seal();
        }
    }

    pub fn covers(&self, offset: u64) -> bool {
        let g = self.buf.lock().unwrap_or_else(|e| e.into_inner());
        // A sealed or failed upstream can no longer serve new offsets.
        offset >= self.start_offset && g.error.is_none() && !g.sealed
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn covers_excludes_terminated_upstreams() {
        let (tx, _rx) = watch::channel(0u64);
        let shared = SharedUpstreamStream {
            start_offset: 100,
            buf: Mutex::new(UpstreamBuffer::default()),
            ver_tx: tx,
            cancel: CancelToken::new(),
            next_reader_id: AtomicU64::new(0),
            readers: Mutex::new(HashMap::new()),
        };
        assert!(shared.covers(100));
        shared.buf.lock().unwrap().sealed = true;
        assert!(!shared.covers(100));
        shared.buf.lock().unwrap().sealed = false;
        shared.buf.lock().unwrap().error = Some("upstream failed".into());
        assert!(!shared.covers(100));
    }

    #[test]
    fn reassembly_handles_overlaps_out_of_order_and_boundary_sizes() {
        // Test exact boundary matrix sizes against a reference byte pattern.
        let total = 524_288 + 1024;
        let payload: Vec<u8> = (0..total).map(|i| ((i * 31 + 7) % 251) as u8).collect();
        let ranges = [
            (0u64, 0u64),
            (0, 65_535),
            (0, 65_536),
            (0, 262_143),
            (0, 262_144),
            (0, 262_145),
            (0, 524_287),
            (0, 524_288),
            (262_144, 524_287),
            (65_536, 524_287),
        ];

        for (start, end) in ranges {
            for chunk_size in [13_337usize, 65_536, 131_072] {
                let mut r = Reassembly::new(start, end);
                // Seed an initial 64 KiB probe chunk at offset 0 (overlaps intentionally!).
                r.ingest(Segment {
                    offset: 0,
                    bytes: Bytes::copy_from_slice(&payload[0..65_536]),
                });
                // Feed overlapping chunks in reverse order.
                let mut chunks: Vec<Segment> = (0..payload.len())
                    .step_by(chunk_size)
                    .map(|off| {
                        let hi = (off + chunk_size).min(payload.len());
                        Segment {
                            offset: off as u64,
                            bytes: Bytes::copy_from_slice(&payload[off..hi]),
                        }
                    })
                    .collect();
                chunks.reverse();
                for seg in chunks {
                    r.ingest(seg);
                }
                r.seal();

                let mut out = Vec::new();
                while let Some(b) = r.next_contiguous() {
                    out.extend_from_slice(&b);
                }
                assert_eq!(r.state(), ReadState::Complete);
                assert_eq!(r.emitted(), r.expected());
                assert_eq!(out, payload[start as usize..=end as usize]);
            }
        }
    }

    #[test]
    fn reassembly_detects_truncation_and_never_drops_pending_before_eof() {
        let payload = vec![42u8; 524_288];
        let mut r = Reassembly::new(0, 524_287);
        // Feed 7 x 65536 = 458,752 bytes and seal early.
        for i in 0..7 {
            let off = i * 65_536;
            r.ingest(Segment {
                offset: off as u64,
                bytes: Bytes::copy_from_slice(&payload[off..off + 65_536]),
            });
        }
        r.seal();

        // Even after seal(), pending contiguous data must still drain first.
        let mut out = Vec::new();
        while let Some(b) = r.next_contiguous() {
            out.extend_from_slice(&b);
        }
        assert_eq!(out.len(), 458_752);
        assert_eq!(
            r.state(),
            ReadState::Truncated {
                expected: 524_288,
                actual: 458_752,
            }
        );
    }
}
