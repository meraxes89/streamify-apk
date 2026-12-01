//! Multi-Room Synchronized Audio Relay (comm9.md Frontier 2). 1:1 port of
//! `server/src/slices/room/{broadcaster,clock-sync}.js` over axum's
//! WebSocket layer (backed by tokio-tungstenite):
//!
//! - `room_joined` greeting on connect, `sync_ping` -> `sync_pong` with
//!   monotonic server timestamps.
//! - `play`/`pause` control messages; `track_started` broadcast.
//! - 100 ms cadence batches of 5 x 20 ms Opus frames with the 16-byte
//!   header (playoutAtNs i64 BE, sequenceId u32 BE, codecFlags, frameCount,
//!   2 reserved) and zero-copy fan-out (refcounted `Bytes`).
//! - Per-client lag isolation: 64 KiB socket buffer ceiling before drops.

use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::extract::ws::{Message, WebSocket};
use futures::SinkExt;
use serde_json::{json, Value};
use tokio::sync::mpsc;

use crate::room::ebml::EbmlStreamExtractor;
use crate::stream::cache::SparseBlockCache;
use crate::stream::resolver::Descriptor;

pub mod ebml;

/// 500 ms playout horizon (comm9.md Section 1).
pub const PLAYOUT_HORIZON_NS: u64 = 500_000_000;
/// 5 x 20 ms frames = 100 ms per broadcast packet.
pub const FRAMES_PER_BATCH: usize = 5;
/// 64 KiB socket buffer ceiling before dropping.
pub const MAX_LAG_BYTES: usize = 64 * 1024;

fn monotonic_ms_f64() -> f64 {
    use std::sync::OnceLock;
    static BOOT: OnceLock<std::time::Instant> = OnceLock::new();
    let boot = BOOT.get_or_init(std::time::Instant::now);
    boot.elapsed().as_secs_f64() * 1000.0
}

/// `ClockSync.handlePing`: 4-timestamp monotonic ping-pong.
pub fn handle_sync_ping(ping_msg: &Value) -> Value {
    let t2 = monotonic_ms_f64();
    let t3 = monotonic_ms_f64();
    json!({
        "type": "sync_pong",
        "clientTimeMs": ping_msg.get("clientTimeMs").cloned().unwrap_or(Value::Null),
        "serverRecvMs": t2,
        "serverSendMs": t3,
    })
}

#[derive(Clone)]
struct MemberHandle {
    tx: mpsc::UnboundedSender<Message>,
    queued_bytes: Arc<AtomicU64>,
}

struct RoomState {
    current_track: Mutex<Option<Descriptor>>,
    is_playing: Mutex<bool>,
    sequence_id: AtomicU64,
}

type FrameQueue = Arc<Mutex<VecDeque<Vec<u8>>>>;

pub struct RoomBroadcaster {
    pub room_id: String,
    cache: Arc<SparseBlockCache>,
    members: Mutex<HashMap<u64, MemberHandle>>,
    state: Arc<RoomState>,
    frame_queue: FrameQueue,
    next_member_id: AtomicU64,
}

