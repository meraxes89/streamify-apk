//! L1 SparseBlockCache track entries: disk-backed 256 KiB blocks with
//! positional reads/writes, active fetch windows with watermark tracking,
//! index persistence, and debounced index saves. 1:1 port of
//! `server/src/slices/stream/sparse-block-cache.js` `TrackEntry`/`ActiveFetch`
//! (comm8.md P0). The `SparseBlockCache` manager itself lives in `cache.rs`.

use std::collections::HashMap;
use std::fs::{File, OpenOptions};
use std::io;
use std::os::unix::fs::{FileExt, OpenOptionsExt};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio::sync::watch;

use crate::platform::page_cache;
use crate::stream::resolver::Descriptor;
use crate::util::CancelToken;

pub const BLOCK_SIZE: u64 = 256 * 1024; // 256 KiB
pub const BLOCK_SHIFT: u64 = 18;

pub const BLOCK_EMPTY: u8 = 0;
pub const BLOCK_FETCHING: u8 = 1;
pub const BLOCK_PRESENT: u8 = 2;

pub fn now_millis() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FetchPhase {
    Running,
    Done,
    Failed(String),
}

#[derive(Debug, Clone)]
struct FetchSnapshot {
    written_offset: u64,
    phase: FetchPhase,
}

/// Tracks one coalesced upstream range window (comm8.md Specification).
/// The watermark (`written_offset`) is monotonic; waiters subscribe via a
/// `watch` channel so no progress notification is ever lost.
pub struct ActiveFetch {
    /// Aligned to 256 KiB.
    pub start_offset: u64,
    pub end_offset: u64,
    state_tx: watch::Sender<Arc<FetchSnapshot>>,
    /// Abort flag for the upstream fetch task.
    pub cancel: CancelToken,
    written_offset: AtomicU64,
}

impl ActiveFetch {
    fn new(start_offset: u64, end_offset: u64) -> Arc<Self> {
        let (tx, _rx) = watch::channel(Arc::new(FetchSnapshot {
            written_offset: start_offset,
            phase: FetchPhase::Running,
        }));
        Arc::new(Self {
            start_offset,
            end_offset,
            state_tx: tx,
            cancel: CancelToken::new(),
            written_offset: AtomicU64::new(start_offset),
        })
    }

    pub fn written_offset(&self) -> u64 {
        self.written_offset.load(Ordering::SeqCst)
    }

    pub fn is_done(&self) -> bool {
        !matches!(self.state_tx.borrow().phase, FetchPhase::Running)
    }

    pub fn phase(&self) -> FetchPhase {
        self.state_tx.borrow().phase.clone()
    }

    fn publish(&self, written: u64, phase: FetchPhase) {
        self.written_offset.store(written, Ordering::SeqCst);
        // `send_replace` updates the stored snapshot even when zero receivers
        // are currently subscribed (e.g. before the first `wait_for` call).
        let _ = self.state_tx.send_replace(Arc::new(FetchSnapshot {
            written_offset: written,
            phase,
        }));
    }

    /// Called by the upstream writer after each positional write completes.
    pub fn advance(&self, new_written_offset: u64) {
        self.publish(new_written_offset, FetchPhase::Running);
    }

    pub fn finish(&self) {
        self.publish(self.written_offset(), FetchPhase::Done);
    }

    pub fn fail(&self, err: impl Into<String>) {
        self.publish(self.written_offset(), FetchPhase::Failed(err.into()));
    }

    pub fn abort(&self) {
        self.cancel.cancel();
        // An abort is not a completed window. Waiters must see a failure so
        // nobody serves a short 206 with an unmet Content-Length.
        self.fail("fetch aborted");
    }

