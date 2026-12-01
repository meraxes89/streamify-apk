//! Port of `server/src/app.js` — the application state (all slice wiring)
//! and the shared HTTP client.

use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use crate::auth::AuthState;
use crate::catalog::CatalogService;
use crate::config::{DataDirs, Profile, ServerConfig};
use crate::lyrics::LyricsService;
use crate::rooms::RoomManager;
use crate::staticfiles::bundle_gate;
use crate::stream::admission::AsyncAdmission;
use crate::stream::cache::SparseBlockCache;
use crate::stream::coalescer::StreamCoalescer;
use crate::stream::health::ClientHealthManager;
use crate::stream::pacer::StreamPacer;
use crate::stream::prefetch::PrefetchCoordinator;
use crate::stream::resolver::{InnertubeProvider, StreamResolver};
use crate::stream::sabr::SabrEngine;
use crate::stream::store::StreamStore;
use crate::stream::watchdog::StreamWatchdog;
use crate::telemetry::{EventLoopLag, SlotBufferPool};
use crate::thumb::ThumbService;
use crate::tier::TierGovernor;
use crate::tunnel::CloudflareTunnel;

/// Client-facing HTTP client used for InnerTube-adjacent fetches,
/// googlevideo range fetches, and general proxying. Mirrors the Node
/// undici agent: keep-alive 60 s, pipelining 1, TCP_NODELAY.
pub fn shared_http_client() -> reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .user_agent(crate::stream::routes::CHROME_UA)
                .tcp_nodelay(true) // P1: kill Nagle-induced delayed-ACK stalls
                .pool_idle_timeout(Duration::from_secs(60))
                .build()
                .unwrap_or_default()
        })
        .clone()
}

/// The fully wired application (equivalent of `createApp`'s closure state).
pub struct AppStateInner {
    pub config: ServerConfig,
    pub profile: Profile,
    pub data_dirs: DataDirs,
    /// Monotonic clock base (Node `process.hrtime` origin).
    pub started_at: Instant,
    pub http: reqwest::Client,
    pub provider: Arc<InnertubeProvider>,
    pub catalog: CatalogService,
    pub lyrics: LyricsService,
    pub thumb: ThumbService,
    pub resolver: Arc<StreamResolver>,
    pub cache: Arc<SparseBlockCache>,
    pub admission: Arc<AsyncAdmission>,
    pub coalescer: Arc<StreamCoalescer>,
    pub pacer: Arc<StreamPacer>,
    pub watchdog: Arc<StreamWatchdog>,
    pub prefetch: Arc<PrefetchCoordinator>,
    pub rooms: RoomManager,
    pub tier: Arc<TierGovernor>,
    pub survival: crate::survival::ProcessSurvival,
    pub lag: Arc<EventLoopLag>,
    pub auth: AuthState,
    pub buffer_pool: Arc<SlotBufferPool>,
    pub sabr: Arc<SabrEngine>,
    pub tunnel: Option<Arc<CloudflareTunnel>>,
    pub server_dir: std::path::PathBuf,
    pub public_dir: std::path::PathBuf,
    /// Feature-gated PO-token attestation lane (x86_64 Linux only —
    /// rustypipe-botguard depends on v8, which has no
    /// aarch64-linux-android prebuilt).
    #[cfg(feature = "botguard")]
    pub attest: Option<Arc<crate::attest::AttestClient>>,
}

#[derive(Clone)]
pub struct AppState(pub Arc<AppStateInner>);

impl std::ops::Deref for AppState {
    type Target = AppStateInner;
    fn deref(&self) -> &AppStateInner {
        &self.0
    }
}

