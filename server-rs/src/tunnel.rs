//! Port of `server/src/platform/cloudflare-tunnel.mjs` — zero-config
//! ephemeral Quick Tunnels and token-based named tunnels, with binary
//! discovery/download, auto-restart with backoff, and status telemetry.

use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use tokio::io::AsyncBufReadExt;
use tokio::process::{Child, Command};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TunnelStatus {
    Disconnected,
    Starting,
    Connected,
    Error,
}

impl TunnelStatus {
    pub fn as_str(&self) -> &'static str {
        match self {
            TunnelStatus::Disconnected => "disconnected",
            TunnelStatus::Starting => "starting",
            TunnelStatus::Connected => "connected",
            TunnelStatus::Error => "error",
        }
    }
}

struct Inner {
    port: u16,
    host: String,
    token: Option<String>,
    bin_path: Option<String>,
    data_dir: Option<std::path::PathBuf>,
    auto_restart: bool,
    child: Mutex<Option<Child>>,
    status: Mutex<TunnelStatus>,
    url: Mutex<Option<String>>,
    last_error: Mutex<Option<String>>,
    restart_attempts: AtomicU32,
    stopping: AtomicBool,
}

/// Cloudflare Tunnel Manager.
pub struct CloudflareTunnel {
    inner: Arc<Inner>,
}

/// Official download URL for the host architecture (port of
/// `getDownloadUrl`).
pub fn get_download_url(platform: &str, arch: &str) -> Option<String> {
    let base = "https://github.com/cloudflare/cloudflared/releases/latest/download";
    if platform == "linux" || platform == "android" {
        return match arch {
            "arm64" => Some(format!("{base}/cloudflared-linux-arm64")),
            "arm" => Some(format!("{base}/cloudflared-linux-arm")),
            "x86_64" => Some(format!("{base}/cloudflared-linux-amd64")),
            "x86" => Some(format!("{base}/cloudflared-linux-386")),
            _ => None,
        };
    } else if platform == "macos" {
        return Some(format!("{base}/cloudflared-darwin-amd64.tgz"));
    } else if platform == "windows" {
        return match arch {
            "x86_64" => Some(format!("{base}/cloudflared-windows-amd64.exe")),
            _ => Some(format!("{base}/cloudflared-windows-386.exe")),
        };
    }
    None
}

impl CloudflareTunnel {
    pub fn new(port: u16, host: &str, token: Option<String>, data_dir: Option<std::path::PathBuf>) -> Self {
        let bin_path = std::env::var("CLOUDFLARED_PATH").ok().filter(|p| !p.is_empty());
        Self {
            inner: Arc::new(Inner {
                port,
                host: host.to_string(),
                token,
                bin_path,
                data_dir,
                auto_restart: true,
                child: Mutex::new(None),
                status: Mutex::new(TunnelStatus::Disconnected),
                url: Mutex::new(None),
                last_error: Mutex::new(None),
                restart_attempts: AtomicU32::new(0),
                stopping: AtomicBool::new(false),
            }),
        }
    }

    pub fn token(&self) -> Option<&str> {
        self.inner.token.as_deref()
    }

    /// Discovers the cloudflared binary on the host (Termux PREFIX, PATH,
    /// dataDir cache).
    pub fn resolve_binary(&self) -> Option<String> {
        if let Some(bin_path) = &self.inner.bin_path {
            if std::path::Path::new(bin_path).exists() {
                return Some(bin_path.clone());
            }
        }
        let system_names: &[&str] = if cfg!(windows) {
            &["cloudflared.exe"]
        } else {
            &["cloudflared"]
        };

        // Termux $PREFIX/bin.
        if let Ok(prefix) = std::env::var("PREFIX") {
            let termux_bin = std::path::Path::new(&prefix).join("bin").join(system_names[0]);
            if termux_bin.exists() {
                return Some(termux_bin.to_string_lossy().to_string());
            }
        }

        // System PATH.
        if let Ok(path_var) = std::env::var("PATH") {
            for dir in path_var.split(':') {
                for name in system_names {
                    let full = std::path::Path::new(dir).join(name);
                    if full.exists() {
                        return Some(full.to_string_lossy().to_string());
                    }
                }
            }
        }

        // Cache in the data dir or local .cache.
        if let Some(data_dir) = &self.inner.data_dir {
            let cached = data_dir.join("bin").join(system_names[0]);
            if cached.exists() {
                return Some(cached.to_string_lossy().to_string());
            }
        }
        None
    }

