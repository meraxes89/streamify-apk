//! Catalog routes: /api/yt/home|search|next|suggest|browse and
//! /api/playlist/scrape (GET+POST). 1:1 port of
//! `server/src/slices/catalog/routes.js`.

use std::net::SocketAddr;

use axum::extract::{ConnectInfo, State};
use axum::http::{header, Request, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::{json, Value};

use crate::state::SharedAppState;
use crate::util::parse_query;

fn gl_from(query: &std::collections::HashMap<String, String>, headers: &axum::http::HeaderMap) -> String {
    query
        .get("gl")
        .cloned()
        .or_else(|| {
            headers
                .get("x-region")
                .and_then(|v| v.to_str().ok())
                .map(String::from)
        })
        .unwrap_or_else(|| "IN".to_string())
}

fn raw_buf_response(value: Value) -> Response {
    // P2: serve the pre-serialized UTF-8 buffer directly.
    (
        StatusCode::OK,
        [
            (header::CONTENT_TYPE, "application/json; charset=utf-8"),
        ],
        serde_json::to_vec(&value).unwrap_or_default(),
    )
        .into_response()
}

/// GET /api/yt/home
pub async fn home(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let gl = gl_from(&query, req.headers());
    let entry = state.catalog.get_home(&gl).await;
    if entry.data.get("__error__").is_some() {
        let message = entry
            .data
            .get("__error__")
            .and_then(|e| e.as_str())
            .unwrap_or("unknown");
        return error_response(message, "items");
    }
    raw_buf_response(entry.data.clone())
}

fn error_response(message: &str, list_key: &str) -> Response {
    let mut body = json!({ "error": message });
    match list_key {
        "items" => {
            body["items"] = json!([]);
        }
        "songs" => {
            body["songs"] = json!([]);
        }
        "tracks" => {
            body["tracks"] = json!([]);
            body["continuation"] = Value::Null;
        }
        _ => {}
    }
    (StatusCode::INTERNAL_SERVER_ERROR, Json(body)).into_response()
}

/// GET /api/yt/search
pub async fn search(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let q = query.get("q").cloned().unwrap_or_default();
    let gl = gl_from(&query, req.headers());
    let entry = state.catalog.search_songs(&q, &gl, None).await;
    if entry.data.get("__error__").is_some() {
        let message = entry
            .data
            .get("__error__")
            .and_then(|e| e.as_str())
            .unwrap_or("unknown");
        return error_response(message, "songs");
    }
    raw_buf_response(entry.data.clone())
}

/// GET /api/yt/next
pub async fn next(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let video_id = query.get("videoId").cloned();
    let playlist_id = query.get("playlistId").cloned();
    let continuation = query.get("continuation").cloned();
    let gl = gl_from(&query, req.headers());

    let entry = state
        .catalog
        .get_next(
            video_id.as_deref(),
            playlist_id.as_deref(),
            continuation.as_deref(),
            &gl,
        )
        .await;
    if entry.data.get("__error__").is_some() {
        let message = entry
            .data
            .get("__error__")
            .and_then(|e| e.as_str())
            .unwrap_or("unknown");
        return error_response(message, "tracks");
    }
    raw_buf_response(entry.data.clone())
}

/// GET /api/yt/suggest
pub async fn suggest(
    State(state): State<SharedAppState>,
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let q = query.get("q").cloned().unwrap_or_default();
    let suggestions = state.catalog.get_suggestions(&q).await;

    // P2: Debounced Top-1 Suggestion Pre-Warm (query >= 3 chars).
    if q.trim().len() >= 3 && !suggestions.is_empty() {
        let client_ip = req
            .headers()
            .get("x-forwarded-for")
            .and_then(|v| v.to_str().ok())
            .map(String::from)
            .unwrap_or_else(|| addr.ip().to_string());
        let gl = query.get("gl").cloned().unwrap_or_else(|| "IN".to_string());
        state
            .catalog
            .prewarm_top_suggestion(&suggestions[0], &client_ip, &gl);
    }

    (
        StatusCode::OK,
        Json(serde_json::Value::Array(
            suggestions
                .into_iter()
                .map(serde_json::Value::String)
                .collect::<Vec<_>>(),
        )),
    )
        .into_response()
}

/// GET /api/yt/browse
pub async fn browse(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let browse_id = query
        .get("id")
        .cloned()
        .or_else(|| query.get("browseId").cloned())
        .unwrap_or_default();
    if browse_id.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "browseId required" })),
        )
            .into_response();
    }
    let gl = gl_from(&query, req.headers());
    match state.catalog.browse(&browse_id, &gl).await {
        Ok(entry) => {
            if entry.data.get("__error__").is_some() {
                let message = entry
                    .data
                    .get("__error__")
                    .and_then(|e| e.as_str())
                    .unwrap_or("unknown");
                return error_response(message, "tracks");
            }
            raw_buf_response(entry.data.clone())
        }
        Err(message) => error_response(&message, "tracks"),
    }
}

/// GET /api/playlist/scrape
pub async fn scrape_get(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    let query = parse_query(req.uri().query());
    let url = query.get("url").cloned().unwrap_or_default();
    if url.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "url parameter required" })),
        )
            .into_response();
    }
    scrape_common(state, url).await
}

/// POST /api/playlist/scrape
pub async fn scrape_post(
    State(state): State<SharedAppState>,
    req: Request<axum::body::Body>,
) -> Response {
    // Query must be parsed (and headers read) before `req.into_body()`.
    let query = parse_query(req.uri().query());
    let content_type_is_json = req
        .headers()
        .get(axum::http::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(|v| v.contains("application/json"))
        .unwrap_or(false);
    let body: Value = if content_type_is_json {
        let bytes = axum::body::to_bytes(req.into_body(), 1 << 20)
            .await
            .unwrap_or_default();
        serde_json::from_slice(&bytes).unwrap_or(Value::Null)
    } else {
        // Consume the empty body so `req` is fully owned afterwards.
        let _ = axum::body::to_bytes(req.into_body(), 0).await;
        Value::Null
    };
    let url = body
        .get("url")
        .and_then(|u| u.as_str())
        .map(String::from)
        .or_else(|| query.get("url").cloned())
        .unwrap_or_default();
    if url.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "url field in body or query required" })),
        )
            .into_response();
    }
    scrape_common(state, url).await
}

async fn scrape_common(state: SharedAppState, url: String) -> Response {
    match state.catalog.scrape_playlist(&url).await {
        Ok(v) => (StatusCode::OK, Json(v)).into_response(),
        Err(message) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": message, "tracks": [] })),
        )
            .into_response(),
    }
}