impl AppState {
    /// Wire every slice exactly like `createApp` does.
    pub fn build(
        config: ServerConfig,
        profile: Profile,
        data_dirs: DataDirs,
        provider: Arc<InnertubeProvider>,
        tunnel: Option<Arc<CloudflareTunnel>>,
    ) -> Self {
        // L0 Survival Shell initialization (wake lock + oom_score_adj).
        let survival = crate::survival::ProcessSurvival::new();
        survival.init();

        let http = shared_http_client();
        let buffer_pool = Arc::new(SlotBufferPool::default());

        // Elastic Tier Governor.
        let tier = Arc::new(TierGovernor::new(
            crate::tier::get_tier_config(),
            buffer_pool.clone(),
        ));
        tier.start_task();

        let cache = SparseBlockCache::new(
            data_dirs.streams.clone(),
            profile.name.disk_cache_mb(),
        );
        let admission = Arc::new(AsyncAdmission::new(profile.name.max_streams(), 4));

        let store = Arc::new(StreamStore::new(
            Some(&data_dirs.root.join("store.sqlite")),
            false,
        ));
        let health = Arc::new(ClientHealthManager::new());
        let resolver = Arc::new(StreamResolver::new(
            provider.clone(),
            store,
            health.clone(),
        ));

        // Phase 1+2: watchdog throttle → evict cached URL.
        let watchdog = Arc::new(StreamWatchdog::new(Some(health.clone())));
        {
            let resolver_evict = resolver.clone();
            watchdog.on_throttled(Box::new(move |video_id: &str| {
                resolver_evict.evict(video_id);
            }));
        }

        let coalescer = Arc::new(StreamCoalescer::new(cache.clone(), admission.clone()));
        let pacer = Arc::new(StreamPacer::new());
        let rooms = RoomManager::new(cache.clone());
        let lag = EventLoopLag::start(10);

        let catalog = CatalogService::new(provider.clone(), http.clone());
        let lyrics = LyricsService::new(http.clone());
        let thumb = ThumbService::new(http.clone());

        let prefetch = Arc::new(PrefetchCoordinator::new(
            resolver.clone(),
            cache.clone(),
            admission.clone(),
            lag.clone(),
        ));

        let server_dir = config.server_dir.clone();

        // P0 Bundle Gate: enforce content-addressed WASM integrity and the
        // atomic symlink before static delivery is wired.
        let public_dir = bundle_gate::enforce_bundle_gate(&server_dir, true)
            .unwrap_or_else(|err| {
                eprintln!("[bundle-gate] {err}");
                server_dir.join("public")
            });

        Self(Arc::new(AppStateInner {
            config,
            profile,
            data_dirs,
            started_at: Instant::now(),
            http,
            provider,
            catalog,
            lyrics,
            thumb,
            resolver,
            cache,
            admission,
            coalescer,
            pacer,
            watchdog,
            prefetch,
            rooms,
            tier,
            survival,
            lag,
            auth: AuthState::new(),
            buffer_pool,
            sabr: Arc::new(SabrEngine::new()),
            tunnel,
            server_dir,
            public_dir,
            #[cfg(feature = "botguard")]
            attest: None,
        }))
    }

    /// Trust-aware client IP (Fastify `req.ip` semantics: with
    /// `trustProxy`, honor `X-Forwarded-For`; otherwise the remote peer).
    pub fn client_ip(
        &self,
        headers: &axum::http::HeaderMap,
        remote: Option<std::net::SocketAddr>,
    ) -> String {
        if self.config.trust_proxy {
            if let Some(ip) = forwarded_for(headers) {
                return ip;
            }
        }
        remote
            .map(|a| a.ip().to_string())
            .unwrap_or_else(|| "127.0.0.1".to_string())
    }

    /// X-Forwarded-First client IP (the Node gateway / room / prewarm
    /// convention: `x-forwarded-for || req.ip || '127.0.0.1'`).
    pub fn forwarded_ip(
        &self,
        headers: &axum::http::HeaderMap,
        remote: Option<std::net::SocketAddr>,
    ) -> String {
        forwarded_for(headers).unwrap_or_else(|| self.client_ip(headers, remote))
    }
}

fn forwarded_for(headers: &axum::http::HeaderMap) -> Option<String> {
    let xff = headers
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    let first = xff.split(',').next().unwrap_or("").trim();
    if first.is_empty() {
        None
    } else {
        Some(first.to_string())
    }
}

/// Remote peer address injected by the custom accept loop.
#[derive(Debug, Clone, Copy)]
pub struct RemoteAddr(pub std::net::SocketAddr);
