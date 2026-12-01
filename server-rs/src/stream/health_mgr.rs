//! EWMA Client Health & Persona Ladder Manager (comm9.1.md & comm15.md
//! Option 2). 1:1 port of `server/src/slices/stream/health.js`.

use std::collections::HashMap;
use std::sync::Arc;
use std::sync::Mutex;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const ALPHA: f64 = 0.2;
const CIRCUIT_BREAKER_THRESHOLD: f64 = 0.2;
const THROTTLE_COOLDOWN_MS: u64 = 60_000;

#[derive(Debug, Clone)]
pub struct ClientStat {
    pub score: f64,
    pub successes: u64,
    pub errors: u64,
    pub throttles: u64,
    pub last_throttled_at_ms: u64,
    pub quarantined_until_ms: u64,
    pub avg_latency_ms: f64,
}

impl Default for ClientStat {
    fn default() -> Self {
        Self {
            score: 1.0,
            successes: 0,
            errors: 0,
            throttles: 0,
            last_throttled_at_ms: 0,
            quarantined_until_ms: 0,
            avg_latency_ms: 0.0,
        }
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub struct ClientHealthManager {
    scores: Mutex<HashMap<String, ClientStat>>,
    /// Global escalator state (comm15.md Option 2): multiple 403s /
    /// BotGuard challenges quarantine the entire rung globally.
    global_challenge_cooldown_until_ms: Mutex<u64>,
}

impl ClientHealthManager {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            scores: Mutex::new(HashMap::new()),
            global_challenge_cooldown_until_ms: Mutex::new(0),
        })
    }

    pub fn get_stats(&self, client_name: &str) -> ClientStat {
        let mut scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
        scores
            .entry(client_name.to_string())
            .or_default()
            .clone()
    }

    pub fn record_success(&self, client_name: &str, latency_ms: f64) {
        let mut scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
        let s = scores.entry(client_name.to_string()).or_default();
        s.successes += 1;
        // EWMA promotion toward 1.0.
        s.score = crate::util::round2_4(s.score * (1.0 - ALPHA) + ALPHA);
        if latency_ms > 0.0 {
            s.avg_latency_ms =
                crate::util::round2_4(s.avg_latency_ms * 0.8 + latency_ms * 0.2);
        }
        s.quarantined_until_ms = 0;
    }

    pub fn record_error(&self, client_name: &str, status_code: u16) {
        let now = now_ms();
        let mut global = self
            .global_challenge_cooldown_until_ms
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
        let s = scores.entry(client_name.to_string()).or_default();
        s.errors += 1;

        if status_code == 403 || status_code == 429 {
            // Severe demotion on 403 Forbidden / 429 Too Many Requests.
            s.score = (s.score * 0.4).max(0.05);
            s.score = crate::util::round2_4(s.score);
            // Coordinated circuit-breaker quarantine after 2+ errors.
            if s.errors >= 2 {
                let backoff = 120_000.0
                    * 1.5f64.powi((s.errors.min(5)) as i32);
                let cooldown = backoff.min(15.0 * 60.0 * 1000.0) as u64;
                s.quarantined_until_ms = now + cooldown;
                *global = (*global).max(now + 30_000);
            }
        } else {
            // Moderate demotion on network/resolve error.
            s.score = (s.score * (1.0 - ALPHA)).max(0.1);
            s.score = crate::util::round2_4(s.score);
        }
    }

    pub fn record_throttle(&self, client_name: &str) {
        let now = now_ms();
        let mut scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
        let s = scores.entry(client_name.to_string()).or_default();
        s.throttles += 1;
        s.last_throttled_at_ms = now;
        s.quarantined_until_ms = now + THROTTLE_COOLDOWN_MS;
        // Heavy demotion on attestation throttle (~50 kbps).
        s.score = (s.score - 0.5).max(0.05);
        s.score = crate::util::round2_4(s.score);
    }

    pub fn is_quarantined(&self, client_name: &str) -> bool {
        let scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
        let Some(s) = scores.get(client_name) else {
            return false;
        };
        let now = now_ms();
        if now < s.quarantined_until_ms {
            return true;
        }
        if s.last_throttled_at_ms > 0 && now - s.last_throttled_at_ms < THROTTLE_COOLDOWN_MS {
            return true;
        }
        s.score < CIRCUIT_BREAKER_THRESHOLD
    }

    /// Rank personas (name -> original order) by health: non-quarantined
    /// first, then score desc, throttles asc, latency asc. Fail-open when
    /// all are quarantined.
    pub fn rank_by_name<T: Clone>(&self, items: Vec<(String, T)>) -> Vec<T> {
        if items.len() <= 1 {
            return items.into_iter().map(|(_, v)| v).collect();
        }
        let all_degraded = items
            .iter()
            .all(|(name, _)| self.is_quarantined(name));

        let mut indexed: Vec<(usize, String, T)> = items
            .into_iter()
            .enumerate()
            .map(|(i, (name, v))| (i, name, v))
            .collect();

        let stats: HashMap<String, ClientStat> = {
            let scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
            scores.clone()
        };

        indexed.sort_by(|a, b| {
            if !all_degraded {
                let qa = self.is_quarantined(&a.1);
                let qb = self.is_quarantined(&b.1);
                if qa && !qb {
                    return std::cmp::Ordering::Greater;
                }
                if !qa && qb {
                    return std::cmp::Ordering::Less;
                }
            }
            let sa = stats.get(&a.1).cloned().unwrap_or_default();
            let sb = stats.get(&b.1).cloned().unwrap_or_default();
            if sa.score != sb.score {
                return sb
                    .score
                    .partial_cmp(&sa.score)
                    .unwrap_or(std::cmp::Ordering::Equal);
            }
            if sa.throttles != sb.throttles {
                return sa.throttles.cmp(&sb.throttles);
            }
            sa.avg_latency_ms
                .partial_cmp(&sb.avg_latency_ms)
                .unwrap_or(std::cmp::Ordering::Equal)
        });

        indexed.into_iter().map(|(_, _, v)| v).collect()
    }

    /// Telemetry map shaped like the Node `getTelemetry()`.
    pub fn get_telemetry(&self) -> serde_json::Value {
        let now = now_ms();
        let scores = self.scores.lock().unwrap_or_else(|e| e.into_inner());
        let mut out = serde_json::Map::new();
        for (name, stat) in scores.iter() {
            let quarantined = now < stat.quarantined_until_ms
                || (stat.last_throttled_at_ms > 0
                    && now - stat.last_throttled_at_ms < THROTTLE_COOLDOWN_MS)
                || stat.score < CIRCUIT_BREAKER_THRESHOLD;
            out.insert(
                name.clone(),
                serde_json::json!({
                    "score": stat.score,
                    "successes": stat.successes,
                    "errors": stat.errors,
                    "throttles": stat.throttles,
                    "quarantined": quarantined,
                    "avgLatencyMs": stat.avg_latency_ms,
                }),
            );
        }
        serde_json::Value::Object(out)
    }
}

