//! Port of `server/src/platform/tier/*` — elastic tiering: hardware
//! probe, classification, sizing, and the 1 Hz runtime governor.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const MIB: u64 = 1024 * 1024;
const GIB: u64 = 1024 * 1024 * 1024;

pub const SLOT_SIZE_BYTES: u64 = 64 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Tier {
    Micro,
    Balanced,
    Workstation,
}

impl Tier {
    pub fn as_str(&self) -> &'static str {
        match self {
            Tier::Micro => "Micro",
            Tier::Balanced => "Balanced",
            Tier::Workstation => "Workstation",
        }
    }
}

/// Stage 1: hardware & constraint probe (port of `probe.js`).
#[derive(Debug, Clone)]
pub struct ProbeResult {
    pub effective_mem: u64,
    pub avail_mem: u64,
    pub total_mem: u64,
    pub free_mem: u64,
    pub cgroup_limit: Option<u64>,
    pub parallelism: usize,
    pub is_android: bool,
    pub disk_class: &'static str,
    pub platform: &'static str,
}

pub fn probe() -> ProbeResult {
    let is_android = cfg!(target_os = "android") || crate::config::is_termux();
    let total_mem = crate::util::system::total_memory_bytes();
    let free_mem = crate::util::system::free_memory_bytes();
    let cgroup = read_cgroup_memory();
    let effective_mem = match cgroup {
        Some(limit) if total_mem == 0 || limit < total_mem => limit,
        _ => total_mem,
    };
    let parallelism = crate::util::system::cpu_count().max(1);

    ProbeResult {
        effective_mem,
        avail_mem: free_mem,
        total_mem,
        free_mem,
        cgroup_limit: cgroup,
        parallelism,
        is_android,
        disk_class: probe_disk_class(is_android),
        platform: std::env::consts::OS,
    }
}

/// Read cgroup v1/v2 memory limit if present.
fn read_cgroup_memory() -> Option<u64> {
    // cgroup v2
    if let Ok(max_raw) = std::fs::read_to_string("/sys/fs/cgroup/memory.max") {
        let max_raw = max_raw.trim();
        if max_raw != "max" {
            if let Ok(max_bytes) = max_raw.parse::<u64>() {
                if max_bytes > 0 {
                    return Some(max_bytes);
                }
            }
        }
    }
    // cgroup v1
    if let Ok(max_raw) = std::fs::read_to_string("/sys/fs/cgroup/memory/memory.limit_in_bytes") {
        if let Ok(max_bytes) = max_raw.trim().parse::<u64>() {
            // Huge 64-bit sentinel means "no limit".
            if max_bytes < 0x7FFF_FFFF_0000_0000 {
                return Some(max_bytes);
            }
        }
    }
    None
}

fn probe_disk_class(is_android: bool) -> &'static str {
    if is_android {
        return "flash";
    }
    if cfg!(target_os = "linux") {
        if let Ok(devices) = std::fs::read_dir("/sys/block") {
            for dev in devices.flatten() {
                let name = dev.file_name().to_string_lossy().to_string();
                if name.starts_with("nvme") {
                    return "nvme";
                }
                let rot_path = format!("/sys/block/{name}/queue/rotational");
                if let Ok(rot) = std::fs::read_to_string(&rot_path) {
                    match rot.trim() {
                        "0" => return "ssd",
                        "1" => return "hdd",
                        _ => {}
                    }
                }
            }
        }
    }
    "ssd"
}

/// Stage 2: classification (port of `classify.js`).
pub fn classify(p: &ProbeResult) -> (Tier, String) {
    // Rule 1: Micro
    if p.effective_mem <= 3 * GIB
        || p.parallelism <= 2
        || (p.is_android && p.avail_mem <= 3 * GIB / 2)
    {
        let reason = if p.parallelism <= 2 {
            format!("parallelism ({}) <= 2", p.parallelism)
        } else if p.is_android && p.avail_mem <= 3 * GIB / 2 {
            "Android with availMem <= 1.5GB".to_string()
        } else {
            "effectiveMem <= 3GB".to_string()
        };
        return (Tier::Micro, reason);
    }

    // Rule 2: Android capped at Balanced.
    if p.is_android {
        return (
            Tier::Balanced,
            "Android capped at Balanced tier to preserve flash wear and prevent lmkd thrashing"
                .to_string(),
        );
    }

    // Rule 3: Balanced vs Workstation.
    if p.effective_mem <= 8 * GIB {
        return (Tier::Balanced, "effectiveMem <= 8GB".to_string());
    }

    (
        Tier::Workstation,
        format!(
            "Workstation: effectiveMem > 8GB ({:.1} GB) and non-Android",
            p.effective_mem as f64 / GIB as f64
        ),
    )
}

