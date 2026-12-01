//! Port of `server/src/slices/room/*` — multi-room synchronized audio
//! relay.
//!
//! * HTTP room catalog: `GET /api/room/list`, `GET /api/room/:roomId`.
//! * `WS /api/room/:roomId/sync` (axum's WebSocket — tokio-tungstenite
//!   transport — handles the RFC 6455 upgrade): `room_joined`,
//!   `track_started`, `playback_paused`, `playback_resumed` JSON control
//!   frames, `sync_ping` → `sync_pong`, and 100 ms binary Opus frame
//!   batches (16-byte header + u16 BE length table + packets) exactly
//!   matching the Node wire format.

pub mod clock_sync;
pub mod ebml;

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::extract::ws::{Message, WebSocket};
use axum::extract::State;
use bytes::{BufMut, Bytes, BytesMut};
use futures::{SinkExt, StreamExt};
use serde_json::{json, Value};
use tokio::sync::mpsc;
use tokio::task::AbortHandle;
use tokio_util::sync::CancellationToken;

use crate::stream::cache::SparseBlockCache;
use crate::stream::StreamDescriptor;

/// 500 ms playout horizon (comm9.md Section 1).
pub const PLAYOUT_HORIZON_NS: u64 = 500_000_000;
/// 5 x 20ms frames = 100 ms per broadcast packet.
pub const FRAMES_PER_BATCH: usize = 5;
/// 64 KiB socket buffer ceiling before dropping frames per client.
pub const MAX_LAG_BYTES: u64 = 64 * 1024;

struct MemberInner {
    client_ip: String,
    tx: mpsc::UnboundedSender<Message>,
    /// Bytes queued but not yet flushed to the socket (per-client lag
    /// isolation, the equivalent of `socket.writableLength`).
    pending_bytes: Arc<AtomicU64>,
    sent_packets: Arc<AtomicU64>,
    dropped_packets: Arc<AtomicU64>,
}

/// RoomMember represents a single connected room speaker / client.
#[derive(Clone)]
pub struct RoomMember {
    id: u64,
    inner: Arc<MemberInner>,
}

impl RoomMember {
    fn send_json(&self, value: &Value) {
        let _ = self.inner.tx.send(Message::text(value.to_string()));
    }

    pub fn client_ip(&self) -> &str {
        &self.inner.client_ip
    }

    pub fn sent_packets(&self) -> u64 {
        self.inner.sent_packets.load(Ordering::Relaxed)
    }

    pub fn dropped_packets(&self) -> u64 {
        self.inner.dropped_packets.load(Ordering::Relaxed)
    }
}

struct RoomState {
    current_track: Option<StreamDescriptor>,
    is_playing: bool,
    sequence_id: u32,
    frames_queue: Vec<ebml::OpusFrame>,
}

/// Multi-Room Synchronized Broadcaster (comm9.md Frontier 2).
pub struct RoomBroadcaster {
    pub room_id: String,
    cache: Arc<SparseBlockCache>,
    members: Mutex<Vec<RoomMember>>,
    state: Mutex<RoomState>,
    reader_abort: Mutex<Option<AbortHandle>>,
    tick_cancel: Mutex<CancellationToken>,
    ticker_running: AtomicBool,
    next_member_id: AtomicU64,
}

impl RoomBroadcaster {
    fn new(room_id: String, cache: Arc<SparseBlockCache>) -> Arc<Self> {
        Arc::new(Self {
            room_id,
            cache,
            members: Mutex::new(Vec::new()),
            state: Mutex::new(RoomState {
                current_track: None,
                is_playing: false,
                sequence_id: 0,
                frames_queue: Vec::new(),
            }),
            reader_abort: Mutex::new(None),
            tick_cancel: Mutex::new(CancellationToken::new()),
            ticker_running: AtomicBool::new(false),
            next_member_id: AtomicU64::new(1),
        })
    }

    pub fn members_count(&self) -> usize {
        self.members.lock().unwrap().len()
    }

