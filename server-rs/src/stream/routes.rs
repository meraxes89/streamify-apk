//! Port of `server/src/slices/stream/routes.js`.

use std::collections::HashMap;

use axum::body::Bytes;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, Method, StatusCode};
use axum::response::{IntoResponse, Response};

use super::gateway;
use crate::state::AppState;

pub const CHROME_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36";

/// `GET|HEAD /api/stream` and `GET|HEAD /api/stream/:videoId`.
pub async fn stream_handler(
    State(state): State<AppState>,
    method: Method,
    uri: axum::http::Uri,
    headers: HeaderMap,
    remote: Option<axum::extract::Extension<crate::state::RemoteAddr>>,
    path_video_id: Option<Path<String>>,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    let path_video_id = path_video_id.map(|Path(v)| v);
    gateway::handle_request(
        &state,
        &method,
        &uri,
        &headers,
        path_video_id.as_deref(),
        &query,
        remote.map(|r| r.0.0),
    )
    .await
}

/// `GET /api/stream/:videoId/manifest.mpd` — DASH MPD (Media3/Shaka).
pub async fn manifest_mpd(
    State(state): State<AppState>,
    Path(video_id): Path<String>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    let _ = query;
    let desc = match state.resolver.resolve(&video_id).await {
        Ok(desc) => desc,
        Err(err) => {
            return (
                StatusCode::BAD_GATEWAY,
                axum::Json(serde_json::json!({ "error": format!("Resolve error: {err}") })),
            )
                .into_response();
        }
    };

    let base_url = request_base_url(&headers);
    let duration_sec = (if desc.duration_ms > 0 {
        desc.duration_ms
    } else {
        180_000
    }) as f64
        / 1000.0;
    let formats = super::sabr::AudioFormat::from_descriptor(&desc);
    let manifest = state
        .sabr
        .generate_dash_mpd(&desc.video_id, duration_sec, &formats, &base_url);
    state.sabr.record_stream_started();

    let mut response = manifest.into_response();
    response.headers_mut().insert(
        header::CONTENT_TYPE,
        header::HeaderValue::from_static("application/dash+xml"),
    );
    response
}

/// `POST /api/stream/prefetch` — two-stage preemptible prefetch.
pub async fn prefetch_post(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
    body: Bytes,
) -> Response {
    let body_json = parse_json_body(&body, headers.get(header::CONTENT_TYPE));
    let video_id = body_json
        .as_ref()
        .and_then(|v| v.get("videoId").and_then(|s| s.as_str()))
        .map(str::to_string)
        .or_else(|| query.get("videoId").cloned());
    let stage = body_json
        .as_ref()
        .and_then(|v| v.get("stage").and_then(|s| s.as_str()))
        .or_else(|| query.get("stage").map(String::as_str))
        .and_then(|s| s.parse::<i64>().ok())
        .unwrap_or(1);

    let Some(video_id) = video_id else {
        return (
            StatusCode::BAD_REQUEST,
            axum::Json(serde_json::json!({ "error": "videoId required" })),
        )
            .into_response();
    };

    let result = if stage == 2 {
        state.prefetch.prefetch_bytes(&video_id).await
    } else {
        // Default Stage 1: descriptor resolve only.
        state.prefetch.prefetch_descriptor(&video_id).await
    };
    axum::Json(result).into_response()
}

/// `POST /api/stream/prefetch/cancel`
pub async fn prefetch_cancel(
    State(state): State<AppState>,
    Query(query): Query<HashMap<String, String>>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let body_json = parse_json_body(&body, headers.get(header::CONTENT_TYPE));
    let video_id = body_json
        .as_ref()
        .and_then(|v| v.get("videoId").and_then(|s| s.as_str()))
        .map(str::to_string)
        .or_else(|| query.get("videoId").cloned());
    state.prefetch.cancel(video_id.as_deref().unwrap_or(""));
    axum::Json(serde_json::json!({
        "status": "cancelled",
        "videoId": video_id.unwrap_or_else(|| "all".to_string()),
    }))
    .into_response()
}

/// `GET /api/stream/prefetch/status`
pub async fn prefetch_status(State(state): State<AppState>) -> Response {
    axum::Json(state.prefetch.get_metrics()).into_response()
}

fn parse_json_body(
    body: &[u8],
    content_type: Option<&header::HeaderValue>,
) -> Option<serde_json::Value> {
    let is_json = content_type
        .and_then(|v| v.to_str().ok())
        .map(|v| v.to_ascii_lowercase().contains("application/json"))
        .unwrap_or(false);
    if is_json {
        return serde_json::from_slice(body).ok();
    }
    None
}

/// `${req.protocol}://${req.hostname}` — scheme from x-forwarded-proto,
/// host from the Host header.
fn request_base_url(headers: &HeaderMap) -> String {
    let scheme = headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("http")
        .to_string();
    let host = headers
        .get(header::HOST)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("localhost:3000")
        .to_string();
    format!("{scheme}://{host}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base_url_from_headers() {
        let mut headers = HeaderMap::new();
        headers.insert(header::HOST, header::HeaderValue::from_static("example.com:8080"));
        assert_eq!(request_base_url(&headers), "http://example.com:8080");
        headers.insert(
            "x-forwarded-proto",
            header::HeaderValue::from_static("https"),
        );
        assert_eq!(request_base_url(&headers), "https://example.com:8080");
    }

    #[test]
    fn json_body_parsing() {
        let ct = header::HeaderValue::from_static("application/json");
        assert!(parse_json_body(br#"{"stage": 2}"#, Some(&ct)).is_some());
        let plain = header::HeaderValue::from_static("text/plain");
        assert!(parse_json_body(b"stage=2", Some(&plain)).is_none());
    }
}