    /// Wait until the monotonic written watermark reaches `target_offset`,
    /// the fetch finishes, or the fetch fails.
    pub async fn wait_for(&self, target_offset: u64, signal: &CancelToken) -> io::Result<()> {
        let mut rx = self.state_tx.subscribe();
        loop {
            {
                let snap = rx.borrow().clone();
                if snap.written_offset >= target_offset {
                    return Ok(());
                }
                match &snap.phase {
                    FetchPhase::Done => {
                        // A window can end short at EOF; `end_offset` is the
                        // inclusive last byte. Anything shorter is truncated.
                        if snap.written_offset >= target_offset
                            || snap.written_offset >= self.end_offset.saturating_add(1)
                        {
                            return Ok(());
                        }
                        return Err(io::Error::new(
                            io::ErrorKind::UnexpectedEof,
                            "fetch finished before target offset",
                        ));
                    }
                    FetchPhase::Failed(msg) => {
                        return Err(io::Error::other(msg.clone()))
                    }
                    FetchPhase::Running => {}
                }
            }
            if signal.is_cancelled() {
                return Err(io::Error::new(io::ErrorKind::Interrupted, "Fetch aborted"));
            }
            tokio::select! {
                changed = rx.changed() => {
                    if changed.is_err() {
                        return Err(io::Error::new(
                            io::ErrorKind::UnexpectedEof,
                            "fetch state channel closed",
                        ));
                    }
                }
                _ = signal.cancelled() => {
                    return Err(io::Error::new(io::ErrorKind::Interrupted, "Fetch aborted"));
                }
            }
        }
    }

    /// Resolves when the fetch reaches a terminal phase (Done or Failed).
    pub async fn settled(&self) {
        let mut rx = self.state_tx.subscribe();
        loop {
            if !matches!(rx.borrow().phase, FetchPhase::Running) {
                return;
            }
            if rx.changed().await.is_err() {
                return;
            }
        }
    }
}

/// A (videoId, itag) track: block state, sparse data file, index file and
/// active fetch windows.
pub struct TrackEntry {
    pub video_id: String,
    pub itag: i64,
    pub total_length: Arc<AtomicU64>,
    pub key: String,
    pub dat_path: PathBuf,
    pub idx_path: PathBuf,

    num_blocks: Arc<AtomicU64>,
    /// Shared with the debounced writer so it reads state at write time.
    block_state: Arc<Mutex<Vec<u8>>>,

    file: Mutex<Option<Arc<File>>>,
    /// alignedStartBlock -> ActiveFetch
    pub active_fetches: Mutex<HashMap<u64, Arc<ActiveFetch>>>,
    /// Single-stream open-ended upstream writers (one per sequential playback).
    pub active_upstreams: Mutex<Vec<Arc<crate::stream::reassembly::SharedUpstreamStream>>>,
    pub active_readers: AtomicU64,
    pub last_accessed: AtomicU64,

    index_save_due: Arc<AtomicBool>,
}

impl TrackEntry {
    pub fn new(video_id: &str, itag: i64, total_length: u64, streams_dir: &Path) -> Arc<Self> {
        let key = format!("{}_{}", video_id, itag);
        let entry = Arc::new(Self {
            video_id: video_id.to_string(),
            itag,
            total_length: Arc::new(AtomicU64::new(0)),
            key: key.clone(),
            dat_path: streams_dir.join(format!("{}.dat", key)),
            idx_path: streams_dir.join(format!("{}.idx", key)),
            num_blocks: Arc::new(AtomicU64::new(0)),
            block_state: Arc::new(Mutex::new(Vec::new())),
            file: Mutex::new(None),
            active_fetches: Mutex::new(HashMap::new()),
            active_upstreams: Mutex::new(Vec::new()),
            active_readers: AtomicU64::new(0),
            last_accessed: AtomicU64::new(now_millis()),
            index_save_due: Arc::new(AtomicBool::new(false)),
        });
        if total_length > 0 {
            entry.set_total_length(total_length);
        } else {
            entry.load_index_sync();
        }
        entry
    }

    pub fn total_length(&self) -> u64 {
        self.total_length.load(Ordering::SeqCst)
    }

    pub fn num_blocks(&self) -> u64 {
        self.num_blocks.load(Ordering::SeqCst)
    }

    pub fn set_total_length(&self, len: u64) {
        let current_len = self.total_length();
        if current_len == len && self.num_blocks() > 0 {
            return;
        }
        let new_num_blocks = len.div_ceil(BLOCK_SIZE);
        {
            let mut blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
            blocks.resize(new_num_blocks as usize, BLOCK_EMPTY);
        }
        self.num_blocks.store(new_num_blocks, Ordering::SeqCst);
        self.total_length.store(len, Ordering::SeqCst);
        self.save_index_debounced();
    }

