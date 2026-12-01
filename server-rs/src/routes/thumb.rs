//! GET /api/yt/thumb. 1:1 port of the thumb proxy route.

use axum::extract::State;
use axum::http::{header, Request, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;
use bytes::Bytes;

use crate::state::SharedAppState;
use crate::util::parse_query;

/// GET /api/yt/thumb
pub async fn thumb(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let raw_url = query.get("url").cloned().unwrap_or_default();
    if raw_url.is_empty() {
        return text_response(StatusCode::BAD_REQUEST, "url parameter required");
    }

    match state.thumb.fetch_thumbnail(&raw_url).await {
        Ok(result) => {
            Response::builder()
                .status(StatusCode::OK)
                .header(header::CONTENT_TYPE, result.content_type)
                .header(
                    header::CACHE_CONTROL,
                    "public, max-age=86400, no-transform",
                )
                .header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*")
                .body(axum::body::Body::from(Bytes::from(result.buffer)))
                .expect("static response")
        }
        Err(err) => text_response(
            StatusCode::from_u16(err.status_code()).unwrap_or(StatusCode::BAD_GATEWAY),
            &err.message(),
        ),
    }
}

fn text_response(status: StatusCode, body: &str) -> Response {
    Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, "text/plain; charset=utf-8")
        .body(axum::body::Body::from(body.to_string()))
        .expect("static response")
}
