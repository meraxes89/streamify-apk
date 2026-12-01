//! Port of `server/src/slices/stream/ebml-opus-extractor.js` — the
//! zero-copy EBML / WebM Opus frame extractor.
//!
//! Scans Matroska containers directly from the sparse block cache and
//! extracts raw 20 ms Opus packets without transcoding.
//!
//! Note: Node's `extractFromStream` re-parses the whole accumulated
//! buffer on every chunk (duplicating already-yielded frames). This port
//! tracks a parse cursor instead — see ADR-016 "Known gaps".

use bytes::Bytes;

#[derive(Debug, Clone)]
pub struct OpusFrame {
    pub timestamp_ms: u64,
    pub frame: Bytes,
    pub duration_ms: u64,
}

/// Reads an EBML variable-length integer (VINT).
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
    let mut val: u64 = (first_byte & !mask) as u64;
    for &b in &buf[offset + 1..offset + len] {
        val = val * 256 + b as u64;
    }
    Some((val, len))
}

/// Reads an EBML element ID (keeps the marker bits intact).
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
    let mut id: u64 = 0;
    for &b in &buf[offset..offset + len] {
        id = id * 256 + b as u64;
    }
    Some((id, len))
}

pub fn read_uint(buf: &[u8], offset: usize, size: usize) -> u64 {
    let mut val: u64 = 0;
    for &b in &buf[offset..offset + size] {
        val = val * 256 + b as u64;
    }
    val
}

const MASTER_ELEMENTS: [u64; 5] = [
    0x1a45dfa3, // EBML
    0x18538067, // Segment
    0x1654ae6b, // Tracks
    0xae,       // TrackEntry
    0x1f43b675, // Cluster
];

