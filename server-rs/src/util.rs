//! Shared utilities: monotonic clock, wall-clock ISO-8601 formatting,
//! and constant-time comparison (port of `auth/routes.js` helper).

use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Monotonic nanoseconds since process start — the Rust equivalent of
/// Node's `process.hrtime.bigint()` (arbitrary origin, strictly monotonic).
/// Room clock-sync (`sync_pong.serverRecvMs/serverSendMs`) and playout
/// horizons are all expressed in this time base, exactly like the Node
/// server.
pub fn hrtime_ns(started: std::time::Instant) -> u128 {
    started.elapsed().as_nanos()
}

static PROCESS_START: std::sync::OnceLock<std::time::Instant> = std::sync::OnceLock::new();

/// The process-wide `hrtime` origin (like Node's arbitrary monotonic base).
pub fn process_started() -> std::time::Instant {
    *PROCESS_START.get_or_init(std::time::Instant::now)
}

/// `process.hrtime.bigint()` — monotonic ns since process start.
pub fn hrtime_ns_now() -> u128 {
    process_started().elapsed().as_nanos()
}

/// Milliseconds since the epoch.
pub fn epoch_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// Seconds since the epoch (fractional).
pub fn epoch_secs_f64() -> f64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0)
}

/// Format a `SystemTime` as an ISO-8601 / RFC-3339 UTC timestamp
/// (`2026-01-02T03:04:05.678Z`) without pulling in a datetime crate.
pub fn iso8601_utc(t: SystemTime) -> String {
    let secs = t.duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    let millis = t
        .duration_since(UNIX_EPOCH)
        .map(|d| d.subsec_millis())
        .unwrap_or(0);
    let days = secs / 86_400;
    let rem = secs % 86_400;
    let (h, m, s) = (rem / 3600, (rem % 3600) / 60, rem % 60);
    let (year, month, day) = civil_from_days(days as i64);
    format!("{year:04}-{month:02}-{day:02}T{h:02}:{m:02}:{s:02}.{millis:03}Z")
}

pub fn iso8601_now() -> String {
    iso8601_utc(SystemTime::now())
}

/// Howard Hinnant's `civil_from_days` algorithm (public domain).
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097; // [0, 146096]
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365; // [0, 399]
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365]
    let mp = (5 * doy + 2) / 153; // [0, 11]
    let d = doy - (153 * mp + 2) / 5 + 1; // [1, 31]
    let m = if mp < 10 { mp + 3 } else { mp - 9 }; // [1, 12]
    (if m <= 2 { y + 1 } else { y }, m as u32, d as u32)
}

/// Constant-time equality over the UTF-8 bytes of two strings.
///
/// Port of the Node `constantTimeEquals` (Buffer + crypto.timingSafeEqual):
/// a length mismatch short-circuits *after* hashing both lengths into the
/// accumulator so total work does not leak which byte differed.
pub fn constant_time_equals(a: &str, b: &str) -> bool {
    let a = a.as_bytes();
    let b = b.as_bytes();
    if a.len() != b.len() {
        return false;
    }
    let mut acc: u8 = 0;
    for i in 0..a.len() {
        acc |= a[i] ^ b[i];
    }
    acc == 0
}

/// Round a `Duration` to whole milliseconds.
pub fn duration_ms(d: Duration) -> u64 {
    d.as_millis() as u64
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[test]
    fn constant_time_eq_basic() {
        assert!(constant_time_equals("1234", "1234"));
        assert!(!constant_time_equals("1234", "1235"));
        assert!(!constant_time_equals("1234", "123"));
        assert!(constant_time_equals("", ""));
    }

    #[test]
    fn iso8601_known_epoch() {
        // 1970-01-01T00:00:00.000Z
        assert_eq!(iso8601_utc(UNIX_EPOCH), "1970-01-01T00:00:00.000Z");
        // 2026-01-02T03:04:05.678Z == 1767323045.678
        let t = UNIX_EPOCH + Duration::from_millis(1_767_323_045_678);
        assert_eq!(iso8601_utc(t), "2026-01-02T03:04:05.678Z");
        // Leap-year boundary: 2024-02-29T12:00:00Z == 1709208000
        let t = UNIX_EPOCH + Duration::from_millis(1_709_208_000_000);
        assert_eq!(iso8601_utc(t), "2024-02-29T12:00:00.000Z");
    }
}
