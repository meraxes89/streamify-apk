//! Port of `server/src/slices/stream/health.js` — the EWMA client health
//! & persona ladder manager.
//!
//! Tracks health scores per client persona with exponentially weighted
//! moving averages, enforces a circuit-breaker quarantine, and ranks the
//! resolve ladder (healthy clients first).

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

#[derive(Debug, Clone)]
pub struct ClientStat {
    pub score: f64,
    pub successes: u64,
    pub errors: u64,
    pub throttles: u64,
    pub last_throttled_at: Option<Instant>,
    pub quarantined_until: Option<Instant>,
    pub avg_latency_ms: f64,
}

impl Default for ClientStat {
    fn default() -> Self {
        Self {
            score: 1.0,
            successes: 0,
            errors: 0,
            throttles: 0,
            last_throttled_at: None,
            quarantined_until: None,
            avg_latency_ms: 0.0,
        }
    }
}

/// EWMA Client Health & Persona Ladder Manager.
pub struct ClientHealthManager {
    alpha: f64,
    threshold: f64,
    throttle_cooldown: Duration,
    scores: Mutex<HashMap<String, ClientStat>>,
}

impl Default for ClientHealthManager {
    fn default() -> Self {
        Self::new()
    }
}

impl ClientHealthManager {
    pub fn new() -> Self {
        Self {
            alpha: 0.2,
            threshold: 0.2,
            throttle_cooldown: Duration::from_millis(60_000),
            scores: Mutex::new(HashMap::new()),
        }
    }

    pub fn get_stats(&self, client_name: &str) -> ClientStat {
        let mut scores = self.scores.lock().unwrap();
        scores.entry(client_name.to_string()).or_default().clone()
    }

    pub fn record_success(&self, client_name: &str, latency_ms: f64) {
        let mut scores = self.scores.lock().unwrap();
        let s = scores.entry(client_name.to_string()).or_default();
        s.successes += 1;
        // EWMA promotion toward 1.0.
        s.score = round4(s.score * (1.0 - self.alpha) + 1.0 * self.alpha);
        if latency_ms > 0.0 {
            s.avg_latency_ms = round2(s.avg_latency_ms * 0.8 + latency_ms * 0.2);
        }
        s.quarantined_until = None;
    }

    pub fn record_error(&self, client_name: &str, status_code: u16) {
        let mut scores = self.scores.lock().unwrap();
        let s = scores.entry(client_name.to_string()).or_default();
        s.errors += 1;
        let now = Instant::now();

        if status_code == 403 || status_code == 429 {
            // Severe demotion on 403 Forbidden / 429 Too Many Requests.
            s.score = (s.score * 0.4).max(0.05);
            // Coordinated circuit-breaker quarantine: 2+ consecutive
            // errors trigger quarantine with exponential backoff.
            if s.errors >= 2 {
                let cooldown_ms = (15f64 * 60f64 * 1000f64)
                    .min(120_000f64 * 1.5f64.powi(s.errors.min(5) as i32));
                s.quarantined_until = Some(now + Duration::from_millis(cooldown_ms as u64));
            }
        } else {
            // Moderate demotion on network/resolve error.
            s.score = (s.score * (1.0 - self.alpha)).max(0.1);
        }
    }

    pub fn record_throttle(&self, client_name: &str) {
        let mut scores = self.scores.lock().unwrap();
        let s = scores.entry(client_name.to_string()).or_default();
        s.throttles += 1;
        s.last_throttled_at = Some(Instant::now());
        s.quarantined_until = Some(Instant::now() + self.throttle_cooldown);
        // Heavy demotion on attestation throttle (~50 kbps).
        s.score = (s.score - 0.5).max(0.05);
    }

    pub fn is_quarantined(&self, client_name: &str) -> bool {
        let scores = self.scores.lock().unwrap();
        match scores.get(client_name) {
            None => false,
            Some(s) => {
                let now = Instant::now();
                if let Some(until) = s.quarantined_until {
                    if now < until {
                        return true;
                    }
                }
                if let Some(last) = s.last_throttled_at {
                    if now.duration_since(last) < self.throttle_cooldown {
                        return true;
                    }
                }
                s.score < self.threshold
            }
        }
    }

