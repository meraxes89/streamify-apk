//! Port of `server/src/platform/profile.js` + `data-dir.js` + the boot env
//! handling from `bin/streamify-server.mjs`.

use std::env;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProfileName {
    Low,
    Balanced,
    High,
}

impl ProfileName {
    pub fn as_str(&self) -> &'static str {
        match self {
            ProfileName::Low => "low",
            ProfileName::Balanced => "balanced",
            ProfileName::High => "high",
        }
    }

    pub fn max_streams(&self) -> usize {
        match self {
            ProfileName::Low => 12,
            ProfileName::Balanced => 24,
            ProfileName::High => 48,
        }
    }

    pub fn metadata_lru_mb(&self) -> usize {
        match self {
            ProfileName::Low => 8,
            ProfileName::Balanced => 24,
            ProfileName::High => 64,
        }
    }

    pub fn disk_cache_mb(&self) -> u64 {
        match self {
            ProfileName::Low => 256,
            ProfileName::Balanced => 768,
            ProfileName::High => 1536,
        }
    }
}

/// Hardware profile (port of `resolveProfile()`).
#[derive(Debug, Clone)]
pub struct Profile {
    pub name: ProfileName,
    pub is_termux: bool,
    pub total_mem_mb: u64,
    pub cpu_count: usize,
}

impl Profile {
    pub fn resolve() -> Self {
        let is_termux = is_termux();
        let total_mem_mb = total_memory_mb();
        let cpu_count =
            std::thread::available_parallelism().map(|n| n.get()).unwrap_or(1);

        let requested = env::var("STREAMIFY_PROFILE")
            .unwrap_or_else(|_| "auto".to_string())
            .to_lowercase();

        let name = match requested.as_str() {
            "low" => ProfileName::Low,
            "balanced" => ProfileName::Balanced,
            "high" => ProfileName::High,
            _ => {
                // Auto profile selection
                if is_termux && total_mem_mb <= 3500 {
                    ProfileName::Low
                } else if total_mem_mb <= 4500 {
                    ProfileName::Balanced
                } else {
                    ProfileName::High
                }
            }
        };

        Profile {
            name,
            is_termux,
            total_mem_mb,
            cpu_count,
        }
    }
}

pub fn is_termux() -> bool {
    env::var("TERMUX_VERSION").is_ok()
        || env::var("PREFIX")
            .map(|p| p.contains("com.termux"))
            .unwrap_or(false)
}

/// Total system memory in MiB — reads /proc/meminfo on Unix, sysconf
/// fallback otherwise.
pub fn total_memory_mb() -> u64 {
    #[cfg(unix)]
    {
        if let Ok(meminfo) = std::fs::read_to_string("/proc/meminfo") {
            for line in meminfo.lines() {
                if let Some(rest) = line.strip_prefix("MemTotal:") {
                    if let Some(kib) = rest.trim().split_whitespace().next() {
                        if let Ok(kib) = kib.parse::<u64>() {
                            return kib / 1024;
                        }
                    }
                }
            }
        }
    }
    // Fallback: assume 8 GiB.
    8 * 1024
}

/// Available (free) memory in bytes.
pub fn free_memory_bytes() -> u64 {
    #[cfg(unix)]
    {
        if let Ok(meminfo) = std::fs::read_to_string("/proc/meminfo") {
            for line in meminfo.lines() {
                if let Some(rest) = line.strip_prefix("MemAvailable:") {
                    if let Some(kib) = rest.trim().split_whitespace().next() {
                        if let Ok(kib) = kib.parse::<u64>() {
                            return kib * 1024;
                        }
                    }
                }
            }
        }
    }
    4 * 1024 * 1024 * 1024
}

#[derive(Debug, Clone)]
pub struct DataDirs {
    pub root: PathBuf,
    pub streams: PathBuf,
    pub thumbs: PathBuf,
    pub metadata: PathBuf,
}