    fn load_index_sync(&self) {
        let Ok(raw) = std::fs::read_to_string(&self.idx_path) else {
            return;
        };
        let Ok(data) = serde_json::from_str::<serde_json::Value>(&raw) else {
            return;
        };
        let total = data.get("totalLength").and_then(|v| v.as_u64()).unwrap_or(0);
        if total == 0 {
            return;
        }
        let new_num_blocks = total.div_ceil(BLOCK_SIZE);
        let mut blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        blocks.clear();
        blocks.resize(new_num_blocks as usize, BLOCK_EMPTY);
        if let Some(arr) = data.get("blocks").and_then(|v| v.as_array()) {
            for (i, b) in arr.iter().enumerate().take(new_num_blocks as usize) {
                blocks[i] = b.as_u64().unwrap_or(0) as u8;
            }
        }
        self.num_blocks.store(new_num_blocks, Ordering::SeqCst);
        self.total_length.store(total, Ordering::SeqCst);
    }

    fn index_payload(&self) -> serde_json::Value {
        let blocks = self
            .block_state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        serde_json::json!({
            "videoId": self.video_id,
            "itag": self.itag,
            "totalLength": self.total_length(),
            "numBlocks": self.num_blocks(),
            "blocks": blocks,
            "updatedAt": now_millis(),
        })
    }

    fn save_index_sync(&self) {
        let _ = std::fs::write(&self.idx_path, self.index_payload().to_string());
    }

