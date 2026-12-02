//! Runtime configuration: hardware-tier profile + data-dir resolution.
//! 1:1 ports of `server/src/platform/{profile,data-dir}.js`.

use std::path::PathBuf;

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
}

#[derive(Debug, Clone)]
pub struct Profile {
    pub name: ProfileName,
    pub max_streams: usize,
    pub disk_cache_mb: u64,
    pub is_termux: bool,
    pub total_mem_mb: u64,
    pub cpu_count: usize,
}

pub fn is_termux() -> bool {
    if std::env::var("TERMUX_VERSION").map(|v| !v.is_empty()).unwrap_or(false) {
        return true;
    }
    std::env::var("PREFIX")
        .map(|p| p.contains("com.termux"))
        .unwrap_or(false)
}

/// Auto/low/balanced/high tier selection exactly like the Node resolver.
pub fn resolve_profile() -> Profile {
    let termux = is_termux();
    let total_mem_bytes = crate::util::system::total_memory_bytes();
    let total_mem_mb = total_mem_bytes / (1024 * 1024);
    let cpu_count = crate::util::system::cpu_count();

    let requested = std::env::var("STREAMIFY_PROFILE")
        .unwrap_or_else(|_| "auto".to_string())
        .to_lowercase();

    let name = match requested.as_str() {
        "low" => ProfileName::Low,
        "balanced" => ProfileName::Balanced,
        "high" => ProfileName::High,
        _ => {
            if termux && total_mem_mb <= 3500 {
                ProfileName::Low
            } else if total_mem_mb <= 4500 {
                ProfileName::Balanced
            } else {
                ProfileName::High
            }
        }
    };

    let (max_streams, disk_cache_mb) = match name {
        ProfileName::Low => (12, 256),
        ProfileName::Balanced => (24, 768),
        ProfileName::High => (48, 1536),
    };

    Profile {
        name,
        max_streams,
        disk_cache_mb,
        is_termux: termux,
        total_mem_mb,
        cpu_count,
    }
}

#[derive(Debug, Clone)]
pub struct DataDirs {
    pub root: PathBuf,
    pub streams: PathBuf,
    pub thumbs: PathBuf,
    pub metadata: PathBuf,
}

/// XDG/Termux/Platform-aware data dir resolution.
pub fn resolve_data_dir() -> DataDirs {
    if let Ok(dir) = std::env::var("STREAMIFY_DATA_DIR") {
        if !dir.is_empty() {
            let root = PathBuf::from(dir);
            return init_subdirs(root);
        }
    }

    let home = std::env::var("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("."));
    let base_dir = if is_termux() {
        home.join(".cache").join("streamify").join("server")
    } else if cfg!(target_os = "macos") {
        home.join("Library/Caches/Streamify/server")
    } else if cfg!(target_os = "windows") {
        let local_app_data = std::env::var("LOCALAPPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|_| home.join("AppData").join("Local"));
        local_app_data.join("Streamify").join("server")
    } else {
        // Linux / BSD / XDG
        let xdg_cache = std::env::var("XDG_CACHE_HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|_| home.join(".cache"));
        xdg_cache.join("streamify").join("server")
    };

    init_subdirs(base_dir)
}

fn init_subdirs(root: PathBuf) -> DataDirs {
    for dir in ["streams", "thumbs", "metadata"] {
        let _ = std::fs::create_dir_all(root.join(dir));
    }
    DataDirs {
        streams: root.join("streams"),
        thumbs: root.join("thumbs"),
        metadata: root.join("metadata"),
        root,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn profile_resolution_shape() {
        let profile = resolve_profile();
        assert!(matches!(
            profile.name,
            ProfileName::Low | ProfileName::Balanced | ProfileName::High
        ));
        assert!(profile.max_streams > 0);
        assert!(profile.disk_cache_mb > 0);
        assert!(profile.cpu_count >= 1);
    }

    #[test]
    fn data_dir_has_subdirs() {
        let dirs = resolve_data_dir();
        assert!(dirs.streams.exists());
        assert!(dirs.thumbs.exists());
        assert!(dirs.metadata.exists());
    }

    #[test]
    fn env_override_streamify_data_dir() {
        let tmp = tempfile::tempdir().unwrap();
        // SAFETY: single-threaded test mutation before any parallel reader.
        unsafe { std::env::set_var("STREAMIFY_DATA_DIR", tmp.path()) };
        let dirs = resolve_data_dir();
        assert_eq!(dirs.root, tmp.path());
        unsafe { std::env::remove_var("STREAMIFY_DATA_DIR") };
    }
}