    pub fn snapshot(&self) -> Value {
        let st = self.state.lock().unwrap();
        json!({
            "roomId": self.room_id,
            "membersCount": self.members.lock().unwrap().len(),
            "isPlaying": st.is_playing,
            "currentTrack": st.current_track.as_ref().map(|t| t.video_id.clone()),
            "sequenceId": st.sequence_id,
        })
    }

    /// Registers a member socket and sends the initial room status.
    fn add_member(&self, member: RoomMember) {
        let (members_count, is_playing, current_track) = {
            let mut members = self.members.lock().unwrap();
            members.push(member.clone());
            let st = self.state.lock().unwrap();
            (
                members.len(),
                st.is_playing,
                st.current_track.as_ref().map(|t| t.video_id.clone()),
            )
        };
        member.send_json(&json!({
            "type": "room_joined",
            "roomId": self.room_id,
            "membersCount": members_count,
            "isPlaying": is_playing,
            "currentTrack": current_track,
        }));
    }

    fn remove_member(&self, member_id: u64) {
        let empty = {
            let mut members = self.members.lock().unwrap();
            members.retain(|m| m.id != member_id);
            members.is_empty()
        };
        if empty {
            self.pause();
        }
    }

    /// Handle an incoming JSON control message.
    pub fn handle_client_message(self: &Arc<Self>, member: &RoomMember, msg: &Value) {
        let Some(msg_type) = msg.get("type").and_then(Value::as_str) else {
            return;
        };
        match msg_type {
            "sync_ping" => {
                let client_time_ms = msg.get("clientTimeMs").and_then(Value::as_f64).unwrap_or(0.0);
                let pong = clock_sync::handle_ping(client_time_ms);
                member.send_json(&pong);
            }
            "play" => {
                if let Some(track) = msg.get("track") {
                    if let Ok(desc) = serde_json::from_value::<StreamDescriptor>(track.clone()) {
                        self.start_track(desc);
                    }
                } else {
                    self.resume();
                }
            }
            "pause" => {
                self.pause();
            }
            _ => {}
        }
    }

    fn start_track(self: &Arc<Self>, desc: StreamDescriptor) {
        {
            let mut st = self.state.lock().unwrap();
            st.current_track = Some(desc.clone());
            st.sequence_id = 0;
            st.frames_queue.clear();
            st.is_playing = true;
        }

        // Kill any previous reader (Node: this.currentReader.destroy()).
        {
            let mut handle = self.reader_abort.lock().unwrap();
            if let Some(h) = handle.take() {
                h.abort();
            }
        }

        // Single sequential reader from the sparse block cache.
        let cache = self.cache.clone();
        let desc2 = desc.clone();
        let room = Arc::downgrade(self);
        let reader = tokio::spawn(async move {
            let cancel = CancellationToken::new();
            let end = desc2.content_length.map(|len| len.saturating_sub(1));
            let mut stream = cache.create_range_stream(&desc2, 0, end, cancel);
            // Incremental EBML parse: a cursor keeps every frame extracted
            // exactly once across chunk boundaries.
            let mut cursor = ebml::EbmlCursor::new();
            while let Some(chunk) = stream.next().await {
                match chunk {
                    Ok(bytes) => {
                        cursor.extend(&bytes);
                        let (_, frames) = cursor.extract_incremental();
                        let room = match room.upgrade() {
                            Some(r) => r,
                            None => break,
                        };
                        let mut st = room.state.lock().unwrap();
                        if !st.is_playing {
                            break;
                        }
                        st.frames_queue.extend(frames);
                    }
                    Err(_) => break,
                }
            }
        });
        *self.reader_abort.lock().unwrap() = Some(reader.abort_handle());

        // 100 ms cadence ticker.
        self.ensure_ticker();
        self.broadcast_json(&json!({
            "type": "track_started",
            "videoId": desc.video_id,
            "title": desc.title,
            "artist": desc.artist,
            "playoutHorizonNs": PLAYOUT_HORIZON_NS.to_string(),
        }));
    }

