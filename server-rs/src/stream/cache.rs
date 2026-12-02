//! `SparseBlockCache`: central manager for block-indexed streams (comm8.md P0)
//! plus the `BlockRangeStream` reader (per-client independent range readers
//! with their own backpressure). 1:1 port of the manager parts of
//! `server/src/slices/stream/sparse-block-cache.js`.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use crate::stream::cache_entry::{now_millis, ActiveFetch, TrackEntry, BLOCK_PRESENT, BLOCK_SIZE};
use crate::stream::resolver::Descriptor;
use crate::util::CancelToken;

pub struct SparseBlockCache {
    pub streams_dir: PathBuf,
    pub max_cache_bytes: u64,
    entries: Mutex<HashMap<String, Arc<TrackEntry>>>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WarmResult {
    pub status: String,
    pub bytes_warmed: u64,
    pub reason: Option<String>,
}

impl SparseBlockCache {
    pub fn new(streams_dir: impl AsRef<Path>, max_cache_mb: u64) -> Arc<Self> {
        let streams_dir = streams_dir.as_ref().to_path_buf();
        let _ = std::fs::create_dir_all(&streams_dir);
        let cache = Arc::new(Self {
            streams_dir: streams_dir.clone(),
            max_cache_bytes: max_cache_mb * 1024 * 1024,
            entries: Mutex::new(HashMap::new()),
        });
        cache.scan_existing_entries();
        cache
    }

    fn scan_existing_entries(&self) {
        let Ok(files) = std::fs::read_dir(&self.streams_dir) else {
            return;
        };
        let mut entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        for file in files.flatten() {
            let name = file.file_name().to_string_lossy().to_string();
            if let Some(key) = name.strip_suffix(".idx") {
                if let Some(last_under) = key.rfind('_') {
                    let video_id = &key[..last_under];
                    let itag_str = &key[last_under + 1..];
                    if !video_id.is_empty() && !itag_str.is_empty() {
                        if let Ok(itag) = itag_str.parse::<i64>() {
                            let entry = TrackEntry::new(video_id, itag, 0, &self.streams_dir);
                            entries.insert(key.to_string(), entry);
                        }
                    }
                }
            }
        }
    }

    pub fn get_entry(&self, desc: &Descriptor) -> Arc<TrackEntry> {
        let key = format!("{}_{}", desc.video_id, desc.itag);
        let mut entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        let entry = match entries.get(&key) {
            Some(e) => e.clone(),
            None => {
                let e = TrackEntry::new(
                    &desc.video_id,
                    desc.itag,
                    desc.content_length.unwrap_or(0),
                    &self.streams_dir,
                );
                entries.insert(key.clone(), e.clone());
                e
            }
        };
        if desc.content_length.unwrap_or(0) > 0 && entry.total_length() == 0 {
            entry.set_total_length(desc.content_length.unwrap_or(0));
        }
        entry.last_accessed.store(now_millis(), std::sync::atomic::Ordering::SeqCst);
        entry
    }

    pub fn has_complete(&self, video_id: &str, itag: i64) -> Option<PathBuf> {
        let key = format!("{}_{}", video_id, itag);
        let entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(entry) = entries.get(&key) {
            if entry.is_complete() {
                return Some(entry.dat_path.clone());
            }
        }
        drop(entries);
        // Also check if legacy .bin exists.
        let legacy_path = self.streams_dir.join(format!("{}.bin", key));
        if let Ok(st) = std::fs::metadata(&legacy_path) {
            if st.len() > 0 {
                return Some(legacy_path);
            }
        }
        None
    }

    pub fn has_range(&self, video_id: &str, itag: i64, start: u64, end: Option<u64>) -> bool {
        let key = format!("{}_{}", video_id, itag);
        let entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        match entries.get(&key) {
            Some(entry) => {
                let end = match end {
                    Some(e) => e,
                    None => return false,
                };
                entry.is_range_present(start, end)
            }
            None => false,
        }
    }

    pub fn get_active_writer(&self, video_id: &str, itag: i64) -> Option<(u64, bool)> {
        let key = format!("{}_{}", video_id, itag);
        let entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(entry) = entries.get(&key) {
            let fetches = entry.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
            if !fetches.is_empty() {
                let mut max_written = 0;
                for f in fetches.values() {
                    if f.written_offset() > max_written {
                        max_written = f.written_offset();
                    }
                }
                return Some((max_written, entry.is_complete()));
            }
        }
        None
    }

    /// Slab optimization: direct synchronous read for small ranges
    /// (<= 256 KiB) from present blocks.
    pub async fn read_direct(
        &self,
        desc: &Descriptor,
        start: u64,
        length: u64,
    ) -> Vec<u8> {
        let entry = self.get_entry(desc);
        match entry.read_at(start, length as usize).await {
            Ok(buf) => buf,
            Err(_) => Vec::new(),
        }
    }

