//! Port of `server/src/slices/stream/prefetch.js` — the two-stage
//! preemptible prefetch coordinator.
//!
//! * Stage 1 (descriptor only) erases the cold-resolve floor.
//! * Stage 2 warms exactly the first 256 KiB into the sparse block cache.
//! * Strict low-priority isolation (max 2 concurrent stage-2 jobs) and
//!   preemption under system pressure (admission utilization > 50% or
//!   runtime-lag p99 > 30 ms).

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use tokio_util::sync::CancellationToken;

use super::admission::AsyncAdmission;
use super::cache::SparseBlockCache;
use super::resolver::StreamResolver;
use super::StreamDescriptor;
use crate::telemetry::EventLoopLag;

struct ActiveJob {
    #[allow(dead_code)]
    stage: u32,
    controller: CancellationToken,
    started_at: Instant,
}

/// Two-Stage Preemptible Prefetch Coordinator.
pub struct PrefetchCoordinator {
    resolver: Arc<StreamResolver>,
    cache: Arc<SparseBlockCache>,
    live_admission: Arc<AsyncAdmission>,
    lag: Arc<EventLoopLag>,
    max_concurrent: usize,
    active_jobs: Mutex<HashMap<String, Arc<ActiveJob>>>,
    prefetched_count: AtomicU64,
}

impl PrefetchCoordinator {
    pub fn new(
        resolver: Arc<StreamResolver>,
        cache: Arc<SparseBlockCache>,
        live_admission: Arc<AsyncAdmission>,
        lag: Arc<EventLoopLag>,
    ) -> Self {
        Self {
            resolver,
            cache,
            live_admission,
            lag,
            max_concurrent: 2,
            active_jobs: Mutex::new(HashMap::new()),
            prefetched_count: AtomicU64::new(0),
        }
    }

    pub fn prefetched_count(&self) -> u64 {
        self.prefetched_count.load(Ordering::Relaxed)
    }

    /// Checks whether system pressure demands prefetch preemption.
    fn should_preempt(&self) -> bool {
        // 1. Live stream capacity check (preempt if utilization > 50%).
        {
            let active = self.live_admission.global_active() as f64;
            let max = self.live_admission.global_max() as f64;
            if max > 0.0 && active / max > 0.5 {
                return true;
            }
        }
        // 2. Runtime-lag p99 check (preempt if p99 > 30 ms).
        if self.lag.percentile_99_ms() > 30.0 {
            return true;
        }
        false
    }

    /// Stage 1: resolve the descriptor only.
    pub async fn prefetch_descriptor(&self, video_id: &str) -> PrefetchResponse {
        if video_id.is_empty() {
            return PrefetchResponse::invalid(video_id);
        }
        if self.should_preempt() {
            return PrefetchResponse::preempted(video_id, "system_pressure");
        }
        match self.resolver.resolve(video_id).await {
            Ok(descriptor) => {
                self.prefetched_count.fetch_add(1, Ordering::Relaxed);
                PrefetchResponse {
                    status: "resolved".to_string(),
                    video_id: video_id.to_string(),
                    descriptor: Some(descriptor),
                    reason: None,
                    bytes: None,
                }
            }
            Err(err) => PrefetchResponse::error(video_id, &err),
        }
    }

    /// Stage 2: warm the initial 256 KiB into the write-through disk cache.
    pub async fn prefetch_bytes(&self, video_id: &str) -> PrefetchResponse {
        if video_id.is_empty() {
            return PrefetchResponse::invalid(video_id);
        }
        if self.should_preempt() {
            self.cancel(video_id);
            return PrefetchResponse::preempted(video_id, "system_pressure");
        }

        {
            let jobs = self.active_jobs.lock().unwrap();
            if jobs.len() >= self.max_concurrent && !jobs.contains_key(video_id) {
                return PrefetchResponse::busy(video_id, "concurrency_limit");
            }
        }

        let desc = match self.resolver.resolve(video_id).await {
            Ok(desc) => desc,
            Err(err) => return PrefetchResponse::error(video_id, &err),
        };

        // Already cached? No byte prefetch required.
        if self.cache.has_complete(&desc.video_id, desc.itag).is_some()
            || self
                .cache
                .has_range(&desc.video_id, desc.itag, 0, Some(256 * 1024 - 1))
        {
            return PrefetchResponse {
                status: "already_cached".to_string(),
                video_id: video_id.to_string(),
                descriptor: None,
                reason: None,
                bytes: None,
            };
        }

        // An active disk writer is already streaming this track.
        if self.cache.get_active_writer(&desc.video_id, desc.itag).is_some() {
            return PrefetchResponse {
                status: "in_progress".to_string(),
                video_id: video_id.to_string(),
                descriptor: None,
                reason: None,
                bytes: None,
            };
        }

        let controller = CancellationToken::new();
        {
            let mut jobs = self.active_jobs.lock().unwrap();
            jobs.insert(
                video_id.to_string(),
                Arc::new(ActiveJob {
                    stage: 2,
                    controller: controller.clone(),
                    started_at: Instant::now(),
                }),
            );
        }

        let result = self
            .cache
            .warm_block(&desc, 0, &controller)
            .await
            .map(|warm| PrefetchResponse {
                status: "warmed".to_string(),
                video_id: video_id.to_string(),
                descriptor: None,
                reason: None,
                bytes: Some(warm.bytes_warmed),
            })
            .map_err(|err| PrefetchResponse::error(video_id, &err));

        self.active_jobs.lock().unwrap().remove(video_id);
        self.prefetched_count.fetch_add(1, Ordering::Relaxed);
        match result {
            Ok(resp) => resp,
            Err(resp) => resp,
        }
    }