    fn resume(self: &Arc<Self>) {
        {
            let mut st = self.state.lock().unwrap();
            st.is_playing = true;
        }
        self.ensure_ticker();
        self.broadcast_json(&json!({ "type": "playback_resumed" }));
    }

    fn pause(&self) {
        {
            let mut st = self.state.lock().unwrap();
            st.is_playing = false;
        }
        {
            let token = self.tick_cancel.lock().unwrap();
            token.cancel();
        }
        self.ticker_running.store(false, Ordering::SeqCst);
        self.broadcast_json(&json!({ "type": "playback_paused" }));
    }

    fn ensure_ticker(self: &Arc<Self>) {
        if self.ticker_running.swap(true, Ordering::SeqCst) {
            return; // already ticking
        }
        let cancel = {
            let mut token = self.tick_cancel.lock().unwrap();
            let fresh = CancellationToken::new();
            *token = fresh.clone();
            fresh
        };
        let room = Arc::downgrade(self);
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(100));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            interval.tick().await; // consume the immediate first tick
            loop {
                interval.tick().await;
                if cancel.is_cancelled() {
                    if let Some(room) = room.upgrade() {
                        room.ticker_running.store(false, Ordering::SeqCst);
                    }
                    break;
                }
                let Some(room) = room.upgrade() else {
                    break;
                };
                room.tick();
            }
        });
    }

    /// 100 ms cadence: pull 5 Opus frames (100 ms) from the queue.
    fn tick(&self) {
        let (is_playing, members_count) = {
            let st = self.state.lock().unwrap();
            (st.is_playing, self.members.lock().unwrap().len())
        };
        if !is_playing || members_count == 0 {
            return;
        }
        let batch: Vec<ebml::OpusFrame> = {
            let mut st = self.state.lock().unwrap();
            if st.frames_queue.len() < FRAMES_PER_BATCH {
                return;
            }
            st.frames_queue.drain(..FRAMES_PER_BATCH).collect()
        };
        let playout_at_ns = crate::util::hrtime_ns_now() as u64 + PLAYOUT_HORIZON_NS;
        self.broadcast_frame_batch(&batch, playout_at_ns);
    }

    /// Pre-framed zero-copy fan-out (comm9.md Section 1): builds the
    /// binary payload once (16-byte header + u16 BE length table + Opus
    /// packets) and sends the same refcounted `Bytes` to every member
    /// with per-client lag isolation.
    fn broadcast_frame_batch(&self, frames: &[ebml::OpusFrame], playout_at_ns: u64) {
        let members = self.members.lock().unwrap().clone();
        if frames.is_empty() || members.is_empty() {
            return;
        }

        let seq = {
            let mut st = self.state.lock().unwrap();
            let seq = st.sequence_id;
            st.sequence_id += 1;
            seq
        };
        let frame_count = frames.len() as u8;

        // 16-byte fixed header + (2 bytes * frameCount) + frame bytes.
        let frames_bytes: usize = frames.iter().map(|f| f.frame.len()).sum();
        let mut payload =
            BytesMut::with_capacity(16 + frames.len() * 2 + frames_bytes);
        payload.put_i64(playout_at_ns as i64); // bytes 0..8: playoutAtNs
        payload.put_u32(seq); // bytes 8..12: sequenceId
        payload.put_u8(0x01); // byte 12: codecFlags (Opus 48kHz stereo)
        payload.put_u8(frame_count); // byte 13: frameCount
        payload.put_u8(0x00); // byte 14: reserved
        payload.put_u8(0x00); // byte 15: reserved
        for f in frames {
            payload.put_u16(f.frame.len() as u16);
        }
        for f in frames {
            payload.extend_from_slice(&f.frame);
        }
        let binary: Bytes = payload.freeze();

        for member in members {
            // Per-client lag isolation: drop the batch only for this
            // client when its socket queue exceeds 64 KiB.
            if member.inner.pending_bytes.load(Ordering::Relaxed) > MAX_LAG_BYTES {
                member.inner.dropped_packets.fetch_add(1, Ordering::Relaxed);
                continue;
            }
            member
                .inner
                .pending_bytes
                .fetch_add(binary.len() as u64, Ordering::Relaxed);
            member.inner.sent_packets.fetch_add(1, Ordering::Relaxed);
            let _ = member.inner.tx.send(Message::binary(binary.clone()));
        }
    }

    fn broadcast_json(&self, value: &Value) {
        let members = self.members.lock().unwrap().clone();
        for member in members {
            member.send_json(value);
        }
    }
}

