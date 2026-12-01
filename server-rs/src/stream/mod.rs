//! Stream vertical slice: the 4-layer data plane.
//!
//! L1 `SparseBlockCache` (disk-backed 256 KiB blocks; cache hits consume
//! zero admission permits) -> L2 `StreamCoalescer` (single-flight cold
//! misses) -> L3 `AsyncAdmission` (priority-queued semaphore; 503 +
//! Retry-After on saturation, 504 on timeout) -> L4 per-client streaming
//! (`StreamPacer` token bucket for > 256 KiB, `StreamWatchdog` evicts
//! throttled URLs).

pub mod admission;
pub mod attest;
pub mod cache;
pub mod cache_entry;
pub mod coalescer;
pub mod gateway;
pub mod health_mgr;
pub mod innertube_lane;
pub mod pacer;
pub mod prefetch;
pub mod range;
pub mod resolver;
pub mod sabr;
pub mod sabr_ump;
pub mod store;
pub mod watchdog;

pub use cache::SparseBlockCache;
pub use gateway::{StreamGateway, GatewayRequest};
pub use prefetch::PrefetchCoordinator;
pub use resolver::StreamResolver;
pub use sabr::SabrEngine;
