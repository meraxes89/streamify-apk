//! Boot entry (bin): profile + data-dir resolution, optional Cloudflare
//! tunnel, bundle gate + background update, graceful shutdown. 1:1 port of
//! `server/bin/streamify-server.mjs`.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::time::Duration;

use streamify_server_rs::config::{resolve_data_dir, resolve_profile};
use streamify_server_rs::platform::cloudflare_tunnel::CloudflareTunnel;

#[tokio::main]
async fn main() {
    if std::env::var("STREAMIFY_LOG").map(|v| v == "1").unwrap_or(false) {
        tracing_subscriber::fmt()
            .with_env_filter(
                tracing_subscriber::EnvFilter::try_from_default_env()
                    .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
            )
            .init();
    } else {
        // Default: warnings only (parity with Node's `logger: false`).
        tracing_subscriber::fmt()
            .with_env_filter(tracing_subscriber::EnvFilter::new("warn"))
            .init();
    }

    let profile = resolve_profile();
    let data_dirs = resolve_data_dir();
    let host = std::env::var("STREAMIFY_HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let port: u16 = std::env::var("STREAMIFY_PORT")
        .or_else(|_| std::env::var("PORT"))
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(3000);

    // Optional Cloudflare tunnel.
    let tunnel_enabled =
        std::env::var("STREAMIFY_TUNNEL").map(|v| v == "1").unwrap_or(false)
            || std::env::var("CLOUDFLARE_TUNNEL").map(|v| v == "1").unwrap_or(false)
            || std::env::var("CLOUDFLARE_TUNNEL_TOKEN")
                .map(|v| !v.is_empty())
                .unwrap_or(false);
    let tunnel = if tunnel_enabled {
        Some(CloudflareTunnel::new(
            port,
            std::env::var("CLOUDFLARE_TUNNEL_TOKEN")
                .ok()
                .filter(|t| !t.is_empty()),
            data_dirs.root.clone(),
        ))
    } else {
        None
    };

    // Server root directory (bundle gate root; run from server-rs/).
    let server_dir: PathBuf = std::env::var("STREAMIFY_SERVER_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| {
            std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."))
        });

    let (app, state) = streamify_server_rs::create_app(
        profile.clone(),
        data_dirs.clone(),
        tunnel.clone(),
        server_dir.clone(),
    );

    let addr: SocketAddr = format!("{}:{}", host, port)
        .parse()
        .unwrap_or_else(|_| SocketAddr::from(([0, 0, 0, 0], port)));

    let listener = match tokio::net::TcpListener::bind(addr).await {
        Ok(l) => l,
        Err(err) => {
            eprintln!("[streamify-server] Failed to bind {}: {}", addr, err);
            std::process::exit(1);
        }
    };

    println!(
        "Streamify Rust Relay Server listening on {} [Profile: {}]",
        addr,
        profile.name.as_str()
    );

    // Start the tunnel (announce the public URL).
    if let Some(tunnel) = &tunnel {
        println!("[streamify-server] Starting Cloudflare Tunnel...");
        let tunnel = tunnel.clone();
        tokio::spawn(async move {
            match tunnel.start().await {
                Ok(Some(url)) => {
                    println!();
                    println!("============================================================");
                    println!("Cloudflare Relay Active!");
                    println!("Global URL: {}", url);
                    println!("Connect in Streamify app: Settings -> Custom Relay Host");
                    println!("============================================================");
                    println!();
                }
                Ok(None) => {
                    println!("[streamify-server] Named Cloudflare tunnel connected.");
                }
                Err(err) => {
                    eprintln!("[streamify-server] Cloudflare Tunnel notice: {}", err);
                }
            }
        });
    }

    // P0 background bundle updater: 3 s after boot (0 s when serving the
    // placeholder), disabled with STREAMIFY_DISABLE_AUTO_UPDATE=1.
    if std::env::var("STREAMIFY_DISABLE_AUTO_UPDATE")
        .map(|v| v != "1")
        .unwrap_or(true)
    {
        let server_dir = server_dir.clone();
        let mut delay_ms = 3000u64;
        {
            let public_link = server_dir.join("public");
            let serving_placeholder = match std::fs::symlink_metadata(&public_link) {
                Ok(meta) => {
                    meta.file_type().is_symlink()
                        && std::fs::read_link(&public_link)
                            .map(|t| t.to_string_lossy().contains("placeholder"))
                            .unwrap_or(false)
                }
                Err(_) => true,
            };
            if serving_placeholder {
                delay_ms = 0;
            }
        }
        tokio::spawn(async move {
            if delay_ms > 0 {
                tokio::time::sleep(Duration::from_millis(delay_ms)).await;
            }
            let status = streamify_server_rs::platform::update_bundle::run_bundle_update(
                &server_dir,
                false,
                None,
            )
            .await;
            println!(
                "[update-bundle] Background check: {}",
                status.status_str()
            );
        });
    }

    // Graceful shutdown on SIGINT / SIGTERM.
    let state_for_shutdown = state.clone();
    let shutdown_signal = async {
        let ctrl_c = async {
            let _ = tokio::signal::ctrl_c().await;
        };
        #[cfg(unix)]
        let terminate = async {
            let mut sigterm = tokio::signal::unix::signal(
                tokio::signal::unix::SignalKind::terminate(),
            )
            .expect("install SIGTERM handler");
            sigterm.recv().await;
        };
        #[cfg(not(unix))]
        let terminate = std::future::pending::<()>();
        tokio::select! {
            _ = ctrl_c => "SIGINT",
            _ = terminate => "SIGTERM",
        }
    };

    let server = axum::serve(
        listener,
        app.into_make_service_with_connect_info::<SocketAddr>(),
    )
    .with_graceful_shutdown(async move {
        let signal = shutdown_signal.await;
        println!("\nReceived {}, shutting down gracefully...", signal);
        // Release wake lock, tunnel, rooms, cache, resolver.
        streamify_server_rs::shutdown(&state_for_shutdown).await;
    });

    if let Err(err) = server.await {
        eprintln!("[streamify-server] server error: {}", err);
        std::process::exit(1);
    }
}