/// Extract all Opus frames from a complete or partial WebM buffer.
pub fn extract_from_buffer(buffer: &[u8]) -> (Option<Bytes>, Vec<OpusFrame>) {
    let mut frames: Vec<OpusFrame> = Vec::new();
    let mut opus_head: Option<Bytes> = None;
    let mut cluster_timestamp: u64 = 0;
    let mut cursor = 0usize;
    let len = buffer.len();

    while cursor < len {
        let Some((id, id_len)) = read_element_id(buffer, cursor) else {
            break;
        };
        let Some((data_size, size_len)) = read_vint(buffer, cursor + id_len) else {
            break;
        };
        let header_len = id_len + size_len;
        let data_offset = cursor + header_len;
        let data_size = data_size as usize;

        if MASTER_ELEMENTS.contains(&id) {
            // Descend into the container.
            cursor += header_len;
            continue;
        }

        // Incomplete element at the buffer boundary.
        if data_offset.saturating_add(data_size) > len || data_offset > len {
            break;
        }

        match id {
            0x63a2 => {
                // CodecPrivate: 19-byte OpusHead for Opus audio.
                if data_size >= 19
                    && buffer[data_offset..data_offset + 8].eq(b"OpusHead")
                {
                    opus_head = Some(Bytes::copy_from_slice(
                        &buffer[data_offset..data_offset + data_size],
                    ));
                }
            }
            0xe7 => {
                // Cluster Timecode (relative timestamp in ms).
                cluster_timestamp = read_uint(buffer, data_offset, data_size);
            }
            0xa3 => {
                // SimpleBlock: track number, time offset, flags, packet.
                if data_size > 4 {
                    if let Some((track_vint_len)) = read_vint(buffer, data_offset).map(|(_, l)| l)
                    {
                        let header_after_track = data_offset + track_vint_len;
                        if header_after_track + 3 <= data_offset + data_size {
                            // Signed 16-bit relative timecode.
                            let rel_time = i16::from_be_bytes([
                                buffer[header_after_track],
                                buffer[header_after_track + 1],
                            ]);
                            let flags = buffer[header_after_track + 2];
                            let lacing = (flags & 0x06) >> 1;

                            let payload_start = header_after_track + 3;
                            let payload_end = data_offset + data_size;

                            if lacing == 0 && payload_end > payload_start {
                                let opus_frame =
                                    Bytes::copy_from_slice(&buffer[payload_start..payload_end]);
                                frames.push(OpusFrame {
                                    timestamp_ms: (cluster_timestamp as i64 + rel_time as i64)
                                        .max(0) as u64,
                                    frame: opus_frame,
                                    duration_ms: 20, // standard WebM Opus frame duration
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

    (opus_head, frames)
}


/// Incremental EBML parser state: tracks the parse cursor so streamed
/// chunks never re-yield already-extracted frames.
pub struct EbmlCursor {
    pub buf: Vec<u8>,
    pub pos: usize,
}

impl EbmlCursor {
    pub fn new() -> Self {
        Self { buf: Vec::new(), pos: 0 }
    }

    /// Append a stream chunk.
    pub fn extend(&mut self, chunk: &[u8]) {
        self.buf.extend_from_slice(chunk);
    }

    /// Parse every complete element appended so far. Returns the OpusHead
    /// (first time it appears) and all newly-completed frames.
    pub fn extract_incremental(&mut self) -> (Option<Bytes>, Vec<OpusFrame>) {
        let (head, frames, consumed) = extract_from_range(&self.buf, self.pos);
        self.pos += consumed;
        // Compact the buffer once the consumed prefix grows.
        if self.pos > 256 * 1024 {
            self.buf.drain(..self.pos);
            self.pos = 0;
        }
        (head, frames)
    }
}

impl Default for EbmlCursor {
    fn default() -> Self {
        Self::new()
    }
}

/// Parse elements starting at `start`, returning (opusHead, frames,
/// bytes_consumed). Only complete elements advance the cursor.
pub fn extract_from_range(buffer: &[u8], start: usize) -> (Option<Bytes>, Vec<OpusFrame>, usize) {
    let mut frames: Vec<OpusFrame> = Vec::new();
    let mut opus_head: Option<Bytes> = None;
    let mut cluster_timestamp: u64 = 0;
    let mut cursor = start;
    let len = buffer.len();

    while cursor < len {
        let Some((id, id_len)) = read_element_id(buffer, cursor) else {
            break;
        };
        let Some((data_size, size_len)) = read_vint(buffer, cursor + id_len) else {
            break;
        };
        let header_len = id_len + size_len;
        let data_offset = cursor + header_len;
        let data_size = data_size as usize;

        if MASTER_ELEMENTS.contains(&id) {
            // Descend into the container.
            cursor += header_len;
            continue;
        }

        // Incomplete element at the buffer boundary: stop here.
        if data_size > len.saturating_sub(data_offset) {
            break;
        }

        match id {
            0x63a2 => {
                // CodecPrivate: 19-byte OpusHead for Opus audio.
                if data_size >= 19 && buffer[data_offset..data_offset + 8].eq(b"OpusHead") {
                    if opus_head.is_none() {
                        opus_head = Some(Bytes::copy_from_slice(
                            &buffer[data_offset..data_offset + data_size],
                        ));
                    }
                }
            }
            0xe7 => {
                // Cluster Timecode (relative timestamp in ms).
                cluster_timestamp = read_uint(buffer, data_offset, data_size);
            }
            0xa3 => {
                // SimpleBlock: track number, time offset, flags, packet.
                if data_size > 4 {
                    if let Some((_, track_vint_len)) = read_vint(buffer, data_offset) {
                        let header_after_track = data_offset + track_vint_len;
                        if header_after_track + 3 <= data_offset + data_size {
                            // Signed 16-bit relative timecode.
                            let rel_time = i16::from_be_bytes([
                                buffer[header_after_track],
                                buffer[header_after_track + 1],
                            ]);
                            let flags = buffer[header_after_track + 2];
                            let lacing = (flags & 0x06) >> 1;

                            let payload_start = header_after_track + 3;
                            let payload_end = data_offset + data_size;

                            if lacing == 0 && payload_end > payload_start {
                                let opus_frame =
                                    Bytes::copy_from_slice(&buffer[payload_start..payload_end]);
                                frames.push(OpusFrame {
                                    timestamp_ms: (cluster_timestamp as i64
                                        + rel_time as i64)
                                        .max(0) as u64,
                                    frame: opus_frame,
                                    duration_ms: 20,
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

    (opus_head, frames, cursor - start)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vint(bytes: &[u8]) -> Option<(u64, usize)> {
        read_vint(bytes, 0)
    }

    #[test]
    fn vint_reading() {
        assert_eq!(vint(&[0x82]), Some((2, 1)));
        assert_eq!(vint(&[0x40, 0x00]), Some((0, 2))); // 2-byte 0
        assert_eq!(vint(&[0x81]), Some((1, 1)));
        assert_eq!(vint(&[0x86]), Some((6, 1)));
        assert_eq!(vint(&[0x20, 0x00, 0x00]), Some((0, 3)));
        assert_eq!(vint(&[0x10, 0x00, 0x00, 0x00]), Some((0, 4)));
        assert_eq!(vint(&[0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]), Some((0, 8)));
        assert_eq!(vint(&[0x00]), None); // 0 first byte invalid
        assert_eq!(vint(&[]), None);
    }

    #[test]
    fn element_id_reading() {
        // Cluster id 0x1F43B675 (4 bytes).
        let bytes = [0x1f, 0x43, 0xb6, 0x75];
        assert_eq!(read_element_id(&bytes, 0), Some((0x1f43b675, 4)));
        // TrackEntry 0xAE.
        assert_eq!(read_element_id(&[0xae], 0), Some((0xae, 1)));
    }

    fn build_webm_opus() -> Vec<u8> {
        // Minimal EBML skeleton: EBML master -> Segment -> Cluster
        // (timecode + two SimpleBlocks). Master sizes are 0 (unknown).
        let mut out: Vec<u8> = Vec::new();

        // EBML header (master): 0x1A45DFA3, size 0.
        out.extend_from_slice(&[0x1a, 0x45, 0xdf, 0xa3, 0x80]);
        // Segment master: 0x18538067, size 0.
        out.extend_from_slice(&[0x18, 0x53, 0x80, 0x67, 0x80]);

        // Cluster: 0x1F43B675, size 0.
        out.extend_from_slice(&[0x1f, 0x43, 0xb6, 0x75, 0x80]);
        // Cluster Timecode 0xE7, size 1, value 100.
        out.extend_from_slice(&[0xe7, 0x81, 100]);
        // SimpleBlock 0xA3 size 6: track 1 (0x81), time 10 (0x00 0x0A),
        // flags 0x00, payload [0xAA, 0xBB].
        out.extend_from_slice(&[0xa3, 0x86, 0x81, 0x00, 0x0a, 0x00, 0xaa, 0xbb]);
        // SimpleBlock 2 size 5: time 30 (0x00 0x1E), payload [0xCC].
        out.extend_from_slice(&[0xa3, 0x85, 0x81, 0x00, 0x1e, 0x00, 0xcc]);
        out
    }

    #[test]
    fn extracts_opus_frames_with_timestamps() {
        let buf = build_webm_opus();
        let (head, frames) = extract_from_buffer(&buf);
        assert!(head.is_none()); // no CodecPrivate in this fixture
        assert_eq!(frames.len(), 2);
        assert_eq!(frames[0].timestamp_ms, 110); // cluster 100 + rel 10
        assert_eq!(frames[0].duration_ms, 20);
        assert_eq!(&frames[0].frame[..], &[0xaa, 0xbb]);
        assert_eq!(frames[1].timestamp_ms, 130);
        assert_eq!(&frames[1].frame[..], &[0xcc]);
    }

    #[test]
    fn negative_rel_time_clamped() {
        let mut out: Vec<u8> = Vec::new();
        // Cluster timecode 0.
        out.extend_from_slice(&[0xe7, 0x81, 0]);
        // SimpleBlock with rel time -10 (0xFFF6).
        out.extend_from_slice(&[0xa3, 0x85, 0x81, 0xff, 0xf6, 0x00, 0x01]);
        let (_, frames) = extract_from_buffer(&out);
        assert_eq!(frames[0].timestamp_ms, 0);
    }

    #[test]
    fn opus_head_extracted() {
        let mut out: Vec<u8> = Vec::new();
        // Tracks master.
        out.extend_from_slice(&[0x16, 0x54, 0xae, 0x6b, 0x80]);
        // TrackEntry 0xAE, size 0.
        out.extend_from_slice(&[0xae, 0x80]);
        // CodecPrivate 0x63A2 size 19: OpusHead + 11 bytes.
        out.extend_from_slice(&[0x63, 0xa2, 0x93]);
        out.extend_from_slice(b"OpusHead");
        out.extend_from_slice(&[0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]);
        let (head, frames) = extract_from_buffer(&out);
        assert!(frames.is_empty());
        let head = head.expect("opus head");
        assert_eq!(&head[..8], b"OpusHead");
    }


    #[test]
    fn incremental_cursor_no_duplicate_frames() {
        let buf = build_webm_opus();
        let mut cursor = EbmlCursor::new();
        // Feed the buffer in two chunks.
        let mid = buf.len() / 2;
        cursor.extend(&buf[..mid]);
        let (_, frames1) = cursor.extract_incremental();
        cursor.extend(&buf[mid..]);
        let (_, frames2) = cursor.extract_incremental();
        let total: usize = frames1.len() + frames2.len();
        assert_eq!(total, 2, "each frame extracted exactly once");
    }

    #[test]
    fn incomplete_element_is_ignored() {
        let mut out: Vec<u8> = Vec::new();
        out.extend_from_slice(&[0xe7, 0x81, 5]);
        // Truncated SimpleBlock header.
        out.extend_from_slice(&[0xa3, 0x85, 0x81]);
        let (_, frames) = extract_from_buffer(&out);
        assert!(frames.is_empty());
    }
}
