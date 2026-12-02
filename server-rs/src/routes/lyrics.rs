//! GET /api/yt/lyrics. 1:1 port of `server/src/slices/lyrics/routes.js`.

use axum::extract::State;
use axum::http::{Request, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::json;

use crate::state::SharedAppState;
use crate::util::parse_query;

/// GET /api/yt/lyrics
pub async fn lyrics(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let track = query.get("track").cloned();
    let artist = query.get("artist").cloned();
    let duration = query.get("duration").cloned();

    if track.is_none() && artist.is_none() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({
                "error": true,
                "message": "track or artist query param required",
            })),
        )
            .into_response();
    }

    match state
        .lyrics
        .get_lyrics(track.as_deref(), artist.as_deref(), duration.as_deref())
        .await
    {
        Ok(result) => (StatusCode::OK, Json(result)).into_response(),
        Err(_) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({
                "error": true,
                "syncType": serde_json::Value::Null,
                "lines": serde_json::Value::Null,
            })),
        )
            .into_response(),
    }
}