/// Stage 3: sizing (port of `size.js`).
#[derive(Debug, Clone)]
pub struct TierConfig {
    pub tier: Tier,
    pub reason: String,
    pub probe: ProbeResult,
    pub buffer_pool: BufferPoolConfig,
    pub workers: WorkerConfig,
    pub storage: StorageConfig,
    pub network_pacing_policy: &'static str,
}

#[derive(Debug, Clone)]
pub struct BufferPoolConfig {
    pub slot_size_bytes: u64,
    pub min_slots: usize,
    pub max_slots: usize,
}

impl BufferPoolConfig {
    /// `clamp(16, activeStreams * 4 + 8, tierMax)`
    pub fn compute_slots(&self, active_streams: usize) -> usize {
        (active_streams * 4 + 8).clamp(self.min_slots, self.max_slots)
    }
}

#[derive(Debug, Clone)]
pub struct WorkerConfig {
    pub max_workers: usize,
    pub idle_teardown_seconds: u64,
}

#[derive(Debug, Clone)]
pub struct StorageConfig {
    pub tier_cap_mb: u64,
    pub effective_disk_cache_bytes: u64,
    pub readahead_bytes: u64,
    pub disk_class: &'static str,
}

pub fn size(tier: Tier, reason: String, p: &ProbeResult) -> TierConfig {
    let parallelism = p.parallelism.max(1);

    let (
        max_buffer_slots,
        min_buffer_slots,
        max_workers,
        idle_teardown,
        tier_disk_cap_mb,
        readahead,
        pacing,
    ) = match tier {
        Tier::Micro => (
            32usize,
            16usize,
            parallelism.saturating_sub(1).clamp(1, 2),
            10u64,
            256u64,
            128 * 1024u64,
            "aggressive",
        ),
        Tier::Balanced => (
            64,
            16,
            parallelism.saturating_sub(1).clamp(1, 4),
            30,
            1024,
            512 * 1024,
            "standard",
        ),
        Tier::Workstation => (
            256,
            32,
            parallelism.saturating_sub(1).clamp(1, 8),
            300,
            4096,
            2 * 1024 * 1024,
            "off",
        ),
    };

    TierConfig {
        tier,
        reason,
        probe: p.clone(),
        buffer_pool: BufferPoolConfig {
            slot_size_bytes: SLOT_SIZE_BYTES,
            min_slots: min_buffer_slots,
            max_slots: max_buffer_slots,
        },
        workers: WorkerConfig {
            max_workers,
            idle_teardown_seconds: idle_teardown,
        },
        storage: StorageConfig {
            tier_cap_mb: tier_disk_cap_mb,
            effective_disk_cache_bytes: tier_disk_cap_mb * MIB,
            readahead_bytes: readahead,
            disk_class: p.disk_class,
        },
        network_pacing_policy: pacing,
    }
}

/// Convenience helper (port of `getTierConfig()`).
pub fn get_tier_config() -> TierConfig {
    let p = probe();
    let (tier, reason) = classify(&p);
    size(tier, reason, &p)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PressureLevel {
    Normal,
    Warn,
    Critical,
}

impl PressureLevel {
    pub fn as_str(&self) -> &'static str {
        match self {
            PressureLevel::Normal => "normal",
            PressureLevel::Warn => "warn",
            PressureLevel::Critical => "critical",
        }
    }
}

/// Port of the Linux memory adapter `sample()` (PSI + free-ratio levels).
pub fn sample_memory_pressure() -> (PressureLevel, f64) {
    let psi_some = read_psi_some_avg10().unwrap_or(0.0);
    let total = crate::util::system::total_memory_bytes() as f64;
    let free = crate::util::system::free_memory_bytes() as f64;
    let free_ratio = if total > 0.0 { free / total } else { 1.0 };

    let level = if psi_some >= 25.0 || free_ratio < 0.10 {
        PressureLevel::Critical
    } else if psi_some >= 10.0 || free_ratio < 0.20 {
        PressureLevel::Warn
    } else {
        PressureLevel::Normal
    };
    (level, psi_some)
}

