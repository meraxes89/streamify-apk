//! Port of `server/src/slices/stream/sparse-block-cache.js` — L1.
//!
//! * 256 KiB block-granular disk cache with `.dat` (sparse payload) +
//!   `.idx` (block-state index) files under the streams data dir.
//! * Positional `pwrite`/`pread` (zero file-cursor mutation).
//! * `ActiveFetch` coalesced upstream range windows with a monotonic
//!   byte watermark; readers may attach mid-flight.
//! * Cache hits consume zero admission permits.
//! * Value-based segmented LRU eviction with water-level hysteresis.

use std::collections::HashMap;
use std::io;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, Weak};
use std::task::{Context, Poll};
use std::time::Duration;

use bytes::Bytes;
use futures::{Stream, StreamExt};
use tokio::sync::{watch, OnceCell};
use tokio_util::sync::CancellationToken;

use super::{BLOCK_EMPTY, BLOCK_FETCHING, BLOCK_PRESENT, BLOCK_SIZE, StreamDescriptor};

const CHROME_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";

// ---------------------------------------------------------------------------
// Positional file IO
// ---------------------------------------------------------------------------

/// Positional async `pread`/`pwrite` wrapper around a `std::fs::File`
/// (the Rust equivalent of Node's `fh.read(buf, 0, len, position)` /
/// `fh.write(value, 0, len, position)`).
#[derive(Debug)]
pub struct PFile {
    #[cfg(unix)]
    file: std::fs::File,
    #[cfg(not(unix))]
    lock: Mutex<std::fs::File>,
}

impl PFile {
    /// Open read-write, creating if missing (mode 0o666, like Node).
    pub async fn open(path: &Path) -> io::Result<Arc<Self>> {
        let path = path.to_path_buf();
        let file = tokio::task::spawn_blocking(move || {
            #[cfg(unix)]
            {
                use std::os::unix::fs::OpenOptionsExt;
                std::fs::OpenOptions::new()
                    .read(true)
                    .write(true)
                    .create(true)
                    .mode(0o666)
                    .open(&path)
            }
            #[cfg(not(unix))]
            {
                std::fs::OpenOptions::new()
                    .read(true)
                    .write(true)
                    .create(true)
                    .open(&path)
            }
        })
        .await
        .map_err(io::Error::other)??;
        Ok(Arc::new(Self::from_file(file)))
    }

    #[cfg(unix)]
    fn from_file(file: std::fs::File) -> Self {
        Self { file }
    }

    #[cfg(not(unix))]
    fn from_file(file: std::fs::File) -> Self {
        Self {
            lock: Mutex::new(file),
        }
    }

    /// Positional read. Returns up to `len` bytes starting at `pos`.
    pub async fn read_at(self: &Arc<Self>, pos: u64, len: usize) -> io::Result<Bytes> {
        let this = self.clone();
        tokio::task::spawn_blocking(move || this.read_at_blocking(pos, len))
            .await
            .map_err(io::Error::other)?
    }

    #[cfg(unix)]
    fn read_at_blocking(&self, pos: u64, len: usize) -> io::Result<Bytes> {
        use std::os::unix::fs::FileExt;
        let mut buf = vec![0u8; len];
        let n = self.file.read_at(&mut buf, pos)?;
        buf.truncate(n);
        Ok(Bytes::from(buf))
    }

    #[cfg(not(unix))]
    fn read_at_blocking(&self, pos: u64, len: usize) -> io::Result<Bytes> {
        use std::io::{Read, Seek, SeekFrom};
        let mut f = self.lock.lock().unwrap();
        f.seek(SeekFrom::Start(pos))?;
        let mut buf = vec![0u8; len];
        let mut read = 0;
        while read < len {
            match f.read(&mut buf[read..]) {
                Ok(0) => break,
                Ok(n) => read += n,
                Err(ref e) if e.kind() == io::ErrorKind::Interrupted => {}
                Err(e) => return Err(e),
            }
        }
        buf.truncate(read);
        Ok(Bytes::from(buf))
    }

    /// Positional write.
    pub async fn write_at(self: &Arc<Self>, pos: u64, data: Bytes) -> io::Result<()> {
        let this = self.clone();
        tokio::task::spawn_blocking(move || this.write_at_blocking(pos, &data))
            .await
            .map_err(io::Error::other)?
    }

    #[cfg(unix)]
    fn write_at_blocking(&self, pos: u64, data: &[u8]) -> io::Result<()> {
        use std::os::unix::fs::FileExt;
        self.file.write_all_at(data, pos)
    }

    #[cfg(not(unix))]
    fn write_at_blocking(&self, pos: u64, data: &[u8]) -> io::Result<()> {
        use std::io::{Seek, SeekFrom, Write};
        let mut f = self.lock.lock().unwrap();
        f.seek(SeekFrom::Start(pos))?;
        f.write_all(data)
    }

    /// Best-effort `posix_fadvise` (port of `pageCache.adviseSequential`).
    pub fn advise_sequential(&self) {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            use std::os::unix::io::AsRawFd;
            unsafe {
                libc::posix_fadvise(self.file.as_raw_fd(), 0, 0, libc::POSIX_FADV_SEQUENTIAL);
            }
        }
    }

    /// Best-effort `posix_fadvise(WILLNEED)` (port of
    /// `pageCache.adviseWillNeed`).
    pub fn advise_will_need(&self, offset: u64, len: u64) {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            use std::os::unix::io::AsRawFd;
            unsafe {
                libc::posix_fadvise(
                    self.file.as_raw_fd(),
                    offset as i64,
                    len as i64,
                    libc::POSIX_FADV_WILLNEED,
                );
            }
        }
    }

    /// Best-effort dirty flush + `posix_fadvise(DONTNEED)` (port of
    /// `pageCache.adviseDontNeed`).
    pub fn advise_dont_need(&self, offset: u64, len: u64) {
        #[cfg(target_os = "linux")]
        {
            use std::os::unix::io::AsRawFd;
            unsafe {
                libc::sync_file_range(
                    self.file.as_raw_fd(),
                    offset as i64,
                    len as i64,
                    libc::SYNC_FILE_RANGE_WRITE,
                );
                libc::posix_fadvise(
                    self.file.as_raw_fd(),
                    offset as i64,
                    len as i64,
                    libc::POSIX_FADV_DONTNEED,
                );
            }
        }
        #[cfg(all(unix, not(target_os = "linux")))]
        {
            use std::os::unix::io::AsRawFd;
            unsafe {
                libc::posix_fadvise(
                    self.file.as_raw_fd(),
                    offset as i64,
                    len as i64,
                    libc::POSIX_FADV_DONTNEED,
                );
            }
        }
    }
}

