//! Port of `server/src/app.js` — the router, CORS layer, and the
//! health / capabilities / tunnel endpoints.

use axum::body::Body;
use axum::extract::{Request, State};
use axum::http::{header, HeaderValue, Method, StatusCode};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, on, post};
use axum::Router;

use crate::state::AppState;

/// The 26 capability strings (exact Node list from `app.js`).
pub const CAPABILITIES: [&str; 26] = [
    "modular-fastify",
    "8mib-range-stream",
    "mobile-vr-resolver",
    "two-stage-prefetch",
    "ytm-meta",
    "neg-cache",
    "slab-read",
    "sparse-block-cache",
    "wifi-pacing",
    "swr-home",
    "multi-room-sync",
    "ebml-opus-extractor",
    "throttle-watchdog",
    "ewma-ladder",
    "sqlite-store",
    "worker-cipher",
    "attest-pot",
    "survival-shell",
    "allocation-governance",
    "warm-upstream-pool",
    "page-cache-hygiene",
    "sabr-stream",
    "platform-abstraction-layer",
    "elastic-tier-governor",
    "universal-bootstrap",
    "cloudflare-tunnel",
];

/// `GET /api/health` — uptime, memory, runtime-lag percentiles and the
/// admission/coalescer/cache/tier/tunnel telemetry (Node shape).
pub async fn health(State(state): State<AppState>) -> Response {
    let uptime = state.started_at.elapsed().as_secs();
    #[allow(unused_mut)] // mutated only with the `botguard` feature
    let mut json = serde_json::json!({
        "status": "ok",
        "version": crate::SERVER_VERSION,
        "uptime": uptime,
        "profile": state.profile.name.as_str(),
        "memory": crate::telemetry::memory_usage(),
        "eventLoopLagMs": state.lag.health_json(),
        "streams": {
            "active": state.admission.global_active(),
            "maxGlobal": state.admission.global_max(),
        },
        "admission": state.admission.get_metrics(),
        "coalescer": state.coalescer.get_metrics(),
        "cache": {
            "prefetched": state.prefetch.prefetched_count(),
            "resolved": state.resolver.cache_size(),
        },
        "searchTelemetry": state.catalog.latest_search_telemetry(),
        "clientHealth": state.resolver.health_manager().get_telemetry(),
        "watchdogThrottles": state.watchdog.total_throttles_detected(),
        "survival": state.survival.get_status(),
        "allocationPool": state.buffer_pool.get_status(),
        "upstreamPool": crate::telemetry::upstream_pool_status(),
        "pageCache": crate::telemetry::page_cache_status(),
        "sabr": state.sabr.get_status(),
        "tier": state.tier.get_status(),
        "pal": pal_capabilities(),
        "tunnel": match &state.tunnel {
            Some(tunnel) => tunnel.get_status(),
            None => serde_json::json!({ "enabled": tunnel_enabled_flag() }),
        },
    });
    #[cfg(feature = "botguard")]
    {
        json["attest"] = match &state.attest {
            Some(attest) => attest.status(),
            None => serde_json::json!({ "enabled": false }),
        };
    }
    axum::Json(json).into_response()
}

fn tunnel_enabled_flag() -> bool {
    crate::config::ServerConfig::tunnel_enabled()
}

fn pal_capabilities() -> serde_json::Value {
    serde_json::json!({
        "platform": std::env::consts::OS,
        "isTermux": crate::config::is_termux(),
        "power": { "available": true, "reason": if crate::config::is_termux() { "Android Termux wake-lock" } else { "Linux power inhibitor" } },
        "cache": { "available": cfg!(unix), "reason": if cfg!(unix) { "libc posix_fadvise (native)" } else { "posix_fadvise unavailable; safe no-op" } },
        "memory": { "available": true, "reason": "/proc telemetry (PSI + meminfo)" },
        "network": { "available": true, "reason": "sysfs net classifier" },
        "lifecycle": { "available": true },
    })
}

/// `GET /api/capabilities`
pub async fn capabilities() -> Response {
    axum::Json(serde_json::json!({
        "name": crate::SERVER_NAME,
        "status": "ok",
        "version": crate::SERVER_VERSION,
        "capabilities": CAPABILITIES,
    }))
    .into_response()
}

/// `GET /api/tunnel`
pub async fn tunnel_status(State(state): State<AppState>) -> Response {
    match &state.tunnel {
        Some(tunnel) => axum::Json(tunnel.get_status()).into_response(),
        None => axum::Json(serde_json::json!({
            "enabled": tunnel_enabled_flag(),
            "status": "disabled",
            "url": null,
            "mode": if crate::config::ServerConfig::cloudflare_tunnel_token().is_some() { "named" } else { "quick" },
        }))
        .into_response(),
    }
}

// ---------------------------------------------------------------------------
// Middleware
// ---------------------------------------------------------------------------