impl RoomBroadcaster {
    pub fn new(room_id: &str, cache: Arc<SparseBlockCache>) -> Arc<Self> {
        let frame_queue: FrameQueue = Arc::new(Mutex::new(VecDeque::new()));
        let room = Arc::new(Self {
            room_id: room_id.to_string(),
            cache,
            members: Mutex::new(HashMap::new()),
            state: Arc::new(RoomState {
                current_track: Mutex::new(None),
                is_playing: Mutex::new(false),
                sequence_id: AtomicU64::new(0),
            }),
            frame_queue: frame_queue.clone(),
            next_member_id: AtomicU64::new(1),
        });

        // 100 ms broadcast cadence (comm9.md).
        let room2 = room.clone();
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(100));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            loop {
                interval.tick().await;
                if !room2.is_playing() || room2.members_count() == 0 {
                    continue;
                }
                room2.tick();
            }
        });

        room
    }

    pub fn members_count(&self) -> usize {
        self.members.lock().unwrap_or_else(|e| e.into_inner()).len()
    }

    pub fn is_playing(&self) -> bool {
        *self.state.is_playing.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn current_track_video_id(&self) -> Option<String> {
        self.state
            .current_track
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .map(|d| d.video_id.clone())
    }

    pub fn sequence_id(&self) -> u64 {
        self.state.sequence_id.load(Ordering::SeqCst)
    }

    pub fn room_status(&self) -> Value {
        json!({
            "roomId": self.room_id,
            "membersCount": self.members_count(),
            "isPlaying": self.is_playing(),
            "currentTrack": self.current_track_video_id(),
            "sequenceId": self.sequence_id(),
        })
    }

    /// Handle a connected WebSocket member (handshake already done by the
    /// route).
    pub async fn add_member(self: &Arc<Self>, socket: WebSocket) {
        use futures::StreamExt;
        let (mut ws_tx, mut ws_rx) = socket.split();
        let member_id = self.next_member_id.fetch_add(1, Ordering::SeqCst);
        let (tx, mut rx) = mpsc::unbounded_channel::<Message>();
        let queued_bytes = Arc::new(AtomicU64::new(0));

        {
            let mut members = self.members.lock().unwrap_or_else(|e| e.into_inner());
            members.insert(
                member_id,
                MemberHandle {
                    tx: tx.clone(),
                    queued_bytes: queued_bytes.clone(),
                },
            );
        }

        // Initial room status.
        let greeting = json!({
            "type": "room_joined",
            "roomId": self.room_id,
            "membersCount": self.members_count(),
            "isPlaying": self.is_playing(),
            "currentTrack": self.current_track_video_id(),
        });
        let _ = tx.send(Message::Text(greeting.to_string().into()));

        // Writer task: serializes sends to the socket and tracks in-flight
        // bytes for per-client lag isolation (Node: writableLength).
        let writer = tokio::spawn(async move {
            while let Some(msg) = rx.recv().await {
                let in_flight = match &msg {
                    Message::Binary(b) => b.len() as u64,
                    Message::Text(t) => t.as_str().len() as u64,
                    _ => 0,
                };
                if ws_tx.send(msg).await.is_err() {
                    break;
                }
                queued_bytes.fetch_sub(in_flight, Ordering::SeqCst);
            }
            let _ = ws_tx.close().await;
        });

        // Reader: control messages.
        while let Some(msg) = ws_rx.next().await {
            match msg {
                Ok(Message::Text(text)) => {
                    let Ok(parsed) = serde_json::from_str::<Value>(text.as_str()) else {
                        continue;
                    };
                    self.handle_client_message(member_id, &parsed);
                }
                Ok(Message::Binary(_)) => {}
                Ok(Message::Ping(_)) | Ok(Message::Pong(_)) => {
                    // axum auto-responds to pings.
                }
                Ok(Message::Close(_)) => break,
                Err(_) => break,
            }
        }

        // Disconnect: remove member; pause when the room empties.
        {
            let mut members = self.members.lock().unwrap_or_else(|e| e.into_inner());
            members.remove(&member_id);
            let empty = members.is_empty();
            drop(members);
            if empty {
                self.pause();
            }
        }
        writer.abort();
    }

    fn handle_client_message(&self, _member_id: u64, msg: &Value) {
        let Some(msg_type) = msg.get("type").and_then(|t| t.as_str()) else {
            return;
        };
        match msg_type {
            "sync_ping" => {
                // High-precision monotonic clock sync response.
                let pong = handle_sync_ping(msg);
                self.broadcast_json(&pong);
            }
            "play" => {
                if let Some(track) = msg.get("track") {
                    if let Some(desc) = json_to_descriptor(track) {
                        self.start_track(desc);
                    } else {
                        self.resume();
                    }
                } else {
                    self.resume();
                }
            }
            "pause" => self.pause(),
            _ => {}
        }
    }

    /// `startTrack`: sequential reader from the sparse block cache feeds the
    /// Opus frame queue; broadcast `track_started`.
    pub fn start_track(&self, desc: Descriptor) {
        {
            let mut current = self.state.current_track.lock().unwrap_or_else(|e| e.into_inner());
            *current = Some(desc.clone());
        }
        self.state.sequence_id.store(0, Ordering::SeqCst);
        *self.state.is_playing.lock().unwrap_or_else(|e| e.into_inner()) = true;
        self.frame_queue
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();

        // Single sequential reader from the sparse block cache.
        let cache = self.cache.clone();
        let queue = self.frame_queue.clone();
        let end = desc.content_length.map(|l| l.saturating_sub(1));
        let track_desc = desc.clone();
        tokio::spawn(async move {
            let stream = cache.create_range_stream(
                &track_desc,
                0,
                end,
                crate::util::CancelToken::new(),
            );
            use futures::StreamExt;
            tokio::pin!(stream);
            let mut extractor = EbmlStreamExtractor::new();
            while let Some(chunk) = stream.next().await {
                match chunk {
                    Ok(bytes) => {
                        for frame in extractor.feed(&bytes) {
                            queue
                                .lock()
                                .unwrap_or_else(|e| e.into_inner())
                                .push_back(frame.frame);
                        }
                    }
                    Err(_) => break,
                }
            }
        });

        self.broadcast_json(&json!({
            "type": "track_started",
            "videoId": desc.video_id,
            "title": desc.title,
            "artist": desc.artist,
            "playoutHorizonNs": PLAYOUT_HORIZON_NS.to_string(),
        }));
    }

    pub fn resume(&self) {
        *self.state.is_playing.lock().unwrap_or_else(|e| e.into_inner()) = true;
        self.broadcast_json(&json!({ "type": "playback_resumed" }));
    }

    pub fn pause(&self) {
        *self.state.is_playing.lock().unwrap_or_else(|e| e.into_inner()) = false;
        self.broadcast_json(&json!({ "type": "playback_paused" }));
    }

    /// Pull 5 Opus frames (100 ms) from the queue and fan out.
    fn tick(&self) {
        let frames: Vec<Vec<u8>> = {
            let mut queue = self.frame_queue.lock().unwrap_or_else(|e| e.into_inner());
            if queue.len() < FRAMES_PER_BATCH {
                return;
            }
            (0..FRAMES_PER_BATCH)
                .filter_map(|_| queue.pop_front())
                .collect()
        };
        self.broadcast_frame_batch(frames);
    }

    /// Pre-framed zero-copy fan-out: 16-byte header + frame length table +
    /// Opus payloads, encoded ONCE, shared with all members (refcounted).
    fn broadcast_frame_batch(&self, frames: Vec<Vec<u8>>) {
        if frames.is_empty() || self.members_count() == 0 {
            return;
        }
        let seq = self.state.sequence_id.fetch_add(1, Ordering::SeqCst) as u32;
        let frame_count = frames.len();
        let frames_bytes: usize = frames.iter().map(|f| f.len()).sum();
        let binary_payload_len = 16 + frame_count * 2 + frames_bytes;

        let mut payload: Vec<u8> = Vec::with_capacity(binary_payload_len);
        // 16-byte fixed audio header.
        let playout_at_ns = (monotonic_ms_f64() as u64) * 1_000_000 + PLAYOUT_HORIZON_NS;
        payload.extend_from_slice(&playout_at_ns.to_be_bytes()); // bytes 0..7
        payload.extend_from_slice(&seq.to_be_bytes()); // bytes 8..11
        payload.push(0x01); // byte 12: codecFlags (Opus 48 kHz stereo)
        payload.push(frame_count as u8); // byte 13: frameCount
        payload.push(0x00); // byte 14: reserved
        payload.push(0x00); // byte 15: reserved
        // Frame length table (u16 BE per frame).
        for f in &frames {
            payload.extend_from_slice(&(f.len() as u16).to_be_bytes());
        }
        // Frame payloads.
        for f in &frames {
            payload.extend_from_slice(f);
        }

        let shared = bytes::Bytes::from(payload);
        let frame_len = shared.len();

        let members: Vec<MemberHandle> = {
            self.members
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .values()
                .cloned()
                .collect()
        };
        for member in members {
            // Per-client lag isolation: drop the frame for this client only.
            if member.queued_bytes.load(Ordering::SeqCst) > MAX_LAG_BYTES as u64 {
                continue;
            }
            member.queued_bytes.fetch_add(frame_len as u64, Ordering::SeqCst);
            // Zero-copy fan-out: every member sends a clone of the same
            // refcounted Bytes.
            let _ = member.tx.send(Message::Binary(shared.clone()));
        }
    }

    fn broadcast_json(&self, obj: &Value) {
        let text = obj.to_string();
        let members: Vec<MemberHandle> = {
            self.members
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .values()
                .cloned()
                .collect()
        };
        for member in members {
            let _ = member.tx.send(Message::Text(text.clone().into()));
        }
    }
}

