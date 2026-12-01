//! Cloudflare Tunnel manager. 1:1 port of
//! `server/src/platform/cloudflare-tunnel.mjs`: quick (`*.trycloudflare.com`)
//! and named (token) tunnels, cloudflared binary discovery + download, URL
//! announcement, and the health status shape.

use std::io::{BufRead, BufReader};
use std::path::PathBuf;
use std::process::{Child, Stdio};
use std::sync::Mutex;

pub struct TunnelStatus {
    pub enabled: bool,
    pub status: String,
    pub url: Option<String>,
    pub mode: String,
    pub pid: Option<u32>,
    pub error: Option<String>,
}

impl TunnelStatus {
    pub fn to_value(&self) -> serde_json::Value {
        serde_json::json!({
            "enabled": self.enabled,
            "status": self.status,
            "url": self.url,
            "mode": self.mode,
            "pid": self.pid,
            "error": self.error,
        })
    }
}

pub struct CloudflareTunnel {
    port: u16,
    token: Option<String>,
    data_dir: PathBuf,
    state: Mutex<TunnelInner>,
}

struct TunnelInner {
    child: Option<Child>,
    status: String,
    url: Option<String>,
    error: Option<String>,
}

impl CloudflareTunnel {
    pub fn new(port: u16, token: Option<String>, data_dir: PathBuf) -> Arc<Self> {
        Arc::new(Self {
            port,
            token,
            data_dir,
            state: Mutex::new(TunnelInner {
                child: None,
                status: "disabled".to_string(),
                url: None,
                error: None,
            }),
        })
    }

    pub fn is_enabled(&self) -> bool {
        self.token.is_some()
            || std::env::var("STREAMIFY_TUNNEL").ok().as_deref() == Some("1")
            || std::env::var("CLOUDFLARE_TUNNEL").ok().as_deref() == Some("1")
    }

