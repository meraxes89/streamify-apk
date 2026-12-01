//! Port of `server/src/slices/room/clock-sync.js` — high-precision
//! monotonic clock sync math.

/// Responds to a client sync ping with monotonic server timestamps.
///
/// Node uses `process.hrtime.bigint()`; this port uses nanoseconds since
/// process start (same arbitrary-origin monotonic base).
pub fn handle_ping(client_time_ms: f64) -> serde_json::Value {
    let t2_ns = crate::util::hrtime_ns_now() as f64;
    let t3_ns = crate::util::hrtime_ns_now() as f64;
    serde_json::json!({
        "type": "sync_pong",
        "clientTimeMs": client_time_ms,
        "serverRecvMs": t2_ns / 1e6,
        "serverSendMs": t3_ns / 1e6,
    })
}

/// Client-side reference math: offset and RTT from 4 timestamps.
pub fn calculate_offset(t1: f64, t2: f64, t3: f64, t4: f64) -> (f64, f64) {
    let offset_ms = ((t2 - t1) + (t3 - t4)) / 2.0;
    let rtt_ms = ((t4 - t1) - (t3 - t2)).max(0.0);
    (offset_ms, rtt_ms)
}

/// Sample record for the minimum-RTT sliding filter.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SyncSample {
    pub offset_ms: f64,
    pub rtt_ms: f64,
    pub t: Option<f64>,
}

/// Minimum-RTT sliding filter & skew linear regression (comm15.md
/// Option 1): selects the lowest-RTT 20% of the window, computes the
/// authoritative offset and the clock drift (skew in ppm).
pub fn filter_samples(
    samples: &[SyncSample],
    window_size: usize,
    top_fraction: f64,
) -> FilterResult {
    if samples.is_empty() {
        return FilterResult::default();
    }
    // The last `window_size` samples (sliding window).
    let start = window_len_start(samples.len(), window_size);
    let window: Vec<SyncSample> = samples[start..].to_vec();

    // Sort by RTT ascending (minimum-RTT selects symmetric packets).
    let mut sorted = window.clone();
    sorted.sort_by(|a, b| a.rtt_ms.partial_cmp(&b.rtt_ms).unwrap_or(std::cmp::Ordering::Equal));
    let count = (((sorted.len() as f64) * top_fraction).floor() as usize).max(1);
    let best: Vec<SyncSample> = sorted.iter().take(count).cloned().collect();

    let sum_offset: f64 = best.iter().map(|s| s.offset_ms).sum();
    let filtered_offset_ms = round4(sum_offset / best.len() as f64);
    let min_rtt_ms = round4(best.first().map(|s| s.rtt_ms).unwrap_or(0.0));

    // Linear regression on offset vs time across the window.
    let mut skew_ppm = 0.0f64;
    if window.len() >= 4 {
        let n = window.len() as f64;
        let base_t = window[0].t.unwrap_or(0.0);
        let mut sum_t = 0.0;
        let mut sum_y = 0.0;
        let mut sum_ty = 0.0;
        let mut sum_tt = 0.0;
        for (i, s) in window.iter().enumerate() {
            let t_sec = (s.t.unwrap_or(i as f64 * 1000.0) - base_t) / 1000.0;
            let y_ms = s.offset_ms;
            sum_t += t_sec;
            sum_y += y_ms;
            sum_ty += t_sec * y_ms;
            sum_tt += t_sec * t_sec;
        }
        let denominator = n * sum_tt - sum_t * sum_t;
        if denominator.abs() > 1e-6 {
            let slope_ms_per_sec = (n * sum_ty - sum_t * sum_y) / denominator;
            // 1 ms/sec drift = 1,000 ppm.
            skew_ppm = round2(slope_ms_per_sec * 1000.0);
        }
    }

    FilterResult {
        filtered_offset_ms,
        min_rtt_ms,
        skew_ppm,
    }
}

fn window_len_start(len: usize, window_size: usize) -> usize {
    len.saturating_sub(window_size)
}

#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct FilterResult {
    pub filtered_offset_ms: f64,
    pub min_rtt_ms: f64,
    pub skew_ppm: f64,
}

/// PI clock servo simulator / reference math (comm15.md Option 1):
/// rate correction in ppm clamped to ±100 ppm with deadband and slew
/// limiting.
pub struct ServoState {
    pub integral: f64,
    pub prev_ppm: f64,
}

impl Default for ServoState {
    fn default() -> Self {
        Self {
            integral: 0.0,
            prev_ppm: 0.0,
        }
    }
}

