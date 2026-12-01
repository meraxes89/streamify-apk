//! Port of `server/src/slices/catalog/routes.js`.

use axum::body::Bytes;
use axum::extract::{Query, State};
use axum::http::{header, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{json, Value};

use crate::state::AppState;

fn json_response(body: &str) -> Response {
    let mut response = body.to_string().into_response();
    if let Ok(v) = HeaderValue::from_str("application/json; charset=utf-8") {
        response.headers_mut().insert(header::CONTENT_TYPE, v);
    }
    response
}

fn gl_from(headers: &axum::http::HeaderMap, query_gl: Option<&String>) -> String {
    query_gl
        .map(String::as_str)
        .or_else(|| {
            headers
                .get("x-region")
                .and_then(|v| v.to_str().ok())
        })
        .unwrap_or("IN")
        .to_string()
}

/// `GET /api/yt/home`
pub async fn home(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let gl = gl_from(&headers, params.get("gl"));
    match state.catalog.get_home(&gl, "").await {
        Ok(entry) => json_response(&entry.body),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            axum::Json(json!({ "error": err, "items": [] })),
        )
            .into_response(),
    }
}

/// `GET /api/yt/search?q=`
pub async fn search(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let query = params.get("q").cloned().unwrap_or_default();
    let gl = gl_from(&headers, params.get("gl"));
    match state.catalog.search_songs(&query, &gl, "").await {
        Ok(entry) => json_response(&entry.body),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            axum::Json(json!({ "error": err, "songs": [] })),
        )
            .into_response(),
    }
}

/// `GET /api/yt/next?videoId=`
pub async fn next(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let video_id = params.get("videoId").cloned();
    let playlist_id = params.get("playlistId").cloned();
    let continuation = params.get("continuation").cloned();
    let gl = gl_from(&headers, params.get("gl"));
    match state
        .catalog
        .get_next(
            video_id.as_deref(),
            playlist_id.as_deref(),
            continuation.as_deref(),
            &gl,
            "",
        )
        .await
    {
        Ok(entry) => json_response(&entry.body),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            axum::Json(json!({ "error": err, "tracks": [], "continuation": null })),
        )
            .into_response(),
    }
}

/// `GET /api/yt/suggest?q=`
pub async fn suggest(
    State(state): State<AppState>,
    remote: Option<axum::extract::Extension<crate::state::RemoteAddr>>,
    headers: axum::http::HeaderMap,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let query = params.get("q").cloned().unwrap_or_default();
    match state.catalog.get_suggestions(&query).await {
        Ok(list) => {
            // P2: Debounced Top-1 Suggestion Pre-Warm (query >= 3 chars).
            if query.trim().len() >= 3 && !list.is_empty() {
                let client_ip = state
                    .forwarded_ip(&headers, remote.map(|r| r.0.0))
                    .chars()
                    .take(64)
                    .collect::<String>();
                let gl = params.get("gl").cloned().unwrap_or_else(|| "IN".to_string());
                state
                    .catalog
                    .prewarm_top_suggestion(&list[0], &client_ip, &gl);
            }
            json_response(&serde_json::to_string(&*list).unwrap_or_else(|_| "[]".into()))
        }
        Err(_) => (StatusCode::INTERNAL_SERVER_ERROR, "[]").into_response(),
    }
}

/// `GET /api/yt/browse?id=`
pub async fn browse(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    let browse_id = params
        .get("id")
        .or_else(|| params.get("browseId"))
        .cloned()
        .unwrap_or_default();
    if browse_id.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            axum::Json(json!({ "error": "browseId required" })),
        )
            .into_response();
    }
    let gl = gl_from(&headers, params.get("gl"));
    match state.catalog.browse(&browse_id, &gl, "").await {
        Ok(entry) => json_response(&entry.body),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            axum::Json(json!({ "error": err, "tracks": [] })),
        )
            .into_response(),
    }
}

/// `GET|POST /api/playlist/scrape`
pub async fn scrape_get(
    State(state): State<AppState>,
    Query(params): Query<std::collections::HashMap<String, String>>,
) -> Response {
    scrape_common(state, params.get("url").map(String::as_str), &Bytes::new()).await
}

pub async fn scrape_post(
    State(state): State<AppState>,
    Query(params): Query<std::collections::HashMap<String, String>>,
    headers: axum::http::HeaderMap,
    body: Bytes,
) -> Response {
    let url_from_body = extract_body_url(&body, headers.get(header::CONTENT_TYPE));
    let url = url_from_body.or_else(|| params.get("url").cloned());
    let url = url.as_deref();
    if url.is_none() {
        return (
            StatusCode::BAD_REQUEST,
            axum::Json(json!({ "error": "url field in body or query required" })),
        )
            .into_response();
    }
    scrape_common(state, url, &body).await
}

async fn scrape_common(state: AppState, url: Option<&str>, _body: &[u8]) -> Response {
    let Some(url) = url else {
        return (
            StatusCode::BAD_REQUEST,
            axum::Json(json!({ "error": "url parameter required" })),
        )
            .into_response();
    };
    match state.catalog.scrape_playlist(url).await {
        Ok(body) => json_response(&body),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            axum::Json(json!({ "error": err, "tracks": [] })),
        )
            .into_response(),
    }
}

fn extract_body_url(body: &[u8], content_type: Option<&HeaderValue>) -> Option<String> {
    let is_json = content_type
        .and_then(|v| v.to_str().ok())
        .map(|v| v.to_ascii_lowercase().contains("application/json"))
        .unwrap_or(false);
    if is_json {
        if let Ok(value) = serde_json::from_slice::<serde_json::Value>(body) {
            if let Some(url) = value.get("url").and_then(Value::as_str) {
                return Some(url.to_string());
            }
        }
    }
    None
}