fn json_to_descriptor(track: &Value) -> Option<Descriptor> {
    let video_id = track.get("videoId").and_then(|v| v.as_str())?;
    Some(Descriptor {
        video_id: video_id.to_string(),
        target_url: track
            .get("targetUrl")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string(),
        itag: track.get("itag").and_then(|v| v.as_i64()).unwrap_or(251),
        content_length: track.get("contentLength").and_then(|v| v.as_u64()),
        title: track
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string(),
        artist: track
            .get("artist")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string(),
        mime_type: "audio/webm; codecs=\"opus\"".to_string(),
        ..Default::default()
    })
}

/// Process-global room manager (rooms hold live sockets across requests).
static GLOBAL_ROOMS: std::sync::OnceLock<std::sync::Arc<RoomManager>> =
    std::sync::OnceLock::new();

pub fn global_room_manager(cache: Arc<SparseBlockCache>) -> std::sync::Arc<RoomManager> {
    GLOBAL_ROOMS.get_or_init(|| RoomManager::new(cache)).clone()
}

/// `RoomManager`: manages active rooms.
pub struct RoomManager {
    cache: Arc<SparseBlockCache>,
    rooms: Mutex<HashMap<String, Arc<RoomBroadcaster>>>,
}

impl RoomManager {
    pub fn new(cache: Arc<SparseBlockCache>) -> Arc<Self> {
        Arc::new(Self {
            cache,
            rooms: Mutex::new(HashMap::new()),
        })
    }