    /// Create an independent per-client range reader stream. The stream
    /// yields bytes from present blocks (pread) or blocks still being
    /// fetched (dirty page cache reads after watermark waits).
    pub fn create_range_stream(
        self: &Arc<Self>,
        desc: &Descriptor,
        start: u64,
        end: Option<u64>,
        signal: CancelToken,
    ) -> impl futures::Stream<Item = std::io::Result<bytes::Bytes>> + Send + 'static + Unpin {
        let entry = self.get_entry(desc);
        let cache = self.clone();
        let reader = BlockRangeReader {
            entry,
            desc: desc.clone(),
            current_pos: start,
            end_pos: end,
            signal,
        };
        reader_guarded_stream(reader, cache)
    }

    /// Pre-warms target block (e.g. Block 0 for Stage 2 prefetch).
    pub async fn warm_block(
        &self,
        desc: &Descriptor,
        block_idx: u64,
        signal: CancelToken,
    ) -> WarmResult {
        let entry = self.get_entry(desc);
        if entry.block_state_at(block_idx) == BLOCK_PRESENT {
            // L2 Page-Cache: pre-fault block into RAM asynchronously.
            entry.preadvise_block(block_idx);
            return WarmResult {
                status: "already_cached".into(),
                bytes_warmed: BLOCK_SIZE,
                reason: None,
            };
        }

        let active_fetch = {
            let fetches = entry.active_fetches.lock().unwrap_or_else(|e| e.into_inner());
            fetches.get(&block_idx).cloned()
        };
        let fetch = match active_fetch {
            Some(f) => f,
            None => entry.start_fetch_window(desc, block_idx, 1), // 1 block = 256 KiB
        };

        let target_offset = (block_idx + 1) * BLOCK_SIZE;
        if let Err(err) = fetch.wait_for(target_offset, &signal).await {
            return WarmResult {
                status: "error".into(),
                bytes_warmed: 0,
                reason: Some(err.to_string()),
            };
        }

        WarmResult {
            status: "warmed".into(),
            bytes_warmed: BLOCK_SIZE.min(
                fetch
                    .written_offset()
                    .saturating_sub(block_idx * BLOCK_SIZE),
            ),
            reason: None,
        }
    }

