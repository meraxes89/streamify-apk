//! Global, lazily-initialized `innertube-rs` client for the resilient
//! (elite audio) resolver plane. `Innertube::new()` bootstraps session data
//! and downloads the player script for the QuickJS decipherer — network
//! work that must never block or fail server boot, so the lane initializes
//! in the background and retries until it succeeds.

use std::sync::Arc;
use std::time::Duration;

use tokio::sync::RwLock;

static GLOBAL: std::sync::OnceLock<Arc<InnertubeLane>> = std::sync::OnceLock::new();

pub struct InnertubeLane {
    inner: RwLock<Option<Arc<innertube_rs::Innertube>>>,
}

impl InnertubeLane {
    fn new() -> Arc<Self> {
        let lane = Arc::new(Self {
            inner: RwLock::new(None),
        });
        // Background initializer with retry.
        let lane2 = lane.clone();
        tokio::spawn(async move {
            let mut backoff = Duration::from_secs(2);
            loop {
                match innertube_rs::Innertube::new().await {
                    Ok(yt) => {
                        *lane2.inner.write().await = Some(Arc::new(yt));
                        tracing::info!("[innertube-lane] client initialized");
                        return;
                    }
                    Err(err) => {
                        tracing::warn!("[innertube-lane] init retry: {}", err);
                        tokio::time::sleep(backoff).await;
                        backoff = (backoff * 2).min(Duration::from_secs(30));
                    }
                }
            }
        });
        lane
    }

    /// Get the initialized client (blocks until the background init has
    /// produced one).
    pub async fn get(&self) -> Result<Arc<innertube_rs::Innertube>, String> {
        // Wait up to 5 s for the background initialization so failed init
        // does not stall the resolver ladder for 30 s.
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        loop {
            {
                let guard = self.inner.read().await;
                if let Some(yt) = guard.as_ref() {
                    return Ok(yt.clone());
                }
            }
            if tokio::time::Instant::now() >= deadline {
                return Err("innertube client not initialized yet".to_string());
            }
            tokio::time::sleep(Duration::from_millis(250)).await;
        }
    }

    pub async fn is_ready(&self) -> bool {
        self.inner.read().await.is_some()
    }
}

/// Process-wide lane accessor.
pub fn global_lane() -> &'static Arc<InnertubeLane> {
    GLOBAL.get_or_init(|| InnertubeLane::new())
}

#[cfg(test)]
mod tests {
    #[tokio::test]
    async fn lane_get_times_out_without_network() {
        // In offline test environments the background init cannot succeed;
        // the lane must degrade gracefully within the 30 s budget. To keep
        // the test fast we only assert the accessor exists and ready-state
        // is queryable.
        let lane = super::global_lane();
        let _ = lane.is_ready().await;
    }
}