    /// Debounced index persistence (100 ms, mirrors the Node debounce).
    /// The payload is built at write time: a state change inside the debounce
    /// window must not be lost by writing an older snapshot.
    pub fn save_index_debounced(&self) {
        if self.index_save_due.swap(true, Ordering::SeqCst) {
            return;
        }
        let due = self.index_save_due.clone();
        let idx_path = self.idx_path.clone();
        let video_id = self.video_id.clone();
        let itag = self.itag;
        let total_length = self.total_length.clone();
        let num_blocks = self.num_blocks.clone();
        let block_state = self.block_state.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(100)).await;
            due.store(false, Ordering::SeqCst);
            let blocks = block_state
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clone();
            let payload = serde_json::json!({
                "videoId": video_id,
                "itag": itag,
                "totalLength": total_length.load(Ordering::SeqCst),
                "numBlocks": num_blocks.load(Ordering::SeqCst),
                "blocks": blocks,
                "updatedAt": now_millis(),
            });
            let _ = std::fs::write(&idx_path, payload.to_string());
        });
    }

    /// Open (or reuse) the sparse data file, then advise sequential access.
    async fn handle(&self) -> io::Result<Arc<File>> {
        self.last_accessed.store(now_millis(), Ordering::SeqCst);
        {
            let guard = self.file.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(f) = guard.as_ref() {
                return Ok(f.clone());
            }
        }
        let path = self.dat_path.clone();
        let f = tokio::task::spawn_blocking(move || {
            OpenOptions::new()
                .read(true)
                .write(true)
                .create(true)
                .truncate(false)
                .mode(0o666)
                .open(path)
        })
        .await
        .map_err(io::Error::other)??;
        {
            use std::os::unix::io::AsRawFd;
            let _ = page_cache::advise_sequential(f.as_raw_fd());
        }
        let f = Arc::new(f);
        let out = {
            let mut guard = self.file.lock().unwrap_or_else(|e| e.into_inner());
            guard.get_or_insert(f.clone()).clone()
        };
        Ok(out)
    }

    /// Positional pread from the (dirty) page cache / flash.
    pub async fn read_at(&self, pos: u64, len: usize) -> io::Result<Vec<u8>> {
        let f = self.handle().await?;
        let mut buf = vec![0u8; len];
        let res = tokio::task::spawn_blocking(move || {
            let n = f.read_at(&mut buf, pos)?;
            Ok::<(usize, Vec<u8>), io::Error>((n, buf))
        })
        .await
        .map_err(io::Error::other)??;
        let (n, mut buf) = res;
        buf.truncate(n);
        Ok(buf)
    }

    /// Positional pwrite into the sparse file (zero file-cursor mutation).
    pub async fn write_at(&self, buf: Vec<u8>, pos: u64) -> io::Result<()> {
        let f = self.handle().await?;
        tokio::task::spawn_blocking(move || f.write_all_at(&buf, pos))
            .await
            .map_err(io::Error::other)?
    }

    pub fn is_range_present(&self, start: u64, end: u64) -> bool {
        let nb = self.num_blocks();
        if nb == 0 {
            return false;
        }
        let start_block = start / BLOCK_SIZE;
        let end_block = end / BLOCK_SIZE;
        if end_block >= nb {
            return false;
        }
        let blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        (start_block..=end_block).all(|b| blocks[b as usize] == BLOCK_PRESENT)
    }

    pub fn is_complete(&self) -> bool {
        let nb = self.num_blocks();
        if nb == 0 {
            return false;
        }
        let blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        blocks.iter().all(|&b| b == BLOCK_PRESENT)
    }

    pub fn present_blocks_count(&self) -> u64 {
        let blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        blocks.iter().filter(|&&b| b == BLOCK_PRESENT).count() as u64
    }

    pub fn update_present_blocks(&self, start_offset: u64, current_cursor: u64) {
        let total = self.total_length();
        let nb = self.num_blocks();
        if total == 0 || nb == 0 {
            return;
        }
        let start_block = start_offset / BLOCK_SIZE;
        let end_block = (current_cursor / BLOCK_SIZE).min(nb.saturating_sub(1));
        let mut blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        for b in start_block..=end_block {
            let block_byte_end = ((b + 1) * BLOCK_SIZE).min(total);
            if current_cursor >= block_byte_end {
                blocks[b as usize] = BLOCK_PRESENT;
            }
        }
    }

    fn reset_fetching_blocks(&self, start_block: u64, num_blocks_to_fetch: u64) {
        let nb = self.num_blocks();
        let limit = if nb > 0 { nb } else { start_block + num_blocks_to_fetch };
        let end = (start_block + num_blocks_to_fetch).min(limit);
        let mut blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        for b in start_block..end {
            if (b as usize) < blocks.len() && blocks[b as usize] == BLOCK_FETCHING {
                blocks[b as usize] = BLOCK_EMPTY;
            }
        }
    }

    pub fn block_state_at(&self, block: u64) -> u8 {
        let blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        blocks.get(block as usize).copied().unwrap_or(BLOCK_EMPTY)
    }

    pub fn find_active_fetch_for(&self, pos: u64) -> Option<Arc<ActiveFetch>> {
        let fetches = self.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
        for fetch in fetches.values() {
            if pos >= fetch.start_offset && pos <= fetch.end_offset {
                return Some(fetch.clone());
            }
            // Near-seek optimization: <= 512 KiB ahead of current watermark.
            if pos > fetch.written_offset()
                && pos - fetch.written_offset() <= 512 * 1024
                && !fetch.is_done()
            {
                return Some(fetch.clone());
            }
        }
        None
    }

    /// Start (or join) an upstream fetch window beginning at `start_block`,
    /// fetching `num_blocks_to_fetch` blocks. Returns the `ActiveFetch`
    /// handle whose watermark waiters wake as bytes land in the cache.
    pub fn start_fetch_window(
        self: &Arc<Self>,
        desc: &Descriptor,
        start_block: u64,
        num_blocks_to_fetch: u64,
    ) -> Arc<ActiveFetch> {
        let start_offset = start_block * BLOCK_SIZE;
        let end_offset = {
            let total = self.total_length();
            if total > 0 {
                ((start_block + num_blocks_to_fetch) * BLOCK_SIZE - 1).min(total - 1)
            } else {
                (start_block + num_blocks_to_fetch) * BLOCK_SIZE - 1
            }
        };

        {
            let fetches = self.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(existing) = fetches.get(&start_block) {
                return existing.clone();
            }
        }

        // Mark blocks as FETCHING (grown to cover unknown-length streams).
        {
            let mut blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
            let nb = self.num_blocks();
            let limit = if nb > 0 { nb } else { start_block + num_blocks_to_fetch };
            let end = (start_block + num_blocks_to_fetch).min(limit);
            for b in start_block..end {
                if b as usize >= blocks.len() {
                    blocks.resize(b as usize + 1, BLOCK_EMPTY);
                }
                if blocks[b as usize] == BLOCK_EMPTY {
                    blocks[b as usize] = BLOCK_FETCHING;
                }
            }
        }

        let fetch = ActiveFetch::new(start_offset, end_offset);
        {
            let mut fetches = self.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
            fetches.insert(start_block, fetch.clone());
        }

        // Upstream fetch task (positional pwrite loop).
        let entry = self.clone();
        let desc = desc.clone();
        let fetch_task = fetch.clone();
        tokio::spawn(async move {
            let mut cursor = start_offset;
            let cancel = fetch_task.cancel.clone();
            let target_url = desc.target_url.clone();

            let ua = desc
                .user_agent
                .as_deref()
                .unwrap_or_else(|| yt_identity::ua_for_client(&desc.client));
            static FALLBACK_MEDIA_TRANSPORT: std::sync::OnceLock<yt_transport::TransportClient> =
                std::sync::OnceLock::new();
            let tc = desc.media_transport.as_deref().unwrap_or_else(|| {
                FALLBACK_MEDIA_TRANSPORT.get_or_init(|| {
                    yt_transport::TransportClient::new(yt_transport::TransportProfile::media_fast())
                        .expect("media_fast transport")
                })
            });
            let handle = match yt_transport::MediaHandle::from_resolved(
                target_url,
                ua.to_string(),
                tc.clone(),
                desc.content_length,
                None,
            ) {
                Ok(h) => h,
                Err(err) => {
                    fetch_task.fail(err);
                    entry.reset_fetching_blocks(start_block, num_blocks_to_fetch);
                    entry.finish_fetch(start_block);
                    return;
                }
            };
            let res = match handle
                .fetch_range(start_offset, end_offset, Duration::from_secs(60))
                .await
            {
                Ok(r) => r,
                Err(err) => {
                    fetch_task.fail(format!("upstream request failed: {}", err));
                    entry.reset_fetching_blocks(start_block, num_blocks_to_fetch);
                    entry.finish_fetch(start_block);
                    return;
                }
            };

            let status = res.status().as_u16();
            if !(200..300).contains(&status) && status != 206 {
                fetch_task.fail(format!("Upstream returned {}", status));
                entry.reset_fetching_blocks(start_block, num_blocks_to_fetch);
                entry.finish_fetch(start_block);
                return;
            }

            if entry.total_length() == 0 {
                if let Some(cr) = res
                    .headers()
                    .get(reqwest::header::CONTENT_RANGE)
                    .and_then(|v| v.to_str().ok())
                {
                    if let Some(total) = parse_total_from_content_range(cr) {
                        entry.set_total_length(total);
                    }
                } else if let Some(cl) = res
                    .headers()
                    .get(reqwest::header::CONTENT_LENGTH)
                    .and_then(|v| v.to_str().ok())
                    .and_then(|v| v.parse::<u64>().ok())
                {
                    entry.set_total_length(start_offset + cl);
                }
            }

            let mut stream = res.bytes_stream();
            use futures::StreamExt;
            while let Some(chunk) = stream.next().await {
                if cancel.is_cancelled() {
                    break;
                }
                let chunk = match chunk {
                    Ok(c) => c,
                    Err(err) => {
                        if !cancel.is_cancelled() {
                            fetch_task.fail(format!("upstream read failed: {}", err));
                            entry.reset_fetching_blocks(start_block, num_blocks_to_fetch);
                        }
                        break;
                    }
                };
                if chunk.is_empty() {
                    continue;
                }
                if entry.write_at(chunk.to_vec(), cursor).await.is_err() {
                    fetch_task.fail("cache write failed");
                    break;
                }
                cursor += chunk.len() as u64;
                fetch_task.advance(cursor);
                entry.update_present_blocks(start_offset, cursor);
            }

            if entry.total_length() > 0 {
                entry.update_present_blocks(start_offset, cursor);
            }
            fetch_task.finish();
            entry.finish_fetch(start_block);
        });

        fetch
    }

    /// Find an active single-stream upstream covering `start_offset`, or start one.
    pub fn get_or_start_upstream(
        self: &Arc<Self>,
        start_offset: u64,
        media: yt_transport::MediaHandle,
    ) -> Arc<crate::stream::reassembly::SharedUpstreamStream> {
        let mut upstreams = self
            .active_upstreams
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        // Drop terminated upstreams instead of accumulating one per seek or
        // upstream failure for the lifetime of the track entry.
        upstreams.retain(|u| u.covers(u.start_offset));
        if let Some(existing) = upstreams.iter().find(|u| u.covers(start_offset)) {
            return existing.clone();
        }
        let created = crate::stream::reassembly::SharedUpstreamStream::start(
            start_offset,
            media,
            Some(self.clone()),
        );
        upstreams.push(created.clone());
        created
    }

    fn finish_fetch(&self, start_block: u64) {
        {
            let mut fetches = self.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
            fetches.remove(&start_block);
        }
        self.save_index_debounced();
    }

    /// Stop the debounced saver, persist, abort fetches, drop the handle.
    pub async fn close(&self) {
        self.index_save_due.store(true, Ordering::SeqCst);
        self.save_index_sync();
        let fetches: Vec<Arc<ActiveFetch>> = {
            let mut fetches = self.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
            let list = fetches.values().cloned().collect();
            fetches.clear();
            list
        };
        for f in fetches {
            f.abort();
        }
        let upstreams: Vec<Arc<crate::stream::reassembly::SharedUpstreamStream>> = {
            let mut guard = self
                .active_upstreams
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            std::mem::take(&mut *guard)
        };
        for u in upstreams {
            u.cancel.cancel();
        }
        let file = {
            let mut guard = self.file.lock().unwrap_or_else(|e| e.into_inner());
            guard.take()
        };
        if let Some(f) = file {
            use std::os::unix::io::AsRawFd;
            let _ = page_cache::advise_dontneed(f.as_raw_fd(), 0, self.total_length(), true);
        }
    }

    /// Pre-fault a present block into RAM asynchronously (L2 page cache).
    pub fn preadvise_block(&self, block_idx: u64) {
        let file = {
            let guard = self.file.lock().unwrap_or_else(|e| e.into_inner());
            guard.clone()
        };
        if let Some(f) = file {
            use std::os::unix::io::AsRawFd;
            let fd = f.as_raw_fd();
            let _ = page_cache::advise_willneed(fd, block_idx * BLOCK_SIZE, BLOCK_SIZE);
        }
    }

    /// Test helper: synchronously persist the index.
    #[cfg(test)]
    pub(crate) fn save_index_sync_for_test(&self) {
        self.save_index_sync();
    }

    /// Test helper: mark byte range as PRESENT.
    #[cfg(test)]
    pub(crate) fn mark_present_for_test(&self, start: u64, end: u64) {
        let start_block = start / BLOCK_SIZE;
        let end_block = end.div_ceil(BLOCK_SIZE) - 1;
        let mut blocks = self.block_state.lock().unwrap_or_else(|e| e.into_inner());
        for b in start_block..=end_block {
            if b as usize >= blocks.len() {
                blocks.resize(b as usize + 1, BLOCK_EMPTY);
            }
            blocks[b as usize] = BLOCK_PRESENT;
        }
    }
}