// ---------------------------------------------------------------------------
// ActiveFetch
// ---------------------------------------------------------------------------

#[derive(Clone, Debug)]
struct FetchProgress {
    written_offset: u64,
    done: bool,
    error: Option<String>,
}

/// One coalesced upstream range window (port of the Node `ActiveFetch`).
///
/// The upstream writer advances a monotonic byte watermark; waiters block
/// on a `tokio::sync::watch` channel until the watermark passes their
/// target offset (or the fetch finishes/fails).
pub struct ActiveFetch {
    start_offset: u64,
    end_offset: u64,
    progress_tx: watch::Sender<FetchProgress>,
    /// Aborts the in-flight upstream HTTP request.
    pub cancel: CancellationToken,
    /// Never incremented (parity with Node, which leaves it at zero and
    /// therefore lets the idle-reader reaper abort all fetches).
    pub active_readers: AtomicI64,
}

impl ActiveFetch {
    fn new(start_offset: u64, end_offset: u64) -> Arc<Self> {
        let (tx, _rx) = watch::channel(FetchProgress {
            written_offset: start_offset,
            done: false,
            error: None,
        });
        Arc::new(Self {
            start_offset,
            end_offset,
            progress_tx: tx,
            cancel: CancellationToken::new(),
            active_readers: AtomicI64::new(0),
        })
    }

    pub fn start_offset(&self) -> u64 {
        self.start_offset
    }

    pub fn end_offset(&self) -> u64 {
        self.end_offset
    }

    pub fn written_offset(&self) -> u64 {
        self.progress_tx.borrow().written_offset
    }

    pub fn is_done(&self) -> bool {
        self.progress_tx.borrow().done
    }

    /// Called by the upstream writer after each `pwrite` completes.
    fn advance(&self, new_written_offset: u64) {
        self.progress_tx.send_modify(|st| {
            if new_written_offset > st.written_offset {
                st.written_offset = new_written_offset;
            }
        });
    }

    fn finish(&self) {
        self.progress_tx.send_modify(|st| st.done = true);
    }

    fn fail(&self, err: String) {
        self.progress_tx.send_modify(|st| {
            st.error = Some(err);
            st.done = true;
        });
    }

    /// Abort the upstream fetch (port of `ActiveFetch.abort(reason)`).
    pub fn abort(&self, reason: &str) {
        self.cancel.cancel();
        self.fail(reason.to_string());
    }

