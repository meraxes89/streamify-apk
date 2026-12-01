//! Application state: wires every vertical slice together (the Rust
//! equivalent of the `createApp` dependency injection in
//! `server/src/app.js`).

use std::sync::{Arc, Mutex};

use crate::auth::{AuthConfig, RateLimiter};
use crate::catalog::CatalogService;
use crate::config::{DataDirs, Profile};
use crate::lyrics::LyricsService;
use crate::platform::cloudflare_tunnel::CloudflareTunnel;
use crate::platform::tier::{get_tier_config, TierGovernor};
use crate::stream::admission::AsyncAdmission;
use crate::stream::cache::SparseBlockCache;
use crate::stream::coalescer::StreamCoalescer;
use crate::stream::gateway::StreamGateway;
use crate::stream::health_mgr::ClientHealthManager;
use crate::stream::pacer::StreamPacer;
use crate::stream::prefetch::PrefetchCoordinator;
use crate::stream::resolver::StreamResolver;
use crate::stream::sabr::SabrEngine;
use crate::stream::store::StreamStore;
use crate::stream::watchdog::StreamWatchdog;
use crate::thumb::ThumbService;
use crate::util::TaskLagMonitor;

pub type SharedAppState = Arc<AppState>;

pub struct AppState {
    pub started: std::time::Instant,
    pub profile: Profile,
    pub data_dirs: DataDirs,
    pub auth: AuthConfig,
    pub auth_rate_limiter: Mutex<RateLimiter>,

    pub catalog: CatalogService,
    pub lyrics: LyricsService,
    pub thumb: ThumbService,

    pub resolver: Arc<StreamResolver>,
    pub cache: Arc<SparseBlockCache>,
    pub admission: Arc<AsyncAdmission>,
    pub coalescer: Arc<StreamCoalescer>,
    pub pacer: Arc<StreamPacer>,
    pub watchdog: Arc<StreamWatchdog>,
    pub sabr: Arc<SabrEngine>,
    pub gateway: Arc<StreamGateway>,
    pub prefetch: Arc<PrefetchCoordinator>,

    pub lag_monitor: Arc<TaskLagMonitor>,
    pub tier: Arc<TierGovernor>,
    pub tunnel: Option<Arc<CloudflareTunnel>>,

    /// Server root directory for bundle delivery (default: cwd).
    pub server_dir: std::path::PathBuf,
    /// Survived boot bundle directory (from enforce_bundle_gate).
    pub bundle_dir: Mutex<Option<std::path::PathBuf>>,
}

impl AppState {
    /// Whether the client IP should be taken from CF-Connecting-IP /
    /// x-forwarded-for (trustProxy parity).
    pub fn trust_proxy(&self) -> bool {
        self.tunnel.is_some()
            || std::env::var("STREAMIFY_TRUST_PROXY").map(|v| v == "1").unwrap_or(false)
    }
}

/// Build the full application state (1:1 with the `createApp` wiring).
pub fn build_state(
    profile: Profile,
    data_dirs: DataDirs,
    tunnel: Option<Arc<CloudflareTunnel>>,
    server_dir: std::path::PathBuf,
) -> Arc<AppState> {
    // L0 survival shell.
    crate::platform_survival_init(&profile);

    let lag_monitor = TaskLagMonitor::new();
    let tier = TierGovernor::new(get_tier_config());
    tier.start_task();

    let store = Arc::new(StreamStore::open(None, false).expect("sqlite store"));
    let attest = crate::stream::attest::AttestClient::new(&data_dirs.root);
    let health_manager = ClientHealthManager::new();
    let resolver = StreamResolver::new(store, attest, health_manager, None);

    let cache = SparseBlockCache::new(&data_dirs.streams, profile.disk_cache_mb);
    let admission = AsyncAdmission::new(profile.max_streams, 4, 64, std::time::Duration::from_secs(8), 2);
    let coalescer = StreamCoalescer::new(cache.clone(), admission.clone());
    let pacer = Arc::new(StreamPacer::new());
    let watchdog = StreamWatchdog::new();
    let sabr = SabrEngine::new();

    let gateway = StreamGateway::new(
        resolver.clone(),
        cache.clone(),
        admission.clone(),
        coalescer.clone(),
        pacer.clone(),
        watchdog.clone(),
        sabr.clone(),
    );

    let prefetch = PrefetchCoordinator::new(
        resolver.clone(),
        cache.clone(),
        Some(admission.clone()),
        Some(lag_monitor.clone()),
        2,
    );

    Arc::new(AppState {
        started: std::time::Instant::now(),
        profile: profile.clone(),
        data_dirs,
        auth: AuthConfig::from_env(),
        auth_rate_limiter: Mutex::new(RateLimiter::default()),
        catalog: CatalogService::new(),
        lyrics: LyricsService::new(),
        thumb: ThumbService::new(),
        resolver,
        cache,
        admission,
        coalescer,
        pacer,
        watchdog,
        sabr,
        gateway,
        prefetch,
        lag_monitor,
        tier,
        tunnel,
        server_dir,
        bundle_dir: Mutex::new(None),
    })
}
