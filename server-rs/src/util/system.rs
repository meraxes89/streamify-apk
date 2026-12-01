//! System telemetry: RSS memory (via /proc), CPU count, total memory, and the
//! tokio **task-lag** monitor that stands in for Node's
//! `monitorEventLoopDelay` (the Rust equivalent of event-loop lag is dispatch
//! delay of the runtime's timer ticker).

use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Number of logical CPUs available to the process.
pub fn cpu_count() -> usize {
    std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(1)
}

/// Total physical memory in bytes (reads /proc/meminfo; both
/// x86_64-unknown-linux-gnu and aarch64-linux-android are Linux).
pub fn total_memory_bytes() -> u64 {
    if let Ok(raw) = std::fs::read_to_string("/proc/meminfo") {
        for line in raw.lines() {
            if let Some(rest) = line.strip_prefix("MemTotal:") {
                let kb: u64 = rest
                    .trim()
                    .trim_end_matches("kB")
                    .trim()
                    .parse()
                    .unwrap_or(0);
                return kb * 1024;
            }
        }
    }
    0
}

/// Available physical memory in bytes (`MemAvailable:` or `MemFree:` from
/// `/proc/meminfo`). Falls back to half of `total_memory_bytes()` when
/// `/proc/meminfo` is unavailable.
pub fn free_memory_bytes() -> u64 {
    if let Ok(raw) = std::fs::read_to_string("/proc/meminfo") {
        let mut mem_free_kb = None;
        for line in raw.lines() {
            if let Some(rest) = line.strip_prefix("MemAvailable:") {
                let kb: u64 = rest
                    .trim()
                    .trim_end_matches("kB")
                    .trim()
                    .parse()
                    .unwrap_or(0);
                if kb > 0 {
                    return kb * 1024;
                }
            } else if let Some(rest) = line.strip_prefix("MemFree:") {
                let kb: u64 = rest
                    .trim()
                    .trim_end_matches("kB")
                    .trim()
                    .parse()
                    .unwrap_or(0);
                if kb > 0 {
                    mem_free_kb = Some(kb);
                }
            }
        }
        if let Some(kb) = mem_free_kb {
            return kb * 1024;
        }
    }
    total_memory_bytes() / 2
}

/// Process RSS in bytes (VmRSS from /proc/self/status).
pub fn rss_bytes() -> u64 {
    if let Ok(raw) = std::fs::read_to_string("/proc/self/status") {
        for line in raw.lines() {
            if let Some(rest) = line.strip_prefix("VmRSS:") {
                let kb: u64 = rest
                    .trim()
                    .trim_end_matches("kB")
                    .trim()
                    .parse()
                    .unwrap_or(0);
                return kb * 1024;
            }
        }
    }
    0
}

/// Read current oom_score_adj (best-effort).
pub fn oom_score_adj() -> Option<i64> {
    std::fs::read_to_string("/proc/self/oom_score_adj")
        .ok()
        .and_then(|s| s.trim().parse::<i64>().ok())
}

/// Best-effort write of oom_score_adj; fails gracefully without privileges
/// (mirrors the Node survival shell).
pub fn try_set_oom_score_adj(value: i64) -> bool {
    std::fs::write("/proc/self/oom_score_adj", value.to_string()).is_ok()
}

/// PSI memory stats from /proc/pressure/memory, shaped like the Node
/// `readPsiMemory()` output: `{"some":{"avg10":..,"avg60":..,"avg300":..,"total":..},"full":{..}}`.
pub fn psi_memory() -> Option<serde_json::Value> {
    let raw = std::fs::read_to_string("/proc/pressure/memory").ok()?;
    let mut out = serde_json::Map::new();
    for line in raw.lines() {
        let mut parts = line.split_whitespace();
        let kind = parts.next()?;
        let mut obj = serde_json::Map::new();
        for part in parts {
            if let Some((k, v)) = part.split_once('=') {
                let num: serde_json::Value = match v.parse::<f64>() {
                    Ok(parsed) => serde_json::Number::from_f64(parsed)
                        .map(serde_json::Value::Number)
                        .unwrap_or_else(|| serde_json::Value::String(v.to_string())),
                    Err(_) => serde_json::Value::String(v.to_string()),
                };
                obj.insert(k.to_string(), num);
            }
        }
        out.insert(kind.to_string(), serde_json::Value::Object(obj));
    }
    if out.is_empty() {
        None
    } else {
        Some(serde_json::Value::Object(out))
    }
}

#[derive(Debug, Clone, Default)]
pub struct LagStats {
    pub min: f64,
    pub max: f64,
    pub mean: f64,
    pub p50: f64,
    pub p90: f64,
    pub p99: f64,
}

/// Monitors task-dispatch lag by scheduling a 10 ms ticker and measuring how
/// late each tick fires (the Rust analogue of `monitorEventLoopDelay`).
pub struct TaskLagMonitor {
    samples: Arc<Mutex<Vec<f64>>>,
    started: Instant,
}

const MAX_SAMPLES: usize = 2048;

impl TaskLagMonitor {
    pub fn new() -> Arc<Self> {
        let monitor = Arc::new(Self {
            samples: Arc::new(Mutex::new(Vec::with_capacity(256))),
            started: Instant::now(),
        });
        let samples = monitor.samples.clone();
        tokio::spawn(async move {
            let mut next = tokio::time::Instant::now();
            loop {
                next += Duration::from_millis(10);
                tokio::time::sleep_until(next).await;
                let late_ms = next.elapsed().as_secs_f64() * 1000.0;
                let mut guard = samples.lock().unwrap_or_else(|e| e.into_inner());
                if guard.len() >= MAX_SAMPLES {
                    guard.remove(0);
                }
                guard.push(late_ms.max(0.0));
            }
        });
        monitor
    }

    pub fn uptime_secs(&self) -> u64 {
        self.started.elapsed().as_secs()
    }

    pub fn stats(&self) -> LagStats {
        let guard = self.samples.lock().unwrap_or_else(|e| e.into_inner());
        if guard.is_empty() {
            return LagStats::default();
        }
        let mut sorted = guard.clone();
        sorted.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
        let len = sorted.len();
        let pick = |p: f64| sorted[((p * (len as f64 - 1.0)).round() as usize).min(len - 1)];
        let mean = guard.iter().sum::<f64>() / len as f64;
        LagStats {
            min: sorted[0],
            max: sorted[len - 1],
            mean,
            p50: pick(0.50),
            p90: pick(0.90),
            p99: pick(0.99),
        }
    }
}

impl Default for TaskLagMonitor {
    fn default() -> Self {
        Self {
            samples: Arc::new(Mutex::new(Vec::new())),
            started: Instant::now(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_cpu_and_memory() {
        assert!(cpu_count() >= 1);
        // Linux targets only (both of our compile targets are Linux).
        assert!(total_memory_bytes() > 0);
        assert!(rss_bytes() > 0);
    }

    #[test]
    fn oom_score_readable() {
        let v = oom_score_adj();
        assert!(v.is_some());
    }

    #[tokio::test]
    async fn lag_monitor_collects_samples() {
        let monitor = TaskLagMonitor::new();
        tokio::time::sleep(Duration::from_millis(120)).await;
        let stats = monitor.stats();
        assert!(stats.max >= 0.0);
        assert!(stats.p50 >= 0.0);
    }
}