fn message_len(message: &Message) -> usize {
    match message {
        Message::Binary(b) => b.len(),
        Message::Text(t) => t.len(),
        Message::Ping(p) => p.len(),
        Message::Pong(p) => p.len(),
        _ => 0,
    }
}

/// RoomManager manages active rooms.
pub struct RoomManager {
    cache: Arc<SparseBlockCache>,
    rooms: Mutex<HashMap<String, Arc<RoomBroadcaster>>>,
}

impl RoomManager {
    pub fn new(cache: Arc<SparseBlockCache>) -> Self {
        Self {
            cache,
            rooms: Mutex::new(HashMap::new()),
        }
    }

    pub fn get_or_create_room(&self, room_id: &str) -> Arc<RoomBroadcaster> {
        let mut rooms = self.rooms.lock().unwrap();
        rooms
            .entry(room_id.to_string())
            .or_insert_with(|| RoomBroadcaster::new(room_id.to_string(), self.cache.clone()))
            .clone()
    }

    pub fn get_room(&self, room_id: &str) -> Option<Arc<RoomBroadcaster>> {
        self.rooms.lock().unwrap().get(room_id).cloned()
    }

    pub fn list_snapshot(&self) -> Vec<Value> {
        let rooms = self.rooms.lock().unwrap();
        rooms.values().map(|r| r.snapshot()).collect()
    }
}

// ---------------------------------------------------------------------------
// HTTP routes
// ---------------------------------------------------------------------------

/// `GET /api/room/list`
pub async fn room_list(
    State(state): State<crate::state::AppState>,
) -> axum::response::Response {
    use axum::response::IntoResponse;
    axum::Json(json!({ "status": "ok", "rooms": state.rooms.list_snapshot() })).into_response()
}

/// `GET /api/room/:roomId`
pub async fn room_get(
    State(state): State<crate::state::AppState>,
    axum::extract::Path(room_id): axum::extract::Path<String>,
) -> axum::response::Response {
    use axum::response::IntoResponse;
    match state.rooms.get_room(&room_id) {
        Some(room) => axum::Json(room.snapshot()).into_response(),
        None => (
            axum::http::StatusCode::NOT_FOUND,
            axum::Json(json!({ "error": "Room not found" })),
        )
            .into_response(),
    }
}

/// `GET /api/room/:roomId/sync` — WebSocket upgrade.
pub async fn room_sync(
    State(state): State<crate::state::AppState>,
    axum::extract::Path(room_id): axum::extract::Path<String>,
    headers: axum::http::HeaderMap,
    remote: Option<axum::extract::Extension<crate::state::RemoteAddr>>,
    ws: axum::extract::ws::WebSocketUpgrade,
) -> axum::response::Response {
    let room = state.rooms.get_or_create_room(&room_id);
    let client_ip = state.forwarded_ip(&headers, remote.map(|r| r.0.0));
    ws.on_upgrade(move |socket| handle_room_socket(room, socket, client_ip))
}