    /// Wait until `target` bytes have been written (monotonic watermark).
    pub async fn wait_for(&self, target: u64, signal: &CancellationToken) -> Result<(), String> {
        let mut rx = self.progress_tx.subscribe();
        loop {
            {
                let st = rx.borrow();
                if let Some(e) = &st.error {
                    return Err(e.clone());
                }
                if st.done || st.written_offset >= target {
                    return Ok(());
                }
            }
            tokio::select! {
                changed = rx.changed() => {
                    if changed.is_err() {
                        // Sender dropped: resolve with the last known state.
                        let st = rx.borrow();
                        if let Some(e) = &st.error {
                            return Err(e.clone());
                        }
                        if st.done || st.written_offset >= target {
                            return Ok(());
                        }
                        return Err("Fetch writer dropped".to_string());
                    }
                }
                _ = signal.cancelled() => {
                    return Err("Fetch aborted".to_string());
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// TrackEntry
// ---------------------------------------------------------------------------

#[derive(Debug, Default, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct IndexFile {
    video_id: String,
    itag: u32,
    total_length: u64,
    num_blocks: usize,
    blocks: Vec<u8>,
    updated_at: i64,
}

struct TrackInner {
    total_length: u64,
    num_blocks: usize,
    block_state: Vec<u8>,
    /// aligned start block -> ActiveFetch
    active_fetches: HashMap<u64, Arc<ActiveFetch>>,
}

/// Manages block state and file handles for a single (videoId, itag)
/// stream (port of the Node `TrackEntry`).
pub struct TrackEntry {
    pub video_id: String,
    pub itag: u32,
    key: String,
    dat_path: PathBuf,
    idx_path: PathBuf,
    inner: Mutex<TrackInner>,
    file: OnceCell<Arc<PFile>>,
    pub last_accessed_ms: AtomicU64,
    pub active_readers: AtomicI64,
    save_scheduled: AtomicBool,
    http: reqwest::Client,
}

impl TrackEntry {
    fn new(video_id: String, itag: u32, total_length: u64, streams_dir: &Path) -> Arc<Self> {
        let key = format!("{video_id}_{itag}");
        let dat_path = streams_dir.join(format!("{key}.dat"));
        let idx_path = streams_dir.join(format!("{key}.idx"));
        let entry = Arc::new(Self {
            video_id,
            itag,
            key,
            dat_path,
            idx_path,
            inner: Mutex::new(TrackInner {
                total_length,
                num_blocks: blocks_for(total_length),
                block_state: vec![BLOCK_EMPTY; blocks_for(total_length)],
                active_fetches: HashMap::new(),
            }),
            file: OnceCell::new(),
            last_accessed_ms: AtomicU64::new(crate::util::epoch_ms() as u64),
            active_readers: AtomicI64::new(0),
            save_scheduled: AtomicBool::new(false),
            http: crate::state::shared_http_client(),
        });
        entry.load_index_sync();
        entry
    }

    fn load_index_sync(&self) {
        let Ok(raw) = std::fs::read_to_string(&self.idx_path) else {
            return;
        };
        let Ok(data) = serde_json::from_str::<IndexFile>(&raw) else {
            return; // index will be regenerated
        };
        if data.total_length > 0 {
            let mut inner = self.inner.lock().unwrap();
            inner.total_length = data.total_length;
            inner.num_blocks = blocks_for(data.total_length);
            let mut block_state = vec![BLOCK_EMPTY; inner.num_blocks];
            for (i, b) in data.blocks.iter().enumerate() {
                if i >= inner.num_blocks {
                    break;
                }
                block_state[i] = *b;
            }
            inner.block_state = block_state;
        }
    }

    fn save_index_sync(&self) {
        let snapshot = {
            let inner = self.inner.lock().unwrap();
            IndexFile {
                video_id: self.video_id.clone(),
                itag: self.itag,
                total_length: inner.total_length,
                num_blocks: inner.num_blocks,
                blocks: inner.block_state.clone(),
                updated_at: crate::util::epoch_ms(),
            }
        };
        if let Ok(json) = serde_json::to_string(&snapshot) {
            let path = self.idx_path.clone();
            let _ = std::fs::write(path, json);
        }
    }

    fn save_index_debounced(self: &Arc<Self>) {
        if self.save_scheduled.swap(true, Ordering::SeqCst) {
            return;
        }
        let entry = self.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(100)).await;
            entry.save_scheduled.store(false, Ordering::SeqCst);
            entry.save_index_sync();
        });
    }

    fn set_total_length(self: &Arc<Self>, len: u64) {
        let resize = {
            let mut inner = self.inner.lock().unwrap();
            if inner.total_length == len && inner.num_blocks > 0 {
                false
            } else {
                inner.total_length = len;
                let new_num_blocks = blocks_for(len);
                if new_num_blocks != inner.num_blocks {
                    let old = std::mem::take(&mut inner.block_state);
                    let mut block_state = vec![BLOCK_EMPTY; new_num_blocks];
                    let n = old.len().min(new_num_blocks);
                    block_state[..n].copy_from_slice(&old[..n]);
                    inner.block_state = block_state;
                    inner.num_blocks = new_num_blocks;
                }
                true
            }
        };
        if resize {
            self.save_index_debounced();
        }
    }

    async fn get_handle(self: &Arc<Self>) -> io::Result<Arc<PFile>> {
        self.last_accessed_ms
            .store(crate::util::epoch_ms() as u64, Ordering::Relaxed);
        let path = self.dat_path.clone();
        let handle = self
            .file
            .get_or_try_init(|| PFile::open(&path))
            .await
            .map(|f| {
                f.advise_sequential();
                f.clone()
            })?;
        Ok(handle)
    }

    pub fn total_length(&self) -> u64 {
        self.inner.lock().unwrap().total_length
    }

    pub fn num_blocks(&self) -> usize {
        self.inner.lock().unwrap().num_blocks
    }

    pub fn block_state(&self, block: usize) -> u8 {
        let inner = self.inner.lock().unwrap();
        inner.block_state.get(block).copied().unwrap_or(BLOCK_EMPTY)
    }

    pub fn present_blocks_count(&self) -> usize {
        let inner = self.inner.lock().unwrap();
        inner.block_state.iter().filter(|b| **b == BLOCK_PRESENT).count()
    }

    pub fn active_fetches_count(&self) -> usize {
        self.inner.lock().unwrap().active_fetches.len()
    }

    /// Test seam: force a block-state vector (grows/shrinks to `states`).
    #[cfg(test)]
    pub(crate) fn set_block_states_for_test(&self, states: Vec<u8>) {
        let mut inner = self.inner.lock().unwrap();
        inner.block_state = states;
        if inner.num_blocks != inner.block_state.len() {
            inner.num_blocks = inner.block_state.len();
        }
    }

    pub fn is_complete(&self) -> bool {
        let inner = self.inner.lock().unwrap();
        inner.num_blocks > 0 && inner.block_state.iter().all(|b| *b == BLOCK_PRESENT)
    }

    pub fn is_range_present(&self, start: u64, end: u64) -> bool {
        let inner = self.inner.lock().unwrap();
        if inner.num_blocks == 0 {
            return false;
        }
        let start_block = (start / BLOCK_SIZE) as usize;
        let end_block = (end / BLOCK_SIZE) as usize;
        if end_block >= inner.num_blocks {
            return false;
        }
        (start_block..=end_block).all(|b| inner.block_state[b] == BLOCK_PRESENT)
    }

    fn update_present_blocks(&self, start_offset: u64, current_cursor: u64) {
        let mut inner = self.inner.lock().unwrap();
        if inner.num_blocks == 0 {
            return;
        }
        let start_block = (start_offset / BLOCK_SIZE) as usize;
        let end_block = ((current_cursor / BLOCK_SIZE) as usize).min(inner.num_blocks - 1);
        for b in start_block..=end_block {
            let block_byte_end = ((b as u64 + 1) * BLOCK_SIZE).min(inner.total_length);
            if current_cursor >= block_byte_end {
                inner.block_state[b] = BLOCK_PRESENT;
            }
        }
    }

    fn reset_fetching_blocks(&self, start_block: u64, num_blocks: u64) {
        let mut inner = self.inner.lock().unwrap();
        let end = ((start_block + num_blocks) as usize).min(inner.num_blocks);
        for b in (start_block as usize)..end {
            if inner.block_state[b] == BLOCK_FETCHING {
                inner.block_state[b] = BLOCK_EMPTY;
            }
        }
    }

    /// Find an active fetch covering `pos`, or one whose watermark is
    /// within 512 KiB ahead (near-seek optimization).
    pub fn find_active_fetch_for(&self, pos: u64) -> Option<Arc<ActiveFetch>> {
        let inner = self.inner.lock().unwrap();
        for fetch in inner.active_fetches.values() {
            if pos >= fetch.start_offset() && pos <= fetch.end_offset() {
                return Some(fetch.clone());
            }
            // Near-seek optimization: <= 512 KiB ahead of the watermark.
            if pos > fetch.written_offset()
                && pos - fetch.written_offset() <= 512 * 1024
                && !fetch.is_done()
            {
                return Some(fetch.clone());
            }
        }
        None
    }

    /// Get an already-running fetch anchored at `start_block`.
    pub fn get_active_fetch(&self, start_block: u64) -> Option<Arc<ActiveFetch>> {
        self.inner
            .lock()
            .unwrap()
            .active_fetches
            .get(&start_block)
            .cloned()
    }

    /// Start (or join) an upstream fetch window of `num_blocks` 256 KiB
    /// blocks beginning at `start_block` (port of `startFetchWindow`).
    pub fn start_fetch_window(
        self: &Arc<Self>,
        desc: &StreamDescriptor,
        start_block: u64,
        num_blocks_to_fetch: u64,
    ) -> Arc<ActiveFetch> {
        {
            let inner = self.inner.lock().unwrap();
            if let Some(existing) = inner.active_fetches.get(&start_block) {
                return existing.clone();
            }
        }

        let start_offset = start_block * BLOCK_SIZE;
        let active_fetch = {
            let mut inner = self.inner.lock().unwrap();
            let end_offset = if inner.total_length > 0 {
                ((start_block + num_blocks_to_fetch) * BLOCK_SIZE - 1)
                    .min(inner.total_length - 1)
            } else {
                (start_block + num_blocks_to_fetch) * BLOCK_SIZE - 1
            };

            // Mark blocks as FETCHING. Port of:
            // for (let b = startBlock; b < Math.min(this.numBlocks || startBlock + n, startBlock + n); b++)
            let cap = if inner.num_blocks == 0 {
                start_block + num_blocks_to_fetch
            } else {
                inner.num_blocks as u64
            };
            let mark_end = cap.min(start_block + num_blocks_to_fetch);
            for b in start_block..mark_end {
                let idx = b as usize;
                if idx < inner.block_state.len() {
                    if inner.block_state[idx] == BLOCK_EMPTY {
                        inner.block_state[idx] = BLOCK_FETCHING;
                    }
                } else {
                    inner.block_state.push(BLOCK_FETCHING);
                }
            }

            let fetch = ActiveFetch::new(start_offset, end_offset);
            inner.active_fetches.insert(start_block, fetch.clone());
            fetch
        };

        // The upstream writer task.
        let entry = self.clone();
        let desc = desc.clone();
        let fetch = active_fetch.clone();
        tokio::spawn(async move {
            let mut cursor = start_offset;
            let result = entry
                .run_upstream_fetch(&desc, &fetch, start_block, num_blocks_to_fetch, &mut cursor)
                .await;
            match result {
                Ok(()) => {
                    fetch.finish();
                }
                Err(err) => {
                    if fetch.cancel.is_cancelled() {
                        // Aborted: keep whatever landed on disk.
                        entry.update_present_blocks(start_offset, cursor);
                        fetch.finish();
                    } else {
                        fetch.fail(err);
                        entry.reset_fetching_blocks(start_block, num_blocks_to_fetch);
                    }
                }
            }
            // finally: drop the fetch registration + debounced index save.
            {
                let mut inner = entry.inner.lock().unwrap();
                inner.active_fetches.remove(&start_block);
            }
            entry.save_index_debounced();
        });

        active_fetch
    }

    /// The actual upstream HTTP fetch (port of the async IIFE inside
    /// `startFetchWindow`).
    async fn run_upstream_fetch(
        self: &Arc<Self>,
        desc: &StreamDescriptor,
        fetch: &Arc<ActiveFetch>,
        _start_block: u64,
        _num_blocks: u64,
        cursor: &mut u64,
    ) -> Result<(), String> {
        let start_offset = fetch.start_offset();
        let end_offset = fetch.end_offset();

        let fh = self
            .get_handle()
            .await
            .map_err(|e| format!("open dat file: {e}"))?;

        let res = self
            .http
            .get(&desc.target_url)
            .header("Accept", "*/*")
            .header("Range", format!("bytes={start_offset}-{end_offset}"))
            .header("User-Agent", CHROME_UA)
            .send()
            .await
            .map_err(|e| e.to_string())?;

        let status = res.status().as_u16();
        if !(200..300).contains(&status) && status != 206 {
            return Err(format!("Upstream returned {status}"));
        }

        if self.total_length() == 0 {
            if let Some(cr) = res
                .headers()
                .get(reqwest::header::CONTENT_RANGE)
                .and_then(|v| v.to_str().ok())
            {
                // Total length lives at the end of "bytes a-b/total".
                if let Some(total) = cr
                    .rsplit('/')
                    .next()
                    .and_then(|t| t.trim().parse::<u64>().ok())
                {
                    self.set_total_length(total);
                }
            } else if let Some(cl) = res
                .headers()
                .get(reqwest::header::CONTENT_LENGTH)
                .and_then(|v| v.to_str().ok())
                .and_then(|t| t.parse::<u64>().ok())
            {
                self.set_total_length(cl);
            }
        }

        let mut stream = res.bytes_stream();
        loop {
            tokio::select! {
                chunk = stream.next() => {
                    match chunk {
                        Some(Ok(chunk)) => {
                            let chunk_len = chunk.len();
                            if chunk_len == 0 {
                                continue;
                            }
                            // Positional pwrite into the sparse file.
                            fh.write_at(*cursor, chunk)
                                .await
                                .map_err(|e| format!("pwrite: {e}"))?;
                            *cursor += chunk_len as u64;
                            fetch.advance(*cursor);
                            if self.total_length() > 0 {
                                self.update_present_blocks(start_offset, *cursor);
                            }
                        }
                        Some(Err(err)) => return Err(err.to_string()),
                        None => break,
                    }
                }
                _ = fetch.cancel.cancelled() => {
                    return Err("Fetch aborted".to_string());
                }
            }
        }

        if self.total_length() > 0 {
            self.update_present_blocks(start_offset, *cursor);
        }
        Ok(())
    }

    async fn close(self: Arc<Self>) {
        self.save_index_sync();
        {
            let inner = self.inner.lock().unwrap();
            for fetch in inner.active_fetches.values() {
                fetch.abort("Track closing");
            }
        }
        self.inner.lock().unwrap().active_fetches.clear();
        if let Some(file) = self.file.get() {
            file.advise_dont_need(0, self.total_length());
        }
    }
}

fn blocks_for(total_length: u64) -> usize {
    if total_length == 0 {
        0
    } else {
        total_length.div_ceil(BLOCK_SIZE) as usize
    }
}

// ---------------------------------------------------------------------------
// BlockRangeStream
// ---------------------------------------------------------------------------

/// Readable stream reading a byte range from the sparse block cache
/// (port of `BlockRangeStream`).
///
/// Drop-aware: detaches the reader on drop (including client-disconnect
/// drops), which arms the 1.5 s idle-fetch reaper.
pub struct BlockRangeStream {
    entry: Arc<TrackEntry>,
    cache: Weak<SparseBlockCache>,
    inner: Pin<Box<dyn Stream<Item = io::Result<Bytes>> + Send>>,
}

impl Drop for BlockRangeStream {
    fn drop(&mut self) {
        let new_count = self.entry.active_readers.fetch_sub(1, Ordering::SeqCst) - 1;
        if new_count <= 0 {
            if let Some(cache) = self.cache.upgrade() {
                cache.on_reader_detached(&self.entry);
            }
        }
    }
}

impl Stream for BlockRangeStream {
    type Item = io::Result<Bytes>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        self.inner.as_mut().poll_next(cx)
    }
}

