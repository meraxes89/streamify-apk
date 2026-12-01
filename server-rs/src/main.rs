//! Port of `server/bin/streamify-server.mjs` — the boot entrypoint.
//!
//! * Profile/data-dir resolution, optional PIN, tunnel, wake lock.
//! * Bundle gate enforcement + background update-bundle (3 s after boot,
//!   instant when the public link is missing or a placeholder).
//! * innertube-rs session bootstrap (before listening, with retry).
//! * TCP_NODELAY on every accepted socket (the Node
//!   `req.raw.socket.setNoDelay(true)` equivalent), HTTP/1 + HTTP/2
//!   serving via hyper-util auto connections with WebSocket upgrades.
//! * Graceful SIGINT/SIGTERM shutdown.

use std::net::SocketAddr;
use std::sync::Arc;

use hyper::body::Incoming;
use hyper_util::rt::{TokioExecutor, TokioIo};
use tokio::net::TcpListener;

use tower::Service as _; // Router::call

use tower::Service as _; // Router::call

use server_rs::config::{DataDirs, Profile, ServerConfig};
use server_rs::stream::resolver::InnertubeProvider;
use server_rs::tunnel::CloudflareTunnel;
use server_rs::{routes, state::{AppState, RemoteAddr}};

fn main() {
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .expect("build tokio runtime");
    runtime.block_on(async_main());
}