    /// 1.5 s grace window before halting non-essential fetches after the
    /// last reader detaches.
    pub fn on_reader_detached(&self, entry: &Arc<TrackEntry>) {
        if entry.active_readers.load(std::sync::atomic::Ordering::SeqCst) == 0 {
            let entry = entry.clone();
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_millis(1500)).await;
                if entry.active_readers.load(std::sync::atomic::Ordering::SeqCst) == 0 {
                    let fetches: Vec<Arc<ActiveFetch>> = {
                        let guard = entry
                            .active_fetches
                            .lock()
                            .unwrap_or_else(|e| e.into_inner());
                        guard.values().cloned().collect()
                    };
                    for fetch in fetches {
                        fetch.abort();
                    }
                }
            });
        }
    }

    /// Value-Based Segmented LRU Eviction with Water-Level Hysteresis
    /// (comm14.md Option 1): high-water 85%, low-water 70%.
    pub fn evict_over_budget(&self) {
        let mut total_cached_bytes: u64 = 0;
        let snapshot: Vec<Arc<TrackEntry>> = {
            let entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
            entries.values().cloned().collect()
        };
        for entry in &snapshot {
            total_cached_bytes += entry.present_blocks_count() * BLOCK_SIZE;
        }

        let high_water = (self.max_cache_bytes as f64 * 0.85) as u64;
        let low_water = (self.max_cache_bytes as f64 * 0.70) as u64;
        if total_cached_bytes <= high_water {
            return;
        }

        // Segment candidates into Tier 1 (partial cold) and Tier 2 (complete
        // cold), both LRU-ordered.
        #[derive(Clone)]
        struct Candidate {
            entry: Arc<TrackEntry>,
            last_accessed: u64,
            present_blocks: u64,
            complete: bool,
        }

        let mut tier1: Vec<Candidate> = Vec::new();
        let mut tier2: Vec<Candidate> = Vec::new();

        for entry in &snapshot {
            // PINNED: active readers or ongoing fetches are NEVER evicted.
            if entry.active_readers.load(std::sync::atomic::Ordering::SeqCst) > 0 {
                continue;
            }
            let fetches_busy = {
                let guard = entry
                    .active_fetches
                    .lock()
                    .unwrap_or_else(|e| e.into_inner());
                !guard.is_empty()
            };
            if fetches_busy {
                continue;
            }

            let total_blocks = entry.num_blocks().max(1);
            let present_blocks = entry.present_blocks_count();
            let completion_ratio = present_blocks as f64 / total_blocks as f64;

            let candidate = Candidate {
                entry: entry.clone(),
                last_accessed: entry.last_accessed.load(std::sync::atomic::Ordering::SeqCst),
                present_blocks,
                complete: entry.is_complete() || completion_ratio >= 0.8,
            };
            if candidate.complete {
                tier2.push(candidate);
            } else {
                tier1.push(candidate);
            }
        }

        tier1.sort_by_key(|c| c.last_accessed);
        tier2.sort_by_key(|c| c.last_accessed);
        let candidates = tier1.into_iter().chain(tier2.into_iter());

        let mut entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        for candidate in candidates {
            let entry = candidate.entry;
            // Re-check under the entries lock: a request can have attached a
            // reader or started a fetch since the snapshot was taken.
            if entry.active_readers.load(std::sync::atomic::Ordering::SeqCst) > 0
                || !entry
                    .active_fetches
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .is_empty()
            {
                continue;
            }
            let freed_bytes = candidate.present_blocks * BLOCK_SIZE;
            // Synchronous close path (blocking IO off the async context is
            // acceptable here — eviction is rare).
            let _ = std::fs::remove_file(&entry.dat_path);
            let _ = std::fs::remove_file(&entry.idx_path);
            entries.remove(&entry.key);
            total_cached_bytes = total_cached_bytes.saturating_sub(freed_bytes);
            if total_cached_bytes <= low_water {
                break;
            }
        }
    }

    /// Backward-compatible `startWriter` used by the prefetch fallback path.
    pub async fn start_writer(&self, desc: &Descriptor) -> (u64, bool) {
        let entry = self.get_entry(desc);
        let fetch = match entry.find_active_fetch_for(0) {
            Some(f) => f,
            None => entry.start_fetch_window(desc, 0, 4),
        };
        // Wait briefly so callers can observe progress.
        let _ = fetch
            .wait_for(BLOCK_SIZE, &crate::util::CancelToken::new())
            .await;
        (fetch.written_offset(), entry.is_complete())
    }

    pub async fn close(&self) {
        let snapshot: Vec<Arc<TrackEntry>> = {
            let mut entries = self.entries.lock().unwrap_or_else(|e| e.into_inner());
            let list = entries.values().cloned().collect();
            entries.clear();
            list
        };
        for entry in snapshot {
            entry.close().await;
        }
    }
}

/// Per-client independent range reader. Mirrors `BlockRangeStream._read`:
/// present blocks -> pread; missing blocks -> join/start an `ActiveFetch`
/// and wait for the 16 KiB byte barrier, then read from the dirty page
/// cache.
struct BlockRangeReader {
    entry: Arc<TrackEntry>,
    desc: Descriptor,
    current_pos: u64,
    end_pos: Option<u64>,
    signal: CancelToken,
}

/// RAII guard: decrements `active_readers` on drop and triggers the
/// reader-detached grace window.
struct ReaderGuard {
    entry: Arc<TrackEntry>,
    cache: Arc<SparseBlockCache>,
    dropped: bool,
}

impl Drop for ReaderGuard {
    fn drop(&mut self) {
        if self.dropped {
            return;
        }
        self.dropped = true;
        self.entry
            .active_readers
            .fetch_sub(1, std::sync::atomic::Ordering::SeqCst);
        self.cache.on_reader_detached(&self.entry);
    }
}