// ---------------------------------------------------------------------------
// SparseBlockCache
// ---------------------------------------------------------------------------

/// Central manager for block-indexed streams (port of `SparseBlockCache`).
pub struct SparseBlockCache {
    streams_dir: PathBuf,
    max_cache_bytes: u64,
    entries: Mutex<HashMap<String, Arc<TrackEntry>>>,
}

impl SparseBlockCache {
    pub fn new(streams_dir: PathBuf, max_cache_mb: u64) -> Arc<Self> {
        let _ = std::fs::create_dir_all(&streams_dir);
        let cache = Arc::new(Self {
            streams_dir,
            max_cache_bytes: max_cache_mb * 1024 * 1024,
            entries: Mutex::new(HashMap::new()),
        });
        cache.scan_existing_entries();
        cache
    }

    pub fn metrics(&self) -> CacheMetrics {
        let entries = self.entries.lock().unwrap();
        let mut present_blocks = 0usize;
        let mut active_fetches = 0usize;
        for entry in entries.values() {
            present_blocks += entry.present_blocks_count();
            active_fetches += entry.active_fetches_count();
        }
        CacheMetrics {
            tracks: entries.len(),
            present_blocks,
            present_bytes: present_blocks as u64 * BLOCK_SIZE,
            active_fetches,
        }
    }