impl DataDirs {
    /// Port of `resolveDataDir()`.
    pub fn resolve() -> Self {
        let base: PathBuf = if let Ok(dir) = env::var("STREAMIFY_DATA_DIR") {
            let dir = PathBuf::from(dir);
            ensure_dir(&dir, true);
            dir
        } else {
            let home = env::var("HOME")
                .map(PathBuf::from)
                .unwrap_or_else(|_| PathBuf::from("."));
            let base = if is_termux() {
                home.join(".cache").join("streamify").join("server")
            } else if cfg!(target_os = "macos") {
                home.join("Library")
                    .join("Caches")
                    .join("Streamify")
                    .join("server")
            } else if cfg!(target_os = "windows") {
                let local_app_data = env::var("LOCALAPPDATA")
                    .map(PathBuf::from)
                    .unwrap_or_else(|_| home.join("AppData").join("Local"));
                local_app_data.join("Streamify").join("server")
            } else {
                // Linux / BSD / XDG
                let xdg_cache = env::var("XDG_CACHE_HOME")
                    .map(PathBuf::from)
                    .unwrap_or_else(|_| home.join(".cache"));
                xdg_cache.join("streamify").join("server")
            };
            ensure_dir(&base, true);
            base
        };

        let dirs = DataDirs {
            streams: base.join("streams"),
            thumbs: base.join("thumbs"),
            metadata: base.join("metadata"),
            root: base,
        };
        ensure_dir(&dirs.streams, false);
        ensure_dir(&dirs.thumbs, false);
        ensure_dir(&dirs.metadata, false);
        dirs
    }
}

fn ensure_dir(dir: &Path, private: bool) {
    if let Err(e) = std::fs::create_dir_all(dir) {
        if e.kind() != std::io::ErrorKind::AlreadyExists {
            eprintln!("[data-dir] Failed to create directory {}: {e}", dir.display());
            return;
        }
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mode = if private { 0o700 } else { 0o755 };
        let _ = std::fs::set_permissions(dir, std::fs::Permissions::from_mode(mode));
    }
}

/// Full server configuration assembled at boot.
#[derive(Debug, Clone)]
pub struct ServerConfig {
    pub host: String,
    pub port: u16,
    pub room_pin: Option<String>,
    pub trust_proxy: bool,
    pub log: bool,
    pub disable_auto_update: bool,
    /// Directory containing `bundles/`, `public/`, `pubkey.pem`, `.state/`.
    pub server_dir: PathBuf,
}

impl ServerConfig {
    pub fn from_env(server_dir: PathBuf) -> Self {
        let host = env::var("STREAMIFY_HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
        let port = env::var("STREAMIFY_PORT")
            .or_else(|_| env::var("PORT"))
            .ok()
            .and_then(|p| p.parse::<u16>().ok())
            .unwrap_or(3000);

        let room_pin = env::var("ROOM_PIN")
            .or_else(|_| env::var("STREAMIFY_PIN"))
            .map(|p| p.trim().to_string())
            .unwrap_or_default();
        let room_pin = if room_pin.is_empty() { None } else { Some(room_pin) };

        let trust_proxy = Self::tunnel_enabled() || env::var("STREAMIFY_TRUST_PROXY").as_deref() == Ok("1");

        ServerConfig {
            host,
            port,
            room_pin,
            trust_proxy,
            log: env::var("STREAMIFY_LOG").as_deref() == Ok("1"),
            disable_auto_update: env::var("STREAMIFY_DISABLE_AUTO_UPDATE").as_deref() == Ok("1"),
            server_dir,
        }
    }

    /// The tunnel is enabled by any of the tunnel env vars (port of the
    /// `tunnelEnabled` check in `bin/streamify-server.mjs`).
    pub fn tunnel_enabled() -> bool {
        env::var("STREAMIFY_TUNNEL").as_deref() == Ok("1")
            || env::var("CLOUDFLARE_TUNNEL").as_deref() == Ok("1")
            || env::var("CLOUDFLARE_TUNNEL_TOKEN").is_ok()
    }

    pub fn cloudflare_tunnel_token() -> Option<String> {
        env::var("CLOUDFLARE_TUNNEL_TOKEN").ok().filter(|t| !t.is_empty())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn profile_tables() {
        assert_eq!(ProfileName::Low.max_streams(), 12);
        assert_eq!(ProfileName::Low.disk_cache_mb(), 256);
        assert_eq!(ProfileName::Balanced.max_streams(), 24);
        assert_eq!(ProfileName::Balanced.disk_cache_mb(), 768);
        assert_eq!(ProfileName::High.max_streams(), 48);
        assert_eq!(ProfileName::High.disk_cache_mb(), 1536);
        assert_eq!(ProfileName::Low.metadata_lru_mb(), 8);
        assert_eq!(ProfileName::Balanced.metadata_lru_mb(), 24);
        assert_eq!(ProfileName::High.metadata_lru_mb(), 64);
    }
}
