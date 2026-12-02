//! YouTube Universal Media Pipe (UMP) framing and minimal SABR protobuf
//! wire codec (zero external protobuf dependencies).

use bytes::Bytes;

pub mod ump_part {
    pub const MEDIA_HEADER: u32 = 20;
    pub const MEDIA: u32 = 21;
    pub const MEDIA_END: u32 = 22;
    pub const NEXT_REQUEST_POLICY: u32 = 35;
    pub const FORMAT_INITIALIZATION_METADATA: u32 = 42;
    pub const SABR_REDIRECT: u32 = 43;
    pub const SABR_ERROR: u32 = 44;
    pub const RELOAD_PLAYER_RESPONSE: u32 = 46;
    pub const SABR_CONTEXT_UPDATE: u32 = 57;
    pub const STREAM_PROTECTION_STATUS: u32 = 58;
    pub const SABR_CONTEXT_SENDING_POLICY: u32 = 59;
}

/// Incremental UMP frame parser: `(part_type, payload)` pairs.
#[derive(Default)]
pub struct UmpFrameParser {
    buf: Vec<u8>,
    failed: bool,
}

impl UmpFrameParser {
    /// Maximum accepted UMP part payload. Larger parts mark the parser failed.
    pub const MAX_UMP_PART_SIZE: usize = 8 * 1024 * 1024;

    pub fn push(&mut self, chunk: &[u8]) {
        self.buf.extend_from_slice(chunk);
    }

    pub fn next_part(&mut self) -> Option<(u32, Bytes)> {
        let (part_type, off1) = read_ump_varint(&self.buf, 0)?;
        let (part_size, off2) = read_ump_varint(&self.buf, off1)?;
        let size = usize::try_from(part_size).unwrap_or(usize::MAX);
        if size > Self::MAX_UMP_PART_SIZE {
            self.failed = true;
            return None;
        }
        if self.buf.len() < off2.saturating_add(size) {
            return None;
        }
        let payload = Bytes::copy_from_slice(&self.buf[off2..off2 + size]);
        self.buf.drain(..off2 + size);
        Some((part_type, payload))
    }

    pub fn is_failed(&self) -> bool {
        self.failed
    }
}

/// Decode a UMP variable-length integer (1–5 bytes, YouTube UMP format).
pub fn read_ump_varint(buf: &[u8], offset: usize) -> Option<(u32, usize)> {
    let first = *buf.get(offset)?;
    let len = if first < 128 {
        1
    } else if first < 192 {
        2
    } else if first < 224 {
        3
    } else if first < 240 {
        4
    } else {
        5
    };
    if buf.len() < offset + len {
        return None;
    }
    let val = match len {
        1 => u32::from(buf[offset]),
        2 => u32::from(buf[offset] & 0x3f) | (u32::from(buf[offset + 1]) << 6),
        3 => {
            u32::from(buf[offset] & 0x1f)
                | (u32::from(buf[offset + 1]) << 5)
                | (u32::from(buf[offset + 2]) << 13)
        }
        4 => {
            u32::from(buf[offset] & 0x0f)
                | (u32::from(buf[offset + 1]) << 4)
                | (u32::from(buf[offset + 2]) << 12)
                | (u32::from(buf[offset + 3]) << 20)
        }
        _ => u32::from_le_bytes([
            buf[offset + 1],
            buf[offset + 2],
            buf[offset + 3],
            buf[offset + 4],
        ]),
    };
    Some((val, offset + len))
}

// ---------------------------------------------------------------------------
// Minimal Protobuf Wire Writer & Reader
// ---------------------------------------------------------------------------

#[derive(Default)]
pub struct PbWriter {
    buf: Vec<u8>,
}

impl PbWriter {
    pub fn into_bytes(self) -> Vec<u8> {
        self.buf
    }

    pub fn write_varint(&mut self, mut v: u64) {
        loop {
            let byte = (v & 0x7f) as u8;
            v >>= 7;
            if v == 0 {
                self.buf.push(byte);
                break;
            }
            self.buf.push(byte | 0x80);
        }
    }