    fn scan_existing_entries(&self) {
        let Ok(files) = std::fs::read_dir(&self.streams_dir) else {
            return;
        };
        let mut entries = self.entries.lock().unwrap();
        for file in files.flatten() {
            let name = file.file_name().to_string_lossy().to_string();
            if let Some(key) = name.strip_suffix(".idx") {
                if let Some(last_under) = key.rfind('_') {
                    let video_id = &key[..last_under];
                    let itag_str = &key[last_under + 1..];
                    if !video_id.is_empty() && !itag_str.is_empty() {
                        if let Ok(itag) = itag_str.parse::<u32>() {
                            let entry = TrackEntry::new(
                                video_id.to_string(),
                                itag,
                                0,
                                &self.streams_dir,
                            );
                            entries.insert(key.to_string(), entry);
                        }
                    }
                }
            }
        }
    }

    pub fn get_entry(self: &Arc<Self>, desc: &StreamDescriptor) -> Arc<TrackEntry> {
        let key = desc.cache_key();
        let entry = {
            let mut entries = self.entries.lock().unwrap();
            match entries.get(&key) {
                Some(entry) => entry.clone(),
                None => {
                    let entry = TrackEntry::new(
                        desc.video_id.clone(),
                        desc.itag,
                        desc.content_length.unwrap_or(0),
                        &self.streams_dir,
                    );
                    entries.insert(key.clone(), entry.clone());
                    entry
                }
            }
        };
        if desc.content_length.is_some() && entry.total_length() == 0 {
            entry.set_total_length(desc.content_length.unwrap_or(0));
        }
        entry
            .last_accessed_ms
            .store(crate::util::epoch_ms() as u64, Ordering::Relaxed);
        entry
    }

    /// Legacy complete-cache probe (`<key>.bin` support ported verbatim).
    pub fn has_complete(&self, video_id: &str, itag: u32) -> Option<PathBuf> {
        let key = format!("{video_id}_{itag}");
        let complete = {
            let entries = self.entries.lock().unwrap();
            entries.get(&key).map(|e| e.is_complete())
        };
        if complete == Some(true) {
            return Some(self.streams_dir.join(format!("{key}.dat")));
        }
        let legacy = self.streams_dir.join(format!("{key}.bin"));
        if let Ok(st) = std::fs::metadata(&legacy) {
            if st.len() > 0 {
                return Some(legacy);
            }
        }
        None
    }

    pub fn has_range(&self, video_id: &str, itag: u32, start: u64, end: Option<u64>) -> bool {
        let key = format!("{video_id}_{itag}");
        let entries = self.entries.lock().unwrap();
        match entries.get(&key) {
            Some(entry) => {
                let end = match end {
                    Some(e) => e,
                    None => match entry.total_length() {
                        0 => return false,
                        t => t - 1,
                    },
                };
                entry.is_range_present(start, end)
            }
            None => false,
        }
    }

    /// Port of `getActiveWriter`: report the furthest advanced fetch.
    pub fn get_active_writer(&self, video_id: &str, itag: u32) -> Option<ActiveWriterStatus> {
        let key = format!("{video_id}_{itag}");
        let entries = self.entries.lock().unwrap();
        let entry = entries.get(&key)?;
        let inner = entry.inner.lock().unwrap();
        if inner.active_fetches.is_empty() {
            return None;
        }
        let mut max_written = 0u64;
        for f in inner.active_fetches.values() {
            if f.written_offset() > max_written {
                max_written = f.written_offset();
            }
        }
        Some(ActiveWriterStatus {
            bytes_available: max_written,
            is_complete: entry.is_complete(),
        })
    }

