//! Small shared utilities: LRU cache, single-flight coalescing, cancellation
//! tokens, system telemetry (memory / task lag), query-string and
//! percent-encoding helpers. Rust ports of `server/src/lib/*.js` and the
//! `monitorEventLoopDelay` telemetry from `server/src/app.js`.

pub mod cancel;
pub mod encoding;
pub mod lag;
pub mod lru;
pub mod query;
pub mod single_flight;
pub mod system;

pub use cancel::CancelToken;
pub use lru::LruCache;
pub use query::{encode_uri_component, parse_query, percent_decode};
pub use single_flight::SingleFlight;
pub use system::TaskLagMonitor;

/// Rounds to two decimal places the way JS `+(x).toFixed(2)` does
/// (finite numbers only; NaN/Infinity collapse to 0 like the Node server's
/// guards do).
pub fn round2(x: f64) -> f64 {
    if !x.is_finite() {
        return 0.0;
    }
    (x * 100.0).round() / 100.0
}

/// Rounds to four decimal places (`toFixed(4)` parity for EWMA scores).
pub fn round2_4(x: f64) -> f64 {
    if !x.is_finite() {
        return 0.0;
    }
    (x * 10_000.0).round() / 10_000.0
}