fn read_psi_some_avg10() -> Option<f64> {
    let content = std::fs::read_to_string("/proc/pressure/memory").ok()?;
    for line in content.lines() {
        if let Some(rest) = line.strip_prefix("some ") {
            for part in rest.split_whitespace() {
                if let Some(v) = part.strip_prefix("avg10=") {
                    return v.parse::<f64>().ok();
                }
            }
        }
    }
    None
}

#[derive(Default)]
struct GovMetrics {
    warn_transitions: u64,
    critical_transitions: u64,
    recoveries: u64,
    ticks: u64,
}

/// Stage 3 runtime: the 1 Hz feedback governor (port of `governor.js`).
pub struct TierGovernor {
    tier_config: TierConfig,
    hysteresis_ms: u64,
    state: Mutex<GovState>,
    running: AtomicBool,
}

struct GovState {
    pressure: PressureLevel,
    active_streams: usize,
    last_pressure_event: Instant,
    prefetch_paused: bool,
    disk_cache_scale: f64,
    pacing_level: &'static str,
    current_buffer_slots: usize,
    metrics: GovMetrics,
}

impl TierGovernor {
    pub fn new(tier_config: TierConfig) -> Arc<Self> {
        let initial_slots = tier_config.buffer_pool.compute_slots(0);
        let pacing = tier_config.network_pacing_policy;
        Arc::new(Self {
            tier_config,
            hysteresis_ms: 30_000,
            state: Mutex::new(GovState {
                pressure: PressureLevel::Normal,
                active_streams: 0,
                last_pressure_event: Instant::now(),
                prefetch_paused: false,
                disk_cache_scale: 1.0,
                pacing_level: pacing,
                current_buffer_slots: initial_slots,
                metrics: GovMetrics::default(),
            }),
            running: AtomicBool::new(false),
        })
    }