    /// Direct synchronous read for small ranges (<= 256 KiB).
    pub async fn read_direct(
        self: &Arc<Self>,
        desc: &StreamDescriptor,
        start: u64,
        length: u64,
    ) -> io::Result<Bytes> {
        let entry = self.get_entry(desc);
        let fh = entry.get_handle().await?;
        fh.read_at(start, length as usize).await
    }

    /// Independent cache read stream (client gets its own backpressure).
    pub fn create_range_stream(
        self: &Arc<Self>,
        desc: &StreamDescriptor,
        start: u64,
        end: Option<u64>,
        signal: CancellationToken,
    ) -> BlockRangeStream {
        let entry = self.get_entry(desc);
        self.evict_over_budget();

        entry.active_readers.fetch_add(1, Ordering::SeqCst);

        let entry2 = entry.clone();
        let desc2 = desc.clone();
        let cache_weak = Arc::downgrade(self);
        let inner = async_stream::stream! {
            let mut pos = start;
            loop {
                // Effective end bound: explicit end, else the (possibly
                // learned) total length.
                let end_pos = match end {
                    Some(e) => Some(e),
                    None => entry2.total_length().checked_sub(1),
                };
                let Some(end_pos) = end_pos else {
                    // Length not yet known: fetch block-by-block until the
                    // upstream window completes without learning more.
                    let block_idx = pos / BLOCK_SIZE;
                    let fetch = entry2
                        .find_active_fetch_for(pos)
                        .unwrap_or_else(|| entry2.start_fetch_window(&desc2, block_idx, 2));
                    let target = (pos + 16384).min(fetch.end_offset() + 1);
                    if fetch.wait_for(target, &signal).await.is_err() {
                        break;
                    }
                    let available = fetch.written_offset().saturating_sub(pos);
                    if available == 0 {
                        if fetch.is_done() {
                            break;
                        }
                        continue;
                    }
                    match read_available(&entry2, pos, available).await {
                        Ok(Some(buf)) => {
                            pos += buf.len() as u64;
                            yield Ok(buf);
                        }
                        Ok(None) => break,
                        Err(e) => {
                            yield Err(e);
                            break;
                        }
                    }
                    continue;
                };

                if pos > end_pos {
                    break;
                }

                let block_idx = pos / BLOCK_SIZE;
                let block_end = ((block_idx + 1) * BLOCK_SIZE - 1).min(end_pos);
                let max_read = 65_536u64.min(end_pos - pos + 1);

                let state = entry2.block_state(block_idx as usize);

                if state == BLOCK_PRESENT {
                    // Block already on disk: direct pread from the OS cache.
                    match read_available(&entry2, pos, max_read).await {
                        Ok(Some(buf)) => {
                            pos += buf.len() as u64;
                            yield Ok(buf);
                        }
                        Ok(None) => break,
                        Err(e) => {
                            yield Err(e);
                            break;
                        }
                    }
                    continue;
                }

                // Block not PRESENT: find or start an ActiveFetch.
                let fetch = entry2
                    .find_active_fetch_for(pos)
                    .unwrap_or_else(|| entry2.start_fetch_window(&desc2, block_idx, 2));

                // Wait for the byte barrier (monotonic written watermark).
                let target_byte = (pos + 16384).min(block_end + 1);
                if let Err(err) = fetch.wait_for(target_byte, &signal).await {
                    if !signal.is_cancelled() {
                        yield Err(io::Error::other(err));
                    }
                    break;
                }

                let available = max_read.min(fetch.written_offset().saturating_sub(pos));
                if available == 0 {
                    if fetch.is_done() {
                        break;
                    }
                    continue;
                }

                // Read the bytes directly from the (dirty) page cache.
                match read_available(&entry2, pos, available).await {
                    Ok(Some(buf)) => {
                        pos += buf.len() as u64;
                        yield Ok(buf);
                    }
                    Ok(None) => break,
                    Err(e) => {
                        yield Err(e);
                        break;
                    }
                }
            }
        };

        BlockRangeStream {
            entry,
            cache: cache_weak,
            inner: Box::pin(inner),
        }
    }

    /// Pre-warm a target block (e.g. block 0 for stage-2 prefetch).
    pub async fn warm_block(
        self: &Arc<Self>,
        desc: &StreamDescriptor,
        block_idx: u64,
        signal: &CancellationToken,
    ) -> Result<WarmResult, String> {
        let entry = self.get_entry(desc);
        if entry.block_state(block_idx as usize) == BLOCK_PRESENT {
            // Pre-fault the block into RAM asynchronously.
            if let Some(fh) = entry.file.get() {
                fh.advise_will_need(block_idx * BLOCK_SIZE, BLOCK_SIZE);
            }
            return Ok(WarmResult {
                status: "already_cached".to_string(),
                bytes_warmed: BLOCK_SIZE,
            });
        }

        let fetch = entry
            .get_active_fetch(block_idx)
            .unwrap_or_else(|| entry.start_fetch_window(desc, block_idx, 1)); // 1 block only = 256 KiB

        let target_offset = (block_idx + 1) * BLOCK_SIZE;
        fetch.wait_for(target_offset, signal).await?;

        Ok(WarmResult {
            status: "warmed".to_string(),
            bytes_warmed: BLOCK_SIZE
                .min(fetch.written_offset().saturating_sub(block_idx * BLOCK_SIZE)),
        })
    }

    /// Backward-compatible alias for `WriteThroughCache.startWriter`.
    pub fn start_writer(self: &Arc<Self>, desc: &StreamDescriptor) -> ActiveWriterStatus {
        let entry = self.get_entry(desc);
        let fetch = entry
            .find_active_fetch_for(0)
            .unwrap_or_else(|| entry.start_fetch_window(desc, 0, 4));
        ActiveWriterStatus {
            bytes_available: fetch.written_offset(),
            is_complete: entry.is_complete(),
        }
    }