async fn async_main() {
    // CLI: `server-rs update-bundle [--force] [--tag <tag>]`.
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(String::as_str) == Some("update-bundle") {
        let force = args.iter().any(|a| a == "--force");
        let tag = args
            .iter()
            .position(|a| a == "--tag")
            .and_then(|i| args.get(i + 1))
            .cloned();
        let result = server_rs::staticfiles::updater::run_bundle_update(
            server_rs::state::shared_http_client(),
            &server_dir(),
            force,
            tag.as_deref(),
        )
        .await;
        println!("[update-bundle] Done. Status: {}", result.status);
        std::process::exit(0);
    }

    let config = ServerConfig::from_env(server_dir());
    let profile = Profile::resolve();
    let data_dirs = DataDirs::resolve();

    if config.log {
        tracing_subscriber::fmt()
            .with_env_filter(
                tracing_subscriber::EnvFilter::try_from_default_env()
                    .unwrap_or_else(|_| "info".into()),
            )
            .init();
    }

    let host = config.host.clone();
    let port = config.port;

    // Optional Cloudflare Tunnel (named via token, quick via env).
    let tunnel_enabled = ServerConfig::tunnel_enabled();
    let tunnel: Option<Arc<CloudflareTunnel>> = if tunnel_enabled {
        Some(Arc::new(CloudflareTunnel::new(
            port,
            "127.0.0.1",
            ServerConfig::cloudflare_tunnel_token(),
            Some(data_dirs.root.clone()),
        )))
    } else {
        None
    };

    // Termux wake lock.
    if profile.is_termux {
        let survival = server_rs::survival::ProcessSurvival::new();
        let _ = survival.acquire_lock();
    }

    // innertube-rs bootstrap (before listening so the catalog is warm
    // as soon as /api/health responds; retried in the background when
    // offline).
    let provider = Arc::new(InnertubeProvider::new());
    match boot_innertube(provider.clone()).await {
        Ok(()) => {}
        Err(err) => {
            eprintln!("[innertube] bootstrap failed (retrying in background): {err}");
            let provider = provider.clone();
            tokio::spawn(async move {
                loop {
                    tokio::time::sleep(std::time::Duration::from_secs(30)).await;
                    if boot_innertube(provider.clone()).await.is_ok() {
                        println!("[innertube] background bootstrap succeeded");
                        break;
                    }
                }
            });
        }
    }

    let state = AppState::build(config, profile, data_dirs, provider, tunnel);

    let app = routes::build_router(state.clone());

    let addr: SocketAddr = format!("{host}:{port}")
        .parse()
        .unwrap_or_else(|_| SocketAddr::from(([0, 0, 0, 0], port)));
    let listener = match TcpListener::bind(addr).await {
        Ok(l) => l,
        Err(err) => {
            eprintln!("[streamify-server] Failed to start: {err}");
            std::process::exit(1);
        }
    };

    println!(
        "Streamify Modular Rust Server listening on http://{addr} [Profile: {}]",
        state.profile.name.as_str()
    );

    // Tunnel startup.
    if let Some(tunnel) = state.tunnel.clone() {
        println!("[streamify-server] Starting Cloudflare Tunnel...");
        let tunnel_task = tokio::spawn(async move {
            match tunnel.start().await {
                Some(url) => {
                    println!();
                    println!("============================================================");
                    println!("Cloudflare Relay Active!");
                    println!("Global URL: {url}");
                    println!("Connect in Streamify app: Settings -> Custom Relay Host");
                    println!("============================================================");
                }
                None => {}
            }
        });
        tokio::spawn(async move {
            let _ = tunnel_task.await;
        });
    }

    // P0 Elite Delivery: spawn the non-blocking background bundle updater.
    if !state.config.disable_auto_update {
        let server_dir = state.server_dir.clone();
        let http = server_rs::state::shared_http_client();
        let mut delay_ms = 3000u64;
        // Instant when the public link is missing or points at the
        // placeholder.
        if let Ok(target) = std::fs::read_link(state.public_dir.clone()) {
            if target.to_string_lossy().contains("placeholder") {
                delay_ms = 0;
            }
        } else if !state.public_dir.exists() {
            delay_ms = 0;
        }
        tokio::spawn(async move {
            tokio::time::sleep(std::time::Duration::from_millis(delay_ms)).await;
            let result = server_rs::staticfiles::updater::run_bundle_update(http, &server_dir, false, None)
                .await;
            println!("[update-bundle] Background check notice: status={}", result.status);
        });
    }

    // Custom accept loop: TCP_NODELAY on every socket, HTTP/1+2 auto,
    // WebSocket upgrades.
    let shutdown = tokio_util::sync::CancellationToken::new();
    let shutdown_signal = shutdown.clone();
    tokio::spawn(async move {
        let ctrl_c = tokio::signal::ctrl_c();
        #[cfg(unix)]
        {
            let mut sigterm =
                tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
                    .expect("install SIGTERM handler");
            tokio::select! {
                _ = ctrl_c => shutdown_signal.cancel(),
                _ = sigterm.recv() => shutdown_signal.cancel(),
            }
        }
        #[cfg(not(unix))]
        {
            let _ = ctrl_c.await;
            shutdown_signal.cancel();
        }
    });

    let mut connection_set = tokio::task::JoinSet::new();
    loop {
        tokio::select! {
            accepted = listener.accept() => {
                match accepted {
                    Ok((stream, remote)) => {
                        let _ = stream.set_nodelay(true);
                        let stream = TokioIo::new(stream);
                        let app = app.clone();
                        let remote = RemoteAddr(remote);
                        connection_set.spawn(async move {
                            let service = hyper::service::service_fn(
                                move |request: hyper::Request<Incoming>| {
                                    let mut app = app.clone();
                                    let remote = remote;
                                    async move {
                                        let (mut parts, body) = request.into_parts();
                                        parts.extensions.insert(remote);
                                        let request = axum::extract::Request::from_parts(
                                            parts,
                                            axum::body::Body::new(body),
                                        );
                                        app.call(request).await
                                    }
                                },
                            );
                            let builder = hyper_util::server::conn::auto::Builder::new(
                                TokioExecutor::new(),
                            );
                            let conn = builder.serve_connection_with_upgrades(stream, service);
                            let _ = conn.await;
                        });
                    }
                    Err(_) => continue,
                }
            }
            _ = shutdown.cancelled() => {
                break;
            }
        }
    }

    println!("\nReceived shutdown signal, shutting down gracefully...");
    // Give in-flight responses a short drain window.
    let _ = tokio::time::timeout(std::time::Duration::from_millis(800), async {
        connection_set.join_all().await;
    })
    .await;
    if let Some(tunnel) = &state.tunnel {
        tunnel.stop().await;
    }
    state.survival.release_lock();
    std::process::exit(0);
}

/// The server directory: `STREAMIFY_SERVER_DIR` override, else the
/// directory containing the running executable (so `bundles/`, `public/`,
/// `.state/` live beside the binary like the Node checkout layout).
fn server_dir() -> std::path::PathBuf {
    if let Ok(dir) = std::env::var("STREAMIFY_SERVER_DIR") {
        return std::path::PathBuf::from(dir);
    }
    std::env::current_exe()
        .ok()
        .and_then(|exe| exe.parent().map(std::path::Path::to_path_buf))
        .unwrap_or_else(|| std::path::PathBuf::from("."))
}

/// Create the default innertube client (lang en / region IN) and insert
/// it into the provider.
async fn boot_innertube(provider: Arc<InnertubeProvider>) -> Result<(), String> {
    use innertube_rs::SessionOptions;
    let client = innertube_rs::Innertube::with_options(SessionOptions {
        lang: Some("en".to_string()),
        location: Some("IN".to_string()),
        ..Default::default()
    })
    .await
    .map_err(|e| e.to_string())?;
    provider.insert("IN", Arc::new(client)).await;
    Ok(())
}