    /// Start the 1 Hz feedback controller loop.
    pub fn start_task(self: &Arc<Self>) {
        if self.running.swap(true, Ordering::SeqCst) {
            return;
        }
        let Ok(handle) = tokio::runtime::Handle::try_current() else {
            self.running.store(false, Ordering::SeqCst);
            return;
        };
        let gov = self.clone();
        handle.spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_secs(1));
            loop {
                interval.tick().await;
                if !gov.running.load(Ordering::SeqCst) {
                    break;
                }
                gov.tick();
            }
        });
    }

    /// Notify the governor that the active stream count changed.
    pub fn set_active_streams(&self, count: usize) {
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.active_streams = count;
        if st.pressure == PressureLevel::Critical {
            st.current_buffer_slots = self.tier_config.buffer_pool.min_slots;
            return;
        }
        st.current_buffer_slots = self.tier_config.buffer_pool.compute_slots(count);
    }

    /// Core 1 Hz feedback tick.
    pub fn tick(&self) {
        let (level, _psi) = sample_memory_pressure();
        self.apply_pressure(level);
    }

    fn apply_pressure(&self, level: PressureLevel) {
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.metrics.ticks += 1;

        match level {
            PressureLevel::Critical => {
                st.last_pressure_event = Instant::now();
                if st.pressure != PressureLevel::Critical {
                    st.pressure = PressureLevel::Critical;
                    st.metrics.critical_transitions += 1;
                    st.current_buffer_slots = self.tier_config.buffer_pool.min_slots;
                    st.prefetch_paused = true;
                    st.disk_cache_scale = 0.5;
                    st.pacing_level = "aggressive";
                }
            }
            PressureLevel::Warn => {
                st.last_pressure_event = Instant::now();
                if st.pressure != PressureLevel::Warn {
                    st.pressure = PressureLevel::Warn;
                    st.metrics.warn_transitions += 1;
                    st.prefetch_paused = true;
                    st.disk_cache_scale = 0.75;
                    st.pacing_level = match st.pacing_level {
                        "off" => "standard",
                        _ => "aggressive",
                    };
                }
            }
            PressureLevel::Normal => {
                if st.pressure != PressureLevel::Normal {
                    let elapsed = st.last_pressure_event.elapsed().as_millis() as u64;
                    if elapsed >= self.hysteresis_ms {
                        st.pressure = PressureLevel::Normal;
                        st.metrics.recoveries += 1;
                        st.prefetch_paused = false;
                        st.disk_cache_scale = 1.0;
                        st.pacing_level = self.tier_config.network_pacing_policy;
                        st.current_buffer_slots = self
                            .tier_config
                            .buffer_pool
                            .compute_slots(st.active_streams);
                    }
                }
            }
        }
    }

    /// Port of `getStatus()`.
    pub fn get_status(&self) -> serde_json::Value {
        let st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let elapsed = st.last_pressure_event.elapsed().as_millis() as u64;
        let in_hysteresis =
            st.pressure != PressureLevel::Normal && elapsed < self.hysteresis_ms;
        let effective_disk_cache_bytes =
            (self.tier_config.storage.effective_disk_cache_bytes as f64 * st.disk_cache_scale)
                as u64;
        serde_json::json!({
            "tier": self.tier_config.tier.as_str(),
            "state": st.pressure.as_str(),
            "activeStreams": st.active_streams,
            "currentBufferSlots": st.current_buffer_slots,
            "prefetchPaused": st.prefetch_paused,
            "diskCacheScale": st.disk_cache_scale,
            "effectiveDiskCacheBytes": effective_disk_cache_bytes,
            "pacingLevel": st.pacing_level,
            "inHysteresis": in_hysteresis,
            "hysteresisRemainingMs": if in_hysteresis { self.hysteresis_ms - elapsed } else { 0 },
            "metrics": {
                "warnTransitions": st.metrics.warn_transitions,
                "criticalTransitions": st.metrics.critical_transitions,
                "recoveries": st.metrics.recoveries,
                "ticks": st.metrics.ticks,
            }
        })
    }

    pub fn stop(&self) {
        self.running.store(false, Ordering::SeqCst);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classify_micro_rules() {
        let p = ProbeResult {
            effective_mem: 2 * GIB,
            avail_mem: 4 * GIB,
            total_mem: 8 * GIB,
            free_mem: 4 * GIB,
            cgroup_limit: Some(2 * GIB),
            parallelism: 8,
            is_android: false,
            disk_class: "ssd",
            platform: "linux",
        };
        let (tier, reason) = classify(&p);
        assert_eq!(tier, Tier::Micro);
        assert_eq!(reason, "effectiveMem <= 3GB");
    }

    #[test]
    fn classify_balanced_and_workstation() {
        let mut p = ProbeResult {
            effective_mem: 6 * GIB,
            avail_mem: 3 * GIB,
            total_mem: 6 * GIB,
            free_mem: 3 * GIB,
            cgroup_limit: None,
            parallelism: 8,
            is_android: false,
            disk_class: "ssd",
            platform: "linux",
        };
        assert_eq!(classify(&p).0, Tier::Balanced);
        p.effective_mem = 16 * GIB;
        assert_eq!(classify(&p).0, Tier::Workstation);
        // Android caps at Balanced.
        p.is_android = true;
        assert_eq!(classify(&p).0, Tier::Balanced);
    }

    #[test]
    fn low_parallelism_is_micro() {
        let p = ProbeResult {
            effective_mem: 32 * GIB,
            avail_mem: 16 * GIB,
            total_mem: 32 * GIB,
            free_mem: 16 * GIB,
            cgroup_limit: None,
            parallelism: 1,
            is_android: false,
            disk_class: "nvme",
            platform: "linux",
        };
        assert_eq!(classify(&p).0, Tier::Micro);
    }

    #[test]
    fn compute_buffer_slots_formula() {
        let cfg = BufferPoolConfig {
            slot_size_bytes: SLOT_SIZE_BYTES,
            min_slots: 16,
            max_slots: 64,
        };
        assert_eq!(cfg.compute_slots(0), 16);
        assert_eq!(cfg.compute_slots(1), 16);
        assert_eq!(cfg.compute_slots(4), 24);
        assert_eq!(cfg.compute_slots(14), 64);
    }

    #[test]
    fn governor_pressure_transitions_and_status_shape() {
        let gov = TierGovernor::new(get_tier_config());
        gov.set_active_streams(3);
        gov.apply_pressure(PressureLevel::Warn);
        let status = gov.get_status();
        assert_eq!(status["state"], "warn");
        assert_eq!(status["prefetchPaused"], true);
        assert_eq!(status["diskCacheScale"], 0.75);
        assert_eq!(status["activeStreams"], 3);
        assert_eq!(status["metrics"]["warnTransitions"], 1);

        gov.apply_pressure(PressureLevel::Critical);
        let status = gov.get_status();
        assert_eq!(status["state"], "critical");
        assert_eq!(status["diskCacheScale"], 0.5);
        assert_eq!(status["pacingLevel"], "aggressive");
        assert_eq!(status["metrics"]["criticalTransitions"], 1);
    }
}