/// `GET /api/room/sync` — default-room upgrade (Node regex fallback).
pub async fn room_sync_default(
    State(state): State<crate::state::AppState>,
    headers: axum::http::HeaderMap,
    remote: Option<axum::extract::Extension<crate::state::RemoteAddr>>,
    ws: axum::extract::ws::WebSocketUpgrade,
) -> axum::response::Response {
    let room = state.rooms.get_or_create_room("default");
    let client_ip = state.forwarded_ip(&headers, remote.map(|r| r.0.0));
    ws.on_upgrade(move |socket| handle_room_socket(room, socket, client_ip))
}

/// Pump for one connected member: forwards broadcaster frames to the
/// socket and dispatches incoming control messages.
async fn handle_room_socket(room: Arc<RoomBroadcaster>, socket: WebSocket, client_ip: String) {
    let (mut ws_tx, mut ws_rx) = socket.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<Message>();

    let member = RoomMember {
        id: room.next_member_id.fetch_add(1, Ordering::Relaxed),
        inner: Arc::new(MemberInner {
            client_ip,
            tx,
            pending_bytes: Arc::new(AtomicU64::new(0)),
            sent_packets: Arc::new(AtomicU64::new(0)),
            dropped_packets: Arc::new(AtomicU64::new(0)),
        }),
    };
    let member_id = member.id;
    room.add_member(member.clone());

    loop {
        tokio::select! {
            out = rx.recv() => {
                match out {
                    Some(message) => {
                        let length = message_len(&message) as u64;
                        if ws_tx.send(message).await.is_err() {
                            break;
                        }
                        member.inner.pending_bytes.fetch_sub(length, Ordering::Relaxed);
                    }
                    None => break,
                }
            }
            incoming = ws_rx.next() => {
                match incoming {
                    Some(Ok(Message::Text(text))) => {
                        if let Ok(value) = serde_json::from_str::<Value>(text.as_str()) {
                            room.handle_client_message(&member, &value);
                        }
                    }
                    Some(Ok(Message::Ping(ping))) => {
                        // Explicit pong (mirrors Node; a duplicate of
                        // axum's automatic pong is harmless).
                        let _ = ws_tx.send(Message::Pong(ping)).await;
                    }
                    Some(Ok(_)) => { /* binary / pong: ignored, like Node */ }
                    Some(Err(_)) | None => break,
                }
            }
        }
    }

    room.remove_member(member_id);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_cache() -> (tempfile::TempDir, Arc<SparseBlockCache>) {
        let tmp = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
        (tmp, cache)
    }

    #[tokio::test]
    async fn room_manager_creates_and_lists_rooms() {
        let (_tmp, cache) = make_cache();
        let manager = RoomManager::new(cache);
        let r1 = manager.get_or_create_room("alpha");
        let r1b = manager.get_or_create_room("alpha");
        assert!(Arc::ptr_eq(&r1, &r1b));
        manager.get_or_create_room("beta");
        let list = manager.list_snapshot();
        assert_eq!(list.len(), 2);
        let ids: Vec<String> = list
            .iter()
            .map(|r| r["roomId"].as_str().unwrap().to_string())
            .collect();
        assert!(ids.contains(&"alpha".to_string()));
        assert!(ids.contains(&"beta".to_string()));
        assert!(manager.get_room("missing").is_none());
    }

    #[tokio::test]
    async fn room_snapshot_shape() {
        let (_tmp, cache) = make_cache();
        let room = RoomBroadcaster::new("room1".into(), cache);
        let snap = room.snapshot();
        assert_eq!(snap["roomId"], json!("room1"));
        assert_eq!(snap["membersCount"], json!(0));
        assert_eq!(snap["isPlaying"], json!(false));
        assert_eq!(snap["currentTrack"], Value::Null);
        assert_eq!(snap["sequenceId"], json!(0));
    }

    #[tokio::test]
    async fn room_list_route_shape() {
        let (_tmp, cache) = make_cache();
        let manager = RoomManager::new(cache);
        manager.get_or_create_room("x");
        let rooms = manager.list_snapshot();
        assert_eq!(rooms.len(), 1);
        assert_eq!(rooms[0]["membersCount"], json!(0));
    }
}