    /// Locate or download the `cloudflared` binary.
    async fn ensure_binary(&self) -> Result<PathBuf, String> {
        // 1. PATH lookup.
        if let Ok(path_var) = std::env::var("PATH") {
            for dir in path_var.split(':') {
                let candidate = PathBuf::from(dir).join("cloudflared");
                if candidate.exists() {
                    return Ok(candidate);
                }
            }
        }
        // 2. Local cache.
        let bin_dir = self.data_dir.join("bin");
        let target = bin_dir.join("cloudflared");
        if target.exists() {
            return Ok(target);
        }
        // 3. Download from GitHub releases.
        let (os, arch) = match (std::env::consts::OS, std::env::consts::ARCH) {
            ("linux", "x86_64") => ("linux", "amd64"),
            ("linux", "aarch64") => ("linux", "arm64"),
            ("linux", "arm") => ("linux", "arm"),
            ("macos", "x86_64") => ("darwin", "amd64"),
            ("macos", "aarch64") => ("darwin", "arm64"),
            ("windows", "x86_64") => ("windows", "amd64"),
            other => return Err(format!("unsupported platform: {:?}", other)),
        };
        let ext = if os == "windows" { ".exe" } else { "" };
        let url = format!(
            "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-{}-{}{}",
            os, arch, ext
        );
        let client = crate::platform::upstream_client();
        let res = client
            .get(&url)
            .timeout(std::time::Duration::from_secs(120))
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if !res.status().is_success() {
            return Err(format!(
                "cloudflared download failed: HTTP {}",
                res.status().as_u16()
            ));
        }
        let bytes = res.bytes().await.map_err(|e| e.to_string())?;
        let _ = std::fs::create_dir_all(&bin_dir);
        std::fs::write(&target, &bytes).map_err(|e| e.to_string())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&target, std::fs::Permissions::from_mode(0o755));
        }
        Ok(target)
    }

    /// Start the tunnel; resolves with the public URL (quick mode) or None
    /// (named mode).
    pub async fn start(self: &Arc<Self>) -> Result<Option<String>, String> {
        let binary = self.ensure_binary().await?;
        let mut cmd = std::process::Command::new(&binary);
        cmd.arg("tunnel")
            .arg("--no-autoupdate")
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        if let Some(token) = &self.token {
            // Named tunnel: token carries the credentials + routes.
            cmd.arg("run").arg("--token").arg(token);
        } else {
            // Quick tunnel: ephemeral *.trycloudflare.com URL.
            cmd.arg("--url").arg(format!("http://127.0.0.1:{}", self.port));
        }

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("failed to spawn cloudflared: {}", e))?;
        let pid = child.id();

        {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state.child = Some(child);
            state.status = "starting".to_string();
            state.error = None;
        }

        if self.token.is_some() {
            // Named mode: no URL to parse; mark connected.
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state.status = "connected".to_string();
            return Ok(None);
        }

        // Quick mode: parse the trycloudflare URL from stdout/stderr.
        let stdout = {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state
                .child
                .as_mut()
                .and_then(|c| c.stdout.take())
        };
        let stderr = {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state
                .child
                .as_mut()
                .and_then(|c| c.stderr.take())
        };

        let this = self.clone();
        let reader_task = tokio::task::spawn(async move {
            let re = regex::Regex::new(r"https://[a-z0-9-]+\.trycloudflare\.com").unwrap();
            let found: Arc<std::sync::Mutex<Option<String>>> =
                Arc::new(std::sync::Mutex::new(None));
            let mut handles = Vec::new();
            let mut readers: Vec<Box<dyn std::io::Read + Send>> = Vec::new();
            if let Some(o) = stdout {
                readers.push(Box::new(o));
            }
            if let Some(e) = stderr {
                readers.push(Box::new(e));
            }
            for stream in readers {
                let re = re.clone();
                let found = found.clone();
                let this = this.clone();
                handles.push(tokio::task::spawn_blocking(move || {
                    let reader = BufReader::new(stream);
                    for line in reader.lines().map_while(|l| l.ok()) {
                        if let Some(m) = re.find(&line) {
                            let url = m.as_str().to_string();
                            let mut guard = found.lock().unwrap_or_else(|e| e.into_inner());
                            if guard.is_none() {
                                *guard = Some(url.clone());
                                let mut state =
                                    this.state.lock().unwrap_or_else(|e| e.into_inner());
                                state.status = "connected".to_string();
                                state.url = Some(url);
                            }
                            break;
                        }
                    }
                }));
            }
            for h in handles {
                let _ = h.await;
            }
        });
        let _ = reader_task;

        // Wait up to 30 s for the URL to appear.
        for _ in 0..60 {
            {
                let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                if state.url.is_some() {
                    return Ok(state.url.clone());
                }
            }
            tokio::time::sleep(std::time::Duration::from_millis(500)).await;
        }

        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        state.status = "error".to_string();
        state.error = Some("trycloudflare URL not observed within 30s".to_string());
        Err("trycloudflare URL not observed within 30s".to_string())
    }

    pub fn stop(&self) {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(mut child) = state.child.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
        state.status = "disabled".to_string();
        state.url = None;
    }

    /// Health and telemetry snapshot.
    pub fn get_status(&self) -> TunnelStatus {
        let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        TunnelStatus {
            enabled: self.is_enabled(),
            status: state.status.clone(),
            url: state.url.clone(),
            mode: if self.token.is_some() {
                "named".to_string()
            } else {
                "quick".to_string()
            },
            pid: state.child.as_ref().map(|c| c.id()),
            error: state.error.clone(),
        }
    }
}

use std::sync::Arc;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn disabled_status_shape() {
        let tunnel = CloudflareTunnel::new(3000, None, std::env::temp_dir());
        let status = tunnel.get_status();
        let v = status.to_value();
        assert_eq!(v["enabled"], serde_json::json!(false));
        assert_eq!(v["status"], serde_json::json!("disabled"));
        assert_eq!(v["url"], serde_json::Value::Null);
        assert_eq!(v["mode"], serde_json::json!("quick"));
        assert_eq!(v["pid"], serde_json::Value::Null);
        assert_eq!(v["error"], serde_json::Value::Null);
    }

    #[test]
    fn named_mode_detected() {
        let tunnel = CloudflareTunnel::new(3000, Some("token".into()), std::env::temp_dir());
        let v = tunnel.get_status().to_value();
        assert_eq!(v["mode"], serde_json::json!("named"));
        assert!(tunnel.is_enabled());
    }
}
