//! Prost-generated SABR protobuf codec + YouTube UMP binary frame parser.
//!
//! Schema is compiled from `third_party/protos/youtube/api/sabr.proto`, pinned
//! against `googlevideo`'s generated protobuf definitions.

pub mod proto {
    include!(concat!(env!("OUT_DIR"), "/youtube.api.sabr.rs"));
}

use base64::Engine as _;
use bytes::Bytes;
use prost::Message;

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

/// Largest accepted UMP part. A declared size above this is rejected instead
/// of buffered until the process runs out of memory.
pub const MAX_UMP_PART_SIZE: usize = 8 * 1024 * 1024;

/// Incremental UMP frame parser yielding `(part_type, payload)` pairs.
#[derive(Default)]
pub struct UmpFrameParser {
    buf: Vec<u8>,
    failed: bool,
}

impl UmpFrameParser {
    pub fn push(&mut self, chunk: &[u8]) {
        self.buf.extend_from_slice(chunk);
    }

    pub fn next_part(&mut self) -> Option<(u32, Bytes)> {
        if self.failed {
            return None;
        }
        let (part_type, off1) = read_ump_varint(&self.buf, 0)?;
        let (part_size, off2) = read_ump_varint(&self.buf, off1)?;
        let size = part_size as usize;
        if size > MAX_UMP_PART_SIZE {
            self.failed = true;
            self.buf.clear();
            return None;
        }
        if self.buf.len() < off2.saturating_add(size) {
            return None;
        }
        let payload = Bytes::copy_from_slice(&self.buf[off2..off2 + size]);
        self.buf.drain(..off2 + size);
        Some((part_type, payload))
    }

    /// True after a declared part exceeded [MAX_UMP_PART_SIZE].
    pub fn is_failed(&self) -> bool {
        self.failed
    }
}

/// Decode a YouTube UMP variable-length integer (1–5 bytes).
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
        1 => first as u32,
        2 => ((first as u32 & 0x3f) << 8) | (buf[offset + 1] as u32),
        3 => {
            ((first as u32 & 0x1f) << 16)
                | ((buf[offset + 1] as u32) << 8)
                | (buf[offset + 2] as u32)
        }
        4 => {
            ((first as u32 & 0x0f) << 24)
                | ((buf[offset + 1] as u32) << 16)
                | ((buf[offset + 2] as u32) << 8)
                | (buf[offset + 3] as u32)
        }
        _ => {
            (buf[offset + 1] as u32)
                | ((buf[offset + 2] as u32) << 8)
                | ((buf[offset + 3] as u32) << 16)
                | ((buf[offset + 4] as u32) << 24)
        }
    };
    Some((val, offset + len))
}

/// Decode `videoPlaybackUstreamerConfig` from base64 (URL-safe or standard,
/// padded or unpadded) into raw bytes.
pub fn decode_ustreamer_config(b64: &str) -> Vec<u8> {
    if b64.is_empty() {
        return Vec::new();
    }
    base64::engine::general_purpose::URL_SAFE
        .decode(b64)
        .or_else(|_| base64::engine::general_purpose::URL_SAFE_NO_PAD.decode(b64))
        .or_else(|_| base64::engine::general_purpose::STANDARD.decode(b64))
        .or_else(|_| base64::engine::general_purpose::STANDARD_NO_PAD.decode(b64))
        .unwrap_or_default()
}

/// Encode a `VideoPlaybackAbrRequest` using prost-generated types.
pub fn encode_abr_request(req: &proto::VideoPlaybackAbrRequest) -> Vec<u8> {
    req.encode_to_vec()
}

/// Decode a `VideoPlaybackAbrRequest` using prost-generated types.
pub fn decode_abr_request(bytes: &[u8]) -> Result<proto::VideoPlaybackAbrRequest, prost::DecodeError> {
    proto::VideoPlaybackAbrRequest::decode(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn abr_request_prost_round_trip() {
        let req = proto::VideoPlaybackAbrRequest {
            client_abr_state: Some(proto::ClientAbrState {
                bandwidth_estimate: Some(1_000_000),
                player_time_ms: Some(0),
                playback_rate: Some(1.0),
                enabled_track_types_bitfield: Some(1),
                ..Default::default()
            }),
            selected_audio_format_ids: vec![proto::FormatId {
                itag: Some(251),
                last_modified: Some(1_700_000_000_000),
                xtags: None,
            }],
            video_playback_ustreamer_config: Some(vec![0x08, 0x02, 0x10, 0x01]),
            streamer_context: Some(proto::StreamerContext {
                client_info: Some(proto::ClientInfo {
                    client_name: Some(67),
                    client_version: Some("1.20240101.01.00".into()),
                    ..Default::default()
                }),
                ..Default::default()
            }),
            ..Default::default()
        };
        let encoded = encode_abr_request(&req);
        let decoded = decode_abr_request(&encoded).expect("decode");
        assert_eq!(decoded.selected_audio_format_ids[0].itag, Some(251));
        assert_eq!(
            decoded
                .streamer_context
                .unwrap()
                .client_info
                .unwrap()
                .client_name,
            Some(67)
        );
    }

    #[test]
    fn oversized_ump_part_is_rejected() {
        let mut parser = UmpFrameParser::default();
        // part_type=1, declared size=9 MiB (5-byte varint: 0xF0 + LE u32 0x00900000, over MAX_UMP_PART_SIZE).
        parser.push(&[1, 0xF0, 0x00, 0x00, 0x90, 0x00]);
        assert!(parser.next_part().is_none());
        assert!(parser.is_failed());
    }

    #[test]
    fn ump_varint_decodes_one_and_two_byte_values() {
        assert_eq!(read_ump_varint(&[44], 0), Some((44, 1)));
        assert_eq!(read_ump_varint(&[0x81, 0x00], 0), Some((256, 2)));
    }
}