    pub fn write_tag(&mut self, field: u32, wire_type: u8) {
        self.write_varint(u64::from((field << 3) | u32::from(wire_type)));
    }

    pub fn write_int32(&mut self, field: u32, v: i32) {
        self.write_tag(field, 0);
        self.write_varint(v as i64 as u64);
    }

    pub fn write_int64(&mut self, field: u32, v: i64) {
        self.write_tag(field, 0);
        self.write_varint(v as u64);
    }

    pub fn write_uint64(&mut self, field: u32, v: u64) {
        self.write_tag(field, 0);
        self.write_varint(v);
    }

    pub fn write_float(&mut self, field: u32, v: f32) {
        self.write_tag(field, 5);
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn write_bytes(&mut self, field: u32, data: &[u8]) {
        self.write_tag(field, 2);
        self.write_varint(data.len() as u64);
        self.buf.extend_from_slice(data);
    }

    pub fn write_string(&mut self, field: u32, s: &str) {
        self.write_bytes(field, s.as_bytes());
    }

    pub fn write_msg(&mut self, field: u32, sub: PbWriter) {
        let data = sub.into_bytes();
        self.write_bytes(field, &data);
    }
}

pub struct PbReader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> PbReader<'a> {
    pub fn new(buf: &'a [u8]) -> Self {
        Self { buf, pos: 0 }
    }

    pub fn next_field(&mut self) -> Option<(u32, u8)> {
        if self.pos >= self.buf.len() {
            return None;
        }
        let tag = self.read_varint()? as u32;
        if tag == 0 {
            return None;
        }
        Some((tag >> 3, (tag & 7) as u8))
    }

    pub fn read_varint(&mut self) -> Option<u64> {
        let mut out = 0u64;
        let mut shift = 0u32;
        while self.pos < self.buf.len() {
            let b = self.buf[self.pos];
            self.pos += 1;
            out |= u64::from(b & 0x7f) << shift;
            if b & 0x80 == 0 {
                return Some(out);
            }
            shift += 7;
            if shift >= 64 {
                return None;
            }
        }
        None
    }

    pub fn read_bytes(&mut self) -> Option<&'a [u8]> {
        let len = self.read_varint()? as usize;
        if self.pos + len > self.buf.len() {
            return None;
        }
        let slice = &self.buf[self.pos..self.pos + len];
        self.pos += len;
        Some(slice)
    }

    pub fn read_string(&mut self) -> Option<String> {
        let b = self.read_bytes()?;
        Some(String::from_utf8_lossy(b).into_owned())
    }

    pub fn skip(&mut self, wire_type: u8) -> bool {
        match wire_type {
            0 => self.read_varint().is_some(),
            1 => {
                if self.pos + 8 > self.buf.len() {
                    return false;
                }
                self.pos += 8;
                true
            }
            2 => self.read_bytes().is_some(),
            5 => {
                if self.pos + 4 > self.buf.len() {
                    return false;
                }
                self.pos += 4;
                true
            }
            _ => false,
        }
    }
}

// ---------------------------------------------------------------------------
// Typed SABR Request / Response Messages
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Default)]
pub struct SabrFormatId {
    pub itag: i32,
    pub last_modified: u64,
    pub xtags: Option<String>,
}

impl SabrFormatId {
    pub fn encode(&self) -> PbWriter {
        let mut w = PbWriter::default();
        w.write_int32(1, self.itag);
        if self.last_modified > 0 {
            w.write_uint64(2, self.last_modified);
        }
        if let Some(x) = &self.xtags {
            w.write_string(3, x);
        }
        w
    }

    pub fn decode(buf: &[u8]) -> Self {
        let mut r = PbReader::new(buf);
        let mut out = Self::default();
        while let Some((f, wt)) = r.next_field() {
            match (f, wt) {
                (1, 0) => out.itag = r.read_varint().unwrap_or(0) as i32,
                (2, 0) => out.last_modified = r.read_varint().unwrap_or(0),
                (3, 2) => out.xtags = r.read_string(),
                _ => {
                    if !r.skip(wt) {
                        break;
                    }
                }
            }
        }
        out
    }
}