    /// Ensures the cloudflared executable is available on disk
    /// (auto-download for supported platforms).
    pub async fn ensure_binary(&self) -> Result<String, String> {
        if let Some(existing) = self.resolve_binary() {
            return Ok(existing);
        }

        let download_url = get_download_url(std::env::consts::OS, std::env::consts::ARCH)
            .ok_or_else(|| {
                format!(
                    "Unsupported platform/architecture for auto-download: {}/{}",
                    std::env::consts::OS,
                    std::env::consts::ARCH
                )
            })?;

        let target_dir = match &self.inner.data_dir {
            Some(dir) => dir.join("bin"),
            None => std::path::PathBuf::from(".cache/bin"),
        };
        let file_name = if cfg!(windows) {
            "cloudflared.exe"
        } else {
            "cloudflared"
        };
        let target_file = target_dir.join(file_name);
        let _ = std::fs::create_dir_all(&target_dir);

        println!("[cloudflare-tunnel] Downloading cloudflared binary from {download_url}...");
        let res = crate::state::shared_http_client()
            .get(&download_url)
            .timeout(Duration::from_secs(120))
            .send()
            .await
            .map_err(|e| format!("Failed to download cloudflared: {e}"))?;
        if !res.status().is_success() {
            return Err(format!(
                "Failed to download cloudflared: HTTP {}",
                res.status().as_u16()
            ));
        }
        let buffer = res
            .bytes()
            .await
            .map_err(|e| format!("Failed to download cloudflared: {e}"))?;
        std::fs::write(&target_file, &buffer).map_err(|e| e.to_string())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(
                &target_file,
                std::fs::Permissions::from_mode(0o755),
            );
        }
        println!(
            "[cloudflare-tunnel] cloudflared installed to {}",
            target_file.display()
        );
        Ok(target_file.to_string_lossy().to_string())
    }

    /// Spawns the cloudflared process and tracks connection state.
    pub async fn start(self: &Arc<Self>) -> Option<String> {
        {
            let child = self.inner.child.lock().unwrap();
            if child.is_some() {
                return self.inner.url.lock().unwrap().clone();
            }
        }
        self.inner.stopping.store(false, Ordering::SeqCst);
        *self.inner.status.lock().unwrap() = TunnelStatus::Starting;

        let executable = match self.ensure_binary().await {
            Ok(path) => path,
            Err(err) => {
                *self.inner.status.lock().unwrap() = TunnelStatus::Error;
                *self.inner.last_error.lock().unwrap() = Some(err.clone());
                println!("[cloudflare-tunnel] Cannot start tunnel: {err}");
                return None;
            }
        };

        let mut args: Vec<String> =
            vec!["tunnel".into(), "--no-autoupdate".into()];
        if let Some(token) = &self.inner.token {
            args.push("run".into());
            args.push("--token".into());
            args.push(token.clone());
        } else {
            args.push("--url".into());
            args.push(format!("http://{}:{}", self.inner.host, self.inner.port));
        }

        let child = Command::new(&executable)
            .args(&args)
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::piped())
            .spawn();
        let mut child = match child {
            Ok(c) => c,
            Err(err) => {
                *self.inner.status.lock().unwrap() = TunnelStatus::Error;
                *self.inner.last_error.lock().unwrap() = Some(err.to_string());
                return None;
            }
        };

        // Scan stdout + stderr for the quick-tunnel URL / registration.
        let url_regex =
            regex::Regex::new(r"https://(?!api\.)[a-zA-Z0-9-]+\.trycloudflare\.com").unwrap();
        let mut stdout_reader = child.stdout.take().map(tokio::io::BufReader::new);
        let mut stderr_reader = child.stderr.take().map(tokio::io::BufReader::new);
        let token_mode = self.inner.token.is_some();

        let tunnel = self.clone();
        let pump = tokio::spawn(async move {
            let mut lines = Vec::<String>::new();
            let mut stdout_closed = false;
            let mut stderr_closed = false;
            loop {
                let mut did_work = false;
                if !stdout_closed {
                    if let Some(reader) = stdout_reader.as_mut() {
                        let mut line = String::new();
                        match reader.read_line(&mut line).await {
                            Ok(0) => stdout_closed = true,
                            Ok(_) => {
                                did_work = true;
                                let trimmed = line.trim().to_string();
                                if !trimmed.is_empty() {
                                    lines.push(trimmed.clone());
                                    if !token_mode
                                        && tunnel.inner.url.lock().unwrap().is_none()
                                    {
                                        if let Some(m) = url_regex.find(&trimmed) {
                                            *tunnel.inner.url.lock().unwrap() =
                                                Some(m.as_str().to_string());
                                            *tunnel.inner.status.lock().unwrap() =
                                                TunnelStatus::Connected;
                                            println!(
                                                "[cloudflare-tunnel] Quick Tunnel connected: {}",
                                                m.as_str()
                                            );
                                        }
                                    }
                                    if token_mode
                                        && trimmed.contains("Registered tunnel connection")
                                    {
                                        *tunnel.inner.status.lock().unwrap() =
                                            TunnelStatus::Connected;
                                    }
                                }
                            }
                            Err(_) => stdout_closed = true,
                        }
                    }
                }
                if !stderr_closed {
                    if let Some(reader) = stderr_reader.as_mut() {
                        let mut line = String::new();
                        match reader.read_line(&mut line).await {
                            Ok(0) => stderr_closed = true,
                            Ok(_) => {
                                did_work = true;
                                let trimmed = line.trim().to_string();
                                if !trimmed.is_empty() {
                                    lines.push(trimmed.clone());
                                    if !token_mode
                                        && tunnel.inner.url.lock().unwrap().is_none()
                                    {
                                        if let Some(m) = url_regex.find(&trimmed) {
                                            *tunnel.inner.url.lock().unwrap() =
                                                Some(m.as_str().to_string());
                                            *tunnel.inner.status.lock().unwrap() =
                                                TunnelStatus::Connected;
                                            println!(
                                                "[cloudflare-tunnel] Quick Tunnel connected: {}",
                                                m.as_str()
                                            );
                                        }
                                    }
                                    if token_mode
                                        && trimmed.contains("Registered tunnel connection")
                                    {
                                        *tunnel.inner.status.lock().unwrap() =
                                            TunnelStatus::Connected;
                                    }
                                }
                            }
                            Err(_) => stderr_closed = true,
                        }
                    }
                }
                if stdout_closed && stderr_closed {
                    // Process exited: trigger restart logic.
                    tunnel.on_exit(lines.last().cloned());
                    break;
                }
                if !did_work {
                    tokio::time::sleep(Duration::from_millis(50)).await;
                }
            }
        });
        let _ = pump;

        *self.inner.child.lock().unwrap() = Some(child);

        if self.inner.token.is_some() {
            *self.inner.status.lock().unwrap() = TunnelStatus::Connected;
            return None;
        }

        // Wait up to 10 s for the quick-tunnel URL.
        for _ in 0..200 {
            if let Some(url) = self.inner.url.lock().unwrap().clone() {
                return Some(url);
            }
            if *self.inner.status.lock().unwrap() == TunnelStatus::Error {
                return None;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        self.inner.url.lock().unwrap().clone()
    }

    fn on_exit(self: &Arc<Self>, last_log: Option<String>) {
        let child_slot = {
            let mut child = self.inner.child.lock().unwrap();
            child.take();
        };
        let _ = child_slot;
        *self.inner.status.lock().unwrap() = TunnelStatus::Disconnected;
        let prev_url = self.inner.url.lock().unwrap().take();

        if !self.inner.stopping.load(Ordering::SeqCst) && self.inner.auto_restart {
            let attempts = self.inner.restart_attempts.fetch_add(1, Ordering::SeqCst) + 1;
            if attempts <= 3 {
                let backoff = (1000u64 * 2u64.pow(attempts.min(4))).min(10_000);
                if let Some(last) = &last_log {
                    *self.inner.last_error.lock().unwrap() =
                        Some(format!("cloudflared exited: {}", last.chars().take(300).collect::<String>()));
                }
                println!(
                    "[cloudflare-tunnel] Process exited. Restarting in {backoff}ms..."
                );
                let tunnel = self.clone();
                tokio::spawn(async move {
                    tokio::time::sleep(Duration::from_millis(backoff)).await;
                    if !tunnel.inner.stopping.load(Ordering::SeqCst) {
                        let _ = tunnel.start().await;
                    }
                });
            }
        }
        let _ = prev_url;
    }

    /// Gracefully terminates the tunnel.
    pub async fn stop(&self) {
        self.inner.stopping.store(true, Ordering::SeqCst);
        let child = {
            let mut guard = self.inner.child.lock().unwrap();
            guard.take()
        };
        *self.inner.status.lock().unwrap() = TunnelStatus::Disconnected;
        *self.inner.url.lock().unwrap() = None;
        if let Some(mut child) = child {
            let _ = child.start_kill();
            // Wait up to 3 s for exit, then force-kill.
            for _ in 0..30 {
                match child.try_wait() {
                    Ok(Some(_)) => return,
                    Ok(None) => tokio::time::sleep(Duration::from_millis(100)).await,
                    Err(_) => return,
                }
            }
            let _ = child.start_kill();
        }
    }

    /// Health and telemetry snapshot (port of `getStatus()`).
    pub fn get_status(&self) -> serde_json::Value {
        let enabled = self.inner.token.is_some()
            || std::env::var("STREAMIFY_TUNNEL").as_deref() == Ok("1")
            || std::env::var("CLOUDFLARE_TUNNEL").as_deref() == Ok("1");
        let pid = self
            .inner
            .child
            .lock()
            .unwrap()
            .as_ref()
            .and_then(|c| c.id());
        serde_json::json!({
            "enabled": enabled,
            "status": self.inner.status.lock().unwrap().as_str(),
            "url": self.inner.url.lock().unwrap().clone(),
            "mode": if self.inner.token.is_some() { "named" } else { "quick" },
            "pid": pid,
            "error": self.inner.last_error.lock().unwrap().clone(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn download_url_matrix() {
        assert_eq!(
            get_download_url("linux", "x86_64").unwrap(),
            "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64"
        );
        assert_eq!(
            get_download_url("linux", "arm64").unwrap(),
            "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-arm64"
        );
        assert_eq!(
            get_download_url("android", "arm").unwrap().contains("cloudflared-linux-arm"),
            true
        );
        assert!(get_download_url("windows", "x86_64").unwrap().contains("windows-amd64.exe"));
        assert!(get_download_url("sunos", "x86_64").is_none());
    }

    #[tokio::test]
    async fn status_shape() {
        let tunnel = CloudflareTunnel::new(3000, "127.0.0.1", None, None);
        let status = tunnel.get_status();
        assert_eq!(status["status"], serde_json::json!("disconnected"));
        assert_eq!(status["mode"], serde_json::json!("quick"));
        assert_eq!(status["url"], serde_json::Value::Null);

        let named = CloudflareTunnel::new(3000, "127.0.0.1", Some("token".into()), None);
        assert_eq!(named.get_status()["mode"], serde_json::json!("named"));
    }
}
