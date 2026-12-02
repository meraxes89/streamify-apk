//! Room routes: GET /api/room/list, GET /api/room/:roomId, and the
//! WebSocket sync endpoint /api/room/:roomId/sync. 1:1 port of
//! `server/src/slices/room/routes.js` (the RFC 6455 upgrade is handled by
//! axum's WebSocket layer, which is implemented on tokio-tungstenite).

use axum::extract::ws::WebSocketUpgrade;
use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::json;

use crate::state::SharedAppState;

/// GET /api/room/list
pub async fn list(State(state): State<SharedAppState>) -> Response {
    let rooms = state_room_list(&state);
    (
        StatusCode::OK,
        Json(json!({ "status": "ok", "rooms": rooms })),
    )
        .into_response()
}

fn state_room_list(state: &SharedAppState) -> Vec<serde_json::Value> {
    room_manager(state).room_list()
}

fn room_manager(state: &SharedAppState) -> std::sync::Arc<crate::room::RoomManager> {
    // The room manager is process-global (rooms outlive requests; members
    // hold sockets). The Node server also shares one manager across the
    // app instance.
    crate::room::global_room_manager(state.cache.clone())
}

/// GET /api/room/:roomId
pub async fn room_info(
    State(state): State<SharedAppState>,
    Path(room_id): Path<String>,
) -> Response {
    match room_manager(&state).get_room(&room_id) {
        Some(room) => (StatusCode::OK, Json(room.room_status())).into_response(),
        None => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "Room not found" })),
        )
            .into_response(),
    }
}

/// GET /api/room/:roomId/sync (WebSocket upgrade)
pub async fn sync(
    State(state): State<SharedAppState>,
    Path(room_id): Path<String>,
    ws: WebSocketUpgrade,
) -> Response {
    let manager = room_manager(&state);
    let room = manager.get_or_create_room(&room_id);
    ws.on_upgrade(move |socket| async move {
        room.add_member(socket).await;
    })
}

/// GET /api/room/sync (default room; Node regex fallback)
pub async fn sync_default(
    State(state): State<SharedAppState>,
    ws: WebSocketUpgrade,
) -> Response {
    let manager = room_manager(&state);
    let room = manager.get_or_create_room("default");
    ws.on_upgrade(move |socket| async move {
        room.add_member(socket).await;
    })
}
