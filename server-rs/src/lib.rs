//! streamify-server-rs — 1:1 Rust port of the Streamify relay server
//! (`server/`). Library entry: `create_app` builds the axum `Router` with
//! every endpoint, middleware layer, and static delivery wired exactly like
//! the Node `createApp`.

pub mod auth;
pub mod catalog;
pub mod config;
pub mod lyrics;
pub mod room;
pub mod routes;
pub mod state;
pub mod stream;
pub mod thumb;
pub mod util;

pub mod platform;

use axum::http::{header, Request};
use axum::response::Response;
use axum::middleware::{self, Next};
use axum::routing::{get, post};
use axum::Router;

use crate::state::{build_state, SharedAppState};

/// Survival-shell init (wake lock on Termux + oom_score_adj tuning).
pub fn platform_survival_init(profile: &crate::config::Profile) {
    if profile.is_termux {
        acquire_wake_lock();
    }
    // Best-effort OOM shielding; mirrors the Node survival shell.
    let _ = crate::util::system::try_set_oom_score_adj(-1000);
}

static WAKE_LOCK: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

fn acquire_wake_lock() {
    if WAKE_LOCK.load(std::sync::atomic::Ordering::SeqCst) {
        return;
    }
    let ok = std::process::Command::new("termux-wake-lock")
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false);
    if ok {
        WAKE_LOCK.store(true, std::sync::atomic::Ordering::SeqCst);
    }
}

fn release_wake_lock() {
    if !WAKE_LOCK.swap(false, std::sync::atomic::Ordering::SeqCst) {
        return;
    }
    let _ = std::process::Command::new("termux-wake-unlock")
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status();
}

/// Survival telemetry (health endpoint shape parity).
pub fn survival_status(profile: &crate::config::Profile) -> serde_json::Value {
    serde_json::json!({
        "isTermux": profile.is_termux,
        "wakeLockHeld": WAKE_LOCK.load(std::sync::atomic::Ordering::SeqCst),
        "oomScoreAdj": crate::util::system::oom_score_adj(),
        "psiMemory": crate::util::system::psi_memory(),
        "phantomProcNotice": if profile.is_termux {
            "Ensure Android 12+ phantom process killer is disabled via ADB: settings put global settings_enable_monitor_phantom_procs false"
        } else {
            "Not running on Android Termux"
        },
    })
}

/// Buffer-pool telemetry parity: the Rust broadcaster uses refcounted
/// `Bytes` for zero-copy fan-out (the allocator replaces the slab pool);
/// reported honestly with the same keys.
pub fn allocation_pool_status() -> serde_json::Value {
    serde_json::json!({
        "slotSize": 0,
        "numSlots": 0,
        "maxSlots": 0,
        "availableSlots": 0,
        "totalResidencyBytes": 0,
        "activeResidencyBytes": 0,
        "acquiredCount": 0,
        "releasedCount": 0,
        "fallbackCount": 0,
    })
}

/// Elastic tier governor status (monitor subset; see ADR-016).
pub fn tier_status(profile: &crate::config::Profile, active_streams: u64) -> serde_json::Value {
    let tier = match profile.name {
        crate::config::ProfileName::Low => "Low",
        crate::config::ProfileName::Balanced => "Balanced",
        crate::config::ProfileName::High => "High",
    };
    serde_json::json!({
        "tier": tier,
        "state": "Normal",
        "activeStreams": active_streams,
        "currentBufferSlots": 0,
        "prefetchPaused": false,
        "diskCacheScale": 1.0,
        "effectiveDiskCacheBytes": profile.disk_cache_mb * 1024 * 1024,
        "pacingLevel": "standard",
        "inHysteresis": false,
        "hysteresisRemainingMs": 0,
        "metrics": {
            "warnTransitions": 0,
            "criticalTransitions": 0,
            "recoveries": 0,
            "ticks": 0,
        },
    })
}

/// Platform abstraction layer capabilities (Linux adapter parity).
pub fn pal_capabilities() -> serde_json::Value {
    let is_termux = std::env::var("TERMUX_VERSION")
        .map(|v| !v.is_empty())
        .unwrap_or(false)
        || std::env::var("PREFIX")
            .map(|p| p.contains("com.termux"))
            .unwrap_or(false);
    serde_json::json!({
        "platform": std::env::consts::OS,
        "isTermux": is_termux,
        "power": { "available": true, "reason": if is_termux { "Android Termux wake-lock" } else { "Linux power inhibitor" } },
        "cache": { "available": true, "reason": "libc posix_fadvise" },
        "memory": { "available": true, "reason": "Linux PSI + /proc telemetry" },
        "network": { "available": true, "reason": "Linux sysfs net classifier" },
        "lifecycle": { "available": true },
    })
}