impl Default for ClientHealthManager {
    fn default() -> Self {
        Self {
            scores: Mutex::new(HashMap::new()),
            global_challenge_cooldown_until_ms: Mutex::new(0),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn success_promotes_score() {
        let mgr = ClientHealthManager::new();
        mgr.record_error("ANDROID", 500);
        let before = mgr.get_stats("ANDROID").score;
        mgr.record_success("ANDROID", 100.0);
        let after = mgr.get_stats("ANDROID").score;
        assert!(after >= before);
    }

    #[test]
    fn severe_errors_demote_and_quarantine() {
        let mgr = ClientHealthManager::new();
        mgr.record_error("IOS", 403);
        mgr.record_error("IOS", 403);
        let s = mgr.get_stats("IOS");
        assert!(s.score < 0.2);
        assert!(mgr.is_quarantined("IOS"));
    }

    #[test]
    fn throttle_quarantines_for_cooldown() {
        let mgr = ClientHealthManager::new();
        assert!(!mgr.is_quarantined("VISIONOS"));
        mgr.record_throttle("VISIONOS");
        assert!(mgr.is_quarantined("VISIONOS"));
        let s = mgr.get_stats("VISIONOS");
        assert!(s.score <= 0.5);
        assert_eq!(s.throttles, 1);
    }

    #[test]
    fn ranking_puts_healthy_first() {
        let mgr = ClientHealthManager::new();
        mgr.record_error("IOS", 403);
        mgr.record_error("IOS", 403); // quarantined
        let ranked = mgr.rank_by_name(vec![
            ("IOS".to_string(), 1u32),
            ("ANDROID".to_string(), 2u32),
        ]);
        assert_eq!(ranked, vec![2, 1]);
    }

    #[test]
    fn fail_open_when_all_quarantined() {
        let mgr = ClientHealthManager::new();
        for name in ["A", "B"] {
            mgr.record_error(name, 403);
            mgr.record_error(name, 403);
        }
        let ranked = mgr.rank_by_name(vec![
            ("A".to_string(), "a"),
            ("B".to_string(), "b"),
        ]);
        assert_eq!(ranked.len(), 2);
    }

    #[test]
    fn telemetry_shape() {
        let mgr = ClientHealthManager::new();
        mgr.record_success("ANDROID", 12.0);
        let t = mgr.get_telemetry();
        let a = t.get("ANDROID").unwrap();
        assert_eq!(a["successes"], serde_json::json!(1));
        assert!(a["score"].as_f64().unwrap() > 0.99);
    }
}
