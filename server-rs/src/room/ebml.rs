//! Zero-Allocation EBML / WebM Opus frame extractor (comm9.md). 1:1 port
//! of `server/src/slices/stream/ebml-opus-extractor.js`: scans Matroska
//! containers directly, extracts raw 20 ms Opus packets without
//! transcoding.

/// Read an EBML variable-length integer (VINT).
pub fn read_vint(buf: &[u8], offset: usize) -> Option<(u64, usize)> {
    if offset >= buf.len() {
        return None;
    }
    let first_byte = buf[offset];
    if first_byte == 0 {
        return None;
    }
    let mut mask = 0x80u8;
    let mut len = 1usize;
    while (first_byte & mask) == 0 {
        mask >>= 1;
        len += 1;
    }
    if offset + len > buf.len() {
        return None;
    }
    let mut val = (first_byte & !mask) as u64;
    for i in 1..len {
        val = val * 256 + buf[offset + i] as u64;
    }
    Some((val, len))
}

/// Read an EBML element ID (marker bit kept intact).
pub fn read_element_id(buf: &[u8], offset: usize) -> Option<(u64, usize)> {
    if offset >= buf.len() {
        return None;
    }
    let first_byte = buf[offset];
    if first_byte == 0 {
        return None;
    }
    let mut mask = 0x80u8;
    let mut len = 1usize;
    while (first_byte & mask) == 0 {
        mask >>= 1;
        len += 1;
    }
    if offset + len > buf.len() {
        return None;
    }
    let mut id = 0u64;
    for i in 0..len {
        id = id * 256 + buf[offset + i] as u64;
    }
    Some((id, len))
}

fn read_uint(buf: &[u8], offset: usize, size: usize) -> u64 {
    let mut val = 0u64;
    for i in 0..size {
        if offset + i < buf.len() {
            val = val * 256 + buf[offset + i] as u64;
        }
    }
    val
}

#[derive(Debug, Clone)]
pub struct OpusFrame {
    pub timestamp_ms: u64,
    pub frame: Vec<u8>,
    pub duration_ms: u64,
}

#[derive(Debug, Clone, Default)]
pub struct Extracted {
    pub opus_head: Option<Vec<u8>>,
    pub frames: Vec<OpusFrame>,
}

/// Master container elements that should be entered.
const MASTER_ELEMENTS: [u64; 5] = [
    0x1a45dfa3, // EBML
    0x18538067, // Segment
    0x1654ae6b, // Tracks
    0xae,       // TrackEntry
    0x1f43b675, // Cluster
];

/// Extract all Opus frames from a complete or partial WebM buffer.
pub fn extract_from_buffer(buffer: &[u8]) -> Extracted {
    let mut out = Extracted::default();
    let mut cluster_timestamp: u64 = 0;
    let mut cursor = 0usize;
    let len = buffer.len();

    while cursor < len {
        let Some((id, id_len)) = read_element_id(buffer, cursor) else {
            break;
        };
        let Some((size, size_len)) = read_vint(buffer, cursor + id_len) else {
            break;
        };

        let header_len = id_len + size_len;
        let data_offset = cursor + header_len;
        let data_size = size as usize;

        if MASTER_ELEMENTS.contains(&id) {
            // Descend into container.
            cursor += header_len;
            continue;
        }

        // Check for elements we care about.
        if data_offset.saturating_add(data_size) > len {
            // Incomplete element at the buffer boundary.
            break;
        }

        match id {
            0x63a2 => {
                // CodecPrivate: 19-byte OpusHead for Opus audio.
                if data_size >= 19
                    && buffer[data_offset..data_offset + 8].eq(b"OpusHead".as_slice())
                {
                    out.opus_head = Some(buffer[data_offset..data_offset + data_size].to_vec());
                }
            }
            0xe7 => {
                // Cluster Timecode (relative, ms).
                cluster_timestamp = read_uint(buffer, data_offset, data_size);
            }
            0xa3 => {
                // SimpleBlock: track number, time offset, flags, raw Opus.
                if data_size > 4 {
                    if let Some((_, track_len)) = read_vint(buffer, data_offset) {
                        let header_after_track = data_offset + track_len;
                        if header_after_track + 3 <= data_offset + data_size {
                            let rel_time = i16::from_be_bytes([
                                buffer[header_after_track],
                                buffer[header_after_track + 1],
                            ]);
                            let flags = buffer[header_after_track + 2];
                            let lacing = (flags & 0x06) >> 1;
                            let payload_start = header_after_track + 3;
                            let payload_end = data_offset + data_size;
                            if lacing == 0 && payload_end > payload_start {
                                out.frames.push(OpusFrame {
                                    timestamp_ms: (cluster_timestamp as i64
                                        + rel_time as i64)
                                        .max(0) as u64,
                                    frame: buffer[payload_start..payload_end].to_vec(),
                                    duration_ms: 20, // Standard WebM Opus frame duration
                                });
                            }
                        }
                    }
                }
            }
            _ => {
                // Skip other elements (SeekHead, Info, Cues, Tags, ...).
            }
        }

        cursor = data_offset + data_size;
    }

    out
}

