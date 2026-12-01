//! GET /api/health, GET /api/capabilities, GET /api/tunnel — 1:1 ports of
//! the base health & capability endpoints in `server/src/app.js`.

use axum::extract::State;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde_json::json;

use crate::state::SharedAppState;

pub const SERVER_VERSION: &str = "3.0.0";

/// GET /api/health
pub async fn health(State(state): State<SharedAppState>) -> Response {
    let lag = state.lag_monitor.stats();
    let m = state.profile.clone();
    let lag_min = if lag.min < 1e9 { crate::util::round2(lag.min) } else { 0.0 };

    state.tier
        .set_active_streams(state.admission.global_active() as usize);

    let body = json!({
        "status": "ok",
        "version": SERVER_VERSION,
        "uptime": state.started.elapsed().as_secs(),
        "profile": m.name.as_str(),
        "memory": {
            "rss": crate::util::system::rss_bytes(),
            // Rust has no V8 heap; heapTotal/heapUsed are reported as 0
            // (shape parity, honestly zeroed).
            "heapTotal": 0,
            "heapUsed": 0,
            "external": 0,
            "arrayBuffers": 0,
        },
        "eventLoopLagMs": {
            // Rust analogue: tokio task-dispatch lag (10 ms ticker).
            "min": lag_min,
            "max": crate::util::round2(lag.max),
            "mean": crate::util::round2(lag.mean),
            "p50": crate::util::round2(lag.p50),
            "p90": crate::util::round2(lag.p90),
            "p99": crate::util::round2(lag.p99),
        },
        "streams": {
            "active": state.admission.global_active(),
            "maxGlobal": state.admission.global_max(),
        },
        "admission": state.admission.get_metrics(),
        "coalescer": state.coalescer.get_metrics(),
        "cache": {
            "prefetched": state.prefetch.prefetched_count(),
            "resolved": state.resolver.cache_len(),
        },
        "searchTelemetry": state.catalog.latest_search_telemetry(),
        "clientHealth": state.resolver.health_manager().get_telemetry(),
        "watchdogThrottles": state.watchdog.total_throttles_detected(),
        "survival": crate::survival_status(&state.profile),
        "allocationPool": crate::allocation_pool_status(),
        "upstreamPool": crate::platform::upstream_pool_status(),
        "pageCache": crate::platform::page_cache::page_cache_status(),
        "sabr": state.sabr.get_status(),
        "tier": state.tier.get_status(),
        "pal": crate::pal_capabilities(),
        "tunnel": state
            .tunnel
            .as_ref()
            .map(|t| t.get_status().to_value())
            .unwrap_or_else(|| {
                let is_tunnel_enabled = std::env::var("STREAMIFY_TUNNEL").ok().as_deref() == Some("1")
                    || std::env::var("CLOUDFLARE_TUNNEL").ok().as_deref() == Some("1")
                    || std::env::var("CLOUDFLARE_TUNNEL_TOKEN").map(|v| !v.is_empty()).unwrap_or(false)
                    || std::env::var("STREAMIFY_TRUST_PROXY").ok().as_deref() == Some("1");
                json!({
                    "enabled": is_tunnel_enabled,
                })
            }),
    });

    (StatusCode::OK, Json(body)).into_response()
}

/// GET /api/tunnel
pub async fn tunnel(State(state): State<SharedAppState>) -> Response {
    if let Some(tunnel) = &state.tunnel {
        return (StatusCode::OK, Json(tunnel.get_status().to_value())).into_response();
    }
    let is_enabled = std::env::var("STREAMIFY_TUNNEL").ok().as_deref() == Some("1")
        || std::env::var("CLOUDFLARE_TUNNEL").ok().as_deref() == Some("1")
        || std::env::var("CLOUDFLARE_TUNNEL_TOKEN").map(|v| !v.is_empty()).unwrap_or(false)
        || std::env::var("STREAMIFY_TRUST_PROXY").ok().as_deref() == Some("1");
    let has_token = std::env::var("CLOUDFLARE_TUNNEL_TOKEN")
        .map(|v| !v.is_empty())
        .unwrap_or(false);
    let mode = if has_token { "named" } else { "quick" };
    state.tier
        .set_active_streams(state.admission.global_active() as usize);

    let body = json!({
        "enabled": is_enabled,
        "status": "disabled",
        "url": null,
        "mode": mode,
    });
    (StatusCode::OK, Json(body)).into_response()
}

/// The 26 capability strings (exact Node list).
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

/// GET /api/capabilities
pub async fn capabilities() -> Response {
    state.tier
        .set_active_streams(state.admission.global_active() as usize);

    let body = json!({
        "name": "streamify-relay",
        "status": "ok",
        "version": SERVER_VERSION,
        "capabilities": CAPABILITIES,
    });
    (StatusCode::OK, Json(body)).into_response()
}