/// CORS + Private Network Access (port of the `@fastify/cors`
/// configuration plus the `onSend` hook in `app.js`).
pub async fn cors_middleware(request: Request, next: Next) -> Response {
    let is_preflight = request
        .headers()
        .get(header::ORIGIN)
        .is_some()
        && request
            .headers()
            .get("access-control-request-method")
            .is_some()
        && *request.method() == Method::OPTIONS;

    if is_preflight {
        let mut response = Response::builder()
            .status(StatusCode::NO_CONTENT)
            .body(Body::empty())
            .unwrap();
        let headers = response.headers_mut();
        let _ = headers.insert(
            header::ACCESS_CONTROL_ALLOW_ORIGIN,
            HeaderValue::from_static("*"),
        );
        let _ = headers.insert(
            header::ACCESS_CONTROL_ALLOW_METHODS,
            HeaderValue::from_static("GET,POST,PUT,DELETE,OPTIONS,HEAD"),
        );
        let _ = headers.insert(header::ACCESS_CONTROL_ALLOW_HEADERS, HeaderValue::from_static("*"));
        let _ = headers.insert(
            header::ACCESS_CONTROL_EXPOSE_HEADERS,
            HeaderValue::from_static("Content-Range, Content-Length, Accept-Ranges"),
        );
        let _ = headers.insert(
            "access-control-allow-private-network",
            HeaderValue::from_static("true"),
        );
        return response;
    }

    let mut response = next.run(request).await;
    let headers = response.headers_mut();
    if !headers.contains_key(header::ACCESS_CONTROL_ALLOW_ORIGIN) {
        let _ = headers.insert(
            header::ACCESS_CONTROL_ALLOW_ORIGIN,
            HeaderValue::from_static("*"),
        );
    }
    if !headers.contains_key(header::ACCESS_CONTROL_EXPOSE_HEADERS) {
        let _ = headers.insert(
            header::ACCESS_CONTROL_EXPOSE_HEADERS,
            HeaderValue::from_static("Content-Range, Content-Length, Accept-Ranges"),
        );
    }
    let _ = headers.insert(
        "access-control-allow-private-network",
        HeaderValue::from_static("true"),
    );
    response
}

/// The Room-PIN auth hook (port of the `authPlugin` onRequest hook).
/// No-op when no PIN is configured.
pub async fn auth_middleware(
    State(state): State<AppState>,
    request: Request,
    next: Next,
) -> Response {
    let Some(pin) = state.config.room_pin.clone() else {
        return next.run(request).await;
    };
    let path = request.uri().path().to_string();
    let is_ws_upgrade =
        crate::staticfiles::is_ws_room_upgrade(&path, request.headers());
    let method = request.method().clone();
    match crate::auth::check_auth(&pin, &method, &path, request.headers(), is_ws_upgrade) {
        Ok(()) => next.run(request).await,
        Err(response) => response,
    }
}

// ---------------------------------------------------------------------------
// Router assembly
// ---------------------------------------------------------------------------

/// Build the application router (the `createApp` equivalent).
pub fn build_router(state: AppState) -> Router {
    let pin_configured = state.config.room_pin.is_some();
    let get_head = || {
        on(
            axum::routing::MethodFilter::GET.or(axum::routing::MethodFilter::HEAD),
            crate::stream::routes::stream_handler,
        )
    };

    let mut router = Router::new()
        .route("/api/health", get(health))
        .route("/api/capabilities", get(capabilities))
        .route("/api/tunnel", get(tunnel_status))
        // Catalog
        .route("/api/yt/home", get(crate::catalog::routes::home))
        .route("/api/yt/search", get(crate::catalog::routes::search))
        .route("/api/yt/next", get(crate::catalog::routes::next))
        .route("/api/yt/suggest", get(crate::catalog::routes::suggest))
        .route("/api/yt/browse", get(crate::catalog::routes::browse))
        .route(
            "/api/playlist/scrape",
            get(crate::catalog::routes::scrape_get).post(crate::catalog::routes::scrape_post),
        )
        // Lyrics
        .route("/api/yt/lyrics", get(crate::lyrics::lyrics_route))
        // Thumb proxy
        .route("/api/yt/thumb", get(crate::thumb::thumb_route))
        // Stream gateway
        .route("/api/stream", get_head())
        .route("/api/stream/{videoId}", get_head())
        .route(
            "/api/stream/{videoId}/manifest.mpd",
            get(crate::stream::routes::manifest_mpd),
        )
        // Two-stage prefetch
        .route("/api/stream/prefetch", post(crate::stream::routes::prefetch_post))
        .route(
            "/api/stream/prefetch/cancel",
            post(crate::stream::routes::prefetch_cancel),
        )
        .route(
            "/api/stream/prefetch/status",
            get(crate::stream::routes::prefetch_status),
        )
        // Jam rooms
        .route("/api/room/list", get(crate::rooms::room_list))
        .route("/api/room/{roomId}", get(crate::rooms::room_get))
        .route("/api/room/{roomId}/sync", get(crate::rooms::room_sync))
        .route("/api/room/sync", get(crate::rooms::room_sync_default));

    if pin_configured {
        router = router.route("/api/auth/join", post(crate::auth::join));
    }

    router
        .fallback(crate::staticfiles::static_fallback)
        .layer(axum::middleware::from_fn_with_state(
            state.clone(),
            auth_middleware,
        ))
        .layer(axum::middleware::from_fn(cors_middleware))
        .with_state(state)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn capability_list_is_exactly_26() {
        assert_eq!(CAPABILITIES.len(), 26, "the contract pins 26 strings");
        // Spot-check a few exact strings.
        assert_eq!(CAPABILITIES[0], "modular-fastify");
        assert_eq!(CAPABILITIES[7], "sparse-block-cache");
        assert_eq!(CAPABILITIES[21], "sabr-stream");
        assert_eq!(CAPABILITIES[25], "cloudflare-tunnel");
    }
}