#[derive(Debug, Clone, Default)]
pub struct SabrBufferedRange {
    pub format_id: SabrFormatId,
    pub start_time_ms: i64,
    pub duration_ms: i64,
    pub start_segment_index: i32,
    pub end_segment_index: i32,
    pub timescale: i32,
    pub start_ticks: i64,
    pub duration_ticks: i64,
}

impl SabrBufferedRange {
    pub fn encode(&self) -> PbWriter {
        let mut w = PbWriter::default();
        w.write_msg(1, self.format_id.encode());
        w.write_int64(2, self.start_time_ms);
        w.write_int64(3, self.duration_ms);
        w.write_int32(4, self.start_segment_index);
        w.write_int32(5, self.end_segment_index);
        if self.timescale > 0 {
            let mut tr = PbWriter::default();
            tr.write_int64(1, self.start_ticks);
            tr.write_int64(2, self.duration_ticks);
            tr.write_int32(3, self.timescale);
            w.write_msg(6, tr);
        }
        w
    }
}

#[derive(Debug, Clone)]
pub struct SabrContextEntry {
    pub ctx_type: i32,
    pub value: Vec<u8>,
}

pub struct SabrAbrRequest<'a> {
    pub client_name: i32,
    pub client_version: &'a str,
    pub player_time_ms: i64,
    pub bandwidth_estimate: i64,
    pub init_formats: &'a [SabrFormatId],
    pub selected_audio_formats: &'a [SabrFormatId],
    pub buffered_ranges: &'a [SabrBufferedRange],
    pub ustreamer_config: Option<&'a [u8]>,
    pub po_token: Option<&'a [u8]>,
    pub playback_cookie: Option<&'a [u8]>,
    pub sabr_contexts: &'a [SabrContextEntry],
    pub unsent_sabr_contexts: &'a [i32],
}

impl<'a> SabrAbrRequest<'a> {
    pub fn encode(&self) -> Vec<u8> {
        let mut abr_state = PbWriter::default();
        abr_state.write_int64(23, self.bandwidth_estimate);
        abr_state.write_int64(28, self.player_time_ms);
        abr_state.write_float(35, 1.0);
        // EnabledTrackTypes::AUDIO_ONLY = 1
        abr_state.write_int32(40, 1);

        let mut client_info = PbWriter::default();
        client_info.write_int32(16, self.client_name);
        client_info.write_string(17, self.client_version);

        let mut streamer_ctx = PbWriter::default();
        streamer_ctx.write_msg(1, client_info);
        if let Some(po) = self.po_token {
            streamer_ctx.write_bytes(2, po);
        }
        if let Some(cookie) = self.playback_cookie {
            streamer_ctx.write_bytes(3, cookie);
        }
        for ctx in self.sabr_contexts {
            let mut sc = PbWriter::default();
            sc.write_int32(1, ctx.ctx_type);
            sc.write_bytes(2, &ctx.value);
            streamer_ctx.write_msg(5, sc);
        }
        for &unsent in self.unsent_sabr_contexts {
            streamer_ctx.write_int32(6, unsent);
        }

        let mut req = PbWriter::default();
        req.write_msg(1, abr_state);
        for fmt in self.init_formats {
            req.write_msg(2, fmt.encode());
        }
        for br in self.buffered_ranges {
            req.write_msg(3, br.encode());
        }
        if let Some(cfg) = self.ustreamer_config {
            if !cfg.is_empty() {
                req.write_bytes(5, cfg);
            }
        }
        for fmt in self.selected_audio_formats {
            req.write_msg(16, fmt.encode());
        }
        req.write_msg(19, streamer_ctx);
        req.into_bytes()
    }
}

#[derive(Debug, Clone, Default)]
pub struct DecodedMediaHeader {
    pub header_id: u32,
    pub video_id: String,
    pub itag: i32,
    pub is_init_seg: bool,
    pub segment_num: i32,
    pub start_ms: i64,
    pub duration_ms: i64,
    pub format_id: Option<SabrFormatId>,
}