fn reader_guarded_stream(
    reader: BlockRangeReader,
    cache: Arc<SparseBlockCache>,
) -> impl futures::Stream<Item = std::io::Result<bytes::Bytes>> + Send + 'static + Unpin {
    // Destructure up front (avoids partial-move borrow issues).
    let entry = reader.entry;
    let desc = reader.desc;
    let signal = reader.signal;
    let mut current_pos = reader.current_pos;
    let end_pos = reader.end_pos;
    let stream = async_stream::stream! {
        entry.active_readers.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        let _guard = ReaderGuard {
            entry: entry.clone(),
            cache: cache.clone(),
            dropped: false,
        };

        loop {
            let Some(end_pos) = end_pos else {
                break;
            };
            if current_pos > end_pos {
                break;
            }

            let block_idx = current_pos / BLOCK_SIZE;
            let block_end = ((block_idx + 1) * BLOCK_SIZE - 1).min(end_pos);
            let max_bytes_to_read = ((256 * 1024) as u64).min(end_pos - current_pos + 1) as usize;

            let state = entry.block_state_at(block_idx);

            if state == BLOCK_PRESENT {
                // Block already on disk: direct pread from OS cache.
                let buf = match entry.read_at(current_pos, max_bytes_to_read).await {
                    Ok(b) => b,
                    Err(err) => {
                        yield Err(err);
                        break;
                    }
                };
                if buf.is_empty() {
                    break;
                }
                current_pos += buf.len() as u64;
                yield Ok(bytes::Bytes::from(buf));
                continue;
            }

            // Block not yet PRESENT: find or start an ActiveFetch.
            let active_fetch = match entry.find_active_fetch_for(current_pos) {
                Some(f) => f,
                None => entry.start_fetch_window(&desc, block_idx, 2),
            };

            // Wait for the byte barrier (monotonic written watermark).
            let target_byte = (current_pos + 16384).min(block_end + 1);
            if let Err(err) = active_fetch.wait_for(target_byte, &signal).await {
                if signal.is_cancelled() {
                    break;
                }
                yield Err(err);
                break;
            }

            let available = (max_bytes_to_read as u64)
                .min(active_fetch.written_offset().saturating_sub(current_pos));
            if available == 0 {
                if active_fetch.is_done() {
                    break;
                }
                continue;
            }

            // Read bytes directly from the dirty page cache in RAM.
            let buf = match entry.read_at(current_pos, available as usize).await {
                Ok(b) => b,
                Err(err) => {
                    yield Err(err);
                    break;
                }
            };
            if buf.is_empty() {
                break;
            }
            current_pos += buf.len() as u64;
            yield Ok(bytes::Bytes::from(buf));
        }
    };
    Box::pin(stream)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn desc(video_id: &str, total: u64) -> Descriptor {
        Descriptor {
            video_id: video_id.to_string(),
            target_url: "http://127.0.0.1:9/unset".into(),
            itag: 251,
            mime_type: "audio/webm".into(),
            content_length: if total > 0 { Some(total) } else { None },
            ..Default::default()
        }
    }

    #[tokio::test]
    async fn get_entry_creates_and_reuses() {
        let dir = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(dir.path(), 512);
        let d = desc("abc123", 1024 * 1024);
        let e1 = cache.get_entry(&d);
        let e2 = cache.get_entry(&d);
        assert!(Arc::ptr_eq(&e1, &e2));
        assert_eq!(e1.num_blocks(), 4);
        assert!(cache.has_range("abc123", 251, 0, None) == false);
    }

    #[tokio::test]
    async fn read_direct_returns_written_bytes() {
        let dir = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(dir.path(), 512);
        let d = desc("vidA", 0);
        let entry = cache.get_entry(&d);
        entry.write_at(vec![1, 2, 3, 4], 0).await.unwrap();
        let buf = cache.read_direct(&d, 0, 4).await;
        assert_eq!(buf, vec![1, 2, 3, 4]);
    }

    #[tokio::test]
    async fn index_persistence_reloads_blocks() {
        let dir = tempfile::tempdir().unwrap();
        let d = desc("vidB", 3 * BLOCK_SIZE);
        {
            let cache = SparseBlockCache::new(dir.path(), 512);
            let entry = cache.get_entry(&d);
            entry.write_at(vec![9u8; BLOCK_SIZE as usize], 0).await.unwrap();
            entry.set_total_length(3 * BLOCK_SIZE);
            // Mark block 0 present and force a synchronous index save.
            entry.mark_present_for_test(0, BLOCK_SIZE);
            entry.save_index_sync_for_test();
        }
        let cache2 = SparseBlockCache::new(dir.path(), 512);
        let entry2 = cache2.get_entry(&d);
        assert_eq!(entry2.total_length(), 3 * BLOCK_SIZE);
        assert!(entry2.is_range_present(0, BLOCK_SIZE - 1));
        assert!(!entry2.is_range_present(BLOCK_SIZE, 2 * BLOCK_SIZE - 1));
    }

    #[tokio::test]
    async fn eviction_respects_water_levels() {
        let dir = tempfile::tempdir().unwrap();
        // 1 MiB budget.
        let cache = SparseBlockCache::new(dir.path(), 1);
        for i in 0..8 {
            let d = desc(&format!("evict{}", i), 512 * 1024);
            let entry = cache.get_entry(&d);
            entry.write_at(vec![0u8; 256 * 1024], 0).await.unwrap();
            entry.write_at(vec![0u8; 256 * 1024], 256 * 1024).await.unwrap();
            // Mark present by setting the total length and updating blocks.
            entry.set_total_length(512 * 1024);
            entry.mark_present_for_test(0, 2 * BLOCK_SIZE);
        }
        cache.evict_over_budget();
        let entries = cache.entries.lock().unwrap_or_else(|e| e.into_inner()).len();
        // 8 entries x 512 KiB = 4 MiB >> 85% of 1 MiB; eviction must shrink
        // below the 70% low-water mark (<= 2 entries kept).
        assert!(entries <= 2, "expected <= 2 entries after eviction, got {}", entries);
    }
}