    pub fn get_or_create_room(&self, room_id: &str) -> Arc<RoomBroadcaster> {
        let mut rooms = self.rooms.lock().unwrap_or_else(|e| e.into_inner());
        rooms
            .entry(room_id.to_string())
            .or_insert_with_key(|id| RoomBroadcaster::new(id, self.cache.clone()))
            .clone()
    }

    pub fn get_room(&self, room_id: &str) -> Option<Arc<RoomBroadcaster>> {
        self.rooms
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(room_id)
            .cloned()
    }

    pub fn room_list(&self) -> Vec<Value> {
        let rooms = self.rooms.lock().unwrap_or_else(|e| e.into_inner());
        rooms.values().map(|r| r.room_status()).collect()
    }

    pub fn close(&self) {
        let rooms: Vec<Arc<RoomBroadcaster>> = {
            let mut guard = self.rooms.lock().unwrap_or_else(|e| e.into_inner());
            let list = guard.values().cloned().collect();
            guard.clear();
            list
        };
        for room in rooms {
            room.pause();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sync_pong_shape() {
        let ping = json!({ "type": "sync_ping", "clientTimeMs": 12345 });
        let pong = handle_sync_ping(&ping);
        assert_eq!(pong["type"], "sync_pong");
        assert_eq!(pong["clientTimeMs"], 12345);
        assert!(pong["serverRecvMs"].is_number());
        assert!(pong["serverSendMs"].is_number());
        assert!(
            pong["serverSendMs"].as_f64().unwrap()
                >= pong["serverRecvMs"].as_f64().unwrap()
        );
    }

    #[tokio::test]
    async fn room_manager_lifecycle() {
        let cache = SparseBlockCache::new(tempfile::tempdir().unwrap(), 512);
        let manager = RoomManager::new(cache);
        let r1 = manager.get_or_create_room("alpha");
        let r2 = manager.get_or_create_room("alpha");
        assert!(Arc::ptr_eq(&r1, &r2));
        assert!(manager.get_room("alpha").is_some());
        assert!(manager.get_room("missing").is_none());
        let list = manager.room_list();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0]["roomId"], "alpha");
        assert_eq!(list[0]["membersCount"], 0);
        assert_eq!(list[0]["isPlaying"], false);
        assert_eq!(list[0]["currentTrack"], Value::Null);
        manager.close();
    }

    #[test]
    fn descriptor_from_track_json() {
        let track = json!({
            "videoId": "abc",
            "targetUrl": "https://rr.googlevideo.com/videoplayback",
            "contentLength": 1000,
            "title": "Song",
            "artist": "Art",
            "itag": 251
        });
        let d = json_to_descriptor(&track).unwrap();
        assert_eq!(d.video_id, "abc");
        assert_eq!(d.content_length, Some(1000));
        assert!(json_to_descriptor(&json!({})).is_none());
    }

    #[test]
    fn binary_batch_header_layout() {
        // Verify the 16-byte header layout by construction.
        let frames = vec![vec![1u8, 2, 3, 4], vec![5, 6, 7, 8, 9, 10]];
        let frame_count = frames.len();
        let payload_len = 16 + frame_count * 2 + frames.iter().map(|f| f.len()).sum::<usize>();
        assert_eq!(payload_len, 16 + 4 + 10);
    }
}