    /// Preempts and cancels any active prefetch for a video (or all).
    pub fn cancel(&self, video_id: &str) {
        let mut jobs = self.active_jobs.lock().unwrap();
        if !video_id.is_empty() {
            if let Some(job) = jobs.remove(video_id) {
                job.controller.cancel();
            }
        } else {
            for (_, job) in jobs.drain() {
                job.controller.cancel();
            }
        }
    }

    /// Port of `getMetrics()`.
    pub fn get_metrics(&self) -> serde_json::Value {
        serde_json::json!({
            "activePrefetches": self.active_jobs.lock().unwrap().len(),
            "totalPrefetched": self.prefetched_count.load(Ordering::Relaxed),
            "maxConcurrent": self.max_concurrent,
        })
    }
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PrefetchResponse {
    pub status: String,
    pub video_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub descriptor: Option<StreamDescriptor>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub bytes: Option<u64>,
}

impl PrefetchResponse {
    fn invalid(video_id: &str) -> Self {
        Self {
            status: "invalid_id".to_string(),
            video_id: video_id.to_string(),
            descriptor: None,
            reason: None,
            bytes: None,
        }
    }

    fn preempted(video_id: &str, reason: &str) -> Self {
        Self {
            status: "preempted".to_string(),
            video_id: video_id.to_string(),
            descriptor: None,
            reason: Some(reason.to_string()),
            bytes: None,
        }
    }

    fn busy(video_id: &str, reason: &str) -> Self {
        Self {
            status: "busy".to_string(),
            video_id: video_id.to_string(),
            descriptor: None,
            reason: Some(reason.to_string()),
            bytes: None,
        }
    }

    fn error(video_id: &str, reason: &str) -> Self {
        Self {
            status: "error".to_string(),
            video_id: video_id.to_string(),
            descriptor: None,
            reason: Some(reason.to_string()),
            bytes: None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::stream::admission::AsyncAdmission;
    use crate::stream::health::ClientHealthManager;
    use crate::stream::resolver::{InnertubeProvider, StreamResolver};
    use crate::stream::store::StreamStore;

    fn make_parts() -> (
        Arc<StreamResolver>,
        Arc<SparseBlockCache>,
        Arc<AsyncAdmission>,
        Arc<EventLoopLag>,
        tempfile::TempDir,
    ) {
        let tmp = tempfile::tempdir().unwrap();
        let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
        let admission = Arc::new(AsyncAdmission::new(24, 4));
        let resolver = Arc::new(StreamResolver::new(
            Arc::new(InnertubeProvider::new()),
            Arc::new(StreamStore::new(None, true)),
            Arc::new(ClientHealthManager::new()),
        ));
        let lag = Arc::new(EventLoopLag::start(10));
        (resolver, cache, admission, lag, tmp)
    }

    #[tokio::test]
    async fn stage1_invalid_id_short_circuits() {
        let (resolver, cache, admission, lag, _tmp) = make_parts();
        let prefetch = PrefetchCoordinator::new(resolver, cache, admission, lag);
        let r = prefetch.prefetch_descriptor("").await;
        assert_eq!(r.status, "invalid_id");
        let r = prefetch.prefetch_bytes("").await;
        assert_eq!(r.status, "invalid_id");
    }

    #[tokio::test]
    async fn cancel_is_idempotent() {
        let (resolver, cache, admission, lag, _tmp) = make_parts();
        let prefetch = PrefetchCoordinator::new(resolver, cache, admission, lag);
        prefetch.cancel("somevideo");
        prefetch.cancel("");
        assert_eq!(prefetch.get_metrics()["activePrefetches"], serde_json::json!(0));
    }

    #[tokio::test]
    async fn metrics_shape() {
        let (resolver, cache, admission, lag, _tmp) = make_parts();
        let prefetch = PrefetchCoordinator::new(resolver, cache, admission, lag);
        let m = prefetch.get_metrics();
        assert_eq!(m["maxConcurrent"], serde_json::json!(2));
        assert_eq!(m["totalPrefetched"], serde_json::json!(0));
    }
}