pub fn compute_servo_rate(
    state: &mut ServoState,
    err_ms: f64,
    kp: f64,
    ki: f64,
    deadband_ms: f64,
    max_slew_ppm: f64,
) -> (f64, f64) {
    let mut err_ms = err_ms;
    if err_ms.abs() <= deadband_ms {
        err_ms = 0.0;
    }

    state.integral += err_ms;
    // Anti-windup.
    state.integral = state.integral.clamp(-500.0, 500.0);

    let mut raw_ppm = kp * err_ms + ki * state.integral;
    // Clamp to ±100 ppm (~0.17 cents, pitch-imperceptible).
    raw_ppm = raw_ppm.clamp(-100.0, 100.0);

    // Slew rate limiter to prevent zipper noise.
    let prev_ppm = state.prev_ppm;
    let mut clamped_ppm = raw_ppm;
    if clamped_ppm - prev_ppm > max_slew_ppm {
        clamped_ppm = prev_ppm + max_slew_ppm;
    } else if prev_ppm - clamped_ppm > max_slew_ppm {
        clamped_ppm = prev_ppm - max_slew_ppm;
    }

    state.prev_ppm = clamped_ppm;
    let read_rate = 1.0 + clamped_ppm * 1e-6;
    (round2(clamped_ppm), round8(read_rate))
}

fn round4(v: f64) -> f64 {
    (v * 10_000.0).round() / 10_000.0
}

fn round2(v: f64) -> f64 {
    (v * 100.0).round() / 100.0
}

fn round8(v: f64) -> f64 {
    (v * 100_000_000.0).round() / 100_000_000.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sync_pong_shape() {
        let pong = handle_ping(1000.0);
        assert_eq!(pong["type"], serde_json::json!("sync_pong"));
        assert_eq!(pong["clientTimeMs"], serde_json::json!(1000.0));
        assert!(pong["serverRecvMs"].as_f64().unwrap() > 0.0);
        assert!(pong["serverSendMs"].as_f64().unwrap() >= pong["serverRecvMs"].as_f64().unwrap());
    }

    #[test]
    fn offset_and_rtt_math() {
        let (offset, rtt) = calculate_offset(0.0, 10.0, 12.0, 30.0);
        assert!((offset - (-4.0)).abs() < 1e-9); // ((10-0)+(12-30))/2 = -4
        assert!((rtt - 28.0).abs() < 1e-9); // (30-0)-(12-10) = 28
    }

    #[test]
    fn filter_empty() {
        assert_eq!(filter_samples(&[], 30, 0.2), FilterResult::default());
    }

    #[test]
    fn filter_selects_low_rtt_samples() {
        // 5 samples; lowest-RTT 20% → 1 sample → the rtt=1 one.
        let samples: Vec<SyncSample> = (0..5)
            .map(|i| SyncSample {
                offset_ms: i as f64,
                rtt_ms: 10.0 - i as f64,
                t: Some(i as f64 * 1000.0),
            })
            .collect();
        let r = filter_samples(&samples, 30, 0.2);
        assert_eq!(r.min_rtt_ms, 6.0); // lowest rtt (i=4)
        // The best offset = 4 (the lowest-RTT sample's offset).
        assert_eq!(r.filtered_offset_ms, 4.0);
    }

    #[test]
    fn skew_regression_detects_drift() {
        // offset grows 1 ms per second → +1000 ppm.
        let samples: Vec<SyncSample> = (0..10)
            .map(|i| SyncSample {
                offset_ms: i as f64,
                rtt_ms: 5.0,
                t: Some(i as f64 * 1000.0),
            })
            .collect();
        let r = filter_samples(&samples, 30, 0.2);
        assert!((r.skew_ppm - 1000.0).abs() < 0.1, "skew {}", r.skew_ppm);
    }

    #[test]
    fn servo_deadband_and_clamp() {
        let mut state = ServoState::default();
        // Small error inside the deadband → zero.
        let (ppm, _) = compute_servo_rate(&mut state, 1.0, 0.5, 0.01, 1.5, 10.0);
        assert_eq!(ppm, 0.0);
        // Huge error: raw ppm = 0.5*500 + 0.01*500 = 255 → clamped, and
        // slew-limited to prev + 10.
        let (ppm, _) = compute_servo_rate(&mut state, 500.0, 0.5, 0.01, 1.5, 10.0);
        assert_eq!(ppm, 10.0);
        let (ppm, _) = compute_servo_rate(&mut state, 500.0, 0.5, 0.01, 1.5, 10.0);
        assert_eq!(ppm, 20.0);
    }
}
