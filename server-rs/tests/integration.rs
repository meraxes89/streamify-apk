//! Black-box integration tests against the full axum router (offline
//! subset of `server/test/contract/api-contract.test.js`): health,
//! capabilities, rooms, stream parameter validation, prefetch status, and
//! the SPA/static fallback. The network-bound contract cases run in CI
//! against the live server (see .github/workflows/ci-server-rs.yml).

use axum::body::Body;
use axum::http::{Request, StatusCode};
use tower::ServiceExt;

use streamify_server_rs::config::{DataDirs, Profile};
use streamify_server_rs::create_app;
use streamify_server_rs::config::ProfileName;

fn test_app() -> axum::Router {
    let tmp = tempfile::tempdir().expect("tempdir");
    // Leak the tempdir so paths stay valid for the router lifetime.
    let root: std::path::PathBuf = tmp.path().to_path_buf();
    std::mem::forget(tmp);
    let data_dirs = DataDirs {
        streams: root.join("streams"),
        thumbs: root.join("thumbs"),
        metadata: root.join("metadata"),
        root,
    };
    for d in [&data_dirs.streams, &data_dirs.thumbs, &data_dirs.metadata] {
        std::fs::create_dir_all(d).unwrap();
    }
    let profile = Profile {
        name: ProfileName::Balanced,
        max_streams: 24,
        disk_cache_mb: 128,
        is_termux: false,
        total_mem_mb: 8192,
        cpu_count: 4,
    };
    let server_dir = tempfile::tempdir().expect("server dir");
    let server_dir_path = server_dir.path().to_path_buf();
    std::mem::forget(server_dir);
    let (app, _state) = create_app(profile, data_dirs, None, server_dir_path);
    app
}

async fn get_json(app: &axum::Router, uri: &str) -> (StatusCode, serde_json::Value) {
    let response = app
        .clone()
        .oneshot(Request::builder().uri(uri).body(Body::empty()).unwrap())
        .await
        .unwrap();
    let status = response.status();
    let bytes = axum::body::to_bytes(response.into_body(), 1 << 20).await.unwrap();
    let json: serde_json::Value = serde_json::from_slice(&bytes).unwrap_or_default();
    (status, json)
}

#[tokio::test]
async fn health_contract() {
    let app = test_app();
    let response = app
        .clone()
        .oneshot(Request::builder().uri("/api/health").body(Body::empty()).unwrap())
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert!(response
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .map(|v| v.contains("application/json"))
        .unwrap_or(false));
    let bytes = axum::body::to_bytes(response.into_body(), 1 << 20).await.unwrap();
    let data: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
    assert_eq!(data["status"], "ok");
    assert!(data["version"].is_string());
    assert!(data["uptime"].is_number());
    assert!(data["memory"]["rss"].is_number());
    // Full telemetry shape parity.
    for key in [
        "profile",
        "eventLoopLagMs",
        "streams",
        "admission",
        "coalescer",
        "cache",
        "watchdogThrottles",
        "survival",
        "allocationPool",
        "upstreamPool",
        "pageCache",
        "sabr",
        "tier",
        "pal",
        "tunnel",
    ] {
        assert!(data.get(key).is_some(), "health missing key {}", key);
    }
}

#[tokio::test]
async fn capabilities_contract() {
    let app = test_app();
    let (status, data) = get_json(&app, "/api/capabilities").await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(data["status"], "ok");
    assert_eq!(data["name"], "streamify-relay");
    let caps = data["capabilities"].as_array().unwrap();
    assert_eq!(caps.len(), 26);
    assert!(caps.contains(&serde_json::json!("sparse-block-cache")));
    assert!(caps.contains(&serde_json::json!("wifi-pacing")));
    assert!(caps.contains(&serde_json::json!("cloudflare-tunnel")));
}

#[tokio::test]
async fn tunnel_disabled_contract() {
    let app = test_app();
    let (status, data) = get_json(&app, "/api/tunnel").await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(data["enabled"], false);
    assert_eq!(data["status"], "disabled");
    assert_eq!(data["url"], serde_json::Value::Null);
    assert_eq!(data["mode"], "quick");
}

#[tokio::test]
async fn room_list_and_404_contract() {
    let app = test_app();
    let (status, data) = get_json(&app, "/api/room/list").await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(data["status"], "ok");
    assert!(data["rooms"].is_array());

    let (status, _) = get_json(&app, "/api/room/nonexistent_test_room").await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn stream_requires_video_id() {
    let app = test_app();
    let response = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/stream")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    let bytes = axum::body::to_bytes(response.into_body(), 4096).await.unwrap();
    assert_eq!(&bytes[..], b"videoId required");
}

#[tokio::test]
async fn prefetch_status_contract() {
    let app = test_app();
    let (status, data) = get_json(&app, "/api/stream/prefetch/status").await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(data["activePrefetches"], 0);
    assert!(data["totalPrefetched"].is_number());
    assert_eq!(data["maxConcurrent"], 2);
}

#[tokio::test]
async fn api_404_shape() {
    let app = test_app();
    let (status, data) = get_json(&app, "/api/does-not-exist").await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    assert_eq!(data["error"], "Not Found");
}

#[tokio::test]
async fn spa_fallback_serves_placeholder_index() {
    let app = test_app();
    // No bundle present -> the degraded placeholder is symlinked as
    // public/ and its index.html is served for unknown non-API routes.
    let response = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/some/spa/route")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert!(response
        .headers()
        .get("cache-control")
        .and_then(|v| v.to_str().ok())
        .map(|v| v.contains("no-store"))
        .unwrap_or(false));
    let bytes = axum::body::to_bytes(response.into_body(), 1 << 20).await.unwrap();
    let text = String::from_utf8_lossy(&bytes).to_string();
    assert!(text.contains("Streamify — Initializing"));
}

#[tokio::test]
async fn cors_headers_present() {
    let app = test_app();
    let response = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/health")
                .header("origin", "https://example.com")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(
        response
            .headers()
            .get("access-control-allow-origin")
            .and_then(|v| v.to_str().ok()),
        Some("*")
    );
    assert_eq!(
        response
            .headers()
            .get("access-control-allow-private-network")
            .and_then(|v| v.to_str().ok()),
        Some("true")
    );
}

#[tokio::test]
async fn auth_join_404_without_pin() {
    // No ROOM_PIN / STREAMIFY_PIN in the environment (test env): the Node
    // server would not register the route.
    let app = test_app();
    let response = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/api/auth/join")
                .header("content-type", "application/json")
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn suggest_and_search_error_shapes_offline() {
    let app = test_app();
    // Offline: suggest returns [] (200), search 500 with error+songs keys.
    let (status, data) = get_json(&app, "/api/yt/suggest?q=cold").await;
    assert_eq!(status, StatusCode::OK);
    assert!(data.is_array());

    let response = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/api/yt/search?q=coldplay")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    // Either 500 (upstream error) or, if the fixture cache has data, 200.
    assert!(
        response.status() == StatusCode::INTERNAL_SERVER_ERROR
            || response.status() == StatusCode::OK
    );
    if response.status() == StatusCode::INTERNAL_SERVER_ERROR {
        let bytes = axum::body::to_bytes(response.into_body(), 1 << 20).await.unwrap();
        let data: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
        assert!(data["error"].is_string());
        assert!(data["songs"].is_array());
    }
}
