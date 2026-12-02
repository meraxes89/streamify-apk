//! Stream routes: GET/HEAD /api/stream[/:videoId],
//! GET /api/stream/:videoId/manifest.mpd, and the two-stage prefetch API.
//! 1:1 port of `server/src/slices/stream/routes.js`.

use std::net::SocketAddr;

use axum::body::Body;
use axum::extract::{ConnectInfo, Path, State};
use axum::http::{Request, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{json, Value};

use crate::state::SharedAppState;
use crate::stream::gateway::{gateway_request_from_parts, GatewayRequest};
use crate::util::parse_query;

fn peer_ip(state: &SharedAppState, addr: &SocketAddr, req: &Request<Body>) -> String {
    if state.trust_proxy() {
        if let Some(cf) = req
            .headers()
            .get("cf-connecting-ip")
            .and_then(|v| v.to_str().ok())
        {
            return cf.to_string();
        }
    }
    addr.ip().to_string()
}

/// GET/HEAD /api/stream (videoId from query: id / videoId).
pub async fn stream_query(
    State(state): State<SharedAppState>,
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    req: Request<Body>,
) -> Response {
    let client_ip = peer_ip(&state, &addr, &req);
    let query = parse_query(req.uri().query());
    let video_id = query
        .get("id")
        .cloned()
        .or_else(|| query.get("videoId").cloned());
    let gateway_req = gateway_request_from_parts(&req, video_id, client_ip, state.trust_proxy());
    state.gateway.handle_request(gateway_req).await
}

/// GET/HEAD /api/stream/:videoId
pub async fn stream_path(
    State(state): State<SharedAppState>,
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    Path(video_id): Path<String>,
    req: Request<Body>,
) -> Response {
    let client_ip = peer_ip(&state, &addr, &req);
    let gateway_req =
        gateway_request_from_parts(&req, Some(video_id), client_ip, state.trust_proxy());
    state.gateway.handle_request(gateway_req).await
}

/// GET /api/stream/:videoId/manifest.mpd — dynamic DASH MPD.
pub async fn manifest(
    State(state): State<SharedAppState>,
    ConnectInfo(_addr): ConnectInfo<SocketAddr>,
    Path(video_id): Path<String>,
    req: Request<Body>,
) -> Response {
    // Base URL from the request (protocol://hostname) like the Node route.
    let base_url = request_base_url(&req);
    state.gateway.handle_manifest(&video_id, &base_url).await
}

fn request_base_url(req: &Request<Body>) -> String {
    let host = req
        .headers()
        .get(axum::http::header::HOST)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("localhost");
    // Node uses req.protocol which respects trustProxy (x-forwarded-proto).
    let proto = req
        .headers()
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("http");
    format!("{}://{}", proto, host)
}

/// POST /api/stream/prefetch
pub async fn prefetch(State(state): State<SharedAppState>, req: Request<Body>) -> Response {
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
    let video_id = body
        .get("videoId")
        .and_then(|v| v.as_str())
        .map(String::from)
        .or_else(|| query.get("videoId").cloned())
        .unwrap_or_default();
    let stage = body
        .get("stage")
        .and_then(|v| {
            v.as_str()
                .and_then(|s| s.parse::<u32>().ok())
                .or_else(|| v.as_u64().map(|n| n as u32))
        })
        .or_else(|| query.get("stage").and_then(|s| s.parse::<u32>().ok()))
        .unwrap_or(1);

    if video_id.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            axum::Json(json!({ "error": "videoId required" })),
        )
            .into_response();
    }

    if stage == 2 {
        let result = state.prefetch.prefetch_bytes(&video_id).await;
        return (StatusCode::OK, axum::Json(result)).into_response();
    }

    // Default Stage 1: descriptor resolve only.
    let result = state.prefetch.prefetch_descriptor(&video_id).await;
    (StatusCode::OK, axum::Json(result)).into_response()
}

/// POST /api/stream/prefetch/cancel
pub async fn prefetch_cancel(State(state): State<SharedAppState>, req: Request<Body>) -> Response {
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
    let video_id = body
        .get("videoId")
        .and_then(|v| v.as_str())
        .map(String::from)
        .or_else(|| query.get("videoId").cloned())
        .unwrap_or_default();

    state.prefetch.cancel(&video_id);
    (
        StatusCode::OK,
        axum::Json(json!({
            "status": "cancelled",
            "videoId": if video_id.is_empty() { "all".to_string() } else { video_id },
        })),
    )
        .into_response()
}

/// GET /api/stream/prefetch/status
pub async fn prefetch_status(State(state): State<SharedAppState>) -> Response {
    (
        StatusCode::OK,
        axum::Json(state.prefetch.get_metrics()),
    )
        .into_response()
}

/// GET /debug/resolve/:videoId — structured `ResolveTrace` for the last
/// resolution attempt of `videoId`.
pub async fn debug_resolve(
    State(state): State<SharedAppState>,
    Path(video_id): Path<String>,
) -> Response {
    match state.resolver.last_trace(&video_id) {
        Some(trace) => (StatusCode::OK, axum::Json(trace)).into_response(),
        None => (
            StatusCode::NOT_FOUND,
            axum::Json(json!({ "error": "no trace recorded", "videoId": video_id })),
        )
            .into_response(),
    }
}

/// Re-export the GatewayRequest type for tests.
pub type GatewayRequestAlias = GatewayRequest;
