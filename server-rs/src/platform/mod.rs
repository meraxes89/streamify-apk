//! Platform layer: page-cache fadvise advice, the shared upstream reqwest
//! pool, bundle gate, zip extraction, the background bundle updater, and
//! the Cloudflare tunnel manager.

pub mod bundle_gate;
pub mod cloudflare_tunnel;
pub mod page_cache;
pub mod tier;
pub mod update_bundle;
pub mod zip_extractor;

use std::sync::OnceLock;

use reqwest::Client;

static UPSTREAM: OnceLock<Client> = OnceLock::new();

/// Shared keep-alive upstream pool (rustls, HTTP/2, 60 s idle, 8 per host)
/// — the Rust equivalent of the Node undici global dispatcher +
/// youtubei pool.
pub fn upstream_client() -> &'static Client {
    UPSTREAM.get_or_init(|| {
        Client::builder()
            .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36")
            .pool_idle_timeout(std::time::Duration::from_secs(60))
            .pool_max_idle_per_host(8)
            .build()
            .expect("reqwest client construction cannot fail with these options")
    })
}

/// Upstream pool status (health endpoint parity with
/// `getUpstreamPoolStatus()`).
pub fn upstream_pool_status() -> serde_json::Value {
    serde_json::json!({
        "isConfigured": true,
        "keepAliveTimeoutMs": 60_000,
        "keepAliveMaxTimeoutMs": 600_000,
        "maxConnectionsPerOrigin": 8,
        "h2Allowed": true,
        // The Rust resolver runs getaddrinfo on tokio's blocking pool (no
        // event-loop contention), so the Node DNS-cache workaround is not
        // required here (see ADR-017).
        "dnsCacheActive": false,
        "youtubeiPoolReady": true,
    })
}
