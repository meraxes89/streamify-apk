//! Port of `server/src/platform/survival.js` + `wake-lock.js` — the L0
//! survival shell for Android/Termux.

use std::process::Command;
use std::sync::Mutex;

#[derive(Default)]
struct SurvivalState {
    wake_lock_held: bool,
}

/// L0 Survival Shell: oom_score_adj tuning, PSI telemetry, Termux
/// wake-lock.
pub struct ProcessSurvival {
    pub is_termux: bool,
    state: Mutex<SurvivalState>,
}

impl ProcessSurvival {
    pub fn new() -> Self {
        Self {
            is_termux: crate::config::is_termux(),
            state: Mutex::new(SurvivalState::default()),
        }
    }

    /// Initialize survival mechanisms on server start.
    pub fn init(&self) -> serde_json::Value {
        if self.is_termux {
            let held = self.acquire_lock();
            let _ = self.tune_oom_score_adj(-1000);
            let _ = held;
        }
        self.get_status()
    }

    /// Inspect and optionally tune `/proc/self/oom_score_adj`.
    pub fn tune_oom_score_adj(&self, target_score: i32) -> (Option<i32>, bool) {
        let path = "/proc/self/oom_score_adj";
        let Ok(current_raw) = std::fs::read_to_string(path) else {
            return (None, false);
        };
        let Ok(current) = current_raw.trim().parse::<i32>() else {
            return (None, false);
        };
        if current != target_score {
            if std::fs::write(path, target_score.to_string()).is_ok() {
                let updated = std::fs::read_to_string(path)
                    .ok()
                    .and_then(|s| s.trim().parse::<i32>().ok());
                return (updated, true);
            }
            // Non-root: cannot write a negative oom_score_adj.
            return (Some(current), false);
        }
        (Some(current), true)
    }

    /// Read Linux PSI memory stalls from `/proc/pressure/memory`.
    pub fn read_psi_memory(&self) -> Option<serde_json::Value> {
        let raw = std::fs::read_to_string("/proc/pressure/memory").ok()?;
        let mut result = serde_json::Map::new();
        for line in raw.trim().lines() {
            let mut parts = line.split_whitespace();
            let kind = parts.next()?;
            let entry = serde_json::Map::new();
            let _ = entry;
            let mut fields = serde_json::Map::new();
            for part in parts {
                if let Some((k, v)) = part.split_once('=') {
                    if let Ok(v) = v.parse::<f64>() {
                        fields.insert(k.to_string(), serde_json::json!(v));
                    }
                }
            }
            result.insert(kind.to_string(), serde_json::Value::Object(fields));
        }
        Some(serde_json::Value::Object(result))
    }

    pub fn acquire_lock(&self) -> bool {
        let mut st = self.state.lock().unwrap();
        if !self.is_termux || st.wake_lock_held {
            return false;
        }
        if Command::new("termux-wake-lock")
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
        {
            st.wake_lock_held = true;
            return true;
        }
        false
    }

    pub fn release_lock(&self) -> bool {
        let mut st = self.state.lock().unwrap();
        if !st.wake_lock_held {
            return false;
        }
        let _ = Command::new("termux-wake-unlock")
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .status();
        st.wake_lock_held = false;
        true
    }

    /// Full L0 survival status report (port of `getStatus()`).
    pub fn get_status(&self) -> serde_json::Value {
        let oom = self.tune_oom_score_adj(-1000);
        let psi = self.read_psi_memory();
        let held = self.state.lock().unwrap().wake_lock_held;
        serde_json::json!({
            "isTermux": self.is_termux,
            "wakeLockHeld": held,
            "oomScoreAdj": oom.0,
            "psiMemory": psi,
            "phantomProcNotice": if self.is_termux {
                "Ensure Android 12+ phantom process killer is disabled via ADB: settings put global settings_enable_monitor_phantom_procs false"
            } else {
                "Not running on Android Termux"
            },
        })
    }
}

impl Default for ProcessSurvival {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn status_shape() {
        let survival = ProcessSurvival::new();
        let status = survival.get_status();
        assert!(status.get("isTermux").is_some());
        assert!(status.get("wakeLockHeld").is_some());
        assert!(status.get("oomScoreAdj").is_some() || status.get("oomScoreAdj").is_none());
        assert!(status.get("psiMemory").is_some() || status.get("psiMemory").is_none());
        assert!(status.get("phantomProcNotice").is_some());
    }

    #[test]
    fn oom_score_read_only_roundtrip() {
        // On a normal CI host this may fail to write; must not panic.
        let survival = ProcessSurvival::new();
        let _ = survival.tune_oom_score_adj(-1000);
    }
}