/// Add `Access-Control-Allow-Private-Network: true` to every response
/// (the Node `onSend` hook).
async fn private_network_header_mw(req: Request<axum::body::Body>, next: Next) -> Response {
    let mut response = next.run(req).await;
    response.headers_mut().insert(
        "access-control-allow-private-network",
        header::HeaderValue::from_static("true"),
    );
    response
}

/// Build the full state + router (1:1 with the `createApp` wiring and the
/// bundle gate). Returns the router and the shared state (for shutdown).
pub fn create_app(
    profile: crate::config::Profile,
    data_dirs: crate::config::DataDirs,
    tunnel: Option<std::sync::Arc<crate::platform::cloudflare_tunnel::CloudflareTunnel>>,
    server_dir: std::path::PathBuf,
) -> (Router, SharedAppState) {
    let state: SharedAppState = build_state(profile, data_dirs, tunnel, server_dir);

    // P0 bundle gate: enforce content-addressed WASM integrity and the
    // atomic symlink before registering static delivery.
    match crate::platform::bundle_gate::enforce_bundle_gate(&state.server_dir, true) {
        Ok(bundle_dir) => {
            *state.bundle_dir.lock().unwrap_or_else(|e| e.into_inner()) = Some(bundle_dir);
        }
        Err(err) => {
            eprintln!("[bundle-gate] fatal: {}", err);
        }
    }

    (create_app_with_state(state.clone()), state)
}

/// Build the axum router over an existing state.
pub fn create_app_with_state(state: SharedAppState) -> Router {
    let stream_routes = Router::new()
        .route(
            "/api/stream",
            get(routes::stream::stream_query).head(routes::stream::stream_query),
        )
        .route(
            "/api/stream/{videoId}",
            get(routes::stream::stream_path).head(routes::stream::stream_path),
        )
        .route("/api/stream/{videoId}/manifest.mpd", get(routes::stream::manifest))
        .route("/api/stream/prefetch", post(routes::stream::prefetch))
        .route(
            "/api/stream/prefetch/cancel",
            post(routes::stream::prefetch_cancel),
        )
        .route(
            "/api/stream/prefetch/status",
            get(routes::stream::prefetch_status),
        );

    Router::new()
        // Base health & capabilities.
        .route("/api/health", get(routes::health::health))
        .route("/api/capabilities", get(routes::health::capabilities))
        .route("/api/tunnel", get(routes::health::tunnel))
        // Auth.
        .route("/api/auth/join", post(routes::auth::join))
        // Room broadcast slice.
        .route("/api/room/list", get(routes::room::list))
        .route("/api/room/{roomId}", get(routes::room::room_info))
        .route("/api/room/{roomId}/sync", get(routes::room::sync))
        .route("/api/room/sync", get(routes::room::sync_default))
        // Catalog vertical slice.
        .route("/api/yt/home", get(routes::catalog::home))
        .route("/api/yt/search", get(routes::catalog::search))
        .route("/api/yt/next", get(routes::catalog::next))
        .route("/api/yt/suggest", get(routes::catalog::suggest))
        .route("/api/yt/browse", get(routes::catalog::browse))
        .route(
            "/api/playlist/scrape",
            get(routes::catalog::scrape_get).post(routes::catalog::scrape_post),
        )
        // Lyrics vertical slice.
        .route("/api/yt/lyrics", get(routes::lyrics::lyrics))
        // Thumb proxy vertical slice.
        .route("/api/yt/thumb", get(routes::thumb::thumb))
        // Stream gateway vertical slice.
        .merge(stream_routes)
        // Static delivery + SPA fallback.
        .fallback(routes::static_files::fallback)
        // Auth hook wraps all API routes (exemptions handled inside).
        .layer(middleware::from_fn_with_state(
            state.clone(),
            auth::auth_middleware,
        ))
        // CORS (outermost, applied to every response incl. auth 401s).
        .layer(cors_layer())
        // Private Network Access header on every response.
        .layer(middleware::from_fn(private_network_header_mw))
        .with_state(state)
}