    /// Sorts client personas by health score descending (healthy clients
    /// first). `names` are ranked against tracked stats.
    pub fn get_ranked<T: AsRef<str>>(&self, names: &[T]) -> Vec<String> {
        if names.len() <= 1 {
            return names.iter().map(|n| n.as_ref().to_string()).collect();
        }
        let all_degraded = names.iter().all(|c| self.is_quarantined(c.as_ref()));

        let mut ranked: Vec<String> = names.iter().map(|n| n.as_ref().to_string()).collect();
        let stats: HashMap<String, ClientStat> = {
            let scores = self.scores.lock().unwrap();
            ranked
                .iter()
                .filter_map(|n| scores.get(n).map(|s| (n.clone(), s.clone())))
                .collect()
        };
        ranked.sort_by(|a, b| {
            let sa = stats.get(a).cloned().unwrap_or_default();
            let sb = stats.get(b).cloned().unwrap_or_default();
            if !all_degraded {
                let qa = self.is_quarantined(a);
                let qb = self.is_quarantined(b);
                if qa && !qb {
                    return std::cmp::Ordering::Greater;
                }
                if !qa && qb {
                    return std::cmp::Ordering::Less;
                }
            }
            // Score descending.
            if sb.score != sa.score {
                return sb
                    .score
                    .partial_cmp(&sa.score)
                    .unwrap_or(std::cmp::Ordering::Equal);
            }
            // Equal score: fewer throttles first.
            if sb.throttles != sa.throttles {
                return sa.throttles.cmp(&sb.throttles);
            }
            // Equal: prefer lower latency.
            sa.avg_latency_ms
                .partial_cmp(&sb.avg_latency_ms)
                .unwrap_or(std::cmp::Ordering::Equal)
        });
        ranked
    }

    /// Telemetry (JSON map per client, exactly like `getTelemetry()`).
    pub fn get_telemetry(&self) -> serde_json::Value {
        let snapshot: Vec<(String, ClientStat)> = {
            let scores = self.scores.lock().unwrap();
            scores.iter().map(|(k, v)| (k.clone(), v.clone())).collect()
        };
        let mut out = serde_json::Map::new();
        for (name, s) in snapshot {
            out.insert(
                name.clone(),
                serde_json::json!({
                    "score": round4(s.score),
                    "successes": s.successes,
                    "errors": s.errors,
                    "throttles": s.throttles,
                    "quarantined": self.is_quarantined(&name),
                    "avgLatencyMs": round2(s.avg_latency_ms),
                }),
            );
        }
        serde_json::Value::Object(out)
    }
}

fn round4(v: f64) -> f64 {
    (v * 10_000.0).round() / 10_000.0
}

fn round2(v: f64) -> f64 {
    (v * 100.0).round() / 100.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn success_promotes_score() {
        let h = ClientHealthManager::new();
        h.record_success("A", 100.0);
        h.record_success("A", 120.0);
        let s = h.get_stats("A");
        // EWMA promotion from 1.0 toward 1.0 stays at 1.0 (Node parity).
        assert!((s.score - 1.0).abs() < 1e-9, "got {}", s.score);
        assert_eq!(s.successes, 2);
        assert!((s.avg_latency_ms - 40.0).abs() < 1e-9, "got {}", s.avg_latency_ms);
    }

    #[test]
    fn errors_demote_and_quarantine() {
        let h = ClientHealthManager::new();
        h.record_success("B", 0.0);
        h.record_error("B", 403);
        h.record_error("B", 403);
        assert!(h.is_quarantined("B"));
        let s = h.get_stats("B");
        assert!(s.score < 0.2);
    }

    #[test]
    fn throttle_heavy_demotion() {
        let h = ClientHealthManager::new();
        h.record_success("C", 0.0);
        h.record_throttle("C");
        assert!(h.is_quarantined("C"));
        let s = h.get_stats("C");
        assert!(s.score <= 0.5);
        assert_eq!(s.throttles, 1);
    }

    #[test]
    fn ranking_healthy_first() {
        let h = ClientHealthManager::new();
        h.record_error("SICK", 403);
        h.record_error("SICK", 403);
        h.record_success("HEALTHY", 5.0);
        let ranked = h.get_ranked(&["SICK", "HEALTHY", "NEUTRAL"]);
        // The quarantined client always ranks last; the two healthy
        // clients (1.0 scores) order by their latency tiebreak.
        assert_eq!(ranked.last().map(String::as_str), Some("SICK"));
        assert!(ranked.contains(&"HEALTHY".to_string()));
        assert!(ranked.contains(&"NEUTRAL".to_string()));
    }

    #[test]
    fn telemetry_shape() {
        let h = ClientHealthManager::new();
        h.record_success("T", 10.0);
        let t = h.get_telemetry();
        assert!(t.get("T").is_some());
        assert_eq!(t["T"]["successes"], serde_json::json!(1));
        assert!(t["T"]["score"].is_f64());
    }
}