impl DecodedMediaHeader {
    pub fn decode(buf: &[u8]) -> Self {
        let mut r = PbReader::new(buf);
        let mut out = Self::default();
        while let Some((f, wt)) = r.next_field() {
            match (f, wt) {
                (1, 0) => out.header_id = r.read_varint().unwrap_or(0) as u32,
                (2, 2) => out.video_id = r.read_string().unwrap_or_default(),
                (3, 0) => out.itag = r.read_varint().unwrap_or(0) as i32,
                (8, 0) => out.is_init_seg = r.read_varint().unwrap_or(0) != 0,
                (9, 0) => out.segment_num = r.read_varint().unwrap_or(0) as i32,
                (11, 0) => out.start_ms = r.read_varint().unwrap_or(0) as i64,
                (12, 0) => out.duration_ms = r.read_varint().unwrap_or(0) as i64,
                (13, 2) => {
                    if let Some(b) = r.read_bytes() {
                        out.format_id = Some(SabrFormatId::decode(b));
                    }
                }
                _ => {
                    if !r.skip(wt) {
                        break;
                    }
                }
            }
        }
        out
    }
}

#[derive(Debug, Clone, Default)]
pub struct DecodedNextRequestPolicy {
    pub backoff_time_ms: i32,
    pub playback_cookie: Option<Vec<u8>>,
}

impl DecodedNextRequestPolicy {
    pub fn decode(buf: &[u8]) -> Self {
        let mut r = PbReader::new(buf);
        let mut out = Self::default();
        while let Some((f, wt)) = r.next_field() {
            match (f, wt) {
                (4, 0) => out.backoff_time_ms = r.read_varint().unwrap_or(0) as i32,
                (7, 2) => out.playback_cookie = r.read_bytes().map(|b| b.to_vec()),
                _ => {
                    if !r.skip(wt) {
                        break;
                    }
                }
            }
        }
        out
    }
}

#[derive(Debug, Clone, Default)]
pub struct DecodedFormatInit {
    pub end_time_ms: Option<i64>,
    pub end_segment_num: Option<i64>,
    pub mime_type: String,
    pub format_id: Option<SabrFormatId>,
}

impl DecodedFormatInit {
    pub fn decode(buf: &[u8]) -> Self {
        let mut r = PbReader::new(buf);
        let mut out = Self::default();
        while let Some((f, wt)) = r.next_field() {
            match (f, wt) {
                (2, 2) => {
                    if let Some(b) = r.read_bytes() {
                        out.format_id = Some(SabrFormatId::decode(b));
                    }
                }
                (3, 0) => out.end_time_ms = r.read_varint().map(|v| v as i64),
                (4, 0) => out.end_segment_num = r.read_varint().map(|v| v as i64),
                (5, 2) => out.mime_type = r.read_string().unwrap_or_default(),
                _ => {
                    if !r.skip(wt) {
                        break;
                    }
                }
            }
        }
        out
    }
}

pub fn decode_sabr_redirect(buf: &[u8]) -> Option<String> {
    let mut r = PbReader::new(buf);
    while let Some((f, wt)) = r.next_field() {
        if f == 1 && wt == 2 {
            return r.read_string();
        }
        if !r.skip(wt) {
            break;
        }
    }
    None
}

pub fn decode_sabr_error(buf: &[u8]) -> (String, i32) {
    let mut r = PbReader::new(buf);
    let mut err_type = String::new();
    let mut code = 0i32;
    while let Some((f, wt)) = r.next_field() {
        match (f, wt) {
            (1, 2) => err_type = r.read_string().unwrap_or_default(),
            (2, 0) => code = r.read_varint().unwrap_or(0) as i32,
            _ => {
                if !r.skip(wt) {
                    break;
                }
            }
        }
    }
    (err_type, code)
}