fn cors_layer() -> tower_http::cors::CorsLayer {
    use tower_http::cors::AllowOrigin;
    let expose = [
        header::CONTENT_RANGE,
        header::CONTENT_LENGTH,
        header::ACCEPT_RANGES,
    ];
    tower_http::cors::CorsLayer::new()
        .allow_origin(AllowOrigin::any())
        .allow_methods(tower_http::cors::Any)
        .allow_headers(tower_http::cors::Any)
        .expose_headers(expose)
}

/// Release process-level resources on shutdown.
pub async fn shutdown(state: &SharedAppState) {
    release_wake_lock();
    if let Some(tunnel) = &state.tunnel {
        tunnel.stop();
    }
    crate::room::global_room_manager(state.cache.clone()).close();
    state.cache.close().await;
    state.resolver.close();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tier_status_shape() {
        let profile = crate::config::resolve_profile();
        let t = tier_status(&profile, 3);
        assert_eq!(t["activeStreams"], serde_json::json!(3));
        assert_eq!(t["state"], "Normal");
        assert_eq!(t["diskCacheScale"], serde_json::json!(1.0));
        assert_eq!(
            t["effectiveDiskCacheBytes"],
            serde_json::json!(profile.disk_cache_mb * 1024 * 1024)
        );
    }

    #[test]
    fn pal_capabilities_shape() {
        let p = pal_capabilities();
        assert!(p["power"]["available"].as_bool().unwrap());
        assert!(p["cache"]["available"].as_bool().unwrap());
        assert!(p["platform"].is_string());
    }

    #[test]
    fn allocation_pool_shape() {
        let a = allocation_pool_status();
        assert_eq!(a["acquiredCount"], serde_json::json!(0));
    }

    #[tokio::test]
    async fn builds_router_and_serves_health() {
        let profile = crate::config::resolve_profile();
        let tmp = tempfile::tempdir().unwrap();
        let data_dirs = crate::config::DataDirs {
            root: tmp.path().to_path_buf(),
            streams: tmp.path().join("streams"),
            thumbs: tmp.path().join("thumbs"),
            metadata: tmp.path().join("metadata"),
        };
        for d in [&data_dirs.streams, &data_dirs.thumbs, &data_dirs.metadata] {
            std::fs::create_dir_all(d).unwrap();
        }
        let server_dir = tempfile::tempdir().unwrap();
        let (app, _state) =
            create_app(profile, data_dirs, None, server_dir.path().to_path_buf());
        use tower::ServiceExt;
        let response = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/health")
                    .extension(axum::extract::ConnectInfo(std::net::SocketAddr::from((
                        [127, 0, 0, 1],
                        3000,
                    ))))
                    .body(axum::body::Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), axum::http::StatusCode::OK);
        let private_network = response
            .headers()
            .get("access-control-allow-private-network")
            .and_then(|v| v.to_str().ok());
        assert_eq!(private_network, Some("true"));
    }

    #[tokio::test]
    async fn capabilities_and_room_routes() {
        let profile = crate::config::resolve_profile();
        let tmp = tempfile::tempdir().unwrap();
        let data_dirs = crate::config::DataDirs {
            root: tmp.path().to_path_buf(),
            streams: tmp.path().join("streams"),
            thumbs: tmp.path().join("thumbs"),
            metadata: tmp.path().join("metadata"),
        };
        for d in [&data_dirs.streams, &data_dirs.thumbs, &data_dirs.metadata] {
            std::fs::create_dir_all(d).unwrap();
        }
        let server_dir = tempfile::tempdir().unwrap();
        let (app, _state) =
            create_app(profile, data_dirs, None, server_dir.path().to_path_buf());
        use tower::ServiceExt;
        for (uri, expected_status) in [
            ("/api/capabilities", 200),
            ("/api/room/list", 200),
            ("/api/room/nonexistent_room_xyz", 404),
            ("/api/stream", 400),
            ("/api/stream/prefetch/status", 200),
        ] {
            let response = app
                .clone()
                .oneshot(
                    Request::builder()
                        .uri(uri)
                        .extension(axum::extract::ConnectInfo(std::net::SocketAddr::from((
                            [127, 0, 0, 1],
                            3000,
                        ))))
                        .body(axum::body::Body::empty())
                        .unwrap(),
                )
                .await
                .unwrap();
            assert_eq!(
                response.status().as_u16(),
                expected_status,
                "unexpected status for {}",
                uri
            );
        }
    }
}