/// Stream extractor: feed chunks, receive frames; keep only the unparsed
/// trailing bytes (last 64 KiB beyond 256 KiB).
pub struct EbmlStreamExtractor {
    unparsed: Vec<u8>,
    seen_frames: usize,
}

impl Default for EbmlStreamExtractor {
    fn default() -> Self {
        Self::new()
    }
}

impl EbmlStreamExtractor {
    pub fn new() -> Self {
        Self {
            unparsed: Vec::new(),
            seen_frames: 0,
        }
    }

    pub fn feed(&mut self, chunk: &[u8]) -> Vec<OpusFrame> {
        self.unparsed.extend_from_slice(chunk);
        let extracted = extract_from_buffer(&self.unparsed);
        // Only yield newly-seen frames.
        let new_frames: Vec<OpusFrame> = extracted
            .frames
            .iter()
            .skip(self.seen_frames)
            .cloned()
            .collect();
        self.seen_frames = extracted.frames.len();

        // Keep only the unparsed trailing bytes (bounded).
        if self.unparsed.len() > 256 * 1024 {
            let keep_from = self.unparsed.len() - 64 * 1024;
            self.unparsed.drain(0..keep_from);
            self.seen_frames = 0;
        }
        new_frames
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vint(v: u64) -> Vec<u8> {
        // Minimal VINT encoding for sizes < 128 (marker bit set).
        assert!(v < 0x80);
        vec![0x80 | v as u8]
    }

    fn element(id: u64, payload: &[u8]) -> Vec<u8> {
        let id_bytes = match id {
            0xae => vec![0xae],
            0xe7 => vec![0xe7],
            0xa3 => vec![0xa3],
            0x63a2 => vec![0x63, 0xa2],
            0x1f43b675 => vec![0x1f, 0x43, 0xb6, 0x75],
            0x18538067 => vec![0x18, 0x53, 0x80, 0x67],
            _ => panic!("unhandled id in test helper"),
        };
        let mut out = id_bytes;
        out.extend_from_slice(&vint(payload.len() as u64));
        out.extend_from_slice(payload);
        out
    }

    #[test]
    fn reads_vints() {
        assert_eq!(read_vint(&[0x82], 0), Some((2, 1)));
        assert_eq!(read_vint(&[0x40, 0x00], 0), Some((0, 2)));
        assert_eq!(read_vint(&[0x00], 0), None);
        assert_eq!(read_vint(&[], 0), None);
    }

    #[test]
    fn extracts_opus_frames_from_simple_block() {
        // Track number 1 (0x81), rel time 0 (BE i16), flags 0x80 (no
        // lacing), payload = 4 Opus bytes.
        let mut simple_block_payload = vec![0x81];
        simple_block_payload.extend_from_slice(&0i16.to_be_bytes());
        simple_block_payload.push(0x80);
        simple_block_payload.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0xDD]);

        let cluster_timecode = element(0xe7, &100u64.to_be_bytes());
        let simple_block = element(0xa3, &simple_block_payload);
        let cluster = element(0x1f43b675, &[cluster_timecode, simple_block].concat());
        let segment = element(0x18538067, &cluster);

        let extracted = extract_from_buffer(&segment);
        assert_eq!(extracted.frames.len(), 1);
        assert_eq!(extracted.frames[0].timestamp_ms, 100);
        assert_eq!(extracted.frames[0].frame, vec![0xAA, 0xBB, 0xCC, 0xDD]);
        assert_eq!(extracted.frames[0].duration_ms, 20);
    }

    #[test]
    fn extracts_opus_head() {
        let mut payload = b"OpusHead".to_vec();
        payload.extend_from_slice(&[0u8; 11]); // total 19 bytes
        let codec_private = element(0x63a2, &payload);
        let track_entry = element(0xae, &codec_private);
        let extracted = extract_from_buffer(&track_entry);
        assert!(extracted.opus_head.is_some());
        assert_eq!(extracted.opus_head.unwrap().len(), 19);
    }

    #[test]
    fn stream_extractor_accumulates_and_emits() {
        let mut ex = EbmlStreamExtractor::new();
        let mut block_payload = vec![0x81];
        block_payload.extend_from_slice(&10i16.to_be_bytes());
        block_payload.push(0x80);
        block_payload.extend_from_slice(&[1, 2, 3]);

        let cluster_timecode = element(0xe7, &0u64.to_be_bytes());
        let simple_block = element(0xa3, &block_payload);
        let cluster = element(0x1f43b675, &[cluster_timecode, simple_block].concat());

        // Feed in two halves.
        let mid = cluster.len() / 2;
        let f1 = ex.feed(&cluster[..mid]);
        assert!(f1.is_empty()); // incomplete at boundary
        let f2 = ex.feed(&cluster[mid..]);
        assert_eq!(f2.len(), 1);
        assert_eq!(f2[0].timestamp_ms, 10);
    }

    #[test]
    fn partial_input_yields_nothing() {
        assert!(extract_from_buffer(&[0x1f, 0x43]).frames.is_empty());
        assert!(extract_from_buffer(&[]).frames.is_empty());
    }
}