fn parse_total_from_content_range(cr: &str) -> Option<u64> {
    // "bytes 0-1/12345" -> 12345
    let idx = cr.rfind('/')?;
    cr[idx + 1..].trim().parse::<u64>().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_content_range_total() {
        assert_eq!(parse_total_from_content_range("bytes 0-1/12345"), Some(12345));
        assert_eq!(parse_total_from_content_range("bytes 0-1/*"), None);
    }

    #[test]
    fn abort_publishes_failure_not_success() {
        let fetch = ActiveFetch::new(0, BLOCK_SIZE);
        fetch.abort();
        assert!(matches!(fetch.phase(), FetchPhase::Failed(_)));
    }

    #[tokio::test]
    async fn wait_for_rejects_an_early_done() {
        let fetch = ActiveFetch::new(0, BLOCK_SIZE);
        fetch.advance(128);
        fetch.finish();
        let err = fetch
            .wait_for(BLOCK_SIZE, &crate::util::CancelToken::new())
            .await
            .unwrap_err();
        assert_eq!(err.kind(), std::io::ErrorKind::UnexpectedEof);
    }

    #[test]
    fn block_arithmetic() {
        assert_eq!(BLOCK_SIZE, 262144);
        assert_eq!(BLOCK_SHIFT, 18);
        assert_eq!(524288u64.div_ceil(BLOCK_SIZE), 2);
        assert_eq!(262145u64.div_ceil(BLOCK_SIZE), 2);
    }
}