pub fn decode_sabr_context_update(buf: &[u8]) -> Option<(i32, Vec<u8>, bool)> {
    let mut r = PbReader::new(buf);
    let mut ctx_type = None;
    let mut value = None;
    let mut send_by_default = false;
    while let Some((f, wt)) = r.next_field() {
        match (f, wt) {
            (1, 0) => ctx_type = r.read_varint().map(|v| v as i32),
            (3, 2) => value = r.read_bytes().map(|b| b.to_vec()),
            (4, 0) => send_by_default = r.read_varint().unwrap_or(0) != 0,
            _ => {
                if !r.skip(wt) {
                    break;
                }
            }
        }
    }
    Some((ctx_type?, value?, send_by_default))
}

pub fn decode_sabr_sending_policy(buf: &[u8]) -> (Vec<i32>, Vec<i32>, Vec<i32>) {
    let mut r = PbReader::new(buf);
    let mut start = Vec::new();
    let mut stop = Vec::new();
    let mut discard = Vec::new();
    while let Some((f, wt)) = r.next_field() {
        match (f, wt) {
            (1, 0) => {
                if let Some(v) = r.read_varint() {
                    start.push(v as i32);
                }
            }
            (2, 0) => {
                if let Some(v) = r.read_varint() {
                    stop.push(v as i32);
                }
            }
            (3, 0) => {
                if let Some(v) = r.read_varint() {
                    discard.push(v as i32);
                }
            }
            _ => {
                if !r.skip(wt) {
                    break;
                }
            }
        }
    }
    (start, stop, discard)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ump_varint_and_frame_parser_split_chunks() {
        let mut frame = vec![20u8, 4u8, b'a', b'b', b'c', b'd'];
        frame.extend_from_slice(&[21u8, 2u8, 1u8, 99u8]);

        let mut parser = UmpFrameParser::default();
        parser.push(&frame[..3]);
        assert!(parser.next_part().is_none());
        parser.push(&frame[3..]);

        let (t1, p1) = parser.next_part().unwrap();
        assert_eq!(t1, 20);
        assert_eq!(&p1[..], b"abcd");

        let (t2, p2) = parser.next_part().unwrap();
        assert_eq!(t2, 21);
        assert_eq!(&p2[..], &[1u8, 99u8]);
        assert!(parser.next_part().is_none());
    }

    #[test]
    fn ump_part_over_size_limit_marks_parser_failed() {
        let size = u32::try_from(UmpFrameParser::MAX_UMP_PART_SIZE + 1).unwrap();
        let mut frame = vec![0u8, 0xF0];
        frame.extend_from_slice(&size.to_le_bytes());

        let mut parser = UmpFrameParser::default();
        parser.push(&frame);

        assert!(parser.next_part().is_none());
        assert!(parser.is_failed());
    }

    #[test]
    fn abr_request_encodes_without_panic() {
        let fmt = SabrFormatId {
            itag: 251,
            last_modified: 1700000000000,
            xtags: None,
        };
        let bytes = SabrAbrRequest {
            client_name: 67,
            client_version: "1.20240101.01.00",
            player_time_ms: 0,
            bandwidth_estimate: 5_000_000,
            init_formats: std::slice::from_ref(&fmt),
            selected_audio_formats: std::slice::from_ref(&fmt),
            buffered_ranges: &[],
            ustreamer_config: Some(b"cfg"),
            po_token: None,
            playback_cookie: None,
            sabr_contexts: &[],
            unsent_sabr_contexts: &[],
        }
        .encode();
        assert!(!bytes.is_empty());
    }

    #[test]
    fn media_header_roundtrip() {
        let mut w = PbWriter::default();
        w.write_int32(1, 7);
        w.write_string(2, "H3Kzh6RrnMc");
        w.write_int32(3, 251);
        w.write_int32(9, 2);
        w.write_int64(11, 5000);
        w.write_int64(12, 5000);
        let decoded = DecodedMediaHeader::decode(&w.into_bytes());
        assert_eq!(decoded.header_id, 7);
        assert_eq!(decoded.video_id, "H3Kzh6RrnMc");
        assert_eq!(decoded.itag, 251);
        assert_eq!(decoded.segment_num, 2);
        assert_eq!(decoded.start_ms, 5000);
        assert_eq!(decoded.duration_ms, 5000);
    }
}