    /// 1.5 s grace window before aborting fetches with no attached readers.
    fn on_reader_detached(self: &Arc<Self>, entry: &Arc<TrackEntry>) {
        if entry.active_readers.load(Ordering::SeqCst) > 0 {
            return;
        }
        let entry = entry.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(1500)).await;
            if entry.active_readers.load(Ordering::SeqCst) != 0 {
                return;
            }
            let fetches: Vec<Arc<ActiveFetch>> = {
                let inner = entry.inner.lock().unwrap();
                inner.active_fetches.values().cloned().collect()
            };
            for fetch in fetches {
                if fetch.active_readers.load(Ordering::SeqCst) == 0 {
                    fetch.abort("No active readers");
                }
            }
        });
    }

    /// Value-based segmented LRU eviction with water-level hysteresis
    /// (comm14.md Option 1): high-water 85 %, evict to low-water 70 %.
    pub fn evict_over_budget(&self) {
        let entries = self.entries.lock().unwrap();
        let mut total_cached_bytes = 0u64;
        for entry in entries.values() {
            total_cached_bytes += entry.present_blocks_count() as u64 * BLOCK_SIZE;
        }
        let high_water = self.max_cache_bytes as f64 * 0.85;
        if (total_cached_bytes as f64) <= high_water {
            return;
        }
        let low_water = self.max_cache_bytes as f64 * 0.70;

        // Segment candidates into Tier 1 (partial cold) and Tier 2 (complete
        // cold). Pinned entries (active readers or fetches) are never evicted.
        let mut tier1: Vec<Arc<TrackEntry>> = Vec::new();
        let mut tier2: Vec<Arc<TrackEntry>> = Vec::new();
        for entry in entries.values() {
            if entry.active_readers.load(Ordering::SeqCst) > 0 || entry.active_fetches_count() > 0
            {
                continue;
            }
            let total_blocks = entry.num_blocks().max(1) as u64;
            let present_blocks = entry.present_blocks_count() as u64;
            let completion_ratio = present_blocks as f64 / total_blocks as f64;

            if entry.is_complete() || completion_ratio >= 0.8 {
                tier2.push(entry.clone());
            } else {
                tier1.push(entry.clone());
            }
        }
        drop(entries);

        // Sort both tiers by lastAccessed ascending (LRU).
        let sort_key = |e: &Arc<TrackEntry>| e.last_accessed_ms.load(Ordering::Relaxed);
        tier1.sort_by_key(sort_key);
        tier2.sort_by_key(sort_key);

        let mut candidates: Vec<Arc<TrackEntry>> = tier1;
        candidates.extend(tier2);

        let mut entries = self.entries.lock().unwrap();
        for entry in candidates {
            let freed_bytes = entry.present_blocks_count() as u64 * BLOCK_SIZE;
            let close_entry = entry.clone();
            tokio::spawn(async move {
                close_entry.close().await;
            });
            let _ = std::fs::remove_file(&entry.dat_path);
            let _ = std::fs::remove_file(&entry.idx_path);
            entries.remove(&entry.key);
            total_cached_bytes = total_cached_bytes.saturating_sub(freed_bytes);
            // Stop once we've reached the low-water mark (hysteresis).
            if (total_cached_bytes as f64) <= low_water {
                break;
            }
        }
    }

    pub async fn close(&self) {
        let entries: Vec<Arc<TrackEntry>> = {
            let mut guard = self.entries.lock().unwrap();
            guard.drain().map(|(_, v)| v).collect()
        };
        for entry in entries {
            entry.close().await;
        }
    }
}

async fn read_available(
    entry: &Arc<TrackEntry>,
    pos: u64,
    len: u64,
) -> io::Result<Option<Bytes>> {
    let fh = entry.get_handle().await?;
    let buf = fh.read_at(pos, len as usize).await?;
    if buf.is_empty() {
        Ok(None)
    } else {
        Ok(Some(buf))
    }
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CacheMetrics {
    pub tracks: usize,
    pub present_blocks: usize,
    pub present_bytes: u64,
    pub active_fetches: usize,
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ActiveWriterStatus {
    pub bytes_available: u64,
    pub is_complete: bool,
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WarmResult {
    pub status: String,
    pub bytes_warmed: u64,
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    fn desc_for(video_id: &str, itag: u32, len: Option<u64>) -> StreamDescriptor {
        StreamDescriptor {
            video_id: video_id.to_string(),
            target_url: "https://rr.example.googlevideo.com/videoplayback".to_string(),
            itag,
            mime_type: "audio/webm; codecs=\"opus\"".to_string(),
            content_length: len,
            duration_ms: 200_000,
            title: "Test".into(),
            artist: "Artist".into(),
            client: "YTMUSIC".into(),
            plane: "fast".into(),
            timing_ms: 100,
            expires_at: crate::util::epoch_ms() + 3_600_000,
            bitrate_bps: Some(160_000),
            is_sabr: false,
            cached: None,
            cached_at: None,
        }
    }

    #[test]
    fn blocks_math() {
        assert_eq!(blocks_for(0), 0);
        assert_eq!(blocks_for(1), 1);
        assert_eq!(blocks_for(BLOCK_SIZE), 1);
        assert_eq!(blocks_for(BLOCK_SIZE + 1), 2);
        assert_eq!(blocks_for(BLOCK_SIZE * 3), 3);
    }

    #[tokio::test]
    async fn index_round_trip() {
        let tmp = tempfile::tempdir().unwrap();
        let entry = TrackEntry::new("abc123XYZ_-".into(), 251, BLOCK_SIZE * 4, tmp.path());
        // Mark blocks 0..2 present.
        {
            let mut inner = entry.inner.lock().unwrap();
            inner.block_state = vec![BLOCK_PRESENT, BLOCK_PRESENT, BLOCK_PRESENT, BLOCK_EMPTY];
        }
        entry.save_index_sync();

        // Reload from disk.
        let entry2 = TrackEntry::new("abc123XYZ_-".into(), 251, 0, tmp.path());
        assert_eq!(entry2.total_length(), BLOCK_SIZE * 4);
        assert_eq!(entry2.num_blocks(), 4);
        assert_eq!(entry2.block_state(0), BLOCK_PRESENT);
        assert_eq!(entry2.block_state(3), BLOCK_EMPTY);
        assert!(entry2.is_range_present(0, BLOCK_SIZE * 3 - 1));
        assert!(!entry2.is_range_present(0, BLOCK_SIZE * 4 - 1));
    }

    #[tokio::test]
    async fn range_present_semantics() {
        let tmp = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
        let desc = desc_for("vid_present", 251, Some(BLOCK_SIZE * 2));
        let entry = cache.get_entry(&desc);
        {
            let mut inner = entry.inner.lock().unwrap();
            inner.block_state = vec![BLOCK_PRESENT, BLOCK_PRESENT];
        }
        assert!(cache.has_range("vid_present", 251, 0, Some(BLOCK_SIZE * 2 - 1)));
        // A None end reads to the (known) end: fully present here.
        assert!(cache.has_range("vid_present", 251, 0, None));
        // Partial presence: block 1 alone.
        assert!(!cache.has_range("nope", 251, 0, Some(10)));
    }

    #[tokio::test]
    async fn update_present_blocks_marks_complete_blocks() {
        let tmp = tempfile::tempdir().unwrap();
        let entry = TrackEntry::new("vid_upd".into(), 251, BLOCK_SIZE * 2, tmp.path());
        // Simulate the writer having fetched the first block + 1 byte.
        entry.update_present_blocks(0, BLOCK_SIZE + 1);
        assert_eq!(entry.block_state(0), BLOCK_PRESENT);
        assert_eq!(entry.block_state(1), BLOCK_EMPTY);
        assert_eq!(entry.present_blocks_count(), 1);
        assert!(!entry.is_complete());
        entry.update_present_blocks(0, BLOCK_SIZE * 2);
        assert!(entry.is_complete());
    }

    #[tokio::test]
    async fn active_fetch_watermark_wait() {
        let fetch = ActiveFetch::new(0, BLOCK_SIZE - 1);
        let tok = CancellationToken::new();
        let f2 = fetch.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(30)).await;
            f2.advance(160 * 1024);
            tokio::time::sleep(Duration::from_millis(30)).await;
            f2.advance(BLOCK_SIZE);
            f2.finish();
        });
        fetch
            .wait_for(BLOCK_SIZE, &tok)
            .await
            .expect("watermark reached");
        assert_eq!(fetch.written_offset(), BLOCK_SIZE);
        assert!(fetch.is_done());
    }

    #[tokio::test]
    async fn active_fetch_wait_error_propagates() {
        let fetch = ActiveFetch::new(0, BLOCK_SIZE - 1);
        let tok = CancellationToken::new();
        let f2 = fetch.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(20)).await;
            f2.fail("boom".into());
        });
        let err = fetch.wait_for(1024, &tok).await.unwrap_err();
        assert_eq!(err, "boom");
    }

    #[tokio::test]
    async fn active_fetch_wait_cancellation() {
        let fetch = ActiveFetch::new(0, BLOCK_SIZE - 1);
        let tok = CancellationToken::new();
        tok.cancel();
        let err = fetch.wait_for(1024, &tok).await.unwrap_err();
        assert!(err.contains("aborted"));
    }

    #[tokio::test]
    async fn eviction_prefers_partial_cold_lru() {
        let tmp = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 1); // 1 MiB budget
        // 8 tracks x 1 block present = 2 MiB → over the 85% high-water.
        for i in 0..8 {
            let desc = desc_for(&format!("vid{i}"), 251, Some(BLOCK_SIZE * 2));
            let entry = cache.get_entry(&desc);
            {
                let mut inner = entry.inner.lock().unwrap();
                inner.block_state = vec![BLOCK_PRESENT, BLOCK_EMPTY]; // partial (50%)
            }
            entry
                .last_accessed_ms
                .store(1000 + i as u64, Ordering::Relaxed);
            // Write real dat files so deletion has something to remove.
            std::fs::write(entry.dat_path.clone(), b"x").unwrap();
        }
        cache.evict_over_budget();
        let m = cache.metrics();
        // Evicting tier-1 LRU entries must bring us to <= 70% of 1 MiB.
        assert!(
            m.present_bytes <= 734_004,
            "evicted down to low water, got {}",
            m.present_bytes
        );
        assert!(m.tracks < 8);
    }

    #[tokio::test]
    async fn complete_track_detected_for_prefetch() {
        let tmp = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
        let desc = desc_for("vid_complete", 251, Some(BLOCK_SIZE));
        let entry = cache.get_entry(&desc);
        {
            let mut inner = entry.inner.lock().unwrap();
            inner.block_state = vec![BLOCK_PRESENT];
        }
        assert!(cache.has_complete("vid_complete", 251).is_some());
        assert!(cache.has_complete("vid_missing", 251).is_none());
    }

    #[tokio::test]
    async fn set_total_length_grows_block_state_preserving() {
        let tmp = tempfile::tempdir().unwrap();
        let entry = TrackEntry::new("vid_grow".into(), 251, BLOCK_SIZE, tmp.path());
        {
            let mut inner = entry.inner.lock().unwrap();
            inner.block_state = vec![BLOCK_PRESENT];
        }
        entry.set_total_length(BLOCK_SIZE * 3);
        assert_eq!(entry.num_blocks(), 3);
        assert_eq!(entry.block_state(0), BLOCK_PRESENT);
        assert_eq!(entry.block_state(1), BLOCK_EMPTY);
        assert_eq!(entry.block_state(2), BLOCK_EMPTY);
    }

    #[tokio::test]
    async fn scan_existing_entries_reloads_idx() {
        let tmp = tempfile::tempdir().unwrap();
        // First cache writes an index for a fully cached track.
        let desc = desc_for("vid_scan", 251, Some(BLOCK_SIZE));
        let entry = TrackEntry::new("vid_scan".into(), 251, BLOCK_SIZE, tmp.path());
        {
            let mut inner = entry.inner.lock().unwrap();
            inner.block_state = vec![BLOCK_PRESENT];
        }
        entry.save_index_sync();
        drop(entry);

        // A fresh cache must pick it up via the .idx scan.
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
        assert!(cache.has_complete("vid_scan", 251).is_some());
    }
}
